---
name: java-sdk-checking-style
description: Use when checking Kotlin in this repository against the org styleguide, in a review's developer-experience or consistency angle, or when a styleguide rule or the org's kotlin-styleguide or kotlin-jvm-styleguide skill seems to disagree with this repository.
---

# Checking java-sdk Kotlin against the styleguide

`CLAUDE.md` names the guide this code follows and orders its concerns ("Correctness comes first"), its
Conventions restate the rules most likely to bite, and `./gradlew build` holds what ktlint, detekt and
the compiler can state. Most of the guide's rules name review in their **Enforcement** line, many of
them nothing else. This skill is that review.

It reads the chapters in the `styleguide` submodule, not the org's digests of them
(`styleguide/skills/kotlin-styleguide/SKILL.md`, `styleguide/skills/kotlin-jvm-styleguide/SKILL.md`),
which `.claude/skills` does not hold and which contradict this repository in places
(`references/departures.md`).

## Check a change

1. Check the guide out (`git submodule update --init styleguide`), take the chapters the change calls
   for from the table, and list their rules: `grep -n '^### ' <chapter>`.
2. Read each listed rule to its **Enforcement** line, as a heading only finds a rule and its body can
   name lines the heading does not. Hold each line the change adds to it, and to `CLAUDE.md`'s
   "Conventions (enforced …)", which add rules of their own. Skip what ktlint and detekt hold, but an
   Enforcement line naming one of their rules holds nothing until a breach planted in a throwaway
   worktree fails `./gradlew :<module>:ktlintCheck :<module>:detekt`. Where it passes, the rule is
   review's, as every detekt rule is in the two modules detekt skips
   (`references/departures.md#detekt-skipped-modules-reviewed`).
3. Where a line looks like a breach, read the rule's exceptions, which are in its body, never its
   heading.
4. Look the rule up in `references/departures.md`. A departure is followed, not reported.
5. A finding names the rule's number and chapter, the file and line, and what the rule says, ranked as
   `java-sdk-reviewing-prs` ranks one.

A line the change leaves alone is no finding here; a breach on one is filed by `CLAUDE.md`'s "Filing
issues". A breach a tool could catch is a check to file, by `java-sdk-curating-skills`.

| The change adds | Chapters |
|---|---|
| any Kotlin | `styleguide/kotlin/README.md`, `styleguide/kotlin/01-formatting-and-tooling.md`, `styleguide/kotlin/02-naming-conventions.md`, `styleguide/kotlin/03-nullability.md`, `styleguide/kotlin/04-variables-and-declarations.md`, `styleguide/kotlin/05-functions.md`, `styleguide/kotlin/07-kotlin-idioms.md`, `styleguide/kotlin/08-error-handling.md`, `styleguide/kotlin/14-documentation.md`, `styleguide/kotlin-jvm/README.md` |
| a class, object, enum or sealed type | `styleguide/kotlin/06-classes-and-data-modeling.md` |
| a public or protected declaration, a builder or an interface | `styleguide/kotlin/10-api-design.md`, `styleguide/kotlin-jvm/01-java-interop.md` |
| a lock, thread, executor, future, coroutine or `Flow` | `styleguide/kotlin/09-concurrency.md`, `styleguide/kotlin-jvm/02-jvm-concurrency.md` |
| a test | `styleguide/kotlin/11-testing.md` |
| a package, file or module | `styleguide/kotlin/12-module-organization.md` |
| a stream, body, connection, pool or `Closeable` | `styleguide/kotlin/13-resource-management.md` |
| work on a path every request takes | `styleguide/kotlin/15-performance.md`, `styleguide/kotlin-jvm/07-jvm-performance.md` |
| a Spring or Ktor integration | `styleguide/kotlin-jvm/03-jvm-frameworks.md` |
| persistence (JPA, SQL) | `styleguide/kotlin-jvm/04-persistence.md` |
| JSON, Jackson, or a time or a date | `styleguide/kotlin-jvm/05-serialization.md` |
| a log call or an MDC key | `styleguide/kotlin-jvm/06-logging.md` |
| a build file, a dependency or a JVM target | `styleguide/kotlin-jvm/08-build-and-distribution.md` |

## References

- `references/departures.md`: where `CLAUDE.md` departs from the guide or the org's skills (builders at
  any size, no `synchronized`, Java 8 modules tested on JDK 8, the two modules detekt skips), and what
  holds each.
