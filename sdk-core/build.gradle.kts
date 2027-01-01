/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    `java-library`
    id("org.jetbrains.kotlinx.kover")
    // Publishing, signing, POM metadata, and coordinates come from this convention plugin
    // (build-logic/src/main/kotlin/dexpace.published-module.gradle.kts).
    id("dexpace.published-module")
    // Registers `testOnJdk21` and runs it in `check` (build-logic/src/main/kotlin/dexpace.jdk21-tests.gradle.kts).
    id("dexpace.jdk21-tests")
}

// repositories and shared compileOnly/implementation deps come from the root build.gradle.kts.

// Separate test-only source set standing in for a library built in Kotlin's pre-2.2 default mode,
// which leaves an interface's own defaults abstract in bytecode (`LegacyAsyncTransport`).
val legacyFixtures by sourceSets.creating {
    compileClasspath += sourceSets.main.get().output + sourceSets.main.get().compileClasspath
    runtimeClasspath += sourceSets.main.get().output + sourceSets.main.get().runtimeClasspath
}

// Isolated configuration resolving slf4j-api 1.7.36 for the slf4j17Test compatibility guard (CD-2, M49).
val slf4j17Runtime: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        optIn.add("org.dexpace.sdk.core.InternalDexpaceApi")
    }
}

dependencies {
    api(libs.slf4j.api)

    slf4j17Runtime(libs.slf4j.api.legacy)

    testImplementation(kotlin("test"))
    testImplementation(legacyFixtures.output)
    testImplementation(project(":sdk-plugin-testing"))

    testRuntimeOnly(libs.slf4j.nop)

    // Test-only oracle for `UrlCorpusTest` comparing SDK URL parsing/redaction against OkHttp's
    // `HttpUrl`, plus wire-level security tests against MockWebServer through `OkHttpTransport`
    // (§10.5). Never enters main or published dependencies.
    testImplementation(libs.okhttp)
    testImplementation(project(":sdk-transport-okhttp"))
    testImplementation(libs.okhttp.mockwebserver.junit5)
    testImplementation(libs.okhttp.tls)

    // Model-checking concurrency verifier for `CallStateInterleavingTest` (design §10.9).
    testImplementation(libs.lincheck)
}

// The tests implement the SDK's interfaces as a caller does, so they are compiled as a caller compiles:
// in Kotlin's default mode, which adds bridges for inherited interface defaults that the root script's
// NO_COMPATIBILITY leaves out (TRANSPORT-34).
tasks.named<KotlinCompile>("compileTestKotlin") {
    compilerOptions {
        jvmDefault.set(JvmDefaultMode.ENABLE)
    }
}

tasks.named<KotlinCompile>("compileLegacyFixturesKotlin") {
    compilerOptions {
        jvmDefault.set(JvmDefaultMode.DISABLE)
    }
}

tasks.test {
    useJUnitPlatform {
        excludeTags("slf4j17", "lincheck")
    }
    filter {
        excludeTestsMatching("org.dexpace.sdk.core.http.pipeline.CallStateInterleavingTest")
    }
}

tasks.named<Test>("testOnJdk21") {
    description = "Runs engine, wait, propagation, URL and secret-check suites on JDK 21 with a single VT carrier."
    jvmArgs(
        "-Djdk.virtualThreadScheduler.parallelism=1",
        "-Djdk.virtualThreadScheduler.maxPoolSize=1",
    )
    useJUnitPlatform {
        excludeTags("slf4j17", "lincheck")
    }
    filter {
        includeTestsMatching("org.dexpace.sdk.core.auth.BearerSharedFetchTest")
        includeTestsMatching("org.dexpace.sdk.core.client.WaitsTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.AbortHandleTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.AttemptBoundTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.CompleteAsyncAbortTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.DispatchTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.EngineTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.ForkDeadlineTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.ForkTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.MinimalStageTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.OriginAuthorityTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.OriginTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.PoisoningTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.QueuedDeadlineTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.OutboundSecretFilterTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.SegmentFailureTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.SidePipelineTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.plugins.DecompressionTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.plugins.RateLimitTest")
        includeTestsMatching("org.dexpace.sdk.core.instrumentation.PropagationTest")
        includeTestsMatching("org.dexpace.sdk.core.instrumentation.UrlCorpusTest")
        includeTestsMatching("org.dexpace.sdk.core.instrumentation.UrlRedactorTest")
    }
}

val interleavingTest =
    tasks.register<Test>("interleavingTest") {
        description = "Runs Lincheck model-checking interleaving tests on JDK 8 without Kover instrumentation."
        group = "verification"
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        javaLauncher.set(
            javaToolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(8))
            },
        )
        useJUnitPlatform()
        filter {
            includeTestsMatching("org.dexpace.sdk.core.http.pipeline.CallStateInterleavingTest")
            includeTestsMatching("org.dexpace.sdk.core.http.pipeline.plugins.PermitClockTest")
        }
    }

val slf4j17Test =
    tasks.register<Test>("slf4j17Test") {
        description = "Verifies ClientLogger rejects SLF4J 1.7 with an actionable IllegalStateException (CD-2, M49)."
        group = "verification"
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath =
            sourceSets.test.get().runtimeClasspath.filter { file ->
                !file.name.startsWith("slf4j-")
            } + slf4j17Runtime
        useJUnitPlatform {
            includeTags("slf4j17")
        }
        filter {
            includeTestsMatching("org.dexpace.sdk.core.instrumentation.ClientLoggerTest")
        }
    }

kover {
    currentProject {
        instrumentation {
            // Lincheck cannot instrument classes under Kover's agent (design §10.9).
            disabledForTestTasks.add("interleavingTest")
        }
    }
}

tasks.named("check") {
    dependsOn(interleavingTest, slf4j17Test)
}
