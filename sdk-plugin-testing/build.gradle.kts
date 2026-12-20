/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    `java-library`
    id("org.jetbrains.kotlinx.kover")
    // Registers `testOnJdk21` and runs it in `check` (build-logic/src/main/kotlin/dexpace.jdk21-tests.gradle.kts).
    id("dexpace.jdk21-tests")
}

// Unpublished conformance kit (SD-76, SD-77): targets Java 8 (inherited from the root build)
// so every module's test suite — including Java 8 modules — can depend on it.

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        optIn.add("org.dexpace.sdk.core.InternalDexpaceApi")
    }
}

dependencies {
    api(project(":sdk-core"))
    api(testFixtures(project(":sdk-core")))
    api(libs.junit.jupiter)
    api(libs.okhttp.mockwebserver)

    implementation(libs.junit.platform.launcher)

    testImplementation(kotlin("test"))
    testImplementation(project(":sdk-io-okio3"))
    testImplementation(libs.junit.platform.testkit)
    testRuntimeOnly(libs.slf4j.nop)
}

tasks.test {
    useJUnitPlatform {
        excludeTags("known-bad")
    }
}

tasks.named<Test>("testOnJdk21") {
    description = "Runs the plugin contract and self-tests on JDK 21 with pinned-thread tracing."
    // Ten carriers, more than the eight concurrent calls (VIRTUAL_THREAD_CALLS) through the
    // known-bad pinning sample can pin: each pins one, sleeping in its monitor or blocked entering
    // it. With one carrier, a virtual thread that parked holding System.out's lock could not be
    // remounted while the sample's pinned thread waited for that lock to print its trace, and the
    // suite hung. The trace is printed whenever a pinned thread parks, however many carriers run.
    jvmArgs(
        "-Djdk.tracePinnedThreads=full",
        "-Djdk.virtualThreadScheduler.parallelism=10",
        "-Djdk.virtualThreadScheduler.maxPoolSize=10",
    )
    useJUnitPlatform {
        excludeTags("known-bad")
    }
}
