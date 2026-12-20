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

val testOnJdk21 =
    tasks.register<Test>("testOnJdk21") {
        description = "Runs the plugin contract and self-tests on JDK 21 with pinned-thread tracing."
        group = "verification"
        testClassesDirs = sourceSets.test.get().output.classesDirs
        classpath = sourceSets.test.get().runtimeClasspath
        javaLauncher.set(
            javaToolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(21))
            },
        )
        jvmArgs(
            "-Djdk.tracePinnedThreads=full",
            "-Djdk.virtualThreadScheduler.parallelism=1",
            "-Djdk.virtualThreadScheduler.maxPoolSize=1",
        )
        useJUnitPlatform {
            excludeTags("known-bad")
        }
    }

tasks.named("check") {
    dependsOn(testOnJdk21)
}
