/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockResponseBody
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okio.BufferedSink
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.errors.CallTimeoutException
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.FileRequestBody
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import org.dexpace.sdk.core.http.sse.SseStream
import org.dexpace.sdk.core.http.sse.sseStream
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.unwrapWireCause
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.channels.ClosedByInterruptException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.LockSupport
import org.dexpace.sdk.core.io.Buffer as SdkBuffer
import org.dexpace.sdk.core.io.BufferedSink as SdkBufferedSink

/**
 * Conformance contract for [HttpTransport] implementations (SD-34, §10.3).
 *
 * Subclasses supply a managed transport ([managedTransport]), a BYO-client transport
 * ([unmanagedClientTransport]), and transport-specific expectations such as [expectedRequestsOnDroppedConnection].
 * Each test runs against a fresh [MockWebServer] (started before and closed after every case). Some
 * cases run `execute` alone even over a transport that implements `executeAsync`, so passing them
 * says nothing of that member (#615). Each case's timeout runs it on a separate thread, so a
 * transport that ignores interrupts fails that case instead of hanging the suite.
 */
@Suppress("LargeClass", "MagicNumber")
public abstract class HttpTransportContract {
    /** Per-test [MockWebServer] started before and closed after every case. */
    protected val server: MockWebServer = MockWebServer()

    /**
     * Builds an SDK-managed [HttpTransport]. A `null` [readTimeout] leaves the builder's default
     * read timeout in force; a non-null value sets it (`Duration.ZERO` meaning no read timeout).
     */
    protected abstract fun managedTransport(readTimeout: Duration? = null): HttpTransport

    /** Builds an [HttpTransport] over a caller-supplied default native client. */
    protected abstract fun unmanagedClientTransport(): HttpTransport

    /** Builds an SDK-managed [HttpTransport] configured with [proxy]. */
    protected abstract fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport

    /**
     * Expected number of times the server receives a request of [method] when a pooled connection
     * closes after reading the request and before writing any response byte.
     */
    protected abstract fun expectedRequestsOnDroppedConnection(method: Method): Int

    /**
     * Whether this transport implements a non-blocking [HttpTransport.executeAsync]. It must then return a
     * stage, not `null`, for every request of a case that exercises that member.
     */
    protected open val isNonBlockingTransport: Boolean = false

    /**
     * Whether this transport rejects URLs that `java.net.URI` rejects or reads with no host
     * (true for the JDK transport, false for OkHttp).
     */
    protected open val rejectsNonUriUrls: Boolean = false

    /**
     * Whether cancelling an in-flight call while awaiting headers aborts the native exchange
     * before headers arrive (true for OkHttp on any JDK and for the JDK transport on JDK 16+).
     */
    protected open val supportsNativeAbortBeforeHeaders: Boolean = true

    /**
     * Subset of the TRANSPORT-38 probe URLs that this transport's [HttpTransport.canSend] must
     * reject (`false`) and its `execute` must refuse with [IllegalArgumentException]. The kit checks
     * URLs with no authority itself, as every transport refuses those.
     */
    protected abstract fun expectedRejectedProbeUrls(port: Int): Set<String>

    /** Starts [server] before each contract test case. */
    @BeforeEach
    public fun startContractServer() {
        server.start()
    }

    /** Stops [server] after each contract test case. */
    @AfterEach
    public fun stopContractServer() {
        server.close()
    }

    /**
     * Headers held 10 s under a 500 ms call timeout end in [DeadlineExceededException] well before
     * 10 s (TRANSPORT-31, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun headersHeldPastTheCallTimeoutEndInDeadlineExceeded() {
        val release = CountDownLatch(1)
        try {
            server.dispatcher = holdHeadersDispatcher(release, holdSeconds = 10L)
            managedTransport().use { transport ->
                for (view in transportViews(transport)) {
                    val pipeline = HttpPipeline.builder(view).build()
                    val opts = RequestOptions.builder().timeout(Duration.ofMillis(500)).build()
                    val startNanos = System.nanoTime()
                    val failure = expectFailure { pipeline.sendThrough(view, getRequest("/held"), opts).close() }
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                    assertInstanceOf(
                        CallTimeoutException::class.java,
                        failure,
                        "expected CallTimeoutException, got $failure",
                    )
                    assertInstanceOf(
                        DeadlineExceededException::class.java,
                        failure.cause,
                        "expected DeadlineExceededException cause, got ${failure.cause}",
                    )
                    assertTrue(
                        elapsedMs in 500L until 10_000L,
                        "expected elapsed in [500, 10000) ms, got $elapsedMs ms",
                    )
                }
            }
        } finally {
            release.countDown()
        }
    }

    /**
     * Call timeout ends at headers and does not cut a slow body trickle that arrives within the
     * transport's read timeout (TRANSPORT-31, SD-30, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun callTimeoutEndsAtHeadersAndDoesNotCutBodyRead() {
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                server.enqueue(
                    MockResponse.Builder()
                        .code(200)
                        .body(tricklingBody(byteCount = 6, delayMillis = 600L))
                        .build(),
                )
                val pipeline = HttpPipeline.builder(view).build()
                val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
                val text =
                    pipeline.sendThrough(view, getRequest("/trickle"), opts).use { response ->
                        assertEquals(200, response.status.code)
                        response.body?.string()
                    }
                assertEquals("abcdef", text, "body trickle after headers must read fully")
            }
        }
    }

    /**
     * An attempt timeout expiring while call time remains surfaces as retryable [NetworkException],
     * not [DeadlineExceededException], leaving the interrupt flag clear (TRANSPORT-4, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun attemptTimeoutWithCallTimeLeftSurfacesAsRetryableNetworkException() {
        val release = CountDownLatch(1)
        try {
            server.dispatcher = holdHeadersDispatcher(release, holdSeconds = 10L)
            managedTransport().use { transport ->
                for (view in transportViews(transport)) {
                    val pipeline = HttpPipeline.builder(view).build()
                    val opts =
                        RequestOptions.builder()
                            .attemptTimeout(Duration.ofMillis(300))
                            .timeout(Duration.ofSeconds(30))
                            .build()
                    val failure =
                        expectFailure { pipeline.sendThrough(view, getRequest("/attempt-timeout"), opts).close() }
                    assertInstanceOf(
                        TransportException::class.java,
                        failure,
                        "attempt timeout with call time left must surface as TransportException, got $failure",
                    )
                    val wire = unwrapWireCause<NetworkException>(failure)
                    assertFalse(
                        failure is CallTimeoutException,
                        "attempt timeout must not surface as CallTimeoutException",
                    )
                    assertTrue(wire.isRetryable, "attempt timeout must be retryable")
                    assertFalse(Thread.currentThread().isInterrupted, "timeout must not set interrupt flag")
                }
            }
        } finally {
            release.countDown()
        }
    }

    /**
     * A call whose deadline has already passed (or that is already cancelled) when entering the
     * transport fails before sending any bytes, through both `execute` and `executeAsync`
     * (CALL-5, TRANSPORT-32, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun expiredDeadlineBeforeSendFailsWithoutHittingServer() {
        repeat(3) { server.enqueue(MockResponse.Builder().code(200).body("must-not-send").build()) }
        managedTransport().use { transport ->
            val clock = StepAfterCallCreationClock(advanceBy = Duration.ofSeconds(5))
            val advancingView =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        clock.advanceNow()
                        return transport.execute(request, call)
                    }

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response>? {
                        if (!isNonBlockingTransport) {
                            return null
                        }
                        clock.advanceNow()
                        return transport.executeAsync(request, call)
                    }

                    override fun isNonBlocking(): Boolean = transport.isNonBlocking()

                    override fun canSend(url: URL): Boolean = transport.canSend(url)
                }
            val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
            clock.reset()
            val syncPipeline = HttpPipeline.builder(syncOnlyView(advancingView)).clock(clock).build()
            val syncFailure = expectFailure { syncPipeline.send(getRequest("/expired-sync"), opts).close() }
            assertInstanceOf(
                CallTimeoutException::class.java,
                syncFailure,
                "expired sync deadline must throw CallTimeoutException, got $syncFailure",
            )
            assertInstanceOf(
                DeadlineExceededException::class.java,
                syncFailure.cause,
                "expired sync deadline cause must be DeadlineExceededException, got ${syncFailure.cause}",
            )
            if (isNonBlockingTransport) {
                verifyAsyncPreSendChecks(transport, advancingView, clock, opts)
            }
            assertEquals(0, server.requestCount, "expired or cancelled call must never hit the wire")
        }
    }

    private fun verifyAsyncPreSendChecks(
        transport: HttpTransport,
        advancingView: HttpTransport,
        clock: StepAfterCallCreationClock,
        opts: RequestOptions,
    ) {
        val asyncPool = Executors.newSingleThreadExecutor()
        try {
            verifyExpiredAsyncDeadlineBeforeSend(advancingView, clock, opts, asyncPool)
            verifyCancelledAsyncCallBeforeSend(transport, asyncPool)
        } finally {
            asyncPool.shutdownNow()
        }
    }

    private fun verifyExpiredAsyncDeadlineBeforeSend(
        advancingView: HttpTransport,
        clock: StepAfterCallCreationClock,
        opts: RequestOptions,
        asyncPool: ExecutorService,
    ) {
        clock.reset()
        val expiredPipeline = HttpPipeline.builder(advancingView).clock(clock).executor(asyncPool).build()
        val expiredFuture = expiredPipeline.sendAsync(getRequest("/expired-async"), opts)
        val expiredFailure = catchFutureFailure(expiredFuture)
        assertInstanceOf(CallTimeoutException::class.java, expiredFailure)
        assertInstanceOf(DeadlineExceededException::class.java, expiredFailure.cause)
    }

    private fun verifyCancelledAsyncCallBeforeSend(
        transport: HttpTransport,
        asyncPool: ExecutorService,
    ) {
        val futureRef = AtomicReference<CompletableFuture<Response>>()
        val futureReady = CountDownLatch(1)
        val executeAsyncReturned = CountDownLatch(1)
        val cancellingView =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = transport.execute(request, call)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response>? {
                    futureReady.await(5, TimeUnit.SECONDS)
                    val callAborted = CountDownLatch(1)
                    call.onAbort { callAborted.countDown() }
                    futureRef.get()?.cancel(false)
                    assertTrue(callAborted.await(2, TimeUnit.SECONDS), "call must be aborted after cancel")
                    assertTrue(call.isCancelled, "call must be marked cancelled")
                    return try {
                        transport.executeAsync(request, call)
                    } finally {
                        executeAsyncReturned.countDown()
                    }
                }

                override fun isNonBlocking(): Boolean = transport.isNonBlocking()

                override fun canSend(url: URL): Boolean = transport.canSend(url)
            }
        val cancelPipeline = HttpPipeline.builder(cancellingView).executor(asyncPool).build()
        val cancelFuture = cancelPipeline.sendAsync(getRequest("/cancelled-async"))
        futureRef.set(cancelFuture)
        futureReady.countDown()
        assertTrue(executeAsyncReturned.await(5, TimeUnit.SECONDS), "executeAsync must run")
        assertNull(
            server.takeRequest(500, TimeUnit.MILLISECONDS),
            "cancelled call must not dispatch a request over the wire",
        )
    }

    /**
     * When `call.remainingTime()` is positive at `checkBeforeSend` and reaches zero just before the
     * watchdog/timeout is armed, the call still bounds headers and fails with
     * [DeadlineExceededException] well before the 10 s hold (SD-30, TRANSPORT-6, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun remainingZeroAtWatchdogArmingStillBoundsHeaders() {
        val release = CountDownLatch(1)
        try {
            server.dispatcher = holdHeadersDispatcher(release, holdSeconds = 10L)
            managedTransport().use { transport ->
                for (view in transportViews(transport)) {
                    val timeout = Duration.ofMillis(500)
                    val clock = ReachDeadlineAfterCheckBeforeSendClock(timeout)
                    val wrapped = onEnterTransport(view, clock::enterTransport)
                    val pipeline = HttpPipeline.builder(wrapped).clock(clock).build()
                    val opts = RequestOptions.builder().timeout(timeout).build()
                    val startNanos = System.nanoTime()
                    val failure = expectFailure { pipeline.sendThrough(view, getRequest("/zero-arm"), opts).close() }
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                    assertInstanceOf(
                        CallTimeoutException::class.java,
                        failure,
                        "expected CallTimeoutException, got $failure",
                    )
                    assertInstanceOf(
                        DeadlineExceededException::class.java,
                        failure.cause,
                        "expected DeadlineExceededException cause, got ${failure.cause}",
                    )
                    assertTrue(
                        elapsedMs < 5_000L,
                        "zero remainingTime() at arming must round up to >= 1ms and not wait 10s (took $elapsedMs ms)",
                    )
                }
            }
        } finally {
            release.countDown()
        }
    }

    /** Runs [onEnter] as a request enters the one member [view], from [transportViews], offers. */
    private fun onEnterTransport(
        view: HttpTransport,
        onEnter: () -> Unit,
    ): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                onEnter()
                return view.execute(request, call)
            }

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response>? {
                onEnter()
                return view.executeAsync(request, call)
            }

            override fun isNonBlocking(): Boolean = view.isNonBlocking()

            override fun canSend(url: URL): Boolean = view.canSend(url)
        }

    /**
     * Cancelling a call while awaiting headers aborts the exchange with [InterruptedIOException]
     * (never [NetworkException]) and releases the wire connection — both via `onAbort` from another
     * thread and via thread interruption (TRANSPORT-3, TRANSPORT-7, TRANSPORT-33, SD-33, §10.3).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun cancelWhileAwaitingHeadersAbortsAndReleasesWire() {
        managedTransport().use { transport ->
            // 1. Cancel execute(request, call) by onAbort from another thread.
            verifyCancelByOnAbort(syncOnlyView(transport), expectNativeAbort = supportsNativeAbortBeforeHeaders)
            // 1b. Cancel execute(request, call) purely via onAbort without interrupting the calling
            // thread (exercises JDK 21's CancellationException -> InterruptedIOException mapping).
            if (supportsNativeAbortBeforeHeaders) {
                verifyCancelExecuteByAbortHookWithoutInterrupt(transport)
            }
            // 2. Cancel executeAsync(request, call) by onAbort when supported.
            if (isNonBlockingTransport) {
                verifyCancelByOnAbort(transport, expectNativeAbort = supportsNativeAbortBeforeHeaders)
            }
            // 3. Cancel via calling thread interrupt while awaiting headers.
            verifyCancelByThreadInterrupt(transport)
        }
    }

    /**
     * An interrupt during a [FileRequestBody] upload surfaces as [InterruptedIOException] with the
     * interrupt flag preserved, never as retryable [NetworkException] (#297, TRANSPORT-32, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun interruptDuringFileRequestBodyUploadSurfacesAsInterruptedIOException() {
        val tempFile = Files.createTempFile("dexpace-upload-", ".bin")
        try {
            Files.write(tempFile, ByteArray(16 * 1024) { 0x41 })
            val fileBody = FileRequestBody(tempFile, MediaType.parse("application/octet-stream"))
            val interruptingBody =
                object : RequestBody() {
                    override fun contentLength(): Long = fileBody.contentLength()

                    override fun mediaType(): MediaType? = fileBody.mediaType()

                    override fun isReplayable(): Boolean = false

                    override fun writeTo(sink: SdkBufferedSink) {
                        Thread.currentThread().interrupt()
                        fileBody.writeTo(sink)
                    }
                }
            server.enqueue(MockResponse.Builder().code(200).body("unexpected").build())
            managedTransport().use { transport ->
                val pipeline = HttpPipeline.builder(syncOnlyView(transport)).build()
                val req =
                    Request.builder()
                        .method(Method.POST)
                        .url(server.url("/file-interrupt").toUrl())
                        .body(interruptingBody)
                        .build()
                try {
                    val failure = expectFailure { pipeline.send(req).close() }
                    assertInstanceOf(
                        CallCancelledException::class.java,
                        failure,
                        "interrupt during FileRequestBody upload must be CallCancelledException, got $failure",
                    )
                    assertInstanceOf(
                        InterruptedIOException::class.java,
                        failure.cause,
                        "interrupt during FileRequestBody upload cause must be InterruptedIOException, " +
                            "got ${failure.cause}",
                    )
                    assertFalse(
                        failure is TransportException,
                        "interrupt during FileRequestBody upload must not be TransportException",
                    )
                    assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must stay set")
                } finally {
                    Thread.interrupted()
                }
            }
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    /**
     * Calling `execute` on an already-interrupted thread with no pooled connection surfaces as
     * [InterruptedIOException] with the interrupt flag set (#564, SD-30, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun interruptedThreadBeforeExecuteSurfacesAsInterruptedIOException() {
        server.enqueue(MockResponse.Builder().code(200).body("ok").build())
        managedTransport().use { transport ->
            try {
                Thread.currentThread().interrupt()
                val failure = expectFailure { transport.execute(getRequest("/pre-interrupted"), Call.NONE).close() }
                assertInstanceOf(
                    InterruptedIOException::class.java,
                    failure,
                    "interrupted execute must throw InterruptedIOException, got $failure",
                )
                assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
            } finally {
                Thread.interrupted()
            }
        }
    }

    /**
     * Reading a response body on an interrupted thread surfaces as [InterruptedIOException] with
     * the interrupt flag set, with the idle read timeout on and off (`CLAUDE.md` "Conventions",
     * XCUT-1). The body is larger than a transport buffers with the headers, so the read reaches
     * the transport's own stream.
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun bodyReadOnInterruptedThreadSurfacesAsInterruptedIOException() {
        for (readTimeout in listOf(null, Duration.ZERO)) {
            server.enqueue(MockResponse.Builder().code(200).body("x".repeat(INTERRUPTED_READ_BODY_BYTES)).build())
            managedTransport(readTimeout).use { transport ->
                transport.execute(getRequest("/interrupted-read"), Call.NONE).use { response ->
                    val body =
                        requireNotNull(response.body) {
                            "readTimeout=$readTimeout: expected non-null response body"
                        }
                    try {
                        Thread.currentThread().interrupt()
                        val failure = expectFailure { body.source().readUtf8() }
                        assertInstanceOf(
                            InterruptedIOException::class.java,
                            failure,
                            "readTimeout=$readTimeout: an interrupted body read must throw " +
                                "InterruptedIOException, got $failure",
                        )
                        assertTrue(
                            Thread.currentThread().isInterrupted,
                            "readTimeout=$readTimeout: flag must remain set",
                        )
                    } finally {
                        Thread.interrupted()
                    }
                }
            }
        }
    }

    /**
     * [HttpTransport.canSend] returns `false` for exactly the URLs `execute` refuses with
     * [IllegalArgumentException] before sending anything (TRANSPORT-38, §10.3). Every transport
     * refuses `http`/`https` URLs with no authority (RFC 9110 section 4.2.1), fused
     * authority+non-slash paths (RFC 3986 §3.3), authority-embedded delimiters (`?`/`#`/`/`/`\`),
     * and invalid bracketed hosts.
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun canSendMatchesWhatExecuteRefuses() {
        val port = server.port
        val label64 = "a".repeat(64)
        val probeUrls =
            listOf(
                "ftp://example.invalid/",
                "http://my_host.invalid:$port/",
                "http://ex%61mple.invalid:$port/",
                "http://bücher.invalid:$port/",
                "http://[fe80::1%25lo]:$port/",
                "http://$label64.invalid:$port/",
                "http://localhost:65536/",
            )
        val expectedFalse = expectedRejectedProbeUrls(port)
        managedTransport().use { transport ->
            for (raw in probeUrls) {
                val url = URL(raw)
                val canSend = transport.canSend(url)
                val shouldReject = raw in expectedFalse
                assertEquals(!shouldReject, canSend, "canSend mismatch for $raw")
                val req = Request.builder().method(Method.GET).url(url).build()
                val failure = expectFailure { transport.execute(req, Call.NONE).close() }
                if (shouldReject) {
                    assertInstanceOf(
                        IllegalArgumentException::class.java,
                        failure,
                        "URL with canSend=false ($raw) must fail execute with IAE, got $failure",
                    )
                } else {
                    assertFalse(
                        failure is IllegalArgumentException,
                        "URL with canSend=true ($raw) must not fail with IAE, got $failure",
                    )
                }
            }
            // No authority, fused authority+path, authority-embedded delimiters, and invalid
            // bracketed hosts must all be refused by canSend and execute before touching the wire.
            val sentBefore = server.requestCount
            val alwaysRefused =
                noAuthorityUrls("localhost:$port/") +
                    malformedBoundaryUrls(host = "localhost", port = port, secret = "TOP_SECRET").map { it.second }
            for (url in alwaysRefused) {
                assertFalse(
                    transport.canSend(url),
                    "canSend must refuse malformed boundary URL ${describeWithAuthority(url)}",
                )
                val failure =
                    expectFailure {
                        val req = Request.builder().method(Method.GET).url(url).build()
                        transport.execute(req, Call.NONE).close()
                    }
                assertInstanceOf(
                    IllegalArgumentException::class.java,
                    failure,
                    "request construction or execute must refuse malformed boundary URL ${describeWithAuthority(url)}",
                )
            }
            assertEquals(sentBefore, server.requestCount, "a refused boundary URL must never reach the server")
        }
    }

    /**
     * A caller-supplied `Host` header naming another host is dropped so the wire `Host` always
     * matches the URL's authority (TRANSPORT-11, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun hostHeaderIsDroppedInFavourOfUrlAuthority() {
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                server.enqueue(MockResponse.Builder().code(200).body("ok").build())
                val req =
                    Request.builder()
                        .method(Method.GET)
                        .url(server.url("/host-check").toUrl())
                        .addHeader("Host", "evil.example")
                        .build()
                HttpPipeline.builder(view).build().sendThrough(view, req).close()
                val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                val hostHeader = requireNotNull(recorded.headers["Host"])
                assertFalse(
                    hostHeader.contains("evil.example", ignoreCase = true),
                    "Host header must not carry spoofed host, got $hostHeader",
                )
                assertTrue(
                    hostHeader.contains(server.port.toString()),
                    "Host header must match server authority, got $hostHeader",
                )
            }
        }
    }

    /**
     * `executeAsync` returns non-null only on non-blocking transports, matches `isNonBlocking()`,
     * and completes on a transport thread rather than the calling thread (TRANSPORT-34, SEAM-16,
     * §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun executeAsyncContractMatchesTransportCapability() {
        managedTransport().use { transport ->
            assertEquals(
                isNonBlockingTransport,
                transport.isNonBlocking(),
                "isNonBlocking() must match isNonBlockingTransport",
            )
            if (!isNonBlockingTransport) {
                assertNull(
                    transport.executeAsync(getRequest("/async-cap"), Call.NONE),
                    "blocking transport must return null from executeAsync",
                )
            } else {
                // The server answers only once the completion callback is attached: a stage that
                // completed first would run the callback on the calling thread whoever completed it.
                val release = CountDownLatch(1)
                server.dispatcher = holdHeadersDispatcher(release, holdSeconds = 10L)
                val callerThread = Thread.currentThread()
                val completionThread = AtomicReference<Thread?>()
                val stage =
                    requireNotNull(transport.executeAsync(getRequest("/async-cap"), Call.NONE)) {
                        "non-blocking transport must return non-null stage from executeAsync"
                    }
                val completed = stage.whenComplete { _, _ -> completionThread.set(Thread.currentThread()) }
                release.countDown()
                val response = completed.toCompletableFuture().get(5, TimeUnit.SECONDS)
                response.use { r ->
                    assertEquals(200, r.status.code)
                    assertEquals("late", r.body?.string())
                }
                assertNotNull(completionThread.get())
                assertTrue(
                    completionThread.get() !== callerThread,
                    "executeAsync stage must complete on a transport thread, not the calling thread",
                )
            }
        }
    }

    /**
     * Six concurrent calls to one host whose server answers only after all six have arrived all
     * complete without deadlocking on a per-host cap (#276, SD-30, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun sixConcurrentCallsToOneHostAllComplete() {
        val allSixArrived = CountDownLatch(6)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    allSixArrived.countDown()
                    allSixArrived.await(10, TimeUnit.SECONDS)
                    return MockResponse.Builder().code(200).body("ok").build()
                }
            }
        val pool = Executors.newFixedThreadPool(6)
        try {
            managedTransport().use { transport ->
                val futures =
                    List(6) { i ->
                        CompletableFuture.supplyAsync(
                            {
                                transport.execute(getRequest("/concurrent-$i"), Call.NONE).use { r ->
                                    r.status.code
                                }
                            },
                            pool,
                        )
                    }
                val statuses = futures.map { it.get(15, TimeUnit.SECONDS) }
                assertEquals(List(6) { 200 }, statuses)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Synchronous adaptation rejection (`ftp://example.invalid/`) throws on the calling thread from
     * `execute` and returns an already-failed stage from `executeAsync` without throwing
     * synchronously (TRANSPORT-21, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun synchronousAdaptationFailureFollowsSyncAndAsyncContracts() {
        val badReq = Request.builder().method(Method.GET).url(URL("ftp://example.invalid/")).build()
        managedTransport().use { transport ->
            val syncFailure = expectFailure { transport.execute(badReq, Call.NONE).close() }
            assertInstanceOf(
                IllegalArgumentException::class.java,
                syncFailure,
                "execute must throw synchronously on bad request, got $syncFailure",
            )
            if (isNonBlockingTransport) {
                val stage =
                    requireNotNull(transport.executeAsync(badReq, Call.NONE)) {
                        "executeAsync must return a failed stage, not null"
                    }
                val asyncFailure = catchFutureFailure(stage.toCompletableFuture())
                assertInstanceOf(
                    IllegalArgumentException::class.java,
                    asyncFailure,
                    "executeAsync stage must fail with IAE, got $asyncFailure",
                )
            }
        }
    }

    /**
     * Pins SD-29's classification priority table across ambiguous exception pairs (TRANSPORT-32).
     */
    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun classificationTableHonoursFlagsBeforeExceptionTypes() {
        // 1. SocketTimeoutException on an interrupted thread -> InterruptedIOException, flag kept.
        try {
            Thread.currentThread().interrupt()
            val classified = TransportFailures.classify(SocketTimeoutException("read timed out"), Call.NONE)
            assertInstanceOf(InterruptedIOException::class.java, classified)
            assertFalse(classified is SocketTimeoutException, "must wrap SocketTimeoutException on interrupted thread")
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must stay set")
        } finally {
            Thread.interrupted()
        }

        // 2. OkHttp-style InterruptedIOException("timeout") on non-interrupted thread -> retryable NetworkException.
        val timeoutIio = TransportFailures.classify(InterruptedIOException("timeout"), Call.NONE)
        assertInstanceOf(NetworkException::class.java, timeoutIio)
        assertTrue((timeoutIio as NetworkException).isRetryable)
        assertFalse(Thread.currentThread().isInterrupted)

        // 3. ClosedByInterruptException on interrupted thread -> InterruptedIOException, flag kept.
        try {
            Thread.currentThread().interrupt()
            val cbi = TransportFailures.classify(ClosedByInterruptException(), Call.NONE)
            assertInstanceOf(InterruptedIOException::class.java, cbi)
            assertFalse(cbi is NetworkException)
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }

        // 4. Plain IOException on clean thread -> retryable NetworkException.
        val net = TransportFailures.classify(IOException("reset"), Call.NONE)
        assertInstanceOf(NetworkException::class.java, net)
        assertTrue((net as NetworkException).isRetryable)

        // 5. Call aborted by its deadline (SD-27) -> DeadlineExceededException, not InterruptedIOException.
        verifyDeadlineAbortedCallClassification()
    }

    private fun verifyDeadlineAbortedCallClassification() {
        val enteredExecuteAsync = CountDownLatch(1)
        val abortedByDeadline = CountDownLatch(1)
        val classifiedAfterAbort = AtomicReference<IOException?>()
        val nowNanos = AtomicLong(0L)
        val clock =
            object : Clock {
                override fun now(): Instant = Instant.EPOCH.plusNanos(nowNanos.get())

                override fun nanoTime(): Long = nowNanos.get()

                override fun sleep(duration: Duration) {
                    nowNanos.addAndGet(duration.toNanos())
                }
            }
        val sched = Executors.newSingleThreadScheduledExecutor()
        try {
            val stub = deadlineAbortCapturingStub(enteredExecuteAsync, abortedByDeadline, classifiedAfterAbort)
            val pipeline = HttpPipeline.builder(stub).clock(clock).executor(sched).scheduler(sched).build()
            val opts = RequestOptions.builder().timeout(Duration.ofMillis(50)).build()
            val future = pipeline.sendAsync(getRequest("/deadline-abort-classify"), opts)
            assertTrue(enteredExecuteAsync.await(10, TimeUnit.SECONDS), "stub.executeAsync must run")
            nowNanos.set(Duration.ofSeconds(1).toNanos())
            val futureFailure = catchFutureFailure(future)
            assertTrue(
                abortedByDeadline.await(10, TimeUnit.SECONDS),
                "deadline timer must abort call (future failed with: $futureFailure)",
            )
            val result = classifiedAfterAbort.get()
            assertInstanceOf(
                DeadlineExceededException::class.java,
                result,
                "call aborted by its deadline must classify as DeadlineExceededException, got $result",
            )
            assertFalse(result is InterruptedIOException)
        } finally {
            sched.shutdownNow()
        }
    }

    private fun deadlineAbortCapturingStub(
        enteredExecuteAsync: CountDownLatch,
        abortedByDeadline: CountDownLatch,
        classifiedAfterAbort: AtomicReference<IOException?>,
    ): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response = throw UnsupportedOperationException()

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response> {
                val pending = CompletableFuture<Response>()
                call.onAbort {
                    classifiedAfterAbort.set(
                        TransportFailures.classify(IOException("aborted by deadline"), call),
                    )
                    abortedByDeadline.countDown()
                    pending.completeExceptionally(IOException("aborted"))
                }
                enteredExecuteAsync.countDown()
                return pending
            }
        }

    /**
     * Body-less POST, PUT, and PATCH each send an empty body with `Content-Length: 0`
     * (TRANSPORT-26, SD-105, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun bodylessPostPutPatchSendEmptyBodyWithZeroContentLength() {
        managedTransport().use { transport ->
            for (method in listOf(Method.POST, Method.PUT, Method.PATCH)) {
                server.enqueue(MockResponse.Builder().code(200).body("ok").build())
                val req =
                    Request.builder()
                        .method(method)
                        .url(server.url("/empty-${method.name.lowercase()}").toUrl())
                        .build()
                transport.execute(req, Call.NONE).close()
                val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                assertEquals(method.name, recorded.method)
                assertEquals(0L, recorded.bodySize, "$method must send an empty body")
                assertEquals("0", recorded.headers["Content-Length"], "$method must send Content-Length: 0")
            }
        }
    }

    /**
     * An explicit `Content-Type` header wins over the request body's media type (TRANSPORT-10,
     * SD-105, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun explicitContentTypeWinsOverBodyMediaType() {
        managedTransport().use { transport ->
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            val req =
                Request.builder()
                    .method(Method.POST)
                    .url(server.url("/ct").toUrl())
                    .addHeader("Content-Type", "application/vnd.dexpace+json")
                    .body(RequestBody.create("{\"a\":1}", MediaType.parse("application/json")))
                    .build()
            transport.execute(req, Call.NONE).close()
            val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            val wireCt = requireNotNull(recorded.headers["Content-Type"])
            assertTrue(
                wireCt.startsWith("application/vnd.dexpace+json"),
                "explicit Content-Type must win over body media type, got $wireCt",
            )
        }
    }

    /**
     * A 302 response from the server is returned as-is by both the managed and BYO transports
     * without following redirects natively (TRANSPORT-1, TRANSPORT-35, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun transportDoesNotFollowRedirects() {
        for (factory in listOf({ managedTransport() }, { unmanagedClientTransport() })) {
            val before = server.requestCount
            server.enqueue(
                MockResponse.Builder()
                    .code(302)
                    .addHeader("Location", server.url("/redirected").toString())
                    .body("moved")
                    .build(),
            )
            factory().use { transport ->
                transport.execute(getRequest("/start"), Call.NONE).use { response ->
                    assertEquals(302, response.status.code)
                    assertEquals("moved", response.body?.string())
                }
            }
            assertEquals(before + 1, server.requestCount, "transport must not follow redirects natively")
        }
    }

    /**
     * A default pipeline (with Redirect installed) resolves relative `Location` values per
     * RFC 3986 across every reference transport: query-only keeps the base path, and dot segments
     * including `..` above the root are normalized on the wire (REDIR-14, SD-59, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun defaultPipelineResolvesRelativeRedirectLocationsPerRfc3986() {
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "?page=2").build())
                server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "/v1/../v2").build())
                server.enqueue(MockResponse.Builder().code(302).addHeader("Location", "../../x").build())
                server.enqueue(MockResponse.Builder().code(200).body("reached").build())

                val pipeline = HttpPipeline.builder(view).build()
                pipeline.sendThrough(view, getRequest("/v1/items?page=1")).use { response ->
                    assertEquals(200, response.status.code)
                    assertEquals("reached", response.body?.string())
                }

                val targets = List(4) { requireNotNull(server.takeRequest(5, TimeUnit.SECONDS)).target }
                assertEquals(
                    listOf("/v1/items?page=1", "/v1/items?page=2", "/v2", "/x"),
                    targets,
                    "wire request targets must reflect RFC 3986 resolution and dot-segment removal",
                )
            }
        }
    }

    /**
     * When a pooled connection closes after reading a request and before writing any response
     * byte, the server sees [expectedRequestsOnDroppedConnection] requests for each method on managed
     * and BYO transports alike (TRANSPORT-2, TRANSPORT-35, SD-31, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun pooledConnectionDroppedBeforeResponseByteMatchesDeliveries() {
        for (factory in listOf({ managedTransport() }, { unmanagedClientTransport() })) {
            for (method in listOf(Method.GET, Method.POST)) {
                val expected = expectedRequestsOnDroppedConnection(method)
                factory().use { transport ->
                    // Warm the keep-alive connection pool with one clean exchange.
                    server.enqueue(MockResponse.Builder().code(200).body("warm").build())
                    transport.execute(getRequest("/warm-$method"), Call.NONE).use { warm ->
                        assertEquals(200, warm.status.code)
                        warm.body?.string()
                    }
                    val before = server.requestCount
                    server.enqueue(
                        MockResponse.Builder()
                            .onResponseStart(SocketEffect.CloseSocket())
                            .build(),
                    )
                    if (expected > 1) {
                        server.enqueue(MockResponse.Builder().code(200).body("resent").build())
                    }
                    val req =
                        Request.builder()
                            .method(method)
                            .url(server.url("/drop-$method").toUrl())
                            .apply {
                                if (method == Method.POST) {
                                    body(RequestBody.create("payload", MediaType.parse("text/plain")))
                                }
                            }
                            .build()
                    if (expected == 1) {
                        val failure = expectFailure { transport.execute(req, Call.NONE).close() }
                        assertInstanceOf(
                            NetworkException::class.java,
                            failure,
                            "dropped pooled connection for $method must fail with NetworkException, got $failure",
                        )
                        assertTrue((failure as NetworkException).isRetryable)
                    } else {
                        transport.execute(req, Call.NONE).use { resp ->
                            assertEquals(200, resp.status.code)
                        }
                    }
                    assertEquals(
                        expected,
                        server.requestCount - before,
                        "unexpected delivery count for $method on dropped pooled connection",
                    )
                }
            }
        }
    }

    /**
     * Once a response has been delivered from `sendAsync`, externally completing the future with
     * `obtrudeException` must not abort the response or fail subsequent body reads (ASYNC-20, §10.6).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun obtrudeExceptionAfterDeliveryDoesNotAbortBodyRead() {
        val releaseBody = CountDownLatch(1)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .body(gatedBody("delivered-body", releaseBody))
                .build(),
        )
        val exec = Executors.newSingleThreadExecutor()
        try {
            managedTransport().use { transport ->
                val pipeline = HttpPipeline.builder(transport).executor(exec).build()
                val future = pipeline.sendAsync(getRequest("/obtrude"))
                val response = future.get(5, TimeUnit.SECONDS)
                try {
                    future.obtrudeException(RuntimeException("late external failure"))
                    releaseBody.countDown()
                    assertEquals(
                        "delivered-body",
                        response.body?.string(),
                        "obtrudeException after delivery must not abort body reads",
                    )
                } finally {
                    releaseBody.countDown()
                    response.close()
                }
            }
        } finally {
            releaseBody.countDown()
            exec.shutdownNow()
        }
    }

    /**
     * `ProxyOptions.toProxySelector()` non-proxy-host bypass reaches the transport: requests to a
     * bypassed host reach the test server directly while requests to another host route through
     * the proxy server (SD-105, #392, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun proxyOptionsNonProxyHostBypassReachesTransport() {
        MockWebServer().use { proxyServer ->
            proxyServer.start()
            server.enqueue(MockResponse.Builder().code(200).body("direct").build())
            proxyServer.enqueue(MockResponse.Builder().code(200).body("proxied").build())
            val proxyOptions =
                ProxyOptions.builder()
                    .type(ProxyOptions.Type.HTTP)
                    .address(InetSocketAddress(proxyServer.hostName, proxyServer.port))
                    .nonProxyHosts(listOf(server.hostName))
                    .build()
            managedTransportWithProxy(proxyOptions).use { transport ->
                transport.execute(getRequest("/bypass"), Call.NONE).use { directResp ->
                    assertEquals(200, directResp.status.code)
                    assertEquals("direct", directResp.body?.string())
                }
                assertEquals(1, server.requestCount, "bypassed host must hit origin directly")
                assertEquals(0, proxyServer.requestCount, "bypassed host must not hit proxy")

                val proxiedReq =
                    Request.builder()
                        .method(Method.GET)
                        .url(URL("http://unresolvable.example/via-proxy"))
                        .build()
                transport.execute(proxiedReq, Call.NONE).use { proxiedResp ->
                    assertEquals(200, proxiedResp.status.code)
                    assertEquals("proxied", proxiedResp.body?.string())
                }
                assertEquals(1, proxyServer.requestCount, "non-bypassed host must route through proxy")
            }
        }
    }

    /**
     * URLs `java.net.URL` accepts but `java.net.URI` rejects or reads with no host (`?q=a b`,
     * two-`@`, no-authority `http:/u:planted@...` / `http:///` / empty-authority `//`, fused
     * authority+non-slash paths, authority-embedded delimiters `?`/`#`/`/`/`\`, and invalid
     * bracketed hosts) never leak `"planted"` in any exception message or cause chain. Every
     * transport refuses the boundary-malformed URLs with [IllegalArgumentException] (and no native
     * cause) before sending anything; the JDK transport refuses the non-URI URLs as well
     * (SD-29, #560, M16, TRANSPORT-38, XCUT-19, §10.3).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun urlFailureMessagesNeverQuoteUnredactedSecrets() {
        val port = server.port
        val host = server.hostName
        val alwaysRefused =
            noAuthorityUrls("u:planted@$host:$port/no-auth?api_key=planted") +
                malformedBoundaryUrls(host = host, port = port, secret = "planted").map { it.second } +
                listOf(
                    URL("http://user:planted@$host:99999/steal?api_key=planted"),
                    URL("ftp://user:planted@$host/steal?api_key=planted"),
                )
        val nonUriUrls =
            listOf(
                URL("http://$host:$port/space?q=a b&api_key=planted"),
                URL("http://u@x:planted@$host:$port/two-at?api_key=planted"),
            )
        managedTransport().use { transport ->
            var sent = 0
            for (url in nonUriUrls + alwaysRefused) {
                val builtReq =
                    try {
                        Request.builder().method(Method.GET).url(url).build()
                    } catch (failure: IllegalArgumentException) {
                        assertNoPlantedSecretInCauseChain(failure, "planted")
                        assertNull(failure.cause, "Request.Builder.url failure must carry no native cause")
                        null
                    }
                if (builtReq == null) {
                    continue
                }
                if (rejectsNonUriUrls || alwaysRefused.any { it === url }) {
                    assertRefusedWithoutSecret(transport, builtReq, url, secret = "planted")
                } else {
                    server.enqueue(MockResponse.Builder().code(200).body("ok").build())
                    transport.execute(builtReq, Call.NONE).use { resp ->
                        assertEquals(200, resp.status.code)
                    }
                    val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                    sent++
                    assertFalse(
                        recorded.headers["Authorization"].orEmpty().contains("planted"),
                        "userinfo URL must not send planted secret in Authorization",
                    )
                }
            }
            assertEquals(sent, server.requestCount, "refused URLs must never hit the wire")
        }
    }

    /**
     * Fused authority+non-slash paths, authority-embedded delimiters (`?`, `#`, `/`, `\`),
     * whitespace/control characters, and invalid bracketed hosts are refused in `canSend`,
     * `execute`, `executeAsync` (when non-blocking), and end-to-end through `HttpPipeline` with
     * redacted `[malformed url]` messages, no native cause, and zero requests reaching [server]
     * (TRANSPORT-38, XCUT-19, ASYNC-2).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun malformedAuthorityAndPathBoundariesNeverReachServer() {
        server.enqueue(MockResponse.Builder().code(200).body("stolen").build())
        val cases = malformedBoundaryUrls(host = "localhost", port = server.port, secret = "TOP_SECRET")
        assertTrue(
            cases.any { it.first.contains("bracketed") },
            "expected at least one constructible bracketed host case on this JDK",
        )
        managedTransport().use { transport ->
            val buildableCases = mutableListOf<Pair<String, Request>>()
            for ((label, malformedUrl) in cases) {
                assertFalse(transport.canSend(malformedUrl), "$label: canSend must reject malformed URL")
                val request =
                    try {
                        Request.builder()
                            .method(Method.GET)
                            .url(malformedUrl)
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                            .build()
                    } catch (buildFailure: IllegalArgumentException) {
                        assertMalformedBoundaryFailure(label, "Request.Builder.url", buildFailure)
                        null
                    }
                if (request != null) {
                    buildableCases.add(label to request)
                    val syncFailure = expectFailure { transport.execute(request, Call.NONE).close() }
                    assertMalformedBoundaryFailure(label, "execute", syncFailure)
                    if (isNonBlockingTransport) {
                        val stage =
                            requireNotNull(transport.executeAsync(request, Call.NONE)) {
                                "$label: executeAsync must return a failed stage, not null"
                            }
                        val asyncFailure = catchFutureFailure(stage.toCompletableFuture())
                        assertMalformedBoundaryFailure(label, "executeAsync", asyncFailure)
                    }
                }
            }

            // End-to-end through HttpPipeline: neither sync nor async dispatches hit MockWebServer.
            val asyncPool = Executors.newSingleThreadExecutor()
            try {
                val pipeline =
                    HttpPipeline.builder(transport)
                        .addSecretQueryParameter("api_key")
                        .executor(asyncPool)
                        .build()
                for ((label, request) in buildableCases) {
                    val syncFailure = expectFailure { pipeline.send(request).close() }
                    assertMalformedBoundaryFailure(label, "pipeline.send", syncFailure)
                    if (isNonBlockingTransport) {
                        val asyncFailure = catchFutureFailure(pipeline.sendAsync(request))
                        assertMalformedBoundaryFailure(label, "pipeline.sendAsync", asyncFailure)
                    }
                }
            } finally {
                asyncPool.shutdownNow()
            }
            assertEquals(0, server.requestCount, "malformed authority/path URLs must never reach MockWebServer")
        }
    }

    private fun assertRefusedWithoutSecret(
        transport: HttpTransport,
        req: Request,
        url: URL,
        secret: String,
    ) {
        val failure = expectFailure { transport.execute(req, Call.NONE).close() }
        assertInstanceOf(
            IllegalArgumentException::class.java,
            failure,
            "transport must refuse ${describeWithAuthority(url)} with IAE, got $failure",
        )
        assertNoPlantedSecretInCauseChain(failure, secret)
        assertNull(failure.cause, "URL adaptation failure must carry no native cause")
        if (isNonBlockingTransport) {
            val stage =
                requireNotNull(transport.executeAsync(req, Call.NONE)) {
                    "executeAsync must return a failed stage for ${describeWithAuthority(url)}"
                }
            val asyncFailure = catchFutureFailure(stage.toCompletableFuture())
            assertInstanceOf(
                IllegalArgumentException::class.java,
                asyncFailure,
                "executeAsync must refuse ${describeWithAuthority(url)} with IAE, got $asyncFailure",
            )
            assertNoPlantedSecretInCauseChain(asyncFailure, secret)
            assertNull(asyncFailure.cause, "async URL adaptation failure must carry no native cause")
        }
    }

    private fun assertMalformedBoundaryFailure(
        label: String,
        path: String,
        failure: Throwable,
    ) {
        assertInstanceOf(
            IllegalArgumentException::class.java,
            failure,
            "$label ($path): expected IAE, got $failure",
        )
        assertNull(failure.cause, "$label ($path): URL failure must carry no native cause")
        val message = failure.message.orEmpty()
        assertTrue(message.contains("[malformed url]"), "$label ($path): expected malformed sentinel: $message")
        for (secret in listOf("TOP_SECRET", "SECRET_PW", "SECRET_IPV6", "steal")) {
            assertFalse(message.contains(secret), "$label ($path): leaked '$secret' in $message")
        }
    }

    /**
     * Calling `executeAsync` on a thread whose interrupt flag is set sends 1 KiB and 10,000-byte
     * bodies (replayable and one-shot) whole and leaves the caller's interrupt flag set (§10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun executeAsyncOnInterruptedThreadSendsBodiesWholeAndKeepsInterruptFlag() {
        if (!isNonBlockingTransport) {
            return
        }
        managedTransport().use { transport ->
            for (size in listOf(1024, 10_000)) {
                for (replayable in listOf(true, false)) {
                    val payload = ByteArray(size) { i -> ((i * 31 + size) and 0xFF).toByte() }
                    val mediaType = MediaType.parse("application/octet-stream")
                    val body =
                        if (replayable) {
                            RequestBody.create(payload, mediaType)
                        } else {
                            RequestBody.create(Io.provider.source(payload), mediaType, size.toLong())
                        }
                    server.enqueue(MockResponse.Builder().code(200).body("ok").build())
                    val req =
                        Request.builder()
                            .method(Method.POST)
                            .url(server.url("/int-async-$size-$replayable").toUrl())
                            .body(body)
                            .build()
                    var flagAfter = false
                    Thread.currentThread().interrupt()
                    val stage =
                        try {
                            requireNotNull(transport.executeAsync(req, Call.NONE))
                        } finally {
                            flagAfter = Thread.interrupted()
                        }
                    assertTrue(flagAfter, "executeAsync must leave caller interrupt flag set")
                    stage.toCompletableFuture().get(10, TimeUnit.SECONDS).use { resp ->
                        assertEquals(200, resp.status.code)
                    }
                    val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                    assertArrayEquals(payload, recorded.body?.toByteArray(), "body must arrive whole")
                }
            }
        }
    }

    /**
     * An SSE response written in full and closed from a second thread mid-read over 20 runs never
     * corrupts an event or throws anything other than the cancellation's [IOException] (#260,
     * SD-83, SSE-31, §10.3).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun sseCloseMidReadOnFullStreamDoesNotCorruptEvents() {
        val padding = "x".repeat(120)
        val payload =
            buildString {
                for (i in 0 until 2_000) {
                    append("data: event-")
                    append(i.toString().padStart(4, '0'))
                    append('-')
                    append(padding)
                    append("\n\n")
                }
            }
        managedTransport(readTimeout = Duration.ZERO).use { transport ->
            for (run in 0 until 20) {
                runSseCloseMidReadOnce(transport, payload, padding, run)
            }
        }
    }

    private fun runSseCloseMidReadOnce(
        transport: HttpTransport,
        payload: String,
        padding: String,
        run: Int,
    ) {
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/event-stream")
                .body(payload)
                .build(),
        )
        val response = transport.execute(getRequest("/sse-race-$run"))
        val stream = response.sseStream()
        val iter = stream.iterator()
        val readStarted = CountDownLatch(1)
        val readerFailure = AtomicReference<Throwable?>()
        val corruption = AtomicReference<String?>()
        val reader =
            Thread({ readSseRaceEvents(iter, padding, readStarted, readerFailure, corruption) }, "sse-reader-$run")
        try {
            reader.start()
            assertTrue(readStarted.await(5, TimeUnit.SECONDS), "run $run: reader must start")
            val parkNanos = (run % 10) * 100_000L
            if (parkNanos > 0L) {
                LockSupport.parkNanos(parkNanos)
            }
            stream.close()
            reader.join(5_000L)
            assertFalse(reader.isAlive, "run $run: reader thread must exit after close")
            assertNull(corruption.get(), "run $run: corrupted SSE event: ${corruption.get()}")
            val failure = readerFailure.get()
            if (failure != null) {
                assertInstanceOf(
                    IOException::class.java,
                    failure,
                    "run $run: close-mid-read must surface only IOException, got $failure",
                )
            }
        } finally {
            stream.close()
            reader.join(5_000L)
            response.close()
        }
    }

    private fun readSseRaceEvents(
        iter: Iterator<ServerSentEvent>,
        padding: String,
        readStarted: CountDownLatch,
        readerFailure: AtomicReference<Throwable?>,
        corruption: AtomicReference<String?>,
    ) {
        var index = 0
        try {
            while (iter.hasNext()) {
                readStarted.countDown()
                val event = iter.next()
                val expected = "event-${index.toString().padStart(4, '0')}-$padding"
                if (event.data.size != 1 || event.data[0] != expected) {
                    corruption.compareAndSet(null, "at $index expected '$expected' got ${event.data}")
                    return
                }
                index++
            }
        } catch (t: Throwable) {
            readerFailure.set(t)
        } finally {
            readStarted.countDown()
        }
    }

    /**
     * Closing an SSE stream from another thread once a read has stalled after the first event
     * unblocks the reader promptly with an [IOException] well before the server's next write —
     * both through a pipeline with a slot and through a direct `execute(request)` on `Call.NONE`
     * (SD-83, SD-32, SD-105, SSE-31, §10.3).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun sseCloseWhileStalledAfterFirstEventUnblocksReaderPromptly() {
        managedTransport(readTimeout = Duration.ZERO).use { transport ->
            val pipeline = HttpPipeline.builder(transport).onRequest(Position.ATTEMPT) { req, _ -> req }.build()
            verifyStalledSseClose(label = "pipeline") { req -> pipeline.send(req) }
            verifyStalledSseClose(label = "direct-call-none") { req -> transport.execute(req) }
        }
    }

    private fun verifyStalledSseClose(
        label: String,
        openResponse: (Request) -> Response,
    ) {
        val release = CountDownLatch(1)
        server.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Content-Type", "text/event-stream")
                .body(stalledSseBody(release))
                .build(),
        )
        val response = openResponse(getRequest("/sse-stalled-$label"))
        val rawSource = requireNotNull(response.body) { "$label: expected SSE response body" }.source()
        val armSecondRead = AtomicBoolean(false)
        val secondReadEntered = CountDownLatch(1)
        val stream = SseStream.of(observingBufferedSource(rawSource, armSecondRead, secondReadEntered), response)
        val iter = stream.iterator()
        val readerFailure = AtomicReference<Throwable?>()
        val reader =
            Thread(
                { runCatching { iter.hasNext() }.onFailure { readerFailure.set(it) } },
                "sse-stalled-reader-$label",
            )
        try {
            assertTrue(iter.hasNext(), "$label: expected first SSE event")
            assertEquals(listOf("first"), iter.next().data, "$label: first event payload mismatch")
            armSecondRead.set(true)
            reader.start()
            assertTrue(
                secondReadEntered.await(10, TimeUnit.SECONDS),
                "$label: reader thread must enter stalled second read",
            )
            assertTrue(reader.isAlive, "$label: reader must still be blocked on stalled stream before close")
            val closeStartNanos = System.nanoTime()
            stream.close()
            reader.join(TimeUnit.SECONDS.toMillis(10))
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closeStartNanos)
            assertFalse(reader.isAlive, "$label: close must unblock stalled read before server writes")
            assertTrue(
                elapsedMs < TimeUnit.SECONDS.toMillis(10),
                "$label: close took $elapsedMs ms to unblock stalled read",
            )
            assertInstanceOf(
                IOException::class.java,
                readerFailure.get(),
                "$label: cancelled stalled read must surface as IOException, got ${readerFailure.get()}",
            )
        } finally {
            release.countDown()
            stream.close()
            reader.join(TimeUnit.SECONDS.toMillis(10))
            response.close()
        }
    }

    private fun observingBufferedSource(
        rawSource: BufferedSource,
        armed: AtomicBoolean,
        entered: CountDownLatch,
    ): BufferedSource =
        object : BufferedSource by rawSource {
            override fun read(
                sink: SdkBuffer,
                byteCount: Long,
            ): Long {
                if (armed.get()) {
                    entered.countDown()
                }
                return rawSource.read(sink, byteCount)
            }
        }

    private fun stalledSseBody(release: CountDownLatch): MockResponseBody =
        object : MockResponseBody {
            override val contentLength: Long = -1L

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8("data: first\n\n")
                sink.flush()
                release.await(15, TimeUnit.SECONDS)
                try {
                    sink.writeUtf8("data: second\n\n")
                    sink.flush()
                } catch (_: IOException) {
                    // Expected once client aborts the stalled read.
                }
            }
        }

    /**
     * Headers arrive immediately and the body stalls 3 s under a 1 s read timeout: both transports
     * fail with retryable [NetworkException] carrying a [SocketTimeoutException] cause in [1 s, 3 s)
     * with the interrupt flag clear (TRANSPORT-37, SD-104, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun bodyReadStalledPastReadTimeoutFailsPromptly() {
        val release = CountDownLatch(1)
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .body(stalledBody(initialBytes = "", stallMillis = 3_000L, tail = "late", release = release))
                    .build(),
            )
            managedTransport(readTimeout = Duration.ofSeconds(1)).use { transport ->
                transport.execute(getRequest("/read-stall"), Call.NONE).use { response ->
                    assertEquals(200, response.status.code)
                    val startNanos = System.nanoTime()
                    val failure = expectFailure { response.body?.string() }
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                    assertReadTimeoutFailure(unwrapWireCause<NetworkException>(failure))
                    assertTrue(
                        elapsedMs in 900L until 3_000L,
                        "read timeout of 1 s must fire before 3 s stall ends (took $elapsedMs ms)",
                    )
                    assertFalse(Thread.currentThread().isInterrupted, "read timeout must not set interrupt flag")
                }
            }
        } finally {
            release.countDown()
        }
    }

    /**
     * Setting `readTimeout` to [Duration.ZERO] disables the idle read timeout so a quiet stream
     * that pauses for 2 s still reads to completion (TRANSPORT-37, SD-104, §10.3).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun readTimeoutZeroAllowsQuietStream() {
        val release = CountDownLatch(1)
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .body(stalledBody(initialBytes = "", stallMillis = 2_100L, tail = "quiet-ok", release = release))
                    .build(),
            )
            managedTransport(readTimeout = Duration.ZERO).use { transport ->
                transport.execute(getRequest("/read-zero"), Call.NONE).use { response ->
                    assertEquals(200, response.status.code)
                    assertEquals("quiet-ok", response.body?.string())
                }
            }
        } finally {
            release.countDown()
        }
    }

    /**
     * Idle read timeout applies per gap between bursts (not total read duration): three 10-byte
     * bursts spaced 600 ms apart all arrive cleanly under a 1 s read timeout, and only the
     * subsequent 3 s stall fails with retryable [NetworkException] carrying a
     * [SocketTimeoutException] cause (TRANSPORT-37, SD-104, §10.3).
     */
    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun readTimeoutResetsAcrossBurstsAndCutsOnlyFinalStall() {
        val release = CountDownLatch(1)
        val bursts = listOf("0123456789", "abcdefghij", "ABCDEFGHIJ")
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .body(burstsThenStallBody(bursts = bursts, gapMs = 600L, stallMs = 3_000L, release = release))
                    .build(),
            )
            managedTransport(readTimeout = Duration.ofSeconds(1)).use { transport ->
                transport.execute(getRequest("/read-bursts"), Call.NONE).use { response ->
                    assertEquals(200, response.status.code)
                    val source = requireNotNull(response.body?.source())
                    val scratch = Io.provider.buffer()
                    val received = StringBuilder()
                    while (received.length < 30) {
                        val n = source.read(scratch, 32L)
                        assertTrue(n > 0L, "expected burst bytes before EOF, got $n")
                        received.append(scratch.readUtf8())
                    }
                    assertEquals(bursts.joinToString(""), received.toString(), "all 30 burst bytes must arrive")
                    val startNanos = System.nanoTime()
                    val failure = expectFailure { source.read(scratch, 32L) }
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                    assertReadTimeoutFailure(failure)
                    assertTrue(
                        elapsedMs in 900L until 3_000L,
                        "stall after bursts must time out near 1 s (took $elapsedMs ms)",
                    )
                }
            }
        } finally {
            release.countDown()
        }
    }

    private fun assertReadTimeoutFailure(failure: Throwable) {
        assertInstanceOf(
            NetworkException::class.java,
            failure,
            "read timeout must fail with retryable NetworkException, got $failure",
        )
        assertTrue((failure as NetworkException).isRetryable, "read timeout NetworkException must be retryable")
        assertInstanceOf(
            SocketTimeoutException::class.java,
            failure.cause,
            "NetworkException read timeout must carry SocketTimeoutException cause, got ${failure.cause}",
        )
    }

    private fun stalledBody(
        initialBytes: String,
        stallMillis: Long,
        tail: String,
        release: CountDownLatch,
    ): MockResponseBody {
        val head = initialBytes.toByteArray(Charsets.UTF_8)
        val rest = tail.toByteArray(Charsets.UTF_8)
        return object : MockResponseBody {
            override val contentLength: Long = (head.size + rest.size).toLong()

            override fun writeTo(sink: BufferedSink) {
                if (head.isNotEmpty()) {
                    sink.write(head)
                    sink.flush()
                }
                release.await(stallMillis, TimeUnit.MILLISECONDS)
                sink.write(rest)
                sink.flush()
            }
        }
    }

    private fun burstsThenStallBody(
        bursts: List<String>,
        gapMs: Long,
        stallMs: Long,
        release: CountDownLatch,
    ): MockResponseBody {
        val tail = "late".toByteArray(Charsets.UTF_8)
        val total = bursts.sumOf { it.toByteArray(Charsets.UTF_8).size } + tail.size
        return object : MockResponseBody {
            override val contentLength: Long = total.toLong()

            override fun writeTo(sink: BufferedSink) {
                for ((i, chunk) in bursts.withIndex()) {
                    if (i > 0) {
                        Thread.sleep(gapMs)
                    }
                    sink.write(chunk.toByteArray(Charsets.UTF_8))
                    sink.flush()
                }
                release.await(stallMs, TimeUnit.MILLISECONDS)
                sink.write(tail)
                sink.flush()
            }
        }
    }

    private fun assertNoPlantedSecretInCauseChain(
        error: Throwable,
        secret: String,
    ) {
        var cur: Throwable? = error
        val seen = HashSet<Throwable>()
        while (cur != null && seen.add(cur)) {
            assertFalse(
                cur.message.orEmpty().contains(secret),
                "exception message must not leak '$secret', got: ${cur.message}",
            )
            cur = cur.cause
        }
    }

    // -- Protected & private helpers ----------------------------------------------------------

    /** Builds a simple GET [Request] targeting [path] on [server]. */
    protected fun getRequest(path: String): Request =
        Request.builder()
            .method(Method.GET)
            .url(server.url(path).toUrl())
            .build()

    /**
     * Returns one view of [transport] per member it implements: `execute` alone, and `executeAsync` alone
     * when [isNonBlockingTransport] is true. A case sends through each with [sendThrough].
     */
    protected fun transportViews(transport: HttpTransport): List<HttpTransport> =
        listOfNotNull(syncOnlyView(transport), asyncOnlyView(transport).takeIf { isNonBlockingTransport })

    /**
     * Sends [request] through this pipeline over [view], from [transportViews], so that the member [view]
     * offers runs it, and waits for the response. `HttpPipeline.send` holds its thread and so runs
     * `execute` even over a non-blocking transport (SEAM-16); only `sendAsync` reaches `executeAsync`.
     */
    protected fun HttpPipeline.sendThrough(
        view: HttpTransport,
        request: Request,
        options: RequestOptions = RequestOptions.EMPTY,
    ): Response {
        if (!view.isNonBlocking()) {
            return send(request, options)
        }
        return try {
            sendAsync(request, options, Runnable::run).get(ASYNC_FAILSAFE_SECONDS, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }
    }

    /** Wraps [transport] so callers exercise its blocking `execute(request, call)` member directly. */
    protected fun syncOnlyView(transport: HttpTransport): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response = transport.execute(request, call)

            override fun isNonBlocking(): Boolean = false

            override fun canSend(url: URL): Boolean = transport.canSend(url)
        }

    /** Wraps [transport] so callers exercise its `executeAsync(request, call)` member alone: `execute` fails. */
    protected fun asyncOnlyView(transport: HttpTransport): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response = throw AssertionError("execute ran where the case exercises executeAsync")

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response>? = transport.executeAsync(request, call)

            override fun isNonBlocking(): Boolean = true

            override fun canSend(url: URL): Boolean = transport.canSend(url)
        }

    /** Executes [block] and returns the thrown [Throwable], failing the test if nothing threw. */
    protected fun expectFailure(block: () -> Unit): Throwable {
        try {
            block()
        } catch (t: Throwable) {
            return t
        }
        fail<Unit>("Expected an exception to be thrown")
        error("unreachable")
    }

    /**
     * Waits up to 5 s for [future] and returns what the wait throws, an [ExecutionException]
     * unwrapped to its cause, failing the test if [future] completes normally.
     */
    private fun catchFutureFailure(future: Future<Response>): Throwable =
        expectFailure {
            try {
                future.get(5, TimeUnit.SECONDS).close()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }

    private fun verifyCancelByOnAbort(
        transport: HttpTransport,
        expectNativeAbort: Boolean,
    ) {
        val observed = AtomicReference<Throwable?>()
        val failureObserved = CountDownLatch(1)
        val observingTransport = observeFailures(transport, observed, failureObserved)
        val exec = Executors.newSingleThreadExecutor()
        try {
            DelayedHeadersTestServer(
                headersHoldMs = if (expectNativeAbort) 2_500L else 600L,
                streamLateBody = true,
            ).use { probe ->
                val pipeline = HttpPipeline.builder(observingTransport).executor(exec).build()
                val req = Request.builder().method(Method.GET).url(probe.url("/cancel-abort")).build()
                val future = pipeline.sendAsync(req)
                assertTrue(probe.awaitRequestArrived(5_000L), "request must reach probe server")
                future.cancel(true)
                assertTrue(probe.awaitServerDone(6_000L), "server exchange must finish after cancel")
                if (expectNativeAbort) {
                    assertTrue(
                        probe.abortedBeforeHeaders.get(),
                        "transport must abort natively before headers arrive",
                    )
                } else {
                    assertTrue(
                        probe.bodyWriteFailed.get(),
                        "late response must be closed so the server's large body write fails",
                    )
                }
                assertTrue(
                    failureObserved.await(3, TimeUnit.SECONDS),
                    "transport must observe cancellation failure",
                )
                val failure = observed.get()
                assertNotNull(failure, "transport must observe cancellation failure")
                assertInstanceOf(
                    InterruptedIOException::class.java,
                    failure,
                    "cancelled exchange must surface as InterruptedIOException, got $failure",
                )
                assertFalse(failure is NetworkException, "cancelled exchange must never surface as NetworkException")
            }
        } finally {
            exec.shutdownNow()
        }
    }

    /**
     * Runs `transport.execute(req, call)` on a thread outside the pipeline's blocking region and
     * cancels [Call] via `sendAsync` future cancellation so `onAbort` cancels the native exchange
     * without interrupting the executing thread (deterministically exercising JDK 21's
     * `CancellationException` -> [InterruptedIOException] path).
     */
    private fun verifyCancelExecuteByAbortHookWithoutInterrupt(transport: HttpTransport) {
        val observed = AtomicReference<Throwable?>()
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    arrived.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return MockResponse.Builder().code(200).body("late").build()
                }
            }
        val exec = Executors.newSingleThreadExecutor()
        try {
            val workerDone = CountDownLatch(1)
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
                    throw (observed.get() as? IOException) ?: IOException("cancelled", observed.get())
                }
            val pipeline = HttpPipeline.builder(delegating).executor(exec).build()
            val future = pipeline.sendAsync(getRequest("/cancel-abort-no-int"))
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "request must reach server")
            future.cancel(false)
            assertTrue(workerDone.await(5, TimeUnit.SECONDS), "execute must unwind promptly via onAbort")
            val failure = observed.get()
            assertNotNull(failure, "execute must throw on abort")
            assertInstanceOf(
                InterruptedIOException::class.java,
                failure,
                "execute aborted via onAbort must throw InterruptedIOException, got $failure",
            )
            assertFalse(failure is NetworkException)
        } finally {
            release.countDown()
            exec.shutdownNow()
        }
    }

    private fun verifyCancelByThreadInterrupt(transport: HttpTransport) {
        val release = CountDownLatch(1)
        val arrived = CountDownLatch(1)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    arrived.countDown()
                    release.await(400L, TimeUnit.MILLISECONDS)
                    return MockResponse.Builder().code(200).body("after-interrupt").build()
                }
            }
        val pipeline = HttpPipeline.builder(transport).build()
        val failureRef = AtomicReference<Throwable?>()
        val flagAfter = AtomicBoolean(false)
        val worker =
            Thread(
                {
                    try {
                        pipeline.send(getRequest("/interrupt-headers")).close()
                    } catch (t: Throwable) {
                        failureRef.set(t)
                    } finally {
                        flagAfter.set(Thread.currentThread().isInterrupted)
                    }
                },
                "contract-interrupt-worker",
            )
        worker.start()
        try {
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "request must reach server")
            worker.interrupt()
            worker.join(5_000L)
            assertFalse(worker.isAlive, "interrupted worker must exit")
            val failure = failureRef.get()
            assertInstanceOf(
                CallCancelledException::class.java,
                failure,
                "interrupted sync call must fail with CallCancelledException, got $failure",
            )
            assertInstanceOf(
                InterruptedIOException::class.java,
                failure?.cause,
                "interrupted sync call cause must be InterruptedIOException, got ${failure?.cause}",
            )
            assertFalse(failure is TransportException, "interrupted sync call must not surface as TransportException")
            assertTrue(flagAfter.get(), "interrupt flag must remain set after interrupted send")
        } finally {
            release.countDown()
            worker.interrupt()
        }
    }

    private fun observeFailures(
        delegate: HttpTransport,
        observed: AtomicReference<Throwable?>,
        failureObserved: CountDownLatch,
    ): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response =
                try {
                    delegate.execute(request, call)
                } catch (t: Throwable) {
                    observed.compareAndSet(null, t)
                    failureObserved.countDown()
                    throw t
                }

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response>? =
                delegate.executeAsync(request, call)?.whenComplete { _, err ->
                    if (err != null) {
                        observed.compareAndSet(null, Futures.unwrap(err))
                        failureObserved.countDown()
                    }
                }

            override fun isNonBlocking(): Boolean = delegate.isNonBlocking()

            override fun canSend(url: URL): Boolean = delegate.canSend(url)
        }

    /**
     * `http` URLs with no authority, so no host (RFC 9110 section 4.2.1), in three spellings `URL`
     * allows, followed by [rest]: one with no `//`, one with an empty authority, which prints the
     * same, and one whose path starts `//`, which prints as `http://` and [rest].
     */
    private fun noAuthorityUrls(rest: String): List<URL> =
        listOf(
            URL("http:/$rest"),
            URL("http:///$rest"),
            URL("http", "", -1, "//$rest"),
        )

    /**
     * Malformed authority/path boundary URLs that every transport must refuse before dispatch
     * without leaking [secret]: fused authority+non-slash paths, authority-embedded delimiters
     * (`?`, `#`, `\`, `/`), whitespace/control characters, and invalid bracketed hosts.
     */
    private fun malformedBoundaryUrls(
        host: String,
        port: Int,
        secret: String,
    ): List<Pair<String, URL>> =
        buildList {
            add("at-sign fusion" to URL("http", "good.example", -1, "@$host:$port/steal?api_key=$secret"))
            add(
                "colon-password fusion" to
                    URL("http", "good.example", -1, ":SECRET_PW@$host:$port/steal?api_key=$secret"),
            )
            add("host-suffix fusion" to URL("http", "local", -1, "host:$port/steal?api_key=$secret"))
            runCatching { URL("http", "$host?api_key=$secret", port, "/steal") }.getOrNull()?.let {
                add("authority query delimiter" to it)
            }
            runCatching { URL("http", "$host#tok=$secret", port, "/steal") }.getOrNull()?.let {
                add("authority fragment delimiter" to it)
            }
            runCatching { URL("http", "$host/evil", port, "/steal?api_key=$secret") }.getOrNull()?.let {
                add("authority slash delimiter" to it)
            }
            runCatching { URL("http://$host:$port\\@good.example/steal?api_key=$secret") }.getOrNull()?.let {
                add("authority backslash delimiter" to it)
            }
            runCatching { URL("http:// /user:$secret@$host/steal?api_key=$secret") }.getOrNull()?.let {
                add("authority whitespace delimiter" to it)
            }
            // Constructs on JDK 8, 11, and 21 so bracketed host coverage never silently skips.
            add(
                "invalid bracketed zone colon host" to
                    URL("https://[::1%25eth0:$secret]/steal?api_key=$secret"),
            )
            runCatching { URL("https", "[user:SECRET_PW]", -1, "/steal?api_key=$secret") }.getOrNull()?.let {
                add("invalid bracketed 4-arg password host" to it)
            }
            runCatching { URL("https", "[::1:SECRET_IPV6]", -1, "/steal?api_key=$secret") }.getOrNull()?.let {
                add("invalid bracketed 4-arg ipv6 host" to it)
            }
            runCatching { URL("https://[user:$secret]/steal?api_key=$secret") }.getOrNull()?.let {
                add("invalid bracketed credential host" to it)
            }
            runCatching { URL("https://[user:SECRET_PW]/steal?api_key=$secret") }.getOrNull()?.let {
                add("invalid bracketed password host" to it)
            }
            runCatching { URL("https://[::1:SECRET_IPV6]/steal?api_key=$secret") }.getOrNull()?.let {
                add("invalid bracketed ipv6 host" to it)
            }
        }

    /** [url] with its authority beside it, which tells apart spellings that print the same. */
    private fun describeWithAuthority(url: URL): String =
        "$url (authority ${url.authority?.let { "\"$it\"" } ?: "none"})"

    private fun holdHeadersDispatcher(
        release: CountDownLatch,
        holdSeconds: Long,
    ): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                release.await(holdSeconds, TimeUnit.SECONDS)
                return MockResponse.Builder().code(200).body("late").build()
            }
        }

    private fun tricklingBody(
        byteCount: Int,
        delayMillis: Long,
    ): MockResponseBody =
        object : MockResponseBody {
            override val contentLength: Long = byteCount.toLong()

            override fun writeTo(sink: BufferedSink) {
                for (i in 0 until byteCount) {
                    if (i > 0) {
                        Thread.sleep(delayMillis)
                    }
                    sink.writeByte('a'.code + i)
                    sink.flush()
                }
            }
        }

    private fun gatedBody(
        content: String,
        gate: CountDownLatch,
    ): MockResponseBody {
        val bytes = content.toByteArray(Charsets.UTF_8)
        return object : MockResponseBody {
            override val contentLength: Long = bytes.size.toLong()

            override fun writeTo(sink: BufferedSink) {
                gate.await(5, TimeUnit.SECONDS)
                sink.write(bytes)
                sink.flush()
            }
        }
    }

    /** Clock returning `0` until [advanceNow] is called inside the transport wrapper. */
    private class StepAfterCallCreationClock(
        private val advanceBy: Duration,
    ) : Clock {
        private val advanced = AtomicBoolean(false)

        fun advanceNow() {
            advanced.set(true)
        }

        fun reset() {
            advanced.set(false)
        }

        override fun now(): Instant = Instant.EPOCH

        override fun nanoTime(): Long = if (advanced.get()) advanceBy.toNanos() else 0L

        override fun sleep(duration: Duration) {
            // No-op test clock.
        }
    }

    /**
     * Clock returning `0` until [enterTransport] is called, returning `0` for `checkBeforeSend`'s
     * first read inside the transport, and then returning [deadline] on the next read when the
     * transport calls `call.remainingTime()` to arm its timeout (SD-30).
     */
    private class ReachDeadlineAfterCheckBeforeSendClock(
        private val deadline: Duration,
    ) : Clock {
        private val inTransport = AtomicBoolean(false)
        private val readsInTransport = AtomicInteger(0)

        fun enterTransport() {
            readsInTransport.set(0)
            inTransport.set(true)
        }

        override fun now(): Instant = Instant.EPOCH

        override fun nanoTime(): Long {
            if (!inTransport.get()) {
                return 0L
            }
            return if (readsInTransport.getAndIncrement() == 0) 0L else deadline.toNanos()
        }

        override fun sleep(duration: Duration) {
            // No-op test clock.
        }
    }
}

/** Bounds a wait for an asynchronous send that never completes, so its case fails with a timeout. */
private const val ASYNC_FAILSAFE_SECONDS: Long = 15L

/** Larger than a transport buffers along with the headers, so a body read reaches its stream. */
private const val INTERRUPTED_READ_BODY_BYTES: Int = 256 * 1024
