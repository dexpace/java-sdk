/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import org.dexpace.sdk.core.client.CALL_DEADLINE_EXCEEDED
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.reportsCancellation
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.pipeline.asNullable
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.IO_CHUNK_BYTES
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.readStrict
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.decode
import java.io.IOException

/**
 * Self-contained snapshot of a failed HTTP exchange carried by [HttpException] (`HTTP-52`,
 * `BODY-30`).
 *
 * Holds the request metadata (method and redacted URL), status, headers, media type, and an
 * in-memory copy of the response body up to a caller-supplied cap ([DEFAULT_MAX_BODY_BYTES] by
 * default). Never retains the live transport connection: [read] closes the originating [Response]
 * on every path, so an `ErrorResponse` is safe to keep, log, or pass across threads.
 *
 * @property method HTTP method of the originating request.
 * @property url Redacted URL of the originating request (userinfo and disallowed query values
 *   masked; path kept).
 * @property status HTTP status returned by the server.
 * @property headers Immutable response headers as received on the wire.
 * @property mediaType Content media type declared by the response body, or `null` if absent.
 * @property isBodyTruncated `true` when the wire body exceeded the read cap or reading failed
 *   part-way through.
 */
public class ErrorResponse private constructor(
    public val method: Method,
    public val url: String,
    public val status: Status,
    public val headers: Headers,
    captured: CapturedBody,
    @get:JvmSynthetic
    internal val origin: String,
) {
    /** Content media type declared by the response body, or `null` if absent. */
    public val mediaType: MediaType? = captured.mediaType

    /** `true` when the wire body exceeded the read cap or reading failed part-way through. */
    public val isBodyTruncated: Boolean = captured.isTruncated

    private val body: ByteArray = captured.bytes

    @get:JvmSynthetic
    internal val bodyFailure: Throwable? = captured.failure

    /** Returns a defensive copy of the captured response body bytes. */
    public fun bodyBytes(): ByteArray = body.copyOf()

    /**
     * Decodes the captured response body bytes as a [String] using the charset declared in
     * [mediaType], falling back to UTF-8 when none is declared or unrecognized.
     */
    public fun bodyString(): String =
        if (body.isEmpty()) {
            ""
        } else {
            String(body, mediaType?.charset ?: Charsets.UTF_8)
        }

    /**
     * Decodes the captured error-response body into a value of [type] using [serde], returning
     * `null` when the captured body is empty or decoding fails.
     *
     * Because the body is already captured in memory, this method may be called repeatedly with
     * different target types. Exceptions from [serde] are logged at `DEBUG` and mapped to `null`;
     * [Error]s (including [VirtualMachineError]) propagate unchanged.
     */
    public fun <T : Any> decodeBodyOrNull(
        serde: Serde,
        type: TypeRef<T>,
    ): T? {
        if (body.isEmpty()) {
            return null
        }
        return try {
            asNullable(serde.decode(body, type))
        } catch (e: Exception) {
            logger.atDebug()
                .event("http.error.decode_failed")
                .cause(e)
                .log("ErrorResponse.decodeBodyOrNull: decoder threw; returning null")
            null
        }
    }

    override fun toString(): String =
        buildString {
            append("ErrorResponse(")
            append(status.code)
            status.name?.let { append(' ').append(it) }
            append(", ").append(method.name).append(' ').append(url)
            append(", bodyBytes=").append(body.size)
            if (isBodyTruncated) {
                append(" (truncated)")
            }
            append(')')
        }

    private class CapturedBody(
        val mediaType: MediaType?,
        val bytes: ByteArray,
        val isTruncated: Boolean,
        val failure: Throwable?,
    )

    public companion object {
        private val logger: ClientLogger = ClientLogger(ErrorResponse::class.java)

        /** Default maximum number of error-body bytes captured by [read] (1 MiB). */
        public const val DEFAULT_MAX_BODY_BYTES: Int = 1024 * 1024

        /**
         * Reads up to [maxBodyBytes] of [response]'s body into memory, closes [response] on every
         * path, and returns an immutable [ErrorResponse] holding no transport connection.
         *
         * Reading one byte past [maxBodyBytes] distinguishes an exact-fit body
         * (`isBodyTruncated == false`) from an oversized one (`isBodyTruncated == true`). If
         * reading fails with a non-cancellation [IOException], the bytes read so far are kept and
         * [isBodyTruncated] is `true`; cancellation or interruption surfaces as
         * [CallCancelledException] (or [CallTimeoutException]) with [response] closed.
         *
         * @param maxBodyBytes Maximum body bytes to keep, in `0..[Buffer.MAX_BYTE_ARRAY_SIZE]`.
         * @throws IllegalArgumentException if [maxBodyBytes] is out of range.
         * @throws CallCancelledException if the reading thread is interrupted.
         */
        @JvmStatic
        @JvmOverloads
        public fun read(
            response: Response,
            maxBodyBytes: Int = DEFAULT_MAX_BODY_BYTES,
        ): ErrorResponse =
            try {
                readInternal(response, maxBodyBytes, call = null)
            } catch (io: IOException) {
                throw io.toSdkException(null)
            }

        @JvmSynthetic
        @Throws(IOException::class)
        internal fun readInternal(
            response: Response,
            maxBodyBytes: Int = DEFAULT_MAX_BODY_BYTES,
            call: Call? = null,
        ): ErrorResponse {
            require(maxBodyBytes in 0..Buffer.MAX_BYTE_ARRAY_SIZE) {
                "maxBodyBytes must be in 0..${Buffer.MAX_BYTE_ARRAY_SIZE}, was $maxBodyBytes"
            }
            val method = response.request.method
            val redactedUrl = UrlRedactor.redact(response.request.url)
            val origin = UrlRedactor.origin(response.request.url)
            val status = response.status
            val headers = response.headers
            val responseBody = response.body
            val captured =
                if (responseBody === ResponseBody.EMPTY) {
                    CapturedBody(
                        mediaType = null,
                        bytes = ByteArray(0),
                        isTruncated = false,
                        failure = closeErrorResponse(response, call),
                    )
                } else {
                    captureBody(response, responseBody, maxBodyBytes, call)
                }
            return ErrorResponse(
                method = method,
                url = redactedUrl,
                status = status,
                headers = headers,
                captured = captured,
                origin = origin,
            )
        }

        @Throws(IOException::class)
        private fun captureBody(
            response: Response,
            responseBody: ResponseBody,
            maxBodyBytes: Int,
            call: Call?,
        ): CapturedBody {
            var mediaType: MediaType? = null
            var bytes = ByteArray(0)
            var truncated = false
            var bodyFailure: Throwable? = null
            var responseClosed = false
            var buffer: Buffer? = null
            try {
                mediaType = responseBody.mediaType()
                val buf = Io.provider.buffer()
                buffer = buf
                val src = responseBody.source()
                val limit = maxBodyBytes.toLong() + 1L
                var total = 0L
                while (total < limit) {
                    val toRead = minOf(IO_CHUNK_BYTES, limit - total)
                    val n = src.readStrict(buf, toRead)
                    if (n < 0L) {
                        break
                    }
                    total += n
                }
                if (total > maxBodyBytes.toLong()) {
                    truncated = true
                    bytes = if (maxBodyBytes == 0) ByteArray(0) else buf.readByteArray(maxBodyBytes.toLong())
                } else {
                    bytes = if (total == 0L) ByteArray(0) else buf.readByteArray()
                }
            } catch (io: IOException) {
                responseClosed = true
                bodyFailure = handleBodyReadIo(response, io, call)
                bytes = extractAvailableBytes(buffer, maxBodyBytes)
                truncated = true
            } catch (t: Throwable) {
                responseClosed = true
                throw closeSuppressing(response, t)
            } finally {
                closeQuietly(buffer)
            }
            if (!responseClosed) {
                bodyFailure = closeErrorResponse(response, call)
            }
            return CapturedBody(mediaType, bytes, truncated, bodyFailure)
        }

        private fun extractAvailableBytes(
            buffer: Buffer?,
            maxBodyBytes: Int,
        ): ByteArray {
            if (buffer == null) {
                return ByteArray(0)
            }
            val available = minOf(buffer.size, maxBodyBytes.toLong())
            return if (available > 0L) buffer.readByteArray(available) else ByteArray(0)
        }

        @Throws(IOException::class)
        private fun handleBodyReadIo(
            response: Response,
            io: IOException,
            call: Call?,
        ): Throwable {
            val abortOrCancel = checkErrorReadCancellation(io, call)
            if (abortOrCancel != null) {
                throw closeSuppressing(response, abortOrCancel)
            }
            val closed = closeSuppressing(response, io)
            if (closed is VirtualMachineError) {
                throw closed
            }
            return closed
        }

        @Throws(IOException::class)
        private fun closeErrorResponse(
            response: Response,
            call: Call?,
        ): Throwable? =
            try {
                response.closeBody()
                null
            } catch (io: IOException) {
                val abortOrCancel = checkErrorReadCancellation(io, call)
                if (abortOrCancel != null) {
                    throw abortOrCancel
                }
                io
            }

        private fun checkErrorReadCancellation(
            io: IOException,
            call: Call?,
        ): IOException? {
            if (call != null) {
                if (call.isSelfOrAncestorAborted()) {
                    return call.selfOrAncestorAbortException(io)
                }
                if (call.isCallDeadlineExceededNow()) {
                    call.cancel(byDeadline = true)
                    return DeadlineExceededException(CALL_DEADLINE_EXCEEDED, io)
                }
            }
            return if (io.reportsCancellation(call)) io else null
        }
    }
}
