import org.jetbrains.kotlin.gradle.dsl.*
plugins { kotlin("jvm") }
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_1_8); jvmDefault.set(JvmDefaultMode.valueOf(findProperty("libMode") as String)) } }
java { sourceCompatibility = JavaVersion.VERSION_1_8; targetCompatibility = JavaVersion.VERSION_1_8 }
