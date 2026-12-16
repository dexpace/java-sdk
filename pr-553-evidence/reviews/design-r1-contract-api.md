# design-r1 — contract-api

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (the system design), base `a204323`.
Skills loaded: `java-sdk-reviewing-prs` contract / developer-experience / consistency references,
`java-sdk-changing-the-public-api` (SKILL.md + api-lessons.md), `java-sdk-checking-style` (+ departures.md),
styleguide `kotlin/README.md` priorities, `kotlin/10-api-design.md`, `kotlin-jvm/01-java-interop.md`, `kotlin/12`.

## Probe setup

`/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r1/` — Gradle 9.5.0 project, Kotlin 2.4.0, root build's
options (jvmToolchain 8, explicit API strict, allWarningsAsErrors, jvmDefault NO_COMPATIBILITY, JVM target 1.8),
binary-compatibility-validator 0.16.3 (`apiDump`, later with `nonPublicMarkers`), modules `core`, `coroutines`,
`reactor`, `netty` (the §6 blocks in their FINAL packages, against the `a204323` sdk-core jar with the replaced classes
removed: `lib/sdk-core-stripped.jar`), `javause` (JDK 8 javac `-Xlint:all` calling every member), `kuse` (Kotlin
callers under `-Werror`), `bench` (§6.17 sketch). Negative/positive Java probes in `neg/`; `fold/`, `jdk/` K2JVMCompiler
probes. Every class file major 52. Blocks re-extracted at the end (`blocks-final.txt`) equal the compiled shapes.

## Matrix (rows = sections/components; columns = checks)

Columns: C = compiles under build flags; J = Java 8 caller (SAM, overloads, statics, @Throws, nullability);
B = binary/dump reasoning; S = SPI stability (defaults-only / final+non-public ctor; fun interface choice; no fn types /
suspend); M = module boundary / JVM target / scopes / keep rules; N = names & placement / codebase conventions.

| Row | C | J | B | S | M | N |
|---|---|---|---|---|---|---|
| §6.1 Sender | ok | ok (lambda, 6 sendAsync overloads, no ambiguity) | ok (all defaults, static `of`) | ok | ok | ok |
| §6.1 Call/TimedWait | ok | ok (`isCancelled()`, `NONE` field, @Throws present) | ok | ok | — | suggestion S2 (`context.run`) |
| §6.1 AttributeKey | ok | ok | ok | ok | — | ok |
| §6.1 RequestOptions | ok | ok | FIXED I4 (Builder supertype + `Builder(RequestOptions)` ctor would be lost) | ok | — | FIXED I4 |
| §6.1 RequestOptions.Builder xFrom (SD-98) | ok (compiled; marker removed) | ok | additive | — | — | ok |
| §6.1 Chain | ok | ok | ok | ok | — | ok (`with` no clash) |
| §6.1 propagators | ok | FIXED N7 (AutoCloseable → catch Exception) | ok | ok | — | FIXED (ContextScope) |
| §6.3 HttpTransport/TransportFailures | ok (also as HttpClient) | ok | listed (§8.1/8.2) | ok | keep rule ok (SD-33) | ok (SD-103 by others) |
| §6.4 HttpPlugin/Position/Order | ok | ok (Java implementer overriding abstract only) | ok | ok | — | ok |
| §6.4 hooks | ok | FIXED I2 (FailureHook @Throws) | ok | ok | — | ok |
| §6.4 HttpPipeline(+nested Builder) | ok (both shapes) | ok (@JvmOverloads arities, `HttpPipeline.Builder`) | FIXED I7 (supertype loss, ctors, from/appendAll/prependAll) | ok | — | FIXED I4 (SdkBuilder) |
| §6.8 plugins | ok | ok (const ID fields, statics) | ok | ok (final, private ctor) | — | FIXED I4 (Builder<T>, newBuilder) |
| §6.8 auth | ok | ok | ok | FIXED I3 | — | FIXED I3 (TokenRequest) |
| §6.9 events/Monitor | ok | ok (try-with-resources Subscription) | ok | ok | — | suggestion S3 (Subscription) |
| §6.10 paginators | ok | ok | FIXED I7 (ctor + executor overloads) | — | — | ok |
| §6.11 SSE parser | n/a (internal, no signature) | — | — | — | — | — |
| §6.12 adapters | ok | ok (facades, @JvmOverloads arities) | FIXED I7 (per-function rows) | ok (suspend/Flow only in coroutines) | ok (ABI pkgs: netty, kotlinx flow, reactor publisher+scheduler) | suggestion S1 (`events`) |
| §6.13 buffered/peek | ok (added to existing `ResponseExtensions` facade; no member clash) | ok | additive | — | — | ok |
| §6.14 DeadlineExceededException | ok | FIXED I1 | additive | — | — | FIXED I1 |
| §6.17 JMH sketch | ok (`java.util` failure reproduces; rest configures) | — | — | — | ok (unpublished) | — |
| SD-29/SD-33 reflection & keep rules | — | — | ok | — | ok (kept `HttpTransport` members cover overrides) | — |
| SD-53 class-name checks | — | — | — | — | FIXED N4 (obfuscation limitation) | — |
| SD-54 Retry validation | — | — | FIXED I9 (zero refusal) | — | — | — |
| SD-74 jvm-default | — | — | probe sources read (B.4), not re-run | ok | — | FIXED I10 (departure recorded) |
| SD-75 SPI rules | — | — | FIXED I6 (Tracer) | FIXED N2/N3 (+Span, ContextScope) | — | FIXED (collections) |
| SD-93 Breaking derivation | — | — | FIXED I14 (@Throws, synthetic stubs) | — | — | — |
| SD-99 internal tier | ok (probe: dumps exclude object + facade) | FIXED N6 (Java bypasses opt-in) | ok | — | FIXED I13 (sdk-core must opt in) | ok |
| SD-100/101 moves, renames | not compiled (prose) except root Builder + config.Clock | — | listed by others; FIXED I12 (fold) | — | — | ok |
| SD-102 Span/OTel module | not compiled (prose); OTel 1.69.0 classes major 52 checked | — | listed; FIXED (Span implementers) | FIXED (Span in SPI list) | ok (unpublished) | — |
| SD-104 JDK create(readTimeout) | probe compiled | FIXED I11 | FIXED I11 (create$default) | — | — | — |
| SD-106/107 | — | — | listed by others (toByteBuffer) | — | — | — |
| §8.1 | — | — | updated | — | — | — |
| §8.2 | — | — | FIXED I7, N1 | — | — | — |
| §8.3 | — | — | FIXED I8 | — | — | — |
| §5.1 modules | — | — | — | — | ok (targets 8/11, unpublished kit/bench/otel, mockwebserver3 is Java 8) | — |

## Findings (all fixed in the document unless marked)

- I1 issue (§6.14): `DeadlineExceededException(message, cause = null)` had no `@JvmOverloads`; Java `new
  DeadlineExceededException("x")` → "required: String,Throwable" (probe). Contradicts SD-75 and sibling
  `NetworkException`'s three constructors. Fix: `@JvmOverloads constructor`.
- I2 issue (§6.4, PLUG-16): `FailureHook.onFailure` lacked `@Throws`; PLUG-16 says a hook may throw an IOException to
  replace the error, which a Java lambda cannot ("unreported exception IOException"). Fix: `@Throws`; §3 row 34; SD-75.
- I3 issue (§6.8, SD-57): `TokenRequest(public val scopes)` public constructor, identity equality, mutable list, yet the
  token cache key. Fix: private ctor + `TokenRequest.of(scopes)` (unmodifiable copy), value equality; probe run on JDK 8
  (equal for equal lists; caller mutation ignored; `add` throws UOE). SD-57's sentence (another reviewer had written
  "keyed by the scope list; TokenRequest compares by identity") reconciled to the value type.
- I4 issue (§6.1/§6.4/§6.8, CLAUDE.md conventions): builders shown without the `Builder<T>` supertype every base builder
  has; plugins without `newBuilder()` their predecessors (`HttpRetryOptions` etc.) had; `RequestOptions.Builder` would
  lose its supertype and `Builder(RequestOptions)` ctor (unlisted binary break). Fix: `SdkBuilder<T>` on all builders,
  `newBuilder()` on plugins and `SecurityRequirement`, both RequestOptions.Builder ctors; §6 intro rule (others later
  pointed the alias at the root-package `Builder`, SD-100).
- I6 issue (SD-75, #366): `Tracer` kept `startSpan`'s default argument beside the new overload → `startSpan$default`
  stays, two Kotlin routes; #366 asks to remove both. Fix: SD-75, §7.1, §8.2 list the default argument/stub.
- I7 issue (§8.2): unlisted breaks — `Paginator(HttpClient…)` ctors, `AsyncPaginator(AsyncHttpClient…)` and its three
  executor overloads, `HttpPipeline`'s `HttpClient` supertype, `HttpPipelineBuilder` public ctors/`from`/`appendAll`/
  `prependAll`, `NoopHttpTracerFactory` + `InstrumentationContext.httpTracerFactory` (also §7.1), adapter functions
  per module (`completableFutureOf`, `readServerSentEventsAsFlux`, Netty argument order), `readServerSentEvents`
  `@JvmSynthetic`, `create$default` (SD-104). Evidence: base dumps.
- I8 issue (§8.3, refusal-regression): `AsyncPaginator` without executor ran inline at base, now ISE; second subscriber
  to `toFlux()` accepted at base, now ISE. Added rows.
- I9 issue (SD-54): "rejects a zero or negative duration" refuses `fixedDelay(ZERO)`/`maxDelay(ZERO)` that RECOV-34
  allows and base tests use (`RetryRecoveryTest:204`). Fix: negative only.
- I10 issue (SD-74, SD-91, §9.3): kotlin-jvm 1.10 departure recorded only in the PR body; departures.md is where style
  review reads it. Fix: recorded there under SD-91's precondition; tags/releases = 0 evidence added.
- I11 issue (SD-104): "`create(client, readTimeout)` (`@JvmOverloads`)" — Java's two-arg `create` is `responseTimeout`
  (javac binds it so, probe); adding the parameter moves `create$default`. Fix: appended last, Java/Kotlin spelling
  stated, rejected alternative, §8.2 row.
- I12 issue (SD-101): `fold` over `Supplier`/`Function` cannot stay `inline` (-Werror "expected performance impact…")
  and non-local `return` stops compiling ("'return' is prohibited here"); "(Kotlin lambdas still convert)" incomplete.
- I13 issue (SD-99): `sdk-core` itself must opt in (probe: same-module use fails); omitted from the module list.
- I14 issue (SD-93): Breaking derivation lacked `@Throws` changes (api-lessons) and synthetic-stub reading.
- N1 nit (§8.2): "Each Default*Step, *Options, *Condition, *Predicate" missed §7.2's other moved types.
- N2 nit (SD-75): "internal constructors" where several are private; list incomplete (SecurityRequirement, TokenRequest,
  HttpPipeline(.Builder); Span, Tracer, ContextScope on the user side).
- N3 nit (SD-75): "no Kotlin function type in a published signature" unscoped universal (Tristate.fold etc. at base);
  now scoped and tied to SD-101/102.
- N4 nit (SD-53): name-based event-loop check defeated by consumer obfuscation; limitation now stated.
- N5 nit (§6.18, block 1): "not compiled" markers on shapes now compiled; updated.
- N6 nit (SD-99): Java ignores opt-in markers; stated.
- N7 nit (SD-47, §6.1): `Restorer.restore(): AutoCloseable` → `ContextScope` (Java catch-Exception, probe); §3 row 33.
- Collections (SD-75): added the returned-collections rule + build-time copies of SPI-returned sets + downcast tests
  (part of N2/N3 fix).

Suggestions (not changed; approved names):
- S1 `Sender.events(...)` (Flow and Flux) reuses "events" — the pipeline event system's word — and the two adapters'
  `events(request)` are ambiguous in one Kotlin file; `serverSentEvents` would be unambiguous.
- S2 `CapturedContext.run(Runnable)`: Kotlin `call.context.run { 42 }` resolves to the member and returns Unit (probe,
  recorded in §B.1).
- S3 common-import clashes: `plugins.Retry` vs `reactor.util.retry.Retry`, `Subscription` vs
  `org.reactivestreams.Subscription`, `Call`/`Interceptor`/`Authenticator` vs `okhttp3.*`, `EventHandler` vs
  `java.beans.EventHandler`.
- S4 new package cycle `http.request` (RequestOptions.security) ↔ `auth`; base is acyclic there; no rule forbids it.

## Not fixed / collisions

- Concurrent changes by others (HttpClient → HttpTransport, nested HttpPipeline.Builder, SD-98–SD-107, the negative
  maxRetries §8.3 row) were recompiled and kept; no conflict except SD-57's TokenRequest wording (reconciled above).
- One `sed -i` on three code-comment lines (tiny window; content verified afterwards).

## Unreached

- `:sdk-shrink-test:r8Run` with the changed keep rules: not runnable here (Google Maven, M12); reasoned only.
- B.4 `-jvm-default` binary probe: sources read, not re-run.
- Kit public surface (`HttpPluginContract`, `PluginHarness`, `HttpTransportContract`): no signatures in the doc.
- SD-101 renamed builders, `ProxyOptions.builder()`, `ClientLogger`; SD-102 `Span.traceId`/`OpenTelemetryTracing`;
  payload classes other than `RetryScheduled`; `ServerOverrideRetryPredicate` body: prose only, not compiled.
- Transport dumps' `proxy(ProxyOptions)` descriptor change after SD-100: reasoned, not compiled.
