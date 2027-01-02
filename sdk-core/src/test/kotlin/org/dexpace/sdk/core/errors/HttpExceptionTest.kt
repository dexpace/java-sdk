/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import org.dexpace.sdk.core.client.RetryClassifiable
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.SerdeException
import org.dexpace.sdk.core.serde.SerializationException
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class HttpExceptionTest {
    private val sampleReq = Request.builder().method(Method.GET).url("https://api.example.com/v1/pets").build()

    private val namedClientErrors: Map<Int, KClass<out ClientErrorException>> =
        mapOf(
            400 to BadRequestException::class,
            401 to UnauthorizedException::class,
            403 to ForbiddenException::class,
            404 to NotFoundException::class,
            405 to MethodNotAllowedException::class,
            408 to RequestTimeoutException::class,
            409 to ConflictException::class,
            410 to GoneException::class,
            413 to PayloadTooLargeException::class,
            415 to UnsupportedMediaTypeException::class,
            422 to UnprocessableEntityException::class,
            429 to TooManyRequestsException::class,
        )

    private val namedServerErrors: Map<Int, KClass<out ServerErrorException>> =
        mapOf(
            500 to InternalServerErrorException::class,
            502 to BadGatewayException::class,
            503 to ServiceUnavailableException::class,
            504 to GatewayTimeoutException::class,
        )

    @Test
    fun `every status code from 400 to 599 maps to its exact class and parent category`() {
        for (code in 400..499) {
            val body = CloseCountingResponseBody.ofText("err-$code")
            val ex = HttpException.from(response(code, body))
            val expected = namedClientErrors[code] ?: ClientErrorException::class
            assertEquals(expected, ex::class, "status $code")
            assertIs<ClientErrorException>(ex, "status $code must extend ClientErrorException")
            assertIs<HttpException>(ex)
            assertIs<SdkException>(ex)
            assertEquals(code, ex.status.code)
            assertEquals(code, ex.response.status.code)
            assertTrue(ex.mayHaveReachedServer, "HttpException.mayHaveReachedServer must be true")
            assertFalse(ex is RetryClassifiable, "HttpException must not implement RetryClassifiable")
            assertEquals(1, body.closeCount, "from() must close response for status $code")
        }

        for (code in 500..599) {
            val body = CloseCountingResponseBody.ofText("err-$code")
            val ex = HttpException.from(response(code, body))
            val expected = namedServerErrors[code] ?: ServerErrorException::class
            assertEquals(expected, ex::class, "status $code")
            assertIs<ServerErrorException>(ex, "status $code must extend ServerErrorException")
            assertIs<HttpException>(ex)
            assertIs<SdkException>(ex)
            assertEquals(code, ex.status.code)
            assertTrue(ex.mayHaveReachedServer)
            assertFalse(ex is RetryClassifiable)
            assertEquals(1, body.closeCount)
        }
    }

    @Test
    fun `from rejects every 2xx with IllegalArgumentException and leaves response open`() {
        for (code in 200..299) {
            val body = CloseCountingResponseBody.ofText("ok-$code")
            val resp = response(code, body)
            assertFailsWith<IllegalArgumentException>("status $code must be rejected") {
                HttpException.from(resp)
            }
            assertEquals(0, body.closeCount, "rejected 2xx response $code must stay open for caller")
            resp.close()
        }
    }

    @Test
    fun `from maps 1xx and 3xx to base HttpException`() {
        for (code in listOf(100, 102, 301, 302, 304, 307)) {
            val body = CloseCountingResponseBody.ofText("other-$code")
            val ex = HttpException.from(response(code, body))
            assertEquals(HttpException::class, ex::class, "status $code must produce base HttpException")
            assertFalse(ex is ClientErrorException)
            assertFalse(ex is ServerErrorException)
            assertEquals(1, body.closeCount)
        }
    }

    @Test
    fun `all HttpException subclasses are open for generated domain exceptions`() {
        class PetNotFoundException(
            response: ErrorResponse,
        ) : NotFoundException(response)

        val snapshot = ErrorResponse.read(response(404, CloseCountingResponseBody.ofText("no pet")))
        val domain = PetNotFoundException(snapshot)
        assertIs<NotFoundException>(domain)
        assertIs<ClientErrorException>(domain)
        assertIs<HttpException>(domain)
        assertIs<SdkException>(domain)
        assertEquals(Status.NOT_FOUND, domain.status)
    }

    @Test
    fun `SerdeException hierarchy extends SdkException with mayHaveReachedServer true`() {
        for (ex in listOf(SerdeException("a"), SerializationException("b"), DeserializationException("c"))) {
            assertIs<SdkException>(ex)
            assertTrue(ex.mayHaveReachedServer)
        }
    }

    private fun response(
        code: Int,
        body: CloseCountingResponseBody,
    ): Response =
        Response.builder()
            .request(sampleReq)
            .status(Status.fromCode(code))
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()
}
