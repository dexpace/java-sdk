<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/dexpace-wordmark-dark.svg">
    <img alt="dexpace" src="docs/assets/dexpace-wordmark-light.svg" width="320">
  </picture>
</p>

<h1 align="center">Java SDKs Platform</h1>

[![CI](https://github.com/dexpace/java-sdk/actions/workflows/ci.yml/badge.svg)](https://github.com/dexpace/java-sdk/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Kotlin](https://img.shields.io/badge/kotlin-2.3.21-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org)
![JDK](https://img.shields.io/badge/JDK-8%2B-437291.svg?logo=openjdk&logoColor=white)
![Coverage](https://img.shields.io/badge/coverage-%E2%89%A580%25-success.svg)

A toolkit for building HTTP client libraries on the JVM. Dexpace is not an HTTP client: it is the machinery a client is made of. Immutable request and response models, a staged pipeline runtime, resilience steps, and seams for transport, I/O, serialization, and async runtimes.

Written in Kotlin, targeting JDK 8 bytecode. `sdk-core` has zero runtime dependencies beyond the Kotlin standard library and the SLF4J API (compile-only); every third-party library lives behind an adapter module, so consumers pay only for the runtime they use.

Current version `0.0.1-alpha.1`. The public API is stabilising and breaking changes between alpha releases are expected. External pull requests are welcome.

## Contents

[Quick start](#quick-start) ·
[Installation](#installation) ·
[Design principles](#design-principles) ·
[Modules](#modules) ·
[Documentation](#documentation) ·
[Usage](#usage) ·
[How do I…](#how-do-i) ·
[Pipeline stages](#pipeline-stages) ·
[Package map](#package-map-sdk-core) ·
[Shrinking with R8 / ProGuard](#shrinking-with-r8--proguard) ·
[Building](#building) ·
[Dependencies](#dependencies) ·
[License](#license)

## Quick start

**Minimal path — one factory, one send.**

When `sdk-io-okio3` is on the classpath it registers itself automatically via `ServiceLoader`;
no explicit `Io.installProvider(...)` call is needed unless you have multiple providers or need
to override the default.

```kotlin
val transport = OkHttpTransport.builder().build()
val pipeline = HttpPipeline.of(transport)

pipeline.send(Request.get("https://api.example.com/v1/resource")).use { response ->
    response.throwOnError()          // throws HttpException on 4xx / 5xx
    println(response.body?.string())
}
```

**With standard resilience** (redirect following, retry with backoff, instrumentation):

```kotlin
val pipeline = HttpPipeline.standard(transport)
```

**Typed round-trip** with `sdk-serde-jackson`:

```kotlin
val serde = JacksonSerde.withDefaults()

val body = RequestBody.create(CreateUserRequest(name = "Ada", email = "ada@example.org"), serde)
pipeline.send(Request.post("https://api.example.com/v1/users", body)).use { response ->
    response.throwOnError()
    val user = response.parsedWith(jsonHandler(serde, User::class.java)).value()
    println(user)
}
```

For a complete, runnable version of this wiring — an `IoProvider`, a transport, a serde, and a full pipeline driven against an embedded server — see the `sdk-example` module and run `./gradlew :sdk-example:run`. The rest of this document covers the moving parts: transports, the async pipeline, runtime adapters, and body logging.

## Installation

Published to Maven Central under group `org.dexpace`, version `0.0.1-alpha.1`.

**Gradle (Kotlin DSL):**

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    // Core contracts — always required
    implementation("org.dexpace:sdk-core:0.0.1-alpha.1")

    // I/O adapter (auto-registers via ServiceLoader; exactly one is needed)
    implementation("org.dexpace:sdk-io-okio3:0.0.1-alpha.1")

    // Transport — pick one (or bring your own HttpClient)
    implementation("org.dexpace:sdk-transport-okhttp:0.0.1-alpha.1")
    // implementation("org.dexpace:sdk-transport-jdkhttp:0.0.1-alpha.1")   // JDK 11+

    // Serialization (optional — skip if you manage raw bytes yourself)
    implementation("org.dexpace:sdk-serde-jackson:0.0.1-alpha.1")
}
```

**Maven:**

```xml
<dependency>
  <groupId>org.dexpace</groupId>
  <artifactId>sdk-core</artifactId>
  <version>0.0.1-alpha.1</version>
</dependency>
<dependency>
  <groupId>org.dexpace</groupId>
  <artifactId>sdk-io-okio3</artifactId>
  <version>0.0.1-alpha.1</version>
</dependency>
<dependency>
  <groupId>org.dexpace</groupId>
  <artifactId>sdk-transport-okhttp</artifactId>
  <version>0.0.1-alpha.1</version>
</dependency>
<dependency>
  <groupId>org.dexpace</groupId>
  <artifactId>sdk-serde-jackson</artifactId>
  <version>0.0.1-alpha.1</version>
</dependency>
```

Async runtime adapters (`sdk-async-coroutines`, `sdk-async-reactor`, `sdk-async-netty`,
`sdk-async-virtualthreads`) are optional; add only the ones your project uses.

## Design principles

- The request/response model is async-first and immutable: private constructors, builders, `newBuilder()` copies, and Java-friendly factories (`@JvmOverloads`, `@JvmStatic`, `@JvmField` where applicable).
- The pipeline runtime orders steps by stage, supports surgical type-based edits (`insertAfter<T>`, `replace<T>`, `remove<T>`), and enforces pillars: exactly one retry, redirect, auth, and instrumentation step per pipeline.
- Resilience ships in the box. Retry honours `Retry-After` and backs off exponentially with jitter; redirects strip authorization headers and reject HTTPS→HTTP downgrades; auth covers `KeyCredential`, cached `BearerToken`, and RFC 7616 Digest (MD5, MD5-sess, SHA-256, SHA-256-sess); instrumentation provides structured logging, tracing, and metrics.
- Body logging never disturbs the wire. Request bytes are captured through a `TeeSink` during the write; responses are drained once and re-read through `peek()` views, with race-safe consumed-once guards and cached drain errors.
- Two seams keep the core dependency-free: `IoProvider` for streams, and `HttpClient` / `AsyncHttpClient` for transport. The core has no opinion about how bytes reach the wire.

## Modules

| Module | Maven coordinate | Purpose | JVM target |
|---|---|---|---|
| `sdk-core` | `org.dexpace:sdk-core` | Contracts, pipeline runtime, sync + async pipelines, built-in steps. Zero runtime deps beyond SLF4J API and Kotlin stdlib. | Java 8 |
| `sdk-io-okio3` | `org.dexpace:sdk-io-okio3` | Okio 3.x implementation of `IoProvider`. Auto-registers via `ServiceLoader`. | Java 8 |
| `sdk-async-coroutines` | `org.dexpace:sdk-async-coroutines` | Kotlin coroutines adapter: `suspend` extensions, `CoroutineScope.completableFutureOf`, MDC propagation. | Java 8 |
| `sdk-async-reactor` | `org.dexpace:sdk-async-reactor` | Reactor `Mono` / `Flux` adapter, including SSE → `Flux` with backpressure. | Java 8 |
| `sdk-async-netty` | `org.dexpace:sdk-async-netty` | Netty `io.netty.util.concurrent.Future` adapter with bidirectional cancellation. | Java 8 |
| `sdk-async-virtualthreads` | `org.dexpace:sdk-async-virtualthreads` | JDK 21+ virtual-thread executor adapter (`AutoCloseable`). | Java 21 |
| `sdk-transport-okhttp` | `org.dexpace:sdk-transport-okhttp` | OkHttp 5.x implementation of `HttpClient` + `AsyncHttpClient`. | Java 8 |
| `sdk-transport-jdkhttp` | `org.dexpace:sdk-transport-jdkhttp` | `java.net.http.HttpClient` (JEP 321) implementation of `HttpClient` + `AsyncHttpClient`. | Java 11 |
| `sdk-serde-jackson` | `org.dexpace:sdk-serde-jackson` | Jackson 2.18 implementation of `Serde` with SDK-correct defaults (`FAIL_ON_UNKNOWN_PROPERTIES=false`, `WRITE_DATES_AS_TIMESTAMPS=false`) + `Tristate<T>`, `OpenEnum`, `JsonField<T>`, and `RawJson` ser/de. | Java 8 |

Each adapter module depends on `sdk-core` and exactly one third-party library. JDK 8 or newer is the baseline, with the two exceptions in the table: `sdk-transport-jdkhttp` needs JDK 11 and `sdk-async-virtualthreads` needs JDK 21. Local builds use Gradle 9.3.1 and Kotlin 2.3.21.

Two further modules build but are never published: `sdk-example`, the runnable end-to-end sample above, and `sdk-shrink-test`, a test-only harness that runs R8 against a consumer of the SDK to verify the toolkit survives downstream shrinking.

## Documentation

| Document | Description |
|---|---|
| [Architecture overview](docs/architecture.md) | Design, module structure, component responsibilities |
| [HTTP layer](docs/http.md) | Request/response models, headers, media types, context system, `HttpClient` |
| [I/O module](docs/io.md) | I/O contracts and the `IoProvider` seam |
| [HTTP body logging and concurrency](docs/http-body-logging-and-concurrency.md) | Body logging system, concurrency model, thread safety |
| [Pipeline mechanism](docs/pipelines.md) | Pipeline architecture, stages, step composition, async pipeline |
| [Style guides](styleguide/README.md) | Kotlin and Kotlin-on-JVM style guides this codebase follows |

## Usage

### Choosing a transport

Bring your own `HttpClient` / `AsyncHttpClient` implementation, or use one of the two reference transports that ship with the project.

#### OkHttp: `sdk-transport-okhttp`

```kotlin
// BYO factory: pass your own preconfigured OkHttpClient
val transport = OkHttpTransport.create(myOkHttpClient)

// OR SDK-managed builder
val transport = OkHttpTransport.builder()
    .connectTimeout(Duration.ofSeconds(5))
    .readTimeout(Duration.ofSeconds(30))
    .followRedirects(false)   // default — SDK has DefaultRedirectStep
    .build()
```

Implements both `HttpClient` (sync) and `AsyncHttpClient` (async, via OkHttp `Call.enqueue`). `CompletableFuture.cancel()` propagates to `okhttp3.Call.cancel()`. Java 8 bytecode.

#### java.net.http.HttpClient: `sdk-transport-jdkhttp` (JDK 11+)

```kotlin
// BYO factory
val transport = JdkHttpTransport.create(myJdkHttpClient)

// OR SDK-managed builder
val transport = JdkHttpTransport.builder()
    .connectTimeout(Duration.ofSeconds(5))
    .responseTimeout(Duration.ofSeconds(30))
    .httpVersion(JdkHttpTransport.HttpVersion.HTTP_2)   // default
    .build()
```

Implements both SPIs through `HttpClient.sendAsync`; `CompletableFuture.cancel()` aborts the underlying exchange natively. Java 11 bytecode, so consumers must be on JDK 11 or newer.

Request bodies over 64 KiB, or of unknown length, are streamed rather than buffered, and are sent with `Content-Length` when their length is known. The JDK client can resend a request by itself, re-reading its body. This happens, for example, when it follows a redirect that keeps the method (307/308, and 301/302 for methods other than POST), which it does only with `followRedirects(true)` or a BYO client's redirect policy. It also happens when it answers an authentication challenge: a 407 from a plaintext HTTP proxy, or a 401/407 handled by a BYO client's own `Authenticator`. On newer JDKs (not JDK 11) it happens after an HTTP/2 `GOAWAY` for a stream the server left unprocessed. A one-shot (non-replayable) body of that size cannot be resent, so the call fails with a `NetworkException`; supply a replayable body whenever such a resend may happen.

### The full synchronous pipeline

The quick start above shows the minimal path. A production pipeline usually fills every pillar:

```kotlin
val pipeline = HttpPipelineBuilder(transport)
    .append(SetDateStep())
    .append(DefaultRetryStep(HttpRetryOptions(maxRetries = 3)))
    .append(DefaultRedirectStep())
    .append(KeyCredentialAuthStep(KeyCredential("my-api-key")))
    .append(DefaultInstrumentationStep(HttpInstrumentationOptions(logLevel = HttpLogLevel.HEADERS)))
    .build()

val request = Request.builder()
    .url("https://api.example.com/v1/resource")
    .post(RequestBody.create("""{"key": "value"}""", CommonMediaTypes.APPLICATION_JSON))
    .build()

pipeline.send(request).use { response ->
    if (response.isSuccessful) {
        val bytes = response.body?.bytes()
        // process
    }
}
```

### Asynchronous: `AsyncHttpClient` + `AsyncHttpPipeline`

```kotlin
val async = AsyncHttpPipelineBuilder(asyncTransport)
    .append(/* AsyncHttpStep implementations */)
    .build()

async.sendAsync(request).whenComplete { response, error ->
    if (error != null) { /* handle */ }
    else response.use { /* process */ }
}
```

Bridge a sync pipeline to async:

```kotlin
val async = syncPipeline.toAsync(Executors.newVirtualThreadPerTaskExecutor())
```

### Kotlin coroutines: `sdk-async-coroutines`

```kotlin
import org.dexpace.sdk.async.coroutines.send

val response = async.send(request)   // suspend fun
```

### Reactor: `sdk-async-reactor`

```kotlin
import org.dexpace.sdk.async.reactor.sendMono

async.sendMono(request)
    .doOnNext { /* process */ }
    .subscribe()
```

Server-Sent Events as a `Flux` with backpressure:

```kotlin
response.body!!.source().readServerSentEventsAsFlux()
    .doOnNext { event -> /* handle event */ }
    .subscribe()
```

### Netty: `sdk-async-netty`

```kotlin
import org.dexpace.sdk.async.netty.executeNetty

val nettyFuture = asyncClient.executeNetty(request, eventLoop)
nettyFuture.addListener { /* fire on event-loop thread */ }
```

### Virtual threads: `sdk-async-virtualthreads` (JDK 21+)

```kotlin
val syncTransport = /* a blocking HttpClient */
syncTransport.asAsyncVirtualThreads().use { vt ->
    val future = vt.executeAsync(request)
    // ...
}   // close() releases the virtual-thread executor
```

### Body logging

```kotlin
// Request: bytes captured during write via TeeSink
val loggedRequest = LoggableRequestBody(body)
// pass `loggedRequest` as the request body; transport calls writeTo()
logger.debug("request body: {}", loggedRequest.snapshot().take(8 * 1024))

// Response: drained lazily, drain errors cached, peek-based repeat reads
val loggedResponse = LoggableResponseBody(response.body!!)
val preview = loggedResponse.snapshot(maxBytes = 8 * 1024)
val full = loggedResponse.source().readByteArray()   // still available
```

## How do I…

Copy-paste snippets for the most common tasks. All snippets assume a built `pipeline` and,
where serde is needed, a `JacksonSerde.withDefaults()` instance.

### Stamp a static bearer token on every request

```kotlin
val pipeline = HttpPipelineBuilder(transport)
    .append(KeyCredentialAuthStep(KeyCredential(apiKey = "my-token", prefix = "Bearer")))
    .build()
```

### Throw typed exceptions on 4xx / 5xx

Add `throwOnHttpError()` to the pipeline builder — it maps 4xx / 5xx error responses to typed
`HttpException` subclasses (`BadRequestException`, `TooManyRequestsException`, etc.); a non-error
1xx / 3xx (e.g. an unfollowed redirect) or 2xx response passes through unchanged:

```kotlin
val pipeline = HttpPipelineBuilder(transport)
    .appendStandardResilience()   // redirect + retry + instrumentation
    .throwOnHttpError()           // map 4xx/5xx to HttpException after retry exhaustion
    .build()
```

Or call `response.throwOnError()` at the call site instead (see the quick start).

### Override the timeout for a single request

```kotlin
val opts = RequestOptions.builder()
    .timeout(Duration.ofSeconds(60))
    .maxRetries(0)   // disable retry for this call
    .build()

pipeline.send(Request.get("https://api.example.com/slow"), opts).use { response ->
    // ...
}
```

### Page through a cursor-based resource

```kotlin
// The strategy rewrites the request URL for each page, setting `cursorQueryParam` to the cursor
// from the previous page; the extractor reads the page's items and next cursor in a single pass.
val paginator = Paginator(
    httpClient = pipeline,
    initialRequest = Request.get("https://api.example.com/items"),
    strategy = CursorPaginationStrategy(
        extractor = { response -> CursorResult(parseItems(response), nextToken(response)) },
        cursorQueryParam = "page_token",
    ),
)

paginator.iterateAll().forEach { item -> println(item) }
```

The `HttpPipeline` implements `HttpClient`, so pass the pipeline directly wherever a paging
strategy expects a transport — every page request then runs through the same resilience stack.

### Send a JSON body

```kotlin
// RequestBody.create defaults the Content-Type to the serde's media type (application/json).
val body = RequestBody.create(myPayload, serde)

val request = Request.builder()
    .url("https://api.example.com/v1/resource")
    .post(body)
    .addHeader(HttpHeaderName.ACCEPT, CommonMediaTypes.APPLICATION_JSON)
    .build()
```

### Find response bodies that are never closed

An unclosed response body holds its pooled connection until something breaks. Turn on the opt-in leak
detector to find the call sites, typically in development or a staging environment:

```bash
export DEXPACE_LEAK_DETECTION=true
export DEXPACE_LEAK_DETECTION_CAPTURE_STACK=true   # optional: record where each leaked body was created
# or as JVM system properties:
java -Ddexpace.leak.detection=true -Ddexpace.leak.detection.capture.stack=true ...
```

When a response body (built by `ResponseBody.create`, as both bundled transports do) or an `SseStream`
is garbage-collected without being closed, the SDK logs one `WARN` with event `resource.leak` and a
`resource` field naming the type, through the SLF4J logger `org.dexpace.sdk.core.instrumentation.LeakDetector`
(a fixed name that survives R8/ProGuard shrinking; filtering on the `resource.leak` event works too). With
stack capture on, the creation stack is attached as the cause. The detector only logs: it never closes
anything, so you still have to close the body yourself.

- **Read once.** Both keys go through the layered `Configuration` lookup
  (`Configuration.DEXPACE_LEAK_DETECTION`, `Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK`). They are
  read once from the global configuration, when the process creates its first response body or SSE stream.
  Set them, or call `Configuration.setGlobalConfiguration(...)`, before then. If reading them fails, for any
  reason, detection stays off and the body is created as usual.
- **Cost.** With detection off, a body pays a single static read. With it on, each body or stream registers
  a phantom reference and a single daemon thread (`dexpace-leak-detector`) logs the reports. Stack capture
  also records a stack trace per resource. If that thread cannot be started (for example
  `OutOfMemoryError: unable to create native thread`), the body is still created: detection turns itself off
  and logs one `WARN` with event `resource.leak.reaper_failed`. Only another fatal JVM error (a
  `VirtualMachineError`) while starting it reaches your call, and the next body retries the start. The
  thread is never stopped, so in a container that hot-redeploys an application bundling `sdk-core`, each
  redeploy with detection on leaves one thread (and its class loader) behind: enable detection in
  development or staging there.
- **Silence is not proof.** A report needs a GC to find the body unreachable, which can happen late or
  never on a quiet heap. A response whose call context was never closed stays pinned by the
  `ContextStore` until that context is evicted. Custom `ResponseBody` subclasses are not tracked.
- **Close the stream, not just the response.** An `SseStream` is tracked on its own, so dropping one without
  closing it is reported even if you closed the response it wraps. Closing the stream closes the response.

## Pipeline stages

Steps execute in declaration order of `Stage.entries`. Pillar stages (`isPillar = true`) admit exactly one step; non-pillar stages admit any number, ordered by `append` and `prepend`.

```
PRE_REDIRECT       →  REDIRECT (pillar) →  POST_REDIRECT    →  RETRY (pillar)    →
POST_RETRY         →  PRE_AUTH          →  AUTH (pillar)    →  POST_AUTH         →
PRE_LOGGING        →  LOGGING (pillar)  →  POST_LOGGING     →  PRE_SERDE         →
SERDE (pillar)     →  POST_SERDE        →  PRE_SEND         →  SEND (terminal — HttpClient.execute)
```

`PRE_REDIRECT` is the outermost stage: a step placed there (e.g. the one `throwOnHttpError()`
installs) observes only the final response, after the redirect and retry loops have run.

See [docs/pipelines.md](docs/pipelines.md) for the step-author walkthrough.

## Package map (`sdk-core`)

| Package | Highlights |
|---|---|
| `client` | `HttpClient`, `AsyncHttpClient` — the two transport SPIs (sync and async). |
| `http.request` | `Request`, `RequestBody`, `FileRequestBody`, `LoggableRequestBody`, `Method`. |
| `http.response` | `Response`, `ResponseBody`, `LoggableResponseBody`, `Status` (a value-carrying class with a total `fromCode`), plus the raw-vs-parsed seam: `ResponseHandler<T>` (with dep-free `string()`/`empty()` handlers) and a lazy, parse-once `ParsedResponse<T>`. |
| `http.response.exception` | Typed `HttpException` hierarchy (`BadRequestException`, `RequestTimeoutException`, `TooManyRequestsException`, `ServiceUnavailableException`, …) with `isRetryable` derived from `RetryUtils.isRetryable` and exposed via the `Retryable` interface, plus `NetworkException` and `HttpExceptionFactory`. |
| `http.common` | `Headers`, `HttpHeaderName` (interned), `QueryParams` (RFC 3986 query multimap), `MediaType`, `Protocol`, `HttpRange`, `ETag`, `RequestConditions`. |
| `http.context` | `CallContext` → `DispatchContext` → `RequestContext` → `ExchangeContext` chain, `ContextStore`. |
| `http.pipeline` | Sync (`HttpStep` / `HttpPipeline` / `HttpPipelineBuilder` / `PipelineNext` / `Stage`) and async (`AsyncHttpStep` / `AsyncHttpPipeline` / `AsyncHttpPipelineBuilder` / `AsyncPipelineNext`) pipeline machinery, plus `AsyncPipelineBridges`. |
| `http.pipeline.steps` | Concrete steps: `RetryStep`, `RedirectStep`, `AuthStep`, `KeyCredentialAuthStep`, `BearerTokenAuthStep`, `InstrumentationStep`, `SetDateStep`, and their `*Options` / `*Condition` types. |
| `http.sse` | `ServerSentEventReader` (WHATWG spec), `ServerSentEvent`, `ServerSentEventListener`, `BufferedSource.readServerSentEvents()`. |
| `auth` | `Credential` sealed hierarchy (`KeyCredential`, `NamedKeyCredential`, `BearerToken`), `BearerTokenProvider`, `AuthScheme`, per-operation `AuthRequirement` / `AuthDescriptor` with `AuthDescriptorResolver` precedence ladder, RFC 7235 challenge parser, `BasicChallengeHandler`, `DigestChallengeHandler`, `CompositeChallengeHandler`. |
| `pagination` | Unified paging surface: `Page<T>` (exposes the raw per-page `Response`; `Closeable`) / `PageInfo<T>`; `Paginator<T>` / `AsyncPaginator<T>` (strategy-driven, sync + async, each carrying a `maxPages` safety cap) exposing item-level (`iterateAll` / `streamAll`, which eager-close each page) and page-level views — sync `byPage` returns the auto-closing `CloseablePages` view (wrap in `use {}` / try-with-resources), async `forEachPageAsync` delivers a live page valid only during the consumer callback — over cursor / page-number / link-header `PaginationStrategy` implementations; `PagedIterable<T>` (functional, transport-agnostic first/next-page fetchers); and the internal `PageWalker` driver shared by the sync paths. Token-style APIs use `CursorPaginationStrategy` with the query-param name set (e.g. `"page_token"`). |
| `operation` | `OperationParams` — SPI projecting an operation's typed inputs (path / query / header / body) into a `Request` and the context chain, via `toRequest(baseUrl)` / `toRequestContext(baseUrl, dispatch)`. |
| `pipeline` | Recovery-aware primitives: `RequestRecoveryChain`, `ResponseRecoveryChain`, `RecoveryChain` over a sealed `ResponseOutcome`, with steps (`pipeline.step`, `pipeline.step.retry`) like `RetryRecovery`, `ResponseRecoveryStep`, `IdempotencyKeyStep`, `ClientIdentityStep`. |
| `serde` | `Serde`, `Serializer`, `Deserializer` abstractions, `Tristate<T>` (absent / null / present) for PATCH bodies, `OpenEnum<K, V>` (forward-compatible enum: a closed `Known` enum plus a `Value` enum with an `UNKNOWN` sentinel, keeping unknown wire strings), `JsonField<T>` (missing / null / known / raw) for forward-compatible reads, the `RawJson` value tree (numbers kept verbatim), and `SerdeException` (the unchecked failure adapters translate codec errors into). |
| `io` | `Source`, `Sink`, `Buffer`, `BufferedSource`, `BufferedSink`, `IoProvider`, `Io`, `TeeSink`. |
| `instrumentation` | `ClientLogger` (zero-alloc disabled path), `LoggingEvent`, `UrlRedactor`, `Tracer` / `NoopTracer`, `Span` / `NoopSpan`, `InstrumentationContext`. |
| `instrumentation.metrics` | `Meter`, `LongCounter`, `DoubleHistogram`, `NoopMeter`. |
| `config` | `Configuration` (system-property + env-var layered lookup, plus well-known keys such as `MAX_RETRY_ATTEMPTS`, the proxy variables, and the `DEXPACE_LEAK_DETECTION` switches), `ConfigurationBuilder`. |
| `util` | `Clock`, `Uuids` (non-blocking v4), `DateTimeRfc1123`, `RetryUtils`, `ProxyOptions`, `Futures`. |
| `generics` | `Builder<T>` — the generic builder interface every SDK builder implements. |

Token-style APIs (`next_page_token`, `pageToken`, …) are served by `CursorPaginationStrategy`:
construct it with a `CursorExtractor` and the desired query-param name, e.g.
`CursorPaginationStrategy(extractor, "page_token")`.

## Shrinking with R8 / ProGuard

Every published jar carries its own consumer keep-rules under `META-INF/proguard/`. R8 and the
Android Gradle Plugin apply rules packaged there automatically, so a downstream application that
shrinks its build inherits them with no extra configuration. The rules protect the parts a shrinker
cannot prove reachable on its own: the SPI seams wired at runtime (`IoProvider`, the transport
clients, the serde), the immutable HTTP models that reflective serializers bind by walking
constructors and Kotlin metadata, the `Tristate`, `JsonField`, and `RawJson` types whose adapter
modules branch on their runtime variants, and the `of(String)` factory of every `OpenEnum` subtype,
which the Jackson module invokes reflectively. The test-only `sdk-shrink-test` module runs R8 against
a consumer of the SDK on every build to keep those rules honest.

## Building

```bash
./gradlew build                # build every module
./gradlew test                 # run all tests across modules
./gradlew koverHtmlReport      # aggregate coverage report at build/reports/kover/html/
./gradlew apiCheck             # binary-compatibility check against committed .api snapshots
./gradlew apiDump              # regenerate .api snapshots after intentional API changes
```

Aggregate line coverage sits comfortably above the 80% floor; run `koverHtmlReport` for the current numbers.

### Quality gates

All of these break the build:

- `explicitApi = ExplicitApiMode.Strict` on every Kotlin module: every public declaration states its visibility and return type.
- `allWarningsAsErrors = true` for every Kotlin compile task.
- ktlint and detekt with `ignoreFailures = false`. Detekt is skipped on `sdk-async-virtualthreads` and `sdk-transport-jdkhttp`, whose JDK 21 / JDK 11 toolchains run analysis on a JDK 25 system JVM that detekt 1.23.x cannot parse; both build scripts link the upstream issue and the re-enable conditions. It runs everywhere else, including the JDK 8 transports.
- `kotlinx-binary-compatibility-validator` gates the public API surface against committed `.api` snapshots.
- Aggregate Kover line coverage has an 80% floor.
- The `sdk-shrink-test` R8 guard, wired into `check`, fails the build if the shipped consumer keep-rules stop protecting the toolkit under shrinking. It needs a JDK 11 toolchain and fetches `com.android.tools:r8` from Google's Maven repo.

## Dependencies

| Component | Version | Scope |
|---|---|---|
| Kotlin | 2.3.21 | All modules |
| Gradle | 9.3.1 | Build |
| SLF4J API | 2.0.18 | `sdk-core` (compileOnly) |
| Okio | 3.17.0 | `sdk-io-okio3` |
| kotlinx-coroutines | 1.11.0 | `sdk-async-coroutines` |
| Reactor Core | 3.8.5 | `sdk-async-reactor` |
| Netty Common | 4.2.13.Final | `sdk-async-netty` |
| OkHttp | 5.0.0 | `sdk-transport-okhttp` |
| mockwebserver3 | 5.0.0 | `sdk-transport-okhttp`, `sdk-transport-jdkhttp` (test-only) |
| Jackson | 2.18.2 | `sdk-serde-jackson` |
| Kover | 0.9.8 | Coverage (root project) |

## License

This project is licensed under the [MIT License](LICENSE). Copyright © 2026 dexpace and Omar Aljarrah. Every source file carries an MIT license header.
