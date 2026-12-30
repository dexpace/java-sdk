# sdk-core open issues — low-level design for one pull request

**Date:** 2026-12-30 · **Checked against:** `d5a55e4`, and again at `a3e09f0` · **Status:** confirmed by the maintainer
2026-12-30, details corrected the same day by M17 to M37 and an independent review · **Plan:**
`docs/superpowers/plans/2026-12-30-sdk-core-issues-implementation-plan.md`

This document turns the 137 issues labelled `sdk-core` and open at `d5a55e4` into one design that a builder can
implement without further questions. It decides the target API, the new constructs, what is deleted and why, and which
requirement in `docs/product-spec.md` each change amends. Appendix A sketches the subtle parts and Appendix B gives
every issue its verdict. The plan holds the build order.

Decisions are numbered `CD-1` onward ("core decision"), so they never collide with the `SD-n` of
`2026-12-16-pipeline-plugins-system-design.md`, whose engine this design keeps. A builder who finds a decision wrong on
real input stops that part and reports the input, the observed and the expected result, and the options; the decision is
changed here before the part is built on.

The maintainer confirmed on 2026-12-30:

- everything lands in **one pull request**, a departure from `CLAUDE.md`'s one-logical-change rule;
- SLF4J becomes a declared dependency (CD-2), and `sdk-core` ships a built-in I/O provider (CD-3);
- callers see one unchecked exception root, which changes `XCUT-4` (CD-9);
- Digest stays, as an authenticator, and the unused layer around it goes (CD-23);
- Jackson moves to 2.21 and JUnit to 5.14 in this change (CD-34).

`a3e09f0` is the one commit `main` gained since `d5a55e4`: #609, which fixed #231. It touches only `ProxyOptions` and
its test. CD-26 builds on it; CD-6 and CD-23 edit the same class, in parts #609 left alone.

Before the build, the parts resting on reading alone were tried in throwaway prototypes (M17 to M27). No decision was
reversed. What they corrected: where exceptions are converted (CD-9), how a fork keeps its deadline (CD-27), which URLs
a request accepts and who may bypass the check (CD-8), how a folded header is joined (CD-33), which certificate
failures are final (CD-33), and what publishing the kit entails (CD-34).

Then the parts still untried were built together in one throwaway tree, and three readers who had not written this
design checked it against the code, the issues and the spec (M28 to M37). That corrected more: `mayHaveReachedServer`
described only the last attempt, so a caller could be told that repeating a payment was safe (CD-9); the Digest `uri`
could differ from what was sent (CD-23); `lastEventId` could skip a lost event (CD-22); decompression could drop data
(CD-31); the header mapping broke redirects (CD-33); three of #602's sites were the wrong lines (CD-28); and §8 lacked
about forty requirements.

---

## 1. The design in one page

The issues look like 137 separate asks. Most of them are one of five problems, and each gets one structural answer:

| Problem | Seen in | Answer |
|---|---|---|
| The SDK does not work, or fails obscurely, until something undeclared is on the classpath | #232, #233, #306, #307, #310, #474 | SLF4J is declared; a built-in `IoProvider` is the default; `ServiceLoader` discovery goes (CD-2, CD-3) |
| The same rule is written two to four times and the copies disagree | #295, #300, #355, #404, #450, #456, #482 | One syntax helper, one immutability helper, one serde interface, one body rule, one page walk (CD-5, CD-6, CD-14, CD-15, CD-19) |
| Seams nobody can use | #354, #417, #419, #421, #422, #429, #453, #462, #464 | Deleted, or wired end to end (CD-4, CD-18, CD-22, CD-23) |
| Java callers get exceptions they cannot catch, or cannot tell apart | #250, #255, #449, #620 | Checked at the SPI, unchecked for callers, one root (CD-9 to CD-12) |
| A silent wrong result | #240, #251, #256, #261, #267, #299, #301, #305, #319, #321, #322, #494 | Validated where the value is built, failing loudly (CD-8, CD-13, CD-15, CD-17, CD-20, CD-23, CD-30) |

Two rules decide most of what follows:

1. **SPI side checked, caller side unchecked.** Whoever *implements* something (a transport, hook, interceptor, body,
   serde, strategy) may throw `IOException`. Whoever *calls* the SDK gets an `SdkException`. A page iterator, an event
   iterator, a `Stream` and a future cannot declare a checked exception, so today a Java caller of any of them receives
   an `IOException` the compiler will not let them catch.
2. **Nothing is buffered, closed or repeated silently.** A stream the caller opened is the caller's to close. A body
   becomes repeatable only when someone asks for it with a cap.

Seventeen public types leave `sdk-core` and fourteen arrive, not counting builders, companions and facade classes (§9).
The two new plugins, `RateLimit` and `Decompression`, change nothing for a pipeline that does not install them.

## 2. What was measured

Run on `d5a55e4` with throwaway tests, since most issues cite `941cb74`, before the plugin pipeline landed. Appendix B
marks what no longer reproduces.

| # | Input | Observed | Consequence |
|---|---|---|---|
| M1 | `RequestBody.create(BufferedInputStream, 20_000_000)` then one write | `isReplayable()` is `true`; the stream's internal buffer ends at 20,000,000 bytes | CD-15 |
| M2 | Cast and mutate `Headers.values`, `Headers.entries`, `MediaType.parameters`, `RequestConditions.ifMatch`, `MultipartBody.parts`, `ServerSentEvent.data`, `AuthChallenge.parameters`, `CursorResult.items` | All eight change the shared model | CD-6 |
| M3 | A 404 whose body fails after 5 bytes, through `throwOnError()` | `IOException: unexpected end of stream`; the 404 is lost | CD-11 |
| M4 | `HttpExceptionFactory.fromResponse(503) is ServerErrorException` | `false` | CD-10 |
| M5 | A `CALL` hook forks a 200 ms `sleep`; `attemptTimeout` 150 ms, `timeout` 5 s; attempt 1 is slow | The fork dies after 154 ms with `NetworkException: Attempt deadline exceeded`; the call returns 200 | CD-27 |
| M6 | OkHttp 5 with redirects, retries and authenticator off; `503` + `Retry-After: 0`, then `200` | Two requests; the 200 is returned. With the header masked inside OkHttp and restored outside: one request, the 503 returned with its header | CD-33 |
| M7 | OkHttp, gzip response, no `Accept-Encoding` set | Body silently inflated, `Content-Encoding` removed. With `Accept-Encoding: identity` set: the 28 raw bytes and the header arrive | CD-31 |
| M8 | `writeValueAsBytes(listOf(Cat(1)))` with `@JsonTypeInfo` on `Pet` | `[{"n":1}]`, the type id is lost. Through `writerFor(List<Pet>)`: `[{"kind":"cat","n":1}]` | CD-14 |
| M9 | A hand-written `ParameterizedType` passed to Jackson's `constructType`, nested included | Decodes correctly | CD-13 |
| M10 | A strategy returning the same cursor with empty items | 500 requests, then the probe stopped it | CD-20 |
| M11 | `Request.get("https://api.x/search?q=a b{id}")` | Accepted | CD-8 |
| M12 | `object : ListRef<String>() {}` where `ListRef<X> : TypeRef<List<X>>()` | Captures `String` | CD-13 |
| M13 | A Java `SseMapper` returning `null` | `NoWhenBranchMatchedException`, the response not released | CD-22 |
| M14 | A 204 with a zero-length body, through `Response.deserialize` | The decoder runs on the empty stream | CD-12 |
| M15 | `object : TypeRef<List<String>>() {}` from Kotlin | Captures `java.util.List<? extends java.lang.String>`; with `MutableList`, `java.util.List<java.lang.String>` | CD-13 |
| M16 | The fixtures moved into `sdk-plugin-testing`, `LegacyAsyncTransport` left out | Two internal members are out of reach and 84 declarations lack a visibility. With those opened, `sdk-core`'s 2,493 tests pass, as do 272 on JDK 21 and 21 under Lincheck. Being main sources now, the fixtures also meet detekt and ktlint: one finding (`UseCheckOrError` in `FakeHttpTransport`) | CD-34 |
| M17 | CD-9 prototyped. User code whose nested send fails on the network, at each of nine entries, blocking and async | Retry sends again at all nine. With `callUserCode` disabled, six stop after one attempt; `getToken` and the two failed-stage entries still recover, as `Suspensions.mapStageThrowable` converts them. Of `sdk-core`'s existing tests, 98 in 23 classes fail, each on the exception's type or on where a suppressed error hangs | CD-9 |
| M18 | CD-27 prototyped, a fork holding its deadline as a value | M5's fork sleeps its 200 ms; an `ATTEMPT` fork still ends with its attempt; an unstarted `CALL` fork run by a thread waiting inside an attempt ends at that attempt's deadline. All 2,494 tests and the Lincheck suite pass | CD-27 |
| M19 | A 100-line `java.io` provider put in Okio's place on `sdk-core`'s test classpath | 2,486 of 2,493 tests pass. Six failures are the discovery tests CD-3 deletes; one is a write after `close` | CD-3 |
| M20 | The 148 tests of `OkioIoProviderTest`, `OkioBufferTest`, `OkioBufferedSourceTest`, `OkioBufferedSinkTest` and `OkioTransfersTest` against that provider | They name no Okio type but the provider. Apart from `slice`, only two behaviours fail: use after `close`, and a `Source` that returns 0, on which the provider looped forever | CD-3 |
| M21 | Raw header bytes through both transports | OkHttp: `C3 A9` → `é`, a lone `E9` or `FF` → U+FFFD, `:status` kept, a folded line dropped from its field. JDK 11: `E9` → U+FFE9; JDK 21: `E9` → `é` | CD-33 |
| M22 | A folded line `  http://h/x: two` after `X-A: one` | OkHttp: an entry of its own, named `  http` with the value `//h/x: two`. JDK: `one  http://h/x: two`, the spaces kept | CD-33 |
| M23 | An untrusted certificate, and a trusted one for another host | Untrusted: an `SSLHandshakeException` with a `CertificateException` in its cause chain, on JDK 21 below a second `SSLHandshakeException`. Wrong host: the same from the JDK client, `SSLPeerUnverifiedException` from OkHttp | CD-33 |
| M24 | A body failing part-way inside a JSON list | Jackson wraps the `IOException` in a `JsonMappingException`; `JacksonSerde` unwraps it today | CD-14 |
| M25 | `URL.toURI()` required by `Request.Builder` | 24 existing tests fail (16 in `sdk-core`, 3 and 5 in the transports), most of them checks that no secret reaches a malformed authority. `new URL("http", "SECRET@h", 80, "/x")`, which #618 needs, is refused | CD-8, CD-30 |
| M26 | `RateLimit` prototyped with one slot map | Pace, refusal, retries drawing permits, 32 threads and side requests behave as CD-29 says, with and without Retry, blocking and async; the waiting calls hold no thread | CD-29 |
| M27 | A module compiled per published module's `api` scope | Seven adapters fail today; all compile once their dependencies are `api(…)`. A `java-platform` BOM published by the convention plugin lists them | CD-34 |
| M28 | CD-3's provider written out, `SegmentBuffer` included | It passes the 148 tests of M20 apart from the `slice` ones, and agrees with Okio's own buffer over 48,000 random operations. 100,000 one-byte moves leave 13 segments | CD-3 |
| M29 | CD-3, CD-9, CD-27 and CD-29's slot map in one tree | 98 tests fail on an exception's type, as in M17, 6 on `slice`, 6 on discovery, 4 watch a fatal error leave a scheduler that runs tasks on the test's thread (CD-28), and one lists every `Authenticator` in `sdk-core`. Nothing else fails, and the allocation gate passes unchanged | All |
| M30 | `OkioIoProvider.buffer().write(src, 5)`, and the same on a sink, with 2 bytes in `src` | `ArrayIndexOutOfBoundsException`: #311's second site is not fixed | CD-3 |
| M31 | `Decompression` over a stream delivered in pieces | Two gzip members: `GZIPInputStream` drops the second when `available()` says 0, silently. A close from another thread while it reads: 12 `NullPointerException`s in 300 tries. With CD-31's two rules, neither; raw and zlib `deflate`, `gzip, gzip`, `br, gzip` and an empty body decode as stated | CD-31 |
| M32 | `HttpDigestAuthenticator` against a server that checks the hash, the `uri`, each count once and the `-sess` key; five algorithms, blocking and async | 20 calls cost 21 requests. 64 threads: no replay. Two long-lived nonces in turn: 50 of 50 calls succeed, against 11 when the counts are lost. A server that insists on a *rising* count refuses calls that overtake each other: up to 50 of 640 from 64 threads | CD-23 |
| M33 | 20 URLs in the spelling CD-23 signs, through both transports | The JDK client sends all 20 as signed. OkHttp changed two, both holding `%2e`, which the rule therefore covers. Signing the raw URL instead differs for `é` on both, and for `'`, dot segments and decomposed letters on OkHttp | CD-23 |
| M34 | A POST whose earlier attempt timed out reading, got a 503, or got a 303, and whose last attempt was refused | The last `NetworkException` alone says the server was not reached. Counted per call, all three report that it may have been, also through a nested pipeline; two refusals report that it was not | CD-9 |
| M35 | #602's own test, its rows kept apart, with `reportFatal` at the sites CD-28 names | All six errors reach the thread's handler | CD-28 |
| M36 | `Location: /café` as raw UTF-8, after CD-33's octet mapping | Followed as `/caf%C3%83%C2%A9`, another resource, unless the octets are first read back as UTF-8. Percent-encoding them instead breaks a `Location` whose host is `bücher.example` | CD-33 |
| M37 | OkHttp's `Retry-After` mask appended to the network interceptors, and placed first | One request either way. Appended, the caller's own network interceptors see the renamed header; first, they see `Retry-After` | CD-33 |

The allocation gate passes unchanged on both prototypes: CD-9's wrappers with CD-29's slot map, and CD-27.

The signatures of CD-10, CD-11, CD-13 to CD-18, CD-22 and CD-29's `PermitClock` were compiled and called from Kotlin
and from Java 8 (`-Xlint:unchecked -Werror`): inference works for a lambda strategy and for a typed-envelope page, a
mapper may mix `value`, `skip` and `done`, and no overload of `RequestBody.create`, `Serde.decode` or `send` is
ambiguous.

`git grep -n '::addSuppressed' -- '*/src/**'` prints nothing at `d5a55e4`, and `TeeSink` already throws
`EOFException`, so #508 keeps only its guard and #311 only its Okio half (M30).

## 3. Foundations

**CD-1 — One pull request, built in slices, each reviewed when built.** Ten slices in the plan's order. Every commit
passes `check` for the modules it touches. A deleted name disappears in the slice that replaces it: no deprecated
aliases and no temporary adapters, since the version is `0.0.1-alpha.1`.

**CD-2 — SLF4J is a declared dependency (#232, #473).** `sdk-core` declares `api(libs.slf4j.api)`. The root build's
`compileOnly(libs.slf4j.api)` goes, as every module gets it through `sdk-core`. Nothing then needs to run without
SLF4J, so its absence support is deleted: `MdcPropagator.isSlf4jAvailable`, the nullable `MdcPropagator.instance`,
`CallAbortLogger`'s guard, the guards in `Monitor` and `BearerTokenCache`, `NoSlf4jPropagationTest` and the
`noSlf4jTest` task (this reverses that part of `SD-48`). The compiler does not find the rest: the lazy `defaultLogger`
of `HttpPipeline`, `Logging` and `Redirect`, which each catch `LinkageError` and return `null`, become plain loggers,
and the `ClientLogger?` parameters they feed lose the `?`. The `LinkageError` handlers in `HttpTransport.kt` and
`OpenEnumModule.kt` guard other things and stay. A Maven build that pins `slf4j-api` 1.7 still gets 1.7, since nearest
wins; the README says 2.0 is the minimum.

**CD-3 — A built-in I/O provider (#474, #233, #306, #307, #310).**

```kotlin
public object Io {
    /** The installed provider, or the built-in one when none was installed. Never throws. */
    @get:JvmStatic public val provider: IoProvider
    /** Idempotent for the same instance; throws [IllegalStateException] when another is installed. */
    @JvmStatic public fun installProvider(provider: IoProvider)
    /** Test seam, used by the test kit's `withIoProvider`. */
    @InternalDexpaceApi public fun swapProvider(provider: IoProvider?): IoProvider?
}
```

- **State is one `AtomicReference`** with three values: `Untouched`, `DefaultInUse`, `Installed(provider)`. `provider`
  moves `Untouched` to `DefaultInUse` by CAS before it returns the built-in provider, then re-reads. `installProvider`
  moves either of the first two to `Installed` by CAS, and logs `io.provider.install_after_use` at WARN when it left
  `DefaultInUse`, unless the provider installed is the built-in one. No lock and no volatile pair, so #310's race
  cannot exist.
- **`internal object JdkIoProvider : IoProvider`** is new, in `io/`, with `SegmentBuffer : Buffer` (a deque of 8 KiB
  segments, `Long`-sized) and one buffered source and one buffered sink over the primitive `Source`/`Sink`; the
  `InputStream` and `OutputStream` factories adapt to those two. Moving bytes from one `SegmentBuffer` to another hands
  over whole segments (M28); any other `Buffer` is copied in `IO_CHUNK_BYTES` slices. It sets no timeout and never
  reads the interrupt flag (`IO-40`).
- **One contract, two providers.** The provider tests of `sdk-io-okio3` become an abstract `IoProviderContract` in the
  test kit, run by `JdkIoProviderContractTest` (`sdk-core`) and `OkioIoProviderContractTest` (`sdk-io-okio3`). It holds
  the source, sink, buffer and transfer tests of M20's five files. Those files also hold tests of `Io`, which go to
  `IoTest`; tests of request bodies, which go to `sdk-core`'s body tests; and tests of the members CD-4 deletes, which
  go. Three rules are easy to miss: using a source, sink or stream after `close` throws `IOException`, never
  `IllegalStateException`; a `Source` that returns 0 for a non-zero `byteCount` is refused with an `IOException`
  instead of being read again forever; and writing more than the source holds throws `EOFException` before anything
  moves, which `OkioBuffer.write` and `OkioBufferedSink.write` do not do today (#311, M30).
- `sdk-io-okio3` stays as an opt-in install. `OkioIoServiceProvider`, its `META-INF/services` file and its keep rule go.
- The `sdk-core` tests stop installing Okio (`git grep -lE 'installProvider|installIoProvider' -- 'sdk-core/src/test'`
  lists them), so the whole suite exercises the built-in provider, and `sdk-core` drops
  `testImplementation(project(":sdk-io-okio3"))`.

*Rejected:* a provider parameter on the pipeline builder. `RequestBody.create` and `Response.buffer` run with no
pipeline in reach, so two providers could be active in one call.

**CD-4 — The I/O contracts keep only what is called (#421, #453).** Deleted: `BufferedSource.slice`,
`BufferedSource.readUtf8Line`, `BufferedSource.buffer`, `BufferedSink.buffer`, `BufferedSink.emit`,
`IoProvider.canonicalProvider`, and behind them `SlicedOkioBufferedSource`, `SliceTest` and `TeeSink`'s throwing
`buffer`. **`IoProvider.bufferedSink(Sink)` stays**, against #421: the JDK transport's in-memory copy and the
request-body preview call it now. Parameters that only ever carry `Io.provider` go too (`toReplayable(provider)`,
`ObservedRequestBody`, `ObservedResponseBody`, `TeeSink`). One constant, `IO_CHUNK_BYTES = 8 * 1024`, replaces the
`READ_`, `COPY_`, `DRAIN_` and `SCRATCH_` constants (#348); `FILE_CHUNK_BYTES` (64 KiB) keeps its own value.

**CD-5 — HTTP field syntax is written once (#355, #404, #342).** New `internal object HttpSyntax` in `http/common`:

```kotlin
internal object HttpSyntax {
    fun isToken(value: String): Boolean                       // RFC 9110 §5.6.2, non-empty
    fun isTokenChar(c: Char): Boolean
    fun quote(value: String): String                          // escapes \ and "
    fun tokenOrQuoted(value: String): String
    fun unquote(value: String): String                        // returns the input when it is not quoted
    fun split(value: String, delimiter: Char, skipAngles: Boolean = false): List<String>  // honours "…" and \
}
```

Callers: `MediaType`, `AuthChallengeParser`, `HttpDigestAuthenticator`, `LinkHeaderPaginationStrategy`. The two private
`isTokenChar`, the two escapers and the three splitters are deleted.

**CD-6 — A returned collection cannot change its model (#253, #304, #345, #506).** New in `internal/Immutables.kt`:

```kotlin
internal fun <T> immutableList(source: Collection<T>): List<T>        // emptyList / singletonList / unmodifiable copy
internal fun <K, V> immutableMap(source: Map<K, V>): Map<K, V>        // emptyMap / singletonMap / unmodifiable copy
```

Used at every site of M2 and by `SecurityRequirement`, `TokenRequest` and `ProxyOptions`, which each hand-write it
today. #201 removed these wrappers until it was clear where one "earns its keep"; M2 is that evidence, and `HTTP-5`
requires it. A one-value header costs less than today (`singletonList` against an `ArrayList` copy). With the stored
map unmodifiable, `Headers.names()` and `entries()` return views without copying, and `rawEntries()` and
`forEachEntry()` go. One table-driven `CollectionAccessorsTest` holds every public `List`, `Set` or `Map` accessor,
and fails when an accessor in `sdk-core.api` is missing from its table. The allocation gate also fails a scenario that
gets *cheaper* than its baseline by more than the margin, so a saving here is recorded by the baseline file's own
procedure.

## 4. HTTP models

**CD-7 — Models are plain classes that print no secret (#303, #452).** `Request`, `Response`, `Headers` and `MediaType`
stop being data classes, so `componentN` goes. New `internal object HeaderRedactor` in `instrumentation` owns the
default allow-list (which `Logging.DEFAULT_ALLOWED_HEADERS` now returns) and absorbs `UrlHeaderRedactor` (#375). It
also owns the one rule "a value of this name is shown, shown as a redacted URL, or hidden", which `EventRedactor` and
`LoggingStage` each write out today; both call it with their pipeline's lists. The marker stays the caller's: log
records and events keep `REDACTED`, and every string form keeps `***`, as `UrlRedactor`, `BearerToken` and
`ProxyOptions` print.

| Type | `toString()` |
|---|---|
| `Headers` | `{accept=[*/*], authorization=***}`: a value only for an allow-listed name; URL-valued headers through `UrlRedactor` |
| `Request` | `Request(GET https://h/x?token=***, headers={…}, body=application/json, 12 bytes)` |
| `Response` | `Response(HTTP/1.1 200 OK, GET https://h/x, headers={…})` |

`Response` drops its generated equality and compares by identity. `Request` keeps its hand-written equality, and
`Headers` and `MediaType` get one by value to replace the generated one, as `HTTP-13` and `HTTP-23` require; CD-20
relies on it. CD-8's lenient flag takes no part in it.

**CD-8 — A value is checked where it is built.** Each row fails with `IllegalArgumentException` and never echoes a
secret.

| Issue | Rule |
|---|---|
| #256 | All three public `Request.Builder.url` overloads require `URL.toURI()` to succeed, so no transport meets a URL its client cannot parse. A scheme or port it cannot address is still `canSend`'s answer. See below |
| #295 | `Headers` records in a private flag whether a value needed the lenient inbound rule; `Request.Builder.headers(Headers)` rejects such headers. `addInbound` stays public, as a third-party transport needs it (`TRANSPORT-14`). The flag is recomputed at `build()`, so removing the value clears it |
| #295, #482 | `addInbound` rejects a name with surrounding whitespace instead of trimming it |
| #296 | `ETag.parse` checks every character inside the quotes, and accepts ASCII `etagc` only, as an obs-text tag could never be sent back. `strong("")` becomes legal, as RFC 9110 §8.8.3 allows it and `parse("\"\"")` returns it |
| #298 | `length <= fileSize - offset`. The `FileRequestBody` constructor and each factory over a `Path` declare `@Throws(IOException::class)` |
| #300 | `MediaType.of` requires the type, subtype and parameter names to be tokens, and rejects two names equal after lower-casing. `parse` keeps the first of a repeated parameter, as the WHATWG MIME parser does, and ends in `of` |
| #349 | `Method.token` is deleted; it always equals `name` |

**Who may skip the URL check.** The engine's own rewrites must not fail: `OutboundSecretFilter` strips secrets and never
throws (`TRUST-3`). They call `@JvmSynthetic internal fun rewrittenUrl(url: URL)` on the builder, which only sets the
field; `ApiKeyAuthenticator.stampQuery` is the other caller. Redirect targets and page links need nothing new:
`UrlResolver.resolveHttpTarget` already refuses a URL that `URI` rejects before a request is built from it. The guards
against malformed authorities stay, because early Java 8 updates and Android do not check the host in `toURI()`. Their
tests in `sdk-core` build their inputs with `rewrittenUrl`. In the two transports no such request can be built any more,
so the contract rows and `JdkUrlFailureRedactionTest` that sent one become `RequestTest` rows, "refused, and the message
quotes no secret", and `canSendMatchesWhatExecuteRefuses` keeps the URLs a request can hold. The transports still differ
in what they send: OkHttp resolves dot segments and writes `'` in a query as `%27`.

`QueryParams` stores its pairs in order (#301): `private val pairs: List<Param>`. `entries()` returns
`List<Map.Entry<String, String>>`, one per pair. `set` replaces the first occurrence in place and drops the rest, as
`PAGE-23` already does for a URL. Equality is list equality, so it matches `encode()` (`HTTP-30`).
`QueryParams.parse("a=1&b=2&a=3").encode()` returns its input. `parse` of a blank string returns `EMPTY`, as its KDoc
and `HTTP-31` say; today `" "` becomes a parameter named `" "` (#350).

## 5. Errors

**CD-9 — One unchecked root for callers; `IOException` stays the SPI's language (#449).** New package
`org.dexpace.sdk.core.errors` (it also finishes #470):

```
SdkException : RuntimeException                  abstract; the one type to catch
├─ HttpException(response: ErrorResponse)        open; the server answered
│  ├─ ClientErrorException                       open; every 4xx, including codes with no class of their own
│  │  └─ BadRequest, Unauthorized, Forbidden, NotFound, MethodNotAllowed, RequestTimeout, Conflict, Gone,
│  │     PayloadTooLarge, UnsupportedMediaType, UnprocessableEntity, TooManyRequests   (…Exception, open)
│  └─ ServerErrorException                       open; every 5xx
│     └─ InternalServerError, BadGateway, ServiceUnavailable, GatewayTimeout           (…Exception, open)
├─ TransportException(message, cause: IOException, mayHaveReachedServer = true)   no usable answer: connect, TLS, reset
├─ CallTimeoutException(message, cause: IOException)   RequestOptions.timeout ran out
├─ CallCancelledException(message, cause: IOException) cancelled or interrupted; never retry
└─ SerdeException                                stays in `serde`, with its two subclasses
```

The three wire types are siblings, so `catch (TransportException e) { retry(); }` cannot retry a cancelled call.
`TransportException.mayHaveReachedServer: Boolean` says whether re-sending a non-idempotent request could repeat its
effect. **It is a fact about the call, not about its last attempt** (M34): Retry re-sends a POST with a replayable
body, so attempt 1 can time out after the server took the payment and attempt 2 be refused. `Call` keeps one flag,
`reachedServer`. `emitAttemptFinished`, which every attempt passes in both modes, sets it on the call and its parents,
up to a side call, when the attempt got any response, a discarded 5xx and a redirect included, or failed with anything
but a `NetworkException` whose own flag is `false`. The exit reports `true` when the flag is set or the cause does not
say otherwise. `XCUT-4` keeps transport errors in the I/O family "so existing I/O catch sites keep matching"; this
gives that up on purpose, for callers only.

**The SPI keeps `IOException`.** `NetworkException`, `DeadlineExceededException` and `RetryClassifiable` move from
`http.response.exception` to `client`, beside `TransportFailures`, which creates them. `NetworkException` gains two
constructor parameters, `isRetryable: Boolean = true` and `mayHaveReachedServer: Boolean = true`. `rebuildFailure` in
`BearerTokenCache.kt`, which copies a failure several calls shared, copies both; with the defaults, a certificate
failure at the token endpoint would be final for one waiting call and retried by the rest.

**The boundary is two functions in `client/WireFailures.kt`:**

```kotlin
/** Leaving the SDK: what a caller sees. */
internal fun IOException.toSdkException(call: Call? = null): SdkException = when {
    this is DeadlineExceededException -> CallTimeoutException(message, this)
    this is InterruptedIOException && this !is SocketTimeoutException -> CallCancelledException(message, this)
    else -> TransportException(
        message,
        this,
        mayHaveReachedServer = call?.reachedServer == true || (this as? NetworkException)?.mayHaveReachedServer ?: true,
    )
}

/** Entering the engine: a caller-side failure thrown by user code turns back into the IOException it carries. */
internal fun Throwable.wireFailure(): IOException? = when (this) {
    is IOException -> this
    is TransportException, is CallTimeoutException, is CallCancelledException -> cause as? IOException
    else -> null
}
```

**Leaving the SDK** (`toSdkException`):

| Exit | Where |
|---|---|
| `HttpPipeline.send`, and `send` of the two side senders (`SideSender`, `FetchBoundSender`) | Around the call to the driver, which hands `toSdkException` its `Call` |
| The futures of `sendAsync` on those three | `CallFuture` fails its future at five places; all go through one private `fail(error)`, which converts when the future was started for a caller. `AsyncDriver.start` takes that as a parameter |
| The handler overloads of `sendAsync`; `ParsedResponse.value` | `normalizeHandlerError` in `Sender.kt`; the memoised outcome |
| `Response.decode`, `Response.throwOnError` | In the function |
| `Paginator`, `AsyncPaginator`, `EventStream` | In `PageWalk` and in the stream's read |

`Sender.send` loses `@Throws(IOException::class)`.

**Entering the engine** (`callUserCode`, one inline helper): the engine's calls to `RequestHook.onRequest`,
`ResponseHook.onResponse`, `FailureHook.onFailure`, `Interceptor.intercept`, `HttpTransport.execute` and
`executeAsync`, the four `Authenticator` members, and `TokenCredential.getToken` and `getTokenAsync`. The transport is
on the list because a wrapping transport may call a `Sender`, and so may a request body, whose exception leaves OkHttp
through `execute`. A stage that fails later is converted once, in `Suspensions.mapStageThrowable`, and in
`BearerTokenCache` where it reads a failed token stage. Without these, user code whose nested send fails on the network
would end the call after one attempt (M17). `getToken` is converted for a reason of its own: the cache decides from the
type of a failed fetch whether the other waiting calls may fetch again.

**Unchanged:**

- `asTransport()` never converts, being an SPI implementation. Its `Call.NONE` branch calls `sendAsync` today, so
  `HttpPipeline` gains an internal entry both share.
- Hooks still receive and return `IOException`, and `Call`'s waits and `sendSubrequest` still declare it: plugin API.
- Reading a body by hand (`ResponseBody.string()`, `bytes()`, `source()`, `Response.buffer`, `peek`, `close`) still
  declares `IOException`. Hooks and handlers call these too, and a declared exception can be caught from Java.
- A runtime exception from user code still ends the call after one attempt (`SD-23`, `PLUG-16`), which is why #249's
  other scenarios stay declined.

**Two consequences a caller sees.** What Retry and close handling attach as suppressed stays on the `IOException`, so
earlier attempts are `e.getCause().getSuppressed()`; the KDoc of the three wire types says so. And an `IOException`
subtype of the caller's own, returned by a failure hook, arrives as the `cause` of a `TransportException`; a hook that
wants its own type to reach the caller throws an unchecked exception.

*Deciding input:* Java's `for (Pet p : paginator)` over a dead connection. Today `hasNext()` throws an `IOException`
that `catch (IOException e)` around the loop does not compile for. After: `catch (SdkException e)` compiles and catches.

*Rejected:* keeping `IOException` for callers beside an unchecked root. Every failure would still need two catch
clauses, and iterators, streams and handler lambdas would still leak a checked exception they do not declare.

**CD-10 — Categories are parents (#250).** `ClientErrorException` and `ServerErrorException` are both the parent of
their range and the class used for a code without its own, so `catch (ServerErrorException e)` catches a 503 and no
`Unexpected…` type is needed. All subclasses are open, so generated code can derive `PetNotFoundException` from
`NotFoundException`. Each class has one constructor in place of four.

**CD-11 — `ErrorResponse`: everything about a failed exchange, safe to keep (#255, #449).**

```kotlin
public class ErrorResponse private constructor(…) {
    public val method: Method
    public val url: String                    // redacted
    public val status: Status
    public val headers: Headers
    public val mediaType: MediaType?
    public val isBodyTruncated: Boolean       // over the cap, or the read failed part-way
    public fun bodyBytes(): ByteArray         // a copy
    public fun bodyString(): String           // the media type's charset, else UTF-8
    public fun <T : Any> decodeBodyOrNull(serde: Serde, type: TypeRef<T>): T?

    public companion object {
        public const val DEFAULT_MAX_BODY_BYTES: Int = 1024 * 1024
        /** Reads up to [maxBodyBytes] of the body, closes [response], and never holds the connection. */
        @JvmStatic @JvmOverloads
        public fun read(response: Response, maxBodyBytes: Int = DEFAULT_MAX_BODY_BYTES): ErrorResponse
    }
}
```

`HttpException.from(response: Response)` reads an `ErrorResponse` and picks the class by status, the base class outside
4xx and 5xx; it rejects a 2xx with `IllegalArgumentException`. It replaces `HttpExceptionFactory`. The default message
is `HTTP 404 NOT_FOUND: GET https://h/pets/7`.

When reading the error body fails, the bytes read so far are kept, `isBodyTruncated` is `true`, and the failure, held
in an internal `bodyFailure`, is added to the `HttpException` as suppressed: the 404 is the news, not the broken body.
A cancellation is the exception to that rule: it ends the call, so it surfaces as `CallCancelledException` with the
response closed. The exception's type cannot tell (`XCUT-2`): cancelling a call aborts the exchange, and the read then
fails with an ordinary `IOException`. So `HttpErrorMapping` hands its `Call` to an internal overload of `from`, which
rethrows the read failure when the call is aborted, for the engine to map as it maps any other. Without a call, only an
`InterruptedIOException` that is no `SocketTimeoutException` counts. A virtual-machine error or a runtime exception
from the body propagates, the response closed.

`HttpException` no longer implements `RetryClassifiable`. Retry judges a response by its predicate (`XCUT-7`), so the
flag was advice nothing followed. `status` stays, as a shortcut for `response.status`; `payload`, `peekBody` and
`deserializeBodyOrNull` go.

**CD-12 — One way to read a typed response (#456, #494).**

```kotlin
// http/response, facade class ResponseExtensions
public fun <T : Any> Response.decode(serde: Serde, type: TypeRef<T>): T
public fun Response.throwOnError(): Response                          // 4xx and 5xx only, as today
// ResponseHandler
@JvmStatic public fun <T : Any> decoding(serde: Serde, type: TypeRef<T>): ResponseHandler<T>
```

`decode` always closes the response. In order: a status outside 2xx throws `HttpException.from(this)` (a plain
`HttpException` for a 1xx or 3xx); an exhausted body throws `DeserializationException` naming the status, the request
and the target type; a read failure throws `TransportException`; otherwise the value. Emptiness is read with
`isExhausted()`, never from `contentLength()`, which is `-1` for a chunked body.

It replaces `Response.deserialize` and the four `jsonHandler`/`jsonSuccessHandler` functions of `sdk-serde-jackson`.
Decoding a 404's JSON into the success type was never a correct result, so no status-blind variant remains.

**CD-13 — `TypeRef` captures exactly what was written, and can be built (#261, #426, #456).**

```kotlin
public abstract class TypeRef<T> {
    public val type: Type
    protected constructor()                    // captures; only for a direct subclass of TypeRef
    // toString is the type's name
    public companion object {
        @JvmStatic public fun <T : Any> of(type: Class<T>): TypeRef<T>
        @JvmStatic public fun <E : Any> listOf(element: TypeRef<E>): TypeRef<List<E>>
        @JvmStatic public fun <K : Any, V : Any> mapOf(key: TypeRef<K>, value: TypeRef<V>): TypeRef<Map<K, V>>
        @JvmStatic public fun <T : Any> parameterized(raw: Class<*>, vararg arguments: TypeRef<*>): TypeRef<T>
    }
}
public inline fun <reified T : Any> typeRef(): TypeRef<T>
```

- The capturing constructor requires `javaClass.superclass === TypeRef::class.java`, which rejects M12's input instead
  of capturing the wrong argument.
- `of` rejects a class with type parameters and names `listOf` and `parameterized`; `parameterized` checks the
  argument count.
- The factories go through a private `Resolved(type)` subclass and a private `ParameterizedType` implementation (M9),
  whose `equals` and `hashCode` follow the JDK's formula, as that interface's contract asks. `rawClass` is deleted.
- **A `TypeRef` defines no equality.** Kotlin captures `List<Pet>` as `List<? extends Pet>` (M15), so a captured and a
  built token for one type differ, and nothing in the SDK compares tokens. Both decode alike.

## 6. Serde and bodies

**CD-14 — `Serde` is two typed methods (#456, #431).**

```kotlin
public interface Serde {
    /** The media type [encode] produces, and the default Content-Type of a body built with it. */
    public val mediaType: MediaType
    /** Writes [value] fully to [output] and does not close it. */
    @Throws(IOException::class) public fun <T : Any> encode(value: T, type: TypeRef<T>, output: OutputStream)
    /** Reads [input] to its end and does not close it. */
    @Throws(IOException::class) public fun <T : Any> decode(input: InputStream, type: TypeRef<T>): T
}
// facade class Serdes
public fun <T : Any> Serde.encodeToBytes(value: T, type: TypeRef<T>): ByteArray
public fun <T : Any> Serde.decode(bytes: ByteArray, type: TypeRef<T>): T
```

`Serializer`, `Deserializer`, the encode-into-buffer form, the `String` forms and the raw-class fallback are deleted: a
codec implements 2 methods in place of 10. The type on `encode` fixes M8. A codec's own failure is a `SerdeException`
subtype and a stream's failure stays an `IOException` (`SERDE-9`, `SERDE-12`). `JacksonSerde` encodes through
`mapper.writerFor(mapper.constructType(type.type))`, keeps `mapper`, `withDefaults()` and `create(…)`, and loses its
`TypeReference` overloads. Its unwrapping of a stream's `IOException` out of Jackson's `JsonMappingException` moves over
as it is (M24): without it, a body that dies inside a list would read as a decode error.

**CD-15 — Request bodies: four factories, one rule (#240, #298, #299, #340, #344, #450, #451, #466).**

```kotlin
public abstract class RequestBody {
    public abstract fun mediaType(): MediaType?
    public open fun contentLength(): Long = -1L
    public open fun isReplayable(): Boolean = false
    @Throws(IOException::class) public abstract fun writeTo(sink: BufferedSink)
    /** This body when it is replayable, else an in-memory copy of at most [maxBytes]. */
    @Throws(IOException::class) public fun toReplayable(maxBytes: Long): RequestBody

    public companion object {
        @JvmStatic @JvmOverloads public fun create(bytes: ByteArray, mediaType: MediaType? = null): RequestBody
        @JvmStatic @JvmOverloads public fun create(content: String, mediaType: MediaType? = null): RequestBody
        /** One write only. The caller keeps ownership of [input] and closes it. */
        @JvmStatic @JvmOverloads
        public fun create(input: InputStream, contentLength: Long = -1L, mediaType: MediaType? = null): RequestBody
        @JvmStatic @JvmOverloads @Throws(IOException::class)
        public fun create(file: Path, mediaType: MediaType? = null, offset: Long = 0, length: Long = -1L): RequestBody
        @JvmStatic public fun form(fields: QueryParams): RequestBody
        @JvmStatic @JvmOverloads
        public fun <T : Any> encoded(serde: Serde, value: T, type: TypeRef<T>, mediaType: MediaType = serde.mediaType): RequestBody
    }
}
```

- **A stream body is always one-shot.** The mark/reset replay, its lock and its rewinding reader are deleted, and #240
  with them. A caller who wants a small stream retried writes `create(in, n).toReplayable(n)`. `-1` streams a body of
  unknown length.
- **The SDK never closes a stream it did not open.** `create(BufferedSource)`, which closed its source only if it was
  ever written, and `create(Buffer)` are deleted.
- **`create(String, MediaType)` encodes in the charset the media type declares**, else UTF-8. The separate `charset`
  parameter goes, as it let the bytes contradict the header. A character the charset cannot encode throws
  `IllegalArgumentException` instead of becoming `?`.
- **`form` takes ordered, repeatable fields** and always encodes UTF-8, as the WHATWG URL Standard defines the format.
- **`toReplayable`** fails before the first write when `contentLength()` already exceeds the cap, and otherwise as soon
  as the cap is passed, with `BodyTooLargeException` (an `IOException` in `http.common` that declares itself not
  retryable). `Response.buffer(maxBytes)` throws the same type. The method is final: `ObservedRequestBody` drops its
  override, as writing the copy already runs through the capture. Its three tests on the wrapped copy assert the
  captured bytes instead.
- `MultipartBody.Part` keeps `create(name, body, filename)` and `file(…)`, which delegates to it. `Part.serialized` and
  `Builder.addPart(name, value, serde)` go, as `Part.create(name, RequestBody.encoded(…))` says the same.

*Rejected:* `openStream()`, #451's pull view. Its reason, the JDK transport buffering whole uploads, was fixed by #141,
and the pipe that remains is #481's. Two ways to emit one body is a contract every custom body can get wrong.

**CD-16 — Response bodies are never null, and say whether they repeat (#450, #452).** `Response.body: ResponseBody`,
defaulting to `ResponseBody.EMPTY` (zero length, replayable, `close()` does nothing). `ResponseBody.isReplayable()`
mirrors the request side: a replayable body returns a fresh source from byte 0 on every `source()` call; any other
returns the same source each time, as `HTTP-41` says. #450 asks for a second call to throw; that is declined, as
`HTTP-41` requires the opposite.

`EMPTY` is shared, so `Response`'s `abortHandle` setter must not write to it; `ResponseBody` ignores the write when
`this === EMPTY`. Replacing a body must move the abort handle, which `Response.Builder` does only for an unchanged body
and `peek` does by hand. One internal `Response.withBody(body)` now does it for `buffer`, `peek`, the logging observer,
CD-31 and CD-32.

## 7. The rest of the core

### 7.1 Operations

**CD-17 — An operation gets the serde, and keeps its options (#466, #267, #413).**

```kotlin
public interface OperationRequest {
    public val method: Method
    public val pathTemplate: String                        // {name}: one segment; {+name}: may hold '/'
    public val options: RequestOptions get() = RequestOptions.EMPTY
    public fun pathParams(): Map<String, String> = emptyMap()
    public fun queryParams(): QueryParams = QueryParams.EMPTY
    public fun headers(): Headers = Headers.EMPTY
    public fun body(serde: Serde): RequestBody? = null
    public fun toRequest(baseUrl: String, serde: Serde): Request
}
/** Sends the operation with [OperationRequest.options] under [overrides]. */
@JvmOverloads
public fun Sender.send(operation: OperationRequest, baseUrl: String, serde: Serde, overrides: RequestOptions = RequestOptions.EMPTY): Response
@JvmOverloads
public fun Sender.sendAsync(operation: OperationRequest, baseUrl: String, serde: Serde, overrides: RequestOptions = RequestOptions.EMPTY): CompletableFuture<Response>
@JvmOverloads
public fun <T> Sender.sendAsync(operation: OperationRequest, baseUrl: String, serde: Serde, handler: ResponseHandler<T>, overrides: RequestOptions = RequestOptions.EMPTY): CompletableFuture<T>
```

- The helper's facade class is `Operations`, so Java writes `Operations.send(sender, op, baseUrl, serde)`.
- **Passing the serde to `body` replaces #466's sealed `OperationBody`.** JSON is
  `RequestBody.encoded(serde, pet, PET)`, a form is `RequestBody.form(…)`, multipart is a `MultipartBody`: the factories
  already cover the four variants, with no new type and no mapping between them.
- **Metadata is `RequestOptions`**, which already holds the operation name, the security requirement, timeouts, retries
  and attributes, so `operationName` leaves the interface. The internal `RequestOptions.merge` becomes the public
  `mergedWith(overrides)`. The helpers exist so that a call, blocking or async, cannot drop an operation's security
  requirement by forgetting to pass it. No `retrySafe` flag: `maxRetries(0)` and the `Idempotency` plugin already say
  it.
- **Paths.** A `{name}` value must be non-empty and is encoded as one segment. A `{+name}` value is encoded per segment,
  its `/` kept. `%` is always encoded, so a pre-encoded dot cannot pass. Then one check on the assembled path covers
  every way to build a dot segment, two parameters side by side included: no segment may equal `.` or `..`. Encoding
  dots would not help, since OkHttp resolves `%2e%2e` as well.

### 7.2 Pagination

**CD-18 — One engine; a page is a value (#461, #462, #417, #409, #315).**

```kotlin
/** One page. Holds no connection. Open, so generated code can add its envelope (a total, a cursor). */
public open class Page<T>(response: Response, items: List<T>, public val nextRequest: Request?) {
    public val items: List<T>
    public val status: Status
    public val headers: Headers
    public val request: Request
}
public fun interface PaginationStrategy<out P : Page<*>> {
    /** Reads what it needs from [response]; the engine closes it. */
    @Throws(IOException::class) public fun parse(response: Response, initialRequest: Request): P
}
public class Paginator<T, P : Page<T>> @JvmOverloads constructor(
    sender: Sender, initialRequest: Request, strategy: PaginationStrategy<P>,
    maxPages: Long = Long.MAX_VALUE, options: RequestOptions = RequestOptions.EMPTY,
) : Iterable<T> {
    public fun pages(): Iterable<P>
    /** Resumes at a [Page.nextRequest] saved from an earlier walk of this paginator. */
    public fun pagesFrom(request: Request): Iterable<P>
    public fun stream(): Stream<T>
}
public class AsyncPaginator<T, P : Page<T>>(…same, executor: Executor? = null) {
    public fun forEachAsync(consumer: Consumer<in T>): CompletableFuture<Void>
        public fun forEachPageAsync(consumer: Consumer<in P>): CompletableFuture<Void>
    /** As [Paginator.pagesFrom]. */
    public fun forEachPageFromAsync(request: Request, consumer: Consumer<in P>): CompletableFuture<Void>
    public fun collectAllAsync(): CompletableFuture<List<T>>
}
// http/request, facade class RequestExtensions: the verbatim query splice the built-in strategies use
public fun Request.withQueryParameter(name: String, value: String?): Request
```

- **Deleted:** `PagedIterable`, `FirstPageFetcher`, `NextPageFetcher`, `PaginationOptions`, `PageResult`,
  `CloseablePages`, `PageWalker`, and `Page`'s `response`, `close` and four link properties. A strategy had to read the
  body inside `parse` anyway (`PAGE-5`), so the closeable page guarded a spent connection, and
  `for (Page p : paginator.byPage()) { break; }` leaked it.
- **A strategy may build any next request**, so a cursor in a POST body, a token header, offset/limit and `has_more` are
  each a lambda over `withQueryParameter` or `newBuilder()`, with no fourth built-in. The three built-ins stay.
- **Typed envelopes come from subclassing:** `class ListPetsPage(r, val body: ListPets, next) : Page<Pet>(r, body.data,
  next)` gives `Paginator<Pet, ListPetsPage>`.
- `AsyncPaginator`'s constructor `(sender, initialRequest, strategy, executor)` stays. A blank cursor or link ends a
  walk as an empty one does (#315).
- **`pagesFrom` instead of a second paginator**, since trust is anchored to `initialRequest` (`PAGE-37`). Starting a new
  paginator from a saved foreign `nextRequest` would make that host the trust root.

**CD-19 — Both paginators drive one `PageWalk`.** It owns the page count, the next request and the close:

```kotlin
internal class PageWalk<P : Page<*>>(initialRequest: Request, strategy: PaginationStrategy<P>, maxPages: Long, sender: Sender, start: Request) {
    var nextRequest: Request?; private set
    /** Parses and closes [response] on every path, then decides what follows it. */
    fun receive(sent: Request, response: Response): P
}
```

`prepareNextPageRequest` (origin rules, `canSend`) is unchanged. A null page from a Java strategy fails inside the
closing scope. `AsyncPaginator.Walk` keeps its trampoline and loses its page-close paths.

**CD-20 — A walk that does not advance ends or fails (#321, #319).** When the next request equals the one just sent:
with no items, the walk ends, as some feeds repeat their last cursor when drained; with items, it throws
`IllegalStateException` naming the page number and redacted URL, since going on would repeat data forever. This sees an
immediate repeat only. A cycle of several pages, or a cursor inside a body object that compares by identity, still
needs `maxPages`, whose default stays unbounded (`PAGE-10`). Two tests that prove `maxPages` with a cursor that never
moves, in `PaginatorCapTest` and `AsyncPaginatorTest`, move to one that does. An initial request with a one-shot body
is rejected in the constructor, and the message names `toReplayable(maxBytes)`.

**CD-21 — A walk rethrows a virtual-machine error (#603).** After failing its future it rethrows out of the executor's
task, as the engine does, so a fatal error is never only recorded in a future nobody may read.

### 7.3 Server-sent events

**CD-22 — One stream type that owns its response (#465, #304, #305, #309, #422, #423, #620).**

```kotlin
public class EventStream<T> : AutoCloseable, Iterable<T> {
    public val status: Status
    public val headers: Headers
    public val request: Request
    public val lastEventId: String?       // for a Last-Event-ID header; see below
    public val retryDelay: Duration?      // the last retry field seen
    public fun stream(): Stream<T>        // closing it closes this
}
// facade class ServerSentEvents
@JvmOverloads public fun Response.events(incomplete: IncompleteEvent = IncompleteEvent.DISPATCH): EventStream<ServerSentEvent>
@JvmOverloads public fun <T> Response.events(mapper: SseMapper<T>, incomplete: IncompleteEvent = IncompleteEvent.DISPATCH): EventStream<T>
public enum class IncompleteEvent { DISPATCH, DISCARD }

public fun interface SseMapper<out T> {
    public fun map(event: ServerSentEvent): Result<T>
    // Result keeps Value, Skip, Done. The Java factories are value(v), <T> skip() and <T> done(), so no raw type
}
```

- **Merged into it:** `SseStream` (its close and read state machine moves as it is) and `TypedSseStream`. **Deleted:**
  `ServerSentEventListener`, `readServerSentEvents`, `readServerSentEventsAsIterable`, `sseStream`, `mapEvents`, both
  `SseStream.of`, `ServerSentEvent.isEmpty`, its `componentN` and `copy`, and Reactor's `ServerSentEventReader.toFlux`.
  `ServerSentEventReader` stays as the low-level parser that owns nothing.
- **The mapper sees the whole event.** `ServerSentEvent.joinedData` holds the lines joined with `\n`. A `null` result is
  rejected inside the scope that releases the response.
- **`lastEventId` is the id of the last event handed to the loop, or to the mapper, that a blank line ended.** The
  parser can hold several events of one chunk, so it follows what was handed out, not what was parsed; and an event the
  end of input cut off does not move it, even when `DISPATCH` delivers it. Reconnecting from that event's id would skip
  the rest of it for good. An empty `id` clears it to `null`, for which WHATWG sends no header. `retryDelay` follows
  the same rule. A mapper also receives events that hold only a comment, such as a keep-alive; their `data` is empty.
- `SseResponses`' internal functions follow: `requireSseSuccess` goes, `hasBufferedEvent` takes an `EventStream<*>`,
  `abortExchange` stays. #465 also asks for typed async streams; a `Flux` or `Flow` over `serverSentEvents` maps with
  its own operators, so none is added.
- **`events()` throws `HttpException` on any status outside 2xx**, so a JSON error body is never parsed as events.
- **#305:** an event cut off by the end of input is still delivered by default. The transports already fail a
  length-framed, chunked or HTTP/2 body that ends early, so a clean end usually means the server left out the last blank
  line. `DISCARD` gives the WHATWG behaviour for a close-delimited stream.
- The Reactor and coroutines `serverSentEvents(…)` keep their signatures and build on `EventStream`.

### 7.4 Authentication

**CD-23 — Digest stays, as an authenticator; the unused layer around it goes (#464, #215, #251, #288, #289, #290,
#351, #352, #354, #358, #359, #363).**

Which option serves users best? A working Digest. Services that ask for it exist, MongoDB Atlas's admin API keys among
them, and nobody can use it through this SDK today. The `Auth` slot sends credentials over HTTPS only (`AUTH-28`),
which leaves out a device on plain HTTP; the KDoc says so. The tested RFC 7616 arithmetic is written; what is missing
is about 150 lines joining it to the `Authenticator` interface, which did not exist when #215 and #464 were filed. What
users gain nothing from is the parallel layer.

**Deleted:** `ChallengeHandler`, `AuthorizationHeader`, `BasicChallengeHandler`, `CompositeChallengeHandler`,
`DigestChallengeHandler`, `ProxyOptions.challengeHandler` and both transports' warnings about it. A
`SecurityRequirement`'s alternatives already choose between schemes, `HttpBasicAuthenticator` already does Basic, and
neither transport runs a custom proxy handshake: `java.net.http` has no hook for one, and an OkHttp user who needs it
passes a client with their own `proxyAuthenticator`. That makes #290 moot.

```kotlin
public class HttpDigestAuthenticator @JvmOverloads constructor(
    override val scheme: String, username: String, password: String,
    algorithms: List<DigestAlgorithm> = DigestAlgorithm.STRONGEST_FIRST,
) : Authenticator
public enum class DigestAlgorithm { SHA_256, SHA_256_SESS, MD5, MD5_SESS }   // parse, JCA and wire names internal
```

- `authenticate` stamps the origin's current session with its next count, or leaves the request alone when there is
  none. The first call to an origin costs one 401; later calls send credentials up front, as RFC 7616 §3.6 advises, so
  a one-shot body works from the second call on.
- `onChallenge` picks the usable Digest challenge whose algorithm comes first in `algorithms`; ties go to the first in
  header order. It returns `null`, leaving the 401 to the caller, when none is usable, or when the rejected request
  already carried a Digest `Authorization` for the same realm and the server did not send `stale=true`: by RFC 7616
  §3.3 the credentials are wrong, whatever nonce the new challenge holds, and trying again would only bring a lockout
  nearer. The new challenge is kept for the next call either way. Another realm on the same origin is still tried.
- **A challenge is unusable** when it lacks a realm or nonce, offers only `auth-int`, names an unknown algorithm, is a
  `-sess` algorithm with no `qop` (#288), has a realm that is not ASCII, or needs a username or password that ISO-8859-1
  cannot encode while not offering `charset=UTF-8` (#251). If that leaves none, one WARN names the reason and no secret.
- A username that is not ASCII is sent as `username*=UTF-8''…` (RFC 7616 §3.4). With `charset=UTF-8`, username and
  password are normalised to NFC before hashing, as §4 asks.
- **The `uri` signed is the target sent (M33).** Today's code signs `rawPath`, which keeps an `é` that both transports
  percent-encode; the header is then refused as invalid. `authenticate` and `onChallenge` rewrite the request's URL
  with `rewrittenUrl` to the one spelling both transports send unchanged, and sign that: characters above U+007E as the
  octets of their UTF-8, `'` in the query as `%27`, dot segments resolved, `%2e` counting as a dot, an empty query
  dropped.
- A server that insists on a rising count refuses calls that overtake each other (M32). One replay may lose that race
  again, so the KDoc says to limit concurrency towards such a server.
- **Counts (#289)** live in `internal class DigestSessions`: two access-ordered LRU maps under one `ReentrantLock`,
  `(origin, nonce) → session` capped at 1024 and `origin → latest session` capped at 256. A server that alternates a few
  fixed nonces across backends then keeps one count per nonce; today's arbitrary eviction can restart a live one, which
  such a server rejects as a replay.
- **One client nonce per session.** For a `-sess` algorithm, RFC 7616 §3.4.2 derives the key from the client nonce of
  the session's first request. Today's code draws a new one for each request while the count goes on, so a server that
  keeps the key rejects the second. A session draws its client nonce once, 128 bits from `SecureRandom`, and keeps its
  key.
- Hex is Kotlin's `toHexString()`; the header is built with `HttpSyntax.quote`.

**CD-24 — The challenge parser follows the grammar (#286, #287, #357, #516).** Empty list elements are skipped inside a
challenge. When no token can be read where an auth parameter or token68 is due, token68 is tried before giving up, so
`Negotiate /w8AAA==` parses. `parse` takes the loop #357 gives. A seeded generator covers every spelling RFC 9110
allows, the list split over several field lines included, and the same generator drives `MediaType` and the bearer
eviction.

**CD-25 — Client credentials ship; the cache stays where it is (#463).**

```kotlin
public class ClientCredentialsGrant private constructor(…) : TokenCredential {
    public class Builder : SdkBuilder<ClientCredentialsGrant> {
        tokenUrl(String)                       // must be https
        clientId(String); clientSecret(String); serde(Serde)
        clientAuthentication(ClientAuthentication)   // BASIC (default) or REQUEST_BODY
        parameter(name: String, value: String)       // e.g. audience
        clock(Clock)
    }
}
```

It posts `grant_type=client_credentials`, the request's scopes joined by spaces as `scope`, left out when there are
none, and the extra parameters, through the sender it is handed. It decodes a `Map<String, Any>` with the given serde,
requires the token type `Bearer` in any letter case (RFC 6749 §5.1), and treats a missing `expires_in` as no known
expiry. A 4xx is an `HttpException`. `BASIC` follows RFC 6749 §2.3.1: both parts are form-encoded before Base64.

**A token endpoint on another origin needs `addTrustedOrigin` with `BASIC`.** `SD-52` refuses a side request that would
carry a registered secret header to an untrusted origin. That refusal is loud and names the fix; the builder's KDoc says
it first. `REQUEST_BODY` needs no such setting. The refresh-token grant stays with #214. A public caching credential
stays declined, as `SD-57` decided: one cache, in the authenticator.

**CD-26 — `ProxyOptions` describes an HTTP proxy (#159, #428).** `Type` is deleted. `fromConfiguration` only ever
made an HTTP proxy; the JDK client silently went direct for a SOCKS setting and OkHttp dropped its credentials (#278).
A SOCKS user passes a configured client to `create(client)`. The four warnings of #609 stay as they are, holding
no part of a proxy URL, and so do its two tests. With one type left, `build()` refuses a `:` in the user name always,
not only for `Type.HTTP`. The connect, read and write timeouts stay on the transport builders: they are per connection,
while `RequestOptions` bounds the call and the attempt. #41's phase type stays declined, as #150 was closed.

### 7.5 Engine, plugins and instrumentation

**CD-27 — A wait is bounded by the attempt it belongs to (#604).** M5 is the cause in one line: a fork started at
`CALL` belongs to no attempt, yet obeys whichever is running. A fork therefore takes its deadline with it, as a value:

- `ForkFrame` gains `attemptDeadlineNanos`, read when the fork is *created*, or `Call.NO_DEADLINE` when no attempt
  deadline was in force. A flag would not do: a fork created by an `ATTEMPT` hook is owned by the call, so it can live
  on into attempt 2, and would then follow attempt 2's deadline.
- One function answers "which attempt deadline bounds this call on this thread": the innermost fork frame's for this
  call, else the running attempt's. `Call.isAttemptDeadlineActive`, `isAttemptDeadlineExceededOnOwners`,
  `hasExpiredDeadline` and the two `withEarliestDeadline` functions read it in place of the two fields, so every wait
  and check follows, the engine's included. It looks at the thread-local only when the call has a region table.
- A bound side call sent inside a fork needs nothing: it runs on the fork's thread, and the walk up `parent` meets the
  same frame.
- **A fork that a waiting thread runs itself** (`claimAndRunInline`) is also bounded by that thread's own deadline, the
  earlier of the two. Otherwise a thread waiting inside an attempt would run a `CALL` fork past its attempt's deadline,
  or forever where the call has none.

An attempt's deadline then changes only on the thread that runs it, between waits, so the "known limitation" notes in
the KDoc of `Call`, `Suspensions` and `SyncDriver` go. The `WaitsTest` cases that cite #604 pass unchanged (M18); their
comments stop calling the behaviour a limitation.

*Rejected:* waking waiters whenever a deadline changes: a counter, an unpark and a timer re-arm, to follow deadlines
that never applied to the waiter.

**CD-28 — A fatal error inside a JDK callback reaches the thread's handler (#602).** `CompletableFuture` and
`ScheduledThreadPoolExecutor` catch whatever a callback throws, so a rethrow there vanishes. The six sites #602 lists
call one helper, in `internal/Fatal.kt`, in the callback the JDK swallows, which is not always where `throw vm` stands
(M35):

- `StageLeaf.accept` in `Suspensions.kt`, around `driver.dispatch`. `CallFuture.dispatch` itself keeps throwing, as
  `Call.cancel` reaches it on the caller's own thread.
- `LeafTimerTask.run`, for both of its timers.
- The completion in `sendAsyncWithHandler` (`Sender.kt`), but only once `sendAsync` has returned; before that it
  rethrows to the caller, and reporting too would report twice.
- The completion lambda in `AsyncPaginator`'s `step()`, around `resume()`. The first dispatch keeps throwing to the
  caller.
- The waiter's completion in `BearerTokenCache.attachAsyncListener`.

Four tests (one in `EngineTest`, three in `ErrorExitCloseSweepTest`) run timers on a scheduler that lets an error
through, which the JDK's does not. They read it from the thread's handler instead.

```kotlin
internal fun reportFatal(error: VirtualMachineError) {
    val thread = Thread.currentThread()
    try {
        thread.uncaughtExceptionHandler.uncaughtException(thread, error)
    } catch (_: Throwable) {
        // As the JVM does for a handler that throws.
    }
}
```

**CD-29 — `RateLimit`, a client-side pace (#216).** The fixed shape gains two slots:

> `CALL` → Redirect → Retry → **RateLimit** → `ATTEMPT` → Auth → secret check → Tracing → Logging → **Decompression** → transport

```kotlin
public class RateLimit : HttpPlugin {                  // id "dexpace.rate-limit"
    public class Builder : SdkBuilder<RateLimit> {
        permits(count: Int, per: Duration)             // required
        burst(count: Int)                              // default 1
        maxWait(duration: Duration)                    // default: only the call's own deadline
    }
}
```

**One map holds the slots.** Today each slot is a field written out in `HttpPipeline.Builder`, `BuilderSnapshot` and
`PipelineBuildState` and listed again in the copy, the fast-path test, the stage array and `describe()`: 55 lines for
five slots. They become one `EnumMap<SlotKind, SlotStage>`, with `SlotKind` declared in pipeline order, so a slot is one
enum constant, one `configure…Slot` method and one line in the stage array. `configure…Slot` stops accepting `null`,
which only `InstallScopeTest` passes. `SidePipeline` leaves both new slots out. Each new plugin class also joins
`builtInPluginClasses` (`HttpPlugin.kt`); without that, a `dexpace.` id is refused when the pipeline is built.

The state is one number, the time the next permit is due, so an acquire is one CAS with no lock, no thread and no queue:

```kotlin
internal class PermitClock(private val intervalNanos: Long, burst: Int) {
    private val headStart = (burst - 1) * intervalNanos
    private val due = AtomicLong(UNSET)
    /** Nanos to wait for the reserved permit, or -1 with nothing reserved when that exceeds [maxWaitNanos]. */
    fun reserve(now: Long, maxWaitNanos: Long): Long {
        while (true) {
            val current = due.get()
            val base = if (current == UNSET || current - now < 0) now else current
            val wait = maxOf(0L, base - now - headStart)
            if (wait > maxWaitNanos) return -1
            if (due.compareAndSet(current, base + intervalNanos)) return wait
        }
    }
}
```

Every retry and redirect hop draws a permit; an Auth replay, which runs below the slot, does not (M26). The wait is
`Suspensions.delay`, so an async call with a scheduler holds no thread. The stage stops the attempt deadline before the
wait and starts it after, as waiting for a permit is not the server being slow. A refusal is a `NetworkException` with
`isRetryable = false` and `mayHaveReachedServer = false`, whose message names the limit that refused it: `maxWait`, or
`RequestOptions.timeout` when the permit would come after the call's own deadline. The call fails at once in both
cases, and not as a timeout, as no deadline has passed: the stage first makes the engine's usual check, so a deadline
that *has* passed is reported as one. State lives on the plugin instance, so derived pipelines share one quota and must
share a clock. Side requests draw nothing: they usually go to another host.

**CD-30 — Smaller engine and plugin fixes.**

| Issue | Change |
|---|---|
| #322 | In `X-RateLimit-Reset`, a value below 1,000,000,000 is seconds from now, anything else a Unix time. No real epoch reset is that small (2001-09-09) |
| #619 | `Tracing.install` configures nothing when the tracer is `NoopTracer`. The gate's tracing scenarios get a tracer of their own that returns `NoopSpan` |
| #373 | `Span.Companion` and `Span.NOOP` go; `NoopSpan` is the one name |
| #333 | What is left of it: a `Content-Location` row through `Logging`. #601 brought the others |
| #362 | `Configuration.parseDuration` keeps three returns, so the empty check, the `@Suppress("ReturnCount")` and the paragraph defending it go |
| #367 | `LoggingEvent`'s six `field` overloads go through one private `put`; the `String?` overload's `?: NULL_PLACEHOLDER` and `renderForLog`'s `is String` branch go. The primitive overloads stay, as they avoid boxing when the level is off |
| #368 | `warnOnDroppedEventField` goes; its call site tests `fields?.containsKey(EVENT_KEY) == true` |
| #369 | What is left of it: the alias `UrlRedactor.REDACTED_ENCODED` |
| #372 | `ClientLogger`: `DEFAULT_MDC_KEYS` is built from `MDC_TRACE_ID` and `MDC_SPAN_ID`; `requireNonEmpty` is inlined; the private constructor's unused default and the two changelog notes in the KDoc go; "test-only seam" moves to `forTesting`. The `KClass` constructor #372 also names is gone; the one that takes a `Class` keeps its `@JvmOverloads`, as Java callers use it |
| #419, #429 | `Uuids` and `ValueEquality` have no caller and go with their tests and `CFG-32` to `CFG-34`; a DTO generator can bring value equality back with its first use |
| #427 | `SdkInfo.javaVendor` and `osName` go, with their two tests |
| #618 | A tracing test for a host that carries userinfo, `new URL("http", "SECRET@h", 80, "/x")`, set through `rewrittenUrl` since CD-8 stops a caller from building it. It asserts that `server.address` is absent, and fails with `isSafeServerHost` removed. JDK 21 refuses that `URL` outright, so the test stays out of `testOnJdk21`'s list |
| #486 | Its five items on `LeakDetector`'s tests, all still open: a failed reaper start must turn detection off (red when line `onStartFailed = ::stopTracking` is removed); the loop-level catch is covered through a hook that throws once per dequeue; `LeakTesting.settle()` runs before the exact-count and the log-only assertion; the cross-reference names its test |
| #621 | `Span.setError` documents the fully qualified class name or the status code; `CallSpanLifecycle.finish` says a tracer's exception propagates |
| #605 | Every `internal` member of a public class and every top-level `internal` function is `@JvmSynthetic`, held by CD-35's check |

**CD-31 — `Decompression`: one place decodes (#212).** `Decompression.INSTANCE`, id `dexpace.decompression`, innermost
before the transport, so Logging previews readable text.

- It adds `Accept-Encoding: gzip` unless the request already sets that header, has a `Range`, or accepts
  `text/event-stream`, and it decodes **only when it added the header**. A caller who asked for a coding gets the bytes
  they asked for.
- It decodes `gzip`, `x-gzip` and `deflate` from the last coding to the first, and stops at the first it does not know,
  leaving that one and those before it in `Content-Encoding`. It does not advertise `deflate`, which servers send both
  with and without the zlib wrapper.
- Servers send `deflate` both ways, so its first two bytes decide: a valid zlib header means zlib, anything else raw.
  The raw form needs one extra zero byte at the end of input, as `Inflater` documents.
- **Two rules keep it from losing data or failing oddly (M31).** The stream given to `GZIPInputStream` answers
  `available()` with 0 only when the body is exhausted, or a second gzip member is dropped in silence. And reads hold a
  lock that `close()` only tries: a close from another thread first closes the raw body, which wakes the reader, and
  whichever of the two holds the lock last ends the inflater.
- A decoded response loses `Content-Length`, reports length `-1`, and is read lazily: the `GZIPInputStream` opens at
  the first read, and an empty body (a HEAD, a 204) stays empty instead of failing on a missing gzip header.
- An SDK-managed OkHttp client sends `Accept-Encoding: identity` when the request has none (M7), so without the plugin
  both transports deliver what the server sent. A caller-supplied client is untouched. Side requests ask for no coding.
  Brotli and Zstandard would be adapter modules.

**CD-32 — Transfer progress (#217).**

```kotlin
public fun interface ProgressListener {          // package io
    /** [totalBytes] is -1 when unknown. Runs on the thread doing the I/O; what it throws fails the transfer. */
    public fun onProgress(transferredBytes: Long, totalBytes: Long)
}
// facade class TransferProgress, in the listener's own file
public fun RequestBody.withProgress(listener: ProgressListener): RequestBody
public fun Response.withProgress(listener: ProgressListener): Response
```

Both count at the stream they wrap. #217's gap for file uploads is gone: no transport special-cases `FileRequestBody`
any more, so a wrapped file is counted like any body. A re-sent body starts again from 0. CD-31 and this share one
internal `StreamedResponseBody(delegate, mediaType, contentLength, transform)`.

### 7.6 Transports

**CD-33 — The transports agree (#482, #478, #500 to #504).** The adapter defects of #482 are fixed, each with a test
that sends exact bytes. The contract asserts what both transports deliver: the characters of a value whose octets are
valid UTF-8, and a folded value once each run of whitespace is one space, as RFC 9112 §5.2 allows any number. What only
one can deliver is asserted in that transport's own test: a lone `0xE9` is `é` from the JDK client and `ï¿½` from
OkHttp.

| Item | Change |
|---|---|
| 1, gzip | CD-31 |
| 2, obs-text | One mapping: each octet becomes the character of equal value (ISO-8859-1). OkHttp's adapter re-encodes a value holding a character at or above U+0080 as UTF-8 and reads it as ISO-8859-1. The JDK adapter masks U+FF80–U+FFFF to the low byte, which undoes JDK 11's sign extension. OkHttp has already replaced octets that are not UTF-8 by U+FFFD, so those arrive as `EF BF BD`: a documented limit (M21). **Redirect and the `Link` strategy read a target back as UTF-8** before resolving it, when its octets are valid UTF-8, and leave it alone otherwise. Without that, a raw `Location: /café` that works on OkHttp today would lead elsewhere (M36) |
| 3, `:status` | The JDK adapter skips names starting with `:` |
| 4, 503 re-send (#274) | `internal object RetryAfterMask`: a network interceptor renames `Retry-After` on a 503; an application interceptor restores it (M6). The first is placed at index 0 of the network interceptors and the second last of the application ones, so a caller's own interceptors see the real header (M37). Both go in `disableNativeFollowUps`, so a caller-supplied client gets them too |
| 7, obs-fold | OkHttp's adapter appends an entry with an empty or whitespace-led name to the previous field's value: one space, then the entry as it was written, `name:value` with the name's leading whitespace dropped and nothing added after the colon, so a folded URL survives (M22). Whitespace after that colon is lost in OkHttp. The adapter reads the body's media type from the unfolded headers, not from OkHttp's own parse |

The rest of the JDK transport: `lazy(LazyThreadSafetyMode.PUBLICATION)` (#478); the in-memory copy writes at most
`IO_CHUNK_BYTES` per step (#500); `testOnJdk21` runs the whole suite (#503); body streaming is tested over TLS and
HTTP/2 (#504); the length-mismatch rule is documented (#502).

**A body that does not write its declared length fails as not retryable, whatever its size (#501).** Both paths throw
`NetworkException(…, isRetryable = false)`. A retry would write the same wrong bytes.

**`TransportFailures.classify` tells failures apart (#449):**

| Failure | `isRetryable` | `mayHaveReachedServer` |
|---|---|---|
| `UnknownHostException`, `ConnectException`, `NoRouteToHostException`, `HttpConnectTimeoutException` (by name) | true | false |
| `SSLPeerUnverifiedException`, or an `SSLException` with a `CertificateException` anywhere in its cause chain (M23) | false | false |
| `ProtocolException` | false | true |
| Anything else | true | true |

Retry does not use `mayHaveReachedServer` to re-send more or less than today. That is #566's open question.

**The questions #482 leaves open are decided:** (1) the octet mapping above is a requirement for a client that exposes
the octets, and OkHttp's loss of invalid UTF-8 is a documented limit; (2) native behaviour with no off switch does not
bind a caller-supplied client; (3) a replay the protocol itself defines (GOAWAY, 421, an expired pooled connection) is
connection management, not a `TRANSPORT-2` retry; (4) over HTTP/2, a field holding CR, LF or NUL may fail the exchange,
as RFC 9113 §8.1.1 requires.

### 7.7 Build and packaging

**CD-34 — One published test kit (#455, #622, #547, #457).** The `sdk-core` test fixtures move into
`sdk-plugin-testing`, keeping their package `org.dexpace.sdk.core.testing`, so no import changes. `java-test-fixtures`
leaves `sdk-core`, which ends #622, and `sdk-core`'s tests use the kit. Two things follow (M16). `Io.swapProvider` and
`ClientLogger.forTesting` become `@InternalDexpaceApi public`, being the only internal members the fixtures reach. And
`LegacyAsyncTransport` does not move: it stands for a library built in Kotlin's old interface-default mode, so it stays
in `sdk-core`, in a small `legacyFixtures` source set compiled with `JvmDefaultMode.DISABLE`. The kit applies
`dexpace.published-module`, gets explicit API and an `.api` dump, and holds `HttpTransportContract`,
`HttpPluginContract` and `IoProviderContract`. Its prerequisite, #457, comes with it:

- **`sdk-bom`**, a `java-platform` module constraining every published module, found by the convention plugin they apply
  rather than by a list. `dexpace.published-module` publishes `components["java"]` for a Kotlin module and
  `components["javaPlatform"]` for the BOM.
- **`api(…)` for every dependency whose types appear in a public signature** (#273): each adapter's `sdk-core`, and
  `okhttp`, `jackson-databind`, `reactor-core`, `kotlinx-coroutines-core` and `netty-common`. `okio` stays
  `implementation`, as no public type of `sdk-io-okio3` names it. The Jackson datatype modules stay `implementation`
  too.
- **`sdk-consumer-test`**, an unpublished Java 11 module, holds #273's check: one source set per published module, whose
  only dependency is that module, so its classpath is what a consumer's is. `check` compiles them all (M27).
- `docs/support-matrix.md`: each runtime and library with its version, end of support, source and date checked, or
  `unverified`. The README's hand-kept version table goes in favour of it.
- **The kit registers nothing in a consumer's JVM.** Its main resources register `PinnedThreadListener` with JUnit,
  which replaces `System.out` and fails the session on any pinned thread wherever `jdk.tracePinnedThreads` is set. That
  file moves to the test resources of the four modules that set the property: the kit and the three async adapters.
- `sdk-instrumentation-otel` stays unpublished, as publishing it is #213's. `settings.gradle.kts` and that module's
  build script say so in place of waiting for this work.
- `docs/release-automation.md` follows: its two module lists, the files a module contributes, as a BOM has no jar, and
  its gate on #273 and #457, which is then met. `sdk-consumer-test` joins `apiValidation`'s ignored projects.
- **Two test and runtime lines move before anything is published**, as the matrix would otherwise open with lines
  already out of support: Jackson 2.18 to 2.21 (2.18 is "open until end of December 2026", 2.21 a long-term line open
  at least until the end of January 2028), and JUnit 5.10 to 5.14, the only 5.x line its project still supports, since
  the kit makes JUnit part of a public API. The whole build passes on 2.21.10 and 5.14.4 with no source changed, the
  allocation gate left out, whose module uses neither.
- #455 also asks for public helpers for transport authors. `OutboundHeaderPolicy`, `ResponseAssembly` and
  `TransportFailures` exist and stay `@InternalDexpaceApi`: the kit proves a transport without them, and publishing
  them would freeze shapes only our two transports have used.

**CD-35 — Two conventions are held by the build (#508, #605).** `verifyKotlinConventions`, a task in `build-logic` run
by every module's `check` for the first rule and by each published module's for the second, fails on:

1. **`::addSuppressed`** in a `src/main` Kotlin source, read as text.
2. **An `internal` member Java can call:** in the compiled classes, a public method without `ACC_SYNTHETIC` whose name
   carries the module suffix (`$org_dexpace_`), read with ASM, which `build-logic` declares; and in the sources, a
   top-level `internal fun` without `@JvmSynthetic`, or `internal val` or `var` without `@get:JvmSynthetic`, which
   `const` and `@JvmField` do not need. Kotlin does not mangle top-level names, so bytecode cannot show the second. As
   in #605's own scan, a class counts when it is public in bytecode, `internal` classes included.

The first scan finds 131 members (123 in `sdk-core`), which one mechanical commit marks. `$default` bridges and
`internal` constructors carry no suffix and are out of the rule. Each rule is proved by a planted violation.

**CD-36 — Jackson module (#489 to #493).** Item by item, with what is decided where an issue offers a choice:

| Issue | Change |
|---|---|
| #489 | `JsonFieldModule` KDoc: an `InvalidDefinitionException` raised during the bind fails the decode, and only a defect raised as an ordinary exception yields `Raw`; Jackson's empty value is `Missing`; a `RawValue` reached through `convertValue` is rejected, which a test pins. `JsonField.Raw` KDoc: `json` is the value as the adapter captured it (`SERDE-43`). One new test reads a setter-bound `@JsonUnwrapped` `Map<String, JsonField<String>>` |
| #490 | The module KDoc states both costs: each `JsonField` value is buffered once, and once more per nesting level, so a self-recursive model pays depth × size and is better served by a plain nullable type. `SERDE-42` notes that a port should expect it |
| #491 | Each `JacksonSerde` KDoc sentence on registering modules adds "before the serde first handles that type"; `OpenEnum`'s says how to name the sentinel when the API has its own `unknown`; `OpenEnumModule`'s says when to register by hand. Two tests: `hashCode` equals `31 * className.hashCode() + rawValue.hashCode()`, and `defaultObjectMapper().registeredModuleIds` holds `OpenEnumModule().typeId`. `OpenEnumModule`'s KDoc and `SERDE-35` allow a caller's problem handler to supply a value |
| #492 | `OpenEnumModule` adds a `KeyDeserializers` that builds keys through the cached `of(String)`; a factory that throws is a `DeserializationException`; it works with `CAN_OVERRIDE_ACCESS_MODIFIERS` off. The module's KDoc describes map keys |
| #493 | `TristateModule` and `OpenEnumModule` register under their qualified class names |

## 8. Requirements this changes

Each change edits the requirement, its Appendix C row and its Appendix B line together, and the prose, glossary and
Appendix A entries that repeat it; the plan's S10 finds those. Retired ids move to Appendix D and are never reused. New
ids start at the next free number of each series.

**Reworded** (the new normative sentence; conformance notes follow the tests in the plan):

| Id | New text |
|---|---|
| `SEAM-1`, `NFR-1` | …MUST depend at runtime on nothing beyond its language's standard library and one declared logging facade. The core MAY ship an I/O implementation built on the standard library, so byte-stream I/O leaves the list of what it must not embed |
| `SEAM-5` | An explicitly installed provider MUST win; otherwise the runtime MUST use its built-in provider. Resolving a provider MUST NOT fail |
| `SEAM-2` | …except its own built-in I/O provider, which the core MAY name |
| `XCUT-23`, `IO-30`, `IO-31`, `IO-32`, `IO-33`, `IO-35` | …(point at `SEAM-5` as reworded and at `SEAM-6`; the zero-or-many failure and the discovery rules go) |
| `IO-9`, `IO-23`, `IO-29`, `IO-37`, `IO-42` | …(without their slice and `emit` clauses; independent peeks and the rejection of any use after close stay) |
| `SEAM-9`, `IO-39` | …(as today for installs and reads; the discovery scan clause goes, and the registry needs no lock) |
| `SEAM-8` | When an install replaces the built-in provider after it was handed out, the runtime SHOULD warn |
| `SEAM-19`, `SERDE-1` | The wire-codec seam MUST be one object that encodes a value and decodes a stream, each given a full-generic type token, and declares the media type it produces |
| `SEAM-26`, `SEAM-28` | …the projection MUST be handed the codec when it builds its body, and MAY carry default request options, which a send MUST merge under the caller's |
| `SEAM-27` | A `{name}` value MUST be non-empty and encoded as one segment; a `{+name}` value MUST keep `/` and encode all else; assembly MUST fail when any segment of the resulting path is `.` or `..` |
| `HTTP-6` | …a response MUST carry a body, empty when it has none |
| `HTTP-19` | …an inbound name with surrounding whitespace MUST be rejected; headers holding a value that needed the lenient rule MUST be rejected when set on a request |
| `HTTP-25`, `HTTP-53` | …type, subtype and parameter names MUST be RFC 9110 tokens; the first of a repeated parameter wins when parsing, and construction MUST reject the repeat |
| `HTTP-29` | …encoding MUST emit every pair in the order it was added, names interleaved |
| `HTTP-47` | Building a request from a URL that is not a valid absolute URI MUST fail with an argument error that quotes it redacted. A rewrite the runtime makes itself, such as removing a secret, MUST NOT fail this way. Its conformance moves from the transports to the request builder |
| `HTTP-48` | …only ASCII `etagc` characters are accepted; an empty opaque tag is legal |
| `HTTP-42` | (adds) Text written as a request body MUST be encoded in the charset its media type declares, and MUST fail on a character that charset cannot encode |
| `HTTP-52`, `BODY-30` | …the error holds the body's bytes, up to a cap, and never the connection; when reading them fails for a reason other than cancellation, the error MUST still be raised with the bytes read, the failure attached as suppressed |
| `BODY-31` | …applies to the status check a caller turns on; reading a typed value (`SERDE-27`) maps every status outside 2xx |
| `BODY-3`, `HTTP-37` | …the caller names a cap, and a body past it fails with an error that says so |
| `BODY-14` | …(the same exception as `HTTP-41`) |
| `BODY-21` | …the logging wrapper's materialized copy is a plain body; writing it fills the capture |
| `HTTP-38` | …(the mark/reset and buffer clauses go; a form body is always UTF-8) |
| `HTTP-41` | …(adds) a body that reports itself replayable returns a fresh source from its first byte on every request |
| `BODY-8` | The SDK MUST NOT close a stream its caller supplied; a stream-backed request body is single-use |
| `XCUT-4` | Errors raised to a caller MUST share one unchecked root with these branches: a response was received; no usable response; the call deadline passed; the call was cancelled; encoding or decoding failed. A cancelled or timed-out call MUST NOT be a subtype of the retry-worthy branch. The no-usable-response error MUST say whether any attempt of the call may have reached the server. An SPI implementation reports failures in the platform's I/O-error family |
| `XCUT-5`, `XCUT-7`, `RETRY-1`, and the paragraph joining `HTTP-9`, `RETRY-1` and `RETRY-6` | One status classifier decides which responses are retryable, and only the retry layer consults it; a protocol error carries no flag |
| `XCUT-8` | The mapping MUST reject a 2xx, and map any other status outside 4xx and 5xx to the base error |
| `XCUT-6`, `PLUG-16` | …except the SDK's own three wire errors, which turn back into the I/O error they carry |
| `RETRY-23`, `RETRY-34` | …suppressed on the I/O error, which is the cause of what the caller catches |
| `PIPE-43`, `PIPE-59`, `SEAM-18`, `PAGE-28`, `SSE-31`, the note under `XCUT-1` | …(a caller sees `CallCancelledException` for an interrupt or a cancellation, `TransportException` for another I/O error, the original as its cause) |
| `RETRY-4`, `TRANSPORT-32` | …except an untrusted certificate, an unverified peer and a protocol violation, which are final |
| `CALL-5`, `TRANSPORT-3`, `TRANSPORT-4` | …(as today at the SPI; a caller sees `CallTimeoutException`, `CallCancelledException` or `TransportException`) |
| `CALL-4` | …(adds) nor while a call waits for a rate-limit permit |
| `CALL-8` | A wait MUST be bounded by the call deadline and by the deadline of the attempt it belongs to: on the call's own thread, the current attempt; in a fork, the attempt it was created in, whose deadline it keeps after that attempt ends. A fork created outside an attempt ignores attempt deadlines. A fork the waiting thread runs itself MUST also end by that thread's deadline |
| `CALL-10`, `ASYNC-11` | …(the diagnostic-context propagator is always registered; capture and restore stay safe with no backend bound) |
| `CALL-12` | …with the call's deadline and that of the attempt it was created in (`CALL-8`) |
| `CALL-13`, `RETRY-44` | …(a side request runs neither `RateLimit` nor `Decompression`; each attempt runs both) |
| `PIPE-46` | The fixed shape of CD-29, with seven slots |
| `PIPE-57` | …rethrown on the thread that caught it, or, where that thread's next frame is a runtime callback that swallows it, handed to the thread's uncaught-exception handler; a foreign cancellation reaches the caller as `TransportException` |
| `RETRY-3` | A response-carrying exception carries no retry flag; the retry layer's predicate judges responses (`XCUT-7`) |
| `RETRY-15` | …an `X-RateLimit-Reset` value below 1,000,000,000 MUST be read as seconds from now |
| `PAGE-1` to `PAGE-3` | A page MUST be a plain value holding its items and the response's status, headers and request; the engine closes the response right after parsing it |
| `PAGE-4`, `PAGE-5` | …the strategy returns the page itself and MUST NOT retain the response. A null next request ends the stream, as does one the engine refuses (`PAGE-10`) |
| `PAGE-8` | …(adds) a walk MAY resume at a saved next request, judged by the origin rules of the initial one |
| `PAGE-9` | …(its conformance uses a server whose cursor advances) |
| `PAGE-16` | …a null, empty or blank cursor |
| `PAGE-26`, `PAGE-30` | …(a staged page holds nothing to close) |
| `PAGE-10` | …the default cap SHOULD be unbounded, and the engine MUST stop a walk whose next request equals the one just sent: ending it when the page was empty, failing it otherwise |
| `PAGE-11`, `PAGE-13`, `PAGE-27`, `PAGE-32` | …the response is closed exactly once, on every path, before the page is delivered, and a close that fails MUST fail the walk |
| `PAGE-36` | (adds) an initial request whose body is not replayable MUST be rejected at construction |
| `SSE-14` | …MUST dispatch the pending event by default, and MUST offer an option that discards it |
| `SSE-32`, `SSE-33` | …opening a stream over a response outside 2xx MUST raise the mapped HTTP error, and over an empty body yields no event; the mapper receives the whole event |
| `SSE-16` | …(the parser keeps no last event id; the stream does) |
| `SSE-38` | …the stream MUST expose the id and the retry delay of the last event it handed out, not counting one the end of input cut off |
| `AUTH-14` | …(without its challenge and proxy clauses) |
| `AUTH-15` to `AUTH-22` | Restated for `HttpDigestAuthenticator` per CD-23: which challenges are unusable, `username*`, the `uri` as sent, sending credentials up front, one count per nonce, one try per realm |
| `AUTH-45` | …SHOULD ship API-key, Basic, Digest and bearer authenticators, and a client-credentials token credential |
| `OBS-25`, `OBS-44`, `OBS-45` | …a no-op tracer passed by the caller MUST cost what no tracer costs, and opens no span |
| `OBS-17`, `OBS-18` | …(the default allow-list and URL rules also govern the string form of headers, requests and responses) |
| `SERDE-6`, `SERDE-7`, `SERDE-8`, `SEAM-21`, `SEAM-22` | …a type token MUST be constructible from its parts, MUST reject capture through an intermediate subclass, and exposes the full type only |
| `SERDE-3`, `NFR-3` | …(without encoding into a buffer, and without the adapter's response handlers) |
| `SERDE-27`, `SERDE-28` | One handler: a status outside 2xx raises the mapped HTTP error; an empty body raises a decode error naming the target type; a read failure surfaces as the no-usable-response error |
| `SERDE-35`, `SERDE-42` | The carve-outs #489 and #491 word, a note on per-level copying (#490), and map-key support (#492) |
| `TRANSPORT-2`, `TRANSPORT-14`, `TRANSPORT-35` | Corrected per #482 and the four answers in CD-33; a 503 with `Retry-After: 0` leaves the list of native re-sends no setting stops |
| `TRANSPORT-22`, `TRANSPORT-38` | …(conformance only: another example than a missing I/O provider, and URLs a request can hold) |
| `TRANSPORT-18` | Its check list matches its obligation levels; the channel-failure check names the channel failure; a length mismatch is not retryable on either path |
| `TRANSPORT-20` | …MUST report itself retryable unless the failure is permanent: an untrusted certificate, an unverified peer, a protocol violation, a refused permit, a mis-declared body |
| `TRANSPORT-30` | …(the example becomes a proxy type or credential the client cannot use) |
| `CFG-22`, `CFG-37` | The proxy model is HTTP only and has no challenge handler |

**New:** `PAGE-38` (CD-21); `AUTH-46` (CD-25); `TRANSPORT-39` (an SDK-managed transport delivers the body bytes the
server sent); `TRANSPORT-40` (the obs-text mapping); `PLUG-18` (`RateLimit`); `PLUG-19` (`Decompression`); `BODY-42`
(progress); `NFR-21` (a consumer can compile against each published module alone).

**Retired:** `SEAM-7`, `SEAM-10`, `SEAM-20`, `IO-14`, `IO-18`, `IO-20` to `IO-22`, `IO-24`, `IO-28`, `IO-34`, `IO-36`,
`IO-38`, `ASYNC-21`, `BODY-9`, `BODY-33`, `BODY-37`, `PAGE-12`, `PAGE-14`, `PAGE-15`, `PAGE-34`, `PAGE-35`, `SSE-22`,
`SSE-40`, `AUTH-23` to `AUTH-25`, `SERDE-4`, `CFG-32` to `CFG-34`.

**Capability non-goals (#224)** become §1.1 of the spec: response caching, cookie storage and pool sizing, each with its
reason and its bring-your-own route.

## 9. Public API changes

The binary break is total for these types; each entry says what a caller writes instead. The dumps are compared against
both lists, member by member.

| Removed | Instead |
|---|---|
| `catch (IOException)` around `send` | `catch (TransportException)`, or `SdkException` for everything |
| `HttpExceptionFactory`, `HttpException.payload/peekBody/deserializeBodyOrNull/isRetryable` | `HttpException.from(response)`; `e.response.bodyBytes()`, `decodeBodyOrNull(serde, type)` |
| `http.response.exception.*` | `errors.*`; `client.NetworkException`, `client.DeadlineExceededException`, `client.RetryClassifiable` |
| `Serializer`, `Deserializer`, `Serde.contentType()`, `JacksonSerde.deserialize(…)` | `Serde.encode`, `decode`, `mediaType` |
| `Response.deserialize`, `jsonHandler`, `jsonSuccessHandler` | `Response.decode`, `ResponseHandler.decoding` |
| `TypeRef.rawClass` | `TypeRef.type` |
| `RequestBody.create(BufferedSource / Buffer / Map / value, serde)`, `toReplayable()` | `create(InputStream, …)`, `create(bytes)`, `form`, `encoded`, `toReplayable(maxBytes)` |
| Nullable `Response.body`; `componentN` on the models | `ResponseBody.EMPTY`; the properties |
| `PagedIterable`, `FirstPageFetcher`, `NextPageFetcher`, `PaginationOptions`, `PageResult`, `CloseablePages`, `byPage()`, `items()` | A `PaginationStrategy` lambda; `pages()`; the paginator itself |
| `SseStream`, `TypedSseStream`, `ServerSentEventListener`, `sseStream()`, `mapEvents()`, `readServerSentEvents*` | `Response.events(…)` |
| `ChallengeHandler`, `BasicChallengeHandler`, `DigestChallengeHandler`, `AuthorizationHeader` | `HttpDigestAuthenticator`, `HttpBasicAuthenticator` |
| `ProxyOptions.Type`, `challengeHandler` | A caller-supplied client |
| `OperationRequest.operationName`, `body()`, `toRequest(baseUrl)` | `options`, `body(serde)`, `toRequest(baseUrl, serde)` |
| `BufferedSource.slice/readUtf8Line/buffer`, `BufferedSink.buffer/emit`, `IoProvider.canonicalProvider` | `peek()`; `flush()` |
| `Span.NOOP`, `Method.token` | `NoopSpan`, `Method.name` |
| `HttpException.status`, `headers`, `body`, `DEFAULT_SNAPSHOT_BYTES` | `status` stays; `e.response.headers`, `e.response.bodyBytes()`; `ErrorResponse.DEFAULT_MAX_BODY_BYTES` |
| `RequestBody.create(String, MediaType, Charset)`; `MultipartBody.Part.serialized`, `Builder.addPart(name, value, serde)` | A `charset` in the media type; `Part.create(name, RequestBody.encoded(…))` |
| `QueryParams.entries()` as names with lists | One entry per pair, in order; `values(name)` for a name's list |
| `Page.response`, `close()`, `statusCode`, `continuationToken` and the four links; its constructors | `status`, `headers`, `request`; a subclass for anything else |
| `PaginationStrategy.parse` returning `PageResult` | It returns the page |
| `SseMapper.map(name, data)`; `ServerSentEvent.isEmpty`, `componentN`, `copy` | `map(event)`, with `event.type` and `event.joinedData`; the constructor |
| Reactor's `ServerSentEventReader.toFlux()` | `Sender.serverSentEvents(request)` |
| `DigestAlgorithm.parse`, `jcaAlgorithm`, `wireName`, `isSessionVariant` | Nothing: they become internal |
| `JacksonSerde`'s `TypeReference` overloads | `TypeRef` |

**Added:** in `errors`: `SdkException`, `TransportException`, `CallTimeoutException`, `CallCancelledException`,
`ErrorResponse`. In `auth`: `HttpDigestAuthenticator`, `ClientCredentialsGrant`, `ClientAuthentication`. Plugins:
`RateLimit`, `Decompression`. Elsewhere: `BodyTooLargeException`, `EventStream`, `IncompleteEvent`, `ProgressListener`.
Facades for Java: `Operations`, `RequestExtensions`, `TransferProgress`, `Serdes`.

**Behaviour that changes with no signature to show it:** a mark-supporting stream body is no longer retried; decoding a
4xx throws instead of decoding; a URL `java.net.URI` rejects fails when the request is built; a repeated cursor ends or
fails a walk; an OkHttp response arrives compressed if the server ignores `identity`; an obs-text header value keeps
its octets; an empty path parameter fails; forks started at `CALL` outlive an attempt's deadline; two equal `Response`
objects are equal only when they are the same one; earlier attempts' failures hang from the `cause`.

## 10. Out of scope

- **#567** stays open. It tracks features deferred until a consumer needs one, by its own Direction; building hedging or
  a `suspend` interceptor now would be the unused seam this design removes elsewhere.
- **#566**: whether a non-idempotent re-send follows RFC 9110 §9.2.2. CD-33 only makes the needed fact available.
- **#480** and **#481**, the OkHttp over-length upload and the JDK body pipe, which have their own designs.
- **#213**, publishing the OpenTelemetry bridge. The support matrix it waited for lands here.
- What OkHttp changes in an accepted URL: it resolves dot segments and writes `'` in a query as `%27` (CD-8).
- **#214**'s refresh-token grant; Brotli and Zstandard; reconnecting event streams; `Flow`/`Flux` views of a paginator.

Another contributor said on #287 that they plan a pull request for it; none is open at `a3e09f0`.

## 11. Risks

| Risk | Held by |
|---|---|
| The built-in provider differs from Okio in a corner | `IoProviderContract` runs against both; the whole core suite runs on the built-in one |
| A wrapped exception hides a retryable failure from the engine | `ErrorBoundaryTest`, one row per entry and mode: user code calls a nested sender that fails on the network, and Retry re-sends (M17) |
| A shared `ResponseBody.EMPTY` leaks one call's abort handle into another | A test completing two concurrent body-less calls and aborting one |
| Unmodifiable wrappers or the new slots cost allocations | `:sdk-benchmarks:verifyAllocations`; a baseline moves only by its header's procedure, with the reason |
| A caller repeats a payment because the SDK said it was safe | `mayHaveReachedServer` counts every attempt (M34); one row per way an attempt can have reached a server |
| Too large to review | Slices with their own review (CD-1); a removal and its replacement share a commit |

## Appendix A — Sketches of the parts that are easy to get wrong

Kotlin close to final, without KDoc. A builder may change names and layout, not the behaviour stated here.

**`SegmentBuffer.write` (CD-3).** Whole segments change owner; small ones are copied into the tail, so a stream of tiny
writes does not leave one 8 KiB array per byte.

```kotlin
override fun write(source: Buffer, byteCount: Long) {
    require(source !== this) { "A buffer cannot be written to itself" }
    require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
    if (byteCount > source.size) throw EOFException("byteCount=$byteCount exceeds source.size=${source.size}")
    if (source !is SegmentBuffer) return copyFrom(source, byteCount)          // readByteArray in IO_CHUNK_BYTES slices
    var left = byteCount
    while (left > 0L) {
        val head = source.segments.first()
        val available = head.end - head.start
        val moved = minOf(available.toLong(), left).toInt()
        if (moved == available && moved > roomInTail()) {
            segments.addLast(source.segments.removeFirst())
        } else {
            append(head.bytes, head.start, moved)
            head.start += moved
            if (head.start == head.end) source.segments.removeFirst()
        }
        source.markConsumed(moved)                                            // size and the count an open peek checks
        size += moved
        left -= moved
    }
}
```

**`callUserCode` (CD-9).** Inline, so it allocates nothing.

```kotlin
internal inline fun <R> callUserCode(block: () -> R): R =
    try {
        block()
    } catch (e: SdkException) {
        throw e.wireFailure() ?: e
    }
```

**`PageWalk.receive` (CD-19, CD-20).**

```kotlin
fun receive(sent: Request, response: Response): P =
    response.use {                                            // a failing close fails the walk; a parse failure keeps it suppressed
        val page = checkNotNull(asNullable(strategy.parse(it, initialRequest))) { "${strategy.javaClass.name} returned null" }
        pages++
        nextRequest = if (pages >= maxPages) null else following(page, sent)
        page
    }

private fun following(page: P, sent: Request): Request? {
    val next = prepareNextPageRequest(page.nextRequest, initialRequest, sender) ?: return null
    if (next != sent) return next
    check(page.items.isEmpty()) {
        "Pagination does not advance: page $pages names its own request again (${UrlRedactor.redact(sent.url)})"
    }
    return null
}
```

**`DigestSessions` (CD-23).** A nonce seen again keeps its count and client nonce; the server's other parameters are the
newest ones.

```kotlin
internal class DigestSessions {
    private val lock = ReentrantLock()
    private val byNonce = LruMap<NonceKey, DigestSession>(MAX_NONCES)         // LinkedHashMap in access order
    private val latest = LruMap<Origin, DigestSession>(MAX_ORIGINS)

    fun current(origin: Origin): DigestSession? = lock.withLock { latest[origin] }

    fun accept(origin: Origin, challenge: DigestChallenge): DigestSession = lock.withLock {
        val key = NonceKey(origin, challenge.nonce)
        val session = byNonce[key]?.renewedBy(challenge) ?: DigestSession(challenge)
        byNonce[key] = session
        latest[origin] = session
        session
    }
}
```

The guard of `onChallenge` runs after `accept`: `rejected` carries a Digest `Authorization` whose `realm` equals the
new challenge's, and the challenge has no `stale=true`, so return `null`.

**OkHttp inbound fields (CD-33).** OkHttp hands a folded line over as an entry of its own.

```kotlin
val fields = ArrayList<Field>()
for ((name, value) in okhttpResponse.headers) {
    val previous = fields.lastOrNull()
    if (previous != null && (name.isEmpty() || name[0] == ' ' || name[0] == '\t')) {
        previous.value += if (name.isEmpty()) " $value" else " ${name.trimStart()}:$value"   // OkHttp split at the colon
    } else {
        fields.add(Field(name, value))
    }
}
// then, for each field: ResponseAssembly.addInboundHeader(name, octetsAsLatin1(value), …)
```

**`RateLimit`'s stage (CD-29).**

```kotlin
override suspend fun execute(call: Call, request: Request, chainAttributes: ChainAttributes?, nextStage: Int): Response {
    if (call.isAsync) call.checkFlagsAndDeadlinesAsync() else call.checkFlagsAndDeadlines()
    val limit = minOf(maxWaitNanos, call.remainingNanos(includeOwnAttempt = false))
    val wait = permits.reserve(call.clock.nanoTime(), limit)
    if (wait < 0L) throw NetworkException(refusal(limit), isRetryable = false, mayHaveReachedServer = false)
    if (wait > 0L) {
        call.stopAttemptDeadline()
        Suspensions.delay(call, Duration.ofNanos(wait))
        call.startAttemptDeadline()
    }
    return call.descend(nextStage, request, chainAttributes)
}
```

A call cancelled while it waits does not return its permit: the pace errs on the slow side.

## Appendix B — Verdict per issue

**Closes**: one `Closes #N` line in the pull request. **Already**: fixed or deleted by an earlier merge, so closed by a
comment naming it, with no keyword. **Comment**: closed by a comment that records what stays declined. **Declined**:
closed as not planned, the comment naming the decision. **Open**: referenced, not closed.

| # | Verdict | Decision | Proof, or what stays |
|---|---|---|---|
| #27 | Comment | CD-17 | `RequestOptions` landed with #601. A per-call credential and a response-validation switch stay declined, as the pipeline issue ledger records |
| #41 | Declined | CD-26 | Closed #150 decided against a per-phase type: `java.net.http` cannot honour every phase |
| #159 | Closes | CD-26 | `ProxyOptionsTest`; item 2 was settled by #601 |
| #212 | Closes | CD-31, CD-33 | `DecompressionTest`; one gzip row in `HttpTransportContract` run by both transports |
| #215 | Closes | CD-23 | `HttpDigestAuthenticatorTest` against a server that answers 401, then 200, blocking and async |
| #216 | Closes | CD-29 | `RateLimitTest` |
| #217 | Closes | CD-32 | `TransferProgressTest`, a file upload included |
| #224 | Closes | §8 | Spec §1.1, and the OkHttp builder KDoc, which lists pool sizing today and gains cookies and caching |
| #225 | Already | — | The recovery layer was deleted by #601 |
| #231 | Already | — | Fixed and closed by #609 |
| #232 | Closes | CD-2 | `sdk-consumer-test`; the published POM lists `slf4j-api` |
| #240 | Closes | CD-15 | M1 as a test: `isReplayable()` is `false` and the stream's buffer stays small |
| #249 | Comment | CD-9 | A non-I/O failure ends the call after one attempt (`SD-23`, `XCUT-6`). `HttpException` stops claiming otherwise |
| #250 | Closes | CD-10 | M4 as a test, over every status class |
| #251 | Closes | CD-23 | A `José` row whose header is set on a real `Request`; a password row that ISO-8859-1 cannot encode |
| #253 | Closes | CD-6 | `CollectionAccessorsTest` |
| #255 | Closes | CD-11 | M3 as a test: `NotFoundException` with 5 bytes and one suppressed `IOException` |
| #256 | Closes | CD-8 | M11 as a test, for each `url` overload |
| #261 | Closes | CD-13 | M12 as a test |
| #267 | Closes | CD-17 | `..`, `.`, `{a}{b}` with two dots, and `{+p}` holding `a/../b` |
| #286 | Closes | CD-24 | The issue's input as a named case |
| #287 | Closes | CD-24 | The issue's input as a named case |
| #288 | Closes | CD-23 | `MD5-sess` with no `qop` is unusable |
| #289 | Closes | CD-23 | Two fixed nonces alternating over 50 calls: every count is used once |
| #290 | Closes | CD-23 | Proxy Digest is gone with `ChallengeHandler` |
| #295 | Closes | CD-8 | `Request.Builder.headers` rejects `é`; removing the value first makes it pass |
| #296 | Closes | CD-8 | The issue's inputs as cases |
| #298 | Closes | CD-8 | The issue's inputs as cases |
| #299 | Closes | CD-15 | `héllo` in ISO-8859-1 is 5 bytes; `€` throws |
| #300 | Closes | CD-8 | The issue's inputs as cases |
| #301 | Closes | CD-8 | The issue's inputs as cases |
| #303 | Closes | CD-7 | No planted secret in any model's `toString` |
| #304 | Closes | CD-6 | `CollectionAccessorsTest` |
| #305 | Closes | CD-22 | The issue's input under `DISPATCH` and under `DISCARD`; `lastEventId` |
| #306 | Closes | CD-3 | Discovery is deleted |
| #307 | Closes | CD-3 | Discovery is deleted |
| #308 | Already | — | `closeSuppressing` has the identity guard since #601 |
| #309 | Closes | CD-22 | M13 as a Java test: the error names the mapper and the response is closed |
| #310 | Closes | CD-3 | A CAS state; `Io` under Lincheck |
| #311 | Closes | CD-3 | `TeeSink`'s half was fixed by #601; an over-length write row in `IoProviderContract` fails on Okio today (M30) |
| #315 | Closes | CD-18 | `PagedIterable` is deleted; a blank cursor and a blank link each end a walk |
| #317 | Already | — | `RetryRecovery` was deleted by #601; `SD-26` records the rule kept |
| #319 | Closes | CD-20 | Rejected at construction, naming `toReplayable` |
| #321 | Closes | CD-20 | M10 as a test, with and without items |
| #322 | Closes | CD-30 | `30` waits about 30 s; a real epoch still works |
| #332 | Closes | CD-18, CD-17 | Its remaining cases: #267 and #315 |
| #333 | Closes | CD-30 | A `Content-Location` row through `Logging` |
| #336 | Closes | CD-3, CD-13, CD-22 | `IoProviderContract`, `TypeRefTest`, a CR split across chunks; `docs/io.md` rewritten |
| #340 | Closes | CD-15 | Two private body classes are left, so no base class is needed |
| #342 | Closes | CD-5, CD-8 | `parse` ends in `of` |
| #343 | Already | — | `LoggableResponseBody` was deleted by #601 |
| #344 | Closes | CD-15 | `Part.file` delegates; `Part.serialized` is deleted |
| #345 | Closes | CD-6, CD-8 | `entries()` copies nothing |
| #348 | Closes | CD-4 | One constant |
| #349 | Closes | CD-8 | `Method.token`, the renamed alias, is deleted |
| #350 | Closes | CD-8, CD-9, CD-15 | `QueryParams.parse(" ")` returns `EMPTY`; the comment left in `HttpExceptions.kt` goes with its code |
| #351 | Closes | CD-23 | The handler is replaced; the simplifications hold in its replacement |
| #352 | Closes | CD-23 | The handler is replaced; the simplifications hold in its replacement |
| #354 | Closes | CD-23 | Deleted |
| #355 | Closes | CD-5 | `HttpSyntaxTest` |
| #356 | Already | — | The descriptor ladder was deleted by #601 |
| #357 | Closes | CD-24 | Existing tests unchanged |
| #358 | Closes | CD-23 | The handler is replaced; the simplifications hold in its replacement |
| #359 | Closes | CD-23 | The handler is replaced; the simplifications hold in its replacement |
| #360 | Already | — | The descriptor ladder was deleted by #601 |
| #361 | Already | — | `BearerTokenProvider` was deleted by #601 |
| #362 | Closes | CD-30 | Existing tests unchanged |
| #363 | Closes | CD-23 | The handler is replaced; the simplifications hold in its replacement |
| #367 | Closes | CD-30 | Existing tests unchanged |
| #368 | Closes | CD-30 | Existing tests unchanged |
| #369 | Closes | CD-30 | Existing tests unchanged |
| #371 | Already | — | `TraceIdType` was deleted by #601 |
| #372 | Closes | CD-30 | Existing tests unchanged |
| #373 | Closes | CD-30 | Compile |
| #375 | Closes | CD-7 | Absorbed into `HeaderRedactor` |
| #404 | Closes | CD-5 | `HttpSyntaxTest` |
| #408 | Closes | CD-18 | Its code sites are gone; `docs/implementation-plan.md` stops describing `RetryRecovery` as shipped |
| #409 | Closes | CD-18 | The three strategies, as the issue writes them |
| #413 | Closes | CD-17 | Existing assembler tests |
| #417 | Closes | CD-18 | Deleted |
| #419 | Closes | CD-30 | Deleted |
| #421 | Closes | CD-4 | Deleted, except `bufferedSink(Sink)`, which now has two callers |
| #422 | Closes | CD-22 | Deleted |
| #423 | Closes | CD-22 | Deleted |
| #426 | Closes | CD-13 | Deleted |
| #427 | Closes | CD-30 | Deleted |
| #428 | Closes | CD-26 | The passages are deleted |
| #429 | Closes | CD-30 | Deleted |
| #448 | Comment | — | #601 records a body as the caller reads it. Dropping the opt-in read-ahead stays declined (approved design §7.3) |
| #449 | Closes | CD-9 to CD-11, CD-33 | `ErrorBoundaryTest` |
| #450 | Closes | CD-15, CD-16 | `create(BufferedSource)` is deleted; `ResponseBody.isReplayable`. A second `source()` keeps returning the same source, as `HTTP-41` requires |
| #451 | Closes | CD-15 | `toReplayable(maxBytes)`; `openStream` rejected with its reason |
| #452 | Closes | CD-7, CD-16 | The dump lists no `componentN` on a model |
| #453 | Closes | CD-4 | `slice` and `canonicalProvider` are deleted; the rest landed with #601 |
| #455 | Closes | CD-34 | The kit is published. The helpers it proposes exist and stay internal, for CD-34's reason |
| #456 | Closes | CD-12 to CD-14 | `SerdeContract`; M8 as a test |
| #461 | Closes | CD-18, CD-19 | `PaginatorTest`, `AsyncPaginatorTest`, a typed-envelope sample |
| #462 | Closes | CD-18, CD-19 | `PaginatorTest`, `AsyncPaginatorTest`, a typed-envelope sample |
| #463 | Closes | CD-25 | `ClientCredentialsGrantTest`; a public caching credential stays declined (`SD-57`) |
| #464 | Closes | CD-23 | The family is deleted. Digest stays in core as an authenticator, not in a module of its own |
| #465 | Closes | CD-22 | `EventStreamTest`, and both adapters' suites |
| #466 | Closes | CD-17 | A JSON, a form and a multipart operation; `{+name}` |
| #470 | Closes | CD-9 | `errors` exists and nothing is left in `http.response.exception` |
| #474 | Closes | CD-3 | Option B, with no builder parameter |
| #478 | Closes | CD-33 | The issue's `git grep` prints nothing |
| #482 | Closes | CD-33 | One exact-octet test per adapter defect; its four questions are answered in the spec |
| #485 | Closes | CD-22 | README caveats, the KDoc, and why `XCUT-14` does not cap the live set |
| #486 | Closes | CD-30 | Its five items |
| #488 | Already | — | `ContextStoreTest` was deleted by #601 |
| #489 | Closes | CD-36 | The two tests, and the KDoc |
| #490 | Closes | CD-36 | KDoc and `SERDE-42` |
| #491 | Closes | CD-36 | The two tests, and the KDoc |
| #492 | Closes | CD-36 | A `Map<Tier, Int>` keyed by the instance `of` returns |
| #493 | Closes | CD-36 | A caller module named `"OpenEnumModule"` does not displace the SDK's |
| #494 | Closes | CD-12 | M14 as a test |
| #500 | Closes | CD-33 | A 4 MiB write against a 10-byte length allocates one slice |
| #501 | Closes | CD-33 | `TRANSPORT-18` reworded |
| #502 | Closes | CD-33 | KDoc and README |
| #503 | Closes | CD-33 | `testOnJdk21` has no filter |
| #504 | Closes | CD-33 | Three TLS and HTTP/2 rows |
| #506 | Closes | CD-6 | `CollectionAccessorsTest` |
| #508 | Closes | CD-35 | A planted `::addSuppressed` reddens the task |
| #516 | Closes | CD-24 | `HeaderGrammarTest` |
| #524 | Open | — | Closes by hand once #526 and #547 have |
| #526 | Comment | — | The engine shipped with #601; the comment carries its allocation figures |
| #567 | Open | §10 | Tracks features deferred until a consumer needs one |
| #579 | Already | — | `UrlRedactor` returns its sentinel for `mailto:` and keeps `file:/x?a=***` |
| #581 | Already | — | `RedirectStepTest` was deleted by #601 |
| #602 | Closes | CD-28 | The issue's test, its rows kept apart, with an uncaught-exception handler installed |
| #603 | Closes | CD-21 | The issue's test |
| #604 | Closes | CD-27 | `ForkDeadlineTest`: M5's fork sleeps its full 200 ms |
| #605 | Closes | CD-30, CD-35 | The build check |
| #618 | Closes | CD-30 | A `SECRET@h` row, seen to fail with the check removed |
| #619 | Closes | CD-30 | The gate: `NoopTracer` costs what no tracer costs |
| #620 | Closes | CD-22 | A Java mapper compiled with `-Xlint:unchecked -Werror` |
| #621 | Closes | CD-30 | KDoc |
| #622 | Closes | CD-34 | `sdk-core` has no test-fixtures variant |

**Not labelled `sdk-core`, but finished here:** #233 (CD-3), #273 (CD-34), #274 (CD-33), #278 (CD-26), #431 (CD-14),
#433 (CD-4), #457 (CD-34), #473 (CD-2), #547 (CD-34). Re-read each whole before closing it.
