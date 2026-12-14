# Lazy sub-service accessor tree

> Design doc, not normative (see [README.md](README.md)). The Kotlin here is illustrative
> **target generator output**; the build does not compile it.

## Problem

A real API surface is a tree: `client.models()`, `client.files()`, `client.fineTuning().jobs()`,
often several levels deep. Two naive generation strategies both go wrong:

- **Eager instantiation.** The root client constructs every service, and every nested service, in
  its constructor. For a deep tree that allocates the whole object graph up front, even though a
  given program touches a handful of services.
- **A parallel raw tree.** Pairing the two tiers from
  [service-method-tiers.md](service-method-tiers.md) with a service tree naively produces two
  implementation trees: a cooked one and a raw one, each with its own dispatch logic and its own
  lazily built nodes.

openai-java's client (`OpenAIClientImpl.kt`) avoids both: sub-services are `by lazy`, and its raw
view reuses each service's nested raw implementation instead of a separate raw implementation tree.
`docs/openai-java-deep-dive.md` records this as recommendation B10.

## Generated shape

The root client and every interior node expose lazily built sub-service accessors. Each node is
constructed on first access and then shared. Leaf services are the two-tier services from
[service-method-tiers.md](service-method-tiers.md).

### Root client

```kotlin
// GENERATED: illustrative target output.
public interface DexpaceClient {
    public fun models(): ModelService

    public fun fineTuning(): FineTuningService
}

internal class DexpaceClientImpl(
    private val http: HttpClient, // the client's HttpPipeline
    private val serde: Serde,
    private val baseUrl: String,
) : DexpaceClient {
    // Built on first access, then shared. PUBLICATION takes no lock; see "Design decisions".
    private val models: ModelService by lazy(LazyThreadSafetyMode.PUBLICATION) {
        ModelServiceImpl(http, serde, baseUrl)
    }
    private val fineTuning: FineTuningService by lazy(LazyThreadSafetyMode.PUBLICATION) {
        FineTuningServiceImpl(http, serde, baseUrl)
    }

    override fun models(): ModelService = models

    override fun fineTuning(): FineTuningService = fineTuning
}
```

How the root client is configured and constructed (its builder, the pipeline it assembles, the
base URL), and how it is closed (whether it owns and closes its transport), are outside this doc.
#467 covers the configuration model. Two constraints from the runtime carry over to whatever #467
decides:

- The assembled pipeline must not include `ThrowOnHttpErrorStep` (nor, for an async root,
  `AsyncThrowOnHttpErrorStep`), or the root must reject or strip it. That step would make raw-tier
  errors eager (see [service-method-tiers.md](service-method-tiers.md)).
- Closing the pipeline does not close the transport: `HttpPipeline.close()` is a no-op, and a
  caller-supplied transport is never closed by the SDK. A root that creates its own transport must
  close that transport itself.

### Interior node

```kotlin
// GENERATED: illustrative target output.
internal class FineTuningServiceImpl(
    private val http: HttpClient,
    private val serde: Serde,
    private val baseUrl: String,
) : FineTuningService {
    private val jobs: FineTuningJobService by lazy(LazyThreadSafetyMode.PUBLICATION) {
        FineTuningJobServiceImpl(http, serde, baseUrl)
    }

    override fun jobs(): FineTuningJobService = jobs
}

// Caller: client.fineTuning().jobs().retrieve(params)
// fineTuning() is built on its first call, and jobs() on its first call; both are then shared.
```

### Leaf node: one implementation per node, raw tier inside it

Each service node has a single implementation class. Its raw tier is an inner class held in an
**eager** field, and its cooked methods delegate to it. This is the `ModelServiceImpl` from
[service-method-tiers.md](service-method-tiers.md), shown in outline:

```kotlin
// GENERATED: illustrative target output (outline; see service-method-tiers.md).
internal class ModelServiceImpl(
    private val http: HttpClient,
    serde: Serde,
    private val baseUrl: String,
) : ModelService {
    private val retrieveHandler: ResponseHandler<Model> =
        successOnly(ResponseHandler { it.deserialize(serde, Model::class.java) })

    // Eager, not lazy: stateless, cheap, and every cooked call goes through it.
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

What this saves is the parallel tree: there is no second implementation hierarchy, no second copy
of the dispatch logic, and no second set of lazily built nodes. It does **not** halve the JVM class
count. The inner `WithRawResponseImpl` is still its own class (`ModelServiceImpl$WithRawResponseImpl`),
so each node compiles to two implementation classes, as in openai-java. The node's two interfaces
add their own classes on top, and under kotlinc's default `-jvm-default=enable` each interface with
default methods also gets a `$DefaultImpls` class (see
[operation-overloads.md](operation-overloads.md)).

Raw access is per node: `client.fineTuning().jobs().withRawResponse()`. The generator does not emit
openai-java's root-level `client.withRawResponse()` tree, because per-node access already reaches
every raw method without another tree of interfaces and accessors.

## Design decisions

- **`lazy(LazyThreadSafetyMode.PUBLICATION)`, not the default `by lazy`.** The default mode,
  `SYNCHRONIZED`, guards initialization with an intrinsic monitor, which goes against the codebase
  rule of `ReentrantLock` over `synchronized` (see the root `CLAUDE.md`). `PUBLICATION` takes no lock.
  It publishes with a compare-and-set: if two threads race on first access, both may construct a
  node, exactly one instance is published, and every caller, including the losing racer, gets that
  instance. This is safe because constructing a node only stores references and builds stateless
  handler objects: it does no I/O, acquires no resource, and registers nothing, so a discarded
  duplicate costs a few short-lived allocations. A `ReentrantLock`-guarded holder would buy
  exactly-once construction, which nothing here needs, at the cost of a lock object per accessor.
  `LazyThreadSafetyMode.NONE` is not an option, because it gives no safe publication across
  threads. The constraint to preserve: **node constructors must stay side-effect free.** If a node
  ever has to acquire a resource when it is built, revisit this choice. In no mode does Kotlin
  memoize an initializer that throws, so a failed construction reruns on next access; constructors
  that only store references and build handlers have nothing to throw.

- **The raw tier is an eager field, not a lazy one.** A lazy holder for the raw tier would buy
  nothing: it is a stateless inner object, and the first cooked call constructs it anyway.
  [service-method-tiers.md](service-method-tiers.md) uses the same eager field.

- **Java-target note.** `lazy(...)` is a Kotlin-runtime construct. If a Java generation target is
  ever added, the equivalent behind the same `fooService()` accessor is an `AtomicReference`
  compare-and-set holder. It has the same publication semantics as `PUBLICATION` and no lock. The
  accessor shape (`fun models(): ModelService`) is identical either way, so the public surface does
  not depend on the mechanism.

- **Accessors are methods, not properties.** Emitting `fun models(): ModelService` rather than a
  `val models` keeps the Java call site `client.models()` natural, and leaves room for an accessor
  to take arguments later without a source break. The backing lazy field stays `private`.

- **Lazy even for shallow trees.** Uniform laziness keeps the generator mechanical, with no "eager
  if shallow" heuristic. Constructing the client builds no service node; it allocates one lazy
  holder per direct accessor. Each node does the same for its own children when it is first built,
  and touching a nested leaf builds its ancestors on the way. A program that touches three leaves
  out of forty builds those three nodes and their ancestors, and nothing else.

- **Shared dependencies are threaded down, not re-resolved.** The pipeline (as `HttpClient`), the
  `Serde`, and the base URL are created once at the root and passed by reference to each node.
  Nodes hold references; they do not re-resolve or re-wrap them. Per-node constructors stay
  side-effect free (references plus stateless handlers), which the `PUBLICATION` choice relies on,
  and the whole graph shares one pipeline and one serde.
  The serde is typed as the core `Serde` all the way down, because the generated handlers decode
  through `Response.deserialize(serde, …)` and never name a codec type (see
  [service-method-tiers.md](service-method-tiers.md)). No node downcasts it. An operation with a
  parametric success type such as `List<Model>` needs the configured `Serde` to resolve generics,
  as `JacksonSerde` does. That is a requirement on the serde the client is configured with, not on
  the node types.
  The async tree mirrors this with an `AsyncHttpClient` (the client's `AsyncHttpPipeline`), if
  async generation stays (#471). That async pipeline likewise excludes `AsyncThrowOnHttpErrorStep`,
  or the root rejects or strips it.

- **Nodes hold no per-call state.** Per-call `RequestOptions` arrive as a method argument (see
  [service-method-tiers.md](service-method-tiers.md)). A node must never hold a context from the
  `org.dexpace.sdk.core.http.context` chain: that chain is per call (its `callKey` identifies one
  call), so a node-level context would be shared by every concurrent call through that node.
  Whether generated operations promote a per-call context at all, via
  `OperationParams.toRequestContext(baseUrl, dispatch)`, depends on #472, which may retire the
  context chain. Until that is decided they use `toRequest(baseUrl)`.

## Runtime references

- `org.dexpace.sdk.core.client.HttpClient` / `AsyncHttpClient`: the shared client threaded through
  every node. Implementations are thread-safe by contract, so the shared lazy graph is safe to use
  concurrently.
- `org.dexpace.sdk.core.http.pipeline.HttpPipeline` / `AsyncHttpPipeline`: what the root passes as
  that client.
- `org.dexpace.sdk.core.serde.Serde`: the single shared serde, typed as the core interface at
  every node.
- `org.dexpace.sdk.core.http.pipeline.steps.ThrowOnHttpErrorStep` / `AsyncThrowOnHttpErrorStep`:
  the steps the root's sync and async pipelines must not contain.
- `org.dexpace.sdk.core.http.response.ParsedResponse`: what each node's raw tier returns.
- `kotlin.LazyThreadSafetyMode.PUBLICATION`: the lock-free lazy mode the accessors use.

## Issue mapping

Refs #59. This doc specifies lazy accessors (with a lock-free mode in place of the issue's default
`by lazy`) and the reuse of each node's raw implementation. Both acceptance criteria need the
generator.
