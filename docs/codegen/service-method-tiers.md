# Two-tier raw/cooked service methods

> Design doc, not normative (see [README.md](README.md)). The Kotlin here is illustrative
> **target generator output**; the build does not compile it.

## Problem

A caller of a typed operation wants two different things at different times:

- Usually, the parsed body. `client.models().retrieve(params)` should return a typed `Model`, with
  error responses already turned into exceptions and the body consumed and closed.
- Sometimes, only the response metadata: the status code, an `ETag`, a `Retry-After`, a request
  id. Conditional requests, cache validation, and existence checks need these without paying for
  deserialization. Forcing a full parse to read one header is wasteful, and on a large or hostile
  payload it is an unbounded allocation.

One method signature cannot serve both. Emitting only the cooked method strands the
metadata-only caller, and emitting only a raw method makes the common case verbose. openai-java
answers this with a parallel `withRawResponse()` view of each service (`ModelServiceImpl.kt`): every
operation exists in a cooked tier and a raw tier. `docs/openai-java-deep-dive.md` records this as
recommendation B6; this doc pins down how the two tiers compose on our runtime.

## What the runtime already provides

The seams both tiers dispatch against all ship on `main`:

- **`ResponseHandler<out T>`** (`org.dexpace.sdk.core.http.response`). A `fun interface` whose
  `handle(response: Response): T` maps a raw `Response` to a typed value. A handler that reads the
  body owns consuming and closing it. The three built-in handlers — `ResponseHandler.decoding(serde, type)`,
  `ResponseHandler.string()`, and `ResponseHandler.discarding()` — all enforce a 2xx status
  (`status.isSuccessful`), throwing `HttpException.from(response)` (and closing the response) for
  any status outside 2xx (4xx/5xx produce the matching typed subclass; 1xx and unfollowed 3xx
  produce a plain `HttpException` carrying `ErrorResponse`).
- **`ParsedResponse<out T>`** (same package). Pairs a raw `Response` with a `ResponseHandler<T>`
  and parses lazily, at most once (HTTP-44). `status`, `headers`, `reasonPhrase`, `protocol`, and
  `request` read the underlying response without touching the body. `value()` runs the handler on
  first call and memoizes the outcome, success or converted failure (`SdkException`), behind a
  `ReentrantLock` (HTTP-45). It is `Closeable`, so a metadata-only caller can release the body
  without parsing. Build one with `Response.parseWith(handler)` or `ParsedResponse.of(response, handler)`.
- **`Response.throwOnError()`** (`ResponseExtensions.kt` in `sdk-core`). For a 4xx/5xx it throws
  `HttpException.from(this)`, carrying a buffered `ErrorResponse` snapshot (capped at
  `ErrorResponse.DEFAULT_MAX_BODY_BYTES`, 1 MiB). Every other status, including a 1xx and a 3xx
  that the `Redirect` plugin did not follow, comes back unchanged with its body intact.
- **`Response.decode(serde, TypeRef)`** (same file). Codec-neutral decoding against the core
  `Serde`. Any status outside 2xx throws `HttpException.from(this)`. Otherwise, an empty body
  (checked via `BufferedSource.isExhausted()`, including `204`) closes the response and throws
  `DeserializationException` naming the status, method, request origin, and target type; non-empty
  bodies stream through `serde.decode(inputStream, type)` and the response is closed on every path.
  Every `Serde` implementation resolves full generic `TypeRef` targets (`SERDE-3`, `SERDE-13`).
- **`Sender.send(request, options)` and `Sender.sendAsync(request, options)`**
  (`org.dexpace.sdk.core.client`). The caller-facing send seam implemented by `HttpPipeline`. It
  creates a single `Call` object (`CALL-1`), merges pipeline defaults with `request.options` and
  per-call `RequestOptions`, and runs the single engine for both blocking and async calls
  (`PIPE-41`, `PIPE-50`).
- **`OperationRequest.toRequest(baseUrl, serde)`** (`org.dexpace.sdk.core.operation`). Assembles a
  `Request` from an operation's typed path/query/header/body projections — encoding bodies against
  the client's `Serde` and attaching `OperationRequest.options` (`operationName`, `security`,
  timeouts, retry budget, attributes) onto `Request.options` — with no URL string surgery
  (SEAM-26, SEAM-27).

Error mapping and decoding are not pipeline plugins in this design. They compose at the
generated-service layer as one `ResponseHandler`, so the pipeline keeps returning a raw
`Response`.

## Generated shape

Each operation is generated in two tiers behind one service interface. The **raw tier** returns a
`ParsedResponse<T>`; the **cooked tier** returns `T`. The cooked tier delegates to the raw tier:
it calls `value()` inside `use {}`.

`ModelRetrieveParams` is the generated params class. It implements `OperationRequest` and has a
builder; its field representation belongs to the model layer and is not specified here.

### Service interface

```kotlin
// GENERATED: illustrative target output.
public interface ModelService {
    /**
     * Cooked tier: returns the decoded body, and the response is closed. Throws an HttpException
     * (typed subclass on 4xx/5xx, plain HttpException on 1xx or unfollowed 3xx) for any status
     * outside 2xx. Because this operation's body is JSON, a 2xx with an empty body throws a
     * DeserializationException naming the target type.
     */
    public fun retrieve(
        params: ModelRetrieveParams,
        options: RequestOptions,
    ): Model

    public fun retrieve(params: ModelRetrieveParams): Model = retrieve(params, RequestOptions.EMPTY)

    // Convenience overloads follow the rules in operation-overloads.md.

    /** The raw tier of this service. */
    public fun withRawResponse(): WithRawResponse

    public interface WithRawResponse {
        /**
         * Raw tier: returns the response without decoding it, whatever its status. The caller
         * owns closing it. Reading `status` or `headers` never throws, and an error status does
         * not throw until `value()`. `value()` decodes once. It throws an HttpException for any
         * status outside 2xx, and because this operation's body is JSON, throws a
         * DeserializationException on a 2xx with an empty body.
         */
        public fun retrieve(
            params: ModelRetrieveParams,
            options: RequestOptions,
        ): ParsedResponse<Model>

        public fun retrieve(params: ModelRetrieveParams): ParsedResponse<Model> =
            retrieve(params, RequestOptions.EMPTY)
    }
}
```

### Service implementation

```kotlin
// GENERATED: illustrative target output.
internal class ModelServiceImpl(
    private val sender: Sender, // the client's HttpPipeline
    private val serde: Serde,
    private val baseUrl: String,
) : ModelService {
    // One stateless handler per operation, built once per service instance.
    private val retrieveHandler: ResponseHandler<Model> =
        ResponseHandler.decoding(serde, TypeRef.of(Model::class.java))

    // Eager: the raw tier is stateless, cheap to allocate, and every cooked call uses it.
    private val raw: WithRawResponseImpl = WithRawResponseImpl()

    override fun withRawResponse(): ModelService.WithRawResponse = raw

    override fun retrieve(
        params: ModelRetrieveParams,
        options: RequestOptions,
    ): Model = raw.retrieve(params, options).use { it.value() }

    private inner class WithRawResponseImpl : ModelService.WithRawResponse {
        override fun retrieve(
            params: ModelRetrieveParams,
            options: RequestOptions,
        ): ParsedResponse<Model> =
            sender.send(params.toRequest(baseUrl, serde), options).parseWith(retrieveHandler)
    }
}
```

### Choosing the handler

Every built-in `ResponseHandler` enforces 2xx natively through `HttpException.from(response)`, so
generated code needs no custom status wrapper:

| Success response | Generated handler |
|---|---|
| JSON body, non-parametric type | `ResponseHandler.decoding(serde, TypeRef.of(Model::class.java))` |
| JSON body, parametric type | `ResponseHandler.decoding(serde, modelListType)`, where `modelListType` is a field holding `TypeRef.listOf(TypeRef.of(Model::class.java))` (or `typeRef<List<Model>>()`) |
| No body (e.g. `204`) | `ResponseHandler.discarding()` |
| Text body | `ResponseHandler.string()`, which is unbounded (see below) |

- **A declared 1xx or 3xx success is out of scope.** The built-in handlers accept the 2xx range
  and nothing else, as SERDE-28 requires; no operation widens it. If an operation's spec declares a
  1xx or 3xx success response (a `302` whose `Location` is the result, say), the generator reports
  the operation as unsupported instead of emitting it, because its outcome would depend on the
  pipeline rather than on the operation:
  - `HttpPipeline.builder(transport)` installs `Redirect` by default, which follows
    `301`/`302`/`307`/`308` responses carrying a `Location` header when the request method is in
    `Redirect.Builder.allowedMethods` (`GET` and `HEAD` by default) on both sync (`send`) and
    async (`sendAsync`) calls. A `GET` operation's handler therefore sees the redirect target's
    response, after an extra and possibly cross-origin request, and never the declared `302`. A
    `POST` that gets the same `302` is not followed, so it reaches the handler, which throws a
    plain `HttpException` carrying its `ErrorResponse`.
  - Nothing in `RequestOptions` currently disables redirect following for a single call:
    `RequestOptions` carries `timeout`, `attemptTimeout`, `maxRetries`, `security`,
    `operationName`, and typed `AttributeKey` attributes, and `Redirect` reads none of them.

  Supporting such an operation requires per-call redirect opt-out on `RequestOptions` or a
  dedicated pipeline with `Redirect` removed.
- **`TypeRef` built once.** The parametric row's `TypeRef` lives in a field next to the handler,
  not inside a per-call lambda. Use `TypeRef.listOf` / `TypeRef.mapOf` / `TypeRef.parameterized`,
  or capture a concrete type at the call site with `typeRef<...>()` / `object : TypeRef<...>() {}`.
- **Text is unbounded.** `ResponseHandler.string()` reads the whole body into one `String` with no
  size cap; its KDoc calls it unbounded. A generated text operation inherits that. A caller that
  expects a large text payload uses the raw tier, checks `status`, and streams
  `ParsedResponse.raw.body` itself instead of calling `value()`. A bounded or streaming text
  handler would be a runtime addition, and is a follow-up rather than part of this design.

### Caller experience

```kotlin
// Cooked: the common case.
val model: Model = client.models().retrieve(params)

// Cooked, with per-call overrides for this one call.
val withOverrides: Model =
    client.models().retrieve(
        params,
        RequestOptions.builder().timeout(Duration.ofSeconds(30)).maxRetries(0).build(),
    )

// Raw: read metadata and never decode.
client.models().withRawResponse().retrieve(params).use { raw ->
    if (raw.status.code == 404) return@use // no exception, nothing decoded
    val etag: String? = raw.headers.get(HttpHeaderName.ETAG)
}

// Raw: read a header, then decode once.
val decoded: Model =
    client.models().withRawResponse().retrieve(params).use { raw ->
        val requestId: String? = raw.headers.get(HttpHeaderName.X_REQUEST_ID)
        raw.value() // the handler runs here, once
    }
```

## Design decisions

- **Every row uses the built-in 2xx-enforcing handlers.** `ResponseHandler.decoding`,
  `ResponseHandler.string()`, and `ResponseHandler.discarding()` all check `status.isSuccessful`
  before consuming the body and throw `HttpException.from(response)` otherwise, closing the
  response on every path. What counts as success is therefore the same for every content type: a
  2xx, and nothing else. Because the default `Redirect` plugin follows only `GET` and `HEAD`,
  follows a `303` only when `followSeeOther(true)` is set, and stops after three hops, an
  unfollowed 3xx can reach the terminal handler; the built-in 2xx guard prevents a no-body `PUT`
  that gets a `307` from returning `Unit`, or a conditional text `GET` that gets a `304` from
  returning `""`.

  With `Response.decode`, every JSON row meets SERDE-27 and SERDE-28: non-2xx statuses throw
  `HttpException` carrying `ErrorResponse`, an empty body (checked via `isExhausted()`, including
  `204`) closes the response and throws `DeserializationException` naming the status, origin, and
  target type, and I/O failures surface as `SdkException`.

  Because each row is a single handler, it runs once inside `value()`'s locked, memoized section,
  so the single-use body is read at most once. A thrown `HttpException` or `SerdeException` (and
  any converted `SdkException`) is memoized too, and `value()` re-throws it on every later call
  (HTTP-44). The `ErrorResponse` snapshot on `HttpException` holds a buffered copy of the error
  body, so it stays readable after the response closes. A caller that wants a typed error envelope
  decodes it with `e.response.decodeBodyOrNull(serde, TypeRef.of(ApiError::class.java))`.

- **Service dispatch codes against core `Serde`, while generated models tie an SDK to one codec.**
  Generated service classes accept and thread the core `Serde` interface and decode via
  `ResponseHandler.decoding(serde, typeRef)` (`Response.decode`), never naming a Jackson-specific
  handler class. At the same time, generated DTO models necessarily carry codec-specific
  annotations (JSON field names, polymorphic type-id discriminators, creator metadata) and rely on
  that codec's registered support for `Tristate`, `JsonField`, and `OpenEnum`. The `Serde` seam
  keeps `sdk-core` and service wiring decoupled from any single JSON library, but a generated
  client artifact as a whole is bound to the codec its models target.

- **The cooked tier delegates to the raw tier, never the reverse.** The generator emits one
  dispatch path per operation, in the raw tier. The cooked method is always
  `raw.op(params, options).use { it.value() }`, so the two tiers cannot drift. `use` closes the
  response even when `value()` throws. The handler has usually closed it already, and
  `Response.close()` is idempotent (HTTP-43), so the second close is harmless.

- **The raw tier defers error mapping to `value()`.** The raw tier returns a `ParsedResponse` for
  every status and does not throw on a 4xx/5xx itself. The raw tier exists to read status and
  headers without decoding: an existence check that branches on `404`, or a conditional `GET` that
  gets `304`. The handler that maps the error is also the one that decodes the success, so deferring
  keeps one fused handler and one pass over the body. openai-java chooses the opposite: its raw tier
  runs the error handler before returning. The cost of deferring is that a raw caller who reads
  headers and never calls `value()` does not see an exception for an error status. Every generated
  raw method's KDoc says so. The cooked tier is unaffected, because it calls `value()` immediately.
  One interaction to keep: if the injected pipeline installs `HttpErrorMapping`, a 4xx/5xx fails the
  call before the raw tier sees it (`send` throws, or `sendAsync` completes exceptionally), and raw
  errors become eager. The generated client therefore builds its pipeline without
  `HttpErrorMapping`, and rejects or strips it from a caller-supplied pipeline.
  `HttpPipeline.builder(transport)` installs only `Redirect` and `Retry` by default.

- **Per-operation and per-call options merge cleanly in the pipeline.** Per-operation defaults
  (`operationName`, `security`, timeouts, retry budget, attributes) live on
  `OperationRequest.options`, which `toRequest(baseUrl, serde)` attaches to `Request.options`.
  Every generated method also takes `options: RequestOptions` and passes it to
  `Sender.send(request, options)` (or `Sender.sendAsync(request, options)`). The no-options forms
  pass `RequestOptions.EMPTY`, the SDK's "override nothing" value. The pipeline merges pipeline
  defaults, `request.options`, and per-call options once at call entry (`CALL-1`, `PIPE-48`) and
  makes them immutable on the `Call` object handed to every hook, interceptor, authenticator, and
  transport.

- **The injected `Sender` is the client's `HttpPipeline`.** Generated services hold a `Sender`,
  and the root client hands them its configured pipeline. Whatever plugins that pipeline is built
  with (`Redirect`, `Retry`, `RateLimit`, `Auth`, `Tracing`, `Logging`, `Decompression`,
  `Monitor`, …) apply to every generated call, and the generated code never touches the raw
  transport.

- **Requests come from `OperationRequest.toRequest(baseUrl, serde)`.** The params class implements
  `OperationRequest`, so path, query, header, and body placement is typed, body encoding uses the
  client's `Serde` at assembly time (`body(serde)`), per-operation metadata rides on `options`,
  and the URL is assembled by the runtime without string surgery.

- **`Closeable` + `use {}` + KDoc, no `@MustBeClosed`.** The raw tier hands the caller an open
  `ParsedResponse`. Callers close it with Kotlin `use {}` or Java try-with-resources, and the KDoc
  says they must. Generated code does not add an Error Prone `@MustBeClosed` annotation or any other
  lint dependency. Only the raw tier transfers ownership: a raw caller who reads metadata and
  forgets to close leaks the connection, while the cooked tier cannot leak.

- **Async mirror over `Sender.sendAsync`.** A `ModelServiceAsync` returns
  `CompletableFuture<Model>` (cooked) and `CompletableFuture<ParsedResponse<Model>>` (raw). It
  dispatches directly through `Sender.sendAsync(request, options)` on the same `Sender` (the
  client's `HttpPipeline`) — there is no separate async pipeline or async transport SPI. The same
  handler is reused, and three constraints apply:
  - The pipeline excludes `HttpErrorMapping`, for the same reason as the sync tier: with it, a
    4xx/5xx completes the future exceptionally, so the raw future never delivers a
    `ParsedResponse`.
  - The raw future completes with an undecoded `ParsedResponse`, and decoding happens when the
    caller calls `value()`, on the caller's thread.
  - The cooked tier can use `Sender.sendAsync(request, handler, options)`, which runs the handler
    on the completion executor, closes the response on every exit, propagates cancellation into the
    in-flight call, and closes any response delivered after the returned future has already been
    settled (`ASYNC-5`). Callers should supply a blocking-capable executor when handlers parse
    streams.

## Runtime references

- `org.dexpace.sdk.core.http.response.ResponseHandler`: the `Response -> T` seam, with the built-in
  2xx-enforcing `decoding(serde, type)`, `discarding()`, and `string()` handlers.
- `org.dexpace.sdk.core.http.response.ParsedResponse`: lazy, memoized, `Closeable`;
  `ParsedResponse.of(...)` and `Response.parseWith(...)` build it.
- `org.dexpace.sdk.core.http.response.ResponseExtensions` (`throwOnError`, `decode`): error mapping
  and codec-neutral decoding.
- `org.dexpace.sdk.core.errors.HttpException` and `ErrorResponse` (`decodeBodyOrNull`): typed HTTP
  error exceptions and repeatable error-body decoding.
- `org.dexpace.sdk.core.serde.Serde` and `TypeRef`: the codec-neutral encoding/decoding seam and
  parametric type capture.
- `org.dexpace.sdk.core.http.pipeline.plugins.Redirect`: why an unfollowed 3xx can reach the
  handler, and why a declared 3xx success is out of scope.
- `org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping`: the plugin the generated pipeline
  must not install.
- `org.dexpace.sdk.core.client.Sender`: the `send` / `sendAsync` seam the tiers dispatch through.
- `org.dexpace.sdk.core.http.pipeline.HttpPipeline`: the configured pipeline implementing `Sender`
  (`PIPE-41`, `PIPE-50`).
- `org.dexpace.sdk.core.http.request.RequestOptions`: per-operation and per-call options including
  `operationName`; `RequestOptions.EMPTY`.
- `org.dexpace.sdk.core.operation.OperationRequest`: `options`, `body(serde)`, and
  `toRequest(baseUrl, serde)`.

## Issue mapping

Refs #55. This doc specifies the shape the issue asks for. The issue's acceptance criteria (tiers
generated, a test) need the generator. Its tests should cover, with a stub `Sender`:

- cooked decodes once;
- raw reads headers without decoding;
- raw then `value()` reads the body once;
- a raw 4xx does not throw until `value()`;
- a no-body, text, or JSON operation that receives an unfollowed `307` or a `304` throws an
  `HttpException` (from the cooked call, and from the raw tier's `value()`);
- a JSON operation that receives a `200` or `204` with an empty body throws a
  `DeserializationException` naming the status, origin, and target type;
- per-operation options (`OperationRequest.options`) and per-call options reach the `Sender`.
