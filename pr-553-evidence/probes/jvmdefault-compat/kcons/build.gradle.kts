import org.jetbrains.kotlin.gradle.dsl.*
plugins { kotlin("jvm") }
dependencies { implementation(project(":lib")) }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_1_8); jvmDefault.set(JvmDefaultMode.valueOf(findProperty("consMode") as String)) } }
java { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
