# Pipeline plugins — system design for the single redesign pull request

**Date:** 2026-12-16 · **Checked against:** `a204323` (`origin/main`) · **Status:** draft for maintainer approval ·
**Tracking:** #552 (refactoring existing code) and #524 (pipeline plugins redesign) · **Refines:**
`docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md` (the *approved design*, approved 2026-12-14, written
against `941cb74`)

This document turns the approved design into something one pull request can be built from without further questions.
It cites the approved design by section (`approved design §7.4`) rather than copying it, and restates a section only
where this document changes it; every change is listed in §3 with its evidence. Two companion ledgers are written from
this document: `2026-12-16-pipeline-plugins-issue-ledger.md` (every issue's verdict) and
`2026-12-16-pipeline-plugins-spec-ledger.md` (every requirement's verdict and amended text). This document keeps only
the summaries and the decisions those ledgers derive from.

Decisions are numbered `SD-1` onward (§4). A decision marked **needs maintainer confirmation** is still made, with the
recommended answer; the build of the part it governs waits for the confirmation. A builder who finds a decision wrong
on real input stops that part and reports the input, the observed and the expected result and the options; the
decision is changed here before the part is built on
(`.claude/skills/java-sdk-planning-work/references/large-changes.md#decisions-made-before-the-build`).

Revision facts: `git log --oneline 941cb74..a204323 | wc -l` → 10 commits separate the approved design's base from
this one. Main code they changed and that this document re-checked: `InstrumentationEmitter.kt` (new, #144),
`LeakDetector.kt` (new, #151), the JDK transport's body publishers and failure mapping (#141), `DefaultRedirectStep.kt`,
`LoggableResponseBody.kt`, `ResponseBody.kt`, `SseStream.kt`, `Configuration.kt`
(`git diff --name-only 941cb74..a204323 -- 'sdk-*/src/main'`).

---

## 1. Scope

### 1.1 What the pull request delivers

One pull request that lands, at its final head:

1. The whole pipeline plugins redesign: #525 to #549 except #526's throwaway prototype (SD-3) — one plugin model, one
   `suspend` engine (stdlib intrinsics only) serving blocking, `CompletableFuture`, coroutine, Reactor and Netty
   callers, transport SPI v2 on both transports, runtime-owned slots, trusted origins and the secret check, the
   built-in plugins, events and `Monitor`, paginators on `Sender`, the push SSE parser, rewritten adapters, the
   allocation gate, the plugin and transport conformance kit, the SPI stabilisation flag, and the spec and docs rewrite.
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
| #552 §2 settled with a declined remainder | #459 (Netty deletion declined, approved design §10.1), #467 (Configuration-sourced defaults: not designed, SD-98) | Left open with the remainder stated; #459 closed after merge by comment recording the decline |
| #552 §2 partly adopted | #448, #453, #455, #458, #460, #463, #464, #468, #469, #470 | Referenced, never by closing keyword or sidebar link; remainder stated in each |
| #552 §3 trimmed | #339, #346, #347, #353, #361, #365, #366, #396, #420, #479 | #361 moot (provider deleted), #365 closed if SD-58 is confirmed, #420 partly (items 1–3 done or moot, item 4 open); the rest untouched and left open (their sites are not rewritten) |
| #552 §3 kept open | #374, #442 | Both closed: #374 by SD-49 (`MdcSnapshot` becomes internal with save-and-restore), #442 by SD-86 |
| #552 §4 folds | #341, #343, #379, #394, #401, #405, #406, #412, #414, #424 | Closed inside the code that rewrites them |
| Bugs the approved design resolves | #228 (critical), #324; moot #218, #220, #222, #223, #235, #247 | Closed, each with its proving test (§10.5); the six moot ones by keyword, since the diff deletes or replaces the defective code |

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

Test methods: `grep -cE '^\s*@(Test|ParameterizedTest)'` over each group's files. Aggregate line coverage at base:
94.96 % (`./gradlew koverXmlReport`, LINE counter of the root report).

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
