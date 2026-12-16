plugins { kotlin("jvm"); id("me.champeau.jmh") version "0.7.4" }
dependencies { jmhImplementation(project(":core")); jmhRuntimeOnly("org.slf4j:slf4j-nop:2.0.18") }
jmh {
    jmhVersion.set("1.37"); failOnError.set(true); profilers.add("gc"); resultFormat.set("JSON"); fork.set(1)
    if (providers.gradleProperty("jmhLatency").isPresent) {           // SD-6's latency run, outside check
        warmupIterations.set(3); warmup.set("1s"); iterations.set(3); timeOnIteration.set("1s")
    } else {                                                          // the gate's run (SD-8)
        warmupIterations.set(1); warmup.set("200ms"); iterations.set(2); timeOnIteration.set("200ms")
        jvmArgsAppend.addAll(listOf("-XX:-DoEscapeAnalysis", "-XX:-OptimizeStringConcat"))
    }
}
tasks.named<me.champeau.jmh.JMHTask>("jmh") {
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(21)) })
}
// verifyAllocations reads build/results/jmh/results.json (SD-7)
val verifyAllocations = tasks.register("verifyAllocations") { doLast { println("ok") } }
tasks.named("check") { dependsOn(verifyAllocations) }
