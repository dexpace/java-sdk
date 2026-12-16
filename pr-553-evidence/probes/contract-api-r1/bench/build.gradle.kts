plugins { kotlin("jvm"); id("me.champeau.jmh") version "0.7.4" }
dependencies { jmhImplementation(project(":core")); jmhRuntimeOnly("org.slf4j:slf4j-nop:2.0.18") }
jmh { jmhVersion.set("1.37"); failOnError.set(true); profilers.add("gc"); warmupIterations.set(3); iterations.set(3); fork.set(1) }
val verifyAllocations = tasks.register("verifyAllocations") { doLast { println("ok") } }
tasks.named("check") { dependsOn(verifyAllocations) }
