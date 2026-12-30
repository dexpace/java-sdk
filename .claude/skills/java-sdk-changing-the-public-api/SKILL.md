---
name: java-sdk-changing-the-public-api
description: Use when adding, changing or removing a public or protected declaration of a published module (one applying dexpace.published-module), an @Jvm annotation or default argument on one, what one accepts, throws or returns, its api/*.api dump, a ServiceLoader SPI or the META-INF/services and keep-rule files behind it, a module's JVM target or toolchain, or a published module's dependencies; or when deciding whether a change is breaking.
---

# Changing the java-sdk public API

A published module commits the JVM signatures of its public and protected declarations to
`<module>/api/<module>.api`, and `apiCheck` holds the build to that dump. This skill adds what the
dump does not show to `CLAUDE.md`'s "Conventions" and "Things That Will Bite You".
`grep -l 'id("dexpace.published-module")' */build.gradle.kts` lists the published modules.

## Before writing it

1. Find the recorded decision in the tracker, closed issues included, searched as `CLAUDE.md`'s
   "Commits & pull requests" says, and the `docs/product-spec.md` requirement the member serves.
2. Decide whether it breaks, then choose between an added overload and a changed signature:
   - **binary**, which a compiled caller meets whether or not its source still compiles: a
     signature the dump loses (`references/api-lessons.md#dump-removals-listed-as-breaking`) or a
     parameter added (`references/api-lessons.md#added-parameter-moves-default-stub`);
   - **source**, which the dump misses or shows as an addition: a `@Throws` added or dropped
     (`references/api-lessons.md#throws-change-breaks-java-source`), an abstract member added,
     which an old implementation meets as `AbstractMethodError`, or a `protected` member widened to
     `public` (`references/api-lessons.md#abstract-member-breaks-implementers`);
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

- **The dump.** `./gradlew :<module>:apiCheck` fails on any difference, an addition included.
  Regenerate it as `CLAUDE.md`'s "Things That Will Bite You" says, check one that does not move
  by its "Verify by executing", and read its diff by
  `references/api-lessons.md#lost-signature-read-by-class`.
- **Breaking.** `!` and a Breaking section, as `CLAUDE.md`'s "Commits & pull requests" asks
  (`java-sdk-shipping-prs`), the section naming each break with what a caller writes instead
  (`references/api-lessons.md#dump-removals-listed-as-breaking`).
- **`ServiceLoader` SPI.** A registered class needs a public no-arg constructor, which a Kotlin
  `object` lacks, so `sdk-io-okio3` registers the shim `OkioIoServiceProvider` in
  `sdk-io-okio3/src/main/resources/META-INF/services/org.dexpace.sdk.core.io.IoProvider`. It is
  `internal` (public in bytecode) and absent from the dump, so `apiCheck` misses a rename the
  file does not follow, which `./gradlew :sdk-core:test --tests 'org.dexpace.sdk.core.io.IoTest'`
  fails on. A shrinker may not see its reflective construction, so
  `sdk-io-okio3/src/main/resources/META-INF/proguard/sdk-io-okio3.pro` keeps it.
- **JVM target or toolchain.** A module leaving Java 8 overrides the three settings `CLAUDE.md`'s
  "Conventions" names, together. Raising a published module's target drops consumers on the older
  JDK, so it takes `!`; `javap -v` prints a class's `major version` (`java-sdk-verifying-changes`).
- **Dependencies.** A dependency whose type a published signature names ties consumers to its
  version, and a major bump of it can break them;
  `grep -hvw synthetic */api/*.api | grep -oE '(L|[:,] )[a-z0-9_]+(/[a-z0-9_]+)*/' | sed -E 's/^(L|[:,] )//' | sort -u | grep -vE '^(java|javax|kotlin|org/dexpace)/'`
  lists those packages, a supertype's included
  (`references/api-lessons.md#dependency-scope-follows-the-abi`).

## References

- `references/api-lessons.md`: breaks the dump shows (lost signatures and how to read a removed
  line, `$default` stubs, abstract members), breaks it misses (`@Throws`, behaviour), Java
  spellings (static members, overloads and short forms, builders, value classes, function types),
  returned collections, one public name per value or operation, and dependency scopes.
