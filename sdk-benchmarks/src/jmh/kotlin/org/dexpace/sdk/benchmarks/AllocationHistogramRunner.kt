/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.benchmarks

import java.lang.management.ManagementFactory
import java.util.Locale
import javax.management.ObjectName

/**
 * Attributes per-call allocations by allocating class for one benchmark scenario (SD-9).
 *
 * Intended to be invoked by `:sdk-benchmarks:allocationHistogram` on the JDK 21 gate launcher with
 * `-XX:-DoEscapeAnalysis -XX:-OptimizeStringConcat -XX:+UnlockExperimentalVMOptions -XX:+UseEpsilonGC`.
 * Because Epsilon GC collects nothing, the difference between two `GC.class_histogram -all`
 * snapshots bracketing [MEASURED_CALLS] invocations gives exact per-class objects and bytes per call.
 */
public object AllocationHistogramRunner {
    private const val WARMUP_CALLS: Int = 5_000
    private const val MEASURED_CALLS: Int = 1_000_000
    private const val GROUP_INSTANCES: Int = 1
    private const val GROUP_BYTES: Int = 2
    private const val GROUP_CLASS_NAME: Int = 3
    private const val MIN_PRINTED_BYTES_PER_CALL: Double = 0.01
    private val histogramLineRegex: Regex = Regex("""^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+).*$""")

    @Volatile
    private var sink: Any? = null

    /**
     * Runs the named benchmark scenario under Epsilon GC and prints per-class allocation deltas.
     */
    @JvmStatic
    public fun main(args: Array<String>) {
        val scenario =
            args.firstOrNull()?.takeIf { it.isNotBlank() }
                ?: error("Pass a scenario id via -Pscenario=<id>")
        val benchmark = PipelineAllocationBenchmark()
        benchmark.setUp()
        val call = selectScenario(benchmark, scenario)

        repeat(WARMUP_CALLS) {
            sink = call()
        }
        // Warm up the DiagnosticCommand MBean once before taking the measured snapshots.
        captureRawClassHistogram()

        val beforeRaw = captureRawClassHistogram()
        repeat(MEASURED_CALLS) {
            sink = call()
        }
        val afterRaw = captureRawClassHistogram()

        val before = parseClassHistogram(beforeRaw)
        val after = parseClassHistogram(afterRaw)

        val deltas =
            after.entries.mapNotNull { (className, afterCounts) ->
                // Exclude HotSpot's internal TLAB-padding filler arrays emitted when Epsilon GC
                // retires TLAB tails; they are JVM allocator padding, not application allocations.
                if (className.contains("jdk.internal.vm.Filler")) {
                    return@mapNotNull null
                }
                val beforeCounts = before[className]
                val deltaInstances = afterCounts.first - (beforeCounts?.first ?: 0L)
                val deltaBytes = afterCounts.second - (beforeCounts?.second ?: 0L)
                if (deltaBytes > 0L) Triple(className, deltaInstances, deltaBytes) else null
            }.sortedByDescending { it.third }

        var totalBytes = 0L
        println("Allocation histogram for scenario '$scenario' ($MEASURED_CALLS calls):")
        println(String.format(Locale.ROOT, "%12s  %12s  %s", "B/call", "obj/call", "class"))
        for ((className, deltaInstances, deltaBytes) in deltas) {
            totalBytes += deltaBytes
            val bytesPerCall = deltaBytes.toDouble() / MEASURED_CALLS
            val objsPerCall = deltaInstances.toDouble() / MEASURED_CALLS
            if (bytesPerCall >= MIN_PRINTED_BYTES_PER_CALL) {
                println(String.format(Locale.ROOT, "%12.3f  %12.3f  %s", bytesPerCall, objsPerCall, className))
            }
        }
        val totalPerCall = totalBytes.toDouble() / MEASURED_CALLS
        println(
            String.format(
                Locale.ROOT,
                "TOTAL: %.3f B/call (%d bytes over %d calls)",
                totalPerCall,
                totalBytes,
                MEASURED_CALLS,
            ),
        )
    }

    private fun selectScenario(
        benchmark: PipelineAllocationBenchmark,
        scenario: String,
    ): () -> Any =
        when (scenario) {
            "bare" -> benchmark::bare
            "empty" -> benchmark::empty
            "redirectRetry" -> benchmark::redirectRetry
            "standard" -> benchmark::standard
            "apiKey" -> benchmark::apiKey
            "logHeaders" -> {
                val state = PipelineAllocationBenchmark.EnabledLoggingState().apply { enable() }
                return { benchmark.logHeaders(state) }
            }
            "tracing" -> benchmark::tracing
            "tracingLogNone" -> benchmark::tracingLogNone
            "tracingLogHeaders" -> {
                val state = PipelineAllocationBenchmark.EnabledLoggingState().apply { enable() }
                return { benchmark.tracingLogHeaders(state) }
            }
            "logHeadersDisabled" -> {
                BenchmarkSlf4jProvider.enabled = false
                benchmark::logHeadersDisabled
            }
            "oneHook" -> benchmark::oneHook
            "timeout" -> benchmark::timeout
            "async" -> benchmark::async
            "transportDone" -> benchmark::transportDone
            "transportDoneMonitorIdle" -> benchmark::transportDoneMonitorIdle
            "monitorIdle" -> benchmark::monitorIdle
            "eventPath" -> benchmark::eventPath
            "eventPathMonitorIdle" -> benchmark::eventPathMonitorIdle
            else -> error("Unknown benchmark scenario '$scenario'")
        }

    private fun captureRawClassHistogram(): String {
        val mbeanServer = ManagementFactory.getPlatformMBeanServer()
        val diagnosticName = ObjectName("com.sun.management:type=DiagnosticCommand")
        return mbeanServer.invoke(
            diagnosticName,
            "gcClassHistogram",
            arrayOf<Any>(arrayOf("-all")),
            arrayOf(Array<String>::class.java.name),
        ) as String
    }

    private fun parseClassHistogram(raw: String): Map<String, Pair<Long, Long>> {
        val result = HashMap<String, Pair<Long, Long>>()
        for (line in raw.lineSequence()) {
            val match = histogramLineRegex.matchEntire(line) ?: continue
            val instances = match.groupValues[GROUP_INSTANCES].toLong()
            val bytes = match.groupValues[GROUP_BYTES].toLong()
            val className = match.groupValues[GROUP_CLASS_NAME]
            val prev = result[className]
            result[className] =
                if (prev == null) {
                    instances to bytes
                } else {
                    (prev.first + instances) to (prev.second + bytes)
                }
        }
        return result
    }
}
