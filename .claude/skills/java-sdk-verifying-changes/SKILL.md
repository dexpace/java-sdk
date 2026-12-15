---
name: java-sdk-verifying-changes
description: Use when writing or changing a test, or a script under .claude/skills, writing a doc comment, README.md or a docs/ page, fixing a defect, editing a build script, R8 keep rule or quality gate (a Gradle build file, build-logic, config/detekt.yml, .editorconfig, gradle/libs.versions.toml), claiming that a test, check or fix catches or prevents something, comparing behaviour with main, stating a count or an every/never/only claim about the code, or before calling a change done.
---

# Verifying java-sdk changes

A result holds only when something outside could disagree: a planted defect, a probe, a `main`
control, another order or thread. `CLAUDE.md`'s "Verify by executing" is the rule; this skill is
how.

The bar is `CLAUDE.md`'s: done means nothing left to find, shown by the round that ends the review
(`.claude/skills/java-sdk-reviewing-prs/references/rounds.md#review-ends-with-nothing-left`). A defect `main` shares inside the change's mechanism is fixed or filed, never a reason
to stop (`.claude/skills/java-sdk-reviewing-prs/references/correctness.md#better-than-main`), and a
fix goes to the type owning the broken state
(`references/sweep-every-site.md#fix-at-the-invariants-owner`).

## Claim → probe

| Claim | Probe |
|---|---|
| test T catches defect D | plant D in a throwaway worktree (`references/mutation.md#plant-in-a-throwaway-worktree`) and run `./gradlew :<module>:test --tests '<FQCN>' --rerun`; the output names T failing, the mutant compiled, and the clean tree passes (`references/mutation.md#mutation-controls`) |
| this guard matters | force each side of the condition (`cond \|\| true`, `cond && false`); a test reddens for each. Coverage cannot see a side holding no statement |
| no regression against main | each new test fails on `main`, run in a throwaway worktree of `origin/main`, and the whole suite passes at the head |
| Java 8 bytecode | `javap -v -cp <module>/build/classes/kotlin/main <class>` prints `major version: 52` for a Java-8 module's class |
| coverage | Kover per class, not the aggregate: each changed class in the report `./gradlew koverHtmlReport` writes |
| cancellation or interrupt honoured | a test interrupts the blocked call and asserts what `CLAUDE.md`'s interrupt convention promises, or cancels its future and asserts what `.claude/skills/java-sdk-designing-code/references/design-rules.md#cancel-reaches-the-work` promises |
| thread-safe | a concurrent test that fails with the lock removed, at a measured rate (`references/mutation.md#kill-rate-for-a-scheduled-detector`) |
| a count | derived by a command that names its revision (`references/derive-never-maintain.md#no-maintained-counts-or-state-in-prose`) |

## Habits

- Before trusting "identical" or "none found", print what ran.
- Read every result line: an uncompiled mutant, an unrun test and another test's failure look like
  verdicts (`references/mutation.md#read-the-kill-in-the-output`).
- Iterate with `./gradlew :<module>:test --tests '<FQCN>'` on the touched modules.
- Before finishing a change you wrote, run the build `references/toolchain.md#build-before-done`
  names on the final head; a review reads CI's run instead
  (`.claude/skills/java-sdk-reviewing-prs/references/rounds.md#ci-is-the-gate`).

## References

- `references/claims.md`: what comments, KDoc, docs, commits, PR bodies and safety arguments claim,
  and what a script or check assumes of the tools it runs.
- `references/tests-that-bite.md`: tests that fail when the code is wrong: close counts on failure
  paths, each input a retry or redirect change reads, branches that change no result, transport
  tests at the wire, a library adapter's routes, header spellings, bounded waits.
- `references/mutation.md`: planting defects without fooling yourself.
- `references/sweep-every-site.md`: every site and sentence a change touches.
- `references/derive-never-maintain.md`: counts, lists and copies that drift.
- `references/toolchain.md`: what a scoped Gradle run skips, a branch only another JDK takes, and
  a gate a build script turns off.
