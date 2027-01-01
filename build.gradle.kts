/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import java.net.URI

plugins {
    // The `base` plugin gives the root project the standard lifecycle tasks (notably
    // `check` and `build`). Without it the root has no `check` task to hang the aggregate
    // coverage verification on, so the documented 80% floor would never run from a plain
    // `./gradlew build`. See the `check` wiring near the bottom of this file.
    base

    // `apply false` brings the Kotlin plugin onto the classpath so each subproject can
    // declare `plugins { kotlin("jvm") }` without restating the version — but does not
    // apply Kotlin to the root project itself (which has no source).
    alias(libs.plugins.kotlin.jvm) apply false

    // Kover is applied to the root so it can aggregate coverage across subprojects. Each
    // subproject opts in via `plugins { id("org.jetbrains.kotlinx.kover") }`; the root
    // collates their `kover.xml` / `kover.html` reports into one combined view.
    alias(libs.plugins.kover)

    // Binary-compatibility-validator generates .api snapshot files per module so that
    // accidental public-API breakage is caught in CI. Run `./gradlew apiDump` to regenerate
    // the baseline after intentional API changes.
    alias(libs.plugins.binary.compatibility.validator)

    // ktlint enforces Kotlin style across all source sets.
    alias(libs.plugins.ktlint)

    // detekt performs static analysis across all source sets.
    alias(libs.plugins.detekt)

    // Bring `build-logic`'s Kotlin conventions plugin onto the root classpath so every Kotlin
    // subproject applies it automatically below.
    id("dexpace.kotlin-conventions") apply false
}

// `group` and `version` are set once in `gradle.properties` and applied by Gradle to the root
// project and every subproject — see that file.

// Coverage: aggregate every Kover-enabled *library* subproject through this root project's
// reports. `sdk-example` is deliberately absent: it is sample code built around a `main()`, and
// folding it into the aggregate would drag the 80% line-coverage floor down for code that exists
// to be read and run, not unit-tested to the library standard. The example does not apply the
// Kover plugin, so it contributes nothing to these reports; its own smoke test still runs under
// `build` and proves the sample assembles and executes end-to-end.
dependencies {
    kover(project(":sdk-core"))
    kover(project(":sdk-io-okio3"))
    kover(project(":sdk-async-coroutines"))
    kover(project(":sdk-async-reactor"))
    kover(project(":sdk-async-netty"))
    kover(project(":sdk-transport-okhttp"))
    kover(project(":sdk-transport-jdkhttp"))
    kover(project(":sdk-serde-jackson"))
    kover(project(":sdk-plugin-testing"))
    kover(project(":sdk-instrumentation-otel"))
}

kover {
    reports {
        filters {
            excludes {
                // Test fixtures (test-only support code, fully-qualified org.dexpace namespace).
                classes("org.dexpace.sdk.core.testing.*")
            }
        }
        verify {
            rule {
                // Floor on aggregate LINE coverage. Branch coverage is reported but not gated.
                // The floor starts loose and is raised in dedicated coverage-PR commits.
                minBound(80)
            }
        }
    }
}

// Make the aggregate coverage floor and per-call allocation gate real: hang both the
// root-aggregate `koverVerify` (the only task carrying `minBound(80)`) and
// `:sdk-benchmarks:verifyAllocations` off the root `check` lifecycle task. Because the `base`
// plugin wires `build` → `check`, a plain `./gradlew build` (or `check`) runs both and fails when
// either floor is breached. The per-module `koverVerify` tasks carry no rule and pass trivially,
// so the coverage floor is enforced exactly once — no double-counting.
tasks.named("check") {
    dependsOn(tasks.named("koverVerify"))
    dependsOn(":sdk-benchmarks:verifyAllocations")
}

// Keep the unpublished modules out of the binary-compatibility snapshot. None ships a public
// artifact, so none needs a committed `.api` file; without these exclusions apiCheck would
// demand one (and apiDump would generate a spurious snapshot for an unpublished module).
//   - `sdk-plugin-testing`: the unpublished internal contract-test kit (included in Kover).
//   - `sdk-instrumentation-otel`: the unpublished OpenTelemetry tracer bridge (included in Kover).
//   - `sdk-shrink-test`: the test-only R8 shrink-survival guard (excluded from Kover).
//   - `sdk-example`: the runnable end-to-end usage sample (an `application` module, no stable ABI;
//     excluded from Kover).
//   - `sdk-benchmarks`: the JMH allocation-gate module (no published artifact or ABI; excluded
//     from Kover).
apiValidation {
    ignoredProjects += "sdk-plugin-testing"
    ignoredProjects += "sdk-instrumentation-otel"
    ignoredProjects += "sdk-shrink-test"
    ignoredProjects += "sdk-example"
    ignoredProjects += "sdk-benchmarks"
    ignoredProjects += "sdk-consumer-test"
    nonPublicMarkers += "org.dexpace.sdk.core.InternalDexpaceApi"
    ignoredPackages += "org.dexpace.sdk.core.internal"
}

allprojects {
    repositories {
        mavenCentral()
        maven {
            // For maven snapshots
            url = URI.create("https://oss.sonatype.org/content/repositories/snapshots/")
        }
        // Google's Maven repo hosts R8 (com.android.tools:r8), used only by the test-only
        // sdk-shrink-test module. Restricted to that group so it is not consulted for anything else.
        google {
            content {
                includeModule("com.android.tools", "r8")
            }
        }
    }

    // Plugin application lives in each subproject's own `plugins {}` block — the old
    // `apply(plugin = ...)` form is discouraged by the Kotlin DSL. These callbacks fire
    // once the relevant plugin is actually applied in a subproject.
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
            jvmToolchain(8)
            // Explicit-api strict mode: every public declaration in the main source set must
            // specify a visibility modifier and (for non-trivial returns) an explicit return
            // type. The DSL form scopes this to the main source set — tests and test
            // fixtures keep Kotlin's default-public behaviour for terse `@Test fun foo() {}`.
            explicitApi = org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode.Strict
        }

        // NOTE: Any new module that REQUIRES a newer JDK's APIs (e.g. virtual threads, sequenced
        // collections) MUST override all three of `jvmToolchain(N)`, the `java { sourceCompatibility
        // / targetCompatibility + toolchain }` block, and `compilerOptions { jvmTarget.set(...) }`
        // in its own build script (CLAUDE.md, "Conventions"). Overriding only the toolchain
        // produces bytecode that references newer stdlib symbols but targets JVM_1_8 format —
        // consumers on JDK 8 will see NoSuchMethodError at runtime — and omitting the `java {}`
        // block trips Gradle's JVM-target validation.
        tasks.withType<KotlinCompile>().configureEach {
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_1_8)
                // Interface default methods compile to real JVM defaults with no `DefaultImpls`
                // shims: nothing has been published that compiled against the shims
                // (.claude/skills/java-sdk-checking-style/references/departures.md#jvm-default-no-compatibility).
                jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)
                allWarningsAsErrors.set(true)
            }
        }

        dependencies {
            // Modern nullability annotations on the compile classpath. kotlin-stdlib pins the ancient
            // org.jetbrains:annotations:13.0 transitively, which lacks @UnknownNullability; Kotlin 2.4.0
            // tooling materialises inferred platform types with that annotation and reports it as
            // inaccessible against 13.0. compileOnly keeps it out of the published POM and ABI.
            add("compileOnly", libs.jetbrains.annotations)
        }

        apply(plugin = "dexpace.kotlin-conventions")
    }

    plugins.withId("java") {
        extensions.configure<JavaPluginExtension> {
            withSourcesJar()
            withJavadocJar()
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = JavaVersion.VERSION_1_8

            toolchain {
                languageVersion.set(JavaLanguageVersion.of(8))
            }
        }
    }

    // Reproducible archives: strip timestamps and sort archive entries so that
    // byte-for-byte identical JARs are produced from the same source across machines.
    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }

    // Stamp the SDK coordinates into every Jar manifest so `SdkInfo.sdkVersion` (which reads
    // `Package.getImplementationVersion()` beside the title `sdk-core`) resolves to the project
    // version instead of the "unknown" fallback. Without this the User-Agent emits
    // `dexpace-sdk/unknown`.
    tasks.withType<Jar>().configureEach {
        manifest {
            attributes(
                "Implementation-Title" to project.name,
                "Implementation-Version" to project.version,
            )
        }
    }
}

// Apply ktlint and detekt to every subproject via the root build. Both run with
// `ignoreFailures = false` — style violations and static-analysis findings break the
// build. Tune `config/detekt.yml` (or add narrow `@Suppress` annotations) when a rule
// needs adjustment rather than re-enabling the legacy report-only mode.
subprojects {
    apply(plugin = "org.jlleitschuh.gradle.ktlint")
    apply(plugin = "io.gitlab.arturbosch.detekt")

    configure<org.jlleitschuh.gradle.ktlint.KtlintExtension> {
        ignoreFailures.set(false)
    }

    detekt {
        config.setFrom("$rootDir/config/detekt.yml")
        buildUponDefaultConfig = true
        ignoreFailures = false
    }
}
