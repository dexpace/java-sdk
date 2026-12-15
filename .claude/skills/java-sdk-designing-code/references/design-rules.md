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

## Make arithmetic on outside numbers saturate, clamp, fail soft, or wrap as a requirement says
`outside-numbers-cannot-overflow`

- **Rule.** Arithmetic on a number from a server, a configuration value or a long-lived counter
  saturates, clamps, is caught or, where a requirement says so, wraps (AUTH-18 keeps the nonce
  count's low 32 bits), never going negative: `Duration.ofMinutes`, `ofHours`, `ofDays`, `multiplyExact` and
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

- **Rule.** Every failure of a public operation or SPI implementation surfaces as a type its
  `@Throws`, KDoc or `docs/product-spec.md` names (XCUT-4, TRANSPORT-20). A transport maps an
  undeclared checked exception, as `toURI()`'s `URISyntaxException`, to `IOException` with it as
  cause; a copied body's own write failure propagates unchanged, a streamed one as the
  transport-failure type (TRANSPORT-18); a header the native grammar rejects is dropped
  (TRANSPORT-12). Each checked exception carries `@Throws`, constructors included; a category
  exception is the supertype of the specific ones it covers.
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

## Check replayability before any path writes a request body again
`one-shot-body-written-once`

- **Rule.** A path that may send a `Request` more than once (retry, redirect, auth replay, the next
  page, a transport's fallback or re-subscription) writes its body again only if `isReplayable()`,
  else declines (BODY-4, TRANSPORT-18), never buffering it whole by `toReplayable()`, which #319
  allows only for a paginator's template body. A one-shot body is written at most once
  (`docs/product-spec.md` TRANSPORT-17, XCUT-10).
- **Why.** Retries re-sent one-shot PUT bodies and masked the 503 with `IllegalStateException`
  (#13); the JDK transport's fallback re-drove a consumed body (#82); every pagination strategy
  sends the initial one-shot body again for page 2 (#319).
- **Probe.** At `941cb74`, a `Paginator` with `CursorPaginationStrategy` over a POST whose body is
  `RequestBody.create(stream, 1L)` on a stream without mark support, against a client writing each
  body, fails page 2 with `IllegalStateException: OneShotInputStreamRequestBody.writeTo was already called`.

## Check a Java implementation's return for null inside the scope that releases the resource
`java-null-inside-the-release-scope`

- **Rule.** Where Kotlin calls a `fun interface` or SPI a Java class may implement
  (`PaginationStrategy`, `SseEventMapper`) while it holds a response or stream, it checks each
  return declared non-null for `null` inside the scope that closes the resource, and fails naming
  the implementation. Kotlin inserts no null check on such a return, so the
  `NullPointerException` or `NoWhenBranchMatchedException` is thrown outside that scope and the
  resource stays open.
- **Why.** A Java `SseEventMapper` returning `null` fails with `NoWhenBranchMatchedException` and
  leaves the stream open (#309); a Java `PaginationStrategy` returning `null` throws
  `NullPointerException` and leaks the page response (#477).
- **Probe.** At `941cb74`, an `SseEventMapper` built by `java.lang.reflect.Proxy` to return `null`,
  over `SseStream.from(source, Closeable { closes.incrementAndGet() })`:
  `TypedSseStream(stream, mapper).iterator().hasNext()` fails with `NoWhenBranchMatchedException`
  and `closes` stays 0.

## Attach a failure raised while handling another to the original, never in its place
`secondary-failure-keeps-the-original`

- **Rule.** A failure in a cleanup, close, fallback, retry trail or error-body read, while a failure
  or HTTP error status is in flight, is attached to the original as suppressed, and the original
  propagates with its type and data, bar a fatal `Error`, which RETRY-25 surfaces with no trail. Call `t.addSuppressed(x)`, Kotlin's extension that skips
  `x === t`, never the reference `t::addSuppressed`, the JDK member that throws on self
  (#508).
- **Why.** A re-driven one-shot body's `IllegalStateException` hid the `IOException` (#16, fixed by
  #82); `exception::addSuppressed` in `DefaultRetryStep` threw on a reused exception (#222); a
  failed error-body read surfaces an `IOException`, not `NotFoundException` (#255).
- **Probe.** `git grep -n '::addSuppressed' -- '*/src/main/**'` prints three `DefaultRetryStep.kt`
  lines at `941cb74`. Make each cleanup a change adds throw the in-flight instance: the original
  surfaces.

## Tell cancellation from a timeout by the interrupt flag, never by type alone
`interrupt-or-timeout-by-flag`

- **Rule.** Code mapping an I/O failure decides cancellation by `Thread.currentThread().isInterrupted`
  or a flag the cancel path set, never by type alone: a `SocketTimeoutException`, a subtype of
  `InterruptedIOException`, and an `InterruptedIOException` with no interrupt pending are retryable
  timeouts that leave the flag clear (`docs/product-spec.md` XCUT-1, XCUT-2). A
  `ClosedByInterruptException`, an `IOException` but no `InterruptedIOException`, maps to
  `InterruptedIOException` with the flag kept. A test drives each.
- **Why.** The JDK transport set the caller's flag on a read timeout until #209; `DefaultRetryStep`
  sets it after an OkHttp-shaped `InterruptedIOException("timeout")` and stops retrying (#248); an
  interrupt during `FileRequestBody.writeTo` surfaces as a retryable `ClosedByInterruptException`
  (#297).
- **Probe.** In `sdk-core` at `941cb74`, a `DefaultRetryStep` under
  `HttpRetryOptions.fixed(2, Duration.ZERO)` whose client throws one
  `InterruptedIOException("timeout")` on a clear flag sends once and sets the flag; with the flag
  set, `FileRequestBody(file).writeTo(Io.provider.buffer())` throws `ClosedByInterruptException`.

## Set the interrupt flag only to restore one this code caught, and check it before each re-send
`interrupt-flag-only-restored`

- **Rule.** Code calls `Thread.currentThread().interrupt()` only to restore an interrupt it caught,
  and clears the flag only on a thread it interrupted; a `catch (Throwable)` around user code
  restores the flag before it completes a future (`CLAUDE.md`, "Conventions";
  `docs/product-spec.md` XCUT-1). A retry loop checks the flag before every re-send, zero-delay
  ones included (`docs/architecture.md`, "Cancellation"; RETRY-23).
- **Why.** `interruptibleFuture` clears the caller's flag when its executor runs the task inline
  (#259); a zero-delay retry keeps re-sending on an interrupted thread (#283);
  `BearerTokenProvider.fetchAsync` leaves an interrupted caller's flag clear (#294).
- **Probe.** In `sdk-core` at `941cb74`, `interruptibleFuture(Executor { it.run() })` over a task
  that interrupts itself and throws `InterruptedIOException` leaves the caller's flag clear; on an
  interrupted thread, `DefaultRetryStep` under `HttpRetryOptions.fixed(5, Duration.ZERO)` over six
  503s sends 6 times.

## Return the future whose cancel reaches the work
`cancel-reaches-the-work`

- **Rule.** A public method returning a `CompletableFuture` hands back the future its cancel hook
  watches, or one whose completion settles that future. A `thenApply`, `thenCompose` or `handle`
  derivative cancels only itself and leaves the worker, walk, attempt or timer running
  (`docs/product-spec.md` PIPE-33, CFG-18).
- **Why.** `AsyncPaginator.collectAllAsync()` returns `startWalk(...).thenApply { items }`, so
  cancelling it reaches neither the in-flight page nor the walk, while `forEachAsync`, returning the
  walk's own future, aborts both (#237).
- **Probe.** In `sdk-core` at `941cb74`, `cancel(true)` on
  `interruptibleFuture(executor) { latch.await() }` interrupts the task; with
  `result.thenApply { it }` returned from `interruptibleFuture` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/util/Futures.kt`, the returned future is
  cancelled and the task keeps waiting.

## Bound every process-lived map whose keys a server or caller chooses
`bound-maps-keyed-by-remote-input`

- **Rule.** A map or set held by an `object`, a companion or a shared instance and keyed by header
  names, nonces, URLs or other remote input has a hard cap and drains back under it in a loop after
  each insert, as `nonceCounters` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/auth/DigestChallengeHandler.kt` does
  (`docs/product-spec.md` XCUT-14).
- **Why.** `HttpHeaderName.fromString` interns every response header name the logging steps see,
  without bound (#302); the Digest nonce map stayed over its cap after concurrent bursts until #8.
- **Probe.** `git grep -n -E 'ConcurrentHashMap|newKeySet\(' -- 'sdk-*/src/main/*.kt'` lists the
  candidates; read each insert site for a cap. At `941cb74`, 10,000 calls of
  `HttpHeaderName.fromString("x-amz-meta-probe-$it")` grow its private `INTERN` map, read by
  reflection, by 10,000.

## Bound each buffer and loop that a caller's stream or a server's response sizes
`bound-what-callers-and-servers-size`

- **Rule.** A buffer filled from a caller's stream or a server's body holds at most a constant cap,
  never the declared length: `mark(length)` on a `BufferedInputStream` grows its array to that
  length. A loop a server advances stops when the server stops advancing, as on a repeated cursor
  or link, or at a finite cap.
- **Why.** Body logging buffered whole bodies until #13 capped capture at `bodyPreviewMaxBytes`;
  `RequestBody.create(BufferedInputStream, length)` buffers a whole upload in memory (#240;
  `docs/product-spec.md` BODY-9); a server repeating one cursor pages forever under the default
  `maxPages` (#321; PAGE-10). #338 records both requirements as contradictions.
- **Probe.** Subclass `BufferedInputStream` to expose `buf.size`, and write a 4 MiB
  `RequestBody.create(probe, length)` into `Io.provider.buffer()`; serve `PagedIterable` one
  repeated `nextLink`. At `941cb74` the array grows to 4,194,304 bytes and paging runs past 1,000
  fetches.

## Send no credential with a request re-aimed off the seed origin by a response
`credentials-stay-with-the-seed-origin`

- **Rule.** A request built for a URL a response supplied (a redirect `Location`, a `Link`
  `rel="next"`, a 401 replay) whose target leaves the seed origin or drops to `http` carries no
  credential: none copied from the sent or template request (set by the AUTH stage or the
  caller), none re-added by a step or challenge hook (`docs/product-spec.md` AUTH-29). REDIR-7 and
  REDIR-9 strip a fixed list, which #228 faults, and PAGE-23 keeps the template's headers (#268):
  the fix amends all three. #514 will test it.
- **Why.** A redirect forwarded a custom-header key to the foreign host (#228); a challenge-hook
  subclass replayed it there over `http` (#244); a cross-origin `Link` carried `Authorization`
  (#268).
- **Probe.** Through `DefaultRedirectStep` and
  `KeyCredentialAuthStep(KeyCredential("secret", HttpHeaderName.fromString("X-Api-Key")))`, a
  `FakeHttpClient` answering `302` to another host records a second request with
  `X-Api-Key: secret`.

## Let a secret reach a log, message or toString only through a redactor
`secrets-leave-only-through-a-redactor`

- **Rule.** A URL, header set, credential or proxy setting reaches a log field, an exception message
  or cause, or a `toString` only through `UrlRedactor` or a masking `toString`; a `data class`
  holding one overrides the generated `toString`, and MDC folded into SDK events stays allow-listed.
  Read each new `.field(...)`, message template and such type against XCUT-19 and TRANSPORT-30
  (`docs/product-spec.md`); REDIR-28's malformed-`Location` event, logged raw, is the spec's one
  carve-out.
- **Why.** `ProxyOptions` logged `HTTPS_PROXY`'s `user:pass@` at WARN (#231); `Headers`, `Request`
  and `AuthorizationHeader` print `Authorization` and `Cookie` values (#303);
  `BearerToken.toString()` printed the token until #8.
- **Probe.** `git grep -n -E '\.field\("[a-z_.]*url' -- '*/src/main/*'` lists URL log fields: at
  `941cb74`, lines 212, 222 and 234 of `sdk-core/src/main/kotlin/org/dexpace/sdk/core/util/ProxyOptions.kt`
  pass the raw `url`. `git grep -n -E 'data class' -- 'sdk-core/src/main/*'` lists the generated
  `toString`s to read.

## Build a redactor's output only from parts it split out and judged safe
`redactor-masks-what-it-cannot-parse`

- **Rule.** A redactor (`sdk-core/src/main/kotlin/org/dexpace/sdk/core/instrumentation/UrlRedactor.kt`,
  OBS-11 to OBS-14 in `docs/product-spec.md`) emits only the components its parser split
  out and classified. It returns its input verbatim only where the parse proved every
  secret-bearing part absent, never on a fast path keyed to a parser field that can read null while
  the text still holds the part, nor on a parse failure; a part its split leaves joined (a second
  `@`, a `;` pair, a fragment's `key=value` token, an unknown scheme) is masked. #515 will generate the spellings.
- **Why.** A second `@` made `URL.userInfo` null, so the fast path logged the password (#230);
  `;sig=` rode an allow-listed value (#313); fragment `key=value` tokens were logged verbatim until
  `6458a94`.
- **Probe.** `grep -n -E '^\s+raw$|value else' sdk-core/src/main/kotlin/org/dexpace/sdk/core/instrumentation/UrlRedactor.kt`
  prints the verbatim returns; `UrlRedactor.redact(URL("https://bob@corp.com:TOKEN@api.example.com/v1"))`
  returns the input with `TOKEN`.

## Add a declaration or branch only with the production code that uses it
`no-declaration-without-a-production-caller`

- **Rule.** Each function, override, option, parameter and branch a change adds has a `src/main`
  caller in it or waits for the feature calling it, bar a guard
  `.claude/skills/java-sdk-reviewing-prs/references/testing.md#guard-no-input-observes` keeps. One
  only tests call goes with its test and any dependency only it reached; no KDoc says the SDK calls
  what nothing calls. An issue or
  `docs/product-spec.md` requirement asking for one excepts it, unless an issue records the
  requirement only described code (#419).
- **Why.** `getAnnotation` and `hasAnnotation`, called only by tests, make `sdk-core` ship
  `kotlin-reflect` (#418); KDoc says the pipeline calls `newTracer`, which nothing does (#365);
  no `JdkHttpTransport` passes an `ownedExecutor`, so its `close()` branch never runs (#393).
- **Probe.** At `941cb74`, `git grep -n -w -E 'getAnnotation|hasAnnotation' -- 'sdk-*/src/main/*.kt'`
  prints only `Annotations.kt`; for an added name, it prints more than the declaration.
