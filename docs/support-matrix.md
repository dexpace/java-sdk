# Support Matrix

*Verified: 2027-01-01.*

Exact pinned patch versions for every library and Gradle plugin live in
[`gradle/libs.versions.toml`](../gradle/libs.versions.toml), and the Gradle wrapper version lives in
[`gradle/wrapper/gradle-wrapper.properties`](../gradle/wrapper/gradle-wrapper.properties). This
document tracks the supported runtime baselines, published modules, and upstream support timelines
for the dependency lines the SDK compiles and tests against.

## Java Runtimes

| Java Line | SDK Scope | Upstream Support (Eclipse Temurin, verified 2027-01-01) | Reference |
|---|---|---|---|
| **Java 8** | Bytecode baseline for `sdk-core`, `sdk-io-okio3`, `sdk-async-coroutines`, `sdk-async-reactor`, `sdk-async-netty`, `sdk-transport-okhttp`, `sdk-serde-jackson`, and `sdk-plugin-testing` | End of Availability at least Dec 2032 | [adoptium.net/support](https://adoptium.net/support/) |
| **Java 11** | Bytecode target for `sdk-transport-jdkhttp` (`java.net.http.HttpClient`, JEP 321) | End of Availability at least Jan 2032 | [adoptium.net/support](https://adoptium.net/support/) |
| **Java 21** | CI verification target (`testOnJdk21` suites across `sdk-core`, `sdk-plugin-testing`, `sdk-transport-jdkhttp`, `sdk-async-coroutines`, `sdk-async-reactor`, `sdk-async-netty`; JMH allocation gate) | End of Availability at least Sep 2031 | [adoptium.net/support](https://adoptium.net/support/) |

## Build & Toolchain

| Tool | Supported Line | Upstream Support (verified 2027-01-01) | Source of Truth / Reference |
|---|---|---|---|
| **Kotlin** | `2.4` | JVM standard library 18-month security support until `2027-12-03` (latest in 2.4 line: `2.4.21`; `2.5` line also released, supported until `2028-06-02`) | `kotlin` in [`gradle/libs.versions.toml`](../gradle/libs.versions.toml) · [kotlinlang.org/docs/releases.html](https://kotlinlang.org/docs/releases.html) |
| **Gradle** | `9.5` | Managed via Gradle wrapper | [`gradle/wrapper/gradle-wrapper.properties`](../gradle/wrapper/gradle-wrapper.properties) |

## Published Modules

All published artifacts share the `org.dexpace` group and aligned version from
[`gradle.properties`](../gradle.properties) and apply `id("dexpace.published-module")`
(verify with `grep -l 'id("dexpace.published-module")' */build.gradle.kts`). Consumers can import
`org.dexpace:sdk-bom` to align all nine library modules without repeating versions.

| Module | JVM Target | Published `api` Dependencies | Published `implementation` Dependencies |
|---|---|---|---|
| `sdk-bom` | N/A (`java-platform`, POM/module only) | Version constraints for all 9 published library modules | None |
| `sdk-core` | 8 | `org.slf4j:slf4j-api` (`2.0`) | None (beyond `kotlin-stdlib`) |
| `sdk-io-okio3` | 8 | `sdk-core` | `com.squareup.okio:okio` (`3`) |
| `sdk-async-coroutines` | 8 | `sdk-core`, `org.jetbrains.kotlinx:kotlinx-coroutines-core` (`1.11`) | None |
| `sdk-async-reactor` | 8 | `sdk-core`, `io.projectreactor:reactor-core` (`3.8`) | None |
| `sdk-async-netty` | 8 | `sdk-core`, `io.netty:netty-common` (`4.2`) | None |
| `sdk-transport-okhttp` | 8 | `sdk-core`, `com.squareup.okhttp3:okhttp` (`5`) | None |
| `sdk-transport-jdkhttp` | 11 | `sdk-core` | None (uses JDK `java.net.http`) |
| `sdk-serde-jackson` | 8 | `sdk-core`, `com.fasterxml.jackson.core:jackson-databind` (`2.21`) | `jackson-module-kotlin`, `jackson-datatype-jsr310`, `jackson-datatype-jdk8` (`2.21`) |
| `sdk-plugin-testing` | 8 | `sdk-core`, `org.junit.jupiter:junit-jupiter` (`5.14`), `org.junit.platform:junit-platform-launcher` (`1.14`), `com.squareup.okhttp3:mockwebserver3` (`5`) | None |

**Unpublished modules:**

- `sdk-instrumentation-otel` — OpenTelemetry tracer bridge (JVM 8); remains unpublished with its
  support policy tracked separately in `#213`.
- `sdk-consumer-test`, `sdk-shrink-test`, `sdk-example`, `sdk-benchmarks` — internal verification,
  sample, and benchmark modules.

## Runtime & API Dependencies

Pinned patch versions are maintained exclusively in
[`gradle/libs.versions.toml`](../gradle/libs.versions.toml).

| Dependency Line | Modules | Upstream Support Status (verified 2027-01-01) | Upstream Reference |
|---|---|---|---|
| **Kotlin stdlib `2.4`** | All Kotlin modules | JVM stdlib 18-month security support until `2027-12-03` (`2.4.21` latest in 2.4; `2.5` supported until `2028-06-02`) | [kotlinlang.org/docs/releases.html](https://kotlinlang.org/docs/releases.html) |
| **SLF4J `2.0`** | `sdk-core` (`api`) | Current stable, actively developed line (no end date published; `1.7.x` is inactive). Requires an SLF4J 2.0 runtime binding (e.g. Logback `1.3+`, `log4j-slf4j2-impl`, or `slf4j-nop`). | [slf4j.org/download.html](https://www.slf4j.org/download.html) |
| **Jackson `2.21`** | `sdk-serde-jackson` | `2.21` LTS open at least until end of January 2028 (`2.18` LTS ended December 2026) | [Jackson Releases](https://github.com/FasterXML/jackson/wiki/Jackson-Releases) |
| **JUnit `5.14`** (Platform `1.14`) | `sdk-plugin-testing` | `5.14.x` supported (no end date published; `< 5.14` unsupported) | [junit-framework SECURITY.md](https://github.com/junit-team/junit-framework/blob/main/SECURITY.md) |
| **Netty `4.2`** | `sdk-async-netty` | Active current line (no end date published; `4.1` EOL is `2027-07-01`, announced 2026-09-09) | [netty.io/news](https://netty.io/news/) |
| **Project Reactor `3.8`** (`reactor-core`) | `sdk-async-reactor` | End of OSS Support `2027-07-31`; End of Enterprise Support `2028-07-31` | [projectreactor.io/support](https://projectreactor.io/support) |
| **OkHttp `5`** | `sdk-transport-okhttp`, `sdk-plugin-testing` (`mockwebserver3`) | `unverified` (no published upstream end-of-support date or policy) | — |
| **Okio `3`** | `sdk-io-okio3` | `unverified` (no published upstream end-of-support date or policy) | — |
| **`kotlinx-coroutines` `1.11`** | `sdk-async-coroutines` | `unverified` (no published upstream end-of-support date or policy) | — |
| **OpenTelemetry API** | `sdk-instrumentation-otel` *(unpublished)* | Unpublished module; support policy tracked separately (`#213`) | — |

### SLF4J 2.0 Compatibility Note

`sdk-core` declares `org.slf4j:slf4j-api` (`2.0`) as an `api` dependency because structured logging
(`ClientLogger`) uses SLF4J 2.0's fluent `LoggingEventBuilder` API. Consumers supply any SLF4J 2.0
binding on the runtime classpath (such as `ch.qos.logback:logback-classic` `1.3+`,
`org.apache.logging.log4j:log4j-slf4j2-impl`, or `org.slf4j:slf4j-nop`).

- If a build forces `slf4j-api` `1.7.x` onto the runtime classpath, `ClientLogger` fails fast on first
  use with an `IllegalStateException` explaining the SLF4J 2.0 requirement (verified by
  `:sdk-core:slf4j17Test`).
- In Gradle builds upgrading from SLF4J `1.7`, conflict resolution raises `slf4j-api` to `2.0`,
  which silences SLF4J `1.7` bindings until the application upgrades its binding to an SLF4J `2.0`
  provider as well.
