pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
rootProject.name = "contract-api-probe"
include("fixtures", "kit", "m11", "j8on11", "otel", "core", "coroutines", "reactor", "netty", "javause", "kuse", "bench")
