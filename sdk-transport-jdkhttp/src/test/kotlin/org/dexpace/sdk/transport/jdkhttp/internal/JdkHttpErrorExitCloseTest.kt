/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.NetworkException
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Optional
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Delayed
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLSession
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Verifies error-exit close suppression and [VirtualMachineError] promotion in
 * [IdleTimeoutInputStream] and [bridgeAsyncResponse].
 */
class JdkHttpErrorExitCloseTest {
    @Test
    fun `IdleTimeoutInputStream attaches close IOException as suppressed and promotes close VirtualMachineError`() {
        val closeIo = IOException("idle close io")
        val ioThrown = runIdleTimeoutCloseFailure(closeIo)
        val netEx = assertIs<NetworkException>(ioThrown)
        assertIs<SocketTimeoutException>(netEx.cause)
        assertTrue(
            netEx.suppressed.any { it === closeIo },
            "expected close IOException suppressed on $netEx, got ${netEx.suppressed.toList()}",
        )

        val closeOom = OutOfMemoryError("idle close oom")
        val vmeThrown = runIdleTimeoutCloseFailure(closeOom)
        assertSame(closeOom, vmeThrown)
        assertTrue(
            vmeThrown.suppressed.any { it is NetworkException && it.cause is SocketTimeoutException },
            "expected timeout NetworkException suppressed on $vmeThrown, got ${vmeThrown.suppressed.toList()}",
        )
    }

    @Test
    fun `AsyncResponseBridge attaches close IOException and promotes close VirtualMachineError on cancelled call`() {
        val closeIo = IOException("bridge close io")
        val ioCloses = AtomicInteger(0)
        val ioResult =
            bridgeCancelledCallResponse(
                bodyStream = throwingInputStream(ioCloses, closeIo),
            )
        val ioCause = awaitFailure(ioResult)
        assertIs<InterruptedIOException>(ioCause)
        assertTrue(
            ioCause.suppressed.any { it === closeIo },
            "expected close IOException suppressed on $ioCause, got ${ioCause.suppressed.toList()}",
        )
        assertEquals(1, ioCloses.get())

        val closeOom = OutOfMemoryError("bridge close oom")
        val vmeCloses = AtomicInteger(0)
        val vmeResult =
            bridgeCancelledCallResponse(
                bodyStream = throwingInputStream(vmeCloses, closeOom),
            )
        val vmeCause = awaitFailure(vmeResult)
        assertSame(closeOom, vmeCause)
        assertTrue(
            vmeCause.suppressed.any { it is InterruptedIOException },
            "expected cancellation InterruptedIOException suppressed on $vmeCause, got ${vmeCause.suppressed.toList()}",
        )
        assertEquals(1, vmeCloses.get())
    }

    @Test
    fun `AsyncResponseBridge discards late response via closeQuietly when result is already done`() {
        val closeIo = IOException("discard close io")
        val closes = AtomicInteger(0)
        val inFlight = CompletableFuture<HttpResponse<InputStream>>()
        val result =
            bridgeAsyncResponse(inFlight, cancelledCall(), supportsNativeCancel = false) {
                error("adapt must not run when result is already settled")
            }
        result.cancel(true)
        inFlight.complete(fakeJdkResponse(throwingInputStream(closes, closeIo)))

        assertTrue(result.isCancelled)
        assertEquals(1, closes.get())
    }

    // ---- Helpers -----------------------------------------------------------------------------

    private fun runIdleTimeoutCloseFailure(readerCloseError: Throwable): Throwable {
        val clockNanos = AtomicLong(1_000_000L)
        val timeoutNanos = TimeUnit.MILLISECONDS.toNanos(50)
        val capturedTask = AtomicReference<Runnable>()
        val closeCalls = AtomicInteger(0)
        val delegate =
            object : InputStream() {
                override fun available(): Int = 0

                override fun read(): Int {
                    // Simulate the watchdog firing after the idle timeout elapses while read blocks.
                    clockNanos.addAndGet(timeoutNanos + 1L)
                    checkNotNull(capturedTask.get()).run()
                    throw IOException("stream closed by idle watchdog")
                }

                override fun close() {
                    // First close runs on the watchdog timer thread via closeQuietly; throw the
                    // error under test on the reader thread's error-exit closeSuppressing call.
                    if (closeCalls.incrementAndGet() >= 2) {
                        throw readerCloseError
                    }
                }
            }
        val stream =
            IdleTimeoutInputStream(
                delegate = delegate,
                timeoutNanos = timeoutNanos,
                scheduler = CapturingOnceScheduler(capturedTask),
                nanoTime = clockNanos::get,
            )
        val thrown = assertFailsWith<Throwable> { stream.read() }
        assertEquals(2, closeCalls.get())
        return thrown
    }

    private fun bridgeCancelledCallResponse(bodyStream: InputStream): CompletableFuture<Response> {
        val call = cancelledCall()
        val inFlight = CompletableFuture<HttpResponse<InputStream>>()
        val result =
            bridgeAsyncResponse(inFlight, call, supportsNativeCancel = false) {
                error("adapt must not run on a cancelled call")
            }
        inFlight.complete(fakeJdkResponse(bodyStream))
        return result
    }

    private fun cancelledCall(): Call {
        val captured = AtomicReference<Call>()
        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = error("unused")

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    captured.set(call)
                    return CompletableFuture()
                }
            }
        val pipeline = HttpPipeline.builder(transport).build()
        val req = Request.builder().url("https://api.example.test/cancel").method(Method.GET).build()
        val future = pipeline.sendAsync(req, RequestOptions.EMPTY) { it.run() }
        val call = checkNotNull(captured.get())
        future.cancel(true)
        assertTrue(call.isCancelled, "expected captured call to be cancelled")
        return call
    }

    private fun throwingInputStream(
        closes: AtomicInteger,
        closeError: Throwable,
    ): InputStream =
        object : InputStream() {
            override fun read(): Int = -1

            override fun close() {
                closes.incrementAndGet()
                throw closeError
            }
        }

    private fun fakeJdkResponse(bodyStream: InputStream): HttpResponse<InputStream> =
        object : HttpResponse<InputStream> {
            override fun statusCode(): Int = SC_OK

            override fun request(): HttpRequest = throw UnsupportedOperationException()

            override fun previousResponse(): Optional<HttpResponse<InputStream>> = Optional.empty()

            override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap<String, List<String>>()) { _, _ -> true }

            override fun body(): InputStream = bodyStream

            override fun sslSession(): Optional<SSLSession> = Optional.empty()

            override fun uri(): URI = URI.create("https://api.example.test/bridge")

            override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1
        }

    private fun awaitFailure(future: CompletableFuture<*>): Throwable {
        val ex =
            assertFailsWith<ExecutionException> {
                future.get(AWAIT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
        return checkNotNull(ex.cause)
    }

    private class CapturingOnceScheduler(
        private val captured: AtomicReference<Runnable>,
    ) : ScheduledExecutorService {
        override fun schedule(
            command: Runnable,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> {
            captured.set(command)
            return NoOpScheduledFuture
        }

        override fun <V : Any?> schedule(
            callable: Callable<V>,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<V> = throw UnsupportedOperationException()

        override fun scheduleAtFixedRate(
            command: Runnable,
            initialDelay: Long,
            period: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = throw UnsupportedOperationException()

        override fun scheduleWithFixedDelay(
            command: Runnable,
            initialDelay: Long,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = throw UnsupportedOperationException()

        override fun shutdown() = Unit

        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

        override fun isShutdown(): Boolean = false

        override fun isTerminated(): Boolean = false

        override fun awaitTermination(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = true

        override fun <T : Any?> submit(task: Callable<T>): Future<T> = throw UnsupportedOperationException()

        override fun <T : Any?> submit(
            task: Runnable,
            result: T,
        ): Future<T> = throw UnsupportedOperationException()

        override fun submit(task: Runnable): Future<*> = throw UnsupportedOperationException()

        override fun <T : Any?> invokeAll(tasks: MutableCollection<out Callable<T>>): MutableList<Future<T>> =
            throw UnsupportedOperationException()

        override fun <T : Any?> invokeAll(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): MutableList<Future<T>> = throw UnsupportedOperationException()

        override fun <T : Any?> invokeAny(tasks: MutableCollection<out Callable<T>>): T =
            throw UnsupportedOperationException()

        override fun <T : Any?> invokeAny(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): T = throw UnsupportedOperationException()

        override fun execute(command: Runnable) = throw UnsupportedOperationException()
    }

    private object NoOpScheduledFuture : ScheduledFuture<Any?> {
        override fun getDelay(unit: TimeUnit): Long = 0L

        override fun compareTo(other: Delayed?): Int = 0

        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

        override fun isCancelled(): Boolean = false

        override fun isDone(): Boolean = false

        override fun get(): Any? = null

        override fun get(
            timeout: Long,
            unit: TimeUnit,
        ): Any? = null
    }

    private companion object {
        private const val SC_OK = 200
        private const val AWAIT_TIMEOUT_SECONDS = 5L
    }
}
