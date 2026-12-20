/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FuturesTest {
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
    fun `unwrap stops at a nested wrapper with no cause and returns that wrapper`() {
        // The single-arg CompletionException constructor is protected, so subclass to build a
        // cause-less wrapper.
        class NoCauseCE(message: String) : CompletionException(message)
        val inner = NoCauseCE("inner")
        val outer = CompletionException("outer", inner)
        assertSame(inner, Futures.unwrap(outer))
    }

    // Without the cycle guard the walk spins and never reads the interrupt flag, so only a timeout
    // on a separate thread fails this test by name instead of hanging the run.
    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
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
}
