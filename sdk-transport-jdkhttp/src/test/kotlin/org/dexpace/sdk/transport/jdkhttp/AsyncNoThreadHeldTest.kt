/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.junit5.StartStop
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.io.OkioIoProvider
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Delayed
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies that an asynchronous call through [JdkHttpTransport] with hooks and a scheduler holds
 * no engine executor thread during retry backoff or while awaiting response headers
 * (design §10.4, `CALL-9`, `NFR-19`).
 *
 * Each phase is held open deterministically by the test (first via a [ManualScheduler] holding
 * the backoff task, then via a [Dispatcher] holding the second response's headers on a latch) so
 * a thread held only during one phase cannot slip between samples.
 */
class AsyncNoThreadHeldTest {
    @StartStop
    private val server = MockWebServer()

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun asyncCallHoldsNoExecutorThreadDuringBackoffOrHeaderWait() {
        val requestCount = AtomicInteger(0)
        val secondRequestReceived = CountDownLatch(1)
        val releaseSecondHeaders = CountDownLatch(1)
        server.dispatcher = retryThenHoldDispatcher(requestCount, secondRequestReceived, releaseSecondHeaders)

        val clock = FixedClock()
        val manualScheduler = ManualScheduler(clock)
        val scheduler = BlockingFutureScheduler(manualScheduler)
        val pool = newDaemonPool()
        val executor = CountingExecutor(pool)
        val requestHooks = AtomicInteger(0)
        val responseHooks = AtomicInteger(0)

        try {
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .build()
                .use { transport ->
                    val pipeline =
                        buildPipeline(transport, clock, scheduler, executor, requestHooks, responseHooks)
                    val future = pipeline.sendAsync(Request.get(server.url("/no-thread-held").toString()))

                    verifyBackoffPhaseHoldsNoThread(manualScheduler, executor, future)
                    assertTrue(manualScheduler.runNext(), "Expected backoff task to run")
                    verifyHeaderWaitPhaseHoldsNoThread(secondRequestReceived, executor, future)

                    releaseSecondHeaders.countDown()
                    future.get(FAILSAFE_WAIT_MS, TimeUnit.MILLISECONDS).use { response ->
                        assertEquals(200, response.status.code)
                        assertEquals("ok", response.body?.source()?.readUtf8())
                    }
                    assertEquals(0, manualScheduler.pendingCount)
                }
        } finally {
            releaseSecondHeaders.countDown()
            manualScheduler.close()
            shutdownPool(pool)
        }

        assertEquals(2, server.requestCount)
        assertEquals(2, requestHooks.get())
        assertEquals(2, responseHooks.get())
    }

    private fun buildPipeline(
        transport: JdkHttpTransport,
        clock: FixedClock,
        scheduler: ScheduledExecutorService,
        executor: Executor,
        requestHooks: AtomicInteger,
        responseHooks: AtomicInteger,
    ): HttpPipeline =
        // Install Retry explicitly so this test stays independent of builder defaults.
        HttpPipeline.builder(transport)
            .install(Retry.builder().build())
            .clock(clock)
            .scheduler(scheduler)
            .executor(executor)
            .onRequest(Position.ATTEMPT) { request, _ ->
                requestHooks.incrementAndGet()
                request
            }
            .onResponse(Position.ATTEMPT) { response, _ ->
                responseHooks.incrementAndGet()
                response
            }
            .build()

    private fun verifyBackoffPhaseHoldsNoThread(
        scheduler: ManualScheduler,
        executor: CountingExecutor,
        future: CompletableFuture<*>,
    ) {
        awaitCondition("backoff task queued") { scheduler.pendingCount == 1 }
        assertEquals(listOf(Duration.ofSeconds(1)), scheduler.recordedDelays)
        assertRunningCountStaysZero(executor, "backoff wait")
        assertFalse(future.isDone, "Call completed before backoff task ran")
    }

    private fun verifyHeaderWaitPhaseHoldsNoThread(
        secondRequestReceived: CountDownLatch,
        executor: CountingExecutor,
        future: CompletableFuture<*>,
    ) {
        assertTrue(
            secondRequestReceived.await(FAILSAFE_WAIT_MS, TimeUnit.MILLISECONDS),
            "Timed out waiting for second request to reach server",
        )
        assertRunningCountStaysZero(executor, "awaiting second response headers")
        assertFalse(future.isDone, "Call completed before second response headers were released")
    }

    private fun retryThenHoldDispatcher(
        requestCount: AtomicInteger,
        secondRequestReceived: CountDownLatch,
        releaseSecondHeaders: CountDownLatch,
    ): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (requestCount.incrementAndGet() == 1) {
                    return MockResponse.Builder()
                        .code(503)
                        .addHeader("Retry-After", "1")
                        .body("retry")
                        .build()
                }
                secondRequestReceived.countDown()
                val released =
                    try {
                        releaseSecondHeaders.await(FAILSAFE_WAIT_MS, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        false
                    }
                if (!released) {
                    return MockResponse.Builder().code(500).body("header latch timed out").build()
                }
                return MockResponse.Builder().code(200).body("ok").build()
            }
        }

    private fun newDaemonPool(): ExecutorService {
        val threadIndex = AtomicInteger(0)
        return Executors.newFixedThreadPool(EXECUTOR_THREADS) { runnable ->
            Thread(runnable, "async-no-thread-held-${threadIndex.incrementAndGet()}").apply {
                isDaemon = true
            }
        }
    }

    private fun shutdownPool(pool: ExecutorService) {
        pool.shutdownNow()
        pool.awaitTermination(FAILSAFE_WAIT_MS, TimeUnit.MILLISECONDS)
    }

    private fun awaitCondition(
        description: String,
        predicate: () -> Boolean,
    ) {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FAILSAFE_WAIT_MS)
        while (!predicate()) {
            if (System.nanoTime() >= deadlineNanos) {
                throw AssertionError("Timed out after $FAILSAFE_WAIT_MS ms waiting for: $description")
            }
            Thread.sleep(POLL_INTERVAL_MS)
        }
    }

    private fun assertRunningCountStaysZero(
        executor: CountingExecutor,
        phase: String,
    ) {
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(FAILSAFE_WAIT_MS)
        while (executor.runningCount != 0) {
            if (System.nanoTime() >= deadlineNanos) {
                throw AssertionError(
                    "Expected running task count to reach 0 during $phase within " +
                        "$FAILSAFE_WAIT_MS ms, but remained ${executor.runningCount}",
                )
            }
            Thread.sleep(POLL_INTERVAL_MS)
        }
        val holdUntilNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HOLD_ZERO_MS)
        while (System.nanoTime() < holdUntilNanos) {
            assertEquals(
                0,
                executor.runningCount,
                "Expected running task count to stay 0 during $phase",
            )
            Thread.sleep(POLL_INTERVAL_MS)
        }
    }

    private class CountingExecutor(
        private val delegate: Executor,
    ) : Executor {
        private val running = AtomicInteger(0)

        val runningCount: Int
            get() = running.get()

        override fun execute(command: Runnable) {
            delegate.execute {
                running.incrementAndGet()
                try {
                    command.run()
                } finally {
                    running.decrementAndGet()
                }
            }
        }
    }

    /**
     * Wraps [ManualScheduler] so returned [ScheduledFuture.get] calls block until the queued task
     * runs or is cancelled. [ManualScheduler]'s own future returns immediately, which would mask a
     * defect that blocks the engine thread on the scheduled backoff future.
     */
    private class BlockingFutureScheduler(
        private val delegate: ManualScheduler,
    ) : ScheduledExecutorService by delegate {
        override fun schedule(
            command: Runnable,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> {
            val done = CountDownLatch(1)
            val inner =
                delegate.schedule(
                    Runnable {
                        try {
                            command.run()
                        } finally {
                            done.countDown()
                        }
                    },
                    delay,
                    unit,
                )
            return BlockingScheduledFuture(inner, done)
        }
    }

    private class BlockingScheduledFuture(
        private val delegate: ScheduledFuture<*>,
        private val done: CountDownLatch,
    ) : ScheduledFuture<Any?> {
        override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
            val cancelled = delegate.cancel(mayInterruptIfRunning)
            if (cancelled) {
                done.countDown()
            }
            return cancelled
        }

        override fun isCancelled(): Boolean = delegate.isCancelled

        override fun isDone(): Boolean = delegate.isDone || done.count == 0L

        override fun get(): Any? {
            done.await()
            if (delegate.isCancelled) {
                throw CancellationException("Scheduled task cancelled")
            }
            return null
        }

        override fun get(
            timeout: Long,
            unit: TimeUnit,
        ): Any? {
            if (!done.await(timeout, unit)) {
                throw TimeoutException("Timed out waiting for scheduled task")
            }
            if (delegate.isCancelled) {
                throw CancellationException("Scheduled task cancelled")
            }
            return null
        }

        override fun getDelay(unit: TimeUnit): Long = delegate.getDelay(unit)

        override fun compareTo(other: Delayed): Int = delegate.compareTo(other)
    }

    private companion object {
        private const val EXECUTOR_THREADS = 2
        private const val POLL_INTERVAL_MS = 5L
        private const val HOLD_ZERO_MS = 200L
        private const val FAILSAFE_WAIT_MS = 5_000L
    }
}
