# design-r2 — correctness-conformance

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (system design only; ledgers ignored this
round). Base `a204323`. Skills loaded: `java-sdk-reviewing-prs` `references/correctness.md`, `references/conformance.md`;
`java-sdk-verifying-changes` (SKILL.md).

Probes (all under `/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r2/`):
- `kxrace/Race.kt`, `kxrace/Race2.kt` (kotlinx-coroutines 1.11.0, Kotlin 2.4.0 compiler; `Race2` also compiled under
  `-Werror`): 20,000 barrier-aligned races of `CompletableFuture.complete(res)` against the coroutine's `cancel()`.
  `await()`: JDK 21 `delivered=1080 closedByEngine=15056 leaked=3864`; JDK 11 `delivered=596 closedByEngine=17632
  leaked=1772`. Hand-written `suspendCancellableCoroutine` + `resume(v) { _, r, _ -> r.close() }`: JDK 21
  `delivered=1347 closedOnce=18653 leaked=0`, JDK 11 `delivered=1589 closedOnce=18411 leaked=0`.
- `rxrace/RxRace2.java` (reactor-core 3.8.5, a subscriber recording every `onNext`, cancelled or not): `Mono.fromFuture`
  without a discard hook `onNext=6415 closedOnce=13517 dropped=68`; with `doOnDiscard(Res.class, Res::close)`
  `onNext=4639 closedOnce=15361 dropped=0` (JDK 21). (`RxRace.java`, with a lambda subscriber, shows the terminal
  subscriber also drops a post-dispose `onNext`, which Reactive Streams leaves to the subscriber.)
- `okint/OkInterruptProbe.java` (OkHttp 5.0.0, okio 3.17.0): server holds headers 3 s; the calling thread interrupted at
  300 ms: JDK 11 `returned after ms=3134 code=200 flag=true`, JDK 21 `returned after ms=3152 code=200 flag=true`.
- `a204323` reads: `RetryPolicySupport.isRetrySafe` (body-bearing request retry-safe iff replayable, any method),
  `IDEMPOTENT_METHODS` = {GET, HEAD, OPTIONS, PUT, DELETE}; `OkHttpTransport.execute` reads the interrupt flag only in
  `classifyExecuteFailure`; `MdcSnapshot.withMdc` clears the MDC for a `null` snapshot; `offersBearerChallenge` parses
  with `AuthChallengeParser`; `git grep -n -e 'setError(' -e 'setAttribute(' a204323 -- '*/src/main/*.kt' | grep -v 'fun
  set'` prints nothing; `Coroutines.kt` suspend facades are plain `.await()`; `Reactor.kt` has no `doOnDiscard`.
- Tracker (`gh api -X GET search/issues`): #271 (adapters drop a raced response) open, listed by the design as resolved;
  #262 (spans: no status, no error) open, listed as resolved; #17 (closed) accepted body-bearing POST retry; no issue
  records RETRY-5 vs RFC 9110 §9.2.2.
- RFC 9110 could not be fetched (`www.rfc-editor.org` refused by the network proxy); §9.2.1/§9.2.2/§15.4.4 are cited from
  the RFC's text as known, not re-read this round.

## Round-1 fixes re-verified in the current text

All twenty hold after the concurrent edits (grep of each fix's sentence): F1 (SD-21 attempt-deadline lifetime, §3 row
30, SD-50, SD-55 "judged against the call deadline", SD-57 restart wording), F2 ("is not shorter than"), F3/F4 (SD-55
ordered rules, SD-29 interrupt-flag row, #297), F5 (SD-59 throws after closing the 3xx; §6.5 PIPE-54), F6 (303 always
GET, REDIR-5 amended, §8.3, §10.5), F7 (SD-32 both members over `sendAsync`), F8 (SD-43 `allowSchemeDowngrade(true)`),
F9 (SD-56 AUTH-30 amended), F10 (SD-27 ASYNC-5; deadline abort leaves `isCancelled` false — SD-27 was reworked by the
concurrency angle and keeps both), F11 (SD-22 and PLUG-16 fold discarded), F12 (SD-14 ASYNC-2 carve-out), F13 (SD-54
RETRY-41), F14 (SD-83 `endOfInput()`), F15 (SD-42 deciding input), F16 (§1.3/§12), F17 (#477), F18–F20 (wording).

## Open questions of round 1, settled

- **Q1 (TRACE vs RETRY-6) — decided: keep RETRY-6.** RETRY-6 is a MUST fixing the set without TRACE; RFC 9110 §9.2.2
  permits repeating an idempotent request automatically and never requires it, so the omission costs a retry and never
  gives a wrong result. Stated in SD-55 and A.4.
- **Q2 (SD-57 shared fetch bound) — decided: follow approved design §7.4 for detached fetches, bind inline ones to
  their runner.** Evidence (scenario walk): with the round-1 rule "bounded by the starting caller's `remaining()`", a
  waiter with 1 s left that claims (SD-26) a fetch started by a caller with no deadline runs it inline and blocks as
  long as the token endpoint takes (5 s in the deciding input), breaking its own `timeout`; and a 1 s starter kills a
  detached fetch another caller still waits on, costing the endpoint a second request. Now: a fetch on an executor is
  bounded only by its sender's own options and cancelled when its last waiter leaves (§7.4); a fetch run inline is
  bound to the caller whose thread runs it; waiters restart on a fetch ended without the endpoint's answer. No
  maintainer confirmation needed (it restores the approved rule).

## Matrix

Columns: (a) consumer result on real input; (b) requirement text + external standard; (c) `main` where "unchanged/as
today"; (d) state-machine scenario walk; (e) §3 change real and evidenced; (f) implied amendments named.

| Section | (a) | (b) | (c) | (d) | (e) | (f) |
|---|---|---|---|---|---|---|
| §3 changes table | n/a | rows 8, 12, 30 read: ok | rows 10, 13, 16 re-read: ok | n/a | no row needed for SD-57 now (follows §7.4) | n/a |
| SD-14 `Sender` | ok | ASYNC-2 carve-out: ok | n/a | external completion of default `sendAsync` over an OkHttp pipeline: closed by task or by G3's rule | n/a | ok |
| SD-16/SD-54 options | ok | RETRY-41, RECOV-34: ok | `effectiveMaxRetries` read: same | plugin 2 / call 0 | n/a | ok |
| SD-18 fast paths | ok | — | n/a | fast path 1 + OkHttp + sync interrupt → G3 (transport rule covers `Call.NONE`) | n/a | ok |
| SD-20/21 attempt, deadlines | **G2** | CALL-4/5 | n/a | ATTEMPT hook `call.send` past the attempt deadline; nested pipeline; inline fetch | §3 row 30 extended via A.4 | ok |
| SD-22/23 exceptions | ok | PIPE-59 | `HttpException` is a `RuntimeException` (SD-23 path) | ThrowOnHttpError at CALL | n/a | ok |
| SD-24–27 engine, cancel | ok (r1 fixes hold in the reworked SD-27) | ASYNC-3/4/5/20 | n/a | done-vs-abort CAS; sync interrupt inside a blocking region → G3 | n/a | ok |
| §6.2.2 PIPE-59 | **G3** | PIPE-59 (new) | OkHttp at `a204323`: flag read only on failure | OkHttp interrupt probed | n/a | PIPE-59 text states the delay |
| §6.2.3 budget (new in r1) | **G6** | OBS-24, ASYNC-9 | `MdcSnapshot` null → `MDC.clear()` | empty-MDC caller on a stale pooled thread | n/a | ok |
| SD-29 classify | ok | TRANSPORT-4/20/32 | n/a | success-with-flag case added for OkHttp (G3) | n/a | ok |
| SD-30 OkHttp | **G3** | CLAUDE.md interrupt convention | main test notes sockets ignore interrupts | probed | row 5 ok | ok |
| SD-31 BYO | ok | TRANSPORT-35 | managed builder already `retryOnConnectionFailure(false)` | 401 from untrusted host | ok | ok |
| SD-32 JDK | G3 (≥16 cancel on interrupt) | TRANSPORT-36 | n/a | interrupt in `execute` on 16+ and on `Call.NONE` | row 6 ok | ok |
| SD-40–46 trust | ok | RFC 6454 | r1 | r1 + bound-call trust unchanged | ok | ok |
| SD-47/48 context (restore order new in r1) | ok | OBS-24 | `MdcSnapshot` | MDC then span order with G6's clear | n/a | ok |
| SD-50/51 waits, fork | ok | CALL-8/12 | n/a | fork owned by a hook; await on fork past deadline | n/a | ok |
| SD-52 side calls | **G2** | CALL-13/14 | n/a | bound side call cut by parent's attempt deadline | row 15 | ok |
| SD-55 Retry | **G7**, Q1 | RETRY-5/6/7/16/17/20/21/23/24/39, XCUT-10; RFC 9110 §9.2.1–9.2.2, §10.2.3, §5.6.7 | `isRetrySafe`, `IDEMPOTENT_METHODS`, delay precedence = RETRY-39 | POST + JSON byte array + 503 / read timeout; custom `retryIf` on a cancelled call (pre-re-send check holds) | row 25 | contradiction to file (SD-94) |
| SD-56 Auth | ok | AUTH-28…38; RFC 9110 §11.6.1 | r1 | 401 → replay → 503 → retry | row 10 | ok |
| SD-57 token cache | **G1**, Q2, **G8** | AUTH-12, AUTH-34, AUTH-37; approved §7.4 | `offersBearerChallenge` uses the parser | claim by a short-deadline waiter; refresh ahead with no executor; `Basic realm="Bearer"` | departure removed | AUTH-34/37 named |
| SD-59 Redirect | ok | REDIR-1…28; RFC 9110 §15.4 (303 → GET or HEAD retrieval; HEAD→GET allowed) | r1 | r1 | ok | ok |
| SD-62–64 Logging, spans | **G5** | `otel-names-follow-the-convention`; OTel HTTP client span (status Error for 4xx/5xx on CLIENT) | no `setError`/`setAttribute` at `a204323` | 503 then 200 under a tracer | n/a | §8.3 spans row |
| SD-70/71 events | ok | EVT, XCUT-19/20 | n/a | replay attempt order; `DeadlineExceeded` before `CallFinished` | n/a | ok |
| SD-80–82 adapters | **G4** | ASYNC-25; Reactive Streams onNext-after-cancel | `.await()`, no `doOnDiscard` | complete-vs-cancel and complete-vs-dispose races (probed) | n/a | #271 test named |
| SD-83 SSE | ok | SSE-1…19 re-read; WHATWG (r1's reading) | r1 | CR split, BOM `EF BB` EOF | row 29 | ok |
| SD-84 paginators | ok | PAGE-13/19/23 | n/a | next page cross-origin; null strategy result | n/a | ok |
| SD-98–107 (new in r1) | ok | CFG-5, TRANSPORT-37, IO-1/BODY-25 | `Request.equals` by external form (hash consistent) | JDK read-timeout race at the bound; zero read | n/a | ok |
| §8.3 breaks | rows added for G3, G5 | n/a | n/a | n/a | n/a | n/a |
| §10 tests | rows added for G1–G8 | n/a | n/a | n/a | n/a | n/a |
| Allocation gate numbers, modules, API dumps (§2, §4.2, §5, §8.1–8.2) | unreached: measurement and API angles own them; only §6.2.3's rules were read for consumer-visible behaviour (G6) | — | — | — | — | — |

## Findings (all fixed)

- **G1 issue (SD-57; §6.8 AuthTest; §10.6).** The fetch was bounded by the starting caller's `remaining()` while SD-26
  lets a waiter claim it and run it inline: a waiter with 1 s left claiming a fetch started by a caller with no deadline
  blocked until the endpoint answered (its `timeout` broken), and a short-deadline starter killed a detached fetch
  another caller still waited on (Q2, a departure §3 never listed). With no executor, a "detached" refresh ahead of
  expiry ran inline and could fail a call that held a valid token (AUTH-37). Fix: detached fetch per approved §7.4
  (cancelled when its last waiter leaves), inline fetch bound to its runner, restart rule generalised, the no-executor
  refresh falls back to the still-valid token; deciding input, test rows, two mutation rows. Should have been caught by
  round 1's SD-57 cell (d), which walked only the executor case after the claim rule landed concurrently.
- **G2 issue (SD-21, SD-45, SD-52, SD-57; §6.7; §10.6; A.4).** Bound calls took the parent's `remaining()` as one
  deadline, so a side call cut by the parent's *attempt* deadline raised `DeadlineExceededException`, which Retry never
  re-sends: an `attemptTimeout` 2 s / `timeout` 60 s call ended at 2 s. Fix: SD-21's rule for bound calls (call
  deadline as call deadline, attempt deadline as an attempt bound), referenced from SD-45/52/57; deciding input,
  `SidePipelineTest` row, mutation row. Should have been caught by round 1's SD-21 cell (d): F1 fixed the mechanism in
  the call and did not sweep the sites that inherit deadlines.
- **G3 issue (SD-30, SD-32, §6.2.2 PIPE-59, §10.3 cancel row, §8.3, §10.6, A.4).** OkHttp ignores a thread interrupt
  (probe: a 200 at ~3.1 s, flag still set), so the contract row "`execute` by interrupt → `InterruptedIOException`" was
  unmeetable on OkHttp and PIPE-59 unstated for it; `a204323` returns the response with the flag set. Fix: OkHttp's
  `execute` closes the response and throws `InterruptedIOException` (flag kept) when it returns with the flag set;
  PIPE-59 states when the interrupt is seen; the row cancels `execute` by `onAbort` and by interrupt separately; JDK
  `execute` cancels its native future on 16+ itself (a `Call.NONE` caller has no `onAbort`); `enqueue` alternative
  rejected. Should have been caught by round 1's SD-30 cell (d) (walked only the watchdog against the call deadline).
- **G4 issue (SD-80, SD-82, §6.12 tests, §10.6, A.4).** #271 is listed as resolved, but SD-80 left the mechanism open
  (kotlinx `await()` drops a raced value: 3,864/20,000 on JDK 21, 1,772 on JDK 11) and SD-82 said nothing (`fromFuture`
  without a discard hook dropped 68/20,000). Fix: `resume(response) { … close() }` and `doOnDiscard`, probe counts, an
  adapter-edge race test and two mutation rows. Round 1 left the adapter cells unreached rather than clean.
- **G5 issue (SD-62, SD-102 test, §6.8 Logging row, §8.3).** #262 is listed as resolved, but attempt spans carried no
  status code and ended as an error only when an exception escaped, so a 503 span ended as a success (the defect #262
  records, and the convention `otel-names-follow-the-convention` cites); span kind unaddressed. Fix: required OTel HTTP
  client attributes, error at status ≥ 400 with `error.type`, the bridge's CLIENT/INTERNAL kind rule (no `Tracer` API
  change), tests and the §8.3 row. Round 1 left Logging unreached.
- **G6 issue (§6.2.3 rule 3, new in round 1; §6.7 PropagationTest; §10.6).** "A propagator whose capture finds nothing
  returns a shared no-op `Restorer`" leaves a pooled thread's stale MDC (another task's `trace.id`) visible to this
  call's hooks and logs, where `MdcSnapshot` at `a204323` clears the MDC for a `null` snapshot (OBS-24, ASYNC-9). Fix:
  the shared empty restorer installs the empty context (no-op scope only when the thread is empty too, so still no
  allocation in the gate), test row and mutation row.
- **G7 issue (SD-55, A.4).** RETRY-5's body arm re-sends a non-idempotent method with a replayable body (a JSON POST on
  503 or a read timeout), against RFC 9110 §9.2.2's SHOULD NOT; the departure was documented nowhere
  (`conformance.md` step 3). Decision: keep RETRY-5 (the spec is in charge, approved design, `a204323`, closed #17), state
  the departure in the `Retry` KDoc, file the contradiction against `product-spec.md` before S1 with the RFC's rule as
  its direction. Q1 (TRACE) settled in the same place. Should have been caught by round 1's SD-55 cell (b), which read
  RFC 9110 §10.2.3 and §5.6.7 but not §9.2.2.
- **G8 nit (SD-57; AuthTest).** "any `WWW-Authenticate` value offers Bearer" named no parser; a substring check would
  match `Basic realm="Bearer"`. Fix: `AuthChallengeParser` (AUTH-12), as at `a204323`; test rows for that header and
  lower-case `bearer`. Round 1's SD-57 cell (b).

Also rewrapped to 120 characters the lines these fixes touched, and one line of SD-102's evidence a concurrent edit
had pushed past it.

## Not fixed

- Filing the RETRY-5 / RFC 9110 §9.2.2 contradiction against `product-spec.md` is a GitHub write (no writes this round);
  SD-55 schedules it before S1 (SD-94).
- Over-long lines written by other angles this round (around SD-58's evidence, SD-70's payload paragraph, SD-75's
  collections sentence, SD-76, SD-80's naming paragraph, SD-99's test, §B.12, §B.13) were left to their authors.

## Unreached cells

Allocation-gate numbers, module table, API dumps and §8.1–8.2 (measurement and API angles). RFC 9110 and WHATWG text
not re-fetched (proxy refused `www.rfc-editor.org`); conclusions rest on the RFC text as known and round 1's WHATWG
reading.

## Decisions marked "needs maintainer confirmation"

None added. Q2 restores the approved design's rule; Q1 and G7 keep the spec's requirements.

## Skill feedback

`correctness.md#better-than-main` decided G3, G4 and G6 (each a defect or regression against `a204323` inside the
rewritten mechanism); `conformance.md#otel-names-follow-the-convention` led straight to G5; `sweep-every-site` found
G2. Neither skill says how to review a design document (no diff, no head to run), which round 1 also noted; nothing
filed (no GitHub writes this round).
