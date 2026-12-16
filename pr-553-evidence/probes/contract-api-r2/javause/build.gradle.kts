plugins { java }
dependencies {
    implementation(project(":core")); implementation(project(":reactor")); implementation(project(":netty"))
    implementation(project(":coroutines")); implementation(project(":otel")); implementation(project(":kit"))
}
