plugins { kotlin("jvm") }
dependencies {
    api(files("../lib/sdk-core-r2.jar"))
    compileOnly("org.slf4j:slf4j-api:2.0.18")
}
