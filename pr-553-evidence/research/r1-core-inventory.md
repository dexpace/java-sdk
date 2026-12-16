# r1 — sdk-core inventory for the pipeline plugins redesign (#552 / #524)

**Revision:** `a204323` (= `origin/main`). Every number below was derived by a command at that revision; the
command is quoted or the helper script named. Design = `docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md`
(written against `941cb74`; 10 commits separate it from `a204323`: `git log --oneline 941cb74..a204323 | wc -l` → 10).

## 0. Method and definitions

Helper scripts (read-only over the repo) are in `/tmp/claude-0/s/270675820248/scratchpad/r1tools/`:

| Script | What it does |
|---|---|
| `decls.py` | Column-0 declarations (class/interface/object/fun/val, incl. extension funs) of every `sdk-core/src/main` file → `decls.tsv` (297 rows) |
| `apiparse.py` | Parses `sdk-core.api`: a "JVM class entry" is a column-0 `public`/`protected` line; a "member" is an indented `public`/`protected` line |
| `consumers.py` | Mechanism × consumer matrix (below). A file *uses* a mechanism when it imports one of its symbols, names its FQN in code, or (same package) names its simple name in code. Comments and string literals are stripped first. Lexical; no overload resolution |
| `deps.py` | Same rule, file → file, for every tracked `*.kt`/`*.java`/`*.kts` → `deps.tsv` (1,846 edges) |
| `classify.sh` | Labels every sdk-core main file **D** (deleted by design §12 / §14.4 / #542), **P** (ported to a plugin, file leaves `http.pipeline*`), **R** (rewritten in place), **S** (survives) |
| `dangling_lines.py`, `dangling.py` | Comment / docs mentions of D and P names in surviving files |
| `loc.py` | raw vs code lines (code = non-blank, not a comment line) |

No wildcard imports exist (`grep -rn "import org.dexpace.sdk.core.*\.\*$"` → none), so import-based detection is complete for
cross-package use.

**Size of sdk-core at `a204323`:** main 193 files / 25,402 lines (`find sdk-core/src/main -name '*.kt' | xargs wc -l`);
test + testFixtures 156 files / 41,112 lines (`find sdk-core/src/test sdk-core/src/testFixtures -name '*.kt' -o -name '*.java' | xargs wc -l`).

**Classification totals** (`bash classify.sh > classes.tsv`, then `wc -l` / `loc.py` per class):

| Class | Files | Raw lines | Code lines |
|---|---|---|---|
| D deleted | 44 | 5,611 | 2,183 |
| P ported to a plugin (file removed from `http.pipeline*`) | 19 | 3,145 | 1,396 |
| R rewritten in place | 9 | 1,467 | 545 |
| S survives (some touched, §2.3) | 121 | 15,179 | 6,298 |
| **Total** | **193** | **25,402** | 10,422 |

---

## 1. Deleted set (class D)

Columns: raw lines (`wc -l`), JVM class entries / member lines in `sdk-core/api/sdk-core.api` (`apiparse.py … classes`,
mapped to files through `decls.tsv`), the API classes, and the test files that exercise the file (lines). "—" = internal,
no API entry.

### 1.1 `http.pipeline` (sync + async runtime), 12 of 14 files

| File | Lines | API cls/mbr | API classes | Tests (lines) |
|---|---|---|---|---|
| `Stage.kt` | 60 | 1/21 | `Stage` (enum, 16 stages, `order`, `isPillar`) | `StagedStepsTest` 213 |
| `StagedSteps.kt` (+`InsertPosition`) | 240 | — | internal | `StagedStepsTest` (above) |
| `HttpStep.kt` | 45 | 1/2 | `HttpStep` | via `HttpPipelineTest` (P) |
| `PipelineNext.kt` | 65 | 1/4 | `PipelineNext` | via `HttpPipelineTest` |
| `PipelineCallState.kt` | 60 | — | internal | via `HttpPipelineTest` |
| `AsyncHttpStep.kt` | 52 | 1/2 | `AsyncHttpStep` | `AsyncHttpPipelineTest` 602 |
| `AsyncPipelineNext.kt` | 78 | 1/4 | `AsyncPipelineNext` | `AsyncHttpPipelineTest` |
| `AsyncPipelineCallState.kt` | 52 | — | internal | `AsyncHttpPipelineTest` |
| `AsyncHttpPipeline.kt` | 170 | 2/14 | `AsyncHttpPipeline`, `$Companion` | `AsyncHttpPipelineTest` |
| `AsyncHttpPipelineBuilder.kt` | 182 | 2/16 | `AsyncHttpPipelineBuilder`, `$Companion` | `AsyncHttpPipelineTest` |
| `AsyncPipelineBridges.kt` (`toAsync`, `toBlocking`) | 80 | 1/2 | `HttpPipelineBridges` (facade) | `AsyncHttpPipelineTest`, `AsyncHttpClientTest` |
| `AsyncResponseHandlers.kt` (`handleWith`) | 50 | 1/1 | `AsyncResponseHandlers` (facade) | `AsyncResponseHandlersTest` 134 |
| **Subtotal** | **1,134** | 11/66 | | |

`AsyncResponseHandlers.handleWith` is not named in §12 or #542; it is async-only and superseded by
`sendAsync(request, handler, …)` (§6.1). Listed as D because nothing outside the async stack uses it in main
(consumer: `sdk-serde-jackson` test KDoc only).

### 1.2 `http.pipeline.steps`, 11 of 28 files

| File | Lines | API cls/mbr | Role | Tests (lines) |
|---|---|---|---|---|
| `AuthStep.kt` | 155 | 1/5 | pillar base; **carries real logic**: HTTPS rule (AUTH-28), cross-origin marker strip, one challenge replay gated on body replayability | `AuthStepTest` 1035 (really tests `KeyCredentialAuthStep`/`BearerTokenAuthStep`) |
| `RedirectStep.kt` | 25 | 1/2 | pillar base (`final override val stage`) | `RedirectStepTest` 1346 (tests `DefaultRedirectStep`) |
| `RetryStep.kt` | 26 | 1/2 | pillar base | `RetryStepTest` 2232 (tests `DefaultRetryStep`) |
| `InstrumentationStep.kt` | 26 | 1/2 | pillar base | `InstrumentationStepTest` 1117 (tests `DefaultInstrumentationStep`) |
| `AsyncAuthStep.kt` | 144 | 1/5 | async pillar base; HTTPS rule + marker, **no replayability gate** (#220) | `AsyncBearerTokenAuthStepTest` 393 |
| `AsyncRetryStep.kt` | 26 | 1/2 | async pillar base | `DefaultAsyncRetryStepTest` 753 |
| `AsyncBearerTokenAuthStep.kt` | 281 | 1/8 | async bearer + own token cache | `AsyncBearerTokenAuthStepTest` |
| `AsyncThrowOnHttpErrorStep.kt` | 67 | 1/3 | async error mapping | `AsyncThrowOnHttpErrorStepTest` 97 |
| `DefaultAsyncInstrumentationStep.kt` | 187 | 1/7 | async logging/spans/metrics (uses `InstrumentationEmitter`, `MdcSnapshot`) | `AsyncInstrumentationStepTest` 771 |
| `DefaultAsyncRetryStep.kt` | 480 | 2/10 | async retry (`Futures.delay`, scheduler) | `DefaultAsyncRetryStepTest` 753 (+ fixture `ManualScheduler` 196) |
| `CrossOriginRedirectMarker.kt` | 68 | — | internal marker header `X-Dexpace-Internal-Cross-Origin-Redirect` | covered in `AuthStepTest`, `BearerTokenAuthStepTest` |
| **Subtotal** | **1,485** | 11/46 | | |

The "six abstract pillar bases" are exactly `AuthStep`, `RedirectStep`, `RetryStep`, `InstrumentationStep`,
`AsyncAuthStep`, `AsyncRetryStep` (`grep -rn "final override val stage" sdk-core/src/main` → 6 hits).

### 1.3 `client` — `AsyncHttpClient.kt` (SPI + `asAsync`/`asBlocking` bridges)

| File | Lines | API cls/mbr | API classes | Tests |
|---|---|---|---|---|
| `client/AsyncHttpClient.kt` | 188 | 3/7 | `AsyncHttpClient`, `$DefaultImpls`, `AsyncHttpClients` (facade) | `AsyncHttpClientTest` 256; `HttpClientCloseTest` 179 (partly) |

### 1.4 `http.context` (all 5 files)

| File | Lines | API cls/mbr | Tests |
|---|---|---|---|
| `CallContext.kt` | 66 | 2/4 (`CallContext`, `$DefaultImpls`) | — (via the others) |
| `ContextStore.kt` | 149 | 1/6 | `ContextStoreTest` 280 |
| `DispatchContext.kt` | 87 | 2/17 | `DispatchContextTest` 169 |
| `ExchangeContext.kt` | 40 | 1/18 | `ExchangeContextTest` 106 |
| `RequestContext.kt` | 54 | 1/17 | `RequestContextTest` 116 |
| **Subtotal** | **396** | 7/62 | 671 |

### 1.5 `org.dexpace.sdk.core.pipeline` recovery layer (all 15 files)

| File | Lines | API cls/mbr | Tests (lines) |
|---|---|---|---|
| `pipeline/RecoveryChain.kt` | 112 | 1/8 | `ResponseRecoveryChainTest` 434 |
| `pipeline/RequestRecoveryChain.kt` | 49 | 1/5 | `ResponseRecoveryChainTest` |
| `pipeline/ResponseOutcome.kt` (+internal `failureOf`) | 102 | 3/21 | `ResponseRecoveryChainTest` |
| `pipeline/ResponseRecoveryChain.kt` | 157 | 1/7 | `ResponseRecoveryChainTest` |
| `pipeline/step/PipelineStep.kt` | 43 | 1/1 | — |
| `pipeline/step/RequestPipelineStep.kt` | 27 | 1/0 | — |
| `pipeline/step/ResponsePipelineStep.kt` | 31 | 1/0 | — |
| `pipeline/step/ResponseRecoveryStep.kt` | 61 | 1/1 | — |
| `pipeline/step/ThrowOnHttpErrorRecovery.kt` | 89 | 1/3 | `ThrowOnHttpErrorRecoveryTest` 207 |
| `pipeline/step/ClientIdentityStep.kt` → ported to `UserAgent` (#538) | 255 | 4/26 | `ClientIdentityStepTest` 287 |
| `pipeline/step/IdempotencyKeyStep.kt` → ported to `Idempotency` (#538) | 209 | 3/26 | `IdempotencyKeyStepTest` 237 |
| `pipeline/step/retry/BackoffCalculator.kt` (+internal `toNanosSaturating`) → math moves under Retry (#535) | 179 | 1/5 | `BackoffCalculatorTest` 231 |
| `pipeline/step/retry/RetryAfterParser.kt` → math moves under Retry | 339 | 1/3 | `RetryAfterParserTest` 460 |
| `pipeline/step/retry/RetrySettings.kt` → defaults move under Retry | 326 | 3/39 | `RetrySettingsTest` 90 |
| `pipeline/step/retry/RetryRecovery.kt` | 429 | 2/9 | `RetryRecoveryTest` 827 |
| (cross-stack) | — | — | `RetryDefaultsReconciliationTest` 261 |
| **Subtotal** | **2,408** | 25/154 | 3,034 |

### 1.6 Partial deletions inside surviving files

| Site | Lines | API | Notes |
|---|---|---|---|
| `operation/OperationParams.kt:93-101` `toRequestContext(baseUrl, dispatch)` + imports L12-13 + KDoc refs L23, L59-60 | 9 (fun + KDoc) | `OperationParams.toRequestContext`, `OperationParams$DefaultImpls.toRequestContext` (`grep -n toRequestContext sdk-core/api/sdk-core.api` → lines 2425, 2435; lines 683-685 are `DispatchContext.toRequestContext`, deleted with §1.4) | After removal **`OperationParams.operationName` has no consumer** in core: its only reader is `toRequestContext` |
| Metric code (design §9, #545): `InstrumentationEmitter.kt:46-65` (lazy counter + histogram), `:247-267` (`recordMetrics`); `DefaultInstrumentationStep.kt:95, 101-106`; `DefaultAsyncInstrumentationStep.kt:100-105, 156-161, 181`; `HttpInstrumentationOptions.kt:14-15, 71, 85, 99, 118-119, 131` (`meter`) | 69 (sum of the ranges, each `sed -n <range> <file> \| wc -l`) | `HttpInstrumentationOptions.meter`, builder `meter(...)` | Since `941cb74` the metric code moved out of the two steps into the new internal `InstrumentationEmitter` (295 lines, extracted in the 10 intervening commits: `git diff --stat 941cb74 a204323 -- sdk-core/src/main`) |

### 1.7 Totals

| Set | Files | Raw | Code | Command |
|---|---|---|---|---|
| D (§1.1–1.5) | 44 | **5,611** | 2,183 | `grep -P "^D\t" classes.tsv \| cut -f2 \| xargs cat \| wc -l`; `… \| python3 loc.py .` |
| D at `941cb74` (same file list) | 44 | 5,868 | — | `git show 941cb74:<f> \| wc -l` summed |
| D minus code whose logic is ported (retry math 844 + Idempotency/ClientIdentity 464) | 39 | 4,303 (4,560 at `941cb74`) | 1,648 | same, `grep -v` those five files |
| async-only subset (`http/pipeline/Async*`, `steps/Async*`, `steps/DefaultAsync*`, `client/AsyncHttpClient.kt`) | 14 | 2,037 (2,294 at `941cb74`) | — | `cat … \| wc -l` |
| `sdk-async-virtualthreads` main (outside sdk-core, also deleted) | 2 | 208 | 92 | `git ls-files 'sdk-async-virtualthreads/src/main/*.kt' \| python3 loc.py .` |

**Design check:** §12 says "roughly 4,400 raw lines of main code". The literal §12 list in sdk-core is **5,611** raw lines
at `a204323` (5,868 at `941cb74`); 4,400 matches only if the retry math and the Idempotency/ClientIdentity steps (ported,
not dropped) are excluded (4,303 / 4,560). Plus 208 lines of `sdk-async-virtualthreads` and the transports' async paths
(not measured here). Tests deleted with D: §7.

---

## 2. Replaced set

### 2.1 Class P — ported to a plugin, file leaves `http.pipeline*` at P4

| Path (`sdk-core/src/main/kotlin/org/dexpace/sdk/core/…`) | Lines | API cls/mbr | Role today | Rewritten by | Tests (lines) |
|---|---|---|---|---|---|
| `http/pipeline/HttpPipeline.kt` | 122 | 2/12 | stage pipeline; **implements `HttpClient`** (`execute`, no-op `close`) | §6.1, #527 (`Sender`, #447) | `HttpPipelineTest` 872, `StandardResilienceTest` 185 |
| `http/pipeline/HttpPipelineBuilder.kt` | 189 | 2/16 | `append/prepend/insertAfter/…<reified T>`, `throwOnHttpError()`, `appendStandardResilience()` | §6.1, §7.1, #530/#531 | `JavaCallsHttpPipelineBuilderFrom.java` 23 |
| `http/pipeline/steps/DefaultRedirectStep.kt` | 443 | 1/5 | redirect loop; sets cross-origin marker | §8, #534 | `RedirectStepTest` 1346 |
| `http/pipeline/steps/HttpRedirectOptions.kt` (+`HttpRedirectPredicate`) | 134 | 4/28 | options (7 ctors + Builder, #469) | #534 | `HttpRedirectOptionsBuilderTest` 47 |
| `http/pipeline/steps/HttpRedirectCondition.kt` | 28 | 1/12 | data class input to predicate | #534 | — |
| `http/pipeline/steps/DefaultRetryStep.kt` | 464 | 2/11 | sync retry; `protected open` hooks `computeResponseDelay` L361, `computeExceptionDelay` L371, `retryAfterFromHeaders` L390; `DEFAULT_MAX_RETRIES = 2` L458 | §8, #535 | `RetryStepTest` 2232 |
| `http/pipeline/steps/HttpRetryOptions.kt` (+`HttpRetryConditionPredicate`, `HttpRetryDelayProvider`, internal `defaultShouldRetry*`) | 246 | 5/40 | options (9 ctors + Builder) | #535 | `HttpRetryOptionsBuilderTest` 60 |
| `http/pipeline/steps/HttpRetryCondition.kt` | 29 | 1/14 | data class input to predicate | #535 | — |
| `http/pipeline/steps/ServerOverrideRetryPredicate.kt` | 108 | 2/9 | `X-Should-Retry` predicate | #535 | in `RetryStepTest` |
| `http/pipeline/steps/RetryPolicySupport.kt` | 139 | — | internal, shared by sync and async retry steps | #535 | `RetryPolicySupportTest` 63 |
| `http/pipeline/steps/BearerTokenAuthStep.kt` (+internal `offersBearerChallenge`, `BEARER_SCHEME`) | 228 | 1/7 | bearer + per-step token cache | §8 Auth, #536, #463 | `BearerTokenAuthStepTest` 400 |
| `http/pipeline/steps/KeyCredentialAuthStep.kt` | 31 | 1/2 | header API key | #536 | in `AuthStepTest` 1035 (+`NullReturningBearerTokenProvider.java` 33) |
| `http/pipeline/steps/DefaultInstrumentationStep.kt` | 113 | 1/6 | logs, span, metrics | §8 Logging, #537, #545 | `InstrumentationStepTest` 1117 |
| `http/pipeline/steps/InstrumentationEmitter.kt` | 295 | — | internal, shared sync/async emitter (new since `941cb74`) | #537 | via `InstrumentationStepTest`, `AsyncInstrumentationStepTest` |
| `http/pipeline/steps/HttpInstrumentationOptions.kt` | 172 | 3/32 | options incl. `tracer`, `meter`, allow-lists (8 ctors + Builder) | #537, #545 | `HttpInstrumentationOptionsBuilderTest` 41 |
| `http/pipeline/steps/HttpLogLevel.kt` | 75 | 2/12 | enum | #537 | `HttpLogLevelTest` 141 |
| `http/pipeline/steps/BodyPreview.kt` | 185 | — | internal preview renderer | #537 | `BodyPreviewTest` 101 |
| `http/pipeline/steps/SetDateStep.kt` | 77 | 1/5 | `Date` header, stage `POST_RETRY` | #538 | `SetDateStepTest` 258 |
| `http/pipeline/steps/ThrowOnHttpErrorStep.kt` | 67 | 1/3 | stage `PRE_REDIRECT`, calls `Response.throwOnError()` | #538 | `ThrowOnHttpErrorStepTest` 198 |
| **Total P** | **3,145** | 30 cls / 214 mbr | | | 8,152 (§7) |

### 2.2 Class R — rewritten in place (file survives, shape changes)

| Path | Lines | API cls/mbr | Role today | Rewritten by |
|---|---|---|---|---|
| `client/HttpClient.kt` | 83 | 2/5 (`HttpClient`, `$DefaultImpls`) | sync SPI: `execute(request)`, default `execute(request, RequestOptions)`, no-op `close` | §6.2 `execute(request, call)` + optional `executeAsync`; #529 |
| `http/request/RequestOptions.kt` | 163 | 3/19 | `timeout` (per attempt, read only by the two transports), `tags` (**no reader in main**: `git grep -nE "\.tags\b" -- 'sdk-*/src/main/*.kt'` → only `RequestOptions.kt` itself), `maxRetries` (read by `RetryPolicySupport`) | §6.1, #527 (timeout changes meaning; attributes replace tags) |
| `operation/OperationParams.kt` | 102 | 2/16 (`OperationParams`, `$DefaultImpls`) | operation → `Request`; `toRequestContext` | §12; `operationName` → `RequestOptions.operationName` |
| `pagination/Paginator.kt` | 130 | 1/7 | takes `HttpClient` + `RequestOptions` | §6.1, #539 |
| `pagination/AsyncPaginator.kt` | 502 | 1/10 | takes `AsyncHttpClient`; uses `Futures` | #539, #406, #414 |
| `pagination/PageWalker.kt` | 68 | — | internal lazy driver for `Paginator`/`PagedIterable` | #414 (folded into #539) |
| `http/sse/ServerSentEventReader.kt` | 264 | 1/2 | pull parser over `BufferedSource` | §12 hedge, #549 (push `feed(chunk)`), #424 |
| `instrumentation/MdcSnapshot.kt` | 65 | 2/7 | MDC capture/restore; used by 3 adapters + `DefaultAsyncInstrumentationStep` | #533 (`ContextPropagator`), #374 (stays per #552) |
| `auth/BearerTokenProvider.kt` | 90 | 2/7 (`$DefaultImpls`) | bare token fetch; consumers are only the two bearer steps | #536 token credential; #463 proposes deletion (not in §12) |
| **Total R** | **1,467** | 14/73 | | |

### 2.3 Survivors the redesign touches (class S)

| Path | Lines | API cls/mbr | Role / main consumers at `a204323` | Fate per design / issues |
|---|---|---|---|---|
| `util/RetryUtils.kt` | 70 | 1/3 | `isRetryable(status)` / `isRetryable(Throwable)`; used by `HttpRetryOptions` (L235, L245) and **`HttpException.isRetryable` (L91)** | stays (exception model uses it); Retry plugin default predicate |
| `util/Futures.kt` | 198 | 1/4 | `failed`, `unwrap`, `delay`, internal `interruptibleFuture`; 11 main users, 8 of them deleted (the rest: `AsyncPaginator`, `Netty.kt`, jdkhttp `TransportFailures.kt`) | `interruptibleFuture` used **only** by `asAsync` and `toAsync` (deleted); `Futures.delay` used **only** by `DefaultAsyncRetryStep` |
| `util/Closeables.kt` | 25 | — | internal `closeQuietly(AutoCloseable?)`; sole user `Futures.kt:177` | private copies exist in `DefaultRetryStep:342`, `DefaultAsyncRetryStep:459`, `ResponseRecoveryChain:147`, `Coroutines.kt:166`, `OkHttpTransport.kt:294` |
| `util/Clock.kt` | 84 | 2/5 | `now`, `monotonic`, `sleep`; 8 main users, **all** in `http.pipeline.steps` (`RetryRecovery` uses `java.time.Clock`) | `builder.clock(clock)` (§6.1) |
| `util/SdkInfo.kt` | 74 | — | sole main user `ClientIdentityStep` | `UserAgent` plugin (#538) |
| `instrumentation/UrlRedactor.kt` | 215 | 1/8 | used by `DefaultRedirectStep`, both instrumentation steps, `HttpInstrumentationOptions`, `HeaderValueRedactor` | event payload redaction (§9) |
| `instrumentation/Tracer.kt`, `Span.kt`, `HttpTracer.kt`, `HttpTracerFactory.kt`, + 8 more (tracing cluster) | 758 (12 files) | — | outside `instrumentation`, used only by `http.context` (4 files) and the instrumentation steps | Logging plugin + runtime call span (#537, #468); `HttpTracer`/`HttpTracerFactory`/`NoopHttpTracer` (223 lines) are never emitted (#468) |
| `instrumentation/metrics/*` (`Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`) | 271 (4 files) | 8/17 | main users only `HttpInstrumentationOptions`, `InstrumentationEmitter` | #545: metrics leave core → the package has **no internal user**; keep/delete undecided (#366) |
| `http/request/LoggableRequestBody.kt` | 145 | 1/10 | users only the instrumentation steps/emitter | body observers (§7.3), #537, #341 |
| `http/response/LoggableResponseBody.kt` | 379 | 1/10 | same | #537, #341, #343 |
| `http/response/exception/HttpExceptionFactory.kt` | 126 | 1/4 | direct users `ResponseExtensions.throwOnError` (used by both ThrowOnHttpError steps), `ThrowOnHttpErrorRecovery`, `RetryRecovery` | `ThrowOnHttpError` plugin (#538) |
| `pagination/PagedIterable.kt`, `CloseablePages.kt`, `RequestRebuilder.kt` | 87, 178, 163 | 3/11, 1/3, — | no transport/options dependency (`deps.tsv`) | unchanged unless #539 changes signatures |
| `http/sse/SseStream.kt`, `ServerSentEventExtensions.kt`, `TypedSseStream.kt` | 222, 89, 113 | 2/8, —, 1/3 | built on `ServerSentEventReader` | rebuilt on the push parser (#549) |
| `auth/KeyCredential.kt`, `NamedKeyCredential.kt`, `Credential.kt` | 45, 35, 25 | — | `KeyCredential` users: `KeyCredentialAuthStep`, `ExampleApp`; `NamedKeyCredential` none | API-key `Authenticator` (#536) |
| `auth/AuthChallengeParser.kt` | 310 | 1/2 | sole main user `BearerTokenAuthStep` | kept by #464 |
| auth descriptor ladder: `AuthDescriptor`, `AuthDescriptorResolver`, `AuthDescriptorTier`, `AuthRequirement`, `AuthResolution`, `AuthResolutionException`, `AuthScheme` | 475 (7 files) | — | **no main caller outside the ladder** | #460 replaces with `SecurityRequirement`; **not in §12's delete list** |
| ChallengeHandler family: `ChallengeHandler` (+`AuthorizationHeader`), `BasicChallengeHandler`, `CompositeChallengeHandler`, `DigestChallengeHandler`, `DigestAlgorithm` | 638 (5 files), tests 1,338 | — | used only by `ProxyOptions` (ignored by both transports) | #464: "deleting Digest is undecided" (#552) |

### 2.4 Retry math — every copy

| Site | Lines | What | Callers |
|---|---|---|---|
| `pipeline/step/retry/BackoffCalculator.kt` | 179 | `computeDelay` L64 (exp + jitter), `clampHint` L90 (`MAX_HINT` 365 d, L41), `clampToDeadline` L156, internal `toNanosSaturating` L174 | `RetryPolicySupport.backoffOrFixed` L115 (sync + async stage steps), `RetryRecovery` L217 |
| `pipeline/step/retry/RetryAfterParser.kt` | 339 | `parse(headers, now)` L146, `parseHeaderValue(name, raw, now)` L187; its own `MAX_DELAY` 365 d L109 (duplicate of `MAX_HINT`, #412); private header strings duplicating `HttpHeaderName.RETRY_AFTER*` (#405) | `parse`: `RetryRecovery` L260; `parseHeaderValue`: `DefaultRetryStep` L394, `DefaultAsyncRetryStep` L454 |
| `pipeline/step/retry/RetrySettings.kt` | 326 | defaults (`DEFAULT_MAX_ATTEMPTS = 3` L264, `DEFAULT_MAX_DELAY` L276, `DEFAULT_RETRYABLE_METHODS = IDEMPOTENT_METHODS` L308, multiplier, jitter, initial delay) + builder | `HttpRetryOptions` L73-74, L122-123; `RetryPolicySupport.backoffSettings` L44-49; `RetryRecovery` |
| `util/RetryUtils.kt` | 70 | status / throwable retryability | `HttpRetryOptions` L235, L245; `HttpException` L91 |
| `DefaultRetryStep.retryAfterFromHeaders` L390-397 / `DefaultAsyncRetryStep.retryAfterFromHeaders` L450-457 | ~8 each | identical "first configured header that parses" loop | (#405) |
| `DefaultRetryStep.DEFAULT_MAX_RETRIES = 2` L458 | — | sync/async default, mirrored by `RetrySettings.DEFAULT_MAX_ATTEMPTS = 3` | `HttpRetryOptions` L121, L177, L207; `RetryPolicySupport` L122, L124; asserted by `RetryDefaultsReconciliationTest` 261 |
| `RetryPolicySupport.isRetrySafe` L67-68 | — | idempotent method or replayable body | sync + async steps |
| `http/request/Method.kt:57` internal `IDEMPOTENT_METHODS` | — | method set | `RetrySettings`, `RetryPolicySupport` |
| `HttpRetryOptions.DEFAULT_RETRY_AFTER_HEADERS` L184-188 | — | `Retry-After`, `retry-after-ms`, `x-ms-retry-after-ms` | stage steps |

One implementation of backoff and of `Retry-After` parsing; two entry points into the parser (`parse` for the
recovery layer, `parseHeaderValue` for the stage steps); duplicated header loop and constants (#405, #412, both
"before #535" in #552). No retry math outside sdk-core (`grep -rln "RetryUtils\|RetryAfterParser\|BackoffCalculator\|RetrySettings\b\|RetryRecovery"`
→ only a KDoc in `sdk-transport-jdkhttp/.../BodyPublishers.kt:116` outside sdk-core).

---

## 3. Consumer map

Command: `python3 -I consumers.py . decls.tsv matrix` (definition in §0). A cell is the number of consuming files; a
mechanism's own defining files are excluded. Mechanism → defining files: `stage-pipeline-sync` = `Stage`,
`StagedSteps`, `HttpStep`, `PipelineNext`, `PipelineCallState`, `HttpPipeline`, `HttpPipelineBuilder`; `async-pipeline` =
the 7 `http/pipeline/Async*` + bridges/handlers files; `async-steps` = the 6 `Async*`/`DefaultAsync*` steps;
`recovery-layer` = `pipeline/*`, `pipeline/step/*`, `RetryRecovery`; `retry-math` = `BackoffCalculator`,
`RetryAfterParser`, `RetrySettings`, `RetryUtils`; `*(sync)` rows = the sync step files of that concern.

**3a. Consumers inside sdk-core main (columns = consuming package)**

| mechanism | client | http.context | http.pipeline | http.pipeline.steps | http.response | http.response.exception | instrumentation | operation | pagination | pipeline | pipeline.step | pipeline.step.retry | util | total |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stage-pipeline-sync | · | · | 3 | 13 | · | · | · | · | · | · | · | · | · | 16 |
| async-pipeline | · | · | · | 5 | · | · | · | · | · | · | · | · | · | 5 |
| async-steps | · | · | 1 | · | · | · | · | · | · | · | · | · | · | 1 |
| recovery-layer | · | · | · | · | · | · | · | · | · | · | · | · | · | **0** |
| context-chain | · | · | · | · | · | · | · | 1 | · | 3 | 4 | · | · | 8 |
| transport-spi-sync (`HttpClient`) | 1 | · | 3 | · | · | · | · | · | 1 | 1 | · | 1 | · | 7 |
| transport-spi-async+bridges | · | · | 3 | · | · | · | · | · | 1 | · | · | · | · | 4 |
| retry-math | · | · | · | 4 | · | 1 | · | · | · | · | · | 1 | · | 6 |
| retry-steps(sync) | · | · | 1 | 1 | · | · | · | · | · | · | · | · | · | 2 |
| redirect | · | · | 1 | 2 | · | · | · | · | · | · | · | · | · | 3 |
| auth-steps(sync) | · | · | · | 1 | · | · | · | · | · | · | · | · | · | 1 |
| auth-package | · | · | · | 3 | · | · | · | · | · | · | · | · | 1 | 4 |
| instrumentation-steps(sync) | · | · | 1 | 1 | · | · | · | · | · | · | · | · | · | 2 |
| metrics | · | · | · | 2 | · | · | · | · | · | · | · | · | · | 2 |
| tracing (Tracer, Span, HttpTracer*) | · | 4 | · | 3 | · | · | · | · | · | · | · | · | · | 7 |
| date/throw steps(sync) | · | · | 1 | · | · | · | · | · | · | · | · | · | · | 1 |
| pagination | · | · | · | · | · | · | · | · | · | · | · | · | · | 0 |
| sse | · | · | · | · | · | · | · | · | · | · | · | · | · | 0 |
| MDC (`MdcSnapshot`) | · | · | · | 1 | · | · | · | · | · | · | · | · | · | 1 |
| RequestOptions | 2 | · | 7 | 1 | · | · | · | · | 2 | · | · | · | · | 12 |
| OperationParams | · | · | · | · | · | · | · | 1 | · | · | · | · | · | 1 |
| Futures/interruptibleFuture | 1 | · | 4 | 3 | · | · | · | · | 1 | · | · | · | · | 9 |
| Clock | · | · | · | 8 | · | · | · | · | · | · | · | · | · | 8 |
| Closeables | · | · | · | · | · | · | · | · | · | · | · | · | 1 | 1 |
| UrlRedactor | · | · | · | 4 | · | · | 1 | · | · | · | · | · | · | 5 |
| Loggable*Body | · | · | · | 3 | · | · | · | · | · | · | · | · | · | 3 |
| HttpExceptionFactory | · | · | · | · | 1 | · | · | · | · | · | 1 | 1 | · | 3 |

**3b. Consumers in tests and other modules (columns = module:source set; `a-` = `sdk-async-`, `t-` = `sdk-transport-`)**

| mechanism | core-test | core-testFixtures | a-coroutines:main | a-coroutines:test | a-netty:main | a-netty:test | a-reactor:main | a-reactor:test | a-virtualthreads:main | a-virtualthreads:test | example:main | io-okio3:test | shrink-test:main | t-jdkhttp:main | t-jdkhttp:test | t-okhttp:main | t-okhttp:test | total |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stage-pipeline-sync | 17 | · | · | · | · | · | · | · | · | · | 2 | · | · | · | · | · | · | 19 |
| async-pipeline | 7 | · | 1 | 1 | 1 | 1 | 1 | 1 | · | · | · | · | · | · | · | · | · | 13 |
| async-steps | 5 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 5 |
| recovery-layer | 6 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 6 |
| context-chain | 9 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 9 |
| transport-spi-sync | 13 | 1 | 1 | 1 | · | · | · | · | 1 | 1 | 1 | · | 1 | 1 | · | 1 | · | 22 |
| transport-spi-async+bridges | 12 | · | 1 | 1 | 1 | 1 | 1 | 1 | 1 | 1 | · | · | · | 1 | · | 1 | · | 22 |
| retry-math | 7 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 7 |
| retry-steps(sync) | 8 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | · | 9 |
| redirect | 6 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | · | 7 |
| auth-steps(sync) | 2 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | · | 3 |
| auth-package | 21 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | 1 | · | 1 | 24 |
| instrumentation-steps(sync) | 7 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | · | 8 |
| metrics | 6 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 6 |
| tracing | 13 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 13 |
| date/throw steps(sync) | 2 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 2 |
| pagination | 16 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 16 |
| sse | 6 | · | · | · | · | · | 1 | 1 | · | · | · | · | · | · | · | · | · | 8 |
| MDC | 1 | · | · | · | 1 | · | 1 | · | 1 | · | · | · | · | · | · | · | · | 4 |
| RequestOptions | 8 | · | 1 | 1 | 1 | · | 1 | · | 1 | 1 | · | · | · | 1 | 1 | 1 | 1 | 18 |
| OperationParams | 1 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 1 |
| Futures | 6 | · | · | · | 1 | · | · | · | · | · | · | · | · | 1 | · | · | · | 8 |
| Clock | 5 | 1 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 6 |
| Closeables | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 0 |
| UrlRedactor | 2 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 2 |
| Loggable*Body | 5 | · | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | 6 |
| HttpExceptionFactory | 2 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 2 |

Not visible in 3b because they go through the concrete class, not an import: the transport test suites drive the async
path via `transport.executeAsync(...)` (`grep -c 'executeAsync\|sendAsync\|AsyncHttpPipeline\|asAsync'`:
`JdkHttpTransportTest` 2,862 lines / 25 hits, `OkHttpTransportTest` 1,230 / 14, `AsyncResponseBridgeTest` 156 / 1,
`ResponseAdapterLeakTest` 306 / 1). `sdk-serde-jackson` and `sdk-io-okio3` main use none of these mechanisms.

Spot probes (independent greps agreeing with the matrix): async SPI names in core tests → 12 files
(`git grep -lwE 'AsyncHttpClient|asAsync|asBlocking|AsyncHttpClients' -- sdk-core/src/test`); `import …http.context`
outside `http/context/` → 13 files (8 main + 5 test); `import org.dexpace.sdk.core.pipeline` outside `pipeline/` → 4 files,
all retry (`DefaultRetryStep`, `DefaultAsyncRetryStep`, `HttpRetryOptions`, `RetryPolicySupport`).

Per-module dependency list (`deps.tsv`, D/P/R targets only):

| Consumer | Depends on (class:file) |
|---|---|
| `sdk-async-coroutines` main `Coroutines.kt` | D `AsyncHttpClient`, D `AsyncHttpPipeline`, R `HttpClient`, R `RequestOptions` |
| `sdk-async-netty` main `Netty.kt` | D `AsyncHttpClient`, D `AsyncHttpPipeline`, R `RequestOptions`, R `MdcSnapshot`, S `Futures` |
| `sdk-async-reactor` main `Reactor.kt` | D `AsyncHttpClient`, D `AsyncHttpPipeline`, R `RequestOptions`, R `ServerSentEventReader`, R `MdcSnapshot` |
| `sdk-async-virtualthreads` main (2 files) | D `AsyncHttpClient`, R `HttpClient`, R `RequestOptions`, R `MdcSnapshot` |
| `sdk-transport-okhttp` main `OkHttpTransport.kt` | D `AsyncHttpClient`, R `HttpClient`, R `RequestOptions` |
| `sdk-transport-jdkhttp` main `JdkHttpTransport.kt`, `TransportFailures.kt` | D `AsyncHttpClient`, R `HttpClient`, R `RequestOptions`; S `Futures` |
| `sdk-example` main `ExampleApp.kt`, `SimpleGetApp.kt` | P `HttpPipeline`, `HttpPipelineBuilder`, `DefaultInstrumentationStep`, `DefaultRedirectStep`, `DefaultRetryStep`, `HttpInstrumentationOptions`, `HttpLogLevel`, `KeyCredentialAuthStep`; R `HttpClient`; S `KeyCredential` |
| `sdk-shrink-test` main | R `HttpClient` only |
| transports' tests | R `RequestOptions`; S `ChallengeHandler`/`AuthenticateChallenge` (jdk), `BasicChallengeHandler` (okhttp) |

---

## 4. Cross-dependencies that force ordering

From `deps.tsv`, filtered by class (script inline in this session; edges listed are "from → to via symbol").

**Design's claims**

| Claim (§14) | Verdict | Evidence |
|---|---|---|
| `DefaultRetryStep` and `HttpRetryOptions` import `pipeline.step.retry` | **Confirmed, and wider** | `DefaultRetryStep.kt:15-17` (`BackoffCalculator`, `RetryAfterParser`, `RetrySettings`); `HttpRetryOptions.kt:12` (`RetrySettings`); also `RetryPolicySupport.kt:14-15` and `DefaultAsyncRetryStep.kt:15-17`. These 4 are the only imports of `org.dexpace.sdk.core.pipeline.*` from outside that package |
| The whole async stack uses `Stage` | **Confirmed** | `AsyncHttpStep.stage: Stage`; `AsyncHttpPipelineBuilder` orders via `StagedSteps`; `AsyncAuthStep`, `AsyncRetryStep`, `AsyncThrowOnHttpErrorStep`, `DefaultAsyncInstrumentationStep` reference `Stage` in code (`grep -l "\bStage\b"`) |

**Other edges that constrain order or force co-deletion**

| # | Edge | Consequence |
|---|---|---|
| 1 | survivor R `pagination/AsyncPaginator.kt` → D `AsyncHttpClient` | #539 must precede deleting `AsyncHttpClient` |
| 2 | survivor R `operation/OperationParams.kt` → D `DispatchContext`, `RequestContext` | `toRequestContext` must go in the same change as `http.context` |
| 3 | P `HttpPipeline` **implements** R `HttpClient`; D `AsyncHttpPipeline` implements D `AsyncHttpClient` | changing the transport SPI (#529) changes `HttpPipeline`'s overrides; tests pass pipelines where `HttpClient` is expected |
| 4 | D `PipelineCallState` → P `HttpPipeline` (field `pipeline: HttpPipeline`), P `HttpPipeline` → D `HttpStep`/`PipelineNext`/`PipelineCallState`, P `HttpPipelineBuilder` → D `StagedSteps`/`HttpStep` | the old `HttpPipeline` cannot outlive the stage runtime; the new class takes the name only after deletion |
| 5 | D `AsyncPipelineBridges` → P `HttpPipeline` and D `asBlocking` | bridges couple sync and async; delete together |
| 6 | P `BearerTokenAuthStep`, P `KeyCredentialAuthStep` extend D `AuthStep` | auth logic (HTTPS rule, challenge replay, marker) lives in the base being deleted |
| 7 | P `DefaultRedirectStep` → D `CrossOriginRedirectMarker` ← D `AuthStep`, D `AsyncAuthStep` | redirect↔auth coupling through a request header; replaced by trusted origins + secret check (#532) |
| 8 | D `AsyncBearerTokenAuthStep` → P `BearerTokenAuthStep` (`offersBearerChallenge`, `BEARER_SCHEME`) → S `AuthChallengeParser` | async auth depends on the sync step's internals |
| 9 | D `DefaultAsyncRetryStep` → P `HttpRetryOptions`, `HttpRetryCondition`, `RetryPolicySupport`, `DefaultRetryStep.DEFAULT_MAX_RETRIES` | async retry shares sync policy code |
| 10 | D `DefaultAsyncInstrumentationStep` → P `InstrumentationEmitter`, `HttpInstrumentationOptions`; R `MdcSnapshot`; S `Futures` | |
| 11 | P `SetDateStep`, P `ThrowOnHttpErrorStep` → D `HttpStep`, `PipelineNext`, `Stage` | every P step is bound to the stage runtime |
| 12 | D recovery layer (`RecoveryChain`, `RequestRecoveryChain`, `ResponseRecoveryChain`, `PipelineStep`, `ClientIdentityStep`, `IdempotencyKeyStep`, `ThrowOnHttpErrorRecovery`) → D `http.context` | recovery layer and context chain go together; Idempotency/UserAgent must be ported first (#538) |
| 13 | D `RetryRecovery`, `RecoveryChain` → R `HttpClient`; D `RetryRecovery`, `ThrowOnHttpErrorRecovery` → S `HttpExceptionFactory`; D `RetrySettings` → S `IDEMPOTENT_METHODS` | |
| 14 | D `http.context` (4 files) → S `InstrumentationContext` cluster | after deletion the tracing cluster has no user outside `instrumentation` (§2.3) |
| 15 | D `ClientIdentityStep` → S `SdkInfo` (its only main user) | |
| 16 | D `AsyncHttpClient.asAsync`, D `toAsync` → S internal `interruptibleFuture` (its only users) | |
| 17 | other modules: transports and all four adapters → D `AsyncHttpClient`; adapters → D `AsyncHttpPipeline`; `sdk-example` → 6 P steps | #529, #540, #541 precede the deletion (matches #542's blocked-by list) |
| 18 | `sdk-core/src/main/resources/META-INF/proguard/sdk-core.pro:32` `-keep class org.dexpace.sdk.core.client.AsyncHttpClient` | keep rule edited in the same change (whether R8 fails on a non-matching `-keep` was not tested) |
| 19 | testFixture `ManualScheduler` (196 lines) → used only by `DefaultAsyncRetryStepTest` | loses its only user |

Survivors that lose **every** main-code user once D, P and `sdk-async-virtualthreads` are gone (fixpoint over
`deps.tsv`): `auth/AuthChallengeParser`, `auth/BearerToken`, R `auth/BearerTokenProvider`, `http/request/LoggableRequestBody`,
`http/response/LoggableResponseBody`, `io/TeeSink`, `instrumentation/HeaderValueRedactor`, `NoopTracer`, `Tracer`,
`SpanLoggingExtensions`, `UrlRedactor`, `metrics/{Meter,LongCounter,DoubleHistogram,NoopMeter}`, `util/Clock`,
`util/SdkInfo`; plus the cyclic island `InstrumentationContext`/`NoopInstrumentationContext`/`Span`/`NoopSpan`/`TracingScope`/`TraceIdType`/`HttpTracer`/`HttpTracerFactory`/`NoopHttpTracer`
(only external users are `http.context` and the steps). The new plugins must re-consume them or they become dead public API.

---

## 5. Public API surface

`sdk-core/api/sdk-core.api` (3,157 lines): **324 JVM class entries** (`grep -cE '^(public|protected)' sdk-core/api/sdk-core.api`),
206 without `$` (Kotlin-level types and file facades), **2,185 member lines** (`grep -cE '^\s+(public|protected)'`;
2,165 public + 20 protected, `grep -cE '^\s+protected'` → 20).

| Set (computed by `apiparse.py … classes` + set filter) | JVM class entries | without `$` | Member lines |
|---|---|---|---|
| All sdk-core | 324 | 206 | 2,185 |
| §12-named types in `http.pipeline*` and `client` (25 entries, list in `strict_deleted.txt`) | 25 | 21 | 119 |
| `http.context` + `pipeline` + `pipeline.step` + `pipeline.step.retry` (whole packages) | 32 | 20 | 216 |
| **Deleted total (D)** | **57** | **41** | **335** (+2 `toRequestContext` members on `OperationParams`) |
| Ported out of `http.pipeline*` (P, incl. `HttpPipeline`/`Builder`) | 30 | 19 | 214 |
| Everything leaving the old packages at P4 (D + P) | 87 | 60 | 549 |

Per package (`apiparse.py … pkg`): `http.pipeline` 15/94, `http.pipeline.steps` 37/232, `http.context` 7/62, `pipeline` 6/41,
`pipeline.step` 12/57, `pipeline.step.retry` 7/56, `client` 5/12. 17 of the 20 `protected` members are in
`http.pipeline*`/`pipeline*` classes (`awk` over those class blocks → 17).

Other modules' dumps naming D/R core types (`grep -cE 'AsyncHttpClient|AsyncHttpPipeline|http/pipeline/|http/context/|core/pipeline/|MdcSnapshot|RequestOptions|client/HttpClient'`):
coroutines 5, netty 4, reactor 4, virtualthreads 3, jdkhttp 3, okhttp 3; okio3 and jackson 0.

**`$DefaultImpls`:** 16 (`grep -c '\$DefaultImpls {' */api/*.api` → sdk-core 16, every other module 0; total string
occurrences also 16). **#546/#469's "16" is confirmed.** No `jvmDefault`/`-jvm-default` setting exists in any build
script (`grep -rn -i "jvm-default\|jvmDefault\|Xjvm"` → none; Kotlin `2.4.0`).

| Interface with `$DefaultImpls` | static members | Fate |
|---|---|---|
| `client/AsyncHttpClient` | 2 | deleted |
| `http/context/CallContext` | 1 | deleted |
| `client/HttpClient` | 2 | rewritten (#529) |
| `operation/OperationParams` | 7 | loses `toRequestContext` |
| `auth/BearerTokenProvider` | 3 | replaced? (#463/#536) |
| `auth/ChallengeHandler` | 2 | undecided (#464) |
| `instrumentation/HttpTracer` | 11 | never emitted (#468) |
| `instrumentation/InstrumentationContext` | 1 | survives |
| `instrumentation/Tracer` | 1 | survives (#366) |
| `instrumentation/metrics/DoubleHistogram`, `LongCounter` | 1, 1 | metrics leave core (#545) |
| `http/sse/ServerSentEventListener` | 3 | survives |
| `io/Buffer`, `io/IoProvider` | 2, 1 | survive |
| `serde/Deserializer`, `serde/Serializer` | 3, 1 | survive |

---

## 6. Surviving code and docs that name deleted (D) or ported-away (P) types

### 6.1 Comments in surviving source (`python3 -I dangling_lines.py classes.tsv names.tsv` → 59 comment lines in 26 files)

| Symbol | Sites (file:line) |
|---|---|
| D `AsyncHttpClient` | core `pagination/AsyncPaginator.kt:21,86,89,127,484`, `util/Futures.kt:190`; `Coroutines.kt:33,41,46,96`; `Netty.kt:27,34`; `Reactor.kt:29,35,41`; `VirtualThreads.kt:27,61`; `JdkHttpTransport.kt:42`; `OkHttpTransport.kt:41`; `JdkHttpTransportTest.kt:77`; `OkHttpTransportTest.kt:62` |
| D `AsyncHttpPipeline` | `Coroutines.kt:56,62`; `Reactor.kt:64` |
| D `asAsync` / `toAsync` | core `util/Futures.kt:149,150`; `Coroutines.kt:102` |
| D `handleWith` | `sdk-serde-jackson/.../JsonResponseHandlerTest.kt:150` |
| D `RequestContext`, `ExchangeContext` | core `operation/OperationParams.kt:59,60,94` |
| D `PipelineNext` | core `http/request/RequestOptions.kt:27` |
| D `RetrySettings` | core `http/request/Method.kt:54` |
| D `RetryRecovery` | core `http/common/HttpHeaderName.kt:202`, `http/response/exception/Retryable.kt:14`; `sdk-transport-jdkhttp/.../BodyPublishers.kt:116` |
| D `ResponseRecoveryChain` | core `http/sse/SseStream.kt:118` |
| D `ClientIdentityStep` | core `util/SdkInfo.kt:13,61` |
| D `AsyncBearerTokenAuthStep` | core `auth/BearerTokenProvider.kt:52` |
| D `AuthStep` | core `auth/NamedKeyCredential.kt:15` |
| D `DefaultAsyncRetryStep` | `OkHttpTransport.kt:224` |
| D `IdempotencyKeyStep` | `sdk-example/.../ExampleApp.kt:146` |
| P `DefaultRedirectStep` | `JdkHttpTransport.kt:64,402,471,477`; `OkHttpTransport.kt:59,397,473` |
| P `DefaultRetryStep` (+D `RetryStep`) | `OkHttpTransport.kt:505`; `OkHttpTransportTest.kt:544` |
| P `BearerTokenAuthStep` | core `auth/BearerTokenProvider.kt:13`, `auth/Credential.kt:20` |
| P `KeyCredentialAuthStep` | core `auth/KeyCredential.kt:14` |
| P `HttpInstrumentationOptions` | core `instrumentation/Tracer.kt:13`, `instrumentation/NoopTracer.kt:13` |
| P `HttpRetryOptions` | core `http/request/RequestOptions.kt:25` |
| P `RetryPolicySupport` | core `http/request/Method.kt:55` |

In sdk-core main, the only **code** (not comment) references from S/R files to D/P files are edges 1 and 2 of §4
(filter of `deps.tsv`: S/R source → D/P target).

### 6.2 Docs, keep rules and process files (`python3 -I dangling.py … docs`: whole-word, case-sensitive mentions of D/P names; `Stage` counted only as `` `Stage`` or `Stage.X`)

| File | Mentions | Distinct names | Top names |
|---|---|---|---|
| `docs/openai-java-deep-dive.md` | 473 | 44 | `DefaultRetryStep` 55, `RetryStep` 43, `AuthStep` 42, `AsyncHttpClient` 28 |
| `docs/pipelines.md` | 201 | 31 | `ResponseOutcome` 29, `RequestRecoveryChain` 21, `ResponseRecoveryChain` 21 |
| `docs/architecture.md` | 85 | 31 | `AsyncHttpClient` 9, `ContextStore` 5, `DispatchContext` 5 |
| `docs/http.md` | 72 | 11 | `CallContext` 14, `DispatchContext` 14, `ContextStore` 13 |
| `docs/implementation-plan.md` | 51 | 18 | `ResponseRecoveryStep` 10 |
| `README.md` | 50 | 35 | lines 138, 150-151, 173, 185, 189, 215-219, 235-251, 322, 422, 428, 446-458 (package map, sync/async examples) |
| `docs/refs-comparison.md` | 42 | 20 | |
| `AUDIT.md` | 25 | 12 | |
| `docs/product-spec.md` | 22 | 1 | `ContextStore` 22 only; the other deleted mechanisms are described in prose (§3.2-3.3, §7, §8.1-8.3, §9.4-9.5, §10.2, §11.4) |
| `docs/codegen/service-method-tiers.md` | 21 | 8 | |
| `CLAUDE.md` | 20 | 16 | lines 48, 52, 103, 118-126 (architecture summary); 326, 328 (`RetryRecovery` as an issue-title example) |
| `docs/codegen/sub-service-tree.md` | 9 | 4 | |
| `docs/http-body-logging-and-concurrency.md` | 6 | 4 | |
| `docs/codegen/operation-overloads.md` | 4 | 2 | |
| `docs/codegen/README.md` | 2 | 2 | |
| `sdk-core.pro` (L32), `sdk-transport-okhttp.pro` (L9), `sdk-transport-jdkhttp.pro` (L9) | 1 each | `AsyncHttpClient` | L32 is a live `-keep`; the transport ones are comments |

`.claude/skills` (9 files, 34 mention lines: `git grep -cwE …`), `docs/superpowers/specs/2026-05-14-transport-layer-design.md` (11)
also name them. Build scripts and `config/detekt.yml`: 0.

---

## 7. Test volume

Classified from `tests.tsv` (each test file's subject by name, corrected by reading the constructors used:
`RetryStepTest` builds `DefaultRetryStep(` 80×, `RedirectStepTest` `DefaultRedirectStep(` 45×, `InstrumentationStepTest`
`DefaultInstrumentationStep(` 33×, `AuthStepTest` `BearerTokenAuthStep(` 19× + `KeyCredentialAuthStep(` 17×). Test
methods = `grep -cE '^\s*@(Test|ParameterizedTest)'`. All sdk-core tests: 2,304 test methods.

| Group | Files | Lines | Tests | Files (lines) |
|---|---|---|---|---|
| **T-D: subject is deleted code** | 22 | **6,995** | 311 | `AsyncHttpClientTest` 256; `ContextStoreTest` 280, `DispatchContextTest` 169, `ExchangeContextTest` 106, `RequestContextTest` 116; `AsyncHttpPipelineTest` 602, `AsyncResponseHandlersTest` 134, `StagedStepsTest` 213; `AsyncBearerTokenAuthStepTest` 393, `AsyncInstrumentationStepTest` 771, `AsyncThrowOnHttpErrorStepTest` 97, `DefaultAsyncRetryStepTest` 753; `ResponseRecoveryChainTest` 434, `ClientIdentityStepTest` 287, `IdempotencyKeyStepTest` 237, `ThrowOnHttpErrorRecoveryTest` 207, `BackoffCalculatorTest` 231, `RetryAfterParserTest` 460, `RetryDefaultsReconciliationTest` 261, `RetryRecoveryTest` 827, `RetrySettingsTest` 90; helper `StubAsyncHttpClient` 71 |
| **T-P: subject is ported code (port or replace)** | 17 | **8,152** | 319 (Kotlin) | `RetryStepTest` 2232, `RedirectStepTest` 1346, `InstrumentationStepTest` 1117, `AuthStepTest` 1035, `HttpPipelineTest` 872, `BearerTokenAuthStepTest` 400, `SetDateStepTest` 258, `ThrowOnHttpErrorStepTest` 198, `StandardResilienceTest` 185, `HttpLogLevelTest` 141, `BodyPreviewTest` 101, `RetryPolicySupportTest` 63, `HttpRetryOptionsBuilderTest` 60, `HttpRedirectOptionsBuilderTest` 47, `HttpInstrumentationOptionsBuilderTest` 41; Java `NullReturningBearerTokenProvider` 33, `JavaCallsHttpPipelineBuilderFrom` 23 |
| **T-S: surviving-code tests that depend on D/P** | 5 | 1,958 | — | `AsyncPaginatorTest` 1020 (33 tests, 29 lines naming D/P symbols), `LeakDetectionEndToEndTest` 443 (18, 3), `OperationParamsTest` 220 (20 tests; 3 `toRequestContext` tests at L134, L149, L161), `HttpClientCloseTest` 179 (7, 8), `PaginatorOptionsTest` 96 (2, 2) |
| Fixtures losing users | — | — | — | `ManualScheduler` 196 (only `DefaultAsyncRetryStepTest`); `FakeHttpClient` 85 is used by 14 test files, 12 of them T-D/T-P; `FixedClock` 58 by 10, 9 of them T-D/T-P |

All test files under `http/pipeline`, `pipeline`, `http/context`, `client` (incl. the Java ones): 15,255 lines
(`find … | xargs wc -l`). Design §15's figures are exact at `a204323`: `RetryStepTest` 2,232, `DefaultAsyncRetryStepTest` 753.

Outside sdk-core (for scale; other modules are not inventoried here): adapter tests `CoroutinesTest` 266,
`NettyTest` 239, `ReactorTest` 346, `VirtualThreadsTest` 202; `sdk-example` tests 103.

---

## 8. Findings that contradict or sharpen the approved design / #552

1. **Line count.** §12's "roughly 4,400 raw lines" does not match its own list: 5,611 raw lines at `a204323`
   (5,868 at `941cb74`) in 44 sdk-core files. ~4,300 is reached only by excluding the retry math and the
   Idempotency/ClientIdentity steps, whose logic is ported, not dropped.
2. **The pillar bases are not empty.** §1/#446 describe them as existing only for `final override val stage`; true for
   4 of 6. `AuthStep` (155) and `AsyncAuthStep` (144) carry the HTTPS rule (AUTH-28), cross-origin marker handling and
   the challenge replay (sync only gates on replayability, `AuthStep.kt:115`; async does not, #220). That behaviour
   must be ported into the Auth slot, not deleted.
3. **Not named in §12/#542 but dead after it:** `AsyncResponseHandlers.handleWith` (50), `Futures.delay` and internal
   `interruptibleFuture` (only deleted users), test fixture `ManualScheduler` (196), and the `sdk-core.pro` keep rule.
4. **Undecided deletions the single PR must settle:** the auth descriptor ladder (475 lines, 619 test lines, no main
   caller; #460 replaces it, §12 silent), the ChallengeHandler/Digest family (638 lines, 1,338 test lines; #464
   "undecided"), `BearerTokenProvider` (#463 deletes it, §12 silent), and the metrics package (271 lines; no internal
   user once #545 lands; #366 notes it).
5. **Orphans after deletion** (§4 last paragraph): `Clock`, `SdkInfo`, `UrlRedactor`, both `Loggable*Body`, `TeeSink`,
   the tracing cluster (758 lines) and `OperationParams.operationName` keep no internal user until the new plugins
   consume them; `HttpTracer`/`HttpTracerFactory`/`NoopHttpTracer` (223) have none today either (#468).
6. **`InstrumentationEmitter` is new since the design was written** (`941cb74` → `a204323`): the metric code §12/#545
   talk about now lives mainly there (69 lines across the 4 files, §1.6), and it is shared by the sync and async steps.
7. **Recovery layer has zero main consumers** outside itself (matrix row 0): it is used only by its 6 test files,
   except for the retry math, which the stage retry steps import. Confirms #472.
8. **`RequestOptions.tags` has no reader in main code**; `timeout` is read only by the two transports (per attempt).
9. Retry math exists **once**, with two parser entry points and duplicated constants/loops (#405, #412); no second copy
   needs reconciling beyond those.
10. `$DefaultImpls` = 16, all in sdk-core, as #546/#469 say; 2 vanish with deleted types (`AsyncHttpClient`, `CallContext`).

Could not be determined here: the transports' and adapters' async-path line counts (outside sdk-core), and whether R8
errors on a `-keep` that matches no class.
