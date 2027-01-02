/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.atomic.AtomicInteger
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

class ErrorResponseTest {
    private val sampleReq =
        Request.builder()
            .method(Method.POST)
            .url("https://user:pw@api.example.com:8443/v1/items?api_key=secret&page=2")
            .build()

    @Test
    fun `read captures metadata, defensive copy, charset decoding, and closes body`() {
        val latin1 = "caf\u00e9".toByteArray(Charsets.ISO_8859_1)
        val body = CloseCountingResponseBody(latin1, MediaType.parse("text/plain; charset=ISO-8859-1"))
        val resp =
            Response.builder()
                .request(sampleReq)
                .status(Status.NOT_FOUND)
                .protocol(Protocol.HTTP_1_1)
                .headers(Headers.builder().add(HttpHeaderName.of("X-Request-Id"), "req-42").build())
                .body(body)
                .build()

        val err = ErrorResponse.read(resp)

        assertEquals(1, body.closeCount)
        assertEquals(Method.POST, err.method)
        assertEquals("https://***:***@api.example.com:8443/v1/items?api_key=***&page=***", err.url)
        assertEquals(Status.NOT_FOUND, err.status)
        assertEquals("req-42", err.headers.get("X-Request-Id"))
        assertEquals(MediaType.parse("text/plain; charset=ISO-8859-1"), err.mediaType)
        assertFalse(err.isBodyTruncated)
        assertEquals("caf\u00e9", err.bodyString())

        val copy1 = err.bodyBytes()
        val copy2 = err.bodyBytes()
        assertContentEquals(latin1, copy1)
        assertNotSame(copy1, copy2)
        copy1[0] = 0
        assertContentEquals(latin1, err.bodyBytes())

        val str = err.toString()
        assertTrue(str.contains("404"), str)
        assertTrue(str.contains("POST"), str)
        assertFalse(str.contains("caf"), "toString must never include body text: $str")
        assertFalse(str.contains("req-42"), "toString must never include header values: $str")
        assertFalse(str.contains("secret"), "toString must never include query secrets: $str")
        assertFalse(str.contains("pw"), "toString must never include userinfo: $str")
    }

    @Test
    fun `read handles null body, empty body, exact cap, over cap, and zero cap`() {
        val nullResp =
            Response.builder()
                .request(sampleReq)
                .status(Status.INTERNAL_SERVER_ERROR)
                .protocol(Protocol.HTTP_1_1)
                .build()
        val nullErr = ErrorResponse.read(nullResp)
        assertNull(nullErr.mediaType)
        assertEquals("", nullErr.bodyString())
        assertEquals(0, nullErr.bodyBytes().size)
        assertFalse(nullErr.isBodyTruncated)

        val exactBody = CloseCountingResponseBody.ofText("12345")
        val exactErr = ErrorResponse.read(responseWith(Status.BAD_REQUEST, exactBody), maxBodyBytes = 5)
        assertEquals(1, exactBody.closeCount)
        assertEquals("12345", exactErr.bodyString())
        assertFalse(exactErr.isBodyTruncated, "exact fit must not be marked truncated")

        val overBody = CloseCountingResponseBody.ofText("123456")
        val overErr = ErrorResponse.read(responseWith(Status.BAD_REQUEST, overBody), maxBodyBytes = 5)
        assertEquals(1, overBody.closeCount)
        assertEquals("12345", overErr.bodyString())
        assertTrue(overErr.isBodyTruncated, "one byte over cap must be marked truncated")
        assertTrue(overErr.toString().contains("(truncated)"), overErr.toString())

        val emptyAtZero = CloseCountingResponseBody.ofText("")
        val emptyZeroErr = ErrorResponse.read(responseWith(Status.BAD_REQUEST, emptyAtZero), maxBodyBytes = 0)
        assertFalse(emptyZeroErr.isBodyTruncated)
        assertEquals(0, emptyZeroErr.bodyBytes().size)

        val nonEmptyAtZero = CloseCountingResponseBody.ofText("x")
        val nonEmptyZeroErr = ErrorResponse.read(responseWith(Status.BAD_REQUEST, nonEmptyAtZero), maxBodyBytes = 0)
        assertTrue(nonEmptyZeroErr.isBodyTruncated)
        assertEquals(0, nonEmptyZeroErr.bodyBytes().size)
    }

    @Test
    fun `read rejects invalid maxBodyBytes`() {
        val resp = responseWith(Status.BAD_REQUEST, CloseCountingResponseBody.ofText("ok"))
        assertFailsWith<IllegalArgumentException> { ErrorResponse.read(resp, -1) }
        assertFailsWith<IllegalArgumentException> { ErrorResponse.read(resp, Buffer.MAX_BYTE_ARRAY_SIZE + 1) }
        resp.close()
    }

    @Test
    fun `mid-read IOException keeps partial bytes, marks truncated, and attaches as suppressed on HttpException`() {
        val readBoom = IOException("connection reset mid-error-body")
        val closeBoom = IOException("close boom")
        val closes = AtomicInteger(0)
        val body =
            partialFailingBody(
                prefix = "partial-err",
                onSecondRead = { throw readBoom },
                onClose = {
                    closes.incrementAndGet()
                    throw closeBoom
                },
            )
        val ex = HttpException.from(responseWith(Status.NOT_FOUND, body))

        assertIs<NotFoundException>(ex)
        assertEquals(1, closes.get())
        assertEquals("partial-err", ex.response.bodyString())
        assertTrue(ex.response.isBodyTruncated)
        val suppressed = ex.suppressed.single()
        assertSame(readBoom, suppressed)
        assertSame(closeBoom, readBoom.suppressed.single())
    }

    @Test
    fun `direct HttpException subclass constructor attaches ErrorResponse bodyFailure as suppressed`() {
        val directReadBoom = IOException("direct partial failure")
        val directBody =
            partialFailingBody(
                prefix = "part",
                onSecondRead = { throw directReadBoom },
                onClose = {},
            )
        val directEx = NotFoundException(ErrorResponse.read(responseWith(Status.NOT_FOUND, directBody), 64))
        assertSame(directReadBoom, directEx.suppressed.single())
    }

    @Test
    fun `close IOException after full read is suppressed on HttpException without marking truncated`() {
        val closeBoom = IOException("close failed after full read")
        val closes = AtomicInteger(0)
        val body =
            object : ResponseBody() {
                private val src: BufferedSource = Io.provider.source("full-error".toByteArray())

                override fun mediaType(): MediaType? = MediaType.TEXT_PLAIN

                override fun contentLength(): Long = 10L

                override fun source(): BufferedSource = src

                override fun close() {
                    closes.incrementAndGet()
                    throw closeBoom
                }
            }
        val ex = HttpException.from(responseWith(Status.SERVICE_UNAVAILABLE, body))

        assertIs<ServiceUnavailableException>(ex)
        assertEquals(1, closes.get())
        assertEquals("full-error", ex.response.bodyString())
        assertFalse(ex.response.isBodyTruncated, "close failure after full read must not mark body truncated")
        assertSame(closeBoom, ex.suppressed.single())
    }

    @Test
    fun `cancellation or interrupt during close after full error body read surfaces CallCancelledException`() {
        // 1. InterruptedIOException on an interrupted thread inside close() after full read
        val interruptedCloseBody =
            object : ResponseBody() {
                private val src: BufferedSource = Io.provider.source("full".toByteArray())

                override fun mediaType(): MediaType? = MediaType.TEXT_PLAIN

                override fun contentLength(): Long = 4L

                override fun source(): BufferedSource = src

                override fun close() {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("interrupted on close")
                }
            }
        try {
            val ex =
                assertFailsWith<CallCancelledException> {
                    HttpException.from(responseWith(Status.NOT_FOUND, interruptedCloseBody))
                }
            assertIs<InterruptedIOException>(ex.cause)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }

        // 2. Call cancelled before close() throws plain IOException under HttpErrorMapping
        val transport =
            FakeHttpTransport().respond { req, call ->
                val body =
                    object : ResponseBody() {
                        private val src: BufferedSource = Io.provider.source("full".toByteArray())

                        override fun mediaType(): MediaType? = MediaType.TEXT_PLAIN

                        override fun contentLength(): Long = 4L

                        override fun source(): BufferedSource = src

                        override fun close() {
                            call.cancel(byDeadline = false)
                            throw IOException("socket closed on abort")
                        }
                    }
                responseWith(Status.NOT_FOUND, body, req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(HttpErrorMapping.INSTANCE)
                .build()
        val cancelEx = assertFailsWith<CallCancelledException> { pipeline.send(sampleReq) }
        assertIs<InterruptedIOException>(cancelEx.cause)
    }

    @Test
    fun `HttpErrorMapping propagates CallCancelledException when call is cancelled while reading error body`() {
        val closes = AtomicInteger(0)
        val plainIo = IOException("socket closed on abort")
        val transport =
            FakeHttpTransport().respond { req, call ->
                val body =
                    partialFailingBody(
                        prefix = "half",
                        onSecondRead = {
                            call.cancel(byDeadline = false)
                            throw plainIo
                        },
                        onClose = { closes.incrementAndGet() },
                    )
                responseWith(Status.NOT_FOUND, body, req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(HttpErrorMapping.INSTANCE)
                .build()

        val ex = assertFailsWith<CallCancelledException> { pipeline.send(sampleReq) }
        assertIs<InterruptedIOException>(ex.cause)
        assertTrue(closes.get() >= 1, "404 response must be closed when cancelled during error body read")
    }

    @Test
    fun `HttpErrorMapping propagates CallTimeoutException when call deadline passes while reading error body`() {
        val clock = ManualClock()
        val closes = AtomicInteger(0)
        val plainIo = IOException("socket closed at deadline")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val body =
                    partialFailingBody(
                        prefix = "half",
                        onSecondRead = {
                            clock.advance(Duration.ofSeconds(5))
                            throw plainIo
                        },
                        onClose = { closes.incrementAndGet() },
                    )
                responseWith(Status.NOT_FOUND, body, req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .remove(Retry.ID)
                .install(HttpErrorMapping.INSTANCE)
                .build()

        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
        val ex = assertFailsWith<CallTimeoutException> { pipeline.send(sampleReq, opts) }
        assertIs<DeadlineExceededException>(ex.cause)
        assertTrue(closes.get() >= 1)
    }

    @Test
    fun `HttpErrorMapping and ErrorResponse read propagate CallCancelledException on blocking interrupt`() {
        val closes = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val body =
                    partialFailingBody(
                        prefix = "half",
                        onSecondRead = {
                            Thread.currentThread().interrupt()
                            throw InterruptedIOException("interrupted reading error body")
                        },
                        onClose = { closes.incrementAndGet() },
                    )
                responseWith(Status.NOT_FOUND, body, req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(HttpErrorMapping.INSTANCE)
                .build()

        try {
            val ex = assertFailsWith<CallCancelledException> { pipeline.send(sampleReq) }
            assertIs<InterruptedIOException>(ex.cause)
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must stay set")
            assertTrue(closes.get() >= 1)
        } finally {
            Thread.interrupted()
        }

        // Public ErrorResponse.read without a Call also surfaces CallCancelledException on interrupt
        val directCloses = AtomicInteger(0)
        val directBody =
            partialFailingBody(
                prefix = "part",
                onSecondRead = {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("interrupted")
                },
                onClose = { directCloses.incrementAndGet() },
            )
        try {
            assertFailsWith<CallCancelledException> { ErrorResponse.read(responseWith(Status.NOT_FOUND, directBody)) }
            assertTrue(Thread.currentThread().isInterrupted)
            assertEquals(1, directCloses.get())
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `unchecked exception from error body propagates and closes response`() {
        val rt = IllegalStateException("buggy body")
        val closes1 = AtomicInteger(0)
        val body1 =
            partialFailingBody(
                prefix = "a",
                onSecondRead = { throw rt },
                onClose = { closes1.incrementAndGet() },
            )
        assertSame(
            rt,
            assertFailsWith<IllegalStateException> { ErrorResponse.read(responseWith(Status.NOT_FOUND, body1)) },
        )
        assertEquals(1, closes1.get())
    }

    @Test
    fun `VirtualMachineError from error body close propagates directly`() {
        val oom = OutOfMemoryError("oom on close")
        val body2 =
            partialFailingBody(
                prefix = "a",
                onSecondRead = { throw IOException("io") },
                onClose = { throw oom },
            )
        assertSame(oom, assertFailsWith<OutOfMemoryError> { ErrorResponse.read(responseWith(Status.NOT_FOUND, body2)) })
    }

    private fun responseWith(
        status: Status,
        body: ResponseBody,
        req: Request = sampleReq,
    ): Response =
        Response.builder()
            .request(req)
            .status(status)
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()

    private fun partialFailingBody(
        prefix: String,
        onSecondRead: () -> Unit,
        onClose: () -> Unit,
    ): ResponseBody {
        val source =
            object : Source {
                private var sentPrefix = false

                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (!sentPrefix) {
                        sentPrefix = true
                        val bytes = prefix.toByteArray()
                        sink.write(bytes)
                        return bytes.size.toLong()
                    }
                    onSecondRead()
                    return -1L
                }

                override fun close() = Unit
            }
        return object : ResponseBody() {
            private val buffered = Io.provider.bufferedSource(source)

            override fun mediaType(): MediaType? = MediaType.TEXT_PLAIN

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                onClose()
            }
        }
    }
}
