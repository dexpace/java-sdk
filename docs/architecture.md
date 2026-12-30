# Architecture Overview

This document provides a comprehensive overview of the `java-sdk` project architecture,
covering module structure, package responsibilities, design philosophy, and cross-cutting
concerns, as #601 merges them.

Code comments cite two documents. A requirement ID such as `RETRY-7` is in
[`product-spec.md`](product-spec.md), which is normative. `SD-nn`, a measurement `Mnn` and a bare
`§N.M` are in
[`superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`](superpowers/specs/2026-12-16-pipeline-plugins-system-design.md),
the plugin pipeline's design; a `§` after a named RFC or document cites that one.

## Table of Contents

- [Design Philosophy](#design-philosophy)
- [Module Structure](#module-structure)
- [Kotlin Package Map](#kotlin-package-map)
  - [I/O Layer](#io-layer)
  - [HTTP Layer](#http-layer)
  - [Body Logging](#body-logging)
  - [Authentication](#authentication)
  - [Call Model and Context Propagation](#call-model-and-context-propagation)
  - [Pipeline Architecture](#pipeline-architecture)
  - [Pagination](#pagination)
  - [Client Interface](#client-interface)
  - [Serialization](#serialization)
  - [Instrumentation](#instrumentation)
  - [Operation, Configuration, and Internal Utilities](#operation-configuration-and-internal-utilities)
- [Data Flow](#data-flow)
  - [Request Lifecycle](#request-lifecycle)
  - [Response Lifecycle](#response-lifecycle)
- [Cross-Cutting Design Decisions](#cross-cutting-design-decisions)
  - [Zero Dependencies](#zero-dependencies)
  - [JDK 8 Compatibility](#jdk-8-compatibility)
  - [Cross-Compile Toolchain Discipline](#cross-compile-toolchain-discipline)
  - [Immutability and Builders](#immutability-and-builders)
  - [Request URL Model](#request-url-model)
  - [Virtual Thread Safety](#virtual-thread-safety)
  - [Internal Visibility](#internal-visibility)
  - [Cancellation](#cancellation)
  - [Lifecycle](#lifecycle)
  - [Leak Detection](#leak-detection)
- [File Inventory](#file-inventory)

---

## Design Philosophy

The SDK is built around these principles:

1. **Zero-dependency core**: `sdk-core` has no third-party runtime dependencies beyond the
   Kotlin stdlib (`slf4j-api` is `compileOnly`; `kotlin-reflect` is not on the runtime
   classpath). No HTTP client implementation, no serialization library, and no concrete I/O
   implementation — not even Okio. Every JDK API used in `sdk-core` is available since Java 8.

2. **Modular composition**: Core components are interfaces or abstract classes. Concrete
   implementations are plugged in by consuming libraries. The SDK provides the abstractions,
   plugin pipeline, and plumbing, not the concrete HTTP transport.

3. **Concurrency-model agnostic**: The SDK uses non-pinning synchronization (`ReentrantLock` and
   atomic field updaters) and a single suspend-backed engine that drives both blocking `send`
   and non-blocking `sendAsync`. This works cleanly on platform threads, virtual threads (Project
   Loom), `Dispatchers.IO`, and reactive schedulers without leaking coroutine or reactive types
   into `sdk-core`.

4. **Immutable data, mutable builders**: HTTP models (`Request`, `Response`, `Headers`,
   `MediaType`) and compiled pipelines (`HttpPipeline`) are immutable. Mutation happens
   exclusively through builder APIs that produce new instances.

5. **Pluggable I/O**: `sdk-core` defines only I/O contracts (`Source`, `Sink`, `BufferedSource`,
   `BufferedSink`, `Buffer`). Concrete I/O implementations live in adapter modules (today:
   `sdk-io-okio3`). Performance characteristics are a property of the chosen adapter, not of the
   core.

---

## Module Structure

The Gradle modules are the `include(...)` lines of `settings.gradle.kts` (all under group
`org.dexpace`):

| Module | Purpose | JVM target | Published |
|---|---|---|---|
| `sdk-core` | All public contracts: HTTP models, plugin pipeline & single engine, `Call`, `Sender`, `HttpTransport`, auth, SSE, pagination, serde abstractions, instrumentation, I/O seam, operation params. | 8 | Yes |
| `sdk-io-okio3` | Okio 3.x implementation of `IoProvider` (auto-discovered via `ServiceLoader`). | 8 | Yes |
| `sdk-async-coroutines` | Kotlin coroutines adapter over `Sender.sendAsync`: `sendAwait`, SSE `Flow`. | 8 | Yes |
| `sdk-async-reactor` | Reactor `Mono`/`Flux` adapter over `Sender.sendAsync`: `sendMono`, SSE `Flux` with backpressure. | 8 | Yes |
| `sdk-async-netty` | Netty `Future` adapter over `Sender.sendAsync`: `sendNettyFuture` with bidirectional cancellation. | 8 | Yes |
| `sdk-transport-okhttp` | OkHttp 5.x `HttpTransport` reference transport. | 8 | Yes |
| `sdk-transport-jdkhttp` | `java.net.http.HttpClient` (JEP 321) `HttpTransport` reference transport. | **11** | Yes |
| `sdk-serde-jackson` | Jackson 2.18 `Serde` implementation + `Tristate`, `OpenEnum`, `JsonField`, `JsonValue` modules. | 8 | Yes |
| `sdk-plugin-testing` | Conformance kit (`HttpTransportContract`, `PluginHarness`, `HttpPluginContract`, `PinnedThreadListener`). | 8 | No |
| `sdk-instrumentation-otel` | OpenTelemetry tracer bridge (`OpenTelemetryTracer.create(...)`). | 8 | No |
| `sdk-shrink-test` | Test-only R8 shrink-survival guard verifying shipped consumer keep-rules. | **11** | No |
| `sdk-example` | Runnable end-to-end usage sample (`ExampleApp`, `SimpleGetApp`). | 8 | No |
| `sdk-benchmarks` | JMH benchmarks and per-call allocation gate (`:sdk-benchmarks:verifyAllocations`). | 8 | No |

```text
java-sdk/
  sdk-core/
    src/main/kotlin/org/dexpace/sdk/core/
      SdkBuilder.kt                   Generic SdkBuilder<out T>
      InternalDexpaceApi.kt           @InternalDexpaceApi opt-in marker
      auth/                           Authenticators, tokens, RFC 7235 challenges
      client/                         Call, HttpTransport, Sender, ProxyOptions, ClaimableFutureTask, TimedCondition, TransportFailures
      config/                         Configuration, Clock
      http/common/                    Headers, HttpHeaderName, HeaderValidation, MediaType, Protocol, ETag, HttpRange, QueryParams, RequestConditions
      http/pipeline/                  HttpPipeline, HttpPlugin, Position, Order, Hooks, Chain, single engine, Origin, OutboundSecretFilter
      http/pipeline/events/           CoreEvents, payloads, EventDefinition, EventSink, EventRedactor
      http/pipeline/plugins/          Redirect, Retry, Auth, Tracing, Logging, Monitor, HttpErrorMapping, Idempotency, UserAgent, DateHeader
      http/request/                   Request, RequestOptions, AttributeKey, RequestBody, FileRequestBody, MultipartBody, ObservedRequestBody, Method
      http/response/                  Response, ResponseBody, ResponseHandler, ParsedResponse, PeekedResponse, Status, extensions
      http/response/exception/        HttpException, HttpExceptionFactory, HttpExceptions, DeadlineExceededException, NetworkException, RetryClassifiable
      http/sse/                       ServerSentEvent, parser, reader, listener, SseStream, TypedSseStream, SseMapper
      instrumentation/                Tracer, Span, TracingScope, ContextPropagator, CapturedContext, MdcPropagator, ClientLogger, LeakDetector
      internal/                       Shared internal helpers (see File Inventory)
      io/                             Source, Sink, BufferedSource, BufferedSink, Buffer, IoProvider, Io, Sources, TeeSink
      operation/                      OperationRequest, OperationRequestAssembler
      pagination/                     Page, PageResult, CloseablePages, Paginator, AsyncPaginator, strategies, PagedIterable, PageWalker
      serde/                          Serde, Serializer, Deserializer, SerdeException, TypeRef, Tristate, OpenEnum, JsonField, JsonValue
  sdk-io-okio3/
  sdk-async-coroutines/
  sdk-async-reactor/
  sdk-async-netty/
  sdk-transport-okhttp/
  sdk-transport-jdkhttp/
  sdk-serde-jackson/
  sdk-plugin-testing/
  sdk-instrumentation-otel/
  sdk-shrink-test/
  sdk-example/
  sdk-benchmarks/
```

`sdk-core` is written entirely in Kotlin — there is no `src/main/java` tree. Adapter modules
depend on `sdk-core` and bring their own third-party library; consumers pay only for what they
use.

---

## Kotlin Package Map

### I/O Layer

**Package**: `org.dexpace.sdk.core.io`

Interface contracts plus a single factory seam (`IoProvider`). `sdk-core` contains no concrete
I/O implementation — that lives in adapter modules (today: `sdk-io-okio3`). `Io.provider`
uses an explicit `Io.installProvider(...)` when provided, otherwise auto-discovers a single
provider via `ServiceLoader`. Zero or multiple providers with no explicit install throw
`IllegalStateException`.

| Type | Visibility | Role |
|---|---|---|
| `Source` | public | Primitive byte source (`read(Buffer, byteCount): Long`) |
| `Sink` | public | Primitive byte sink (`write(Buffer, byteCount)`, `flush()`) |
| `BufferedSource` | public | Typed reads: byte arrays, UTF-8 strings, lines, peek, `java.io` |
| `BufferedSink` | public | Typed writes: byte arrays, UTF-8 strings, `writeAll`, `java.io` |
| `Buffer` | public | In-memory queue (`Source` + `Sink` + `snapshot()` for body previews) |
| `IoProvider` | public | Single factory the adapter implements |
| `Io` | public | `provider` getter + `installProvider(...)` |
| `Sources` | internal | `Source.readStrict` zero-byte-read guard (`IO-1`, `BODY-25`) |
| `TeeSink` | internal | `BufferedSink` that mirrors writes up to `tapLimit` into a `Buffer` or `TeeSink.Tap` |

See [I/O Module](io.md) for full design documentation.

### HTTP Layer

The core HTTP models live under `org.dexpace.sdk.core.http.*`:

- **`http.request`**: `Request`, `Request.Builder`, `RequestOptions`, `AttributeKey`,
  `RequestBody` (`isReplayable()` / `toReplayable()`), `FileRequestBody` (replayable, streamed from
  disk on each write), `MultipartBody`, `ObservedRequestBody` (internal), `Method`.
- **`http.response`**: `Response`, `Response.Builder` (`Closeable`), `ResponseBody`,
  `ResponseHandler`, `ParsedResponse`, `PeekedResponse`, `Status` (total `fromCode(code)` never
  throws), and `ResponseExtensions`.
- **`http.response.exception`**: `HttpException` (with `isRetryable` flag derived from
  `RetryClassifier`), `HttpExceptionFactory`, typed status subclasses in `HttpExceptions`,
  `DeadlineExceededException`, `NetworkException`, and the `RetryClassifiable` interface.
- **`http.common`**: `Headers`, `HttpHeaderName`, `HeaderValidation`, `MediaType`,
  `CommonMediaTypes`, `Protocol`, `ETag`, `HttpRange`, `PercentEncoding`, `QueryParams`,
  `RequestConditions`.
- **`http.sse`**: `ServerSentEvent`, `ServerSentEventParser`, `ServerSentEventReader`,
  `ServerSentEventListener`, `SseMapper`, `SseStream`, `TypedSseStream`, and extensions.

#### Body Logging

Request and response body logging have different designs:

| Type | Package | Visibility | Role |
|---|---|---|---|
| `ObservedRequestBody` | `http.request` | internal | Wraps a non-replayable `RequestBody` and mirrors bytes through `TeeSink` (via `TeeSink.Tap`) into a `ReentrantLock`-guarded `BoundedPreviewBuffer` up to `tapLimit`, counting remaining bytes via lock-free `AtomicLong` for concurrent snapshot reads (`XCUT-11`; replayable bodies are left unwrapped for transport fast paths) |
| `ObservedResponseBody` | `http.pipeline.plugins` | internal | Observes response-body bytes as the caller reads them without reading ahead (`BODY-38`), emitting a bounded preview copy once at EOF, read error, or `close()` |

Optional read-ahead preview capture is opt-in via `Logging.Builder.enableReadAheadPreview(true)`.
See [HTTP Body Logging & Concurrency](http-body-logging-and-concurrency.md) for full design
documentation.

### Authentication

**Package**: `org.dexpace.sdk.core.auth`

`Authenticator`s apply credentials to outgoing requests and answer `401` origin challenges inside
the `Auth` plugin. `AuthChallengeParser` parses RFC 7235 `401`/`407` challenges and standalone
`ChallengeHandler`s answer parsed challenges (not wired into `Auth`, #464; `ProxyOptions.challengeHandler`
is currently ignored by shipped transports, which handle Basic proxy `407` via
`ProxyOptions.username`/`password`):

| Type | Role |
|---|---|
| `Authenticator` | Strategy interface declaring `scheme`, `secretHeaders`, `secretQueryParameters`, `authenticate`, `authenticateAsync`, `onChallenge` |
| `ApiKeyAuthenticator` | Header, query-parameter, or cookie API-key authenticator |
| `HttpBasicAuthenticator` | RFC 7617 Basic authenticator |
| `HttpBearerAuthenticator` | OAuth bearer authenticator backed by `TokenCredential` and `BearerTokenCache` |
| `TokenCredential` / `TokenRequest` / `BearerToken` / `BearerTokenCache` | Token acquisition and caching primitives |
| `SecurityRequirement` | Declares alternative scheme requirements (`ANONYMOUS`, `of(...)`, `or(...)`) |
| `ChallengeHandler` / `AuthorizationHeader` | Answers parsed `AuthChallenge` sets |
| `BasicChallengeHandler` / `DigestChallengeHandler` / `CompositeChallengeHandler` | RFC 7617 Basic, RFC 7616 Digest (`DigestAlgorithm`), and composite challenge handlers |
| `AuthChallengeParser` / `AuthChallenge` | Parses `WWW-Authenticate` / `Proxy-Authenticate` headers |

The matching pipeline plugin (`Auth`, id `"dexpace.auth"`) lives in `http.pipeline.plugins`.

### Call Model and Context Propagation

There is no context promotion chain or global call store. Per-call state travels explicitly on
`org.dexpace.sdk.core.client.Call`:

| Type | Package | Role |
|---|---|---|
| `Call` | `client` | Process-unique `id`, merged `options`, `hop`/`attempt`, `isCancelled`, `remainingTime()`, `sleep`/`await`/`awaitCondition`, `fork`, `sendSubrequest`, `detachedSideSender`, `onAbort`, `isObserved`/`emit`, `context` |
| `AttributeKey<T>` | `http.request` | Typed key for `RequestOptions` and scoped `Chain.with(...)` / `Chain.attribute(...)` values |
| `ContextPropagator` / `ContextSnapshot` / `ContextScope` | `instrumentation` | SPI captured once on `sendAsync` and restored around each engine segment |
| `CapturedContext` | `instrumentation` | Holds captured propagator snapshots plus the call `Span` (when configured) |
| `MdcPropagator` | `instrumentation` (internal) | Built-in SLF4J MDC propagator (automatically active when `slf4j-api` is present at runtime) |

### Pipeline Architecture

One unified engine (`Engine`, `SyncDriver`, `AsyncDriver`, `CallPlan`, `PipelineCompiler`) in
`org.dexpace.sdk.core.http.pipeline` executes both blocking `send(...)` and non-blocking
`sendAsync(...)`:

- `HttpPipeline` implements `Sender` and owns no resources (no `close()`).
- `HttpPlugin` bundles hooks, interceptors, context propagators, event sinks, secret names, or
  (for built-in plugins) one of the five runtime-owned slots (Redirect, Retry, Auth, Tracing,
  Logging).
- `Position` defines two positions: `CALL` (outside Redirect/Retry) and `ATTEMPT` (inside
  Redirect/Retry, outside Auth/Tracing/Logging).
- `Order` constraints and `HttpPlugin.requiredPlugins` are resolved once at `build()` time using
  Kahn's algorithm (`OrderResolver`).
- `Interceptor` wraps downstream stages with a re-callable `Chain.proceed(request)`.
- `OutboundSecretFilterStage` always runs after Auth and before Tracing, Logging, and the
  transport.
- Built-in plugins (`http.pipeline.plugins`): `Redirect`, `Retry`, `Auth`, `Tracing`, `Logging`,
  `Monitor`, `HttpErrorMapping`, `Idempotency`, `UserAgent`, `DateHeader`.
- Core events (`http.pipeline.events`): `CoreEvents` defines 11 typed `EventDefinition` constants
  observed via `EventSink` or `Monitor`.

See [Pipeline Mechanism](pipelines.md) for full design documentation.

### Pagination

**Package**: `org.dexpace.sdk.core.pagination`

One unified package over `Sender`, offering strategy-driven and functional styles over a single
`Page` type:

| Type | Role |
|---|---|
| `Page<T>` / `PageResult<T>` | `Page<T>` is `Closeable` and exposes the live per-page `Response` alongside materialized `items` and metadata (`statusCode`, `headers`, `request`). `PageResult<T>` is the strategy parse result. |
| `CloseablePages<T>` | Auto-closing, single-use page-level view returned by `byPage()`. |
| `Paginator<T>` | Sync paginator taking a `Sender`; exposes `items`, `stream`, and `byPage`, with `maxPages` safety cap. |
| `AsyncPaginator<T>` | Non-blocking counterpart taking a `Sender` and optional `Executor` (`forEachAsync`, `collectAllAsync`, `forEachPageAsync`). |
| `PaginationStrategy<T>` | Parses a response into `PageResult<T>`. |
| `CursorPaginationStrategy` / `PageNumberPaginationStrategy` / `LinkHeaderPaginationStrategy` | Shipped strategies (plus `CursorResult`, `ItemsExtractor`, `PaginationOptions`, `RequestRebuilder`). |
| `PagedIterable<T>` | Functional, transport-agnostic first/next-page fetcher with `maxPages`. |
| `PageWalker<T>` (internal) | Shared driver behind the sync views. |

**Trust root and cross-origin hygiene (`TRUST-9`, `PAGE-37`)**: Both `Paginator` and
`AsyncPaginator` set the initial request's URL as the call's trust root on every page's
`RequestOptions`, so a cross-origin next page is untrusted by the pipeline (Auth skips it and
`OutboundSecretFilterStage` strips registered secrets). Paginators also strip built-in secret
headers (`Authorization`, `Proxy-Authorization`, `Cookie`) and URL userinfo themselves before
dispatching cross-origin or origin-less pages (protecting non-pipeline `Sender` lambdas too), and
stop on non-`http(s)` targets or targets refused by `canSend`.

### Client Interface

**Package**: `org.dexpace.sdk.core.client`

`HttpTransport` is the low-level transport SPI invoked by `HttpPipeline`:

```kotlin
public fun interface HttpTransport : AutoCloseable {
    @Throws(IOException::class)
    public fun execute(request: Request, call: Call): Response

    @Throws(IOException::class)
    public fun execute(request: Request): Response = execute(request, Call.NONE)

    public fun executeAsync(request: Request, call: Call): CompletionStage<Response>? = null

    public fun isNonBlocking(): Boolean // true when concrete class overrides executeAsync

    public fun canSend(url: URL): Boolean = !UrlSyntax.hasMalformedAuthorityOrPath(url)

    override fun close() { /* default no-op */ }
}
```

- Transports execute a single HTTP exchange on the wire without following redirects, retrying,
  or answering origin auth challenges.
- They bound time-to-headers by `call.remainingTime()`, register abort hooks via `call.onAbort(...)`,
  check `TransportFailures.checkBeforeSend`, and classify native failures via
  `TransportFailures.classify` / `TransportFailures.classifyInterrupted`. An `executeAsync` uses
  `TransportFailures.checkBeforeSendAsync` and `TransportFailures.classifyAsync` instead, which
  ignore the submitting thread's interrupt flag.
- Override `executeAsync` only when the transport starts the exchange without blocking the
  calling thread; the default returns `null`, signaling the engine to run `execute` on the call's
  executor. The engine calls it only where awaiting its stage frees the thread: a blocking call,
  and what an interceptor proceeds to, run `execute` on the thread they hold (`SEAM-16`).
- `isNonBlocking()` reports whether the transport offers a non-blocking `executeAsync` path. Its
  reflective default checks whether the concrete class overrides `executeAsync(Request, Call)` or
  inherits an override of it (returning `false` if neither), and looks above a
  compiler-generated bridge for the method it calls; built-in transports override it explicitly
  (`OkHttpTransport` returns `false`, `JdkHttpTransport` returns `true`, and
  `HttpPipeline.asTransport()` returns its inner transport's mode). Delegating transports MUST
  delegate `isNonBlocking()` alongside `canSend(url)` and pass `Call` unchanged (`SEAM-11`,
  `TRANSPORT-34`).
- `canSend(url)` defaults to `!UrlSyntax.hasMalformedAuthorityOrPath(url)` — returning `false` for
  `http`/`https` URLs with no authority, URLs pairing a non-empty authority with a non-empty path
  not starting with `'/'`, and URLs whose authority contains `'?'`, `'#'`, `'/'`, or `'\\'`, and
  `true` otherwise (`TRANSPORT-38`). Transports override it to also reject schemes, hosts, or ports
  their native client refuses before dispatch.
- Two reference transports ship today: `sdk-transport-okhttp` (OkHttp 5.x, Java 8) and
  `sdk-transport-jdkhttp` (`java.net.http.HttpClient`, Java 11).

`Sender` is the caller-facing send seam implemented by `HttpPipeline`, paginators, adapters, and
caller decorators; `Sender.of(transport)` returns an empty pipeline with no plugins installed.
`pipeline.asTransport()` nests a pipeline back under `HttpTransport`.

### Serialization

**Package**: `org.dexpace.sdk.core.serde`

| Type | Role |
|---|---|
| `Serde` | Bundle exposing `serializer` and `deserializer` for one wire format |
| `Serializer` | Encodes values to bytes / strings / streams |
| `Deserializer` | Decodes from `String`, `ByteArray`, or `InputStream` using `Class<T>` or `TypeRef<T>` |
| `SerdeException` | Typed serialization/deserialization failure |
| `TypeRef<T>` | Captures generic type tokens without third-party dependencies |
| `Tristate<T>` | Three-valued container (`Absent` / `Null` / `Present`) for `PATCH` write payloads |
| `OpenEnum<K, V>` | Forward-compatible enum keeping unknown wire strings as `rawValue` |
| `JsonField<T>` | Four-valued read-model field (`Absent` / `Null` / `Known` / `Raw`) |
| `JsonValue` | Immutable JSON tree keeping `JsonNumber` literals verbatim |

`sdk-serde-jackson` ships the Jackson 2.18 adapter: `JacksonSerde`, `JacksonObjectMappers`,
`TristateModule`, `OpenEnumModule`, `JsonFieldModule`, `JsonResponseHandlers`, and
the internal `JavaTypes.kt` helpers. `JacksonObjectMappers.createDefault()` installs `KotlinModule`,
`JavaTimeModule`, `Jdk8Module`, `TristateModule`, `OpenEnumModule`, and `JsonFieldModule`,
disables `FAIL_ON_UNKNOWN_PROPERTIES`, and disables `WRITE_DATES_AS_TIMESTAMPS`.

### Instrumentation

**Package**: `org.dexpace.sdk.core.instrumentation`

| Type | Role |
|---|---|
| `Tracer` / `NoopTracer` | Span factory SPI and no-op default (configured via the `Tracing` plugin) |
| `Span` / `NoopSpan` | Unit of work carrying `isRecording`, `traceId`, `spanId`, `setAttribute`, `setError`, `makeCurrent`, `end` (`Span.NOOP` singleton) |
| `TracingScope` | Scoped tracing lifecycle (`AutoCloseable`) |
| `ContextPropagator` / `ContextSnapshot` / `ContextScope` | Thread-bound context capture/restore SPI for `sendAsync` |
| `CapturedContext` | Container for captured propagators and active call span |
| `MdcPropagator` (internal) | Built-in SLF4J MDC propagator |
| `ClientLogger` / `LoggingEvent` / `LogLevel` | Structured logging façade over SLF4J |
| `UrlRedactor` / `UrlHeaderRedactor` (internal) / `DroppedHeaderLogging` | Log-safe redaction |
| `LeakDetector` (internal) | Opt-in, log-only phantom-reference leak detector |

There is **no core metrics SPI** in `sdk-core`: metrics are implemented by subscribing to
`CoreEvents` through the `Monitor` plugin. OpenTelemetry tracing lives in the optional
`sdk-instrumentation-otel` module (`OpenTelemetryTracer.create(otelTracer)`).

### Operation, Configuration, and Internal Utilities

| Package | Key types |
|---|---|
| `org.dexpace.sdk.core` | `SdkBuilder<out T>`, `@InternalDexpaceApi` |
| `org.dexpace.sdk.core.operation` | `OperationRequest`, `OperationRequestAssembler` |
| `org.dexpace.sdk.core.config` | `Configuration` (`Configuration.Builder`, env/sysprop lookup — no global mutable slot), `Clock` |
| `org.dexpace.sdk.core.internal` | Shared internal helpers — see [File Inventory](#file-inventory) |

---

## Data Flow

### Request Lifecycle

```text
Application Code
  │
  ▼
Request.builder().build()
  │
  ▼
HttpPipeline.send(request, options) / sendAsync(request, options, executor)
  │  (captures ContextPropagator state on sendAsync; merges RequestOptions; creates Call)
  ▼
CALL position (interceptors → onRequest hooks)
  │
  ▼
Redirect slot → Retry slot
  │
  ▼
ATTEMPT position (interceptors → onRequest hooks)
  │
  ▼
Auth slot (Authenticator / challenge replay)
  │
  ▼
OutboundSecretFilterStage (strips registered secrets if target origin is untrusted)
  │
  ▼
Tracing slot (starts attempt span; correlates downstream Logging MDC)
  │
  ▼
Logging slot (http.request event, request preview if enabled)
  │
  ▼
HttpTransport.execute(request, call) / executeAsync(request, call)
```

### Response Lifecycle

```text
HttpTransport returns Response (or throws IOException)
  │
  ▼
Logging slot (wraps body in ObservedResponseBody if body logging enabled; emits http.response)
  │
  ▼
Tracing slot (records status/error on attempt span and ends it)
  │
  ▼
ATTEMPT position (onResponse / onFailure hooks → interceptor returns)
  │
  ▼
Retry slot (may loop back to ATTEMPT on eligible failure/status)
  │
  ▼
Redirect slot (may follow 3xx hop back to Retry)
  │
  ▼
CALL position (onResponse / onFailure hooks → interceptor returns)
  │
  ▼
Application Code (response.body?.source()?.readUtf8(), then response.close())
```

---

## Cross-Cutting Design Decisions

### Zero Dependencies

`sdk-core` has zero third-party runtime dependencies beyond the Kotlin stdlib:

- `slf4j-api` is `compileOnly`, so no published POM lists it, but the application must supply 2.0 or
  newer at runtime: `Io` and both transports create their loggers as they load, and fail with
  `NoClassDefFoundError` without it (#232, #473). MDC propagation and the `Logging` plugin only do
  nothing without it.
- `kotlin-reflect` is not on `sdk-core`'s runtime classpath.
- **No Okio**: `sdk-core` defines I/O contracts only; Okio 3.x lives in `sdk-io-okio3`.
- **No Jackson/Moshi/kotlinx**: Serialization is abstract in `sdk-core`; Jackson 2.18 lives in
  `sdk-serde-jackson`.
- **No coroutines/Reactor/Netty**: Adapters live in `sdk-async-coroutines`, `sdk-async-reactor`,
  and `sdk-async-netty`.
- **No HTTP transport**: `HttpTransport` is an interface; transports live in
  `sdk-transport-okhttp` and `sdk-transport-jdkhttp`.

### JDK 8 Compatibility

`sdk-core` and all Java-8 modules emit Java 8 bytecode (`jvmTarget = JVM_1_8`):

- `InputStream.transferTo()` (Java 9+) is avoided; manual copy loops are used instead.
- `Thread.threadId()` (Java 19+) is avoided.
- `ReentrantLock` (Java 5+) and atomic field updaters replace `synchronized` for Loom safety.
- No `java.net.http.HttpClient` (Java 11+) in `sdk-core`.

### Cross-Compile Toolchain Discipline

All modules inherit JDK 8 from the root `build.gradle.kts` except the two modules that target
JDK 11:

- `sdk-transport-jdkhttp` — requires JDK 11 for `java.net.http.HttpClient` (JEP 321).
- `sdk-shrink-test` — test-only R8 shrink-survival guard targeting JDK 11.

Both override **all three** settings in their own `build.gradle.kts`:

```kotlin
kotlin {
    jvmToolchain(11)
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(11))
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}
```

Omitting `jvmTarget` would compile against JDK 11 stdlib APIs while emitting Java-8 class files
(`NoSuchMethodError` on JDK 8); omitting the `java {}` block trips Gradle's JVM-target
validation. Detekt is currently skipped on `sdk-transport-jdkhttp` and `sdk-shrink-test` due to
detekt 1.23.x failing on non-8 toolchains under JDK 25+ (see those build scripts for details);
ktlint and explicit-API strict mode remain enabled everywhere.

### Immutability and Builders

HTTP models and configuration objects follow a uniform immutable pattern with private
constructors, nested `Builder` classes implementing `org.dexpace.sdk.core.SdkBuilder<out T>`, and
`newBuilder()`:

```kotlin
@ConsistentCopyVisibility
public data class Request private constructor(
    public val method: Method,
    public val url: URL,
    public val headers: Headers,
    public val body: RequestBody?,
) {
    public fun newBuilder(): Builder = Builder(this)

    public class Builder : SdkBuilder<Request> {
        public fun method(method: Method): Builder = apply { ... }
        public fun url(url: String): Builder = apply { ... }
        override fun build(): Request = ...
    }

    public companion object {
        @JvmStatic
        public fun builder(): Builder = Builder()
    }
}
```

`Request.Builder`, `Response.Builder`, and `Configuration.Builder` are nested inside their owning
types.

### Request URL Model

`Request` stores its target as a `java.net.URL` and layers `QueryParams` (`http.common`) on top
for structured query manipulation. `Request` equality compares `url.toExternalForm()` — a pure
string comparison — avoiding `java.net.URL.equals`/`hashCode`, which perform blocking DNS
resolution. Origin comparison (`Origin`) applies ASCII-only case folding on scheme and host with
RFC 3986 §3.2 authority validation. See [HTTP Module](http.md) for full rationale.

### Virtual Thread Safety

The SDK uses `ReentrantLock` and lock-free atomics over `synchronized`:

| Aspect | `synchronized` | `ReentrantLock` |
|---|---|---|
| Virtual thread behavior | **Pins** carrier thread | Virtual thread **unmounts** |
| JDK availability | 1.0+ | 5+ (within target) |
| Kotlin idiom | `synchronized(lock) { }` | `lock.withLock { }` |

### Internal Visibility

Kotlin's `internal` modifier (and `@JvmSynthetic internal` where mangled names would still be
Java-callable) hides implementation details within each module. Adapter modules expose minimal
public entry points (e.g., `OkioIoProvider` in `sdk-io-okio3`, `OpenTelemetryTracer` in
`sdk-instrumentation-otel`). `org.dexpace.sdk.core.internal` and `@InternalDexpaceApi` are
excluded from binary-compatibility snapshots.

### Cancellation

The SDK separates **async call cancellation** from **blocking thread interruption**:

- **Async calls (`sendAsync`)**: Every external completion of the returned
  `CompletableFuture` — `cancel(false)`, `cancel(true)`, `complete(...)`,
  `completeExceptionally(...)`, `obtrudeValue(...)`, and `obtrudeException(...)` — aborts the
  underlying `Call`. Active blocking-region threads are interrupted, structured forks are
  cancelled, abort hooks run, and any late `Response` is closed automatically.
  Adapters (`sdk-async-coroutines`, `sdk-async-reactor`, `sdk-async-netty`) propagate cancellation
  through this returned `CompletableFuture` rather than relying on thread interruption.
- **Blocking calls (`send` and wait primitives)**: Blocking calls respect `Thread.interrupt()`.
  They catch `InterruptedException`, restore the interrupt flag (`Thread.currentThread().interrupt()`),
  and throw `InterruptedIOException` (or attach the interrupt as suppressed). Interrupt-driven
  failures are classified as non-retryable. Bounded loops check `Thread.currentThread().isInterrupted`
  at the top of each iteration.

The opt-in leak detector's daemon reaper thread is an explicit exception: it runs no caller work
and is never shut down, so it ignores interrupts and keeps draining (see
[Leak Detection](#leak-detection)).

### Lifecycle

- **`HttpPipeline`** owns no threads, executors, schedulers, or connections, and has no
  `close()`. There is **no process-wide retry scheduler**: callers wanting non-blocking async
  retry waits supply a `ScheduledExecutorService` via `HttpPipeline.Builder.scheduler(...)` and
  own its lifecycle.
- **`HttpTransport`** extends `AutoCloseable` with a default no-op `close()`. Transport
  implementations uphold four rules:
  1. **Idempotent** (`AtomicBoolean.compareAndSet(false, true)`).
  2. **Ownership-aware** (`owned: Boolean` is `true` only for SDK-built clients; BYO clients
     passed to `create(...)` are never closed by the SDK).
  3. **Interrupt-safe** (blocking close paths must respect `Thread.interrupt()`).
  4. **Best-effort, non-throwing** (log sub-resource close failures at `WARN` and continue).
- **Concrete transports**:
  - `sdk-transport-okhttp` — on an SDK-owned client, calls `dispatcher.executorService.shutdown()`,
    `connectionPool.evictAll()`, and `cache?.close()`.
  - `sdk-transport-jdkhttp` — on an SDK-owned client, calls `HttpClient.shutdown()` (JDK 21+;
    documented no-op on JDK 11–20). Unlike `HttpClient.close()`, it does not wait for open exchanges.
- **SDK-owned daemon threads**:
  - `dexpace-jdkhttp-read-timeout-*` — `JdkHttpTransport`'s body-read idle watchdog
    (`IdleTimeoutInputStream`), a single-threaded daemon `ScheduledThreadPoolExecutor` configured
    with `removeOnCancelPolicy = true`, `allowCoreThreadTimeOut(true)`, and a 1-second keep-alive.
    Its thread exits automatically when idle rather than waiting for `close()`.
  - `dexpace-leak-detector` — `LeakDetector`'s opt-in daemon reaper (started lazily only when
    leak detection is enabled; never shut down).

After `close()` returns on a transport, subsequent calls are undefined; callers should construct a
fresh transport.

### Leak Detection

Closing a response body is the caller's job. An opt-in, log-only detector (`instrumentation.LeakDetector`,
internal to `sdk-core`) helps locate forgotten closes. Its public surface is two configuration
keys on `Configuration`:

| Key (env / system property) | Effect |
|---|---|
| `DEXPACE_LEAK_DETECTION` / `dexpace.leak.detection` | Turns detection on (strict `true`; default off) |
| `DEXPACE_LEAK_DETECTION_CAPTURE_STACK` / `dexpace.leak.detection.capture.stack` | Also records each resource's creation stack |

- **Resolution**: There is no global mutable configuration slot. Both keys are read once from the
  environment and system properties (a default `Configuration` with no overrides) when
  `LeakDetector` initializes on the first response body or SSE stream. Any initialization failure
  (including `SecurityException`, `LinkageError`, or `VirtualMachineError`) leaves detection off
  so class initialization cannot poison subsequent calls. While off, `track()` is a single static
  read returning `null` with zero allocation.
- **Wiring**: `ResponseBody.create` and `SseStream` register on construction and deregister
  inside their idempotent close paths before releasing the underlying handle.
  `ObservedResponseBody` (`BODY-38`) guarantees its delegate is closed at most once across
  explicit close, source close, EOF auto-release, and read-error auto-release, deregistering
  tracked bodies on every terminal path.
- **Mechanism**: Each tracked resource gets a `PhantomReference` on a shared `ReferenceQueue`
  (JDK 8 compatible, no `Cleaner`). The live set is a `ConcurrentHashMap.newKeySet()`, so each
  tracker is removed at most once by whichever of `close()` and the reaper wins. One daemon
  thread (`dexpace-leak-detector`) starts lazily under a `ReentrantLock` (at most once per class
  loader), clears inherited MDC, resets its context class loader to `sdk-core`'s own (other
  creator state — thread group, priority, inheritable thread-locals, and access-control context
  where recorded — stays), swallows interrupts/errors (backing off 10 ms on unexpected failures),
  and logs one `WARN` (`event = "resource.leak"`) via SLF4J logger literal
  `org.dexpace.sdk.core.instrumentation.LeakDetector`. If starting the reaper fails non-fatally
  (including `OutOfMemoryError: unable to create native thread`), resource creation still succeeds
  untracked, detection turns itself off for the rest of the process (returning later creations to
  the single-read disabled path), and one `WARN` (`event = "resource.leak.reaper_failed"`) is
  logged on the registering caller's thread. Only another `VirtualMachineError` from that start
  propagates to the caller, marking nothing failed so the next registration retries (`OBS-43`).
- **Caveats**: Reports depend on GC timing. Custom `ResponseBody` subclasses built outside
  `ResponseBody.create` are not tracked. `SseStream` is tracked independently of the wrapped
  response — close the stream rather than only the response. Because the reaper is never shut
  down, containers that hot-redeploy `sdk-core` with detection enabled retain one daemon thread
  and class loader per deploy; enable detection in development/staging or load `sdk-core` from a
  shared library.

---

## File Inventory

### `sdk-core` (`org.dexpace.sdk.core.*`)

| Package | Key Types |
|---|---|
| `(root)` | `SdkBuilder`, `InternalDexpaceApi` |
| `auth` | `Authenticator`, `ApiKeyAuthenticator`, `HttpBasicAuthenticator`, `HttpBearerAuthenticator`, `TokenCredential`, `TokenRequest`, `BearerToken`, `BearerTokenCache` (internal), `SecurityRequirement`, `BasicCredential` (internal), `ChallengeHandler`, `AuthorizationHeader`, `BasicChallengeHandler`, `DigestChallengeHandler`, `CompositeChallengeHandler` (internal), `DigestAlgorithm`, `AuthChallengeParser`, `AuthChallenge` |
| `client` | `Call`, `HttpTransport`, `Sender`, `ProxyOptions`, `ClaimableFutureTask` (internal), `TimedCondition`, `TransportFailures`, `BlockingRegions` (internal), `CallForks` (internal), `CallFailureMessages` (internal) |
| `config` | `Configuration`, `Clock` |
| `http.common` | `Headers`, `HttpHeaderName`, `HeaderValidation` (internal), `MediaType`, `CommonMediaTypes`, `Protocol`, `ETag`, `HttpRange`, `PercentEncoding` (internal), `QueryParams`, `RequestConditions` |
| `http.pipeline` | `HttpPipeline`, `HttpPlugin`, `Position`, `Order`, `RequestHook`, `ResponseHook`, `FailureHook`, `Interceptor`, `Chain`, `OrderResolver` (internal), `PipelineCompiler` (internal), `CallPlan` (internal), `Engine` (internal), `SyncDriver` (internal), `AsyncDriver` (internal), `Suspensions` (internal), `Origin` (internal), `OutboundSecretFilter` (internal), `SidePipeline` (internal), `SlotStage` (internal), `AttemptDeadlineStage` (internal), `EventLoopCheck` (internal), `CallEventLifecycle` (internal), `FetchBoundSender` (internal), `SemVer` (internal) |
| `http.pipeline.events` | `CoreEvents`, `CoreEventPayloads`, `EventDefinition`, `EventSink`, `EventRedactor` (internal) |
| `http.pipeline.plugins` | `Redirect`, `RedirectStage` (internal), `Retry`, `RetryStage` (internal), `ResponseHeaderRetryPredicate`, `Auth`, `Tracing`, `TracingStage` (internal), `Logging`, `LoggingStage` (internal), `AttemptTraceContext` (internal), `HttpLogLevel`, `Monitor`, `EventHandler`, `Subscription`, `HttpErrorMapping`, `Idempotency`, `IdempotencyKeyGenerator`, `UserAgent`, `DateHeader`, `ObservedResponseBody` (internal), `RequestBodyPreview` (internal), `BodyPreviewFormat` (internal), `RetryAfter` (internal), `RetryBackoff` (internal) |
| `http.request` | `Request`, `RequestOptions`, `AttributeKey`, `RequestBody`, `FileRequestBody`, `MultipartBody`, `ObservedRequestBody` (internal), `Method` |
| `http.response` | `Response`, `ResponseBody`, `ResponseHandler`, `ParsedResponse`, `PeekedResponse`, `Status`, `ResponseExtensions`, `CompositeAbortHandle` (internal) |
| `http.response.exception` | `HttpException`, `HttpExceptionFactory`, `HttpExceptions`, `DeadlineExceededException`, `NetworkException`, `RetryClassifiable` |
| `http.sse` | `ServerSentEvent`, `ServerSentEventParser` (internal), `ServerSentEventReader`, `ServerSentEventListener`, `SseMapper`, `SseStream`, `TypedSseStream`, `ServerSentEventExtensions` |
| `instrumentation` | `Tracer`, `NoopTracer`, `Span`, `NoopSpan`, `TracingScope`, `ContextPropagator`, `ContextSnapshot`, `ContextScope`, `CapturedContext`, `MdcPropagator` (internal), `ClientLogger`, `LoggingEvent`, `LogLevel`, `UrlRedactor`, `UrlHeaderRedactor` (internal), `DroppedHeaderLogging`, `SpanExtensions`, `LeakDetector` (internal) |
| `internal` | `BoundedPreviewBuffer`, `BuilderChecks`, `Closeables`, `HttpDateFormat`, `Futures`, `Locks`, `OutboundHeaderPolicy`, `ResponseAssembly`, `RetryClassifier`, `SdkInfo`, `SseResponses`, `Timeouts`, `UrlSyntax`, `UrlResolver`, `Uuids`, `ValueEquality` |
| `io` | `Source`, `Sink`, `BufferedSource`, `BufferedSink`, `Buffer`, `IoProvider`, `Io`, `Sources` (internal), `TeeSink` (internal) |
| `operation` | `OperationRequest`, `OperationRequestAssembler` (internal) |
| `pagination` | `Page`, `PageResult`, `CloseablePages`, `Paginator`, `AsyncPaginator`, `PaginationStrategy`, `CursorPaginationStrategy`, `CursorResult`, `PageNumberPaginationStrategy`, `LinkHeaderPaginationStrategy`, `ItemsExtractor`, `PaginationOptions`, `RequestRebuilder` (internal), `PagedIterable`, `PageWalker` (internal), `PaginationInternal` (internal) |
| `serde` | `Serde`, `Serializer`, `Deserializer`, `SerdeException`, `TypeRef`, `Tristate`, `OpenEnum`, `JsonField`, `JsonValue` |

### Adapter and Supporting Modules

| Module | Key Types |
|---|---|
| `sdk-io-okio3` | `OkioIoProvider` (public), `OkioIoServiceProvider` (`ServiceLoader`), internal `OkioBuffer`, `OkioBufferedSource`, `OkioBufferedSink`, `SlicedOkioBufferedSource`, `SdkSourceAdapter`, `SdkSinkAdapter`, `OkioBufferWrapperCache`, `OkioTransfers` |
| `sdk-async-coroutines` | `Sender.sendAwait`, `Sender.serverSentEvents` (`CoroutineAdapters.kt`) |
| `sdk-async-reactor` | `Sender.sendMono`, `Sender.serverSentEvents`, `ServerSentEventReader.toFlux` (`ReactorAdapters.kt`) |
| `sdk-async-netty` | `Sender.sendNettyFuture` (`NettyAdapters.kt`) |
| `sdk-transport-okhttp` | `OkHttpTransport` (public), internal `RequestAdapter`, `ResponseAdapter`, `SdkRequestBodyAdapter`, `TunnelGatedProxyAuthenticator` |
| `sdk-transport-jdkhttp` | `JdkHttpTransport` (public), internal `AsyncResponseBridge`, `JdkRequestBodyAdapter`, `DrainOnCloseBodySubscriber`, `IdleTimeoutInputStream`, `InterruptibleInputStream`, `JdkExchange`, `RequestAdapter`, `ResponseAdapter` |
| `sdk-serde-jackson` | `JacksonSerde`, `JacksonObjectMappers`, `TristateModule`, `OpenEnumModule`, `JsonFieldModule`, `JsonResponseHandlers`, `JavaTypes` (internal) |
| `sdk-instrumentation-otel` | `OpenTelemetryTracer` (public), internal `OpenTelemetrySpan` |
| `sdk-plugin-testing` | `HttpTransportContract`, `PluginHarness`, `HttpPluginContract`, `HttpPluginContractSupport`, `PinnedThreadListener`, `LoopbackTestServers`, `CallDriver` |
| `sdk-shrink-test` | `ShrinkSurvivalApp` (R8 shrink-survival verification) |
| `sdk-example` | `ExampleApp`, `SimpleGetApp` |
| `sdk-benchmarks` | JMH benchmark scenarios and allocation gate baseline |
