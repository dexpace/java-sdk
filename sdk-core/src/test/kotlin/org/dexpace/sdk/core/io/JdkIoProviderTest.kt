/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import com.sun.management.ThreadMXBean
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.management.ManagementFactory
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Built-in provider structural & allocation tests covering tail packing (M28), sustained
 * gigabyte streaming through [JdkIoProvider] with bounded allocations via [ThreadMXBean] (M46),
 * incremental foreign-buffer streaming, hostile foreign-buffer rejection, and close error merging.
 */
class JdkIoProviderTest {
    @Test
    fun `100_000 one-byte buffer moves pack into 13 segments`() {
        val dst = SegmentBuffer()
        val src = SegmentBuffer()
        val oneByte = byteArrayOf(0x2A)
        repeat(100_000) {
            src.write(oneByte)
            dst.write(src, 1L)
        }
        assertEquals(100_000L, dst.size)
        assertEquals(0L, src.size)
        assertEquals(13, dst.segments.size, "Expected 100_000 one-byte moves to pack into 13 8-KiB segments")
    }

    @Test
    fun `1 GiB read through JdkIoProvider allocates bounded memory via kept spare segment`() {
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        assertTrue(bean.isThreadAllocatedMemorySupported, "JVM must support ThreadMXBean allocated bytes")

        val totalBytes = 1L shl 30 // 1 GiB
        val scratch = JdkIoProvider.buffer()

        // Warm up JIT and class loading on a small transfer first.
        drainZeroAllocStream(1L shl 20, scratch)

        val threadId = Thread.currentThread().id
        val before = bean.getThreadAllocatedBytes(threadId)
        val transferred = drainZeroAllocStream(totalBytes, scratch)
        val allocated = bean.getThreadAllocatedBytes(threadId) - before

        assertEquals(totalBytes, transferred)
        // Without a kept spare segment a 1 GiB read allocates >= 1 GiB. With recycling it allocates
        // only tens of KiB (M46: 14 KB). Bound at 4 MiB for wide headroom against JIT/GC noise.
        val limitBytes = 4L * 1024 * 1024
        assertTrue(
            allocated < limitBytes,
            "1 GiB read allocated $allocated bytes (limit $limitBytes); drained segment recycling may be broken",
        )
    }

    @Test
    fun `64 MiB stream after peek still recycles drained segments with bounded allocation`() {
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        assertTrue(bean.isThreadAllocatedMemorySupported, "JVM must support ThreadMXBean allocated bytes")

        val totalBytes = 64L shl 20 // 64 MiB
        val readBuf = ByteArray(IO_CHUNK_BYTES_INT)

        // Warm up JIT and class loading for both inputStream().read and skip() after peek().
        drainViaInputStreamAfterPeek(1L shl 20, readBuf)
        drainViaSkipAfterPeek(1L shl 20)

        val threadId = Thread.currentThread().id
        val beforeStream = bean.getThreadAllocatedBytes(threadId)
        val streamRead = drainViaInputStreamAfterPeek(totalBytes, readBuf)
        val streamAllocated = bean.getThreadAllocatedBytes(threadId) - beforeStream

        val beforeSkip = bean.getThreadAllocatedBytes(threadId)
        drainViaSkipAfterPeek(totalBytes)
        val skipAllocated = bean.getThreadAllocatedBytes(threadId) - beforeSkip

        assertEquals(totalBytes, streamRead)
        // Without recycling after peek(), streaming 64 MiB allocates >= 64 MiB. With recycling it
        // allocates only tens of KiB; bound at 1 MiB for headroom against JIT/GC noise.
        val limitBytes = 1L * 1024 * 1024
        assertTrue(
            streamAllocated < limitBytes,
            "64 MiB inputStream read after peek allocated $streamAllocated bytes (limit $limitBytes)",
        )
        assertTrue(
            skipAllocated < limitBytes,
            "64 MiB skip after peek allocated $skipAllocated bytes (limit $limitBytes)",
        )
    }

    @Test
    fun `1 GB write through JdkIoProvider allocates bounded memory by holding part-filled tail`() {
        val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
        assertTrue(bean.isThreadAllocatedMemorySupported, "JVM must support ThreadMXBean allocated bytes")

        // 10 KiB writes cross the 8 KiB segment boundary with a 2 KiB tail every iteration:
        // a sink that passes on part-filled segments drops the second segment on every write
        // and allocates 8 KiB / 10 KiB = 0.8 bytes per byte (~800 MB for 1 GB; M46).
        val chunk = ByteArray(10 * 1024) { (it and 0xFF).toByte() }
        val iterations = 100_000 // ~1.024 GB

        // Warm up JIT.
        writeZeroAllocChunks(chunk, 128)

        val threadId = Thread.currentThread().id
        val before = bean.getThreadAllocatedBytes(threadId)
        val (written, partFilledBeforeFlush) = writeZeroAllocChunks(chunk, iterations)
        val allocated = bean.getThreadAllocatedBytes(threadId) - before

        assertEquals(chunk.size.toLong() * iterations, written)
        assertEquals(
            0,
            partFilledBeforeFlush,
            "Sink must hold part-filled tail segments until filled or flushed " +
                "(saw $partFilledBeforeFlush part-filled writes)",
        )
        val limitBytes = 4L * 1024 * 1024
        assertTrue(
            allocated < limitBytes,
            "1 GB write allocated $allocated bytes (limit $limitBytes); segment recycling or complete-segment " +
                "flushing may be broken",
        )
    }

    @Test
    fun `hostile foreign buffer returning empty or short byte array throws EOFException immediately`() {
        val badArrays = listOf(ByteArray(0), ByteArray(3), ByteArray(12))
        for (returned in badArrays) {
            val forBuffer = HostileForeignBuffer(declaredSize = 100L, returnedBytes = returned)
            val dst = SegmentBuffer()
            assertFailsWith<EOFException>("SegmentBuffer.write must reject ${returned.size}-byte response for 10") {
                dst.write(forBuffer, 10L)
            }
            assertEquals(1, forBuffer.readCalls, "Must fail on first mismatched read without spinning")
            assertEquals(0L, dst.size)

            val forOutputSink = HostileForeignBuffer(declaredSize = 100L, returnedBytes = returned)
            val out = ByteArrayOutputStream()
            val outputSink = OutputStreamSink(out)
            assertFailsWith<EOFException>("OutputStreamSink.write must reject ${returned.size}-byte response for 10") {
                outputSink.write(forOutputSink, 10L)
            }
            assertEquals(1, forOutputSink.readCalls, "Must fail on first mismatched read without spinning")
            assertEquals(0, out.size(), "Short/empty foreign read must not emit truncated bytes")

            val forBufferedSink = HostileForeignBuffer(declaredSize = 100L, returnedBytes = returned)
            val bufferedOut = ByteArrayOutputStream()
            val bufferedSink = JdkIoProvider.sink(bufferedOut)
            assertFailsWith<EOFException>("JdkBufferedSink.write must reject ${returned.size}-byte response for 10") {
                bufferedSink.write(forBufferedSink, 10L)
            }
            assertEquals(1, forBufferedSink.readCalls, "Must fail on first mismatched read without spinning")
            assertEquals(0, bufferedOut.size())
        }
    }

    @Test
    fun `bufferedSink streams multi-chunk foreign buffer incrementally instead of buffering everything`() {
        val chunkCount = 8
        val payload = ByteArray(chunkCount * IO_CHUNK_BYTES_INT) { (it % 251).toByte() }
        val foreign = SimpleForeignBuffer(payload)
        val downstream = ChunkRecordingSink()
        val sink = JdkIoProvider.bufferedSink(downstream)

        sink.write(foreign, payload.size.toLong())
        assertEquals(
            List(chunkCount) { IO_CHUNK_BYTES },
            downstream.writeSizes,
            "Foreign buffer must be emitted incrementally in IO_CHUNK_BYTES slices",
        )
        assertContentEquals(payload, downstream.out.toByteArray())
        assertEquals(0L, foreign.size)

        // Non-multiple payload emits complete chunks during write() and holds only the tail until flush().
        val oddPayload = ByteArray(20_000) { (it % 239).toByte() }
        val oddForeign = SimpleForeignBuffer(oddPayload)
        val oddDownstream = ChunkRecordingSink()
        val oddSink = JdkIoProvider.bufferedSink(oddDownstream)

        oddSink.write(oddForeign, oddPayload.size.toLong())
        assertEquals(listOf(IO_CHUNK_BYTES, IO_CHUNK_BYTES), oddDownstream.writeSizes)
        oddSink.flush()
        assertEquals(listOf(IO_CHUNK_BYTES, IO_CHUNK_BYTES, 20_000L - 2L * IO_CHUNK_BYTES), oddDownstream.writeSizes)
        assertContentEquals(oddPayload, oddDownstream.out.toByteArray())
    }

    @Test
    fun `bufferedSink close merges flush and downstream close errors via closeSuppressing`() {
        val flushErr = IOException("flush boom")
        val closeErr = IOException("close boom")
        val bothFail =
            JdkIoProvider.bufferedSink(
                FailingSink(writeError = flushErr, closeError = closeErr),
            )
        bothFail.writeUtf8("buffered")
        val thrown = assertFailsWith<IOException> { bothFail.close() }
        assertEquals(flushErr, thrown)
        assertEquals(listOf<Throwable>(closeErr), thrown.suppressed.toList())

        val vmErr = OutOfMemoryError("close oom")
        val vmOnClose =
            JdkIoProvider.bufferedSink(
                FailingSink(writeError = IOException("write boom"), closeError = vmErr),
            )
        vmOnClose.writeUtf8("buffered")
        val promoted = assertFailsWith<OutOfMemoryError> { vmOnClose.close() }
        assertEquals(vmErr, promoted)
        assertEquals(1, promoted.suppressed.size)

        val primaryVm = OutOfMemoryError("write oom")
        val vmOnWrite =
            JdkIoProvider.bufferedSink(
                FailingSink(writeError = primaryVm, closeError = IOException("secondary close")),
            )
        vmOnWrite.writeUtf8("buffered")
        val kept = assertFailsWith<OutOfMemoryError> { vmOnWrite.close() }
        assertEquals(primaryVm, kept)
        assertEquals(0, kept.suppressed.size)
    }

    private fun drainZeroAllocStream(
        totalBytes: Long,
        scratch: Buffer,
    ): Long {
        val input = CountingPatternInputStream(totalBytes)
        val source = JdkIoProvider.source(input)
        var readTotal = 0L
        while (true) {
            val n = source.read(scratch, IO_CHUNK_BYTES)
            if (n == -1L) break
            scratch.clear()
            readTotal += n
        }
        source.close()
        return readTotal
    }

    private fun drainViaInputStreamAfterPeek(
        totalBytes: Long,
        readBuf: ByteArray,
    ): Long {
        val source = JdkIoProvider.source(CountingPatternInputStream(totalBytes))
        source.peek().use { assertEquals(0x5A.toByte(), it.readByte()) }
        val stream = source.inputStream()
        var total = 0L
        while (true) {
            val n = stream.read(readBuf, 0, readBuf.size)
            if (n == -1) break
            total += n
        }
        source.close()
        return total
    }

    private fun drainViaSkipAfterPeek(totalBytes: Long) {
        val source = JdkIoProvider.source(CountingPatternInputStream(totalBytes))
        source.peek().use { assertEquals(0x5A.toByte(), it.readByte()) }
        source.skip(totalBytes)
        source.close()
    }

    private fun writeZeroAllocChunks(
        chunk: ByteArray,
        iterations: Int,
    ): Pair<Long, Int> {
        val counting = CountingSinkOutputStream()
        val sink = JdkIoProvider.sink(counting)
        val stream = sink.outputStream()
        for (i in 0 until iterations) {
            if (i and 1 == 0) {
                sink.write(chunk)
            } else {
                stream.write(chunk, 0, chunk.size)
            }
        }
        val partFilledBeforeFlush = counting.partFilledWrites
        sink.flush()
        sink.close()
        return counting.bytesWritten to partFilledBeforeFlush
    }

    private class CountingPatternInputStream(
        private var remaining: Long,
    ) : InputStream() {
        override fun read(): Int {
            if (remaining <= 0L) return -1
            remaining--
            return 0x5A
        }

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int {
            if (remaining <= 0L) return -1
            val n = minOf(len.toLong(), remaining).toInt()
            if (n > 0) {
                b[off] = 0x5A.toByte()
            }
            remaining -= n
            return n
        }
    }

    private class CountingSinkOutputStream : OutputStream() {
        var bytesWritten: Long = 0L
            private set
        var partFilledWrites: Int = 0
            private set

        override fun write(b: Int) {
            bytesWritten += 1L
            partFilledWrites++
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            bytesWritten += len.toLong()
            if (len < SegmentBuffer.SEGMENT_SIZE) {
                partFilledWrites++
            }
        }
    }

    private class ChunkRecordingSink : Sink {
        val out = ByteArrayOutputStream()
        val writeSizes = mutableListOf<Long>()

        override fun write(
            source: Buffer,
            byteCount: Long,
        ) {
            writeSizes += byteCount
            out.write(source.readByteArray(byteCount))
        }

        override fun flush() {}

        override fun close() {}
    }

    private class FailingSink(
        private val writeError: Throwable? = null,
        private val closeError: Throwable? = null,
    ) : Sink {
        override fun write(
            source: Buffer,
            byteCount: Long,
        ) {
            writeError?.let { throw it }
            source.skip(byteCount)
        }

        override fun flush() {}

        override fun close() {
            closeError?.let { throw it }
        }
    }

    private open class SimpleForeignBuffer(
        private val data: ByteArray,
    ) : Buffer {
        private var pos = 0

        override val size: Long
            get() = (data.size - pos).toLong()

        override fun snapshot(): ByteArray = data.copyOfRange(pos, data.size)

        override fun clear() {
            pos = data.size
        }

        override fun copyTo(
            out: Buffer,
            offset: Long,
            byteCount: Long,
        ): Buffer = throw UnsupportedOperationException()

        override fun isExhausted(): Boolean = size == 0L

        override fun readByte(): Byte = data[pos++]

        override fun readByteArray(): ByteArray = readByteArray(size)

        override fun readByteArray(byteCount: Long): ByteArray {
            val n = byteCount.toInt()
            val slice = data.copyOfRange(pos, pos + n)
            pos += n
            return slice
        }

        override fun readUtf8(): String = String(readByteArray(), StandardCharsets.UTF_8)

        override fun readUtf8(byteCount: Long): String = String(readByteArray(byteCount), StandardCharsets.UTF_8)

        override fun readString(charset: Charset): String = String(readByteArray(), charset)

        override fun peek(): BufferedSource = throw UnsupportedOperationException()

        override fun inputStream(): InputStream = throw UnsupportedOperationException()

        override fun skip(byteCount: Long) {
            pos += byteCount.toInt()
        }

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long = throw UnsupportedOperationException()

        override fun write(source: ByteArray): BufferedSink = throw UnsupportedOperationException()

        override fun write(
            source: ByteArray,
            offset: Int,
            byteCount: Int,
        ): BufferedSink = throw UnsupportedOperationException()

        override fun writeAll(source: Source): Long = throw UnsupportedOperationException()

        override fun writeUtf8(string: String): BufferedSink = throw UnsupportedOperationException()

        override fun writeUtf8(
            string: String,
            beginIndex: Int,
            endIndex: Int,
        ): BufferedSink = throw UnsupportedOperationException()

        override fun writeString(
            string: String,
            charset: Charset,
        ): BufferedSink = throw UnsupportedOperationException()

        override fun outputStream(): OutputStream = throw UnsupportedOperationException()

        override fun write(
            source: Buffer,
            byteCount: Long,
        ) = throw UnsupportedOperationException()

        override fun flush() {}

        override fun close() {}
    }

    private class HostileForeignBuffer(
        private val declaredSize: Long,
        private val returnedBytes: ByteArray,
    ) : SimpleForeignBuffer(ByteArray(0)) {
        var readCalls: Int = 0
            private set

        override val size: Long
            get() = declaredSize

        override fun readByteArray(byteCount: Long): ByteArray {
            readCalls++
            if (readCalls > 1) {
                throw AssertionError("Caller looped ($readCalls calls) on mismatched foreign Buffer.readByteArray")
            }
            return returnedBytes
        }
    }
}
