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
import java.io.OutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Segment backing [SegmentBuffer]: holds a single fixed-capacity byte slice with readable region
 * `[start, end)` and writable tail `[end, bytes.size)`.
 */
internal class Segment(
    val bytes: ByteArray = ByteArray(SegmentBuffer.SEGMENT_SIZE),
    var start: Int = 0,
    var end: Int = 0,
) {
    val readable: Int
        get() = end - start

    val writable: Int
        get() = bytes.size - end
}

/**
 * Built-in in-memory [Buffer] backed by a deque of 8 KiB [Segment] arrays (CD-3, Appendix A, M28,
 * M46).
 *
 * Whole segments transfer ownership without copying when moved between two [SegmentBuffer]
 * instances, while small writes pack into the tail segment so a stream of tiny moves never
 * accumulates one 8 KiB array per byte. One drained segment is retained in [spare] so streaming
 * reads and writes recycle a single array instead of allocating on every chunk.
 */
internal class SegmentBuffer : Buffer {
    internal val segments: ArrayDeque<Segment> = ArrayDeque()

    override var size: Long = 0L
        internal set

    /** Monotonic count of bytes consumed or cleared from the head; checked by open [PeekSource]s. */
    internal var consumed: Long = 0L
        private set

    private var spare: Segment? = null
    private var hasPeek: Boolean = false

    internal fun markHasPeek() {
        hasPeek = true
    }

    internal fun markConsumed(byteCount: Int) {
        size -= byteCount
        consumed += byteCount
    }

    internal fun writableSegment(): Segment {
        val tail = segments.lastOrNull()
        if (tail != null && tail.writable > 0) {
            return tail
        }
        val fresh =
            spare?.also { spare = null }
                ?: Segment()
        segments.addLast(fresh)
        return fresh
    }

    /** Pops an unused empty tail segment back into [spare] after an EOF or failed direct read. */
    internal fun releaseEmptyTail() {
        val tail = segments.lastOrNull() ?: return
        if (tail.readable == 0) {
            recycle(segments.removeLast())
        }
    }

    /**
     * Bytes belonging to full segments (and any non-tail segments) ready for a sink to pass
     * downstream without splitting or prematurely flushing a part-filled tail segment (M46).
     */
    internal fun completeSegmentByteCount(): Long {
        if (size == 0L) return 0L
        val tail = segments.last()
        return if (tail.writable > 0) size - tail.readable else size
    }

    /** Drains [byteCount] bytes directly from segments into [output] without allocating. */
    @Throws(IOException::class)
    internal fun drainTo(
        output: OutputStream,
        byteCount: Long,
    ) {
        var left = byteCount
        while (left > 0L) {
            val head = segments.first()
            val step = minOf(head.readable.toLong(), left).toInt()
            output.write(head.bytes, head.start, step)
            head.start += step
            if (head.start == head.end) {
                recycle(segments.removeFirst())
            }
            markConsumed(step)
            left -= step
        }
    }

    override fun snapshot(): ByteArray {
        check(size <= Buffer.MAX_BYTE_ARRAY_SIZE) {
            "Buffer is too large to materialize as a single ByteArray (size=$size bytes, " +
                "max=${Buffer.MAX_BYTE_ARRAY_SIZE}). Stream via inputStream() or copyTo() instead."
        }
        val out = ByteArray(size.toInt())
        var pos = 0
        for (seg in segments) {
            val len = seg.readable
            System.arraycopy(seg.bytes, seg.start, out, pos, len)
            pos += len
        }
        return out
    }

    override fun clear() {
        if (size > 0L) {
            consumed += size
            size = 0L
        }
        if (spare == null && !hasPeek && segments.isNotEmpty()) {
            val reusable = segments.first()
            if (reusable.bytes.size == SEGMENT_SIZE) {
                reusable.start = 0
                reusable.end = 0
                spare = reusable
            }
        }
        segments.clear()
    }

    @Throws(IOException::class)
    override fun copyTo(
        out: Buffer,
        offset: Long,
        byteCount: Long,
    ): Buffer {
        checkCopyRange(offset, byteCount, size)
        if (byteCount == 0L) return this
        var toSkip = offset
        var left = byteCount
        for (seg in segments) {
            val avail = seg.readable.toLong()
            if (toSkip >= avail) {
                toSkip -= avail
            } else {
                val startInSeg = seg.start + toSkip.toInt()
                val step = minOf(avail - toSkip, left).toInt()
                out.write(seg.bytes, startInSeg, step)
                toSkip = 0L
                left -= step
                if (left == 0L) break
            }
        }
        return this
    }

    @Throws(IOException::class)
    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        if (byteCount == 0L) return 0L
        if (size == 0L) return -1L
        val moved = minOf(byteCount, size)
        sink.write(this, moved)
        return moved
    }

    @Throws(IOException::class)
    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(source !== this) { "A buffer cannot be written to itself" }
        require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
        if (byteCount > source.size) {
            throw EOFException("byteCount=$byteCount exceeds source.size=${source.size}")
        }
        if (byteCount == 0L) return
        if (source !is SegmentBuffer) {
            copyFromForeign(source, byteCount)
            return
        }
        var left = byteCount
        while (left > 0L) {
            val head = source.segments.first()
            val available = head.readable
            val moved = minOf(available.toLong(), left).toInt()
            if (moved == available && moved > roomInTail()) {
                segments.addLast(source.segments.removeFirst())
                if (source.spare == null && spare != null) {
                    source.spare = spare
                    spare = null
                }
            } else {
                appendBytes(head.bytes, head.start, moved)
                head.start += moved
                if (head.start == head.end) {
                    source.recycle(source.segments.removeFirst())
                }
            }
            source.markConsumed(moved)
            size += moved
            left -= moved
        }
    }

    override fun flush() {}

    override fun close() {}

    override fun isExhausted(): Boolean = size == 0L

    @Throws(IOException::class)
    override fun readByte(): Byte {
        if (size == 0L) throw EOFException("Buffer is exhausted")
        val head = segments.first()
        val value = head.bytes[head.start++]
        if (head.start == head.end) {
            recycle(segments.removeFirst())
        }
        markConsumed(1)
        return value
    }

    @Throws(IOException::class)
    override fun readByteArray(): ByteArray = readByteArray(size)

    @Throws(IOException::class)
    override fun readByteArray(byteCount: Long): ByteArray {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        if (byteCount > size) {
            throw EOFException("Expected $byteCount bytes, only $size available")
        }
        check(byteCount <= Buffer.MAX_BYTE_ARRAY_SIZE) {
            "byteCount=$byteCount exceeds Buffer.MAX_BYTE_ARRAY_SIZE (${Buffer.MAX_BYTE_ARRAY_SIZE})"
        }
        val count = byteCount.toInt()
        val out = ByteArray(count)
        readInto(out, 0, count)
        return out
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
        if (size == 0L) return null
        val bytes = ByteArray(0).let { java.io.ByteArrayOutputStream() }
        while (size > 0L) {
            val b = readByte()
            if (b == LF_BYTE) {
                val arr = bytes.toByteArray()
                val end = if (arr.isNotEmpty() && arr[arr.size - 1] == CR_BYTE) arr.size - 1 else arr.size
                return String(arr, 0, end, StandardCharsets.UTF_8)
            }
            bytes.write(b.toInt() and BYTE_MASK)
        }
        return String(bytes.toByteArray(), StandardCharsets.UTF_8)
    }

    @Throws(IOException::class)
    override fun readString(charset: Charset): String {
        if (size == 0L) return ""
        return String(readByteArray(size), charset)
    }

    override fun peek(): BufferedSource = JdkBufferedSource.peekOf(upstreamSource = null, parentBuf = this)

    override fun inputStream(): InputStream =
        object : InputStream() {
            override fun read(): Int = if (size == 0L) -1 else readByte().toInt() and BYTE_MASK

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                checkArrayBounds(b.size, off, len)
                if (len == 0) return 0
                if (size == 0L) return -1
                val step = minOf(len.toLong(), size).toInt()
                readInto(b, off, step)
                return step
            }

            override fun available(): Int = minOf(size, Int.MAX_VALUE.toLong()).toInt()

            override fun close() {}
        }

    @Throws(IOException::class)
    override fun skip(byteCount: Long) {
        require(byteCount >= 0L) { "byteCount must be non-negative (got $byteCount)" }
        if (byteCount > size) {
            throw EOFException("Cannot skip $byteCount bytes, only $size available")
        }
        var left = byteCount
        while (left > 0L) {
            val head = segments.first()
            val step = minOf(head.readable.toLong(), left).toInt()
            head.start += step
            if (head.start == head.end) {
                recycle(segments.removeFirst())
            }
            markConsumed(step)
            left -= step
        }
    }

    override fun slice(
        offset: Long,
        byteCount: Long,
    ): BufferedSource {
        throw UnsupportedOperationException("BufferedSource.slice is removed")
    }

    override fun write(source: ByteArray): BufferedSink = write(source, 0, source.size)

    override fun write(
        source: ByteArray,
        offset: Int,
        byteCount: Int,
    ): BufferedSink {
        checkArrayBounds(source.size, offset, byteCount)
        if (byteCount > 0) {
            appendBytes(source, offset, byteCount)
            size += byteCount
        }
        return this
    }

    internal fun writeByte(value: Int) {
        val seg = writableSegment()
        seg.bytes[seg.end++] = value.toByte()
        size += 1L
    }

    @Throws(IOException::class)
    override fun writeAll(source: Source): Long {
        require(source !== this) { "A buffer cannot writeAll from itself" }
        var total = 0L
        while (true) {
            val read = source.readStrict(this, READ_CHUNK_BYTES)
            if (read == -1L) break
            total += read
        }
        return total
    }

    override fun writeUtf8(string: String): BufferedSink = writeUtf8(string, 0, string.length)

    override fun writeUtf8(
        string: String,
        beginIndex: Int,
        endIndex: Int,
    ): BufferedSink {
        require(beginIndex >= 0) { "beginIndex < 0: $beginIndex" }
        require(endIndex >= beginIndex) { "endIndex < beginIndex: $endIndex < $beginIndex" }
        require(endIndex <= string.length) { "endIndex > string.length: $endIndex > ${string.length}" }
        if (beginIndex == endIndex) return this
        if (isAscii(string, beginIndex, endIndex)) {
            writeAscii(string, beginIndex, endIndex)
        } else {
            val encoded = string.substring(beginIndex, endIndex).toByteArray(StandardCharsets.UTF_8)
            write(encoded, 0, encoded.size)
        }
        return this
    }

    override fun writeString(
        string: String,
        charset: Charset,
    ): BufferedSink {
        if (charset == StandardCharsets.UTF_8) {
            return writeUtf8(string)
        }
        val encoded = string.toByteArray(charset)
        return write(encoded, 0, encoded.size)
    }

    override fun outputStream(): OutputStream =
        object : OutputStream() {
            override fun write(b: Int) {
                writeByte(b)
            }

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                this@SegmentBuffer.write(b, off, len)
            }

            override fun flush() {}

            override fun close() {}
        }

    override fun emit(): BufferedSink = this

    internal fun readInto(
        dest: ByteArray,
        offset: Int,
        byteCount: Int,
    ) {
        var pos = offset
        var left = byteCount
        while (left > 0) {
            val head = segments.first()
            val step = minOf(head.readable, left)
            System.arraycopy(head.bytes, head.start, dest, pos, step)
            head.start += step
            if (head.start == head.end) {
                recycle(segments.removeFirst())
            }
            markConsumed(step)
            pos += step
            left -= step
        }
    }

    private fun roomInTail(): Int = segments.lastOrNull()?.writable ?: 0

    private fun appendBytes(
        bytes: ByteArray,
        offset: Int,
        byteCount: Int,
    ) {
        var pos = offset
        var left = byteCount
        while (left > 0) {
            val seg = writableSegment()
            val step = minOf(seg.writable, left)
            System.arraycopy(bytes, pos, seg.bytes, seg.end, step)
            seg.end += step
            pos += step
            left -= step
        }
    }

    private fun writeAscii(
        string: String,
        beginIndex: Int,
        endIndex: Int,
    ) {
        var i = beginIndex
        while (i < endIndex) {
            val seg = writableSegment()
            val step = minOf(seg.writable, endIndex - i)
            val arr = seg.bytes
            var destPos = seg.end
            val stop = i + step
            while (i < stop) {
                arr[destPos++] = string[i++].code.toByte()
            }
            seg.end = destPos
            size += step
        }
    }

    private fun copyFromForeign(
        source: Buffer,
        byteCount: Long,
    ) {
        var left = byteCount
        while (left > 0L) {
            val chunk = minOf(left, READ_CHUNK_BYTES)
            val bytes = source.readByteArray(chunk)
            appendBytes(bytes, 0, bytes.size)
            size += bytes.size
            left -= bytes.size
        }
    }

    private fun recycle(segment: Segment) {
        if (spare == null && !hasPeek && segment.bytes.size == SEGMENT_SIZE) {
            segment.start = 0
            segment.end = 0
            spare = segment
        }
    }

    internal companion object {
        const val SEGMENT_SIZE: Int = 8 * 1024
        const val BYTE_MASK: Int = 0xFF
        private const val ASCII_LIMIT: Int = 0x80
        private const val LF_BYTE: Byte = '\n'.code.toByte()
        private const val CR_BYTE: Byte = '\r'.code.toByte()

        private fun isAscii(
            string: String,
            beginIndex: Int,
            endIndex: Int,
        ): Boolean {
            for (i in beginIndex until endIndex) {
                if (string[i].code >= ASCII_LIMIT) return false
            }
            return true
        }
    }
}

internal fun checkCopyRange(
    offset: Long,
    byteCount: Long,
    size: Long,
) {
    if (offset < 0L || byteCount < 0L) {
        throw IndexOutOfBoundsException("offset=$offset, byteCount=$byteCount, size=$size")
    }
    if (offset > size || byteCount > size - offset) {
        throw IndexOutOfBoundsException("offset=$offset, byteCount=$byteCount, size=$size")
    }
}

internal fun checkArrayBounds(
    arraySize: Int,
    offset: Int,
    byteCount: Int,
) {
    if (offset < 0 || byteCount < 0 || offset > arraySize - byteCount) {
        throw IndexOutOfBoundsException("offset=$offset, byteCount=$byteCount, size=$arraySize")
    }
}
