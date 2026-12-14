---
name: java-sdk-changing-the-public-api
description: Use when changing a public or protected declaration of a published module (one applying dexpace.published-module), an @Jvm annotation or default argument on one, what one accepts, throws or returns, its api/*.api dump, a ServiceLoader SPI or the META-INF/services and keep-rule files behind it, a module's JVM target or toolchain, or a published module's dependencies; or when deciding whether a change is breaking.
---

# Changing the java-sdk public API

A published module commits the JVM signatures of its public and protected declarations to
`<module>/api/<module>.api`, and `apiCheck` holds the build to that dump. `CLAUDE.md`'s
"Conventions" and "Things That Will Bite You" give the rules; this skill adds what the dump does
not show. `grep -l 'id("dexpace.published-module")' */build.gradle.kts` lists the published
modules.

## Before writing it

1. Find the recorded decision: the tracker, closed issues included
   (`gh issue list -R dexpace/java-sdk --state all --limit 1000 --search "<type or member>"`), and
   the `docs/product-spec.md` requirement the member serves.
2. Decide whether it breaks, then choose between an added overload and a changed signature:
   - **binary**, which a compiled caller meets whether or not its source still compiles: a dump
     line dropped (`references/api-lessons.md#dump-removals-listed-as-breaking`), a parameter added
     (`references/api-lessons.md#added-parameter-moves-default-stub`), or an abstract member added
     (`references/api-lessons.md#abstract-member-breaks-implementers`);
   - **source**, which the dump misses: a `@Throws` added or dropped
     (`references/api-lessons.md#throws-change-breaks-java-source`);
   - **behaviour**, which no signature shows
     (`references/api-lessons.md#behaviour-break-needs-bang`).
3. Write it for a Java caller too: `@JvmOverloads` on defaulted parameters, `@JvmStatic` on
   `object` and companion members, `@JvmName` where a JVM name would clash or mangle,
   `@JvmSynthetic` on an `internal` member Java must not reach (`CLAUDE.md`'s "Conventions"), and
   no value class or Kotlin function type in the signature
   (`references/api-lessons.md#java-spelling-in-the-dump`,
   `references/api-lessons.md#no-value-class-in-published-signatures`,
   `references/api-lessons.md#fun-interface-for-java-functions`).

## What changes with it

- **The dump.** `./gradlew :<module>:apiCheck` fails on any difference, an addition included. Run
  `./gradlew :<module>:apiDump` only for a change you meant, read its diff, and commit it with
  the change; a dump that does not move is checked as `CLAUDE.md`'s "Verify by executing" says.
- **Breaking.** The PR title and each commit making the break take `!`, the commit body explains
  it (Conventional Commits also reads a `BREAKING CHANGE:` footer), and the PR body's Breaking
  section names each break and what a caller writes instead (`CLAUDE.md`'s "Commits & pull
  requests", `java-sdk-shipping-prs`).
- **`ServiceLoader` SPI.** A registered class needs a public no-arg constructor, which a Kotlin
  `object` lacks, so `sdk-io-okio3` registers the shim `OkioIoProviderLoader` in
  `sdk-io-okio3/src/main/resources/META-INF/services/org.dexpace.sdk.core.io.IoProvider`. It is
  `internal` (public in bytecode) and absent from the dump, so `apiCheck` misses a rename the
  file does not follow, which `./gradlew :sdk-core:test --tests 'org.dexpace.sdk.core.io.IoTest'`
  fails on. R8 needs it kept (`references/api-lessons.md#service-class-kept-for-r8`).
- **JVM target or toolchain.** A module leaving Java 8 overrides the three settings `CLAUDE.md`'s
  "Conventions" names, together. Raising a published module's target drops consumers on the older
  JDK, so it takes `!`; `javap -v` prints a class's `major version` (`java-sdk-verifying-changes`).
- **Dependencies.** A dependency whose type a published signature names ties consumers to its
  version, and a major bump of it can break them;
  `grep -ohE 'L[a-z0-9_]+(/[a-z0-9_]+)*/' */api/*.api | sort -u | grep -vE '^L(java|javax|kotlin|org/dexpace)/'`
  lists those packages. `sdk-core` takes only what `CLAUDE.md`'s "Conventions" allows, bar
  `kotlin-reflect`, which #418 tracks dropping.

## References

- `references/api-lessons.md`: breaks the dump shows (dropped lines, `$default` stubs, abstract
  members), breaks it misses (`@Throws`, behaviour), Java spellings (static members, overloads,
  builders, value classes, function types), and `ServiceLoader` keep rules.
