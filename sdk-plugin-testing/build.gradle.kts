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
    api(libs.junit.jupiter)
    api(libs.junit.platform.launcher)
    api(libs.okhttp.mockwebserver)

    testImplementation(kotlin("test"))
    testImplementation(project(":sdk-io-okio3"))
    // A transport that works, for the known-bad one of HttpTransportContractSelfTest to break.
    testImplementation(project(":sdk-transport-okhttp"))
    testImplementation(libs.junit.platform.testkit)
    testRuntimeOnly(libs.slf4j.nop)
}

tasks.withType<Test>().configureEach {
    val mainResourcesDir = sourceSets.main.get().output.resourcesDir
    if (mainResourcesDir != null) {
        systemProperty("sdk.plugin.testing.mainResourcesDir", mainResourcesDir.absolutePath)
    }
}

tasks.test {
    useJUnitPlatform {
        excludeTags("known-bad")
    }
}

tasks.named<Test>("testOnJdk21") {
    description = "Runs the plugin contract and self-tests on JDK 21 with pinned-thread tracing."
    jvmArgs(
        "-Djdk.tracePinnedThreads=full",
        "-Djdk.virtualThreadScheduler.parallelism=1",
        "-Djdk.virtualThreadScheduler.maxPoolSize=1",
    )
    useJUnitPlatform {
        excludeTags("known-bad")
    }
}
