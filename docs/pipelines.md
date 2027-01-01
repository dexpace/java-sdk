# Pipeline Mechanism

This document covers the design, architecture, and usage of the SDK's unified plugin pipeline
(`org.dexpace.sdk.core.http.pipeline`) and single execution engine, as #601 merges them.

## Table of Contents

- [Overview](#overview)
- [Execution Shape](#execution-shape)
- [Pipeline Builder and Sender](#pipeline-builder-and-sender)
- [Call State and Side Work](#call-state-and-side-work)
- [Plugins, Positions, and Ordering](#plugins-positions-and-ordering)
- [Hooks, Interceptors, and Chain](#hooks-interceptors-and-chain)
- [Runtime-Owned Slots](#runtime-owned-slots)
- [Built-in Plugins](#built-in-plugins)
- [Retry Eligibility and Defaults](#retry-eligibility-and-defaults)
- [Trusted Origins and Secret Hygiene](#trusted-origins-and-secret-hygiene)
- [Observability and CoreEvents](#observability-and-coreevents)
- [Async Dispatch and Cancellation](#async-dispatch-and-cancellation)
- [Fast Paths](#fast-paths)
- [Design Decisions](#design-decisions)
  - [Why plugins and nested interceptors, not flat ordered stages](#why-plugins-and-nested-interceptors-not-flat-ordered-stages)
  - [Why one engine serves both sync and async](#why-one-engine-serves-both-sync-and-async)
- [Usage Examples](#usage-examples)
- [File Index](#file-index)

---

## Overview

The SDK executes HTTP calls through a single immutable `HttpPipeline` that implements `Sender`
and wraps one `HttpTransport`. Cross-cutting behaviour is packaged as composable `HttpPlugin`
instances (or inline hooks and interceptors) that register handlers at well-defined positions or
configure one of the runtime-owned slots.

- **Single engine**: Both blocking `send(...)` and non-blocking `sendAsync(...)` run the same
  compiled `CallPlan` through one engine (`SyncDriver` / `AsyncDriver`), so redirect, retry,
  auth, secret-hygiene, and logging behaviour cannot drift between sync and async callers.
- **No owned resources**: `HttpPipeline` owns no threads, executors, schedulers, or connections,
  and has no `close()`. The transport and any caller-supplied executor or scheduler remain owned
  by the caller.
- **Immutable after build**: `HttpPipeline.Builder.build()` validates plugins, resolves handler
  order, compiles an immutable `CallPlan`, and returns a thread-safe `HttpPipeline`. Use
  `newBuilder()` to derive a modified copy without mutating the original pipeline.
- **Inspectable**: `pipeline.describe()` returns a deterministic multi-line summary of the
  transport, executors, installed plugins, resolved handler order, interceptors, runtime slots,
  unmatched constraints, trusted origins, registered secret names, and configuration warnings.

---

## Execution Shape

Every call through a non-fast-path `HttpPipeline` executes the following fixed sequence from
outermost to innermost:

```text
CALL position (interceptors wrapping onRequest / onResponse / onFailure hooks)
  → Redirect slot (Redirect)
    → Retry slot (Retry)
      → RateLimit slot (RateLimit)
        → ATTEMPT position (interceptors wrapping onRequest / onResponse / onFailure hooks)
          → Auth slot (Auth)
            → OutboundSecretFilterStage (always present)
              → Tracing slot (Tracing)
                → Logging slot (Logging)
                  → Decompression slot (Decompression)
                    → TransportStage (HttpTransport)
```

- `Position.CALL` runs once per call, outside Redirect, Retry, and RateLimit loops. Plugins like
  `Idempotency`, `UserAgent`, and `HttpErrorMapping` attach here so an idempotency key is
  stamped once across retries and HTTP error mapping inspects only the final response.
- The Redirect slot follows `3xx` responses across hops.
- The Retry slot retries eligible failed attempts within the active redirect hop.
- The RateLimit slot paces initial attempts, retries, and redirect hops against a shared permit
  clock (pausing `attemptTimeout` while waiting and returning unused permits on cancellation).
- `Position.ATTEMPT` runs once per transport attempt, inside Redirect, Retry, and RateLimit and
  outside Auth, Tracing, Logging, and Decompression. `DateHeader` attaches here so every attempt
  gets a fresh RFC 1123 `Date` header.
- The Auth slot attaches credentials, handles `401` challenges, and replays the attempt
  when an authenticator's `onChallenge` produces credentials.
- `OutboundSecretFilterStage` runs inline on every attempt (including auth challenge replays)
  after Auth and before Tracing, Logging, Decompression, and the transport.
- The Tracing slot manages call and attempt spans when `Tracing` is installed, wrapping the
  Logging slot so structured request/response/failure log events correlate with the active attempt
  span's MDC (`trace.id`, `span.id`).
- The Logging slot emits structured `http.request` / `http.response` log events and wraps
  observed response bodies when body logging is enabled.
- The Decompression slot requests `gzip`/`deflate` when the caller did not set `Accept-Encoding`
  (and skips `HEAD`, `Range`, and SSE requests), decodes compressed responses lazily, and strips
  `Content-Encoding` / `Content-Length` before `Logging` sees the plaintext body.
- `TransportStage` sends a single wire exchange. An asynchronous call awaits
  `HttpTransport.executeAsync(request, call)` when the transport is non-blocking; a blocking call,
  what an interceptor proceeds to, and every call of a blocking transport run
  `HttpTransport.execute(request, call)` on the thread they hold.

---

## Pipeline Builder and Sender

### `Sender`

`org.dexpace.sdk.core.client.Sender` is the caller-facing `fun interface` implemented by
`HttpPipeline`, paginators, adapters, and caller decorators:

- `send(request, options): Response` (the single abstract method)
- `send(request): Response` (uses `RequestOptions.EMPTY`)
- `sendAsync(request, options, executor): CompletableFuture<Response>`
- `sendAsync(request, options): CompletableFuture<Response>` (uses `executor()`)
- `sendAsync(request): CompletableFuture<Response>` (uses `executor()` and `RequestOptions.EMPTY`)
- `sendAsync(request, handler, options, executor): CompletableFuture<T>` (applies `ResponseHandler<T>` and closes the `Response` on every exit)
- `sendAsync(request, handler, options): CompletableFuture<T>`
- `sendAsync(request, handler): CompletableFuture<T>`
- `executor(): Executor?` (default `null`)

The `sendAsync` overloads that omit an `Executor` fail fast synchronously with
`IllegalStateException` if `executor()` returns `null`.

For an empty pipeline with **no** plugins installed (not even `Redirect` or `Retry`), use
`Sender.of(transport)`.

> **Forwarding contract**: Any decorator or custom `Sender` that forwards calls MUST pass
> `RequestOptions` through unchanged (or derive via `RequestOptions.newBuilder()`) so internal
> trust-anchor metadata — such as a paginator's seed origin — is preserved.

### `HttpPipeline`

`HttpPipeline.builder(transport)` starts a builder with **`Redirect` and `Retry` installed by
default**. Remove either with `remove(Redirect.ID)` / `remove(Retry.ID)`.

Application-level methods on `HttpPipeline.Builder`:

| Method | Purpose |
|---|---|
| `install(plugin)` | Installs an `HttpPlugin`; replacing an existing plugin with the same `id` in place. |
| `remove(pluginId)` | Removes the plugin with `pluginId` (no-op if absent). |
| `onRequest(position, order, hook)` | Registers an inline `RequestHook` at `Position.CALL` or `Position.ATTEMPT`. |
| `onResponse(position, order, hook)` | Registers an inline `ResponseHook`. |
| `onFailure(position, order, hook)` | Registers an inline `FailureHook`. |
| `intercept(position, order, interceptor)` | Registers an around-style `Interceptor`. |
| `defaults(options)` | Merges default `RequestOptions` per field onto existing defaults. |
| `executor(executor)` | Sets the default `Executor` used by `sendAsync` overloads that omit one. |
| `scheduler(scheduler)` | Sets an optional `ScheduledExecutorService` for non-blocking async retries and deadline timers, including the `timeout` of a call still queued on its executor. A call that has suspended needs a free executor thread to deliver its outcome, a timeout included. A queued call that times out may complete its future on a scheduler thread, so chain blocking work to that future with the `*Async` methods and an executor. |
| `clock(clock)` | Sets the `Clock` used for deadlines, sleeps, and timestamps (default `Clock.SYSTEM`). |
| `addTrustedOrigin(origin)` | Adds a normalized `(scheme, host, effectivePort)` origin to the trusted set (application-only). |
| `addSecretHeader(name)` | Registers a header name to strip on untrusted origins and redact in logs/events. |
| `addSecretQueryParameter(name)` | Registers a query parameter name to strip on untrusted origins and redact in logs/events. |
| `addContextPropagator(propagator)` | Registers a `ContextPropagator` captured once on `sendAsync` and restored around engine segments. |
| `addEventSink(sink)` | Registers an `EventSink` receiving observed pipeline events in registration order. |
| `build()` | Validates plugins, runs `install()` in topological order, resolves handler order, compiles `CallPlan`. |

Methods on a built `HttpPipeline`:

- `send(...)` / `sendAsync(...)` / `executor()` (from `Sender`)
- `newBuilder(): HttpPipeline.Builder` — returns a builder seeded with this pipeline's entries,
  defaults, and settings; calling `build()` re-runs every plugin's `install()` with a fresh
  install scope and shares transport and plugin instances.
- `asTransport(): HttpTransport` — exposes the pipeline as an `HttpTransport` for nesting inside
  another pipeline. Nested calls inherit the outer `Call`'s deadlines, cancellation, and trusted
  origins, and register an abort hook on the outer attempt so aborting the outer call also aborts
  the nested exchange. The `timeout` and `attemptTimeout` in the nested pipeline's own `defaults` do
  not apply to them (CALL-4): set them on the outer pipeline or call.
  To add `Auth` to an existing pipeline, use `newBuilder().install(auth)` rather than nesting. Under
  an outer pipeline with `Auth`, build the nested one without `Redirect`: its Redirect drops
  `Authorization` on every hop (REDIR-7), and the outer `Auth` does not run again to restore it.
- `describe(): String` — deterministic inspection report of the compiled pipeline, including
  unmatched `Order` constraints and any mismatch between `Idempotency`'s header and `Retry`'s
  `idempotencyHeader`.

---

## Call State and Side Work

`org.dexpace.sdk.core.client.Call` carries all per-call state across hops, retries, and threads
without any thread-local or global call registry:

| Member | Purpose |
|---|---|
| `id: Long` | Process-unique positive identifier (`0` for `Call.NONE`). |
| `options: RequestOptions` | Immutable merged options for the call (`timeout`, `attemptTimeout`, `maxRetries`, `security`, `operationName`, typed `AttributeKey` entries). |
| `hop: Int` / `attempt: Int` | Current redirect hop (0-based) and attempt within that hop (1-based). |
| `isCancelled: Boolean` | `true` once the call is cancelled (never `true` for a call-deadline abort). |
| `context: CapturedContext` | Thread-bound context captured at `sendAsync` (plus any active call span), restorable via `CapturedContext.restore()`. |
| `remainingTime(): Duration?` | Time remaining until the earliest active call/attempt deadline (including parent deadlines when bound), `Duration.ZERO` if passed, or `null` if unbounded. |
| `sleep(duration)` | Interruptible sleep bounded by active deadlines. |
| `await(future)` | Interruptible wait on a foreign `Future<T>` bounded by active deadlines (never cancels the foreign future on timeout). |
| `awaitCondition(condition)` | Loops a `TimedCondition` with remaining time until `await` returns `true`, a deadline passes, or the call is cancelled. |
| `fork(task)` | Structured concurrent subtask carrying this call's context, deadlines, and cancellation; awaited directly via `get`/`join`/`await` it claims unstarted tasks inline to prevent executor deadlock. |
| `sendSubrequest(request)` | Bound side request through the lazily built side pipeline (no `Auth`, no handlers), inheriting trusted origins, deadlines, and cancellation; throws `IllegalStateException` before sending if hop 0 carries a registered secret to an untrusted origin. |
| `detachedSideSender: Sender` | Unbound `Sender` through the same side pipeline with independent per-call options and this call's trusted origins (for work such as token refreshes that may outlive the call). |
| `onAbort(hook)` | Registers a non-blocking `Runnable` fired at most once when the attempt or call aborts. |
| `isObserved(event)` / `emit(event, payload)` | Zero-allocation guard and synchronous delivery to registered `EventSink`s. |

`Call.NONE` is passed when calling `HttpTransport.execute(request)` directly outside a pipeline.

**No re-entrant sends**: A handler (`RequestHook`, `ResponseHook`, `FailureHook`, or
`Interceptor`) MUST NOT call its own pipeline's `send` or `sendAsync` — doing so re-runs every
plugin (including `Auth`, which may be awaiting the handler). Use `call.sendSubrequest(...)`,
`call.detachedSideSender`, or `call.fork(...)` for side work instead.

---

## Plugins, Positions, and Ordering

### `HttpPlugin`

```kotlin
public interface HttpPlugin {
    public val id: String
    public val version: String? get() = null
    public val requiredPlugins: Set<String> get() = emptySet()
    public val minSdkVersion: String? get() = null
    public fun install(builder: HttpPipeline.Builder)
}
```

- **Identity and replacement**: Use a stable reverse-DNS `id` (e.g. `"com.acme.trace"`). Installing
  a plugin whose `id` is already present replaces it in place while preserving entry order. The
  `"dexpace."` prefix is reserved for the SDK's built-in plugin classes and enforced by exact
  class identity during `build()`.
- **Dependencies and SDK version checks**: `requiredPlugins` lists plugin IDs that must already be
  installed (never auto-installed). `minSdkVersion` specifies a minimum SDK version compared by
  Semantic Versioning 2.0 precedence. Without `sdk-core`'s own jar manifest, as in an application's
  shaded or shrunk jar, the running version is unknown, and the check is skipped with one warning
  naming the plugin.
- **Isolated install scope**: During `build()`, each plugin's `install(builder)` receives a
  dedicated per-install scope `HttpPipeline.Builder` guarded by a `ReentrantLock`. Plugins may
  register hooks, interceptors, context propagators, event sinks, secret headers/query params, or
  (for built-in plugins) configure their internal slot. Application-only methods (`install`,
  `remove`, `defaults`, `executor`, `scheduler`, `clock`, `addTrustedOrigin`, `build`) throw
  `IllegalStateException` on a plugin install scope. After `install()` returns, the scope is
  closed and every method on it throws `IllegalStateException`.

### `Position`

`org.dexpace.sdk.core.http.pipeline.Position` has two values:

- `Position.CALL` — runs once per call, outside Redirect, Retry, and RateLimit.
- `Position.ATTEMPT` — runs once per transport attempt, inside Redirect, Retry, and RateLimit and
  outside Auth, Tracing, Logging, and Decompression.

### `Order` and Kahn Topological Sorting

Ordering is resolved **once at `build()` time** by `OrderResolver` using **Kahn's algorithm**
with a smallest-`(entryIndex, regSeq)` tie-breaker (`PriorityQueue`):

1. **Plugin install order**: Plugins are sorted so every plugin listed in `requiredPlugins` installs
   before the plugin that requires it; ties break by entry position. Missing `requiredPlugins`
   targets and `requiredPlugins` cycles are collected and reported together in a single
   `IllegalStateException`.
2. **Handler execution order**: Within each `(Position, event)` group (`onRequest`,
   `onResponse`, `onFailure`, `intercept`), handlers declare optional relative constraints using
   `Order.before(...)`, `Order.after(...)`, `.andBefore(...)`, and `.andAfter(...)` (or
   `Order.NONE`). Ties break by `(entryIndex, regSeq)`.
   - Constraints targeting a plugin ID absent from that `(Position, event)` group are satisfied
     vacuously and reported as unmatched by `pipeline.describe()`.
   - Dependency cycles among handlers fail `build()` with an `IllegalStateException` naming the
     cycle members.
   - All configuration, version, dependency, reserved-ID, and ordering errors are collected,
     sorted, and thrown in one `IllegalStateException`.

---

## Hooks, Interceptors, and Chain

Four functional interfaces live in `org.dexpace.sdk.core.http.pipeline`:

- **`RequestHook`**: `onRequest(request: Request, call: Call): Request` — runs inline before
  downstream stages at its `Position`. MUST NOT block.
- **`ResponseHook`**: `onResponse(response: Response, call: Call): Response` — runs inline after
  downstream stages return at its `Position`. MUST NOT block.
- **`FailureHook`**: `onFailure(error: IOException, call: Call): IOException` — runs when an
  `IOException` is raised by its position's `RequestHook`s, anything downstream, or its
  position's `ResponseHook`s. Multiple `FailureHook`s fold in resolved order; throwing an
  `IOException` replaces the error (attaching the previous error as suppressed) and continues the
  fold. Unchecked exceptions bypass `onFailure` and propagate immediately. On a call its deadline
  ended, the hooks receive the SPI `org.dexpace.sdk.core.client.DeadlineExceededException`
  (surfaced to callers as `CallTimeoutException`) and their result stands; on a cancelled call the
  result is discarded and the call ends cancelled (`CallCancelledException`).
- **`Interceptor`**: `intercept(request: Request, chain: Chain): Response` — wraps a position's
  hooks and all downstream stages. Unlike hooks, an interceptor may block, short-circuit by
  returning a `Response` without calling `chain.proceed`, or call `chain.proceed` **multiple
  times**.

### `Chain`

- **`chain.proceed(request)` is re-callable.** Calling `proceed` again within the same
  interceptor invocation automatically closes the previous `Response` quietly before dispatching
  the new request, and re-runs the position's hooks and downstream stages. There is no cursor or
  copy method to forget.
- **Close a response you do not return.** The pipeline closes the previous response only when
  `proceed` is called again. An interceptor or `ResponseHook` that returns a different response in
  place of the one it received must close that one, or its connection stays open (`PIPE-53`):

  ```kotlin
  .intercept(Position.CALL) { request, chain ->
      val response = chain.proceed(request)
      if (response.status.code == 503) {
          response.close()
          cachedResponse(request)
      } else {
          response
      }
  }
  ```
- **`chain.with(key, value)` / `chain.attribute(key)`** attach and read scoped `AttributeKey<T>`
  values on a persistent singly-linked chain visible only downstream (never upstream).
- **Lifetime and thread guards**: Using a `Chain` after its interceptor invocation or call ends,
  calling `proceed` from another thread, or calling `proceed` from inside `Call.fork()` (even
  when claimed inline) throws `IllegalStateException`.

---

## Runtime-Owned Slots

Seven internal slots occupy fixed positions in the compiled `CallPlan`:

1. Redirect — configured by `Redirect`
2. Retry — configured by `Retry`
3. RateLimit — configured by `RateLimit`
4. Auth — configured by `Auth`
5. Tracing — configured by `Tracing`
6. Logging — configured by `Logging`
7. Decompression — configured by `Decompression`

Because `HttpPipeline.Builder.install(plugin)` replaces an existing plugin with the same `id`,
and slot configuration methods are `@JvmSynthetic internal` to `sdk-core`, each slot holds at most
one occupant per pipeline. `Monitor` is **not** a slot: it is a built-in plugin that registers an
`EventSink` on the builder so applications can subscribe to pipeline events dynamically.

---

## Built-in Plugins

All built-in plugins live in `org.dexpace.sdk.core.http.pipeline.plugins`:

| Plugin | `ID` | Default in `HttpPipeline.builder`? | Placement / Role |
|---|---|---|---|
| `Redirect` | `"dexpace.redirect"` | **Yes** | Redirect slot. Follows `3xx` responses (`maxHops = 3`, `allowedMethods = {GET, HEAD}`, `followSeeOther = false`, `allowSchemeDowngrade = false`, optional `RedirectPredicate`). |
| `Retry` | `"dexpace.retry"` | **Yes** | Retry slot. Iterative retry loop with backoff, server pacing headers, idempotency check, and optional attempt header. |
| `RateLimit` | `"dexpace.rate-limit"` | No | RateLimit slot. Token-bucket permit pacer (`permits(count, per)`, `burst`, `maxWait`). Pauses `attemptTimeout` while waiting, returns permits on cancellation, emits `CoreEvents.RATE_LIMIT_WAIT`, and refuses excess waits with `RateLimitedException`. |
| `Auth` | `"dexpace.auth"` | No | Auth slot. Applies configured `Authenticator`s according to `SecurityRequirement` and answers `401` challenges. A handler that must see or sign what `Auth` writes is an `Authenticator` registered last: hooks run before `Auth`, while the authenticators registered after the one that answers a `401` run again on its replay. |
| `Tracing` | `"dexpace.tracing"` | No | Tracing slot. Starts one call span per call and one child attempt span per transport attempt, wrapping `Logging` for MDC correlation (`trace.id`, `span.id`). |
| `Logging` | `"dexpace.logging"` | No | Logging slot. Emits structured `http.request`/`http.response` logs with redaction and observes response bodies via `ObservedResponseBody`. |
| `Decompression` | `"dexpace.decompression"` | No | Decompression slot. Injects `Accept-Encoding: gzip, deflate` when unset (skipping `HEAD`, `Range`, and SSE requests), inflates `gzip`/`deflate` response bodies lazily, and strips `Content-Encoding` and `Content-Length`. |
| `Monitor` | `"dexpace.monitor"` | No | Registers an `EventSink`; `subscribe(definition, handler)` returns an `AutoCloseable` `Subscription` for runtime event observation (synchronous delivery on the raising thread, with a sync re-entrancy guard). |
| `HttpErrorMapping` | `"dexpace.http-error-mapping"` | No | `Position.CALL` `onResponse`. Calls `response.throwOnError()` on final `4xx`/`5xx` responses (buffers up to 1 MiB into `ErrorResponse`, closes original body, throws typed `HttpException`). |
| `Idempotency` | `"dexpace.idempotency"` | No | `Position.CALL` `onRequest`. Stamps `Idempotency-Key` (default UUID) once per call on `POST`, `PUT`, `PATCH` (preserving existing headers by default). |
| `UserAgent` | `"dexpace.user-agent"` | No | `Position.CALL` `onRequest`. Appends (or replaces) `User-Agent` tokens (default `dexpace-sdk/<sdkver> jvm/<javaver>`). |
| `DateHeader` | `"dexpace.date-header"` | No | `Position.ATTEMPT` `onRequest`. Stamps RFC 1123 `Date` from `call.clock.now()` on every attempt so retries stay fresh for signed requests. |

---

## Retry Eligibility and Defaults

`Retry` (`Retry.builder()`) is configured with retry counts (not total attempts):

| Option | Default | Notes |
|---|---|---|
| `maxRetries` | `2` | 3 total sends (initial + 2 retries); `0` disables retries. |
| `baseDelay` | `200 ms` | Exponential backoff base delay (multiplier `2.0`, symmetric jitter `0.2` in `RetryBackoff`). |
| `maxDelay` | `8 s` | Upper cap on computed exponential backoff delays. |
| `maxWait` | `60 s` | Longest single wait including server pacing hints; longer waits give up. |
| `fixedDelay` | `null` | Optional flat delay replacing exponential backoff when no override or pacing hint applies. |
| `retryAfterHeaders` | `[Retry-After, Retry-After-Ms, x-ms-retry-after-ms]` | Consulted in order for server pacing hints. |
| `retryPredicate` | `Retry.defaultPredicate()` | False if cancelled/deadline-exceeded/interrupted; responses `408`, `429`, `500..599` except `501` and `505`; errors checking first `RetryClassifiable`, else `IOException`/`TimeoutException` in cause chain. |
| `delayStrategy` | `null` | Optional `RetryDelayStrategy` override consulted before pacing headers and backoff. |
| `idempotencyHeader` | `Idempotency-Key` | Presence makes a body-less non-idempotent request eligible for retry. |
| `attemptHeader` | `null` | Optional header stamped with the 1-based attempt number (`1`, `2`, ...). |

`ResponseHeaderRetryPredicate` is also provided for APIs that honour an explicit response header
(`X-Should-Retry` by default).

### Eligibility rules (including idempotency header)

In `RetryStage.isRetrySafe(request)`:

1. If the request carries a body, it is eligible when that body is resendable (`TransportFailures.isBodyResendable(request)` — i.e., replayable), whatever its method. Non-replayable bodies are never re-sent.
2. If the request has **no body**, it is eligible when either:
   - its method is in `IDEMPOTENT_METHODS`, **or**
   - it carries the configured `idempotencyHeader` (default `Idempotency-Key`).

So a **`POST` with a replayable body, such as JSON, IS re-sent without an idempotency header**,
although the server may already have handled it (a departure from RFC 9110 §9.2.2, #566). Where a
second one would do harm, install `Idempotency` if the API honours the key, or set `maxRetries(0)`
in the call's `RequestOptions`.

A **body-less `POST` IS re-sent when it carries the configured idempotency header** (e.g.
stamped by `Idempotency` or supplied by the caller). A body-less non-idempotent request without
that header is never re-sent.

`pipeline.describe()` emits a warning when `Idempotency` is installed with a different header
name than `Retry.idempotencyHeader`.

### Waiting between attempts

There is **no process-wide daemon retry scheduler**. On blocking `send(...)`, waits use
`call.sleep(...)` bounded by active deadlines. On `sendAsync(...)`, when `scheduler(...)` is
configured on `HttpPipeline.Builder`, waits schedule non-blockingly on that
`ScheduledExecutorService` (set `removeOnCancelPolicy = true` on `ScheduledThreadPoolExecutor`);
without a scheduler, waits fall back to `call.sleep(...)` on the executor thread.

---

## Trusted Origins and Secret Hygiene

`Origin` normalizes `http`/`https` URLs to `(scheme, host, effectivePort)` using ASCII-only case
folding and default ports (`80` for `http`, `443` for `https`):

- The call's **trust root** is the parent call's trust root (for nested/bound calls), else
  `RequestOptions.trustAnchor` (set internally by paginators), else the initial request URL.
- Applications may widen the trusted set using `HttpPipeline.Builder.addTrustedOrigin(origin)`.
  Plugins **cannot** call `addTrustedOrigin`. Only the normalized origin is kept; userinfo, path,
  query, and fragment are discarded, and wildcards or non-`http(s)` schemes are rejected.
- Built-in secret headers are always registered: `Authorization`, `Proxy-Authorization`, and
  `Cookie`. Applications and authenticators add more via `addSecretHeader(...)` and
  `addSecretQueryParameter(...)` (matched after UTF-8 percent-decoding and lower-casing).
- On every attempt (including auth challenge replays), `OutboundSecretFilterStage` checks whether
  the target origin is trusted:
  - **Trusted origin**: returns the request untouched with zero allocation.
  - **Untrusted origin (main pipeline)**: strips every registered secret header, every registered
    secret query parameter (keeping remaining query parameters byte-exact), and any URL userinfo,
    regardless of which caller or plugin added them. Emits `CoreEvents.SECRET_STRIPPED` when
    observed.
  - **Untrusted origin (side call, hop 0)**: throws `IllegalStateException` before sending,
    naming the secret(s) and redacted origin (never values).
- **Scope**: Secret checking covers headers, query parameters, and URL userinfo. Secrets written
  into a request body are outside its scope.

---

## Observability and `CoreEvents`

`org.dexpace.sdk.core.http.pipeline.events.CoreEvents` defines the 12 well-known
`EventDefinition<T>` constants emitted by the runtime and built-in plugins:

| Event constant | Name | Payload | Raised by |
|---|---|---|---|
| `CALL_STARTED` | `dexpace.call.started` | `CallStarted` | Runtime, before `CALL` handlers |
| `CALL_FINISHED` | `dexpace.call.finished` | `CallFinished` | Runtime, when terminal outcome is known |
| `ATTEMPT_STARTED` | `dexpace.attempt.started` | `AttemptStarted` | Runtime, immediately before each transport attempt |
| `ATTEMPT_FINISHED` | `dexpace.attempt.finished` | `AttemptFinished` | Runtime, after each attempt gets headers or fails |
| `RETRY_SCHEDULED` | `dexpace.retry.scheduled` | `RetryScheduled` | `Retry`, before waiting for next attempt |
| `RATE_LIMIT_WAIT` | `dexpace.rate-limit.wait` | `RateLimitWait` | `RateLimit`, on a permit wait (> 0) or refusal |
| `REDIRECT_FOLLOWED` | `dexpace.redirect.followed` | `RedirectFollowed` | `Redirect`, when following a redirect hop |
| `AUTH_CHALLENGED` | `dexpace.auth.challenged` | `AuthChallenged` | `Auth`, on handling an auth challenge |
| `CREDENTIAL_REFRESHED` | `dexpace.credential.refreshed` | `CredentialRefreshed` | Bearer authenticator on token refresh |
| `SECRET_STRIPPED` | `dexpace.secret.stripped` | `SecretStripped` | `OutboundSecretFilterStage`, on stripping secrets |
| `CALL_DEADLINE_EXCEEDED` | `dexpace.call.deadline.exceeded` | `CallDeadlineExceeded` | Runtime, unwinding after call deadline expiry |
| `CALL_CANCELLED` | `dexpace.call.cancelled` | `CallCancelled` | Runtime, unwinding after cancellation |

- Guard custom emissions with `call.isObserved(event)` so unobserved events allocate no payload.
- Register static sinks via `HttpPipeline.Builder.addEventSink(sink)`, or install `Monitor.create()`
  for runtime `subscribe(...)` / `Subscription.close()`.
- When `Monitor` has no subscribers, `observes` is a single volatile read with zero per-call
  allocation.
- Metrics are built outside `sdk-core` as a `Monitor` subscriber (there is no core metrics SPI).
- Tracing attaches via `Tracing.create(tracer)` (or `Tracing.builder().tracer(tracer).build()`).
  The `sdk-instrumentation-otel` module bridges OpenTelemetry via
  `OpenTelemetryTracer.create(otelTracer)`.

---

## Async Dispatch and Cancellation

`HttpPipeline.sendAsync(request, options, executor)` captures thread-bound context once on the
calling thread (built-in `MdcPropagator` plus any registered `ContextPropagator`s), creates a
`Call`, starts its call span there (if `Tracing` is installed) so the caller's current span is its
parent, and drives the compiled `CallPlan` through `AsyncDriver`.

- **Every external completion of the returned future aborts the call**: `cancel(false)`,
  `cancel(true)`, `complete(...)`, `completeExceptionally(...)`, `obtrudeValue(...)`, and
  `obtrudeException(...)` all cancel the underlying `Call` — there is no distinction where
  `cancel(false)` leaves background work running. Active blocking-region threads are
  interrupted, forks are cancelled, abort hooks fire, and any `Response` produced after
  completion is closed automatically.
- **Event-loop safety (`EventLoopCheck`)**: Executors implementing Netty's `EventExecutorGroup`
  are rejected synchronously with `IllegalStateException`; Reactor `NonBlocking` threads fail the
  returned future when the first task executes.
- **Context restoration**: Around each engine resumption, the engine restores the captured
  `ContextPropagator` scopes and makes the call span current (if configured).
- **Direct executor**: Passing `Runnable::run` executes resumptions on the completing thread
  while still routing through `Executor.execute`.

Adapter modules (`sdk-async-coroutines`, `sdk-async-reactor`, `sdk-async-netty`) layer directly
on top of `Sender.sendAsync`, bridging coroutine cancellation, Reactor `Mono` cancellation, and
Netty `Future` cancellation directly to the returned `CompletableFuture`.

---

## Fast Paths

When a compiled pipeline has **no** handlers, **no** runtime slots (`Redirect`, `Retry`,
`RateLimit`, `Auth`, `Tracing`, `Logging`, `Decompression`), **no** call span lifecycle, a
**blocking** transport, and **no** trusted origins, and the call has no parent and no explicit
`trustAnchor` with a valid origin URL:

- **Fast path 1**: If there are also no `EventSink`s, no `timeout`, and no `attemptTimeout`,
  `send(...)` invokes `transport.execute(request, Call.NONE)` directly.
- **Fast path 2**: Otherwise (events or deadlines present), a lightweight fast path runs without
  the full stage machinery.

This keeps `Sender.of(transport)` essentially zero-overhead for direct calls while keeping the
full plugin pipeline available when needed.

---

## Design Decisions

### Why plugins and nested interceptors, not flat ordered stages

Earlier designs used a flat list of stage-ordered steps with a cursor object that had to be
copied before re-driving downstream. That design had a silent failure mode (forgetting to copy
skipped downstream steps without throwing) and coupled ordering to a fixed stage enum.

The plugin pipeline replaces it with three cleaner mechanisms:

1. **Nested interceptors with re-callable `Chain.proceed`**: Interceptors naturally nest around
   downstream work, and calling `proceed(...)` more than once cleanly closes the previous
   response and re-runs the position's hooks and downstream stages. There is no cursor to copy.
2. **Runtime-owned slots for "exactly one" invariants**: The guarantee that there is at most one
   redirect handler, retry loop, rate limiter, auth handler, tracing stage, logging handler, and
   decompression stage survives as the seven internal runtime-owned slots (Redirect, Retry,
   RateLimit, Auth, Tracing, Logging, Decompression), enforced by plugin ID replacement and
   internal slot setters rather than a public stage enum.
3. **Inspection via `describe()`**: Post-build inspectability moves from reading a raw step list
   to `pipeline.describe()`, which prints the compiled stages, resolved handler order with
   reasons, interceptors, slots, unmatched constraints, trusted origins, secret names, and
   warnings.

### Why one engine serves both sync and async

Maintaining separate blocking and asynchronous pipeline implementations duplicates redirect,
retry, rate-limiting, auth, secret-hygiene, tracing, logging, and decompression logic and invites
subtle divergence. With one compiled `CallPlan` executed by `SyncDriver` (for `send`) and
`AsyncDriver` (for `sendAsync`), every built-in plugin and slot is written once as a suspend
function inside `sdk-core` (with no `kotlinx-coroutines` dependency — only Kotlin's stdlib
continuation machinery), and both sync and async callers observe identical semantics.

---

## Usage Examples

### Basic pipeline with defaults (`Redirect` + `Retry`), `Tracing`, and `Logging`

```kotlin
val monitor = Monitor.create()
val subscription = monitor.subscribe(CoreEvents.CALL_FINISHED) { event, _ ->
    logger.info("call={} status={}", event.callId, event.status)
}

val pipeline = HttpPipeline.builder(transport)
    .executor(executor)
    .addTrustedOrigin("https://api.example.com")
    .install(Idempotency.builder().build())
    .install(UserAgent.builder().addToken("my-app/1.0").build())
    .install(DateHeader.INSTANCE)
    .install(Tracing.create(tracer))
    .install(
        Logging.builder()
            .level(HttpLogLevel.HEADERS)
            .build(),
    )
    .install(Decompression.INSTANCE)
    .install(monitor)
    .install(HttpErrorMapping.INSTANCE)
    .defaults(
        RequestOptions.builder()
            .timeout(Duration.ofSeconds(30))
            .build(),
    )
    .build()

println(pipeline.describe())

pipeline.send(request).use { response ->
    val body = response.body.string()
    // ...
}

subscription.close()
```

### Custom plugin with `requiredPlugins`, `Order`, and hooks

```kotlin
class TenantHeaderPlugin(private val tenantId: String) : HttpPlugin {
    override val id: String = "com.acme.tenant"
    override val version: String = "1.0.0"
    override val requiredPlugins: Set<String> = setOf(UserAgent.ID)

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL, Order.after(UserAgent.ID)) { request, _ ->
            request.newBuilder()
                .setHeader("X-Tenant-Id", tenantId)
                .build()
        }
        builder.onFailure(Position.CALL) { error, call ->
            logger.warn("call={} failed: {}", call.id, error.javaClass.simpleName)
            error
        }
    }
}
```

### Interceptor re-calling `Chain.proceed`

```kotlin
val pipeline = HttpPipeline.builder(transport)
    .intercept(Position.ATTEMPT) { request, chain ->
        val first = chain.proceed(request)
        if (first.status.code == 418) {
            // Re-proceeding automatically closes `first` before sending again.
            val retryReq = request.newBuilder().setHeader("X-Brew", "coffee").build()
            chain.proceed(retryReq)
        } else {
            first
        }
    }
    .build()
```

### Async call with `ResponseHandler`

```kotlin
val textFuture: CompletableFuture<String> = pipeline.sendAsync(
    request,
    ResponseHandler { response -> response.body.string() },
)
// External completion (cancel(false), cancel(true), complete, completeExceptionally)
// aborts the in-flight call and closes any late response.
```

---

## File Index

Key files under `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/`:

| File | Visibility | Description |
|---|---|---|
| `HttpPipeline.kt` | public | Immutable `Sender` pipeline, `Builder`, `asTransport()`, `newBuilder()`, `describe()` |
| `HttpPlugin.kt` | public | `HttpPlugin` interface, reserved `"dexpace."` prefix and built-in class set |
| `Position.kt` | public | `Position` enum (`CALL`, `ATTEMPT`) |
| `Order.kt` | public | Declarative `Order.before` / `Order.after` constraints |
| `Hooks.kt` | public | `RequestHook`, `ResponseHook`, `FailureHook`, `Interceptor` |
| `Chain.kt` | public | Re-callable `Chain`, `ChainAttributes`, `ChainInvocation` guards |
| `OrderResolver.kt` | internal | Kahn topological sort with `(entryIndex, regSeq)` tie-breaker |
| `PipelineCompiler.kt` | internal | Validates plugins, runs `install()` scopes, compiles `CallPlan`, formats `describe()` |
| `CallPlan.kt` | internal | Immutable compiled execution plan |
| `Engine.kt` / `SyncDriver.kt` / `AsyncDriver.kt` | internal | Unified execution engine and sync/async drivers |
| `Suspensions.kt` | internal | Deadline-aware suspension primitives for the single engine |
| `Origin.kt` | internal | RFC 6454 origin normalization and trust matching |
| `OutboundSecretFilter.kt` | internal | Strips registered secrets on untrusted origins; rejects untrusted side calls at hop 0 |
| `SidePipeline.kt` | internal | Lazily built side pipeline backing `Call.sendSubrequest` and `Call.detachedSideSender` |
| `EventLoopCheck.kt` | internal | Rejects Netty event-loop executors and Reactor `NonBlocking` threads |
| `events/CoreEvents.kt` | public | The 12 well-known `EventDefinition` constants |
| `events/CoreEventPayloads.kt` | public | Immutable payload classes for `CoreEvents` |
| `events/EventDefinition.kt` | public | `EventDefinition<T>` and `EventSink` |
| `events/EventRedactor.kt` | internal | Redacts headers and URLs in emitted events |
| `plugins/Redirect.kt` / `RedirectStage.kt` | public / internal | Built-in `Redirect` plugin and slot stage |
| `plugins/Retry.kt` / `RetryStage.kt` | public / internal | Built-in `Retry` plugin, eligibility rules, and slot stage |
| `plugins/RetryBackoff.kt` / `RetryAfter.kt` | internal | Exponential backoff with jitter and server pacing header parser |
| `plugins/ResponseHeaderRetryPredicate.kt` | public | Retry predicate honoring `X-Should-Retry` |
| `plugins/RateLimit.kt` / `PermitClock.kt` / `RateLimitedException.kt` | public / internal / public | Built-in `RateLimit` plugin, permit clock, and refusal exception |
| `plugins/Auth.kt` | public | Built-in `Auth` plugin and Auth slot |
| `plugins/Tracing.kt` / `TracingStage.kt` | public / internal | Built-in `Tracing` plugin, Tracing slot, and call span lifecycle |
| `plugins/Logging.kt` / `LoggingStage.kt` | public / internal | Built-in `Logging` plugin and Logging slot |
| `plugins/Decompression.kt` | public | Built-in `Decompression` plugin and slot stage (`gzip` / `deflate`) |
| `plugins/AttemptTraceContext.kt` | internal | Shared attempt trace context and `error.type` formatting between `TracingStage` and `LoggingStage` |
| `plugins/ObservedResponseBody.kt` | internal | Records response body bytes as read without read-ahead |
| `plugins/RequestBodyPreview.kt` / `BodyPreviewFormat.kt` | internal | Request preview capture and preview formatting |
| `plugins/HttpLogLevel.kt` | public | `HttpLogLevel` enum |
| `plugins/Monitor.kt` | public | Dynamic event subscription plugin (`EventHandler`, `Subscription`) |
| `plugins/HttpErrorMapping.kt` | public | Maps final `4xx`/`5xx` responses to typed `HttpException`s |
| `plugins/Idempotency.kt` / `IdempotencyKeyGenerator.kt` | public | Stamps idempotency key header once per call |
| `plugins/UserAgent.kt` | public | Appends/replaces `User-Agent` identity tokens |
| `plugins/DateHeader.kt` | public | Stamps fresh RFC 1123 `Date` header on every attempt |
