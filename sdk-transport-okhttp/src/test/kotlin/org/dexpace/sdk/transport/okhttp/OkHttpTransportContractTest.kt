/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Authenticator
import okhttp3.Credentials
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs [HttpTransportContract] against [OkHttpTransport] plus OkHttp-specific SD-30 and SD-31 tests
 * (post-return watchdog fire, #564 connect interruption, BYO neutralisation, and CONNECT 407 pin).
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

    /**
     * A BYO [OkHttpClient] with `followRedirects(true)`, `retryOnConnectionFailure(true)`, and an
     * origin [Authenticator] answering Basic 401s has all three disabled by [OkHttpTransport.create]
     * (TRANSPORT-35, SD-31, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun byoClientDisablesRedirectsConnectionRetriesAndOriginAuthenticator() {
        val originAuthCalled = AtomicBoolean(false)
        val byo =
            OkHttpClient.Builder()
                .followRedirects(true)
                .followSslRedirects(true)
                .retryOnConnectionFailure(true)
                .authenticator(
                    Authenticator { _, response ->
                        originAuthCalled.set(true)
                        response.request.newBuilder()
                            .header("Authorization", Credentials.basic("u", "p"))
                            .build()
                    },
                )
                .build()
        try {
            OkHttpTransport.create(byo).use { transport ->
                // 1. 302 returned unfollowed
                server.enqueue(
                    MockResponse.Builder()
                        .code(302)
                        .addHeader("Location", server.url("/next").toString())
                        .build(),
                )
                transport.execute(getRequest("/byo-302"), Call.NONE).use { resp ->
                    assertEquals(302, resp.status.code)
                }
                assertEquals(1, server.requestCount, "BYO client must not follow 302")

                // 2. 401 Basic left unanswered (origin authenticator disabled)
                server.enqueue(
                    MockResponse.Builder()
                        .code(401)
                        .addHeader("WWW-Authenticate", "Basic realm=\"r\"")
                        .build(),
                )
                transport.execute(getRequest("/byo-401"), Call.NONE).use { resp ->
                    assertEquals(401, resp.status.code)
                }
                assertFalse(originAuthCalled.get(), "BYO origin authenticator must not run")
                assertEquals(2, server.requestCount)

                // 3. Dropped pooled connection not retried natively
                server.enqueue(MockResponse.Builder().code(200).body("warm").build())
                transport.execute(getRequest("/byo-warm"), Call.NONE).use { it.body?.string() }
                val beforeDrop = server.requestCount
                server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
                server.enqueue(MockResponse.Builder().code(200).body("should-not-retry").build())
                val failure = catchFailure { transport.execute(getRequest("/byo-drop"), Call.NONE).close() }
                assertInstanceOf(NetworkException::class.java, failure)
                assertEquals(1, server.requestCount - beforeDrop, "BYO client must not retry dropped connection")
            }
        } finally {
            byo.dispatcher.executorService.shutdown()
        }
    }

    /**
     * Pins M18 on OkHttp: an unanswered `CONNECT` 407 from an HTTPS-tunnelling proxy fails with
     * [NetworkException] ("Failed to authenticate with proxy") (§10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun unansweredConnect407FailsWithNetworkException() {
        MockWebServer().use { proxy ->
            proxy.start()
            proxy.enqueue(
                MockResponse.Builder()
                    .code(407)
                    .addHeader("Proxy-Authenticate", "Basic realm=\"proxy\"")
                    .build(),
            )
            val proxyOptions =
                ProxyOptions.builder()
                    .type(ProxyOptions.Type.HTTP)
                    .address(InetSocketAddress(proxy.hostName, proxy.port))
                    .build()
            managedTransportWithProxy(proxyOptions).use { transport ->
                val req = Request.builder().method(Method.GET).url(URL("https://origin.invalid/secret")).build()
                val failure = catchFailure { transport.execute(req, Call.NONE).close() }
                assertInstanceOf(NetworkException::class.java, failure)
                assertTrue((failure as NetworkException).isRetryable)
            }
        }
    }
}
