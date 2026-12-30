/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Built-in [BufferedSink] backed by a [SegmentBuffer] over an arbitrary [Sink] (CD-3, M46).
 *
 * Passes only complete segments downstream during writes, keeping any part-filled tail segment
 * buffered until more bytes arrive or [flush]/[close] is called.
 */
internal class JdkBufferedSink(
    private val downstream: Sink,
) : BufferedSink {
    private val buf = SegmentBuffer()
    private val closed = AtomicBoolean(false)

    override val buffer: Buffer
        get() = buf

    private fun checkOpen() {
        if (closed.get()) {
            throw IOException("sink closed")
        }
    }

    @Throws(IOException::class)
    private fun emitCompleteSegments() {
        val complete = buf.completeSegmentByteCount()
        if (complete > 0L) {
            downstream.write(buf, complete)
        }
    }

    @Throws(IOException::class)
    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        checkOpen()
        if (byteCount > source.size) {
            throw EOFException("byteCount=$byteCount exceeds source.size=${source.size}")
        }
        buf.write(source, byteCount)
        emitCompleteSegments()
    }

    @Throws(IOException::class)
    override fun write(source: ByteArray): BufferedSink = write(source, 0, source.size)

    @Throws(IOException::class)
    override fun write(
        source: ByteArray,
        offset: Int,
        byteCount: Int,
    ): BufferedSink {
        checkArrayBounds(source.size, offset, byteCount)
        checkOpen()
        var pos = offset
        var left = byteCount
        while (left > 0) {
            val seg = buf.writableSegment()
            val step = minOf(seg.writable, left)
            System.arraycopy(source, pos, seg.bytes, seg.end, step)
            seg.end += step
            buf.size += step
            pos += step
            left -= step
            if (seg.writable == 0) {
                emitCompleteSegments()
            }
        }
        return this
    }

    @Throws(IOException::class)
    override fun writeAll(source: Source): Long {
        checkOpen()
        var total = 0L
        while (true) {
            val read = source.readStrict(buf, READ_CHUNK_BYTES)
            if (read == -1L) break
            total += read
            emitCompleteSegments()
        }
        return total
    }

    @Throws(IOException::class)
    override fun writeUtf8(string: String): BufferedSink {
        checkOpen()
        buf.writeUtf8(string)
        emitCompleteSegments()
        return this
    }

    @Throws(IOException::class)
    override fun writeUtf8(
        string: String,
        beginIndex: Int,
        endIndex: Int,
    ): BufferedSink {
        checkOpen()
        buf.writeUtf8(string, beginIndex, endIndex)
        emitCompleteSegments()
        return this
    }

    @Throws(IOException::class)
    override fun writeString(
        string: String,
        charset: Charset,
    ): BufferedSink {
        checkOpen()
        buf.writeString(string, charset)
        emitCompleteSegments()
        return this
    }

    @Throws(IOException::class)
    override fun flush() {
        checkOpen()
        if (buf.size > 0L) {
            downstream.write(buf, buf.size)
        }
        downstream.flush()
    }

    @Throws(IOException::class)
    override fun outputStream(): OutputStream {
        checkOpen()
        return object : OutputStream() {
            override fun write(b: Int) {
                checkOpen()
                buf.writeByte(b)
                emitCompleteSegments()
            }

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                checkOpen()
                buf.write(b, off, len)
                emitCompleteSegments()
            }

            override fun flush() {
                this@JdkBufferedSink.flush()
            }

            override fun close() {
                this@JdkBufferedSink.close()
            }
        }
    }

    @Throws(IOException::class)
    override fun emit(): BufferedSink {
        checkOpen()
        if (buf.size > 0L) {
            downstream.write(buf, buf.size)
        }
        return this
    }

    @Throws(IOException::class)
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        var thrown: Throwable? = null
        try {
            if (buf.size > 0L) {
                downstream.write(buf, buf.size)
            }
        } catch (t: Throwable) {
            thrown = t
        }
        try {
            downstream.close()
        } catch (t: Throwable) {
            thrown = mergeCloseError(thrown, t)
        }
        if (thrown != null) {
            throw thrown
        }
    }

    private fun mergeCloseError(
        primary: Throwable?,
        secondary: Throwable,
    ): Throwable {
        if (primary == null) return secondary
        if (secondary is VirtualMachineError && primary !is VirtualMachineError) {
            secondary.addSuppressed(primary)
            return secondary
        }
        if (secondary !== primary) {
            primary.addSuppressed(secondary)
        }
        return primary
    }
}

/**
 * [Sink] draining directly from a [SegmentBuffer]'s segments into an [OutputStream] with zero
 * intermediate array allocation, or in chunked slices for a foreign [Buffer].
 */
internal class OutputStreamSink(
    private val output: OutputStream,
) : Sink {
    @Throws(IOException::class)
    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        if (byteCount > source.size) {
            throw EOFException("byteCount=$byteCount exceeds source.size=${source.size}")
        }
        if (byteCount == 0L) return
        if (source is SegmentBuffer) {
            source.drainTo(output, byteCount)
            return
        }
        var left = byteCount
        while (left > 0L) {
            val step = minOf(left, READ_CHUNK_BYTES)
            output.write(source.readByteArray(step))
            left -= step
        }
    }

    @Throws(IOException::class)
    override fun flush() {
        output.flush()
    }

    @Throws(IOException::class)
    override fun close() {
        output.close()
    }
}
