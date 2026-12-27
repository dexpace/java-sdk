/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.testing.withIoProvider
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Optional
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSession
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.dexpace.sdk.core.http.request.Request as SdkRequest

/**
 * Verifies that [ResponseAdapter.adapt] never leaks the response [InputStream] when adaptation
 * throws after the body has been acquired — the close-on-throw guard required for parity with
 * the OkHttp transport. Both the synchronous `execute` and the asynchronous
 * `bridgeAsyncResponse` paths route through `adapt`, so closing in `adapt` covers both.
 */
class ResponseAdapterLeakTest {
    private val logger = ClientLogger("test.ResponseAdapterLeakTest")

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `adapt closes the response body when adaptation throws`() {
        val closed = AtomicBoolean(false)
        val body = TrackingInputStream(ByteArray(0), closed)
        // version() throws inside the adaptation try-block (after body() is acquired), forcing
        // the catch path. This stands in for any real post-body failure (provider missing, OOM
        // while wrapping, builder rejection) without relying on global IoProvider state.
        val response = ThrowingVersionResponse(code = 200, bodyStream = body)
        val adapter = ResponseAdapter(logger)

        val ex =
            assertFails {
                adapter.adapt(simpleRequest(), response)
            }

        assertTrue(ex is IllegalStateException, "the injected failure must propagate, got ${ex::class}")
        assertTrue(closed.get(), "response InputStream must be closed when adaptation throws")
    }

    @Test
    fun `adapt closes the SDK body, not only the stream, when adaptation fails after creating it`() {
        // Closing only the InputStream would release the connection but skip the SDK body's own
        // close, leaving its bookkeeping (such as the opt-in leak tracker) unsettled. A source that
        // counts its own close tells the two apart: only the body's close reaches it.
        val sourceCloses = AtomicInteger()
        val countingSourceCloses =
            object : IoProvider by OkioIoProvider {
                override fun source(input: InputStream): BufferedSource {
                    val delegate = OkioIoProvider.source(input)
                    return object : BufferedSource by delegate {
                        override fun close() {
                            sourceCloses.incrementAndGet()
                            delegate.close()
                        }
                    }
                }
            }
        val closed = AtomicBoolean(false)
        val response = ThrowingVersionResponse(code = 200, bodyStream = TrackingInputStream(ByteArray(0), closed))

        val ex =
            withIoProvider(countingSourceCloses) {
                assertFails { ResponseAdapter(logger).adapt(simpleRequest(), response) }
            }

        assertTrue(ex is IllegalStateException, "the injected failure must propagate, got ${ex::class}")
        assertEquals(1, sourceCloses.get(), "the SDK body's own close must run, releasing its source")
        assertTrue(closed.get(), "the response InputStream must end up closed")
    }

    @Test
    fun `adapt keeps the original failure and still closes the stream when the SDK body's close throws`() {
        // The SDK body's close fails before it reaches the stream, so only the adapter's own native
        // close in its `finally` can release the stream.
        val closeFailure = IOException("close failed")
        val sourceCloses = AtomicInteger()
        val failingSourceClose =
            object : IoProvider by OkioIoProvider {
                override fun source(input: InputStream): BufferedSource {
                    val delegate = OkioIoProvider.source(input)
                    return object : BufferedSource by delegate {
                        override fun close() {
                            sourceCloses.incrementAndGet()
                            throw closeFailure
                        }
                    }
                }
            }
        val closed = AtomicBoolean(false)
        val response = ThrowingVersionResponse(code = 200, bodyStream = TrackingInputStream(ByteArray(0), closed))

        val ex =
            withIoProvider(failingSourceClose) {
                assertFails { ResponseAdapter(logger).adapt(simpleRequest(), response) }
            }

        assertTrue(ex is IllegalStateException, "the original failure must propagate, got ${ex::class}")
        assertEquals(1, sourceCloses.get(), "the SDK body's own close must have run")
        assertTrue(
            ex.suppressed.any { it === closeFailure },
            "the body's close failure must ride along as suppressed, got ${ex.suppressed.toList()}",
        )
        assertTrue(closed.get(), "the native close must still release the stream after the body's close failed")
    }

    @Test
    fun `adapt attaches a failure to close the response stream to the original failure`() {
        // The SDK body's close succeeds without reaching the stream, so the stream's failing close
        // can only come from the adapter's own native close.
        val sourceCloses = AtomicInteger()
        val sourceLeavesStreamOpen =
            object : IoProvider by OkioIoProvider {
                override fun source(input: InputStream): BufferedSource {
                    val delegate = OkioIoProvider.source(input)
                    return object : BufferedSource by delegate {
                        override fun close() {
                            sourceCloses.incrementAndGet()
                        }
                    }
                }
            }
        val nativeFailure = IOException("stream close failed")
        val nativeCloses = AtomicInteger()
        val failingStream =
            object : InputStream() {
                override fun read(): Int = -1

                override fun close() {
                    nativeCloses.incrementAndGet()
                    throw nativeFailure
                }
            }
        val response = ThrowingVersionResponse(code = 200, bodyStream = failingStream)

        val ex =
            withIoProvider(sourceLeavesStreamOpen) {
                assertFails { ResponseAdapter(logger).adapt(simpleRequest(), response) }
            }

        assertTrue(ex is IllegalStateException, "the original failure must propagate, got ${ex::class}")
        assertEquals(1, sourceCloses.get(), "the SDK body's own close must have run")
        assertEquals(1, nativeCloses.get(), "the adapter must close the response stream itself")
        assertEquals(
            listOf<Throwable>(nativeFailure),
            ex.suppressed.toList(),
            "the stream's close failure must ride along as suppressed",
        )
    }

    @Test
    fun `adapt does not close the body on the success path`() {
        val closed = AtomicBoolean(false)
        val body = TrackingInputStream("payload".toByteArray(), closed)
        val response = OkResponse(code = 200, bodyStream = body)
        val adapter = ResponseAdapter(logger)

        val sdkResponse = adapter.adapt(simpleRequest(), response)

        // On success the body is owned by the SDK response; it must stay open until the caller
        // closes the SDK response.
        assertTrue(!closed.get(), "body must remain open on the success path")
        sdkResponse.close()
        assertTrue(closed.get(), "closing the SDK response must cascade-close the body")
    }

    @Test
    fun `adapt drops a malformed inbound response header instead of failing the response`() {
        // A server (notably over HTTP/2) can send a header value the JDK client parses leniently
        // but the SDK model layer rejects. Adaptation must drop that one header and still surface
        // the response — the outbound injection guard does not apply to a received response. DEL
        // (0x7F) is rejected by the model layer yet survives lenient inbound parsing.
        val del = 127.toChar()
        val closed = AtomicBoolean(false)
        val body = TrackingInputStream("ok".toByteArray(), closed)
        val response =
            HeaderResponse(
                code = 200,
                bodyStream = body,
                headerMap =
                    mapOf(
                        "X-Good" to listOf("fine"),
                        "X-Bad" to listOf("a" + del + "b"),
                    ),
            )
        val adapter = ResponseAdapter(logger)

        val sdkResponse = adapter.adapt(simpleRequest(), response)

        assertEquals("fine", sdkResponse.headers.get("X-Good"), "well-formed inbound header must survive")
        assertNull(sdkResponse.headers.get("X-Bad"), "malformed inbound header must be dropped, not throw")
        sdkResponse.close()
    }

    private fun simpleRequest(): SdkRequest =
        SdkRequest.builder()
            .method(Method.GET)
            .url(URL("http://example.test/leak"))
            .build()

    /** [InputStream] that flips [closed] on `close()`, so a leak shows up as `closed == false`. */
    private class TrackingInputStream(
        bytes: ByteArray,
        private val closed: AtomicBoolean,
    ) : InputStream() {
        private val delegate = ByteArrayInputStream(bytes)

        override fun read(): Int = delegate.read()

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = delegate.read(b, off, len)

        override fun close() {
            closed.set(true)
            delegate.close()
        }
    }

    /** Minimal [HttpResponse] whose `version()` throws, to drive the adaptation catch path. */
    private class ThrowingVersionResponse(
        private val code: Int,
        private val bodyStream: InputStream,
    ) : BaseResponse() {
        override fun statusCode(): Int = code

        override fun body(): InputStream = bodyStream

        override fun version(): HttpClient.Version = throw IllegalStateException("injected version() failure")
    }

    /** Minimal successful [HttpResponse]. */
    private class OkResponse(
        private val code: Int,
        private val bodyStream: InputStream,
    ) : BaseResponse() {
        override fun statusCode(): Int = code

        override fun body(): InputStream = bodyStream

        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1
    }

    /** Successful [HttpResponse] carrying caller-supplied headers, to drive the inbound-drop path. */
    private class HeaderResponse(
        private val code: Int,
        private val bodyStream: InputStream,
        private val headerMap: Map<String, List<String>>,
    ) : BaseResponse() {
        override fun statusCode(): Int = code

        override fun body(): InputStream = bodyStream

        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1

        override fun headers(): HttpHeaders = HttpHeaders.of(headerMap) { _, _ -> true }
    }

    /**
     * Shared abstract base supplying inert implementations of the [HttpResponse] members the
     * adapter never consults, so the concrete fakes only override what each test needs.
     */
    private abstract class BaseResponse : HttpResponse<InputStream> {
        override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap<String, List<String>>()) { _, _ -> true }

        override fun request(): HttpRequest = HttpRequest.newBuilder(URI.create("http://example.test/leak")).build()

        override fun previousResponse(): Optional<HttpResponse<InputStream>> = Optional.empty()

        override fun sslSession(): Optional<SSLSession> = Optional.empty()

        override fun uri(): URI = URI.create("http://example.test/leak")
    }
}
