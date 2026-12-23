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
import org.dexpace.sdk.core.http.request.LoggableRequestBody
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Sink
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

private const val INITIAL_PREVIEW_SINK_CAPACITY: Int = 256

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
    val wrappedOneShot: LoggableRequestBody?,
)

/**
 * Prepares [request] of [call] for body logging under [effectiveLevel] (SD-63, BODY-17, BODY-41, #453, #341).
 *
 * - Replayable bodies are previewed via a separate bounded read/write and sent **unwrapped**, so
 *   [FileRequestBody] reaches the transport directly. The write ends once the preview is full, and
 *   runs in a blocking region of [call], so cancelling the call interrupts it.
 * - Non-replayable bodies are teed through [LoggableRequestBody] constructed directly, consuming
 *   the upstream stream exactly once.
 *
 * @throws IOException if [call] was aborted while its body was previewed.
 */
@Throws(IOException::class)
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
        val captured = BlockingRegions.run(call) { captureReplayablePreview(call, body, maxPreviewBytes, logger) }
        return PreparedRequest(request, replayablePreview = captured, wrappedOneShot = null)
    }
    val wrapped = LoggableRequestBody(body, Io.provider, maxPreviewBytes.toLong())
    val outgoing = request.newBuilder().body(wrapped).build()
    return PreparedRequest(outgoing, replayablePreview = null, wrappedOneShot = wrapped)
}

internal fun resolveCapturedRequestBody(
    prepared: PreparedRequest,
    maxPreviewBytes: Int,
): CapturedRequestBody? {
    prepared.replayablePreview?.let { return it }
    val wrapped = prepared.wrappedOneShot ?: return null
    val preview = wrapped.snapshot(maxPreviewBytes)
    val total = wrapped.totalBytesWritten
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
    } catch (t: Throwable) {
        if (call.isSelfOrAncestorAborted()) {
            throw call.selfOrAncestorAbortException(t)
        }
        emitInstrumentationError(logger, "http.instrumentation.request_preview_failed", "request_preview", t)
        null
    }

private fun previewFileBody(
    body: FileRequestBody,
    maxPreviewBytes: Int,
): CapturedRequestBody {
    val toRead = minOf(body.count, maxPreviewBytes.toLong()).toInt()
    val preview =
        if (toRead == 0) {
            ByteArray(0)
        } else {
            val out = ByteArray(toRead)
            FileChannel.open(body.file, StandardOpenOption.READ).use { channel ->
                val bb = ByteBuffer.wrap(out)
                var pos = body.position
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
        totalBytes = body.count,
        truncated = body.count > preview.size.toLong(),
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
    private val maxBytes: Int,
) : Sink {
    private var bytes: ByteArray = ByteArray(0)
    private var previewLength: Int = 0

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
        val remaining = maxBytes - previewLength
        if (remaining > 0) {
            val toCopy = minOf(byteCount, remaining.toLong()).toInt()
            val chunk = source.readByteArray(toCopy.toLong())
            ensureCapacity(previewLength + chunk.size)
            System.arraycopy(chunk, 0, bytes, previewLength, chunk.size)
            previewLength += chunk.size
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

    fun previewBytes(): ByteArray = bytes.copyOf(previewLength)

    private fun ensureCapacity(needed: Int) {
        if (needed <= bytes.size) {
            return
        }
        val grown = maxOf(INITIAL_PREVIEW_SINK_CAPACITY, bytes.size * 2)
        bytes = bytes.copyOf(minOf(maxBytes, maxOf(needed, grown)))
    }
}
