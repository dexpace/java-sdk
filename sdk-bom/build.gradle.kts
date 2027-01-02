/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

plugins {
    `java-platform`
    id("dexpace.published-module")
}

// Constrain every published library module dynamically by detecting the `dexpace.published-module`
// convention plugin rather than maintaining a hand-kept list. `evaluationDependsOn` ensures every
// sibling subproject has applied its plugins before inspection, because `sdk-bom` sorts
// alphabetically ahead of `sdk-core` and other published modules.
val publishedLibraryProjects =
    rootProject.subprojects
        .filter { it != project }
        .sortedBy { it.path }
        .onEach { evaluationDependsOn(it.path) }
        .filter { it.plugins.hasPlugin("dexpace.published-module") }

dependencies {
    constraints {
        for (module in publishedLibraryProjects) {
            api(module)
        }
    }
}
