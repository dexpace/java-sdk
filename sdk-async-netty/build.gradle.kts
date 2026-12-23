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

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        optIn.add("org.dexpace.sdk.core.InternalDexpaceApi")
    }
}

dependencies {
    implementation(project(":sdk-core"))
    // `netty-common` carries `io.netty.util.concurrent.Future`/`Promise`/`EventExecutor` —
    // the smallest surface needed to bridge `CompletableFuture` ↔ Netty futures without
    // pulling in the transport layer (`netty-handler`, `netty-codec`, etc.).
    implementation(libs.netty.common)

    testImplementation(kotlin("test"))
    testImplementation(project(":sdk-plugin-testing"))
    testImplementation(project(":sdk-io-okio3"))
    testImplementation(project(":sdk-transport-okhttp"))
    testImplementation(libs.slf4j.api)
    testRuntimeOnly(libs.slf4j.nop)
}

tasks.test {
    useJUnitPlatform()
}

tasks.named<Test>("testOnJdk21") {
    description = "Runs the Netty adapter and plugin contract suites on JDK 21 with pinned-thread tracing."
    jvmArgs(
        "-Djdk.tracePinnedThreads=full",
        "-Djdk.virtualThreadScheduler.parallelism=1",
        "-Djdk.virtualThreadScheduler.maxPoolSize=1",
    )
    useJUnitPlatform()
}
