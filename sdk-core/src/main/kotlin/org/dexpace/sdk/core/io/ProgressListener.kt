/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("TransferProgress")

package org.dexpace.sdk.core.io

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.StreamedResponseBody
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicReference

/**
 * Callback notified as bytes are written for an upload or read from a download (`BODY-42`).
 *
 * Runs synchronously on the thread doing the I/O; any exception thrown by [onProgress] fails the
 * transfer immediately.
 */
public fun interface ProgressListener {
    /**
     * Reports cumulative bytes transferred so far.
     *
     * @param transferredBytes cumulative bytes moved in the current upload attempt or download read.
     * @param totalBytes declared byte count of the body, or `-1` when unknown.
     */
    public fun onProgress(
        transferredBytes: Long,
        totalBytes: Long,
    )
}

/**
 * Returns a [RequestBody] wrapping this body that reports cumulative bytes written to [listener]
 * on each transfer (`BODY-42`).
 *
 * Each [RequestBody.writeTo] keeps its own independent counter starting from `0`, so retries report
 * fresh progress even while an abandoned attempt is still writing. Multipart bodies are counted as
 * encoded (boundaries and part headers included). Logging body previews and
 * [RequestBody.toReplayable] read the inner body directly without invoking [listener].
 */
public fun RequestBody.withProgress(listener: ProgressListener): RequestBody = CountingRequestBody(this, listener)

/**
 * Returns a [Response] wrapping this response's body that reports cumulative bytes read to
 * [listener] as the caller reads the body, transferring any active abort handle to the returned
 * response (`BODY-42`).
 */
public fun Response.withProgress(listener: ProgressListener): Response {
    val delegate = body
    val totalBytes = delegate.contentLength()
    val wrappedRef = AtomicReference<Response>()
    val counted =
        StreamedResponseBody(
            delegate = delegate,
            mediaType = delegate.mediaType(),
            contentLength = totalBytes,
            abort = { wrappedRef.get()?.fireAbortHandle() },
        ) { source ->
            CountingSource(source, totalBytes, listener)
        }
    val wrapped = withBody(counted)
    wrappedRef.set(wrapped)
    return wrapped
}

internal class CountingRequestBody(
    private val delegate: RequestBody,
    private val listener: ProgressListener,
) : RequestBody() {
    override fun mediaType(): MediaType? = delegate.mediaType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun isReplayable(): Boolean = delegate.isReplayable()

    @Throws(IOException::class)
    override fun writeTo(sink: BufferedSink) {
        delegate.writeTo(CountingBufferedSink(sink, delegate.contentLength(), listener))
    }

    /** Returns the innermost non-counting body so Logging previews and `toReplayable` do not fire listeners. */
    @JvmSynthetic
    internal fun uncounted(): RequestBody = if (delegate is CountingRequestBody) delegate.uncounted() else delegate

    /** Re-applies this wrapper chain over [inner] (used by [RequestBody.toReplayable]). */
    @JvmSynthetic
    internal fun rewrap(inner: RequestBody): RequestBody =
        if (delegate is CountingRequestBody) {
            CountingRequestBody(delegate.rewrap(inner), listener)
        } else {
            CountingRequestBody(inner, listener)
        }
}

private class CountingBufferedSink(
    private val delegate: BufferedSink,
    private val totalBytes: Long,
    private val listener: ProgressListener,
) : BufferedSink {
    private var transferred: Long = 0L

    private fun advance(bytes: Long) {
        if (bytes > 0L) {
            transferred += bytes
            listener.onProgress(transferred, totalBytes)
        }
    }

    @Throws(IOException::class)
    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        delegate.write(source, byteCount)
        advance(byteCount)
    }

    @Throws(IOException::class)
    override fun write(source: ByteArray): BufferedSink {
        delegate.write(source)
        advance(source.size.toLong())
        return this
    }

    @Throws(IOException::class)
    override fun write(
        source: ByteArray,
        offset: Int,
        byteCount: Int,
    ): BufferedSink {
        delegate.write(source, offset, byteCount)
        advance(byteCount.toLong())
        return this
    }

    @Throws(IOException::class)
    override fun writeAll(source: Source): Long {
        var written = 0L
        val scratch = Io.provider.buffer()
        try {
            while (true) {
                val n = source.readStrict(scratch, IO_CHUNK_BYTES)
                if (n < 0L) {
                    break
                }
                delegate.write(scratch, n)
                written += n
                advance(n)
            }
        } finally {
            scratch.close()
        }
        return written
    }

    @Throws(IOException::class)
    override fun writeUtf8(string: String): BufferedSink = write(string.toByteArray(Charsets.UTF_8))

    @Throws(IOException::class)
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

    @Throws(IOException::class)
    override fun writeString(
        string: String,
        charset: Charset,
    ): BufferedSink = write(string.toByteArray(charset))

    override fun outputStream(): OutputStream =
        object : OutputStream() {
            override fun write(b: Int) {
                this@CountingBufferedSink.write(byteArrayOf(b.toByte()))
            }

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                this@CountingBufferedSink.write(b, off, len)
            }

            override fun flush() {
                this@CountingBufferedSink.flush()
            }

            override fun close() {
                this@CountingBufferedSink.close()
            }
        }

    @Throws(IOException::class)
    override fun flush() {
        delegate.flush()
    }

    @Throws(IOException::class)
    override fun close() {
        delegate.close()
    }
}

private class CountingSource(
    private val delegate: BufferedSource,
    private val totalBytes: Long,
    private val listener: ProgressListener,
) : Source {
    private var transferred: Long = 0L

    @Throws(IOException::class)
    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        val n = delegate.readStrict(sink, byteCount)
        if (n > 0L) {
            transferred += n
            listener.onProgress(transferred, totalBytes)
        }
        return n
    }

    override fun close() {
        // StreamedResponseBody.release() closes the underlying ResponseBody once.
    }
}
