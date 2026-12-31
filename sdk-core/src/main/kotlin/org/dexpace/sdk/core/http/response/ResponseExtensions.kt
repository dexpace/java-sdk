/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("ResponseExtensions")

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.IO_CHUNK_BYTES
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.io.readStrict
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerdeException
import org.dexpace.sdk.core.serde.TypeRef
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reads the entire response body into memory (up to [maxBytes]), closes the original response
 * body, and returns a copy whose body is an untracked, replayable in-memory [ResponseBody].
 *
 * Unlike [throwOnError]'s diagnostic buffer, this function NEVER silently truncates: if the body
 * contains more than [maxBytes] bytes, the original body is closed and an [IOException] is thrown.
 * Buffers grow incrementally with arriving bytes rather than pre-allocating to the declared
 * `Content-Length`. Returns this response unchanged when it has no body.
 *
 * @param maxBytes maximum permitted body size, in `0..(Int.MAX_VALUE - 8)`.
 * @throws IllegalArgumentException if [maxBytes] is outside `0..(Int.MAX_VALUE - 8)`.
 * @throws IOException if reading fails, the body exceeds [maxBytes], or the source returns `0`
 *   bytes for a positive read request.
 */
@Throws(IOException::class)
public fun Response.buffer(maxBytes: Long): Response {
    requireValidMaxBytes(maxBytes)
    val original = body ?: return this
    val mediaType: MediaType?
    val bytes: ByteArray
    try {
        mediaType = original.mediaType()
        val buffer = Io.provider.buffer()
        val src = original.source()
        var total = 0L
        val limit = maxBytes + 1L
        while (total < limit) {
            val toRead = minOf(IO_CHUNK_BYTES, limit - total)
            val n = src.readStrict(buffer, toRead)
            if (n < 0L) {
                break
            }
            total += n
            if (total > maxBytes) {
                throw IOException("Response body exceeded maxBytes limit of $maxBytes")
            }
        }
        bytes = buffer.readByteArray()
    } catch (t: Throwable) {
        throw closeSuppressing(this, t)
    }
    closeBody()
    val replayable = ReplayableBytesResponseBody(mediaType, bytes)
    return newBuilder().body(replayable).build()
}

/**
 * Reads up to [maxBytes] bytes ahead from this response's body without consuming the rest of the
 * stream, returning a [PeekedResponse] that exposes a copy of the prefix alongside a single-use
 * response whose body replays the prefix before continuing from the live tail.
 *
 * Buffers grow incrementally with arriving bytes rather than pre-allocating to the declared
 * `Content-Length`. If an error occurs while reading the prefix, the original response is closed
 * and the error propagates. If this response has no body, returns an empty preview with this
 * response.
 *
 * @param maxBytes maximum number of prefix bytes to read ahead, in `0..(Int.MAX_VALUE - 8)`.
 * @throws IllegalArgumentException if [maxBytes] is outside `0..(Int.MAX_VALUE - 8)`.
 * @throws IOException if reading fails or the source returns `0` bytes for a positive read request.
 */
@Throws(IOException::class)
public fun Response.peek(maxBytes: Long): PeekedResponse {
    requireValidMaxBytes(maxBytes)
    val original = body ?: return PeekedResponse(this, ByteArray(0))
    val src: BufferedSource
    val prefix: ByteArray
    try {
        src = original.source()
        if (maxBytes == 0L) {
            prefix = ByteArray(0)
        } else {
            val buffer = Io.provider.buffer()
            var remaining = maxBytes
            while (remaining > 0L) {
                val toRead = minOf(IO_CHUNK_BYTES, remaining)
                val n = src.readStrict(buffer, toRead)
                if (n < 0L) {
                    break
                }
                remaining -= n
            }
            prefix = buffer.readByteArray()
        }
    } catch (t: Throwable) {
        throw closeSuppressing(this, t)
    }
    val peekedBody = PeekedResponseBody(original, src, prefix)
    val peekedResponse = newBuilder().body(peekedBody).build()
    val handle = this.abortHandle
    if (handle != null) {
        peekedResponse.abortHandle = handle
        this.abortHandle = null
    }
    return PeekedResponse(peekedResponse, prefix)
}

private fun requireValidMaxBytes(maxBytes: Long) {
    require(maxBytes in 0L..Buffer.MAX_BYTE_ARRAY_SIZE.toLong()) {
        "maxBytes must be in 0..${Buffer.MAX_BYTE_ARRAY_SIZE}, was $maxBytes"
    }
}

private class ReplayableBytesResponseBody(
    private val type: MediaType?,
    private val bytes: ByteArray,
) : ResponseBody() {
    override fun mediaType(): MediaType? = type

    override fun contentLength(): Long = bytes.size.toLong()

    override fun source(): BufferedSource = Io.provider.source(bytes)

    override fun close() {
        // Untracked in-memory copy; no transport resource to release.
    }
}

private class PeekedResponseBody(
    private val original: ResponseBody,
    tail: BufferedSource,
    prefix: ByteArray,
) : ResponseBody() {
    private val closed = AtomicBoolean(false)
    private val source = Io.provider.bufferedSource(PrefixThenTailSource(prefix, tail, closed, ::close))

    override fun mediaType(): MediaType? = original.mediaType()

    override fun contentLength(): Long = original.contentLength()

    override fun source(): BufferedSource = source

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            original.close()
        }
    }
}

private class PrefixThenTailSource(
    prefix: ByteArray,
    private val tail: BufferedSource,
    private val closed: AtomicBoolean,
    private val onClose: () -> Unit,
) : Source {
    private var prefix: ByteArray? = if (prefix.isEmpty()) null else prefix
    private var offset: Int = 0

    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (closed.get()) {
            throw IOException("Response body is closed")
        }
        require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
        if (byteCount == 0L) {
            return 0L
        }
        val bytes = prefix
        if (bytes != null) {
            val avail = bytes.size - offset
            val toWrite = minOf(byteCount, avail.toLong()).toInt()
            sink.write(bytes, offset, toWrite)
            offset += toWrite
            if (offset == bytes.size) {
                prefix = null
            }
            return toWrite.toLong()
        }
        return tail.read(sink, byteCount)
    }

    override fun close() {
        prefix = null
        onClose()
    }
}

/**
 * Returns this response unchanged when its status is not an error ([Status.isError] is `false` —
 * any 1xx, 2xx, or 3xx); otherwise reads an [org.dexpace.sdk.core.errors.ErrorResponse] snapshot,
 * closes this response, and throws the matching [HttpException] produced by [HttpException.from].
 *
 * Only 4xx/5xx responses are mapped, so a non-error, non-2xx response (e.g. a `304 Not Modified`
 * from a conditional request, or a `3xx` the Redirect plugin did not follow) is returned with its
 * body intact rather than having it consumed and an exception raised.
 *
 * @throws HttpException for any 4xx or 5xx response.
 */
public fun Response.throwOnError(): Response {
    if (!status.isError) {
        return this
    }
    throw HttpException.from(this)
}

/**
 * Decodes the response body as a [type]-typed value using [serde]'s deserializer, then closes
 * the response in a `finally` block.
 *
 * @param serde The [Serde] bundle whose [Serde.deserializer] is used for decoding.
 * @param type The target class token required for runtime type dispatch.
 * @throws SerdeException if the response body is `null`.
 */
public fun <T> Response.deserialize(
    serde: Serde,
    type: Class<T>,
): T = decodeAndClose(type) { serde.deserializer.deserialize(it, type) }

/**
 * Decodes the response body as the parametric type captured by [ref] using [serde]'s deserializer,
 * then closes the response in a `finally` block.
 *
 * This is the entry point for generic targets (`List<User>`, `Map<String, User>`) whose element
 * types a bare [Class] token would erase, and the parametric overload Java callers reach for (build
 * a `TypeRef` as an anonymous subclass, e.g. `new TypeRef<List<User>>() {}`). It requires a [serde]
 * whose [Serde.deserializer] resolves generics (e.g. `JacksonSerde`); a format-agnostic deserializer
 * throws [org.dexpace.sdk.core.serde.SerdeException] for a genuinely parametric [ref].
 *
 * @param serde The [Serde] bundle whose [Serde.deserializer] is used for decoding.
 * @param ref The captured generic target type.
 * @throws SerdeException if the response body is `null`.
 */
public fun <T> Response.deserialize(
    serde: Serde,
    ref: TypeRef<T>,
): T = decodeAndClose(ref.type) { serde.deserializer.deserialize(it, ref) }

private inline fun <T> Response.decodeAndClose(
    target: Any,
    decode: (InputStream) -> T,
): T {
    val result =
        try {
            val b = body ?: throw SerdeException("Response body is null — cannot deserialize into $target")
            decode(b.source().inputStream())
        } catch (t: Throwable) {
            throw closeSuppressing(this, t)
        }
    closeBody()
    return result
}

/**
 * Decodes the response body as a reified type [T] using [serde]'s deserializer, then closes
 * the response.
 *
 * This is Kotlin-only sugar over [deserialize]; Java callers should use the explicit `Class` or
 * `TypeRef` overload. It captures `T` as a [TypeRef], so a parametric target such as
 * `response.deserialize<List<User>>(serde)` reifies its full type and decodes correctly instead of
 * erasing to the raw class (which would heap-pollute). This routes through the `TypeRef` overload,
 * so it requires a [serde] that resolves generics for a parametric `T`.
 *
 * @param serde The [Serde] bundle whose deserializer is used for decoding.
 * @throws SerdeException if the response body is `null`.
 */
public inline fun <reified T> Response.deserialize(serde: Serde): T = deserialize(serde, object : TypeRef<T>() {})
