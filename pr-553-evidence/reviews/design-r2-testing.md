# design-r2 — testing angle

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`, base `a204323`. Skills loaded:
`java-sdk-reviewing-prs/references/testing.md`; `java-sdk-verifying-changes` SKILL.md and all six references.
Throwaway clone: `probes/testing-r2/repo` (a204323, scratch tests only; never pushed).

## Round-1 fixes re-checked

F1–F13, F15–F26 hold in the current text (greps for each fix's wording; F6's SD-25 (8), F7's fixture row, F8's GET-twice
row, F9/F25 `testOnJdk21`, F10 server-write observation, F11 computed cross product, F12 repro table, F16 input
classes, F22 classpath excluding both, F23 pairs, F24 fixture body). **F14 was wrong** (miss, below M1/M2).

## Probes run

| Probe | Result |
|---|---|
| §2.3 counts re-derived at a204323 (`cat … \| wc -l`, `grep -cE '^\s*@(Test\|ParameterizedTest)'`) | 22/6,995/311; 17/8,152/319; 5/1,958/80; 16/2,100/119; 9/1,325/41; 4/1,053/39; 15,199; 156/41,112; async tests 8 + 11 — all confirmed |
| Files §4.15 deletes/merges/moves | 6 files, 478 lines, 41 tests; partial: `toByteBuffer` 9, `FuturesTest` delay+interruptibleFuture 6, global-slot users 20 in 7 files |
| #476's own `ZeroReadBodyLoopTest` at a204323, then with the three loops fixed | 4/4 time out; with the fix, the Okio-adapter test (#323) still times out |
| Repros at a204323 (`R2ReproTest`, lambda transport) | #228 `X-Api-Key=secret` on B; M13 same on `ıbm.example`; #268 B got `Authorization`, `file:` aborted the walk; #244 hook ran once, replay carried credential (and the downgrade hop already carried the key); #246 `POST` + body on 303 |
| #247 (`DefaultAsyncRetryStep`, default options, real STPE) | after `cancel(true)` the backoff task stays queued, live, 86,399 s |
| #235 on OkHttp + `mockwebserver3` (`R2Repro235Test`) | after cancel the pool holds 1 connection, 0 idle; control (closed response) 1/1; fake transport: cancel never reaches the inner future, late response closed 0 times |
| `SdkInfo.sdkVersion` in tests | `unknown` in sdk-core's test task, `0.0.1-alpha.1` in sdk-transport-okhttp's |
| `ProxyOptions.fromConfiguration(Configuration.builder().build())` on this host (HTTPS_PROXY set) with `https.proxyHost` sysprop | sysprop wins |
| Kover re-sum (`contract-api-r2` no-compat root report) | SD-100/SD-102 whole-file deletions add 34 lines (all covered): deleted 1,346 (1,261), remainder 4,764 (4,554), floor 0.8 − 743/N |
| `System.gc()` + `WeakReference`, JDK 21.0.13.1 | cleared; with `-XX:+DisableExplicitGC` not cleared |
| mockwebserver3 5.0.0 API (`javap`) | `MockResponseBody.writeTo(BufferedSink)` lets a test observe the server's write failing |

## Matrix

Columns: T test fails if rule breaks; P plant in §10.6; IC input classes; D deleted/ported accounted; W wire-level; R runs on
claimed paths/toolchains; TM deterministic timing; CV coverage; I repro failing at a204323.

| Section | T | P | IC | D | W | R | TM | CV | I |
|---|---|---|---|---|---|---|---|---|---|
| §2.3 tests | — | — | — | fixed (N9) | — | — | — | — | — |
| SD-5/6 gate, §6.2.3 budget | fixed (M2) | ok | n/a | n/a | n/a | ok (JDK 21 = CI) | n/a | n/a | n/a |
| §6.1 Sender/Call/Options | fixed (N10, N11) | ok | ok | fixed (N10) | n/a | ok | ok | per class | #259 ok |
| §6.2 engine | ok | fixed (N15) | ok | ok | via contract | ok | fixed (N4, N6) | per class | #235, #247 probed |
| §6.2.3 budget table | fixed (N24 reach) | ok | n/a | n/a | n/a | ok | n/a | n/a | n/a |
| §6.3 transports, SD-104/105 | fixed (N2, N12, N13) | fixed (N2) | fixed (N2 bursts) | fixed (N12) | ok | fixed (N3) | fixed (N2) | per class | #221 restated |
| §6.4 plugin model | fixed (M3) | fixed (M3) | ok | ok | n/a | fixed (M3: kit) | ok | per class | n/a |
| §6.5 ownership | ok | ok | ok | ok | n/a | ok | ok | — | #282 restated |
| §6.6 trust | ok | ok (security r2) | ok | ok | ok | ok | ok | — | #228, M13 probed |
| §6.7 waits/fork/side | ok | ok | fixed (N25) | ok | ok | ok | fixed (N5, N25) | — | n/a |
| §6.8 Redirect | ok | ok | ok | ok | ok | ok | ok | — | #246 probed |
| §6.8 Retry | ok | ok | fixed (N22) | ok | n/a | ok | ok | — | #247 probed |
| §6.8 Auth | ok | ok | ok | ok | ok | ok | fixed (M4) | — | #244 probed |
| §6.8 Logging | fixed (N17) | fixed (N17) | ok | ok | n/a | ok | ok | — | n/a |
| §6.9 events/Monitor | fixed (M1, N21) | fixed (M1) | ok | ok | n/a | ok | ok | — | n/a |
| §6.10 paginators | fixed (N16) | ok | ok | ok | ok | ok | ok | — | #268 probed |
| §6.11 SSE | fixed (N3) | fixed (N3) | ok | ok | via contract | fixed (N3) | ok (rate reported) | — | #258 restated |
| §6.12 adapters | ok | ok | ok | ok | ok | ok | ok | — | #324 restated |
| §6.13 buffered/peek | ok | ok | ok | n/a | n/a | ok | ok | — | n/a |
| §6.15 kit / §10.2 contract | fixed (M1, N14, N20) | fixed (N14) | ok | n/a | ok | fixed (N18) | ok | fixed (N8) | n/a |
| §6.16 shrink test | ok | ok | n/a | n/a | n/a | **unreached** (r8Run) | n/a | n/a | n/a |
| SD-98 configuration | fixed (N7, N26) | ok | fixed (N26) | fixed (N7) | n/a | fixed (N7 hermetic) | ok | — | #291 restated |
| SD-99 internal tier | fixed (N13) | fixed (N13) | ok | ok | n/a | ok | n/a | — | n/a |
| SD-100/101/102/103/106 | ok | ok | ok | fixed (N9) | n/a | ok | n/a | fixed (N8 otel in Kover) | #264 restated |
| SD-107 | fixed (N1, N10) | ok | ok | fixed (N10) | n/a | ok | fixed (N6 failsafe) | — | #476 probed |
| §10.1 | fixed (N10, N12) | — | — | fixed (N7, N9, N10) | — | — | — | — | — |
| §10.3 | fixed (N2, N3, N12) | fixed | ok | — | ok | ok | ok | — | — |
| §10.4 | ok | fixed (N19) | ok | — | ok | ok | ok | — | — |
| §10.5 | ok | ok | ok | — | ok | ok | ok | — | fixed (probed rows, §B.19) |
| §10.6 | — | fixed (M1, M3, N2, N3, N13, N15, N17, N23) | — | — | — | — | ok | — | — |
| §10.7 | — | — | — | — | — | fixed (N27) | — | fixed (N8) | — |

## Findings (all fixed in the document)

Misses of round 1 (text it reviewed):
- **M1 issue** (§6.9, SD-73, §10.2, §10.6; round-1 cell §6.9 × T "fixed (F14)"): the gate pairs `monitorIdle`/
  `eventPathMonitorIdle` cannot show a payload built before `isObserved`: both sides reach the same emission sites and
  allocate it alike, and `redirectRetry`'s limit (840 B vs 280 B prototype) has room. Fix: one internal inline
  `emitIfObserved` helper, `EmitTest` with a counting factory, review grep; pairs scoped to "idle Monitor costs
  nothing"; `emit` delivers only to observing sinks (decided, rejected alternative stated); the contract case and its
  known-bad sample for unguarded plugin emission removed (unobservable); EventsTest row given a second, observing sink.
- **M2 issue** (SD-5 `eventPath`, added by F14): the scenario never reaches `SecretStripped` (Redirect removes a
  caller-set `Authorization` on every hop, REDIR-7). Fix: the request carries `Cookie`.
- **M3 issue** (§6.4, §10.6; round-1 cell §6.4 × P): `requiresSdk` rows through `build()` cannot run in sdk-core's test
  task (version `unknown`, probed), so the SemVer plant survived. Fix: comparator rows + a kit `build()` row.
- **M4 issue** (§6.8 Auth, SD-57; round-1 cell × TM "ok"): `HttpBearerAuthenticator` has no clock (base steps take
  `clock: Clock`), so refresh-ahead/expiry/pause rows could only wait in real time. Fix: the cache reads the pipeline
  clock through the `Call`.

New text since round 1:
- **N1 issue** SD-107/§10.5: #476's fourth test spins inside Okio (#323), so "all four end within 2 s" fails (probed).
- **N2 issue** SD-104: "within 1 s + 250 ms" tight wall-clock margin; no re-arm row; BYO teardown. Fixed (§10.3 rows;
  merged with the concurrency reviewer's concurrent rewrite).
- **N3 issue** SD-83: #260 stress test "on JDK 21" reached by no task. Fix: an `HttpTransportContract` case + plant.
- **N4 issue** §6.2: `WeakReference` + `System.gc()` assertion (probed: no-op under `-XX:+DisableExplicitGC`). Fix:
  recorded timers cancelled with their leaf field cleared.
- **N5 issue** ForkTest `allOf` "starves to the failsafe" waits 30 s when correct. Fix: thread-state + started flags.
- **N6 issue** "5 s guard" (×2) and #476's 2 s bound vs `bounded-test-waits`. Fix: module failsafe.
- **N7 issue** SD-98: the slot's deletion removes the hermetic seam of 20 tests in 7 files; real env is host-dependent
  (this host sets `HTTPS_PROXY`). Fix: hermetic rows via `fromConfiguration`/`resolveContained`, sysprop rows, dropped row.
- **N8 issue** §10.7: numbers predate SD-100/SD-102 deletions; `sdk-instrumentation-otel` outside the root Kover
  aggregate. Fix: 1,346/1,261, 4,764/4,554, 743/N; otel added to the aggregate (SD-102).
- **N9 issue** §2.3/§7.1: §4.15's test deletions uncounted. Fix: two rows, Tests row.
- **N10 issue** SD-107/§10.1/§6.1: `interruptibleFuture`'s two tests omitted; successor pointed at the engine, not
  `Sender`'s task future. Fix: `SenderTest` rows, §10.1 row.
- **N11 issue** §6.1: default `sendAsync`'s executor rejection → failed future untested. Fix.
- **N12 issue** §10.1/SD-105: "both selector tests" do not exist (`git grep` empty); the shared selector held through
  neither transport. Fix: contract non-proxy-host case + own test + plant per transport.
- **N13 issue** SD-99: `closeQuietly`'s Throwable change untested. Fix: `CloseablesTest` + plant.
- **N14 issue** §10.2: task-wide pinned-trace capture would fail on the kit's own pinning sample. Fix.
- **N15 issue** §6.2/§10.6: registration and delivery races at 1,000 per run catch their plants in 26–34 % and 9–24 %
  of runs (probe rates). Fix: 100,000 per run (fake transport), rows state kill expectations.
- **N16 issue** §6.10: `AsyncPaginator` no-executor throw (§8.3 break) untested. Fix.
- **N17 issue** §6.8 Logging: once-guard race and #257 held by no named test/plant. Fix: `ObservedResponseBodyTest`.
- **N18 issue** §10.2: shrink-test's contract subclass had nowhere to run (module has only `src/main`). Fix.
- **N26 issue** SD-98: boundary inputs and the per-call observation missing. Fix.
- **N19 nit** §10.4 backoff plant mechanism. **N20 nit** contract "no thread created" observes live threads only.
  **N21 nit** "a sink subscribed mid-call". **N22 nit** "seeded random" with no seam. **N23 nit** §10.6 SD-104 plant
  wording. **N24 nit** §6.2.3 table's reach unstated (the performance reviewer then updated my note's numbers to M21's
  and SD-9's class-histogram method). **N25 nit** WaitsTest clock. **N27 nit** kit's `testOnJdk21` missing from
  §10.7 and §5.1.
- **suggestion (applied)**: probed rows in §10.5's repro table and §B.19.

Counts: 23 `issue:` (4 round-1 misses), 8 `nit:`; all fixed.

## Reconciliations

- My probe appendix was first numbered B.12, then B.18; other reviewers cite §B.12 (SD-25/SD-27 race probes) and
  §B.18 (M20/M21 benchmarks) for their own, both since added, so mine is **B.19**, with no collision at the end.
- §6.2.3 "What holds this table" note: the performance reviewer updated its numbers concurrently; kept theirs.
- SD-104 test text: merged with the concurrency reviewer's rewrite (keep-alive thread, race test).

## Unreached

- `r8Run` (shrink-test keep-rule plant): not attempted; Google's Maven repository was unreachable in round 1.
- Kill rates of the engine's race plants: no engine exists; the 100,000-race counts rest on the concurrency probes'
  model rates (§B.12).
- Repros not run: #218, #220, #222, #223, #324, #221, #264, #291, #234, #238 (rows restate their issues).
- OkHttp's re-send on a dropped connection (round 1, still read from source, not probed).

No decision marked "needs maintainer confirmation" by this review. The `emit` per-sink delivery (SD-70) and the bearer
cache reading the pipeline clock (SD-57) are decided here as clarifications that make the tests able to fail.
