/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/**
 * Makes a JDK response body read honour `Thread.interrupt()` as `CLAUDE.md`'s conventions and
 * XCUT-1 ask: a read on an interrupted thread throws [InterruptedIOException] with the flag kept.
 *
 * The JDK's body stream reports an interrupt that lands during a blocked read as a plain
 * `IOException` wrapping `InterruptedException` (JDK 16 and later); this stream rethrows it as an
 * [InterruptedIOException] and restores the flag. A read that starts on an interrupted thread fails
 * at once on every JDK. JDK 11's stream swallows an interrupt that lands while it waits and keeps
 * waiting, so there the read ends only when data arrives or the idle read timeout closes the
 * stream, and that interrupt is lost: a limit of that JDK's `BodyHandlers.ofInputStream()`.
 */
internal class InterruptibleInputStream(
    private val delegate: InputStream,
) : InputStream() {
    @Throws(IOException::class)
    override fun read(): Int = guarded { delegate.read() }

    @Throws(IOException::class)
    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int = guarded { delegate.read(b, off, len) }

    @Throws(IOException::class)
    override fun available(): Int = delegate.available()

    @Throws(IOException::class)
    override fun close() {
        delegate.close()
    }

    private inline fun guarded(read: () -> Int): Int {
        // OkioIoProvider's source also checks the flag before each read, but the transport keeps
        // the convention itself rather than lean on whichever IoProvider is installed.
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedIOException(INTERRUPTED_MESSAGE)
        }
        try {
            return read()
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            if (!causedByInterrupt(e)) {
                throw e
            }
            Thread.currentThread().interrupt()
            throw InterruptedIOException(INTERRUPTED_MESSAGE).apply { initCause(e) }
        }
    }

    private fun causedByInterrupt(failure: Throwable): Boolean {
        var cause = failure.cause
        var depth = 0
        while (cause != null && depth < MAX_CAUSE_DEPTH) {
            if (cause is InterruptedException) {
                return true
            }
            cause = cause.cause
            depth++
        }
        return false
    }

    private companion object {
        private const val INTERRUPTED_MESSAGE: String = "Response body read interrupted"

        /** Bounds the cause walk, so a cause cycle cannot loop it. */
        private const val MAX_CAUSE_DEPTH: Int = 8
    }
}
