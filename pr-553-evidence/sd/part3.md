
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

API blocks below were compiled with the Kotlin 2.4.0 compiler under the build's flags and called from a Java 8 class
(§B.1); bodies are elided. A shape not compiled says so.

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
`Duration.ofSeconds(Long.MAX_VALUE)` timeout), `RequestOptionsTest` (validation, merge deciding input of SD-16, attribute
identity, `equals`/`hashCode`), `ChainTest` (`proceed` twice re-runs the position's hooks twice; misuse guards), a Java
caller test compiling every overload (`src/test/java`).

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

**Tests.** Table-driven `EngineTest` over {sync, async on a direct executor, async on a pool, async on a virtual
thread} × {blocking transport, async transport completing inline, async transport completing on its own thread} ×
{no slot, each slot}; a dispatch test recording the thread of every hook, interceptor, authenticator and event against
the transport's and scheduler's thread names; cancellation in every phase (queued, in a hook, in a blocking interceptor,
awaiting headers, in backoff, reading the body after delivery) for `cancel(true)`, `cancel(false)`, `orTimeout`,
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

**Behaviour.** SD-29–SD-33. SEAM-11/12/13/14/16/17 amended; TRANSPORT-3/4/5/7/8/9/12/20/21/23 amended; new
TRANSPORT-31 (time to headers), TRANSPORT-32 (classification by flags), TRANSPORT-33 (`onAbort`, SHOULD), TRANSPORT-34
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
`proceed` re-runs them), PLUG-5 (SD-38's algorithm and key), PLUG-6 (unmatched constraints), PLUG-7 (`requires`),
PLUG-8 (`requiresSdk`), PLUG-9 (all problems at once), PLUG-10 (all composition in `build()`), PLUG-11 (plugin state in
the instance, shared by calls and derived pipelines; `java.util.concurrent`, never `synchronized`), PLUG-15 (slot
configuration unreachable; reserved ids), PLUG-16 (`onFailure` scope, below), PLUG-17 (`install()` timing and the
application-only methods), PIPE-49 (`newBuilder()`), PIPE-50 (`describe()`).

PLUG-16, `onFailure` scope: a position's `FailureHook`s receive every `IOException` raised after the position was
entered — by its own `onRequest` hooks, by anything downstream, and by its own `onResponse` hooks — and fold over it:
`e₁ = h₁.onFailure(e₀)`, `e₂ = h₂.onFailure(e₁)`, …; a hook that throws an `IOException` replaces the error (the previous
one attached as suppressed) and the fold continues; a non-`IOException` from a hook propagates at once (SD-23). Deciding
input: a CALL `onRequest` hook throws `IOException` and a CALL `FailureHook` is registered → the hook runs (the reading
"only downstream failures" would skip it). This keeps the recovery layer's invariant that a pre-transport failure never
bypasses failure handling (`docs/pipelines.md`, RecoveryChain "Key correctness invariant").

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

`ServerOverrideRetryPredicate` moves to `plugins` and implements `RetryPredicate`; its body was not recompiled (it
reads `RetryContext.response` instead of `HttpRetryCondition.response`). Plugin ids are `const val`s on each companion.

| Plugin | Kind | Rules | Folded issues | Tests (replacing) |
|---|---|---|---|---|
| Redirect | slot, default on | SD-59, SD-42, SD-46; REDIR-1…28 kept or amended; REDIR-29/30/31 | #245, #282; moots #218, #219 | `RedirectTest` table-driven: 301/302/303/307/308 × body absent/replayable/one-shot × method × same/cross origin × host name/IPv4/[IPv6] ± userinfo/port × target scheme; `shouldRedirect = { true }` (replaces `RedirectStepTest`, 1,346 lines) |
| Retry | slot, default on | SD-54, SD-55; RETRY-1…45 kept or amended; RETRY-46…50 | #405, #412, #266, #314, #283, #284, #249, #236, #248; moots #222, #223, #247, #238, #265, #316–#318, #487 | `RetryTest` table-driven over status × exception × body × method × header × hints × `maxWait` × deadline × scheduler presence; `RetryAfterTest` (every form; 365-day ceiling incl. `X-RateLimit-Reset` with `Long.MAX_VALUE / 2`; RFC 850 and asctime dates) (replaces `RetryStepTest` 2,232, `DefaultAsyncRetryStepTest` 753, `RetryRecoveryTest` 827, `BackoffCalculatorTest`, `RetryAfterParserTest`, `RetrySettingsTest`, `RetryDefaultsReconciliationTest`) |
| Auth | slot | SD-56, SD-57, SD-43; AUTH-1…38 amended or kept; AUTH-39…45 | #228, #239, #244; moots #220, #294, #361 | `AuthTest`: selection deciding inputs, authenticator order, HTTPS × trust table, challenge replay × body × origin, bearer cache concurrency (single flight under 32 threads, refresh-ahead, per-waiter deadline, failure not cached, LRU bound) (replaces `AuthStepTest`, `BearerTokenAuthStepTest`, `AsyncBearerTokenAuthStepTest`) |
| Logging | slot | SD-62–SD-64; OBS-17/18/20/34/36/37/42 amended; OBS-44/45/46; BODY-22…29 amended; BODY-38/41 | #448, #453, #341, #343, #107, #108, #254, #257, #262, #312 | `LoggingTest`: level × body kind (replayable, one-shot, file, unknown length, SSE) × read pattern (full, partial, none, error); spans with a recording fake tracer (replaces `InstrumentationStepTest`, `AsyncInstrumentationStepTest`, `BodyPreviewTest`) |
| Idempotency | CALL `onRequest` | SD-65; RECOV-32 → amended into the plugin | #472 (usable) | port of `IdempotencyKeyStepTest` |
| UserAgent | CALL `onRequest` | SD-66; RECOV-33 amended | #472 | port of `ClientIdentityStepTest` |
| SetDate | ATTEMPT `onRequest` | SD-67 | #379 | port of `SetDateStepTest` without the fallback cases |
| ThrowOnHttpError | CALL `onResponse` | SD-68; PIPE-37 amended | moots #235's async half | port of `ThrowOnHttpErrorStepTest` |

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

**Behaviour.** SD-69–SD-73. EVT-1…14 (EVT-10, async delivery, stays MAY and unimplemented; EVT-14: a throwing raw sink is
caught and logged), OBS-28/29/30/31/32/33 amended (metrics and the HTTP-tracer vocabulary leave core), XCUT-20 amended.

**Resolves.** #545, #468 (metrics part), #365 (if SD-58 is confirmed), #366's metrics half (moot).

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
non-`http(s)` next ends the stream; PAGE-19/23 amended to match). Each page is its own call: `timeout` bounds a page, not
the walk.

**Tests.** Ports of `PaginatorTest`/`AsyncPaginatorTest` onto a scripted `Sender`; #268's cross-origin and `file:` links;
#237's cancellation reaching an in-flight page; consumer thread is the executor's.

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

**Behaviour.** SD-22, SD-23. XCUT-1/2/4, RETRY-4/24, TRANSPORT-4/20 amended: an attempt-level or native timeout with call
time left stays a retryable `NetworkException`; reaching the call deadline is `DeadlineExceededException`, the taxonomy's
third branch (neither a protocol error nor a retryable transport error). The glossary's "Transport error" entry follows.

### 6.15 SPI stabilisation and the conformance kit

SD-74–SD-78. The kit's public surface (`HttpPluginContract`, `PluginHarness`, `HttpClientContract`) is not shown
compiled: it is unpublished in this pull request and its shape follows the cases of §10.2 and §10.3. NFR-2 is kept:
an unpublished test-only module is not an installable unit, and #547 decides at publication whether the transport
contract (which adds `mockwebserver3`) becomes a module of its own. NFR-8 amended (keep rules cover what reflection
reaches: `HttpClient`'s member names, SD-33); NFR-18/19/20 new.

### 6.16 `sdk-example` and `sdk-shrink-test`

SD-86, SD-87. `sdk-shrink-test` remains on toolchain 11, unpublished, ignored by the API check; its build script is
unchanged except for the rule files it extracts.

### 6.17 `sdk-benchmarks` and the allocation gate

SD-5–SD-9. Build script sketch (the `verifyAllocations` shape was run as a prototype, §B.6):

```kotlin
plugins { kotlin("jvm"); alias(libs.plugins.jmh) }
dependencies { jmhImplementation(project(":sdk-core")); jmhRuntimeOnly(libs.slf4j.nop) }
jmh { jmhVersion.set("1.37"); failOnError.set(true); profilers.add("gc"); warmupIterations.set(3); iterations.set(3); fork.set(1) }
// one JMHTask per launcher (JDK 21, JDK 11), each writing its own results file; verifyAllocations reads both
tasks.named("check") { dependsOn(verifyAllocations) }
```

`import java.util.Properties` is required in the script (inside a build script `java.` resolves to the `java {}`
extension). The benchmark sources are linted by ktlint; detekt does not reach a JMH source set (it reports
`NO-SOURCE`), which the module's build script states.
