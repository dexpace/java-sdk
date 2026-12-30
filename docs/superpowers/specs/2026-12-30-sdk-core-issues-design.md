# sdk-core open issues — low-level design for one pull request

**Date:** 2026-12-30 · **Checked against:** `d5a55e4`, and again at `a3e09f0` · **Status:** confirmed by the maintainer
2026-12-30, details corrected the same day by M17 to M60 and three independent reviews · **Plan:**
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
- `sdk-io-okio3` and the option to install another provider stay (CD-3);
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

Then nine fresh reviewers took one angle each: the HTTP standards, concurrency, security, the public API from Java and
Kotlin, simplicity, every issue with its comments, performance and operations, the spec and the tests, and building the
parts nobody had built. A finding was taken up only after a look at the code or a probe (M38 to M51), and some fixes
differ from the one proposed. Three kinds of thing changed:

- **Results a user would have got wrong.** `mayHaveReachedServer` was never set for an asynchronous call without an
  event sink (CD-9). Encoding by the declared type lost a subclass's fields (CD-14). A captured `TypeRef` failed in an
  app shrunk by R8 (CD-13). A rate limiter whose callers give up stopped sending at all (CD-29). `lastEventId` was lost
  on an event without an id (CD-22). One malformed Digest challenge locked an origin out (CD-23).
- **Constructs that turned out unnecessary:** the slot maps on the builder (CD-29), the lenient flag (CD-8), the abort
  handle on a body (CD-16), the send helpers (CD-17), the third state of `Io` (CD-3), the `algorithms` option (CD-23),
  and two of the three places that read header octets (CD-33).
- **What the issues' comments ask for,** which no earlier round had read: #482's framing of a body-less request and
  #449's failure of a request body (CD-33).

A further round of five read that rewritten text and built the parts still unbuilt (M52 to M60). It found mistakes in
the corrections themselves: the payment answer was wrong when an interceptor fails over to a backup (CD-9), Retry's
question threw returned permits away (CD-29), and a right Digest password was refused by a site of several servers
(CD-23). An operation's options now travel on its request (CD-17), and §9 lists what an upgrade changes in full.

A last round of four attacked the newest text, built the errors slice for real, wrote five users' code against the API,
and read both documents cold (M61 to M67). Its main lesson: the payment answer had been patched case by case in three
rounds, and each list of cases missed one. It is now one rule, `true` unless a transport proves that nothing was sent
(CD-9).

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

Eighteen public types leave `sdk-core` and sixteen arrive, not counting builders, companions and facade classes (§9).
The two new plugins, `RateLimit` and `Decompression`, are opt-in. One thing changes for a pipeline that installs
neither: an SDK-managed OkHttp client, which today asks for gzip and inflates it unseen, then asks for none (CD-31).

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
| M38 | M34's cases, the asynchronous ones with no event sink, and a nested pipeline under an empty one, under `Redirect` and inside a wrapping transport | Set where M34 set it, the flag stays `false` after a lost answer when no sink listens. Counted as CD-9 now says, every case reports `true`; two refusals, a call deadline that passes in the backoff after them, and a hook that fails before anything is sent report `false` | CD-9 |
| M39 | A `CALL` fork that sends asynchronously through a nested pipeline; an executor that runs tasks in the caller, so attempt 2 resumes inside attempt 1's fork | Walking up the live parents, as M18 did, the child dies after 153 ms at attempt 1's deadline, and attempt 2 counts as inside the fork and costs a third attempt. As CD-27 now stands: 232 ms, the child's full time, and two attempts | CD-27 |
| M40 | A body stalled half-way on both real transports, closed by another thread | Closing the raw body: on OkHttp `close()` throws `IllegalStateException` and the reader wakes after 9.7 s, at the read timeout. Closed as CD-31 says: `close()` returns at once, the reader wakes in 2 to 3 ms, and the server sees the connection end | CD-31 |
| M41 | 43 pairs of a value and its declared type, on Jackson 2.18.2 and 2.21.10 | `writerFor(declared)` drops what the declared type does not know, such as a subclass's fields in a `List<Base>`, and fails for a sealed interface without properties. CD-14's rule keeps every field and every type id, on both | CD-14 |
| M42 | A `TypeRef` captured in code shrunk by R8: `typeRef<ConsumerModel>()` in the shrink guard, and `List<Pet>` in a program of its own | Both fail with "no type argument", as R8 drops `Signature` from a class nothing keeps. With CD-13's rules both decode | CD-13 |
| M43 | A limit of 100 a second, 200 offered, callers giving up after 5 s, for ten simulated minutes | A clock that keeps a cancelled permit sends 1,001 calls, none after the first minute; giving back only the last permit changes nothing. Offering a returned permit to the next caller: 60,001, the whole quota, no two closer than 10 ms. Through a pipeline, blocking and async, 600 a second against 200: 200 a second sent | CD-29 |
| M44 | Digest with one map of origins, each holding its newest sessions | M32's runs again, with M32's results. A nonce in use beside 3,000 foreign ones keeps its count: 1,500 of 1,500 calls. One nonce shared by two realms, and `userhash`, work. A nonce holding `é` leaves the 401 to the caller, on the second call too | CD-23 |
| M45 | Raw header octets read by CD-33's rule, on JDK 11 and 21 | `C3 A9` → `é`, a lone `E9` → `é`, `/l` and `C3 A0` → `/là`, a four-octet character whole: the same on both | CD-33 |
| M46 | 1 GiB read, and 1 GB written, through the built-in provider | 14 KB and 1.6 MB allocated. Without a kept segment a read allocates all it reads; a sink that passes on part-filled segments allocates 0.8 bytes per byte | CD-3 |
| M47 | Nested content codings | Three turn 266 bytes into 1 GiB. 2,000, in 52 KB, end in a `StackOverflowError` on a thread of the default size | CD-31 |
| M48 | A replayable body whose `writeTo` throws `IllegalStateException`, or `IOException`, at 10 and at 70,000 bytes, on both transports, blocking and async | Today the JDK transport reports the first as a network failure at 70,000 bytes, and Retry writes the body three times. With CD-33's marker it arrives as thrown, after one write, in all eight cases; an `IOException` is retried as before | CD-33 |
| M49 | An application built for `slf4j-api` 1.7 that gains a library declaring 2.0 | Gradle raises it to 2.0, and a 1.7 binding is then ignored: the application's own log line disappears. Maven keeps a pinned 1.7, and the SDK's first log statement throws `NoSuchMethodError` | CD-2 |
| M50 | `URL("https", "api.example.com", -1, "@evil.example/x").toURI()` | Accepted, though `URL.host` is `api.example.com` and the URI's host `evil.example` | CD-8 |
| M51 | The core changes of M38 to M40, M43, M44, M46 and M48 in M29's tree | In `sdk-core`, M29's failures again: 98 on an exception's type or place, 6 on `slice`, 6 on discovery, one list of authenticators. Two new ones: a test naming the old slot methods, and one that starts a parent's attempt deadline after creating the child. In the transports 20 assert the old types and two that a body's own exception is a transport failure. The three async adapters' suites pass | All |
| M52 | A `CALL` interceptor whose `proceed` is refused and that then sends through a backup, which times out reading, by `send` and by `asTransport()`, blocking and async | Counted by the engine's own attempts alone: "not reached". With an interceptor's own ending counted: reached; a backup that is refused too leaves it "not reached" | CD-9 |
| M53 | A read timeout, then a refused connection; and a 503, then a refused permit | With the exception replaced by a copy, `getCause().getSuppressed()` is empty and `CallFinished.errorType` says `NetworkException`. With the flag set on the exception itself, the earlier failure is there and the type is `RateLimitedException` | CD-9, CD-29 |
| M54 | 199 permits given back, then Retry's question about a moment 1.5 s ahead | A question that drops the permits due before that moment moves the next caller's wait from 10 ms to 1.5 s; under M43's load up to 8% of the quota is lost. One that changes nothing leaves it at 10 ms and the quota whole | CD-29 |
| M55 | Digest against servers that do not know each other's nonces and send no `stale`: two real Tomcat 10.1 nodes, and a model of them | One try per realm, always: 107 of 200 calls with the right password end in a 401, and one after each restart. Once accepted credentials allow one more answer: 200 of 200, and 5 of 5 across a restart. A wrong password costs 6 requests for 5 calls either way | CD-23 |
| M56 | A `PUT` whose operation says `maxRetries(0)`, against a 503, blocking and async | Sent with other options and without the operation's: three times. With the options on the request: once, whatever else is passed; `newBuilder` keeps them, and a call's own options win | CD-17 |
| M57 | A decompressed body closed while its call goes on: Retry discards a 503 that a hook is still reading, or an interceptor closes and proceeds again | Aborting the call for good makes the next attempt fail with "Canceled". Aborting the attempt only: 200 in both | CD-31 |
| M58 | `Patch(Tristate<List<Pet>>, Tristate<Pet>)` through today's Jackson module | `{"pets":[{"n":1}],"pet":{"n":1}}`: the type ids are lost, and the same serde cannot read it back. With CD-14's serializer they are kept, and it reads back equal. A `JsonField<Collection<Pet>>` holding a `HashMap.values()` loses its ids too | CD-14 |
| M59 | 200,000 random challenge headers in every spelling RFC 9110 allows, and 100,000 with empty list elements before the first parameter | Without CD-24's last two rules 22,950 of the 100,000 are misread, and `Digest nonce=dGVzdA==, realm="x"` yields a challenge named `realm`. With them, none | CD-24 |
| M60 | On JDK 11 and 21: a streamed body that writes 50,000 or 150,000 of its declared 100 KiB; and, through OkHttp, one that fails with a refused nested send after 100,000 bytes | With CD-33's marker alone the first is still sent three times, as its error is an `IOException`; with its last sentence, once. The second says "not reached" though the server read 100,142 bytes; wrapped, it says reached | CD-33 |
| M61 | A payment that times out once and is then refused, under an interceptor that asks the flag before it pays through a backup; failovers that throw the first failure on, wrap both, or use a foreign client; and a pipeline nested by a transport that calls `send`, whose own hook or authenticator fails with a `ConnectException` or an `UnknownHostException` after the server was reached. A backup still in flight, by `asTransport()`, when the main send is refused. Blocking and async | With M52's rule, a list of what sets the answer: "not reached" in each, and the backup takes a second payment. With CD-9's, which asks for a proof: "reached" in each, and the backup gets nothing; after refusals alone it is still "not reached", and the backup is used. The pipeline, client and pagination tests fail in the same places with and without the change | CD-9 |
| M62 | `maxRetries(0)` against a 503 on six ways to send: `send`; over and inside a pipeline by `asTransport()`; `sendSubrequest`; a transport that calls `send`, with the 0 on the request and on the call. And a walk whose strategy builds the next request from a link alone | Merged in `send` alone: three sends through `asTransport()` and `sendSubrequest`; pages 2 and 3 go out without credentials, and a 503 on page 3 is sent three times. With CD-17's and CD-18's rules: one send each, and every page authenticated | CD-17, CD-18 |
| M63 | M55's two nodes with an API that answers 404, 403 or 409; and a restart while calls of two realms are in flight | Counting a 2xx or 3xx alone: 72 of 200 right passwords end in a 401 for each status, and the second realm's success costs the first a 401. With the answer to a replay counted and a set of realms: none | CD-23 |
| M64 | Through OkHttp, a body that declares 100 KiB and writes 150,000 bytes, and one that fails with an `IOException` over a final `NetworkException`, two retries allowed | Wrapped with the cause's own flag: three sends each. Judged by the table and the cause chain: one | CD-33 |
| M65 | `Basic` in a pipeline nested by a transport that calls `send`: a walk whose page 2 is on another origin, and a redirect to another origin | Page 2 carries the login today and does not once the options travel on the request; nested by `asTransport()` it never did. The redirect's target gets the login either way, and under `asTransport()` does not | CD-17 |
| M66 | CD-9, CD-10, CD-11, CD-28's helper and CD-33's table, built whole from these words in a clean checkout, with their tests | 49 main files, about 1,030 lines in and 850 out; about 1,400 lines of new tests. 120 existing tests in 28 classes of `sdk-core` change, 12 in the OkHttp transport and 11 in the JDK one. Then every module's suite, Lincheck, `r8Run`, ktlint, detekt, `apiCheck` and the allocation gate pass, at 8 to 16 bytes more a call. The JDK 21 suites and the coverage floor were not run. Of about 45 planted defects, those no test caught have a row in the plan now | CD-9 to CD-11 |
| M67 | A `CALL` hook whose nested `send` runs out of its own 100 ms, in a call with no timeout | By the type alone: `CallTimeoutException: Call deadline exceeded`. With the call asked: a `TransportException` that is not retryable. Of 1,370 tests, only those that throw a made-up `DeadlineExceededException` change | CD-9 |

The allocation gate passes on every one of these trees. The last costs 16 to 24 bytes a call more than today, inside the
gate's margin.

The signatures of CD-10, CD-11, CD-13 to CD-18, CD-22 and CD-29's `PermitClock` were compiled and called from Kotlin
and from Java 8 (`-Xlint:unchecked -Werror`): inference works for a lambda strategy and for a typed-envelope page, a
mapper may mix `value`, `skip` and `done`, and no overload of `RequestBody.create`, `Serde.decode` or `send` is
ambiguous. What the last review changed was compiled and called again: a mapper as Kotlin's trailing lambda and in both
Java forms, `new TransportException("x", io)`, and try-with-resources over a `close` that declares nothing. From Java,
`withQueryParameter(request, "cursor", null)` throws a `NullPointerException` at that line.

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
`OpenEnumModule.kt` guard other things and stay.

**2.0 is the minimum, and a 1.7 application notices (M49).** The SDK logs key-value pairs, which 1.7 has no API for.
Gradle raises an application's 1.7 to 2.0, which silences a 1.7 binding such as Logback 1.2; Maven keeps a pinned 1.7.
So the README, the support matrix and §9 say "2.0, with a 2.0 binding: Logback 1.3 or later, or `log4j-slf4j2-impl`",
and `ClientLogger`, when the first one is constructed, looks for the 2.0 API and fails with an `IllegalStateException`
that says the same, in place of a `NoSuchMethodError` at the first log line.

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

- **State is one `AtomicReference<IoProvider?>`.** `provider` is what it holds, or the built-in one. `installProvider`
  is one CAS from `null`: a no-op for the same instance, an exception for another. Nothing is resolved, so there is
  nothing to cache wrongly and #310's race cannot exist. The warning for an install after first use goes with it
  (`SEAM-8`): it guarded against two providers meeting in one call, and their buffers work together, each copying from
  the other.
- **`internal object JdkIoProvider : IoProvider`** is new, in `io/`, with `SegmentBuffer : Buffer` (a deque of 8 KiB
  segments, `Long`-sized) and one buffered source and one buffered sink over the primitive `Source`/`Sink`; the
  `InputStream` and `OutputStream` factories adapt to those two. Moving bytes from one `SegmentBuffer` to another hands
  over whole segments (M28); any other `Buffer` is copied in `IO_CHUNK_BYTES` slices. It sets no timeout and never
  reads the interrupt flag (`IO-40`). `close()` marks a buffered source closed and leaves its segments alone, as another
  thread may be reading them.
- **A buffer keeps one segment it drained and fills it again,** and a sink passes on whole chunks, keeping the rest.
  Moving a gigabyte then allocates about a megabyte at most (M46). The allocation gate cannot see this, as its
  transports move no bytes, so `JdkIoProviderTest` holds it with `ThreadMXBean.getThreadAllocatedBytes`.
- **One contract, two providers.** The provider tests of `sdk-io-okio3` become an abstract `IoProviderContract` in the
  test kit, run by `JdkIoProviderContractTest` (`sdk-core`) and `OkioIoProviderContractTest` (`sdk-io-okio3`). It holds
  the source, sink, buffer and transfer tests of M20's five files. Those files also hold tests of `Io`, which go to
  `IoTest`; tests of request bodies, which go to `sdk-core`'s body tests; and tests of the members CD-4 deletes, which
  go. Three rules are easy to miss: using a source, sink or stream after `close` throws `IOException`, never
  `IllegalStateException`; a `Source` that returns 0 for a non-zero `byteCount` is refused with an `IOException`
  instead of being read again forever; and writing more than the source holds throws `EOFException` before anything
  moves, which `OkioBuffer.write` and `OkioBufferedSink.write` do not do today (#311, M30).
- `sdk-io-okio3` stays as an opt-in install. `OkioIoServiceProvider`, its `META-INF/services` file and its keep rule go.
  An application that has it, or a provider of its own, on the classpath moves to the built-in one unless it calls
  `Io.installProvider`; the README's quick start drops the dependency, and §9 lists the change.
- The `sdk-core` tests stop installing Okio (`git grep -lE 'installProvider|installIoProvider' -- 'sdk-core/src/test'`
  lists them), so the whole suite exercises the built-in provider, and `sdk-core` drops
  `testImplementation(project(":sdk-io-okio3"))`.

*Rejected:* a provider parameter on the pipeline builder. `RequestBody.create` and `Response.buffer` run with no
pipeline in reach, so two providers could be active in one call. And #474's option A, `java.io` streams at the body
seam, which its comment calls the likely direction: `peek` and the logging preview look ahead in a body without
consuming it, which `InputStream` offers only through mark and reset, the mechanism behind #240. The maintainer chose
option B on 2026-12-30.

*Also rejected:* dropping the seam now that a provider is built in, `IoProvider`, `installProvider` and `sdk-io-okio3`
with it. That would leave less to maintain, but an application could no longer supply its own stream implementation. The
maintainer kept it on 2026-12-30, so `IoProviderContract` holds both providers to one behaviour.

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
`forEachEntry()` go. The five public constants that hold a collection are wrapped too: from Java,
`ClientLogger.DEFAULT_MDC_KEYS.add(…)` and `Status.CANONICAL.set(…)` change the whole JVM today. One table-driven
`CollectionAccessorsTest` holds every public `List`, `Set` or `Map`, method or static field, and fails when one in
`sdk-core.api` is missing from its table. The allocation gate also fails a scenario that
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
| `QueryParams` | `{page=***, api-version=2}`: a value only for a name `UrlRedactor` allows. It carries form fields now (CD-15), a `client_secret` among them |

`Response` drops its generated equality and compares by identity. `Request` keeps its hand-written equality, and
`Headers` and `MediaType` get one by value to replace the generated one, as `HTTP-13` and `HTTP-23` require; CD-20
relies on it.

**CD-8 — A value is checked where it is built.** Each row fails with `IllegalArgumentException` and never echoes a
secret.

| Issue | Rule |
|---|---|
| #256 | All three public `Request.Builder.url` overloads require `URL.toURI()` to succeed, so no transport meets a URL its client cannot parse. A scheme or port it cannot address is still `canSend`'s answer. See below |
| #295 | `Request.Builder.headers(Headers)` checks every value again with the outbound rule, the fix the issue suggests, so a response's `é` cannot be forwarded. Removing it first lets the rest pass. `addInbound` stays public, as a third-party transport needs it (`TRANSPORT-14`) |
| #295, #482 | `addInbound` rejects a name with surrounding whitespace instead of trimming it |
| #296 | `ETag.parse` checks every character inside the quotes, and accepts ASCII `etagc` only, as an obs-text tag could never be sent back. `strong("")` becomes legal, as RFC 9110 §8.8.3 allows it and `parse("\"\"")` returns it |
| #298 | `length <= fileSize - offset`. The `FileRequestBody` constructor and each factory over a `Path` declare `@Throws(IOException::class)` |
| #300 | `MediaType.of` requires the type, subtype and parameter names to be tokens, and rejects two names equal after lower-casing. `parse` keeps the first of a repeated parameter and skips one it cannot read, as the WHATWG MIME parser does: no `=`, a name that is empty or no token, an empty value (`x=` and `x=""` alike), or a value a header may not carry. So a stray parameter does not cost the response its charset. `of` rejects each of these, an empty value included, so whatever it builds reads back equal, and `parse` ends in it. Four rows of `MediaTypeTest` that expect a failure are reversed. The `isHeaderUnsafe` wrapper and the constructor's unused default go (#342) |
| #349 | `Method.token` is deleted; it always equals `name` |

**Who may skip the URL check.** The engine's own rewrites must not fail: `OutboundSecretFilter` strips secrets and never
throws (`TRUST-3`). They call `@JvmSynthetic internal fun rewrittenUrl(url: URL)` on the builder, which only sets the
field; `ApiKeyAuthenticator.stampQuery` is the other caller. Redirect targets and page links need nothing new:
`UrlResolver.resolveHttpTarget` already refuses a URL that `URI` rejects before a request is built from it.

**The guards against malformed authorities all stay, and so do most of their tests.** `toURI()` reads the URL's printed
form, so it accepts an object whose host is `api.example.com` and whose text leads to `evil.example` (M50), one with no
host, and any scheme. Only the eight transport tests whose URL the check refuses (M25) become `RequestTest` rows,
"refused, and the message quotes no secret". The rows for two hosts, no authority, a fused path and a foreign scheme
stay in `JdkUrlFailureRedactionTest` and in the contract. In `sdk-core` the 16 tests build their input with
`rewrittenUrl`. The transports still differ in what they send: OkHttp resolves dot segments and writes `'` in a query as
`%27`.

`QueryParams` stores its pairs in order (#301): `private val pairs: List<Param>`. `entries()` returns
`List<Map.Entry<String, String>>`, one per pair. `set` replaces the first occurrence in place and drops the rest, as
`PAGE-23` already does for a URL. Equality is list equality, so it matches `encode()` (`HTTP-30`).
`QueryParams.parse("a=1&b=2&a=3").encode()` returns its input. `parse` of a blank string returns `EMPTY`, as its KDoc
and `HTTP-31` say; today `" "` becomes a parameter named `" "` (#350).

## 5. Errors

**CD-9 — One unchecked root for callers; `IOException` stays the SPI's language (#449).** New package
`org.dexpace.sdk.core.errors` (it also finishes #470):

```
SdkException : RuntimeException                  abstract; the one type to catch; `mayHaveReachedServer`
├─ HttpException(response: ErrorResponse)        open; the server answered
│  ├─ ClientErrorException                       open; every 4xx, including codes with no class of their own
│  │  └─ BadRequest, Unauthorized, Forbidden, NotFound, MethodNotAllowed, RequestTimeout, Conflict, Gone,
│  │     PayloadTooLarge, UnsupportedMediaType, UnprocessableEntity, TooManyRequests   (…Exception, open)
│  └─ ServerErrorException                       open; every 5xx
│     └─ InternalServerError, BadGateway, ServiceUnavailable, GatewayTimeout           (…Exception, open)
├─ TransportException                            no usable answer: connect, TLS, reset; `isRetryable`
├─ CallTimeoutException                          RequestOptions.timeout ran out
├─ CallCancelledException                        cancelled or interrupted; never retry
└─ SerdeException                                stays in `serde`, with its two subclasses

on SdkException and NetworkException:  @get:JvmName("mayHaveReachedServer") public val mayHaveReachedServer: Boolean   // true unless known
each of the three wire types:  @JvmOverloads constructor(message: String?, cause: IOException, mayHaveReachedServer: Boolean = true)
```

The three wire types are final siblings, so `catch (TransportException e)` cannot catch a cancelled call; the root's
constructor is internal. `TransportException.isRetryable` is what Retry would say of its cause: `false` when a failure
in the cause chain says so. A caller's own retry can so leave out an untrusted certificate or a refused permit.

`mayHaveReachedServer` says whether re-sending a non-idempotent request could repeat its effect. **It is a fact about
the call, not about its last attempt** (M34): Retry re-sends a POST with a replayable body, so attempt 1 can time out
after the server took the payment and attempt 2 be refused. A call can also run out of time while it waits to try again
after two refusals, which is safe to repeat, so all three wire types carry an answer. It sits on `SdkException`, where
`catch (TransportException | CallTimeoutException e)` finds it too; an `HttpException` and a `SerdeException` say
`true`, the safe answer, but for the `SerializationException` of `toRequest` (CD-17) and of `RequestBody.encoded`
(CD-15), which fail before there is a request to send.

**It is `true` unless it is proven that nothing was sent.** `Call` derives it as `sentElsewhere || openAttempts > 0`, by
one rule at each level (M61):

- **An attempt is open from the moment it reaches the transport,** one still running when the call is cancelled
  included. It is open on its own call and on every call above it, up to the first side call, since a parent may end
  first: a hedge to a backup can hold the payment while the main send is refused. The count is atomic, as a fork's
  thread writes it, and leaves out the shared `Call.NONE`. An attempt is taken back, on the same calls, only when it
  fails with a `NetworkException` that says `false`, in the two functions that classify a transport's failure,
  `runTransportExecute` and `Suspensions.classifyStageIo`. `emitAttemptFinished` would not do, as an asynchronous
  attempt with no event sink never reaches it (M38).
- **Only a transport can prove it.** CD-33's table says `false` where a transport calls the public
  `TransportFailures.classify` or `classifyAsync` about its own connecting. The engine looks at what a transport let
  through raw by an internal form of the two that never does: a `ConnectException` there may be from a hook's own
  client, in a nested pipeline whose server had answered.
- **An interceptor can send the request some other way** (M52). `sentElsewhere` is set, and stays set, when one ends
  with a response, or with any failure but two: the very one its last `proceed` threw, with nothing suppressed on it
  since; and one that says `false`, as everything suppressed on it does. This is asked before `callUserCode` converts
  the exception, and it goes up to the calls above in the same way.

A backup that is refused as well therefore leaves the answer `false`, while a foreign client's timeout or a new
`IOException("both failed")` makes it `true`. One case stays out of reach: an interceptor that hides a send it made
through another client or another pipeline's `send`, by swallowing its failure or leaving it to run. The KDoc of
`Interceptor` says to send with `backup.asTransport().execute(request, chain.call)`, which counts by itself, or else to
add the hidden failure as suppressed.

**Everyone sees the call's answer, not the attempt's.** Before `Chain.proceed` throws and before a `FailureHook` is
handed a failure, and again in `normalizeCallFailure`, which every call that fails ends in, one function sets the flag
on a `NetworkException`, or on an `SdkException` that passes through, when the call may have reached a server by then.
Without that, the interceptor that fails over to a backup reads `false` after a timeout and a refusal, and pays twice.
It uses a `@JvmSynthetic internal` setter and makes no copy, so the exception keeps its class, its `isRetryable` and
what is suppressed on it (M53). The KDoc of `NetworkException` says to create one per failure, as an instance thrown
again keeps its `true`.

`XCUT-4` keeps transport errors in the I/O family "so existing I/O catch sites keep matching"; this gives that up on
purpose, for callers only.

**The SPI keeps `IOException`.** `NetworkException`, `DeadlineExceededException` and `RetryClassifiable` move from
`http.response.exception` to `client`, beside `TransportFailures`, which creates them. `NetworkException` gains two
constructor parameters, `isRetryable: Boolean = true` and `mayHaveReachedServer: Boolean = true`. `rebuildFailure` in
`BearerTokenCache.kt`, which copies a failure several calls shared, copies both; with the defaults, a certificate
failure at the token endpoint would be final for one waiting call and retried by the rest.

**The boundary is two functions in `client/WireFailures.kt`:**

```kotlin
/** Leaving the SDK: what a caller sees. The fast path that has no call passes null, never Call.NONE. */
internal fun IOException.toSdkException(call: Call? = null): SdkException {
    val reached = call?.mayHaveReachedServer ?: (this as? NetworkException)?.mayHaveReachedServer ?: true
    return when {
        this is DeadlineExceededException && call?.isCallDeadlineExceededNow() != false -> CallTimeoutException(message, this, reached)
        reportsCancellation(call) -> CallCancelledException(message, this, reached)
        else -> TransportException(message, this, reached)
    }
}

/** The type alone never decides (RETRY-24): a hook's nested send may run out of its own time, above and here. */
internal fun IOException.reportsCancellation(call: Call?): Boolean =
    this is InterruptedIOException && this !is SocketTimeoutException &&
        (call?.isSelfOrAncestorAborted() == true || (call?.isAsync != true && Thread.currentThread().isInterrupted))

/** Entering the engine: a caller-side failure thrown by user code turns back into the IOException it carries. */
internal fun Throwable.wireFailure(): IOException? = when (this) {
    is IOException -> this
    is TransportException, is CallTimeoutException, is CallCancelledException -> cause as? IOException
    else -> null
}
```

**Leaving the SDK** (`toSdkException`). It is the last step, after every `closeSuppressing`, so that what those attach
stays on the `IOException`:

| Exit | Where |
|---|---|
| `HttpPipeline.send`, and `send` of the two side senders (`SideSender`, `FetchBoundSender`) | Around the call to the driver, which hands `toSdkException` its `Call`. The check a fast path makes before it sends has no call to ask, so it builds its exception itself, with `false` |
| The futures of `sendAsync` on those three | `CallFuture` fails its future at five places; all go through one private `fail(error)`, which converts when the future was started for a caller. `AsyncDriver.start` takes that as a parameter |
| The handler overloads of `sendAsync` | `normalizeHandlerError` in `Sender.kt` |
| `FetchBoundSender`'s two "Token fetch cancelled" failures | Where they are raised, before any driver runs, as a `CallCancelledException`: there is no call to ask |
| `Response.decode`, `Response.throwOnError`, `HttpException.from`, `ErrorResponse.read` | In the function |
| `Response.close`; `ParsedResponse.close` and `value`; `ResponseBody.string` and `bytes` | In the function. The engine's own closes, `closeSuppressing` and `closeQuietly` of a `Response` included, go through an internal `Response.closeBody()`, which still throws `IOException` |
| `Paginator`, `AsyncPaginator` | Where the iterator, or the future, hands out the walk's failure |
| A future that fails outside a driver: `AsyncDriver.capturing`, `ClaimableFutureTask` behind the default `sendAsync`, the handler's hand-off, `AsyncPaginator`'s own failures | There. A foreign `CancellationException` becomes a `TransportException` |
| `EventStream` | Its reads and its `close`. A read that fails because another thread closed the stream is a `CallCancelledException`, or a loop that reconnects on a `TransportException` would reopen a stream the application closed |

`Sender.send` and the members of the `Response.close` row lose `@Throws(IOException::class)`. Without that row
`try (Response r = sender.send(q)) { … } catch (SdkException e) { … }`, the first Java code most people write, does not
compile. A hook may still call those members: `callUserCode` turns the exception back. The KDoc of `Chain.proceed` and
`Call.sendSubrequest` says the reverse for plugin code: they fail with a `NetworkException`, never a
`TransportException`, so a `catch` of the latter around them never matches.

**Entering the engine** (`callUserCode`, one inline helper, inside `BlockingRegions.run` where there is one, which
looks for an `InterruptedIOException`): the engine's calls to `RequestHook.onRequest`, `ResponseHook.onResponse`,
`FailureHook.onFailure`, `Interceptor.intercept`, `HttpTransport.execute` and `executeAsync`, the four `Authenticator`
members, and `TokenCredential.getToken` and `getTokenAsync`. The transport is on the list because a wrapping transport
may call a `Sender`, and so may a request body, whose exception leaves OkHttp through `execute`. A stage that fails
later is converted once, in `Suspensions.mapStageThrowable`, and in `BearerTokenCache` where it reads a failed token
stage. Without these, user code whose nested send fails on the network would end the call after one attempt (M17).
`getToken` is converted for a reason of its own: the cache decides from the type of a failed fetch whether the other
waiting calls may fetch again.

**Unchanged:**

- `asTransport()` never converts, being an SPI implementation. Its `Call.NONE` branch calls `sendAsync` today, so
  `HttpPipeline` gains an internal entry both share.
- Hooks still receive and return `IOException`, and `Call`'s waits and `sendSubrequest` still declare it: plugin API.
- Streaming a body by hand is I/O and declares it: `ResponseBody.source()` and `close()`, `Response.buffer` and `peek`.
- A runtime exception from user code still ends the call after one attempt (`SD-23`, `PLUG-16`), which is why #249's
  other scenarios stay declined.
- A mistake in the caller's setup stays an `IllegalStateException` or `IllegalArgumentException`: a scheme with no
  authenticator, a credential over plain HTTP, a call from an event loop. What a *server* can cause does not. A redirect
  that would drop to HTTP or re-send a one-shot body, and a page walk that does not advance (CD-20), throw a
  `NetworkException` that is not retryable, over a `ProtocolException` with today's message, so a caller gets a
  `TransportException`.
- Retry's own predicate and delay function are not on the entry list. Neither may throw `IOException`, and a request
  sent from inside one is a mistake.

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
is `HTTP 404 NOT_FOUND: GET https://h`, without the path: some APIs put a token or an address there, exception messages
reach logs that the SDK's redaction does not, and an error tracker groups by message. The path is in `response.url`.
**Every exception message built from a URL follows this rule:** the method where it is known, and the origin.
`UrlRedactor` keeps paths, so "redacted" alone would still print a bot token. An internal `UrlRedactor.origin(url)`
replaces `redact` in the messages of `Request`, `UrlSyntax`, the operation assembler and both transports'
`RequestAdapter`, and serves the new ones of CD-8, CD-12, CD-20 and CD-25; CD-8's refusal also names the position of
the offending character. Log fields keep the redacted URL, whose rules the caller sets.

One read past the cap tells a body that is over it from one that just fits. `from` leaves a 2xx it refuses open, as the
caller's to close. When reading the error body fails, the bytes read so far are kept, `isBodyTruncated` is `true`, and
the failure, held in an internal `bodyFailure`, is added to the `HttpException` as suppressed: the 404 is the news, not
the broken body. A close that fails after the whole body was read is suppressed too, and the body does not count as
truncated. A cancellation is the exception to that rule: it ends the call, so it surfaces as `CallCancelledException`
with the response closed. The exception's type cannot tell (`XCUT-2`): cancelling a call aborts the exchange, and the
read then fails with an ordinary `IOException`. So `HttpErrorMapping` hands its `Call` to an internal overload of
`from`. When the call or an ancestor is aborted, it throws `call.selfOrAncestorAbortException(readFailure)`, which is
the deadline's error when the deadline did it; the engine would map a plain read failure only for a cancellation. When
`reportsCancellation` (CD-9) says so, it rethrows the read failure. That second sign is needed too, since an
interrupted caller reads the body in no blocking region, before anything marks the call. The public forms have no call
and use the second sign alone. A virtual-machine error or a runtime exception from the body propagates, the response
closed.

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
and the target type; a read failure throws `TransportException`; a serde that returns `null`, as a thin adapter over
some codecs does for the document `null`, throws `DeserializationException` too, before the `null` reaches a non-null
type; otherwise the value. Emptiness is read with `isExhausted()`, never from `contentLength()`, which is `-1` for a
chunked body. The KDoc says that a codec's message may quote values from the body.

It replaces `Response.deserialize` and the four `jsonHandler`/`jsonSuccessHandler` functions of `sdk-serde-jackson`.
Decoding a 404's JSON into the success type was never a correct result, so no status-blind variant remains.
**`ResponseHandler.string()` and `discarding()` follow the same rule** and throw `HttpException` outside 2xx. Today
`discarding()` reports a deleted pet for a 404. The `successOnly` wrapper `docs/codegen` tells a generator to write is
then not needed.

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
        @JvmStatic public fun <T : Any> parameterized(raw: Class<in T>, vararg arguments: TypeRef<*>): TypeRef<T>
    }
}
public inline fun <reified T : Any> typeRef(): TypeRef<T>
```

- The capturing constructor requires `javaClass.superclass === TypeRef::class.java`, which rejects M12's input instead
  of capturing the wrong argument.
- `of` rejects a class with type parameters and names `listOf` and `parameterized`; `parameterized` checks the
  argument count. `of` boxes a primitive class, which is what `Int::class.java` is in Kotlin: a `List<int>` would decode
  `[1,null]` to `[1, 0]`.
- **`sdk-core.pro` keeps what a captured token needs in a shrunk app (M42):** `-keepattributes Signature`, and
  `-keep,allowobfuscation,allowshrinking` for `TypeRef` and for `class * extends org.dexpace.sdk.core.serde.TypeRef`.
  `ShrinkSurvivalApp` decodes a captured `List<…>`, since `TypeRef.of` works without the rules.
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
    /** Reads one value from [input] and does not close it; never returns null. What follows the value may stay unread. */
    @Throws(IOException::class) public fun <T : Any> decode(input: InputStream, type: TypeRef<T>): T
}
// facade class Serdes
public fun <T : Any> Serde.encodeToBytes(value: T, type: TypeRef<T>): ByteArray
public fun <T : Any> Serde.decode(bytes: ByteArray, type: TypeRef<T>): T
```

`Serializer`, `Deserializer`, the encode-into-buffer form, the `String` forms and the raw-class fallback are deleted: a
codec implements 2 methods in place of 10. A codec's own failure is a `SerdeException` subtype and a stream's failure
stays an `IOException` (`SERDE-9`, `SERDE-12`). `JacksonSerde` keeps `mapper`, `withDefaults()` and `create(…)`, and
loses its `TypeReference` overloads. Its unwrapping of a stream's `IOException` out of Jackson's `JsonMappingException`
moves over as it is (M24): without it, a body that dies inside a list would read as a decode error.

**What `JacksonSerde.encode` does with the type.** Encoding by the runtime class alone loses the type ids of a
`List<Pet>` (M8), and `writerFor(declared)` loses every field the declared type does not know (M41). The rule is the
value's own class, with its type parameters taken from the declared type:

```kotlin
private fun rootType(value: Any, type: TypeRef<*>): JavaType {
    val declared = mapper.constructType(type.type)
    val actual = mapper.typeFactory.constructSpecializedType(declared, value.javaClass)
    // A view class such as HashMap.values() does not name its element type; then the declared type is all there is.
    val holdsElements = declared.isContainerType || declared.hasRawClass(Iterable::class.java)
    val parameters = { it: JavaType -> it.findTypeParameters(declared.rawClass) }
    return if (holdsElements && !parameters(declared).contentEquals(parameters(actual))) declared else actual
}
```

It is written with `DefaultSerializerProvider.serializeValue(generator, value, rootType)`, on a generator made by
`mapper.createGenerator(output)`, which keeps the mapper's formatting settings, and told not to close its target. Not
through an `ObjectWriter`, which would turn on static typing for everything inside the root.

**`TristateSerializer` keeps type ids too (M58).** It writes a value by its runtime class alone today, so a PATCH with
a `Tristate<List<Pet>>` sends JSON the same serde cannot read. It becomes contextual, as `JsonFieldSerializer` is, with
the declared element type and that type's serializer for ids. **Both choose the type by `rootType`'s rule**, its
fallback to the declared type included: a `JsonField<Collection<Pet>>` holding a `HashMap.values()` loses its ids today
as well (M58).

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
- **`create(String, MediaType)` encodes in the charset the media type declares**, and in UTF-8 when it declares none.
  The separate `charset` parameter goes, as it let the bytes contradict the header. A character the charset cannot
  encode throws `IllegalArgumentException` instead of becoming `?`. So does a declared charset the JVM does not know or
  cannot encode with, `latin-1` for one: `MediaType.charset` is `null` for it, as for none, and falling back to UTF-8
  would send bytes the header lies about.
- `encoded` encodes at once, so a value that cannot be written fails before there is a request: its
  `SerializationException` says `mayHaveReachedServer = false` (CD-9).
- **`form` takes ordered, repeatable fields** and always encodes UTF-8, as the WHATWG URL Standard defines the format.
- **`toReplayable`** fails before the first write when `contentLength()` already exceeds the cap, and otherwise as soon
  as the cap is passed, with `BodyTooLargeException` (an `IOException` in `http.common` that declares itself not
  retryable). A cap below 0, or above what an array holds, is refused as `Response.buffer` refuses it, and
  `Response.buffer(maxBytes)` throws the same type past its cap. The method is final: `ObservedRequestBody` drops its
  override, as writing the copy already runs through the capture. Its three tests on the wrapped copy assert the
  captured bytes instead. A counting body (CD-32) is copied from the inside and the copy counted again, or the listener
  would hear the copying as an upload.
- `MultipartBody.Part` keeps `create(name, body, filename)` and `file(…)`, which delegates to it. `Part.serialized` and
  `Builder.addPart(name, value, serde)` go, as `Part.create(name, RequestBody.encoded(…))` says the same.
  `MultipartBody.newBuilder()` is the fold #344 gives, and the `@Throws` on private overrides go (#340).

*Rejected:* `openStream()`, #451's pull view. Its reason, the JDK transport buffering whole uploads, was fixed by #141,
and the pipe that remains is #481's. Two ways to emit one body is a contract every custom body can get wrong.

**CD-16 — Response bodies are never null, and say whether they repeat (#450, #452).** `Response.body: ResponseBody`,
defaulting to `ResponseBody.EMPTY` (zero length, replayable, `close()` does nothing). `ResponseBody.isReplayable()`
mirrors the request side: a replayable body returns a fresh source from byte 0 on every `source()` call; any other
returns the same source each time, as `HTTP-41` says. #450 asks for a second call to throw; that is declined, as
`HTTP-41` requires the opposite.

**`ResponseBody` loses its abort handle.** `Response`'s setter copies the handle onto the body for one reader, an event
stream opened over a body alone, and CD-22 deletes that way in. Without the field `EMPTY` holds no state and is safe to
share. Replacing a body must still move the handle to the new response, which `Response.Builder` does only for an
unchanged body and `peek` does by hand. One internal `Response.withBody(body)` now does it for `peek`, the logging
observer, CD-31 and CD-32. `buffer` closes the original first and then calls it, since a buffered copy must hold nothing
of the call.

Every `body?.` on a response stops compiling, as warnings are errors. The change has no deleted name to search for; the
compiler finds the sites, at least 65 in 16 files.

## 7. The rest of the core

### 7.1 Operations

**CD-17 — An operation gets the serde, and keeps its options (#466, #267, #413).**

```kotlin
public interface OperationRequest {
    public val method: Method
    public val pathTemplate: String                        // {name}: one segment; {+name}: may hold '/'
    public val options: RequestOptions get() = RequestOptions.EMPTY       // carried by the request, see below
    public fun pathParams(): Map<String, String> = emptyMap()
    public fun queryParams(): QueryParams = QueryParams.EMPTY
    public fun headers(): Headers = Headers.EMPTY
    @Throws(IOException::class) public fun body(serde: Serde): RequestBody? = null     // a file factory may fail
    public fun toRequest(baseUrl: String, serde: Serde): Request
}
// Request, and its Builder
public val options: RequestOptions                                    // EMPTY unless set; not part of equality
public fun options(options: RequestOptions): Builder
```

- **Passing the serde to `body` replaces #466's sealed `OperationBody`.** JSON is
  `RequestBody.encoded(serde, pet, PET)`, a form is `RequestBody.form(…)`, multipart is a `MultipartBody`: the factories
  already cover the four variants, with no new type and no mapping between them.
- **Metadata is `RequestOptions`**, which already holds the operation name, the security requirement, timeouts, retries
  and attributes, so `operationName` leaves the interface. No `retrySafe` flag: `maxRetries(0)` and the `Idempotency`
  plugin already say it.
- **The options travel on the request.** `toRequest` puts `options` on the `Request` it builds, `newBuilder()` keeps
  them, and every way to send merges three layers: the pipeline's defaults, the request's options, the call's. That is
  `send` and `sendAsync` of a pipeline and of the two side senders, `asTransport()` in both modes, and
  `Call.sendSubrequest`, whose parent's deadlines still bound it. So `sender.send(op.toRequest(baseUrl, serde))` is all
  it takes, with a handler, an executor or a paginator just the same, and nobody can drop an operation's
  `maxRetries(0)` or its security requirement by forgetting an argument (M56).
- **What the call adds travels too.** The engine puts the merged request and call options, without the pipeline's
  defaults, on the request it hands down. A pipeline nested in this one, by `asTransport()` or by a transport that
  calls `send`, then honours a call's `maxRetries(0)` as well (M62). So does the paginator's internal trust anchor
  travel: today, under a transport that calls `send`, page 2 on another origin is sent with the login of the first
  (M65). Nothing is copied when the call passes no options.
- **What the KDoc of `Request.options`, `Sender`, `Builder.defaults` and `Interceptor` must say.** They are read once,
  when the send starts, so a hook that sets them changes nothing in that call. They win over any pipeline default, a
  derived pipeline's included; a call's own option, or `remove(Retry.ID)`, overrules them. A decorator that fills in a
  default looks at `request.options` first. A request sent through *another* pipeline takes them along, `security`
  included, so a backup whose `Auth` has other schemes needs `newBuilder().options(…)`, or it fails with today's "No
  security alternative" error. A `Sender` that is no pipeline may not read them. The KDoc of `HttpTransport` adds that
  a transport nests a pipeline with `asTransport()`, which hands on whom the call trusts: one that calls `send` starts
  a new call at a redirect's target, and so logs in there (M65). `Request.toString()` does not print them.
- `toRequest` turns an `IOException` of `body` into a `SerializationException` with it as the cause and
  `mayHaveReachedServer = false`, as nothing was sent; one that `body` throws itself gets the same answer.
- `buildUrl` takes the shorter form #413 gives; both of the assembler's messages name the origin only (CD-11).
- **Paths.** A value must be non-empty in either form: an empty `{+path}` would address the collection above it. A
  `{name}` value is encoded as one segment. A `{+name}` value is encoded per segment, its `/` kept and everything else
  encoded; RFC 6570 would keep the other reserved characters too, but a `?` or `#` from a value would then end the
  path. `%` is always encoded, so a pre-encoded dot cannot pass. Then one check on the assembled path covers every way
  to build a dot segment, two parameters side by side included: no segment of the resolved template may equal `.` or
  `..`, a `%2e` in the template counting as a dot. Encoding dots would not help, since OkHttp resolves `%2e%2e` as
  well.

*Rejected:* handing the options over beside the request, by helpers or by a public `merge`. Helpers need a twin for
every overload of `Sender` and for each paginator, and without them a forgotten argument repeats a payment.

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
public fun Request.withQueryParameter(name: String, value: String): Request
public fun Request.withoutQueryParameter(name: String): Request
```

**Every page is sent with the initial request's options.** A strategy may build the next request from a link alone, and
a saved one carries none, which would send page 2 with the pipeline's default credentials and retry policy (M62). So
the walk puts the initial request's options under those of each request it sends, the first of `pagesFrom` included.

- **Deleted:** `PagedIterable`, `FirstPageFetcher`, `NextPageFetcher`, `PaginationOptions`, `PageResult`,
  `CloseablePages`, `PageWalker`, and `Page`'s `response`, `close` and four link properties. A strategy had to read the
  body inside `parse` anyway (`PAGE-5`), so the closeable page guarded a spent connection, and
  `for (Page p : paginator.byPage()) { break; }` leaked it.
- **A strategy may build any next request**, so a cursor in a POST body, a token header, offset/limit and `has_more` are
  each a lambda over `withQueryParameter` or `newBuilder()`, with no fourth built-in. The three built-ins stay.
- **`withQueryParameter` takes no `null`.** Removing the parameter for one, as today's internal helper does, turns
  `withQueryParameter(initial, "cursor", body.next)` into the first request when `next` is `null` on the last page, and
  the walk starts again from page 1 for ever.
- `CursorExtractor.extract`, `ItemsExtractor.extract` and `SseMapper.map` declare `@Throws(IOException::class)`: Java
  code that calls `serde.decode` in one does not compile otherwise.
- **The KDoc of `parse` and of `Page.request` says to build the next request from `initialRequest`.** `Page.request` is
  the request as sent: it holds the credential and the idempotency key of one call, and a server that knows the key
  answers a second POST with the first page. `Page.nextRequest`'s says to send it only through `pagesFrom`: sent on its
  own, its host would be trusted and get the caller's credentials. A caller who saves one saves its URL and body.
- **Typed envelopes come from subclassing:** `class ListPetsPage(r, val body: ListPets, next) : Page<Pet>(r, body.data,
  next)` gives `Paginator<Pet, ListPetsPage>`.
- `AsyncPaginator`'s constructor `(sender, initialRequest, strategy, executor)` stays. A blank cursor or link ends a
  walk as an empty one does (#315).
- **`pagesFrom` instead of a second paginator**, since trust is anchored to `initialRequest` (`PAGE-37`). Starting a new
  paginator from a saved foreign `nextRequest` would make that host the trust root. It prepares the request by the
  origin rules and throws `IllegalArgumentException` for one they refuse, or one with a one-shot body, rather than
  yield no page.

*Rejected:* #462's `Page.nextPage()` with an `AutoPager`. A page that can fetch holds the sender and the options, and a
loop over pages would have two owners of the page count, the origin rules and the close. What it was for, typed pages,
subclassing gives.

**CD-19 — Both paginators drive one `PageWalk`.** It owns the page count, the next request and the close:

```kotlin
internal class PageWalk<P : Page<*>>(initialRequest: Request, strategy: PaginationStrategy<P>, maxPages: Long, sender: Sender, start: Request) {
    var nextRequest: Request?; private set
    /** Parses and closes [response] on every path, then decides what follows it. */
    fun receive(sent: Request, response: Response): P
}
```

`prepareNextPageRequest` (origin rules, `canSend`) is unchanged. In `Paginator` an interrupted thread fetches no
further page, as `PageWalker` checks today: a sender that is no pipeline may not. `AsyncPaginator` has no such check
and gets none, since a pool thread's flag says nothing about the walk (`RETRY-47`). A null page from a Java strategy
fails inside the closing scope. `AsyncPaginator.Walk` keeps its trampoline and loses its page-close paths.

**CD-20 — A walk that does not advance ends or fails (#321, #319).** When the next request equals the one just sent, the
one the walk started from or the paginator's initial one: with no items, the walk ends, as some feeds repeat their last
cursor when drained. With items, the page is delivered, and asking for the page after it fails with a
`TransportException` (CD-9) naming the page number, since going on would repeat data forever. This sees no other
repeat. A cycle of several pages, or a cursor inside a body object that compares by
identity, still needs `maxPages`, whose default stays unbounded (`PAGE-10`). Two tests that prove `maxPages` with a
cursor that never moves, in `PaginatorCapTest` and `AsyncPaginatorTest`, move to one that does. An initial request with
a one-shot body is rejected in the constructor, and the message names `toReplayable(maxBytes)`.

**CD-21 — A walk rethrows a virtual-machine error (#603).** After failing its future it rethrows out of the executor's
task, as the engine does, so a fatal error is never only recorded in a future nobody may read. `fetchPage`, which turns
one thrown by `sendAsync` itself into a failed future, does the same. Two assertions in `ErrorExitCloseSweepTest` that
the walk must *not* rethrow are reversed.

### 7.3 Server-sent events

**CD-22 — One stream type that owns its response (#465, #304, #305, #309, #422, #423, #620).**

```kotlin
public class EventStream<T> : AutoCloseable, Iterable<T> {
    public val status: Status
    public val headers: Headers
    public val request: Request
    public val lastEventId: String?       // for a Last-Event-ID header; see below
    public val retryDelay: Duration?      // the last retry field, by the same rule
    public fun stream(): Stream<T>        // closing it closes this
}
// facade class ServerSentEvents
@JvmOverloads public fun Response.events(incomplete: IncompleteEvent = IncompleteEvent.DISPATCH): EventStream<ServerSentEvent>
@JvmOverloads public fun <T> Response.events(incomplete: IncompleteEvent = IncompleteEvent.DISPATCH, mapper: SseMapper<T>): EventStream<T>
public enum class IncompleteEvent { DISPATCH, DISCARD }

public fun interface SseMapper<out T> {
    @Throws(IOException::class) public fun map(event: ServerSentEvent): Result<T>
    // Result keeps Value, Skip, Done. The Java factories are value(v), <T> skip() and <T> done(), so no raw type
}
```

- **Merged into it:** `SseStream` (its close and read state machine moves as it is) and `TypedSseStream`. **Deleted:**
  `ServerSentEventListener`, `readServerSentEvents`, `readServerSentEventsAsIterable`, `sseStream`, `mapEvents`, both
  `SseStream.of`, `ServerSentEvent.isEmpty`, its `componentN` and `copy`, and Reactor's `ServerSentEventReader.toFlux`.
  `ServerSentEventReader` stays as the low-level parser that owns nothing. All streams share one logger (#423).
- The mapper is the last parameter, so Kotlin writes `response.events { event -> … }`, or `events(mapper = petMapper)`
  for an object.
- **The mapper sees the whole event.** `ServerSentEvent.joinedData` holds the lines joined with `\n`. A `null` result is
  rejected inside the scope that releases the response.
- **`lastEventId` is the last `id` that a handled event carried.** An event is handled when `next()` returns it, or
  when the mapper skips it or ends the stream with it. One without an `id`, such as a keep-alive comment, changes
  nothing, as WHATWG's dispatch step says; an empty `id` clears it to `null`, for which WHATWG sends no header. Three
  things do not move it, or a loop that stops there would resume past an event nobody saw: `hasNext()`, which may
  already have mapped the next event; the parser, which can hold several of one chunk; and an event the end of input
  cut off, even when `DISPATCH` delivers it; the reader tells the stream so through an internal flag. `retryDelay`
  follows the same rule. Both are `@Volatile`: the thread that reconnects need not be the one that read. **It starts as
  the `Last-Event-ID` header of `request`,** so a stream that drops before its first id does not lose the place the
  last one reached; it is `null` when no id was ever set or the server cleared it. An id may hold characters a header
  refuses, and the KDoc says so. It also says when to save the value: at the end of the loop body, after the
  application's own work on the event succeeded, not in a `finally`, since an event counts as soon as `next()` has
  returned it.
- **An event with neither `event` nor `data`,** a keep-alive comment or a bare `id`, is skipped without calling the
  mapper, and counts as handled. A mapper that decodes `joinedData` would otherwise fail on an empty text. Without a
  mapper `events()` returns it, and so do the Reactor and coroutines forms, as its comment or bare `id` can matter to a
  watchdog. Their KDoc, and that of `joinedData`, says to skip an event whose `data` is empty before decoding it.
- `SseResponses`' internal functions follow: `requireSseSuccess` goes, `hasBufferedEvent` takes an `EventStream<*>`,
  `abortExchange` stays. #465 also asks for typed async streams; a `Flux` or `Flow` over `serverSentEvents` maps with
  its own operators, so none is added.
- **`events()` throws `HttpException` on any status outside 2xx,** and refuses a 2xx that declares another
  `Content-Type` than `text/event-stream` with a `DeserializationException` naming it. Every line of a JSON or HTML
  body is an unknown field, so the loop would end cleanly having seen nothing; WHATWG fails the connection on both.
  Either way the response is closed. A header that cannot be parsed counts as another type; a response without the
  header is read. A 204 gives a stream with no events; the KDoc adds that WHATWG reads it as "stop reconnecting", so
  that a loop can. `newBuilder().setHeader("Content-Type", "text/event-stream")` opens one from a server that labels
  its events wrongly.
- An event has no size limit, as today and as `SSE-19` allows. The KDoc of `events()` says so; a fixed limit would cut
  off image and audio events, which are large by design.
- **#305:** an event cut off by the end of input is still delivered by default. The transports already fail a
  length-framed, chunked or HTTP/2 body that ends early, so a clean end usually means the server left out the last blank
  line. `DISCARD` gives the WHATWG behaviour for a close-delimited stream.
- The Reactor and coroutines `serverSentEvents(…)` build on `EventStream` and gain a last parameter `incomplete`, as
  does `ServerSentEventReader`'s constructor, so every way in offers #305's choice. A `Flux` or `Flow` has no
  `lastEventId`; its reader takes `event.id`. For a response outside 2xx both adapters call `events()` where
  `requireSseSuccess` stands today, on their scheduler or executor, and keep the claim flag and `abortExchange`.
  `events()` reads up to 1 MiB of error body before it throws: called while the response is only being wrapped, it would
  do so on whichever thread completed the send, with nothing to cancel it.

### 7.4 Authentication

**CD-23 — Digest stays, as an authenticator; the unused layer around it goes (#464, #215, #251, #288, #289, #290,
#351, #352, #354, #358, #359, #363).**

Which option serves users best? A working Digest. Services that ask for it exist, MongoDB Atlas's admin API keys among
them, and nobody can use it through this SDK today. The `Auth` slot sends credentials over HTTPS only (`AUTH-28`),
which leaves out a device on plain HTTP; the KDoc says so. The tested RFC 7616 arithmetic is written; what is missing
is about 150 lines joining it to the `Authenticator` interface, which did not exist when #215 and #464 were filed. What
users gain nothing from is the parallel layer.

**Deleted:** `ChallengeHandler`, `AuthorizationHeader`, `BasicChallengeHandler`, `CompositeChallengeHandler`,
`DigestChallengeHandler`, `ProxyOptions.challengeHandler` and both transports' warnings about it.
`HttpBasicAuthenticator` already does Basic, and neither transport runs a custom proxy handshake: `java.net.http` has
no hook for one, and an OkHttp user who needs it passes a client with their own `proxyAuthenticator`. That makes #290
moot.

**No choice of scheme by what the server offers,** which #215's composite made. A `SecurityRequirement`'s alternatives
are tried in order and the first whose authenticators are registered is used, before anything is sent. Falling back to
Basic because a 401 asks for it would let whoever answers choose to receive the password itself. An API's scheme is
known when its client is written; the samples show Basic and Digest, each on its own.

```kotlin
public class HttpDigestAuthenticator(override val scheme: String, username: String, password: String) : Authenticator
internal enum class DigestAlgorithm { SHA_256, SHA_256_SESS, MD5, MD5_SESS }   // in order of preference
```

The order is fixed, strongest first, and the enum becomes internal: nothing asks for a preference list, and an overload
can add one later. `DigestAlgorithm.parse` searches `entries` by wire name (#358).

- `authenticate` stamps the origin's current session with its next count, or leaves the request alone when there is
  none. The first call to an origin costs one 401; later calls send credentials up front, as RFC 7616 §3.6 advises, so
  a one-shot body works from the second call on, while the server still accepts the session's nonce. `nextnonce` is not
  read, as an `Authenticator` only sees 401s, so a server with one-time nonces costs one 401 a call and cannot take a
  one-shot body: a documented limit.
- `onChallenge` picks the usable Digest challenge with the strongest algorithm; ties go to the first in header order.
  It returns `null`, leaving the 401 to the caller, when none is usable, or when the credentials are known to be wrong.
  The new challenge is kept for the next call either way.
- **When are they known to be wrong?** When the rejected request already carried a Digest `Authorization` for the same
  realm, the server did not send `stale=true`, *and this origin has not accepted them for the realm*. RFC 7616 §3.3
  reads such a 401 as a wrong password, and trying again brings a lockout nearer. But a server that never saw the
  nonce, another node of the site or the same one after a restart, answers just like that (M55). So `AuthStage` tells
  the authenticator, through `internal interface CredentialOutcome`, how a request that carried its header ended. The
  answer to a replay marks the realm accepted, whatever its status, unless it is a 401, which takes the mark away. A
  request that carried it up front marks it with a 2xx or 3xx. Counting successes alone would refuse 72 of 200 right
  passwords where the API answers 404 or 409, and one mark per origin would let a second realm wipe out the first's
  (M63). Another realm on the same origin is still tried. A site that sends every single request to any node, a replay
  included, defeats Digest itself; the KDoc names sticky sessions. It also says that a public path which ignores the
  header and answers 200 up front counts as an acceptance, so a wrong password then costs one try more per call.
- **A challenge is unusable** when it lacks a realm or nonce, offers only `auth-int`, names an unknown algorithm, is a
  `-sess` algorithm with no `qop` (#288), or needs a username or password that ISO-8859-1 cannot encode while not
  offering `charset=UTF-8` (#251). So is one whose realm, nonce or opaque holds a character a request header may not
  carry, or that together exceed 4 KiB. **An unusable challenge never becomes a session:** stamping
  that nonce would throw before every later request to the origin, so no 401 could come to replace it (M44).
- Two WARNs tell a failure's cause, neither naming a secret: `http.auth.digest_challenge_unusable` with the reason, when
  no challenge is left, and `http.auth.digest_credentials_rejected`. Each is logged when it differs from the last one
  for that origin, and at DEBUG otherwise, so a misconfigured client does not log once a call.
- A username that is not ASCII is sent as `username*=UTF-8''…` (RFC 7616 §3.4). When the challenge has `userhash=true`,
  `username` is instead the hash of `username:realm`, with `userhash=true` beside it (§3.4.4); a server that wants it
  may refuse the plain name, which would read as a wrong password. With `charset=UTF-8`, username and password are
  normalised to NFC before hashing, as §4 asks.
- **The `uri` signed is the target sent (M33).** Today's code signs `rawPath`, which keeps an `é` that both transports
  percent-encode; the header is then refused as invalid. `authenticate` and `onChallenge` rewrite the request's URL
  with `rewrittenUrl` to the one spelling both transports send unchanged, and sign that: characters above U+007E as the
  octets of their UTF-8, `'` in the query as `%27`, dot segments resolved, `%2e` counting as a dot, an empty query
  dropped.
- A server that insists on a rising count refuses calls that overtake each other (M32). One replay may lose that race
  again, so the KDoc says to limit concurrency towards such a server.
- **Counts (#289)** live in `internal class DigestSessions`: one access-ordered LRU map under a `ReentrantLock`, from an
  origin to its newest sessions, 256 origins of 16 sessions each. A server that alternates a few fixed nonces across
  backends keeps one count per nonce, and no origin can push out another's. Two maps, the first version, let the session
  in use age out of the one that is searched when its nonce is offered again.
- **One client nonce per session.** For a `-sess` algorithm, RFC 7616 §3.4.2 derives the key from the client nonce of
  the session's first request. Today's code draws a new one for each request while the count goes on, so a server that
  keeps the key rejects the second. A session draws its client nonce once, 128 bits from `SecureRandom`. When its nonce
  is offered again, the new session shares the old one's counter, the same `AtomicLong`, and its client nonce, and
  derives the key afresh: a device with one fixed nonce may ask for another realm.
- Hex is Kotlin's `toHexString()`; the header is built with `HttpSyntax.quote`. The KDoc says to list Digest after an
  authenticator that changes the URL, such as an API key in the query, as the `uri` is signed.

**CD-24 — The challenge parser follows the grammar (#286, #287, #357, #516).** Empty list elements are skipped inside a
challenge. When no token can be read where an auth parameter or token68 is due, token68 is tried before giving up, so
`Negotiate /w8AAA==` parses. Two rules close what those leave open (M59). Empty elements are also skipped between the
scheme and its first parameter, and after a comma `token BWS "="` always belongs to the current challenge, so `Digest ,
realm="x"` is one challenge. And a token68 has at least one character before its `=`, or what follows one would read as
a challenge of its own. `parse` takes the loop #357 gives, and its other changes but one: `readTokenOrQuotedString`
becomes one line, and the capacity constant, the guard in `readQuotedString` that cannot fail and the copy of the
length go. Its one-line `linkedMapOf(…)` no longer fits, since the first parameter may come after empty elements. The
list may be split over several field lines, even inside one challenge, so the three callers get the values joined with
`, ` from one internal `Response.challenges()`. When the joined text ends inside a quoted string, each line is parsed
alone instead, or one server's open quote would swallow the next line's challenge. A seeded generator covers every
spelling RFC 9110 allows, split lines included, and the same generator drives `MediaType` and the bearer eviction.

**CD-25 — Client credentials ship; the cache stays where it is (#463).**

```kotlin
public class ClientCredentialsGrant private constructor(…) : TokenCredential {
    public class Builder : SdkBuilder<ClientCredentialsGrant> {
        tokenUrl(String)                       // must be https
        clientId(String); clientSecret(String); serde(Serde)
        clientAuthentication(ClientAuthentication)   // BASIC (default) or REQUEST_BODY
        parameter(name: String, value: String)       // e.g. audience; refuses the names the grant writes itself
        defaultLifetime(Duration)                    // default one hour; positive, and what an Instant can hold from now
        clock(Clock)
    }
}
```

It posts `grant_type=client_credentials`, the request's scopes joined by spaces as `scope`, left out when there are
none, and the extra parameters, through the sender it is handed. It decodes a `Map<String, Any>` with the given serde,
which the KDoc of `serde(…)` says it must support, and requires the token type `Bearer` in any letter case (RFC 6749
§5.1). `BASIC` follows RFC 6749 §2.3.1: both parts are form-encoded before Base64. `getTokenAsync` keeps its default.

- **`expires_in` is a JSON number or a string of digits,** as some servers send it, counted from just before the request
  was sent. When it is missing, `defaultLifetime` applies; so it does for any other value, one that is not positive or
  that an `Instant` cannot hold included, with one WARN. RFC 6749 §5.1 lets a server leave it out and document a
  default. A token taken to live for ever is replaced only after a 401 with a `Bearer` challenge, and many APIs answer
  an expired token with no `WWW-Authenticate` at all: every call would fail until the process restarts.
- **A response that cannot be read fails without quoting it.** Jackson's message holds the text it could not parse,
  which may be the token, and the cache logs a failed refresh with its cause. The `DeserializationException` names the
  token endpoint's origin and the missing or wrong field; the decoder's exception is neither its cause nor suppressed.
- A 4xx is an `HttpException`, a 401 included. Its `response.url` is what tells it from the API's own 401, and the KDoc
  says so.

**A token endpoint on another origin needs `addTrustedOrigin` with `BASIC`.** `SD-52` refuses a side request that would
carry a registered secret header to an untrusted origin. That refusal is loud and names the fix; the builder's KDoc says
it first, and adds that the origin is then trusted with every credential of the pipeline. `REQUEST_BODY` needs no such
setting. The refresh-token grant stays with #214. A public caching credential stays declined, as `SD-57` decided: one
cache, in the authenticator.

**CD-26 — `ProxyOptions` describes an HTTP proxy (#159, #428).** `Type` is deleted. `fromConfiguration` only ever made
an HTTP proxy; the JDK client silently went direct for a SOCKS setting and OkHttp dropped its credentials (#278). A
SOCKS user passes a configured client to `create(client)`. A proxy URL whose scheme is neither `http` nor `https`, such
as `HTTPS_PROXY=socks5://…`, becomes an HTTP proxy unnoticed today; it is ignored like every other proxy setting the
SDK cannot use, with a warning of its own that says requests now go direct, beside #609's four, which stay as they are,
holding no part of a proxy URL, as do that change's two tests. With one type left, `build()` refuses a `:` in the user
name always, not only for `Type.HTTP`. The passages #428 names in `ProxyOptions`' KDoc go, and `compileGlob` uses
`buildString`, which removes `GLOB_BUILDER_SLACK`.

#159's questions: the connect, read and write timeouts stay on the transport builders, being per connection, while
`RequestOptions` bounds the call and the attempt. OkHttp's `callTimeout` stays as the only bound that covers reading
the body too, and the JDK transport's `responseTimeout` as the default for a call that sets no timeout. Nothing needs
`ProxySelector.getDefault()`: neither transport sets a selector without a `ProxyOptions`, and both clients then use it
by themselves. #41's phase type stays declined, as #150 was closed.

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
- **A child call takes its parent's attempt deadline the same way,** as a value read when the child is created. The walk
  up `parent` reads the child's copy and never the parent's live field, since an asynchronous child runs on threads that
  know nothing of the fork it was sent from (M39).
- **An engine segment runs with the fork frame set aside.** An executor that runs a task in the caller can resume
  attempt 2 inside attempt 1's fork, where it would be taken for the fork: bound by its deadline, and refused by
  `Chain.proceed`. `CallFuture`'s first segment and `resumeInSegment` do this, and only for a call that has a region
  table.
- **A fork that a waiting thread runs itself** (`claimAndRunInline`) is also bounded by that thread's own deadline, the
  earlier of the two. Otherwise a thread waiting inside an attempt would run a `CALL` fork past its attempt's deadline,
  or forever where the call has none. The bound is an argument of the claim that wins and is never stored on the task
  first, or an executor thread that wins the race would run under it. A fork that ends this way has failed for every
  later attempt that awaits it; the KDoc of `fork` says so.

An attempt's deadline then changes only on the thread that runs it, between waits, so the "known limitation" notes in
the KDoc of `Call`, `Suspensions` and `SyncDriver` go. The `WaitsTest` cases that cite #604 pass unchanged (M18); their
comments stop calling the behaviour a limitation. #604's own test prints the same before and after: it moves the running
attempt's deadline from another thread, which nothing in the engine does. The closing comment says so and cites `CALL-8`
as reworded.

One limit stays. `asTransport().executeAsync(request, call)` ties its call to the running attempt with an abort hook, as
a transport must, so a hook that calls it from a `CALL` fork loses it when that attempt is aborted. Hooks send side
requests with `sendSubrequest`.

*Rejected:* waking waiters whenever a deadline changes: a counter, an unpark and a timer re-arm, to follow deadlines
that never applied to the waiter.

**CD-28 — A fatal error inside a JDK callback reaches the thread's handler (#602).** `CompletableFuture` and
`ScheduledThreadPoolExecutor` catch whatever a callback throws, so a rethrow there vanishes. The six sites #602 lists
and one more of their kind call one helper, in `internal/Fatal.kt`, in the callback the JDK swallows, which is not
always where `throw vm` stands (M35):

- `StageLeaf.accept` in `Suspensions.kt`, around `driver.dispatch`. `CallFuture.dispatch` itself keeps throwing, as
  `Call.cancel` reaches it on the caller's own thread.
- `LeafTimerTask.run`, for both of its timers.
- The completion in `sendAsyncWithHandler` (`Sender.kt`), unless it runs on the caller's thread while `sendAsync` is
  still on the stack: there it rethrows to the caller, and reporting too would report twice. Another thread reports even
  before `sendAsync` returns, as #602 asks.
- The completion lambda in `AsyncPaginator`'s `step()`, around `resume()`. The first dispatch keeps throwing to the
  caller.
- The waiter's completion in `BearerTokenCache.attachAsyncListener`, and the token stage's in `attachAsyncTokenStage`,
  which #602 does not list.

The default handler prints the error. On Android it ends the process, as it does for any thread's uncaught error; today
the same error ends in a failed future. The KDoc of `sendAsync` and §9 say so.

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
        maxWait(duration: Duration)                    // default 60 s, as Retry's
    }
}
/** What a refusal is, as the cause of the TransportException a caller catches. */
public class RateLimitedException @JvmOverloads constructor(message: String, isRetryable: Boolean = false) : NetworkException   // public, for a test's fake
```

**One map holds the slots, in one place.** Today each slot is a field written out in `HttpPipeline.Builder`,
`BuilderSnapshot` and `PipelineBuildState` and listed again in the copy, the fast-path test, the stage array and
`describe()`: 55 lines for five slots. But only a plugin's `install()` configures one, and `install()` always gets the
install scope, whose state is `PipelineBuildState`; the other two sets of fields are filled by tests alone. So they go,
and the five `configure…Slot` methods become one:

```kotlin
@JvmSynthetic
internal fun configureSlot(kind: SlotKind, stage: SlotStage): Builder = apply {
    checkNotNull(installScope) { "A slot is configured from HttpPlugin.install" }
        .mutateBuildState("configureSlot") { it.slots[kind] = stage }              // EnumMap<SlotKind, SlotStage>
}
```

`SlotKind` is declared in pipeline order, so a new slot is one enum constant and one line in the stage array.
`configureCallSpan` and `configureEventRedaction` lose the same dead branch. About 40 test calls set a slot on an
application's builder; one test extension installs a small plugin for them. `SidePipeline` leaves both new slots out.
Each new plugin class also joins `builtInPluginClasses` (`HttpPlugin.kt`); without that, a `dexpace.` id is refused when
the pipeline is built.

**A permit is the moment it falls due, and one that is given back is used again.** `PermitClock` (Appendix A) hands out
due times one interval apart, under a lock held for a few instructions; no thread and no queue of callers. A single
number would do if nobody gave up. But a caller cancelled while it waits has reserved a moment nobody will use, and with
more callers than permits those pile up until every new one waits longer than anybody's patience: the limiter then sends
nothing at all (M43). So a cancelled wait returns its permit, and the next caller gets the earliest returned one.
A permit nobody took by the time it fell due is gone; `burst` is what absorbs that, and the KDoc says that at a few
hundred permits a second the jitter of waking up costs throughput without it.

Every retry and redirect hop draws a permit; an Auth replay, which runs below the slot, does not (M26). The wait is
`Suspensions.delay`, so an async call with a scheduler holds no thread. The stage stops the attempt deadline before the
wait and starts it after, as waiting for a permit is not the server being slow. State lives on the plugin instance, so
derived pipelines share one quota and must share a clock. Side requests draw nothing: they usually go to another host.

**A refusal** is a `RateLimitedException`: a `NetworkException` with `mayHaveReachedServer = false` whose message names
the limit that refused it. The call fails at once when the permit would come after `maxWait` or after the call's own
deadline, and not as a timeout, as no deadline has passed. Before it refuses, the stage makes the engine's usual check,
so a deadline that *has* passed is reported as one. It is not retryable, with one exception. In a nested pipeline the
earliest deadline can be the enclosing *attempt's*, which must not end a call that has time left (`CALL-5`); such a
refusal is retryable, and the outer Retry sends again.

**Retry asks before it gives a response up.** It closes a 429 or 503 before its backoff, so a refusal after that would
leave the caller with neither the response nor its headers, in the overload the plugin is for. `shouldGiveUpBeforeWait`
therefore also asks the `RateLimit` stage below it whether a permit `delay` from now would be refused, and gives up as
`RETRY-46` says when it would. Asking changes nothing: a question that dropped permits would bring M43 back (M54).
Another call can still take the permit during the backoff. Retry then adds a suppressed `IOException` to the refusal
that names the status it gave up.

**Operators see it.** The slot sits above Tracing and Logging, so a wait would show only as a slow call. A new event
`RateLimitWait(callId, wait, isRefused)` is raised for each wait and refusal, with the wait that was refused in the
second case, and `CallFinished.errorType` names the
refusal's own class instead of the one a refused connection has.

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
| #369 | What is left of it: the alias `UrlRedactor.REDACTED_ENCODED`, and the null check on `url.path`, which is never null |
| #372 | `ClientLogger`: `DEFAULT_MDC_KEYS` is built from `MDC_TRACE_ID` and `MDC_SPAN_ID`; `requireNonEmpty` is inlined; the private constructor's unused default and the two changelog notes in the KDoc go; "test-only seam" moves to `forTesting`. The `KClass` constructor #372 also names is gone; the one that takes a `Class` keeps its `@JvmOverloads`, as Java callers use it |
| #419, #429 | `Uuids` and `ValueEquality` have no caller and go with their tests and `CFG-32` to `CFG-34`; a DTO generator can bring value equality back with its first use |
| #427 | `SdkInfo.javaVendor` and `osName` go, with their two tests |
| #618 | A tracing test for a host that carries userinfo, `new URL("http", "SECRET@h", 80, "/x")`, set through `rewrittenUrl` since CD-8 stops a caller from building it. It asserts that `server.address` and `server.port` are absent, and fails with `isSafeServerHost` removed. The other three guards of `appendServerAddressAttributes` (`hasMalformedAuthorityOrPath`, `hasAuthorityDelimiter`, the empty address) are each removed in turn: one that reddens no test gets a row that needs it, or goes. JDK 21 refuses that `URL` outright, so the test stays out of `testOnJdk21`'s list |
| #486 | Its five items on `LeakDetector`'s tests, all still open: a failed reaper start must turn detection off (red when line `onStartFailed = ::stopTracking` is removed); the loop-level catch is covered through a hook that throws once per dequeue; `LeakTesting.settle()` runs before the exact-count and the log-only assertion; the cross-reference names its test |
| #621 | `Span.setError` documents the fully qualified class name or the status code; `CallSpanLifecycle.finish` says a tracer's exception propagates |
| #605 | Every `internal` member of a public class and every top-level `internal` function is `@JvmSynthetic`, held by CD-35's check |

**CD-31 — `Decompression`: one place decodes (#212).** `Decompression.INSTANCE`, id `dexpace.decompression`, innermost
before the transport, so Logging previews readable text.

- It adds `Accept-Encoding: gzip, deflate` unless the request already sets that header, has a `Range`, is a `HEAD`, or
  accepts `text/event-stream`, and it decodes **only when it added the header**. A caller who asked for a coding gets
  the bytes they asked for.
- **The response carries the request the stage was given,** without the header it added. Otherwise a next page or a
  second call built from `response.request` would look like a caller's own choice of coding, and get raw bytes.
- It decodes `gzip`, `x-gzip` and `deflate`, in any letter case, from the last coding to the first, and stops at the
  first it does not know, leaving that one and those before it in `Content-Encoding`. **A response that names more than
  two codings is delivered as it arrived.** Each layer multiplies what a few bytes can become, and enough of them end in
  a stack overflow (M47). The KDoc says that `bytes()` and `decode` have no cap and points to `buffer(maxBytes)`.
- Servers send `deflate` with and without the zlib wrapper, so its first two bytes decide: a valid zlib header means
  zlib, anything else raw. The raw form needs one extra zero byte at the end of input, as `Inflater` documents.
- **Two rules keep it from losing data or hanging (M31, M40).** The stream given to `GZIPInputStream` answers
  `available()` with 0 only when the body is exhausted, or a second gzip member is dropped in silence. And reads hold a
  lock that `close()` only tries. `close()` first marks the body closed. If it gets the lock, it ends the inflater and
  closes the raw body. If a reader has it, `close()` aborts the exchange, which wakes the reader, and leaves both to
  that reader, who looks at the mark *after* unlocking and then takes the lock again to do the same. Only the first
  `close()` does anything. It aborts the *attempt*, not the call: `fireAbortHooks(finalAbort = false)`, then
  `clearExpiredAttemptAbortMarker()`. The call may go on, when Retry discards this response or an interceptor proceeds
  again (M57). Closing the raw body from the second thread would not do: OkHttp throws and the reader sleeps on until
  the read timeout.
- A decoded response loses `Content-Length`, reports length `-1`, and is read lazily: the `GZIPInputStream` opens at
  the first read. A response without a body (a 204, a 304) keeps its headers as they came.
- `ETag` is left as received. It names the compressed representation, and nginx and Apache mark it so, which makes an
  `If-Match` with it fail. The KDoc says to send `Accept-Encoding: identity` with a read whose tag will guard a write.
- An SDK-managed OkHttp client sends `Accept-Encoding: identity` when the request has none (M7), so without the plugin
  both transports deliver what the server sent. A caller-supplied client is untouched. Side requests ask for no coding.
  **This costs an OkHttp user something:** without the plugin a typical JSON page now arrives several times larger. The
  README's quick start installs it, and §9 says so.
- Brotli and Zstandard have no way in yet, as the slot is internal (§10).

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
any more, so a wrapped file is counted like any body. A multipart body is counted as encoded, boundaries and part
headers included. The count belongs to one `writeTo`, so a re-sent body starts again from 0 even while an abandoned
attempt is still writing. **Only a transfer counts:** Logging at `BODY_AND_HEADERS` writes a replayable body once for
its preview, and writes the body inside the counting wrapper for that, or a listener would report an upload before
anything is sent. An internal `uncounted()` on the wrapper serves this and `toReplayable`. CD-31 and this share one
internal `StreamedResponseBody(delegate, mediaType, contentLength, transform)`. The counting `Source` and `Sink` that
#217 wants public stay internal, as `withProgress` covers what it wants them for.

### 7.6 Transports

**CD-33 — The transports agree (#482, #478, #500 to #504).** The adapter defects of #482 are fixed, each with a test
that sends exact bytes. The contract asserts what both transports deliver: the characters of a value whose octets are
valid UTF-8, and a folded value once each run of whitespace is one space, as RFC 9112 §5.2 allows any number. What only
one can deliver is asserted in that transport's own test: a lone `0xE9` is `é` from the JDK client and U+FFFD from
OkHttp.

| Item | Change |
|---|---|
| 1, gzip | CD-31 |
| 2, obs-text | One rule: a value reads as UTF-8 when its octets are valid UTF-8, and as ISO-8859-1 otherwise. OkHttp does the first half by itself and has replaced invalid octets by U+FFFD before the adapter runs: a documented limit (M21). So only the JDK adapter changes. For a value holding a character at or above U+0080 it takes the low byte of each character, which also undoes JDK 11's sign extension, and decodes those octets by the rule (M45). A raw `Location: /café` or `Link` target then leads to the same place on both, with nothing to undo further up; the first version mapped every octet to a character on both transports and needed Redirect and `Link` to map it back (M36) |
| 3, `:status` | The JDK adapter skips names starting with `:` |
| 4, 503 re-send (#274) | `internal object RetryAfterMask`: a network interceptor renames `Retry-After` on a 503; an application interceptor restores it (M6). The first is placed at index 0 of the network interceptors and the second last of the application ones, so a caller's own interceptors see the real header (M37). Both go in `disableNativeFollowUps`, so a caller-supplied client gets them too |
| 7, obs-fold | OkHttp's adapter appends an entry with an empty or whitespace-led name to the previous field's value: one space, then the entry as it was written, `name:value` with the name's leading whitespace dropped and nothing added after the colon, so a folded URL survives (M22), and then trims spaces and tabs from the ends of the whole: a fold straight after the header's colon would otherwise give `Location` a leading space and stop the redirect. Two limits: whitespace after the entry's own colon is lost in OkHttp, and a line without a colon that was not folded looks the same as one that was. The adapter reads the body's media type from the unfolded headers, not from OkHttp's own parse |
| 10, body-less framing | The JDK adapter calls `DELETE()` for a `DELETE` without a body, and `HEAD()` by reflection where the runtime has it (JDK 18), so neither sends `Content-Length: 0` from JDK 17 and 18 on. A test asserts the header for every method, on 11 and 21. The rest is the native client's, and `TRANSPORT-26` lists it by method and JDK. The KDoc that explains `DELETE` wrongly is corrected |
| 5, 6, 8 and 9 | No adapter can change these; they become notes on the requirements, naming the JDK versions. **5:** both parsers trim control characters at a value's ends, and JDK 17 and later fail the whole exchange for one inside it. **6:** the JDK's HTTP/1.1 parser turns a tab into a space. **8:** the JDK client re-sends after a failed connect (`jdk.httpclient.disableRetryConnect` turns that off for the whole JVM), an expired pooled connection, or an HTTP/2 request the peer says it did not process: once each up to JDK 21, while JDK 27 makes up to five attempts for the last two. The transport's KDoc says this too (#274). **9:** OkHttp resolves dot segments and the JDK client sends them. The core does not resolve them for both, since a signed URL must go out as given and the JDK client can do that; two KDoc sentences that say it does are removed |

The rest of the JDK transport: `lazy(LazyThreadSafetyMode.PUBLICATION)` (#478); the in-memory copy writes at most
`IO_CHUNK_BYTES` per step (#500); `testOnJdk21` runs the whole suite (#503); body streaming is tested over TLS and
HTTP/2 (#504); the length-mismatch rule is documented (#502).

**A body that does not write its declared length fails as not retryable, whatever its size (#501).** Both paths throw
`NetworkException(…, isRetryable = false)`. A retry would write the same wrong bytes.

**What a request body throws is the caller's own (#449).** Its `IOException` fails the attempt and may be retried.
Anything else, such as a serialiser's bug, reaches the caller as thrown, after one attempt, as CD-9 says of all user
code. OkHttp and the JDK transport's copied path do this today; the streamed path reports a network failure, and Retry
sends the same bug three times (M48). The pipe's read end marks such a failure with an internal exception type that
holds the original, and `normalizeTransportFailure`, which the blocking and the async path share, looks for it in the
cause chain and returns the original when it is no `IOException`, or when it is the length mismatch itself, which must
stay not retryable. The writer checks for a short body before it ends the pipe, so the JDK's own check, which is
retryable, never decides (M60).

**A body being streamed has reached the server.** Its own source can fail with a `ConnectException`, or with the
`NetworkException` of a nested send that says `false`, when 300,000 bytes are already on the wire. Each transport's
body adapter therefore wraps an `IOException` that a streamed `writeTo` throws in a `NetworkException` that says `true`
(M60), and it is as retryable as its cause would be by the table below: final for a `ProtocolException`, which OkHttp's
own sink throws inside `writeTo` for a body that is too long, and for a cause chain that holds a final
`RetryClassifiable`. Otherwise the wrapper would undo the length rule above and send three times (M64); an
`InterruptedIOException` that is no timeout passes on as it is. A body the JDK transport copies first has sent nothing,
and is classified by the table. The KDoc of `HttpTransport` tells the author of a wrapping transport the same: a
failure of an extra send, after the main one went out, must say `true`.

**`TransportFailures.classify` tells failures apart (#449).** The table answers a transport that calls `classify` or
`classifyAsync`, as ours do and `docs/http.md` tells others to. What a transport lets through raw is judged by the
engine, which never fills in the `false` of the last column (CD-9):

| Failure | `isRetryable` | `mayHaveReachedServer` |
|---|---|---|
| `UnknownHostException`, `ConnectException`, `NoRouteToHostException`, `HttpConnectTimeoutException` (by name), from the transport's own connecting | true | false |
| `SSLPeerUnverifiedException`, or an `SSLException` with a `CertificateException` anywhere in its cause chain (M23) | false | false |
| `ProtocolException` | false | true |
| Anything else | true, unless a failure in its cause chain says `false` | true |

OkHttp reports a connect timeout as a `SocketTimeoutException`, as it does a read timeout, so it counts as "anything
else": a documented limit, on the safe side. Retry does not use `mayHaveReachedServer` to re-send more or less than
today. That is #566's open question.

**The questions #482 leaves open are decided:** (1) no ISO-8859-1 mapping, but the rule above, which OkHttp users have
today, required of a client that exposes the octets; (2) native behaviour with no off switch does not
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
`HttpPluginContract`, `IoProviderContract` and `SerdeContract`. Its prerequisite, #457, comes with it:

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
- #455 also asks for public helpers for transport authors. `TransportFailures` is public, `docs/http.md` tells a
  transport to call it, and it stays so. `OutboundHeaderPolicy` and `ResponseAssembly` stay `@InternalDexpaceApi`: the
  kit proves a transport without them, and publishing them would freeze shapes only our two transports have used.
- #455 asks for a test per MUST of spec §17. `HttpTransportContract` gains the ones it lacks: `TRANSPORT-5`, `12`,
  `15`, `16`, `17`, `18`, `20`, `24` and `25`. `TRANSPORT-22` needs a fault inside the adapter, so it stays in each
  transport's own tests, and the contract's KDoc says so.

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
| #489 | `JsonFieldModule` KDoc: an `InvalidDefinitionException` raised during the bind fails the decode, and only a defect raised as an ordinary exception yields `Raw`; Jackson's empty value is `Absent`; a `RawValue` reached through `convertValue` is rejected, which a test pins. `JsonField.Raw` KDoc: `json` is the value as the adapter captured it (`SERDE-43`). One new test reads a setter-bound `@JsonUnwrapped` `Map<String, JsonField<String>>` |
| #490 | The module KDoc states both costs: each `JsonField` value is buffered once, and once more per nesting level, so a self-recursive model pays depth × size and is better served by a plain nullable type. `SERDE-42` notes that a port should expect it |
| #491 | Each `JacksonSerde` KDoc sentence on registering modules adds "before the serde first handles that type"; `OpenEnum`'s says how to name the sentinel when the API has its own `unknown`; `OpenEnumModule`'s says when to register by hand. Two tests: `hashCode` equals `31 * className.hashCode() + rawValue.hashCode()`, and `defaultObjectMapper().registeredModuleIds` holds `OpenEnumModule().typeId`. `OpenEnumModule`'s KDoc and `SERDE-35` allow a caller's problem handler to supply a value |
| #492 | `OpenEnumModule` adds a `KeyDeserializers` that builds keys through the cached `of(String)`; a factory that throws is a `DeserializationException`; it works with `CAN_OVERRIDE_ACCESS_MODIFIERS` off. The module's KDoc describes map keys |
| #493 | `TristateModule` and `OpenEnumModule` register under their qualified class names |

## 8. Requirements this changes

Each change edits the requirement, its Appendix C row and its Appendix B line together, and the prose, glossary and
Appendix A entries that repeat it; the plan's S10 finds those. Retired ids move to Appendix D and are never reused. New
ids start at the next free number of each series.

**Reworded.** A row that starts with `…` changes only the clause it states, and the rest of the requirement stays. A row
without it is the requirement's whole new text. Conformance notes follow the tests in the plan, and a conformance text
that names something deleted is rewritten with it.

| Id | New text |
|---|---|
| `SEAM-1`, `NFR-1` | …MUST depend at runtime on nothing beyond its language's standard library and one declared logging facade. The core MAY ship an I/O implementation built on the standard library, so byte-stream I/O leaves the list of what it must not embed |
| `SEAM-5` | An explicitly installed provider MUST win; otherwise the runtime MUST use its built-in provider. Resolving a provider MUST NOT fail |
| `SEAM-2` | …except its own built-in I/O provider, which the core MAY name |
| `XCUT-23`, `IO-31` | …an installed provider wins, else the built-in one is used, and neither can fail; the discovery, zero and many clauses go |
| `IO-33` | …an install MUST win even after the built-in provider was handed out |
| `IO-9`, `IO-23`, `IO-29`, `IO-37`, `IO-42` | …(without their slice and `emit` clauses; independent peeks and the rejection of any use after close stay) |
| `SEAM-9`, `IO-39` | …(as today for installs and reads; the discovery scan clause goes, and the registry needs no lock) |
| `SEAM-19`, `SERDE-1` | …the wire-codec seam MUST be one object that encodes a value and decodes a stream, each given a full-generic type token, and declares the media type it produces |
| `SEAM-26` | …the projection MUST be handed the codec when it builds its body |
| `SEAM-28` | …it MAY carry default request options, the operation name among them; the request it assembles carries them, and a send merges them over the runtime's defaults and under the call's own |
| `SEAM-27` | …a value MUST be non-empty; a `{name}` value is encoded as one segment, and a `{+name}` value keeps `/` and encodes all else; assembly MUST fail when any segment of the resolved template is `.` or `..`, `%2e` counting as a dot |
| `SERDE-15` | …a present value MUST be written by its declared element type, type ids included |
| `HTTP-5` | …isolation is guaranteed by unmodifiable collections, and holds for every collection a model or a public constant returns; an accessor MAY return a view |
| `HTTP-6` | …a request MAY also carry call options, which are no part of what goes on the wire and which a transport does not act on; a response MUST carry a body, empty when it has none |
| `HTTP-19`, `XCUT-18` | …an inbound name with surrounding whitespace MUST be rejected; inbound headers set on a request MUST be checked again by the outbound rule |
| `HTTP-25`, `HTTP-53` | …type, subtype and parameter names MUST be RFC 9110 tokens. Parsing keeps the first of a repeated parameter and skips one it cannot read (no `=`, an empty name or value, a name that is no token, a value a header may not carry); only an unreadable type or subtype fails it. Construction MUST reject all of these, so that a value it accepts reads back equal |
| `HTTP-29` | …encoding MUST emit every pair in the order it was added, names interleaved |
| `HTTP-47` | Building a request from a URL that is not a valid absolute URI MUST fail with an argument error that names its origin, where it has one, and the position of the fault, never its path or query. Every other error message built from a URL MUST keep to its origin too. A rewrite the runtime makes itself, such as removing a secret, MUST NOT fail this way. Its conformance moves from the transports to the request builder |
| `HTTP-46` | …(adds) a request carries its options without comparing them. Note: OkHttp resolves dot segments in the path and `java.net.http` sends them |
| `HTTP-48` | …only ASCII `etagc` characters are accepted; an empty opaque tag is legal |
| `HTTP-42` | …(adds) Text written as a request body MUST be encoded in the charset its media type declares, or in UTF-8 when it declares none, and MUST fail on a charset the platform does not know and on a character the charset cannot encode |
| `HTTP-52`, `BODY-30` | …the error holds the body's bytes, up to a cap, and never the connection; when reading them fails for a reason other than cancellation, the error MUST still be raised with the bytes read, the failure attached as suppressed. `BODY-30`'s clause on a response with no body goes |
| `BODY-31` | …applies to the status check a caller turns on; reading a typed value (`SERDE-27`) maps every status outside 2xx |
| `BODY-3`, `HTTP-37` | …the caller names a cap, and a body past it fails with an error that says so |
| `BODY-14` | …(the same exception as `HTTP-41`) |
| `BODY-21` | …the logging wrapper's materialized copy is a plain body, and making the copy fills the capture |
| `HTTP-38` | …(the mark/reset and buffer clauses go; a form body is always UTF-8) |
| `HTTP-41` | …(adds) a body that reports itself replayable returns a fresh source from its first byte on every request |
| `BODY-8` | A request-body factory MUST NOT close a stream its caller supplied, and the body it returns is single-use. A wrapper made by the I/O provider owns what it wraps (`SEAM-3`, `IO-6`) |
| `BODY-40` | …(conformance only: an empty body in place of an absent one) |
| `XCUT-4` | A failure of the wire, of the server's answer or of a codec MUST reach a caller under one unchecked root with these branches: a response was received; no usable response; the call deadline passed; the call was cancelled; encoding or decoding failed. A cancelled or timed-out call MUST NOT be a subtype of the no-usable-response branch, which MUST say whether a retry could help. The root MUST say whether the request may have reached a server by any attempt, or by another way an interceptor sent it, and MUST say yes when that is unknown, save for a send an interceptor made and hid. An SPI implementation reports failures in the platform's I/O-error family. A runtime exception from user code, and an error in the caller's own arguments or configuration, stay as thrown |
| `XCUT-5`, `XCUT-7`, `RETRY-1`, and the paragraph joining `HTTP-9`, `RETRY-1` and `RETRY-6` | …(the classifier and its statuses stay) only the retry layer consults it, and the clauses on a flag baked into a protocol error go |
| `XCUT-8` | The mapping MUST reject a 2xx, and map any other status outside 4xx and 5xx to the base error |
| `XCUT-6`, `PLUG-16` | …except the SDK's own three wire errors, which turn back into the I/O error they carry where a hook, an interceptor, a transport, an authenticator or a token credential throws them. The retry predicate and delay function are not among these (`RETRY-40`) |
| `REDIR-6`, `REDIR-22` | …the refusal of a one-shot body or of a downgrade is a no-usable-response error that is not retryable |
| `RETRY-23`, `RETRY-34` | …suppressed on the I/O error, which is the cause of what the caller catches |
| `PIPE-43`, `PIPE-59`, `SEAM-18`, `PAGE-28`, `SSE-31`, the note under `XCUT-1` | …(a caller sees `CallCancelledException` for an interrupt, a cancellation, or a stream closed under a blocked read, and `TransportException` for another I/O error, the original as its cause). `SSE-31` loses the clause on a body carrying the abort handle |
| `RETRY-4`, `TRANSPORT-20`, `TRANSPORT-32` | …except these, which MUST report themselves final: an untrusted certificate, an unverified peer, a protocol violation, a body that does not write its declared length, and a permit the rate limiter refuses for its own cap or the call's deadline |
| `CALL-5`, `TRANSPORT-3`, `TRANSPORT-4` | …(as today at the SPI; a caller sees `CallTimeoutException`, `CallCancelledException` or `TransportException`) |
| `CALL-4` | …nor while a call waits for a rate-limit permit; a side call's parent bounds it by the attempt deadline that was in force where the side call was created |
| `CALL-8` | …"the deadlines in force" are the call deadline and the deadline of the attempt a wait belongs to: on the call's own thread, the current attempt; in a fork, the attempt it was created in, whose deadline it keeps after that attempt ends. A fork created outside an attempt ignores attempt deadlines. A fork the waiting thread runs itself MUST also end by that thread's deadline |
| `CALL-10`, `ASYNC-11` | …(the diagnostic-context propagator is always registered; capture and restore stay safe with no backend bound) |
| `CALL-12` | …with the call's deadline and that of the attempt it was created in (`CALL-8`) |
| `CALL-13`, `RETRY-44` | …(a side request runs neither `RateLimit` nor `Decompression`; each attempt runs both) |
| `CALL-14` | …"the parent's attempt deadline" is the one in force where the bound call was created, which inside a fork is the fork's (`CALL-8`) |
| `RETRY-46` | …a bound call's parent deadline is read as `CALL-14` says; Retry MUST also give up when the rate limiter would refuse the retry's permit |
| `ASYNC-2` | …(a virtual-machine error is rethrown or handed to the thread's handler as `PIPE-57` says) |
| `PIPE-46` | …the shape is the `CALL` handlers, Redirect, Retry, RateLimit, the `ATTEMPT` handlers, Auth, the secret check, Tracing, Logging, Decompression, the transport; its seven slots are runtime-owned as the five were |
| `PIPE-57` | …rethrown on the thread that caught it, or, where that thread's next frame is a runtime callback that swallows it, handed to the thread's uncaught-exception handler; a foreign cancellation reaches the caller as `TransportException` |
| `PIPE-48` | …the pipeline's defaults, each derived pipeline's, the options the request carries as it is sent, then the call's own. The last two, merged, travel on the request handed down, and a nested pipeline merges them over its own defaults |
| `RETRY-3` | A response-carrying exception carries no retry flag; the retry layer's predicate judges responses (`XCUT-7`) |
| `RETRY-15` | …an `X-RateLimit-Reset` value below 1,000,000,000 MUST be read as seconds from now |
| `PAGE-1` | …(conformance: the page view yields page values, not live responses) |
| `PAGE-2`, `PAGE-3` | A page MUST be a plain value holding its items, never null, and the response's status, headers and request. The engine closes the response right after parsing it, and a page owns nothing to close |
| `PAGE-4`, `PAGE-5` | …the strategy returns the page itself and MUST NOT retain the response. A null next request ends the stream, as does one the engine refuses (`PAGE-19`, `PAGE-37`) or one that repeats after an empty page (`PAGE-39`) |
| `PAGE-8` | …(adds) a walk MAY resume at a saved next request, judged by the origin rules of the initial one |
| `PAGE-9` | …(its conformance uses a server whose cursor advances) |
| `PAGE-16` | …a null, empty or blank cursor |
| `PAGE-23` | …(setting a parameter takes a value, and removing one is an operation of its own) |
| `PAGE-26`, `PAGE-30` | …(a staged page holds nothing to close) |
| `PAGE-10` | …(the default cap SHOULD be unbounded; `PAGE-39` stops a walk that repeats itself) |
| `PAGE-11`, `PAGE-13`, `PAGE-27`, `PAGE-32` | …the response is closed exactly once, on every path, before the page is delivered, and a close that fails MUST fail the walk |
| `PAGE-36` | …(adds) the options the initial request carries MUST reach every page's send too, under those of the page's own request, whether or not the strategy built it from the initial one; an initial request whose body is not replayable MUST be rejected at construction |
| `SSE-14` | …MUST dispatch the pending event by default, and MUST offer an option that discards it |
| `SSE-32`, `SSE-33` | …opening a stream over a response outside 2xx MUST raise the mapped HTTP error, over one that declares another media type, or an unreadable one, a decode error, and over an empty body yields no event. The mapper receives the whole event, and none for an event with neither a type nor data |
| `SSE-16` | …(the parser keeps no last event id; the stream does) |
| `SSE-38` | …the stream MUST expose the last id and the last retry delay that a handled event carried: one returned to the caller, or skipped or ended on by its mapper. The id starts as the `Last-Event-ID` the request sent. An event without the field leaves it, an empty id clears it, and one the end of input cut off does not count. The clause against keeping an id across events goes for the stream and stays for the parser (`SSE-16`) |
| `AUTH-14` | …(without its challenge and proxy clauses) |
| `AUTH-16` | …a `-sess` algorithm without `qop`, a realm, nonce or opaque that holds a character a request header may not carry or that together exceed 4 KiB, and credentials the challenge's charset cannot encode also make a challenge unsatisfiable, and such a challenge MUST NOT be kept. The preference is fixed, strongest first |
| `AUTH-17` | …for a `-sess` variant the client nonce in HA1 is that of the session's first request |
| `AUTH-18`, `AUTH-19` | …a nonce offered again MUST go on with its count and its client nonce, and concurrent requests on one nonce MUST each get a count of their own. The store SHOULD be bounded in origins and per origin, so that none pushes out another's; evicting a live nonce restarts its count, which a strict server refuses as a replay, so an origin's newest sessions are the ones kept |
| `AUTH-21` | …under `charset=UTF-8` the username and password are normalised to NFC first |
| `AUTH-22` | …a username that is not ASCII is sent as `username*`, and as a hash with `userhash=true` when the challenge asks for that; the digest-uri is the request-target as the transport sends it |
| `AUTH-45` | …SHOULD ship API-key, Basic, Digest and bearer authenticators, and a client-credentials token credential |
| `OBS-25`, `OBS-44`, `OBS-45` | …a no-op tracer passed by the caller MUST cost what no tracer costs, and opens no span. An error type is the class of what the transport, hook or plugin raised, not of the wrapper a caller catches |
| `EVT-4` | …and `RateLimitWait` (`PLUG-18`), with the wait and whether the permit was refused |
| `OBS-17`, `OBS-18` | …(the default allow-list and URL rules also govern the string form of headers, requests, responses and query parameters) |
| `SERDE-6`, `SERDE-7`, `SERDE-8`, `SEAM-21`, `SEAM-22` | …a type token MUST be constructible from its parts, MUST reject capture through an intermediate subclass, and exposes the full type only |
| `SERDE-2`, `SERDE-3`, `SERDE-13`, `NFR-3` | …(without encoding into a buffer, the adapter's response handlers and the raw-class overloads, and without "to EOF" on the read side: what follows the value MAY stay unread). A codec that returns null for a non-null type MUST be refused where the runtime calls it |
| `SERDE-27`, `SERDE-28` | …one handler: a status outside 2xx raises the mapped HTTP error; an empty body raises a decode error naming the target type; a read failure surfaces as the no-usable-response error. The ready-made text and discarding handlers raise the mapped HTTP error too |
| `SERDE-35`, `SERDE-42` | …(adds) the carve-outs #489 and #491 word, a note on per-level copying (#490), and map-key support (#492) |
| `TRANSPORT-2` | …an SDK-managed transport MUST disable every native re-send its client lets it disable for that client alone. A replay the protocol defines is connection management. One that only a process-wide setting stops, or nothing does, is a documented limit, named with the versions it applies to. The sentence of its Appendix C row that `java.net.http` has no such feature goes |
| `TRANSPORT-14` | …where the native client delivers the field at all. One whose client fails the exchange for it, as `java.net.http` does from JDK 17 over HTTP/1.1, and any client over HTTP/2 for CR, LF or NUL (RFC 9113 §8.1.1), is a documented limit, and so is `java.net.http` turning a tab into a space over HTTP/1.1. So is a client that trims control characters at a value's ends. The clause on obs-text moves to `TRANSPORT-40` |
| `TRANSPORT-35` | …a 503 with `Retry-After: 0` leaves the list of native re-sends no setting stops |
| `TRANSPORT-26` | …a body-less request SHOULD carry no `Content-Length` where RFC 9110 §8.6 expects none, as far as the native client lets the transport decide; the rest is listed by method and version |
| `TRANSPORT-22`, `TRANSPORT-38` | …(conformance only: another example than a missing I/O provider, and URLs a request can hold) |
| `TRANSPORT-18` | …an I/O error of the body's write fails the send with the transport-failure type; anything else it throws MUST reach the caller unchanged, whatever the body's size. A body that writes another length than it declared fails with a transport failure that is not retryable, on a copied and on a streamed body alike. In its check list the wire-completion check is a SHOULD, as in its text, and the channel-failure check names the channel failure |
| `TRANSPORT-30` | …(the example becomes proxy credentials the client cannot send) |
| `CFG-22`, `CFG-37` | …the proxy model is HTTP only and has no challenge handler. A configured proxy URL of another scheme is ignored with a warning |
| `CFG-36` | …(its Appendix C row loses the runtime vendor and the OS name) |
| `NFR-8` | …(the I/O provider leaves the list of what a shrinker's rules must cover; type tokens captured in the application join it) |

**New:**

| Id | Text |
|---|---|
| `PAGE-38` | (MUST) A walk that meets a fatal virtual-machine error MUST fail its future and rethrow the error out of the task it ran in or, in a runtime callback that would swallow it, hand it to the thread's handler (`PIPE-57`) |
| `PAGE-39` | (MUST) A walk whose next request equals the one just sent, the one it started from or the initial one MUST stop: it ends when the page was empty, and otherwise delivers the page and fails when asked for the next |
| `AUTH-46` | (MUST) A client-credentials credential the runtime ships MUST post over HTTPS only, MUST NOT put any part of a successful token response in an error or a log, and MUST treat a lifetime it cannot read as the configured default, never as unlimited |
| `AUTH-47` | (MUST) Digest credentials MUST be sent up front while the origin has a session. A 401 for a realm whose credentials the rejected request carried, without `stale=true`, MUST be left to the caller unless the origin has accepted those credentials for that realm since they were last refused, which any answer but a 401 to a replay shows; then the new challenge MUST be answered once |
| `TRANSPORT-39` | (MUST) An SDK-managed transport MUST deliver the body bytes and the `Content-Encoding` the server sent, and MUST NOT ask for a content coding, `identity` aside, that the request does not name |
| `TRANSPORT-40` | (MUST) Where the native client exposes the octets of an inbound field value, a transport MUST deliver the characters they spell in UTF-8 or, when they are not valid UTF-8, for each octet the character of equal value. What a client replaced before that is a documented limit |
| `PLUG-18` | (MUST) A rate limiter MUST space permits at its rate beyond the burst, MUST charge one to each attempt and none to an Auth replay or a side request, and MUST offer the permit of a caller that gave up to the next one. It MUST refuse at once a wait past its cap or the call's deadline, and MUST NOT count the refused attempt as sent |
| `PLUG-19` | (MUST) Decompression MUST decode only what it asked for itself, MUST leave a coding it does not know, and any response with more than two, as received, and MUST hand the response on with the request it was given. Closing the body from another thread MUST wake a blocked reader and MUST NOT end the call |
| `BODY-42` | (MUST) A progress listener MUST be told the bytes moved in one transfer of the body, counted from 0 again when it is re-sent, and the total when it is known. Bytes written for a preview MUST NOT count, and what the listener throws MUST fail the transfer |
| `NFR-21` | (MUST) A consumer MUST be able to compile against each published module with that module as its only declared dependency |

**Retired,** each with what Appendix D says of it:

| Id | Reason, and successor |
|---|---|
| `SEAM-7`, `SEAM-10`, `IO-34`, `IO-36` | Provider discovery is gone; `SEAM-5` |
| `SEAM-8`, `IO-35` | Two providers in one call do no harm, each copying from the other; `SEAM-4` |
| `SEAM-20`, `SERDE-4` | The buffer, string and raw-class forms of a codec are gone; `SEAM-19` |
| `IO-14`, `IO-18`, `IO-20` to `IO-22`, `IO-24`, `IO-28`, `IO-38`, `BODY-37` | `slice`, `readUtf8Line`, `emit` and the exposed buffers, a tee's included, are gone; none |
| `ASYNC-21` | The `Flux` over a bare event reader is gone; none |
| `BODY-9`, `BODY-33` | A stream body is never replayed by mark and reset, and an error holds its own copy; `BODY-8`, `HTTP-52` |
| `PAGE-12`, `PAGE-14`, `PAGE-15`, `PAGE-34`, `PAGE-35` | A page holds no connection, and there is one engine; `PAGE-3` |
| `SSE-22` | The event's is-empty predicate is gone; none |
| `SSE-40` | The stream over a bare source is gone; `SSE-32` |
| `AUTH-23` to `AUTH-25` | No handler is chosen by what a server offers, and proxy Digest is gone; `AUTH-16`, and `AUTH-18` for the safe counts of `AUTH-24` |
| `CFG-32` to `CFG-34` | `Uuids` and `ValueEquality` are gone; none |

**Capability non-goals (#224)** become §1.1 of the spec: response caching, cookie storage and pool sizing, each with its
reason and its bring-your-own route.

## 9. Public API changes

The binary break is total for these types; each entry says what a caller writes instead. The dumps are compared against
these lists, member by member.

| Removed | Instead |
|---|---|
| `catch (IOException)` around `send`, `Response.close`, `ResponseBody.string` and `bytes`, `ParsedResponse.value` | `catch (TransportException)`, or `SdkException` for everything |
| `HttpExceptionFactory`, `HttpException.payload/peekBody/deserializeBodyOrNull/isRetryable` | `HttpException.from(response)`, asked only outside 2xx in place of `fromResponseOrNull`; `e.response.bodyBytes()`, `decodeBodyOrNull(serde, type)` |
| `http.response.exception.*` | `errors.*`. **Around a send, in a future or in a loop,** what was a `NetworkException` is `TransportException`, `CallTimeoutException` or `CallCancelledException`. Only in a hook, an interceptor, a transport or other plugin code: `client.NetworkException`, `client.DeadlineExceededException`, `client.RetryClassifiable` |
| `Serializer`, `Deserializer`, `Serde.contentType()`, `JacksonSerde.deserialize(…)` | `Serde.encode`, `decode`, `mediaType` |
| `Response.deserialize`, `jsonHandler`, `jsonSuccessHandler` | `Response.decode`, `ResponseHandler.decoding` |
| `TypeRef.rawClass` | `TypeRef.type` |
| `RequestBody.create(BufferedSource / Buffer / Map / value, serde)`, `toReplayable()` | `create(InputStream, …)`, `create(bytes)`, `form`, `encoded`, `toReplayable(maxBytes)` |
| Nullable `Response.body`; `componentN` on the models | `ResponseBody.EMPTY`; the properties |
| `PagedIterable`, `FirstPageFetcher`, `NextPageFetcher`, `PaginationOptions`, `PageResult`, `CloseablePages`, `byPage()`, `items()` | A `PaginationStrategy` lambda; `pages()`; the paginator itself |
| `SseStream`, `TypedSseStream`, `ServerSentEventListener`, `sseStream()`, `mapEvents()` | `Response.events(…)` |
| `SseStream.of(source, …)`, `readServerSentEvents*`, Reactor's `ServerSentEventReader.toFlux()`: events from a source the caller holds | A loop over `ServerSentEventReader.next()` |
| `ChallengeHandler`, `BasicChallengeHandler`, `DigestChallengeHandler`, `AuthorizationHeader` | `HttpDigestAuthenticator`, `HttpBasicAuthenticator` |
| `ProxyOptions.Type`, `challengeHandler` | A caller-supplied client |
| `OperationRequest.operationName`, `body()`, `toRequest(baseUrl)` | `options`, `body(serde)`, `toRequest(baseUrl, serde)` |
| `HttpException`'s constructors, and the four of each subclass that take a `Response` | One that takes an `ErrorResponse`; the class is no longer abstract |
| `BufferedSource.slice/readUtf8Line/buffer`, `BufferedSink.buffer/emit`, `IoProvider.canonicalProvider` | `peek()`; a `BufferedReader` over `inputStream()` for lines; `flush()` |
| `Span.NOOP`, `Method.token` | `NoopSpan`, `Method.name` |
| `HttpException.status`, `headers`, `body`, `DEFAULT_SNAPSHOT_BYTES` | `status` stays; `e.response.headers`, `e.response.bodyBytes()`; `ErrorResponse.DEFAULT_MAX_BODY_BYTES` |
| `RequestBody.create(String, MediaType, Charset)`; `MultipartBody.Part.serialized`, `Builder.addPart(name, value, serde)` | A `charset` in the media type; `Part.create(name, RequestBody.encoded(…))` |
| `QueryParams.entries()` as names with lists | One entry per pair, in order; `values(name)` for a name's list |
| `Page.response`, `close()`, `statusCode`, `continuationToken` and the four links; its constructors | `status`, `headers`, `request`; a subclass for anything else |
| `PaginationStrategy.parse` returning `PageResult` | It returns the page |
| `SseMapper.map(name, data)`; `ServerSentEvent.isEmpty`, `componentN`, `copy` | `map(event)`, with `event.type` and `event.joinedData`; `event.data.isEmpty()`, true for a keep-alive too; the constructor |
| `DigestAlgorithm` | Nothing: it becomes internal |
| A provider found through `ServiceLoader`, `sdk-io-okio3` on the classpath included | `Io.installProvider(…)`, or the built-in one |
| `Response.Builder.body(null)` | `ResponseBody.EMPTY`; in a new builder, leave it out |
| Kotlin's reified `Response.deserialize<T>()` and `Deserializer.deserialize<T>()`, which no dump shows | `Response.decode(serde, typeRef<T>())` |
| `CloseablePages.stream()` | `StreamSupport` over `pages()` |
| `JacksonSerde`'s `TypeReference` overloads | `TypeRef` |

**Added:** in `errors`: `SdkException`, `TransportException`, `CallTimeoutException`, `CallCancelledException`,
`ErrorResponse`. In `auth`: `HttpDigestAuthenticator`, `ClientCredentialsGrant`, `ClientAuthentication`. Plugins:
`RateLimit`, `RateLimitedException`, `Decompression`, and the event `RateLimitWait`. Elsewhere:
`BodyTooLargeException`, `EventStream`, `IncompleteEvent`, `ProgressListener`. Facades for Java: `RequestExtensions`,
`TransferProgress`, `Serdes`. New on existing types: `Request.options` with its builder method,
`ResponseBody.isReplayable`, `TypeRef`'s four factories and `typeRef()`, `Page.nextRequest`, `pagesFrom` and
`forEachPageFromAsync`, `NetworkException.mayHaveReachedServer`, `CoreEvents.RATE_LIMIT_WAIT`, and `incomplete` on
`ServerSentEventReader` and the adapters' `serverSentEvents`.

**Changed signatures:**

| Member | Change |
|---|---|
| `Sender.send` | An implementer may no longer throw `IOException` |
| `FileRequestBody`'s constructors, `RequestBody.create(Path, …)`, `Part.file`, `MultipartBody.Builder.addFile`, `OperationRequest.body`, `toReplayable`, `CursorExtractor`, `ItemsExtractor`, `PaginationStrategy.parse`, `SseMapper.map` | Declare `IOException` |
| `NetworkException` | Two new constructor parameters; `isRetryable` may be `false` |
| `Paginator`, `AsyncPaginator`, `PaginationStrategy` | A type parameter for the page, which no dump shows |
| `RequestBody.create(InputStream, …)` | The length is named `contentLength` and may be left out |
| `RequestBody.toReplayable` | Final |
| `SseMapper.Result`'s `skip` and `done` | Generic |

**Behaviour that changes with no signature to show it.** The pull request's Breaking section repeats this list:

- **A failed call is no longer an `IOException`.** Kotlin's `catch (e: IOException)` around `send`, a Java one around
  code that still declares it, and any `instanceof IOException` on what a future, `Mono`, `Flow`, `Flux`, paginator or
  event stream failed with all still compile, and no longer match. Search for `IOException`, `NetworkException` and
  `DeadlineExceededException`: Kotlin compiles a `catch` of either around `send` without a warning, and it never
  matches. The new types are `RuntimeException`s, so a `catch (RuntimeException)` meant for bugs takes network
  failures, and a framework that treats unchecked exceptions differently, a transaction that rolls back on them for
  one, now does so. An exception type of the user's own, thrown by a hook, a transport or a token credential as an
  `IOException`, now arrives as a `cause`.
- **`ClientErrorException` and `ServerErrorException` match every code of their range,** those with a class of their own
  included. A `catch` or `when` that names one of them first now takes a 404 from the branch below it.
- **Responses arrive uncompressed from an SDK-managed OkHttp client** unless `Decompression` is installed. It asked for
  gzip by itself until now.
- **A provider on the classpath is no longer picked up.** An application on Okio moves to the built-in provider.
- **SLF4J 2.0 is required, with a 2.0 binding.** In a Gradle build it replaces an application's 1.7, whose own logging
  then falls silent until its binding is raised too.
- **Telemetry values are renamed.** `error.type` in logs and spans, `CallFinished.errorType`,
  `AttemptFinished.errorType` and `RetryScheduled.reason` hold class names, and the classes move,
  `…http.response.exception.NetworkException` to `…client.NetworkException` for one. An alert that matches the old name
  stops matching. What a caller catches is a wrapper with a third name.
- **Errors.** `HttpException.message` gains the method and origin. `ResponseHandler.string()` and `discarding()` throw
  outside 2xx, and decoding a 4xx throws instead of decoding. A redirect refused for its body or for a downgrade is a
  `TransportException`, no longer an `IllegalStateException`. Earlier attempts' failures hang from the `cause`. A fatal
  error inside a JDK callback reaches the thread's uncaught-exception handler, which on Android ends the process.
- **Retry** stops at an untrusted certificate, an unverified peer, a protocol violation, a body of another length than
  it declared, and what a body's own code throws. A small `X-RateLimit-Reset` is seconds from now. Forks started at
  `CALL` outlive an attempt's deadline.
- **Bodies.** `response.body == null` is never true; an empty body takes its place. A mark-supporting stream body is no
  longer retried. Text is encoded in the charset its media type declares, where it was always UTF-8, and an unknown
  charset or a character it lacks throws.
- **JSON.** A value is written with its declared type in hand, so a polymorphic value in a list, a map, a generic
  envelope or a `Tristate` now carries the type id it lost before.
- **Requests.** A URL `java.net.URI` rejects fails when the request is built, and so does an empty path parameter or an
  inbound header value a request may not carry. `QueryParams` keeps its pairs in the order they were added, which
  changes the text of a signed URL. `HTTPS_PROXY=socks5://…` is ignored, so requests go direct.
- **Models.** `toString()` hides header, query and form values that are not on the allow-list. Returned collections and
  the public constants refuse to be changed. Two `Response` objects are equal only when they are the same one.
  `MediaType.parse` keeps the first of a repeated parameter, not the last, and skips one it cannot read; `MediaType.of`,
  `ETag.parse` and `addInbound` refuse more than before, and `ETag.strong("")` is allowed.
- **Pages and events.** A repeated cursor ends or fails a walk. `events()` refuses a 2xx that declares another media
  type than `text/event-stream`, and a mapper no longer sees an event without a type or data.
- **On the wire.** The JDK transport reads header values as UTF-8 where it can, and drops `:status`; the OkHttp one
  unfolds folded headers and no longer re-sends a 503 by itself, on a client the caller supplies as well.
- The log event `io.provider.install_after_resolve` goes.

## 10. Out of scope

- **#567** stays open. It tracks features deferred until a consumer needs one, by its own Direction; building hedging or
  a `suspend` interceptor now would be the unused seam this design removes elsewhere.
- **#566**: whether a non-idempotent re-send follows RFC 9110 §9.2.2. CD-33 only makes the needed fact available.
- **#480** and **#481**, the OkHttp over-length upload and the JDK body pipe, which have their own designs.
- **#213**, publishing the OpenTelemetry bridge. The support matrix it waited for lands here.
- What OkHttp changes in an accepted URL: it resolves dot segments and writes `'` in a query as `%27` (CD-8, CD-33).
- Closing a plain response body from another thread while OkHttp reads it throws, and the reader sleeps on until the
  read timeout (M40). It is so today; cancelling the call or closing an `EventStream` wakes it.
- A custom transport that calls another pipeline's `send` logs in at a redirect's target (M65). It is so today; CD-17's
  KDoc says to nest with `asTransport()`.
- **#214**'s refresh-token grant; reconnecting event streams; `Flow`/`Flux` views of a paginator.
- Brotli and Zstandard. An adapter module cannot add them yet, as the slot is internal and an `ATTEMPT` hook would
  leave Logging a compressed preview. Opening the slot is a decision for the first such module.

Another contributor said on #287 that they plan a pull request for it; none is open at `a3e09f0`.

## 11. Risks

| Risk | Held by |
|---|---|
| The built-in provider differs from Okio in a corner | `IoProviderContract` runs against both; the whole core suite runs on the built-in one |
| A wrapped exception hides a retryable failure from the engine | `ErrorBoundaryTest`, one row per entry and mode: user code calls a nested sender that fails on the network, and Retry re-sends (M17) |
| Unmodifiable wrappers or the new slots cost allocations | `:sdk-benchmarks:verifyAllocations`; a baseline moves only by its header's procedure, with the reason |
| A caller repeats a payment because the SDK said it was safe | `mayHaveReachedServer` counts every attempt from its start (M34, M38); one row per way an attempt can have reached a server, each blocking, asynchronous, and asynchronous with no event sink |
| The new rate limiter stops traffic in the overload it is for | M43's load as a test, on a manual clock and through a pipeline |
| An upgrade changes something no compiler shows | §9's list, repeated in the pull request's Breaking section |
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

**`PageWalk.receive` (CD-19, CD-20).** Not `response.use`, which would hide a virtual-machine error from `close` behind
an ordinary parse failure; `closeSuppressing` promotes it.

```kotlin
fun receive(sent: Request, response: Response): P {
    val page =
        try {
            checkNotNull(asNullable(strategy.parse(response, initialRequest))) { "${strategy.javaClass.name} returned null" }
        } catch (t: Throwable) {
            throw closeSuppressing(response, t)
        }
    response.closeBody()                                      // a failing close fails the walk
    pages++
    nextRequest = if (pages >= maxPages) null else following(page, sent)
    return page
}

/** Set by [following]: thrown when the page after this one is asked for, so this one is delivered first. */
var failure: IOException? = null

private fun following(page: P, sent: Request): Request? {
    val next = prepareNextPageRequest(page.nextRequest, initialRequest, sender) ?: return null
    if (next != sent && next != start && next != initialRequest) return next
    if (page.items.isNotEmpty()) {
        val message = "Pagination does not advance: page $pages leads back to a page already read"
        failure = NetworkException(message, ProtocolException(message), isRetryable = false)
    }
    return null
}
```

**`DigestSessions` (CD-23).** `renewedBy` keeps the counter object and the client nonce, and derives the key from the
new challenge.

```kotlin
internal class DigestSessions {
    private val lock = ReentrantLock()
    private val byOrigin = LruMap<Origin, ArrayDeque<DigestSession>>(MAX_ORIGINS)     // newest session first

    fun current(origin: Origin): DigestSession? = lock.withLock { byOrigin[origin]?.firstOrNull() }

    fun accept(origin: Origin, challenge: DigestChallenge): DigestSession = lock.withLock {
        val sessions = byOrigin.getOrPut(origin) { ArrayDeque() }
        val known = sessions.firstOrNull { it.nonce == challenge.nonce }?.also { sessions.remove(it) }
        val session = known?.renewedBy(challenge) ?: DigestSession(challenge)
        sessions.addFirst(session)
        if (sessions.size > MAX_SESSIONS_PER_ORIGIN) sessions.removeLast()
        session
    }
}
```

The guard of `onChallenge` runs after `accept`: `rejected` carries a Digest `Authorization` whose `realm` equals the
new challenge's, the challenge has no `stale=true`, and the origin is not marked as having accepted that realm, so
return `null`. The marks are one LRU map from an origin to the realms it has accepted, 16 at most, written by
`CredentialOutcome`.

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
// then, for each field: ResponseAssembly.addInboundHeader(name, value.trim(' ', '\t'), …)
```

**The JDK adapter's inbound values (CD-33).**

```kotlin
internal fun decodeFieldValue(value: String): String {
    if (value.all { it.code < 0x80 }) return value
    val octets = ByteArray(value.length) { value[it].code.toByte() }          // the low byte: JDK 11 sign-extends
    return try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(octets)).toString()   // reports malformed input
    } catch (_: CharacterCodingException) {
        String(octets, Charsets.ISO_8859_1)
    }
}
```

**`PermitClock` and `RateLimit`'s stage (CD-29).** Every comparison of two clock readings is a subtraction, as
`nanoTime` may wrap.

```kotlin
/** [due] is the moment the permit falls due, [wait] how long that was from the moment it was asked for. */
internal class Permit(val due: Long, val wait: Long, val isGranted: Boolean)

/** One permit falls due every [intervalNanos]. */
internal class PermitClock(private val intervalNanos: Long, burst: Int) {
    private val headStart = (burst - 1) * intervalNanos
    private val lock = ReentrantLock()
    private var next: Long? = null
    private val returned = TreeSet<Long> { a, b -> (a - b).compareTo(0L) }

    /** The next permit; refused, and nothing reserved, when the wait for it would exceed [maxWaitNanos]. */
    fun reserve(now: Long, maxWaitNanos: Long): Permit = lock.withLock {
        returned.headSet(now).clear()                         // nobody took them in time
        val due = earliest(now)
        val wait = waitFor(due, now)
        val isGranted = wait <= maxWaitNanos
        if (isGranted && !returned.remove(due)) next = due + intervalNanos
        Permit(due, wait, isGranted)
    }

    /** What a caller asking at [at], a moment to come, would wait. Changes nothing. */
    fun expectedWait(at: Long): Long = lock.withLock { waitFor(earliest(at), at) }

    /** The caller that held [permit] gave up: the next one gets it, unless its moment has passed. */
    fun giveBack(permit: Permit, now: Long) {
        lock.withLock { if (permit.due - now > 0L) returned.add(permit.due) }
    }

    private fun earliest(at: Long): Long = returned.ceiling(at) ?: next?.takeIf { it - at >= 0L } ?: at

    private fun waitFor(due: Long, now: Long): Long = maxOf(0L, due - now - headStart)
}

// raises RateLimitWait for a refusal and for each wait above zero
override suspend fun execute(call: Call, request: Request, chainAttributes: ChainAttributes?, nextStage: Int): Response {
    val remaining = call.remainingNanos(includeOwnAttempt = false)
    val permit = permits.reserve(call.clock.nanoTime(), minOf(maxWaitNanos, remaining))
    if (!permit.isGranted) {
        if (call.isAsync) call.checkFlagsAndDeadlinesAsync() else call.checkFlagsAndDeadlines()   // a deadline that has passed
        throw refusal(call, remaining)                        // retryable only when a parent's attempt deadline decided
    }
    if (permit.wait > 0L) {
        call.stopAttemptDeadline()
        try {
            Suspensions.delay(call, Duration.ofNanos(permit.wait))
        } catch (t: Throwable) {
            permits.giveBack(permit, call.clock.nanoTime())
            throw t
        }
        call.startAttemptDeadline()
    }
    return call.descend(nextStage, request, chainAttributes)
}

/** Retry's question before it closes a response: would a permit [delayNanos] from now be refused? */
fun wouldRefuse(call: Call, delayNanos: Long): Boolean {
    val wait = permits.expectedWait(call.clock.nanoTime() + delayNanos)
    return wait > maxWaitNanos || delayNanos + wait >= call.remainingNanos(includeOwnAttempt = false)
}
```

**The decompressed body's close (CD-31).** `read` runs under `lock` and ends with `lock.unlock(); if (isClosed.get())
release()`.

```kotlin
override fun close() {
    if (!isClosed.compareAndSet(false, true)) return
    if (!release()) abort()   // { call.fireAbortHooks(finalAbort = false); call.clearExpiredAttemptAbortMarker() }
}

/** Ends the inflater and closes the raw body, once; false when a reader holds the lock, which then does it. */
private fun release(): Boolean {
    if (!lock.tryLock()) return false
    try {
        if (!isReleased) {
            isReleased = true
            try { inflater?.close() } finally { delegate.close() }
        }
    } finally {
        lock.unlock()
    }
    return true
}
```

## Appendix B — Verdict per issue

**Closes**: one `Closes #N` line in the pull request. **Already**: fixed or deleted by an earlier merge, so closed by a
comment naming it, with no keyword. **Comment**: closed by a comment that records what stays declined. **Declined**:
closed as not planned, the comment naming the decision. **Open**: referenced, not closed.

| # | Verdict | Decision | Proof, or what stays |
|---|---|---|---|
| #27 | Comment | CD-17 | `RequestOptions` landed with #601. A per-call credential and a response-validation switch stay declined, as the pipeline issue ledger records |
| #41 | Declined | CD-26 | Closed #150 decided against a per-phase type: `java.net.http` cannot honour every phase |
| #159 | Closes | CD-26 | `ProxyOptionsTest`; item 2 was settled by #601, and CD-26 answers the timeout and `ProxySelector` questions |
| #212 | Closes | CD-31, CD-33 | `DecompressionTest`, event streams and ranges left alone included; one gzip row in `HttpTransportContract` run by both transports |
| #215 | Closes | CD-23 | `HttpDigestAuthenticatorTest` against a server that answers 401, then 200, blocking and async. The composite is declined for CD-23's reason, which the closing comment gives |
| #216 | Closes | CD-29 | `RateLimitTest`, an interrupt while waiting and a `Retry-After` beside a permit included |
| #217 | Closes | CD-32 | `TransferProgressTest`, a file upload included |
| #224 | Closes | §8 | Spec §1.1, and the OkHttp builder KDoc, which lists pool sizing today and gains cookies and caching |
| #225 | Already | — | The recovery layer was deleted by #601 |
| #231 | Already | — | Fixed and closed by #609 |
| #232 | Closes | CD-2 | `sdk-consumer-test`'s source set for `sdk-core` calls `LoggerFactory`, so it compiles only while `slf4j-api` is declared |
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
| #305 | Closes | CD-22 | The issue's input under `DISPATCH` and under `DISCARD`, through the reader, `events()` and both adapters; `lastEventId` |
| #306 | Closes | CD-3 | Discovery is deleted |
| #307 | Closes | CD-3 | Discovery is deleted |
| #308 | Already | — | `closeSuppressing` has the identity guard since #601 |
| #309 | Closes | CD-22 | M13 as a Java test: the error names the mapper and the response is closed |
| #310 | Closes | CD-3 | One CAS; `IoTest` installs two providers from many threads, and exactly one wins |
| #311 | Closes | CD-3 | `TeeSink`'s half was fixed by #601; an over-length write row in `IoProviderContract` fails on Okio today (M30) |
| #315 | Closes | CD-18 | `PagedIterable` is deleted; a blank cursor and a blank link each end a walk |
| #317 | Declined | — | A scheduler that rejects a retry's timer still fails the call with that error and closes the 503: `SD-26` decided it, and `RetryTest` asserts it |
| #319 | Closes | CD-20 | Rejected at construction, naming `toReplayable` |
| #321 | Closes | CD-20 | M10 as a test, with and without items |
| #322 | Closes | CD-30 | `30` waits about 30 s; a real epoch still works |
| #332 | Closes | CD-18, CD-17 | Its remaining cases: #267 and #315 |
| #333 | Closes | CD-30 | A `Content-Location` row through `Logging` |
| #336 | Closes | CD-3, CD-13, CD-22 | `IoProviderContract`, `IoTest`, `TypeRefTest`, a CR split across chunks; `docs/io.md` rewritten. The `interruptibleFuture` item is moot, as #601 deleted it |
| #340 | Closes | CD-15 | Two private body classes are left, so no base class is needed; the dead `@Throws` go |
| #342 | Closes | CD-5, CD-8 | `parse` ends in `of`; the wrapper and the unused default are gone |
| #343 | Already | — | `LoggableResponseBody` was deleted by #601 |
| #344 | Closes | CD-15 | `Part.file` delegates; `Part.serialized` is deleted; `newBuilder()` is the issue's fold |
| #345 | Closes | CD-6, CD-8 | `entries()` copies nothing |
| #348 | Closes | CD-4 | One constant |
| #349 | Closes | CD-8 | `Method.token`, the renamed alias, is deleted |
| #350 | Closes | CD-8, CD-9, CD-15 | `QueryParams.parse(" ")` returns `EMPTY`; the comment left in `HttpExceptions.kt` goes with its code |
| #351 | Closes | CD-23 | The handler is replaced; the simplifications hold in its replacement |
| #352 | Closes | CD-23 | The handler is replaced; the simplifications hold in its replacement |
| #354 | Closes | CD-23 | Deleted |
| #355 | Closes | CD-5 | `HttpSyntaxTest` |
| #356 | Already | — | The descriptor ladder was deleted by #601 |
| #357 | Closes | CD-24 | Existing tests unchanged; all of the issue's changes but its one-line `linkedMapOf(…)`; CD-24 says why not that one |
| #358 | Closes | CD-23 | `parse` searches `entries` |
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
| #423 | Closes | CD-22 | Deleted; one logger for all streams |
| #426 | Closes | CD-13 | Deleted |
| #427 | Closes | CD-30 | Deleted; `CFG-36`'s Appendix C row follows |
| #428 | Closes | CD-26 | The passages are deleted |
| #429 | Closes | CD-30 | Deleted |
| #448 | Comment | — | #601 records a body as the caller reads it. Dropping the opt-in read-ahead stays declined (approved design §7.3) |
| #449 | Closes | CD-9 to CD-11, CD-33 | `ErrorBoundaryTest`; the comment's request body in `HttpTransportContract`, at 10 and 70,000 bytes |
| #450 | Closes | CD-15, CD-16 | `create(BufferedSource)` is deleted; `ResponseBody.isReplayable`. A second `source()` keeps returning the same source, as `HTTP-41` requires |
| #451 | Closes | CD-15 | `toReplayable(maxBytes)`; `openStream` rejected with its reason |
| #452 | Closes | CD-7, CD-16 | The dump lists no `componentN` on a model |
| #453 | Closes | CD-4 | `slice` and `canonicalProvider` are deleted; the rest landed with #601 |
| #455 | Closes | CD-34 | The kit is published, with a test for each §17 MUST a black box can check. Two of the helpers it proposes stay internal, for CD-34's reason |
| #456 | Closes | CD-12 to CD-14 | `SerdeContract`; M8, M41 and M58 as tests; `docs/codegen` records that generated models tie an SDK to one codec |
| #461 | Closes | CD-18, CD-19 | `PaginatorTest`, `AsyncPaginatorTest`, a typed-envelope sample |
| #462 | Closes | CD-18, CD-19 | `PaginatorTest`, `AsyncPaginatorTest`, a typed-envelope sample |
| #463 | Closes | CD-25 | `ClientCredentialsGrantTest`; a public caching credential stays declined (`SD-57`) |
| #464 | Closes | CD-23 | The family is deleted. Digest stays in core as an authenticator, not in a module of its own |
| #465 | Closes | CD-22 | `EventStreamTest`, and both adapters' suites |
| #466 | Closes | CD-17 | A JSON, a form, a multipart and a file operation; `{+name}`; M56 as a test |
| #470 | Closes | CD-9 | `errors` exists and nothing is left in `http.response.exception` |
| #474 | Closes | CD-3 | Option B, with no builder parameter; CD-3 says why not option A |
| #478 | Closes | CD-33 | The issue's `git grep` prints nothing |
| #482 | Closes | CD-33 | One exact-octet test per adapter defect, and one of the framing per method; items 5, 6, 8 and 9 as notes; its four questions are answered in the spec |
| #485 | Closes | CD-22 | README caveats, the KDoc, and why `XCUT-14` does not cap the live set |
| #486 | Closes | CD-30 | Its five items |
| #488 | Already | — | `ContextStoreTest` was deleted by #601 |
| #489 | Closes | CD-36 | The two tests, and the KDoc |
| #490 | Closes | CD-36 | KDoc and `SERDE-42` |
| #491 | Closes | CD-36 | The two tests, and the KDoc |
| #492 | Closes | CD-36 | A `Map<Tier, Int>` keyed by the instance `of` returns |
| #493 | Closes | CD-36 | A caller module named `"OpenEnumModule"`, and one named `"TristateModule"`, do not displace the SDK's |
| #494 | Closes | CD-12 | M14 as a test |
| #500 | Closes | CD-33 | A 4 MiB write against a 10-byte length allocates one slice |
| #501 | Closes | CD-33 | `TRANSPORT-18` reworded, in one id |
| #502 | Closes | CD-33 | KDoc and README |
| #503 | Closes | CD-33 | `testOnJdk21` has no filter |
| #504 | Closes | CD-33 | Three TLS and HTTP/2 rows |
| #506 | Closes | CD-6 | `CollectionAccessorsTest` |
| #508 | Closes | CD-35 | A planted `::addSuppressed` reddens the task |
| #516 | Closes | CD-24 | `HeaderGrammarTest` |
| #524 | Open | — | Closes by hand once #526 and #547 have |
| #526 | Comment | — | The engine shipped with #601. The comment gives what its "Done when" asks: the gate's allocation and latency figures, its 160 B margin, and the three answers |
| #567 | Open | §10 | Tracks features deferred until a consumer needs one |
| #579 | Already | — | `UrlRedactor` returns its sentinel for `mailto:` and keeps `file:/x?a=***` |
| #581 | Already | — | `RedirectStepTest` was deleted by #601 |
| #602 | Closes | CD-28 | The issue's test, its rows kept apart, with an uncaught-exception handler installed |
| #603 | Closes | CD-21 | The issue's test |
| #604 | Closes | CD-27 | `ForkDeadlineTest`: M5's fork sleeps its full 200 ms. The issue's own test prints the same as before, for CD-27's reason |
| #605 | Closes | CD-30, CD-35 | The build check |
| #618 | Closes | CD-30 | A `SECRET@h` row, seen to fail with the check removed, and each of the other guards removed in turn |
| #619 | Closes | CD-30 | The gate: `NoopTracer` costs what no tracer costs |
| #620 | Closes | CD-22 | A Java mapper compiled with `-Xlint:unchecked -Werror` |
| #621 | Closes | CD-30 | KDoc |
| #622 | Closes | CD-34 | `sdk-core` has no test-fixtures variant |

**Not labelled `sdk-core`, but finished here:** #233 (CD-3), #273 (CD-34), #274 (CD-33), #278 (CD-26), #431 (CD-14),
#433 (CD-4), #457 (CD-34), #473 (CD-2), #547 (CD-34). Re-read each whole before closing it.
