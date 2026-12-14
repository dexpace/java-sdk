/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.config.Configuration
import org.dexpace.sdk.core.instrumentation.LeakTesting.assertOnlyControlReported
import org.dexpace.sdk.core.instrumentation.LeakTesting.awaitUntil
import org.dexpace.sdk.core.instrumentation.LeakTesting.hermeticConfig
import org.dexpace.sdk.core.instrumentation.LeakTesting.keepAlive
import org.dexpace.sdk.core.instrumentation.LeakTesting.leakWarnings
import org.dexpace.sdk.core.instrumentation.LeakTesting.recordingSettings
import org.dexpace.sdk.core.instrumentation.LeakTesting.resourceOf
import org.dexpace.sdk.core.instrumentation.LeakTesting.withLeakDetection
import org.slf4j.Logger
import org.slf4j.event.Level
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Exercises the internal [LeakDetector] through its real process-wide reaper thread, plus private
 * [LeakDetector.Registry] instances where a test needs to control how the reaper starts. Each
 * tracked resource reports to the logger in the settings it was registered under, and every count
 * is scoped to those settings, so these tests never observe each other, or any other test class
 * that happens to create tracked resources while detection is enabled in the test JVM.
 */
class LeakDetectorTest {
    @Test
    fun `track returns null and registers nothing while detection is disabled`() {
        val baseline = LeakDetector.liveCount()
        withLeakDetection(null) {
            assertNull(LeakDetector.track(Any(), "Disabled"))
        }
        // The reaper only ever shrinks the process-wide set, so this cannot drift into a failure
        // while still catching a registration.
        assertTrue(LeakDetector.liveCount() <= baseline)
    }

    @Test
    fun `track registers through the installed settings while detection is enabled`() {
        val (_, settings) = recordingSettings()
        val resource = Any()
        val tracker = assertNotNull(withLeakDetection(settings) { LeakDetector.track(resource, "Enabled") })
        assertSame(settings, tracker.settings)
        assertEquals(1, LeakDetector.liveCount(settings))

        tracker.closed()

        assertEquals(0, LeakDetector.liveCount(settings))
        keepAlive(resource)
    }

    @Test
    fun `an unclosed resource that is collected is reported exactly once`() {
        val (fake, settings) = recordingSettings()

        val sentinel = registerAndDrop("Widget", settings, close = false)

        awaitUntil("the leak report") { leakWarnings(fake).isNotEmpty() }
        val report = leakWarnings(fake).single()
        assertEquals("Widget", resourceOf(report))
        val message = assertNotNull(report.message)
        assertTrue(message.contains("Widget was garbage-collected without being closed"))
        assertFalse(message.contains("{}"), "the message must carry no SLF4J placeholder token")
        // Without stack capture the report carries no cause and tells the reader how to get one.
        assertNull(report.cause)
        assertTrue(message.contains(Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK))
        assertNull(sentinel.get())
        // Reports run on the reaper, never on a caller's thread.
        assertSame(LeakDetector.reaperThread(), report.thread)
        assertEquals(LeakDetector.THREAD_NAME, report.thread.name)
        // The reaper reports only after removing the tracker from the live set, so it cannot
        // report the same resource again.
        assertEquals(0, LeakDetector.liveCount(settings))
    }

    @Test
    fun `a closed resource is deregistered and never reported`() {
        val (fake, settings) = recordingSettings()

        val closedSentinel = registerAndDrop("ClosedWidget", settings, close = true)
        // Closing deregisters and clears the phantom reference, so it can never be enqueued.
        assertEquals(0, LeakDetector.liveCount(settings))

        assertOnlyControlReported(fake, settings, listOf(closedSentinel)) {
            registerAndDrop("ControlWidget", settings, close = false)
        }
        assertEquals(listOf<Any?>("ControlWidget"), leakWarnings(fake).map(LeakTesting::resourceOf))
    }

    @Test
    fun `closed is idempotent`() {
        val (fake, settings) = recordingSettings()
        val resource = Any()
        val tracker = assertNotNull(LeakDetector.register(resource, "Twice", settings))
        assertEquals(1, LeakDetector.liveCount(settings))

        tracker.closed()
        tracker.closed()
        tracker.closed()

        assertEquals(0, LeakDetector.liveCount(settings))
        assertTrue(fake.records.isEmpty())
        keepAlive(resource)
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

    @Test
    fun `documented names are stable`() {
        // README, architecture.md and the spec name these; renaming any of them is a breaking change.
        assertEquals("resource.leak", LeakDetector.LEAK_EVENT)
        assertEquals("dexpace-leak-detector", LeakDetector.THREAD_NAME)
        assertEquals("DEXPACE_LEAK_DETECTION", Configuration.DEXPACE_LEAK_DETECTION)
        assertEquals("DEXPACE_LEAK_DETECTION_CAPTURE_STACK", Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK)
        // A literal, so it survives shrinking; it must still match the class it reports for.
        assertEquals("org.dexpace.sdk.core.instrumentation.LeakDetector", LeakDetector.LOGGER_NAME)
        assertEquals(LeakDetector::class.java.name, LeakDetector.LOGGER_NAME)
    }

    // --- settings resolution -------------------------------------------------------------

    @Test
    fun `resolve is disabled when the key is unset`() {
        assertNull(LeakDetector.resolve(hermeticConfig()))
    }

    @Test
    fun `resolve enables detection without stack capture by default`() {
        val settings = LeakDetector.resolve(hermeticConfig(Configuration.DEXPACE_LEAK_DETECTION to "true"))
        assertNotNull(settings)
        assertFalse(settings.captureStack)
    }

    @Test
    fun `resolve enables stack capture through its own key`() {
        val config =
            hermeticConfig(
                Configuration.DEXPACE_LEAK_DETECTION to "TRUE",
                Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK to "true",
            )
        assertTrue(assertNotNull(LeakDetector.resolve(config)).captureStack)
    }

    @Test
    fun `stack capture alone does not enable detection`() {
        assertNull(LeakDetector.resolve(hermeticConfig(Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK to "true")))
    }

    @Test
    fun `resolve parses the enable flag strictly`() {
        for (value in listOf("1", "yes", "on", "")) {
            val config = hermeticConfig(Configuration.DEXPACE_LEAK_DETECTION to value)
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
        // A SecurityException from the environment, or a LinkageError such as a missing SLF4J
        // binding: either way detection stays off instead of failing class initialisation.
        for (failure in listOf(SecurityException("env access denied"), NoClassDefFoundError("org/slf4j/Logger"))) {
            val throwing =
                Configuration(
                    emptyMap(),
                    envSource = Function { throw failure },
                    propsSource = Function { null },
                )
            assertNull(LeakDetector.resolve(throwing), "${failure::class.simpleName} must leave detection off")
        }
    }

    @Test
    fun `resolve lets a virtual machine error propagate`() {
        val throwing =
            Configuration(
                emptyMap(),
                envSource = Function { throw InternalError("simulated VM failure") },
                propsSource = Function { null },
            )
        assertFailsWith<InternalError> { LeakDetector.resolve(throwing) }
    }

    @Test
    fun `resolveGlobal reads the global configuration`() {
        val previous = Configuration.getGlobalConfiguration()
        try {
            Configuration.setGlobalConfiguration(
                hermeticConfig(
                    Configuration.DEXPACE_LEAK_DETECTION to "true",
                    Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK to "true",
                ),
            )
            assertTrue(assertNotNull(LeakDetector.resolveGlobal()).captureStack)

            Configuration.setGlobalConfiguration(hermeticConfig())
            assertNull(LeakDetector.resolveGlobal())
        } finally {
            Configuration.setGlobalConfiguration(previous)
        }
    }

    // --- reaper thread ------------------------------------------------------------------

    @Test
    fun `the process-wide reaper is a single named daemon reused across registrations`() {
        val (_, settings) = recordingSettings()
        val first = Any()
        val second = Any()
        assertNotNull(LeakDetector.register(first, "First", settings)).closed()
        val reaper = assertNotNull(LeakDetector.reaperThread())

        assertNotNull(LeakDetector.register(second, "Second", settings)).closed()

        assertSame(reaper, LeakDetector.reaperThread())
        assertTrue(reaper.isAlive)
        assertTrue(reaper.isDaemon, "the reaper must never keep the JVM alive")
        assertEquals(LeakDetector.THREAD_NAME, reaper.name)
        val reapers = Thread.getAllStackTraces().keys.count { it.name == LeakDetector.THREAD_NAME && it.isAlive }
        assertEquals(1, reapers)
        keepAlive(first, second)
    }

    @Test
    fun `a registry starts its reaper lazily and at most once under contention`() {
        val starts = AtomicInteger()
        // The stand-in reaper exits at once: this test observes how the reaper is started, not
        // what it drains, and must not leave a parked thread behind.
        val registry =
            LeakDetector.Registry { _ ->
                starts.incrementAndGet()
                Thread {}
            }
        assertNull(registry.reaperThread(), "nothing may start before the first registration")

        val (_, settings) = recordingSettings()
        val resources = List(RACERS) { Any() }
        val barrier = CyclicBarrier(RACERS)
        val pool = Executors.newFixedThreadPool(RACERS)
        try {
            val trackers =
                resources
                    .map { resource ->
                        pool.submit(
                            Callable {
                                barrier.await()
                                registry.register(resource, "Racer", settings)
                            },
                        )
                    }.map { assertNotNull(it.get(RACE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) }

            assertEquals(1, starts.get(), "concurrent first registrations must start exactly one reaper")
            assertTrue(assertNotNull(registry.reaperThread()).isDaemon, "the registry must mark its reaper a daemon")
            assertEquals(RACERS, registry.liveCount(settings))

            trackers.forEach { it.closed() }
            assertEquals(0, registry.liveCount())
        } finally {
            pool.shutdownNow()
        }
        keepAlive(resources)
    }

    @Test
    fun `a registry whose reaper cannot start tracks nothing and says so once`() {
        val attempts = AtomicInteger()
        val registry =
            LeakDetector.Registry { _ ->
                attempts.incrementAndGet()
                // The usual way a thread start fails; it must not escape into the resource constructor.
                throw OutOfMemoryError("unable to create native thread")
            }
        val (fake, settings) = recordingSettings()
        val resource = Any()

        assertNull(registry.register(resource, "NoReaper", settings), "creation must succeed, untracked")
        assertNull(registry.register(resource, "NoReaperAgain", settings))

        assertEquals(1, attempts.get(), "a failed start is not retried on every registration")
        assertEquals(0, registry.liveCount(), "no tracker may be left behind without a reaper to drain it")
        assertNull(registry.reaperThread())
        val warning = fake.records.single()
        assertEquals(Level.WARN, warning.level)
        assertTrue(warning.keyValues.any { it.key == "event" && it.value == LeakDetector.REAPER_FAILED_EVENT })
        assertIs<OutOfMemoryError>(warning.cause)
        keepAlive(resource)
    }

    @Test
    fun `a failed reaper start is contained even when its report cannot be logged`() {
        val registry = LeakDetector.Registry { _ -> throw SecurityException("thread creation denied") }
        val throwing = LeakDetector.Settings(captureStack = false, logger = ClientLogger.forTesting(throwingLogger {}))

        assertNull(registry.register(Any(), "Unlogged", throwing))
        assertEquals(0, registry.liveCount())
    }

    @Test
    fun `a reaper start failing with another virtual machine error propagates`() {
        val registry = LeakDetector.Registry { _ -> throw InternalError("simulated VM failure") }
        val (_, settings) = recordingSettings()

        assertFailsWith<InternalError> { registry.register(Any(), "Fatal", settings) }
        assertEquals(0, registry.liveCount())
    }

    @Test
    fun `the reaper survives a throwing logger`() {
        val loggingThreads = CopyOnWriteArrayList<Thread>()
        val throwing =
            LeakDetector.Settings(
                captureStack = false,
                logger = ClientLogger.forTesting(throwingLogger { loggingThreads.add(Thread.currentThread()) }),
            )

        registerAndDrop("Doomed", throwing, close = false)
        awaitUntil("the reaper to reach the throwing logger") { loggingThreads.isNotEmpty() }
        val reaper = assertNotNull(LeakDetector.reaperThread())
        assertTrue(loggingThreads.all { it === reaper }, "the failing report must have run on the reaper")

        val (fake, settings) = recordingSettings()
        registerAndDrop("AfterFailure", settings, close = false)
        awaitUntil("a report after the logger failure") { leakWarnings(fake).isNotEmpty() }

        val report = leakWarnings(fake).single()
        assertEquals("AfterFailure", resourceOf(report))
        assertSame(reaper, report.thread, "the same reaper must deliver the later report")
        assertSame(reaper, LeakDetector.reaperThread())
        assertTrue(reaper.isAlive)
    }

    @Test
    fun `the reaper keeps draining after an interrupt`() {
        val (fake, settings) = recordingSettings()
        val starter = Any()
        assertNotNull(LeakDetector.register(starter, "Starter", settings)).closed()
        val reaper = assertNotNull(LeakDetector.reaperThread())

        reaper.interrupt()
        registerAndDrop("AfterInterrupt", settings, close = false)
        awaitUntil("a report after the interrupt") { leakWarnings(fake).isNotEmpty() }

        val report = leakWarnings(fake).single()
        assertEquals("AfterInterrupt", resourceOf(report))
        assertSame(reaper, report.thread, "the interrupted reaper must deliver the report")
        assertSame(reaper, LeakDetector.reaperThread())
        assertTrue(reaper.isAlive)
        keepAlive(starter)
    }

    /**
     * Registers a fresh resource on the process-wide registry, optionally closes it, and returns
     * only a weak sentinel. The resource lives solely in this frame, so it is unreachable once the
     * function returns.
     */
    private fun registerAndDrop(
        description: String,
        settings: LeakDetector.Settings,
        close: Boolean,
    ): WeakReference<Any> {
        val resource = Any()
        val tracker = assertNotNull(LeakDetector.register(resource, description, settings))
        if (close) {
            tracker.closed()
        }
        return WeakReference(resource)
    }

    /** An SLF4J logger whose every method runs [onCall] and then throws. */
    private fun throwingLogger(onCall: () -> Unit): Logger =
        Proxy.newProxyInstance(Logger::class.java.classLoader, arrayOf(Logger::class.java)) { _, _, _ ->
            onCall()
            error("logger is broken")
        } as Logger

    private companion object {
        const val RACERS = 8
        const val RACE_TIMEOUT_SECONDS = 30L
    }
}
