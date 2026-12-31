/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.io.Sink
import org.dexpace.sdk.core.io.Source
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

/**
 * Conformance contract for [IoProvider] implementations (CD-3, `IO-1`..`IO-42`).
 *
 * Subclasses supply the provider under test via [provider]. Every case exercises the public
 * [IoProvider], [Buffer], [BufferedSource], and [BufferedSink] contracts without naming any
 * concrete adapter type, covering native fast paths, foreign-buffer fallback paths, multi-segment
 * transfers, independent peeks, use-after-close `IOException` checks, zero-read rejection, and
 * atomic over-length write rejection (#311).
 */
@Suppress("LargeClass", "MagicNumber")
public abstract class IoProviderContract {
    /** Returns the [IoProvider] implementation under test. */
    protected abstract fun provider(): IoProvider

    private fun freshBuffer(): Buffer = provider().buffer()

    private fun bufferWith(bytes: ByteArray): Buffer = freshBuffer().apply { write(bytes) }

    private fun bufferWith(text: String): Buffer = freshBuffer().apply { writeUtf8(text) }

    private fun streamSource(bytes: ByteArray): BufferedSource = provider().source(ByteArrayInputStream(bytes))

    private fun streamSource(text: String): BufferedSource = streamSource(text.toByteArray(StandardCharsets.UTF_8))

    private fun byteSink(
        out: ByteArrayOutputStream = ByteArrayOutputStream(),
    ): Pair<BufferedSink, ByteArrayOutputStream> = provider().sink(out) to out

    // ----- Provider factories & defensive copy (IO-6, IO-30) -----

    @Test
    public fun byteArraySourceRoundTripsThroughReadUtf8() {
        val source = provider().source("hello, world".toByteArray(StandardCharsets.UTF_8))
        assertEquals("hello, world", source.readUtf8())
        assertTrue(source.isExhausted())
    }

    @Test
    public fun byteArraySourceTakesIndependentCopyOfInput() {
        val input = "original".toByteArray(StandardCharsets.UTF_8)
        val source = provider().source(input)
        input[0] = 'X'.code.toByte()
        assertEquals("original", source.readUtf8())
    }

    @Test
    public fun sinkOverOutputStreamWritesByteForByte() {
        val (sink, out) = byteSink()
        sink.writeUtf8("hello")
        sink.flush()
        assertArrayEquals("hello".toByteArray(StandardCharsets.UTF_8), out.toByteArray())
    }

    @Test
    public fun bufferIsFifoSinkAndSource() {
        val buffer = freshBuffer()
        assertEquals(0L, buffer.size)
        buffer.writeUtf8("ping").writeUtf8("pong")
        assertEquals(8L, buffer.size)
        assertEquals("pingpong", buffer.readUtf8())
        assertEquals(0L, buffer.size)
        assertTrue(buffer.isExhausted())
    }

    @Test
    public fun bufferClearDiscardsAllBytes() {
        val b = bufferWith("data")
        assertEquals(4L, b.size)
        b.clear()
        assertEquals(0L, b.size)
        assertTrue(b.isExhausted())
    }

    @Test
    public fun bufferMaxByteArraySizeMatchesJvmLimit() {
        assertEquals(Int.MAX_VALUE - 8, Buffer.MAX_BYTE_ARRAY_SIZE)
    }

    // ----- Buffer snapshot & copyTo (IO-8, IO-9, IO-10) -----

    @Test
    public fun snapshotReturnsDefensiveCopyWithoutConsuming() {
        val b = bufferWith("xy")
        val first = b.snapshot()
        b.writeUtf8("z")
        val second = b.snapshot()
        assertArrayEquals("xy".toByteArray(StandardCharsets.UTF_8), first)
        assertArrayEquals("xyz".toByteArray(StandardCharsets.UTF_8), second)
        assertEquals(3L, b.size)
        first[0] = 'Q'.code.toByte()
        assertEquals("xyz", b.readUtf8())
    }

    @Test
    public fun snapshotOnEmptyBufferReturnsEmptyArray() {
        assertArrayEquals(ByteArray(0), freshBuffer().snapshot())
    }

    @Test
    public fun copyToCopiesRequestedRangeWithoutConsuming() {
        val src = bufferWith("0123456789")
        val dst = freshBuffer()
        src.copyTo(dst, offset = 2, byteCount = 5)
        assertEquals("23456", dst.readUtf8())
        assertEquals(10L, src.size)
    }

    @Test
    public fun copyToDefaultsToCopyingFromOffsetThroughEnd() {
        val src = bufferWith("0123456789")
        val dst = freshBuffer()
        src.copyTo(dst, offset = 3)
        assertEquals("3456789", dst.readUtf8())
        assertEquals(10L, src.size)

        val whole = freshBuffer()
        src.copyTo(whole)
        assertEquals("0123456789", whole.readUtf8())
    }

    @Test
    public fun copyToForeignBufferCopiesAcrossProviders() {
        val src = bufferWith("payload")
        val foreign = ForeignBuffer(provider())
        src.copyTo(foreign, offset = 0, byteCount = 7)
        assertArrayEquals("payload".toByteArray(StandardCharsets.UTF_8), foreign.snapshot())
        assertEquals(7L, src.size)
    }

    @Test
    public fun copyToRejectsOutOfRangeWindows() {
        val src = bufferWith("12345")
        val dst = freshBuffer()
        assertThrows(IndexOutOfBoundsException::class.java) { src.copyTo(dst, offset = -1, byteCount = 1) }
        assertThrows(IndexOutOfBoundsException::class.java) { src.copyTo(dst, offset = 0, byteCount = -1) }
        assertThrows(IndexOutOfBoundsException::class.java) { src.copyTo(dst, offset = 0, byteCount = 6) }
        assertThrows(IndexOutOfBoundsException::class.java) { src.copyTo(dst, offset = 6, byteCount = 0) }
        assertThrows(IndexOutOfBoundsException::class.java) { src.copyTo(dst, offset = 1, byteCount = Long.MAX_VALUE) }
    }

    @Test
    public fun copyToSelfAcrossMultipleSegmentsDuplicatesBytes() {
        val payload = ByteArray(100 * 1024) { (it % 251).toByte() }
        val buf = bufferWith(payload)
        buf.copyTo(buf, offset = 0L, byteCount = buf.size)
        assertEquals(payload.size.toLong() * 2L, buf.size)
        assertArrayEquals(payload + payload, buf.readByteArray())

        val partialPayload = ByteArray(25_000) { (it % 241).toByte() }
        val partial = bufferWith(partialPayload)
        partial.copyTo(partial, offset = 5_000L, byteCount = 15_000L)
        assertEquals(40_000L, partial.size)
        assertArrayEquals(
            partialPayload + partialPayload.copyOfRange(5_000, 20_000),
            partial.readByteArray(),
        )

        // Also cover a non-full middle segment created by moving a sub-segment from another buffer.
        val head = ByteArray(7_500) { 1 }
        val middle = ByteArray(5_000) { 2 }
        val tail = ByteArray(10_000) { 3 }
        val donor = bufferWith(middle)
        val stitched =
            bufferWith(head).apply {
                write(donor, middle.size.toLong())
                write(tail)
            }
        val expectedStitched = head + middle + tail
        stitched.copyTo(stitched, offset = 0L, byteCount = stitched.size)
        assertArrayEquals(expectedStitched + expectedStitched, stitched.readByteArray())
    }

    // ----- Buffer read & write (IO-1..IO-4, IO-7, IO-11..IO-15, #311) -----

    @Test
    public fun bufferReadMovesBytesToNativeAndForeignTargets() {
        val src = bufferWith("abcde")
        val dst = freshBuffer()
        assertEquals(3L, src.read(dst, 3))
        assertEquals(2L, src.size)
        assertEquals("abc", dst.readUtf8())

        val foreign = ForeignBuffer(provider())
        assertEquals(2L, src.read(foreign, 10))
        assertArrayEquals("de".toByteArray(StandardCharsets.UTF_8), foreign.snapshot())
        assertEquals(-1L, src.read(dst, 4))
        assertEquals(-1L, src.read(foreign, 4))
    }

    @Test
    public fun bufferZeroByteReadAlwaysReturnsZeroEvenWhenExhausted() {
        val nonEmpty = bufferWith("abc")
        val dst = freshBuffer()
        val foreign = ForeignBuffer(provider())
        assertEquals(0L, nonEmpty.read(dst, 0))
        assertEquals(0L, nonEmpty.read(foreign, 0))
        assertEquals(3L, nonEmpty.size)
        assertEquals(0L, dst.size)

        val empty = freshBuffer()
        assertTrue(empty.isExhausted())
        assertEquals(0L, empty.read(dst, 0))
        assertEquals(0L, empty.read(foreign, 0))
        assertEquals(0L, dst.size)
    }

    @Test
    public fun bufferWriteMovesWholeAndPartialSegmentsAndUpdatesSizes() {
        val payload = ByteArray(25_000) { (it % 251).toByte() }
        val src = bufferWith(payload)
        val dst = freshBuffer()

        // Move 10_000 bytes (> 8 KiB segment size) to exercise whole-segment handoff + partial split.
        dst.write(src, 10_000L)
        assertEquals(10_000L, dst.size)
        assertEquals(15_000L, src.size)

        // Move remaining 15_000 bytes across multiple segments.
        dst.write(src, 15_000L)
        assertEquals(25_000L, dst.size)
        assertEquals(0L, src.size)
        assertTrue(src.isExhausted())
        assertArrayEquals(payload, dst.readByteArray())
    }

    @Test
    public fun bufferWriteFromForeignBufferCopiesBytes() {
        val src = ForeignBuffer(provider()).apply { writeUtf8("hello") }
        val dst = freshBuffer()
        dst.write(src, 5)
        assertEquals("hello", dst.readUtf8())
        assertEquals(0L, src.size)
    }

    @Test
    public fun bufferWriteOverLengthThrowsEofWithoutMovingAnyBytes() {
        val src = bufferWith("ab")
        val dst = freshBuffer()
        assertThrows(EOFException::class.java) { dst.write(src, 5) }
        assertEquals(2L, src.size, "Over-length Buffer.write must not consume any bytes from source")
        assertEquals(0L, dst.size, "Over-length Buffer.write must not append any bytes to destination")
        assertEquals("ab", src.readUtf8())

        val large = ByteArray(10_000) { (it % 251).toByte() }
        val largeSrc = bufferWith(large)
        val largeDst = freshBuffer()
        assertThrows(EOFException::class.java) { largeDst.write(largeSrc, 10_001L) }
        assertEquals(10_000L, largeSrc.size, "Multi-segment over-length Buffer.write must leave source intact")
        assertEquals(0L, largeDst.size, "Multi-segment over-length Buffer.write must leave destination empty")
        assertArrayEquals(large, largeSrc.readByteArray())

        val foreignSrc = ForeignBuffer(provider()).apply { writeUtf8("xy") }
        val foreignDst = freshBuffer()
        assertThrows(EOFException::class.java) { foreignDst.write(foreignSrc, 3) }
        assertEquals(2L, foreignSrc.size)
        assertEquals(0L, foreignDst.size)
    }

    @Test
    public fun bufferReadAndWriteRejectNegativeByteCount() {
        val src = bufferWith("data")
        val dst = freshBuffer()
        assertThrows(IllegalArgumentException::class.java) { src.read(dst, -1) }
        assertThrows(IllegalArgumentException::class.java) { dst.write(src, -1) }
    }

    @Test
    public fun bufferWriteToSelfThrowsIllegalArgumentExceptionEvenWhenOverLength() {
        val b = bufferWith("ab")
        assertThrows(IllegalArgumentException::class.java) { b.write(b, 0L) }
        assertThrows(IllegalArgumentException::class.java) { b.write(b, 1L) }
        assertThrows(IllegalArgumentException::class.java) { b.write(b, 5L) }
        assertEquals(2L, b.size)
        assertEquals("ab", b.readUtf8())
    }

    @Test
    public fun bufferTypedReadsAndWritesRoundTrip() {
        val b = freshBuffer()
        b.write(byteArrayOf(1, 2))
        assertEquals(1.toByte(), b.readByte())
        assertEquals(2.toByte(), b.readByte())
        assertTrue(b.isExhausted())
        assertThrows(EOFException::class.java) { b.readByte() }

        b.write("01234567".toByteArray(StandardCharsets.UTF_8), 2, 4)
        assertEquals("2345", b.readUtf8())

        b.writeUtf8("héllo, world")
        assertEquals("héllo", b.readUtf8(6))
        assertEquals(", world", b.readUtf8())

        b.writeUtf8("hello, world", 7, 12)
        assertEquals("world", b.readUtf8())

        b.writeString("héllo", StandardCharsets.ISO_8859_1)
        assertEquals("héllo", b.readString(StandardCharsets.ISO_8859_1))

        b.writeUtf8("xxxYY")
        b.skip(0)
        b.skip(3)
        assertEquals("YY", b.readUtf8())
        b.skip(0)
        assertThrows(EOFException::class.java) { b.skip(1) }
    }

    @Test
    public fun bufferExactReadsFailWithEofWhenInsufficientBytesRemain() {
        val b = bufferWith("abc")
        assertThrows(EOFException::class.java) { b.readByteArray(4) }
        assertThrows(EOFException::class.java) { b.readUtf8(4) }
    }

    @Test
    public fun bufferFlushAndCloseAreIdempotentAndPreserveInMemoryContents() {
        val b = bufferWith("residual")
        b.flush()
        b.close()
        b.close()
        assertArrayEquals("residual".toByteArray(StandardCharsets.UTF_8), b.snapshot())
    }

    @Test
    public fun bufferStreamBridgesRoundTripIncludingHighBitBytes() {
        val b = freshBuffer()
        val out = b.outputStream()
        out.write(0xFF)
        out.write("BC".toByteArray(StandardCharsets.UTF_8))
        out.flush()

        val input = b.inputStream()
        assertEquals(0xFF, input.read(), "Single-byte InputStream.read must return unsigned 0..255")
        val tail = ByteArray(2)
        assertEquals(2, input.read(tail))
        assertArrayEquals("BC".toByteArray(StandardCharsets.UTF_8), tail)
        assertEquals(-1, input.read())
    }

    // ----- BufferedSource (IO-1..IO-3, IO-6, IO-11..IO-16, IO-19, IO-23, IO-41, IO-42) -----

    @Test
    public fun bufferedSourceReadsIntoNativeAndForeignBuffers() {
        val src = streamSource("payload")
        val dst = freshBuffer()
        assertEquals(7L, src.read(dst, 7))
        assertEquals("payload", dst.readUtf8())

        val data = "abcdefghij"
        val src2 = streamSource(data)
        val foreign = ForeignBuffer(provider())
        var total = 0L
        while (!src2.isExhausted()) {
            val n = src2.read(foreign, 4)
            assertTrue(n > 0L)
            total += n
        }
        assertEquals(data.length.toLong(), total)
        assertArrayEquals(data.toByteArray(StandardCharsets.UTF_8), foreign.snapshot())
        assertEquals(-1L, src2.read(foreign, 8))
    }

    @Test
    public fun bufferedSourceZeroByteReadAlwaysReturnsZeroEvenWhenExhausted() {
        val nonEmpty = streamSource("xyz")
        val dst = freshBuffer()
        val foreign = ForeignBuffer(provider())
        assertEquals(0L, nonEmpty.read(dst, 0))
        assertEquals(0L, nonEmpty.read(foreign, 0))
        assertFalse(nonEmpty.isExhausted())

        val empty = streamSource(ByteArray(0))
        assertTrue(empty.isExhausted())
        assertEquals(0L, empty.read(dst, 0))
        assertEquals(0L, empty.read(foreign, 0))
        assertEquals(0L, dst.size)
    }

    @Test
    public fun bufferedSourceRejectsNegativeByteCount() {
        val src = streamSource("data")
        assertThrows(IllegalArgumentException::class.java) { src.read(freshBuffer(), -1) }
    }

    @Test
    public fun bufferedSourceTypedReadsSkipAndStreamBridge() {
        val src = streamSource(byteArrayOf(7, 8, 9))
        assertFalse(src.isExhausted())
        assertEquals(7.toByte(), src.readByte())
        assertEquals(8.toByte(), src.readByte())
        assertEquals(9.toByte(), src.readByte())
        assertTrue(src.isExhausted())
        assertThrows(EOFException::class.java) { src.readByte() }

        val exact = streamSource("abcde")
        assertArrayEquals("abc".toByteArray(StandardCharsets.UTF_8), exact.readByteArray(3))
        assertEquals("de", exact.readUtf8())

        val utf8 = streamSource("héllo-world")
        assertEquals("héllo", utf8.readUtf8(6))
        assertEquals("-world", utf8.readUtf8())

        val latin1 = streamSource("héllo".toByteArray(StandardCharsets.ISO_8859_1))
        assertEquals("héllo", latin1.readString(StandardCharsets.ISO_8859_1))

        val skippable = streamSource("01234")
        skippable.skip(0)
        skippable.skip(2)
        assertEquals("234", skippable.readUtf8())
        skippable.skip(0)
        assertThrows(EOFException::class.java) { skippable.skip(1) }

        val bridged = streamSource(byteArrayOf(0xFE.toByte(), 'A'.code.toByte()))
        val stream = bridged.inputStream()
        assertEquals(0xFE, stream.read())
        val rest = ByteArray(4)
        assertEquals(1, stream.read(rest))
        assertEquals('A'.code.toByte(), rest[0])
        assertEquals(-1, stream.read())
    }

    @Test
    public fun bufferedSourceAdaptsPrimitiveSourceAcrossMultipleSegments() {
        val payload = ByteArray(50_000) { (it % 251).toByte() }
        val closeCount = AtomicInteger(0)
        val primitive = ChunkedMemorySource(payload, chunkSize = 4096, closeCount = closeCount)
        val buffered = provider().bufferedSource(primitive)
        assertArrayEquals(payload, buffered.readByteArray())
        assertTrue(buffered.isExhausted())
        buffered.close()
        buffered.close()
        assertEquals(1, closeCount.get())
    }

    @Test
    public fun bufferedSourceInputStreamCloseClosesUnderlyingStreamOnce() {
        val closeCount = AtomicInteger(0)
        val tracking = TrackingInputStream("hello".toByteArray(StandardCharsets.UTF_8), closeCount)
        val src = provider().source(tracking)
        src.inputStream().close()
        assertEquals(1, closeCount.get())
        src.close()
        assertEquals(1, closeCount.get())
    }

    @Test
    public fun bufferedSourceUseAfterCloseThrowsIoException() {
        val src = streamSource("payload")
        val streamBeforeClose = src.inputStream()
        src.close()
        src.close()

        assertThrows(IOException::class.java) { src.read(freshBuffer(), 4) }
        assertThrows(IOException::class.java) { src.isExhausted() }
        assertThrows(IOException::class.java) { src.readByte() }
        assertThrows(IOException::class.java) { src.readByteArray() }
        assertThrows(IOException::class.java) { src.readByteArray(1) }
        assertThrows(IOException::class.java) { src.readUtf8() }
        assertThrows(IOException::class.java) { src.readUtf8(1) }
        assertThrows(IOException::class.java) { src.readString(StandardCharsets.UTF_8) }
        assertThrows(IOException::class.java) { src.skip(1) }
        assertThrows(IOException::class.java) { streamBeforeClose.read() }
    }

    // ----- Independent peeks & close propagation (IO-19, IO-23, IO-41, IO-42) -----

    @Test
    public fun bufferPeeksAreIndependentOfParentAndEachOther() {
        val payload = ByteArray(25_000) { (it % 251).toByte() }
        val buf = bufferWith(payload)
        val peek1 = buf.peek()
        val peek2 = buf.peek()

        val p1Head = peek1.readByteArray(10_000)
        val p2All = peek2.readByteArray()
        val p1Tail = peek1.readByteArray()

        assertArrayEquals(payload.copyOfRange(0, 10_000), p1Head)
        assertArrayEquals(payload.copyOfRange(10_000, payload.size), p1Tail)
        assertArrayEquals(payload, p2All)
        assertEquals(payload.size.toLong(), buf.size, "Peeks must not advance parent buffer cursor")
        assertArrayEquals(payload, buf.readByteArray())
    }

    @Test
    public fun bufferedSourcePeeksAreIndependentOfParentAndEachOther() {
        val payload = ByteArray(25_000) { (it % 251).toByte() }
        val src = streamSource(payload)
        val peek1 = src.peek()
        val peek2 = src.peek()

        val p1First = peek1.readByteArray(9_000)
        val p2First = peek2.readByteArray(12_000)
        val p1Rest = peek1.readByteArray()
        val p2Rest = peek2.readByteArray()

        assertArrayEquals(payload, p1First + p1Rest)
        assertArrayEquals(payload, p2First + p2Rest)
        assertArrayEquals(payload, src.readByteArray(), "Parent source must still read from byte 0")
    }

    @Test
    public fun closingPeekDoesNotCloseRootAndClosingRootInvalidatesPeek() {
        val closeCount = AtomicInteger(0)
        val tracking = TrackingInputStream("hello".toByteArray(StandardCharsets.UTF_8), closeCount)
        val root = provider().source(tracking)
        val peek1 = root.peek()
        val peek2 = root.peek()

        peek1.close()
        assertEquals(0, closeCount.get(), "Closing a peek must not close the root's delegate")
        assertThrows(IOException::class.java) { peek1.readByte() }
        assertEquals('h'.code.toByte(), peek2.readByte())

        root.close()
        assertEquals(1, closeCount.get(), "Closing root must close the delegate exactly once")
        assertThrows(IOException::class.java) { peek2.readByte() }
    }

    @Test
    public fun failingRootCloseStillInvalidatesExistingAndNewPeeks() {
        val closeCount = AtomicInteger(0)
        val failing =
            object : InputStream() {
                private val inner = ByteArrayInputStream("hello".toByteArray(StandardCharsets.UTF_8))

                override fun read(): Int = inner.read()

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = inner.read(b, off, len)

                override fun close() {
                    closeCount.incrementAndGet()
                    throw IOException("close boom")
                }
            }
        val root = provider().source(failing)
        val peek = root.peek()
        assertEquals('h'.code.toByte(), peek.readByte())

        val thrown = assertThrows(IOException::class.java) { root.close() }
        assertEquals("close boom", thrown.message)
        assertEquals(1, closeCount.get())

        assertThrows(IOException::class.java) { root.readByte() }
        assertThrows(IOException::class.java) { peek.readByte() }
        assertThrows(IOException::class.java) { root.peek().readByte() }
        assertThrows(IOException::class.java) { root.peek().inputStream().available() }

        root.close()
        assertEquals(1, closeCount.get(), "Second close after a failing close must be a no-op")
    }

    @Test
    public fun growableBufferPeekAndBufferedSourceObserveBytesWrittenAfterEof() {
        val peekable = freshBuffer()
        val peek = peekable.peek()
        assertTrue(peek.isExhausted())
        peekable.writeUtf8("after")
        assertFalse(peek.isExhausted())
        assertEquals("after", peek.readUtf8())
        assertTrue(peek.isExhausted())

        val crossSegment = ByteArray(10_000) { (it % 251).toByte() }
        peekable.write(crossSegment)
        assertFalse(peek.isExhausted())
        assertArrayEquals(crossSegment, peek.readByteArray())
        assertEquals(5L + crossSegment.size, peekable.size, "Peek must not consume parent buffer")

        val growable = freshBuffer()
        val buffered = provider().bufferedSource(growable)
        assertTrue(buffered.isExhausted())
        growable.writeUtf8("after")
        assertFalse(buffered.isExhausted())
        assertEquals("after", buffered.readUtf8())
        assertTrue(buffered.isExhausted())

        growable.writeUtf8("more")
        assertFalse(buffered.isExhausted())
        assertEquals("more", buffered.readUtf8())
    }

    // ----- BufferedSink & writeAll (IO-4..IO-6, IO-13, IO-16, IO-17, IO-41, IO-42, #311) -----

    @Test
    public fun bufferedSinkWritesNativeForeignBytesStringsAndStreams() {
        val (sink, out) = byteSink()
        val nativeBuf = bufferWith("hello-")
        val foreignBuf = ForeignBuffer(provider()).apply { writeUtf8("foreign-") }
        sink.write(nativeBuf, 6)
        sink.write(foreignBuf, 8)
        sink.write("arr-".toByteArray(StandardCharsets.UTF_8))
        sink.write("01234567".toByteArray(StandardCharsets.UTF_8), 2, 4)
        sink.writeUtf8("-héllo-")
        sink.writeUtf8("hello, world", 7, 12)
        sink.writeString("-é", StandardCharsets.ISO_8859_1)
        sink.flush()

        val expected =
            "hello-foreign-arr-2345-héllo-world-".toByteArray(StandardCharsets.UTF_8) +
                "é".toByteArray(StandardCharsets.ISO_8859_1)
        assertArrayEquals(expected, out.toByteArray())
    }

    @Test
    public fun bufferedSinkOverLengthWriteThrowsEofWithoutMovingAnyBytes() {
        val (sink, out) = byteSink()
        val src = bufferWith("ab")
        assertThrows(EOFException::class.java) { sink.write(src, 5) }
        sink.flush()
        assertEquals(2L, src.size, "Over-length BufferedSink.write must not consume any bytes from source")
        assertEquals(0, out.size(), "Over-length BufferedSink.write must not emit any bytes downstream")
        assertEquals("ab", src.readUtf8())

        val large = ByteArray(10_000) { (it % 251).toByte() }
        val largeSrc = bufferWith(large)
        assertThrows(EOFException::class.java) { sink.write(largeSrc, 10_001L) }
        sink.flush()
        assertEquals(10_000L, largeSrc.size)
        assertEquals(0, out.size())

        val foreignSrc = ForeignBuffer(provider()).apply { writeUtf8("xy") }
        assertThrows(EOFException::class.java) { sink.write(foreignSrc, 3) }
        sink.flush()
        assertEquals(2L, foreignSrc.size)
        assertEquals(0, out.size())
    }

    @Test
    public fun bufferedSinkRejectsNegativeByteCount() {
        val (sink, _) = byteSink()
        val src = bufferWith("data")
        assertThrows(IllegalArgumentException::class.java) { sink.write(src, -1) }
    }

    @Test
    public fun bufferedSinkAdaptsPrimitiveSinkAndForwardsFlushAndCloseOnce() {
        val target = RecordingSink()
        val sink = provider().bufferedSink(target)
        val payload = ByteArray(50_000) { (it % 251).toByte() }
        sink.write(payload)
        sink.flush()
        assertArrayEquals(payload, target.out.toByteArray())
        assertTrue(target.flushCount >= 1)

        sink.close()
        sink.close()
        assertEquals(1, target.closeCount)
    }

    @Test
    public fun bufferedSinkOutputStreamBridgeWritesAndClosesOwningSink() {
        val closeCount = AtomicInteger(0)
        val out = ByteArrayOutputStream()
        val tracking = TrackingOutputStream(out, closeCount)
        val sink = provider().sink(tracking)
        sink.outputStream().use { stream ->
            stream.write('A'.code)
            stream.write("bridged".toByteArray(StandardCharsets.UTF_8))
            stream.flush()
        }
        assertArrayEquals("Abridged".toByteArray(StandardCharsets.UTF_8), out.toByteArray())
        assertEquals(1, closeCount.get())
        sink.close()
        assertEquals(1, closeCount.get())
    }

    @Test
    public fun bufferedSinkUseAfterCloseThrowsIoException() {
        val (sink, _) = byteSink()
        val streamBeforeClose = sink.outputStream()
        sink.close()
        sink.close()

        val src = bufferWith("data")
        assertThrows(IOException::class.java) { sink.write(src, 4) }
        assertThrows(IOException::class.java) { sink.write("data".toByteArray(StandardCharsets.UTF_8)) }
        assertThrows(IOException::class.java) { sink.write("data".toByteArray(StandardCharsets.UTF_8), 0, 4) }
        assertThrows(IOException::class.java) { sink.writeAll(provider().source("data".toByteArray())) }
        assertThrows(IOException::class.java) { sink.writeUtf8("data") }
        assertThrows(IOException::class.java) { sink.writeUtf8("data", 0, 4) }
        assertThrows(IOException::class.java) { sink.writeString("data", StandardCharsets.UTF_8) }
        assertThrows(IOException::class.java) { sink.flush() }
        assertThrows(IOException::class.java) { sink.outputStream() }
        assertThrows(IOException::class.java) { streamBeforeClose.write('x'.code) }
        assertThrows(IOException::class.java) { streamBeforeClose.flush() }
    }

    @Test
    public fun writeAllDrainsNativeAndForeignSourcesAcrossMultipleSegments() {
        val payload = ByteArray(50_000) { (it % 251).toByte() }

        val (sink1, out1) = byteSink()
        val nativeSrc = provider().source(payload)
        assertEquals(payload.size.toLong(), sink1.writeAll(nativeSrc))
        sink1.flush()
        assertArrayEquals(payload, out1.toByteArray())
        assertTrue(nativeSrc.isExhausted())

        val (sink2, out2) = byteSink()
        val foreignSrc = ChunkedMemorySource(payload, chunkSize = 3000)
        assertEquals(payload.size.toLong(), sink2.writeAll(foreignSrc))
        sink2.flush()
        assertArrayEquals(payload, out2.toByteArray())

        val buf = freshBuffer()
        assertEquals(payload.size.toLong(), buf.writeAll(ChunkedMemorySource(payload, chunkSize = 3000)))
        assertArrayEquals(payload, buf.readByteArray())

        val fastSrc = bufferWith("fast-path")
        val fastDst = freshBuffer()
        assertEquals(9L, fastDst.writeAll(fastSrc))
        assertEquals("fast-path", fastDst.readUtf8())
        assertTrue(fastSrc.isExhausted())
    }

    // ----- Zero-read Source contract violation (IO-1, IO-17) -----

    @Test
    public fun zeroReadSourceIsRejectedOnFirstReadWithoutRetrying() {
        val sinkZero = CountingZeroSource()
        val (sink, _) = byteSink()
        assertThrows(IOException::class.java) { sink.writeAll(sinkZero) }
        assertEquals(1, sinkZero.readCalls, "BufferedSink.writeAll must not re-read after a 0-byte read")

        val bufferZero = CountingZeroSource()
        val buf = freshBuffer()
        assertThrows(IOException::class.java) { buf.writeAll(bufferZero) }
        assertEquals(1, bufferZero.readCalls, "Buffer.writeAll must not re-read after a 0-byte read")

        val bufferedZero = CountingZeroSource()
        val buffered = provider().bufferedSource(bufferedZero)
        assertThrows(IOException::class.java) { buffered.readByte() }
        assertEquals(1, bufferedZero.readCalls, "bufferedSource(Source) must not re-read after a 0-byte read")
    }

    // ----- Helpers -----

    private class CountingZeroSource : Source {
        var readCalls: Int = 0
            private set

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            readCalls++
            if (readCalls > 1) {
                throw AssertionError("Provider called Source.read again ($readCalls times) after a 0-byte read")
            }
            return 0L
        }

        override fun close() {}
    }

    private class ChunkedMemorySource(
        private val data: ByteArray,
        private val chunkSize: Int,
        private val closeCount: AtomicInteger = AtomicInteger(0),
    ) : Source {
        private var offset: Int = 0

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            require(byteCount >= 0L)
            if (byteCount == 0L) return 0L
            if (offset >= data.size) return -1L
            val n = minOf(byteCount.toInt(), chunkSize, data.size - offset)
            sink.write(data, offset, n)
            offset += n
            return n.toLong()
        }

        override fun close() {
            closeCount.incrementAndGet()
        }
    }

    private class TrackingInputStream(
        bytes: ByteArray,
        private val closeCount: AtomicInteger,
    ) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)

        override fun read(): Int = inner.read()

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = inner.read(b, off, len)

        override fun close() {
            closeCount.incrementAndGet()
            inner.close()
        }
    }

    private class TrackingOutputStream(
        private val delegate: OutputStream,
        private val closeCount: AtomicInteger,
    ) : OutputStream() {
        override fun write(b: Int) {
            delegate.write(b)
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            delegate.write(b, off, len)
        }

        override fun flush() {
            delegate.flush()
        }

        override fun close() {
            closeCount.incrementAndGet()
            delegate.close()
        }
    }

    private class RecordingSink : Sink {
        val out: ByteArrayOutputStream = ByteArrayOutputStream()
        var flushCount: Int = 0
        var closeCount: Int = 0

        override fun write(
            source: Buffer,
            byteCount: Long,
        ) {
            out.write(source.readByteArray(byteCount))
        }

        override fun flush() {
            flushCount++
        }

        override fun close() {
            closeCount++
        }
    }

    /** Minimal foreign [Buffer] forcing every cross-provider fallback branch in the provider under test. */
    private class ForeignBuffer(
        private val hostProvider: IoProvider,
    ) : Buffer {
        private val store = ByteArrayOutputStream()
        private var readPos = 0
        private var cached: ByteArray? = null

        private fun bytes(): ByteArray = cached ?: store.toByteArray().also { cached = it }

        override val size: Long
            get() = (bytes().size - readPos).toLong()

        override fun snapshot(): ByteArray {
            val arr = bytes()
            return arr.copyOfRange(readPos, arr.size)
        }

        override fun clear() {
            store.reset()
            cached = null
            readPos = 0
        }

        override fun copyTo(
            out: Buffer,
            offset: Long,
            byteCount: Long,
        ): Buffer {
            val arr = bytes()
            out.write(arr, readPos + offset.toInt(), byteCount.toInt())
            return this
        }

        override fun isExhausted(): Boolean = size == 0L

        override fun readByte(): Byte {
            if (size == 0L) throw EOFException()
            return bytes()[readPos++]
        }

        override fun readByteArray(): ByteArray {
            val rem = snapshot()
            readPos = bytes().size
            return rem
        }

        override fun readByteArray(byteCount: Long): ByteArray {
            require(byteCount >= 0L)
            if (byteCount > size) throw EOFException()
            val arr = bytes()
            val n = byteCount.toInt()
            val out = arr.copyOfRange(readPos, readPos + n)
            readPos += n
            return out
        }

        override fun readUtf8(): String = String(readByteArray(), StandardCharsets.UTF_8)

        override fun readUtf8(byteCount: Long): String = String(readByteArray(byteCount), StandardCharsets.UTF_8)

        override fun readString(charset: Charset): String = String(readByteArray(), charset)

        override fun peek(): BufferedSource = throw UnsupportedOperationException("unused")

        override fun inputStream(): InputStream = throw UnsupportedOperationException("unused")

        override fun skip(byteCount: Long) {
            if (byteCount > size) throw EOFException()
            readPos += byteCount.toInt()
        }

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            require(byteCount >= 0L)
            if (byteCount == 0L) return 0L
            if (isExhausted()) return -1L
            val avail = minOf(byteCount, size)
            sink.write(readByteArray(avail))
            return avail
        }

        override fun write(source: ByteArray): BufferedSink {
            store.write(source)
            cached = null
            return this
        }

        override fun write(
            source: ByteArray,
            offset: Int,
            byteCount: Int,
        ): BufferedSink {
            store.write(source, offset, byteCount)
            cached = null
            return this
        }

        override fun writeAll(source: Source): Long {
            var total = 0L
            val staging = hostProvider.buffer()
            while (true) {
                val n = source.read(staging, 4096)
                if (n <= 0L) break
                write(staging.readByteArray())
                total += n
            }
            return total
        }

        override fun writeUtf8(string: String): BufferedSink = write(string.toByteArray(StandardCharsets.UTF_8))

        override fun writeUtf8(
            string: String,
            beginIndex: Int,
            endIndex: Int,
        ): BufferedSink = write(string.substring(beginIndex, endIndex).toByteArray(StandardCharsets.UTF_8))

        override fun writeString(
            string: String,
            charset: Charset,
        ): BufferedSink = write(string.toByteArray(charset))

        override fun outputStream(): OutputStream = throw UnsupportedOperationException("unused")

        override fun write(
            source: Buffer,
            byteCount: Long,
        ) {
            require(byteCount >= 0L)
            if (byteCount > source.size) throw EOFException()
            write(source.readByteArray(byteCount))
        }

        override fun flush() {}

        override fun close() {}
    }
}
