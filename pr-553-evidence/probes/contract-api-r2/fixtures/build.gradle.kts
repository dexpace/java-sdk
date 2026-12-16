plugins { kotlin("jvm") }
kotlin { explicitApi = org.jetbrains.kotlin.gradle.dsl.ExplicitApiMode.Disabled }
dependencies { api(project(":core")) }
