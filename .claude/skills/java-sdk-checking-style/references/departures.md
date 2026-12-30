# Where this repository departs from the styleguide

Each rule says where the guide, or the org's kotlin-styleguide or kotlin-jvm-styleguide skill, tells a
reader otherwise than this repository does, and what holds the difference. A number such as 10.6 is a
rule of `styleguide/kotlin/`, and one such as kotlin-jvm 8.10 a rule of `styleguide/kotlin-jvm/`, read
at styleguide @d83f04a. If a chapter no longer says what a rule here quotes, the guide has moved:
correct the rule here rather than reading it across.

Where the build loosens or leaves off the tool a rule's **Enforcement** line names, review holds the
guide's value, the target `config/detekt.yml:1-3` sets by calling its rules "intentionally permissive
during initial adoption" and saying to "Tighten incrementally".

## Build a model through its builder and a value type through factories, at any size
`builder-or-factory-at-any-size`

- **Rule.** Rule 10.6 builds a small type from default arguments and a large one through a
  `@DslMarker` builder DSL. Here a model `HTTP-3` names takes `CLAUDE.md`'s builder convention instead
  (a private constructor, a `Builder` whose `build()` validates, a pre-filled `newBuilder()`), as
  `Request` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/request/Request.kt` does, and a value
  type it names as having no builder takes factories, as `ETag` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/common/ETag.kt` does.
- **Why.** `SEAM-29` and `HTTP-2` in `docs/product-spec.md` route construction through a validating
  builder or factory, never a public field-wise constructor, and ask for one `Builder` contract that
  generic composition helpers accept (#211); #6 set the builder convention in `CLAUDE.md`.
- **Probe.** `git grep -nE 'class [A-Za-z]+ private constructor' -- '*/src/main/*.kt'` lists each type
  built only through a builder or factories; an `HTTP-3` model or non-enum value type belongs there.

## Lock with `ReentrantLock` even where rule 9.9 allows `synchronized`
`no-synchronized-block`

- **Rule.** Rules 9.9 and kotlin-jvm 2.9 allow `synchronized` around a short critical section that
  cannot suspend. Here no code holds a `synchronized` block or `@Synchronized`: a lock is a
  `ReentrantLock` taken by `withLock` (`CLAUDE.md`, "Conventions (enforced …)"), as `lock` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/plugins/Monitor.kt`
  is. #512 will forbid both.
- **Why.** On JDK 21 (the runtime `testOnJdk21` exercises), a virtual thread blocking inside a
  monitor pins its carrier thread, where one blocking under a `ReentrantLock` unmounts; #6 set the
  convention for that reason. #13 replaced the published `RequestRecorder` fixture's
  `synchronized` with `withLock`.
- **Probe.** `git grep -nE 'synchronized *[({]|@Synchronized' -- '*.kt'` and
  `git grep -nw synchronized -- '*.java'` find nothing.

## Initialize lazily without a monitor, though rule 3.7 calls `by lazy`'s default safe
`lazy-without-a-monitor`

- **Rule.** Rule 3.7 calls `by lazy`'s default, `LazyThreadSafetyMode.SYNCHRONIZED`, safe for
  shared state. That default takes a monitor, as a `synchronized` block does
  (`references/departures.md#no-synchronized-block`), so code passes `lazy` a mode, `PUBLICATION`
  where running the initializer twice is harmless or `NONE` inside a single-threaded scope, or else
  initializes under a `ReentrantLock`. #512 will forbid the default.
- **Why.** `ccc72c7` moved the old instrumentation step's metric handles to `PUBLICATION`;
  `sdk-transport-jdkhttp/src/main/kotlin/org/dexpace/sdk/transport/jdkhttp/internal/JdkRequestBodyAdapter.kt`
  still builds its writer executor under a default-mode `by lazy` (#478).
- **Probe.** `git grep -nE 'by lazy *\{' -- 'sdk-*/src/main/**.kt' 'sdk-*/src/jmh/**.kt'` lists
  each default-mode `by lazy` in production and benchmark sources; only `JdkRequestBodyAdapter.kt`'s
  remains until #478 lands.

## Keep a Java 8 module on its JDK 8 toolchain, not the 21 kotlin-jvm 8.10 asks
`java-8-modules-on-jdk-8`

- **Rule.** Rule kotlin-jvm 8.10 tests on JDK 21+. Here every published module but
  `sdk-transport-jdkhttp` (11) builds and tests Java 8 bytecode on JDK 8 (`CLAUDE.md`); `sdk-core`
  and the three async adapters also run `testOnJdk21`, while `sdk-io-okio3`,
  `sdk-transport-okhttp` and `sdk-serde-jackson` test only on JDK 8. Asking a Java 8 module to
  compile on 21 or call newer APIs is wrong; asking to test the rest on 21 stands (#523).
- **Why.** #6 kept modules on `jvmToolchain(8)` so the compiler refuses Java 9+ APIs and JDK 8
  consumers load the bytecode.
- **Probe.** `./gradlew :sdk-io-okio3:test --rerun --info | grep "Starting process 'Gradle Test Executor"`
  names a JDK 8 `java`, `grep -c matrix .github/workflows/ci.yml` prints 0, and
  `git grep -l 'id("dexpace.jdk21-tests")' -- '*.kts'` omits `sdk-io-okio3`,
  `sdk-transport-okhttp` and `sdk-serde-jackson`.

## Compile interfaces with `JvmDefaultMode.NO_COMPATIBILITY`, not rule kotlin-jvm 1.10's compatibility mode
`jvm-default-no-compatibility`

- **Rule.** Rule kotlin-jvm 1.10 recommends `all-compatibility` for published libraries so callers
  compiled under the legacy `disable` mode can still link against `DefaultImpls` shims. Here the
  root `KotlinCompile` block in `build.gradle.kts` sets
  `jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)` (Kotlin 2.2+'s `-jvm-default=no-compatibility`,
  matching the guide's `all` mode) for every module's main sources, emitting JVM 8 interface default
  methods without `DefaultImpls` compatibility bridges. `sdk-core/build.gradle.kts` overrides it for
  its tests (`ENABLE`) and test fixtures (`DISABLE`), which stand for a caller's code (TRANSPORT-34).
- **Why.** No release or tag of `java-sdk` has been published, so no downstream bytecode compiled
  against `DefaultImpls` shims exists, and compatibility mode kept the synthetic shims #469 and
  #546 removed.
- **Probe.** `grep -n 'JvmDefaultMode.NO_COMPATIBILITY' build.gradle.kts` names the root compiler
  option, `grep -n 'jvmDefault.set' */build.gradle.kts` only `sdk-core`'s two test overrides, and `grep -c 'DefaultImpls' */api/*.api` prints 0 for every module.

## Review the modules detekt skips against the rules it holds elsewhere
`detekt-skipped-modules-reviewed`

- **Rule.** Rule 1.1 has CI run detekt on every module. `sdk-transport-jdkhttp` and
  `sdk-shrink-test` disable its task, and `:sdk-benchmarks:detekt` reports `NO-SOURCE` because
  `sdk-benchmarks` holds only `src/jmh`, so lines added in those three modules are held in review
  to `config/detekt.yml` (or, for the two disabled modules, checked in a throwaway worktree with
  the disable block removed on a JDK below 25).
- **Why.** `978b208`, `5085d74` and #106 disabled detekt on JDK 11 modules for a detekt 1.23.x
  crash on JDK 25+ toolchains (#8, #326); `sdk-benchmarks` has only `src/jmh`, which detekt's
  default task does not scan. At `941cb74`, removing the blocks crashes on JDK 27 and reports
  findings on JDK 21 (`d9b4a86` for `sdk-shrink-test`).
- **Probe.** `./gradlew :sdk-transport-jdkhttp:detekt :sdk-shrink-test:detekt :sdk-benchmarks:detekt --console=plain`
  prints `SKIPPED` for the first two and `NO-SOURCE` for `sdk-benchmarks`.

## Hold a function to rule 1.5's 60 lines, though detekt allows 80
`function-length-sixty-in-review`

- **Rule.** Rules 1.5 and 5.1 cap a function at 60 lines through detekt's `LongMethod` at 60, its
  default, and the org's kotlin-styleguide skill calls the cap "ktlint/detekt-enforced".
  `config/detekt.yml` sets `threshold: 80`, and detekt reports only at 80 lines of code and over,
  uncounting blank and comment lines, which rule 1.5's step 3 counts bar KDoc: hold a function to
  60 in review.
- **Why.** `5085d74` set 80 in a file that leaves the guide's value the target (`config/detekt.yml:1-3`).
  A 71-line function planted in `sdk-io-okio3` passes `./gradlew :sdk-io-okio3:detekt`, and one of 90
  lines fails it. #517 asks for 60.
- **Probe.** `grep -n -A2 'LongMethod:' config/detekt.yml` prints `threshold: 80`.

## Hold a generic or swallowing catch to rules 8.3 and 9.4 in review
`generic-catch-in-review`

- **Rule.** Rules 8.3 and 9.4 name detekt's `TooGenericExceptionCaught` and `SwallowedException`, which
  `config/detekt.yml` turns off. A catch of `Exception` or `Throwable` a change adds, or one that drops
  what it caught, is held to them in review, bar one a requirement in `docs/product-spec.md` asks for,
  such as `PIPE-57`'s failed future or `OBS-15`'s redaction sentinel.
- **Why.** `5085d74` turned both off in a file that leaves the guide's value the target
  (`config/detekt.yml:1-3`). #518 asks to turn both on.
- **Probe.** `grep -n -A1 -E 'SwallowedException:|TooGenericExceptionCaught:' config/detekt.yml` prints
  `active: false` for both.

## Hold a public declaration's KDoc to rule 14.1 in review
`kdoc-in-review`

- **Rule.** Rule 14.1 gives every `public` symbol KDoc, through detekt's `UndocumentedPublicFunction`
  and `UndocumentedPublicClass` at error. Detekt ships those and `UndocumentedPublicProperty` off and
  `config/detekt.yml` keeps them off, so a public class, function or property a change adds without
  KDoc is held to the rule in review.
- **Why.** `5085d74` kept them off in a file that leaves the guide's value the target
  (`config/detekt.yml:1-3`). #519 asks to turn them on.
- **Probe.** `grep -n -A1 'UndocumentedPublic' config/detekt.yml` prints `active: false` three times.

## Resolve each KDoc link in review, as no Dokka run holds rule 14.9
`kdoc-links-resolved-in-review`

- **Rule.** Rule 14.9's Enforcement line has Dokka fail on an unresolved `[symbol]` link. No module
  applies Dokka and the compiler ignores KDoc, so each `[Name]` a change writes, and each left
  naming a declaration it renames or removes, is resolved in review: `git grep -n -w '<Name>'`
  finds the declaration the code uses. #509 will fail the build on an unresolved one.
- **Why.** After the pagination unification, KDoc still linked `[Page]` where `parse` returned
  `PageInfo` (#205, fixed by #207); the KDoc of `JacksonObjectMappers` linked
  `[lockDownScalarCoercion]`, which nothing declared (#438).
- **Probe.** `git grep -n -i dokka -- '*.kts' '*.toml'` prints nothing, and
  `git grep -n -w lockDownScalarCoercion 941cb74 -- '*.kt'` prints only the KDoc line in
  `sdk-serde-jackson/src/main/kotlin/org/dexpace/sdk/serde/jackson/JacksonObjectMappers.kt`.

## Hold a backticked name outside tests to rule 2.4 in review
`backticked-names-in-review`

- **Rule.** Rule 2.4 allows a backticked identifier only in a test name, held at error outside test
  sources. `config/detekt.yml`'s `FunctionNaming` pattern accepts a backticked function name, and
  detekt's defaults exclude test sources from that rule, so the pattern admits one exactly where rule
  2.4 bars it: a backticked name a change adds outside test sources is held in review.
- **Why.** `5085d74` set the pattern in a file that leaves the guide's value the target
  (`config/detekt.yml:1-3`). #520 asks to restore the default pattern.
- **Probe.** `grep -n functionPattern config/detekt.yml` prints the backtick case;
  `git grep -nP 'fun \x60' -- '*.kt' ':!*/src/test/*'` finds nothing.

## Leave rule 1.6 to ktlint, as detekt's `WildcardImport` backstop is off
`wildcard-backstop-off`

- **Rule.** Rule 1.6 holds imports to ktlint's `no-wildcard-imports`, with detekt's `WildcardImport` as a
  backstop that `config/detekt.yml` turns off. ktlint still fails a wildcard import in every module, so
  review adds nothing for it.
- **Why.** `5085d74` turned the backstop off in a file that leaves the guide's value the target
  (`config/detekt.yml:1-3`). #521 asks to turn it on.
- **Probe.** A wildcard import planted in a throwaway worktree fails `./gradlew :<module>:ktlintCheck`,
  and `grep -n -A1 'WildcardImport:' config/detekt.yml` prints `active: false`.

## Hold the rules detekt leaves off, or runs only with types, to their chapters in review
`detekt-rules-off-in-review`

- **Rule.** Detekt's defaults, which `config/detekt.yml` leaves or restates, keep off rules
  Enforcement lines name: `GlobalCoroutineUsage` (9.1), `DataClassShouldBeImmutable` (6.1), `OptionalUnit` (5.12),
  `BracesOnIfStatements` (1.9 names `MandatoryBracesIfStatements`, which detekt 1.23.6 no longer ships)
  and `ForbiddenImport` (kotlin-jvm 5.3). The build's `detekt` task has no type resolution, so these
  never fire either: `UnsafeCallOnNullableType` (3.2), `VarCouldBeVal` (4.1) and `HasPlatformType`
  (kotlin-jvm 1.6), which `./gradlew :<module>:detektMain` runs, and `NamedArguments` (5.4),
  `NestedScopeFunctions` (5.7), `ElseCaseInsteadOfExhaustiveWhen` (8.6) and `ForbiddenMethodCall`
  (9.13, kotlin-jvm 2.6, 6.3, 6.8). A line a change adds is held to them in review.
- **Why.** `5085d74` applied the detekt plugin, which puts only its untyped `detekt` task in `check`,
  on detekt's defaults (`config/detekt.yml:1-3`). #511 and #522 ask
  for them.
- **Probe.** A `!!` planted in `sdk-io-okio3` passes `./gradlew :sdk-io-okio3:detekt`, failing
  `./gradlew :sdk-io-okio3:detektMain`;
  `grep -cE 'GlobalCoroutineUsage|DataClassShouldBeImmutable|OptionalUnit|BracesOnIfStatements|ForbiddenImport' config/detekt.yml`
  prints 1, `GlobalCoroutineUsage`.
