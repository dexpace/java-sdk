/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import com.sun.management.ThreadMXBean
import org.dexpace.sdk.core.config.Configuration
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.instrumentation.LeakTesting.assertOnlyControlReported
import org.dexpace.sdk.core.instrumentation.LeakTesting.awaitUntil
import org.dexpace.sdk.core.instrumentation.LeakTesting.hermeticConfig
import org.dexpace.sdk.core.instrumentation.LeakTesting.keepAlive
import org.dexpace.sdk.core.instrumentation.LeakTesting.leakWarnings
import org.dexpace.sdk.core.instrumentation.LeakTesting.recordingSettings
import org.dexpace.sdk.core.instrumentation.LeakTesting.resourceOf
import org.dexpace.sdk.core.instrumentation.LeakTesting.withLeakDetection
import org.dexpace.sdk.core.instrumentation.LeakTesting.withLeakDetectorConfig
import org.dexpace.sdk.core.io.BufferedSource
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.slf4j.Logger
import org.slf4j.MDC
import org.slf4j.event.Level
import org.slf4j.spi.MDCAdapter
import java.lang.management.ManagementFactory
import java.lang.ref.ReferenceQueue
import java.lang.ref.WeakReference
import java.lang.reflect.Proxy
import java.net.URL
import java.net.URLClassLoader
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
import kotlin.test.assertNotSame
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
    fun `track returns null while detection is disabled`() {
        val resource = Any()
        withLeakDetection(null) {
            val tracker = LeakDetector.track(resource, "Disabled")
            // Settle it first, so a regression cannot leave a stray registration to be reported later.
            tracker?.closed()
            assertNull(tracker)
        }
        keepAlive(resource)
    }

    @Test
    fun `track allocates nothing while detection is disabled`() {
        val threads = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        assumeTrue(
            threads != null && threads.isThreadAllocatedMemorySupported && threads.isThreadAllocatedMemoryEnabled,
            "this runtime cannot count per-thread allocations",
        )
        val counter = checkNotNull(threads)
        val self = Thread.currentThread().id
        val resource = Any()
        withLeakDetection(null) {
            var tracked = 0
            // Warm up the call path and the counter, so class loading and the counter's own first-call
            // allocations stay out of the measurement.
            repeat(DISABLED_CALLS) {
                LeakDetector.track(resource, "Disabled")?.let {
                    it.closed()
                    tracked++
                }
            }
            counter.getThreadAllocatedBytes(self)
            val before = counter.getThreadAllocatedBytes(self)
            repeat(DISABLED_CALLS) {
                LeakDetector.track(resource, "Disabled")?.let {
                    it.closed()
                    tracked++
                }
            }
            val allocated = counter.getThreadAllocatedBytes(self) - before

            assertEquals(0, tracked, "nothing may be tracked while detection is disabled")
            // A single allocation per call, even a 16-byte object, would come to over a megabyte here;
            // the budget only absorbs the measurement's own noise.
            assertTrue(
                allocated < DISABLED_ALLOCATION_BUDGET_BYTES,
                "$DISABLED_CALLS disabled track() calls allocated $allocated bytes",
            )
        }
        keepAlive(resource)
    }

    @Test
    fun `a configuration change after initialisation does not enable detection`() {
        val resource = Any()
        // The detector has already resolved its settings, so this change comes after the one-time
        // resolution and must never be read.
        withLeakDetection(null) {
            withLeakDetectorConfig(hermeticConfig(Configuration.DEXPACE_LEAK_DETECTION to "true")) {
                val tracker = LeakDetector.track(resource, "Late")
                tracker?.closed()
                assertNull(tracker, "enablement is read once; a later configuration change must not enable it")
            }
        }
        keepAlive(resource)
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

        assertOnlyControlReported(
            fake,
            settings,
            listOf(closedSentinel),
            isControlReport = { resourceOf(it) == "ControlWidget" },
        ) {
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
        assertEquals("resource.leak.reaper_failed", LeakDetector.REAPER_FAILED_EVENT)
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
        // A SecurityException from the environment, or a LinkageError because slf4j-api is absent at
        // runtime: either way detection stays off instead of failing class initialisation.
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
    fun `resolve contains even a virtual machine error`() {
        // It runs in class initialisation, where a throw would poison the class for good.
        val fatal = listOf(InternalError("simulated"), StackOverflowError("simulated"), OutOfMemoryError("simulated"))
        for (failure in fatal) {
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
    fun `resolveGlobal contains a failing configuration lookup`() {
        val throwing =
            Configuration(
                emptyMap(),
                envSource = Function { throw StackOverflowError("simulated") },
                propsSource = Function { null },
            )
        withLeakDetectorConfig(throwing) {
            assertNull(LeakDetector.resolveGlobal())
        }
    }

    @Test
    fun `a fatal error during the one-time resolution cannot break ResponseBody create`() {
        // The resolution runs in the detector's class initialiser, which has already run in this JVM,
        // so this drives a fresh copy of sdk-core in its own class loader. Before the fix, one
        // StackOverflowError there failed the first create() and left the detector class unusable,
        // so every later create() failed with NoClassDefFoundError.
        val lookups = AtomicInteger()
        IsolatedSdkCoreLoader().use { loader ->
            val envFailsOnce =
                Function<String, String?> {
                    if (lookups.getAndIncrement() == 0) throw StackOverflowError("simulated") else null
                }
            installLeakDetectorConfig(loader, envSource = envFailsOnce)

            val sourceClass = loader.loadClass(BufferedSource::class.java.name)
            val source = Proxy.newProxyInstance(loader, arrayOf(sourceClass)) { _, _, _ -> error("never read") }
            val responseBodyClass = loader.loadClass(ResponseBody::class.java.name)
            assertSame(loader, responseBodyClass.classLoader, "the copy under test must be isolated")
            val create = responseBodyClass.getMethod("create", sourceClass)

            repeat(CREATES_AFTER_FAILURE) { attempt ->
                assertNotNull(create.invoke(null, source), "create() attempt ${attempt + 1} must succeed")
            }
        }
        // The failing lookup ran (in class initialisation) and nothing read the configuration again.
        assertEquals(1, lookups.get())
    }

    @Test
    fun `keys set before the first resource enable detection and stack capture in a fresh copy`() {
        // The whole enable path, from configuration through class initialisation, in a fresh copy of
        // sdk-core. It stops short of creating a resource: that would start the copy's own reaper
        // thread, which the single-reaper test above would then count.
        IsolatedSdkCoreLoader().use { loader ->
            installLeakDetectorConfig(
                loader,
                Configuration.DEXPACE_LEAK_DETECTION to "true",
                Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK to "true",
            )

            val detector = Class.forName(LeakDetector::class.java.name, true, loader)
            assertSame(loader, detector.classLoader, "the copy under test must be isolated")
            val settingsField = detector.getDeclaredField("settings").apply { isAccessible = true }
            val settings = assertNotNull(settingsField.get(null), "the keys must enable detection")
            assertEquals(true, settings.javaClass.getMethod("getCaptureStack").invoke(settings))

            // A reaper that cannot be started turns the copy off, back to the single-read path.
            val instance = detector.getField("INSTANCE").get(null)
            detector.getDeclaredMethod("stopTracking").apply { isAccessible = true }.invoke(instance)
            assertNull(settingsField.get(null))
            val track = detector.getMethod("track", Any::class.java, String::class.java)
            assertNull(track.invoke(null, Any(), "AfterStop"), "a stopped detector must track nothing")
        }
    }

    @Test
    fun `resolveGlobal reads the configured environment and system properties`() {
        val enabled =
            hermeticConfig(
                Configuration.DEXPACE_LEAK_DETECTION to "true",
                Configuration.DEXPACE_LEAK_DETECTION_CAPTURE_STACK to "true",
            )
        withLeakDetectorConfig(enabled) {
            assertTrue(assertNotNull(LeakDetector.resolveGlobal()).captureStack)
        }
        withLeakDetectorConfig(hermeticConfig()) {
            assertNull(LeakDetector.resolveGlobal())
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
        // Its context class loader is covered by the registry test below: here, the test thread that
        // created it already ran with sdk-core's own loader, so checking it would prove nothing.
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
    fun `a registry's reaper does not keep the first registering caller's context class loader`() {
        // The stand-in reaper exits at once and leaves nothing parked. It is constructed on this
        // thread inside the first registration, so it inherits this thread's context class loader
        // unless the registry replaces it. An exited thread keeps its context class loader, so the
        // check below still sees what the registry set.
        val registry = LeakDetector.Registry { _ -> Thread {} }
        val (_, settings) = recordingSettings()
        val resource = Any()
        val caller = Thread.currentThread()
        val original = caller.contextClassLoader
        URLClassLoader(arrayOf<URL>(), null).use { foreign ->
            caller.contextClassLoader = foreign
            try {
                assertNotNull(registry.register(resource, "Tccl", settings)).closed()
            } finally {
                caller.contextClassLoader = original
            }
            val reaper = assertNotNull(registry.reaperThread())
            assertNotSame(foreign, reaper.contextClassLoader, "the reaper pinned the registering caller's loader")
            assertSame(LeakDetector::class.java.classLoader, reaper.contextClassLoader)
        }
        keepAlive(resource)
    }

    @Test
    fun `a registry's reaper does not report with the MDC of the first registering caller`() {
        val savedAdapter = MDC.getMDCAdapter()
        // BasicMDCAdapter keeps the MDC in an InheritableThreadLocal, so a thread copies its creator's.
        installBasicMdcAdapter()
        try {
            MDC.put(TRACE_ID, "registering-caller")
            // A real reaper, created on this thread by the first registration. It has a name of its
            // own so it never counts as the process-wide reaper, and it stays parked in the test JVM.
            val registry = LeakDetector.Registry { task -> Thread(task, MDC_REAPER_NAME) }
            val (fake, settings) = recordingSettings()

            dropUnclosedOn(registry, "MdcWidget", settings)
            awaitUntil("the leak report") { leakWarnings(fake).isNotEmpty() }

            val report = leakWarnings(fake).single()
            assertSame(registry.reaperThread(), report.thread)
            // The settings' logger folds an allow-listed trace.id from the MDC into every event.
            assertTrue(
                report.keyValues.none { it.key == TRACE_ID },
                "the report carried the registering caller's MDC: ${report.keyValues}",
            )
        } finally {
            MDC.clear()
            restoreMdcAdapter(savedAdapter)
        }
    }

    @Test
    fun `a registry whose reaper cannot start tracks nothing and says so once`() {
        val attempts = AtomicInteger()
        val stops = AtomicInteger()
        val registry =
            LeakDetector.Registry(onStartFailed = { stops.incrementAndGet() }) { _ ->
                attempts.incrementAndGet()
                // The usual way a thread start fails; it must not escape into the resource constructor.
                throw OutOfMemoryError("unable to create native thread")
            }
        val (fake, settings) = recordingSettings()
        val resource = Any()

        assertNull(registry.register(resource, "NoReaper", settings), "creation must succeed, untracked")
        assertNull(registry.register(resource, "NoReaperAgain", settings))

        assertEquals(1, attempts.get(), "a failed start is not retried on every registration")
        assertEquals(1, stops.get(), "the owner must hear once that the registry turned itself off")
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
    fun `a reaper start failing with another virtual machine error propagates and is retried`() {
        val attempts = AtomicInteger()
        val stops = AtomicInteger()
        val registry =
            LeakDetector.Registry(onStartFailed = { stops.incrementAndGet() }) { _ ->
                if (attempts.incrementAndGet() == 1) throw InternalError("simulated VM failure")
                // Exits at once, like the stand-in reaper above.
                Thread {}
            }
        val (fake, settings) = recordingSettings()
        val resource = Any()

        assertFailsWith<InternalError> { registry.register(resource, "Fatal", settings) }
        assertEquals(0, registry.liveCount())
        assertTrue(fake.records.isEmpty(), "a propagated fatal error is not reported as a contained failure")
        assertEquals(0, stops.get(), "a propagated fatal error turns nothing off")

        // Nothing was marked failed, so the next registration starts the reaper and is tracked.
        val tracker = assertNotNull(registry.register(resource, "Retried", settings))
        assertEquals(2, attempts.get())
        assertNotNull(registry.reaperThread())
        tracker.closed()
        keepAlive(resource)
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
        // Interrupt it where it matters, blocked in remove(), not while it may still be starting up.
        awaitUntil("the reaper to block in remove()") { parkedInRemove(reaper) }

        reaper.interrupt()
        registerAndDrop("AfterInterrupt", settings, close = false)
        awaitUntil("a report after the interrupt") { leakWarnings(fake).isNotEmpty() }

        val report = leakWarnings(fake).single()
        assertEquals("AfterInterrupt", resourceOf(report))
        assertSame(reaper, report.thread, "the interrupted reaper must deliver the report")
        assertSame(reaper, LeakDetector.reaperThread())
        assertTrue(reaper.isAlive)
        // A reaper that restored its interrupt status would spin through remove() instead of blocking
        // in it. The thread state alone cannot tell the two apart: HotSpot reports WAITING, with the
        // interrupt status already cleared, for much of every spin. CPU use can.
        awaitUntil("the reaper to block in remove() again with its interrupt status cleared") {
            parkedInRemove(reaper) && !reaper.isInterrupted
        }
        assertIdle(reaper)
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

    /** Like [registerAndDrop], unclosed, but on [registry] rather than the process-wide one. */
    private fun dropUnclosedOn(
        registry: LeakDetector.Registry,
        description: String,
        settings: LeakDetector.Settings,
    ): WeakReference<Any> {
        val resource = Any()
        assertNotNull(registry.register(resource, description, settings))
        return WeakReference(resource)
    }

    private fun restoreMdcAdapter(adapter: MDCAdapter?) {
        val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
        field.isAccessible = true
        field.set(null, adapter)
    }

    /** Whether [thread] is blocked waiting inside `ReferenceQueue.remove`, where the reaper idles. */
    private fun parkedInRemove(thread: Thread): Boolean =
        thread.state == Thread.State.WAITING &&
            thread.stackTrace.any { frame ->
                frame.className == ReferenceQueue::class.java.name && frame.methodName.startsWith("remove")
            }

    /**
     * Asserts that [thread] uses well under half a core over a short window, as a blocked thread does
     * and a spinning one cannot. A no-op where the runtime cannot measure per-thread CPU time: the
     * caller has already verified everything else, so its test still passes rather than being
     * reported as skipped.
     */
    private fun assertIdle(thread: Thread) {
        val threads = ManagementFactory.getThreadMXBean()
        if (!threads.isThreadCpuTimeSupported || !threads.isThreadCpuTimeEnabled) {
            return
        }
        val cpuBefore = threads.getThreadCpuTime(thread.id)
        val wallBefore = System.nanoTime()
        Thread.sleep(IDLE_PROBE_MILLIS)
        val cpu = threads.getThreadCpuTime(thread.id) - cpuBefore
        val wall = System.nanoTime() - wallBefore
        val usage = "${cpu / NANOS_PER_MILLI} ms of CPU in ${wall / NANOS_PER_MILLI} ms"
        assertTrue(cpu < wall / 2, "${thread.name} used $usage: spinning, not blocked")
    }

    /**
     * Installs, as the [LeakDetectorConfig] supplier of the sdk-core copy in [loader], a
     * configuration that holds only [overrides] and whose system-property seam finds nothing. Its
     * environment seam is [envSource], which by default finds nothing either. It goes through
     * reflection because that copy's `Configuration` is a different class from the one this test
     * compiles against.
     */
    private fun installLeakDetectorConfig(
        loader: ClassLoader,
        vararg overrides: Pair<String, String>,
        envSource: Function<String, String?> = Function { null },
    ) {
        val configClass = loader.loadClass(Configuration::class.java.name)
        val builder = configClass.getMethod("builder").invoke(null)
        val builderClass = builder.javaClass
        builderClass.getMethod("envSource", Function::class.java).invoke(builder, envSource)
        builderClass.getMethod("propsSource", Function::class.java).invoke(builder, Function<String, String?> { null })
        val put = builderClass.getMethod("put", String::class.java, String::class.java)
        for ((name, value) in overrides) {
            put.invoke(builder, name, value)
        }
        val config = builderClass.getMethod("build").invoke(builder)
        val holderClass = loader.loadClass(LeakDetectorConfig::class.java.name)
        holderClass.getField("supplier").set(null, java.util.function.Supplier { config })
    }

    /** An SLF4J logger whose every method runs [onCall] and then throws. */
    private fun throwingLogger(onCall: () -> Unit): Logger =
        Proxy.newProxyInstance(Logger::class.java.classLoader, arrayOf(Logger::class.java)) { _, _, _ ->
            onCall()
            error("logger is broken")
        } as Logger

    /**
     * Loads sdk-core's main classes afresh (child-first, from the same location this test loaded them
     * from), so their static initialisers run again. Everything else, including the Kotlin standard
     * library, SLF4J and the JDK, comes from the parent, so `java.util.function.Function` is shared.
     * Used from the test thread only.
     */
    private class IsolatedSdkCoreLoader :
        URLClassLoader(
            arrayOf(LeakDetector::class.java.protectionDomain.codeSource.location),
            LeakDetectorTest::class.java.classLoader,
        ) {
        override fun loadClass(
            name: String,
            resolve: Boolean,
        ): Class<*> {
            if (!name.startsWith(ISOLATED_PREFIX)) return super.loadClass(name, resolve)
            val loaded =
                findLoadedClass(name)
                    ?: try {
                        findClass(name)
                    } catch (_: ClassNotFoundException) {
                        return super.loadClass(name, resolve)
                    }
            if (resolve) resolveClass(loaded)
            return loaded
        }
    }

    private companion object {
        const val RACERS = 8
        const val RACE_TIMEOUT_SECONDS = 30L
        const val CREATES_AFTER_FAILURE = 3
        const val IDLE_PROBE_MILLIS = 200L
        const val NANOS_PER_MILLI = 1_000_000L
        const val ISOLATED_PREFIX = "org.dexpace.sdk.core."
        const val DISABLED_CALLS = 100_000
        const val DISABLED_ALLOCATION_BUDGET_BYTES = 64 * 1024L
        const val TRACE_ID = "trace.id"
        const val MDC_REAPER_NAME = "leak-test-mdc-reaper"
    }
}
