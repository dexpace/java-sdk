/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

plugins {
    kotlin("jvm")
    `java-library`
    id("org.jetbrains.kotlinx.kover")
}

// Unpublished OpenTelemetry tracer bridge (SD-102): targets Java 8 (inherited from the root
// build) and omits `dexpace.published-module` until the BOM and OpenTelemetry support-matrix work
// lands (#213, #457). Both `sdk-core` and `opentelemetry-api` are declared `api` because
// `OpenTelemetryTracing.tracer(...)` exposes types from both on its signature.

dependencies {
    api(project(":sdk-core"))
    api(libs.opentelemetry.api)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.opentelemetry.sdk.testing)
    testImplementation(testFixtures(project(":sdk-core")))
    testImplementation(project(":sdk-io-okio3"))
    testImplementation(project(":sdk-transport-okhttp"))
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.okhttp.mockwebserver.junit5)
    testImplementation(libs.slf4j.api)
    testRuntimeOnly(libs.slf4j.nop)
}

tasks.test {
    useJUnitPlatform()
}
