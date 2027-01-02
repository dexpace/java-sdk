/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.config.Configuration
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.slf4j.event.Level
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import java.util.function.Function
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * Shared helpers for the leak-detector tests. Detection is driven by the real process-wide reaper
 * thread. The only non-determinism is when the garbage collector reclaims a dropped resource, so
 * every wait is a bounded loop that applies allocation pressure (which triggers a young collection,
 * enough for most of the short-lived resources these tests drop) and re-checks a condition. A resource
 * that a collection moved to the old generation while its test still held it outlives every young one, so
 * a wait that goes on also asks for a full collection. A wait never relies on a single poll or a fixed
 * sleep, and it fails with a message instead of hanging when the deadline passes.
 *
 * The tests are hermetic with respect to the process: none of them reads the shared registry's
 * total live count, which other test classes change whenever detection happens to be enabled in the
 * test JVM (for example by an exported `DEXPACE_LEAK_DETECTION`). Each test registers under its own
 * [LeakDetector.Settings] and counts only what it registered, via [LeakDetector.liveCount]; a test
 * that needs to know whether one resource was tracked asks that resource, via [trackerOf].
 */
internal object LeakTesting {
    private const val TIMEOUT_SECONDS = 30L
    private const val POLL_MILLIS = 10L
    private const val FULL_COLLECTION_INTERVAL_SECONDS = 1L
    private const val PRESSURE_CHUNK_BYTES = 64 * 1024
    private const val PRESSURE_CHUNKS_PER_ROUND = 256
    private const val SETTLE_ROUNDS = 5

    // Volatile so the JIT cannot elide the pressure allocations as dead stores.
    @Volatile
    private var sink: ByteArray? = null

    // Volatile so the JIT cannot elide the keep-alive store, and with it the reachability it implies.
    @Volatile
    private var fence: Any? = null

    /**
     * Keeps [values] strongly reachable up to this call: a reachability fence that also works on
     * Java 8, where `Reference.reachabilityFence` is unavailable. A test calls it after its last
     * assertion so a tracked resource cannot be collected, and reported, mid-test.
     */
    fun keepAlive(vararg values: Any?) {
        fence = values
        fence = null
    }

    /** Settings that record every report into the returned fake logger. */
    fun recordingSettings(captureStack: Boolean = false): Pair<RecordingSlf4jLogger, LeakDetector.Settings> {
        val fake = RecordingSlf4jLogger("leak-test")
        return fake to LeakDetector.Settings(captureStack, ClientLogger.forTesting(fake))
    }

    /** Runs [block] with [settings] installed as the process-wide detector settings, then restores them. */
    fun <T> withLeakDetection(
        settings: LeakDetector.Settings?,
        block: () -> T,
    ): T {
        val previous = LeakDetector.swapSettings(settings)
        try {
            return block()
        } finally {
            LeakDetector.swapSettings(previous)
        }
    }

    /**
     * Sets each system property in [entries] (clearing when `null`), runs [block], and restores
     * the previous values in `finally`. The detector is initialised first so its one-time
     * resolution never observes temporary test properties.
     */
    fun <T> withLeakSystemProperties(
        vararg entries: Pair<String, String?>,
        block: () -> T,
    ): T {
        // Any access to the object runs its class initialiser, and with it the one-time resolution.
        LeakDetector.reaperThread()
        val saved = entries.associate { (k, _) -> k to System.getProperty(k) }
        try {
            for ((k, v) in entries) {
                if (v == null) {
                    System.clearProperty(k)
                } else {
                    System.setProperty(k, v)
                }
            }
            return block()
        } finally {
            for ((k, v) in saved) {
                if (v == null) {
                    System.clearProperty(k)
                } else {
                    System.setProperty(k, v)
                }
            }
        }
    }

    /**
     * A [Configuration] holding only [overrides], with environment and system-property seams that
     * find nothing, so a lookup never reads the real process environment (CFG-11).
     */
    fun hermeticConfig(vararg overrides: Pair<String, String>): Configuration {
        val builder =
            Configuration.builder()
                .environmentSource(Function { null })
                .propertySource(Function { null })
        for ((name, value) in overrides) {
            builder.put(name, value)
        }
        return builder.build()
    }

    /**
     * The leak tracker [resource] holds (a `ResponseBody.create` body or an `EventStream`), or `null`
     * when it is not tracked. The field is found by type, not name, and must exist exactly once, so
     * a refactor fails this probe loudly instead of turning an "untracked" assertion into a free pass.
     */
    fun trackerOf(resource: Any): LeakDetector.Tracker? {
        val field = resource.javaClass.declaredFields.single { it.type == LeakDetector.Tracker::class.java }
        field.isAccessible = true
        return field.get(resource) as LeakDetector.Tracker?
    }

    /** The `resource.leak` WARN events recorded by [fake]. */
    fun leakWarnings(fake: RecordingSlf4jLogger): List<RecordingSlf4jLogger.LogRecord> =
        fake.records.filter { record ->
            record.level == Level.WARN &&
                record.keyValues.any { it.key == "event" && it.value == LeakDetector.LEAK_EVENT }
        }

    /** The `resource` field of a leak report. */
    fun resourceOf(record: RecordingSlf4jLogger.LogRecord): Any? =
        record.keyValues.single { it.key == "resource" }.value

    /**
     * Asserts that nothing but an unclosed control resource reports a leak to [fake] once every
     * [sentinels] referent has been collected. Waits for those collections, then drops the control
     * through [dropUnclosedControl], which must register it under [settings] and return a weak
     * reference to it. The control proves reports were flowing while the sentinels were collected,
     * so the absence of any other report is meaningful rather than a missed GC.
     *
     * The wait ends only once the control is collected, the reaper has dequeued every tracker
     * registered under [settings], and a report matching [isControlReport] has arrived. A closed
     * resource that was wrongly left registered stays in that live count until the reaper reports
     * it, so it cannot slip in after the assertion. The reaper removes a tracker just before
     * logging its report, so a final [settle] lets such a report land before the count is checked.
     */
    fun assertOnlyControlReported(
        fake: RecordingSlf4jLogger,
        settings: LeakDetector.Settings,
        sentinels: List<WeakReference<*>>,
        isControlReport: (RecordingSlf4jLogger.LogRecord) -> Boolean = { true },
        dropUnclosedControl: () -> WeakReference<*>,
    ) {
        awaitUntil("the closed resources to be collected") { sentinels.all { it.get() == null } }
        val control = dropUnclosedControl()
        awaitUntil("the control leak report") {
            control.get() == null &&
                LeakDetector.liveCount(settings) == 0 &&
                leakWarnings(fake).any(isControlReport)
        }
        settle()
        assertEquals(1, leakWarnings(fake).size, "only the unclosed control may be reported")
        assertEquals(0, LeakDetector.liveCount(settings), "nothing registered under these settings may remain")
    }

    /**
     * Runs a few more pressure rounds after a wait has succeeded, so a report whose tracker the
     * reaper already removed from the live set, but has not yet logged, lands before a test asserts
     * the exact number of reports.
     */
    fun settle() {
        repeat(SETTLE_ROUNDS) {
            allocatePressure()
            Thread.sleep(POLL_MILLIS)
        }
    }

    /**
     * Applies allocation pressure, and every [FULL_COLLECTION_INTERVAL_SECONDS] a full collection, and
     * re-checks [condition] until it holds. Fails the test, rather than hanging, if it still does not hold
     * after [TIMEOUT_SECONDS].
     */
    fun awaitUntil(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        val interval = TimeUnit.SECONDS.toNanos(FULL_COLLECTION_INTERVAL_SECONDS)
        var nextFullCollection = System.nanoTime() + interval
        while (!condition()) {
            if (System.nanoTime() - deadline >= 0) {
                fail("timed out after ${TIMEOUT_SECONDS}s waiting for $what")
            }
            if (System.nanoTime() - nextFullCollection >= 0) {
                requestFullCollection()
                nextFullCollection = System.nanoTime() + interval
            }
            allocatePressure()
            Thread.sleep(POLL_MILLIS)
        }
    }

    /**
     * Asks for a full collection, which the JVM may ignore.
     *
     * The one explicit call among these tests. While the old generation has room, allocation pressure causes only
     * young collections, and those free nothing in it.
     */
    @Suppress("ExplicitGarbageCollectionCall")
    fun requestFullCollection() {
        System.gc()
    }

    /** Allocates and discards short-lived arrays so the collector runs a young collection. */
    private fun allocatePressure() {
        repeat(PRESSURE_CHUNKS_PER_ROUND) {
            sink = ByteArray(PRESSURE_CHUNK_BYTES)
        }
        sink = null
    }
}
