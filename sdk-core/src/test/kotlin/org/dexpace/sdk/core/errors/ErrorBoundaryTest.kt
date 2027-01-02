/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.auth.TokenRequest
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.wireFailure
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.TestExecutors
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.ParsedResponse
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.decode
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.security.cert.CertificateException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLHandshakeException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Verifies every caller exit and every SPI entry across the wire-to-caller error boundary
 * (blocking and async), made-up deadline/cancel IOExceptions, close-suppression ordering, SPI
 * IOException preservation, redirect protocol refusals, and nested retryability preservation.
 */
class ErrorBoundaryTest {
    private val sampleReq = Request.builder().method(Method.GET).url("https://api.example.com/items").build()
    private val direct = Executor { it.run() }

    private enum class FailureKind {
        WIRE_FAIL,
        CALL_DEADLINE,
        INTERNAL_CANCEL,
        THREAD_INTERRUPT,
    }

    @Test
    fun `every pipeline and sender exit converts wire IOExceptions to SdkException across blocking and async`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val exits = listOf("fast-path-1", "fast-path-2", "full-engine", "sender-default", "side-sender")
            for (exit in exits) {
                for (kind in FailureKind.values()) {
                    assertExitBehavior(exit, kind, async = false, pool = pool)
                    assertExitBehavior(exit, kind, async = true, pool = pool)
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun assertExitBehavior(
        exit: String,
        kind: FailureKind,
        async: Boolean,
        pool: Executor,
    ) {
        val clock = ManualClock()
        val label = "exit=$exit, kind=$kind, async=$async"
        val transport = HttpTransport { _, call -> throw failureForKind(kind, clock, call) }
        val opts =
            if (kind == FailureKind.CALL_DEADLINE) {
                RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
            } else {
                RequestOptions.EMPTY
            }

        val failure =
            try {
                invokeExit(exit, transport, clock, opts, async, pool)
            } finally {
                Thread.interrupted()
            }

        when (kind) {
            FailureKind.WIRE_FAIL -> {
                val ex = assertIs<TransportException>(failure, label)
                assertIs<IOException>(ex.cause, label)
            }
            FailureKind.CALL_DEADLINE -> {
                val ex = assertIs<CallTimeoutException>(failure, label)
                assertIs<DeadlineExceededException>(ex.cause, label)
            }
            FailureKind.INTERNAL_CANCEL -> {
                if ((exit == "fast-path-1" && !async) || exit == "sender-default") {
                    assertIs<TransportException>(failure, label)
                } else {
                    val ex = assertIs<CallCancelledException>(failure, label)
                    assertIs<InterruptedIOException>(ex.cause, label)
                }
            }
            FailureKind.THREAD_INTERRUPT -> {
                if (!async) {
                    val ex = assertIs<CallCancelledException>(failure, label)
                    assertIs<InterruptedIOException>(ex.cause, label)
                } else if (exit == "sender-default") {
                    assertIs<SdkException>(failure, label)
                } else {
                    assertIs<TransportException>(failure, label)
                }
            }
        }
    }

    private fun failureForKind(
        kind: FailureKind,
        clock: ManualClock,
        call: Call,
    ): IOException =
        when (kind) {
            FailureKind.WIRE_FAIL -> IOException("wire-down")
            FailureKind.CALL_DEADLINE -> {
                clock.advance(Duration.ofSeconds(5))
                SocketTimeoutException("timed out")
            }
            FailureKind.INTERNAL_CANCEL -> {
                call.cancel(byDeadline = false)
                IOException("aborted")
            }
            FailureKind.THREAD_INTERRUPT -> {
                Thread.currentThread().interrupt()
                IOException("interrupted-io")
            }
        }

    private fun invokeExit(
        exit: String,
        transport: HttpTransport,
        clock: ManualClock,
        opts: RequestOptions,
        async: Boolean,
        pool: Executor,
    ): Throwable {
        val exec = if (exit == "fast-path-1" || exit == "fast-path-2") pool else direct
        val sender: Sender =
            when (exit) {
                "fast-path-1" ->
                    HttpPipeline.emptyBuilder(transport).clock(clock).executor(exec).build()
                "fast-path-2" ->
                    HttpPipeline.emptyBuilder(transport).clock(clock).executor(exec).addEventSink(noopSink()).build()
                "full-engine" ->
                    HttpPipeline.builder(transport)
                        .clock(clock)
                        .executor(exec)
                        .remove(Retry.ID)
                        .onRequest(Position.CALL) { req, _ -> req }
                        .build()
                "sender-default" -> {
                    val inner = HttpPipeline.emptyBuilder(transport).clock(clock).build()
                    Sender { r, o -> inner.send(r, o) }
                }
                "side-sender" -> captureSideSender(transport, clock, exec)
                else -> error("unknown exit: $exit")
            }
        return if (!async) {
            assertFailsWith<Throwable> { sender.send(sampleReq, opts) }
        } else {
            val future = sender.sendAsync(sampleReq, opts, exec)
            Futures.unwrap(assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) })
        }
    }

    private fun captureSideSender(
        transport: HttpTransport,
        clock: ManualClock,
        exec: Executor,
    ): Sender {
        val captured = AtomicReference<Sender>()
        val main =
            HttpPipeline.builder(
                HttpTransport { r, c ->
                    if (r.url.path == "/capture") {
                        TestExecutors.okResponse(r)
                    } else {
                        transport.execute(r, c)
                    }
                },
            )
                .clock(clock)
                .executor(exec)
                .remove(Retry.ID)
                .onRequest(Position.CALL) { req, call ->
                    captured.set(call.detachedSideSender)
                    req
                }
                .build()
        main.send(Request.builder().get().url("https://api.example.com/capture").build()).close()
        return captured.get()
    }

    @Test
    fun `fast path 1 pre-send interrupt fails with CallCancelledException and mayHaveReachedServer false`() {
        val calls = AtomicInteger(0)
        val bare = Sender.of(HttpTransport { req, _ -> calls.incrementAndGet().let { TestExecutors.okResponse(req) } })
        Thread.currentThread().interrupt()
        try {
            val ex = assertFailsWith<CallCancelledException> { bare.send(sampleReq) }
            assertFalse(ex.mayHaveReachedServer, "pre-send check must report mayHaveReachedServer = false")
            assertEquals(0, calls.get())
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `made-up DeadlineExceeded or InterruptedIO without real expiry or cancel is TransportException`() {
        val cases =
            listOf(
                { DeadlineExceededException("foreign deadline") },
                { InterruptedIOException("foreign timeout") },
            )
        for (factory in cases) {
            assertMadeUpUnbounded(factory)
            assertMadeUpBounded(factory)
        }
    }

    private fun assertMadeUpUnbounded(factory: () -> IOException) {
        val unbounded =
            HttpPipeline.builder(HttpTransport { _, _ -> throw factory() })
                .remove(Retry.ID)
                .executor(direct)
                .build()
        val syncUnbounded = assertFailsWith<TransportException> { unbounded.send(sampleReq) }
        assertIs<IOException>(syncUnbounded.cause)
        val asyncUnbounded =
            Futures.unwrap(
                assertFailsWith<ExecutionException> { unbounded.sendAsync(sampleReq).get(5, TimeUnit.SECONDS) },
            )
        assertIs<TransportException>(asyncUnbounded)
    }

    private fun assertMadeUpBounded(factory: () -> IOException) {
        val clock = ManualClock()
        val bounded =
            HttpPipeline.builder(HttpTransport { _, _ -> throw factory() })
                .clock(clock)
                .remove(Retry.ID)
                .executor(direct)
                .onRequest(Position.CALL) { _, _ -> throw factory() }
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(30)).build()
        val syncBounded = assertFailsWith<TransportException> { bounded.send(sampleReq, opts) }
        assertEquals(factory()::class, syncBounded.cause!!::class)
        val asyncBounded =
            Futures.unwrap(
                assertFailsWith<ExecutionException> { bounded.sendAsync(sampleReq, opts).get(5, TimeUnit.SECONDS) },
            )
        assertIs<TransportException>(asyncBounded)
    }

    @Test
    fun `Response close, ResponseBody string or bytes, and ParsedResponse convert IO after closeSuppressing`() {
        val readBoom = IOException("read failed")
        val closeBoom = IOException("close failed")
        val oom = OutOfMemoryError("close oom")

        val closeOnlyResp = responseWithBody(failingBody(readErr = null, closeErr = closeBoom))
        val closeEx = assertFailsWith<TransportException> { closeOnlyResp.close() }
        assertSame(closeBoom, closeEx.cause)
        assertTrue(closeEx.mayHaveReachedServer)

        val bodyStr = failingBody(readErr = readBoom, closeErr = closeBoom)
        val strEx = assertFailsWith<TransportException> { bodyStr.string() }
        assertSame(readBoom, strEx.cause)
        assertSame(closeBoom, readBoom.suppressed.single())

        val bodyVme = failingBody(readErr = IOException("read2"), closeErr = oom)
        assertSame(oom, assertFailsWith<OutOfMemoryError> { bodyVme.bytes() })

        val handlerIo = IOException("handler io")
        val parsed =
            ParsedResponse.of(responseWithBody(failingBody(null, closeBoom)), ResponseHandler { throw handlerIo })
        val p1 = assertFailsWith<TransportException> { parsed.value() }
        val p2 = assertFailsWith<TransportException> { parsed.value() }
        assertSame(p1, p2, "memoized converted SdkException must be reused")
        assertSame(handlerIo, p1.cause)
        val pClose = assertFailsWith<TransportException> { parsed.close() }
        assertSame(closeBoom, pClose.cause)

        // Response.decode caller exit: read failure + close failure attached on cause, VME promotion,
        // success-path close failure, and blocking interrupt -> CallCancelledException.
        val echoSerde =
            object : org.dexpace.sdk.core.serde.Serde {
                override val mediaType = MediaType.APPLICATION_JSON

                override fun <T : Any> encode(
                    value: T,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                    output: java.io.OutputStream,
                ) = throw UnsupportedOperationException()

                @Suppress("UNCHECKED_CAST")
                override fun <T : Any> decode(
                    input: java.io.InputStream,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                ): T = input.readBytes().decodeToString() as T
            }
        val strType = org.dexpace.sdk.core.serde.TypeRef.of(String::class.java)
        val decodeReadBoom = IOException("decode read failed")
        val decodeCloseBoom = IOException("decode close failed")
        val decodeEx =
            assertFailsWith<TransportException> {
                responseWithBody(failingBody(readErr = decodeReadBoom, closeErr = decodeCloseBoom))
                    .decode(echoSerde, strType)
            }
        assertSame(decodeReadBoom, decodeEx.cause)
        assertSame(decodeCloseBoom, decodeReadBoom.suppressed.single())

        val decodeOom = OutOfMemoryError("decode close oom")
        assertSame(
            decodeOom,
            assertFailsWith<OutOfMemoryError> {
                responseWithBody(failingBody(readErr = IOException("r"), closeErr = decodeOom))
                    .decode(echoSerde, strType)
            },
        )

        val closeAfterDecode = IOException("close after decode")
        val closeAfterEx =
            assertFailsWith<TransportException> {
                responseWithBody(failingBody(readErr = null, closeErr = closeAfterDecode, payload = "ok"))
                    .decode(echoSerde, strType)
            }
        assertSame(closeAfterDecode, closeAfterEx.cause)

        val intrRead = InterruptedIOException("interrupted read")
        Thread.currentThread().interrupt()
        try {
            val cancelEx =
                assertFailsWith<CallCancelledException> {
                    responseWithBody(failingBody(readErr = intrRead, closeErr = null)).decode(echoSerde, strType)
                }
            assertSame(intrRead, cancelEx.cause)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `SPI seams stay raw IOException on asTransport, proceed, sendSubrequest, fork, and ResponseHandler`() {
        val rawIo = NetworkException("wire-down")
        val inner = HttpPipeline.builder(FakeHttpTransport().enqueueFailure(rawIo)).remove(Retry.ID).build()
        assertSame(rawIo, assertFailsWith<NetworkException> { inner.asTransport().execute(sampleReq, Call.NONE) })

        val nonBlockingInner =
            HttpPipeline.builder(
                FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> Futures.failed(rawIo) },
            ).remove(Retry.ID).executor(direct).build()
        val stageErr =
            Futures.unwrap(
                assertFailsWith<ExecutionException> {
                    nonBlockingInner.asTransport().executeAsync(sampleReq, Call.NONE)!!.toCompletableFuture()
                        .get(5, TimeUnit.SECONDS)
                },
            )
        assertSame(rawIo, stageErr)

        assertInnerSpiSeamsStayIo(rawIo)

        val bodyBoom = IOException("body-boom")
        assertSame(
            bodyBoom,
            assertFailsWith<IOException> {
                ResponseHandler.string().handle(responseWithBody(failingBody(bodyBoom, null)))
            },
        )
        assertSame(
            bodyBoom,
            assertFailsWith<IOException> {
                ResponseHandler.discarding().handle(responseWithBody(failingBody(bodyBoom, null)))
            },
        )
    }

    private fun assertInnerSpiSeamsStayIo(rawIo: NetworkException) {
        val seenProceed = AtomicReference<Throwable?>()
        val seenSubrequest = AtomicReference<Throwable?>()
        val seenFork = AtomicReference<Throwable?>()
        val sideBoom = NetworkException("side-down")
        val sideReq = Request.builder().get().url("https://api.example.com/side").build()
        val outer =
            HttpPipeline.builder(
                HttpTransport { r, _ -> throw if (r.url.path == "/side") sideBoom else rawIo },
            )
                .remove(Retry.ID)
                .executor(direct)
                .intercept(Position.CALL) { req, chain ->
                    seenSubrequest.set(assertFailsWith<Throwable> { chain.call.sendSubrequest(sideReq) })
                    val forkFuture = chain.call.fork { throw IOException("fork-io") }
                    seenFork.set(Futures.unwrap(assertFailsWith<ExecutionException> { forkFuture.get() }))
                    runCatching { chain.proceed(req) }
                        .onFailure { seenProceed.set(it) }
                        .getOrThrow()
                }
                .build()
        assertFailsWith<TransportException> { outer.send(sampleReq) }
        assertSame(rawIo, seenProceed.get())
        assertSame(sideBoom, seenSubrequest.get())
        assertIs<IOException>(seenFork.get())
        assertFalse(seenFork.get() is SdkException)
    }

    private fun retryableCallerError(): TransportException =
        TransportException("transient", NetworkException("conn reset", IOException("reset"), isRetryable = true))

    @Test
    fun `hook and interceptor SPI entries strip caller TransportException so Retry retries`() {
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
        assertRequestHookEntryStrips(retry)
        assertResponseHookEntryStrips(retry)
        assertFailureHookEntryStrips(retry)
        assertInterceptorEntryStrips(retry)
    }

    private fun assertRequestHookEntryStrips(retry: Retry) {
        val attempts = AtomicInteger(0)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> TestExecutors.okResponse(r) })
                .install(retry)
                .executor(direct)
                .onRequest(Position.ATTEMPT) { req, _ ->
                    if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                    req
                }
                .build()
        pipeline.send(sampleReq).close()
        assertEquals(2, attempts.get())
        attempts.set(0)
        pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()
        assertEquals(2, attempts.get())
    }

    private fun assertResponseHookEntryStrips(retry: Retry) {
        val attempts = AtomicInteger(0)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> TestExecutors.okResponse(r) })
                .install(retry)
                .executor(direct)
                .onResponse(Position.ATTEMPT) { resp, _ ->
                    if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                    resp
                }
                .build()
        pipeline.send(sampleReq).close()
        assertEquals(2, attempts.get())
    }

    private fun assertFailureHookEntryStrips(retry: Retry) {
        val hookCalls = AtomicInteger(0)
        val transport =
            FakeHttpTransport()
                .enqueueFailure(NetworkException("first", isRetryable = false))
                .respond { r, _ -> TestExecutors.okResponse(r) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(retry)
                .onFailure(Position.ATTEMPT) { err, _ ->
                    if (hookCalls.incrementAndGet() == 1) throw retryableCallerError()
                    err
                }
                .build()
        pipeline.send(sampleReq).close()
        assertEquals(1, hookCalls.get())
        assertEquals(2, transport.requestCount)
    }

    private fun assertInterceptorEntryStrips(retry: Retry) {
        val attempts = AtomicInteger(0)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> TestExecutors.okResponse(r) })
                .install(retry)
                .intercept(Position.ATTEMPT) { req, chain ->
                    if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                    chain.proceed(req)
                }
                .build()
        pipeline.send(sampleReq).close()
        assertEquals(2, attempts.get())
    }

    @Test
    fun `transport SPI entries strip caller TransportException so Retry retries`() {
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
        for (mode in listOf("sync-execute", "async-sync-throw", "async-failed-stage")) {
            val attempts = AtomicInteger(0)
            val transport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                        return TestExecutors.okResponse(request)
                    }

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response>? =
                        when (mode) {
                            "sync-execute" -> null
                            "async-sync-throw" -> {
                                if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                                CompletableFuture.completedFuture(TestExecutors.okResponse(request))
                            }
                            else ->
                                if (attempts.incrementAndGet() == 1) {
                                    Futures.failed(retryableCallerError())
                                } else {
                                    CompletableFuture.completedFuture(TestExecutors.okResponse(request))
                                }
                        }

                    override fun isNonBlocking(): Boolean = mode != "sync-execute"
                }
            val pipeline = HttpPipeline.builder(transport).install(retry).executor(direct).build()
            if (mode == "sync-execute") {
                pipeline.send(sampleReq).close()
            } else {
                pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()
            }
            assertEquals(2, attempts.get(), "mode=$mode")
        }
    }

    @Test
    fun `authenticator and token credential SPI entries strip caller TransportException so Retry retries`() {
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
        for (mode in listOf("auth-sync", "auth-async-throw", "auth-async-stage")) {
            assertAuthenticatorEntryStrips(retry, mode)
        }
        for (mode in listOf("tok-sync", "tok-async-throw", "tok-async-stage")) {
            assertTokenCredentialEntryStrips(retry, mode)
        }
    }

    private fun assertAuthenticatorEntryStrips(
        retry: Retry,
        mode: String,
    ) {
        val attempts = AtomicInteger(0)
        val auth =
            object : Authenticator {
                override val scheme: String = "custom"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request {
                    if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                    return request
                }

                override fun authenticateAsync(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): CompletionStage<Request>? =
                    when (mode) {
                        "auth-sync" -> null
                        "auth-async-throw" -> {
                            if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                            CompletableFuture.completedFuture(request)
                        }
                        else ->
                            if (attempts.incrementAndGet() == 1) {
                                Futures.failed(retryableCallerError())
                            } else {
                                CompletableFuture.completedFuture(request)
                            }
                    }
            }
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> TestExecutors.okResponse(r) })
                .install(retry)
                .install(
                    Auth.builder()
                        .addAuthenticator(auth)
                        .defaultSecurity(SecurityRequirement.of("custom"))
                        .build(),
                )
                .executor(direct)
                .build()
        pipeline.send(sampleReq).close()
        assertEquals(2, attempts.get(), "mode=$mode")
    }

    private fun assertTokenCredentialEntryStrips(
        retry: Retry,
        mode: String,
    ) {
        val attempts = AtomicInteger(0)
        val cred =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken {
                    if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                    return BearerToken("ok-tok", null)
                }

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken>? =
                    when (mode) {
                        "tok-sync" -> null
                        "tok-async-throw" -> {
                            if (attempts.incrementAndGet() == 1) throw retryableCallerError()
                            CompletableFuture.completedFuture(BearerToken("ok-tok", null))
                        }
                        else ->
                            if (attempts.incrementAndGet() == 1) {
                                Futures.failed(retryableCallerError())
                            } else {
                                CompletableFuture.completedFuture(BearerToken("ok-tok", null))
                            }
                    }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> TestExecutors.okResponse(r) })
                .install(retry)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .executor(direct)
                .build()
        pipeline.send(sampleReq).close()
        assertEquals(2, attempts.get(), "mode=$mode")
    }

    @Test
    fun `first failure hangs from cause suppressed after retry and nested cert failure after redirect is final`() {
        val readTimeout =
            NetworkException(
                "read timeout",
                SocketTimeoutException("Read timed out"),
                isRetryable = true,
                mayHaveReachedServer = true,
            )
        val refusal =
            NetworkException(
                "refused",
                ConnectException("Connection refused"),
                isRetryable = true,
                mayHaveReachedServer = false,
            )
        val transport = FakeHttpTransport().enqueueFailure(readTimeout).enqueueFailure(refusal)
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build())
                .build()

        val thrown = assertFailsWith<TransportException> { pipeline.send(sampleReq) }
        assertTrue(thrown.mayHaveReachedServer, "attempt 1 timed out reading so call may have reached server")
        assertSame(refusal, thrown.cause)
        assertSame(readTimeout, thrown.cause!!.suppressed.single())

        val nestedAttempts = AtomicInteger(0)
        val nestedTransport =
            HttpTransport { req, call ->
                when (nestedAttempts.incrementAndGet()) {
                    1 ->
                        Response.builder()
                            .request(req)
                            .status(Status.FOUND)
                            .protocol(Protocol.HTTP_1_1)
                            .headers(
                                Headers.builder()
                                    .add(HttpHeaderName.LOCATION, "https://api.example.com/hop2")
                                    .build(),
                            )
                            .build()
                    else ->
                        throw TransportFailures.classify(
                            SSLHandshakeException("untrusted cert").apply {
                                initCause(CertificateException("bad cert"))
                            },
                            call,
                        )
                }
            }
        val inner =
            HttpPipeline.builder(nestedTransport)
                .remove(Retry.ID)
                .install(Redirect.builder().build())
                .build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .install(Retry.builder().maxRetries(3).fixedDelay(Duration.ZERO).build())
                .build()

        val certEx = assertFailsWith<TransportException> { outer.send(sampleReq) }
        assertFalse(certEx.isRetryable, "certificate failure must stay non-retryable after normalizeCallFailure")
        assertTrue(certEx.mayHaveReachedServer, "hop 1 reached server before hop 2 cert failure")
        assertEquals(2, nestedAttempts.get(), "outer Retry must not re-attempt a non-retryable cert failure")
    }

    @Test
    fun `redirect protocol refusals are non-retryable TransportException over ProtocolException and never retried`() {
        val attempts = AtomicInteger(0)
        val oneShot =
            object : RequestBody() {
                override fun mediaType() = null

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: BufferedSink) {
                    sink.writeUtf8("payload")
                }
            }
        val transport =
            HttpTransport { req, _ ->
                attempts.incrementAndGet()
                Response.builder()
                    .request(req)
                    .status(Status.TEMPORARY_REDIRECT)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example.com/next").build())
                    .build()
            }
        val inner =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(Redirect.builder().redirectPredicate { true }.build())
                .build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .install(Retry.builder().maxRetries(3).fixedDelay(Duration.ZERO).build())
                .build()

        val ex =
            assertFailsWith<TransportException> {
                outer.send(
                    Request.builder().method(Method.POST).url("https://api.example.com/pay").body(oneShot).build(),
                )
            }
        assertFalse(ex.isRetryable)
        assertTrue(ex.mayHaveReachedServer)
        assertIs<ProtocolException>(ex.cause?.cause)
        assertEquals(1, attempts.get())
    }

    @Test
    fun `Kotlin single catch on SdkException reads mayHaveReachedServer across all subclasses`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val ex1 =
            assertFailsWith<SdkException> {
                HttpPipeline.builder(
                    HttpTransport { _, call -> throw TransportFailures.classify(ConnectException("refused"), call) },
                ).remove(Retry.ID).build().send(sampleReq)
            }
        assertFalse(ex1.mayHaveReachedServer)

        val ex2 =
            assertFailsWith<SdkException> {
                val p =
                    HttpPipeline.builder(
                        HttpTransport { _, call ->
                            clock.advance(Duration.ofSeconds(5))
                            throw TransportFailures.classify(SocketTimeoutException("read timed out"), call)
                        },
                    ).clock(clock).scheduler(scheduler).remove(Retry.ID).build()
                p.send(sampleReq, RequestOptions.builder().timeout(Duration.ofSeconds(1)).build())
            }
        assertIs<CallTimeoutException>(ex2)
        assertTrue(ex2.mayHaveReachedServer)
    }

    @Test
    fun `Authenticator onChallenge and onChallengeAsync strip caller TransportException so Retry retries`() {
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
        for (mode in listOf("challenge-sync", "challenge-async-throw", "challenge-async-stage")) {
            val transportCalls = AtomicInteger(0)
            val challengeCalls = AtomicInteger(0)
            val auth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request? {
                        if (challengeCalls.incrementAndGet() == 1) throw retryableCallerError()
                        return null
                    }

                    override fun onChallengeAsync(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): CompletionStage<Request?>? =
                        when (mode) {
                            "challenge-sync" -> null
                            "challenge-async-throw" -> {
                                if (challengeCalls.incrementAndGet() == 1) throw retryableCallerError()
                                CompletableFuture.completedFuture(null)
                            }
                            else ->
                                if (challengeCalls.incrementAndGet() == 1) {
                                    Futures.failed(retryableCallerError())
                                } else {
                                    CompletableFuture.completedFuture(null)
                                }
                        }
                }
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    if (transportCalls.incrementAndGet() == 1) {
                        Response.builder()
                            .request(req)
                            .status(Status.UNAUTHORIZED)
                            .protocol(Protocol.HTTP_1_1)
                            .headers(
                                Headers.builder()
                                    .add(HttpHeaderName.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"")
                                    .build(),
                            )
                            .build()
                    } else {
                        TestExecutors.okResponse(req)
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(retry)
                    .install(
                        Auth.builder()
                            .addAuthenticator(auth)
                            .defaultSecurity(SecurityRequirement.of("custom"))
                            .build(),
                    )
                    .executor(direct)
                    .build()
            pipeline.send(sampleReq).close()
            assertEquals(1, challengeCalls.get(), "mode=$mode")
            assertEquals(2, transportCalls.get(), "Retry must re-attempt after challenge wire error in mode=$mode")
        }
    }

    @Test
    fun `FetchBoundSender send and sendAsync convert wire IOExceptions to TransportException`() {
        val tokenReq = Request.builder().get().url("https://api.example.com/token").build()
        val transport =
            HttpTransport { req, _ ->
                if (req.url.path == "/token") throw IOException("token endpoint down")
                TestExecutors.okResponse(req)
            }
        val syncErr = AtomicReference<Throwable?>()
        val asyncErr = AtomicReference<Throwable?>()
        val cred =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken {
                    syncErr.set(assertFailsWith<Throwable> { sender.send(tokenReq) })
                    asyncErr.set(
                        Futures.unwrap(
                            assertFailsWith<ExecutionException> {
                                sender.sendAsync(tokenReq, RequestOptions.EMPTY, direct).get(5, TimeUnit.SECONDS)
                            },
                        ),
                    )
                    return BearerToken("ok-tok", null)
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .executor(direct)
                .install(
                    Auth.builder()
                        .addAuthenticator(HttpBearerAuthenticator("oauth", cred))
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()
        pipeline.send(sampleReq).close()
        assertIs<TransportException>(syncErr.get())
        assertIs<TransportException>(asyncErr.get())
    }

    @Test
    fun `FetchBoundSender after cancelAll reports CallCancelledException with mayHaveReachedServer false`() {
        val tokenReq = Request.builder().get().url("https://api.example.com/token").build()
        val capturedSender = AtomicReference<Sender>()
        val entered = java.util.concurrent.CountDownLatch(1)
        val pendingStage = CompletableFuture<BearerToken>()
        val hangingCred =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("getTokenAsync answers")

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> {
                    capturedSender.set(sender)
                    entered.countDown()
                    return pendingStage
                }
            }
        val cancelPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> TestExecutors.okResponse(r) })
                .remove(Retry.ID)
                .executor(direct)
                .install(
                    Auth.builder()
                        .addAuthenticator(HttpBearerAuthenticator("oauth", hangingCred))
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()
        val outerFuture = cancelPipeline.sendAsync(sampleReq)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        outerFuture.cancel(true)

        val cancelledSender = capturedSender.get()
        val cancelSync = assertFailsWith<CallCancelledException> { cancelledSender.send(tokenReq) }
        assertFalse(cancelSync.mayHaveReachedServer, "cancelled FetchBoundSender.send must report reached=false")
        val cancelAsync =
            Futures.unwrap(
                assertFailsWith<ExecutionException> {
                    cancelledSender.sendAsync(tokenReq, RequestOptions.EMPTY, direct).get(5, TimeUnit.SECONDS)
                },
            )
        val cancelAsyncEx = assertIs<CallCancelledException>(cancelAsync)
        assertFalse(
            cancelAsyncEx.mayHaveReachedServer,
            "cancelled FetchBoundSender.sendAsync must report reached=false",
        )
    }

    @Test
    fun `nested send timing out inside CALL hook on unbounded outer call gives non-retryable TransportException`() {
        val innerClock = ManualClock()
        val innerPipeline =
            HttpPipeline.builder(
                HttpTransport { _, _ ->
                    innerClock.advance(Duration.ofSeconds(5))
                    throw SocketTimeoutException("inner read timeout")
                },
            ).clock(innerClock).remove(Retry.ID).build()
        val shortOpts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()

        val outerPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> TestExecutors.okResponse(r) })
                .remove(Retry.ID)
                .executor(direct)
                .onRequest(Position.CALL) { req, _ ->
                    innerPipeline.send(sampleReq, shortOpts).close()
                    req
                }
                .build()

        val syncEx = assertFailsWith<TransportException> { outerPipeline.send(sampleReq) }
        assertFalse(syncEx.isRetryable, "nested CallTimeoutException must surface as non-retryable TransportException")
        assertIs<DeadlineExceededException>(syncEx.cause)

        val asyncErr =
            Futures.unwrap(
                assertFailsWith<ExecutionException> {
                    outerPipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS)
                },
            )
        val asyncEx = assertIs<TransportException>(asyncErr)
        assertFalse(asyncEx.isRetryable)
        assertIs<DeadlineExceededException>(asyncEx.cause)
    }

    @Test
    fun `wireFailure promotes mayHaveReachedServer on NetworkException when outer TransportException is true`() {
        val inner =
            NetworkException("refused", ConnectException("refused"), isRetryable = true, mayHaveReachedServer = false)
        val outer = TransportException("outer reached", inner, mayHaveReachedServer = true)
        val stripped = assertIs<NetworkException>(outer.wireFailure())
        assertSame(inner, stripped)
        assertTrue(stripped.mayHaveReachedServer, "wireFailure must promote reached=true onto inner NetworkException")
    }

    private fun responseWithBody(body: ResponseBody): Response =
        Response.builder()
            .request(sampleReq)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()

    private fun failingBody(
        readErr: Throwable?,
        closeErr: Throwable?,
        payload: String = "",
    ): ResponseBody {
        val bytes = payload.toByteArray()
        var sent = false
        val src =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (!sent && bytes.isNotEmpty()) {
                        sent = true
                        sink.write(bytes)
                        return bytes.size.toLong()
                    }
                    if (readErr != null) throw readErr
                    return -1L
                }

                override fun close() = Unit
            }
        return object : ResponseBody() {
            private val buffered = Io.provider.bufferedSource(src)

            override fun mediaType(): MediaType? = MediaType.TEXT_PLAIN

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                if (closeErr != null) throw closeErr
            }
        }
    }

    private fun noopSink(): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = false

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) = Unit
        }
}
