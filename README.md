<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/assets/dexpace-wordmark-dark.svg">
    <img alt="dexpace" src="docs/assets/dexpace-wordmark-light.svg" width="320">
  </picture>
</p>

<h1 align="center">Java SDKs Platform</h1>

[![CI](https://github.com/dexpace/java-sdk/actions/workflows/ci.yml/badge.svg)](https://github.com/dexpace/java-sdk/actions/workflows/ci.yml)
[![License](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Kotlin](https://img.shields.io/badge/kotlin-2.4.0-7F52FF.svg?logo=kotlin&logoColor=white)](https://kotlinlang.org)
![JDK](https://img.shields.io/badge/JDK-8%2B-437291.svg?logo=openjdk&logoColor=white)
![Coverage](https://img.shields.io/badge/coverage-%E2%89%A580%25-success.svg)

A toolkit for building HTTP client libraries on the JVM. Dexpace is not an HTTP client: it is the machinery a client is made of. Immutable request and response models, a plugin-based single-engine pipeline runtime (`send` and `sendAsync`), built-in resilience plugins, and seams for transport, I/O, serialization, and async runtimes.

Written in Kotlin, targeting JDK 8 bytecode. `sdk-core` declares only the Kotlin standard library and `org.slf4j:slf4j-api` (2.0+); every other third-party library lives behind an adapter module, so consumers pay only for the runtime they use.

Current version `0.0.1-alpha.1`. The public API is stabilising and breaking changes between alpha releases are expected. External pull requests are welcome.

## Contents

[Quick start](#quick-start) ·
[Installation](#installation) ·
[Design principles](#design-principles) ·
[Modules](#modules) ·
[Documentation](#documentation) ·
[Usage](#usage) ·
[How do I…](#how-do-i) ·
[Pipeline execution model](#pipeline-execution-model) ·
[Package map](#package-map-sdk-core) ·
[Shrinking with R8 / ProGuard](#shrinking-with-r8--proguard) ·
[Building](#building) ·
[Dependencies](#dependencies) ·
[License](#license)

## Quick start

`sdk-core` ships a built-in `IoProvider`, so no I/O adapter module is needed out of the box. Install `sdk-io-okio3` explicitly via `Io.installProvider(OkioIoProvider)` only if you want Okio instead.

```kotlin
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.throwOnError
import org.dexpace.sdk.transport.okhttp.OkHttpTransport

val transport = OkHttpTransport.builder().build()
val pipeline = HttpPipeline.builder(transport)
    .install(Decompression.INSTANCE)   // handles gzip / deflate transparently
    .build()                           // installs Redirect and Retry by default

pipeline.send(Request.get("https://api.example.com/v1/resource")).use { response ->
    response.throwOnError()            // throws HttpException on 4xx / 5xx
    println(response.body.string())
}
```

**Asynchronous call** on the same pipeline (configure an executor once on the builder, or pass one per call):

```kotlin
pipeline.sendAsync(Request.get("https://api.example.com/v1/resource"), RequestOptions.EMPTY, executor)
    .whenComplete { response, error ->
        if (error != null) { /* handle */ }
        else response.use { println(it.body.string()) }
    }
```

Without `HttpPipeline.Builder.scheduler(...)`, a call that waits to retry holds a thread of that executor for the whole wait: up to a minute when a server sends `Retry-After`. Set one if the executor is bounded.

**Minimal bare transport** with no plugins:

```kotlin
val sender = Sender.of(transport)
sender.send(Request.get("https://api.example.com/hello")).use { response ->
    println(response.body.string())
}
```

**Typed round-trip** with `sdk-serde-jackson`:

```kotlin
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.decode
import org.dexpace.sdk.core.serde.typeRef
import org.dexpace.sdk.serde.jackson.JacksonSerde

val serde = JacksonSerde.withDefaults()

val body = RequestBody.encoded(serde, CreateUserRequest(name = "Ada", email = "ada@example.org"), typeRef())
val user = pipeline.send(Request.post("https://api.example.com/v1/users", body))
    .decode(serde, typeRef<User>())    // rejects non-2xx with HttpException and closes the response
println(user)
```

`Retry`, installed by default, sends this `POST` again, up to twice, when an attempt times out, the connection fails, or the answer is 408, 429 or 5xx (except 501 and 505). The server may already have handled the earlier one. The same goes for any request with a replayable body, as in-memory and file bodies are. If a duplicate would do harm, install `Idempotency.builder().build()`, which sends the same `Idempotency-Key` with every attempt of a call. If the API does not honour that header, turn retries off for the call with `RequestOptions.builder().maxRetries(0).build()`.

For a complete, runnable version of this wiring — an optional `OkioIoProvider`, a transport, a serde, and a full pipeline including API key, Basic, Digest, and OAuth 2.0 client credentials auth driven against an embedded HTTPS server — see the `sdk-example` module and run `./gradlew :sdk-example:run`.

## Installation

Published to Maven Central under group `org.dexpace`, version `0.0.1-alpha.1`. Import the `sdk-bom` platform to align every module version without repeating it.

**Gradle (Kotlin DSL):**

```kotlin
repositories {
    mavenCentral()
}

dependencies {
    // Align all org.dexpace modules to one version
    implementation(platform("org.dexpace:sdk-bom:0.0.1-alpha.1"))

    // Core contracts — always required (brings slf4j-api 2.0+ and a built-in IoProvider)
    implementation("org.dexpace:sdk-core")

    // Transport — pick one (or bring your own HttpTransport)
    implementation("org.dexpace:sdk-transport-okhttp")
    // implementation("org.dexpace:sdk-transport-jdkhttp")   // JDK 11+

    // Serialization (optional — skip if you manage raw bytes yourself)
    implementation("org.dexpace:sdk-serde-jackson")

    // Optional: Okio I/O adapter (opt in with Io.installProvider(OkioIoProvider))
    // implementation("org.dexpace:sdk-io-okio3")

    // Runtime SLF4J 2.0 binding (e.g. Logback 1.3+, log4j-slf4j2-impl, or slf4j-nop)
    runtimeOnly("ch.qos.logback:logback-classic:1.5.18")
}
```

**Maven:**

```xml
<dependencyManagement>
  <dependencies>
    <dependency>
      <groupId>org.dexpace</groupId>
      <artifactId>sdk-bom</artifactId>
      <version>0.0.1-alpha.1</version>
      <type>pom</type>
      <scope>import</scope>
    </dependency>
  </dependencies>
</dependencyManagement>

<dependencies>
  <dependency>
    <groupId>org.dexpace</groupId>
    <artifactId>sdk-core</artifactId>
  </dependency>
  <dependency>
    <groupId>org.dexpace</groupId>
    <artifactId>sdk-transport-okhttp</artifactId>
  </dependency>
  <dependency>
    <groupId>org.dexpace</groupId>
    <artifactId>sdk-serde-jackson</artifactId>
  </dependency>
  <!-- Runtime SLF4J 2.0 binding (e.g. logback-classic 1.3+, log4j-slf4j2-impl, or slf4j-nop) -->
  <dependency>
    <groupId>ch.qos.logback</groupId>
    <artifactId>logback-classic</artifactId>
    <version>1.5.18</version>
    <scope>runtime</scope>
  </dependency>
</dependencies>
```

**SLF4J 2.0 requirement.** `sdk-core` declares `org.slf4j:slf4j-api` 2.0+ as an `api` dependency because structured logging (`ClientLogger`) uses SLF4J 2.0's fluent `LoggingEventBuilder` API. Supply an SLF4J 2.0 runtime binding (such as Logback 1.3+, `log4j-slf4j2-impl`, or `slf4j-nop`). Forcing SLF4J 1.7 onto the classpath fails fast with an `IllegalStateException` on first logger use, and in Gradle builds that previously depended on SLF4J 1.7, conflict resolution upgrades `slf4j-api` to 2.0 and silences 1.7 bindings until the binding is upgraded too.

Async runtime adapters (`sdk-async-coroutines`, `sdk-async-reactor`, `sdk-async-netty`) are optional; add only the ones your project uses. For JDK 21+ virtual threads, pass `Executors.newVirtualThreadPerTaskExecutor()` directly to `HttpPipeline.Builder.executor(...)` — no extra module is needed.

## Design principles

- **Immutable models with nested builders.** Plain immutable classes with private constructors, nested `Builder` classes implementing `org.dexpace.sdk.core.SdkBuilder<T>`, `newBuilder()` copies, and Java-friendly factories (`@JvmOverloads`, `@JvmStatic`, `@JvmField` where applicable).
- **One engine, plugin composition.** `HttpPipeline` implements `Sender` and runs both blocking (`send`) and asynchronous (`sendAsync`) calls through one engine. Plugins install hooks, interceptors (with re-callable `Chain.proceed`), and seven runtime-owned slots (`Redirect`, `Retry`, `RateLimit`, `Auth`, `Tracing`, `Logging`, `Decompression`) ordered by `Position` (`CALL` / `ATTEMPT`) and `Order`.
- **Resilience in the box.** `HttpPipeline.builder(transport)` installs `Redirect` and `Retry` by default. `Retry` honours `Retry-After`, backs off exponentially with jitter, and re-sends any request with a replayable body, a `POST` included (see [Quick start](#quick-start)), but a body-less non-idempotent one only when it carries the configured idempotency header. `Redirect` strips `Authorization` on every hop, strips cross-origin secrets against the trusted origin set, follows only `http`/`https`, and rejects HTTPS→HTTP downgrades by default.
- **Scoped authentication.** `Auth` runs `Authenticator` implementations (`ApiKeyAuthenticator`, `HttpBearerAuthenticator` — including `ClientCredentialsGrant` — `HttpBasicAuthenticator`, `HttpDigestAuthenticator`) selected by `SecurityRequirement` only on trusted HTTPS origins (see [Auth](#auth)).
- **Non-blocking body logging.** Under `HttpLogLevel.BODY_AND_HEADERS`, response bodies are observed as the caller reads (opt-in read-ahead only via `Logging.Builder.enableReadAheadPreview(true)`). Replayable request bodies are previewed separately and sent unwrapped; only non-replayable request bodies are teed.
- **Two dependency-free seams.** `IoProvider` abstracts streams (with a built-in JDK implementation in `sdk-core` and explicit override via `Io.installProvider`), and `HttpTransport` / `Sender` abstract transport. `sdk-core` has zero opinion about how bytes reach the wire.

## Modules

Every Gradle module in `settings.gradle.kts`:

| Module | Maven coordinate | Purpose | JVM target |
|---|---|---|---|
| `sdk-bom` | `org.dexpace:sdk-bom` | Maven BOM (`java-platform`) constraining all nine published library modules to one aligned version. | N/A |
| `sdk-core` | `org.dexpace:sdk-core` | Public contracts, single-engine `HttpPipeline`, built-in plugins and events, built-in `IoProvider`. Zero runtime deps beyond the Kotlin stdlib and `slf4j-api` 2.0+. | Java 8 |
| `sdk-io-okio3` | `org.dexpace:sdk-io-okio3` | Optional Okio 3.x implementation of `IoProvider` (`Io.installProvider(OkioIoProvider)`). | Java 8 |
| `sdk-async-coroutines` | `org.dexpace:sdk-async-coroutines` | Kotlin coroutines adapter: `Sender.sendAwait` and `Sender.serverSentEvents` (`Flow`). | Java 8 |
| `sdk-async-reactor` | `org.dexpace:sdk-async-reactor` | Reactor adapter: `Sender.sendMono` and `Sender.serverSentEvents` (`Flux`). | Java 8 |
| `sdk-async-netty` | `org.dexpace:sdk-async-netty` | Netty `io.netty.util.concurrent.Future` adapter: `Sender.sendNettyFuture` with bidirectional cancellation. | Java 8 |
| `sdk-transport-okhttp` | `org.dexpace:sdk-transport-okhttp` | OkHttp 5.x implementation of `HttpTransport`. | Java 8 |
| `sdk-transport-jdkhttp` | `org.dexpace:sdk-transport-jdkhttp` | `java.net.http.HttpClient` (JEP 321) implementation of `HttpTransport` (blocking + non-blocking `executeAsync`). | Java 11 |
| `sdk-serde-jackson` | `org.dexpace:sdk-serde-jackson` | Jackson 2.21 implementation of `Serde` with SDK-correct defaults (`FAIL_ON_UNKNOWN_PROPERTIES=false`, `WRITE_DATES_AS_TIMESTAMPS=false`) + `Tristate<T>`, `OpenEnum`, `JsonField<T>`, and `JsonValue` ser/de. | Java 8 |
| `sdk-plugin-testing` | `org.dexpace:sdk-plugin-testing` | Conformance kit (`HttpTransportContract`, `HttpPluginContract`, `PluginHarness`, `IoProviderContract`, `SerdeContract`). | Java 8 |
| `sdk-instrumentation-otel` | *(unpublished)* | OpenTelemetry `Tracer` bridge (`OpenTelemetryTracer.create(otelTracer)`). | Java 8 |
| `sdk-consumer-test` | *(unpublished)* | Isolated consumer-classpath compile checks verifying every published module's `api` surface. | Java 11 |
| `sdk-benchmarks` | *(unpublished)* | JMH benchmarks and per-call allocation gate (`:sdk-benchmarks:verifyAllocations`). | Java 8 (JDK 21 gate launcher) |
| `sdk-example` | *(unpublished)* | Runnable end-to-end sample (`./gradlew :sdk-example:run`). | Java 8 |
| `sdk-shrink-test` | *(unpublished)* | Test-only R8 shrink-survival guard verifying shipped consumer keep-rules. | Java 11 |

Each published adapter module depends on `sdk-core` and one third-party library. JDK 8 or newer is the baseline, with `sdk-transport-jdkhttp`, `sdk-consumer-test`, and `sdk-shrink-test` targeting Java 11. See [docs/support-matrix.md](docs/support-matrix.md) for supported runtimes and dependency timelines, and [`gradle/libs.versions.toml`](gradle/libs.versions.toml) / [`gradle/wrapper/gradle-wrapper.properties`](gradle/wrapper/gradle-wrapper.properties) for exact pinned versions.

## Documentation

| Document | Description |
|---|---|
| [Architecture overview](docs/architecture.md) | Design, module structure, component responsibilities |
| [HTTP layer](docs/http.md) | Request/response models, headers, media types, exceptions, `HttpTransport` / `Sender` |
| [I/O module](docs/io.md) | I/O contracts, built-in provider, and the `IoProvider` seam |
| [HTTP body logging and concurrency](docs/http-body-logging-and-concurrency.md) | Record-as-read response logging, unwrapped replayable request bodies, concurrency model |
| [Pipeline mechanism](docs/pipelines.md) | Single-engine plugin pipeline, positions, ordering, slots, events |
| [Support matrix](docs/support-matrix.md) | Supported Java/Kotlin runtimes, published modules, and upstream dependency support windows |
| [Release automation](docs/release-automation.md) | Maven Central bundle layout, release gates, and operator checklist |
| [Codegen design docs](docs/codegen/README.md) | Illustrative target shape for generated services (`Sender`, raw/cooked tiers, curated overloads) |
| [Style guides](styleguide/README.md) | Kotlin and Kotlin-on-JVM style guides this codebase follows |

## Usage

### Choosing a transport

Bring your own `HttpTransport` implementation, or use one of the two reference transports that ship with the project.

#### OkHttp: `sdk-transport-okhttp`

```kotlin
// BYO factory: pass your own preconfigured OkHttpClient (never closed by the SDK)
val transport = OkHttpTransport.create(myOkHttpClient)

// OR SDK-managed builder
val transport = OkHttpTransport.builder()
    .connectTimeout(Duration.ofSeconds(5))
    .readTimeout(Duration.ofSeconds(30))
    .build()

// For SSE or long-lived streams, disable the read timeout:
val sseTransport = OkHttpTransport.builder()
    .connectTimeout(Duration.ofSeconds(5))
    .readTimeout(Duration.ZERO)
    .build()
```

Implements `HttpTransport` (`execute(request, call)` and `canSend(url)`). Cancellation registered on `call.onAbort` cancels the underlying `okhttp3.Call`. Redirects are always disabled so the pipeline's `Redirect` plugin owns them. Java 8 bytecode.

#### `java.net.http.HttpClient`: `sdk-transport-jdkhttp` (JDK 11+)

```kotlin
// BYO factory (never closed by the SDK)
val transport = JdkHttpTransport.create(myJdkHttpClient)

// OR SDK-managed builder
val transport = JdkHttpTransport.builder()
    .connectTimeout(Duration.ofSeconds(5))
    .responseTimeout(Duration.ofSeconds(30))   // wait for headers; on JDK 11-15 the upload counts too
    .readTimeout(Duration.ofSeconds(10))       // idle gap between response-body bytes
    .httpVersion(JdkHttpTransport.HttpVersion.HTTP_2)   // default
    .build()

// For SSE or long-lived streams, disable the idle body-read timeout:
val sseTransport = JdkHttpTransport.builder()
    .readTimeout(Duration.ZERO)
    .build()
```

Implements both `execute(request, call)` and non-blocking `executeAsync(request, call)`. `call.onAbort` cancels the underlying exchange natively. `readTimeout` enforces a per-chunk idle gap between response-body bytes (default 10 s; `Duration.ZERO` disables the watchdog timer thread). Java 11 bytecode, so consumers must be on JDK 11 or newer.

Request bodies over 64 KiB, or of unknown length, are streamed rather than buffered, and are sent with `Content-Length` when their length is known. The JDK client can resend a request by itself, re-reading its body — for example, when a BYO client supplies an authenticator, or after an HTTP/2 `GOAWAY` for an unprocessed stream on newer JDKs. A one-shot (non-replayable) body of that size cannot be resent, so supply a replayable body whenever such a resend may happen. On both buffered and streamed paths, a known-length body whose written byte count disagrees with its declared length fails with a non-retryable `TransportException`, and any non-`IOException` thrown by the body's `writeTo` propagates unchanged.

Behind a proxy that needs a login, use the OkHttp transport on JDK 17 and 21: with `builder().proxy(...)` credentials set, the JDK client drops the request's own `Authorization` header there, so `Auth`'s bearer and Basic credentials never reach the server (#562).

### Building a pipeline (sync and async)

`HttpPipeline.builder(transport)` installs `Redirect` and `Retry` by default. Install any additional built-in plugins — `Auth`, `RateLimit`, `Decompression`, `Idempotency`, `UserAgent`, `Logging`, `Tracing`, `Monitor`, `HttpErrorMapping`, `DateHeader` — or your own `HttpPlugin`, hooks, and interceptors:

```kotlin
import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.DateHeader
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression
import org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.RateLimit
import org.dexpace.sdk.core.http.pipeline.plugins.UserAgent
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import java.time.Duration

val monitor = Monitor.create()
val auth = Auth.builder()
    .addAuthenticator(ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-API-Key"), "my-api-key"))
    .defaultSecurity(SecurityRequirement.of("apiKey"))
    .build()

val pipeline = HttpPipeline.builder(transport)
    .install(auth)
    .install(RateLimit.builder().permits(20, Duration.ofSeconds(1)).build())
    .install(Decompression.INSTANCE)
    .install(Idempotency.builder().build())
    .install(UserAgent.builder().addToken("my-sdk/1.0").build())
    .install(DateHeader.INSTANCE)
    .install(Logging.builder().level(HttpLogLevel.HEADERS).build())
    .install(monitor)
    .install(HttpErrorMapping.INSTANCE)   // optional: throw HttpException on final 4xx / 5xx
    .build()

val request = Request.builder()
    .url("https://api.example.com/v1/resource")
    .post(RequestBody.create("""{"key": "value"}""", CommonMediaTypes.APPLICATION_JSON))
    .build()

// Synchronous send
pipeline.send(request).use { response ->
    val bytes = response.body.bytes()
    // process
}

// Asynchronous send on the same pipeline
pipeline.sendAsync(request, RequestOptions.EMPTY, executor).whenComplete { response, error ->
    if (error != null) { /* handle */ }
    else response.use { /* process */ }
}
```

Derive a variant without mutating the base pipeline via `pipeline.newBuilder()` (for example `.remove(Retry.ID)`). Inspect the compiled execution plan with `pipeline.describe()`.

`HttpPipeline` is **not** `Closeable` and never closes the `HttpTransport` you pass in — close transports you own yourself.

### Adapters and virtual threads

#### Kotlin coroutines: `sdk-async-coroutines`

```kotlin
import org.dexpace.sdk.async.coroutines.sendAwait
import org.dexpace.sdk.async.coroutines.serverSentEvents

val response = pipeline.sendAwait(request)   // suspend fun

pipeline.serverSentEvents(sseRequest).collect { event ->
    println(event.data)
}
```

#### Reactor: `sdk-async-reactor`

```kotlin
import org.dexpace.sdk.async.reactor.sendMono
import org.dexpace.sdk.async.reactor.serverSentEvents

pipeline.sendMono(request)
    .doOnNext { response -> response.use { /* process */ } }
    .subscribe()

// Server-Sent Events as a Flux with backpressure:
pipeline.serverSentEvents(sseRequest)
    .doOnNext { event -> println(event.data) }
    .subscribe()
```

#### Netty: `sdk-async-netty`

```kotlin
import org.dexpace.sdk.async.netty.sendNettyFuture

val nettyFuture = pipeline.sendNettyFuture(request, eventLoop, RequestOptions.EMPTY, executor)
nettyFuture.addListener { /* fires on the event-loop thread */ }
```

Netty `EventExecutorGroup` instances are rejected synchronously if passed as the pipeline's blocking call executor (`IllegalStateException`), so blocking transport work cannot starve an event loop.

#### Virtual threads (JDK 21+)

No separate module is required. Pass a virtual-thread executor to `HttpPipeline.Builder.executor(...)`:

```java
try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
    HttpPipeline pipeline = HttpPipeline.builder(transport)
        .executor(vt)
        .build();
    CompletableFuture<Response> future = pipeline.sendAsync(request);
    // ...
}
```

### Body logging

Under `HttpLogLevel.BODY_AND_HEADERS`, `Logging` observes response bodies **as the caller reads** and emits one `http.response.body` event on EOF, read error, or close (`response.body.size`, `response.body.preview`, `response.body.truncated`). It does **not** buffer whole bodies or read ahead unless you explicitly opt in:

```kotlin
val logging = Logging.builder()
    .level(HttpLogLevel.BODY_AND_HEADERS)
    .bodyPreviewMaxBytes(8 * 1024)
    .enableReadAheadPreview(true)   // optional; default false. Runs only for known-length non-SSE bodies <= bodyPreviewMaxBytes
    .build()
```

On the request side, replayable bodies (including `FileRequestBody`) are previewed via a separate bounded read/write and sent **unwrapped**; only non-replayable request bodies are teed during write. See [docs/http-body-logging-and-concurrency.md](docs/http-body-logging-and-concurrency.md).

Every log record carries a one-line message with the method, the redacted URL and, on the response, the status and duration. Headers and body previews are SLF4J key-value pairs, which a text layout leaves out unless it asks for them: use `%kvp` in a Logback pattern, or a JSON encoder that writes key-value pairs.

### Auth

Wire authenticators through the `Auth` plugin and select them with `SecurityRequirement`:

- `ApiKeyAuthenticator.header(...)`, `.query(...)`, `.cookie(...)`
- `HttpBearerAuthenticator(scheme, credential, refreshAhead)` (supports `onChallenge` replay on `401`) — pair with `ClientCredentialsGrant` for OAuth 2.0 client credentials token fetching
- `HttpBasicAuthenticator(scheme, username, password)`
- `HttpDigestAuthenticator(scheme, username, password)` (RFC 7616 challenge-response with nonce caching and replay on `401`)

An authenticator runs only for a call whose security requirement names its scheme: the call's `RequestOptions.security`, else `Auth.Builder.defaultSecurity`. A call with neither is anonymous and sends no credential (AUTH-4), so set `defaultSecurity` when every call should authenticate.

`Auth` attaches credentials only to trusted origins: requests to untrusted origins skip authenticators and have registered secret headers/query parameters stripped, and a request to a trusted origin over plain `http` that an authenticator would apply to fails with an `IllegalStateException` rather than send credentials in clear text (AUTH-28).

### Metrics and observability

#### OpenTelemetry tracing (`sdk-instrumentation-otel`)

Install the `Tracing` plugin with an OpenTelemetry `Tracer` adapted via `OpenTelemetryTracer.create(...)`:

```kotlin
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.instrumentation.otel.OpenTelemetryTracer

val tracing = Tracing.create(OpenTelemetryTracer.create(openTelemetry.getTracer("my-sdk")))
```

This opens one `INTERNAL` call span per call and one `CLIENT` child span per transport attempt. The call span starts on the thread that calls `send` or `sendAsync`, so your span current there is its parent. Other thread-bound context, such as baggage, crosses to the executor's threads with `HttpPipeline.Builder.addContextPropagator(...)`. An `AsyncPaginator` sends its pages from the executor, so its spans need such a propagator too: one that captures OpenTelemetry's `Context.current()`.

#### OpenTelemetry metrics recipe (`Monitor` + `CoreEvents`)

`sdk-core` ships no counter or histogram instrument of its own. Subscribe a `Monitor` plugin to `CoreEvents.CALL_FINISHED` to feed an OpenTelemetry `Meter` directly (verified by `sdk-instrumentation-otel`'s `MonitorRecipeTest`):

```kotlin
private const val HTTP_ERROR_STATUS: Int = 400
private const val NANOS_PER_SECOND: Double = 1_000_000_000.0

private fun registerHttpMetrics(
    monitor: Monitor,
    meter: Meter,
): Subscription {
    val duration =
        meter.histogramBuilder("http.client.request.duration")
            .setDescription("Duration of HTTP client requests.")
            .setUnit("s")
            .build()
    val requests =
        meter.counterBuilder("http.client.request.count")
            .setDescription("Total number of HTTP client requests.")
            .setUnit("{request}")
            .build()
    return monitor.subscribe(CoreEvents.CALL_FINISHED) { event, _ ->
        val attrs = Attributes.builder().put("http.request.method", event.method.name)
        val parsed =
            try {
                URL(event.url)
            } catch (_: MalformedURLException) {
                null
            }
        if (parsed != null) {
            val host = parsed.host.removeSurrounding("[", "]")
            if (host.isNotEmpty()) {
                attrs.put("server.address", host)
            }
            val port = if (parsed.port != -1) parsed.port else parsed.defaultPort
            if (port > 0) {
                attrs.put("server.port", port.toLong())
            }
        }
        val status = event.status
        if (status != null) {
            attrs.put("http.response.status_code", status.toLong())
        }
        val errorType = event.errorType ?: status?.takeIf { it >= HTTP_ERROR_STATUS }?.toString()
        if (errorType != null) {
            attrs.put("error.type", errorType)
        }
        val built = attrs.build()
        duration.record(event.durationNanos / NANOS_PER_SECOND, built)
        requests.add(1L, built)
    }
}
```

Install the `monitor` into `HttpPipeline.builder(transport).install(monitor)` and close the returned `Subscription` when tearing down.

## How do I…

### Throw typed exceptions on 4xx / 5xx

Install `HttpErrorMapping.INSTANCE` on the pipeline builder — it maps the final 4xx / 5xx response to a typed `HttpException` subclass (`ClientErrorException`, `ServerErrorException`, `BadRequestException`, `TooManyRequestsException`, etc.) at `Position.CALL`, after `Redirect` and `Retry` have run; 1xx / 2xx / unfollowed 3xx pass through unchanged:

```kotlin
val pipeline = HttpPipeline.builder(transport)
    .install(HttpErrorMapping.INSTANCE)
    .build()
```

Or call `response.throwOnError()` at the call site (see [Quick start](#quick-start)). Every call failure surfaces as an unchecked `SdkException` under `org.dexpace.sdk.core.errors`: whole-call deadline expirations raise `CallTimeoutException`, cancellation and thread interrupts raise `CallCancelledException`, and transport failures or exhausted per-attempt timeouts raise `TransportException`.

### Override timeouts and retries for a single request

`timeout` bounds the **whole call** (all attempts, waits, and redirect hops combined; exceeding it throws `CallTimeoutException`). `attemptTimeout` bounds each **individual attempt** (exceeding it while call time remains is retried, and if retries are exhausted surfaces as `TransportException`). Both — and `maxRetries` — can also be read from a `Configuration` instance:

```kotlin
val opts = RequestOptions.builder()
    .timeout(Duration.ofSeconds(60))
    .attemptTimeout(Duration.ofSeconds(15))
    .maxRetries(0)   // disable retry for this call
    .operationName("exportReport")
    .build()

// Or read from a Configuration (keeping the previous value if unset):
val config = Configuration.builder().build()
val fromConfig = RequestOptions.builder()
    .timeoutFrom(config, "MY_SDK_CALL_TIMEOUT")
    .attemptTimeoutFrom(config, "MY_SDK_ATTEMPT_TIMEOUT")
    .maxRetriesFrom(config, "MY_SDK_MAX_RETRIES")
    .build()

pipeline.send(Request.get("https://api.example.com/slow"), opts).use { response ->
    // ...
}
```

Either one takes the place of the transport's own limit on the wait for an answer, shorter or longer, whether you pass it per call or set it in the pipeline's `defaults`. A call with neither gets the transport's limit: the `readTimeout` of `OkHttpTransport.builder()` (10 s by default) or the `responseTimeout` of `JdkHttpTransport.builder()` (30 s by default). The transport's other limits still apply: its connect timeout, its `readTimeout` between the bytes of the response body and, on OkHttp, that same `readTimeout` while connecting through a proxy or over TLS, its `writeTimeout` while the request is sent (10 s by default) and a `callTimeout` you set. With `timeout` alone, one slow attempt may use all of it and leave no time for a retry; set `attemptTimeout` too if you want one.

### Page through a cursor-based resource

`Paginator` and `AsyncPaginator` take any `Sender` — pass your `HttpPipeline` directly so every page request runs through the same plugins:

```kotlin
data class ItemsPage(val items: List<String>, val nextToken: String?)

val strategy = CursorPaginationStrategy(
    extractor = { response ->
        // A response body can be read once, so decode the items and the cursor together.
        val page = response.decode(serde, typeRef<ItemsPage>())
        CursorResult(page.items, page.nextToken)
    },
    cursorParam = "page_token",
)

val paginator = Paginator(
    sender = pipeline,
    initialRequest = Request.get("https://api.example.com/items"),
    strategy = strategy,
)

// Iterate items directly (Paginator implements Iterable<T>)
paginator.forEach { item -> println(item) }

// Or iterate whole pages (each Page is a plain detached value — no closing needed)
for (page in paginator.pages()) {
    println("Page status ${page.status.code}: ${page.items.size} items")
}

// Async variant (with optional Executor):
val asyncPaginator = AsyncPaginator(
    sender = pipeline,
    initialRequest = Request.get("https://api.example.com/items"),
    strategy = strategy,
    executor = executor,
)
asyncPaginator.collectAllAsync().thenAccept { items -> println(items) }
```

### Send a JSON body

```kotlin
// RequestBody.encoded defaults the Content-Type to the serde's media type (application/json).
val body = RequestBody.encoded(serde, myPayload, typeRef())

val request = Request.builder()
    .url("https://api.example.com/v1/resource")
    .post(body)
    .addHeader(HttpHeaderName.ACCEPT, CommonMediaTypes.APPLICATION_JSON)
    .build()
```

### Find response bodies that are never closed

An unclosed response body holds its pooled connection until something breaks. Turn on the opt-in leak detector via environment variable or JVM system property (there is no global `Configuration` slot):

```bash
export DEXPACE_LEAK_DETECTION=true
export DEXPACE_LEAK_DETECTION_CAPTURE_STACK=true   # optional: record where each leaked body was created
# or as JVM system properties:
java -Ddexpace.leak.detection=true -Ddexpace.leak.detection.capture.stack=true ...
```

When a response body built by `ResponseBody.create` (as both bundled transports do) or an `EventStream` is garbage-collected without being closed, the SDK logs one `WARN` with event `resource.leak` and a `resource` field naming the type, through the SLF4J logger `org.dexpace.sdk.core.instrumentation.LeakDetector` (a literal name that survives R8/ProGuard shrinking). With stack capture on, the creation stack is attached as the cause. The detector only logs: it never closes anything.

- **Read once.** Both keys are read once from the process environment and system properties when the process creates its first response body or SSE stream. Set them before then. If reading them fails for any reason, detection stays off and the body is created as usual.
- **Cost.** With detection off, a body pays a single static read. With it on, each body or stream registers a phantom reference drained by a single daemon thread (`dexpace-leak-detector`). If that thread cannot be started (for example `OutOfMemoryError: unable to create native thread`), detection turns itself off and logs one `WARN` with event `resource.leak.reaper_failed`. The thread is never stopped, so in containers that hot-redeploy applications bundling `sdk-core`, enable detection in development or staging.
- **Silence is not proof.** A report requires GC to find the body unreachable, which can happen late or never on a quiet heap. Custom `ResponseBody` subclasses are not tracked.
- **Close the body or its response, not just the source.** Close the `ResponseBody` or its `Response`, not just the `BufferedSource` it returned; a body whose source alone was closed is still reported.
- **Close the stream, not just the response.** An `EventStream` is tracked independently: dropping an unclosed stream reports both the stream and the response body it owns, and dropping one even after closing the response it wraps still reports the stream. Closing the stream closes the response.

## Pipeline execution model

Every call flows through a fixed runtime shape built around two user-extensible positions (`Position.CALL` and `Position.ATTEMPT`) and seven runtime-owned slots:

```
CALL handlers / interceptors  →  Redirect slot  →  Retry slot  →  RateLimit slot  →
ATTEMPT handlers / interceptors  →  Auth slot  →  Secret check  →
Tracing slot  →  Logging slot  →  Decompression slot  →  HttpTransport.execute / executeAsync
```

- `Position.CALL` runs once per call, outside `Redirect`, `Retry`, and `RateLimit` (where `HttpErrorMapping` inspects only the final response).
- `Position.ATTEMPT` runs once per transport attempt, inside `Redirect`, `Retry`, and `RateLimit` and outside `Auth`, `Tracing`, `Logging`, and `Decompression`.
- Ordering within each position is declared with `Order.before(...)` / `Order.after(...)` and resolved topologically in `HttpPipeline.Builder.build()`.
- Call `pipeline.describe()` for a deterministic dump of the compiled plan, plugin order, slots, trusted origins, and registered secret names.

See [docs/pipelines.md](docs/pipelines.md) for the plugin-author guide.

## Package map (`sdk-core`)

| Package | Highlights |
|---|---|
| `org.dexpace.sdk.core` | `SdkBuilder<T>` (implemented by all SDK builders), `InternalDexpaceApi`. |
| `errors` | Caller exception hierarchy rooted at `SdkException`: `TransportException`, `CallTimeoutException`, `CallCancelledException`, `ErrorResponse`, `HttpException` (`ClientErrorException`, `ServerErrorException`, `BadRequestException`, `TooManyRequestsException`, `ServiceUnavailableException`, …). |
| `client` | `HttpTransport`, `Sender`, `Call`, `TimedCondition`, `TransportFailures`, `ProxyOptions`, and SPI-level exceptions `NetworkException`, `DeadlineExceededException`, `RetryClassifiable`. |
| `config` | `Configuration` (layered override → env → system-property lookup; `HTTP_PROXY`, `HTTPS_PROXY`, `NO_PROXY`, `DEXPACE_LEAK_DETECTION`, `DEXPACE_LEAK_DETECTION_CAPTURE_STACK`), `Clock`. |
| `http.request` | `Request`, `RequestBody`, `FileRequestBody`, `MultipartBody`, `RequestOptions`, `RequestExtensions` (`withQueryParameter`), `AttributeKey`, `Method`. |
| `http.response` | `Response`, `ResponseBody`, `Status` (total, with `isSuccessful`/`isError`), `ResponseHandler<T>` (`decoding`, `string`, `discarding`), `ParsedResponse<T>`, `PeekedResponse`, `ResponseExtensions` (`throwOnError`, `decode`, `buffer`, `peek`). |
| `http.common` | `Headers`, `HttpHeaderName` (interned), `QueryParams` (RFC 3986, insertion-ordered), `MediaType`, `CommonMediaTypes`, `Protocol`, `HttpRange`, `ETag`, `RequestConditions`, `BodyTooLargeException`. |
| `http.pipeline` | `HttpPipeline`, `HttpPlugin`, `Chain`, `Interceptor`, `RequestHook`, `ResponseHook`, `FailureHook`, `Position`, `Order`. |
| `http.pipeline.plugins` | `Redirect`, `Retry`, `RateLimit`, `RateLimitedException`, `Auth`, `Tracing`, `Logging`, `Decompression`, `Monitor`, `HttpErrorMapping`, `Idempotency`, `UserAgent`, `DateHeader`, `HttpLogLevel`, `Subscription`, `EventHandler`, and supporting policy interfaces. |
| `http.pipeline.events` | `CoreEvents`, `EventDefinition`, `EventSink`, and typed event payloads (`CallStarted`, `CallFinished`, `AttemptStarted`, `AttemptFinished`, `RetryScheduled`, `RateLimitWait`, `RedirectFollowed`, `AuthChallenged`, `CredentialRefreshed`, `SecretStripped`, `CallDeadlineExceeded`, `CallCancelled`). |
| `http.sse` | `ServerSentEventReader` (WHATWG spec), `ServerSentEvent`, `ServerSentEvents` (`events`), `EventStream`, `IncompleteEvent`, `SseMapper`. |
| `auth` | `Authenticator`, `ApiKeyAuthenticator`, `HttpBearerAuthenticator`, `HttpBasicAuthenticator`, `HttpDigestAuthenticator`, `ClientCredentialsGrant`, `ClientAuthentication`, `TokenCredential`, `TokenRequest`, `BearerToken`, `SecurityRequirement`, `AuthChallengeParser`, `AuthChallenge`. |
| `pagination` | `Page<T>`, `Paginator<T, P>`, `AsyncPaginator<T, P>`, `PaginationStrategy<P>`, `CursorPaginationStrategy`, `CursorExtractor`, `CursorResult`, `PageNumberPaginationStrategy`, `LinkHeaderPaginationStrategy`, `ItemsExtractor`. |
| `operation` | `OperationRequest`, `OperationRequestAssembler` — projects typed inputs (path / query / header / body) into a `Request` via `toRequest(baseUrl, serde)`. |
| `serde` | `Serde`, `Serdes`, `TypeRef`, `typeRef()`, `Tristate<T>`, `OpenEnum<K, V>`, `JsonField<T>`, `JsonValue`, `SerdeException`, `SerializationException`, `DeserializationException`. |
| `io` | `Source`, `Sink`, `Buffer`, `BufferedSource`, `BufferedSink`, `IoProvider`, `Io`, `ProgressListener`, `TransferProgress`. |
| `instrumentation` | `ClientLogger`, `LoggingEvent`, `LogLevel`, `DroppedHeaderLogging`, `UrlRedactor`, `Tracer` / `NoopTracer`, `Span` / `NoopSpan`, `ContextPropagator`, `CapturedContext`. |
| `internal` | Helpers shared by the SDK's own modules, `public` only for that and marked `@InternalDexpaceApi` (`OutboundHeaderPolicy`, `ResponseAssembly`, `Futures`, `UrlSyntax`, …): excluded from the binary-compatibility snapshot and changed or removed without notice. |

## Shrinking with R8 / ProGuard

Published jars that rely on reflection or runtime-wired SPI seams — `sdk-core`, `sdk-io-okio3`, `sdk-transport-okhttp`, `sdk-transport-jdkhttp`, and `sdk-serde-jackson` — carry consumer keep-rules under `META-INF/proguard/*.pro` (the async adapter jars — `sdk-async-coroutines`, `sdk-async-reactor`, and `sdk-async-netty` — need none). R8 and the Android Gradle Plugin apply rules packaged there automatically, so a downstream application that shrinks its build inherits them with no extra configuration. The rules protect the parts a shrinker cannot prove reachable on its own: the SPI seams wired at runtime (`IoProvider`, the transports, the serde), captured `TypeRef` subclasses (preserving the JVM `Signature` attribute on `genericSuperclass`), the immutable HTTP models that reflective serializers bind by walking constructors and Kotlin metadata, the `Tristate`, `JsonField`, and `JsonValue` types whose adapter modules branch on their runtime variants, and the `of(String)` factory of every `OpenEnum` subtype, which the Jackson module invokes reflectively. The test-only `sdk-shrink-test` module runs R8 against a consumer of the SDK on every build to keep those rules honest.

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
- ktlint and detekt with `ignoreFailures = false`. Detekt is skipped on `sdk-transport-jdkhttp`, `sdk-consumer-test`, and `sdk-shrink-test`, whose JDK 11 toolchains run analysis on a JDK 25+ system JVM that detekt 1.23.x cannot parse (each build script links the upstream issue and the re-enable conditions); `:sdk-benchmarks:detekt` reports `NO-SOURCE` by design because `sdk-benchmarks` has only a `src/jmh` source set (which ktlint still checks).
- `verifyKotlinConventions` (wired into `check` on every Kotlin module) forbids `::addSuppressed` in main sources and requires `@JvmSynthetic` on Java-callable `internal` declarations in published Kotlin modules.
- `kotlinx-binary-compatibility-validator` gates the public API surface against committed `.api` snapshots.
- `:sdk-consumer-test:check` compiles one isolated source set per published library module with that module as its sole dependency so missing `api(...)` declarations fail the build.
- Aggregate Kover line coverage has an 80% floor.
- `:sdk-shrink-test:r8Run` (wired into `check`) fails the build if shipped consumer keep-rules stop protecting the toolkit under shrinking. It needs a JDK 11 toolchain and fetches `com.android.tools:r8` from Google's Maven repo.
- `:sdk-benchmarks:verifyAllocations` (wired into `check`) enforces per-call allocation budgets on a JDK 21 toolchain.

## Dependencies

Supported runtime baselines, published module dependency scopes, and upstream support timelines are maintained in [docs/support-matrix.md](docs/support-matrix.md). Exact pinned dependency and plugin versions live in [`gradle/libs.versions.toml`](gradle/libs.versions.toml), and the Gradle wrapper version lives in [`gradle/wrapper/gradle-wrapper.properties`](gradle/wrapper/gradle-wrapper.properties).

## License

This project is licensed under the [MIT License](LICENSE). Copyright © 2026 dexpace and Omar Aljarrah. Every source file carries an MIT license header.
