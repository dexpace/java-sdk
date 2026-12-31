/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.ContextScope
import org.dexpace.sdk.core.instrumentation.ContextSnapshot
import org.dexpace.sdk.core.instrumentation.NoopSpan
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.instrumentation.TracingScope
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.awaitCondition
import org.dexpace.sdk.core.testing.recordingEventSink
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A context propagator or tracer that throws around an engine segment ends the call: its future
 * completes and every response it holds is closed (PIPE-52, PIPE-57, ASYNC-2, SEAM-30).
 */
class SegmentFailureTest {
    private val sampleReq = TestExecutors.sampleRequest("/segment-failure")
    private val body = CloseCountingResponseBody.ofText("held")
    private lateinit var pool: ExecutorService

    @BeforeTest
    fun setUp() {
        pool = Executors.newSingleThreadExecutor()
    }

    @AfterTest
    fun tearDown() {
        pool.shutdownNow()
    }

    @Test
    fun `a restore that throws before the call starts fails the future and sends nothing`() {
        val boom = IllegalStateException("restore")
        val transport = respondingTransport()
        val future = propagating(transport, restoreFailingAt(1, boom)).sendAsync(sampleReq)
        assertSame(boom, failureOf(future))
        assertEquals(0, transport.requestCount)
    }

    @Test
    fun `a scope close that throws after the call succeeded fails the future and closes the response`() {
        val boom = IllegalStateException("close")
        val future = propagating(respondingTransport(), closeFailingAt(1, boom)).sendAsync(sampleReq)
        assertSame(boom, failureOf(future))
        assertEquals(1, body.closeCount)
    }

    @Test
    fun `a scope close that throws after the call failed is attached to the call's own failure`() {
        val boom = IllegalStateException("close")
        val callFailure = IllegalArgumentException("call")
        val transport = FakeHttpTransport().respond { _, _ -> throw callFailure }
        val failure = failureOf(propagating(transport, closeFailingAt(1, boom)).sendAsync(sampleReq))
        assertSame(callFailure, failure)
        assertEquals(listOf<Throwable>(boom), failure.suppressed.toList())
    }

    @Test
    fun `a scope close that throws while a stage is pending ends the call and closes the late response`() {
        val boom = IllegalStateException("close")
        val stage = CompletableFuture<Response>()
        val transport = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage }
        val future = propagating(transport, closeFailingAt(1, boom)).sendAsync(sampleReq)
        assertSame(boom, failureOf(future))
        stage.complete(TestExecutors.okResponse(sampleReq, body))
        assertEquals(1, body.closeCount)
    }

    @Test
    fun `a restore that throws on a resumption fails the future and closes the carried response`() {
        val boom = IllegalStateException("restore")
        val stage = CompletableFuture<Response>()
        val sent = CountDownLatch(1)
        val transport =
            FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage.also { sent.countDown() } }
        val future = propagating(transport, restoreFailingAt(2, boom)).sendAsync(sampleReq)
        assertTrue(sent.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        awaitDependent(stage)
        stage.complete(TestExecutors.okResponse(sampleReq, body))
        assertSame(boom, failureOf(future))
        assertEquals(1, body.closeCount)
    }

    @Test
    fun `a scope close that throws after a resumption suspended again ends the call`() {
        val boom = IllegalStateException("close")
        val first = CompletableFuture<Response>()
        val transport =
            FakeHttpTransport(nonBlocking = true)
                .enqueueHandler { _, _ -> first }
                .enqueueHandler { _, _ -> CompletableFuture() }
        val future = propagating(transport, closeFailingAt(2, boom)).sendAsync(sampleReq)
        awaitDependent(first)
        first.completeExceptionally(IOException("retried"))
        assertSame(boom, failureOf(future))
    }

    @Test
    fun `a capture that throws fails the future instead of the caller, from every sender`() {
        val boom = IllegalStateException("capture")
        val transport = respondingTransport()
        val failing = AtomicInteger()
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(pool)
                .addContextPropagator { if (failing.get() == 1) throw boom else ContextSnapshot { ContextScope { } } }
                .intercept(Position.CALL) { req, chain ->
                    failing.set(1)
                    val side = chain.call.detachedSideSender.sendAsync(req)
                    failing.set(0)
                    assertSame(boom, failureOf(side))
                    chain.proceed(req)
                }.build()
        pipeline.sendAsync(sampleReq).get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
        assertEquals(1, transport.requestCount)

        failing.set(1)
        assertSame(boom, failureOf(pipeline.sendAsync(sampleReq)))
    }

    @Test
    fun `a cancellation a propagator throws does not read as the caller's`() {
        val foreign = CancellationException("foreign")
        val capturing =
            HttpPipeline.builder(respondingTransport()).executor(pool).addContextPropagator { throw foreign }.build()
        val restoring = propagating(respondingTransport(), restoreFailingAt(1, foreign))
        for (pipeline in listOf(capturing, restoring)) {
            val future = pipeline.sendAsync(sampleReq)
            val failure = failureOf(future)
            assertFalse(
                assertIs<org.dexpace.sdk.core.errors.TransportException>(failure).mayHaveReachedServer,
                "pre-send propagator capture/restore failure must report reached=false",
            )
            val wire = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(failure)
            assertSame(foreign, wire.cause)
            assertFalse(future.isCancelled)
        }
    }

    @Test
    fun `a cancellation a scope close throws does not read as the caller's, whenever it is thrown`() {
        val foreign = CancellationException("foreign")
        // Close 1 with the stage pending or done, and close 2 after a resumption that suspended again.
        val pending = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> CompletableFuture() }
        val resumed =
            FakeHttpTransport(nonBlocking = true)
                .enqueueHandler { _, _ -> CompletableFuture<Response>().also { failLater(it) } }
                .enqueueHandler { _, _ -> CompletableFuture() }
        val futures =
            listOf(
                propagating(pending, closeFailingAt(1, foreign)).sendAsync(sampleReq),
                propagating(respondingTransport(), closeFailingAt(1, foreign)).sendAsync(sampleReq),
                propagating(resumed, closeFailingAt(2, foreign)).sendAsync(sampleReq),
            )
        for ((index, future) in futures.withIndex()) {
            val wire = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(failureOf(future), "case $index")
            assertSame<Throwable?>(foreign, wire.cause, "case $index")
            assertFalse(future.isCancelled, "case $index")
        }
    }

    @Test
    fun `a cancellation an executor throws on a call's first task or a resumption does not read as the caller's`() {
        val foreign = CancellationException("foreign")
        val onFirstTask = HttpPipeline.builder(respondingTransport()).executor { throw foreign }.build()
        val tasks = AtomicInteger()
        val stage = CompletableFuture<Response>()
        val onResumption =
            HttpPipeline.builder(FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage })
                .executor { if (tasks.incrementAndGet() == 1) it.run() else throw foreign }
                .build()
        val futures = listOf(onFirstTask.sendAsync(sampleReq), onResumption.sendAsync(sampleReq))
        stage.complete(TestExecutors.okResponse(sampleReq, body))
        futures.forEach { assertForeignCancellation(foreign, it, expectWireWrapper = true) }
    }

    @Test
    fun `a cancellation an executor throws does not read as the caller's for a handler or a fork`() {
        val foreign = CancellationException("foreign")
        val tasks = AtomicInteger()
        // The send is the executor's first task and the handler its second.
        val handled =
            HttpPipeline.builder(respondingTransport())
                .executor { if (tasks.incrementAndGet() == 1) it.run() else throw foreign }
                .build()
                .sendAsync(sampleReq, ResponseHandler { it.status.code })
        assertForeignCancellation(foreign, handled, expectWireWrapper = true)
        assertEquals(1, body.closeCount)

        var fork: CompletableFuture<String>? = null
        val forking =
            HttpPipeline.builder(respondingTransport())
                .executor { throw foreign }
                .intercept(Position.CALL) { req, chain ->
                    fork = chain.call.fork { "never" }
                    chain.proceed(req)
                }.build()
        forking.send(sampleReq).close()
        assertForeignCancellation(foreign, checkNotNull(fork), expectWireWrapper = false)
    }

    private fun assertForeignCancellation(
        foreign: CancellationException,
        future: CompletableFuture<*>,
        expectWireWrapper: Boolean,
    ) {
        val failure = failureOf(future)
        val wire =
            if (expectWireWrapper) {
                org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(failure)
            } else {
                assertIs<IOException>(failure)
            }
        assertSame<Throwable?>(foreign, wire.cause)
        assertFalse(future.isCancelled)
    }

    @Test
    fun `a cancelled blocking call keeps the cancellation a plugin reports`() {
        val stopped = CancellationException("stopped by the caller")
        val byInterceptor: (HttpPipeline.Builder) -> HttpPipeline.Builder = {
            it.intercept(Position.CALL) { req, chain ->
                try {
                    chain.proceed(req)
                } catch (_: InterruptedIOException) {
                    throw stopped
                }
            }
        }
        // An interceptor parks in its own proceed, so only a failure hook sees the call itself suspend.
        val byHook: (HttpPipeline.Builder) -> HttpPipeline.Builder = {
            it.onFailure(Position.CALL) { _, _ -> throw stopped }
        }
        for (isAsyncTransport in listOf(false, true)) {
            assertSame<Throwable?>(stopped, interruptedSend(isAsyncTransport, byInterceptor), "$isAsyncTransport")
            assertSame<Throwable?>(stopped, interruptedSend(isAsyncTransport, byHook), "$isAsyncTransport")
        }
    }

    /** Interrupts a blocking call waiting on its transport and returns what `send` threw. */
    private fun interruptedSend(
        isAsyncTransport: Boolean,
        configure: (HttpPipeline.Builder) -> HttpPipeline.Builder,
    ): Throwable? {
        val sending = CountDownLatch(1)
        val transport =
            FakeHttpTransport(nonBlocking = isAsyncTransport).enqueueHandler { _, _ ->
                CompletableFuture<Response>().also { sending.countDown() }
            }
        val pipeline = configure(HttpPipeline.builder(transport)).build()
        val surfaced = LinkedBlockingQueue<Throwable>()
        val caller =
            thread(isDaemon = true) {
                try {
                    pipeline.send(sampleReq)
                } catch (t: Throwable) {
                    surfaced.add(t)
                }
            }
        assertTrue(sending.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        caller.interrupt()
        return surfaced.poll(FAILSAFE_SECONDS, TimeUnit.SECONDS)
    }

    @Test
    fun `a cancellation a call span's scope close throws fails a blocking call as an I-O error`() {
        for (isPending in listOf(false, true)) {
            val foreign = CancellationException("foreign")
            val pipeline =
                HttpPipeline.builder(respondingTransport())
                    .apply { if (isPending) install(TestExecutors.authAwaiting { CompletableFuture() }) }
                    .configureCallSpan(spanLifecycle(onScopeClose = { throw foreign }))
                    .build()
            val wire =
                org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(
                    failureOf(pool.submit<Response> { pipeline.send(sampleReq) }),
                    "pending=$isPending",
                )
            assertSame<Throwable?>(foreign, wire.cause, "pending=$isPending")
        }
    }

    @Test
    fun `a cancellation a tracer throws fails a blocking and an async call alike`() {
        for (failsAtStart in listOf(true, false)) {
            for (isPending in listOf(false, true)) {
                for (isAsyncDriver in listOf(false, true)) {
                    val label = "start=$failsAtStart, pending=$isPending, async=$isAsyncDriver"
                    val foreign = CancellationException("foreign")
                    val transport =
                        if (isPending) {
                            FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ ->
                                CompletableFuture<Response>().also { answerLater(it) }
                            }
                        } else {
                            respondingTransport()
                        }
                    val tracer = CancellingTracer(foreign, failsAtStart)
                    val pipeline =
                        HttpPipeline.builder(transport)
                            .install(Tracing.create(tracer))
                            .executor(pool)
                            .build()
                    val future: Future<*> =
                        if (isAsyncDriver) {
                            pipeline.sendAsync(sampleReq)
                        } else {
                            pool.submit<Response> { pipeline.send(sampleReq) }
                        }
                    val wire = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(failureOf(future), label)
                    assertSame<Throwable?>(foreign, wire.cause, label)
                }
            }
        }
    }

    /** Throws [failure] when a call's span starts, else when it ends. */
    private class CancellingTracer(
        private val failure: CancellationException,
        private val failsAtStart: Boolean,
    ) : Tracer {
        override fun startSpan(
            name: String,
            attributes: Map<String, Any>,
        ): Span {
            if (failsAtStart) throw failure
            return object : Span by NoopSpan {
                override val isRecording: Boolean = true

                override fun end() = throw failure

                override fun end(throwable: Throwable) = throw failure
            }
        }
    }

    @Test
    fun `a scope close that throws once the call ended leaves its outcome and reaches the executor`() {
        val boom = IllegalStateException("close")
        val stage = CompletableFuture<Response>()
        val reachedExecutor = LinkedBlockingQueue<Throwable>()
        val transport = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage }
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(reportingExecutor(reachedExecutor))
                .addContextPropagator(closeFailingAt(2, boom))
                .build()
        val future = pipeline.sendAsync(sampleReq)
        awaitDependent(stage)
        stage.complete(TestExecutors.okResponse(sampleReq, body))
        future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
        assertSame<Throwable?>(boom, reachedExecutor.poll(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        assertEquals(1, body.closeCount)
    }

    @Test
    fun `a virtual-machine error from a scope close fails the call and leaves the executor's task`() {
        val fatal = OutOfMemoryError("close")
        val reachedExecutor = LinkedBlockingQueue<Throwable>()
        val transport = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> CompletableFuture() }
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(reportingExecutor(reachedExecutor))
                .addContextPropagator { ContextSnapshot { closingOnce(fatal) } }
                .build()
        val future = pipeline.sendAsync(sampleReq)
        assertSame<Throwable?>(fatal, reachedExecutor.poll(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        assertSame(fatal, failureOf(future))
    }

    @Test
    fun `a call span whose scope close throws closes the response on both drivers`() {
        TestExecutors.forEachDriver { send, driver ->
            val held = CloseCountingResponseBody.ofText("held")
            val boom = IllegalStateException("scope")
            val pipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req, held) })
                    .configureCallSpan(spanLifecycle(onScopeClose = { throw boom }))
                    .build()
            assertSame(boom, assertFailsWith<IllegalStateException>(driver) { send(pipeline, sampleReq) })
            assertEquals(1, held.closeCount, driver)
        }
    }

    @Test
    fun `a call span whose scope close throws around a wait ends a blocking call and closes its response`() {
        // Close 1 ends the segment that waits on the stage, close 2 the one that resumes and sends.
        for (failingClose in 1..2) {
            val held = CloseCountingResponseBody.ofText("held")
            val boom = IllegalStateException("scope")
            val stage = CompletableFuture<Request>()
            val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req, held) }
            val closes = AtomicInteger()
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(TestExecutors.authAwaiting { stage })
                    .configureCallSpan(
                        spanLifecycle(onScopeClose = { if (closes.incrementAndGet() == failingClose) throw boom }),
                    ).build()
            val sent = pool.submit<Response> { pipeline.send(sampleReq) }
            awaitDependent(stage)
            stage.complete(sampleReq)
            assertSame(boom, failureOf(sent), "close $failingClose")
            assertEquals(failingClose - 1, transport.requestCount, "close 1 ends the call before it sends")
            assertEquals(transport.requestCount, held.closeCount, "close $failingClose")
        }
    }

    @Test
    fun `a call span whose scope close throws after a wait loses no failure of a blocking call`() {
        // A virtual-machine error outranks the call's own failure; anything else is attached to it.
        for (boom in listOf(IllegalStateException("scope"), OutOfMemoryError("scope"))) {
            val refused = IOException("refused")
            val stage = CompletableFuture<Request>()
            val closes = AtomicInteger()
            val pipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { _, _ -> throw refused })
                    .install(TestExecutors.authAwaiting { stage })
                    .defaults(RequestOptions.builder().maxRetries(0).build())
                    .configureCallSpan(spanLifecycle(onScopeClose = { if (closes.incrementAndGet() == 2) throw boom }))
                    .build()
            val sent = pool.submit<Response> { pipeline.send(sampleReq) }
            awaitDependent(stage)
            stage.complete(sampleReq)
            val surfaced = failureOf(sent)
            val (callFailure, scopeFailure) =
                if (boom is Error) {
                    surfaced.suppressed.single() to surfaced
                } else {
                    val wire = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(surfaced)
                    wire to wire.suppressed.single()
                }
            assertSame<Throwable?>(refused, callFailure.cause, "$boom")
            assertSame<Throwable>(boom, scopeFailure)
        }
    }

    @Test
    fun `a scope close that throws as an interceptor's proceed ends does not cancel the call`() {
        for (isAsyncDriver in listOf(false, true)) {
            val refused = IOException("refused")
            val boom = IllegalStateException("scope")
            val stage = CompletableFuture<Request>()
            val calls = AtomicReference<Call>()
            val refusing = FakeHttpTransport().respond { _, _ -> throw refused }
            val pipeline =
                proceedingPipeline(stage, refusing, boom) { it.also { calls.set(it.call) }.proceed(sampleReq) }
            val sent = sending(pipeline, isAsyncDriver)
            awaitDependent(stage)
            stage.complete(sampleReq)
            val wire =
                org.dexpace.sdk.core.testing.unwrapWireCause<NetworkException>(
                    failureOf(sent),
                    "async=$isAsyncDriver",
                )
            assertSame<Throwable?>(refused, wire.cause)
            assertSame<Throwable>(boom, wire.suppressed.single())
            assertFalse(calls.get().isCancelled, "nothing cancelled the call")
        }
    }

    @Test
    fun `an interceptor can recover from a scope close that throws as its proceed ends`() {
        for (isAsyncDriver in listOf(false, true)) {
            val original = CloseCountingResponseBody.ofText("original")
            val stage = CompletableFuture<Request>()
            val answering = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req, original) }
            val pipeline =
                proceedingPipeline(stage, answering, IllegalStateException("scope")) { chain ->
                    try {
                        chain.proceed(sampleReq)
                    } catch (_: IllegalStateException) {
                        TestExecutors.okResponse(sampleReq, body)
                    }
                }
            val closedBefore = body.closeCount
            val sent = sending(pipeline, isAsyncDriver)
            awaitDependent(stage)
            stage.complete(sampleReq)
            val response = sent.get(FAILSAFE_SECONDS, TimeUnit.SECONDS)
            assertSame<Any?>(body, response.body, "async=$isAsyncDriver")
            assertEquals(1, original.closeCount, "the response the failure replaced must be closed")
            assertEquals(closedBefore, body.closeCount, "the fallback must arrive open")
            response.close()
        }
    }

    /** Runs [interceptor] around a transport answering with [stage]; the first scope to close throws [boom]. */
    private fun proceedingPipeline(
        stage: CompletableFuture<Request>,
        transport: FakeHttpTransport,
        boom: RuntimeException,
        interceptor: (Chain) -> Response,
    ): HttpPipeline {
        val closes = AtomicInteger()
        return HttpPipeline.builder(transport)
            .install(TestExecutors.authAwaiting { stage })
            .defaults(RequestOptions.builder().maxRetries(0).build())
            .configureCallSpan(spanLifecycle(onScopeClose = { if (closes.incrementAndGet() == 1) throw boom }))
            .intercept(Position.CALL) { _, chain -> interceptor(chain) }
            .executor(pool)
            .build()
    }

    private fun sending(
        pipeline: HttpPipeline,
        isAsyncDriver: Boolean,
    ): Future<Response> =
        if (isAsyncDriver) pipeline.sendAsync(sampleReq) else pool.submit<Response> { pipeline.send(sampleReq) }

    @Test
    fun `a virtual-machine error from a later scope close outranks an earlier close's failure`() {
        val first = IllegalStateException("first close")
        val fatal = OutOfMemoryError("second close")
        val closes = AtomicInteger()
        val pipeline =
            HttpPipeline.builder(respondingTransport())
                .install(TestExecutors.authAwaiting { CompletableFuture() })
                .configureCallSpan(
                    spanLifecycle(onScopeClose = { throw if (closes.incrementAndGet() == 1) first else fatal }),
                ).build()
        val sent = pool.submit<Response> { pipeline.send(sampleReq) }
        assertSame(fatal, failureOf(sent))
        assertEquals(listOf<Throwable>(first), fatal.suppressed.toList())
    }

    @Test
    fun `a fork whose scope close throws fails and closes the response it computed`() {
        val held = CloseCountingResponseBody.ofText("held")
        val boom = IllegalStateException("close")
        val forking = ThreadLocal.withInitial { false }
        val pipeline =
            HttpPipeline.builder(respondingTransport())
                .executor(pool)
                .addContextPropagator { ContextSnapshot { ContextScope { if (forking.get()) throw boom } } }
                .intercept(Position.CALL) { req, chain ->
                    val fork =
                        chain.call.fork {
                            forking.set(true)
                            TestExecutors.okResponse(req, held)
                        }
                    // The pool's one thread is this one, so the fork runs here as it is awaited.
                    assertSame(boom, failureOf(fork))
                    forking.set(false)
                    chain.proceed(req)
                }.build()
        pipeline.sendAsync(sampleReq).get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
        assertEquals(1, held.closeCount)
    }

    @Test
    fun `a capture that throws fails the token request a credential sends, not the credential`() {
        val boom = IllegalStateException("capture")
        val failing = AtomicInteger()
        val tokenRequest = AtomicReference<CompletableFuture<Response>>()
        val credential =
            TokenCredential { _, sender ->
                failing.set(1)
                tokenRequest.set(sender.sendAsync(sampleReq))
                failing.set(0)
                BearerToken("token", null)
            }
        val pipeline =
            HttpPipeline.builder(respondingTransport())
                .executor(pool)
                .addContextPropagator { if (failing.get() == 1) throw boom else ContextSnapshot { ContextScope { } } }
                .install(
                    Auth.builder()
                        .addAuthenticator(HttpBearerAuthenticator("oauth", credential))
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                ).build()
        pipeline.send(sampleReq).close()
        assertSame(boom, failureOf(tokenRequest.get()))
    }

    @Test
    fun `a call span that throws when it ends closes the response and finishes the call once`() {
        TestExecutors.forEachDriver { send, driver ->
            val held = CloseCountingResponseBody.ofText("held")
            val boom = IllegalStateException("end")
            val ends = AtomicInteger()
            val finished = CopyOnWriteArrayList<Any>()
            val pipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req, held) })
                    .configureCallSpan(spanLifecycle(endFailure = boom, ends = ends))
                    .addEventSink(finishedSink(finished))
                    .build()
            assertSame(boom, assertFailsWith<IllegalStateException>(driver) { send(pipeline, sampleReq) })
            assertEquals(1, held.closeCount, driver)
            assertEquals(1, ends.get(), "$driver: the span must end once")
            assertEquals(1, finished.size, "$driver: CallFinished must be raised once")
        }
    }

    private fun respondingTransport(): FakeHttpTransport =
        FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req, body) }

    private fun propagating(
        transport: FakeHttpTransport,
        propagator: ContextPropagator,
    ): HttpPipeline = HttpPipeline.builder(transport).executor(pool).addContextPropagator(propagator).build()

    /** Runs tasks on [pool], reporting what one throws, which the pool would only print. */
    private fun reportingExecutor(thrown: LinkedBlockingQueue<Throwable>): Executor =
        Executor { task ->
            pool.execute {
                try {
                    task.run()
                } catch (t: Throwable) {
                    thrown.add(t)
                }
            }
        }

    private val fatalCloses = AtomicInteger()

    private fun closingOnce(failure: Error): ContextScope =
        ContextScope { if (fatalCloses.incrementAndGet() == 1) throw failure }

    /** Fails [stage] with a retryable error once the engine waits on it. */
    private fun failLater(stage: CompletableFuture<Response>) {
        thread(isDaemon = true) {
            awaitDependent(stage)
            stage.completeExceptionally(IOException("retried"))
        }
    }

    /** Answers [stage] once the engine waits on it. */
    private fun answerLater(stage: CompletableFuture<Response>) {
        thread(isDaemon = true) {
            awaitDependent(stage)
            stage.complete(TestExecutors.okResponse(sampleReq, body))
        }
    }

    private fun restoreFailingAt(
        segment: Int,
        failure: RuntimeException,
    ): ContextPropagator {
        val restores = AtomicInteger()
        return ContextPropagator {
            ContextSnapshot { if (restores.incrementAndGet() == segment) throw failure else ContextScope { } }
        }
    }

    private fun closeFailingAt(
        segment: Int,
        failure: RuntimeException,
    ): ContextPropagator {
        val closes = AtomicInteger()
        return ContextPropagator {
            ContextSnapshot { ContextScope { if (closes.incrementAndGet() == segment) throw failure } }
        }
    }

    private fun spanLifecycle(
        onScopeClose: () -> Unit = {},
        endFailure: RuntimeException? = null,
        ends: AtomicInteger = AtomicInteger(),
    ): CallSpanLifecycle =
        object : CallSpanLifecycle {
            override fun start(
                call: Call,
                request: Request,
            ): Span =
                object : Span by NoopSpan {
                    override fun makeCurrent(): TracingScope = TracingScope { onScopeClose() }
                }

            override fun finish(
                span: Span,
                response: Response?,
                error: Throwable?,
            ) {
                ends.incrementAndGet()
                endFailure?.let { throw it }
            }
        }

    private fun finishedSink(finished: MutableList<Any>): EventSink =
        recordingEventSink(CoreEvents.CALL_FINISHED, finished)

    private fun failureOf(future: Future<*>): Throwable =
        checkNotNull(
            assertFailsWith<ExecutionException> { future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }.cause,
        )

    // Polling numberOfDependents is required here (#606) because no test hook runs when the engine
    // waits on the stage without coupling the test to a specific CompletionStage method.
    private fun awaitDependent(stage: CompletableFuture<*>) {
        awaitCondition(
            description = "the engine to wait on the stage",
            timeoutMs = TimeUnit.SECONDS.toMillis(FAILSAFE_SECONDS),
            pollMillis = 1L,
        ) {
            stage.numberOfDependents > 0
        }
    }

    private companion object {
        // Bounds a wait that hangs when a segment's failure never reaches the future.
        const val FAILSAFE_SECONDS = 10L
    }
}
