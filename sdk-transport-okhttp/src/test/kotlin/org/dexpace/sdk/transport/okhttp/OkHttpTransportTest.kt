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
import mockwebserver3.junit5.StartStop
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okio.Buffer
import okio.Sink
import okio.Timeout
import okio.buffer
import org.dexpace.sdk.core.auth.BasicChallengeHandler
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.FileRequestBody
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.plugin.testing.assertDroppedHeaderLoggingModes
import org.dexpace.sdk.transport.okhttp.internal.RequestAdapter
import org.dexpace.sdk.transport.okhttp.internal.SdkRequestBodyAdapter
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.net.ServerSocket
import java.net.URI
import java.net.URL
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * MockWebServer-driven matrix exercising [OkHttpTransport] over [org.dexpace.sdk.core.client.HttpTransport].
 *
 * The 5 MB streaming case uses pre-allocated byte arrays; the assertion is MD5 round-trip
 * to keep test memory bounded.
 */
class OkHttpTransportTest {
    @StartStop
    private val server = MockWebServer()

    private lateinit var transport: OkHttpTransport

    @BeforeTest
    fun setUp() {
        transport = OkHttpTransport.builder().build()
    }

    // -------- sync golden paths --------

    @Test
    fun executeGetReturnsBody() {
        server.enqueue(MockResponse.Builder().code(200).body("hello").build())
        val request = simpleGet("/sync")
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("hello", response.body.source().readUtf8())
        }
    }

    @Test
    fun executePostSendsBody() {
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

    // -------- body-less methods that OkHttp requires a body for --------

    @Test
    fun executeBodylessPostSendsEmptyBody() {
        // The SDK treats a body as optional for every method, so a body-less POST is a valid,
        // publicly-constructible request. OkHttp's Request.Builder.method, however, rejects a
        // null body for POST/PUT/PATCH. The adapter must substitute a zero-length body so the
        // request dispatches with an empty payload instead of throwing IllegalArgumentException.
        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/bodyless-post").toUrl())
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }
        val recorded = server.takeRequest()
        assertEquals("", recorded.body?.utf8() ?: "")
        assertEquals("0", recorded.headers["Content-Length"], "empty body must report zero length")
        assertEquals("/bodyless-post", recorded.url.encodedPath)
    }

    @Test
    fun executeBodylessPutSendsEmptyBody() {
        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.PUT)
                .url(server.url("/bodyless-put").toUrl())
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }
        val recorded = server.takeRequest()
        assertEquals("", recorded.body?.utf8() ?: "")
        assertEquals("0", recorded.headers["Content-Length"], "empty body must report zero length")
    }

    @Test
    fun executeBodylessPatchSendsEmptyBody() {
        server.enqueue(MockResponse.Builder().code(201).build())
        val request =
            Request.builder()
                .method(Method.PATCH)
                .url(server.url("/bodyless-patch").toUrl())
                .build()
        transport.execute(request).use { response ->
            assertEquals(201, response.status.code)
        }
        val recorded = server.takeRequest()
        assertEquals("", recorded.body?.utf8() ?: "")
        assertEquals("0", recorded.headers["Content-Length"], "empty body must report zero length")
    }

    // -------- body on a body-forbidden method (GET/HEAD/TRACE/CONNECT) --------

    @Test
    fun bodyOnForbiddenMethodIsRejectedBeforeDispatch() {
        // OkHttp's Request.Builder.method throws IllegalArgumentException("method GET must not
        // have a request body.") for a GET carrying a body. That unchecked exception would escape
        // execute's @Throws(IOException) contract. The SDK rejects the body at request
        // construction (Request.Builder.build), so such a request is never built and never
        // reaches the transport.
        for (method in listOf(Method.GET, Method.HEAD, Method.TRACE, Method.CONNECT)) {
            assertFailsWith<IllegalArgumentException>("expected rejection for $method") {
                Request.builder()
                    .method(method)
                    .url(server.url("/forbidden-body").toUrl())
                    .body(RequestBody.create("x", null))
                    .build()
            }
        }
    }

    @Test
    fun bodylessGetDispatchesWithNoBody() {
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

    // -------- headers round-trip --------

    @Test
    fun headersRoundTrip() {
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
    fun inboundResponseHeaderWithNonAsciiValueIsPreserved() {
        // RFC 7230 permits obs-text (0x80+) in a field-value — e.g. a Latin-1 Content-Disposition
        // filename. The response adapter must surface it, not silently drop the header (the strict
        // outbound grammar would reject it; the inbound path relaxes only the ASCII restriction).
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
    fun restrictedHeadersAreDropped() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/restricted").toUrl())
                .body(RequestBody.create("payload", CommonMediaTypes.TEXT_PLAIN))
                .addHeader("Content-Length", "999")
                .addHeader("Host", "bogus.example")
                .addHeader("Transfer-Encoding", "chunked")
                .addHeader("X-Pass-Through", "kept")
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }
        val recorded = server.takeRequest()
        // OkHttp recomputes Content-Length from the actual body bytes.
        assertEquals("7", recorded.headers["Content-Length"], "Content-Length should match payload")
        // Host should be the MockWebServer address, not the bogus value supplied.
        val host = recorded.headers["Host"]
        assertNotNull(host)
        assertTrue(!host.contains("bogus.example"), "Host should be recomputed from URL, was $host")
        // Pass-through header still reaches the server.
        assertEquals("kept", recorded.headers["X-Pass-Through"])
    }

    @Test
    fun headerRejectedByOkHttpStricterRuleIsDroppedNotThrown() {
        // The SDK model layer permits any printable-ASCII header name (it rejects only control and
        // non-ASCII bytes), but OkHttp restricts a name to the RFC 7230 token bytes 0x21-0x7e and
        // throws an unchecked IllegalArgumentException otherwise. The adapter must drop such a header
        // — mirroring the JDK transport — so the exception never escapes execute()'s
        // @Throws(IOException) contract. A space (0x20) is a model-valid, non-token name byte; built
        // with toChar() to keep it unambiguous in source.
        val space = 32.toChar() // 0x20: printable ASCII the model permits, but not an RFC 7230 token char
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val request =
            Request.builder()
                .method(Method.GET)
                .url(server.url("/non-token-name").toUrl())
                .addHeader("X-Uni" + space + "code", "plain") // non-token name (interior space)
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
    fun isNonBlockingReturnsFalse() {
        assertFalse(transport.isNonBlocking(), "OkHttpTransport is blocking-only")
    }

    @Test
    fun droppedHeaderLoggingPolicyIsWiredThroughBuilderAndCreate() {
        // End-to-end forwarding test for DroppedHeaderLogging across Builder and create(); the
        // per-mode dedup rules themselves are also unit-tested in OutboundHeaderPolicyTest.
        val byoClient = OkHttpClient()
        try {
            assertDroppedHeaderLoggingModes(
                server = server,
                loggerName = "test.okhttp.dropped-header",
                eventName = "transport.okhttp.header.rejected",
                factories =
                    linkedMapOf(
                        "builder" to { policy -> OkHttpTransport.builder().droppedHeaderLogging(policy).build() },
                        "create" to { policy -> OkHttpTransport.create(byoClient, policy) },
                    ),
            )
        } finally {
            byoClient.dispatcher.executorService.shutdown()
        }
    }

    // -------- request body streaming --------

    @Test
    fun requestBodyStreamingMatrix() {
        val sizes = listOf(1, 1024, 100 * 1024, 5 * 1024 * 1024)
        for (size in sizes) {
            val bytes = randomBytes(size, seed = size.toLong())
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/stream-up-$size").toUrl())
                    .body(RequestBody.create(bytes, CommonMediaTypes.APPLICATION_OCTET_STREAM))
                    .build()
            transport.execute(request).use { it.body.source().readByteArray() }
            val recorded = server.takeRequest()
            val received = recorded.body?.toByteArray() ?: ByteArray(0)
            assertEquals(md5(bytes), md5(received), "round-trip mismatch at size=$size")
        }
    }

    // -------- response body streaming --------

    @Test
    fun responseBodyStreamingMatrix() {
        val sizes = listOf(1, 1024, 100 * 1024, 5 * 1024 * 1024)
        for (size in sizes) {
            val bytes = randomBytes(size, seed = -size.toLong())
            val okioBuffer = Buffer().write(bytes)
            server.enqueue(MockResponse.Builder().code(200).body(okioBuffer).build())
            val request = simpleGet("/stream-down-$size")
            transport.execute(request).use { response ->
                val read = response.body.source().readByteArray()
                assertContentEquals(bytes, read, "round-trip mismatch at size=$size")
            }
        }
    }

    // -------- origin authentication --------

    @Test
    fun originChallengeIsLeftToThePipelineEvenWithAJvmDefaultAuthenticator() {
        // OkHttp's java.net authenticator would answer a 401 from the JVM-wide default; both the
        // managed and the derived client must leave the challenge to the pipeline's Auth slot
        // (TRANSPORT-35). Nothing else in this module sets the default, so the test clears it after.
        java.net.Authenticator.setDefault(
            object : java.net.Authenticator() {
                override fun getPasswordAuthentication(): java.net.PasswordAuthentication =
                    java.net.PasswordAuthentication("u", "p".toCharArray())
            },
        )
        // Challenges every request without credentials and accepts any that carries them.
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (request.headers["Authorization"] == null) {
                        MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"r\"").build()
                    } else {
                        MockResponse.Builder().code(200).body("answered").build()
                    }
            }
        val byoClient = OkHttpClient()
        try {
            for (candidate in listOf(OkHttpTransport.builder().build(), OkHttpTransport.create(byoClient))) {
                candidate.use { managed ->
                    val before = server.requestCount
                    managed.execute(simpleGet("/origin-401")).use { response ->
                        assertEquals(401, response.status.code, "the 401 must reach the caller unanswered")
                    }
                    assertEquals(1, server.requestCount - before, "no re-send may follow the 401")
                }
            }
        } finally {
            java.net.Authenticator.setDefault(null)
            byoClient.dispatcher.executorService.shutdown()
        }
    }

    // -------- timeouts --------

    @Test
    fun connectTimeoutFires() {
        // Acquire a free port and immediately close the socket so connects fail fast (no
        // SYN-ACK). connectTimeout should still bound the wait.
        val deadPort = freePort()
        val shortTimeoutTransport =
            OkHttpTransport.builder()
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
        assertTrue(ex is IOException, "expected IOException, got ${ex::class}")
    }

    @Test
    fun readTimeoutFires() {
        // Headers delay is comfortably longer than the read timeout so the timeout fires
        // first, but short enough that MockWebServer's pending-response state has cleared
        // by the time `@StartStop` shuts it down at the end of the test. A 10-second delay
        // (and an interrupt from the test framework during shutdown) is what surfaces the
        // `Failed to close extension context` error we saw in earlier runs.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("late")
                .headersDelay(800, TimeUnit.MILLISECONDS)
                .build(),
        )
        val shortReadTransport =
            OkHttpTransport.builder()
                .readTimeout(Duration.ofMillis(200))
                .build()
        // A read timeout arrives as a SocketTimeoutException (an InterruptedIOException subtype),
        // but it is a timeout, not a cancellation: the transport surfaces it as a retryable
        // NetworkException and does not set the caller thread's interrupt flag.
        assertFailsWith<NetworkException> {
            shortReadTransport.execute(simpleGet("/slow")).close()
        }
        assertFalse(
            Thread.currentThread().isInterrupted,
            "a timeout must not leave the caller thread's interrupt flag set",
        )
        // Let MockWebServer's pending dispatch drain before @StartStop shuts it down.
        Thread.sleep(900)
    }

    @Test
    fun builderTimeoutsReachTheManagedClient() {
        // Each builder timeout configures the OkHttp client the builder makes; distinct values keep
        // one setter from passing for another.
        OkHttpTransport.builder()
            .connectTimeout(Duration.ofMillis(1_100))
            .readTimeout(Duration.ofMillis(1_200))
            .writeTimeout(Duration.ofMillis(1_300))
            .callTimeout(Duration.ofMillis(1_400))
            .build()
            .use { managed ->
                val client = underlyingClient(managed)
                assertEquals(1_100, client.connectTimeoutMillis, "connectTimeout")
                assertEquals(1_200, client.readTimeoutMillis, "readTimeout")
                assertEquals(1_300, client.writeTimeoutMillis, "writeTimeout")
                assertEquals(1_400, client.callTimeoutMillis, "callTimeout")
            }
    }

    // -------- per-call RequestOptions.timeout --------

    @Test
    fun perCallTimeoutFiresOnSlowResponse() {
        // A short per-attempt timeout must bound a slow exchange even though the default-built
        // transport imposes no callTimeout of its own. The headers delay comfortably exceeds the
        // 200ms per-attempt budget so the timeout fires.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("late")
                .headersDelay(800, TimeUnit.MILLISECONDS)
                .build(),
        )
        val options = RequestOptions.builder().attemptTimeout(Duration.ofMillis(200)).build()
        // A timeout is a retryable transport failure, not a cancellation: it surfaces as a
        // NetworkException (an IOException subtype) so Retry re-attempts it.
        val ex =
            org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> {
                Sender.of(transport).send(simpleGet("/slow-percall"), options).close()
            }
        assertTrue(ex.isRetryable, "a timeout must be retryable")
        // The timeout must NOT set the caller thread's interrupt flag; only a genuine interrupt
        // does. (This is why the previous `Thread.interrupted()` workaround is no longer needed.)
        assertFalse(
            Thread.currentThread().isInterrupted,
            "a timeout must not leave the caller thread's interrupt flag set",
        )
        // Let MockWebServer's pending dispatch drain before @StartStop shuts it down.
        Thread.sleep(900)
    }

    @Test
    fun callTimeoutAloneIsNotReportedAsAnAttemptDeadline() {
        // The header watchdog arms for whichever deadline comes first; with only a call timeout
        // set, nothing in the failure may name an attempt deadline.
        val dispatched = CountDownLatch(1)
        val release = CountDownLatch(1)
        val serverDone = CountDownLatch(1)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    dispatched.countDown()
                    try {
                        release.await(10, TimeUnit.SECONDS)
                        return MockResponse.Builder().code(200).body("late").build()
                    } finally {
                        serverDone.countDown()
                    }
                }
            }
        try {
            val options = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
            val ex =
                org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
                    Sender.of(transport).send(simpleGet("/slow-call-timeout"), options).close()
                }
            val messages = generateSequence<Throwable>(ex) { it.cause }.map { it.message.orEmpty() }.toList()
            assertTrue(messages.none { "Attempt" in it }, "only a call timeout was set: $messages")
        } finally {
            release.countDown()
            if (dispatched.count == 0L) {
                assertTrue(serverDone.await(10, TimeUnit.SECONDS), "MockWebServer dispatch must finish")
            }
        }
    }

    @Test
    fun subMillisPerCallTimeoutIsClampedNotDisabled() {
        // A positive sub-millisecond per-attempt timeout truncates to 0ms via Duration.toMillis(),
        // and okio's Timeout treats 0 as "no timeout". Without clamping this would silently DISABLE
        // the per-call timeout and let the slow exchange run to completion. The transport clamps the
        // applied deadline to at least 1ms, so the timeout stays finite and fires on the slow
        // response rather than being disabled.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body("late")
                .headersDelay(800, TimeUnit.MILLISECONDS)
                .build(),
        )
        // 500_000 ns = 0.5 ms → toMillis() == 0, the truncation the clamp exists to defend against.
        val subMillis = RequestOptions.builder().attemptTimeout(Duration.ofNanos(500_000)).build()
        // The clamped-but-finite timeout must still fire, surfacing as a retryable NetworkException.
        val ex =
            org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> {
                Sender.of(transport).send(simpleGet("/sub-ms-timeout"), subMillis).close()
            }
        assertTrue(ex.isRetryable, "a timeout must be retryable")
        assertFalse(
            Thread.currentThread().isInterrupted,
            "a timeout must not leave the caller thread's interrupt flag set",
        )
        // Let MockWebServer's pending dispatch drain before @StartStop shuts it down.
        Thread.sleep(900)
    }

    @Test
    fun perCallTimeoutHonouredWhenGenerousAndAbsent() {
        // Contrast for perCallTimeoutFiresOnSlowResponse: the SAME per-call mechanism with a
        // generous budget does NOT prematurely fail a moderately slow response, proving the
        // configured duration is honoured rather than a fixed tiny default. A second request with
        // EMPTY options (no per-call override) also succeeds — the no-override path is unchanged.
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

    // -------- transport error contract: NetworkException --------

    @Test
    fun connectionFailureSurfacesAsNetworkExceptionSync() {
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
    fun interruptIsNotWrappedAsNetworkException() {
        // A genuine thread interrupt must remain terminal: it surfaces as an InterruptedIOException
        // (with the interrupt flag re-asserted), never repackaged as a retryable NetworkException.
        // OkHttp collapses interrupts and timeouts into InterruptedIOException, so the transport
        // discriminates on the caller thread's interrupt flag; the interceptor sets that flag to
        // model a real interrupt (a timeout would leave it clear and be wrapped as a
        // NetworkException instead).
        val interceptedTransport =
            OkHttpTransport.create(
                OkHttpClient.Builder()
                    .addInterceptor {
                        Thread.currentThread().interrupt()
                        throw java.io.InterruptedIOException("simulated interrupt")
                    }
                    .build(),
            )
        val captured =
            assertFails {
                interceptedTransport.execute(simpleGet("/never-served"))
            }
        assertTrue(
            captured is java.io.InterruptedIOException,
            "interrupt must surface as InterruptedIOException, got ${captured::class}",
        )
        // An InterruptedIOException is disjoint from NetworkException (sibling IOException
        // subtypes), so surfacing the former proves the interrupt was NOT wrapped as the latter.
        // The transport re-asserts the interrupt flag on this thread; clear it so it does not
        // leak into later tests sharing the JUnit worker thread.
        Thread.interrupted()
    }

    // -------- cancellation --------

    @Test
    fun syncCancellationPropagates() {
        // Verifies the documented contract: when `execute` surfaces an
        // `InterruptedIOException`, the calling thread's interrupt status is preserved.
        // OkHttp 5.x's default transport uses plain `java.net.Socket` rather than
        // `SocketChannel`, so `Thread.interrupt()` does NOT in general abort a pending
        // socket read — we therefore model a genuine interrupt via a custom OkHttp
        // interceptor that sets the thread's interrupt flag before throwing an
        // `InterruptedIOException` (the flag is how the transport tells a real interrupt
        // apart from a timeout), and verify that our wrapper re-asserts
        // `Thread.currentThread().interrupt()` before rethrowing.
        val interceptedTransport =
            OkHttpTransport.create(
                OkHttpClient.Builder()
                    .addInterceptor(
                        Interceptor {
                            Thread.currentThread().interrupt()
                            throw java.io.InterruptedIOException("simulated interrupt")
                        },
                    )
                    .build(),
            )
        val errorRef = AtomicReference<Throwable?>()
        val interruptedAfter = AtomicBoolean(false)
        val worker =
            Thread {
                try {
                    interceptedTransport.execute(simpleGet("/never-served"))
                } catch (t: Throwable) {
                    errorRef.set(t)
                    interruptedAfter.set(Thread.currentThread().isInterrupted)
                }
            }
        worker.start()
        worker.join(3000)
        assertTrue(!worker.isAlive, "worker should exit when interceptor throws InterruptedIOException")
        val captured = errorRef.get()
        assertNotNull(captured, "expected InterruptedIOException to surface")
        assertTrue(
            captured is java.io.InterruptedIOException,
            "expected InterruptedIOException, got ${captured::class}",
        )
        assertTrue(interruptedAfter.get(), "Thread.currentThread().interrupt() should have been re-asserted")
    }

    // -------- proxy: unsupported challenge handler --------

    @Test
    fun proxyChallengeHandlerIsAcceptedAndIgnored() {
        // ProxyOptions.challengeHandler is not honoured by the OkHttp transport. Building a
        // transport with one set must be accepted (it logs a loud WARNING and falls back to Basic
        // auth from username/password) rather than throwing. We point the proxy at the
        // MockWebServer so the built transport still routes a normal request through it, proving
        // the proxy wiring survived the challenge-handler branch in applyProxy.
        val proxyOptions =
            ProxyOptions.builder()
                .type(ProxyOptions.Type.HTTP)
                .address(server.socketAddress)
                .username("proxy-user")
                .password("proxy-pass")
                .challengeHandler(BasicChallengeHandler("ignored-user", "ignored-pass"))
                .build()
        val proxiedTransport =
            OkHttpTransport.builder()
                .proxy(proxyOptions)
                .build()

        server.enqueue(MockResponse.Builder().code(200).body("via-proxy").build())
        // An HTTP forward proxy receives the request directly; MockWebServer records it.
        val request =
            Request.builder()
                .method(Method.GET)
                .url(URL("http://downstream.example/resource"))
                .build()
        proxiedTransport.execute(request).use { response ->
            assertEquals(200, response.status.code, "request routed through the configured proxy must succeed")
            assertEquals("via-proxy", response.body.source().readUtf8())
        }
        val recorded = server.takeRequest()
        // An HTTP forward proxy receives the absolute-form request target; its presence proves the
        // request was routed through the configured proxy (so the proxy wiring survived the
        // challenge-handler branch).
        assertEquals(
            "http://downstream.example/resource",
            recorded.target,
            "request must have been forwarded via the proxy in absolute form",
        )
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
    fun proxyFromEnvironmentAppliesConfiguredProxy() {
        // With https.proxyHost/https.proxyPort pointed at MockWebServer, proxyFromEnvironment()
        // must apply it: a request to an unresolvable `.example` host still reaches MockWebServer
        // (proving the forward proxy is in play) and arrives in absolute-form request-target.
        withProxySystemProperties(server.hostName, server.port) {
            server.enqueue(MockResponse.Builder().code(200).body("via-proxy").build())
            OkHttpTransport.builder().proxyFromEnvironment().build().use { proxied ->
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
            assertEquals(
                "http://downstream.example/resource",
                recorded.target,
                "request must have been forwarded via the env-configured proxy in absolute form",
            )
        }
    }

    @Test
    fun proxyFromEnvironmentIsOptIn() {
        // The very same proxy system properties are set, but a builder that does NOT call
        // proxyFromEnvironment() must ignore them: a direct request lands on MockWebServer with an
        // origin-form target, proving no forward proxy was inserted.
        withProxySystemProperties(server.hostName, server.port) {
            server.enqueue(MockResponse.Builder().code(200).body("direct").build())
            OkHttpTransport.builder().build().use { plain ->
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

    // -------- redirect behaviour --------

    @Test
    fun followRedirectsDefaultFalse() {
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
    fun byoFactoryRespectsClient() {
        server.enqueue(MockResponse.Builder().code(200).body("byo").build())
        val interceptorRan = AtomicBoolean(false)
        val customClient =
            OkHttpClient.Builder()
                .followRedirects(false)
                .addInterceptor(
                    Interceptor { chain ->
                        interceptorRan.set(true)
                        chain.proceed(chain.request())
                    },
                )
                .build()
        val unmanagedClientTransport = OkHttpTransport.create(customClient)
        unmanagedClientTransport.execute(simpleGet("/byo")).use { response ->
            assertEquals(200, response.status.code)
        }
        assertTrue(interceptorRan.get(), "custom interceptor should have been invoked")
    }

    // -------- protocol mapping --------

    @Test
    fun protocolMappingHttp11() {
        // MockWebServer defaults to HTTP/1.1 over plain text — verify the protocol is mapped.
        server.enqueue(MockResponse.Builder().code(200).body("h1").build())
        transport.execute(simpleGet("/proto")).use { response ->
            assertEquals(Protocol.HTTP_1_1, response.protocol)
        }
    }

    // -------- non-replayable body: single write, no OkHttp re-send --------

    @Test
    fun nonReplayableBodyIsSentOnce() {
        // A BufferedSource-backed body is single-use: a second writeTo trips its consume
        // guard. Because SdkRequestBodyAdapter now reports isOneShot()==true and the
        // SDK-managed client disables retryOnConnectionFailure, OkHttp writes the body
        // exactly once and the POST succeeds. An interceptor counts request-body writes to
        // prove there is exactly one.
        val writeCount = AtomicInteger(0)
        val countingClient =
            OkHttpClient.Builder()
                .followRedirects(false)
                .retryOnConnectionFailure(false)
                .addInterceptor(
                    Interceptor { chain ->
                        if (chain.request().body != null) {
                            writeCount.incrementAndGet()
                        }
                        chain.proceed(chain.request())
                    },
                )
                .build()
        val countingTransport = OkHttpTransport.create(countingClient)

        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val payload = "single-use-body-bytes"
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/one-shot").toUrl())
                .body(nonReplayableBody(payload))
                .build()

        countingTransport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }

        val recorded = server.takeRequest()
        assertEquals(payload, recorded.body?.utf8())
        assertEquals(1, writeCount.get(), "OkHttp must write the body exactly once")
    }

    @Test
    fun isOneShotReflectsReplayability() {
        // The adapter's isOneShot() drives OkHttp's re-send decision: a non-replayable SDK
        // body must report true (no re-send), a replayable body must report false.
        val nonReplayable = SdkRequestBodyAdapter(nonReplayableBody("x"))
        assertTrue(nonReplayable.isOneShot(), "non-replayable body must be one-shot")

        val replayable = SdkRequestBodyAdapter(RequestBody.create("x", CommonMediaTypes.TEXT_PLAIN))
        assertFalse(replayable.isOneShot(), "replayable body must not be one-shot")
    }

    // -------- vendor status codes are surfaced, not rejected --------

    @Test
    fun vendorStatusCodeIsSurfacedWithoutLeak() {
        // Cloudflare 520 is outside the canonical enum. The total Status.fromCode maps it to
        // a Status carrying the raw code; the response (and its body) must be surfaced and
        // closeable. Closing it returns the connection so a follow-up request reuses the pool
        // rather than leaking the socket.
        server.enqueue(MockResponse.Builder().code(520).body("origin down").build())
        transport.execute(simpleGet("/vendor-status")).use { response ->
            assertEquals(520, response.status.code, "vendor code must be surfaced verbatim")
            assertEquals("origin down", response.body.source().readUtf8())
        }
        // A second call succeeds, proving the first connection was released cleanly.
        server.enqueue(MockResponse.Builder().code(200).body("recovered").build())
        transport.execute(simpleGet("/after-vendor-status")).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("recovered", response.body.source().readUtf8())
        }
    }

    // -------- FileRequestBody --------

    @Test
    fun fileRequestBodyIsNeverHeldWhole(
        @TempDir tmp: Path,
    ) {
        val file = tmp.resolve("large.bin")
        Files.write(file, ByteArray(4 * 1024 * 1024))
        val request =
            Request.builder()
                .method(Method.POST)
                .url(URL("https://api.example/upload"))
                .body(FileRequestBody(file))
                .build()
        val body = checkNotNull(RequestAdapter(ClientLogger("test")).adapt(request).body)
        var largestWrite = 0L
        val socket =
            object : Sink {
                override fun write(
                    source: Buffer,
                    byteCount: Long,
                ) {
                    largestWrite = maxOf(largestWrite, source.size)
                    source.skip(byteCount)
                }

                override fun flush() = Unit

                override fun timeout(): Timeout = Timeout.NONE

                override fun close() = Unit
            }
        socket.buffer().use { body.writeTo(it) }
        assertTrue(largestWrite <= 64 * 1024, "the adapter buffered $largestWrite bytes of the file at once")
    }

    @Test
    fun fileRequestBodyIsSentInFull(
        @TempDir tmp: Path,
    ) {
        val bytes = randomBytes(64 * 1024, seed = 99L)
        val file = tmp.resolve("upload.bin")
        Files.write(file, bytes)

        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/file-upload").toUrl())
                .body(FileRequestBody(file, CommonMediaTypes.APPLICATION_OCTET_STREAM))
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }
        val recorded = server.takeRequest()
        val received = recorded.body?.toByteArray() ?: ByteArray(0)
        assertEquals(md5(bytes), md5(received), "uploaded file bytes must round-trip")
        assertEquals(
            "application/octet-stream",
            recorded.headers["Content-Type"]?.substringBefore(';'),
            "Content-Type from FileRequestBody must reach the wire",
        )
        assertEquals(bytes.size.toString(), recorded.headers["Content-Length"], "length must match count")
    }

    @Test
    fun fileRequestBodyHonoursPositionAndCount(
        @TempDir tmp: Path,
    ) {
        val bytes = randomBytes(10_000, seed = 7L)
        val file = tmp.resolve("slice.bin")
        Files.write(file, bytes)

        val position = 1_000L
        val count = 4_096L
        server.enqueue(MockResponse.Builder().code(200).build())
        val request =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/file-slice").toUrl())
                .body(
                    FileRequestBody(
                        file,
                        CommonMediaTypes.APPLICATION_OCTET_STREAM,
                        position,
                        count,
                    ),
                )
                .build()
        transport.execute(request).use { response ->
            assertEquals(200, response.status.code)
        }
        val recorded = server.takeRequest()
        val received = recorded.body?.toByteArray() ?: ByteArray(0)
        val expected = bytes.copyOfRange(position.toInt(), (position + count).toInt())
        assertContentEquals(expected, received, "only the requested byte range must be uploaded")
    }

    @Test
    fun fileRequestBodyIsReadFromItsOwnFileSystem(
        @TempDir tmp: Path,
    ) {
        val archive = URI.create("jar:" + tmp.resolve("bundle.zip").toUri())
        FileSystems.newFileSystem(archive, mapOf("create" to "true")).use { zip ->
            val file = zip.getPath("/entry.txt")
            Files.write(file, "from the archive".toByteArray())
            server.enqueue(MockResponse.Builder().code(200).build())
            val request =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/zip-entry").toUrl())
                    .body(FileRequestBody(file))
                    .build()
            transport.execute(request).use { response ->
                assertEquals(200, response.status.code)
            }
        }
        assertEquals("from the archive", server.takeRequest().body?.utf8())
    }

    // -------- helpers --------

    private fun simpleGet(path: String): Request =
        Request.builder()
            .method(Method.GET)
            .url(server.url(path).toUrl())
            .build()

    /**
     * Builds a single-use (non-replayable) body backed by a [BufferedSource]. A second
     * `writeTo` trips its consume guard, so any OkHttp re-send would throw — exactly the
     * failure [org.dexpace.sdk.transport.okhttp.internal.SdkRequestBodyAdapter.isOneShot]
     * exists to prevent.
     */
    private fun nonReplayableBody(content: String): RequestBody {
        val bytes = content.toByteArray(Charsets.UTF_8)
        return RequestBody.create(
            java.io.ByteArrayInputStream(bytes),
            bytes.size.toLong(),
            CommonMediaTypes.TEXT_PLAIN,
        )
    }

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

    @Test
    fun `a deadline that passes on the way into the transport starts no OkHttp call`() {
        // TRANSPORT-32: the server alone cannot tell, since a call started with the 1 ms floor a
        // passed deadline gets also fails before the request reaches it.
        val callsStarted = AtomicInteger(0)
        val client =
            OkHttpClient.Builder()
                .eventListener(
                    object : EventListener() {
                        override fun callStart(call: okhttp3.Call) {
                            callsStarted.incrementAndGet()
                        }
                    },
                )
                .build()
        OkHttpTransport.create(client).use { okTransport ->
            val clock = ManualClock()
            val passingView =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        // Past the call's one-second deadline, after the engine's own check ran.
                        clock.advance(Duration.ofSeconds(5))
                        return okTransport.execute(request, call)
                    }
                }
            val pipeline = HttpPipeline.builder(passingView).clock(clock).build()
            val options = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
            val request = Request.builder().get().url(server.url("/expired").toUrl()).build()
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
                pipeline.send(
                    request,
                    options,
                )
            }
            assertEquals(0, callsStarted.get(), "no OkHttp call may start once the deadline has passed")
            assertEquals(0, server.requestCount)
        }
    }

    @Test
    fun `ensureNotTimedOutAfterHeaders attaches close IOException as suppressed`() {
        val closeError = IOException("close boom")
        val failingCloseable = AutoCloseable { throw closeError }

        val thrown =
            assertFailsWith<NetworkException> {
                OkHttpTransport.ensureNotTimedOutAfterHeaders(failingCloseable, timedOut = true, call = Call.NONE)
            }

        assertEquals(listOf<Throwable>(closeError), thrown.suppressed.toList())
    }

    @Test
    fun `ensureNotTimedOutAfterHeaders promotes VirtualMachineError from close`() {
        val vmError = object : VirtualMachineError("fatal oom") {}
        val failingCloseable = AutoCloseable { throw vmError }

        val thrown =
            assertFailsWith<VirtualMachineError> {
                OkHttpTransport.ensureNotTimedOutAfterHeaders(failingCloseable, timedOut = true, call = Call.NONE)
            }

        assertSame(vmError, thrown)
        assertEquals(1, thrown.suppressed.size)
        assertIs<NetworkException>(thrown.suppressed[0])
    }

    @Test
    fun `ws and wss URLs are rejected identically by canSend and execute without hitting server`() {
        // Request.Builder.url(String) rewrites ws:/wss: to http:/https:; parsing via toHttpUrl()
        // keeps execute aligned with canSend (TRANSPORT-38, XCUT-19).
        val dummyHandler =
            object : java.net.URLStreamHandler() {
                override fun openConnection(u: URL): java.net.URLConnection =
                    throw UnsupportedOperationException("not used")
            }
        val urls =
            listOf(
                URL("ws", "127.0.0.1", server.port, "/ws-probe?api_key=TOP_SECRET", dummyHandler),
                URL(
                    null,
                    "wss://user:TOP_SECRET@127.0.0.1:${server.port}/ws-probe?api_key=TOP_SECRET",
                    dummyHandler,
                ),
            )
        server.enqueue(MockResponse.Builder().code(200).body("must-not-reach").build())
        for (wsUrl in urls) {
            assertFalse(transport.canSend(wsUrl), "canSend must reject $wsUrl")
            val req = Request.builder().method(Method.GET).url(wsUrl).build()
            val ex =
                assertFailsWith<IllegalArgumentException>("execute must reject $wsUrl with IAE") {
                    transport.execute(req, Call.NONE).close()
                }
            assertNull(ex.cause, "URL adaptation failure must carry no native cause")
            val msg = ex.message.orEmpty()
            assertFalse(msg.contains("TOP_SECRET"), "rejection message leaked secret: $msg")
            assertFalse(msg.contains("ws-probe"), "rejection message leaked path: $msg")
            assertFalse(msg.contains("api_key"), "rejection message leaked query: $msg")
            assertTrue(
                msg.contains("${wsUrl.protocol}://127.0.0.1:${server.port}"),
                "expected origin in rejection message: $msg",
            )
        }
        assertEquals(0, server.requestCount, "rejected ws/wss URLs must never reach MockWebServer")
    }

    @Test
    fun `503 with Retry-After zero is not resent and caller interceptors see the real header`() {
        val replayablePost =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/retry-after-503").toUrl())
                .body(RequestBody.create("payload", CommonMediaTypes.TEXT_PLAIN))
                .build()

        for (managed in listOf(true, false)) {
            val label = if (managed) "managed" else "byo"
            val callCounter = AtomicInteger(0)
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        if (callCounter.incrementAndGet() == 1) {
                            MockResponse.Builder()
                                .code(503)
                                .addHeader("Retry-After", "0")
                                .body("busy")
                                .build()
                        } else {
                            MockResponse.Builder().code(200).body("should-not-retry").build()
                        }
                }

            val networkSeen = AtomicReference<List<String>>()
            val appSeen = AtomicReference<List<String>>()
            val networkRecorder =
                Interceptor { chain ->
                    chain.proceed(chain.request()).also { resp ->
                        networkSeen.set(resp.headers.values("Retry-After"))
                    }
                }
            val appRecorder =
                Interceptor { chain ->
                    chain.proceed(chain.request()).also { resp ->
                        appSeen.set(resp.headers.values("Retry-After"))
                    }
                }

            val byoClient =
                if (managed) {
                    null
                } else {
                    OkHttpClient.Builder()
                        .addNetworkInterceptor(networkRecorder)
                        .addInterceptor(appRecorder)
                        .build()
                }
            val candidate =
                if (managed) {
                    OkHttpTransport.builder().buildWith(
                        OkHttpClient.Builder()
                            .addNetworkInterceptor(networkRecorder)
                            .addInterceptor(appRecorder),
                    )
                } else {
                    OkHttpTransport.create(byoClient!!)
                }
            try {
                candidate.use { okTransport ->
                    okTransport.execute(replayablePost, Call.NONE).use { response ->
                        assertEquals(503, response.status.code, "$label: must return 503, not retry to 200")
                        assertEquals(listOf("0"), response.headers.values("Retry-After"), "$label: SDK response header")
                        assertEquals("busy", response.body.string(), "$label: response body")
                    }
                }
                assertEquals(1, callCounter.get(), "$label: server must receive exactly one request")
                assertEquals(
                    listOf("0"),
                    networkSeen.get(),
                    "$label: caller network interceptor must see real Retry-After, not masked header",
                )
                assertEquals(
                    listOf("0"),
                    appSeen.get(),
                    "$label: caller application interceptor must see real Retry-After",
                )
            } finally {
                byoClient?.dispatcher?.executorService?.shutdown()
            }
        }
    }

    @Test
    fun `managed client sends Accept-Encoding identity when absent and preserves raw gzip while BYO is untouched`() {
        val plain = "hello compressed world".repeat(16)
        val compressed = gzipBytes(plain.toByteArray(Charsets.UTF_8))

        // 1. Managed client without Accept-Encoding sends identity and returns raw compressed bytes + header.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Encoding", "gzip")
                .body(okio.Buffer().write(compressed))
                .build(),
        )
        transport.execute(simpleGet("/managed-gzip"), Call.NONE).use { response ->
            assertEquals("gzip", response.headers.get("Content-Encoding"))
            assertContentEquals(compressed, response.body.bytes())
        }
        val managedWire = server.takeRequest()
        assertEquals("identity", managedWire.headers["Accept-Encoding"])

        // 2. Managed client preserves an explicit caller Accept-Encoding header.
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val explicitReq =
            Request.builder()
                .method(Method.GET)
                .url(server.url("/managed-explicit").toUrl())
                .addHeader("Accept-Encoding", "gzip")
                .build()
        transport.execute(explicitReq, Call.NONE).use { assertEquals(200, it.status.code) }
        val explicitWire = server.takeRequest()
        assertEquals("gzip", explicitWire.headers["Accept-Encoding"])

        // 3. BYO client is untouched: OkHttp adds Accept-Encoding: gzip and transparently inflates.
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Encoding", "gzip")
                .body(okio.Buffer().write(compressed))
                .build(),
        )
        val byoClient = OkHttpClient()
        try {
            OkHttpTransport.create(byoClient).use { byoTransport ->
                byoTransport.execute(simpleGet("/byo-gzip"), Call.NONE).use { response ->
                    assertNull(response.headers.get("Content-Encoding"), "BYO OkHttp inflates gzip transparently")
                    assertEquals(plain, response.body.string())
                }
            }
            val byoWire = server.takeRequest()
            assertEquals("gzip", byoWire.headers["Accept-Encoding"])
        } finally {
            byoClient.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `raw socket obs-text yields UTF-8 for valid sequences and replacement char for lone 0xE9`() {
        val rawResponse =
            buildRawHttpResponse(
                "HTTP/1.1 200 OK\r\n".toByteArray(Charsets.US_ASCII),
                "X-Utf8: caf".toByteArray(Charsets.US_ASCII),
                byteArrayOf(0xC3.toByte(), 0xA9.toByte()),
                "\r\nX-Latin: caf".toByteArray(Charsets.US_ASCII),
                byteArrayOf(0xE9.toByte()),
                "\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray(Charsets.US_ASCII),
            )
        serveRawOnce(rawResponse) { url ->
            transport.execute(Request.builder().method(Method.GET).url(url).build(), Call.NONE).use { response ->
                assertEquals("café", response.headers.get("X-Utf8"))
                assertEquals("caf\uFFFD", response.headers.get("X-Latin"))
                assertEquals("ok", response.body.string())
            }
        }
    }

    @Test
    fun `raw socket obs-fold headers unfold without adding space after colon and Content-Type charset applies`() {
        val isoBody = "caf".toByteArray(Charsets.US_ASCII) + byteArrayOf(0xE9.toByte())
        val rawHeaders =
            "HTTP/1.1 200 OK\r\n" +
                " X-Orphan: ignored\r\n" +
                "X-Simple: a\r\n b\r\n" +
                "X-Safe: a\r\n X-Injected: evil\r\n" +
                "X-Tab: alpha\r\n\tbeta: gamma\r\n" +
                "X-Url: one\r\n  http://h/x: two\r\n" +
                "Location:\r\n https://h/x\r\n" +
                "Content-Type: text/plain;\r\n charset=ISO-8859-1\r\n" +
                "Content-Length: ${isoBody.size}\r\n" +
                "Connection: close\r\n\r\n"
        val rawResponse = buildRawHttpResponse(rawHeaders.toByteArray(Charsets.US_ASCII), isoBody)
        serveRawOnce(rawResponse) { url ->
            transport.execute(Request.builder().method(Method.GET).url(url).build(), Call.NONE).use { response ->
                assertNull(response.headers.get(" X-Orphan"), "orphan leading fold must be dropped")
                assertNull(response.headers.get("X-Orphan"), "orphan leading fold must not appear trimmed")
                assertEquals("a b", response.headers.get("X-Simple"))
                assertEquals("a X-Injected:evil", response.headers.get("X-Safe"))
                assertNull(response.headers.get("X-Injected"), "folded line must not inject a separate header")
                assertEquals("alpha beta:gamma", response.headers.get("X-Tab"))
                assertEquals("one http://h/x: two", response.headers.get("X-Url"))
                assertEquals("https://h/x", response.headers.get("Location"))
                assertEquals(Charsets.ISO_8859_1, response.body.mediaType()?.charset)
                assertEquals("café", response.body.string())
            }
        }
    }

    @Test
    fun `http2 over TLS does not expose colon status pseudo-header`() {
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
            tlsServer.enqueue(MockResponse.Builder().code(200).addHeader("X-Test", "h2").body("ok").build())

            OkHttpTransport.builder()
                .buildWith(
                    OkHttpClient.Builder()
                        .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager),
                )
                .use { tlsTransport ->
                    val req = Request.builder().method(Method.GET).url(tlsServer.url("/h2").toUrl()).build()
                    tlsTransport.execute(req, Call.NONE).use { response ->
                        assertEquals(Protocol.HTTP_2, response.protocol)
                        assertNull(response.headers.get(":status"))
                        assertTrue(response.headers.names().none { it.startsWith(':') })
                        assertEquals("h2", response.headers.get("X-Test"))
                        assertEquals("ok", response.body.string())
                    }
                }
        }
    }

    @Test
    fun `streamed body write failure wraps IOException with mayHaveReachedServer true and honours final cause`() {
        val retry =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder()
                .maxRetries(2)
                .baseDelay(Duration.ofMillis(1))
                .build()
        val pipeline = HttpPipeline.builder(transport).install(retry).build()

        // 1. Over-length body (150,000 written for 100 KiB declared) -> non-retryable, sent once.
        val overrunAttempts = AtomicInteger()
        val overrunBody =
            object : RequestBody() {
                override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                override fun contentLength(): Long = 100L * 1024L

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                    overrunAttempts.incrementAndGet()
                    sink.write(ByteArray(150_000))
                    sink.flush()
                }
            }
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val overrunReq =
            Request.builder().method(Method.POST).url(server.url("/overrun").toUrl()).body(overrunBody).build()
        val overrunEx =
            assertFailsWith<org.dexpace.sdk.core.errors.TransportException> {
                pipeline.send(overrunReq).close()
            }
        assertFalse(overrunEx.isRetryable, "over-length write must not be retryable")
        assertTrue(overrunEx.mayHaveReachedServer)
        assertEquals(1, overrunAttempts.get(), "over-length write must be sent once")

        // 2. IOException over a final NetworkException -> non-retryable, sent once.
        val finalAttempts = AtomicInteger()
        val finalCauseBody =
            object : RequestBody() {
                override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                override fun contentLength(): Long = 128L * 1024L

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                    finalAttempts.incrementAndGet()
                    sink.write(ByteArray(100_000))
                    sink.flush()
                    throw IOException(
                        "outer",
                        NetworkException("final", isRetryable = false, mayHaveReachedServer = false),
                    )
                }
            }
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val finalReq =
            Request.builder().method(Method.POST).url(server.url("/final").toUrl()).body(finalCauseBody).build()
        val finalEx =
            assertFailsWith<org.dexpace.sdk.core.errors.TransportException> {
                pipeline.send(finalReq).close()
            }
        assertFalse(finalEx.isRetryable, "IOException over final NetworkException must not be retryable")
        assertTrue(finalEx.mayHaveReachedServer)
        assertEquals(1, finalAttempts.get(), "final cause failure must be sent once")

        // 3. ConnectException thrown after 100,000 bytes -> mayHaveReachedServer = true.
        val noRetry =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder().maxRetries(0).build()
        val noRetryPipeline = HttpPipeline.builder(transport).install(noRetry).build()
        val connectAfterWriteBody =
            object : RequestBody() {
                override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                override fun contentLength(): Long = 128L * 1024L

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                    sink.write(ByteArray(100_000))
                    sink.flush()
                    throw java.net.ConnectException("nested connect refused")
                }
            }
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val connectReq =
            Request.builder()
                .method(Method.POST)
                .url(server.url("/connect-after-write").toUrl())
                .body(connectAfterWriteBody)
                .build()
        val connectEx =
            assertFailsWith<org.dexpace.sdk.core.errors.TransportException> {
                noRetryPipeline.send(connectReq).close()
            }
        assertTrue(connectEx.mayHaveReachedServer, "failure after writing 100,000 bytes may have reached server")

        // 4. IllegalStateException propagates unchanged after 1 attempt.
        val boom = IllegalStateException("serializer bug")
        val bugAttempts = AtomicInteger()
        val bugBody =
            object : RequestBody() {
                override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                override fun contentLength(): Long = 70_000L

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                    bugAttempts.incrementAndGet()
                    sink.write(ByteArray(1024))
                    sink.flush()
                    throw boom
                }
            }
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val bugReq =
            Request.builder().method(Method.POST).url(server.url("/bug").toUrl()).body(bugBody).build()
        val thrown =
            assertFailsWith<IllegalStateException> {
                pipeline.send(bugReq).close()
            }
        assertSame(boom, thrown)
        assertEquals(1, bugAttempts.get(), "non-IO body bug must not be retried")
    }

    private fun gzipBytes(raw: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        java.util.zip.GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    private fun buildRawHttpResponse(vararg chunks: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (chunk in chunks) {
            out.write(chunk)
        }
        return out.toByteArray()
    }

    private fun readHttpHeaders(input: java.io.InputStream) {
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
    }

    private fun serveRawSequence(
        vararg rawResponses: ByteArray,
        block: (port: Int, requestsServed: AtomicInteger) -> Unit,
    ) {
        val served = AtomicInteger(0)
        ServerSocket(0, 4, java.net.InetAddress.getLoopbackAddress()).use { listener ->
            val serverThread =
                Thread {
                    try {
                        for (rawResponse in rawResponses) {
                            listener.accept().use { socket ->
                                readHttpHeaders(socket.getInputStream())
                                served.incrementAndGet()
                                socket.getOutputStream().apply {
                                    write(rawResponse)
                                    flush()
                                }
                            }
                        }
                    } catch (_: IOException) {
                        // Server closed during teardown.
                    }
                }
            serverThread.isDaemon = true
            serverThread.start()
            try {
                block(listener.localPort, served)
            } finally {
                listener.close()
                serverThread.join(TimeUnit.SECONDS.toMillis(5))
            }
        }
    }

    private fun serveRawOnce(
        rawResponse: ByteArray,
        block: (URL) -> Unit,
    ) {
        serveRawSequence(rawResponse) { port, _ ->
            block(URL("http://127.0.0.1:$port/raw"))
        }
    }

    @Test
    fun `503 with UTF-8, lone 0xE9, or control-byte Retry-After preserves TRANSPORT-14`() {
        val utf8Raw =
            buildRawHttpResponse(
                "HTTP/1.1 503 Service Unavailable\r\nRetry-After: caf".toByteArray(Charsets.US_ASCII),
                byteArrayOf(0xC3.toByte(), 0xA9.toByte()),
                "\r\nContent-Length: 4\r\nConnection: close\r\n\r\nbusy".toByteArray(Charsets.US_ASCII),
            )
        serveRawOnce(utf8Raw) { url ->
            transport.execute(Request.builder().method(Method.GET).url(url).build(), Call.NONE).use { resp ->
                assertEquals(503, resp.status.code)
                assertEquals("café", resp.headers.get("Retry-After"))
            }
        }

        val loneE9Raw =
            buildRawHttpResponse(
                "HTTP/1.1 503 Service Unavailable\r\nRetry-After: caf".toByteArray(Charsets.US_ASCII),
                byteArrayOf(0xE9.toByte()),
                "\r\nContent-Length: 4\r\nConnection: close\r\n\r\nbusy".toByteArray(Charsets.US_ASCII),
            )
        serveRawOnce(loneE9Raw) { url ->
            transport.execute(Request.builder().method(Method.GET).url(url).build(), Call.NONE).use { resp ->
                assertEquals(503, resp.status.code)
                assertEquals("caf\uFFFD", resp.headers.get("Retry-After"))
            }
        }

        val ctrlRaw =
            buildRawHttpResponse(
                "HTTP/1.1 503 Service Unavailable\r\nX-Good: ok\r\nRetry-After: 0".toByteArray(Charsets.US_ASCII),
                byteArrayOf(0x01),
                "\r\nContent-Length: 4\r\nConnection: close\r\n\r\nbusy".toByteArray(Charsets.US_ASCII),
            )
        serveRawOnce(ctrlRaw) { url ->
            transport.execute(Request.builder().method(Method.GET).url(url).build(), Call.NONE).use { resp ->
                assertEquals(503, resp.status.code)
                assertEquals("ok", resp.headers.get("X-Good"))
                assertNull(resp.headers.get("Retry-After"), "control-byte Retry-After must be dropped")
            }
        }
    }

    @Test
    fun `503 with obs-fold continuation after Retry-After preserves header order`() {
        val foldedHeaders =
            "HTTP/1.1 503 Service Unavailable\r\n" +
                "X-Foo: bar\r\n" +
                "Retry-After: 120\r\n" +
                " extra\r\n" +
                "Content-Length: 4\r\n" +
                "Connection: close\r\n\r\nbusy"
        serveRawOnce(foldedHeaders.toByteArray(Charsets.US_ASCII)) { url ->
            transport.execute(Request.builder().method(Method.GET).url(url).build(), Call.NONE).use { resp ->
                assertEquals(503, resp.status.code)
                assertEquals("bar", resp.headers.get("X-Foo"))
                assertEquals("120 extra", resp.headers.get("Retry-After"))
            }
        }
    }

    @Test
    fun `503 Retry-After mask preserves BYO gzip inflation`() {
        val plain = "compressed busy payload".repeat(8)
        val compressed = gzipBytes(plain.toByteArray(Charsets.UTF_8))
        val byoCalls = AtomicInteger(0)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (byoCalls.incrementAndGet() == 1) {
                        MockResponse.Builder()
                            .code(503)
                            .addHeader("Retry-After", "0")
                            .addHeader("Content-Encoding", "gzip")
                            .body(okio.Buffer().write(compressed))
                            .build()
                    } else {
                        MockResponse.Builder().code(200).body("unexpected-retry").build()
                    }
            }
        val byoClient = OkHttpClient()
        try {
            OkHttpTransport.create(byoClient).use { byoTransport ->
                byoTransport.execute(simpleGet("/byo-503-gzip"), Call.NONE).use { resp ->
                    assertEquals(503, resp.status.code)
                    assertEquals("0", resp.headers.get("Retry-After"))
                    assertNull(resp.headers.get("Content-Encoding"), "BridgeInterceptor gzip strip must survive")
                    assertEquals(plain, resp.body.string())
                }
            }
            assertEquals(1, byoCalls.get(), "BYO 503 + Retry-After: 0 must not resend")
        } finally {
            byoClient.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `503 Retry-After mask falls back cleanly when BYO proxyAuthenticator drops request tags`() {
        val proxy407 =
            (
                "HTTP/1.1 407 Proxy Authentication Required\r\n" +
                    "Proxy-Authenticate: Basic realm=\"test\"\r\n" +
                    "Content-Length: 0\r\n" +
                    "Connection: close\r\n\r\n"
            ).toByteArray(Charsets.US_ASCII)
        val proxy503 =
            buildRawHttpResponse(
                "HTTP/1.1 503 Service Unavailable\r\nRetry-After: caf".toByteArray(Charsets.US_ASCII),
                byteArrayOf(0xC3.toByte(), 0xA9.toByte()),
                "\r\nRetry-After: 0\r\nContent-Length: 4\r\nConnection: close\r\n\r\nbusy"
                    .toByteArray(Charsets.US_ASCII),
            )
        val unexpected200 =
            (
                "HTTP/1.1 200 OK\r\n" +
                    "Content-Length: 16\r\n" +
                    "Connection: close\r\n\r\nunexpected-retry"
            ).toByteArray(Charsets.US_ASCII)
        val proxyAuthCalls = AtomicInteger(0)
        val tagDroppingProxyAuth =
            okhttp3.Authenticator { _, response ->
                if (response.request.header("Proxy-Authorization") != null) {
                    null
                } else {
                    proxyAuthCalls.incrementAndGet()
                    // Rebuild without copying tags, dropping RetryAfterMask's OriginalHeadersHolder.
                    okhttp3.Request.Builder()
                        .url(response.request.url)
                        .header("Proxy-Authorization", "Basic dXNlcjpwYXNz")
                        .get()
                        .build()
                }
            }
        serveRawSequence(proxy407, proxy503, unexpected200) { proxyPort, requestsServed ->
            val proxy = java.net.Proxy(java.net.Proxy.Type.HTTP, java.net.InetSocketAddress("127.0.0.1", proxyPort))
            val byoClient = OkHttpClient.Builder().proxy(proxy).proxyAuthenticator(tagDroppingProxyAuth).build()
            try {
                OkHttpTransport.create(byoClient).use { okTransport ->
                    val req =
                        Request.builder()
                            .method(Method.GET)
                            .url(URL("http://proxy-target.invalid/tag-drop-503"))
                            .build()
                    okTransport.execute(req, Call.NONE).use { resp ->
                        assertEquals(503, resp.status.code)
                        assertEquals(listOf("café", "0"), resp.headers.values("Retry-After"))
                        assertTrue(
                            resp.headers.names().none { it.startsWith("X-Dexpace-Mask-", ignoreCase = true) },
                            "fallback mask header must be stripped before returning to caller",
                        )
                        assertEquals("busy", resp.body.string())
                    }
                }
            } finally {
                byoClient.dispatcher.executorService.shutdown()
                byoClient.connectionPool.evictAll()
            }
            assertEquals(1, proxyAuthCalls.get(), "proxyAuthenticator must run once on 407")
            assertEquals(2, requestsServed.get(), "tag-dropped fallback must suppress 503 resend after 407 retry")
        }
    }

    @Test
    fun `non-timeout InterruptedIOException from streamed body preserves identity on interrupted thread`() {
        val iio = java.io.InterruptedIOException("body interrupted")
        val body =
            object : RequestBody() {
                override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                override fun contentLength(): Long = 1024L

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                    Thread.currentThread().interrupt()
                    throw iio
                }
            }
        server.enqueue(MockResponse.Builder().code(200).body("never").build())
        val req = Request.builder().method(Method.POST).url(server.url("/body-iio").toUrl()).body(body).build()
        try {
            val thrown = assertFailsWith<java.io.InterruptedIOException> { transport.execute(req, Call.NONE).close() }
            assertSame(
                iio,
                thrown,
                "non-timeout InterruptedIOException must pass through without NetworkException wrap",
            )
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must stay set")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `http2 over TLS failed unknown-length body that closes its sink never dispatches`() {
        val cert =
            okhttp3.tls.HeldCertificate.Builder()
                .addSubjectAlternativeName("localhost")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val serverCerts = okhttp3.tls.HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = okhttp3.tls.HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        val dispatches = AtomicInteger(0)
        MockWebServer().use { tlsServer ->
            tlsServer.useHttps(serverCerts.sslSocketFactory())
            tlsServer.protocols = listOf(okhttp3.Protocol.HTTP_2, okhttp3.Protocol.HTTP_1_1)
            tlsServer.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        dispatches.incrementAndGet()
                        return MockResponse.Builder().code(200).body("must-not-succeed").build()
                    }
                }
            tlsServer.start()
            OkHttpTransport.builder()
                .buildWith(
                    OkHttpClient.Builder()
                        .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager),
                )
                .use { h2Transport ->
                    val closeThenFail =
                        object : RequestBody() {
                            override fun mediaType() = CommonMediaTypes.APPLICATION_OCTET_STREAM

                            override fun contentLength(): Long = -1L

                            override fun isReplayable(): Boolean = false

                            override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                                sink.write(ByteArray(8 * 1024))
                                sink.close()
                                Thread.sleep(200L)
                                throw IOException("failed after closing sink on H2")
                            }
                        }
                    val req =
                        Request.builder()
                            .method(Method.POST)
                            .url(tlsServer.url("/h2-t17-fail").toUrl())
                            .body(closeThenFail)
                            .build()
                    assertFailsWith<NetworkException> { h2Transport.execute(req, Call.NONE).close() }
                    assertEquals(0, dispatches.get(), "H2 server must never dispatch a truncated failed body")
                }
        }
    }
}
