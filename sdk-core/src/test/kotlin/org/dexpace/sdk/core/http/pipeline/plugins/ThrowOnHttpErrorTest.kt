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
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.ClientErrorException
import org.dexpace.sdk.core.http.response.exception.HttpException
import org.dexpace.sdk.core.http.response.exception.NotFoundException
import org.dexpace.sdk.core.http.response.exception.Retryable
import org.dexpace.sdk.core.http.response.exception.ServerErrorException
import org.dexpace.sdk.core.http.response.exception.ServiceUnavailableException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import java.util.concurrent.CompletionException
import java.util.concurrent.Executor
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Port of `ThrowOnHttpErrorStepTest` and the `ThrowOnHttpErrorRecoveryTest` mapping/body-buffering
 * rows for the [ThrowOnHttpError] built-in CALL plugin (SD-68, PIPE-37, BODY-30, BODY-31). Every
 * behavioural assertion runs through both the blocking (`send`) and asynchronous (`sendAsync`)
 * drivers.
 *
 * Cross-slot rows requiring `Retry` (503-then-200 under Retry, exhausted 503 under Retry) and
 * `Redirect` (intermediate 301) live in join commit J3.
 */
class ThrowOnHttpErrorTest {
    private val directExecutor = Executor { command -> command.run() }

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun forEachDriver(block: (send: (HttpPipeline, Request) -> Response, label: String) -> Unit) {
        block({ pipeline, req -> pipeline.send(req) }, "sync")
        block(
            { pipeline, req ->
                try {
                    pipeline.sendAsync(req, RequestOptions.EMPTY, directExecutor).join()
                } catch (e: CompletionException) {
                    throw e.cause ?: e
                }
            },
            "async",
        )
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
                FakeHttpTransport(asyncMode = true).respond { req, _ ->
                    Response.builder()
                        .request(req)
                        .status(org.dexpace.sdk.core.http.response.Status.NOT_FOUND)
                        .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                        .body(original)
                        .build()
                }
            val pipeline = HttpPipeline.builder(transport).install(ThrowOnHttpError.create()).build()

            val ex =
                assertFailsWith<NotFoundException>("[$label]") {
                    send(pipeline, getRequest())
                }
            assertEquals(404, ex.status.code, "[$label]")
            // bufferErrorBody closes the body via `use` and Engine.runPositionWithAfter also closes
            // the held Response on the escaping HttpException; Response.close() is idempotent.
            assertTrue(original.closeCount >= 1, "[$label] original transport body must be closed")

            val snapshot = assertNotNull(ex.bodySnapshot(), "[$label] buffered body must be snapshot-able")
            assertEquals(json, String(snapshot, Charsets.UTF_8), "[$label]")
            val body = assertNotNull(ex.body, "[$label] mapped exception must carry the error body")
            assertEquals(json, body.source().use { it.readUtf8() }, "[$label]")
        }
    }

    @Test
    fun `503 maps to a Retryable ServiceUnavailableException with readable error body`() {
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(asyncMode = true).enqueue { status(503).body("unavailable") }
            val pipeline = HttpPipeline.builder(transport).install(ThrowOnHttpError.create()).build()

            val ex =
                assertFailsWith<HttpException>("[$label]") {
                    send(pipeline, getRequest())
                }
            assertIs<ServiceUnavailableException>(ex, "[$label]")
            val retryable = assertIs<Retryable>(ex, "[$label]")
            assertTrue(retryable.isRetryable, "[$label] 503 must surface as retryable")
            assertEquals("unavailable", assertNotNull(ex.body).source().use { it.readUtf8() }, "[$label]")
        }
    }

    @Test
    fun `error response without a body still maps to typed exception`() {
        forEachDriver { send, label ->
            val transport = FakeHttpTransport(asyncMode = true).enqueue { status(404) }
            val pipeline = HttpPipeline.builder(transport).install(ThrowOnHttpError.create()).build()

            val ex = assertFailsWith<NotFoundException>("[$label]") { send(pipeline, getRequest()) }
            assertEquals(404, ex.status.code, "[$label]")
        }
    }

    @Test
    fun `non-canonical 4xx and 5xx codes map to ClientErrorException and ServerErrorException`() {
        forEachDriver { send, label ->
            val client4xx = FakeHttpTransport(asyncMode = true).enqueue { status(460) }
            val ex4xx =
                assertFailsWith<ClientErrorException>("[$label]") {
                    HttpPipeline.builder(client4xx)
                        .install(ThrowOnHttpError.create())
                        .build()
                        .let { send(it, getRequest()) }
                }
            assertEquals(460, ex4xx.status.code, "[$label]")

            val client5xx = FakeHttpTransport(asyncMode = true).enqueue { status(599) }
            val ex5xx =
                assertFailsWith<ServerErrorException>("[$label]") {
                    HttpPipeline.builder(client5xx)
                        .install(ThrowOnHttpError.create())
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
                    FakeHttpTransport(asyncMode = true).respond { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(org.dexpace.sdk.core.http.response.Status.fromCode(code))
                            .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                            .body(body)
                            .build()
                    }
                val pipeline = HttpPipeline.builder(transport).install(ThrowOnHttpError.create()).build()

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
                FakeHttpTransport(asyncMode = true).enqueue {
                    status(200).body("hello", MediaType.parse("text/plain"))
                }
            val pipeline = HttpPipeline.builder(transport).install(ThrowOnHttpError.create()).build()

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
                FakeHttpTransport(asyncMode = true)
                    .enqueue { status(503).body("transient") }
                    .enqueue { status(200).body("recovered") }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(ThrowOnHttpError.create())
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
            assertEquals(2, transport.callCount, "[$label]")
            assertEquals("recovered", assertNotNull(response.body).source().use { it.readUtf8() }, "[$label]")
            response.close()
        }
    }

    @Test
    fun `plugin id is reserved built-in id and create returns singleton`() {
        val plugin = ThrowOnHttpError.create()
        assertEquals("dexpace.throw-on-http-error", plugin.id)
        assertEquals(ThrowOnHttpError.ID, plugin.id)
        assertSame(plugin, ThrowOnHttpError.create())
    }
}
