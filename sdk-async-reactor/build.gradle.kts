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
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        optIn.add("org.dexpace.sdk.core.InternalDexpaceApi")
    }
}

dependencies {
    implementation(project(":sdk-core"))
    // Reactor itself is Java 8 compatible and ships with `Mono.fromFuture(...)` / `Mono.toFuture()`
    // — no extra adapter library required to bridge `CompletableFuture` to `Mono`/`Flux`.
    implementation(libs.reactor.core)

    testImplementation(kotlin("test"))
    testImplementation(project(":sdk-plugin-testing"))
    testImplementation(project(":sdk-io-okio3"))
    testImplementation(project(":sdk-transport-okhttp"))
    testImplementation(libs.reactor.test)
    testImplementation(libs.slf4j.api)
    testRuntimeOnly(libs.slf4j.nop)
}

tasks.test {
    useJUnitPlatform()
}
