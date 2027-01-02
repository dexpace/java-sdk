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
import okio.Buffer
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
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.FileRequestBody
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import org.dexpace.sdk.core.http.sse.ServerSentEventReader
import org.dexpace.sdk.core.http.sse.events
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.pagination.LinkHeaderPaginationStrategy
import org.dexpace.sdk.core.pagination.Paginator
import org.dexpace.sdk.core.testing.unwrapWireCause
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.channels.ClosedByInterruptException
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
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
import java.util.stream.Collectors
import java.util.zip.GZIPOutputStream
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
 *
 * `TRANSPORT-22` (closing a live native response when response adaptation throws) requires
 * injecting a fault inside the transport's response adapter, so it stays in each transport's own
 * test suite rather than in this black-box contract.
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
                        response.body.string()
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
                    assertEquals("late", r.body.string())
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
                    assertEquals("moved", response.body.string())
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
                    assertEquals("reached", response.body.string())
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
                        warm.body.string()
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
                        response.body.string(),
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
                    .address(InetSocketAddress(proxyServer.hostName, proxyServer.port))
                    .nonProxyHosts(listOf(server.hostName))
                    .build()
            managedTransportWithProxy(proxyOptions).use { transport ->
                transport.execute(getRequest("/bypass"), Call.NONE).use { directResp ->
                    assertEquals(200, directResp.status.code)
                    assertEquals("direct", directResp.body.string())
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
                    assertEquals("proxied", proxiedResp.body.string())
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
                            RequestBody.create(java.io.ByteArrayInputStream(payload), size.toLong(), mediaType)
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
        val stream = response.events()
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
                    CallCancelledException::class.java,
                    failure,
                    "run $run: close-mid-read must surface only CallCancelledException, got $failure",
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
     * unblocks the reader promptly with a [CallCancelledException] well before the server's next
     * write — both through a pipeline with a slot and through a direct `execute(request)` on
     * `Call.NONE` (SD-83, SD-32, SD-105, SSE-31, §10.3).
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
        val stream = response.events()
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
            reader.start()
            assertTrue(
                awaitReaderBlockedInNext(reader, timeoutSeconds = 10L),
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
                CallCancelledException::class.java,
                readerFailure.get(),
                "$label: cancelled stalled read must surface as CallCancelledException, got ${readerFailure.get()}",
            )
        } finally {
            release.countDown()
            stream.close()
            reader.join(TimeUnit.SECONDS.toMillis(10))
            response.close()
        }
    }

    private fun awaitReaderBlockedInNext(
        reader: Thread,
        timeoutSeconds: Long,
    ): Boolean {
        val readerClass = ServerSentEventReader::class.java.name
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
        while (System.nanoTime() < deadlineNanos) {
            val stack = reader.stackTrace
            val nextIdx = stack.indexOfFirst { it.className == readerClass && it.methodName == "next" }
            if (nextIdx > 0) {
                return true
            }
            if (!reader.isAlive) {
                return false
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2))
        }
        return false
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
                    val failure = expectFailure { response.body.string() }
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
     * A call timeout shorter than the transport's read timeout, or set over one of none, does not cut a body
     * that stays silent for longer than it after the headers (TRANSPORT-31, TRANSPORT-37, #275).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun callTimeoutDoesNotCutABodySilentForLongerThanIt() {
        val release = CountDownLatch(1)
        try {
            for (readTimeout in listOf(null, Duration.ZERO)) {
                managedTransport(readTimeout).use { transport ->
                    for (view in transportViews(transport)) {
                        val quiet = stalledBody(initialBytes = "", stallMillis = 2_000L, tail = "quiet", release)
                        server.enqueue(MockResponse.Builder().body(quiet).build())
                        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).maxRetries(0).build()
                        val pipeline = HttpPipeline.builder(view).build()
                        pipeline.sendThrough(view, getRequest("/quiet-body"), opts).use { response ->
                            assertEquals("quiet", response.body.string(), "read timeout $readTimeout")
                        }
                    }
                }
            }
        } finally {
            release.countDown()
        }
    }

    /**
     * A call timeout longer than the transport's read timeout decides how long the headers may take,
     * and the read timeout still cuts a body that stalls after them (TRANSPORT-31, TRANSPORT-37, #275). A
     * transport that limits the wait for headers by a setting of its own, as the JDK transport does by its
     * response timeout, tests that one in its own suite: this contract cannot set it.
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun callTimeoutOutlastsTheReadTimeoutUntilTheHeadersOnly() {
        managedTransport(readTimeout = Duration.ofMillis(500)).use { transport ->
            for (view in transportViews(transport)) {
                val late = MockResponse.Builder().headersDelay(1_200, TimeUnit.MILLISECONDS).body("late-ok")
                server.enqueue(late.build())
                server.enqueue(late.bodyDelay(3, TimeUnit.SECONDS).build())
                val pipeline = HttpPipeline.builder(view).build()
                val opts = RequestOptions.builder().timeout(Duration.ofSeconds(10)).maxRetries(0).build()
                val attemptOpts =
                    RequestOptions.builder().attemptTimeout(Duration.ofSeconds(10)).maxRetries(0).build()
                pipeline.sendThrough(view, getRequest("/late-headers"), attemptOpts).use { response ->
                    assertEquals("late-ok", response.body.string())
                }
                pipeline.sendThrough(view, getRequest("/late-headers-then-stall"), opts).use { response ->
                    val startNanos = System.nanoTime()
                    val failure = expectFailure { response.body.string() }
                    val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
                    assertReadTimeoutFailure(unwrapWireCause<NetworkException>(failure))
                    assertTrue(elapsedMs < 2_500L, "the 500 ms read timeout must cut the 3 s stall, took $elapsedMs ms")
                }
            }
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
                    assertEquals("quiet-ok", response.body.string())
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
                    val source = response.body.source()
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

    /**
     * Per-call timeouts apply only to the call that sets them, leaving concurrent calls with longer
     * bounds and subsequent unbounded calls untouched (TRANSPORT-5).
     */
    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun perCallTimeoutAppliesOnlyToThatCallAndLeavesClientUntouched() {
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                verifyPerCallTimeoutIsolation(view)
            }
        }
    }

    private fun verifyPerCallTimeoutIsolation(view: HttpTransport) {
        val shortArrived = CountDownLatch(1)
        val releaseShort = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse =
                        when (request.target) {
                            "/t5-short" -> {
                                shortArrived.countDown()
                                releaseShort.await(10, TimeUnit.SECONDS)
                                MockResponse.Builder().code(200).body("late-short").build()
                            }
                            "/t5-long" -> {
                                shortArrived.await(5, TimeUnit.SECONDS)
                                Thread.sleep(900L)
                                MockResponse.Builder().code(200).body("long-ok").build()
                            }
                            else -> {
                                Thread.sleep(600L)
                                MockResponse.Builder().code(200).body("unbounded-ok").build()
                            }
                        }
                }
            val pipeline = HttpPipeline.builder(view).build()
            val shortOpts = RequestOptions.builder().timeout(Duration.ofMillis(300)).build()
            val longOpts = RequestOptions.builder().timeout(Duration.ofSeconds(10)).build()
            val shortFuture =
                CompletableFuture.supplyAsync(
                    { expectFailure { pipeline.sendThrough(view, getRequest("/t5-short"), shortOpts).close() } },
                    pool,
                )
            val longFuture =
                CompletableFuture.supplyAsync(
                    {
                        pipeline.sendThrough(view, getRequest("/t5-long"), longOpts).use { r ->
                            assertEquals(200, r.status.code)
                            r.body.string()
                        }
                    },
                    pool,
                )
            val shortFailure = shortFuture.get(10, TimeUnit.SECONDS)
            assertInstanceOf(
                CallTimeoutException::class.java,
                shortFailure,
                "short call must time out, got $shortFailure",
            )
            assertInstanceOf(DeadlineExceededException::class.java, shortFailure.cause)
            assertEquals("long-ok", longFuture.get(10, TimeUnit.SECONDS), "concurrent long call must succeed")
            val after =
                pipeline.sendThrough(view, getRequest("/t5-unbounded")).use { r ->
                    assertEquals(200, r.status.code)
                    r.body.string()
                }
            assertEquals("unbounded-ok", after, "subsequent call with no deadline must keep transport defaults")
        } finally {
            releaseShort.countDown()
            pool.shutdownNow()
        }
    }

    /**
     * A model-valid header rejected by the native client's wire grammar is dropped while valid
     * headers and the body still dispatch through both `execute` and `executeAsync` (TRANSPORT-12).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun nativeRejectedHeaderIsDroppedWhileValidHeadersAndBodyDispatch() {
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                server.enqueue(MockResponse.Builder().code(200).body("ok").build())
                val req =
                    Request.builder()
                        .method(Method.POST)
                        .url(server.url("/t12-drop").toUrl())
                        .addHeader("X-Uni code", "bad-name")
                        .addHeader("X-Good", "kept")
                        .body(RequestBody.create("payload", MediaType.parse("text/plain")))
                        .build()
                HttpPipeline.builder(view).build().sendThrough(view, req).use { resp ->
                    assertEquals(200, resp.status.code)
                    assertEquals("ok", resp.body.string())
                }
                val recorded = requireNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                assertNull(recorded.headers["X-Uni code"], "non-token header name must be dropped")
                assertEquals("kept", recorded.headers["X-Good"], "valid header must survive")
                assertEquals("payload", recorded.body?.utf8(), "request body must survive")
            }
        }
    }

    /**
     * Closing an unmanaged (BYO) transport leaves the underlying caller-supplied client usable,
     * while closing a managed transport completes cleanly (TRANSPORT-15).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun closeLeavesUnmanagedClientUsable() {
        val managed = managedTransport()
        server.enqueue(MockResponse.Builder().code(200).body("managed").build())
        managed.execute(getRequest("/t15-managed"), Call.NONE).use { resp ->
            assertEquals(200, resp.status.code)
            assertEquals("managed", resp.body.string())
        }
        managed.close()

        val unmanaged = unmanagedClientTransport()
        server.enqueue(MockResponse.Builder().code(200).body("before").build())
        unmanaged.execute(getRequest("/t15-before"), Call.NONE).use { resp ->
            assertEquals(200, resp.status.code)
            assertEquals("before", resp.body.string())
        }
        unmanaged.close()
        for (view in transportViews(unmanaged)) {
            server.enqueue(MockResponse.Builder().code(200).body("after").build())
            HttpPipeline.builder(view).build().sendThrough(view, getRequest("/t15-after")).use { resp ->
                assertEquals(200, resp.status.code)
                assertEquals("after", resp.body.string())
            }
        }
    }

    /**
     * Calling `close()` repeatedly is idempotent and preserves a pre-existing thread interrupt flag
     * on both managed and unmanaged transports (TRANSPORT-16).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun closeIsIdempotentAndPreservesInterruptFlag() {
        for (factory in listOf({ managedTransport() }, { unmanagedClientTransport() })) {
            val transport = factory()
            server.enqueue(MockResponse.Builder().code(200).body("warm").build())
            transport.execute(getRequest("/t16-warm"), Call.NONE).use { assertEquals(200, it.status.code) }
            Thread.currentThread().interrupt()
            try {
                repeat(3) { attempt ->
                    transport.close()
                    assertTrue(
                        Thread.currentThread().isInterrupted,
                        "close() call ${attempt + 1} must not clear the calling thread's interrupt flag",
                    )
                }
            } finally {
                Thread.interrupted()
            }
        }
    }

    /**
     * A single-use request body writes at most once, and a failed write (including one that closes
     * its own sink before throwing) fails the send rather than completing the request (TRANSPORT-17).
     */
    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun singleUseBodyWritesAtMostOnceAndFailedWriteNeverCompletesRequest() {
        val lastOnceBody = AtomicReference<ByteArray?>()
        val failDispatches = AtomicInteger(0)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (request.target == "/t17-once") {
                        lastOnceBody.set(request.body?.toByteArray())
                        return MockResponse.Builder().code(200).body("ok").build()
                    }
                    if (request.target == "/t17-fail") {
                        failDispatches.incrementAndGet()
                    }
                    return MockResponse.Builder().code(200).body("must-not-succeed").build()
                }
            }
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                verifySingleUseBodyWritesOnce(view, lastOnceBody)
                verifyFailedWriteAfterSinkCloseNeverCompletes(view, failDispatches)
            }
        }
    }

    private fun verifySingleUseBodyWritesOnce(
        view: HttpTransport,
        lastOnceBody: AtomicReference<ByteArray?>,
    ) {
        lastOnceBody.set(null)
        val payload = ByteArray(8 * 1024) { i -> (i and 0xFF).toByte() }
        val writes = AtomicInteger(0)
        val singleUse =
            object : RequestBody() {
                override fun mediaType(): MediaType = MediaType.parse("application/octet-stream")

                override fun contentLength(): Long = payload.size.toLong()

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: SdkBufferedSink) {
                    check(writes.incrementAndGet() == 1) { "single-use body written more than once" }
                    sink.write(payload)
                    sink.flush()
                }
            }
        val req = postRequest("/t17-once", singleUse)
        HttpPipeline.builder(view).build().sendThrough(view, req).use { resp ->
            assertEquals(200, resp.status.code)
            assertEquals("ok", resp.body.string())
        }
        assertEquals(1, writes.get(), "single-use body must be written exactly once")
        assertArrayEquals(payload, lastOnceBody.get(), "single-use body bytes must match")
    }

    private fun verifyFailedWriteAfterSinkCloseNeverCompletes(
        view: HttpTransport,
        failDispatches: AtomicInteger,
    ) {
        failDispatches.set(0)
        val failWrites = AtomicInteger(0)
        val closeThenFail =
            object : RequestBody() {
                override fun mediaType(): MediaType = MediaType.parse("application/octet-stream")

                override fun contentLength(): Long = -1L

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: SdkBufferedSink) {
                    failWrites.incrementAndGet()
                    sink.write(ByteArray(8 * 1024))
                    sink.close()
                    // Give an unshielded close time to terminate the chunked request on the wire
                    // before the failure is thrown (TRANSPORT-17).
                    Thread.sleep(200L)
                    throw IOException("failed after closing sink")
                }
            }
        val failReq = postRequest("/t17-fail", closeThenFail)
        val noRetry = HttpPipeline.builder(view).install(Retry.builder().maxRetries(0).build()).build()
        val failure = expectFailure { noRetry.sendThrough(view, failReq).close() }
        assertInstanceOf(TransportException::class.java, failure, "failed write must not succeed, got $failure")
        assertEquals(1, failWrites.get(), "failed single-use body must not be rewritten")
        assertEquals(0, failDispatches.get(), "server must never dispatch a complete request for a failed write")
    }

    /**
     * A non-I/O exception thrown by a replayable body's `writeTo` (at 10 B and 70,000 B, blocking
     * and async) reaches the caller unchanged after a single attempt (TRANSPORT-18).
     */
    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun bodyWriteRuntimeExceptionPropagatesUnchangedAndIsNotRetried() {
        server.dispatcher = okDispatcher("ok")
        managedTransport().use { transport ->
            for (size in listOf(10, 70_000)) {
                for (view in transportViews(transport)) {
                    val boom = IllegalStateException("serializer bug at $size")
                    val attempts = AtomicInteger(0)
                    val body =
                        replayableBody(size.toLong()) { sink ->
                            attempts.incrementAndGet()
                            sink.write(ByteArray(size / 2))
                            sink.flush()
                            throw boom
                        }
                    val retry = Retry.builder().maxRetries(2).baseDelay(Duration.ofMillis(1)).build()
                    val pipeline = HttpPipeline.builder(view).install(retry).build()
                    val req = postRequest("/t18-bug-$size", body)
                    val thrown = expectFailure { pipeline.sendThrough(view, req).close() }
                    assertSame(boom, thrown, "size=$size: runtime exception must propagate unchanged, got $thrown")
                    assertEquals(1, attempts.get(), "size=$size: non-IO body failure must not be retried")
                }
            }
        }
    }

    /**
     * A transient [IOException] thrown by a replayable body's `writeTo` (at 10 B and 70,000 B,
     * blocking and async) is retried by the pipeline and succeeds on the next attempt (TRANSPORT-18).
     */
    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun bodyWriteIoExceptionIsRetriedAtSmallAndLargeSizes() {
        val lastSize = AtomicLong(0L)
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    lastSize.set(request.bodySize)
                    return MockResponse.Builder().code(200).body("ok").build()
                }
            }
        managedTransport().use { transport ->
            for (size in listOf(10, 70_000)) {
                for (view in transportViews(transport)) {
                    val attempts = AtomicInteger(0)
                    val body =
                        replayableBody(size.toLong()) { sink ->
                            if (attempts.incrementAndGet() == 1) {
                                sink.write(ByteArray(size / 2))
                                sink.flush()
                                throw IOException("transient body write error")
                            }
                            sink.write(ByteArray(size) { 0x5A })
                            sink.flush()
                        }
                    val retry = Retry.builder().maxRetries(2).baseDelay(Duration.ofMillis(1)).build()
                    val pipeline = HttpPipeline.builder(view).install(retry).build()
                    pipeline.sendThrough(view, postRequest("/t18-io-$size", body)).use { resp ->
                        assertEquals(200, resp.status.code)
                        assertEquals("ok", resp.body.string())
                    }
                    assertEquals(2, attempts.get(), "size=$size: transient body IOException must retry")
                    assertEquals(size.toLong(), lastSize.get(), "size=$size: retry must deliver full body")
                }
            }
        }
    }

    /**
     * A known-length body writing fewer or more bytes than declared fails with a non-retryable
     * transport failure after one attempt at both small and large sizes (TRANSPORT-18).
     */
    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun knownLengthMismatchIsNonRetryableAtSmallAndLargeSizes() {
        server.dispatcher = okDispatcher("must-not-succeed")
        val cases = listOf(10L to 5, 10L to 20, (100L * 1024L) to 50_000, (100L * 1024L) to 150_000)
        managedTransport().use { transport ->
            for ((declared, actual) in cases) {
                for (view in transportViews(transport)) {
                    val attempts = AtomicInteger(0)
                    val body =
                        replayableBody(declared) { sink ->
                            attempts.incrementAndGet()
                            sink.write(ByteArray(actual))
                            sink.flush()
                        }
                    val retry = Retry.builder().maxRetries(2).baseDelay(Duration.ofMillis(1)).build()
                    val pipeline = HttpPipeline.builder(view).install(retry).build()
                    val failure = expectFailure { pipeline.sendThrough(view, postRequest("/t18-len", body)).close() }
                    val transportEx =
                        assertInstanceOf(
                            TransportException::class.java,
                            failure,
                            "declared=$declared actual=$actual: expected TransportException, got $failure",
                        )
                    assertFalse(
                        transportEx.isRetryable,
                        "declared=$declared actual=$actual: length mismatch must not be retryable",
                    )
                    val wire = unwrapWireCause<NetworkException>(transportEx)
                    assertFalse(wire.isRetryable, "declared=$declared actual=$actual: wire cause must be final")
                    assertEquals(1, attempts.get(), "declared=$declared actual=$actual: must not retry")
                }
            }
        }
    }

    /**
     * A streamed body failing after writing 100,000 bytes with a [ConnectException] or a nested
     * refused send reports `mayHaveReachedServer = true`, and an [IOException] wrapping a final
     * [NetworkException] is sent once without retry (TRANSPORT-18).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun streamedBodyFailureAfterWritingReportsMayHaveReachedServerAndHonoursFinalCause() {
        server.dispatcher = okDispatcher("ok")
        val deadPort = closedLoopbackPort()
        managedTransport().use { transport ->
            managedTransport().use { nestedTransport ->
                for (view in transportViews(transport)) {
                    verifyStreamedConnectAndNestedRefusal(view, nestedTransport, deadPort)
                    verifyStreamedFinalCauseNotRetried(view)
                }
            }
        }
    }

    private fun verifyStreamedConnectAndNestedRefusal(
        view: HttpTransport,
        nestedTransport: HttpTransport,
        deadPort: Int,
    ) {
        val noRetry = HttpPipeline.builder(view).install(Retry.builder().maxRetries(0).build()).build()
        val connectBody =
            replayableBody(200_000L) { sink ->
                sink.write(ByteArray(100_000))
                sink.flush()
                throw ConnectException("connect refused after writing")
            }
        val connectReq = postRequest("/t18-connect", connectBody)
        val connectFailure = expectFailure { noRetry.sendThrough(view, connectReq).close() }
        val connectEx =
            assertInstanceOf(
                TransportException::class.java,
                connectFailure,
                "expected TransportException for streamed connect failure, got $connectFailure",
            )
        assertTrue(connectEx.mayHaveReachedServer, "ConnectException after 100,000 bytes may have reached server")
        assertTrue(unwrapWireCause<NetworkException>(connectEx).mayHaveReachedServer)

        val nestedPipeline =
            HttpPipeline.builder(nestedTransport).install(Retry.builder().maxRetries(0).build()).build()
        val nestedBody =
            replayableBody(200_000L) { sink ->
                sink.write(ByteArray(100_000))
                sink.flush()
                nestedPipeline.send(Request.builder().get().url(URL("http://127.0.0.1:$deadPort/dead")).build())
                    .close()
            }
        val nestedFailure = expectFailure { noRetry.sendThrough(view, postRequest("/t18-nested", nestedBody)).close() }
        val nestedEx =
            assertInstanceOf(
                TransportException::class.java,
                nestedFailure,
                "expected TransportException for nested refusal, got $nestedFailure",
            )
        assertTrue(nestedEx.mayHaveReachedServer, "nested refused send after 100,000 bytes may have reached server")
        assertTrue(unwrapWireCause<NetworkException>(nestedEx).mayHaveReachedServer)
    }

    private fun verifyStreamedFinalCauseNotRetried(view: HttpTransport) {
        val attempts = AtomicInteger(0)
        val finalBody =
            replayableBody(200_000L) { sink ->
                attempts.incrementAndGet()
                sink.write(ByteArray(100_000))
                sink.flush()
                throw IOException(
                    "outer",
                    NetworkException("final cause", isRetryable = false, mayHaveReachedServer = false),
                )
            }
        val retry = Retry.builder().maxRetries(2).baseDelay(Duration.ofMillis(1)).build()
        val pipeline = HttpPipeline.builder(view).install(retry).build()
        val finalFailure = expectFailure { pipeline.sendThrough(view, postRequest("/t18-final", finalBody)).close() }
        val finalEx =
            assertInstanceOf(
                TransportException::class.java,
                finalFailure,
                "expected TransportException for final cause, got $finalFailure",
            )
        assertFalse(finalEx.isRetryable, "IOException over final NetworkException must not be retryable")
        assertTrue(finalEx.mayHaveReachedServer, "failure after writing 100,000 bytes may have reached server")
        assertEquals(1, attempts.get(), "IOException over final NetworkException must be sent once")
    }

    /**
     * A connection refused failure surfaces directly from `execute` and `executeAsync` as a
     * retryable [NetworkException] with `mayHaveReachedServer = false` (TRANSPORT-20).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun connectionRefusedSurfacesAsRetryableNotReachedNetworkException() {
        val deadPort = closedLoopbackPort()
        val req = Request.builder().method(Method.GET).url(URL("http://127.0.0.1:$deadPort/dead")).build()
        managedTransport().use { transport ->
            val syncFailure = expectFailure { transport.execute(req, Call.NONE).close() }
            val syncNet =
                assertInstanceOf(
                    NetworkException::class.java,
                    syncFailure,
                    "refused execute must throw NetworkException, got $syncFailure",
                )
            assertTrue(syncNet.isRetryable, "refused connection must be retryable")
            assertFalse(syncNet.mayHaveReachedServer, "refused connection never reached server")

            if (isNonBlockingTransport) {
                val stage = requireNotNull(transport.executeAsync(req, Call.NONE))
                val asyncFailure = catchFutureFailure(stage.toCompletableFuture())
                val asyncNet =
                    assertInstanceOf(
                        NetworkException::class.java,
                        asyncFailure,
                        "refused executeAsync must fail with NetworkException, got $asyncFailure",
                    )
                assertTrue(asyncNet.isRetryable, "async refused connection must be retryable")
                assertFalse(asyncNet.mayHaveReachedServer, "async refused connection never reached server")
            }

            for (view in transportViews(transport)) {
                val noRetry = HttpPipeline.builder(view).install(Retry.builder().maxRetries(0).build()).build()
                val pipedFailure = expectFailure { noRetry.sendThrough(view, req).close() }
                val piped =
                    assertInstanceOf(
                        TransportException::class.java,
                        pipedFailure,
                        "refused pipeline send must throw TransportException, got $pipedFailure",
                    )
                assertTrue(piped.isRetryable)
                assertFalse(piped.mayHaveReachedServer)
            }
        }
    }

    /**
     * Non-standard vendor status codes (499, 520, 530) surface faithfully with readable and
     * closeable bodies (TRANSPORT-24).
     */
    @Test
    @Timeout(value = 15, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun nonStandardStatusCodesSurfaceFaithfullyWithReadableAndCloseableBody() {
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                val noRetry = HttpPipeline.builder(view).install(Retry.builder().maxRetries(0).build()).build()
                for (code in listOf(499, 520, 530)) {
                    server.enqueue(MockResponse.Builder().code(code).body("vendor-$code").build())
                    noRetry.sendThrough(view, getRequest("/t24-$code")).use { response ->
                        assertEquals(code, response.status.code, "vendor status $code must surface faithfully")
                        assertEquals("vendor-$code", response.body.string())
                    }
                }
                server.enqueue(MockResponse.Builder().code(200).body("after-vendor").build())
                noRetry.sendThrough(view, getRequest("/t24-after")).use { response ->
                    assertEquals(200, response.status.code)
                    assertEquals("after-vendor", response.body.string())
                }
            }
        }
    }

    /**
     * Response bodies stream lazily (headers return before the server finishes writing), multi-MiB
     * bodies round-trip byte-for-byte, and closing releases the connection (TRANSPORT-25).
     */
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun responseBodyStreamsLazilyAndCloseReleasesConnection() {
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                verifyLazyResponseBodyStreaming(view)
                verifyLargeBodyRoundTripAndEarlyClose(view)
            }
        }
    }

    private fun verifyLazyResponseBodyStreaming(view: HttpTransport) {
        val releaseTail = CountDownLatch(1)
        val tailWritten = AtomicBoolean(false)
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(200)
                    .body(
                        object : MockResponseBody {
                            override val contentLength: Long = 23L

                            override fun writeTo(sink: BufferedSink) {
                                sink.writeUtf8("first-chunk")
                                sink.flush()
                                releaseTail.await(2, TimeUnit.SECONDS)
                                tailWritten.set(true)
                                sink.writeUtf8("second-chunk")
                                sink.flush()
                            }
                        },
                    )
                    .build(),
            )
            HttpPipeline.builder(view).build().sendThrough(view, getRequest("/t25-lazy")).use { response ->
                assertEquals(200, response.status.code)
                assertFalse(tailWritten.get(), "response must return lazily before server finishes body")
                val source = response.body.source()
                val scratch = Io.provider.buffer()
                val head = StringBuilder()
                while (head.length < "first-chunk".length) {
                    val n = source.read(scratch, 64L)
                    assertTrue(n > 0L, "expected first chunk before EOF")
                    head.append(scratch.readUtf8())
                }
                assertEquals("first-chunk", head.toString())
                assertFalse(tailWritten.get(), "first chunk must arrive before tail is released")
                releaseTail.countDown()
                assertEquals("second-chunk", source.readUtf8())
            }
        } finally {
            releaseTail.countDown()
        }
    }

    private fun verifyLargeBodyRoundTripAndEarlyClose(view: HttpTransport) {
        val large = ByteArray(2 * 1024 * 1024) { i -> ((i * 31) and 0xFF).toByte() }
        server.enqueue(MockResponse.Builder().code(200).body(okio.Buffer().write(large)).build())
        server.enqueue(MockResponse.Builder().code(200).body("reused").build())
        val pipeline = HttpPipeline.builder(view).build()
        pipeline.sendThrough(view, getRequest("/t25-large")).use { response ->
            assertEquals(200, response.status.code)
            assertArrayEquals(large, response.body.bytes(), "2 MiB response must round-trip byte-for-byte")
        }
        pipeline.sendThrough(view, getRequest("/t25-reused")).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("reused", response.body.string())
        }

        // Closing without reading the body must release the connection promptly.
        server.enqueue(MockResponse.Builder().code(200).body(okio.Buffer().write(ByteArray(256 * 1024))).build())
        server.enqueue(MockResponse.Builder().code(200).body("after-early-close").build())
        pipeline.sendThrough(view, getRequest("/t25-early-close")).close()
        pipeline.sendThrough(view, getRequest("/t25-after-early")).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("after-early-close", response.body.string())
        }
    }

    /**
     * A `503 Service Unavailable` response carrying `Retry-After: 0` is returned without a native
     * re-send on both managed and BYO transports (TRANSPORT-2, TRANSPORT-35).
     */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun serviceUnavailableWithZeroRetryAfterIsNotNativelyResent() {
        for (factory in listOf({ managedTransport() }, { unmanagedClientTransport() })) {
            factory().use { transport ->
                for (view in transportViews(transport)) {
                    val calls = AtomicInteger(0)
                    server.dispatcher =
                        object : Dispatcher() {
                            override fun dispatch(request: RecordedRequest): MockResponse =
                                if (calls.incrementAndGet() == 1) {
                                    MockResponse.Builder()
                                        .code(503)
                                        .addHeader("Retry-After", "0")
                                        .body("busy")
                                        .build()
                                } else {
                                    MockResponse.Builder().code(200).body("unexpected-retry").build()
                                }
                        }
                    val req =
                        Request.builder()
                            .method(Method.POST)
                            .url(server.url("/t2-503").toUrl())
                            .body(RequestBody.create("payload", MediaType.parse("text/plain")))
                            .build()
                    val response =
                        if (!view.isNonBlocking()) {
                            view.execute(req, Call.NONE)
                        } else {
                            requireNotNull(view.executeAsync(req, Call.NONE))
                                .toCompletableFuture()
                                .get(ASYNC_FAILSAFE_SECONDS, TimeUnit.SECONDS)
                        }
                    response.use { r ->
                        assertEquals(503, r.status.code, "503 + Retry-After: 0 must not be natively resent")
                        assertEquals("0", r.headers.get("Retry-After"))
                        assertEquals("busy", r.body.string())
                    }
                    assertEquals(1, calls.get(), "server must receive exactly one request")
                }
            }
        }
    }

    /**
     * Raw-socket UTF-8 obs-text (`C3 A9`, `Location: /là`, `Link: </là>`) and HTTP/1.1 obs-fold
     * continuations (with and without URLs, folded straight after `:`, and folded `Content-Type`
     * charset) agree across transports once whitespace runs are collapsed to one space
     * (TRANSPORT-40).
     */
    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun rawSocketUtf8AndFoldedHeadersAgreeAcrossTransports() {
        RawScriptedHttpServer(::rawHeaderParityResponse).use { rawServer ->
            managedTransport().use { transport ->
                for (view in transportViews(transport)) {
                    verifyRawHeadersAndFoldedLocation(rawServer, view)
                }
                val syncPipeline = HttpPipeline.builder(syncOnlyView(transport)).build()
                rawServer.recordedTargets.clear()
                val linkReq = Request.builder().method(Method.GET).url(rawServer.url("/utf8-link")).build()
                val strategy = LinkHeaderPaginationStrategy<String>({ r -> listOf(r.body.string()) })
                val items = Paginator(syncPipeline, linkReq, strategy).stream().collect(Collectors.toList())
                assertEquals(listOf("page-1", "arrived"), items, "UTF-8 Link header must follow /là")
                assertTrue(
                    rawServer.recordedTargets.any { it.equals("/l%C3%A0", ignoreCase = true) },
                    "expected follow-up request to /l%C3%A0, got ${rawServer.recordedTargets}",
                )
            }
        }
    }

    /**
     * Without [Decompression], an SDK-managed transport must not ask for a content coding other
     * than `identity` and must deliver raw gzip bytes with `Content-Encoding: gzip` intact
     * (TRANSPORT-39). With [Decompression.INSTANCE] installed, the same transport negotiates and
     * inflates gzip cleanly, strips `Content-Encoding`/`Content-Length`, and hands back the
     * original request without the injected `Accept-Encoding` header (PLUG-19).
     */
    @Test
    @Timeout(value = 25, unit = TimeUnit.SECONDS, threadMode = SEPARATE_THREAD)
    public fun gzipResponsesStayRawWithoutDecompressionAndInflateWithPlugin() {
        val plaintext = "gzip parity payload across transports ".repeat(32)
        val compressed = gzipBytes(plaintext.toByteArray(Charsets.UTF_8))
        server.dispatcher =
            object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    MockResponse.Builder()
                        .code(200)
                        .addHeader("Content-Type", "text/plain; charset=utf-8")
                        .addHeader("Content-Encoding", "gzip")
                        .body(Buffer().write(compressed))
                        .build()
            }
        managedTransport().use { transport ->
            for (view in transportViews(transport)) {
                val rawPipeline = HttpPipeline.builder(view).build()
                val rawReq = Request.builder().method(Method.GET).url(server.url("/gzip-raw").toUrl()).build()
                rawPipeline.sendThrough(view, rawReq).use { response ->
                    assertEquals(200, response.status.code)
                    assertEquals(
                        "gzip",
                        response.headers.get("Content-Encoding"),
                        "Content-Encoding: gzip must remain untouched without Decompression",
                    )
                    assertArrayEquals(
                        compressed,
                        response.body.bytes(),
                        "response body must stay raw gzip bytes without Decompression",
                    )
                }
                val recordedRaw = server.takeRequest(ASYNC_FAILSAFE_SECONDS, TimeUnit.SECONDS)
                assertNotNull(recordedRaw, "raw gzip request must reach server")
                val rawAccept = recordedRaw!!.headers["Accept-Encoding"]
                assertTrue(
                    rawAccept == null || rawAccept.equals("identity", ignoreCase = true),
                    "managed transport must not ask for gzip/deflate without Decompression, got '$rawAccept'",
                )

                val decompressPipeline = HttpPipeline.builder(view).install(Decompression.INSTANCE).build()
                val decReq = Request.builder().method(Method.GET).url(server.url("/gzip-inflated").toUrl()).build()
                decompressPipeline.sendThrough(view, decReq).use { response ->
                    assertEquals(200, response.status.code)
                    assertNull(response.headers.get("Content-Encoding"), "Decompression must strip Content-Encoding")
                    assertNull(response.headers.get("Content-Length"), "Decompression must strip Content-Length")
                    assertNull(
                        response.request.headers.get("Accept-Encoding"),
                        "Decompression must restore original request without injected Accept-Encoding",
                    )
                    assertEquals(plaintext, response.body.string(), "Decompression must inflate gzip payload")
                }
                val recordedDec = server.takeRequest(ASYNC_FAILSAFE_SECONDS, TimeUnit.SECONDS)
                assertNotNull(recordedDec, "decompressed gzip request must reach server")
                val decAccept = recordedDec!!.headers["Accept-Encoding"]
                assertNotNull(decAccept, "Decompression must send Accept-Encoding")
                assertTrue(
                    decAccept!!.contains("gzip", ignoreCase = true),
                    "Decompression must advertise gzip in Accept-Encoding, got '$decAccept'",
                )
            }
        }
    }

    private fun gzipBytes(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    private fun verifyRawHeadersAndFoldedLocation(
        rawServer: RawScriptedHttpServer,
        view: HttpTransport,
    ) {
        val pipeline = HttpPipeline.builder(view).build()
        val rawReq = Request.builder().method(Method.GET).url(rawServer.url("/raw-headers")).build()
        pipeline.sendThrough(view, rawReq).use { response ->
            assertEquals(200, response.status.code)
            assertEquals("café", response.headers.get("X-Utf8"), "C3 A9 octets must decode as UTF-8")
            assertEquals("a b", collapseOws(response.headers.get("X-Fold")))
            assertEquals(
                "one http://h/x: two",
                collapseOws(response.headers.get("X-Url")),
                "folded URL must not gain a space after colon",
            )
            assertEquals("value", response.headers.get("X-After-Colon"), "fold after colon must trim OWS")
            assertEquals(Charsets.ISO_8859_1, response.body.mediaType()?.charset)
            assertEquals("café", response.body.string(), "body must decode using folded Content-Type charset")
        }

        // Direct read of Location folded straight after colon has no leading space, and Redirect follows it.
        val foldLocReq = Request.builder().method(Method.GET).url(rawServer.url("/fold-location")).build()
        val noRedirectPipeline =
            HttpPipeline.builder(view).remove(org.dexpace.sdk.core.http.pipeline.plugins.Redirect.ID).build()
        noRedirectPipeline.sendThrough(view, foldLocReq).use { raw302 ->
            assertEquals(302, raw302.status.code)
            assertEquals("/dest-after-colon", raw302.headers.get("Location"))
        }
        pipeline.sendThrough(view, foldLocReq).use { followed ->
            assertEquals(200, followed.status.code)
            assertEquals("reached-folded", followed.body.string())
        }

        // Raw UTF-8 Location: /là followed by Redirect hits /l%C3%A0.
        rawServer.recordedTargets.clear()
        val utf8LocReq = Request.builder().method(Method.GET).url(rawServer.url("/utf8-location")).build()
        pipeline.sendThrough(view, utf8LocReq).use { followed ->
            assertEquals(200, followed.status.code)
            assertEquals("arrived", followed.body.string())
        }
        assertTrue(
            rawServer.recordedTargets.any { it.equals("/l%C3%A0", ignoreCase = true) },
            "UTF-8 Location must resolve to /l%C3%A0, got ${rawServer.recordedTargets}",
        )
    }

    private fun rawHeaderParityResponse(target: String): ByteArray =
        when {
            target == "/raw-headers" -> {
                val isoBody = "caf".toByteArray(Charsets.US_ASCII) + byteArrayOf(0xE9.toByte())
                val rest =
                    "\r\nX-Fold: a\r\n b\r\n" +
                        "X-Url: one\r\n  http://h/x: two\r\n" +
                        "X-After-Colon:\r\n value\r\n" +
                        "Content-Type: text/plain;\r\n charset=ISO-8859-1\r\n" +
                        "Content-Length: ${isoBody.size}\r\n" +
                        "Connection: close\r\n\r\n"
                rawBytes(
                    "HTTP/1.1 200 OK\r\nX-Utf8: caf".toByteArray(Charsets.US_ASCII),
                    byteArrayOf(0xC3.toByte(), 0xA9.toByte()),
                    rest.toByteArray(Charsets.US_ASCII),
                    isoBody,
                )
            }
            target == "/fold-location" -> {
                val raw =
                    "HTTP/1.1 302 Found\r\n" +
                        "Location:\r\n /dest-after-colon\r\n" +
                        "Content-Length: 0\r\n" +
                        "Connection: close\r\n\r\n"
                raw.toByteArray(Charsets.US_ASCII)
            }
            target == "/dest-after-colon" ->
                "HTTP/1.1 200 OK\r\nContent-Length: 14\r\nConnection: close\r\n\r\nreached-folded"
                    .toByteArray(Charsets.US_ASCII)
            target == "/utf8-location" ->
                rawBytes(
                    "HTTP/1.1 302 Found\r\nLocation: /l".toByteArray(Charsets.US_ASCII),
                    byteArrayOf(0xC3.toByte(), 0xA0.toByte()),
                    "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII),
                )
            target == "/utf8-link" ->
                rawBytes(
                    "HTTP/1.1 200 OK\r\nLink: </l".toByteArray(Charsets.US_ASCII),
                    byteArrayOf(0xC3.toByte(), 0xA0.toByte()),
                    ">; rel=\"next\"\r\nContent-Length: 6\r\nConnection: close\r\n\r\npage-1"
                        .toByteArray(Charsets.US_ASCII),
                )
            target.equals("/l%C3%A0", ignoreCase = true) ->
                "HTTP/1.1 200 OK\r\nContent-Length: 7\r\nConnection: close\r\n\r\narrived"
                    .toByteArray(Charsets.US_ASCII)
            else ->
                "HTTP/1.1 404 Not Found\r\nContent-Length: 9\r\nConnection: close\r\n\r\nwrong-url"
                    .toByteArray(Charsets.US_ASCII)
        }

    private fun collapseOws(value: String?): String? = value?.replace(OWS_RUN_REGEX, " ")

    private fun rawBytes(vararg chunks: ByteArray): ByteArray =
        ByteArrayOutputStream().apply { chunks.forEach { write(it) } }.toByteArray()

    private fun okDispatcher(body: String): Dispatcher =
        object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse.Builder().code(200).body(body).build()
        }

    private fun postRequest(
        path: String,
        body: RequestBody,
    ): Request =
        Request.builder()
            .method(Method.POST)
            .url(server.url(path).toUrl())
            .body(body)
            .build()

    private fun replayableBody(
        declaredLength: Long,
        onWrite: (SdkBufferedSink) -> Unit,
    ): RequestBody =
        object : RequestBody() {
            override fun mediaType(): MediaType = MediaType.parse("application/octet-stream")

            override fun contentLength(): Long = declaredLength

            override fun isReplayable(): Boolean = true

            override fun writeTo(sink: SdkBufferedSink) = onWrite(sink)
        }

    private fun closedLoopbackPort(): Int = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }

    /** Loopback HTTP/1.1 server writing exact raw response bytes per request target. */
    private class RawScriptedHttpServer(
        private val responder: (String) -> ByteArray,
    ) : AutoCloseable {
        private val serverSocket = ServerSocket(0, 16, InetAddress.getLoopbackAddress())
        val recordedTargets: MutableList<String> = CopyOnWriteArrayList()
        private val acceptThread: Thread =
            Thread({ acceptLoop() }, "contract-raw-http-server").apply {
                isDaemon = true
                start()
            }

        fun url(path: String): URL = URL("http://127.0.0.1:${serverSocket.localPort}$path")

        private fun acceptLoop() {
            while (!serverSocket.isClosed) {
                val socket =
                    try {
                        serverSocket.accept()
                    } catch (_: IOException) {
                        return
                    }
                try {
                    socket.use { conn ->
                        val target = readRequestTargetAndDrainHead(conn.getInputStream()) ?: return@use
                        recordedTargets.add(target)
                        val responseBytes = responder(target)
                        conn.getOutputStream().apply {
                            write(responseBytes)
                            flush()
                        }
                    }
                } catch (_: IOException) {
                    // Ignore client disconnect during teardown.
                }
            }
        }

        private fun readRequestTargetAndDrainHead(input: java.io.InputStream): String? {
            val head = ByteArrayOutputStream()
            var state = 0
            while (state < 4) {
                val b = input.read()
                if (b == -1) {
                    return null
                }
                head.write(b)
                state =
                    when {
                        (state == 0 || state == 2) && b == '\r'.code -> state + 1
                        (state == 1 || state == 3) && b == '\n'.code -> state + 1
                        b == '\r'.code -> 1
                        else -> 0
                    }
            }
            val firstLine = head.toString("ISO-8859-1").substringBefore("\r\n")
            val parts = firstLine.split(' ')
            return if (parts.size >= 2) parts[1] else null
        }

        override fun close() {
            try {
                serverSocket.close()
            } catch (_: IOException) {
                // Ignore close failures on teardown.
            }
            acceptThread.join(TimeUnit.SECONDS.toMillis(5))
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

/** Matches one or more HTTP optional-whitespace characters (SP or HTAB). */
private val OWS_RUN_REGEX: Regex = Regex("[ \t]+")
