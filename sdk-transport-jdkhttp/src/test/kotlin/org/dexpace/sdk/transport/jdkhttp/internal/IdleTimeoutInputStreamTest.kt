/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Delayed
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Deterministic concurrency and fast-path tests for [IdleTimeoutInputStream] (SD-104):
 * - 1,000 × 10 barrier races between `read` returning and the armed timeout task running;
 * - stale read-N task starting after read N+1 is armed must not close the stream before read N+1's
 *   own deadline (kills the "check an armed flag only" plant);
 * - positive `available()` skips scheduling, zero `available()` schedules one task (kills the
 *   "arm every read" plant).
 */
class IdleTimeoutInputStreamTest {
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun `available positive skips scheduling and available zero schedules one task`() {
        val scheduledCount = AtomicInteger(0)
        val scheduler = RecordingScheduler(scheduledCount)
        val availableNow = AtomicInteger(4)
        val stub =
            object : InputStream() {
                override fun available(): Int = availableNow.get()

                override fun read(): Int = 'A'.code
            }
        val stream = IdleTimeoutInputStream(stub, TimeUnit.SECONDS.toNanos(1), scheduler)

        assertEquals('A'.code, stream.read())
        assertEquals(0, scheduledCount.get(), "available() > 0 must not schedule a watchdog task")

        availableNow.set(0)
        assertEquals('A'.code, stream.read())
        assertEquals(1, scheduledCount.get(), "available() == 0 must schedule exactly one watchdog task")
    }

    /**
     * The JDK's body stream answers `1` from `available()` for a queued buffer it has not looked into,
     * so also for an empty HTTP/2 DATA frame, whose read then waits for the next one.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun `a read that blocks although one byte was reported available still times out`() {
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val closed = CountDownLatch(1)
            val stub =
                object : InputStream() {
                    override fun available(): Int = 1

                    override fun read(): Int {
                        if (!closed.await(5, TimeUnit.SECONDS)) {
                            throw AssertionError("IdleTimeoutInputStream did not close blocked stream within 5 s")
                        }
                        throw IOException("closed")
                    }

                    override fun close() {
                        closed.countDown()
                    }
                }
            val stream = IdleTimeoutInputStream(stub, TimeUnit.MILLISECONDS.toNanos(50), scheduler)
            val failure = runCatching { stream.read() }.exceptionOrNull()
            assertInstanceOf(NetworkException::class.java, failure)
            assertInstanceOf(SocketTimeoutException::class.java, failure?.cause)
        } finally {
            scheduler.shutdownNow()
        }
    }

    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun `stale task from read N running during read N plus 1 does not close the stream`() {
        val clockNanos = AtomicLong(1_000_000L)
        val capturedTasks = mutableListOf<Runnable>()
        val scheduler = CapturingScheduler(capturedTasks)
        val closed = AtomicBoolean(false)
        val readIndex = AtomicInteger(0)
        val read2Entered = CountDownLatch(1)
        val allowRead2Return = CountDownLatch(1)

        val stub =
            object : InputStream() {
                override fun available(): Int = 0

                override fun read(): Int {
                    if (closed.get()) {
                        throw IOException("closed")
                    }
                    val idx = readIndex.incrementAndGet()
                    if (idx == 2) {
                        read2Entered.countDown()
                        allowRead2Return.await(5, TimeUnit.SECONDS)
                        if (closed.get()) {
                            throw IOException("closed")
                        }
                    }
                    return 'x'.code
                }

                override fun close() {
                    closed.set(true)
                }
            }

        val timeoutNanos = TimeUnit.SECONDS.toNanos(1)
        val stream = IdleTimeoutInputStream(stub, timeoutNanos, scheduler) { clockNanos.get() }

        // Read 1 completes normally at t = 1ms; its task was scheduled (and started before cancel).
        assertEquals('x'.code, stream.read())
        assertEquals(1, capturedTasks.size)
        val staleTaskFromRead1 = capturedTasks[0]

        // Advance time by 500ms, then start Read 2 on another thread (deadline_2 = 1501ms).
        clockNanos.addAndGet(TimeUnit.MILLISECONDS.toNanos(500))
        val read2Result = AtomicReference<Result<Int>>()
        val reader =
            Thread {
                read2Result.set(runCatching { stream.read() })
            }
        reader.start()
        assertTrue(read2Entered.await(5, TimeUnit.SECONDS))

        // Read 1's stale task runs at t = 501ms while Read 2 is armed (deadline_2 = 1501ms).
        staleTaskFromRead1.run()
        assertFalse(closed.get(), "stale task from read 1 must not close stream before read 2's deadline")

        allowRead2Return.countDown()
        reader.join(5_000L)
        assertEquals('x'.code, read2Result.get().getOrThrow())
        assertFalse(closed.get(), "stream must remain open after read 2 returns")
    }

    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun `sentinel deadline collision fires on time and zero-len read validates bounds`() {
        val noopStream =
            IdleTimeoutInputStream(
                object : InputStream() {
                    override fun read(): Int = -1
                },
                1_000L,
                BaseNoopScheduler(),
            )
        var threwIobe = false
        try {
            noopStream.read(ByteArray(4), -1, 0)
        } catch (_: IndexOutOfBoundsException) {
            threwIobe = true
        }
        assertTrue(threwIobe, "read(b, -1, 0) must throw IndexOutOfBoundsException")

        val closed = AtomicBoolean(false)
        val clock = AtomicLong(Long.MIN_VALUE - 10L)
        val tasks = mutableListOf<Runnable>()
        val stub =
            object : InputStream() {
                override fun available(): Int = 0

                override fun read(): Int {
                    clock.set(Long.MIN_VALUE)
                    tasks.single().run()
                    return if (closed.get()) throw IOException("closed") else 'a'.code
                }

                override fun close() {
                    closed.set(true)
                }
            }
        val stream = IdleTimeoutInputStream(stub, 10L, CapturingScheduler(tasks)) { clock.get() }
        var timedOut = false
        try {
            stream.read()
        } catch (_: NetworkException) {
            timedOut = true
        }
        assertTrue(timedOut && closed.get(), "sentinel deadline collision must still fire at t0 + timeoutNanos")
    }

    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun `throwing scheduler schedule resets armedDeadline so subsequent reads arm`() {
        val attempts = AtomicInteger(0)
        val flakyScheduler =
            object : BaseNoopScheduler() {
                override fun schedule(
                    command: Runnable,
                    delay: Long,
                    unit: TimeUnit,
                ): ScheduledFuture<*> {
                    if (attempts.incrementAndGet() == 1) {
                        throw IllegalStateException("schedule failed")
                    }
                    return NoopScheduledFuture()
                }
            }
        val okStub =
            object : InputStream() {
                override fun available(): Int = 0

                override fun read(): Int = 'k'.code
            }
        val flakyStream = IdleTimeoutInputStream(okStub, 1_000L, flakyScheduler)
        var scheduleThrew = false
        try {
            flakyStream.read()
        } catch (_: IllegalStateException) {
            scheduleThrew = true
        }
        assertTrue(scheduleThrew)
        assertEquals('k'.code, flakyStream.read())
        assertEquals(2, attempts.get(), "second read must re-arm after first schedule() threw")
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `read returning on barrier with armed task yields either open data or timeout never raw closed IO`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            repeat(10) {
                repeat(1_000) {
                    runSingleBarrierRace(pool)
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun runSingleBarrierRace(pool: java.util.concurrent.ExecutorService) {
        val now = AtomicLong(0L)
        val barrier = CyclicBarrier(2)
        val closed = AtomicBoolean(false)
        val timeoutNanos = 100L
        val taskFuture = AtomicReference<Future<*>?>()

        val scheduler =
            object : BaseNoopScheduler() {
                override fun schedule(
                    command: Runnable,
                    delay: Long,
                    unit: TimeUnit,
                ): ScheduledFuture<*> {
                    taskFuture.set(
                        pool.submit {
                            barrier.await(5, TimeUnit.SECONDS)
                            now.set(timeoutNanos)
                            command.run()
                        },
                    )
                    return NoopScheduledFuture()
                }
            }

        val stub =
            object : InputStream() {
                override fun available(): Int = 0

                override fun read(): Int {
                    barrier.await(5, TimeUnit.SECONDS)
                    return if (closed.get()) throw IOException("closed") else 'z'.code
                }

                override fun close() {
                    closed.set(true)
                }
            }

        val stream = IdleTimeoutInputStream(stub, timeoutNanos, scheduler) { now.get() }
        try {
            val value = stream.read()
            taskFuture.get()?.get(5, TimeUnit.SECONDS)
            assertEquals('z'.code, value)
            assertFalse(closed.get(), "returning data must leave stream open even after task finishes")
        } catch (e: NetworkException) {
            taskFuture.get()?.get(5, TimeUnit.SECONDS)
            assertTrue(e.isRetryable)
            assertInstanceOf(SocketTimeoutException::class.java, e.cause)
            assertTrue(closed.get(), "timed-out read must have closed delegate")
        }
    }

    private class RecordingScheduler(
        private val count: AtomicInteger,
    ) : BaseNoopScheduler() {
        override fun schedule(
            command: Runnable,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> {
            count.incrementAndGet()
            return NoopScheduledFuture()
        }
    }

    private class CapturingScheduler(
        private val tasks: MutableList<Runnable>,
    ) : BaseNoopScheduler() {
        override fun schedule(
            command: Runnable,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> {
            tasks.add(command)
            return NoopScheduledFuture()
        }
    }

    private open class BaseNoopScheduler : ScheduledExecutorService {
        override fun schedule(
            command: Runnable,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = NoopScheduledFuture()

        override fun <V : Any?> schedule(
            callable: Callable<V>,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<V> = throw UnsupportedOperationException()

        override fun scheduleAtFixedRate(
            command: Runnable,
            initialDelay: Long,
            period: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = throw UnsupportedOperationException()

        override fun scheduleWithFixedDelay(
            command: Runnable,
            initialDelay: Long,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = throw UnsupportedOperationException()

        override fun shutdown() {}

        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

        override fun isShutdown(): Boolean = false

        override fun isTerminated(): Boolean = false

        override fun awaitTermination(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = true

        override fun <T : Any?> submit(task: Callable<T>): Future<T> = throw UnsupportedOperationException()

        override fun <T : Any?> submit(
            task: Runnable,
            result: T,
        ): Future<T> = throw UnsupportedOperationException()

        override fun submit(task: Runnable): Future<*> = throw UnsupportedOperationException()

        override fun <T : Any?> invokeAll(tasks: MutableCollection<out Callable<T>>): MutableList<Future<T>> =
            throw UnsupportedOperationException()

        override fun <T : Any?> invokeAll(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): MutableList<Future<T>> = throw UnsupportedOperationException()

        override fun <T : Any?> invokeAny(tasks: MutableCollection<out Callable<T>>): T =
            throw UnsupportedOperationException()

        override fun <T : Any?> invokeAny(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): T = throw UnsupportedOperationException()

        override fun execute(command: Runnable) = command.run()
    }

    private class NoopScheduledFuture : ScheduledFuture<Any?> {
        private val cancelled = AtomicBoolean(false)

        override fun getDelay(unit: TimeUnit): Long = 0L

        override fun compareTo(other: Delayed): Int = 0

        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = cancelled.compareAndSet(false, true)

        override fun isCancelled(): Boolean = cancelled.get()

        override fun isDone(): Boolean = cancelled.get()

        override fun get(): Any? = null

        override fun get(
            timeout: Long,
            unit: TimeUnit,
        ): Any? = null
    }
}
