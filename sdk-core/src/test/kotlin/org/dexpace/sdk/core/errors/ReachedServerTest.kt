/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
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
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Exhaustive tests for [SdkException.mayHaveReachedServer] across call attempts, nested pipelines,
 * interceptors, and cancellations.
 *
 * Every scenario runs across three execution modes:
 * 1. Blocking (`send`)
 * 2. Async with an event sink
 * 3. Async over a non-blocking transport with no event sink
 */
class ReachedServerTest {
    private val direct = Executor { it.run() }

    private enum class Mode {
        BLOCKING,
        ASYNC_WITH_SINK,
        ASYNC_NON_BLOCKING_NO_SINK,
    }

    private fun postPay(): Request =
        Request.builder()
            .method(Method.POST)
            .url("https://api.example.com/pay")
            .body(RequestBody.create("{\"amount\":100}"))
            .addHeader(HttpHeaderName.of("Idempotency-Key"), "key-1")
            .build()

    private fun transportFor(
        mode: Mode,
        handler: (Request, Call) -> Response,
    ): HttpTransport =
        if (mode == Mode.ASYNC_NON_BLOCKING_NO_SINK) {
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = handler(request, call)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> =
                    try {
                        CompletableFuture.completedFuture(handler(request, call))
                    } catch (t: Throwable) {
                        Futures.failed(t)
                    }

                override fun isNonBlocking(): Boolean = true
            }
        } else {
            HttpTransport { req, call -> handler(req, call) }
        }

    private fun configureMode(
        builder: HttpPipeline.Builder,
        mode: Mode,
    ): HttpPipeline.Builder =
        builder.apply {
            executor(direct)
            if (mode == Mode.ASYNC_WITH_SINK) {
                addEventSink(
                    object : EventSink {
                        override fun observes(definition: EventDefinition<*>): Boolean = true

                        override fun <T : Any> accept(
                            definition: EventDefinition<T>,
                            payload: T,
                            callId: Long,
                        ) = Unit
                    },
                )
            }
        }

    private fun sendExpectFailure(
        mode: Mode,
        pipeline: HttpPipeline,
        request: Request = postPay(),
        options: RequestOptions = RequestOptions.EMPTY,
    ): SdkException =
        if (mode == Mode.BLOCKING) {
            assertFailsWith<SdkException>("mode=$mode") { pipeline.send(request, options) }
        } else {
            val f = pipeline.sendAsync(request, options, direct)
            val err = Futures.unwrap(assertFailsWith<ExecutionException>("mode=$mode") { f.get(5, TimeUnit.SECONDS) })
            assertIs<SdkException>(err, "mode=$mode")
        }

    private fun timeoutThenRefusalLeaf(mode: Mode): HttpTransport {
        val n = AtomicInteger(0)
        return transportFor(mode) { _, call ->
            val io =
                if (n.incrementAndGet() == 1) {
                    SocketTimeoutException("Read timed out")
                } else {
                    ConnectException("refused")
                }
            throw TransportFailures.classify(io, call)
        }
    }

    @Test
    fun `POST whose first attempt times out reading, gets 503, or gets 303 and whose last is refused reports true`() {
        for (mode in Mode.values()) {
            assertReadTimeoutThenRefusal(mode)
            assert503ThenRefusal(mode)
            assert303ThenRefusal(mode)
        }
    }

    private fun assertReadTimeoutThenRefusal(mode: Mode) {
        val pipeline =
            configureMode(
                HttpPipeline.builder(timeoutThenRefusalLeaf(mode))
                    .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()),
                mode,
            ).build()
        val ex = sendExpectFailure(mode, pipeline)
        assertIs<TransportException>(ex, "mode=$mode")
        assertTrue(ex.mayHaveReachedServer, "read timeout then refusal must be true (mode=$mode)")
    }

    private fun assert503ThenRefusal(mode: Mode) {
        val n = AtomicInteger(0)
        val transport =
            transportFor(mode) { req, call ->
                if (n.incrementAndGet() == 1) {
                    Response.builder()
                        .request(req)
                        .status(Status.SERVICE_UNAVAILABLE)
                        .protocol(Protocol.HTTP_1_1)
                        .build()
                } else {
                    throw TransportFailures.classify(ConnectException("refused"), call)
                }
            }
        val pipeline =
            configureMode(
                HttpPipeline.builder(transport)
                    .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()),
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, pipeline).mayHaveReachedServer, "503 then refusal (mode=$mode)")
    }

    private fun assert303ThenRefusal(mode: Mode) {
        val n = AtomicInteger(0)
        val transport =
            transportFor(mode) { req, call ->
                if (n.incrementAndGet() == 1) {
                    Response.builder()
                        .request(req)
                        .status(Status.SEE_OTHER)
                        .protocol(Protocol.HTTP_1_1)
                        .headers(Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example.com/hop2").build())
                        .build()
                } else {
                    throw TransportFailures.classify(ConnectException("refused"), call)
                }
            }
        val pipeline =
            configureMode(
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(Redirect.builder().followSeeOther(true).build()),
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, pipeline).mayHaveReachedServer, "303 then refusal (mode=$mode)")
    }

    @Test
    fun `nested pipeline under empty outer, Redirect, and wrapping transport propagates mayHaveReachedServer`() {
        for (mode in Mode.values()) {
            assertNestedUnderEmptyOuter(mode)
            assertNestedUnderRedirect(mode)
            assertNestedUnderWrappingTransport(mode)
        }
    }

    private fun assertNestedUnderEmptyOuter(mode: Mode) {
        val inner =
            configureMode(
                HttpPipeline.builder(timeoutThenRefusalLeaf(mode))
                    .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()),
                mode,
            ).build()
        val outer = configureMode(HttpPipeline.emptyBuilder(inner.asTransport()), mode).build()
        assertTrue(sendExpectFailure(mode, outer).mayHaveReachedServer, "nested under empty outer (mode=$mode)")
    }

    private fun assertNestedUnderRedirect(mode: Mode) {
        val n = AtomicInteger(0)
        val leaf =
            transportFor(mode) { req, call ->
                if (n.incrementAndGet() == 1) {
                    Response.builder()
                        .request(req)
                        .status(Status.SEE_OTHER)
                        .protocol(Protocol.HTTP_1_1)
                        .headers(Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example.com/hop2").build())
                        .build()
                } else {
                    throw TransportFailures.classify(ConnectException("refused"), call)
                }
            }
        val inner = configureMode(HttpPipeline.emptyBuilder(leaf), mode).build()
        val outer =
            configureMode(
                HttpPipeline.builder(inner.asTransport())
                    .remove(Retry.ID)
                    .install(Redirect.builder().followSeeOther(true).build()),
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, outer).mayHaveReachedServer, "nested under redirect (mode=$mode)")
    }

    private fun assertNestedUnderWrappingTransport(mode: Mode) {
        val inner =
            configureMode(
                HttpPipeline.builder(timeoutThenRefusalLeaf(mode))
                    .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()),
                mode,
            ).build()
        val asTrans = inner.asTransport()
        val wrapping =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = asTrans.execute(request, call)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response>? = asTrans.executeAsync(request, call)

                override fun isNonBlocking(): Boolean = asTrans.isNonBlocking()
            }
        val outer = configureMode(HttpPipeline.builder(wrapping).remove(Retry.ID), mode).build()
        assertTrue(sendExpectFailure(mode, outer).mayHaveReachedServer, "wrapping transport (mode=$mode)")
    }

    @Test
    fun `interceptor failover sees call flag, respects backup outcomes, and FailureHook sees call flag`() {
        for (mode in Mode.values()) {
            assertFailoverSkipsBackupAfterTimeoutAndRefusal(mode)
            assertFailoverUsesBackupAfterTwoRefusals(mode)
            assertInterceptorAnswersBeforeHookFails(mode)
            assertInterceptorSuppressedBackupTimeout(mode)
            assertInterceptorWrapsBothFailures(mode)
            assertInterceptorForeignClientTimeout(mode)
        }
    }

    private fun assertFailoverSkipsBackupAfterTimeoutAndRefusal(mode: Mode) {
        // 1. Interceptor alone (no FailureHook): Chain.proceed must apply the call's reached flag
        val backupCalls = AtomicInteger(0)
        val interceptorOnly =
            configureMode(
                HttpPipeline.builder(timeoutThenRefusalLeaf(mode))
                    .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build())
                    .intercept(Position.CALL) { req, chain ->
                        try {
                            chain.proceed(req)
                        } catch (e: NetworkException) {
                            if (!e.mayHaveReachedServer) backupCalls.incrementAndGet()
                            throw e
                        }
                    },
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, interceptorOnly).mayHaveReachedServer, "mode=$mode")
        assertEquals(0, backupCalls.get(), "backup must NOT be called after timeout+refusal (mode=$mode)")

        // 2. CALL FailureHook alone (no interceptor): FailureHook must see mayHaveReachedServer == true
        val hookSawReached = AtomicBoolean(false)
        val hookOnly =
            configureMode(
                HttpPipeline.builder(timeoutThenRefusalLeaf(mode))
                    .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build())
                    .onFailure(Position.CALL) { err, _ ->
                        if (err is NetworkException) hookSawReached.set(err.mayHaveReachedServer)
                        err
                    },
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, hookOnly).mayHaveReachedServer, "mode=$mode")
        assertTrue(hookSawReached.get(), "CALL FailureHook must see mayHaveReachedServer=true (mode=$mode)")
    }

    private fun assertFailoverUsesBackupAfterTwoRefusals(mode: Mode) {
        for (backupTimesOut in listOf(false, true)) {
            for (useAsTransport in listOf(false, true)) {
                val backupCalls = AtomicInteger(0)
                val mainTransport =
                    transportFor(mode) { _, call ->
                        throw TransportFailures.classify(ConnectException("main refused"), call)
                    }
                val backupPipeline = failingBackupPipeline(backupCalls, backupTimesOut)
                val pipeline =
                    configureMode(
                        HttpPipeline.builder(mainTransport)
                            .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build())
                            .intercept(Position.CALL) { req, chain ->
                                try {
                                    chain.proceed(req)
                                } catch (e: NetworkException) {
                                    if (!e.mayHaveReachedServer) {
                                        if (useAsTransport) {
                                            backupPipeline.asTransport().execute(req, chain.call)
                                        } else {
                                            backupPipeline.send(req)
                                        }
                                    } else {
                                        throw e
                                    }
                                }
                            },
                        mode,
                    ).build()
                val ex = sendExpectFailure(mode, pipeline)
                assertEquals(1, backupCalls.get(), "backup must be called after two refusals (mode=$mode)")
                assertEquals(
                    backupTimesOut,
                    ex.mayHaveReachedServer,
                    "mode=$mode backupTimesOut=$backupTimesOut useAsTransport=$useAsTransport",
                )
            }
        }
    }

    private fun failingBackupPipeline(
        backupCalls: AtomicInteger,
        backupTimesOut: Boolean,
    ): HttpPipeline =
        HttpPipeline.builder(
            HttpTransport { _, call ->
                backupCalls.incrementAndGet()
                val io =
                    if (backupTimesOut) {
                        SocketTimeoutException("Read timed out")
                    } else {
                        ConnectException("backup refused")
                    }
                throw TransportFailures.classify(io, call)
            },
        ).remove(Retry.ID).build()

    private fun assertInterceptorAnswersBeforeHookFails(mode: Mode) {
        val transport =
            transportFor(mode) { _, call -> throw TransportFailures.classify(ConnectException("main refused"), call) }
        val pipeline =
            configureMode(
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .onResponse(Position.CALL) { _, _ -> throw IOException("post-hook failed") }
                    .intercept(Position.ATTEMPT) { req, chain ->
                        try {
                            chain.proceed(req)
                        } catch (_: NetworkException) {
                            TestExecutors.okResponse(req)
                        }
                    },
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, pipeline).mayHaveReachedServer, "mode=$mode")
    }

    private fun assertInterceptorSuppressedBackupTimeout(mode: Mode) {
        val transport =
            transportFor(mode) { _, call -> throw TransportFailures.classify(ConnectException("main refused"), call) }
        val pipeline =
            configureMode(
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .intercept(Position.CALL) { req, chain ->
                        try {
                            chain.proceed(req)
                        } catch (e: NetworkException) {
                            e.addSuppressed(NetworkException("backup timeout", mayHaveReachedServer = true))
                            throw e
                        }
                    },
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, pipeline).mayHaveReachedServer, "mode=$mode")
    }

    private fun assertInterceptorWrapsBothFailures(mode: Mode) {
        val transport =
            transportFor(mode) { _, call -> throw TransportFailures.classify(ConnectException("main refused"), call) }
        val pipeline =
            configureMode(
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .intercept(Position.CALL) { req, chain ->
                        try {
                            chain.proceed(req)
                        } catch (e: NetworkException) {
                            throw IOException("both failed", e)
                        }
                    },
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, pipeline).mayHaveReachedServer, "mode=$mode")
    }

    private fun assertInterceptorForeignClientTimeout(mode: Mode) {
        val transport =
            transportFor(mode) { _, call -> throw TransportFailures.classify(ConnectException("main refused"), call) }
        val pipeline =
            configureMode(
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .intercept(Position.CALL) { req, chain ->
                        try {
                            chain.proceed(req)
                        } catch (_: NetworkException) {
                            throw SocketTimeoutException("foreign client read timeout")
                        }
                    },
                mode,
            ).build()
        assertTrue(sendExpectFailure(mode, pipeline).mayHaveReachedServer, "mode=$mode")
    }

    @Test
    fun `nested pipeline hook or authenticator throwing raw ConnectException reports mayHaveReachedServer true`() {
        for (mode in Mode.values()) {
            val okLeaf = transportFor(mode) { req, _ -> TestExecutors.okResponse(req) }
            val innerHook =
                configureMode(
                    HttpPipeline.builder(okLeaf)
                        .remove(Retry.ID)
                        .onResponse(Position.CALL) { _, _ -> throw ConnectException("hook's own client refused") },
                    mode,
                ).build()
            val outerHook = configureMode(HttpPipeline.builder(innerHook.asTransport()).remove(Retry.ID), mode).build()
            assertTrue(sendExpectFailure(mode, outerHook).mayHaveReachedServer, "nested hook (mode=$mode)")

            val auth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = throw ConnectException("auth client refused")
                }
            val innerAuth =
                configureMode(
                    HttpPipeline.builder(okLeaf)
                        .remove(Retry.ID)
                        .install(
                            Auth.builder()
                                .addAuthenticator(auth)
                                .defaultSecurity(SecurityRequirement.of("custom"))
                                .build(),
                        ),
                    mode,
                ).build()
            val outerAuth = configureMode(HttpPipeline.builder(innerAuth.asTransport()).remove(Retry.ID), mode).build()
            assertTrue(sendExpectFailure(mode, outerAuth).mayHaveReachedServer, "nested auth (mode=$mode)")
        }
    }

    @Test
    fun `backup sent by asTransport still in flight directly and nested twice when proceed is refused reports true`() {
        for (mode in Mode.values()) {
            for (depth in listOf(1, 2)) {
                val backupStage = CompletableFuture<Response>()
                val backupLeaf =
                    object : HttpTransport {
                        override fun execute(
                            request: Request,
                            call: Call,
                        ): Response = error("executeAsync used")

                        override fun executeAsync(
                            request: Request,
                            call: Call,
                        ): CompletionStage<Response> = backupStage

                        override fun isNonBlocking(): Boolean = true
                    }
                var backupTransport: HttpTransport =
                    HttpPipeline.builder(backupLeaf).remove(Retry.ID).executor(direct).build().asTransport()
                if (depth == 2) {
                    backupTransport =
                        HttpPipeline.builder(backupTransport).remove(Retry.ID).executor(direct).build().asTransport()
                }
                val mainTransport =
                    transportFor(mode) { _, call ->
                        throw TransportFailures.classify(ConnectException("main refused"), call)
                    }
                val pipeline =
                    configureMode(
                        HttpPipeline.builder(mainTransport)
                            .remove(Retry.ID)
                            .intercept(Position.CALL) { req, chain ->
                                backupTransport.executeAsync(req, chain.call)
                                chain.proceed(req)
                            },
                        mode,
                    ).build()
                val ex = sendExpectFailure(mode, pipeline)
                assertTrue(
                    ex.mayHaveReachedServer,
                    "in-flight backup at depth=$depth must keep openAttempts > 0 on parent (mode=$mode)",
                )
            }
        }
    }

    @Test
    fun `call cancelled mid-attempt reports true while proven-unreached scenarios report false`() {
        for (mode in Mode.values()) {
            assertCancelledMidAttemptReportsTrue(mode)
            assertTwoRefusalsReportFalse(mode)
            assertPreSendHookReportsFalse(mode)
            assertRefusalAfterSuccessfulSideCallReportsFalse(mode)
        }
    }

    private fun assertCancelledMidAttemptReportsTrue(mode: Mode) {
        val transport =
            transportFor(mode) { _, call ->
                call.cancel(byDeadline = false)
                throw IOException("aborted in flight")
            }
        val pipeline = configureMode(HttpPipeline.builder(transport).remove(Retry.ID), mode).build()
        val ex = sendExpectFailure(mode, pipeline)
        assertIs<CallCancelledException>(ex, "mode=$mode")
        assertTrue(ex.mayHaveReachedServer, "cancelled mid-attempt must report true (mode=$mode)")
    }

    private fun assertTwoRefusalsReportFalse(mode: Mode) {
        val n = AtomicInteger(0)
        val transport =
            transportFor(mode) { _, call ->
                val io =
                    if (n.incrementAndGet() == 1) {
                        ConnectException("refused")
                    } else {
                        UnknownHostException("no dns")
                    }
                throw TransportFailures.classify(io, call)
            }
        val pipeline =
            configureMode(
                HttpPipeline.builder(transport)
                    .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()),
                mode,
            ).build()
        val ex = sendExpectFailure(mode, pipeline)
        assertIs<TransportException>(ex, "mode=$mode")
        assertFalse(ex.mayHaveReachedServer, "two refusals must report false (mode=$mode)")
    }

    private fun assertPreSendHookReportsFalse(mode: Mode) {
        val transport = transportFor(mode) { req, _ -> TestExecutors.okResponse(req) }
        val pipeline =
            configureMode(
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .onRequest(Position.CALL) { _, _ -> throw IOException("pre-send hook failed") },
                mode,
            ).build()
        val ex = sendExpectFailure(mode, pipeline)
        assertIs<TransportException>(ex, "mode=$mode")
        assertFalse(ex.mayHaveReachedServer, "pre-send hook failure must report false (mode=$mode)")
    }

    private fun assertRefusalAfterSuccessfulSideCallReportsFalse(mode: Mode) {
        val sideCount = AtomicInteger(0)
        val routed =
            transportFor(mode) { req, call ->
                if (req.url.path == "/token") {
                    sideCount.incrementAndGet()
                    TestExecutors.okResponse(req)
                } else {
                    throw TransportFailures.classify(ConnectException("main refused"), call)
                }
            }
        val pipeline =
            configureMode(
                HttpPipeline.builder(routed)
                    .remove(Retry.ID)
                    .onRequest(Position.CALL) { req, call ->
                        call.sendSubrequest(
                            Request.builder().get().url("https://api.example.com/token").build(),
                        ).close()
                        req
                    },
                mode,
            ).build()
        val ex = sendExpectFailure(mode, pipeline)
        assertIs<TransportException>(ex, "mode=$mode")
        assertFalse(ex.mayHaveReachedServer, "successful side call must not taint main call (mode=$mode)")
        assertEquals(1, sideCount.get())
    }

    @Test
    fun `call deadline expiring in backoff after refusals reports CallTimeoutException with reached false`() {
        var nowNanos = 0L
        val overshootClock =
            object : Clock {
                override fun now(): Instant = Instant.ofEpochSecond(0, nowNanos)

                override fun nanoTime(): Long = nowNanos

                override fun sleep(duration: Duration) {
                    nowNanos += Duration.ofSeconds(10).toNanos()
                }
            }
        val blockingPipeline =
            HttpPipeline.builder(
                HttpTransport {
                        _,
                        call,
                    ->
                    throw TransportFailures.classify(ConnectException("refused"), call)
                },
            )
                .clock(overshootClock)
                .install(Retry.builder().maxRetries(3).fixedDelay(Duration.ofMillis(100)).build())
                .build()
        val blockingEx =
            assertFailsWith<CallTimeoutException> {
                blockingPipeline.send(postPay(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build())
            }
        assertFalse(blockingEx.mayHaveReachedServer, "deadline during backoff after refusal must report false")

        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val asyncTransport =
            transportFor(Mode.ASYNC_NON_BLOCKING_NO_SINK) { _, call ->
                throw TransportFailures.classify(ConnectException("refused"), call)
            }
        val asyncPipeline =
            HttpPipeline.builder(asyncTransport)
                .clock(clock)
                .scheduler(scheduler)
                .executor(direct)
                .install(Retry.builder().maxRetries(3).fixedDelay(Duration.ofMillis(500)).build())
                .build()
        val asyncEx =
            Futures.unwrap(
                assertFailsWith<ExecutionException> {
                    asyncPipeline.sendAsync(postPay(), RequestOptions.builder().timeout(Duration.ofMillis(200)).build())
                        .get(5, TimeUnit.SECONDS)
                },
            )
        assertIs<TransportException>(asyncEx)
        assertFalse(asyncEx.mayHaveReachedServer, "giving up before backoff after refusal must report false")
    }

    @Test
    fun `pass-through CALL interceptor preserves reached false over pre-send hook failure and backoff deadline`() {
        for (mode in Mode.values()) {
            // 1. Pre-send ATTEMPT RequestHook throws plain IOException under pass-through CALL interceptor
            val transport = transportFor(mode) { req, _ -> TestExecutors.okResponse(req) }
            val preSendPipeline =
                configureMode(
                    HttpPipeline.builder(transport)
                        .remove(Retry.ID)
                        .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                        .onRequest(Position.ATTEMPT) { _, _ -> throw IOException("pre-send hook failed") },
                    mode,
                ).build()
            val ex = sendExpectFailure(mode, preSendPipeline)
            assertIs<TransportException>(ex, "mode=$mode")
            assertFalse(
                ex.mayHaveReachedServer,
                "pass-through CALL interceptor must keep reached=false over pre-send hook IO (mode=$mode)",
            )
        }

        // 2. Backoff DeadlineExceededException after refusal under pass-through CALL interceptor
        var nowNanos = 0L
        val overshootClock =
            object : Clock {
                override fun now(): Instant = Instant.ofEpochSecond(0, nowNanos)

                override fun nanoTime(): Long = nowNanos

                override fun sleep(duration: Duration) {
                    nowNanos += Duration.ofSeconds(10).toNanos()
                }
            }
        val backoffPipeline =
            HttpPipeline.builder(
                HttpTransport { _, call -> throw TransportFailures.classify(ConnectException("refused"), call) },
            )
                .clock(overshootClock)
                .install(Retry.builder().maxRetries(3).fixedDelay(Duration.ofMillis(100)).build())
                .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                .build()
        val deadlineEx =
            assertFailsWith<CallTimeoutException> {
                backoffPipeline.send(postPay(), RequestOptions.builder().timeout(Duration.ofSeconds(1)).build())
            }
        assertFalse(
            deadlineEx.mayHaveReachedServer,
            "pass-through CALL interceptor must keep reached=false over backoff DeadlineExceededException",
        )
    }

    @Test
    fun `second CALL FailureHook sees reached true when first hook replaces with false NetworkException`() {
        for (mode in Mode.values()) {
            val secondHookSawReached = AtomicBoolean(false)
            val pipeline =
                configureMode(
                    HttpPipeline.builder(timeoutThenRefusalLeaf(mode))
                        .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build())
                        .onFailure(Position.CALL) { _, _ ->
                            NetworkException(
                                "replaced",
                                ConnectException("refused"),
                                isRetryable = true,
                                mayHaveReachedServer = false,
                            )
                        }
                        .onFailure(Position.CALL) { err, _ ->
                            if (err is NetworkException) secondHookSawReached.set(err.mayHaveReachedServer)
                            err
                        },
                    mode,
                ).build()
            assertTrue(sendExpectFailure(mode, pipeline).mayHaveReachedServer, "mode=$mode")
            assertTrue(
                secondHookSawReached.get(),
                "second CALL FailureHook must see mayHaveReachedServer=true after hook 1 replaced error (mode=$mode)",
            )
        }
    }

    @Test
    fun `refused backup suppressed on main refusal and main rethrown keeps mayHaveReachedServer false`() {
        for (mode in Mode.values()) {
            val mainTransport =
                transportFor(mode) { _, call ->
                    throw TransportFailures.classify(ConnectException("main refused"), call)
                }
            val backupPipeline = failingBackupPipeline(AtomicInteger(0), backupTimesOut = false)
            val pipeline =
                configureMode(
                    HttpPipeline.builder(mainTransport)
                        .remove(Retry.ID)
                        .intercept(Position.CALL) { req, chain ->
                            try {
                                chain.proceed(req)
                            } catch (mainErr: NetworkException) {
                                val backupErr = assertFailsWith<TransportException> { backupPipeline.send(req) }
                                assertFalse(backupErr.mayHaveReachedServer)
                                mainErr.addSuppressed(backupErr)
                                throw mainErr
                            }
                        },
                    mode,
                ).build()
            val ex = sendExpectFailure(mode, pipeline)
            assertIs<TransportException>(ex, "mode=$mode")
            assertFalse(
                ex.mayHaveReachedServer,
                "refused backup suppressed on main refusal must keep mayHaveReachedServer=false (mode=$mode)",
            )
        }
    }
}
