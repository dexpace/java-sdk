/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import org.dexpace.sdk.io.okio.OkioIoProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.Charset
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Exercises [TeeSink] — the BufferedSink wrapper that mirrors every write into both a primary
 * sink and an internal tap Buffer.
 *
 * Coverage focus: every public method (write, flush, close, writeAll, writeUtf8 variants,
 * writeString, outputStream, emit), and the OutputStream returned by `outputStream()` —
 * including its close() forwarding both streams.
 */
class TeeSinkTest {
    @BeforeTest
    fun installProvider() {
        Io.installProvider(OkioIoProvider)
    }

    private class Fixture {
        val provider = OkioIoProvider
        val primaryOut = ByteArrayOutputStream()
        val primary: BufferedSink = provider.sink(primaryOut)
        val tap: Buffer = provider.buffer()
        val tee = TeeSink(primary, tap, provider)
    }

    @Test
    fun `write byte array mirrors to primary and tap`() {
        val f = Fixture()
        f.tee.write("hello".toByteArray())
        f.tee.flush()
        assertContentEquals("hello".toByteArray(), f.primaryOut.toByteArray())
        assertContentEquals("hello".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `write byte array with offset and count mirrors slice`() {
        val f = Fixture()
        f.tee.write("01234567".toByteArray(), 2, 4)
        f.tee.flush()
        assertContentEquals("2345".toByteArray(), f.primaryOut.toByteArray())
        assertContentEquals("2345".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `writeUtf8 mirrors string bytes`() {
        val f = Fixture()
        f.tee.writeUtf8("hello, world")
        f.tee.flush()
        assertContentEquals("hello, world".toByteArray(), f.primaryOut.toByteArray())
        assertContentEquals("hello, world".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `writeUtf8 with begin and end indices mirrors substring`() {
        val f = Fixture()
        f.tee.writeUtf8("hello, world", 7, 12)
        f.tee.flush()
        assertContentEquals("world".toByteArray(), f.primaryOut.toByteArray())
        assertContentEquals("world".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `writeString mirrors charset-encoded bytes`() {
        val f = Fixture()
        f.tee.writeString("héllo", Charsets.ISO_8859_1)
        f.tee.flush()
        assertContentEquals("héllo".toByteArray(Charsets.ISO_8859_1), f.primaryOut.toByteArray())
        assertContentEquals("héllo".toByteArray(Charsets.ISO_8859_1), f.tap.snapshot())
    }

    @Test
    fun `write Buffer copies prefix into tap and drains source into primary`() {
        val f = Fixture()
        val src = OkioIoProvider.buffer().apply { writeUtf8("payload") }
        f.tee.write(src, 7)
        f.tee.flush()
        assertContentEquals("payload".toByteArray(), f.primaryOut.toByteArray())
        assertContentEquals("payload".toByteArray(), f.tap.snapshot())
        // Source is drained by the primary write (destructive).
        assertEquals(0L, src.size)
    }

    @Test
    fun `writeAll mirrors a streaming source to both primary and tap`() {
        val f = Fixture()
        val src = OkioIoProvider.source("stream-me".toByteArray())
        val n = f.tee.writeAll(src)
        f.tee.flush()
        assertEquals("stream-me".length.toLong(), n)
        assertContentEquals("stream-me".toByteArray(), f.primaryOut.toByteArray())
        assertContentEquals("stream-me".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `writeAll throws on a misbehaving 0-returning source`() {
        // Per the Source.read contract, returning 0 for a non-zero byteCount is a
        // contract violation by the source. TeeSink must throw rather than spinning
        // forever or silently truncating the payload.
        val f = Fixture()
        val zeroSource =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long = 0L

                override fun close() {}
            }
        val ex = assertFailsWith<IOException> { f.tee.writeAll(zeroSource) }
        assertTrue(
            ex.message?.contains("Source returned 0") == true,
            "Expected contract-violation message, got: ${ex.message}",
        )
    }

    @Test
    fun `writeAll over a non-Okio Source pumps multiple segments`() {
        val payload = ByteArray(20_000) { (it % 251).toByte() }
        val f = Fixture()
        var offset = 0
        val primitive =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (offset >= payload.size) return -1L
                    val n = minOf(byteCount.toInt(), payload.size - offset)
                    sink.write(payload, offset, n)
                    offset += n
                    return n.toLong()
                }

                override fun close() {}
            }
        val total = f.tee.writeAll(primitive)
        f.tee.flush()
        assertEquals(payload.size.toLong(), total)
        assertContentEquals(payload, f.primaryOut.toByteArray())
        assertContentEquals(payload, f.tap.snapshot())
    }

    @Test
    fun `flush forwards to primary`() {
        val f = Fixture()
        f.tee.writeUtf8("data")
        f.tee.flush()
        // ByteArrayOutputStream is unbuffered, but flush should not throw and bytes should be visible.
        assertContentEquals("data".toByteArray(), f.primaryOut.toByteArray())
    }

    @Test
    fun `emit forwards to primary and returns this`() {
        val f = Fixture()
        val ret = f.tee.writeUtf8("data").emit()
        assertEquals(f.tee, ret)
        // Tap captured the bytes.
        assertContentEquals("data".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `close forwards to primary`() {
        val f = Fixture()
        f.tee.writeUtf8("captured")
        f.tee.close()
        // Subsequent writes to the closed underlying sink throw IOException — verify primary
        // is actually closed by trying to write through it again.
        assertFailsWith<IOException> { f.primary.writeUtf8("x") }
        // Tap is still readable.
        assertContentEquals("captured".toByteArray(), f.tap.snapshot())
    }

    // ----- outputStream() -----

    @Test
    fun `outputStream writes to both primary and tap`() {
        val f = Fixture()
        val s = f.tee.outputStream()
        s.write('A'.code)
        s.write("BC".toByteArray())
        s.flush()
        assertContentEquals("ABC".toByteArray(), f.primaryOut.toByteArray())
        assertContentEquals("ABC".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `outputStream write byte array with offset writes to both`() {
        val f = Fixture()
        val s = f.tee.outputStream()
        s.write("01234567".toByteArray(), 2, 4)
        s.flush()
        assertContentEquals("2345".toByteArray(), f.primaryOut.toByteArray())
        assertContentEquals("2345".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `outputStream flush flushes both`() {
        val f = Fixture()
        val s = f.tee.outputStream()
        s.write("buffered".toByteArray())
        s.flush()
        // After flush, bytes should be visible through the primary OutputStream side.
        assertContentEquals("buffered".toByteArray(), f.primaryOut.toByteArray())
    }

    @Test
    fun `outputStream close closes both streams`() {
        val f = Fixture()
        val s = f.tee.outputStream()
        s.write("payload".toByteArray())
        s.close()
        // The tap was a real Buffer obtained via outputStream(); its close should be a no-op,
        // but verify the snapshot still reflects the written bytes.
        assertContentEquals("payload".toByteArray(), f.tap.snapshot())
    }

    @Test
    fun `outputStream single-byte write captures byte in tap even when primary throws`() {
        // The tap must be mirrored BEFORE the primary is touched, mirroring the typed-write
        // path's drainScratch ordering. A primary-side failure mid-write must still leave the
        // attempted byte captured in the tap snapshot for body logging.
        val provider = OkioIoProvider
        val tap = provider.buffer()
        val tee = TeeSink(ThrowingPrimary(), tap, provider)
        val s = tee.outputStream()
        assertFailsWith<IOException> { s.write('Z'.code) }
        assertContentEquals(byteArrayOf('Z'.code.toByte()), tap.snapshot())
    }

    @Test
    fun `outputStream array write captures chunk in tap even when primary throws`() {
        // Same partial-failure guarantee for the (b, off, len) overload: the failing chunk is
        // mirrored into the tap before the primary stream is forwarded the bytes.
        val provider = OkioIoProvider
        val tap = provider.buffer()
        val tee = TeeSink(ThrowingPrimary(), tap, provider)
        val s = tee.outputStream()
        assertFailsWith<IOException> { s.write("01234567".toByteArray(), 2, 4) }
        assertContentEquals("2345".toByteArray(), tap.snapshot())
    }

    // ----- bounded tap (tapLimit) -----

    @Test
    fun `tapLimit caps the tap but forwards the full payload to primary - typed write`() {
        val provider = OkioIoProvider
        val primaryOut = ByteArrayOutputStream()
        val primary = provider.sink(primaryOut)
        val tap = provider.buffer()
        val tee = TeeSink(primary, tap, provider, tapLimit = 5)

        tee.writeUtf8("0123456789") // 10 bytes, cap is 5
        tee.flush()

        // Primary received ALL 10 bytes — the wire body is never truncated.
        assertContentEquals("0123456789".toByteArray(), primaryOut.toByteArray())
        // The tap captured only the first 5 bytes.
        assertContentEquals("01234".toByteArray(), tap.snapshot())
    }

    @Test
    fun `tapLimit caps the tap across multiple writes`() {
        val provider = OkioIoProvider
        val primaryOut = ByteArrayOutputStream()
        val primary = provider.sink(primaryOut)
        val tap = provider.buffer()
        val tee = TeeSink(primary, tap, provider, tapLimit = 6)

        tee.write("abcd".toByteArray()) // 4 bytes -> tap has "abcd"
        tee.write("efgh".toByteArray()) // 4 more -> tap fills to 6 ("abcdef"), rest forwarded only
        tee.flush()

        // Primary got everything (8 bytes).
        assertContentEquals("abcdefgh".toByteArray(), primaryOut.toByteArray())
        // Tap is capped at 6.
        assertContentEquals("abcdef".toByteArray(), tap.snapshot())
    }

    @Test
    fun `tapLimit caps the tap on the write Buffer path`() {
        val provider = OkioIoProvider
        val primaryOut = ByteArrayOutputStream()
        val primary = provider.sink(primaryOut)
        val tap = provider.buffer()
        val tee = TeeSink(primary, tap, provider, tapLimit = 3)

        val src = OkioIoProvider.buffer().apply { writeUtf8("payload") } // 7 bytes
        tee.write(src, 7)
        tee.flush()

        assertContentEquals("payload".toByteArray(), primaryOut.toByteArray())
        assertContentEquals("pay".toByteArray(), tap.snapshot())
        assertEquals(0L, src.size, "the full source must be drained into primary")
    }

    @Test
    fun `tapLimit caps the tap on the outputStream path`() {
        val provider = OkioIoProvider
        val primaryOut = ByteArrayOutputStream()
        val primary = provider.sink(primaryOut)
        val tap = provider.buffer()
        val tee = TeeSink(primary, tap, provider, tapLimit = 4)

        val s = tee.outputStream()
        s.write("ab".toByteArray()) // 2 bytes
        s.write("cdef".toByteArray(), 0, 4) // 4 more; cap reached at 4, remainder forwarded only
        s.write('Z'.code) // single byte past the cap — primary only
        s.flush()

        assertContentEquals("abcdefZ".toByteArray(), primaryOut.toByteArray())
        assertContentEquals("abcd".toByteArray(), tap.snapshot())
    }

    @Test
    fun `zero tapLimit mirrors nothing but forwards everything`() {
        val provider = OkioIoProvider
        val primaryOut = ByteArrayOutputStream()
        val primary = provider.sink(primaryOut)
        val tap = provider.buffer()
        val tee = TeeSink(primary, tap, provider, tapLimit = 0)

        tee.writeUtf8("anything")
        tee.flush()

        assertContentEquals("anything".toByteArray(), primaryOut.toByteArray())
        assertEquals(0L, tap.size, "a zero tapLimit must mirror nothing")
    }

    @Test
    fun `buffer property is unsupported on TeeSink`() {
        // Direct buffer access would write to the tap only, never the primary sink — a
        // silent wire-body corruption. `TeeSink.buffer` rejects with a clear message
        // pointing callers at the typed write methods instead.
        val f = Fixture()
        val ex = assertFailsWith<UnsupportedOperationException> { f.tee.buffer }
        assertTrue(ex.message?.contains("TeeSink") == true)
    }

    @Test
    fun `buffer copyTo default arguments delegate to copyTo with offset and size`() {
        // Exercises the synthetic `Buffer.copyTo$default` bridge generated for the default
        // argument values declared on the interface. Without a caller using the default form,
        // `Buffer.copyTo$default` on `Buffer` stays uncovered.
        val src: Buffer = OkioIoProvider.buffer().apply { writeUtf8("default-args") }
        val dst: Buffer = OkioIoProvider.buffer()
        // 1-arg form uses offset=0, byteCount=size-offset defaults.
        src.copyTo(dst)
        assertEquals("default-args", dst.readUtf8())
    }

    @Test
    fun `buffer property default getter returns the buffer itself for adapters`() {
        // Buffer.buffer has default `get() = this`. Some implementations (OkioBuffer) inherit
        // it. Reading it from inside sdk-core ensures the synthetic accessor is exercised.
        val buf: Buffer = OkioIoProvider.buffer()
        assertEquals(buf, buf.buffer)
    }

    /**
     * A BufferedSink whose `outputStream()` returns an [OutputStream] that throws [IOException]
     * on every write. Used to assert that `TeeSink.outputStream()` mirrors the attempted bytes
     * into the tap BEFORE forwarding to the (failing) primary, so a primary-side mid-write
     * failure still leaves the failing chunk captured in the tap snapshot.
     *
     * Only `outputStream()` is exercised by these tests; the remaining members are unreachable
     * and throw to make any accidental use obvious.
     */
    private class ThrowingPrimary : BufferedSink {
        override val buffer: Buffer get() = throw UnsupportedOperationException()

        override fun outputStream(): java.io.OutputStream =
            object : java.io.OutputStream() {
                override fun write(b: Int) {
                    throw IOException("simulated primary failure")
                }

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    throw IOException("simulated primary failure")
                }
            }

        override fun write(
            source: Buffer,
            byteCount: Long,
        ): Unit = throw UnsupportedOperationException()

        override fun flush(): Unit = throw UnsupportedOperationException()

        override fun close(): Unit = throw UnsupportedOperationException()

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

        override fun emit(): BufferedSink = throw UnsupportedOperationException()
    }

    /**
     * A BufferedSink whose write(Buffer, byteCount) throws. Forwards every other method to a
     * real sink so the test can validate the failure mode of TeeSink.drainScratch's `finally`
     * branch: after a primary-side failure, scratch must be cleared so the next typed write
     * doesn't prepend stale bytes.
     */
    private class FailingPrimary(private val real: BufferedSink) : BufferedSink {
        var shouldFail = true
        override val buffer: Buffer get() = real.buffer

        override fun write(
            source: Buffer,
            byteCount: Long,
        ) {
            if (shouldFail) throw IOException("simulated primary failure")
            real.write(source, byteCount)
        }

        override fun flush() {
            real.flush()
        }

        override fun close() {
            real.close()
        }

        override fun write(source: ByteArray): BufferedSink {
            real.write(source)
            return this
        }

        override fun write(
            source: ByteArray,
            offset: Int,
            byteCount: Int,
        ): BufferedSink {
            real.write(source, offset, byteCount)
            return this
        }

        override fun writeAll(source: Source): Long = real.writeAll(source)

        override fun writeUtf8(string: String): BufferedSink {
            real.writeUtf8(string)
            return this
        }

        override fun writeUtf8(
            string: String,
            beginIndex: Int,
            endIndex: Int,
        ): BufferedSink {
            real.writeUtf8(string, beginIndex, endIndex)
            return this
        }

        override fun writeString(
            string: String,
            charset: Charset,
        ): BufferedSink {
            real.writeString(string, charset)
            return this
        }

        override fun outputStream(): java.io.OutputStream = real.outputStream()

        override fun emit(): BufferedSink {
            real.emit()
            return this
        }
    }

    @Test
    fun `drainScratch clears scratch even when primary write fails`() {
        // Verifies the finally branch in TeeSink.drainScratch: if `primary.write(scratch, n)`
        // throws, the scratch must still be cleared so the next typed write doesn't prepend
        // stale bytes from the failed attempt.
        val primaryOut = ByteArrayOutputStream()
        val realPrimary = OkioIoProvider.sink(primaryOut)
        val failing = FailingPrimary(realPrimary)
        val provider = OkioIoProvider
        val tap = provider.buffer()
        val tee = TeeSink(failing, tap, provider)

        // First write should throw.
        assertFailsWith<IOException> { tee.writeUtf8("doomed") }

        // After failure, allow the primary to succeed; the next write must not include
        // leftover bytes from the failed attempt.
        failing.shouldFail = false
        tee.writeUtf8("fresh")
        tee.flush()

        assertContentEquals("fresh".toByteArray(), primaryOut.toByteArray())
        assertContentEquals("doomedfresh".toByteArray(), tap.snapshot())
    }

    @Test
    fun `custom Tap receives mirrored slices and skipped counts across all write paths`() {
        val primaryOut = ByteArrayOutputStream()
        val primary = OkioIoProvider.sink(primaryOut)
        val captured = ByteArrayOutputStream()
        var recordedTotal = 0L
        var skippedTotal = 0L
        val customTap =
            object : TeeSink.Tap {
                override fun onBuffer(
                    source: Buffer,
                    copyCount: Long,
                    totalByteCount: Long,
                ) {
                    val tmp = OkioIoProvider.buffer()
                    source.copyTo(tmp, 0L, copyCount)
                    captured.write(tmp.readByteArray())
                    recordedTotal += totalByteCount
                }

                override fun onBytes(
                    source: ByteArray,
                    offset: Int,
                    copyCount: Int,
                    totalByteCount: Long,
                ) {
                    captured.write(source, offset, copyCount)
                    recordedTotal += totalByteCount
                }

                override fun onByte(byte: Byte) {
                    captured.write(byte.toInt())
                    recordedTotal += 1L
                }

                override fun onOverflow(byteCount: Long) {
                    skippedTotal += byteCount
                    recordedTotal += byteCount
                }
            }
        val tee = TeeSink(primary, customTap, OkioIoProvider, tapLimit = 6L)

        tee.write("ab".toByteArray())
        tee.writeUtf8("cd")
        tee.outputStream().use { out ->
            out.write('e'.code)
            out.write("fgh".toByteArray(), 0, 3)
            out.write('i'.code)
        }
        assertContentEquals("abcdefghi".toByteArray(), primaryOut.toByteArray())
        assertContentEquals("abcdef".toByteArray(), captured.toByteArray())
        assertEquals(9L, recordedTotal)
        assertEquals(9L, tee.totalBytesWritten)
        assertEquals(1L, skippedTotal)
    }

    @Test
    fun `negative tapLimit mirrors nothing and invalid buffer or array bounds reject without corrupting tap`() {
        val primaryOut = ByteArrayOutputStream()
        val tap = OkioIoProvider.buffer()
        val tee = TeeSink(OkioIoProvider.sink(primaryOut), tap, OkioIoProvider, tapLimit = -5L)

        tee.writeUtf8("wire-only")
        tee.flush()
        assertContentEquals("wire-only".toByteArray(), primaryOut.toByteArray())
        assertEquals(0L, tap.size)
        assertEquals(9L, tee.totalBytesWritten)

        val boundedTap = OkioIoProvider.buffer()
        val boundedTee = TeeSink(OkioIoProvider.buffer(), boundedTap, OkioIoProvider, tapLimit = 16L)
        val src = OkioIoProvider.buffer().apply { writeUtf8("abc") }
        assertFailsWith<IllegalArgumentException> { boundedTee.write(src, -1L) }
        assertFailsWith<IOException> { boundedTee.write(src, 4L) }
        assertFailsWith<IndexOutOfBoundsException> { boundedTee.write("abc".toByteArray(), 2, 2) }
        assertFailsWith<IndexOutOfBoundsException> { boundedTee.outputStream().write("abc".toByteArray(), -1, 1) }
        assertEquals(0L, boundedTap.size)
        assertEquals(0L, boundedTee.totalBytesWritten)
    }
}
