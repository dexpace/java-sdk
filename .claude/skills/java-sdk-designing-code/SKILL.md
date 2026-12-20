---
name: java-sdk-designing-code
description: Use when writing or restructuring production Kotlin or a build script in a published module of this repository (a new type, builder, pipeline plugin or hook, transport, SPI or ServiceLoader provider, public declaration, lock, thread, future, blocking call, I/O, limit, dependency, module or JVM target), or code that holds a credential, token or other secret.
---

# Designing java-sdk code

Correctness comes first (`CLAUDE.md`): the result due is the requirement in `docs/product-spec.md`,
read before the code ("The spec is in charge"). `CLAUDE.md`'s "Conventions" and "Things That Will
Bite You" outrank what follows.

## Before writing

| Adding | Rule | Good example |
|---|---|---|
| a public model or value type | a builder for a model, factories for a value type (`.claude/skills/java-sdk-checking-style/references/departures.md#builder-or-factory-at-any-size`, `references/design-rules.md#builder-rejects-unusable-settings`) | `Request` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/request/Request.kt`, `ETag` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/common/ETag.kt` |
| a public or protected declaration | explicit API at the narrowest visibility, one public entry point per adapter module (`CLAUDE.md`); `java-sdk-changing-the-public-api` | `OkioIoProvider` in `sdk-io-okio3/src/main/kotlin/org/dexpace/sdk/io/OkioIoProvider.kt` |
| a member a Java caller uses | `@JvmStatic`, `@JvmOverloads`, `@JvmSynthetic internal` (`CLAUDE.md`) | `builder` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/request/Request.kt` |
| a loop, retry, queue, cache or buffer | a fixed upper bound (`references/design-rules.md#bound-maps-keyed-by-remote-input`, `references/design-rules.md#bound-what-callers-and-servers-size`) | `MAX_TRACKED_NONCES` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/auth/DigestChallengeHandler.kt` |
| a lock or shared mutable state | `ReentrantLock` taken by `withLock` (`.claude/skills/java-sdk-checking-style/references/departures.md#no-synchronized-block`, `.claude/skills/java-sdk-checking-style/references/departures.md#lazy-without-a-monitor`) | `lock` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/plugins/Monitor.kt` |
| a blocking call | honour `Thread.interrupt()` (`references/design-rules.md#interrupt-or-timeout-by-flag`, `references/design-rules.md#interrupt-flag-only-restored`; `SEAM-13`) | `classify` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/client/TransportFailures.kt` |
| an async method or plugin | fail through the returned future, whose cancel reaches the work (`references/design-rules.md#cancel-reaches-the-work`): `sendAsync` throws on the call site only for the programming errors `ASYNC-2` names, a hook or plugin signals failure by throwing, which the runtime delivers through the future (`PIPE-57`), and a transport's `executeAsync` throws only a fatal error (`TRANSPORT-21`) | `executeAsync` in `sdk-transport-jdkhttp/src/main/kotlin/org/dexpace/sdk/transport/jdkhttp/JdkHttpTransport.kt` |
| a transport | `references/deciding-once.md#native-defaults-pinned`, `references/deciding-once.md#shared-transport-logic-in-core`, `references/design-rules.md#failures-surface-as-the-declared-type`, `references/design-rules.md#body-write-failure-aborts`, `references/design-rules.md#one-shot-body-written-once`; cancellation reaching the native client, `close()` only what the SDK built (`CLAUDE.md`) | `close` in `sdk-transport-okhttp/src/main/kotlin/org/dexpace/sdk/transport/okhttp/OkHttpTransport.kt` |
| a pipeline plugin or hook | its `Position` (`CALL` or `ATTEMPT`) and `Order` (`docs/pipelines.md`; `references/design-rules.md#close-what-you-abandon`, `references/deciding-once.md#redirect-safety-at-the-choke-point`) | `SetDate` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/http/pipeline/plugins/SetDate.kt` |
| an SPI or a `ServiceLoader` provider | how `Io.provider` discovers one (`CLAUDE.md`); `java-sdk-changing-the-public-api` | `OkioIoProviderLoader` in `sdk-io-okio3/src/main/kotlin/org/dexpace/sdk/io/OkioIoProviderLoader.kt` |
| I/O | the `io` contracts, and no concrete I/O library in `sdk-core` (`CLAUDE.md`; `docs/io.md`; `references/design-rules.md#pump-rejects-zero-read`) | `BufferedSource` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/io/BufferedSource.kt` |
| a credential, or a header that may carry a secret | redacted in every string form and log line (`references/design-rules.md#secrets-leave-only-through-a-redactor`, `references/design-rules.md#credentials-stay-with-the-seed-origin`) | `toString` in `sdk-core/src/main/kotlin/org/dexpace/sdk/core/auth/BearerToken.kt` |
| a dependency, module or JVM target | `CLAUDE.md`'s conventions; versions in `gradle/libs.versions.toml` | `sdk-transport-jdkhttp/build.gradle.kts` |

Before changing a layer an open decision or redesign may retire, read that issue
(`.claude/skills/java-sdk-shipping-prs/references/commits-and-prs.md#follow-recorded-decisions`).
`gh issue list -R dexpace/java-sdk --state open --limit 1000` lists them under
`--search 'Decision in:title'`, `--search 'decide in:title'` and `--label design`.

## Already checked

Leave formatting, explicit API, warnings, an unregenerated API dump and the coverage floor to
`./gradlew build`, binary compatibility to `java-sdk-changing-the-public-api`, the style rules the
build loosens or omits to `java-sdk-checking-style`, and proof to `java-sdk-verifying-changes`.

## References

- `references/design-rules.md`: builder settings, charsets, path segments, foreign values and numbers;
  transport failures and body writes; closing responses, views and delegates; reading sources and
  one-shot bodies; a Java implementation's null; failures raised while handling one; interrupts and
  cancellation; limits on remote input; credentials and redaction; declarations without a caller.
- `references/deciding-once.md`: policies and constants, merged log keys, what the model rejects,
  native-client defaults, shared transport logic and redirect safety, each decided once.
