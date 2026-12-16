# design-r1 — correctness-conformance

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (system design only). Base `a204323`.
Skills loaded: `java-sdk-reviewing-prs` references `correctness.md`, `conformance.md`; `java-sdk-verifying-changes`.

Probes (all under `/tmp/claude-0/s/270675820248/scratchpad/probes/correctness-conformance-r1/`):
- `repo/` (clone at `a204323`), scratch test `sdk-core/src/test/kotlin/.../steps/CcProbeTest.kt`, run with
  `./gradlew --offline :sdk-core:test --tests '...CcProbeTest' -i`:
  `PROBE246 status=200 sends=2 second=POST body=true` (303 + `shouldRedirect={true}` re-sends POST body on main);
  `PROBEHOP status=200 sends=5` (retry budget per hop on main, SD-20's "as today" holds);
  `PROBEREDIR6 ex=IllegalStateException: Redirect requires replayable body ...` (REDIR-6 throws on main).
- `jdk/LateResponseProbe.java` on JDK 11.0.33 / 21.0.13, 20 MiB body after 800 ms headers, interrupt at 300 ms:
  11 `send` → server blocked writing 10 s (response unreachable); 11 `sendAsync`+`get`+`whenComplete` close → server
  write failed (torn down); 21: both torn down.
- `../../sd/kc.sh` over `sd/neg/{A,B,C}.kt` re-run: §3 rows 1–3 errors reproduced verbatim.
- Tracker: `gh api -X GET search/issues -f q='repo:dexpace/java-sdk is:issue <t>'` for 303/interrupt/cancel/challenge/
  Retry-After/replayable → 133 issues; 5 outside the sweep union (#5 closed, #240, #246, #297, #367); `terms.tsv`,
  `newterms.tsv`.

## Matrix

Columns: (a) consumer result on real input; (b) requirement text + external standard; (c) `main` where "unchanged/as
today"; (d) state-machine scenario walk; (e) §3 change real and evidenced; (f) implied amendments named.

| Section | (a) | (b) | (c) | (d) | (e) | (f) |
|---|---|---|---|---|---|---|
| §3 changes table | n/a | rows 8, 12 read against approved §5.1/SEAM-18: ok | row 10 `AuthStep.kt:115`, row 16 `DefaultRedirectStep.kt:200`, row 13 `OkHttpTransport.kt:373` verified | n/a | rows 1–3 re-compiled (errors reproduced); row 4 `git grep` reproduced; row 30 added (F1) | n/a |
| SD-14 `Sender` / ASYNC-2 | F12 | ASYNC-2 MUST read: rejection through future | n/a | executor rejects first task: unspecified → fixed | n/a | ASYNC-2 carve-out extended to SD-53; named in §6.2.4 |
| SD-16 options / RETRY-41 | F13 | RETRY-41 read | `RequestOptions` KDoc: override wins | plugin 2, call 0 | n/a | RETRY-41 (reject vs clamp) already named |
| SD-20 attempt/hop | ok | REDIR-24 read | probed: budget per hop (5 sends) | 503→302→503→503→200 | n/a | ok |
| SD-21 deadlines | F1, F2 | approved §7.4, §6.2 comment read | n/a | attemptTimeout 2 s + Retry-After 5; replay at 2.1 s | §3 row 30 added | CALL-4/5 (new) carry it |
| SD-22/SD-23, PLUG-16 | F11 | PIPE-59 | n/a | interrupt + mapping FailureHook | n/a | none new |
| SD-25/§6.2.1 leaves | F1 (leaf exception) | PIPE-58 | n/a | deadline race | n/a | ok |
| SD-26/27 cancellation | F10 | ASYNC-3/4/5/20 read | n/a | deadline-triggered cancel classification; complete-vs-external-complete race | n/a | ASYNC-5 kept named |
| SD-29 classify | F3/F4 | RETRY-23/24, TRANSPORT-4/20 | main `isNonRetryableInterrupt` read | SocketTimeout on interrupted thread; `ClosedByInterruptException` | n/a | TRANSPORT-32 already new |
| SD-30 OkHttp | ok (watchdog → retryable via attempt row) | M1/M4/M5 | n/a | watchdog vs call deadline | row 5 ok | ok |
| SD-32 JDK | F7 | #243 text read (sync half) | main uses `client.send` | interrupt of sync `execute` on JDK 11 — probed | row 6 ok | TRANSPORT-36 stands |
| SD-40–46 trust | ok | RFC 6454 origin, RFC 6265 Cookie scoping (stricter by origin: safe) | REDIR-8/9 read | redirect to untrusted origin then 401 (F9) | rows 13–16 ok | REDIR-8/9, XCUT-17 named |
| SD-43 plaintext | F8 | AUTH-28/29, REDIR-15 read | main downgrade throws (existing test) | https→http hop with default options | row 8 ok | ok |
| SD-50 waits | F1 | approved §6.2 | n/a | sleep past attempt deadline | row 30 | ok |
| SD-54/55 Retry | F1, F2, F3, F13 | RETRY-5…45 read; RFC 9110 §10.2.3 (both forms), §5.6.7 (3 date formats); RETRY-16/17 (malformed → no hint, past → 0) kept | main `IDEMPOTENT_METHODS` = RETRY-6 set | Retry-After past/malformed/> deadline/== deadline; 429 on last attempt (returned open); cancel in backoff (#247 path) | row 25 ok | RETRY-41 named; Q1 |
| SD-56 Auth | F9 | AUTH-30/31/32 read; RFC 9110 §11.6.1 (401 + WWW-Authenticate) | main consults hook on cross-origin re-issue (`AuthStep.kt` read) | 401 then 401; untrusted 401 | row 10 ok | AUTH-30 amended named |
| SD-57 token cache | Q2 | approved §7.4 | n/a | starter's attempt timeout ends shared fetch → waiter restart (fixed wording) | unlisted departure → Q2 | — |
| SD-59 Redirect | F5, F6, F18 | REDIR-1…28 read; RFC 9110 §15.4.2–15.4.9 (301/302 MAY rewrite, 303 retrieval, 307/308 preserve) | probed REDIR-6 throw, #246 defect | 303 after POST with one-shot body (default: returned; follow303: GET; predicate: GET after fix); 307 one-shot | n/a | REDIR-5 amended named |
| SD-42 hop source | F15 | REDIR-14, RFC 3986 §5.2, RFC 9110 §10.2.2 | n/a | ATTEMPT path rewrite + relative Location | row 16 ok | REDIR-14 clarified |
| SD-83 SSE | F14 | SSE-1…16 read; WHATWG EOF discard vs SSE-14 dispatch (#338/#305 deliberate) | main reader read (BOM peek, NUL, retry digits) | CRLF split, BOM split, `EF BB` EOF, UTF-8 split, `retry:`, `id` NUL | row 29 ok | SSE-14/12 kept stated |
| SD-84 paginators | F17 | PAGE-13/19/23 read | n/a | Java strategy returning null | n/a | ok |
| §6.5 ownership | F5 (PIPE-54) | PIPE-40 vs REDIR-6/22 (#338) | main REDIR | re-send and abnormal exit per slot | n/a | ok |
| §8.3 breaks | F6, F9, F3 rows added; F19 | n/a | n/a | n/a | n/a | n/a |
| §10.3/10.5/10.6 tests | rows added for F1/F3/F5/F6/F7/F8 | n/a | n/a | n/a | n/a | n/a |
| §1.3/§12 sweep | F16 | n/a | tracker probed | n/a | n/a | n/a |
| Events SD-70/71, Logging SD-62–64, fork/side SD-51/52, adapters SD-79–82 | unreached: outside this angle's state machines (events, logging, concurrency and adapter angles own them); only their deadline wording was swept | — | — | — | — | — |
| Allocation gate, modules, API (§2, §4.2, §5, §8.1–8.2) | unreached: measurement/API angles | — | — | — | — | — |

## Findings (all fixed unless marked)

- **F1 issue (SD-21, SD-50, SD-55, §6.2.1, §3).** `remaining()` mixed the attempt deadline into Retry's give-up test,
  waits, the before-send check and leaves, and every expiry was `DeadlineExceededException`: `attemptTimeout` 2 s +
  `Retry-After: 5` returned the 503; an auth replay past the attempt deadline ended a call with time left (contradicting
  SD-22). Fix: attempt-deadline lifetime defined; exception chosen by the deadline that passed; Retry judges the call
  deadline; §3 row 30; SD-57 waiter-restart wording; tests and mutation rows.
- **F2 issue (SD-55).** Delay equal to the remaining time waited and ended in `DeadlineExceededException` after closing
  the response. Fix: give up when not shorter.
- **F3/F4 issue (SD-55, SD-29).** Listed retryIf order retried an interrupt (`RetryUtils.isRetryable` accepts every
  `IOException`); classify matched `SocketTimeoutException` before the interrupt and mapped `ClosedByInterruptException`
  to retryable `NetworkException` (#297, open, missed by the sweep). Fix: ordered rules with an interrupt-flag rule;
  #297 folded; contract and mutation rows; §8.3 row.
- **F5 issue (SD-59, §6.5 PIPE-54).** "a method-preserving redirect with a one-shot body returns the 3xx open (REDIR-6)"
  contradicted REDIR-6/22, SD-89 ("in REDIR's favour") and `main` (probe: `IllegalStateException`). Fix: throw after
  closing the 3xx.
- **F6 issue (SD-59).** #246 (303 followed by a predicate re-sends POST + body; probed on `main`) absent though the
  RedirectTest grid uses `shouldRedirect = { true }` × 303. Fix: a followed 303 is always GET; REDIR-5 amended; §1.3,
  §6.8, §8.3, §10.5, A.4.
- **F7 issue (SD-32, §6.3, §10.3, M3, B.5).** JDK `execute` over `client.send` cannot close a late response on JDK 11
  (probe), yet the design claimed #243 resolved and the contract asserted the close. Fix: both members over
  `sendAsync`, `execute` awaiting interruptibly with the late-close; mutation row.
- **F8 issue (SD-43, §10.5).** Deciding input and the plaintext security row assumed an https→http hop is followed,
  but Redirect's default rejects it (REDIR-15). Fix: `allowSchemeDowngrade(true)` stated; default case added.
- **F9 issue (SD-56).** 401 to an untrusted request still consulted `onChallenge` (server-triggered token refetch);
  401 close before replay and no second challenge unstated. Another reviewer fixed SD-43 concurrently; I aligned SD-56
  (AUTH-30 amended, AUTH-30/32 closes) and removed my duplicate §10.5 clause in favour of their row.
- **F10 issue (SD-27).** ASYNC-5 race unstated (engine's `complete` losing to an external completion leaks the
  response); a deadline abort setting `isCancelled` would classify as `InterruptedIOException`. Fix: both stated.
- **F11 issue (SD-22, PLUG-16).** A `FailureHook` could replace a cancellation's `InterruptedIOException`, breaking
  SD-22's own promise. Fix: fold result discarded on a cancelled call; EngineTest row.
- **F12 issue (SD-14).** ASYNC-2 carve-out covered only the missing executor, not SD-53's synchronous throw; first-task
  rejection unspecified. Fix; §6.2.4; EngineTest row.
- **F13 issue (SD-54).** Which `maxRetries` wins (RETRY-41) unspecified. Fix with deciding input.
- **F14 issue (SD-83, §6.11).** `endOfInput()` unspecified (WHATWG discards; SSE-14 dispatches), partial BOM at EOF
  (SSE-12); #258 sentence read as "delivers one event late". Fix + tests (UTF-8 split, `EF BB` EOF, EOF inside event).
- **F15 issue (SD-42).** Base for a relative `Location` ambiguous once hops are built from Redirect's input; resolving
  against the wire URL double-applies an ATTEMPT rewrite (`/v2/v2/y`). Fix with deciding input.
- **F16 issue (§1.3, §12).** Term sweep missed #246/#297. Fix: note, six terms added, recount stated (133; 5 outside).
- **F17 issue (SD-84).** #477 (null strategy result leaks the page) is in the rewritten `PageWalker`. Folded + test.
- **F18 nit (SD-59).** "Today's rules (REDIR-1…28) hold" though REDIR-8/9 amend, REDIR-11 goes, REDIR-25 goes. Fixed.
- **F19 nit (§8.3).** "Deadline reached" → call deadline. Fixed.
- **F20 nit (§10.1).** RetryTest deadline row "delay > `remaining()`". Fixed.

Also rewrapped to 120 characters every paragraph these fixes touched (SD-22, 29, 43, 50, 55, 56, 57, 59, 83, §6.5).

## Not fixed

- **Q1 question.** RETRY-6 fixes the idempotent set as {GET, HEAD, OPTIONS, PUT, DELETE}; RFC 9110 §9.2.2 also makes
  TRACE idempotent. The design follows RETRY-6 (conservative, no wrong result); could be filed against
  `product-spec.md`.
- **Q2 question.** SD-57 bounds a shared fetch submitted to an executor by the starting caller's `remaining()`; the
  approved design §7.4 says shared fetches run "with their own timeout" and are "cancelled only when no caller is
  waiting". The result is still correct (waiters restart) but costs extra fetches, and §3 has no row for it. Left to the
  concurrency angle that owns SD-57's current text.
- Ledgers (`…-issue-ledger.md`, `…-spec-ledger.md`) do not exist in the tree; they need rows for #246, #297, #477 and
  the amendments REDIR-5, AUTH-30, ASYNC-2, RETRY-41.

## Unreached cells

Events/Monitor, Logging body observation, fork/side pipeline, adapters, allocation gate, modules and API dumps: other
angles' state; only deadline wording in them was swept (`grep -n 'DeadlineExceededException\|remaining()'`).

## Skill feedback

`correctness.md` and `conformance.md` steps fit a design review only loosely (they assume a diff and a head to probe);
the useful parts were "never accept as-on-main inside the mechanism" (found #246, #297, #477) and reading each
requirement's text (found SD-59's REDIR-6 inversion). No flaw filed (no GitHub writes this round).
