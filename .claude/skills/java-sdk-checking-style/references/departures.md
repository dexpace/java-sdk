# Where this repository departs from the styleguide

Each rule says where the guide, or the org's kotlin-styleguide or kotlin-jvm-styleguide skill, tells a
reader otherwise than this repository does, and what holds the difference. A number such as 10.6 is a
rule of `styleguide/kotlin/`, and one such as kotlin-jvm 8.10 a rule of `styleguide/kotlin-jvm/`, read
at styleguide @d83f04a. If a chapter no longer says what a rule here quotes, the guide has moved:
correct the rule here rather than reading it across.

## Build a public model through its builder, whatever its size
`builder-at-any-size`

- **Rule.** Rule 10.6 builds a type of few parameters from default arguments, and a large
  configuration object through a `@DslMarker` builder DSL. Here a public model takes `CLAUDE.md`'s
  convention at any size: a private constructor, a builder implementing `Builder` whose `build()`
  validates, and a pre-filled `newBuilder()`, as `Request` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/request/Request.kt` does.
- **Why.** `SEAM-29` and `HTTP-2` in `docs/product-spec.md` route construction through a validating
  builder or factory, never a public field-wise constructor, and ask for one `Builder` contract that
  generic folding helpers accept (#211); #6 set the convention in `CLAUDE.md`.
- **Probe.** `git grep -nE 'class [A-Za-z]+ private constructor' -- '*/src/main/*.kt'` lists each type
  built only through its builder or a factory, and a public model a change adds belongs among them.

## Lock with `ReentrantLock` even where rule 9.9 allows `synchronized`
`no-synchronized-block`

- **Rule.** Rules 9.9 and kotlin-jvm 2.9 allow `synchronized` around a short critical section that
  cannot suspend. Here no code holds a `synchronized` block or `@Synchronized`: a lock is a
  `ReentrantLock` taken by `withLock` (`CLAUDE.md`, "Conventions (enforced …)"), as `lock` in
  `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/steps/BearerTokenAuthStep.kt` is.
- **Why.** On JDK 21, the target of `sdk-async-virtualthreads`, a virtual thread blocking inside a
  monitor pins its carrier thread, where one blocking under a `ReentrantLock` unmounts; #6 set the
  convention for that reason.
- **Probe.** `git grep -nE 'synchronized *[({]|@Synchronized' -- '*.kt'` finds nothing.

## Test a Java 8 module on its JDK 8 toolchain, not the 21 kotlin-jvm 8.10 asks
`java-8-modules-test-on-8`

- **Rule.** Rule kotlin-jvm 8.10 and its guide target JDK 21+ and bind tests to a 21+ toolchain. Here
  each published module but `sdk-transport-jdkhttp` (11) and `sdk-async-virtualthreads` (21) compiles
  Java 8 bytecode on a JDK 8 toolchain, which runs its tests too
  (`CLAUDE.md`, "Conventions (enforced …)"). A finding asking such a module for a 21 toolchain or a
  newer JDK's API is wrong.
- **Why.** #6 kept modules on `jvmToolchain(8)` so that the compiler refuses Java 9+ APIs and JDK 8
  consumers can load the published bytecode.
- **Probe.** `./gradlew :sdk-io-okio3:test --rerun --info | grep "Starting process 'Gradle Test Executor"`
  names a `java` under a JDK 8 home.

## Review the two modules detekt skips against the rules it holds elsewhere
`detekt-skipped-modules-reviewed`

- **Rule.** Rule 1.1 has CI run detekt on every module. `sdk-transport-jdkhttp` and
  `sdk-async-virtualthreads` skip it (`CLAUDE.md`, "Build & Run"), so a line a change adds there is held
  in review to the detekt rules `config/detekt.yml` turns on over detekt's defaults, as detekt holds
  them in every other module.
- **Why.** #8 recorded the skip in `CLAUDE.md`: detekt 1.23.x crashes on a JDK 25+ system toolchain for
  a module whose toolchain is not 8. The two modules' `build.gradle.kts` name the upstream issue and
  when to re-enable it.
- **Probe.** `./gradlew :sdk-transport-jdkhttp:detekt :sdk-async-virtualthreads:detekt --console=plain`
  prints both tasks `SKIPPED`.
