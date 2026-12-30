# sdk-core open issues — implementation plan for one pull request

**Date:** 2026-12-30 · **Base:** `a3e09f0` · **Status:** confirmed with the design · **Implements:**
`docs/superpowers/specs/2026-12-30-sdk-core-issues-design.md` (the *design*; `CD-n`, `M1` to `M16` and `§n` are its)

The design says what to build and why. This plan says in what order, who owns which file, how each slice is proved, and
when it is done. It repeats no API: a step names the decision to open. Where a builder finds a decision wrong on real
input, that part stops, the design is corrected, and the work goes on from the corrected text.

---

## 1. Before the first commit

| # | Do | Done when |
|---|---|---|
| P1 | Read `CLAUDE.md`, the design whole, and the skills `java-sdk-designing-code`, `java-sdk-changing-the-public-api`, `java-sdk-verifying-changes` and `java-sdk-shipping-prs` | — |
| P2 | The maintainer has confirmed CD-9 and CD-23, which shape every caller | Done on 2026-12-30; the design's header records it |
| P3 | Prepare the machine. In a cloud container Maven Central answers 429 to shared addresses; `.agents/setup.sh` holds the mirror this repository uses | `./gradlew testClasses` succeeds on the unmodified base |
| P4 | Search the tracker again: `gh api 'repos/dexpace/java-sdk/issues?state=open&labels=sdk-core&per_page=100&page=1'`, then page 2 | Each issue missing from the design's Appendix B is given a verdict there |
| P5 | Check for drift: `git diff --stat a3e09f0..origin/main -- 'sdk-*/src/main/**'`. Without the trailing `/**` the pattern matches no file, and an empty answer looks like no drift | Each design row resting on a changed file is checked again |
| P6 | List the open pull requests: `gh api 'repos/dexpace/java-sdk/pulls?state=open&per_page=100' --jq '.[].number'` | None was open on 2026-12-30. Each one open now that touches this change's files is named in the body |

## 2. Order and ownership

```
S1 foundations → S2 models → S3 errors → S4 serde and bodies ─┬→ S5 operations, pagination ─┐
                                                              ├→ S6 events, async adapters  │
                                                              ├→ S7 authentication, proxy   ├→ S10 join
                                                              ├→ S8 engine, plugins         │
                                                              └→ S9 transports              ┘
```

S1 to S4 are built in sequence and each is reviewed before the next starts, since everything rests on them. S5 to S9
touch different packages and may be built in any order, or side by side. S10 joins them.

**One owner per file that two parallel slices would touch:**

| File or fact | Owner | Others |
|---|---|---|
| `HttpPipeline.kt`, `CallPlan.kt`, `PipelineCompiler.kt` (slots) | S8 | — |
| `client/WireFailures.kt`, `client/TransportFailures.kt` | S3 | S9 calls them |
| `HttpSyntax`, `Immutables`, `HeaderRedactor` | S2 | call them |
| `Response.withBody`, `StreamedResponseBody` | S4 | S8 calls them |
| `ProxyOptions.kt` and each transport's `applyProxy` | S7 | S9 leaves those functions alone |
| `HttpTransportContract` | S9 | S10 adds the gzip row, which needs S8 and S9 |
| `docs/`, `README.md`, `CLAUDE.md`, `docs/product-spec.md` | S10 | a slice notes what it needs in its commit body |
| `api/*.api` | each slice, for the modules it touches | S10 regenerates all of them once more |

**Every slice:**

1. Writes the failing test for each issue it closes first, using the issue's own input, and keeps the output it failed
   with for the Test plan.
2. Plants the defects its table lists, sees each go red, and removes them.
3. Deletes what it replaces in the same commit, and leaves no deprecated alias.
4. Passes `./gradlew :<module>:check` for each module it touched, and `apiDump` only for changes the design names.
5. Gets a review of its own diff by `java-sdk-reviewing-prs` before the next slice builds on it.

Commit subjects follow `CLAUDE.md`: Conventional Commits, at most 72 characters, `!` when the commit breaks a caller.

## 3. Slices

### S1 — Foundations (CD-2, CD-3, CD-4, part of CD-34)

1. Move `sdk-core/src/testFixtures` into `sdk-plugin-testing/src/main`, package unchanged, with explicit visibilities
   and
   return types, and open the two members CD-34 names. `LegacyAsyncTransport` goes to `sdk-core`'s `legacyFixtures`
   source
   set, with the compiler option `compileTestFixturesKotlin` has today. Drop `java-test-fixtures` from `sdk-core`.
   Point every module's tests at the kit, and the Kover filter
   and `CLAUDE.md`'s mention at the new place. This comes first, so later slices edit fixtures where they will stay.
2. Declare `api(libs.slf4j.api)` in `sdk-core`, drop the root `compileOnly`, and delete the absence support CD-2 lists.
3. Declare each public dependency as `api(…)` (CD-34) and add `ConsumerCompileTest`.
4. Extract `IoProviderContract` from the `sdk-io-okio3` tests, and see Okio pass it unchanged.
5. Write `JdkIoProvider`, `SegmentBuffer` and the two buffered adapters until they pass the same contract.
6. Replace `Io`'s state (CD-3). Delete discovery, `OkioIoServiceProvider`, its services file and its keep rule.
7. Delete the members CD-4 names and merge the chunk constants.
8. Remove the provider installs from every test outside `sdk-io-okio3`, and `sdk-core`'s test dependency on it.

| Test | Must fail when |
|---|---|
| `IoProviderContract`, both providers | `SegmentBuffer.write` moves a segment without reducing `source.size`; a peek reads its parent's cursor |
| `IoStateInterleavingTest` (Lincheck) | `provider` returns the built-in one without moving to `DefaultInUse` |
| `ConsumerCompileTest` | One module's `api(…)` goes back to `implementation(…)` |

**Gate:** `./gradlew build`. **Size:** the largest mechanical slice, so commit steps 1, 2–3, 4–6 and 7–8 separately.

### S2 — Syntax, immutability and models (CD-5 to CD-8)

1. Add `HttpSyntax` with `HttpSyntaxTest`; move `MediaType` onto it. S5 and S7 move the parsers they own.
2. Add `immutableList` and `immutableMap`; use them at every site of M2 and in the three types that hand-write it.
3. Turn the four data classes into classes, and add `HeaderRedactor` and the string forms.
4. Apply CD-8 row by row, one commit per issue, so a later bisect lands on one rule.
5. Write `CollectionAccessorsTest`. It parses `sdk-core.api` for methods returning `java/util/List`, `Set`, `Map` or
   `Collection` and fails for one that is not in its table.

| Test | Must fail when |
|---|---|
| `CollectionAccessorsTest` | `Headers.values` returns the stored `ArrayList`; a row is deleted |
| `ModelToStringTest`, with a planted secret in a header, the userinfo and a query value | `Headers.toString` prints an unlisted name's value |
| `QueryParamsTest` | Pairs are grouped by name |
| `HeadersTest` | The lenient flag is lost by `addAll` or by the copy constructor |

**Gate:** `check` for `sdk-core` and both transports, plus `:sdk-benchmarks:verifyAllocations`, since headers are on
every path.

### S3 — Errors (CD-9 to CD-11, `classify` from CD-33)

1. Move the three SPI types to `client`, with `NetworkException`'s two new parameters.
2. Add `errors/` and `ErrorResponse` (without `decodeBodyOrNull`, which S4 adds). Replace `HttpExceptionFactory`.
3. Add `WireFailures.kt`. Apply `toSdkException` at every exit CD-9 lists and `callUserCode` at every entry.
4. Apply the classification table of CD-33 in `TransportFailures.classify`.
5. Sweep: `git grep -nE 'catch \([a-z_]+: IOException\)' -- '*/src/main/*.kt'`. For each hit, state whether the value
   can
   come from user code or a nested sender, and so needs `callUserCode`.

| Test | Must fail when |
|---|---|
| `ErrorBoundaryTest`: for each exit, a transport that fails, times out, and is cancelled → the three types; for each entry, user code whose nested send fails on the network → Retry sends again | Any one `callUserCode` or `toSdkException` is removed |
| `HttpExceptionTest`: every code from 400 to 599 | `ServiceUnavailableException` extends `HttpException` directly |
| `ErrorResponseTest`: M3; a read cancelled part-way; a body over the cap | The read failure replaces the 404; a cancellation is kept as suppressed |
| A Java test that catches `SdkException` around a page loop and an event loop | — (it compiles) |

**Gate:** `./gradlew build`. The contracts in the kit change here with the types they assert.

### S4 — Serde, bodies and the Jackson module (CD-12 to CD-16, CD-36)

1. Rewrite `TypeRef` (CD-13), then `Serde` with `JacksonSerde`, and `SerdeContract` in the kit.
2. Rewrite `RequestBody`'s factories and `toReplayable`, then `MultipartBody` and `FileRequestBody`.
3. Make `Response.body` non-null, with `EMPTY`, `isReplayable` and `Response.withBody`.
4. Add `Response.decode`, `ResponseHandler.decoding` and `ErrorResponse.decodeBodyOrNull`. Delete
   `JsonResponseHandlers.kt`.
5. Do the Jackson items of CD-36.

| Test | Must fail when |
|---|---|
| `RequestBodyTest`: M1; `héllo` in ISO-8859-1; `€` in ISO-8859-1; a cap passed at once and part-way | The charset is fixed to UTF-8; the cap is checked only after buffering |
| `ResponseBodyTest`: two concurrent empty responses, one aborted | `EMPTY` stores the abort handle |
| `ResponseDecodeTest`: 204 with an empty body, 404 with JSON, 304, a body that dies half-way, a chunked body | Emptiness is read from `contentLength()` |
| `TypeRefTest`: M12; a captured and a built `List<Pet>` decode the same JSON to equal values; `of(List.class)` fails | The superclass check is removed |
| `JacksonSerdeTest`: M8 round trip | `encode` uses `writeValueAsBytes(value)` |

**Gate:** `./gradlew build`.

### S5 — Operations and pagination (CD-17 to CD-21)

1. Rewrite `OperationRequest`, its assembler and the `send` helper; make `RequestOptions.mergedWith` public.
2. Write `Page`, `PaginationStrategy` and `PageWalk`; port `Paginator`, then `AsyncPaginator`, onto `PageWalk`.
3. Rewrite the three strategies on `withQueryParameter` and `HttpSyntax`. Delete what CD-18 lists.

| Test | Must fail when |
|---|---|
| `OperationRequestTest`: the path cases of #267; an empty value; a security requirement reaching the `Auth` slot | The dot check looks at each value instead of the assembled path (`{a}{b}` with two dots) |
| `PaginatorTest`: M10 with and without items; `maxPages`; `pagesFrom` a foreign saved request; a typed envelope; a loop left early holds no connection | The repeat check is removed; `pagesFrom` skips the origin rule |
| `AsyncPaginatorTest`: the same walks; #603's test; 10,000 pages that complete at once | The trampoline recurses |

### S6 — Events and the async adapters (CD-22)

1. Write `EventStream` by moving `SseStream`'s state machine as it is, then the mapper and `IncompleteEvent`.
2. Port the Reactor and coroutines adapters. Delete what CD-22 lists.
3. Do the leak-detector items of #485 that sit in KDoc, and #486's tests, each by its own description.

| Test | Must fail when |
|---|---|
| `EventStreamTest`: #305's input under both options; a 404 JSON body; a CR split across chunks; close from another thread; `lastEventId` after a mapper skipped the event | The null check moves outside the releasing scope |
| A Java mapper compiled with `-Xlint:unchecked -Werror` | `skip()` returns `Result<Nothing>` |

### S7 — Authentication and the proxy model (CD-23 to CD-26)

1. Move `AuthChallengeParser` onto `HttpSyntax` and fix it; add the generator and `HeaderGrammarTest`.
2. Write `DigestChallenge`, `DigestSessions` and `HttpDigestAuthenticator`, porting the RFC 7616 §3.9 vectors from
   `DigestChallengeHandlerTest`. Delete the family CD-23 lists.
3. Write `ClientCredentialsGrant`.
4. Delete `ProxyOptions.Type` and `challengeHandler`, there and in both `applyProxy`s. #609's tests name neither, so they stay as they are.

| Test | Must fail when |
|---|---|
| `HttpDigestAuthenticatorTest`, against a server that checks the response hash, the count and the client nonce: 401 then 200; the second call sends up front; 64 concurrent calls; two nonces in turn; a wrong password; a one-shot body on the second call; each unusable challenge | Counts are keyed by origin alone; `-sess` draws a new client nonce per request; the replay guard is removed |
| `ClientCredentialsGrantTest`: both client authentications; an untrusted token origin fails and names `addTrustedOrigin`; a 400; a missing `expires_in` | Client id and secret are not form-encoded before Base64 (`a:b%`) |
| `HeaderGrammarTest`, seeded | Empty list elements end a challenge |

### S8 — Engine, plugins and instrumentation (CD-27 to CD-32)

1. Bind waits to their attempt (CD-27), then `reportFatal` at the six sites of #602.
2. Add the two slots to the builder, the plan, `describe()` and the fast-path test. Then `RateLimit`, `Decompression`
   and progress.
3. Apply CD-30's rows, one commit each. Add the tests #333 and #618 ask for.

| Test | Must fail when |
|---|---|
| `ForkDeadlineTest`: M5; an `ATTEMPT` fork still ends with its attempt; a side call sent from a `CALL` fork | `boundByAttempt` is always true, or always false |
| `RateLimitTest`, on a manual clock: steady pace, burst, refusal, cancellation, retries drawing permits, 32 threads on one instance; async with a scheduler holds no thread | The compare-and-set becomes a plain set; the attempt deadline runs during the wait |
| `DecompressionTest`: gzip, deflate, `gzip, gzip`, `br, gzip`, a HEAD, a 204, a caller-set `Accept-Encoding`, a 5 MiB body read lazily | Decoding ignores who asked for it; the stream opens eagerly |
| `VmErrorInCallbackTest` (#602) | One site goes back to `throw vm` |
| #618's row | `isSafeServerHost` is removed |

**Gate:** `check` for `sdk-core`, plus `:sdk-benchmarks:verifyAllocations`. The scenarios without the new plugins must
not
move.

### S9 — Transports (CD-33)

1. OkHttp: `RetryAfterMask`, unfolding, the octet mapping, `identity`.
2. JDK: the `:status` skip, the JDK 11 mask, `PUBLICATION`, the bounded copy, the non-retryable length mismatch.
3. Run the whole JDK suite on JDK 21 as well. Add the TLS and HTTP/2 rows.

| Test | Must fail when |
|---|---|
| Raw-socket rows in `HttpTransportContract`, asserting exact characters: a lone `0xE9`, `0xC3 0xA9`, a folded line with and without a colon | Either adapter's mapping is removed |
| M6, for a managed and a caller-supplied client | One of the two interceptors is removed |
| A body declaring 10 bytes that writes 4 MiB, and one that declares 100 KiB and writes less: one request, no retry | The copy takes the whole chunk; the mismatch is retryable |

### S10 — Join (CD-34, CD-35, the documents)

1. Diff the parallel slices at the files of §2's table. Add the gzip row to `HttpTransportContract`.
2. Add `verifyKotlinConventions`, prove both rules with a planted violation, and fix what it finds.
3. Publish the kit; add `sdk-bom` and `docs/support-matrix.md`. A row's support date comes from its vendor's own page,
   with the page and the day it was read; one nobody could check says `unverified`.
4. Update the shrinker rules, `ShrinkSurvivalApp`, `sdk-example` (Basic, Digest and client credentials) and the
   benchmarks.
5. Apply design §8 to `docs/product-spec.md`: the requirement, its Appendix C row and its Appendix B line together, then
   Appendix D for what is retired.
6. Rewrite `docs/io.md`, `docs/http.md`, `docs/pipelines.md`, `docs/architecture.md`, the README and `CLAUDE.md` where
   they
   describe what changed, and `docs/implementation-plan.md`'s stale retry section.
7. Regenerate every dump and read the whole diff against design §9. A type in one and not in the other is a defect.

## 4. Finish

| Check | Command or act |
|---|---|
| Everything builds, cold | `./gradlew clean build`, with `r8Run` and `verifyAllocations` |
| No deleted name survives | `git grep -nE 'ChallengeHandler|CloseablePages|PagedIterable|PageResult|SseStream|HttpExceptionFactory|jsonHandler|Serializer\b|canonicalProvider|isSlf4jAvailable|Span\.NOOP' -- '*.kt' '*.java' '*.md' '*.pro' ':!docs/superpowers' ':!AUDIT.md' ':!docs/*deep-dive.md' ':!docs/refs-comparison.md'` prints only Jackson's own `Serializer` types and spec Appendix D |
| Each closing issue is met | Read it whole again, comments included. Run its reproduction on `d5a55e4` and on the head, and quote both in the Test plan |
| The skills still tell the truth | Follow each path and symbol a skill cites (`java-sdk-curating-skills`, Upkeep) |
| The branch is reviewed as it will merge | `java-sdk-reviewing-prs` over the whole diff until a round finds no `issue:` and no `nit:` |

**The pull request.** Title: `feat!: resolve the open sdk-core issues` (39 characters, before the number). The body has
Summary, Breaking (design §9) and Test plan, one `Closes #N` line per **Closes** row of the design's Appendix B, and a
paragraph naming the one-pull-request departure. The **Already**, **Comment** and **Declined** rows are
closed by
hand after the merge, each with the comment its row describes. Set the squash body at merge time.

## 5. Estimates

Rough sizes, to plan reviews by; none is a target.

| Slice | Main lines changed, at most | Nature |
|---|---|---|
| S1 | 2,500 | Half is moved or deleted |
| S2 | 1,200 | |
| S3 | 1,500 | Small edits in many files |
| S4 | 1,800 | |
| S5 | 1,500 | Mostly deletion |
| S6 | 900 | |
| S7 | 1,400 | |
| S8 | 1,600 | |
| S9 | 700 | |
| S10 | 800 | And most of the documentation |

Tests are extra, and outweigh main code in S1, S3 and S7.
