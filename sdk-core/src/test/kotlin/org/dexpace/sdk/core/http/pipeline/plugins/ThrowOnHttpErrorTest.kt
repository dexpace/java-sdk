/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.TestExecutors.forEachDriver
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.ClientErrorException
import org.dexpace.sdk.core.http.response.exception.HttpException
import org.dexpace.sdk.core.http.response.exception.NotFoundException
import org.dexpace.sdk.core.http.response.exception.RetryClassifiable
import org.dexpace.sdk.core.http.response.exception.ServerErrorException
import org.dexpace.sdk.core.http.response.exception.ServiceUnavailableException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.okio.OkioIoProvider
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for the [HttpErrorMapping] built-in CALL plugin (SD-68, PIPE-37, BODY-30, BODY-31).
 *
 * Covers 4xx/5xx exception mapping and error-body buffering, pass-through of 2xx and unfollowed
 * 3xx responses, and interaction with [Retry] and [Redirect] so intermediate hops and recovered
 * attempts are not preempted. Every behavioural assertion runs through both the blocking (`send`)
 * and asynchronous (`sendAsync`) drivers.
 */
class ThrowOnHttpErrorTest {
    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun getRequest(url: String = "https://api.example.com/thing"): Request =
        Request.builder()
            .method(Method.GET)
            .url(url)
            .build()

    @Test
    fun `404 throws NotFoundException with readable buffered body and closes original body`() {
        val json = """{"error":"missing"}"""
        forEachDriver { send, label ->
            val original = CloseCountingResponseBody.ofText(json, MediaType.parse("application/json"))
            val transport =
                FakeHttpTransport(nonBlocking = true).respond { req, _ ->
                    Response.builder()
                        .request(req)
                        .status(org.dexpace.sdk.core.http.response.Status.NOT_FOUND)
                        .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                        .body(original)
                        .build()
                }
            val pipeline = HttpPipeline.builder(transport).install(HttpErrorMapping.INSTANCE).build()

            val ex =
                assertFailsWith<NotFoundException>("[$label]") {
                    send(pipeline, getRequest())
                }
            assertEquals(404, ex.status.code, "[$label]")
            // bufferErrorBody closes the body via `use` and Engine.runPositionWithPostHooks also closes
            // the held Response on the escaping HttpException; Response.close() is idempotent.
            assertTrue(original.closeCount >= 1, "[$label] original transport body must be closed")

            val snapshot = assertNotNull(ex.peekBody(), "[$label] buffered body must be snapshot-able")
            assertEquals(json, String(snapshot, Charsets.UTF_8), "[$label]")
            val body = assertNotNull(ex.body, "[$label] mapped exception must carry the error body")
            assertEquals(json, body.source().use { it.readUtf8() }, "[$label]")
        }
    }

    @Test
    fun `503 maps to a RetryClassifiable ServiceUnavailableException with readable error body`() {
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(nonBlocking = true).enqueue { status(503).body("unavailable") }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(HttpErrorMapping.INSTANCE)
                    .build()

            val ex =
                assertFailsWith<HttpException>("[$label]") {
                    send(pipeline, getRequest())
                }
            assertIs<ServiceUnavailableException>(ex, "[$label]")
            val retryable = assertIs<RetryClassifiable>(ex, "[$label]")
            assertTrue(retryable.isRetryable, "[$label] 503 must surface as retryable")
            assertEquals("unavailable", assertNotNull(ex.body).source().use { it.readUtf8() }, "[$label]")
        }
    }

    @Test
    fun `error response without a body still maps to typed exception`() {
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(nonBlocking = true).enqueue { status(404) }
            val pipeline = HttpPipeline.builder(transport).install(HttpErrorMapping.INSTANCE).build()

            val ex = assertFailsWith<NotFoundException>("[$label]") { send(pipeline, getRequest()) }
            assertEquals(404, ex.status.code, "[$label]")
        }
    }

    @Test
    fun `non-canonical 4xx and 5xx codes map to ClientErrorException and ServerErrorException`() {
        forEachDriver { send, label ->
            val client4xx = FakeHttpTransport(nonBlocking = true).enqueue { status(460) }
            val ex4xx =
                assertFailsWith<ClientErrorException>("[$label]") {
                    HttpPipeline.builder(client4xx)
                        .install(HttpErrorMapping.INSTANCE)
                        .build()
                        .let { send(it, getRequest()) }
                }
            assertEquals(460, ex4xx.status.code, "[$label]")

            val client5xx = FakeHttpTransport(nonBlocking = true).enqueue { status(599) }
            val ex5xx =
                assertFailsWith<ServerErrorException>("[$label]") {
                    HttpPipeline.builder(client5xx)
                        .remove(Retry.ID)
                        .install(HttpErrorMapping.INSTANCE)
                        .build()
                        .let { send(it, getRequest()) }
                }
            assertEquals(599, ex5xx.status.code, "[$label]")
        }
    }

    @Test
    fun `304 and unfollowed 301 are returned untouched with body intact`() {
        forEachDriver { send, label ->
            for (code in listOf(301, 304)) {
                val body = CloseCountingResponseBody.ofText("not-an-error")
                val transport =
                    FakeHttpTransport(nonBlocking = true).respond { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(org.dexpace.sdk.core.http.response.Status.fromCode(code))
                            .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                            .body(body)
                            .build()
                    }
                val pipeline = HttpPipeline.builder(transport).install(HttpErrorMapping.INSTANCE).build()

                val response = send(pipeline, getRequest())
                assertEquals(code, response.status.code, "[$label/$code]")
                assertEquals(0, body.closeCount, "[$label/$code] non-error body must remain open")
                assertEquals("not-an-error", assertNotNull(response.body).source().use { it.readUtf8() })
                response.close()
            }
        }
    }

    @Test
    fun `200 is returned untouched with body intact and readable`() {
        forEachDriver { send, label ->
            val transport =
                FakeHttpTransport(nonBlocking = true).enqueue {
                    status(200).body("hello", MediaType.parse("text/plain"))
                }
            val pipeline = HttpPipeline.builder(transport).install(HttpErrorMapping.INSTANCE).build()

            val response = send(pipeline, getRequest())
            assertEquals(200, response.status.code, "[$label]")
            assertEquals("hello", assertNotNull(response.body).source().use { it.readUtf8() }, "[$label]")
            response.close()
        }
    }

    @Test
    fun `runs at CALL and sees only final 200 when ATTEMPT supersedes a 503`() {
        forEachDriver { send, label ->
            val transport =
                FakeHttpTransport(nonBlocking = true)
                    .enqueue { status(503).body("transient") }
                    .enqueue { status(200).body("recovered") }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(HttpErrorMapping.INSTANCE)
                    .intercept(Position.ATTEMPT) { req, chain ->
                        val first = chain.proceed(req)
                        if (first.status.code == 503) {
                            chain.proceed(req)
                        } else {
                            first
                        }
                    }
                    .build()

            val response = send(pipeline, getRequest())
            assertEquals(200, response.status.code, "[$label]")
            assertEquals(2, transport.requestCount, "[$label]")
            assertEquals("recovered", assertNotNull(response.body).source().use { it.readUtf8() }, "[$label]")
            response.close()
        }
    }

    @Test
    fun `Retry recovering 503 with Retry-After and custom retryable 404 returns 200 without preemption`() {
        forEachDriver { send, label ->
            val clock = org.dexpace.sdk.core.testing.ManualClock()
            val retryEvents = mutableListOf<org.dexpace.sdk.core.http.pipeline.events.RetryScheduled>()
            val sink =
                object : org.dexpace.sdk.core.http.pipeline.events.EventSink {
                    override fun observes(
                        definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<*>,
                    ): Boolean = definition === org.dexpace.sdk.core.http.pipeline.events.CoreEvents.RETRY_SCHEDULED

                    override fun <T : Any> accept(
                        definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<T>,
                        payload: T,
                        callId: Long,
                    ) {
                        if (payload is org.dexpace.sdk.core.http.pipeline.events.RetryScheduled) {
                            retryEvents.add(payload)
                        }
                    }
                }
            val transport =
                FakeHttpTransport(nonBlocking = true)
                    .enqueue { status(503).header("Retry-After", "5").body("unavailable") }
                    .enqueue { status(200).body("recovered") }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .addEventSink(sink)
                    .install(Retry.builder().maxRetries(2).fixedDelay(java.time.Duration.ZERO).build())
                    .install(HttpErrorMapping.INSTANCE)
                    .build()

            send(pipeline, getRequest()).use { response ->
                assertEquals(200, response.status.code, "[$label]")
                assertEquals("recovered", assertNotNull(response.body).source().use { it.readUtf8() }, "[$label]")
            }
            assertEquals(1, retryEvents.size, "[$label] Retry must handle the 503 response directly")
            assertEquals("status:503", retryEvents.single().reason, "[$label] reason must be 503 response, not error")
            assertTrue(retryEvents.single().isServerDirected, "[$label] Retry-After header must be honored")
            assertEquals(java.time.Duration.ofSeconds(5), retryEvents.single().delay, "[$label]")

            // Custom RetryPredicate retrying a 404 response: if HttpErrorMapping were at ATTEMPT,
            // it would throw non-retryable NotFoundException and Retry would never see response 404.
            val t404 = FakeHttpTransport(nonBlocking = true).enqueue { status(404) }.enqueue { status(200).body("ok") }
            val p404 =
                HttpPipeline.builder(t404)
                    .install(
                        Retry.builder()
                            .maxRetries(1)
                            .fixedDelay(java.time.Duration.ZERO)
                            .retryPredicate { ctx -> ctx.response?.status?.code == 404 }
                            .build(),
                    )
                    .install(HttpErrorMapping.INSTANCE)
                    .build()
            send(p404, getRequest()).use { assertEquals(200, it.status.code, "[$label] 404-then-200") }
        }
    }

    @Test
    fun `exhausted Retry 503 throws ServiceUnavailableException and Redirect 301 to 200 returns 200`() {
        forEachDriver { send, label ->
            val tExhausted =
                FakeHttpTransport(nonBlocking = true)
                    .enqueue { status(503).body("still-down") }
                    .enqueue { status(503).body("still-down-2") }
            val pExhausted =
                HttpPipeline.builder(tExhausted)
                    .install(Retry.builder().maxRetries(1).fixedDelay(java.time.Duration.ZERO).build())
                    .install(HttpErrorMapping.INSTANCE)
                    .build()
            val ex = assertFailsWith<ServiceUnavailableException>("[$label]") { send(pExhausted, getRequest()) }
            assertEquals(503, ex.status.code, "[$label]")
            assertEquals("still-down-2", assertNotNull(ex.body).source().use { it.readUtf8() }, "[$label]")

            val tRedirect =
                FakeHttpTransport(nonBlocking = true)
                    .enqueue { status(301).header("Location", "https://api.example.com/final") }
                    .enqueue { status(200).body("landed") }
            val pRedirect = HttpPipeline.builder(tRedirect).install(HttpErrorMapping.INSTANCE).build()
            send(pRedirect, getRequest()).use { resp ->
                assertEquals(200, resp.status.code, "[$label]")
                assertEquals("landed", assertNotNull(resp.body).source().use { it.readUtf8() }, "[$label]")
            }
        }
    }

    @Test
    fun `plugin id is reserved built-in id and create returns singleton`() {
        val plugin = HttpErrorMapping.INSTANCE
        assertEquals("dexpace.http-error-mapping", plugin.id)
        assertEquals(HttpErrorMapping.ID, plugin.id)
        assertSame(plugin, HttpErrorMapping.INSTANCE)
    }
}
