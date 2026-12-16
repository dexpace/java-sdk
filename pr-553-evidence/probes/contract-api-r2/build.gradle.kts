import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
plugins {
    kotlin("jvm") version "2.4.0" apply false
    id("org.jetbrains.kotlinx.binary-compatibility-validator") version "0.16.3"
}
apiValidation { ignoredProjects.addAll(listOf("javause", "kuse", "bench", "kit", "fixtures", "m11", "j8on11")); nonPublicMarkers.add("org.dexpace.sdk.core.InternalDexpaceApi") }
subprojects {
    repositories { mavenCentral() }
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension> {
            jvmToolchain(8)
            explicitApi = org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode.Strict
        }
        tasks.withType<KotlinCompile>().configureEach {
            compilerOptions {
                jvmTarget.set(JvmTarget.JVM_1_8)
                allWarningsAsErrors.set(true)
                jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)
            }
        }
    }
    plugins.withId("java") {
        extensions.configure<JavaPluginExtension> {
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = JavaVersion.VERSION_1_8
            toolchain { languageVersion.set(JavaLanguageVersion.of(8)) }
        }
        tasks.withType<JavaCompile>().configureEach { options.compilerArgs.addAll(listOf("-Xlint:all")) }
    }
}
