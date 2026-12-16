plugins { kotlin("jvm") }
dependencies {
    api(files("../lib/sdk-core-stripped.jar"))
    compileOnly("org.slf4j:slf4j-api:2.0.18")
}
