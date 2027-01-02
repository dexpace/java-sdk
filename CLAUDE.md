# CLAUDE.md

This file provides guidance to a coding agent working with code in this repository. Claude Code loads it by
name, and [`AGENTS.md`](AGENTS.md) sends an agent that loads that file here.

## Build & Run

```bash
./gradlew build                            # Build all modules — runs tests, ktlint, detekt, apiCheck, conventions, kover gate
./gradlew :sdk-core:build                  # Build one module
./gradlew :sdk-core:compileKotlin          # Fast compile-only check
./gradlew test --tests "<FQCN>.<method>"   # Run a single JUnit Platform test
./gradlew apiCheck                         # Binary-compatibility check against committed .api snapshots
./gradlew apiDump                          # Regenerate .api snapshots after INTENTIONAL public-API changes
./gradlew koverHtmlReport                  # Aggregate coverage report at build/reports/kover/html/
./gradlew :sdk-core:testOnJdk21            # Also in :sdk-plugin-testing, :sdk-transport-jdkhttp, :sdk-async-coroutines, :sdk-async-reactor, :sdk-async-netty
./gradlew :sdk-core:interleavingTest       # Lincheck model-checking tests (JDK 8, no Kover agent)
./gradlew :sdk-core:slf4j17Test            # Guard failing fast when SLF4J 1.7 is forced onto the classpath
./gradlew :sdk-consumer-test:check         # Isolated consumer-classpath compile checks for every published library module
./gradlew :sdk-example:run                 # Run the end-to-end sample application
```

All quality gates break the build: ktlint + detekt (`config/detekt.yml`), `verifyKotlinConventions`
(no `::addSuppressed` in `src/main` anywhere; no Java-callable `internal` declarations in published
Kotlin modules), `allWarningsAsErrors`, explicit-API strict mode, binary-compatibility-validator,
`:sdk-consumer-test:check`, and an 80% aggregate line-coverage floor (Kover, wired into the root
`check` task — see `build.gradle.kts`). Detekt is skipped on the modules that target a non-8
toolchain — `sdk-transport-jdkhttp` (11), `sdk-consumer-test` (11), and the test-only
`sdk-shrink-test` (11) — detekt 1.23.x crashes on the JDK-25+ system toolchain when a module
targets a non-8 toolchain (and stays disabled on JDK 21 too, #326); see those build scripts for
the upstream issue and re-enable conditions. `:sdk-benchmarks:detekt` reports `NO-SOURCE` by design
because `sdk-benchmarks` has only a `jmh` source set (which ktlint still checks). Detekt runs
everywhere else, including `sdk-transport-okhttp`.

`check` (so a plain `./gradlew build`) also runs:
- The JDK 21 verification suites (`:sdk-core:testOnJdk21`, `:sdk-plugin-testing:testOnJdk21`,
  `:sdk-transport-jdkhttp:testOnJdk21`, `:sdk-async-coroutines:testOnJdk21`,
  `:sdk-async-reactor:testOnJdk21`, `:sdk-async-netty:testOnJdk21`), `:sdk-core:interleavingTest`
  (JDK 8), `:sdk-core:slf4j17Test`, `:sdk-consumer-test:check`, and `verifyKotlinConventions`.
- The R8 shrink-survival guard in the test-only `sdk-shrink-test` module. That step **requires a
  JDK 11 toolchain** (Gradle auto-provisions one if absent) and network access to **Google's Maven
  repo** to fetch `com.android.tools:r8`. An offline build fails on `:sdk-shrink-test:r8Run`;
  `./gradlew build -x :sdk-shrink-test:r8Run` skips it and keeps the root `:koverVerify`. One that
  cannot provision JDK 11 also fails on `sdk-transport-jdkhttp` and `sdk-consumer-test`; build the
  Java 8 modules alone (e.g. `./gradlew :sdk-core:build`). See `sdk-shrink-test`'s `build.gradle.kts`
  for the pipeline.
- The per-call allocation gate (`:sdk-benchmarks:verifyAllocations`) in `sdk-benchmarks`, which
  runs JMH on a JDK 21 toolchain with `-XX:-DoEscapeAnalysis -XX:-OptimizeStringConcat` and checks
  each scenario against `sdk-benchmarks/allocation-baseline.properties` (`NFR-18` in
  `docs/product-spec.md`). `./gradlew build -x :sdk-benchmarks:verifyAllocations` skips it locally.
  To update a baseline value on purpose, follow the procedure in the header of
  `sdk-benchmarks/allocation-baseline.properties` (re-run `:sdk-benchmarks:verifyAllocations` on
  the JDK 21 gate launcher, commit the printed `B/op` values, and record the reason in the header).

## Repository Layout

The Gradle modules are the `include(...)` lines of `settings.gradle.kts`. `gradle/libs.versions.toml` is the
single source of truth for dependency and plugin versions, and `gradle.properties` for the group and version.
Unpublished and not listed below: `sdk-instrumentation-otel` (Java 8 OpenTelemetry tracer bridge, `SD-102`),
`sdk-consumer-test` (JDK 11 isolated consumer-classpath compile checks), `sdk-shrink-test` (JDK 11 test-only
R8 shrink-survival guard), `sdk-example` (Java 8 runnable end-to-end usage sample), and `sdk-benchmarks` (JMH
benchmarks and JDK 21 per-call allocation gate).

| Module | Purpose | JVM target |
|---|---|---|
| `sdk-bom` | Maven BOM (`java-platform`) constraining all nine published library modules to one aligned version. | N/A |
| `sdk-core` | All public contracts: HTTP models, `errors` hierarchy, unified plugin-based `HttpPipeline` + `Call` engine, core events, auth, SSE, pagination, serde abstractions, instrumentation, I/O seam + built-in JDK `IoProvider`. Declares only Kotlin stdlib and `slf4j-api` (2.0+). | 8 |
| `sdk-io-okio3` | Optional Okio 3.x implementation of `IoProvider` (`Io.installProvider(OkioIoProvider)`). | 8 |
| `sdk-async-coroutines` | Kotlin coroutines adapter: `suspend` extensions (`sendAwait`, `serverSentEvents`), MDC propagation. | 8 |
| `sdk-async-reactor` | Reactor `Mono`/`Flux` adapter (`sendMono`, `serverSentEvents`) with backpressure. | 8 |
| `sdk-async-netty` | Netty `Future` adapter (`sendNettyFuture`) with bidirectional cancellation. | 8 |
| `sdk-transport-okhttp` | OkHttp 5.x `HttpTransport` transport (blocking `execute`; `executeAsync` stays `null`). | 8 |
| `sdk-transport-jdkhttp` | `java.net.http.HttpClient` (JEP 321) `HttpTransport` transport (sync + async). | **11** |
| `sdk-serde-jackson` | Jackson 2.21 `Serde` implementation + `Tristate<T>`, `OpenEnum`, `JsonField<T>`, `JsonValue` ser/de. | 8 |
| `sdk-plugin-testing` | Conformance kit (`HttpTransportContract`, `HttpPluginContract`, `PluginHarness`, `IoProviderContract`, `SerdeContract`, `PinnedThreadListener`) and `org.dexpace.sdk.core.testing.*` fixtures. | 8 |

Key `sdk-core` packages (`org.dexpace.sdk.core.*`): `errors` (`SdkException`, `HttpException`,
`ErrorResponse`, `ClientErrorException`, `ServerErrorException`, status subclasses, `TransportException`,
`CallTimeoutException`, `CallCancelledException`), `client` (`HttpTransport`, `Sender`, `Call`,
`ProxyOptions`, SPI `NetworkException`/`DeadlineExceededException`/`RetryClassifiable`, `TimedCondition`,
`TransportFailures`), `http.request` (`Request`, `RequestOptions`, `RequestExtensions`, `RequestBody`,
…) / `http.response` (`Response`, `ResponseBody`, `ResponseHandler`, `ParsedResponse`, `Status`, …) /
`http.common` (plain immutable models, `BodyTooLargeException`), `http.sse` (WHATWG Server-Sent Events
with push-based `ServerSentEventParser`, `ServerSentEventReader`, `EventStream`, `IncompleteEvent`,
`SseMapper`), `http.pipeline` (+`.plugins`, `.events` — unified plugin-based `HttpPipeline`, `HttpPlugin`,
`Position` (`CALL`/`ATTEMPT`), `Order`, hooks & `Interceptor`, `OutboundSecretFilter`, built-in plugins
`Redirect`, `Retry`, `RateLimit`, `Auth`, `Tracing`, `Logging`, `Decompression`, `Monitor`, `Idempotency`,
`DateHeader`, `HttpErrorMapping`, `UserAgent`, and `CoreEvents`), `auth` (`Authenticator`s including
`ApiKeyAuthenticator`, `HttpBasicAuthenticator`, `HttpBearerAuthenticator`, `HttpDigestAuthenticator`,
`ClientCredentialsGrant`, `SecurityRequirement`, RFC 7235 challenges), `pagination` (unified paging:
detached `Page<T>`, `Paginator<T, P>` / `AsyncPaginator<T, P>`, 3 strategies, internal `PageWalk` driver),
`operation` (`OperationRequest`, `OperationRequestAssembler`), `serde` (`Serde`, `Serdes`, `TypeRef`,
`Tristate`, `JsonField`, `JsonValue`, `OpenEnum`), `instrumentation` (`ClientLogger`, `UrlRedactor`,
`HeaderRedactor`, `LeakDetector`, `Tracer`, `Span`, `NoopSpan`, `ContextPropagator`, `MdcPropagator`,
`CapturedContext`), `io` (contracts, built-in `JdkIoProvider`, `ProgressListener`, `TransferProgress`,
`readStrict`), `config` (`Configuration`, `Clock`), `internal` (shared internal helpers such as
`Closeables`, `Fatal`, `Futures`, `Immutables`, `UrlResolver`, `UrlSyntax`, `OutboundHeaderPolicy`,
`RetryClassifier`, `HttpDateFormat`). The full package map with highlights is in `README.md`.

`docs/` (read before structural changes): `product-spec.md` (normative; see "The spec is in charge"),
`architecture.md`, `http.md`, `io.md`, `pipelines.md`, `http-body-logging-and-concurrency.md`,
`support-matrix.md`, `release-automation.md`, `implementation-plan.md` (historical work-unit plan),
`refs-comparison.md` (survey of peer SDKs). `styleguide/` holds the Kotlin / Kotlin-JVM style guides
this codebase follows.

## The spec is in charge

`docs/product-spec.md` is normative for java-sdk's behaviour. It supersedes the per-subsystem design notes
elsewhere in `docs/`, and every requirement in it carries a stable ID (`RETRY-7`, `SEAM-5`). Before changing a
behaviour, read the requirements it falls under: `grep -n 'RETRY-' docs/product-spec.md` finds one
subsystem's.

- **Code that disagrees with a requirement is a defect in the code**, fixed or filed as one ("Filing issues"
  below), never a reason to read the requirement so that it fits the code.
- **Where an issue records a contradiction, the issue decides until the spec is fixed.** Some requirements
  contradict each other, the code or the standard they cite; #338 lists those found at `941cb74`, where the
  spec landed.
- **A change that alters a requirement's behaviour amends that requirement in the same PR**, and takes `!`
  when it breaks ("Commits & pull requests" below).
- **Cite a requirement by its ID with the file**: `RETRY-7` in `docs/product-spec.md`. Rules, reviews and
  issues cite it that way rather than restating it.
- **`SD-nn`, a measurement `Mnn` and a bare `§N.M` in a code comment cite
  `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md`**, the plugin pipeline's
  design, which `docs/product-spec.md` overrides where the two differ. A `§` after a named RFC or
  document cites that one.

## Correctness comes first

Correctness outranks every other quality of a change, whether it is code, a design or a document. Simplicity,
scale, performance and developer experience are weighed only among options already shown correct: a design
that scales and reads well but gives a consumer the wrong result has no value. So before weighing anything
else, state the result a consumer should get on real input, which is the requirement in `docs/product-spec.md`
where one exists, and show that it does ("Verify by executing" below). A design's premises are measured, not
assumed, and showing a design is complete does not show it is right.

Style concerns resolve in the order of the Kotlin styleguide's Style Priorities (`styleguide/kotlin/README.md`):
clarity, simplicity, concision, maintainability, consistency. Consistency is the last tiebreaker and never
overrides the others, so matching the surrounding code is no defence of what is unclear or wrong there.

## Architecture — Big Picture

The SDK is an **HTTP-client toolkit, not an HTTP client**. `sdk-core` provides abstractions, models, and the
pipeline runtime; transports plug in via `HttpTransport` (two reference transports ship as modules), and
concrete I/O uses `sdk-core`'s built-in JDK `IoProvider` by default (with optional adapters via
`Io.installProvider(...)`).

Layered, from the bottom up:

1. **`io/` contracts and built-in provider** — `Source`/`Sink`, `BufferedSource`/`BufferedSink`, `Buffer`,
   `TeeSink`, plus an internal JDK-backed `IoProvider` (`JdkIoProvider`). `Io.provider` returns an
   explicitly installed provider (`Io.installProvider(provider)`) when set, or falls back to the built-in
   provider out of the box and never throws. Consumers wanting Okio install `OkioIoProvider` from
   `sdk-io-okio3` explicitly.
2. **HTTP models and `errors/`** — plain immutable `Request` (with `options: RequestOptions`), `Response`
   (with non-null `body: ResponseBody`), `Headers`, `MediaType`, etc., with private constructor +
   `Builder` + `newBuilder()`. `RequestBody.isReplayable()` / final `toReplayable(maxBytes)`;
   `FileRequestBody` is a distinct file-backed type so transports can stream from disk in chunks without
   buffering the payload in memory. Caller failures surface under unchecked `errors.SdkException`.
3. **Logging bodies** — internal `ObservedRequestBody` (`TeeSink` mirror via `TeeSink.Tap` into a
   `ReentrantLock`-guarded `BoundedPreviewBuffer` with lock-free `AtomicLong` byte counting once full) and
   `ObservedResponseBody` (record-as-read observer with no read-ahead, preview snapshot, and race-safe
   consumed-once/close-once guards).
4. **`Call` & `client/`** — one `Call` object per execution holds the call's state (id, merged
   `RequestOptions`, `Clock`, trust root, deadlines, cancellation flags, attempt/hop counters, abort hooks)
   across both sync and async drivers and side/forked calls.
5. **Unified plugin pipeline (`http.pipeline`)** — one immutable `HttpPipeline` (implementing `Sender`,
   compiled once into a `CallPlan`) driven by one engine (`SyncDriver` / `AsyncDriver`) with fixed shape:
   `CALL` hooks/interceptors → `Redirect` → `Retry` → `RateLimit` → `ATTEMPT` hooks/interceptors → `Auth` →
   `OutboundSecretFilter` → `Tracing` → `Logging` → `Decompression` → `HttpTransport`.
   `HttpPipeline.builder(transport)` installs `Redirect` and `Retry` by default; `Sender.of(transport)`
   builds an empty pipeline; `asTransport()` nests one pipeline inside another. Lifecycle events
   (`CoreEvents`) are observed through `Monitor` or `EventSink`. See `docs/pipelines.md` before touching it.
6. **Transports** — `sdk-transport-okhttp` (Java 8; blocking `execute`, `executeAsync` stays `null`) and
   `sdk-transport-jdkhttp` (Java 11; sync + async). Both implement `HttpTransport`, propagate cancellation
   into the native client, and own `close()` for SDK-managed resources only (BYO clients are never closed by
   the SDK).

## Conventions (enforced — match these when adding code)

- **Java 8 bytecode everywhere except** `sdk-transport-jdkhttp` (11), `sdk-consumer-test` (11), and the
  test-only `sdk-shrink-test` (11). (`sdk-benchmarks` runs its JMH allocation gate on JDK 21.)
  Avoid `InputStream.transferTo` (9+), `Thread.threadId()` (19+), records, sealed `permits` in Java-8
  modules. A module that genuinely needs a newer JDK must override **all three** of `jvmToolchain(N)`,
  the `java { sourceCompatibility / targetCompatibility = VERSION_N + toolchain }` block, and
  `compilerOptions { jvmTarget.set(JvmTarget.JVM_N) }` in its own build script — overriding only the
  toolchain produces Java-8-format bytecode referencing newer stdlib symbols (`NoSuchMethodError` on JDK 8),
  and omitting the `java {}` block trips Gradle's `compileJava`/`compileKotlin` JVM-target validation. See
  `docs/architecture.md` (Cross-Compile Toolchain Discipline).
- **MIT license header in every source file.** Each `.kt`, `.java`, and `.kts` file starts with the 6-line
  `Copyright (c) 2026 dexpace and Omar Aljarrah` / `SPDX-License-Identifier: MIT` block — copy it from any
  existing file when creating new ones. Nothing enforces this automatically; it is a review convention.
- **`ReentrantLock` over `synchronized`** (`lock.withLock { … }`) — synchronized pins carrier threads under
  Loom.
- **Blocking calls respect `Thread.interrupt()`** — catch `InterruptedException`, restore the interrupt
  flag, throw `InterruptedIOException` (surfaced to callers as `CallCancelledException`). See
  `docs/architecture.md` (Cancellation).
- **Plain immutable classes (not `data class`) + private constructor + `Builder` implementing `SdkBuilder<T>`**,
  `newBuilder()` pre-filled, `@JvmOverloads`/`@JvmStatic` for Java callers.
- **Explicit-API strict mode** on every main source set: every declaration needs an explicit visibility and
  public declarations need explicit return types (`= apply { … }` builder methods must declare the return
  type). Tests are exempt. Use `internal` for cross-package implementation details, `@JvmSynthetic internal`
  when the mangled name or top-level declaration would still be Java-callable (enforced on published Kotlin
  modules by `verifyKotlinConventions`, which also forbids `::addSuppressed` in `src/main`), `private`
  otherwise. Adapter modules expose a single public entry point (e.g. only `OkioIoProvider` is public in
  `sdk-io-okio3`).
- **`sdk-core` declares only Kotlin stdlib and `org.slf4j:slf4j-api` (2.0+) (`api`)** — Okio, Jackson, and
  concurrency libraries live only in adapter modules. Consumers supply any SLF4J 2.0 runtime binding; forcing
  SLF4J 1.7 onto the classpath fails fast (guarded by `:sdk-core:slf4j17Test`).
- **Published modules apply `id("dexpace.published-module")`** — the convention plugin in the `build-logic`
  included build (`build-logic/src/main/kotlin/dexpace.published-module.gradle.kts`) carries the
  `maven-publish` + `signing` setup (supporting both `java` library modules and the `java-platform`
  `sdk-bom`), shared POM, staging repo, and CI-gated signing. Do not re-inline a `publishing {}`/`signing {}`
  block in a module; a new publishable module just applies the plugin, and a module that must not be
  published simply omits it. Coordinates (`group`/`version`) come from `gradle.properties` and apply to every
  project.

## Things That Will Bite You

- **Public API changes fail `apiCheck`.** Any visible signature change needs `./gradlew apiDump` and the
  regenerated `api/*.api` files committed alongside the change. Never run `apiDump` to silence an
  *unintentional* break.
- **`Io.provider` defaults to `sdk-core`'s built-in JDK provider (`JdkIoProvider`)** and never fails. An
  explicit `Io.installProvider(...)` installs another provider (such as `OkioIoProvider` from `sdk-io-okio3`),
  succeeding even after the built-in default was already read, and rejects overwriting an already-installed
  provider with a different one. Tests use `org.dexpace.sdk.core.testing.withIoProvider` (from
  `sdk-plugin-testing`) for scoped overrides.
- **Coverage floor is aggregate 80% line coverage.** The `minBound(80)` rule lives on the root-aggregate
  `:koverVerify`, which the root `check` task depends on, so a plain `./gradlew build` enforces it. New
  under-tested code can trip the gate even when its own module builds clean — check `koverHtmlReport` to see
  which classes are dragging the aggregate down.
- **Transport tests use `mockwebserver3`** (OkHttp's). Follow the existing patterns in
  `sdk-transport-okhttp`/`sdk-transport-jdkhttp` test suites rather than spinning up real sockets.
- **`allWarningsAsErrors` is on** — a deprecation warning in any Kotlin module breaks the build.
- **There is no generated/compat code and no `sdk-core/src/main/java/` tree** — `sdk-core` is pure Kotlin.
  The root Kover filter excludes only test fixtures (`org.dexpace.sdk.core.testing.*`); do not reintroduce
  a Java source tree or broad package-glob excludes.

## Repository rules

- Branch from `main`: `type/short-desc` (e.g. `feat/pagination-unification`,
  `fix/header-name-crlf-validation`, `docs/product-spec`).
- No CODEOWNERS, PR/issue templates, `CONTRIBUTING.md` or `CODE_OF_CONDUCT.md` exist in this repo — don't
  assume them or invent content for files that aren't there.
- CI is one workflow (`.github/workflows/ci.yml`) with one `build` job, which runs `./gradlew build` on every
  PR and on push to `main`. Keep it that way: add a check to that job, as a task the build's `check` runs or
  as a step, rather than as a new job or workflow.

## Commits & pull requests

- **Zero nits, zero flaws — correctness before shipping.** A PR is not ready because it works; it is ready
  when there is nothing left to find. Every known defect is fixed or explicitly justified in writing before
  the PR opens — never deferred silently, never left for the reviewer to catch. This applies to the small
  things too: a doc comment that is imprecise, a commit subject over the 72-char cap, a test that passes
  without asserting what its name claims. "Minor" is a severity, not a permission to ship it.
  - Review the **final** state, not an intermediate one. If commits land after a review, that review is
    stale — re-review the branch as it will be merged.
  - Prefer proving a claim over asserting it — see "Verify by executing" below.
  - A limitation that is deliberately out of scope must be stated in the code and in the PR body, in a place
    the next reader will actually reach — not only in a commit message or a scratch note.
  - **A line you were forced onto may already have a decision recorded.** When a change makes an unrelated
    line fail to compile or fail a new check, search the tracker for it, closed issues included, before
    choosing — `gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "<file or symbol>"`.
    Follow the recorded reasoning or say why you are departing from it, but do not settle an open decision
    as a side effect of something else; a reversal the change's own new check forces stays in the change
    (`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#forced-reversal-stays-in-the-change`).
- **Verify by executing.** These rules are all one mistake: *asking a question whose answer the thing under
  test already controls.* Reading the code, reading the test, regenerating a snapshot, running one
  interleaving — none of these can disagree with you. Disagreement has to enter from outside: a planted
  mutation, a probe, another order or thread.
  - **Probe, don't read.** Drive the code with real input and inspect everything it produces: the result, the
    exception, and the request that reached the server (`mockwebserver3` records it).
  - **Check a fact where it happens, not where it is configured.** A setting, a default, a document, a
    comment or a skill says what should happen; a log, a probe or the tree says what does. Before a change, a
    finding or a rule rests on a fact, name it and check it the second way. A comment in `LoggingEvent` said
    per-event fields override global-context keys, while a key set in both was emitted twice (#81).
  - **Break what a test claims to catch.** Assertions that look correct on the page find nothing. Plant the
    defect and watch the test go red.
  - **A regeneration that changes nothing looks exactly like a broken one.** A generated snapshot, such as
    the `api/*.api` files `./gradlew apiDump` writes, shares the blind spots of what generates it, so confirm
    a deliberate change to its input reddens `apiCheck` before trusting an unchanged dump.
  - **A check that runs is not a check that reaches.** A verifier can be complete, well-tested and wired into
    CI while never meeting the code it exists to check. Establish where it reaches before claiming what it
    covers: detekt runs in every `./gradlew build` and never meets the modules "Build & Run" above names.
  - **Scope a result narrowly, a defect widely.** These pull opposite ways on purpose. A mutation proves
    something about the site it was planted at, not every site of its kind — so name the site in the
    sentence. But a defect is a property of its *mechanism*: #119 routed `JdkHttpTransport.executeAsync`'s
    request-adaptation failures through the returned future and left the dispatch call after it free to
    throw on the caller's thread, until #134. Sweep every site of the mechanism before closing it.
  - **Derive counts; never maintain them.** A count, version or universal in prose is held by no test, so it
    drifts: at `941cb74`, `README.md` named Kotlin and Gradle versions the build had moved past (#337).
    Prefer the command that derives a number, or omit it. If a claim about code must be written down, name
    the revision it was true at.
- **Conventional Commits**: `type(scope): subject`, imperative mood, no trailing period, ≤72 chars. The
  accepted types are `feat`, `fix`, `refactor`, `docs`, `test`, `build`, `chore`, `ci` and `perf`. The scope
  is optional: the touched Gradle module's directory without `sdk-` (`core`, `transport-okhttp`,
  `serde-jackson`), or `skills` for the files that carry the skills and the agent process (`CLAUDE.md`,
  `AGENTS.md`, `.agents/`, `.claude/skills`), when it narrows things down; omit it when the change spans
  modules. There is no `merge:` type: merging `main` into a branch makes a plain merge commit, which
  the subject check in `java-sdk-shipping-prs` skips, and the `merge:` subjects already in the history stay
  as they are.
- **Breaking changes** mark the type with `!` (`feat!:`, `refactor!:`) and explain the break in the commit
  body — don't bury it in the subject line alone.
- **The PR title is the commit subject, unless the branch has one commit.** PRs are squash-merged, so the
  *title* — not the branch's commit subjects — is what lands on `main`. A branch with one commit of its own
  lands under that commit's subject instead, a merge of `main` being no second commit:
  `gh api repos/dexpace/java-sdk --jq .squash_merge_commit_title` names the setting. PR #79, titled `docs:`
  and landed as `chore:`, shows it, and PR #88, one commit and a merge of `main`, landed under that
  commit's subject too. Both take the same Conventional Commits form and the same rules:
  `type(scope): subject`, imperative, no trailing period. A well-formed commit under a prose PR title still
  merges as a non-conforming commit. To list the squash-merged subjects on `main` (those ending in ` (#N)`)
  that don't conform:

  ```bash
  git log --format='%s' origin/main | grep -E '\(#[0-9]+\)$' |
    grep -vE '^(feat|fix|refactor|docs|test|build|chore|ci|perf)(\([^()]+\))?!?: [^ ]'
  ```

- **Budget the appended number inside the 72-char cap.** GitHub appends ` (#N)` to the squashed subject
  automatically — never type it yourself, but do count it, at the number the PR will get, on the title and on
  a branch's one commit, which lands under its subject. A subject the squash replaces lands, if at all, in
  the body, where nothing is appended, so it holds to 72 without the number. Measure before opening, don't
  eyeball: `java-sdk-shipping-prs` measures a subject with the number one past
  `gh api 'repos/dexpace/java-sdk/issues?state=all&per_page=1' --jq '.[0].number'` appended. It counts
  characters, where `wc -c` and macOS's `awk` count bytes and call a subject with a `→` long. A subject
  within the cap until the number is appended is the failure this prevents. To find those on `main`, pipe
  `git log --format='%s' origin/main | grep -E '\(#[0-9]+\)$'` through `perl -CS -nle 'print if length > 72'`,
  then through `sed -E 's/ \(#[0-9]+\)$//'` and the same `perl` again: what the second pass drops, the number
  alone pushed over.
- **Never rewrite a pushed PR branch.** Every change to an open PR, whether a review round's fixes or `main`
  merged in, goes on as new commits pushed as a fast-forward. Never amend, squash, rebase or force-push it,
  not even to keep it at one commit. A force-push deletes the per-round diffs a reviewer reads and orphans
  their comments, and the squash merge keeps `main` clean whatever the branch holds. To pick up `main`, merge
  it in rather than rebasing. The squash commit's *body* is settled when merging, not by shaping the branch:
  `gh api repos/dexpace/java-sdk --jq .squash_merge_commit_message` names what a default squash pastes, and
  `COMMIT_MESSAGES` pastes every branch commit's body. So write commit messages that could stand on `main`,
  and set the squash body at merge time.
- PR description: Summary / Test plan (/ Breaking, when applicable). Keep PRs scoped to one logical change;
  split unrelated changes into separate PRs. Every hunk traces to the change's request or to a site of its
  mechanism ("Scope a result narrowly, a defect widely" above); a cleanup or bug the change neither needs nor
  exposes is filed, not folded in.
- **Review a PR as soon as it opens.** Right after creating one, run `java-sdk-reviewing-prs` on it, its
  second round when the first ran before the push, land what it finds as new commits, and run the next round
  on them, until one finds no `issue:` or `nit:` and leaves no cell unreached or reopened
  (`.claude/skills/java-sdk-reviewing-prs/references/rounds.md#review-ends-with-nothing-left`).
- Write self-contained, human-framed titles and descriptions. No session artifacts in prose ("the brief",
  "subagent", "scratchpad"), no personal paths, no internal audit or finding IDs, no "remediation" or "audit
  sweep" framing. State problem, change, and rationale on their own terms. The attribution lines a tool adds
  (such as a `Co-Authored-By:` trailer naming the model, a `Claude-Session:` trailer, a "Generated with
  Claude Code" footer with its session link) are allowed, a deliberate departure from `dexpace/morphic`,
  where this process comes from, that a later port from there must not undo.

## Filing issues

An issue is read later by someone who was not in this session. File it so the problem can be reproduced,
ranked and fixed from its text alone. Labels are set by hand (nothing syncs them), so the filer sets them.

### Before filing

- **Search the tracker.**
  `gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "<symbol, file or requirement ID>"`.
  Every `gh` list command here passes a limit: without one `gh` stops at a default number of results, and
  outside a terminal it says nothing of what it left out. A duplicate gets a comment on the existing issue. A
  recorded decision is followed, or the new issue says why it departs from it.
- **Probe, don't read.** Reproduce the problem before writing it up: a failing test (for a transport, against
  `mockwebserver3`), quoting the observed result and the expected one, with the requirement's ID where
  `docs/product-spec.md` has one. The reproduction is code, not a description of code. A negative claim ("X
  is never checked") names the probe that shows it.
- **One mechanism per issue, every site of it in that issue.** Sweep the sites before filing and list them,
  so a fix scoped to where the bug was noticed shows as incomplete. Unrelated findings are separate issues,
  each ranked, scheduled and closed on its own. An issue whose sites differ in severity is split so each part
  carries its own.
- **File an adjacent bug; don't fix it inline.** The PR stays one logical change.

### Title and body

The title is `area: statement`. `area` is the module, type or document (`OkHttp`, `JDK transport`,
`Retry`, `product-spec.md`); `gh issue list -R dexpace/java-sdk --state open --limit 1000 --json title`
shows the prefixes in use, so reuse one. After the colon: lowercase, no trailing period. A defect states what
happens (`Retry: retried responses skip ATTEMPT hooks`), a proposal is an imperative, and an open
question starts `decide whether`.

```markdown
## Problem
<what happens, on its own terms: the failing test, the observed result, the expected result and its requirement ID>

## Cause
<symbol or file at the named revision; omit when unknown>

## Direction
<a proposal, labelled as one; the alternatives weighed when there is a real choice>

## Out of scope
<what this issue deliberately leaves, stated where the next reader will reach it>

Related: #N

Severity (a defect only): <level>, <what a consumer sees>. <command> → <result> (java-sdk @<sha>).
```

- **Name the revision** each observation came from and the command behind every number. A count in prose is
  a claim about one revision.
- **Self-contained and human-framed**, as for a commit message or PR: no session artifacts (probe labels,
  "the brief"), no internal finding IDs, no "audit" or "remediation" framing. The attribution lines a commit
  or PR may carry have no place in an issue.
- **No third-party tool or repo as the reason or origin.** State the problem itself. Standards (the RFCs and
  the WHATWG text `docs/product-spec.md` cites) may be cited, and so may the spec's requirements. Grep the
  draft for what it must not say before filing.
- **Direction is a draft.** The implementer reasons about it and improves it before building it as written.

### Severity

A defect, an issue labelled `bug`, carries exactly one `severity:` label. The label's description defines each
level (`gh label list -R dexpace/java-sdk --limit 1000 --search severity`), and the level is ranked by what a
consumer of the SDK sees. An issue that is not a defect carries none: an enhancement, a design proposal, tech
debt, a test gap, build work or a tracking issue. There are no priority tiers.

- **Show the probe** in the Severity line. A level above `severity: low` with no command behind it is a guess.
- **Re-rank on new evidence.** When a fix part-addresses an issue, or a probe returns something new, re-run
  the probe and edit the label in place with a comment saying what changed.
- **A tracking issue** states the end goal and the ordered plan. Each step is its own issue, with the
  blocked-by relations set on the issues.

### Labels

The kind: `bug` for a defect, otherwise whichever of `enhancement`, `design`, `tech-debt`, `tests`, `build`,
`documentation` and `Spike` fit. Then `security` when it applies, an area label (`sdk-core`, `codegen`) when
one does, and a `severity:` label on a `bug`. `gh label list -R dexpace/java-sdk --limit 1000` gives the
vocabulary and what each label means; use only labels it lists. Read the body from a file so quoting cannot
alter it:

```bash
gh issue create -R dexpace/java-sdk --title "<title>" --body-file draft.md --label bug --label 'severity: medium'
```

To audit a severity, read each issue's own `labels`: filtering the REST issues endpoint by label returns stale
matches after a label is recreated.

## Skills

`.claude/skills/` holds the procedures for recurring work, such as verifying a change or reviewing a PR, the
lessons past PRs taught, and the scripts they use, one directory per skill. A skill's `SKILL.md` says when to
load it and indexes the rules its `references/` hold. `grep '^description:' .claude/skills/*/SKILL.md` lists
the skills and when each applies, so this file keeps no list of them. A skill links to this file and to
`docs/` rather than restating them, and `java-sdk-curating-skills` says where a new lesson goes. The scripts
need Python 3.14, run as `python3.14`.

`AGENTS.md` sends other agents to this file. Antigravity does not look for skills under `.claude`, so
`.agents/skills.json` names `.claude/skills` for it, and a skill is written once and read in place.
Antigravity would also load a skill from `.agents/skills`, where the lint in `java-sdk-curating-skills` does
not look, so none goes there. `.gitignore` keeps the rest of `.claude/` local; `.claude/skills/` is its one
tracked exception.

A rule's Why cites the issue or PR whose work showed its failure: `#N` for java-sdk, and `dexpace/morphic#N`
for a process rule carried over from morphic, whose git, `gh` and review mechanics are the same as here.

**The skills are experimental.** A rule can be wrong or stale, and a script can report what its input does
not support. Treat what a skill says as a claim to check, not a result: before relying on what a script
prints, confirm it with a probe of your own, and before following a rule that turns on a fact about the code,
check that fact on `main`. A Why's issue or PR may not describe the failure the rule records, so a rule is
checked by its Probe, not by its citation. After using a skill, say in your report whether it helped and
where it was wrong, unclear or missing something the task needed, and file each flaw it showed as an issue by
"Filing issues" above: titled `skills: <statement>`; labelled `bug` and `severity: low` for a wrong rule or
script (a consumer of the SDK sees nothing of it), `enhancement` for a missing one, or `documentation` for
unclear wording; and with the command and output that showed it. A defect in the code that the flaw let
through is an issue of its own.
