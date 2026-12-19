/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualScheduler
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DescribeTest {
    private class BlockingFakeTransport : HttpTransport {
        override fun execute(
            request: Request,
            call: Call,
        ): Response =
            Response.builder()
                .request(request)
                .status(Status.OK)
                .protocol(Protocol.HTTP_1_1)
                .build()
    }

    private class NonBlockingFakeTransport : HttpTransport {
        override fun execute(
            request: Request,
            call: Call,
        ): Response =
            Response.builder()
                .request(request)
                .status(Status.OK)
                .protocol(Protocol.HTTP_1_1)
                .build()

        override fun executeAsync(
            request: Request,
            call: Call,
        ): CompletionStage<Response> = CompletableFuture.completedFuture(execute(request, call))
    }

    @Test
    fun `golden text 1 - empty blocking pipeline`() {
        val pipeline = HttpPipeline.builder(BlockingFakeTransport()).build()
        val expected =
            """
            HttpPipeline
              transport: BlockingFakeTransport (blocking)
              executor: none
              scheduler: none
              plugins: none
              interceptors (hold threads): none
              slots: none
              trusted origins: call trust root only
              secret headers: Authorization, Cookie, Proxy-Authorization
              secret query parameters: none
              side pipeline: built on first use (inherits transport, executor, scheduler, clock, trust)
            """.trimIndent() + "\n"
        assertEquals(expected, pipeline.describe())
    }

    @Test
    fun `golden text 2 - configured pipeline with plugins, constraints, interceptors, unmatched, and slot`() {
        val tracePlugin =
            object : HttpPlugin {
                override val id: String = "acme.trace"
                override val version: String = "1.2.0"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ -> req }
                    builder.onResponse(Position.CALL) { resp, _ -> resp }
                }
            }
        val metricsPlugin =
            object : HttpPlugin {
                override val id: String = "acme.metrics"
                override val version: String = "2.0.0"
                override val requires: Set<String> = setOf("acme.trace")

                override fun install(builder: HttpPipeline.Builder) {
                    builder.intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                    builder.onRequest(Position.CALL, Order.after("acme.trace")) { req, _ -> req }
                    builder.onRequest(Position.ATTEMPT, Order.after("acme.optional")) { req, _ -> req }
                }
            }
        val fakeSlot =
            object : SlotStage {
                override val description: String = "maxHops=5"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response = call.descend(nextStage, request, chainAttributes)
            }

        val pipeline =
            HttpPipeline.builder(BlockingFakeTransport())
                .executor(Executor { it.run() })
                .scheduler(ManualScheduler())
                .install(metricsPlugin) // entry 0 (requires acme.trace, listed in entry order!)
                .install(tracePlugin) // entry 1
                .configureRedirectSlot(fakeSlot)
                .build()

        val expected =
            """
            HttpPipeline
              transport: BlockingFakeTransport (blocking)
              executor: configured
              scheduler: configured
              plugins:
                - acme.metrics (version=2.0.0, requires=[acme.trace])
                - acme.trace (version=1.2.0, requires=[])
              CALL.intercept:
                - acme.metrics (entry order)
              CALL.onRequest:
                - acme.trace (entry order)
                - acme.metrics (constraint after acme.trace)
              CALL.onResponse:
                - acme.trace (entry order)
              ATTEMPT.onRequest:
                - acme.metrics (entry order)
              interceptors (hold threads):
                - CALL: acme.metrics
              slots: Redirect: maxHops=5
              unmatched constraints:
                - ATTEMPT.onRequest: acme.metrics after acme.optional
              trusted origins: call trust root only
              secret headers: Authorization, Cookie, Proxy-Authorization
              secret query parameters: none
              side pipeline: built on first use (inherits transport, executor, scheduler, clock, trust)
            """.trimIndent() + "\n"
        assertEquals(expected, pipeline.describe())
    }

    @Test
    fun `golden text 3 - derived pipeline after replace-in-place and remove`() {
        val v1 =
            object : HttpPlugin {
                override val id: String = "acme.alpha"
                override val version: String = "1.0.0"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ -> req }
                }
            }
        val v2 =
            object : HttpPlugin {
                override val id: String = "acme.alpha"
                override val version: String = "2.0.0"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ -> req }
                }
            }
        val beta =
            object : HttpPlugin {
                override val id: String = "acme.beta"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ -> req }
                }
            }
        val gamma =
            object : HttpPlugin {
                override val id: String = "acme.gamma"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ -> req }
                }
            }

        val original =
            HttpPipeline.builder(BlockingFakeTransport())
                .install(v1)
                .install(beta)
                .install(gamma)
                .build()
        val derived =
            original.newBuilder()
                .install(v2) // replaces v1 in place at entry 0
                .remove("acme.beta")
                .build()

        val expectedDerived =
            """
            HttpPipeline
              transport: BlockingFakeTransport (blocking)
              executor: none
              scheduler: none
              plugins:
                - acme.alpha (version=2.0.0, requires=[])
                - acme.gamma (version=none, requires=[])
              CALL.onRequest:
                - acme.alpha (entry order)
                - acme.gamma (entry order)
              interceptors (hold threads): none
              slots: none
              trusted origins: call trust root only
              secret headers: Authorization, Cookie, Proxy-Authorization
              secret query parameters: none
              side pipeline: built on first use (inherits transport, executor, scheduler, clock, trust)
            """.trimIndent() + "\n"
        assertEquals(expectedDerived, derived.describe())
        assertTrue(original.describe().contains("acme.beta"))
        assertTrue(original.describe().contains("version=1.0.0"))
    }

    @Test
    fun `transport overriding executeAsync is reported as non-blocking in describe`() {
        val nonBlocking = HttpPipeline.builder(NonBlockingFakeTransport()).build()
        assertTrue(
            nonBlocking.describe().contains("transport: NonBlockingFakeTransport (non-blocking)"),
            "Expected non-blocking transport line:\n${nonBlocking.describe()}",
        )

        val fakeNonBlocking = HttpPipeline.builder(FakeHttpTransport()).build()
        assertTrue(
            fakeNonBlocking.describe().contains("transport: FakeHttpTransport (non-blocking)"),
            "Expected FakeHttpTransport to report non-blocking:\n${fakeNonBlocking.describe()}",
        )

        val blocking = HttpPipeline.builder(BlockingFakeTransport()).build()
        assertTrue(
            blocking.describe().contains("transport: BlockingFakeTransport (blocking)"),
            "Expected blocking transport line:\n${blocking.describe()}",
        )
    }
}
