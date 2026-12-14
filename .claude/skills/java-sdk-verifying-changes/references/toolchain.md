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
  and no root `:koverVerify`, and `./gradlew :sdk-shrink-test:r8Run` fails at `r8Shrink`, naming
  the missing file. `./gradlew build -x :sdk-shrink-test:r8Run --dry-run` lists `:koverVerify` and
  no `r8Shrink`.
