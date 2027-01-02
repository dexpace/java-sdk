/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

// Convention plugin wiring `verifyKotlinConventions` into every Kotlin JVM module's `check` task.
//
// - Every Kotlin module runs Rule 1 (`::addSuppressed` forbidden in `src/main` Kotlin sources).
// - Published Kotlin modules (those also applying `dexpace.published-module`) additionally run
//   Rule 2 (no non-synthetic `$org_dexpace_` bytecode methods and no unmarked top-level `internal`
//   functions or properties).

import org.dexpace.build.VerifyKotlinConventionsTask

val verifyKotlinConventions =
    tasks.register<VerifyKotlinConventionsTask>("verifyKotlinConventions") {
        group = "verification"
        description =
            "Verifies repository Kotlin conventions (no ::addSuppressed; @JvmSynthetic on published internals)."
        kotlinSources.from(
            fileTree("src/main/kotlin") {
                include("**/*.kt")
            },
        )
        checkInternalVisibility.set(false)
        projectPath.set(project.path)
        rootDirPath.set(project.rootDir.absolutePath)
        reportFile.set(layout.buildDirectory.file("reports/kotlin-conventions/verified.txt"))
    }

pluginManager.withPlugin("dexpace.published-module") {
    pluginManager.withPlugin("java") {
        val mainClassesDirs =
            project.extensions
                .getByType<SourceSetContainer>()
                .named("main")
                .map { it.output.classesDirs }
        verifyKotlinConventions.configure {
            checkInternalVisibility.set(true)
            compiledClassesDirs.from(mainClassesDirs)
            dependsOn(tasks.named("compileKotlin"))
        }
    }
}

pluginManager.withPlugin("base") {
    tasks.named("check") {
        dependsOn(verifyKotlinConventions)
    }
}
