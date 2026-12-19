/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

import me.champeau.jmh.JMHTask

plugins {
    kotlin("jvm")
    alias(libs.plugins.jmh)
}

// Unpublished benchmark module: excluded from the root kover aggregate and binary-compatibility
// validation (see root build.gradle.kts). ktlint checks the `jmh` source set; detekt only inspects
// `src/{main,test}` so `:sdk-benchmarks:detekt` reports NO-SOURCE by design.
dependencies {
    jmhImplementation(project(":sdk-core"))
    jmhRuntimeOnly(libs.slf4j.nop)
}

jmh {
    jmhVersion.set(libs.versions.jmh.get())
    failOnError.set(true)
    profilers.add("gc")
    resultFormat.set("JSON")
    fork.set(1)
    warmupIterations.set(1)
    warmup.set("200ms")
    iterations.set(2)
    timeOnIteration.set("200ms")
    jvmArgsAppend.addAll(listOf("-XX:-DoEscapeAnalysis", "-XX:-OptimizeStringConcat"))
}

tasks.named<JMHTask>("jmh") {
    javaLauncher.set(
        javaToolchains.launcherFor {
            languageVersion.set(JavaLanguageVersion.of(21))
        },
    )
}
