/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.BufferedSource
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.UncheckedIOException
import java.net.ConnectException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Optional
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.dexpace.sdk.core.http.request.Request as SdkRequest
import org.dexpace.sdk.core.http.response.Response as SdkResponse

/**
 * Tests for [bridgeAsyncResponse] under SD-32 (#243, #394, #401): runtime-gated cancellation
 * propagation, late-response closure without leaking connections, and unified classification
 * through `TransportFailures.classifyAsync`.
 */
class AsyncResponseBridgeTest {
    @Test
    fun `a failure awaited on an interrupted caller's thread is the caller's interrupt`() {
        for (failure in listOf(
            ConnectException("refused"),
            UncheckedIOException("body", IOException("body")),
            InternalError("Expected entry for streamid: 7"),
        )) {
            Thread.currentThread().interrupt()
            val interrupted = classifyExecutionFailure(ExecutionException(failure), Call.NONE)
            assertTrue(Thread.interrupted(), "the flag is the caller's and must stay set")
            assertIs<InterruptedIOException>(interrupted, "$failure")
            assertEquals(failure.message, interrupted.message)

            assertIs<NetworkException>(classifyExecutionFailure(ExecutionException(failure), Call.NONE), "$failure")
        }
    }

    @Test
    fun `the client's own InternalError is a transport failure that Retry can handle`() {
        val lost = InternalError("Expected entry for streamid: 7")
        val inFlight = CompletableFuture.failedFuture<HttpResponse<InputStream>>(lost)
        val async = bridgeAsyncResponse(inFlight, Call.NONE) { trackingResponse(AtomicBoolean(false)) }

        for (failure in listOf(
            classifyExecutionFailure(ExecutionException(lost), Call.NONE),
            async.handle { _, e -> e }.get(),
        )) {
            assertIs<NetworkException>(failure)
            assertEquals(lost.message, failure.message)
        }
    }

    @Test
    fun `BodyWriteFailure unwraps non-IOException unchanged and keeps non-retryable flags`() {
        val illegalState = IllegalStateException("serializer bug")
        val assertionError = AssertionError("body bug")
        val userInternalError = InternalError("user internal error")
        val uncheckedIo = UncheckedIOException("body unchecked io", IOException("inner"))
        val completionIo = java.util.concurrent.CompletionException("body completion io", IOException("inner"))

        val nonIoFailures =
            listOf<Throwable>(illegalState, assertionError, userInternalError, uncheckedIo, completionIo)
        for (original in nonIoFailures) {
            val wrapped = IOException("jdk wrap", BodyWriteFailure(original, "write failed"))
            val inFlight = CompletableFuture.failedFuture<HttpResponse<InputStream>>(wrapped)
            val async = bridgeAsyncResponse(inFlight, Call.NONE) { trackingResponse(AtomicBoolean(false)) }

            assertSame(original, classifyExecutionFailure(ExecutionException(wrapped), Call.NONE))
            assertSame(original, async.handle { _, e -> e }.get())
        }

        val lengthMismatch =
            NetworkException("fewer than its declared length", isRetryable = false, mayHaveReachedServer = true)
        val mismatchWrapped = IOException("jdk wrap", BodyWriteFailure(lengthMismatch, "write failed"))
        val inFlight = CompletableFuture.failedFuture<HttpResponse<InputStream>>(mismatchWrapped)
        val async = bridgeAsyncResponse(inFlight, Call.NONE) { trackingResponse(AtomicBoolean(false)) }

        for (result in listOf(
            classifyExecutionFailure(ExecutionException(mismatchWrapped), Call.NONE),
            async.handle { _, e -> e }.get(),
        )) {
            val net = assertIs<NetworkException>(result)
            assertSame(lengthMismatch, net)
            assertFalse(net.isRetryable)
            assertTrue(net.mayHaveReachedServer)
        }
    }

    @Test
    fun `normal completion yields the adapted response without closing it`() {
        val inFlight = CompletableFuture<HttpResponse<InputStream>>()
        val closed = AtomicBoolean(false)
        val adapted = trackingResponse(closed)

        val result = bridgeAsyncResponse(inFlight, Call.NONE, supportsNativeCancel = true) { adapted }
        inFlight.complete(fakeJdkResponse())

        assertSame(adapted, result.get(), "consumer must receive the adapted response")
        assertFalse(closed.get(), "the bridge must not close a response the consumer will own")
    }

    @Test
    fun `cancelling the result cancels the in-flight exchange when native cancel is supported`() {
        val inFlight = CompletableFuture<HttpResponse<InputStream>>()
        val result =
            bridgeAsyncResponse(inFlight, Call.NONE, supportsNativeCancel = true) {
                trackingResponse(AtomicBoolean(false))
            }

        result.cancel(true)

        assertTrue(inFlight.isCancelled, "cancelling the returned future must abort the JDK exchange on JDK 16+")
    }

    @Test
    fun `cancelling on JDK 11-15 leaves inFlight uncancelled so the late response is closed`() {
        val inFlight = CompletableFuture<HttpResponse<InputStream>>()
        val bodyClosed = AtomicBoolean(false)
        val result =
            bridgeAsyncResponse(inFlight, Call.NONE, supportsNativeCancel = false) {
                trackingResponse(AtomicBoolean(false))
            }

        result.cancel(true)
        assertFalse(
            inFlight.isCancelled,
            "JDK 11-15 must not cancel the native future before the late response arrives",
        )
        inFlight.complete(fakeJdkResponse(trackingInputStream(bodyClosed)))

        assertTrue(result.isCancelled)
        assertTrue(bodyClosed.get(), "late response body must be closed on arrival")
    }

    @Test
    fun `a response delivered after cancellation is closed to avoid a leak`() {
        val inFlight =
            object : CompletableFuture<HttpResponse<InputStream>>() {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false
            }
        val bodyClosed = AtomicBoolean(false)

        val result =
            bridgeAsyncResponse(inFlight, Call.NONE, supportsNativeCancel = true) {
                trackingResponse(AtomicBoolean(false))
            }
        result.cancel(true)
        inFlight.complete(fakeJdkResponse(trackingInputStream(bodyClosed)))

        assertTrue(result.isCancelled)
        assertTrue(bodyClosed.get(), "a response delivered after cancellation must be closed, not leaked")
    }

    @Test
    fun `an exceptional exchange classifies IOException into retryable NetworkException`() {
        val inFlight = CompletableFuture<HttpResponse<InputStream>>()
        val result =
            bridgeAsyncResponse(inFlight, Call.NONE, supportsNativeCancel = true) {
                error("adapt must not run on a failed exchange")
            }
        val boom = IOException("boom")

        inFlight.completeExceptionally(boom)

        val ex = assertFailsWith<ExecutionException> { result.get() }
        val cause = assertIs<NetworkException>(ex.cause)
        assertSame(boom, cause.cause)
    }

    @Test
    fun `an adapt failure on a delivered response completes the result exceptionally`() {
        val inFlight = CompletableFuture<HttpResponse<InputStream>>()
        val boom = IOException("adapt failed")
        val result = bridgeAsyncResponse(inFlight, Call.NONE, supportsNativeCancel = true) { throw boom }

        inFlight.complete(fakeJdkResponse())

        val ex = assertFailsWith<ExecutionException> { result.get() }
        assertSame(boom, ex.cause, "an adaptation failure must surface to the caller")
    }

    @Test
    fun `a response adapted after the result settled is closed exactly once`() {
        val inFlight = CompletableFuture<HttpResponse<InputStream>>()
        val closes = AtomicInteger()
        val bridged = AtomicReference<CompletableFuture<SdkResponse>>()
        val result =
            bridgeAsyncResponse(inFlight, Call.NONE, supportsNativeCancel = true) {
                // The caller cancels while the response is being adapted, so the adapted response
                // loses the completion race and no caller will receive it (TRANSPORT-9, SEAM-30).
                bridged.get().cancel(true)
                countingResponse(closes)
            }
        bridged.set(result)

        inFlight.complete(fakeJdkResponse())

        assertTrue(result.isCancelled, "the caller's cancel must settle the result")
        assertEquals(1, closes.get(), "the adapted response that lost the race must be closed exactly once")
    }

    // ----------------- Helpers -----------------

    private fun trackingInputStream(closed: AtomicBoolean): InputStream =
        object : InputStream() {
            override fun read(): Int = -1

            override fun close() {
                closed.set(true)
            }
        }

    private fun trackingResponse(closed: AtomicBoolean): SdkResponse = responseClosing { closed.set(true) }

    private fun countingResponse(closes: AtomicInteger): SdkResponse = responseClosing { closes.incrementAndGet() }

    private fun responseClosing(onClose: () -> Unit): SdkResponse =
        SdkResponse.builder()
            .request(
                SdkRequest.builder().url("https://api.example.test/x").method(Method.GET).build(),
            )
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .body(
                object : ResponseBody() {
                    override fun mediaType(): MediaType? = null

                    override fun contentLength(): Long = 0

                    override fun source(): BufferedSource = error("body must not be read in this test")

                    override fun close() {
                        onClose()
                    }
                },
            )
            .build()

    private fun fakeJdkResponse(bodyStream: InputStream = InputStream.nullInputStream()): HttpResponse<InputStream> =
        object : HttpResponse<InputStream> {
            override fun statusCode(): Int = SC_OK

            override fun request(): HttpRequest = throw UnsupportedOperationException()

            override fun previousResponse(): Optional<HttpResponse<InputStream>> = Optional.empty()

            override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap<String, List<String>>()) { _, _ -> true }

            override fun body(): InputStream = bodyStream

            override fun sslSession(): Optional<SSLSession> = Optional.empty()

            override fun uri(): URI = URI.create("https://api.example.test/x")

            override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1
        }

    private companion object {
        private const val SC_OK = 200
    }
}
