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
  body owns consuming and closing it. The built-in `ResponseHandler.discarding()` drains and closes the
  body, and `ResponseHandler.string()` reads it as text. Neither looks at the status.
- **`ParsedResponse<out T>`** (same package). Pairs a raw `Response` with a `ResponseHandler<T>`
  and parses lazily, at most once (HTTP-44). `status`, `headers`, `reasonPhrase`, `protocol`, and
  `request` read the underlying response without touching the body. `value()` runs the handler on
  first call and memoizes the outcome, success or failure, behind a `ReentrantLock` (HTTP-45). It
  is `Closeable`, so a metadata-only caller can release the body without parsing. Build one with
  `Response.parseWith(handler)` or `ParsedResponse.of(response, handler)`.
- **`Response.throwOnError()`** (`ResponseExtensions.kt` in `sdk-core`). For a 4xx/5xx it throws
  the mapped `HttpException`, carrying a buffered copy of the error body (capped at 1 MiB). Every
  other status, including a 1xx and a 3xx that the `Redirect` plugin did not follow, comes back
  unchanged with its body intact. On its own it is therefore an error check, not a success check.
- **`Response.deserialize(serde, Class)` and `Response.deserialize(serde, TypeRef)`** (same file).
  Codec-neutral decoding against the core `Serde`. The body streams through `serde.deserializer`
  into the target type, and the response is closed afterwards, on success or failure. A missing
  body (`body == null`) raises a `SerdeException` naming the target type. A zero-length body is not
  missing: it goes to the deserializer like any other body (see "Design decisions" for what that
  means for a `204`). The `TypeRef` overload carries a parametric target such as `List<Model>`. It
  needs a `Serde` whose deserializer resolves generics: `JacksonSerde`'s deserializer overrides the
  `TypeRef` overloads to do so, and a format-agnostic deserializer throws `SerdeException` for a
  genuinely parametric `TypeRef`.
- **`jsonSuccessHandler(serde, type)`** (`org.dexpace.sdk.serde.jackson`, file
  `JsonResponseHandlers.kt`). The Jackson module's status-aware JSON handler and the reference
  behaviour for SERDE-27 and SERDE-28. It decodes only a 2xx and maps a 4xx/5xx through
  `throwOnError()`. On any other status it closes the response and throws a `SerdeException` that
  leads with the status and keeps the `ETag`/`Location` context. Generated code does not call it
  (see "Design decisions"), but the generated success guard below copies its non-2xx contract.
- **`Sender.send(request, options)` and `Sender.sendAsync(request, options)`**
  (`org.dexpace.sdk.core.client`). The caller-facing send seam implemented by `HttpPipeline`. It
  creates a single `Call` object (`CALL-1`), merges defaults with per-call `RequestOptions`, and
  runs the single engine for both blocking and async calls (`PIPE-41`, `PIPE-50`).
- **`OperationRequest.toRequest(baseUrl)`** (`org.dexpace.sdk.core.operation`). Assembles a
  `Request` from an operation's typed path/query/header/body projections, with no URL string
  surgery (SEAM-26, SEAM-27). Generated operations attach `params.operationName` onto
  `RequestOptions` via `options.newBuilder().operationName(params.operationName).build()` when the
  caller did not already set one.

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
     * Cooked tier: returns the decoded body, and the response is closed. Throws the mapped
     * HttpException on a 4xx/5xx, and a SerdeException naming the status on any other non-2xx
     * status (a 1xx, or a 3xx the Redirect plugin did not follow, such as a 304). Because this
     * operation's body is JSON, a 2xx with a missing or empty body also throws a SerdeException.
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
         * not throw until `value()`. `value()` decodes once. It throws the mapped HttpException
         * on a 4xx/5xx and a SerdeException naming the status on any other non-2xx status.
         * Because this operation's body is JSON, it also throws a SerdeException on a 2xx with a
         * missing or empty body.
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
    serde: Serde,
    private val baseUrl: String,
) : ModelService {
    // One stateless handler per operation, built once per service instance.
    private val retrieveHandler: ResponseHandler<Model> =
        successOnly(ResponseHandler { it.deserialize(serde, Model::class.java) })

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
        ): ParsedResponse<Model> {
            val callOptions = withOperationName(options, params.operationName)
            return sender.send(params.toRequest(baseUrl), callOptions).parseWith(retrieveHandler)
        }
    }
}

private fun withOperationName(
    options: RequestOptions,
    operationName: String?,
): RequestOptions =
    if (options.operationName != null || operationName == null) {
        options
    } else {
        options.newBuilder().operationName(operationName).build()
    }
```

### The success guard

Every handler sits behind one generated helper. `jsonSuccessHandler`'s 2xx check is a private
function inside `sdk-serde-jackson`, and nothing public in `sdk-core` rejects a 1xx or an
unfollowed 3xx, so the generator emits this function once per generated client module:

```kotlin
// GENERATED: illustrative target output, emitted once per generated client module.
internal fun <T> successOnly(decode: ResponseHandler<T>): ResponseHandler<T> =
    ResponseHandler { response ->
        // A 4xx/5xx throws the mapped HttpException, carrying a buffered copy of the error body.
        response.throwOnError()
        val status = response.status
        if (!status.isSuccessful) {
            // A 1xx, or a 3xx the Redirect plugin did not follow: a status condition, not a decode
            // failure. Capture the context before close() discards the response.
            val message =
                buildString {
                    append("HTTP ").append(status.code).append(" is not a success status for this operation")
                    response.headers.get(HttpHeaderName.ETAG)?.let { append("; ETag=").append(it) }
                    // Location can carry userinfo or a token: quote it redacted (XCUT-19).
                    response.headers.get(HttpHeaderName.LOCATION)?.let {
                        append("; Location=").append(UrlRedactor.redactUrlValue(it))
                    }
                }
            response.close()
            throw SerdeException(message)
        }
        decode.handle(response)
    }
```

The handler is chosen from the operation's success response, and every row goes through the guard:

| Success response | Generated handler |
|---|---|
| JSON body, non-parametric type | `successOnly(ResponseHandler { it.deserialize(serde, Model::class.java) })` |
| JSON body, parametric type | `successOnly(ResponseHandler { it.deserialize(serde, modelListType) })`, where `modelListType` is a field holding `object : TypeRef<List<Model>>() {}` |
| No body (e.g. `204`) | `successOnly(ResponseHandler.discarding())` |
| Text body | `successOnly(ResponseHandler.string())`, which is unbounded (see below) |

- **A declared 1xx or 3xx success is out of scope.** The guard accepts the 2xx range and nothing
  else, as SERDE-28 requires; no operation widens it. If an operation's spec declares a 1xx or 3xx
  success response (a `302` whose `Location` is the result, say), the generator reports the
  operation as unsupported instead of emitting it, because its outcome would depend on the pipeline
  rather than on the operation:
  - `HttpPipeline.builder(transport)` installs `Redirect` by default, which follows
    `301`/`302`/`307`/`308` responses carrying a `Location` header when the request method is in
    `Redirect.Builder.allowedMethods` (`GET` and `HEAD` by default) on both sync (`send`) and
    async (`sendAsync`) calls. A `GET` operation's handler therefore sees the redirect target's
    response, after an extra and possibly cross-origin request, and never the declared `302`. A
    `POST` that gets the same `302` is not followed, so it reaches the guard, which throws the
    status-naming `SerdeException`.
  - Nothing in `RequestOptions` currently disables redirect following for a single call:
    `RequestOptions` carries `timeout`, `attemptTimeout`, `maxRetries`, `security`,
    `operationName`, and typed `AttributeKey` attributes, and `Redirect` reads none of them.

  Supporting such an operation requires per-call redirect opt-out on `RequestOptions` or a
  dedicated pipeline with `Redirect` removed.
- **`TypeRef` built once.** The parametric row's `TypeRef` lives in a field next to the handler,
  not inside the lambda. Constructing one reflects on its generic superclass, and it must be
  created where the type argument is concrete.
- **Text is unbounded.** `ResponseHandler.string()` reads the whole body into one `String` with no
  size cap; its KDoc calls it unbounded. A generated text operation inherits that. A caller that
  expects a large text payload uses the raw tier, checks `status`, and streams
  `ParsedResponse.raw.body` itself instead of calling `value()`. A bounded or streaming text
  handler would be a runtime addition, and is a follow-up rather than part of this design.
- **Follow-up: a public guard in `sdk-core`.** If `sdk-core` exposed a status guard like this one
  next to `throwOnError()`, generated code would call it instead of emitting `successOnly`, and
  `jsonSuccessHandler` could share it. That is a runtime change outside this doc.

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

- **Every row sits behind one success guard built from the existing error-mapping API.** Each
  handler is `successOnly(decode)`. `throwOnError()` maps a 4xx/5xx, the guard rejects every other
  non-2xx status, and only then does the decoder run. What counts as success is therefore the same
  for every content type: a 2xx, and nothing else. Without the guard, the no-body and text rows
  would treat a 1xx or an unfollowed 3xx as success, because `throwOnError()` passes those through.
  Such a 3xx does reach the terminal handler. The default `Redirect` plugin follows only `GET`
  and `HEAD`, follows a `303` only when `followSeeOther(true)` is set, and stops after three hops. In
  each of those cases `Redirect` returns the 3xx as the result. Two concrete failures the guard
  prevents:
  - a generated no-body `PUT` that gets a `307` would return `Unit` for a write the server never
    performed;
  - a text `GET` with a conditional header that gets a `304` would return `""`.

  With the guard, every row meets SERDE-28: the body is decoded only on a 2xx, a 4xx/5xx throws the
  mapped exception with a buffered error body, and any other status throws a status-naming
  `SerdeException` that keeps `ETag`/`Location`. The JSON rows meet SERDE-27 through
  `Response.deserialize`, given a `Deserializer` that honours its contract (see the next decision),
  with one gap in the missing-body clause. A missing (`null`) body raises a `SerdeException` naming
  the target type. A zero-length body does not: both reference transports deliver a `204` as an
  empty, non-null body, so it reaches the deserializer, and `JacksonSerde` rejects it with a
  `DeserializationException` (a `SerdeException`) for end-of-input that does not name the target
  type. `jsonSuccessHandler` has the same gap, because it too checks only for a `null` body.
  Treating an empty body as missing, in `Response.deserialize` and the Jackson handlers alike, is a
  runtime follow-up outside this doc.

  Because each row is a single handler, it runs once inside `value()`'s locked, memoized section,
  so the single-use body is read at most once. A thrown `HttpException` or `SerdeException` is
  memoized too, and `value()` re-throws it on every later call (HTTP-44). The error body on an
  `HttpException` is a buffered copy, so it stays readable after the response closes. A caller that
  wants a typed error envelope decodes it with
  `HttpException.deserializeBodyOrNull(serde.deserializer, ApiError::class.java)`. Per-operation typed error
  subclasses (the `HttpException.payload` slot described in `docs/http.md`) are out of scope here.

- **The JSON rows are codec-neutral; they do not call `jsonSuccessHandler`.** That handler lives in
  `sdk-serde-jackson`, and its parametric overload takes a `JacksonSerde` and a Jackson
  `TypeReference`. Calling it would make every generated JSON service depend on Jackson. That runs
  against the generator guidance already on `main`:
  - `docs/refs-comparison.md` says codegen emits through a serde abstraction and does not hardcode
    Jackson into templates ("Pluggable serde", in its code-generation recommendation), and lists a
    hardcoded serde library among the things that should never appear in our generator ("What to
    Avoid" #5);
  - in `docs/openai-java-deep-dive.md`, recommendation B1 keeps the Jackson mapping behind the
    `Serde` SPI, and B4 says to emit union deserializers against `Serde`, not Jackson;
  - the product spec (§1) has consumers bring their own JSON library.

  The generated rows instead decode through `Response.deserialize(serde, …)` against whatever core
  `Serde` the client is configured with. The service tree threads that one `Serde` to every node
  (see [sub-service-tree.md](sub-service-tree.md)). This has three consequences:
  - A parametric success type (`List<Model>`) needs a `Serde` whose deserializer resolves generics.
    `JacksonSerde` does. With a format-agnostic deserializer, that operation fails with a
    `SerdeException` when it decodes, not when the client is built.
  - On a missing (`null`) body, `Response.deserialize` throws before it closes the response.
    Nothing leaks: closing a response with no body is a no-op (HTTP-43), and the cooked tier's
    `use {}` and the raw caller's close run anyway. A zero-length body takes the normal path and is
    closed in its `finally`.
  - `Response.deserialize` relies on the `Deserializer` contract: decode failures surface as
    `DeserializationException`, and a stream-read `IOException` propagates unwrapped. The Jackson
    handlers additionally wrap any other exception a non-conforming deserializer throws; the
    generated rows do not.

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

- **Per-call options reach the pipeline in every tier.** Every generated method takes
  `options: RequestOptions` and passes it to `Sender.send(request, options)` (or
  `Sender.sendAsync(request, options)`). The no-options forms pass `RequestOptions.EMPTY`, the
  SDK's "override nothing" value. The pipeline merges defaults with per-call options once at call
  entry (`CALL-1`, `PIPE-48`) and makes them immutable on the `Call` object handed to every hook,
  interceptor, authenticator, and transport (`Retry` honours `maxRetries`, the engine enforces
  `timeout` and `attemptTimeout`, `Auth` reads `security`, and `Tracing`/events read
  `operationName`).

- **The injected `Sender` is the client's `HttpPipeline`.** Generated services hold a `Sender`,
  and the root client hands them its configured pipeline. Whatever plugins that pipeline is built
  with (`Redirect`, `Retry`, `Auth`, `Tracing`, `Logging`, `Monitor`, …) apply to every generated call, and
  the generated code never touches the raw transport.

- **Requests come from `OperationRequest.toRequest(baseUrl)`.** The params class implements
  `OperationRequest`, so path, query, header, and body placement is typed and the URL is assembled
  by the runtime. There is no context promotion chain: `operationName` travels on
  `RequestOptions`. #466 may move body encoding out of the params class and into assembly against
  the client's `Serde` (`toRequest(baseUrl, serde)`). The generated dispatch line would then pass
  the node's serde, but the public tier and overload shape do not change.

- **`Closeable` + `use {}` + KDoc, no `@MustBeClosed`.** The raw tier hands the caller an open
  `ParsedResponse`. Callers close it with Kotlin `use {}` or Java try-with-resources, and the KDoc
  says they must. Generated code does not add an Error Prone `@MustBeClosed` annotation or any other
  lint dependency. Only the raw tier transfers ownership: a raw caller who reads metadata and
  forgets to close leaks the connection, while the cooked tier cannot leak.

- **Async mirror over `Sender.sendAsync`.** A `ModelServiceAsync` returns
  `CompletableFuture<Model>` (cooked) and `CompletableFuture<ParsedResponse<Model>>` (raw). It
  dispatches directly through `Sender.sendAsync(request, options)` on the same `Sender` (the
  client's `HttpPipeline`) — there is no separate async pipeline or async transport SPI. The same
  guarded handler is reused, and three constraints apply:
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
  `discarding()` and `string()` handlers.
- `org.dexpace.sdk.core.http.response.ParsedResponse`: lazy, memoized, `Closeable`;
  `ParsedResponse.of(...)` and `Response.parseWith(...)` build it.
- `org.dexpace.sdk.core.http.response.throwOnError`, `deserialize`, and `HttpException.deserializeBodyOrNull`
  (`ResponseExtensions.kt`): error mapping, codec-neutral decoding, and typed error-body decoding.
- `org.dexpace.sdk.core.serde.Serde` and `TypeRef`: the codec-neutral decoding seam and the
  parametric type capture.
- `org.dexpace.sdk.core.http.response.Status`, `org.dexpace.sdk.core.http.common.HttpHeaderName`,
  and `org.dexpace.sdk.core.serde.SerdeException`: what the generated `successOnly` guard uses.
- `org.dexpace.sdk.serde.jackson.jsonSuccessHandler` (`sdk-serde-jackson`): the Jackson
  status-aware handler whose non-2xx contract the guard copies. Generated code does not call it.
- `org.dexpace.sdk.core.http.pipeline.plugins.Redirect`: why an unfollowed 3xx can reach the
  handler, and why a declared 3xx success is out of scope.
- `org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping`: the plugin the generated pipeline
  must not install.
- `org.dexpace.sdk.core.client.Sender`: the `send` / `sendAsync` seam the tiers dispatch through.
- `org.dexpace.sdk.core.http.pipeline.HttpPipeline`: the configured pipeline implementing `Sender`
  (`PIPE-41`, `PIPE-50`).
- `org.dexpace.sdk.core.http.request.RequestOptions`: per-call overrides including `operationName`;
  `RequestOptions.EMPTY`.
- `org.dexpace.sdk.core.operation.OperationRequest`: `toRequest(baseUrl)`.

## Issue mapping

Refs #55. This doc specifies the shape the issue asks for. The issue's acceptance criteria (tiers
generated, a test) need the generator. Its tests should cover, with a stub `Sender`:

- cooked decodes once;
- raw reads headers without decoding;
- raw then `value()` reads the body once;
- a raw 4xx does not throw until `value()`;
- a no-body or text operation that receives an unfollowed `307` or a `304` throws a
  `SerdeException` naming the status (from the cooked call, and from the raw tier's `value()`);
- a JSON operation that receives a `200` with a missing (`null`) body throws a `SerdeException`
  naming the target type;
- a JSON operation that receives a `204` with a zero-length body, as both reference transports
  deliver it, throws a `SerdeException` (today a `DeserializationException` that does not name the
  target type; see the SERDE-27 gap above);
- per-call options (including `operationName`) reach the `Sender`.
