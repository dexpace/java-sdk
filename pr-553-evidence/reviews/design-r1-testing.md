# design-r1 — testing angle

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (system design only), base `a204323`.
Skills loaded: `java-sdk-reviewing-prs/references/testing.md`; `java-sdk-verifying-changes` SKILL.md and all six
references.

## Probes run (all outside the repository)

| Probe | Command / setup | Result |
|---|---|---|
| Test groups of §2.3 | `cat <files> \| wc -l`, `grep -cE '^\s*@(Test\|ParameterizedTest)'` over each group at `a204323` | 22 / 6,995 / 311 confirmed (= 21 test files + `StubAsyncHttpClient`); 17 / 8,152 / 319 confirmed; surviving 5 / 1,958 / **80** tests; omitted groups: LoggableResponseBodyTest + ladder/credential + tracer/metrics = 16 / 2,100 / 119; pagination over `HttpClient` 9 / 1,325 / 41; adapter suites 4 / 1,053 / 39 |
| Transport async tests | python script over `@Test` bodies naming `executeAsync\|asAsync\|AsyncHttpClient` | OkHttp 8, JDK 11 confirmed; names listed |
| Test names of every deleted/ported file | `grep -nE '^\s*fun \`'` → `probes/testing-r1/deleted-names.txt` | basis of the §10.1 behaviour table |
| `PaginatorTest` exists? | `git ls-files \| grep PaginatorTest` | no such file at `a204323` |
| Kover effect | `probes/testing-r1/tools/kover_sum.py` over the root `report.xml` of the no-compat clone of `a204323` (6,523/6,833) | deleted 1,312 lines (1,227 cov.), ported 723 (708); remainder 4,798 (4,588); floor admits new code at 0.8 − 750/N (55 % at N=3,000, 65 % at 5,000) |
| Pinned-thread trace (JDK 21.0.13.1) | `probes/testing-r1/pin/Pin.java`, `-Djdk.tracePinnedThreads=full`, `System.setOut` buffer | trace captured via redirected `System.out`; no trace for a monitor released before a park; 3 pins at one site → 1 trace (dedup per JVM) |
| JDK HttpClient native re-send | `probes/testing-r1/jdkretry/Retry.java`, raw `ServerSocket` closing after reading the request, JDK 11.0.33.1 and 21.0.13.1 | GET reaches the server twice (fresh and pooled), POST once; no setting used |
| OkHttp retry condition | read `RetryAndFollowUpInterceptor.recover`, `RealRoutePlanner.hasNext` (okhttp 5.0.0 sources in `probes/okhttp-src`) | re-send needs `retryOnConnectionFailure`, a non-one-shot body, a recoverable non-`InterruptedIOException` failure, and a route (the failed connection's route on first failure) |
| JDK-gated branch reach | `grep -nE 'javaLauncher\|tasks.test' */build.gradle.kts` | no `Test` task sets a launcher; jdkhttp tests run on JDK 11 only |
| Fixtures | read `ManualScheduler.kt` KDoc ("Not thread-safe"), `FixedClock.kt` (sleep advances instantly), `Clock.kt` (sleep interruptible), `LeakDetector.kt` KDoc (GC-dependent, "late or never") | as cited in the fixes |
| SLF4J at test runtime | `sdk-core/build.gradle.kts:29-30` | `testCompileOnly(slf4j.api)`, `testRuntimeOnly(slf4j.nop)` |
| JMH result fields | prototype `results.json` | `jdkVersion` per benchmark entry (`21.0.13.1`) |
| Close-counting bodies | `git grep -nE 'class .*(Tracking\|Counting)[A-Za-z]*Body' -- sdk-core/src/test` | 7 private copies, none in test fixtures |

## Matrix

Columns: **T** a test that fails if the rule breaks; **P** plant listed in §10.6; **IC** input classes (normal, boundary,
hostile, concurrent, cancelled, deadline-expired); **D** deleted/ported behaviours accounted; **W** wire-level
(`mockwebserver3`, recorded request); **R** runs on every claimed path/toolchain; **TM** timing deterministic; **CV**
coverage; **I** issue reproduction with a `main` control. "fixed" = finding below fixed in the document.

| Section | T | P | IC | D | W | R | TM | CV | I |
|---|---|---|---|---|---|---|---|---|---|
| §2.3 test inventory | — | — | — | fixed (F2) | — | — | — | — | — |
| §6.1 Call/Options/Chain/Sender | fixed (F16: Sender defaults untested) | fixed (merge, SD-14) | fixed (bounds, raw-type key) | ok | n/a (unit) | ok | ok (FixedClock) | per-class (F15) | n/a |
| §6.2 engine | fixed (SD-23 rows, stack depth) | fixed (F13) | fixed (F16: six classes) | fixed (F1 table) | via contract | fixed (F5 direct executor; VT only on testOnJdk21) | fixed (F6, F7) | per-class | #235, #247 fixed (F12) |
| §6.2.1 leaves | ok (race test) | ok, sharpened (barrier, 10 runs) | ok | ok | n/a | ok | fixed (F6 sync delay via clock) | — | — |
| §6.3 transports | ok | fixed (JDK≥16, OkHttp BYO, both members) | fixed (classification pairs, adaptation, interrupted thread) | fixed (19 async tests dispositioned) | fixed (F10 server-write observation) | fixed (F9 testOnJdk21 for jdkhttp) | fixed (F10 margins) | per-class | #243 ok |
| §6.4 plugin model | fixed (PLUG-16 had no test: FailureHookTest) | fixed (install order, SemVer, PLUG-16) | fixed (absent id, same instance, malformed requiresSdk) | ok (StagedSteps dropped w/ reason) | n/a | ok | ok | per-class | n/a |
| §6.5 ownership | ok | ok | fixed (exit list derived) | ok | n/a | ok | ok | — | #282 ok |
| §6.6 trust | fixed (OriginTest) | fixed (normalisation, anchor fast path) | fixed (F11) | ok | ok | ok (both drivers) | ok | — | #228, #268 fixed (F12) |
| §6.7 context/waits/fork/side | ok | fixed (MDC unconditional) | fixed (wait durations, TimedWait shapes) | ok | ok | fixed (no-SLF4J task classpath, F22) | ok | — | #374 n/a |
| §6.8 Redirect | ok | fixed (#245) | fixed (Location shapes, hop bounds, loop) | fixed | ok | fixed (both drivers) | ok | — | #218 fixed (F12) |
| §6.8 Retry | ok | fixed | fixed (per-call maxRetries, jitter, cap, throwing callbacks) | fixed (F1) | n/a (scripted) | fixed (both drivers) | fixed (F6, F7) | — | #222, #223, #236, #266, #314 fixed |
| §6.8 Auth | ok | fixed (order, single flight) | fixed (challenge shapes, repeated 401, expired token) | fixed | ok | fixed | ok | — | #220, #239, #244 fixed |
| §6.8 Logging | ok | fixed (record-as-read, secret logging) | fixed (charsets, cap bounds, throwing tracer) | fixed | n/a | fixed | ok | — | #484 noted |
| §6.8 Idempotency/UA/SetDate/ThrowOnHttpError | ok | fixed (position plants) | ok | ok | n/a | fixed | ok | — | n/a |
| §6.9 events/Monitor | fixed (F14 payload seam) | fixed (gate pair) | fixed (order, mid-call subscribe, race) | fixed (tracer/metrics dropped) | n/a | ok | ok | — | n/a |
| §6.10 paginators | fixed (F20 name) | fixed (#237) | ok | fixed (9 files) | ok | ok | ok | — | #237, #268 ok |
| §6.11 SSE | fixed (F17 #258 could not fail) | fixed | ok | ok | n/a | ok | ok | — | #258 fixed |
| §6.12 adapters | ok | fixed (coroutine cancel, Reactor per-subscription, SD-53) | fixed (race methodology) | fixed (VirtualThreadsTest dropped) | fixed (server-write) | ok (contract subclass) | fixed | — | #324 fixed (F12) |
| §6.13 buffered/peek | ok | — | fixed (N−1/N/N+1, 0, empty, null, zero-read) | ok | n/a | ok | ok | — | n/a |
| §6.15 kit | fixed (F4) | fixed (contract can fail) | fixed | n/a | ok | fixed (VT path only on testOnJdk21) | ok | ok (in aggregate) | n/a |
| §6.16 shrink | ok (r8Run plant listed) | ok | n/a | n/a | n/a | **unreached**: R8 needs Google's Maven repo | n/a | n/a | n/a |
| §6.17 gate | ok | fixed (failOnError, missing scenario, launcher) | fixed (eventPath pair) | n/a | n/a | ok (two launchers) | ok | n/a | n/a |
| §10.1 | fixed (F1) | — | — | fixed | — | — | fixed (F7 fixtures) | — | — |
| §10.2 | fixed (F4) | fixed | fixed | — | — | fixed | ok | — | — |
| §10.3 | fixed (F8, F10, F26) | fixed | fixed (F23) | fixed | fixed | fixed (F9, F25) | fixed | — | — |
| §10.4 | fixed (F3) | fixed (two plants) | ok | — | ok | ok | fixed (F3) | — | — |
| §10.5 | fixed (F11, F12) | ok | fixed (cross product) | — | ok | ok (both drivers) | ok | — | fixed (F12) |
| §10.6 | — | fixed (F13) | — | — | — | — | ok (kill rates ≥ 10 runs) | — | — |
| §10.7 | — | — | — | — | — | — | — | fixed (F15) | — |

## Findings (all fixed in the document)

- **F1 issue** (§10.1, §2.3): the deleted test volume was not accounted behaviour by behaviour, and "22 files … deleted
  in S9" contradicted the rows saying `RetryRecoveryTest`/`DefaultAsyncRetryStepTest` are "replaced" and
  `IdempotencyKeyStepTest`/`ClientIdentityStepTest` "ported" (all four are among the 22). *Fix:* a disposition-list
  rule for every deleted/ported/rewritten test file (each `@Test` by name → row / changed / dropped, diffed with `comm`),
  the fate table reworded, and a behaviour table naming the successor for each surviving behaviour of a deleted file
  (scheduler-not-sleep, scheduler rejection, zero-delay stack depth, late-response close, close-throws, real
  scheduler, throwing predicate/delay (changed), negative maxRetries (changed), interrupt-in-backoff trail, reused
  plugin budget, attempt header, totalTimeout, 408 default, recovery-chain routing, ThrowOnHttpError mapping, cancel
  rows, failed-future rows, re-proceed, handler overloads, async bearer, async instrumentation, LoggableResponseBody,
  context ids, stages, transport async tests).
- **F2 issue** (§2.3, §7.1): groups omitted — `LoggableResponseBodyTest` + ladder/credential + tracer/metrics tests
  (16 files, 2,100 lines, 119 tests), nine pagination files over `HttpClient` (1,325 / 41), adapter suites
  (1,053 / 39); the surviving row's test count was "—" (80). *Fix:* rows added; §7.1 Tests row updated.
- **F3 issue** (§10.4): the no-thread-held test sampled every 10 ms against real 1 s phases and classified samples by
  time (flaky), and listed one plant for a two-phase claim. *Fix:* `ManualScheduler` + latch-held headers, assertions
  taken while each phase is held, two plants.
- **F4 issue** (§10.2): contract cases had no observation mechanism; thread count before/after is noisy; `LeakDetector`
  is GC-dependent; the pinned-thread check reaches only monitors held across a park and dedups per JVM (B.9); nothing
  showed the contract can fail; subscribers unspecified. *Fix:* case → mechanism table, `ThreadGroup`, close-counting
  bodies, task-wide stdout capture, known-bad sample plugins, named subscribers.
- **F5 issue** (SD-26, §6.2.2, §6.2 tests): "never on a transport's or the scheduler's thread" is false for the direct
  executor that EngineTest's own grid names; the dispatch test could not pass there. *Fix:* SD-26/PIPE-58 scoped; the
  dispatch test asserts per executor kind. Reconciled with another reviewer's SD-26 rewrite ("the one place" wording).
- **F6 issue** (§6.2.1, SD-25): sync backoff used the driver's timed park (real time); a `FixedClock` cannot drive it,
  so sync `RetryTest` rows would wait out delays. *Fix:* `delay` uses the pipeline clock's `sleep` in a blocking region
  unless async with a scheduler; SD-25 (8) with rejected alternative. Within approved design §7.2.
- **F7 issue** (§10.1): `ManualScheduler` is single-threaded by its KDoc and not clock-coupled. *Fix:* lock, cancel
  support, `FixedClock` coupling.
- **F8 issue** (§10.3, SD-31): "connection reset → one attempt" fails on the JDK transport: `java.net.http` re-sends an
  idempotent GET once (B.10); the OkHttp row did not name an input on which OkHttp re-sends. *Fix:* row pins GET 2 /
  POST 1 on JDK and names OkHttp's condition and plant; SD-31 documents the JDK re-send; B.10 added.
- **F9 issue** (§10.3, §6.3): SD-32's `≥ 16` branch ran in no test (jdkhttp tests on JDK 11 only). *Fix:*
  `testOnJdk21` in `sdk-transport-jdkhttp` filtered to the contract (rest stays #503).
- **F10 issue** (§10.3): "within 500 ms + 250 ms" is a tight wall-clock margin; "server sees the connection closed"
  had no mechanism. *Fix:* lower bound + server hold; server's streaming write failing as the wire observation.
- **F11 issue** (§10.5): rows sampled #514's table it claims to close. *Fix:* the three axes as a computed cross
  product (carrier list checked against the tree) plus rows for #244's scenario, return to the trust root,
  `trustOrigin` cookies, paginator over the empty pipeline.
- **F12 issue** (§10.5): #218, #220, #223, #324 had no named test; no "fails at `a204323`" control. *Fix:* repro table
  with each issue's input, `main`'s observed failure, and successor test.
- **F13 issue** (§10.6): ~30 critical rules had no plant (fast path 2, anchor fast path, MDC, handshake converse,
  merge, attempt/hop, SD-14, SD-23, PLUG-16, install order, SemVer, origin, auth order, single flight, #245,
  record-as-read, secret logging, idempotency/ThrowOnHttpError positions, #258, #237, SD-53, coroutine/Reactor, JDK≥16,
  OkHttp BYO retries, gate reach ×3, contract can fail, both transport members). *Fix:* rows added; race rows
  sharpened (barrier, ≥ 10 runs).
- **F14 issue** (§6.9, SD-5/6/73): "a payload factory counting invocations" needs a seam the design lacks; `monitorIdle`
  reaches only call/attempt events. *Fix:* `eventPath`/`eventPathMonitorIdle` pair; review grep for Auth's sites.
- **F15 issue** (§10.7, §11): the 80 % aggregate admits new code at 55–65 %. *Fix:* estimate with commands; per-class
  review; risk row rewritten.
- **F16 issue** (§6.1, §6.2, §6.4, §6.7, §6.8, §6.13): tests named by example, not input class; `Sender` defaults and
  PLUG-16 had no test. *Fix:* input classes added to each list; `SenderTest`, `FailureHookTest`, `OriginTest`.
- **F17 issue** (§6.11): the #258 test as worded passes with an in-memory source whether or not the bug is fixed.
  *Fix:* feed/withhold and a source that fails if read again.
- **F18 issue** (§6.5, §10.2): `LeakDetector` used as an assertion. *Fix:* close-counting bodies only.
- **F19 issue** (SD-23, §8.3): `RetryDelay` absent from SD-23; three old behaviours changed silently (predicate wrap,
  delay fallback, negative maxRetries clamp). *Fix:* SD-23 names `RetryDelay` and the old behaviour; two §8.3 rows.
- **F20 nit** (§6.10): `PaginatorTest` does not exist. *Fix:* the real files named.
- **F21 nit** (§7.1): Tests row omitted the 16 extra deleted test files. *Fix:* updated.
- **F22 nit** (§6.7): "a test task with `slf4j-api` excluded" — runtime also carries `slf4j-nop`. *Fix:* classpath
  excludes both; one test class.
- **F23 issue** (§10.3): classification row lacked the pairs two rules match (timeout on an interrupted thread,
  OkHttp's `InterruptedIOException("timeout")`, deadline-abort vs cancel). *Fix:* pairs added (SD-27's deadline flag
  rule was already fixed by another reviewer; the row now holds it).
- **F24 issue** (SD-76): the kit "built on test fixtures" has no close-counting body there (7 private copies). *Fix:*
  moved into fixtures.
- **F25 issue** (§10.3): `testOnJdk21` would hang on JDK 21's `HttpClient.close()` with open bodies (#242). *Fix:*
  close order and bounded teardown.
- **F26 issue** (§10.3): no row for the #134 mechanism (synchronous adaptation/dispatch failure through the stage) or
  for `executeAsync` on an interrupted thread, both carried by deleted async tests. *Fix:* rows added.

Counts: 23 `issue:`, 3 `nit:`; all fixed.

## Not fixed / unreached

- **Unreached:** `r8Run` (Google's Maven repository unreachable here), so the keep-rule plant cannot be checked.
- **Unreached:** "fails at `a204323`" for each repro in the new §10.5 table: not run here; the inputs come from the
  issues' own confirmed scenarios. The builder runs them (the document now requires it).
- **Unreached:** OkHttp's re-send on a dropped connection was read from source, not probed with `mockwebserver3`.
- **Unreached:** whether `sdk-core`'s whole suite passes on JDK 21 — avoided by filtering `testOnJdk21` (#523 stays).
- **Unreached:** whether escape analysis removes an unguarded payload allocation (SD-73 now says either outcome is fine).
- **Follow-up for the issue ledger** (no GitHub writes here): the JDK client's idempotent re-send on a dropped
  connection (B.10) is a TRANSPORT-35 exception like #274 and may deserve its own issue.

No decision marked "needs maintainer confirmation" by this review. The sync-backoff change (F6) stays inside approved
design §7.2 ("without [a scheduler] they block the current engine thread").
