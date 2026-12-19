/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FuturesTest {
    private val scheduler = Executors.newSingleThreadScheduledExecutor()

    @AfterTest
    fun shutdown() {
        scheduler.shutdownNow()
    }

    @Test
    fun `failed returns a completed-exceptionally future carrying the given throwable`() {
        val cause = IOException("boom")
        val future = Futures.failed<String>(cause)
        assertTrue(future.isCompletedExceptionally)
        val thrown = assertFails { future.join() }
        // join() wraps in CompletionException; unwrap to verify the original was preserved.
        assertSame(cause, Futures.unwrap(thrown))
    }

    @Test
    fun `unwrap strips a CompletionException wrapper`() {
        val cause = IllegalStateException("inner")
        val wrapped = CompletionException("outer", cause)
        assertSame(cause, Futures.unwrap(wrapped))
    }

    @Test
    fun `unwrap strips an ExecutionException wrapper`() {
        val cause = IOException("net")
        val wrapped = ExecutionException("outer", cause)
        assertSame(cause, Futures.unwrap(wrapped))
    }

    @Test
    fun `unwrap returns the throwable unchanged when not a wrapper`() {
        val plain = IllegalArgumentException("nope")
        assertSame(plain, Futures.unwrap(plain))
    }

    @Test
    fun `unwrap walks an arbitrarily-deep wrapper chain to the leaf`() {
        // 20 levels: unwrap has no fixed depth cap — a HashSet-based cycle guard replaces any
        // MAX_DEPTH limit, so a long-but-acyclic chain unwraps fully to the IOException leaf.
        val leaf = IOException("leaf")
        var current: Throwable = leaf
        repeat(20) { current = CompletionException("wrap-$it", current) }
        assertSame(leaf, Futures.unwrap(current))
    }

    @Test
    fun `unwrap terminates on a cyclic wrapper chain`() {
        // initCause forbids direct self-causation but allows a -> b -> a. Without the
        // identity-set cycle guard the walk would loop forever. The single-arg
        // CompletionException constructor is protected, so subclass to build cause-less
        // instances we can wire up via initCause.
        class NoCauseCE(message: String) : CompletionException(message)
        val a = NoCauseCE("a")
        val b = NoCauseCE("b")
        a.initCause(b)
        b.initCause(a)
        val result = Futures.unwrap(a)
        assertTrue(result === a || result === b, "expected the call to return on cycle detection")
    }

    @Test
    fun `delay completes after the requested duration elapses`() {
        val before = System.nanoTime()
        Futures.delay(scheduler, Duration.ofMillis(40)).join()
        val elapsedMs = (System.nanoTime() - before) / 1_000_000
        assertTrue(elapsedMs >= 35, "expected ~40ms elapsed, was $elapsedMs ms")
    }

    @Test
    fun `delay of zero duration completes immediately with null`() {
        val future = Futures.delay(scheduler, Duration.ZERO)
        assertTrue(future.isDone)
        assertEquals(null, future.join())
    }

    @Test
    fun `delay rejects a negative duration`() {
        assertFails { Futures.delay(scheduler, Duration.ofMillis(-1)) }
    }

    @Test
    fun `interruptibleFuture closes a Closeable value that loses the completion race`() {
        // Deterministic lost-completion path: cancel(false) marks the future cancelled without
        // interrupting the worker, so the task runs to completion and `result.complete(value)`
        // returns false. The computed Closeable (a stand-in for a Response holding an open body /
        // pooled connection) would leak unless the discard path closes it.
        val started = CountDownLatch(1)
        val proceed = CountDownLatch(1)
        val closed = CountDownLatch(1)
        val closeable = AutoCloseable { closed.countDown() }

        val worker = Executors.newSingleThreadExecutor()
        try {
            val future =
                interruptibleFuture(worker) {
                    started.countDown()
                    // Park until the test has cancelled the future, so completion loses the race.
                    proceed.await()
                    closeable
                }
            assertTrue(started.await(2, TimeUnit.SECONDS), "task should have started")
            future.cancel(false)
            proceed.countDown()

            assertTrue(closed.await(2, TimeUnit.SECONDS), "the discarded Closeable value must be closed")
            assertTrue(future.isCancelled)
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun `interruptibleFuture delivers a Closeable value without closing it on the normal path`() {
        // The success path must NOT close the value — the caller owns it. Guards against an
        // over-eager close that would break every non-cancelled call returning a Closeable.
        val closed = AtomicBoolean(false)
        val closeable = AutoCloseable { closed.set(true) }

        val worker = Executors.newSingleThreadExecutor()
        try {
            val delivered = interruptibleFuture(worker) { closeable }.get(2, TimeUnit.SECONDS)
            assertSame(closeable, delivered, "the value must be delivered unchanged")
            assertFalse(closed.get(), "a delivered value must not be closed")
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun `cancelling the delay future cancels the scheduled task`() {
        val future = Futures.delay(scheduler, Duration.ofSeconds(5))
        // Cancel before the scheduled task could possibly fire.
        future.cancel(false)
        assertTrue(future.isCancelled)
        // The scheduler thread is single — if cancel didn't propagate, the next submit
        // would queue behind a 5-second task. Submit a sentinel and ensure it runs fast.
        val sentinel = CompletableFuture<String>()
        scheduler.schedule({ sentinel.complete("ran") }, 10, TimeUnit.MILLISECONDS)
        assertEquals("ran", sentinel.get(1, TimeUnit.SECONDS))
    }
}
