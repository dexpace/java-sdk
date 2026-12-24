/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.util.Objects
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Wraps a JDK response body [InputStream] to enforce an idle read timeout (SD-104, TRANSPORT-37).
 *
 * Before each blocking read whose underlying `available()` reports no more than `1`, this stream records a
 * monotonic deadline in [armedDeadline] and schedules one reused [Runnable] on [scheduler]. On
 * return, the read cancels its scheduled future and clears [armedDeadline] by compare-and-set. The
 * scheduled task closes [delegate] only if its compare-and-set claims a recorded deadline that has
 * already passed — preventing a late-starting task from read `N` from closing the stream under
 * read `N + 1` (SD-104).
 */
internal class IdleTimeoutInputStream(
    private val delegate: InputStream,
    private val timeoutNanos: Long,
    private val scheduler: ScheduledExecutorService,
    private val nanoTime: () -> Long = System::nanoTime,
) : InputStream() {
    private val armedDeadline = AtomicLong(NO_DEADLINE)
    private val timeoutTask = Runnable { onTimeout() }

    @Throws(IOException::class)
    override fun read(): Int = withIdleTimeout { delegate.read() }

    @Throws(IOException::class)
    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        Objects.checkFromIndexSize(off, len, b.size)
        if (len == 0) {
            return 0
        }
        return withIdleTimeout { delegate.read(b, off, len) }
    }

    @Throws(IOException::class)
    override fun available(): Int = delegate.available()

    @Throws(IOException::class)
    override fun close() {
        delegate.close()
    }

    private inline fun <T> withIdleTimeout(block: () -> T): T {
        if (armedDeadline.get() == TIMED_OUT) {
            throw readTimeoutException(null)
        }
        // The JDK's body stream reports 1 for a queued buffer it has not looked into, which an empty
        // HTTP/2 DATA frame queues too, and then waits for the next one: only more than that is data.
        if (delegate.available() > 1) {
            return block()
        }
        val deadline = encodeDeadline(nanoTime() + timeoutNanos)
        val armed = armedDeadline.compareAndSet(NO_DEADLINE, deadline)
        if (!armed && armedDeadline.get() == TIMED_OUT) {
            throw readTimeoutException(null)
        }
        var future: ScheduledFuture<*>? = null
        var timedOut = false
        var caughtIo: IOException? = null
        val result =
            try {
                if (armed) {
                    future = scheduler.schedule(timeoutTask, timeoutNanos, TimeUnit.NANOSECONDS)
                }
                block()
            } catch (e: IOException) {
                caughtIo = e
                null
            } finally {
                future?.cancel(false)
                if (armed && !armedDeadline.compareAndSet(deadline, NO_DEADLINE)) {
                    timedOut = armedDeadline.get() == TIMED_OUT
                }
            }
        if (timedOut) {
            throw closeSuppressing(delegate, readTimeoutException(caughtIo))
        }
        if (caughtIo != null) {
            throw caughtIo
        }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun onTimeout() {
        while (true) {
            val cur = armedDeadline.get()
            if (cur == NO_DEADLINE || cur == TIMED_OUT) {
                return
            }
            if (nanoTime() - cur < 0L) {
                return
            }
            if (armedDeadline.compareAndSet(cur, TIMED_OUT)) {
                closeQuietly(delegate)
                return
            }
        }
    }

    // Collisions with NO_DEADLINE (Long.MIN_VALUE) or TIMED_OUT (Long.MIN_VALUE + 1) map earlier
    // to Long.MAX_VALUE so raw - encoded is +1 / +2 (>= 0 in wraparound arithmetic), never late.
    private fun encodeDeadline(raw: Long): Long = if (raw == NO_DEADLINE || raw == TIMED_OUT) Long.MAX_VALUE else raw

    private fun readTimeoutException(cause: IOException?): NetworkException {
        val ste = SocketTimeoutException("Response body read timed out")
        if (cause != null) {
            ste.initCause(cause)
        }
        return NetworkException(ste.message, ste)
    }

    private companion object {
        private const val NO_DEADLINE: Long = Long.MIN_VALUE
        private const val TIMED_OUT: Long = Long.MIN_VALUE + 1L
    }
}
