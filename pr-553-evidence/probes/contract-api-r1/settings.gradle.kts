pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
rootProject.name = "contract-api-probe"
include("core", "coroutines", "reactor", "netty", "javause", "kuse", "bench")
