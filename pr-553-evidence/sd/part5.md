
---

## Appendix A — Where each open point is settled

Every open decision, conflict and spec contradiction found while preparing this design, described by its subject, with
the decision that settles it. "Overrules" marks the places where this design departs from the recommendation it was
offered, with the reason.

### A.1 Open decisions

| # | Subject | Settled by | Note |
|---|---|---|---|
| 1 | Where today's allocation baseline comes from | SD-5 | |
| 2 | Scenario map between today's pipeline and the new one | SD-5 | adds `standard`, `oneHook`, `timeout`, `monitorIdle` |
| 3 | CI wiring of the gate | SD-7 | overrules "a step kept out of `check`": a gate local builds do not reach is a check that does not reach |
| 4 | JVM the gate measures on | SD-8 | overrules "CI's JDK only": JDK 21 hides the engine's frames (M8) |
| 5 | Margin | SD-6 | |
| 6 | Placement of the engine spike | SD-3 | overrules "throwaway branch first" (needs maintainer confirmation) |
| 7 | Final package of the runtime | SD-10 | |
| 8 | Name collisions while old and new coexist | SD-11 | |
| 9 | Rule for intermediate states | SD-2 | overrules "one `apiDump` at the end": commits must build |
| 10 | Retry math copied or moved | SD-55 | moved once |
| 11 | Which `HttpClient` member is abstract | SD-29, SD-11 | |
| 12 | `sendAsync` signatures | SD-14 | |
| 13 | How adapters find the pipeline's executor | SD-14, SD-79 | |
| 14 | Name of the coroutine send function | SD-80 | |
| 15 | An `Order` API that compiles | SD-37 | |
| 16 | Hook interface names | SD-12 | |
| 17 | Fate of `HttpPipeline.of` and `standard` | SD-13 | |
| 18 | Scope of `Call.NONE` | SD-18, SD-19 | adds the second fast path |
| 19 | `attempt`, `hop`, retry budget | SD-20 | |
| 20 | Retry-safety with the idempotency header | SD-55 | |
| 21 | Where Retry learns the idempotency header | SD-54 | |
| 22 | Redirect's own stripping vs the secret check | SD-46 | |
| 23 | Trust for nested and paginated sends | SD-44, SD-45 | overrules "file the paginator case separately": the PR creates the hole by moving paginators to `Sender` |
| 24 | Builder methods a plugin's `install()` may call | SD-35 | `propagate` and `eventSink` allowed |
| 25 | Event sink shape | SD-70 | sinks are asked per emission (subscriptions change at run time) |
| 26 | Side pipeline contents | SD-52 | |
| 27 | Where the tracer is configured | SD-62 | |
| 28 | Deadline and cancellation exception types | SD-22 | |
| 29 | Owner of `Response.buffered/peek` | SD-28, SD-4 | `buffered` fails past its cap instead of truncating |
| 30 | Propagators and `MdcSnapshot` | SD-48, SD-49 | MDC propagator only when SLF4J loads |
| 31 | Event-loop executor rejection | SD-53 | |
| 32 | How `describe()` knows the transport is non-blocking | SD-33 | |
| 33 | Auth families the approved delete list omits | SD-60, SD-61, §1.4 | overrules "decide `BearerTokenProvider` later": its consumers are all deleted |
| 34 | API-key placement | SD-41, SD-57 | overrules "header and cookie only": the registry gains query parameters |
| 35 | `requiresSdk` comparison | SD-39 | adds the `unknown`-version rule |
| 36 | `Monitor` async delivery | SD-72 | |
| 37 | Metrics SPI in core | SD-69 | needs maintainer confirmation |
| 38 | `HttpTracer` and `HttpTracerFactory` | SD-58 | needs maintainer confirmation |
| 39 | Publishing the kit before the support matrix | SD-77 | |
| 40 | Kit runtime coverage | SD-78 | |
| 41 | `-jvm-default` scope and timing | SD-74 | |
| 42 | Spec rewrite scope | SD-89 | `PIPE` continues so the skills lint keeps reaching stale citations |
| 43 | Other files (`CLAUDE.md`, README, docs, skills) | SD-90, SD-91 | overrules "leave historical docs untouched": each gets a revision line |
| 44 | SSE parser visibility | SD-83 | overrules "public parser": no production caller outside `sdk-core` |
| 45 | Closing set | SD-92 | |
| 46 | Pull request title | SD-93 | |
| 47 | Event API before the built-ins | SD-1 | |
| 48 | Netty adapter shape | SD-81 | |
| 49 | Defaults (`maxWait`, hop limit, preview size, refresh-ahead) | SD-54, SD-59, SD-62, SD-57 | `maxWait` 60 s, not the 8 s backoff cap |
| 50 | Unchecked exceptions from user code | SD-23 | |
| 51 | `HttpPipeline`'s public surface | SD-13 | |
| 52 | When `install()` runs | SD-35 | |
| 53 | OkHttp time-to-headers bound | SD-30 | overrules "an SDK timer thread": Okio's `AsyncTimeout` already provides the watchdog |

### A.2 Conflicts between issues, the approved design and the repository's rules

| # | Subject | Settled by |
|---|---|---|
| 1 | Context capture specified by both #528 and #533 | SD-4 |
| 2 | Response helpers assumed to exist | SD-28, §3 row 4 |
| 3 | #453's file fast path mapped to #531 instead of logging | SD-63 |
| 4 | Metric removal with three owners and a leftover SPI | SD-69 |
| 5 | SEAM-18's paraphrase vs the adapters' default pools | SD-79, §3 row 12 |
| 6 | "No per-thread call state" vs `Monitor`'s drop flag | SD-71, §3 row 22 |
| 7 | Retry-safety worded three ways | SD-55 |
| 8 | Blocked-by cycles (#527↔#536, #532↔#534, #533↔#535, #528's test needing #529 and #535) | SD-1, SD-4 |
| 9 | Events ordered after the built-ins that raise them | SD-1 |
| 10 | Benchmark scenario labels vs today's code | SD-5 |
| 11 | A separate CI job vs one `build` job | SD-7, §3 row 17 |
| 12 | Query and cookie API keys vs a header-only registry | SD-41, SD-57 |
| 13 | Coroutine extension shadowed by the member | SD-80, §3 row 3 |
| 14 | `sendAsync` signatures that do not compile | SD-14, §3 row 1 |
| 15 | `Order` API that does not compile | SD-37, §3 row 2 |
| 16 | Adapter default executor vs a `Sender` with no executor accessor | SD-14, SD-79 |
| 17 | How many MDC copies the propagator replaces | SD-48 |
| 18 | Support matrix (#457) owned by no issue | SD-77 |
| 19 | `-jvm-default` applied after the shrink test and the kit | SD-74, SD-87 |
| 20 | Spec sections changed but not listed | SD-89, §9.1 |
| 21 | Closing sets that differ between #542, the design and #552 | SD-92, §1.2 |
| 22 | Cross-origin `Cookie`/`Proxy-Authorization`: Redirect or the secret check | SD-46 |
| 23 | ThrowOnHttpError's runtime exception vs `FailureHook`'s `IOException` | SD-23 |
| 24 | Tracer location | SD-62 |
| 25 | A "companion spec" that does not exist | SD-95 |
| 26 | Spec ids that must move (OBS-31, SEAM-2) | SD-89, SD-69 |
| 27 | "One field check" claimed to be verified by an allocation gate | SD-73 |

### A.3 Contradictions between the approved design and `docs/product-spec.md`

| Requirement | Subject | Settled by |
|---|---|---|
| BODY-5 | body-less re-send only for idempotent methods | SD-55 |
| RETRY-5 | re-sendable iff (no body ∧ idempotent) ∨ (body ∧ replayable) | SD-55 |
| RETRY-7 | a bare POST gets exactly one attempt | SD-55 |
| XCUT-10 | retry-safety; bare POST never retried | SD-55 |
| RETRY-4 | no-response failures, read timeouts included, always retryable | SD-22 |
| RETRY-24 | read-timeout subtype of interrupted I/O stays retryable | SD-22 |
| TRANSPORT-4 | read/response timeout → retryable `NetworkException` | SD-22 |
| TRANSPORT-20 | every no-response failure, timeouts included, → retryable type | SD-22 |
| XCUT-2 | every timeout (a deadline elapsing) retryable | SD-22 |
| XCUT-4 | exactly two error branches | SD-22 |
| RETRY-20 | a hint beyond the deadline is clamped and waited | SD-55 |
| ASYNC-3 | cancel without interrupt does not interrupt | SD-27 |
| BODY-22 | response logging drains once, eagerly, to a cap | SD-63 |
| BODY-23 | fits-cap: every read a fresh repeatable view | SD-63 |
| BODY-24 | over-cap: prefix replay then live tail, second read fails | SD-63 (kept inside opt-in read-ahead) |
| XCUT-17 | redirect hygiene judged against the seed origin | SD-40, SD-46 |
| NFR-2 | an optional unit depends on core plus at most one library | SD-78 |

### A.4 Other gaps found while preparing this design

| Subject | Settled by |
|---|---|
| `Configuration`-sourced default timeouts (#467's comment, closed #150) | SD-98 |
| Query-placed secrets not stripped by a header-only check | SD-41 |
| Transport-native redirects bypassing the Redirect slot and the secret check | SD-31 |
| Types the approved delete list omits (auth ladder, `KeyCredential`, `BearerTokenProvider`) | SD-60, SD-61 |
| Paginator next pages becoming trusted (#268) | SD-44 |
| MDC propagator where SLF4J is absent (#473, #232) | SD-48 |
| `Response.buffered/peek` described as existing | SD-28 |
| Closed #44's per-attempt header and closed #42's server override | SD-54 |
| Closed #9 (downgrade hop forwarded credential-free) | SD-43 |
| Closed #17 (body-less POST not retried) | SD-55 |
| Closed #63 (descriptor ladder) | SD-60 |
| #463's token credential holding a sender | SD-57 |
| #406's `null` executor meaning "inline" | SD-84 |
| #401's bridge classifying without the call | SD-32 |
| #346's `bufferErrorBody` cap vs `buffered(maxBytes)` | SD-28 (#346 stays open) |
| #405's two default header lists | SD-55 |
| #374 and #396 vs an internal API tier (#469) | SD-49 (#396 stays open) |
| Plugin access to trace identity (CTX-14) | SD-48 (the call span is current on every engine segment) |
| `requiresSdk` with an unknown SDK version (PLUG-8) | SD-39 |
| Secret check on the side pipeline (CALL-13) | SD-52 |
| Pooled-thread poisoning by cancellation interrupts (ASYNC-4) | SD-27 |
| Interrupting a sync caller parked on a suspended engine | SD-26 |
| A throwing raw `EventSink` (OBS-20, XCUT-20) | SD-70 |
| Reject or clamp an invalid `maxRetries` (RECOV-34 vs RETRY-41) | SD-16 |
| One `Retry-After` header precedence (RETRY-21) | SD-55 |
| `sendAsync` without an executor: thrown or through the future (ASYNC-2) | SD-14 |
| §5.1's "or plaintext URLs" | §3 row 8 |

---

## Appendix B — Probes behind the measurements

Each probe ran at `a204323` on Ubuntu with OpenJDK 8u514, 11.0.33 and 21.0.13 installed, Gradle 9.5.0 (wrapper) and the
Gradle cache's Kotlin 2.4.0 compiler. Nothing in the repository was changed by them.

**B.1 API shapes compile and serve Java.** `org.jetbrains.kotlin.cli.jvm.K2JVMCompiler` from
`kotlin-compiler-embeddable-2.4.0.jar` (with `kotlin-stdlib`, `kotlin-reflect`, `kotlin-script-runtime`,
`kotlin-daemon-embeddable` 2.4.0, `trove4j` and `kotlinx-coroutines-core-jvm` 1.8.0 on the compiler's own classpath), run
as `-jvm-target 1.8 -jdk-home <JDK 8> -Xexplicit-api=strict -Werror -jvm-default=no-compatibility -no-stdlib -cp
kotlin-stdlib-2.4.0.jar:sdk-core-0.0.1-alpha.1.jar` (the jar built at `a204323`) over §6's declarations with each
package prefixed `probe.` and bodies stubbed. The adapters compiled additionally against kotlinx-coroutines-core-jvm
1.11.0, reactor-core 3.8.5 with reactive-streams 1.0.4, and netty-common 4.2.13.Final (the catalog's versions). Then a
Java class compiled with JDK 8 `javac -Xlint:all` against the output: it implements `HttpPlugin` and `Authenticator`
overriding only their abstract members; passes lambdas for `HttpClient`, `Sender`, the hooks, `Interceptor`,
`RetryPredicate`, `RetryDelay`, `RedirectPredicate`, `IdempotencyKeyGenerator`, `TimedWait` and `EventHandler`; calls
`onRequest(Position, hook)` (the `@JvmOverloads` arity), `Order.before(…).andAfter(…)`,
`HttpPipeline.builder(…).install(…)…build()`, the inherited `sendAsync(request)`, `new AsyncPaginator<>(pipeline, …)`,
`ResponseExtensions.buffered`; and closes a `Subscription` in try-with-resources. Result: the compiler exits 0 with no
diagnostic; `javac` exits 0 with one lint warning (the unused resource variable). `javap` shows every default member as a
JVM `default` method and no `$DefaultImpls` class.

**B.2 Three approved shapes that do not compile.** Same compiler and flags on three minimal files:
`HttpPipeline : Sender` with `sendAsync(…, executor: Executor? = null)` → "accidental override: The following
declarations have the same JVM signature (sendAsync(…Executor;)…CompletableFuture;)"; `Order` with companion
`@JvmStatic before(vararg)` and instance `before(vararg)` → four "platform declaration clash" errors; `suspend fun
Sender.send(request, options)` beside the member → "this extension is shadowed by a member", failing under `-Werror`.

**B.3 Frames of a suspend chain that never suspends.** A Kotlin file with `runCall → redirectSlot → retrySlot →
loggingSlot → transportLeaf`, the leaf returning through `suspendCoroutineUninterceptedOrReturn` without suspending,
started with `startCoroutineUninterceptedOrReturn` on a 16-byte receiver; the same chain written as plain functions for
comparison. Allocation measured with `com.sun.management.ThreadMXBean.getThreadAllocatedBytes` over 2,000,000 calls
after 10,000,000 warm-up calls. Bytes per call (bare call / plain chain / suspend chain with a new completion / with a
shared completion): JDK 21.0.13: 16 / 16 / 16 / 16; JDK 11.0.33: 16 / 16 / 184 / 168; JDK 8u514: 16 / 16 / 224 / 232.

**B.4 `-jvm-default=no-compatibility`.** In a clone of `a204323`, `jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)` in
the root `KotlinCompile` block, `./gradlew apiDump`, `./gradlew build -x :sdk-shrink-test:r8Run`, `koverXmlReport`:
`sdk-core.api` −106 lines, `sdk-io-okio3.api` −1, 0 added; every test passes; line coverage 6,523/6,869 → 6,523/6,833.
Binary probe: consumers compiled against an `enable` build of a two-method interface run against a `no-compatibility`
build: a Java implementer not overriding the default, Kotlin implementers compiled with `disable` and with `enable`, and
a Java `invokevirtual` of a bridge the new build removed all run. Flag forms: `-Xjvm-default=all` is an error under
`-Werror` ("-Xjvm-default is deprecated"); `JvmDefaultMode` in `kotlin-gradle-plugin-api-2.4.0` has `DISABLE`, `ENABLE`,
`NO_COMPATIBILITY`.

**B.5 Timeouts and aborts.** Java programs against a local server that sends headers at once and then a 6-byte body
one byte every 600 ms, or that delays its headers: OkHttp 5.0.0 with `call.timeout(1 s)` → the body read fails at 1,002 ms
(`InterruptedIOException: timeout`); JDK `HttpRequest.timeout(1 s)` on 11.0.33 and 21.0.13 → the body reads fully in
about 3.6 s. JDK `sendAsync(…).cancel(true)` and an interrupt of a thread in `send`: on 11.0.33 the server wrote the whole
response; on 21.0.13 the server's write failed. OkHttp `call.cancel()` from another thread 300 ms into a blocked
`execute()` → `SocketException: Socket closed` at 301 ms, `isCanceled = true`, interrupt flag clear.

**B.6 JMH and the gate.** In a clone of `a204323`: `me.champeau.jmh` 0.7.4 (latest on the plugin portal), jmh-core 1.37
(also 1.36 for the JDK 8 row), benchmarks over a fake transport lambda returning a pre-built `Response`, 3 × 1 s
warm-up, 3 × 1 s measurement, one fork, `-prof gc`, the launcher set through the task's `javaLauncher`. Results: M7.
Without `slf4j-nop` at JMH run time every benchmark threw `NoClassDefFoundError: org/slf4j/LoggerFactory` and the build
passed (`failOnError` false by default). A `verifyAllocations` task parsing `build/results/jmh/results.json`, wired into
`check`: `./gradlew build --dry-run` schedules it; it passes at the measured baseline with 1 B tolerance and fails with a
planted baseline `standardPipeline=700` ("760.0009 B/op > 700.0 + 1.0"); with 0 B tolerance it failed on
`264.00015 > 264.0`. `JMHTask` is `@DisableCachingByDefault`, so it runs on every CI build.

**B.7 Virtual-thread path from a Java 8 module.** A `testOnJdk21` `Test` task registered in `sdk-core` with the test
source set's classes and runtime classpath and a JDK 21 `javaLauncher`; a test reaching
`Executors.newVirtualThreadPerTaskExecutor` and `Thread.isVirtual` by reflection reported a virtual thread on 21.0.13.1
and was skipped by `assumeTrue` on the default JDK 8 task.
