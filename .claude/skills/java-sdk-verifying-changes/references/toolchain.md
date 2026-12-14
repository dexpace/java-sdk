# Build and toolchain behaviour that misleads a check

A scoped Gradle run answers for the tasks it ran. What it skipped, it says nothing about.

## Run `./gradlew build` on the final head before calling a change done
`build-before-done`

- **Rule.** Before calling a change done, run `./gradlew build` on its final head: a module's own
  `build` skips `:sdk-shrink-test:r8Run`, which runs a consumer shrunk with the shipped keep rules,
  and the root's `:koverVerify`. Offline, `./gradlew build -x :sdk-shrink-test:r8Run` keeps
  `:koverVerify`; with no JDK 11, scope the build per `CLAUDE.md`'s "Build & Run". The PR's Test
  plan names what was skipped.
- **Why.** Only the shrunk run caught Jackson keep rules stripping annotation enums
  `SerializationConfig`'s static initializer reads; no module's own build shrinks (#106). A body
  named the root build it skipped (#156).
- **Probe.** At `941cb74`, in a throwaway worktree, delete
  `sdk-serde-jackson/src/main/resources/META-INF/proguard/sdk-serde-jackson.pro`:
  `./gradlew :sdk-serde-jackson:build` passes, its `--dry-run` lists no `:sdk-shrink-test` task
  or root `:koverVerify`, and `./gradlew :sdk-shrink-test:r8Run` fails at `r8Shrink`, naming that
  file. `./gradlew build -x :sdk-shrink-test:r8Run --dry-run` lists the root `:koverVerify` and no
  `r8Shrink`.

## Run a branch the runtime JDK gates in a test on a JDK that takes it
`jdk-gated-branch-runs-in-a-test`

- **Rule.** A branch taken only on some JDKs (`client as? AutoCloseable` on 21 and later) runs in
  a test task on a JDK that takes it. Until #503 (for `sdk-transport-jdkhttp`) or #523 (for the
  Java 8 modules) lands, run that test on a second launcher by hand and say so in the PR.
- **Why.** `JdkHttpTransport.close()` calls `HttpClient.close()` on JDK 21 and later, which waits
  for open response bodies; the module's tests run only on JDK 11, so the hang ran in no test
  (#242, `docs/product-spec.md` TRANSPORT-16).
- **Probe.** `git grep -n -E 'as\? AutoCloseable|Runtime\.version\(\)' -- 'sdk-*/src/main/*.kt'`
  lists gated branches. At `941cb74`, with a `MockWebServer` body still streaming, `close()`
  returns at once on JDK 11 and is still blocked after 3 s once `tasks.test` in
  `sdk-transport-jdkhttp/build.gradle.kts` adds
  `javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })`.

## Disable a gate only under the condition that breaks it, then run it
`gate-off-only-where-it-breaks`

- **Rule.** A build-script change that disables or rewires a gate (detekt, ktlint, `apiCheck`, the
  Kover floor) conditions the disable on its cause
  (`JavaVersion.current() >= JavaVersion.VERSION_25` for the detekt 1.23 crash), keeps the gate
  reachable from `check`, and runs the gate on each module it covers under the CI JDK; a gate
  printing `SKIPPED` there is a finding.
- **Why.** Detekt is off unconditionally on `sdk-transport-jdkhttp`, `sdk-async-virtualthreads` and
  `sdk-shrink-test`; enabled on JDK 21, it fails `sdk-transport-jdkhttp` (#326). #8 found the
  documented 80% floor unreachable from `check`, and detekt off on `sdk-transport-okhttp`, which
  the crash never affected.
- **Probe.** With a JDK 21 as `JAVA_HOME`,
  `./gradlew --offline --console=plain :sdk-transport-jdkhttp:detekt :sdk-async-virtualthreads:detekt`
  prints `SKIPPED` for both, which a terminal's default rich console hides. With the
  `enabled = false` block deleted from `sdk-transport-jdkhttp/build.gradle.kts`, its `detekt`
  fails.
