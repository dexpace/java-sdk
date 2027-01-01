/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.BodyTooLargeException
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.QueryParams
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.CountingRequestBody
import org.dexpace.sdk.core.io.IO_CHUNK_BYTES
import org.dexpace.sdk.core.io.IO_CHUNK_BYTES_INT
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.io.checkArrayBounds
import org.dexpace.sdk.core.io.readStrict
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerdeException
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.encodeToBytes
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URLEncoder
import java.nio.CharBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.IllegalCharsetNameException
import java.nio.charset.UnsupportedCharsetException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The payload portion of an HTTP request.
 *
 * A body produces bytes on demand via [writeTo]; the transport drives the write. Concrete
 * implementations differ on whether they can be replayed (see [isReplayable]) — that
 * property is what retry and redirect logic query before re-sending a request.
 *
 * ## Thread-safety
 *
 * Implementations are not required to be thread-safe. Concurrent [writeTo] on the same
 * instance is undefined; the built-in stream-backed body uses an atomic guard to fail loudly
 * rather than silently emitting corrupt bytes.
 */
public abstract class RequestBody {
    /** Returns the media type of the request body, or `null` when unspecified. */
    public abstract fun mediaType(): MediaType?

    /** Returns the number of bytes that will be written to [writeTo], or `-1` if unknown. */
    public open fun contentLength(): Long = -1L

    /**
     * Returns true when [writeTo] can be invoked more than once and produces the same bytes
     * on every call.
     *
     * Default: `false`. Subclasses backed by replayable sources (byte arrays, strings, files,
     * encoded values, form bodies) override to return `true`.
     */
    public open fun isReplayable(): Boolean = false

    /**
     * Writes the body to [sink]. Called once per send attempt; replayable bodies may have
     * this method invoked multiple times across retries.
     *
     * @throws IOException if an I/O error occurs while writing.
     */
    @Throws(IOException::class)
    public abstract fun writeTo(sink: BufferedSink)

    /**
     * Returns this body when [isReplayable] is already `true`; otherwise drains [writeTo] once into
     * an in-memory copy of at most [maxBytes] bytes and returns a replayable [RequestBody].
     *
     * Fails before invoking [writeTo] when [contentLength] already exceeds [maxBytes], and fails
     * immediately during streaming the moment written bytes would cross [maxBytes], throwing
     * [BodyTooLargeException] in both cases.
     *
     * **Stream consumption.** When this body is single-use and passes the pre-check, [writeTo]
     * consumes it. Continue using the returned body, not `this`.
     *
     * @param maxBytes maximum permitted byte count, in `0..[Buffer.MAX_BYTE_ARRAY_SIZE]`.
     * @throws IllegalArgumentException if [maxBytes] is outside `0..[Buffer.MAX_BYTE_ARRAY_SIZE]`.
     * @throws BodyTooLargeException if the declared length or written bytes exceed [maxBytes].
     * @throws IOException if writing from this body fails.
     */
    @Throws(IOException::class)
    public fun toReplayable(maxBytes: Long): RequestBody {
        require(maxBytes in 0L..Buffer.MAX_BYTE_ARRAY_SIZE.toLong()) {
            "maxBytes must be in 0..${Buffer.MAX_BYTE_ARRAY_SIZE}, was $maxBytes"
        }
        if (isReplayable()) {
            return this
        }
        if (this is CountingRequestBody) {
            return rewrap(uncounted().toReplayable(maxBytes))
        }
        val declaredLength = contentLength()
        if (declaredLength > maxBytes) {
            throw BodyTooLargeException(
                "Request body declared length $declaredLength exceeds maxBytes limit of $maxBytes",
            )
        }
        val captured = Io.provider.buffer()
        try {
            val sink = CappingBufferedSink(captured, maxBytes)
            writeTo(sink)
            sink.flush()
            return ByteArrayRequestBody(captured.readByteArray(), mediaType())
        } finally {
            captured.close()
        }
    }

    /**
     * Factory entry points for the built-in body shapes. Java callers use `RequestBody.create(...)`,
     * `RequestBody.form(...)`, and `RequestBody.encoded(...)`.
     */
    public companion object {
        /**
         * Creates a replayable request body backed by the given byte array. Every [writeTo]
         * call writes the same bytes; safe for retries.
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            bytes: ByteArray,
            mediaType: MediaType? = null,
        ): RequestBody = ByteArrayRequestBody(bytes, mediaType)

        /**
         * Creates a replayable request body by encoding [content] using the charset declared in
         * [mediaType], or UTF-8 when [mediaType] is `null` or declares no `charset` parameter.
         *
         * Encoding is strict: an unknown or non-encodable `charset` parameter, malformed UTF-16
         * surrogate sequence, or character that the declared charset cannot represent throws
         * [IllegalArgumentException] rather than falling back to UTF-8 or substituting `?`.
         *
         * @throws IllegalArgumentException if [mediaType] declares an unrecognized/unsupported
         *   charset or [content] contains a character that cannot be encoded in that charset.
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            content: String,
            mediaType: MediaType? = null,
        ): RequestBody {
            val charset = resolveStrictCharset(mediaType)
            return ByteArrayRequestBody(encodeStrict(content, charset), mediaType)
        }

        /**
         * Creates a **one-shot** request body backed by [input].
         *
         * One write only: [isReplayable] is always `false` regardless of whether [input] supports
         * `mark`/`reset`. A second [writeTo] throws [IllegalStateException]. Call
         * [toReplayable] before sending if retries are required.
         *
         * **Stream ownership.** The caller keeps ownership of [input] and is responsible for
         * closing it; the SDK never closes [input].
         *
         * @param input stream to read bytes from during a single [writeTo].
         * @param contentLength exact byte count to copy from [input], or `-1` to stream until EOF.
         * @param mediaType optional `Content-Type` for the body.
         * @throws IllegalArgumentException if [contentLength] is less than `-1`.
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            input: InputStream,
            contentLength: Long = -1L,
            mediaType: MediaType? = null,
        ): RequestBody {
            require(contentLength == -1L || contentLength >= 0L) {
                "contentLength must be -1 or non-negative, was $contentLength"
            }
            return OneShotInputStreamRequestBody(input, contentLength, mediaType)
        }

        /**
         * Creates a replayable file-backed request body. Equivalent to constructing
         * [FileRequestBody] directly.
         *
         * @throws IOException if the file does not exist or its size cannot be read.
         */
        @JvmStatic
        @JvmOverloads
        @Throws(IOException::class)
        public fun create(
            file: Path,
            mediaType: MediaType? = null,
            offset: Long = 0L,
            length: Long = -1L,
        ): RequestBody = FileRequestBody(file, mediaType, offset, length)

        /**
         * Creates a replayable `application/x-www-form-urlencoded` body from [fields], preserving
         * exact field order and repeated names and encoding in UTF-8 per the WHATWG URL Standard.
         */
        @JvmStatic
        public fun form(fields: QueryParams): RequestBody {
            val encoded =
                fields.entries().joinToString("&") { entry ->
                    "${URLEncoder.encode(entry.key, "UTF-8")}=${URLEncoder.encode(entry.value, "UTF-8")}"
                }
            return ByteArrayRequestBody(
                encoded.toByteArray(Charsets.UTF_8),
                CommonMediaTypes.APPLICATION_FORM_URLENCODED,
            )
        }

        /**
         * Creates a replayable request body by encoding [value] with its declared [type] through
         * [serde] immediately.
         *
         * Because encoding runs eagerly before any request is sent, a [SerdeException] raised here
         * reports `mayHaveReachedServer = false` (promoted to `true` if thrown from a hook after
         * an earlier attempt may already have reached a server).
         *
         * The [mediaType] defaults to [Serde.mediaType] (typically `application/json`). Pass an
         * explicit [mediaType] to override the `Content-Type` without changing the serde's default.
         */
        @JvmStatic
        @JvmOverloads
        public fun <T : Any> encoded(
            serde: Serde,
            value: T,
            type: TypeRef<T>,
            mediaType: MediaType = serde.mediaType,
        ): RequestBody {
            val bytes =
                try {
                    serde.encodeToBytes(value, type)
                } catch (e: SerdeException) {
                    e.markNotReachedServer()
                    throw e
                }
            return create(bytes, mediaType)
        }

        private fun resolveStrictCharset(mediaType: MediaType?): Charset {
            val rawName = mediaType?.parameters?.get("charset") ?: return Charsets.UTF_8
            return try {
                Charset.forName(rawName)
            } catch (e: IllegalCharsetNameException) {
                throw IllegalArgumentException("Unsupported or invalid charset '$rawName' in Content-Type", e)
            } catch (e: UnsupportedCharsetException) {
                throw IllegalArgumentException("Unsupported charset '$rawName' in Content-Type", e)
            }
        }

        private fun encodeStrict(
            content: String,
            charset: Charset,
        ): ByteArray {
            val encoder =
                try {
                    charset.newEncoder()
                } catch (e: UnsupportedOperationException) {
                    throw IllegalArgumentException("Charset '${charset.name()}' does not support encoding", e)
                }
            encoder
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val encoded =
                try {
                    encoder.encode(CharBuffer.wrap(content))
                } catch (e: CharacterCodingException) {
                    throw IllegalArgumentException(
                        "Content contains a character that cannot be encoded in charset '${charset.name()}'",
                        e,
                    )
                }
            val bytes = ByteArray(encoded.remaining())
            encoded.get(bytes)
            return bytes
        }
    }
}

/** Replayable body backed by a byte array. */
private class ByteArrayRequestBody(
    private val bytes: ByteArray,
    private val mediaType: MediaType?,
) : RequestBody() {
    override fun mediaType(): MediaType? = mediaType

    override fun contentLength(): Long = bytes.size.toLong()

    override fun isReplayable(): Boolean = true

    override fun writeTo(sink: BufferedSink) {
        sink.write(bytes)
    }
}

/**
 * Non-replayable body — reads [input] once without closing it. The `consumed` flag is an
 * [AtomicBoolean] so concurrent `writeTo` calls cannot both pass the guard; the loser sees
 * [IllegalStateException].
 */
private class OneShotInputStreamRequestBody(
    private val input: InputStream,
    private val length: Long,
    private val mediaType: MediaType?,
) : RequestBody() {
    private val consumed = AtomicBoolean(false)

    override fun mediaType(): MediaType? = mediaType

    override fun contentLength(): Long = length

    override fun writeTo(sink: BufferedSink) {
        check(consumed.compareAndSet(false, true)) {
            "OneShotInputStreamRequestBody.writeTo was already called — the underlying stream " +
                "is exhausted. Call toReplayable(maxBytes) BEFORE writeTo if retries may be needed."
        }
        if (length >= 0L) {
            copyExactly(input, sink, length)
        } else {
            copyAll(input, sink)
        }
    }
}

/**
 * [BufferedSink] that writes into [target] and throws [BodyTooLargeException] the instant any write
 * would exceed [maxBytes], avoiding buffering past the caller's cap.
 */
private class CappingBufferedSink(
    private val target: Buffer,
    private val maxBytes: Long,
) : BufferedSink {
    private var written: Long = 0L
    private var closed: Boolean = false

    private fun checkOpen() {
        if (closed) {
            throw IOException("Sink is closed")
        }
    }

    private fun reserve(additional: Long) {
        checkOpen()
        if (additional > maxBytes - written) {
            throw BodyTooLargeException("Request body exceeded maxBytes limit of $maxBytes")
        }
    }

    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
        reserve(byteCount)
        if (byteCount == 0L) return
        target.write(source, byteCount)
        written += byteCount
    }

    override fun write(source: ByteArray): BufferedSink {
        reserve(source.size.toLong())
        if (source.isNotEmpty()) {
            target.write(source)
            written += source.size.toLong()
        }
        return this
    }

    override fun write(
        source: ByteArray,
        offset: Int,
        byteCount: Int,
    ): BufferedSink {
        checkArrayBounds(source.size, offset, byteCount)
        reserve(byteCount.toLong())
        if (byteCount > 0) {
            target.write(source, offset, byteCount)
            written += byteCount.toLong()
        }
        return this
    }

    override fun writeAll(source: Source): Long {
        checkOpen()
        var total = 0L
        val scratch = Io.provider.buffer()
        try {
            while (true) {
                val remaining = maxBytes - written
                val toRead = minOf(IO_CHUNK_BYTES, remaining + 1L)
                val n = source.readStrict(scratch, toRead)
                if (n < 0L) break
                if (n > remaining) {
                    throw BodyTooLargeException("Request body exceeded maxBytes limit of $maxBytes")
                }
                target.write(scratch, n)
                written += n
                total += n
            }
        } finally {
            scratch.close()
        }
        return total
    }

    override fun writeUtf8(string: String): BufferedSink = write(string.toByteArray(Charsets.UTF_8))

    override fun writeUtf8(
        string: String,
        beginIndex: Int,
        endIndex: Int,
    ): BufferedSink {
        if (beginIndex < 0 || endIndex < beginIndex || endIndex > string.length) {
            throw IndexOutOfBoundsException("beginIndex=$beginIndex, endIndex=$endIndex, length=${string.length}")
        }
        return write(string.substring(beginIndex, endIndex).toByteArray(Charsets.UTF_8))
    }

    override fun writeString(
        string: String,
        charset: Charset,
    ): BufferedSink = write(string.toByteArray(charset))

    override fun outputStream(): OutputStream =
        object : OutputStream() {
            override fun write(b: Int) {
                this@CappingBufferedSink.write(byteArrayOf(b.toByte()))
            }

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                this@CappingBufferedSink.write(b, off, len)
            }

            override fun flush() {
                this@CappingBufferedSink.flush()
            }

            override fun close() {
                this@CappingBufferedSink.close()
            }
        }

    override fun flush() {
        checkOpen()
    }

    override fun close() {
        closed = true
    }
}

/**
 * Reads exactly [length] bytes from [input] and writes them to [sink] through a scratch array of
 * at most [chunkBytes], without closing [input].
 *
 * Treats a `read` return value of `0` as a stream contract violation rather than spinning —
 * `InputStream.read(byte[], off, len)` is required to read at least one byte when `len > 0`,
 * so a zero-return means the stream is broken.
 */
@JvmSynthetic
internal fun copyExactly(
    input: InputStream,
    sink: BufferedSink,
    length: Long,
    chunkBytes: Int = IO_CHUNK_BYTES_INT,
) {
    if (length == 0L) return // legitimate empty body — avoid the scratch allocation
    val chunk = ByteArray(minOf(chunkBytes.toLong(), length).toInt())
    var remaining = length
    while (remaining > 0) {
        val toRead = minOf(chunk.size.toLong(), remaining).toInt()
        val read = input.read(chunk, 0, toRead)
        if (read <= 0) {
            throw EOFException("Stream ended after ${length - remaining} of $length bytes (read=$read)")
        }
        sink.write(chunk, 0, read)
        remaining -= read
    }
}

/**
 * Reads from [input] until EOF (`-1`) and writes all bytes to [sink], without closing [input].
 * Treats a `0`-byte return from [InputStream.read] for a positive request as a broken stream.
 */
private fun copyAll(
    input: InputStream,
    sink: BufferedSink,
) {
    val chunk = ByteArray(IO_CHUNK_BYTES_INT)
    while (true) {
        val read = input.read(chunk, 0, chunk.size)
        if (read == -1) return
        if (read == 0) {
            throw IOException("InputStream.read returned 0 bytes for a positive request")
        }
        sink.write(chunk, 0, read)
    }
}
