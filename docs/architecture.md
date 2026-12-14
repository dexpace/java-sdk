# Architecture Overview

This document provides a comprehensive overview of the `java-sdk` project architecture,
covering module structure, package responsibilities, design philosophy, and cross-cutting
concerns.

## Table of Contents

- [Design Philosophy](#design-philosophy)
- [Module Structure](#module-structure)
- [Kotlin Package Map](#kotlin-package-map)
    - [I/O Layer](#io-layer)
    - [HTTP Layer](#http-layer)
    - [Body Logging](#body-logging)
    - [Authentication](#authentication)
    - [Context System](#context-system)
    - [Pipeline Architecture](#pipeline-architecture)
    - [Pagination](#pagination)
    - [Client Interface](#client-interface)
    - [Serialization](#serialization)
    - [Instrumentation](#instrumentation)
    - [Generics and Utilities](#generics-and-utilities)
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

1. **Zero-dependency core**: `sdk-core` depends only on the SLF4J API (`compileOnly`) and the
   Kotlin stdlib. No HTTP client implementation, no serialization library, and no concrete
   I/O implementation — not even Okio. Every JDK API used is available since Java 8.

2. **Modular composition**: Core components are interfaces or abstract classes. Concrete
   implementations are plugged in by consuming libraries. The SDK provides the abstractions
   and the plumbing, not the concrete HTTP transport.

3. **Concurrency-model agnostic**: The SDK exposes blocking calls guarded by `ReentrantLock`
   for thread safety. This works correctly on platform threads, virtual threads (Project
   Loom), `Dispatchers.IO`, and reactive schedulers. No coroutines or reactive types leak
   into the core API.

4. **Immutable data, mutable builders**: HTTP models (`Request`, `Response`, `Headers`,
   `MediaType`) are immutable data classes. Mutation happens exclusively through builder
   APIs that produce new instances.

5. **Pluggable I/O**: `sdk-core` defines only I/O contracts (`Source`, `Sink`,
   `BufferedSource`, `BufferedSink`, `Buffer`). Concrete I/O implementations live in
   adapter modules (today: `sdk-io-okio3`). Performance characteristics are a property
   of the chosen adapter, not of the core.

---

## Module Structure

The project is nine Gradle modules (`settings.gradle.kts`), all under group `org.dexpace`:

```
java-sdk/
  sdk-core/                           Primary SDK module — all public contracts (Java 8 target)
    src/main/kotlin/                  Kotlin sources — there is no Java source tree
      org/dexpace/sdk/core/
        io/                           I/O contracts: Source, Sink, BufferedSource, BufferedSink, Buffer, IoProvider, Io, TeeSink
        http/request/                 Request, RequestBody, FileRequestBody, LoggableRequestBody, Method
        http/response/                Response, ResponseBody, LoggableResponseBody, Status, typed exception hierarchy
        http/common/                  Headers, MediaType, Protocol, CommonMediaTypes, ETag, HttpRange, conditions
        http/context/                 Call/dispatch/request/exchange contexts + ContextStore
        http/pipeline/                Stage-based sync/async pipeline runtime (+ .steps)
        http/sse/                     WHATWG Server-Sent Events reader/listener/events
        auth/                         Credentials, RFC 7235 challenge parsing, Basic/Digest/Composite handlers
        pipeline/                     Recovery-aware Request/Response/Execution pipeline primitives (+ .step, .step.retry)
        pagination/                   Unified paging: Page (raw per-page Response, Closeable)/PageInfo, Paginator/AsyncPaginator (item- + page-level views), CloseablePages, PagedIterable, strategies, PageWalker driver
        client/                       HttpClient + AsyncHttpClient interfaces (transport SPI)
        serde/                        Serialization abstractions + Tristate, OpenEnum, JsonField, RawJson
        instrumentation/              Tracing, spans, scopes, logging (+ .metrics)
        config/                       Configuration + ConfigurationBuilder
        generics/                     Builder<T>
        util/                         Clock, Futures, ProxyOptions, RetryUtils, SdkInfo, Uuids, DateTimeRfc1123, annotation helpers

  sdk-io-okio3/                       Okio 3.x IoProvider implementation (Java 8 target)
  sdk-async-coroutines/               Kotlin coroutines adapter — suspend extensions, MDC propagation (Java 8 target)
  sdk-async-reactor/                  Reactor Mono/Flux adapter, incl. SSE → Flux (Java 8 target)
  sdk-async-netty/                    Netty Future adapter with bidirectional cancellation (Java 8 target)
  sdk-async-virtualthreads/           Virtual-thread executor adapter (Java 21 target)

  sdk-transport-okhttp/               Reference transport: OkHttp 5.x (Java 8 target)
    src/main/kotlin/
      org/dexpace/sdk/transport/okhttp/
        OkHttpTransport.kt            Public — implements HttpClient + AsyncHttpClient
        internal/                     Internal adapters (request, response, body, restricted-headers)
    src/test/kotlin/                  JUnit Platform tests (mockwebserver3)

  sdk-transport-jdkhttp/              Reference transport: java.net.http.HttpClient (Java 11 target)
    src/main/kotlin/
      org/dexpace/sdk/transport/jdkhttp/
        JdkHttpTransport.kt           Public — implements HttpClient + AsyncHttpClient
        internal/                     Internal adapters (request, response, body publishers, restricted-headers)
    src/test/kotlin/

  sdk-serde-jackson/                  Jackson 2.18 Serde adapter (Java 8 target)
    src/main/kotlin/
      org/dexpace/sdk/serde/jackson/
        JacksonSerde.kt               Public — Serde implementation + typed deserializeAs helpers
        JacksonObjectMappers.kt       Public — defaultObjectMapper() factory
        TristateModule.kt             Public — Jackson module wiring Tristate ser/de
        OpenEnumModule.kt             Public — Jackson module wiring OpenEnum ser/de
        JsonFieldModule.kt            Public — Jackson module wiring JsonField + RawJson ser/de
    src/test/kotlin/

  docs/                               Design documentation
```

All modules except `sdk-async-virtualthreads` and `sdk-transport-jdkhttp` target Java 8 bytecode. `sdk-async-virtualthreads` overrides the toolchain to JDK 21 because virtual threads require it; `sdk-transport-jdkhttp` overrides to JDK 11 because `java.net.http.HttpClient` was finalised in JEP 321. Consumers of each module must be on the corresponding JDK or newer.

`sdk-core` is written entirely in Kotlin — there is no `src/main/java` tree. It defines only contracts and contains no concrete I/O implementation. Adapter modules depend on `sdk-core` and bring exactly one third-party library each; consumers pay only for what they use.

---

## Kotlin Package Map

### I/O Layer

**Package**: `org.dexpace.sdk.core.io`

A small set of **interface contracts** plus a single factory seam (`IoProvider`). `sdk-core`
contains no concrete I/O implementation — that lives in adapter modules (today only
`sdk-io-okio3`). The HTTP layer consumes the contracts; the consuming application installs
one provider at startup via `Io.installProvider(...)`.

| Type             | Visibility | Role                                                              |
|------------------|------------|-------------------------------------------------------------------|
| `Source`         | public     | Primitive byte source (`read(Buffer, byteCount): Long`)           |
| `Sink`           | public     | Primitive byte sink (`write(Buffer, byteCount)`, `flush()`)       |
| `BufferedSource` | public     | Typed reads: byte arrays, UTF-8 strings, lines, peek, java.io     |
| `BufferedSink`   | public     | Typed writes: byte arrays, UTF-8 strings, writeAll, java.io       |
| `Buffer`         | public     | In-memory queue (source + sink + `snapshot()` for body logging)   |
| `IoProvider`     | public     | Single factory the adapter implements                             |
| `Io`             | public     | `provider` getter + `installProvider(...)` (one-shot install seam) |
| `TeeSink`        | internal   | `BufferedSink` that mirrors writes into a `Buffer` for logging    |

See [I/O Module](io.md) for full design documentation.

### HTTP Layer

**Package**: `org.dexpace.sdk.core.http`

The core HTTP models live in three sub-packages — `http.request`, `http.response`, and
`http.common` — with body logging spanning the first two. The remaining `http.*` sub-packages
(`auth`, `context`, `paging`, `pipeline`, `sse`) are documented in their own sections below.

#### `http.request`

| Type              | Role                                                                                                                                  |
|-------------------|---------------------------------------------------------------------------------------------------------------------------------------|
| `Request`         | Immutable HTTP request (method, URL, headers, body). Builder pattern.                                                                  |
| `RequestBody`     | Abstract body with `writeTo(sink: BufferedSink)` and `isReplayable()`/`toReplayable()`. Factory methods for byte array, string, form data, buffer, file, and input-stream variants. |
| `FileRequestBody` | Replayable file-backed body transports can recognize to dispatch a zero-copy `sendfile(2)`.                                            |
| `Method`          | HTTP method enum (GET, POST, PUT, DELETE, PATCH, HEAD, OPTIONS)                                                                        |

#### `http.response`

| Type           | Role                                                                                                       |
|----------------|------------------------------------------------------------------------------------------------------------|
| `Response`     | Immutable HTTP response (request, protocol, status, message, headers, body). `Closeable`. Builder pattern. |
| `ResponseBody` | Abstract body exposing `source(): BufferedSource`. Single-use contract; wrap with `LoggableResponseBody` for repeatable reads. |
| `Status`       | A **total** status type — `fromCode(code)` never throws and returns an unknown `Status` for vendor codes (nginx 499, Cloudflare 520–526). Canonical codes carry a `statusName`. |

A typed exception hierarchy lives in `http.response.exception`: `HttpException` (abstract, with a `retryable` flag derived from `RetryUtils.isRetryable(status.code)`), per-status subclasses including `RequestTimeoutException` (408, retryable), and `NetworkException`.

#### `http.common`

| Type               | Role                                                                           |
|--------------------|--------------------------------------------------------------------------------|
| `Headers`          | Immutable multi-map of HTTP headers. Builder pattern. Case-insensitive lookup. |
| `MediaType`        | Parsed media type with type, subtype, and parameters. `charset` extraction.    |
| `CommonMediaTypes` | Constants for common media types (JSON, XML, form-urlencoded, etc.)            |
| `Protocol`         | HTTP protocol version (HTTP/1.0, HTTP/1.1, HTTP/2, etc.)                       |

#### Body Logging

`LoggableRequestBody` lives in `http.request`; `LoggableResponseBody` lives in `http.response`.
There is no separate `http.logging` package.

| Type                   | Package        | Role                                                                                  |
|------------------------|----------------|----------------------------------------------------------------------------------------|
| `LoggableRequestBody`  | `http.request` | Wraps a `RequestBody` and mirrors bytes through a `TeeSink` into a `Buffer` during write |
| `LoggableResponseBody` | `http.response`| Drain-once wrapper over a `BufferedSource` — repeatable reads + `snapshot()` previews   |

Both wrappers stage captured bytes in the `io` package's `Buffer`/`TeeSink` and expose
race-safe, consumed-once previews. There is no separate `http.logging` package, and no
`BodySnapshot`/`BodySegment` types.

See [HTTP Body Logging & Concurrency](http-body-logging-and-concurrency.md) for full design
documentation.

### Authentication

**Package**: `org.dexpace.sdk.core.auth`

Credential types and RFC 7235 challenge handling. Credentials authorize a request; challenge
handlers answer `WWW-Authenticate` challenges parsed from a 401/407.

| Type                                              | Role                                                                       |
|---------------------------------------------------|----------------------------------------------------------------------------|
| `Credential`                                      | Sealed interface for credential kinds                                      |
| `KeyCredential` / `NamedKeyCredential`            | API-key credentials                                                        |
| `BearerToken`                                     | OAuth bearer token with optional `expiresAt`                               |
| `ChallengeHandler`                                | Answers a parsed `AuthenticateChallenge`, producing an `AuthorizationHeader` |
| `BasicChallengeHandler` / `DigestChallengeHandler`| RFC 7617 Basic and RFC 7616 Digest handlers                                |
| `CompositeChallengeHandler`                       | Picks the strongest handler that can answer a challenge set                |
| `AuthChallengeParser`                             | Parses `WWW-Authenticate` / `Proxy-Authenticate` into `AuthenticateChallenge`s |

The matching pipeline steps that stamp credentials onto outgoing requests live in
`http.pipeline.steps` (`BearerTokenAuthStep`, `KeyCredentialAuthStep`, `AuthStep`).

### Context System

**Package**: `org.dexpace.sdk.core.http.context`

The context system carries metadata through the request/response lifecycle:

| Type              | Role                                                                       |
|-------------------|----------------------------------------------------------------------------|
| `CallContext`     | Base interface — provides `instrumentationContext` and a per-call `callKey`; `AutoCloseable` |
| `DispatchContext` | Head of the promotion chain — generates the `callKey` for the call             |
| `RequestContext`  | Adds the outgoing `Request` to the chain                                   |
| `ExchangeContext` | Full exchange context — carries both request and response                  |
| `ContextStore`    | Thread-safe store keyed by `callKey` for retrieving a call's live context  |

**Flow**: `DispatchContext` is created at dispatch time, promoted to `RequestContext` when
the request is available, and promoted to `ExchangeContext` after the response arrives. The
whole chain shares one `callKey` — a per-call key, **not** the trace id (which is not
call-unique: untraced calls share a constant trace id, and an inbound W3C trace shares one
trace id across many spans). Each context carries an `InstrumentationContext` for tracing.
Only the terminal context of a chain should be closed; eviction from `ContextStore` is
conditional on identity, so closing an earlier link never removes a live successor.

### Pipeline Architecture

Two cooperating pipeline layers, both fully implemented — no placeholders.

> **Orientation.** The stage-based `http.pipeline` (`HttpPipeline`) is the user-facing **dispatch**
> pipeline; the recovery-aware `pipeline` (`RecoveryChain`) is the **recovery** layer that threads a
> sealed `ResponseOutcome`.

#### Stage-based runtime (`org.dexpace.sdk.core.http.pipeline`)

`HttpPipelineBuilder` assembles ordered `HttpStep`s into an `HttpPipeline`. Each step belongs
to a `Stage`; lower-ordered stages run first. Five stages are **pillars** that admit exactly
one step each — `REDIRECT`, `RETRY`, `AUTH`, `LOGGING`, `SERDE` — while the interleaved
non-pillar stages (e.g. `PRE_AUTH`, `POST_LOGGING`) hold an ordered deque of user steps. The
terminal `SEND` stage is `HttpClient.execute` itself. Installing a *distinct* second step in a
pillar throws `IllegalStateException` (re-installing the same instance is idempotent); use
`replace<T>()` to swap the occupant.

| Type                  | Role                                                                            |
|-----------------------|---------------------------------------------------------------------------------|
| `HttpStep`            | `process(request, next): Response` — the stage-based step interface             |
| `Stage`               | Ordered stage enum; `isPillar` stages take a single step                        |
| `HttpPipelineBuilder` | Assembles steps; surgical edits via `insertAfter`/`insertBefore`/`replace`/`remove` taking a `Class` |
| `HttpPipeline`        | The built, immutable pipeline                                                    |
| `AsyncHttpPipeline` / `AsyncHttpStep` / `AsyncHttpPipelineBuilder` | The async mirror, with sync→async bridges (`AsyncPipelineBridges`) |

Shipped pillar/step implementations live in `http.pipeline.steps`: `DefaultRedirectStep`,
`DefaultRetryStep`, `AuthStep` (+ `BearerTokenAuthStep` / `KeyCredentialAuthStep`),
`DefaultInstrumentationStep`, and the redirect/retry option types.

For why this layer uses ordered stages with pillar-uniqueness rather than nested `HttpClient`
decorators — and the one cost that buys (the `next.copy()` re-drive contract) — see
[Pipeline Mechanism](pipelines.md#why-ordered-stages-not-nested-decorators).

#### Recovery-aware primitives (`org.dexpace.sdk.core.pipeline`)

A lower-level layer that threads a sealed `ResponseOutcome` so recovery steps observe and
rescue failures uniformly, whether they originate in a request step, the transport, or a
response step.

| Type                | Role                                                                       |
|---------------------|----------------------------------------------------------------------------|
| `RequestRecoveryChain`   | Folds a `Request` through a sequence of `RequestPipelineStep`s              |
| `ResponseRecoveryChain`  | Runs `ResponsePipelineStep`s on success and `ResponseRecoveryStep`s on every outcome |
| `RecoveryChain` | Wires request pipeline → `HttpClient` → response pipeline                   |
| `ResponseOutcome`   | Sealed `Success(Response)` / `Failure(Throwable)` sum type                  |

##### Step System (`pipeline.step`)

| Type                    | Role                                                                  |
|-------------------------|-----------------------------------------------------------------------|
| `PipelineStep<T, V>`    | Generic step interface: `execute(input: T, context: DispatchContext): V` |
| `RequestPipelineStep`   | Specialized: `PipelineStep<Request, Request>`                         |
| `ResponsePipelineStep`  | Specialized: `PipelineStep<Response, Response>`                       |
| `ResponseRecoveryStep`  | `invoke(outcome): ResponseOutcome` — rescue / replace / pass-through  |
| `ClientIdentityStep`    | Stamps client-identity tokens onto the request                        |
| `IdempotencyKeyStep`    | Adds an idempotency-key header for configured methods                 |

Retry primitives live in `pipeline.step.retry`:

| Type               | Role                                                                  |
|--------------------|-----------------------------------------------------------------------|
| `RetryRecovery`        | Recovery step that re-invokes the transport with backoff + `Retry-After` honoring |
| `RetrySettings`    | Immutable retry policy (timeout, backoff, max attempts, retryable statuses/methods) |
| `BackoffCalculator`| Computes the per-attempt delay                                        |
| `RetryAfterParser` | Parses `Retry-After` / `X-RateLimit-Reset` pacing hints              |

See [Pipeline Mechanism](pipelines.md) for full design documentation.

### Client Interface

**Package**: `org.dexpace.sdk.core.client`

```kotlin
fun interface HttpClient : AutoCloseable {
    fun execute(request: Request): Response
    override fun close() { /* default no-op */ }
}
```

A minimal interface that consuming libraries implement against their chosen HTTP transport
(HttpURLConnection, Apache HC, Jetty, Netty, etc.). The SDK provides everything around
this interface — body abstractions, logging, pipelines, contexts — but not the transport.

Both `HttpClient` and `AsyncHttpClient` extend `AutoCloseable` with a default no-op
`close()`, so SAM literals (`HttpClient { req -> ... }`) and lightweight wrappers remain
valid without an explicit close override. Transports that own background threads,
connection pools, or executors override `close()` to release them. See the
[Lifecycle](#lifecycle) cross-cutting section for the full contract (idempotency,
ownership distinction, interrupt-safety).

Two production-ready reference transports ship with the project today: `sdk-transport-okhttp`
(OkHttp 5.x, Java 8 bytecode) and `sdk-transport-jdkhttp` (`java.net.http.HttpClient`, Java 11
bytecode). Both implement `HttpClient` and `AsyncHttpClient` on a single class and can be
instantiated either by passing a preconfigured underlying client (BYO factory — `close()` is a
no-op, the caller owns the client's lifecycle) or by using the SDK-managed builder (`close()`
releases the underlying transport resources). See the README's "Choosing a transport" section
for usage examples.

### Pagination

**Package**: `org.dexpace.sdk.core.pagination`

One unified package for walking multi-page responses, offering two complementary entry styles
(strategy-driven and functional) over a single `Page` type that exposes the raw per-page `Response`.

| Type                                                            | Role                                                                  |
|-----------------------------------------------------------------|-----------------------------------------------------------------------|
| `Page<T>` / `PageInfo<T>`                                       | `Page<T>` exposes the raw per-page `Response` and is `Closeable`: its `items` are materialized and its `statusCode` / `headers` / `request` survive `close()`, while the raw response body/connection is live only while the page is current. `PageInfo<T>` is the strategy's parse result (items + next request) |
| `CloseablePages<T>`                                             | Auto-closing, single-use page-level view returned by `byPage()`: closes each page as you advance past it and closes the page still held on view-`close()`; exposes `iterator()` / `stream()`. Wrap in `use {}` (Kotlin) / try-with-resources (Java) so an early break still releases the held page |
| `Paginator<T>`                                                  | Strategy-driven sync paginator over an `HttpClient`; exposes item-level (`iterateAll` / `streamAll`, which eager-close each page so item consumers carry no close burden) and page-level (`byPage`, returning a `CloseablePages`) views; carries a `maxPages` safety cap |
| `AsyncPaginator<T>`                                             | Non-blocking counterpart over an `AsyncHttpClient` (`forEachAsync` / `collectAllAsync` / `forEachPageAsync`); `forEachPageAsync` delivers a live page valid only during the consumer callback (the driver closes it as soon as the callback returns) |
| `PaginationStrategy<T>`                                         | Parses a response into a `PageInfo` — items plus the next-page request (or `null` to stop) |
| `CursorPaginationStrategy` / `PageNumberPaginationStrategy` / `LinkHeaderPaginationStrategy` | The shipped strategies |
| `PagedIterable<T>`                                              | Functional, transport-agnostic first/next-page fetcher abstraction, with its own `maxPages` cap |
| `PageWalker<T>` (internal)                                      | Shared driver behind the sync paths, exposing a live-page iterator, an eager-closing item iterator, and an item stream |

Token-style APIs (`next_page_token`, `pageToken`, …) are handled by `CursorPaginationStrategy`
constructed with the query-param name set (e.g. `"page_token"`), so no separate token strategy is needed.

### Serialization

**Package**: `org.dexpace.sdk.core.serde`

| Type           | Role                                                                        |
|----------------|----------------------------------------------------------------------------|
| `Serde`        | Bundle exposing a `serializer` and a `deserializer` for one wire format     |
| `Serializer`   | Encode values to bytes / strings / streams                                  |
| `Deserializer` | Decode from `String`, `ByteArray`, or `InputStream` using an explicit `Class<T>` type token |
| `Tristate<T>`  | Three-valued container (Absent / Null / Present) for `PATCH` payloads        |
| `OpenEnum<K, V>` | Forward-compatible enum over a wire string: a closed `Known` enum plus a `Value` enum with an `UNKNOWN` sentinel, resolved once through a per-type `Descriptor` that rejects drift between the two enums at class initialization. Never throws on an unknown string and keeps it as `rawValue`; equality is by concrete type and `rawValue` |
| `JsonField<T>` | Four-valued read-model field (Missing / Null / Known / Raw) for forward-compatible decoding |
| `RawJson`      | Immutable JSON tree (Obj / Arr / Str / Num / Bool / Null); `Num` keeps its RFC 8259 literal verbatim |

The core module defines abstractions only. Concrete implementations (Jackson, Moshi, kotlinx.serialization) belong in
optional extension modules. `sdk-serde-jackson` ships today as the reference Jackson 2.18 adapter, including a
`TristateModule` that wires the `Tristate<T>` type through Jackson's
serializer / deserializer pipeline, an `OpenEnumModule` that encodes every `OpenEnum` subtype as its raw JSON
string and decodes any string through the subtype's public static `of(String)` factory, and a `JsonFieldModule`
that wires `JsonField<T>` and `RawJson`.
`Tristate` is the PATCH write model; `JsonField` is the read model, whose `Raw` state keeps a value that does not
bind to the declared type instead of failing or dropping it. `JsonField.fromTristate` lifts a `Tristate`; there is
deliberately no reverse conversion, because `Raw` has no lossless three-state mapping.

#### Jackson adapter (`sdk-serde-jackson`)

| Type                       | Visibility | Role                                                                 |
|----------------------------|------------|----------------------------------------------------------------------|
| `JacksonSerde`             | public     | `Serde` impl + typed `deserializeAs(input, TypeReference<T>)` helpers |
| `JacksonObjectMappers`     | public     | `defaultObjectMapper()` factory with SDK-correct defaults             |
| `TristateModule`           | public     | Jackson `SimpleModule` wiring `Tristate<T>` ser/de + property-omit hook |
| `OpenEnumModule`           | public     | Jackson `SimpleModule` wiring `OpenEnum` ser/de: raw string out, any string in, non-string tokens rejected; `of(String)` found reflectively and cached per type, not per decode |
| `JsonFieldModule`          | public     | Jackson `SimpleModule` wiring `JsonField<T>` + `RawJson` ser/de: Known bound from a `TokenBuffer` copy as Jackson binds buffered values, Raw fallback keeping float/big-integer literals exact, Missing omission |

SDK-correct mapper defaults installed by `JacksonObjectMappers.defaultObjectMapper()`:

- `KotlinModule`, `JavaTimeModule`, `Jdk8Module`, `TristateModule`, `OpenEnumModule`, `JsonFieldModule` all registered.
  `JacksonSerde.from(mapper)` registers `OpenEnumModule` and `JsonFieldModule` (always) and `TristateModule` (unless
  `registerTristate = false`) on its copy of a caller's mapper.
- `DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES` disabled — payloads can grow without breaking clients.
- `SerializationFeature.WRITE_DATES_AS_TIMESTAMPS` disabled — emits ISO-8601 strings, not epoch numbers.

### Instrumentation

**Package**: `org.dexpace.sdk.core.instrumentation`

| Type                         | Role                                               |
|------------------------------|----------------------------------------------------|
| `InstrumentationContext`     | Base context carrying trace/span ids and span management |
| `Span` / `NoopSpan`          | A unit of work in a trace, plus its no-op default  |
| `Tracer` / `HttpTracer` / `NoopTracer` | Span factories, plus the no-op default   |
| `TracingScope`               | Scoped tracing lifecycle (`AutoCloseable`)         |
| `TraceIdType`                | Trace-id generation strategy                        |
| `NoopInstrumentationContext` | No-op default for non-instrumented calls           |
| `ClientLogger` / `LoggingEvent` | Structured logging façade over SLF4J            |
| `UrlRedactor` / `MdcSnapshot`   | Log-safe URL redaction and MDC capture          |

The `instrumentation.metrics` sub-package adds metric abstractions (`Meter`, `LongCounter`,
`DoubleHistogram`) with `NoopMeter` as the default. `sdk-core` ships only these abstractions
and their no-op implementations; a concrete OpenTelemetry adapter is expected to live in a
separate module.

## Log correlation

Log correlation is wired through SLF4J MDC: `Span.makeCurrentWithLoggingContext()` pushes `trace.id` / `span.id` for the scope, and `LoggingEvent.log()` folds MDC into every emitted event as structured fields. MDC is per-thread; callers using `CompletableFuture` chains or coroutines must propagate explicitly (see `TracingScope` KDoc).

### Generics and Utilities

| Type             | Package    | Role                                                                  |
|------------------|------------|-----------------------------------------------------------------------|
| `Builder<out T>` | `generics` | Generic builder interface implemented by every SDK builder: `fun build(): T` |
| `util`           | `util`     | `Clock`, `Futures`, `ProxyOptions`, `RetryUtils`, `SdkInfo`, `Uuids`, `DateTimeRfc1123`, and small annotation helpers |
| `config`         | `config`   | `Configuration` + `ConfigurationBuilder` — typed configuration lookup |

---

## Data Flow

### Request Lifecycle

```
                          Application Code
                                │
                                ▼
                     Request.builder().build()
                                │
                                ▼
                    ┌─── DispatchContext ───┐
                    │  InstrumentationCtx   │
                    └──────────┬────────────┘
                               │
                    ┌──────────▼────────────┐
                    │    RequestRecoveryChain     │
                    │  step1 → step2 → ...  │  Add headers, auth, validation
                    └──────────┬────────────┘
                               │
                    ┌──────────▼────────────┐
                    │   LoggableRequestBody  │  (if logging enabled)
                    │   TeeSink mirror       │
                    └──────────┬────────────┘
                               │
                    ┌──────────▼────────────┐
                    │   HttpClient.execute() │  Transport layer
                    └──────────┬────────────┘
                               │
                               ▼
                          Response
```

### Response Lifecycle

```
                       HttpClient.execute()
                               │
                               ▼
                    ┌──────────────────────┐
                    │   ResponseRecoveryChain    │  Post-processing steps
                    └──────────┬───────────┘
                               │
                    ┌──────────▼───────────┐
                    │ LoggableResponseBody  │  (if logging enabled)
                    │ Drain-once + snapshot │
                    └──────────┬───────────┘
                               │
                    ┌──────────▼───────────┐
                    │  ExchangeContext      │  Request + Response paired
                    └──────────┬───────────┘
                               │
                               ▼
                       Application Code
                  response.body?.source()?.readUtf8()
```

---

## Cross-Cutting Design Decisions

### Zero Dependencies

The SDK core avoids all third-party dependencies (beyond SLF4J and Kotlin stdlib):

- **No Okio**: `sdk-core` defines I/O interface contracts only (`Source`/`Sink`/`Buffer` …);
  the Okio 3.x dependency lives in the optional `sdk-io-okio3` adapter (see [I/O Module](io.md))
- **No Jackson/Moshi/kotlinx**: Serialization is abstract in core; concrete implementations
  belong in extension modules (`sdk-serde-jackson` today)
- **No coroutines**: The core exposes blocking calls that work on any scheduler; coroutine
  support lives in the optional `sdk-async-coroutines` adapter
- **No HTTP transport**: `HttpClient`/`AsyncHttpClient` are interfaces; consumers pick their transport

This means any JVM project can depend on `sdk-core` without transitive dependency conflicts.

The reference transport modules are the deliberate exception to the zero-dep rule: each pulls
in exactly one transport library — OkHttp 5.x for `sdk-transport-okhttp`, and no additional
runtime dependency for `sdk-transport-jdkhttp` (it uses the JDK standard library's
`java.net.http.HttpClient`). The principle still holds: `sdk-core` itself has zero runtime
deps; transport libraries are isolated to their own modules so consumers only pay for the
transport they pick.

### JDK 8 Compatibility

All code targets Java 8 bytecode (`jvmTarget = "1.8"`). Specific implications:

- `InputStream.transferTo()` (Java 9+) is avoided; manual 8 KB copy loops are used instead
- `Thread.threadId()` (Java 19+) is avoided; `Thread.currentThread().id` is used with
  `@Suppress("DEPRECATION")`
- `ReentrantLock` (Java 5+) replaces `synchronized` for future-proofing with virtual threads
- No `java.net.http.HttpClient` (Java 11+); the `HttpClient` interface is transport-agnostic

### Cross-Compile Toolchain Discipline

Most modules compile against Java 8 bytecode, but two need a newer JDK: `sdk-transport-jdkhttp`
targets 11 (`java.net.http.HttpClient` was finalised in JEP 321) and `sdk-async-virtualthreads`
targets 21 (virtual threads). Each of those modules raises its target by overriding **three**
things in its own build script:

```kotlin
kotlin {
    jvmToolchain(21)                       // which JDK compiles the module
}

java {
    sourceCompatibility = JavaVersion.VERSION_21   // Java-source level
    targetCompatibility = JavaVersion.VERSION_21   // bytecode version `compileJava` emits
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)    // bytecode version `compileKotlin` emits
    }
}
```

(`sdk-transport-jdkhttp` does the same with `11`/`VERSION_11`/`JVM_11`.) **All three** overrides
are mandatory. The `java {}` block governs `compileJava` and keeps Gradle's JVM-target validation
between `compileJava` and `compileKotlin` happy; a module that sets only the Kotlin toolchain and
`jvmTarget` but omits the `java {}` block will trip that validation or compile its Java sources at
the wrong level.

The root build registers a `plugins.withId("org.jetbrains.kotlin.jvm")` callback that sets
`jvmTarget` to `JVM_1_8` for every Kotlin module by default. A module that bumps only the
toolchain — say to JDK 21 — but leaves `jvmTarget` at the inherited `1.8` will compile *against*
the JDK 21 standard library while *emitting* Java-8-format class files. The result links fine on
the build machine but references methods that do not exist on a Java 8 runtime, so a downstream
Java 8 consumer fails at call time with `NoSuchMethodError`. Setting `jvmTarget` to match the
toolchain makes the Kotlin compiler reject newer-than-target stdlib references at compile time
instead, turning that runtime failure into a build error.

This per-module override is the current, deliberately safe arrangement. The discipline matters
under a hypothetical future consolidation onto a single newer toolchain (for build speed, or to
sidestep the detekt-1.23.x crash on JDK 25+). If every module were compiled by, say, JDK 17 while
the Java-8-target modules kept `jvmTarget = JVM_1_8`, those modules would again be compiling
against a newer stdlib than they emit bytecode for. Guarding that arrangement requires a
`--release 8` / `-Xjdk-release=8` flag on the Java-8-target modules so the compiler bounds the
*visible* API to Java 8, not just the bytecode version. As long as each module that needs a newer
runtime carries its own matched `jvmToolchain` + `jvmTarget` pair, no `--release` guard is needed;
adopt one only if the toolchain is ever unified.

### Immutability and Builders

All HTTP model classes follow the same pattern:

```kotlin
@ConsistentCopyVisibility
data class Request private constructor(
    val method: Method,
    val url: URL,
    val headers: Headers,
    val body: RequestBody?
) {
    fun newBuilder(): RequestBuilder = RequestBuilder(this)

    class RequestBuilder : Builder<Request> {
        fun method(method: Method) = apply { ... }
        fun url(url: String) = apply { ... }
        override fun build(): Request = ...
    }

    companion object {
        fun builder(): RequestBuilder = RequestBuilder()
    }
}
```

- **Private constructor**: Forces use of builder
- **`data class`**: Gives `equals()`, `hashCode()`, `toString()`, `copy()` for free
- **`newBuilder()`**: Creates a pre-filled builder for modification
- **`Builder<out T>`**: Generic interface ensuring all builders have `fun build(): T`

### Request URL Model

`Request` stores its target as a single resolved `java.net.URL` and layers the `QueryParams`
multimap (`http.common`) on top for structured query manipulation, rather than modelling a fully
deconstructed URL value object. This preserves the DNS-free equality contract — `Request` compares
`url.toExternalForm()`, a pure string comparison, because `java.net.URL.equals` / `hashCode`
resolve the host via DNS (blocking, and wrong for virtual hosts) — and puts a structured model
where the manipulation pressure actually is (the query string). A deconstructed `Url` model and/or
a `java.net.URI` migration remain deferred until richer path handling earns them; minimal
path-template substitution lives in the `OperationParams` SPI. Full rationale and the alternatives
weighed: see the "Request URL Model" section in [`http.md`](http.md).

### Virtual Thread Safety

The SDK uses `ReentrantLock` over `synchronized` wherever locking is needed:

| Aspect                  | `synchronized`           | `ReentrantLock`             |
|-------------------------|--------------------------|-----------------------------|
| Virtual thread behavior | **Pins** carrier thread  | Virtual thread **unmounts** |
| JDK availability        | 1.0+                     | 5+ (within target)          |
| Kotlin idiom            | `synchronized(lock) { }` | `lock.withLock { }`         |

This is a forward-compatible choice: the SDK works correctly on Java 8 today and takes
full advantage of virtual threads on Java 21+ without code changes.

### Internal Visibility

Kotlin's `internal` modifier scopes visibility to the compilation module. The SDK uses
this to hide implementation details:

- `sdk-core` / `io` package — `TeeSink` is `internal`; callers interact through `Buffer`,
  `Source`, `Sink`, `BufferedSource`, `BufferedSink`, `IoProvider`, and `Io` (all public).
- `sdk-io-okio3` — the concrete adapter classes (`OkioBuffer`, `OkioBufferedSource`,
  `OkioBufferedSink`) are `internal`; only `OkioIoProvider` is public.

Concrete I/O implementations belong in adapter modules, not in `sdk-core`. This keeps the
core dependency-free while still letting `internal` hide adapter internals within their
respective modules.

### Cancellation

Every blocking call in the SDK respects `Thread.interrupt()`. When a thread is interrupted
while the SDK is blocked on a network read, a `Thread.sleep` inside a retry policy, a
`ReentrantLock` acquire in a rate limiter, or any other blocking operation, the SDK
responds in a uniform way:

1. Catches `InterruptedException` at the blocking site.
2. Calls `Thread.currentThread().interrupt()` to preserve the interrupt status so any
   subsequent blocking call also surfaces it.
3. Throws `InterruptedIOException` (or the operation's natural failure exception with
   `InterruptedException` added as a suppressed cause).
4. Classifies the interruption as **non-retryable** — an interrupt-driven failure is not a
   `Retryable` condition, so the retry step never re-issues it.

Loops bounded by user input (retry attempts, paged iteration, server-sent-event
consumption, drain loops in body logging) check `Thread.currentThread().isInterrupted` at
the top of each iteration to abort early between blocking calls.

What this means for consumers:

- Calling `Thread.interrupt()` on a thread that's executing an SDK call is the supported
  cancellation mechanism.
- Threads that catch `InterruptedException` from the SDK should re-throw or re-interrupt
  themselves — the SDK has already preserved the interrupt status, and swallowing the
  exception silently breaks downstream cancellation.
- Coroutine consumers running SDK calls inside `withContext(Dispatchers.IO)` get
  cancellation propagation for free — `Job` cancellation interrupts the blocked thread,
  which the SDK handles per the convention above.

The convention covers calls the SDK makes on a caller's thread. The opt-in leak detector's
reaper is the exception: it is an SDK-owned daemon that is never shut down and runs no
caller's work, so it deliberately ignores interrupts and keeps draining (see
[Leak Detection](#leak-detection), spec OBS-43).

### Lifecycle

`HttpClient` and `AsyncHttpClient` extend `java.lang.AutoCloseable`. The interfaces ship a
default no-op `close()` so SAM literals (`HttpClient { req -> ... }`) and lightweight
wrappers stay valid without modification. Transports that own background threads,
connection pools, or executors override `close()` to release those resources.

The contract every transport implementation must uphold:

1. **Idempotent.** Repeated `close()` calls must be safe. The canonical pattern uses
   `private val closed = AtomicBoolean(false)` plus `closed.compareAndSet(false, true)` —
   lock-free, virtual-thread-friendly, no `synchronized` (which would pin a carrier thread
   under Loom).
2. **Ownership-aware.** Distinguish SDK-owned resources from user-supplied dependencies.
   An `internal val owned: Boolean` field — set to `true` only by the SDK's own builder
   (`OkHttpTransport.builder().build()`, `JdkHttpTransport.builder().build()`) and `false`
   by the BYO factory (`OkHttpTransport.create(yourClient)`,
   `JdkHttpTransport.create(yourClient)`) — gates the close action. Caller-supplied
   `OkHttpClient`s, `java.net.http.HttpClient`s, and `Executor`s are NEVER touched by the
   SDK; their lifecycle belongs to the caller.
3. **Interrupt-safe.** If `close()` waits on `executorService.shutdown()` or similar, it
   must respect `Thread.interrupt()` per the [Cancellation](#cancellation) convention. The
   current OkHttp adapter calls `shutdown()` (non-blocking) rather than `shutdownNow()` or
   `awaitTermination(...)`, so this is enforced trivially — no blocking step exists. Any
   future blocking close path must catch `InterruptedException`, restore the interrupt
   status, and surface as `InterruptedIOException`.
4. **Best-effort, non-throwing.** A failure to shut down one sub-resource must not
   prevent the rest of the close path from running. Adapters log the failure at
   `WARN` via the SDK's `ClientLogger` and continue.

Concrete adapter behaviour:

- **`sdk-transport-okhttp`** — `OkHttpTransport.close()` on an SDK-owned client calls
  `dispatcher.executorService.shutdown()` (graceful drain), `connectionPool.evictAll()`
  (release idle sockets), and `cache?.close()` (release file descriptors). On a
  user-supplied client, all three are skipped.
- **`sdk-transport-jdkhttp`** — `JdkHttpTransport.close()` on an SDK-owned client casts
  the underlying `java.net.http.HttpClient` to `AutoCloseable`. The interface was added
  in JDK 21 (JEP 461), so on JDK 11–20 the `instanceof` check returns `false` and the
  close is a documented no-op; on JDK 21+ the JDK client's selector and internal daemon
  executor are shut down promptly. The transport additionally shuts down any SDK-owned
  `ExecutorService` it passed to `HttpClient.Builder.executor(...)`; today the builder
  does not expose that knob, so the field is wired in advance for a future
  `Builder.executor(...)` opt-in.

After `close()` returns, the behaviour of subsequent `execute(...)` / `executeAsync(...)`
calls is undefined — implementations may throw or return an error response, but the SDK
does not mandate a specific failure mode. Callers should not reuse a closed transport;
they should construct a fresh one.

### Leak Detection

Closing a response body is the caller's job (see [Response Lifecycle](#response-lifecycle)).
An opt-in, log-only detector (spec OBS-41..OBS-43) helps callers find the places where they
forget. It is internal to `sdk-core` (`instrumentation.LeakDetector`). Its only public surface
is two well-known configuration keys:

| Key (env / system property)                                                         | Effect                                                    |
|-------------------------------------------------------------------------------------|-----------------------------------------------------------|
| `DEXPACE_LEAK_DETECTION` / `dexpace.leak.detection`                                 | Turns detection on (strict `true`; default off)           |
| `DEXPACE_LEAK_DETECTION_CAPTURE_STACK` / `dexpace.leak.detection.capture.stack`     | Also records each resource's creation stack               |

- **Resolution.** Both keys are read once through the global `Configuration`, when the
  detector class initialises on the first response body or SSE stream. Any failure there leaves
  detection off: a `SecurityException`, a `LinkageError` because `slf4j-api` is absent at runtime,
  and even a `VirtualMachineError`. Containing fatal errors breaks the SDK's usual rule on purpose:
  a throw from a class initialiser leaves the class unusable for the life of the process, so one
  transient `StackOverflowError` or `OutOfMemoryError` during the first body creation would make
  every later `ResponseBody.create` fail with `NoClassDefFoundError`, even with detection off.
  After that one-time resolution, while detection is off, `track()` is a single static read that
  returns `null`: no allocation, no lock, and no SLF4J logger is touched.
- **Wiring.** `ResponseBody.create` (the factory both transports use) and `SseStream` register
  themselves at construction. They deregister inside their existing `closed.compareAndSet`
  close paths, including `SseStream`'s end-of-stream and mid-stream-failure releases, before
  they release the underlying handle, so a closed resource is never reported even when that
  release throws. `LoggableResponseBody` releases its delegate through the delegate's own
  `close()` (BODY-23), including on the drain's full-capture and read-failure paths, so a
  logged body is deregistered too. When a transport fails to build the SDK response after
  creating the body, it closes that body rather than only the native handle.
- **Mechanism.** Each tracked resource gets a `PhantomReference` on one process-wide
  `ReferenceQueue`, so it works on JDK 8 with no `Cleaner`. The live set is a
  `ConcurrentHashMap.newKeySet()`. Each tracker is removed from it at most once, by whichever of
  `close()` and the reaper gets there first, which guarantees at most one report. A single daemon thread,
  `dexpace-leak-detector`, drains the queue. It starts lazily under a `ReentrantLock`, at most
  once per loaded copy of `sdk-core` (in practice once per process; an application that loads
  `sdk-core` through several class loaders gets one per loader, as with the process-wide retry
  scheduler), and is never shut down, the same pattern as that scheduler. Like
  `java.lang.ref.Cleaner`'s thread, it swallows interrupts, logger failures and any other error,
  so nothing short of the VM's death stops it; after an unexpected failure it pauses for 10 ms,
  so a failure that keeps recurring cannot spin a core. It resets its context class loader to
  `sdk-core`'s own and clears any MDC it inherited, so it neither pins the first registering
  caller's context class loader nor reports with that caller's MDC. Other state a thread copies
  from its creator stays: that caller's thread group (or the one a security manager picks), its
  priority, its inheritable thread-locals and, on runtimes that still record one, its
  access-control context. If the thread cannot be started (for example
  `OutOfMemoryError: unable to create native thread`), resource creation still succeeds: the
  resource is simply not tracked, detection stays off for the rest of the process (later
  creations take the same single static read as a never-enabled detector), and one
  `WARN` with event `resource.leak.reaper_failed` says so, logged on the registering caller's
  thread. Only another `VirtualMachineError` from the start propagates to that caller; it marks
  nothing failed, so the next registration retries.
- **Log-only.** A leak is a single `WARN` with event `resource.leak` and a `resource` field,
  emitted on the reaper thread through the SLF4J logger
  `org.dexpace.sdk.core.instrumentation.LeakDetector`. That name is a literal, so it survives
  R8/ProGuard renaming. When stack capture is on, the creation site is attached as the cause.
  The detector never closes, releases, or reads the leaked resource, so program behaviour is
  the same with it on or off, apart from the report and the rare fatal `VirtualMachineError`
  from starting the reaper (above), which only an enabled detector can hit.
- **Caveats.** Reports depend on the GC: late, or never on a quiet heap. `ContextStore` holds a
  registered context's request and response strongly (CTX-19), so a body whose call context
  was never closed is reported only after that context is evicted past the store's cap. Bodies
  built outside `ResponseBody.create`, such as custom subclasses, are not tracked. An
  `SseStream` is tracked on its own, so a stream dropped without its own `close()` is reported
  even when the response it wraps was closed directly; close the stream, which closes the
  response, rather than the response alone. Because the reaper is never stopped, it keeps its
  own copy of `sdk-core` loaded, as the retry scheduler does once started. In a container that hot-redeploys
  an application bundling `sdk-core`, each redeploy with detection on leaves one reaper thread
  and that copy's class loader behind; enable detection in development or staging, or load
  `sdk-core` from a shared library.

---

## File Inventory

### Kotlin Sources

| Package              | Key Types                                                                                       |
|----------------------|-------------------------------------------------------------------------------------------------|
| `io`                 | Source, Sink, BufferedSource, BufferedSink, Buffer, IoProvider, Io, TeeSink (internal)          |
| `http.request`       | Request, RequestBody, FileRequestBody, LoggableRequestBody, Method                              |
| `http.response`      | Response, ResponseBody, LoggableResponseBody, Status                                            |
| `http.response.exception` | HttpException, HttpExceptionFactory, Retryable, RequestTimeoutException (and siblings), NetworkException |
| `http.common`        | Headers, MediaType, CommonMediaTypes, Protocol, ETag, HttpRange, RequestConditions             |
| `http.context`       | CallContext, DispatchContext, RequestContext, ExchangeContext, ContextStore                     |
| `http.pipeline`      | HttpPipeline, HttpPipelineBuilder, HttpStep, Stage, AsyncHttpPipeline (+ `.steps`)              |
| `http.sse`           | ServerSentEvent, ServerSentEventReader, ServerSentEventListener                                 |
| `auth`               | Credential, KeyCredential, BearerToken, ChallengeHandler, Basic/Digest/CompositeChallengeHandler, AuthChallengeParser |
| `pipeline`           | RequestRecoveryChain, ResponseRecoveryChain, RecoveryChain, ResponseOutcome                           |
| `pipeline.step`      | PipelineStep, RequestPipelineStep, ResponsePipelineStep, ResponseRecoveryStep, ClientIdentityStep, IdempotencyKeyStep |
| `pipeline.step.retry`| RetryRecovery, RetrySettings, BackoffCalculator, RetryAfterParser                                   |
| `pagination`         | Page (Closeable; raw per-page Response), PageInfo, CloseablePages, Paginator, AsyncPaginator, PaginationStrategy, Cursor/PageNumber/LinkHeader strategies, PagedIterable, PageWalker (internal) |
| `client`             | HttpClient, AsyncHttpClient                                                                      |
| `serde`              | Serde, Serializer, Deserializer, Tristate, OpenEnum, JsonField, RawJson                          |
| `instrumentation`    | InstrumentationContext, Span, NoopSpan, NoopInstrumentationContext, Tracer, TracingScope, TraceIdType, ClientLogger, LeakDetector (internal) |
| `instrumentation.metrics` | Meter, LongCounter, DoubleHistogram, NoopMeter                                              |
| `config`             | Configuration, ConfigurationBuilder                                                              |
| `generics`           | Builder                                                                                          |
| `util`               | Clock, Futures, ProxyOptions, RetryUtils, SdkInfo, Uuids, DateTimeRfc1123                        |

### Okio adapter (`sdk-io-okio3`)

| Type             | Visibility | Role                                                          |
|------------------|------------|---------------------------------------------------------------|
| `OkioIoProvider` | public     | Singleton `IoProvider` — `Io.installProvider(OkioIoProvider)` |
| `OkioBuffer`     | internal   | `Buffer` wrapping `okio.Buffer`                               |
| `OkioBufferedSource` | internal | `BufferedSource` wrapping `okio.BufferedSource`             |
| `OkioBufferedSink`   | internal | `BufferedSink` wrapping `okio.BufferedSink`                 |
