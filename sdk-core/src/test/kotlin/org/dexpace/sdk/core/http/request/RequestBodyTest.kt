/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.http.common.BodyTooLargeException
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.QueryParams
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerializationException
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.SocketTimeoutException
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RequestBodyTest {
    private fun drain(body: RequestBody): ByteArray {
        val buf = Io.provider.buffer()
        body.writeTo(buf)
        return buf.snapshot()
    }

    // ---------------------------------------------------------------------
    // Abstract RequestBody defaults and toReplayable(maxBytes)
    // ---------------------------------------------------------------------

    @Test
    fun `default isReplayable returns false and contentLength returns minus one`() {
        val body =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.write(byteArrayOf(1, 2))
                }
            }
        assertFalse(body.isReplayable())
        assertEquals(-1L, body.contentLength())
    }

    @Test
    fun `toReplayable returns self when already replayable and validates maxBytes`() {
        val replayable = RequestBody.create("x".toByteArray())
        assertSame(replayable, replayable.toReplayable(64L))
        assertSame(replayable, replayable.toReplayable(0L))

        val writeCalls = AtomicInteger(0)
        val oneShot =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    writeCalls.incrementAndGet()
                    sink.writeUtf8("data")
                }
            }
        assertFailsWith<IllegalArgumentException> { oneShot.toReplayable(-1L) }
        assertFailsWith<IllegalArgumentException> { oneShot.toReplayable(Buffer.MAX_BYTE_ARRAY_SIZE.toLong() + 1L) }
        assertEquals(0, writeCalls.get(), "invalid maxBytes must fail before calling writeTo")
    }

    @Test
    fun `toReplayable drains writeTo into a replayable byte-array copy when within cap`() {
        val payload = "abcde".toByteArray()
        val type = MediaType.TEXT_PLAIN
        val source =
            object : RequestBody() {
                override fun mediaType(): MediaType = type

                override fun writeTo(sink: BufferedSink) {
                    sink.write(payload)
                }
            }

        // Exact cap fit succeeds.
        val replayable = source.toReplayable(5L)
        assertNotSame(source, replayable)
        assertTrue(replayable.isReplayable())
        assertSame(type, replayable.mediaType())
        assertEquals(5L, replayable.contentLength())
        assertContentEquals(payload, drain(replayable))
        assertContentEquals(payload, drain(replayable))

        // Zero-byte body fits maxBytes = 0.
        val emptyOneShot = RequestBody.create(ByteArrayInputStream(ByteArray(0)))
        val emptyReplayable = emptyOneShot.toReplayable(0L)
        assertTrue(emptyReplayable.isReplayable())
        assertEquals(0L, emptyReplayable.contentLength())
        assertContentEquals(ByteArray(0), drain(emptyReplayable))
    }

    @Test
    fun `toReplayable fails immediately before writeTo when contentLength exceeds maxBytes`() {
        val writeCalls = AtomicInteger(0)
        val body =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = 100L

                override fun writeTo(sink: BufferedSink) {
                    writeCalls.incrementAndGet()
                    sink.write(ByteArray(100))
                }
            }

        val ex = assertFailsWith<BodyTooLargeException> { body.toReplayable(99L) }
        assertFalse(ex.isRetryable, "BodyTooLargeException must be non-retryable")
        assertEquals(0, writeCalls.get(), "pre-check must fail before invoking writeTo")
    }

    @Test
    fun `toReplayable fails mid-stream as soon as maxBytes is exceeded without pulling the whole stream`() {
        // 1) Unknown-length InputStream counting bytes pulled out of a 1 MiB source.
        val totalStreamBytes = 1024 * 1024L
        val pulledFromInput = AtomicLong(0L)
        val largeStream =
            object : InputStream() {
                override fun read(): Int {
                    if (pulledFromInput.get() >= totalStreamBytes) return -1
                    pulledFromInput.incrementAndGet()
                    return 'a'.code
                }

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    val remaining = totalStreamBytes - pulledFromInput.get()
                    if (remaining <= 0L) return -1
                    val toRead = minOf(len.toLong(), remaining).toInt()
                    b.fill('a'.code.toByte(), off, off + toRead)
                    pulledFromInput.addAndGet(toRead.toLong())
                    return toRead
                }
            }
        val streamBody = RequestBody.create(largeStream)
        val streamEx = assertFailsWith<BodyTooLargeException> { streamBody.toReplayable(100L) }
        assertFalse(streamEx.isRetryable)
        assertTrue(
            pulledFromInput.get() <= 8192L,
            "toReplayable must stop pulling as soon as maxBytes is passed; pulled ${pulledFromInput.get()} bytes",
        )

        // 2) Chunked RequestBody writing 16-byte pieces: stops on the exact chunk crossing maxBytes.
        val chunksWritten = AtomicInteger(0)
        val chunkedBody =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    val piece = ByteArray(16) { 'b'.code.toByte() }
                    repeat(1000) {
                        chunksWritten.incrementAndGet()
                        sink.write(piece)
                    }
                }
            }
        val chunkEx = assertFailsWith<BodyTooLargeException> { chunkedBody.toReplayable(50L) }
        assertFalse(chunkEx.isRetryable)
        assertEquals(4, chunksWritten.get(), "must stop on 4th 16-byte chunk (64 > 50), not after buffering all 1000")

        // 3) Streaming via writeAll(Source) also stops promptly without draining the rest.
        val sourcePulled = AtomicLong(0L)
        val sourceBody =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    val src =
                        object : org.dexpace.sdk.core.io.Source {
                            override fun read(
                                sink: Buffer,
                                byteCount: Long,
                            ): Long {
                                val rem = totalStreamBytes - sourcePulled.get()
                                if (rem <= 0L) return -1L
                                val n = minOf(byteCount, rem)
                                sink.write(ByteArray(n.toInt()) { 'c'.code.toByte() })
                                sourcePulled.addAndGet(n)
                                return n
                            }

                            override fun close() = Unit
                        }
                    sink.writeAll(src)
                }
            }
        assertFailsWith<BodyTooLargeException> { sourceBody.toReplayable(50L) }
        assertTrue(
            sourcePulled.get() <= 51L,
            "writeAll must request at most remaining+1 bytes; pulled ${sourcePulled.get()}",
        )
    }

    // ---------------------------------------------------------------------
    // ByteArray factory
    // ---------------------------------------------------------------------

    @Test
    fun `byte array body returns content length, media type, and replays identically`() {
        val type = MediaType.parse("application/json")
        val body = RequestBody.create("hello".toByteArray(), type)
        assertEquals(5L, body.contentLength())
        assertSame(type, body.mediaType())
        assertTrue(body.isReplayable())
        repeat(3) {
            assertContentEquals("hello".toByteArray(), drain(body))
        }
        assertSame(body, body.toReplayable(5L))
        assertNull(RequestBody.create("ab".toByteArray()).mediaType())
    }

    // ---------------------------------------------------------------------
    // String factory & strict charset handling
    // ---------------------------------------------------------------------

    @Test
    fun `string factory encodes UTF-8 by default and honors MediaType charset strictly`() {
        val defaultUtf8 = RequestBody.create("héllo")
        assertEquals(6L, defaultUtf8.contentLength())
        assertContentEquals("héllo".toByteArray(Charsets.UTF_8), drain(defaultUtf8))

        val noCharsetParam = RequestBody.create("héllo", MediaType.TEXT_PLAIN)
        assertContentEquals("héllo".toByteArray(Charsets.UTF_8), drain(noCharsetParam))

        val latin1Type = MediaType.parse("text/plain; charset=ISO-8859-1")
        val latin1Body = RequestBody.create("héllo", latin1Type)
        assertEquals(5L, latin1Body.contentLength(), "ISO-8859-1 encodes é as single byte 0xE9")
        assertContentEquals(
            byteArrayOf(0x68, 0xE9.toByte(), 0x6C, 0x6C, 0x6F),
            drain(latin1Body),
        )
        assertSame(latin1Type, latin1Body.mediaType())
    }

    @Test
    fun `string factory rejects unencodable characters and unknown charsets instead of falling back`() {
        val latin1Type = MediaType.parse("text/plain; charset=ISO-8859-1")
        assertFailsWith<IllegalArgumentException> {
            RequestBody.create("€", latin1Type)
        }

        // "latin-1" is not a valid JDK charset name (MediaType.charset returns null for it);
        // create(String, MediaType) must reject it rather than silently encoding UTF-8.
        val unknownLatin1 = MediaType.parse("text/plain; charset=latin-1")
        assertNull(unknownLatin1.charset)
        assertFailsWith<IllegalArgumentException> {
            RequestBody.create("hi", unknownLatin1)
        }

        val unknownCustom = MediaType.parse("text/plain; charset=x-does-not-exist")
        assertFailsWith<IllegalArgumentException> {
            RequestBody.create("hi", unknownCustom)
        }
    }

    // ---------------------------------------------------------------------
    // InputStream factory (always one-shot, caller owns stream)
    // ---------------------------------------------------------------------

    @Test
    fun `BufferedInputStream with 20 MB declared length stays one-shot and does not grow its buffer`() {
        val twentyMb = 20_000_000L
        val markCalled = AtomicBoolean(false)
        val raw =
            object : InputStream() {
                private var remaining = twentyMb

                override fun read(): Int {
                    if (remaining <= 0L) return -1
                    remaining--
                    return 'z'.code
                }

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int {
                    if (remaining <= 0L) return -1
                    val n = minOf(len.toLong(), remaining).toInt()
                    b.fill('z'.code.toByte(), off, off + n)
                    remaining -= n
                    return n
                }
            }
        val trackedBuffered =
            object : BufferedInputStream(raw, 8192) {
                override fun mark(readlimit: Int) {
                    markCalled.set(true)
                    super.mark(readlimit)
                }

                fun bufferCapacity(): Int = buf.size
            }
        val body = RequestBody.create(trackedBuffered, twentyMb)
        assertFalse(body.isReplayable(), "InputStream body must always be one-shot, even for BufferedInputStream")
        assertFalse(markCalled.get(), "InputStream factory must never call mark()")
        assertEquals(twentyMb, body.contentLength())

        val countingSink =
            object : org.dexpace.sdk.core.io.Sink {
                var total = 0L

                override fun write(
                    source: Buffer,
                    byteCount: Long,
                ) {
                    source.skip(byteCount)
                    total += byteCount
                }

                override fun flush() = Unit

                override fun close() = Unit
            }
        Io.provider.bufferedSink(countingSink).use { sink ->
            body.writeTo(sink)
            sink.flush()
        }
        assertEquals(twentyMb, countingSink.total)
        assertFalse(markCalled.get(), "writeTo must never call mark()")
        assertTrue(
            trackedBuffered.bufferCapacity() <= 16_384,
            "BufferedInputStream internal buffer must stay small; grew to ${trackedBuffered.bufferCapacity()}",
        )
    }

    @Test
    fun `input stream body is always one-shot, supports unknown length, and never closes caller stream`() {
        for (knownLength in listOf(true, false)) {
            val closed = AtomicBoolean(false)
            val tracked =
                object : ByteArrayInputStream("stream-data".toByteArray()) {
                    override fun close() {
                        closed.set(true)
                        super.close()
                    }
                }
            val body =
                if (knownLength) {
                    RequestBody.create(tracked, 11L, MediaType.TEXT_PLAIN)
                } else {
                    RequestBody.create(tracked, mediaType = MediaType.TEXT_PLAIN)
                }
            assertFalse(body.isReplayable(), "ByteArrayInputStream must still be one-shot")
            assertEquals(if (knownLength) 11L else -1L, body.contentLength())
            assertEquals(MediaType.TEXT_PLAIN, body.mediaType())

            assertContentEquals("stream-data".toByteArray(), drain(body))
            assertFalse(closed.get(), "SDK must never close caller-owned InputStream (knownLength=$knownLength)")
            assertFailsWith<IllegalStateException> { drain(body) }
            assertFailsWith<IllegalStateException> { body.toReplayable(64L) }
        }

        assertFailsWith<IllegalArgumentException> {
            RequestBody.create(ByteArrayInputStream(ByteArray(0)), -2L)
        }
    }

    @Test
    fun `input stream body rejects zero-byte reads and truncated fixed-length streams`() {
        val pathological =
            object : InputStream() {
                override fun read(): Int = 0

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = 0
            }
        assertFailsWith<EOFException> {
            RequestBody.create(pathological, 16L).writeTo(Io.provider.buffer())
        }
        assertFailsWith<IOException> {
            RequestBody.create(pathological).writeTo(Io.provider.buffer())
        }
        assertFailsWith<EOFException> {
            RequestBody.create(ByteArrayInputStream("short".toByteArray()), 100L).writeTo(Io.provider.buffer())
        }
    }

    @Test
    fun `one-shot InputStream consumed flag is race-free under concurrent writeTo`() {
        val bytes = ByteArray(512) { it.toByte() }
        val body = RequestBody.create(ByteArrayInputStream(bytes), bytes.size.toLong())
        val gate = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val tasks =
                (1..2).map {
                    executor.submit<Throwable?> {
                        gate.await()
                        runCatching { body.writeTo(Io.provider.buffer()) }.exceptionOrNull()
                    }
                }
            gate.countDown()
            val results = tasks.map { it.get(5, TimeUnit.SECONDS) }
            assertEquals(1, results.count { it == null })
            assertEquals(1, results.count { it is IllegalStateException })
        } finally {
            executor.shutdownNow()
        }
    }

    // ---------------------------------------------------------------------
    // form(QueryParams)
    // ---------------------------------------------------------------------

    @Test
    fun `form encodes ordered repeatable QueryParams in UTF-8 per application x-www-form-urlencoded`() {
        val fields =
            QueryParams.builder()
                .add("a", "1")
                .add("b c", "d&e")
                .add("a", "é")
                .build()
        val body = RequestBody.form(fields)

        assertTrue(body.isReplayable())
        assertEquals(CommonMediaTypes.APPLICATION_FORM_URLENCODED, body.mediaType())
        val expected = "a=1&b+c=d%26e&a=%C3%A9".toByteArray(Charsets.UTF_8)
        assertEquals(expected.size.toLong(), body.contentLength())
        assertContentEquals(expected, drain(body))
        assertContentEquals(expected, drain(body))
    }

    // ---------------------------------------------------------------------
    // encoded(Serde, value, type, mediaType)
    // ---------------------------------------------------------------------

    @Test
    fun `encoded fails with mayHaveReachedServer false standalone and true when thrown by a hook after a timeout`() {
        val failingSerde =
            object : Serde {
                override val mediaType: MediaType = CommonMediaTypes.APPLICATION_JSON

                override fun <T : Any> encode(
                    value: T,
                    type: TypeRef<T>,
                    output: OutputStream,
                ): Unit = throw SerializationException("cannot encode $value")

                override fun <T : Any> decode(
                    input: InputStream,
                    type: TypeRef<T>,
                ): T = throw UnsupportedOperationException()
            }

        // Standalone: nothing was sent, so mayHaveReachedServer is false.
        val standalone =
            assertFailsWith<SerializationException> {
                RequestBody.encoded(failingSerde, "bad", TypeRef.of(String::class.java))
            }
        assertFalse(standalone.mayHaveReachedServer, "standalone RequestBody.encoded failure must say not reached")

        // Blocking & async: attempt 1 times out reading, Retry runs attempt 2, hook calls encoded() -> true!
        for (asyncMode in listOf(false, true)) {
            val attempts = AtomicInteger(0)
            val transport =
                FakeHttpTransport().enqueueFailure(
                    NetworkException("read timed out", SocketTimeoutException("read timed out"), isRetryable = true),
                )
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Retry.builder().maxRetries(1).baseDelay(Duration.ofMillis(1)).build())
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        if (attempts.incrementAndGet() == 2) {
                            req.newBuilder()
                                .body(RequestBody.encoded(failingSerde, "bad", TypeRef.of(String::class.java)))
                                .build()
                        } else {
                            req
                        }
                    }
                    .build()
            val req = Request.builder().url("https://api.example/pay").post(RequestBody.create("{}")).build()

            val thrown =
                if (!asyncMode) {
                    assertFailsWith<SerializationException> { pipeline.send(req) }
                } else {
                    val exec = Executors.newSingleThreadExecutor()
                    try {
                        val ee =
                            assertFailsWith<ExecutionException> {
                                pipeline.sendAsync(req, RequestOptions.EMPTY, exec).get(5, TimeUnit.SECONDS)
                            }
                        assertIs<SerializationException>(ee.cause)
                    } finally {
                        exec.shutdownNow()
                    }
                }
            assertTrue(
                thrown.mayHaveReachedServer,
                "SerializationException leaving a call after a timed-out attempt must report reached=true " +
                    "(async=$asyncMode)",
            )
        }
    }
}
