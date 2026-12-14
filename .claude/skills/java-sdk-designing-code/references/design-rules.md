# Design rules

What production Kotlin is held to as it is written: what a builder accepts; how body text, a URL path
value, a foreign value and an outside number are handled; how a transport fails and how a body is sent or
sent again; how a response, view or delegate is closed; how a source is read; how a Java implementation's
null return is caught; how a failure raised while handling another is kept; how interrupts and
cancellation travel; what bounds remote input; where a credential or secret may go; and when a
declaration may be added. `references/deciding-once.md` holds the facts decided once.

## Reject at build() what no call can honour, and drop nothing silently
`builder-rejects-unusable-settings`

- **Rule.** `build()` rejects a setting that would make each call throw or that a transport cannot
  apply, with an `IllegalArgumentException` naming it: a zero or negative timeout, a negative count,
  a proxy type it cannot route. A positive timeout under the native unit clamps up to it, never
  truncating to zero. A value dropped for a fallback the spec names is logged at WARN, as
  `JdkHttpTransport` logs `ProxyOptions.challengeHandler` (`docs/product-spec.md` HTTP-35,
  TRANSPORT-6, TRANSPORT-30).
- **Why.** A negative `maxRetries` meant "use the default" until #209;
  `responseTimeout(Duration.ZERO)` builds and every request throws, and OkHttp drops a
  sub-millisecond timeout (#329); a SOCKS proxy on the JDK transport goes direct, unlogged (#278).
- **Probe.** At `941cb74`, the JDK transport built with `responseTimeout(Duration.ZERO)` throws
  `IllegalArgumentException: Invalid duration: PT0S` from `execute`; built with a
  `ProxyOptions.Type.SOCKS5` proxy, its private `client`'s `proxy()` is empty.

## Encode and decode body text in the charset its media type declares
`charset-from-the-media-type`

- **Rule.** Code turning text into body bytes, or body bytes into text, uses `mediaType?.charset`,
  falls back to UTF-8 only when none is declared or it is unknown, and names the charset it used in
  any `Content-Type` it emits (`docs/product-spec.md` HTTP-42, OBS-38).
- **Why.** Log previews decoded every body as UTF-8 until #99 (#25);
  `RequestBody.create(String, MediaType)` encodes UTF-8 under a Latin-1 `Content-Type` (#299).
- **Probe.** `git grep -n 'UTF_8' -- 'sdk-core/src/main/*.kt'` lists the sites; each with a media
  type in reach takes its charset. At `941cb74`,
  `RequestBody.create("héllo", MediaType.parse("text/plain; charset=ISO-8859-1"))` writes 6 bytes,
  the UTF-8 form, not Latin-1's 5.

## Reject `.` and `..` as a value placed in a URL path
`path-parameter-rejects-dot-segments`

- **Rule.** Code placing a caller- or server-supplied value into a URL path rejects a value equal to
  `.` or `..` with `IllegalArgumentException`. Percent-encoding the dots is no defence: OkHttp's
  `HttpUrl` treats `%2e%2e` as `..`. Where `%` passes through unescaped, as a reserved expansion
  would, the encoded spellings are rejected too.
- **Why.** `OperationRequestAssembler` turns `id=".."` under `/accounts/{id}/statements` into
  `/accounts/../statements`, which OkHttp normalises to `/v1/statements`, another resource (#267;
  `docs/product-spec.md` SEAM-27).
- **Probe.** An `OperationParams` with that template and `pathParams()` of `mapOf("id" to "..")`,
  then `"."`: `toRequest("https://host/v1")` throws for each.

## Map a value from outside the SDK with a branch for unknown values
`total-mapping-of-foreign-values`

- **Rule.** A function mapping a value the SDK does not define (a dependency's enum such as
  `HttpClient.Version` or `okhttp3.Protocol`, a server status code) onto an SDK type has a branch
  for unknown values (`else ->`, a generic instance) that matches its KDoc, and a test passing an
  unlisted value. It never throws `NoWhenBranchMatchedException` or rejects an unregistered code
  (`docs/product-spec.md` TRANSPORT-24).
- **Why.** `Status.fromCode` threw on vendor codes such as 499 and 520–526 until #8; the JDK
  transport's `toSdkProtocol` throws `NoWhenBranchMatchedException` for `HTTP_3` on JDK 27, though
  its KDoc promises HTTP/1.1 (#280).
- **Probe.** At `941cb74`,
  `git grep -n -A8 'fun toSdkProtocol' -- 'sdk-transport-*/src/main/*' | grep -E 'toSdkProtocol|else ->'`
  prints an `else ->` under the OkHttp mapping only.

## Make arithmetic on outside numbers saturate, clamp or fail soft
`outside-numbers-cannot-overflow`

- **Rule.** Arithmetic on a number from a server, a configuration value or a long-lived counter
  saturates, clamps or is caught: `Duration.ofMinutes`, `ofHours`, `ofDays`, `multiplyExact` and
  `toNanos` throw `ArithmeticException`, and an `Int` counter wraps negative. An accessor
  documented never to throw (`docs/product-spec.md` CFG-5) returns its default on overflow.
- **Why.** The Digest nonce count rendered negative after 2^31 requests (`c1fe733`); an
  out-of-range retry delay overflowed `toNanos()` mid-retry until #8;
  `Configuration.parseDuration("200000000000000d")` throws `ArithmeticException` at `941cb74`
  (#291).
- **Probe.** At `941cb74`,
  `git grep -nE 'Duration\.of(Minutes|Hours|Days)\(n\)' -- 'sdk-*/src/main/**.kt'` prints
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/config/Configuration.kt` lines 229-231, outside
  any `try`.

## Surface each failure of a public operation or SPI as a type its contract names
`failures-surface-as-the-declared-type`

- **Rule.** Every failure path of a public operation or SPI implementation surfaces as a type its
  `@Throws`, KDoc or `docs/product-spec.md` names (XCUT-4, TRANSPORT-20). A transport's `execute`
  runs request adaptation (`toURI()`, header and body adapters), dispatch and response adaptation
  inside the `try` that maps failures to `IOException`, with any other exception as the cause; a
  header the native grammar rejects is dropped, not failed (TRANSPORT-12). Each checked exception
  carries `@Throws`, constructors included, and a category exception is the supertype of the
  specific ones it covers.
- **Why.** OkHttp's `IllegalArgumentException` for a body-less POST escaped `execute` until #82;
  `catch (ServerErrorException)` misses a 500, as `InternalServerErrorException` extends
  `HttpException` (#250); Java cannot catch the `NoSuchFileException` `FileRequestBody`'s
  constructor throws (#298).
- **Probe.** At `941cb74`, `JdkHttpTransport.builder().build().execute(Request.get(server.url("/search").toString() + "?q=a b"))`
  against `MockWebServer` throws `java.net.URISyntaxException`, which `catch (IOException)` misses.

## Fail the send when a request body's write fails
`body-write-failure-aborts`

- **Rule.** Where a transport pumps `RequestBody.writeTo` into a pipe or a native sink, a throw from
  `writeTo` reaches the native client as an error, never an end of stream: no `use {}` or
  `finally` closes that pipe or sink normally on the failure path, and the send fails rather than
  ship a truncated body (`docs/product-spec.md` TRANSPORT-18). Until #455's conformance suite
  lands, a test fails a body write midway on both transports.
- **Why.** The JDK transport closed its pipe normally after `writeTo` threw, so a 128 KiB body
  failing after 8 KiB reached the server chunked as 8 KiB and `execute` returned 200 (#229, fixed by
  #141).
- **Probe.** At `941cb74`, send that body, replayable so the piped path runs, through
  `JdkHttpTransport` to `MockWebServer`: the call returns 200 and the server records 8192 bytes.

## Close each Response a path drops, and leave open the one it returns
`close-what-you-abandon`

- **Rule.** At each exit of code holding a `Response` (a throw from a user predicate, hook, logger
  or request rebuild, a transform to failure, a cycle or cap stop), a response the code drops is
  closed before the exit, a close failure added as suppressed, and the one it returns stays open
  (`docs/product-spec.md` SEAM-30, REDIR-22). One close-on-throw guard spans the
  region, not one per call, and a test per exit counts closes
  (`.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#failure-path-tests-count-closes`).
- **Why.** `DefaultRedirectStep` leaked the 3xx when `recreateRedirectRequest` threw, then closed
  the one it returned on a cycle (`b86a98c`, `796d9b6`); a throwing retry predicate leaked until #13;
  a throwing `shouldRedirect` still leaks it (#282).
- **Probe.** At `941cb74`,
  `HttpPipelineBuilder(client).append(DefaultRedirectStep(HttpRedirectOptions(shouldRedirect = HttpRedirectPredicate { error("boom") }))).build().send(request)`,
  over a client answering 302 with a body counting `close()`, throws `boom` with zero closes.

## Release a resource-holding view on every exit, a short-circuited Stream included
`views-release-on-every-exit`

- **Rule.** An `Iterable`, `Iterator` or `Stream` over closeable pages, responses or events
  releases what it holds at exhaustion, on a failure, and on an early `break` or short-circuit
  terminal (`findFirst`, `limit`, `anyMatch`) followed by close. A `Stream` built over it registers
  that release with `onClose`, so try-with-resources on the `Stream` alone releases it.
- **Why.** `PagedIterable.byPage()` leaked a connection on partial consumption (#30, fixed by #202);
  `byPage().stream().findFirst()` stranded the held page because the `Stream` had no `onClose`
  (#203, fixed by #207); `docs/product-spec.md` PAGE-11, PAGE-12.
- **Probe.** Replace `stream.onClose(onClose)` with `stream` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/pagination/PaginationInternal.kt`:
  `./gradlew :sdk-core:test --tests 'org.dexpace.sdk.core.pagination.PaginatorCloseTest'` reddens.
  A new view needs a close-counting resource and a test per exit.

## Set a close-once guard whether or not the close throws, on every close path
`close-once-guard-in-finally`

- **Rule.** A guard promising a single close is set by a compare-and-set before the close or in a
  `finally` around it, and every path that closes the resource (the wrapper's `close()`, a
  handed-out source's `close()`, a drain's `use {}`) goes through that one guard
  (`docs/product-spec.md` BODY-27).
- **Why.** `LoggableResponseBody` closed its delegate twice when an inner source bypassed the guard
  (#15, fixed by #80), when a drain failure left it unset (`ccc72c7`), and when a throwing `close()`
  left it unset (#115, fixed by #137).
- **Probe.** Move `delegateClosed = true` out of the `finally` in `closeDelegateOnce` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/response/LoggableResponseBody.kt`:
  `./gradlew :sdk-core:test --tests 'org.dexpace.sdk.core.http.response.LoggableResponseBodyTest'`
  fails `delegate whose close throws is invoked only once across two close calls()`. A new guard
  needs a test whose resource throws on close, closed twice.

## End a read loop on -1 only, and throw on a 0-byte read
`pump-rejects-zero-read`

- **Rule.** A loop pumping a `Source` or an `InputStream` handles three results: `-1` ends it, a
  positive count advances it, and `0` for a positive request throws `IOException` naming the
  contract violation (`docs/product-spec.md` IO-1). A loop testing only `!= -1` or `< 0` spins;
  one ending on `0` truncates. A test's zero-read source is a `BufferedSource` itself, as
  `Io.provider.bufferedSource` reads a wrapped `0` as `-1`.
- **Why.** `writeAllInto` took `0` as end of stream until #13; `LoggableResponseBody`'s drain spun
  until #80 (#14); `bufferErrorBody` and `ResponseHandler`'s discard loop still spin (#476).
- **Probe.** At `941cb74`,
  `git grep -n -A2 -E 'while \(.*\.read\(|val n = (src|stream)\.read\(' -- 'sdk-core/src/main/**.kt'`
  prints `ResponseHandler.kt:101`, `ResponseExtensions.kt:76` and `HttpException.kt:128`, none
  with a zero check, and `throwOnError()` on a 500 whose body source returns `0` is still running
  after 2 s.

## Read no byte past what the consumer asked for on a live source
`no-read-ahead-on-a-live-source`

- **Rule.** A parser or wrapper between a network source and its consumer returns as soon as the
  bytes it holds complete the unit asked for: it looks past a delimiter only into bytes already
  buffered, and does not drain ahead to fill a preview before handing the response on.
- **Why.** After a lone CR, `ServerSentEventReader.readLine` calls `exhausted()`, so `data: a\r\r`
  waits for the next event's bytes (#258; `docs/product-spec.md` SSE-2); with body logging on,
  `DefaultInstrumentationStep` drains a preview before returning, so an SSE response waits for the
  cap (#448).
- **Probe.** Give `Io.provider.source(input)` an `InputStream` that throws once its bytes are
  served: `ServerSentEventReader(source).next()` returns the event for both `data: a\n\n` and
  `data: a\r\r`.
