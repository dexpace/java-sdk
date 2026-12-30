# sdk-core open issues — implementation plan for one pull request

**Date:** 2026-12-30 · **Base:** `a3e09f0` · **Status:** ready to build · **Implements:**
`docs/superpowers/specs/2026-12-30-sdk-core-issues-design.md` (the *design*; `CD-n`, `M1` to `M37` and `§n` are its)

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
| #602's six sites | S5 `AsyncPaginator.kt`, S7 `BearerTokenCache.kt`, S8 the other four | — |
| `HttpSyntax`, `Immutables`, `HeaderRedactor`, `Request.kt`, reading a header's octets as UTF-8 | S2 | call them |
| `Response.withBody`, `ResponseExtensions.kt` | S4 | S8 calls `withBody` from its own `StreamedResponseBody` |
| `RequestOptions.kt` | S5 | — |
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

and edits each hit in the same slice: the adapters, `HttpTransportContract`, `ExampleApp`, `ShrinkSurvivalApp`,
`PipelineAllocationBenchmark`, and the keep rules under `META-INF/proguard`, which name `Serializer`, `Deserializer`
and `OkioIoServiceProvider`.

**Every slice:**

1. Writes the failing test for each issue it closes first, using the issue's own input, and keeps the output it failed
   with for the Test plan.
2. Plants the defects its table lists, sees each go red, and removes them. A defect that leaves every test green means
   the test is missing, not that the plan was wrong to ask.
3. Deletes what it replaces in the same commit, and leaves no deprecated alias.
4. Passes `./gradlew build`, and runs `apiDump` only for changes the design names. The build includes the allocation
   gate, which fails in both directions: a scenario that becomes cheaper than its baseline by more than the margin needs
   the baseline's own update procedure, with the reason.
5. Gets a review of its own diff by `java-sdk-reviewing-prs` before the next slice builds on it.

Commit subjects follow `CLAUDE.md`: Conventional Commits, at most 72 characters, `!` when the commit breaks a caller.

## 3. Slices

An issue is listed where its last part lands, so no slice claims an issue that another still has to finish.

### S1 — Foundations (CD-2, CD-3, CD-4, part of CD-34)

**Finishes:** #232, #306, #307, #310, #311, #348, #421, #453, #474. Not labelled: #233, #273, #433, #473.

1. Move `sdk-core/src/testFixtures` into `sdk-plugin-testing/src/main`, package unchanged: 84 visibilities, a few return
   types, the two members CD-34 names opened, and `FakeHttpTransport`'s one detekt finding. `LegacyAsyncTransport` goes
   to `sdk-core`'s `legacyFixtures` source set, with the compiler option `compileTestFixturesKotlin` has today.
   `sdk-core` drops `java-test-fixtures`. Every module's tests use the kit. The listener's services file moves to the
   test resources of the four modules CD-34 names. This comes first, so later slices edit fixtures where they will stay.
2. Declare `api(libs.slf4j.api)` in `sdk-core`, drop the root `compileOnly`, and delete the absence support CD-2 lists.
3. Declare each public dependency as `api(…)` (CD-34), adding `jackson-databind` to the version catalog, and add
   `sdk-consumer-test`.
4. Take `IoProviderContract` out of M20's five files as CD-3 divides them. Add an over-length write, which fails on
   Okio (M30); fix `OkioBuffer.write` and `OkioBufferedSink.write`, and see Okio pass.
5. Write `JdkIoProvider`, `SegmentBuffer` and the two buffered adapters until they pass it too.
6. Replace `Io`'s state (CD-3). Delete discovery, `OkioIoServiceProvider`, its services file and its keep rule. In
   `IoTest`, ten tests go with it: three on `selectProvider`, three on `loaderSearchOrder`, two on `ServiceLoader`, the
   one on `loadCandidates`, and the one that installs Okio after its shim was resolved. The one that expects a warning
   is rewritten for the new event. The one that installs the instance already handed out keeps expecting none.
7. Delete the members CD-4 names and merge the chunk constants.
8. In every test outside `sdk-io-okio3`, remove the provider installs and write `Io.provider` where `OkioIoProvider` is
   named; drop `sdk-core`'s test dependency on that module. Besides the discovery tests, one `sdk-core` test noticed a
   different provider (M19).
9. In `gradle/libs.versions.toml`, raise `jackson` to 2.21.10, `junit-jupiter` to 5.14.4 and `junit-platform` to
   1.14.4, or a later patch of each (CD-34), in a commit of its own. No source changes.

| Test | Must fail when |
|---|---|
| `IoProviderContract`, both providers | `SegmentBuffer.write` moves a segment without reducing `source.size`; a peek reads its parent's cursor; a write after `close` throws `IllegalStateException`; a `Source` returning 0 is read again; an over-length write moves what there is |
| `IoStateInterleavingTest` (Lincheck). `sdk-core/build.gradle.kts` names such tests twice: excluded from `test`, where Kover breaks them, and included in `interleavingTest` | `provider` returns the built-in one without moving to `DefaultInUse` |
| `sdk-consumer-test` | One module's `api(…)` goes back to `implementation(…)` |
| A check in the kit that its main resources hold no `META-INF/services` entry | The listener's file is back there |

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
   `RequestTest` rows as CD-8 says. **None is deleted without its replacement**: most hold that a secret never reaches a
   malformed authority.
6. Read a redirect target and a `Link` target back as UTF-8 (CD-33), at `RedirectStage.resolveTarget` and in
   `LinkHeaderPaginationStrategy`. This may land before S9's octet mapping: a value OkHttp has already decoded spells
   no UTF-8 and is left alone.
7. Write `CollectionAccessorsTest`. It parses `sdk-core.api` for methods returning `java/util/List`, `Set`, `Map` or
   `Collection` and fails for one that is not in its table. Later slices keep the table current.

| Test | Must fail when |
|---|---|
| `CollectionAccessorsTest` | `Headers.values` returns the stored `ArrayList`; a row is deleted |
| `ModelToStringTest`, with a planted secret in a header, the userinfo and a query value | `Headers.toString` prints an unlisted name's value |
| `QueryParamsTest` | Pairs are grouped by name |
| `HeadersTest`, `MediaTypeTest`: equality by value, the lenient flag ignored | The lenient flag is lost by `addAll` or by the copy constructor; equality falls back to identity |
| `RedirectTest`: `/café`, `/Été?q=é` and the host `bücher.example` as raw UTF-8 octets; a lone `0xE9` | The octets are percent-encoded instead of read as UTF-8 |
| `RequestTest`: each `url` overload; the refusal quotes no secret | One overload skips the check |
| `OutboundSecretFilterTest`, its assertions unchanged, its malformed inputs set through `rewrittenUrl` | The filter rebuilds with `url` in place of `rewrittenUrl` |

### S3 — Errors (CD-9 to CD-11, `classify` from CD-33, the helper of CD-28)

**Finishes:** #250, #255, #470.

1. Move the three SPI types to `client`, with `NetworkException`'s two new parameters, which `rebuildFailure` copies.
   Add `internal/Fatal.kt`, and `Call.reachedServer` with its one writer.
2. Add `errors/` and `ErrorResponse` (without `decodeBodyOrNull`, which S4 adds). Replace `HttpExceptionFactory`.
3. Add `WireFailures.kt`. Convert at the entries CD-9 lists, and at the exits that exist now: `send` and `sendAsync` on
   the pipeline and the two side senders, the handler overloads, `ParsedResponse.value` and `throwOnError`. S4 adds
   `decode`, S5 the page walks, S6 the event stream; until then a failed read inside a page or event loop stays an
   `IOException`. Give `asTransport()` its internal entry.
4. Apply the classification table of CD-33 in `TransportFailures.classify`, walking the whole cause chain for a
   certificate failure.
5. Update the existing tests. In `sdk-core`, 98 tests in 23 classes assert the old type (M17). Each moves to the new
   type and keeps its other assertions; the one that reads suppressed errors reads them from the `cause`.

| Test | Must fail when |
|---|---|
| `ErrorBoundaryTest`, exits: a transport that fails, times out, is cancelled and is interrupted, blocking and async, gives the three types; `asTransport()` gives `IOException`, with `Call.NONE` too | One `toSdkException` is removed; `asTransport()` calls the public `sendAsync` |
| `ErrorBoundaryTest`, entries: one row per member CD-9 lists, and one per stage that fails later, blocking and async: user code whose nested send fails on the network → Retry sends again | `callUserCode` is removed at a hook, the interceptor, `execute` or `authenticate`; the conversion is removed in `mapStageThrowable` |
| `BearerSharedFetchTest`: a second waiter fetches again after the fetch it shared failed on its runner's deadline | `callUserCode` is removed at `getToken`. The entries test stays green there (M17), so if this one does too, write the row that does not |
| `ReachedServerTest`: a POST whose first attempt times out reading, gets a 503 or gets a 303, and whose last is refused; the same inside a nested pipeline; two refusals; a refusal after a side request that succeeded | The flag is read from the last `NetworkException` alone; a side call marks its parent |
| `BearerSharedFetchTest`: a certificate failure shared by two calls ends both after one attempt | `rebuildFailure` drops the flags |
| `HttpExceptionTest`: every code from 400 to 599 | `ServiceUnavailableException` extends `HttpException` directly |
| `ErrorResponseTest`: M3; a body over the cap; with `HttpErrorMapping`, a call cancelled while the error body is read, over a stream that fails with a plain `IOException` | The read failure replaces the 404; the cancelled call ends as a 404 |
| `TransportFailuresTest`: M23's four chains, one of them the JDK 21 shape | Only the direct cause is looked at |

### S4 — Serde, bodies and the Jackson module (CD-12 to CD-16, CD-36)

**Finishes:** #240, #261, #299, #340, #344, #350, #426, #450, #451, #452, #456, #489, #490, #491, #492, #493, #494. Not
labelled: #431.

1. Rewrite `TypeRef` (CD-13), then `Serde` with `JacksonSerde`, and `SerdeContract` in the kit.
2. Rewrite `RequestBody`'s factories and `toReplayable`, then `MultipartBody` and `FileRequestBody`. Drop
   `ObservedRequestBody`'s override, and have its three tests on the wrapped copy assert the captured bytes.
3. Make `Response.body` non-null, with `EMPTY`, `isReplayable` and `Response.withBody`. `EMPTY`'s class stays private to
   `ResponseBody`: two threads that could initialise a class and its subclass separately can deadlock.
4. Add `Response.decode`, `ResponseHandler.decoding` and `ErrorResponse.decodeBodyOrNull`, with their row in
   `ErrorBoundaryTest`. Delete `JsonResponseHandlers.kt`.
5. Do the Jackson items of CD-36.

| Test | Must fail when |
|---|---|
| `RequestBodyTest`: M1; `héllo` in ISO-8859-1; `€` in ISO-8859-1; a cap passed at once and part-way | The charset is fixed to UTF-8; the cap is checked only after buffering |
| `ResponseBodyTest`: two concurrent empty responses, one aborted | `EMPTY` stores the abort handle |
| `ResponseDecodeTest`: 204 with an empty body, 404 with JSON, 304, a body that dies half-way, a chunked body | Emptiness is read from `contentLength()` |
| `TypeRefTest`: M12; a captured and a built `List<Pet>` decode the same JSON to equal values; `of(List.class)` fails | The superclass check is removed |
| `SerdeContract`: M8's round trip; a stream that fails inside a list (M24) | `encode` uses `writeValueAsBytes(value)`; the unwrapping of `JsonMappingException` is removed |

### S5 — Operations and pagination (CD-17 to CD-21)

**Finishes:** #267, #315, #319, #321, #332, #408, #409, #413, #417, #461, #462, #466, #603.

1. Rewrite `OperationRequest`, its assembler and the three `Operations` helpers; rename `RequestOptions.merge` to the
   public `mergedWith`.
2. Write `Page`, `PaginationStrategy` and `PageWalk`; port `Paginator`, then `AsyncPaginator`, onto `PageWalk`. Put
   `reportFatal` at the walk's site of #602, the completion lambda of `step()`.
3. Rewrite the three strategies on `withQueryParameter`, in the new `RequestExtensions.kt`, and `HttpSyntax`. Delete
   what CD-18 lists. Move the two `maxPages` tests CD-20 names to a cursor that advances.

| Test | Must fail when |
|---|---|
| `OperationRequestTest`: the path cases of #267; an empty value; a security requirement reaching the `Auth` slot, by `send` and by both `sendAsync` forms | The dot check looks at each value instead of the assembled path (`{a}{b}` with two dots) |
| `PaginatorTest`: M10 with and without items; `maxPages`; `pagesFrom` a foreign saved request; a typed envelope; a loop left early holds no connection; a send and a body that fail give a `TransportException` | The repeat check is removed; `pagesFrom` skips the origin rule |
| `AsyncPaginatorTest`: the same walks; #603's test; 10,000 pages that complete at once | The trampoline recurses |
| A Java test that catches `SdkException` around a page loop | — (it compiles) |

### S6 — Events and the async adapters (CD-22)

**Finishes:** #305, #309, #336, #422, #423, #465, #485, #620.

1. Write `EventStream` by moving `SseStream`'s state machine as it is, then the mapper and `IncompleteEvent`.
2. Port the Reactor and coroutines adapters. Delete what CD-22 lists.
3. For #485: the `LeakDetector` KDoc says why its live set has no cap, and the two KDoc passages that release a body by
   closing its source are gone with their functions. S10 writes the README caveats and the §15.10 note.

| Test | Must fail when |
|---|---|
| `EventStreamTest`: #305's input under both options; a 404 JSON body; a CR split across chunks; close from another thread; `lastEventId` after a mapper skipped the event, after a loop stopped at the first of three events in one chunk, after an event the end of input cut off, and after an empty `id`; a body that fails gives a `TransportException` | The null check moves outside the releasing scope; `lastEventId` follows what was parsed; a cut-off event moves it |
| A Java mapper compiled with `-Xlint:unchecked -Werror`, in a loop that catches `SdkException` | `skip()` returns `Result<Nothing>` |

### S7 — Authentication and the proxy model (CD-23 to CD-26)

**Finishes:** #159, #215, #251, #286, #287, #288, #289, #290, #351, #352, #354, #357, #358, #359, #363, #428, #463,
#464,
#516. Not labelled: #278.

1. Move `AuthChallengeParser` onto `HttpSyntax` and fix it; add the generator and `HeaderGrammarTest`.
2. Write `DigestChallenge`, `DigestSessions` and `HttpDigestAuthenticator`, porting the RFC 7616 §3.9 vectors from
   `DigestChallengeHandlerTest`. Delete the family CD-23 lists. Add the class to `SecurityWireSuiteTest`'s list of
   authenticators, which fails until then.
3. Write `ClientCredentialsGrant`.
4. Delete `ProxyOptions.Type` and `challengeHandler`, there and in both `applyProxy`s. #609's tests name neither, so
   they stay as they are.
5. Put `reportFatal` at `BearerTokenCache`'s site of #602.

| Test | Must fail when |
|---|---|
| `HttpDigestAuthenticatorTest`, against a server that checks the response hash, the count and the client nonce: 401 then 200; the second call sends up front; 64 concurrent calls; two long-lived nonces in turn; a wrong password, with one nonce and with a fresh nonce per 401: one try in either case; another realm on the same origin; a one-shot body on the second call; each unusable challenge | Counts are keyed by origin alone; `-sess` draws a new client nonce per request; the guard compares nonces instead of realms |
| Through both real transports: M33's URLs, the target received equal to the `uri` signed | The raw path is signed |
| `ClientCredentialsGrantTest`: the form sent, with and without scopes; `token_type: bearer`; both client authentications; an untrusted token origin fails and names `addTrustedOrigin`; a 400; a missing `expires_in` | Client id and secret are not form-encoded before Base64 (`a:b%`) |
| `HeaderGrammarTest`, seeded | Empty list elements end a challenge |

### S8 — Engine, plugins and instrumentation (CD-27 to CD-32)

**Finishes:** #216, #217, #322, #333, #362, #367, #368, #369, #372, #373, #419, #427, #429, #486, #604, #618, #619,
#621.

1. Give each fork its deadline (CD-27), then put `reportFatal` at the sites of #602 CD-28 names in `Sender.kt` and
   `Suspensions.kt`, and have the four tests it names read the error from the thread's handler.
2. Replace the five slot fields with one map (CD-29), changing no behaviour and no test but `InstallScopeTest`'s five
   `null` rows. Commit it alone. Then add the two slots, and both plugins to `builtInPluginClasses`.
3. Add `RateLimit`, `Decompression` and progress.
4. Apply CD-30's rows, one commit each.

| Test | Must fail when |
|---|---|
| `ForkDeadlineTest`, blocking and async: M5; an `ATTEMPT` interceptor's fork ends with its attempt; an `ATTEMPT` hook's fork that waits in short steps, and one a busy executor starts only during attempt 2, both end at attempt 1's deadline; an unstarted `CALL` fork awaited inside an attempt ends at that attempt's deadline; a side call sent from a `CALL` fork | A fork reads the running attempt's deadline; a fork reads its deadline when it starts running, not when created; an inline claim ignores the waiting thread's deadline |
| `RateLimitTest`, on a manual clock, with and without Retry: steady pace, burst, refusal by `maxWait` and by the call's timeout, a deadline already past, which is a `CallTimeoutException`, cancellation, retries drawing permits, side requests drawing none, 32 threads on one instance; async with a scheduler holds no thread | The compare-and-set becomes a plain set; the attempt deadline runs during the wait; `SidePipeline` keeps the slot |
| `DecompressionTest`: gzip, `deflate` raw and with zlib, `gzip, gzip`, `br, gzip`, two gzip members read a byte at a time, a truncated body, a HEAD, a 204, a caller-set `Accept-Encoding`, a 5 MiB body read lazily, and 300 closes racing a read | Decoding ignores who asked for it; the stream opens eagerly; `available()` is passed through; `close()` ends the inflater without the lock |
| `VmErrorInCallbackTest`: #602's test, with an uncaught-exception handler reset between rows, for S8's four sites | One of them goes back to rethrowing |
| #618's row | `isSafeServerHost` is removed |

The allocation scenarios that install neither new plugin must not move, except `tracing`, whose tracer CD-30 replaces.

### S9 — Transports (CD-33)

**Finishes:** #478, #482, #500, #501, #502, #503, #504. Not labelled: #274.

1. OkHttp: `RetryAfterMask`, unfolding, the media type read after it, the octet mapping, `identity`.
2. JDK: the `:status` skip, the JDK 11 mask, `PUBLICATION`, the bounded copy, the non-retryable length mismatch.
3. Run the whole JDK suite on JDK 21 as well. Add the TLS and HTTP/2 rows.
4. Write #502's three passages as CD-33 leaves them: a length mismatch is a `NetworkException` on both paths.

| Test | Must fail when |
|---|---|
| `HttpTransportContract`, raw socket: `C3 A9`; a folded line, with and without a URL, whitespace runs counted as one space | Either adapter's mapping is removed; the unfolding adds a space after the colon |
| Each transport's own test: a lone `0xE9` (`é` from the JDK client on 11 and 21, `ï¿½` from OkHttp) | The JDK 11 mask is removed |
| M6, for a managed and a caller-supplied client whose own interceptors record what they see | One of the two interceptors is removed; the masking one is appended instead of placed first |
| A body declaring 10 bytes that writes 4 MiB, and one that declares 100 KiB and writes less: one request, no retry | The copy takes the whole chunk; the mismatch is retryable |

### S10 — Join (CD-34, CD-35, the documents)

**Finishes:** #224, #455, #508, #605, #622, and the issues whose parts lie in several slices: #212 (S8, S9), #355 and
#404 (S2, S5, S7), #449 (S3, S9), #602 (S5, S7, S8). Not labelled: #457, #547.

1. Diff the parallel slices at the files of §2's table. Add the gzip row to `HttpTransportContract`, and the rows for
   S5's and S7's sites to `VmErrorInCallbackTest`.
2. Add `verifyKotlinConventions` (CD-35), with ASM pinned literally in `build-logic`, which stays free of the version
   catalog. Prove both rules with planted violations, then mark the members it finds in one commit. It comes last, so
   the parallel slices do not all edit the same signatures.
3. Publish the kit: apply the convention plugin and leave `apiValidation`'s ignored list. Add `sdk-bom`, and the edits
   to build and release text CD-34 names. Write `docs/support-matrix.md` from §5's table, each page read again; one
   nobody could check says `unverified`.
4. Extend `sdk-example` with Basic, Digest and client credentials. Add cookies and caching to what the OkHttp builder's
   KDoc sends to a caller-supplied client (#224).
5. Apply design §8 to `docs/product-spec.md`: the requirement, its Appendix C row and its Appendix B line together,
   then Appendix D for what is retired. Then search the spec for each deleted name below: section introductions,
   Appendix A and the glossary repeat the old rules without an id.
6. Rewrite the prose that describes what changed. The command below lists it: `docs/architecture.md`, `docs/http.md`,
   `docs/io.md`, `docs/pipelines.md`, `docs/http-body-logging-and-concurrency.md`, `docs/codegen/`,
   `docs/implementation-plan.md` (its retry section describes the deleted `RetryRecovery`), `README.md`, `CLAUDE.md`
   (commands, module table, package list, `noSlf4jTest`, `ServiceLoader`) and the files of `.claude/skills/` it prints.
   Add `docs/release-automation.md`, which lists the published modules.
7. Regenerate every dump and read the whole diff against design §9. A type in one and not in the other is a defect.

```bash
git grep -niE 'ChallengeHandler|AuthorizationHeader\(|CloseablePages|PagedIterable|PageResult|PageWalker|PageFetcher|PaginationOptions|byPage|SseStream|ServerSentEventListener|readServerSentEvents|mapEvents|toFlux|HttpExceptionFactory|peekBody|deserialize|jsonHandler|jsonSuccessHandler|Serializer\b|rawClass|canonicalProvider|ServiceLoader|ServiceProvider|readUtf8Line|\.slice\(|\.emit\(|isSlf4jAvailable|compile-?only|noSlf4jTest|Span\.NOOP|test-?fixtures|SOCKS|http\.response\.exception|RetryRecovery' \
  -- '*.md' '*.kt' '*.java' '*.kts' '*.pro' ':!docs/superpowers' ':!AUDIT.md' ':!docs/*deep-dive.md' ':!docs/refs-comparison.md'
```

## 4. Finish

| Check | Command or act |
|---|---|
| Everything builds, cold | `./gradlew clean build`, with `r8Run` and `verifyAllocations` |
| No deleted name survives | Read each line S10's command still prints. What may stay is a name of Jackson's or of a third party, an unrelated service file, and spec Appendix D |
| Nothing calls a closed issue open | For each issue closed, `git grep -n '#<number>'` over the head, and read each hit: comments, KDoc, `README.md`, `docs/` and the skills cite several as pending |
| Each closing issue is met | Read it whole again, comments included. Run its reproduction on `a3e09f0` and on the head, and quote both in the Test plan |
| The skills still tell the truth | Follow each path and symbol a skill cites (`java-sdk-curating-skills`, Upkeep) |
| The branch is reviewed as it will merge | `java-sdk-reviewing-prs` over the whole diff before the push, and again as soon as the pull request opens, until a round finds no `issue:` and no `nit:` |

**The pull request.** Title: `feat!: resolve the open sdk-core issues` (39 characters, before the number). The body has
Summary, Breaking (design §9) and Test plan, one `Closes #N` line per **Closes** row of the design's Appendix B and per
issue marked "not labelled" above, and a paragraph naming the one-pull-request departure. The **Already**, **Comment**
and **Declined** rows are closed by hand after the merge, each with the comment its row describes. Set the squash body
at merge time.

## 5. What was tried, and what stays unknown

The parts most likely to surprise a builder were built first in throwaway trees: both directions of CD-9, CD-27, the
I/O provider, the fixture move, the BOM and the consumer check, the URL rule, the slot map with `RateLimit`,
`Decompression`, Digest, `PageWalk` under the asynchronous trampoline, the six sites of #602 and redirects from raw
octets. The last of these trees held CD-3, CD-9, CD-27 to CD-29, CD-31 and Digest together (M29). Their results are M16
to M37. They were deleted; nothing of them is on the branch.

Three readers who had not written the design then checked it against the code, the issues and the spec. What they found
is in the text. Each defect was first confirmed in the code or by a prototype; the requirement rows of design §8 were
read against the spec.

**Not run anywhere, though no question in them is open:** the model classes of S2, `Serde`, the body factories and the
non-null `Response.body` of S4, `EventStream` as one class, and `ClientCredentialsGrant`. Those of `Serde`, the
factories, the errors and `EventStream` were compiled as signatures only. Their slices' tests prove them.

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
