/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseBodyTest {
    private val sampleRequest = Request.get("https://api.example/resource")

    @Test
    fun `ResponseBody EMPTY is zero-length, replayable, gives a fresh source each call, and close is a no-op`() {
        val empty = ResponseBody.EMPTY
        assertNull(empty.mediaType())
        assertEquals(0L, empty.contentLength())
        assertTrue(empty.isReplayable())

        val s1 = empty.source()
        val s2 = empty.source()
        assertNotSame(s1, s2, "replayable EMPTY body must return a fresh source on every call")
        assertTrue(s1.isExhausted())
        assertTrue(s2.isExhausted())

        empty.close()
        empty.close()
        assertEquals("", empty.string())
        assertContentEquals(ByteArray(0), empty.bytes())
        assertTrue(empty.source().isExhausted())
    }

    @Test
    fun `streamed ResponseBody is not replayable and returns the exact same source every time`() {
        val body = ResponseBody.create(Io.provider.source("abcdef".toByteArray()), MediaType.TEXT_PLAIN, 6L)
        assertFalse(body.isReplayable(), "streamed body must report isReplayable() == false")

        val s1 = body.source()
        val s2 = body.source()
        assertSame(s1, s2, "non-replayable body must return the same BufferedSource on every call")
        assertEquals("ab", s1.readUtf8(2))
        assertEquals("cdef", s2.readUtf8())
        assertTrue(body.source().isExhausted())
        body.close()
    }

    @Test
    fun `buffered response body is replayable and gives a fresh source from byte 0 on every call`() {
        val orig = CloseCountingResponseBody.ofText("hello-world", MediaType.TEXT_PLAIN)
        val resp =
            Response.builder()
                .request(sampleRequest)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(orig)
                .build()

        val buffered = resp.buffer(64L)
        val body = buffered.body
        assertTrue(body.isReplayable(), "buffered body must report isReplayable() == true")

        val s1 = body.source()
        val s2 = body.source()
        assertNotSame(s1, s2, "replayable body must return a fresh source on every call")
        assertEquals("hello", s1.readUtf8(5))
        assertEquals("hello-world", s2.readUtf8())
        assertEquals("-world", s1.readUtf8())
        assertEquals("hello-world", body.string())
        assertContentEquals("hello-world".toByteArray(), body.bytes())
    }

    @Test
    fun `peeked response body is not replayable and returns the same source every time`() {
        val orig = CloseCountingResponseBody.ofText("peek-stream", MediaType.TEXT_PLAIN)
        val resp =
            Response.builder()
                .request(sampleRequest)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(orig)
                .build()

        val peeked = resp.peek(4L)
        peeked.response.use { r ->
            assertFalse(r.body.isReplayable(), "peeked body wraps a live tail and is not replayable")
            val s1 = r.body.source()
            val s2 = r.body.source()
            assertSame(s1, s2)
            assertEquals("peek", s1.readUtf8(4))
            assertEquals("-stream", s2.readUtf8())
        }
    }

    @Test
    fun `create returns a body whose source emits the supplied bytes`() {
        val payload = "hello".toByteArray()
        val source = Io.provider.source(payload)
        val type = MediaType.parse("text/plain")
        val body = ResponseBody.create(source, type, payload.size.toLong())

        assertSame(type, body.mediaType())
        assertEquals(payload.size.toLong(), body.contentLength())
        val read = body.source().readByteArray()
        assertContentEquals(payload, read)
    }

    @Test
    fun `create with default arguments produces unknown media type and content length`() {
        val source = Io.provider.source("x".toByteArray())
        val body = ResponseBody.create(source)
        assertNull(body.mediaType())
        assertEquals(-1L, body.contentLength())
    }

    @Test
    fun `create body close closes the underlying source`() {
        val source = Io.provider.source("data".toByteArray())
        val body = ResponseBody.create(source)
        body.source().readByteArray()
        body.close()
        body.close()
    }

    @Test
    fun `create body source returns the same instance on every call`() {
        val source = Io.provider.source("x".toByteArray())
        val body = ResponseBody.create(source)
        assertSame(source, body.source())
        assertSame(source, body.source())
    }

    @Test
    fun `abstract close contract is honored by subclass`() {
        val closed = AtomicInteger(0)
        val body =
            object : ResponseBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource = throw UnsupportedOperationException()

                override fun close() {
                    closed.incrementAndGet()
                }
            }
        body.close()
        body.close()
        assertEquals(2, closed.get())
    }

    @Test
    fun `body whose source is not invoked can still be closed`() {
        val source = Io.provider.source("data".toByteArray())
        val body = ResponseBody.create(source)
        body.close()
        assertTrue(true)
    }

    @Test
    fun `string() reads entire body as UTF-8 by default`() {
        val payload = "Hello, World!"
        val source = Io.provider.source(payload.toByteArray(Charsets.UTF_8))
        val body = ResponseBody.create(source)
        assertEquals(payload, body.string())
    }

    @Test
    fun `string() accepts an explicit charset`() {
        val payload = "café"
        val bytes = payload.toByteArray(Charsets.ISO_8859_1)
        val source = Io.provider.source(bytes)
        val body = ResponseBody.create(source)
        assertEquals(payload, body.string(Charsets.ISO_8859_1))
    }

    @Test
    fun `bytes() reads all raw bytes from body`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5)
        val source = Io.provider.source(payload)
        val body = ResponseBody.create(source)
        assertContentEquals(payload, body.bytes())
    }

    @Test
    fun `string() on empty body returns empty string`() {
        val source = Io.provider.source(ByteArray(0))
        val body = ResponseBody.create(source)
        assertEquals("", body.string())
    }

    @Test
    fun `bytes() on empty body returns empty array`() {
        val source = Io.provider.source(ByteArray(0))
        val body = ResponseBody.create(source)
        assertContentEquals(ByteArray(0), body.bytes())
    }

    @Test
    fun `no-arg string() decodes using the charset declared in the media type`() {
        val bytes = byteArrayOf(0xE9.toByte())
        val mediaType = MediaType.parse("text/plain; charset=ISO-8859-1")
        val source = Io.provider.source(bytes)
        val body = ResponseBody.create(source, mediaType, bytes.size.toLong())
        assertEquals("é", body.string())
    }

    @Test
    fun `explicit charset argument overrides the media type charset`() {
        val bytes = "é".toByteArray(Charsets.UTF_8)
        val mediaType = MediaType.parse("text/plain; charset=ISO-8859-1")
        val source = Io.provider.source(bytes)
        val body = ResponseBody.create(source, mediaType, bytes.size.toLong())
        assertEquals("é", body.string(Charsets.UTF_8))
    }
}
