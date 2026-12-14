/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.config.Configuration
import org.dexpace.sdk.core.instrumentation.LeakTesting.awaitUntil
import org.dexpace.sdk.core.instrumentation.LeakTesting.leakWarnings
import org.dexpace.sdk.core.instrumentation.LeakTesting.recordingSettings
import org.dexpace.sdk.core.instrumentation.LeakTesting.resourceOf
import org.dexpace.sdk.core.instrumentation.LeakTesting.withLeakDetection
import org.slf4j.Logger
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Exercises the internal [LeakDetector] through its real process-wide reaper thread. Each tracked
 * resource reports to the logger in the settings it was registered under, so these tests never
 * observe each other's reports.
 */
class LeakDetectorTest {
    @Test
    fun `track returns null and registers nothing while detection is disabled`() {
        val baseline = LeakDetector.liveCount()
        withLeakDetection(null) {
            assertNull(LeakDetector.track(Any(), "Disabled"))
        }
        assertEquals(baseline, LeakDetector.liveCount())
    }

    @Test
    fun `track registers through the installed settings while detection is enabled`() {
        val (_, settings) = recordingSettings()
        val baseline = LeakDetector.liveCount()
        val tracker = withLeakDetection(settings) { LeakDetector.track(Any(), "Enabled") }
        assertNotNull(tracker)
        tracker.closed()
        assertEquals(baseline, LeakDetector.liveCount())
    }

    @Test
    fun `an unclosed resource that is collected is reported exactly once`() {
        val (fake, settings) = recordingSettings()
        val baseline = LeakDetector.liveCount()

        val sentinel = registerAndDrop("Widget", settings, close = false)

        awaitUntil("the leak report") { leakWarnings(fake).isNotEmpty() }
        val report = leakWarnings(fake).single()
        assertEquals("Widget", resourceOf(report))
        val message = assertNotNull(report.message)
        assertTrue(message.contains("Widget was garbage-collected without being closed"))
        // Without stack capture the report carries no cause and tells the reader how to get one.
        assertNull(report.cause)
        assertTrue(message.contains(Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK))
        assertNull(sentinel.get())
        // The reaper reports only after removing the tracker from the live set, so it cannot
        // report the same resource again.
        assertEquals(baseline, LeakDetector.liveCount())
    }

    @Test
    fun `a closed resource is deregistered and never reported`() {
        val (fake, settings) = recordingSettings()
        val baseline = LeakDetector.liveCount()

        val closedSentinel = registerAndDrop("ClosedWidget", settings, close = true)
        // Closing deregisters and clears the phantom reference, so it can never be enqueued.
        assertEquals(baseline, LeakDetector.liveCount())
        awaitUntil("the closed resource to be collected") { closedSentinel.get() == null }

        // An unclosed control proves the reaper was draining while the closed one was collected.
        registerAndDrop("ControlWidget", settings, close = false)
        awaitUntil("the control leak report") { leakWarnings(fake).isNotEmpty() }

        assertEquals(listOf<Any?>("ControlWidget"), leakWarnings(fake).map(LeakTesting::resourceOf))
        assertEquals(baseline, LeakDetector.liveCount())
    }

    @Test
    fun `closed is idempotent`() {
        val (fake, settings) = recordingSettings()
        val baseline = LeakDetector.liveCount()
        val tracker = LeakDetector.register(Any(), "Twice", settings)
        assertEquals(baseline + 1, LeakDetector.liveCount())

        tracker.closed()
        tracker.closed()
        tracker.closed()

        assertEquals(baseline, LeakDetector.liveCount())
        assertTrue(fake.records.isEmpty())
    }

    @Test
    fun `captures the creation site when stack capture is enabled`() {
        val (fake, settings) = recordingSettings(captureStack = true)

        registerAndDrop("StackWidget", settings, close = false)

        awaitUntil("the leak report") { leakWarnings(fake).isNotEmpty() }
        val report = leakWarnings(fake).single()
        val site = assertNotNull(report.cause)
        assertEquals("StackWidget was created here", site.message)
        assertTrue(
            site.stackTrace.any { it.className == LeakDetectorTest::class.java.name },
            "the creation stack must include the registering frame",
        )
        assertFalse(assertNotNull(report.message).contains(Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK))
    }

    @Test
    fun `rejects a blank description`() {
        val (_, settings) = recordingSettings()
        assertFailsWith<IllegalArgumentException> { LeakDetector.register(Any(), " ", settings) }
    }

    // --- settings resolution -------------------------------------------------------------

    @Test
    fun `resolve is disabled when the key is unset`() {
        assertNull(LeakDetector.resolve(Configuration.builder().build()))
    }

    @Test
    fun `resolve enables detection without stack capture by default`() {
        val settings =
            LeakDetector.resolve(Configuration.builder().put(Configuration.DEXPACE_LEAK_DETECTION, "true").build())
        assertNotNull(settings)
        assertFalse(settings.captureStack)
    }

    @Test
    fun `resolve enables stack capture through its own key`() {
        val config =
            Configuration.builder()
                .put(Configuration.DEXPACE_LEAK_DETECTION, "TRUE")
                .put(Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK, "true")
                .build()
        assertTrue(assertNotNull(LeakDetector.resolve(config)).captureStack)
    }

    @Test
    fun `stack capture alone does not enable detection`() {
        val config = Configuration.builder().put(Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK, "true").build()
        assertNull(LeakDetector.resolve(config))
    }

    @Test
    fun `resolve parses the enable flag strictly`() {
        for (value in listOf("1", "yes", "on", "")) {
            val config = Configuration.builder().put(Configuration.DEXPACE_LEAK_DETECTION, value).build()
            assertNull(LeakDetector.resolve(config), "'$value' must not enable detection")
        }
    }

    @Test
    fun `resolve reads the environment variable and the normalized system property`() {
        val fromEnv =
            Configuration(
                emptyMap(),
                envSource = Function { name -> if (name == "DEXPACE_LEAK_DETECTION") "true" else null },
                propsSource = Function { null },
            )
        assertNotNull(LeakDetector.resolve(fromEnv))

        val fromProperty =
            Configuration(
                emptyMap(),
                envSource = Function { null },
                propsSource = Function { name -> if (name == "dexpace.leak.detection") "true" else null },
            )
        assertNotNull(LeakDetector.resolve(fromProperty))
    }

    @Test
    fun `resolve stays disabled when the configuration lookup throws`() {
        val throwing =
            Configuration(
                emptyMap(),
                envSource = Function { throw SecurityException("env access denied") },
                propsSource = Function { null },
            )
        assertNull(LeakDetector.resolve(throwing))
    }

    // --- reaper thread ------------------------------------------------------------------

    @Test
    fun `a single daemon reaper is started lazily and reused`() {
        val (_, settings) = recordingSettings()
        LeakDetector.register(Any(), "First", settings).closed()
        val reaper = assertNotNull(LeakDetector.reaperThread())

        LeakDetector.register(Any(), "Second", settings).closed()

        assertSame(reaper, LeakDetector.reaperThread())
        assertTrue(reaper.isAlive)
        assertTrue(reaper.isDaemon, "the reaper must never keep the JVM alive")
        assertEquals(LeakDetector.THREAD_NAME, reaper.name)
        val reapers = Thread.getAllStackTraces().keys.count { it.name == LeakDetector.THREAD_NAME && it.isAlive }
        assertEquals(1, reapers)
    }

    @Test
    fun `the reaper survives a throwing logger`() {
        val logCalls = AtomicInteger()
        val throwingSlf4j =
            Proxy.newProxyInstance(Logger::class.java.classLoader, arrayOf(Logger::class.java)) { _, _, _ ->
                logCalls.incrementAndGet()
                error("logger is broken")
            } as Logger
        val throwing = LeakDetector.Settings(captureStack = false, logger = ClientLogger.forTesting(throwingSlf4j))

        registerAndDrop("Doomed", throwing, close = false)
        awaitUntil("the reaper to reach the throwing logger") { logCalls.get() > 0 }
        val reaper = assertNotNull(LeakDetector.reaperThread())

        val (fake, settings) = recordingSettings()
        registerAndDrop("AfterFailure", settings, close = false)
        awaitUntil("a report after the logger failure") { leakWarnings(fake).isNotEmpty() }

        assertEquals("AfterFailure", resourceOf(leakWarnings(fake).single()))
        assertSame(reaper, LeakDetector.reaperThread())
        assertTrue(reaper.isAlive)
    }

    @Test
    fun `the reaper keeps draining after an interrupt`() {
        val (fake, settings) = recordingSettings()
        LeakDetector.register(Any(), "Starter", settings).closed()
        val reaper = assertNotNull(LeakDetector.reaperThread())

        reaper.interrupt()
        registerAndDrop("AfterInterrupt", settings, close = false)
        awaitUntil("a report after the interrupt") { leakWarnings(fake).isNotEmpty() }

        assertEquals("AfterInterrupt", resourceOf(leakWarnings(fake).single()))
        assertSame(reaper, LeakDetector.reaperThread())
        assertTrue(reaper.isAlive)
    }

    /**
     * Registers a fresh resource, optionally closes it, and returns only a weak sentinel. The
     * resource lives solely in this frame, so it is unreachable once the function returns.
     */
    private fun registerAndDrop(
        description: String,
        settings: LeakDetector.Settings,
        close: Boolean,
    ): WeakReference<Any> {
        val resource = Any()
        val tracker = LeakDetector.register(resource, description, settings)
        if (close) {
            tracker.closed()
        }
        return WeakReference(resource)
    }
}
