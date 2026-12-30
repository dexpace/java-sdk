/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.testing.ManualClock
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CallTest {
    @Test
    fun `NONE has id 0, no deadlines, and no-op abort registration`() {
        val none = Call.NONE
        assertEquals(0L, none.id)
        assertEquals(RequestOptions.EMPTY, none.options)
        assertEquals(1, none.attempt)
        assertEquals(0, none.hop)
        assertFalse(none.isCancelled)
        assertNull(none.remainingTime())

        val invoked = AtomicInteger(0)
        none.onAbort { invoked.incrementAndGet() }
        assertFalse(none.cancel())
        assertEquals(0, invoked.get())
    }

    @Test
    fun `id is positive and distinct across 64 concurrent calls`() {
        val count = 64
        val barrier = CyclicBarrier(count)
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures =
                (0 until count).map {
                    pool.submit(
                        Callable {
                            val clock = ManualClock()
                            // First wave uses barrier when pool permits; call creation itself is concurrent across 8 threads.
                            val call = Call(id = Call.nextId(), options = RequestOptions.EMPTY, clock = clock)
                            call.id
                        },
                    )
                }
            val ids = futures.map { it.get(5, TimeUnit.SECONDS) }.toSet()
            assertEquals(count, ids.size, "expected 64 unique ids")
            assertTrue(ids.all { it > 0L }, "all live call ids must be positive")
            barrier.reset()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `deadline arithmetic covers timeout, attemptTimeout, min, 1ns, overflow, and post-expiry`() {
        val clock = ManualClock()
        // No deadline -> clock never read
        val noTimeout = Call(Call.nextId(), RequestOptions.EMPTY, clock)
        assertNull(noTimeout.remainingTime())
        assertEquals(0L, clock.readCount, "no-deadline call must not read the clock")

        // timeout alone
        val timeoutOnly =
            Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(10)).build(), clock)
        assertEquals(Duration.ofSeconds(10), timeoutOnly.remainingTime())
        clock.advance(Duration.ofSeconds(4))
        assertEquals(Duration.ofSeconds(6), timeoutOnly.remainingTime())
        clock.advance(Duration.ofSeconds(10))
        assertEquals(Duration.ZERO, timeoutOnly.remainingTime(), "remaining must never be negative")

        // attemptTimeout alone
        val attemptClock = ManualClock()
        val attemptOnly =
            Call(Call.nextId(), RequestOptions.builder().attemptTimeout(Duration.ofSeconds(3)).build(), attemptClock)
        assertNull(attemptOnly.remainingTime(), "attempt deadline is not in force before startAttemptDeadline")
        attemptOnly.startAttemptDeadline()
        assertEquals(Duration.ofSeconds(3), attemptOnly.remainingTime())
        attemptClock.advance(Duration.ofSeconds(1))
        assertEquals(Duration.ofSeconds(2), attemptOnly.remainingTime())
        attemptOnly.stopAttemptDeadline()
        assertNull(attemptOnly.remainingTime(), "attempt deadline clears on stopAttemptDeadline")

        // Both set: smaller wins
        val bothClock = ManualClock()
        val both =
            Call(
                Call.nextId(),
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(10))
                    .attemptTimeout(Duration.ofSeconds(2))
                    .build(),
                bothClock,
            )
        both.startAttemptDeadline()
        assertEquals(Duration.ofSeconds(2), both.remainingTime())
        both.stopAttemptDeadline()
        bothClock.advance(Duration.ofSeconds(9))
        both.startAttemptDeadline()
        // Call deadline has 1s left, attempt deadline has 2s -> call deadline (1s) wins
        assertEquals(Duration.ofSeconds(1), both.remainingTime())

        // 1 ns timeout
        val nanoClock = ManualClock()
        val oneNano = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofNanos(1)).build(), nanoClock)
        assertEquals(Duration.ofNanos(1), oneNano.remainingTime())
        nanoClock.advance(Duration.ofNanos(1))
        assertEquals(Duration.ZERO, oneNano.remainingTime())

        // The platform's largest duration sets no call or attempt deadline at any clock reading,
        // one below zero included, where adding it would wrap around.
        for (seconds in listOf(0L, -5L)) {
            val clock = ManualClock().apply { current = current.plusSeconds(seconds) }
            val reading = clock.nanoTime()
            val largest = Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L)
            assertNull(Call(Call.nextId(), RequestOptions.builder().timeout(largest).build(), clock).remainingTime())
            val attempt = Call(Call.nextId(), RequestOptions.builder().attemptTimeout(largest).build(), clock)
            attempt.startAttemptDeadline()
            assertNull(attempt.remainingTime(), "an attempt deadline at clock reading $reading")
        }
    }

    @Test
    fun `bound call inherits parent call and attempt deadlines without collapsing them`() {
        val clock = ManualClock()
        val parent =
            Call(
                Call.nextId(),
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(60))
                    .attemptTimeout(Duration.ofSeconds(2))
                    .build(),
                clock,
            )
        parent.startAttemptDeadline()
        val child = Call(Call.nextId(), RequestOptions.EMPTY, clock, parent = parent)

        assertEquals(Duration.ofSeconds(2), child.remainingTime())
        clock.advance(Duration.ofSeconds(3))
        // Parent's attempt deadline passed with 57s of call deadline left -> retryable NetworkException
        val ex = assertFailsWith<NetworkException> { child.checkFlagsAndDeadlines() }
        assertTrue(ex.isRetryable)

        clock.advance(Duration.ofSeconds(60))
        // Parent's call deadline passed -> DeadlineExceededException
        assertFailsWith<DeadlineExceededException> { child.checkFlagsAndDeadlines() }
    }

    @Test
    fun `onAbort runs registered hooks once, tolerates throws, and runs late hooks immediately`() {
        val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
        val first = AtomicInteger(0)
        val second = AtomicInteger(0)
        val late = AtomicInteger(0)

        call.onAbort {
            first.incrementAndGet()
            error("boom in abort hook")
        }
        call.onAbort { second.incrementAndGet() }

        assertTrue(call.cancel())
        assertTrue(call.isCancelled)
        assertEquals(1, first.get())
        assertEquals(1, second.get(), "remaining hooks must run after a throwing hook")

        // Second cancel is a no-op
        assertFalse(call.cancel())
        assertEquals(1, second.get())

        // Late onAbort runs immediately on the registering thread
        val lateThread = AtomicBoolean(false)
        val caller = Thread.currentThread()
        call.onAbort {
            late.incrementAndGet()
            lateThread.set(Thread.currentThread() === caller)
        }
        assertEquals(1, late.get())
        assertTrue(lateThread.get())
    }

    @Test
    fun `onAbort registration racing cancel runs every hook exactly once`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val races = 100_000
            for (i in 0 until races) {
                val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
                val ran = AtomicInteger(0)
                val barrier = CyclicBarrier(2)
                val f =
                    pool.submit {
                        barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                        call.cancel()
                    }
                barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                call.onAbort { ran.incrementAndGet() }
                f.get(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                assertEquals(1, ran.get(), "hook ran ${ran.get()} times at race $i")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `tryMarkDone and cancel race atomically on the flags word`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val races = 100_000
            for (i in 0 until races) {
                val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
                val hookRan = AtomicInteger(0)
                call.onAbort { hookRan.incrementAndGet() }
                val barrier = CyclicBarrier(2)
                val cancelFuture =
                    pool.submit(
                        Callable {
                            barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                            call.cancel()
                        },
                    )
                barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                val delivered = call.tryMarkDone()
                val cancelled = cancelFuture.get(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                assertTrue(delivered != cancelled, "exactly one of delivered/cancelled must win at race $i")
                if (delivered) {
                    assertEquals(0, hookRan.get(), "delivered call must never fire onAbort at race $i")
                } else {
                    assertEquals(1, hookRan.get(), "cancelled call must fire onAbort once at race $i")
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `blocking region cancel clears delivered interrupt on exit and preserves pre-existing interrupt`() {
        // Case 1: delivered interrupt is cleared on outermost exit (no thread poisoning)
        val call1 = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
        val entered = CountDownLatch(1)
        val heldUntilInterrupted = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val sawInterruptInside = AtomicBoolean(false)
            // The flag is read in the same task, as the region exits: the pool clears it before the
            // next task, which could not tell a region that kept it from one that cleared it.
            val flagAfterExit =
                pool.submit(
                    Callable {
                        BlockingRegions.run(call1, checkSyncInterrupt = false) {
                            entered.countDown()
                            try {
                                heldUntilInterrupted.await(5, TimeUnit.SECONDS)
                            } catch (_: InterruptedException) {
                                sawInterruptInside.set(true)
                                Thread.currentThread().interrupt()
                            }
                        }
                        Thread.currentThread().isInterrupted
                    },
                )
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            // Only the cancel's interrupt ends the region's wait: a release counted down beside it
            // could end the wait first, in the moment between await checking the interrupt and the count.
            call1.cancel()
            val stillInterrupted = flagAfterExit.get(10, TimeUnit.SECONDS)
            assertTrue(sawInterruptInside.get(), "region thread should receive cancel interrupt")
            assertFalse(stillInterrupted, "the region must clear the interrupt its cancel delivered")

            // Case 2: pre-existing interrupt flag survives cancel inside a region
            val call2 = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            val entered2 = CountDownLatch(1)
            val cancelled2 = CountDownLatch(1)
            val survived =
                pool.submit(
                    Callable {
                        Thread.currentThread().interrupt()
                        BlockingRegions.run(call2, checkSyncInterrupt = false) {
                            entered2.countDown()
                            // Cannot call cancelled2.await() here because the thread is pre-interrupted
                            // and await() would clear the flag; bound the spin with the failsafe deadline.
                            val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
                            while (cancelled2.count > 0L && System.nanoTime() - deadlineNanos < 0L) {
                                Thread.yield()
                            }
                        }
                        val stillSet = Thread.interrupted()
                        stillSet
                    },
                )
            assertTrue(entered2.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
            call2.cancel()
            cancelled2.countDown()
            assertTrue(
                survived.get(FAILSAFE_SECONDS, TimeUnit.SECONDS),
                "pre-existing interrupt flag must survive region exit",
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `entering a blocking region on an already cancelled call throws immediately`() {
        val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
        call.cancel()
        val ex = assertFailsWith<InterruptedIOException> { BlockingRegions.enter(call) }
        assertNotNull(ex.message)
    }

    private companion object {
        const val FAILSAFE_SECONDS = 10L
    }
}
