/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    // Unpublished build-time verification module: compiles one isolated source set per published
    // module with that module as its sole declared dependency so any missing `api(...)` declaration
    // breaks the build (#273, NFR-21).
    kotlin("jvm")
}

// Targets JDK 11 because `sdk-transport-jdkhttp` emits Java 11 bytecode. Override all three
// toolchain knobs per CLAUDE.md ("Conventions").
kotlin {
    jvmToolchain(11)
}

java {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(11))
    }
}

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_11)
    }
}

// Detekt 1.23.x crashes parsing JDK 25+ system toolchain versions when a module targets a non-8
// toolchain (detekt/detekt#8714). Match sdk-transport-jdkhttp and sdk-shrink-test.
tasks.matching { it.name.startsWith("detekt") }.configureEach {
    enabled = false
}

val publishedModules =
    mapOf(
        "core" to ":sdk-core",
        "ioOkio3" to ":sdk-io-okio3",
        "serdeJackson" to ":sdk-serde-jackson",
        "transportOkhttp" to ":sdk-transport-okhttp",
        "transportJdkhttp" to ":sdk-transport-jdkhttp",
        "asyncCoroutines" to ":sdk-async-coroutines",
        "asyncReactor" to ":sdk-async-reactor",
        "asyncNetty" to ":sdk-async-netty",
        "pluginTesting" to ":sdk-plugin-testing",
    )

publishedModules.forEach { (sourceSetName, modulePath) ->
    val ss = sourceSets.create(sourceSetName)
    dependencies {
        add(ss.implementationConfigurationName, project(modulePath))
        add(ss.compileOnlyConfigurationName, libs.jetbrains.annotations)
    }
    tasks.named("check") {
        dependsOn(tasks.named(ss.classesTaskName))
    }
}
