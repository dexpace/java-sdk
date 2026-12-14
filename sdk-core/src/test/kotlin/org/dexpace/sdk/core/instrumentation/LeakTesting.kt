/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.slf4j.event.Level
import java.util.concurrent.TimeUnit
import kotlin.test.fail

/**
 * Shared helpers for the leak-detector tests. Detection is driven by the real process-wide reaper
 * thread. The only non-determinism is when the garbage collector reclaims a dropped resource, so
 * every wait is a bounded loop that applies allocation pressure (which triggers a young collection,
 * enough for the short-lived resources these tests drop) and re-checks a condition. A wait never
 * relies on a single poll or a fixed sleep, and it fails with a message instead of hanging when the
 * deadline passes.
 */
internal object LeakTesting {
    private const val TIMEOUT_SECONDS = 30L
    private const val POLL_MILLIS = 10L
    private const val PRESSURE_CHUNK_BYTES = 64 * 1024
    private const val PRESSURE_CHUNKS_PER_ROUND = 256

    // Volatile so the JIT cannot elide the pressure allocations as dead stores.
    @Volatile
    private var sink: ByteArray? = null

    /** Settings that record every report into the returned fake logger. */
    fun recordingSettings(captureStack: Boolean = false): Pair<FakeSlf4jLogger, LeakDetector.Settings> {
        val fake = FakeSlf4jLogger("leak-test")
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

    /** The `resource.leak` WARN events recorded by [fake]. */
    fun leakWarnings(fake: FakeSlf4jLogger): List<FakeSlf4jLogger.Recorded> =
        fake.records.filter { record ->
            record.level == Level.WARN &&
                record.keyValues.any { it.key == "event" && it.value == LeakDetector.LEAK_EVENT }
        }

    /** The `resource` field of a leak report. */
    fun resourceOf(record: FakeSlf4jLogger.Recorded): Any? = record.keyValues.single { it.key == "resource" }.value

    /**
     * Applies allocation pressure and re-checks [condition] until it holds. Fails the test, rather
     * than hanging, if it still does not hold after [TIMEOUT_SECONDS].
     */
    fun awaitUntil(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(TIMEOUT_SECONDS)
        while (!condition()) {
            if (System.nanoTime() - deadline >= 0) {
                fail("timed out after ${TIMEOUT_SECONDS}s waiting for $what")
            }
            allocatePressure()
            Thread.sleep(POLL_MILLIS)
        }
    }

    /** Allocates and discards short-lived arrays so the collector runs a young collection. */
    private fun allocatePressure() {
        repeat(PRESSURE_CHUNKS_PER_ROUND) {
            sink = ByteArray(PRESSURE_CHUNK_BYTES)
        }
        sink = null
    }
}
