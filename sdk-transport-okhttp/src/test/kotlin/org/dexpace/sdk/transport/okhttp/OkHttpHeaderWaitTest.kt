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
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.GzipSink
import okio.buffer
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.errors.CallTimeoutException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.testing.unwrapWireCause
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * A call's deadline in place of OkHttp's read timeout for the wait for response headers, and for nothing else
 * (TRANSPORT-5, TRANSPORT-31, TRANSPORT-37, #275). `HttpTransportContract` has the cases that hold of any transport.
 */
class OkHttpHeaderWaitTest {
    private val held = HeldCertificate.Builder().addSubjectAlternativeName("127.0.0.1").build()
    private val serverCertificates = HandshakeCertificates.Builder().heldCertificate(held).build()
    private val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()

    /** Also for a deadline past what OkHttp can hold, and where OkHttp inflates the body itself. */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun callTimeoutOutlastsTheReadTimeoutOfACallersClientUntilTheHeadersOnly() {
        for (wire in Wire.values()) {
            withServer(wire) { server ->
                val gzipped = Buffer().also { out -> GzipSink(out).buffer().use { it.writeUtf8("late-ok") } }
                val late = lateHeaders().addHeader("Content-Encoding", "gzip").body(gzipped)
                repeat(2) { server.enqueue(late.build()) }
                server.enqueue(late.bodyDelay(STALL_SECONDS, TimeUnit.SECONDS).build())
                server.enqueue(late.build())
                val pipeline = pipeline(client(wire).build())
                val request = Request.get(server.at("/late"))
                for (timeout in listOf(Duration.ofSeconds(10), Duration.ofDays(30))) {
                    pipeline.send(request, once().timeout(timeout).build()).use {
                        assertEquals("late-ok", it.body.string(), "$wire, $timeout")
                    }
                }
                pipeline.send(request, once().timeout(Duration.ofSeconds(10)).build()).use { response ->
                    assertCutBeforeTheStallEnds(wire) { response.body.string() }
                }
                unwrapWireCause<NetworkException>(
                    expectFailure { pipeline.send(request, once().build()).close() },
                )
            }
        }
    }

    /** A network interceptor of the caller's reads the body before an application interceptor sees the response. */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun readTimeoutBoundsABodyThatACallersNetworkInterceptorReads() {
        for (wire in Wire.values()) {
            withServer(wire) { server ->
                server.enqueue(lateHeaders().body("late").bodyDelay(STALL_SECONDS, TimeUnit.SECONDS).build())
                val reading =
                    Interceptor { chain ->
                        val response = chain.proceed(chain.request())
                        response.peekBody(Long.MAX_VALUE)
                        response
                    }
                val pipeline = pipeline(client(wire).addNetworkInterceptor(reading).build())
                val options = once().timeout(Duration.ofSeconds(10)).build()
                assertCutBeforeTheStallEnds(wire, allowance = LATE_MILLIS) {
                    pipeline.send(Request.get(server.at("/stall")), options).close()
                }
            }
        }
    }

    /** An interceptor may send a request of its own making, without the tags of the one it got. */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun callTimeoutOutlastsTheReadTimeoutWhereAnInterceptorRebuildsTheRequest() {
        withServer(Wire.HTTP_1) { server ->
            server.enqueue(lateHeaders().body("late-ok").build())
            val rebuilding =
                Interceptor { chain -> chain.proceed(okhttp3.Request.Builder().url(chain.request().url).build()) }
            val pipeline = pipeline(client(Wire.HTTP_1).addInterceptor(rebuilding).build())
            val options = once().timeout(Duration.ofSeconds(10)).build()
            pipeline.send(Request.get(server.at("/late")), options).use {
                assertEquals("late-ok", it.body.string())
            }
        }
    }

    /** The read timeout alone ends a TLS handshake that stalls, after which OkHttp can try the host's next address. */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun readTimeoutStillBoundsTheTlsHandshake() {
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { silent ->
            val pipeline = pipeline(client(Wire.HTTP_2_TLS).build())
            val options = once().timeout(Duration.ofSeconds(STALL_SECONDS)).build()
            assertCutBeforeTheStallEnds(Wire.HTTP_2_TLS) {
                pipeline.send(Request.get("https://127.0.0.1:${silent.localPort}/"), options).close()
            }
        }
    }

    /** Transports made from one client reuse each other's connections, over TLS too. */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    fun transportsOfOneClientShareItsTlsConnections() {
        withServer(Wire.HTTP_2_TLS) { server ->
            repeat(2) { server.enqueue(MockResponse.Builder().body("ok").build()) }
            val client = client(Wire.HTTP_2_TLS).build()
            repeat(2) {
                pipeline(client).send(Request.get(server.at("/"))).use { r -> r.body.string() }
            }
            assertEquals(1, client.connectionPool.connectionCount())
        }
    }

    /**
     * The deadline ends the wait also where the read timeout raised to it, which counts from the end of the
     * request, would end it only later.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun callTimeoutCountsFromTheStartOfASlowUpload() {
        for (wire in Wire.values()) {
            withServer(wire) { server ->
                server.enqueue(MockResponse.Builder().headersDelay(10, TimeUnit.SECONDS).build())
                val upload = Request.put(server.at("/upload"), slowBody(Duration.ofMillis(1_500)))
                val pipeline = pipeline(client(wire).build())
                val options = once().timeout(Duration.ofSeconds(2)).build()
                val startNanos = System.nanoTime()
                val failure = expectFailure { pipeline.send(upload, options).close() }
                val elapsedMs = elapsedMillisSince(startNanos)
                assertInstanceOf(CallTimeoutException::class.java, failure)
                assertTrue(elapsedMs in 2_000L until 3_000L, "$wire: the 2 s timeout ended the call at $elapsedMs ms")
            }
        }
    }

    /**
     * A pooled HTTP/2 connection that died without closing is given up after attempts on it time out, also under an
     * attempt timeout longer than the client's read timeout. OkHttp checks the connection only when the timeout of
     * the stream passes, which the transport's own cancel must not come before; where a slow upload leaves that too
     * little time, the transport drops the connection itself.
     */
    @Test
    @Timeout(value = 60, unit = TimeUnit.SECONDS)
    fun attemptTimeoutsOnADeadHttp2ConnectionLeadToANewOne() {
        for (wire in listOf(Wire.HTTP_2, Wire.HTTP_2_TLS)) {
            for (upload in listOf(null, slowBody(Duration.ofMillis(300)))) {
                withServer(wire) { server ->
                    repeat(2) { server.enqueue(MockResponse.Builder().body("ok").build()) }
                    FirstConnectionDyingRelay(server.port).use { relay ->
                        val client = client(wire).readTimeout(Duration.ofMillis(200)).build()
                        val retry = Retry.builder().maxRetries(5).build()
                        val pipeline = HttpPipeline.builder(OkHttpTransport.create(client)).install(retry).build()
                        val url = server.at("/").replace(":${server.port}/", ":${relay.port}/")
                        pipeline.send(Request.get(url)).use { assertEquals("ok", it.body.string()) }
                        relay.isFirstDead = true
                        val options = RequestOptions.builder().attemptTimeout(Duration.ofMillis(600)).build()
                        val request = if (upload == null) Request.get(url) else Request.put(url, upload)
                        pipeline.send(request, options).use { assertEquals("ok", it.body.string(), "$wire, $upload") }
                    }
                }
            }
        }
    }

    /** The transport can drop only an idle connection; OkHttp's own check also finds one another call waits on dead. */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun attemptTimeoutsFindAnHttp2ConnectionDeadThatAnotherCallWaitsOn() {
        val release = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        withServer(Wire.HTTP_2) { server ->
            val held = CountDownLatch(1)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.target == "/held") {
                            held.countDown()
                            release.await(20, TimeUnit.SECONDS)
                        }
                        return MockResponse.Builder().body("ok").build()
                    }
                }
            FirstConnectionDyingRelay(server.port).use { relay ->
                val client = client(Wire.HTTP_2).readTimeout(Duration.ofMillis(200)).build()
                val retry = Retry.builder().maxRetries(5).build()
                val pipeline = HttpPipeline.builder(OkHttpTransport.create(client)).install(retry).build()
                val url = "http://127.0.0.1:${relay.port}"
                val waiting = once().timeout(Duration.ofSeconds(20)).build()
                try {
                    pool.submit {
                        expectFailure {
                            pipeline.send(
                                Request.get("$url/held"),
                                waiting,
                            ).close()
                        }
                    }
                    assertTrue(held.await(10, TimeUnit.SECONDS))
                    relay.isFirstDead = true
                    val options = RequestOptions.builder().attemptTimeout(Duration.ofMillis(600)).build()
                    pipeline.send(Request.get("$url/next"), options).use { assertEquals("ok", it.body.string()) }
                } finally {
                    release.countDown()
                    pool.shutdownNow()
                }
            }
        }
    }

    private enum class Wire(val protocols: List<Protocol>, val isTls: Boolean) {
        HTTP_1(listOf(Protocol.HTTP_1_1), isTls = false),
        HTTP_2(listOf(Protocol.H2_PRIOR_KNOWLEDGE), isTls = false),
        HTTP_2_TLS(listOf(Protocol.HTTP_2, Protocol.HTTP_1_1), isTls = true),
    }

    private fun withServer(
        wire: Wire,
        block: (MockWebServer) -> Unit,
    ) {
        MockWebServer().use { server ->
            server.protocols = wire.protocols
            if (wire.isTls) {
                server.useHttps(serverCertificates.sslSocketFactory())
            }
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            block(server)
        }
    }

    /** By address, as the certificate names it; `MockWebServer.url` has whatever name the machine gives that. */
    private fun MockWebServer.at(path: String): String = url(path).newBuilder().host("127.0.0.1").build().toString()

    /** A client with a read timeout shorter than [lateHeaders] takes. */
    private fun client(wire: Wire): OkHttpClient.Builder =
        OkHttpClient.Builder()
            .protocols(wire.protocols)
            .sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
            .readTimeout(Duration.ofMillis(300))

    private fun pipeline(client: OkHttpClient): HttpPipeline =
        HttpPipeline.builder(OkHttpTransport.create(client)).build()

    private fun once(): RequestOptions.Builder = RequestOptions.builder().maxRetries(0)

    private fun lateHeaders(): MockResponse.Builder =
        MockResponse.Builder().headersDelay(LATE_MILLIS, TimeUnit.MILLISECONDS)

    private fun slowBody(pause: Duration): RequestBody =
        object : RequestBody() {
            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = 4L

            override fun isReplayable(): Boolean = true

            override fun writeTo(sink: BufferedSink) {
                Thread.sleep(pause.toMillis())
                sink.write(ByteArray(4))
            }
        }

    private fun assertCutBeforeTheStallEnds(
        wire: Wire,
        allowance: Long = 0,
        block: () -> Unit,
    ) {
        val startNanos = System.nanoTime()
        unwrapWireCause<NetworkException>(expectFailure(block))
        val elapsedMs = elapsedMillisSince(startNanos) - allowance
        val bound = TimeUnit.SECONDS.toMillis(STALL_SECONDS) - 500
        assertTrue(elapsedMs < bound, "$wire: the 300 ms read timeout must cut the stall, took $elapsedMs ms")
    }

    private fun elapsedMillisSince(startNanos: Long): Long =
        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

    private fun expectFailure(block: () -> Unit): Throwable =
        try {
            block()
            null
        } catch (e: Exception) {
            e
        } ?: throw AssertionError("expected a failure")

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

    private companion object {
        const val LATE_MILLIS: Long = 1_000L
        const val STALL_SECONDS: Long = 3L
    }
}
