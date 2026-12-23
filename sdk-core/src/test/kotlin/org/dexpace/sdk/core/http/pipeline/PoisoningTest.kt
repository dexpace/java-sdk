/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PoisoningTest {
    private val sampleReq = TestExecutors.sampleRequest("/poison")

    @Test
    fun `deterministic interceptor swallowing cancel interrupt leaves pooled thread clean across 10 runs`() {
        val queue = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        val running = AtomicBoolean(true)
        val worker =
            Thread(
                {
                    while (running.get() || !queue.isEmpty()) {
                        val task = queue.poll()
                        if (task != null) {
                            task.run()
                        } else {
                            Thread.yield()
                        }
                    }
                },
                "poison-sentinel-worker",
            ).apply {
                isDaemon = true
                start()
            }
        val pool = Executor { task -> queue.add(task) }
        try {
            repeat(DETERMINISTIC_RUNS) { run ->
                val entered = CountDownLatch(1)
                val release = CountDownLatch(1)
                val sawInterrupt = AtomicBoolean(false)
                val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .executor(pool)
                        .intercept(Position.CALL) { req, _ ->
                            entered.countDown()
                            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
                            while (
                                !Thread.currentThread().isInterrupted &&
                                release.count > 0L &&
                                System.nanoTime() - deadlineNanos < 0L
                            ) {
                                Thread.yield()
                            }
                            sawInterrupt.set(Thread.currentThread().isInterrupted)
                            // Swallow the interrupt without clearing it and return a response.
                            TestExecutors.okResponse(req)
                        }
                        .build()

                val future = pipeline.sendAsync(sampleReq)
                assertTrue(entered.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
                assertTrue(future.cancel(false))

                val sentinelInterrupted = AtomicBoolean(true)
                val sentinelDone = CountDownLatch(1)
                pool.execute {
                    sentinelInterrupted.set(Thread.currentThread().isInterrupted)
                    Thread.interrupted()
                    sentinelDone.countDown()
                }
                release.countDown()
                assertTrue(sentinelDone.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
                assertTrue(sawInterrupt.get(), "run $run: interceptor must observe cancel interrupt")
                assertFalse(sentinelInterrupted.get(), "run $run: pooled thread must not be poisoned")
            }
        } finally {
            running.set(false)
            worker.join(TimeUnit.SECONDS.toMillis(FAILSAFE_SECONDS))
        }
    }

    @Test
    fun `race between region exit and cancel never poisons pooled thread across 100000 races`() {
        val worker = Executors.newSingleThreadExecutor()
        try {
            val races = RACE_COUNT
            for (i in 0 until races) {
                val call = Call(Call.nextId(), RequestOptions.EMPTY, Clock.SYSTEM)
                val barrier = CyclicBarrier(2)
                val poisoned = AtomicBoolean(false)
                val taskDone = CountDownLatch(1)
                worker.execute {
                    BlockingRegions.run(call, checkSyncInterrupt = false) {
                        barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                    }
                    // Immediately check flag after leaving outermost region (as next pooled task would).
                    poisoned.set(Thread.currentThread().isInterrupted)
                    Thread.interrupted()
                    taskDone.countDown()
                }
                barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                call.cancel(byDeadline = false)
                assertTrue(taskDone.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
                assertFalse(poisoned.get(), "pooled thread poisoned at race $i")
            }
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun `converse shutdownNow interrupt not delivered by Call cancel survives region exit`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val entered = CountDownLatch(1)
            val flagAfterRegion = AtomicBoolean(false)
            val finished = CountDownLatch(1)
            val call = Call(Call.nextId(), RequestOptions.EMPTY, Clock.SYSTEM)
            pool.execute {
                try {
                    BlockingRegions.run(call, checkSyncInterrupt = false) {
                        entered.countDown()
                        // Cannot await() a latch here because await() clears the interrupt flag on
                        // InterruptedException; bound the spin with the failsafe deadline instead.
                        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
                        while (!Thread.currentThread().isInterrupted && System.nanoTime() - deadlineNanos < 0L) {
                            Thread.yield()
                        }
                    }
                    flagAfterRegion.set(Thread.currentThread().isInterrupted)
                } finally {
                    Thread.interrupted()
                    finished.countDown()
                }
            }
            assertTrue(entered.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
            pool.shutdownNow()
            assertTrue(finished.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
            assertTrue(flagAfterRegion.get(), "executor shutdownNow interrupt must survive region exit")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `converse prior interrupt flag on worker survives concurrent cancel during blocking interceptor`() {
        val workerError = AtomicReference<Throwable?>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val flagAfterTask = AtomicBoolean(false)
        val taskDone = CountDownLatch(1)
        val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }

        // Custom single-thread executor that sets its worker's interrupt flag before running the task
        // and never clears it itself (SD-27: delivered means "found clear and set").
        val customExecutor =
            Executor { task ->
                val t =
                    Thread {
                        try {
                            Thread.currentThread().interrupt()
                            task.run()
                            flagAfterTask.set(Thread.currentThread().isInterrupted)
                        } catch (e: Throwable) {
                            workerError.set(e)
                        } finally {
                            Thread.interrupted()
                            taskDone.countDown()
                        }
                    }
                t.isDaemon = true
                t.start()
            }

        val pipeline =
            HttpPipeline.builder(transport)
                .executor(customExecutor)
                .intercept(Position.CALL) { req, _ ->
                    entered.countDown()
                    val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
                    while (release.count > 0L && System.nanoTime() - deadlineNanos < 0L) {
                        Thread.yield()
                    }
                    TestExecutors.okResponse(req)
                }
                .build()

        val future = pipeline.sendAsync(sampleReq)
        assertTrue(entered.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        assertTrue(future.cancel(true))
        release.countDown()
        assertTrue(taskDone.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        assertTrue(workerError.get() == null, "unexpected worker error: ${workerError.get()}")
        assertTrue(flagAfterTask.get(), "pre-existing worker interrupt flag must survive cancel")
    }

    companion object {
        private const val DETERMINISTIC_RUNS = 10
        private const val RACE_COUNT = 100_000
        private const val FAILSAFE_SECONDS = 10L
    }
}
