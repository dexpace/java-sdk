Full text of the approved design (`docs/superpowers/specs/2026-12-14-pipeline-plugins-design.md`, not yet committed):

# Pipeline plugins redesign — design

**Date:** 2026-12-14 · **Base:** local `main` at `941cb74` · **Status:** draft for maintainer approval

This document redesigns how capabilities (redirect, retry, auth, logging, idempotency, and anything a
third party writes) attach to an HTTP call. It replaces the stage pipeline, its hand-mirrored async
twin, the unused recovery layer, and the context chain with one plugin model and one execution engine.

---

## 1. Intent

Give the SDK a plugin model that feels like Ktor's (`install` a plugin per capability), composes like
go-chi (plain interceptors, scoped pipelines), orders plugins like hapi (declared `before`/`after` by
plugin name), and that third parties can publish as their own Java or Kotlin libraries — without
costing any user performance they would avoid by not using the SDK.

### Why now

The December 2026 sweep (#475) found the current extension model expensive and unsafe in ways that
are structural, not incidental:

- **Two stacks that drift.** Every concern exists as a sync step and a hand-written async twin (~1.9k
  async lines mirroring ~1.7k sync lines). The async side has no redirect step, no key-credential
  step, no date step, and its auth replay skips the replayable-body check (#471, #218, #220).
- **A cursor that silently skips steps.** Re-driving the chain needs `PipelineNext.copy()`; forgetting
  it skips steps without an error (#443).
- **Slots for 4 meanings across 16 stages**, enforced by runtime checks and six abstract base classes
  whose only job is `final override val stage` (#446).
- **No per-call channel.** Redirect tells auth about a cross-origin hop through a fake request header
  that only `AuthStep` subclasses honour (#444). A custom-header API key is forwarded on cross-origin
  redirects (#228, critical).
- **Uninstallable capabilities.** `IdempotencyKeyStep` and `ClientIdentityStep` live in the unused
  recovery layer and cannot be added to `HttpPipeline` (#472).
- **Per-adapter context handling.** Each of the four async adapters copies SLF4J MDC by hand; trace
  context and other ThreadLocals do not cross threads at all.
- **No non-blocking I/O on Java 8 anyway.** OkHttp's `enqueue` runs the same blocking chain on its own
  pool (verified in OkHttp's `RealCall.AsyncCall.run`), with a 5-per-host limit that applies only to
  async calls.

## 2. Goals, non-goals, anti-goals

**Goals**
1. One plugin model for every capability, built-in or third-party, in Java or Kotlin.
2. Order-sensitive, security-critical concerns cannot be misordered or duplicated by anyone.
3. One implementation of each built-in concern, serving blocking, `CompletableFuture`, coroutine and
   Reactor callers.
4. Async and coroutine calls hold no thread while waiting for headers or backing off, when the
   transport is non-blocking and the path's plugins are non-blocking.
5. Features cost nothing unless configured; a pipeline is never slower than today's equivalent.
6. A stable, published plugin SPI and a published plugin test kit.
7. Plugins declare dependencies and relative order (hapi model); `build()` validates everything.
8. Runtime events are observable through a plugin, with the core only raising them.

**Non-goals**
- The body/I-O model (#474). Bodies stay as they are in this project. (§12 notes the one hedge: a
  push-based SSE parser.)
- SLF4J packaging (#473), the exception model (#449), pagination engine changes beyond taking a
  `Sender` (#461, #462), serde (#456).
- Hedging, `race`, a `suspend` interceptor shape for Kotlin authors, dependency version ranges,
  background tasks owned by plugins. Each can be added later without breaking the SPI (§13).

**Anti-goals** (failure even if it "works")
- A plugin, built-in or third-party, can cause credentials to reach an origin the caller did not trust.
- Java authors are second-class: any capability that requires writing Kotlin `suspend` code.
- Plugin correctness depends on the order users happen to write `install` lines.
- A user is better off calling the transport directly because the pipeline adds measurable overhead
  for features they did not configure.
- Two implementations of the same concern (sync/async) that can drift.

## 3. Constraints

- Java 8 bytecode for every module except `sdk-transport-jdkhttp` (11); Android/R8 consumers
  (`sdk-shrink-test`) must keep working.
- `sdk-core` has zero runtime dependencies beyond the Kotlin stdlib (SLF4J stays compile-only; #473 is
  separate). This rules out kotlinx-coroutines and Reactor in core.
- Explicit-API strict mode, `allWarningsAsErrors`, `apiCheck` (intentional changes need `apiDump`),
  Kover 80% aggregate line coverage, detekt.
- Codebase conventions: `ReentrantLock` over `synchronized`; blocking calls honour interrupts and
  surface `InterruptedIOException` with the flag restored; immutable models with builders.
- `docs/product-spec.md` is normative and wins over code; the sections this design changes must be
  rewritten alongside the code (§11).
- Pre-1.0 (`0.0.1-alpha.1`): breaking changes are allowed.

## 4. Approaches considered

| | Approach | Trade-off | Verdict |
|---|---|---|---|
| A | Keep the stage pipeline; patch it (#443 re-callable chain, #446 fewer stages, async parity) | Least churn; keeps two stacks and the drift class of bugs | Rejected |
| B | Sync-first: one blocking pipeline; async = run it on an executor; virtual threads on 21+ | Simplest. Async and coroutine calls hold a thread on JDK 8–20, including during backoff; JDK 11–20 high-concurrency async users would be better off without the SDK | Rejected (fails goal 4/anti-goal 4) |
| C | **One engine written as `suspend` internally (stdlib only); runtime-owned slots; plugins as non-blocking event handlers plus blocking interceptors as an escape hatch** | Meets every goal; costs an internal engine (~300–400 lines) and two plugin shapes | **Chosen** |
| D | Coroutine engine exposed to plugins (Ktor model) | Java authors cannot implement `suspend`; one blocking Java plugin silently blocks every call; kotlinx dependency or hand-rolled engine either way | Rejected |
| E | Reactor engine (azure-core's original model) | Reactor in core; azure-core later added sync paths and clientcore went sync-only | Rejected |

The maintainer chose C after B was shown to fail the performance constraint for coroutine and
Reactor callers.

## 5. Design overview

### 5.1 Shape of a call

```
send() ─► [CALL] ─► Redirect ─► Retry ─► [ATTEMPT] ─► Auth ─► secret check ─► Logging ─► transport
```

- **Positions** are where plugins attach: `CALL` runs once per logical call, outside redirects and
  retries; `ATTEMPT` runs on every attempt (inside retry and redirect, before auth).
- **Slots** — Redirect, Retry, Auth, Logging — are runtime-owned. Only the built-in plugins configure
  them; nobody can replace their loops, duplicate them, or reorder them. Third parties customise them
  through options and policies (retry predicates and delay functions, `Authenticator`s).
- The **secret check** is a runtime step, not a slot: it strips secrets bound for untrusted origins
  or plaintext URLs, no matter which plugin added them (§7.5).
- Signing (HMAC, SigV4, DPoP) is an `Authenticator` placed last in a security requirement, so it sees
  the final headers. There is no position after Auth.

### 5.2 Vocabulary

| Term | Meaning |
|---|---|
| Plugin | A named bundle with an `id`, optional `requires`/`requiresSdk`/`version`, and an `install(builder)` that registers handlers and configures slots |
| Handler | A registration at a position for one event: `onRequest`, `onResponse`, `onFailure` (non-blocking), or `intercept` (wrapping, may block) |
| Slot | A runtime-owned loop: Redirect, Retry, Auth, Logging |
| `Call` | The explicit per-call object: options, deadline, cancellation, attempt/hop, context, events, side requests |
| Engine | The internal `suspend` driver that runs every call for every kind of caller |

## 6. Public API

Names are proposals; the builder may adjust names but not shapes or semantics.

### 6.1 For callers

```kotlin
public class HttpPipeline : Sender {
    @Throws(IOException::class) public fun send(request: Request, options: RequestOptions = RequestOptions.EMPTY): Response
    // Async needs an executor: the per-call argument, else builder.executor(...); with neither it fails
    // fast (IllegalStateException). There is no default pool (keeps SEAM-18).
    public fun sendAsync(request: Request, options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null): CompletableFuture<Response>
    public fun <T> sendAsync(request: Request, handler: ResponseHandler<T>, options: RequestOptions = RequestOptions.EMPTY, executor: Executor? = null): CompletableFuture<T>
    public fun newBuilder(): HttpPipelineBuilder      // derived pipeline; shares transport and plugin instances
    public fun asTransport(): HttpClient              // nest this pipeline as another pipeline's transport
    public fun describe(): String                     // resolved order, reasons, unmatched constraints, blocking plugins
    public companion object { @JvmStatic public fun builder(transport: HttpClient): HttpPipelineBuilder }
}

public class HttpPipelineBuilder {
    public fun install(plugin: HttpPlugin): HttpPipelineBuilder      // same id again replaces it in place
    public fun remove(pluginId: String): HttpPipelineBuilder         // e.g. remove(Retry.ID)
    // Handlers without a plugin (anonymous: run in registration order, cannot be referenced by others)
    public fun onRequest(position: Position, order: Order = Order.NONE, handler: RequestHandler): HttpPipelineBuilder
    public fun onResponse(position: Position, order: Order = Order.NONE, handler: ResponseHandlerHook): HttpPipelineBuilder
    public fun onFailure(position: Position, order: Order = Order.NONE, handler: FailureHandler): HttpPipelineBuilder
    public fun intercept(position: Position, order: Order = Order.NONE, interceptor: Interceptor): HttpPipelineBuilder
    public fun defaults(options: RequestOptions): HttpPipelineBuilder
    public fun executor(executor: Executor): HttpPipelineBuilder              // default for sendAsync and fork; never shut down by the SDK
    public fun scheduler(scheduler: ScheduledExecutorService): HttpPipelineBuilder  // non-blocking backoff; never shut down by the SDK
    public fun clock(clock: Clock): HttpPipelineBuilder
    public fun propagate(propagator: ContextPropagator): HttpPipelineBuilder
    public fun trustOrigin(origin: URL): HttpPipelineBuilder                 // e.g. regional failover hosts
    public fun secretHeader(name: String): HttpPipelineBuilder               // never sent to untrusted origins; redacted in logs/events
    public fun eventSink(sink: EventSink): HttpPipelineBuilder               // plugin-facing (§9)
    public fun build(): HttpPipeline
}

public class RequestOptions {
    public val timeout: Duration?          // whole call, until the final response headers arrive
    public val attemptTimeout: Duration?   // each attempt, until its headers arrive
    public val maxRetries: Int?            // name kept from today to avoid off-by-one migrations
    public val security: SecurityRequirement?
    public val operationName: String?
    public fun <T : Any> attribute(key: AttributeKey<T>): T?
}

public fun interface Sender {
    @Throws(IOException::class) public fun send(request: Request, options: RequestOptions): Response
    public fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response> // default: run send on executor
    public companion object { @JvmStatic public fun of(transport: HttpClient): Sender }
}
```

- Redirect and Retry are installed by default; `remove(...)` disables them. Everything else is opt-in.
- `RequestOptions` merge per field: client defaults (`defaults`), then derived pipeline defaults, then
  the call's options. Options are caller-owned and immutable through the chain; handlers cannot
  weaken a call further down (they can only add attributes, §6.2).
- The pipeline owns nothing (not the transport, executor or scheduler), so it has no `close()`.
- Paginators take a `Sender` instead of an `HttpClient`.

### 6.2 For plugin authors (stable, published SPI)

```kotlin
public interface HttpPlugin {
    public val id: String                                   // reverse-DNS, e.g. "acme.ratelimit"; built-ins use "dexpace.*"
    public val version: String? get() = null                // informational; shown by describe()
    public val requires: Set<String> get() = emptySet()     // plugin ids that must be installed
    public val requiresSdk: String? get() = null            // minimum SDK version
    public fun install(builder: HttpPipelineBuilder)
}

public enum class Position { CALL, ATTEMPT }

public class Order private constructor(/* before: Set<String>, after: Set<String> */) {
    public companion object {
        @JvmField public val NONE: Order
        @JvmStatic public fun before(vararg pluginIds: String): Order
        @JvmStatic public fun after(vararg pluginIds: String): Order
    }
    public fun before(vararg pluginIds: String): Order   // chainable
    public fun after(vararg pluginIds: String): Order
}

public fun interface RequestHandler      { @Throws(IOException::class) public fun onRequest(request: Request, call: Call): Request }
public fun interface ResponseHandlerHook { @Throws(IOException::class) public fun onResponse(response: Response, call: Call): Response }
public fun interface FailureHandler      { public fun onFailure(error: IOException, call: Call): IOException }
public fun interface Interceptor         { @Throws(IOException::class) public fun intercept(request: Request, chain: Chain): Response }

public class Chain internal constructor(/* ... */) {           // final: only the SDK creates it
    public val call: Call
    @Throws(IOException::class) public fun proceed(request: Request): Response   // re-callable
    public fun <T : Any> with(key: AttributeKey<T>, value: T): Chain             // attribute visible further down only
    public fun <T : Any> attribute(key: AttributeKey<T>): T?                    // chain attribute, else call option attribute
}

public class Call internal constructor(/* ... */) {            // final: only the SDK creates it
    public val options: RequestOptions
    public val attempt: Int
    public val hop: Int
    public fun remaining(): Duration?                           // null when no timeout is set
    public val isCancelled: Boolean
    public val context: CapturedContext                         // run { } restores the call's context, e.g. in body wrappers
    // Waits (blocking code only; deadline-bounded; interrupt -> flag restored + InterruptedIOException;
    // timeout -> DeadlineExceededException, never retried; use the pipeline clock)
    @Throws(IOException::class) public fun sleep(duration: Duration)
    @Throws(IOException::class) public fun <T> await(future: Future<T>): T
    @Throws(IOException::class) public fun awaitUntil(wait: TimedWait)   // TimedWait: (remaining: Duration) -> Boolean
    public fun <T> fork(task: Callable<T>): CompletableFuture<T>           // structured; may not call chain.proceed (§7.4)
    @Throws(IOException::class) public fun send(request: Request): Response // side request bound to this call (§7.4)
    public val sideSender: Sender                                          // unbound side requests for work shared across calls (§7.4)
    public fun isObserved(event: EventDefinition<*>): Boolean
    public fun <T : Any> emit(event: EventDefinition<T>, payload: T)
    public fun onAbort(hook: Runnable)                          // transport-facing: native abort (e.g. OkHttp call.cancel())
}

public fun interface ContextPropagator { public fun capture(): Restorer }   // Restorer.restore(): AutoCloseable (restores previous on close)

public interface Authenticator {
    public val scheme: String                                   // OpenAPI securitySchemes name
    public val secretHeaders: Set<String> get() = setOf("Authorization")
    // scopes: from the selected alternative of the effective SecurityRequirement
    @Throws(IOException::class) public fun authenticate(request: Request, call: Call, scopes: List<String>): Request
    // Optional non-blocking path (same pattern as HttpClient.executeAsync): non-null only if it never
    // blocks; the built-in bearer authenticator implements it over the async token cache.
    public fun authenticateAsync(request: Request, call: Call, scopes: List<String>): CompletionStage<Request>? = null
    @Throws(IOException::class) public fun onChallenge(rejected: Request, response: Response, call: Call, scopes: List<String>): Request? = null
}
// Authenticators run in the order they are registered with the Auth plugin, not in requirement key
// order (OpenAPI requirements are unordered maps); signers are registered last.

public fun interface HttpClient : AutoCloseable {             // the transport
    @Throws(IOException::class) public fun execute(request: Request, call: Call): Response
    @Throws(IOException::class) public fun execute(request: Request): Response = execute(request, Call.NONE)
    public fun executeAsync(request: Request, call: Call): CompletionStage<Response>? = null  // non-null only if truly non-blocking
    override fun close() {}
}
```

Response helpers stay on `Response`: `buffered(maxBytes)` (bounded, replayable, untracked copy; closes
the original) and `peek(maxBytes)` (preview plus a response whose body still reads in full).

## 7. Runtime behaviour

### 7.1 Ordering and dependencies (hapi model)

- Each handler registration may carry `Order.before(ids)` / `Order.after(ids)`. Constraints relate only
  handlers **of the same event at the same position** (hapi: "on the same event"); otherwise
  registration order applies.
- `onRequest`, `onResponse`, `onFailure` lists are plain sequences in time: `before` = earlier,
  `after` = later. Interceptors form a nested chain: `before` = further out.
- **Layout inside a position:** interceptors wrap the position's event handlers:
  ```
  ──► [interceptors, outermost first] ──► [onRequest handlers] ──► next stage
  ◄── [interceptors unwind]           ◄── [onResponse / onFailure handlers] ◄──
  ```
  An interceptor that calls `proceed` again re-runs that position's event handlers.
- Resolution: stable topological sort per (position, event); registration order breaks ties. A
  constraint whose target is not present at that position and event is ignored but listed by
  `describe()` as unmatched.
- `requires`: every listed id must be installed, or `build()` fails. No auto-install. A plugin's
  `install()` always runs after the `install()` of everything it requires (hapi's
  `dependency(deps, after)` for free).
- `requiresSdk`: `build()` fails if the running SDK is older.
- `build()` reports every problem at once: missing requirements, cycles (ordering or `requires`), SDK
  too old, and constraints that can never hold.
- Derived pipelines (`newBuilder()`) re-run every `install()` and re-validate. Plugin state lives in
  the plugin instance, never in `install()`, so derived pipelines share it and `remove()` works.

### 7.2 Execution engine and runtimes

- The engine is written as `suspend` functions using only `kotlin.coroutines` intrinsics. No
  kotlinx-coroutines in core. One implementation of every slot serves every caller.
- **Sync `send()`** drives the engine on the caller's thread. If the engine suspends (async transport,
  scheduled backoff), the caller's thread parks and resumes the engine itself when woken (a
  "threadless executor" for that call). Blocking callers behave as today.
- **`sendAsync` and the adapters** start the engine on the pipeline's (or the given) executor. When the
  engine suspends, no thread is held. Continuations resumed by transport or scheduler threads are
  dispatched back to the executor: **the engine never runs plugin code on a transport's or the
  scheduler's threads.**
- **Hooks** (`onRequest`/`onResponse`/`onFailure`) run inline on the engine's current thread and must
  not block. **Interceptors** run on the engine's current thread; their `proceed` drives the rest of
  the call synchronously on that thread, so they hold it for the downstream duration.
- **Transport:** if `executeAsync` returns non-null, the engine suspends on it; otherwise it runs
  `execute` on the current engine thread (async path: an executor thread). OkHttp implements only
  `execute` (its async mode uses a thread anyway); the JDK transport implements both.
- **Backoff and waits inside slots** suspend when a scheduler is configured; without one they block
  the current engine thread.
- Threads held by an async call:

  | Configuration | Threads held |
  |---|---|
  | JDK transport, hooks only, scheduler set | None until headers; one while the caller reads the body |
  | Any wrapping interceptor on the path | One, for the downstream duration (free on virtual threads) |
  | OkHttp transport | One OkHttp thread for the transport call, regardless of plugins |
  | Cold token fetch, built-in bearer authenticator | None (it implements `authenticateAsync`) |
  | Cold token fetch, a blocking-only `Authenticator` | One, for the fetch |
  | Virtual-thread executor | Effectively none |

- `describe()` names the plugins that make a pipeline hold threads (interceptors) and whether the
  transport is non-blocking.

### 7.3 Responses and bodies

- **Re-send:** when an interceptor (or slot) calls `proceed` again, the response from its previous
  `proceed` is closed. To keep a copy across a re-send, use `response.buffered(max)`.
- **Abnormal exit:** if an exception or cancellation escapes `send`, every response the call received
  and still holds open is closed. Exceptions never carry live bodies (error mapping buffers, as
  `throwOnError` does today).
- **Normal return:** the caller owns what it receives, wrapped or not; the runtime closes nothing.
  An interceptor that discards a response it received and returns a different one must close the
  discarded one (contract tests detect leaks).
- **Non-replayable bodies:** re-sending relies on the body's existing consume-once guard, which throws
  with a clear message; requests are not wrapped, so the `FileRequestBody` fast path survives.
- **Body observers** (logging, metrics) record bytes as the caller reads them. A bounded read-ahead
  preview is opt-in at BODY level and only for bodies of known, bounded size; never for
  `text/event-stream` or unknown length. Logging is innermost, so it previews responses that Retry or
  Redirect will supersede before they are closed.

### 7.4 Cancellation, time, context, concurrency

**Cancellation**
- `Call` holds the cancellation state. Cancelling sets the flags first, then fires `onAbort` hooks
  (transport native abort, e.g. OkHttp `call.cancel()`), then interrupts any thread running blocking
  plugin or transport code, then resumes suspended points with cancellation.
- Retry, the waits and the transports check `Call` flags before classifying an error: a cancelled or
  deadline-aborted call is terminal and never retried, even if it surfaced as a plain `IOException`
  or `SocketException`.
- Any external completion of the returned future aborts the call: `cancel(true)`, `cancel(false)`,
  `orTimeout`, `completeExceptionally`.

**Time**
- `timeout` covers the call until the final response headers (across retries, redirects, waits).
  `attemptTimeout` covers each attempt until its headers. Body reads are governed by the transport's
  own idle timeouts, so streams and large downloads are not cut off.
- If no time is left before a send, `DeadlineExceededException` is thrown before sending (never a
  negative transport timeout). Transports must bound time to headers by `call.remaining()` (verified
  by the transport conformance tests, #455).
- Retry never waits past the deadline or its `maxWait`; if `Retry-After` exceeds either, it returns
  the response instead of waiting.

**Context**
- A sync `send` captures nothing (it is already on the caller's thread).
- `sendAsync` captures once, via the registered `ContextPropagator`s (MDC and the SDK trace context
  built in), on the calling thread. The engine restores the snapshot around every invocation of user
  code (handlers, interceptors, authenticators, event delivery), saving and restoring the previous
  state rather than setting and clearing it.
- Body wrappers run on whichever thread reads the body; `call.context.run { }` restores the call's
  context there.
- No per-thread "current call" state exists anywhere; everything travels on `Call`.

**Concurrency for plugin code**
- Plugin state is shared across concurrent calls and derived pipelines: use `java.util.concurrent`;
  never `synchronized` (virtual-thread pinning on JDK 21–23).
- Waiting: `call.sleep`, `call.await(future)`, `call.awaitUntil { remaining -> tryLock/tryAcquire/... }`.
  They never cancel a future they did not create.
- `call.fork(Callable)`: runs on the executor with the call's context, deadline and cancellation.
  A fork may not call `chain.proceed` (the engine runs one downstream path per call; concurrent
  re-sends such as hedging are deferred, §13). Forks are for side requests (`call.send`) and other
  work. When the registering interceptor returns, unfinished forks are cancelled and abandoned (not
  joined; responses their side requests produce later are closed on arrival). A fork not yet started
  when awaited runs inline on the waiter (no starvation deadlock on bounded pools). Without an
  executor, forks run inline when awaited.
- Side requests run through a **side pipeline**: the same transport with Redirect, Retry and Logging
  (Logging capped at HEADERS, so request bodies such as a token request's `client_secret` are never
  logged), and **no Auth and no handlers of any kind** (built-in or third-party). Recursion through the
  SDK's own paths is therefore impossible.
  - `call.send(request)`: bound to the call (inherits its deadline and cancellation); not a re-send.
  - `call.sideSender`: unbound, for work shared across calls (shared token fetches run detached with
    their own timeout). It is reached through the `Call`, so plugins never capture a sender in
    `install()`; derived pipelines share a transport, so whichever pipeline starts a shared fetch is
    equivalent.
- Shared token fetches run detached (their own timeout) and are cancelled only when no caller is
  waiting; each waiter waits with its own deadline. Token caches refresh ahead: a caller that finds
  the token near expiry starts one detached refresh and keeps using the still-valid token.
- Executors that are event loops (Reactor `parallel()`, Netty event loops) are rejected on first use.

### 7.5 Security

- **Trusted origins** = the origin of the request **passed to `send()`** plus `trustOrigin(...)`
  entries. No handler, built-in or third-party, can make an origin trusted by rewriting the URL; a
  plugin that legitimately moves calls to another host (failover, regional routing) documents that the
  application must `trustOrigin(...)` it.
- **Secrets** = `Authorization`, `Proxy-Authorization`, `Cookie`, every `Authenticator.secretHeaders`,
  and every `secretHeader(...)`.
- The secret check (after Auth, before Logging) removes secrets from any request whose origin is not
  trusted, regardless of who added them. It raises `SecretStripped` (§9). This replaces
  `CrossOriginRedirectMarker` and resolves #228.
- **Plaintext is unchanged from today:** Auth refuses to apply credentials over `http` and throws
  (AUTH-28), now enforced for every authenticator by the slot rather than by inheritance. The secret
  check does not touch headers the application set itself on a trusted origin, so localhost, sidecar
  and service-mesh setups keep working.
- The secret registry also drives redaction in logs and event payloads.

### 7.6 Misuse guards

`build()` failures are listed in §7.1. At runtime, these throw `IllegalStateException` with an
actionable message: using a `Chain` after its call completed; calling `proceed` from a thread other
than the one running the interceptor (side work belongs in `call.send` or `call.fork`). Calling the
same pipeline's `send` from inside its own handler is documented misuse (use `call.send`) and fails
loudly by recursion.

## 8. Built-in plugins

All are plugins with `dexpace.*` ids and `ID` constants. Slot plugins configure runtime-owned loops.

| Plugin | Kind | Behaviour |
|---|---|---|
| `Redirect` | Slot, default on | Today's rules (codes, method/body changes, hop limit, loop detection). State is allocated only when a redirect happens. Raises `RedirectFollowed` |
| `Retry` | Slot, default on | Backoff with jitter, `Retry-After`, `maxRetries`, `maxWait`, deadline-aware; retry-safety by method or by replayable body, and a request carrying the configured idempotency header counts as idempotent. Customised with function-valued options (`retryIf`, `delay`) replacing today's `protected open` hooks. Raises `RetryScheduled` |
| `Auth` | Slot | `Authenticator`s + default `SecurityRequirement` (#460); `RequestOptions.security` per call; single challenge replay gated by body replayability; HTTPS and trusted-origin rules. Bearer tokens via a token credential with single-flight, refresh-ahead caching. Raises `AuthChallenged`, `CredentialRefreshed` |
| `Logging` | Slot | Logs and spans only (metrics move to event subscribers). Per-call level via `Logging.LEVEL` attribute. Absent or NONE without a tracer = no work at all |
| `Idempotency` | CALL `onRequest` | Stamps the key once per call; retries re-send the same request, so the key is stable |
| `UserAgent` | CALL `onRequest` | Client identity headers (today's `ClientIdentityStep`) |
| `SetDate` | ATTEMPT `onRequest` | Fresh `Date` per attempt |
| `ThrowOnHttpError` | CALL `onResponse` | Maps 4xx/5xx to typed exceptions with buffered bodies |
| `Monitor` | Event subscriber hub | §9 |

The runtime itself (not Logging) opens one span for the whole call when a tracer is configured; the
Logging slot opens a child span per attempt.

## 9. Events and the Monitor plugin

**Core (raising only):**
- `EventDefinition<T>` typed keys (adding a key never breaks subscribers; no sealed hierarchy).
- `call.emit(definition, payload)` and `call.isObserved(definition)`. With no sink, raising is one
  field check: no payload allocation, no dispatch. Core and transports guard every emission with
  `isObserved`; third-party plugins can define and raise their own events the same way.
- `builder.eventSink(sink)`: the plugin-facing hook that receives raised events.
- Core event definitions:

  | Event | Raised by | Payload |
  |---|---|---|
  | `CallStarted` / `CallFinished` | Runtime | Call id, `operationName`, method, redacted URL, outcome, duration, attempts, hops |
  | `AttemptStarted` / `AttemptFinished` | Runtime, around the transport (includes auth replays) | Attempt, hop, status + header snapshot or error, time to headers |
  | `RetryScheduled` | Retry | Reason, delay, whether `Retry-After` was used, next attempt |
  | `RedirectFollowed` | Redirect | From, to, status, cross-origin flag, stripped header names |
  | `AuthChallenged` / `CredentialRefreshed` | Auth | Scheme, replayed or blocked (and why), refreshed ahead or forced |
  | `SecretStripped` | Secret check | Header names, target origin |
  | `DeadlineExceeded` / `CallCancelled` | Runtime | Phase, elapsed |
  | Connection events (optional) | Transport | OkHttp may bridge its `EventListener`; the JDK client has none |

- Payloads never contain live bodies, raw secrets or unredacted URLs (existing `UrlRedactor` and the
  secret registry).

**`Monitor` plugin (`dexpace.monitor`, opt-in, shipped in sdk-core):**
- `subscribe(definition, handler): Subscription` (`AutoCloseable`); subscribe/unsubscribe at any time
  (copy-on-write lists).
- Delivery is synchronous on the raising thread, in subscription order, with the call's context
  present; per call, events arrive in occurrence order. Optional `asyncExecutor` for heavy consumers
  (ordered per call only).
- A throwing subscriber is caught and logged; the call continues.
- Events raised on a thread while Monitor is delivering on that thread are dropped (prevents loops
  when a subscriber sends through the same pipeline). This flag lives in the plugin, not the core.
- Derived pipelines share the Monitor instance; events carry `operationName`.

Metrics (counters, histograms) leave the core: they become Monitor subscribers (a first-party
Micrometer/OTel metrics plugin can follow). `DefaultInstrumentationStep`'s metric code is removed.

## 10. Runtimes, adapters, performance, SPI stability

### 10.1 Adapters

| Module | Provides |
|---|---|
| `sdk-async-coroutines` | `suspend fun Sender.send(...)` (awaits `sendAsync`, cancels on `Job` cancellation, closes a response that arrives after cancellation); `Sender.events(request): Flow<ServerSentEvent>`. Executor: the pipeline's if configured, else `Dispatchers.IO.asExecutor()`; overridable per call |
| `sdk-async-reactor` | `Mono<Response>` and `Flux<ServerSentEvent>` (pull-based `Flux.generate`; fixes #324); dispose aborts the call; subscriber `Context` mapped through propagators. Executor: the pipeline's if configured, else `Schedulers.boundedElastic()`; overridable |
| `sdk-async-netty` | Netty `Future` over `sendAsync` with bidirectional cancellation |
| `sdk-async-virtualthreads` | **Deleted.** Use `Executors.newVirtualThreadPerTaskExecutor()` with `executor(...)`; MDC handled by propagators |

Adapter contract: make the runtime's context current on the calling thread, call `sendAsync`, map the
runtime's cancel to cancelling the future.

### 10.2 Performance

Rules (features cost nothing unless configured):
1. No handlers, no slots, no timeouts: `send` calls the transport directly with a shared `Call.NONE`.
2. Sync `send` never captures or restores context.
3. Empty options use defaults merged at build time.
4. Logging absent or NONE without a tracer adds no step, no body wrapping, no span.
5. Redirect and Retry allocate state only when a redirect or retry happens.
6. The clock is read only when a timeout is set.
7. Events cost one field check when unobserved.
8. All composition (sorting, validation, merging) happens in `build()`; derived pipelines are built
   once and reused.

Enforcement: a new unpublished JMH module (`sdk-benchmarks`) against a fake transport, baselined on
**today's** pipeline before any refactor. CI gates on bytes allocated per call (deterministic, via the
JMH GC profiler): no configuration may allocate more than today's equivalent pipeline plus the small
fixed margin accepted in §15, and the empty pipeline adds zero allocations over the bare transport. Latency is tracked, not gated. A test asserts
that an async call through the JDK transport with hooks only holds no thread while waiting for headers
or backing off.

### 10.3 Stable SPI rules (third-party plugins)

- Types users implement (`HttpPlugin`, the handler interfaces, `Interceptor`, `Authenticator`,
  `ContextPropagator`, `HttpClient`, `Sender`, `EventSink`) only ever gain members as real JVM default
  methods: compile with Kotlin's `-jvm-default` mode that emits default methods without
  `$DefaultImpls` (verify the exact flag for Kotlin 2.4; this also removes today's 16 shims, #469).
- Types only the SDK implements (`Chain`, `Call`, `Order`, `RequestOptions`) are final classes with
  internal constructors, so they can grow freely.
- Java-first signatures: `@Throws(IOException::class)`, `Callable`/named single-method interfaces
  (never Kotlin function types), `List`/`vararg String` (never varargs of lambdas), `@JvmStatic`,
  `@JvmField`.
- Published test kit `sdk-plugin-testing`: `HttpPluginContract` (JUnit 5 abstract class; ~20
  contract tests run on blocking, executor, virtual-thread, coroutine and Reactor paths: concurrency,
  cancellation mid-wait, re-sends, context visibility, derived-pipeline state sharing, no thread
  creation, every response closed, no secret reaching an untrusted origin) and `PluginHarness`
  (scripted transport, fake clock).
- The support matrix (#457) is a prerequisite: the published test kit fixes its JDK and JUnit majors
  as public API.

## 11. Impact on the specification and docs

`docs/product-spec.md` wins over code, so these sections are rewritten with the code, phase by phase:
§3.2–3.3 and SEAM-17/18 (one transport seam with optional async; front doors instead of bridges;
SEAM-18's rule survives as "async needs a caller-supplied executor, never a shared default pool"),
§4.5 (request options), §7 (execution context → `Call`), §8 (pipelines → plugins, positions, slots,
ordering; §8.2–8.3 recovery chain deleted), §9.4–9.5 (two-stack reconciliation and async trampoline
deleted), §10.2 (credential hygiene → secret check), §11 (authentication → `Authenticator`,
`SecurityRequirement`). New sections: plugins and ordering, events. `docs/pipelines.md` and
`docs/architecture.md` are rewritten; the companion spec's instrumentation and async-adapter
sections follow.

## 12. What is deleted and what it resolves

**Deleted:** `Stage`, `StagedSteps`, `HttpStep`, `AsyncHttpStep`, `PipelineNext`, `AsyncPipelineNext`,
both call-state classes, `AsyncHttpPipeline` and its builder, the six abstract pillar bases, every
`Async*Step`, `AsyncHttpClient` and the sync↔async bridges, the transports' hand-written async paths
except the JDK transport's `executeAsync`, `CrossOriginRedirectMarker`, the `pipeline` recovery layer
(its backoff and `Retry-After` math moves under the Retry plugin), `http.context` with `ContextStore`,
`OperationParams.toRequestContext`, the metric code in instrumentation steps, and the
`sdk-async-virtualthreads` module. Roughly 4,400 raw lines of main code before additions.

**Resolves or settles:** #228, #443, #444, #445, #446, #447, #459 (adapters), #460 (mostly), #467
(options and defaults), #468 (metrics), #469 (`$DefaultImpls`), #471, #472; makes moot #218, #220,
#222, #223, #235, #247 (async drift and async-only bugs); fixes #324.

**Hedge for #474 (not decided here):** the SSE parser becomes push-based (fed bytes) so a
non-blocking body source for streams can be added later without an API break.

## 13. Deferred (additive later, nothing needs them now)

Hedging (as a Retry mode, body-less idempotent requests only) and an internal `race`; a `suspend`
interceptor for Kotlin authors; dependency version ranges; conflict declarations; user overrides of an
author's ordering; plugin-owned background tasks; a non-blocking body for every response; transport
connection events beyond OkHttp.

## 14. Migration sequence

Strategy: **build the new runtime alongside the old one, move consumers over, then delete the old
one.** `main` never loses sync or async support between phases (today's code has cross-dependencies
that make deleting it piecemeal impossible: `DefaultRetryStep` and `HttpRetryOptions` import
`pipeline.step.retry`, and the whole async stack uses `Stage`). The new runtime lives in a new
package; its classes take the final names when the old package is deleted. Each phase keeps the build
green (intentional `apiDump`s, Kover ≥ 80%) and rewrites its spec sections.

0. **Baseline and spike.** JMH module and allocation gate on today's code. A throwaway spike of the
   engine answering: does the sync path stay within today's allocations; does an async call through
   the JDK transport hold no thread; do hooks feel right in Java and Kotlin? Settle the support
   matrix (#457).
1. **New runtime, sync and async.** In the new package: `Call`, `Chain`, `RequestOptions`, `Sender`,
   the `suspend` engine, the transport SPI (`execute(request, call)` + optional `executeAsync`),
   slots and positions, `HttpPlugin`/registrations/`Order`/resolution/`describe()`, the secret check
   and trusted origins. Backoff and `Retry-After` math are copied (not moved) so the old code keeps
   compiling. Transports implement the new SPI alongside the old one.
2. **Built-ins.** Port Redirect, Retry, Auth (`Authenticator`, `SecurityRequirement`), Logging,
   Idempotency, UserAgent, SetDate, ThrowOnHttpError to the new runtime.
3. **Move consumers.** Paginators (`Sender`), adapters (coroutines, Reactor, Netty), `sdk-example`,
   `sdk-shrink-test`.
4. **Delete the old runtime.** `http.pipeline` (sync and async), the recovery layer, `http.context`,
   `AsyncHttpClient` and bridges, the transports' old SPI and hand-written async paths (except the JDK
   transport's `executeAsync`), the virtual-threads module. The new classes take the final names.
5. **Events.** Core event definitions and emission; `Monitor`; move metrics to subscribers.
6. **SPI stabilisation.** `-jvm-default`, `apiDump`, publish `sdk-plugin-testing`, rewrite
   `pipelines.md` and `architecture.md`.

## 15. Risks

- **Engine cost and complexity** (stdlib-only coroutine driving, thread hand-off, context restore,
  cancellation). Mitigated by the phase-0 spike. Kotlin allocates a continuation per `suspend` frame
  even when nothing suspends, so the sync path may allocate slightly more than today. **Decided by the
  maintainer:** a small fixed overhead is accepted on the sync path (at most a handful of extra small
  objects per call, latency within measurement noise against a fake transport); the allocation gate
  is set to today's baseline plus that margin. If the spike exceeds the margin, the hot part of the
  engine is hand-written as an explicit state machine (still one implementation). kotlinx-coroutines
  in core and approach B are not fallbacks.
- **Hooks adoption.** If most third-party plugins need interceptors, non-blocking execution rarely
  applies and the second plugin shape buys little.
- **Behaviour changes users will notice:** `RequestOptions.timeout` changes meaning (per attempt →
  whole call to headers; `attemptTimeout` takes the old meaning); `HttpPipeline.builder` installs
  Redirect and Retry by default; OkHttp's 5-per-host async limit no longer applies (use a bulkhead);
  metrics require a subscriber.
- **Test migration volume:** `RetryStepTest` (2,232 lines) and `DefaultAsyncRetryStepTest` (753) and
  the async transport suites must be ported or replaced by table-driven tests run against the one
  engine.

## 16. Left to the builder

Exact class, package and module names; engine internals within §7.2's rules; event payload field
lists; error-message wording; the calibration of `maxWait` and other defaults; whether `Monitor`'s
async delivery ships in the first cut; the Netty adapter's exact shape.

## 17. Decision log

**Decided by the maintainer:** Ktor-style plugins and chi-style composition as the inspiration;
third parties will publish plugins as their own libraries; no performance users would avoid by not
using the SDK; coroutine and async calls should not hold threads (approach C over B); ordering follows
hapi (`before`/`after` by plugin name, plus dependencies); events are raised by core and consumed
through a plugin; metrics leave the core; agreement with the recommended decisions; if the engine
spike shows sync-path overhead, accept a small fixed margin, then fall back to a hand-written state
machine (§15).

**Calls made in this design (open to correction):** two positions (CALL, ATTEMPT) and four slots;
signing as the last authenticator instead of a position after Auth; trusted origins taken from the
request passed to `send()`, not after CALL handlers; plaintext handling unchanged from today (Auth
throws, the secret check only handles untrusted origins); `sendAsync` fails fast without an executor
(SEAM-18 kept) while the coroutines and Reactor adapters default to `Dispatchers.IO` and
`boundedElastic`; forks may not call `proceed` (one downstream path per call); side requests use a
side pipeline with no Auth and no handlers and Logging capped at HEADERS, reached through
`call.send` (bound) and `call.sideSender` (unbound), replacing `builder.sender`; `Authenticator`
gains scopes and an optional `authenticateAsync`, and authenticators run in registration order;
migration builds the new runtime alongside the old one; string plugin ids; per-event
`before`/`after` instead of inside/outside; interceptors wrap a position's event handlers; no
auto-install of dependencies; no dependency version ranges; `requiresSdk` as a minimum version;
Redirect and Retry on by default; `maxRetries` name kept; call timeout ends at final headers; the
pipeline owns no resources and has no `close()`; `fork` kept, `race` and hedging deferred; plugin
background tasks dropped in favour of refresh-ahead caching; detekt plugin rules dropped in favour of
contract tests; the virtual-threads module deleted; `Monitor` shipped inside sdk-core as opt-in;
event re-entrancy guard inside `Monitor`; the body model (#474) left out of scope with a push-based
SSE parser as a hedge.
