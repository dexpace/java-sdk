/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    id("org.jetbrains.kotlinx.kover")
    // Publishing, signing, POM metadata, and coordinates come from this convention plugin
    // (build-logic/src/main/kotlin/dexpace.published-module.gradle.kts).
    id("dexpace.published-module")
    // Registers `testOnJdk21` and runs it in `check` (build-logic/src/main/kotlin/dexpace.jdk21-tests.gradle.kts).
    id("dexpace.jdk21-tests")
}

// Java 8 bytecode is inherited from the root build script — the module ships to JDK 8 consumers
// just like `sdk-core` does.

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        optIn.add("org.dexpace.sdk.core.InternalDexpaceApi")
    }
}

dependencies {
    implementation(project(":sdk-core"))
    implementation(libs.kotlinx.coroutines.core)

    testImplementation(kotlin("test"))
    testImplementation(project(":sdk-plugin-testing"))
    testImplementation(project(":sdk-io-okio3"))
    testImplementation(project(":sdk-transport-okhttp"))
    testImplementation(libs.kotlinx.coroutines.jdk8)
    testImplementation(libs.kotlinx.coroutines.test)
    // slf4j-api is testImplementation (not testRuntimeOnly) so MDC tests can reference
    // org.slf4j.MDC and org.slf4j.helpers.BasicMDCAdapter at compile time. slf4j-nop is
    // the runtime binding; MDC functionality in tests is provided via the reflection-
    // installed BasicMDCAdapter.
    testImplementation(libs.slf4j.api)
    testRuntimeOnly(libs.slf4j.nop)
}

tasks.test {
    useJUnitPlatform()
}

tasks.named<Test>("testOnJdk21") {
    description = "Runs the coroutines adapter and plugin contract suites on JDK 21 with pinned-thread tracing."
    jvmArgs(
        "-Djdk.tracePinnedThreads=full",
        "-Djdk.virtualThreadScheduler.parallelism=1",
        "-Djdk.virtualThreadScheduler.maxPoolSize=1",
    )
    useJUnitPlatform()
}
