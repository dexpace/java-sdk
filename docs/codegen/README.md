# Codegen design docs

Design docs for the service/operation layer that a future dexpace code generator would emit on top
of `sdk-core`. No generator, emitter, or generated source exists in this repository. Each doc
defines the target shape of generated code and how it binds to the runtime on `main`.

**Not normative.** Code generation is outside the scope of the normative
[product spec](../product-spec.md), which "does not define a code-generation layer or DTO model; it
specifies the runtime primitives generated code would rely on". These docs are design notes built
on those primitives. Where a doc disagrees with the product spec or with the runtime, the doc is
wrong. Requirement ids cited here (`HTTP-44`, `SERDE-28`, `PIPE-13`, …) refer to the product spec.

Every Kotlin snippet is illustrative target output and is not compiled by the build. The
snippets were checked to compile with kotlinc 2.4 against the `sdk-core` and
`sdk-serde-jackson` sources on `main` when they were written, using stub params and model classes.

## Docs

| Doc | Topic |
|---|---|
| [service-method-tiers.md](service-method-tiers.md) | Each operation in a raw tier (`ParsedResponse<T>`) and a cooked tier (`T`). The cooked tier delegates to the raw tier, and errors are mapped by the existing status-aware handler (`jsonHandlerOrThrow`). |
| [operation-overloads.md](operation-overloads.md) | The curated overload set: a canonical `(params, options)` method, its no-options twin, and at most one convenience pair, never the cross-product. |
| [sub-service-tree.md](sub-service-tree.md) | The lazily built `client.foo().bar()` accessor tree, its lock-free lazy mode, and the dependencies threaded down it. |

## How they fit together

- The **sub-service tree** is the entry surface: `client.<resource>()` accessors, built lazily.
- Each leaf service exposes its **operations in two tiers**, raw and cooked. The cooked tier
  delegates to the raw tier.
- Every operation in every tier has the same **curated overload set**, and every member of that set
  passes per-call `RequestOptions` through to the pipeline.

These docs elaborate recommendations B6 (raw/cooked tiers), B9 (curated overloads), and B10 (lazy
sub-service tree) from [openai-java-deep-dive.md](../openai-java-deep-dive.md).

Typed page classes (#56) are not designed here. The codegen-facing pagination shape is being
decided in #461 and #462.

## Open decisions these docs depend on

| Decision | What it affects here |
|---|---|
| #471: async execution strategy | Whether the async mirror of each tier and of the tree is generated |
| #472: retire the recovery chain and the context chain | Whether generated operations promote a per-call context (`toRequestContext`) or only call `toRequest` |
| #467: one configuration model, richer per-call `RequestOptions` | What the trailing `options` argument carries, and how the root client is configured |
| #466: Serde-encoded body at assembly, per-operation metadata | How a params class builds its body and request; not the tier or overload shape |
| PR #148: four-state `JsonField` | The field representation inside params classes (`Tristate` today) |
