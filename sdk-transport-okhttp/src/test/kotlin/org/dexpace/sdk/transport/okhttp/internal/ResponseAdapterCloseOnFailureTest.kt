/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.MediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.testing.withIoProvider
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.io.InputStream
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertSame
import okhttp3.Request as OkRequest
import okio.BufferedSource as OkioBufferedSource
import org.dexpace.sdk.core.http.request.Request as SdkRequest
import org.dexpace.sdk.core.io.BufferedSource as SdkBufferedSource

/**
 * Verifies [ResponseAdapter.adapt]'s close-on-failure guard: when adaptation throws, the OkHttp
 * response is released and the original failure propagates, even when releasing it fails too.
 */
class ResponseAdapterCloseOnFailureTest {
    private val logger = ClientLogger("test.ResponseAdapterCloseOnFailureTest")

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `adapt releases the OkHttp response when adaptation fails`() {
        val nativeCloses = AtomicInteger()
        val response = okResponse(CountingBody(nativeCloses, failure = null))
        val sourceFailure = IllegalStateException("injected source failure")

        val ex = withIoProvider(failingSource(sourceFailure)) { assertFails { adapt(response) } }

        assertSame(sourceFailure, ex, "the adaptation failure must propagate")
        assertEquals(1, nativeCloses.get(), "the OkHttp response must be released")
        assertEquals(emptyList<Throwable>(), ex.suppressed.toList(), "a clean release adds nothing")
    }

    @Test
    fun `adapt keeps the original failure when releasing the OkHttp response also fails`() {
        // OkHttp swallows a checked close failure itself but rethrows a runtime one, which must not
        // replace the adaptation failure.
        val nativeFailure = IllegalStateException("native close failed")
        val nativeCloses = AtomicInteger()
        val response = okResponse(CountingBody(nativeCloses, nativeFailure))
        val sourceFailure = IllegalStateException("injected source failure")

        val ex = withIoProvider(failingSource(sourceFailure)) { assertFails { adapt(response) } }

        assertSame(sourceFailure, ex, "the adaptation failure must stay the outcome")
        assertEquals(1, nativeCloses.get(), "the OkHttp response must be released")
        assertEquals(
            listOf<Throwable>(nativeFailure),
            ex.suppressed.toList(),
            "the release failure must ride along as suppressed",
        )
    }

    private fun adapt(response: Response) = ResponseAdapter(logger).adapt(simpleRequest(), response)

    /** A provider whose body-source wrapping throws [failure], failing adaptation after the response is live. */
    private fun failingSource(failure: RuntimeException): IoProvider =
        object : IoProvider by OkioIoProvider {
            override fun source(input: InputStream): SdkBufferedSource = throw failure
        }

    private fun okResponse(body: ResponseBody): Response =
        Response.Builder()
            .request(OkRequest.Builder().url("http://example.test/close").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(body)
            .build()

    private fun simpleRequest(): SdkRequest =
        SdkRequest.builder()
            .method(Method.GET)
            .url(URL("http://example.test/close"))
            .build()

    /** An empty OkHttp body that counts its closes and, when [failure] is set, throws it from each. */
    private class CountingBody(
        private val closes: AtomicInteger,
        private val failure: RuntimeException?,
    ) : ResponseBody() {
        private val source = Buffer()

        override fun contentType(): MediaType? = null

        override fun contentLength(): Long = 0L

        override fun source(): OkioBufferedSource = source

        override fun close() {
            closes.incrementAndGet()
            failure?.let { throw it }
        }
    }
}
