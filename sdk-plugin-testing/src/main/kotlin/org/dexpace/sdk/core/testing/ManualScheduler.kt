/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.Delayed
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe deterministic [ScheduledExecutorService] for testing async, time-dependent pipeline
 * code (retry backoff, deadlines) without real sleeps or background threads.
 *
 * Uses a [ReentrantLock] so tasks may be scheduled and cancelled safely from executor threads.
 * Cancelling a returned [ScheduledFuture] immediately removes the task from [pending] so
 * [pendingCount] drops to zero. When constructed with a coupled [ManualClock], running a task
 * advances the clock to the task's due time if the clock has not reached it yet.
 */
public class ManualScheduler
    @JvmOverloads
    public constructor(
        private val clock: ManualClock? = null,
    ) : ScheduledExecutorService {
        private val lock = ReentrantLock()
        private val pending: MutableList<ScheduledTask> = mutableListOf()
        private val ran: MutableList<Duration> = mutableListOf()
        private var seq: Long = 0L
        private var closed: Boolean = false

        /**
         * Every delay requested via [schedule], in submission order: already-run tasks first, then
         * still-pending tasks. Read-only snapshot.
         */
        public val recordedDelays: List<Duration>
            get() = lock.withLock { ran + pending.map { it.delay } }

        /** Number of live (uncancelled) tasks still queued and not yet run. */
        public val pendingCount: Int
            get() = lock.withLock { pending.size }

        /**
         * Runs queued tasks in due-time (then FIFO) order until the queue is empty, advancing a
         * coupled [ManualClock] to each task's due time. Bounded to prevent infinite re-schedule
         * loops.
         */
        public fun runAll() {
            var guard = 0
            while (true) {
                if (!runNext()) {
                    return
                }
                check(guard++ < MAX_DRAIN_ITERATIONS) {
                    "ManualScheduler.runAll exceeded $MAX_DRAIN_ITERATIONS iterations — likely an " +
                        "unbounded re-schedule loop"
                }
            }
        }

        /**
         * Runs every queued task whose due time is at or before the coupled [ManualClock]'s current
         * monotonic time. Returns the number of tasks executed.
         */
        public fun runDue(): Int {
            val c = requireNotNull(clock) { "runDue() requires a coupled ManualClock" }
            var executed = 0
            while (true) {
                val now = c.nanoTime()
                val next =
                    lock.withLock {
                        val idx = earliestDueIndexLocked()
                        if (idx < 0 || pending[idx].dueNanos > now) {
                            null
                        } else {
                            pending.removeAt(idx).also { ran.add(it.delay) }
                        }
                    } ?: break
                if (!next.cancelled) {
                    next.command.run()
                    executed++
                }
                check(executed < MAX_DRAIN_ITERATIONS) {
                    "ManualScheduler.runDue exceeded $MAX_DRAIN_ITERATIONS iterations"
                }
            }
            return executed
        }

        /**
         * Runs the earliest due queued task (FIFO on ties), advancing a coupled [ManualClock] to its
         * due time if needed. Returns `true` if a task was dequeued, `false` if the queue was empty.
         */
        public fun runNext(): Boolean {
            val task =
                lock.withLock {
                    val idx = earliestDueIndexLocked()
                    if (idx < 0) {
                        null
                    } else {
                        pending.removeAt(idx).also { ran.add(it.delay) }
                    }
                } ?: return false
            if (!task.cancelled) {
                clock?.advanceMonotonicTo(task.dueNanos)
                task.command.run()
            }
            return true
        }

        override fun schedule(
            command: Runnable,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> =
            lock.withLock {
                if (closed) {
                    throw RejectedExecutionException("ManualScheduler is closed")
                }
                val delayNanos = unit.toNanos(delay).coerceAtLeast(0L)
                val nowNanos = clock?.nanoTime() ?: 0L
                val dueNanos =
                    if (nowNanos > Long.MAX_VALUE - delayNanos) Long.MAX_VALUE else nowNanos + delayNanos
                val task =
                    ScheduledTask(
                        scheduler = this,
                        command = command,
                        delay = Duration.ofNanos(delayNanos),
                        dueNanos = dueNanos,
                        sequence = seq++,
                    )
                pending.add(task)
                task
            }

        /** Marks the scheduler closed and drops any queued tasks. */
        public fun close() {
            lock.withLock {
                closed = true
                pending.clear()
            }
        }

        override fun shutdown() {
            close()
        }

        override fun shutdownNow(): List<Runnable> =
            lock.withLock {
                val drained = pending.map { it.command }
                closed = true
                pending.clear()
                drained
            }

        override fun isShutdown(): Boolean = lock.withLock { closed }

        override fun isTerminated(): Boolean = lock.withLock { closed }

        override fun awaitTermination(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = lock.withLock { closed }

        @JvmSynthetic
        internal fun cancelTask(task: ScheduledTask): Boolean =
            lock.withLock {
                if (task.cancelled) {
                    return false
                }
                task.cancelled = true
                pending.remove(task)
                true
            }

        private fun earliestDueIndexLocked(): Int {
            if (pending.isEmpty()) {
                return -1
            }
            if (clock == null) {
                return 0
            }
            var bestIdx = 0
            var best = pending[0]
            for (i in 1 until pending.size) {
                val cand = pending[i]
                if (cand.dueNanos < best.dueNanos ||
                    (cand.dueNanos == best.dueNanos && cand.sequence < best.sequence)
                ) {
                    bestIdx = i
                    best = cand
                }
            }
            return bestIdx
        }

        // -- Unused ScheduledExecutorService surface --------------------------------------------

        override fun <V : Any?> schedule(
            callable: Callable<V>,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<V> = unsupported()

        override fun scheduleAtFixedRate(
            command: Runnable,
            initialDelay: Long,
            period: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = unsupported()

        override fun scheduleWithFixedDelay(
            command: Runnable,
            initialDelay: Long,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = unsupported()

        override fun execute(command: Runnable) {
            command.run()
        }

        override fun <T : Any?> submit(task: Callable<T>): java.util.concurrent.Future<T> = unsupported()

        override fun <T : Any?> submit(
            task: Runnable,
            result: T,
        ): java.util.concurrent.Future<T> = unsupported()

        override fun submit(task: Runnable): java.util.concurrent.Future<*> = unsupported()

        override fun <T : Any?> invokeAll(
            tasks: MutableCollection<out Callable<T>>,
        ): MutableList<java.util.concurrent.Future<T>> = unsupported()

        override fun <T : Any?> invokeAll(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): MutableList<java.util.concurrent.Future<T>> = unsupported()

        override fun <T : Any?> invokeAny(tasks: MutableCollection<out Callable<T>>): T = unsupported()

        override fun <T : Any?> invokeAny(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): T = unsupported()

        private fun unsupported(): Nothing =
            throw UnsupportedOperationException("ManualScheduler only supports schedule(Runnable, delay, unit)")

        internal class ScheduledTask(
            private val scheduler: ManualScheduler,
            val command: Runnable,
            val delay: Duration,
            val dueNanos: Long,
            val sequence: Long,
        ) : ScheduledFuture<Any?> {
            @Volatile
            var cancelled: Boolean = false

            override fun cancel(mayInterruptIfRunning: Boolean): Boolean = scheduler.cancelTask(this)

            override fun isCancelled(): Boolean = cancelled

            override fun isDone(): Boolean = cancelled

            override fun get(): Any? = null

            override fun get(
                timeout: Long,
                unit: TimeUnit,
            ): Any? = null

            override fun getDelay(unit: TimeUnit): Long = unit.convert(delay.toNanos(), TimeUnit.NANOSECONDS)

            override fun compareTo(other: Delayed): Int =
                getDelay(TimeUnit.NANOSECONDS).compareTo(other.getDelay(TimeUnit.NANOSECONDS))
        }

        private companion object {
            private const val MAX_DRAIN_ITERATIONS = 100_000
        }
    }
