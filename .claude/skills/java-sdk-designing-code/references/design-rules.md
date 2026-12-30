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
- **Probe.** An `OperationRequest` with that template and `pathParams()` of `mapOf("id" to "..")`,
  then `"."`: `toRequest("https://host/v1")` throws for each.

## Map a value from outside the SDK with a branch for unknown values
`total-mapping-of-foreign-values`

- **Rule.** A function mapping a value the SDK does not define (a dependency's enum such as
  `java.net.http.HttpClient.Version` or `okhttp3.Protocol`, a server status code) onto an SDK type
  has a branch for unknown values (`else ->`, a generic instance) that matches its KDoc, and a test
  passing an unlisted value. It never throws `NoWhenBranchMatchedException` or rejects an
  unregistered code (`docs/product-spec.md` TRANSPORT-24).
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
  `Configuration.parseDuration("200000000000000d")` threw `ArithmeticException` at `941cb74`
  (#291).
- **Probe.** At `941cb74`,
  `git grep -nE 'Duration\.of(Minutes|Hours|Days)\(n\)' 941cb74 -- 'sdk-*/src/main/**.kt'` prints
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
  ship a truncated body (`docs/product-spec.md` TRANSPORT-18). Cover mid-write body failure on both
  transports (through `HttpTransportContract` in `sdk-plugin-testing` or each transport's suite).
- **Why.** The JDK transport closed its pipe normally after `writeTo` threw, so a 128 KiB body
  failing after 8 KiB reached the server chunked as 8 KiB and `execute` returned 200 (#229, fixed by
  #141).
- **Probe.** At `941cb74`, send that body, replayable so the piped path runs, through
  `JdkHttpTransport` to `MockWebServer`: the call returns 200 and the server records 8192 bytes.

## Close each Response a path drops, and leave open the one it returns
`close-what-you-abandon`

- **Rule.** At each exit holding a `Response` (a throw from a predicate, hook, logger or rebuild, a
  transform to failure, a cycle or cap stop), close any response dropped before exiting (close
  failures suppressed) and leave the returned one open (`docs/product-spec.md` SEAM-30, REDIR-22).
  One close-on-throw guard spans the region, not one per call; test close counts per exit
  (`.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#failure-path-tests-count-closes`).
- **Why.** The old redirect step leaked the 3xx when `recreateRedirectRequest` threw, then closed
  the one it returned on a cycle (`b86a98c`, `796d9b6`); a throwing retry predicate leaked until #13;
  `shouldRedirect` throwing leaked until `RedirectStage` wrapped the hop loop (#282).
- **Probe.** `HttpPipeline.builder(transport).install(Redirect.builder().redirectPredicate { error("boom") }.build()).build().send(request)`
  over a 302 with a close-counting body throws `boom` with one close (at `941cb74`, the old
  redirect step threw with zero closes).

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
- **Why.** The old logging response body closed its delegate twice when an inner source bypassed the
  guard (#15, fixed by #80), when a drain failure left it unset (`ccc72c7`), and when a throwing
  `close()` left it unset (#115, fixed by #137).
- **Probe.** Move `closed.compareAndSet(false, true)` after `original.close()` in `close` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/plugins/ObservedResponseBody.kt`:
  `./gradlew :sdk-core:test --tests 'org.dexpace.sdk.core.http.pipeline.plugins.ObservedResponseBodyTest'`
  fails its throwing-close test. A new guard needs a test whose resource throws on close, closed twice.

## End a read loop on -1 only, and throw on a 0-byte read
`pump-rejects-zero-read`

- **Rule.** A loop pumping a `Source` or an `InputStream` handles three results: `-1` ends it, a
  positive count advances it, and `0` for a positive request throws `IOException` naming the
  contract violation (`docs/product-spec.md` IO-1). A loop testing only `!= -1` or `< 0` spins;
  one ending on `0` truncates. A test's zero-read source is a `BufferedSource` itself, as
  `Io.provider.bufferedSource` reads a wrapped `0` as `-1`.
- **Why.** `writeAllInto` took `0` as end of stream until #13; the old logging response body's
  drain spun until #80 (#14); `bufferErrorBody`'s and `ResponseHandler`'s loops spun until
  `readNonZero`, now `readStrict`, replaced them (#476).
- **Probe.** `git grep -n 'readStrict' -- 'sdk-core/src/main/**.kt'` lists the converted loops,
  and `git grep -n -E '[.]read\(' -- 'sdk-core/src/main/**.kt'` lists any remaining raw `read(`
  call to inspect for zero-read handling.

## Read no byte past what the consumer asked for on a live source
`no-read-ahead-on-a-live-source`

- **Rule.** A parser or wrapper between a network source and its consumer returns as soon as the
  bytes it holds complete the unit asked for: it looks past a delimiter only into bytes already
  buffered, and does not drain ahead to fill a preview before handing the response on.
- **Why.** After a lone CR, the old reader waited for the next event's bytes (#258;
  `docs/product-spec.md` SSE-2); with body logging on, the old instrumentation step drained a
  preview before returning (#448). Both are fixed by push-based `ServerSentEventParser` and
  record-as-read `ObservedResponseBody` (`BODY-38`).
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
  (`PaginationStrategy`, `SseMapper`) while it holds a response or stream, it checks each
  return declared non-null for `null` inside the scope that closes the resource, and fails naming
  the implementation. Kotlin inserts no null check on such a return, so the
  `NullPointerException` or `NoWhenBranchMatchedException` is thrown outside that scope and the
  resource stays open.
- **Why.** A Java `SseEventMapper` returning `null` failed with `NoWhenBranchMatchedException` and
  left the stream open (#309); a Java `PaginationStrategy` returning `null` threw
  `NullPointerException` and leaked the page response (#477).
- **Probe.** At `941cb74`, an `SseEventMapper` built by `java.lang.reflect.Proxy` to return `null`,
  over `SseStream.from(source, Closeable { closes.incrementAndGet() })`:
  `TypedSseStream(stream, mapper).iterator().hasNext()` fails with `NoWhenBranchMatchedException`
  and `closes` stays 0.

## Attach a failure raised while handling another to the original, never in its place
`secondary-failure-keeps-the-original`

- **Rule.** Attach any failure in cleanup, close, fallback, retry trail or error-body read to the
  in-flight failure or HTTP error as suppressed, letting the original propagate (bar fatal `Error`,
  RETRY-25). Use Kotlin's `t.addSuppressed(x)` (skips `x === t`), never `t::addSuppressed`, which
  throws on self (#508).
- **Why.** A re-driven one-shot body's `IllegalStateException` hid `IOException` (#16, #82);
  `exception::addSuppressed` in the old retry step threw on a reused exception (#222); a failed
  error-body read surfaced `IOException`, not `NotFoundException` (#255).
- **Probe.** `git grep -n '::addSuppressed' 941cb74 -- '*/src/main/**'` printed three lines in
  the old retry step. Make each new cleanup throw the in-flight instance: the original surfaces.

## Tell cancellation from a timeout by the interrupt flag, never by type alone
`interrupt-or-timeout-by-flag`

- **Rule.** Decide cancellation by `Thread.currentThread().isInterrupted` or the cancel flag, never
  type alone: `SocketTimeoutException` and `InterruptedIOException` with no interrupt pending are
  retryable timeouts leaving the flag clear (`docs/product-spec.md` XCUT-1, XCUT-2). Map
  `ClosedByInterruptException` to `InterruptedIOException` keeping the flag. Test each.
- **Why.** JDK transport set the flag on read timeout until #209; the old retry step set it after
  `InterruptedIOException("timeout")` and stopped retrying (#248); an interrupt in
  `FileRequestBody.writeTo` surfaced as `ClosedByInterruptException` (#297).
- **Probe.** At `941cb74`, the old retry step (fixed zero delay, max retries 2) on one
  `InterruptedIOException("timeout")` sent once and set the flag; with the flag set,
  `FileRequestBody(file).writeTo(Io.provider.buffer())` threw `ClosedByInterruptException`.

## Set the interrupt flag only to restore one this code caught, and check it before each re-send
`interrupt-flag-only-restored`

- **Rule.** Call `Thread.currentThread().interrupt()` only to restore a caught interrupt; clear it
  only on a thread this code interrupted; restore it in `catch (Throwable)` around user code before
  completing a future (`CLAUDE.md`, "Conventions"; `docs/product-spec.md` XCUT-1). Check the flag before every
  re-send, zero-delay included (`docs/architecture.md`, "Cancellation"; RETRY-23).
- **Why.** The old future helper cleared the flag inline (#259); zero-delay retry kept re-sending
  on an interrupted thread (#283); the old bearer provider's `fetchAsync` left it clear (#294).
- **Probe.** At `941cb74`, that helper on `Executor { it.run() }` with a self-interrupting task
  left the flag clear; the old retry step (fixed zero delay, max 5) over six 503s sent 6 times.

## Return the future whose cancel reaches the work
`cancel-reaches-the-work`

- **Rule.** A public method returning a `CompletableFuture` hands back the future its cancel hook
  watches, or one whose completion settles that future. A `thenApply`, `thenCompose` or `handle`
  derivative cancels only itself and leaves the worker, walk, attempt or timer running
  (`docs/product-spec.md` CALL-9, PIPE-57).
- **Why.** `AsyncPaginator.collectAllAsync()` returned `startWalk(...).thenApply { items }`, so
  cancelling it reached neither the in-flight page nor the walk, while `forEachAsync`, returning the
  walk's own future, aborted both (#237).
- **Probe.** In `sdk-core` at `941cb74`, `cancel(true)` on the old interruptible-future helper
  interrupted the task; returning `result.thenApply { it }` from it left the returned future
  cancelled while the task kept waiting.

## Bound every process-lived map whose keys a server or caller chooses
`bound-maps-keyed-by-remote-input`

- **Rule.** A map or set held by an `object`, a companion or a shared instance and keyed by header
  names, nonces, URLs or other remote input has a hard cap and drains back under it in a loop after
  each insert, as `nonceCounters` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/auth/DigestChallengeHandler.kt` does
  (`docs/product-spec.md` XCUT-14).
- **Why.** `HttpHeaderName.fromString` interned every response header name seen by the old logging
  steps without bound (#302); the Digest nonce map stayed over its cap after concurrent bursts until #8.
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

## Send no credential with a request re-aimed off the trusted origins by a response
`credentials-stay-with-trusted-origins`

- **Rule.** A request re-aimed by a response (redirect `Location`, `Link` `rel="next"`, 401 replay)
  off the trusted origins or onto `http` carries no credential: none copied from the sent or
  template request, none re-added by a hook or challenge hook (`docs/product-spec.md` TRUST-3,
  TRUST-9, REDIR-7, REDIR-9, PAGE-23, PAGE-37, AUTH-29).
- **Why.** A redirect forwarded a custom-header key to a foreign host (#228); a challenge hook
  replayed it over `http` (#244); a cross-origin `Link` carried `Authorization` (#268).
- **Probe.** Through `Redirect` and `Auth` with
  `ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-Api-Key"), "secret")`, a
  `FakeHttpTransport` answering `302` to another host must not receive `X-Api-Key`.

## Let a secret reach a log, message or toString only through a redactor
`secrets-leave-only-through-a-redactor`

- **Rule.** Pass URLs, headers, credentials and proxy settings to log fields, exceptions or
  `toString` only through `UrlRedactor` or a masking `toString`; override `data class` `toString`,
  and keep folded MDC allow-listed (XCUT-19, TRANSPORT-30 in `docs/product-spec.md`). Unresolvable
  `Location` values (`REDIR-28`) also use `UrlRedactor.redact` — no raw carve-out.
- **Why.** `ProxyOptions` logged `HTTPS_PROXY`'s `user:pass@` (#231); `Headers`, `Request` and
  `AuthorizationHeader` printed `Authorization`/`Cookie` (#303); `BearerToken.toString()` printed
  the token until #8.
- **Probe.** `git grep -n -E '\.field\("[a-z_.]*url' -- '*/src/main/*'` lists URL log fields (lines
  212, 222 and 234 of `ProxyOptions.kt` at `941cb74` passed raw `url`).
  `git grep -n -E 'data class' -- 'sdk-core/src/main/*'` lists generated `toString`s.

## Build a redactor's output only from parts it split out and judged safe
`redactor-masks-what-it-cannot-parse`

- **Rule.** A redactor (`sdk-core/src/main/kotlin/org/dexpace/sdk/core/instrumentation/UrlRedactor.kt`,
  OBS-11 to OBS-14 in `docs/product-spec.md`) emits only the components its parser split
  out and classified. It returns its input verbatim only where the parse proved every
  secret-bearing part absent, never on a fast path keyed to a parser field that can read null while
  the text still holds the part, nor on a parse failure; a part its split leaves joined (a second
  `@`, a `;` pair, a fragment's `key=value` token, an unknown scheme) is masked.
- **Why.** A second `@` made `URL.userInfo` null, so the fast path logged the password (#230);
  `;sig=` rode an allow-listed value (#313); fragment `key=value` tokens were logged verbatim until
  `6458a94`.
- **Probe.** At `941cb74`,
  `git grep -n -E '^\s+raw$|value else' 941cb74 -- 'sdk-core/src/main/kotlin/org/dexpace/sdk/core/instrumentation/UrlRedactor.kt'`
  prints both verbatim returns, and
  `UrlRedactor.redact(URL("https://bob@corp.com:TOKEN@api.example.com/v1"))` returned `TOKEN`.

## Add a declaration or branch only with the production code that uses it
`no-declaration-without-a-production-caller`

- **Rule.** Each function, override, option, parameter and branch a change adds has a `src/main`
  caller in it or waits for the feature calling it, bar a guard
  `.claude/skills/java-sdk-reviewing-prs/references/testing.md#guard-no-input-observes` keeps. One
  only tests call goes with its test and any dependency only it reached; no KDoc says the SDK calls
  what nothing calls. An issue or
  `docs/product-spec.md` requirement asking for one excepts it, unless an issue records the
  requirement only described code (#419).
- **Why.** `getAnnotation` and `hasAnnotation`, called only by tests, made `sdk-core` ship
  `kotlin-reflect` (#418); KDoc said the pipeline called `newTracer`, which nothing did (#365);
  no `JdkHttpTransport` passed an `ownedExecutor`, so its `close()` branch never ran (#393).
- **Probe.** `git grep -n -w -E 'getAnnotation|hasAnnotation' 941cb74 -- 'sdk-*/src/main/*.kt'`
  prints only its deleted file; for an added name, it prints more than the declaration.
