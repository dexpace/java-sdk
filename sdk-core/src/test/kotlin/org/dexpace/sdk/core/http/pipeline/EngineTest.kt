/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EngineTest {
    private val sampleReq = Request.builder().method(Method.GET).url(URL("https://api.example/e")).build()
    private val markerHeader = "X-Call-Marker"

    private fun okResponse(
        req: Request = sampleReq,
        body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("ok"),
    ): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()

    @Test
    fun `fast path 2 checks the deadline before calling the transport`() {
        val reads = AtomicLong(0L)
        val advancingClock =
            object : Clock {
                override fun now(): Instant = Instant.EPOCH

                override fun monotonic(): Long {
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
        val pipeline = HttpPipeline.builder(transport).clock(advancingClock).build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()

        assertFailsWith<DeadlineExceededException> { pipeline.send(sampleReq, opts) }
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
            assertFailsWith<InterruptedIOException> { Sender.of(ignoringEmptyTransport).send(sampleReq) }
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
            val ex = assertFailsWith<IOException> { hookedPipeline.send(sampleReq) }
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
            val ex = assertFailsWith<IOException> { pipeline.send(sampleReq) }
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

                override fun monotonic(): Long {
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
            assertFailsWith<DeadlineExceededException> { pipeline.send(sampleReq, opts) }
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

        val ex = assertFailsWith<IOException> { pipeline.send(sampleReq) }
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

    private class MappedIOException(message: String) : IOException(message)
}
