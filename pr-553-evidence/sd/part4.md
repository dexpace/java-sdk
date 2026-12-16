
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

Measured at `a204323`: 59 comment lines in 26 surviving source files name a deleted or ported type
(`git grep -nwE '<names>' -- 'sdk-*/src/main'`, comments only); docs and process files: `docs/openai-java-deep-dive.md`
473 mentions, `docs/pipelines.md` 201, `docs/architecture.md` 85, `docs/http.md` 72, `docs/implementation-plan.md` 51,
`README.md` 50, `docs/refs-comparison.md` 42, `AUDIT.md` 25, `docs/product-spec.md` 22 (`ContextStore`), `CLAUDE.md` 20,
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
redesigned concept: 399 rows, of which, after resolving the 17 contradictions as §4 decides, keep 168, amend 145, delete
86. The spec ledger is the source of these counts and states the command that derives them from it.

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
PLUG, CALL, TRUST, EVT), C (rows, and the derived count), and a new "Retired requirements" appendix. #338's rows in these
sections are decided as SD-89 says; its other rows stay open.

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

A JUnit 5 abstract class a plugin's test suite subclasses, providing the plugin and a scripted scenario; every case
runs on each path the subclass enables: blocking, executor, virtual thread (`testOnJdk21`), and in the adapter modules
coroutine, Reactor and Netty. Cases: installs and builds alone and with every built-in; replacing by id keeps position;
derived pipeline shares state and re-runs `install()`; concurrent calls (64 threads) leave no cross-call state;
cancellation mid-hook, mid-interceptor, mid-wait; re-send through `proceed` twice; context visible in every handler on
an executor thread; no thread created by the plugin (thread count before and after); every response closed (tracking
bodies and `LeakDetector`); no secret reaches an untrusted origin (the plugin's own secrets registered); no `synchronized`
pinning on a virtual thread (`-Djdk.tracePinnedThreads=full` output empty); events raised only behind `isObserved`.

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
`:koverVerify` (≥ 80 % aggregate line coverage; 94.96 % at base), `:sdk-benchmarks:verifyAllocations`,
`testOnJdk21` and `:sdk-shrink-test:r8Run` (JDK 11 and Google's Maven repository). The test plan of the pull request
names any step that could not run where it was built.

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

Where `gh issue list` is unavailable (the GraphQL endpoint refused), the REST form gives the same set:
`gh api -X GET search/issues -f q='repo:dexpace/java-sdk is:issue <term> created:>=2026-12-16' --paginate --jq
'.items[] | "\(.number)\t\(.state)\t\(.title)"'`. The 2026-12-16 run's union: 356 issues (263 open, 93 closed), of which
184 open issues are mentioned neither by #524, #552 nor the approved design (§1.3).

Open pull requests at base: none (`gh api 'repos/dexpace/java-sdk/pulls?state=open&per_page=100'` → `[]`).
