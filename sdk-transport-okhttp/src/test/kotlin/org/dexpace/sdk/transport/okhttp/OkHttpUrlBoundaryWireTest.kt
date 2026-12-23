/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.junit5.StartStop
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import java.io.IOException
import java.net.URL
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Wire-level proofs for authority/path boundary guards and timeout-close exception handling in
 * [OkHttpTransport] (TRANSPORT-38, XCUT-19, PIPE-57).
 */
class OkHttpUrlBoundaryWireTest {
    @StartStop
    private val server = MockWebServer()

    private lateinit var transport: OkHttpTransport

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
        transport = OkHttpTransport.builder().build()
    }

    @AfterTest
    fun tearDown() {
        transport.close()
    }

    @Test
    fun `fused authority and non-slash path is rejected before reaching MockWebServer`() {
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

        // End-to-end through HttpPipeline: even when the fused URL is the initial request, nothing hits the wire.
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
    fun `ensureNotTimedOutAfterHeaders attaches close IOException as suppressed`() {
        val closeError = IOException("close boom")
        val failingCloseable = AutoCloseable { throw closeError }

        val thrown =
            assertFailsWith<NetworkException> {
                OkHttpTransport.ensureNotTimedOutAfterHeaders(failingCloseable, timedOut = true, call = Call.NONE)
            }

        assertEquals(listOf<Throwable>(closeError), thrown.suppressed.toList())
    }

    @Test
    fun `ensureNotTimedOutAfterHeaders promotes VirtualMachineError from close`() {
        val vmError = object : VirtualMachineError("fatal oom") {}
        val failingCloseable = AutoCloseable { throw vmError }

        val thrown =
            assertFailsWith<VirtualMachineError> {
                OkHttpTransport.ensureNotTimedOutAfterHeaders(failingCloseable, timedOut = true, call = Call.NONE)
            }

        assertSame(vmError, thrown)
        assertEquals(1, thrown.suppressed.size)
        assertIs<NetworkException>(thrown.suppressed[0])
    }
}
