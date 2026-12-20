/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.io.readNonZero
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

private const val INITIAL_PREVIEW_CAPACITY: Int = 256

/**
 * Immutable snapshot of bytes observed from a response body up to EOF, read error, or close
 * (SD-63, BODY-26, BODY-38, OBS-36).
 */
internal class BodyObservation(
    val preview: ByteArray,
    val totalBytes: Long,
    val truncated: Boolean,
    val error: Throwable?,
)

/**
 * Internal [ResponseBody] wrapper that observes bytes as the caller reads them without reading
 * ahead (SD-63, SD-107, BODY-26, BODY-27, BODY-29, BODY-38, OBS-36, OBS-42, #257, #448, #476).
 *
 * ## Concurrency and locking (#257)
 * No lock is held across a delegate read. [sourceLock] is held while [source] opens the delegate's
 * source once, and, when that open fails, across [onComplete] and the delegate's close; the only
 * lock taken under it is [previewLock], briefly, to copy the preview, and nothing takes
 * [sourceLock] while holding [previewLock]. [previewLock] (a non-pinning
 * [ReentrantLock]) is held only while appending captured preview bytes on the reading thread or
 * copying the preview snapshot when [onComplete] fires. An atomic [emitted] once-guard ensures
 * [onComplete] runs exactly once across EOF, read errors, and concurrent [close] calls.
 *
 * ## Resource lifecycle (BODY-27, OBS-42)
 * [closed] guarantees [original] is closed at most once across all paths (explicit [close],
 * source [close], EOF auto-release, and read-error auto-release), deregistering any tracked
 * resource from `LeakDetector` on every terminal path.
 */
internal class ObservedResponseBody(
    private val original: ResponseBody,
    private val maxPreviewBytes: Int,
    private val provider: IoProvider = Io.provider,
    private val onComplete: (BodyObservation) -> Unit,
) : ResponseBody() {
    init {
        require(maxPreviewBytes >= 0) { "maxPreviewBytes must be non-negative, was $maxPreviewBytes" }
    }

    private val sourceLock: ReentrantLock = ReentrantLock()
    private var cachedSource: BufferedSource? = null

    private val previewLock: ReentrantLock = ReentrantLock()
    private var previewBytes: ByteArray = ByteArray(0)
    private var previewLength: Int = 0
    private var totalBytesRead: Long = 0L
    private var readError: Throwable? = null

    private val emitted: AtomicBoolean = AtomicBoolean(false)
    private val closed: AtomicBoolean = AtomicBoolean(false)

    override fun mediaType(): MediaType? = original.mediaType()

    override fun contentLength(): Long = original.contentLength()

    override fun source(): BufferedSource =
        sourceLock.withLock {
            val existing = cachedSource
            if (existing != null) {
                return existing
            }
            val delegateSource =
                try {
                    original.source()
                } catch (t: Throwable) {
                    recordReadError(t)
                    try {
                        emitOnce(t)
                    } finally {
                        closeOriginalWithSuppressed(t)
                    }
                    throw t
                }
            val wrapped = provider.bufferedSource(ObservedSource(delegateSource))
            cachedSource = wrapped
            wrapped
        }

    override fun close() {
        // Emit BEFORE closing original so superseded responses (Retry/Redirect) log their body
        // line before the underlying transport body is closed (BODY-38).
        try {
            emitOnce(error = null)
        } finally {
            if (closed.compareAndSet(false, true)) {
                original.close()
            }
        }
    }

    private fun emitOnce(error: Throwable?) {
        if (!emitted.compareAndSet(false, true)) {
            return
        }
        val observation =
            previewLock.withLock {
                val recordedError = error ?: readError
                BodyObservation(
                    preview = previewBytes.copyOf(previewLength),
                    totalBytes = totalBytesRead,
                    truncated = totalBytesRead > previewLength.toLong(),
                    error = recordedError,
                )
            }
        onComplete(observation)
    }

    private fun recordReadError(error: Throwable) {
        previewLock.withLock {
            if (readError == null) {
                readError = error
            }
        }
    }

    private fun appendBytes(
        chunk: ByteArray?,
        bytesRead: Long,
    ) {
        previewLock.withLock {
            if (chunk != null && chunk.isNotEmpty() && previewLength < maxPreviewBytes) {
                val toAppend = minOf(chunk.size, maxPreviewBytes - previewLength)
                ensurePreviewCapacity(previewLength + toAppend)
                System.arraycopy(chunk, 0, previewBytes, previewLength, toAppend)
                previewLength += toAppend
            }
            totalBytesRead += bytesRead
        }
    }

    private fun ensurePreviewCapacity(needed: Int) {
        if (needed <= previewBytes.size) {
            return
        }
        val grown = maxOf(INITIAL_PREVIEW_CAPACITY, previewBytes.size * 2)
        val nextSize = minOf(maxPreviewBytes, maxOf(needed, grown))
        previewBytes = previewBytes.copyOf(nextSize)
    }

    private fun closeOriginalQuietly() {
        if (closed.compareAndSet(false, true)) {
            closeQuietly(original)
        }
    }

    private fun closeOriginalWithSuppressed(primary: Throwable) {
        if (closed.compareAndSet(false, true)) {
            try {
                original.close()
            } catch (closeErr: Throwable) {
                if (closeErr !== primary) {
                    primary.addSuppressed(closeErr)
                }
            }
        }
    }

    private inner class ObservedSource(
        private val delegateSource: BufferedSource,
    ) : Source {
        // Confined to the single reading thread; allocated lazily only while preview cap has room.
        private var scratch: Buffer? = null
        private var readerCaptured: Int = 0

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
            if (closed.get()) {
                throw IOException("Response body is closed")
            }
            if (byteCount == 0L) {
                return 0L
            }
            val offsetBefore = sink.size
            val n =
                try {
                    delegateSource.readNonZero(sink, byteCount)
                } catch (t: Throwable) {
                    recordReadError(t)
                    try {
                        emitOnce(t)
                    } finally {
                        closeOriginalWithSuppressed(t)
                    }
                    throw t
                }
            if (n < 0L) {
                try {
                    emitOnce(error = null)
                } finally {
                    closeOriginalQuietly()
                }
                return -1L
            }
            captureReadSlice(sink, offsetBefore, n)
            return n
        }

        private fun captureReadSlice(
            sink: Buffer,
            offsetBefore: Long,
            bytesRead: Long,
        ) {
            val remaining = maxPreviewBytes - readerCaptured
            if (remaining <= 0) {
                appendBytes(chunk = null, bytesRead = bytesRead)
                return
            }
            val toCapture = minOf(bytesRead, remaining.toLong())
            val buf = scratch ?: provider.buffer().also { scratch = it }
            buf.clear()
            sink.copyTo(buf, offset = offsetBefore, byteCount = toCapture)
            val chunk = buf.readByteArray()
            readerCaptured += chunk.size
            appendBytes(chunk = chunk, bytesRead = bytesRead)
        }

        override fun close() {
            this@ObservedResponseBody.close()
        }
    }
}
