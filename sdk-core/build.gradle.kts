/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    `java-test-fixtures`
    id("org.jetbrains.kotlinx.kover")
    // Publishing, signing, POM metadata, and coordinates come from this convention plugin
    // (build-logic/src/main/kotlin/dexpace.published-module.gradle.kts).
    id("dexpace.published-module")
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

    // SLF4J is `compileOnly` for the main source set; tests that reference SLF4J types
    // (FakeSlf4jLogger, ClientLoggerTest) need it on the compile classpath, and the
    // runtime needs an implementation so LoggerFactory can resolve a binding.
    testCompileOnly(libs.slf4j.api)
    testRuntimeOnly(libs.slf4j.nop)

    // Tests that need a real `IoProvider` (e.g. `MockResponse.Builder.body(String)`)
    // install `OkioIoProvider` from `:sdk-io-okio3`. The Okio adapter depends on
    // `:sdk-core`'s main classes only, so there is no cycle.
    testImplementation(project(":sdk-io-okio3"))

    // Test-only oracle for `UrlCorpusTest` comparing SDK URL parsing/redaction against OkHttp's
    // `HttpUrl`. Never enters main or published dependencies.
    testImplementation(libs.okhttp)
}

tasks.test {
    useJUnitPlatform()
}
