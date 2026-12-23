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

// Java 8 bytecode is inherited from the root build script — this transport ships to JDK 8
// consumers just like `sdk-core` does. OkHttp 5.x itself supports JDK 8+ at runtime.
//
// The Okio dependency that OkHttp drags in transitively is referenced only inside the
// request-body adapters: `SdkRequestBodyAdapter` bridges a generic body through
// `okio.BufferedSink.outputStream()` + `IoProvider.sink(OutputStream)`, while
// `FileRequestBodyAdapter` uses okio's `FileSystem`/`FileHandle` for a zero-copy file
// upload. Adapter code elsewhere in the module stays clear of okio types.

dependencies {
    implementation(project(":sdk-core"))
    implementation(libs.okhttp)

    testImplementation(kotlin("test"))
    // `withProvider { ... }` and the other scoped test seams.
    testImplementation(testFixtures(project(":sdk-core")))
    testImplementation(project(":sdk-plugin-testing"))
    testImplementation(project(":sdk-io-okio3"))
    testImplementation(libs.okhttp.mockwebserver.junit5)
    testImplementation(libs.okhttp.tls)
    testImplementation(libs.slf4j.api)
    testRuntimeOnly(libs.slf4j.nop)
}

tasks.test {
    useJUnitPlatform()
    // TunnelGatedProxyAuthenticatorTest compares the text of these two sources. An edit to a
    // comment, the KDoc's code block included, can leave every class file as it was, so without
    // them as inputs the task counts as up to date, or comes from the build cache, and skips that
    // comparison.
    inputs
        .files(
            "src/main/kotlin/org/dexpace/sdk/transport/okhttp/OkHttpTransport.kt",
            "src/test/kotlin/org/dexpace/sdk/transport/okhttp/internal/DocumentedProxyAuthenticator.kt",
        ).withPropertyName("documentedProxyAuthenticatorSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}

// Detekt runs normally on this module. It uses the JDK-8 toolchain, so it is unaffected by
// the detekt 1.23.x `JavaVersion.parse` crash on non-8 toolchains (JDK 25+) that forces the
// gate off on `sdk-transport-jdkhttp` (11) and `sdk-shrink-test` (11) — see those modules'
// build scripts and https://github.com/detekt/detekt/issues/8714. Keep this module in the
// gate; tune `config/detekt.yml` or add a narrow `@Suppress` for any genuine finding.
