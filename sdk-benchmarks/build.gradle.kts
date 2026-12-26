/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

import groovy.json.JsonSlurper
import me.champeau.jmh.JMHTask
import java.util.Locale
import java.util.Properties

plugins {
    kotlin("jvm")
    alias(libs.plugins.jmh)
}

// Unpublished benchmark module: excluded from the root kover aggregate and binary-compatibility
// validation (see root build.gradle.kts). ktlint checks the `jmh` source set; detekt only inspects
// `src/{main,test}` so `:sdk-benchmarks:detekt` reports NO-SOURCE by design.
dependencies {
    jmhImplementation(project(":sdk-core"))
    jmhImplementation(libs.slf4j.api)
}

val gateJdkMajor = 21
val requiredGateJvmFlags = listOf("-XX:-DoEscapeAnalysis", "-XX:-OptimizeStringConcat")

// How far a scenario may exceed its `sameRun:` reference: over the profiler's noise of a few bytes
// per call, and half the smallest object (16 B), so one extra object per call still fails (NFR-18).
val sameRunToleranceBytes = 8.0

jmh {
    jmhVersion.set(libs.versions.jmh.get())
    failOnError.set(true)
    profilers.add("gc")
    resultFormat.set("JSON")
    fork.set(1)
    jvmArgsAppend.addAll(requiredGateJvmFlags)
}

val gateLauncher =
    javaToolchains.launcherFor {
        languageVersion.set(JavaLanguageVersion.of(gateJdkMajor))
    }

tasks.named<JMHTask>("jmh") {
    javaLauncher.set(gateLauncher)
}

val verifyAllocations =
    tasks.register("verifyAllocations") {
        group = "verification"
        description = "Verifies per-call allocation measurements from JMH against allocation-baseline.properties."
        dependsOn(tasks.named("jmh"))

        val resultsFile = layout.buildDirectory.file("results/jmh/results.json")
        val baselineFile = layout.projectDirectory.file("allocation-baseline.properties")
        val expectedJdkMajor = gateJdkMajor
        val expectedFlags = requiredGateJvmFlags
        val pairToleranceBytes = sameRunToleranceBytes

        doLast {
            val jsonFile = resultsFile.get().asFile
            if (!jsonFile.isFile) {
                throw GradleException("JMH results file not found: ${jsonFile.absolutePath}")
            }
            val propsFile = baselineFile.asFile
            if (!propsFile.isFile) {
                throw GradleException("Allocation baseline file not found: ${propsFile.absolutePath}")
            }

            val props = Properties()
            propsFile.inputStream().use { props.load(it) }

            val marginBytes =
                props.getProperty("margin.bytes")?.trim()?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
                    ?: throw GradleException("Missing or invalid 'margin.bytes' in ${propsFile.name}")

            val gateRulesByScenario = linkedMapOf<String, List<String>>()
            val baselinesByScenario = linkedMapOf<String, Double>()
            for (rawKey in props.stringPropertyNames().sorted()) {
                when {
                    rawKey == "margin.bytes" -> Unit
                    rawKey.startsWith("scenario.") && rawKey.endsWith(".gate") -> {
                        val id = rawKey.removePrefix("scenario.").removeSuffix(".gate")
                        if (id.isEmpty()) {
                            throw GradleException("Empty scenario id in key '$rawKey' of ${propsFile.name}")
                        }
                        val rules =
                            props.getProperty(rawKey)
                                .split(',')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                        if (rules.isEmpty()) {
                            throw GradleException("Empty gate rule for scenario '$id' in ${propsFile.name}")
                        }
                        gateRulesByScenario[id] = rules
                    }
                    rawKey.startsWith("scenario.") && rawKey.endsWith(".baseline") -> {
                        val id = rawKey.removePrefix("scenario.").removeSuffix(".baseline")
                        if (id.isEmpty()) {
                            throw GradleException("Empty scenario id in key '$rawKey' of ${propsFile.name}")
                        }
                        baselinesByScenario[id] =
                            props.getProperty(rawKey).trim().toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
                                ?: throw GradleException(
                                    "Invalid baseline value for scenario '$id' in ${propsFile.name}",
                                )
                    }
                    else -> throw GradleException("Unknown property key '$rawKey' in ${propsFile.name}")
                }
            }

            val orphanBaselines = baselinesByScenario.keys - gateRulesByScenario.keys
            if (orphanBaselines.isNotEmpty()) {
                throw GradleException(
                    "Orphan baseline entries without a matching '.gate' rule in ${propsFile.name}: " +
                        "${orphanBaselines.sorted()}",
                )
            }

            @Suppress("UNCHECKED_CAST")
            val rows = JsonSlurper().parse(jsonFile) as List<Map<String, Any?>>
            val breaches = mutableListOf<String>()
            val measured = linkedMapOf<String, Double>()

            for (row in rows) {
                val fullBenchmark =
                    row["benchmark"] as? String
                        ?: throw GradleException("Missing 'benchmark' field in JMH results row")
                val scenarioId = fullBenchmark.substringAfterLast('.')

                val jdkVersion = row["jdkVersion"] as? String ?: ""
                val actualMajor = jdkVersion.substringBefore('.').toIntOrNull()
                if (actualMajor != expectedJdkMajor) {
                    breaches +=
                        "Scenario '$scenarioId' ran on JDK major $actualMajor (jdkVersion='$jdkVersion'), " +
                        "expected JDK $expectedJdkMajor"
                }

                @Suppress("UNCHECKED_CAST")
                val jvmArgs = (row["jvmArgs"] as? List<Any?>)?.map { it.toString() }.orEmpty()
                for (flag in expectedFlags) {
                    if (flag !in jvmArgs) {
                        breaches += "Scenario '$scenarioId' jvmArgs missing required flag '$flag' (got: $jvmArgs)"
                    }
                }

                @Suppress("UNCHECKED_CAST")
                val secondary = row["secondaryMetrics"] as? Map<String, Any?>

                @Suppress("UNCHECKED_CAST")
                val allocMetric = secondary?.get("gc.alloc.rate.norm") as? Map<String, Any?>
                val scoreNumber = allocMetric?.get("score") as? Number
                if (scoreNumber == null) {
                    breaches += "Scenario '$scenarioId' missing secondaryMetrics['gc.alloc.rate.norm'].score"
                } else {
                    val scoreValue = scoreNumber.toDouble()
                    if (!scoreValue.isFinite() || scoreValue < 0.0) {
                        breaches += "Scenario '$scenarioId' reported non-finite or negative score: $scoreValue"
                    } else if (measured.put(scenarioId, scoreValue) != null) {
                        breaches += "Duplicate JMH result for scenario '$scenarioId'"
                    }
                }
            }

            val missingFromResults = gateRulesByScenario.keys - measured.keys
            val missingFromBaseline = measured.keys - gateRulesByScenario.keys
            if (missingFromResults.isNotEmpty()) {
                breaches += "Scenarios in ${propsFile.name} missing from JMH results: ${missingFromResults.sorted()}"
            }
            if (missingFromBaseline.isNotEmpty()) {
                breaches += "Scenarios in JMH results missing from ${propsFile.name}: ${missingFromBaseline.sorted()}"
            }

            logger.lifecycle("Allocation gate results (JDK $expectedJdkMajor, margin=$marginBytes B/op):")
            logger.lifecycle(
                String.format(
                    Locale.ROOT,
                    "%-22s %12s %12s %-28s %s",
                    "Scenario",
                    "Measured",
                    "Baseline",
                    "Gate",
                    "Status",
                ),
            )

            for ((scenarioId, rules) in gateRulesByScenario) {
                val actual = measured[scenarioId] ?: continue
                val baseline = baselinesByScenario[scenarioId]
                val baselineLabel = baseline?.let { String.format(Locale.ROOT, "%.2f", it) } ?: "-"
                val scenarioBreaches = mutableListOf<String>()

                for (rule in rules) {
                    when {
                        rule == "reference" -> Unit
                        rule == "baseline" -> {
                            if (baseline == null) {
                                scenarioBreaches += "missing scenario.$scenarioId.baseline"
                            } else {
                                val limit = baseline + marginBytes
                                if (actual > limit) {
                                    scenarioBreaches +=
                                        String.format(
                                            Locale.ROOT,
                                            "%.4f B/op > %.2f + %.2f (%.2f B/op)",
                                            actual,
                                            baseline,
                                            marginBytes,
                                            limit,
                                        )
                                }
                                // A baseline more than the margin above what the scenario allocates
                                // lets a planted 512 B allocation pass (NFR-18): re-record it.
                                val floor = baseline - marginBytes
                                if (actual < floor) {
                                    scenarioBreaches +=
                                        String.format(
                                            Locale.ROOT,
                                            "%.4f B/op < %.2f - %.2f (%.2f B/op): stale baseline, re-record it",
                                            actual,
                                            baseline,
                                            marginBytes,
                                            floor,
                                        )
                                }
                            }
                        }
                        rule.startsWith("max:") -> {
                            val maxVal =
                                rule.removePrefix("max:").toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0.0 }
                                    ?: throw GradleException("Invalid max rule '$rule' for scenario '$scenarioId'")
                            if (actual > maxVal) {
                                scenarioBreaches +=
                                    String.format(Locale.ROOT, "%.4f B/op > max %.2f B/op", actual, maxVal)
                            }
                        }
                        rule.startsWith("sameRun:") -> {
                            val refId = rule.removePrefix("sameRun:")
                            val refActual = measured[refId]
                            if (refActual == null) {
                                scenarioBreaches += "sameRun reference scenario '$refId' missing from results"
                            } else {
                                val limit = refActual + pairToleranceBytes
                                if (actual > limit) {
                                    scenarioBreaches +=
                                        String.format(
                                            Locale.ROOT,
                                            "%.4f B/op > %s (%.4f) + %.1f B/op (%.4f B/op)",
                                            actual,
                                            refId,
                                            refActual,
                                            pairToleranceBytes,
                                            limit,
                                        )
                                }
                            }
                        }
                        else -> throw GradleException("Unknown gate rule '$rule' for scenario '$scenarioId'")
                    }
                }

                val status = if (scenarioBreaches.isEmpty()) "PASS" else "FAIL (${scenarioBreaches.joinToString("; ")})"
                logger.lifecycle(
                    String.format(
                        Locale.ROOT,
                        "%-22s %12.4f %12s %-28s %s",
                        scenarioId,
                        actual,
                        baselineLabel,
                        rules.joinToString(","),
                        status,
                    ),
                )
                for (b in scenarioBreaches) {
                    breaches += "Scenario '$scenarioId': $b"
                }
            }

            if (breaches.isNotEmpty()) {
                throw GradleException(
                    "Allocation gate failed with ${breaches.size} violation(s):\n" +
                        breaches.joinToString(separator = "\n") { "  - $it" },
                )
            }
        }
    }

tasks.named("check") {
    dependsOn(verifyAllocations)
}

// Diagnostic class-histogram attribution task outside `check` (SD-9).
// Run as: ./gradlew :sdk-benchmarks:allocationHistogram -Pscenario=oneHook
// Heap defaults to 4g (overridable via -PhistogramXmx=<size>) so Epsilon GC (zero reclamation)
// survives a failing ~2.5 KB/call scenario such as a regressed `logHeaders` over 1,000,000 calls.
tasks.register<JavaExec>("allocationHistogram") {
    group = "verification"
    description = "Attributes per-call allocations by class using Epsilon GC and GC.class_histogram -all."
    javaLauncher.set(gateLauncher)
    classpath = sourceSets["jmh"].runtimeClasspath
    mainClass.set("org.dexpace.sdk.benchmarks.AllocationHistogramRunner")
    val histogramXmx = (findProperty("histogramXmx") as? String)?.takeIf { it.isNotBlank() } ?: "4g"
    jvmArgs(
        requiredGateJvmFlags +
            listOf(
                "-XX:+UnlockExperimentalVMOptions",
                "-XX:+UseEpsilonGC",
                "-Xmx$histogramXmx",
            ),
    )
    doFirst {
        val scenario =
            (findProperty("scenario") as? String)?.takeIf { it.isNotBlank() }
                ?: throw GradleException("Provide -Pscenario=<id>, e.g. -Pscenario=oneHook")
        args = listOf(scenario)
    }
}
