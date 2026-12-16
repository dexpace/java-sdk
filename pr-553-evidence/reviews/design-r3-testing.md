# design-r3 — testing angle

Documents: the system design, the issue ledger and the spec ledger under `docs/superpowers/specs/`, base `a204323`,
committed state `2a7fbdc` (round 1 ended at `c7a7fdc`). Skills loaded: `java-sdk-reviewing-prs/references/testing.md`;
`java-sdk-verifying-changes` SKILL.md and all six references. Throwaway clone: `probes/testing-r3/repo` (`a204323`,
scratch tests only, never pushed; `git status` there lists only the scratch test files).

## Probes run (all at `a204323`, scratch tests, `./gradlew --offline :<module>:test --tests '<FQCN>' --rerun`)

| Probe | Result |
|---|---|
| #245 `DefaultRedirectStep`, 302 → `file:///etc/passwd`, lambda client | transport received `file:/etc/passwd`, `IllegalArgumentException` surfaced, 302 body closed once — reproduces |
| #239 `BearerTokenAuthStep`, 401 with `Basic` line then `Bearer error=…` line | 401 returned, 1 request, 1 fetch — reproduces |
| #237 `AsyncPaginator.collectAllAsync()` cancelled with page 1 pending | page-1 future not cancelled; page 2 requested after cancel — reproduces |
| #259 `interruptibleFuture` on a direct executor from an interrupted thread | flag false afterwards — reproduces |
| #220 `AsyncAuthStep` challenge hook returning a one-shot (non-`mark`) body | 2 requests, 401 closed once, future failed with "writeTo was already called" — reproduces |
| #221 JDK transport (JDK 11.0.33), 1 s `timeout`, body throttled 5 B / 3 s | 10 bytes read at 3,114 ms, no exception — reproduces |
| #276 OkHttp `executeAsync` ×6 to one host, server holds until all six or 3 s | 5 arrived at 2 s, 6th after holds, 3,217 ms — reproduces |
| OkHttp 5.0.0: application interceptor holds response until `call.isCanceled()`, cancel at 300 ms | `execute()` throws `IOException: Canceled` (OkHttp closes the response itself) |
| Managed `OkHttpTransport` + proxy credentials, plain `http` via proxy answering 407 then 200 | 2nd request carries `Proxy-Authorization: Basic …`, 200 returned |
| OkHttp 5.0.0 `retryOnConnectionFailure` on/off, GET and POST, `onResponseStart(CloseSocket())` | fresh connection: reached 1 either way; pooled connection: 2 with on (re-send answered 200), 1 with off |
| Google Maven (`dl.google.com`) for `r8Run` | proxy 403: still unreachable |

## Matrix

Columns: T test fails if rule breaks; P plant in §10.6 (and would turn the test red, not shared by both sides); IC input
class; TR spec-ledger traceability; I issue-ledger proof (reproduction at `a204323`); R runs where claimed.

| Rows (rules changed since round 1, ledgers) | T | P | IC | TR | I | R |
|---|---|---|---|---|---|---|
| SD-25 (6) leaf re-read | ok | ok (model B rate) | ok | n/a | n/a | ok |
| SD-25 (7) timer release | ok | ok | ok | CALL-9 ok | #247 ok | ok |
| SD-27 hook field | ok | ok (model C) | ok | CALL-7 fixed (throwing hook) | n/a | ok |
| SD-27 delivery flags word | ok | fixed (F1) | ok | ASYNC-20 ok | n/a | ok |
| SD-27 "delivered" | ok | ok | ok | ASYNC-4 ok | n/a | ok |
| SD-27 region exit under lock | fixed (F2: race count) | fixed (F2) | ok | ASYNC-4 ok | n/a | ok |
| SD-27 table-lock registrations | ok | ok | ok | CALL-12/14 fixed (CALL-14) | n/a | ok |
| SD-27 cancel never interrupts itself (concurrency reviewer, this round) | ok | ok (their row) | ok | PIPE-59 ok | n/a | ok |
| SD-26 rejection unwind | ok | ok | ok | PIPE-58 ok | n/a | ok |
| SD-40 origin, authority scan, two `@` | ok | fixed (F3, per-arm) | ok | TRUST-1 ok | M13/M15 ok | JDK 8 task ok |
| SD-41 shared query-name comparison | fixed (F4) | fixed (F4) | fixed | TRUST-2, OBS-12 ok | #228 ok | ok |
| SD-41/SD-44 paginator strip | fixed (F5) | fixed (F5) | fixed | TRUST-9, PAGE-37 fixed | #268 ok | JDK 8 task |
| SD-42 relative Location | fixed (F12) | fixed (F12) | ok | TRUST-7, REDIR-14 fixed | n/a | ok |
| SD-31 proxy guard | fixed (F6, 2nd arm) | fixed (F6) | ok | TRANSPORT-30 ok | M17 ok | ok |
| SD-30 watchdog `exit()` branch | fixed (F10) | fixed (F10) | ok | TRANSPORT-31 ok | n/a | direct call |
| SD-30/31 dropped connection row | fixed (F14) | fixed (F14) | fixed | TRANSPORT-35 ok | n/a | probed |
| SD-32 single hook (other reviewer, this round) | ok | ok | ok | TRANSPORT-7 ok | #243 restated | ok |
| SD-52 side requests | ok | fixed (F9) | ok | CALL-13/14, RETRY-13 fixed | n/a | ok |
| SD-57 token cache clock | ok | fixed (F7) | ok | AUTH-44 ok | #239 probed | ok |
| SD-62 Logging at NONE | fixed (F11) | fixed (F11) | ok | OBS-34/45 fixed | n/a | ok |
| SD-63/64 logging | ok | ok | ok | BODY-38, OBS-37/42 fixed | #107/#108 restated | ok |
| SD-70/73 event guard | ok | ok | ok | EVT-1/3/7/9 fixed, REDIR-30 fixed | #230/#313 ok | ok |
| SD-69 metrics recipe | fixed (F16e) | n/a | n/a | OBS-32, EVT-13 fixed | #263 fixed (F17) | ok |
| SD-39 `requiresSdk` | fixed (F13) | ok | ok | PLUG-8 ok | n/a | kit task |
| SD-104 watchdog | ok | fixed (F8) | ok | TRANSPORT-37 ok | #221 probed | ok |
| SD-5/6/9 gate budget (M22, this round) | ok | ok | n/a | NFR-18 ok | n/a | JDK 21 |
| §6.1–§6.4 caller types, plugin model | ok | ok | ok | fixed (F16a,c,g) | #259 probed | ok |
| §6.12 adapters | ok | ok | ok | fixed (F16b) | #270/#271 fixed (F17) | ok |
| §6.13 buffered/peek | ok | ok | ok | fixed (F16g) | n/a | ok |
| Spec ledger §2 amended rows (165) | — | — | — | fixed where unnamed (F16) | — | — |
| Spec ledger §3 new rows (118) | — | — | — | fixed where unnamed (F16); NFR-20 text (F15) | — | — |
| Issue ledger proof column | — | — | — | — | fixed (F17, F18, F19) | — |
| §6.16 shrink test | ok | ok | n/a | NFR-8 ok | n/a | **unreached** (r8Run: `dl.google.com` 403) |

## Findings (all fixed in the documents)

Rules changed or added since round 1, and round-1 misses:

- **F1 issue** (§10.6, SD-27 delivery row): the plant was one-sided ("check the abort flag, then set done with a plain
  write") while the 100,000-race counts and the "killed in each of 10 runs" rest on §B.12 (D)'s two-sided model; a
  one-sided plant has an unmeasured, plausibly lower rate. Fix: the plant is (D)'s model, the row says so.
- **F2 issue** (§10.6, §6.2 Tests, SD-27): "a thread whose exit CAS fails leaves under the table's lock" had no plant,
  and the poisoning test's race form named no race count. Fix: plant row (leave without the lock; rate is the result,
  since §B.12 (A) measured only the correct protocol); race form 100,000 races per run.
- **F3 nit** (§10.6, SD-40): the authority rule's two arms (character set, more than one `@`) shared one plant. Fix:
  per-arm plant, the second held by `OriginTest`'s `a@b@` row and §10.5's two-`@` target.
- **F4 issue** (§6.8 LoggingTest, §6.9 EventsTest, §10.6; SD-41's "one function" for allow-list, log and event
  redaction and the check): only the check's caller was planted. A plant in the shared function changes both sides of
  the comparison and proves nothing, and a variant row without allow-listing passes under any plant (a non-allow-listed
  value is redacted anyway). Fix: variant-spelling rows that allow-list `api_key`; plant "redactor matches registered
  names exactly while the allow-list keeps the shared comparison".
- **F5 issue** (§10.5, §10.6; SD-41/SD-44): the paginator's own userinfo strip and origin judgement, the only defence
  behind a lambda `Sender`, were held by no row (the M15 row runs through a pipeline, which masks a paginator bypass).
  Fix: two-`@` userinfo and `\` link variants on the lambda-`Sender` row; plant row.
- **F6 issue** (§10.3, §10.6; SD-31): the proxy guard's second arm (a route with no tunnel) had no test; the plant
  "answer only a `CONNECT`'s 407" survived (no OkHttp proxy-auth test exists at `a204323`). Fix: plain-`http` proxy row
  (managed and BYO) and plant; `a204323`'s behaviour probed.
- **F7 nit** (§10.6; SD-57 clock): no plant; the row now states that its `FixedClock` must start far from system time.
- **F8 nit ×2** (§10.6, SD-104): the context-class-loader rule had no plant; the `available()` "arms nothing" rule had
  no test. Fix: plant row; `IdleTimeoutInputStream` row over a stub with positive and zero `available()`.
- **F9 nit** (§10.6; SD-52 (3), round-1 rule): side Redirect's no-body rule had no plant. Fix: plant row.
- **F10 issue** (§6.3 Tests, §10.6; SD-30, round-1 rule missed by rounds 1–2): "watchdog fired after `execute()`
  returned → close and fail" had no test. Probe: OkHttp itself throws `IOException: Canceled` when cancelled before the
  chain returns, so only a race reaches the branch. Fix: direct-call test of the step after `exit()`, plant, probe in
  §B.19.
- **F11 issue** (§6.8 LoggingTest, §10.6; SD-62): the deciding input (plugin NONE, call options HEADERS → logged) had
  no test; dropping the stage at `build()` survived. Fix: row and plant.
- **F12 issue** (§6.8 RedirectTest, §10.6; SD-42/TRUST-7/REDIR-14): the `/v2` deciding input had no test; resolving
  against the wire URL survived (#228 rows catch only the `response.request` plant). Fix: row and plant.
- **F13 nit** (§6.4 Tests, §10.6; SD-39): the kit row required `0.0.1` literally and flips to a failure at the `0.0.1`
  release. Fix: requirement derived from `SdkInfo.sdkVersion`.
- **F14 issue** (§10.3 dropped-connection row, §10.6; round-1 claim from source, unreached in round 2): probed OkHttp
  5.0.0 re-sends only over a reused connection, so on a fresh one the plant "leave `retryOnConnectionFailure` on" left
  the row green. Fix: the row's input is a pooled connection; probe in §B.19.

Traceability (spec ledger → design §10):

- **F15 issue** (spec ledger NFR-20): demanded a known-bad sample per case for both contracts; the design builds them
  only for plugin cases a plugin's code can break (§10.2), the rest held by planted defects. Fix: NFR-20 narrowed to
  the design's decision.
- **F16 issue ×8** (new §10.8, §6.3, §6.8, §6.9, §10.5): requirements whose conformance note no named test drove:
  (a) SEAM-11/16, ASYNC-17, ASYNC-1, TRANSPORT-23, SEAM-12, ASYNC-22, TRANSPORT-5; (b) ASYNC-10/19/21/24/26, SSE-39;
  (c) PIPE-44/45/46/47/50/56, RETRY-45, AUTH-27, REDIR-24; (d) CALL-1/7/11/13/14/17/18, ASYNC-9, AUTH-30;
  (e) OBS-23/26/32/34/37/42/45, BODY-29/38, EVT-1/3/7/9/13, REDIR-21/30; (f) RETRY-1/13/39/49, XCUT-4/5/7;
  (g) CFG-20/21, BODY-4/39/40, PIPE-54, HTTP-34, PLUG-4/12/13; (h) AUTH-9/39/43, XCUT-14, TRUST-4, PAGE-23/37.
  Fix: rows in the component tests and §10.8; PIPE-61, TRUST-6 (documentation) and EVT-10 (unbuilt MAY) named as the
  exceptions.

Issue-ledger proofs:

- **F17 issue** (issue ledger §13.1, §13.4): 9 fixed rows (#260, #266, #270, #271, #282, #283, #297, #312, #477) and 9
  moot rows with a successor (#219, #252, #263, #279, #281, #285, #318, #320, #487) lacked the `a204323` behaviour the
  Proof column requires. Fix: "At `a204323`" clauses from each issue's own scenario; `MonitorRecipeTest` named for #263.
- **F18 issue** (issue ledger #312): "a throwing tracer ends no call" contradicted OBS-20/OBS-30. Fix: reworded.
- **F19 nit** (§10.5): "each issue closed as fixed or moot has a reproduction … and a successor" was false for #292,
  #294, #325. Fix: scoped.
- Recorded (no defect): seven reproductions and three native probes in §10.5's tables and §B.19.

Counts: 20 `issue:` (F16 counted as 8), 7 `nit:` (F8 as 2); all fixed. No decision marked "needs maintainer
confirmation".

## Reconciliations

- Other reviewers edited SD-27 (self-interrupt rule, with its own plant row), SD-32 (one hook per attempt) and the M22
  gate figures during this round; my rows sit beside theirs and none conflicts. The JDK one-hook rule (24 B per call,
  which the gate's one-hook fake never prices) is held by no test; left to that change's reviewer.

## Unreached

- `r8Run` and the plugin-SPI keep-rule plant: `dl.google.com` refused by the proxy (403).
- Kill rates of every engine plant: no engine exists; the new region-exit plant's rate is unmeasured by design.
- Reproductions not run: #218, #222, #223, #324, #264, #291, #234, #238 and the issue-ledger rows restated in F17.

## Skills

`java-sdk-verifying-changes` helped: `mutation.md#plant-a-bypass-in-each-caller` found F4/F5, and
`kill-rate-for-a-scheduled-detector` found F1/F2. Its "a plant both sides share proves nothing" idea is only implicit
(in `mismatched-pair-after-widening`); F4's first draft fell into it. No skill flaw needing an issue was observed.
