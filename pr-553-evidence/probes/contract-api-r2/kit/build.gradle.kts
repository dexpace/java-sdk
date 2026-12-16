plugins { kotlin("jvm") }
dependencies {
    api(project(":core"))
    api(project(":fixtures"))
    api("org.junit.jupiter:junit-jupiter:5.10.2")
    api("com.squareup.okhttp3:mockwebserver3:5.0.0")
}
