/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.CallFinished
import org.dexpace.sdk.core.http.pipeline.events.CallStarted
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.installBasicMdcAdapter
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.slf4j.Logger
import org.slf4j.MDC
import org.slf4j.event.Level
import org.slf4j.spi.LoggingEventBuilder
import org.slf4j.spi.MDCAdapter
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for [Monitor], [EventHandler], and [Subscription] (SD-71, SD-72, SD-73, OBS-20, XCUT-20,
 * EVT-8..12).
 */
class MonitorTest {
    private var originalMdcAdapter: MDCAdapter? = null

    @BeforeTest
    fun setUp() {
        originalMdcAdapter = MDC.getMDCAdapter()
        installBasicMdcAdapter()
        MDC.clear()
    }

    @AfterTest
    fun tearDown() {
        MDC.clear()
        val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
        field.isAccessible = true
        field.set(null, originalMdcAdapter)
    }

    private fun sampleRequest(path: String = "/items"): Request =
        Request.builder()
            .method(Method.GET)
            .url(URL("https://api.example$path"))
            .build()

    private fun okTransport(): FakeHttpTransport =
        FakeHttpTransport().respond { req, _ ->
            Response.builder()
                .request(req)
                .status(Status.OK)
                .protocol(Protocol.HTTP_1_1)
                .body(CloseCountingResponseBody.ofText("ok"))
                .build()
        }

    @Test
    fun `subscribers receive events in subscription order on the raising thread with call id`() {
        val monitor = Monitor.create()
        val order = ArrayList<String>()
        val callIds = ArrayList<Long>()
        val threads = ArrayList<Thread>()

        monitor.subscribe(CoreEvents.CALL_STARTED) { payload, callId ->
            order.add("first:${payload.method}")
            callIds.add(callId)
            threads.add(Thread.currentThread())
        }
        monitor.subscribe(CoreEvents.CALL_STARTED) { payload, callId ->
            order.add("second:${payload.method}")
            callIds.add(callId)
            threads.add(Thread.currentThread())
        }

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        val callerThread = Thread.currentThread()
        pipeline.send(sampleRequest()).close()

        assertEquals(listOf("first:GET", "second:GET"), order)
        assertEquals(2, callIds.size)
        assertTrue(callIds[0] > 0L)
        assertEquals(callIds[0], callIds[1])
        assertSame(callerThread, threads[0])
        assertSame(callerThread, threads[1])
        assertTrue(pipeline.describe().contains(Monitor.ID))
    }

    @Test
    fun `subscriber sees caller MDC on blocking send and propagated MDC on sendAsync`() {
        val monitor = Monitor.create()
        val seenSync = AtomicReference<String?>()
        val seenAsync = AtomicReference<String?>()
        val asyncThread = AtomicReference<Thread?>()

        monitor.subscribe(CoreEvents.CALL_FINISHED) { payload, _ ->
            if (payload.operationName == "syncOp") {
                seenSync.set(MDC.get("req.id"))
            } else if (payload.operationName == "asyncOp") {
                seenAsync.set(MDC.get("req.id"))
                asyncThread.set(Thread.currentThread())
            }
        }

        val pool = Executors.newSingleThreadExecutor()
        try {
            val pipeline = HttpPipeline.builder(okTransport()).install(monitor).executor(pool).build()
            MDC.put("req.id", "sync-77")
            pipeline.send(sampleRequest(), RequestOptions.builder().operationName("syncOp").build()).close()
            assertEquals("sync-77", seenSync.get())

            MDC.put("req.id", "async-88")
            pipeline.sendAsync(sampleRequest(), RequestOptions.builder().operationName("asyncOp").build())
                .get(5, TimeUnit.SECONDS)
                .close()
            assertEquals("async-88", seenAsync.get())
            assertNotEquals(Thread.currentThread(), asyncThread.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `custom plugin event and identity-keyed definitions reach only matching subscribers`() {
        val defA = EventDefinition.of("com.example.custom", String::class.java)
        val defB = EventDefinition.of("com.example.custom", String::class.java)
        val receivedA = ArrayList<String>()
        val receivedB = ArrayList<String>()

        val monitor = Monitor.create()
        monitor.subscribe(defA) { payload, _ -> receivedA.add(payload) }
        monitor.subscribe(defB) { payload, _ -> receivedB.add(payload) }

        val customPlugin =
            object : HttpPlugin {
                override val id: String = "com.example.emitter"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, call ->
                        if (call.isObserved(defA)) {
                            call.emit(defA, "only-a")
                        }
                        req
                    }
                }
            }

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).install(customPlugin).build()
        pipeline.send(sampleRequest()).close()

        assertEquals(listOf("only-a"), receivedA)
        assertTrue(receivedB.isEmpty())
    }

    @Test
    fun `closing subscription stops subsequent deliveries and is idempotent`() {
        val monitor = Monitor.create()
        val counts = AtomicInteger(0)
        val sub = monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ -> counts.incrementAndGet() }

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        pipeline.send(sampleRequest()).close()
        assertEquals(1, counts.get())

        sub.close()
        sub.close()
        pipeline.send(sampleRequest()).close()
        assertEquals(1, counts.get())
    }

    @Test
    fun `closing one subscription leaves a duplicate handler registration active`() {
        val monitor = Monitor.create()
        val counts = AtomicInteger(0)
        val handler = EventHandler<CallStarted> { _, _ -> counts.incrementAndGet() }
        val first = monitor.subscribe(CoreEvents.CALL_STARTED, handler)
        val second = monitor.subscribe(CoreEvents.CALL_STARTED, handler)

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        pipeline.send(sampleRequest()).close()
        assertEquals(2, counts.get())

        first.close()
        pipeline.send(sampleRequest()).close()
        assertEquals(3, counts.get())

        second.close()
        pipeline.send(sampleRequest()).close()
        assertEquals(3, counts.get())
    }

    @Test
    fun `derived pipelines share the Monitor instance without duplicate delivery`() {
        val monitor = Monitor.create()
        val seenOps = ArrayList<String>()
        val sub =
            monitor.subscribe(CoreEvents.CALL_STARTED) { payload, _ ->
                seenOps.add(payload.operationName ?: "<null>")
            }

        val original = HttpPipeline.builder(okTransport()).install(monitor).build()
        val derived = original.newBuilder().install(DateHeader.INSTANCE).build()

        original.send(sampleRequest(), RequestOptions.builder().operationName("orig").build()).close()
        derived.send(sampleRequest(), RequestOptions.builder().operationName("deriv").build()).close()
        assertEquals(listOf("orig", "deriv"), seenOps)

        sub.close()
        derived.send(sampleRequest(), RequestOptions.builder().operationName("after-close").build()).close()
        assertEquals(listOf("orig", "deriv"), seenOps)
    }

    @Test
    fun `subscribing mid-call delivers subsequent events of the same call`() {
        val monitor = Monitor.create()
        val finished = ArrayList<CallFinished>()
        val subRef = AtomicReference<Subscription?>(null)

        val pipeline =
            HttpPipeline.builder(okTransport())
                .install(monitor)
                .onRequest(Position.CALL) { req, _ ->
                    subRef.set(monitor.subscribe(CoreEvents.CALL_FINISHED) { payload, _ -> finished.add(payload) })
                    req
                }
                .build()

        pipeline.send(sampleRequest()).close()
        subRef.get()?.close()
        assertEquals(1, finished.size)
        assertEquals(CallFinished.Outcome.SUCCESS, finished[0].outcome)
    }

    @Test
    fun `throwing subscriber is caught, logged at WARN, and call plus later subscribers continue`() {
        val fakeSlf4j = RecordingSlf4jLogger(threshold = Level.WARN)
        val monitor = Monitor.createForTesting(ClientLogger.forTesting(fakeSlf4j))
        val secondSaw = AtomicInteger(0)

        monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ ->
            error("subscriber boom")
        }
        monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ ->
            secondSaw.incrementAndGet()
        }

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        pipeline.send(sampleRequest()).use { resp ->
            assertEquals(Status.OK, resp.status)
        }

        assertEquals(1, secondSaw.get())
        val warnings = fakeSlf4j.records.filter { it.level == Level.WARN }
        assertEquals(1, warnings.size)
        assertTrue(warnings[0].cause is IllegalStateException)
    }

    @Test
    fun `secondary failure while logging subscriber error is swallowed and VirtualMachineError propagates`() {
        val brokenLogger =
            object : Logger by RecordingSlf4jLogger(threshold = Level.WARN) {
                override fun atWarn(): LoggingEventBuilder = kotlin.error("logger broken")
            }
        val monitor = Monitor.createForTesting(ClientLogger.forTesting(brokenLogger))
        val secondSaw = AtomicInteger(0)
        monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ -> throw IllegalArgumentException("first failed") }
        monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ -> secondSaw.incrementAndGet() }

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        pipeline.send(sampleRequest()).use { resp ->
            assertEquals(Status.OK, resp.status)
        }
        assertEquals(1, secondSaw.get())

        val vmeMonitor = Monitor.create()
        vmeMonitor.subscribe(CoreEvents.CALL_STARTED) { _, _ -> throw object : VirtualMachineError("fatal") {} }
        val vmePipeline = HttpPipeline.builder(okTransport()).install(vmeMonitor).build()
        assertFailsWith<VirtualMachineError> {
            vmePipeline.send(sampleRequest())
        }
    }

    @Test
    fun `synchronous re-entrant send inside subscriber drops nested events and clears guard afterward`() {
        val monitor = Monitor.create()
        val pipelineRef = AtomicReference<HttpPipeline?>(null)
        val seenPaths = ArrayList<String>()
        val nestedRuns = AtomicInteger(0)

        monitor.subscribe(CoreEvents.CALL_STARTED) { payload, _ ->
            seenPaths.add(payload.url)
            if (payload.url.endsWith("/outer")) {
                nestedRuns.incrementAndGet()
                val pipeline = pipelineRef.get()
                if (pipeline != null) {
                    pipeline.send(sampleRequest("/inner")).close()
                }
            }
        }

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        pipelineRef.set(pipeline)

        pipeline.send(sampleRequest("/outer")).close()
        assertEquals(1, nestedRuns.get())
        assertEquals(listOf("https://api.example/outer"), seenPaths)

        // Guard must be cleared in finally so subsequent calls on the same thread deliver normally.
        pipeline.send(sampleRequest("/after")).close()
        assertEquals(listOf("https://api.example/outer", "https://api.example/after"), seenPaths)
    }

    @Test
    fun `re-entrancy guard clears even when subscriber throws`() {
        val fakeSlf4j = RecordingSlf4jLogger(threshold = Level.WARN)
        val monitor = Monitor.createForTesting(ClientLogger.forTesting(fakeSlf4j))
        val calls = AtomicInteger(0)

        monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ ->
            if (calls.incrementAndGet() == 1) {
                error("fail first delivery")
            }
        }

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        pipeline.send(sampleRequest()).close()
        pipeline.send(sampleRequest()).close()
        assertEquals(2, calls.get())
    }

    @Test
    fun `subscribing and unsubscribing during delivery never deadlocks or corrupts active iteration`() {
        val monitor = Monitor.create()
        val log = ArrayList<String>()
        val selfSub = AtomicReference<Subscription?>(null)
        val siblingSub = AtomicReference<Subscription?>(null)

        selfSub.set(
            monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ ->
                log.add("self")
                selfSub.get()?.close()
                siblingSub.get()?.close()
                monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ -> log.add("added-during-delivery") }
            },
        )
        siblingSub.set(monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ -> log.add("sibling") })
        monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ -> log.add("survivor") }

        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        pipeline.send(sampleRequest()).close()
        assertEquals(listOf("self", "survivor"), log)

        log.clear()
        pipeline.send(sampleRequest()).close()
        assertEquals(listOf("survivor", "added-during-delivery"), log)
    }

    @Test
    fun `barrier-aligned concurrent subscribe and unsubscribe during delivery never corrupts across 10 runs`() {
        repeat(CONCURRENT_RACE_RUNS) {
            runConcurrentSubscribeUnsubscribeRound()
        }
    }

    private fun runConcurrentSubscribeUnsubscribeRound() {
        val monitor = Monitor.create()
        val pipeline = HttpPipeline.builder(okTransport()).install(monitor).build()
        val delivered = AtomicInteger(0)
        val errors = CopyOnWriteArrayList<Throwable>()
        val barrier = CyclicBarrier(CONCURRENT_THREADS)
        val pool = Executors.newFixedThreadPool(CONCURRENT_THREADS)
        try {
            val futures =
                (0 until CONCURRENT_THREADS).map { idx ->
                    pool.submit {
                        runRaceWorker(idx, barrier, monitor, pipeline, delivered, errors)
                    }
                }
            for (future in futures) {
                future.get(10, TimeUnit.SECONDS)
            }
            assertTrue(errors.isEmpty(), "Unexpected errors during concurrent delivery race: $errors")
            assertEquals("Monitor(subscribers=0)", monitor.toString())
        } finally {
            pool.shutdownNow()
        }
    }

    private fun runRaceWorker(
        workerIndex: Int,
        barrier: CyclicBarrier,
        monitor: Monitor,
        pipeline: HttpPipeline,
        delivered: AtomicInteger,
        errors: CopyOnWriteArrayList<Throwable>,
    ) {
        try {
            barrier.await(5, TimeUnit.SECONDS)
            if (workerIndex % 2 == 0) {
                repeat(RACE_ITERATIONS) {
                    pipeline.send(sampleRequest()).close()
                }
            } else {
                repeat(RACE_ITERATIONS) {
                    val sub = monitor.subscribe(CoreEvents.CALL_STARTED) { _, _ -> delivered.incrementAndGet() }
                    sub.close()
                }
            }
        } catch (t: Throwable) {
            errors.add(t)
        }
    }

    @Test
    fun `idle Monitor observes nothing and never reads pipeline clock without a deadline`() {
        val clockReads = AtomicInteger(0)
        val countingClock =
            object : Clock {
                override fun now(): Instant {
                    clockReads.incrementAndGet()
                    return Instant.EPOCH
                }

                override fun nanoTime(): Long {
                    clockReads.incrementAndGet()
                    return 0L
                }

                override fun sleep(duration: Duration) = Unit
            }

        val monitor = Monitor.create()
        val pipeline = HttpPipeline.builder(okTransport()).clock(countingClock).install(monitor).build()
        pipeline.send(sampleRequest()).close()
        assertEquals(0, clockReads.get(), "Idle Monitor must not read the clock when no deadline is set")

        val sub = monitor.subscribe(CoreEvents.CALL_FINISHED) { _, _ -> }
        sub.close()
        pipeline.send(sampleRequest()).close()
        assertEquals(0, clockReads.get(), "Monitor with all subscriptions closed must return to idle")
        assertFalse(monitor.toString().contains("subscribers=1"))
    }

    @Test
    fun `concurrent subscribe and close from many threads leave no subscriber behind`() {
        // Holds the thread-safety the class KDoc claims: with the lock removed, lost updates to the
        // subscriber table or count leave a stale subscriber or a wrong count.
        val monitor = Monitor.create()
        val pool = Executors.newFixedThreadPool(CONCURRENT_THREADS)
        try {
            val barrier = CyclicBarrier(CONCURRENT_THREADS)
            val futures =
                (0 until CONCURRENT_THREADS).map { worker ->
                    pool.submit {
                        barrier.await(5, TimeUnit.SECONDS)
                        val definition = if (worker % 2 == 0) CoreEvents.CALL_STARTED else CoreEvents.CALL_FINISHED
                        repeat(SUBSCRIBE_CLOSE_ITERATIONS) {
                            monitor.subscribe(definition) { _, _ -> }.close()
                        }
                    }
                }
            for (future in futures) {
                future.get(30, TimeUnit.SECONDS)
            }
            assertEquals("Monitor(subscribers=0)", monitor.toString())
        } finally {
            pool.shutdownNow()
        }
    }

    private companion object {
        private const val CONCURRENT_RACE_RUNS: Int = 10
        private const val SUBSCRIBE_CLOSE_ITERATIONS: Int = 20_000
        private const val CONCURRENT_THREADS: Int = 4
        private const val RACE_ITERATIONS: Int = 40
    }
}
