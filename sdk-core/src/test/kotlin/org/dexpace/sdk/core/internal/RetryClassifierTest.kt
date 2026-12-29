/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeoutException
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RetryClassifierTest {
    // ---- Status-code classification ----------------------------------------------------

    @Test
    fun `408 Request Timeout is retryable`() {
        assertTrue(RetryClassifier.isRetryable(408))
    }

    @Test
    fun `429 Too Many Requests is retryable`() {
        assertTrue(RetryClassifier.isRetryable(429))
    }

    @Test
    fun `5xx range is retryable except 501 and 505`() {
        // Spot-check boundaries and a handful in between.
        assertTrue(RetryClassifier.isRetryable(500))
        assertTrue(RetryClassifier.isRetryable(502))
        assertTrue(RetryClassifier.isRetryable(503))
        assertTrue(RetryClassifier.isRetryable(504))
        assertTrue(RetryClassifier.isRetryable(599))
    }

    @Test
    fun `501 Not Implemented is NOT retryable`() {
        assertFalse(RetryClassifier.isRetryable(501))
    }

    @Test
    fun `505 HTTP Version Not Supported is NOT retryable`() {
        assertFalse(RetryClassifier.isRetryable(505))
    }

    @Test
    fun `2xx and 3xx and most 4xx are NOT retryable`() {
        assertFalse(RetryClassifier.isRetryable(200))
        assertFalse(RetryClassifier.isRetryable(301))
        assertFalse(RetryClassifier.isRetryable(400))
        assertFalse(RetryClassifier.isRetryable(401))
        assertFalse(RetryClassifier.isRetryable(403))
        assertFalse(RetryClassifier.isRetryable(404))
    }

    @Test
    fun `out-of-range codes are NOT retryable`() {
        assertFalse(RetryClassifier.isRetryable(0))
        assertFalse(RetryClassifier.isRetryable(-1))
        assertFalse(RetryClassifier.isRetryable(99))
        assertFalse(RetryClassifier.isRetryable(600))
        assertFalse(RetryClassifier.isRetryable(999))
    }

    // ---- Throwable classification ------------------------------------------------------

    @Test
    fun `direct IOException is retryable`() {
        assertTrue(RetryClassifier.isRetryable(IOException("network")))
    }

    @Test
    fun `direct TimeoutException is retryable`() {
        assertTrue(RetryClassifier.isRetryable(TimeoutException("timed out")))
    }

    @Test
    fun `IOException subclasses are retryable`() {
        assertTrue(RetryClassifier.isRetryable(SocketTimeoutException("read timed out")))
        assertTrue(RetryClassifier.isRetryable(EOFException("eof")))
    }

    @Test
    fun `RuntimeException with no relevant cause is NOT retryable`() {
        assertFalse(RetryClassifier.isRetryable(RuntimeException("oops")))
    }

    @Test
    fun `IllegalStateException with no cause is NOT retryable`() {
        assertFalse(RetryClassifier.isRetryable(IllegalStateException("bad state")))
    }

    @Test
    fun `IOException nested two levels deep is retryable`() {
        val cause = IOException("network")
        val mid = RuntimeException("wrap", cause)
        val outer = IllegalStateException("outer", mid)
        assertTrue(RetryClassifier.isRetryable(outer))
    }

    @Test
    fun `15-level-deep chain ending in IOException is retryable`() {
        // Build a chain of plain RuntimeExceptions with the IOException at the bottom.
        // Depth of 15 fits inside MAX_DEPTH (16) so we should walk the whole chain.
        var current: Throwable = IOException("bottom")
        repeat(14) { i -> current = RuntimeException("level-$i", current) }
        assertTrue(RetryClassifier.isRetryable(current))
    }

    @Test
    fun `20-level-deep chain ending in IOException is retryable`() {
        // Without a MAX_DEPTH cap the full chain is walked; the IOException at the
        // bottom must be found regardless of depth.
        var current: Throwable = IOException("bottom")
        repeat(19) { i -> current = RuntimeException("level-$i", current) }
        assertTrue(RetryClassifier.isRetryable(current))
    }

    @Test
    fun `self-referential cycle terminates and returns false`() {
        val a = SelfReferential("a")
        a.setSelfCause()
        assertFalse(RetryClassifier.isRetryable(a))
    }

    @Test
    fun `two-node cycle terminates and returns false`() {
        val a = LinkableThrowable("a")
        val b = LinkableThrowable("b")
        a.linkCause(b)
        b.linkCause(a)
        assertFalse(RetryClassifier.isRetryable(a))
    }

    /**
     * Helper that exposes a way to install itself as its own cause. `Throwable.initCause`
     * disallows self-causation by design, so we override `getCause` directly.
     */
    private class SelfReferential(message: String) : RuntimeException(message) {
        private var selfCause: Boolean = false

        fun setSelfCause() {
            selfCause = true
        }

        override val cause: Throwable?
            get() = if (selfCause) this else null
    }

    /**
     * Helper that lets us point its `cause` at any other throwable (including another
     * [LinkableThrowable]) so we can build a multi-node cycle.
     */
    private class LinkableThrowable(message: String) : RuntimeException(message) {
        private var linked: Throwable? = null

        fun linkCause(target: Throwable) {
            linked = target
        }

        override val cause: Throwable?
            get() = linked
    }
}
