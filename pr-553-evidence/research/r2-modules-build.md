# R2 — Modules outside sdk-core main, build and tooling facts

Revision: `a204323` (= `origin/main`, "chore(skills): add the repository skills and work process (#551)").
Every number below names the command that produced it. Probe projects live under
`/tmp/claude-0/s/270675820248/scratchpad/probes/` (`repo/` and `repo-base/` are throwaway clones of `a204323`;
nothing in `/home/user/java-sdk` was modified).

Environment used for probes: system JDK 21.0.13.1 (Gradle daemon, as in CI); JDK 8u514 and 11.0.33 installed
from Ubuntu apt so Gradle's "Common Linux Locations" detection finds them (foojay `api.foojay.io` is blocked
here, so toolchain auto-download cannot run). Gradle 9.5.0 (wrapper). Hosts blocked here: `dl.google.com` (R8),
`api.foojay.io`, `bugs.openjdk.org`, `oss.sonatype.org`. `plugins.gradle.org` and Maven Central reachable.

---

## 0. Headline facts and contradictions of the approved design

| # | Fact (probed unless marked) | Bearing on the design |
|---|---|---|
| H1 | `-jvm-default=no-compatibility` (Gradle: `compilerOptions.jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)`) drops `$DefaultImpls`; Kotlin 2.4.0's default is `enable` (real default methods **plus** `$DefaultImpls` + `access$…$jd` bridges). `-Xjvm-default=all` is an error under `allWarningsAsErrors` ("-Xjvm-default is deprecated"). | §10.3 / #546 flag confirmed. Applied repo-wide at `a204323`: `apiDump` removes 107 lines (16 `$DefaultImpls` classes + 17 inherited bridge members in 7 classes, incl. 1 in `sdk-io-okio3`), all tests pass, aggregate line coverage 94.96% → 95.46%. |
| H2 | OkHttp's per-call `call.timeout()` (what `OkHttpTransport.applyCallTimeout` sets from `RequestOptions.timeout` today) **also cuts the body read**: body read failed at 1002 ms with `InterruptedIOException: timeout`. The JDK's `HttpRequest.timeout` covers **headers only** on JDK 11.0.33 and 21.0.13 (6-byte body trickled over 3.6 s read fully with a 1 s timeout). | §7.4 "time to headers by `call.remaining()`, body reads keep idle timeouts": the OkHttp transport cannot reuse `call.timeout()` for the deadline; needs a watchdog armed until headers (e.g. `okio.AsyncTimeout` or the engine's deadline firing `onAbort`). Today the two transports already disagree on what `RequestOptions.timeout` bounds. |
| H3 | JDK 11.0.33: neither `sendAsync(...).cancel(true)` nor interrupting a thread in `send` aborts the exchange (server wrote the whole response). JDK 21.0.13: both abort it (server write fails). | §7.4 / #529 "abort" for the JDK transport is best-effort on its own floor (Java 11): there is no per-exchange abort there. `JdkHttpTransport` KDoc lines 44-48 ("already propagates `cancel(true)` … in JDK 11+") is false on JDK 11. JDK 26+ behaviour not checked. |
| H4 | OkHttp cross-thread `call.cancel()` aborts a thread blocked in `execute()` after 301 ms with `java.net.SocketException: Socket closed` (not `InterruptedIOException`), `isCanceled=true`, interrupt flag clear. Today's `classifyExecuteFailure` maps that to a retryable `NetworkException`. | Confirms §7.4 / #529: classify by `Call` flags before mapping `IOException`s. |
| H5 | §1 claim verified in OkHttp 5.0.0 sources: `RealCall.AsyncCall.run()` calls the same `getResponseWithInterceptorChain()` that `execute()` calls; `maxRequestsPerHost = 5`, `maxRequests = 64` are enforced only in `Dispatcher.promoteAndExecute` (async). | Nuance: with OkHttp implementing only `execute`, an async call holds an **engine executor** thread, not "one OkHttp thread" as the §7.2 table says. |
| H6 | JMH: `me.champeau.jmh` **0.7.4** (latest, plugin portal metadata lastUpdated 2026-10-29) applies on Gradle 9.5.0; jmh-core 1.37. **JMH 1.37's GC profiler reports `gc.alloc.rate.norm ≈ 0` on JDK 8u514**, JMH 1.36 works there; numbers differ per JDK (table §6.1). `failOnError` defaults to false: a run where every benchmark threw `NoClassDefFoundError: org/slf4j/LoggerFactory` ended `BUILD SUCCESSFUL`. | §10.2 gate: pin the launcher JDK and the JMH version, set `failOnError`, add `slf4j-nop` at runtime, tolerate sub-byte noise. Baseline is per JDK. |
| H7 | Today's empty pipeline vs bare transport (JMH, `gc.alloc.rate.norm`, B/op): JDK 8/JMH 1.36: 232 vs 200 (+32); JDK 11: 200 vs 200; JDK 21: 208 vs 264 (−56). | "Empty pipeline adds zero allocations over the bare transport" (§10.2) is JIT/JDK-dependent even today; state the JDK the gate runs on. |
| H8 | With CI's JDK 21 daemon, detekt does **not** crash on the non-8 modules; re-enabled it reports 71 findings in `sdk-transport-jdkhttp` (4 main, 67 test), 1 in `sdk-shrink-test`, 0 in `sdk-async-virtualthreads`. The `detekt` task never analyses a JMH source set (`NO-SOURCE`). | "A check that runs is not a check that reaches": #529's JDK-transport rewrite is outside detekt in CI today. |
| H9 | A Java-8 test can run on a virtual thread: same compiled test classes, extra `Test` task with a JDK 21 `javaLauncher`, reflection for `newVirtualThreadPerTaskExecutor`/`isVirtual`. Default `:sdk-core:test` runs on JDK 1.8.0_514. | Answers §10.3's "virtual-thread path" for the test kit. |
| H10 | `#525` says the gate "runs on PRs that touch sdk-core or the transports"; CLAUDE.md requires one CI job and checks as tasks `check` runs. Probed: a `verifyAllocations` task hung on `check` is reached by `./gradlew build`, passes at baseline (+1 B tolerance) and fails on a planted baseline. `JMHTask` is `@DisableCachingByDefault`, so it runs on every CI build (~7 s per benchmark at 3×1 s warmup + 3×1 s). | Resolve #525 vs CLAUDE.md in favour of "every build". |
| H11 | `sdk-core` already publishes a `test-fixtures` jar variant (`FakeHttpClient`, `FixedClock`, `ManualScheduler`, `MockResponse`, `RequestRecorder`, `IoTesting`) via Gradle module metadata. `FakeHttpClient` implements the old `HttpClient` SPI. | `sdk-plugin-testing`'s `PluginHarness` (fake clock, scripted transport) overlaps an existing published artifact. |
| H12 | `sdk-shrink-test` exercises only `HttpClient.execute(request)` on both transports, serde and `Io.installProvider`: **no pipeline at all**, no async, no ServiceLoader path. R8 (`dl.google.com`) cannot be fetched here, so `r8Run` was not run. | #541 adds the first pipeline/plugin surface to the R8 guard. |

---

## 1. Line counts per module (item 8)

Command (run at repo root, `a204323`):

```bash
for m in $(grep -oE '^include\("[^"]+"\)' settings.gradle.kts | sed -E 's/include\("(.*)"\)/\1/'); do
  main=$(git ls-files "$m/src/main" | grep -E '\.(kt|java)$' | xargs cat | wc -l)
  test=$(git ls-files "$m/src/test" | grep -E '\.(kt|java)$' | xargs cat | wc -l)
  echo "$m main=$main test=$test"; done
# build/api/resources: wc -l < $m/build.gradle.kts; cat $m/api/*.api | wc -l; git ls-files "$m/src" | grep -vE '\.(kt|java)$' | xargs cat | wc -l
```

| Module | main .kt lines (files) | test .kt lines (files) | other | build.gradle.kts | `.api` | resources |
|---|---|---|---|---|---|---|
| sdk-core | 25,402 (193) | 40,567 (150) | testFixtures 545 (6) | 40 | 3,157 | 94 (`sdk-core.pro`) |
| sdk-io-okio3 | 1,099 (10) | 3,781 (8) | | 32 | 11 | 18 (`.pro` + services) |
| sdk-async-coroutines | 172 (1) | 266 (1) | | 40 | 10 | 0 |
| sdk-async-reactor | 145 (1) | 346 (1) | | 33 | 9 | 0 |
| sdk-async-netty | 109 (1) | 239 (1) | | 30 | 7 | 0 |
| sdk-async-virtualthreads | 208 (2) | 202 (1) | | 82 | 10 | 0 |
| sdk-transport-okhttp | 1,159 (7) | 1,604 (5) | | 45 | 33 | 20 |
| sdk-transport-jdkhttp | 1,989 (7) | 3,849 (9) | | 85 | 42 | 14 |
| sdk-serde-jackson | 1,830 (7) | 3,526 (9) | | 36 | 53 | 45 |
| sdk-shrink-test | 276 (1) | 0 | `src/r8/app-rules.pro` 65 | 272 | — (ignored) | — |
| sdk-example | 283 (2) | 103 (2) | | 64 | — (ignored) | 0 |

Also: root `build.gradle.kts` 203, `settings.gradle.kts` 43, `.github/workflows/ci.yml` 47,
`gradle/libs.versions.toml` 53, `config/detekt.yml` 184, `build-logic` 150 (all `wc -l`).

---

## 2. Transports (item 1)

### 2.1 Files (`git ls-files <m>/src | xargs wc -l`)

| File | Lines | Role |
|---|---|---|
| okhttp `OkHttpTransport.kt` | 633 | sync + async + Builder + proxy |
| okhttp `internal/RequestAdapter.kt` / `ResponseAdapter.kt` | 183 / 155 | |
| okhttp `internal/FileRequestBodyAdapter.kt`, `SdkRequestBodyAdapter.kt`, `RestrictedHeaders.kt`, `ContentTypeResolver.kt` | 58, 62, 36, 32 | |
| okhttp tests: `OkHttpTransportTest` 1,230 (41 tests, 8 async), `OkHttpTransportCloseTest` 126, `ResponseAdapterCloseOnFailureTest` 120, `ResponseAdapterInboundTest` 72, `RequestAdapterDroppedHeaderLoggingTest` 56 | | |
| jdkhttp `JdkHttpTransport.kt` | 690 | sync + async + Builder + proxy |
| jdkhttp `internal/BodyPublishers.kt` | 674 | body streaming/copy (grew in #141) |
| jdkhttp `internal/RequestAdapter.kt` / `ResponseAdapter.kt` | 240 / 179 | |
| jdkhttp `internal/AsyncResponseBridge.kt` / `TransportFailures.kt` / `RestrictedHeaders.kt` | 76 / 70 / 60 | |
| jdkhttp tests: `JdkHttpTransportTest` 2,862 (66 tests, 11 async), `ResponseAdapterLeakTest` 306, `AsyncResponseBridgeTest` 156, `JdkHttpTransportCloseTest` 144, `TransportFailuresTest` 101, `ProxyAuthenticatorTest` 101, `DefaultConnectTimeoutTest` 65, `RestrictedHeadersTest` 58, `RequestAdapterDroppedHeaderLoggingTest` 56 | | |

Async tests (awk over `@Test` bodies mentioning `executeAsync|asAsync|AsyncHttpClient`):
OkHttp: `executeAsyncReturnsBody`, `executeAsyncPostSendsBody`, `executeAsyncDeliversAdaptationFailureThroughFuture`,
`headerRejectedByOkHttpStricterRuleIsDroppedNotThrownAsync`, `perCallTimeoutFiresOnSlowResponseAsync`,
`connectionFailureSurfacesAsNetworkExceptionAsync`, `asyncCancellationPropagates`, `asyncResponseThatLosesTheRaceIsClosed`.
JDK: same first six analogues plus `executeAsyncRoutesSynchronousDispatchThrowThroughFuture`,
`executeAsyncFromAnInterruptedThreadSendsASmallBody`, `asyncCancellationPropagates`, `byoFactoryRespectsClient`,
`httpVersionHttp1_1Plaintext`.

### 2.2 SPIs implemented today (from `api/*.api`)

Both `OkHttpTransport` and `JdkHttpTransport` are `public final class … : AsyncHttpClient, HttpClient` with
`execute(Request)`, `execute(Request, RequestOptions)`, `executeAsync(Request)`, `executeAsync(Request, RequestOptions)`
(→ `CompletableFuture`), `close()`, `builder()`, `create(client[, DroppedHeaderLogging])`.
Core SPIs (`sdk-core/.../client/HttpClient.kt` 83 lines, `AsyncHttpClient.kt` 188 lines): both `fun interface … : AutoCloseable`,
options overload defaults to the no-options one, `close()` no-op default. `AsyncHttpClients` file also holds
`HttpClient.asAsync(executor)` (→ `interruptibleFuture`) and `AsyncHttpClient.asBlocking()`.

### 2.3 Behaviour today

| Concern | OkHttp (`OkHttpTransport.kt`) | JDK (`JdkHttpTransport.kt`) |
|---|---|---|
| Sync dispatch | `client.newCall(..).execute()` on caller thread (L106-123) | `client.send(.., ofInputStream())` (L138-180) |
| Async dispatch | Hand-written: `call.enqueue(Callback)` → `CompletableFuture` (L150-265); adaptation failure → `failedFuture` | `client.sendAsync` + `bridgeAsyncResponse(inFlight, ::mapTransportFailure)` (L182-250); dispatch throw → `failedFuture`, `inFlight?.cancel(true)` |
| Cancellation propagation | `future.whenComplete { if (isCancelled) call.cancel() }` (L251-255); response arriving after cancel closed (`closeQuietly`, L212-214) | bridge: result `CancellationException` → `inFlight.cancel(true)`; late response closed (`AsyncResponseBridge.kt` L40-59; cancel propagation L61-65). **No abort on JDK 11** (H3) |
| Per-request timeout | `RequestOptions.timeout` → `call.timeout().timeout(max(1, ms))` (L274-287). Covers whole call **incl. body read** (H2). Builder: connect/read/write/call timeouts; OkHttp defaults (≈10 s read) | `effectiveTimeout = options.timeout ?: responseTimeout` → `HttpRequest.Builder.timeout` (L259). Builder default `responseTimeout` 30 s, `connectTimeout` 10 s; `create()` default `responseTimeout = null`. Covers **headers only** on 11/21 (H2). `timeout(Duration.ZERO)` and negatives throw `IllegalArgumentException: Invalid duration` (probed, JDK 11) |
| Failure classification (sync) | `classifyExecuteFailure` (L142-148): `InterruptedIOException && !SocketTimeout && thread interrupted` → re-assert flag, rethrow; else `NetworkException(e.message, e)` | catch chain L146-178: `InterruptedException` → flag + `InterruptedIOException`; `SocketTimeoutException` → `NetworkException`; `InterruptedIOException` → flag + rethrow; `IOException` → `NetworkException` |
| Failure classification (async) | `onFailure` (L217-248): `call.isCanceled() && e !is InterruptedIOException` → `InterruptedIOException`; else `asNetworkException` (L633) | `mapTransportFailure` (`TransportFailures.kt` L49-56): `Futures.unwrap`, then SocketTimeout → NE; IIOE → original; IOException → NE(`messageOf`); `UncheckedIOException` → NE |
| `close()` | owned only: dispatcher `shutdown()`, `evictAll()`, `cache.close()` | owned only: `client as? AutoCloseable` (JDK 21+), owned executor (never set today) |
| Redirect/retry inside client | `followRedirects(false)`, `retryOnConnectionFailure(false)` on SDK-built clients | `followRedirects` default false |

### 2.4 `closeQuietly` copies (`git grep -n 'fun closeQuietly' -- 'sdk-*/src/main'`)

| Site | Param | Catches | Fate under the design |
|---|---|---|---|
| `sdk-core/.../util/Closeables.kt:18` | `AutoCloseable?` (internal) | `Throwable` | survives; #396 proposes making it public |
| okhttp `OkHttpTransport.kt:294` | `Response` | `Throwable` | async-only (used L213) → deleted with the async path |
| jdkhttp `internal/AsyncResponseBridge.kt:70` | `Response` | `Exception` | kept (JDK keeps `executeAsync`) |
| jdkhttp `internal/BodyPublishers.kt:552` | `Closeable` | `IOException` | kept (used L376, L670, L671) |
| coroutines `Coroutines.kt:166` | `Response` | `Throwable` | rewritten (#540) |
| core `DefaultRetryStep.kt:342`, `DefaultAsyncRetryStep.kt:459`, `ResponseRecoveryChain.kt:147` | | | deleted with the old runtime |

### 2.5 Folded issues, re-checked at `a204323`

| Issue | Still applies? | Notes |
|---|---|---|
| #394 JDK sync catch chain | Yes; lines moved to `JdkHttpTransport.kt:146-178` (issue cites 140-161 at `941cb74`). | `mapTransportFailure` gained `messageOf` + `UncheckedIOException` in #141 (`328e4bd`) after the issue. The proposed replacement differs from today only when a sync `IOException`'s message equals its `UncheckedIOException` cause's `toString()` (by inspection; not probed). #529 rewrites this chain anyway. |
| #401 `bridgeAsyncResponse` `mapError` | Yes: `AsyncResponseBridge.kt:36` default `{ it }`; sole production caller `JdkHttpTransport.kt:228`; 5 test calls use the default. | |
| #396 shared `closeQuietly` | Yes for the two jdkhttp copies (table 2.4). | |

### 2.6 What `execute(request, call)` + optional `executeAsync(request, call)` require

| Need | OkHttp | JDK |
|---|---|---|
| SPI shape | Implement `execute(request, call)` only; `executeAsync` returns `null` (default). Delete `AsyncHttpClient` supertype, both `executeAsync` overloads, `Callback`, `failedFuture`, `closeQuietly`, `asNetworkException`: L150-265 (116) + L289-300 (12) + L615-633 (19) = **147 lines** of main, plus 8 async tests. | Implement both. `executeAsync(request, call)` = today's L206-250 over `CompletionStage`, minus `RequestOptions`. |
| Name clashes | `okhttp3.Call` (imported L11) vs SDK `Call`; `okhttp3.Authenticator` (L10) vs SDK `Authenticator` → import aliases. | `java.net.Authenticator` (L26) vs SDK `Authenticator`; `java.net.http.HttpClient` already fully qualified. |
| Abort (`call.onAbort`) | `onAbort { okCall.cancel() }` works cross-thread on a blocked `execute()` (H4). | Sync: interrupt-only; async: `inFlight.cancel(true)`. Both abort on JDK 21, **neither on JDK 11** (H3). No other public per-exchange abort on 11. |
| Deadline to headers | Must not use `okCall.timeout()` (covers body, H2). Options: engine deadline fires `onAbort` and is disarmed at headers; or a transport watchdog (`okio.AsyncTimeout`, public, the mechanism OkHttp's own call timeout uses) `enter()` before `execute`, `exit()` when headers return. | `HttpRequest.timeout(min(call.remaining(), responseTimeout))`; headers-only on 11/21 (H2). Must throw `DeadlineExceededException` itself when `remaining() <= 0` (JDK rejects zero/negative). |
| Classification | Check `Call` flags first: an aborted call surfaces as `SocketException: Socket closed` (H4) or `IOException("Canceled")`; today both become retryable `NetworkException`. | Same; also `InterruptedException`/`InterruptedIOException` from an `onAbort` interrupt. |
| Existing doc to fix | Class KDoc L41-46, Builder KDoc L397-398 (`DefaultRedirectStep`), L58-61 | Class KDoc L41-48 (`cancel(true)` claim, false on 11), L63-65 |
| `.pro` | comment "HttpClient / AsyncHttpClient interfaces" | same |

### 2.7 OkHttp `RealCall.AsyncCall` claim (§1) — verified

Source: `okhttp-jvm-5.0.0-sources.jar` from Maven Central (`probes/okhttp-src/x/commonJvmAndroid/okhttp3/`).
`RealCall.kt:153-164` `execute()` → `getResponseWithInterceptorChain()` (L160); `AsyncCall.run()` L525-546 →
same method (L530) on `executorService` (`executeOn`, L502-507). `Dispatcher.kt`: `maxRequests = 64` (L47),
`maxRequestsPerHost = 5` (L67), applied in `promoteAndExecute()` (L172, per-host check L183); sync calls only
`runningSyncCalls.add` (L220). Dispatcher pool: `ThreadPoolExecutor(0, Int.MAX_VALUE, 60 s, SynchronousQueue)` (L99-104).
`RealCall.timeout` is an `AsyncTimeout` whose `timedOut()` calls `cancel()` (L72-79); `OkHttpClient.callTimeout`
KDoc: "spans the entire call: … reading the response body".

---

## 3. Async adapters (item 2)

| Module | File (lines) | Public API (`api/*.api`) | Wraps today | MDC handling | Cancellation |
|---|---|---|---|---|---|
| coroutines | `Coroutines.kt` (172); test 266, 10 tests | `AsyncHttpClient.execute(req[, opts])` (suspend), `AsyncHttpPipeline.send(req[, opts])` (suspend), `CoroutineScope.completableFutureOf(ctx, block)`, `HttpClient.asAsyncCoroutines(scope)` | `AsyncHttpClient`, `AsyncHttpPipeline`, `HttpClient` | kotlinx `MDCContext()` at L93 and L132 | `await()` → `future.cancel(false)` (kotlinx 1.11.0 `jvmMain/future/Future.kt:212`, verified in sources) — so cancelling a coroutine never aborts an `interruptibleFuture`-bridged call; `asAsyncCoroutines` uses `runInterruptible(Dispatchers.IO)` + a lock-free handoff that closes a late `Response` |
| reactor | `Reactor.kt` (145); test 346, 15 tests | `executeMono(req[, opts])`, `sendMono(req[, opts])`, `ServerSentEventReader.toFlux()`, `BufferedSource.readServerSentEventsAsFlux()` | `AsyncHttpClient`, `AsyncHttpPipeline`, SSE reader/source | `MdcSnapshot.capture()` per subscription (L86) | `Mono.fromFuture(supplier)` cancels the future on dispose |
| netty | `Netty.kt` (109); test 239, 8 tests | `executeNetty(req[, opts], EventExecutor)`, `sendNetty(...)` | `AsyncHttpClient`, `AsyncHttpPipeline` | `MdcSnapshot.capture()` (L90) | promise cancel → `source.cancel(true)`; source → `tryFailure(Futures.unwrap(e))`/`trySuccess` |
| virtualthreads | `VirtualThreads.kt` (107), `MdcAwareExecutor.kt` (101); test 202, 6 tests | `HttpClient.asAsyncVirtualThreads(): VirtualThreadAsyncHttpClient` (`AsyncHttpClient`, `AutoCloseable`) | `HttpClient` via `asAsync(MdcAwareExecutor(newVirtualThreadPerTaskExecutor()))` | `MdcAwareExecutor`: 8 overrides each `MdcSnapshot.capture()` | via `interruptibleFuture` |

MDC copies in main code (`git grep -n 'MdcSnapshot\|MDCContext\|MDC\.' -- '*/src/main/*'`): adapters above (2 + 1 + 1 + 8 capture sites)
plus core `DefaultAsyncInstrumentationStep.kt:87-91` (deleted with the async stack). `MdcSnapshot` (core `instrumentation`) survives.

SSE → Flux (#324) at `a204323`: `toFlux()` L116-127 is `Flux.generate { next() }` with no single-subscriber guard and
blocking `next()` on whichever thread calls `request(n)`; `readServerSentEventsAsFlux()` L138-145 wraps it in
`Flux.using` with a no-op cleanup. Issue still applies as filed.

Old-runtime references per source set (`grep -rhoE 'AsyncHttpPipeline(Builder)?|HttpPipeline(Builder)?|AsyncHttpClient|RequestOptions|asAsync\b|asBlocking|toAsync|http\.pipeline\.steps\.[A-Za-z]+'`):
coroutines main `AsyncHttpClient×9 RequestOptions×5 AsyncHttpPipeline×5 asAsync×2`, test `RequestOptions×5 AsyncHttpClient×5 AsyncHttpPipelineBuilder×2`;
reactor main `AsyncHttpClient×6 AsyncHttpPipeline×4 RequestOptions×3`, test `AsyncHttpClient×12 AsyncHttpPipelineBuilder×3`;
netty main `AsyncHttpClient×5 RequestOptions×3 AsyncHttpPipeline×3`, test `AsyncHttpClient×9 AsyncHttpPipelineBuilder×2`;
virtualthreads main `AsyncHttpClient×9 asAsync×2 RequestOptions×2`, test `RequestOptions×5 AsyncHttpClient×5`.
All three surviving adapters are full rewrites: every public function's receiver type is deleted.

Design notes from these facts:
- Coroutines' default executor `Dispatchers.IO.asExecutor()` exists (`jvmMain/Executors.kt:107`). Reactor's
  `boundedElastic()` and `Dispatchers.IO` are shared global pools; SEAM-18 in `docs/product-spec.md` forbids "a
  shared global fork/join-style pool" for the sync→async bridge — the spec rewrite (#548) should say why these two
  defaults are acceptable.
- Because kotlinx `await()` uses `cancel(false)`, §7.4's "any external completion … `cancel(false)` … aborts the
  call" is what makes coroutine cancellation work; worth a contract test.
- Coverage today (Kover report, `repo-base`): `async/coroutines` 82.8%, `reactor` 88.5%, `netty` 90.9%,
  `virtualthreads` 58.3% (21/36 lines).

---

## 4. `sdk-example`, `sdk-shrink-test`, ServiceLoader (item 3)

### 4.1 sdk-example (unpublished `application`, toolchain 8, no Kover, BCV-ignored)

| File | Old runtime used |
|---|---|
| `ExampleApp.kt` (234) | `HttpPipeline`, `HttpPipelineBuilder(transport).append(...)`, `DefaultRedirectStep`, `DefaultRetryStep`, `KeyCredentialAuthStep(KeyCredential(...))`, `DefaultInstrumentationStep(HttpInstrumentationOptions(logLevel = HEADERS))`, `HttpClient` param type, `pipeline.send`, `throwOnError`, `parsedWith(jsonHandler(...))`. HTTPS via okhttp-tls because AUTH refuses plaintext. |
| `SimpleGetApp.kt` (49) | `HttpPipeline.of(transport)`, `send(Request.get(...))`; relies on ServiceLoader auto-discovery of Okio |
| tests `ExampleAppTest.kt` (81), `SimpleGetAppTest.kt` (22) | via the functions above |

#442 still applies: `ExampleApp.kt:61-62` private `HTTP_CREATED = 201` (used L211) while `Status.CREATED`
exists (`Status.kt:68`). Second site of the same pattern: `ExampleAppTest.kt:48` `.code(201)`.

### 4.2 sdk-shrink-test (unpublished, toolchain **11**, detekt disabled, BCV-ignored, not in Kover)

- Program `ShrinkSurvivalApp.kt` (276): `Io.installProvider(OkioIoProvider)` (explicit, **not** ServiceLoader);
  POST round-trip through `OkHttpTransport.builder().build()` and `JdkHttpTransport.builder().build()` typed as
  `HttpClient`, calling `execute(request)` only; Jackson round-trips of `Tristate`, an `OpenEnum` (`ConsumerTier.of`
  kept only by `sdk-serde-jackson.pro`), `JsonField`/`RawJson`. No pipeline, no async, no adapter module.
- Pipeline (build script L117-272): `buildShrinkInputJar` (fat jar, `DuplicatesStrategy.EXCLUDE`, so colliding
  `META-INF/services/*` are **not** merged — comment L128-134) → `r8Shrink` (R8 `--release --classfile`,
  `--lib` = JDK 11 toolchain home, `--pg-conf` for each of 5 shipped rule files extracted from the jar plus
  `src/r8/app-rules.pro`; fails if a rule file is missing) → `r8Run` (JDK 11 launcher, asserts exit 0 and stdout
  contains `SHRINK-SURVIVAL-OK`). `check` depends on `r8Run`.
- Shipped rule files named: `sdk-core.pro`, `sdk-io-okio3.pro`, `sdk-transport-okhttp.pro`,
  `sdk-transport-jdkhttp.pro`, `sdk-serde-jackson.pro`. App rules keep `ShrinkSurvivalApp.main`/`SUCCESS_SENTINEL`,
  `ConsumerModel`, `ConsumerAccount`, `ForwardCompatibleModel`; `-dontobfuscate`; `-dontwarn kotlin.** kotlinx.** …`.
- `sdk-core.pro` keeps `client.HttpClient` and `client.AsyncHttpClient` `{ *; }` (stale once `AsyncHttpClient` is
  deleted) plus models, `Tristate`, `JsonField`, `RawJson`, `kotlin.Metadata`. No rule names a pipeline type.
- Not run here: `:sdk-shrink-test:r8Shrink` fails resolving `com.android.tools:r8:9.1.31` (`dl.google.com` 403; Gradle
  also tries the unfiltered `oss.sonatype.org` snapshots repo for it, 403).
- #541 implications: the plugin SPI, `Call`/`Chain`, the suspend engine's continuation classes and
  `fun interface` handler lambdas must survive R8 full mode; nothing in today's harness reaches them. If
  `requiresSdk` reads `SdkInfo.sdkVersion` (`Package.getImplementationVersion()`, falls back to `"unknown"`), check
  whether the R8 output jar keeps the manifest (not verifiable here). In Gradle tests the version resolves:
  `SdkInfo` loads from `sdk-core/build/libs/sdk-core-0.0.1-alpha.1.jar` → `0.0.1-alpha.1` in both `sdk-core` and
  `sdk-transport-okhttp` tests (probed).

### 4.3 `META-INF` resources (`git ls-files | grep META-INF`)

| File | Content |
|---|---|
| `sdk-io-okio3/src/main/resources/META-INF/services/org.dexpace.sdk.core.io.IoProvider` | `org.dexpace.sdk.io.OkioIoProviderLoader` — the **only** ServiceLoader registration in the repo |
| `META-INF/proguard/*.pro` | one per published module except the four async adapters (`sdk-core`, `sdk-io-okio3`, `sdk-serde-jackson`, both transports) |

---

## 5. `sdk-serde-jackson`, `sdk-io-okio3` (item 4)

Core imports in main (`git grep -hE '^import org\.dexpace\.sdk\.core\.(http|io)' -- <m>/src/main | sort | uniq -c`):
- serde-jackson: `serde.*`, `http.common.{HttpHeaderName,MediaType}`, `http.response.{Response,ResponseHandler,throwOnError}`,
  `http.response.exception.HttpException`, `io.*`. **None of these is in the design's delete list (§12).**
  `ResponseHandler` is reused by the design's `sendAsync(request, handler, …)`.
- io-okio3: `io.*`, `http.{request,response,common}` (tests). No dependency on deleted types.
- Only change forced by the redesign: `-jvm-default=no-compatibility` removes `OkioIoProvider.getUnderlying()`'s
  bridge line from `sdk-io-okio3.api` (H1). No `.kt` change needed in either module.

---

## 6. Build wiring (item 5)

### 6.0 How each gate is wired today

| Gate | Where | Reach |
|---|---|---|
| `allWarningsAsErrors` | root `allprojects { plugins.withId("org.jetbrains.kotlin.jvm") { tasks.withType<KotlinCompile> { allWarningsAsErrors.set(true); jvmTarget JVM_1_8 } } }` (L136-141; `jvmToolchain(8)` L122) | every Kotlin compile task incl. tests and JMH |
| Explicit API strict | same callback: `KotlinJvmProjectExtension.explicitApi = Strict` (L127) | **main source set only**; tests, testFixtures and (probed) the `jmh` source set are exempt |
| Toolchain 8 | same callback `jvmToolchain(8)`; `plugins.withId("java") { source/targetCompatibility 1_8; toolchain 8; withSourcesJar(); withJavadocJar() }` | overridden by jdkhttp (11), shrink-test (11), virtualthreads (21) |
| BCV `apiCheck` | root plugin `binary-compatibility-validator` 0.16.3; `apiValidation.ignoredProjects += sdk-shrink-test, sdk-example` | every other subproject; a new module **without** an entry fails `apiCheck` ("Expected file … `api/<m>.api` does not exist", probed for `sdk-benchmarks` and `sdk-plugin-testing`) |
| Kover | root `kover(project(...))` for 9 modules (L51-59), filter excludes only `org.dexpace.sdk.core.testing.*`, `verify { rule { minBound(80) } }`; root `check` dependsOn `koverVerify` | aggregate line coverage at `a204323` = **94.96%** (6,523 covered / 346 missed; `koverXmlReport`, report.xml LINE counter; `koverLog` prints 94.9629%) |
| ktlint | root `subprojects { apply ktlint 12.1.1 }`, engine `ktlint-cli 1.0.1`; build-logic applies it itself | all source sets incl. `jmh` and `.kts` scripts (probed: `runKtlintCheckOverJmhSourceSet`, `ktlintKotlinScriptCheck`) |
| detekt | root `subprojects { apply detekt 1.23.6; config/detekt.yml; buildUponDefaultConfig }` (embeds `kotlin-compiler-embeddable:1.9.23`, not 2.0.x as the build comments say) | `detekt` task disabled by name in jdkhttp, virtualthreads, shrink-test; analyses only default `src/{main,test}/{java,kotlin}` → `NO-SOURCE` for a JMH-only module (probed) |
| R8 guard | `sdk-shrink-test` `check` → `r8Run` | needs `dl.google.com` |
| Publishing | `build-logic/src/main/kotlin/dexpace.published-module.gradle.kts`: `maven-publish` + `signing`, `from(components["java"])`, POM, local staging repo, signing required iff `CI=true` | publishes testFixtures variant for sdk-core (H11) |
| CI | `.github/workflows/ci.yml`: one `build` job, Corretto 21, `gradle/actions/setup-gradle@v4`, `./gradlew build` with `timeout-minutes: 10`. Recent Build-step durations (`gh api …/actions/runs/<id>/jobs`): 71 s (`a204323`), 125 s (`d9b4a86`), 192 s (`d169c33`) | |

### 6.1 (a) New unpublished `sdk-benchmarks` (JMH) — probed in `probes/repo/sdk-benchmarks`

Plugin: `me.champeau.jmh` **0.7.4** (`plugins.gradle.org/m2/.../maven-metadata.xml`: latest = release = 0.7.4,
lastUpdated 20261029131039). Default jmh-core **1.37** (Maven Central latest 1.37). Applies cleanly on Gradle 9.5.0 with
Kotlin 2.4.0; creates `jmh`, `jmhJar`, `jmhRunBytecodeGenerator`, `compileJmhKotlin`, `detektJmh`, ktlint jmh tasks.

Probe benchmarks (today's code; fake `HttpClient` lambda returning a built `Response`; 3×1 s warmup, 3×1 s, 1 fork,
`-prof gc`), `gc.alloc.rate.norm` B/op:

| Launcher | JMH | bare transport | `HttpPipeline.of` | redirect + retry |
|---|---|---|---|---|
| JDK 1.8.0_514 (default: project toolchain 8) | 1.37 | ≈10⁻⁴ (broken) | ≈10⁻³ | 0.002 |
| JDK 1.8.0_514 | 1.36 | 200.000 | 232.000 | 720.000 |
| JDK 11.0.33 | 1.37 | 200.000 | 200.000 | 776.001 |
| JDK 21.0.13 (2 runs, identical) | 1.37 | 264.000 | 208.000 | 760.001 |

(The thread-allocated-bytes counter itself works on all three JDKs: 1,040,000 B measured for 1,000 × `byte[1024]`; the
JDK 8 failure is JMH 1.37's.) Metric key differs by version: JMH 1.36 `·gc.alloc.rate.norm`, 1.37 `gc.alloc.rate.norm`.

Requirements found by probing:
1. `include("sdk-benchmarks")`; `apiValidation.ignoredProjects += "sdk-benchmarks"` (else `apiCheck` fails); leave out
   of `kover(...)` aggregate and do not apply Kover/`dexpace.published-module` (pattern: `sdk-example`).
2. `jmhRuntimeOnly(libs.slf4j.nop)` — without it every benchmark throws `NoClassDefFoundError: org/slf4j/LoggerFactory`
   (SLF4J is compileOnly, #457/#473) **and the build still passes** because `failOnError` defaults to false → set
   `jmh { failOnError.set(true) }`.
3. Pin the measuring JVM: `tasks.named<me.champeau.jmh.JMHTask>("jmh") { javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) }) }`
   (probed). On CI the JDK 21 daemon is detected as a toolchain, so nothing is downloaded. Record JDK + JMH version
   next to the baseline.
4. Add the plugin to `gradle/libs.versions.toml` `[plugins]` (catalog is the single source of truth).
5. detekt does not reach `src/jmh/kotlin` (task `NO-SOURCE`); to lint it, set `detekt.source` or accept ktlint only.
6. Gate as a task, one CI job (CLAUDE.md): probed prototype

   ```kotlin
   val verifyAllocations by tasks.registering {
       dependsOn(tasks.named("jmh")); inputs.file(results); inputs.file(allocationBaseline)
       doLast { /* JsonSlurper over build/results/jmh/results.json; secondaryMetrics["gc.alloc.rate.norm"].score
                   vs baseline + margin; check(failures.isEmpty()) */ }
   }
   tasks.named("check") { dependsOn(verifyAllocations) }
   ```

   Results: `./gradlew build --dry-run` schedules `:sdk-benchmarks:jmh`, `verifyAllocations`, `check`; passes with
   baseline 264/208/760 and margin 1 B; fails with planted `standardPipeline=700` ("760.0009 B/op > 700.0 + 1.0").
   With margin 0 it failed on 264.00015 > 264.0: scores are not integers, so a tolerance (≥ 1 B or rounding) is
   required. Build scripts must `import java.util.Properties` (inside a script `java.` resolves to the `java {}`
   extension — compile error probed). `JMHTask` is `@DisableCachingByDefault` (javap) → re-runs every CI build;
   `UP-TO-DATE` locally when inputs are unchanged. Cost: ~20 s for 3 benchmarks with these settings; #525's ~7
   configurations ≈ 1 min against the 10-minute step timeout.
7. Local skip: `./gradlew build -x :sdk-benchmarks:verifyAllocations` (same convention CLAUDE.md documents for `r8Run`).

### 6.2 (b) New published `sdk-plugin-testing` — probed in `probes/repo/sdk-plugin-testing`

- `plugins { kotlin("jvm"); id("org.jetbrains.kotlinx.kover"); id("dexpace.published-module") }`, `api(project(":sdk-core"))`,
  `api(libs.junit.jupiter)`: POM lists `sdk-core`, `junit-jupiter`, `kotlin-stdlib` all `<scope>compile</scope>`;
  Gradle metadata `apiElements`/`runtimeElements` with `org.gradle.jvm.version = 8`. Explicit API applies (main);
  `apiCheck` requires a committed `api/sdk-plugin-testing.api` (run `apiDump`); detekt runs (toolchain 8).
- JUnit facts: catalog pins `junit-jupiter = 5.10.2` (used by serde-jackson, example); every module on `kotlin("test")`
  resolves **5.10.1** (`:sdk-core:dependencies --configuration testRuntimeClasspath`). Latest 5.x on Maven Central
  is **5.14.5** (`org.gradle.jvm.version` 8); **6.x (6.0.0–6.1.3) requires Java 17** (module metadata). A Java-8 kit
  therefore fixes JUnit 5 as public API (#457 prerequisite). Consider `api(junit-jupiter-api)` (+ params) rather than
  the aggregate `junit-jupiter`, leaving the engine to the consumer.
- JUnit 5.10 `JRE` enum has `JAVA_21`/`JAVA_22` (javap of `junit-jupiter-api-5.10.2.jar`), so
  `@EnabledForJreRange(min = JAVA_21)` is available for the virtual-thread path.
- Kover: if added to the root `kover(...)` list its main code counts toward the 80% floor (current headroom: 94.96%).
  CLAUDE.md forbids broad package-glob excludes, so the kit needs its own tests (e.g. running the contract against
  the built-in plugins: `sdk-core` can `testImplementation(project(":sdk-plugin-testing"))`, the same shape as today's
  `testImplementation(project(":sdk-io-okio3"))`).
- Dependency surface: running the contract on coroutine and Reactor paths makes the kit depend on
  kotlinx-coroutines and reactor-core (or the adapter modules) as well as JUnit — more than NFR-2's "at most one
  third-party library" spirit; alternatives: `compileOnly` + skip when absent, or per-runtime kits.
- Overlap: `sdk-core`'s published `test-fixtures` jar (H11) already ships `FixedClock`, `ManualScheduler`, `FakeHttpClient`.

### 6.3 (c) Deleting `sdk-async-virtualthreads` — every place it is named

`git grep -n -i 'virtualthreads\|virtual-threads\|VirtualThread\|asAsyncVirtualThreads' -- . ':!sdk-async-virtualthreads/**'`:

| Place | Lines | Action |
|---|---|---|
| `settings.gradle.kts` | 30 `include(...)` | delete |
| root `build.gradle.kts` | 56 `kover(project(":sdk-async-virtualthreads"))`; 130-135 NOTE on JDK 21 modules | delete; keep/reword the NOTE (it is the generic override rule) |
| `sdk-async-virtualthreads/` | 502 tracked lines (main 208, test 202, build 82, api 10) | delete directory incl. `api/` |
| `sdk-transport-jdkhttp/build.gradle.kts` | 25 "Follow the same override pattern documented on `sdk-async-virtualthreads/build.gradle.kts` (S2.12)" — the canonical override comment lives in the deleted file | move the canonical comment into jdkhttp (or root) |
| `sdk-transport-okhttp/build.gradle.kts` | 43; `sdk-shrink-test/build.gradle.kts` 51 | reword detekt comments |
| `.github/workflows/ci.yml` | 33 comment ("JDK 21 also satisfies the virtual-threads module's toolchain") | reword (JDK 21 still needed: daemon, JMH launcher, virtual-thread contract task) |
| `README.md` | 129-130, 149 (module table), 154, 251 (`toAsync(newVirtualThreadPerTaskExecutor())`), 289-300 section, 501 | rewrite |
| `CLAUDE.md` | 21, 47 (module table), 134 | change through `java-sdk-curating-skills` (agent-process file) |
| `docs/architecture.md` | 99, 128, 544-545 | rewrite |
| `docs/http-body-logging-and-concurrency.md` | 454 | |
| `docs/product-spec.md` | SEAM-17 lists "virtual threads" among adapter modules (L72, L1221) | amend (#548) |
| `sdk-core` KDoc | `client/AsyncHttpClient.kt` 31, 104-105; `http/pipeline/AsyncPipelineBridges.kt` 26; `util/Futures.kt` 21 | first two files are deleted by #542; fix `Futures.kt` |
| `.claude/skills/java-sdk-checking-style/references/departures.md` | 36, 62, 76, 85 | via `java-sdk-curating-skills` |
| `.claude/skills/java-sdk-verifying-changes/references/toolchain.md` | 51 | same |
| `docs/superpowers/specs/*`, `docs/openai-java-deep-dive.md` | historical | leave |

No BOM exists (`git grep 'java-platform\|sdk-bom'` empty); CI names no module. `.api` dump, Kover list and settings are
the only build references.

---

## 7. Kotlin `-jvm-default` (item 6)

Probe: `probes/jvmdefault` (Kotlin 2.4.0 Gradle plugin, Gradle 9.5.0, `jvmTarget 1.8`, explicit API,
`allWarningsAsErrors`), interface `Probe { fun required(); fun withDefault() = … }` and a `fun interface : AutoCloseable`
with a default `close()`; `javap -p`:

| Setting | `$DefaultImpls` class | interface method | extra |
|---|---|---|---|
| none (2.4.0 default; `compilerOptions.jvmDefault` unset = `null`) | yes | `public default` | `public static access$withDefault$jd(...)` |
| `JvmDefaultMode.ENABLE` / `-jvm-default=enable` | yes | `public default` | `access$…$jd` |
| `JvmDefaultMode.NO_COMPATIBILITY` / `-jvm-default=no-compatibility` | **no** | `public default` | none |
| `JvmDefaultMode.DISABLE` / `-jvm-default=disable` | yes | `public abstract` | |
| `-Xjvm-default=all` | — | — | `e: -Xjvm-default is deprecated. Use -jvm-default instead.` + `-Werror` failure |
| `-jvm-default=bogus` | — | — | `Unknown -jvm-default value: bogus` |

Repo today: no `jvmDefault`/`-jvm-default`/`-Xjvm-default` anywhere in build scripts (`git grep`), so the default
`enable` applies; the dumps show real defaults **and** shims (e.g. `sdk-core.api:271-280`, `HttpClient` +
`HttpClient$DefaultImpls`). `docs/codegen/operation-overloads.md:191-195` already names `-jvm-default=no-compatibility`.

Applied repo-wide in a clone (`jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)` in the root `KotlinCompile` block),
diff saved at `probes/jvmdefault-nocompat-apidump.diff`:
- `apiCheck` fails in `sdk-core` **and `sdk-io-okio3`**; `apiDump` → `sdk-core.api` −106, `sdk-io-okio3.api` −1, 0 added.
- Removed: 16 `$DefaultImpls` classes (`BearerTokenProvider`, `ChallengeHandler`, `AsyncHttpClient`, `HttpClient`,
  `CallContext`, `ServerSentEventListener`, `HttpTracer`, `InstrumentationContext`, `Tracer`, `DoubleHistogram`,
  `LongCounter`, `Buffer`, `IoProvider`, `OperationParams`, `Serializer`, `Deserializer`) and 17 inherited bridge
  members: `NoopHttpTracer` ×11, `BasicChallengeHandler`/`DigestChallengeHandler.handleChallenges` ×2,
  `DispatchContext`/`ExchangeContext`/`RequestContext.close` ×3, `OkioIoProvider.getUnderlying` ×1.
- `compileTestKotlin` for all modules passes; `./gradlew build -x :sdk-shrink-test:r8Run` passes (all module tests
  executed); aggregate line coverage 94.96% (6,523/6,869) → **95.46%** (6,523/6,833).

Binary compatibility (probe `probes/jvmdefault-compat`, library built ENABLE, consumers compiled against it, then run
against the NO_COMPATIBILITY build):

| Consumer compiled against the ENABLE library | Result against NO_COMPATIBILITY |
|---|---|
| Java class implementing the interface without overriding the default | works (`101`) |
| Kotlin class compiled with `-jvm-default=disable` | works (`11`): its bridge is `invokespecial Probe.withDefault`, not `DefaultImpls` |
| Kotlin class compiled with `enable` | works |
| Java caller `invokevirtual LibImpl.withDefault` where the bridge on `LibImpl` disappears | works (`1001`): resolution falls through to the interface default |

Breaks only: code that names `X$DefaultImpls` explicitly (Java `HttpClient.DefaultImpls.close(c)`), and Kotlin code
compiled against a `disable`-mode build of the SDK. No release or tag exists (`gh api repos/dexpace/java-sdk/releases`
and `/tags` → 0), so no such artifact is in the wild. Removing public classes is still an `apiDump`-visible break;
pre-1.0 allows it.

---

## 8. JDK toolchains and virtual threads from Java-8 modules (item 7)

| Target | Modules (`a204323`) | After deleting virtualthreads |
|---|---|---|
| 8 | core, io-okio3, coroutines, reactor, netty, transport-okhttp, serde-jackson, example (+ any new module by default) | same + sdk-benchmarks (bytecode; launcher pinned separately), sdk-plugin-testing |
| 11 | transport-jdkhttp, shrink-test | unchanged |
| 21 | async-virtualthreads | **none** |

Provisioning: `settings.gradle.kts` applies `org.gradle.toolchains.foojay-resolver-convention` 1.0.0 (auto-download);
`javaToolchains` reports auto-detection and auto-download enabled. CI installs Corretto 21 (daemon, detected as
"Current JVM") and foojay downloads 8 and 11. Here foojay is blocked; apt JDKs were detected instead.
Override discipline for non-8 modules: all three of `kotlin { jvmToolchain(N) }`, `java { source/targetCompatibility +
toolchain }`, `compilerOptions { jvmTarget }` (jdkhttp L30-46, shrink-test L33-49).

Can a Java-8 module's test use virtual threads? Probed in `sdk-core` (clone):
- Default `:sdk-core:test` runs on `java.version=1.8.0_514` (toolchain 8); `Executors.newVirtualThreadPerTaskExecutor`
  is absent → test skipped via `Assumptions.assumeTrue`.
- Compile-time references are impossible against the JDK 8 class library; reflection works.
- Registered task

  ```kotlin
  val testOnJdk21 by tasks.registering(Test::class) {
      testClassesDirs = sourceSets.test.get().output.classesDirs
      classpath = sourceSets.test.get().runtimeClasspath
      javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
      useJUnitPlatform()
  }
  ```

  ran the same class on `21.0.13.1`: `factory=true ranOnVirtual=true`. Wire it into `check` to make it part of the
  build. Kover instruments every `Test` task by default (not separately verified).
- For a published Java-8 `HttpPluginContract`: reflective factory + `assumeTrue`/`@EnabledForJreRange(min = JAVA_21)`;
  the repo exercises it through a JDK 21 `Test` task in the module that runs the contract. A separate JVM-21 source
  set in a Java-8 module was not probed.

---

## 9. Could not determine

| Item | Why |
|---|---|
| `sdk-shrink-test:r8Run` on today's code or with plugins | `dl.google.com` blocked (403); R8 9.1.31 not resolvable |
| Whether R8's output jar keeps `META-INF/MANIFEST.MF` (matters if `requiresSdk` uses `SdkInfo.sdkVersion`) | same |
| JDK 26+ scope of `HttpRequest.timeout` (believed to extend to the body in newer JDKs) and the JDK version that made `sendAsync` cancel / `send` interrupt abort the exchange | `bugs.openjdk.org` blocked; only 11.0.33 and 21.0.13 probed |
| Whether JMH 1.37's GC profiler is broken on every JDK 8 vendor or only Ubuntu 8u514 | only one JDK 8 build available |
| CI runtime of the JMH gate on GitHub runners | not run in CI |
| A JVM-21 source set inside a Java-8 module | not probed (the extra-`Test`-task route was) |
