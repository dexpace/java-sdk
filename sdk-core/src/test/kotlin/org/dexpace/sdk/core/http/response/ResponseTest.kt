/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseTest {
    private fun request(): Request =
        Request.builder()
            .url("https://api.example.test/p")
            .method(Method.GET)
            .build()

    private fun simpleBody(payload: String = "abc"): ResponseBody {
        val source = Io.provider.source(payload.toByteArray())
        return ResponseBody.create(source, null, payload.length.toLong())
    }

    @Test
    fun `newBuilder round trip preserves all fields`() {
        val original =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .reasonPhrase("OK")
                .addHeader("X-A", "1")
                .build()

        val copy = original.newBuilder().build()

        assertEquals(original.request, copy.request)
        assertEquals(original.protocol, copy.protocol)
        assertEquals(original.status, copy.status)
        assertEquals(original.reasonPhrase, copy.reasonPhrase)
        assertEquals(original.headers, copy.headers)
        assertEquals(original.body, copy.body)
        assertNotSame(original, copy)
        assertNotEquals(original, copy)
    }

    @Test
    fun `newBuilder allows changes without disturbing source`() {
        val original =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .build()

        val mutated =
            original.newBuilder()
                .status(Status.CREATED)
                .build()

        assertEquals(Status.OK, original.status)
        assertEquals(Status.CREATED, mutated.status)
        assertNotSame(original, mutated)
    }

    @Test
    fun `static factory returns fresh empty builders`() {
        val b1 = Response.builder()
        val b2 = Response.builder()
        assertNotSame(b1, b2)
    }

    @Test
    fun `Response Builder copy constructor copies all fields`() {
        val body = simpleBody()
        val source =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_2)
                .status(Status.CREATED)
                .reasonPhrase("Created")
                .addHeader("X-A", "1")
                .body(body)
                .build()

        val rebuilt = Response.Builder(source).build()

        assertEquals(source.request, rebuilt.request)
        assertEquals(source.protocol, rebuilt.protocol)
        assertEquals(source.status, rebuilt.status)
        assertEquals(source.reasonPhrase, rebuilt.reasonPhrase)
        assertEquals(source.headers, rebuilt.headers)
        assertSame(body, rebuilt.body)
    }

    @Test
    fun `request setter wires the originating request`() {
        val r = request()
        val resp =
            Response.builder()
                .request(r)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .build()
        assertSame(r, resp.request)
    }

    @Test
    fun `protocol setter wires the negotiated protocol`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.QUIC)
                .status(Status.OK)
                .build()
        assertEquals(Protocol.QUIC, resp.protocol)
    }

    @Test
    fun `status setter wires the status`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.NOT_FOUND)
                .build()
        assertEquals(Status.NOT_FOUND, resp.status)
    }

    @Test
    fun `reasonPhrase setter wires the reason phrase`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .reasonPhrase("All good")
                .build()
        assertEquals("All good", resp.reasonPhrase)
    }

    @Test
    fun `addHeader name+value adds the header`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .addHeader("X-A", "v1")
                .build()
        assertEquals(listOf("v1"), resp.headers.values("X-A"))
    }

    @Test
    fun `addHeader with list adds multiple values`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .addHeader("X-Multi", listOf("a", "b", "c"))
                .build()
        assertEquals(listOf("a", "b", "c"), resp.headers.values("X-Multi"))
    }

    @Test
    fun `setHeader single replaces all values`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .addHeader("X-A", "old")
                .setHeader("X-A", "new")
                .build()
        assertEquals(listOf("new"), resp.headers.values("X-A"))
    }

    @Test
    fun `setHeader with list replaces all values`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .addHeader("X-A", "old")
                .setHeader("X-A", listOf("x", "y"))
                .build()
        assertEquals(listOf("x", "y"), resp.headers.values("X-A"))
    }

    @Test
    fun `removeHeader by name drops all values`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .addHeader("X-A", "1")
                .addHeader("X-A", "2")
                .removeHeader("X-A")
                .build()
        assertEquals(emptyList(), resp.headers.values("X-A"))
    }

    @Test
    fun `removeHeader by HttpHeaderName drops all values`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .addHeader("ETag", "abc")
                .removeHeader(HttpHeaderName.ETAG)
                .build()
        assertEquals(emptyList(), resp.headers.values("ETag"))
    }

    @Test
    fun `headers replaces the entire header set`() {
        val headers = Headers.builder().add("X-A", "1").add("X-B", "2").build()
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .addHeader("X-Stale", "x")
                .headers(headers)
                .build()
        assertEquals(listOf("1"), resp.headers.values("X-A"))
        assertEquals(listOf("2"), resp.headers.values("X-B"))
        assertEquals(emptyList(), resp.headers.values("X-Stale"))
    }

    @Test
    fun `body setter wires the body`() {
        val b = simpleBody()
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(b)
                .build()
        assertSame(b, resp.body)
    }

    @Test
    fun `body defaults to ResponseBody EMPTY when omitted`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .build()
        assertSame(ResponseBody.EMPTY, resp.body)
        assertEquals(0L, resp.body.contentLength())
        assertTrue(resp.body.isReplayable())
    }

    @Test
    fun `buffer closes original and holds nothing of the call while peek keeps abortHandle`() {
        val callForBuffer =
            org.dexpace.sdk.core.client.Call(
                id = 101L,
                options = org.dexpace.sdk.core.http.request.RequestOptions.EMPTY,
                clock = org.dexpace.sdk.core.config.Clock.SYSTEM,
            )
        var bufferAbortFired = false
        callForBuffer.onAbort { bufferAbortFired = true }
        val bufOrigBody = org.dexpace.sdk.core.testing.CloseCountingResponseBody.ofText("buffered-data")
        val respForBuffer =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(bufOrigBody)
                .build()
        respForBuffer.abortHandle = callForBuffer

        val buffered = respForBuffer.buffer(64L)
        assertEquals(1, bufOrigBody.closeCount, "buffer() must close original body")
        assertNull(respForBuffer.abortHandle, "buffer() must clear abortHandle on original")
        assertNull(buffered.abortHandle, "buffered copy must hold nothing of the call")
        // Cancelling the call after buffering must not fire the released hook.
        callForBuffer.cancel(byDeadline = false)
        assertFalse(bufferAbortFired, "buffer() must release original abortHandle before returning copy")
        assertTrue(buffered.body.isReplayable())
        assertEquals("buffered-data", buffered.body.string())
        assertEquals("buffered-data", buffered.body.string())

        // peek() must move the abort handle onto the peeked copy via withBody().
        val callForPeek =
            org.dexpace.sdk.core.client.Call(
                id = 102L,
                options = org.dexpace.sdk.core.http.request.RequestOptions.EMPTY,
                clock = org.dexpace.sdk.core.config.Clock.SYSTEM,
            )
        var peekAbortFired = false
        callForPeek.onAbort { peekAbortFired = true }
        val peekOrigBody = org.dexpace.sdk.core.testing.CloseCountingResponseBody.ofText("peeked-data")
        val respForPeek =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(peekOrigBody)
                .build()
        respForPeek.abortHandle = callForPeek

        val peeked = respForPeek.peek(4L)
        assertNull(respForPeek.abortHandle, "peek() must transfer abortHandle off original")
        assertSame(callForPeek, peeked.response.abortHandle, "peeked copy must keep the abortHandle")
        peeked.response.fireAbortHandle()
        assertTrue(peekAbortFired, "firing abortHandle on peeked copy must abort the call")
        peeked.response.close()
        assertNull(peeked.response.abortHandle)
        assertEquals(1, peekOrigBody.closeCount)
    }

    @Test
    fun `build throws when request missing`() {
        val ex =
            assertFailsWith<IllegalStateException> {
                Response.builder().protocol(Protocol.HTTP_1_1).status(Status.OK).build()
            }
        assertEquals("request is required", ex.message)
    }

    @Test
    fun `build throws when protocol missing`() {
        val ex =
            assertFailsWith<IllegalStateException> {
                Response.builder().request(request()).status(Status.OK).build()
            }
        assertEquals("protocol is required", ex.message)
    }

    @Test
    fun `build throws when status missing`() {
        val ex =
            assertFailsWith<IllegalStateException> {
                Response.builder().request(request()).protocol(Protocol.HTTP_1_1).build()
            }
        assertEquals("status is required", ex.message)
    }

    @Test
    fun `close delegates to the body`() {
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
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(body)
                .build()

        resp.close()
        assertEquals(1, closed.get())
    }

    @Test
    fun `close is a no-op when body is ResponseBody EMPTY`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .build()
        // Should not throw.
        resp.close()
        assertSame(ResponseBody.EMPTY, resp.body)
    }

    // ---- isSuccessful (T2) -------------------------------------------------------------

    @Test
    fun `isSuccessful is true for 2xx status`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .build()
        assertTrue(resp.isSuccessful)
    }

    @Test
    fun `isSuccessful is true for 201 CREATED`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.CREATED)
                .build()
        assertTrue(resp.isSuccessful)
    }

    @Test
    fun `isSuccessful is false for 4xx status`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.NOT_FOUND)
                .build()
        assertFalse(resp.isSuccessful)
    }

    @Test
    fun `isSuccessful is false for 5xx status`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.INTERNAL_SERVER_ERROR)
                .build()
        assertFalse(resp.isSuccessful)
    }

    @Test
    fun `isSuccessful is false for 3xx redirect`() {
        val resp =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.MOVED_PERMANENTLY)
                .build()
        assertFalse(resp.isSuccessful)
    }

    // ---- status-class delegation (isInformational / isRedirect / isClientError / …) ---------

    private fun responseWith(status: Status): Response =
        Response.builder()
            .request(request())
            .protocol(Protocol.HTTP_1_1)
            .status(status)
            .build()

    @Test
    fun `status-class predicates delegate to Status for representative codes`() {
        // Each predicate must mirror Status's own classification. Representative codes:
        // 100 informational, 301 redirect, 404 client error, 503 server error, 200 success.
        val informational = responseWith(Status.fromCode(100))
        assertTrue(informational.isInformational)
        assertFalse(informational.isRedirect)
        assertFalse(informational.isClientError)
        assertFalse(informational.isServerError)
        assertFalse(informational.isError)

        val redirect = responseWith(Status.fromCode(301))
        assertFalse(redirect.isInformational)
        assertTrue(redirect.isRedirect)
        assertFalse(redirect.isClientError)
        assertFalse(redirect.isServerError)
        assertFalse(redirect.isError)

        val clientError = responseWith(Status.fromCode(404))
        assertFalse(clientError.isRedirect)
        assertTrue(clientError.isClientError)
        assertFalse(clientError.isServerError)
        assertTrue(clientError.isError)

        val serverError = responseWith(Status.fromCode(503))
        assertFalse(serverError.isClientError)
        assertTrue(serverError.isServerError)
        assertTrue(serverError.isError)

        val success = responseWith(Status.fromCode(200))
        assertFalse(success.isInformational)
        assertFalse(success.isRedirect)
        assertFalse(success.isClientError)
        assertFalse(success.isServerError)
        assertFalse(success.isError)
    }
}
