/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.unwrapWireCause
import org.dexpace.sdk.plugin.testing.HttpTransportContract
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs [HttpTransportContract] against [OkHttpTransport] plus OkHttp-specific SD-30 and SD-31 tests
 * (post-return watchdog fire, #564 connect interruption, BYO neutralisation, and CONNECT 407 pin).
 */
class OkHttpTransportContractTest : HttpTransportContract() {
    override fun managedTransport(readTimeout: Duration?): HttpTransport {
        val builder = OkHttpTransport.builder()
        if (readTimeout != null) {
            builder.readTimeout(readTimeout)
        }
        return builder.build()
    }

    override fun unmanagedClientTransport(): HttpTransport = OkHttpTransport.create(OkHttpClient())

    override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport =
        OkHttpTransport.builder().proxy(proxy).build()

    override fun expectedRequestsOnDroppedConnection(method: Method): Int = 1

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
            expectFailure {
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
                    val failure = expectFailure { transport.execute(req, Call.NONE).close() }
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
                transport.execute(getRequest("/byo-warm"), Call.NONE).use { it.body.string() }
                val beforeDrop = server.requestCount
                server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
                server.enqueue(MockResponse.Builder().code(200).body("should-not-retry").build())
                val failure = expectFailure { transport.execute(getRequest("/byo-drop"), Call.NONE).close() }
                assertInstanceOf(NetworkException::class.java, failure)
                assertEquals(1, server.requestCount - beforeDrop, "BYO client must not retry dropped connection")
            }
        } finally {
            byo.dispatcher.executorService.shutdown()
        }
    }

    /**
     * A server closes its idle connections at about the same time, so after a quiet spell all pooled ones are stale.
     * The attempt that picks one drops the others too, and a single retry opens a new connection (TRANSPORT-35).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun oneRetryOutlivesEveryStalePooledConnection() {
        val byo = OkHttpClient()
        for (transport in listOf(OkHttpTransport.builder().build(), OkHttpTransport.create(byo))) {
            val opened = CountDownLatch(STALE_CONNECTIONS)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val response = MockResponse.Builder().body("ok")
                        if (request.url.encodedPath == "/burst") {
                            // Held until all have arrived, so each call opens a connection of its own.
                            opened.countDown()
                            opened.await(5, TimeUnit.SECONDS)
                            response.onResponseEnd(SocketEffect.CloseSocket())
                        }
                        return response.build()
                    }
                }
            val pool = Executors.newFixedThreadPool(STALE_CONNECTIONS)
            try {
                transport.use {
                    val pipeline = HttpPipeline.builder(it).install(Retry.builder().maxRetries(1).build()).build()
                    List(STALE_CONNECTIONS) {
                        pool.submit(Callable { pipeline.send(getRequest("/burst")).use { r -> r.body.string() } })
                    }.forEach { call -> assertEquals("ok", call.get(10, TimeUnit.SECONDS)) }

                    pipeline.send(getRequest("/after")).use { r -> assertEquals("ok", r.body.string()) }
                }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    /** A caller's pool loses its idle connections only when a connection broke, not to a host that is down or slow. */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun refusedAndEndedCallsLeaveIdleConnectionsPooled() {
        val byo = OkHttpClient()
        server.enqueue(MockResponse.Builder().body("ok").build())
        OkHttpTransport.create(byo).use { it.execute(getRequest("/warm"), Call.NONE).use { r -> r.body.string() } }
        assertEquals(1, byo.connectionPool.idleConnectionCount())
        val impatient = byo.newBuilder().readTimeout(Duration.ofMillis(200)).build()
        OkHttpTransport.create(impatient).use { transport ->
            ServerSocket(0, 2, InetAddress.getLoopbackAddress()).use { silent ->
                val slow = Request.get("http://127.0.0.1:${silent.localPort}/")
                assertInstanceOf(NetworkException::class.java, expectFailure { transport.execute(slow, Call.NONE) })
                // The transport cancels the OkHttp call at the call's deadline, which closes its socket.
                val options = RequestOptions.builder().timeout(Duration.ofMillis(100)).build()
                val pipeline = HttpPipeline.builder(OkHttpTransport.create(byo)).build()
                val timeout = expectFailure { pipeline.send(slow, options) }
                assertInstanceOf(org.dexpace.sdk.core.errors.CallTimeoutException::class.java, timeout)
                assertInstanceOf(DeadlineExceededException::class.java, timeout.cause)
            }
            val closedPort = ServerSocket(0).use { it.localPort }
            val refused = Request.get("http://127.0.0.1:$closedPort/")
            assertInstanceOf(NetworkException::class.java, expectFailure { transport.execute(refused, Call.NONE) })
            assertEquals(1, byo.connectionPool.idleConnectionCount())
        }
    }

    /**
     * The call's timeout also outlasts the read timeout of a caller's own client, over HTTP/1.1 and HTTP/2, and that
     * client's read timeout is back for the body, here one OkHttp inflates itself (TRANSPORT-5, TRANSPORT-31, #275).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun callTimeoutOutlastsTheReadTimeoutOfACallersClientUntilTheHeadersOnly() {
        for (protocol in listOf(Protocol.HTTP_1_1, Protocol.H2_PRIOR_KNOWLEDGE)) {
            MockWebServer().use { slow ->
                slow.protocols = listOf(protocol)
                slow.start()
                val late =
                    MockResponse.Builder()
                        .headersDelay(1, TimeUnit.SECONDS)
                        .addHeader("Content-Encoding", "gzip")
                        .body(Buffer().also { out -> GzipSink(out).buffer().use { it.writeUtf8("late-ok") } })
                slow.enqueue(late.build())
                slow.enqueue(late.bodyDelay(3, TimeUnit.SECONDS).build())
                slow.enqueue(late.build())
                val byo =
                    OkHttpClient.Builder()
                        .protocols(listOf(protocol))
                        .readTimeout(Duration.ofMillis(300))
                        .build()
                val request = Request.get(slow.url("/late").toString())
                val patient = RequestOptions.builder().timeout(Duration.ofSeconds(10)).maxRetries(0).build()
                OkHttpTransport.create(byo).use { transport ->
                    val pipeline = HttpPipeline.builder(transport).build()
                    pipeline.send(request, patient).use { assertEquals("late-ok", it.body.string(), "$protocol") }
                    pipeline.send(request, patient).use { response ->
                        val startNanos = System.nanoTime()
                        unwrapWireCause<NetworkException>(expectFailure { response.body.string() })
                        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                        assertTrue(elapsedMs < 2_500L, "$protocol: the 3 s stall must be cut, took $elapsedMs ms")
                    }
                    val impatient = RequestOptions.builder().maxRetries(0).build()
                    unwrapWireCause<NetworkException>(expectFailure { pipeline.send(request, impatient).close() })
                }
            }
        }
    }

    /**
     * A pooled HTTP/2 connection that died without closing is given up after attempts on it time out, also under an
     * attempt timeout longer than the client's read timeout: OkHttp checks the connection only when the timeout of
     * the stream passes, so the transport's own cancel must not come before it (#275).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun attemptTimeoutsOnADeadHttp2ConnectionLeadToANewOne() {
        MockWebServer().use { h2 ->
            h2.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
            h2.start()
            repeat(2) { h2.enqueue(MockResponse.Builder().body("ok").build()) }
            FirstConnectionDyingRelay(h2.port).use { relay ->
                val byo =
                    OkHttpClient.Builder()
                        .protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE))
                        .readTimeout(Duration.ofMillis(200))
                        .build()
                val retry = Retry.builder().maxRetries(5).build()
                val pipeline = HttpPipeline.builder(OkHttpTransport.create(byo)).install(retry).build()
                val request = Request.get("http://127.0.0.1:${relay.port}/")
                pipeline.send(request).use { assertEquals("ok", it.body.string()) }
                relay.isFirstDead = true
                val options = RequestOptions.builder().attemptTimeout(Duration.ofMillis(600)).build()
                pipeline.send(request, options).use { assertEquals("ok", it.body.string()) }
            }
        }
    }

    /** Relays connections to [target], and swallows the bytes of the first once [isFirstDead], leaving it open. */
    private class FirstConnectionDyingRelay(private val target: Int) : AutoCloseable {
        private val listener = ServerSocket(0, 2, InetAddress.getLoopbackAddress())
        private val pool = Executors.newCachedThreadPool()
        private val sockets = CopyOnWriteArrayList<Socket>()

        @Volatile
        var isFirstDead: Boolean = false
        val port: Int = listener.localPort

        init {
            pool.execute {
                var isFirst = true
                while (!listener.isClosed) {
                    val client = ignoringClose { listener.accept() } ?: break
                    val server = Socket(InetAddress.getLoopbackAddress(), target)
                    sockets.addAll(listOf(client, server))
                    val canDie = isFirst
                    pool.execute { ignoringClose { pump(client, server, canDie) } }
                    pool.execute { ignoringClose { pump(server, client, canDie) } }
                    isFirst = false
                }
            }
        }

        private fun pump(
            from: Socket,
            to: Socket,
            canDie: Boolean,
        ) {
            val bytes = ByteArray(8 * 1024)
            while (true) {
                val count = from.getInputStream().read(bytes)
                if (count == -1) {
                    break
                }
                if (!canDie || !isFirstDead) {
                    to.getOutputStream().write(bytes, 0, count)
                }
            }
        }

        private fun <T> ignoringClose(block: () -> T): T? =
            try {
                block()
            } catch (_: IOException) {
                null // The relay, or a peer, closed the socket.
            }

        override fun close() {
            listener.close()
            sockets.forEach { it.close() }
            pool.shutdownNow()
        }
    }

    /**
     * Over HTTP/2 closing OkHttp's request sink ends the stream normally, so a body of unknown length that fails
     * part-way must leave the sink open, or the server takes the part it received for the whole body (#277). A body
     * often closes the stream it writes to itself, also when it fails.
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS)
    fun failedBodyOfUnknownLengthNeverReachesAnHttp2ServerAsComplete() {
        val failing =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) {
                    sink.write(ByteArray(4096))
                    throw IOException("producer failed")
                }
            }
        val closing =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun writeTo(sink: BufferedSink) = sink.outputStream().use { _ -> failing.writeTo(sink) }
            }
        MockWebServer().use { h2 ->
            val dispatched = CopyOnWriteArrayList<String>()
            h2.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
            h2.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        dispatched.add(request.url.encodedPath)
                        return MockResponse.Builder().body("ok").build()
                    }
                }
            h2.start()
            val byo = OkHttpClient.Builder().protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE)).build()
            OkHttpTransport.create(byo).use { transport ->
                for (body in listOf(failing, closing)) {
                    val upload = Request.post(h2.url("/upload").toString(), body)
                    val failure = expectFailure { transport.execute(upload, Call.NONE).close() }
                    assertEquals("producer failed", failure.message)
                }
                transport.execute(Request.get(h2.url("/next").toString()), Call.NONE).close()
            }
            // The server records every request, an upload as one that failed: it is dispatched only when complete.
            repeat(3) { h2.takeRequest() }
            assertEquals(listOf("/next"), dispatched)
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
                    .address(InetSocketAddress(proxy.hostName, proxy.port))
                    .build()
            managedTransportWithProxy(proxyOptions).use { transport ->
                val req = Request.builder().method(Method.GET).url(URL("https://origin.invalid/secret")).build()
                val failure = expectFailure { transport.execute(req, Call.NONE).close() }
                assertInstanceOf(NetworkException::class.java, failure)
                assertTrue((failure as NetworkException).isRetryable)
            }
        }
    }

    private companion object {
        /** More than the attempts of a call under the default Retry, and no more than OkHttp keeps idle. */
        const val STALE_CONNECTIONS: Int = 4
    }
}
