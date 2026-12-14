# Public API lessons

What a change to a published module's API meets that `apiCheck` does not say: breaks its dump shows
that no Breaking list named, breaks its dump cannot show, and how Java reaches a Kotlin member.

## List each line the dump drops under Breaking, with what a caller writes instead
`dump-removals-listed-as-breaking`

- **Rule.** Each line an `*/api/*.api` diff removes is a removed or changed JVM signature, which
  fails a caller compiled against it even where its source still compiles: a widened return type,
  `@JvmStatic` added to an `object` member, an enum made a class. The PR's Breaking section names
  each, with what a caller writes instead; a synthetic line is judged by
  `references/api-lessons.md#added-parameter-moves-default-stub`.
- **Why.** #8 and #202 listed their removals with their replacements, #8's
  `HttpRedirectOptions.allowedMethods` returning `Set` for `EnumSet` among them. #208 listed "the
  notable ones", leaving out `Io.installProvider` and `Io.provider` turning static.
- **Probe.** `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^-[^-]'` prints each such
  line; `git show b88e042 -- sdk-core/api/sdk-core.api | grep -E '^-.* fun installProvider '`
  prints the one #208 left out.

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

## An abstract member added to a published interface or abstract class breaks implementers
`abstract-member-breaks-implementers`

- **Rule.** A member without a body added to a published interface or abstract class breaks
  every implementation outside the repository, a Java one included. Give it a body, which the
  dump shows as `public fun` with no `abstract`, or list the break.
- **Why.** #8 added an abstract `callKey` to `CallContext` and listed it under Breaking; #208 gave
  the transport SPIs' new `execute(request, options)` overloads default bodies so third-party
  transports kept compiling.
- **Probe.** `git diff origin/main...HEAD -- '*/api/*.api' | grep -E '^\+[[:space:]]+public abstract '`
  lists each abstract member added, a new type's own included, and on `a78a693` prints
  `getCallKey`; `grep -n -A4 'client.HttpClient : ' sdk-core/api/sdk-core.api` shows the
  defaulted overload as `public fun execute`.

## A published member that newly rejects, throws or fails is a break the dump misses
`behaviour-break-needs-bang`

- **Rule.** A change making a published member reject input it accepted, throw where it returned,
  or fail a call that succeeded breaks callers with no signature change, which `apiCheck` passes.
  The title takes `!`; the Breaking section names the input and what a caller does instead.
- **Why.** #207 made `Headers.Builder` and `HttpHeaderName.fromString` reject non-ASCII names and
  values by widening a predicate an existing `require` calls, "no public signatures change in
  `sdk-core`", and took `fix!`. #208 listed a second pillar step throwing under Breaking.
- **Probe.** `git diff origin/main...HEAD -- '*/src/test/*' | grep -E '^-[^-]'` lists the test
  lines a branch removes, each an input or result a caller may rely on: on `b015fd3`, the
  transports' non-ASCII `addHeader` calls, while
  `git show b015fd3 -- sdk-core/api/sdk-core.api | grep -E '^-[^-]'` prints nothing.

## A @Throws added or dropped breaks Java callers' source, and the dump records none
`throws-change-breaks-java-source`

- **Rule.** Adding or dropping a checked exception in a published member's `@Throws` changes what
  Java callers must write: one dropped makes their `catch` of it a compile error, one added makes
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
  with value semantics.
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
- **Probe.** `grep -nE ' fun (installProvider|getProvider) ' sdk-core/api/sdk-core.api` prints
  `public static final`; `grep -n -A30 'steps.HttpRetryOptions ' sdk-core/api/sdk-core.api | grep -E '<init>|builder'`
  shows each arity Java calls, the `synthetic` one being Kotlin's.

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

## Keep each class a services file names in its module's R8 rules
`service-class-kept-for-r8`

- **Rule.** Each class a published module registers in
  `<module>/src/main/resources/META-INF/services/<interface>` has a
  `-keep class <name> { <init>(); }` in `<module>/src/main/resources/META-INF/proguard/<module>.pro`:
  `ServiceLoader` constructs it reflectively, which R8 cannot see. `sdk-shrink-test` installs the
  provider explicitly, so its R8 run does not reach that path (#334).
- **Why.** #208's zero-config `Io.provider` resolves `OkioIoProviderLoader` through
  `ServiceLoader`; the keep rules pinned only `OkioIoProvider`, so a shrunk build lost its only
  provider until #208 kept the shim.
- **Probe.** `git ls-files '*/META-INF/services/*' | while read -r f; do m=${f%%/*}; grep -v '^#' "$f" | while read -r c; do grep -qF "class $c {" "$m/src/main/resources/META-INF/proguard/$m.pro" || echo "$f: $c"; done; done`
  prints nothing, and a class once its keep line is deleted;
  `grep -n 'installProvider' sdk-shrink-test/src/main/kotlin/org/dexpace/sdk/shrinktest/ShrinkSurvivalApp.kt`
  shows the explicit install.
