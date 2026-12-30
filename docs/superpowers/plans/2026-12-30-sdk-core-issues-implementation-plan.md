# sdk-core open issues — implementation plan for one pull request

**Date:** 2026-12-30 · **Base:** `a3e09f0` · **Status:** ready to build · **Implements:**
`docs/superpowers/specs/2026-12-30-sdk-core-issues-design.md` (the *design*; `CD-n`, `M1` to `M67` and `§n` are its)

The design says what to build and why. This plan says in what order, who owns which file, how each slice is proved, and
when it is done. It repeats no API: a step names the decision to open. Where a builder finds a decision wrong on real
input, that part stops, the design is corrected, and the work goes on from the corrected text.

---

## 1. Before the first commit

| # | Do | Done when |
|---|---|---|
| P1 | Read `CLAUDE.md`, the design whole, and the skills `java-sdk-designing-code`, `java-sdk-changing-the-public-api`, `java-sdk-verifying-changes` and `java-sdk-shipping-prs` | — |
| P2 | Prepare the machine. In a cloud container Maven Central answers 429 to shared addresses; `.agents/setup.sh` holds the mirror this repository uses, and installs Python 3.14 for the skills' scripts | `./gradlew build` succeeds on the unmodified base. It did in such a container on 2026-12-30, the shrink guard and the allocation gate included, in 6 min 30 s |
| P3 | Search the tracker again: `gh api 'repos/dexpace/java-sdk/issues?state=open&labels=sdk-core&per_page=100&page=1'`, then page 2 | Each issue missing from the design's Appendix B is given a verdict there. Nine issues this change closes lack the label, so search also for what it deletes, one symbol of design §9 at a time, with `created:>=2026-12-30` |
| P4 | Check for drift: `git diff --stat a3e09f0..origin/main -- ':!docs/superpowers'` | Each design row resting on a changed file is checked again, the spec, the build scripts, the dumps and the tests included |
| P5 | List the open pull requests: `gh api 'repos/dexpace/java-sdk/pulls?state=open&per_page=100' --jq '.[].number'` | None was open on 2026-12-30. Each one open now that touches this change's files is named in the body |

The maintainer confirmed the design on 2026-12-30, so nothing else has to be decided first.

## 2. Order and ownership

```
S1 foundations → S2 models → S3 errors → S4 serde and bodies ─┬→ S5 operations, pagination ─┐
                                                              ├→ S6 events, async adapters  │
                                                              ├→ S7 authentication, proxy   ├→ S10 join
                                                              ├→ S8 engine, plugins         │
                                                              └→ S9 transports              ┘
```

S1 to S4 are built in sequence and each is reviewed before the next starts, since everything rests on them. S5 to S9
may be built in any order, or side by side. S10 joins them.

**One owner per file that two parallel slices would touch:**

| File or fact | Owner | Others |
|---|---|---|
| `HttpPipeline.kt`, `CallPlan.kt`, `PipelineCompiler.kt`, `SlotStage.kt`, `HttpPlugin.kt` | S8 | — |
| `client/WireFailures.kt`, `client/TransportFailures.kt`, `internal/Fatal.kt` (CD-28's helper) | S3 | call them |
| CD-28's sites | S5 `AsyncPaginator.kt`, S7 `BearerTokenCache.kt`, S8 the other four | — |
| `HttpSyntax`, `Immutables`, `HeaderRedactor`, `Request.kt` | S2 | call them |
| `Response.withBody`, `ResponseExtensions.kt` | S4 | S8 calls `withBody` from its own `StreamedResponseBody` |
| `Request.options`, its merge at every way to send (CD-17) | S4 | S5 fills it in `toRequest` and puts it under every page |
| `plugins/Auth.kt` | S7, `AuthStage` | S8 changes its one `configureSlot` line |
| `ErrorBoundaryTest` | S3, then S4 | S5 and S6 test their exits in their own classes |
| `VmErrorInCallbackTest` (#602) | S8 | S10 adds the rows for S5's and S7's sites |
| `CollectionAccessorsTest`'s table, `ExampleApp`, `ShrinkSurvivalApp` | each slice, the lines it breaks | S10 diffs them |
| `ProxyOptions.kt` and each transport's `applyProxy` | S7 | S9 leaves those functions alone |
| `HttpTransportContract` | S9 | S10 adds the gzip row, which needs S8 and S9 |
| `docs/`, `README.md`, `CLAUDE.md`, the skills | S10 | a slice notes what it needs in its commit body |
| `api/*.api` | each slice, for the modules it touches | S10 regenerates all of them once more |

**A slice carries every module it breaks.** Each of S1 to S8 removes names that main code outside `sdk-core` uses, so a
slice that leaves them to S10 leaves the build red. Before its first commit it runs

```bash
git grep -lE '<the names it removes>' -- 'sdk-*/src/**' 'sdk-*/*.kts' 'sdk-*/*.properties'
```

and edits each hit in the same slice. **Two changes delete no name, and only the compiler finds their sites**, so S3 and
S4 also compile every module before their first commit: members that no longer declare `IOException` leave an
unreachable `catch` in Java, and a `Response.body` that is never null turns each `body?.` into an error, at least 65 in
16 files. The hits are the adapters, `HttpTransportContract`, `ExampleApp`, `ShrinkSurvivalApp`,
`PipelineAllocationBenchmark`, and the keep rules under `META-INF/proguard`, which name `Serializer`, `Deserializer`
and `OkioIoServiceProvider`.

**Every slice:**

1. Writes the failing test for each issue it closes first, using the issue's own input, and keeps the output it failed
   with for the Test plan.
2. Plants the defects its table lists, sees each go red, and removes them. A defect that leaves every test green means
   the test is missing, not that the plan was wrong to ask. A race is planted ten times over, as
   `java-sdk-verifying-changes` asks, or decided by a latch or by Lincheck.
3. Deletes what it replaces in the same commit, and leaves no deprecated alias.
4. Passes `./gradlew build`, and runs `apiDump` only for changes the design names. The build includes the allocation
   gate, which fails in both directions: a scenario that becomes cheaper than its baseline by more than the margin needs
   the baseline's own update procedure, with the reason.
5. Gets a review of its own diff by `java-sdk-reviewing-prs` before the next slice builds on it.

Commit subjects follow `CLAUDE.md`: Conventional Commits, at most 72 characters, `!` when the commit breaks a caller.

## 3. Slices

An issue is listed where its last code lands, so no slice claims an issue that another still has to finish in code. S10
also writes the documents that #336, #408, #456, #485, #490, #491 and #501 ask for, so none of those is done before it.

### S1 — Foundations (CD-2, CD-3, CD-4, part of CD-34)

**Finishes:** #232, #306, #307, #310, #311, #348, #421, #453, #474. Not labelled: #233, #273, #433, #473.

1. Move `sdk-core/src/testFixtures` into `sdk-plugin-testing/src/main`, package unchanged: 84 visibilities, a few return
   types, the two members CD-34 names opened, and `FakeHttpTransport`'s one detekt finding. `LegacyAsyncTransport` goes
   to `sdk-core`'s `legacyFixtures` source set, with the compiler option `compileTestFixturesKotlin` has today.
   `sdk-core` drops `java-test-fixtures`. Every module's tests use the kit. The listener's services file moves to the
   test resources of the four modules CD-34 names. This comes first, so later slices edit fixtures where they will stay.
2. Declare `api(libs.slf4j.api)` in `sdk-core`, drop the root `compileOnly`, and delete the absence support CD-2 lists.
   Add the check for the 2.0 API to `ClientLogger`, and a run of one test with `slf4j-api` 1.7 on the classpath.
3. Declare each public dependency as `api(…)` (CD-34), adding `jackson-databind` to the version catalog, and add
   `sdk-consumer-test`.
4. Take `IoProviderContract` out of M20's five files as CD-3 divides them. Add an over-length write, which fails on
   Okio (M30); fix `OkioBuffer.write` and `OkioBufferedSink.write`, and see Okio pass.
5. Write `JdkIoProvider`, `SegmentBuffer` and the two buffered adapters until they pass it too, the kept segment and the
   whole-chunk sink included.
6. Replace `Io`'s state (CD-3). Delete discovery, `OkioIoServiceProvider`, its services file and its keep rule. In
   `IoTest`, thirteen tests go with it: three on `selectProvider`, three on `loaderSearchOrder`, two on
   `ServiceLoader`, the one on `loadCandidates`, and the four on the warning for replacing a provider that was handed
   out.
7. Delete the members CD-4 names and merge the chunk constants.
8. In every test outside `sdk-io-okio3`, remove the provider installs and write `Io.provider` where `OkioIoProvider` is
   named; drop `sdk-core`'s test dependency on that module. Besides the discovery tests, one `sdk-core` test noticed a
   different provider (M19).
9. In `gradle/libs.versions.toml`, raise `jackson` to 2.21.10, `junit-jupiter` to 5.14.4 and `junit-platform` to
   1.14.4, or a later patch of each (CD-34), in a commit of its own. No source changes.

| Test | Must fail when |
|---|---|
| `IoProviderContract`, both providers | `SegmentBuffer.write` moves a segment without reducing `source.size`; a peek reads its parent's cursor; a write after `close` throws `IllegalStateException`; a `Source` returning 0 is read again; an over-length write moves what there is |
| `IoTest`: many threads install two providers, and exactly one instance wins; the same instance twice is no error | `installProvider` reads, then sets |
| `JdkIoProviderTest`: M46's gigabyte each way, by `getThreadAllocatedBytes` | A drained segment is dropped; the sink passes on a part-filled one |
| `ClientLoggerTest` with `slf4j-api` 1.7 | The check for the 2.0 API is removed |
| `sdk-consumer-test`, whose `sdk-core` source set calls `LoggerFactory` | One module's `api(…)` goes back to `implementation(…)` |
| A check in the kit that its main resources hold no `META-INF/services` entry, and one in each of the four modules that the listener ran | The listener's file is back there; one module's copy is missing |

This is the largest mechanical slice, so commit steps 1, 2–3, 4–6, 7–8 and 9 separately.

### S2 — Syntax, immutability and models (CD-5 to CD-8)

**Finishes:** #253, #256, #295, #296, #298, #300, #301, #303, #304, #342, #345, #349, #375, #506.

1. Add `HttpSyntax` with `HttpSyntaxTest`; move `MediaType` onto it. S5 and S7 move the parsers they own.
2. Add `immutableList` and `immutableMap`; use them at every site of M2 and in the three types that hand-write it.
3. Turn the four data classes into classes, and add the string forms. Add `HeaderRedactor`, and move `EventRedactor` and
   `LoggingStage` onto it.
4. Give `Headers` and `MediaType` hand-written equality. Apply CD-8 row by row, one commit per issue, so a later bisect
   lands on one rule.
5. For the URL rule, add `rewrittenUrl` first, then the check. Twenty-four existing tests build a URL it refuses (M25).
   In `sdk-core` the 16 keep their assertions and build their input with `rewrittenUrl`. The 8 in the transports become
   `RequestTest` rows as CD-8 says. `OutboundSecretFilter` rewrites the URL in two places, one of them a bare `url(…)`
   inside an `apply`. Add `UrlRedactor.origin`, and use it in the messages of `Request` and `UrlSyntax` (CD-11). **None
   is deleted without its replacement**: most hold that a secret never reaches a malformed authority.
6. Write `CollectionAccessorsTest`. It parses `sdk-core.api` for methods returning `java/util/List`, `Set`, `Map` or
   `Collection`, and for static fields of those types, and fails for one that is not in its table. Later slices keep the
   table current.
7. Update the tests that hold the old shape: `EngineTest` ("sendAsync runs across direct, pool…") and `ResponseTest`
   ("newBuilder round trip") compare responses by value, `HeadersTest` ("toString delegates to the underlying map")
   expects the raw map, and `ETagTest` rejects `strong("")`. Four rows of `MediaTypeTest` expect a parse to fail for an
   empty key, a missing `=`, an empty value and a control character in a value; those parameters are skipped now.

| Test | Must fail when |
|---|---|
| `CollectionAccessorsTest` | `Headers.values` returns the stored `ArrayList`; `Status.CANONICAL` is a plain `listOf`; a row is deleted |
| `ModelToStringTest`, with a planted secret in a header, the userinfo, a query value and a form field | `Headers.toString` or `QueryParams.toString` prints an unlisted name's value |
| `QueryParamsTest` | Pairs are grouped by name |
| `HeadersTest`, `MediaTypeTest`: equality by value; `text/plain; charset=ISO-8859-1` keeps its charset beside `file name=x`, `name=é`, `x`, `x=`, `x=""` and `=x`; `of` refuses an empty value; 100,000 seeded media types that `of` accepts read back equal | Equality falls back to identity; a parameter with a bad name fails the parse; `of` accepts an empty value |
| `RequestTest`: each `url` overload; the refusal quotes no secret; inbound headers holding `é` are refused, and accepted once it is removed | One overload skips the check; `headers(Headers)` copies without checking |
| `OutboundSecretFilterTest`, its assertions unchanged, its malformed inputs set through `rewrittenUrl` | The filter rebuilds with `url` in place of `rewrittenUrl` |

### S3 — Errors (CD-9 to CD-11, `classify` from CD-33, the helper of CD-28)

**Finishes:** #250, #255, #470.

1. Move the three SPI types to `client`, with `NetworkException`'s two new parameters, which `rebuildFailure` copies.
   Add `internal/Fatal.kt`; `Call.openAttempts` and `sentElsewhere`, whose writers go up to the first side call; and
   the one function that puts the call's answer on a failure, called from `Chain.proceed`, before the `FailureHook`s
   and in `normalizeCallFailure`. `RedactedToStringTest` requires every public class of `client` to be final: leave
   `Throwable`s out of that check, since `NetworkException` stays open.
2. Add `errors/` and `ErrorResponse` (without `decodeBodyOrNull`, which S4 adds). Replace `HttpExceptionFactory`.
3. Add `WireFailures.kt`. Convert at the entries CD-9 lists, and at the exits that exist now: `send` and `sendAsync` on
   the pipeline and the two side senders, `FetchBoundSender`'s two failures, the handler overloads, the futures that
   fail outside a driver, `throwOnError`, `HttpException.from`, `ErrorResponse.read`, and the closing and reading
   members of `Response`, `ParsedResponse` and `ResponseBody`, with `closeBody()` for the engine. S4 adds `decode`, S5
   the page walks, S6 the event stream; until then a failed read inside a page or event loop stays an `IOException`,
   and `Page.close` calls `closeBody()`, or six pagination tests fail. Give `asTransport()` its internal entry. Turn
   the two refusals of `RedirectStage` that a server can cause into the failure CD-9 names.
4. Apply the classification table of CD-33 in the public `TransportFailures.classify` and `classifyAsync`, walking the
   whole cause chain for a certificate failure. Give the engine, in `runTransportExecute` and
   `Suspensions.classifyStageIo`, an internal form of each that never says `false` (CD-9).
5. Update the existing tests: 120 in 28 classes of `sdk-core`, 12 in the OkHttp transport and 11 in the JDK one (M66),
   and those that catch what `send` throws in `OpenTelemetryTracerTest` and `MonitorRecipeTest`. Add a helper to S1's
   kit, `assertFailsOnWire<T> { … }`, which checks the caller's type and returns its cause, so most become one-word
   edits that keep their other assertions. **A negative type assertion moves to the cause:** `HttpTransportContract`
   says in three tests that a failure is *no* `DeadlineExceededException` or `NetworkException` (attempt timeout,
   interrupted upload, cancel while awaiting headers), which a caller's exception always passes. Beyond the plain
   ports:
   - `LoggingTest` pins the class name of `NetworkException` as the thrown type and as `error.type`; these now differ.
     `HttpExceptionFactoryTest` rejects 1xx and 3xx, which `from` maps to the base class.
   - Closing and reading: three tests of `ObservedResponseBodyTest`, one each of `LoggingTest` ("response body partial
     read…"), `LoggingDisabledBackendTest` ("…still logs a response body read error") and `ResponseHandlerTest` ("a
     handler failure is cached…"), the contract's `bodyReadStalledPastReadTimeoutFailsPromptly`, and the JDK transport's
     `watchdogThreadExitsWhenIdle…`.
   - `RedirectTest` ("scheme downgrade rejects…", "status x method x body matrix…") and `SecurityWireSuiteTest`
     ("closed issue 9…", "issue 246…") expect an `IllegalStateException` where a server caused the refusal.
     `ErrorExitCloseSweepTest` ("Response buffer and throwOnError…") and `ZeroReadBodyLoopTest` ("Response throwOnError
     fails fast…") expect the read failure in place of the 500.
   - Two tests throw a made-up `DeadlineExceededException` and now see a `TransportException` (M67), in `AuthTest` and
     `BearerSharedFetchTest`, as do two in `RetryTest`.
   - `CallStateInterleavingTest` has two ("ordered - attempt deadline fires…", "ordered - nested driver parked…") that
     only `interleavingTest` runs, so `test` stays green without them.
   - These stop compiling: `PipelineJavaCallerTest`, whose lambda `Sender` calls `transport.execute`; `EventsTest`,
     `RetryTest`, `HttpErrorMappingTest`, `ZeroReadBodyLoopTest`, `JsonResponseHandlersTest` and
     `ResponseExtensionsTest` where they use the factory, `peekBody` or `deserializeBodyOrNull`. The cases of the last
     wait for S4's `decodeBodyOrNull`.

| Test | Must fail when |
|---|---|
| `ErrorBoundaryTest`, exits: **one row per line of CD-9's exit table that exists by S3**, each with a transport that fails, times out, is cancelled from inside the call and is interrupted, blocking and async where the exit has both; an interrupt gives `CallCancelledException` when blocking and `TransportException` when async; the check a fast path makes before it sends says `false`; M67; a handler that throws and a close that then fails, which hangs from the cause; `asTransport()` gives `IOException`, with `Call.NONE` too; a hook that throws `InterruptedIOException("timeout")` with nobody interrupted gives a `TransportException` | One `toSdkException` is removed, tried at each exit; `asTransport()` calls the public `sendAsync`; the type alone decides a cancellation, or a timeout; the conversion runs before `closeSuppressing` |
| A Java test: `try (Response r = sender.send(q))` with `catch (SdkException e)` alone, and `new TransportException("x", io)`, compiled and run over a dead connection | `Response.close` declares `IOException` |
| `ErrorBoundaryTest`, entries: one row per member CD-9 lists, and one per stage that fails later, blocking and async: user code whose nested send fails on the network → Retry sends again | `callUserCode` is removed at a hook, the interceptor, `execute` or `authenticate`; the conversion is removed in `mapStageThrowable` |
| `BearerSharedFetchTest`: a second waiter fetches again after the fetch it shared failed on its runner's deadline | `callUserCode` is removed at `getToken`. The entries test stays green there (M17). The row that turns red for it, for `getTokenAsync` and for the token's stage is one whose runner's attempt times out inside `sender.send` |
| `ReachedServerTest`, each row blocking, async, and **async over a non-blocking transport with no event sink**: a POST whose first attempt times out reading, gets a 503 or gets a 303, and whose last is refused; the same in a nested pipeline, under an empty outer one and under `Redirect`, and in a pipeline a wrapping transport sends through; an interceptor whose `proceed` is refused and whose backup times out, by `send` and by `asTransport()`, or answers before a later hook fails (M52); **M61's whole list**: the interceptor that asks the flag before it pays through a backup, with the backup's requests counted, and what a `CALL` `FailureHook` sees; the first failure thrown on with the backup's suppressed; both wrapped in a new `IOException`; a foreign client's timeout; a nested pipeline whose own hook or authenticator throws a raw `ConnectException`; **a backup sent by `asTransport()` and still in flight, directly and nested twice, when `proceed` is refused**; a call cancelled mid-attempt. And with `false`: two refusals, after which that interceptor does use its backup; a refused backup, whichever failure is thrown on; a call deadline that passes in the backoff after them, on a clock whose `sleep` overshoots, as Retry gives up before a wait it can see is too long; a hook that fails before anything is sent; a refusal after a side request that succeeded | The flag is read from the last `NetworkException` alone; the counter changes in `emitAttemptFinished`; an attempt is open on its own call alone, or on the parent only once the nested call ends; `sentElsewhere` is not set, or only for a failure that says `true`; the engine classifies with the public form; `Chain.proceed` hands on the attempt's own answer; the hooks get it; `normalizeCallFailure` passes the last failure on as it is |
| `ErrorBoundaryTest`: after a read timeout and a refusal the first failure hangs from the caller's `cause`; a nested pipeline that ends with a certificate failure after a redirect is not retried by the outer one | `normalizeCallFailure` hands on a copy |
| A Java test and a Kotlin one that ask `mayHaveReachedServer` in one `catch` of several types | The property is on the three wire types alone |
| `BearerSharedFetchTest`: a certificate failure shared by two calls ends both after one attempt | `rebuildFailure` drops the flags |
| `HttpExceptionTest`: every code from 400 to 599 | `ServiceUnavailableException` extends `HttpException` directly |
| `ErrorResponseTest`: M3; a body over the cap, and one of exactly the cap; with `HttpErrorMapping`, a call cancelled while the error body is read, over a stream that fails with a plain `IOException`; the same with the call's deadline, which gives a `CallTimeoutException`; and a blocking caller interrupted there | The read failure replaces the 404; the cancelled call, or the interrupted one, ends as a 404 |
| `HttpExceptionTest`: `from` a 2xx is refused. `MessageTest`, which later slices extend: a URL with a bot token in its path, through every message CD-11 names, the older refusals included | One message prints the path, tried at each file |
| `TransportFailuresTest`: M23's four chains, one of them the JDK 21 shape, and one row per line of CD-33's table | Only the direct cause is looked at |

### S4 — Serde, bodies and the Jackson module (CD-12 to CD-16, CD-36)

**Finishes:** #240, #261, #299, #340, #344, #350, #426, #450, #451, #452, #456, #489, #490, #491, #492, #493, #494. Not
labelled: #431.

1. Rewrite `TypeRef` (CD-13), then `Serde` with `JacksonSerde` and its `rootType` rule, and `SerdeContract` in the kit.
   Add the three keep rules to `sdk-core.pro`, and a captured `List<…>` to `ShrinkSurvivalApp`; see `r8Run` fail without
   them.
2. Rewrite `RequestBody`'s factories and `toReplayable`, then `MultipartBody` and `FileRequestBody`. Drop
   `ObservedRequestBody`'s override, and have its three tests on the wrapped copy assert the captured bytes.
3. Make `Response.body` non-null, with `EMPTY`, `isReplayable` and `Response.withBody`. Delete
   `ResponseBody.abortHandle` and, with it, the way to open an `SseStream` over a body alone. `EMPTY`'s class stays
   private to `ResponseBody`: two threads that could initialise a class and its subclass separately can deadlock. This
   breaks null branches in both transports, both event adapters, `PluginHarness`, `HttpPluginContractSupport` and the
   two sample apps.
4. Add `Response.decode`, `ResponseHandler.decoding` and `ErrorResponse.decodeBodyOrNull`, with their row in
   `ErrorBoundaryTest`, and give `string()` and `discarding()` the status check. Delete `JsonResponseHandlers.kt`.
5. Do the Jackson items of CD-36, `TristateModule`'s name included, and give `TristateSerializer` and
   `JsonFieldSerializer` `rootType`'s rule (CD-14). Two rows of `OpenEnumModuleTest` assert the old module name.
6. Add `Request.options` and its builder method. Merge it at the six places that call `mergedDefaults.merge(options)`,
   at both forms of `asTransport()` and in `SidePipeline.sendBound`, and put the request's and the call's options,
   merged, on the request the engine hands down.
7. Update the tests that hold the old shape: a `null` body in `ResponseTest`, `ResponseBufferedAndPeekTest`,
   `AsyncAmbientInterruptSweepTest` and `SseStreamTest` ("throws when the response has no body"); mark and reset in
   `RequestBodyTest`. `SerializerTest`, `DeserializerTest`, `RequestBodyDxTest`, `RequestBodyJavaTest`,
   `ResponseExtensionsTest` and `JsonResponseHandlersTest` go with what they test, each case that still applies moved.
   `MultipartBodyTest`, `JacksonSerdeTest`, `JsonFieldModuleTest`, `OpenEnumModuleTest`, `TristateModuleTest`,
   `OpenEnumJavaTest`, `PackagePrivateOpenEnumTest` and `JsonFieldJavaModelTest` call the old codec methods and are
   ported.

| Test | Must fail when |
|---|---|
| `RequestBodyTest`: M1; `héllo` in ISO-8859-1; `€` in ISO-8859-1; `charset=latin-1`, which the JVM does not know; a cap passed at once, and part-way through a stream that counts what was pulled; the caller's stream is still open after the write | The charset is fixed to UTF-8, or falls back to it for an unknown one; the cap is checked only after buffering |
| `ResponseBodyTest`: a replayable body gives a fresh source each time, any other the same one | `isReplayable` is true for a streamed body |
| `ResponseTest`: `buffer` holds nothing of the call; `peek`'s copy keeps the abort handle | `buffer` calls `withBody` before it closes; `peek` builds a new response |
| `ResponseDecodeTest`: 204 with an empty body, 404 with JSON, 304, a body that dies half-way, a chunked body, **an empty chunked 200**, a serde that returns `null` | Emptiness is read from `contentLength() == 0`; the null passes |
| `ResponseHandlerTest`: `string()` and `discarding()` on a 404 | They ignore the status |
| `TypeRefTest`: M12; a captured and a built `List<Pet>` decode the same JSON to equal values; `of(List.class)` fails; `listOf(of(int.class))` decodes `[1,null]` with its `null` | The superclass check is removed; `of` keeps the primitive |
| `SerdeContract`: M8's round trip; M41's pairs, one per shape: a sealed interface, a subclass in a list and in a map, a generic envelope and its subclass, `HashMap.values()` as a `Collection` and as an `Iterable`; M58's patch, alone, in a list and in an envelope, and its `JsonField`; a mapper with `INDENT_OUTPUT`; a stream that fails inside a list (M24) | `encode` uses `writeValueAsBytes(value)`, or `writerFor(declared)`; the fallback for a lost element type is removed; `TristateSerializer` or `JsonFieldSerializer` writes by the runtime class; the generator comes from the factory; the unwrapping of `JsonMappingException` is removed |
| `RequestOptionsTest`: M56 and **each of M62's six ways to send**, a token fetch and `detachedSideSender` too, blocking and async; a derived pipeline's default loses to them; `newBuilder` keeps them; the call's own win, in a nested pipeline as well; M65's page 2, which gets no login; equality does not look at them; a backup with other schemes fails with the message CD-17 quotes | One site merges two layers, tried at each; the request is handed down without the call's options |
| `RequestBodyTest`: an unencodable value fails in `encoded` with `mayHaveReachedServer = false`, and with `true` when a hook builds one after an attempt timed out | The flag is fixed; it is not raised as the exception leaves the call |
| `r8Run` | One of the three keep rules is removed |

### S5 — Operations and pagination (CD-17 to CD-21)

**Finishes:** #267, #315, #319, #321, #332, #408, #409, #413, #417, #461, #462, #466, #603.

1. Rewrite `OperationRequest` and its assembler, `buildUrl` in #413's form, with its options put on the request.
2. Write `Page`, `PaginationStrategy` and `PageWalk`; port `Paginator`, which keeps `PageWalker`'s interrupt check,
   then `AsyncPaginator`, onto `PageWalk`. The walk puts the initial request's options under every page's. Put
   `reportFatal` at the walk's site of #602, the completion lambda of `step()`, and rethrow what `fetchPage` catches.
   Reverse the two assertions of `ErrorExitCloseSweepTest` CD-21 names.
3. Rewrite the three strategies on `withQueryParameter`, in the new `RequestExtensions.kt`, and `HttpSyntax`. Delete
   what CD-18 lists. Move the two `maxPages` tests CD-20 names to a cursor that advances.

| Test | Must fail when |
|---|---|
| `OperationRequestTest`: the path cases of #267, `%2e{b}` with a dot among them; an empty value in both forms; a file body that cannot be opened; an operation's security requirement reaching the `Auth` slot by `send`, by `sendAsync` and on every page of a paginator, with nothing passed beside the request | The dot check looks at each value instead of the assembled path (`{a}{b}` with two dots); `toRequest` leaves the options out |
| `PaginatorTest`: M10 with and without items; a last page that leads back to the first request; a walk resumed at page 7 whose page 8 leads back to 7; **the page that leads back is delivered, and the next pull fails**; `maxPages`; `pagesFrom` a foreign saved request, a refused one and one with a one-shot body; **a strategy that builds the next request from the link alone, and a saved request resumed the same way: every page carries the initial request's security and `maxRetries(0)`**; a typed envelope; a loop left early holds no connection; a send and a body that fail give a `TransportException`; a `VirtualMachineError` from `close` after a parse failure | The repeat check is removed, or compares with the request just sent, or with the initial one, alone; `receive` throws in place of returning the page; a page's request keeps its own options alone; `pagesFrom` skips the origin rule; `receive` uses `response.use` |
| `PageWalkerInterruptTest`, on `Paginator`, over a sender that is no pipeline; an async walk whose pool thread carries a stray flag goes on | The interrupt check is dropped; it moves into `PageWalk` |
| `AsyncPaginatorTest`: the same walks; #603's test, and one where `sendAsync` itself throws the error; 10,000 pages that complete at once | The trampoline recurses; `fetchPage` only fails the future |
| A Java test that catches `SdkException` around a page loop **over a dead connection**, and one that decodes inside a `CursorExtractor` lambda | The iterator lets the `IOException` through; `extract` declares nothing |

### S6 — Events and the async adapters (CD-22)

**Finishes:** #305, #309, #336, #422, #423, #465, #485, #620.

1. Write `EventStream` by moving `SseStream`'s state machine as it is, then the mapper and `IncompleteEvent`, which
   `ServerSentEventReader` takes too.
2. Port the Reactor and coroutines adapters, with `events()` in the place of `requireSseSuccess`. Delete what CD-22
   lists. `CoroutinesTest` and `ReactorTest` catch `IOException` from event streams in four places.
3. For #485: the `LeakDetector` KDoc says why its live set has no cap, and the two KDoc passages that release a body by
   closing its source are gone with their functions. S10 writes the README caveats and the §15.10 note.

| Test | Must fail when |
|---|---|
| `EventStreamTest`: #305's input under both options; a 404 JSON body; a 200 JSON body, and one whose `Content-Type` cannot be parsed, both closed; a 204, an empty stream; a keep-alive comment, which never reaches the mapper; a CR split across chunks; close from another thread during a blocked read, which gives a `CallCancelledException`; a body that fails gives a `TransportException`. `lastEventId` after **an event without an id that follows one with an id**, a keep-alive among them; after a mapper skipped the event; after a loop stopped at the first of three events in one chunk, **with a mapper and `hasNext()` called**; after an event the end of input cut off; after an empty `id`; **and on a second stream, opened with the header, that ends before any id**. `retryDelay` through the same rows | The null check moves outside the releasing scope; an event without an id clears it; `lastEventId` follows what was parsed, or what `hasNext()` mapped; a cut-off event moves it; it starts as `null`; a comment reaches the mapper; the media type is not looked at |
| Both adapters: a 404 whose body stalls, cancelled; `incomplete` | `events()` is called while the response is wrapped |
| A Java mapper compiled with `-Xlint:unchecked -Werror`, in a loop that catches `SdkException` | `skip()` returns `Result<Nothing>` |

### S7 — Authentication and the proxy model (CD-23 to CD-26)

**Finishes:** #159, #215, #251, #286, #287, #288, #289, #290, #351, #352, #354, #357, #358, #359, #363, #428, #463,
#464, #516. Not labelled: #278.

1. Move `AuthChallengeParser` onto `HttpSyntax` and fix it; add the generator and `HeaderGrammarTest`.
2. Write `DigestChallenge`, `DigestSessions` and `HttpDigestAuthenticator`, and `CredentialOutcome` with its calls in
   `AuthStage`, porting the RFC 7616 §3.9 vectors from `DigestChallengeHandlerTest`. Delete the family CD-23 lists. Add
   the class to the lists of `SecurityWireSuiteTest`, which fails until then, and of `PaginatorSecurityTest`, which
   does not.
3. Write `ClientCredentialsGrant`, and list it in `RedactedToStringTest`.
4. Delete `ProxyOptions.Type` and `challengeHandler`, there and in both `applyProxy`s, with the tests that hold them:
   in `ProxyOptionsTest` five about SOCKS (its types, `type=` in `toString`, a `:` allowed) and three about the
   challenge handler, and one of the latter in each transport. #609's tests name neither, so they stay. Refuse the
   other schemes, delete the passages #428 lists and `GLOB_BUILDER_SLACK`.
5. Put `reportFatal` at `BearerTokenCache`'s two sites.

| Test | Must fail when |
|---|---|
| `HttpDigestAuthenticatorTest`, against a server that checks the response hash, **that each nonce's count starts at 1** and never repeats, and the client nonce: 401 then 200; the second call sends up front; 64 concurrent calls; two long-lived nonces in turn; another realm on the same origin, with a nonce of its own and with the same one; a one-shot body on the second call; `userhash`; each unusable challenge, and after one with a nonce holding `é` a **second call that still reaches the server**; a wrong password, **over five calls**, with one nonce and with a fresh nonce per 401: six requests. Against two nodes that do not know each other's nonces and send no `stale` (M55): 200 of 200 calls, **for an API that answers 200, and for one that answers 404, 403 or 409** (M63); a restart in between, also while calls of two realms are in flight | Counts are keyed by origin alone, or go on across nonces; `-sess` draws a new client nonce per request; the guard compares nonces instead of realms, or does not ask whether the origin accepted the credentials; only a 2xx or 3xx counts as accepted; one realm is kept per origin; `renewedBy` copies the count, or keeps the key; an unusable challenge is stored |
| `DigestSessionsTest`: a session in use beside 3,000 foreign nonces, then its own nonce offered again | One LRU of nonces serves all origins |
| Through both real transports: M33's URLs, the target received equal to the `uri` signed | The raw path is signed |
| `ClientCredentialsGrantTest`: the form sent, with and without scopes; `token_type: bearer`; both client authentications; an untrusted token origin fails and names `addTrustedOrigin`; a 400; `expires_in` missing, `"3599"`, `0` and `1e30`, each replaced after `defaultLifetime` where it cannot be read, against an API whose 401 has no `WWW-Authenticate`; a `tokenUrl` over plain HTTP; a `defaultLifetime` of zero, below it, or past what an `Instant` holds; `parameter("scope", …)`; a missing `access_token`; a bare token, a JSON string and broken JSON, **with the token searched for in the whole exception chain and the log** | Client id and secret are not form-encoded before Base64 (`a:b%`); an unreadable lifetime counts as unlimited; the decoder's exception is the cause |
| `ProxyOptionsTest`: `HTTPS_PROXY=socks5://…` is ignored with one warning that quotes none of it | The scheme is not looked at |
| `HeaderGrammarTest`, seeded, a challenge split over two field lines included; `Digest , realm="x"`; `Digest nonce=dGVzdA==, realm="x"`; `Basic realm="x` on one line and a whole challenge on the next. **The same lines on a 401 evict the bearer token exactly when one holds a `Bearer` challenge** (#516) | The eviction looks at the first line alone; empty list elements end a challenge, before its first parameter too; a token68 may be a bare `=`; each line is parsed alone, or an open quote runs into the next |

### S8 — Engine, plugins and instrumentation (CD-27 to CD-32)

**Finishes:** #216, #217, #322, #333, #362, #367, #368, #369, #372, #373, #419, #427, #429, #486, #604, #618, #619,
#621.

1. Give each fork its deadline and each child call its parent's (CD-27), and set the fork frame aside in engine
   segments. Then put `reportFatal` at the sites CD-28 names in `Sender.kt` and `Suspensions.kt`, and have the four
   tests it names read the error from the thread's handler. In `AsyncAmbientInterruptSweepTest`, the cross-clock test
   starts the parent's attempt deadline before it creates the child, as the engine does.
2. Move the slots into `PipelineBuildState`'s map and give `configureSlot` the place of the five methods (CD-29),
   changing no behaviour. About 40 test calls go through one test extension, `withSlot(kind, stage)`, and
   `InstallScopeTest`'s five rows become one. Commit it alone. Then add the two slots, and both plugins to
   `builtInPluginClasses`.
3. Add `RateLimit` with its event and Retry's question, `Decompression`, and progress. List `RateLimit`,
   `Decompression` and `RateLimitedException` in `RedactedToStringTest`, and the first two in
   `BuiltInPluginContractTests` and in the kit's `ContractDefaults.allBuiltInPlugins()`: all three lists are kept by
   hand, and the last two stay green without them.
4. Apply CD-30's rows, one commit each.

| Test | Must fail when |
|---|---|
| `ForkDeadlineTest`, blocking and async: M5; an `ATTEMPT` interceptor's fork ends with its attempt; an `ATTEMPT` hook's fork that waits in short steps, and one a busy executor starts only during attempt 2, both end at attempt 1's deadline; an unstarted `CALL` fork awaited inside an attempt ends at that attempt's deadline, and the same fork won by a latched executor thread does not; a side call sent from a `CALL` fork; one through `asTransport()` (M39), which lives on in a blocking call and, by CD-27's stated limit, ends with attempt 1 in an asynchronous one; attempt 2 resumed inside attempt 1's fork by an executor that runs tasks in the caller, which may still call `proceed` | A fork reads the running attempt's deadline; a fork reads its deadline when it starts running, not when created; a child call reads its parent's live field; the frame is not set aside; an inline claim ignores the waiting thread's deadline, or stores its own on the task |
| `PermitClockTest`: M43's load on a manual clock, one caller in ten also asking `expectedWait` ahead: quota sent, no permit used twice, no two closer than the interval; and `reserve` against `giveBack` under Lincheck | A given-back permit is dropped, or offered only when it was the last one; `expectedWait` drops permits |
| `RateLimitTest`, with and without Retry: steady pace, burst; refusal by `maxWait`, by the call's timeout, and by an enclosing attempt's deadline, which alone is retryable; a deadline already past, which is a `CallTimeoutException`; an interrupt while waiting, the flag kept; **M43's load through a pipeline, callers cancelling, blocking and async**; a cancellation during an asynchronous wait; retries and redirect hops drawing permits, an Auth replay and side requests drawing none; a derived pipeline sharing the quota; a 503 with a `Retry-After`, then no permit in time, which returns the 503; the event for a wait and for a refusal, and `CallFinished.errorType` of a refusal after a 503; async with a scheduler holds no thread | The attempt deadline runs during the wait; the stage keeps a cancelled call's permit; `SidePipeline` keeps the slot; Retry does not ask |
| `PipelineOrderTest`: the seven slots, read from what each records on one call | Two enum constants are swapped |
| `DecompressionTest`: gzip, `deflate` raw and with zlib, `gzip, gzip`, `br, gzip`, `GZIP` in capitals, 2,000 codings, two gzip members read a byte at a time, a truncated body, a HEAD, a 204 with its headers, a caller-set `Accept-Encoding`, an event stream, a `Range`, a 5 MiB body read lazily, 300 closes racing a read, a second request built from `response.request`, and M57's two calls that go on after a close | Decoding ignores who asked for it; the stream opens eagerly; `available()` is passed through; `close()` ends the inflater without the lock; the response keeps the request that was sent; the number of codings has no limit; the close aborts the call |
| In each transport's own tests: a gzip body that stalls half-way, closed by another thread (M40) | `close()` closes the raw body instead of firing the abort hooks; the reader looks at the mark before it unlocks |
| `TransferProgressTest`: up and down; a file; a multipart body; a re-sent body starting at 0; a listener that throws; Logging at `BODY_AND_HEADERS`, and `toReplayable` on a counting body, which report nothing before the transfer | Logging previews the counting wrapper; the count lives on the body |
| `VmErrorInCallbackTest`: #602's test, with an uncaught-exception handler reset between rows, for S8's sites, `sendAsync` completed by another thread before it returned included | One of them goes back to rethrowing |
| #618's row, for `server.address` and `server.port`, and one for each other guard that is kept | `isSafeServerHost` is removed; each other guard is removed |

An allocation scenario that installs neither new plugin may move by the 16 to 24 bytes the prototype measured, except
`tracing`, whose tracer CD-30 replaces.

### S9 — Transports (CD-33)

**Finishes:** #478, #482, #500, #501, #502, #503, #504. Not labelled: #274.

1. OkHttp: `RetryAfterMask`, unfolding with its trim, the media type read after it, `identity`.
2. JDK: the `:status` skip, `decodeFieldValue`, `DELETE()` and the reflective `HEAD()`, `PUBLICATION`, the bounded
   copy, the non-retryable length mismatch, checked before the pipe ends, and the marker for what a request body
   throws. Both adapters wrap an `IOException` of a streamed body, as retryable as CD-33's table and its cause chain
   make it. Name the origin alone in the refusals of both `RequestAdapter`s (CD-11).
3. Run the whole JDK suite on JDK 21 as well. Add the TLS and HTTP/2 rows.
4. Write #502's three passages as CD-33 leaves them: a length mismatch is a `NetworkException` on both paths. Correct
   the KDoc on `DELETE`, the two sentences on normalised URLs, and add the client's own re-sends.
5. Give `HttpTransportContract` the MUSTs CD-34 lists.
6. Reverse the tests that hold the old rule: `JdkHttpTransportTest` says in two places that a length mismatch is no
   transport failure, and in two that a body's own exception is one.
   `eagerBodyWriteFailurePropagatesUnchangedBeforeDispatch` expects a copied body's `IOException` as thrown: it becomes
   a `NetworkException` with that cause, and its other case stays. `knownLengthBodyThatWritesTooFewBytesFailsTheSend`
   expects the JDK's own length check.

| Test | Must fail when |
|---|---|
| `HttpTransportContract`, raw socket: `C3 A9` in a value; `Location: /là` and a `Link` to it, followed; a folded line, with and without a URL, and one folded straight after the colon; a folded `Content-Type`, whose charset the body uses; whitespace runs counted as one space | The JDK adapter's decoding, or OkHttp's unfolding or its trim, is removed; the unfolding adds a space after the colon |
| `HttpTransportContract`: a replayable body whose `writeTo` throws `IllegalStateException`, and one that throws `IOException`, at 10 and 70,000 bytes, blocking and async; one that writes 100,000 bytes and then fails with a `ConnectException`, or with a nested send's refusal, which may have reached the server; one that fails with an `IOException` over a final `NetworkException`, sent once (M64) | The marker is not looked for; the body adapter passes an `IOException` on unwrapped, or wraps it as always retryable |
| `HttpTransportContract`, one row for each MUST CD-34 adds, `TRANSPORT-5` (two calls at once, a bound each) and `20` (a refused connection, not reached) among them | Run against a small faulty transport per row, kept in the kit's own tests: one bound shared by all calls, a raw exception let through, and so on |
| Each transport's own test: a lone `0xE9` (`é` from the JDK client on 11 and 21, U+FFFD from OkHttp); over HTTP/2, `:status` is no header; `Content-Length` for each method without a body, on 11 and 21 | The low-byte step is removed; the `:status` skip is removed; `DELETE` goes back to `noBody()` |
| M6, for a managed and a caller-supplied client whose own interceptors record what they see | One of the two interceptors is removed; the masking one is appended instead of placed first |
| A body declaring 10 bytes that writes 4 MiB: no request and no retry from the JDK transport, which copies it first, **and at most one slice taken from the body**; one that declares 100 KiB and writes 50,000 or 150,000: one request, no retry | The copy takes the whole chunk, tried by handing `CopySink` a 4 MiB buffer directly; the mismatch is retryable; the overrun check in `BodyOutputStream.finish()` is removed (#500) |

### S10 — Join (CD-34, CD-35, the documents)

**Finishes:** #224, #455, #508, #605, #622, and the issues whose parts lie in several slices: #212 (S8, S9), #355 and
#404 (S2, S5, S7), #449 (S3, S9), #602 (S5, S7, S8). Not labelled: #457, #547.

1. Diff the parallel slices at the files of §2's table. Add the gzip row to `HttpTransportContract`, and the rows for
   S5's and S7's sites to `VmErrorInCallbackTest`, and Digest to `BuiltInPluginContractTests`.
2. Add `verifyKotlinConventions` (CD-35), with ASM pinned literally in `build-logic`, which stays free of the version
   catalog. Prove both rules with planted violations, then mark the members it finds in one commit. It comes last, so
   the parallel slices do not all edit the same signatures.
3. Publish the kit: apply the convention plugin and leave `apiValidation`'s ignored list. Add `sdk-bom`, and the edits
   to build and release text CD-34 names. Write `docs/support-matrix.md` from §5's table, each page read again; one
   nobody could check says `unverified`. The README's version table goes in favour of it.
4. Extend `sdk-example` with Basic, Digest and client credentials. Add cookies and caching to what the OkHttp builder's
   KDoc sends to a caller-supplied client (#224).
5. Apply design §8 to `docs/product-spec.md`: the requirement, its Appendix C row and its Appendix B line together,
   then Appendix D for what is retired. A row that starts with `…` changes one clause and keeps the rest. Then search
   the spec for each deleted name below: section introductions, Appendix A and the glossary repeat the old rules
   without an id. The search misses the prose that states an old rule without a deleted name; at `a3e09f0` that is on
   lines 17, 21, 23, 29, 162, 485, 495, 514, 557 to 559, 568, 821, 866, 983, 1108, 1136, 1148, 1150, 1172 and 1174 of
   the spec. Four more need one clause changed: `IO-30` cites `IO-31` to `IO-36` for rules that go, `BODY-25` lists the
   error preview, `HTTP-44` memoizes the converted failure, and the check of `XCUT-18` with a tab means one inside the
   name.
6. Rewrite the prose that describes what changed. The command below lists it: `docs/architecture.md`, `docs/http.md`,
   `docs/io.md`, `docs/pipelines.md`, `docs/http-body-logging-and-concurrency.md`, `docs/codegen/`,
   `docs/implementation-plan.md` (its retry section describes the deleted `RetryRecovery`), `README.md`, `CLAUDE.md`
   (commands, module table, package list, `noSlf4jTest`, `ServiceLoader`) and the files of `.claude/skills/` it prints.
   Add `docs/release-automation.md`, which lists the published modules. By hand, as no name leads there: the README's
   quick start drops Okio and gains `Decompression`; its SLF4J sentence says 2.0 and why (CD-2); its caveats on
   `LeakDetector` and the spec's §15.10 note are #485's; and `docs/codegen/` gains a paragraph saying that generated
   models tie an SDK to one codec (#456), and loses `successOnly`. The README also calls the models data classes (line
   160), counts five slots (161 and 584 to 589), says Digest is unsupported (163) and names Jackson 2.18 (180).
7. Regenerate every dump and read the whole diff against design §9. A type in one and not in the other is a defect.

```bash
git grep -niE 'ChallengeHandler|AuthorizationHeader\(|CloseablePages|PagedIterable|PageResult|PageWalker|PageFetcher|PaginationOptions|byPage|SseStream|ServerSentEventListener|readServerSentEvents|mapEvents|toFlux|HttpExceptionFactory|peekBody|deserialize|jsonHandler|jsonSuccessHandler|Serializer\b|rawClass|canonicalProvider|ServiceLoader|ServiceProvider|readUtf8Line|\.slice\(|\.emit\(|isSlf4jAvailable|compile-?only|noSlf4jTest|Span\.NOOP|test-?fixtures|SOCKS|http\.response\.exception|RetryRecovery|RequestRebuilder|splice|successOnly|DigestAlgorithm|auto-?discover|response\.body\?\.|toReplayable\(\)|mark/reset|OperationParams|NetworkException|DeadlineExceededException|\.items\(\)|it\.body\?\.|toRequest\(|RequestBody\.create\(' \
  -- '*.md' '*.kt' '*.java' '*.kts' '*.pro' ':!docs/superpowers' ':!AUDIT.md' ':!docs/*deep-dive.md' ':!docs/refs-comparison.md'
```

## 4. Finish

| Check | Command or act |
|---|---|
| Everything builds, cold | `./gradlew clean build`, with `r8Run` and `verifyAllocations` |
| No deleted name survives | Read each line S10's command still prints; for the last six names it prints the new use as well as the old. No `catch` of `NetworkException` or `DeadlineExceededException` stands around a send: Kotlin compiles one without a warning. What may stay is a name of Jackson's or of a third party, an unrelated service file, and spec Appendix D |
| Nothing calls a closed issue open | For each issue closed, `git grep -n '#<number>'` over the head, and read each hit: comments, KDoc, `README.md`, `docs/` and the skills cite several as pending |
| Each closing issue is met | Read it whole again, comments included. Run its reproduction on `a3e09f0` and on the head, and quote both in the Test plan |
| The skills still tell the truth | Follow each path and symbol a skill cites (`java-sdk-curating-skills`, Upkeep) |
| The branch is reviewed as it will merge | `java-sdk-reviewing-prs` over the whole diff before the push, and again as soon as the pull request opens, until a round finds no `issue:` and no `nit:` |

**The pull request.** Title: `feat!: resolve the open sdk-core issues` (39 characters, before the number). The body has
Summary, Breaking (design §9, its list of changes without a signature in full) and Test plan, one `Closes #N` line per
**Closes** row of the design's Appendix B and per issue marked "not labelled" above, and a paragraph naming the
one-pull-request departure. The **Already**, **Comment** and **Declined** rows are closed by hand after the merge, each
with the comment its row describes. Set the squash body at merge time.

## 5. What was tried, and what stays unknown

The parts most likely to surprise a builder were built first, in throwaway trees that are deleted; nothing of them is on
the branch.

- **The engine and I/O tree** held CD-3, CD-9, CD-27 to CD-29, CD-31 and Digest together (M29). Each review round
  rebuilt it with what the round changed, and drove it by a probe for each finding, most with a control that fails
  without the fix (M38 to M57, M61 to M63). `sdk-core`'s suite, both transports', the three async adapters', Lincheck
  and the allocation gate ran on it after the second round (M51); after the last, the pipeline, client and pagination
  tests, which fail in the same places with and without its changes.
- **Two more trees,** each built by a reviewer from the design's words alone. One held the non-null `Response.body`,
  `TypeRef`, the body factories, ordered `QueryParams`, the plain model classes and `ClientCredentialsGrant`. The other
  held `HttpSyntax` with `MediaType` and the challenge parser on it, the URL check, the closing members that declare
  nothing, the operation assembler, `Serde` with the Jackson module, `EventStream` with both adapters, and the JDK
  transport's rows, on JDK 11 and 21. The tests they broke are the ones the slices list.
- Programs of their own checked the fixture move, the BOM and the consumer check, `PageWalk` under the asynchronous
  trampoline, CD-28's sites, and Jackson's encoding on both versions.

- **S3 was then built whole** in a clean checkout, by a reviewer who followed this plan step by step (M66). It is the
  one slice that has seen ktlint, detekt, the dumps and R8. What the design gained while it was being built, the
  engine's own form of `classify` and M61's rows, ran in the engine tree instead.

**Not run anywhere, though no question in them is open:** the contract's new MUST tests, the `RateLimitWait` event,
`defaultLifetime`, the first-id rule of `lastEventId`, the message rule of CD-11, and the trees merged into one. ktlint
and detekt saw no slice but S3. The slices' tests prove them.

**End of support, as read on 2026-12-30**, for S10's matrix:

| Line | Supported until | Page |
|---|---|---|
| Java 8, 11, 21 (Temurin) | At least Dec 2032, Jan 2032, Sep 2031 | adoptium.net/support |
| Kotlin 2.4 standard library | 2027-12-03 | kotlinlang.org/docs/releases.html |
| Jackson 2.21 (2.18) | At least the end of Jan 2028 (the end of Dec 2026) | github.com/FasterXML/jackson/wiki/Jackson-Releases |
| JUnit 5.14 | Supported, no date given; older 5.x is not | `SECURITY.md` of junit-team/junit-framework |
| SLF4J 2.0 | The current line, no date given | slf4j.org/download.html |
| Netty 4.2 | The line users of 4.1 are sent to, no date given; 4.1 ends 2027-07-01 | netty.io/news, 2026-09-09 |
| OkHttp 5, Okio 3, Reactor 3.8, kotlinx.coroutines 1.11 | `unverified` | Reactor's dates are at projectreactor.io/support, not yet read; OkHttp publishes no policy |
