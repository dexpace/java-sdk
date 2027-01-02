/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.BufferedSink
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.awaitCondition
import org.dexpace.sdk.plugin.testing.HttpTransportContract
import org.dexpace.sdk.transport.jdkhttp.internal.DrainOnCloseBodySubscriber
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.Authenticator
import java.net.CookieHandler
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Optional
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Flow
import java.util.concurrent.ForkJoinPool
import java.util.concurrent.Future
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import javax.net.ssl.SSLSession
import org.dexpace.sdk.core.io.BufferedSink as SdkBufferedSink

/**
 * Runs [HttpTransportContract] against [JdkHttpTransport] on JDK 11 (`test`) and JDK 21
 * (`testOnJdk21`), plus JDK-specific TRANSPORT-21, SD-31 (#563), SD-104, and M18 pins (§10.3).
 *
 * Native redirect following is rejected by [JdkHttpTransport.create] under SD-31
 * (`byoClientWithRedirectsIsRejected`); `JdkRequestBodyAdapter` replay and one-shot refusal are covered
 * by the 407 proxy-auth tests in `JdkHttpTransportTest`.
 */
class JdkHttpTransportContractTest : HttpTransportContract() {
    override val isNonBlockingTransport: Boolean = true

    override val rejectsNonUriUrls: Boolean = true

    override val supportsNativeAbortBeforeHeaders: Boolean = Runtime.version().feature() >= 16

    override fun managedTransport(readTimeout: Duration?): HttpTransport {
        val builder = JdkHttpTransport.builder()
        if (readTimeout != null) {
            builder.readTimeout(readTimeout)
        }
        return builder.build()
    }

    override fun unmanagedClientTransport(): HttpTransport =
        JdkHttpTransport.create(
            HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .build(),
        )

    override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport =
        JdkHttpTransport.builder().proxy(proxy).build()

    override fun expectedRequestsOnDroppedConnection(method: Method): Int = if (method == Method.GET) 2 else 1

    override fun expectedRejectedProbeUrls(port: Int): Set<String> =
        setOf(
            "ftp://example.invalid/",
            "http://my_host.invalid:$port/",
            "http://ex%61mple.invalid:$port/",
            "http://bücher.invalid:$port/",
            "http://localhost:65536/",
        )

    /**
     * An interrupt that lands while a body read blocks surfaces as [InterruptedIOException] with
     * the flag set, with and without the idle read timeout. The JDK's stream reports it as a plain
     * `IOException` from JDK 16 on, which `InterruptibleInputStream` maps; JDK 11's swallows it, so
     * the row runs from JDK 16 (`testOnJdk21` runs it on 21).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun interruptDuringBlockedBodyReadSurfacesAsInterruptedIOException() {
        assumeTrue(Runtime.version().feature() >= 16, "JDK 11's body stream swallows the interrupt")
        for (readTimeout in listOf(null, Duration.ZERO)) {
            val releaseServer = CountDownLatch(1)
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .body(heldChunkBody(releaseServer))
                    .build(),
            )
            try {
                managedTransport(readTimeout).use { transport ->
                    transport.execute(getRequest("/blocked-read"), Call.NONE).use { response ->
                        val body =
                            requireNotNull(response.body) {
                                "readTimeout=$readTimeout: expected non-null response body"
                            }
                        val enteredSecondRead = CountDownLatch(1)
                        val failure = AtomicReference<Throwable?>()
                        val flagAfter = AtomicBoolean()
                        val reader =
                            Thread(
                                {
                                    try {
                                        val source = body.source()
                                        val first = Io.provider.buffer()
                                        source.read(first, 16L)
                                        enteredSecondRead.countDown()
                                        source.readUtf8()
                                    } catch (t: Throwable) {
                                        failure.set(t)
                                    }
                                    flagAfter.set(Thread.currentThread().isInterrupted)
                                },
                                "jdkhttp-blocked-read-$readTimeout",
                            )
                        reader.start()
                        assertTrue(
                            enteredSecondRead.await(10, TimeUnit.SECONDS),
                            "readTimeout=$readTimeout: reader must finish initial chunk and enter blocked read",
                        )
                        // Polling reader.state is required here (#606) because no test hook runs inside
                        // JDK's HttpResponseInputStream.read() once it parks on its blocking queue.
                        awaitCondition(
                            description = "readTimeout=$readTimeout: reader parked in blocked read",
                            timeoutMs = TimeUnit.SECONDS.toMillis(10),
                            pollMillis = 1L,
                        ) {
                            reader.state == Thread.State.WAITING || reader.state == Thread.State.TIMED_WAITING
                        }
                        reader.interrupt()
                        reader.join(TimeUnit.SECONDS.toMillis(10))
                        assertFalse(reader.isAlive, "readTimeout=$readTimeout: reader did not exit after interrupt")
                        assertInstanceOf(
                            InterruptedIOException::class.java,
                            failure.get(),
                            "readTimeout=$readTimeout: got ${failure.get()}",
                        )
                        assertTrue(flagAfter.get(), "readTimeout=$readTimeout: interrupt flag must remain set")
                    }
                }
            } finally {
                releaseServer.countDown()
            }
        }
    }

    /**
     * `CONNECT` is refused by `execute` on the calling thread and returned as an already-failed
     * stage by `executeAsync` (TRANSPORT-21, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun connectRequestRejectedInSyncAndAsyncModes() {
        val req = Request.builder().method(Method.CONNECT).url(server.url("/connect").toUrl()).build()
        managedTransport().use { transport ->
            val syncFailure = expectFailure { transport.execute(req, Call.NONE).close() }
            assertInstanceOf(IllegalArgumentException::class.java, syncFailure)

            val stage = requireNotNull(transport.executeAsync(req, Call.NONE))
            val asyncFailure =
                expectFailure {
                    try {
                        stage.toCompletableFuture().get(5, TimeUnit.SECONDS).close()
                    } catch (e: ExecutionException) {
                        throw e.cause ?: e
                    }
                }
            assertInstanceOf(IllegalArgumentException::class.java, asyncFailure)
        }
    }

    /**
     * A native [HttpClient] whose `sendAsync` throws synchronously causes `execute` to throw on the
     * caller's thread and `executeAsync` to return an already-failed stage without throwing
     * (TRANSPORT-21, #134, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun throwingSendAsyncSurfacesSynchronouslyOnExecuteAndThroughStageOnExecuteAsync() {
        val boom = IllegalStateException("sendAsync refused synchronously")
        val throwingClient = ThrowingSendAsyncHttpClient(boom)
        val req = getRequest("/throw-send-async")
        JdkHttpTransport.create(throwingClient).use { transport ->
            val syncFailure = expectFailure { transport.execute(req, Call.NONE).close() }
            assertEquals(boom, syncFailure)

            val stage = requireNotNull(transport.executeAsync(req, Call.NONE))
            val asyncFailure =
                expectFailure {
                    try {
                        stage.toCompletableFuture().get(5, TimeUnit.SECONDS).close()
                    } catch (e: ExecutionException) {
                        throw e.cause ?: e
                    }
                }
            assertEquals(boom, asyncFailure)
        }
    }

    /**
     * When `sendAsync`'s returned future completes with [java.util.concurrent.CancellationException]
     * on JDK 16+ (as `CompletableFuture.cancel(true)` produces when `onAbort` fires), `execute`
     * maps it to [java.io.InterruptedIOException] instead of leaking unchecked
     * `CancellationException` (SD-32, TRANSPORT-3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun sendAsyncCancellationExceptionMapsToInterruptedIOException() {
        if (!supportsNativeAbortBeforeHeaders) {
            return
        }
        val dispatched = CountDownLatch(1)
        val pendingFuture = CompletableFuture<HttpResponse<java.io.InputStream>>()
        val stubClient = PendingSendAsyncHttpClient(dispatched, pendingFuture)
        val observed = java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val workerDone = CountDownLatch(1)
        val exec = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            JdkHttpTransport.create(stubClient).use { transport ->
                val delegating =
                    HttpTransport { req, call ->
                        val worker =
                            Thread {
                                try {
                                    transport.execute(req, call).close()
                                } catch (t: Throwable) {
                                    observed.set(t)
                                } finally {
                                    workerDone.countDown()
                                }
                            }
                        worker.start()
                        workerDone.await(10, TimeUnit.SECONDS)
                        throw (observed.get() as? java.io.IOException)
                            ?: java.io.IOException("cancelled", observed.get())
                    }
                val pipeline =
                    org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(delegating).executor(exec).build()
                val future = pipeline.sendAsync(getRequest("/cancel-ce"))
                assertTrue(dispatched.await(5, TimeUnit.SECONDS), "sendAsync must be invoked")
                future.cancel(false)
                assertTrue(workerDone.await(5, TimeUnit.SECONDS), "execute must unwind on abort")
                assertInstanceOf(
                    java.io.InterruptedIOException::class.java,
                    observed.get(),
                    "execute must map CancellationException to InterruptedIOException, got ${observed.get()}",
                )
            }
        } finally {
            exec.shutdownNow()
        }
    }

    /**
     * Pins M18 across JDK 11 (`test`) and JDK 21 (`testOnJdk21`):
     * - a BYO client whose `Authenticator` answers every request re-sends with Basic auth and gets 200;
     * - a BYO client whose `Authenticator` answers only `PROXY` fails a Basic 401 with [NetworkException];
     * - a managed transport with proxy credentials and the server as a non-proxy host also fails a
     *   Basic 401 with [NetworkException];
     * - on JDK 17+, a client with any authenticator drops the request's own `Authorization` header
     *   (on JDK 11 it sends the caller's header) (SD-31, #562, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun jdkAuthenticatorBehaviourMatchesM18Pins() {
        val isJdk17OrNewer = Runtime.version().feature() >= 17
        val bearer = "Bearer caller-token"
        verifyM18AnswerAll(isJdk17OrNewer, bearer)
        verifyM18ProxyOnly(isJdk17OrNewer, bearer)
        verifyM18ManagedWithBypass(isJdk17OrNewer, bearer)
    }

    private fun verifyM18AnswerAll(
        isJdk17OrNewer: Boolean,
        bearer: String,
    ) {
        val answerAll =
            HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .authenticator(
                    object : Authenticator() {
                        override fun getPasswordAuthentication(): PasswordAuthentication =
                            PasswordAuthentication("u", "p".toCharArray())
                    },
                )
                .build()
        JdkHttpTransport.create(answerAll).use { transport ->
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            val withAuthReq =
                Request.builder()
                    .method(Method.GET)
                    .url(server.url("/m18-all-bearer").toUrl())
                    .addHeader("Authorization", bearer)
                    .build()
            transport.execute(withAuthReq, Call.NONE).close()
            val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertJdkAuthorizationHeader(recorded, isJdk17OrNewer, bearer)

            server.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"r\"").build())
            server.enqueue(MockResponse.Builder().code(200).body("authed").build())
            val noAuthReq = Request.builder().method(Method.GET).url(server.url("/m18-all-basic").toUrl()).build()
            transport.execute(noAuthReq, Call.NONE).use { resp ->
                assertEquals(200, resp.status.code)
                assertEquals("authed", resp.body.string())
            }
            assertNull(requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).headers["Authorization"])
            val second = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertTrue(
                second.headers["Authorization"].orEmpty().startsWith("Basic "),
                "re-sent request must carry Basic credentials, got ${second.headers["Authorization"]}",
            )
        }
    }

    private fun verifyM18ProxyOnly(
        isJdk17OrNewer: Boolean,
        bearer: String,
    ) {
        server.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"r\"").build())
        val proxyOnly =
            HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .authenticator(
                    object : Authenticator() {
                        override fun getPasswordAuthentication(): PasswordAuthentication? =
                            if (requestorType == RequestorType.PROXY) {
                                PasswordAuthentication("pu", "pp".toCharArray())
                            } else {
                                null
                            }
                    },
                )
                .build()
        JdkHttpTransport.create(proxyOnly).use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(server.url("/m18-proxy-only").toUrl())
                    .addHeader("Authorization", bearer)
                    .build()
            assertInstanceOf(NetworkException::class.java, expectFailure { transport.execute(req, Call.NONE).close() })
        }
        assertJdkAuthorizationHeader(requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)), isJdk17OrNewer, bearer)
    }

    private fun verifyM18ManagedWithBypass(
        isJdk17OrNewer: Boolean,
        bearer: String,
    ) {
        server.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"r\"").build())
        val proxyOpts =
            ProxyOptions.builder()
                .address(InetSocketAddress.createUnresolved("unused-proxy.invalid", 8080))
                .username("pu")
                .password("pp")
                .nonProxyHosts(listOf(server.hostName))
                .build()
        managedTransportWithProxy(proxyOpts).use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(server.url("/m18-managed").toUrl())
                    .addHeader("Authorization", bearer)
                    .build()
            assertInstanceOf(NetworkException::class.java, expectFailure { transport.execute(req, Call.NONE).close() })
        }
        assertJdkAuthorizationHeader(requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)), isJdk17OrNewer, bearer)
    }

    private fun assertJdkAuthorizationHeader(
        recorded: mockwebserver3.RecordedRequest,
        isJdk17OrNewer: Boolean,
        bearer: String,
    ) {
        if (isJdk17OrNewer) {
            assertNull(
                recorded.headers["Authorization"],
                "JDK 17+ drops caller Authorization when authenticator is set",
            )
        } else {
            assertEquals(bearer, recorded.headers["Authorization"], "JDK 11 sends caller Authorization")
        }
    }

    /**
     * [JdkHttpTransport.create] rejects any BYO [HttpClient] whose redirect policy is not
     * [HttpClient.Redirect.NEVER] (TRANSPORT-35, SD-31, §10.3).
     */
    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    fun byoClientWithRedirectsIsRejected() {
        for (policy in listOf(HttpClient.Redirect.NORMAL, HttpClient.Redirect.ALWAYS)) {
            val redirecting = HttpClient.newBuilder().followRedirects(policy).build()
            val failure = expectFailure { JdkHttpTransport.create(redirecting) }
            assertInstanceOf(
                IllegalArgumentException::class.java,
                failure,
                "BYO HttpClient with Redirect.$policy must be rejected with IAE, got $failure",
            )
        }
    }

    /**
     * An unanswered `CONNECT` 407 from an HTTPS-tunnelling proxy returns `407` with an empty body
     * and its `Proxy-Authenticate` header intact instead of throwing `NullPointerException`
     * (#563, SD-31, M18, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun unansweredConnect407ReturnsEmptyBodyResponse() {
        MockWebServer().use { proxy ->
            proxy.start()
            val proxyAddr = InetSocketAddress(proxy.hostName, proxy.port)
            val transports =
                listOf(
                    "managed without credentials" to {
                        managedTransportWithProxy(
                            ProxyOptions.builder()
                                .address(proxyAddr)
                                .build(),
                        )
                    },
                    "managed with credentials under default disabled Basic tunneling" to {
                        managedTransportWithProxy(
                            ProxyOptions.builder()
                                .address(proxyAddr)
                                .username("proxy-user")
                                .password("proxy-pass")
                                .build(),
                        )
                    },
                    "BYO without authenticator" to {
                        JdkHttpTransport.create(
                            HttpClient.newBuilder()
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .proxy(ProxySelector.of(proxyAddr))
                                .build(),
                        )
                    },
                )
            for ((label, factory) in transports) {
                proxy.enqueue(
                    MockResponse.Builder()
                        .code(407)
                        .addHeader("Proxy-Authenticate", "Basic realm=\"proxy\"")
                        .build(),
                )
                factory().use { transport ->
                    val req = Request.builder().method(Method.GET).url(URL("https://origin.invalid/secret")).build()
                    transport.execute(req, Call.NONE).use { resp ->
                        assertEquals(407, resp.status.code, label)
                        assertEquals("", resp.body.string(), "$label: body must be empty, not NPE")
                        assertEquals("Basic realm=\"proxy\"", resp.headers.get("Proxy-Authenticate"), label)
                    }
                }
            }
        }
    }

    /**
     * Closing a managed transport shuts down the `HttpClient` it built, so the client terminates,
     * though not before `close()` returns (TRANSPORT-16); a caller-supplied client is left running
     * (SEAM-14). Runs on JDK 21 only (`testOnJdk21`): before it the JDK client has no shutdown.
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun closeTerminatesTheManagedClientAndNotACallerSuppliedOne() {
        assumeTrue(Runtime.version().feature() >= 21, "HttpClient is AutoCloseable from JDK 21")
        val isTerminated = HttpClient::class.java.getMethod("isTerminated")
        val managed = JdkHttpTransport.builder().build()
        val managedClient = clientOf(managed)
        managed.close()
        awaitCondition("close() to terminate the managed client") { isTerminated.invoke(managedClient) as Boolean }

        val byoClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
        try {
            JdkHttpTransport.create(byoClient).close()
            assertFalse(isTerminated.invoke(byoClient) as Boolean, "close() must not touch a caller-supplied client")
        } finally {
            (byoClient as? AutoCloseable)?.close()
        }
    }

    /** `HttpClient.close()` of JDK 21 and later waits for every open exchange; the transport's must not (TRANSPORT-16). */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun closeDoesNotWaitForAResponseStillArriving() {
        val lines = "data: 1\n\n".repeat(20)
        server.enqueue(MockResponse.Builder().body(lines).throttleBody(9, 100, TimeUnit.MILLISECONDS).build())
        val transport = JdkHttpTransport.builder().build()
        transport.execute(getRequest("/events"), Call.NONE).use { response ->
            val start = System.nanoTime()
            transport.close()
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(1), "close() must not wait for the body")
            assertEquals(lines, response.body.string())
        }
    }

    private fun clientOf(transport: JdkHttpTransport): HttpClient {
        val field = JdkHttpTransport::class.java.getDeclaredField("client")
        field.isAccessible = true
        return field.get(transport) as HttpClient
    }

    /**
     * Negative `readTimeout` (`-1 ns`) is rejected by `Builder.build()` (matching `connectTimeout`
     * and `responseTimeout`) and eagerly by `JdkHttpTransport.create`, while an overflowing duration
     * (`Duration.ofSeconds(Long.MAX_VALUE)`) saturates to unbounded and reads a body without
     * throwing (SD-104, SD-21).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun readTimeoutValidationRejectsNegativeAndSaturatesOverflow() {
        val neg = Duration.ofNanos(-1L)
        val negBuilder = JdkHttpTransport.builder().readTimeout(neg)
        assertInstanceOf(
            IllegalArgumentException::class.java,
            expectFailure { negBuilder.build() },
        )
        // A later valid setter overrides the deferred negative value before build().
        negBuilder.readTimeout(Duration.ofSeconds(1)).build().close()

        val byo = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
        assertInstanceOf(
            IllegalArgumentException::class.java,
            expectFailure { JdkHttpTransport.create(byo, readTimeout = neg) },
        )

        server.enqueue(MockResponse.Builder().code(200).body("huge-timeout-ok").build())
        JdkHttpTransport.builder()
            .readTimeout(Duration.ofSeconds(Long.MAX_VALUE))
            .build()
            .use { transport ->
                transport.execute(getRequest("/huge-rt"), Call.NONE).use { resp ->
                    assertEquals(200, resp.status.code)
                    assertEquals("huge-timeout-ok", resp.body.string())
                }
            }
    }

    /**
     * Verifies SD-104 watchdog thread lifecycle and `#487` class-loader safety:
     * 1. On both a managed and a BYO transport (neither closed), the watchdog thread exits within
     *    the 1 s keep-alive after the last read.
     * 2. A watchdog thread started by a read on a thread carrying a sentinel context `ClassLoader`
     *    holds `JdkHttpTransport`'s class loader instead of the sentinel (#487).
     * 3. A stalled body read outliving `transport.close()` still fails with retryable
     *    [NetworkException] (`SocketTimeoutException` cause), never `RejectedExecutionException`.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun watchdogThreadExitsWhenIdleHoldsTransportClassLoaderAndSurvivesClose() {
        val release = CountDownLatch(1)
        val sentinelLoader = object : ClassLoader(null) {}
        val byoClient = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build()
        val unclosedManaged = JdkHttpTransport.builder().readTimeout(Duration.ofSeconds(1)).build()
        val unclosedByo = JdkHttpTransport.create(byoClient, readTimeout = Duration.ofSeconds(1))
        try {
            verifyWatchdogCclOnTransport(unclosedManaged, sentinelLoader)
            verifyWatchdogCclOnTransport(unclosedByo, sentinelLoader)
            assertTrue(
                awaitNoLiveWatchdogThreads(timeoutMs = 5_000L),
                "idle read-timeout watchdog thread must exit within keep-alive even on unclosed transports",
            )

            // Stalled body read after transport.close() still times out cleanly (BYO close() is
            // non-blocking on JDK 11 and JDK 21 while leaving readTimeoutScheduler live; SD-104).
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .body(delayedOnceBody("late", delayMs = 3_000L, release = release))
                    .build(),
            )
            val closedTransport = JdkHttpTransport.create(byoClient, readTimeout = Duration.ofSeconds(1))
            val openResponse = closedTransport.execute(getRequest("/post-close-read"), Call.NONE)
            closedTransport.close()
            openResponse.use { resp ->
                val failure = expectFailure { resp.body.string() }
                val net = org.dexpace.sdk.core.testing.unwrapWireCause<NetworkException>(failure)
                assertInstanceOf(SocketTimeoutException::class.java, net.cause)
            }
        } finally {
            release.countDown()
            unclosedManaged.close()
            unclosedByo.close()
        }
    }

    private fun verifyWatchdogCclOnTransport(
        transport: HttpTransport,
        sentinelLoader: ClassLoader,
    ) {
        val slow = CountDownLatch(1)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(delayedOnceBody("hello", delayMs = 150L, release = slow))
                .build(),
        )
        val previousCcl = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = sentinelLoader
        try {
            transport.execute(getRequest("/watchdog-ccl"), Call.NONE).use { resp ->
                assertEquals("hello", resp.body.string())
            }
        } finally {
            Thread.currentThread().contextClassLoader = previousCcl
            slow.countDown()
        }
        val liveWatchdogs = liveReadTimeoutThreads()
        assertTrue(liveWatchdogs.isNotEmpty(), "expected at least one live read-timeout watchdog thread")
        for (t in liveWatchdogs) {
            assertNotSame(sentinelLoader, t.contextClassLoader, "watchdog must not pin caller CCL (#487)")
            assertSame(
                JdkHttpTransport::class.java.classLoader,
                t.contextClassLoader,
                "watchdog must hold JdkHttpTransport's class loader",
            )
        }
    }

    private fun liveReadTimeoutThreads(): List<Thread> =
        Thread.getAllStackTraces().keys.filter {
            it.isAlive && it.name.startsWith(JdkHttpTransport.READ_TIMEOUT_THREAD_PREFIX)
        }

    private fun awaitNoLiveWatchdogThreads(timeoutMs: Long): Boolean {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            if (liveReadTimeoutThreads().isEmpty()) {
                return true
            }
            Thread.sleep(50L)
        }
        return liveReadTimeoutThreads().isEmpty()
    }

    private fun delayedOnceBody(
        text: String,
        delayMs: Long,
        release: CountDownLatch,
    ): MockResponseBody {
        val bytes = text.toByteArray(Charsets.UTF_8)
        return object : MockResponseBody {
            override val contentLength: Long = bytes.size.toLong()

            override fun writeTo(sink: BufferedSink) {
                release.await(delayMs, TimeUnit.MILLISECONDS)
                sink.write(bytes)
                sink.flush()
            }
        }
    }

    /**
     * When `sendAsync`'s returned future completes exceptionally with a [RuntimeException] or
     * [Error], `execute` unwraps the `ExecutionException` and rethrows it directly rather than
     * wrapping it in a retryable [NetworkException] (SD-32, TRANSPORT-20).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun sendAsyncFailedFutureWithRuntimeExceptionAndErrorRethrowsDirectly() {
        val ise = IllegalStateException("async runtime boom")
        val runtimeClient =
            PendingSendAsyncHttpClient(
                CountDownLatch(1),
                CompletableFuture.failedFuture(ise),
            )
        JdkHttpTransport.create(runtimeClient).use { transport ->
            val thrown = expectFailure { transport.execute(getRequest("/ise"), Call.NONE).close() }
            assertSame(ise, thrown, "RuntimeException from failed future must rethrow directly, got $thrown")
        }

        val err = AssertionError("async fatal boom")
        val errorClient =
            PendingSendAsyncHttpClient(
                CountDownLatch(1),
                CompletableFuture.failedFuture(err),
            )
        JdkHttpTransport.create(errorClient).use { transport ->
            val thrown = expectFailure { transport.execute(getRequest("/err"), Call.NONE).close() }
            assertSame(err, thrown, "Error from failed future must rethrow directly, got $thrown")
        }
    }

    /**
     * `HttpClient.sendAsync` completes its future on the common pool. A blocking call, through a
     * pipeline or not, must return, and time out, while the application keeps that pool busy.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun blockingCallsNeedNoCommonPoolThread() {
        val release = CountDownLatch(1)
        val pool = ForkJoinPool.commonPool()
        repeat(pool.parallelism) { pool.execute { release.await() } }
        try {
            server.enqueue(MockResponse.Builder().body("direct").build())
            server.enqueue(MockResponse.Builder().body("piped").build())
            server.enqueue(MockResponse.Builder().headersDelay(10, TimeUnit.SECONDS).build())
            JdkHttpTransport.builder().responseTimeout(Duration.ofSeconds(2)).build().use { transport ->
                transport.execute(getRequest("/direct"), Call.NONE).use { assertEquals("direct", it.body.string()) }
                HttpPipeline.builder(transport).build().send(getRequest("/piped"))
                    .use { assertEquals("piped", it.body.string()) }
                val failure = expectFailure { transport.execute(getRequest("/held"), Call.NONE).close() }
                assertInstanceOf(NetworkException::class.java, failure)
            }
        } finally {
            release.countDown()
        }
    }

    /**
     * The JDK client closes the connection of a body it is told to stop reading. A caller that reads only the
     * status closes the response before its body has ended, as Redirect and Retry do with one they replace. The
     * server here sends each body only after that, and its connection must still serve later calls (TRANSPORT-25).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun bodyClosedUnreadKeepsItsConnection() {
        val calls = 20
        for (async in listOf(false, true)) {
            val connections = AtomicInteger()
            val closed = Semaphore(0)
            val pool = Executors.newCachedThreadPool()
            try {
                ServerSocket(0, calls, InetAddress.getLoopbackAddress()).use { listener ->
                    pool.execute {
                        while (true) {
                            val socket = listener.accept()
                            connections.incrementAndGet()
                            pool.execute { answerEach(socket) { closed.acquire() } }
                        }
                    }
                    val request = Request.get("http://127.0.0.1:${listener.localPort}/status-only")
                    managedTransport().use { transport ->
                        repeat(calls) {
                            val response =
                                if (async) {
                                    transport.executeAsync(request, Call.NONE)!!.toCompletableFuture().get()
                                } else {
                                    transport.execute(request, Call.NONE)
                                }
                            response.close()
                            closed.release()
                        }
                    }
                }
            } finally {
                pool.shutdownNow()
            }
            // Not one: a call may start before the client has read the body of the one before it to its end.
            val opened = connections.get()
            assertTrue(opened <= calls / 2, "async=$async: $calls calls opened $opened connections")
        }
    }

    /**
     * The client of JDK 11, and of older updates of 17 and 21, charges what it buffers of an abandoned HTTP/2 body
     * to the connection's 32 MB receive window for good. A body closed early must therefore be stopped while the
     * client is still taking it, or a few abandoned downloads stall every later call on that connection (TRANSPORT-25).
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun abandonedDownloadsLeaveTheHttp2ConnectionUsable() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { https ->
            https.useHttps(serverCerts.sslSocketFactory())
            https.start()
            val client = HttpClient.newBuilder().sslContext(clientCerts.sslContext()).build()
            val transport = JdkHttpTransport.create(client, readTimeout = Duration.ofSeconds(3))
            https.dispatcher = fixedAnswer(MockResponse.Builder().body(Buffer().write(ByteArray(4_000_000))).build())
            repeat(30) {
                transport.execute(Request.get(https.url("/large").toString()), Call.NONE).use { response ->
                    response.body.source().readByteArray(1_000)
                }
            }
            https.dispatcher = fixedAnswer(MockResponse.Builder().body("small").build())
            transport.execute(Request.get(https.url("/small").toString()), Call.NONE).use { response ->
                assertEquals("small", response.body.string())
            }
        }
    }

    /** Answers every request on [socket] with headers and, once [beforeBody] returns, a body of several client reads. */
    private fun answerEach(
        socket: Socket,
        beforeBody: () -> Unit,
    ) = socket.use {
        it.tcpNoDelay = true
        val requests = it.getInputStream().bufferedReader()
        val body = ByteArray(40_000)
        while (generateSequence { requests.readLine() }.takeWhile(String::isNotEmpty).count() > 0) {
            it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray())
            beforeBody()
            it.getOutputStream().write(body)
        }
    }

    /** The client subscribes the body on another thread, so a caller may close the response before that. */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun bodyClosedBeforeItIsSubscribedIsStoppedToo() {
        val subscriber = DrainOnCloseBodySubscriber()
        val stopped = CountDownLatch(1)
        subscriber.body.toCompletableFuture().join().close()
        subscriber.onSubscribe(
            object : Flow.Subscription {
                override fun request(n: Long) = Unit

                override fun cancel() = stopped.countDown()
            },
        )
        assertTrue(stopped.await(5, TimeUnit.SECONDS), "the body of a closed response was never stopped")
    }

    /** An error the client raises once it has called the body handler fails the call, not a later body read. */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun unreadableContentLengthFailsTheCall() {
        server.enqueue(MockResponse.Builder().body("abcde").setHeader("Content-Length", "5, 5").build())
        managedTransport().use { transport ->
            expectFailure { transport.execute(getRequest("/twice"), Call.NONE).close() }
        }
    }

    /**
     * From JDK 26 `HttpRequest.timeout` also bounds the response body, so on every JDK whose client can
     * cancel an exchange the transport bounds the headers itself and leaves the request's timeout unset
     * (TRANSPORT-31); on JDK 11-15 only that timeout aborts an exchange.
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun nativeRequestTimeoutIsLeftToTheJdksThatNeedIt() {
        val expected = if (Runtime.version().feature() >= 16) Optional.empty() else Optional.of(Duration.ofSeconds(5))
        val client =
            PendingSendAsyncHttpClient(
                CountDownLatch(1),
                CompletableFuture.failedFuture(IOException("unsent")),
            )
        JdkHttpTransport.create(client, responseTimeout = Duration.ofSeconds(5)).use { transport ->
            expectFailure { transport.execute(getRequest("/sync"), Call.NONE).close() }
            assertEquals(expected, client.lastRequest.get().timeout())
            transport.executeAsync(getRequest("/async"), Call.NONE)
            assertEquals(expected, client.lastRequest.get().timeout())
        }
    }

    /** A request the server never answers leaves no connection open once the bound on its headers has passed. */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun unansweredRequestClosesItsConnectionAtTheHeadersBound() {
        val closed = CountDownLatch(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            ServerSocket(0, 2, InetAddress.getLoopbackAddress()).use { silent ->
                repeat(2) {
                    pool.execute {
                        silent.accept().use { socket ->
                            try {
                                while (socket.getInputStream().read() != -1) {
                                    // Read the request, then wait for the client to close.
                                }
                            } finally {
                                closed.countDown()
                            }
                        }
                    }
                }
                val request =
                    Request.builder().method(Method.GET).url(URL("http://127.0.0.1:${silent.localPort}/silent")).build()
                // Closing the client would wait for the exchange, so the test leaves it to the garbage collector.
                val transport =
                    JdkHttpTransport.create(HttpClient.newHttpClient(), responseTimeout = Duration.ofMillis(300))
                val blocking = expectFailure { transport.execute(request, Call.NONE).close() }
                assertInstanceOf(NetworkException::class.java, blocking)
                val async = awaitAsyncFailure(transport.executeAsync(request, Call.NONE).toCompletableFuture())
                assertInstanceOf(NetworkException::class.java, async)
                assertTrue(closed.await(10, TimeUnit.SECONDS), "both connections must close")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * The client does not close the body stream of an HTTP/2 upload the server ends early, by a reset, a refusal
     * or no answer until the bound on the headers. The writer must be released with the exchange, while a refusing
     * response is still open, and that response must stay readable (TRANSPORT-19, #328). JDK 11 never delivers the
     * refusal, so there the bound ends that exchange too.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun uploadTheServerEndsEarlyReleasesItsWriter() {
        val (serverCerts, clientCerts) = localhostCerts()
        val endings =
            mapOf(
                "reset" to MockResponse.Builder().onRequestBody(SocketEffect.CloseStream(http2ErrorCode = 2)),
                "refused" to MockResponse.Builder().code(413).doNotReadRequestBody().body("too large"),
                "unanswered" to MockResponse.Builder().doNotReadRequestBody().headersDelay(3, TimeUnit.SECONDS),
            )
        MockWebServer().use { https ->
            https.useHttps(serverCerts.sslSocketFactory())
            https.start()
            for ((ending, answer) in endings) {
                for (async in listOf(false, true)) {
                    https.dispatcher = fixedAnswer(answer.build())
                    // A client, so a connection, of its own: the server never reads what an abandoned upload sent.
                    val client = HttpClient.newBuilder().sslContext(clientCerts.sslContext()).build()
                    val transport = JdkHttpTransport.create(client, responseTimeout = Duration.ofSeconds(1))
                    val writing = AtomicInteger()
                    val upload = Request.post(https.url("/upload").toString(), countingBody(writing))
                    val response =
                        try {
                            if (async) {
                                transport.executeAsync(upload, Call.NONE).toCompletableFuture().get()
                            } else {
                                transport.execute(upload, Call.NONE)
                            }
                        } catch (_: IOException) {
                            null
                        } catch (_: ExecutionException) {
                            null
                        }
                    assertEquals(ending == "refused" && supportsNativeAbortBeforeHeaders, response != null, ending)
                    awaitCondition("the writer of the upload ($ending, async=$async)") { writing.get() == 0 }
                    response?.use { assertEquals("too large", it.body.string()) }
                }
            }
        }
    }

    /**
     * The client asks an HTTP/2 upload for its next bytes on the thread that reads the connection's frames, once the
     * server has granted more window: here it always does, as the server takes the body slower than it is sent. A body
     * slow to produce them must not hold up the other calls (TRANSPORT-19).
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun aSlowUploadLeavesItsHttp2ConnectionToOtherCalls() {
        val (serverCerts, clientCerts) = localhostCerts()
        val pool = Executors.newCachedThreadPool()
        MockWebServer().use { https ->
            https.useHttps(serverCerts.sslSocketFactory())
            https.start()
            val answer = MockResponse.Builder().body("small").throttleBody(32_768, 10, TimeUnit.MILLISECONDS)
            https.dispatcher = fixedAnswer(answer.build())
            val client = HttpClient.newBuilder().sslContext(clientCerts.sslContext()).build()
            val transport = JdkHttpTransport.create(client)
            val getSmall = Request.get(https.url("/small").toString())
            val small = Callable { transport.execute(getSmall, Call.NONE).use { it.body.string() } }
            assertEquals("small", small.call())
            val resume = CountDownLatch(1)
            val paused = CountDownLatch(1)
            val body =
                object : RequestBody() {
                    override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                    override fun writeTo(sink: SdkBufferedSink) {
                        sink.write(ByteArray(300_000))
                        sink.flush()
                        paused.countDown()
                        resume.await(30, TimeUnit.SECONDS)
                        sink.write(ByteArray(300_000))
                    }
                }
            val postLarge = Request.post(https.url("/large").toString(), body)
            val upload = pool.submit(Callable { transport.execute(postLarge, Call.NONE).use { it.status.code } })
            try {
                assertTrue(paused.await(10, TimeUnit.SECONDS))
                Thread.sleep(200) // lets the client run out of body
                assertEquals("small", pool.submit(small).get(5, TimeUnit.SECONDS))
            } finally {
                resume.countDown()
                pool.shutdown()
            }
            assertEquals(200, upload.get(10, TimeUnit.SECONDS))
        }
    }

    /**
     * A response timeout of the transport's own ends an upload that stalls, not one that is long: it counts from the
     * last time the client took some of the body. The call's own deadline, or an attempt's, ends either (TRANSPORT-31).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun responseTimeoutCountsFromTheUploadsLastProgress() {
        assumeTrue(supportsNativeAbortBeforeHeaders, "JDK 11-15 leave the bound to HttpRequest.timeout")
        server.dispatcher = fixedAnswer(MockResponse.Builder().body("stored").build())
        val steady = Request.put(server.url("/steady").toString(), pacedBody(chunks = 12, pauseMillis = 250))
        val stalled = Request.put(server.url("/stalled").toString(), pacedBody(chunks = 2, pauseMillis = 20_000))
        val pool = Executors.newCachedThreadPool()
        try {
            JdkHttpTransport.builder().responseTimeout(Duration.ofSeconds(2)).build().use { transport ->
                val pipeline = HttpPipeline.builder(transport).build()
                val sends =
                    listOf<(Request, RequestOptions) -> Future<Response>>(
                        { request, options -> pool.submit(Callable { pipeline.send(request, options) }) },
                        { request, options -> pipeline.sendAsync(request, options, pool) },
                    )
                val once = RequestOptions.builder().maxRetries(0).build()
                val short = once.newBuilder().timeout(Duration.ofSeconds(1)).build()
                val brief = once.newBuilder().attemptTimeout(Duration.ofSeconds(1)).build()
                val stored = sends.map { it(steady, once) }
                val stopped = sends.map { it(stalled, once) }
                val expired = sends.map { it(steady, short) }
                val cut = sends.map { it(steady, brief) }
                stored.forEach { sent -> sent.get().use { assertEquals("stored", it.body.string()) } }
                (stopped + cut).forEach {
                    org.dexpace.sdk.core.testing.unwrapWireCause<NetworkException>(expectFailure { it.get() }.cause!!)
                }
                expired.forEach {
                    org.dexpace.sdk.core.testing.unwrapWireCause<DeadlineExceededException>(
                        expectFailure { it.get() }.cause!!,
                    )
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * The call's timeout, when it has one, decides how long the headers may take, not the transport's shorter
     * response timeout, also once a streamed upload has paused for longer than that. A call without one keeps the
     * response timeout (TRANSPORT-5, TRANSPORT-31, #275).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun callTimeoutOutlastsTheResponseTimeout() {
        val late = MockResponse.Builder().headersDelay(1_200, TimeUnit.MILLISECONDS).body("late-ok").build()
        server.dispatcher = fixedAnswer(late)
        val get = getRequest("/late")
        val upload = Request.put(server.url("/late-upload").toString(), pacedBody(chunks = 2, pauseMillis = 1_000))
        val pool = Executors.newCachedThreadPool()
        try {
            JdkHttpTransport.builder().responseTimeout(Duration.ofMillis(400)).build().use { transport ->
                val pipeline = HttpPipeline.builder(transport).build()
                val sends =
                    listOf<(Request, RequestOptions) -> Future<Response>>(
                        { request, options -> pool.submit(Callable { pipeline.send(request, options) }) },
                        { request, options -> pipeline.sendAsync(request, options, pool) },
                    )
                val once = RequestOptions.builder().maxRetries(0).build()
                val patient = once.newBuilder().timeout(Duration.ofSeconds(20)).build()
                val answered = sends.flatMap { send -> listOf(send(get, patient), send(upload, patient)) }
                val stopped = sends.map { it(get, once) }
                answered.forEach { sent -> sent.get().use { assertEquals("late-ok", it.body.string()) } }
                stopped.forEach {
                    org.dexpace.sdk.core.testing.unwrapWireCause<NetworkException>(expectFailure { it.get() }.cause!!)
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** A body that writes [chunks] of 64 KiB, with a pause of [pauseMillis] after each. */
    private fun pacedBody(
        chunks: Int,
        pauseMillis: Long,
    ): RequestBody =
        object : RequestBody() {
            override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

            override fun contentLength(): Long = chunks * 64L * 1024

            override fun isReplayable(): Boolean = true

            override fun writeTo(sink: SdkBufferedSink) {
                repeat(chunks) {
                    sink.write(ByteArray(64 * 1024))
                    sink.flush()
                    Thread.sleep(pauseMillis)
                }
            }
        }

    /** Answers every request with [answer]; the queue would keep one whose request body it never read. */
    private fun fixedAnswer(answer: MockResponse): Dispatcher =
        object : Dispatcher() {
            override fun peek(): MockResponse = answer

            override fun dispatch(request: RecordedRequest): MockResponse = answer
        }

    /** A 512 KB body that counts the threads inside its `writeTo` in [writing]. */
    private fun countingBody(writing: AtomicInteger): RequestBody =
        object : RequestBody() {
            override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

            override fun contentLength(): Long = 512L * 1024

            override fun isReplayable(): Boolean = true

            override fun writeTo(sink: SdkBufferedSink) {
                writing.incrementAndGet()
                try {
                    sink.write(ByteArray(512 * 1024))
                } finally {
                    writing.decrementAndGet()
                }
            }
        }

    /** A response that arrives as its bound passes, and is delivered before the bound is acted on, stays open. */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun asyncResponseDeliveredAtTheHeadersBoundStaysOpen() {
        assumeTrue(supportsNativeAbortBeforeHeaders, "JDK 11-15 leave the bound to HttpRequest.timeout")
        val release = CountDownLatch(1)
        val pool = ForkJoinPool.commonPool()
        repeat(pool.parallelism) { pool.execute { release.await() } }
        val pending = CompletableFuture<HttpResponse<InputStream>>()
        val client = PendingSendAsyncHttpClient(CountDownLatch(1), pending)
        val isBodyClosed = AtomicBoolean()
        val body =
            object : ByteArrayInputStream("ok".toByteArray()) {
                override fun close() = isBodyClosed.set(true)
            }
        try {
            JdkHttpTransport.create(client, responseTimeout = Duration.ofMillis(50)).use { transport ->
                val stage = transport.executeAsync(getRequest("/late"), Call.NONE).toCompletableFuture()
                // Polled, as the JDK's timer, which queues the failure on the pool, has no hook to wait on (#606).
                awaitCondition("the passed bound to be queued") { pool.hasQueuedSubmissions() }
                pending.complete(OkResponse(client.lastRequest.get(), body))
                val response = stage.get(5, TimeUnit.SECONDS)
                release.countDown()
                assertTrue(pool.awaitQuiescence(10, TimeUnit.SECONDS))
                assertFalse(isBodyClosed.get())
                response.close()
            }
        } finally {
            release.countDown()
        }
    }

    /**
     * Through the JDK transport's managed builder with HTTPS proxy credentials, when the origin
     * inside an `inTunnel()` tunnel answers `407 Proxy-Authenticate: Basic` then `200`, no
     * in-tunnel request carries `Proxy-Authorization` and the client's one re-send returns `200`
     * (SD-31, TRANSPORT-30, M17, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun managedProxyDoesNotSendCredentialsToOrigin407InsideTunnel() {
        val (serverCerts, clientCerts) = localhostCerts()
        MockWebServer().use { proxy ->
            proxy.useHttps(serverCerts.sslSocketFactory())
            proxy.start()
            proxy.enqueue(MockResponse.Builder().inTunnel().build())
            proxy.enqueue(
                MockResponse.Builder()
                    .code(407)
                    .addHeader("Proxy-Authenticate", "Basic realm=\"origin\"")
                    .body("origin-407")
                    .build(),
            )
            proxy.enqueue(MockResponse.Builder().code(200).body("tunnel-ok").build())

            val opts =
                ProxyOptions.builder()
                    .address(InetSocketAddress(proxy.hostName, proxy.port))
                    .username("proxy-user")
                    .password("proxy-password")
                    .build()
            val baseBuilder = HttpClient.newBuilder().sslContext(clientCerts.sslContext())
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .proxy(opts)
                .buildWith(baseBuilder)
                .use { transport ->
                    val req = Request.builder().method(Method.GET).url(URL("https://localhost:4443/secret")).build()
                    transport.execute(req, Call.NONE).use { resp ->
                        assertEquals(200, resp.status.code)
                        assertEquals("tunnel-ok", resp.body.string())
                    }
                }

            val connect = requireNotNull(proxy.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("CONNECT", connect.method)
            val firstOrigin = requireNotNull(proxy.takeRequest(5, TimeUnit.SECONDS))
            val secondOrigin = requireNotNull(proxy.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("GET", firstOrigin.method)
            assertEquals("GET", secondOrigin.method)
            assertNull(firstOrigin.headers["Proxy-Authorization"], "first in-tunnel GET must carry no Proxy-Auth")
            assertNull(secondOrigin.headers["Proxy-Authorization"], "re-sent in-tunnel GET must carry no Proxy-Auth")
        }
    }

    /**
     * Pins JDK's handling of a caller-set `Proxy-Authorization: Bearer …` across all four routes
     * (direct `http`, direct `https`, plain proxy `http`, HTTPS `inTunnel()`) on both managed and
     * BYO transports (§10.3, SD-31, TRANSPORT-30, M17).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun callerProxyAuthorizationRoutePinsMatchJdkBehaviour() {
        val (serverCerts, clientCerts) = localhostCerts()
        val callerHeader = "Bearer caller-token"
        assertJdkDirectRouteDropsCallerProxyAuth(callerHeader, useHttps = false, serverCerts, clientCerts)
        assertJdkDirectRouteDropsCallerProxyAuth(callerHeader, useHttps = true, serverCerts, clientCerts)
        assertJdkPlainProxyRouteCarriesCallerProxyAuth(callerHeader)
        assertJdkTunnelRouteSendsCallerProxyAuthOnlyOnConnect(callerHeader, serverCerts, clientCerts)
    }

    private fun assertJdkDirectRouteDropsCallerProxyAuth(
        callerHeader: String,
        useHttps: Boolean,
        serverCerts: HandshakeCertificates,
        clientCerts: HandshakeCertificates,
    ) {
        MockWebServer().use { origin ->
            if (useHttps) {
                origin.useHttps(serverCerts.sslSocketFactory())
            }
            origin.start()
            val scheme = if (useHttps) "https" else "http"
            val transports =
                listOf(
                    "managed-$scheme" to {
                        val b = HttpClient.newBuilder()
                        if (useHttps) {
                            b.sslContext(clientCerts.sslContext())
                        }
                        JdkHttpTransport.builder().buildWith(b)
                    },
                    "create-$scheme" to {
                        val b = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER)
                        if (useHttps) {
                            b.sslContext(clientCerts.sslContext())
                        }
                        JdkHttpTransport.create(b.build())
                    },
                )
            for ((label, factory) in transports) {
                origin.enqueue(MockResponse.Builder().code(200).body("ok").build())
                factory().use { transport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url(origin.url("/direct").toUrl())
                            .setHeader("Proxy-Authorization", callerHeader)
                            .build()
                    transport.execute(req, Call.NONE).use { assertEquals(200, it.status.code, label) }
                }
                val recorded = requireNotNull(origin.takeRequest(5, TimeUnit.SECONDS))
                assertNull(
                    recorded.headers["Proxy-Authorization"],
                    "$label: JDK must not send Proxy-Authorization on direct $scheme requests",
                )
            }
        }
    }

    private fun assertJdkPlainProxyRouteCarriesCallerProxyAuth(callerHeader: String) {
        MockWebServer().use { proxy ->
            proxy.start()
            val proxyAddr = InetSocketAddress(proxy.hostName, proxy.port)
            val proxyOpts = ProxyOptions.builder().address(proxyAddr).build()
            val transports =
                listOf(
                    "managed-plain-proxy" to { JdkHttpTransport.builder().proxy(proxyOpts).build() },
                    "create-plain-proxy" to {
                        JdkHttpTransport.create(
                            HttpClient.newBuilder()
                                .followRedirects(HttpClient.Redirect.NEVER)
                                .proxy(ProxySelector.of(proxyAddr))
                                .build(),
                        )
                    },
                )
            for ((label, factory) in transports) {
                proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())
                factory().use { transport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url(URL("http://origin.invalid/plain"))
                            .setHeader("Proxy-Authorization", callerHeader)
                            .build()
                    transport.execute(req, Call.NONE).use { assertEquals(200, it.status.code, label) }
                }
                val recorded = requireNotNull(proxy.takeRequest(5, TimeUnit.SECONDS))
                assertEquals(
                    callerHeader,
                    recorded.headers["Proxy-Authorization"],
                    "$label: JDK must send caller Proxy-Authorization to a plain HTTP proxy",
                )
            }
        }
    }

    private fun assertJdkTunnelRouteSendsCallerProxyAuthOnlyOnConnect(
        callerHeader: String,
        serverCerts: HandshakeCertificates,
        clientCerts: HandshakeCertificates,
    ) {
        val transports: List<Pair<String, (MockWebServer) -> JdkHttpTransport>> =
            listOf(
                "managed-tunnel" to { proxy ->
                    val opts =
                        ProxyOptions.builder()
                            .address(InetSocketAddress(proxy.hostName, proxy.port))
                            .build()
                    JdkHttpTransport.builder()
                        .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                        .proxy(opts)
                        .buildWith(HttpClient.newBuilder().sslContext(clientCerts.sslContext()))
                },
                "create-tunnel" to { proxy ->
                    JdkHttpTransport.create(
                        HttpClient.newBuilder()
                            .version(HttpClient.Version.HTTP_1_1)
                            .followRedirects(HttpClient.Redirect.NEVER)
                            .sslContext(clientCerts.sslContext())
                            .proxy(ProxySelector.of(InetSocketAddress(proxy.hostName, proxy.port)))
                            .build(),
                    )
                },
            )
        for ((label, factory) in transports) {
            MockWebServer().use { proxy ->
                proxy.useHttps(serverCerts.sslSocketFactory())
                proxy.start()
                proxy.enqueue(MockResponse.Builder().inTunnel().build())
                proxy.enqueue(MockResponse.Builder().code(200).body("ok").build())
                factory(proxy).use { transport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url(URL("https://localhost:4443/data"))
                            .setHeader("Proxy-Authorization", callerHeader)
                            .build()
                    transport.execute(req, Call.NONE).use { assertEquals(200, it.status.code, label) }
                }
                val connect = requireNotNull(proxy.takeRequest(5, TimeUnit.SECONDS))
                val origin = requireNotNull(proxy.takeRequest(5, TimeUnit.SECONDS))
                assertEquals("CONNECT", connect.method, label)
                assertEquals(callerHeader, connect.headers["Proxy-Authorization"], "$label: CONNECT carries header")
                assertNull(origin.headers["Proxy-Authorization"], "$label: in-tunnel GET must not carry header")
            }
        }
    }

    /**
     * When an eager-adapted (<= 64 KiB) request body throws an [IOException] during
     * [JdkHttpTransport.executeAsync], the returned stage classifies it against the call's
     * cancellation and deadline state without inspecting the submitting thread's interrupt flag
     * (TRANSPORT-18, TRANSPORT-32, CALL-5).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun executeAsyncEagerBodyAdaptationClassifiesCancelAndDeadlinesWithoutThreadInterrupt() {
        managedTransport().use { transport ->
            verifyAsyncEagerBodyCallDeadline(transport)
            verifyAsyncEagerBodyAttemptDeadlineIgnoresSubmittingInterrupt(transport)
            verifyAsyncEagerBodyCancelledCall(transport)
            verifyAsyncEagerBodyActiveCallIgnoresSubmittingInterrupt(transport)
        }
        assertEquals(0, server.requestCount, "failed eager body adaptation must never dispatch to wire")
    }

    private fun verifyAsyncEagerBodyCallDeadline(transport: HttpTransport) {
        val clock = ManualClock()
        val rawCause = IOException("eager body failed after call deadline")
        val stageFailure = CompletableFuture<Throwable?>()
        val observingTransport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = transport.execute(request, call)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> =
                    requireNotNull(transport.executeAsync(request, call)).whenComplete { _, err ->
                        stageFailure.complete(err)
                    }
            }
        val pipeline =
            HttpPipeline.builder(observingTransport)
                .remove(Retry.ID)
                .clock(clock)
                .executor(Executor(Runnable::run))
                .build()
        val request =
            eagerFailingPost("/eager-async-call-deadline") {
                clock.advance(Duration.ofSeconds(2))
                throw rawCause
            }
        val options = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
        awaitAsyncFailure(pipeline.sendAsync(request, options))
        val directFailure = Futures.unwrap(requireNotNull(stageFailure.get(10, TimeUnit.SECONDS)))
        assertInstanceOf(
            DeadlineExceededException::class.java,
            directFailure,
            "expired call deadline during eager adapt must classify as DeadlineExceededException, got $directFailure",
        )
        assertSame(
            rawCause,
            directFailure.cause,
            "classified DeadlineExceededException must preserve original IOException",
        )
    }

    private fun verifyAsyncEagerBodyAttemptDeadlineIgnoresSubmittingInterrupt(transport: HttpTransport) {
        val clock = ManualClock()
        val rawCause = IOException("eager body failed after attempt deadline")
        val interruptedAfter = AtomicBoolean(false)
        val stageFailure = CompletableFuture<Throwable?>()
        val interruptingWrapper =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = transport.execute(request, call)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    Thread.currentThread().interrupt()
                    return try {
                        requireNotNull(transport.executeAsync(request, call)).whenComplete { _, err ->
                            stageFailure.complete(err)
                        }
                    } finally {
                        interruptedAfter.set(Thread.interrupted())
                    }
                }
            }
        val pipeline =
            HttpPipeline.builder(interruptingWrapper)
                .remove(Retry.ID)
                .clock(clock)
                .executor(Executor(Runnable::run))
                .build()
        val request =
            eagerFailingPost("/eager-async-attempt-deadline") {
                clock.advance(Duration.ofSeconds(2))
                throw rawCause
            }
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(10))
                .attemptTimeout(Duration.ofSeconds(1))
                .build()
        awaitAsyncFailure(pipeline.sendAsync(request, options))
        assertTrue(interruptedAfter.get(), "submitting thread interrupt flag must remain untouched")
        val directFailure = Futures.unwrap(requireNotNull(stageFailure.get(10, TimeUnit.SECONDS)))
        val network =
            assertInstanceOf(
                NetworkException::class.java,
                directFailure,
                "expired attempt deadline during eager adapt must classify as retryable NetworkException, " +
                    "got $directFailure",
            )
        assertTrue(network.isRetryable, "attempt-deadline NetworkException must be retryable")
        assertSame(rawCause, network.cause, "classified NetworkException must preserve original IOException")
    }

    private fun verifyAsyncEagerBodyCancelledCall(transport: HttpTransport) {
        val exec = Executors.newSingleThreadExecutor()
        try {
            val enteredWrite = CountDownLatch(1)
            val callCancelled = CountDownLatch(1)
            val rawCause = IOException("eager body failed after cancel")
            val stageFailure = CompletableFuture<Throwable?>()
            val observingTransport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response = transport.execute(request, call)

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> =
                        requireNotNull(transport.executeAsync(request, call)).whenComplete { _, err ->
                            stageFailure.complete(err)
                        }
                }
            val pipeline = HttpPipeline.builder(observingTransport).remove(Retry.ID).executor(exec).build()
            val request =
                eagerFailingPost("/eager-async-cancelled") {
                    enteredWrite.countDown()
                    try {
                        assertTrue(
                            callCancelled.await(10, TimeUnit.SECONDS),
                            "test must cancel call before write exits",
                        )
                    } catch (_: InterruptedException) {
                        // Call.cancel() sets FLAG_CANCELLED before interrupting the worker thread.
                    }
                    throw rawCause
                }
            val pipelineFuture = pipeline.sendAsync(request)
            assertTrue(enteredWrite.await(10, TimeUnit.SECONDS), "eager body write must start")
            pipelineFuture.cancel(true)
            callCancelled.countDown()
            val observed = Futures.unwrap(requireNotNull(stageFailure.get(10, TimeUnit.SECONDS)))
            assertInstanceOf(
                InterruptedIOException::class.java,
                observed,
                "cancelled call during eager adapt must classify as InterruptedIOException, got $observed",
            )
            assertSame(rawCause, observed.cause, "classified InterruptedIOException must preserve original IOException")
        } finally {
            exec.shutdownNow()
        }
    }

    private fun verifyAsyncEagerBodyActiveCallIgnoresSubmittingInterrupt(transport: HttpTransport) {
        val rawCause = IOException("plain eager body error")
        val request = eagerFailingPost("/eager-async-active-interrupted") { throw rawCause }
        var interruptedAfter = false
        val stage =
            try {
                Thread.currentThread().interrupt()
                requireNotNull(transport.executeAsync(request, Call.NONE))
            } finally {
                interruptedAfter = Thread.interrupted()
            }
        assertTrue(interruptedAfter, "submitting thread interrupt flag must remain untouched")
        val thrown = awaitAsyncFailure(stage.toCompletableFuture())
        assertFalse(
            thrown is InterruptedIOException,
            "active executeAsync call must ignore submitting thread interrupt, got $thrown",
        )
        assertInstanceOf(
            NetworkException::class.java,
            thrown,
            "active executeAsync eager body IOException must classify as NetworkException, got $thrown",
        )
        val net = thrown as NetworkException
        assertTrue(net.isRetryable, "plain eager body IOException must be retryable")
        assertFalse(net.mayHaveReachedServer, "eager body copy runs before dispatch")
        assertSame(rawCause, net.cause, "classified NetworkException must preserve original IOException cause")
    }

    private fun eagerFailingPost(
        path: String,
        onWrite: () -> Unit,
    ): Request =
        Request.builder()
            .method(Method.POST)
            .url(server.url(path).toUrl())
            .body(
                object : RequestBody() {
                    override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                    override fun contentLength(): Long = 16L

                    override fun writeTo(sink: SdkBufferedSink) {
                        onWrite()
                    }
                },
            )
            .build()

    private fun awaitAsyncFailure(future: CompletableFuture<Response>): Throwable {
        val ex =
            try {
                future.get(10, TimeUnit.SECONDS).close()
                throw AssertionError("expected async stage to fail")
            } catch (e: ExecutionException) {
                e.cause ?: e
            }
        return Futures.unwrap(ex)
    }

    private fun heldChunkBody(release: CountDownLatch): MockResponseBody =
        object : MockResponseBody {
            override val contentLength: Long = -1L

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8("x".repeat(16))
                sink.flush()
                release.await(15, TimeUnit.SECONDS)
                try {
                    sink.writeUtf8("y".repeat(16))
                    sink.flush()
                } catch (_: IOException) {
                    // Expected once the reader aborts or closes the stream.
                }
            }
        }

    private fun localhostCerts(): Pair<HandshakeCertificates, HandshakeCertificates> {
        val held =
            HeldCertificate.Builder()
                .addSubjectAlternativeName("localhost")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(held).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()
        return serverCerts to clientCerts
    }

    private class ThrowingSendAsyncHttpClient(
        private val failure: RuntimeException,
    ) : HttpClient() {
        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()

        override fun connectTimeout(): Optional<Duration> = Optional.empty()

        override fun followRedirects(): Redirect = Redirect.NEVER

        override fun proxy(): Optional<ProxySelector> = Optional.empty()

        override fun sslContext(): SSLContext = SSLContext.getDefault()

        override fun sslParameters(): SSLParameters = SSLParameters()

        override fun authenticator(): Optional<Authenticator> = Optional.empty()

        override fun version(): Version = Version.HTTP_1_1

        override fun executor(): Optional<Executor> = Optional.empty()

        override fun <T : Any?> send(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): HttpResponse<T> = throw failure

        override fun <T : Any?> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> = throw failure

        override fun <T : Any?> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>?,
        ): CompletableFuture<HttpResponse<T>> = throw failure
    }

    private class OkResponse(
        private val request: HttpRequest,
        private val body: InputStream,
    ) : HttpResponse<InputStream> {
        override fun statusCode(): Int = 200

        override fun request(): HttpRequest = request

        override fun previousResponse(): Optional<HttpResponse<InputStream>> = Optional.empty()

        override fun headers(): HttpHeaders = HttpHeaders.of(emptyMap()) { _, _ -> true }

        override fun body(): InputStream = body

        override fun sslSession(): Optional<SSLSession> = Optional.empty()

        override fun uri(): URI = request.uri()

        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1
    }

    private class PendingSendAsyncHttpClient(
        private val dispatched: CountDownLatch,
        private val pending: CompletableFuture<HttpResponse<java.io.InputStream>>,
    ) : HttpClient() {
        val lastRequest = AtomicReference<HttpRequest>()

        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()

        override fun connectTimeout(): Optional<Duration> = Optional.empty()

        override fun followRedirects(): Redirect = Redirect.NEVER

        override fun proxy(): Optional<ProxySelector> = Optional.empty()

        override fun sslContext(): SSLContext = SSLContext.getDefault()

        override fun sslParameters(): SSLParameters = SSLParameters()

        override fun authenticator(): Optional<Authenticator> = Optional.empty()

        override fun version(): Version = Version.HTTP_1_1

        override fun executor(): Optional<Executor> = Optional.empty()

        override fun <T : Any?> send(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): HttpResponse<T> = throw UnsupportedOperationException()

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any?> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> {
            lastRequest.set(request)
            dispatched.countDown()
            return pending as CompletableFuture<HttpResponse<T>>
        }

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any?> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>?,
        ): CompletableFuture<HttpResponse<T>> {
            lastRequest.set(request)
            dispatched.countDown()
            return pending as CompletableFuture<HttpResponse<T>>
        }
    }
}
