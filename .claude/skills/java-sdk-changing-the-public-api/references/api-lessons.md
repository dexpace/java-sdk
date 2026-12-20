# Public API lessons

What a change to a published module's API meets that `apiCheck` does not say: breaks its dump shows
that no Breaking list named, breaks its dump cannot show, a security fix's behaviour changes, of
which only a changed exception type breaks, and how Java reaches a Kotlin member.

## List each signature the dump loses under Breaking, with what a caller writes instead
`dump-removals-listed-as-breaking`

- **Rule.** Each JVM signature an `*/api/*.api` diff loses, read by
  `references/api-lessons.md#lost-signature-read-by-class`, fails a caller compiled against it
  even where the caller's source still compiles, as a widened return type, `@JvmStatic` added to
  an `object` member or an enum made a class does. The PR's Breaking section names each, with what
  a caller writes instead.
- **Why.** #8 and #202 listed their removals with their replacements, #8's
  `HttpRedirectOptions.allowedMethods` returning `Set` for `EnumSet` among them. #208 listed "the
  notable ones", leaving out `Io.installProvider` and `Io.provider` turning static.
- **Probe.** Each line `references/api-lessons.md#lost-signature-read-by-class` reads as lost has
  an entry in the Breaking section (`gh pr view N -R dexpace/java-sdk --json body --jq .body`). On
  `b88e042`, `Io`'s `getProvider` and `installProvider` are lost, and #208's section lacks them.

## Read a removed dump line by its class, name and descriptor
`lost-signature-read-by-class`

- **Rule.** A line an `*/api/*.api` diff removes loses a signature unless its class adds back one
  of the same name and descriptor that only drops `final` or `abstract`, widens `protected` to
  `public` or adds supertypes to its header, or, bar a constructor, a supertype still implements
  it. Synthetic lines: `references/api-lessons.md#added-parameter-moves-default-stub`.
- **Why.** #208 removed `HttpPipeline`'s header for "an additive public-supertype change"; #161
  dropped `ConfigurationBuilder.build`'s `final`; #189 removed overrides `RequestBody` and `Enum`
  still implement.
- **Probe.** `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^-[^-]'` lists each removed
  line; read each against its class's block in the new dump for the exceptions above. On
  `3421dc2` it lists `FileRequestBody`'s `toReplayable` and `Method`'s `toString`, overrides
  `RequestBody` and `Enum` still implement, so neither is lost.

## A parameter added to a published function moves the stub compiled Kotlin callers invoke
`added-parameter-moves-default-stub`

- **Rule.** A parameter added to a published function or constructor with defaulted parameters,
  even defaulted itself and under `@JvmOverloads`, replaces its `$default` stub, or the synthetic
  `<init>` whose `DefaultConstructorMarker` follows an `I` mask, which a compiled Kotlin call
  omitting an argument invokes: a binary break no compile shows. Add an overload and keep the old
  signature, or list the break. A synthetic `<init>` with no `I` before the marker is a private
  constructor's accessor.
- **Why.** #207 added a defaulted `DroppedHeaderLogging` to `JdkHttpTransport.create`; its dump
  diff dropped the old `create$default`, and its body presented the `create` overloads as new API
  alone.
- **Probe.** `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^-.*(\$default |ILkotlin/jvm/internal/DefaultConstructorMarker;\))'`
  prints each stub moved. After `./gradlew :sdk-example:compileKotlin`, `javap -c -p` on
  `TlsServer` in `sdk-example/src/main/kotlin/org/dexpace/sdk/example/ExampleApp.kt` shows its
  `OkHttpTransport.create(client)` invoking `create$default`.

## An abstract member gained or a protected member widened breaks a published type's implementers
`abstract-member-breaks-implementers`

- **Rule.** An abstract member a published interface or abstract class gains, directly or through
  an added supertype, breaks each outside implementation, a Java one included: its source stops
  compiling, and one compiled before throws `AbstractMethodError` when the SDK calls it. Give it a
  body or list the break. Widening an overridable `protected` member to `public` breaks the source
  of an override left `protected`.
- **Why.** #8 listed its abstract `CallContext.callKey` under Breaking; #208 gave the new SPI
  `execute(request, options)` overloads bodies so third-party transports kept compiling.
- **Probe.** `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^(\+[[:space:]]+(public|protected) abstract |\+public .* : |-[[:space:]]+protected )'`
  lists each abstract member added, a new type's included, each header with supertypes to check,
  and each `protected` member removed, which may be widened; on `a78a693`, `getCallKey` among them.

## A published member newly rejecting, throwing, failing or sending differently is a break the dump misses
`behaviour-break-needs-bang`

- **Rule.** A change making a published member reject input it accepted, throw where it returned or
  another type (`references/api-lessons.md#exception-type-change-needs-bang`), fail where it
  succeeded, or change its request (`references/api-lessons.md#request-change-is-a-break`) breaks
  callers with no signature change, which `apiCheck` passes, bar a security fix
  (`references/api-lessons.md#security-fix-is-a-fix`). The title takes `!`; the Breaking section
  names the input and what a caller does instead.
- **Why.** #207 made `Headers.Builder` and `HttpHeaderName.fromString` reject non-ASCII names and
  values by widening a predicate an existing `require` calls, "no public signatures change in
  `sdk-core`", and took `fix!`.
- **Probe.** `git diff origin/main...HEAD -- '*/src/test/*' | grep -E '^-[^-]'` lists removed test
  lines, each an input or result a caller may rely on: on `b015fd3`, the transports' non-ASCII
  `addHeader` calls, while `git show b015fd3 -- sdk-core/api/sdk-core.api | grep -E '^-[^-]'`
  prints nothing.

## A request changing what a caller or requirement sets is a break a server shows
`request-change-is-a-break`

- **Rule.** A request lacking or altering, for the same input, its method or URL or a header,
  cookie, credential or body the caller set or a `docs/product-spec.md` requirement names is a
  behaviour break (`references/api-lessons.md#behaviour-break-needs-bang`), though each call
  returns a `Response`. A test shows it, sending the input through the changed path to a
  `mockwebserver3` server in worktrees of `origin/main` and the head, comparing what
  `takeRequest()` records.
- **Why.** No rule placed #574's `Proxy-Authorization` no longer sent into a tunnel, a change
  removing no test line (#596). Azure.Core 1.23.0 listed cookies no longer sent under Breaking
  Changes.
- **Probe.** After `git fetch origin pull/574/head`, #574's `OkHttpTunnelProxyAuthHeaderTest` from
  its `efa3e88`, run by `./gradlew :sdk-transport-okhttp:test --tests '*OkHttpTunnelProxyAuthHeaderTest' --rerun -i`
  in a worktree of its `71b7c43`, fails, printing the origin's `Bearer secret-proxy-token`; at
  `efa3e88` it passes.

## A changed exception type a caller's `catch` misses is a break, in a security fix too
`exception-type-change-needs-bang`

- **Rule.** A change making an input that threw before throw a type neither the earlier one nor
  its subclass breaks a caller's `catch`: it takes `!` and a Breaking entry, security fixes too,
  as a lost signature or `@Throws` change does. Throw such a subclass where
  `.claude/skills/java-sdk-designing-code/references/design-rules.md#failures-surface-as-the-declared-type`
  allows the earlier type.
- **Why.** #572, a security fix, made `JdkHttpTransport.execute` throw `IllegalArgumentException`
  for a URL `java.net.URI` rejects, where it threw `URISyntaxException`, with no `!`. .NET's
  breaking-change rules allow "a more derived exception"; requests 2.27.0's `JSONDecodeError`
  "inherits from previously thrown exceptions".
- **Probe.** `git diff origin/main...HEAD -- '*/src/main/*' | grep -E '^\+.*(\bthrow |(^|[^.[:alnum:]_])(require|check|error)(NotNull)?\()'`
  lists explicit throws a branch adds, read against `origin/main`'s type for its input. On
  `2ad7fd6` it lists two `IllegalArgumentException`s, where `b7051bd` threw `URISyntaxException`
  for a query holding a raw space.

## A security fix is a fix, the weakness it closes named in its Summary
`security-fix-is-a-fix`

- **Rule.** A change closing a security weakness, such as a credential or secret reaching a party
  it should not, a smuggling or injection vector, a lookalike-host or authority-confusion bypass,
  is a security fix. Its behaviour changes take `fix`, not `!`, even where a call that succeeded
  now fails, bar `references/api-lessons.md#exception-type-change-needs-bang`. Its Summary names
  the weakness, what an attacker could do before and on which input, and what a caller now sees or
  does instead (`references/api-lessons.md#refusal-names-an-opt-out`).
- **Why.** Azure's release policy files "any security fixes" under Bugs Fixed, as
  azure-core-http-okhttp 1.14.0, Azure.Core 1.59.0 and Azure.Core 1.66.0-beta.1's CR and LF
  header-value refusal did. Leak fixes took `fix` on #571, `fix!` on #574, a question on #575
  (#596).
- **Probe.** A test shows the attack the Summary names succeeding on `origin/main`, not at the
  head (`references/api-lessons.md#request-change-is-a-break`).

## Name the opt-out for input a change refuses or a caller's setting it drops
`refusal-names-an-opt-out`

- **Rule.** A PR newly refusing input or redirects, or dropping what a caller set on purpose,
  names the opt-out restoring the old behaviour, or what such a caller does instead and why none
  is given: in a security fix's Summary, otherwise under Breaking.
- **Why.** Azure JS's `allowCrossOriginRedirects`, azure-core Python's `disable_redirect_cleanup`
  and curl's `--location-trusted` restore what such fixes refused or dropped; Azure.Core 1.59.0
  named a separate client, and #573 a caller's own `PaginationStrategy`. #574 and #575 drop headers
  callers set or rely on (#596).
- **Probe.** The body names an opt-out or alternative for each input
  `.claude/skills/java-sdk-reviewing-prs/references/contract.md#refusal-regression` finds refused
  and each header, cookie or credential `references/api-lessons.md#request-change-is-a-break`
  finds dropped.

## A @Throws added or dropped breaks Java callers' source, and the dump records none
`throws-change-breaks-java-source`

- **Rule.** Adding or dropping a checked exception in a published member's `@Throws` changes what
  Java callers must write: one dropped can make their `catch` of it a compile error, one added makes
  each call site catch or declare it. The dump records no `throws`, so `apiCheck` passes either:
  list it under Breaking.
- **Why.** #208 dropped `MalformedURLException` from `url(String)`, listing it under Breaking, and
  added `IOException` to `HttpClient.execute`, not listing it; neither moved a line of its dump.
- **Probe.** `git diff origin/main...HEAD -- '*/src/main/*' | grep -E '^[-+][[:space:]]*@Throws'`
  lists each; `git show b88e042 -- sdk-core/api/sdk-core.api | grep -E '^[-+].*(fun url \(Ljava/lang/String;\)|abstract fun execute \(Lorg/dexpace/sdk/core/http/request/Request;\))'`
  prints nothing.

## Keep a @JvmInline value class out of a published signature
`no-value-class-in-published-signatures`

- **Rule.** A published member taking or returning a `@JvmInline value class` gets a mangled JVM
  name, such as `parse-1jReFK8`, which Java can neither call nor implement. Use a plain final class
  with value semantics. Until #507 fails the build on one, the Probe's grep holds it.
- **Why.** #208 demoted `ETag` and `HttpRange` from value classes for this, listing their changed
  member names under Breaking; #264 records `InstrumentationContext`'s members still mangled.
- **Probe.** `grep -nE ' fun [^ (]+-[A-Za-z0-9_-]{7} \(' */api/*.api` lists each mangled member:
  at `941cb74`, those of `InstrumentationContext`, its no-op implementation, `SpanId`, `TraceFlags`,
  `TraceId` and `TraceState`. Run on `git show 'b88e042~1:sdk-core/api/sdk-core.api'`, it lists
  `HttpRange`'s `parse-1jReFK8`.

## Check how Java reaches each published member in the dump
`java-spelling-in-the-dump`

- **Rule.** Read each published member a change adds as Java reaches it in its dump. A member of
  an `object` or companion that Java calls on the type is `public static` (`@JvmStatic`, or
  `@JvmField` for a field), not only under `<Type>$Companion` or behind `INSTANCE`. Defaulted
  parameters carry the `@JvmOverloads` arities Java calls, and a type whose Java caller sets one
  later field alone takes a `Builder` (`CLAUDE.md`'s "Conventions").
- **Why.** #208 made `Io.installProvider` and `Io.provider` `@JvmStatic`, as the documented Java
  spelling did not compile, and gave `HttpRetryOptions`, `HttpInstrumentationOptions` and
  `HttpRedirectOptions` builders so a Java caller need not re-supply each default before its
  field.
- **Probe.** `awk '/request.Request /,/^}/' sdk-core/api/sdk-core.api | grep ' fun builder '`
  prints `public static final`;
  `awk '/steps.HttpRetryOptions /,/^}/' sdk-core/api/sdk-core.api | grep -E '<init>|builder'` shows
  each arity Java calls, the `synthetic` one being Kotlin's.

## Take a fun interface, not a Kotlin function type, where Java passes a function
`fun-interface-for-java-functions`

- **Rule.** A published parameter Java code implements is a `fun interface` with a named method,
  not a Kotlin function type such as `Function1`, which Java implements through Kotlin's runtime
  types.
- **Why.** #208 replaced the pagination strategies' `Function1` parameters with SAM extractors,
  as `Function1` is awkward to implement from Java, listing the change under Breaking; #469
  records `MdcSnapshot.withMdc`, `IdempotencyKeyStep.keyStrategy` and `Tristate.fold` as left.
- **Probe.** `grep -n 'Lkotlin/jvm/functions/Function[0-9]' */api/*.api` lists each published
  signature taking or returning one.

## Keep a published type unchanged by any mutation of a collection it returns
`returned-collections-leave-the-owner-unchanged`

- **Rule.** A `List`, `Set` or `Map` a published type exposes is a `Collections.unmodifiable*`
  view of a build-time copy, or a copy per call (`HTTP-5` and `XCUT-15` in
  `docs/product-spec.md`). Kotlin's read-only type stops no Java caller or cast, and `toList()`,
  `toMap()`, `ArrayList(…)` and `asList()` can return a mutable `java.util` collection. Until #506
  lands, a change's test downcasts and mutates each accessor it adds, expecting
  `UnsupportedOperationException` or an unchanged owner.
- **Why.** #201 dropped the wrappers for Kotlin's read-only types, failing `HTTP-5`'s
  downcast-and-mutate check: `Headers.values` (#253), `ServerSentEvent.data` (#304) and
  `HttpPipeline.steps` (#281) hand out live backing lists, the last letting `set` swap a step.
- **Probe.** `git grep -n -E 'public val [a-zA-Z]+: (List|Set|Map)<[^=]*> = .*(toList\(\)|toMap\(\)|ArrayList\(|asList\(\)|toCollection\()' -- '*/src/main/*'`
  lists properties built mutable. At `941cb74`, a scratch `sdk-core` test's
  `(ServerSentEvent(data = listOf("a")).data as MutableList<String>).add("b")` changes the event.

## Declare a library `api` when its types are in the module's ABI, and drop one only tests use
`dependency-scope-follows-the-abi`

- **Rule.** A library whose types appear in a non-synthetic signature of a published module's
  `api/<module>.api` (parameter, return type or supertype) is declared `api(...)`, not
  `implementation(...)`, so it reaches consumers' compile classpath. SLF4J, named only by a
  synthetic constructor, keeps the scope #473 decides. A dependency only tests reach goes with the
  code only tests call
  (`.claude/skills/java-sdk-designing-code/references/design-rules.md#no-declaration-without-a-production-caller`).
  #510 will hold the scopes; until it lands, check each dependency a change touches by hand.
- **Why.** No module declares an `api(...)` dependency, so a consumer calling
  `JacksonSerde.from(ObjectMapper)` or `OkHttpTransport.create(OkHttpClient)` fails to compile
  without declaring the library itself (#273, #457).
- **Probe.** `./gradlew :sdk-serde-jackson:generatePomFileForLibraryPublication`, then
  `grep -rh -A2 --include=pom-default.xml '<artifactId>jackson-module-kotlin' sdk-serde-jackson`
  prints `<scope>runtime</scope>` while
  `grep -c fasterxml sdk-serde-jackson/api/sdk-serde-jackson.api` prints 15 at `941cb74`.

## Give each public value and operation one public name
`one-public-name`

- **Rule.** A change adds no second public name for a value or operation that has one: no companion
  constant aliasing a public `object`, no second verb that only calls the first, no adapter
  function per spelling. Keep one; make the other `internal` or delete it before a release freezes
  both.
- **Why.** `Span.NOOP` and `NoopSpan` are one singleton (#373); `HttpPipeline.execute` only calls
  `send`, and each async adapter exports both spellings, as `sendMono` and `executeMono` (#447).
- **Probe.** At `941cb74`,
  `grep -n 'NOOP: Span = NoopSpan' sdk-core/src/main/kotlin/org/dexpace/sdk/core/instrumentation/Span.kt`
  and
  `grep -n 'fun execute(request: Request): Response = send(request)' sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/HttpPipeline.kt`
  each print a line.

## Give Java a short call by the declaration's kind, not a companion helper or an overload pair
`java-short-form-by-kind`

- **Rule.** For a Java caller's shorter form, an interface gets an overload with a body delegating
  to the full member, which Java sees as a default method; a class member or top-level function
  gets one function with a default argument and `@JvmOverloads`. Never add a companion `@JvmStatic`
  helper taking the receiver, nor, outside an interface, two hand-written functions differing by
  one argument, bar the old signature
  `references/api-lessons.md#added-parameter-moves-default-stub` keeps.
- **Why.** `Tracer`, `LongCounter` and `DoubleHistogram` carry companion helpers such as
  `Tracer.startSpan(tracer, name)` (#366); the Reactor and Netty adapters declare each of
  `executeMono`, `sendMono`, `executeNetty` and `sendNetty` twice, with and without `options`
  (#434).
- **Probe.** `grep -n 'Tracer\$Companion' sdk-core/api/sdk-core.api` prints the helper's class;
  `git show a204323:sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/HttpPipeline.kt | grep -n 'public fun send('`
  prints a hand-written pair outside the adapters.
