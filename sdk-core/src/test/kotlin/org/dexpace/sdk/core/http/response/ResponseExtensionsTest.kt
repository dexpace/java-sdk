/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.serde.Deserializer
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerdeException
import org.dexpace.sdk.core.serde.Serializer
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseExtensionsTest {
    private fun request(): Request =
        Request.builder()
            .url("https://api.example.test/")
            .method(Method.GET)
            .build()

    private fun response(
        status: Status,
        bodyText: String? = null,
    ): Response {
        val builder =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(status)
        if (bodyText != null) {
            val source = Io.provider.source(bodyText.toByteArray(Charsets.UTF_8))
            builder.body(ResponseBody.create(source))
        }
        return builder.build()
    }

    // ---- throwOnError ----------------------------------------------------------------

    @Test
    fun `throwOnError returns same instance for 2xx`() {
        val r = response(Status.OK, "ok body")
        val returned = r.throwOnError()
        assertSame(r, returned)
    }

    @Test
    fun `throwOnError returns same instance for 204 No Content`() {
        val r = response(Status.NO_CONTENT)
        val returned = r.throwOnError()
        assertSame(r, returned)
    }

    @Test
    fun `throwOnError returns same instance for 304 Not Modified`() {
        val r = response(Status.fromCode(304))
        val returned = r.throwOnError()
        assertSame(r, returned)
    }

    @Test
    fun `throwOnError returns 3xx unchanged without consuming the body`() {
        val r = response(Status.fromCode(302), "redirect target body")
        val returned = r.throwOnError()
        assertSame(r, returned)
        // The body must be intact — throwOnError must not drain a non-error response.
        assertEquals("redirect target body", assertNotNull(returned.body).string())
    }

    @Test
    fun `throwOnError returns same instance for 1xx informational`() {
        val r = response(Status.fromCode(100))
        assertSame(r, r.throwOnError())
    }

    @Test
    fun `throwOnError throws HttpException for 400`() {
        val r = response(Status.BAD_REQUEST, """{"error":"bad"}""")
        assertFailsWith<HttpException> {
            r.throwOnError()
        }
    }

    @Test
    fun `throwOnError throws HttpException for 404`() {
        val r = response(Status.NOT_FOUND, """{"error":"not found"}""")
        assertFailsWith<HttpException> {
            r.throwOnError()
        }
    }

    @Test
    fun `throwOnError throws HttpException for 500`() {
        val r = response(Status.INTERNAL_SERVER_ERROR, "boom")
        assertFailsWith<HttpException> {
            r.throwOnError()
        }
    }

    @Test
    fun `throwOnError exception body is still readable after throw`() {
        val bodyText = """{"error":"rate limited"}"""
        val r = response(Status.TOO_MANY_REQUESTS, bodyText)
        val ex =
            assertFailsWith<HttpException> {
                r.throwOnError()
            }
        assertEquals(bodyText, ex.response.bodyString())
    }

    @Test
    fun `throwOnError captured body is readable more than once`() {
        val bodyText = """{"error":"boom","detail":"buffered and replayable"}"""
        val r = response(Status.INTERNAL_SERVER_ERROR, bodyText)
        val ex = assertFailsWith<HttpException> { r.throwOnError() }

        assertEquals(bodyText, ex.response.bodyString())
        assertEquals(bodyText, ex.response.bodyBytes().decodeToString())
    }

    @Test
    fun `throwOnError exception status matches original response status`() {
        val r = response(Status.NOT_FOUND, "nope")
        val ex =
            assertFailsWith<HttpException> {
                r.throwOnError()
            }
        assertEquals(Status.NOT_FOUND, ex.status)
    }

    @Test
    fun `throwOnError works when response body is null`() {
        val r = response(Status.INTERNAL_SERVER_ERROR, null)
        val ex =
            assertFailsWith<HttpException> {
                r.throwOnError()
            }
        assertEquals(Status.INTERNAL_SERVER_ERROR, ex.status)
        assertEquals("", ex.response.bodyString())
        assertEquals(0, ex.response.bodyBytes().size)
    }

    @Test
    fun `throwOnError releases response abortHandle for both body and null-body error responses`() {
        for (bodyText in listOf("error payload", null)) {
            val call =
                org.dexpace.sdk.core.client.Call(
                    id = 42L,
                    options = org.dexpace.sdk.core.http.request.RequestOptions.EMPTY,
                    clock = org.dexpace.sdk.core.config.Clock.SYSTEM,
                )
            var abortHookFired = false
            call.onAbort { abortHookFired = true }
            val r = response(Status.INTERNAL_SERVER_ERROR, bodyText)
            r.abortHandle = call

            val ex = assertFailsWith<HttpException> { r.throwOnError() }
            assertEquals(Status.INTERNAL_SERVER_ERROR, ex.status)
            assertNull(
                r.abortHandle,
                "throwOnError must close original response and release abortHandle (body=$bodyText)",
            )
            // Cancelling the call after throwOnError must not fire the released attempt abort hook (CALL-7).
            call.cancel(byDeadline = false)
            assertTrue(!abortHookFired, "attempt abort hook must have been reset by response.close() (body=$bodyText)")
        }
    }

    @Test
    fun `peek replays prefix then streams tail and isolates preview copies`() {
        val fullPayload = "prefix-and-tail-bytes"
        val r = response(Status.OK, fullPayload)
        val peeked = r.peek(6L)
        val preview = peeked.preview()
        assertEquals("prefix", preview.decodeToString())
        // Mutating the returned preview must not disturb future preview() calls or the response body.
        preview[0] = 'X'.code.toByte()
        assertEquals("prefix", peeked.preview().decodeToString())

        peeked.response.use { resp ->
            val src = assertNotNull(resp.body).source()
            assertEquals("pre", src.readUtf8(3L))
            assertEquals("fix-and-tail-bytes", src.readUtf8())
        }
    }

    // ---- throwOnError truncation -------------------------------------------------

    @Test
    fun `throwOnError truncates body larger than 1 MiB`() {
        val oneMib = 1 * 1024 * 1024
        val oversizedBody = ByteArray(oneMib + 512) { 'x'.code.toByte() }
        val source = Io.provider.source(oversizedBody)
        val r =
            Response.builder()
                .request(request())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.BAD_REQUEST)
                .body(ResponseBody.create(source))
                .build()
        val ex = assertFailsWith<HttpException> { r.throwOnError() }
        val bytes = ex.response.bodyBytes()
        assertEquals(oneMib, bytes.size)
        assertTrue(ex.response.isBodyTruncated)
    }

    // ---- Response.deserialize --------------------------------------------------------

    data class User(val id: Int)

    @Test
    fun `deserialize returns decoded value`() {
        val expected = User(42)
        val serde = fakeSerde(constantDeserializer(expected))
        val r = response(Status.OK, """{"id":42}""")
        val result = r.deserialize(serde, User::class.java)
        assertEquals(expected, result)
    }

    @Test
    fun `deserialize throws SerdeException when body is null`() {
        val serde = fakeSerde(throwingDeserializer())
        val r = response(Status.OK, null)
        assertFailsWith<SerdeException> {
            r.deserialize(serde, User::class.java)
        }
    }

    @Test
    fun `deserialize reified decodes a concrete type`() {
        val expected = User(99)
        val serde = fakeSerde(constantDeserializer(expected))
        val r = response(Status.OK, """{"id":99}""")
        val result = r.deserialize<User>(serde)
        assertEquals(expected, result)
    }

    // ---- helpers -----------------------------------------------------------------------

    @Suppress("UNCHECKED_CAST")
    private fun <T> constantDeserializer(value: T): Deserializer =
        object : Deserializer {
            override fun <R> deserialize(
                input: String,
                type: Class<R>,
            ): R = throw UnsupportedOperationException()

            override fun <R> deserialize(
                input: ByteArray,
                type: Class<R>,
            ): R = throw UnsupportedOperationException()

            override fun <R> deserialize(
                inputStream: InputStream,
                type: Class<R>,
            ): R = value as R
        }

    private fun throwingDeserializer(): Deserializer =
        object : Deserializer {
            override fun <R> deserialize(
                input: String,
                type: Class<R>,
            ): R = throw RuntimeException("decode failure")

            override fun <R> deserialize(
                input: ByteArray,
                type: Class<R>,
            ): R = throw RuntimeException("decode failure")

            override fun <R> deserialize(
                inputStream: InputStream,
                type: Class<R>,
            ): R =
                throw RuntimeException(
                    "decode failure",
                )
        }

    private fun fakeSerde(deserializer: Deserializer): Serde =
        object : Serde {
            override val serializer: Serializer get() = throw UnsupportedOperationException()
            override val deserializer: Deserializer = deserializer

            override fun contentType() = MediaType.APPLICATION_JSON
        }
}
