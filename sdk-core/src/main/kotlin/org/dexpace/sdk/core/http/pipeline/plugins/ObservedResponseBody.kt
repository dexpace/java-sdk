/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.internal.BoundedPreviewBuffer
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.io.readStrict
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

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
 * No lock is held across a delegate read, across [onComplete], or across [original]'s `close()`.
 * [sourceLock] serializes first-time opening of [original]'s source only and is always released
 * before recording a source-open error, invoking [onComplete], or closing [original], so
 * [sourceLock] and [previewLock] are never nested. [previewLock] (a non-pinning [ReentrantLock])
 * guards [previewBuffer] while bytes are still being retained and when taking the final snapshot
 * in [notifyOnce]; once [previewBuffer] reaches [maxPreviewBytes] (or when [maxPreviewBytes] is `0`),
 * subsequent chunks update [totalBytesRead] atomically without acquiring [previewLock]. An atomic
 * [emitted] once-guard ensures [onComplete] runs exactly once across EOF, read errors, and
 * concurrent [close] calls.
 *
 * ## Resource lifecycle (BODY-27, OBS-42)
 * [closed] guarantees [original] is closed at most once across all paths (explicit [close],
 * source [close], EOF auto-release, and read-error auto-release), deregistering any tracked
 * resource from `LeakDetector` on every terminal path. The auto-release at the end is not a close by
 * the caller, so reads after it keep reporting the end (IO-1).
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

    @Volatile
    private var cachedSource: BufferedSource? = null

    private val previewLock: ReentrantLock = ReentrantLock()
    private val previewBuffer: BoundedPreviewBuffer = BoundedPreviewBuffer(maxPreviewBytes)
    private val totalBytesRead: AtomicLong = AtomicLong(0L)
    private var readError: Throwable? = null

    @Volatile
    private var previewFull: Boolean = maxPreviewBytes == 0

    private val emitted: AtomicBoolean = AtomicBoolean(false)
    private val closed: AtomicBoolean = AtomicBoolean(false)

    override fun mediaType(): MediaType? = original.mediaType()

    override fun contentLength(): Long = original.contentLength()

    override fun source(): BufferedSource {
        cachedSource?.let { return it }
        var openFailure: Throwable? = null
        val opened =
            sourceLock.withLock {
                cachedSource?.let { return it }
                try {
                    val delegateSource = original.source()
                    provider.bufferedSource(ObservedSource(delegateSource)).also { cachedSource = it }
                } catch (t: Throwable) {
                    openFailure = t
                    null
                }
            }
        if (opened != null) {
            return opened
        }
        failAndClose(checkNotNull(openFailure))
    }

    override fun close() {
        // Notify BEFORE closing original so superseded responses (Retry/Redirect) log their body
        // line before the underlying transport body is closed (BODY-38).
        var emitFailure: Throwable? = null
        try {
            notifyOnce(error = null)
        } catch (t: Throwable) {
            emitFailure = t
        }
        if (emitFailure != null) {
            throw closeOriginalSuppressing(emitFailure)
        }
        if (closed.compareAndSet(false, true)) {
            original.close()
        }
    }

    private fun notifyOnce(error: Throwable?) {
        if (!emitted.compareAndSet(false, true)) {
            return
        }
        val observation =
            previewLock.withLock {
                val recordedError = error ?: readError
                val snapshot = previewBuffer.snapshotBytes()
                val total = totalBytesRead.get()
                BodyObservation(
                    preview = snapshot,
                    totalBytes = total,
                    truncated = total > snapshot.size.toLong(),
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
        chunk: ByteArray,
        bytesRead: Long,
    ) {
        previewLock.withLock {
            previewBuffer.append(chunk, 0, chunk.size)
            if (previewBuffer.isFull) {
                previewFull = true
            }
            totalBytesRead.addAndGet(bytesRead)
        }
    }

    private fun closeOriginalOnEof() {
        if (closed.compareAndSet(false, true)) {
            // Non-VM close failures are ignored on clean EOF (bytes were already delivered, BODY-27);
            // VirtualMachineError still rethrows through closeQuietly.
            closeQuietly(original)
        }
    }

    private fun closeOriginalSuppressing(primary: Throwable): Throwable =
        if (closed.compareAndSet(false, true)) {
            closeSuppressing(original, primary)
        } else {
            primary
        }

    private fun failAndClose(primary: Throwable): Nothing {
        recordReadError(primary)
        var toThrow = primary
        try {
            notifyOnce(primary)
        } catch (vm: VirtualMachineError) {
            if (primary !is VirtualMachineError) {
                vm.addSuppressed(primary)
                toThrow = vm
            }
        } catch (emitErr: Throwable) {
            if (emitErr !== primary && primary !is VirtualMachineError) {
                primary.addSuppressed(emitErr)
            }
        } finally {
            toThrow = closeOriginalSuppressing(toThrow)
        }
        throw toThrow
    }

    private inner class ObservedSource(
        private val delegateSource: BufferedSource,
    ) : Source {
        // Confined to the single reading thread; allocated lazily only while preview cap has room.
        private var scratch: Buffer? = null
        private var readerCaptured: Int = 0

        // The end releases [original] as a close does, but the caller closed nothing, so later reads
        // still report the end (IO-1).
        private var isExhausted: Boolean = false

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
            if (isExhausted) {
                return if (byteCount == 0L) 0L else -1L
            }
            if (closed.get()) {
                throw IOException("Response body is closed")
            }
            if (byteCount == 0L) {
                return 0L
            }
            val offsetBefore = sink.size
            val n =
                try {
                    delegateSource.readStrict(sink, byteCount)
                } catch (t: Throwable) {
                    failAndClose(t)
                }
            if (n < 0L) {
                var emitFailure: Throwable? = null
                try {
                    notifyOnce(error = null)
                } catch (t: Throwable) {
                    emitFailure = t
                }
                if (emitFailure != null) {
                    throw closeOriginalSuppressing(emitFailure)
                }
                isExhausted = true
                closeOriginalOnEof()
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
            if (previewFull) {
                totalBytesRead.addAndGet(bytesRead)
                return
            }
            val remaining = maxPreviewBytes - readerCaptured
            if (remaining <= 0) {
                previewFull = true
                scratch = null
                totalBytesRead.addAndGet(bytesRead)
                return
            }
            val toCapture = minOf(bytesRead, remaining.toLong())
            val buf = scratch ?: provider.buffer().also { scratch = it }
            buf.clear()
            sink.copyTo(buf, offset = offsetBefore, byteCount = toCapture)
            val chunk = buf.readByteArray()
            readerCaptured += chunk.size
            if (readerCaptured >= maxPreviewBytes) {
                scratch = null
            }
            appendBytes(chunk = chunk, bytesRead = bytesRead)
        }

        override fun close() {
            this@ObservedResponseBody.close()
        }
    }
}
