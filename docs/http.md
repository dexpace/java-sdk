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
    - [SdkException Hierarchy](#sdkexception-hierarchy)
    - [HttpException and ErrorResponse](#httpexception-and-errorresponse)
    - [TransportException, CallTimeoutException, and CallCancelledException](#transportexception-calltimeoutexception-and-callcancelledexception)
    - [SPI Exceptions (client package)](#spi-exceptions-client-package)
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
Those interfaces live in `sdk-core` alongside a built-in JDK `IoProvider` used by default;
optional adapters (such as Okio 3.x in `sdk-io-okio3`) plug in explicitly via
`Io.installProvider(...)`. See [I/O Module](io.md) for the seam itself.

The layer is split into the following packages:

| Package         | Contents                                                                                                                      |
|-----------------|-------------------------------------------------------------------------------------------------------------------------------|
| `http.request`  | `Request`, `RequestBody`, `FileRequestBody`, `MultipartBody`, `RequestOptions`, `RequestExtensions`, `AttributeKey`, `Method` |
| `http.response` | `Response`, `ResponseBody`, `Status`, `ResponseHandler`, `ParsedResponse`, `PeekedResponse`, `ResponseExtensions`             |
| `errors`        | `SdkException`, `ErrorResponse`, `HttpException` + concrete subclasses, `TransportException`, `CallTimeoutException`, `CallCancelledException` |
| `http.common`   | `Headers`, `HttpHeaderName`, `QueryParams`, `MediaType`, `CommonMediaTypes`, `Protocol`, `HttpRange`, `ETag`, `RequestConditions`, `BodyTooLargeException` |

The transport SPI (`HttpTransport`), the per-call handle (`Call`), failure classification
(`TransportFailures`), SPI-level exceptions (`NetworkException`, `DeadlineExceededException`,
`RetryClassifiable`), proxy settings (`ProxyOptions`), and the caller-facing send seam (`Sender`)
live in the `client` package.

Model classes follow the same pattern: **plain immutable classes with nested `Builder` APIs**
and full Java interop via `@JvmStatic`, `@JvmOverloads`, and the root-package
`org.dexpace.sdk.core.SdkBuilder<T>` interface.

---

## Request

### Request Model

`Request` is a plain immutable class representing an HTTP request:

```kotlin
class Request private constructor(
    val method: Method,
    val url: URL,
    val headers: Headers,
    val body: RequestBody?,
    val options: RequestOptions,
)
```

`options` carries per-request operational defaults (`RequestOptions.EMPTY` when unset) attached by
`Request.Builder.options(...)` or `OperationRequest.toRequest(baseUrl, serde)` and layered above
pipeline defaults and below per-call options. It is excluded from `equals`, `hashCode`, and
`toString`. `toString()` redacts the URL and non-allowlisted headers.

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
runs on every instance. `RequestExtensions.withQueryParameter(name, value)` edits a single
query parameter on an existing `Request` while preserving the rest of the raw query string
byte-for-byte.

### RequestBody

`RequestBody` is an abstract class that encapsulates HTTP request content:

```kotlin
abstract class RequestBody {
    abstract fun mediaType(): MediaType?
    open fun contentLength(): Long = -1
    abstract fun writeTo(sink: BufferedSink)
    open fun isReplayable(): Boolean = false
    fun toReplayable(maxBytes: Long): RequestBody // final
}
```

The body produces bytes on demand: the transport drives the write by calling `writeTo(sink)`.
`isReplayable()` reports whether the body can be written more than once and produce the same
bytes — retry, redirect, and auth-replay logic query it before deciding whether a request is safe
to re-send (the runtime never buffers a single-use body automatically; call
`toReplayable(maxBytes)` up front if retries are needed). `toReplayable(maxBytes)` is `final`:
already-replayable bodies return `this`, and single-use bodies drain once into an in-memory
byte-array copy capped at `maxBytes` (throwing `BodyTooLargeException` if the declared length or
streamed bytes exceed `maxBytes`).

**Factory methods:**

| Factory                                                     | Replayable      | Backing                                                                              | `contentLength()`     |
|-------------------------------------------------------------|-----------------|--------------------------------------------------------------------------------------|-----------------------|
| `RequestBody.create(bytes, mediaType?)`                     | Yes             | `ByteArray` written directly                                                         | `bytes.size`          |
| `RequestBody.create(content, mediaType?)`                   | Yes             | `String` strictly encoded using `mediaType`'s charset (UTF-8 default)                | Computed              |
| `RequestBody.create(input, contentLength?, mediaType?)`     | No (single-use) | Always single-use `InputStream` (ignores `markSupported()`); caller owns closing     | `contentLength` or -1 |
| `RequestBody.create(file, mediaType?, offset?, length?)`    | Yes             | `FileRequestBody`, streamed from disk in chunks on each write                        | `length` or file size |
| `RequestBody.form(fields: QueryParams)`                     | Yes             | UTF-8 `application/x-www-form-urlencoded` in insertion order                         | Computed              |
| `RequestBody.encoded(serde, value, type, mediaType?)`       | Yes             | Eagerly encoded to a `ByteArray` through `serde` with its declared `TypeRef`         | Computed              |

The `InputStream`-based copy uses a manual 8 KiB scratch loop rather than
`InputStream.transferTo()` because `transferTo` is Java 9+ and the SDK targets JDK 8.

**Thread safety**: Instances are not required to be thread-safe; concurrent `writeTo` on the
same instance is undefined. The stream-backed body uses an atomic consume-guard so a second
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

Use enum `name` (or `toString()`) for the canonical uppercase wire token.

---

## Response

### Response Model

`Response` is a plain immutable class implementing `Closeable` (equality is reference identity,
because a response owns a live stream/connection handle):

```kotlin
class Response private constructor(
    val request: Request,
    val protocol: Protocol,
    val status: Status,
    val reasonPhrase: String?,
    val headers: Headers,
    val body: ResponseBody,
) : Closeable
```

**Key properties:**

| Property       | Type           | Description                                                             |
|----------------|----------------|-------------------------------------------------------------------------|
| `request`      | `Request`      | The originating request                                                 |
| `protocol`     | `Protocol`     | HTTP protocol version (HTTP/1.1, HTTP/2, etc.)                          |
| `status`       | `Status`       | HTTP status code                                                        |
| `reasonPhrase` | `String?`      | Reason phrase (may be null for HTTP/2)                                  |
| `headers`      | `Headers`      | Response headers                                                        |
| `body`         | `ResponseBody` | Response body; never `null` (`ResponseBody.EMPTY` for 204, HEAD, etc.)  |

`Response` exposes convenience boolean properties delegating to `status`: `isInformational`,
`isSuccessful` (`status.isSuccessful`, 200..299), `isRedirect`, `isClientError`, `isServerError`,
and `isError` (`status.isError`, 400..599).

**Closing**: `response.close()` closes the body, releasing the underlying connection (never
throws a checked `IOException`; I/O errors convert to `SdkException`). Always use
`response.use { }` or try-with-resources:

```kotlin
val text = response.use { it.body.string() }
```

### ResponseBody

`ResponseBody` is an abstract `Closeable` that exposes a `BufferedSource`:

```kotlin
abstract class ResponseBody : Closeable {
    abstract fun mediaType(): MediaType?
    abstract fun contentLength(): Long
    open fun isReplayable(): Boolean = false
    abstract fun source(): BufferedSource
    abstract override fun close()
}
```

**Single-use contract**: `source()` returns the same `BufferedSource` instance on every
call (`ResponseBody.EMPTY` and bodies returned by `response.buffer(maxBytes)` report
`isReplayable() == true`). Once a single-use body's bytes are read, they are gone. The body
**must be closed** after use to release the connection — even when the body is never read — so
prefer `use {}` or try-with-resources. `body.string()` and `body.bytes()` read the body and
close it, surfacing stream failures as `SdkException`.

**Factory method:**

```kotlin
ResponseBody.create(source, mediaType?, contentLength?)
```

Wraps an existing `BufferedSource` in a single-use body. Intended for transport adapters
and test code that already hold a source. Use `ResponseBody.EMPTY` for a bodyless response.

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

### `SdkException` Hierarchy

Every caller-facing failure from `Sender.send`, `Sender.sendAsync`, response decoding, pagination,
and SSE surfaces as an unchecked `org.dexpace.sdk.core.errors.SdkException` (`RuntimeException`)
carrying `mayHaveReachedServer: Boolean` (`true` unless proven nothing reached a server). Five
disjoint branches derive from `SdkException`:

| Exception | Package | Meaning |
|---|---|---|
| `HttpException` | `errors` | Non-2xx HTTP response (`ClientErrorException` for all 4xx, `ServerErrorException` for all 5xx, plain `HttpException` for 1xx/3xx) |
| `TransportException` | `errors` | Wire, TLS, DNS, peer reset, protocol violation, stream I/O failure, or exhausted per-attempt timeout |
| `CallTimeoutException` | `errors` | Whole-call `RequestOptions.timeout` deadline expired |
| `CallCancelledException` | `errors` | Call cancelled or calling thread interrupted |
| `SerdeException` | `serde` | Encoding (`SerializationException`) or decoding (`DeserializationException`) failure |

### `HttpException` and `ErrorResponse`

`HttpException` is a non-abstract `open class` carrying a connection-free, immutable
`ErrorResponse` snapshot (its originating `Response` is already closed before the exception is
thrown):

```kotlin
open class HttpException(
    val response: ErrorResponse,
) : SdkException(defaultMessage(response), cause = null, mayHaveReachedServer = true) {
    val status: Status get() = response.status

    companion object {
        @JvmStatic fun from(response: Response): HttpException
    }
}
```

- **`HttpException.from(response)`** reads up to `ErrorResponse.DEFAULT_MAX_BODY_BYTES` (1 MiB),
  closes `response` on every path, and returns the matching subclass:
  - 4xx → matching `ClientErrorException` subclass (or `ClientErrorException` directly).
  - 5xx → matching `ServerErrorException` subclass (or `ServerErrorException` directly).
  - 1xx / 3xx → base `HttpException`.
  - 2xx → throws `IllegalArgumentException`, leaving `response` open.
- **`ErrorResponse`** exposes `method`, redacted `url`, `status`, `headers`, `mediaType`,
  `isBodyTruncated`, `bodyBytes()` (defensive copy), `bodyString()`, and repeatable
  `decodeBodyOrNull(serde, typeRef)`. If reading or closing the error body failed with a
  non-cancellation `IOException`, the partial bytes are kept, `isBodyTruncated` is `true`, and
  the `IOException` is attached to the `HttpException` via `addSuppressed`.
- **No baked retryability flag**: `HttpException` does not expose `isRetryable` — retry
  eligibility is decided by `Retry`'s `RetryPredicate`, never frozen onto the exception.
- **Default message**: names only the status, method, and server origin (never path or query).

**Concrete subclasses** (every 4xx subclass extends `ClientErrorException`; every 5xx subclass
extends `ServerErrorException`; all are `open` for codegen):

| Status | Subclass | Superclass |
|---|---|---|
| 400 | `BadRequestException` | `ClientErrorException` |
| 401 | `UnauthorizedException` | `ClientErrorException` |
| 403 | `ForbiddenException` | `ClientErrorException` |
| 404 | `NotFoundException` | `ClientErrorException` |
| 405 | `MethodNotAllowedException` | `ClientErrorException` |
| 408 | `RequestTimeoutException` | `ClientErrorException` |
| 409 | `ConflictException` | `ClientErrorException` |
| 410 | `GoneException` | `ClientErrorException` |
| 413 | `PayloadTooLargeException` | `ClientErrorException` |
| 415 | `UnsupportedMediaTypeException` | `ClientErrorException` |
| 422 | `UnprocessableEntityException` | `ClientErrorException` |
| 429 | `TooManyRequestsException` | `ClientErrorException` |
| other 4xx | `ClientErrorException` | `HttpException` |
| 500 | `InternalServerErrorException` | `ServerErrorException` |
| 502 | `BadGatewayException` | `ServerErrorException` |
| 503 | `ServiceUnavailableException` | `ServerErrorException` |
| 504 | `GatewayTimeoutException` | `ServerErrorException` |
| other 5xx | `ServerErrorException` | `HttpException` |
| 1xx / 3xx | `HttpException` | `SdkException` |

In a pipeline, install `HttpErrorMapping.INSTANCE` (`org.dexpace.sdk.core.http.pipeline.plugins`)
to map final 4xx/5xx responses automatically at `Position.CALL` `onResponse` via
`response.throwOnError()`:

```kotlin
val pipeline = HttpPipeline.builder(transport)
    .install(HttpErrorMapping.INSTANCE)
    .build()
```

`HttpPipeline.builder(transport)` does **not** install `HttpErrorMapping` by default.

### `TransportException`, `CallTimeoutException`, and `CallCancelledException`

- **`TransportException`**: raised for connection, DNS, TLS, peer-reset, read-timeout,
  protocol-violation, stream-I/O, or exhausted per-attempt timeout failures. Exposes
  `isRetryable: Boolean` (computed from the same classification as `Retry`'s default predicate,
  e.g. `false` for untrusted certificates, unverified peers, or protocol violations) and wraps the
  underlying `IOException` as `cause`.
- **`CallTimeoutException`**: raised when the overall `RequestOptions.timeout` deadline expires.
- **`CallCancelledException`**: raised when a call is cancelled or the calling thread is
  interrupted.

Earlier attempt failures and close failures suppressed during the call hang from
`getCause().getSuppressed()`, not from these wrappers.

### SPI Exceptions (`client` package)

Transports, hooks, interceptors, authenticators, and token credentials work with `IOException`
inside the pipeline SPI (`org.dexpace.sdk.core.client`), where the runtime translates them to
`SdkException` before returning to callers:

- **`client.NetworkException`** (`IOException`, `RetryClassifiable`): transport-level failure
  carrying `isRetryable: Boolean` (default `true`, `false` for terminal failures such as TLS
  certificate errors, protocol violations, or request-body length mismatches) and
  `mayHaveReachedServer: Boolean`. Arrives to callers as the `cause` of `TransportException`.
- **`client.DeadlineExceededException`** (`IOException`, `RetryClassifiable` with
  `isRetryable = false`): whole-call deadline expiration inside the pipeline; arrives to callers
  as the `cause` of `CallTimeoutException`.
- **`client.RetryClassifiable`**: interface exposing `isRetryable: Boolean` inspected by `Retry`.

---

## Common Types

### Headers

`Headers` is a plain immutable multi-map of HTTP headers with case-insensitive name lookup:

```kotlin
class Headers private constructor(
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
`toString()` redacts header values not on the safe allow-list.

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
(`?flag` and `?flag=` both occur in the wild), and equality is **order-sensitive** — pairs keep
their exact insertion order (even interleaved across repeated names) and two instances are equal
only if their ordered pair lists match.

**Role — building queries, not editing URLs.** `QueryParams` is an *origination* model: it
builds a query string from decoded names/values (for example, projecting an operation's inputs
into a request) and also feeds `RequestBody.form(QueryParams)`. It is **not** a
fidelity-preserving editor of an existing URL. `encode()` re-renders every parameter in canonical
form, so round-tripping an arbitrary URL through `parse` then `encode` can change the wire form
of parameters you never touched (`?flag` → `flag=`, reserved characters percent-encoded). Code
that must edit one parameter of an existing URL while leaving the rest byte-for-byte — such as
pagination strategies — uses `RequestExtensions.withQueryParameter(name, value)`, which edits the
raw query string directly instead of going through `encode()`.

**API:**

| Method           | Description                                                                   |
|------------------|-------------------------------------------------------------------------------|
| `get(name)`      | First value for the name, or `null` if absent (`""` for a value-less param)   |
| `values(name)`   | All values for the name (unmodifiable), or empty list                         |
| `contains(name)` | Whether any value is present for the name                                     |
| `names()`        | Immutable, first-occurrence-ordered set of distinct parameter names           |
| `entries()`      | Immutable `List<Map.Entry<String, String>>` of every pair in insertion order  |
| `size()`         | Total number of name-value pairs                                              |
| `isEmpty()`      | Whether there are no parameters                                               |
| `encode()`       | RFC 3986 query string (space → `%20`, literal `+` → `%2B`), no leading `?`    |
| `newBuilder()`   | Returns a pre-filled `Builder` for modification                               |

**Encoding.** `encode()` / `parse()` use **RFC 3986 query semantics** (via the internal
`PercentEncoding` helper): a space is `%20` (not `+`), and a literal `+` is `%2B` — it is **not**
read back as a space. For `application/x-www-form-urlencoded` request bodies (`+` for spaces),
pass a `QueryParams` instance to `RequestBody.form(fields)`. `parse(encode(...))` round-trips
names, values, and order; malformed percent-encoding falls back to raw text rather than throwing.
`toString()` redacts non-allowlisted query parameter values.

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

`MediaType` is a plain immutable class representing a parsed MIME type with optional parameters:

```kotlin
class MediaType private constructor(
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

`parse` throws `IllegalArgumentException` on a malformed type/subtype, keeps the first occurrence
of any repeated parameter, and skips unreadable trailing parameters; `of(type, subtype, params?)`
validates every part strictly. `toString()` round-trips with `parse` — parameter values that are
not bare RFC 7230 tokens are emitted as quoted-strings with proper escaping.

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
  caller decorators (call failures surface as unchecked `SdkException`, not checked `IOException`):

```kotlin
fun interface Sender {
    fun send(request: Request, options: RequestOptions): Response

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
**query**, **header**, or **body** — plus per-operation `options`, so generated code (and typed
pagination) never builds a URL by string concatenation.

```kotlin
interface OperationRequest {
    val method: Method
    val pathTemplate: String                 // "/pets/{petId}" or "/files/{+path}"; leading "/" optional
    val options: RequestOptions              // attached to Request.options; default RequestOptions.EMPTY

    fun pathParams(): Map<String, String>    // default emptyMap()
    fun queryParams(): QueryParams           // default empty
    fun headers(): Headers                   // default empty

    @Throws(IOException::class)
    fun body(serde: Serde): RequestBody?     // default null

    fun toRequest(baseUrl: String, serde: Serde): Request
}
```

Only `method` and `pathTemplate` are required; the projections and `options` default to empty, so
a parameterless operation overrides almost nothing.

**Assembly** (`toRequest(baseUrl, serde)`):

- **Path** — `{name}` encodes its `pathParams()` value as a single path segment (`/` → `%2F`);
  `{+name}` encodes each `/`-delimited segment separately while preserving literal `/` separators.
  Missing or empty values, and any assembled `.` or `..` path segment (including `%2e`/`%2E`),
  throw `IllegalArgumentException`.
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
- **Headers / body / method / options** — `body(serde)` encodes using the client's `Serde` (any
  `IOException` wraps in `SerializationException` with `mayHaveReachedServer = false`), `options`
  attach to `Request.options`, and `Request.build()` validates body/method compatibility.

```kotlin
class ListPets(private val limit: Int?) : OperationRequest {
    override val method = Method.GET
    override val pathTemplate = "/pets"
    override val options = RequestOptions.builder().operationName("ListPets").build()
    override fun queryParams() =
        QueryParams.builder().apply { limit?.let { set("limit", it.toString()) } }.build()
}

val request = ListPets(limit = 20).toRequest("https://api.example.com", serde)  // GET …/pets?limit=20
val response = sender.send(request)  // carries ListPets's Request.options automatically
```

---

## Design Decisions

### Bodies Over the SDK's I/O Abstraction

Request and response bodies are written to / read from the SDK's own Okio-inspired I/O
abstraction — `BufferedSink` for writes, `BufferedSource` for reads — rather than raw
`java.io.OutputStream` / `InputStream`. The motivation:

1. **Zero third-party I/O dependency in `sdk-core`**: `sdk-core` ships the I/O interfaces plus
   an internal JDK-backed `IoProvider` used by default; alternative adapters (such as Okio 3.x in
   `sdk-io-okio3`) opt in explicitly via `Io.installProvider(...)`.
2. **Segment-based buffering where it pays**: the abstraction provides zero-copy segment
   transfers (e.g. `writeAll`, non-consuming `peek()`) without forcing every transport onto a
   heavyweight type.
3. **A clean `java.io` bridge at the edges**: `BufferedSource.inputStream()` and
   `BufferedSink.outputStream()` adapt to the `java.io` surface that transports and callers
   already speak, so integration boundaries stay simple.

See [I/O Module](io.md) for the abstraction itself and the `IoProvider` seam.

### Immutable Models With Builders

All HTTP model classes use the same pattern:

- **Plain immutable class (not `data class`)**: avoids binary-incompatible `componentN` / `copy`
  methods and allows redacted `toString()` and custom equality (`Response` uses identity equality)
- **Private constructor**: forces use of the builder for validation
- **`newBuilder()`**: creates a pre-filled builder for modification without mutation
- **Nested `Builder`**: `Request.Builder`, `Response.Builder`, `Configuration.Builder`,
  `org.dexpace.sdk.core.client.ProxyOptions.Builder`, etc., implementing
  `org.dexpace.sdk.core.SdkBuilder<T>` (exposing `fun build(): T`). Shared runtime utilities live
  in their owning packages (for example `org.dexpace.sdk.core.client.ProxyOptions` and
  `org.dexpace.sdk.core.config.Clock`).

This pattern ensures models are always in a valid state, modifications produce new instances
(safe for concurrent use), and Java interop is clean.

### Single-Use vs Replayable Bodies

| Body type                                        | Replayable? | Why                                                                   |
|--------------------------------------------------|-------------|-----------------------------------------------------------------------|
| `RequestBody.create(bytes)`                      | Yes         | `ByteArray` is a flat copy, can be written many times                 |
| `RequestBody.create(content, mediaType)`         | Yes         | Strictly encodes once at construction into a byte array               |
| `RequestBody.encoded(serde, value, type)`        | Yes         | Encoded eagerly to `ByteArray` at construction                        |
| `RequestBody.form(fields)`                       | Yes         | Encoded once at construction into a byte array                        |
| `RequestBody.create(file)`                       | Yes         | Re-reads the file in chunks on each write (`FileRequestBody`)         |
| `RequestBody.create(input, contentLength)`       | No          | Always single-use (ignores `markSupported()`)                         |
| `ResponseBody.create(source)`                    | No          | `BufferedSource` is consumed on first read                            |
| `ResponseBody.EMPTY`                             | Yes         | Shared empty body; `isReplayable() == true`                           |
| `Response.buffer(maxBytes)`                      | Yes         | Copies body into memory up to `maxBytes` (`BodyTooLargeException` if larger) |

The single-use contract for stream-backed bodies is intentional: it avoids hidden buffering
costs and makes the consumption model explicit. When replay is needed, call
`toReplayable(maxBytes)` on a request body **before** the first write, or call
`response.buffer(maxBytes)` so the buffering cost is visible and bounded.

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

Path-template *substitution* (`/pets/{id}`, `/files/{+path}` + values → an encoded path) lands
with the `OperationRequest` SPI — see "Operation Input Projection" above. What remains
**deferred** is a *structured* URL model: a deconstructed `Url` value object and/or a move from
`java.net.URL` to `java.net.URI`. `URI` gives DNS-free equality natively (no `toExternalForm()`
workaround) and exposes the raw query and path, but touches every transport boundary. The
container choice (`URL` vs `URI` vs deconstructed) is best decided when richer path handling
(per-segment typing, matrix params) actually earns it; the template substitution above does not
require it.

---

## Usage Examples

### Building and sending a request

```kotlin
// Build a JSON POST request
val body = RequestBody.create(
    """{"name": "Alice", "email": "alice@example.com"}""",
    CommonMediaTypes.APPLICATION_JSON,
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
        val json = response.body.string()
        // parse json...
    } else {
        logger.error("Request failed: {} {}", response.status, response.reasonPhrase)
    }
}
```

### Form data submission

```kotlin
val fields = QueryParams.builder()
    .add("username", "alice")
    .add("password", "secret")
    .add("grant_type", "password")
    .build()
val body = RequestBody.form(fields)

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

| File                           | Package         | Visibility | Description                                                        |
|--------------------------------|-----------------|------------|--------------------------------------------------------------------|
| `Request.kt`                   | `http.request`  | public     | Plain immutable request class + `Request.Builder`                  |
| `RequestBody.kt`               | `http.request`  | public     | Abstract request body + factory methods (`create`, `form`, `encoded`) |
| `RequestExtensions.kt`         | `http.request`  | public     | `Request.withQueryParameter`                                       |
| `FileRequestBody.kt`           | `http.request`  | public     | Replayable file-backed request body                                |
| `MultipartBody.kt`             | `http.request`  | public     | Multipart form-data request body                                   |
| `RequestOptions.kt`            | `http.request`  | public     | Per-operation and per-call options (`timeout`, `attemptTimeout`, `maxRetries`, `security`, `operationName`, attributes) |
| `ObservedRequestBody.kt`       | `http.request`  | internal   | TeeSink-mirroring wrapper for non-replayable bodies                |
| `Method.kt`                    | `http.request`  | public     | HTTP method enum                                                   |
| `Response.kt`                  | `http.response` | public     | Plain immutable response class + `Response.Builder`                |
| `ResponseBody.kt`              | `http.response` | public     | Abstract response body over `BufferedSource` (`EMPTY`, `isReplayable`) |
| `ResponseExtensions.kt`        | `http.response` | public     | `throwOnError`, `decode`, `buffer`, `peek`                         |
| `ResponseHandler.kt`           | `http.response` | public     | `Response -> T` seam (`decoding`, `string`, `discarding`)          |
| `ParsedResponse.kt`            | `http.response` | public     | Lazy, memoized `Closeable` parsed-response wrapper                 |
| `Status.kt`                    | `http.response` | public     | Total HTTP status type (class) with `isSuccessful` / `isError`     |
| `SdkException.kt`              | `errors`        | public     | Unchecked root exception (`mayHaveReachedServer`)                  |
| `ErrorResponse.kt`             | `errors`        | public     | Connection-free failed-response snapshot (`decodeBodyOrNull`)      |
| `HttpException.kt`             | `errors`        | public     | Non-abstract base HTTP exception + `HttpException.from(response)`  |
| `HttpExceptions.kt`            | `errors`        | public     | `ClientErrorException`, `ServerErrorException`, and per-status subclasses |
| `TransportException.kt`        | `errors`        | public     | Caller-facing transport/wire/stream failure (`isRetryable`)        |
| `CallTimeoutException.kt`      | `errors`        | public     | Caller-facing whole-call deadline expiration                       |
| `CallCancelledException.kt`    | `errors`        | public     | Caller-facing call cancellation / thread interrupt                 |
| `Headers.kt`                   | `http.common`   | public     | Immutable multi-map + `Headers.Builder`                            |
| `QueryParams.kt`               | `http.common`   | public     | Immutable insertion-ordered query-pair list + builder              |
| `PercentEncoding.kt`           | `http.common`   | internal   | RFC 3986 URL-component percent-encoding                            |
| `MediaType.kt`                 | `http.common`   | public     | Parsed MIME type with charset extraction                           |
| `CommonMediaTypes.kt`          | `http.common`   | public     | Media type constants                                               |
| `Protocol.kt`                  | `http.common`   | public     | HTTP protocol version enum                                         |
| `BodyTooLargeException.kt`     | `http.common`   | public     | Bounded-read / `toReplayable` size limit exceeded (`IOException`)  |
| `OperationRequest.kt`          | `operation`     | public     | SPI: project operation inputs + `options` → `Request`              |
| `OperationRequestAssembler.kt` | `operation`     | internal   | Assembles a `Request` from an `OperationRequest`                   |
| `HttpTransport.kt`             | `client`        | public     | Low-level single-exchange transport SPI                            |
| `Sender.kt`                    | `client`        | public     | Caller-facing sync/async send seam                                 |
| `Call.kt`                      | `client`        | public     | Per-call state passed to hooks, auth, and transports               |
| `NetworkException.kt`          | `client`        | public     | SPI-level transport failure (`IOException`, `RetryClassifiable`)   |
| `DeadlineExceededException.kt` | `client`        | public     | SPI-level whole-call deadline expiration (`IOException`)           |
| `RetryClassifiable.kt`         | `client`        | public     | SPI-level retryability classification contract                     |
| `TransportFailures.kt`         | `client`        | public     | Shared pre-send checks and failure classification                  |
| `ProxyOptions.kt`              | `client`        | public     | Proxy configuration and environment parsing                        |
| `Clock.kt`                     | `config`        | public     | Monotonic / wall clock and sleep seam                              |
| `SdkBuilder.kt`                | `core` (root)   | public     | Generic `SdkBuilder<T>` interface                                  |
