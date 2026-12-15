# Public API lessons

What a change to a published module's API meets that `apiCheck` does not say: breaks its dump shows
that no Breaking list named, breaks its dump cannot show, and how Java reaches a Kotlin member.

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
- **Probe.** Each line `references/api-lessons.md#lost-signature-read-by-class`'s Probe prints
  has an entry in the Breaking section (`gh pr view N -R dexpace/java-sdk --json body --jq .body`). On `b88e042` it
  prints `Io`'s pair, which #208's lacks, and no `HttpPipeline` header.

## Read a removed dump line by its class, name and descriptor
`lost-signature-read-by-class`

- **Rule.** A line an `*/api/*.api` diff removes loses a signature unless its class adds back one
  of the same name and descriptor that only drops `final` or `abstract`, widens `protected` to
  `public` or adds supertypes to its header, or, bar a constructor, a supertype still implements
  it. Synthetic lines: `references/api-lessons.md#added-parameter-moves-default-stub`.
- **Why.** #208 removed `HttpPipeline`'s header for "an additive public-supertype change"; #161
  dropped `ConfigurationBuilder.build`'s `final`; #189 removed overrides `RequestBody` and `Enum`
  still implement.
- **Probe.** `git diff -U99999 origin/main...HEAD -- '*/api/*.api' | awk 'function m(x){gsub(/(final|abstract)[ ]/,"",x);sub(/protected/,"public",x);sub(/([ ]:.*)?[ ][{]$/,"",x);return(x)}function s(h){if(h!~":")return(",");sub(/.*:./,"",h);sub(/.[{]$/,"",h);gsub(/,./,",",h);return(","h",")}function ok(l,n,q,x){if(n~"final[ ]"&&l!~"final[ ]"||n~"abstract[ ]"&&l!~"abstract[ ]"||n~"protected"&&l!~"protected")return(0);for(q=split(s(l),x,",");q>0;q--)if(x[q]!=""&&!index(s(n),","x[q]","))return(0);return(1)}function up(c,l,q,x){if(l~"<init>")return(0);if(l!~"static"&&l~"fun.(toString.[(][)]Ljava/lang/String;|hashCode.[(][)]I|equals.[(]Ljava/lang/Object;[)]Z)$")return(1);gsub(/(final|abstract)[ ]/,"",l);for(q=split(s(h[c]),x,",");q>0;q--)if(x[q]!=""&&(x[q],l)in d)return(1);return(0)}/^(diff|index|new|deleted|---[ ]|[+][+][+][ ]|@@|\\)/{next}{g=substr($0,1,1);l=substr($0,2)}l~"^[^\t}]"{c=l;sub(/[ ]*(:.*)?[{]$/,"",c);sub(/.*[ ]/,"",c);if(g!="+")o=c;if(g!="-"){w=c;h[c]=l}}g!="-"&&l~"^\t"&&l!~"abstract[ ]"{v=l;sub(/final[ ]/,"",v);d[w,v]=1}g=="-"&&l~"^[^}]"{r[++i]=l;rc[i]=o}g=="+"{a[w,m(l)]=l}END{for(j=1;j<=i;j++){n=a[rc[j],m(r[j])];if((n==""||!ok(r[j],n))&&!up(rc[j],r[j]))print(rc[j]": "r[j])}}'`
  prints each lost signature, less `Object`'s and those a direct supertype in the diff
  implements: check the rest by hand. Via
  `git show -U99999 --format= 3421dc2 -- '*/api/*.api'`, it prints nothing.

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
  `grep -n 'public fun send(' sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/HttpPipeline.kt`
  prints a hand-written pair outside the adapters.
