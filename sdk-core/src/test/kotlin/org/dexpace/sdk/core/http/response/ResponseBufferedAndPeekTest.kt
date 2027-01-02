/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.http.common.BodyTooLargeException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import java.io.IOException
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseBufferedAndPeekTest {
    private val sampleRequest = Request.builder().method(Method.GET).url(URL("https://api.example/v1")).build()

    private fun responseWith(body: ResponseBody): Response =
        Response.builder()
            .request(sampleRequest)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()

    @Test
    fun `buffer handles lengths below, at, and above maxBytes for known and unknown lengths`() {
        val cap = 5L
        for (unknownLength in listOf(false, true)) {
            val declared: (ByteArray) -> Long = { bytes -> if (unknownLength) -1L else bytes.size.toLong() }

            // maxBytes - 1
            val belowBytes = "abcd".toByteArray()
            val belowBody = CloseCountingResponseBody(belowBytes, MediaType.TEXT_PLAIN, declared(belowBytes))
            val belowResp = responseWith(belowBody).buffer(cap)
            assertEquals(1, belowBody.closeCount, "original closed once for len=${belowBytes.size}")
            assertTrue(belowResp.body.isReplayable())
            assertEquals(4L, belowResp.body.contentLength())
            assertEquals("abcd", belowResp.body.string())
            assertEquals("abcd", belowResp.body.string(), "buffered body must be replayable")

            // maxBytes
            val atBytes = "abcde".toByteArray()
            val atBody = CloseCountingResponseBody(atBytes, MediaType.TEXT_PLAIN, declared(atBytes))
            val atResp = responseWith(atBody).buffer(cap)
            assertEquals(1, atBody.closeCount, "original closed once for len=${atBytes.size}")
            assertEquals(5L, atResp.body.contentLength())
            assertEquals("abcde", atResp.body.string())

            // maxBytes + 1 -> BodyTooLargeException (non-retryable), original closed once
            val overBytes = "abcdef".toByteArray()
            val overBody = CloseCountingResponseBody(overBytes, MediaType.TEXT_PLAIN, declared(overBytes))
            val tooLarge = assertFailsWith<BodyTooLargeException> { responseWith(overBody).buffer(cap) }
            assertFalse(tooLarge.isRetryable)
            assertEquals(1, overBody.closeCount, "original closed once on overflow")
        }
    }

    @Test
    fun `buffer and peek reject invalid maxBytes before reading and handle maxBytes 0 and EMPTY bodies`() {
        val reads = AtomicInteger(0)
        val countingBody =
            object : ResponseBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = 4L

                override fun source(): BufferedSource {
                    reads.incrementAndGet()
                    return Io.provider.source("data".toByteArray())
                }

                override fun close() {}
            }
        val resp = responseWith(countingBody)
        val overMax = (Int.MAX_VALUE - 7).toLong()

        assertFailsWith<IllegalArgumentException> { resp.buffer(-1L) }
        assertFailsWith<IllegalArgumentException> { resp.buffer(overMax) }
        assertFailsWith<IllegalArgumentException> { resp.peek(-1L) }
        assertFailsWith<IllegalArgumentException> { resp.peek(overMax) }
        assertEquals(0, reads.get(), "invalid maxBytes must fail before touching the body")

        // EMPTY body
        val emptyResp = responseWith(ResponseBody.EMPTY)
        assertSame(emptyResp, emptyResp.buffer(16L))
        val emptyPeek = emptyResp.peek(16L)
        assertSame(emptyResp, emptyPeek.response)
        assertEquals(0, emptyPeek.preview().size)
        assertSame(ResponseBody.EMPTY, emptyPeek.response.body)

        // Zero-length streamed body with maxBytes = 0
        val emptyBody = CloseCountingResponseBody(ByteArray(0))
        val emptyBuffered = responseWith(emptyBody).buffer(0L)
        assertEquals(1, emptyBody.closeCount)
        assertEquals(0L, emptyBuffered.body.contentLength())
        assertEquals("", emptyBuffered.body.string())

        // Non-empty body with maxBytes = 0 -> buffered fails with BodyTooLargeException, peek returns empty preview + full tail
        val nonEmptyForBuf = CloseCountingResponseBody.ofText("x")
        val ex = assertFailsWith<BodyTooLargeException> { responseWith(nonEmptyForBuf).buffer(0L) }
        assertFalse(ex.isRetryable)
        assertEquals(1, nonEmptyForBuf.closeCount)

        val nonEmptyForPeek = CloseCountingResponseBody.ofText("hello")
        val zeroPeek = responseWith(nonEmptyForPeek).peek(0L)
        assertEquals(0, zeroPeek.preview().size)
        assertEquals(0, nonEmptyForPeek.closeCount)
        zeroPeek.response.use { r ->
            assertEquals("hello", r.body.string())
        }
        assertEquals(1, nonEmptyForPeek.closeCount)
    }

    @Test
    fun `peek replays prefix then tail, reports original length, copies preview, and gives one source`() {
        val full = "0123456789abcdef"
        val orig = CloseCountingResponseBody.ofText(full, MediaType.APPLICATION_JSON, declaredLength = 16L)
        val peeked = responseWith(orig).peek(6L)

        // preview() returns a defensive copy
        val p1 = peeked.preview()
        assertContentEquals("012345".toByteArray(), p1)
        p1[0] = 'X'.code.toByte()
        assertContentEquals("012345".toByteArray(), peeked.preview())

        // Content length reports original's declared length (BODY-29)
        assertEquals(16L, peeked.response.body.contentLength())
        assertEquals(MediaType.APPLICATION_JSON, peeked.response.body.mediaType())
        assertFalse(peeked.response.body.isReplayable())
        assertEquals(0, orig.closeCount)

        // Full read matches original bytes
        peeked.response.use { r ->
            val body = r.body
            // Every source() call returns the same source, as on any body, so nothing is read twice (BODY-24).
            assertEquals(full.take(2), body.source().readUtf8(2))
            assertEquals(full.drop(2), body.source().readUtf8())
            assertTrue(body.source().isExhausted())
        }
        assertEquals(1, orig.closeCount)
        // Idempotent close
        peeked.response.close()
        assertEquals(1, orig.closeCount)
    }

    @Test
    fun `peek handles empty, shorter, exact, and longer bodies and ignores huge declared Content-Length`() {
        val cap = 5L
        for (unknownLength in listOf(false, true)) {
            val declared: (ByteArray) -> Long = { bytes -> if (unknownLength) -1L else bytes.size.toLong() }
            for (text in listOf("", "abcd", "abcde", "abcdef")) {
                val bytes = text.toByteArray()
                val body = CloseCountingResponseBody(bytes, MediaType.TEXT_PLAIN, declared(bytes))
                val peeked = responseWith(body).peek(cap)
                assertEquals(text.take(cap.toInt()), String(peeked.preview()))
                assertEquals(declared(bytes), peeked.response.body.contentLength())
                assertEquals(0, body.closeCount)
                peeked.response.use { r ->
                    assertEquals(text, r.body.string())
                }
                assertEquals(1, body.closeCount)
            }
        }

        // Declared Content-Length far exceeding maxBytes must not pre-allocate or reject short stream
        val hugeDeclaredForBuf = CloseCountingResponseBody.ofText("abc", declaredLength = 1_000_000_000L)
        val buffered = responseWith(hugeDeclaredForBuf).buffer(10L)
        assertEquals(1, hugeDeclaredForBuf.closeCount)
        assertEquals(3L, buffered.body.contentLength())
        assertEquals("abc", buffered.body.string())

        val hugeDeclaredForPeek = CloseCountingResponseBody.ofText("abc", declaredLength = 1_000_000_000L)
        val peeked = responseWith(hugeDeclaredForPeek).peek(10L)
        assertEquals("abc", String(peeked.preview()))
        assertEquals(1_000_000_000L, peeked.response.body.contentLength())
        peeked.response.use { r -> assertEquals("abc", r.body.string()) }
        assertEquals(1, hugeDeclaredForPeek.closeCount)
    }

    @Test
    fun `source error during buffer or peek closes the original body once and propagates`() {
        val closeCountBuf = AtomicInteger(0)
        val failingBufBody = failingBody(closeCountBuf)
        val err1 = assertFailsWith<IOException> { responseWith(failingBufBody).buffer(16L) }
        assertEquals("boom", err1.message)
        assertEquals(1, closeCountBuf.get())

        val closeCountPeek = AtomicInteger(0)
        val failingPeekBody = failingBody(closeCountPeek)
        val err2 = assertFailsWith<IOException> { responseWith(failingPeekBody).peek(16L) }
        assertEquals("boom", err2.message)
        assertEquals(1, closeCountPeek.get())
    }

    private fun failingBody(closes: AtomicInteger): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource =
                Io.provider.bufferedSource(
                    object : Source {
                        override fun read(
                            sink: Buffer,
                            byteCount: Long,
                        ): Long = throw IOException("boom")

                        override fun close() {}
                    },
                )

            override fun close() {
                closes.incrementAndGet()
            }
        }

    @Test
    fun `peek transfers abortHandle, rejects reads after close, and buffered or failed peek clears abortHandle`() {
        val handle1 =
            org.dexpace.sdk.core.client.Call(
                id = 1L,
                options = org.dexpace.sdk.core.http.request.RequestOptions.EMPTY,
                clock = org.dexpace.sdk.core.config.Clock.SYSTEM,
            )
        val orig1 = CloseCountingResponseBody.ofText("hello-world")
        val resp1 = responseWith(orig1)
        resp1.abortHandle = handle1

        val peeked = resp1.peek(5L)
        assertEquals(null, resp1.abortHandle, "peek() must transfer abortHandle off original response")
        assertEquals(handle1, peeked.response.abortHandle, "peeked.response must hold transferred abortHandle")
        val src = peeked.response.body.source()
        peeked.response.close()
        assertEquals(null, peeked.response.abortHandle, "closing peeked.response must clear abortHandle")
        assertFailsWith<IOException> { src.readUtf8(1L) }

        val handle2 =
            org.dexpace.sdk.core.client.Call(
                id = 2L,
                options = org.dexpace.sdk.core.http.request.RequestOptions.EMPTY,
                clock = org.dexpace.sdk.core.config.Clock.SYSTEM,
            )
        val orig2 = CloseCountingResponseBody.ofText("buffered-ok")
        val resp2 = responseWith(orig2)
        resp2.abortHandle = handle2
        val buffered = resp2.buffer(32L)
        assertEquals(null, resp2.abortHandle, "buffered() must close original response and clear abortHandle")
        assertEquals(null, buffered.abortHandle, "buffered copy must not hold the call's abortHandle")
        assertEquals("buffered-ok", buffered.body.string())

        val handle3 =
            org.dexpace.sdk.core.client.Call(
                id = 3L,
                options = org.dexpace.sdk.core.http.request.RequestOptions.EMPTY,
                clock = org.dexpace.sdk.core.config.Clock.SYSTEM,
            )
        val failCloses = AtomicInteger(0)
        val resp3 = responseWith(failingBody(failCloses))
        resp3.abortHandle = handle3
        assertFailsWith<IOException> { resp3.peek(16L) }
        assertEquals(1, failCloses.get())
        assertEquals(null, resp3.abortHandle, "failed peek() must close original response and clear abortHandle")
    }
}
