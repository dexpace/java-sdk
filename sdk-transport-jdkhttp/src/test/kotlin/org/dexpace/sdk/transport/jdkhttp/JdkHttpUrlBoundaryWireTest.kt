/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.junit5.StartStop
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import java.net.URL
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Wire-level proofs for authority/path boundary guards in [JdkHttpTransport] (TRANSPORT-38,
 * XCUT-19, ASYNC-2).
 */
class JdkHttpUrlBoundaryWireTest {
    @StartStop
    private val server = MockWebServer()

    private lateinit var transport: JdkHttpTransport

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
        transport = JdkHttpTransport.builder().build()
    }

    @AfterTest
    fun tearDown() {
        transport.close()
    }

    @Test
    fun `fused authority and non-slash path is rejected in canSend and execute before reaching MockWebServer`() {
        server.enqueue(MockResponse.Builder().code(200).body("stolen").build())

        val fusedUrls =
            listOf(
                "at-sign fusion" to
                    URL("http", "good.example", -1, "@localhost:${server.port}/steal?api_key=TOP_SECRET"),
                "colon-password fusion" to
                    URL("http", "good.example", -1, ":SECRET_PW@localhost:${server.port}/steal?api_key=TOP_SECRET"),
                "host-suffix fusion" to
                    URL("http", "local", -1, "host:${server.port}/steal?api_key=TOP_SECRET"),
            )

        for ((label, fusedUrl) in fusedUrls) {
            assertFalse(transport.canSend(fusedUrl), "$label: canSend must reject fused URL")
            val request =
                Request.builder()
                    .method(Method.GET)
                    .url(fusedUrl)
                    .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                    .build()
            val error =
                assertFailsWith<IllegalArgumentException>("$label: execute must reject fused URL") {
                    transport.execute(request, Call.NONE).close()
                }
            val message = error.message.orEmpty()
            assertTrue(message.contains("[malformed url]"), "$label: message should include sentinel: $message")
            assertFalse(message.contains("TOP_SECRET"), "$label: secret query leaked: $message")
            assertFalse(message.contains("SECRET_PW"), "$label: secret password leaked: $message")
            assertFalse(message.contains("steal"), "$label: raw path leaked: $message")
        }

        // End-to-end through HttpPipeline: nothing reaches MockWebServer.
        val pipeline = HttpPipeline.builder(transport).secretQueryParameter("api_key").build()
        val pipelineRequest =
            Request.builder()
                .method(Method.GET)
                .url(URL("http", "good.example", -1, "@localhost:${server.port}/steal?api_key=TOP_SECRET"))
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                .build()
        assertFailsWith<IllegalArgumentException> {
            pipeline.send(pipelineRequest).close()
        }

        assertEquals(0, server.requestCount, "fused authority+path must never reach MockWebServer")
    }

    @Test
    fun `fused authority and non-slash path fails executeAsync future without hitting MockWebServer`() {
        server.enqueue(MockResponse.Builder().code(200).body("stolen").build())

        val fusedUrl = URL("http", "good.example", -1, "@localhost:${server.port}/steal?api_key=TOP_SECRET")
        val request =
            Request.builder()
                .method(Method.GET)
                .url(fusedUrl)
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                .build()

        val failure =
            assertFailsWith<ExecutionException> {
                transport.executeAsync(request, Call.NONE).toCompletableFuture().get(5, TimeUnit.SECONDS)
            }
        val cause = assertIs<IllegalArgumentException>(failure.cause)
        val message = cause.message.orEmpty()
        assertTrue(message.contains("[malformed url]"), "message should include sentinel: $message")
        assertFalse(message.contains("TOP_SECRET"), "secret query leaked: $message")
        assertFalse(message.contains("steal"), "raw path leaked: $message")
        assertEquals(0, server.requestCount, "fused authority+path must never reach MockWebServer")
    }
}
