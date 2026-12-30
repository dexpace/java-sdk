/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unit and concurrency tests for [ObservedRequestBody] (SD-63, BODY-17, BODY-18..21, XCUT-11,
 * #254, #341).
 */
class ObservedRequestBodyTest {
    @BeforeTest
    fun installProvider() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `mediaType is delegated to the wrapped body`() {
        val type = MediaType.parse("text/plain")
        val delegate = RequestBody.create("x".toByteArray(), type)
        val wrapper = ObservedRequestBody(delegate)
        assertSame(type, wrapper.mediaType())
    }

    @Test
    fun `mediaType is null when delegate exposes no media type`() {
        val delegate = RequestBody.create("x".toByteArray())
        val wrapper = ObservedRequestBody(delegate)
        assertNull(wrapper.mediaType())
    }

    @Test
    fun `contentLength is delegated to the wrapped body`() {
        val delegate = RequestBody.create("hello".toByteArray())
        val wrapper = ObservedRequestBody(delegate)
        assertEquals(5L, wrapper.contentLength())
    }

    @Test
    fun `isReplayable returns true when delegate is replayable`() {
        val delegate = RequestBody.create("x".toByteArray())
        val wrapper = ObservedRequestBody(delegate)
        assertTrue(wrapper.isReplayable())
    }

    @Test
    fun `isReplayable returns false when delegate is single-use`() {
        val delegate = RequestBody.create(Io.provider.source("x".toByteArray()))
        val wrapper = ObservedRequestBody(delegate)
        assertFalse(wrapper.isReplayable())
    }

    @Test
    fun `writeTo mirrors bytes through to sink and tap`() {
        val payload = "payload".toByteArray()
        val delegate = RequestBody.create(payload)
        val wrapper = ObservedRequestBody(delegate)
        val sink = Io.provider.buffer()

        wrapper.writeTo(sink)

        assertContentEquals(payload, sink.snapshot())
        assertContentEquals(payload, wrapper.snapshot())
        assertEquals(payload.size.toLong(), wrapper.totalBytesWritten)
    }

    @Test
    fun `captures bytes without disturbing primary OutputStream write`() {
        val original = RequestBody.create(OkioIoProvider.source("payload-xyz".toByteArray()))
        val loggable = ObservedRequestBody(original)

        val out = ByteArrayOutputStream()
        val sink = OkioIoProvider.sink(out)
        loggable.writeTo(sink)
        sink.flush()

        assertContentEquals("payload-xyz".toByteArray(), out.toByteArray())
        assertContentEquals("payload-xyz".toByteArray(), loggable.snapshot())
    }

    @Test
    fun `tee encodes once across multiple Okio segments and primary receives identical bytes`() {
        val payload = "x".repeat(20_000)
        val original =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.writeUtf8(payload)
                    sink.write(payload.toByteArray())
                    sink.flush()
                }
            }
        val loggable = ObservedRequestBody(original)

        val out = ByteArrayOutputStream()
        val sink = OkioIoProvider.sink(out)
        loggable.writeTo(sink)
        sink.flush()

        val expected = (payload + payload).toByteArray()
        assertContentEquals(expected, out.toByteArray())
        assertContentEquals(expected, loggable.snapshot())
        assertEquals(expected.size.toLong(), loggable.totalBytesWritten)
    }

    @Test
    fun `wraps single-use source without double-consuming`() {
        val data = "single-use payload"
        val original = RequestBody.create(OkioIoProvider.source(data.toByteArray()))
        val loggable = ObservedRequestBody(original)

        val out = ByteArrayOutputStream()
        val sink = OkioIoProvider.sink(out)
        loggable.writeTo(sink)
        sink.flush()

        assertContentEquals(data.toByteArray(), out.toByteArray())
        assertContentEquals(data.toByteArray(), loggable.snapshot())
    }

    @Test
    fun `writeTo clears tap between attempts so repeated writes do not accumulate`() {
        val delegate = RequestBody.create("abc".toByteArray())
        val wrapper = ObservedRequestBody(delegate)

        wrapper.writeTo(Io.provider.buffer())
        wrapper.writeTo(Io.provider.buffer())

        assertContentEquals("abc".toByteArray(), wrapper.snapshot())
        assertEquals(3L, wrapper.totalBytesWritten)
    }

    @Test
    fun `snapshot before writeTo returns empty array`() {
        val wrapper = ObservedRequestBody(RequestBody.create("x".toByteArray()))
        assertContentEquals(ByteArray(0), wrapper.snapshot())
        assertEquals(0L, wrapper.totalBytesWritten)
    }

    @Test
    fun `snapshot with maxBytes truncates to the requested prefix`() {
        val delegate = RequestBody.create("0123456789".toByteArray())
        val wrapper = ObservedRequestBody(delegate)
        wrapper.writeTo(Io.provider.buffer())
        assertContentEquals("01234".toByteArray(), wrapper.snapshot(5))
    }

    @Test
    fun `bounded snapshot preserves full tap for later reads`() {
        val payload = "abcdefghij".repeat(100)
        val wrapper = ObservedRequestBody(RequestBody.create(OkioIoProvider.source(payload.toByteArray())))
        wrapper.writeTo(OkioIoProvider.sink(ByteArrayOutputStream()))

        val preview = wrapper.snapshot(64)
        assertEquals(64, preview.size)
        assertContentEquals(payload.toByteArray().copyOfRange(0, 64), preview)
        assertEquals(1000, wrapper.snapshot().size)
    }

    @Test
    fun `snapshot with maxBytes larger than payload returns full payload`() {
        val delegate = RequestBody.create("abc".toByteArray())
        val wrapper = ObservedRequestBody(delegate)
        wrapper.writeTo(Io.provider.buffer())
        assertContentEquals("abc".toByteArray(), wrapper.snapshot(99))
    }

    @Test
    fun `snapshot maxBytes clamps to MAX_BYTE_ARRAY_SIZE`() {
        val wrapper = ObservedRequestBody(RequestBody.create("tiny".toByteArray()))
        wrapper.writeTo(OkioIoProvider.sink(ByteArrayOutputStream()))
        assertContentEquals("tiny".toByteArray(), wrapper.snapshot(Int.MAX_VALUE))
    }

    @Test
    fun `snapshot with negative maxBytes throws`() {
        val wrapper = ObservedRequestBody(RequestBody.create("x".toByteArray()))
        assertFailsWith<IllegalArgumentException> { wrapper.snapshot(-1) }
    }

    @Test
    fun `toReplayable returns this when delegate is already replayable`() {
        val delegate = RequestBody.create("x".toByteArray())
        val wrapper = ObservedRequestBody(delegate)
        assertSame(wrapper, wrapper.toReplayable(Io.provider))
    }

    @Test
    fun `toReplayable shares capture state so writing replayable copy populates original snapshot`() {
        val delegate = RequestBody.create(Io.provider.source("logged-once".toByteArray()))
        val wrapper = ObservedRequestBody(delegate)
        assertFalse(wrapper.isReplayable())

        val replayable = wrapper.toReplayable(Io.provider)
        assertNotSame(wrapper, replayable)
        assertTrue(replayable.isReplayable())
        assertTrue(replayable is ObservedRequestBody)

        val sink1 = Io.provider.buffer()
        val sink2 = Io.provider.buffer()
        replayable.writeTo(sink1)
        replayable.writeTo(sink2)

        assertContentEquals("logged-once".toByteArray(), sink1.snapshot())
        assertContentEquals("logged-once".toByteArray(), sink2.snapshot())
        assertContentEquals("logged-once".toByteArray(), replayable.snapshot())
        // #254: original wrapper held by LoggingStage sees bytes written via toReplayable().
        assertContentEquals("logged-once".toByteArray(), wrapper.snapshot())
        assertEquals(11L, wrapper.totalBytesWritten)
    }

    @Test
    fun `bounded wrapper caps the tap but streams the full body to the sink`() {
        val payload = "0123456789".toByteArray()
        val delegate = RequestBody.create(payload)
        val wrapper = ObservedRequestBody(delegate, Io.provider, tapLimit = 4)
        val sink = Io.provider.buffer()

        wrapper.writeTo(sink)

        assertContentEquals(payload, sink.snapshot())
        assertContentEquals("0123".toByteArray(), wrapper.snapshot())
        assertEquals(10L, wrapper.totalBytesWritten)
    }

    @Test
    fun `bounded wrapper preserves the tap cap and shared capture across a replayable rewrite`() {
        val delegate = RequestBody.create(Io.provider.source("0123456789".toByteArray()))
        val wrapper = ObservedRequestBody(delegate, Io.provider, tapLimit = 3)
        val replayable = wrapper.toReplayable(Io.provider)
        assertTrue(replayable is ObservedRequestBody)

        val sink = Io.provider.buffer()
        replayable.writeTo(sink)

        assertContentEquals("0123456789".toByteArray(), sink.snapshot(), "full body must reach the sink")
        assertContentEquals("012".toByteArray(), replayable.snapshot(), "tap cap must survive the rewrite")
        assertContentEquals("012".toByteArray(), wrapper.snapshot(), "original wrapper must share capture")
        assertEquals(10L, wrapper.totalBytesWritten)
    }

    @Test
    fun `default wrapper mirrors the entire body unbounded`() {
        val payload = "x".repeat(20_000).toByteArray()
        val wrapper = ObservedRequestBody(RequestBody.create(payload))
        val sink = Io.provider.buffer()
        wrapper.writeTo(sink)
        assertContentEquals(payload, sink.snapshot())
        assertContentEquals(payload, wrapper.snapshot(), "default path mirrors the whole body")
    }

    @Test
    fun `snapshot captures bytes written before a delegate failure`() {
        val delegate =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.write("partial".toByteArray())
                    throw IOException("boom")
                }
            }
        val wrapper = ObservedRequestBody(delegate)
        val sink = Io.provider.buffer()
        assertFailsWith<IOException> { wrapper.writeTo(sink) }
        assertContentEquals("partial".toByteArray(), wrapper.snapshot())
    }

    @Test
    fun `concurrent writeTo and snapshot reads across threads are race-free`() {
        val chunkCount = 400
        val chunkText = "0123456789abcdef"
        val chunkBytes = chunkText.toByteArray()
        val fullExpected = ByteArray(chunkCount * chunkBytes.size)
        for (i in 0 until chunkCount) {
            System.arraycopy(chunkBytes, 0, fullExpected, i * chunkBytes.size, chunkBytes.size)
        }
        val tapLimit = 512L
        val delegate =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    val out = sink.outputStream()
                    for (i in 0 until chunkCount) {
                        when (i % 5) {
                            0 -> sink.write(chunkBytes)
                            1 -> sink.writeUtf8(chunkText)
                            2 -> sink.writeUtf8("XX${chunkText}YY", 2, 2 + chunkText.length)
                            3 -> sink.writeString(chunkText, Charsets.ISO_8859_1)
                            else -> out.write(chunkBytes, 0, chunkBytes.size)
                        }
                    }
                    out.flush()
                }
            }
        val wrapper = ObservedRequestBody(delegate, Io.provider, tapLimit = tapLimit)
        val stopReaders = java.util.concurrent.atomic.AtomicBoolean(false)
        val failure = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val readerCount = 4
        val pool = java.util.concurrent.Executors.newFixedThreadPool(readerCount)
        try {
            val readers =
                (0 until readerCount).map {
                    pool.submit {
                        try {
                            while (!stopReaders.get()) {
                                val (preview, total) = wrapper.snapshotWithTotal(tapLimit.toInt())
                                assertTrue(
                                    preview.size <= tapLimit.toInt(),
                                    "preview size ${preview.size} exceeded cap $tapLimit",
                                )
                                assertTrue(
                                    total >= preview.size.toLong(),
                                    "totalBytesWritten ($total) must never be less than preview size (${preview.size})",
                                )
                                for (idx in preview.indices) {
                                    assertEquals(
                                        fullExpected[idx],
                                        preview[idx],
                                        "byte mismatch at index $idx during concurrent write",
                                    )
                                }
                                val direct = wrapper.snapshot()
                                assertTrue(direct.size <= tapLimit.toInt())
                                val totalDirect = wrapper.totalBytesWritten
                                assertTrue(totalDirect >= 0L)
                            }
                        } catch (t: Throwable) {
                            failure.compareAndSet(null, t)
                        }
                    }
                }

            repeat(5) {
                val primary = Io.provider.buffer()
                wrapper.writeTo(primary)
                assertContentEquals(fullExpected, primary.snapshot())
                assertEquals(fullExpected.size.toLong(), wrapper.totalBytesWritten)
                assertContentEquals(fullExpected.copyOf(tapLimit.toInt()), wrapper.snapshot())
            }

            stopReaders.set(true)
            readers.forEach { it.get(10, java.util.concurrent.TimeUnit.SECONDS) }
            assertNull(failure.get(), "concurrent readers observed an error: ${failure.get()}")
        } finally {
            stopReaders.set(true)
            pool.shutdownNow()
        }
    }

    @Test
    fun `writeString with explicit charset captures encoded bytes and forwards them to sink`() {
        val latinText = "café-naïve"
        val utf16Text = "π≈3.14"
        val delegate =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.writeString(latinText, Charsets.ISO_8859_1)
                    sink.writeString(utf16Text, Charsets.UTF_16BE)
                }
            }
        val expected = latinText.toByteArray(Charsets.ISO_8859_1) + utf16Text.toByteArray(Charsets.UTF_16BE)
        val wrapper = ObservedRequestBody(delegate)
        val primary = Io.provider.buffer()

        wrapper.writeTo(primary)

        assertContentEquals(expected, primary.snapshot())
        assertContentEquals(expected, wrapper.snapshot())
        assertEquals(expected.size.toLong(), wrapper.totalBytesWritten)

        // Bounded tap truncates preview cleanly while preserving exact wire bytes and total count.
        val bounded = ObservedRequestBody(delegate, Io.provider, tapLimit = 5L)
        val boundedPrimary = Io.provider.buffer()
        bounded.writeTo(boundedPrimary)
        assertContentEquals(expected, boundedPrimary.snapshot())
        assertContentEquals(expected.copyOf(5), bounded.snapshot())
        assertEquals(expected.size.toLong(), bounded.totalBytesWritten)
    }

    @Test
    fun `writeUtf8 substring writeAll and outputStream single-byte mirror and respect tapLimit`() {
        val streamPayload = ByteArray(20_000) { (it % 251).toByte() }
        val delegate =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.writeUtf8("xxhello-worldyy", 2, 13)
                    val out = sink.outputStream()
                    out.write('!'.code)
                    out.write('?'.code)
                    out.flush()
                    val written = sink.writeAll(OkioIoProvider.source(streamPayload))
                    assertEquals(streamPayload.size.toLong(), written)
                    assertSame(sink, sink.emit())
                }
            }
        val expected = "hello-world!?".toByteArray() + streamPayload
        val wrapper = ObservedRequestBody(delegate, Io.provider, tapLimit = 12L)
        val primary = Io.provider.buffer()

        wrapper.writeTo(primary)

        assertContentEquals(expected, primary.snapshot())
        assertContentEquals("hello-world!".toByteArray(), wrapper.snapshot())
        assertEquals(expected.size.toLong(), wrapper.totalBytesWritten)
    }

    @Test
    fun `zero tapLimit captures nothing while forwarding full payload and negative tapLimit rejects`() {
        assertFailsWith<IllegalArgumentException> {
            ObservedRequestBody(RequestBody.create("x".toByteArray()), Io.provider, tapLimit = -1L)
        }
        val delegate =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.write("ab".toByteArray())
                    sink.write("01cd23".toByteArray(), 2, 2)
                    sink.writeUtf8("ef")
                    sink.writeUtf8("01gh23", 2, 4)
                    sink.writeString("ij", Charsets.ISO_8859_1)
                    val buf = Io.provider.buffer().apply { writeUtf8("kl") }
                    sink.write(buf, 2L)
                    sink.writeAll(OkioIoProvider.source("mn".toByteArray()))
                    val out = sink.outputStream()
                    out.write('o'.code)
                    out.write("01p23".toByteArray(), 2, 1)
                    out.flush()
                }
            }
        val wrapper = ObservedRequestBody(delegate, Io.provider, tapLimit = 0L)
        val primary = Io.provider.buffer()

        wrapper.writeTo(primary)

        assertContentEquals("abcdefghijklmnop".toByteArray(), primary.snapshot())
        assertContentEquals(ByteArray(0), wrapper.snapshot())
        assertEquals(16L, wrapper.totalBytesWritten)
    }

    @Test
    fun `partial writes OOB ranges and direct buffer access behave safely`() {
        val delegate =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    assertFailsWith<UnsupportedOperationException> { sink.buffer }
                    val buf = Io.provider.buffer().apply { writeUtf8("012345") }
                    assertFailsWith<IllegalArgumentException> { sink.write(buf, -1L) }
                    assertFailsWith<IOException> { sink.write(buf, 7L) }
                    sink.write(buf, 0L)
                    sink.write(buf, 3L)
                    assertEquals(3L, buf.size)
                    assertFailsWith<IndexOutOfBoundsException> { sink.write("abcd".toByteArray(), -1, 1) }
                    assertFailsWith<IndexOutOfBoundsException> { sink.write("abcd".toByteArray(), 3, 2) }
                    sink.write("abcd".toByteArray(), 1, 2)
                    val out = sink.outputStream()
                    assertFailsWith<IndexOutOfBoundsException> { out.write("xyz".toByteArray(), 2, 2) }
                    out.write("xyz".toByteArray(), 1, 1)
                    out.write('!'.code)
                }
            }
        val wrapper = ObservedRequestBody(delegate, Io.provider, tapLimit = 5L)
        val primary = Io.provider.buffer()

        wrapper.writeTo(primary)

        assertContentEquals("012bcy!".toByteArray(), primary.snapshot())
        assertContentEquals("012bc".toByteArray(), wrapper.snapshot())
        assertEquals(7L, wrapper.totalBytesWritten)
    }
}
