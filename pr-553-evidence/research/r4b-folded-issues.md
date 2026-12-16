# r4b — Issues #552 folds into the single redesign PR: verdicts, sites, conflicts, tracker sweep

Base: `a204323` (origin/main). Design: `docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md`
(cited "D§n"). Tracking: #552 (sections 2–4), #524. Researched 2026-12-16 (UTC). Read-only: nothing in the
repo or on GitHub was changed. Every site below was grepped at `a204323` by symbol; "moved" means the symbol
exists under a different file/line than the issue states; "gone" means no match.

Verdict key: **(a)** the PR closes it fully · **(b)** the PR closes the part #552 assigns; remainder stays
open (stated) · **(c)** not in this PR (reason).

Verdict counts (56 issues in scope: §2 26, §3 12, §4 10, bugs 8): **(a) 35 · (b) 14 · (c) 7**.
(a) = 443 444 445 446 447 471 472 · 339 346 347 353 361 374 396 420 442 479 · 341 343 379 394 401 405 406 412
414 424 · 218 220 222 223 228 235 247 324. (b) = 448 453 455 458 459 460 463 464 467 468 469 470 365 366.
(c) = 449 456 461 462 473 474 457. Several (a) verdicts carry a condition or an undecided owner call (#353,
#361 via #464/#463; #228 via G2; #324 via the adapter details) — stated in their rows.

---

## 1. Section 2 — adopted proposals

### 1.1 Settled (12)

| # | Asks (deliverables) | Sites at a204323 | What the redesign does | Verdict |
|---|---|---|---|---|
| 443 | Immutable re-callable chain; delete `PipelineNext.copy()`, `PipelineCallState`/`AsyncPipelineCallState`, PIPE-15/16, retry "request immutability invariant" | ✔ `PipelineCallState.kt:36` `private var index`, `:45 var request`, `:53 advance()`; `AsyncPipelineCallState.kt:34/42/45`; `PipelineNext.copy():64`, `AsyncPipelineNext.copy():77`; `HttpStep.kt:24` "Per-request state belongs in [PipelineCallState]"; `docs/pipelines.md:568-574` "fails silently"; PIPE-15/16 spec l.310; `DefaultRetryStep.kt:160` "Request immutability invariant" | `Chain.proceed(request)` re-callable (D§6.2); old classes deleted (D§12) | **(a)** — Test: an interceptor calling `proceed` twice re-runs that position's handlers both times (D§7.1 "re-runs that position's event handlers"); PIPE-15/16 deleted in spec §8 rewrite. |
| 444 | One per-call `Call` + typed `AttributeKey`s; delete `http.context`, `ContextStore`, `OperationParams.toRequestContext`, `CrossOriginRedirectMarker`, REDIR-11 caveat; `operationName` reaches tracing | ✔ `ContextStore.kt:148 MAX_TRACKED_CONTEXTS = 4096`; `ContextStore.get` has **zero** main callers (only `set` in `RequestContext.kt:52`, `DispatchContext.kt:58`; `remove` in `CallContext.kt:64`); `OperationParams.kt:98 toRequestContext`; span name `"http ${request.method.name}"` at `DefaultInstrumentationStep.kt:80`, `DefaultAsyncInstrumentationStep.kt:75`; `CrossOriginRedirectMarker.kt:37 MARKER_HEADER`; REDIR-11 caveat spec l.402/1516; CTX-11/19 l.285 | `Call` (D§6.2), `RequestOptions.operationName` + `attribute(key)`, `Chain.with(key,value)`; runtime opens call span (D§8); D§12 deletes all listed | **(a)** — `OperationParams` needs a replacement entry (e.g. sets `RequestOptions.operationName`); spec §7 rewritten. Note: leak-detector caveat text (spec l.761) cites CTX-11/19 and must be rewritten too. |
| 445 | `callTimeout` + `attemptTimeout`; loops stop when `now+after` passes deadline; clamp hints; transport gets `min(attempt, remaining)` | ✔ `RequestOptions.kt:36-45` KDoc ("roughly `timeout × (1 + maxRetries)` plus backoff"); `RetrySettings.totalTimeout:84`; `DefaultRetryStep.computeResponseDelay:361-365` unclamped | `RequestOptions.timeout` (whole call to final headers) + `attemptTimeout`; `DeadlineExceededException` before send; transports bound by `call.remaining()`; Retry never waits past deadline/`maxWait` (D§7.4) | **(a)** — Name differs (`timeout`, not `callTimeout`) and hint handling differs (see Conflict C1). Also closes #236 (not linked by #552). |
| 446 | Pillars → typed builder settings; cut `Stage` to positions; delete six abstract bases, pillar logic | ✔ `Stage.kt` 16 values (`PRE_REDIRECT`…`SEND`), SERDE "reserved; currently unused" l.56; `StagedSteps.requirePillarsVacant:118`, `installPillar:204`; six `final override val stage` bases: `RetryStep`, `RedirectStep`, `AuthStep`, `InstrumentationStep`, `AsyncRetryStep`, `AsyncAuthStep`; `appendStandardResilience` `HttpPipelineBuilder.kt:160`, `AsyncHttpPipelineBuilder.kt:157` | Two positions `CALL`/`ATTEMPT` + 4 runtime-owned slots configured only by built-in plugins (D§5.1, §6.2); D§12 deletes `Stage`, `StagedSteps`, bases | **(a)** — shape differs from #446 (no `PER_HOP`, no `PER_ATTEMPT_AUTHENTICATED`, no setters): Conflict C4. |
| 447 | `HttpPipeline` stops implementing `HttpClient`; explicit view; one adapter overload set | ✔ `HttpPipeline.kt:39 ) : HttpClient`, `close():97`; `AsyncHttpPipeline.kt:43 : AsyncHttpClient`; flatten ctor `HttpPipelineBuilder.kt:51 constructor(pipeline: HttpPipeline)`; adapter pairs `executeMono`/`sendMono` (Reactor.kt:48/56/67/73), `executeNetty`/`sendNetty` (Netty.kt:47/58/65/74), coroutines `execute`/`send` (Coroutines.kt:43/50/59/66) | `HttpPipeline : Sender`, `asTransport()`, no `close()` (D§6.1); adapters over `Sender` (D§10.1) | **(a)** — `asTransport()` replaces proposed `asHttpClient()`; derived pipelines via `newBuilder()` replace `from(pipeline)`. |
| 459 | (a) cancel(true)/cancel(false) both abort; (b) fold 4 adapter modules into 2: delete `sdk-async-netty`, `sdk-async-virtualthreads`, `VirtualThreadAsyncHttpClient`, `completableFutureOf`, `asAsyncCoroutines`, duplicate pairs | ✔ `Futures.kt:102 InterruptibleFuture`, `cancel:122-124` interrupts only if `mayInterruptIfRunning`; `Coroutines.kt:90 completableFutureOf`, `:106 asAsyncCoroutines`; `VirtualThreads.kt:53/77`; `MdcAwareExecutor.kt:46` | (a) D§7.4 "Any external completion … aborts the call: `cancel(true)`, `cancel(false)`, `orTimeout`, `completeExceptionally`". (b) virtual-threads deleted, coroutines/Reactor rewritten — **Netty kept** (D§10.1) | **(b)** — PR does (a) and the virtual-threads/coroutine-bridge deletions; **remains: "delete `sdk-async-netty`"**, which the design rejected (D§10.1 keeps it). Close #459 with that decision recorded (Conflict C6); #552 calls it "settled", which overstates it. |
| 460 | `Authenticator` per scheme, `SecurityRequirement` (OR of AND-maps), per-call `RequestOptions.security`, API key in header/query/cookie, Basic, Bearer; delete descriptor ladder, `AuthStep`/`AsyncAuthStep`, `KeyCredential`, `KeyCredentialAuthStep`, `sealed Credential` | ✔ `AuthDescriptor`, `AuthRequirement`, `AuthScheme`, `AuthDescriptorTier`, `AuthDescriptorResolver`, `AuthResolution` have **0** main references outside their own files; `AuthStep.process` `final` l.71; `authorizeRequest:128`, `authorizeRequestOnChallenge:145`, `AsyncAuthStep.authorizeRequestAsync:122`; `Credential.kt:25 public sealed interface`; `KeyCredentialAuthStep` used only by `sdk-example/ExampleApp.kt`; `refs-comparison.md:183` | D§6.2 `Authenticator` (scheme, secretHeaders, authenticate, authenticateAsync, onChallenge); `SecurityRequirement`; Auth slot (D§8, #536) | **(b)** — PR does the Authenticator/SecurityRequirement/per-call parts. **Remains/undecided:** deleting the descriptor family, `KeyCredential`, `sealed` on `Credential` — D§12's delete list omits them (gap G4). If the PR deletes them, #460 → (a) and #292/#356/#360 become moot. |
| 467 | Pipeline-held defaults, merge rule, typed attributes, same timeout meaning per transport; delete `tags`, global `Configuration` slot, `LOG_LEVEL`, `MAX_RETRY_ATTEMPTS`; `fromConfiguration(key, source)`; **comment 2026-12-14:** Configuration-sourced default `attemptTimeout`/deadline with caller-named keys, never throwing, per-call wins | ✔ `RequestOptions.tags` l.26; `Configuration.kt:164 MAX_RETRY_ATTEMPTS`, `:167 LOG_LEVEL` (no main reader), `:211 setGlobalConfiguration`; `HttpRetryOptions.fromConfiguration:205-207` hard-codes `MAX_RETRY_ATTEMPTS`; `HttpLogLevel.fromConfiguration:65`; `followRedirects` on both transport builders (OkHttp `:475`, JDK `:479`) | `defaults(RequestOptions)`, per-field merge at `build()`, typed attributes, timeout meaning fixed (D§6.1, §7.4) | **(b)** — PR does options + defaults (what #552 assigns). **Remains open:** the comment's Configuration-sourced defaults (design is silent — gap G1), `Configuration` global slot, `LOG_LEVEL`/`MAX_RETRY_ATTEMPTS` keys, `fromConfiguration(key, source)`, transport `followRedirects` overlap (security gap G3). |
| 468 | Keep only emitted instrumentation; Java-implementable; delete `HttpTracer` family, `TraceIdType`, `TraceFlags`/`TraceState`/`isRemote`; plain-String ids; OTel module; operation span | moved: metric calls now in `InstrumentationEmitter.kt:53/60` (`options.meter.counter/histogram`), extracted by #144; value classes `TraceId`/`SpanId`/`TraceFlags` at `InstrumentationContext.kt:69/89/109` | Metrics leave core (D§9, #545); runtime opens call span + Logging child spans (D§8) | **(b)** — PR removes metric code and gives the operation span (#552: "the metrics part"). **Remains:** the deletions, value-class → String (#264), `sdk-instrumentation-otel` (#213). |
| 469 | Internal-API tier; `$DefaultImpls` removal; data classes → classes; one ctor style; `X.Builder` names; no Kotlin types in Java API; drop duplicate retry hooks; `HttpPipeline` not `HttpClient` | ✔ 16 `$DefaultImpls` in `*.api` (BearerTokenProvider, ChallengeHandler, AsyncHttpClient, HttpClient, CallContext, ServerSentEventListener, HttpTracer, InstrumentationContext, Tracer, DoubleHistogram, LongCounter, io.Buffer, IoProvider, OperationParams, Deserializer, Serializer); `build.gradle.kts:97-98` only `ignoredProjects`; no `InternalDexpaceApi` | `-jvm-default` no-compat mode (D§10.3, #546); function-valued Retry options replace `protected open` hooks (D§8); #447 handled | **(b)** — PR does `$DefaultImpls` (all 16, project-wide flag — touches io/serde/sse/operation dumps too), the retry hooks and the `HttpClient` inheritance. **Remains:** internal tier, data classes, ctor/builder naming, Kotlin types in Java API. |
| 471 | Decide async strategy | ✔ all named twins exist (`AsyncHttpStep`, `AsyncPipelineNext`, `AsyncHttpPipeline(+Builder)`, `AsyncRetryStep`/`DefaultAsyncRetryStep`, `AsyncAuthStep`, `AsyncBearerTokenAuthStep`, `DefaultAsyncInstrumentationStep`, `AsyncThrowOnHttpErrorStep`); no `AsyncRedirectStep` | Decided (comment 2026-12-14): one stdlib `suspend` engine, optional `executeAsync`, twins deleted | **(a)** — decision issue; close when the PR lands. |
| 472 | Retire recovery layer + context chain (decided A) | ✔ `pipeline/` (`RecoveryChain`, `Request/ResponseRecoveryChain`, `ResponseOutcome`), `pipeline/step/` (`IdempotencyKeyStep`, `ClientIdentityStep`, `ThrowOnHttpErrorRecovery`, 4 step interfaces), `pipeline/step/retry/` (`BackoffCalculator`, `RetryAfterParser`, `RetryRecovery`, `RetrySettings`); no main caller outside the package except `BackoffCalculator`/`RetrySettings` (RetryPolicySupport, HttpRetryOptions) and `RetryAfterParser` (both retry steps) | Comment: delete layer; math moves under Retry; `RetrySettings` folds into Retry options keeping `maxRetries`; Idempotency/UserAgent plugins | **(a)** — but `RetrySettings.attemptHeaderName` (feature from closed #44) exists **only** in the recovery layer and is not mentioned by the design: port it or record dropping it (Conflict C12). |

### 1.2 Partly adopted (7)

| # | Part the PR does | Sites | Remains open after the PR | Verdict |
|---|---|---|---|---|
| 448 | Record response bytes as the caller reads them; no 8 KiB read-ahead stall; one behaviour sync/async | moved: read-ahead now `InstrumentationEmitter.wrapResponseForLogging:102-111` (sync `skipUnknownLength=false` at `DefaultInstrumentationStep.kt:92`, async `true` at `DefaultAsyncInstrumentationStep.kt:179`); `LoggableResponseBody` 379 lines | D§7.3 **keeps an opt-in bounded read-ahead at BODY level** for known-size bodies — #448 deletes read-ahead entirely (Conflict C9). Spec BODY-22…29 rewrite. If `LoggableResponseBody` (public) is replaced, #341/#343 become moot. | **(b)** |
| 453 | File fast path survives logging (replayable bodies not wrapped; preview read from the body's start) | ✔ OkHttp `RequestAdapter.kt:164 is FileRequestBody`; wrapper `InstrumentationEmitter.kt:80 LoggableRequestBody.bounded(...)` | `BufferedSource.slice` (core `BufferedSource.kt:104`, okio `OkioBufferedSource.kt:169`), `FileRequestBody.toByteBuffer:148`, the "zero-copy sendfile" KDoc (`FileRequestBody.kt:34-48`), `IoProvider.underlying` — all #474-adjacent | **(b)** |
| 455 | Conformance tests for the new SPI (time-to-headers by `call.remaining()`, abort, classification; D§7.4 names #455) | ✔ duplicated `RestrictedHeaders` (okhttp `:26`, jdk `:47`), `shouldWarnForDroppedHeader` ×2, `addInboundHeader` ×2, `NonProxyHostSelector` ×2 (OkHttp `:591`, JDK `:668`), `classifyExecuteFailure` (OkHttp `:142`) vs `mapTransportFailure` (JDK `TransportFailures.kt:49`); `RequestAdapterDroppedHeaderLoggingTest.kt` byte-identical modulo package (md5 equal after stripping module names); OkHttp `ContentTypeResolver.kt` (fn `resolveOkHttpContentType`) vs JDK `attachDerivedContentType:107` | Shared helpers in core (`TransportFailures.classify`, `OutboundHeaderPolicy`, `ResponseAssembly`), published `sdk-transport-tck`, dedup of tests (#390/#391/#392) | **(b)** |
| 458 | Options can't be dropped: abstract method is the 2-arg one (`execute(request, call)`), 1-arg is a default via `Call.NONE` | ✔ `HttpClient.kt:48 fun interface`, abstract `execute(request):59`, default `execute(request, options):70`; `AsyncHttpClient.kt:67/74/84` same | Rename `HttpClient`→`HttpTransport` (name clash with `java.net.http.HttpClient`; design leaves names to the builder, D§16); body-read limit as named transport setting (#221) | **(b)** |
| 463 | Scope-keyed token credential with single-flight, refresh-ahead cache, once (sync+async); `HttpBearerAuthenticator` over it; implements `authenticateAsync` (D§8, #536) | ✔ `BearerTokenProvider.kt:15-18` "cache aggressively because the step's cache is per-step"; `params` dropped: `BearerTokenAuthStep.kt:203 provider.fetch(scopes)`, `AsyncBearerTokenAuthStep.kt:239 fetchAsync(scopes)`; two `cachedToken`s | `ClientCredentialsTokenCredential` (closed #32 decided "OAuth token-exchange specifics out of sdk-core" → belongs in #214's module); whether `BearerTokenProvider` is deleted (D§12 silent; decides #361/#294) | **(b)** |
| 464 | Up-front Basic authenticator; keep `AuthChallengeParser` | ✔ family present (`ChallengeHandler`, `BasicChallengeHandler`, `DigestChallengeHandler`, `DigestAlgorithm`, `CompositeChallengeHandler`, `AuthorizationHeader`); `ProxyOptions.challengeHandler` ignored with warning (JDK `:587-591`, OkHttp KDoc `:523`); `README.md:136` advertises Digest | **Deleting the ChallengeHandler/Digest family + `ProxyOptions.challengeHandler` + README claim is undecided** (#552). Decides #353, #479's Digest rows, #251/#288/#289/#290/#293/#351/#352/#354/#358/#359/#363. | **(b)** |
| 470 | `pipeline` vs `http.pipeline` clash disappears (recovery package deleted) | ✔ `generics/` (`Builder.kt`, `BuilderChecks.kt`, 15 importing files); `util/` mix; `http/response/exception/NetworkException.kt` | `generics` drop, `util` split, `errors` package, `internal` package, `Clock` → `config`; "ship with #472 so users migrate once" — new runtime package names (D§16) are the moment to do it | **(b)** |

### 1.3 Out of scope by name, open decisions, prerequisite

| # | Why not in this PR | Interaction the PR must still respect | Verdict |
|---|---|---|---|
| 449 | D§2 non-goal (exception model) | New `DeadlineExceededException` must be an `IOException` and non-retryable (D§6.2 waits); #449's `NetworkException` conflation remains (comment 2026-12-14: four ways a body-write failure surfaces; #482) | **(c)** |
| 456 | D§2 non-goal (serde) | none | **(c)** |
| 461 | D§2 non-goal (pagination engine beyond `Sender`) | `Page` stays `Closeable`; #539 must keep `CloseablePages` | **(c)** |
| 462 | same | same | **(c)** |
| 473 | Open decision (SLF4J) | **The built-in MDC `ContextPropagator` (D§7.4) runs on every `sendAsync`; with SLF4J absent it throws `NoClassDefFoundError` on every async call** (today only adapters/`ClientLogger` touch SLF4J; #232). Guard it (class probe) or make it opt-in. | **(c)** |
| 474 | Open decision (I/O); hedge = push SSE parser (#549) | comment 2026-12-14 records that option A was suggested but not adopted | **(c)** |
| 457 | Prerequisite only: D§10.3 "the published test kit fixes its JDK and JUnit majors as public API" | The PR may not publish `sdk-plugin-testing` until the support matrix is settled; BOM/`api()` scopes (#273) also bite the new published module | **(c)** — unless the PR includes `docs/support-matrix.md`; else ship `sdk-plugin-testing` unpublished. |

---

## 2. Section 3 — trimmed survivors (10) and kept open (2)

| # | Precise change | File (surviving / new) | Subsumed by rewrite? | Verdict |
|---|---|---|---|---|
| 339 | Delete 20 `SC_*` ints (✔ 20 at a204323) and `isErrorStatus(Int)` (✔ l.79; only caller l.89; test `HttpExceptionFactoryTest.kt:159-177`); `fromResponseOrNull` = `if (response.status.isError)`; `fromResponse` = `when (status) { Status.BAD_REQUEST -> … }` (`Status.equals` by code ✔ `Status.kt:49`; all 16 constants ✔), else `require(status.isError)` then `isClientError ? ClientError : ServerError` | `http/response/exception/HttpExceptionFactory.kt` (survives; used by ThrowOnHttpError plugin) | No. Public API removal → `apiDump`; keeping `isErrorStatus` is the issue's stated alternative | **(a)** |
| 346 | `decodeAndClose` helper for the two `Response.deserialize` overloads (✔ l.133/159); `ResponseHandler.string()` → `r.use { it.body?.string() ?: "" }` (✔ `ResponseHandler.kt:75-79`); drop `bufferErrorBody` `maxBytes` and make `MAX_BUFFERED_ERROR_BODY_BYTES` private | `http/response/ResponseExtensions.kt`, `ResponseHandler.kt` | Partly: the constant can become private only after `RetryRecovery.kt:308` and `ThrowOnHttpErrorRecovery.kt:86` (other files, ✔ both import it) are deleted. **Conflict C16:** D§6.2 `Response.buffered(maxBytes)` needs a byte cap; if built on `bufferErrorBody`, keep the parameter | **(a)** (drop-`maxBytes` part conditional on C16) |
| 347 | `Objects.hash(method, url.toExternalForm(), headers, body)` in `Request` (✔ `hashCode:70`, `HASH_MULTIPLIER:375`); `Objects.hash(id, event, data, comment, retry)` in `ServerSentEvent` (✔ `:98`, `:111`); new `RequestOptions` written with `Objects.hash` from the start (old one has the same pattern at `RequestOptions.kt:68-71,150`) | `http/request/Request.kt`, `http/sse/ServerSentEvent.kt` | No | **(a)** |
| 353 | Rename `evictOldestNonce` (✔ `:310`) → e.g. `drainNoncesToCap`, loop `while (size > MAX) remove(keys.firstOrNull() ?: return)`; fix comment "least-recently-admitted" (✔ `:357`) | `auth/DigestChallengeHandler.kt` | Moot if #464's Digest deletion is decided in the PR | **(a)** (apply, or close as moot with #464) |
| 361 | `fetchAsync` default → `try { completedFuture(fetch(...)) } catch (t: Throwable) { Futures.failed(t) }` (✔ manual future `BearerTokenProvider.kt:83-84`); delete wrong KDoc "Java callers see only the two-argument fetch" (✔ `:31-32`) | `auth/BearerTokenProvider.kt` | **Moot if `BearerTokenProvider` is replaced by the token credential** (#463/#536). Same site: #294 (interrupt flag), #420 item 2 | **(a)** (apply, or close as moot — decide with #463) |
| 365 | Delete `HttpTracer`, `HttpTracerFactory`, `NoopHttpTracer`, `InstrumentationContext.httpTracerFactory` (✔ `:59`), override (✔ `NoopInstrumentationContext.kt:48`); or fix 3 false KDocs (✔ `HttpTracerFactory.kt:11`, `InstrumentationContext.kt:55`, `HttpTracer.kt:49-50`) | `instrumentation/*` | Not subsumed; D§9 events (`CallStarted`, `AttemptStarted`, …) cover the same callbacks, so the PR is the natural place. **Owner call still open.** | **(b)** — PR must at least remove the false "the SDK pipeline calls…" claims (they become doubly false); delete-vs-wire stays the owner's call. |
| 366 | `Tracer.startSpan(name)` overload as interface default, delete companion `@JvmStatic` helper (✔ `Tracer.kt:29-45`); same for `LongCounter.add`, `DoubleHistogram.record` (✔ `:47-61`, `:49-63`) | `instrumentation/Tracer.kt`, `metrics/*.kt` | Tracer part not subsumed (Logging slot uses `Tracer`). Metrics part depends on whether `Meter`/`LongCounter`/`DoubleHistogram` stay in core after #545 (D§12 removes only "the metric code in instrumentation steps") | **(b)** — Tracer part in PR; metric part waits on that decision. |
| 396 | Make `util/Closeables.closeQuietly` public with `@file:JvmName("Closeables")` (✔ `internal` at `Closeables.kt:18`); delete JDK copies (✔ `AsyncResponseBridge.kt:70`, `BodyPublishers.kt:552`) | `sdk-core/util/Closeables.kt`, jdkhttp `internal/*` | JDK `executeAsync` and bridge survive (D§12). Catch-breadth differences noted in the issue | **(a)** — adds public API; collides with #469's internal-tier goal (Conflict C13). |
| 420 | (1) `AsyncPaginator.closeStagedPageQuietly` (✔ `:312`) → `closeQuietly`; (2) `BearerTokenProvider` failed future (dup of #361); (3) `AuthRequirement.kt:102` `checkNotNull` → `checkRequired` (✔ `generics/BuilderChecks.kt:36`); (4) `Futures.failed` → `apply{}`, `delay` zero branch | `pagination/AsyncPaginator.kt`, `auth/*`, `util/Futures.kt` | (1) is the same site as #414 bullet 1 (fold together in #539); (2) moot if provider replaced; (3) moot if `AuthRequirement` deleted (#460); (4) `Futures.delay`'s only main callers are `DefaultAsyncRetryStep` (deleted) and `Configuration.kt` | **(a)** |
| 479 | Drop code-prefixed markers: `BearerTokenTest.kt:87,107` (S-4), `DigestChallengeHandlerTest.kt:201,225,245` (S-5), `:283,299,324` (S-3), `RequestDxTest.kt:21,77,111` (T5–T7) — all ✔ via the issue's own `git grep` | test files | Ported tests must not carry `RedirectStepTest:786 R-4`, `RetryStepTest:680 C-6`, `:735 R-1`, `ClientIdentityStepTest:189 A-6`, `RetryRecoveryTest:403 C-3`, `:479 P-1`; main-source `DefaultAsyncInstrumentationStep.kt:165 B4:` goes with the file. New false positive at a204323: `JdkHttpTransportTest.kt:706 (S3 presigned…` (AWS S3, not a marker) | **(a)** (Digest rows depend on #464) |
| 374 | `withMdc` = `val previous = capture(); restore(); try { block() } finally { previous.restore() }`; `snapshot` private, drop `@PublishedApi` (✔ `MdcSnapshot.kt:29`; `getSnapshot` in `sdk-core.api:2101`) | `instrumentation/MdcSnapshot.kt` | After the PR its users are gone (Netty/Reactor rewritten, `MdcAwareExecutor` deleted, `DefaultAsyncInstrumentationStep` deleted). Its natural successor is the built-in MDC `ContextPropagator` (D§7.4: "saving and restoring the previous state rather than setting and clearing it" — exactly #374's fix). | **(a)** — implement the MDC propagator on it and make it internal (ABI leak gone), or apply #374 if it stays public. |
| 442 | `.code(Status.CREATED.code)`; delete `HTTP_CREATED` (✔ `ExampleApp.kt:61-62`, used `:211`) | `sdk-example/ExampleApp.kt` (rewritten by #541) | Folds into the rewrite | **(a)** |

---

## 3. Section 4 — folds into rewritten code (10)

### 3.1 #405 — one Retry-After parser (fold into the Retry slot; in a single PR it is *moved*, not copied)

Sites ✔: `RetryAfterParser.kt:70-91` six private string constants (`HEADER_RETRY_AFTER`, `HEADER_RETRY_AFTER_MS`,
`HEADER_X_MS_RETRY_AFTER_MS`, `HEADER_X_RATELIMIT_RESET`, `KEY_RETRY_AFTER`, `KEY_X_RATELIMIT_RESET`);
`parse(headers, now):146-164` hand-unrolled; `parseHeaderValue(name, value, now):187-205` dispatch table;
identical loops `DefaultRetryStep.retryAfterFromHeaders:390-397`, `DefaultAsyncRetryStep:450-457`.
`HttpHeaderName.RETRY_AFTER:162`, `RETRY_AFTER_MS:203`, `X_MS_RETRY_AFTER_MS:205` exist.

Fact the issue does not state: **the two entry points use different default header lists.** `parse()` (only
caller `RetryRecovery.kt:260`) scans 4 headers incl. `X-RateLimit-Reset`; the stage default
`HttpRetryOptions.DEFAULT_RETRY_AFTER_HEADERS` (`:184-189`) has 3 and excludes it. RETRY-21 documents both.
After the recovery layer goes, `parse(headers, now)` has no caller.

Proposed shape (internal; nothing outside the Retry slot needs it once `delay` functions receive the parsed hint):

```kotlin
internal object RetryAfter {
    internal val MAX_PACING_DELAY: Duration = Duration.ofDays(365)                // #412: defined once
    internal val X_RATELIMIT_RESET: HttpHeaderName = HttpHeaderName.fromString("X-RateLimit-Reset")
    /** First header in [names] that parses; null if none. Result always in [0, MAX_PACING_DELAY]. */
    internal fun parse(headers: Headers, names: List<HttpHeaderName>, now: Instant): Duration? =
        names.firstNotNullOfOrNull { n -> headers.get(n)?.let { parseValue(n, it, now) } }
    internal fun parseValue(name: HttpHeaderName, raw: String, now: Instant): Duration? {
        val v = raw.trim().ifEmpty { return null }
        val d = when (name) {                       // HttpHeaderName.equals is case-insensitive
            HttpHeaderName.RETRY_AFTER -> parseNumericSeconds(v) ?: parseHttpDate(v, now)
            X_RATELIMIT_RESET -> parseEpochWithJitter(v, now)
            else -> parseMillis(v)                  // retry-after-ms, x-ms-retry-after-ms, caller-added names
        } ?: return null
        return d.coerceAtMost(MAX_PACING_DELAY)     // single exit clamp: fixes #266 and jitter overshoot
    }
}
```

- The single-exit clamp fixes **#266** (`parseMillis` at `:235-239` has no clamp: `retry-after-ms: 9223372036855`
  → `toNanos()` overflow async / ~292-year sleep sync) and a defect found here: `parseUnixEpochWithJitter`
  clamps the delta to 365 d **before** multiplying by up to 1.2, so it can return ~438 days (violates
  RETRY-18). Probe to add: `parseValue(X_RATELIMIT_RESET, "${Long.MAX_VALUE/2}", now) <= 365d`.
- Default list: keep today's 3-header stage default (no behaviour change for stage users). Adding
  `X-RateLimit-Reset` by default would also need **#322** (delta-seconds read as a 1970 epoch → immediate
  retry) fixed. **#314** (RFC 850 / asctime dates, RFC 9110 §5.6.7 MUST) lands in `parseHttpDate` here too.
- Retry options' function-valued `delay` should receive the parsed hint (e.g. a `RetryContext.retryAfter`)
  so no public parser is needed; `RetryAfterParser` public object (in `sdk-core.api`) is then removed — an
  intentional `apiDump`.
- **Verdict (a).** Subsumed by the Retry slot port; the issue's `protected open` retention is moot (hooks
  replaced by functions, D§8).

### 3.2 #412 — Duration clamps, 365-day ceiling once

Sites ✔: `BackoffCalculator.kt:41 MAX_HINT`, `:77`, `clampHint:90-95`, `clampToDeadline:156-165`;
`RetryAfterParser.kt:109 MAX_DELAY`, `parseHttpDate:257-263` (`if (!parsed.isAfter(now)) return ZERO` at
`:262`), `safeDurationBetween:328-338`.

- `MAX_PACING_DELAY` defined once (above); `safeDurationBetween` → `Duration.between(now, t).coerceIn(ZERO, MAX_PACING_DELAY)`;
  drop the `isAfter` early return. `clampHint` disappears (the parser already clamps).
- **`clampToDeadline` is moot, not simplified:** the deadline moves to the Retry slot via `call.remaining()`
  and D§7.4 says "Retry never waits past the deadline or its `maxWait`; if `Retry-After` exceeds either, it
  returns the response instead of waiting" — give up, not clamp. `computeDelay` drops its `totalTimeout`/
  `elapsed` parameters (they come from `RetrySettings`, which folds away). Spec RETRY-20 ("the hint MUST
  still be clamped against it") and RETRY-27 must be amended (#338 row 1; #316's complaint is resolved
  in the design's direction).
- User `delay` function output must also be clamped to `MAX_PACING_DELAY` before `toNanos`/scheduling
  (#284's `ChronoUnit.FOREVER.duration` → `ArithmeticException` case).
- **Verdict (a).**

### 3.3 Other folds

| # | Fold into | Sites | Precise change in the rewritten code | Verdict |
|---|---|---|---|---|
| 341 | Logging slot (#537) | moved: the 4 call sites are now 2, `InstrumentationEmitter.kt:80,111` (`.bounded(...)`); ✔ `LoggableRequestBody.bounded:139`, `LoggableResponseBody.bounded:373`, `snapshot(maxBytes)` ×2 (`:129`, `:171`) | If the record-as-read observer replaces `LoggableResponseBody` (#448), its half is deleted; `LoggableRequestBody` survives only for non-replayable request bodies (tee) — call its ctor directly, drop the `internal companion`. Update `docs/http-body-logging-and-concurrency.md` refs | **(a)** |
| 343 | #537 | ✔ `LoggableResponseBody.kt` two `catch (_: Throwable)` close blocks (`:323-325`, `:356`), `capturedSource` alias `:261`, `asIOException:331` (used `:139`), `@Volatile` fields (6 at `:90-115`) | Moot if the class is replaced; otherwise apply as written | **(a)** |
| 379 | SetDate plugin (#538) | ✔ `SetDateStep.kt:58 formatNow`, `:73-74 FALLBACK_FORMATTER` | Plugin body: `request.newBuilder().setHeader(DATE.caseSensitiveName, DateTimeRfc1123.format(call clock.now()))` — no fallback; clock is the pipeline clock (D§6.1 `clock(...)`) | **(a)** |
| 394 | JDK `execute(request, call)` (#529) | ✔ `JdkHttpTransport.kt:148/157/167/170` catch chain | New order: `InterruptedException` → restore flag + `InterruptedIOException`; then **check `call` flags first** (cancelled → cancellation exception, deadline → `DeadlineExceededException`, never retryable; D§7.4) ; else `mapTransportFailure(e)` with the interrupt carve-out. Caveat to probe: not exactly "every input maps to the same output" — `mapTransportFailure` uses `messageOf()` (`TransportFailures.kt`), which unwraps the message of an `IOException(UncheckedIOException)`; sync today uses `e.message`. Benign (aligns sync with async) but a message change | **(a)** |
| 401 | JDK `executeAsync` (#529) | ✔ `AsyncResponseBridge.kt:34-36 mapError: (Throwable) -> Throwable = { it }`, sole caller passes `::mapTransportFailure` (`JdkHttpTransport.kt:228`) | Drop the identity default, but the bridge now needs `call` to classify cancel/deadline (Conflict C15): `bridgeAsyncResponse(inFlight, call, adapt)` calling `classifyFailure(error, call)` directly. Also #243 (JDK 11–15 cancel does not stop the exchange; only cancel the native future on JDK 16+) and #396 (shared `closeQuietly`) touch the same file | **(a)** |
| 406 | `AsyncPaginator` over `Sender` (#539) | ✔ pairs at `AsyncPaginator.kt:158/175`, `190/199`, `216/226` | Collapse to one method each with `executor: Executor? = null` — but **null cannot mean "run inline"** as #406 proposes: `sendAsync` needs an executor (pipeline default, else fail fast, SEAM-18 kept, D§6.1). Make the paginator's executor the send executor too (Conflict C14). `@JvmOverloads` + `apiDump` | **(a)** |
| 414 | #539 | ✔ `closeStagedPageQuietly:312-322` (dup of #420 item 1), `if (!result.isDone)` `:446`, `PageWalker.kt:32-34 init { requirePositiveMaxPages }` | Apply as written while rewriting the walk over `sendAsync`. Fix **#237** in the same rewrite: `collectAllAsync`'s `thenApply` future must propagate cancel to the walk (`out.whenComplete { … result.cancel(true) }`) | **(a)** |
| 424 | Push-based SSE parser (#549) | ✔ `ServerSentEventReader.kt:238 ByteArrayBuilder`, `:165`, lazy `data` list `:114`, `peek.exhausted()` `:174` | A push parser (`feed(chunk)`) has no `source`/`peek`: the `peek` simplification disappears; line accumulation across chunks uses `ByteArrayOutputStream` (issue's choice; note its `synchronized` — never blocks inside) or a growable array; CR handled with a `pendingCr` flag, which also fixes **#258** (CR-only endings one event late — the blocking `exhausted()` after CR at `:173-174`). Optional strict-WHATWG EOF mode for **#305** | **(a)** |

---

## 4. Bugs the redesign claims to resolve or make moot

Verdict for all eight: **(a)** — the PR closes each, provided the conditions in the "Genuinely resolved?"
column are built in (#228: G2 in the PR, G3 tracked separately; #324: subscribeOn + per-subscription call;
#222/#247: guard and cancel-on-resume stated in the Retry/engine work).

| # | Still present at a204323? | Design mechanism | Genuinely resolved? | Test that proves it |
|---|---|---|---|---|
| 228 (critical) | ✔ hop built from `response.request` (`DefaultRedirectStep.kt:200`), only `AUTHORIZATION`/`COOKIE`/`PROXY_AUTHORIZATION` removed (`:278-284`); `AuthStep.kt:80-83` strips only the marker | Secret check after Auth, before Logging, strips every registered secret from requests to untrusted origins; trusted = origin of the request passed to `send()` + `trustOrigin` (D§7.5) | **Yes for the header case, with three conditions:** (1) the API-key `Authenticator` must declare its custom header in `secretHeaders` — the default is `setOf("Authorization")` (D§6.2); (2) **query-located API keys (#460/#536 add `ApiKeyLocation.QUERY`) are not headers, so the header-only secret check cannot strip them** — Auth must skip authenticators on untrusted origins (gap G2); (3) **transport-native redirects bypass both slots**: `OkHttpTransport.create(OkHttpClient())` uses the BYO client "verbatim — the SDK does not override `followRedirects`" (`OkHttpTransport.kt:373`), and OkHttp's default is `followRedirects=true`; the builder's `followRedirects(true)` does the same (gap G3; OkHttp strips only `Authorization` on a host change — from OkHttp source, not reproduced here) | `mockwebserver3` A + B: A returns `302 Location: B`; pipeline = Redirect + Auth(ApiKey header `X-Api-Key`); assert `B.takeRequest().headers["X-Api-Key"] == null` for 301/302/303/307/308, sync **and** `sendAsync`; same with query location (assert B's `requestUrl` lacks the key); third-party ATTEMPT handler + `secretHeader("X-Api-Key")`; negative: `trustOrigin(B)` keeps it. Fold #514's carrier×path×target table here. |
| 324 | ✔ `Reactor.kt:116 toFlux` and `:140 readServerSentEventsAsFlux` use `Flux.generate`, no guard, no scheduler | Reactor adapter rewritten: pull-based `Flux.generate`, dispose aborts the call, default executor `boundedElastic()` (D§10.1) | **Only if** the adapter also (a) moves the blocking reads off the requesting thread (`subscribeOn`/`publishOn` the executor's scheduler — `generate` alone still reads on whatever thread calls `request(n)`) and (b) makes each subscription own its own call (`Flux.defer` → new `sendAsync` per subscriber) or rejects a 2nd subscriber with `IllegalStateException`. D§10.1 states neither explicitly | `mockwebserver3` `text/event-stream`; `StepVerifier` subscribing twice → second gets its own request (server `requestCount == 2`) or `IllegalStateException`; request from `Schedulers.parallel()` and assert the generator thread name is a `boundedElastic` one; `.retry()` after a mid-event server disconnect yields no corrupted event. |
| 218 | ✔ no `AsyncRedirectStep` | One Redirect slot serves every runtime (D§7.2), on by default | **Yes (moot)** — but it reverses PIPE-32/REDIR-25 ("async MUST NOT follow redirects"): amend spec | `sendAsync` via JDK transport, A `302 → B` → future completes with B's 200; credential stripped cross-origin. |
| 220 | ✔ `AsyncAuthStep.handleChallenge:110-111` closes + re-drives with no `isReplayable` | Single Auth slot; "single challenge replay gated by body replayability" (#536) | **Yes (moot)** | `sendAsync`, one-shot body, server 401 + `WWW-Authenticate`, `onChallenge` returns a replacement → future completes with the 401, body still readable (not closed), server `requestCount == 1`. |
| 222 | ✔ `DefaultRetryStep.kt:247 suppressed?.forEach(exception::addSuppressed)` | One Retry slot | **Moot by deletion; resolved only if the port keeps the skip-self guard** (`DefaultAsyncRetryStep.kt:342` form). #508 (open) proposes a build rule against `::addSuppressed` refs | Transport throwing the **same** `IOException` instance every attempt → `send` and `sendAsync` surface that instance, no `IllegalArgumentException`, `suppressed` excludes itself. |
| 223 | ✔ `RetryRecovery.kt:180/192` overwrite `lastError`, no `addSuppressed` | Recovery layer deleted | **Yes (moot)**; RETRY-34 holds in the Retry slot | Distinct instance per attempt → final exception's `suppressed == [e1, e2]`; success after failures → no trail. |
| 235 (high) | ✔ `AsyncThrowOnHttpErrorStep.kt:58 thenApply`, `AsyncAuthStep.kt:74-75 thenCompose`, `DefaultAsyncInstrumentationStep.kt:112 handle`, `AsyncResponseHandlers.kt:49` | Engine has no `thenApply` step chain; "any external completion of the returned future aborts the call" + `onAbort` native abort + interrupt (D§7.4); abnormal exit closes every held response (D§7.3); late responses from cancelled work closed (#531) | **Yes** | `mockwebserver3` with delayed headers; pipeline ThrowOnHttpError + Auth + Logging; `sendAsync` then `cancel(true)` **and** `cancel(false)`; assert the OkHttp `Call` is cancelled / JDK exchange cancelled (server sees the socket closed), a late response is closed (tracking body or `LeakDetector`), and a fake tracer's span is ended. |
| 247 | ✔ `DefaultAsyncRetryStep.kt:117` `result` has no cancel hook; `scheduleNext:354-373` never cancels `Futures.delay` | Cancellation "resumes suspended points with cancellation"; backoff suspends on the configured scheduler (D§7.4) | **Yes, if** the suspended wait cancels its `ScheduledFuture` on resume-with-cancellation (state it in #528/#535). Note with D§7.4 a 1-day `Retry-After` beyond `maxWait` returns immediately anyway | 429 + `Retry-After: 60`, `maxWait ≥ 60s`, scheduler = `ScheduledThreadPoolExecutor` with `setRemoveOnCancelPolicy(true)`; cancel → `scheduler.queue.isEmpty()` and server `requestCount == 1`. |

---

## 5. Conflicts and gaps

Conflicts between an issue's proposal and the approved design (design wins, D§"Status: approved"), or
between issues.

| ID | Between | Quote A | Quote B | Resolution for the PR |
|---|---|---|---|---|
| C1 | #445 / spec RETRY-20 vs D§7.4 | #445: "clamp server hints to the remaining time"; RETRY-20: "where a total-timeout deadline applies the hint MUST still be clamped against it" | D§7.4: "if `Retry-After` exceeds either, it returns the response instead of waiting" | Follow the design; amend RETRY-20/27; close #236/#316 on that basis. |
| C2 | #467 vs #445 vs D§6.1 field names | #467: `attemptTimeout`, `deadline`, `maxAttempts`; #445: `callTimeout`, `attemptTimeout` | D§6.1: `timeout` (whole call), `attemptTimeout`, `maxRetries` ("name kept") | Design names. `timeout` changes meaning (per attempt → whole call), D§15 lists it as user-visible. |
| C3 | #467 comment (2026-12-14) vs design | "the pipeline's default `attemptTimeout` and `deadline` can be resolved from a `Configuration` … Acceptance: a test resolves both defaults from a hermetic `Configuration`" | D§6.1 has only `defaults(options: RequestOptions)` | **Gap G1**: add a `RequestOptions` factory from `Configuration` with caller-named keys, or leave #467 open for it (closed #150 put it in #467). |
| C4 | #446 vs D§5.1/§6.2 | #446: `Position { PER_CALL, PER_HOP, PER_ATTEMPT, PER_ATTEMPT_AUTHENTICATED }`, `redirect(policy)` setters | D: `Position { CALL, ATTEMPT }`, "There is no position after Auth"; signers are last `Authenticator` | Design. `PER_HOP` (between Redirect and Retry) has no equivalent; say so when closing #446. |
| C5 | #447 vs D§6.1 | `asHttpClient()`, builder `from(pipeline)` | `asTransport()`, `newBuilder()` derives | Naming only. |
| C6 | #459 vs D§10.1 | "Deletes: `sdk-async-netty`, `sdk-async-virtualthreads` …" | D§10.1 keeps `sdk-async-netty` ("Netty `Future` over `sendAsync`") | Netty kept; #459 is partly adopted, not settled. |
| C7 | #460 vs D§6.2 | `authenticateAsync(...): CompletableFuture<Request>` "default: completed(authenticate)"; `onUnauthorized` | `authenticateAsync(...): CompletionStage<Request>? = null` ("non-null only if it never blocks"); `onChallenge(rejected, response, call, scopes)` | Design (null = blocking, so the engine knows to hold a thread). |
| C8 | #463 vs D§7.4 | `ClientCredentialsTokenCredential(tokenUrl, …, transport: HttpClient, serde)` | "plugins never capture a sender in `install()`"; shared fetches "run detached through `call.sideSender`" | Token-credential SPI must take the sender per fetch (e.g. in `TokenRequest`), not in its constructor; client-credentials stays out of core (closed #32: "OAuth token-exchange specifics out of sdk-core"). |
| C9 | #448 vs D§7.3 | "What this deletes: the read-ahead logic" | "A bounded read-ahead preview is opt-in at BODY level and only for bodies of known, bounded size" | Design keeps opt-in read-ahead; #448 is not adopted "all of it" as #552 says. |
| C10 | D§7.3 "requests are not wrapped" vs Logging of non-replayable request bodies (#453, #254) | D§7.3: "requests are not wrapped, so the `FileRequestBody` fast path survives" | #453: "Only non-replayable bodies need the copying wrapper" | Logging slot tees **only** non-replayable request bodies; replayable ones previewed from the start. Fixes #254 (`LoggableRequestBody.toReplayable()` disconnects capture) by construction. |
| C11 | D§5.1 vs D§7.5 (internal) | §5.1: secret check "strips secrets bound for untrusted origins **or plaintext URLs**" | §7.5: "Plaintext is unchanged from today … the secret check only handles untrusted origins" | Follow §7.5 (the decision log says "plaintext handling unchanged"); fix §5.1 wording in the committed design/spec. |
| C12 | Closed #44 vs D§8 Retry | #44 (completed): opt-in per-attempt retry-count header, implemented only as `RetrySettings.attemptHeaderName` | Retry option list (D§8) has no attempt header | Port it as a Retry option or record dropping it in the PR body (CLAUDE.md "decision recorded"). Same check for closed #42 `ServerOverrideRetryPredicate` (`http/pipeline/steps/ServerOverrideRetryPredicate.kt`) → must survive as a `retryIf`. |
| C13 | #396 / #374 vs #469 | #396: make `closeQuietly` public; #374 keeps `withMdc` public inline | #469: cross-module helpers "are public with a compatibility promise" → internal tier | Without #469's tier, prefer keeping helpers internal where possible (`MdcSnapshot` can go internal after the PR). |
| C14 | #406 vs D§6.1 / SEAM-18 | "an explicit `null` executor now means 'run inline'" | "Async needs an executor … with neither it fails fast" | Null = pipeline default executor, else `IllegalStateException`. |
| C15 | #401 vs #529 | "drop the parameter … call `mapTransportFailure(error)` directly" | #529: "Classify cancellation and deadline aborts by `Call` flags **before** mapping" | Bridge takes `call`; no test-only identity default. |
| C16 | #346 vs D§6.2 | "Drop the `maxBytes` parameter" of `bufferErrorBody` | "Response helpers stay on `Response`: `buffered(maxBytes)` … `peek(maxBytes)`" — **neither exists at a204323** (no `fun buffered`/`fun peek` in `sdk-core/src/main`) | They are new API, not "staying"; if `buffered(maxBytes)` reuses `bufferErrorBody`, keep its parameter. |
| C17 | #405 default list vs RETRY-21 | `parse()` scans 4 headers incl. `X-RateLimit-Reset` | stage default 3 headers | One default list after the recovery layer goes; keep 3 (see §3.1). |
| C18 | Closed #9 vs AUTH-28 slot enforcement | #9 fix (`AuthStep.kt:76-78`): cross-origin marker "Deliberately evaluated before the HTTPS guard … an intentionally allowed downgrade hop is forwarded instead of hard-failing" | #536: "HTTPS rule (AUTH-28) and trusted origins enforced by the slot for every authenticator" | Auth must **skip** (not throw) on untrusted origins and throw on `http` only for trusted origins; otherwise #9 regresses. Same rule closes G2. |
| C19 | Closed #17 vs D§8 Retry wording | #17: body-less POST is **not** retried; code `isRetrySafe` = `body ?: return method in IDEMPOTENT_METHODS; return body.isReplayable()` (`RetryPolicySupport.kt:67-69`) | D§8: "retry-safety by method or by replayable body, and a request carrying the configured idempotency header counts as idempotent" | Preserve today's rule exactly; the idempotency header only widens the body-less non-idempotent case. A literal "method OR replayable" would retry a GET with a one-shot body. |
| C20 | Closed #63 vs #460 | #63 (completed): "Generate per-operation auth descriptors with a precedence ladder … core stays scheme-agnostic" | #460 deletes that ladder for `SecurityRequirement` | Reversal of a recorded decision: if the PR deletes the descriptor types, say so and why in the PR body. |

### Gaps the PR must close or state (not in the design, found while verifying)

- **G1** Configuration-sourced timeout defaults (#467 comment; closed #150) — absent from D§6.1.
- **G2** Secret check is header-only; API key in **query** (and any non-header carrier a third-party
  authenticator writes) is not stripped. Rule: Auth applies authenticators only on trusted origins.
- **G3** Transport-native redirect following bypasses Redirect slot + secret check: OkHttp BYO default
  `followRedirects=true` (`OkHttpTransport.kt:373` "used verbatim"), and both builders' `followRedirects(true)`
  (OkHttp `:475`, JDK `:479`). The option existed to compensate for the missing async redirect (#471, #218),
  which the design removes. Only #159 item 2 ("Correctness-critical flags under BYO … can silently re-enable
  both, causing double redirect/retry handling") touches it, and not as a credential leak. Proposal: drop the
  builder option and apply #159's "derive-and-enforce" (`client.newBuilder().followRedirects(false)
  .followSslRedirects(false).retryOnConnectionFailure(false)`) in `create()`, which also covers #274's sibling.
- **G4** D§12's delete list omits the auth descriptor family, `KeyCredential`(`AuthStep`), `BearerTokenProvider`,
  `ChallengeHandler` family — each is "replaced" by D§6.2/§8 but its fate is undecided.
- **G5** #268: with paginators on `Sender`, each next page is a fresh `send()`, so its (possibly foreign)
  origin becomes **trusted** (D§7.5 "the origin of the request passed to `send()`") and Auth stamps it.
  The redesign does not fix #268 and #539 must: pass the first page's origin as trusted for the walk, or
  end the walk on a cross-origin / non-http(s) `rel="next"`.
- **G6** Built-in MDC propagator vs absent SLF4J (#473/#232) — see §1.3.
- **G7** `Response.buffered/peek` described as existing (C16).

---

## 6. Tracker sweep

**Run:** 2026-12-16T11:00Z. `gh issue list --search` fails in this environment (GitHub GraphQL returns 403),
so the equivalent REST search was used — re-run either form before the build:

```bash
for t in pipeline plugin HttpPipeline AsyncHttpClient RetryRecovery ContextStore Stage interceptor redirect retry \
         auth Authenticator MDC Monitor event metrics paginator SSE virtual adapter transport RequestOptions \
         timeout deadline secret; do
  gh api -X GET search/issues -f q="repo:dexpace/java-sdk is:issue $t" -f per_page=100 --paginate \
    --jq '.items[] | "\(.number)\t\(.state)\t\(.title)"'
done | sort -n -u
```

Union: 356 issues (263 open, 93 closed). "Mentioned" = any `#N` in #552's body, #524's body, or the design
doc (108 numbers); sub-issues #525–#549 mention none beyond those. **184 open issues matched a term and are
mentioned by neither.** Extra searches: `followRedirects`, `BYO` — G3 is tracked only as "double redirect handling" in #159 item 2, not as a credential bypass.

### 6.1 Open, unmentioned, touching redesigned mechanisms — how the single PR should treat each

**Moot by deletion — close with the PR, linking the deletion:**

| # | Title (short) | Why moot |
|---|---|---|
| 219 | Strip the cross-origin redirect marker at the terminal dispatch boundary | `CrossOriginRedirectMarker` deleted (D§7.5) |
| 225 | Recovery-chain example + two-layer selection guidance | recovery layer deleted |
| 234 | `asAsyncCoroutines`: one failure cancels caller's scope | function deleted (#540) |
| 238, 265, 316, 317, 318, 487 | `RetryRecovery` bugs (skips request chain; skips responseSteps; budget/`Retry-After` shortening; scheduler rejection; raw IOException; scheduler thread CCL) | `RetryRecovery` + hidden scheduler deleted |
| 320 | `RequestRecoveryChain` keeps mutable list | deleted |
| 252, 259 | `asBlocking()` leak; `interruptibleFuture`/`toAsync` clear interrupt flag | bridges deleted (`interruptibleFuture` callers: `AsyncHttpClient.kt`, `AsyncPipelineBridges.kt`, `Coroutines.kt` — all deleted/rewritten) |
| 279 | OkHttp `onFailure` misreports body-write failures | OkHttp async path deleted |
| 281 | `HttpPipeline.steps` write-through | no step list in the new pipeline (`describe()` only) |
| 285 | `DefaultAsyncInstrumentationStep` turns `Error`s into failed futures | file deleted — **but** state the engine's `Error` rule for `sendAsync` (#528) |
| 325 | Virtual-thread adapter KDoc / close hang | module deleted |
| 488 | `ContextStoreTest` unsynchronized list | test deleted |
| 292, 356, 360 | `AuthDescriptor`/`AuthRequirement` mutable collections; `AuthDescriptorResolver`; `AuthResolutionException` message | moot **only if** G4 deletes the descriptor family |
| 294 | `BearerTokenProvider.fetchAsync` loses interrupt flag | moot only if the provider is replaced (#463) |

**Resolved by a design mechanism — the PR includes the proving test, then closes:**

| # | Title (short) | Mechanism | Test |
|---|---|---|---|
| 236 (high) | `Retry-After` not bounded by `maxDelay` | `maxWait` + deadline; returns response (D§7.4) | 503 `Retry-After: 3600`, `maxWait=10s` → response returned at once, `requestCount==1` |
| 244 | Challenge hook sends Basic/Digest cross-origin or over http | Auth slot enforces HTTPS + trusted origin for every authenticator incl. `onChallenge` replays; secret check after it | redirect to foreign origin returning 401 Basic → no `Authorization` reaches it |
| 248 | Retry decides interrupt-vs-timeout by type, force-sets flag | Classify by `Call` flags first (#529/#535) | OkHttp call-timeout `InterruptedIOException` on an un-cancelled call is retried and leaves the flag clear |
| 276 | OkHttp async 5-per-host limit | OkHttp implements only `execute` (D§7.2, §15) | none needed beyond D§15 doc note |
| 282 | Throwing redirect predicate leaks the 3xx | abnormal exit closes every held response (D§7.3) | predicate throws → 3xx body closed |
| 27 | Per-call options channel on the request context | `RequestOptions` attributes + `Call` | covered by #527 tests |
| 107 | Sync instrumentation drains unknown-length bodies (TTFB stall) | record-as-read; no read-ahead for unknown length / `text/event-stream` (D§7.3) | SSE response at BODY level returns before first event bytes |
| 270, 271 | Netty bridge / coroutine + Mono facades drop late `Response` | adapter contract "closes a response that arrives after cancellation" (D§10.1) | cancel/complete race test per adapter |

**Must be fixed inside the rewritten code (fold; not fixed by the design alone):**

| # | Title (short) | Fold into |
|---|---|---|
| 239 (high) | Bearer 401 ignores a Bearer challenge in a second `WWW-Authenticate` header | Bearer authenticator `onChallenge`: parse every `WWW-Authenticate` value |
| 245 | Redirects to `ftp:`/`file:`/`jar:` followed | Redirect plugin: only `http`/`https` targets |
| 249 | Stage retry ignores `Retryable` (RETRY-2 vs XCUT-6) | Retry default exception predicate; #338 row 2 |
| 255 | Failed error-body read hides the HTTP error | ThrowOnHttpError plugin / `bufferErrorBody` |
| 262, 312 | Spans lack status/error; post-processing failures leak span + response, double metrics | Logging slot |
| 254, 257, 108 | Request capture lost on `toReplayable`; lock held during blocking reads; true body size + truncation flag | Logging slot body observers (C10) |
| 266, 314, 322 | `retry-after-ms` unclamped; obsolete date formats; `X-RateLimit-Reset` delta-seconds | shared parser (§3.1) |
| 283, 284 | Zero-delay retry ignores interrupt; leak + lost trail when logging/sleep/predicate throws | Retry slot (check `Call` each iteration; clamp user delay) |
| 237 (high), 268 | `collectAllAsync` cancel; Link-header follows cross-origin with `Authorization` | `AsyncPaginator`/`Paginator` on `Sender` (#539; G5) |
| 243 (high), 275, 221 | JDK 11–15 cancel; OkHttp per-call timeout capped by read timeout; JDK body reads unbounded | Transport SPI v2: time-to-headers via `call.remaining()`; OkHttp's `Call.timeout()` spans the body, so it cannot express "until headers" alone — needs another mechanism; #221 conflicts with D§7.4 "body reads are governed by the transport's own idle timeouts" (the JDK client has none) → leave #221 open with that decision |
| 274 | OkHttp re-sends a 503 `Retry-After: 0` itself | Transport v2 (duplicate retries outside the Retry slot, D goal 2) or document |
| 258, 305 | SSE CR-only endings late; EOF / last-event-id vs WHATWG | push parser (§3.3 #424) |
| 397 | Stale JDK transport KDoc (cancel propagation) | #529 rewrite |
| 331, 332, 333, 334, 335, 484, 514 | Missing tests (stage pipeline, recovery, instrumentation, adapters, transport clauses, redacted `url.full`, credential carrier × re-aiming path) | carry each scenario into the new suites; #514's table is the #228/G2/G5 test |
| 338, 408, 496 | Spec contradictions (RETRY-27/20, RETRY-2/XCUT-6, PIPE-40/REDIR-6, §8.3); stale retry docs; SEAM-17 pointer | spec rewrite (#548) — resolve each in the sections the PR rewrites |
| 505 | R8 guard passes with 58/60 keep rules deleted | #541 — new plugin-SPI keep rules are equally unverified without it |
| 508, 512 | forbid `::addSuppressed` refs; forbid `synchronized`/default `lazy` | new code must comply (D§7.4 "never `synchronized`"); rules themselves not required |

**Overlapping design proposals (decide or note; not required by the PR):** #450 (ownership in types vs
D§7.3 runtime rules), #465 (one typed `EventStream`; overlaps #549/#540 `Sender.events`), #466
(per-operation metadata → `RequestOptions.security`/`operationName`), #41 (per-phase timeouts stay on
builders, per closed #150), #159 (transport-config surface; its item 2 is G3 — **decide in the PR**), #212 (decompression plugin; Logging sees OkHttp-decoded
bodies, #482 item 1), #213 (OTel → Monitor subscribers), #214 (OAuth2 → token-credential module), #215
(challenge-driving auth → `Authenticator.onChallenge`, Digest undecided), #216 (rate limiter → plugin with
`call.awaitUntil`), #217 (progress → body observers), #264 (Java can't implement `InstrumentationContext`),
#482 (cross-transport divergences; feeds the conformance tests).

**Unaffected (matched a term only incidentally; build, docs, serde, I/O, codegen, Digest, models) — leave:**
55, 66, 69, 164, 165, 166, 224, 230, 232, 233, 242, 251, 253, 256, 260, 263 (metrics leave core —
moot only if `Meter` leaves too), 267, 273, 277, 278, 280, 286, 287, 288, 289, 290, 293, 295, 302, 303, 304,
306, 307, 308, 309, 311, 313, 319, 321, 323, 326, 327, 328, 329, 330, 336, 349, 350, 351, 352, 354, 355, 357,
358, 359, 363, 368, 372, 376, 390, 391, 392, 393, 398, 399, 400, 417, 418, 421, 422, 423, 426, 436, 437, 451,
452, 454, 476, 477, 478, 480, 481, 485, 489, 491, 492, 494, 495, 497, 498, 499, 500, 501, 502, 503, 504, 506,
510, 511, 513, 515, 516, 518, 522, 523. Watch: #230/#313/#515 (`UrlRedactor` leaks) — D§9 promises event
payloads use "existing `UrlRedactor`", so its open high-severity leak (#230) carries into events.

### 6.2 Closed issues recording decisions the design must follow

| # | Decision | Bearing on the PR |
|---|---|---|
| 9 | Cross-origin non-HTTPS hop is forwarded without credentials, not failed (marker before HTTPS guard) | C18: Auth skips on untrusted origins |
| 17 | Body-less POST is not retried | C19 |
| 23 | `HttpExceptionFactory.fromResponse` wired into the error path | ThrowOnHttpError plugin keeps it |
| 31, 32, 33 | Async retry step; async bearer with background (refresh-ahead) refresh, OAuth specifics **out of core**; evict + single replay on 401, works for non-idempotent methods | Bearer authenticator: refresh-ahead single-flight, evict on 401; #463 client-credentials in a module |
| 37 | `Retryable` interface hoisted | #249 resolution |
| 38 | One backoff implementation; one retryable-status stance (408) | Retry slot keeps `RetryUtils` set only |
| 42 | `ServerOverrideRetryPredicate` (X-Should-Retry), opt-in | must survive (C12) |
| 44 | Opt-in per-attempt retry-count header | only in recovery layer → port or drop explicitly (C12) |
| 47 | Credentials redact secrets in `toString()` | new authenticators/token types must too |
| 63 | Per-operation auth descriptors + precedence ladder | reversal if deleted (C20) |
| 77 | Ordered stages over nested decorators (documented in `pipelines.md`) | superseded; rewrite that section (#548) |
| 122 | JDK/OkHttp `executeAsync` catch `Exception` (not `Error`) and route through the future | JDK `executeAsync` survives — keep |
| 150 | Per-phase timeouts stay on transport builders; Configuration-sourced default belongs in #467 | G1 |
| 364, 377, 378, 380–389, 395, 403, 407, 410, 411, 415, 416, 430, 434, 441, 483 | Closed as moot by the redesign (#552 §3) | nothing further |

---

## 7. Open pull requests

`gh api 'repos/dexpace/java-sdk/pulls?state=open&per_page=100'` → **0 open PRs** (2026-12-16). Most recent
merged: #551 (skills, 2026-12-15), #550 (design doc, 2026-12-14). No conflicting PR. (44 remote branches
exist, mostly merged-era feature branches; none is an open PR.)
