# design-r2 — contract-api

Document: `docs/superpowers/specs/2026-12-16-pipeline-plugins-system-design.md` (the system design), base `a204323`.
Skills loaded: `java-sdk-reviewing-prs` contract / developer-experience / consistency references,
`java-sdk-changing-the-public-api` (SKILL.md + api-lessons.md), `java-sdk-checking-style` (+ departures.md); styleguide
`kotlin/12-module-organization.md` (rule 12.5), `kotlin/07`, `kotlin/02`, `kotlin/10` searched for shadowing rules.

## Probe setup

`/tmp/claude-0/s/270675820248/scratchpad/probes/contract-api-r2/` — round 1's Gradle 9.5.0 / Kotlin 2.4.0 project
(root build's options, BCV 0.16.3) copied and extended:
- `lib/sdk-core-r2.jar`: the `a204323` jar minus the classes §6 and SD-101/102 replace.
- `core`: every §6 block as now written, plus SD-101/102 shapes (Tristate/JsonField fold, `client.ProxyOptions`,
  ClientLogger, the four data classes as final classes, `@JvmSynthetic readServerSentEvents`, Span/Tracer/NoopSpan),
  every SD-70 payload class with `CallPhase`, `CapturedContext.restore()`, typed Retry/RedirectContext,
  `HttpLogLevel.fromConfiguration` in `plugins`.
- `coroutines`, `reactor`, `netty` (`serverSentEvents`), `otel` (opentelemetry-api 1.69.0), `kit` (junit-jupiter
  5.10.2, mockwebserver3 5.0.0), `fixtures` (stand-ins for sdk-core test fixtures), `bench` (current §6.17 sketch,
  configured in both modes), `m11`/`j8on11` (JVM-target boundary), `renames/` (nested Builder renames, kc.sh + javac).
- `javause`: `JavaUse.java` (round 1, updated), `JavaUse2.java` (every member round 1 did not call, SD-101/102, kit
  subclasses, OTel), `JavaEvents.java` (every payload getter) — JDK 8 javac `-Xlint:all`; `neg/` negative probes.
- `kuse`: Kotlin callers (`fold` lambdas, `ClientLogger(X::class.java)`, `restore().use { 42 }`, aliased adapters).
- `neg101/`: fold non-local return, inline over SAM, invariant `Function<T, R>`.
- `jvmdef/`: B.4 binary probe (lib in `enable` vs `no-compatibility`; consumers in `disable`/`enable`).
- `b4/nocompat`, `b4/base`: full B.4 re-run (`--rerun-tasks --no-build-cache`), base coverage.
- `negdur/`: base retry options with negative durations.

## Round-1 fixes re-verified in the current text

I1 (DeadlineExceededException @JvmOverloads) holds; I2 (FailureHook @Throws) holds; I3 (TokenRequest private + of) holds;
I4 (SdkBuilder, newBuilder, RequestOptions.Builder ctors) holds; I6 (Tracer default/companion) holds in SD-75, §7.1,
§8.2; I7 rows present; I8 rows present; I9 holds (extended, F3); I10 holds (SD-74); I11 holds (SD-104); I12 holds
(extended, F2); I13 holds; I14 holds (SD-93); N1–N7 hold. The `HttpPipeline.Builder` comment had been corrected by
others ("compiled nested in §B.1's last run"), still true after the third run.

## Matrix (rows = sections/components; columns = checks)

C = compiles under build flags; J = Java 8 caller; B = binary/dump/Breaking; S = SPI stability; M = module boundary,
JVM target, scopes, keep rules, ServiceLoader; N = names, placement, conventions.

| Row | C | J | B | S | M | N |
|---|---|---|---|---|---|---|
| §6.1 Sender | ok | ok (+`executor()`) | ok | ok | — | ok |
| §6.1 Call/TimedWait | ok | ok (every member now called) | ok | ok | ok (`AtomicIntegerFieldUpdater` reach named, SD-87) | ok |
| §6.1 AttributeKey, RequestOptions | ok | ok (getters, both ctors, xFrom) | FIXED F12 (setter validation kept) | ok | — | ok |
| §6.1 Chain | ok | ok | ok | ok | — | ok |
| §6.1 propagators / CapturedContext | ok | FIXED F6 (`run(Runnable)` fails Java I/O) | new type | ok | — | FIXED F6 (shadows stdlib `run`) |
| §6.3 HttpTransport/TransportFailures | ok | ok (+`interrupted`) | listed | ok | FIXED F1 (`HttpClient` keep rule) | ok |
| §6.4 HttpPlugin/Order/hooks/HttpPipeline | ok | ok (+`after`, `andBefore`, scheduler, clock) | ok | ok | — | ok |
| §6.8 Redirect/Retry/Auth/Logging/… | ok | ok (every builder setter, newBuilder, IDs) | ok | ok | — | FIXED F14 (context dup names, types) |
| §6.8 SecurityRequirement | ok | ok | ok | ok | — | FIXED F13 (public Builder ctor) |
| §6.8 HttpLogLevel companion | ok (was "not recompiled") | ok (both arities) | moved, listed | — | — | ok |
| §6.8 authenticators, TokenRequest | ok | ok (query, cookie, getScopes) | ok | ok | — | ok |
| §6.9 events/Monitor | ok | ok (every getter) | new | ok | — | FIXED F5 (payload types, `CallPhase`) |
| §6.10 paginators | ok | ok (+collectAll, forEachPage) | listed | — | — | ok |
| §6.12 adapters | ok | ok (Coroutines facade needs both args: Kotlin-first, no defect) | listed | ok | ok | FIXED F15 (`events` → `serverSentEvents`) |
| §6.13 buffered/peek | ok | ok (+`getResponse`) | additive | — | — | ok |
| §6.14 DeadlineExceededException | ok | ok (1-arg ctor, isRetryable) | additive | — | — | ok |
| §6.15 kit surface | FIXED F4 (written, compiled) | ok (Java subclasses both contracts) | unpublished | — | FIXED F4 (api scopes, package, listener SPI file) | ok |
| §6.17 JMH sketch (changed by others) | configures, default and `-PjmhLatency` | — | — | — | ok (unpublished) | — |
| §6.18 SD-101 shapes | FIXED F2 (variance) | ok (fold lambdas, ProxyOptions, ClientLogger, data → final) | FIXED F9, F11 | — | — | ok |
| §6.18 Request/Response/Configuration.Builder | ok (`renames/`, `@ConsistentCopyVisibility` as base) | ok (nested + root `Builder` in one file) | FIXED F9 | — | FIXED F1 (keep rules) | ok |
| §6.18 SD-102 Span/Tracer/OTel | ok | ok (Java Span/Tracer abstract-only; OTel `tracer`) | listed | ok | FIXED F8 (scopes, package) | FIXED F7 (isRecording) |
| SD-10 package cycle (r1 S4) | — | — | — | — | — | DECIDED (kept; base already cyclic, evidence) |
| SD-12 import clashes (r1 S3) | — | — | — | — | — | DECIDED (kept, reasons) |
| SD-16 validation | — | — | FIXED F12 | — | — | ok |
| SD-54 retry durations | — | — | FIXED F3 (negative fixedDelay refusal) | — | — | — |
| SD-74 / B.4 jvm-default | re-run: −106/−1, 0 added; 2,950 tests pass; 6,523/6,869 → 6,523/6,833 | binary probe widened, all run | ok | ok | — | ok |
| SD-76/77 kit module | ok | ok | — | — | FIXED F4; Java 8 → 11 dependency refused (probe) | ok |
| SD-87 keep rules / R8 | — | — | — | — | FIXED F1; `r8Run` unreached | — |
| SD-4 build files | — | — | — | — | FIXED F16 (BCV ignore timing) | — |
| §8.1 | — | — | FIXED F9 | — | — | — |
| §8.2 | — | — | FIXED F9, F11 | — | — | — |
| §8.3 | — | — | FIXED F3, F10 | — | — | — |
| §5.1 modules | — | — | — | — | ok (targets, published flags) | — |
| §3 table, header list | — | — | — | — | — | updated (rows 35, 36; SD-47, SD-80) |
| Appendix B.1 / B.4 | — | — | — | — | — | updated (third run; B.4 re-run) |

## Findings (all fixed in the document)

- F1 issue (SD-87, §7.1): `sdk-core.pro` keeps `Request$RequestBuilder`, `Response$ResponseBuilder` and `HttpClient`
  by name; SD-101 renames the builders and SD-87 updated only the `AsyncHttpClient`/`HttpTransport` rules. A `-keep`
  naming a missing class keeps nothing, and §7.3's grep would also pass if the lines were deleted. Round-1 miss (cells
  SD-29/SD-33 M, SD-100/101 M). Fix: SD-87 renames them in S2; §7.1's row says renamed, not deleted; SD-87 also names
  the `AtomicIntegerFieldUpdater` reach the shrink test exercises.
- F2 issue (SD-101, §6.18): "take `Supplier` and `Function`" — `Function<T, R>` on covariant `Tristate<out T>` fails
  "type parameter 'T' is declared as 'out' but occurs in 'invariant' position" (`neg101/Invariant.kt`). Round-1 miss
  (cell SD-100/101 C). Fix: `Supplier<out R>`, `Function<in T, out R>`; compiled block in §6.18.
- F3 issue (SD-54, §8.3, refusal regression): at `a204323` `fixedDelay(-5 ms)` is accepted and the retry re-sends at
  once (503 then 200 → 200 after two sends); `baseDelay`/`maxDelay` negative already threw at `DefaultRetryStep`
  construction (`negdur/`). The new rejection of a negative `fixedDelay` was unlisted. Round-1 miss (cell SD-54 B).
  Fix: SD-54 text and a §8.3 row.
- F4 issue (§6.15, SD-76): kit surface had no signatures. Written and compiled (PluginHarness, Route,
  HttpPluginContract, HttpTransportContract), Java 8 subclasses compile; SD-76 now gives package, `api` scopes
  (sdk-core, its test fixtures, junit-jupiter, mockwebserver3), launcher/testkit deps, EngineTestKit self-test
  mechanism, and the `LauncherSessionListener` service registration; §6.15 says which two §10.3 rows are subclass tests.
- F5 issue (§6.9): payload field types unspecified, `phase` untyped. All eleven payload classes and `CallPhase` written
  and compiled, every getter read from Java.
- F6 issue (SD-47, §6.1; round 1 S2): `call.context.run(Runnable)` — a Java body wrapper doing I/O fails "unreported
  exception IOException" (`neg/RunIo.java`); in Kotlin the member shadows stdlib `run`. Decided `restore():
  ContextScope` (try-with-resources / `use`) — **needs maintainer confirmation**; §3 row 35, header list, B.1.
- F7 nit (SD-102): "(today's `isValid`)" — base `makeCurrentWithLoggingContext` checks `isRecording`; the change
  (non-recording spans with valid ids get MDC keys) is now stated.
- F8 issue (SD-102): OTel module's package and scopes unstated; its MDC test cannot pass under `slf4j-nop`
  (`NOPMDCAdapter`, javap). Fix: package, `api` scopes, catalog entries, `BasicMDCAdapter` as `MdcSnapshotTest` does.
- F9 issue (§8.1, §8.2): unlisted binary breaks — `Request/Response/Configuration.builder()`/`newBuilder()` return
  descriptors, transports' `Builder.proxy(util.ProxyOptions)`, builders' `generics.Builder` supertype (swept with a
  script over every base dump: each surviving member naming a moved, renamed or deleted type). Round-1 miss (cell §8.2
  B). Fix: two §8.2 rows amended/added, §8.1 transport row.
- F10 issue (§8.3): `kotlin-reflect` leaves `sdk-core`'s runtime classpath (SD-100) — unlisted dependency break. Row
  added.
- F11 nit (§8.2): `readServerSentEvents` row implied a lost signature; the dump keeps the line as `synthetic` and
  compiled Java callers link (probe). Row and SD-101 clarified.
- F12 nit (SD-16): "`build()` rejects" — base rejects in the setters; reworded to keep base behaviour.
- F13 nit (§6.8): `SecurityRequirement.Builder` had an implicit public ctor beside `builder()` (one-public-name,
  sibling builders internal). Round-1 miss (cell §6.8 auth N). Fix: `internal constructor()`.
- F14 nit (§6.8): `RetryContext`/`RedirectContext` listed in comments only, with `attempt`/`hop` duplicating
  `call.attempt`/`call.hop`. Typed properties written; duplicates dropped.
- F15 nit (SD-80/82, §6.12, §8.2, §10.5; round 1 S1): `events` reuses the pipeline event system's word. Decided
  `serverSentEvents` in both adapters — **needs maintainer confirmation**; §3 row 36, header list.
- F16 nit (SD-4): BCV fails configuration when `ignoredProjects` names a missing project ("Cannot find excluded project
  kit in all projects", probe); include/ignore/kover lines now land together.

Decisions with reasons (round-1 suggestions): S3 import-name clashes kept (SD-12); S4 package cycle kept (SD-10: base
already has four multi-package SCCs, `http.request → http.common → util → auth → http.request`, rule 12.5 is about
modules).

## Collisions

Concurrent edits landed throughout (SD-62/OTel span kinds, §10.2's shrink-test subclass in its own test source set,
§6.17's two-mode JMH sketch, `HttpPipeline.Builder` comment). §10.2's shrink-test fix matched my probe (Java 8 → 11
dependency refused) and SD-76 now cites it; the new §6.17 sketch configured in both modes. Two re-wraps used a short
Python read-modify-write of one paragraph or two table cells (tiny window; verified afterwards).

## Unreached

- `:sdk-shrink-test:r8Run` (keep-rule renames, the `AtomicIntegerFieldUpdater` and `Class.forName("org.slf4j.MDC")`
  reaches): dl.google.com refused by this session's network (HTTP 403); maven.google.com redirects there.
- Kit and OTel behaviour (contract cases, span parenting/kinds): signatures compiled only, nothing run.
- sdk-core's real test fixtures (`FakeHttpTransport` etc.): stand-ins in the probe.
- Ledgers: out of this round's scope.
