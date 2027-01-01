/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/**
 * Shared single-use streaming [ResponseBody] wrapper backing [org.dexpace.sdk.core.http.pipeline.plugins.Decompression]
 * and [org.dexpace.sdk.core.io.withProgress] (CD-31, CD-32).
 *
 * - Lazily applies [transform] to [delegate]'s [BufferedSource] on the first read so discarding a
 *   response without reading never allocates a decoder or native inflater.
 * - Serializes reads under a non-pinning [ReentrantLock] that [close] only tries via `tryLock()`.
 *   If another thread calls [close] while a reader holds the lock, [close] marks the body closed
 *   and invokes [abort] to wake the blocked reader without closing [delegate] or the decoder out
 *   from under it; the reader then releases both once it unlocks (M31, M40, M57).
 */
internal class StreamedResponseBody(
    private val delegate: ResponseBody,
    private val mediaType: MediaType? = delegate.mediaType(),
    private val contentLength: Long = delegate.contentLength(),
    private val abort: (() -> Unit)? = null,
    private val transform: (BufferedSource) -> Source,
) : ResponseBody() {
    private val lock: ReentrantLock = ReentrantLock()
    private val isClosed: AtomicBoolean = AtomicBoolean(false)
    private var isReleased: Boolean = false
    private var transformed: Source? = null
    private val buffered: BufferedSource = Io.provider.bufferedSource(GuardedSource())

    override fun mediaType(): MediaType? = mediaType

    override fun contentLength(): Long = contentLength

    override fun source(): BufferedSource = buffered

    @Throws(IOException::class)
    override fun close() {
        if (!isClosed.compareAndSet(false, true)) {
            return
        }
        if (!release()) {
            abort?.invoke()
        }
    }

    /**
     * Closes the transformed source (if opened) and [delegate] once; returns `false` when a reader
     * currently holds [lock], leaving release to that reader once it unlocks.
     */
    @Throws(IOException::class)
    private fun release(): Boolean {
        if (!lock.tryLock()) {
            return false
        }
        try {
            if (!isReleased) {
                isReleased = true
                closeTransformedAndDelegate()
            }
        } finally {
            lock.unlock()
        }
        return true
    }

    @Throws(IOException::class)
    private fun closeTransformedAndDelegate() {
        var primary: Throwable? = null
        val src = transformed
        transformed = null
        if (src != null) {
            try {
                src.close()
            } catch (t: Throwable) {
                primary = t
            }
        }
        try {
            delegate.close()
        } catch (t: Throwable) {
            primary = mergeCloseFailure(primary, t)
        }
        if (primary != null) {
            throw primary
        }
    }

    private fun mergeCloseFailure(
        primary: Throwable?,
        secondary: Throwable,
    ): Throwable =
        when {
            primary == null -> secondary
            primary !is VirtualMachineError && secondary is VirtualMachineError -> {
                secondary.addSuppressed(primary)
                secondary
            }
            else -> {
                if (secondary !== primary) {
                    primary.addSuppressed(secondary)
                }
                primary
            }
        }

    private inner class GuardedSource : Source {
        @Throws(IOException::class)
        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
            if (byteCount == 0L) {
                if (isClosed.get()) {
                    throw IOException("ResponseBody is closed")
                }
                return 0L
            }
            lock.lock()
            var readFailure: Throwable? = null
            var result = -1L
            try {
                if (isClosed.get()) {
                    throw IOException("ResponseBody is closed")
                }
                val src = transformed ?: transform(delegate.source()).also { transformed = it }
                result = src.read(sink, byteCount)
            } catch (t: Throwable) {
                readFailure = t
            } finally {
                lock.unlock()
                if (isClosed.get()) {
                    readFailure = releaseQuietlyAfterRead(readFailure)
                }
            }
            if (readFailure != null) {
                throw readFailure
            }
            return result
        }

        @Throws(IOException::class)
        override fun close() {
            this@StreamedResponseBody.close()
        }
    }

    private fun releaseQuietlyAfterRead(readFailure: Throwable?): Throwable? {
        try {
            release()
            return readFailure
        } catch (closeFailure: Throwable) {
            return mergeCloseFailure(readFailure, closeFailure)
        }
    }
}
