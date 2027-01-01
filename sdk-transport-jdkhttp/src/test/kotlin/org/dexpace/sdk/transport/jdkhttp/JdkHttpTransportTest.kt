/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.junit5.StartStop
import okio.Buffer
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.withIoProvider
import org.dexpace.sdk.plugin.testing.assertDroppedHeaderLoggingModes
import org.dexpace.sdk.transport.jdkhttp.internal.JdkRequestBodyAdapter
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.io.UncheckedIOException
import java.net.Authenticator
import java.net.CookieHandler
import java.net.InetSocketAddress
import java.net.ProxySelector
import java.net.ServerSocket
import java.net.URL
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Duration
import java.util.Optional
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLParameters
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * MockWebServer-driven matrix exercising [JdkHttpTransport] over [org.dexpace.sdk.core.client.HttpTransport].
 *
 * Streaming body coverage exercises both branches of the `JdkRequestBodyAdapter` threshold:
 *  - 1 KB / 32 KB → eager (`BodyPublishers.ofByteArray`)
 *  - 100 KB / 5 MB → piped (`BodyPublishers.ofInputStream`, re-declared through
 *    `BodyPublishers.fromPublisher` when the length is known)
 *
 * The 5 MB streaming case uses pre-allocated byte arrays; the assertion is MD5 round-trip
 * to keep test memory bounded.
 *
 * Tests that inject a custom provider swap the process-wide [Io.provider] via `withIoProvider`
 * (restored in `finally`), so this test class assumes sequential test execution.
 */
class JdkHttpTransportTest {
    @StartStop
    private val server = MockWebServer()

    private lateinit var transport: JdkHttpTransport

    @BeforeTest
    fun setUp() {
        // HTTP/1.1 default — MockWebServer's plaintext server speaks HTTP/1.1 and the JDK
        // falls back to it when ALPN negotiation is unavailable on plaintext sockets.
        transport =
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .build()
    }

    // -------- sync golden paths --------

    @Test
    fun `executeGetReturnsBody`() {
        server.enqueue(MockResponse.Builder().code(200).body("hello").build())
        val request = simpleGet("/sync")
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("hello", response.body.source().readUtf8())
        }
    }

    @Test
    fun `executePostSendsBody`() {
        server.enqueue(MockResponse.Builder().code(201).build())
        val payload = "request-body-bytes"
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/echo").toUrl())
                .body(RequestBody.create(payload, CommonMediaTypes.TEXT_PLAIN))
                .build()
        transport.execute(request).use { response ->
            assertEquals(201, response.status.code)
        }
        val recorded = server.takeRequest()
        assertEquals(payload, recorded.body?.utf8())
        assertEquals("/echo", recorded.url.encodedPath)
    }

    @Test
    fun `a URL naming port 65535 is sent with that port`() {
        // 65535 is the top of the TCP port range: canSend accepts it, so execute must send it rather
        // than refuse it (TRANSPORT-38). Through an HTTP proxy the absolute-form target keeps the port.
        server.enqueue(MockResponse.Builder().code(200).body("top-port").build())
        val url = URL("http://downstream.example:65535/top-port")
        assertTrue(transport.canSend(url), "canSend must accept port 65535")
        proxiedTransport().use { proxied ->
            proxied.execute(Request.builder().method(Method.GET).url(url).build()).use { response ->
                assertEquals("top-port", response.body.string())
            }
        }
        val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("http://downstream.example:65535/top-port", recorded.target)
    }

    // -------- body on a body-forbidden method (GET/HEAD/TRACE/CONNECT) --------

    @Test
    fun `bodyOnForbiddenMethodIsRejectedBeforeDispatch`() {
        // The JDK builder ignores a body on GET/HEAD/TRACE, silently dropping it — and the eager
        // JdkRequestBodyAdapter path would already have drained a small consume-once body into a byte
        // array that is then discarded. The SDK rejects the body at request construction
        // (Request.Builder.build), so such a request is never built and never reaches the
        // transport, and no body is consumed for nothing.
        for (method in listOf(Method.GET, Method.HEAD, Method.TRACE, Method.CONNECT)) {
            assertFailsWith<IllegalArgumentException>("expected rejection for $method") {
                Request.builder()
                    .method(method)
                    .url(server.url("/forbidden-body").toUrl())
                    .body(RequestBody.create("x", CommonMediaTypes.TEXT_PLAIN))
                    .build()
            }
        }
    }

    @Test
    fun `bodylessGetDispatchesWithNoBody`() {
        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.GET)
                .url(server.url("/bodyless-get").toUrl())
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }
        val recorded = server.takeRequest()
        assertEquals("GET", recorded.method)
        assertEquals("", recorded.body?.utf8() ?: "")
        assertEquals("/bodyless-get", recorded.url.encodedPath)
    }

    // -------- async golden paths --------

    @Test
    fun `executeAsyncReturnsBody`() {
        server.enqueue(MockResponse.Builder().code(200).body("async-hello").build())
        val request = simpleGet("/async-get")
        val future = transport.executeAsync(request, Call.NONE).toCompletableFuture()
        val response = future.get(5, TimeUnit.SECONDS)
        response.use {
            assertEquals(200, it.status.code)
            assertEquals("async-hello", it.body.source().readUtf8())
        }
    }

    @Test
    fun `executeAsyncPostSendsBody`() {
        server.enqueue(MockResponse.Builder().code(202).build())
        val payload = "async-request-bytes"
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/async-echo").toUrl())
                .body(RequestBody.create(payload, CommonMediaTypes.TEXT_PLAIN))
                .build()
        val response = transport.executeAsync(request, Call.NONE).toCompletableFuture().get(5, TimeUnit.SECONDS)
        response.use {
            assertEquals(202, it.status.code)
        }
        val recorded = server.takeRequest()
        assertEquals(payload, recorded.body?.utf8())
    }

    // -------- per-call RequestOptions.timeout --------

    @Test
    fun `perCallTimeoutFiresOnSlowResponse`() {
        // A short per-attempt timeout replaces the transport's 30s default response timeout for this
        // request only. The headers delay comfortably exceeds the 200ms budget, so the JDK's
        // per-request timeout fires and surfaces as an IOException (NetworkException).
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("late")
                .headersDelay(800, TimeUnit.MILLISECONDS)
                .build(),
        )
        val options = RequestOptions.builder().attemptTimeout(Duration.ofMillis(200)).build()
        val ex =
            assertFails {
                Sender.of(transport).send(simpleGet("/slow-percall"), options).close()
            }
        org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(ex)
    }

    @Test
    fun `perCallTimeoutHonouredWhenGenerousAndAbsent`() {
        // Contrast: the SAME per-call mechanism with a generous budget does NOT prematurely fail a
        // moderately slow response, proving the configured duration is honoured. A second request
        // with EMPTY options (no per-call override, so the 30s default applies) also succeeds —
        // the no-override path is unchanged.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("on-time")
                .headersDelay(150, TimeUnit.MILLISECONDS)
                .build(),
        )
        val generous = RequestOptions.builder().attemptTimeout(Duration.ofSeconds(10)).build()
        Sender.of(transport).send(simpleGet("/generous-percall"), generous).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("on-time", response.body.source().readUtf8())
        }

        server.enqueue(MockResponse.Builder().code(200).body("empty-opts").build())
        Sender.of(transport).send(simpleGet("/empty-opts"), RequestOptions.EMPTY).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("empty-opts", response.body.source().readUtf8())
        }
    }

    @Test
    fun `perCallTimeoutFiresOnSlowResponseAsync`() {
        // Async mirror: the per-call timeout is set on the per-request builder, so the returned
        // future completes exceptionally.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("late")
                .headersDelay(800, TimeUnit.MILLISECONDS)
                .build(),
        )
        val executor = Executors.newSingleThreadExecutor()
        try {
            val options = RequestOptions.builder().attemptTimeout(Duration.ofMillis(200)).build()
            val future = Sender.of(transport).sendAsync(simpleGet("/slow-percall-async"), options, executor)
            val ex = assertFails { future.get(5, TimeUnit.SECONDS) }
            assertTrue(ex is ExecutionException, "expected ExecutionException, got ${ex::class}")
            org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(ex.cause!!)
        } finally {
            executor.shutdownNow()
        }
    }

    // -------- async adaptation failures --------

    @Test
    fun `executeAsyncDeliversAdaptationFailureThroughFuture`() {
        // A CONNECT request makes request adaptation throw synchronously inside executeAsync
        // (the JDK client reserves CONNECT for internal tunnelling). The contract is that
        // executeAsync completes exceptionally on error, so the failure must arrive through the
        // returned future — a future-composing caller's .exceptionally/.handle would never
        // observe a synchronous throw.
        val request =
            Request.builder()
                .method(Method.CONNECT)
                .url(server.url("/async-adapt-fail").toUrl())
                .build()
        // Must return a future rather than throwing on the caller's thread.
        val future = transport.executeAsync(request, Call.NONE).toCompletableFuture()
        // Completion is synchronous, not merely eventual: the future is already completed
        // exceptionally on return, before anything is awaited.
        assertTrue(
            future.isCompletedExceptionally,
            "adaptation failure must complete the future exceptionally synchronously on return",
        )
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertTrue(
            ex.cause is IllegalArgumentException,
            "adaptation failure must surface as the future's cause, was: ${ex.cause?.let { it::class }}",
        )
        // Assert the message so an unrelated IllegalArgumentException cannot satisfy the test.
        // RequestAdapter rejects CONNECT with "java.net.http.HttpClient does not support
        // user-issued CONNECT requests."
        assertTrue(
            ex.cause?.message?.contains("does not support user-issued CONNECT requests") == true,
            "expected the JDK CONNECT-rejection message, was: ${ex.cause?.message}",
        )
    }

    @Test
    fun `executeAsyncRoutesSynchronousDispatchThrowThroughFuture`() {
        // `sendAsync`'s contract does not promise that every failure is delivered through the
        // returned future — a client may throw synchronously on the caller's thread. The dispatch
        // path runs after a successful adaptation, so this injects a client whose `sendAsync`
        // throws to exercise the post-adapt guard deterministically on every JDK. (The stock JDK
        // client instead returns an already-failed future for, e.g., a closed client; the bridge
        // propagates that and it never reaches the guard, so a real closed client cannot prove
        // this path. The test double does.) The failure must arrive through the returned future,
        // never escape executeAsync on the caller's thread.
        val boom = IllegalStateException("synchronous dispatch failure")
        val throwingTransport = JdkHttpTransport.create(SyncThrowingDispatchClient(boom))

        // Must return a future rather than throwing on the caller's thread.
        val future = throwingTransport.executeAsync(simpleGet("/async-dispatch-throw"), Call.NONE).toCompletableFuture()
        // Completion is synchronous, not merely eventual: the future is already completed
        // exceptionally on return, before anything is awaited.
        assertTrue(
            future.isCompletedExceptionally,
            "a synchronous dispatch throw must complete the future exceptionally synchronously on return",
        )
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertEquals(
            boom,
            ex.cause,
            "the dispatch throw must surface verbatim as the future's cause, was: ${ex.cause}",
        )
    }

    // -------- headers round-trip --------

    @Test
    fun `headersRoundTrip`() {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("X-Single", "one")
                .addHeader("Set-Cookie", "a=1")
                .addHeader("Set-Cookie", "b=2")
                .build(),
        )
        val request =
            Request.builder()
                .method(Method.GET)
                .url(server.url("/headers").toUrl())
                .addHeader("Authorization", "Bearer token-123")
                .addHeader("Accept", "application/json")
                .addHeader("X-Custom", "alpha")
                .addHeader("X-Custom", "beta")
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("one", response.headers.get("X-Single"))
            val cookies = response.headers.values("Set-Cookie")
            assertTrue(cookies.containsAll(listOf("a=1", "b=2")), "expected cookies in $cookies")
        }
        val recorded = server.takeRequest()
        assertEquals("Bearer token-123", recorded.headers["Authorization"])
        assertEquals("application/json", recorded.headers["Accept"])
        val xCustomValues = recorded.headers.values("X-Custom")
        assertTrue(xCustomValues.containsAll(listOf("alpha", "beta")), "expected both custom values in $xCustomValues")
    }

    @Test
    fun `inboundResponseHeaderWithNonAsciiValueIsPreserved`() {
        // RFC 7230 permits obs-text (0x80+) in a field-value — e.g. a Latin-1 Content-Disposition
        // filename — and the JDK client decodes response header bytes as ISO-8859-1, surfacing them.
        // The response adapter must preserve the header, not silently drop it (the strict outbound
        // grammar would reject it; the inbound path relaxes only the ASCII restriction).
        val eAcute = 233.toChar() // 'é' (U+00E9)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                // addHeaderLenient bypasses MockWebServer's own strict value grammar so the raw
                // obs-text byte reaches the wire, exactly as a real server would send it.
                .addHeaderLenient("Content-Disposition", "attachment; filename=\"caf" + eAcute + ".pdf\"")
                .build(),
        )
        val request = Request.builder().method(Method.GET).url(server.url("/obs-text").toUrl()).build()
        transport.execute(request).use { response ->
            val value = response.headers.get("Content-Disposition")
            assertNotNull(value, "obs-text response header must be preserved, not dropped")
            assertTrue(value.any { it.code >= 0x80 }, "the non-ASCII byte must survive: $value")
        }
    }

    // -------- restricted headers --------

    @Test
    fun `restrictedHeadersAreDropped`() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        // A representative slice of the restricted headers — Content-Length, Host,
        // Transfer-Encoding, Connection. The JDK client throws IllegalArgumentException at
        // `HttpRequest.Builder.header(...)` if any of these are set; verifying that this
        // transport's adaptation step builds a valid request (i.e. no exception leaks out) is
        // the primary assertion. The server-side checks confirm the values were not used.
        // (Expect/Upgrade are covered separately in `expectHeaderDoesNotCrashTheRequest`.)
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/restricted").toUrl())
                .body(RequestBody.create("payload", CommonMediaTypes.TEXT_PLAIN))
                .addHeader("Content-Length", "999")
                .addHeader("Host", "bogus.example")
                .addHeader("Transfer-Encoding", "chunked")
                .addHeader("Connection", "close")
                .addHeader("X-Pass-Through", "kept")
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }
        val recorded = server.takeRequest()
        // JDK recomputes Content-Length from the actual body bytes.
        assertEquals("7", recorded.headers["Content-Length"], "Content-Length should match payload")
        // Host should be the MockWebServer address, not the bogus value supplied.
        val host = recorded.headers["Host"]
        assertNotNull(host)
        assertTrue(!host.contains("bogus.example"), "Host should be recomputed from URL, was $host")
        // Pass-through header still reaches the server.
        assertEquals("kept", recorded.headers["X-Pass-Through"])
    }

    @Test
    fun `headerRejectedByJdkIsDroppedNotThrown`() {
        // The SDK model layer permits any printable-ASCII header name (it rejects only control and
        // non-ASCII bytes), but the JDK's field-name grammar rejects a non-token byte. The adapter
        // must drop it rather than let the unchecked IllegalArgumentException escape execute()'s
        // @Throws(IOException) contract — the same drop-and-log path the OkHttp adapter mirrors. A
        // space (0x20) is a model-valid, non-token name byte; built with toChar() so it is
        // unambiguous in source.
        val space = 32.toChar() // 0x20: printable ASCII the model permits, but not an RFC 7230 token char
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val request =
            Request.builder()
                .method(Method.GET)
                .url(server.url("/non-token-name").toUrl())
                .addHeader("X-Uni" + space + "code", "plain")
                .addHeader("X-Pass-Through", "kept")
                .build()
        // execute must NOT throw; the rejected header is simply absent on the wire.
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }
        val recorded = server.takeRequest()
        assertNull(recorded.headers["X-Uni" + space + "code"], "non-token name must be dropped")
        assertEquals("kept", recorded.headers["X-Pass-Through"])
    }

    @Test
    fun `isNonBlockingReturnsTrue`() {
        assertTrue(transport.isNonBlocking(), "JdkHttpTransport provides non-blocking executeAsync")
    }

    @Test
    fun `droppedHeaderLoggingPolicyIsWiredThroughBuilderAndCreate`() {
        // End-to-end forwarding test for DroppedHeaderLogging across Builder and create(); the
        // per-mode dedup rules themselves are also unit-tested in OutboundHeaderPolicyTest.
        val byoClient =
            HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build()
        try {
            assertDroppedHeaderLoggingModes(
                server = server,
                loggerName = "test.jdkhttp.dropped-header",
                eventName = "transport.jdkhttp.header.rejected",
                factories =
                    linkedMapOf(
                        "builder" to { policy ->
                            JdkHttpTransport.builder()
                                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                                .droppedHeaderLogging(policy)
                                .build()
                        },
                        "create" to { policy -> JdkHttpTransport.create(byoClient, droppedHeaderLogging = policy) },
                    ),
            )
        } finally {
            (byoClient as? AutoCloseable)?.close()
        }
    }

    @Test
    fun `headerRejectedByJdkIsDroppedNotThrownAsync`() {
        // The adapter runs on the async path too. A header the JDK rejects (here a non-token name
        // carrying an interior space) must be dropped so the future completes normally (not
        // exceptionally) and the request still dispatches — mirroring the sync drop-not-throw path
        // and the OkHttp transport's async coverage.
        val space = 32.toChar() // 0x20: model-valid printable ASCII, not an RFC 7230 token char
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val request =
            Request.builder()
                .method(Method.GET)
                .url(server.url("/non-token-name-async").toUrl())
                .addHeader("X-Uni" + space + "code", "plain")
                .addHeader("X-Pass-Through", "kept")
                .build()
        val response = transport.executeAsync(request, Call.NONE).toCompletableFuture().get(5, TimeUnit.SECONDS)
        response.use {
            assertEquals(200, it.status.code)
        }
        val recorded = server.takeRequest()
        assertNull(recorded.headers["X-Uni" + space + "code"], "non-token name must be dropped")
        assertEquals("kept", recorded.headers["X-Pass-Through"])
    }

    @Test
    fun `expectHeaderDoesNotCrashTheRequest`() {
        // `Expect` is in the JDK's disallowed-header set — setting it directly on
        // HttpRequest.Builder throws IllegalArgumentException. The adapter must pre-drop it
        // (`RequestAdapter.RESTRICTED_HEADERS`) so a user-set `Expect: 100-continue` never reaches the builder
        // and the request completes normally.
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/expect").toUrl())
                .body(RequestBody.create("payload", CommonMediaTypes.TEXT_PLAIN))
                .addHeader("Expect", "100-continue")
                .addHeader("Upgrade", "h2c")
                .addHeader("X-Pass-Through", "kept")
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code, "Expect/Upgrade must be dropped, not crash the request")
            assertEquals("ok", response.body.source().readUtf8())
        }
        val recorded = server.takeRequest()
        // The dropped headers must not appear on the wire; the pass-through header must.
        assertTrue(recorded.headers["Expect"] == null, "Expect must have been dropped before dispatch")
        assertTrue(recorded.headers["Upgrade"] == null, "Upgrade must have been dropped before dispatch")
        assertEquals("kept", recorded.headers["X-Pass-Through"])
    }

    @Test
    fun `vendorStatusCode520IsSurfacedAndNotLeaked`() {
        // Cloudflare 520 is outside the named-status enum. `Status.fromCode` is total, so the
        // adapter surfaces it as a plain Status(520) instead of throwing before the body is
        // wrapped — the response (and its body) must round-trip and close cleanly.
        server.enqueue(MockResponse.Builder().code(520).body("origin-error").build())
        val request = simpleGet("/vendor-520")
        transport.execute(request).use { response ->
            assertEquals(520, response.status.code, "vendor status 520 must surface, not fail the response")
            assertEquals("origin-error", response.body.source().readUtf8())
        }
    }

    // -------- request body streaming --------

    @Test
    fun `requestBodyStreamingEager`() {
        // Eager path: bodies ≤ 64 KiB are copied into memory through an Io.provider sink and
        // shipped as BodyPublishers.ofByteArray. The 1 KB / 32 KB choices straddle the threshold
        // from below.
        val sizes = listOf(1024, 32 * 1024)
        for (size in sizes) {
            val bytes = randomBytes(size, seed = size.toLong())
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/stream-up-eager-$size").toUrl())
                    .body(RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM))
                    .build()
            transport.execute(request).use { it.body.source().readByteArray() }
            val recorded = server.takeRequest()
            val received = recorded.body?.toByteArray() ?: ByteArray(0)
            assertEquals(md5(bytes), md5(received), "eager-path round-trip mismatch at size=$size")
        }
    }

    @Test
    fun `emptyBodyIsSentWithZeroContentLength`() {
        // A zero-length body takes the eager path (0 is within 0..64 KiB) and its in-memory copy is
        // empty: the request must still go out, framed with Content-Length: 0 and no body.
        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/empty-body").toUrl())
                .body(RequestBody.create(ByteArray(0), CommonMediaTypes.APPLICATION_OCTET_STREAM))
                .build()
        transport.execute(request).use { assertEquals(200, it.status.code) }
        val recorded = server.takeRequest()
        assertEquals("0", recorded.headers["Content-Length"])
        assertNull(recorded.headers["Transfer-Encoding"], "an empty body must not be chunked")
        assertEquals(0L, recorded.bodySize)
    }

    @Test
    fun `requestBodyStreamingPiped`() {
        // Streaming path: bodies > 64 KiB use BodyPublishers.ofInputStream with a piped pair
        // and a daemon writer thread. The 100 KB / 5 MB choices straddle the threshold from
        // above; 5 MB is large enough that the producer/consumer ordering matters (single
        // chunk would not exercise the pipe buffer cycle).
        val sizes = listOf(100 * 1024, 5 * 1024 * 1024)
        for (size in sizes) {
            val bytes = randomBytes(size, seed = -size.toLong())
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/stream-up-piped-$size").toUrl())
                    .body(RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM))
                    .build()
            transport.execute(request).use { it.body.source().readByteArray() }
            val recorded = server.takeRequest()
            val received = recorded.body?.toByteArray() ?: ByteArray(0)
            assertEquals(md5(bytes), md5(received), "piped-path round-trip mismatch at size=$size")
        }
    }

    // -------- streaming publisher re-subscription --------

    @Test
    fun `streamingPublisherSurvivesResubscription`() {
        // The JDK re-acquires the BodyPublisher's InputStream once per subscription and
        // re-subscribes on internal resends (a redirect it follows, a 407 proxy-auth retry). The
        // supplier must therefore generate a fresh pipe + writer per subscription so a replayable
        // body produces the full bytes every time — not an exhausted/empty stream on resend.
        // This is the publisher-level check: it drives the publisher directly, draining a > 64 KiB
        // replayable body twice. The transport-level 407 resend is covered by
        // proxyAuthResendReplaysOrRefusesTheBody.
        val bytes = randomBytes(128 * 1024, seed = 4242L)
        val body = RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM)
        val publisher = JdkRequestBodyAdapter.adaptBody(body)

        val first = drainPublisher(publisher)
        assertContentEquals(bytes, first, "first subscription must yield the full streaming body")

        // Re-subscribe: the same publisher must generate a fresh stream and replay the full body.
        val second = drainPublisher(publisher)
        assertContentEquals(bytes, second, "re-subscription must yield the full streaming body again")
    }

    @Test
    fun `streamingBodyRoundTripsThroughTransport`() {
        // End-to-end confirmation that the per-subscription streaming path delivers a > 64 KiB
        // replayable body intact over the real transport, not just in the direct-publisher test.
        val bytes = randomBytes(256 * 1024, seed = -7L)
        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/stream-resub").toUrl())
                .body(RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM))
                .build()
        transport.execute(request).use { it.body.source().readByteArray() }
        val recorded = server.takeRequest()
        val received = recorded.body?.toByteArray() ?: ByteArray(0)
        assertEquals(md5(bytes), md5(received), "streaming body must round-trip intact")
    }

    @Test
    fun `nonReplayableStreamingBodyIsNotBufferedUpFront`() {
        // The core regression for #113: a non-replayable streaming body (> 64 KiB or of unknown
        // length, so it takes the piped path) must stream straight from its source. The old
        // behaviour forced the body replayable via toReplayable() inside adaptBody — draining the
        // ENTIRE body into an in-memory Buffer before a single byte was published. The decisive,
        // non-flaky signal: after adaptBody() returns, the body's writeTo must NOT have been invoked
        // at all (the first writeTo only happens later, on the per-subscription writer thread).
        // Under the old buffering path, writeTo had already run to completion by then.
        val total = 4L * 1024L * 1024L // 4 MiB — far above the eager threshold
        for (declaredLength in listOf(total, -1L)) {
            val body =
                CountingNonReplayableBody(total, CommonMediaTypes.APPLICATION_OCTET_STREAM, declaredLength)

            val publisher = JdkRequestBodyAdapter.adaptBody(body)
            assertEquals(
                0L,
                body.bytesWritten(),
                "non-replayable streaming body (declared length $declaredLength) must NOT be drained up front",
            )
            assertEquals(declaredLength, publisher.contentLength(), "the publisher must report the declared length")

            // Not draining up front is not enough: the body must also stream under backpressure.
            // With a single item requested, the writer may run only as far as the 8 KiB pipe, the
            // sink's segment and the JDK's read buffer allow, never through the whole 4 MiB.
            val subscriber = SteppedSubscriber()
            publisher.subscribe(subscriber)
            subscriber.request(1)
            Thread.sleep(300)
            assertTrue(
                body.bytesWritten() < 256L * 1024L,
                "declared length $declaredLength: with one item requested the writer must stay bounded " +
                    "by the pipe, but it wrote ${body.bytesWritten()} bytes",
            )

            // And it still streams the full body once the rest is requested.
            subscriber.request(Long.MAX_VALUE)
            subscriber.awaitTermination()
            assertEquals(total, subscriber.bytesReceived(), "the full body must stream to the subscriber")
            assertEquals(total, body.bytesWritten(), "writeTo must have produced exactly the declared bytes")
        }
    }

    @Test
    fun `knownLengthStreamingBodyIsSentWithContentLength`() {
        // #241: ofInputStream always reports an unknown length, so without re-declaring it every
        // body above the 64 KiB eager threshold went out chunked — which servers requiring a length
        // (S3 presigned PUTs, Azure Blob) reject. A known-length streaming body, replayable or
        // one-shot, must carry its declared Content-Length and no Transfer-Encoding.
        val size = 256 * 1024
        val bytes = randomBytes(size, seed = 241L)
        val bodies =
            listOf(
                "replayable" to RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM),
                "one-shot" to
                    CountingNonReplayableBody(
                        size.toLong(),
                        CommonMediaTypes.APPLICATION_OCTET_STREAM,
                        declaredLength = size.toLong(),
                    ),
            )
        for ((label, body) in bodies) {
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.PUT)
                    .url(server.url("/known-length-$label").toUrl())
                    .body(body)
                    .build()
            transport.execute(request).use { assertEquals(200, it.status.code) }
            val recorded = server.takeRequest()
            assertEquals(size.toString(), recorded.headers["Content-Length"], "$label: Content-Length")
            assertNull(recorded.headers["Transfer-Encoding"], "$label: a known-length body must not be chunked")
            assertEquals(size.toLong(), recorded.bodySize, "$label: body size")
        }
    }

    @Test
    fun `unknownLengthStreamingBodyIsSentChunked`() {
        // A body of unknown length has no length to declare, so it streams chunked (HTTP/1.1) —
        // and, being a one-shot body, without being buffered first (see
        // nonReplayableStreamingBodyIsNotBufferedUpFront).
        val total = 256L * 1024L
        val body = CountingNonReplayableBody(total, CommonMediaTypes.APPLICATION_OCTET_STREAM, declaredLength = -1L)
        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/unknown-length").toUrl())
                .body(body)
                .build()
        transport.execute(request).use { assertEquals(200, it.status.code) }
        val recorded = server.takeRequest()
        assertEquals("chunked", recorded.headers["Transfer-Encoding"])
        assertNull(recorded.headers["Content-Length"], "an unknown-length body has no Content-Length")
        assertEquals(total, recorded.bodySize)
    }

    @Test
    fun `bodyThatClosesItsOwnSinkIsSentWhole`() {
        // RequestBody.writeTo does not forbid closing the sink, and common idioms do it:
        // `sink.outputStream().use { }`, gzip wrappers, Jackson's writeValue(OutputStream) with its
        // default AUTO_CLOSE_TARGET. A body that writes everything and then closes its sink must be
        // sent whole and succeed, on the eager path (16 KiB) and the streaming path (256 KiB, known
        // and unknown length): the writer must not mistake the body's own close for a failure, and
        // must still release a known-length body's withheld final byte. The writer's own trailing
        // sink.close() is a no-op on the already-closed sink; ending it with a flush instead would
        // throw ("sink closed" directly, "closed" through outputStream()) and, since the close shield
        // keeps the pipe open until the writer records that failure, fail every such send.
        val cases = listOf(16 * 1024 to 16L * 1024L, 256 * 1024 to 256L * 1024L, 256 * 1024 to -1L)
        for ((size, declaredLength) in cases) {
            val bytes = randomBytes(size, seed = size.toLong() + declaredLength)
            for (viaOutputStream in listOf(true, false)) {
                val label = "size=$size declaredLength=$declaredLength viaOutputStream=$viaOutputStream"
                server.enqueue(MockResponse.Builder().code(200).build())
                val request =
                    Request.builder()
                        .method(Method.PUT)
                        .url(server.url("/closes-own-sink").toUrl())
                        .body(SinkClosingBody(bytes, declaredLength, viaOutputStream))
                        .build()
                transport.execute(request).use { assertEquals(200, it.status.code, label) }
                val recorded = server.takeRequest()
                assertContentEquals(bytes, recorded.body?.toByteArray(), "$label: body")
                if (declaredLength >= 0) {
                    assertEquals(size.toString(), recorded.headers["Content-Length"], "$label: Content-Length")
                    assertNull(recorded.headers["Transfer-Encoding"], "$label: must not be chunked")
                } else {
                    assertEquals("chunked", recorded.headers["Transfer-Encoding"], "$label: chunked")
                }
            }
        }
    }

    @Test
    fun `knownLengthBodyThatWritesTooFewBytesFailsTheSend`() {
        // The writer checks for a short body before closing the pipe so our non-retryable
        // NetworkException decides ahead of the JDK's own retryable declared-length check,
        // and fails promptly rather than waiting for the 30 s response timeout.
        val declared = 128L * 1024L
        val body =
            CountingNonReplayableBody(
                total = 96L * 1024L,
                mediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM,
                declaredLength = declared,
            )
        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/short-body").toUrl())
                .body(body)
                .build()
        val startNanos = System.nanoTime()
        val ex =
            assertFailsWith<NetworkException> {
                transport.execute(request).close()
            }
        val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        assertTrue(elapsedMillis < 10_000L, "the send must fail promptly, took $elapsedMillis ms")
        assertFalse(ex.isRetryable, "short known-length body must not be retryable, got $ex")
        assertTrue(ex.mayHaveReachedServer, "streamed short body may have sent bytes on the wire")
        val chain = generateSequence<Throwable>(ex) { it.cause }.toList()
        assertTrue(
            chain.any { it.message?.contains("fewer than its declared length") == true },
            "the writer's declared-length check must reject the short body, chain was: $chain",
        )
        assertTrue(chain.none { it is java.net.http.HttpTimeoutException }, "must not be a timeout: $chain")
    }

    @Test
    fun `knownLengthStreamingBodyThatWritesTooManyBytesFailsTheSend`() {
        // The mirror of the short-body case: a body that writes MORE than it declared must fail the
        // send rather than be cut off at the declared length. The writer stops at the declared
        // length itself, so the over-long body fails with a clear non-retryable NetworkException and
        // its writer is not left parked on a pipe that the JDK stopped reading after rejecting the
        // extra bytes. 100 KiB is not a multiple of the body's 8 KiB chunk, so the accepted prefix
        // stops short of it; 96 KiB is (12 chunks), so the body produces exactly the declared length
        // before overrunning — the send must still fail, promptly, rather than succeed, and the
        // withheld final byte keeps the server from receiving a complete request.
        for (declared in listOf(100L * 1024L, 96L * 1024L)) {
            val writerExited = CountDownLatch(1)
            val body =
                CountingNonReplayableBody(
                    total = 512L * 1024L,
                    mediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM,
                    declaredLength = declared,
                    exited = writerExited,
                )
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/long-body-$declared").toUrl())
                    .body(body)
                    .build()
            val thrown =
                assertSendFailsPromptlyWith(
                    "request body wrote more than its declared length of $declared bytes",
                    "declared=$declared",
                ) {
                    transport.execute(request).close()
                }
            val net = kotlin.test.assertIs<NetworkException>(thrown)
            assertFalse(net.isRetryable, "declared=$declared: over-long body must not be retryable")
            assertTrue(net.mayHaveReachedServer, "declared=$declared: streamed overrun may have reached server")
            assertTrue(
                writerExited.await(5, TimeUnit.SECONDS),
                "declared=$declared: the over-long body's writer must not be stranded",
            )
        }
    }

    @Test
    fun `eagerBodyWhoseWritesDisagreeWithItsDeclaredLengthFailsBeforeDispatch`() {
        // The eager (<= 64 KiB) path buffers the body before dispatch, so it checks the declared
        // length itself: a body that writes fewer or more bytes than it declared fails with a
        // non-retryable NetworkException (mayHaveReachedServer = false) before any request is sent,
        // matching the streaming path's non-retryable NetworkException. Without the check,
        // ofByteArray would silently re-frame the request with the actual size. The long body writes
        // 4 MiB against a declared 10 bytes: the copy is bounded by the declared length, so the very
        // first slice is rejected and nothing of the excess is buffered.
        val cases =
            listOf(
                Triple(
                    "short",
                    "fewer than its declared length of ${60 * 1024} bytes",
                    CountingNonReplayableBody(10L, CommonMediaTypes.TEXT_PLAIN, declaredLength = 60L * 1024L),
                ),
                Triple(
                    "long",
                    "more than its declared length of 10 bytes",
                    CountingNonReplayableBody(4L * 1024L * 1024L, CommonMediaTypes.TEXT_PLAIN, declaredLength = 10L),
                ),
                Triple(
                    "declares zero",
                    "more than its declared length of 0 bytes",
                    CountingNonReplayableBody(1L, CommonMediaTypes.TEXT_PLAIN, declaredLength = 0L),
                ),
            )
        for ((label, expected, body) in cases) {
            // Queued so that a regression (the mis-framed request being sent) fails fast on the
            // assertion below rather than on the response timeout.
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/eager-mismatch-$label").toUrl())
                    .body(body)
                    .build()
            val ex = assertFailsWith<NetworkException>(label) { transport.execute(request).close() }
            assertFalse(ex.isRetryable, "$label: a length mismatch must not be retryable, got $ex")
            assertFalse(ex.mayHaveReachedServer, "$label: eager copy runs before dispatch, got $ex")
            assertTrue(ex.message?.contains(expected) == true, "$label: message was ${ex.message}")
        }
        val (_, _, long) = cases[1]
        assertTrue(
            long.bytesWritten() <= 10L,
            "the over-long body must be stopped at its declared length, but it wrote ${long.bytesWritten()} bytes",
        )
        assertEquals(0, server.requestCount, "no mis-framed request may reach the server")
    }

    @Test
    fun `eagerBodyWriteFailurePropagatesUnchangedBeforeDispatch`() {
        // A small (<= 64 KiB) body is copied on the caller's thread during request adaptation, so a
        // failure thrown by its own writeTo surfaces before dispatch: an IOException is classified
        // into NetworkException(isRetryable = true, mayHaveReachedServer = false) carrying the
        // original cause, while an unchecked failure — a consume-once IllegalStateException, a
        // serialisation bug — propagates unchanged. Sync rethrows it; async delivers it as the
        // future's cause. No request is sent in either case.
        val failures =
            listOf<() -> Exception>(
                { IOException("eager write failed") },
                { IllegalStateException("eager write failed") },
            )
        for (newFailure in failures) {
            for (async in listOf(false, true)) {
                val failure = newFailure()
                val label = "${failure::class.simpleName} async=$async"
                // Queued so that a regression (the request being dispatched) completes at once and
                // fails on the assertions below rather than on the response timeout.
                server.enqueue(MockResponse.Builder().code(200).build())
                val request =
                    Request.builder()
                        .method(Method.POST)
                        .url(server.url("/eager-write-fails").toUrl())
                        .body(EagerFailingBody(failure))
                        .build()
                val thrown = assertFails(label) { executeAndClose(request, async) }
                if (failure is IOException) {
                    val net = kotlin.test.assertIs<NetworkException>(thrown, "$label: expected NetworkException")
                    assertTrue(net.isRetryable, "$label: plain IOException must be retryable")
                    assertFalse(net.mayHaveReachedServer, "$label: eager copy runs before dispatch")
                    assertSame(failure, net.cause, "$label: original IOException must be the cause")
                } else {
                    assertSame(failure, thrown, "$label: non-IOException must propagate unchanged, got $thrown")
                }
            }
        }
        assertEquals(0, server.requestCount, "a body whose write fails must not be sent")
    }

    @Test
    fun `executeAsyncFromAnInterruptedThreadSendsASmallBody`() {
        // The eager (<= 64 KiB) path copies the body in memory on the caller's thread, during request
        // adaptation. That copy must neither fail on nor clear a pending interrupt: the async API is
        // cancelled through its future, not the caller's interrupt flag, and a body above the
        // threshold (written on the writer thread) is unaffected by the flag too. 1 KiB stays in the
        // copy sink's buffer until the transport's own flush; 10 000 bytes also makes the sink emit a
        // full segment from inside the body's writeTo. Replayable and one-shot bodies are both covered.
        for (size in listOf(1024, 10_000)) {
            for (replayable in listOf(true, false)) {
                val label = "size=$size replayable=$replayable"
                val bytes = randomBytes(size, seed = if (replayable) size.toLong() else -size.toLong())
                val body =
                    if (replayable) {
                        RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM)
                    } else {
                        RequestBody.create(
                            java.io.ByteArrayInputStream(bytes),
                            size.toLong(),
                            CommonMediaTypes.APPLICATION_OCTET_STREAM,
                        )
                    }
                server.enqueue(MockResponse.Builder().code(200).build())
                val request =
                    Request.builder()
                        .method(Method.POST)
                        .url(server.url("/interrupted-async-caller").toUrl())
                        .body(body)
                        .build()
                var interruptedAfterDispatch = false
                Thread.currentThread().interrupt()
                val future =
                    try {
                        transport.executeAsync(request, Call.NONE).toCompletableFuture()
                    } finally {
                        // Reads and clears the flag, so the wait below and later tests run uninterrupted.
                        interruptedAfterDispatch = Thread.interrupted()
                    }
                future.get(20, TimeUnit.SECONDS).use { assertEquals(200, it.status.code, label) }
                assertTrue(interruptedAfterDispatch, "$label: the caller's pending interrupt must be left set")
                assertContentEquals(bytes, server.takeRequest().body?.toByteArray(), "$label: body")
            }
        }
    }

    @Test
    fun `executeFromAnInterruptedThreadWithASmallBodyStillFailsInterrupted`() {
        // The sync counterpart: the eager copy ignores the pending interrupt, but the blocking send
        // that follows honours it, so execute still surfaces InterruptedIOException and keeps the
        // flag. Nothing is queued, so a send that ignored the interrupt would wait for a response
        // that never comes and fail on the response timeout instead.
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/interrupted-sync-caller").toUrl())
                .body(RequestBody.create(randomBytes(1024, seed = 1024L), CommonMediaTypes.APPLICATION_OCTET_STREAM))
                .build()
        var interruptedAfter = false
        Thread.currentThread().interrupt()
        try {
            assertFailsWith<InterruptedIOException> { transport.execute(request).close() }
        } finally {
            interruptedAfter = Thread.interrupted()
        }
        assertTrue(interruptedAfter, "execute must keep the caller's interrupt flag set")
    }

    @Test
    fun `overLongBodyThatSwallowsItsRejectionStillFailsTheSend`() {
        // The declared-length bound rejects the first write past the declared length, but a body
        // may catch that IOException — here around each flushed 8 KiB chunk and its own close().
        // The bound must still fail the send via BodyOutputStream.finish(): otherwise exactly the
        // declared length (the declared lengths are multiples of the 8 KiB write unit, so the
        // accepted prefix is the whole declared length) would be sent as if it were the whole body.
        // Both paths fail with non-retryable NetworkException (mayHaveReachedServer = false on the
        // eager path, true on the streaming path). A 200 is queued for each, so a regression
        // completes (and fails the assertions) fast.
        server.enqueue(MockResponse.Builder().code(200).build())
        val eager = SwallowingOverLongBody(total = 32 * 1024, declaredLength = 16L * 1024L)
        val eagerRequest =
            Request.builder()
                .method(Method.PUT)
                .url(server.url("/swallowed-overrun-eager").toUrl())
                .body(eager)
                .build()
        val eagerEx = assertFailsWith<NetworkException> { transport.execute(eagerRequest).close() }
        assertFalse(eagerEx.isRetryable, "an eager length mismatch must not be retryable, got $eagerEx")
        assertFalse(eagerEx.mayHaveReachedServer, "eager overrun fails before dispatch, got $eagerEx")
        assertEquals("request body wrote more than its declared length of ${16 * 1024} bytes", eagerEx.message)
        assertTrue(eager.swallowed() > 0, "the body must actually have swallowed the rejection")
        assertEquals(0, server.requestCount, "the eager over-long body must not be sent")

        for (async in listOf(false, true)) {
            val streamed = SwallowingOverLongBody(total = 128 * 1024, declaredLength = 96L * 1024L)
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.PUT)
                    .url(server.url("/swallowed-overrun-streamed").toUrl())
                    .body(streamed)
                    .build()
            val streamedEx =
                assertSendFailsPromptlyWith(
                    "request body wrote more than its declared length of ${96 * 1024} bytes",
                    "streamed async=$async",
                ) {
                    executeAndClose(request, async)
                }
            val net = kotlin.test.assertIs<NetworkException>(streamedEx)
            assertFalse(net.isRetryable, "async=$async: streamed overrun must not be retryable")
            assertTrue(net.mayHaveReachedServer, "async=$async: streamed overrun may have reached server")
            assertTrue(streamed.swallowed() > 0, "async=$async: the body must actually have swallowed the rejection")
        }
    }

    @Test
    fun `oneShotStreamingBodyRefusesResendLoudly`() {
        // A non-replayable (one-shot) streaming body streams its FIRST subscription directly from
        // the source. The JDK re-acquires the publisher's InputStream once per subscription and
        // re-subscribes on internal resends (a redirect it follows, a proxy-auth retry). A consumed one-shot
        // body cannot replay, so the SECOND subscription must fail loudly with an IOException
        // rather than ship a truncated/empty body. This drives the publisher directly; the
        // transport-level 407 resend is covered by proxyAuthResendReplaysOrRefusesTheBody. Both
        // publisher shapes are covered: a known length wraps the per-subscription publisher in
        // fromPublisher, an unknown length hands the JDK the bare ofInputStream publisher.
        val total = 256L * 1024L
        for (declaredLength in listOf(total, -1L)) {
            val label = "declaredLength=$declaredLength"
            val body = CountingNonReplayableBody(total, CommonMediaTypes.APPLICATION_OCTET_STREAM, declaredLength)
            val publisher = JdkRequestBodyAdapter.adaptBody(body)

            val first = drainPublisher(publisher)
            assertEquals(total, first.size.toLong(), "$label: first subscription must stream the full one-shot body")

            val ex =
                assertFails {
                    drainPublisher(publisher)
                }
            // Depending on the JDK, the refusal reaches drainPublisher either thrown straight out of
            // the subscribe/request call (JDK 11) or through onError, which drainPublisher rethrows
            // wrapped in an AssertionError. Either way the IOException is somewhere in the cause chain.
            val cause = generateSequence<Throwable>(ex) { it.cause }.firstOrNull { it is IOException }
            assertTrue(
                cause is IOException,
                "$label: re-subscription of a one-shot body must fail with an IOException, chain was: $ex",
            )
            assertTrue(
                cause.message?.contains("supply a replayable body") == true,
                "$label: the resend failure must explain a replayable body is required, was: ${cause.message}",
            )
            val unchecked = generateSequence<Throwable>(ex) { it.cause }.firstOrNull { it is UncheckedIOException }
            assertNotNull(unchecked, "$label: the refusal must be raised unchecked, chain was: $ex")
            assertFalse(
                unchecked.message.orEmpty().startsWith("java.io."),
                "$label: the surfaced message must not carry an exception-class prefix, was: ${unchecked.message}",
            )
        }
    }

    @Test
    fun `TransportFailures classifies HttpConnectTimeoutException and subclasses as retryable and not reached`() {
        val direct = java.net.http.HttpConnectTimeoutException("HTTP connect timed out")
        val subclass = object : java.net.http.HttpConnectTimeoutException("subclass connect timed out") {}
        val live = Call.NONE
        for (ex in listOf(direct, subclass)) {
            val sync =
                kotlin.test.assertIs<org.dexpace.sdk.core.client.NetworkException>(
                    org.dexpace.sdk.core.client.TransportFailures.classify(ex, live),
                )
            assertTrue(sync.isRetryable, "${ex.javaClass.name} must be retryable")
            assertFalse(sync.mayHaveReachedServer, "${ex.javaClass.name} must report mayHaveReachedServer=false")

            val async =
                kotlin.test.assertIs<org.dexpace.sdk.core.client.NetworkException>(
                    org.dexpace.sdk.core.client.TransportFailures.classifyAsync(
                        java.util.concurrent.CompletionException(ex),
                        live,
                    ),
                )
            assertTrue(async.isRetryable, "async ${ex.javaClass.name} must be retryable")
            assertFalse(async.mayHaveReachedServer, "async ${ex.javaClass.name} must report mayHaveReachedServer=false")
        }
    }

    @Test
    fun `streamingBodyThatFailsMidWriteFailsTheSend`() {
        // #229: a streaming body whose writeTo throws after a partial write must fail the send with
        // the transport-failure type carrying the writer's cause — never complete as if the
        // truncated body had been sent whole. A 200 is enqueued, so a silently truncated upload
        // would make the call succeed; the failure must also be prompt, not the 30 s response
        // timeout. The unknown-length variant is the decisive one: there is no declared length for
        // the JDK to check, so before the fix the writer's failure read as a clean end of the
        // chunked body. Both the sync and async paths, and one-shot and replayable bodies, are
        // covered.
        for (declaredLength in listOf(128L * 1024L, -1L)) {
            for (replayable in listOf(false, true)) {
                for (async in listOf(false, true)) {
                    val label = "declaredLength=$declaredLength replayable=$replayable async=$async"
                    server.enqueue(MockResponse.Builder().code(200).build())
                    val body =
                        PartialThenFailingBody(CommonMediaTypes.APPLICATION_OCTET_STREAM, declaredLength, replayable)
                    val request =
                        Request.builder()
                            .method(Method.POST)
                            .url(server.url("/fails-mid-write").toUrl())
                            .body(body)
                            .build()
                    assertSendFailsPromptlyWith("simulated mid-write failure", label) {
                        executeAndClose(request, async)
                    }
                }
            }
        }
        // A non-IOException thrown by the body's writeTo (such as an Error after a partial write
        // or a RuntimeException before any write) propagates unchanged across the streaming pipe,
        // matching the eager path and OkHttp (TRANSPORT-18).
        val unchecked =
            listOf<Pair<Int, () -> Throwable>>(
                4096 to { AssertionError("simulated error after a partial write") },
                0 to { IllegalStateException("simulated runtime failure before any write") },
            )
        for ((bytesBefore, newFailure) in unchecked) {
            for (async in listOf(false, true)) {
                val failure = newFailure()
                val label = "${failure::class.simpleName} bytesBefore=$bytesBefore async=$async"
                server.enqueue(MockResponse.Builder().code(200).build())
                val request =
                    Request.builder()
                        .method(Method.POST)
                        .url(server.url("/fails-unchecked").toUrl())
                        .body(ThrowingStreamBody(bytesBefore, failure))
                        .build()
                val startNanos = System.nanoTime()
                val thrown = assertFails(label) { executeAndClose(request, async) }
                val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                assertTrue(elapsedMillis < 10_000L, "$label: the send must fail promptly, took $elapsedMillis ms")
                assertSame(
                    failure,
                    thrown,
                    "$label: non-IOException from body writeTo must propagate unchanged, got $thrown",
                )
            }
        }
    }

    @Test
    fun `streamingBodyThatFailsAfterClosingItsSinkFailsTheSend`() {
        // #229 through a sink the body closes itself: `sink.outputStream().use { ...; throw }` closes
        // the stream before the exception leaves the body. That close must not end the request body
        // cleanly ahead of the writer recording the failure, or an unknown-length (chunked) upload
        // would be completed truncated and the server's 200 returned as success. Looped, because
        // that failure is a race; subscriptionStreamDoesNotEndCleanlyWhenTheBodyClosesItsSinkThenFails
        // pins the same ordering deterministically.
        repeat(10) { iteration ->
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/fails-after-close").toUrl())
                    .body(CloseThenFailBody(ByteArray(128 * 1024), proceed = null))
                    .build()
            assertSendFailsPromptlyWith("boom", "iteration $iteration") { executeAndClose(request, async = false) }
        }
    }

    @Test
    fun `subscriptionStreamRethrowsWriterFailureAtEndOfStream`() {
        // The stream-level contract behind streamingBodyThatFailsMidWriteFailsTheSend: once the
        // writer has failed, end-of-stream is not a clean end. Reading the subscription stream to
        // its end must throw an UncheckedIOException (a checked IOException would be swallowed as
        // EOF by the JDK 11 ofInputStream reader) carrying the writer's failure, and so must every
        // later read.
        val stream =
            JdkRequestBodyAdapter.openSubscriptionStreamForTest(
                PartialThenFailingBody(CommonMediaTypes.APPLICATION_OCTET_STREAM, 128L * 1024L),
            )
        stream.use {
            val ex = assertFailsWith<UncheckedIOException> { it.readBytes() }
            assertEquals(
                "simulated mid-write failure",
                ex.cause?.cause?.message,
                "the writer's own failure must be the cause of the reported IOException",
            )
            assertFalse(
                ex.message.orEmpty().startsWith("java.io."),
                "the surfaced message must not carry an exception-class prefix, was: ${ex.message}",
            )
            assertFailsWith<UncheckedIOException>("a later read() must fail again") { it.read() }
            assertFailsWith<UncheckedIOException>("a later read(ByteArray) must fail again") { it.read(ByteArray(16)) }
        }
    }

    @Test
    fun `subscriptionStreamDoesNotEndCleanlyWhenTheBodyClosesItsSinkThenFails`() {
        // Deterministic stream-level form of streamingBodyThatFailsAfterClosingItsSinkFailsTheSend:
        // the body writes everything through sink.outputStream(), closes that stream, and only fails
        // once the test releases it. Closing the body's sink must not end the subscription stream:
        // the reader must still be waiting when the body has closed its sink, and must then see the
        // failure rather than a clean end-of-stream.
        val proceed = CountDownLatch(1)
        val stream =
            JdkRequestBodyAdapter.openSubscriptionStreamForTest(CloseThenFailBody(ByteArray(128 * 1024), proceed))
        val read = CompletableFuture<ByteArray>()
        val reader =
            Thread {
                try {
                    read.complete(stream.readBytes())
                } catch (t: Throwable) {
                    read.completeExceptionally(t)
                }
            }
        reader.isDaemon = true
        reader.start()
        try {
            Thread.sleep(300)
            assertFalse(
                read.isDone,
                "the stream must not end before the writer finishes, but it completed with " +
                    runCatching { read.getNow(null)?.size }.getOrNull() + " bytes",
            )
        } finally {
            proceed.countDown()
        }
        val ex = assertFailsWith<ExecutionException> { read.get(5, TimeUnit.SECONDS) }
        assertTrue(ex.cause is UncheckedIOException, "expected UncheckedIOException, got ${ex.cause}")
        assertTrue(
            generateSequence(ex.cause) { it.cause }.any { it.message == "boom" },
            "the body's failure must be in the cause chain, was: ${ex.cause}",
        )
        stream.close()
    }

    @Test
    fun `subscriptionStreamSurfacesAPipeFailureWhileOpenUnchecked`() {
        // The pipe can fail a read on its own, with no writer failure recorded: PipedInputStream
        // throws "Write end dead" / "Pipe broken" once the last thread that wrote into it has exited
        // while the pipe is open and drained — here a body that wrote from a helper thread and is
        // still running. The JDK 11 ofInputStream reader swallows a checked IOException from read()
        // as a clean end-of-stream, so passing it through would complete a truncated chunked upload
        // as a success. The read must instead throw unchecked: never return -1, never fail checked.
        // The read starts only once the helper has been joined, so the pipe reports the dead writer at
        // once ("Write end dead") instead of after its polling retries.
        //
        // The helper-thread body is only a convenient way to make the pipe fail on its own; it is a
        // valid body, and failing it is a known limitation of the pipe, not desired behaviour. #481
        // replaces the pipe and is expected to replace this trigger with one that fails the channel
        // from outside the body.
        val proceed = CountDownLatch(1)
        val helperJoined = CountDownLatch(1)
        val bytes = ByteArray(16) { it.toByte() }
        val stream =
            JdkRequestBodyAdapter.openSubscriptionStreamForTest(ExitedHelperThreadBody(bytes, proceed, helperJoined))
        try {
            assertContentEquals(bytes, stream.readNBytes(bytes.size), "the helper thread's bytes are delivered")
            assertTrue(helperJoined.await(5, TimeUnit.SECONDS), "the body's helper thread must have exited")
            val ex =
                assertFailsWith<UncheckedIOException>("the next read must fail, not end the stream") { stream.read() }
            assertEquals("request body pipe failed; the body was not sent in full", ex.message)
            assertTrue(ex.cause?.cause is IOException, "the pipe's own failure must be the cause, was: ${ex.cause}")
            assertFailsWith<UncheckedIOException>("a later read(ByteArray) must fail again") {
                stream.read(ByteArray(16))
            }
        } finally {
            proceed.countDown()
            stream.close()
        }
    }

    @Test
    fun `subscriptionStreamReadsAsEndedOnceClosed`() {
        // The JDK 11 reader closes the stream at a normal end-of-stream and then reads it once more, and
        // the transport closes the stream of an HTTP/2 upload the server refused early, which a client
        // that is then granted more window on the connection may read once more. A failure of either read
        // would fail the exchange, and with it the response the caller may be reading. So a closed stream
        // is at its end, whether it was read whole, cut off with its writer failed, or never read.
        val bytes = randomBytes(128 * 1024, seed = 1100L)

        fun open() =
            JdkRequestBodyAdapter.openSubscriptionStreamForTest(
                RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM),
            )

        val drained = open()
        assertContentEquals(bytes, drained.readBytes())
        val cutOff = open()
        assertContentEquals(bytes.copyOf(16), cutOff.readNBytes(16))
        for ((label, stream) in listOf("drained" to drained, "cut off" to cutOff, "never read" to open())) {
            stream.close()
            assertEquals(-1, stream.read(), "$label: read()")
            assertEquals(-1, stream.read(ByteArray(16)), "$label: read(ByteArray)")
        }
    }

    @Test
    fun `subscriptionStreamRestoresTheReaderInterruptFlag`() {
        // PipedInputStream turns an interrupted wait into an InterruptedIOException with the reading
        // thread's interrupt flag cleared. The subscription stream must raise it unchecked, like any
        // pipe failure while open, and restore the flag (the repo's interrupt convention). The body
        // writes nothing and waits, so the reader parks in the pipe's wait(); an interrupt that lands
        // before the read gets there makes that wait throw at once, so no sleep is needed. The failed
        // read also tears the subscription down, which must release the body without the test doing
        // so: the JDK does not reliably close a stream whose read threw.
        //
        // The reader is interrupted only once the body is running. The opened stream has merely
        // submitted its writer to the pool; a teardown that cancels the writer before a pool thread
        // has started it leaves the body never invoked (correctly: nothing is stranded), so there
        // would be no running body to release and the release check would fail spuriously.
        for (viaArray in listOf(false, true)) {
            val label = if (viaArray) "read(ByteArray)" else "read()"
            val entered = CountDownLatch(1)
            val proceed = CountDownLatch(1)
            val exited = CountDownLatch(1)
            val stream =
                JdkRequestBodyAdapter.openSubscriptionStreamForTest(SilentWaitingBody(entered, proceed, exited))
            val failure = AtomicReference<Throwable?>()
            val interruptedAfter = AtomicBoolean(false)
            try {
                assertTrue(
                    entered.await(5, TimeUnit.SECONDS),
                    "$label: the writer must be running before the reader is interrupted",
                )
                val reader =
                    Thread {
                        try {
                            if (viaArray) stream.read(ByteArray(16)) else stream.read()
                        } catch (t: Throwable) {
                            failure.set(t)
                            interruptedAfter.set(Thread.currentThread().isInterrupted)
                        }
                    }
                reader.isDaemon = true
                reader.start()
                reader.interrupt()
                reader.join(5_000)
                assertFalse(reader.isAlive, "$label: the interrupted read must return")
                val thrown = failure.get()
                assertTrue(thrown is UncheckedIOException, "$label: expected UncheckedIOException, got $thrown")
                assertTrue(
                    generateSequence<Throwable>(thrown) { it.cause }.any { it is InterruptedIOException },
                    "$label: the pipe's InterruptedIOException must be in the cause chain, was: $thrown",
                )
                assertTrue(interruptedAfter.get(), "$label: the reading thread's interrupt flag must be restored")
                assertTrue(
                    exited.await(5, TimeUnit.SECONDS),
                    "$label: the failed read must tear the subscription down and release the waiting body",
                )
            } finally {
                proceed.countDown()
                stream.close()
            }
        }
    }

    @Test
    fun `swallowedPipeWriteFailureStillFailsTheStream`() {
        // A write the pipe rejects is remembered, so a layer that catches and swallows the failure
        // cannot let the writer end the pipe cleanly with the body cut short. Here the provider's sink
        // swallows, and drops, every write its target rejects. A first reader reads the body's first
        // chunk on its own thread and exits, so the pipe rejects the body's next write ("Read end
        // dead"); the body then returns normally. A later read must fail with that rejection in its
        // cause chain, not end the stream cleanly after the first chunk (for this unknown-length body,
        // a truncated chunked upload reported as complete).
        val swallowed = AtomicReference<IOException?>()
        val base = Io.provider
        val provider =
            object : IoProvider by base {
                override fun sink(output: OutputStream): BufferedSink =
                    base.sink(SwallowingOutputStream(output, swallowed))
            }
        val first = ByteArray(16) { it.toByte() }
        val firstReaderGone = CountDownLatch(1)
        val bodyReturned = CountDownLatch(1)
        withIoProvider(provider) {
            val stream =
                JdkRequestBodyAdapter.openSubscriptionStreamForTest(
                    TwoChunkBody(first, ByteArray(1024), firstReaderGone, bodyReturned),
                )
            try {
                val firstRead = AtomicReference<ByteArray?>()
                val reader = Thread { firstRead.set(stream.readNBytes(first.size)) }
                reader.isDaemon = true
                reader.start()
                reader.join(5_000)
                assertContentEquals(first, firstRead.get(), "the first chunk is delivered")
                firstReaderGone.countDown()
                assertTrue(bodyReturned.await(5, TimeUnit.SECONDS), "the body must return normally")
                val rejection = assertNotNull(swallowed.get(), "the pipe must have rejected the second chunk")
                val ex = assertFailsWith<UncheckedIOException>("the stream must not end cleanly") { stream.read() }
                assertTrue(
                    generateSequence<Throwable>(ex) { it.cause }.any { it === rejection },
                    "the swallowed rejection must be in the cause chain, was: $ex",
                )
            } finally {
                firstReaderGone.countDown()
                stream.close()
            }
        }
    }

    @Test
    fun `pipeFailureWhileTheBodyIsStillWritingFailsTheSend`() {
        // Transport-level form of subscriptionStreamSurfacesAPipeFailureWhileOpenUnchecked: an
        // unknown-length body writes a few bytes from a helper thread that then exits, and keeps
        // running. The pipe fails the JDK's next read; that must fail the send with the
        // transport-failure type, promptly, on sync and async — not let the JDK finish the chunked
        // body and return the queued 200 for a truncated upload. As there, the helper-thread trigger
        // is a known false failure of a valid body (#481 replaces the pipe and this trigger); what this
        // pins is that a channel failure fails the send, not that such a body must fail. Until then,
        // this test and subscriptionStreamRestoresTheReaderInterruptFlag (the conformance text's
        // reader-interrupt trigger, at stream level) together stand in for TRANSPORT-18's
        // channel-failure check.
        for (async in listOf(false, true)) {
            val proceed = CountDownLatch(1)
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/pipe-fails").toUrl())
                    .body(ExitedHelperThreadBody(ByteArray(4096), proceed))
                    .build()
            try {
                assertSendFailsPromptlyWith(
                    "request body pipe failed; the body was not sent in full",
                    "async=$async",
                ) {
                    executeAndClose(request, async)
                }
            } finally {
                proceed.countDown()
            }
        }
    }

    @Test
    fun `knownLengthSubscriptionStreamWithholdsItsFinalByteUntilTheWriteSucceeds`() {
        // A known-length body's final declared byte reaches the pipe only once its write has
        // succeeded. Each body below writes every declared byte, then waits until the test has read
        // all but the last: a read of the last, started on a helper thread, must still be pending
        // while the body waits. If the body then fails, that read must fail without ever delivering
        // the byte; if the body returns normally, the byte must arrive.
        val declared = 96 * 1024
        val bytes = randomBytes(declared, seed = 96L)
        for (fails in listOf(true, false)) {
            val proceed = CountDownLatch(1)
            val failure = if (fails) IOException("failed after writing every declared byte") else null
            val stream =
                JdkRequestBodyAdapter.openSubscriptionStreamForTest(WriteAllThenWaitBody(bytes, proceed, failure))
            val lastRead = CompletableFuture<Int>()
            try {
                assertContentEquals(
                    bytes.copyOf(declared - 1),
                    stream.readNBytes(declared - 1),
                    "fails=$fails: every byte but the last is streamed while the body is still writing",
                )
                val reader =
                    Thread {
                        try {
                            lastRead.complete(stream.read())
                        } catch (t: Throwable) {
                            lastRead.completeExceptionally(t)
                        }
                    }
                reader.isDaemon = true
                reader.start()
                Thread.sleep(300)
                assertFalse(
                    lastRead.isDone,
                    "fails=$fails: the final byte must not be readable while the body is still writing, but " +
                        "the read completed with " + runCatching { lastRead.getNow(null) }.fold({ "$it" }, { "$it" }),
                )
            } finally {
                proceed.countDown()
            }
            if (fails) {
                val ex =
                    assertFailsWith<ExecutionException>("the withheld byte must never be delivered") {
                        lastRead.get(5, TimeUnit.SECONDS)
                    }
                val unchecked = ex.cause
                assertTrue(unchecked is UncheckedIOException, "expected UncheckedIOException, got $unchecked")
                assertSame(failure, unchecked.cause?.cause, "the body's own failure must be the cause")
            } else {
                assertEquals(
                    bytes.last().toInt() and 0xFF,
                    lastRead.get(5, TimeUnit.SECONDS),
                    "the final byte follows a successful write",
                )
                assertEquals(-1, stream.read(), "and then the stream ends cleanly")
            }
            stream.close()
        }
    }

    @Test
    fun `knownLengthBodyThatFailsAfterEveryDeclaredByteNeverReachesTheServerWhole`() {
        // Transport-level form of the withheld final byte. Two 96 KiB known-length bodies produce
        // every declared byte and only then fail: one throws right after its last write, the other
        // overruns a declared length that is a multiple of its 8 KiB write. Each send must fail
        // promptly with the body's failure, and the server must never receive the complete request
        // (which it would answer with a 200 for a send the client reports as failed). Without the
        // withheld byte the server received the whole body on almost every such send.
        val declared = 96 * 1024
        val bytes = randomBytes(declared, seed = 960L)
        val dispatched = java.util.concurrent.LinkedBlockingQueue<RecordedRequest>()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    dispatched.add(request)
                    return MockResponse.Builder().code(200).build()
                }
            }
        val octets = CommonMediaTypes.APPLICATION_OCTET_STREAM
        for (async in listOf(false, true)) {
            val failure = IOException("failed after writing every declared byte")
            val cases =
                listOf(
                    Triple(
                        "throws at the end",
                        failure.message!!,
                        WriteAllThenWaitBody(bytes, proceed = null, failure),
                    ),
                    Triple(
                        "aligned overrun",
                        "request body wrote more than its declared length of $declared bytes",
                        CountingNonReplayableBody(512L * 1024L, octets, declaredLength = declared.toLong()),
                    ),
                )
            for ((label, message, body) in cases) {
                val request =
                    Request.builder()
                        .method(Method.PUT)
                        .url(server.url("/fails-after-every-byte").toUrl())
                        .body(body)
                        .build()
                assertSendFailsPromptlyWith(message, "$label async=$async") { executeAndClose(request, async) }
            }
        }
        // A complete request would be dispatched within moments of the send failing; give it time.
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)
        while (System.nanoTime() < deadline) {
            val complete = dispatched.filter { it.failure == null && it.bodySize == declared.toLong() }
            assertTrue(complete.isEmpty(), "the server must never receive the complete body, got: $complete")
            Thread.sleep(50)
        }
    }

    @Test
    fun `bodyWrittenByteByByteIsBoundedAndWithholdsItsFinalByte`() {
        // The length bound and the withheld final byte also cover single-byte writes. A provider whose
        // sink hands the transport every byte as its own write(Int) drives that path: a known-length
        // streamed body must still be sent whole with its Content-Length, and a body that overruns its
        // declared length (every byte-wise overrun is aligned: the accepted prefix is exactly the
        // declared length) must fail promptly without the server ever receiving a complete request.
        val base = Io.provider
        val provider =
            object : IoProvider by base {
                override fun sink(output: OutputStream): BufferedSink = base.sink(ByteWiseOutputStream(output))
            }
        val declared = 96 * 1024
        val bytes = randomBytes(declared, seed = 9601L)
        val dispatched = java.util.concurrent.LinkedBlockingQueue<RecordedRequest>()
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    dispatched.add(request)
                    return MockResponse.Builder().code(200).build()
                }
            }
        withIoProvider(provider) {
            val whole =
                Request.builder()
                    .method(Method.PUT)
                    .url(server.url("/byte-wise-whole").toUrl())
                    .body(RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM))
                    .build()
            transport.execute(whole).use { assertEquals(200, it.status.code) }
            val sent = assertNotNull(dispatched.poll(5, TimeUnit.SECONDS), "the whole body must be sent")
            assertEquals(declared.toString(), sent.headers["Content-Length"])
            assertNull(sent.headers["Transfer-Encoding"], "a known-length body must not be chunked")
            assertContentEquals(bytes, sent.body?.toByteArray(), "the body must arrive whole")

            val overrun =
                Request.builder()
                    .method(Method.PUT)
                    .url(server.url("/byte-wise-overrun").toUrl())
                    .body(
                        CountingNonReplayableBody(
                            512L * 1024L,
                            CommonMediaTypes.APPLICATION_OCTET_STREAM,
                            declared.toLong(),
                        ),
                    )
                    .build()
            assertSendFailsPromptlyWith(
                "request body wrote more than its declared length of $declared bytes",
                "byte-wise overrun",
            ) {
                transport.execute(overrun).close()
            }
        }
        // A complete request would be dispatched within moments of the send failing; give it time.
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)
        while (System.nanoTime() < deadline) {
            val complete = dispatched.filter { it.failure == null && it.bodySize == declared.toLong() }
            assertTrue(complete.isEmpty(), "the server must never receive the overrun body whole, got: $complete")
            Thread.sleep(50)
        }
    }

    @Test
    fun `ioProviderFailureOnTheWriterThreadFailsTheSend`() {
        // The streaming writer obtains its sink from Io.provider on the writer thread, inside the
        // try that records failures. A provider throwing an unchecked IllegalStateException must
        // fail the send promptly with that original exception unchanged — not end the pipe cleanly
        // and send an empty (here: unknown-length, chunked) body as if it were whole.
        val failure = IllegalStateException("no sink for the body writer")
        val base = Io.provider
        val provider =
            object : IoProvider by base {
                override fun sink(output: java.io.OutputStream): BufferedSink = throw failure
            }
        for (async in listOf(false, true)) {
            val body = CountingNonReplayableBody(256L * 1024L, CommonMediaTypes.APPLICATION_OCTET_STREAM, -1L)
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/no-sink").toUrl())
                    .body(body)
                    .build()
            withIoProvider(provider) {
                val startNanos = System.nanoTime()
                val thrown = assertFails("async=$async") { executeAndClose(request, async) }
                val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                assertTrue(elapsedMillis < 10_000L, "async=$async: must fail promptly, took $elapsedMillis ms")
                assertSame(failure, thrown, "async=$async: provider IllegalStateException must propagate unchanged")
            }
            assertEquals(0L, body.bytesWritten(), "async=$async: the body never ran, so none of it was sent")
        }
    }

    @Test
    fun `proxyAuthResendReplaysOrRefusesTheBody`() {
        // The real JDK resend path: a plaintext HTTP proxy answers 407, the transport's
        // ProxyAuthenticator supplies credentials, and the JDK re-sends the request itself,
        // re-subscribing the body publisher. MockWebServer plays the proxy. A replayable streaming
        // body, and a small one-shot body (the eager path's in-memory copy), must arrive whole and
        // identical on both attempts with their Content-Length. A large one-shot body streams its
        // first attempt and then cannot be replayed: the resend must fail with the transport-failure
        // type naming the fix, on both the sync and async paths, instead of sending an empty body.
        // A dispatcher (not a queue) answers, so a refused resend cannot leave a queued response
        // behind for the next attempt; each case gets a fresh transport, because the JDK caches the
        // proxy credentials per client and would otherwise send them pre-emptively, skipping the 407.
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.headers["Proxy-Authorization"] == null) {
                        MockResponse.Builder()
                            .code(407)
                            .addHeader("Proxy-Authenticate", "Basic realm=\"proxy\"")
                            .build()
                    } else {
                        MockResponse.Builder().code(200).build()
                    }
            }
        val replayable = randomBytes(256 * 1024, seed = 407L)
        val smallOneShot = randomBytes(10 * 1024, seed = 4070L)
        // Hiding mark/reset makes RequestBody.create build a one-shot body.
        val oneShotStream =
            object : java.io.FilterInputStream(java.io.ByteArrayInputStream(smallOneShot)) {
                override fun markSupported(): Boolean = false
            }
        val octets = CommonMediaTypes.APPLICATION_OCTET_STREAM
        val resendable =
            listOf(
                Triple("replayable streaming", replayable, RequestBody.create(replayable, octets)),
                Triple(
                    "eager one-shot",
                    smallOneShot,
                    RequestBody.create(oneShotStream, smallOneShot.size.toLong(), octets),
                ),
            )
        for ((label, bytes, body) in resendable) {
            if (label == "eager one-shot") {
                assertFalse(body.isReplayable(), "$label: the body must really be single-use")
            }
            proxiedTransport().use { proxied ->
                proxied.execute(proxiedPut(body)).use { assertEquals(200, it.status.code, label) }
            }
            val challenged = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS), "$label: first attempt")
            val resent = assertNotNull(server.takeRequest(5, TimeUnit.SECONDS), "$label: the 407 must be resent")
            assertNull(challenged.headers["Proxy-Authorization"], "$label: first attempt is unauthenticated")
            assertNotNull(resent.headers["Proxy-Authorization"], "$label: the resend must carry credentials")
            for (recorded in listOf(challenged, resent)) {
                assertEquals(bytes.size.toString(), recorded.headers["Content-Length"], "$label: length")
                assertContentEquals(bytes, recorded.body?.toByteArray(), "$label: identical bytes")
            }
        }

        for (async in listOf(false, true)) {
            val body = CountingNonReplayableBody(256L * 1024L, octets)
            proxiedTransport().use { proxied ->
                assertSendFailsPromptlyWith("supply a replayable body", "one-shot async=$async", exact = false) {
                    executeAndClose(proxiedPut(body), async, proxied)
                }
            }
            assertEquals(256L * 1024L, body.bytesWritten(), "the first attempt streams the whole body once")
        }
    }

    @Test
    fun `abandonedStreamingPublisherDoesNotStrandWriter`() {
        // A subscription that is acquired but never drained (connect failure, cancellation
        // before body send) would otherwise leave the writer thread blocked forever in
        // PipedOutputStream.write once the 8 KiB pipe fills. Closing the supplied InputStream must
        // cancel/interrupt the writer. (The JDK closes it at end-of-stream; the transport closes that
        // of an upload the JDK gives up on, see `uploadTheServerEndsEarlyReleasesItsWriter` in
        // JdkHttpTransportContractTest.) We open one subscription's stream via the test seam, let
        // the writer fill the pipe and park in write(), then close the stream and assert the writer
        // is released. The stream is closed only once the body is running: a close that cancels the
        // writer before a pool thread has started it leaves the body never invoked (correctly:
        // nothing is stranded), so there would be no running body to release and the release check
        // would fail spuriously.
        val writerEntered = CountDownLatch(1)
        val writerExited = CountDownLatch(1)
        val bytes = randomBytes(512 * 1024, seed = 99L)
        val body =
            LatchedReplayableBody(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM, writerEntered, writerExited)

        val stream = JdkRequestBodyAdapter.openSubscriptionStreamForTest(body)
        assertTrue(writerEntered.await(5, TimeUnit.SECONDS), "the writer must be running before the stream is closed")
        // Give the writer time to fill the 8 KiB pipe and park in PipedOutputStream.write.
        Thread.sleep(200)
        assertEquals(1L, writerExited.count, "writer should still be parked, not yet exited")
        // The kill switch: closing the stream must unblock/cancel the parked writer.
        stream.close()

        assertTrue(
            writerExited.await(3, TimeUnit.SECONDS),
            "closing the abandoned subscription stream must unblock/cancel the writer thread",
        )
    }

    @Test
    fun `releasedUploadEndsForItsReaderOnlyWhenTheExchangeHasAResponse`() {
        // The JDK 11 client reports a timeout before it closes the connection, while it may still be reading
        // the body: an end-of-stream there would complete a chunked body that was cut short. A client whose
        // HTTP/2 upload was refused early may read on too, where a failed read would fail that response.
        for (hasResponse in listOf(false, true)) {
            val entered = CountDownLatch(1)
            val exited = CountDownLatch(1)
            val publisher = JdkRequestBodyAdapter.adaptBody(SilentWaitingBody(entered, CountDownLatch(1), exited))
            val drained = CompletableFuture.supplyAsync({ drainPublisher(publisher) }) { Thread(it).start() }
            assertTrue(entered.await(5, TimeUnit.SECONDS), "the writer must be running before the release")

            JdkRequestBodyAdapter.release(uploadOf(publisher), hasResponse)

            assertTrue(exited.await(5, TimeUnit.SECONDS), "hasResponse=$hasResponse: the writer must be released")
            if (hasResponse) {
                assertEquals(0, drained.get(5, TimeUnit.SECONDS).size)
            } else {
                assertReadFailed(assertFails("the body must not read as ended") { drained.get(5, TimeUnit.SECONDS) })
            }
        }
    }

    @Test
    fun `subscriptionOpenedAfterTheReleaseIsAbandonedAtOnce`() {
        // A client still connecting when its exchange is cancelled may subscribe to the body afterwards.
        val body = RequestBody.create(randomBytes(512 * 1024, seed = 98L), CommonMediaTypes.APPLICATION_OCTET_STREAM)
        val publisher = JdkRequestBodyAdapter.adaptBody(body)
        JdkRequestBodyAdapter.release(uploadOf(publisher), hasResponse = false)

        assertReadFailed(assertFails("a subscription left open would strand its writer") { drainPublisher(publisher) })
    }

    private fun uploadOf(publisher: HttpRequest.BodyPublisher): HttpRequest =
        HttpRequest.newBuilder(server.url("/upload").toUri()).POST(publisher).build()

    private fun assertReadFailed(failure: Throwable) {
        val chain = generateSequence(failure) { it.cause }.toList()
        assertTrue(chain.any { it is UncheckedIOException }, "the read must fail unchecked, chain was: $chain")
    }

    // -------- proxy challengeHandler --------

    @Test
    fun `proxyChallengeHandlerIsAcceptedAndSurfacedAsUnsupported`() {
        // ProxyOptions.challengeHandler cannot be honoured by java.net.http (no per-407 hook).
        // The builder must accept it, log the unsupported warning, and fall back to
        // username/password negotiation rather than throwing. The slf4j-nop test binding has no
        // appender, so we assert the accepted-and-functional contract: the transport builds and
        // dispatches a request without error through the challengeHandler branch of applyProxy.
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val proxyAddress = InetSocketAddress("127.0.0.1", freePort())
        val options =
            ProxyOptions.builder()
                .type(ProxyOptions.Type.HTTP)
                .address(proxyAddress)
                .username("u")
                .password("p")
                .challengeHandler(NoopChallengeHandler)
                .bypassAllHosts(true)
                .build()
        val proxiedTransport =
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .proxy(options)
                .build()
        // isBypassAllHosts routes every host directly, so the request reaches MockWebServer
        // without touching the (dead) proxy — proving the builder accepted the
        // challengeHandler-bearing ProxyOptions and produced a working transport.
        proxiedTransport.execute(simpleGet("/proxy-challenge")).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("ok", response.body.source().readUtf8())
        }
    }

    // -------- proxy: opt-in proxyFromEnvironment() --------

    private fun withProxySystemProperties(
        host: String,
        port: Int,
        block: () -> Unit,
    ) {
        val entries =
            listOf(
                "https.proxyHost" to host,
                "https.proxyPort" to port.toString(),
                "http.nonProxyHosts" to "non-matching.invalid",
                "no.proxy" to null,
            )
        val saved = entries.associate { (k, _) -> k to System.getProperty(k) }
        try {
            for ((k, v) in entries) {
                if (v == null) {
                    System.clearProperty(k)
                } else {
                    System.setProperty(k, v)
                }
            }
            block()
        } finally {
            for ((k, v) in saved) {
                if (v == null) {
                    System.clearProperty(k)
                } else {
                    System.setProperty(k, v)
                }
            }
        }
    }

    @Test
    fun `proxyFromEnvironmentAppliesConfiguredProxy`() {
        // With https.proxyHost/https.proxyPort pointed at MockWebServer, proxyFromEnvironment()
        // must apply it: a request to an unresolvable `.example` host still reaches MockWebServer,
        // which is only possible via the forward proxy (a direct connect would fail DNS).
        withProxySystemProperties(server.hostName, server.port) {
            server.enqueue(MockResponse.Builder().code(200).body("via-proxy").build())
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .proxyFromEnvironment()
                .build()
                .use { proxied ->
                    val request =
                        Request.builder()
                            .method(Method.GET)
                            .url(URL("http://downstream.example/resource"))
                            .build()
                    proxied.execute(request).use { response ->
                        assertEquals(
                            200,
                            response.status.code,
                            "request routed through the env-configured proxy must succeed",
                        )
                        assertEquals("via-proxy", response.body.source().readUtf8())
                    }
                }
            val recorded = server.takeRequest()
            assertTrue(
                recorded.target.contains("downstream.example"),
                "request must have been forwarded via the env-configured proxy, target was: ${recorded.target}",
            )
        }
    }

    @Test
    fun `proxyFromEnvironmentIsOptIn`() {
        // The very same proxy system properties are set, but a builder that does NOT call
        // proxyFromEnvironment() must ignore them: a direct request lands on MockWebServer with an
        // origin-form target, proving no forward proxy was inserted.
        withProxySystemProperties(server.hostName, server.port) {
            server.enqueue(MockResponse.Builder().code(200).body("direct").build())
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .build()
                .use { plain ->
                    plain.execute(simpleGet("/direct")).use { response ->
                        assertEquals(200, response.status.code)
                    }
                }
            val recorded = server.takeRequest()
            assertEquals(
                "/direct",
                recorded.target,
                "an opt-out transport must issue an origin-form request (no proxy applied)",
            )
        }
    }

    // -------- response body streaming --------

    @Test
    fun `responseBodyStreamingMatrix`() {
        val sizes = listOf(1, 1024, 100 * 1024, 5 * 1024 * 1024)
        for (size in sizes) {
            val bytes = randomBytes(size, seed = size.toLong() * 31L)
            val okioBuffer = Buffer().write(bytes)
            server.enqueue(MockResponse.Builder().code(200).body(okioBuffer).build())
            val request = simpleGet("/stream-down-$size")
            transport.execute(request).use { response ->
                val read = response.body.source().readByteArray()
                assertContentEquals(bytes, read, "response round-trip mismatch at size=$size")
            }
        }
    }

    // -------- timeouts --------

    @Test
    fun `connectTimeoutFires`() {
        // Acquire a free port and immediately close the socket so connects fail fast (no
        // SYN-ACK). connectTimeout should bound the wait.
        val deadPort = freePort()
        val shortTimeoutTransport =
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .connectTimeout(Duration.ofMillis(500))
                .build()
        val request =
            Request.builder()
                .method(Method.GET)
                .url(URL("http://127.0.0.1:$deadPort/"))
                .build()
        val ex =
            assertFails {
                shortTimeoutTransport.execute(request).close()
            }
        assertTrue(
            ex is IOException,
            "expected IOException, got ${ex::class}: ${ex.message}",
        )
    }

    @Test
    fun `responseTimeoutFires`() {
        // Headers delay is longer than the response timeout so the timeout fires first,
        // but short enough that MockWebServer's pending-response state has cleared by the
        // time `@StartStop` shuts it down at end of test.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("late")
                .headersDelay(800, TimeUnit.MILLISECONDS)
                .build(),
        )
        val shortResponseTransport =
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .responseTimeout(Duration.ofMillis(200))
                .build()
        val ex =
            assertFails {
                shortResponseTransport.execute(simpleGet("/slow")).close()
            }
        assertTrue(
            ex is IOException,
            "expected IOException, got ${ex::class}: ${ex.message}",
        )
        // Clear the interrupt flag if set, then drain MockWebServer's pending dispatch so
        // shutdown doesn't observe a stale task.
        Thread.interrupted()
        Thread.sleep(900)
    }

    // -------- transport error contract: NetworkException --------

    @Test
    fun `connectionFailureSurfacesAsNetworkExceptionSync`() {
        // A refused TCP connect (a freed-then-closed local port) is a transport-level IOException
        // with no response on the wire. The transport must surface it as the SDK's
        // NetworkException — an IOException subtype, so existing `catch (IOException)` sites keep
        // matching — and it must be retryable.
        val deadPort = freePort()
        val request =
            Request.builder()
                .method(Method.GET)
                .url(URL("http://127.0.0.1:$deadPort/"))
                .build()
        val ex =
            assertFailsWith<NetworkException> {
                transport.execute(request).close()
            }
        assertTrue(ex.isRetryable, "a transport-level failure must be retryable")
    }

    @Test
    fun `connectionFailureSurfacesAsNetworkExceptionAsync`() {
        val deadPort = freePort()
        val request =
            Request.builder()
                .method(Method.GET)
                .url(URL("http://127.0.0.1:$deadPort/"))
                .build()
        val future = transport.executeAsync(request, Call.NONE).toCompletableFuture()
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        val cause = ex.cause
        assertTrue(cause is NetworkException, "expected NetworkException, got ${cause?.let { it::class }}")
        assertTrue(cause.isRetryable, "a transport-level failure must be retryable")
    }

    @Test
    fun `interruptIsNotWrappedAsNetworkException`() {
        // The interrupt path must remain unchanged: a thread interrupted mid-call surfaces an
        // InterruptedIOException, never a NetworkException. Pre-interrupt the worker so the JDK's
        // send side observes the interrupt before any socket I/O.
        val errorRef = AtomicReference<Throwable?>()
        val worker =
            Thread {
                Thread.currentThread().interrupt()
                try {
                    transport.execute(simpleGet("/never-served"))
                } catch (t: Throwable) {
                    errorRef.set(t)
                }
            }
        worker.start()
        worker.join(3000)
        assertTrue(!worker.isAlive, "worker should exit on interrupt")
        val captured = errorRef.get()
        assertNotNull(captured, "expected InterruptedIOException to surface")
        assertTrue(
            captured is java.io.InterruptedIOException,
            "interrupt must surface as InterruptedIOException, got ${captured::class}",
        )
        // An InterruptedIOException is disjoint from NetworkException (sibling IOException
        // subtypes), so surfacing the former proves the interrupt was NOT wrapped as the latter.
    }

    // -------- cancellation --------

    @Test
    fun `asyncCancellationPropagates`() {
        // JDK 11+ propagates CompletableFuture.cancel(true) to the underlying exchange
        // without any extra adapter hook. We start a slow call, cancel the future, and
        // assert both that the future surfaces a cancellation and that MockWebServer's
        // shutdown observes a consistent state.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("eventual")
                .headersDelay(800, TimeUnit.MILLISECONDS)
                .build(),
        )
        val future = transport.executeAsync(simpleGet("/cancel-me"), Call.NONE).toCompletableFuture()
        // give the JDK a moment to schedule the call onto its dispatcher
        Thread.sleep(100)
        val cancelled = future.cancel(true)
        assertTrue(cancelled, "future.cancel should report success")
        val ex =
            assertFails {
                future.get(2, TimeUnit.SECONDS)
            }
        // CompletableFuture.get on a cancelled future throws CancellationException;
        // chained futures (from .thenApply) surface the cancellation as a CompletionException
        // wrapping a CancellationException.
        assertTrue(
            ex is CancellationException || ex is CompletionException,
            "expected cancellation surface, got ${ex::class}",
        )
        // Clear the interrupt flag and drain MockWebServer's pending dispatch.
        Thread.interrupted()
        Thread.sleep(900)
    }

    @Test
    fun `syncCancellationPropagates`() {
        // Verifies the documented contract: when `execute` surfaces an
        // `InterruptedIOException`, the calling thread's interrupt status is preserved.
        // Pre-interrupt the worker thread (so HttpClient.send sees the interrupt before
        // socket I/O begins) — the adapter must translate that to InterruptedIOException
        // and re-assert the interrupt flag for the caller.
        val errorRef = AtomicReference<Throwable?>()
        val interruptedAfter = AtomicBoolean(false)
        val worker =
            Thread {
                // Pre-interrupt so the JDK's send-side sees the interrupt before completing
                // any socket I/O; the adapter's catch(InterruptedException) clause is what
                // we're exercising.
                Thread.currentThread().interrupt()
                try {
                    transport.execute(simpleGet("/never-served"))
                } catch (t: Throwable) {
                    errorRef.set(t)
                    interruptedAfter.set(Thread.currentThread().isInterrupted)
                }
            }
        worker.start()
        worker.join(3000)
        assertTrue(!worker.isAlive, "worker should exit on interrupt")
        val captured = errorRef.get()
        assertNotNull(captured, "expected InterruptedIOException to surface")
        assertTrue(
            captured is java.io.InterruptedIOException,
            "expected InterruptedIOException, got ${captured::class}: ${captured.message}",
        )
        assertTrue(interruptedAfter.get(), "Thread.currentThread().interrupt() should have been re-asserted")
    }

    // -------- redirect behaviour --------

    @Test
    fun `followRedirectsDefaultFalse`() {
        server.enqueue(
            MockResponse.Builder()
                .code(302)
                .addHeader("Location", "/after-redirect")
                .build(),
        )
        transport.execute(simpleGet("/before-redirect")).use { response ->
            assertEquals(302, response.status.code, "transport must surface the 302, not follow it")
            assertEquals("/after-redirect", response.headers.get("Location"))
        }
    }

    // -------- BYO factory --------

    @Test
    fun `byoFactoryRespectsClient`() {
        // The custom JDK client is configured with a specific HTTP/1.1 version, NEVER redirects,
        // and a named single-thread executor. The BYO factory must use that client verbatim
        // (no clone / no override) — we verify that:
        //   1. The request succeeds (sanity).
        //   2. The 302 surfaces unmolested (i.e. the BYO client's NEVER redirect policy applies,
        //      proving the SDK didn't override the underlying client).
        //   3. The BYO executor actually serviced the request — `thenApplyAsync(_, executor())`
        //      on the BYO transport's returned future runs on the BYO executor because the
        //      transport's own `.thenApply` already chained off it.
        server.enqueue(
            MockResponse.Builder()
                .code(302)
                .addHeader("Location", "/elsewhere")
                .build(),
        )
        val customThreadNameRef = AtomicReference<String?>()
        val customExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r, "jdkhttp-test-byo").apply { isDaemon = true }
            }
        try {
            val customClient =
                HttpClient.newBuilder()
                    .version(HttpClient.Version.HTTP_1_1)
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .executor(customExecutor)
                    .build()
            val unmanagedClientTransport = JdkHttpTransport.create(customClient)
            val future =
                unmanagedClientTransport.executeAsync(simpleGet("/byo-redirect"), Call.NONE).toCompletableFuture()
            // Chain via thenApplyAsync with the SAME executor to confirm the BYO executor is
            // hot-driving completion stages (rather than the JDK's default common pool).
            val response =
                future
                    .thenApplyAsync(
                        { sdkResponse ->
                            customThreadNameRef.set(Thread.currentThread().name)
                            sdkResponse
                        },
                        customExecutor,
                    )
                    .get(5, TimeUnit.SECONDS)
            response.use {
                // (2) The BYO client's redirect policy is honoured — we get the 302 back.
                assertEquals(302, it.status.code, "BYO client's NEVER redirect policy must apply")
                assertEquals("/elsewhere", it.headers.get("Location"))
            }
            val captured = customThreadNameRef.get()
            assertNotNull(captured)
            assertTrue(
                captured.startsWith("jdkhttp-test-byo"),
                "BYO executor should service explicit thenApplyAsync; saw thread name $captured",
            )
        } finally {
            customExecutor.shutdownNow()
        }
    }

    // -------- protocol mapping --------

    @Test
    fun `httpVersionHttp1_1Plaintext`() {
        // Build a transport explicitly pinned to HTTP/1.1; over plaintext MockWebServer this
        // should surface as HTTP_1_1 in the SDK response metadata.
        server.enqueue(MockResponse.Builder().code(200).body("h1").build())
        val h1Transport =
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .build()
        h1Transport.execute(simpleGet("/proto")).use { response ->
            assertEquals(Protocol.HTTP_1_1, response.protocol)
        }
    }

    // -------- helpers --------

    private fun simpleGet(path: String): Request =
        Request.builder()
            .method(Method.GET)
            .url(server.url(path).toUrl())
            .build()

    private fun randomBytes(
        size: Int,
        seed: Long,
    ): ByteArray {
        val rand = java.util.Random(seed)
        val bytes = ByteArray(size)
        rand.nextBytes(bytes)
        return bytes
    }

    private fun md5(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("MD5").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun freePort(): Int {
        ServerSocket(0).use { socket -> return socket.localPort }
    }

    /** Executes [request] on [client], sync or async, and closes the response; unwraps the async failure. */
    private fun executeAndClose(
        request: Request,
        async: Boolean,
        client: JdkHttpTransport = transport,
    ) {
        if (async) {
            try {
                client.executeAsync(request, Call.NONE).toCompletableFuture().get(20, TimeUnit.SECONDS).close()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        } else {
            client.execute(request).close()
        }
    }

    /**
     * Asserts that [send] fails within 10 s (so not by the 30 s response timeout) with the
     * transport-failure type, and that a throwable in its cause chain carries [message] (exactly,
     * or as a substring when [exact] is false). Returns the failure.
     */
    private fun assertSendFailsPromptlyWith(
        message: String,
        label: String,
        exact: Boolean = true,
        send: () -> Unit,
    ): Throwable {
        val startNanos = System.nanoTime()
        val ex = assertFails(label) { send() }
        val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        assertTrue(ex is NetworkException, "$label: expected the transport-failure type, got $ex")
        val chain = generateSequence<Throwable>(ex) { it.cause }.toList()
        assertTrue(
            chain.any { if (exact) it.message == message else it.message?.contains(message) == true },
            "$label: the failure must carry \"$message\", chain was: $chain",
        )
        assertTrue(elapsedMillis < 10_000L, "$label: the send must fail promptly, took $elapsedMillis ms")
        return ex
    }

    /** A transport whose HTTP proxy, with Basic credentials, is [server]. */
    private fun proxiedTransport(): JdkHttpTransport =
        JdkHttpTransport.builder()
            .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
            .proxy(
                ProxyOptions.builder()
                    .type(ProxyOptions.Type.HTTP)
                    .address(InetSocketAddress(server.hostName, server.port))
                    .username("u")
                    .password("p")
                    .build(),
            )
            .build()

    /** A PUT of [body] to a host reachable only through the proxy [proxiedTransport] configures. */
    private fun proxiedPut(body: RequestBody): Request =
        Request.builder()
            .method(Method.PUT)
            .url(URL("http://downstream.example/upload"))
            .body(body)
            .build()

    /**
     * A [Flow.Subscriber] that requests nothing on its own, so a test can pull items in steps and
     * observe the producer's backpressure. Counts the bytes it receives.
     */
    private class SteppedSubscriber : Flow.Subscriber<ByteBuffer> {
        private val subscription = CompletableFuture<Flow.Subscription>()
        private val received = java.util.concurrent.atomic.AtomicLong()
        private val done = CountDownLatch(1)
        private val error = AtomicReference<Throwable?>()

        override fun onSubscribe(subscription: Flow.Subscription) {
            this.subscription.complete(subscription)
        }

        override fun onNext(item: ByteBuffer) {
            received.addAndGet(item.remaining().toLong())
            item.position(item.limit())
        }

        override fun onError(throwable: Throwable) {
            error.set(throwable)
            done.countDown()
        }

        override fun onComplete() {
            done.countDown()
        }

        fun request(n: Long) {
            subscription.get(5, TimeUnit.SECONDS).request(n)
        }

        fun bytesReceived(): Long = received.get()

        fun awaitTermination() {
            assertTrue(done.await(10, TimeUnit.SECONDS), "publisher did not complete in time")
            error.get()?.let { throw AssertionError("publisher errored", it) }
        }
    }

    /**
     * Drains a [HttpRequest.BodyPublisher] (a `Flow.Publisher<ByteBuffer>`) to completion,
     * returning the concatenated bytes. Subscribes fresh each call, so a second invocation on
     * the same publisher exercises the JDK's per-subscription re-acquisition.
     */
    private fun drainPublisher(publisher: HttpRequest.BodyPublisher): ByteArray {
        val out = ByteArrayOutputStream()
        val done = CountDownLatch(1)
        val error = AtomicReference<Throwable?>()
        publisher.subscribe(
            object : Flow.Subscriber<ByteBuffer> {
                override fun onSubscribe(subscription: Flow.Subscription) {
                    subscription.request(Long.MAX_VALUE)
                }

                override fun onNext(item: ByteBuffer) {
                    val chunk = ByteArray(item.remaining())
                    item.get(chunk)
                    out.write(chunk)
                }

                override fun onError(throwable: Throwable) {
                    error.set(throwable)
                    done.countDown()
                }

                override fun onComplete() {
                    done.countDown()
                }
            },
        )
        assertTrue(done.await(5, TimeUnit.SECONDS), "publisher did not complete in time")
        error.get()?.let { throw AssertionError("publisher errored", it) }
        return out.toByteArray()
    }

    /**
     * Replayable body that trips [entered] when its [writeTo] starts and [exited] when it returns or
     * aborts — used to detect that an abandoned-subscription writer was actually unblocked rather
     * than left parked.
     */
    private class LatchedReplayableBody(
        private val bytes: ByteArray,
        private val mediaType: MediaType,
        private val entered: CountDownLatch,
        private val exited: CountDownLatch,
    ) : RequestBody() {
        override fun mediaType(): MediaType = mediaType

        override fun contentLength(): Long = bytes.size.toLong()

        override fun isReplayable(): Boolean = true

        override fun writeTo(sink: BufferedSink) {
            entered.countDown()
            try {
                sink.write(bytes)
                sink.flush()
            } finally {
                exited.countDown()
            }
        }
    }

    /**
     * Non-replayable streaming body that emits [total] zero bytes in fixed chunks, tracking the
     * cumulative count written, and reports [declaredLength] (default [total]; `-1` for unknown) as
     * its content length. Used to prove the streaming path does NOT drain the whole body up front:
     * [bytesWritten] must read 0 immediately after `adaptBody`, and rise only once a subscription's
     * writer thread runs. A consume-once guard mirrors the SDK's stream-backed bodies so a (buggy)
     * second drive would fail loudly rather than silently replay. [exited], when given, trips once
     * [writeTo] returns or aborts.
     */
    private class CountingNonReplayableBody(
        private val total: Long,
        private val mediaType: MediaType,
        private val declaredLength: Long = total,
        private val exited: CountDownLatch? = null,
    ) : RequestBody() {
        private val written = java.util.concurrent.atomic.AtomicLong(0)
        private val consumed = AtomicBoolean(false)

        override fun mediaType(): MediaType = mediaType

        override fun contentLength(): Long = declaredLength

        override fun isReplayable(): Boolean = false

        fun bytesWritten(): Long = written.get()

        override fun writeTo(sink: BufferedSink) {
            check(consumed.compareAndSet(false, true)) {
                "CountingNonReplayableBody.writeTo was already called — the body is single-use"
            }
            try {
                val chunk = ByteArray(8 * 1024)
                var remaining = total
                while (remaining > 0) {
                    val n = minOf(chunk.size.toLong(), remaining).toInt()
                    sink.write(chunk, 0, n)
                    sink.flush()
                    written.addAndGet(n.toLong())
                    remaining -= n
                }
            } finally {
                exited?.countDown()
            }
        }
    }

    /**
     * Body (non-replayable unless [replayable]) that writes a partial chunk and then aborts with an
     * [IOException]. Its [declaredLength] — above 64 KiB, or `-1` for unknown — routes it through the
     * streaming (piped) publisher path. Unless [replayable], a consume-once guard mirrors the SDK's
     * stream-backed bodies: a second [writeTo] throws [IllegalStateException]. Used to verify a
     * mid-write failure fails the send rather than shipping the partial body as if it were complete.
     */
    private class PartialThenFailingBody(
        private val mediaType: MediaType,
        private val declaredLength: Long,
        private val replayable: Boolean = false,
    ) : RequestBody() {
        private val consumed = AtomicBoolean(false)

        override fun mediaType(): MediaType = mediaType

        override fun contentLength(): Long = declaredLength

        override fun isReplayable(): Boolean = replayable

        override fun writeTo(sink: BufferedSink) {
            check(replayable || consumed.compareAndSet(false, true)) {
                "PartialThenFailingBody.writeTo was already called — the body is single-use"
            }
            sink.write(ByteArray(4096))
            sink.flush()
            throw IOException("simulated mid-write failure")
        }
    }

    /**
     * Small (eager-path) body that writes part of its declared 1 KiB and then throws [failure],
     * which may be checked or unchecked.
     */
    private class EagerFailingBody(
        private val failure: Exception,
    ) : RequestBody() {
        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = 1024L

        override fun writeTo(sink: BufferedSink) {
            sink.write(ByteArray(512))
            throw failure
        }
    }

    /**
     * Body that writes [total] bytes against a smaller [declaredLength] and swallows the
     * [IOException]s that reject the excess — from the write itself and from its own `close()` —
     * counting them in [swallowed]. Models a body (or a library it calls) that closes its target
     * quietly.
     */
    private class SwallowingOverLongBody(
        private val total: Int,
        private val declaredLength: Long,
    ) : RequestBody() {
        private val swallowed = java.util.concurrent.atomic.AtomicInteger()

        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = declaredLength

        fun swallowed(): Int = swallowed.get()

        override fun writeTo(sink: BufferedSink) {
            val chunk = ByteArray(8 * 1024)
            var remaining = total
            while (remaining > 0) {
                val n = minOf(chunk.size, remaining)
                try {
                    sink.write(chunk, 0, n)
                    sink.flush()
                } catch (_: IOException) {
                    swallowed.incrementAndGet()
                }
                remaining -= n
            }
            try {
                sink.close()
            } catch (_: IOException) {
                swallowed.incrementAndGet()
            }
        }
    }

    /**
     * Body that writes all of [bytes] and then closes its own sink: through
     * `sink.outputStream().use { }` when [viaOutputStream], else with `sink.write` + `sink.close()`.
     * Reports [declaredLength] (`-1` for unknown). Models the idioms (stream `use`, gzip wrappers,
     * Jackson's auto-close) that close the target once the body is written.
     */
    private class SinkClosingBody(
        private val bytes: ByteArray,
        private val declaredLength: Long,
        private val viaOutputStream: Boolean,
    ) : RequestBody() {
        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = declaredLength

        override fun writeTo(sink: BufferedSink) {
            if (viaOutputStream) {
                sink.outputStream().use { it.write(bytes) }
            } else {
                sink.write(bytes)
                sink.close()
            }
        }
    }

    /**
     * Unknown-length body that writes [bytes] through `sink.outputStream()`, closes that stream, and
     * then throws `IOException("boom")`. Without [proceed] it does so inside
     * `sink.outputStream().use { }` (so the close runs as the exception leaves the block); with
     * [proceed] it closes the stream explicitly and waits (bounded) for the test to release it
     * before throwing, so a test can observe the gap between the close and the failure.
     */
    private class CloseThenFailBody(
        private val bytes: ByteArray,
        private val proceed: CountDownLatch?,
    ) : RequestBody() {
        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = -1L

        override fun writeTo(sink: BufferedSink) {
            if (proceed == null) {
                sink.outputStream().use { os ->
                    os.write(bytes)
                    throw IOException("boom")
                }
            }
            val os = sink.outputStream()
            os.write(bytes)
            os.close()
            // Generous: every test releases it in a finally, so a passing run never waits this long.
            proceed.await(30, TimeUnit.SECONDS)
            throw IOException("boom")
        }
    }

    /**
     * Unknown-length body that writes [bytes] (and flushes them) from a short-lived helper thread,
     * waits for that thread to exit, counts down [helperJoined] if given, and then blocks on
     * [proceed] (bounded) before returning. While it blocks, the last thread that wrote into the
     * transport's pipe is dead, so a read of the drained pipe fails ("Write end dead" / "Pipe
     * broken") instead of waiting: a failure of the pipe itself, with nothing thrown by the body.
     */
    private class ExitedHelperThreadBody(
        private val bytes: ByteArray,
        private val proceed: CountDownLatch,
        private val helperJoined: CountDownLatch? = null,
    ) : RequestBody() {
        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = -1L

        override fun writeTo(sink: BufferedSink) {
            val failure = AtomicReference<Throwable?>()
            val helper =
                Thread {
                    try {
                        sink.write(bytes)
                        sink.flush()
                    } catch (t: Throwable) {
                        failure.set(t)
                    }
                }
            helper.start()
            helper.join()
            failure.get()?.let { throw it }
            helperJoined?.countDown()
            // Generous: every test releases it in a finally, and the transport's teardown interrupts it.
            proceed.await(30, TimeUnit.SECONDS)
        }
    }

    /**
     * Known-length body that writes all of [bytes] in 8 KiB chunks (flushing each), then waits
     * (bounded) on [proceed] if given, and then throws [failure] if given or returns normally.
     */
    private class WriteAllThenWaitBody(
        private val bytes: ByteArray,
        private val proceed: CountDownLatch?,
        private val failure: IOException?,
    ) : RequestBody() {
        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = bytes.size.toLong()

        override fun writeTo(sink: BufferedSink) {
            var offset = 0
            while (offset < bytes.size) {
                val n = minOf(8 * 1024, bytes.size - offset)
                sink.write(bytes, offset, n)
                sink.flush()
                offset += n
            }
            // Generous: every test releases it in a finally, so a passing run never waits this long.
            proceed?.await(30, TimeUnit.SECONDS)
            failure?.let { throw it }
        }
    }

    /**
     * Unknown-length body that writes [bytesBefore] bytes (flushed, when positive) and then throws
     * [failure], which may be any [Throwable], including an [Error].
     */
    private class ThrowingStreamBody(
        private val bytesBefore: Int,
        private val failure: Throwable,
    ) : RequestBody() {
        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = -1L

        override fun writeTo(sink: BufferedSink) {
            if (bytesBefore > 0) {
                sink.write(ByteArray(bytesBefore))
                sink.flush()
            }
            throw failure
        }
    }

    /**
     * Unknown-length body that writes nothing: it trips [entered] as soon as its [writeTo] starts,
     * waits (bounded) on [proceed], and trips [exited] once its [writeTo] returns or aborts, e.g.
     * when the transport's teardown interrupts it.
     */
    private class SilentWaitingBody(
        private val entered: CountDownLatch,
        private val proceed: CountDownLatch,
        private val exited: CountDownLatch,
    ) : RequestBody() {
        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = -1L

        override fun writeTo(sink: BufferedSink) {
            entered.countDown()
            try {
                proceed.await(30, TimeUnit.SECONDS)
            } finally {
                exited.countDown()
            }
        }
    }

    /**
     * Unknown-length body that writes and flushes [first], waits (bounded) on [between], writes and
     * flushes [second], counts down [returned], and returns normally.
     */
    private class TwoChunkBody(
        private val first: ByteArray,
        private val second: ByteArray,
        private val between: CountDownLatch,
        private val returned: CountDownLatch,
    ) : RequestBody() {
        override fun mediaType(): MediaType = CommonMediaTypes.APPLICATION_OCTET_STREAM

        override fun contentLength(): Long = -1L

        override fun writeTo(sink: BufferedSink) {
            sink.write(first)
            sink.flush()
            between.await(30, TimeUnit.SECONDS)
            sink.write(second)
            sink.flush()
            returned.countDown()
        }
    }

    /**
     * Forwards to [target] but catches every [IOException] a write raises, recording the first in
     * [swallowed] and dropping the bytes: a careless layer between a body and the transport.
     */
    private class SwallowingOutputStream(
        private val target: OutputStream,
        private val swallowed: AtomicReference<IOException?>,
    ) : OutputStream() {
        override fun write(b: Int) = swallow { target.write(b) }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) = swallow { target.write(b, off, len) }

        override fun flush() = target.flush()

        override fun close() = target.close()

        private inline fun swallow(write: () -> Unit) {
            try {
                write()
            } catch (e: IOException) {
                swallowed.compareAndSet(null, e)
            }
        }
    }

    /** Forwards to [target], splitting every array write into single-byte `write(Int)` calls. */
    private class ByteWiseOutputStream(
        private val target: OutputStream,
    ) : OutputStream() {
        override fun write(b: Int) = target.write(b)

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            for (i in off until off + len) {
                target.write(b[i].toInt())
            }
        }

        override fun flush() = target.flush()

        override fun close() = target.close()
    }

    /** Minimal [org.dexpace.sdk.core.auth.ChallengeHandler] stub for the proxy challenge-handler acceptance test. */
    private object NoopChallengeHandler : org.dexpace.sdk.core.auth.ChallengeHandler {
        override fun handleChallenges(
            method: Method,
            uri: java.net.URI,
            challenges: List<org.dexpace.sdk.core.auth.AuthChallenge>,
            isProxy: Boolean,
        ): org.dexpace.sdk.core.auth.AuthorizationHeader? = null

        override fun canHandle(challenges: List<org.dexpace.sdk.core.auth.AuthChallenge>): Boolean = false
    }

    /**
     * A minimal [HttpClient] whose async dispatch throws synchronously on the caller's thread,
     * modelling a client (or a future JDK) that does not package every `sendAsync` failure into the
     * returned future. Only [sendAsync] is exercised by [JdkHttpTransport.executeAsync]; the rest
     * are inert stubs that are never invoked on the dispatch path under test. In particular
     * [sslContext] returns `SSLContext.getDefault()` only to satisfy the abstract member — its
     * checked `NoSuchAlgorithmException` and the cost of materialising the JVM default SSL context
     * never apply here because the path under test never reads the context; likewise [send] throws
     * rather than returning a stub response, as the synchronous path is never reached.
     */
    private class SyncThrowingDispatchClient(
        private val failure: RuntimeException,
    ) : HttpClient() {
        override fun cookieHandler(): Optional<CookieHandler> = Optional.empty()

        override fun connectTimeout(): Optional<Duration> = Optional.empty()

        override fun followRedirects(): HttpClient.Redirect = HttpClient.Redirect.NEVER

        override fun proxy(): Optional<ProxySelector> = Optional.empty()

        override fun sslContext(): SSLContext = SSLContext.getDefault()

        override fun sslParameters(): SSLParameters = SSLParameters()

        override fun authenticator(): Optional<Authenticator> = Optional.empty()

        override fun version(): HttpClient.Version = HttpClient.Version.HTTP_1_1

        override fun executor(): Optional<Executor> = Optional.empty()

        override fun <T> send(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): HttpResponse<T> = throw UnsupportedOperationException("synchronous send is not used by this test double")

        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> = throw failure

        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>?,
        ): CompletableFuture<HttpResponse<T>> = throw failure
    }

    @Test
    fun `a deadline that passes on the way into the transport starts no JDK send`() {
        // TRANSPORT-32: the server alone cannot tell, since a send started with the 1 ms floor
        // a passed deadline gets also fails before the request reaches it.
        val counting = SendCountingClient(HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build())
        JdkHttpTransport.create(counting).use { transport ->
            val clock = ManualClock()
            val options = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
            val request = Request.builder().get().url(server.url("/expired").toUrl()).build()

            val sync = HttpPipeline.builder(DeadlinePassingView(transport, clock, async = false)).clock(clock).build()
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { sync.send(request, options) }

            val async =
                HttpPipeline.builder(DeadlinePassingView(transport, clock, async = true))
                    .clock(clock)
                    .executor { it.run() }
                    .build()
            val failure =
                assertFailsWith<ExecutionException> {
                    async.sendAsync(request, options).get(5, TimeUnit.SECONDS)
                }
            org.dexpace.sdk.core.testing.unwrapWireCause<DeadlineExceededException>(failure.cause!!)

            assertEquals(0, counting.sends.get(), "no send may start once the deadline has passed")
            assertEquals(0, server.requestCount)
        }
    }

    /** Moves [clock] past the call's one-second deadline once the engine's own check has run. */
    private class DeadlinePassingView(
        private val delegate: HttpTransport,
        private val clock: ManualClock,
        private val async: Boolean,
    ) : HttpTransport {
        override fun execute(
            request: Request,
            call: Call,
        ): Response {
            clock.advance(Duration.ofSeconds(5))
            return delegate.execute(request, call)
        }

        override fun executeAsync(
            request: Request,
            call: Call,
        ): CompletionStage<Response>? {
            if (!async) {
                return null
            }
            clock.advance(Duration.ofSeconds(5))
            return delegate.executeAsync(request, call)
        }
    }

    /** Forwards to [delegate], counting every `send` and `sendAsync`. */
    private class SendCountingClient(
        private val delegate: HttpClient,
    ) : HttpClient() {
        val sends: AtomicInteger = AtomicInteger(0)

        override fun cookieHandler(): Optional<CookieHandler> = delegate.cookieHandler()

        override fun connectTimeout(): Optional<Duration> = delegate.connectTimeout()

        override fun followRedirects(): HttpClient.Redirect = delegate.followRedirects()

        override fun proxy(): Optional<ProxySelector> = delegate.proxy()

        override fun sslContext(): SSLContext = delegate.sslContext()

        override fun sslParameters(): SSLParameters = delegate.sslParameters()

        override fun authenticator(): Optional<Authenticator> = delegate.authenticator()

        override fun version(): HttpClient.Version = delegate.version()

        override fun executor(): Optional<Executor> = delegate.executor()

        override fun <T> send(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): HttpResponse<T> {
            sends.incrementAndGet()
            return delegate.send(request, responseBodyHandler)
        }

        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
        ): CompletableFuture<HttpResponse<T>> {
            sends.incrementAndGet()
            return delegate.sendAsync(request, responseBodyHandler)
        }

        override fun <T> sendAsync(
            request: HttpRequest,
            responseBodyHandler: HttpResponse.BodyHandler<T>,
            pushPromiseHandler: HttpResponse.PushPromiseHandler<T>?,
        ): CompletableFuture<HttpResponse<T>> {
            sends.incrementAndGet()
            return delegate.sendAsync(request, responseBodyHandler, pushPromiseHandler)
        }
    }

    @Test
    fun `eager copy of 4 MiB against 10 byte declared length pulls at most one 8 KiB slice and never retries`() {
        val maxRead = java.util.concurrent.atomic.AtomicLong(0L)
        val totalRead = java.util.concurrent.atomic.AtomicLong(0L)
        val base = Io.provider
        val spyingProvider =
            object : IoProvider by base {
                override fun bufferedSink(sink: org.dexpace.sdk.core.io.Sink): BufferedSink {
                    val delegate = base.bufferedSink(sink)
                    return object : BufferedSink by delegate {
                        override fun write(source: ByteArray): BufferedSink {
                            val backing = base.buffer()
                            backing.write(source)
                            val countingBuffer =
                                object : org.dexpace.sdk.core.io.Buffer by backing {
                                    override fun readByteArray(byteCount: Long): ByteArray {
                                        maxRead.accumulateAndGet(byteCount, ::maxOf)
                                        totalRead.addAndGet(byteCount)
                                        return backing.readByteArray(byteCount)
                                    }
                                }
                            sink.write(countingBuffer, source.size.toLong())
                            return this
                        }
                    }
                }
            }
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val overLongBody =
            object : RequestBody() {
                override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                override fun contentLength(): Long = 10L

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: BufferedSink) {
                    attempts.incrementAndGet()
                    sink.write(ByteArray(4 * 1024 * 1024))
                }
            }
        server.enqueue(MockResponse.Builder().code(200).body("must-not-send").build())
        val retry =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder()
                .maxRetries(2)
                .baseDelay(Duration.ofMillis(1))
                .build()
        val pipeline = HttpPipeline.builder(transport).install(retry).build()
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/bounded-copy").toUrl())
                .body(overLongBody)
                .build()

        withIoProvider(spyingProvider) {
            val ex =
                assertFailsWith<org.dexpace.sdk.core.errors.TransportException> {
                    pipeline.send(request).close()
                }
            assertFalse(ex.isRetryable, "over-long eager body must not be retryable")
            assertFalse(ex.mayHaveReachedServer, "over-long eager body fails before dispatch")
        }

        assertEquals(0, server.requestCount, "no request may be dispatched for over-long eager body")
        assertEquals(1, attempts.get(), "over-long eager body must not be retried")
        assertTrue(
            maxRead.get() in 1L..8192L,
            "CopySink must slice reads to at most 8 KiB, saw max single read ${maxRead.get()} bytes",
        )
        assertTrue(
            totalRead.get() in 1L..8192L,
            "CopySink must stop after at most one 8 KiB slice, pulled ${totalRead.get()} bytes",
        )
    }

    @Test
    fun `streamed body declaring 100 KiB writing 50000 or 150000 bytes fails once without retry`() {
        val retry =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder()
                .maxRetries(2)
                .baseDelay(Duration.ofMillis(1))
                .build()
        val pipeline = HttpPipeline.builder(transport).install(retry).build()

        for (actualBytes in listOf(50_000, 150_000)) {
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            val body =
                object : RequestBody() {
                    override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                    override fun contentLength(): Long = 100L * 1024L

                    override fun isReplayable(): Boolean = true

                    override fun writeTo(sink: BufferedSink) {
                        attempts.incrementAndGet()
                        sink.write(ByteArray(actualBytes))
                        sink.flush()
                    }
                }
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            val req =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/mismatch-$actualBytes").toUrl())
                    .body(body)
                    .build()
            val ex =
                assertFailsWith<org.dexpace.sdk.core.errors.TransportException>("actual=$actualBytes") {
                    pipeline.send(req).close()
                }
            assertFalse(ex.isRetryable, "actual=$actualBytes: length mismatch must not be retryable")
            assertTrue(ex.mayHaveReachedServer, "actual=$actualBytes: streamed mismatch may have reached server")
            assertEquals(1, attempts.get(), "actual=$actualBytes: length mismatch must not be retried")
        }
    }

    @Test
    fun `http2 over TLS streams known-length body and strips colon status pseudo-header`() {
        withHttp2TlsServer { tlsServer, h2Transport ->
            val payload = randomBytes(128 * 1024, seed = 504L)
            tlsServer.enqueue(MockResponse.Builder().code(200).addHeader("X-H2", "yes").body("ok").build())
            val wholeReq =
                Request.builder()
                    .method(Method.POST)
                    .url(tlsServer.url("/h2-stream").toUrl())
                    .body(RequestBody.create(payload, CommonMediaTypes.APPLICATION_OCTET_STREAM))
                    .build()
            h2Transport.execute(wholeReq).use { response ->
                assertEquals(Protocol.HTTP_2, response.protocol, "must negotiate HTTP/2 over TLS")
                assertEquals(200, response.status.code)
                assertNull(response.headers.get(":status"), ":status pseudo-header must be stripped")
                assertTrue(
                    response.headers.names().none { it.startsWith(':') },
                    "no HTTP/2 pseudo-header may appear in response headers: ${response.headers.names()}",
                )
                assertEquals("yes", response.headers.get("X-H2"))
                assertEquals("ok", response.body.string())
            }
            val recorded = tlsServer.takeRequest()
            assertEquals(payload.size.toString(), recorded.headers["Content-Length"])
            assertContentEquals(payload, recorded.body?.toByteArray())
        }
    }

    @Test
    fun `http2 over TLS fails promptly on mid-write body IOException for sync and async`() {
        withHttp2TlsServer { tlsServer, h2Transport ->
            for (async in listOf(false, true)) {
                tlsServer.enqueue(MockResponse.Builder().code(200).body("never").build())
                val failReq =
                    Request.builder()
                        .method(Method.POST)
                        .url(tlsServer.url("/h2-mid-fail-$async").toUrl())
                        .body(
                            PartialThenFailingBody(
                                CommonMediaTypes.APPLICATION_OCTET_STREAM,
                                declaredLength = 128L * 1024L,
                                replayable = false,
                            ),
                        )
                        .build()
                assertSendFailsPromptlyWith("simulated mid-write failure", "h2 async=$async") {
                    if (async) {
                        try {
                            h2Transport.executeAsync(failReq, Call.NONE)
                                .toCompletableFuture()
                                .get(15, TimeUnit.SECONDS)
                                .close()
                        } catch (e: ExecutionException) {
                            throw e.cause ?: e
                        }
                    } else {
                        h2Transport.execute(failReq).close()
                    }
                }
            }
        }
    }

    @Test
    fun `http2 over TLS withholds final declared byte when body fails after every byte`() {
        withHttp2TlsServer { tlsServer, h2Transport ->
            val declared = 96 * 1024
            val bytes = randomBytes(declared, seed = 5040L)
            val dispatched = java.util.concurrent.LinkedBlockingQueue<RecordedRequest>()
            tlsServer.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        dispatched.add(request)
                        return MockResponse.Builder().code(200).build()
                    }
                }
            val failure = IOException("failed after every declared h2 byte")
            val endFailReq =
                Request.builder()
                    .method(Method.PUT)
                    .url(tlsServer.url("/h2-end-fail").toUrl())
                    .body(WriteAllThenWaitBody(bytes, proceed = null, failure))
                    .build()
            assertSendFailsPromptlyWith(failure.message!!, "h2 withheld final byte") {
                h2Transport.execute(endFailReq).close()
            }
            val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(500)
            while (System.nanoTime() < deadline) {
                val complete = dispatched.filter { it.failure == null && it.bodySize == declared.toLong() }
                assertTrue(complete.isEmpty(), "server must never receive complete H2 body, got $complete")
                Thread.sleep(50)
            }
        }
    }

    private fun withHttp2TlsServer(block: (MockWebServer, JdkHttpTransport) -> Unit) {
        val cert =
            okhttp3.tls.HeldCertificate.Builder()
                .addSubjectAlternativeName("localhost")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val serverCerts = okhttp3.tls.HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = okhttp3.tls.HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { tlsServer ->
            tlsServer.useHttps(serverCerts.sslSocketFactory())
            tlsServer.protocols = listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1)
            tlsServer.start()
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_2)
                .buildWith(HttpClient.newBuilder().sslContext(clientCerts.sslContext()))
                .use { h2Transport -> block(tlsServer, h2Transport) }
        }
    }

    @Test
    fun `streamed body UncheckedIOException propagates unchanged after one attempt`() {
        val retry =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder()
                .maxRetries(2)
                .baseDelay(Duration.ofMillis(1))
                .build()
        val pipeline = HttpPipeline.builder(transport).install(retry).executor { it.run() }.build()
        for (async in listOf(false, true)) {
            val uio = UncheckedIOException("body unchecked io", IOException("inner"))
            val attempts = java.util.concurrent.atomic.AtomicInteger(0)
            val body = failingReplayableBody(70_000L, attempts, uio)
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            val req = Request.builder().method(Method.POST).url(server.url("/uio-$async").toUrl()).body(body).build()
            val thrown =
                assertFails("async=$async") {
                    if (async) {
                        try {
                            pipeline.sendAsync(req).get(15, TimeUnit.SECONDS).close()
                        } catch (e: ExecutionException) {
                            throw e.cause ?: e
                        }
                    } else {
                        pipeline.send(req).close()
                    }
                }
            assertSame(uio, thrown, "async=$async: streamed UncheckedIOException must propagate unchanged")
            assertEquals(1, attempts.get(), "async=$async: streamed UncheckedIOException must not retry")
        }
    }

    @Test
    fun `streamed body CompletionException over IOException propagates unchanged on sync`() {
        val retry =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder()
                .maxRetries(2)
                .baseDelay(Duration.ofMillis(1))
                .build()
        val pipeline = HttpPipeline.builder(transport).install(retry).build()
        val ce = java.util.concurrent.CompletionException("body completion io", IOException("inner"))
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val req =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/ce-sync").toUrl())
                .body(failingReplayableBody(70_000L, attempts, ce))
                .build()
        val thrown = assertFails { pipeline.send(req).close() }
        assertSame(ce, thrown, "streamed CompletionException(IOException) sync must propagate unchanged")
        assertEquals(1, attempts.get(), "streamed CompletionException(IOException) sync must not retry")
    }

    @Test
    fun `streamed non-timeout InterruptedIOException preserves identity on interrupted caller`() {
        val iio = InterruptedIOException("body interrupted")
        val iioBody =
            object : RequestBody() {
                override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                override fun contentLength(): Long = 128L * 1024L

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: BufferedSink) {
                    throw iio
                }
            }
        val stream = JdkRequestBodyAdapter.openSubscriptionStreamForTest(iioBody)
        val streamEx = stream.use { assertFailsWith<UncheckedIOException> { it.readBytes() } }
        assertSame(iio, streamEx.cause, "non-timeout InterruptedIOException must not be wrapped in NetworkException")
        Thread.currentThread().interrupt()
        try {
            val classified =
                org.dexpace.sdk.transport.jdkhttp.internal.classifyExecutionFailure(
                    ExecutionException(streamEx),
                    Call.NONE,
                )
            assertSame(iio, classified, "interrupted caller must receive original InterruptedIOException unchanged")
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must stay set")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `eager body IOException over final NetworkException is non-retryable and not reached`() {
        val attempts = java.util.concurrent.atomic.AtomicInteger(0)
        val eagerFinalBody =
            object : RequestBody() {
                override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                override fun contentLength(): Long = 10L

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: BufferedSink) {
                    attempts.incrementAndGet()
                    throw IOException(
                        "outer",
                        NetworkException("final", isRetryable = false, mayHaveReachedServer = false),
                    )
                }
            }
        server.enqueue(MockResponse.Builder().code(200).body("never").build())
        val retry =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder()
                .maxRetries(2)
                .baseDelay(Duration.ofMillis(1))
                .build()
        val pipeline = HttpPipeline.builder(transport).install(retry).build()
        val req =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/eager-final").toUrl())
                .body(eagerFinalBody)
                .build()
        val ex = assertFailsWith<org.dexpace.sdk.core.errors.TransportException> { pipeline.send(req).close() }
        assertFalse(ex.isRetryable, "eager IOException over final cause must not be retryable")
        assertFalse(ex.mayHaveReachedServer, "eager copy failure runs before dispatch (mayHaveReachedServer=false)")
        assertEquals(1, attempts.get(), "eager final failure must not be retried")
        assertEquals(0, server.requestCount, "eager failure must not dispatch a request")
    }

    private fun failingReplayableBody(
        declaredLength: Long,
        attempts: java.util.concurrent.atomic.AtomicInteger,
        failure: Throwable,
    ): RequestBody =
        object : RequestBody() {
            override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

            override fun contentLength(): Long = declaredLength

            override fun isReplayable(): Boolean = true

            override fun writeTo(sink: BufferedSink) {
                attempts.incrementAndGet()
                sink.write(ByteArray(1024))
                sink.flush()
                throw failure
            }
        }

    @Test
    fun `raw socket obs-text decodes valid UTF-8 and falls back to ISO-8859-1 on both JDK 11 and 21`() {
        val rawResponse =
            ByteArrayOutputStream().apply {
                write("HTTP/1.1 200 OK\r\n".toByteArray(Charsets.US_ASCII))
                write("X-Utf8: caf".toByteArray(Charsets.US_ASCII))
                write(byteArrayOf(0xC3.toByte(), 0xA9.toByte()))
                write("\r\nX-Latin: caf".toByteArray(Charsets.US_ASCII))
                write(byteArrayOf(0xE9.toByte()))
                write("\r\nX-Emoji: ".toByteArray(Charsets.US_ASCII))
                write(byteArrayOf(0xF0.toByte(), 0x9F.toByte(), 0x98.toByte(), 0x80.toByte()))
                write("\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray(Charsets.US_ASCII))
            }.toByteArray()

        java.net.ServerSocket(0, 4, java.net.InetAddress.getLoopbackAddress()).use { listener ->
            val serverThread =
                Thread {
                    try {
                        listener.accept().use { socket ->
                            val input = socket.getInputStream()
                            var state = 0
                            while (state < 4) {
                                val b = input.read()
                                if (b == -1) break
                                state =
                                    when {
                                        (state == 0 || state == 2) && b == '\r'.code -> state + 1
                                        (state == 1 || state == 3) && b == '\n'.code -> state + 1
                                        b == '\r'.code -> 1
                                        else -> 0
                                    }
                            }
                            socket.getOutputStream().apply {
                                write(rawResponse)
                                flush()
                            }
                        }
                    } catch (_: IOException) {
                        // Closed on teardown.
                    }
                }
            serverThread.isDaemon = true
            serverThread.start()
            try {
                val req =
                    Request.builder()
                        .method(Method.GET)
                        .url(URL("http://127.0.0.1:${listener.localPort}/obs-text"))
                        .build()
                transport.execute(req).use { response ->
                    assertEquals("café", response.headers.get("X-Utf8"))
                    assertEquals("café", response.headers.get("X-Latin"))
                    assertEquals("\uD83D\uDE00", response.headers.get("X-Emoji"))
                    assertEquals("ok", response.body.string())
                }
            } finally {
                listener.close()
                serverThread.join(TimeUnit.SECONDS.toMillis(5))
            }
        }

        // Direct check for JDK 11 sign-extended characters (0xFFxx) even when running on JDK 21.
        assertEquals("café", org.dexpace.sdk.transport.jdkhttp.internal.ResponseAdapter.decodeFieldValue("caf\uFFE9"))
        assertEquals(
            "café",
            org.dexpace.sdk.transport.jdkhttp.internal.ResponseAdapter.decodeFieldValue("caf\uFFC3\uFFA9"),
        )
    }

    @Test
    fun `bodyless Content-Length framing per HTTP method matches JDK runtime`() {
        val jdkFeature = Runtime.version().feature()
        val methods =
            listOf(
                Method.GET,
                Method.HEAD,
                Method.TRACE,
                Method.DELETE,
                Method.OPTIONS,
                Method.POST,
                Method.PUT,
                Method.PATCH,
            )
        for (method in methods) {
            server.enqueue(MockResponse.Builder().code(200).build())
            val req =
                Request.builder()
                    .method(method)
                    .url(server.url("/framing-${method.name.lowercase()}").toUrl())
                    .build()
            transport.execute(req).use { assertEquals(200, it.status.code) }
            val recorded = server.takeRequest()
            val expectedContentLength =
                when (method) {
                    Method.GET -> if (jdkFeature >= 17) null else "0"
                    Method.DELETE -> if (jdkFeature >= 17) null else "0"
                    Method.HEAD -> if (jdkFeature >= 18) null else "0"
                    Method.PATCH -> if (jdkFeature >= 27) null else "0"
                    else -> "0"
                }
            assertEquals(
                expectedContentLength,
                recorded.headers["Content-Length"],
                "JDK $jdkFeature $method Content-Length header mismatch",
            )
        }

        // DELETE with a body still sends its Content-Length and body bytes.
        server.enqueue(MockResponse.Builder().code(200).build())
        val deleteWithBody =
            Request.builder()
                .method(Method.DELETE)
                .url(server.url("/delete-with-body").toUrl())
                .body(RequestBody.create("del-body", CommonMediaTypes.TEXT_PLAIN))
                .build()
        transport.execute(deleteWithBody).use { assertEquals(200, it.status.code) }
        val recordedDelete = server.takeRequest()
        assertEquals("8", recordedDelete.headers["Content-Length"])
        assertEquals("del-body", recordedDelete.body?.utf8())
    }
}
