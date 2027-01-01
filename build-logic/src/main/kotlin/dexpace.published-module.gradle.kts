/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

// Convention plugin for every module that is published to Maven Central. It carries the
// `maven-publish` + `signing` setup, the shared POM metadata, the staging repository, and the
// CI-gated signing configuration across every published library module and the `sdk-bom` platform.
//
// A module opts in with `plugins { id("dexpace.published-module") }`. Kotlin JVM modules publish
// their `java` component as `library`, and `java-platform` modules (such as `sdk-bom`) publish
// their `javaPlatform` component as `bom`. The coordinates, POM, repository, and signing behaviour
// are shared across modules; `name`/`description` derive from `project.name`. A module that must
// NOT be published simply omits this plugin.

plugins {
    `maven-publish`
    signing
}

// Coordinates (`group`/`version`) are not set here. Gradle applies them from the repository-root
// `gradle.properties` to the root project and every subproject, so each consuming module already
// carries the shared `org.dexpace` coordinates and current version by the time this plugin runs —
// a coordinate bump is a one-line edit in that file.

fun configurePublication(
    publicationName: String,
    componentName: String,
) {
    publishing {
        publications {
            create<MavenPublication>(publicationName) {
                from(components[componentName])
                pom {
                    name.set(project.name)
                    description.set("Dexpace Java SDK — ${project.name}")
                    url.set("https://github.com/dexpace/java-sdk")
                    licenses {
                        license {
                            name.set("MIT License")
                            url.set("https://github.com/dexpace/java-sdk/blob/main/LICENSE")
                            distribution.set("repo")
                        }
                    }
                    developers {
                        developer {
                            id.set("dexpace")
                            name.set("Dexpace SDK Team")
                        }
                    }
                    scm {
                        connection.set("scm:git:https://github.com/dexpace/java-sdk.git")
                        developerConnection.set("scm:git:ssh://github.com/dexpace/java-sdk.git")
                        url.set("https://github.com/dexpace/java-sdk")
                    }
                }
            }
        }
        repositories {
            // Local staging repository uploaded by CI as a single Central Portal bundle.
            maven {
                name = "local"
                url = uri(rootProject.layout.buildDirectory.dir("staging-repo"))
            }
        }
    }

    signing {
        isRequired = (System.getenv("CI") == "true")
        val signingKey = project.findProperty("signing.key") as String? ?: System.getenv("SIGNING_KEY")
        val signingPassword =
            project.findProperty("signing.password") as String? ?: System.getenv("SIGNING_PASSWORD")
        if (!signingKey.isNullOrBlank() && !signingPassword.isNullOrBlank()) {
            useInMemoryPgpKeys(signingKey, signingPassword)
        }
        sign(publishing.publications[publicationName])
    }
}

// Guard publication setup on the component-producing plugin so a module without either fails cleanly
// rather than with an opaque missing-component error.
pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
    configurePublication(publicationName = "library", componentName = "java")
}

pluginManager.withPlugin("java-platform") {
    configurePublication(publicationName = "bom", componentName = "javaPlatform")
}
