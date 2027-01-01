/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.request.FileRequestBody
import org.dexpace.sdk.core.http.request.ObservedRequestBody
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.BoundedPreviewBuffer
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.CountingRequestBody
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Sink
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

/** Bounded preview captured from a request body for structured logging (SD-63, BODY-17, BODY-41). */
internal class CapturedRequestBody(
    val preview: ByteArray,
    /** The body's size in bytes, or `-1` when only a clipped preview of a body of unknown length was written. */
    val totalBytes: Long,
    val truncated: Boolean,
    val mediaType: MediaType?,
)

/** Request prepared by [LoggingStage] together with its optional preview or one-shot tap wrapper. */
internal class PreparedRequest(
    val outgoing: Request,
    val replayablePreview: CapturedRequestBody?,
    val wrappedOneShot: ObservedRequestBody?,
)

/**
 * Prepares [request] of [call] for body logging under [effectiveLevel] (SD-63, BODY-17, BODY-41, #453, #341).
 *
 * - Replayable bodies are previewed via a separate bounded read/write and sent **unwrapped**, so
 *   [FileRequestBody] reaches the transport directly. The write ends once the preview is full, and
 *   runs in a blocking region of [call], so cancelling the call interrupts it.
 * - Non-replayable bodies are teed through [ObservedRequestBody] constructed directly, consuming
 *   the upstream stream exactly once.
 *
 * @throws IOException if [call] was aborted or the calling thread was interrupted while previewing.
 */
@Throws(IOException::class)
@JvmSynthetic
internal fun prepareRequestForLogging(
    call: Call,
    request: Request,
    effectiveLevel: HttpLogLevel,
    maxPreviewBytes: Int,
    logger: ClientLogger?,
): PreparedRequest {
    val body = request.body
    if (effectiveLevel != HttpLogLevel.BODY_AND_HEADERS || body == null || logger == null) {
        return PreparedRequest(request, replayablePreview = null, wrappedOneShot = null)
    }
    if (body.isReplayable()) {
        val previewTarget = if (body is CountingRequestBody) body.uncounted() else body
        val captured =
            BlockingRegions.run(call) { captureReplayablePreview(call, previewTarget, maxPreviewBytes, logger) }
        return PreparedRequest(request, replayablePreview = captured, wrappedOneShot = null)
    }
    val wrapped = ObservedRequestBody(body, maxPreviewBytes.toLong())
    val outgoing = request.newBuilder().body(wrapped).build()
    return PreparedRequest(outgoing, replayablePreview = null, wrappedOneShot = wrapped)
}

@JvmSynthetic
internal fun resolveCapturedRequestBody(
    prepared: PreparedRequest,
    maxPreviewBytes: Int,
): CapturedRequestBody? {
    prepared.replayablePreview?.let { return it }
    val wrapped = prepared.wrappedOneShot ?: return null
    val (preview, total) = wrapped.snapshotWithTotal(maxPreviewBytes)
    return CapturedRequestBody(
        preview = preview,
        totalBytes = total,
        truncated = total > preview.size.toLong(),
        mediaType = wrapped.mediaType(),
    )
}

private fun captureReplayablePreview(
    call: Call,
    body: RequestBody,
    maxPreviewBytes: Int,
    logger: ClientLogger,
): CapturedRequestBody? =
    try {
        if (body is FileRequestBody) {
            previewFileBody(body, maxPreviewBytes)
        } else {
            previewGenericReplayableBody(body, maxPreviewBytes)
        }
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (t: Throwable) {
        if (call.isSelfOrAncestorAborted()) {
            throw call.selfOrAncestorAbortException(t)
        }
        rethrowIfInterrupted(call, t)
        logInstrumentationError(logger, "http.instrumentation.request_preview_failed", "request_preview", t)
        null
    }

private fun rethrowIfInterrupted(
    call: Call,
    t: Throwable,
) {
    val interrupted =
        when {
            t is InterruptedException || t is ClosedByInterruptException -> {
                Thread.currentThread().interrupt()
                InterruptedIOException("Request body preview interrupted").apply { initCause(t) }
            }
            !call.isAsync && Thread.currentThread().isInterrupted -> {
                if (t is InterruptedIOException && t !is SocketTimeoutException) {
                    t
                } else {
                    InterruptedIOException("Request body preview interrupted").apply { initCause(t) }
                }
            }
            else -> null
        }
    if (interrupted != null) {
        throw interrupted
    }
}

private fun previewFileBody(
    body: FileRequestBody,
    maxPreviewBytes: Int,
): CapturedRequestBody {
    val toRead = minOf(body.length, maxPreviewBytes.toLong()).toInt()
    val preview =
        if (toRead == 0) {
            ByteArray(0)
        } else {
            val out = ByteArray(toRead)
            FileChannel.open(body.file, StandardOpenOption.READ).use { channel ->
                val bb = ByteBuffer.wrap(out)
                var pos = body.offset
                while (bb.hasRemaining()) {
                    val n = channel.read(bb, pos)
                    if (n < 0) {
                        break
                    }
                    pos += n
                }
                if (bb.position() < toRead) out.copyOf(bb.position()) else out
            }
        }
    return CapturedRequestBody(
        preview = preview,
        totalBytes = body.length,
        truncated = body.length > preview.size.toLong(),
        mediaType = body.mediaType(),
    )
}

private fun previewGenericReplayableBody(
    body: RequestBody,
    maxPreviewBytes: Int,
): CapturedRequestBody {
    val sink = BoundedPreviewSink(maxPreviewBytes)
    val buffered = Io.provider.bufferedSink(sink)
    try {
        body.writeTo(buffered)
        buffered.flush()
    } catch (e: Exception) {
        // The body may have wrapped what the full sink threw to end the write, so ask the sink.
        if (!sink.isOverflowed) {
            throw e
        }
    }
    val preview = sink.previewBytes()
    return CapturedRequestBody(
        preview = preview,
        totalBytes = if (sink.isOverflowed) body.contentLength() else preview.size.toLong(),
        truncated = sink.isOverflowed,
        mediaType = body.mediaType(),
    )
}

/** Ends the write of a body whose preview is full; no caller sees it, so it carries no stack trace. */
private class PreviewFullException : IOException("The body preview is full") {
    override fun fillInStackTrace(): Throwable = this
}

/** Keeps the first [maxBytes] bytes written and refuses the rest, so a large body is not written whole. */
private class BoundedPreviewSink(
    maxBytes: Int,
) : Sink {
    private val preview: BoundedPreviewBuffer = BoundedPreviewBuffer(maxBytes)

    /** Whether the body offered more bytes than the preview holds. */
    var isOverflowed: Boolean = false
        private set

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
        if (byteCount == 0L) {
            return
        }
        val remaining = preview.remaining
        if (remaining > 0) {
            val toCopy = minOf(byteCount, remaining.toLong()).toInt()
            val chunk = source.readByteArray(toCopy.toLong())
            preview.append(chunk, 0, chunk.size)
        }
        if (byteCount > remaining) {
            isOverflowed = true
            throw PreviewFullException()
        }
    }

    override fun flush() {
        // In-memory preview sink; nothing to flush.
    }

    override fun close() {
        // In-memory preview sink; no resource to close.
    }

    fun previewBytes(): ByteArray = preview.snapshotBytes()
}
