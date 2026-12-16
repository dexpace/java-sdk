# Pipeline plugins — system design for the single redesign pull request

**Date:** 2026-12-16 · **Checked against:** `a204323` (`origin/main`) · **Status:** draft for maintainer approval ·
**Tracking:** #552 (refactoring existing code) and #524 (pipeline plugins redesign) · **Refines:**
`docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md` (the *approved design*, approved 2026-12-14, written
against `941cb74`)

This document turns the approved design into something one pull request can be built from without further questions. It
cites the approved design by section (`approved design §7.4`) rather than copying it, and restates a section only where
this document changes it; every change is listed in §3 with its evidence. Two companion ledgers are written from this
document: `2026-12-16-pipeline-plugins-issue-ledger.md` (every issue's verdict) and
`2026-12-16-pipeline-plugins-spec-ledger.md` (every requirement's verdict and amended text). This document keeps only
the summaries and the decisions those ledgers derive from.

Decisions are numbered `SD-1` onward (§4). A decision marked **needs maintainer confirmation** is still made, with the
recommended answer; the build of the part it governs waits for the confirmation. Seven are so marked: SD-3 (the spike
folded into the foundation slice), SD-6 (the 160 B margin), SD-31 (BYO clients' native redirects), SD-58 (`HttpTracer`
deleted), SD-60 (the auth descriptor ladder deleted), SD-69 (the metrics SPI deleted) and SD-82 (Reactor `Context` not
mapped). A builder who finds a decision wrong on
real input stops that part and reports the input, the observed and the expected result and the options; the decision is
changed here before the part is built on
(`.claude/skills/java-sdk-planning-work/references/large-changes.md#decisions-made-before-the-build`).

Revision facts: `git log --oneline 941cb74..a204323 | wc -l` → 10 commits separate the approved design's base from this
one. Main code they changed and that this document re-checked: `InstrumentationEmitter.kt` (new, #144),
`LeakDetector.kt` (new, #151), the JDK transport's body publishers and failure mapping (#141), `DefaultRedirectStep.kt`,
`LoggableResponseBody.kt`, `ResponseBody.kt`, `SseStream.kt`, `Configuration.kt` (`git diff --name-only 941cb74..a204323
-- 'sdk-*/src/main'`).

---

## 1. Scope

### 1.1 What the pull request delivers

One pull request that lands, at its final head:

1. The whole pipeline plugins redesign: #525 to #549 except #526's throwaway prototype (SD-3) — one plugin model, one
   `suspend` engine (stdlib intrinsics only) serving blocking, `CompletableFuture`, coroutine, Reactor and Netty
   callers, transport SPI v2 on both transports, runtime-owned slots, trusted origins and the secret check, the built-in
   plugins, events and `Monitor`, paginators on `Sender`, the push SSE parser, rewritten adapters, the allocation gate,
   the plugin and transport conformance kit, the SPI stabilisation flag, and the spec and docs rewrite.
2. Every issue #552 sections 2 and 4 assign to a redesign issue, folded into the code that issue rewrites, and the one
   section-3 issue #552 assigns (#442).
3. The deletion of the old runtime (§7), so no old package, bridge, copy or temporary package is left at the head.

Not in the pull request: the design files themselves (SD-96), and anything §1.4 names.

### 1.2 Issue groups (summary; per-issue verdicts in the issue ledger)

| Group | Issues | Verdict at merge |
|---|---|---|
| Redesign issues | #525, #527–#549 | Closed by the PR except #547 (kit built, publication waits on #457: SD-77) |
| Spike | #526 | Answered by the foundation slice, closed by comment with its numbers, not by keyword (SD-3) |
| Tracking | #524, #552 | #524 stays open until #547 and #526 close; #552 body updated, stays open for the partial issues |
| #552 §2 settled | #443, #444, #445, #446, #447, #471, #472 | Closed |
| #552 §2 settled with a remainder | #459 (Netty deletion, declined by approved design §10.1), #467 (`Configuration`-sourced defaults, not designed here: SD-98) | #459 closed after merge by comment recording the decline; #467 left open with its remainder |
| #552 §2 partly adopted | #448, #453, #455, #458, #460, #463, #464, #468, #469, #470 | Referenced, never by closing keyword or sidebar link; remainder stated in each |
| #552 §3 trimmed | #339, #346, #347, #353, #361, #365, #366, #396, #420, #479 | #339 and #366 closed (folded into ThrowOnHttpError and the SPI audit, SD-68, SD-75; #366's metrics half is moot, SD-69); #361 moot (provider deleted); #365 closed if SD-58 is confirmed; #420 partly (items 1–3 done or moot, item 4 open); #346, #347, #353, #396, #479 untouched and left open (their sites are not rewritten) |
| #552 §3 kept open | #374, #442 | Both closed: #374 by SD-49 (`MdcSnapshot` becomes internal with save-and-restore), #442 by SD-86 |
| #552 §4 folds | #341, #343, #379, #394, #401, #405, #406, #412, #414, #424 | Closed inside the code that rewrites them |
| Bugs the approved design resolves | #228 (critical), #324; moot #218, #220, #222, #223, #235, #247 | Closed, each with its proving test (§10.5); the six moot ones by keyword, since the diff deletes or replaces the defective code |

Issues the pull request advances without finishing, what each keeps, and what happens to it after merge ("declined"
means the approved design rejects the remainder, so the issue is closed by a comment that records it):

| Issue | Remainder |
|---|---|
| #338 | contradictions in sections this PR does not rewrite (BODY-9, SSE-14/16, PAGE-10, CFG-32, §5 `IO-*`, OBS-32's unit) |
| #420 | item 4 (`Futures.failed`, `Futures.delay` simplifications) |
| #448 | deleting the opt-in read-ahead, which the approved design §7.3 keeps: declined |
| #453 | `BufferedSource.slice`, `FileRequestBody.toByteBuffer` and its zero-copy KDoc, `IoProvider.underlying` (all #474-adjacent) |
| #455 | shared outbound-header and response-assembly helpers, a published transport kit, test deduplication (#390–#392) |
| #458 | renaming `HttpClient` to avoid `java.net.http.HttpClient`; a body-read limit setting (#221) |
| #459 | deleting `sdk-async-netty`, which the approved design §10.1 keeps: declined |
| #460 | closes if SD-60 is confirmed; otherwise the descriptor ladder's deletion |
| #463 | a client-credentials credential (belongs in an OAuth module, closed #32) and a public caching wrapper |
| #464 | whether to delete Digest and the `ChallengeHandler` family |
| #467 | `Configuration`-sourced defaults, the global `Configuration` slot, the `LOG_LEVEL` and `MAX_RETRY_ATTEMPTS` keys, `fromConfiguration(key, source)` (its transport `followRedirects` overlap is done by SD-31) |
| #468 | deleting `TraceIdType` and the trace value classes (#264), an OpenTelemetry module (#213) |
| #469 | an internal API tier, data classes, constructor and builder naming, Kotlin types elsewhere in the Java API |
| #470 | dropping `generics`, splitting `util`, `errors` and `internal` packages, `Clock` to `config` |

### 1.3 The 184 open issues neither #524 nor #552 lists

The tracker sweep of 2026-12-16 (§12) found 184 open issues that match a redesign term and are mentioned by neither
tracking issue nor the approved design. They are treated in three classes; the issue ledger holds the row for each.

| Class | Treatment | Examples (full lists in the issue ledger) |
|---|---|---|
| Moot by deletion | Listed for closure after merge, each comment naming the deleted symbol | #219, #225, #234, #238, #252, #259, #265, #279, #281, #285, #316, #317, #318, #320, #325, #487, #488; #292, #356, #360 only if SD-60 is confirmed; #294 (SD-61) |
| Defects in mechanisms the PR rewrites | Constraints the new code must meet; each has a proving test in §10.5 and closes with the PR | #27, #107, #108, #236, #237, #239, #243, #244, #245, #248, #249, #254, #257, #258, #262, #266, #268, #270, #271, #276, #282, #283, #284, #312, #314, #397 |
| Unaffected or deliberately left | Untouched; the PR body names the ones a reader might expect closed, with the reason | #221 (body-read limit: SD-29), #255 (`throwOnError` not rewritten), #274 (OkHttp's 503 follow-up: no client setting controls it, SD-31), #305, #322, #338 (only its rows in rewritten sections are settled), #505 (SD-87), and the 90-odd build, serde, I/O, codegen and Digest issues |

Test-gap issues (#331–#335, #484, #514) are classed by whether the new suites carry their scenarios; #514's carrier ×
re-aiming-path table is the security suite of §10.5 and closes with it.

### 1.4 Out of scope (stated here and at the code)

| Left out | Why | Where it is stated |
|---|---|---|
| Body and I/O model (#474), SLF4J packaging (#473) | Open decisions; the push SSE parser is the one hedge (SD-83) | `ServerSentEventParser` KDoc, PR body |
| Exception model (#449), serde (#456), pagination engine beyond `Sender` (#461, #462) | Approved design §2 non-goals | PR body |
| Hedging, `race`, a `suspend` interceptor, dependency version ranges, plugin background tasks, transport connection events, `Monitor` async delivery | Approved design §13, SD-72 | `HttpPlugin` and `Monitor` KDoc |
| Publishing `sdk-plugin-testing` | #457's support matrix is its prerequisite (approved design §10.3) | module build script, #547 |
| Digest and the `ChallengeHandler` family (#464) | Undecided by the maintainer; not on the pipeline path | PR body |
| Reactor `Context` → thread-local mapping | Needs a key mapping the SDK cannot know (SD-82) | `ReactorAdapters` KDoc |
| `Configuration`-sourced default timeouts (#467 comment) | Not designed by the approved design (SD-98) | #467 stays open |
| Body-borne secrets added by third-party handlers | The secret check covers headers and query parameters (SD-41) | `HttpPipelineBuilder.secretHeader` KDoc |

---

## 2. Measurements at base

Every number below was derived at `a204323` by the command beside it, run from the repository root unless it says
otherwise. Paths under `sdk-core` abbreviate `sdk-core/src/main/kotlin/org/dexpace/sdk/core` as `core/`.

### 2.1 Code the PR deletes, ports and rewrites

| Set | Files | Raw lines | Command |
|---|---|---|---|
| Deleted (approved design §12 list, in `sdk-core`) | 44 | 5,611 | `cd core && cat http/pipeline/{Stage,StagedSteps,HttpStep,PipelineNext,PipelineCallState}.kt http/pipeline/Async*.kt http/pipeline/steps/{AuthStep,RedirectStep,RetryStep,InstrumentationStep,AsyncAuthStep,AsyncRetryStep,AsyncBearerTokenAuthStep,AsyncThrowOnHttpErrorStep,DefaultAsyncInstrumentationStep,DefaultAsyncRetryStep,CrossOriginRedirectMarker}.kt client/AsyncHttpClient.kt http/context/*.kt $(find pipeline -name '*.kt') \| wc -l` |
| Ported to plugins (file leaves `http.pipeline*`) | 19 | 3,145 | `cat http/pipeline/HttpPipeline{,Builder}.kt` plus the 17 `http/pipeline/steps` files named in §7.2 |
| Deleted minus code whose logic is ported (retry math 844, `IdempotencyKeyStep` and `ClientIdentityStep` 464) | 39 | 4,303 | the first list without those five files |
| Rewritten in place | 9 | 1,467 | `client/HttpClient.kt`, `http/request/RequestOptions.kt`, `operation/OperationParams.kt`, `pagination/{Paginator,AsyncPaginator,PageWalker}.kt`, `http/sse/ServerSentEventReader.kt`, `instrumentation/MdcSnapshot.kt`, `auth/BearerTokenProvider.kt` |
| All of `http/pipeline` and `steps` | 42 | 5,764 | `cat $(find core/http/pipeline -name '*.kt') \| wc -l` |
| `sdk-async-virtualthreads` main | 2 | 208 | `git ls-files 'sdk-async-virtualthreads/src/main/*.kt' \| xargs cat \| wc -l` |
| OkHttp hand-written async path | — | 147 | `OkHttpTransport.kt` lines 150–265, 289–300, 615–633 |
| `sdk-core` main, whole | 193 | 25,402 | `find core -name '*.kt' \| xargs cat \| wc -l` |

The approved design's "roughly 4,400 raw lines" (§12) matches only the third row; the literal §12 list is 5,611 lines
(5,868 at `941cb74`). §3 records the correction.

### 2.2 Public API

| Fact | Value | Command |
|---|---|---|
| `sdk-core.api` class entries / member lines | 324 / 2,185 | `grep -cE '^(public\|protected)' sdk-core/api/sdk-core.api`; `grep -cE '^\s+(public\|protected)' …` |
| Entries in the deleted set (types / members) | 57 / 335 | the deleted files' declarations matched to dump classes |
| Entries leaving `http.pipeline*` (deleted + ported) | 87 / 549 | same, deleted ∪ ported |
| `$DefaultImpls` classes | 16, all in `sdk-core` | `grep -c '\$DefaultImpls {' */api/*.api` |
| `HttpClient { … }` SAM literals the SPI flip breaks | 162 (124 in `sdk-core`) | `grep -rnE 'HttpClient \{' --include=*.kt . \| wc -l` |
| Other modules' dumps naming deleted or rewritten core types | coroutines 5, netty 4, reactor 4, virtualthreads 3, jdkhttp 3, okhttp 3, okio3 0, jackson 0 | `grep -cE 'AsyncHttpClient\|AsyncHttpPipeline\|http/pipeline/\|http/context/\|core/pipeline/\|MdcSnapshot\|RequestOptions\|client/HttpClient' <m>/api/*.api` |
| Effect of `-jvm-default=no-compatibility` | `sdk-core.api` −106 lines, `sdk-io-okio3.api` −1; 16 `$DefaultImpls` and 17 inherited bridges gone; all tests pass; aggregate line coverage 94.96 % → 95.46 % | §B.4 probe |

### 2.3 Tests

| Group | Files | Lines | Test methods |
|---|---|---|---|
| Subject is deleted code (`AsyncHttpClientTest`, the four context tests, `AsyncHttpPipelineTest`, `StagedStepsTest`, the async step tests, the recovery-layer tests, `RetryDefaultsReconciliationTest`, …) | 22 | 6,995 | 311 |
| Subject is ported code (`RetryStepTest` 2,232, `RedirectStepTest` 1,346, `InstrumentationStepTest` 1,117, `AuthStepTest` 1,035, `HttpPipelineTest` 872, …) | 17 | 8,152 | 319 |
| Surviving code's tests that use deleted or ported types (`AsyncPaginatorTest`, `LeakDetectionEndToEndTest`, `OperationParamsTest`, `HttpClientCloseTest`, `PaginatorOptionsTest`) | 5 | 1,958 | — |
| All Kotlin tests under `http/pipeline`, `pipeline`, `http/context`, `client` | — | 15,199 | `find sdk-core/src/test/kotlin/org/dexpace/sdk/core/{http/pipeline,pipeline,http/context,client} -name '*.kt' \| xargs cat \| wc -l` |
| All `sdk-core` test and test-fixture sources | 156 | 41,112 | `find sdk-core/src/test sdk-core/src/testFixtures \( -name '*.kt' -o -name '*.java' \) \| xargs cat \| wc -l` |
| Transport async tests to replace | OkHttp 8, JDK 11 | — | `@Test` bodies naming `executeAsync\|asAsync\|AsyncHttpClient` |

Test methods: `grep -cE '^\s*@(Test|ParameterizedTest)'` over each group's files. Aggregate line coverage at base: 94.96
% (`./gradlew koverXmlReport`, LINE counter of the root report).

### 2.4 Measured behaviour the design rests on

| # | Fact | How it was measured (§B gives the setup) |
|---|---|---|
| M1 | OkHttp's per-call `call.timeout()` also cuts the body read: a body trickled after headers failed at 1,002 ms under a 1 s timeout with `InterruptedIOException: timeout` | §B.5 |
| M2 | The JDK's `HttpRequest.timeout` bounds headers only on JDK 11.0.33 and 21.0.13: a 6-byte body trickled over 3.6 s read fully under a 1 s timeout | §B.5 |
| M3 | JDK 11.0.33: neither `sendAsync(...).cancel(true)` nor interrupting a thread in `send` aborts the exchange (the server wrote the whole response). JDK 21.0.13: both abort it | §B.5 |
| M4 | OkHttp: a cross-thread `call.cancel()` aborts a thread blocked in `execute()` after 301 ms with `SocketException: Socket closed`, interrupt flag clear; today's `classifyExecuteFailure` maps it to a retryable `NetworkException` | §B.5 |
| M5 | OkHttp 5.0.0 source: `RealCall.AsyncCall.run()` calls the same `getResponseWithInterceptorChain()` as `execute()`; `maxRequestsPerHost = 5` is enforced only for async calls; the 503 + `Retry-After: 0` follow-up in `RetryAndFollowUpInterceptor.followUpRequest` is not gated by `retryOnConnectionFailure` | read in `okhttp-jvm-5.0.0-sources.jar` |
| M6 | JMH: `me.champeau.jmh` 0.7.4 applies on Gradle 9.5.0; JMH 1.37's GC profiler reports `gc.alloc.rate.norm ≈ 0` on JDK 8u514 (1.36 works there); `failOnError` defaults to false, so a run where every benchmark threw `NoClassDefFoundError: org/slf4j/LoggerFactory` ended `BUILD SUCCESSFUL` | §B.6 |
| M7 | Allocation per call today (`gc.alloc.rate.norm`, B/op; bare transport / `HttpPipeline.of` / redirect + retry): JDK 8 with JMH 1.36: 200 / 232 / 720; JDK 11: 200 / 200 / 776; JDK 21: 264 / 208 / 760 | §B.6 |
| M8 | A four-frame `suspend` chain that never suspends allocates, over the bare call: JDK 21.0.13 +0 B (escape analysis removes the frames), JDK 11.0.33 +152 to +168 B, JDK 8u514 +208 to +216 B | §B.3 |
| M9 | Three API shapes of the approved design do not compile on Kotlin 2.4.0 (§3, rows 1–3); every shape in §6 compiles and is callable from Java 8 | §B.1, §B.2 |
| M10 | With CI's JDK 21 daemon detekt does not crash on the non-8 modules; re-enabled, it reports 71 findings in `sdk-transport-jdkhttp` | `./gradlew :sdk-transport-jdkhttp:detekt` with the module's skip removed, on a clone |
| M11 | A Java-8-compiled test class runs on a virtual thread through an extra `Test` task with a JDK 21 `javaLauncher` | §B.7 |
| M12 | `sdk-shrink-test` exercises only `HttpClient.execute(request)`, serde and `Io.installProvider`: no pipeline, no async, no `ServiceLoader`. `:sdk-shrink-test:r8Run` could not run where this was checked (Google's Maven repository unreachable) | read; build log |

### 2.5 Consumer × mechanism matrix

Rows are every consumer the redesign reaches; columns the mechanisms it touches. A cell names what decided its
behaviour: **C** code at `a204323` read, **A** approved design section, **S** `docs/product-spec.md` rows, **P** a probe
of §2.4, **K** a closed-issue decision (#9, #17, #42, #44, #63, #150). **U** marks a cell not read or not runnable here,
named with the reason. "—" means the mechanism does not reach the consumer.

| Consumer | Ordering, `requires` | Slots | Trust, secret check | Cancellation | Deadline | Context | Events | Body ownership | Side requests | Fork | Derived pipelines |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Blocking caller of `send` | A §7.1 | C, A §8, K #17/#42/#44 | C (#228), A §7.5, K #9 | C (interrupt convention) | C (`RequestOptions` KDoc), P M1–M2 | A §7.4 | A §9 | C, S REDIR-22 | A §7.4 | A §7.4 | A §7.1 |
| `sendAsync` caller | A | A | A | C (`InterruptibleFuture`), P M3 | A | C (`MdcSnapshot`) | A | S SEAM-30 | A | A | A |
| Coroutines adapter | — | — | — | C, kotlinx `await()` source (`cancel(false)`) | — | C (`MDCContext`) | — | C (late-response handoff) | — | — | — |
| Reactor adapter | — | — | — | C (`Mono.fromFuture`) | — | C; **U** Reactor `Context` mapping (no key convention exists; SD-82) | — | C (#324) | — | — | — |
| Netty adapter | — | — | — | C | — | C | — | C | — | — | — |
| `Paginator` | — | — | C (`LinkHeaderPaginationStrategy`), #268 | — | C (options per page) | — | — | C (`PageWalker`) | — | — | — |
| `AsyncPaginator` | — | — | as above | C (#237) | C | — | — | C (#414) | — | — | — |
| SSE stream and reader | — | — | — | C | — | — | — | C (`SseStream`, `LeakDetector`) | — | — | — |
| SSE `Flow` / `Flux` | — | — | — | C (#324) | — | — | — | C | — | — | — |
| `sdk-example` | C | C | C (HTTPS via okhttp-tls) | — | — | — | — | C | — | — | — |
| `sdk-shrink-test` (R8) | **U** (R8 not runnable here, M12) | **U** | — | — | — | — | — | — | — | — | — |
| Generated services (`docs/codegen/*`) | — | — | — | — | C (`RequestOptions` trailing argument) | — | — | — | — | — | — |
| Third-party Java plugin | P M9, A §10.3 | A | A | A | A | A | A | A | A | A | A |
| Third-party Kotlin plugin | P M9 | A | A | A | A | A | A | A | A | A | A |
| OkHttp transport | — | — | P M5 (BYO redirects) | P M4 | P M1 | — | A §9 | C | — | — | — |
| JDK transport | — | — | C (`followRedirects`) | P M3 | P M2 | — | — | C (`AsyncResponseBridge`) | — | — | — |
| Third-party or BYO transport | — | — | C (#159) | S SEAM-13 | S TRANSPORT-5 | — | — | S TRANSPORT-25 | — | — | — |

Documents read for verdicts on the idea (rule `sweep-consumers-before-recommending`): `docs/refs-comparison.md`,
`docs/openai-java-deep-dive.md`, `docs/pipelines.md`, `docs/architecture.md`,
`docs/http-body-logging-and-concurrency.md`; the verdicts this design overturns are listed in §9.3.

---

## 3. Changes to the approved design

| # | Approved design § | What it says | What this design does instead | Evidence |
|---|---|---|---|---|
| 1 | §6.1 | `HttpPipeline.sendAsync(request, options = EMPTY, executor: Executor? = null)` beside `Sender.sendAsync(request, options, executor: Executor)` | `Sender` carries default-method overloads `sendAsync(request)`, `sendAsync(request, options)` (uses `executor()`), `sendAsync(request, options, executor)`; `HttpPipeline` overrides only the last and `executor()` (SD-14) | Kotlin 2.4.0: "accidental override: The following declarations have the same JVM signature" (§B.2) |
| 2 | §6.2 | `Order` companion `@JvmStatic before/after` plus instance `before/after` | Static `Order.before/after`, instance `andBefore/andAfter` (SD-37) | "platform declaration clash" ×4 (§B.2) |
| 3 | §10.1 | `suspend fun Sender.send(...)` in the coroutines adapter | `suspend fun Sender.sendAwait(...)` (SD-80) | "this extension is shadowed by a member", fatal under `allWarningsAsErrors`; a call compiles to the blocking member (§B.2) |
| 4 | §6.2, §7.3 | "Response helpers stay on `Response`: `buffered(maxBytes)` … `peek(maxBytes)`" | Neither exists at `a204323` or `941cb74`; both are new public API in `ResponseExtensions`, `buffered` failing rather than truncating past its cap (SD-28) | `git grep -nE 'fun [A-Za-z.<>]*\b(buffered\|peek)\(' a204323 -- sdk-core/src/main` finds only `BufferedSource.peek()` and a private parser `peek()` |
| 5 | §7.4 | Transports bound time to headers by `call.remaining()`; body reads keep idle timeouts | OkHttp cannot use `call.timeout()` (it cuts the body); it arms an `okio.AsyncTimeout` per attempt, entered before `execute()` and exited when headers return (SD-30) | M1, M5 |
| 6 | §7.4, §6.2 `onAbort` | Cancelling fires the transport's native abort | On JDK 11–15 there is no per-exchange abort: the call ends at once, the exchange runs on, and its response is closed on arrival; the JDK transport cancels the native future only on JDK 16+ (SD-32) | M3; #243 |
| 7 | §7.2 threads table | "OkHttp transport: one OkHttp thread for the transport call" | One *engine-executor* thread blocked in `execute()` until headers; OkHttp's dispatcher threads are unused. The corrected table is §6.2.6 | M5 |
| 8 | §5.1 vs §7.5 | §5.1: the secret check strips secrets "bound for untrusted origins **or plaintext URLs**"; §7.5 and §17: plaintext unchanged, the check handles only untrusted origins | §7.5 and §17 hold; §5.1's "or plaintext URLs" is dropped. Auth throws on `http` only for trusted origins and skips untrusted ones (SD-43) | the decision log (§17) records "plaintext handling unchanged"; closed #9 |
| 9 | §12 | "Roughly 4,400 raw lines of main code before additions" | 5,611 raw lines in 44 `sdk-core` files, plus 208 in `sdk-async-virtualthreads` and 147 in OkHttp's async path | §2.1 |
| 10 | §1, §12 (#446) | The six pillar bases exist "only" for `final override val stage` | `AuthStep` and `AsyncAuthStep` carry the HTTPS rule (AUTH-28), the cross-origin handling and the challenge replay (gated on replayability only in the sync base, `AuthStep.kt:115`); that logic moves into the Auth slot (SD-56) | `grep -rn "final override val stage" core` → 6; read |
| 11 | §9, §12 | "`DefaultInstrumentationStep`'s metric code is removed" | Since `941cb74` the metric code lives mainly in the shared internal `InstrumentationEmitter` (#144); it is deleted with the steps, and the metrics SPI package goes too (SD-69) | `git diff --stat 941cb74 a204323 -- sdk-core/src/main` |
| 12 | §11, §6.1 | SEAM-18 "survives as 'async needs a caller-supplied executor, never a shared default pool'" | SEAM-18 forbids a shared *fork/join-style* pool for blocking work; the coroutines and Reactor adapters' defaults (`Dispatchers.IO`, `boundedElastic()`) are shared pools designated for blocking work. SEAM-18 is amended to "core has no default executor; adapters may default to their library's blocking-designated elastic pool, never a fork/join or event-loop pool" (SD-79) | SEAM-18 text; approved design §10.1 |
| 13 | §7.5 (gap) | Trusted origins come from the request passed to `send()` | Transport-native redirects bypass the Redirect slot and the secret check: OkHttp's default `followRedirects = true` on a BYO client, both builders' `followRedirects(true)`. The builders lose the option; an OkHttp BYO client is derived with redirects and connection retries off; a JDK BYO client that follows redirects is rejected at `create()` (SD-31) — **needs maintainer confirmation** (#159 recorded "keeping every option for now") | M5; `OkHttpTransport.kt:373` "used verbatim" |
| 14 | §7.5 (gap) | as row 13 | A paginator's next page is a fresh `send()`, so a server-supplied `Link` origin would become trusted and Auth would stamp it (#268). Paginators send every page with the first page's origin as the call's trust anchor (SD-44) | #268; `LinkHeaderPaginationStrategy` follows absolute targets |
| 15 | §6.1 `asTransport()`, §7.4 side pipeline (gaps) | as row 13 | A nested pipeline inherits the outer call's trusted set rather than trusting the request it receives (SD-45); the side pipeline runs the secret check with the side request's own origin trusted (SD-52) | the inner pipeline otherwise trusts a redirect target the outer Redirect followed |
| 16 | §7.5, §8 Auth (gap) | Secrets are header names; Auth places API keys in "header, query or cookie" | The secret registry also holds query-parameter names (`secretQueryParameter`, `Authenticator.secretQueryParameters`); and Redirect builds each hop from the request it sent downstream, never from `response.request`, so nothing an ATTEMPT handler or Auth added is carried to the next hop (SD-41, SD-42) | #228 root cause: `DefaultRedirectStep.kt:200` builds the hop from `response.request` |
| 17 | §10.2 (CI), #525 | "A CI job that fails …", "runs on PRs that touch `sdk-core` or the transports" | A Gradle task under `check` in the one `build` job, always on (SD-7) | `CLAUDE.md` "Repository rules": one job, checks as tasks `check` runs or steps |
| 18 | §14.0 | A throwaway engine spike before the build | The spike's questions are answered by the foundation slice against the margin and fallback rule fixed here (SD-3) — **needs maintainer confirmation** | the one-PR mandate (#552); M8 fixes the margin's order of magnitude |
| 19 | §10.2 | Allocation gate on "today's equivalent plus the small fixed margin" | Margin 160 B per call per scenario, gated on JDK 11 and JDK 21 separately; the empty pipeline ≤ bare transport + 1 B (SD-5, SD-6) — margin value **needs maintainer confirmation** | M6, M7, M8 |
| 20 | §10.1 | Reactor: "subscriber `Context` mapped through propagators" | Not mapped in this PR; the adapter captures thread-bound context on the subscribing thread (SD-82) — **needs maintainer confirmation** | no key → thread-local convention exists without a third-party library (NFR-2) |
| 21 | §10.3 | Published `sdk-plugin-testing` | Built, unpublished; holds the plugin contract and the transport conformance contract; #547 stays open for publication (SD-77) | approved §10.3 makes #457 a prerequisite; #457 open |
| 22 | §9 | `Monitor` per-thread drop flag vs §7.4 "No per-thread 'current call' state exists anywhere" | Both hold: the rule is about call state; `Monitor`'s re-entrancy flag is plugin-owned delivery state (SD-71) | — |
| 23 | §7.4 waits | Without a scheduler, waits block the engine thread | Also: in sync mode the caller's parked thread enforces deadlines by a timed park, so no scheduler is needed there; in async mode an awaited non-transport stage with a deadline and no scheduler is awaited blocking (SD-21) | the async engine otherwise has nothing to wake it at the deadline |
| 24 | §10.2 rule 1 | One fast path: no handlers, slots or timeouts → `Call.NONE` | A second fast path: no handlers and no slots but a timeout or an event sink → the transport is called directly with a real `Call`, no engine coroutine (SD-18) | keeps the timeout scenario inside the margin (M8) |
| 25 | §8 Retry | Retry "never waits past … its `maxWait`" (default unstated) | `maxWait` defaults to 60 s, distinct from the 8 s backoff cap `maxDelay` (SD-54) | §16 left calibration to the builder |
| 26 | §6.2 `install(builder)` | Plugins configure slots; "only built-in plugins configure slots" (mechanism unstated) | Slot configuration is `@JvmSynthetic internal` on the builder; ids starting `dexpace.` are reserved for the SDK's own plugin classes; a plugin's `install()` may not call application-only builder methods (SD-35, SD-36) | anti-goal 1 (a plugin must not widen trust) |
| 27 | §6.1 `trustOrigin(origin: URL)` | `java.net.URL` | `trustOrigin(origin: String)`, parsed to scheme, host and port; `URL.equals` resolves DNS (SD-40) | JDK `URL.equals` contract |
| 28 | §10.1 virtual threads | Covered by "the adapter contract" | Unchanged, plus: the contract runs on a virtual thread through a JDK 21 `Test` task (M11) | — |
| 29 | §12 hedge | SSE parser "becomes push-based"; #549 implies a public parser | The push parser is `internal`; the blocking reader, `Flow` and `Flux` are built on it; making it public is additive when a non-blocking body lands (SD-83) | `no-declaration-without-a-production-caller` |

---

## 4. Decisions

Each decision is stated as made. *Rejected* names the alternatives and why in one line; *Evidence* names the measured
fact, requirement, rule or issue it rests on. A decision that orders, selects or ranks gives a total key with its
tie-break and an input on which its two most natural readings differ (the *deciding input*).

### 4.1 Process, scope and build sequence

**SD-1 — One pull request, built in ten slices, each reviewed when built.** The slices, in order (‖ = may be built in
parallel after its predecessor):

| Slice | Content | Closes or advances |
|---|---|---|
| S1 Baseline | `sdk-benchmarks` over `a204323`'s API, baseline file, `verifyAllocations` under `check` (SD-5–SD-8) | #525 |
| S2 Build-wide shape | `-jvm-default=no-compatibility` root-wide, `apiDump` (SD-74) | #546 (flag), #469 (that part) |
| S3 Old runtime aside | Mechanical move of `http.pipeline` and `http.pipeline.steps` to `http.pipeline.legacy[.steps]`, imports updated, no behaviour change (SD-11) | — |
| S4 Foundation | `RequestOptions` v2, `AttributeKey`, `Call`, `Chain`, `Sender`, transitional `HttpClient`, the engine and both drivers, the plan, ordering, `build()` validation, `describe()`, slot framework, response ownership, trusted origins and the secret check, propagators, waits, fork, side-pipeline mechanism, the event API and every core event definition, `DeadlineExceededException`, `TransportFailures`, `Response.buffered/peek` | #527, #528, #530, #531, #532, #533, #543, #526 (answered) |
| S5 ‖ Transports | SPI v2 on both transports, watchdog, BYO enforcement, `HttpClientContract` | #529, #394, #401, #243, #397, #455 (part), #458 (part) |
| S6 ‖ Built-ins | Redirect ‖ Retry ‖ Auth ‖ Logging ‖ Idempotency, UserAgent, SetDate, ThrowOnHttpError; then the side pipeline's composition and the no-thread-held test | #534–#538 and their folds |
| S7 Event consumers | `Monitor`, metrics removal, `HttpTracer` removal | #544, #545, #365 |
| S8 Consumers | Paginators ‖ push SSE parser ‖ adapters (virtual-threads module deleted) ‖ example and shrink test ‖ `HttpPluginContract` | #539, #540, #541, #547 (built), #549 and their folds |
| S9 Delete | Legacy packages, recovery layer, `http.context`, `AsyncHttpClient`, transitional SPI members, `tags`, the auth families of SD-60/SD-61, keep rules; final `apiDump`; the gate now measures new code against the S1 baseline | #542 |
| S10 Docs | Docs and `CLAUDE.md`/skills sweep finished (spec sections land with their slices, SD-2) | #548 |

Each slice is reviewed by `java-sdk-reviewing-prs` over its own diff when built; S4 is reviewed before S5 starts; the
pull request's own review reads the whole change. *Rejected:* several pull requests (the mandate is one; #552 section 4
records "do these inside the named issue"); one unsliced build (no reviewable foundation). *Evidence:*
`.claude/skills/java-sdk-planning-work/references/large-changes.md#review-each-slice-as-it-lands`; the event API moves
into S4 because the built-ins raise events as they are written.

**SD-2 — Every slice commit is green for what it touches.** Each commit passes `./gradlew :<module>:check` for every
module it touches (`apiCheck` with an intentional `apiDump`, ktlint, detekt, tests), and the root `:koverVerify`; a
`*.gradle.kts`, `gradle*` or `config/*` change runs every module. The spec requirements a slice's behaviour changes are
amended in that slice. The old suites stay runnable as a differential oracle until S9 deletes them. *Rejected:* one
`apiDump` and one spec pass at the end (commits would not build; reviewers of a slice would read code that disagrees
with the spec). *Evidence:*
`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#split-into-tested-commits`; `CLAUDE.md` "The spec is
in charge".

**SD-3 — The engine spike is the foundation slice, not a throwaway.** #526's three questions are answered by S4's own
tests and the S1 gate, against the margin (SD-6) and the fallback rule (SD-9) this document fixes; the numbers are
posted on #526, which closes by comment. If S4 exceeds the margin, the state-machine fallback is built inside S4 before
S5 starts. **Needs maintainer confirmation** (approved design §14.0 says "throwaway"). *Rejected:* a throwaway spike on
a separate branch (builds the engine twice; its only output, the margin, is fixed here with M8's evidence). *Evidence:*
M8; #552's one-PR mandate.

**SD-4 — One owner per fact two parallel parts touch.**

| Shared fact | Owner | Others |
|---|---|---|
| `Call`, `Chain`, `RequestOptions`, `AttributeKey`, `Sender`, `HttpClient` | S4 | add no member; ask S4's owner |
| `CoreEvents` (every core event definition and payload) | S4 | raise only |
| `HttpHeaderName` additions (`IDEMPOTENCY_KEY`, `X_SHOULD_RETRY`, …) | S4 | — |
| `ContextPropagator` capture and restore (approved design gives it to both #528 and #533) | S4 (engine calls it; the SPI and MDC propagator in the same slice) | — |
| `sdk-core/api/sdk-core.api` | each slice for its own lines; a join re-runs `apiDump` and diffs the meeting lines | — |
| `docs/product-spec.md` | per section: §3/§7/§8 S4, §17 S5, §9–§11/§15 S6, §12–§13/§18 S8, §19/§20 and appendices S10 | — |
| `settings.gradle.kts`, root `build.gradle.kts` | S1, S5 (kit module), S8 (virtual-threads removal), in that order | — |

Each join runs `git diff --name-only <base>...<part>` for each part and greps each part's added lines for the other's
new names. *Evidence:* `.claude/skills/java-sdk-planning-work/references/large-changes.md#parts-settle-what-they-share`.

### 4.2 Allocation gate

**SD-5 — Baseline from `a204323`'s code, scenarios mapped once.** S1 adds `sdk-benchmarks` with benchmarks written
against `a204323`'s API, measures them, and commits `sdk-benchmarks/allocation-baseline.properties` with the revision,
the JMH version, each launcher's `java.vendor` and `java.version`, the command, and one value per scenario and JDK. S9
ports the benchmark sources to the new API under the same scenario ids; the baseline values never change in this pull
request. Scenario map (fake in-memory transport returning a pre-built `Response`):

| Id | Today (`a204323`) | New | Gated against |
|---|---|---|---|
| `bare` | `transport.execute(request)` | `transport.execute(request)` | reference only |
| `empty` | `HttpPipeline.of(transport).execute(request)` | `Sender.of(transport).send(request)` | `bare` + 1 B, same run |
| `redirectRetry` | builder + `DefaultRedirectStep` + `DefaultRetryStep` | `HttpPipeline.builder(t).build()` | baseline + margin |
| `standard` | `HttpPipeline.standard(t)` (adds instrumentation at NONE) | builder + `Logging` at NONE without tracer | baseline + margin |
| `apiKey` | `redirectRetry` + `KeyCredentialAuthStep` | + `Auth` with a header `ApiKeyAuthenticator` | baseline + margin |
| `logHeaders` | `redirectRetry` + `DefaultInstrumentationStep(HEADERS)` | + `Logging` at HEADERS | baseline + margin |
| `oneHook` | `HttpPipeline.of(t)` + one `HttpStep` at `PRE_RETRY` returning the request | `empty` + one ATTEMPT `onRequest` hook | baseline + margin |
| `timeout` | `HttpPipeline.of(t).execute(request, options(timeout = 30 s))` | `Sender.of(t).send(request, options(timeout = 30 s))` | baseline + margin |
| `async` | `HttpPipeline.of(t).toAsync(Runnable::run).execute(request).join()` | `Sender.of(t).sendAsync(request, EMPTY, Runnable::run).join()` | baseline + margin |
| `monitorIdle` | — | `redirectRetry` + `Monitor` with no subscriber | new `redirectRetry` + 1 B, same run |

*Rejected:* measuring out of tree and committing only numbers (not reproducible from the pull request's refs); a
separate pull request for the baseline (the mandate is one). *Evidence:* #525; approved design §10.2; the reddening and
reproducibility probes of SD-7.

**SD-6 — Gate criteria.** Per gated JDK: every mapped scenario ≤ its baseline + 160 B per call; `empty` ≤ `bare` + 1 B
and `monitorIdle` ≤ `redirectRetry` + 1 B in the same run; 1 B absorbs JMH's non-integer scores. Latency is reported,
not gated. The 160 B margin is the "handful of extra small objects" the maintainer accepted (approved design §15): four
continuation frames measured 152–168 B on JDK 11 (M8). **Needs maintainer confirmation** of the value. *Rejected:* an
object-count margin (JMH's GC profiler reports bytes); a percentage margin (scales with today's waste, not with the
engine's cost). *Evidence:* M7, M8.

**SD-7 — The gate is a task under `check`, in the one CI job.** `sdk-benchmarks` is unpublished: in
`apiValidation.ignoredProjects`, outside the root Kover aggregate, without `dexpace.published-module`; its JMH plugin is
in `gradle/libs.versions.toml`. Task `:sdk-benchmarks:verifyAllocations` depends on the JMH runs, parses
`build/results/jmh/results.json` (`secondaryMetrics["gc.alloc.rate.norm"].score`), prints every scenario's measured
value, baseline and limit, and fails listing every breach; root `check` depends on it, so `./gradlew build` runs it
locally and in CI. Local skip, documented in `CLAUDE.md` "Build & Run" beside `r8Run`'s: `-x
:sdk-benchmarks:verifyAllocations`. Acceptance in S1: the gate passes on the unmodified runtime, and fails on a planted
per-call `ByteArray(512)` in `HttpPipeline.execute`. *Rejected:* a separate job or a path-filtered step (`CLAUDE.md`
"Repository rules"); a step outside `check` (local builds would not reach it). *Evidence:* the gate-under-`check`
prototype passed at baseline and failed on a planted baseline value ("760.0009 B/op > 700.0 + 1.0", §B.6).

**SD-8 — Launchers and JMH.** JMH 1.37 (`me.champeau.jmh` 0.7.4), `jmh { failOnError.set(true) }`,
`jmhRuntimeOnly(libs.slf4j.nop)`, 3 × 1 s warm-up and 3 × 1 s measurement, one fork, `-prof gc`. Two runs, each on a
pinned toolchain launcher: JDK 21 (CI's JDK) and JDK 11 (already provisioned for `sdk-transport-jdkhttp`). JDK 8 is not
gated. The baseline file keys values by launcher major (`jdk21.redirectRetry=…`). The S1 values are recorded on a
HotSpot JDK of each major; if CI's run differs by more than 1 B, the values CI prints are committed in S1 with the
difference noted in the file's header. *Rejected:* JDK 21 only (escape analysis hides the engine's frames there: +0 B vs
+152 B on JDK 11, M8); JDK 8 with JMH 1.36 (a second JMH version in one build; a gate on 1.37 there would pass
vacuously, M6). *Evidence:* M6–M8.

**SD-9 — Fallback trigger for the engine.** If `verifyAllocations` fails on any synchronous scenario on either JDK after
S4 (and again after S6 and S9), the engine's hot path (`runCall` and the slot stages, §6.2) is rewritten as one
explicitly allocated state object per call, a `when`-dispatched loop over the plan's stage array, still one
implementation for every caller. kotlinx-coroutines and a sync-first engine are not fallbacks (approved design §15).
*Evidence:* M8.

### 4.3 Modules, packages and names

**SD-10 — Final packages.** No temporary package survives S9.

| Package | Public types |
|---|---|
| `org.dexpace.sdk.core.client` | `HttpClient` (transport SPI v2), `Sender`, `Call`, `TimedWait`, `TransportFailures` |
| `org.dexpace.sdk.core.http.request` | `RequestOptions` (v2), `AttributeKey` (plus today's request model) |
| `org.dexpace.sdk.core.http.response` | `PeekedResponse`; `buffered`, `peek` in the `ResponseExtensions` facade |
| `org.dexpace.sdk.core.http.response.exception` | `DeadlineExceededException` (plus today's) |
| `org.dexpace.sdk.core.http.pipeline` | `HttpPipeline`, `HttpPipelineBuilder`, `HttpPlugin`, `Position`, `Order`, `RequestHook`, `ResponseHook`, `FailureHook`, `Interceptor`, `Chain` |
| `org.dexpace.sdk.core.http.pipeline.events` | `EventDefinition`, `EventSink`, `CoreEvents`, the payload classes |
| `org.dexpace.sdk.core.http.pipeline.plugins` | `Redirect`, `RedirectContext`, `RedirectPredicate`, `Retry`, `RetryContext`, `RetryPredicate`, `RetryDelay`, `ServerOverrideRetryPredicate`, `Auth`, `Logging`, `HttpLogLevel`, `Idempotency`, `IdempotencyKeyGenerator`, `UserAgent`, `SetDate`, `ThrowOnHttpError`, `Monitor`, `EventHandler`, `Subscription` |
| `org.dexpace.sdk.core.auth` | `Authenticator`, `SecurityRequirement`, `ApiKeyAuthenticator`, `HttpBasicAuthenticator`, `HttpBearerAuthenticator`, `TokenCredential`, `TokenRequest` (plus surviving `BearerToken`, `AuthChallengeParser`, the `ChallengeHandler` family) |
| `org.dexpace.sdk.core.instrumentation` | `ContextPropagator`, `Restorer`, `CapturedContext` (plus surviving types) |

`http.pipeline.events` depends on no other runtime package, so `client → http.pipeline.events` and `http.pipeline →
client` form no package cycle. Deleted packages: `http.context`, `pipeline`, `pipeline.step`, `pipeline.step.retry`,
`http.pipeline.steps`, `instrumentation.metrics`. *Rejected:* runtime in the freed `org.dexpace.sdk.core.pipeline`
(moves `HttpPipeline`'s FQN for every user); `Call` in `http.pipeline` (the transport SPI would depend on the plugin
runtime). *Evidence:* #470 (the clash disappears by deletion).

**SD-11 — Name collisions during the build.** S3 moves the old `http.pipeline` and `http.pipeline.steps` to
`http.pipeline.legacy` and `http.pipeline.legacy.steps` in one mechanical commit; new code is written at its final names
from S4. `client.HttpClient` and `http.request.RequestOptions` evolve in place: S4 adds `execute(request, call)` as a
default method delegating to `execute(request)` and adds the new option fields beside `tags`; S9 makes `execute(request,
call)` the abstract member and removes `tags` and `execute(request, options)`. *Rejected:* staging new code in a
temporary package and renaming it at the end (approved design §14 wording; renames reviewed code); replacing in place
(no commit between S4 and S9 would compile). *Evidence:* the collision set is exactly `HttpPipeline`,
`HttpPipelineBuilder`, `HttpClient`, `RequestOptions` at `a204323`.

**SD-12 — Hook names.** `RequestHook`, `ResponseHook`, `FailureHook`, `Interceptor`; builder methods `onRequest`,
`onResponse`, `onFailure`, `intercept`. *Rejected:* `ResponseHandlerHook` (named only to dodge `ResponseHandler<T>`).

**SD-13 — `HttpPipeline`'s factories and accessors.** `HttpPipeline.of`, `HttpPipeline.standard`, `httpClient`, `steps`,
`execute` and `close` are removed. `HttpPipeline.builder(transport).build()` is the standard pipeline (Redirect and
Retry installed); `Sender.of(transport)` is the empty pipeline. *Rejected:* keeping `of` as "no plugins" (contradicts
the builder default); keeping `steps` (`describe()` replaces it; #281 is moot). *Evidence:* approved design §6.1,
`.claude/skills/java-sdk-changing-the-public-api/references/api-lessons.md` "one public name".

### 4.4 Caller-facing types

**SD-14 — `Sender`.** A `fun interface` whose abstract member is `send(request, options)`; default methods
`send(request)`, `sendAsync(request, options, executor)` (runs `send` on the executor), `sendAsync(request, options)`
and `sendAsync(request)` (use `executor()`), three `sendAsync(request, handler, …)` overloads (apply the handler, close
the response, close on failure), and `executor(): Executor?` (default `null`). `sendAsync` without an executor throws
`IllegalStateException` at the call site, not through the future: it is a programming error decidable from the arguments
and configuration alone; ASYNC-2 gains this carve-out. *Rejected:* a nullable executor parameter (does not compile with
the override, §3 row 1); a failed future (hides the bug until the future is read). *Evidence:* §B.2; approved design
§6.1 "fails fast (`IllegalStateException`)".

**SD-15 — `HttpPipeline` implements `Sender` only.** It overrides `send(request, options)`, `sendAsync(request, options,
executor)` and `executor()` (the builder's executor or `null`). `asTransport()` returns an `HttpClient` whose
`execute(request, call)` runs this pipeline as a nested call of `call` (SD-45). *Evidence:* #447.

**SD-16 — `RequestOptions` v2.** Fields: `timeout` (whole call until the final response's headers, across redirects,
retries and waits), `attemptTimeout` (each retry attempt until its headers, auth replay included), `maxRetries`,
`security`, `operationName`, typed attributes. `tags` is removed (no reader in main code). `build()` rejects a zero or
negative `timeout` or `attemptTimeout` and a negative `maxRetries` with `IllegalArgumentException` (the reject rule wins
over RETRY-41's clamp). Merge: pipeline defaults (`defaults(…)`), then each derived pipeline's defaults in derivation
order, then the call's options; for each scalar field the last non-null wins; attributes merge per key, last wins.
Deciding input: defaults `timeout = 10 s, maxRetries = 5`, call `maxRetries = 0` → effective `timeout = 10 s, maxRetries
= 0` (a whole-object override would give `timeout = null`). `equals`/`hashCode` use `Objects.hash`. With `EMPTY` options
and no defaults the merge allocates nothing. *Evidence:* approved design §6.1; #467; HTTP-35; #347's note.

**SD-17 — `AttributeKey<T>`.** `AttributeKey.of(name, type)`; identity equality (two keys with one name are distinct);
values checked with `type.cast` on read. *Rejected:* name equality (two plugins choosing one name would collide).

**SD-18 — Two fast paths, chosen at `build()`.** (1) No handlers, no slots, no event sink, no call span, and options
(merged) with no `timeout` and no `attemptTimeout`: `send` calls `transport.execute(request, Call.NONE)`. (2) No
handlers and no slots, but a timeout or a sink: `send` creates a real `Call`, checks the deadline before sending, raises
the call and attempt events, and calls `transport.execute(request, call)` directly, without an engine coroutine. Both
apply only when the call's trust root is the request's own origin (not under `asTransport()` or a paginator anchor,
SD-44/45), which makes the skipped secret check a no-op. `sendAsync` never uses `Call.NONE` (its future must be able to
abort the call). *Evidence:* approved design §10.2 rule 1; M8 (keeps `timeout` inside the margin).

**SD-19 — `Call`.** A final class with an internal constructor; members as compiled in §6.1. `id` is a process-unique
`Long` from one `AtomicLong`, never derived from trace or span ids; `Call.NONE` has id 0. `Call.NONE`: not cancelled,
`remaining()` `null`, `attempt` 1, `hop` 0, `onAbort` and `emit` no-ops, `isObserved` false,
`sleep`/`await`/`awaitUntil` behave as with no deadline, `fork` runs inline when awaited, `send` and `sideSender` throw
`IllegalStateException` ("no pipeline: side requests need a call from HttpPipeline"). *Evidence:* CTX-4's uniqueness
rule carried to CALL-2.

**SD-20 — `attempt` and `hop`.** `hop` = redirects followed so far in this call, from 0. `attempt` = transport sends
Retry has started in the current hop, from 1; it restarts at 1 on each hop (Retry sits inside Redirect, so the retry
budget is per hop, as today). An auth challenge replay does not advance `attempt`; its `AttemptStarted` carries `replay
= true`. Deciding input: 503 → retry → 302 → 200 is seen by ATTEMPT handlers as (hop 0, attempt 1), (hop 0, attempt 2),
(hop 1, attempt 1); a per-call count would give attempt 3 for the last. *Evidence:* REDIR-24's nesting; approved design
§9 ("includes auth replays").

**SD-21 — Deadlines.** Computed once per call from the pipeline clock's `monotonic()` and saturating (a `Duration` too
large for `toNanos()` means "no deadline"); `remaining()` = min(call deadline, attempt deadline) − now, `null` with
neither. The clock is read only when a timeout is set. Enforcement: transports bound time to headers by `remaining()`
(SD-29); before every transport send the engine throws `DeadlineExceededException` when `remaining() ≤ 0` (no request
reaches the wire); a suspended point is woken at the deadline by the sync driver's timed park, or in async mode by the
scheduler, and without a scheduler an awaited non-transport stage with a deadline is awaited blocking on the engine
thread; waits are bounded as SD-50 says; Retry gives up per SD-55. *Rejected:* an SDK-owned timer thread (SEAM-18: no
default pool). *Evidence:* approved design §7.4, CALL-4/5.

**SD-22 — Exception types.** New `DeadlineExceededException : IOException, Retryable` (`isRetryable = false`) in
`http.response.exception`; not an `InterruptedIOException`, so no code restores an interrupt flag for it. A sync caller
interrupted while its call is in flight gets `InterruptedIOException` with the flag restored (PIPE-59). A `sendAsync`
future the caller cancelled or completed reports what the caller did (`CancellationException`, or the caller's value or
exception); internally the engine unwinds with `InterruptedIOException("call cancelled")`. An attempt timeout with call
time left is a retryable `NetworkException`. Configuration errors detected per call (`sendAsync` without an executor, an
unsatisfiable `SecurityRequirement`, credentials over `http`, an event-loop executor, `Chain` misuse) throw
`IllegalStateException`; `build()` throws `IllegalStateException` whose message lists every problem, one per line,
sorted. *Rejected:* a public `CallCancelledException` (cancellation is read from `call.isCancelled`, not from types); a
structured build-exception type (no consumer). *Evidence:* the spec contradiction on timeouts (XCUT-2/4, TRANSPORT-4/20,
RETRY-4/24): an attempt-level timeout stays retryable, reaching the call deadline is terminal.

**SD-23 — Exceptions from user code.** A non-`IOException` thrown by a hook, interceptor, authenticator, predicate or
transport propagates unchanged: it skips `onFailure` hooks, is never retried, and every response the call holds is
closed. On the async path the future completes exceptionally with it; a `VirtualMachineError` is also rethrown on the
executor thread after the future is completed. An `IOException` reaches a position's `FailureHook`s when raised by that
position's own `onRequest` hooks, by anything downstream, or by its own `onResponse` hooks, and the hooks fold over it
(PLUG-16, §6.4, with its deciding input). Calling a pipeline's own `send` from inside one of its handlers is documented
misuse (side work uses `call.send` or `call.fork`). *Evidence:* approved design §7.6; #285 (Errors turned into failed
futures with nothing rethrown).

### 4.5 Engine

**SD-24 — Engine structure.** `build()` compiles a `CallPlan`: per position the interceptors and the three hook arrays
in resolved order, then one stage descriptor per configured slot, the secret check, and the transport. One internal
`suspend fun proceedFrom(stage, request): Response` executes stage `stage` and recurses into `stage + 1`; a slot loops
inside its own stage; absent slots have no stage, so a call allocates one continuation per configured stage. A position
with interceptors calls them as plain blocking calls; `Chain.proceed` drives the rest of the position (its hooks and
everything downstream) as a nested coroutine on the interceptor's thread through a `SyncDriver`, so an interceptor holds
its thread for the downstream duration. *Evidence:* approved design §7.1 layout, §7.2.

**SD-25 — Continuation discipline.** (1) Exactly two leaf suspension functions exist, in one internal file: `awaitStage`
(a transport or authenticator `CompletionStage`) and `delay`; no other code calls `suspendCoroutine*`. (2) A leaf
returns the value directly when it is available at suspension time. (3) A leaf resumes its continuation at most once:
completion, cancellation and the deadline race through one `AtomicInteger` CAS; the loser of a race won by cancellation
or the deadline closes a `Response` that arrives later. (4) A leaf never resumes on the thread that completed the stage
or ran the scheduled task: it hands the resumption to the driver held in the coroutine's context. (5) Resumption with
cancellation or deadline throws at the suspension point, so each stage's `try`/`finally` closes what it holds.
*Evidence:* PIPE-58; #235.

**SD-26 — Drivers and the dispatch rule.** `SyncDriver`: owned by the thread that started the coroutine, which runs it
until it suspends, then parks on a one-slot mailbox (`LockSupport`, no monitors) with a timed park when the call has a
deadline, runs each handed-off resumption itself, and on interrupt cancels the call, lets the engine unwind, restores
the flag and throws `InterruptedIOException`. `AsyncDriver`: hands each resumption to the call's executor with the
call's context restored for the segment; if the executor rejects a resumption, the call is aborted and the future
completed exceptionally with the `RejectedExecutionException`. Plugin code therefore runs only on the caller's thread
(sync), the executor's threads (async), or an interceptor's thread (nested), never on a transport's or the scheduler's
thread. *Evidence:* approved design §7.2; PIPE-58/59.

**SD-27 — Cancellation.** `Call.cancel` (internal; reached by future completion, a sync interrupt, a parent call, or the
deadline) runs, in order: set the flags; fire `onAbort` hooks; interrupt each thread currently inside a registered
blocking region of this call; resume each suspended leaf with cancellation. Blocking regions (transport `execute`,
blocking interceptors and authenticators, waits, the sync park) are entered and left under a per-call `ReentrantLock`; a
thread leaving a region clears its interrupt flag only if this call's cancel delivered that interrupt, so no stale
interrupt reaches the next task of a pooled thread (ASYNC-4). Any external completion of the returned future aborts the
call: `cancel(true)`, `cancel(false)`, `complete`, `completeExceptionally`, `obtrude*`, `orTimeout`. After the engine
has completed the future normally, cancelling it does nothing and never closes the delivered response (ASYNC-20).
*Rejected:* honouring `cancel(false)` as "do not interrupt" (kotlinx `await()` cancels with `cancel(false)`, so
coroutine cancellation would never abort a call). *Evidence:* approved design §7.4; the spec contradiction ASYNC-3 is
resolved this way.

**SD-28 — `Response.buffered` and `Response.peek`.** New in `ResponseExtensions` (Java: `ResponseExtensions.buffered(r,
n)`): `buffered(maxBytes)` reads the whole body into memory, closes the original, and returns an untracked replayable
copy; a body longer than `maxBytes` throws `IOException` (after closing the original), never a silent truncation.
`peek(maxBytes)` reads up to `maxBytes` and returns a `PeekedResponse` whose `response` body replays the prefix then the
live tail, and whose `preview()` returns a copy of the prefix. Error mapping keeps its own truncating `bufferErrorBody`
(HTTP-52). *Rejected:* building `buffered` on `bufferErrorBody` (truncation is right for error diagnostics, wrong for a
response kept across a re-send). *Evidence:* §3 row 4; the approved design §7.3 re-send rule relies on `buffered`;
Logging's opt-in read-ahead uses `peek` (SD-63).

### 4.6 Transports

**SD-29 — Transport SPI v2.** `HttpClient` is a `fun interface` whose abstract member is `execute(request, call)`;
`execute(request)` = `execute(request, Call.NONE)`; `executeAsync(request, call): CompletionStage<Response>?` returns
non-null only when the transport never blocks the caller on that path; `close()` defaults to a no-op. Both reference
transports call `TransportFailures.checkBeforeSend(call)` first and classify every native failure with
`TransportFailures.classify(error, call)`, which reads the call's flags first: cancelled → `InterruptedIOException`
(cause kept); call deadline passed → `DeadlineExceededException`; `SocketTimeoutException` or `HttpTimeoutException` →
retryable `NetworkException`; an `InterruptedIOException` on an interrupted thread → itself, flag kept; any other
`IOException` → `NetworkException`. `TransportFailures.interrupted(e, call)` handles `InterruptedException` (flag
restored, `InterruptedIOException`). Body reads are bounded only by the transport's own idle timeouts, so #221 (JDK body
reads unbounded) stays open with that decision recorded. *Evidence:* #458 (abstract member is the two-argument one),
#455 and `.claude/skills/java-sdk-designing-code/references/deciding-once.md#shared-transport-logic-in-core`; M4.

**SD-30 — OkHttp transport.** Implements `execute(request, call)` only (`executeAsync` stays `null`); the hand-written
async path (147 lines) and its tests are deleted. Per attempt: `okCall = client.newCall(…)`; `call.onAbort {
okCall.cancel() }`; when `remaining()` is non-null an `okio.AsyncTimeout` set to it, whose `timedOut()` marks the
attempt timed out and cancels `okCall`, is entered before `okCall.execute()` and exited when `execute()` returns
headers, so body reads keep OkHttp's read timeout. The managed builder keeps its native connect, read, write and call
timeouts (user settings; the call timeout spans the body by OkHttp's contract). Import aliases resolve `okhttp3.Call`
and `okhttp3.Authenticator`. *Rejected:* `okCall.timeout()` (cuts the body, M1); an SDK timer thread (SEAM-18).
*Evidence:* M1, M4, M5 (`AsyncTimeout` is the mechanism OkHttp's own call timeout uses; its watchdog thread is Okio's).
The watchdog itself was not prototyped; S5's contract cases (§10.3: delayed headers, trickled body) are its proof, and
if they fail the fallback is a per-attempt task on the pipeline's scheduler, required for deadlines on OkHttp.

**SD-31 — Native redirects and retries off, including for BYO clients.** Both builders lose `followRedirects`. OkHttp
`create(client)` derives `client.newBuilder().followRedirects(false).followSslRedirects(false)
.retryOnConnectionFailure(false).build()` (shares the pool and dispatcher; `close()` still never closes a BYO client's
resources). JDK `create(client)` throws `IllegalArgumentException` when `client.followRedirects() != NEVER` (a JDK
client cannot be derived). OkHttp's 503 + `Retry-After: 0` re-send (#274) is not controlled by any client setting (M5)
and is left open, documented in the transport's KDoc. **Needs maintainer confirmation** (#159 recorded "for now we are
keeping every option"). *Rejected:* documenting and trusting BYO clients (a native redirect bypasses the Redirect slot
and the secret check, so a custom-header key reaches another host); deriving the JDK client (impossible). *Evidence:*
M5; `OkHttpTransport.kt:373`; anti-goal 1.

**SD-32 — JDK transport.** Implements both members. `execute`: request timeout = min(`remaining()`, `responseTimeout`),
rounded up to 1 ms, never zero or negative (TRANSPORT-6); `client.send`. `executeAsync`: `client.sendAsync`, adapted
through the bridge, which takes `call` and classifies through `TransportFailures` (#401: no identity `mapError` default;
#394: one catch chain). `call.onAbort` cancels the native future only when `Runtime.version().feature() >= 16` (the
release #243 names; measured on 11 and 21 only); on JDK 11–15 the late response is closed on arrival (#243). The class
KDoc's claim that `cancel(true)` aborts the exchange "in JDK 11+" is corrected (#397). *Evidence:* M2, M3; #243.

**SD-33 — Which transport member the engine calls.** The engine awaits `executeAsync` whenever it returns non-null, in
sync and async mode alike (a sync caller parks); otherwise it calls `execute` inside a blocking region. `describe()`
reports "transport non-blocking" when the transport class's `executeAsync(Request, Call)` is declared by a class other
than `HttpClient` (`getMethod(…).declaringClass`, computed once at `build()`; `sdk-core.pro` keeps `HttpClient`'s member
names). *Rejected:* a new SPI flag (could disagree with what `executeAsync` returns).

**SD-34 — Transport conformance.** `HttpClientContract` (JUnit 5 abstract class, `mockwebserver3`) in
`sdk-plugin-testing`; both transports' test suites extend it. Its cases are listed in §10.3.

### 4.7 Plugin model

**SD-35 — Builder entries and when `install()` runs.** The builder records an ordered entry list: `install(plugin)`
appends a plugin entry or, for an id already present, replaces that entry in place; `remove(id)` deletes it; each
anonymous `onRequest`/`onResponse`/`onFailure`/`intercept` call appends a handler entry. `build()` runs plugin
`install()`s in `requires`-topological order (Kahn's algorithm, picking the ready plugin with the lowest entry
position). Deciding input: entries [P1 requires P2, P3, P2] install as **P3, P2, P1** (a depth-first reading,
dependencies first in entry order, gives P2, P1, P3). During a plugin's `install()`, `trustOrigin`, `executor`,
`scheduler`, `clock`, `defaults`, `install`, `remove` and `build` throw `IllegalStateException` naming the plugin and
the method; `onRequest`, `onResponse`, `onFailure`, `intercept`, `secretHeader`, `secretQueryParameter`, `propagate` and
`eventSink` are allowed (they observe or narrow). Plugins are never discovered through `ServiceLoader`. `newBuilder()`
copies the entry list and settings, so a derived `build()` re-runs every `install()` with the same plugin instances.
*Rejected:* auto-install of `requires` (approved design §7.1); letting plugins widen trust (anti-goal 1). *Evidence:*
approved design §7.1; `docs/refs-comparison.md` "What to Avoid" #16.

**SD-36 — Reserved ids and slot configuration.** Slot configuration is `@JvmSynthetic internal` on the builder,
unreachable from Java source and from other modules. `build()` fails when a plugin whose id starts with `dexpace.` is
not one of the SDK's built-in plugin classes (an identity check of its `Class` against the built-ins). *Evidence:*
PLUG-15's gap ("how built-in is recognised"); `CLAUDE.md` Conventions on `@JvmSynthetic internal`.

**SD-37 — `Order`.** `Order.NONE`, `Order.before(vararg ids)`, `Order.after(vararg ids)`, chained with
`andBefore(…)`/`andAfter(…)`. *Evidence:* §3 row 2; §B.1.

**SD-38 — Ordering.** Constraints relate only handlers of the same event at the same position. Each handler's tie-break
key is (entry position of the entry that registered it, sequence of the registration within that entry's `install()`);
anonymous handlers have their own entry. Resolution per (position, event): Kahn's algorithm, always taking the ready
handler with the smallest key. Deciding input 1: handlers A (`after C`), B, C, keys in that order → **B, C, A** (a
depth-first reading gives C, A, B). Deciding input 2: entries [P1 requires P2, P2], P1 registers h1 and P2 h2 at one
event, unconstrained → **h1, h2**, although `install()` runs P2 first (ordering by actual registration time gives h2,
h1). For hooks the resolved order is execution order; for interceptors it is nesting, first = outermost. A constraint
whose target is absent at that position and event is satisfied vacuously and listed by `describe()`, without a log line
(an absent optional plugin is normal configuration). A cycle fails `build()`. *Evidence:*
`.claude/skills/java-sdk-planning-work/references/large-changes.md#order-or-choice-admits-one-result`; approved design
§7.1.

**SD-39 — `build()` validation, `requiresSdk`, `describe()`.** `build()` collects every problem (missing `requires`,
`requires` cycles, ordering cycles, SDK too old, malformed `requiresSdk`, reserved-id misuse) and throws once (SD-22).
`requiresSdk` compares by SemVer 2.0 precedence (`0.0.1-alpha.1` < `0.0.1`) with `SdkInfo`'s version; when that version
is `unknown` (no manifest: classes on disk, shaded or shrunk jars), the check is skipped and one WARN line names the
plugin. `describe()` returns a deterministic multi-line text: transport (and whether it is non-blocking), executor and
scheduler presence, plugins in entry order with id, version and `requires`, each (position, event) list with the reason
for each place ("constraint after acme.trace", "entry order"), unmatched constraints, interceptors (they hold threads),
slots, trusted origins, the secret registry's names, and the side pipeline. *Evidence:* approved design §7.1; PLUG-8's
gap.

### 4.8 Trusted origins and secrets

**SD-40 — Trusted origins.** An origin is (lower-cased scheme, lower-cased host, port with the scheme's default filled
in), compared as strings. A call's trusted set = {origin of its trust root} ∪ the `trustOrigin(…)` entries; the trust
root is the request passed to `send()`/`sendAsync()`, except under SD-44 and SD-45. `trustOrigin(origin: String)`
accepts an absolute `http` or `https` URL and keeps only its origin; anything else throws `IllegalArgumentException`. No
handler can add to the set. *Evidence:* approved design §7.5; §3 row 27.

**SD-41 — The secret registry and the secret check.** Secret headers: `Authorization`, `Proxy-Authorization`, `Cookie`,
every `Authenticator.secretHeaders` entry, every `secretHeader(…)`. Secret query parameters: every
`Authenticator.secretQueryParameters` entry and every `secretQueryParameter(…)`. The check runs on every attempt after
Auth and before Logging: for a request whose origin is not trusted it removes every secret header and every secret query
parameter, whoever added it, raises `SecretStripped` (names only, redacted target origin), and passes the request on; a
request to a trusted origin is never altered, whatever its scheme. Logs and event payloads redact every registered
secret (header values and query values). Body-borne secrets a third-party handler writes are out of scope and the KDoc
of `secretHeader` says so. *Rejected:* header-only registry (an API key placed in the query by a handler would reach an
untrusted origin, anti-goal 1). *Evidence:* #228; #460/#536 ask for query keys; §3 row 16.

**SD-42 — Redirect builds each hop from its own input.** The Redirect slot builds hop *n + 1* from the request it passed
downstream for hop *n* (the output of the CALL position), never from `response.request`; so nothing ATTEMPT handlers,
Auth or the secret check added reaches the next hop's input. ATTEMPT handlers and Auth run again for the new hop.
*Evidence:* #228's cause (`DefaultRedirectStep.kt:200`).

**SD-43 — Auth on untrusted and plaintext requests.** The Auth slot first checks trust: for an untrusted origin it calls
no authenticator and passes the request on (credential-free), so an allowed HTTPS→HTTP downgrade hop is forwarded, not
failed (closed #9). For a trusted origin with a non-empty selected alternative and a scheme other than `https` it throws
`IllegalStateException` naming the authenticator's scheme and the URL scheme, before any authenticator runs (AUTH-28).
Deciding input: a redirect from `https://a` (trusted) to `http://b` (untrusted) → forwarded credential-free; a call sent
to `http://a` → throws. *Evidence:* closed #9; AUTH-28/29.

**SD-44 — Paginators carry the first page's origin.** `Paginator` and `AsyncPaginator` send every page with an internal
`RequestOptions` trust anchor set to the initial request's origin, so a cross-origin `rel="next"` page is untrusted:
Auth skips it and the secret check strips the template's secret headers; its non-secret headers are kept (PAGE-23). A
`next` target whose scheme is not `http` or `https` ends the stream (PAGE-19). The anchor is `@JvmSynthetic internal`; a
third-party `Sender` ignores it. *Rejected:* ending the walk on every cross-origin link (a public API that pages across
hosts would stop working; redirects follow cross-origin credential-free, and pages follow the same rule). *Evidence:*
#268; the rule `credentials-stay-with-the-seed-origin`.

**SD-45 — Nested pipelines inherit trust.** A pipeline used through `asTransport()` runs as a nested call of the outer
`Call`: its trusted set = the outer call's trusted set ∪ its own `trustOrigin` entries (never the origin of the request
it receives); its deadline is the outer call's; cancelling the outer call cancels it. Called with `Call.NONE`, it trusts
the received request's origin, as a `send()` would. *Evidence:* §3 row 15.

**SD-46 — Redirect and the secret check split credential hygiene.** Redirect keeps REDIR-7 (strips `Authorization` on
every hop; Auth re-applies per hop) and REDIR-10 (same-origin keeps `Cookie`). REDIR-9's cross-origin stripping of
`Cookie` and `Proxy-Authorization` moves to the secret check, so a `trustOrigin` host keeps them (a behaviour change
listed under Breaking). *Evidence:* the spec contradiction XCUT-17 (seed origin vs trusted set) is resolved by judging
against the trusted set.

### 4.9 Context, waits, fork, side requests

**SD-47 — Context propagation.** `ContextPropagator.capture(): Restorer`; `Restorer.restore(): AutoCloseable`, whose
`close()` restores what was there before. A sync `send` captures nothing. `sendAsync` captures once on the calling
thread through every registered propagator; the async driver restores the snapshot around each engine segment (from a
resumption until the next suspension) on the executor thread, which covers every invocation of user code in that
segment, and closes the scopes in reverse order at the segment's end. `call.context.run(block)` restores the call's
context on any thread (body wrappers). *Rejected:* restoring around each individual invocation (same observable result,
one scope per hook). *Evidence:* approved design §7.4; OBS-24; ASYNC-9.

**SD-48 — Built-in propagators.** MDC: registered on every pipeline when `org.slf4j.MDC` is loadable (probed once with
`Class.forName(…, false, loader)`), built on `MdcSnapshot`, saving and restoring the previous map. Trace: when the call
has a call span (SD-62), the span is made current (`makeCurrentWithLoggingContext`) for each engine segment. These
replace the adapters' copies: `MdcSnapshot` in Netty, Reactor and the virtual-threads executor, and the coroutines
adapter's internal `MDCContext`. *Evidence:* #473 and #232 (SLF4J may be absent at run time, so an unconditional MDC
propagator would throw `NoClassDefFoundError` on every async call).

**SD-49 — `MdcSnapshot` becomes internal.** Its public users all go (adapters rewritten, the async instrumentation step
deleted); it keeps #374's save-and-restore `withMdc` and loses `@PublishedApi`. #374 closes. *Evidence:* #374;
`no-declaration-without-a-production-caller`.

**SD-50 — Waits.** `call.sleep(d)`: blocks interruptibly through the pipeline clock; if `d` exceeds `remaining()` it
sleeps until the deadline and throws `DeadlineExceededException`. `call.await(future)`: `future.get(remaining)`; on
timeout throws `DeadlineExceededException` without cancelling the future; `ExecutionException` is unwrapped (an
`IOException`, `RuntimeException` or `Error` cause is rethrown, another cause wrapped in `IOException`); a future
cancelled by someone else rethrows its `CancellationException`. `call.awaitUntil(wait)`: calls `wait.tryWait(remaining)`
(passing `Duration.ofNanos(Long.MAX_VALUE)` with no deadline) until it returns true, and throws
`DeadlineExceededException` once the deadline passes. All three: interrupt → flag restored, `InterruptedIOException`;
cancelled call → `InterruptedIOException`; each is a blocking region (SD-27). *Evidence:* approved design §6.2.

**SD-51 — Fork.** `call.fork(task)` submits to the call's executor (per-call, else the builder's), with the call's
context, deadline and cancellation, registered as a blocking region of the call; the returned future's `get`/`join`
claim and run the task inline when it has not started (no starvation on bounded pools), and with no executor the task
runs only when awaited. A fork calling `chain.proceed` throws `IllegalStateException`. When the interceptor that created
it returns, an unfinished fork is cancelled and abandoned; a response its side request produces later is closed on
arrival. *Evidence:* approved design §7.4.

**SD-52 — Side requests.** The side pipeline is built on first use from the same transport, clock, executor, scheduler,
propagators and event sinks, with Redirect and Retry configured as the main pipeline's, Logging capped at HEADERS when
the main pipeline has Logging, the secret check, and no Auth and no handlers. Its trusted set = {the side request's own
origin} ∪ the main pipeline's `trustOrigin` entries. `call.send(request)` is bound (the side call's deadline is the
parent's `remaining()`; cancelling the parent cancels it; it is not a re-send). `call.sideSender` is unbound (its own
options). Side calls raise events with `side = true`. *Evidence:* approved design §7.4; §3 row 15.

**SD-53 — Event-loop executors are rejected.** `sendAsync` throws `IllegalStateException` when the executor's class
hierarchy contains `io.netty.util.concurrent.EventExecutorGroup`; the first task on an executor fails the call when the
running thread's class implements `reactor.core.scheduler.NonBlocking`. Both checks compare class names through a
`ClassValue` cache, so core references neither library. *Evidence:* CALL-16's gap; NFR-1.

### 4.10 Built-in plugins

**SD-54 — Retry options and defaults.** `Retry.builder()`: `maxRetries` 2, `baseDelay` 200 ms, multiplier 2.0, jitter
0.2 (symmetric), `maxDelay` 8 s (cap on computed backoff), `maxWait` 60 s (cap on any single wait, server hints
included), `fixedDelay` none, `retryAfterHeaders` [`Retry-After`, `retry-after-ms`, `x-ms-retry-after-ms`], `retryIf` =
`Retry.defaultRetryIf()`, `delay` none, `idempotencyHeader` `Idempotency-Key`, `attemptHeader` none (closed #44's
per-attempt header, ported). `ServerOverrideRetryPredicate` (closed #42) moves to `plugins`. `build()` rejects a
negative `maxRetries` and a zero or negative duration. `describe()` flags an installed `Idempotency` whose header
differs from Retry's `idempotencyHeader`. *Evidence:* RETRY-12; `HttpRetryOptions` defaults at `a204323`; `maxWait`'s 60
s covers the common 429/503 hints while bounding a hidden wait.

**SD-55 — Retry behaviour.** Re-sendable iff (body is null and (method ∈ {GET, HEAD, OPTIONS, PUT, DELETE} or the
request carries the `idempotencyHeader`)) or (body is non-null and replayable). Deciding inputs: a body-less POST with
`Idempotency-Key` → retried; without it → one attempt; a PUT with a one-shot body → one attempt (the flat "idempotent or
replayable or header" reading would retry it). Default `retryIf`: the call's flags first (cancelled or deadline →
never); then a response's status by `RetryUtils.isRetryable(status)`; then an exception's `Retryable` capability found
on it or its cause chain; else `RetryUtils.isRetryable(throwable)`; an `InterruptedIOException` that is not a timeout on
an interrupted thread → never. Delay precedence: the `delay` option's non-null value, else the parsed hint, else
`fixedDelay`, else exponential backoff (deciding input: a 429 with `Retry-After: 5` under `fixedDelay` 1 s waits 5 s;
the reading "a fixed delay overrides hints" waits 1 s); every delay is clamped to 365 days before comparison. If the
delay exceeds `maxWait` or `remaining()`, Retry gives up and returns the last response (or rethrows the last failure)
without waiting. The retryable response is closed before the wait; the wait is `delay` (SD-25); the interrupt flag and
the call's flags are checked before each re-send, zero delay included. Failures of earlier attempts are attached as
suppressed to the final one, skipping the final one itself (#222); the trail is dropped on success. One internal
`RetryAfter` parser: first header in `retryAfterHeaders` that parses wins; one 365-day ceiling applied at its single
exit (#412, #266); HTTP-date accepts IMF-fixdate, RFC 850 and asctime (#314); `X-RateLimit-Reset` is parsed only when
the caller lists it (#322 left open). `RetryAfterParser` (public) is removed. *Evidence:* RETRY-5/7, XCUT-10, closed #17
(body-less POST without a key is not retried); approved design §7.4 (give up past the deadline or `maxWait`, resolving
RETRY-20's contradiction); #249, #283, #284, #405.

**SD-56 — The Auth slot.** Effective requirement = `options.security` (merged per SD-16) else the Auth plugin's
`defaultSecurity`, else anonymous. Alternative selection: the first alternative, in the requirement's list order, all of
whose schemes have a registered authenticator; an empty alternative is anonymous and always selectable; none selectable
→ `IllegalStateException` before sending (AUTH-4: never falls through). For the selected alternative the slot calls its
authenticators in the order they were registered with the Auth plugin (signers last), not in the requirement's key
order, using `authenticateAsync` when it returns non-null, else `authenticate` in a blocking region. On a 401 with at
least one `WWW-Authenticate` header, it asks the selected authenticators' `onChallenge` in registration order; the first
non-null replacement is replayed once, and only when its origin is trusted and its body is null or replayable; otherwise
the 401 is returned unclosed (AUTH-31). The replay passes the secret check and Logging but not the ATTEMPT handlers.
Raises `AuthChallenged` (replayed or blocked, and why). Deciding inputs: requirement [{`oauth`}, {`apiKey`}] with both
registered selects `oauth`, with only `apiKey` registered selects `apiKey`; authenticators registered [`apiKey`, `hmac`]
and a selected alternative written {`hmac`, `apiKey`} run `apiKey` then `hmac` (requirement order would run the signer
first and sign a request the key then changes). The HTTPS rule and trust rule of SD-43 come from the deleted `AuthStep`,
applied once in the slot for every authenticator. *Evidence:* §3 row 10; #220; #244 (challenge replay to another
origin).

**SD-57 — Built-in authenticators and the token credential.** `ApiKeyAuthenticator.header(scheme, name, key)` (its
header in `secretHeaders`), `.query(scheme, name, key)` (its parameter in `secretQueryParameters`), `.cookie(scheme,
name, key)` (appends to `Cookie`, already secret). `HttpBasicAuthenticator(scheme, user, password)`: up-front Basic,
UTF-8. `HttpBearerAuthenticator(scheme, credential, refreshAhead = 30 s)` over `TokenCredential.getToken(request,
sender)` / optional `getTokenAsync(request, sender)`, which take the sender per fetch (`call.sideSender`), never at
construction. The authenticator owns a cache keyed by `TokenRequest` (scopes), bounded to 64 keys (least recently used
evicted): wait-free reads; one in-flight fetch per key (single flight); a caller that finds a token inside
`refreshAhead` of expiry starts one detached refresh and uses the still-valid token; a caller with no valid token joins
the in-flight fetch with its own deadline (`call.await`); fetches never cache a failure. A detached fetch runs on the
call's executor when it has one, else inline on the first caller, bounded by min(fetch timeout, that caller's
`remaining()`); a waiter that gets another caller's `DeadlineExceededException` restarts the fetch if it has time left.
`authenticateAsync` is non-null and returns a completed stage when a valid token is cached. `onChallenge` evicts exactly
the rejected token and refetches when any `WWW-Authenticate` value offers Bearer (#239). Every credential type's
`toString` redacts (closed #47). *Evidence:* #463, #239, closed #32/#33; approved design §7.4 (shared fetches detached,
each waiter with its own deadline).

**SD-58 — `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer` are deleted** with
`InstrumentationContext.httpTracerFactory`; the core events replace their vocabulary. **Needs maintainer confirmation**
(#365 records "owner call"). *Rejected:* wiring them (a second event vocabulary beside `CoreEvents`). *Evidence:* `git
grep` over `sdk-*/src/main` for `.operationStarted(`, `.attemptStarted(` and the other callbacks prints nothing at
`a204323`.

**SD-59 — Redirect.** `Redirect.builder()`: `maxHops` 3 (0 disables), `allowedMethods`, `locationHeader`, `follow303`
false, `allowSchemeDowngrade` false, `shouldRedirect` (`RedirectPredicate` over `RedirectContext`). Today's rules
(REDIR-1…28) hold, plus: only `http`/`https` targets are followed (#245); the visited set and URL strings are allocated
only when the first redirect is followed; a method-preserving redirect with a one-shot body returns the 3xx open
(REDIR-6, checked before any re-send); raises `RedirectFollowed` (from, to, status, cross-origin by the trusted set,
names of headers Redirect removed). *Evidence:* #534; REDIR-29.

**SD-60 — The auth descriptor ladder is deleted** (`AuthDescriptor`, `AuthDescriptorResolver`, `AuthDescriptorTier`,
`AuthRequirement`, `AuthResolution`, `AuthResolutionException`, `AuthScheme`; no caller outside themselves), replaced by
`SecurityRequirement`. #292, #356 and #360 become moot. **Needs maintainer confirmation** (reverses closed #63).
*Evidence:* #460; `grep -lw` over `sdk-core/src/main` finds the ladder's names only in its own files.

**SD-61 — `BearerTokenProvider`, `KeyCredential`, `NamedKeyCredential` and the sealed `Credential` are deleted.** Their
consumers are the deleted steps and `sdk-example`; `TokenCredential` and the authenticators replace them; `BearerToken`
stays (no supertype). #361 and #294 become moot. *Evidence:* #460, #463.

**SD-62 — Logging options and tracing.** `Logging.builder()`: `level` (`HttpLogLevel.NONE | HEADERS | BODY_AND_HEADERS`,
default NONE), `allowedHeaderNames`, `allowedQueryParamNames` (`UrlRedactor.DEFAULT_ALLOWED`),
`redactedHeaderNamesLogged` true, `tracer` (none), `bodyPreviewMaxBytes` 8 KiB, `readAheadPreview` false. The tracer is
a Logging option: when set, the runtime opens one call span (name `operationName ?: "HTTP <method>"`) around the whole
call and Logging opens one child span per attempt with method, redacted URL, status, attempt and hop, ending it with the
error when one escapes (#262, #312). Logging absent, or at NONE without a tracer, adds no stage, no body wrapping and no
span. *Rejected:* a builder-level `tracer(…)` (spans without Logging would contradict "Logging absent: no work").
*Evidence:* approved design §8, §10.2 rule 4.

**SD-63 — Logging body observation.** Responses: an internal observer wraps the body source and records bytes as the
caller reads them (bounded preview, total count, truncation flag, read error), logging `http.response.body` when the
caller reaches the end or closes; no read-ahead by default. With `readAheadPreview` at BODY level and a known length ≤
`bodyPreviewMaxBytes` and a media type other than `text/event-stream`, Logging previews through `peek` before returning.
A response Retry or Redirect supersedes is logged before it is closed. Requests: a replayable body is previewed by a
separate bounded write and sent unwrapped (so `FileRequestBody` reaches the transport's fast path, #453); a
non-replayable body is teed through `LoggableRequestBody`, constructed directly (#341). `LoggableResponseBody` is
deleted (#343 moot); `LoggableRequestBody` becomes internal. No lock is held across a blocking read (#257). *Evidence:*
#448 (adopted except that the opt-in read-ahead stays, approved design §7.3), #453, #107, #108, #254.

**SD-64 — Log levels and secret redaction.** The effective level is the `Logging.LEVEL` attribute in scope (chain
attributes set by an upstream interceptor, else the call's options), else the plugin's `level`. A header in the secret
registry is never logged verbatim, even when allow-listed. *Evidence:* OBS-18; approved design §7.5.

**SD-65 — Idempotency.** CALL `onRequest`: for `methods` (POST, PUT, PATCH), sets `header` (`Idempotency-Key`) once per
call with `IdempotencyKeyGenerator.newKey()` (default random UUID), respecting an existing header; retries re-send the
same request, so the key is stable. *Evidence:* #538; the Kotlin function type of today's `keyStrategy` is replaced by a
`fun interface` (§B.1).

**SD-66 — UserAgent.** CALL `onRequest`, today's `ClientIdentityStep` behaviour (`Mode.APPEND` default, `REPLACE`),
tokens from `SdkInfo.defaultTokens()`. **SD-67 — SetDate.** ATTEMPT `onRequest`: sets `Date` from the pipeline clock
with `DateTimeRfc1123.format`, no fallback formatter (#379). **SD-68 — ThrowOnHttpError.** CALL `onResponse`:
`response.throwOnError()` (buffered ≤ 1 MiB, `HttpExceptionFactory`), so it sees only the final response.
`HttpExceptionFactory` decides "error status" once, with `Status.isError` and the `Status` constants: its 20 private
`SC_*` ints and the public `isErrorStatus(Int)` are deleted (#339), since once the recovery layer goes its only main
caller is `throwOnError`, which the plugin calls and which holds a `Status`. *Evidence:*
`.claude/skills/java-sdk-designing-code/references/deciding-once.md#decide-each-policy-once` (#339 is its example).

### 4.11 Events, `Monitor`, metrics

**SD-69 — Metrics leave the core.** `instrumentation.metrics` (`Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`),
`HttpInstrumentationOptions.meter` and the metric code in `InstrumentationEmitter` are deleted; the docs give a
`Monitor` subscriber recipe for request count and duration. #366's metrics half becomes moot; OBS-31/32/33 are amended.
**Needs maintainer confirmation** (#552 records the metric interfaces' fate as open). *Rejected:* keeping the SPI (no
production caller after #537). *Evidence:* approved design §9.

**SD-70 — Core events.** `EventDefinition.of(name, payloadType)`, identity-keyed. `EventSink { observes(definition);
accept(definition, payload, callId) }`; the builder keeps a list of sinks, delivered to in registration order;
`call.isObserved(d)` is `false` after one field check when the list is empty, else true when any sink observes `d`
(asked per emission, since `Monitor`'s subscriptions change at run time). Core and transports guard every emission with
`isObserved`, so an unobserved event allocates no payload. A throwing raw sink is caught and logged at WARN; the call
continues (XCUT-20). Payload fields:

| Event | Raised by, when | Payload fields |
|---|---|---|
| `CallStarted` | runtime, before CALL handlers | `callId`, `operationName`, `method`, `url` (redacted), `side` |
| `CallFinished` | runtime, after the outcome | `callId`, `operationName`, `method`, `url`, `outcome` (`SUCCESS`, `FAILURE`, `CANCELLED`, `DEADLINE_EXCEEDED`), `status`, `errorType`, `durationNanos`, `attempts`, `hops`, `side` |
| `AttemptStarted` | runtime, before each transport send | `callId`, `attempt`, `hop`, `replay`, `url` |
| `AttemptFinished` | runtime, after headers or failure | `callId`, `attempt`, `hop`, `replay`, `status`, `headers` (secrets redacted), `errorType`, `timeToHeadersNanos` |
| `RetryScheduled` | Retry | `callId`, `reason`, `delay`, `retryAfterUsed`, `nextAttempt` |
| `RedirectFollowed` | Redirect | `callId`, `from`, `to`, `status`, `crossOrigin`, `removedHeaders` |
| `AuthChallenged` | Auth | `callId`, `scheme`, `replayed`, `reason` |
| `CredentialRefreshed` | bearer authenticator | `callId`, `scheme`, `ahead` |
| `SecretStripped` | secret check | `callId`, `headerNames`, `queryParameterNames`, `targetOrigin` |
| `DeadlineExceeded` / `CallCancelled` | runtime | `callId`, `phase`, `elapsedNanos` |

**SD-71 — `Monitor`.** `Monitor.create()`, `subscribe(definition, handler): Subscription` (`close()` throws nothing),
copy-on-write lists, synchronous delivery on the raising thread in subscription order with the call's context present; a
throwing subscriber is caught and logged at WARN; events raised on a thread while `Monitor` is delivering on it are
dropped (a `ThreadLocal` in `Monitor`, which is delivery state, not call state). Derived pipelines share the instance.
**SD-72 — No async delivery in this PR** (EVT-10 stays a MAY, additive later). **SD-73 — What the gate proves about
events:** an idle `Monitor` adds no allocation (`monitorIdle`); "one field check" is an implementation note, not a claim
the PR asserts. *Evidence:* approved design §9; the gate measures bytes, not instructions.

### 4.12 SPI stabilisation and the kit

**SD-74 — `-jvm-default=no-compatibility` root-wide**, in the root `KotlinCompile` block
(`jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)`), in S2, so every new interface is built and tested in its shipped
shape. A deliberate departure from the styleguide's `all-compatibility` advice for published libraries (kotlin-jvm
1.10): no release or tag exists, and the compatibility mode keeps the shims #469 removes. *Evidence:* §B.4.

**SD-75 — SPI evolution rules.** User-implemented types (`HttpPlugin`, the hooks, `Interceptor`, `Authenticator`,
`TokenCredential`, `ContextPropagator`, `Restorer`, `HttpClient`, `Sender`, `EventSink`, `RetryPredicate`, `RetryDelay`,
`RedirectPredicate`, `IdempotencyKeyGenerator`, `EventHandler`, `TimedWait`) only gain default methods. SDK-implemented
types (`Call`, `Chain`, `Order`, `RequestOptions`, `AttributeKey`, `EventDefinition`, `RetryContext`, `RedirectContext`,
`PeekedResponse`, `CapturedContext`, the plugins) are final with internal constructors. Java-first:
`@Throws(IOException::class)`, `fun interface`s, `@JvmStatic`, `@JvmField` for constants, `@JvmOverloads` on defaulted
class members, no Kotlin function type in a published signature (today's `IdempotencyKeyStep.keyStrategy` and
`MdcSnapshot.withMdc` go), no value class. `Tracer`, which `Logging` takes, gets its short form as an interface default
overload `startSpan(name)` in place of the companion helper `Tracer.startSpan(tracer, name)` (#366's tracer half).
*Evidence:* approved design §10.3; §B.1 (a Java 8 class implements `HttpPlugin` and `Authenticator` overriding only
abstract members).

**SD-76 — Kit content.** `sdk-plugin-testing` holds `HttpPluginContract` (the plugin contract), `PluginHarness`
(scripted transport, fake clock, built on `sdk-core`'s test fixtures) and `HttpClientContract` (SD-34). It depends on
`sdk-core`, `sdk-core`'s test fixtures, JUnit 5 and `mockwebserver3`, and is in the root Kover aggregate with its own
self-tests. **SD-77 — The kit is not published in this PR**: it omits `dexpace.published-module`, is in
`apiValidation.ignoredProjects`, and #547 stays open for publication after #457. **SD-78 — Runtime coverage.** The
plugin contract runs on blocking, executor and virtual-thread paths in the kit (a `testOnJdk21` `Test` task with a JDK
21 launcher, wired into `check`, M11); the coroutine, Reactor and Netty paths run in those adapters' own test suites by
subclassing the contract. *Rejected:* one kit depending on kotlinx and Reactor (NFR-2's "core plus at most one
third-party library", the spec contradiction on the kit). *Evidence:* approved design §10.3; M11.

### 4.13 Consumers

**SD-79 — Adapter executors and SEAM-18.** The core has no default executor. The coroutines adapter defaults to the
sender's `executor()`, else `Dispatchers.IO.asExecutor()`; Reactor to the sender's, else `Schedulers.boundedElastic()`;
Netty requires one (the sender's or the argument). SEAM-18 is amended as §3 row 12 says.

**SD-80 — Coroutines adapter.** `suspend fun Sender.sendAwait(request, options = EMPTY, executor = …)`: cancelling the
coroutine cancels the future (which aborts the call); a response that arrives after cancellation is closed. `fun
Sender.events(request, options = EMPTY): Flow<ServerSentEvent>`: each collection sends its own request, reads on the
executor, closes the response on completion, error and cancellation. `execute`, `send`, `completableFutureOf` and
`asAsyncCoroutines` are removed (#234 moot). **SD-81 — Netty adapter.** `fun Sender.sendNetty(request, promiseExecutor,
options = EMPTY, executor = null): Future<Response>`: the promise lives on the event loop; the engine runs on `executor
?: sender.executor()` (never the event loop, SD-53); cancellation in either direction aborts the call; a response the
promise cannot take is closed. **SD-82 — Reactor adapter.** `sendMono(request, options = EMPTY, executor = null)`: one
`sendAsync` per subscription, dispose aborts the call. `events(request, options = EMPTY, scheduler = boundedElastic())`:
`Flux.usingWhen` over a per-subscription call, `Flux.generate` reading one event per request on `scheduler` (#324); the
reader-based `toFlux()` rejects a second subscriber with `IllegalStateException`. Reactor `Context` is not mapped to
thread-locals (§3 row 20) — **needs maintainer confirmation**.

**SD-83 — SSE.** An internal push parser `ServerSentEventParser` (`feed(bytes, offset, length)`, `endOfInput()`,
`poll()`) keeps partial-line state (a CR/LF pair and a BOM split across chunks) and partial-event state; a `pendingCr`
flag fixes CR-only endings one event late (#258); a growable byte array replaces `ByteArrayBuilder` (#424).
`ServerSentEventReader.next()` polls and reads one chunk from its source only when no complete event is queued.
`SseStream`, `Flow` and `Flux` are built on the reader. *Evidence:* #549, SSE-39.

**SD-84 — Paginators on `Sender`.** `Paginator(sender, initialRequest, strategy, maxPages, options)`;
`AsyncPaginator(sender, initialRequest, strategy, maxPages, options, executor = null)`, whose walk uses `executor ?:
sender.executor()` and fails at start with `IllegalStateException` when both are null (#406: `null` cannot mean
"inline"; the paired `(consumer)`/`(consumer, executor)` methods collapse to one each). The consumer runs on that
executor. Folds: #414 (`PageWalker` init, `isDone` check), #420 item 1 (`closeStagedPageQuietly`), #237
(`collectAllAsync` cancellation reaches the walk), #268 (SD-44). **SD-85 — `sdk-async-virtualthreads` is deleted**; the
docs give `builder.executor(Executors.newVirtualThreadPerTaskExecutor())`. **SD-86 — `sdk-example`** installs Auth (API
key), Logging, Idempotency, shows a derived pipeline and per-call options, and uses `Status.CREATED` (#442).

**SD-87 — `sdk-shrink-test`.** `ShrinkSurvivalApp` gains a sample third-party plugin (a hook, an interceptor and an
`Authenticator`), `sendAsync` with an executor, a `Monitor` subscription and `describe()` on both transports, asserting
results before printing the sentinel. It keeps the explicit `Io.installProvider` call: plugins are never
`ServiceLoader`-discovered (SD-35), and the fat jar the harness shrinks does not merge `META-INF/services` files, so a
`ServiceLoader` path is not this pull request's to guard. Keep rules: `sdk-core.pro` drops the `AsyncHttpClient` rule
and keeps `HttpClient`'s members (SD-33); a rule for the plugin SPI is added only if deleting it makes `r8Run` fail
(#505: the guard must reach what it claims). *Evidence:* M12.

**SD-88 — `OperationParams`.** `toRequestContext` is removed; `operationName` stays; generated code passes it as
`RequestOptions.operationName` (the codegen docs say so). *Evidence:* SEAM-28.

### 4.14 Spec, docs and bookkeeping

**SD-89 — Spec structure.** Section numbering §1–§20 is kept. New prefixes `PLUG` (plugins and ordering), `CALL` (the
call), `TRUST` (trusted origins and secrets), `EVT` (events); `PIPE` continues from PIPE-41 so the skills lint keeps
catching stale citations of retired `PIPE` ids (§9). Retired ids are never reused; a "Retired requirements" appendix
maps each to its successor. The 17 contradiction rows become amendments as SD-22, SD-27, SD-46, SD-55, SD-63 and SD-78
decide. #338's rows in rewritten sections are decided (RETRY-27/RETRY-20 by SD-55; RETRY-2/XCUT-6 by SD-55's
capability-first rule; PIPE-40/REDIR-6/22 in REDIR's favour by SD-59 and PIPE-52; §8.3 deleted). Appendix C's hand-kept
"664 requirements across 19 subsystems" line is replaced by the command that derives it.

**SD-90 — Docs.** Rewritten: `docs/pipelines.md`, `docs/architecture.md`, `docs/http.md` (context sections, transport
interface), `docs/http-body-logging-and-concurrency.md` (response logging, adapters), `README.md`, `docs/codegen/*`
(services hold a `Sender`). Historical documents (`docs/refs-comparison.md`, `docs/openai-java-deep-dive.md`,
`docs/implementation-plan.md`, `AUDIT.md`, `docs/superpowers/specs/2026-05-14-transport-layer-design.md`) are not
rewritten; each gains one line naming `a204323` as the revision its symbols describe.

**SD-91 — `CLAUDE.md` and skills: precondition.** Edits to `CLAUDE.md` (module table, Java-21 and detekt exceptions,
package list, architecture layers, "Build & Run"), `AGENTS.md` and `.claude/skills/*` (references to deleted paths,
modules and requirement ids) need the maintainer's own message or an issue filed before the build starts
(`java-sdk-curating-skills` "Upkeep"); they take scope `skills` and run the skills lint and its unit tests. Until then
S10 cannot finish and the build does not start.

**SD-92 — Closing.** One `Closes #N` line per issue the diff finishes (§1.2 and the issue ledger's "closes" column,
counted with `grep -c '^Closes #'`); partial issues are named with other verbs and never linked in the sidebar; #526 and
#459 close by comment after merge; moot issues of §1.3 are closed after merge with a comment naming the deleted symbol;
#524 and #552 bodies are updated in place.

**SD-93 — Title, body, Breaking.** Title `feat!: replace the step pipeline with plugins and one engine` (60 characters,
67 with ` (#553)` appended; re-measured at opening with the number it will get, which must stay ≤ 72). The body's
Breaking section is derived mechanically from `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^-[^-]'`, grouped
by class, each entry with what a caller writes instead, plus every behaviour break of §8.3.

**SD-94 — Tracker re-search** right before S1, with the terms of §12 and `created:>=2026-12-16`; each new issue joins
this design with a decision or is named outside it with the reason.

**SD-95 — "Companion spec"** in the approved design §11 and #548 means `docs/product-spec.md` §15 (instrumentation) and
§18 (async adapters); no other file exists.

**SD-96 — Design files land first.** This document and its two ledgers reach `main` in a docs pull request before S1, so
the build pull request adds no file under `docs/superpowers/`.

**SD-97 — detekt reach.** The detekt skip on `sdk-transport-jdkhttp` stays (re-enabling it is separate work with 71
findings, M10); the PR's lines there are held to detekt's rules in review.

**SD-98 — `Configuration`-sourced defaults** (#467's comment) are not designed here; #467 stays open with that
remainder.

---

## 5. Target architecture after the pull request

### 5.1 Modules

`grep -oE '^include\("[^"]+"\)' settings.gradle.kts` at the head lists, in order:

| Module | Published | Target | Change |
|---|---|---|---|
| `sdk-core` | yes | 8 | runtime replaced (§6) |
| `sdk-io-okio3` | yes | 8 | dump loses one bridge line (SD-74) |
| `sdk-async-coroutines`, `sdk-async-reactor`, `sdk-async-netty` | yes | 8 | rewritten over `Sender.sendAsync` (SD-80–SD-82) |
| `sdk-transport-okhttp` | yes | 8 | SPI v2, async path deleted, watchdog (SD-30) |
| `sdk-transport-jdkhttp` | yes | 11 | SPI v2, bridge takes `Call` (SD-32) |
| `sdk-serde-jackson` | yes | 8 | none (KDoc only) |
| `sdk-plugin-testing` | **no** (SD-77) | 8 | new |
| `sdk-benchmarks` | no | 8 bytecode, JDK 11 and 21 launchers | new (SD-7) |
| `sdk-shrink-test`, `sdk-example` | no | 11, 8 | migrated (SD-86, SD-87) |
| `sdk-async-virtualthreads` | — | — | **deleted** (SD-85) |

No module targets JDK 21 after the pull request; JDK 21 remains the CI daemon, a benchmark launcher and the
`testOnJdk21` launcher.

### 5.2 Packages and types (`sdk-core`)

Public types are those of SD-10. Internal types, all in `org.dexpace.sdk.core.http.pipeline` unless named:

| Internal type | Role |
|---|---|
| `CallPlan` | Immutable compilation of a builder: per-position hook arrays and interceptors, stage descriptors, secret registry, trusted origins, merged defaults, fast-path flags, side-pipeline holder |
| `Engine` (`proceedFrom`, `runCall`) | The one `suspend` implementation of a call |
| `Suspensions` (`awaitStage`, `delay`) | The only two leaf suspension points (SD-25) |
| `SyncDriver`, `AsyncDriver`, `CallFuture` | Drivers (SD-26); `CallFuture` is the `CompletableFuture` subclass whose external completion aborts the call |
| `BlockingRegions` | Per-call registry of threads in blocking regions, with the interrupt handshake (SD-27) |
| `OrderResolver` | Kahn's algorithm over (position, event) with the SD-38 key |
| `SecretCheck`, `Origin` | SD-40, SD-41 |
| `SidePipeline` | SD-52 |
| `Slots`: `RedirectStage`, `RetryStage`, `AuthStage`, `LoggingStage` | Slot loops, configured only through `@JvmSynthetic internal` builder methods |
| `plugins.RetryAfter` | The one `Retry-After` parser (SD-55) |
| `plugins.ObservedResponseBody`, `plugins.TokenCache` (in `auth`) | SD-63, SD-57 |
| `http.sse.ServerSentEventParser` | Push parser (SD-83) |
| `instrumentation.MdcSnapshot`, `instrumentation.MdcPropagator` | SD-48, SD-49 |
| `client.Call` internals | Mutable per-call state held in internal fields of the final `Call` (flags, deadline nanos, trust set, attempt, hop, driver, abort hooks) |

### 5.3 Shape of a call

```
send(request, options)
  │  merge options (SD-16); fast path 1 or 2? (SD-18) ─────────────────────────────► transport.execute
  ▼
CallStarted ─► [CALL: interceptors ─► onRequest hooks] ─► Redirect ─► Retry ─►
               [ATTEMPT: interceptors ─► onRequest hooks] ─► Auth ─► secret check ─► Logging ─► transport
CallFinished ◄─ [CALL: onResponse | onFailure hooks ◄─ interceptors unwind] ◄─ … ◄─ AttemptFinished ◄─┘
```

This is the approved design §5.1 with three reconciliations: the secret check handles untrusted origins only (§3 row 8);
Redirect builds each hop from its own downstream input (SD-42); positions and slots that are not configured are absent
from the plan, so they cost nothing (SD-24). The trusted set is fixed when the call starts (SD-40, SD-44, SD-45).

---

## 6. Component designs

API blocks below list, in condensed form, declarations that were compiled with the Kotlin 2.4.0 compiler under the
build's flags and called from a Java 8 class (§B.1): bodies, default-method bodies and KDoc are elided, and one block
may span several packages. A shape not compiled says so.

### 6.1 `Call`, `Chain`, `RequestOptions`, `AttributeKey`, `Sender`, `CapturedContext`

**Responsibility.** The caller-facing and plugin-facing per-call types.

```kotlin
package org.dexpace.sdk.core.client

public fun interface Sender {
    @Throws(IOException::class) public fun send(request: Request, options: RequestOptions): Response
    @Throws(IOException::class) public fun send(request: Request): Response
    public fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response>
    public fun sendAsync(request: Request, options: RequestOptions): CompletableFuture<Response>   // uses executor()
    public fun sendAsync(request: Request): CompletableFuture<Response>
    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>, options: RequestOptions, executor: Executor): CompletableFuture<T>
    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>, options: RequestOptions): CompletableFuture<T>
    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>): CompletableFuture<T>
    public fun executor(): Executor?                                                               // default null
    public companion object { @JvmStatic public fun of(transport: HttpClient): Sender }            // the empty pipeline
}

public class Call internal constructor(/* … */) {
    public val id: Long
    public val options: RequestOptions
    public val attempt: Int
    public val hop: Int
    public val isCancelled: Boolean
    public val context: CapturedContext
    public val sideSender: Sender
    public fun remaining(): Duration?
    @Throws(IOException::class) public fun sleep(duration: Duration)
    @Throws(IOException::class) public fun <T> await(future: Future<T>): T
    @Throws(IOException::class) public fun awaitUntil(wait: TimedWait)
    public fun <T> fork(task: Callable<T>): CompletableFuture<T>
    @Throws(IOException::class) public fun send(request: Request): Response
    public fun isObserved(event: EventDefinition<*>): Boolean
    public fun <T : Any> emit(event: EventDefinition<T>, payload: T)
    public fun onAbort(hook: Runnable)
    public companion object { @JvmField public val NONE: Call }
}

public fun interface TimedWait { @Throws(InterruptedException::class) public fun tryWait(remaining: Duration): Boolean }

package org.dexpace.sdk.core.http.request

public class AttributeKey<T : Any> private constructor(public val name: String, public val type: Class<T>) {
    public companion object { @JvmStatic public fun <T : Any> of(name: String, type: Class<T>): AttributeKey<T> }
}

public class RequestOptions private constructor(/* … */) {
    public val timeout: Duration?
    public val attemptTimeout: Duration?
    public val maxRetries: Int?
    public val security: SecurityRequirement?
    public val operationName: String?
    public fun <T : Any> attribute(key: AttributeKey<T>): T?
    public fun newBuilder(): Builder
    public class Builder {   // timeout, attemptTimeout, maxRetries, security, operationName, attribute(key, value), build()
    }
    public companion object { @JvmStatic public fun builder(): Builder; @JvmField public val EMPTY: RequestOptions }
}

package org.dexpace.sdk.core.http.pipeline

public class Chain internal constructor(/* … */) {
    public val call: Call
    @Throws(IOException::class) public fun proceed(request: Request): Response
    public fun <T : Any> with(key: AttributeKey<T>, value: T): Chain
    public fun <T : Any> attribute(key: AttributeKey<T>): T?
}

package org.dexpace.sdk.core.instrumentation

public fun interface ContextPropagator { public fun capture(): Restorer }
public fun interface Restorer { public fun restore(): AutoCloseable }
public class CapturedContext internal constructor(/* … */) { public fun run(block: Runnable) }
```

**Internal structure.** `Call` holds its mutable state in internal fields (one object per call); `Chain` holds the call,
the stage index, the attribute scope and the owning thread. `Chain.with` returns a new `Chain` whose attribute scope is
visible to downstream interceptors and to the slots; hooks read `call.options` only.

**Behaviour.** CALL-1 (one `Call`, no thread-bound call state), CALL-2 (id), CALL-3 (`Call.NONE`, SD-19), CALL-4/5
(SD-21), CALL-17 (SD-20), PIPE-48 (merge, SD-16), PLUG-12 (`proceed` re-callable; re-runs that position's hooks),
PIPE-60 (`Chain` used after its call completed, or `proceed` from a thread other than the interceptor's →
`IllegalStateException`), HTTP-34/35 amended (fields, validation), SEAM-28 amended (`operationName`).

**Failure, cancellation, interrupt.** `Call` members that block are blocking regions (SD-27); after cancellation they
throw `InterruptedIOException`; `Call.NONE.send` throws `IllegalStateException`.

**Resolves.** #443, #444, #445 (with SD-21 and SD-55), #447, #467 (options and defaults), #27.

**Tests.** `CallTest` (each member on `NONE` and on a live call, deadline arithmetic with a fake clock incl. a
`Duration.ofSeconds(Long.MAX_VALUE)` timeout), `RequestOptionsTest` (validation, merge deciding input of SD-16,
attribute identity, `equals`/`hashCode`), `ChainTest` (`proceed` twice re-runs the position's hooks twice; misuse
guards), a Java caller test compiling every overload (`src/test/java`).

### 6.2 The engine and its drivers

**Responsibility.** Run every call, for every kind of caller, with one implementation (approved design §7.2).

**Internal structure.** SD-24 to SD-27. `HttpPipeline.send` → fast path or `SyncDriver.run(call) { runCall(request) }`;
`sendAsync` → validate the executor (SD-14, SD-53), create `Call` and `CallFuture`, capture context (SD-47),
`executor.execute { AsyncDriver.start(call) { runCall(request) } }`. `runCall` raises `CallStarted`, calls
`proceedFrom(0, request)`, raises `CallFinished`, and on any exit closes the responses the call still holds.

#### 6.2.1 Continuation discipline

SD-25. The two leaves and their invariants:

| Leaf | Fast return | Registration | Resumption | Cancel / deadline |
|---|---|---|---|---|
| `awaitStage(stage)` | stage already complete → its value | `whenComplete` on the stage | via the coroutine's driver, after winning the CAS | CAS-win → resume with `InterruptedIOException` / `DeadlineExceededException`; a later `Response` is closed on arrival |
| `delay(d)` | `d ≤ 0` → return | sync: timed park in the driver; async: `scheduler.schedule`, else a blocking interruptible sleep in a region | via the driver | CAS-win → cancel the `ScheduledFuture` (#247) and resume with the cancellation |

#### 6.2.2 Dispatch rule and drivers

SD-26. PIPE-58: plugin code never runs on a transport's or the scheduler's threads. PIPE-59: an interrupted sync caller
aborts the call and gets `InterruptedIOException` with its flag restored, after the engine has closed what it held.

#### 6.2.3 Fast paths and allocation plan

SD-18. Allocation per call, by configuration (bytes measured by the gate; objects by construction):

| Configuration | Objects allocated beyond the transport's own |
|---|---|
| Empty pipeline, no timeout (fast path 1) | none |
| No handlers or slots, timeout or sink (fast path 2) | `Call`; a `Duration` per `remaining()` read |
| Default pipeline (Redirect, Retry), no redirect, no retry | `Call`; one continuation per stage (Redirect, Retry, transport) |
| A redirect happens | the visited set and URL strings, then the hop's request |
| A retry happens | the backoff computation's `Duration`, the suppressed-trail list on failures |
| Async call | `CallFuture`, the captured context (one `Restorer` per propagator), one task per resumption |
| Event observed | its payload |

#### 6.2.4 Cancellation

SD-27; CALL-6, CALL-7; PIPE-57; ASYNC-3 amended ("every completion of the returned future aborts the call, including
interrupting blocking code"); ASYNC-4 kept (the handshake); ASYNC-20 kept.

#### 6.2.5 Fallback

SD-9: trigger and shape.

#### 6.2.6 Threads held by an async call (corrects approved design §7.2's table)

| Configuration | Threads held while waiting for headers or backing off |
|---|---|
| JDK transport, hooks only, scheduler set | none |
| JDK transport, no scheduler | none while waiting for headers; one engine-executor thread during a backoff wait |
| Any interceptor on the path | one engine-executor thread for the downstream duration |
| OkHttp transport | one engine-executor thread blocked in `execute()` until headers (OkHttp's dispatcher threads are unused) |
| Cold token fetch, built-in bearer, executor and scheduler set | none |
| Cold token fetch, a blocking-only `Authenticator` | one engine thread for the fetch |
| Virtual-thread executor | carriers are released while virtual threads block (JDK 21+; the code holds no monitor) |
| Cancellation on JDK 11–15 | the call ends at once; the JDK keeps the exchange until its response arrives, which is then closed |

**Resolves.** #471; makes moot #218, #220, #222, #223, #235, #247, #285 (with the SD-23 rule).

**Tests.** Table-driven `EngineTest` over {sync, async on a direct executor, async on a pool, async on a virtual thread}
× {blocking transport, async transport completing inline, async transport completing on its own thread} × {no slot, each
slot}; a dispatch test recording the thread of every hook, interceptor, authenticator and event against the transport's
and scheduler's thread names; cancellation in every phase (queued, in a hook, in a blocking interceptor, awaiting
headers, in backoff, reading the body after delivery) for `cancel(true)`, `cancel(false)`, `orTimeout`,
`completeExceptionally` and a sync interrupt, each asserting the transport's abort, the closes and the flag; the
interrupt-poisoning test (a pooled thread's next task sees no interrupt, run 20 times); NFR-19's no-thread-held test
(§10.4).

### 6.3 Transport SPI v2 and both transports

```kotlin
package org.dexpace.sdk.core.client

public fun interface HttpClient : AutoCloseable {
    @Throws(IOException::class) public fun execute(request: Request, call: Call): Response
    @Throws(IOException::class) public fun execute(request: Request): Response                       // = execute(request, Call.NONE)
    public fun executeAsync(request: Request, call: Call): CompletionStage<Response>?                 // default null
    override fun close()                                                                             // default no-op
}

public object TransportFailures {
    @JvmStatic @Throws(IOException::class) public fun checkBeforeSend(call: Call)
    @JvmStatic public fun classify(error: IOException, call: Call): IOException
    @JvmStatic public fun interrupted(error: InterruptedException, call: Call): InterruptedIOException
}
```

**Behaviour.** SD-29–SD-33. SEAM-11/12/13/14/16/17 amended; TRANSPORT-3/4/5/7/8/9/12/20/21/23 amended; new TRANSPORT-31
(time to headers), TRANSPORT-32 (classification by flags), TRANSPORT-33 (`onAbort`, SHOULD), TRANSPORT-34
(`executeAsync` only when non-blocking), TRANSPORT-35 (native redirects and retries off, BYO included), TRANSPORT-36
(JDK 11–15: no native cancel; late response closed).

| Concern | OkHttp | JDK |
|---|---|---|
| Members | `execute` | `execute`, `executeAsync` |
| Time to headers | `okio.AsyncTimeout` per attempt, exited at headers | `HttpRequest.timeout(min(remaining, responseTimeout))`, ≥ 1 ms |
| Abort | `call.onAbort { okCall.cancel() }` | `call.onAbort { if (JDK ≥ 16) inFlight.cancel(true) }`; sync relies on the engine's interrupt |
| Classification | `TransportFailures.classify`, watchdog fire on an un-expired call → retryable `NetworkException` | same; bridge takes `call` |
| BYO client | derived with redirects and connection retries off | rejected when it follows redirects |
| Deleted | `AsyncHttpClient` supertype, `executeAsync` ×2, `Callback`, `failedFuture`, `closeQuietly`, `asNetworkException`, 8 async tests | `AsyncHttpClient` supertype, the options overloads, `internal/TransportFailures.kt` (moved to core) |

**Failure, cancellation, interrupt.** A cancelled call never surfaces as `NetworkException` (M4); a deadline-aborted
attempt is `DeadlineExceededException` when the call deadline passed, else a retryable `NetworkException`.

**Resolves.** #529; #394, #401, #243, #397, #248, #276; #455 and #458 in part.

**Tests.** Each transport's suite extends `HttpClientContract` (§10.3) and keeps its native-specific tests (proxy,
restricted headers, body publishers, close ownership); the 19 async-path tests are replaced by the contract's async
cases (JDK) or deleted with the path (OkHttp).

### 6.4 Plugin model, ordering, `build()` validation, `describe()`

```kotlin
package org.dexpace.sdk.core.http.pipeline

public interface HttpPlugin {
    public val id: String
    public val version: String?          // default null
    public val requires: Set<String>     // default empty
    public val requiresSdk: String?      // default null
    public fun install(builder: HttpPipelineBuilder)
}
public enum class Position { CALL, ATTEMPT }
public class Order private constructor(/* … */) {
    public fun andBefore(vararg pluginIds: String): Order
    public fun andAfter(vararg pluginIds: String): Order
    public companion object {
        @JvmField public val NONE: Order
        @JvmStatic public fun before(vararg pluginIds: String): Order
        @JvmStatic public fun after(vararg pluginIds: String): Order
    }
}
public fun interface RequestHook  { @Throws(IOException::class) public fun onRequest(request: Request, call: Call): Request }
public fun interface ResponseHook { @Throws(IOException::class) public fun onResponse(response: Response, call: Call): Response }
public fun interface FailureHook  { public fun onFailure(error: IOException, call: Call): IOException }
public fun interface Interceptor  { @Throws(IOException::class) public fun intercept(request: Request, chain: Chain): Response }

public class HttpPipeline private constructor(/* … */) : Sender {
    @Throws(IOException::class) override fun send(request: Request, options: RequestOptions): Response
    override fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response>
    override fun executor(): Executor?
    public fun newBuilder(): HttpPipelineBuilder
    public fun asTransport(): HttpClient
    public fun describe(): String
    public companion object { @JvmStatic public fun builder(transport: HttpClient): HttpPipelineBuilder }
}

public class HttpPipelineBuilder internal constructor(/* … */) {
    public fun install(plugin: HttpPlugin): HttpPipelineBuilder
    public fun remove(pluginId: String): HttpPipelineBuilder
    @JvmOverloads public fun onRequest(position: Position, order: Order = Order.NONE, hook: RequestHook): HttpPipelineBuilder
    @JvmOverloads public fun onResponse(position: Position, order: Order = Order.NONE, hook: ResponseHook): HttpPipelineBuilder
    @JvmOverloads public fun onFailure(position: Position, order: Order = Order.NONE, hook: FailureHook): HttpPipelineBuilder
    @JvmOverloads public fun intercept(position: Position, order: Order = Order.NONE, interceptor: Interceptor): HttpPipelineBuilder
    public fun defaults(options: RequestOptions): HttpPipelineBuilder
    public fun executor(executor: Executor): HttpPipelineBuilder
    public fun scheduler(scheduler: ScheduledExecutorService): HttpPipelineBuilder
    public fun clock(clock: Clock): HttpPipelineBuilder
    public fun propagate(propagator: ContextPropagator): HttpPipelineBuilder
    public fun trustOrigin(origin: String): HttpPipelineBuilder
    public fun secretHeader(name: HttpHeaderName): HttpPipelineBuilder
    public fun secretQueryParameter(name: String): HttpPipelineBuilder
    public fun eventSink(sink: EventSink): HttpPipelineBuilder
    public fun build(): HttpPipeline
}
```

**Behaviour.** SD-35–SD-39. PLUG-1 (id, replace in place, remove), PLUG-2 (positions), PLUG-3 (hooks run inline and must
not block; interceptors may block and hold their thread), PLUG-4 (interceptors wrap the position's hooks; a second
`proceed` re-runs them), PLUG-5 (SD-38's algorithm and key), PLUG-6 (unmatched constraints), PLUG-7 (`requires`), PLUG-8
(`requiresSdk`), PLUG-9 (all problems at once), PLUG-10 (all composition in `build()`), PLUG-11 (plugin state in the
instance, shared by calls and derived pipelines; `java.util.concurrent`, never `synchronized`), PLUG-15 (slot
configuration unreachable; reserved ids), PLUG-16 (`onFailure` scope, below), PLUG-17 (`install()` timing and the
application-only methods), PIPE-49 (`newBuilder()`), PIPE-50 (`describe()`).

PLUG-16, `onFailure` scope: a position's `FailureHook`s receive every `IOException` raised after the position was
entered — by its own `onRequest` hooks, by anything downstream, and by its own `onResponse` hooks — and fold over it:
`e₁ = h₁.onFailure(e₀)`, `e₂ = h₂.onFailure(e₁)`, …; a hook that throws an `IOException` replaces the error (the
previous one attached as suppressed) and the fold continues; a non-`IOException` from a hook propagates at once (SD-23).
Deciding input: a CALL `onRequest` hook throws `IOException` and a CALL `FailureHook` is registered → the hook runs (the
reading "only downstream failures" would skip it). This keeps the recovery layer's invariant that a pre-transport
failure never bypasses failure handling (`docs/pipelines.md`, RecoveryChain "Key correctness invariant").

**Resolves.** #446 (positions and slots instead of stages), #443 (re-callable `proceed`), #281 (moot).

**Tests.** Table-driven `OrderResolverTest` (SD-38's two deciding inputs; ties; cycles; unmatched; interceptors vs
hooks; replacement in place keeps position), `BuildValidationTest` (every problem kind, reported together and sorted;
`requiresSdk` pre-release ordering and `unknown`), `InstallScopeTest` (each application-only method throws inside
`install()`; reserved id), `DescribeTest` (golden text for three pipelines), a Java plugin test in `src/test/java`.

### 6.5 Slots and response ownership

**Responsibility.** The four runtime-owned loops and the rules for who closes which response (approved design §5.1,
§7.3).

**Behaviour.** PIPE-46 (order), PIPE-51 (a second `proceed` closes the response the first returned), PIPE-52 (an
exception or cancellation escaping the call closes every response the call holds; exceptions never carry live bodies),
PIPE-53 (normal return: the caller owns the result; an interceptor that discards a response it received closes it),
PIPE-54 (the runtime never wraps request bodies; Redirect, Retry and the Auth replay check `isReplayable()` before any
re-send and decline instead; an interceptor's second `proceed` with a consumed one-shot body reaches the body's guard,
whose `IllegalStateException` propagates unchanged), REDIR-22 kept, RETRY-35 kept (Retry closes a retryable response
before its wait). #338's PIPE-40/REDIR-6/22 row is decided by PIPE-52.

**Resolves.** #282 (a throwing redirect predicate leaks the 3xx), #453 (with SD-63).

**Tests.** Every exit of every slot and of `Chain.proceed` counts closes with a tracking body and `LeakDetector`
(`.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#failure-path-tests-count-closes`).

### 6.6 Trusted origins and the secret check

**Behaviour.** SD-40–SD-46. TRUST-1 (trusted set), TRUST-2 (registry: headers and query parameters), TRUST-3 (the check:
placement, action, `SecretStripped`), TRUST-4 (trusted requests unaltered, any scheme), TRUST-5 (logs and events
redact), TRUST-6 (scope: body-borne secrets excluded), TRUST-7 (Redirect builds hops from its own input), TRUST-8
(nested pipelines inherit), TRUST-9 (paginator anchor), TRUST-10 (plugins cannot widen the trusted set). REDIR-8/9,
AUTH-29, XCUT-16/17 amended; REDIR-11 deleted (marker gone).

**Failure behaviour.** The check never throws; a malformed URL is treated as untrusted (strip everything).

**Resolves.** #228 (critical), #219 (moot), #244, #268.

**Tests.** §10.5's security suite.

### 6.7 Context propagation, waits, fork, side requests

**Behaviour.** SD-47–SD-53. CALL-8 (waits), CALL-9 (with a scheduler waits suspend, otherwise they block interruptibly;
RETRY-26 amended: blocking waits use `LockSupport`/`Clock.sleep`, never a monitor), CALL-10/11 (context), CALL-12
(fork), CALL-13/14 (side requests; the side pipeline runs the secret check), CALL-15 (shared token fetches), CALL-16
(event-loop rejection), CALL-18 (deadline enforcement at suspended points). OBS-24, ASYNC-8/9/10, SEAM-24 amended;
ASYNC-12 deleted.

**Resolves.** #374; #473's run-time hazard avoided (MDC propagator only when SLF4J loads).

**Tests.** `PropagationTest` (MDC visible in every hook on an executor thread, previous MDC restored after each segment,
nothing captured on the sync path, no SLF4J on the classpath: a test task with `slf4j-api` excluded runs `sendAsync`
without `NoClassDefFoundError`); `WaitsTest` (each wait: deadline, interrupt, cancel, never cancelling a foreign
future); `ForkTest` (inline claim on a one-thread pool, abandonment on interceptor return, late side response closed);
`SidePipelineTest` (no Auth, no handlers, HEADERS cap, cross-origin redirect strips a side request's `Authorization`).

### 6.8 Built-in plugins

```kotlin
package org.dexpace.sdk.core.http.pipeline.plugins

public class Redirect private constructor(/* … */) : HttpPlugin {     // ID = "dexpace.redirect"
    public class Builder internal constructor() {
        public fun maxHops(value: Int): Builder
        public fun allowedMethods(value: Set<Method>): Builder
        public fun locationHeader(value: HttpHeaderName): Builder
        public fun follow303(value: Boolean): Builder
        public fun allowSchemeDowngrade(value: Boolean): Builder
        public fun shouldRedirect(value: RedirectPredicate?): Builder
        public fun build(): Redirect
    }
    public companion object { public const val ID: String; @JvmStatic public fun builder(): Builder }
}
public class RedirectContext internal constructor(/* request, response, location: URL, hop, crossOrigin, call */)
public fun interface RedirectPredicate { public fun shouldRedirect(context: RedirectContext): Boolean }

public class Retry private constructor(/* … */) : HttpPlugin {        // ID = "dexpace.retry"
    public class Builder internal constructor() {
        public fun maxRetries(value: Int): Builder
        public fun baseDelay(value: Duration): Builder
        public fun maxDelay(value: Duration): Builder
        public fun maxWait(value: Duration): Builder
        public fun fixedDelay(value: Duration?): Builder
        public fun retryAfterHeaders(value: List<HttpHeaderName>): Builder
        public fun retryIf(value: RetryPredicate): Builder
        public fun delay(value: RetryDelay): Builder
        public fun idempotencyHeader(value: HttpHeaderName): Builder
        public fun attemptHeader(value: HttpHeaderName?): Builder
        public fun build(): Retry
    }
    public companion object {
        public const val ID: String
        @JvmStatic public fun builder(): Builder
        @JvmStatic public fun defaultRetryIf(): RetryPredicate
    }
}
public class RetryContext internal constructor(/* request, call, attempt, response?, error?, retryAfter? */)
public fun interface RetryPredicate { public fun shouldRetry(context: RetryContext): Boolean }
public fun interface RetryDelay { public fun delay(context: RetryContext): Duration? }

public class Auth private constructor(/* … */) : HttpPlugin {         // ID = "dexpace.auth"
    public class Builder internal constructor() {
        public fun authenticator(value: Authenticator): Builder
        public fun defaultSecurity(value: SecurityRequirement): Builder
        public fun build(): Auth
    }
    public companion object { public const val ID: String; @JvmStatic public fun builder(): Builder }
}

public enum class HttpLogLevel { NONE, HEADERS, BODY_AND_HEADERS }
public class Logging private constructor(/* … */) : HttpPlugin {      // ID = "dexpace.logging"
    public class Builder internal constructor() {
        public fun level(value: HttpLogLevel): Builder
        public fun allowedHeaderNames(value: Set<HttpHeaderName>): Builder
        public fun allowedQueryParamNames(value: Set<String>): Builder
        public fun redactedHeaderNamesLogged(value: Boolean): Builder
        public fun tracer(value: Tracer): Builder
        public fun bodyPreviewMaxBytes(value: Int): Builder
        public fun readAheadPreview(value: Boolean): Builder
        public fun build(): Logging
    }
    public companion object {
        public const val ID: String
        @JvmField public val LEVEL: AttributeKey<HttpLogLevel>
        @JvmStatic public fun builder(): Builder
    }
}

public class Idempotency private constructor(/* … */) : HttpPlugin {  // ID = "dexpace.idempotency"
    public class Builder internal constructor() {
        public fun header(value: HttpHeaderName): Builder
        public fun methods(value: Set<Method>): Builder
        public fun keyGenerator(value: IdempotencyKeyGenerator): Builder
        public fun respectExisting(value: Boolean): Builder
        public fun build(): Idempotency
    }
    public companion object { public const val ID: String; @JvmStatic public fun builder(): Builder }
}
public fun interface IdempotencyKeyGenerator { public fun newKey(): String }

public class UserAgent private constructor(/* … */) : HttpPlugin {    // ID = "dexpace.user-agent"
    public enum class Mode { APPEND, REPLACE }
    public class Builder internal constructor() {
        public fun addToken(token: String): Builder
        public fun headerName(value: HttpHeaderName): Builder
        public fun mode(value: Mode): Builder
        public fun build(): UserAgent
    }
    public companion object { public const val ID: String; @JvmStatic public fun builder(): Builder }
}
public class SetDate private constructor() : HttpPlugin {             // ID = "dexpace.set-date"; create()
}
public class ThrowOnHttpError private constructor() : HttpPlugin {    // ID = "dexpace.throw-on-http-error"; create()
}

package org.dexpace.sdk.core.auth

public interface Authenticator {
    public val scheme: String
    public val secretHeaders: Set<HttpHeaderName>           // default setOf(AUTHORIZATION)
    public val secretQueryParameters: Set<String>           // default empty
    @Throws(IOException::class) public fun authenticate(request: Request, call: Call, scopes: List<String>): Request
    public fun authenticateAsync(request: Request, call: Call, scopes: List<String>): CompletionStage<Request>?   // default null
    @Throws(IOException::class) public fun onChallenge(rejected: Request, response: Response, call: Call, scopes: List<String>): Request? // default null
}
public class SecurityRequirement private constructor(/* … */) {
    public val alternatives: List<Map<String, List<String>>>
    public fun or(other: SecurityRequirement): SecurityRequirement
    public class Builder { public fun alternative(schemes: Map<String, List<String>>): Builder; public fun build(): SecurityRequirement }
    public companion object {
        @JvmField public val ANONYMOUS: SecurityRequirement
        @JvmStatic public fun of(scheme: String, vararg scopes: String): SecurityRequirement
        @JvmStatic public fun builder(): Builder
    }
}
public class TokenRequest(public val scopes: List<String>)
public fun interface TokenCredential {
    @Throws(IOException::class) public fun getToken(request: TokenRequest, sender: Sender): BearerToken
    public fun getTokenAsync(request: TokenRequest, sender: Sender): CompletionStage<BearerToken>?             // default null
}
public class ApiKeyAuthenticator private constructor(/* … */) : Authenticator {
    public companion object {
        @JvmStatic public fun header(scheme: String, name: HttpHeaderName, key: String): ApiKeyAuthenticator
        @JvmStatic public fun query(scheme: String, name: String, key: String): ApiKeyAuthenticator
        @JvmStatic public fun cookie(scheme: String, name: String, key: String): ApiKeyAuthenticator
    }
}
public class HttpBasicAuthenticator(scheme: String, user: String, password: String) : Authenticator
public class HttpBearerAuthenticator @JvmOverloads constructor(
    scheme: String, credential: TokenCredential, refreshAhead: Duration = Duration.ofSeconds(30),
) : Authenticator
```

`ServerOverrideRetryPredicate` moves to `plugins` and implements `RetryPredicate`; its body was not recompiled (it reads
`RetryContext.response` instead of `HttpRetryCondition.response`). Plugin ids are `const val`s on each companion.

| Plugin | Kind | Rules | Folded issues | Tests (replacing) |
|---|---|---|---|---|
| Redirect | slot, default on | SD-59, SD-42, SD-46; REDIR-1…28 kept or amended; REDIR-29/30/31 | #245, #282; moots #218, #219 | `RedirectTest` table-driven: 301/302/303/307/308 × body absent/replayable/one-shot × method × same/cross origin × host name/IPv4/[IPv6] ± userinfo/port × target scheme; `shouldRedirect = { true }` (replaces `RedirectStepTest`, 1,346 lines) |
| Retry | slot, default on | SD-54, SD-55; RETRY-1…45 kept or amended; RETRY-46…50 | #405, #412, #266, #314, #283, #284, #249, #236, #248; moots #222, #223, #247, #238, #265, #316–#318, #487 | `RetryTest` table-driven over status × exception × body × method × header × hints × `maxWait` × deadline × scheduler presence; `RetryAfterTest` (every form; 365-day ceiling incl. `X-RateLimit-Reset` with `Long.MAX_VALUE / 2`; RFC 850 and asctime dates) (replaces `RetryStepTest` 2,232, `DefaultAsyncRetryStepTest` 753, `RetryRecoveryTest` 827, `BackoffCalculatorTest`, `RetryAfterParserTest`, `RetrySettingsTest`, `RetryDefaultsReconciliationTest`) |
| Auth | slot | SD-56, SD-57, SD-43; AUTH-1…38 amended or kept; AUTH-39…45 | #228, #239, #244; moots #220, #294, #361 | `AuthTest`: selection deciding inputs, authenticator order, HTTPS × trust table, challenge replay × body × origin, bearer cache concurrency (single flight under 32 threads, refresh-ahead, per-waiter deadline, failure not cached, LRU bound) (replaces `AuthStepTest`, `BearerTokenAuthStepTest`, `AsyncBearerTokenAuthStepTest`) |
| Logging | slot | SD-62–SD-64; OBS-17/18/20/34/36/37/42 amended; OBS-44/45/46; BODY-22…29 amended; BODY-38/41 | #448, #453, #341, #343, #107, #108, #254, #257, #262, #312 | `LoggingTest`: level × body kind (replayable, one-shot, file, unknown length, SSE) × read pattern (full, partial, none, error); spans with a recording fake tracer (replaces `InstrumentationStepTest`, `AsyncInstrumentationStepTest`, `BodyPreviewTest`) |
| Idempotency | CALL `onRequest` | SD-65; RECOV-32 → amended into the plugin | #472 (usable) | port of `IdempotencyKeyStepTest` |
| UserAgent | CALL `onRequest` | SD-66; RECOV-33 amended | #472 | port of `ClientIdentityStepTest` |
| SetDate | ATTEMPT `onRequest` | SD-67 | #379 | port of `SetDateStepTest` without the fallback cases |
| ThrowOnHttpError | CALL `onResponse` | SD-68; PIPE-37 amended | #339; moots #235's async half | port of `ThrowOnHttpErrorStepTest`; `HttpExceptionFactoryTest` without the `isErrorStatus` block |

### 6.9 Events, `EventSink`, `Monitor`, metrics removal

```kotlin
package org.dexpace.sdk.core.http.pipeline.events

public class EventDefinition<T : Any> private constructor(public val name: String, public val payloadType: Class<T>) {
    public companion object { @JvmStatic public fun <T : Any> of(name: String, payloadType: Class<T>): EventDefinition<T> }
}
public interface EventSink {
    public fun observes(definition: EventDefinition<*>): Boolean
    public fun <T : Any> accept(definition: EventDefinition<T>, payload: T, callId: Long)
}
public object CoreEvents { @JvmField public val RETRY_SCHEDULED: EventDefinition<RetryScheduled> /* one field per row of SD-70 */ }
public class RetryScheduled internal constructor(/* fields of SD-70 */)

package org.dexpace.sdk.core.http.pipeline.plugins

public class Monitor private constructor() : HttpPlugin {             // ID = "dexpace.monitor"
    public fun <T : Any> subscribe(definition: EventDefinition<T>, handler: EventHandler<T>): Subscription
    public companion object { public const val ID: String; @JvmStatic public fun create(): Monitor }
}
public fun interface EventHandler<T : Any> { public fun handle(payload: T, callId: Long) }
public fun interface Subscription : AutoCloseable { override fun close() }
```

Only `RetryScheduled` among the payload classes was compiled; the others follow its shape with SD-70's fields.

**Behaviour.** SD-69–SD-73. EVT-1…14 (EVT-10, async delivery, stays MAY and unimplemented; EVT-14: a throwing raw sink
is caught and logged), OBS-28/29/30/31/32/33 amended (metrics and the HTTP-tracer vocabulary leave core), XCUT-20
amended.

**Resolves.** #545, #468 (metrics part), #365 (if SD-58 is confirmed), #366 (metrics half moot, tracer half SD-75).

**Tests.** `EventsTest`: each core event raised once per occurrence with redacted fields (a URL with userinfo and a
secret query value; a secret header in `AttemptFinished.headers`); no payload allocated when unobserved (a payload
factory counting invocations); a throwing sink does not fail the call. `MonitorTest`: order, concurrent
subscribe/unsubscribe during delivery, re-entrancy drop, throwing subscriber, shared across derived pipelines.

### 6.10 Paginators on `Sender`

```kotlin
package org.dexpace.sdk.core.pagination

public class Paginator<T> @JvmOverloads constructor(
    sender: Sender, initialRequest: Request, strategy: PaginationStrategy<T>,
    maxPages: Long = Long.MAX_VALUE, options: RequestOptions = RequestOptions.EMPTY,
)
public class AsyncPaginator<T> @JvmOverloads constructor(
    sender: Sender, initialRequest: Request, strategy: PaginationStrategy<T>,
    maxPages: Long = Long.MAX_VALUE, options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null,
) {
    public fun forEachAsync(consumer: Consumer<in T>): CompletableFuture<Void>
    public fun collectAllAsync(): CompletableFuture<List<T>>
    public fun forEachPageAsync(consumer: Consumer<in Page<T>>): CompletableFuture<Void>
}
```

**Behaviour.** SD-84, SD-44. PAGE-25/28/29/33/36 amended; PAGE-37 new (cross-origin next page credential-free;
non-`http(s)` next ends the stream; PAGE-19/23 amended to match). Each page is its own call: `timeout` bounds a page,
not the walk.

**Tests.** Ports of `PaginatorTest`/`AsyncPaginatorTest` onto a scripted `Sender`; #268's cross-origin and `file:`
links; #237's cancellation reaching an in-flight page; consumer thread is the executor's.

### 6.11 Push SSE parser

SD-83 (internal; no public signature). SSE-2/12/14/16/39 amended; SSE-42 new. **Tests:** every WHATWG terminator split
at every byte offset across two and three chunks; a BOM split across chunks; CR-only stream delivers each event on its
own line end (#258); the reader reads only when no event is queued (a counting source).

### 6.12 Adapters

```kotlin
// sdk-async-coroutines, file facade Coroutines
public suspend fun Sender.sendAwait(
    request: Request, options: RequestOptions = RequestOptions.EMPTY,
    executor: Executor = executor() ?: Dispatchers.IO.asExecutor(),
): Response
public fun Sender.events(request: Request, options: RequestOptions = RequestOptions.EMPTY): Flow<ServerSentEvent>

// sdk-async-reactor, file facade ReactorAdapters
@JvmOverloads public fun Sender.sendMono(request: Request, options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null): Mono<Response>
@JvmOverloads public fun Sender.events(request: Request, options: RequestOptions = RequestOptions.EMPTY, scheduler: Scheduler = Schedulers.boundedElastic()): Flux<ServerSentEvent>

// sdk-async-netty, file facade NettyAdapters
@JvmOverloads public fun Sender.sendNetty(request: Request, promiseExecutor: EventExecutor,
    options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null): Future<Response>
```

Compiled against kotlinx-coroutines 1.11.0, reactor-core 3.8.5 and netty-common 4.2.13 (§B.1); the `Flow` and `Flux`
bodies were stubs. The reader-based `ServerSentEventReader.toFlux()` keeps its name and gains the single-subscriber
guard; its body was not compiled.

**Behaviour.** SD-79–SD-82, SD-85. ASYNC-6/13/19/21/22 kept or amended; ASYNC-23 (adapter contract), ASYNC-24
(defaults), ASYNC-25 (late response closed), ASYNC-26 (SSE `Flow`/`Flux`: one call per subscription, reads on the
scheduler, response closed on completion, error and cancellation). ASYNC-15/16 deleted (no adapter owns an executor).

**Resolves.** #324, #270, #271, #459 (except Netty deletion), moots #234, #325.

**Tests.** Each adapter runs `HttpPluginContract` on its route (§10.2) plus: cancellation in each direction aborts the
call (the server sees the socket closed); the completion/cancellation race closes the late response (20 runs); SSE with
two subscribers makes two requests; reads happen on a `boundedElastic` thread when requested from `parallel()`.

### 6.13 `Response.buffered` and `Response.peek`

```kotlin
@file:JvmName("ResponseExtensions")
package org.dexpace.sdk.core.http.response

@Throws(IOException::class) public fun Response.buffered(maxBytes: Long): Response
@Throws(IOException::class) public fun Response.peek(maxBytes: Long): PeekedResponse
public class PeekedResponse internal constructor(public val response: Response, /* … */) { public fun preview(): ByteArray }
```

**Behaviour.** SD-28; BODY-39/40. **Tests:** over/at/under the cap; the original closed on every path; `peek` then full
read equals the original bytes; a source error during `peek` closes the original and propagates.

### 6.14 Exceptions

```kotlin
package org.dexpace.sdk.core.http.response.exception

public class DeadlineExceededException(message: String, cause: Throwable? = null) : IOException(message, cause), Retryable {
    override val isRetryable: Boolean // false
}
```

**Behaviour.** SD-22, SD-23. XCUT-1/2/4, RETRY-4/24, TRANSPORT-4/20 amended: an attempt-level or native timeout with
call time left stays a retryable `NetworkException`; reaching the call deadline is `DeadlineExceededException`, the
taxonomy's third branch (neither a protocol error nor a retryable transport error). The glossary's "Transport error"
entry follows.

### 6.15 SPI stabilisation and the conformance kit

SD-74–SD-78. The kit's public surface (`HttpPluginContract`, `PluginHarness`, `HttpClientContract`) is not shown
compiled: it is unpublished in this pull request and its shape follows the cases of §10.2 and §10.3. NFR-2 is kept: an
unpublished test-only module is not an installable unit, and #547 decides at publication whether the transport contract
(which adds `mockwebserver3`) becomes a module of its own. NFR-8 amended (keep rules cover what reflection reaches:
`HttpClient`'s member names, SD-33); NFR-18/19/20 new.

### 6.16 `sdk-example` and `sdk-shrink-test`

SD-86, SD-87. `sdk-shrink-test` remains on toolchain 11, unpublished, ignored by the API check; its build script is
unchanged except for the rule files it extracts.

### 6.17 `sdk-benchmarks` and the allocation gate

SD-5–SD-9. Build script sketch, not run as written (a `verifyAllocations` task of this shape was run as a prototype,
§B.6):

```kotlin
plugins { kotlin("jvm"); alias(libs.plugins.jmh) }
dependencies { jmhImplementation(project(":sdk-core")); jmhRuntimeOnly(libs.slf4j.nop) }
jmh { jmhVersion.set("1.37"); failOnError.set(true); profilers.add("gc"); warmupIterations.set(3); iterations.set(3); fork.set(1) }
// one JMHTask per launcher (JDK 21, JDK 11), each writing its own results file; verifyAllocations reads both
tasks.named("check") { dependsOn(verifyAllocations) }
```

`import java.util.Properties` is required in the script (inside a build script `java.` resolves to the `java {}`
extension). The benchmark sources are linted by ktlint; detekt does not reach a JMH source set (it reports `NO-SOURCE`),
which the module's build script states.

---

## 7. Deletions

### 7.1 Deleted outright

| Where | What |
|---|---|
| `core/http/pipeline` | `Stage`, `StagedSteps` (+`InsertPosition`), `HttpStep`, `PipelineNext`, `PipelineCallState`, `AsyncHttpStep`, `AsyncPipelineNext`, `AsyncPipelineCallState`, `AsyncHttpPipeline`, `AsyncHttpPipelineBuilder`, `AsyncPipelineBridges` (`toAsync`, `toBlocking`), `AsyncResponseHandlers` (`handleWith`) |
| `core/http/pipeline/steps` | `AuthStep`, `RedirectStep`, `RetryStep`, `InstrumentationStep`, `AsyncAuthStep`, `AsyncRetryStep`, `AsyncBearerTokenAuthStep`, `AsyncThrowOnHttpErrorStep`, `DefaultAsyncInstrumentationStep`, `DefaultAsyncRetryStep`, `CrossOriginRedirectMarker` |
| `core/client` | `AsyncHttpClient.kt` (`AsyncHttpClient`, `AsyncHttpClients.asAsync`, `asBlocking`) |
| `core/http/context` | all five files (`CallContext`, `ContextStore`, `DispatchContext`, `RequestContext`, `ExchangeContext`) |
| `core/pipeline`, `pipeline/step`, `pipeline/step/retry` | all fifteen files; the backoff math moves into `RetryStage` and `RetryAfter` (moved once, SD-55) |
| `core/instrumentation/metrics` | `Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter` (SD-69, needs confirmation) |
| `core/instrumentation` | `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer`, `InstrumentationContext.httpTracerFactory` (SD-58, needs confirmation) |
| `core/auth` | the descriptor ladder's seven files (SD-60, needs confirmation); `KeyCredential`, `NamedKeyCredential`, `Credential`, `BearerTokenProvider` (SD-61) |
| `core/http/response` | `LoggableResponseBody` (SD-63) |
| `core/util/Futures.kt` | internal `interruptibleFuture` and its `InterruptibleFuture` (callers deleted; CFG-20 deleted) |
| `core/operation/OperationParams.kt` | `toRequestContext` and its KDoc references |
| `sdk-transport-okhttp` | the async path (SD-30), the builder's `followRedirects` |
| `sdk-transport-jdkhttp` | `internal/TransportFailures.kt` (moved to core), the options overloads, the builder's `followRedirects` |
| `sdk-async-coroutines` | `execute`, `send`, `completableFutureOf`, `asAsyncCoroutines`, the internal late-response handoff (replaced) |
| `sdk-async-reactor`, `sdk-async-netty` | `executeMono`, `sendMono(AsyncHttpPipeline, …)`, `readServerSentEventsAsFlux`; `executeNetty`, `sendNetty(AsyncHttpPipeline, …)` |
| `sdk-async-virtualthreads` | the whole module, its `api/` dump, its `include`, its Kover entry |
| Keep rules | `sdk-core.pro`'s `AsyncHttpClient` rule; "`AsyncHttpClient`" in the transports' `.pro` comments |
| Tests | the 22 files whose subject is deleted code (§2.3), the transports' async tests (19), `VirtualThreadsTest`; `StubAsyncHttpClient` |

### 7.2 Moved and renamed (successor in the plugins package)

| Old (`http.pipeline[.steps]`) | New |
|---|---|
| `HttpPipeline`, `HttpPipelineBuilder` | same names, new classes (§6.4) |
| `DefaultRedirectStep`, `HttpRedirectOptions`, `HttpRedirectPredicate`, `HttpRedirectCondition` | `Redirect`, `Redirect.Builder`, `RedirectPredicate`, `RedirectContext` |
| `DefaultRetryStep`, `HttpRetryOptions`, `HttpRetryConditionPredicate`, `HttpRetryDelayProvider`, `HttpRetryCondition`, `RetryPolicySupport`, `ServerOverrideRetryPredicate` | `Retry`, `Retry.Builder`, `RetryPredicate`, `RetryDelay`, `RetryContext`, internal `RetryStage`, `ServerOverrideRetryPredicate` |
| `BearerTokenAuthStep`, `KeyCredentialAuthStep` | `Auth` with `HttpBearerAuthenticator`, `ApiKeyAuthenticator` |
| `DefaultInstrumentationStep`, `InstrumentationEmitter`, `HttpInstrumentationOptions`, `HttpLogLevel`, `BodyPreview` | `Logging`, internal `LoggingStage`, `Logging.Builder`, `plugins.HttpLogLevel`, internal preview |
| `SetDateStep`, `ThrowOnHttpErrorStep` | `SetDate`, `ThrowOnHttpError` |
| `pipeline.step.IdempotencyKeyStep`, `pipeline.step.ClientIdentityStep` | `Idempotency`, `UserAgent` |
| `instrumentation.MdcSnapshot`, `http.request.LoggableRequestBody` | internal |

### 7.3 Dangling-reference sweep

Measured at `a204323`: 59 comment lines in 26 surviving source files name a deleted or ported type (`git grep -nwE
'<names>' -- 'sdk-*/src/main'`, comments only); docs and process files: `docs/openai-java-deep-dive.md` 473 mentions,
`docs/pipelines.md` 201, `docs/architecture.md` 85, `docs/http.md` 72, `docs/implementation-plan.md` 51, `README.md` 50,
`docs/refs-comparison.md` 42, `AUDIT.md` 25, `docs/product-spec.md` 22 (`ContextStore`), `CLAUDE.md` 20,
`docs/codegen/*` 36, `.claude/skills` 34 lines in 9 files (`git grep -cwE '<names>' -- <file>`).

The sweep is done when, at the head,

```bash
git grep -nwE 'AsyncHttpClient|AsyncHttpPipeline|PipelineNext|HttpStep|StagedSteps|CallContext|ContextStore|DispatchContext|RequestContext|ExchangeContext|RecoveryChain|ResponseOutcome|RetryRecovery|RetrySettings|BackoffCalculator|RetryAfterParser|CrossOriginRedirectMarker|DefaultRetryStep|DefaultRedirectStep|KeyCredentialAuthStep|BearerTokenAuthStep|DefaultInstrumentationStep|HttpInstrumentationOptions|IdempotencyKeyStep|ClientIdentityStep|asAsyncVirtualThreads|toRequestContext' \
  -- . ':!docs/superpowers' ':!docs/refs-comparison.md' ':!docs/openai-java-deep-dive.md' ':!docs/implementation-plan.md' ':!AUDIT.md'
git grep -n 'sdk-async-virtualthreads' -- . ':!docs/superpowers' ':!docs/refs-comparison.md' ':!docs/openai-java-deep-dive.md' ':!docs/implementation-plan.md' ':!AUDIT.md'
```

print nothing, and each excluded historical document carries its revision line (SD-90). The `CLAUDE.md` and
`.claude/skills` part of the sweep is blocked on SD-91's precondition. The skills lint holds backticked paths and ids to
the tree (`python3.14 .claude/skills/java-sdk-curating-skills/scripts/skills_lint.py`), and since `PIPE` continues
(SD-89) it reports the stale `PIPE-29` citations in `java-sdk-checking-style/references/departures.md` and
`java-sdk-designing-code/SKILL.md`; the unbackticked `PIPE-33`, `REDIR-11`, `PIPE-13` and `CTX-19` citations
(`design-rules.md`, `deciding-once.md`, `docs/codegen/*`, `docs/architecture.md`, `LeakDetector.kt`) are swept by hand.

---

## 8. Public API and binary compatibility

The Breaking section of the pull request is derived from the dump diff (SD-93); this section is its plan.

### 8.1 Per module

| Module | Dump change | Binary | Source |
|---|---|---|---|
| `sdk-core` | Packages `http.context`, `pipeline*`, `http.pipeline.steps`, `instrumentation.metrics` gone; `http.pipeline` replaced; `client` gains `Sender`, `Call`, `TimedWait`, `TransportFailures`, loses `AsyncHttpClient*`; `HttpClient` changes its abstract member; `RequestOptions` loses `tags`, gains fields; new `plugins`, `events` packages; 16 `$DefaultImpls` and 17 bridges gone; `MdcSnapshot`, `LoggableRequestBody` internal | breaking | breaking (every `HttpClient { request -> … }` literal: 162 sites at base) |
| `sdk-io-okio3` | `OkioIoProvider.getUnderlying()` bridge line | compatible (probed: a caller of the removed bridge resolves to the interface default) | none |
| `sdk-transport-okhttp`, `sdk-transport-jdkhttp` | no longer `AsyncHttpClient`; `execute(Request, RequestOptions)`, `executeAsync(Request[, RequestOptions])` gone; `execute(Request, Call)` (both), `executeAsync(Request, Call)` (JDK); builders lose `followRedirects` | breaking | breaking |
| `sdk-async-coroutines`, `-reactor`, `-netty` | every function replaced (§6.12) | breaking | breaking |
| `sdk-async-virtualthreads` | module removed | breaking | breaking |
| `sdk-serde-jackson` | none | — | — |

`@Throws` changes (source breaks for Java that the dump does not show): `HttpClient.execute(Request)` keeps
`@Throws(IOException)`; `HttpPipeline.send` keeps it; every new SPI method that may fail declares it.

### 8.2 Breaking, binary and source (each entry: what a caller writes instead)

| Removed or changed | Write instead |
|---|---|
| `HttpClient.execute(request)` as the abstract member | implement `execute(request, call)`; call `TransportFailures.checkBeforeSend(call)` first |
| `HttpClient.execute(request, options)` | `execute(request, call)`; options reach transports as `call.remaining()` |
| `AsyncHttpClient`, `asAsync`, `asBlocking`, `toAsync`, `toBlocking` | `Sender.sendAsync(request, options, executor)` |
| `AsyncHttpPipeline`, `AsyncHttpPipelineBuilder`, `handleWith` | `HttpPipeline.sendAsync`, `sendAsync(request, handler, …)` |
| `HttpPipeline.of`, `standard`, `httpClient`, `steps`, `execute`, `close` | `Sender.of`, `HttpPipeline.builder(t).build()`, `describe()`, `send`; nothing to close |
| `HttpPipelineBuilder.append/prepend/insertAfter/insertBefore/replace/remove<T>`, `throwOnHttpError()`, `appendStandardResilience()` | `install(plugin)`, `remove(id)`, hooks with `Order`; `install(ThrowOnHttpError.create())` |
| `HttpStep`, `Stage`, `PipelineNext` | `RequestHook`/`ResponseHook`/`FailureHook`/`Interceptor` at a `Position` |
| The recovery layer, `ResponseOutcome`, `RetryRecovery`, `RetrySettings`, `BackoffCalculator`, `RetryAfterParser` | `Retry` options; `onFailure` hooks; `RetryContext.retryAfter` |
| `http.context` types, `OperationParams.toRequestContext` | `Call`; `RequestOptions.operationName` |
| Each `Default*Step`, `*Options`, `*Condition`, `*Predicate` of §7.2 | its successor in §7.2 |
| `RequestOptions.tags`, `Builder.tag(…)` | `attribute(AttributeKey, value)` |
| `KeyCredential`, `NamedKeyCredential`, `Credential`, `BearerTokenProvider` | `ApiKeyAuthenticator`, `TokenCredential` |
| Descriptor ladder (if SD-60 is confirmed) | `SecurityRequirement` |
| `Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`, `HttpInstrumentationOptions.meter` (if SD-69 is confirmed) | a `Monitor` subscriber |
| `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer` (if SD-58 is confirmed) | `CoreEvents` through `Monitor` |
| `MdcSnapshot`, `LoggableRequestBody`, `LoggableResponseBody` | propagators and `Logging` (no public replacement needed) |
| `X$DefaultImpls` classes (16) | call the interface method; Java never needed the shim |
| Adapter functions | `sendAwait`, `events`, `sendMono`, `sendNetty` |
| `asAsyncVirtualThreads`, `VirtualThreadAsyncHttpClient` | `builder.executor(Executors.newVirtualThreadPerTaskExecutor())` |
| Transport builders' `followRedirects` | none (the `Redirect` plugin owns redirects) |
| `HttpExceptionFactory.isErrorStatus(code)` | `status.isError` |
| `Tracer.startSpan(tracer, name)` (companion helper) | `tracer.startSpan(name)` |

### 8.3 Behaviour breaks (no signature shows them)

| Behaviour | Before | After |
|---|---|---|
| `RequestOptions.timeout` | per attempt; OkHttp applied it to the whole exchange including the body, JDK to headers | whole call until the final response's headers; `attemptTimeout` per attempt until headers |
| Default plugins | `HttpPipelineBuilder` started empty | `HttpPipeline.builder(t)` installs Redirect and Retry |
| Async redirects | the async pipeline followed none (REDIR-25) | every caller follows redirects |
| `cancel(false)` | did not interrupt | aborts the call, interrupting blocking code |
| `sendAsync` without an executor | — | throws `IllegalStateException` |
| Secrets on untrusted origins | only `Authorization`, `Cookie`, `Proxy-Authorization` stripped cross-origin | every registered secret header and query parameter stripped |
| `trustOrigin` hosts on redirect | cookies stripped cross-origin | kept |
| Body-less POST with `Idempotency-Key` | not retried | retried |
| `Retry-After` beyond `maxWait` (60 s) or the deadline | waited (unbounded on the stage stack) | the response is returned at once |
| Deadline reached | surfaced as a retryable timeout | `DeadlineExceededException`, never retried |
| Response-body logging | drained up to 8 KiB before returning (stalled SSE) | recorded as the caller reads |
| OkHttp async per-host limit (5) | applied | gone (OkHttp is called with `execute`) |
| Metrics | emitted by the instrumentation step | need a `Monitor` subscriber |
| JDK BYO client following redirects | used verbatim | rejected at `create()` |
| OkHttp BYO client | used verbatim | derived with redirects and connection retries off |
| Async auth challenge replay | replayed a one-shot body (#220) | declined; 401 returned |

---

## 9. Spec and docs impact

### 9.1 `docs/product-spec.md`

At `a204323` the index holds 664 rows (`grep -cE '^\| [A-Z]+-[0-9]+ \|' docs/product-spec.md`) across 19 prefixes; the
prefixes `PLUG`, `CALL`, `TRUST` and `EVT` are free (`grep -cE "\b$p-[0-9]+\b"` → 0 each). The drafting mapping read
every row of SEAM, CTX, PIPE, RECOV, RETRY, REDIR, AUTH, TRANSPORT, ASYNC and XCUT and every other row naming a
redesigned concept: 399 rows, of which, after resolving the 17 contradictions as §4 decides, 168 are kept, 145 amended
and 86 deleted. The spec ledger is the source of these counts and states the command that derives them from it.

| New ids | Section |
|---|---|
| PIPE-41…61 | §8.1 pipeline runtime, front doors, fast paths, ownership (PIPE-51…54), dispatch (PIPE-58), misuse (PIPE-60, 61) |
| PLUG-1…17 | §8.2 plugins and ordering |
| CALL-1…18 | §7 "The call" (replaces the execution context model) |
| TRUST-1…10 | §10.2 "Trusted origins and the secret check" |
| AUTH-39…45, RETRY-46…50, REDIR-29…31 | §11, §9, §10 |
| OBS-44…46, BODY-38…41, SSE-42, PAGE-37 | §15, §6.5–6.6, §13, §12 |
| TRANSPORT-31…36, ASYNC-23…26 | §17, §18 |
| EVT-1…14 | new §15.11 "Events and Monitor" |
| NFR-18…20 | §20 |

Sections rewritten: front matter (prefix legend, scope line), §1–§2 prose, §3.2–§3.3 and §3.5–§3.7, §4.5, §6.2 and
§6.5–§6.6, §7 (whole), §8 (whole; §8.2–§8.3 deleted), §9.1–§9.5, §10.2–§10.4, §11.1 and §11.4, §12.9, §13.3 and §13.7,
§15.4–§15.10 and new §15.11, §16.4, §17, §18, §19.1–§19.4 and §19.7, §20.1–§20.4, Appendices A, B (new checklists for
PLUG, CALL, TRUST, EVT), C (rows, and the derived count), and a new "Retired requirements" appendix. #338's rows in
these sections are decided as SD-89 says; its other rows stay open.

### 9.2 Other documents

| Document | Change |
|---|---|
| `docs/pipelines.md` | rewritten whole |
| `docs/architecture.md` | Module Structure, Context System, Pipeline Architecture, Client Interface, Pagination, Instrumentation, Data Flow, Zero Dependencies wording, Toolchain module list, Cancellation, Lifecycle, Leak Detection, File Inventory |
| `docs/http.md` | Context System deleted; `HttpClient` interface section; `HttpExceptionFactory` wiring; Operation Input Projection |
| `docs/http-body-logging-and-concurrency.md` | response logging (record as read), request logging (unwrapped replayable bodies), per-concurrency-model guidance, virtual-threads mention |
| `README.md` | quick start, modules, transports, sync and async pipelines, adapters, virtual threads, body logging, auth, errors, timeout override, pagination, leak caveat, package map |
| `docs/codegen/*` | services hold a `Sender`; `operationName` into `RequestOptions` |
| `CLAUDE.md`, `.claude/skills/*` | SD-91 |
| Historical documents | one revision line each (SD-90) |

### 9.3 Verdicts in `docs/` this design overturns

| Document and place | Verdict at base | Now |
|---|---|---|
| `docs/pipelines.md` "Async Dispatch" | `cancel(false)` does not interrupt the worker | every completion of the future aborts the call (SD-27) |
| `docs/pipelines.md` "Step Ordering and Dependencies" | no automatic dependency resolution or topological sorting | `requires` and Kahn ordering in `build()` (SD-35, SD-38) |
| `docs/pipelines.md` "Why ordered stages, not nested decorators" | stages over nesting; the cost is the `next.copy()` re-drive contract | interceptors nest and `proceed` is re-callable; "exactly one" survives as runtime-owned slots; inspection moves to `describe()` |
| `docs/pipelines.md` "Retry" eligibility | a body-less POST is never re-sent | re-sent when it carries the idempotency header (SD-55) |
| `docs/refs-comparison.md` "Pipeline / Middleware" | "No `chain.proceed(...)` looping" | re-callable `Chain.proceed` (#443) |
| `docs/refs-comparison.md` "Where We Already Lead" #6 | eager-buffer-then-peek response logging | record as read (#448) |
| `docs/openai-java-deep-dive.md` executive summary #5, appendix §3 | per-call options "never on the transport SPI"; keep single-method transports | the transport takes `Call` and reads `remaining()` |
| `docs/openai-java-deep-dive.md` §5 | a process-wide daemon retry scheduler "validates our design" | no default scheduler; waits block without one (SD-21) |
| `docs/http-body-logging-and-concurrency.md` "Why bound the capture rather than always drain?" | drain a bounded prefix eagerly | observe reads; read-ahead only opt-in (SD-63) |
| `docs/architecture.md` "Cancellation" | coroutine callers get cancellation "for free" through interrupts | cancellation reaches the call through the future (SD-27, SD-80); the claim is removed |
| Styleguide kotlin-jvm 1.10 | `all-compatibility` for published libraries | `-jvm-default=no-compatibility` (SD-74), argued in the PR body |

---

## 10. Test strategy

### 10.1 Deleted, ported, replaced

| Tests at base | Fate |
|---|---|
| 22 files whose subject is deleted (6,995 lines) | deleted in S9 |
| `RetryStepTest`, `DefaultAsyncRetryStepTest`, `RetryRecoveryTest` and the retry-math tests | replaced by table-driven `RetryTest` and `RetryAfterTest` run against the one engine on sync and async drivers |
| `RedirectStepTest`, `AuthStepTest`, `BearerTokenAuthStepTest`, `InstrumentationStepTest`, `HttpPipelineTest`, `StandardResilienceTest` | replaced by `RedirectTest`, `AuthTest`, `LoggingTest`, `EngineTest` (table-driven); each scenario of the old file is a row or is named as dropped with its reason in the replacing file's header |
| `SetDateStepTest`, `ThrowOnHttpErrorStepTest`, `IdempotencyKeyStepTest`, `ClientIdentityStepTest`, options builder tests | ported |
| `AsyncPaginatorTest`, `LeakDetectionEndToEndTest`, `OperationParamsTest`, `HttpClientCloseTest`, `PaginatorOptionsTest` | rewritten onto `Sender` and SPI v2 |
| `FakeHttpClient` (test fixture) | rewritten for SPI v2; `ManualScheduler` and `FixedClock` kept (engine and Retry tests use them) |
| Transport suites | native tests kept; async tests replaced by `HttpClientContract` |
| Adapter suites | rewritten; each runs the plugin contract on its route |

No ported test carries a code-prefixed marker (#479's rule for new tests).

### 10.2 Plugin contract (`HttpPluginContract`)

A JUnit 5 abstract class a plugin's test suite subclasses, providing the plugin and a scripted scenario; every case runs
on each path the subclass enables: blocking, executor, virtual thread (`testOnJdk21`), and in the adapter modules
coroutine, Reactor and Netty. Cases: installs and builds alone and with every built-in; replacing by id keeps position;
derived pipeline shares state and re-runs `install()`; concurrent calls (64 threads) leave no cross-call state;
cancellation mid-hook, mid-interceptor, mid-wait; re-send through `proceed` twice; context visible in every handler on
an executor thread; no thread created by the plugin (thread count before and after); every response closed (tracking
bodies and `LeakDetector`); no secret reaches an untrusted origin (the plugin's own secrets registered); no
`synchronized` pinning on a virtual thread (`-Djdk.tracePinnedThreads=full` output empty); events raised only behind
`isObserved`.

### 10.3 Transport conformance (`HttpClientContract`, `mockwebserver3`)

Each case runs on both transports' managed builders and, where it applies, a BYO client:

| Case | Assertion |
|---|---|
| Headers delayed 2 s, call timeout 500 ms | `DeadlineExceededException` within 500 ms + 250 ms |
| Body trickled over 3 s after prompt headers, timeout 1 s | the body reads fully (time to headers only) |
| Attempt timeout with call time left | retryable `NetworkException` |
| `remaining() ≤ 0` before send | `DeadlineExceededException`, server `requestCount == 0` |
| Cancel while awaiting headers | `InterruptedIOException`, never `NetworkException`; server sees the connection closed (OkHttp; JDK on 21); on JDK 11 the late response is closed on arrival (connection released) |
| 302 from the server | returned as is, `requestCount == 1` (managed and BYO) |
| Connection reset | one attempt (no native retry) |
| JDK BYO client with redirects | `create()` throws `IllegalArgumentException` |
| `executeAsync` | non-null only on the JDK transport; completes on a JDK thread, never on the caller's |
| Classification table of SD-29 | each input maps to its output |

### 10.4 No thread held (NFR-19)

`sendAsync` through `JdkHttpTransport` with one `onRequest` and one `onResponse` hook, a `ScheduledThreadPoolExecutor`
scheduler, and the engine executor wrapped to count running tasks; the server answers 503 with `Retry-After: 1`, then
delays headers 1 s, then 200. Sampling every 10 ms while the future is pending, the running-task count is 0 in every
sample taken during the backoff and the header wait (only the short segments between them run tasks); the test fails on
the plant "await the stage with `join()` on the engine thread".

### 10.5 Security and folded-issue tests

| Gap | Test (both `send` and `sendAsync`, `mockwebserver3` A and B) |
|---|---|
| #228 custom-header key on redirect | A answers 301/302/303/307/308 to B; Auth with `ApiKeyAuthenticator.header("k", X-Api-Key, …)`: B sees no `X-Api-Key`; same with an ATTEMPT hook adding `X-Api-Key` and `secretHeader(X-Api-Key)`; `trustOrigin(B)` keeps it |
| Query-placed key | `ApiKeyAuthenticator.query`: B's request URL has no key; a hook adding a `secretQueryParameter` to every attempt: stripped for B |
| Hop built from `response.request` | a planted hop builder fails the two rows above |
| Paginator next page (#268) | page 1 on A links `rel="next"` to B: B gets no `Authorization`, the walk continues; a `file:` link ends the stream |
| Nested `asTransport()` | outer Redirect follows A → B; the inner pipeline's Auth does not stamp B |
| Side pipeline | a token request redirected cross-origin loses its `Authorization` |
| Native redirect bypass | an OkHttp BYO client built with defaults: a 302 is returned to the SDK, not followed |
| Plaintext (closed #9, AUTH-28) | `https://a` → `http://b` hop forwarded credential-free; a call to `http://a` with Auth throws before any send |
| Challenge replay to another origin (#244) | `onChallenge` returning a request to B is not replayed |
| Plugin widening trust | a plugin calling `trustOrigin` in `install()` fails `build()` |

The constraint issues of §1.3 each have a named test in the issue ledger; the costliest: #236 (503 `Retry-After: 3600`,
`maxWait` 10 s → returned at once, `requestCount == 1`), #247 (cancel during backoff → the scheduler queue is empty),
#235 (cancel with ThrowOnHttpError, Auth and Logging installed → transport aborted, late response closed, span ended),
#222 (the same `IOException` instance every attempt → surfaced, no self-suppression), #237, #239, #243, #245, #258,
#266, #314, #324.

### 10.6 Mutations each critical test must catch

Each plant is made in a throwaway worktree, one per verdict, read in the failing test's output
(`.claude/skills/java-sdk-verifying-changes/references/mutation.md`); scheduled detectors run ≥ 10 times.

| Rule | Plant | Test that must fail |
|---|---|---|
| Secret check strips untrusted | invert the trusted test | §10.5 #228 rows |
| Redirect hop from its own input | build the hop from `response.request` | §10.5 query and ATTEMPT-hook rows |
| Paginator anchor | anchor = each page's own origin | §10.5 #268 row |
| Nested trust | inner trusts the received request | §10.5 nested row |
| Trust before HTTPS | swap the two checks | closed #9 row |
| Retry-safety, method arm / replayable arm / header arm | drop each arm in turn | `RetryTest` deciding inputs of SD-55 |
| Flags before classification | classify by type only | contract "cancel while awaiting headers" on OkHttp (M4 shape) |
| Leaf resumes once | remove the CAS | completion vs cancel race test (kill rate over 20 runs) |
| Dispatch rule | resume inline on the completing thread | dispatch thread-name test |
| Close before backoff | close after the wait | test counting the connection held during the wait |
| Re-proceed closes previous | skip the close | `ChainTest` leak count |
| Abnormal exit closes | skip the `finally` close | slot exit tests |
| Fast path 1 | always allocate a `Call` | gate `empty` |
| Unobserved event | build the payload before `isObserved` | `EventsTest` payload-factory count; gate `monitorIdle` |
| Context save and restore | clear instead of restore | `PropagationTest` |
| Interrupt handshake | never clear the delivered interrupt | pooled-thread poisoning test |
| Deadline before send | skip `checkBeforeSend` | contract `requestCount == 0` |
| OkHttp watchdog exits at headers | exit after the body | contract body-trickle case |
| JDK < 16 no native cancel | always cancel | contract JDK 11 late-response case |
| Kahn with the smallest key | depth-first order | `OrderResolverTest` deciding inputs |
| `install()` scope | remove the guard | §10.5 plugin-widening row |
| `maxWait` gives up | clamp and wait | #236 test |
| `Retry-After` single exit clamp | move the clamp before the jitter | `RetryAfterTest` `X-RateLimit-Reset` row |
| `Monitor` re-entrancy | drop the flag | `MonitorTest` re-entrancy |
| External completion aborts | abort only on `cancel(true)` | `cancel(false)` and `orTimeout` rows |
| The gate | baseline value lowered below the measurement | `verifyAllocations` fails (S1) |
| `apiCheck` reaches | change one public signature without `apiDump` | `apiCheck` fails before trusting the final dump |
| A plugin-SPI keep rule | delete it | `r8Run` fails, else the rule is not added (#505) |

### 10.7 Gates and the final build

`./gradlew build` at the head runs every module's tests, ktlint, detekt (where it reaches), `apiCheck`, the root
`:koverVerify` (≥ 80 % aggregate line coverage; 94.96 % at base), `:sdk-benchmarks:verifyAllocations`, `testOnJdk21` and
`:sdk-shrink-test:r8Run` (JDK 11 and Google's Maven repository). The test plan of the pull request names any step that
could not run where it was built.

---

## 11. Risks

| Risk | Mitigation | Measurable trigger and fallback |
|---|---|---|
| Engine allocations exceed the margin on JDK 11 (frames survive there, M8) | stages only for configured slots; fast paths 1 and 2 | `verifyAllocations` fails a synchronous scenario after S4, S6 or S9 → SD-9's state machine |
| Gate disagrees between local JDKs and CI's | baselines per JDK major, recorded from CI if they differ | a CI measurement differs from the committed baseline by > 1 B on unmodified code → re-record from CI's printed values in S1 |
| CI time grows past the step's 10-minute limit | 3 × 1 s iterations; allocations are deterministic | the `build` step exceeds 8 min on two consecutive runs → 2 × 1 s iterations |
| Interrupt delivered to a pooled thread after the call (ASYNC-4) | the handshake of SD-27 | the poisoning test fails in any of 20 runs |
| Kover aggregate falls under 80 % | new code is tested by its own suites | `:koverVerify` fails → tests for the classes `koverHtmlReport` ranks lowest |
| JDK 11 cannot abort an exchange | documented; late response closed | the contract's JDK 11 case fails (connection not released) |
| R8 strips something the plugin SPI needs | the shrink test exercises a third-party plugin | `r8Run` fails in CI |
| MDC propagator loads SLF4J where it is absent | class probe | the no-SLF4J test task fails |
| Virtual-thread pinning in plugin or engine code | no monitors; `ReentrantLock`, `LockSupport` | `-Djdk.tracePinnedThreads=full` prints a stack in `testOnJdk21` |
| Hooks adoption: most third-party plugins need interceptors (approved design §15) | `describe()` names thread-holding interceptors | none in this PR; recorded for #547's publication |
| Review scale (whole-diff readers) | ten slices reviewed as built; the foundation before others | a slice review round finds an `issue:` in an earlier slice's mechanism → that slice is re-reviewed |
| A decision marked "needs maintainer confirmation" is refused | each names its alternative | the part it governs is rebuilt from the alternative before S9 |

---

## 12. Tracker re-search before the build

Run on 2026-12-16 at `a204323`; re-run right before S1 with `created:>=2026-12-16` added, every new result joining this
design or named outside it with a reason (SD-94).

```bash
for t in pipeline plugin HttpPipeline AsyncHttpClient RetryRecovery ContextStore Stage interceptor redirect retry \
         auth Authenticator MDC Monitor event metrics paginator SSE virtual adapter transport RequestOptions \
         timeout deadline secret followRedirects BYO; do
  gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "$t created:>=2026-12-16"
done
```

Where `gh issue list` is unavailable (the GraphQL endpoint refused), the REST form gives the same set: `gh api -X GET
search/issues -f q='repo:dexpace/java-sdk is:issue <term> created:>=2026-12-16' --paginate --jq '.items[] |
"\(.number)\t\(.state)\t\(.title)"'`. The 2026-12-16 run's union: 356 issues (263 open, 93 closed), of which 184 open
issues are mentioned neither by #524, #552 nor the approved design (§1.3).

A run of the REST form with `created:>=2026-12-16` on 2026-12-16 returned no issue.

Open pull requests at base: none (`gh api 'repos/dexpace/java-sdk/pulls?state=open&per_page=100'` → `[]`).

---

## Appendix A — Where each open point is settled

Every open decision, conflict and spec contradiction found while preparing this design, described by its subject, with
the decision that settles it. "Overrules" marks the places where this design departs from the recommendation it was
offered, with the reason.

### A.1 Open decisions

| # | Subject | Settled by | Note |
|---|---|---|---|
| 1 | Where today's allocation baseline comes from | SD-5 | |
| 2 | Scenario map between today's pipeline and the new one | SD-5 | adds `standard`, `oneHook`, `timeout`, `monitorIdle` |
| 3 | CI wiring of the gate | SD-7 | overrules "a step kept out of `check`": a gate local builds do not reach is a check that does not reach |
| 4 | JVM the gate measures on | SD-8 | overrules "CI's JDK only": JDK 21 hides the engine's frames (M8) |
| 5 | Margin | SD-6 | |
| 6 | Placement of the engine spike | SD-3 | overrules "throwaway branch first" (needs maintainer confirmation) |
| 7 | Final package of the runtime | SD-10 | |
| 8 | Name collisions while old and new coexist | SD-11 | |
| 9 | Rule for intermediate states | SD-2 | overrules "one `apiDump` at the end": commits must build |
| 10 | Retry math copied or moved | SD-55 | moved once |
| 11 | Which `HttpClient` member is abstract | SD-29, SD-11 | |
| 12 | `sendAsync` signatures | SD-14 | |
| 13 | How adapters find the pipeline's executor | SD-14, SD-79 | |
| 14 | Name of the coroutine send function | SD-80 | |
| 15 | An `Order` API that compiles | SD-37 | |
| 16 | Hook interface names | SD-12 | |
| 17 | Fate of `HttpPipeline.of` and `standard` | SD-13 | |
| 18 | Scope of `Call.NONE` | SD-18, SD-19 | adds the second fast path |
| 19 | `attempt`, `hop`, retry budget | SD-20 | |
| 20 | Retry-safety with the idempotency header | SD-55 | |
| 21 | Where Retry learns the idempotency header | SD-54 | |
| 22 | Redirect's own stripping vs the secret check | SD-46 | |
| 23 | Trust for nested and paginated sends | SD-44, SD-45 | overrules "file the paginator case separately": the PR creates the hole by moving paginators to `Sender` |
| 24 | Builder methods a plugin's `install()` may call | SD-35 | `propagate` and `eventSink` allowed |
| 25 | Event sink shape | SD-70 | sinks are asked per emission (subscriptions change at run time) |
| 26 | Side pipeline contents | SD-52 | |
| 27 | Where the tracer is configured | SD-62 | |
| 28 | Deadline and cancellation exception types | SD-22 | |
| 29 | Owner of `Response.buffered/peek` | SD-28, SD-4 | `buffered` fails past its cap instead of truncating |
| 30 | Propagators and `MdcSnapshot` | SD-48, SD-49 | MDC propagator only when SLF4J loads |
| 31 | Event-loop executor rejection | SD-53 | |
| 32 | How `describe()` knows the transport is non-blocking | SD-33 | |
| 33 | Auth families the approved delete list omits | SD-60, SD-61, §1.4 | overrules "decide `BearerTokenProvider` later": its consumers are all deleted |
| 34 | API-key placement | SD-41, SD-57 | overrules "header and cookie only": the registry gains query parameters |
| 35 | `requiresSdk` comparison | SD-39 | adds the `unknown`-version rule |
| 36 | `Monitor` async delivery | SD-72 | |
| 37 | Metrics SPI in core | SD-69 | needs maintainer confirmation |
| 38 | `HttpTracer` and `HttpTracerFactory` | SD-58 | needs maintainer confirmation |
| 39 | Publishing the kit before the support matrix | SD-77 | |
| 40 | Kit runtime coverage | SD-78 | |
| 41 | `-jvm-default` scope and timing | SD-74 | |
| 42 | Spec rewrite scope | SD-89 | `PIPE` continues so the skills lint keeps reaching stale citations |
| 43 | Other files (`CLAUDE.md`, README, docs, skills) | SD-90, SD-91 | overrules "leave historical docs untouched": each gets a revision line |
| 44 | SSE parser visibility | SD-83 | overrules "public parser": no production caller outside `sdk-core` |
| 45 | Closing set | SD-92 | |
| 46 | Pull request title | SD-93 | |
| 47 | Event API before the built-ins | SD-1 | |
| 48 | Netty adapter shape | SD-81 | |
| 49 | Defaults (`maxWait`, hop limit, preview size, refresh-ahead) | SD-54, SD-59, SD-62, SD-57 | `maxWait` 60 s, not the 8 s backoff cap |
| 50 | Unchecked exceptions from user code | SD-23 | |
| 51 | `HttpPipeline`'s public surface | SD-13 | |
| 52 | When `install()` runs | SD-35 | |
| 53 | OkHttp time-to-headers bound | SD-30 | overrules "an SDK timer thread": Okio's `AsyncTimeout` already provides the watchdog |

### A.2 Conflicts between issues, the approved design and the repository's rules

| # | Subject | Settled by |
|---|---|---|
| 1 | Context capture specified by both #528 and #533 | SD-4 |
| 2 | Response helpers assumed to exist | SD-28, §3 row 4 |
| 3 | #453's file fast path mapped to #531 instead of logging | SD-63 |
| 4 | Metric removal with three owners and a leftover SPI | SD-69 |
| 5 | SEAM-18's paraphrase vs the adapters' default pools | SD-79, §3 row 12 |
| 6 | "No per-thread call state" vs `Monitor`'s drop flag | SD-71, §3 row 22 |
| 7 | Retry-safety worded three ways | SD-55 |
| 8 | Blocked-by cycles (#527↔#536, #532↔#534, #533↔#535, #528's test needing #529 and #535) | SD-1, SD-4 |
| 9 | Events ordered after the built-ins that raise them | SD-1 |
| 10 | Benchmark scenario labels vs today's code | SD-5 |
| 11 | A separate CI job vs one `build` job | SD-7, §3 row 17 |
| 12 | Query and cookie API keys vs a header-only registry | SD-41, SD-57 |
| 13 | Coroutine extension shadowed by the member | SD-80, §3 row 3 |
| 14 | `sendAsync` signatures that do not compile | SD-14, §3 row 1 |
| 15 | `Order` API that does not compile | SD-37, §3 row 2 |
| 16 | Adapter default executor vs a `Sender` with no executor accessor | SD-14, SD-79 |
| 17 | How many MDC copies the propagator replaces | SD-48 |
| 18 | Support matrix (#457) owned by no issue | SD-77 |
| 19 | `-jvm-default` applied after the shrink test and the kit | SD-74, SD-87 |
| 20 | Spec sections changed but not listed | SD-89, §9.1 |
| 21 | Closing sets that differ between #542, the design and #552 | SD-92, §1.2 |
| 22 | Cross-origin `Cookie`/`Proxy-Authorization`: Redirect or the secret check | SD-46 |
| 23 | ThrowOnHttpError's runtime exception vs `FailureHook`'s `IOException` | SD-23 |
| 24 | Tracer location | SD-62 |
| 25 | A "companion spec" that does not exist | SD-95 |
| 26 | Spec ids that must move (OBS-31, SEAM-2) | SD-89, SD-69 |
| 27 | "One field check" claimed to be verified by an allocation gate | SD-73 |

### A.3 Contradictions between the approved design and `docs/product-spec.md`

| Requirement | Subject | Settled by |
|---|---|---|
| BODY-5 | body-less re-send only for idempotent methods | SD-55 |
| RETRY-5 | re-sendable iff (no body ∧ idempotent) ∨ (body ∧ replayable) | SD-55 |
| RETRY-7 | a bare POST gets exactly one attempt | SD-55 |
| XCUT-10 | retry-safety; bare POST never retried | SD-55 |
| RETRY-4 | no-response failures, read timeouts included, always retryable | SD-22 |
| RETRY-24 | read-timeout subtype of interrupted I/O stays retryable | SD-22 |
| TRANSPORT-4 | read/response timeout → retryable `NetworkException` | SD-22 |
| TRANSPORT-20 | every no-response failure, timeouts included, → retryable type | SD-22 |
| XCUT-2 | every timeout (a deadline elapsing) retryable | SD-22 |
| XCUT-4 | exactly two error branches | SD-22 |
| RETRY-20 | a hint beyond the deadline is clamped and waited | SD-55 |
| ASYNC-3 | cancel without interrupt does not interrupt | SD-27 |
| BODY-22 | response logging drains once, eagerly, to a cap | SD-63 |
| BODY-23 | fits-cap: every read a fresh repeatable view | SD-63 |
| BODY-24 | over-cap: prefix replay then live tail, second read fails | SD-63 (kept inside opt-in read-ahead) |
| XCUT-17 | redirect hygiene judged against the seed origin | SD-40, SD-46 |
| NFR-2 | an optional unit depends on core plus at most one library | SD-78 |

### A.4 Other gaps found while preparing this design

| Subject | Settled by |
|---|---|
| `Configuration`-sourced default timeouts (#467's comment, closed #150) | SD-98 |
| Query-placed secrets not stripped by a header-only check | SD-41 |
| Transport-native redirects bypassing the Redirect slot and the secret check | SD-31 |
| Types the approved delete list omits (auth ladder, `KeyCredential`, `BearerTokenProvider`) | SD-60, SD-61 |
| Paginator next pages becoming trusted (#268) | SD-44 |
| MDC propagator where SLF4J is absent (#473, #232) | SD-48 |
| `Response.buffered/peek` described as existing | SD-28 |
| Closed #44's per-attempt header and closed #42's server override | SD-54 |
| Closed #9 (downgrade hop forwarded credential-free) | SD-43 |
| Closed #17 (body-less POST not retried) | SD-55 |
| Closed #63 (descriptor ladder) | SD-60 |
| #463's token credential holding a sender | SD-57 |
| #406's `null` executor meaning "inline" | SD-84 |
| #401's bridge classifying without the call | SD-32 |
| #346's `bufferErrorBody` cap vs `buffered(maxBytes)` | SD-28 (#346 stays open) |
| #405's two default header lists | SD-55 |
| #374 and #396 vs an internal API tier (#469) | SD-49 (#396 stays open) |
| Plugin access to trace identity (CTX-14) | SD-48 (the call span is current on every engine segment) |
| `requiresSdk` with an unknown SDK version (PLUG-8) | SD-39 |
| Secret check on the side pipeline (CALL-13) | SD-52 |
| Pooled-thread poisoning by cancellation interrupts (ASYNC-4) | SD-27 |
| Interrupting a sync caller parked on a suspended engine | SD-26 |
| A throwing raw `EventSink` (OBS-20, XCUT-20) | SD-70 |
| Reject or clamp an invalid `maxRetries` (RECOV-34 vs RETRY-41) | SD-16 |
| One `Retry-After` header precedence (RETRY-21) | SD-55 |
| `sendAsync` without an executor: thrown or through the future (ASYNC-2) | SD-14 |
| §5.1's "or plaintext URLs" | §3 row 8 |

---

## Appendix B — Probes behind the measurements

Each probe ran at `a204323` on Ubuntu with OpenJDK 8u514, 11.0.33 and 21.0.13 installed, Gradle 9.5.0 (wrapper) and the
Gradle cache's Kotlin 2.4.0 compiler. Nothing in the repository was changed by them.

**B.1 API shapes compile and serve Java.** `org.jetbrains.kotlin.cli.jvm.K2JVMCompiler` from
`kotlin-compiler-embeddable-2.4.0.jar` (with `kotlin-stdlib`, `kotlin-reflect`, `kotlin-script-runtime`,
`kotlin-daemon-embeddable` 2.4.0, `trove4j` and `kotlinx-coroutines-core-jvm` 1.8.0 on the compiler's own classpath),
run as `-jvm-target 1.8 -jdk-home <JDK 8> -Xexplicit-api=strict -Werror -jvm-default=no-compatibility -no-stdlib -cp
kotlin-stdlib-2.4.0.jar:sdk-core-0.0.1-alpha.1.jar` (the jar built at `a204323`) over §6's declarations with each
package prefixed `probe.` and bodies stubbed. The adapters compiled additionally against kotlinx-coroutines-core-jvm
1.11.0, reactor-core 3.8.5 with reactive-streams 1.0.4, and netty-common 4.2.13.Final (the catalog's versions). Then a
Java class compiled with JDK 8 `javac -Xlint:all` against the output: it implements `HttpPlugin` and `Authenticator`
overriding only their abstract members; passes lambdas for `HttpClient`, `Sender`, the hooks, `Interceptor`,
`RetryPredicate`, `RetryDelay`, `RedirectPredicate`, `IdempotencyKeyGenerator`, `TimedWait` and `EventHandler`; calls
`onRequest(Position, hook)` (the `@JvmOverloads` arity), `Order.before(…).andAfter(…)`,
`HttpPipeline.builder(…).install(…)…build()`, the inherited `sendAsync(request)`, `new AsyncPaginator<>(pipeline, …)`,
`ResponseExtensions.buffered`; and closes a `Subscription` in try-with-resources. Result: the compiler exits 0 with no
diagnostic; `javac` exits 0 with one lint warning (the unused resource variable). `javap` shows every default member as
a JVM `default` method and no `$DefaultImpls` class.

**B.2 Three approved shapes that do not compile.** Same compiler and flags on three minimal files: `HttpPipeline :
Sender` with `sendAsync(…, executor: Executor? = null)` → "accidental override: The following declarations have the same
JVM signature (sendAsync(…Executor;)…CompletableFuture;)"; `Order` with companion `@JvmStatic before(vararg)` and
instance `before(vararg)` → four "platform declaration clash" errors; `suspend fun Sender.send(request, options)` beside
the member → "this extension is shadowed by a member", failing under `-Werror`.

**B.3 Frames of a suspend chain that never suspends.** A Kotlin file with `runCall → redirectSlot → retrySlot →
loggingSlot → transportLeaf`, the leaf returning through `suspendCoroutineUninterceptedOrReturn` without suspending,
started with `startCoroutineUninterceptedOrReturn` on a 16-byte receiver; the same chain written as plain functions for
comparison. Allocation measured with `com.sun.management.ThreadMXBean.getThreadAllocatedBytes` over 2,000,000 calls
after 10,000,000 warm-up calls. Bytes per call (bare call / plain chain / suspend chain with a new completion / with a
shared completion): JDK 21.0.13: 16 / 16 / 16 / 16; JDK 11.0.33: 16 / 16 / 184 / 168; JDK 8u514: 16 / 16 / 224 / 232.

**B.4 `-jvm-default=no-compatibility`.** In a clone of `a204323`, `jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)` in
the root `KotlinCompile` block, `./gradlew apiDump`, `./gradlew build -x :sdk-shrink-test:r8Run`, `koverXmlReport`:
`sdk-core.api` −106 lines, `sdk-io-okio3.api` −1, 0 added; every test passes; line coverage 6,523/6,869 → 6,523/6,833.
Binary probe: consumers compiled against an `enable` build of a two-method interface run against a `no-compatibility`
build: a Java implementer not overriding the default, Kotlin implementers compiled with `disable` and with `enable`, and
a Java `invokevirtual` of a bridge the new build removed all run. Flag forms: `-Xjvm-default=all` is an error under
`-Werror` ("-Xjvm-default is deprecated"); `JvmDefaultMode` in `kotlin-gradle-plugin-api-2.4.0` has `DISABLE`, `ENABLE`,
`NO_COMPATIBILITY`.

**B.5 Timeouts and aborts.** Java programs against a local server that sends headers at once and then a 6-byte body one
byte every 600 ms, or that delays its headers: OkHttp 5.0.0 with `call.timeout(1 s)` → the body read fails at 1,002 ms
(`InterruptedIOException: timeout`); JDK `HttpRequest.timeout(1 s)` on 11.0.33 and 21.0.13 → the body reads fully in
about 3.6 s. JDK `sendAsync(…).cancel(true)` and an interrupt of a thread in `send`: on 11.0.33 the server wrote the
whole response; on 21.0.13 the server's write failed. OkHttp `call.cancel()` from another thread 300 ms into a blocked
`execute()` → `SocketException: Socket closed` at 301 ms, `isCanceled = true`, interrupt flag clear.

**B.6 JMH and the gate.** In a clone of `a204323`: `me.champeau.jmh` 0.7.4 (latest on the plugin portal), jmh-core 1.37
(also 1.36 for the JDK 8 row), benchmarks over a fake transport lambda returning a pre-built `Response`, 3 × 1 s
warm-up, 3 × 1 s measurement, one fork, `-prof gc`, the launcher set through the task's `javaLauncher`. Results: M7.
Without `slf4j-nop` at JMH run time every benchmark threw `NoClassDefFoundError: org/slf4j/LoggerFactory` and the build
passed (`failOnError` false by default). A `verifyAllocations` task parsing `build/results/jmh/results.json`, wired into
`check`: `./gradlew build --dry-run` schedules it; it passes at the measured baseline with 1 B tolerance and fails with
a planted baseline `standardPipeline=700` ("760.0009 B/op > 700.0 + 1.0"); with 0 B tolerance it failed on `264.00015 >
264.0`. `JMHTask` is `@DisableCachingByDefault`, so it runs on every CI build.

**B.7 Virtual-thread path from a Java 8 module.** A `testOnJdk21` `Test` task registered in `sdk-core` with the test
source set's classes and runtime classpath and a JDK 21 `javaLauncher`; a test reaching
`Executors.newVirtualThreadPerTaskExecutor` and `Thread.isVirtual` by reflection reported a virtual thread on 21.0.13.1
and was skipped by `assumeTrue` on the default JDK 8 task.
