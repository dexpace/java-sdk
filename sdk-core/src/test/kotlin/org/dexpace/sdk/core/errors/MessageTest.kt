/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.decode
import org.dexpace.sdk.core.internal.UrlSyntax
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.operation.OperationRequest
import org.dexpace.sdk.core.operation.OperationRequestAssembler
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies exception-message hygiene across every exception message built from a URL: messages
 * name only the origin (plus method where known), never paths (such as a bot token in the URL
 * path), userinfo, query parameters, headers, or response bodies.
 */
class MessageTest {
    private val botToken = "bot987654:SECRET_PATH_TOKEN"
    private val userPass = "S3CR3T_PASS"
    private val querySecret = "Q_SECRET_999"
    private val bodySecret = "BODY_SECRET_888"

    @Test
    fun `HttpException default message names status, method, and origin without path, userinfo, query, or body`() {
        val req =
            Request.builder()
                .method(Method.DELETE)
                .url("https://alice:$userPass@api.example.com:8443/$botToken/messages?api_key=$querySecret")
                .build()
        val resp =
            Response.builder()
                .request(req)
                .status(Status.NOT_FOUND)
                .protocol(Protocol.HTTP_1_1)
                .headers(Headers.builder().add(HttpHeaderName.of("X-Secret"), "HEADER_SECRET").build())
                .body(CloseCountingResponseBody.ofText(bodySecret))
                .build()

        val ex = HttpException.from(resp)

        assertEquals("HTTP 404 NOT_FOUND: DELETE https://api.example.com:8443", ex.message)
        assertNoLeak(ex.message)
        assertFalse(ex.message.orEmpty().contains("HEADER_SECRET"))
        // The path stays accessible in ErrorResponse.url (redacted for userinfo/query).
        assertTrue(ex.response.url.contains(botToken))
    }

    @Test
    fun `Request builder invalid URL messages omit path and bot token and include character index`() {
        val invalidUri = "https://alice:$userPass@api.example.com:8443/$botToken/send?q=bad space&api_key=$querySecret"
        val errFromString = assertFailsWith<IllegalArgumentException> { Request.builder().url(invalidUri) }
        assertNoLeak(errFromString.message)
        assertTrue(errFromString.message.orEmpty().contains("https://api.example.com:8443"), errFromString.message)
        assertTrue(errFromString.message.orEmpty().contains("at index"), errFromString.message)

        val errFromUrl = assertFailsWith<IllegalArgumentException> { Request.builder().url(URL(invalidUri)) }
        assertNoLeak(errFromUrl.message)
        assertTrue(errFromUrl.message.orEmpty().contains("https://api.example.com:8443"), errFromUrl.message)

        val badScheme = "not a scheme://alice:$userPass@api.example.com/$botToken?api_key=$querySecret"
        val errBadScheme = assertFailsWith<IllegalArgumentException> { Request.builder().url(badScheme) }
        assertNoLeak(errBadScheme.message)
    }

    @Test
    fun `UrlSyntax requireValidAuthorityAndPath messages never leak path or bot token`() {
        val noAuthority = URL("https", "", -1, "/$botToken/send?api_key=$querySecret")
        val e1 = assertFailsWith<IllegalArgumentException> { UrlSyntax.requireValidAuthorityAndPath(noAuthority) }
        assertNoLeak(e1.message)

        val fusedPath = URL("https", "api.example.com", -1, "$botToken/send?api_key=$querySecret")
        val e2 = assertFailsWith<IllegalArgumentException> { UrlSyntax.requireValidAuthorityAndPath(fusedPath) }
        assertNoLeak(e2.message)

        val badAuth = URL("https", "api.example.com\\$botToken", -1, "/$botToken")
        val e3 = assertFailsWith<IllegalArgumentException> { UrlSyntax.requireValidAuthorityAndPath(badAuth) }
        assertNoLeak(e3.message)
    }

    @Test
    fun `OperationRequestAssembler invalid URL message never leaks path or bot token`() {
        val stubSerde =
            object : org.dexpace.sdk.core.serde.Serde {
                override val mediaType = org.dexpace.sdk.core.http.common.CommonMediaTypes.APPLICATION_JSON

                override fun <T : Any> encode(
                    value: T,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                    output: java.io.OutputStream,
                ) = Unit

                override fun <T : Any> decode(
                    input: java.io.InputStream,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                ): T = throw UnsupportedOperationException()
            }
        val params =
            object : OperationRequest {
                override val method: Method = Method.GET
                override val pathTemplate: String = "/$botToken/send"
            }
        val ex =
            assertFailsWith<IllegalArgumentException> {
                OperationRequestAssembler.assemble(
                    baseUrl = "not-a-valid-url://$userPass@api.example.com/$botToken?api_key=$querySecret",
                    params = params,
                    serde = stubSerde,
                )
            }
        assertNoLeak(ex.message)

        val fragEx =
            assertFailsWith<IllegalArgumentException> {
                OperationRequestAssembler.assemble(
                    baseUrl = "https://alice:$userPass@api.example.com/$botToken?api_key=$querySecret#frag",
                    params = params,
                    serde = stubSerde,
                )
            }
        assertNoLeak(fragEx.message)
        assertTrue(fragEx.message.orEmpty().contains("https://api.example.com"), fragEx.message)
    }

    @Test
    fun `RedirectStage refusal messages never leak path or bot token`() {
        val secureUrl = "https://alice:$userPass@api.example.com/$botToken/secret?api_key=$querySecret"
        val plainTarget = "http://api.example.com/$botToken/downgraded?api_key=$querySecret"
        val downgradeTransport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.FOUND)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(Headers.builder().add(HttpHeaderName.LOCATION, plainTarget).build())
                    .build()
            }
        val downgradeEx =
            assertFailsWith<TransportException> {
                HttpPipeline.builder(downgradeTransport).install(Redirect.builder().build()).build()
                    .send(Request.builder().method(Method.GET).url(secureUrl).build())
            }
        assertNoLeak(downgradeEx.message)
        assertNoLeak(downgradeEx.cause?.message)

        val oneShotBody =
            object : RequestBody() {
                override fun mediaType() = null

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: BufferedSink) {
                    sink.writeUtf8(bodySecret)
                }
            }
        val redirect307Transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.TEMPORARY_REDIRECT)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(
                        Headers.builder()
                            .add(HttpHeaderName.LOCATION, "https://api.example.com/$botToken/next")
                            .build(),
                    )
                    .build()
            }
        val oneShotEx =
            assertFailsWith<TransportException> {
                HttpPipeline.builder(redirect307Transport)
                    .install(Redirect.builder().redirectPredicate { true }.build())
                    .build()
                    .send(Request.builder().method(Method.POST).url(secureUrl).body(oneShotBody).build())
            }
        assertNoLeak(oneShotEx.message)
        assertNoLeak(oneShotEx.cause?.message)
    }

    @Test
    fun `Response decode empty-body message names status, method, origin, and type without leaking path or secrets`() {
        val req =
            Request.builder()
                .method(Method.POST)
                .url("https://alice:$userPass@api.example.com:8443/$botToken/items?api_key=$querySecret")
                .body(RequestBody.create("ok"))
                .build()
        val resp =
            Response.builder()
                .request(req)
                .status(Status.NO_CONTENT)
                .protocol(Protocol.HTTP_1_1)
                .build()
        val stubSerde =
            object : org.dexpace.sdk.core.serde.Serde {
                override val mediaType = org.dexpace.sdk.core.http.common.MediaType.APPLICATION_JSON

                override fun <T : Any> encode(
                    value: T,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                    output: java.io.OutputStream,
                ) = throw UnsupportedOperationException()

                override fun <T : Any> decode(
                    input: java.io.InputStream,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                ): T = throw UnsupportedOperationException()
            }

        val ex =
            assertFailsWith<org.dexpace.sdk.core.serde.DeserializationException> {
                resp.decode(stubSerde, org.dexpace.sdk.core.serde.TypeRef.of(String::class.java))
            }
        assertNoLeak(ex.message)
        assertTrue(ex.message.orEmpty().contains("204"), ex.message)
        assertTrue(ex.message.orEmpty().contains("POST https://api.example.com:8443"), ex.message)
        assertTrue(ex.message.orEmpty().contains(String::class.java.name), ex.message)
    }

    private fun assertNoLeak(message: String?) {
        val text = message.orEmpty()
        assertFalse(text.contains(botToken), "message leaked path bot token: $text")
        assertFalse(text.contains(userPass), "message leaked userinfo password: $text")
        assertFalse(text.contains(querySecret), "message leaked query secret: $text")
        assertFalse(text.contains(bodySecret), "message leaked body secret: $text")
    }
}
