# HTTP Layer

This document covers the design and API of the SDK's HTTP abstractions — requests, responses,
headers, media types, protocols, the typed exception hierarchy, the transport SPI
(`HttpTransport`), and the caller-facing `Sender` seam.

## Table of Contents

- [Overview](#overview)
- [Request](#request)
    - [Request Model](#request-model)
    - [RequestBody](#requestbody)
    - [Method](#method)
- [Response](#response)
    - [Response Model](#response-model)
    - [ResponseBody](#responsebody)
    - [Status](#status)
- [Exceptions](#exceptions)
    - [HttpException Hierarchy](#httpexception-hierarchy)
    - [NetworkException](#networkexception)
    - [DeadlineExceededException](#deadlineexceededexception)
    - [HttpExceptionFactory](#httpexceptionfactory)
- [Common Types](#common-types)
    - [Headers](#headers)
    - [QueryParams](#queryparams)
    - [MediaType](#mediatype)
    - [CommonMediaTypes](#commonmediatypes)
    - [Protocol](#protocol)
- [HttpTransport Interface](#httptransport-interface)
- [Operation Input Projection](#operation-input-projection)
- [Design Decisions](#design-decisions)
    - [Bodies Over the SDK's I/O Abstraction](#bodies-over-the-sdks-io-abstraction)
    - [Immutable Models With Builders](#immutable-models-with-builders)
    - [Single-Use vs Replayable Bodies](#single-use-vs-replayable-bodies)
    - [JDK 8 Compatibility](#jdk-8-compatibility)
    - [Request URL Model](#request-url-model)
- [Usage Examples](#usage-examples)
- [File Index](#file-index)

---

## Overview

The HTTP layer provides a complete, transport-agnostic abstraction for HTTP requests
and responses, targeting **JDK 8+**.

Bodies are read and written through the SDK's own Okio-inspired I/O abstraction: a
`RequestBody` writes to a `BufferedSink` and a `ResponseBody` exposes a `BufferedSource`.
Those interfaces live in `sdk-core` with zero runtime dependencies; the concrete
implementation is supplied by an `IoProvider` (the only adapter today is Okio 3.x in
`sdk-io-okio3`). See [I/O Module](io.md) for the seam itself.

The layer is split into the following sub-packages:

| Package                   | Contents                                                                              |
|---------------------------|---------------------------------------------------------------------------------------|
| `http.request`            | `Request`, `RequestBody`, `FileRequestBody`, `MultipartBody`, `RequestOptions`, `AttributeKey`, `Method` |
| `http.response`           | `Response`, `ResponseBody`, `Status`, `ResponseHandler`, `ParsedResponse`, `PeekedResponse`, `ResponseExtensions` |
| `http.response.exception` | `HttpException` + concrete subclasses, `NetworkException`, `DeadlineExceededException`, `HttpExceptionFactory`, `RetryClassifiable` |
| `http.common`             | `Headers`, `HttpHeaderName`, `QueryParams`, `MediaType`, `CommonMediaTypes`, `Protocol`, `HttpRange`, `ETag`, `RequestConditions` |

The transport SPI (`HttpTransport`), the per-call handle (`Call`), failure classification
(`TransportFailures`), proxy settings (`ProxyOptions`), and the caller-facing send seam (`Sender`)
live one level up, in the `client` package.

Most model classes follow the same pattern: **immutable data classes with nested `Builder` APIs**
and full Java interop via `@JvmStatic`, `@JvmOverloads`, and the root-package
`org.dexpace.sdk.core.SdkBuilder<T>` interface.

---

## Request

### Request Model

`Request` is an immutable data class representing an HTTP request:

```kotlin
@ConsistentCopyVisibility
data class Request private constructor(
    val method: Method,
    val url: URL,
    val headers: Headers,
    val body: RequestBody?
)
```

**Construction** via builder:

```kotlin
val request = Request.builder()
    .method(Method.POST)
    .url("https://api.example.com/v1/users")
    .addHeader("Accept", "application/json")
    .body(RequestBody.create(payload, MediaType.parse("application/json")))
    .build()
```

**Modification** via `newBuilder()`:

```kotlin
val retryRequest = request.newBuilder()
    .addHeader("X-Retry-Count", "1")
    .build()
```

The private constructor forces all construction through the builder, ensuring validation
runs on every instance. `@ConsistentCopyVisibility` prevents the Kotlin `copy()` method
from bypassing the private constructor.

### RequestBody

`RequestBody` is an abstract class that encapsulates HTTP request content:

```kotlin
abstract class RequestBody {
    abstract fun mediaType(): MediaType?
    open fun contentLength(): Long = -1
    abstract fun writeTo(sink: BufferedSink)
    open fun isReplayable(): Boolean = false
    open fun toReplayable(provider: IoProvider = Io.provider): RequestBody
}
```

The body produces bytes on demand: the transport drives the write by calling `writeTo(sink)`.
`isReplayable()` reports whether the body can be written more than once and produce the same
bytes — retry, redirect, and auth-replay logic query it before deciding whether a request is safe
to re-send (the runtime never buffers a single-use body automatically; call `toReplayable()` up
front if retries are needed). `toReplayable()` returns a replayable equivalent, draining a
single-use body into an in-memory `Buffer` when needed.

**Factory methods:**

| Factory                                       | Replayable      | Backing                                  | `contentLength()` |
|-----------------------------------------------|-----------------|------------------------------------------|-------------------|
| `create(source, mediaType?, contentLength?)`  | No (single-use) | `BufferedSource`, drained + closed once  | Explicit or -1    |
| `create(buffer, mediaType?, contentLength?)`  | Yes             | in-memory `Buffer`, read via `peek()`    | `buffer.size`     |
| `create(bytes, mediaType?)`                   | Yes             | `ByteArray` written directly             | `bytes.size`      |
| `create(content, mediaType?, charset?)`       | Yes             | String encoded to `ByteArray`            | Computed          |
| `create(input, length, mediaType?)`           | Conditional     | `InputStream`; replayable iff `mark/reset` is supported and `length` fits the readLimit | `length` |
| `create(file, mediaType?, offset?, length?)` | Yes             | `FileRequestBody`, read from disk on each write | `length` or file size |
| `create(formData, charset?)`                  | Yes             | URL-encoded map to `ByteArray`           | Computed          |

The `InputStream`-based copy uses a manual 8 KiB scratch loop rather than
`InputStream.transferTo()` because `transferTo` is Java 9+ and the SDK targets JDK 8.

**Thread safety**: Instances are not required to be thread-safe; concurrent `writeTo` on the
same instance is undefined. The stream-backed bodies use atomic consume-guards so a second
`writeTo` on a single-use body fails loudly (`IllegalStateException`) rather than silently
emitting zero bytes.

**Logging**: Under `HttpLogLevel.BODY_AND_HEADERS`, the `Logging` plugin previews replayable
bodies separately and sends them unwrapped (`BODY-41`); only non-replayable bodies are wrapped
in the internal `ObservedRequestBody` tee wrapper (`BODY-17`). See
[HTTP Body Logging](http-body-logging-and-concurrency.md).

### Method

`Method` is an enum of standard HTTP methods:

```
GET, POST, PUT, DELETE, PATCH, HEAD, OPTIONS, TRACE, CONNECT
```

Each entry stores the canonical method token in its `token` property and returns it from
`toString()`.

---

## Response

### Response Model

`Response` is an immutable data class implementing `Closeable`:

```kotlin
@ConsistentCopyVisibility
data class Response private constructor(
    val request: Request,
    val protocol: Protocol,
    val status: Status,
    val reasonPhrase: String?,
    val headers: Headers,
    val body: ResponseBody?
) : Closeable
```

**Key properties:**

| Property       | Type            | Description                                    |
|----------------|-----------------|------------------------------------------------|
| `request`      | `Request`       | The originating request                        |
| `protocol`     | `Protocol`      | HTTP protocol version (HTTP/1.1, HTTP/2, etc.) |
| `status`       | `Status`        | HTTP status code                               |
| `reasonPhrase` | `String?`       | Reason phrase (may be null for HTTP/2)         |
| `headers`      | `Headers`       | Response headers                               |
| `body`         | `ResponseBody?` | Response body (null for 204, HEAD, etc.)       |

`Response` exposes convenience boolean properties delegating to `status`: `isInformational`,
`isSuccessful` (`status.isSuccessful`, 200..299), `isRedirect`, `isClientError`, `isServerError`,
and `isError` (`status.isError`, 400..599).

**Closing**: `response.close()` closes the body, releasing the underlying connection.
Always use `response.use { }` or try-with-resources:

```kotlin
val text = response.use { it.body?.source()?.use(BufferedSource::readUtf8) }
```

### ResponseBody

`ResponseBody` is an abstract `Closeable` that exposes a `BufferedSource`:

```kotlin
abstract class ResponseBody : Closeable {
    abstract fun mediaType(): MediaType?
    abstract fun contentLength(): Long
    abstract fun source(): BufferedSource
    abstract override fun close()
}
```

**Single-use contract**: `source()` returns the same `BufferedSource` instance on every
call. Once those bytes are read, they are gone. The body **must be closed** after use to
release the connection — even when the body is never read — so prefer `use {}` or
try-with-resources.

**Factory method:**

```kotlin
ResponseBody.create(source, mediaType?, contentLength?)
```

Wraps an existing `BufferedSource` in a single-use body. Intended for transport adapters
and test code that already hold a source.

**Repeatable reads and previews**: Use `response.buffer(maxBytes)` for a bounded, replayable
in-memory copy, or `response.peek(maxBytes)` for an opt-in prefix preview ahead of the live
tail. Under `HttpLogLevel.BODY_AND_HEADERS`, the `Logging` plugin wraps response bodies in the
internal `ObservedResponseBody` to record previews as the caller reads (`BODY-38`). See
[HTTP Body Logging](http-body-logging-and-concurrency.md).

### Status

`Status` is a **total** type for HTTP status codes — a small class (not an enum) carrying a
numeric `code` and an optional `name`:

```kotlin
class Status private constructor(
    val code: Int,
    val name: String?
) {
    val isSuccessful: Boolean get() = code in 200..299
}
```

Canonical codes recognized by the SDK are exposed as named constants in the companion
object, each carrying a human-readable `name`:

| Range   | Category      | Examples                                                        |
|---------|---------------|-----------------------------------------------------------------|
| 100-199 | Informational | `CONTINUE`, `SWITCHING_PROTOCOLS`                               |
| 200-299 | Successful    | `OK`, `CREATED`, `NO_CONTENT`                                   |
| 300-399 | Redirection   | `MOVED_PERMANENTLY`, `TEMPORARY_REDIRECT`                       |
| 400-499 | Client Error  | `BAD_REQUEST`, `UNAUTHORIZED`, `NOT_FOUND`, `TOO_MANY_REQUESTS` |
| 500-599 | Server Error  | `INTERNAL_SERVER_ERROR`, `BAD_GATEWAY`, `SERVICE_UNAVAILABLE`   |

Plus the non-standard `THIS_IS_FINE` (218). `Status.CANONICAL` is the full list of
recognized constants in declaration order. Two `Status` values are equal when their codes
are equal, so `Status.fromCode(200) == Status.OK`.

**Lookup by code:**

```kotlin
val known   = Status.fromCode(404)  // Status.NOT_FOUND
val vendor  = Status.fromCode(530)  // Status(code = 530, name = null)
```

`fromCode` is **total**: it never throws. A recognized code returns its canonical constant;
any other code returns a `Status` carrying that `code` with a `null` `name`, so
transports can faithfully surface vendor-specific codes (nginx 499, Cloudflare 520–526/530)
instead of losing the wire value. Use `fromCodeOrNull` when you specifically want to branch
on whether a code is one the SDK recognizes.

---

## Exceptions

The SDK ships a typed exception hierarchy under `org.dexpace.sdk.core.http.response.exception`.
The shape mirrors `gax`'s `ApiException` taxonomy translated to HTTP terms: one base class plus
one concrete subclass per canonical status code. The base class derives its retryable flag
from a single source of truth and exposes it through the `RetryClassifiable` interface, so a downstream
retry policy can read `(t as? RetryClassifiable)?.isRetryable` instead of maintaining a parallel
predicate map or matching concrete exception types.

### HttpException Hierarchy

`HttpException` is the abstract base for every exception that carries a parsed HTTP response.
It extends `RuntimeException` — not `IOException` — because by the time you have one, a
response was received and parsed; the failure is at the protocol level, not at the I/O level.

```kotlin
abstract class HttpException(
    val status: Status,
    val headers: Headers,
    val body: ResponseBody?,         // lazy — NOT eagerly buffered
    message: String? = null,
    cause: Throwable? = null,
    val payload: Any? = null,        // slot for a deserialized error payload (generated layer)
) : RuntimeException(message, cause), RetryClassifiable {
    override val isRetryable: Boolean = RetryClassifier.isRetryable(status.code)
    fun peekBody(maxBytes: Int = DEFAULT_SNAPSHOT_BYTES): ByteArray?
}
```

`isRetryable` is a `val` **derived** at construction from `RetryClassifier.isRetryable(status.code)`,
not hardcoded per subclass and not a constructor parameter. This guarantees the baked flag
can never disagree with the live retry policy: 408 / 429 and the 5xx range except 501 and 505
are retryable, everything else is not. It satisfies the `RetryClassifiable` interface (shared with
`NetworkException`), which is what the `Retry` plugin keys off.

`payload` is a slot for a deserialized error payload, left `null` here — `sdk-core` does not
parse bodies. The generated service layer populates it on a per-operation typed subclass.

`peekBody()` returns a non-consuming preview of the body bytes — it reads from a fresh
`source().peek()` view so the primary read path is undisturbed — capped at `maxBytes`
(default 4096) so a misbehaving server cannot OOM the logger. Returns `null` when the
response had no body.

**Concrete subclasses** (one per canonical status):

| Status | Subclass | Retryable |
|--------|----------|:---------:|
| 400 | `BadRequestException` | no |
| 401 | `UnauthorizedException` | no |
| 403 | `ForbiddenException` | no |
| 404 | `NotFoundException` | no |
| 405 | `MethodNotAllowedException` | no |
| 408 | `RequestTimeoutException` | **yes** |
| 409 | `ConflictException` | no |
| 410 | `GoneException` | no |
| 413 | `PayloadTooLargeException` | no |
| 415 | `UnsupportedMediaTypeException` | no |
| 422 | `UnprocessableEntityException` | no |
| 429 | `TooManyRequestsException` | **yes** |
| 500 | `InternalServerErrorException` | **yes** |
| 502 | `BadGatewayException` | **yes** |
| 503 | `ServiceUnavailableException` | **yes** |
| 504 | `GatewayTimeoutException` | **yes** |
| other 4xx | `ClientErrorException` (fallback) | no |
| other 5xx | `ServerErrorException` (fallback) | per code — 501/505 are **not** retryable |

Each subclass takes the `Response` and pulls `status`, `headers`, and `body` from it. All
subclasses are `open` so service-client codegen can derive a per-operation typed subclass
that stamps a deserialized error payload (Expedia-style `{Op}{StatusCode}Exception`) without
modifying this module.

### NetworkException

`NetworkException` covers transport-level failures — connection refused, DNS lookup failure,
TLS handshake failure, socket read timeout, peer reset — i.e. anything that prevents a full
response from reaching the SDK in the first place. It is a sibling of `HttpException`, not a
subclass: it extends `java.io.IOException` so existing `catch (IOException)` call sites keep
working, and it carries no status/headers/body because none arrived.

```kotlin
open class NetworkException(message: String? = null, cause: Throwable? = null) :
    IOException(message, cause), RetryClassifiable {
    override val isRetryable: Boolean = true  // always retryable at the SDK level
}
```

The `isRetryable` flag is always `true`: no complete response arrived, so another attempt may
succeed. The server may still have handled the request, as after a read timeout. Whether the
request itself is *safe* to retry (HTTP method idempotency, replayable body) is the retry
policy's call, not this class's.

### DeadlineExceededException

`DeadlineExceededException` is thrown when a call's overall `RequestOptions.timeout` deadline
expires before final response headers arrive. It extends `IOException` directly and implements
`RetryClassifiable` with `isRetryable = false` — retrying after the whole-call deadline has expired is
pointless. By contrast, an individual `RequestOptions.attemptTimeout` expiring while call time
remains surfaces as a retryable `NetworkException`.

### HttpExceptionFactory

`HttpExceptionFactory` is the single seam that turns a 4xx/5xx `Response` into the matching
typed `HttpException` subclass:

- `HttpExceptionFactory.fromResponse(response)` maps a 4xx/5xx `Response` and throws
  `IllegalArgumentException` if called with a status outside 400..599 (1xx/2xx/3xx outcomes are
  not exceptions).
- `HttpExceptionFactory.fromResponseOrNull(response)` checks `response.status.isError` first,
  returning `null` for 1xx/2xx/3xx and delegating to `fromResponse(response)` otherwise.

```kotlin
val response = sender.send(request)
if (response.status.isError) {
    throw HttpExceptionFactory.fromResponse(response)
}
```

In a pipeline, install the `HttpErrorMapping` plugin (`org.dexpace.sdk.core.http.pipeline.plugins`):

```kotlin
val pipeline = HttpPipeline.builder(transport)
    .install(HttpErrorMapping.INSTANCE)
    .build()
```

`HttpErrorMapping` runs at `Position.CALL` `onResponse` (outside `Redirect` and `Retry`), so it
inspects only the final response and delegates to `response.throwOnError()`. Non-error responses
(1xx, 2xx, and unfollowed 3xx such as 304) pass through untouched; 4xx/5xx responses buffer up to
1 MiB of the error body into a replayable copy, close the original transport body, and throw the
mapped `HttpException`. `HttpPipeline.builder(transport)` does **not** install
`HttpErrorMapping` by default.

---

## Common Types

### Headers

`Headers` is an immutable multi-map of HTTP headers with case-insensitive name lookup:

```kotlin
@ConsistentCopyVisibility
data class Headers private constructor(
    private val headersMap: Map<String, List<String>>
)
```

**API:**

| Method          | Description                                                          |
|-----------------|---------------------------------------------------------------------|
| `get(name)`     | First value for the name (case-insensitive), or `null`              |
| `values(name)`  | All values for the name (unmodifiable), or empty list               |
| `contains(name)`| Whether any value is present for the name                           |
| `names()`       | Immutable snapshot of all header names                              |
| `entries()`     | Immutable snapshot of header entries as `Map.Entry<String, List<String>>` |
| `newBuilder()`  | Returns a pre-filled `Builder` for modification                     |

Both a `String`-based API and an `HttpHeaderName`-typed API are exposed; they interoperate
freely. Header names are normalized to lowercase internally for case-insensitive matching.

**Builder:**

```kotlin
val headers = Headers.Builder()
    .add("Content-Type", "application/json")
    .add("Accept", "application/json")
    .add("Cache-Control", "no-cache")
    .add("Cache-Control", "no-store")   // multi-value
    .build()

headers.get("content-type")     // "application/json" (case-insensitive)
headers.values("Cache-Control") // ["no-cache", "no-store"]
```

### QueryParams

`QueryParams` is an immutable, insertion-ordered, multi-valued model of a URL query string —
the `?name=value&...` portion of a URL. It mirrors `Headers` in shape (private constructor,
mutable `Builder`, multi-value semantics) but differs in three ways: names are
**case-sensitive** (`?page=1` and `?Page=1` are distinct), values may be **empty or value-less**
(`?flag` and `?flag=` both occur in the wild), and equality is **order-sensitive** — two
instances are equal only if they `encode()` identically. (That last point is the one divergence
from `Headers`, whose case-folded names make name order non-semantic; here order is a rendered
property, so it counts.)

```kotlin
class QueryParams private constructor(
    private val paramsMap: Map<String, List<String>>
)
```

**Role — building queries, not editing URLs.** `QueryParams` is an *origination* model: it
builds a query string from decoded names/values (for example, projecting an operation's inputs
into a request). It is **not** a fidelity-preserving editor of an existing URL. `encode()`
re-renders every parameter in canonical form, so round-tripping an arbitrary URL through `parse`
then `encode` can change the wire form of parameters you never touched (`?flag` → `flag=`,
reserved characters percent-encoded). Code that must edit one parameter of an existing URL while
leaving the rest byte-for-byte — pagination's `RequestRebuilder` — splices the raw query string
directly instead of going through `encode()`.

**API:**

| Method           | Description                                                                |
|------------------|----------------------------------------------------------------------------|
| `get(name)`      | First value for the name, or `null` if absent (`""` for a value-less param)|
| `values(name)`   | All values for the name (unmodifiable), or empty list                      |
| `contains(name)` | Whether any value is present for the name                                  |
| `names()`        | Immutable, insertion-ordered snapshot of all parameter names               |
| `entries()`      | Immutable snapshot as `Map.Entry<String, List<String>>`                    |
| `size()`         | Total number of values across all names (derived, not tracked)             |
| `isEmpty()`      | Whether there are no parameters                                            |
| `encode()`       | RFC 3986 query string (space → `%20`, literal `+` → `%2B`), no leading `?` |
| `newBuilder()`   | Returns a pre-filled `Builder` for modification                            |

**Encoding.** `encode()` / `parse()` use **RFC 3986 query semantics** (via the internal
`PercentEncoding` helper): a space is `%20` (not `+`), and a literal `+` is `%2B` — it is **not**
read back as a space. This is deliberately *not* `application/x-www-form-urlencoded`: a query
*assembled as a request body* uses the form scheme (`+` for spaces) and will be a separate
form-body type, not `QueryParams.encode()`. `parse(encode(...))` round-trips names, values, and
order; malformed percent-encoding falls back to raw text rather than throwing.

**Builder:**

```kotlin
val params = QueryParams.builder()
    .add("tag", "a")
    .add("tag", "b")          // multi-value
    .set("page", "2")         // replaces any existing "page"
    .build()

params.values("tag")          // ["a", "b"]
params.get("page")            // "2"
params.encode()               // "tag=a&tag=b&page=2"
```

### MediaType

`MediaType` represents a parsed MIME type with optional parameters:

```kotlin
@ConsistentCopyVisibility
data class MediaType private constructor(
    val type: String,        // e.g., "application"
    val subtype: String,     // e.g., "json"
    val parameters: Map<String, String>
)
```

**Key properties:**

| Property   | Description                                              |
|------------|----------------------------------------------------------|
| `essence`  | `"$type/$subtype"` — e.g., `"application/json"`          |
| `charset`  | Parsed `Charset` from the `charset` parameter, or `null` |

**Parsing:**

```kotlin
val json = MediaType.parse("application/json; charset=utf-8")
json.type      // "application"
json.subtype   // "json"
json.charset   // UTF-8
json.essence   // "application/json"
```

`parse` throws `IllegalArgumentException` on a malformed value; `of(type, subtype, params?)`
builds one from explicit parts. `toString()` round-trips with `parse` — parameter values that
are not bare RFC 7230 tokens are emitted as quoted-strings with proper escaping.

**Includes check**: `mediaType.includes(other)` determines if one media type encompasses
another (wildcards in the type or subtype match anything) — useful for content negotiation.

### CommonMediaTypes

Constants for frequently used media types, exposed as `@JvmField` statics:

```kotlin
CommonMediaTypes.APPLICATION_JSON              // application/json
CommonMediaTypes.APPLICATION_XML               // application/xml
CommonMediaTypes.APPLICATION_FORM_URLENCODED   // application/x-www-form-urlencoded
CommonMediaTypes.TEXT_PLAIN                     // text/plain
CommonMediaTypes.APPLICATION_OCTET_STREAM      // application/octet-stream
// ... and more
```

### Protocol

`Protocol` is an enum of HTTP protocol versions:

```
HTTP_1_0, HTTP_1_1, HTTP_2, H2_PRIOR_KNOWLEDGE, QUIC
```

**Parsing:**

```kotlin
Protocol.parse("HTTP/2")   // Protocol.HTTP_2
Protocol.parse("HTTP/2.0") // Protocol.HTTP_2 (normalized)
Protocol.parse("http/1.1") // Protocol.HTTP_1_1 (case-insensitive)
```

`parse` throws `IllegalArgumentException` for an unrecognized identifier.

---

## HttpTransport Interface

The SDK separates the caller-facing send seam from the low-level transport SPI (both in
`org.dexpace.sdk.core.client`):

- **`HttpTransport`** is the single-exchange transport SPI invoked by `HttpPipeline`. It does
  not follow redirects, perform retries, or answer origin authentication challenges:

```kotlin
fun interface HttpTransport : AutoCloseable {
    @Throws(IOException::class)
    fun execute(request: Request, call: Call): Response

    @Throws(IOException::class)
    fun execute(request: Request): Response = execute(request, Call.NONE)

    fun executeAsync(request: Request, call: Call): CompletionStage<Response>? = null

    fun isNonBlocking(): Boolean // true when concrete class overrides executeAsync

    fun canSend(url: URL): Boolean = !UrlSyntax.hasMalformedAuthorityOrPath(url)

    override fun close() { /* no-op default */ }
}
```

  - `execute(request, call)` is the single abstract method, blocking until response headers
    arrive or the exchange fails. `execute(request)` defaults to `execute(request, Call.NONE)`
    for standalone use outside a pipeline.
  - `executeAsync(request, call)` is overridden **only** when the transport starts the exchange
    without blocking the calling thread; the default returns `null`, signaling the pipeline
    engine to run `execute(request, call)` on the call's executor. The engine calls it only where
    awaiting its stage frees the thread: a blocking call, and what an interceptor proceeds to, run
    `execute(request, call)` on the thread they hold (`SEAM-16`).
  - `isNonBlocking()` reports whether the transport offers a non-blocking `executeAsync` path.
    Its reflective default checks whether the concrete class overrides `executeAsync(Request, Call)`
    or inherits an override of it (returning `false` if neither), and looks above a
    compiler-generated bridge for the method it calls; built-in transports override it explicitly
    (`OkHttpTransport` returns `false`, `JdkHttpTransport` returns `true`, and
    `HttpPipeline.asTransport()` returns its inner transport's mode). Delegating transports MUST
    delegate `isNonBlocking()` alongside `canSend(url)` and pass `Call` unchanged (`SEAM-11`,
    `TRANSPORT-34`).
  - `canSend(url)` defaults to `!UrlSyntax.hasMalformedAuthorityOrPath(url)`, returning `false`
    for `http`/`https` URLs with no authority, URLs pairing a non-empty authority with a non-empty
    path not starting with `'/'`, and URLs whose authority contains `'?'`, `'#'`, `'/'`, or `'\\'`,
    and `true` otherwise (`TRANSPORT-38`). Transports override it to also refuse unsupported
    schemes, malformed hosts, or out-of-range ports before dispatch.
  - Transports call `TransportFailures.checkBeforeSend(call)` before sending, bound
    time-to-headers by `call.remainingTime()`, register cancellation hooks with `call.onAbort(...)`,
    and classify failures through `TransportFailures.classify(error, call)` and
    `TransportFailures.classifyInterrupted(error, call)`. An `executeAsync` calls
    `TransportFailures.checkBeforeSendAsync(call)` and completes its stage with failures
    classified by `TransportFailures.classifyAsync(error, call)`, which ignore the submitting
    thread's interrupt flag.
  - `close()` defaults to a no-op so SAM literals stay valid; transports that own threads,
    pools, or executors override it to release them (BYO clients are never closed by the SDK).

- **`Sender`** is the caller-facing seam implemented by `HttpPipeline`, paginators, adapters, and
  caller decorators:

```kotlin
fun interface Sender {
    @Throws(IOException::class)
    fun send(request: Request, options: RequestOptions): Response

    @Throws(IOException::class)
    fun send(request: Request): Response = send(request, RequestOptions.EMPTY)

    fun sendAsync(request: Request, options: RequestOptions, executor: Executor): CompletableFuture<Response>
    fun sendAsync(request: Request, options: RequestOptions): CompletableFuture<Response>
    fun sendAsync(request: Request): CompletableFuture<Response>
    // plus ResponseHandler overloads closing the response on every exit

    fun executor(): Executor? = null

    companion object {
        @JvmStatic
        fun of(transport: HttpTransport): Sender
    }
}
```

  `Sender.of(transport)` wraps a bare `HttpTransport` with no plugins when you only need the
  minimal send seam. `HttpPipeline` implements `Sender` and exposes `asTransport()` when you
  want to nest a pipeline as an `HttpTransport`.

Consuming libraries implement `HttpTransport` against their chosen HTTP stack:

| Transport             | Implementation                    |
|-----------------------|-----------------------------------|
| `HttpURLConnection`   | JDK built-in, zero-dependency     |
| Apache HttpClient     | Full-featured, connection pooling |
| Jetty HttpClient      | HTTP/2 native support             |
| OkHttp                | Okio-based, interceptors          |
| Netty                 | Async, high-performance           |

Two reference transport implementations ship with the project:

- **`sdk-transport-okhttp`** — OkHttp 5.x; Java 8 bytecode; blocking `execute(request, call)`
  with `call.onAbort` cancelling `okhttp3.Call`.
- **`sdk-transport-jdkhttp`** — `java.net.http.HttpClient` (JEP 321, JDK 11+); Java 11
  bytecode; implements both `execute(request, call)` and non-blocking `executeAsync(request,
  call)`, propagating cancellation natively.

See the README's Usage section for instantiation examples (including `readTimeout(Duration.ZERO)`
for SSE / long-lived streams).

---

## Operation Input Projection

`OperationRequest` (`org.dexpace.sdk.core.operation`) is the SPI a thin generated service
implements once per operation to declare where each typed input belongs on the wire — **path**,
**query**, **header**, or **body** — so generated code (and typed pagination) never splices a
URL string.

```kotlin
interface OperationRequest {
    val method: Method
    val pathTemplate: String                 // "/pets/{petId}"; leading "/" optional
    val operationName: String?               // passed via RequestOptions.operationName; default null

    fun pathParams(): Map<String, String>    // default emptyMap()
    fun queryParams(): QueryParams           // default empty
    fun headers(): Headers                   // default empty
    fun body(): RequestBody?                 // default null

    fun toRequest(baseUrl: String): Request
}
```

Only `method` and `pathTemplate` are required; the four projections default to empty, so a
parameterless operation overrides almost nothing.

**Assembly** (`toRequest`):

- **Path** — each `{name}` in `pathTemplate` is replaced with its `pathParams()` value,
  percent-encoded as a path segment (`/` → `%2F`), so a value cannot inject extra segments. A
  `{name}` with no value throws `IllegalArgumentException`.
- **Query** — `queryParams().encode()` (RFC 3986) is appended after `?`.
- **Base URL** — the scheme/host/port/base-path carry through unchanged; a trailing `/` is
  trimmed and exactly one `/` joins it to the resolved path, so `https://api.example.com/v1` +
  `/pets` → `…/v1/pets`. A query already on the base URL is preserved: the resolved path is
  inserted **before** it and the operation's query is appended after it, so a signed base
  `https://host/c?sig=…` + `/pets?limit=20` → `https://host/c/pets?sig=…&limit=20`. A
  **fragment** on the base URL is rejected (`IllegalArgumentException`) — it cannot be composed
  with a path/query and is never sent on the wire — and a base URL that resolves to a malformed
  URL (e.g. no scheme) also throws `IllegalArgumentException` rather than leaking a checked
  `MalformedURLException`.
- **Headers / body / method** — set verbatim from the projections; `Request.build()` validates
  body/method compatibility.

There is no context promotion chain: callers carry `operationName` on `RequestOptions`
(`RequestOptions.builder().operationName(params.operationName).build()`), where the pipeline
runtime reads it for call spans and `CoreEvents` payloads. Execution stays the pipeline's job
via `Sender.send` / `Sender.sendAsync`.

```kotlin
class ListPets(private val limit: Int?) : OperationRequest {
    override val method = Method.GET
    override val pathTemplate = "/pets"
    override val operationName = "ListPets"
    override fun queryParams() =
        QueryParams.builder().apply { limit?.let { set("limit", it.toString()) } }.build()
}

val params = ListPets(limit = 20)
val request = params.toRequest("https://api.example.com")  // GET …/pets?limit=20
val options = RequestOptions.builder().operationName(params.operationName).build()
val response = sender.send(request, options)
```

---

## Design Decisions

### Bodies Over the SDK's I/O Abstraction

Request and response bodies are written to / read from the SDK's own Okio-inspired I/O
abstraction — `BufferedSink` for writes, `BufferedSource` for reads — rather than raw
`java.io.OutputStream` / `InputStream`. The motivation:

1. **Zero `sdk-core` runtime dependency**: the `io` package is interfaces only. The concrete
   implementation arrives via an `IoProvider` (Okio 3.x today, in `sdk-io-okio3`), so the core
   artifact stays dependency-free.
2. **Segment-based buffering where it pays**: the abstraction provides zero-copy segment
   transfers (e.g. `writeAll`, non-consuming `peek()`) without forcing every transport onto a
   heavyweight type.
3. **A clean `java.io` bridge at the edges**: `BufferedSource.inputStream()` and
   `BufferedSink.outputStream()` adapt to the `java.io` surface that transports and callers
   already speak, so integration boundaries stay simple.

See [I/O Module](io.md) for the abstraction itself and the `IoProvider` seam.

### Immutable Models With Builders

All HTTP model classes use the same pattern:

- **Private constructor**: Forces use of the builder for validation
- **`data class`**: Free `equals()`, `hashCode()`, `toString()`
- **`@ConsistentCopyVisibility`**: Prevents `copy()` from bypassing the private constructor
- **`newBuilder()`**: Creates a pre-filled builder for modification without mutation
- **Nested `Builder`**: `Request.Builder`, `Response.Builder`, `Configuration.Builder`,
  `org.dexpace.sdk.core.client.ProxyOptions.Builder`, etc., implementing
  `org.dexpace.sdk.core.SdkBuilder<T>` (exposing `fun build(): T`). Shared runtime utilities live
  in their owning packages (for example `org.dexpace.sdk.core.client.ProxyOptions` and
  `org.dexpace.sdk.core.config.Clock`).

This pattern ensures models are always in a valid state, modifications produce new instances
(safe for concurrent use), and Java interop is clean.

### Single-Use vs Replayable Bodies

| Body type                           | Replayable? | Why                                                          |
|-------------------------------------|-------------|--------------------------------------------------------------|
| `RequestBody.create(bytes)`         | Yes         | `ByteArray` is a flat copy, can be written many times        |
| `RequestBody.create(content)`       | Yes         | Delegates to the byte-array body                             |
| `RequestBody.create(buffer)`        | Yes         | Read via non-consuming `peek()` on every write               |
| `RequestBody.create(value, serde)`  | Yes         | Serialized eagerly to `ByteArray` at construction            |
| `RequestBody.create(formData)`      | Yes         | Encoded once at construction; delegates to the byte-array body |
| `RequestBody.create(file)`          | Yes         | Re-reads the file on each write (`FileRequestBody`)          |
| `RequestBody.create(input, length)` | Conditional | Replayable iff the stream supports `mark/reset` within `length` |
| `RequestBody.create(source)`        | No          | `BufferedSource` is drained and closed on first `writeTo`    |
| `ResponseBody.create(source)`       | No          | `BufferedSource` is consumed on first read                   |
| `Response.buffer(maxBytes)`         | Yes         | Copies body into memory up to `maxBytes` (fails if larger)   |

The single-use contract for stream-backed bodies is intentional: it avoids hidden buffering
costs and makes the consumption model explicit. When replay is needed, call `toReplayable()`
on a request body **before** the first write, or call `response.buffer(maxBytes)` so the
buffering cost is visible and bounded.

### JDK 8 Compatibility

Specific API choices driven by JDK 8 targeting:

| Modern API (unavailable)               | SDK alternative                              |
|----------------------------------------|----------------------------------------------|
| `InputStream.transferTo()` (Java 9+)   | Manual 8 KiB copy loop                       |
| `Thread.threadId()` (Java 19+)         | `Thread.currentThread().id`                  |
| `java.net.http.HttpClient` (Java 11+)  | `HttpTransport` interface (transport-agnostic) |
| `HttpHeaders` (Java 11+)               | Custom `Headers` class                       |

### Request URL Model

`Request` stores its target as a single resolved `java.net.URL` (a string-backed container),
**not** a fully deconstructed URL value object (scheme / host / port / path-segments / query).
Structured query manipulation is layered on top via the `QueryParams` multimap.

**Decision: keep `java.net.URL` as the URL container; layer `QueryParams` for query
manipulation.**

- **DNS-free equality is preserved.** `Request` equality compares `url.toExternalForm()` — a
  pure string comparison with no network I/O — because `java.net.URL.equals` / `hashCode`
  resolve the host via DNS (blocking, and wrong for virtual hosts sharing an address). Keeping
  the resolved-URL container carries that contract over unchanged.
- **The query is where the manipulation pressure is.** Pagination and operation-input
  projection manipulate the query, not the host or path. `QueryParams` puts a structured,
  multi-valued, well-tested model exactly there, without forcing a rewrite of how transports
  consume a URL.
- **Transports already speak `java.net.URL` / strings.** Both reference transports accept a
  resolved URL or string directly; a deconstructed model would add an assembly step at every
  transport boundary for no functional gain today.

Path-template *substitution* (`/pets/{id}` + values → an encoded path) lands minimally with the
`OperationRequest` SPI — see "Operation Input Projection" above. What remains **deferred** is a
*structured* URL model: a deconstructed `Url` value object and/or a move from `java.net.URL` to
`java.net.URI`. `URI` gives DNS-free equality natively (no `toExternalForm()` workaround) and
exposes the raw query and path, but parses more strictly and touches every transport boundary. The
container choice (`URL` vs `URI` vs deconstructed) is best decided when richer path handling
(per-segment typing, matrix params) actually earns it; the minimal template substitution above does
not require it.

---

## Usage Examples

### Building and sending a request

```kotlin
// Build a JSON POST request
val body = RequestBody.create(
    """{"name": "Alice", "email": "alice@example.com"}""",
    MediaType.parse("application/json"),
)

val request = Request.builder()
    .method(Method.POST)
    .url("https://api.example.com/v1/users")
    .addHeader("Accept", "application/json")
    .addHeader("Authorization", "Bearer $token")
    .body(body)
    .build()

// Execute through an HttpPipeline (or Sender.of(transport)) and consume
pipeline.send(request).use { response ->
    if (response.status.isSuccessful) {
        val json = response.body?.source()?.use(BufferedSource::readUtf8)
        // parse json...
    } else {
        logger.error("Request failed: {} {}", response.status, response.reasonPhrase)
    }
}
```

### Form data submission

```kotlin
val body = RequestBody.create(
    mapOf(
        "username" to "alice",
        "password" to "secret",
        "grant_type" to "password",
    ),
)

val request = Request.builder()
    .method(Method.POST)
    .url("https://auth.example.com/token")
    .body(body)
    .build()
```

### Working with headers

```kotlin
// Build headers
val headers = Headers.Builder()
    .add("Content-Type", "application/json")
    .add("X-Request-Id", UUID.randomUUID().toString())
    .add("Accept-Encoding", "gzip")
    .add("Accept-Encoding", "deflate")  // multi-value
    .build()

// Access (case-insensitive)
headers.get("content-type")           // "application/json" (case-insensitive)
headers.values("accept-encoding")     // ["gzip", "deflate"]

// Modify via newBuilder
val updated = headers.newBuilder()
    .set("Authorization", "Bearer refreshed-token")
    .build()
```

---

## File Index

| File                           | Package                   | Visibility | Description                                          |
|--------------------------------|---------------------------|------------|------------------------------------------------------|
| `Request.kt`                   | `http.request`            | public     | Immutable request data class + `Request.Builder`     |
| `RequestBody.kt`               | `http.request`            | public     | Abstract request body + factory methods              |
| `FileRequestBody.kt`           | `http.request`            | public     | Replayable file-backed request body                  |
| `MultipartBody.kt`             | `http.request`            | public     | Multipart form-data request body                     |
| `RequestOptions.kt`            | `http.request`            | public     | Per-call options (`timeout`, `attemptTimeout`, `maxRetries`, `security`, `operationName`, attributes) |
| `ObservedRequestBody.kt`       | `http.request`            | internal   | TeeSink-mirroring wrapper for non-replayable bodies  |
| `Method.kt`                    | `http.request`            | public     | HTTP method enum                                     |
| `Response.kt`                  | `http.response`           | public     | Immutable response data class + `Response.Builder`   |
| `ResponseBody.kt`              | `http.response`           | public     | Abstract response body over `BufferedSource`         |
| `ResponseExtensions.kt`        | `http.response`           | public     | `throwOnError`, `deserialize`, `buffer`, `peek`, `deserializeBodyOrNull` |
| `Status.kt`                    | `http.response`           | public     | Total HTTP status type (class) with `isError`        |
| `HttpException.kt`             | `http.response.exception` | public     | Abstract base for typed HTTP exceptions              |
| `HttpExceptions.kt`            | `http.response.exception` | public     | One concrete subclass per canonical status           |
| `NetworkException.kt`          | `http.response.exception` | public     | Transport-level failure (`IOException` sibling)      |
| `DeadlineExceededException.kt` | `http.response.exception` | public     | Non-retryable whole-call deadline expiration         |
| `HttpExceptionFactory.kt`      | `http.response.exception` | public     | `Response` → typed exception dispatcher              |
| `Headers.kt`                   | `http.common`             | public     | Immutable multi-map + `Headers.Builder`              |
| `QueryParams.kt`               | `http.common`             | public     | Immutable query-string multi-map + builder           |
| `PercentEncoding.kt`           | `http.common`             | internal   | RFC 3986 URL-component percent-encoding              |
| `MediaType.kt`                 | `http.common`             | public     | Parsed MIME type with charset extraction             |
| `CommonMediaTypes.kt`          | `http.common`             | public     | Media type constants                                 |
| `Protocol.kt`                  | `http.common`             | public     | HTTP protocol version enum                           |
| `OperationRequest.kt`          | `operation`               | public     | SPI: project operation inputs → `Request`            |
| `OperationRequestAssembler.kt` | `operation`               | internal   | Assembles a `Request` from an `OperationRequest`      |
| `HttpTransport.kt`             | `client`                  | public     | Low-level single-exchange transport SPI              |
| `Sender.kt`                    | `client`                  | public     | Caller-facing sync/async send seam                   |
| `Call.kt`                      | `client`                  | public     | Per-call state passed to hooks, auth, and transports |
| `TransportFailures.kt`         | `client`                  | public     | Shared pre-send checks and failure classification    |
| `ProxyOptions.kt`              | `client`                  | public     | Proxy configuration and environment parsing          |
| `Clock.kt`                     | `config`                  | public     | Monotonic / wall clock and sleep seam                |
| `SdkBuilder.kt`                | `core` (root)             | public     | Generic `SdkBuilder<T>` interface                    |
