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
  body owns consuming and closing it.
- **`ParsedResponse<out T>`** (same package). Pairs a raw `Response` with a `ResponseHandler<T>`
  and parses lazily, at most once (HTTP-44). `status`, `headers`, `message`, `protocol`, and
  `request` read the underlying response without touching the body. `value()` runs the handler on
  first call and memoizes the outcome, success or failure, behind a `ReentrantLock` (HTTP-45). It
  is `Closeable`, so a metadata-only caller can release the body without parsing. Build one with
  `Response.parsedWith(handler)` or `ParsedResponse.of(response, handler)`.
- **`jsonHandlerOrThrow(serde, type)`** (`org.dexpace.sdk.serde.jackson`, file
  `JsonResponseHandler.kt`). The status-aware JSON handler (SERDE-27, SERDE-28). On a 2xx it streams
  the body through the deserializer into the target type. On a 4xx/5xx it throws the mapped
  `HttpException` subclass via `Response.throwOnError()`, carrying a buffered copy of the error body
  (capped at 1 MiB). On any other status (1xx, an unfollowed 3xx such as `304`) it closes the
  response and throws a `SerdeException` that names the status and keeps the `ETag`/`Location`
  context. A bodyless 2xx raises a `SerdeException` naming the target type. The response is closed
  on every path. The `Class` overload takes the core `Serde`; the `TypeReference` overload (for
  parametric targets such as `List<Model>`) takes `JacksonSerde`.
- **`Response.throwOnError()`** (`ResponseExtensions.kt` in `sdk-core`). Returns a non-error
  response unchanged and throws the mapped `HttpException`, with a buffered error body, for a
  4xx/5xx. This is the building block for non-JSON handlers.
- **`HttpClient.execute(request, options)`** (`org.dexpace.sdk.core.client`). The transport SPI's
  per-call overload. `HttpPipeline` implements `HttpClient` and routes `execute(request, options)`
  into `send(request, options)`, so a configured pipeline stands in for the transport and threads
  the options to every step and the terminal dispatch (PIPE-13).
- **`OperationParams.toRequest(baseUrl)`** (`org.dexpace.sdk.core.operation`). Assembles a
  `Request` from an operation's typed path/query/header/body projections, with no URL string
  surgery (SEAM-26, SEAM-27).

None of this lives in `http.pipeline`. Error mapping and decoding compose at the generated-service
layer as one `ResponseHandler`, not as pipeline stages, so the pipeline keeps returning a raw
`Response`.

## Generated shape

Each operation is generated in two tiers behind one service interface. The **raw tier** returns a
`ParsedResponse<T>`; the **cooked tier** returns `T`. The cooked tier delegates to the raw tier:
it calls `value()` inside `use {}`.

`ModelRetrieveParams` is the generated params class. It implements `OperationParams` and has a
builder; its field representation belongs to the model layer and is not specified here.

### Service interface

```kotlin
// GENERATED: illustrative target output.
public interface ModelService {
    /**
     * Cooked tier: returns the decoded body. The response is closed, and a 4xx/5xx has
     * already been thrown as the mapped HttpException.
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
         * owns closing it. `value()` decodes once, and throws the mapped HttpException on a
         * 4xx/5xx; reading `status` or `headers` never throws.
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
    private val http: HttpClient, // the client's HttpPipeline
    serde: Serde,
    private val baseUrl: String,
) : ModelService {
    // One stateless handler per operation, built once per service instance.
    private val retrieveHandler: ResponseHandler<Model> = jsonHandlerOrThrow(serde, Model::class.java)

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
        ): ParsedResponse<Model> = http.execute(params.toRequest(baseUrl), options).parsedWith(retrieveHandler)
    }
}
```

The handler is chosen from the operation's success response:

| Success response | Generated handler |
|---|---|
| JSON body, non-parametric type | `jsonHandlerOrThrow(serde, Model::class.java)` |
| JSON body, parametric type | `jsonHandlerOrThrow(jacksonSerde, object : TypeReference<List<Model>>() {})` |
| No body (e.g. `204`) | `ResponseHandler { ResponseHandler.empty().handle(it.throwOnError()) }` |
| Text body | `ResponseHandler { ResponseHandler.string().handle(it.throwOnError()) }` |

Both `jsonHandlerOrThrow` overloads live in `sdk-serde-jackson`, so generated JSON services
depend on that module. The `TypeReference` overload takes a `JacksonSerde`, so a service with a
parametric success type is constructed with one. Moving the status-aware handler to a
codec-neutral home would be a runtime change and is outside this doc.

### Caller experience

```kotlin
// Cooked: the common case.
val model: Model = client.models().retrieve(params)

// Cooked, with per-call overrides for this one call.
val patient: Model =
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

- **Reuse the existing status-aware handler instead of inventing an error mapper.**
  `jsonHandlerOrThrow` already fuses the 2xx check, the 4xx/5xx mapping, and the streaming decode
  into one `ResponseHandler`, and it meets SERDE-27/28, including the bodyless-2xx case. Because it
  is a single handler, it runs once inside `value()`'s locked, memoized section, so the single-use
  body is read at most once. A thrown `HttpException` is memoized too, and `value()` re-throws it on
  every later call (HTTP-44). The error body on that exception is a buffered copy, so it stays
  readable after the response closes. A caller that wants a typed error envelope decodes it with
  `HttpException.bodyAs(serde.deserializer, ApiError::class.java)`. Per-operation typed error
  subclasses (the `HttpException.value` slot described in `docs/http.md`) are out of scope here.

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
  One interaction to keep: if the injected pipeline installs `ThrowOnHttpErrorStep`, a 4xx/5xx
  throws from `execute` before the raw tier sees it, and raw errors become eager. The generated
  client therefore builds its pipeline without that step. `HttpPipeline.standard(...)` (redirect,
  retry, instrumentation) does not include it.

- **Per-call options reach the transport in every tier.** Every generated method takes
  `options: RequestOptions` and passes it to `HttpClient.execute(request, options)`. The
  no-options forms pass `RequestOptions.EMPTY`, the SDK's "override nothing" value. The pipeline
  threads the options to every step and into the transport (PIPE-13). The retry step honours a
  per-call `maxRetries`, and the transports apply a per-call `timeout`. What `RequestOptions`
  carries may grow under #467; the threading does not change.

- **The injected `HttpClient` is the client's `HttpPipeline`.** Generated services hold an
  `HttpClient`, and the root client hands them its configured pipeline. Because `HttpPipeline`
  implements `HttpClient`, redirect, retry, auth, and logging apply to every generated call, and
  the generated code never touches the raw transport.

- **Requests come from `OperationParams.toRequest(baseUrl)`.** The params class implements
  `OperationParams`, so path, query, header, and body placement is typed and the URL is assembled
  by the runtime. Generated operations do not call `toRequestContext`: whether they promote a
  per-call context at all depends on #472, which may retire the context chain. #466 may change how
  the body is encoded at assembly; that is internal to the params class and does not change the
  tier shape.

- **`Closeable` + `use {}` + KDoc, no `@MustBeClosed`.** The raw tier hands the caller an open
  `ParsedResponse`. Callers close it with Kotlin `use {}` or Java try-with-resources, and the KDoc
  says they must. Generated code does not add an Error Prone `@MustBeClosed` annotation or any other
  lint dependency. Only the raw tier transfers ownership: a raw caller who reads metadata and
  forgets to close leaks the connection, while the cooked tier cannot leak.

- **Async mirror (depends on #471).** If async generation stays, a `ModelServiceAsync` returns
  `CompletableFuture<Model>` (cooked) and `CompletableFuture<ParsedResponse<Model>>` (raw). It
  dispatches through `AsyncHttpClient.executeAsync(request, options)`, backed by the client's
  `AsyncHttpPipeline`, which implements `AsyncHttpClient`. The same handler is reused. Three
  constraints apply:
  - The raw future completes with an undecoded `ParsedResponse`, and decoding happens when the
    caller calls `value()`, on the caller's thread.
  - The cooked future decodes in a continuation on whichever thread completes the transport
    future, usually the transport's callback thread, so decoding blocks that thread. This is the
    same caveat `CompletableFuture<Response>.handleWith(handler)` (`AsyncResponseHandlers.kt`)
    documents.
  - A plain `thenApply` chain is not enough. Cancelling the returned future must cancel the
    transport future, as `AsyncPaginator` does. A `Response` delivered after the returned future
    was already settled can never reach the caller, so the generated code must close it (ASYNC-5).

## Runtime references

- `org.dexpace.sdk.core.http.response.ResponseHandler`: the `Response -> T` seam.
- `org.dexpace.sdk.core.http.response.ParsedResponse`: lazy, memoized, `Closeable`;
  `ParsedResponse.of(...)` and `Response.parsedWith(...)` build it.
- `org.dexpace.sdk.serde.jackson.jsonHandlerOrThrow`: the status-aware JSON handler (`sdk-serde-jackson`).
- `org.dexpace.sdk.core.http.response.throwOnError` and `HttpException.bodyAs`: error mapping and
  typed error-body decoding (`ResponseExtensions.kt`).
- `org.dexpace.sdk.core.client.HttpClient` / `AsyncHttpClient`: the per-call `execute` /
  `executeAsync` overloads the tiers dispatch through.
- `org.dexpace.sdk.core.http.pipeline.HttpPipeline` / `AsyncHttpPipeline`: the configured clients
  that implement those SPIs.
- `org.dexpace.sdk.core.http.request.RequestOptions`: per-call overrides; `RequestOptions.EMPTY`.
- `org.dexpace.sdk.core.operation.OperationParams`: `toRequest(baseUrl)`.

## Issue mapping

Refs #55. This doc specifies the shape the issue asks for. The issue's acceptance criteria (tiers
generated, a test) need the generator. Its tests should cover, with a stub `HttpClient`:

- cooked decodes once;
- raw reads headers without decoding;
- raw then `value()` reads the body once;
- a raw 4xx does not throw until `value()`;
- per-call options reach the transport.
