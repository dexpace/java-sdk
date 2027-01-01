# Codegen design docs

Design docs for the service/operation layer that a future dexpace code generator would emit on top
of `sdk-core`. No generator, emitter, or generated source exists in this repository. Each doc
defines the target shape of generated code and how it binds to the runtime on `main`.

**Not normative.** Code generation is outside the scope of the normative
[product spec](../product-spec.md), which "does not define a code-generation layer or DTO model; it
specifies the runtime primitives generated code would rely on". These docs are design notes built
on those primitives. Where a doc disagrees with the product spec or with the runtime, the doc is
wrong. Requirement ids cited here (`HTTP-44`, `SERDE-28`, `PIPE-41`, `PIPE-50`, `CALL-1`, …) refer
to the product spec.

Every Kotlin snippet is illustrative target output and is not compiled by the build. The
snippets were checked against `sdk-core`'s API surface. They name no `sdk-serde-jackson` type:
generated decoding goes through the core `Serde`.

## Docs

| Doc | Topic |
|---|---|
| [service-method-tiers.md](service-method-tiers.md) | Each operation in a raw tier (`ParsedResponse<T>`) and a cooked tier (`T`). The cooked tier delegates to the raw tier. Built-in `ResponseHandler.decoding`, `ResponseHandler.string()`, and `ResponseHandler.discarding()` enforce 2xx natively, and JSON decodes through the configured core `Serde` (`Response.decode`), not a Jackson-only handler. |
| [operation-overloads.md](operation-overloads.md) | The curated overload set: a canonical `(params, options)` method, its no-options twin, and at most one convenience pair (bare id, body-first, or no-argument), never the cross-product. |
| [sub-service-tree.md](sub-service-tree.md) | The lazily built `client.foo().bar()` accessor tree, its lock-free lazy mode, and the dependencies threaded down it. |

## How they fit together

- The **sub-service tree** is the entry surface: `client.<resource>()` accessors, built lazily.
- Each leaf service exposes its **operations in two tiers**, raw and cooked. The cooked tier
  delegates to the raw tier.
- Every operation in every tier has the same **curated overload set**, and every member of that set
  passes per-call `RequestOptions` through to the pipeline.

These docs elaborate recommendations B6 (raw/cooked tiers), B9 (curated overloads), and B10 (lazy
sub-service tree) from [openai-java-deep-dive.md](../openai-java-deep-dive.md). Where they differ
from the deep-dive (B9's default arguments; B10's default `by lazy`, root-level raw view, and
type-count claim), these docs supersede it.

Typed page classes (#56) are not designed here; `sdk-core` provides the open `Page<T>` base type
and generic `Paginator<T, P>` / `AsyncPaginator<T, P>` drivers that generated typed page
subclasses build on.

## Runtime contract

Settled by `sdk-core`:

- **Services hold a `Sender`.** `HttpPipeline` implements `Sender` (`send(request, options)` and
  `sendAsync(request, options)`). Generated async mirrors use `Sender.sendAsync` directly — there
  is no separate async pipeline or async transport SPI.
- **Assembly carries `Serde` and per-operation options.** Generated operations call
  `OperationRequest.toRequest(baseUrl, serde)`, which encodes bodies against the client's `Serde`
  and attaches `OperationRequest.options` (operation name, security requirement, retry budget,
  timeouts, attributes) onto `Request.options`. Per-call `RequestOptions` passed to `Sender.send`
  / `sendAsync` layer on top without a separate context-promotion chain.
- **Built-in 2xx enforcement.** `Response.decode`, `ResponseHandler.decoding`,
  `ResponseHandler.string()`, and `ResponseHandler.discarding()` all reject any status outside 2xx
  with `HttpException.from(response)` and close the response on every path, so generated services
  need no separate status guard.
- **Root pipeline constraints.** A root client's pipeline must not install `HttpErrorMapping`
  (otherwise raw-tier errors become eager). Closing a transport is the root client's own
  responsibility; `HttpPipeline` is not `Closeable` and never closes the underlying transport.
- **Per-call redirect control.** An operation that declares a 1xx/3xx success stays unsupported
  until per-call options can opt out of redirect following.

## Settled decisions

- **Generated models tie a generated SDK to one codec.** Although generated service methods
  dispatch against the core `Serde` interface (never naming a codec-specific handler), generated
  DTO models carry codec-specific annotations (property naming, polymorphic discriminator
  metadata, creator annotations) and expect that codec's `Tristate` / `JsonField` / `OpenEnum`
  module support. Choosing a JSON codec is therefore a generator-target choice, not a runtime
  drop-in swap on pre-generated models.
- **Optional fields in params classes stay `Tristate`.** `Tristate` is the PATCH write model
  (product spec §14.5). The four-state `JsonField` and its `JsonValue` tree (SERDE-38 to SERDE-46) are
  the response read model, and SERDE-41 makes their interop one-way: a `Tristate` lifts into a
  `JsonField`, and there is deliberately no conversion back, because `Raw` has no lossless
  three-state mapping. So `JsonField` does not replace `Tristate` in params classes, and the two must
  not be merged. See the serialization section of [architecture.md](../architecture.md).
