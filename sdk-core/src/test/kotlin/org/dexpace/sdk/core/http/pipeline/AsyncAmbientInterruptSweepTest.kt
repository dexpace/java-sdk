/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.auth.HttpBasicAuthenticator
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.remainingOnClock
import org.dexpace.sdk.core.client.withEarliestDeadline
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.decode
import org.dexpace.sdk.core.http.response.peek
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerdeException
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Covers async ambient-interrupt isolation across core pipeline routes, cross-clock nested
 * pipeline deadlines, fast-path 2 cleanup parity, error-exit close suppression/VM promotion,
 * null-body deserialization cleanup, and delegating transport non-blocking classification.
 */
class AsyncAmbientInterruptSweepTest {
    private val directExecutor = Executor { it.run() }

    private fun ambientInterruptExecutor(): Executor =
        Executor { task ->
            val wasInterrupted = Thread.currentThread().isInterrupted
            Thread.currentThread().interrupt()
            try {
                task.run()
            } finally {
                Thread.interrupted()
                if (wasInterrupted) {
                    Thread.currentThread().interrupt()
                }
            }
        }

    private fun awaitResponse(future: CompletableFuture<Response>): Response =
        try {
            future.get(5, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    private fun request(path: String = "/items"): Request = TestExecutors.sampleRequest(path)

    private fun statusResponse(
        req: Request,
        status: Status,
        headers: Headers = Headers.builder().build(),
        body: ResponseBody = CloseCountingResponseBody.ofText("ok"),
    ): Response =
        Response.builder()
            .request(req)
            .status(status)
            .protocol(Protocol.HTTP_1_1)
            .headers(headers)
            .body(body)
            .build()

    // ---- Derived sweep: ambient interrupt on executor thread across ALL core async routes ----

    @Test
    fun `empty pipeline routes under sendAsync ignore ambient executor-thread interrupts`() {
        val exec = ambientInterruptExecutor()
        val transport =
            HttpTransport { req, call ->
                TransportFailures.checkBeforeSend(call)
                TestExecutors.okResponse(req)
            }
        val emptyBare = Sender.of(transport)
        awaitResponse(emptyBare.sendAsync(request("/fp1"), RequestOptions.EMPTY, exec)).use {
            assertEquals(200, it.status.code)
        }
        val withSinkAndTimeout =
            HttpPipeline.emptyBuilder(transport)
                .addEventSink(noopSink())
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
        awaitResponse(withSinkAndTimeout.sendAsync(request("/fp2"), opts, exec)).use {
            assertEquals(200, it.status.code)
        }
    }

    @Test
    fun `auth routes under sendAsync ignore ambient executor-thread interrupts`() {
        val exec = ambientInterruptExecutor()
        val okTransport =
            HttpTransport { req, call ->
                TransportFailures.checkBeforeSend(call)
                TestExecutors.okResponse(req)
            }
        assertAsyncAuthOk(
            ApiKeyAuthenticator.header("k", HttpHeaderName.of("X-Api-Key"), "v"),
            okTransport,
            exec,
        )
        assertAsyncAuthOk(HttpBasicAuthenticator("b", "user", "pass"), okTransport, exec)
        assertAsyncBearerWithTimeoutNoScheduler(okTransport, exec)
        assertAsyncBlockingOnChallengeFallback(exec)
    }

    private fun assertAsyncAuthOk(
        authenticator: Authenticator,
        transport: HttpTransport,
        exec: Executor,
    ) {
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(authenticator)
                        .defaultSecurity(SecurityRequirement.of(authenticator.scheme))
                        .build(),
                )
                .build()
        awaitResponse(pipeline.sendAsync(request("/auth"), RequestOptions.EMPTY, exec)).use {
            assertEquals(200, it.status.code)
        }
    }

    private fun assertAsyncBearerWithTimeoutNoScheduler(
        transport: HttpTransport,
        exec: Executor,
    ) {
        val bearer =
            HttpBearerAuthenticator(
                "bearer",
                TokenCredential { _, _ -> BearerToken("tok", null) },
            )
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("bearer"))
                        .build(),
                )
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
        awaitResponse(pipeline.sendAsync(request("/bearer"), opts, exec)).use {
            assertEquals(200, it.status.code)
        }
    }

    private fun assertAsyncBlockingOnChallengeFallback(exec: Executor) {
        val attempts = AtomicInteger(0)
        val transport =
            HttpTransport { req, call ->
                TransportFailures.checkBeforeSend(call)
                if (attempts.incrementAndGet() == 1) {
                    statusResponse(
                        req,
                        Status.UNAUTHORIZED,
                        Headers.builder().add(HttpHeaderName.WWW_AUTHENTICATE, "Custom realm=\"api\"").build(),
                    )
                } else {
                    TestExecutors.okResponse(req)
                }
            }
        val challengeAuth =
            object : Authenticator {
                override val scheme: String = "custom"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Custom v1").build()

                override fun onChallenge(
                    rejected: Request,
                    response: Response,
                    call: Call,
                    scopes: List<String>,
                ): Request = rejected.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Custom v2").build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(challengeAuth)
                        .defaultSecurity(SecurityRequirement.of("custom"))
                        .build(),
                )
                .build()
        awaitResponse(pipeline.sendAsync(request("/challenge"), RequestOptions.EMPTY, exec)).use {
            assertEquals(200, it.status.code)
        }
        assertEquals(2, attempts.get())
    }

    @Test
    fun `interceptor over async authenticator, redirect, retry, and blocking transport ignore ambient interrupts`() {
        val exec = ambientInterruptExecutor()
        assertAsyncInterceptorOverAsyncAuthenticator(exec)
        assertAsyncRedirectUnderAmbientInterrupt(exec)
        assertAsyncRetryAndBlockingTransportUnderAmbientInterrupt(exec)
    }

    private fun assertAsyncInterceptorOverAsyncAuthenticator(exec: Executor) {
        val bg = Executors.newSingleThreadExecutor()
        try {
            // The thread waits for an authenticator's stage; it runs a transport's exchange itself.
            val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(TestExecutors.authAwaiting { CompletableFuture.supplyAsync({ it }, bg) })
                    .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                    .build()
            awaitResponse(pipeline.sendAsync(request("/intercept"), RequestOptions.EMPTY, exec)).use {
                assertEquals(200, it.status.code)
            }
            // Ambient interrupt must not mask call-deadline checks while SyncDriver parks.
            // Dispatch on background `bg` (not inline on the JUnit thread) so awaitResponse's 5 s
            // bound deterministically catches a regression where SyncDriver stops checking deadlines.
            val bgAmbientExec =
                Executor { task ->
                    bg.execute {
                        Thread.currentThread().interrupt()
                        try {
                            task.run()
                        } finally {
                            Thread.interrupted()
                        }
                    }
                }
            val deadlinePipeline =
                HttpPipeline.builder(transport)
                    .install(TestExecutors.authAwaiting { CompletableFuture() })
                    .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                    .build()
            val deadlineOpts = RequestOptions.builder().timeout(Duration.ofMillis(40)).build()
            val future = deadlinePipeline.sendAsync(request("/intercept-deadline"), deadlineOpts, bgAmbientExec)
            try {
                org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
                    awaitResponse(future)
                }
            } finally {
                future.cancel(true)
            }
        } finally {
            bg.shutdownNow()
        }
    }

    private fun assertAsyncRedirectUnderAmbientInterrupt(exec: Executor) {
        val calls = AtomicInteger(0)
        val transport =
            HttpTransport { req, call ->
                TransportFailures.checkBeforeSend(call)
                if (calls.incrementAndGet() == 1) {
                    statusResponse(
                        req,
                        Status.FOUND,
                        Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example/target").build(),
                    )
                } else {
                    TestExecutors.okResponse(req)
                }
            }
        val pipeline = HttpPipeline.builder(transport).install(Redirect.builder().build()).build()
        awaitResponse(pipeline.sendAsync(request("/redir"), RequestOptions.EMPTY, exec)).use {
            assertEquals(200, it.status.code)
        }
        assertEquals(2, calls.get())
    }

    private fun assertAsyncRetryAndBlockingTransportUnderAmbientInterrupt(exec: Executor) {
        // Without scheduler: zero-delay retry exercises checkBeforeSend, classify, and checkFlagsAndDeadlinesAsync.
        val zeroAttempts = AtomicInteger(0)
        val zeroTransport =
            HttpTransport { req, call ->
                TransportFailures.checkBeforeSend(call)
                when (zeroAttempts.incrementAndGet()) {
                    1 -> throw TransportFailures.classify(IOException("transient-io"), call)
                    2 -> statusResponse(req, Status.SERVICE_UNAVAILABLE)
                    else -> TestExecutors.okResponse(req)
                }
            }
        val zeroPipeline =
            HttpPipeline.builder(zeroTransport)
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build())
                .build()
        awaitResponse(zeroPipeline.sendAsync(request("/retry-zero"), RequestOptions.EMPTY, exec)).use {
            assertEquals(200, it.status.code)
        }
        assertEquals(3, zeroAttempts.get())

        // With scheduler: non-zero backoff uses DelayLeaf and survives ambient executor interrupts.
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val schedAttempts = AtomicInteger(0)
        val schedTransport =
            HttpTransport { req, call ->
                TransportFailures.checkBeforeSend(call)
                when (schedAttempts.incrementAndGet()) {
                    1 -> throw TransportFailures.classify(IOException("transient-io"), call)
                    2 -> statusResponse(req, Status.SERVICE_UNAVAILABLE)
                    else -> TestExecutors.okResponse(req)
                }
            }
        val schedPipeline =
            HttpPipeline.builder(schedTransport)
                .clock(clock)
                .scheduler(scheduler)
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(10)).build())
                .build()
        val future = schedPipeline.sendAsync(request("/retry-sched"), RequestOptions.EMPTY, exec)
        scheduler.runAll()
        awaitResponse(future).use { assertEquals(200, it.status.code) }
        assertEquals(3, schedAttempts.get())
    }

    // ---- Cross-clock nested asTransport() deadlines ----

    @Test
    fun `nested asTransport with mismatched clocks honors live timeout without false DeadlineExceededException`() {
        for (outerFixed in listOf(true, false)) {
            val fixed = ManualClock()
            val outerClock: Clock = if (outerFixed) fixed else Clock.SYSTEM
            val innerClock: Clock = if (outerFixed) Clock.SYSTEM else fixed
            val leaf =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        TransportFailures.checkBeforeSend(call)
                        val rem = call.remainingTime()
                        assertNotNull(rem, "outerFixed=$outerFixed: nested call must see parent timeout")
                        assertTrue(rem > Duration.ofSeconds(1), "outerFixed=$outerFixed: remaining was $rem")
                        return TestExecutors.okResponse(request)
                    }

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> {
                        TransportFailures.checkBeforeSendAsync(call)
                        val rem = call.remainingTime()
                        assertNotNull(rem, "outerFixed=$outerFixed: async nested call must see parent timeout")
                        assertTrue(rem > Duration.ofSeconds(1), "outerFixed=$outerFixed: async remaining was $rem")
                        return CompletableFuture.completedFuture(TestExecutors.okResponse(request))
                    }
                }
            val inner = HttpPipeline.builder(leaf).clock(innerClock).executor(directExecutor).build()
            val outer =
                HttpPipeline.builder(inner.asTransport())
                    .clock(outerClock)
                    .executor(directExecutor)
                    .build()
            val opts = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
            outer.send(request("/cross-sync"), opts).use { assertEquals(200, it.status.code) }
            awaitResponse(outer.sendAsync(request("/cross-async"), opts)).use { assertEquals(200, it.status.code) }
        }
    }

    @Test
    fun `nested asTransport with mismatched clocks fails with DeadlineExceededException when outer expires`() {
        val outerFixed = ManualClock()
        val leafBlocking =
            HttpTransport { req, call ->
                outerFixed.advance(Duration.ofSeconds(6))
                TransportFailures.checkBeforeSend(call)
                TestExecutors.okResponse(req)
            }
        val innerBlocking = HttpPipeline.builder(leafBlocking).clock(Clock.SYSTEM).executor(directExecutor).build()
        val outerBlocking =
            HttpPipeline.builder(innerBlocking.asTransport())
                .clock(outerFixed)
                .executor(directExecutor)
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
            outerBlocking.send(request("/exp-sync"), opts)
        }

        val outerFixedAsync = ManualClock()
        val leafAsync =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = TestExecutors.okResponse(request)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    outerFixedAsync.advance(Duration.ofSeconds(6))
                    TransportFailures.checkBeforeSendAsync(call)
                    return CompletableFuture.completedFuture(TestExecutors.okResponse(request))
                }
            }
        val innerAsync = HttpPipeline.builder(leafAsync).clock(Clock.SYSTEM).executor(directExecutor).build()
        val outerAsync =
            HttpPipeline.builder(innerAsync.asTransport())
                .clock(outerFixedAsync)
                .executor(directExecutor)
                .build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
            awaitResponse(outerAsync.sendAsync(request("/exp-async"), opts))
        }
    }

    @Test
    fun `nested asTransport with outer Clock_SYSTEM and inner ManualClock expires cleanly`() {
        val innerFixed = ManualClock()
        val leaf =
            HttpTransport { req, call ->
                Thread.sleep(25L)
                TransportFailures.checkBeforeSend(call)
                TestExecutors.okResponse(req)
            }
        val inner = HttpPipeline.builder(leaf).clock(innerFixed).executor(directExecutor).build()
        val outer = HttpPipeline.builder(inner.asTransport()).clock(Clock.SYSTEM).executor(directExecutor).build()
        val opts = RequestOptions.builder().timeout(Duration.ofMillis(5)).build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
            outer.send(request("/sys-exp-sync"), opts)
        }
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
            awaitResponse(outer.sendAsync(request("/sys-exp-async"), opts))
        }
    }

    // ---- sendDirectWithCall parity: onCallFinish throw closes response & failure refuses late abort hooks ----

    @Test
    fun `sendDirectWithCall closes response if onCallFinish throws and refuses late abort hooks on failure`() {
        val body = CloseCountingResponseBody.ofText("fp2")
        val vmError = StackOverflowError("sink-oom-sim")
        val sink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.CALL_FINISHED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    throw vmError
                }
            }
        val okTransport = HttpTransport { req, _ -> statusResponse(req, Status.OK, body = body) }
        val okPipeline = HttpPipeline.emptyBuilder(okTransport).addEventSink(sink).build()
        val thrown = assertFailsWith<StackOverflowError> { okPipeline.send(request("/fp2-finish")) }
        assertSame(vmError, thrown)
        assertEquals(1, body.closeCount, "sendDirectWithCall must close delivered Response when onCallFinish throws")

        val capturedCall = AtomicReference<Call?>()
        val failingTransport =
            HttpTransport { _, call ->
                capturedCall.set(call)
                throw IOException("boom")
            }
        val failPipeline = HttpPipeline.emptyBuilder(failingTransport).addEventSink(noopSink()).build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { failPipeline.send(request("/fp2-fail")) }
        val lateHookRuns = AtomicInteger(0)
        capturedCall.get()!!.onAbort { lateHookRuns.incrementAndGet() }
        assertEquals(1, lateHookRuns.get(), "sendDirectWithCall failure path must refuse late abort hooks")
    }

    // ---- Error-exit closeSuppressing & VirtualMachineError promotion ----

    @Test
    fun `closeSuppressing attaches non-VM close errors and promotes VirtualMachineError across stages`() {
        assertEngineHookCloseSuppression(vmCloseError = false)
        assertEngineHookCloseSuppression(vmCloseError = true)
        assertRedirectCloseSuppression(vmCloseError = false)
        assertRedirectCloseSuppression(vmCloseError = true)
        assertPeekCloseSuppression(vmCloseError = false)
        assertPeekCloseSuppression(vmCloseError = true)
    }

    private fun assertEngineHookCloseSuppression(vmCloseError: Boolean) {
        val primary = IOException("response-hook-failed")
        val closeErr: Throwable = if (vmCloseError) StackOverflowError("close-vm") else IOException("close-io")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                statusResponse(req, Status.OK, body = throwingCloseBody(closeErr))
            }
        val pipeline =
            HttpPipeline.emptyBuilder(transport)
                .onResponse(Position.CALL) { _, _ -> throw primary }
                .build()
        val thrown = assertFailsWith<Throwable> { pipeline.send(request("/hook-close")) }
        val inspected = if (vmCloseError) thrown else org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(thrown)
        assertCloseSuppressionOutcome(inspected, primary, closeErr, vmCloseError, "Engine.runPositionWithPostHooks")
    }

    private fun assertRedirectCloseSuppression(vmCloseError: Boolean) {
        val primary = IllegalStateException("redirect-predicate-failed")
        val closeErr: Throwable = if (vmCloseError) StackOverflowError("close-vm") else IOException("close-io")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                statusResponse(
                    req,
                    Status.FOUND,
                    Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example/next").build(),
                    body = throwingCloseBody(closeErr),
                )
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Redirect.builder().redirectPredicate { throw primary }.build())
                .build()
        val thrown = assertFailsWith<Throwable> { pipeline.send(request("/redir-close")) }
        assertCloseSuppressionOutcome(thrown, primary, closeErr, vmCloseError, "RedirectStage")
    }

    private fun assertPeekCloseSuppression(vmCloseError: Boolean) {
        val primary = IOException("source-failed")
        val closeErr: Throwable = if (vmCloseError) StackOverflowError("close-vm") else IOException("close-io")
        val body =
            object : ResponseBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource = throw primary

                override fun close() {
                    throw closeErr
                }
            }
        val resp = statusResponse(request("/peek-close"), Status.OK, body = body)
        val thrown = assertFailsWith<Throwable> { resp.peek(16) }
        assertCloseSuppressionOutcome(thrown, primary, closeErr, vmCloseError, "ResponseExtensions.peek")
    }

    private fun assertCloseSuppressionOutcome(
        thrown: Throwable,
        primary: Throwable,
        closeErr: Throwable,
        vmCloseError: Boolean,
        site: String,
    ) {
        if (vmCloseError) {
            assertSame(closeErr, thrown, "$site must promote VirtualMachineError from close()")
            assertTrue(thrown.suppressed.any { it === primary }, "$site must attach primary as suppressed")
        } else {
            assertSame(primary, thrown, "$site must keep primary throwable")
            assertTrue(thrown.suppressed.any { it === closeErr }, "$site must attach close error as suppressed")
        }
    }

    // ---- Response.decode on empty body closes response ----

    @Test
    fun `Response decode on empty body closes response and releases abortHandle`() {
        val resp = statusResponse(request("/no-content"), Status.NO_CONTENT, body = ResponseBody.EMPTY)
        resp.abortHandle = Runnable { }
        val serde =
            object : Serde {
                override val mediaType: MediaType = MediaType.APPLICATION_JSON

                override fun <T : Any> encode(
                    value: T,
                    type: TypeRef<T>,
                    output: OutputStream,
                ): Unit = throw UnsupportedOperationException()

                override fun <T : Any> decode(
                    input: InputStream,
                    type: TypeRef<T>,
                ): T = throw UnsupportedOperationException()
            }
        assertFailsWith<SerdeException> { resp.decode(serde, TypeRef.of(String::class.java)) }
        assertNull(resp.abortHandle, "decode on empty body must close Response and clear abortHandle")
    }

    // ---- External delegating HttpTransport overriding isNonBlocking() ----

    @Test
    fun `delegating HttpTransport isNonBlocking classifies accurately in describe, fastPath, and asTransport`() {
        val blockingDelegate = HttpTransport { req, _ -> TestExecutors.okResponse(req) }
        val asyncDelegate =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = TestExecutors.okResponse(request)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> = CompletableFuture.completedFuture(TestExecutors.okResponse(request))
            }

        class DelegatingTransport(
            private val delegate: HttpTransport,
        ) : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response = delegate.execute(request, call)

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response>? = delegate.executeAsync(request, call)

            override fun isNonBlocking(): Boolean = delegate.isNonBlocking()
        }

        val wrappedBlocking = DelegatingTransport(blockingDelegate)
        val wrappedAsync = DelegatingTransport(asyncDelegate)

        assertFalse(wrappedBlocking.isNonBlocking())
        assertTrue(wrappedAsync.isNonBlocking())

        val blockingPipeline = HttpPipeline.emptyBuilder(wrappedBlocking).build()
        val asyncPipeline = HttpPipeline.emptyBuilder(wrappedAsync).build()

        assertTrue(blockingPipeline.describe().contains("(blocking)"), blockingPipeline.describe())
        assertTrue(asyncPipeline.describe().contains("(non-blocking)"), asyncPipeline.describe())
        assertTrue(blockingPipeline.plan.canUseFastPath, "blocking delegating transport must keep fast path")
        assertFalse(asyncPipeline.plan.canUseFastPath, "non-blocking delegating transport must skip sync fast path")
        assertFalse(blockingPipeline.asTransport().isNonBlocking())
        assertNull(blockingPipeline.asTransport().executeAsync(request("/t"), Call.NONE))
        assertTrue(asyncPipeline.asTransport().isNonBlocking())
        val stage = asyncPipeline.asTransport().executeAsync(request("/t"), Call.NONE)
        assertNotNull(stage)
        stage.toCompletableFuture().get(5, TimeUnit.SECONDS).close()
    }

    @Test
    fun `cross-clock withEarliestDeadline distinguishes call vs attempt deadlines accurately`() {
        val outerClock = ManualClock()
        val innerClock = ManualClock()
        // Offset innerClock far ahead of outerClock (mimicking Clock.SYSTEM vs ManualClock(0)).
        innerClock.advance(Duration.ofHours(24))

        val opts =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(60))
                .attemptTimeout(Duration.ofSeconds(2))
                .build()
        val outer = Call(Call.nextId(), opts, outerClock)
        val innerCallOnly = Call(Call.nextId(), RequestOptions.EMPTY, innerClock, parent = outer)

        // Only call deadline active (60s)
        innerCallOnly.withEarliestDeadline { ownerClock, deadline, isCall ->
            assertSame(outerClock, ownerClock, "ownerClock must be outerClock")
            assertTrue(isCall, "call deadline alone must report isCallDeadline=true")
            assertEquals(Duration.ofSeconds(60).toNanos(), remainingOnClock(deadline, ownerClock.nanoTime()))
        }

        // Start shorter attempt deadline (2s < 60s) before creating child: child snapshots attempt deadline
        outer.startAttemptDeadline()
        val innerWithAttempt = Call(Call.nextId(), RequestOptions.EMPTY, innerClock, parent = outer)
        innerWithAttempt.withEarliestDeadline { ownerClock, deadline, isCall ->
            assertSame(outerClock, ownerClock, "ownerClock must be outerClock")
            assertFalse(isCall, "shorter attempt deadline must report isCallDeadline=false")
            assertEquals(Duration.ofSeconds(2).toNanos(), remainingOnClock(deadline, ownerClock.nanoTime()))
        }

        // Live Clock.SYSTEM inner vs ManualClock(0) outer: zero drift via withEarliestDeadline
        outer.stopAttemptDeadline()
        val liveInnerCallOnly = Call(Call.nextId(), RequestOptions.EMPTY, Clock.SYSTEM, parent = outer)
        liveInnerCallOnly.withEarliestDeadline { ownerClock, _, isCall ->
            assertSame(outerClock, ownerClock)
            assertTrue(isCall, "withEarliestDeadline must classify outer ManualClock call deadline with live inner")
        }
        outer.startAttemptDeadline()
        val liveInnerWithAttempt = Call(Call.nextId(), RequestOptions.EMPTY, Clock.SYSTEM, parent = outer)
        liveInnerWithAttempt.withEarliestDeadline { ownerClock, _, isCall ->
            assertSame(outerClock, ownerClock)
            assertFalse(isCall, "withEarliestDeadline must classify outer ManualClock attempt deadline with live inner")
        }
    }

    private fun throwingCloseBody(closeError: Throwable): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = 0L

            override fun source(): BufferedSource = Io.provider.source(ByteArray(0))

            override fun close() {
                throw closeError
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
