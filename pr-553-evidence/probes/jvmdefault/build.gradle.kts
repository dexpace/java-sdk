import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
plugins { kotlin("jvm") version "2.4.0" }
repositories { mavenCentral() }
kotlin { explicitApi() }
val mode = (findProperty("jvmDefaultMode") as String?)
tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_1_8)
        allWarningsAsErrors.set(true)
        if (mode != null) jvmDefault.set(JvmDefaultMode.valueOf(mode))
    }
}
java { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
tasks.register("printJvmDefault") { doLast { println("jvmDefault=" + tasks.named<KotlinCompile>("compileKotlin").get().compilerOptions.jvmDefault.orNull) } }
