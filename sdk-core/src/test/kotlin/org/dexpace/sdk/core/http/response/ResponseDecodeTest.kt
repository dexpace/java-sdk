/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.errors.ErrorResponse
import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.errors.NotFoundException
import org.dexpace.sdk.core.errors.ServerErrorException
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseDecodeTest {
    data class User(val name: String)

    data class ApiError(val code: String)

    private val userType = TypeRef.of(User::class.java)
    private val errorType = TypeRef.of(ApiError::class.java)

    private fun request(url: String = "https://api.example.test/users/42?secret=tok"): Request =
        Request.builder()
            .url(url)
            .method(Method.GET)
            .build()

    private fun response(
        status: Status,
        body: ResponseBody? = null,
        request: Request = request(),
    ): Response =
        Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(status)
            .apply { if (body != null) body(body) }
            .build()

    private fun stubSerde(decodeFn: (InputStream, TypeRef<*>) -> Any?): Serde =
        object : Serde {
            override val mediaType: MediaType = CommonMediaTypes.APPLICATION_JSON

            override fun <T : Any> encode(
                value: T,
                type: TypeRef<T>,
                output: OutputStream,
            ): Unit = throw UnsupportedOperationException()

            @Suppress("UNCHECKED_CAST")
            override fun <T : Any> decode(
                input: InputStream,
                type: TypeRef<T>,
            ): T = decodeFn(input, type) as T
        }

    private fun chunkedBody(
        bytes: ByteArray,
        closeCount: AtomicInteger = AtomicInteger(0),
    ): ResponseBody =
        object : ResponseBody() {
            private val src = Io.provider.source(bytes)

            override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_JSON

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = src

            override fun close() {
                closeCount.incrementAndGet()
                src.close()
            }
        }

    // ---- Response.decode -------------------------------------------------------------

    @Test
    fun `decode parses a 2xx body and closes the response`() {
        val body = CloseCountingResponseBody.ofText("""{"name":"ada"}""")
        val serde =
            stubSerde { input, _ ->
                val text = input.readBytes().decodeToString()
                assertEquals("""{"name":"ada"}""", text)
                User("ada")
            }

        val user = response(Status.OK, body).decode(serde, userType)

        assertEquals(User("ada"), user)
        assertEquals(1, body.closeCount)
    }

    @Test
    fun `decode parses a chunked 2xx body with unknown contentLength`() {
        val closes = AtomicInteger(0)
        val body = chunkedBody("""{"name":"chunked"}""".toByteArray(), closes)
        val serde = stubSerde { input, _ -> User(input.readBytes().decodeToString()) }

        val result = response(Status.OK, body).decode(serde, userType)

        assertEquals(User("""{"name":"chunked"}"""), result)
        assertEquals(1, closes.get())
    }

    @Test
    fun `decode rejects 204 with empty body without calling serde and closes response`() {
        val closes = AtomicInteger(0)
        val body =
            object : ResponseBody() {
                private val src = Io.provider.source(ByteArray(0))

                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = 0L

                override fun source(): BufferedSource = src

                override fun close() {
                    closes.incrementAndGet()
                    src.close()
                }
            }
        val decodeCalls = AtomicInteger(0)
        val serde =
            stubSerde { _, _ ->
                decodeCalls.incrementAndGet()
                User("should-not-run")
            }

        val ex = assertFailsWith<DeserializationException> { response(Status.NO_CONTENT, body).decode(serde, userType) }

        assertEquals(0, decodeCalls.get(), "empty body must fail before invoking serde.decode")
        assertEquals(1, closes.get(), "response must be closed on empty body")
        assertTrue(ex.message.orEmpty().contains("204"), ex.message)
        assertTrue(ex.message.orEmpty().contains("GET https://api.example.test"), ex.message)
        assertTrue(ex.message.orEmpty().contains(User::class.java.name), ex.message)
    }

    @Test
    fun `decode rejects an empty chunked 200 without relying on contentLength`() {
        val closes = AtomicInteger(0)
        val body = chunkedBody(ByteArray(0), closes)
        assertEquals(-1L, body.contentLength(), "chunked body has unknown contentLength")
        val decodeCalls = AtomicInteger(0)
        val serde =
            stubSerde { _, _ ->
                decodeCalls.incrementAndGet()
                User("should-not-run")
            }

        val ex = assertFailsWith<DeserializationException> { response(Status.OK, body).decode(serde, userType) }

        assertEquals(0, decodeCalls.get(), "empty chunked 200 must fail before calling serde.decode")
        assertEquals(1, closes.get())
        assertTrue(ex.message.orEmpty().contains("200"), ex.message)
        assertTrue(ex.message.orEmpty().contains(User::class.java.name), ex.message)
    }

    @Test
    fun `decode throws mapped HttpException on 404 with JSON body and closes response`() {
        val body = CloseCountingResponseBody.ofText("""{"code":"not_found"}""")
        val decodeCalls = AtomicInteger(0)
        val serde =
            stubSerde { _, _ ->
                decodeCalls.incrementAndGet()
                User("wrong")
            }

        val ex = assertFailsWith<NotFoundException> { response(Status.NOT_FOUND, body).decode(serde, userType) }

        assertEquals(0, decodeCalls.get(), "404 must not be decoded into the success type")
        assertEquals(1, body.closeCount)
        assertEquals("""{"code":"not_found"}""", ex.response.bodyString())
    }

    @Test
    fun `decode throws base HttpException on 304 and 1xx and closes response`() {
        for (status in listOf(Status.NOT_MODIFIED, Status.fromCode(100))) {
            val body = CloseCountingResponseBody.ofText("""{"ignored":true}""")
            val serde = stubSerde { _, _ -> User("wrong") }
            val ex = assertFailsWith<HttpException> { response(status, body).decode(serde, userType) }
            assertEquals(HttpException::class.java, ex.javaClass, "status ${status.code} maps to base HttpException")
            assertEquals(status, ex.status)
            assertEquals(1, body.closeCount)
        }
    }

    @Test
    fun `decode turns a mid-stream body failure into TransportException and closes response`() {
        val boom = IOException("connection reset mid-body")
        val closes = AtomicInteger(0)
        val partialThenFail =
            object : ResponseBody() {
                private val src =
                    Io.provider.bufferedSource(
                        object : Source {
                            private var sent = false

                            override fun read(
                                sink: Buffer,
                                byteCount: Long,
                            ): Long {
                                if (!sent) {
                                    sent = true
                                    val prefix = """{"name":"""
                                    sink.writeUtf8(prefix)
                                    return prefix.length.toLong()
                                }
                                throw boom
                            }

                            override fun close() = Unit
                        },
                    )

                override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_JSON

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource = src

                override fun close() {
                    closes.incrementAndGet()
                    src.close()
                }
            }
        val serde =
            stubSerde { input, _ ->
                input.readBytes()
                User("never")
            }

        val ex = assertFailsWith<TransportException> { response(Status.OK, partialThenFail).decode(serde, userType) }

        assertSame(boom, ex.cause)
        assertEquals(1, closes.get())
    }

    @Test
    fun `decode rejects null returned by a serde with DeserializationException and closes response`() {
        val body = CloseCountingResponseBody.ofText("null")

        val ex =
            assertFailsWith<DeserializationException> {
                response(Status.OK, body).decode(NullReturningSerde.INSTANCE, userType)
            }

        assertEquals(1, body.closeCount)
        assertTrue(ex.message.orEmpty().contains(User::class.java.name), ex.message)
    }

    // ---- ErrorResponse.decodeBodyOrNull ----------------------------------------------

    @Test
    fun `ErrorResponse decodeBodyOrNull decodes valid error payload and can be called repeatedly`() {
        val resp = response(Status.BAD_REQUEST, CloseCountingResponseBody.ofText("""{"code":"invalid"}"""))
        val errorResponse = ErrorResponse.read(resp)
        val serde =
            stubSerde { input, _ ->
                val text = input.readBytes().decodeToString()
                assertEquals("""{"code":"invalid"}""", text)
                ApiError("invalid")
            }

        assertEquals(ApiError("invalid"), errorResponse.decodeBodyOrNull(serde, errorType))
        assertEquals(ApiError("invalid"), errorResponse.decodeBodyOrNull(serde, errorType))
    }

    @Test
    fun `ErrorResponse decodeBodyOrNull returns null for empty body without calling serde`() {
        val errorResponse = ErrorResponse.read(response(Status.INTERNAL_SERVER_ERROR, null))
        val calls = AtomicInteger(0)
        val serde =
            stubSerde { _, _ ->
                calls.incrementAndGet()
                ApiError("never")
            }

        assertNull(errorResponse.decodeBodyOrNull(serde, errorType))
        assertEquals(0, calls.get())
    }

    private fun failingSerde(failure: Throwable): Serde = stubSerde { _, _ -> throw failure }

    @Test
    fun `ErrorResponse decodeBodyOrNull returns null on exceptions and rethrows VirtualMachineError`() {
        val errorResponse =
            ErrorResponse.read(
                response(Status.BAD_REQUEST, CloseCountingResponseBody.ofText("not-json")),
            )

        assertNull(errorResponse.decodeBodyOrNull(failingSerde(DeserializationException("bad")), errorType))
        assertNull(errorResponse.decodeBodyOrNull(failingSerde(IOException("io")), errorType))
        assertNull(errorResponse.decodeBodyOrNull(failingSerde(IllegalStateException("bug")), errorType))
        assertNull(errorResponse.decodeBodyOrNull(NullReturningSerde.INSTANCE, errorType))

        val oom = OutOfMemoryError("fatal")
        assertSame(
            oom,
            assertFailsWith<OutOfMemoryError> {
                errorResponse.decodeBodyOrNull(failingSerde(oom), errorType)
            },
        )
    }

    // ---- throwOnError (migrated from ResponseExtensionsTest) -------------------------

    @Test
    fun `throwOnError leaves 1xx, 2xx, and 3xx intact without consuming body`() {
        for (status in listOf(Status.fromCode(100), Status.OK, Status.NO_CONTENT, Status.NOT_MODIFIED)) {
            val r = response(status, CloseCountingResponseBody.ofText("keep"))
            assertSame(r, r.throwOnError())
            assertEquals("keep", assertNotNull(r.body).string())
        }
    }

    @Test
    fun `throwOnError throws mapped HttpException for 4xx and 5xx, snapshots body, and releases abortHandle`() {
        val call = Call(id = 42L, options = RequestOptions.EMPTY, clock = Clock.SYSTEM)
        var abortHookFired = false
        call.onAbort { abortHookFired = true }
        val r = response(Status.INTERNAL_SERVER_ERROR, CloseCountingResponseBody.ofText("boom"))
        r.abortHandle = call

        val ex = assertFailsWith<ServerErrorException> { r.throwOnError() }

        assertEquals(Status.INTERNAL_SERVER_ERROR, ex.status)
        assertEquals("boom", ex.response.bodyString())
        assertEquals("boom", ex.response.bodyBytes().decodeToString())
        assertNull(r.abortHandle)
        call.cancel(byDeadline = false)
        assertFalse(abortHookFired)
    }

    @Test
    fun `throwOnError truncates error body larger than 1 MiB`() {
        val oneMib = ErrorResponse.DEFAULT_MAX_BODY_BYTES
        val oversized = ByteArray(oneMib + 512) { 'x'.code.toByte() }
        val r = response(Status.BAD_REQUEST, ResponseBody.create(Io.provider.source(oversized)))

        val ex = assertFailsWith<HttpException> { r.throwOnError() }

        assertEquals(oneMib, ex.response.bodyBytes().size)
        assertTrue(ex.response.isBodyTruncated)
    }
}
