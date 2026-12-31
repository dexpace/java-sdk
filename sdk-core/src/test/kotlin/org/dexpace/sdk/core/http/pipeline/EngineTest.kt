/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import io.netty.util.concurrent.EventExecutorGroup
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse
import org.dexpace.sdk.core.http.pipeline.events.CallFinished
import org.dexpace.sdk.core.http.pipeline.events.CallStarted
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.RetryScheduled
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.core.testing.RecordingTracer
import org.dexpace.sdk.core.testing.threadLocalPropagator
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.slf4j.Logger
import org.slf4j.event.Level
import org.slf4j.spi.LoggingEventBuilder
import reactor.core.scheduler.NonBlocking
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EngineTest {
    private val sampleReq = Request.builder().method(Method.GET).url(URL("https://api.example/e")).build()
    private val markerHeader = "X-Call-Marker"

    @Test
    fun `fast path 2 checks the deadline before calling the transport`() {
        val reads = AtomicLong(0L)
        val advancingClock =
            object : Clock {
                override fun now(): Instant = Instant.EPOCH

                override fun nanoTime(): Long {
                    // Read 1 (Call.init): 0ns; Read 2+ (checkBeforeSend): 5s -> deadline passed
                    return if (reads.incrementAndGet() == 1L) 0L else Duration.ofSeconds(5).toNanos()
                }

                override fun sleep(duration: Duration) {}
            }
        val calls = AtomicInteger(0)
        // Deliberately does NOT call checkBeforeSend itself so only fast path 2's check catches it
        val transport =
            HttpTransport { req, _ ->
                calls.incrementAndGet()
                okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Redirect.ID)
                .remove(Retry.ID)
                .clock(advancingClock)
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()

        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(sampleReq, opts) }
        assertEquals(0, calls.get(), "transport must never be called when fast path 2 deadline has passed")
    }

    @Test
    fun `sync interrupt during blocking transport that ignores interrupts aborts both empty and hooked pipelines`() {
        // 1. Empty pipeline (fast path 1) over a blocking transport that ignores interrupts
        val emptyBody = CloseCountingResponseBody.ofText("empty-200")
        val ignoringEmptyTransport =
            HttpTransport { req, _ ->
                Thread.currentThread().interrupt()
                okResponse(req, emptyBody)
            }
        try {
            org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException> {
                Sender.of(ignoringEmptyTransport).send(sampleReq)
            }
            assertTrue(Thread.currentThread().isInterrupted, "caller interrupt flag must remain set")
            assertEquals(1, emptyBody.closeCount, "fast path 1 must close discarded response once")
        } finally {
            Thread.interrupted()
        }

        // 2. Hooked pipeline with CALL FailureHook mapping every IOException -> still InterruptedIOException (SD-33)
        val hookedBody = CloseCountingResponseBody.ofText("hooked-200")
        val ignoringHookedTransport =
            HttpTransport { req, _ ->
                Thread.currentThread().interrupt()
                okResponse(req, hookedBody)
            }
        val failureHookRan = AtomicInteger(0)
        val hookedPipeline =
            HttpPipeline.builder(ignoringHookedTransport)
                .onRequest(Position.CALL) { req, _ -> req }
                .onFailure(Position.CALL) { _, _ ->
                    failureHookRan.incrementAndGet()
                    MappedIOException("should-not-win")
                }
                .build()
        try {
            val ex = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { hookedPipeline.send(sampleReq) }
            assertIs<InterruptedIOException>(ex, "FailureHook must not replace sync-interrupt cancellation")
            assertTrue(Thread.currentThread().isInterrupted, "caller interrupt flag must remain set")
            assertEquals(1, failureHookRan.get(), "FailureHook still observes the failure")
            assertEquals(1, hookedBody.closeCount, "discarded response must be closed once")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `sync interrupt inside a blocking interceptor aborts the call so CALL FailureHook cannot replace it`() {
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val failureHookRan = AtomicInteger(0)
        val pipeline =
            HttpPipeline.builder(transport)
                .onFailure(Position.CALL) { _, _ ->
                    failureHookRan.incrementAndGet()
                    MappedIOException("must-not-override-interrupt")
                }
                .intercept(Position.ATTEMPT) { _, _ ->
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("interceptor interrupted")
                }
                .build()

        try {
            val ex = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { pipeline.send(sampleReq) }
            assertIs<InterruptedIOException>(ex, "sync interrupt in blocking interceptor must cancel call")
            assertTrue(Thread.currentThread().isInterrupted, "caller interrupt flag must remain set")
            assertEquals(1, failureHookRan.get())
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `awaiting headers failing at call deadline on an interrupted thread surfaces DeadlineExceededException`() {
        val reads = AtomicLong(0L)
        val clock =
            object : Clock {
                override fun now(): Instant = Instant.EPOCH

                override fun nanoTime(): Long {
                    // Call.init=0, checkBeforeSend=500ms, inside transport failure=2s (past 1s deadline)
                    return when (reads.incrementAndGet()) {
                        1L -> 0L
                        2L -> Duration.ofMillis(500).toNanos()
                        else -> Duration.ofSeconds(2).toNanos()
                    }
                }

                override fun sleep(duration: Duration) {}
            }
        val transport =
            HttpTransport { _, _ ->
                Thread.currentThread().interrupt()
                throw IOException("socket closed at deadline")
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .onRequest(Position.CALL) { req, _ -> req }
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()

        try {
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(sampleReq, opts) }
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must be preserved")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `unchecked user exceptions skip onFailure, propagate unchanged, and close held responses`() {
        val sites = listOf("onRequest", "onResponse", "interceptor", "transport")
        for (site in sites) {
            for (throwError in listOf(false, true)) {
                val failureHookCount = AtomicInteger(0)
                val body = CloseCountingResponseBody.ofText("body-$site-$throwError")
                val expected: Throwable =
                    if (throwError) AssertionError("err-$site") else IllegalArgumentException("rt-$site")
                val transport =
                    FakeHttpTransport().respond { req, _ ->
                        if (site == "transport") {
                            throwExpected(expected)
                        }
                        okResponse(req, body)
                    }
                val builder =
                    HttpPipeline.builder(transport)
                        .onFailure(Position.CALL) { err, _ ->
                            failureHookCount.incrementAndGet()
                            err
                        }
                when (site) {
                    "onRequest" -> builder.onRequest(Position.CALL) { _, _ -> throwExpected(expected) }
                    "onResponse" -> builder.onResponse(Position.CALL) { _, _ -> throwExpected(expected) }
                    "interceptor" ->
                        builder.intercept(Position.ATTEMPT) { req, chain ->
                            chain.proceed(req)
                            throwExpected(expected)
                        }
                }
                val pipeline = builder.build()
                val actual = assertFailsWith<Throwable> { pipeline.send(sampleReq) }
                assertSame(expected, actual, "site=$site throwError=$throwError must propagate unchanged")
                assertEquals(0, failureHookCount.get(), "unchecked exception at $site must skip onFailure")
                val expectedCloses = if (site == "onResponse" || site == "interceptor") 1 else 0
                assertEquals(expectedCloses, body.closeCount, "held response must close on abnormal exit at $site")
            }
        }
    }

    private fun throwExpected(t: Throwable): Nothing = throw t

    @Test
    fun `foreign CancellationException surfaces as IOException with cause`() {
        val foreign = CancellationException("foreign-cancel")
        val transport = HttpTransport { _, _ -> throw foreign }
        val pipeline = HttpPipeline.builder(transport).onRequest(Position.CALL) { req, _ -> req }.build()

        val ex = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { pipeline.send(sampleReq) }
        assertSame(foreign, ex.cause)
    }

    @Test
    fun `64 concurrent calls share one immutable pipeline without cross-call state contamination`() {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val marker = req.headers.get(markerHeader) ?: "missing"
                Response.builder()
                    .request(req)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .addHeader(markerHeader, marker)
                    .build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .onRequest(Position.CALL) { req, call ->
                    req.newBuilder().setHeader(markerHeader, "call-${call.id}-${req.headers.get(markerHeader)}").build()
                }
                .onResponse(Position.CALL) { resp, _ -> resp }
                .build()

        val pool = Executors.newFixedThreadPool(8)
        try {
            val start = CountDownLatch(1)
            val tasks =
                (1..64).map { idx ->
                    Callable {
                        assertTrue(start.await(5, TimeUnit.SECONDS))
                        val req = sampleReq.newBuilder().addHeader(markerHeader, "m$idx").build()
                        pipeline.send(req).use { resp ->
                            val echoed = resp.headers.get(markerHeader)!!
                            assertTrue(echoed.endsWith("-m$idx"), "expected marker m$idx, got $echoed")
                            echoed
                        }
                    }
                }
            val futures = tasks.map { pool.submit(it) }
            start.countDown()
            val seen = futures.map { it.get(10, TimeUnit.SECONDS) }.toSet()
            assertEquals(64, seen.size, "every concurrent call must get its own distinct call id and marker")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `asTransport nests pipelines cleanly and newBuilder produces an independent copy`() {
        val trace = ArrayList<String>()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                trace.add("transport")
                okResponse(req)
            }
        val inner =
            HttpPipeline.builder(transport)
                .onRequest(Position.CALL) { req, _ ->
                    trace.add("inner-req")
                    req
                }
                .onResponse(Position.CALL) { resp, _ ->
                    trace.add("inner-resp")
                    resp
                }
                .build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .onRequest(Position.CALL) { req, _ ->
                    trace.add("outer-req")
                    req
                }
                .onResponse(Position.CALL) { resp, _ ->
                    trace.add("outer-resp")
                    resp
                }
                .build()

        outer.send(sampleReq).close()
        assertEquals(listOf("outer-req", "inner-req", "transport", "inner-resp", "outer-resp"), trace)

        // newBuilder derives an independent copy without mutating the original (PIPE-49)
        val derivedTrace = ArrayList<String>()
        val derived =
            inner.newBuilder()
                .onRequest(Position.CALL) { req, _ ->
                    derivedTrace.add("derived-only")
                    req
                }
                .build()
        trace.clear()
        inner.send(sampleReq).close()
        assertTrue(derivedTrace.isEmpty(), "original pipeline must not see derived hooks")
        derived.send(sampleReq).close()
        assertEquals(listOf("derived-only"), derivedTrace)
    }

    @Test
    fun `newBuilder round-trip preserves clock, defaults, sinks, executor, scheduler, propagators, and trust`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val exec = Executor { it.run() }
        val startedEvents = CopyOnWriteArrayList<String>()
        val sink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.CALL_STARTED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    if (payload is CallStarted) {
                        startedEvents.add(payload.operationName ?: "")
                    }
                }
            }
        val propagatedValues = CopyOnWriteArrayList<String>()
        val tl = ThreadLocal<String>()
        val propagator = threadLocalPropagator(tl)
        val secretHeader = HttpHeaderName.of("X-Custom-Secret")
        val seenRequests = CopyOnWriteArrayList<Request>()
        val transport = buildNewBuilderRoundTripTransport(seenRequests, propagatedValues, tl)
        val original =
            HttpPipeline.builder(transport)
                .clock(clock)
                .defaults(RequestOptions.builder().operationName("roundtrip-op").build())
                .addEventSink(sink)
                .executor(exec)
                .scheduler(scheduler)
                .addContextPropagator(propagator)
                .addSecretHeader(secretHeader)
                .addSecretQueryParameter("api_key")
                .addTrustedOrigin("https://trusted.example")
                .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ofSeconds(1)).build())
                .build()

        val derived = original.newBuilder().build()
        assertSame(exec, derived.executor(), "executor must survive newBuilder()")
        assertEquals(original.describe(), derived.describe(), "describe() must match across newBuilder()")

        val req =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://api.example/start?api_key=K"))
                .setHeader(secretHeader, "S3CR3T")
                .build()
        tl.set("ctx-42")
        val future =
            try {
                derived.sendAsync(req)
            } finally {
                tl.remove()
            }
        assertFalse(future.isDone, "derived pipeline must inherit scheduler for async retry backoff")
        clock.advance(Duration.ofSeconds(1))
        scheduler.runDue()
        future.get(5, TimeUnit.SECONDS).close()

        assertEquals(listOf("roundtrip-op"), startedEvents, "defaults and addEventSink must survive newBuilder()")
        assertEquals(listOf("ctx-42"), propagatedValues, "addContextPropagator must survive newBuilder()")
        assertEquals(4, seenRequests.size)
        assertEquals("S3CR3T", seenRequests[1].headers.get(secretHeader), "addTrustedOrigin must survive newBuilder()")
        assertNull(seenRequests[2].headers.get(secretHeader), "addSecretHeader must survive newBuilder()")
        assertNull(seenRequests[2].url.query, "addSecretQueryParameter must survive newBuilder()")
    }

    private fun buildNewBuilderRoundTripTransport(
        seenRequests: MutableList<Request>,
        propagatedValues: MutableList<String>,
        tl: ThreadLocal<String>,
    ): FakeHttpTransport =
        FakeHttpTransport(nonBlocking = true)
            .enqueueHandler { req, _ ->
                seenRequests.add(req)
                propagatedValues.add(tl.get() ?: "missing")
                CompletableFuture.completedFuture(
                    Response.builder()
                        .request(req)
                        .status(Status.FOUND)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader(
                            HttpHeaderName.LOCATION.rawName,
                            "https://trusted.example/next?api_key=K",
                        )
                        .body(CloseCountingResponseBody.ofText("r1"))
                        .build(),
                )
            }
            .enqueueHandler { req, _ ->
                seenRequests.add(req)
                CompletableFuture.completedFuture(
                    Response.builder()
                        .request(req)
                        .status(Status.FOUND)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader(
                            HttpHeaderName.LOCATION.rawName,
                            "https://untrusted.example/final?api_key=K",
                        )
                        .body(CloseCountingResponseBody.ofText("r2"))
                        .build(),
                )
            }
            .enqueueHandler { req, _ ->
                seenRequests.add(req)
                CompletableFuture.completedFuture(
                    Response.builder()
                        .request(req)
                        .status(Status.SERVICE_UNAVAILABLE)
                        .protocol(Protocol.HTTP_1_1)
                        .body(CloseCountingResponseBody.ofText("503"))
                        .build(),
                )
            }
            .enqueueHandler { req, _ ->
                seenRequests.add(req)
                CompletableFuture.completedFuture(okResponse(req))
            }

    @Test
    fun `sendAsync runs across direct, pool, and blocking or async transports and attaches abortHandle`() {
        val pool = Executors.newFixedThreadPool(2)
        val ioPool = Executors.newSingleThreadExecutor()
        try {
            val direct = Executor { it.run() }
            for (exec in listOf(direct, pool)) {
                runAsyncTransportGrid(exec, ioPool)
            }
            // describe() reports non-blocking vs blocking transport (SD-33)
            val blockingDesc = HttpPipeline.builder(HttpTransport { r, _ -> okResponse(r) }).build().describe()
            val asyncDesc = HttpPipeline.builder(FakeHttpTransport(nonBlocking = true)).build().describe()
            assertTrue(blockingDesc.contains("(blocking)"), blockingDesc)
            assertTrue(asyncDesc.contains("(non-blocking)"), asyncDesc)
        } finally {
            pool.shutdownNow()
            ioPool.shutdownNow()
        }
    }

    @Test
    fun `sendAsync runs across blocking and async transports on virtual thread executor`() {
        val vt = TestExecutors.virtualThreadExecutorOrNull()
        assumeTrue(vt != null, "Virtual threads require JDK 21+")
        val ioPool = Executors.newSingleThreadExecutor()
        try {
            runAsyncTransportGrid(vt!!, ioPool)
        } finally {
            vt?.shutdownNow()
            ioPool.shutdownNow()
        }
    }

    private fun runAsyncTransportGrid(
        executor: Executor,
        ioPool: Executor,
    ) {
        val transports =
            listOf(
                FakeHttpTransport(nonBlocking = false).respond { r, _ -> okResponse(r) },
                FakeHttpTransport(nonBlocking = true).respond { r, _ -> okResponse(r) },
                FakeHttpTransport(nonBlocking = true).enqueueHandler { r, call ->
                    call.onAbort {}
                    val stage = CompletableFuture<Response>()
                    ioPool.execute { stage.complete(okResponse(r)) }
                    stage
                },
            )
        for (transport in transports) {
            val seenCalls = CopyOnWriteArrayList<Call>()
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(executor)
                    .onRequest(Position.CALL) { req, call ->
                        seenCalls.add(call)
                        req
                    }
                    .onResponse(Position.CALL) { resp, call ->
                        seenCalls.add(call)
                        resp
                    }
                    .build()
            val response = pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS)
            assertEquals(2, seenCalls.size)
            assertSame(seenCalls[0], seenCalls[1], "every handler in one call must see the same Call (CALL-1)")
            assertSame(seenCalls[0], response.abortHandle, "delivered response must carry its Call abortHandle")
            // Response compares by identity; abortHandle stays outside toString.
            val plainCopy = response.newBuilder().build()
            assertNotEquals(plainCopy, response)
            assertEquals(plainCopy.toString(), response.toString())
            response.close()
            assertNull(response.abortHandle, "Response.close must clear abortHandle")
            assertNull(seenCalls[0].abortHooks, "Response.close must clear delivered Call abort hooks")
        }
    }

    @Test
    fun `completion vs cancel race closes every Response once or delivers it unclosed (1000 x 10)`() {
        val pool = Executors.newSingleThreadExecutor()
        val racer = Executors.newSingleThreadExecutor()
        try {
            repeat(TEN_RUNS) { run ->
                repeat(THOUSAND_RACES) { idx ->
                    val stage = CompletableFuture<Response>()
                    val body = CloseCountingResponseBody.ofText("r-$run-$idx")
                    val transport = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage }
                    val pipeline = HttpPipeline.builder(transport).executor(pool).build()
                    val future = pipeline.sendAsync(sampleReq)
                    // Ensure the worker has entered awaitStage and registered whenComplete on stage.
                    flushExecutor(pool)
                    val barrier = CyclicBarrier(2)
                    val resp = okResponse(sampleReq, body)
                    val f =
                        racer.submit {
                            barrier.await(5, TimeUnit.SECONDS)
                            stage.complete(resp)
                        }
                    barrier.await(5, TimeUnit.SECONDS)
                    future.cancel(false)
                    f.get(5, TimeUnit.SECONDS)
                    val delivered = runCatching { future.get(5, TimeUnit.SECONDS) }.getOrNull()
                    if (delivered != null) {
                        assertEquals(0, body.closeCount, "run=$run idx=$idx delivered response must be open")
                        delivered.close()
                    } else {
                        flushExecutor(pool)
                    }
                    assertEquals(1, body.closeCount, "run=$run idx=$idx response must be closed once")
                }
            }
        } finally {
            pool.shutdownNow()
            racer.shutdownNow()
        }
    }

    @Test
    fun `delivery vs cancel race delivers readable response with no abort or cancels with closed response (100000)`() {
        val direct = Executor { it.run() }
        val racer = Executors.newSingleThreadExecutor()
        try {
            for (i in 0 until HUNDRED_THOUSAND_RACES) {
                val stage = CompletableFuture<Response>()
                val body = CloseCountingResponseBody.ofText("del-$i")
                val abortCount = AtomicInteger(0)
                val callRef = AtomicReference<Call>()
                val transport =
                    FakeHttpTransport(nonBlocking = true).enqueueHandler { _, call ->
                        callRef.set(call)
                        call.onAbort { abortCount.incrementAndGet() }
                        stage
                    }
                val pipeline = HttpPipeline.builder(transport).executor(direct).build()
                val future = pipeline.sendAsync(sampleReq)
                val call = callRef.get()
                val barrier = CyclicBarrier(2)
                val completeTask =
                    racer.submit {
                        barrier.await(5, TimeUnit.SECONDS)
                        stage.complete(okResponse(sampleReq, body))
                    }
                barrier.await(5, TimeUnit.SECONDS)
                call.cancel(byDeadline = true)
                completeTask.get(5, TimeUnit.SECONDS)
                val delivered = runCatching { future.get(5, TimeUnit.SECONDS) }.getOrNull()
                if (delivered != null) {
                    assertEquals(0, abortCount.get(), "delivered response must fire no onAbort at race $i")
                    assertEquals(0, body.closeCount, "delivered response must stay open at race $i")
                    delivered.close()
                } else {
                    assertEquals(1, abortCount.get(), "aborted call must fire onAbort once at race $i")
                    assertEquals(1, body.closeCount, "aborted call must close response once at race $i")
                }
            }
        } finally {
            racer.shutdownNow()
        }
    }

    @Test
    fun `leaf entry race ends cancelled with no pending scheduler task for awaitStage and delay (1000 x 10)`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            repeat(TEN_RUNS) { run ->
                repeat(THOUSAND_RACES) { idx ->
                    val clock = ManualClock()
                    val scheduler = ManualScheduler(clock)
                    val barrier = CyclicBarrier(2)
                    val useDelay = (idx % 2) == 1
                    val never = CompletableFuture<Response>()
                    val transport =
                        FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ ->
                            if (!useDelay) {
                                barrier.await(5, TimeUnit.SECONDS)
                            }
                            never
                        }
                    val builder = HttpPipeline.builder(transport).executor(pool).clock(clock).scheduler(scheduler)
                    if (useDelay) {
                        builder.remove(Retry.ID).withSlot(SlotKind.RETRY, oneHourDelaySlot(barrier))
                    }
                    val pipeline = builder.build()
                    val future =
                        pipeline.sendAsync(
                            sampleReq,
                            RequestOptions.builder().timeout(Duration.ofHours(1)).build(),
                        )
                    barrier.await(5, TimeUnit.SECONDS)
                    future.cancel(false)
                    assertFailsWith<CancellationException> { future.get(5, TimeUnit.SECONDS) }
                    flushExecutor(pool)
                    assertEquals(0, scheduler.pendingCount, "run=$run idx=$idx scheduler must hold no task")
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun flushExecutor(executor: Executor) {
        val flush = CountDownLatch(1)
        executor.execute { flush.countDown() }
        assertTrue(flush.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun `external completion kinds abort in-flight call, skip queued call, and leave delivered response intact`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            // 1. Queued cancel never starts the call
            val blocker = CountDownLatch(1)
            val blockerStarted = CountDownLatch(1)
            pool.execute {
                blockerStarted.countDown()
                blocker.await(5, TimeUnit.SECONDS)
            }
            assertTrue(blockerStarted.await(5, TimeUnit.SECONDS))
            val started = AtomicBoolean(false)
            val queuedTransport = FakeHttpTransport().respond { r, _ -> okResponse(r) }
            val queuedPipeline =
                HttpPipeline.builder(queuedTransport)
                    .executor(pool)
                    .onRequest(Position.CALL) { r, _ ->
                        started.set(true)
                        r
                    }
                    .build()
            val queuedFuture = queuedPipeline.sendAsync(sampleReq)
            assertTrue(queuedFuture.cancel(false))
            blocker.countDown()
            val flush = CountDownLatch(1)
            pool.execute { flush.countDown() }
            assertTrue(flush.await(5, TimeUnit.SECONDS))
            assertFalse(started.get(), "cancelled queued call must never start")

            // 2. Every external completion kind aborts an in-flight async transport call
            val kinds = listOf("cancelTrue", "cancelFalse", "complete", "completeEx", "obtrudeVal", "obtrudeEx")
            for (kind in kinds) {
                verifyExternalCompletionAborts(pool, kind)
            }
            verifyOrTimeoutAbortsIfSupported(pool)

            // 3. Late external completion after delivery does not fire onAbort or close body (ASYNC-20)
            val abortAfterDelivery = AtomicInteger(0)
            val deliveredBody = CloseCountingResponseBody.ofText("delivered")
            val doneTransport =
                FakeHttpTransport(nonBlocking = true).enqueueHandler { r, call ->
                    call.onAbort { abortAfterDelivery.incrementAndGet() }
                    CompletableFuture.completedFuture(okResponse(r, deliveredBody))
                }
            val deliveredFuture = HttpPipeline.builder(doneTransport).executor(pool).build().sendAsync(sampleReq)
            val delivered = deliveredFuture.get(5, TimeUnit.SECONDS)
            deliveredFuture.obtrudeException(IOException("late-obtrude"))
            assertEquals(0, abortAfterDelivery.get(), "late obtrude must not fire onAbort")
            assertEquals(0, deliveredBody.closeCount, "late obtrude must not close delivered response")
            delivered.close()
            assertEquals(1, deliveredBody.closeCount)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun verifyExternalCompletionAborts(
        pool: Executor,
        kind: String,
    ) {
        val abortCount = AtomicInteger(0)
        val stage = CompletableFuture<Response>()
        val stageRegistered = CountDownLatch(1)
        val transport =
            FakeHttpTransport(nonBlocking = true).enqueueHandler { _, call ->
                call.onAbort { abortCount.incrementAndGet() }
                stageRegistered.countDown()
                stage
            }
        val pipeline = HttpPipeline.builder(transport).executor(pool).build()
        val future = pipeline.sendAsync(sampleReq)
        assertTrue(stageRegistered.await(5, TimeUnit.SECONDS))
        flushExecutor(pool)
        when (kind) {
            "cancelTrue" -> assertTrue(future.cancel(true))
            "cancelFalse" -> assertTrue(future.cancel(false))
            "complete" -> assertTrue(future.complete(okResponse(sampleReq)))
            "completeEx" -> assertTrue(future.completeExceptionally(IOException("ext")))
            "obtrudeVal" -> future.obtrudeValue(okResponse(sampleReq))
            "obtrudeEx" -> future.obtrudeException(IOException("obtrude"))
        }
        assertEquals(1, abortCount.get(), "$kind must fire onAbort once")
        val lateBody = CloseCountingResponseBody.ofText("late-$kind")
        stage.complete(okResponse(sampleReq, lateBody))
        flushExecutor(pool)
        assertEquals(1, lateBody.closeCount, "$kind must close late Response once")
    }

    private fun verifyOrTimeoutAbortsIfSupported(pool: Executor) {
        val abortCount = AtomicInteger(0)
        val abortFired = CountDownLatch(1)
        val stage = CompletableFuture<Response>()
        val registered = CountDownLatch(1)
        val transport =
            FakeHttpTransport(nonBlocking = true).enqueueHandler { _, call ->
                call.onAbort {
                    abortCount.incrementAndGet()
                    abortFired.countDown()
                }
                registered.countDown()
                stage
            }
        val future = HttpPipeline.builder(transport).executor(pool).build().sendAsync(sampleReq)
        assertTrue(registered.await(5, TimeUnit.SECONDS))
        flushExecutor(pool)
        if (TestExecutors.invokeOrTimeoutIfSupported(future, 20L, TimeUnit.MILLISECONDS)) {
            val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
            assertIs<java.util.concurrent.TimeoutException>(ex.cause)
            assertTrue(abortFired.await(5, TimeUnit.SECONDS), "orTimeout must fire onAbort")
            assertEquals(1, abortCount.get(), "orTimeout must fire onAbort once")
            val lateBody = CloseCountingResponseBody.ofText("late-orTimeout")
            stage.complete(okResponse(sampleReq, lateBody))
            flushExecutor(pool)
            assertEquals(1, lateBody.closeCount)
        } else {
            future.cancel(false)
        }
    }

    @Test
    fun `executor and scheduler rejections unwind held responses, cancel call, and fail future`() {
        // 1. First task rejected -> future fails with RejectedExecutionException, nothing thrown synchronously
        val rejectingAll = Executor { throw RejectedExecutionException("first-rejected") }
        val p1 = HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> okResponse(r) }).build()
        val f1 = p1.sendAsync(sampleReq, RequestOptions.EMPTY, rejectingAll)
        val ex1 = assertFailsWith<ExecutionException> { f1.get(5, TimeUnit.SECONDS) }
        assertIs<RejectedExecutionException>(ex1.cause)

        // 2. Resumption rejected carrying a Response -> closes response, cancels call, runs FailureHook, no retry
        val submits = AtomicInteger(0)
        val rejectSecond =
            Executor { task ->
                if (submits.incrementAndGet() == 1) {
                    task.run()
                } else {
                    throw RejectedExecutionException("resumption-rejected")
                }
            }
        val stage = CompletableFuture<Response>()
        val attempts = AtomicInteger(0)
        val failureHookCount = AtomicInteger(0)
        val abortHookCount = AtomicInteger(0)
        val transport =
            FakeHttpTransport(nonBlocking = true).enqueueHandler { _, call ->
                attempts.incrementAndGet()
                call.onAbort { abortHookCount.incrementAndGet() }
                stage
            }
        val retryLikeSlot =
            object : SlotStage {
                override val description: String = "retry-check"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response =
                    try {
                        call.descend(nextStage, request, chainAttributes)
                    } catch (e: IOException) {
                        if (!call.isCancelled) {
                            call.descend(nextStage, request, chainAttributes)
                        } else {
                            throw e
                        }
                    }
            }
        val p2 =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .executor(rejectSecond)
                .withSlot(SlotKind.RETRY, retryLikeSlot)
                .onFailure(Position.CALL) { err, _ ->
                    failureHookCount.incrementAndGet()
                    err
                }
                .build()
        val f2 = p2.sendAsync(sampleReq)
        val carriedBody = CloseCountingResponseBody.ofText("carried")
        stage.complete(okResponse(sampleReq, carriedBody))
        val ex2 = assertFailsWith<ExecutionException> { f2.get(5, TimeUnit.SECONDS) }
        assertIs<RejectedExecutionException>(ex2.cause)
        assertEquals(1, carriedBody.closeCount, "carried Response must close on rejected resumption")
        assertEquals(1, failureHookCount.get(), "FailureHook must run once during rejection unwind")
        assertEquals(1, abortHookCount.get(), "call.cancel must fire onAbort during rejection unwind")
        assertEquals(1, attempts.get(), "cancelled call must not re-send on rejecting thread")

        // 3. Scheduler rejecting deadline timer cancels call and closes late Response (SD-26)
        verifySchedulerRejectionClosesLateResponse()
    }

    private fun verifySchedulerRejectionClosesLateResponse() {
        val direct = Executor { it.run() }
        val closedScheduler = ManualScheduler().apply { shutdown() }
        val stage = CompletableFuture<Response>()
        val transport = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage }
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(direct)
                .scheduler(closedScheduler)
                .build()
        val future =
            pipeline.sendAsync(
                sampleReq,
                RequestOptions.builder().timeout(Duration.ofSeconds(10)).build(),
            )
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertIs<RejectedExecutionException>(ex.cause)
        val lateBody = CloseCountingResponseBody.ofText("late-after-sched-reject")
        stage.complete(okResponse(sampleReq, lateBody))
        assertEquals(1, lateBody.closeCount, "late Response after rejected timer must close once")

        // Scheduler rejecting delay task also fails future with RejectedExecutionException
        val delayPipeline =
            HttpPipeline.builder(FakeHttpTransport(nonBlocking = true).respond { r, _ -> okResponse(r) })
                .remove(Retry.ID)
                .executor(direct)
                .scheduler(closedScheduler)
                .withSlot(SlotKind.RETRY, oneHourDelaySlot())
                .build()
        val delayEx =
            assertFailsWith<ExecutionException> {
                delayPipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS)
            }
        assertIs<RejectedExecutionException>(delayEx.cause)
    }

    @Test
    fun `10000 calls resolving before deadline cancel every timer and clear its leaf reference`() {
        val recordedTasks = CopyOnWriteArrayList<LeafTimerTask>()
        val recordedFutures = CopyOnWriteArrayList<ScheduledFuture<*>>()
        val delegate = ScheduledThreadPoolExecutor(1)
        val recordingScheduler =
            object : ScheduledThreadPoolExecutor(1) {
                override fun schedule(
                    command: Runnable,
                    delay: Long,
                    unit: TimeUnit,
                ): ScheduledFuture<*> {
                    if (command is LeafTimerTask) {
                        recordedTasks.add(command)
                    }
                    val f = delegate.schedule(command, delay, unit)
                    recordedFutures.add(f)
                    return f
                }
            }
        val direct = Executor { it.run() }
        try {
            val opts = RequestOptions.builder().timeout(Duration.ofSeconds(30)).build()
            repeat(TEN_THOUSAND_CALLS) {
                val stage = CompletableFuture<Response>()
                val transport = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .executor(direct)
                        .scheduler(recordingScheduler)
                        .build()
                val future = pipeline.sendAsync(sampleReq, opts)
                stage.complete(okResponse(sampleReq))
                future.get(5, TimeUnit.SECONDS).close()
            }
            // Each call arms one timer as it is queued and one as it waits on its stage.
            assertEquals(2 * TEN_THOUSAND_CALLS, recordedTasks.size)
            assertEquals(2 * TEN_THOUSAND_CALLS, recordedFutures.size)
            for (i in recordedTasks.indices) {
                assertTrue(recordedFutures[i].isCancelled, "timer $i must be cancelled")
                assertNull(recordedTasks[i].leaf, "timer $i must clear its leaf reference")
            }
        } finally {
            recordingScheduler.shutdownNow()
            delegate.shutdownNow()
        }
    }

    @Test
    fun `foreign CancellationException fails async future with isCancelled false and VME rethrows on pool`() {
        val direct = Executor { it.run() }
        val foreign = CancellationException("foreign-hook-cancel")
        val pForeign =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> okResponse(r) })
                .executor(direct)
                .onRequest(Position.CALL) { _, _ -> throw foreign }
                .build()
        val fForeign = pForeign.sendAsync(sampleReq)
        assertFalse(fForeign.isCancelled, "foreign CancellationException must leave future.isCancelled() == false")
        val ex = assertFailsWith<ExecutionException> { fForeign.get(5, TimeUnit.SECONDS) }
        val foreignWire = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(ex.cause!!)
        assertSame(foreign, foreignWire.cause)

        // VirtualMachineError completes future AND is rethrown out of the executor task (PIPE-57)
        val rethrownOnWorker = AtomicReference<Throwable?>()
        val taskFinished = CountDownLatch(1)
        val catchingExecutor =
            Executor { task ->
                val t =
                    Thread {
                        try {
                            task.run()
                        } catch (e: Throwable) {
                            rethrownOnWorker.set(e)
                        } finally {
                            taskFinished.countDown()
                        }
                    }
                t.isDaemon = true
                t.start()
            }
        val soe = StackOverflowError("synthetic-vme")
        val pVme =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> okResponse(r) })
                .executor(catchingExecutor)
                .onRequest(Position.CALL) { _, _ -> throw soe }
                .build()
        val fVme = pVme.sendAsync(sampleReq)
        assertTrue(taskFinished.await(5, TimeUnit.SECONDS))
        assertSame(soe, rethrownOnWorker.get(), "VirtualMachineError must be rethrown on executor thread")
        val vmeEx = assertFailsWith<ExecutionException> { fVme.get(5, TimeUnit.SECONDS) }
        assertSame(soe, vmeEx.cause)
    }

    @Test
    fun `nested park enforces call deadline with flag clear and preserves caller interrupt flag`() {
        // 1. Nested park call deadline (200ms real clock): interceptor and caller see DeadlineExceededException,
        //    with interrupt flag clear.
        val interceptorSawFlag = AtomicBoolean(true)
        val interceptorSawDeadline = AtomicBoolean(false)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> okResponse(r) })
                .install(TestExecutors.authAwaiting { CompletableFuture() })
                .intercept(Position.CALL) { req, chain ->
                    try {
                        chain.proceed(req)
                    } catch (e: DeadlineExceededException) {
                        interceptorSawDeadline.set(true)
                        interceptorSawFlag.set(Thread.currentThread().isInterrupted)
                        throw e
                    }
                }
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
        val start = System.nanoTime()
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(sampleReq, opts) }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertTrue(elapsedMs >= 150L, "expected ~200ms wait, elapsed=${elapsedMs}ms")
        assertTrue(interceptorSawDeadline.get(), "interceptor must see DeadlineExceededException")
        assertFalse(interceptorSawFlag.get(), "cancel running on caller thread must leave flag clear")
        assertFalse(Thread.currentThread().isInterrupted, "caller flag must be clear after call deadline")
        assertNestedParkPreservesCallerInterrupt()
    }

    @Test
    fun `sync park ends a pending authenticator stage at the attempt deadline`() {
        // CALL-5: with no scheduler the parked sync caller is what notices the attempt deadline,
        // and with call time left the attempt ends with the retryable attempt-deadline error.
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> okResponse(r) })
                .install(TestExecutors.authAwaiting { CompletableFuture() })
                .remove(Retry.ID)
                .build()
        val opts =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(10))
                .attemptTimeout(Duration.ofMillis(200))
                .build()
        val start = System.nanoTime()
        val failure =
            org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> {
                pipeline.send(
                    sampleReq,
                    opts,
                )
            }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
        assertEquals("Attempt deadline exceeded (RequestOptions.attemptTimeout)", failure.message)
        assertTrue(elapsedMs < 5_000L, "the attempt deadline must end the attempt, elapsed=${elapsedMs}ms")
    }

    private fun assertNestedParkPreservesCallerInterrupt() {
        // 2. Sync caller interrupted while parked inside CALL interceptor's proceed -> InterruptedIOException, flag set
        val parked = CountDownLatch(1)
        val interruptPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> okResponse(r) })
                .install(
                    TestExecutors.authAwaiting {
                        parked.countDown()
                        CompletableFuture()
                    },
                )
                .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                .build()
        val worker = Executors.newSingleThreadExecutor()
        try {
            val callerThread = AtomicReference<Thread>()
            val resultFlag = AtomicBoolean(false)
            val resultEx = AtomicReference<Throwable?>()
            val f =
                worker.submit {
                    callerThread.set(Thread.currentThread())
                    try {
                        interruptPipeline.send(sampleReq)
                    } catch (t: Throwable) {
                        resultEx.set(t)
                        resultFlag.set(Thread.currentThread().isInterrupted)
                    } finally {
                        Thread.interrupted()
                    }
                }
            assertTrue(parked.await(5, TimeUnit.SECONDS))
            callerThread.get().interrupt()
            f.get(5, TimeUnit.SECONDS)
            org.dexpace.sdk.core.testing.unwrapWireCause<InterruptedIOException>(resultEx.get()!!)
            assertTrue(resultFlag.get(), "sync caller interrupt flag must remain set")
        } finally {
            worker.shutdownNow()
        }
    }

    @Test
    fun `async without scheduler blocks non-transport stage inside region for deadline and cancel`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            // 1. Deadline expiry (200ms system clock, CALL-18)
            val never1 = CompletableFuture<String>()
            val deadlinePipeline =
                HttpPipeline.builder(FakeHttpTransport(nonBlocking = true).respond { r, _ -> okResponse(r) })
                    .executor(pool)
                    .withSlot(SlotKind.AUTH, nonTransportAwaitSlot(never1))
                    .build()
            val start = System.nanoTime()
            val ex =
                assertFailsWith<ExecutionException> {
                    deadlinePipeline.sendAsync(
                        sampleReq,
                        RequestOptions.builder().timeout(Duration.ofMillis(200)).build(),
                    ).get(5, TimeUnit.SECONDS)
                }
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            org.dexpace.sdk.core.testing.unwrapWireCause<DeadlineExceededException>(ex.cause!!)
            assertTrue(elapsedMs >= 150L, "expected >= 150ms wait, elapsed=${elapsedMs}ms")

            // 2. Cancel interrupts SD-21 blocking await region immediately (plant: SD-21's blocking await is a region)
            val never2 = CompletableFuture<String>()
            val entered = CountDownLatch(1)
            val cancelPipeline =
                HttpPipeline.builder(FakeHttpTransport(nonBlocking = true).respond { r, _ -> okResponse(r) })
                    .executor(pool)
                    .withSlot(SlotKind.AUTH, nonTransportAwaitSlot(never2) { entered.countDown() })
                    .build()
            val future =
                cancelPipeline.sendAsync(
                    sampleReq,
                    RequestOptions.builder().timeout(Duration.ofSeconds(30)).build(),
                )
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(future.cancel(false))
            val flush = CountDownLatch(1)
            pool.execute { flush.countDown() }
            assertTrue(flush.await(5, TimeUnit.SECONDS), "pool worker must unblock immediately on cancel")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `single carrier virtual thread yields while awaiting cancel resumption`() {
        val vt = TestExecutors.virtualThreadExecutorOrNull()
        assumeTrue(vt != null, "Virtual threads require JDK 21+")
        val hookLock = ReentrantLock()
        val stageStarted = CountDownLatch(1)
        val hookEntered = CountDownLatch(1)
        val proceedThrew = CountDownLatch(1)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> okResponse(r) })
                .executor(vt!!)
                .onRequest(Position.ATTEMPT) { req, call ->
                    call.onAbort {
                        hookEntered.countDown()
                        hookLock.lock()
                        hookLock.unlock()
                    }
                    req
                }
                .install(
                    TestExecutors.authAwaiting {
                        stageStarted.countDown()
                        CompletableFuture()
                    },
                )
                .intercept(Position.CALL) { req, chain ->
                    try {
                        chain.proceed(req)
                    } catch (e: IOException) {
                        proceedThrew.countDown()
                        throw e
                    }
                }
                .build()
        try {
            hookLock.lock()
            val callFuture = pipeline.sendAsync(sampleReq)
            assertTrue(stageStarted.await(5, TimeUnit.SECONDS))
            val cancelDone = CountDownLatch(1)
            vt.execute {
                callFuture.cancel(false)
                cancelDone.countDown()
            }
            assertTrue(hookEntered.await(5, TimeUnit.SECONDS))
            // Wait briefly until the cancelling virtual thread parks on hookLock, then release it.
            while (!hookLock.hasQueuedThreads()) {
                Thread.yield()
            }
            hookLock.unlock()
            assertTrue(cancelDone.await(5, TimeUnit.SECONDS), "cancel must finish on 1-carrier VT pool")
            assertTrue(proceedThrew.await(5, TimeUnit.SECONDS), "nested proceed must unwind on 1-carrier VT pool")
        } finally {
            if (hookLock.isHeldByCurrentThread) {
                hookLock.unlock()
            }
            vt.shutdownNow()
        }
    }

    @Test
    fun `event loop executors and Reactor NonBlocking threads are rejected per SD-53`() {
        val calls = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { r, _ ->
                calls.incrementAndGet()
                okResponse(r)
            }
        val pipeline = HttpPipeline.builder(transport).build()

        // 1. Netty EventExecutorGroup rejected synchronously at sendAsync call site
        val fakeNettyGroup =
            object : EventExecutorGroup {
                override fun execute(command: Runnable) {
                    command.run()
                }
            }
        assertFailsWith<IllegalStateException> {
            pipeline.sendAsync(sampleReq, RequestOptions.EMPTY, fakeNettyGroup)
        }
        assertEquals(0, calls.get(), "rejected Netty executor must send nothing")

        // 2. Reactor NonBlocking thread fails returned future when first task runs
        val nonBlockingExecutor =
            Executor { task ->
                val t = NonBlockingTestThread(task)
                t.isDaemon = true
                t.start()
            }
        val future = pipeline.sendAsync(sampleReq, RequestOptions.EMPTY, nonBlockingExecutor)
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertIs<IllegalStateException>(ex.cause)
        assertEquals(0, calls.get(), "rejected Reactor NonBlocking thread must send nothing")
    }

    @Test
    fun `SocketTimeoutException during cancelled call wraps as cancellation InterruptedIOException preserving cause`() {
        val cause = java.net.SocketTimeoutException("read timed out during cancel")
        val transport =
            HttpTransport { _, call ->
                call.cancel(byDeadline = false)
                throw cause
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .onRequest(Position.CALL) { req, _ -> req }
                .build()

        val thrown = org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException> { pipeline.send(sampleReq) }
        assertFalse(
            thrown is java.net.SocketTimeoutException,
            "cancelled call must not surface raw SocketTimeoutException",
        )
        assertSame(cause, thrown.cause, "cancellation wrapper must preserve original SocketTimeoutException cause")
    }

    @Test
    fun `a transport stage failing on an interrupted thread fails an asynchronous call as itself`() {
        val refused = IOException("refused")
        // Failed as the transport starts the exchange, or later, on the thread that completes the stage.
        for (isFailedAtOnce in listOf(true, false)) {
            val stage = CompletableFuture<Response>()

            fun failOnInterruptedThread() {
                Thread.currentThread().interrupt()
                stage.completeExceptionally(refused)
            }
            val transport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response = error("executeAsync answers")

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> = stage.also { if (isFailedAtOnce) failOnInterruptedThread() }
                }
            val pipeline = HttpPipeline.builder(transport).executor { it.run() }.build()
            val future = pipeline.sendAsync(sampleReq, RequestOptions.builder().maxRetries(0).build())
            if (!isFailedAtOnce) {
                failOnInterruptedThread()
            }
            assertTrue(Thread.interrupted(), "the flag is this thread's own")
            val failure =
                org.dexpace.sdk.core.testing.unwrapWireCause<NetworkException>(
                    assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }.cause!!,
                    "failed at once=$isFailedAtOnce",
                )
            assertSame<Throwable?>(refused, failure.cause)
        }
    }

    @Test
    fun `a transport failing on a blocking caller's interrupted thread is the caller's interrupt`() {
        val transport =
            HttpTransport { _, _ ->
                Thread.currentThread().interrupt()
                throw IOException("refused")
            }
        val pipeline = HttpPipeline.builder(transport).build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException> { pipeline.send(sampleReq) }
        assertTrue(Thread.interrupted(), "the flag is the caller's and must stay set")
    }

    @Test
    fun `a nested pipeline over a non-blocking transport runs on the thread its outer call holds`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val transport = FakeHttpTransport(nonBlocking = true).respond { req, _ -> TestExecutors.okResponse(req) }
            val nested = HttpPipeline.builder(transport).build().asTransport()
            val outer =
                HttpPipeline.builder(nested)
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                    .build()
            // An interceptor holds the pool's one thread, and so does a blocking caller running on it.
            outer.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()
            pool.submit<Response> { outer.send(sampleReq) }.get(5, TimeUnit.SECONDS).close()
            assertEquals(2, transport.requestCount)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `interrupting the thread an async call's interceptor holds in the transport cancels the call`() {
        val inTransport = CountDownLatch(1)
        val held = AtomicReference<Thread>()
        val transport =
            FakeHttpTransport().enqueueHandler { _, _ ->
                held.set(Thread.currentThread())
                inTransport.countDown()
                CompletableFuture()
            }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                    .build()
            val future = pipeline.sendAsync(sampleReq)
            assertTrue(inTransport.await(5, TimeUnit.SECONDS))
            held.get().interrupt()
            val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
            org.dexpace.sdk.core.testing.unwrapWireCause<InterruptedIOException>(failure.cause!!)
            assertTrue(transport.calls.single().isCancelled)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `fixed shape runs CALL, Redirect, Retry, ATTEMPT, Auth, SecretFilter, Tracing, Logging, transport`() {
        val direct = Executor { it.run() }
        for (async in listOf(false, true)) {
            val withRedirect = runFixedShapeProbe(async, direct, removeRedirect = false)
            assertEquals(
                listOf(
                    "CALL.onRequest",
                    "ATTEMPT.onRequest:hop=0:attempt=1",
                    "Auth:hop=0",
                    "Tracing.startAttempt:hop=0:attempt=1",
                    "Logging.http.request",
                    "Transport:hop=0",
                    "Logging.http.response",
                    "Tracing.endAttempt:hop=0:attempt=1",
                    "ATTEMPT.onResponse:hop=0:attempt=1",
                    "ATTEMPT.onRequest:hop=1:attempt=1",
                    "SecretStripped",
                    "Tracing.startAttempt:hop=1:attempt=1",
                    "Logging.http.request",
                    "Transport:hop=1",
                    "Logging.http.response",
                    "Tracing.endAttempt:hop=1:attempt=1",
                    "ATTEMPT.onResponse:hop=1:attempt=1",
                    "CALL.onResponse",
                ),
                withRedirect,
                "async=$async fixed shape order with Redirect",
            )

            val withoutRedirect = runFixedShapeProbe(async, direct, removeRedirect = true)
            assertEquals(
                listOf(
                    "CALL.onRequest",
                    "ATTEMPT.onRequest:hop=0:attempt=1",
                    "Auth:hop=0",
                    "Tracing.startAttempt:hop=0:attempt=1",
                    "Logging.http.request",
                    "Transport:hop=0",
                    "Logging.http.response",
                    "Tracing.endAttempt:hop=0:attempt=1",
                    "ATTEMPT.onResponse:hop=0:attempt=1",
                    "CALL.onResponse",
                ),
                withoutRedirect,
                "async=$async fixed shape order with Redirect removed",
            )
        }
    }

    @Test
    fun `cross-origin redirect strips registered secret query param before Tracing opens attempt span`() {
        val direct = Executor { it.run() }
        for (async in listOf(false, true)) {
            val tracer = RecordingTracer()
            val transport =
                FakeHttpTransport(nonBlocking = async)
                    .enqueueSync { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.FOUND)
                            .protocol(Protocol.HTTP_1_1)
                            .headers(
                                Headers.builder()
                                    .add(HttpHeaderName.LOCATION, "https://b.example/y?api_key=TOP_SECRET")
                                    .build(),
                            )
                            .build()
                    }
                    .enqueueSync { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(direct)
                    .addSecretQueryParameter("api_key")
                    .install(Tracing.create(tracer))
                    .build()
            val req = Request.builder().method(Method.GET).url(URL("https://a.example/x")).build()

            sendViaDriver(pipeline, req, async).use { assertEquals(Status.OK, it.status) }

            val attemptSpans = tracer.spans.filter { it.initialAttributes.containsKey("http.request.method") }
            assertEquals(2, attemptSpans.size, "async=$async expected two attempt spans")
            assertEquals("https://a.example/x", attemptSpans[0].attributes["url.full"])
            assertEquals(
                "https://b.example/y",
                attemptSpans[1].attributes["url.full"],
                "async=$async secret query param must be stripped by OutboundSecretFilter before Tracing runs",
            )
        }
    }

    @Test
    fun `default builder follows 302 and retries 503 while removing defaults or Sender of does neither`() {
        val direct = Executor { it.run() }
        for (async in listOf(false, true)) {
            val redirectTransport = redirect302Transport(async)
            val defaultRedirect = HttpPipeline.builder(redirectTransport).clock(ManualClock()).executor(direct).build()
            sendViaDriver(defaultRedirect, sampleReq, async).use { assertEquals(Status.OK, it.status) }
            assertEquals(2, redirectTransport.requestCount)

            val retryTransport = retry503Transport(async)
            val defaultRetry = HttpPipeline.builder(retryTransport).clock(ManualClock()).executor(direct).build()
            sendViaDriver(defaultRetry, sampleReq, async).use { assertEquals(Status.OK, it.status) }
            assertEquals(2, retryTransport.requestCount)

            val noDefaultsRedirectTransport = redirect302Transport(async)
            val noDefaults =
                HttpPipeline.builder(noDefaultsRedirectTransport)
                    .remove(Redirect.ID)
                    .remove(Retry.ID)
                    .executor(direct)
                    .build()
            sendViaDriver(noDefaults, sampleReq, async).use { assertEquals(Status.FOUND, it.status) }
            assertEquals(1, noDefaultsRedirectTransport.requestCount)

            val noDefaultsRetryTransport = retry503Transport(async)
            val noDefaultsRetry =
                HttpPipeline.builder(noDefaultsRetryTransport)
                    .remove(Redirect.ID)
                    .remove(Retry.ID)
                    .executor(direct)
                    .build()
            sendViaDriver(noDefaultsRetry, sampleReq, async).use { assertEquals(Status.SERVICE_UNAVAILABLE, it.status) }
            assertEquals(1, noDefaultsRetryTransport.requestCount)

            val emptySenderTransport = retry503Transport(async)
            val emptySender = Sender.of(emptySenderTransport)
            val emptyDesc = (emptySender as HttpPipeline).describe()
            assertTrue(emptyDesc.contains("  plugins: none\n"))
            assertTrue(emptyDesc.contains("  slots: none\n"))
            val resp =
                if (async) {
                    emptySender.sendAsync(sampleReq, RequestOptions.EMPTY, direct).get(5, TimeUnit.SECONDS)
                } else {
                    emptySender.send(sampleReq)
                }
            resp.use { assertEquals(Status.SERVICE_UNAVAILABLE, it.status) }
            assertEquals(1, emptySenderTransport.requestCount)
        }
        val blocking = HttpTransport { req, _ -> okResponse(req) }
        assertFalse(HttpPipeline.builder(blocking).build().plan.canUseFastPath)
        assertTrue(
            HttpPipeline.builder(blocking).remove(Redirect.ID).remove(Retry.ID).build().plan.canUseFastPath,
        )
        assertTrue((Sender.of(blocking) as HttpPipeline).plan.canUseFastPath)
    }

    private fun runFixedShapeProbe(
        async: Boolean,
        executor: Executor,
        removeRedirect: Boolean,
    ): List<String> {
        val timeline = CopyOnWriteArrayList<String>()
        val transport = fixedShapeTransport(async, timeline)
        val pipeline = buildFixedShapePipeline(transport, executor, timeline, removeRedirect)
        val req =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://a.example/start"))
                .addHeader(HttpHeaderName.COOKIE, "session=abc")
                .build()
        val expectedStatus = if (removeRedirect) Status.FOUND else Status.OK
        sendViaDriver(pipeline, req, async).use { assertEquals(expectedStatus, it.status) }
        return timeline.toList()
    }

    private fun fixedShapeTransport(
        async: Boolean,
        timeline: MutableList<String>,
    ): FakeHttpTransport =
        FakeHttpTransport(nonBlocking = async).respond { req, call ->
            timeline.add("Transport:hop=${call.hop}")
            if (call.hop == 0) {
                assertEquals("Bearer tok", req.headers.get(HttpHeaderName.AUTHORIZATION))
                assertEquals("session=abc", req.headers.get(HttpHeaderName.COOKIE))
                Response.builder()
                    .request(req)
                    .status(Status.FOUND)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(Headers.builder().add(HttpHeaderName.LOCATION, "https://b.example/next").build())
                    .build()
            } else {
                assertNull(req.headers.get(HttpHeaderName.AUTHORIZATION))
                assertNull(req.headers.get(HttpHeaderName.COOKIE))
                okResponse(req)
            }
        }

    private fun buildFixedShapePipeline(
        transport: HttpTransport,
        executor: Executor,
        timeline: MutableList<String>,
        removeRedirect: Boolean,
    ): HttpPipeline {
        val recAuth = recordingAuth(timeline)
        val secretSink = secretStrippedSink(timeline)
        val builder =
            HttpPipeline.builder(transport)
                .executor(executor)
                .addEventSink(secretSink)
                .onRequest(Position.CALL) { r, _ -> r.also { timeline.add("CALL.onRequest") } }
                .onResponse(Position.CALL) { resp, _ -> resp.also { timeline.add("CALL.onResponse") } }
                .onRequest(Position.ATTEMPT) { r, c ->
                    r.also { timeline.add("ATTEMPT.onRequest:hop=${c.hop}:attempt=${c.attempt}") }
                }
                .onResponse(Position.ATTEMPT) { resp, c ->
                    resp.also { timeline.add("ATTEMPT.onResponse:hop=${c.hop}:attempt=${c.attempt}") }
                }
                .install(
                    Auth.builder()
                        .addAuthenticator(recAuth)
                        .defaultSecurity(SecurityRequirement.of("rec"))
                        .build(),
                )
                .install(Tracing.create(timelineTracer(timeline)))
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(TimelineSlf4jLogger(timeline)))
                        .build(),
                )
        if (removeRedirect) {
            builder.remove(Redirect.ID)
        }
        return builder.build()
    }

    private fun timelineTracer(timeline: MutableList<String>): Tracer =
        object : Tracer {
            override fun startSpan(
                name: String,
                attributes: Map<String, Any>,
            ): org.dexpace.sdk.core.instrumentation.Span {
                if (!attributes.containsKey("http.request.method")) {
                    return org.dexpace.sdk.core.instrumentation.Span.NOOP
                }
                val label = "hop=${attributes["hop"]}:attempt=${attributes["attempt"]}"
                timeline.add("Tracing.startAttempt:$label")
                return object : org.dexpace.sdk.core.instrumentation.Span {
                    override val isRecording: Boolean = true
                    override val traceId: String = "00000000000000000000000000000000"
                    override val spanId: String = "0000000000000000"

                    override fun setAttribute(
                        key: String,
                        value: Any,
                    ): org.dexpace.sdk.core.instrumentation.Span = this

                    override fun setError(errorType: String): org.dexpace.sdk.core.instrumentation.Span = this

                    override fun makeCurrent(): org.dexpace.sdk.core.instrumentation.TracingScope =
                        org.dexpace.sdk.core.instrumentation.TracingScope {}

                    override fun end() {
                        timeline.add("Tracing.endAttempt:$label")
                    }

                    override fun end(throwable: Throwable) {
                        timeline.add("Tracing.endAttempt:$label")
                    }
                }
            }
        }

    private fun recordingAuth(timeline: MutableList<String>): Authenticator =
        object : Authenticator {
            override val scheme: String = "rec"

            override fun authenticate(
                request: Request,
                call: Call,
                scopes: List<String>,
            ): Request {
                timeline.add("Auth:hop=${call.hop}")
                return request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Bearer tok").build()
            }
        }

    private fun secretStrippedSink(timeline: MutableList<String>): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.SECRET_STRIPPED

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                timeline.add("SecretStripped")
            }
        }

    private fun redirect302Transport(async: Boolean): FakeHttpTransport =
        FakeHttpTransport(nonBlocking = async)
            .enqueueSync { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.FOUND)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example/target").build())
                    .build()
            }
            .enqueueSync { req, _ -> okResponse(req) }

    private fun retry503Transport(async: Boolean): FakeHttpTransport =
        FakeHttpTransport(nonBlocking = async)
            .enqueueSync { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.SERVICE_UNAVAILABLE)
                    .protocol(Protocol.HTTP_1_1)
                    .build()
            }
            .enqueueSync { req, _ -> okResponse(req) }

    private fun sendViaDriver(
        pipeline: HttpPipeline,
        request: Request,
        async: Boolean,
    ): Response =
        if (async) {
            pipeline.sendAsync(request).get(5, TimeUnit.SECONDS)
        } else {
            pipeline.send(request)
        }

    private class TimelineSlf4jLogger(
        private val timeline: MutableList<String>,
        private val delegate: RecordingSlf4jLogger = RecordingSlf4jLogger(),
    ) : Logger by delegate {
        override fun atInfo(): LoggingEventBuilder = atLevel(Level.INFO)

        override fun atLevel(level: Level): LoggingEventBuilder {
            val inner = delegate.atLevel(level)
            var eventName: String? = null
            return object : LoggingEventBuilder by inner {
                override fun addKeyValue(
                    key: String?,
                    value: Any?,
                ): LoggingEventBuilder {
                    if (key == "event" && value is String) {
                        eventName = value
                    }
                    inner.addKeyValue(key, value)
                    return this
                }

                override fun log() {
                    eventName?.let { timeline.add("Logging.$it") }
                    inner.log()
                }

                override fun log(msg: String?) {
                    eventName?.let { timeline.add("Logging.$it") }
                    inner.log(msg)
                }
            }
        }
    }

    private fun oneHourDelaySlot(barrier: CyclicBarrier? = null): SlotStage =
        object : SlotStage {
            override val description: String = "delay-1h"

            override suspend fun execute(
                call: Call,
                request: Request,
                chainAttributes: ChainAttributes?,
                nextStage: Int,
            ): Response {
                barrier?.await(5, TimeUnit.SECONDS)
                Suspensions.delay(call, Duration.ofHours(1))
                return call.descend(nextStage, request, chainAttributes)
            }
        }

    private fun nonTransportAwaitSlot(
        stage: CompletionStage<String>,
        onEnter: () -> Unit = {},
    ): SlotStage =
        object : SlotStage {
            override val description: String = "non-transport-await"

            override suspend fun execute(
                call: Call,
                request: Request,
                chainAttributes: ChainAttributes?,
                nextStage: Int,
            ): Response {
                onEnter()
                Suspensions.awaitStage(call, stage, isTransportStage = false)
                return call.descend(nextStage, request, chainAttributes)
            }
        }

    @Test
    fun `slot grid runs Redirect Retry Auth Logging across sync direct pool drivers and restarts attempt per hop`() {
        val pool = Executors.newFixedThreadPool(2)
        val ioPool = Executors.newSingleThreadExecutor()
        try {
            val direct = Executor { it.run() }
            runSlotGridForDriver(async = false, executor = direct, ioPool = ioPool, label = "sync")
            runSlotGridForDriver(async = true, executor = direct, ioPool = ioPool, label = "async-direct")
            runSlotGridForDriver(async = true, executor = pool, ioPool = ioPool, label = "async-pool")
        } finally {
            pool.shutdownNow()
            ioPool.shutdownNow()
        }
    }

    @Test
    fun `slot grid runs Redirect Retry Auth Logging across virtual thread executor on JDK 21`() {
        val vt = TestExecutors.virtualThreadExecutorOrNull()
        assumeTrue(vt != null, "Virtual threads require JDK 21+")
        val ioPool = Executors.newSingleThreadExecutor()
        try {
            runSlotGridForDriver(async = true, executor = requireNotNull(vt), ioPool = ioPool, label = "async-vt")
        } finally {
            vt?.shutdownNow()
            ioPool.shutdownNow()
        }
    }

    private fun runSlotGridForDriver(
        async: Boolean,
        executor: Executor,
        ioPool: Executor,
        label: String,
    ) {
        val modes = listOf("blocking", "async-inline", "async-offthread")
        for (mode in modes) {
            val seenHopAttempts = CopyOnWriteArrayList<Pair<Int, Int>>()
            val callHookCalls = AtomicInteger(0)
            val body503 = CloseCountingResponseBody.ofText("unavailable")
            val body302 = CloseCountingResponseBody.ofText("moved")
            val body200 = CloseCountingResponseBody.ofText("ok")
            val transport = scriptedSlotTransport(mode, ioPool, body503, body302, body200)
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(ManualClock())
                    .executor(executor)
                    .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build())
                    .install(
                        Auth.builder()
                            .addAuthenticator(stampBearerAuth())
                            .defaultSecurity(SecurityRequirement.of("b"))
                            .build(),
                    )
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.HEADERS)
                            .logger(ClientLogger.forTesting(RecordingSlf4jLogger()))
                            .build(),
                    )
                    .onRequest(Position.CALL) { req, _ ->
                        callHookCalls.incrementAndGet()
                        req
                    }
                    .onRequest(Position.ATTEMPT) { req, call ->
                        seenHopAttempts.add(call.hop to call.attempt)
                        req
                    }
                    .build()

            val resp = sendViaDriver(pipeline, sampleReq, async)
            resp.use { assertEquals(Status.OK, it.status, "$label/$mode") }
            assertEquals(1, callHookCalls.get(), "$label/$mode CALL hook must run once (PLUG-2)")
            assertEquals(
                listOf(0 to 1, 0 to 2, 1 to 1),
                seenHopAttempts.toList(),
                "$label/$mode attempt must restart per hop (SD-20, CALL-17)",
            )
            assertEquals(1, body503.closeCount, "$label/$mode superseded 503 must close once")
            assertEquals(1, body302.closeCount, "$label/$mode superseded 302 must close once")
            assertEquals(1, body200.closeCount, "$label/$mode final 200 closed by caller")
        }
    }

    private fun scriptedSlotTransport(
        mode: String,
        ioPool: Executor,
        body503: CloseCountingResponseBody,
        body302: CloseCountingResponseBody,
        body200: CloseCountingResponseBody,
    ): HttpTransport {
        val step = AtomicInteger(0)
        val respond: (Request) -> Response = { req ->
            assertEquals("Bearer slot-tok", req.headers.get(HttpHeaderName.AUTHORIZATION))
            when (step.getAndIncrement()) {
                0 ->
                    Response.builder()
                        .request(req)
                        .status(Status.SERVICE_UNAVAILABLE)
                        .protocol(Protocol.HTTP_1_1)
                        .body(body503)
                        .build()
                1 ->
                    Response.builder()
                        .request(req)
                        .status(Status.FOUND)
                        .protocol(Protocol.HTTP_1_1)
                        .headers(Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example/hop2").build())
                        .body(body302)
                        .build()
                else -> okResponse(req, body200)
            }
        }
        return when (mode) {
            "blocking" -> HttpTransport { req, _ -> respond(req) }
            "async-inline" -> FakeHttpTransport(nonBlocking = true).respond { req, _ -> respond(req) }
            else ->
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response = respond(request)

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> {
                        val stage = CompletableFuture<Response>()
                        ioPool.execute { stage.complete(respond(request)) }
                        return stage
                    }
                }
        }
    }

    private fun stampBearerAuth(): Authenticator =
        object : Authenticator {
            override val scheme: String = "b"

            override fun authenticate(
                request: Request,
                call: Call,
                scopes: List<String>,
            ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Bearer slot-tok").build()
        }

    @Test
    fun `maxRetries 10000 with zero delay and inline async stage is stack-safe and 1ns timeout expires`() {
        val direct = Executor { it.run() }
        for (async in listOf(false, true)) {
            val count = AtomicInteger(0)
            val transport =
                FakeHttpTransport(nonBlocking = true).respond { req, _ ->
                    if (count.incrementAndGet() <= TEN_THOUSAND_CALLS) {
                        Response.builder()
                            .request(req)
                            .status(Status.SERVICE_UNAVAILABLE)
                            .protocol(Protocol.HTTP_1_1)
                            .build()
                    } else {
                        okResponse(req)
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(direct)
                    .install(Retry.builder().maxRetries(TEN_THOUSAND_CALLS).fixedDelay(Duration.ZERO).build())
                    .build()
            sendViaDriver(pipeline, sampleReq, async).use { assertEquals(Status.OK, it.status) }
            assertEquals(TEN_THOUSAND_CALLS + 1, count.get(), "async=$async must run all 10,001 attempts")
        }
        val clock = ManualClock()
        val p1ns =
            HttpPipeline.builder(HttpTransport { req, _ -> okResponse(req) })
                .clock(clock)
                .onRequest(Position.CALL) { req, _ ->
                    clock.advance(Duration.ofNanos(1))
                    req
                }
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofNanos(1)).build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { p1ns.send(sampleReq, opts) }
    }

    @Test
    fun `unchecked exceptions from slot callees skip onFailure, do not retry, and close held responses`() {
        val sites = listOf("authenticator", "redirectPredicate", "retryPredicate", "retryDelay")
        for (site in sites) {
            for (throwError in listOf(false, true)) {
                verifyUncheckedSlotCallee(site, throwError)
            }
        }
    }

    private fun verifyUncheckedSlotCallee(
        site: String,
        throwError: Boolean,
    ) {
        val expected: Throwable = if (throwError) AssertionError("err-$site") else IllegalArgumentException("rt-$site")
        val failureHookCount = AtomicInteger(0)
        val attempts = AtomicInteger(0)
        val body = CloseCountingResponseBody.ofText("held-$site")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                attempts.incrementAndGet()
                val status = if (site == "redirectPredicate") Status.FOUND else Status.SERVICE_UNAVAILABLE
                val hb = Headers.builder()
                if (site == "redirectPredicate") {
                    hb.add(HttpHeaderName.LOCATION, "https://api.example/next")
                }
                Response.builder()
                    .request(req)
                    .status(status)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(hb.build())
                    .body(body)
                    .build()
            }
        val builder =
            HttpPipeline.builder(transport)
                .onFailure(Position.CALL) { err, _ ->
                    failureHookCount.incrementAndGet()
                    err
                }
        configureFailingSlotCallee(builder, site, expected)
        val actual = assertFailsWith<Throwable> { builder.build().send(sampleReq) }
        assertSame(expected, actual, "site=$site throwError=$throwError must propagate unchanged")
        assertEquals(0, failureHookCount.get(), "site=$site unchecked exception must skip onFailure")
        val expectedAttempts = if (site == "authenticator") 0 else 1
        assertEquals(expectedAttempts, attempts.get(), "site=$site must not retry unchecked exception")
        assertEquals(expectedAttempts, body.closeCount, "site=$site must close held response once")
    }

    private fun configureFailingSlotCallee(
        builder: HttpPipeline.Builder,
        site: String,
        expected: Throwable,
    ) {
        when (site) {
            "authenticator" ->
                builder.install(
                    Auth.builder()
                        .addAuthenticator(
                            object : Authenticator {
                                override val scheme: String = "boom"

                                override fun authenticate(
                                    request: Request,
                                    call: Call,
                                    scopes: List<String>,
                                ): Request = throwExpected(expected)
                            },
                        )
                        .defaultSecurity(SecurityRequirement.of("boom"))
                        .build(),
                )
            "redirectPredicate" ->
                builder.install(Redirect.builder().redirectPredicate { throwExpected(expected) }.build())
            "retryPredicate" ->
                builder.install(Retry.builder().retryPredicate { throwExpected(expected) }.build())
            "retryDelay" ->
                builder.install(Retry.builder().delayStrategy { throwExpected(expected) }.build())
        }
    }

    @Test
    fun `sync interrupt during sync backoff aborts call so CALL FailureHook cannot replace it`() {
        val body503 = CloseCountingResponseBody.ofText("retry-me")
        val attempts = AtomicInteger(0)
        val failureHookRan = AtomicInteger(0)
        val interruptingClock =
            object : Clock {
                override fun now(): Instant = Instant.EPOCH

                override fun nanoTime(): Long = 0L

                override fun sleep(duration: Duration) {
                    throw InterruptedException("interrupted-during-sync-backoff")
                }
            }
        val transport =
            HttpTransport { req, _ ->
                attempts.incrementAndGet()
                Response.builder()
                    .request(req)
                    .status(Status.SERVICE_UNAVAILABLE)
                    .protocol(Protocol.HTTP_1_1)
                    .body(body503)
                    .build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(interruptingClock)
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ofSeconds(1)).build())
                .onFailure(Position.CALL) { _, _ ->
                    failureHookRan.incrementAndGet()
                    MappedIOException("must-not-override-backoff-interrupt")
                }
                .build()

        try {
            val ex = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { pipeline.send(sampleReq) }
            assertIs<InterruptedIOException>(ex, "sync interrupt in sync backoff must cancel call (SD-33)")
            assertTrue(Thread.currentThread().isInterrupted, "caller interrupt flag must remain set")
            assertEquals(1, attempts.get(), "interrupted backoff must not issue second attempt")
            assertEquals(1, body503.closeCount, "superseded 503 must be closed once before backoff")
            assertEquals(1, failureHookRan.get(), "CALL FailureHook still observes the failure")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `rejected resumption with real Retry cancels call before unwinding so no retry or backoff follows`() {
        val ctxLocal = ThreadLocal<String?>()
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val stage = CompletableFuture<Response>()
        val attempts = AtomicInteger(0)
        val probe = RejectionProbe(ctxLocal)
        val transport =
            FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ ->
                attempts.incrementAndGet()
                stage
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .executor(rejectSecondExecutor())
                .scheduler(scheduler)
                .addContextPropagator(threadLocalPropagator(ctxLocal))
                .addEventSink(probe.sink)
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ofSeconds(1)).build())
                .onFailure(Position.CALL) { err, _ ->
                    probe.failureHookCtx.set(ctxLocal.get())
                    err
                }
                .build()

        ctxLocal.set("caller-ctx-42")
        val future =
            try {
                pipeline.sendAsync(sampleReq)
            } finally {
                ctxLocal.remove()
            }
        val body503 = CloseCountingResponseBody.ofText("503-carried")
        stage.complete(
            Response.builder()
                .request(sampleReq)
                .status(Status.SERVICE_UNAVAILABLE)
                .protocol(Protocol.HTTP_1_1)
                .body(body503)
                .build(),
        )
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertIs<RejectedExecutionException>(ex.cause)
        assertEquals(1, body503.closeCount, "carried 503 must close once on rejected resumption")
        assertEquals(1, attempts.get(), "cancelled call must not re-send a second attempt")
        assertEquals(0, scheduler.pendingCount, "cancelled call must not schedule a backoff task")
        assertEquals(0, probe.retriesScheduled.get(), "cancelled call must not emit RetryScheduled")
        assertEquals(1, probe.finishedCount.get(), "CallFinished must emit once during rejection unwind")
        assertEquals("caller-ctx-42", probe.failureHookCtx.get(), "FailureHook must see restored context")
        assertEquals("caller-ctx-42", probe.finishedCtx.get(), "CallFinished must see restored context")
    }

    @Test
    fun `an executor that throws after taking a resumption resumes the call once`() {
        // An executor that keeps the resumption task, throws, and runs the task later unwinds the
        // call with what it threw; the task it runs then finds the resumption claimed, so the call is
        // not resumed a second time and the carried response is not closed again.
        val stage = CompletableFuture<Response>()
        val transport = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage }
        val kept = AtomicReference<Runnable>()
        val submits = AtomicInteger(0)
        val thrown = IllegalStateException("took the resumption, then failed")
        val executor =
            Executor { task ->
                if (submits.incrementAndGet() == 1) {
                    task.run()
                } else {
                    kept.set(task)
                    throw thrown
                }
            }
        val future = HttpPipeline.builder(transport).executor(executor).build().sendAsync(sampleReq)
        val body = CloseCountingResponseBody.ofText("carried")
        stage.complete(
            Response.builder()
                .request(sampleReq)
                .status(Status.OK)
                .protocol(Protocol.HTTP_1_1)
                .body(body)
                .build(),
        )
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(thrown, ex.cause)

        kept.get().run()

        assertEquals(1, body.closeCount, "the carried response must close once")
        assertSame(thrown, assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }.cause)
    }

    @Test
    fun `an executor that throws on a task, before or after running it, ends the call with what it threw`() {
        // SD-26, PIPE-57: an executor that throws on the first task or on a resumption, whether it ran
        // the task in place first or not, fails the call with what it threw and stops it there: no
        // attempt follows, every response is closed once and CallFinished is emitted once, unless
        // the call never started. A virtual-machine error is also rethrown, from sendAsync for the
        // first task and to the thread dispatching a resumption.
        val rows =
            listOf(true, false).flatMap { onFirstTask ->
                listOf(true, false).flatMap { ranTask ->
                    listOf("state", "rejection", "vm").map { kind -> Triple(onFirstTask, ranTask, kind) }
                }
            }
        for ((onFirstTask, ranTask, kind) in rows) {
            assertExecutorFailureEndsCall(onFirstTask, ranTask, kind)
        }
    }

    @Test
    fun `a response nobody receives is closed when the executor runs the call and then throws a VM error`() {
        // SEAM-30: sendAsync rethrows the error in place of its future, so the response the call
        // already delivered reaches nobody and is closed.
        val body = CloseCountingResponseBody.ofText("unreceived")
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req, body) }
        val overflow = InternalError("ran the call, then failed")
        val executor =
            Executor { task ->
                task.run()
                throw overflow
            }
        val pipeline = HttpPipeline.emptyBuilder(transport).executor(executor).build()

        assertSame(overflow, assertFailsWith<InternalError> { pipeline.sendAsync(sampleReq) })
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    private fun assertExecutorFailureEndsCall(
        onFirstTask: Boolean,
        ranTask: Boolean,
        kind: String,
    ) {
        val row = "onFirstTask=$onFirstTask ranTask=$ranTask kind=$kind"
        val thrown: Throwable =
            when (kind) {
                "state" -> IllegalStateException(row)
                "rejection" -> RejectedExecutionException(row)
                else -> InternalError(row)
            }
        val bodies = CopyOnWriteArrayList<CloseCountingResponseBody>()
        val stages = CopyOnWriteArrayList<CompletableFuture<Response>>()
        val attempts = AtomicInteger(0)

        fun response(status: Status): Response {
            val body = CloseCountingResponseBody.ofText("r")
            bodies.add(body)
            return Response.builder()
                .request(sampleReq)
                .status(status)
                .protocol(Protocol.HTTP_1_1)
                .body(body)
                .build()
        }
        val transport = FakeHttpTransport(nonBlocking = true)
        transport.enqueueHandler { _, _ ->
            attempts.incrementAndGet()
            CompletableFuture.completedFuture(response(Status.SERVICE_UNAVAILABLE))
        }
        repeat(3) {
            transport.enqueueHandler { _, _ ->
                attempts.incrementAndGet()
                CompletableFuture<Response>().also { stages.add(it) }
            }
        }
        val submits = AtomicInteger(0)
        val throwOn = if (onFirstTask) 1 else 2
        val executor =
            Executor { task ->
                val n = submits.incrementAndGet()
                if (n != throwOn || ranTask) {
                    task.run()
                }
                if (n == throwOn) {
                    throw thrown
                }
            }
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val probe = RejectionProbe(ThreadLocal())
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(Retry.builder().maxRetries(3).fixedDelay(Duration.ofSeconds(1)).build())
                .executor(executor)
                .clock(clock)
                .scheduler(scheduler)
                .addEventSink(probe.sink)
                .build()

        val sent = runCatching { pipeline.sendAsync(sampleReq) }
        val (dispatched, reported) = runCapturingUncaught { scheduler.runAll() }
        // Answer each attempt in flight with a retryable status: a call the executor's
        // failure did not stop would back off and send another attempt.
        var answered = 0
        while (answered < stages.size) {
            stages[answered++].complete(response(Status.SERVICE_UNAVAILABLE))
            scheduler.runAll()
        }

        if (onFirstTask && kind == "vm") {
            assertSame(thrown, sent.exceptionOrNull(), row)
        } else {
            val failure =
                assertFailsWith<ExecutionException>(row) { sent.getOrThrow().get(5, TimeUnit.SECONDS) }
            assertSame(thrown, failure.cause, row)
        }
        assertNull(dispatched.exceptionOrNull(), row)
        if (!onFirstTask && kind == "vm") {
            assertSame(thrown, reported, row)
        } else {
            assertNull(reported, row)
        }
        val attemptsBefore = if (onFirstTask) 0 else 1
        assertEquals(attemptsBefore + (if (ranTask) 1 else 0), attempts.get(), "$row: no attempt may follow")
        assertEquals(bodies.map { 1 }, bodies.map { it.closeCount }, "$row: each response closed once")
        val started = !onFirstTask || ranTask
        assertEquals(if (started) 1 else 0, probe.finishedCount.get(), "$row: CallFinished once if started")
        assertEquals(0, scheduler.pendingCount, row)
    }

    private fun runCapturingUncaught(block: () -> Unit): Pair<Result<Unit>, Throwable?> {
        val thread = Thread.currentThread()
        val previousHandler = thread.uncaughtExceptionHandler
        val reported = AtomicReference<Throwable?>()
        thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> reported.set(e) }
        val result =
            try {
                runCatching(block)
            } finally {
                thread.uncaughtExceptionHandler = previousHandler
            }
        return result to reported.get()
    }

    @Test
    fun `a resumption and an executor that throws after taking it settle the call once (1000 races)`() {
        // The resumption task, run on another thread, and the executor's failure race to claim the
        // resumption; whichever wins, the call resumes once and its response is closed once.
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(THOUSAND_RACES) { race ->
                val stage = CompletableFuture<Response>()
                val transport = FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> stage }
                val ran = CountDownLatch(1)
                val taskFailure = AtomicReference<Throwable>()
                val submits = AtomicInteger(0)
                val executor =
                    Executor { task ->
                        if (submits.incrementAndGet() != 2) {
                            task.run()
                            return@Executor
                        }
                        val go = CountDownLatch(1)
                        pool.execute {
                            try {
                                assertTrue(go.await(5, TimeUnit.SECONDS), "race $race: go latch did not fire")
                                task.run()
                            } catch (t: Throwable) {
                                taskFailure.set(t)
                            } finally {
                                ran.countDown()
                            }
                        }
                        go.countDown()
                        error("took the resumption, then failed")
                    }
                val future = HttpPipeline.emptyBuilder(transport).executor(executor).build().sendAsync(sampleReq)
                val body = CloseCountingResponseBody.ofText("raced")

                stage.complete(okResponse(sampleReq, body))

                assertTrue(ran.await(5, TimeUnit.SECONDS), "race $race: the task must run")
                runCatching { future.get(5, TimeUnit.SECONDS) }.getOrNull()?.close()
                assertNull(taskFailure.get(), "race $race: the resumption task threw")
                assertEquals(1, body.closeCount, "race $race: the response must be closed once")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun rejectSecondExecutor(): Executor {
        val submits = AtomicInteger(0)
        return Executor { task ->
            if (submits.incrementAndGet() == 1) {
                task.run()
            } else {
                throw RejectedExecutionException("resumption-rejected-with-retry")
            }
        }
    }

    private class RejectionProbe(
        private val ctxLocal: ThreadLocal<String?>,
    ) {
        val failureHookCtx: AtomicReference<String?> = AtomicReference()
        val finishedCtx: AtomicReference<String?> = AtomicReference()
        val retriesScheduled: AtomicInteger = AtomicInteger(0)
        val finishedCount: AtomicInteger = AtomicInteger(0)
        val sink: EventSink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean =
                    definition === CoreEvents.CALL_FINISHED || definition === CoreEvents.RETRY_SCHEDULED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    if (payload is RetryScheduled) {
                        retriesScheduled.incrementAndGet()
                    } else if (payload is CallFinished) {
                        finishedCount.incrementAndGet()
                        finishedCtx.set(ctxLocal.get())
                    }
                }
            }
    }

    @Test
    fun `async cancel with HttpErrorMapping, Auth, and Logging aborts wire, closes late body, and ends spans`() {
        verifyStalledOkHttpCancelEndsSpansAndAborts()
        verifyLateAsyncResponseClosesBodyAndEndsSpans()
    }

    private fun verifyStalledOkHttpCancelEndsSpansAndAborts() {
        val arrived = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        val seenKey = AtomicReference<String?>()
        val okCanceled = CountDownLatch(1)
        val okFailed = CountDownLatch(1)
        val (serverCerts, clientCerts) = localhostCerts()
        val server = stalledServer(serverCerts, arrived, releaseServer, seenKey)
        val okClient = cancelObservingOkHttpClient(clientCerts, okCanceled, okFailed)
        val pool = Executors.newSingleThreadExecutor()
        val tracer = RecordingTracer()
        try {
            val req = Request.builder().method(Method.GET).url(server.url("/stall").toUrl()).build()
            val pipeline = cancelPipeline(OkHttpTransport.create(okClient), pool, tracer)
            val future = pipeline.sendAsync(req)
            assertTrue(arrived.await(5, TimeUnit.SECONDS), "server must receive request before cancel")
            assertEquals("k-235", seenKey.get(), "Auth plugin must stamp X-Api-Key on stalled request")
            assertTrue(future.cancel(true))
            assertTrue(future.isCancelled)
            assertTrue(okCanceled.await(5, TimeUnit.SECONDS), "OkHttp call must be canceled while server is stalled")
            assertTrue(okFailed.await(5, TimeUnit.SECONDS), "OkHttp call must fail promptly after cancel")
            assertCallAndAttemptSpansEnded(tracer, "GET")
        } finally {
            releaseServer.countDown()
            server.close()
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS), "worker pool must exit cleanly")
            okClient.dispatcher.executorService.shutdownNow()
            okClient.connectionPool.evictAll()
        }
    }

    private fun verifyLateAsyncResponseClosesBodyAndEndsSpans() {
        val pool = Executors.newSingleThreadExecutor()
        val tracer = RecordingTracer()
        val entered = CountDownLatch(1)
        val stage = CompletableFuture<Response>()
        val seenKey = AtomicReference<String?>()
        val transport =
            FakeHttpTransport(nonBlocking = true).enqueueHandler { req, _ ->
                seenKey.set(req.headers.get(HttpHeaderName.of("X-Api-Key")))
                entered.countDown()
                stage
            }
        try {
            val pipeline = cancelPipeline(transport, pool, tracer)
            val future = pipeline.sendAsync(sampleReq)
            assertTrue(entered.await(5, TimeUnit.SECONDS), "async transport must be invoked before cancel")
            flushExecutor(pool)
            assertEquals("k-235", seenKey.get(), "Auth plugin must stamp X-Api-Key on async request")
            assertTrue(future.cancel(true))
            val lateBody = CloseCountingResponseBody.ofText("late-235")
            stage.complete(okResponse(sampleReq, lateBody))
            flushExecutor(pool)
            assertEquals(1, lateBody.closeCount, "late response arriving after cancel must close once")
            assertCallAndAttemptSpansEnded(tracer, "GET")
        } finally {
            pool.shutdownNow()
            assertTrue(pool.awaitTermination(5, TimeUnit.SECONDS), "worker pool must exit cleanly")
        }
    }

    private fun cancelPipeline(
        transport: HttpTransport,
        pool: Executor,
        tracer: Tracer,
    ): HttpPipeline {
        val keyHeader = HttpHeaderName.of("X-Api-Key")
        val auth =
            Auth.builder()
                .addAuthenticator(ApiKeyAuthenticator.header("k", keyHeader, "k-235"))
                .defaultSecurity(SecurityRequirement.of("k"))
                .build()
        val logging =
            Logging.builder()
                .level(HttpLogLevel.HEADERS)
                .logger(ClientLogger.forTesting(RecordingSlf4jLogger()))
                .build()
        return HttpPipeline.builder(transport)
            .executor(pool)
            .install(HttpErrorMapping.INSTANCE)
            .install(auth)
            .install(Tracing.create(tracer))
            .install(logging)
            .build()
    }

    private fun localhostCerts(): Pair<HandshakeCertificates, HandshakeCertificates> {
        val held =
            HeldCertificate.Builder()
                .addSubjectAlternativeName("localhost")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val server = HandshakeCertificates.Builder().heldCertificate(held).build()
        val client = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()
        return server to client
    }

    private fun stalledServer(
        serverCerts: HandshakeCertificates,
        arrived: CountDownLatch,
        releaseServer: CountDownLatch,
        seenKey: AtomicReference<String?>,
    ): MockWebServer =
        MockWebServer().apply {
            useHttps(serverCerts.sslSocketFactory())
            dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        seenKey.set(request.headers["X-Api-Key"])
                        arrived.countDown()
                        releaseServer.await(10, TimeUnit.SECONDS)
                        return MockResponse.Builder().code(200).body("after-release").build()
                    }
                }
            start()
        }

    private fun cancelObservingOkHttpClient(
        clientCerts: HandshakeCertificates,
        canceled: CountDownLatch,
        failed: CountDownLatch,
    ): OkHttpClient =
        OkHttpClient.Builder()
            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
            .eventListener(
                object : EventListener() {
                    override fun canceled(call: okhttp3.Call) {
                        canceled.countDown()
                    }

                    override fun callFailed(
                        call: okhttp3.Call,
                        ioe: IOException,
                    ) {
                        failed.countDown()
                    }
                },
            )
            .build()

    private fun assertCallAndAttemptSpansEnded(
        tracer: RecordingTracer,
        method: String,
    ) {
        val callSpan = tracer.spans.single { "http.request.method" !in it.attributes }
        val attemptSpan = tracer.spans.single { it.attributes["http.request.method"] == method }
        assertEquals(2, tracer.spans.size, "expected exactly call and attempt spans")
        assertTrue(attemptSpan.endLatch.await(5, TimeUnit.SECONDS), "attempt span must end after cancel")
        assertTrue(callSpan.endLatch.await(5, TimeUnit.SECONDS), "call span must end after cancel")
        assertSame(callSpan, attemptSpan.parentAtStart, "attempt span must be a child of call span")
    }

    private class NonBlockingTestThread(task: Runnable) : Thread(task, "reactor-nonblocking"), NonBlocking

    private class MappedIOException(message: String) : IOException(message)

    companion object {
        private const val TEN_RUNS = 10
        private const val THOUSAND_RACES = 1_000
        private const val TEN_THOUSAND_CALLS = 10_000
        private const val HUNDRED_THOUSAND_RACES = 100_000
    }
}
