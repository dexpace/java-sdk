/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import java.io.IOException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame

class FailureHookTest {
    private val sampleReq = Request.builder().method(Method.GET).url(URL("https://api.example/f")).build()

    @Test
    fun `PLUG-16 deciding input CALL onRequest IOException reaches CALL FailureHook`() {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val hookCalls = AtomicInteger(0)
        val pipeline =
            HttpPipeline.builder(transport)
                .onRequest(Position.CALL) { _, _ -> throw IOException("pre-send-fail") }
                .onFailure(Position.CALL) { err, _ ->
                    hookCalls.incrementAndGet()
                    IOException("wrapped:${err.message}", err)
                }
                .build()

        val ex = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { pipeline.send(sampleReq) }
        assertEquals(1, hookCalls.get())
        assertEquals("wrapped:pre-send-fail", ex.message)
        assertEquals(0, transport.requestCount)
    }

    @Test
    fun `a failure hook's error is what a call its deadline ended fails with`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val mapped = IOException("mapped")
        val seen = ArrayList<IOException>()
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ -> CompletableFuture() })
                .clock(clock)
                .scheduler(scheduler)
                .executor { it.run() }
                .onFailure(Position.CALL) { error, _ -> mapped.also { seen.add(error) } }
                .build()
        val future = pipeline.sendAsync(sampleReq, RequestOptions.builder().timeout(Duration.ofSeconds(1)).build())
        clock.advance(Duration.ofSeconds(1))
        scheduler.runDue()
        val wire =
            org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(
                assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }.cause!!,
            )
        assertSame<Throwable?>(mapped, wire)
        assertIs<DeadlineExceededException>(seen.single())
    }

    @Test
    fun `FailureHook covers downstream and onResponse IOExceptions and closes held response`() {
        // Downstream failure
        val failingTransport = FakeHttpTransport().respond { _, _ -> throw IOException("wire-down") }
        val downstreamPipeline =
            HttpPipeline.builder(failingTransport)
                .onFailure(Position.CALL) { err, _ -> IOException("seen:${err.message}", err) }
                .build()
        val downEx = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { downstreamPipeline.send(sampleReq) }
        assertEquals("seen:wire-down", downEx.message)

        // onResponse failure closes the held response before invoking FailureHook
        val body = CloseCountingResponseBody.ofText("payload")
        val okTransport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()
            }
        val onRespPipeline =
            HttpPipeline.builder(okTransport)
                .onResponse(Position.CALL) { _, _ -> throw IOException("bad-response") }
                .onFailure(Position.CALL) { err, _ ->
                    assertEquals(1, body.closeCount, "held response must be closed before onFailure runs")
                    IOException("mapped:${err.message}", err)
                }
                .build()
        val respEx = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { onRespPipeline.send(sampleReq) }
        assertEquals("mapped:bad-response", respEx.message)
        assertEquals(1, body.closeCount)
    }

    @Test
    fun `multiple FailureHooks fold in order and throwing IOException replaces with previous suppressed`() {
        val failingTransport = FakeHttpTransport().respond { _, _ -> throw IOException("e0") }
        val e1 = IOException("e1-thrown")
        val trace = ArrayList<String>()
        val foldPipeline =
            HttpPipeline.builder(failingTransport)
                .onFailure(Position.CALL) { err, _ ->
                    trace.add("h1:${err.message}")
                    throw e1
                }
                .onFailure(Position.CALL) { err, _ ->
                    trace.add("h2:${err.message}")
                    IOException("h2-final:${err.message}", err)
                }
                .build()

        val folded = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { foldPipeline.send(sampleReq) }
        assertEquals(listOf("h1:e0", "h2:e1-thrown"), trace)
        assertEquals("h2-final:e1-thrown", folded.message)
        assertSame(e1, folded.cause)
        assertEquals(1, e1.suppressed.size)
        assertEquals("e0", e1.suppressed[0].message)
    }

    @Test
    fun `non-IOException thrown by a FailureHook skips remaining hooks and propagates immediately`() {
        val failingTransport = FakeHttpTransport().respond { _, _ -> throw IOException("e0") }
        val hook2Ran = AtomicInteger(0)
        val uncheckedPipeline =
            HttpPipeline.builder(failingTransport)
                .onFailure(Position.CALL) { _, _ -> throw IllegalStateException("bug-in-hook") }
                .onFailure(Position.CALL) { err, _ ->
                    hook2Ran.incrementAndGet()
                    err
                }
                .build()
        val bug = assertFailsWith<IllegalStateException> { uncheckedPipeline.send(sampleReq) }
        assertEquals("bug-in-hook", bug.message)
        assertEquals(0, hook2Ran.get())
    }
}
