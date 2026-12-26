# Tests that bite

A test proves nothing until the defect it names has been planted and it went red. Coverage reached
is not behaviour held. `references/mutation.md` plants the defect; this file is for what a test
must hold so that the plant has something to redden.

## Assert the close count on every failure, cancel and race path a test drives
`failure-path-tests-count-closes`

- **Rule.** A test driving a failure, cancel or completion-race path asserts each `Response`
  produced on it was closed exactly once, through a body counting `close()`; one asserting only
  that nothing threw stays green with the close deleted. Delete the close and require the test to
  redden.
- **Why.** Deleting the sync paginator's parse-failure close would have left the build green until
  #207 added the test (#206); the race that leaked the `Response` ran in `NettyTest`'s
  `completing source future after promise is already cancelled does not throw`, which checked no
  close (#270).
- **Probe.** Replace `response.close()` in `parseOrClose`
  (`sdk-core/src/main/kotlin/org/dexpace/sdk/core/pagination/PaginationInternal.kt`) with
  `response.hashCode()`:
  `./gradlew --offline :sdk-core:test --tests 'org.dexpace.sdk.core.pagination.PaginatorCloseTest'`
  fails two tests at `941cb74`.

## Test each value of each input a retry or redirect change reads
`each-axis-the-change-reads`

- **Rule.** Test each value of each input retry eligibility or redirect handling reads: body
  absent, replayable and one-shot, crossed with idempotent and non-idempotent methods; host as
  name, IPv4 and bracketed IPv6, with/without userinfo and port; 301, 302, 303, 307 and 308; each
  target scheme.
- **Why.** #13 stopped retrying a body-less POST but tested only the body axis (#17), and rebuilt
  userinfo stripping without testing an IPv6 host (#20).
- **Probe.** In `stripUserInfo` in the old redirect step at `941cb74`, replacing `.append(uri.host)`
  with `.append(uri.host.removeSurrounding("[", "]"))` fails only the IPv6 userinfo case. In the
  old retry policy helper at `941cb74`, returning `true` for `IDEMPOTENT_METHODS` fails only
  body-less POST cases.

## Delete a branch that changes no result instead of testing it for coverage
`unreachable-branch-deleted-not-covered`

- **Rule.** Before testing a fallback, catch or guard, name a public-API input that takes it and
  changes the result. Otherwise delete it, bar one
  `.claude/skills/java-sdk-reviewing-prs/references/testing.md#guard-no-input-observes` keeps:
  meet the Kover floor by behaviour, not unreachable lines.
- **Why.** The old date step's test reached a fallback formatter that threw whenever the primary
  did, "for coverage" (#379); the old async response handler closed a response `handle` never
  passed on failure (#389); `ByteArrayBuilder.grow` kept an arm its caller never took (#176, #190).
- **Probe.** At `941cb74`, replacing `formatNow`'s `try`/`catch` in the old date step with
  `return DateTimeRfc1123.format(now)` left all nine tests green, matching on `Instant.MIN`,
  `Instant.MAX` and `LocalDateTime` bounds.

## Test a transport behaviour on both managed builders, past the native default, at the wire
`transport-test-at-the-wire`

- **Rule.** A transport test runs against both transports' `builder()` clients, not only a client
  passed to `create`, pushes the setting under test past the native default, and asserts what
  `MockWebServer` records (framing headers, request count) or the native call's state, not only
  body bytes or the future's state. Add new shared transport cases to `HttpTransportContract` in
  `sdk-plugin-testing` (which both transports run) rather than duplicating them per transport.
- **Why.** `JdkHttpTransportTest.requestBodyStreamingPiped` compared MD5s while a 100 KiB upload
  went chunked (#241, fixed by #141); `perCallTimeoutHonouredWhenGenerousAndAbsent` delays 150 ms,
  inside OkHttp's default read timeout (#275); `nonReplayableBodyIsSentOnce` uses
  `OkHttpTransport.create`, leaving the managed client's re-send untested (#335).
- **Probe.** At `941cb74`,
  `./gradlew :sdk-transport-jdkhttp:test --tests '*JdkHttpTransportTest.requestBodyStreamingPiped'`
  passes while a test asserting that upload's `Content-Length` fails.

## Test a library adapter on each route the library takes into it
`adapter-tested-on-every-library-route`

- **Rule.** Tests of an adapter to a library cover each path the library takes, not only the
  author's: for a Jackson (de)serializer, a missing key on a creator parameter without a default
  (`getAbsentValue`), polymorphic content (`serializeWithType`), containers, property annotations
  (`createContextual`) and `@JsonUnwrapped`; for a transport, each method or body shape the library
  treats specially.
- **Why.** `Tristate` reads a missing creator key as `Null`, so a PATCH round-trip clears the field
  (#269); a polymorphic `Tristate` value loses its type id (#272); OkHttp rejected the body-less
  `POST` the SDK model allows (#21, fixed by #82).
- **Probe.** At `941cb74`, with `JacksonObjectMappers.defaultObjectMapper()`, `readValue` of `{}`
  into a `@JsonCreator` DTO taking `Tristate<String>` gives `Tristate.Null`, not `Absent`, and
  writing a `Tristate<Animal>` property holding `Present(Dog("rex"))`, `Animal` carrying
  `@JsonTypeInfo(property = "type")`, writes no `type` property.

## Test a header grammar at each spelling its RFC allows or forbids
`header-grammar-every-spelling`

- **Rule.** A change to a header parser or renderer (`AuthChallengeParser`, `MediaType`) tests each
  spelling its field's RFC 9110 grammar allows and each it forbids. A challenge list allows empty
  elements (`a,,b`), OWS around `,`, BWS around an auth-param's `=`, quoted-pair escapes, a token68
  opening with `/` or `+`, and one list split across field lines, which consumers must read with
  `Headers.values`, and forbids a stray token after a parameter. Media-type parameters forbid
  whitespace around `=`; a rendered media type parses back equal. #516 will generate the allowed
  spellings.
- **Why.** A stray trailing token parsed as a second challenge until #199 (#111); a Bearer
  challenge on a second `WWW-Authenticate` line never evicted the revoked token (#239); `,,`
  dropped `nonce` (#286).
- **Probe.** At `941cb74`, `AuthChallengeParser.parse("Digest realm=\"x\",, nonce=\"abc\"")`
  returns `[AuthenticateChallenge(scheme=digest, parameters={realm=x})]`, and
  `AuthChallengeParser.parse("Negotiate /w8AAA==")` returns `[]`.

## Bound every wait in a test with a generous failsafe, and order threads by latch
`bounded-test-waits`

- **Rule.** A test waits on another thread or a future with `await` or `get` bounded by its
  module's generous failsafe (`FAILSAFE_TIMEOUT_SECONDS = 30L` in the async modules), never an
  unbounded `get()` or `join()` nor a tight deadline, and orders itself against another thread with
  a latch, never `Thread.sleep`. #513 will add a default JUnit timeout so a hang fails fast.
- **Why.** An unbounded `get()` under `runBlocking` hung until the runner's timeout (`f30f25f`); 2 s
  failsafes flaked under parallel builds until #103 raised them to 30 s in the async modules; a
  `Thread.sleep(50)` cancellation test became a latch (`977cf21`).
- **Probe.** `git grep -lE '\.get\(2, TimeUnit\.SECONDS\)' 941cb74 -- 'sdk-*/src/test/**.kt'` lists
  five files, none under `sdk-async-*`;
  `git ls-tree -r --name-only 941cb74 | grep junit-platform.properties` prints nothing.
