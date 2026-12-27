/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.internal.BoundedPreviewBuffer
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.io.TeeSink
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Internal wrapper around a non-replayable [RequestBody] that mirrors the exact bytes written
 * during [writeTo] through a [TeeSink] into a bounded preview buffer while forwarding the full
 * payload to the transport sink (SD-63, BODY-17, BODY-41, XCUT-11, #254, #341).
 *
 * ## Stream-consumption safety
 * The wrapped body's `writeTo` is invoked once per call to this wrapper's `writeTo`; writes are
 * mirrored up to `tapLimit` bytes while the transport receives the full stream. If `writeTo`
 * throws partway, [snapshot] returns the bytes mirrored up to the failure.
 *
 * ## Multi-attempt and replayable-rewrite capture sharing (#254)
 * Each call to [writeTo] resets the capture state first so retries against a replayable delegate
 * do not accumulate earlier attempts. Calling [toReplayable] on a single-use delegate returns a new
 * `ObservedRequestBody` sharing the **same** underlying capture state, so a transport that calls
 * `toReplayable()` before writing still populates the original wrapper's [snapshot] and
 * [totalBytesWritten].
 *
 * ## Thread-safety (XCUT-11)
 * One writer executes [writeTo] at a time, while readers on another thread (for example the
 * pipeline thread logging an early response while an async transport's writer thread is still
 * streaming the request body) may call [snapshot], [snapshotWithTotal], and [totalBytesWritten]
 * concurrently. The preview buffer and resets are guarded by a non-pinning [ReentrantLock]; once
 * the preview buffer is full, subsequent writes update [totalBytesWritten] atomically without
 * taking the lock.
 */
internal class ObservedRequestBody private constructor(
    private val delegate: RequestBody,
    private val capture: CaptureState,
) : RequestBody() {
    internal constructor(
        delegate: RequestBody,
        provider: IoProvider = Io.provider,
        tapLimit: Long = Long.MAX_VALUE,
    ) : this(delegate, CaptureState(provider, tapLimit))

    private class CaptureState(
        val provider: IoProvider,
        tapLimit: Long,
    ) : TeeSink.Tap {
        init {
            require(tapLimit >= 0L) { "tapLimit must be non-negative, was $tapLimit" }
        }

        val maxPreviewBytes: Int = minOf(tapLimit, Buffer.MAX_BYTE_ARRAY_SIZE.toLong()).toInt()
        private val lock: ReentrantLock = ReentrantLock()
        private val preview: BoundedPreviewBuffer = BoundedPreviewBuffer(maxPreviewBytes)
        private val totalBytes: AtomicLong = AtomicLong(0L)
        private var copyScratch: Buffer? = null

        @Volatile
        private var previewFull: Boolean = maxPreviewBytes == 0

        val totalBytesWritten: Long
            get() = totalBytes.get()

        fun reset() {
            copyScratch = null
            lock.withLock {
                preview.clear()
                previewFull = maxPreviewBytes == 0
                totalBytes.set(0L)
            }
        }

        fun releaseCopyScratch() {
            copyScratch = null
        }

        @Throws(IOException::class)
        override fun onBuffer(
            source: Buffer,
            copyCount: Long,
            totalByteCount: Long,
        ) {
            if (previewFull || copyCount <= 0L) {
                totalBytes.addAndGet(totalByteCount)
                return
            }
            val scratch = copyScratch ?: provider.buffer().also { copyScratch = it }
            scratch.clear()
            source.copyTo(scratch, offset = 0L, byteCount = copyCount)
            val chunk = scratch.readByteArray()
            recordSliceAndTotal(chunk, 0, chunk.size, totalByteCount)
            if (previewFull) {
                copyScratch = null
            }
        }

        override fun onBytes(
            source: ByteArray,
            offset: Int,
            copyCount: Int,
            totalByteCount: Long,
        ) {
            recordSliceAndTotal(source, offset, copyCount, totalByteCount)
        }

        override fun onByte(byte: Byte) {
            if (previewFull) {
                totalBytes.incrementAndGet()
                return
            }
            lock.withLock {
                preview.append(byte)
                if (preview.isFull) {
                    previewFull = true
                }
                totalBytes.incrementAndGet()
            }
        }

        override fun onOverflow(byteCount: Long) {
            totalBytes.addAndGet(byteCount)
        }

        private fun recordSliceAndTotal(
            source: ByteArray,
            offset: Int,
            copyLength: Int,
            totalWritten: Long,
        ) {
            if (previewFull || copyLength <= 0) {
                totalBytes.addAndGet(totalWritten)
                return
            }
            lock.withLock {
                preview.append(source, offset, copyLength)
                if (preview.isFull) {
                    previewFull = true
                }
                totalBytes.addAndGet(totalWritten)
            }
        }

        fun snapshot(): ByteArray = lock.withLock { preview.snapshotBytes() }

        fun snapshot(maxBytes: Int): ByteArray = lock.withLock { preview.snapshotBytes(maxBytes) }

        fun snapshotWithTotal(maxBytes: Int): Pair<ByteArray, Long> =
            lock.withLock {
                preview.snapshotBytes(maxBytes) to totalBytes.get()
            }
    }

    /** Total bytes written to the transport sink on the most recent [writeTo] call. */
    internal val totalBytesWritten: Long
        get() = capture.totalBytesWritten

    override fun mediaType(): MediaType? = delegate.mediaType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun isReplayable(): Boolean = delegate.isReplayable()

    override fun toReplayable(provider: IoProvider): RequestBody =
        if (delegate.isReplayable()) {
            this
        } else {
            // Share the same CaptureState so writing through the replayable rewrite still
            // updates the original wrapper's snapshot and total byte count (SD-63, #254).
            ObservedRequestBody(delegate.toReplayable(provider), capture)
        }

    @Throws(IOException::class)
    override fun writeTo(sink: BufferedSink) {
        capture.reset()
        val tee = TeeSink(sink, capture, capture.provider, capture.maxPreviewBytes.toLong())
        try {
            delegate.writeTo(tee)
        } finally {
            capture.releaseCopyScratch()
        }
    }

    /**
     * Returns an independent copy of the bytes captured so far. Empty array before [writeTo] has
     * been called.
     */
    internal fun snapshot(): ByteArray = capture.snapshot()

    /**
     * Returns up to [maxBytes] bytes captured so far without disturbing the internal preview
     * buffer. Clamps [maxBytes] to [Buffer.MAX_BYTE_ARRAY_SIZE].
     */
    internal fun snapshot(maxBytes: Int): ByteArray {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        return capture.snapshot(minOf(maxBytes, Buffer.MAX_BYTE_ARRAY_SIZE))
    }

    /**
     * Atomically captures both up to [maxBytes] preview bytes and a consistent [totalBytesWritten]
     * count (`totalBytes >= preview.size` even while [writeTo] is still executing on another thread).
     */
    internal fun snapshotWithTotal(maxBytes: Int): Pair<ByteArray, Long> {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        return capture.snapshotWithTotal(minOf(maxBytes, Buffer.MAX_BYTE_ARRAY_SIZE))
    }
}
