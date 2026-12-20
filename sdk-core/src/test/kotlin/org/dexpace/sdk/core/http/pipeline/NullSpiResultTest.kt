/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A Java implementation can return `null` where Kotlin declares a non-null result. Each such
 * return fails the call at the engine boundary, naming its source (a transport's as an I/O error,
 * as on the async path), instead of reaching a stage that reads `null` as "no outcome": before this
 * check the Retry slot took a null response for a failure-free attempt and re-sent without limit,
 * `maxRetries(0)` included (ASYNC-1, RETRY-49). A hook's or interceptor's `null` also closes the
 * response it was handed or proceeded to, which nothing else holds (PIPE-52). A failure hook's
 * `null` keeps the failure it was given, with the `null` noted as suppressed.
 */
@Timeout(30)
class NullSpiResultTest {
    private val get = Request.builder().method(Method.GET).url(URL("https://api.example/n")).build()
    private val post = Request.builder().method(Method.POST).url(URL("https://api.example/n")).build()
    private val direct = Executor { it.run() }

    private fun ok(
        request: Request,
        body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("ok"),
    ): Response =
        Response.builder()
            .request(request)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()

    /** A transport answering every send with [ok], keeping each body it hands out in [bodies]. */
    private fun bodyKeepingTransport(bodies: MutableList<CloseCountingResponseBody>): HttpTransport =
        HttpTransport { req, _ ->
            val body = CloseCountingResponseBody.ofText("ok")
            bodies += body
            ok(req, body)
        }

    /** The `null` a Java method returns where Kotlin declares a non-null type. */
    @Suppress("UNCHECKED_CAST")
    private fun <T> javaNull(): T = null as T

    private fun noWaitRetry(maxRetries: Int): Retry =
        Retry.builder()
            .maxRetries(maxRetries)
            .fixedDelay(Duration.ZERO)
            .build()

    private fun sendBoth(
        pipeline: HttpPipeline,
        request: Request,
    ): Pair<Throwable, Throwable> {
        val sync = assertFailsWith<Throwable> { pipeline.send(request) }
        val async =
            assertFailsWith<ExecutionException> { pipeline.sendAsync(request).get(5, TimeUnit.SECONDS) }.cause!!
        return sync to async
    }

    @Test
    fun `a transport returning null fails each attempt and stops at the retry budget`() {
        val sends = AtomicInteger()
        val transport = HttpTransport { _, _ -> sends.incrementAndGet().let { javaNull<Response>() } }
        val pipeline = HttpPipeline.builder(transport).install(noWaitRetry(1)).executor(direct).build()

        val (sync, async) = sendBoth(pipeline, get)

        for (failure in listOf(sync, async)) {
            assertIs<IOException>(failure)
            assertTrue(failure.message.orEmpty().contains("null response"), failure.toString())
        }
        assertEquals(4, sends.get(), "two sends per call: the first attempt and one retry")
    }

    @Test
    fun `a transport returning null with no retries left sends once`() {
        val sends = AtomicInteger()
        val transport = HttpTransport { _, _ -> sends.incrementAndGet().let { javaNull<Response>() } }
        val pipeline = HttpPipeline.builder(transport).install(noWaitRetry(0)).build()

        assertFailsWith<IOException> { pipeline.send(get) }
        assertEquals(1, sends.get())
    }

    @Test
    fun `an empty pipeline's transport returning null fails rather than returning null`() {
        val transport = HttpTransport { _, _ -> javaNull<Response>() }
        val pipeline = HttpPipeline.builder(transport).remove(Redirect.ID).remove(Retry.ID).build()

        val failure = assertFailsWith<IOException> { pipeline.send(get) }
        assertTrue(failure.message.orEmpty().contains("null response"), failure.toString())
    }

    @Test
    fun `an ATTEMPT onResponse returning null fails the call once, named, closing the response it was given`() {
        val bodies = CopyOnWriteArrayList<CloseCountingResponseBody>()
        val pipeline =
            HttpPipeline.builder(bodyKeepingTransport(bodies))
                .onResponse(Position.ATTEMPT) { _, _ -> javaNull() }
                .executor(direct)
                .build()

        val (sync, async) = sendBoth(pipeline, get)

        for (failure in listOf(sync, async)) {
            assertIs<IllegalStateException>(failure)
            assertTrue(failure.message.orEmpty().contains("ResponseHook.onResponse returned null"), failure.toString())
        }
        // One send per call, and the response the hook was given is the engine's to close (PIPE-52).
        assertEquals(listOf(1, 1), bodies.map { it.closeCount })
    }

    @Test
    fun `a CALL onResponse returning null fails the call, named, closing the response it was given`() {
        val bodies = CopyOnWriteArrayList<CloseCountingResponseBody>()
        val pipeline =
            HttpPipeline.builder(bodyKeepingTransport(bodies))
                .onResponse(Position.CALL) { _, _ -> javaNull() }
                .executor(direct)
                .build()

        val (sync, async) = sendBoth(pipeline, get)

        for (failure in listOf(sync, async)) {
            assertIs<IllegalStateException>(failure)
            assertTrue(failure.message.orEmpty().contains("ResponseHook.onResponse returned null"), failure.toString())
        }
        assertEquals(listOf(1, 1), bodies.map { it.closeCount })
    }

    @Test
    fun `an ATTEMPT interceptor returning null fails the call once, named, closing the response it proceeded to`() {
        val bodies = CopyOnWriteArrayList<CloseCountingResponseBody>()
        val pipeline =
            HttpPipeline.builder(bodyKeepingTransport(bodies))
                // Drops the response without closing it, as a Java interceptor returning null would.
                .intercept(Position.ATTEMPT) { req, chain -> chain.proceed(req).let { javaNull() } }
                .executor(direct)
                .build()

        val (sync, async) = sendBoth(pipeline, get)

        for (failure in listOf(sync, async)) {
            assertIs<IllegalStateException>(failure)
            assertTrue(failure.message.orEmpty().contains("Interceptor.intercept returned null"), failure.toString())
        }
        assertEquals(listOf(1, 1), bodies.map { it.closeCount }, "one send per call, its response closed by the engine")
    }

    @Test
    fun `an onRequest returning null fails the call before the transport, named`() {
        val sends = AtomicInteger()
        val transport = HttpTransport { req, _ -> sends.incrementAndGet().let { ok(req) } }
        val pipeline = HttpPipeline.builder(transport).onRequest(Position.ATTEMPT) { _, _ -> javaNull() }.build()

        val failure = assertFailsWith<IllegalStateException> { pipeline.send(get) }
        assertTrue(failure.message.orEmpty().contains("RequestHook.onRequest returned null"), failure.toString())
        assertEquals(0, sends.get())
    }

    @Test
    fun `an onFailure returning null keeps the failure it was given, noting the null`() {
        val transport = HttpTransport { _, _ -> throw IOException("boom") }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(noWaitRetry(0))
                .onFailure(Position.CALL) { _, _ -> javaNull() }
                .build()

        val failure = assertFailsWith<IOException> { pipeline.send(get) }
        assertEquals("boom", failure.message)
        val noted = failure.suppressed.single()
        assertIs<IllegalStateException>(noted)
        assertEquals("FailureHook.onFailure returned null", noted.message)
    }

    @Test
    fun `an idempotency key generator returning null fails the call, named`() {
        val sends = AtomicInteger()
        val transport = HttpTransport { req, _ -> sends.incrementAndGet().let { ok(req) } }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Idempotency.builder().keyGenerator { javaNull() }.build())
                .build()

        val failure = assertFailsWith<IllegalStateException> { pipeline.send(post) }
        assertTrue(
            failure.message.orEmpty().contains("IdempotencyKeyGenerator.newKey returned null"),
            failure.toString(),
        )
        assertEquals(0, sends.get())
    }
}
