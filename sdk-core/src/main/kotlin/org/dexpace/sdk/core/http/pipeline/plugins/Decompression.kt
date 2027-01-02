/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.SlotKind
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.StreamedResponseBody
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.IO_CHUNK_BYTES_INT
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.io.readStrict
import java.io.IOException
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Built-in transparent HTTP response decompression plugin occupying the innermost pipeline slot
 * before the transport (`PIPE-46`, `PLUG-19`).
 *
 * Because this slot sits inside [Logging], downstream body previews see decoded readable text.
 *
 * ## Negotiation and pass-through
 * Adds `Accept-Encoding: gzip, deflate` to outgoing requests unless the request:
 * - already specifies `Accept-Encoding`,
 * - specifies a `Range` header,
 * - uses the `HEAD` method, or
 * - specifies `Accept: text/event-stream`.
 *
 * Responses are decoded **only** when this plugin added `Accept-Encoding` itself; a caller that
 * explicitly sets `Accept-Encoding` receives the wire bytes unchanged. The returned [Response]
 * always carries the request this slot was given (without the added `Accept-Encoding` header) so
 * subsequent pagination or derived requests do not look like an explicit caller choice.
 *
 * ## Supported codings and limits
 * Decodes `gzip`, `x-gzip`, and `deflate` (both RFC 1950 zlib-wrapped and RFC 1951 raw deflate)
 * in any letter case, from the outermost coding inward, stopping at the first unknown coding and
 * leaving any undecoded codings in `Content-Encoding`. Any response naming more than two codings
 * is delivered as received to bound expansion chains. Brotli (`br`) and Zstandard (`zstd`) are
 * intentionally left out of scope while the decompression slot remains internal.
 *
 * When a response body is decoded, `Content-Length` is removed, [ResponseBody.contentLength]
 * returns `-1`, and decoding begins lazily on the first read. Bodyless responses (`204`, `304`,
 * or [ResponseBody.EMPTY]) keep their headers unchanged.
 *
 * ## Size limits and `ETag`
 * Streaming reads via [ResponseBody.bytes], [ResponseBody.string], or [ResponseBody.source] have
 * no built-in size cap; for untrusted payloads, bound memory with
 * [org.dexpace.sdk.core.http.response.buffer].
 *
 * `ETag` headers are preserved as received (typically naming the compressed representation);
 * send `Accept-Encoding: identity` on a read whose `ETag` will later guard an `If-Match` write.
 *
 * ## Thread-safety
 * Stateless singleton ([INSTANCE]); safe to share across all pipelines and concurrent calls.
 */
public class Decompression private constructor() : HttpPlugin {
    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.configureSlot(SlotKind.DECOMPRESSION, DecompressionStage)
    }

    override fun toString(): String = "Decompression()"

    public companion object {
        /** Reserved built-in plugin id (`"dexpace.decompression"`). */
        public const val ID: String = "dexpace.decompression"

        /** Shared stateless [Decompression] plugin instance. */
        @JvmField
        public val INSTANCE: Decompression = Decompression()
    }
}

private const val ACCEPT_ENCODING_VALUE: String = "gzip, deflate"
private const val MAX_CODINGS: Int = 2
private const val ZLIB_CM_DEFLATE: Int = 8
private const val ZLIB_MAX_CINFO: Int = 7
private const val ZLIB_HEADER_MODULUS: Int = 31
private const val BYTE_MASK: Int = 0xFF
private const val LOW_NIBBLE_MASK: Int = 0x0F
private const val HIGH_NIBBLE_SHIFT: Int = 4
private const val BYTE_SHIFT: Int = 8

private enum class SupportedCoding {
    GZIP,
    DEFLATE,
}

internal object DecompressionStage : SlotStage {
    override val description: String = "Decompression(gzip, deflate)"

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        if (!shouldAdvertiseEncoding(request)) {
            return call.descend(nextStage, request, chainAttributes)
        }
        val outgoing = request.newBuilder().setHeader(HttpHeaderName.ACCEPT_ENCODING, ACCEPT_ENCODING_VALUE).build()
        val raw = call.descend(nextStage, outgoing, chainAttributes)
        return decodeResponse(call, request, raw)
    }

    private fun shouldAdvertiseEncoding(request: Request): Boolean =
        request.method != Method.HEAD &&
            request.headers.get(HttpHeaderName.ACCEPT_ENCODING) == null &&
            request.headers.get(HttpHeaderName.RANGE) == null &&
            request.headers.values(HttpHeaderName.ACCEPT).none { acceptsEventStream(it) }

    private fun acceptsEventStream(headerValue: String): Boolean {
        var cursor = 0
        val len = headerValue.length
        while (cursor < len) {
            val comma = headerValue.indexOf(',', cursor)
            val end = if (comma < 0) len else comma
            val semi = headerValue.indexOf(';', cursor)
            val mediaEnd = if (semi in cursor until end) semi else end
            val mediaType = headerValue.substring(cursor, mediaEnd).trim()
            if (mediaType.equals("text/event-stream", ignoreCase = true)) {
                return true
            }
            cursor = end + 1
        }
        return false
    }

    private fun decodeResponse(
        call: Call,
        originalRequest: Request,
        raw: Response,
    ): Response {
        val hasBody =
            raw.status != Status.NO_CONTENT &&
                raw.status != Status.NOT_MODIFIED &&
                raw.body !== ResponseBody.EMPTY
        if (!hasBody) {
            return restoreRequestOnly(raw, originalRequest)
        }
        val codings = parseContentCodings(raw.headers.values(HttpHeaderName.CONTENT_ENCODING))
        if (codings.isEmpty() || codings.size > MAX_CODINGS) {
            return restoreRequestOnly(raw, originalRequest)
        }
        val toDecode = ArrayList<SupportedCoding>(codings.size)
        var remainingCount = codings.size
        for (i in codings.lastIndex downTo 0) {
            val parsed = parseSupportedCoding(codings[i]) ?: break
            toDecode.add(parsed)
            remainingCount = i
        }
        if (toDecode.isEmpty()) {
            return restoreRequestOnly(raw, originalRequest)
        }
        val abortAttempt: () -> Unit = {
            call.fireAbortHooks(finalAbort = false)
            call.clearExpiredAttemptAbortMarker()
        }
        val decodedBody =
            StreamedResponseBody(
                delegate = raw.body,
                mediaType = raw.body.mediaType(),
                contentLength = -1L,
                abort = abortAttempt,
            ) { wireSource ->
                DecompressingSource(wireSource, toDecode)
            }
        val withNewBody = raw.withBody(decodedBody)
        val builder =
            withNewBody.newBuilder()
                .request(originalRequest)
                .removeHeader(HttpHeaderName.CONTENT_LENGTH)
        if (remainingCount == 0) {
            builder.removeHeader(HttpHeaderName.CONTENT_ENCODING)
        } else {
            builder.setHeader(
                HttpHeaderName.CONTENT_ENCODING.rawName,
                codings.subList(0, remainingCount).joinToString(", "),
            )
        }
        return builder.build()
    }

    private fun restoreRequestOnly(
        raw: Response,
        originalRequest: Request,
    ): Response =
        if (raw.request === originalRequest) {
            raw
        } else {
            raw.newBuilder().request(originalRequest).build()
        }

    private fun parseContentCodings(values: List<String>): List<String> {
        if (values.isEmpty()) {
            return emptyList()
        }
        val tokens = ArrayList<String>(values.size)
        for (i in values.indices) {
            val value = values[i]
            var cursor = 0
            val len = value.length
            while (cursor < len) {
                val comma = value.indexOf(',', cursor)
                val end = if (comma < 0) len else comma
                val token = value.substring(cursor, end).trim()
                if (token.isNotEmpty()) {
                    tokens.add(token)
                }
                cursor = end + 1
            }
        }
        return tokens
    }

    private fun parseSupportedCoding(token: String): SupportedCoding? =
        when (token.lowercase(Locale.ROOT)) {
            "gzip", "x-gzip" -> SupportedCoding.GZIP
            "deflate" -> SupportedCoding.DEFLATE
            else -> null
        }
}

/**
 * Lazily opens up to two decoder layers ([SupportedCoding.GZIP] / [SupportedCoding.DEFLATE]) on the
 * first read, returning EOF directly on a 0-byte body and ensuring every allocated [Inflater] is
 * ended on close or initialization failure (`PLUG-19`).
 */
private class DecompressingSource(
    private val wireSource: BufferedSource,
    private val layers: List<SupportedCoding>,
) : Source {
    private var initialized: Boolean = false
    private var emptyBody: Boolean = false
    private var initFailure: Throwable? = null
    private var outerStream: InputStream? = null
    private val inflaters: ArrayList<Inflater> = ArrayList(layers.size)
    private var scratch: ByteArray? = null

    @Throws(IOException::class)
    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        if (byteCount == 0L) {
            return 0L
        }
        if (!initialized) {
            initialize()
        }
        initFailure?.let { throw IOException("Decompression stream failed to initialize", it) }
        if (emptyBody) {
            return -1L
        }
        val stream = checkNotNull(outerStream)
        val buf = scratch ?: ByteArray(IO_CHUNK_BYTES_INT).also { scratch = it }
        val toRead = minOf(byteCount, buf.size.toLong()).toInt()
        val n = stream.read(buf, 0, toRead)
        if (n < 0) {
            return -1L
        }
        if (n == 0) {
            throw IOException("Decompression stream returned 0 bytes for len=$toRead")
        }
        sink.write(buf, 0, n)
        return n.toLong()
    }

    @Throws(IOException::class)
    private fun initialize() {
        initialized = true
        val base = NonZeroAvailableSourceInputStream(wireSource)
        var current: InputStream = base
        try {
            val firstByte = base.read()
            if (firstByte < 0) {
                base.close()
                emptyBody = true
                return
            }
            val pb = PushbackInputStream(base, 2)
            pb.unread(firstByte)
            current = NonZeroAvailableStream(pb)
            for (i in layers.indices) {
                current = wrapLayer(current, layers[i])
                if (i + 1 < layers.size) {
                    current = NonZeroAvailableStream(current)
                }
            }
            outerStream = current
        } catch (t: Throwable) {
            val combined = checkNotNull(closeDecompressionResources(current, inflaters, t))
            initFailure = combined
            throw combined
        }
    }

    @Throws(IOException::class)
    private fun wrapLayer(
        input: InputStream,
        coding: SupportedCoding,
    ): InputStream =
        when (coding) {
            SupportedCoding.GZIP -> GZIPInputStream(input)
            SupportedCoding.DEFLATE -> openDeflateStream(input)
        }

    @Throws(IOException::class)
    private fun openDeflateStream(input: InputStream): InputStream {
        val pb = PushbackInputStream(input, 2)
        val b0 = pb.read()
        if (b0 < 0) {
            val inf = Inflater(true)
            inflaters.add(inf)
            return InflaterInputStream(DummyTrailingZeroInputStream(pb), inf)
        }
        val b1 = pb.read()
        val isZlib: Boolean
        if (b1 < 0) {
            pb.unread(b0)
            isZlib = false
        } else {
            pb.unread(b1)
            pb.unread(b0)
            isZlib = isValidZlibHeader(b0, b1)
        }
        val inf = Inflater(!isZlib)
        inflaters.add(inf)
        val sourceStream: InputStream = if (isZlib) pb else DummyTrailingZeroInputStream(pb)
        return InflaterInputStream(sourceStream, inf)
    }

    @Throws(IOException::class)
    override fun close() {
        val stream = outerStream
        outerStream = null
        closeDecompressionResources(stream, inflaters, primary = null)?.let { throw it }
    }
}

@JvmSynthetic
internal fun closeDecompressionResources(
    stream: InputStream?,
    inflaters: MutableList<Inflater>,
    primary: Throwable?,
): Throwable? {
    var failure = primary
    if (stream != null) {
        try {
            stream.close()
        } catch (t: Throwable) {
            failure = mergeDecompressionError(failure, t)
        }
    }
    for (i in inflaters.lastIndex downTo 0) {
        try {
            inflaters[i].end()
        } catch (t: Throwable) {
            failure = mergeDecompressionError(failure, t)
        }
    }
    inflaters.clear()
    return failure
}

private fun mergeDecompressionError(
    primary: Throwable?,
    secondary: Throwable,
): Throwable =
    when {
        primary == null -> secondary
        primary !is VirtualMachineError && secondary is VirtualMachineError -> {
            secondary.addSuppressed(primary)
            secondary
        }
        else -> {
            if (secondary !== primary) {
                primary.addSuppressed(secondary)
            }
            primary
        }
    }

private fun isValidZlibHeader(
    cmf: Int,
    flg: Int,
): Boolean {
    val cm = cmf and LOW_NIBBLE_MASK
    val cinfo = (cmf ushr HIGH_NIBBLE_SHIFT) and LOW_NIBBLE_MASK
    return cm == ZLIB_CM_DEFLATE &&
        cinfo <= ZLIB_MAX_CINFO &&
        (((cmf shl BYTE_SHIFT) or flg) % ZLIB_HEADER_MODULUS == 0)
}

/**
 * [InputStream] over [BufferedSource] whose [available] returns `0` only once EOF has been reached
 * so [GZIPInputStream] never drops trailing gzip members delivered in separate chunks, and
 * whose [close] is a no-op so [StreamedResponseBody] owns closing the raw delegate.
 */
private class NonZeroAvailableSourceInputStream(
    private val source: BufferedSource,
) : InputStream() {
    private val singleByte: ByteArray = ByteArray(1)
    private val scratch: Buffer = Io.provider.buffer()
    private var exhausted: Boolean = false

    @Throws(IOException::class)
    override fun read(): Int {
        val n = read(singleByte, 0, 1)
        return if (n < 0) -1 else singleByte[0].toInt() and BYTE_MASK
    }

    @Throws(IOException::class)
    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (len == 0) {
            return 0
        }
        if (exhausted) {
            return -1
        }
        if (scratch.size == 0L) {
            val n = source.readStrict(scratch, len.toLong())
            if (n < 0L) {
                exhausted = true
                return -1
            }
        }
        val toCopy = minOf(len.toLong(), scratch.size).toInt()
        val copied = scratch.readByteArray(toCopy.toLong())
        System.arraycopy(copied, 0, b, off, toCopy)
        return toCopy
    }

    override fun available(): Int = if (exhausted) 0 else 1

    override fun close() {
        scratch.close()
    }
}

/**
 * Wraps an [InputStream] so [available] returns `0` only after [read] has observed `-1`, keeping
 * multi-member [GZIPInputStream] decoding intact across pushback and stacked layers.
 */
private class NonZeroAvailableStream(
    private val delegate: InputStream,
) : InputStream() {
    private var exhausted: Boolean = false

    @Throws(IOException::class)
    override fun read(): Int {
        if (exhausted) {
            return -1
        }
        val b = delegate.read()
        if (b < 0) {
            exhausted = true
        }
        return b
    }

    @Throws(IOException::class)
    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (len == 0) {
            return 0
        }
        if (exhausted) {
            return -1
        }
        val n = delegate.read(b, off, len)
        if (n < 0) {
            exhausted = true
        }
        return n
    }

    override fun available(): Int = if (exhausted) 0 else 1

    @Throws(IOException::class)
    override fun close() {
        delegate.close()
    }
}

/**
 * Appends one extra trailing `0x00` byte at EOF as required by `java.util.zip.Inflater(true)`
 * when decoding raw RFC 1951 deflate streams.
 */
private class DummyTrailingZeroInputStream(
    private val delegate: InputStream,
) : InputStream() {
    private var emittedDummy: Boolean = false

    @Throws(IOException::class)
    override fun read(): Int {
        if (emittedDummy) {
            return -1
        }
        val b = delegate.read()
        if (b >= 0) {
            return b
        }
        emittedDummy = true
        return 0
    }

    @Throws(IOException::class)
    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (len == 0) {
            return 0
        }
        if (emittedDummy) {
            return -1
        }
        val n = delegate.read(b, off, len)
        if (n >= 0) {
            return n
        }
        emittedDummy = true
        b[off] = 0
        return 1
    }

    @Throws(IOException::class)
    override fun close() {
        delegate.close()
    }
}
