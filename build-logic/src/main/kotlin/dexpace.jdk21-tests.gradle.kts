/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

// Convention plugin for a module whose tests also run on a JDK 21 toolchain, whatever bytecode
// level the module targets. It registers `testOnJdk21` over the module's `test` source set, on a
// JDK 21 launcher, and makes `check` run it. The module configures the rest on the task itself:
// its description, test filter or tags, and JVM arguments.
//
// A module opts in with `plugins { id("dexpace.jdk21-tests") }` and then
// `tasks.named<Test>("testOnJdk21") { ... }`.

plugins {
    java
}

val testOnJdk21 =
    tasks.register<Test>("testOnJdk21") {
        group = "verification"
        testClassesDirs = sourceSets["test"].output.classesDirs
        classpath = sourceSets["test"].runtimeClasspath
        javaLauncher.set(
            javaToolchains.launcherFor {
                languageVersion.set(JavaLanguageVersion.of(21))
            },
        )
    }

tasks.named("check") {
    dependsOn(testOnJdk21)
}
