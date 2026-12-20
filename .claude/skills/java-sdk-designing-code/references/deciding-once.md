# Deciding once

Where a fact is decided once, by one implementation every path reaches: a policy, limit or constant, the
precedence of merged log keys, what a request may carry, which side owns a native client's default, logic both
transports need, and the redirect checks every request passes. `references/design-rules.md` holds the other
design rules.

## Define each policy and constant once, and call it from every twin
`decide-each-policy-once`

- **Rule.** Before writing a status set, classifier, re-send check, backoff formula, limit,
  default, constant or helper, search for code that already decides it (`Status`, `RetryUtils`,
  `IDEMPOTENT_METHODS`), as
  `.claude/skills/java-sdk-reviewing-prs/references/reuse.md#mechanism-exists` does, and call it.
  Declare shared values once in the narrowest scope both reach (`internal const`,
  `gradle/libs.versions.toml`).
- **Why.** The two retry stacks drifted on defaults, jitter and 408 until #97 (#38);
  `HttpExceptionFactory` kept 20 private `SC_*` constants beside `Status` (#339); the 8 KiB pump
  size is declared across several modules (#348).
- **Probe.** At `941cb74`,
  `git show 941cb74:sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/response/exception/HttpExceptionFactory.kt | grep -c 'private const val SC_'`
  prints 20; at #601's `f383b9f`, `git grep -nE '= *(8 \* 1024|8192L?)$' -- 'sdk-*/src/main/**.kt'`
  lists, among other 8 KiB limits, a pump or chunk size in eight files across three modules.

## Decide once the precedence of the keys a log event merges from several sources
`one-precedence-for-merged-keys`

- **Rule.** When one structured log event takes keys from several sources (the event-name tag,
  per-event fields, the logger's global context, the folded MDC), precedence is decided once,
  before `addKeyValue`, which appends rather than replaces, and every source, one added later
  included, passes through that check (`docs/product-spec.md` OBS-4, OBS-5). A test sets each
  source's key against each other source's and asserts it appears once, with the winning value.
- **Why.** A key in both the global context and a per-event field was emitted twice (#12, fixed by
  #81), and the `event` name tag collided with a user key (#116, fixed by #132).
- **Probe.** Delete `k == reservedEventKey ||` from `emitGlobalContext` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/instrumentation/LoggingEvent.kt`:
  `./gradlew :sdk-core:test --tests 'org.dexpace.sdk.core.instrumentation.LoggingEventTest'`
  fails `event name wins over a colliding globalContext event key, emitted once()`.

## Reject on every path into a `Request` what the spec has the model reject
`model-rejects-what-the-spec-rejects`

- **Rule.** Every path into a `Request` rejects a blank header name, a name byte outside printable
  ASCII, a value byte outside it bar HTAB, a body on GET, HEAD, TRACE or CONNECT (MUST:
  `docs/product-spec.md` XCUT-18, HTTP-7, HTTP-17), and a malformed or relative URL (SHOULD:
  HTTP-47). A check at one path holds at every other: `add`, `set`, `addAll`, `headers(Headers)`
  carrying an inbound `addUnsafeNonAscii` value, each `url` overload, `ETag.parse`. Transports keep
  the TRANSPORT-11 and TRANSPORT-12 drops. Until #455's suite lands, a test builds each bad value
  through each path.
- **Why.** CR/LF header names (#140) and a GET body (#135) built, then OkHttp threw where the JDK
  transport dropped them; non-ASCII headers built and both transports dropped them (#207).
- **Probe.** At `941cb74`,
  `Request.builder().url("https://h.example/").headers(Headers.builder().addUnsafeNonAscii("X-Name", "é").build()).build()`
  builds while `addHeader("X-Name", "é")` throws, and `Request.get("https://api.example/search?q=a b")`
  builds.

## Decide whether the SDK or the native client owns each native default
`native-defaults-pinned`

- **Rule.** For each native client a transport's `builder()` builds, list the defaults acting on
  what the pipeline sees (decompression, retries, follow-ups, what a timeout bounds, body
  framing), decide whether the SDK or the client owns each, and set each one the SDK contract
  contradicts (`docs/product-spec.md` TRANSPORT-2, TRANSPORT-5), so both reference transports
  match. Test each as
  `.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#transport-test-at-the-wire`
  says.
- **Why.** A managed `OkHttpTransport` re-sends a POST after a 503 with `Retry-After: 0` (#274); a
  gzip body reaches callers decoded on OkHttp, raw on the JDK transport (#212).
- **Probe.** Against `MockWebServer` at `941cb74`, through `OkHttpTransport.builder()`, a POST
  answered 503 with `Retry-After: 0`, then 200, reaches the server twice; a gzip body of
  `hello` reads as 5 bytes through `OkHttpTransport` and 25 through `JdkHttpTransport`.

## Write once, in sdk-core, the logic and helpers both transport modules need
`shared-transport-logic-in-core`

- **Rule.** Code that would read the same in `sdk-transport-okhttp` and `sdk-transport-jdkhttp`,
  bar the native call, lives once in `sdk-core`, each transport keeping only its native mapping,
  and a case both must pass is tested as
  `.claude/skills/java-sdk-verifying-changes/references/tests-that-bite.md#transport-test-at-the-wire`
  says. A helper `references/deciding-once.md#decide-each-policy-once` finds in the other
  transport, or `internal` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/internal`, where it
  stops at its module, moves to or is widened in `sdk-core` with `apiDump`, never copied (#455
  proposes the shape).
- **Why.** The dropped-header warning dedup, its cap and its test were copied into both transports
  (#390); private `closeQuietly` copies sat beside the one in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/internal/Closeables.kt` (#396); both transports
  declared the same private non-proxy-host selector (#392).
- **Probe.** `git grep -nE 'fun (<T> )?(closeQuietly|failed|failedFuture)\b' -- '*/src/main/*.kt'`
  catches any new duplicate beside the shared `closeQuietly` and `Futures.failed`.

## Hold each redirect safety property on the path every request takes
`redirect-safety-at-the-choke-point`

- **Rule.** No `X-Dexpace-Internal-*` header on the wire, only `http`/`https` followed, and 303
  re-issued as a body-less GET: hold each on the shared path (terminal dispatch, follow branch),
  not an optional plugin, default predicate, `follow303`, or `URI.toURL()` exception
  (`docs/product-spec.md` REDIR-5, REDIR-18, TRUST-1). Test under
  `HttpPipeline.builder(transport).build()` and with `shouldRedirect = { true }`.
- **Why.** The marker leaked under the default preset (#219); a `file:` target was followed (#245);
  a custom predicate re-sent a POST body on 303 (#246).
- **Probe.** In a `FakeHttpClient` test at `941cb74`, the follow-up carried marker `1` after a
  cross-origin 302, targeted `file:/etc/passwd`, and kept POST's body after a 303 with
  `shouldRedirect = { true }`.
