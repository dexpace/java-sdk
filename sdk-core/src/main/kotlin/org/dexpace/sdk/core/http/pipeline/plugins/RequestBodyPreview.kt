/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.request.FileRequestBody
import org.dexpace.sdk.core.http.request.LoggableRequestBody
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Sink
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption

private const val INITIAL_PREVIEW_SINK_CAPACITY: Int = 256

/** Bounded preview captured from a request body for structured logging (SD-63, BODY-17, BODY-41). */
internal class CapturedRequestBody(
    val preview: ByteArray,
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
 * Prepares [request] for body logging under [effectiveLevel] (SD-63, BODY-17, BODY-41, #453, #341).
 *
 * - Replayable bodies are previewed via a separate bounded read/write and sent **unwrapped**, so
 *   [FileRequestBody] reaches the transport directly.
 * - Non-replayable bodies are teed through [LoggableRequestBody] constructed directly, consuming
 *   the upstream stream exactly once.
 */
internal fun prepareRequestForLogging(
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
        val captured = captureReplayablePreview(body, maxPreviewBytes, logger)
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
    body: RequestBody,
    maxPreviewBytes: Int,
    logger: ClientLogger?,
): CapturedRequestBody? =
    try {
        if (body is FileRequestBody) {
            previewFileBody(body, maxPreviewBytes)
        } else {
            previewGenericReplayableBody(body, maxPreviewBytes)
        }
    } catch (t: Throwable) {
        if (logger != null) {
            emitInstrumentationError(logger, "http.instrumentation.request_preview_failed", "request_preview", t)
        }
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
    body.writeTo(buffered)
    buffered.flush()
    val preview = sink.previewBytes()
    return CapturedRequestBody(
        preview = preview,
        totalBytes = sink.totalBytes,
        truncated = sink.totalBytes > preview.size.toLong(),
        mediaType = body.mediaType(),
    )
}

private class BoundedPreviewSink(
    private val maxBytes: Int,
) : Sink {
    private var bytes: ByteArray = ByteArray(0)
    private var previewLength: Int = 0
    var totalBytes: Long = 0L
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
            val excess = byteCount - toCopy
            if (excess > 0L) {
                source.skip(excess)
            }
        } else {
            source.skip(byteCount)
        }
        totalBytes += byteCount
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
