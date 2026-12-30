/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Built-in [BufferedSource] backed by a [SegmentBuffer] over an arbitrary [Source] (CD-3).
 *
 * [close] flips the atomic closed flag (and [rootClosed] on the root instance so outstanding
 * [peek] views observe closure across threads) and leaves [buf]'s segments untouched because
 * another thread may be reading them concurrently.
 */
internal class JdkBufferedSource private constructor(
    private val upstream: Source,
    private val rootClosed: AtomicBoolean,
    private val isRoot: Boolean,
) : BufferedSource {
    private val buf = SegmentBuffer()
    private val closed = AtomicBoolean(false)
    private var upstreamExhausted: Boolean = false

    internal constructor(upstream: Source) : this(upstream, AtomicBoolean(false), isRoot = true)

    override val buffer: Buffer
        get() = buf

    internal fun isClosed(): Boolean = closed.get() || rootClosed.get()

    private fun checkOpen() {
        if (isClosed()) {
            throw IOException("source closed")
        }
    }

    @Throws(IOException::class)
    internal fun fillOnce(): Boolean {
        if (upstreamExhausted) return false
        val read = upstream.readStrict(buf, READ_CHUNK_BYTES)
        if (read == -1L) {
            upstreamExhausted = true
            return false
        }
        return true
    }

    @Throws(IOException::class)
    private fun requireBytes(byteCount: Long) {
        while (buf.size < byteCount) {
            if (!fillOnce()) {
                throw EOFException("Expected $byteCount bytes, reached EOF after ${buf.size} bytes")
            }
        }
    }

    @Throws(IOException::class)
    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        checkOpen()
        if (byteCount == 0L) return 0L
        if (buf.size == 0L && !fillOnce()) return -1L
        return buf.read(sink, byteCount)
    }

    @Throws(IOException::class)
    override fun isExhausted(): Boolean {
        checkOpen()
        return buf.size == 0L && !fillOnce()
    }

    @Throws(IOException::class)
    override fun readByte(): Byte {
        checkOpen()
        requireBytes(1L)
        return buf.readByte()
    }

    @Throws(IOException::class)
    override fun readByteArray(): ByteArray {
        checkOpen()
        while (fillOnce()) {
            // Drain upstream into buf until EOF.
        }
        return buf.readByteArray()
    }

    @Throws(IOException::class)
    override fun readByteArray(byteCount: Long): ByteArray {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        checkOpen()
        requireBytes(byteCount)
        return buf.readByteArray(byteCount)
    }

    @Throws(IOException::class)
    override fun readUtf8(): String = readString(StandardCharsets.UTF_8)

    @Throws(IOException::class)
    override fun readUtf8(byteCount: Long): String {
        val bytes = readByteArray(byteCount)
        return if (bytes.isEmpty()) "" else String(bytes, StandardCharsets.UTF_8)
    }

    @Throws(IOException::class)
    override fun readUtf8Line(): String? {
        checkOpen()
        val out = java.io.ByteArrayOutputStream()
        var anyRead = false
        while (true) {
            if (buf.size == 0L && !fillOnce()) {
                return if (!anyRead) null else String(out.toByteArray(), StandardCharsets.UTF_8)
            }
            anyRead = true
            val b = buf.readByte()
            if (b == LF_BYTE) {
                val arr = out.toByteArray()
                val end = if (arr.isNotEmpty() && arr[arr.size - 1] == CR_BYTE) arr.size - 1 else arr.size
                return String(arr, 0, end, StandardCharsets.UTF_8)
            }
            out.write(b.toInt() and SegmentBuffer.BYTE_MASK)
        }
    }

    @Throws(IOException::class)
    override fun readString(charset: Charset): String {
        val bytes = readByteArray()
        return if (bytes.isEmpty()) "" else String(bytes, charset)
    }

    override fun peek(): BufferedSource = peekOf(upstreamSource = this, parentBuf = buf, sharedRootClosed = rootClosed)

    override fun inputStream(): InputStream =
        object : InputStream() {
            override fun read(): Int {
                checkOpen()
                if (buf.size == 0L && !fillOnce()) return -1
                return buf.readByte().toInt() and SegmentBuffer.BYTE_MASK
            }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                checkArrayBounds(b.size, off, len)
                checkOpen()
                if (len == 0) return 0
                if (buf.size == 0L && !fillOnce()) return -1
                val step = minOf(len.toLong(), buf.size).toInt()
                buf.readInto(b, off, step)
                return step
            }

            override fun available(): Int {
                checkOpen()
                return minOf(buf.size, Int.MAX_VALUE.toLong()).toInt()
            }

            override fun close() {
                this@JdkBufferedSource.close()
            }
        }

    @Throws(IOException::class)
    override fun skip(byteCount: Long) {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        checkOpen()
        var left = byteCount
        while (left > 0L) {
            if (buf.size == 0L && !fillOnce()) {
                throw EOFException("Cannot skip remaining $left bytes; reached EOF")
            }
            val step = minOf(left, buf.size)
            buf.skip(step)
            left -= step
        }
    }

    override fun slice(
        offset: Long,
        byteCount: Long,
    ): BufferedSource {
        throw UnsupportedOperationException("BufferedSource.slice is removed")
    }

    @Throws(IOException::class)
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            upstream.close()
        }
        if (isRoot) {
            rootClosed.set(true)
        }
    }

    internal companion object {
        private const val LF_BYTE: Byte = '\n'.code.toByte()
        private const val CR_BYTE: Byte = '\r'.code.toByte()

        fun peekOf(
            upstreamSource: JdkBufferedSource?,
            parentBuf: SegmentBuffer,
            sharedRootClosed: AtomicBoolean = AtomicBoolean(false),
        ): BufferedSource {
            parentBuf.markHasPeek()
            return JdkBufferedSource(
                upstream = PeekSource(upstreamSource, parentBuf),
                rootClosed = sharedRootClosed,
                isRoot = false,
            )
        }
    }
}

/**
 * Non-consuming [Source] scanning [parentBuf]'s segments from an independent cursor and lazily
 * pulling more bytes through [upstreamSource] when needed.
 */
private class PeekSource(
    private val upstreamSource: JdkBufferedSource?,
    private val parentBuf: SegmentBuffer,
) : Source {
    private val expectedConsumed: Long = parentBuf.consumed
    private var pos: Long = 0L
    private var segIdx: Int = 0
    private var segOffset: Int = 0
    private var initialized: Boolean = false

    @Throws(IOException::class)
    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        if (upstreamSource != null && upstreamSource.isClosed()) {
            throw IOException("source closed")
        }
        check(parentBuf.consumed == expectedConsumed) {
            "Peek source is invalid because upstream source was used"
        }
        if (byteCount == 0L) return 0L
        if (pos >= parentBuf.size && (upstreamSource == null || !upstreamSource.fillOnce())) {
            return -1L
        }
        return copyAvailable(sink, byteCount)
    }

    private fun copyAvailable(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (!initialized) {
            segIdx = 0
            segOffset = parentBuf.segments.first().start
            initialized = true
        }
        val toCopy = minOf(byteCount, parentBuf.size - pos)
        var left = toCopy
        while (left > 0L) {
            val seg = parentBuf.segments[segIdx]
            val avail = seg.end - segOffset
            if (avail == 0) {
                segIdx++
                segOffset = parentBuf.segments[segIdx].start
                continue
            }
            val step = minOf(avail.toLong(), left).toInt()
            sink.write(seg.bytes, segOffset, step)
            segOffset += step
            left -= step
            if (segOffset == seg.end && segIdx + 1 < parentBuf.segments.size) {
                segIdx++
                segOffset = parentBuf.segments[segIdx].start
            }
        }
        pos += toCopy
        return toCopy
    }

    override fun close() {}
}

/**
 * [Source] reading directly into a [SegmentBuffer]'s writable segment (zero per-read array
 * allocation) or a cached scratch array when reading into a foreign [Buffer].
 */
internal class InputStreamSource(
    private val input: InputStream,
) : Source {
    private var foreignScratch: ByteArray? = null

    @Throws(IOException::class)
    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        if (byteCount == 0L) return 0L
        return if (sink is SegmentBuffer) {
            readIntoSegmentBuffer(sink, byteCount)
        } else {
            readIntoForeignBuffer(sink, byteCount)
        }
    }

    @Throws(IOException::class)
    private fun readIntoSegmentBuffer(
        sink: SegmentBuffer,
        byteCount: Long,
    ): Long {
        val seg = sink.writableSegment()
        val maxRead = minOf(byteCount, seg.writable.toLong()).toInt()
        val read =
            try {
                input.read(seg.bytes, seg.end, maxRead)
            } catch (t: Throwable) {
                sink.releaseEmptyTail()
                throw t
            }
        if (read == -1) {
            sink.releaseEmptyTail()
            return -1L
        }
        if (read == 0) {
            sink.releaseEmptyTail()
            throw IOException("InputStream.read returned 0 for len=$maxRead")
        }
        seg.end += read
        sink.size += read
        return read.toLong()
    }

    @Throws(IOException::class)
    private fun readIntoForeignBuffer(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        val scratch = foreignScratch ?: ByteArray(SegmentBuffer.SEGMENT_SIZE).also { foreignScratch = it }
        val maxRead = minOf(byteCount, scratch.size.toLong()).toInt()
        val read = input.read(scratch, 0, maxRead)
        if (read == -1) return -1L
        if (read == 0) {
            throw IOException("InputStream.read returned 0 for len=$maxRead")
        }
        sink.write(scratch, 0, read)
        return read.toLong()
    }

    @Throws(IOException::class)
    override fun close() {
        input.close()
    }
}
