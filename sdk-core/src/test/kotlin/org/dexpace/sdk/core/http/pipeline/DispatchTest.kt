/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DispatchTest {
    private val sampleReq = TestExecutors.sampleRequest("/dispatch")

    @Test
    fun `pool executor keeps all hooks and interceptors off transport and scheduler threads`() {
        val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "sdk-worker-pool") }
        val transportPool = Executors.newSingleThreadExecutor { r -> Thread(r, "transport-io-thread") }
        val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "scheduler-timer-thread") }
        try {
            val recorded = CopyOnWriteArrayList<String>()
            val pipeline = buildDispatchPipeline(pool, transportPool, scheduler, recorded)
            pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()

            assertTrue(recorded.isNotEmpty(), "expected hooks and slot to record threads")
            for (entry in recorded) {
                assertFalse(entry.contains("transport-io-thread"), "hook ran on transport thread: $entry")
                assertFalse(entry.contains("scheduler-timer-thread"), "hook ran on scheduler thread: $entry")
                assertTrue(entry.contains("sdk-worker-pool"), "expected pool worker thread, got: $entry")
            }
        } finally {
            pool.shutdownNow()
            transportPool.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun `virtual thread executor keeps all hooks off transport and scheduler threads`() {
        val vtExecutor = TestExecutors.virtualThreadExecutorOrNull()
        assumeTrue(vtExecutor != null, "Virtual threads require JDK 21+")
        val transportPool = Executors.newSingleThreadExecutor { r -> Thread(r, "vt-transport-thread") }
        val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "vt-scheduler-thread") }
        try {
            val recorded = CopyOnWriteArrayList<Thread>()
            val transport =
                FakeHttpTransport(nonBlocking = true).enqueueHandler { req, _ ->
                    val stage = CompletableFuture<Response>()
                    transportPool.execute { stage.complete(TestExecutors.okResponse(req)) }
                    stage
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .executor(vtExecutor!!)
                    .scheduler(scheduler)
                    .withSlot(SlotKind.RETRY, delaySlot(Duration.ofMillis(10)) { recorded.add(Thread.currentThread()) })
                    .onRequest(Position.CALL) { req, _ ->
                        recorded.add(Thread.currentThread())
                        req
                    }
                    .onResponse(Position.CALL) { resp, _ ->
                        recorded.add(Thread.currentThread())
                        resp
                    }
                    .build()

            pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()
            assertEquals(3, recorded.size)
            for (t in recorded) {
                assertTrue(TestExecutors.isVirtualThread(t), "expected virtual thread, got ${t.name}")
                assertFalse(t.name.startsWith("vt-transport"), "ran on transport thread")
                assertFalse(t.name.startsWith("vt-scheduler"), "ran on scheduler thread")
            }
        } finally {
            vtExecutor?.shutdownNow()
            transportPool.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun `direct executor routes every resumption through Executor execute`() {
        val executeCount = AtomicInteger(0)
        val inExecute = ThreadLocal.withInitial { false }
        val direct =
            Executor { task ->
                executeCount.incrementAndGet()
                val prev = inExecute.get()
                inExecute.set(true)
                try {
                    task.run()
                } finally {
                    inExecute.set(prev)
                }
            }
        val transportPool = Executors.newSingleThreadExecutor { r -> Thread(r, "direct-transport") }
        val scheduler = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "direct-scheduler") }
        try {
            val sawInsideExecute = CopyOnWriteArrayList<Boolean>()
            val transport =
                FakeHttpTransport(nonBlocking = true).enqueueHandler { req, _ ->
                    val stage = CompletableFuture<Response>()
                    transportPool.execute {
                        // Complete only once the engine waits on the stage: one already done when the
                        // engine looks continues inline, so the count below would depend on the schedule.
                        // Polling numberOfDependents is required here (#606) because no test hook runs
                        // when the engine attaches a continuation without coupling to one stage method.
                        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
                        while (stage.numberOfDependents == 0) {
                            if (System.nanoTime() - deadlineNanos >= 0L) {
                                stage.completeExceptionally(
                                    AssertionError("Timed out waiting for engine to attach a dependent to stage"),
                                )
                                return@execute
                            }
                            Thread.sleep(1)
                        }
                        stage.complete(TestExecutors.okResponse(req))
                    }
                    stage
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .executor(direct)
                    .scheduler(scheduler)
                    .withSlot(SlotKind.RETRY, delaySlot(Duration.ofMillis(5)) { sawInsideExecute.add(inExecute.get()) })
                    .onRequest(Position.CALL) { req, _ ->
                        sawInsideExecute.add(inExecute.get())
                        req
                    }
                    .onResponse(Position.CALL) { resp, _ ->
                        sawInsideExecute.add(inExecute.get())
                        resp
                    }
                    .build()

            pipeline.sendAsync(sampleReq).get(OUTER_FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
            assertTrue(executeCount.get() >= 3, "expected start + delay + transport resumptions via execute()")
            assertTrue(sawInsideExecute.all { it }, "every hook/resumption must run inside Executor.execute()")
        } finally {
            transportPool.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun `blocking interceptor holds exactly one executor thread for downstream duration`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val interceptorThread = AtomicReference<Thread>()
            val downstreamThread = AtomicReference<Thread>()
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    downstreamThread.set(Thread.currentThread())
                    TestExecutors.okResponse(req)
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain ->
                        interceptorThread.set(Thread.currentThread())
                        entered.countDown()
                        assertTrue(release.await(5, TimeUnit.SECONDS))
                        chain.proceed(req)
                    }
                    .build()

            val future = pipeline.sendAsync(sampleReq)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val probeRan = CountDownLatch(1)
            pool.execute { probeRan.countDown() }
            assertTrue(probeRan.await(5, TimeUnit.SECONDS), "second pool thread must remain free")
            release.countDown()
            future.get(5, TimeUnit.SECONDS).close()
            assertEquals(interceptorThread.get(), downstreamThread.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `failure hook on async transport failure runs on pool worker not transport thread`() {
        val pool = Executors.newSingleThreadExecutor { r -> Thread(r, "failure-worker") }
        val transportPool = Executors.newSingleThreadExecutor { r -> Thread(r, "failure-transport") }
        try {
            val hookThread = AtomicReference<String>()
            val transport =
                FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ ->
                    val stage = CompletableFuture<Response>()
                    transportPool.execute { stage.completeExceptionally(IOException("boom")) }
                    stage
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .executor(pool)
                    .onFailure(Position.CALL) { err, _ ->
                        hookThread.set(Thread.currentThread().name)
                        err
                    }
                    .build()

            val future = pipeline.sendAsync(sampleReq)
            runCatching { future.get(5, TimeUnit.SECONDS) }
            assertEquals("failure-worker", hookThread.get())
        } finally {
            pool.shutdownNow()
            transportPool.shutdownNow()
        }
    }

    private fun buildDispatchPipeline(
        pool: Executor,
        transportPool: Executor,
        scheduler: ScheduledExecutorService,
        recorded: MutableList<String>,
    ): HttpPipeline {
        val transport =
            FakeHttpTransport(nonBlocking = true).enqueueHandler { req, _ ->
                val stage = CompletableFuture<Response>()
                transportPool.execute { stage.complete(TestExecutors.okResponse(req)) }
                stage
            }
        return HttpPipeline.builder(transport)
            .remove(Retry.ID)
            .executor(pool)
            .scheduler(scheduler)
            .addEventSink(
                object : EventSink {
                    override fun observes(definition: EventDefinition<*>): Boolean = true

                    override fun <T : Any> accept(
                        definition: EventDefinition<T>,
                        payload: T,
                        callId: Long,
                    ) {
                        recorded.add("event:${definition.name}:" + Thread.currentThread().name)
                    }
                },
            )
            .withSlot(
                SlotKind.RETRY,
                delaySlot(Duration.ofMillis(10)) { recorded.add("delay:" + Thread.currentThread().name) },
            )
            .onRequest(Position.CALL) { req, _ ->
                recorded.add("req:" + Thread.currentThread().name)
                req
            }
            .onResponse(Position.CALL) { resp, _ ->
                recorded.add("resp:" + Thread.currentThread().name)
                resp
            }
            .build()
    }

    private fun delaySlot(
        duration: Duration,
        afterDelay: () -> Unit,
    ): SlotStage =
        object : SlotStage {
            override val description: String = "test-delay"

            override suspend fun execute(
                call: Call,
                request: Request,
                chainAttributes: ChainAttributes?,
                nextStage: Int,
            ): Response {
                Suspensions.delay(call, duration)
                afterDelay()
                return call.descend(nextStage, request, chainAttributes)
            }
        }

    private companion object {
        const val FAILSAFE_SECONDS = 10L
        const val OUTER_FAILSAFE_SECONDS = 15L
    }
}
