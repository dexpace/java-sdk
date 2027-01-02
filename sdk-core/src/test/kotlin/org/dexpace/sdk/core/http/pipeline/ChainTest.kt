/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.AttributeKey
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.io.IOException
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ChainTest {
    private val sampleReq = Request.builder().method(Method.GET).url(URL("https://api.example/c")).build()

    @Test
    fun `re-proceed closes previous response and re-runs position hooks twice`() {
        val bodies = ArrayList<CloseCountingResponseBody>()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val body = CloseCountingResponseBody.ofText("attempt-${bodies.size + 1}")
                bodies.add(body)
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()
            }
        val reqHookRuns = AtomicInteger(0)
        val respHookRuns = AtomicInteger(0)

        val pipeline =
            HttpPipeline.builder(transport)
                .intercept(Position.CALL) { req, chain ->
                    val first = chain.proceed(req)
                    assertEquals(0, bodies[0].closeCount, "first response open until second proceed")
                    assertEquals(200, first.status.code)
                    chain.proceed(req)
                }
                .onRequest(Position.CALL) { req, _ ->
                    reqHookRuns.incrementAndGet()
                    req
                }
                .onResponse(Position.CALL) { resp, _ ->
                    respHookRuns.incrementAndGet()
                    resp
                }
                .build()

        val finalResp = pipeline.send(sampleReq)
        assertEquals(2, transport.requestCount)
        assertEquals(2, reqHookRuns.get(), "position onRequest hook must run on every proceed")
        assertEquals(2, respHookRuns.get(), "position onResponse hook must run on every proceed")
        assertEquals(1, bodies[0].closeCount, "first response must be closed once on re-proceed (PIPE-51)")
        assertEquals(0, bodies[1].closeCount, "returned response must stay open for caller (PIPE-53)")
        finalResp.close()
        assertEquals(1, bodies[1].closeCount)
    }

    @Test
    fun `short-circuit interceptor reaches no transport and Chain with attributes are downstream-only`() {
        val key = AttributeKey.of("trace.tag", String::class.java)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val shortCircuit =
            HttpPipeline.builder(transport)
                .intercept(Position.CALL) { req, _ ->
                    Response.builder().request(req).status(Status.ACCEPTED).protocol(Protocol.HTTP_1_1).build()
                }
                .build()
        shortCircuit.send(sampleReq).use { assertEquals(Status.ACCEPTED, it.status) }
        assertEquals(0, transport.requestCount)

        var seenUpstream: String? = "unset"
        var seenDownstream: String? = null
        val scoped =
            HttpPipeline.builder(transport)
                .intercept(Position.CALL) { req, chain ->
                    val child = chain.with(key, "down")
                    seenUpstream = chain.attribute(key)
                    child.proceed(req)
                }
                .intercept(Position.CALL) { req, chain ->
                    seenDownstream = chain.attribute(key)
                    chain.proceed(req)
                }
                .build()
        scoped.send(sampleReq).close()
        assertNull(seenUpstream, "Chain.with must not mutate upstream chain")
        assertEquals("down", seenDownstream)
    }

    @Test
    fun `Chain rejects use after completion and proceed from another thread, and closes response on abnormal exit`() {
        val body = CloseCountingResponseBody.ofText("leaked?")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()
            }
        var capturedChain: Chain? = null
        val key = AttributeKey.of("k", String::class.java)

        val p1 =
            HttpPipeline.builder(transport)
                .intercept(Position.CALL) { req, chain ->
                    capturedChain = chain
                    chain.proceed(req)
                }
                .build()
        p1.send(sampleReq).close()

        val stale = capturedChain!!
        assertFailsWith<IllegalStateException> { stale.proceed(sampleReq) }
        assertFailsWith<IllegalStateException> { stale.with(key, "x") }
        assertFailsWith<IllegalStateException> { stale.attribute(key) }

        // Proceed from another thread throws IllegalStateException (PIPE-60)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val p2 =
                HttpPipeline.builder(transport)
                    .intercept(Position.CALL) { req, chain ->
                        val ex =
                            worker.submit(
                                java.util.concurrent.Callable<Throwable?> {
                                    try {
                                        chain.proceed(req)
                                        null
                                    } catch (t: Throwable) {
                                        t
                                    }
                                },
                            ).get()
                        assertEquals(IllegalStateException::class.java, ex?.let { it::class.java })
                        chain.proceed(req)
                    }
                    .build()
            p2.send(sampleReq).close()
        } finally {
            worker.shutdownNow()
        }

        // Abnormal exit after proceed closes the held response (PIPE-52)
        val abnormalBody = CloseCountingResponseBody.ofText("abnormal")
        val t3 =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(abnormalBody).build()
            }
        val p3 =
            HttpPipeline.builder(t3)
                .intercept(Position.CALL) { req, chain ->
                    chain.proceed(req)
                    throw IOException("interceptor failed after proceed")
                }
                .build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { p3.send(sampleReq) }
        assertEquals(1, abnormalBody.closeCount, "abnormal exit must close held response once")
    }
}
