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
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.io.readNonZero
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val WRITE_ALL_CHUNK_BYTES: Long = 8L * 1024L

/**
 * Internal wrapper around a non-replayable [RequestBody] that mirrors the exact bytes written
 * during [writeTo] into a bounded preview buffer while forwarding the full payload to the
 * transport sink (SD-63, BODY-17, BODY-41, XCUT-11, #254, #341).
 *
 * ## Stream-consumption safety
 * The wrapped body's `writeTo` is invoked once per call to this wrapper's `writeTo`; writes are
 * mirrored up to `tapLimit` bytes while the transport receives the full stream. If `writeTo`
 * throws partway, [snapshot] returns the bytes mirrored up to the failure.
 *
 * ## Multi-attempt and replayable-rewrite capture sharing (#254)
 * Each call to [writeTo] resets the capture state first so retries against a replayable delegate
 * do not accumulate earlier attempts. Calling [toReplayable] on a single-use delegate returns a new
 * `LoggableRequestBody` sharing the **same** underlying capture state, so a transport that calls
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
internal class LoggableRequestBody private constructor(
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
    ) {
        init {
            require(tapLimit >= 0L) { "tapLimit must be non-negative, was $tapLimit" }
        }

        val maxPreviewBytes: Int = minOf(tapLimit, Buffer.MAX_BYTE_ARRAY_SIZE.toLong()).toInt()
        private val lock: ReentrantLock = ReentrantLock()
        private val preview: BoundedPreviewBuffer = BoundedPreviewBuffer(maxPreviewBytes)
        private val totalBytes: AtomicLong = AtomicLong(0L)

        @Volatile
        var previewFull: Boolean = maxPreviewBytes == 0
            private set

        val totalBytesWritten: Long
            get() = totalBytes.get()

        fun reset() {
            lock.withLock {
                preview.clear()
                previewFull = maxPreviewBytes == 0
                totalBytes.set(0L)
            }
        }

        fun addTotalBytes(byteCount: Long) {
            totalBytes.addAndGet(byteCount)
        }

        fun recordByte(byte: Byte) {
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

        fun recordSliceAndTotal(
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
            LoggableRequestBody(delegate.toReplayable(provider), capture)
        }

    @Throws(IOException::class)
    override fun writeTo(sink: BufferedSink) {
        capture.reset()
        val capturingSink = CapturingBufferedSink(sink, capture)
        delegate.writeTo(capturingSink)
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

    /**
     * Single-writer [BufferedSink] forwarding every byte to [primary] while mirroring up to
     * `capture.maxPreviewBytes` into [capture]. Once the preview cap is reached, subsequent chunks
     * bypass the capture lock and only increment the atomic byte counter.
     */
    private class CapturingBufferedSink(
        private val primary: BufferedSink,
        private val capture: CaptureState,
    ) : BufferedSink {
        private var stageScratch: Buffer? = null
        private var copyScratch: Buffer? = null
        private var remainingToMirror: Int = capture.maxPreviewBytes

        override val buffer: Buffer
            get() = throw UnsupportedOperationException(
                "LoggableRequestBody sink does not expose a backing buffer; use the typed write methods.",
            )

        @Throws(IOException::class)
        override fun write(
            source: Buffer,
            byteCount: Long,
        ) {
            require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
            if (byteCount > 0L) {
                mirrorFromBuffer(source, byteCount)
            }
            primary.write(source, byteCount)
        }

        @Throws(IOException::class)
        override fun write(source: ByteArray): BufferedSink = write(source, 0, source.size)

        @Throws(IOException::class)
        override fun write(
            source: ByteArray,
            offset: Int,
            byteCount: Int,
        ): BufferedSink {
            checkByteArrayRange(source.size, offset, byteCount)
            if (byteCount > 0) {
                mirrorSlice(source, offset, byteCount)
            }
            primary.write(source, offset, byteCount)
            return this
        }

        @Throws(IOException::class)
        override fun writeAll(source: Source): Long {
            val stage = ensureStageScratch()
            var total = 0L
            while (true) {
                val read = source.readNonZero(stage, WRITE_ALL_CHUNK_BYTES)
                if (read == -1L) {
                    break
                }
                drainStageScratch(stage)
                total += read
            }
            return total
        }

        @Throws(IOException::class)
        override fun writeUtf8(string: String): BufferedSink = staged { it.writeUtf8(string) }

        @Throws(IOException::class)
        override fun writeUtf8(
            string: String,
            beginIndex: Int,
            endIndex: Int,
        ): BufferedSink = staged { it.writeUtf8(string, beginIndex, endIndex) }

        @Throws(IOException::class)
        override fun writeString(
            string: String,
            charset: Charset,
        ): BufferedSink = staged { it.writeString(string, charset) }

        @Throws(IOException::class)
        override fun outputStream(): OutputStream {
            val primaryStream = primary.outputStream()
            return object : OutputStream() {
                override fun write(b: Int) {
                    if (remainingToMirror > 0) {
                        remainingToMirror -= 1
                        capture.recordByte(b.toByte())
                    } else {
                        capture.addTotalBytes(1L)
                    }
                    primaryStream.write(b)
                }

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    checkByteArrayRange(b.size, off, len)
                    if (len > 0) {
                        mirrorSlice(b, off, len)
                    }
                    primaryStream.write(b, off, len)
                }

                override fun flush() {
                    primaryStream.flush()
                }

                override fun close() {
                    primaryStream.close()
                }
            }
        }

        @Throws(IOException::class)
        override fun emit(): BufferedSink {
            primary.emit()
            return this
        }

        @Throws(IOException::class)
        override fun flush() {
            primary.flush()
        }

        @Throws(IOException::class)
        override fun close() {
            primary.close()
        }

        private inline fun staged(encode: (Buffer) -> Unit): BufferedSink {
            val stage = ensureStageScratch()
            encode(stage)
            drainStageScratch(stage)
            return this
        }

        private fun ensureStageScratch(): Buffer = stageScratch ?: capture.provider.buffer().also { stageScratch = it }

        @Throws(IOException::class)
        private fun drainStageScratch(stage: Buffer) {
            val staged = stage.size
            if (staged == 0L) {
                return
            }
            try {
                mirrorFromBuffer(stage, staged)
                primary.write(stage, staged)
            } finally {
                if (stage.size > 0L) {
                    stage.clear()
                }
            }
        }

        private fun mirrorSlice(
            source: ByteArray,
            offset: Int,
            byteCount: Int,
        ) {
            if (remainingToMirror <= 0) {
                capture.addTotalBytes(byteCount.toLong())
                return
            }
            val toCopy = minOf(byteCount, remainingToMirror)
            remainingToMirror -= toCopy
            capture.recordSliceAndTotal(source, offset, toCopy, byteCount.toLong())
        }

        private fun mirrorFromBuffer(
            source: Buffer,
            byteCount: Long,
        ) {
            if (remainingToMirror <= 0) {
                capture.addTotalBytes(byteCount)
                return
            }
            val toCopy = minOf(byteCount, remainingToMirror.toLong())
            val scratch = copyScratch ?: capture.provider.buffer().also { copyScratch = it }
            scratch.clear()
            source.copyTo(scratch, offset = 0L, byteCount = toCopy)
            val chunk = scratch.readByteArray()
            remainingToMirror -= chunk.size
            if (remainingToMirror <= 0) {
                copyScratch = null
            }
            capture.recordSliceAndTotal(chunk, 0, chunk.size, byteCount)
        }
    }
}

private fun checkByteArrayRange(
    arraySize: Int,
    offset: Int,
    byteCount: Int,
) {
    if (offset < 0 || byteCount < 0 || offset > arraySize - byteCount) {
        throw IndexOutOfBoundsException("offset=$offset, byteCount=$byteCount, size=$arraySize")
    }
}
