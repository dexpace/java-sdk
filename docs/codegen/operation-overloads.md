# Curated operation overload set

> Design doc, not normative (see [README.md](README.md)). The Kotlin here is illustrative
> **target generator output**; the build does not compile it.

## Problem

A naive generator emits an overload for every shape a caller might want: with and without a body,
with and without optional path or query params, with and without per-call options, params object
versus positional primitives. openai-java has about a dozen `retrieve` overloads per operation.
Multiply that by the raw × cooked × sync × async matrix from
[service-method-tiers.md](service-method-tiers.md) and the count explodes.

In this codebase that surface is not free:

- **Explicit-API strict mode.** Every public overload needs an explicit visibility and return type,
  and every one is reviewed surface (NFR-3).
- **Binary-compatibility validation (`apiCheck`).** Every public overload is pinned in an `api/*.api`
  snapshot (NFR-4). Each one is a permanent compatibility obligation that cannot be removed without
  a breaking change.

A wide cross-product is therefore a permanent tax on every operation in every tier.
`docs/openai-java-deep-dive.md` records the alternative as recommendation B9; this doc turns it into
rules a generator can apply mechanically.

## Policy: one canonical method, a small fixed set of conveniences

For each operation in each tier, the generator emits one canonical method and at most one
convenience shape, never the cross-product.

### The canonical method

The canonical method takes the operation's params object and the per-call `RequestOptions`:

```kotlin
// GENERATED: illustrative target output.
public fun retrieve(
    params: ModelRetrieveParams,
    options: RequestOptions,
): Model
```

All optionality inside the request lives in the params object's builder, not in overloads.

### Why explicit pairs, not default arguments

The obvious Kotlin move is a default argument, `options: RequestOptions = RequestOptions.EMPTY`,
plus `@JvmOverloads` so Java callers get the shorter form. That does not compile on a service
interface: kotlinc (checked with 2.4.21) rejects it with *"'@JvmOverloads' annotation cannot be used
on interface methods"*. A default value on an abstract interface method without `@JvmOverloads` is
invisible to Java, which would have to pass `RequestOptions.EMPTY` on every call.

So every shape is emitted as an explicit pair: one method with a trailing `options: RequestOptions`,
and one without it. The one without is an interface default method that passes
`RequestOptions.EMPTY`. Kotlin callers get the same call sites a default argument would give.
Because these compile to JVM default methods, a Java implementation (a test fake, for example)
implements only the canonical method, so no implementation can drop a caller's per-call options.

The delegation direction is the one `HttpPipeline.send` and `AsyncHttpPipeline.sendAsync` already
use on `main`: the no-options form delegates with `RequestOptions.EMPTY`. Those are methods on
final classes, not interface defaults, so only the direction carries over. `HttpClient` and
`AsyncHttpClient` deliberately invert the pair so they stay single-abstract-method
`fun interface`s. Their abstract member is the no-options `execute(request)` /
`executeAsync(request)`, and the `(request, options)` form is a default that ignores `options`.
Generated service interfaces must not copy that shape: a Java fake would implement only the
no-options method, and every per-call option passed to it would be silently dropped.

### The curated set (the only overloads generated)

| # | Shape | Generated when | Declarations |
|---|---|---|---|
| 1 | Canonical `op(params, options)` | always | abstract; the only method an implementation implements |
| 2 | No-options `op(params)` | always | default method calling `op(params, RequestOptions.EMPTY)` |
| 3 | Bare-identifier `op(id, options)` and `op(id)` | the operation's only required input is one scalar path or query param | default methods building params and calling #1 |
| 4 | Body-first `op(body, options)` and `op(body)` | the operation's only required input is the request body | default methods building params and calling #1 |
| 5 | No-argument `op(options)` and `op()` | the operation has no required input | default methods building params from an empty builder and calling #1 |

Shapes 3, 4, and 5 are mutually exclusive, because each needs a different required-input
profile: exactly one scalar, exactly the body, or nothing. That gives at most **four declarations
per operation per tier**: the canonical pair and one convenience pair. Everything else is reachable
by building the params object.

### Curation rules

These rules are deterministic, so the generator stays mechanical.

1. **Always emit the canonical `(params, options)` method.** It is the only abstract method; every
   other overload is an interface default method that ends up calling it.
2. **Emit every shape as a pair, with and without a trailing `options: RequestOptions`.** The
   no-options member passes `RequestOptions.EMPTY`. Never put default argument values or
   `@JvmOverloads` on service interface methods.
3. **Emit the bare-identifier pair (#3) only if** the operation has exactly one required input
   and it is a scalar path or query param. If there is more than one required input, emit no
   positional overload. Callers use the builder, which avoids the `retrieve(a, b)` argument-order
   trap.
4. **Emit the body-first pair (#4) only if** the operation's only required input is the request
   body. An operation with a required id and a required body gets neither convenience; the builder
   is its entry point.
5. **Emit the no-argument pair (#5) only if** the operation has no required input: it has no
   params, or every param is optional. `client.models().list()` is the typical case. The pair
   builds the params from an empty builder, so optional params keep their defaults.
6. **Never vary optional params positionally.** Optional params live in the builder. This is the
   rule that removes the cross-product.
7. **Emit the identical set in every tier.** Raw returns `ParsedResponse<T>`, cooked returns `T`,
   and the async mirror wraps both in `CompletableFuture` (async depends on #471). A tier never adds
   overloads of its own.

### Target output

```kotlin
// GENERATED: illustrative target output.
public interface ModelService {
    // 1: canonical. ModelServiceImpl implements only this method.
    public fun retrieve(
        params: ModelRetrieveParams,
        options: RequestOptions,
    ): Model

    // 2: the no-options twin.
    public fun retrieve(params: ModelRetrieveParams): Model = retrieve(params, RequestOptions.EMPTY)

    // 3: the only required input is the scalar `id`, so a bare-identifier pair.
    public fun retrieve(
        id: String,
        options: RequestOptions,
    ): Model = retrieve(ModelRetrieveParams.builder().id(id).build(), options)

    public fun retrieve(id: String): Model = retrieve(id, RequestOptions.EMPTY)

    public fun withRawResponse(): WithRawResponse

    // Rule 7: the raw tier gets the identical set.
    public interface WithRawResponse {
        public fun retrieve(
            params: ModelRetrieveParams,
            options: RequestOptions,
        ): ParsedResponse<Model>

        public fun retrieve(params: ModelRetrieveParams): ParsedResponse<Model> =
            retrieve(params, RequestOptions.EMPTY)

        public fun retrieve(
            id: String,
            options: RequestOptions,
        ): ParsedResponse<Model> = retrieve(ModelRetrieveParams.builder().id(id).build(), options)

        public fun retrieve(id: String): ParsedResponse<Model> = retrieve(id, RequestOptions.EMPTY)
    }
}
```

A body-only operation gets the body-first pair instead:

```kotlin
// GENERATED: illustrative target output (inside a service interface).
public fun create(
    body: ModelCreateBody,
    options: RequestOptions,
): Model = create(ModelCreateParams.builder().body(body).build(), options)

public fun create(body: ModelCreateBody): Model = create(body, RequestOptions.EMPTY)
```

An operation with no required input gets the no-argument pair:

```kotlin
// GENERATED: illustrative target output (inside a service interface).
public fun list(
    options: RequestOptions,
): List<Model> = list(ModelListParams.builder().build(), options)

public fun list(): List<Model> = list(RequestOptions.EMPTY)
```

The rules reject a positional overload for an operation with two required scalars:

```kotlin
// NOT GENERATED: rule 3 forbids it. The argument order is ambiguous; use the builder.
// public fun retrieve(org: String, id: String): Model
```

## Design decisions

- **Explicit pairs instead of default arguments.** See above: `@JvmOverloads` does not compile on
  interface methods, and a bare default argument hides the short form from Java. Explicit pairs
  serve both languages. They take the delegation direction of `HttpPipeline.send`, not the
  inverted `HttpClient.execute` pair. The cost is two declarations per shape, which is why the set
  is keyed on required inputs only.

- **Default methods carry a hidden class under Kotlin's default mode.** Under kotlinc's default
  `-jvm-default=enable`, an interface with default methods also compiles a `$DefaultImpls` class
  with one static bridge per default method, and `apiCheck` pins those bridges too
  (`sdk-core/api/sdk-core.api` lists `HttpClient$DefaultImpls`). The bridges exist only for Kotlin
  code compiled in the old `disable` mode, and a new generated module has no such callers. A
  generated module can therefore compile with `-jvm-default=no-compatibility` to drop them. That
  is a build setting for the generator's output module, and the overload rules do not depend on it.

- **Optionality lives in the params builder.** Optional params never fork into overloads. An
  optional, nullable field keeps "send `null`" distinct from "omit" inside the params type, using
  `org.dexpace.sdk.core.serde.Tristate`, the PATCH write model. The four-state `JsonField` is the
  response read model and does not replace it: SERDE-40 defines it for the read path, and SERDE-41
  makes the interop one-way (see the serialization section of
  [architecture.md](../architecture.md)). These rules do not depend on the field representation,
  only on optionality living in the builder rather than in method signatures.

- **Bounded, deterministic generation.** Given an operation's required-input profile, the generator
  emits a known, small set. No heuristic decides to emit an overload because it seems convenient.
  That keeps the generator simple and the public surface predictable, which matters because every
  public method is pinned by `apiCheck`.

- **The builder is the escape hatch, and it is always there.** Anything the curated overloads do
  not cover is reachable through the params builder. Tail cases are slightly more verbose in
  exchange for a much smaller pinned surface.

- **Uniform across tiers.** Because every tier has the same set, the tiers stay in lockstep, and
  the cross-tier matrix multiplies a small constant (at most four) rather than a dozen.

- **One trailing options value.** `RequestOptions` is the per-call override type on `main`
  (`org.dexpace.sdk.core.http.request.RequestOptions`, with `RequestOptions.EMPTY` as "override
  nothing"). #467 may make it richer. These rules hold as long as per-call overrides remain a single
  trailing value object.

## Runtime references

- `org.dexpace.sdk.core.http.request.RequestOptions`: the trailing per-call argument;
  `RequestOptions.EMPTY` for the no-options forms.
- `org.dexpace.sdk.core.http.pipeline.HttpPipeline.send(request)` / `send(request, options)` and
  `AsyncHttpPipeline.sendAsync(request)` / `sendAsync(request, options)`: the delegation direction
  the generated pairs follow (the no-options form passes `RequestOptions.EMPTY`).
- `org.dexpace.sdk.core.client.HttpClient.execute(request)` / `execute(request, options)` and
  `AsyncHttpClient.executeAsync(...)`: the deliberate counter-example. The abstract member is the
  no-options form and the default ignores `options`, which keeps them `fun interface`s. Generated
  service interfaces do not copy this shape.
- `org.dexpace.sdk.core.operation.OperationParams`: what the generated params class implements.
- `org.dexpace.sdk.core.serde.Tristate`: the three-state optional field of a params class.
- Explicit-API strict mode and `apiCheck` (see the root `CLAUDE.md`): the enforcement that makes a
  wide surface costly.

## Issue mapping

Refs #58. This doc meets the issue's "Overload policy documented" criterion. "Generated surface
stays minimal" needs the generator: its golden-file tests should assert at most four declarations
per operation per tier, and the same set in every tier.
