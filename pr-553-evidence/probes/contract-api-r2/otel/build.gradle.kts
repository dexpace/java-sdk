plugins { kotlin("jvm") }
dependencies {
    api(project(":core"))
    api("io.opentelemetry:opentelemetry-api:1.69.0")
}
