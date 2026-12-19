/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import mockwebserver3.MockResponse
import okhttp3.Dns
import okhttp3.OkHttpClient
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.io.OkioIoProvider
import org.dexpace.sdk.plugin.testing.HttpTransportContract
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.InterruptedIOException
import java.net.InetAddress
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * Runs [HttpTransportContract] against [OkHttpTransport] plus OkHttp-specific SD-30 tests
 * (post-return watchdog fire and OkHttp 5 fast-fallback connect [InterruptedException]).
 */
class OkHttpTransportContractTest : HttpTransportContract() {
    @BeforeEach
    fun installIoProvider() {
        Io.installProvider(OkioIoProvider)
    }

    override fun managedTransport(readTimeout: Duration?): HttpTransport {
        val builder = OkHttpTransport.builder()
        if (readTimeout != null) {
            builder.readTimeout(readTimeout)
        }
        return builder.build()
    }

    override fun byoTransport(): HttpTransport = OkHttpTransport.create(OkHttpClient())

    override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport =
        OkHttpTransport.builder().proxy(proxy).build()

    override fun deliveriesOnDroppedConnection(method: Method): Int = 1

    override fun expectedRejectedProbeUrls(port: Int): Set<String> =
        setOf(
            "ftp://example.invalid/",
            "http://[fe80::1%25lo]:$port/",
            "http://${"a".repeat(64)}.invalid:$port/",
            "http://localhost:65536/",
        )

    /**
     * Direct call of the post-`exit()` step (SD-30, §6.3): when the header watchdog fired after
     * `okCall.execute()` returned headers, the response is closed once and the attempt fails with
     * retryable [NetworkException].
     */
    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    fun watchdogFiredAfterExecuteReturnClosesResponseAndFailsAttempt() {
        val body = CloseCountingResponseBody("late".toByteArray())
        val failure =
            catchFailure {
                OkHttpTransport.ensureNotTimedOutAfterHeaders(body, timedOut = true, call = Call.NONE)
            }
        assertEquals(1, body.closeCount, "response must be closed once when watchdog fired after execute returned")
        assertInstanceOf(NetworkException::class.java, failure)
        assertTrue((failure as NetworkException).isRetryable)
    }

    /**
     * Exercises OkHttp 5's fast-fallback connect throwing raw [InterruptedException] with the
     * interrupt flag cleared (#564, SD-30): interrupting the thread inside `Dns.lookup` (after
     * `TransportFailures.checkBeforeSend` has passed) causes OkHttp's connect to throw
     * [InterruptedException], which [OkHttpTransport.execute] must classify into
     * [InterruptedIOException] and restore the thread's interrupt flag.
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun connectInterruptedExceptionIsClassifiedAndRestoresInterruptFlag() {
        server.enqueue(MockResponse.Builder().code(200).body("never").build())
        val interruptingDns =
            Dns { hostname ->
                Thread.currentThread().interrupt()
                Dns.SYSTEM.lookup(hostname).ifEmpty { listOf(InetAddress.getLoopbackAddress()) }
            }
        val byo = OkHttpClient.Builder().dns(interruptingDns).build()
        try {
            OkHttpTransport.create(byo).use { transport ->
                val req = Request.builder().method(Method.GET).url(server.url("/connect-int").toUrl()).build()
                try {
                    val failure = catchFailure { transport.execute(req, Call.NONE).close() }
                    assertInstanceOf(
                        InterruptedIOException::class.java,
                        failure,
                        "OkHttp connect InterruptedException must surface as InterruptedIOException, got $failure",
                    )
                    assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must be restored")
                } finally {
                    Thread.interrupted()
                }
            }
        } finally {
            byo.dispatcher.executorService.shutdown()
        }
    }
}
