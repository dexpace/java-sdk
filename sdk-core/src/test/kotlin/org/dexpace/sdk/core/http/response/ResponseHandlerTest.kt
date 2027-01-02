/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseHandlerTest {
    private fun request(): Request =
        Request.builder()
            .url("https://api.example.test/p")
            .method(Method.GET)
            .build()

    private fun response(
        payload: String = "abc",
        status: Status = Status.OK,
        mediaType: MediaType? = null,
        body: ResponseBody? = stringBody(payload, mediaType),
    ): Response =
        Response.builder()
            .request(request())
            .protocol(Protocol.HTTP_1_1)
            .status(status)
            .reasonPhrase("OK")
            .addHeader("X-Trace", "t-1")
            .let { if (body != null) it.body(body) else it }
            .build()

    private fun stringBody(
        payload: String,
        mediaType: MediaType? = null,
    ): ResponseBody {
        val source = Io.provider.source(payload.toByteArray())
        return ResponseBody.create(source, mediaType, payload.length.toLong())
    }

    // A body that records resource closes (idempotently per ResponseBody.close() contract)
    // and source() accesses.
    private class CountingBody(payload: String) : ResponseBody() {
        val closeCount = AtomicInteger(0)
        val sourceCalls = AtomicInteger(0)
        private val closed = AtomicBoolean(false)
        private val source = Io.provider.source(payload.toByteArray())

        override fun mediaType(): MediaType? = null

        override fun contentLength(): Long = -1L

        override fun source(): BufferedSource {
            sourceCalls.incrementAndGet()
            return source
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                closeCount.incrementAndGet()
                source.close()
            }
        }
    }

    // ---- ResponseHandler.string() ----

    @Test
    fun `string handler reads the body as UTF-8`() {
        val handled = ResponseHandler.string().handle(response("hello world"))
        assertEquals("hello world", handled)
    }

    @Test
    fun `string handler closes the response after reading`() {
        val body = CountingBody("payload")
        val resp = response(body = body)
        ResponseHandler.string().handle(resp)
        assertEquals(1, body.closeCount.get())
    }

    @Test
    fun `string handler returns empty string for a bodyless response`() {
        val resp = response(body = null)
        assertEquals("", ResponseHandler.string().handle(resp))
    }

    @Test
    fun `string handler throws HttpException on 404 and 304 and closes response`() {
        for (status in listOf(Status.NOT_FOUND, Status.NOT_MODIFIED)) {
            val body = CountingBody("not-ok")
            val ex =
                assertFailsWith<org.dexpace.sdk.core.errors.HttpException> {
                    ResponseHandler.string().handle(response(status = status, body = body))
                }
            assertEquals(status, ex.status)
            assertEquals(1, body.closeCount.get())
        }
    }

    // ---- ResponseHandler.discarding() ----

    @Test
    fun `discarding handler drains and closes the body returning Unit`() {
        val body = CountingBody("ignored payload")
        val resp = response(body = body)
        val result: Unit = ResponseHandler.discarding().handle(resp)
        assertEquals(Unit, result)
        assertEquals(1, body.closeCount.get())
    }

    @Test
    fun `discarding handler tolerates a bodyless response`() {
        ResponseHandler.discarding().handle(response(body = null))
    }

    @Test
    fun `discarding handler throws HttpException on 404 and 304 and closes response`() {
        for (status in listOf(Status.NOT_FOUND, Status.NOT_MODIFIED)) {
            val body = CountingBody("error-body")
            val ex =
                assertFailsWith<org.dexpace.sdk.core.errors.HttpException> {
                    ResponseHandler.discarding().handle(response(status = status, body = body))
                }
            assertEquals(status, ex.status)
            assertEquals(1, body.closeCount.get())
        }
    }

    // ---- ResponseHandler.decoding() ----

    @Test
    fun `decoding handler decodes 2xx and throws HttpException on 404`() {
        val serde =
            object : org.dexpace.sdk.core.serde.Serde {
                override val mediaType = org.dexpace.sdk.core.http.common.CommonMediaTypes.TEXT_PLAIN

                override fun <T : Any> encode(
                    value: T,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                    output: java.io.OutputStream,
                ) = throw UnsupportedOperationException()

                @Suppress("UNCHECKED_CAST")
                override fun <T : Any> decode(
                    input: java.io.InputStream,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                ): T = input.readBytes().decodeToString() as T
            }
        val handler = ResponseHandler.decoding(serde, org.dexpace.sdk.core.serde.TypeRef.of(String::class.java))

        val okBody = CountingBody("decoded-text")
        assertEquals("decoded-text", handler.handle(response(body = okBody)))
        assertEquals(1, okBody.closeCount.get())

        val errBody = CountingBody("missing")
        val ex =
            assertFailsWith<org.dexpace.sdk.core.errors.NotFoundException> {
                handler.handle(response(status = Status.NOT_FOUND, body = errBody))
            }
        assertEquals("missing", ex.response.bodyString())
        assertEquals(1, errBody.closeCount.get())
    }

    // ---- ParsedResponse: raw access without parsing ----

    @Test
    fun `raw status headers and metadata are readable without invoking the handler`() {
        val calls = AtomicInteger(0)
        val handler =
            ResponseHandler<String> {
                calls.incrementAndGet()
                "v"
            }
        val parsed = ParsedResponse.of(response("body", status = Status.CREATED), handler)

        assertEquals(Status.CREATED, parsed.status)
        assertEquals(Protocol.HTTP_1_1, parsed.protocol)
        assertEquals("OK", parsed.reasonPhrase)
        assertEquals(listOf("t-1"), parsed.headers.values("X-Trace"))
        assertSame(parsed.raw.request, parsed.request)
        // The handler must not have run merely from reading headers/status.
        assertEquals(0, calls.get())
    }

    // ---- ParsedResponse: lazy + parse-once ----

    @Test
    fun `value is not parsed until first access`() {
        val calls = AtomicInteger(0)
        val handler =
            ResponseHandler<String> {
                calls.incrementAndGet()
                "parsed"
            }
        ParsedResponse.of(response(), handler)
        assertEquals(0, calls.get())
    }

    @Test
    fun `value parses exactly once across repeated access`() {
        val calls = AtomicInteger(0)
        val handler =
            ResponseHandler<String> {
                calls.incrementAndGet()
                "parsed"
            }
        val parsed = ParsedResponse.of(response(), handler)

        assertEquals("parsed", parsed.value())
        assertEquals("parsed", parsed.value())
        assertEquals("parsed", parsed.value())
        assertEquals(1, calls.get())
    }

    @Test
    fun `value memoizes a null result without re-parsing`() {
        val calls = AtomicInteger(0)
        val handler =
            ResponseHandler<String?> {
                calls.incrementAndGet()
                null
            }
        val parsed = ParsedResponse.of(response(), handler)

        assertNull(parsed.value())
        assertNull(parsed.value())
        assertEquals(1, calls.get())
    }

    @Test
    fun `parse-once consumes the underlying body exactly once`() {
        val body = CountingBody("once")
        val parsed = ParsedResponse.of(response(body = body), ResponseHandler.string())

        assertEquals("once", parsed.value())
        assertEquals("once", parsed.value())
        // The string handler closes the body when it parses; parse-once means one source read and one close.
        assertEquals(1, body.sourceCalls.get())
        assertEquals(1, body.closeCount.get())
    }

    // ---- ParsedResponse: error semantics ----

    @Test
    fun `a handler failure is cached and rethrown without re-parsing`() {
        val calls = AtomicInteger(0)
        val handler =
            ResponseHandler<String> {
                calls.incrementAndGet()
                throw IOException("boom")
            }
        val parsed = ParsedResponse.of(response(), handler)

        val first = assertFailsWith<org.dexpace.sdk.core.errors.TransportException> { parsed.value() }
        val second = assertFailsWith<org.dexpace.sdk.core.errors.TransportException> { parsed.value() }
        assertEquals("boom", first.message)
        assertSame(first, second)
        assertEquals(1, calls.get())
    }

    // ---- ParsedResponse: Closeable ----

    @Test
    fun `close forwards to the raw response body`() {
        val body = CountingBody("x")
        val parsed = ParsedResponse.of(response(body = body), ResponseHandler.discarding())
        parsed.close()
        assertEquals(1, body.closeCount.get())
    }

    @Test
    fun `parseWith extension builds a ParsedResponse bound to the handler`() {
        val parsed = response("ext").parseWith(ResponseHandler.string())
        assertEquals("ext", parsed.value())
    }

    // ---- ParsedResponse: concurrency ----

    @Test
    fun `concurrent first access parses exactly once`() {
        val calls = AtomicInteger(0)
        val handler =
            ResponseHandler<String> {
                calls.incrementAndGet()
                Thread.sleep(20)
                "parsed"
            }
        val parsed = ParsedResponse.of(response(), handler)

        val threads = 16
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        try {
            repeat(threads) {
                pool.execute {
                    start.await()
                    try {
                        assertEquals("parsed", parsed.value())
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
        assertEquals(1, calls.get())
    }
}
