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
    `java-test-fixtures`
    id("org.jetbrains.kotlinx.kover")
    // Publishing, signing, POM metadata, and coordinates come from this convention plugin
    // (build-logic/src/main/kotlin/dexpace.published-module.gradle.kts).
    id("dexpace.published-module")
    // Registers `testOnJdk21` and runs it in `check` (build-logic/src/main/kotlin/dexpace.jdk21-tests.gradle.kts).
    id("dexpace.jdk21-tests")
}

// repositories and shared compileOnly/implementation deps come from the root build.gradle.kts.

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        optIn.add("org.dexpace.sdk.core.InternalDexpaceApi")
    }
}

dependencies {
    testImplementation(kotlin("test"))
    testImplementation(testFixtures(project(":sdk-core")))

    // SLF4J is `compileOnly` for the main source set; test fixtures (RecordingSlf4jLogger) and tests
    // that reference SLF4J types (ClientLoggerTest) need it on their compile classpaths, and the
    // test runtime needs an implementation so LoggerFactory can resolve a binding. Keeping SLF4J
    // `compileOnly` on testFixtures keeps SLF4J API off the transitive test runtime classpath of
    // downstream modules that consume `testFixtures(project(":sdk-core"))` (while
    // `:sdk-core:noSlf4jTest` independently filters `slf4j-*` from its runtime classpath).
    testFixturesCompileOnly(libs.slf4j.api)
    testCompileOnly(libs.slf4j.api)
    testRuntimeOnly(libs.slf4j.nop)

    // Tests that need a real `IoProvider` (e.g. `StubResponse.Builder.body(String)`)
    // install `OkioIoProvider` from `:sdk-io-okio3`. The Okio adapter depends on
    // `:sdk-core`'s main classes only, so there is no cycle.
    testImplementation(project(":sdk-io-okio3"))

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

// The fixtures stand for a library built in Kotlin's default mode before 2.2, which leaves an interface's own
// defaults abstract in bytecode (`LegacyAsyncTransport`).
tasks.named<KotlinCompile>("compileTestFixturesKotlin") {
    compilerOptions {
        jvmDefault.set(JvmDefaultMode.DISABLE)
    }
}

tasks.test {
    useJUnitPlatform()
    filter {
        excludeTestsMatching("org.dexpace.sdk.core.http.pipeline.CallStateInterleavingTest")
        excludeTestsMatching("org.dexpace.sdk.core.instrumentation.NoSlf4jPropagationTest")
    }
}

tasks.named<Test>("testOnJdk21") {
    description = "Runs engine, wait, propagation, URL and secret-check suites on JDK 21 with a single VT carrier."
    jvmArgs(
        "-Djdk.virtualThreadScheduler.parallelism=1",
        "-Djdk.virtualThreadScheduler.maxPoolSize=1",
    )
    useJUnitPlatform()
    filter {
        includeTestsMatching("org.dexpace.sdk.core.auth.BearerSharedFetchTest")
        includeTestsMatching("org.dexpace.sdk.core.client.WaitsTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.AbortHandleTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.AttemptBoundTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.CompleteAsyncAbortTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.DispatchTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.EngineTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.ForkTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.MinimalStageTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.OriginAuthorityTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.OriginTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.PoisoningTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.QueuedDeadlineTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.OutboundSecretFilterTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.SegmentFailureTest")
        includeTestsMatching("org.dexpace.sdk.core.http.pipeline.SidePipelineTest")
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
        }
    }

val noSlf4jTest =
    tasks.register<Test>("noSlf4jTest") {
        description = "Runs context-propagation tests with SLF4J excluded from the runtime classpath (SD-48, ASYNC-11)."
        group = "verification"
        useJUnitPlatform()
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath =
            sourceSets.test.get().runtimeClasspath.filter { file ->
                !file.name.startsWith("slf4j-")
            }
        filter {
            includeTestsMatching("org.dexpace.sdk.core.instrumentation.NoSlf4jPropagationTest")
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
    dependsOn(interleavingTest, noSlf4jTest)
}
