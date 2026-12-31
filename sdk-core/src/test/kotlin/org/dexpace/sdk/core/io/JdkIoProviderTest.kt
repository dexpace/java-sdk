/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import com.sun.management.ThreadMXBean
import java.io.InputStream
import java.io.OutputStream
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Built-in provider structural & allocation tests covering tail packing (M28) and sustained
 * gigabyte streaming through [JdkIoProvider] with bounded allocations via [ThreadMXBean] (M46).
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
}
