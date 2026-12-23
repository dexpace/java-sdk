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
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.ContextScope
import org.dexpace.sdk.core.instrumentation.NoopSpan
import org.dexpace.sdk.core.instrumentation.Restorer
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.TracingScope
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
        Io.installProvider(OkioIoProvider)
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
        assertEquals(0, transport.callCount)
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
        val transport = FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ -> stage }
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
            FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ -> stage.also { sent.countDown() } }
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
            FakeHttpTransport(asyncMode = true)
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
                .propagate { if (failing.get() == 1) throw boom else Restorer { ContextScope { } } }
                .intercept(Position.CALL) { req, chain ->
                    failing.set(1)
                    val side = chain.call.sideSender.sendAsync(req)
                    failing.set(0)
                    assertSame(boom, failureOf(side))
                    chain.proceed(req)
                }.build()
        pipeline.sendAsync(sampleReq).get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
        assertEquals(1, transport.callCount)

        failing.set(1)
        assertSame(boom, failureOf(pipeline.sendAsync(sampleReq)))
    }

    @Test
    fun `a cancellation a propagator throws does not read as the caller's`() {
        val foreign = CancellationException("foreign")
        val capturing =
            HttpPipeline.builder(respondingTransport()).executor(pool).propagate { throw foreign }.build()
        val restoring = propagating(respondingTransport(), restoreFailingAt(1, foreign))
        for (pipeline in listOf(capturing, restoring)) {
            val future = pipeline.sendAsync(sampleReq)
            assertSame(foreign, failureOf(future).cause)
            assertFalse(future.isCancelled)
        }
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
        // Close 1 ends the segment that waits on the stage, close 2 the one that resumes with its response.
        for (failingClose in 1..2) {
            val held = CloseCountingResponseBody.ofText("held")
            val boom = IllegalStateException("scope")
            val stage = CompletableFuture<Response>()
            val transport = FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ -> stage }
            val closes = AtomicInteger()
            val pipeline =
                HttpPipeline.builder(transport)
                    .configureCallSpan(
                        spanLifecycle(onScopeClose = { if (closes.incrementAndGet() == failingClose) throw boom }),
                    ).build()
            val sent = pool.submit<Response> { pipeline.send(sampleReq) }
            awaitDependent(stage)
            stage.complete(TestExecutors.okResponse(sampleReq, held))
            assertSame(boom, failureOf(sent), "close $failingClose")
            assertEquals(1, held.closeCount, "close $failingClose")
        }
    }

    @Test
    fun `a call span whose scope close throws after a wait loses no failure of a blocking call`() {
        // A virtual-machine error outranks the call's own failure; anything else is attached to it.
        for (boom in listOf(IllegalStateException("scope"), OutOfMemoryError("scope"))) {
            val refused = IOException("refused")
            val stage = CompletableFuture<Response>()
            val transport = FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ -> stage }
            val closes = AtomicInteger()
            val pipeline =
                HttpPipeline.builder(transport)
                    .defaults(RequestOptions.builder().maxRetries(0).build())
                    .configureCallSpan(spanLifecycle(onScopeClose = { if (closes.incrementAndGet() == 2) throw boom }))
                    .build()
            val sent = pool.submit<Response> { pipeline.send(sampleReq) }
            awaitDependent(stage)
            stage.completeExceptionally(refused)
            val surfaced = failureOf(sent)
            val attached = surfaced.suppressed.single()
            val (callFailure, scopeFailure) = if (boom is Error) attached to surfaced else surfaced to attached
            assertSame<Throwable?>(refused, callFailure.cause, "$boom")
            assertSame<Throwable>(boom, scopeFailure)
        }
    }

    @Test
    fun `a virtual-machine error from a later scope close outranks an earlier close's failure`() {
        val first = IllegalStateException("first close")
        val fatal = OutOfMemoryError("second close")
        val stage = CompletableFuture<Response>()
        val transport = FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ -> stage }
        val closes = AtomicInteger()
        val pipeline =
            HttpPipeline.builder(transport)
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
                .propagate { Restorer { ContextScope { if (forking.get()) throw boom } } }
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
                .propagate { if (failing.get() == 1) throw boom else Restorer { ContextScope { } } }
                .install(
                    Auth.builder()
                        .authenticator(HttpBearerAuthenticator("oauth", credential))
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
                    .eventSink(finishedSink(finished))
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
    ): HttpPipeline = HttpPipeline.builder(transport).executor(pool).propagate(propagator).build()

    private fun restoreFailingAt(
        segment: Int,
        failure: RuntimeException,
    ): ContextPropagator {
        val restores = AtomicInteger()
        return ContextPropagator {
            Restorer { if (restores.incrementAndGet() == segment) throw failure else ContextScope { } }
        }
    }

    private fun closeFailingAt(
        segment: Int,
        failure: RuntimeException,
    ): ContextPropagator {
        val closes = AtomicInteger()
        return ContextPropagator {
            Restorer { ContextScope { if (closes.incrementAndGet() == segment) throw failure } }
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
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.CALL_FINISHED

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                finished.add(payload)
            }
        }

    private fun failureOf(future: Future<*>): Throwable =
        checkNotNull(
            assertFailsWith<ExecutionException> { future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }.cause,
        )

    private fun awaitDependent(stage: CompletableFuture<*>) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
        while (stage.numberOfDependents == 0) {
            assertTrue(System.nanoTime() < end, "the engine never waited on the stage")
            Thread.sleep(1)
        }
    }

    private companion object {
        // Bounds a wait that hangs when a segment's failure never reaches the future.
        const val FAILSAFE_SECONDS = 10L
    }
}
