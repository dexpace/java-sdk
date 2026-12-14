# Build and toolchain behaviour that misleads a check

A scoped Gradle run answers for the tasks it ran. What it skipped, it says nothing about.

## Run `./gradlew build` on the final head before calling a change done
`build-before-done`

- **Rule.** Before a change to a module, a build script or a keep rule is called done, run
  `./gradlew build` on its final head. A module's own `build` or `test` skips
  `:sdk-shrink-test:r8Run`, the one check that shrinks a consumer with the shipped keep rules and
  runs it, and the root's aggregate `:koverVerify`.
- **Why.** While #106 was built, only the shrunk run caught Jackson keep rules too narrow for
  `SerializationConfig`'s static initializer, which no module's own build exercises (#106).
- **Probe.** At `941cb74`, in a throwaway worktree, delete
  `sdk-serde-jackson/src/main/resources/META-INF/proguard/sdk-serde-jackson.pro`:
  `./gradlew :sdk-serde-jackson:build` passes and lists no `:sdk-shrink-test` task and no root
  `:koverVerify`, while `./gradlew :sdk-shrink-test:r8Run` fails at `r8Shrink`, naming the missing
  file.
