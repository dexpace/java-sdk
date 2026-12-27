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
import okio.Source
import okio.Timeout
import okio.buffer
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.testing.withIoProvider
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import okhttp3.Request as OkRequest
import okio.BufferedSource as OkioBufferedSource
import org.dexpace.sdk.core.http.request.Request as SdkRequest
import org.dexpace.sdk.core.io.BufferedSource as SdkBufferedSource

/**
 * Verifies that the body stream [ResponseAdapter] hands the [IoProvider] turns OkHttp's raw
 * [SocketTimeoutException] into a retryable [NetworkException] on each of its read methods
 * (TRANSPORT-37). The provider decides how it reads the stream, so a single-byte read must
 * translate a timeout as the array read does.
 */
class ResponseAdapterReadTimeoutTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `a body read timeout surfaces as NetworkException from the single-byte and the array read`() {
        val handed = AtomicReference<InputStream>()
        val capturing =
            object : IoProvider by OkioIoProvider {
                override fun source(input: InputStream): SdkBufferedSource {
                    handed.set(input)
                    return OkioIoProvider.source(input)
                }
            }
        val adapted =
            withIoProvider(capturing) {
                ResponseAdapter(ClientLogger("test.ResponseAdapterReadTimeoutTest")).adapt(request(), okResponse())
            }

        adapted.use {
            val stream = requireNotNull(handed.get()) { "adapt must hand the body stream to the provider" }
            val single = assertFailsWith<NetworkException> { stream.read() }
            assertIs<SocketTimeoutException>(single.cause)
            val array = assertFailsWith<NetworkException> { stream.read(ByteArray(BYTES), 0, BYTES) }
            assertIs<SocketTimeoutException>(array.cause)
        }
    }

    private fun okResponse(): Response =
        Response.Builder()
            .request(OkRequest.Builder().url("http://example.test/read-timeout").build())
            .protocol(Protocol.HTTP_1_1)
            .code(200)
            .message("OK")
            .body(TimingOutBody())
            .build()

    private fun request(): SdkRequest =
        SdkRequest.builder()
            .method(Method.GET)
            .url(URL("http://example.test/read-timeout"))
            .build()

    /** An OkHttp body whose every read fails as OkHttp's own read timeout does. */
    private class TimingOutBody : ResponseBody() {
        private val source =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long = throw SocketTimeoutException("timeout")

                override fun timeout(): Timeout = Timeout.NONE

                override fun close() = Unit
            }.buffer()

        override fun contentType(): MediaType? = null

        override fun contentLength(): Long = -1L

        override fun source(): OkioBufferedSource = source
    }

    private companion object {
        private const val BYTES = 8
    }
}
