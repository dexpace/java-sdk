/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.Restorer
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.core.testing.RecordingSpan
import org.dexpace.sdk.core.testing.RecordingTracer
import org.dexpace.sdk.io.OkioIoProvider
import reactor.core.scheduler.NonBlocking
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The call span of an asynchronous call is a child of the span current where `sendAsync` is called, and
 * ends once on every exit, those that never reach the call's first segment included (OBS-44, PIPE-58).
 */
class AsyncCallSpanTest {
    private val sampleReq = TestExecutors.sampleRequest("/async-span")
    private val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
    private val tracer = RecordingTracer()
    private val callerSpan = tracer.startSpan("caller", emptyMap()) as RecordingSpan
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
    fun `a call on a pool joins the caller's trace`() {
        val response = sendAsyncInCallerSpan(tracedBuilder().build(), pool).get(FAILSAFE_SECONDS, TimeUnit.SECONDS)
        response.close()
        assertCallSpanEndedOnce(errorType = null)
        assertSame(callSpan(), tracer.spans.single { it.name == "GET" }.parentAtStart)
    }

    @Test
    fun `a nested pipeline's call span is a child of the outer call's`() {
        val inner = tracedBuilder().build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .install(Logging.builder().level(HttpLogLevel.NONE).tracer(tracer).build())
                .defaults(RequestOptions.builder().operationName("outer").build())
                .build()
        sendAsyncInCallerSpan(outer, pool).get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
        val outerSpan = tracer.spans.single { it.name == "outer" }
        assertSame(callerSpan, outerSpan.parentAtStart)
        assertSame(outerSpan, callSpan().parentAtStart)
        assertEquals(1, callSpan().endCount)
        assertEquals(1, outerSpan.endCount)
    }

    @Test
    fun `a call cancelled in its executor's queue ends its span when the executor reaches it`() {
        val executor = BusyExecutor()
        val future = sendAsyncInCallerSpan(tracedBuilder().build(), executor)
        future.cancel(false)
        executor.runQueued()
        assertCallSpanEndedOnce(InterruptedIOException::class.java)
        assertEquals(0, transport.callCount)
    }

    @Test
    fun `a call whose timeout passes in its executor's queue ends its span when the executor reaches it`() {
        val clock = FixedClock()
        val scheduler = ManualScheduler(clock)
        val executor = BusyExecutor()
        val pipeline =
            tracedBuilder()
                .clock(clock)
                .scheduler(scheduler)
                .defaults(RequestOptions.builder().timeout(Duration.ofSeconds(1)).build())
                .build()
        val future = sendAsyncInCallerSpan(pipeline, executor)
        clock.advance(Duration.ofSeconds(1))
        scheduler.runDue()
        assertFailsWith<ExecutionException> { future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }
        executor.runQueued()
        assertCallSpanEndedOnce(DeadlineExceededException::class.java)
    }

    @Test
    fun `a call cancelled as its queue's timer claims it ends its span when the executor reaches it`() {
        val plan = tracedBuilder().build().plan
        val call =
            Call(
                id = Call.nextId(),
                options = RequestOptions.EMPTY,
                clock = plan.clock,
                plan = plan,
                initialRequest = sampleReq,
                context = CapturedContext.forCallSpanOnly(),
                hasCapturedContext = true,
            )
        callerSpan.makeCurrent().use { startCallSpan(call) }
        val future = CallFuture(call, pool)
        future.cancel(false)
        future.runExpired()
        assertCallSpanEndedOnce(InterruptedIOException::class.java)
    }

    @Test
    fun `a call its executor refuses ends its span`() {
        pool.shutdown()
        val future = sendAsyncInCallerSpan(tracedBuilder().build(), pool)
        assertFailsWith<ExecutionException> { future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }
        assertCallSpanEndedOnce(RejectedExecutionException::class.java)
    }

    @Test
    fun `a call whose context cannot be restored ends its span`() {
        val pipeline = tracedBuilder().propagate { Restorer { throw UnsupportedOperationException("restore") } }.build()
        val future = sendAsyncInCallerSpan(pipeline, pool)
        assertFailsWith<ExecutionException> { future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }
        assertCallSpanEndedOnce(UnsupportedOperationException::class.java)
    }

    @Test
    fun `a call its executor runs on an event-loop thread ends its span`() {
        val eventLoop =
            Executor { task ->
                val thread = object : Thread(task, "event-loop"), NonBlocking {}
                thread.isDaemon = true
                thread.start()
            }
        val future = sendAsyncInCallerSpan(tracedBuilder().build(), eventLoop)
        assertFailsWith<ExecutionException> { future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }
        assertCallSpanEndedOnce(IllegalStateException::class.java)
    }

    @Test
    fun `a virtual-machine error a direct executor rethrows does not end the span again`() {
        val fatal = OutOfMemoryError("hook")
        val pipeline = tracedBuilder().onRequest(Position.CALL) { _, _ -> throw fatal }.build()
        val direct = Executor { it.run() }
        assertSame(fatal, assertFailsWith<OutOfMemoryError> { sendAsyncInCallerSpan(pipeline, direct) })
        assertCallSpanEndedOnce(OutOfMemoryError::class.java)
    }

    private fun tracedBuilder(): HttpPipeline.Builder =
        HttpPipeline.builder(transport)
            .install(Logging.builder().level(HttpLogLevel.NONE).tracer(tracer).build())

    private fun sendAsyncInCallerSpan(
        pipeline: HttpPipeline,
        executor: Executor,
    ): CompletableFuture<Response> =
        callerSpan.makeCurrent().use { pipeline.sendAsync(sampleReq, RequestOptions.EMPTY, executor) }

    private fun callSpan(): RecordingSpan = tracer.spans.single { it.name == "HTTP GET" }

    private fun assertCallSpanEndedOnce(errorType: Class<out Throwable>?) {
        val span = callSpan()
        assertSame(callerSpan, span.parentAtStart, "the call span's parent")
        assertEquals(1, span.endCount, "how often the call span ended")
        assertEquals(errorType?.name, span.errorType)
        if (errorType == null) {
            assertNull(span.endedThrowable)
        }
    }

    private companion object {
        const val FAILSAFE_SECONDS = 10L
    }
}
