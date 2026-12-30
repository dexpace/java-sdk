# sdk-core open issues — implementation plan for one pull request

**Date:** 2026-12-30 · **Base:** `a3e09f0` · **Status:** ready to build · **Implements:**
`docs/superpowers/specs/2026-12-30-sdk-core-issues-design.md` (the *design*; `CD-n`, `M1` to `M27` and `§n` are its)

The design says what to build and why. This plan says in what order, who owns which file, how each slice is proved, and
when it is done. It repeats no API: a step names the decision to open. Where a builder finds a decision wrong on real
input, that part stops, the design is corrected, and the work goes on from the corrected text.

---

## 1. Before the first commit

| # | Do | Done when |
|---|---|---|
| P1 | Read `CLAUDE.md`, the design whole, and the skills `java-sdk-designing-code`, `java-sdk-changing-the-public-api`, `java-sdk-verifying-changes` and `java-sdk-shipping-prs` | — |
| P2 | Prepare the machine. In a cloud container Maven Central answers 429 to shared addresses; `.agents/setup.sh` holds the mirror this repository uses, and installs Python 3.14 for the skills' scripts | `./gradlew build` succeeds on the unmodified base. It did in such a container on 2026-12-30, the shrink guard and the allocation gate included, in 6 min 30 s |
| P3 | Search the tracker again: `gh api 'repos/dexpace/java-sdk/issues?state=open&labels=sdk-core&per_page=100&page=1'`, then page 2 | Each issue missing from the design's Appendix B is given a verdict there |
| P4 | Check for drift: `git diff --stat a3e09f0..origin/main -- 'sdk-*/src/main/**'`. Without the trailing `/**` the pattern matches no file, and an empty answer looks like no drift | Each design row resting on a changed file is checked again |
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
| `HttpSyntax`, `Immutables`, `HeaderRedactor`, `Request.kt` | S2 | S5 adds `withQueryParameter`, S8 `withProgress`, both in the new `RequestExtensions.kt`, which S4 creates |
| `Response.withBody`, `ResponseExtensions.kt` | S4 | S8 adds `Response.withProgress`, over its own `StreamedResponseBody` |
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

**Finishes:** #232, #306, #307, #310, #348, #421, #453, #474. Not labelled: #233, #273, #433, #473.

1. Move `sdk-core/src/testFixtures` into `sdk-plugin-testing/src/main`, package unchanged: 84 visibilities, a few return
   types, the two members CD-34 names opened, and `FakeHttpTransport`'s one detekt finding. `LegacyAsyncTransport` goes
   to `sdk-core`'s `legacyFixtures` source set, with the compiler option `compileTestFixturesKotlin` has today.
   `sdk-core` drops `java-test-fixtures`. Every module's tests use the kit. The listener's services file moves to the
   test resources of the four modules CD-34 names. This comes first, so later slices edit fixtures where they will stay.
2. Declare `api(libs.slf4j.api)` in `sdk-core`, drop the root `compileOnly`, and delete the absence support CD-2 lists.
3. Declare each public dependency as `api(…)` (CD-34), adding `jackson-databind` to the version catalog, and add
   `sdk-consumer-test`.
4. Turn the five test files of M20 into `IoProviderContract`, and see Okio pass it.
5. Write `JdkIoProvider`, `SegmentBuffer` and the two buffered adapters until they pass it too.
6. Replace `Io`'s state (CD-3). Delete discovery, `OkioIoServiceProvider`, its services file and its keep rule, with the
   six discovery tests of `IoTest`.
7. Delete the members CD-4 names and merge the chunk constants.
8. In every test outside `sdk-io-okio3`, remove the provider installs and write `Io.provider` where `OkioIoProvider` is
   named; drop `sdk-core`'s test dependency on that module. Besides the discovery tests, one `sdk-core` test noticed a
   different provider (M19).

| Test | Must fail when |
|---|---|
| `IoProviderContract`, both providers | `SegmentBuffer.write` moves a segment without reducing `source.size`; a peek reads its parent's cursor; a write after `close` throws `IllegalStateException`; a `Source` returning 0 is read again |
| `IoStateInterleavingTest` (Lincheck) | `provider` returns the built-in one without moving to `DefaultInUse` |
| `sdk-consumer-test` | One module's `api(…)` goes back to `implementation(…)` |
| A check in the kit that its main resources hold no `META-INF/services` entry | The listener's file is back there |

This is the largest mechanical slice, so commit steps 1, 2–3, 4–6 and 7–8 separately.

### S2 — Syntax, immutability and models (CD-5 to CD-8)

**Finishes:** #253, #256, #295, #296, #298, #300, #301, #303, #304, #342, #345, #349, #375, #506.

1. Add `HttpSyntax` with `HttpSyntaxTest`; move `MediaType` onto it. S5 and S7 move the parsers they own.
2. Add `immutableList` and `immutableMap`; use them at every site of M2 and in the three types that hand-write it.
3. Turn the four data classes into classes, and add the string forms. Add `HeaderRedactor`, and move `EventRedactor` and
   `LoggingStage` onto it.
4. Apply CD-8 row by row, one commit per issue, so a later bisect lands on one rule.
5. For the URL rule, add `rewrittenUrl` first, then the check. Twenty-four existing tests build a URL it refuses (M25).
   In `sdk-core` the 16 keep their assertions and build their input with `rewrittenUrl`. The 8 in the transports become
   `RequestTest` rows as CD-8 says. **None is deleted without its replacement**: most hold that a secret never reaches a
   malformed authority.
6. Write `CollectionAccessorsTest`. It parses `sdk-core.api` for methods returning `java/util/List`, `Set`, `Map` or
   `Collection` and fails for one that is not in its table. Later slices keep the table current.

| Test | Must fail when |
|---|---|
| `CollectionAccessorsTest` | `Headers.values` returns the stored `ArrayList`; a row is deleted |
| `ModelToStringTest`, with a planted secret in a header, the userinfo and a query value | `Headers.toString` prints an unlisted name's value |
| `QueryParamsTest` | Pairs are grouped by name |
| `HeadersTest` | The lenient flag is lost by `addAll` or by the copy constructor |
| `RequestTest`: each `url` overload; the refusal quotes no secret | One overload skips the check |
| `OutboundSecretFilterTest`, unchanged | The filter rebuilds with `url` in place of `rewrittenUrl` |

### S3 — Errors (CD-9 to CD-11, `classify` from CD-33, the helper of CD-28)

**Finishes:** #250, #255, #470.

1. Move the three SPI types to `client`, with `NetworkException`'s two new parameters. Add `internal/Fatal.kt`.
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
| `ErrorBoundaryTest`, entries: at each of the nine, user code whose nested send fails on the network → Retry sends again | `callUserCode` is removed at a hook, the interceptor, `execute` or `authenticate`; the conversion is removed in `mapStageThrowable` |
| `BearerSharedFetchTest`: a second waiter fetches again after the fetch it shared failed on its runner's deadline | `callUserCode` is removed at `getToken`. The entries test stays green there (M17), so if this one does too, write the row that does not |
| `HttpExceptionTest`: every code from 400 to 599 | `ServiceUnavailableException` extends `HttpException` directly |
| `ErrorResponseTest`: M3; a read cancelled part-way; a body over the cap | The read failure replaces the 404; a cancellation is kept as suppressed |
| `TransportFailuresTest`: M23's four chains, one of them the JDK 21 shape | Only the direct cause is looked at |

### S4 — Serde, bodies and the Jackson module (CD-12 to CD-16, CD-36)

**Finishes:** #240, #261, #299, #340, #344, #350, #426, #450, #451, #452, #456, #489, #490, #491, #492, #493, #494. Not
labelled: #431.

1. Rewrite `TypeRef` (CD-13), then `Serde` with `JacksonSerde`, and `SerdeContract` in the kit.
2. Rewrite `RequestBody`'s factories and `toReplayable`, then `MultipartBody` and `FileRequestBody`. Create
   `RequestExtensions.kt`.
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

1. Rewrite `OperationRequest`, its assembler and the `Operations` helper; make `RequestOptions.mergedWith` public.
2. Write `Page`, `PaginationStrategy` and `PageWalk`; port `Paginator`, then `AsyncPaginator`, onto `PageWalk`. Replace
   the walk's site of #602 with `reportFatal`.
3. Rewrite the three strategies on `withQueryParameter` and `HttpSyntax`. Delete what CD-18 lists.

| Test | Must fail when |
|---|---|
| `OperationRequestTest`: the path cases of #267; an empty value; a security requirement reaching the `Auth` slot | The dot check looks at each value instead of the assembled path (`{a}{b}` with two dots) |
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
| `EventStreamTest`: #305's input under both options; a 404 JSON body; a CR split across chunks; close from another thread; `lastEventId` after a mapper skipped the event; a body that fails gives a `TransportException` | The null check moves outside the releasing scope |
| A Java mapper compiled with `-Xlint:unchecked -Werror`, in a loop that catches `SdkException` | `skip()` returns `Result<Nothing>` |

### S7 — Authentication and the proxy model (CD-23 to CD-26)

**Finishes:** #159, #215, #251, #286, #287, #288, #289, #290, #351, #352, #354, #357, #358, #359, #363, #428, #463,
#464,
#516. Not labelled: #278.

1. Move `AuthChallengeParser` onto `HttpSyntax` and fix it; add the generator and `HeaderGrammarTest`.
2. Write `DigestChallenge`, `DigestSessions` and `HttpDigestAuthenticator`, porting the RFC 7616 §3.9 vectors from
   `DigestChallengeHandlerTest`. Delete the family CD-23 lists.
3. Write `ClientCredentialsGrant`.
4. Delete `ProxyOptions.Type` and `challengeHandler`, there and in both `applyProxy`s. #609's tests name neither, so
   they stay as they are.
5. Replace `BearerTokenCache`'s site of #602 with `reportFatal`.

| Test | Must fail when |
|---|---|
| `HttpDigestAuthenticatorTest`, against a server that checks the response hash, the count and the client nonce: 401 then 200; the second call sends up front; 64 concurrent calls; two nonces in turn; a wrong password; a one-shot body on the second call; each unusable challenge | Counts are keyed by origin alone; `-sess` draws a new client nonce per request; the replay guard is removed |
| `ClientCredentialsGrantTest`: both client authentications; an untrusted token origin fails and names `addTrustedOrigin`; a 400; a missing `expires_in` | Client id and secret are not form-encoded before Base64 (`a:b%`) |
| `HeaderGrammarTest`, seeded | Empty list elements end a challenge |

### S8 — Engine, plugins and instrumentation (CD-27 to CD-32)

**Finishes:** #216, #217, #322, #333, #362, #367, #368, #369, #372, #373, #419, #427, #429, #486, #604, #618, #619,
#621.

1. Give each fork its deadline (CD-27), then use `reportFatal` at the four sites of #602 in `Sender.kt`,
   `AsyncDriver.kt` and `Suspensions.kt`.
2. Replace the five slot fields with one map (CD-29), changing no behaviour and no test but `InstallScopeTest`'s five
   `null` rows. Commit it alone. Then add the two slots, and both plugins to `builtInPluginClasses`.
3. Add `RateLimit`, `Decompression` and progress.
4. Apply CD-30's rows, one commit each.

| Test | Must fail when |
|---|---|
| `ForkDeadlineTest`, blocking and async: M5; an `ATTEMPT` interceptor's fork ends with its attempt; an `ATTEMPT` hook's fork that waits in short steps, and one a busy executor starts only during attempt 2, both end at attempt 1's deadline; an unstarted `CALL` fork awaited inside an attempt ends at that attempt's deadline; a side call sent from a `CALL` fork | A fork reads the running attempt's deadline; a fork reads its deadline when it starts running, not when created; an inline claim ignores the waiting thread's deadline |
| `RateLimitTest`, on a manual clock, with and without Retry: steady pace, burst, refusal by `maxWait` and by the call's timeout, cancellation, retries drawing permits, side requests drawing none, 32 threads on one instance; async with a scheduler holds no thread | The compare-and-set becomes a plain set; the attempt deadline runs during the wait; `SidePipeline` keeps the slot |
| `DecompressionTest`: gzip, deflate, `gzip, gzip`, `br, gzip`, a HEAD, a 204, a caller-set `Accept-Encoding`, a 5 MiB body read lazily | Decoding ignores who asked for it; the stream opens eagerly |
| `VmErrorInCallbackTest`: #602's test, with an uncaught-exception handler, for S8's four sites | One of them goes back to `throw vm` |
| #618's row | `isSafeServerHost` is removed |

The allocation scenarios that install neither new plugin must not move, except `tracing`, whose tracer CD-30 replaces.

### S9 — Transports (CD-33)

**Finishes:** #478, #482, #500, #501, #502, #503, #504. Not labelled: #274.

1. OkHttp: `RetryAfterMask`, unfolding, the octet mapping, `identity`.
2. JDK: the `:status` skip, the JDK 11 mask, `PUBLICATION`, the bounded copy, the non-retryable length mismatch.
3. Run the whole JDK suite on JDK 21 as well. Add the TLS and HTTP/2 rows.
4. Write #502's three passages as CD-33 leaves them: a length mismatch is a `NetworkException` on both paths.

| Test | Must fail when |
|---|---|
| `HttpTransportContract`, raw socket: `C3 A9`; a folded line, with and without a URL, whitespace runs counted as one space | Either adapter's mapping is removed; the unfolding adds a space after the colon |
| Each transport's own test: a lone `0xE9` (`é` from the JDK client on 11 and 21, `ï¿½` from OkHttp) | The JDK 11 mask is removed |
| M6, for a managed and a caller-supplied client | One of the two interceptors is removed |
| A body declaring 10 bytes that writes 4 MiB, and one that declares 100 KiB and writes less: one request, no retry | The copy takes the whole chunk; the mismatch is retryable |

### S10 — Join (CD-34, CD-35, the documents)

**Finishes:** #224, #455, #508, #605, #622, and the issues whose parts lie in several slices: #212 (S8, S9), #355 and
#404 (S2, S5, S7), #449 (S3, S9), #602 (S5, S7, S8). Not labelled: #457, #547.

1. Diff the parallel slices at the files of §2's table. Add the gzip row to `HttpTransportContract`, and the rows for
   S5's and S7's sites to `VmErrorInCallbackTest`.
2. Add `verifyKotlinConventions` (CD-35), with ASM pinned literally in `build-logic`, which stays free of the version
   catalog. Prove both rules with planted violations, then mark the members it finds in one commit. It comes last, so
   the parallel slices do not all edit the same signatures.
3. Publish the kit: apply the convention plugin and leave `apiValidation`'s ignored list. Add `sdk-bom`,
   `docs/support-matrix.md` and the two passages on `sdk-instrumentation-otel` CD-34 names. A row's support date comes
   from its vendor's own page, with the page and the day it was read; one nobody could check says `unverified`.
4. Extend `sdk-example` with Basic, Digest and client credentials.
5. Apply design §8 to `docs/product-spec.md`: the requirement, its Appendix C row and its Appendix B line together, then
   Appendix D for what is retired.
6. Rewrite the prose that describes what changed. The command below lists it: `docs/architecture.md`, `docs/http.md`,
   `docs/io.md`, `docs/pipelines.md`, `docs/http-body-logging-and-concurrency.md`, `docs/codegen/`,
   `docs/implementation-plan.md` (its retry section describes the deleted `RetryRecovery`), `README.md`, `CLAUDE.md`
   (commands, module table, package list, `noSlf4jTest`, `ServiceLoader`) and the files of `.claude/skills/` it prints.
   Add `docs/release-automation.md`, which lists the published modules.
7. Regenerate every dump and read the whole diff against design §9. A type in one and not in the other is a defect.

```bash
git grep -nE 'ChallengeHandler|CloseablePages|PagedIterable|PageResult|PageWalker|SseStream|HttpExceptionFactory|jsonHandler|jsonSuccessHandler|canonicalProvider|ServiceLoader|OkioIoServiceProvider|isSlf4jAvailable|Span\.NOOP|noSlf4jTest|test-?[fF]ixtures|Serializer\b|http\.response\.exception|RetryRecovery|readServerSentEvents|mapEvents|byPage|rawClass' \
  -- '*.md' '*.kt' '*.java' '*.kts' '*.pro' ':!docs/superpowers' ':!AUDIT.md' ':!docs/*deep-dive.md' ':!docs/refs-comparison.md'
```

## 4. Finish

| Check | Command or act |
|---|---|
| Everything builds, cold | `./gradlew clean build`, with `r8Run` and `verifyAllocations` |
| No deleted name survives | Read each line S10's command still prints. What may stay is a type of Jackson's whose name ends in `Serializer`, a `ServiceLoader` that is not `Io`'s, and spec Appendix D |
| Each closing issue is met | Read it whole again, comments included. Run its reproduction on `a3e09f0` and on the head, and quote both in the Test plan |
| The skills still tell the truth | Follow each path and symbol a skill cites (`java-sdk-curating-skills`, Upkeep) |
| The branch is reviewed as it will merge | `java-sdk-reviewing-prs` over the whole diff until a round finds no `issue:` and no `nit:` |

**The pull request.** Title: `feat!: resolve the open sdk-core issues` (39 characters, before the number). The body has
Summary, Breaking (design §9) and Test plan, one `Closes #N` line per **Closes** row of the design's Appendix B and per
issue marked "not labelled" above, and a paragraph naming the one-pull-request departure. The **Already**, **Comment**
and **Declined** rows are closed by hand after the merge, each with the comment its row describes. Set the squash body
at merge time.

## 5. What was tried, and what stays unknown

Throwaway prototypes covered the parts most likely to surprise a builder: both directions of CD-9, CD-27, a foreign I/O
provider under the whole core suite, the fixture move, `RateLimit` with the slot map, the BOM and the consumer check,
and the URL rule. Their results are M16 to M27. They were deleted; nothing of them is on the branch.

Not tried, and to be proved by the slice that builds it:

| Unknown | Settled in |
|---|---|
| `SegmentBuffer` itself. The provider that passed the core suite copied every byte | S1, by `IoProviderContract` |
| Digest against a server that checks nonces and counts | S7 |
| `Decompression`, and `Response.withBody` moving the abort handle | S8, S4 |
| `PageWalk` under the existing trampoline, and `EventStream` over the moved state machine | S5, S6 |
| How the slices combine. The prototypes ran one or two decisions at a time | S10 |
| The end-of-support dates | S10, from each vendor's page |
