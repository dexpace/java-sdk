## Appendix B — Probes behind the measurements

Each probe ran at `a204323` on Ubuntu with OpenJDK 8u514, 11.0.33 and 21.0.13 installed, Gradle 9.5.0 (wrapper) and the
Gradle cache's Kotlin 2.4.0 compiler. Nothing in the repository was changed by them.

**B.1 API shapes compile and serve Java.** `org.jetbrains.kotlin.cli.jvm.K2JVMCompiler` from
`kotlin-compiler-embeddable-2.4.0.jar` (with `kotlin-stdlib`, `kotlin-reflect`, `kotlin-script-runtime`,
`kotlin-daemon-embeddable` 2.4.0, `trove4j` and `kotlinx-coroutines-core-jvm` 1.8.0 on the compiler's own classpath),
run as `-jvm-target 1.8 -jdk-home <JDK 8> -Xexplicit-api=strict -Werror -jvm-default=no-compatibility -no-stdlib -cp
kotlin-stdlib-2.4.0.jar:sdk-core-0.0.1-alpha.1.jar` (the jar built at `a204323`) over §6's declarations with each
package prefixed `probe.` and bodies stubbed. The adapters compiled additionally against kotlinx-coroutines-core-jvm
1.11.0, reactor-core 3.8.5 with reactive-streams 1.0.4, and netty-common 4.2.13.Final (the catalog's versions). Then a
Java class compiled with JDK 8 `javac -Xlint:all` against the output: it implements `HttpPlugin` and `Authenticator`
overriding only their abstract members; passes lambdas for `HttpClient` (the transport SPI's name before SD-103),
`Sender`, the hooks, `Interceptor`, `RetryPredicate`, `RetryDelay`, `RedirectPredicate`, `IdempotencyKeyGenerator`,
`TimedWait` and `EventHandler`; calls `onRequest(Position, hook)` (the `@JvmOverloads` arity),
`Order.before(…).andAfter(…)`, `HttpPipeline.builder(…).install(…)…build()`, the inherited `sendAsync(request)`, `new
AsyncPaginator<>(pipeline, …)`, `ResponseExtensions.buffered`; and closes a `Subscription` in try-with-resources.
Result: the compiler exits 0 with no diagnostic; `javac` exits 0 with one lint warning (the unused resource variable).
`javap` shows every default member as a JVM `default` method and no `$DefaultImpls` class.

A second run used a throwaway Gradle 9.5.0 project with the root build's compiler options (`jvmToolchain(8)`, explicit
API strict, `allWarningsAsErrors`, `jvmDefault = NO_COMPATIBILITY`, JVM target 1.8) and binary-compatibility-validator
0.16.3, one module per published module (`core`, `coroutines`, `reactor`, `netty`), with §6's blocks in their final
packages against the `a204323` `sdk-core` jar from which the classes they replace were removed. `./gradlew apiDump`
and a JDK 8 Java module (`javac -Xlint:all`) over every block's members found, before the §6 fixes they led to: Java
`new DeadlineExceededException("…")` → "constructor … cannot be applied to given types; required: String,Throwable"; a
Java `FailureHook` lambda throwing `IOException` → "unreported exception IOException"; a try-with-resources over
`Restorer.restore()`'s `AutoCloseable` → "unreported exception Exception … from implicit call to close()"; and, with
`Tracer` keeping `startSpan`'s default argument beside the new overload, a dump still holding `startSpan$default`. With
the shapes now in §6 every module compiles clean, the Java module compiles with the one lint warning above, every class
file is major version 52, the `core` dump lists each builder with the `org/dexpace/sdk/core/generics/Builder`
supertype, and a Java class calls `Retry.newBuilder()`, `new RequestOptions.Builder(RequestOptions.EMPTY)` and
`new DeadlineExceededException("…")`; run on JDK 8, `TokenRequest.of(list)` equals `TokenRequest.of` of an equal list,
keeps its scopes when the caller's list is mutated afterwards, and throws `UnsupportedOperationException` on
`getScopes().add(…)`. The Kotlin call `call.context.run { 42 }` resolves to the member `run(Runnable)`, not the
standard library's `run` ("Expression is unused", an error under `-Werror`), so a Kotlin caller expecting the block's
value gets `Unit`, and a Java `call.getContext().run(() -> out.write(1))` fails "unreported exception IOException"
(both led SD-47 to `restore()`, see the third run). The unresolved `java.util.Properties` §6.17 warns of
reproduces (`Unresolved reference 'util'`); without that line the sketch configures under `me.champeau.jmh` 0.7.4.

The same project, moved to SD-98–SD-103's names (`HttpTransport`, the nested `HttpPipeline.Builder` implementing
`org.dexpace.sdk.core.Builder` through an import alias, `config.Clock`, the three `RequestOptions.Builder` methods over
`config.Configuration`), compiles clean with the Java module, which implements
`HttpPlugin.install(HttpPipeline.Builder)`. With SD-99's marker (`@RequiresOptIn(level = ERROR)`, `@Retention(BINARY)`)
on an `object Futures` and on a top-level `closeQuietly` behind `@file:JvmName("Closeables")` in
`org.dexpace.sdk.core.internal`, and `nonPublicMarkers` set, `apiDump` lists neither (no `Closeables` class line either)
and a Kotlin call from another module without the opt-in fails `compileKotlin` with the marker's error; a Java caller is
not checked, which SD-99 states. Two prose shapes were compiled apart: `inline fun <R> fold(onAbsent: Supplier<R>, …)`
fails `-Werror` ("expected performance impact from inlining is insignificant"), and its non-`inline` form rejects a
caller's `fold({ return null }) { … }` ("'return' is prohibited here"); a `readTimeout` appended to
`JdkHttpTransport.create`'s `@JvmOverloads` parameters keeps the `(HttpClient)`, `(HttpClient, Duration)` and
`(HttpClient, Duration, DroppedHeaderLogging)` arities, adds a four-argument one and changes `create$default`'s
descriptor, and javac binds Java's `create(client, Duration.ofSeconds(1))` to the `responseTimeout` arity.

A third run, in the same project against the `a204323` jar with the classes SD-101 and SD-102 replace removed, added the
shapes §6.18 lists, the kit's surface of §6.15 (against stand-ins for `sdk-core`'s test fixtures, with junit-jupiter
5.10.2 and mockwebserver3 5.0.0), `sdk-instrumentation-otel` against opentelemetry-api 1.69.0, the names SD-47 and SD-80
decide (`CapturedContext.restore()`, `serverSentEvents`), typed `RetryContext`/`RedirectContext` properties, every SD-70
payload class with `CallPhase`, `HttpLogLevel.fromConfiguration` in `plugins`, and a second JDK 8 Java class
(`javac -Xlint:all`) calling every member of every §6 block the first one did not, subclassing both contracts and
implementing `Span` and `Tracer` with only their abstract members. Every module compiles clean, every class file is
major version 52 (the opentelemetry-api and mockwebserver3 jars' too), and the Java classes compile with only the
unused-resource lint warnings of their try-with-resources probes. Kotlin callers convert lambdas to both `fold`s; `fold`
written with `Function<T, R>` instead of `Function<in T, out R>` fails "type parameter 'T' is declared as 'out' but
occurs in 'invariant' position"; Java's `ServerSentEvents.readServerSentEvents(source)` fails "cannot find symbol" while
the dump keeps the line as `public static final synthetic fun`; a Kotlin file importing both adapters'
`serverSentEvents` compiles with one import aliased; `val n: Int = call.context.restore().use { 42 }` compiles. A probe
module on toolchain 8 with a `testImplementation` dependency on a module on toolchain 11 fails dependency resolution
("Dependency resolution is looking for a library compatible with JVM runtime version 8, but 'project :m11' is only
compatible with JVM runtime version 11 or newer"), which places SD-76's and §10.2's subclasses; and
binary-compatibility-validator 0.16.3 fails configuring the root project while `ignoredProjects` names a project not yet
included ("Cannot find excluded project kit in all projects", SD-4). At `a204323`, `HttpRetryOptions` with
`fixedDelay(-5 ms)` under `DefaultRetryStep` and a transport answering 503 then 200 returned the 200 after two sends,
while `baseDelay(-5 ms)` and `maxDelay(-5 ms)` threw `IllegalArgumentException` ("initialDelay must be non-negative",
"maxDelay must be non-negative") from `RetrySettings` (SD-54, §8.3).

A fourth run, in the same project, gave the payloads' and `RedirectContext`'s Boolean properties the `is` form of
styleguide rule 2.3 (`isSideCall`, `isReplay`, `isRetryAfterUsed`, `isCrossOrigin`, `isReplayed`, `isAheadOfExpiry`;
the dump read `isCrossOrigin ()Z` where it had read `getCrossOrigin ()Z`, which `apiCheck` failed on until `apiDump`),
read every getter of every payload class from a JDK 8 Java `EventHandler`, and compiled a Java `Interceptor` lambda that
holds `chain.getCall().getContext().restore()` in a try-with-resources around `chain.proceed(request)`, declaring only
`IOException`: all compile with only the unused-resource lint warning.

**B.2 Three approved shapes that do not compile.** Same compiler and flags on three minimal files: `HttpPipeline :
Sender` with `sendAsync(…, executor: Executor? = null)` → "accidental override: The following declarations have the same
JVM signature (sendAsync(…Executor;)…CompletableFuture;)"; `Order` with companion `@JvmStatic before(vararg)` and
instance `before(vararg)` → four "platform declaration clash" errors; `suspend fun Sender.send(request, options)` beside
the member → "this extension is shadowed by a member", failing under `-Werror`.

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
`NO_COMPATIBILITY`. Re-run in full on a second clone, every task forced (`--rerun-tasks --no-build-cache`, in a UTF-8
locale, since the build cache could not load a class file named after a test with a non-ASCII character in the default
one): the same dump counts, 16 `$DefaultImpls` headers among the removed lines, 2,950 tests with no failure, and the
root report's LINE counter 6,523/6,833 (95.46 %); a fresh clone without the flag reports 6,523/6,869 (94.96 %). The
binary probe was widened with consumers compiled under `disable` and `enable` against the `enable` build and run on
the `no-compatibility` one: a Kotlin sub-interface adding its own default, a Kotlin class extending a library abstract
class whose inherited bridges the flag removes, `super.m()` calls into a removed bridge and into an interface default,
and a call omitting a defaulted interface parameter (it invokes the interface's own static `m$default`, which both
builds emit, never `$DefaultImpls`'s copy). All run; none references a library `$DefaultImpls` class (`javap -c`).

**B.5 Timeouts and aborts.** Java programs against a local server that sends headers at once and then a 6-byte body one
byte every 600 ms, or that delays its headers: OkHttp 5.0.0 with `call.timeout(1 s)` → the body read fails at 1,002 ms
(`InterruptedIOException: timeout`); JDK `HttpRequest.timeout(1 s)` on 11.0.33 and 21.0.13 → the body reads fully in
about 3.6 s. JDK `sendAsync(…).cancel(true)` and an interrupt of a thread in `send`: on 11.0.33 the server wrote the
whole response; on 21.0.13 the server's write failed. With the server writing 20 MiB after 800 ms of delayed headers
and the calling thread interrupted 300 ms in: on 11.0.33 an interrupted `send` threw `InterruptedException` while the
server stayed blocked writing for 10 s (no code holds the response to close it); `sendAsync(…).get()` whose
`InterruptedException` handler adds a `whenComplete` closing the response's body → the server's write failed (exchange
torn down); on 21.0.13 both tore it down. OkHttp `call.cancel()` from another thread 300 ms into a blocked
`execute()` → `SocketException: Socket closed` at 301 ms, `isCanceled = true`, interrupt flag clear.

**B.6 JMH and the gate.** In a clone of `a204323`: `me.champeau.jmh` 0.7.4 (latest on the plugin portal), jmh-core 1.37
(also 1.36 for the JDK 8 row), benchmarks over a fake transport lambda building a `Response` per call
(`HttpClient { r -> Response.builder().request(r).protocol(HTTP_1_1).status(OK).build() }`; B.11 returns a pre-built
one, as SD-5 specifies), escape analysis on, 3 × 1 s warm-up, 3 × 1 s measurement, one fork, `-prof gc`, the launcher
set through the task's `javaLauncher`. Results: M7. Without `slf4j-nop` at JMH run time every benchmark threw
`NoClassDefFoundError: org/slf4j/LoggerFactory` and the build passed (`failOnError` false by default). A
`verifyAllocations` task parsing `build/results/jmh/results.json`, wired into `check`: `./gradlew build --dry-run`
schedules it; it passes at the measured baseline with 1 B tolerance and fails with
a planted baseline `standardPipeline=700` ("760.0009 B/op > 700.0 + 1.0"); with 0 B tolerance it failed on `264.00015 >
264.0`. `JMHTask` is `@DisableCachingByDefault`, so it runs on every CI build.

**B.7 Virtual-thread path from a Java 8 module.** A `testOnJdk21` `Test` task registered in `sdk-core` with the test
source set's classes and runtime classpath and a JDK 21 `javaLauncher`; a test reaching
`Executors.newVirtualThreadPerTaskExecutor` and `Thread.isVirtual` by reflection reported a virtual thread on 21.0.13.1
and was skipped by `assumeTrue` on the default JDK 8 task.

**B.8 Host spellings and the origin comparison.** A Kotlin program compiled with the B.1 compiler against the
`sdk-core` jar built at `a204323`, `okhttp-jvm` 5.0.0 and `okio-jvm` 3.15.0, run on JDK 21.0.13. For each host
(`ıbm.example`, `İbm.example`, `Key.example` with U+212A, `straße.example`, `API.EXAMPLE.com`, `ibm.example.`) it
printed Kotlin `equals(ignoreCase = true)` against the ASCII spelling, `lowercase()`,
`"https://<host>/".toHttpUrl().host` (the parser `OkHttpTransport`'s `Request.Builder.url(String)` uses), `URL.host`,
`URI.host` and `IDN.toASCII`: the M13 values. Then
`HttpPipelineBuilder(t).append(DefaultRedirectStep()).append(KeyCredentialAuthStep(KeyCredential("secret",
HttpHeaderName.fromString("X-Api-Key")))).build()` over a lambda transport answering the first request 302 with a
`Location` of `https://ıbm.example/next` (added through `Headers.Builder.addUnsafeNonAscii`, the path both transports'
response adapters use for inbound values) recorded two requests, both with `X-Api-Key=secret`. A second program
compared every code point from U+0080 to U+10FFFF (surrogates skipped) with each ASCII letter by
`Char.equals(ignoreCase = true)` and lowered it with `lowercase()`, on JDK 8u514, 11.0.33 and 21.0.13 alike, and a third
printed OkHttp's host for U+017F, U+212A, U+0131 and U+0130 (the M13 values).

**B.9 Pinned-thread traces on JDK 21.** A Java program run on 21.0.13 with `-Djdk.tracePinnedThreads=full`, with
`System.out` redirected to a buffer before the virtual threads start: a virtual thread sleeping 20 ms inside
`synchronized` three times from one call site, then one entering and leaving `synchronized` without parking. The
buffer held one trace (`reason:MONITOR`); without the property it held nothing. So the trace goes to the `System.out`
current when it is printed, a monitor released before any park prints nothing, and one stack prints once per JVM.

**B.10 The JDK client's re-send on a dropped connection.** A Java program with a raw `ServerSocket` that reads each
request and closes the socket without writing a byte, and `HttpClient` (HTTP/1.1) sending a GET and then a POST with a
body, on a fresh connection and on a pooled one (after a keep-alive 200), each request counted by the server. JDK
11.0.33 and 21.0.13 alike: the GET reached the server twice and failed with `IOException: HTTP/1.1 header parser
received no bytes` (on the pooled connection the re-sent GET was answered 200), the POST once. Linux 6.18, 4 cores.

**B.11 The engine's per-call allocation.** In a clone of `a204323`, B.6's module with its fake transport returning one
pre-built `Response`, benchmarks of today's `bare`, `HttpPipeline.of`, the same with a 30 s `timeout`, one
`HttpStep(POST_RETRY)` passing the request on, `DefaultRedirectStep` + `DefaultRetryStep`, and
`toAsync(Runnable::run).sendAsync(request).join()` (`execute` there does not compile: `AsyncHttpPipeline` has none).
Beside them, three Kotlin prototypes of the new synchronous path over the same transport, each with a 200 response that
neither redirects nor retries. As §6.2 first described it: one `suspend fun proceedFrom(stage, request)` dispatching by
`when` over [ATTEMPT hook, secret check, transport] and [Redirect, Retry, secret check, transport], started through a
`suspend` lambda; the `Call` holding a `ReentrantLock` and a region list the transport stage enters; the secret check
building lower-cased origin strings for the trust root and the target. The same frames over the budgeted `Call` (no
lock, list or string). As §6.2.3 budgets it: a descent function whose only `suspend` call is a tail call runs the hook,
the field-by-field origin comparison and the blocking transport inline, Redirect and Retry each take a frame, the call
starts from a static function reference with the `Call` as receiver, and the transport stage records its thread in one
`Call` field. `./gradlew :sdk-benchmarks:jmh -PjmhJdk=<11|21>` with and without `jvmArgsAppend
-XX:-DoEscapeAnalysis`, B.6's iterations, on JDK 11.0.33 and 21.0.13: M14. The prototypes model the allocations of a
call that ends without suspending; cancellation, events and deadlines add no object there (§6.2.3).

**B.12 The per-call state under concurrent cancellation, and the body watchdog.** A Kotlin file compiled with the B.1
compiler (`-jvm-target 1.8`) models §6.2.3's per-call state and races each transition against a cancel: two threads
released by a `CyclicBarrier`, each spinning a random number of iterations below 400, 100,000 rounds per model, run on
JDK 8u514, 11.0.33 and 21.0.13 (4 cores). (A) A thread enters a region by compare-and-set on the owner field and leaves
it while a cancel publishes a region table with a `ReentrantLock` and, under it, snapshots the table's threads and
interrupts them; the leaving thread, its compare-and-set failed, leaves under the lock and clears only what the cancel
recorded. Interrupts found on the thread after it left: 0 on each JDK, with the table published holding its lock and
with the lock taken after publishing (a `Thread.yield()` between the two). (A2) The thread's flag set before it enters:
counting every `interrupt()` call as delivered lost that flag in 1,000 of 1,000 rounds on each JDK; counting only a flag
found clear and set, in none. (B) A leaf records itself in the call while a cancel sets the flags and
resumes the leaf it reads; the stage never completes: without a re-read of the flags after recording, 99,250, 97,997
and 97,964 leaves stayed suspended; with it, none. (C) An `onAbort` registration against a cancel firing the hooks: a
list allocated on the first hook beside an aborted flag left the hook unrun 42, 39 and 30 times; one field swapped by
compare-and-set to a marker, 0 (no hook ran twice in either). (D) The engine's delivery against a cancel: each side
reading the other's flag, then writing its own, both acted 9, 27 and 15 times; one compare-and-set on one flags word,
0. Its eight 100,000-round models and A2 ran in 71 s on JDK 21.0.13 (`time java … RacesKt 100000`), about 9 s per
100,000 rounds. A Java program on the same three JDKs probes SD-104's executor: a default-policy
`ScheduledThreadPoolExecutor` never shut down kept its thread 3 s after its last task; with
`allowCoreThreadTimeOut(true)` and a 1 s keep-alive, a task due at 3 s fired at 3,001–3,002 ms, no thread was left 1.5 s
later, a later task started one again, and a cancelled 30 s task left neither a thread nor a queued task; `schedule`
after `shutdown()` threw
`RejectedExecutionException`. Forcing a reused task to start at read N's deadline and stall until read N + 1 was armed:
read N's `cancel(false)` returned `true` although the task was running, and a task checking an "armed" flag then closed
the stream under read N + 1 before its deadline; one claiming the recorded deadline by compare-and-set did not. A third
Java program (JDK 11.0.33 and 21.0.13) against a `com.sun.net.httpserver` server that sends headers, one body byte, then
stalls 5 s: with a reader blocked on the second byte, another thread's `cancel(true)` on the completed `sendAsync`
future returned `false` and the read returned the server's byte at 4,989 and 4,990 ms; closing the body `InputStream`
instead failed the read with `IOException: closed` at 306 and 304 ms (SD-32). Run from that thread, one hook holding
only the native future, which cancels it when it is incomplete and the runtime is JDK 16 or later and otherwise closes
the body of the response the completed future holds, failed the read at 308 and 302 ms; given a server that held its
headers 3 s, the same hook run at 300 ms left the future incomplete on 11.0.33 and completed it on 21.0.13 (SD-32).
A fourth Java program (JDK 11.0.33 and 21.0.13) composes SD-27's steps, its region table a `ReentrantLock` over the
threads inside and the threads delivered to, delivered meaning found clear and set. (1) A worker in a region, held in an
uninterruptible wait as OkHttp's socket read holds it, and an `onAbort` hook that interrupts that worker: with the hook
run before the cancel's snapshot, the snapshot found the flag set and did not count it delivered, and with the hook
run after the worker left, nothing cleared it; either way the worker's next task saw an interrupt, on both JDKs. (2) A
thread inside a region running the cancel itself: interrupting every thread inside made a 1 ms sleep after the cancel,
standing for a hook in the unwind, throw `InterruptedException`; skipping the running thread, it slept. (3) A thread
blocked in `CompletableFuture.get()`, 2,000 rounds per order: interrupted and then cancelled, it threw
`CancellationException` in 1,652 (11.0.33) and 1,675 (21.0.13) rounds, its flag set, and `InterruptedException` in the
rest; cancelled and then interrupted, `CancellationException` in all 2,000. (4) `schedule` on a
`ScheduledThreadPoolExecutor` after `shutdown()` threw `RejectedExecutionException`.

**B.13 Authorities two parsers split.** Java programs compiled with JDK 8 `javac` against `okhttp-jvm` 5.0.0,
`okio-jvm` 3.15.0 and the `a204323` jars of `sdk-core`, `sdk-transport-okhttp`, `sdk-transport-jdkhttp` and
`sdk-io-okio3`, with `mockwebserver3` and `okhttp-tls` 5.0.0, run on JDK 8u514, 11.0.33 and 21.0.13. The first resolved
eight references against `https://api.example/v1/items?page=1` with `URL(base, ref)` and `URI.resolve` and printed
`URL.host`, `URL.userInfo`, `URL.authority`, `HttpUrl.get(url.toExternalForm()).host()` and `URI(toExternalForm()).host`
(M15's values; with `%5C` in place of `\`, and for `https:evil.example/p`, all three read `api.example`; a tab before
the `@` reads `api.example` in `URL` and OkHttp, and `URI` and 21.0.13's `URL` reject it). The second ran a
`Paginator` (`LinkHeaderPaginationStrategy`, two pages) over
`HttpPipelineBuilder(t).append(KeyCredentialAuthStep(KeyCredential("secret-key", X-Api-Key)))` with `t` a BYO
`OkHttpTransport` and then a BYO `JdkHttpTransport`, each trusting a `HeldCertificate` for `localhost` and `127.0.0.1`,
against two HTTPS `MockWebServer`s; page 1's `Link` was `<https://127.0.0.1:<B>\@localhost:<A>/p2>; rel="next"`. Over
plain `http` the step refuses to stamp (AUTH-28), which is why the servers use TLS. A third printed `URI.resolve`'s
and `URL`'s reading of `https:evil.example/p` against `https://api.example/x`, and of `https:api.example/x`, with
OkHttp's host for each; a fourth printed `URI.resolve`'s and
`URL`'s reading of the two-`@` authority and OkHttp's. The first was re-run on JDK 17.0.21, which reads as 8u514 and
11.0.33 do. A fifth implemented SD-40's rule as written (the authority scan, one `@` at most, the ASCII-only fold, the
default ports) and resolved 65 hostile spellings with `URL(root, spelling)` against six trust roots
(`https://api.example/v1/items?page=1`, `http://api.example/`, `https://api.example:8443/`, `https://[::1]/`,
`https://[fe80::1%25eth0]:8443/`, `https://user@api.example/`); for each spelling the rule called same-origin as its
root it compared `HttpUrl.get(url.toExternalForm())`'s and `url.toURI()`'s scheme, host and port with the root's, and
counted a mismatch where neither refused the URL (none on JDK 8u514, 11.0.33, 17.0.21 or 21.0.13); it then did the same
for the spellings `a204323`'s `CrossOriginRedirectMarker.isCrossOrigin` comparison (scheme and host
`equals(ignoreCase = true)`, effective ports) calls same-origin (M15). A sixth prototyped §10.5's URL corpus: its rows
over its seven roots, resolved by `URL(root, spelling)` and, where `URI.resolve` accepts them, by that too; SD-40's
scan and fold, SD-41's strip and a model of SD-70's redactor as written; assertions (a)–(d) against
`HttpUrl.parse` and `URI`; then each plant of §10.6's URL rows in turn, and a redactor writing `/` for every path,
with (d) comparing the path and without it (M15).

**B.14 Exception messages from the transports.** The B.13 classpath: `JdkHttpTransport.builder().build()` and
`OkHttpTransport.builder().build()` each executed `https://localhost:1/search?q=a b&api_key=planted`,
`https://ıbm.example/x?api_key=planted`, `https://a@b@localhost:1/x?api_key=planted`,
`https://exa mple.com:1/x?api_key=planted` and `https://u:p@localhost:99999/x?api_key=planted`, printing each cause
chain's classes and messages (M16), on JDK 11.0.33 and, for the JDK transport, 21.0.13.

**B.15 A 407 from the origin inside a tunnel.** One `MockWebServer` with `useHttps` acting as the proxy: a `CONNECT`
answered `inTunnel()`, then inside TLS a 407 with `Proxy-Authenticate: Basic realm="origin"`, then a 200. The client
was `OkHttpTransport.builder().proxy(ProxyOptions(HTTP, <server>, [], "proxy-user", "proxy-password"))`, and
`JdkHttpTransport.builder()` with the same options, its JVM trusting the server's certificate through
`javax.net.ssl.trustStore`; the request `GET https://localhost:4443/after-redirect`. Recorded: the `CONNECT` and both
in-tunnel requests with their `Proxy-Authorization` (M17). Then a BYO `OkHttpClient` whose `proxyAuthenticator` returns
`null` unless `response.request.method` is `CONNECT` or `route.requiresTunnel()` is false, otherwise the managed
lambda's logic: two recorded requests, the 407 returned. Re-run on JDK 17.0.21 alike. The JVMs ran with
`jdk.http.auth.tunneling.disabledSchemes` cleared; the JDK's handling was re-run with its default (`Basic`) over a BYO
`java.net.http.HttpClient` with `ProxySelector.of(<server>)` and an `Authenticator` recording each request's requestor
type, host and port, on JDK 11.0.33, 17.0.21 and 21.0.13 alike. Then, with no proxy credentials configured, a request
carrying `Proxy-Authorization: Basic …` of its own through the same proxy, over the managed and a BYO client of each
transport, under both settings of that property; and a POST with a 13-byte one-shot `InputStream` body through the
managed JDK transport, its origin answering 407 inside the tunnel (M17). Last, a request carrying
`Proxy-Authorization: Bearer …` over each route, one `MockWebServer` recording it: direct `http`, direct `https`
(`useHttps`), `http://origin.invalid/x` through it as a plain proxy, and `https://localhost:4443/x` through it as a
tunnelling proxy; over the managed and a BYO client of each transport (BYO with `Proxy.NO_PROXY` or
`HttpClient.Builder.NO_PROXY` when direct), on JDK 11.0.33 and 21.0.13 under both settings of the property (M17).
Then plain `OkHttpClient`s whose last network interceptor removes the header when `chain.connection().route()`
tunnels, a recording one before and after it, over the same routes with HTTP/2 too, and with a `proxyAuthenticator`
answering every 407 against the in-tunnel 407 above; and a direct `java.net.http` request carrying the header, with
and without `jdk.httpclient.allowRestrictedHeaders=proxy-authorization` (JDK 11.0.33 and 21.0.13; M17).

**B.16 A JDK client's `authenticator()`.** `JdkHttpTransport.create` over `java.net.http.HttpClient`s with
`followRedirects(NEVER)` and `NO_PROXY`: one whose `Authenticator` answers every request (recording its requestor type,
host and URL), one that answers only `RequestorType.PROXY`, and none; then `JdkHttpTransport.builder().proxy(…)` with
proxy credentials and `localhost` as a non-proxy host. A `MockWebServer` answered 401 with
`WWW-Authenticate: Basic realm="b"` (then 200), or 200 then 401; each request was sent with and without a caller-set
`Authorization: Bearer …`, and the recorded `Authorization` of every server request printed (M18), on JDK 11.0.33,
17.0.21 and 21.0.13. Then `JdkHttpTransport.builder().proxy(ProxyOptions(HTTP, <server>, [], "proxy-user",
"proxy-password"))` against B.15's proxy answering the `CONNECT` with 407 `Proxy-Authenticate: Basic` (`inTunnel()`),
then `inTunnel()`, then 200, requesting `https://localhost:4443/x`, with the JDK's default
`jdk.http.auth.tunneling.disabledSchemes` and with it cleared, printing the failure's stack (M18). Then the same proxy
answering every `CONNECT` with that 407, through a bare `java.net.http.HttpClient` (no authenticator, and one answering
Basic; `body()` and `Proxy-Authenticate` printed), the managed JDK transport with and without credentials, a BYO JDK
client without an authenticator, and OkHttp's managed builder with and without credentials; and a plain HTTP proxy
answering a forwarded `GET` with 407, through the same clients (11.0.33 and 21.0.13, both settings; M18).

**B.17 `UrlRedactor`'s bypasses.** `UrlRedactor.redact(URL(…))` and `redactUrlValue(…)` from the `a204323` jar over
URLs carrying `S3CR3T` as userinfo (one and two `@`), a bare query, a `;`-joined pair behind `api-version`, a bare
fragment, a `\` authority and a `key=value` query, on JDK 8u514 and 21.0.13 (M19); then over `//u:S3CR3T@h.example/x`
and `https:u:`, `https:/u:`, `https:\\u:` and `https:///u:S3CR3T@…` spellings with no authority, printing
`URL.authority`, `URL.userInfo` and OkHttp's host, user and password beside each output (JDK 8u514, 11.0.33 and
21.0.13); and `OkHttpTransport.builder()` and `JdkHttpTransport.builder()` executing `http:/u:S3CR3T@localhost:<port>/p`
against a `MockWebServer`, printing the recorded request line and headers and the JDK transport's cause chain (JDK
11.0.33 and 21.0.13).

**B.18 Allocation counts the JIT cannot move, and the engine's per-call objects.** In a copy of B.11's module, the
benchmarks run from its JMH jar (`java -jar … -f 1 -prof gc -jvmArgsAppend "<flags>"`) on JDK 21.0.13: today's
redirect + retry with `-XX:-DoEscapeAnalysis` alone after `-wi 1 -w 200ms -i 2 -r 200ms` (twice) and after `-wi 3 -w 1s
-i 3 -r 1s`; then B.11's benchmarks and the six below with `-XX:-OptimizeStringConcat` added, after both iteration
settings (both on JDK 21.0.13, the short one on JDK 11.0.33 too): M20. The six: B.11's budgeted prototype with a 96 B
`Call` holding the fields §5.2 names but the suspended leaf and the fork owner (flags through an
`AtomicIntegerFieldUpdater`) and a transport stage that checks the
flags and the deadline, reads `remaining()` and registers one pre-built `onAbort` hook per attempt, the hook stored in
one field (one hook, and redirect + retry), in a list created at the first hook (the same two), or not registered (one
hook); and the field variant with the delivered `Response` rebuilt around a wrapping body that holds the `Call`, over a
transport returning a pre-built `Response` with a pre-built body (one hook). Then the same prototype with the `Call`
§5.2 describes in full (the suspended-leaf and fork-owner fields added; the hook field swapped by compare-and-set
through an `AtomicReferenceFieldUpdater`, holding nothing, one hook, a copy-on-write `Runnable[]` or a shared marker,
and swapped back to empty at a superseded attempt's end; the region field entered and left by compare-and-set;
delivery by compare-and-set on the flags word; the secret check as SD-40's allocation-free comparison), its transport
stage registering one or two pre-built hooks per attempt, the list and wrapping-body variants as above, and fast path 1
taken after SD-40's authority scan, all in one run with the short settings on JDK 21.0.13 and 11.0.33, with the earlier
one-hook prototype in the same run (168 B on both); then, with the same settings and JDKs, the gate's `async` over it
(a `CallFuture` extending `CompletableFuture` that is the coroutine's completion, the driver in its context and the
executor's first task, and an MDC capture and restore that each return a shared object when `slf4j-nop`'s MDC holds
nothing; `sendAsync(…).join()` on a direct executor over the empty pipeline), beside today's `toAsync(Runnable::run)`
(112 B in the same run): M22. Exact attribution: the one-hook call of both prototypes and the full one's two-hook call,
each run 20,000 times, then 1,000,000 times between two `GC.class_histogram -all` taken through the
`DiagnosticCommand` MBean, under `-XX:+UnlockExperimentalVMOptions -XX:+UseEpsilonGC -Xmx6g` and M20's flags, the
difference divided by the calls; and the earlier one-hook prototype under JMH's `-prof jfr`, its
`jdk.ObjectAllocationSample` weights summed by class: M22. Then, in one run with the short settings on each of JDK
21.0.13 and 11.0.33, the full prototype with a sync driver of two fields (the owner thread and a slot holding a
resumption or the result, parked on with `LockSupport`), over the blocking fake and, for one hook and redirect + retry,
over a fake whose `executeAsync` returns a new `CompletableFuture` subclass that completes on the thread registering its
first `whenComplete` callback, right after the registration, so the leaf takes its whole suspended path on one thread
(recorded, registered, re-read, resumed through the driver); `sendAsync` over the empty pipeline, one hook and
redirect + retry, the fake returning a new `CompletableFuture` that the benchmark completes after `sendAsync` returned,
the leaf handed to the executor as the resumption task or wrapped in a task of its own; today's
`AsyncHttpPipeline.of`, with one `AsyncHttpStep` and with `DefaultAsyncRetryStep`, over the same fake; and a
`CompletableFuture` completed and joined alone, the fake's own 24 B; and, apart, a task holding a field, scheduled 30 s
out on a one-thread `ScheduledThreadPoolExecutor` with `setRemoveOnCancelPolicy(true)`, then its field cleared and its
future cancelled. The suspended calls were counted by class as above, and a `CompletableFuture.get` that blocks
until a second thread completes it, 2,000 times between two histograms on each JDK: M23. Then, in one run with the
short settings on each of the two JDKs, that prototype over the blocking fake with one hook; with one interceptor
calling `chain.proceed(chain.request)`, its `Chain` holding the engine, the `Call`, the stage and the request, each
`proceed` installing a new parking driver and starting the rest of the call from a static function reference, the
interceptor called from `descend` and, separately, from the frame function; with an outer pipeline of one hook whose
transport stage enters its region and runs an inner one-hook pipeline's call, given the outer deadlines and registered,
then removed, in a region table the registration put in place of the outer's region field (a `ReentrantLock`, a list
of threads and one of registrations), the same without the registration, and the same with the inner call's cancel
registered instead as one `onAbort` hook of the outer call, never removed; and `a204323`'s pipeline with one
`HttpStep`, with two, and with one whose `HttpClient` is another such pipeline (cast to `HttpClient`, since the
`HttpPipeline` constructor of `HttpPipelineBuilder` copies the steps instead): M24. Last, the shape of §6.2's
100,000-race row of a cancel against the engine's delivery, over that prototype: per race an async call on a direct
executor awaits a stage not yet complete, then a second thread completes the stage while a third cancels the call
(flags, leaf, compare-and-set, hand-off), the two aligned by a `CyclicBarrier` or by spinning on a volatile counter,
with Kover 0.9.8's agent attached as Gradle attaches it (`-javaagent:kover-jvm-agent-0.9.8.jar=file:<args>`, the
arguments of `sdk-core`'s `test` task at `a204323`) and without, JDK 8u514 and 21.0.13: 1.8–5.1 s per 100,000 with the
barrier, agent or not, and 0.16–0.29 s spinning, 0.28–0.62 s with the agent.

**B.19 Reproductions and test seams at `a204323`.** In a clone of `a204323`, scratch test classes in `sdk-core`'s and
`sdk-transport-okhttp`'s test source sets, run with `./gradlew --offline :<module>:test --tests '<FQCN>' --rerun` on
the build's JDK 8 test toolchain. Over a lambda `HttpClient` recording each request: #228 (`X-Api-Key=secret` on the
302 target), the M13 lookalike (`ıbm.example` the same), #268 (the template's `Authorization` on the `rel="next"`
page on another host; for a `file:` link, the paginator sent it, and the `IllegalArgumentException` the lambda threw in
OkHttp's words failed the walk instead of ending it), #244 (a `KeyCredentialAuthStep` subclass's challenge hook ran
once for the `http` redirect target's 401 and the replay carried its credential), #246 (the 303's next hop `POST` with
the body). #247: `DefaultAsyncRetryStep` with default options over a `ScheduledThreadPoolExecutor(1)`, a 429 with
`Retry-After: 86400`, then `cancel(true)`: `getQueue()` still held one live task with `getDelay` 86,399 s. #235:
`AsyncHttpPipelineBuilder(OkHttpTransport.create(client)).throwOnHttpError()` against `mockwebserver3` (headers
delayed 500 ms), `cancel(true)` once the server took the request: after the call ended, `client.connectionPool` held
1 connection and 0 idle; the control closing the response instead held 1 and 1. #476: its own `ZeroReadBodyLoopTest`:
four timeouts; with `bufferErrorBody`, `ResponseHandler.empty()` and `bodySnapshot` throwing on a `0` read, the fourth
(the Okio adapter's spin, #323) still timed out. `SdkInfo.sdkVersion` printed `unknown` in `sdk-core`'s test task and
`0.0.1-alpha.1` in `sdk-transport-okhttp`'s. On a host whose environment sets `HTTPS_PROXY`,
`ProxyOptions.fromConfiguration(Configuration.builder().build())` with `https.proxyHost`/`https.proxyPort` set as
system properties resolved to the properties' proxy. A second clone, the same way, each class reporting what `a204323`
does: over lambda clients, #245 (a 302 to `file:///etc/passwd` behind `DefaultRedirectStep`: the transport received
`file:/etc/passwd`, its `IllegalArgumentException` surfaced, the 302's body closed once), #239 (`BearerTokenAuthStep`, a
401 carrying `WWW-Authenticate: Basic realm="api"` and a second line `Bearer error="invalid_token"`: the 401 returned
after one request and one token fetch), #237 (`AsyncPaginator.collectAllAsync()` cancelled while page 1's future was
pending: that future was not cancelled, and completing it with a `rel="next"` link sent page 2), #259
(`interruptibleFuture` on a direct executor, called from an interrupted thread: the flag was clear afterwards), #220 (an
`AsyncAuthStep` subclass whose challenge hook returns the request with a one-shot `InputStream` body that does not
support `mark`: two requests reached the transport, the 401's body was closed once, and the future failed with the
body's "writeTo was already called" error); against `mockwebserver3`, #221 (in `sdk-transport-jdkhttp`'s test task, JDK
11.0.33: a 10-byte body throttled to 5 bytes per 3 s under a 1 s call `timeout` was read whole at 3,114 ms, no
exception), #276 (`OkHttpTransport.builder().build()`, six `executeAsync` calls to one host whose dispatcher holds each
request until all six arrived or 3 s pass: five had arrived at 2 s, the sixth after the holds ended, 3,217 ms in all),
OkHttp 5.0.0 itself (a call an application interceptor held until `call.isCanceled()`, cancelled from another thread at
300 ms: `execute()` threw `IOException: Canceled`, so SD-30's `exit()` branch is reached only in a race after OkHttp's
own check), and a plain `http` request through the managed OkHttp builder's proxy with proxy credentials, the proxy
answering 407 then 200 (the second request carried `Proxy-Authorization: Basic …` and the 200 was returned, SD-31's
second arm), and OkHttp 5.0.0 clients with `retryOnConnectionFailure` on and off sending a GET and a POST with a byte
body to a `mockwebserver3` response with `onResponseStart(SocketEffect.CloseSocket())`: on a fresh connection each
reached the server once and failed with an `IOException` either way; on a connection a first 200 left pooled, twice
(the re-send answered 200) with the setting on and once with it off (§10.3's dropped-connection row). A third clone,
the same way, ran more of the reproductions the issue ledger marks probed, each failing as its Proof cell says: #218,
#219, #222, #223, #238, #266 (async half), #281, #282, #283, #291, #320 and #477 (its own test) in `sdk-core`, #324 in
`sdk-async-reactor` and #234 in `sdk-async-coroutines`; #264 is JDK 8 `javac` compiling a Java
`InstrumentationContext` and a `TraceId.getNOOP()` call against `sdk-core`'s classes. A fourth clone, the same way, ran
#236, #248, #249, #254, #257, #258, #262, #265, #284, #285, #302, #314, #316 and #318 in one `sdk-core` test class, and
#487 in a run of its own, since the scheduler thread it reads is created once per JVM; each failed as its Proof cell
says. A fifth clone, the same way, ran #107, #252, #263, #297 and #312 in one `sdk-core` test class (#252 as
2,000 races of an interrupt sent as the transport completes the future), #279 in `sdk-transport-okhttp`, #270 in
`sdk-async-netty`, #271's coroutine half in `sdk-async-coroutines`, and #243 in `sdk-transport-jdkhttp` on JDK 11.0.33
against a `ServerSocket` writing a 64 MiB body; each failed as its Proof cell says. A sixth clone, the same way, ran
#230, #313 and #260 in one `sdk-core` test class (#260 as 2,000 races of a close from another thread against a reader
of a 4,000-event stream held in an Okio buffer) and #271's `Mono` half in `sdk-async-reactor` (2,000 races of a
subscription disposed as the source future completes), all on JDK 8u514; each failed as its Proof cell says.

**B.20 The per-call state over every interleaving.** A Java program (JDK 21.0.13) models §6.2's per-call state as the
text at `e2bddca` states it, each shared access one atomic step: the flags word set by compare-and-set, the leaf field,
each leaf's state and timer, the region field and table (its `ReentrantLock`, the threads inside, the threads delivered
to), the hook field, the drivers' hand-off (a one-thread executor that may reject; the sync driver's one-slot mailbox
and timed park) and the fork and side-call registrations. Its actors are the engine thread, a canceller completing the
future in each way or a parent's cancel, the transport completing the stage or never, the scheduler's timer, a foreign
interrupter, a second thread in a region and a fork. A depth-first search visits every interleaving of 34 scenarios of
§10.9's kinds, states deduplicated by content (289,907 states), and checks §10.9's 15 rows in each. Four rows failed: a
`Response` the stage delivered after the leaf had ended at its re-read, or between the fast check and that re-read, was
never closed (10 scenarios); an aborted call's hook never ran and its exchange was never released when the engine,
having seen the abort at the re-read, dropped the failed attempt's hooks before the cancel fired them (16); a timer
armed after a cancel won between the leaf's record and its arming, or `delay`'s backoff task scheduled then, still held
its leaf when the call ended (8); a rejected `schedule` ended the leaf at once while the cancel it called resumed the
same continuation through the driver (4). With SD-25 (6)'s order (register, then re-read), SD-25 (7)'s check after
arming, SD-26's leaf that goes on after a rejected `schedule` and SD-27's hooks kept until the next attempt, no row
fails (292,025 states), and each of 18 plants, §10.9's and the earlier reviews' fixes reverted, fails its row. So do
the three §10.9 gained after `e2bddca`, run in the same program: a lost attempt's hooks fired after its resumption is
handed to the driver (an attempt abort reaches the next attempt's hook and the delivered response), the flag restored
after any cancel (a parent's cancel leaves it set) and a registration that skips the cancelled check. Lincheck
4.0's `runConcurrentTest` (5,000 invocations) over SD-27's region handshake built from a field-updater compare-and-set,
a `ReentrantLock` and `Thread.interrupt()`, a worker entering and leaving a region and then reading its flag against a
cancel, found no failure on JDK 8u514, 11.0.33, 17.0.21 and 21.0.13; with the exit's lock removed it reported the stale
interrupt on the first three and missed it on 21.0.13, where it warned that it could not read a field's offset.

The program was then checked against the text at `344b327` and extended to the cells it had not reached. Three of its
steps differed from the text and were corrected first: SD-33's check now also applies to a JDK `get()` that returns a
response on an interrupted thread, the JDK hook registers once its native future exists (both orders are explored), and
a JDK wait clears the flag as it throws, a step before SD-29 restores it. New scenarios: the sync caller's thread in
both shapes of region against its own interrupt and a parent's cancel, under a `FailureHook` mapping every
`IOException`; an interceptor whose `proceed` parks a nested driver, or that waits itself; and, in a second program over
two calls' state, a nested pipeline's call under `asTransport()` inside its outer call's region, with its sync driver, a
JDK-shaped or an OkHttp-shaped transport (uninterruptible, with its watchdog), its own Retry (one re-send after a
backoff), the outer call's cancel, and the outer call's attempt and call deadlines passing on a clock. At `344b327` (59
and 18 scenarios, 928,852 and 59,904 states), rows failed in 26 scenarios: the hook's exception reached an interrupted
sync caller while its transport (2; SD-33's cancel fixes it) or its interceptor (1) waited; the nested driver took the
interrupt of the scheduler's deadline cancel as its caller's and ended the call with `InterruptedIOException` (4), and,
clearing the flag to park, lost an interrupt the thread had before (4); a JDK wait's consumed flag read clear by a
cancel was cleared at the region's exit (3); the outer call's cancel returned with its nested call not cancelled (8),
whose OkHttp exchange, against a server that never answers, never ended (1); the nested call's Retry backed off for a
re-send after the outer attempt deadline had passed (8). With SD-26's nested driver, SD-27's bound-call registrations,
SD-33's check at every region's end of a call not yet aborted, SD-55's give-up at a parent's attempt deadline and
ASYNC-4's stated limit, no row fails (729,213 and 79,135 states), and each of 31 plants, these fixes, SD-33's check and
§10.9's earlier fixes reverted, fails its row.

Lincheck's time, on JDK 8u514 without Kover's agent, from one JVM, on a four-core machine shared with other work: the
region probe above took 2.8 s for one invocation and 28 s for 10,000, its planted exit failing within 100; a
three-thread scenario over §B.18's engine prototype (an async call on a direct executor awaiting a stage, a second
thread completing the stage, a third cancelling as `Call.cancel` resumes a leaf) took about 5 s to start, then 6.7 s
per run of 1,000 invocations and 18 s per run of Lincheck's default 10,000 (§10.9), and, the JVM warm, 2.7–3.1 s per
run of one invocation and 4.5–4.8 s per run of 100 or of 200: a `runConcurrentTest` call costs seconds whatever its
invocations
(one over a two-thread block incrementing an `AtomicInteger` took 0.5 s), and Lincheck 4.0, attached at run time,
installs and removes its instrumentation in each call (`withLincheckJavaAgent`).

So §10.9's scenarios were measured on a Java prototype of the per-call state built from the engine's primitives (the
flags word, region field and hook field as field-updater compare-and-sets, the region table's `ReentrantLock`,
`Thread.interrupt()`, a leaf extending `AtomicInteger` that is its stage's `whenComplete` callback, a scheduler whose
tasks the scenario inspects), on JDK 8u514 under the same conditions. Ten scenarios of two or three threads, each a
race §10.9 lists, every plant reverting one fix: in each of 10 JVMs at 200 invocations every plant failed, and at the
same invocation in all ten (the leaf's re-read dropped at 4, re-read before registering 12, no check after arming 31,
check-then-write 10, hooks in a list beside a flag 12, hooks dropped on failure 11, an exit without the lock 39, every
`interrupt()` counted delivered 12, the exit's lock taken by `lock()` 76, a registration without the cancelled check 4,
without the owner check 2), since Lincheck seeds its search with `Random(0)`; the ten clean scenarios at 200 invocations
took 40.3–41.8 s in one JVM over three runs, each call 2.4–3.0 s before its first invocation. A check-then-write written
with `getAndUpdate`, `updateAndGet` or `accumulateAndGet` (field updater or `AtomicInteger`), or `getAndAccumulate`
(field updater, JDK 8u514), passed all 108 interleavings Lincheck explored before reporting its search complete, on
JDK 8u514 and 17.0.21, and failed within 10 written with `compareAndSet` or `getAndAdd`. The invocation a plant fails
at does not move with the count or the scenarios run before it in the JVM: the `lock()` plant failed at 76 with counts
of 77, 100, 200 and 1,000 and after two or three other scenarios, and the exit without the lock at 39 with 40 and 100.
The prototype taking the exit's lock with `lock()`, which SD-27 did not then rule out, failed the prior-flag row at
invocation 98 with no plant: the exit queued on the lock while the cancel held it, and a thread waiting in
`ReentrantLock.lock()` reads as not interrupted until it acquires the lock, when its flag is restored (200 of 200 waits
each on JDK 8u514, 11.0.33, 17.0.21 and 21.0.13), so the cancel counted its interrupt delivered and the exit cleared
the thread's own; in 100 ordered runs with real threads on JDK 8u514 and 21.0.13 the thread lost its interrupt in all
100 with `lock()` and in none with `tryLock()` in a yielding loop. The model of the first paragraphs, taking a lock
acquisition as one step, could not show this; given that step, it fails a flag set before the cancel in 3 of its 59
scenarios and a sync caller's own interrupt under a parent's cancel in 2 (738,014 states). Its 77 scenarios take about
6 s on JDK 21.0.13: cheap, but a proof of the protocol, not of the code.

The prototype then took every acquisition of the table's lock by the yielding loop, registered a bound call in its
parent's table, which cancels it with the parent's abort, and read at a region's end the flags of the calls a call is
bound to. Two races it gained still lost with what SD-26, SD-27 and SD-33 had said: a thread inside one call's region,
its own interrupt set, waiting in `lock()` to enter a second call's region while that call's fork registered, read as
not interrupted to the first call's cancel, which counted its interrupt delivered, so the first region's exit cleared
the thread's own; and a bound call whose thread met the interrupt of its parent's call-deadline cancel between that
cancel's lock and its cascade cancelled itself as cancelled and ended with `InterruptedIOException`. In 100 ordered
real-thread runs each on JDK 8u514 and 21.0.13, the first lost the interrupt in all 100 with `lock()` for the entry and
in none with the loop, the second ended cancelled in all 100 reading its own flags alone and in none reading its
parent's too. As Lincheck scenarios at 200 invocations, three JVMs each, the entry's `lock()` failed at 17, the
own-flags check at 100 and a cascade cancelling bound calls as cancelled at 2, the exit without the lock moved to 40 and
the exit's `lock()` to 77, the other plants failed where they had, and the twelve clean scenarios took 46.7–50.0 s in
one JVM over three runs. The models agree: the second program, its nested call's driver waiting whenever the outer call
is aborted and the outer cascade carrying the outer abort, visits 69,865 states and the first, its top-level
`SyncDriver` keeping the flag as a nested driver does, 728,883, with no row failing in either and each plant still
failing its row. The waits with the flag set, measured with real threads, 1,000 runs after 200 of warm-up: the cancel's
hold of the table's lock (copy the lists, read and interrupt each listed thread, each blocked in an NIO
`SocketChannel.read`, whose interrupt closes the channel) took 11–15 µs at the median and 27–64 µs at the 99th
percentile with one thread, 28–35 µs and 58–235 µs with four, at most 1.8 ms, on JDK 8u514 and 21.0.13; a thread in the
yielding loop through it used about as much CPU (13–30 µs at the median), one in `lock()` 8–9 µs. A driver awaiting the
cancel's resumption after one bound call's cancel and an `onAbort` hook closing a connected socket looped 1.4–2.4 µs at
the median and 22–27 µs at the 99th percentile; a hook working 1 ms longer kept it looping, and using a CPU, 1 ms more.
On JDK 21.0.13 with one carrier (`jdk.virtualThreadScheduler.parallelism=1`), a virtual thread looping on
`LockSupport.park()` with its flag set held the carrier from the virtual thread whose hand-off it awaited, which had
unmounted on a contended lock, and neither ended within 5 s, in each of three JVMs; with four carriers and four such
pairs, each of three JVMs hung within its first eight runs of 20; with `Thread.yield()` in the loop, every run ended at
either parallelism (three JVMs of 20 runs each), the slowest in 18 ms.
