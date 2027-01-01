/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.NoopSpan
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualScheduler
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
    fun `golden text 1 - empty blocking pipeline via Sender of and after removing defaults`() {
        val emptyViaSender = Sender.of(BlockingFakeTransport()) as HttpPipeline
        val emptyViaRemove =
            HttpPipeline.builder(BlockingFakeTransport())
                .remove(Redirect.ID)
                .remove(Retry.ID)
                .build()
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
        assertEquals(expected, emptyViaSender.describe())
        assertEquals(expected, emptyViaRemove.describe())
    }

    @Test
    fun `golden text 2 - default pipeline installs Redirect and Retry`() {
        val pipeline = HttpPipeline.builder(BlockingFakeTransport()).build()
        val expectedSlots =
            "Redirect: maxHops=3, followSeeOther=false, allowSchemeDowngrade=false, " +
                "Retry: Retry(maxRetries=2, baseDelay=PT0.2S, maxDelay=PT8S, maxWait=PT1M, " +
                "idempotencyHeader=Idempotency-Key)"
        val expected =
            """
            HttpPipeline
              transport: BlockingFakeTransport (blocking)
              executor: none
              scheduler: none
              plugins:
                - dexpace.redirect (version=none, requiredPlugins=[])
                - dexpace.retry (version=none, requiredPlugins=[])
              interceptors (hold threads): none
              slots: $expectedSlots
              trusted origins: call trust root only
              secret headers: Authorization, Cookie, Proxy-Authorization
              secret query parameters: none
              side pipeline: built on first use (inherits transport, executor, scheduler, clock, trust)
            """.trimIndent() + "\n"
        assertEquals(expected, pipeline.describe())
    }

    @Test
    fun `golden text 3 - configured pipeline with plugins, constraints, interceptors, mismatch warning, and secrets`() {
        val plantedKey = "PLANTED_DESCRIBE_SECRET_9918"
        val pipeline = buildConfiguredMismatchPipeline(plantedKey)
        val expectedSlots =
            "Redirect: maxHops=3, followSeeOther=false, allowSchemeDowngrade=false, " +
                "Retry: Retry(maxRetries=2, baseDelay=PT0.2S, maxDelay=PT8S, maxWait=PT1M, " +
                "idempotencyHeader=Idempotency-Key), " +
                "Auth: authenticators=[ApiKeyAuthenticator(scheme=apiKey, header=X-Api-Key)], defaultSecurity=none"
        val expected =
            """
            HttpPipeline
              transport: BlockingFakeTransport (blocking)
              executor: configured
              scheduler: configured
              plugins:
                - dexpace.redirect (version=none, requiredPlugins=[])
                - dexpace.retry (version=none, requiredPlugins=[])
                - dexpace.idempotency (version=none, requiredPlugins=[])
                - dexpace.auth (version=none, requiredPlugins=[])
                - acme.metrics (version=2.0.0, requiredPlugins=[acme.trace])
                - acme.trace (version=1.2.0, requiredPlugins=[])
              CALL.intercept:
                - acme.metrics (entry order)
              CALL.onRequest:
                - dexpace.idempotency (entry order)
                - acme.trace (entry order)
                - acme.metrics (constraint after acme.trace)
              CALL.onResponse:
                - acme.trace (entry order)
              ATTEMPT.onRequest:
                - acme.metrics (entry order)
              interceptors (hold threads):
                - CALL: acme.metrics
              slots: $expectedSlots
              unmatched constraints:
                - ATTEMPT.onRequest: acme.metrics after acme.optional
              warnings:
                - Idempotency header 'X-Request-Id' differs from Retry idempotencyHeader 'Idempotency-Key'
              trusted origins: call trust root only
              secret headers: Authorization, Cookie, Proxy-Authorization, X-Api-Key
              secret query parameters: none
              side pipeline: built on first use (inherits transport, executor, scheduler, clock, trust)
            """.trimIndent() + "\n"
        val actual = pipeline.describe()
        assertEquals(expected, actual)
        assertFalse(actual.contains(plantedKey), "describe() must never contain a planted secret value")
    }

    @Test
    fun `executor and scheduler lines each report their own setting`() {
        val executorOnly = HttpPipeline.builder(BlockingFakeTransport()).executor(Executor { it.run() }).build()
        val schedulerOnly = HttpPipeline.builder(BlockingFakeTransport()).scheduler(ManualScheduler()).build()

        val executorLines = executorOnly.describe().lines()
        assertTrue("  executor: configured" in executorLines, executorOnly.describe())
        assertTrue("  scheduler: none" in executorLines, executorOnly.describe())
        val schedulerLines = schedulerOnly.describe().lines()
        assertTrue("  executor: none" in schedulerLines, schedulerOnly.describe())
        assertTrue("  scheduler: configured" in schedulerLines, schedulerOnly.describe())
    }

    @Test
    fun `derived pipeline after replace-in-place and remove preserves order and omits removed defaults`() {
        val v1 = simpleCallPlugin("acme.alpha", "1.0.0")
        val v2 = simpleCallPlugin("acme.alpha", "2.0.0")
        val beta = simpleCallPlugin("acme.beta", null)
        val gamma = simpleCallPlugin("acme.gamma", null)

        val original =
            HttpPipeline.builder(BlockingFakeTransport())
                .remove(Redirect.ID)
                .remove(Retry.ID)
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
                - acme.alpha (version=2.0.0, requiredPlugins=[])
                - acme.gamma (version=none, requiredPlugins=[])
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
    fun `idempotency header mismatch warning is absent when headers match case-insensitively or Retry is removed`() {
        val matchingCase =
            HttpPipeline.builder(BlockingFakeTransport())
                .install(Idempotency.builder().headerName(HttpHeaderName.of("idempotency-key")).build())
                .build()
        assertFalse(matchingCase.describe().contains("warnings:"), "case-only difference must not warn")

        val matchingCustom =
            HttpPipeline.builder(BlockingFakeTransport())
                .install(Retry.builder().idempotencyHeader(HttpHeaderName.of("X-Idem")).build())
                .install(Idempotency.builder().headerName(HttpHeaderName.of("x-idem")).build())
                .build()
        assertFalse(matchingCustom.describe().contains("warnings:"), "matching custom headers must not warn")

        val noRetry =
            HttpPipeline.builder(BlockingFakeTransport())
                .remove(Retry.ID)
                .install(Idempotency.builder().headerName(HttpHeaderName.of("X-Custom-Key")).build())
                .build()
        assertFalse(noRetry.describe().contains("warnings:"), "absent Retry must not emit mismatch warning")
    }

    @Test
    fun `transport overriding executeAsync is reported as non-blocking in describe`() {
        val nonBlocking = HttpPipeline.builder(NonBlockingFakeTransport()).build()
        assertTrue(
            nonBlocking.describe().contains("transport: NonBlockingFakeTransport (non-blocking)"),
            "Expected non-blocking transport line:\n${nonBlocking.describe()}",
        )

        val fakeNonBlocking = HttpPipeline.builder(FakeHttpTransport(nonBlocking = true)).build()
        assertTrue(
            fakeNonBlocking.describe().contains("transport: FakeHttpTransport (non-blocking)"),
            "Expected FakeHttpTransport(nonBlocking = true) to report non-blocking:\n${fakeNonBlocking.describe()}",
        )

        val fakeBlocking = HttpPipeline.builder(FakeHttpTransport()).build()
        assertTrue(
            fakeBlocking.describe().contains("transport: FakeHttpTransport (blocking)"),
            "Expected default FakeHttpTransport() to report blocking:\n${fakeBlocking.describe()}",
        )

        val blocking = HttpPipeline.builder(BlockingFakeTransport()).build()
        assertTrue(
            blocking.describe().contains("transport: BlockingFakeTransport (blocking)"),
            "Expected blocking transport line:\n${blocking.describe()}",
        )
    }

    private fun buildConfiguredMismatchPipeline(plantedKey: String): HttpPipeline {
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
                override val requiredPlugins: Set<String> = setOf("acme.trace")

                override fun install(builder: HttpPipeline.Builder) {
                    builder.intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                    builder.onRequest(Position.CALL, Order.after("acme.trace")) { req, _ -> req }
                    builder.onRequest(Position.ATTEMPT, Order.after("acme.optional")) { req, _ -> req }
                }
            }
        val apiKeyAuth =
            Auth.builder()
                .addAuthenticator(
                    ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-Api-Key"), plantedKey),
                )
                .build()
        return HttpPipeline.builder(BlockingFakeTransport())
            .executor(Executor { it.run() })
            .scheduler(ManualScheduler())
            .install(Idempotency.builder().headerName(HttpHeaderName.X_REQUEST_ID).build())
            .install(apiKeyAuth)
            .install(metricsPlugin)
            .install(tracePlugin)
            .build()
    }

    private fun simpleCallPlugin(
        pluginId: String,
        pluginVersion: String?,
    ): HttpPlugin =
        object : HttpPlugin {
            override val id: String = pluginId
            override val version: String? = pluginVersion

            override fun install(builder: HttpPipeline.Builder) {
                builder.onRequest(Position.CALL) { req, _ -> req }
            }
        }

    @Test
    fun `a lambda transport is named by the class that wrote it, with no per-run suffix`() {
        // A SAM-converted lambda compiles to a hidden class whose name ends in an address that
        // differs on each run; describe() must not print it (PIPE-50).
        val transport = HttpTransport { _, _ -> error("not called") }
        assertTrue(transport.javaClass.name.contains("\$\$Lambda"), transport.javaClass.name)

        val builder = HttpPipeline.builder(transport)
        val pipeline = builder.build()

        val line = pipeline.describe().lines().first { it.trimStart().startsWith("transport:") }
        assertEquals("  transport: DescribeTest lambda (blocking)", line)
        assertEquals("HttpPipeline(transport=DescribeTest lambda)", pipeline.toString())
        assertEquals("HttpPipeline.Builder(transport=DescribeTest lambda)", builder.toString())
    }

    @Test
    fun `Tracing slot appears before Logging in describe and uses deterministic configured marker`() {
        class LocalNamedTracer : Tracer {
            override fun startSpan(
                name: String,
                attributes: Map<String, Any>,
            ): Span = NoopSpan
        }
        val namedTracer = LocalNamedTracer()
        val anonTracer =
            object : Tracer {
                override fun startSpan(
                    name: String,
                    attributes: Map<String, Any>,
                ): Span = NoopSpan
            }

        assertEquals("Tracing.Builder(tracer=none)", Tracing.builder().toString())
        assertEquals("Tracing.Builder(tracer=configured)", Tracing.builder().tracer(namedTracer).toString())
        assertEquals("Tracing.Builder(tracer=configured)", Tracing.builder().tracer(anonTracer).toString())
        assertEquals("Tracing(tracer=configured)", Tracing.create(namedTracer).toString())
        assertEquals("Tracing(tracer=configured)", Tracing.create(anonTracer).toString())

        for (tracer in listOf(namedTracer, anonTracer)) {
            val described =
                HttpPipeline.builder(BlockingFakeTransport())
                    .install(Logging.builder().level(HttpLogLevel.HEADERS).build())
                    .install(Tracing.create(tracer))
                    .build()
                    .describe()
            val slotsLine = described.lines().first { it.trimStart().startsWith("slots:") }
            val tracingIdx = slotsLine.indexOf("Tracing: tracer=configured")
            val loggingIdx = slotsLine.indexOf("Logging: level=HEADERS")
            assertTrue(tracingIdx >= 0, "expected Tracing slot in:\n$described")
            assertTrue(loggingIdx >= 0, "expected Logging slot in:\n$described")
            assertTrue(tracingIdx < loggingIdx, "Tracing must appear before Logging in:\n$slotsLine")
            assertFalse(described.contains("\$\$Lambda"), "describe() must not leak lambda class suffix:\n$described")
        }
    }
}
