/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.RetryClassifiable
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished
import org.dexpace.sdk.core.http.pipeline.events.AttemptStarted
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.RetryScheduled
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.internal.RetryClassifier
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.core.testing.recordingEventSink
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Table-driven tests for the [Retry] plugin, [RetryStage], [RetryBackoff], and
 * [ResponseHeaderRetryPredicate] on both blocking (`send`) and asynchronous (`sendAsync`) drivers
 * (SD-54, SD-55, RETRY-1..50, CALL-4, CALL-6, XCUT-1, 3, 5..7, 10, BODY-5, HTTP-9).
 *
 * Covers status and exception classification, [RetryClassifiable] capability, body replayability and
 * method idempotency, `idempotencyHeader`, per-call `maxRetries`, `attemptHeader`, delay
 * precedence (override, pacing headers, `fixedDelay`, exponential backoff with jitter),
 * `maxWait` and deadline give-up, response closing and suppressed-exception trails, scheduler
 * rejection, cancellation during backoff, and stack-safe iteration.
 */
class RetryTest {
    private enum class DriverMode {
        SYNC,
        ASYNC_SCHEDULER,
    }

    private val drivers: List<DriverMode> = listOf(DriverMode.SYNC, DriverMode.ASYNC_SCHEDULER)
    private val directExecutor = java.util.concurrent.Executor { it.run() }

    @Test
    fun `a clock that throws while dating Retry-After falls back to backoff and closes the 503 once`() {
        // A throwing Clock.now() during Retry-After parsing used to escape the Retry slot, leaving
        // the 503 open (SEAM-30); the parser now reads it as no hint (RETRY-16, RETRY-22).
        val throwingNow =
            object : Clock {
                override fun now(): Instant = error("clock-now-boom")

                override fun nanoTime(): Long = System.nanoTime()

                override fun sleep(duration: Duration) {}
            }
        for (custom in listOf(false, true)) {
            val first = CloseCountingResponseBody.ofText("busy")
            val transport =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(
                            r,
                            Status.SERVICE_UNAVAILABLE,
                            mapOf("Retry-After" to "Wed, 21 Oct 2099 07:28:00 GMT"),
                            first,
                        )
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO)
            if (custom) {
                retry.retryPredicate { true }
            }
            val pipeline = HttpPipeline.builder(transport).clock(throwingNow).install(retry.build()).build()

            pipeline.send(request()).use { assertEquals(200, it.status.code, "custom=$custom") }
            assertEquals(1, first.closeCount, "custom=$custom: the 503 is closed once")
        }
    }

    // ---- Helpers ----

    private fun request(
        method: Method = Method.GET,
        path: String = "/items",
        body: RequestBody? = null,
        headers: Map<HttpHeaderName, String> = emptyMap(),
    ): Request {
        val builder = Request.builder().method(method).url(URL("https://api.example$path"))
        if (body != null) {
            builder.body(body)
        }
        for ((k, v) in headers) {
            builder.setHeader(k, v)
        }
        return builder.build()
    }

    private fun response(
        req: Request,
        status: Status,
        headers: Map<String, String> = emptyMap(),
        body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("body"),
    ): Response {
        val hb = Headers.builder()
        for ((k, v) in headers) {
            hb.set(k, v)
        }
        return Response.builder()
            .request(req)
            .status(status)
            .protocol(Protocol.HTTP_1_1)
            .headers(hb.build())
            .body(body)
            .build()
    }

    private fun replayableBody(content: String = "payload"): RequestBody =
        RequestBody.create(content.toByteArray(Charsets.UTF_8))

    private fun oneShotBody(content: String = "one-shot"): RequestBody {
        val consumed = AtomicBoolean(false)
        val bytes = content.toByteArray(Charsets.UTF_8)
        return object : RequestBody() {
            override fun mediaType() = null

            override fun isReplayable(): Boolean = false

            override fun contentLength(): Long = bytes.size.toLong()

            override fun writeTo(sink: BufferedSink) {
                check(consumed.compareAndSet(false, true)) { "One-shot request body already consumed" }
                sink.write(bytes)
            }
        }
    }

    private fun runCall(
        mode: DriverMode,
        transport: HttpTransport,
        retry: Retry = Retry.builder().build(),
        request: Request = request(),
        options: RequestOptions = RequestOptions.EMPTY,
        clock: ManualClock = ManualClock(Instant.parse("2026-12-16T00:00:00Z")),
        scheduler: ManualScheduler = ManualScheduler(clock),
        configure: HttpPipeline.Builder.() -> Unit = {},
    ): Response {
        val builder =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(retry)
        if (mode == DriverMode.ASYNC_SCHEDULER) {
            builder.executor(directExecutor).scheduler(scheduler)
        }
        builder.configure()
        val pipeline = builder.build()
        return when (mode) {
            DriverMode.SYNC -> pipeline.send(request, options)
            DriverMode.ASYNC_SCHEDULER -> {
                val future = pipeline.sendAsync(request, options)
                scheduler.runAll()
                unwrapFuture(future)
            }
        }
    }

    private fun unwrapFuture(future: CompletableFuture<Response>): Response =
        try {
            future.get(5, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    // ---- Defaults & Builder validation ----

    @Test
    fun `default Retry plugin exposes SD-54 defaults and newBuilder copies independently`() {
        val defaults = Retry.builder().build()
        assertEquals(Retry.ID, defaults.id)
        assertEquals("dexpace.retry", defaults.id)
        assertEquals(2, defaults.maxRetries)
        assertEquals(Duration.ofMillis(200), defaults.baseDelay)
        assertEquals(Duration.ofSeconds(8), defaults.maxDelay)
        assertEquals(Duration.ofSeconds(60), defaults.maxWait)
        assertNull(defaults.fixedDelay)
        assertEquals(
            listOf(HttpHeaderName.RETRY_AFTER, HttpHeaderName.RETRY_AFTER_MS, HttpHeaderName.X_MS_RETRY_AFTER_MS),
            defaults.retryAfterHeaders,
        )
        assertSame(Retry.defaultPredicate(), defaults.retryPredicate)
        assertNull(defaults.delayStrategy)
        assertEquals(HttpHeaderName.IDEMPOTENCY_KEY, defaults.idempotencyHeader)
        assertNull(defaults.attemptHeader)

        val derived =
            defaults.newBuilder()
                .maxRetries(4)
                .baseDelay(Duration.ofMillis(50))
                .maxDelay(Duration.ofSeconds(2))
                .maxWait(Duration.ofSeconds(10))
                .fixedDelay(Duration.ofMillis(100))
                .idempotencyHeader(HttpHeaderName.of("X-Idempotency-Key"))
                .attemptHeader(HttpHeaderName.of("X-Attempt"))
                .build()
        assertEquals(2, defaults.maxRetries)
        assertEquals(4, derived.maxRetries)
        assertEquals(Duration.ofMillis(100), derived.fixedDelay)
        assertEquals(HttpHeaderName.of("X-Attempt"), derived.attemptHeader)
    }

    @Test
    fun `newBuilder round trip keeps every field the original set`() {
        // Every setter takes a non-default value, so a field the copy drops falls back to its
        // default and differs (PIPE-49).
        val predicate = RetryPredicate { false }
        val delayFunction = RetryDelayStrategy { Duration.ofMillis(7) }
        val original =
            Retry.builder()
                .maxRetries(4)
                .baseDelay(Duration.ofMillis(50))
                .maxDelay(Duration.ofSeconds(2))
                .maxWait(Duration.ofSeconds(10))
                .fixedDelay(Duration.ofMillis(100))
                .retryAfterHeaders(listOf(HttpHeaderName.RETRY_AFTER_MS))
                .retryPredicate(predicate)
                .delayStrategy(delayFunction)
                .idempotencyHeader(HttpHeaderName.of("X-Idempotency-Key"))
                .attemptHeader(HttpHeaderName.of("X-Attempt"))
                .build()

        val derived = original.newBuilder().build()

        assertEquals(4, derived.maxRetries)
        assertEquals(Duration.ofMillis(50), derived.baseDelay)
        assertEquals(Duration.ofSeconds(2), derived.maxDelay)
        assertEquals(Duration.ofSeconds(10), derived.maxWait)
        assertEquals(Duration.ofMillis(100), derived.fixedDelay)
        assertEquals(listOf(HttpHeaderName.RETRY_AFTER_MS), derived.retryAfterHeaders)
        assertSame(predicate, derived.retryPredicate)
        assertSame(delayFunction, derived.delayStrategy)
        assertEquals(HttpHeaderName.of("X-Idempotency-Key"), derived.idempotencyHeader)
        assertEquals(HttpHeaderName.of("X-Attempt"), derived.attemptHeader)

        val clearedDelay = original.newBuilder().delayStrategy(null).build()
        assertNull(clearedDelay.delayStrategy, "delayStrategy(null) must clear any custom RetryDelayStrategy override")
    }

    @Test
    fun `builder rejects negative maxRetries and negative durations and accepts zero for each`() {
        assertFailsWith<IllegalArgumentException> { Retry.builder().maxRetries(-1).build() }
        assertFailsWith<IllegalArgumentException> { Retry.builder().baseDelay(Duration.ofMillis(-1)).build() }
        assertFailsWith<IllegalArgumentException> { Retry.builder().maxDelay(Duration.ofMillis(-1)).build() }
        assertFailsWith<IllegalArgumentException> { Retry.builder().maxWait(Duration.ofNanos(-1)).build() }
        assertFailsWith<IllegalArgumentException> { Retry.builder().fixedDelay(Duration.ofMillis(-1)).build() }

        val zeroed =
            Retry.builder()
                .maxRetries(0)
                .baseDelay(Duration.ZERO)
                .maxDelay(Duration.ZERO)
                .maxWait(Duration.ZERO)
                .fixedDelay(Duration.ZERO)
                .retryAfterHeaders(emptyList())
                .build()
        assertEquals(0, zeroed.maxRetries)
        assertEquals(Duration.ZERO, zeroed.baseDelay)
        assertEquals(Duration.ZERO, zeroed.maxDelay)
        assertEquals(Duration.ZERO, zeroed.maxWait)
        assertEquals(Duration.ZERO, zeroed.fixedDelay)
        assertTrue(zeroed.retryAfterHeaders.isEmpty())
    }

    // ---- Status axis ----

    @Test
    fun `default status classifier and defaultPredicate agree across all statuses 100 to 599`() {
        val req = request()
        val retryableCodes = setOf(408, 429) + (500..599).filter { it != 501 && it != 505 }.toSet()
        for (code in 100..599) {
            val expected = code in retryableCodes
            assertEquals(expected, RetryClassifier.isRetryable(code), "RetryClassifier mismatch for $code")
            val resp = response(req, Status.fromCode(code))
            val ctx = RetryContext(req, Call.NONE, resp, null, null)
            assertEquals(expected, Retry.defaultPredicate().shouldRetry(ctx), "defaultPredicate mismatch for $code")
            resp.close()
        }
    }

    @Test
    fun `status axis retries retryable codes and skips 200, 404, 501, 505 on both drivers`() {
        val cases =
            listOf(
                408 to true,
                429 to true,
                500 to true,
                501 to false,
                502 to true,
                503 to true,
                504 to true,
                505 to false,
                507 to true,
                200 to false,
                404 to false,
            )
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
        for (mode in drivers) {
            for ((code, shouldRetry) in cases) {
                val transport =
                    FakeHttpTransport()
                        .enqueueSync { r, _ -> response(r, Status.fromCode(code)) }
                        .enqueueSync { r, _ -> response(r, Status.OK) }
                val res = runCall(mode, transport, retry)
                try {
                    if (shouldRetry) {
                        assertEquals(200, res.status.code, "[$mode] expected $code to retry to 200")
                        assertEquals(2, transport.requestCount, "[$mode] expected 2 attempts for $code")
                    } else {
                        assertEquals(code, res.status.code, "[$mode] expected $code not to retry")
                        assertEquals(1, transport.requestCount, "[$mode] expected 1 attempt for $code")
                    }
                } finally {
                    res.close()
                }
            }
        }
    }

    // ---- Exception & RetryClassifiable capability axis ----

    private class CustomRetryableIo(
        override val isRetryable: Boolean,
        message: String = "custom",
        cause: Throwable? = null,
    ) : IOException(message, cause), RetryClassifiable

    private class RetryableRuntimeException : RuntimeException("retryable runtime"), RetryClassifiable {
        override val isRetryable: Boolean = true
    }

    @Test
    fun `exception axis retries IOException, timeouts, and RetryClassifiable(true) errors on both drivers`() {
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
        for (mode in drivers) {
            val retryableErrors: List<() -> Throwable> =
                listOf(
                    { IOException("plain io") },
                    { NetworkException("network") },
                    { SocketTimeoutException("read timed out") },
                    { InterruptedIOException("timeout") },
                    { CustomRetryableIo(isRetryable = true) },
                    { IOException("wrapped", CustomRetryableIo(isRetryable = true)) },
                    { IOException("wrapped timeout", TimeoutException("timed out")) },
                )
            for (factory in retryableErrors) {
                val err = factory()
                val transport =
                    FakeHttpTransport()
                        .enqueueFailure(err)
                        .enqueueSync { r, _ -> response(r, Status.OK) }
                val res = runCall(mode, transport, retry)
                res.close()
                assertEquals(200, res.status.code, "[$mode] expected ${err.javaClass.simpleName} to retry")
                assertEquals(2, transport.requestCount)
            }
        }
    }

    @Test
    fun `exception axis refuses RetryClassifiable(false) IOs, DeadlineExceededException, and RuntimeExceptions`() {
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
        for (mode in drivers) {
            // Raised in an ATTEMPT hook (inside Retry, bypassing TransportFailures.classify) so Retry
            // directly evaluates RetryClassifiable on the exception and its cause chain (XCUT-6).
            val nonRetryableIos: List<() -> IOException> =
                listOf(
                    { CustomRetryableIo(isRetryable = false) },
                    { IOException("wrapped false", CustomRetryableIo(isRetryable = false)) },
                    { DeadlineExceededException("deadline") },
                )
            for (factory in nonRetryableIos) {
                val err = factory()
                assertFalse(
                    Retry.defaultPredicate().shouldRetry(RetryContext(request(), Call.NONE, null, err, null)),
                    "defaultPredicate must return false for ${err.javaClass.simpleName}",
                )
                val hookCalls = AtomicInteger(0)
                val transport = FakeHttpTransport().enqueueSync { r, _ -> response(r, Status.OK) }
                val thrown =
                    org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> {
                        runCall(mode, transport, retry) {
                            onRequest(Position.ATTEMPT) { _, _ ->
                                hookCalls.incrementAndGet()
                                throw err
                            }
                        }
                    }
                assertSame(err, thrown, "[$mode] non-retryable IO must propagate unchanged")
                assertEquals(1, hookCalls.get(), "[$mode] non-retryable IO must not retry")
                assertEquals(0, transport.requestCount)
            }

            val retryableRt = RetryableRuntimeException()
            val rtTransport = FakeHttpTransport().enqueueFailure(retryableRt)
            assertSame(retryableRt, assertFailsWith<RetryableRuntimeException> { runCall(mode, rtTransport, retry) })
            assertEquals(1, rtTransport.requestCount)

            val httpEx = HttpException.from(response(request(), Status.SERVICE_UNAVAILABLE))
            val httpExTransport = FakeHttpTransport().enqueueFailure(httpEx)
            assertSame(httpEx, assertFailsWith<RuntimeException> { runCall(mode, httpExTransport, retry) })
            assertEquals(1, httpExTransport.requestCount)
        }
    }

    @Test
    fun `Error propagates unchanged with no retry and no suppressed trail`() {
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()
        val io1 = IOException("attempt 1")
        val fatal = AssertionError("boom")
        val transport =
            FakeHttpTransport()
                .enqueueFailure(io1)
                .enqueueFailure(fatal)
        val thrown = assertFailsWith<AssertionError> { runCall(DriverMode.SYNC, transport, retry) }
        assertSame(fatal, thrown)
        assertEquals(0, thrown.suppressed.size, "Error must carry no suppressed trail (RETRY-25)")
        assertEquals(2, transport.requestCount)
    }

    @Test
    fun `cyclic cause chain terminates cleanly in defaultPredicate`() {
        val e1 = IOException("e1")
        val e2 = IOException("e2", e1)
        val nonRetryable = CustomRetryableIo(false, "root", e2)
        // Self-cycle via reflection / initCause on a plain IOException without RetryClassifiable
        val a = RuntimeException("a")
        val b = RuntimeException("b", a)
        a.initCause(b)
        assertFalse(DefaultRetryPredicate.classifyRetryableError(a))
        assertFalse(DefaultRetryPredicate.classifyRetryableError(nonRetryable))
        // Chain of depth > 2 with RetryClassifiable(false) at depth 3
        val deep = IOException("l1", IOException("l2", CustomRetryableIo(false, "l3")))
        assertFalse(DefaultRetryPredicate.classifyRetryableError(deep))
    }

    // ---- Interrupt flag before retryability (mutation plant!) ----

    @Test
    fun `interrupted thread prevents retry regardless of RetryClassifiable or IOException type`() {
        val req = request()
        val retryableErrors =
            listOf(
                SocketTimeoutException("read timeout"),
                InterruptedIOException("timeout"),
                NetworkException("network"),
                IOException("plain io"),
                CustomRetryableIo(true),
            )
        // Direct defaultPredicate check so a mutation swapping Rule 2 and Rule 4 is always killed
        for (err in retryableErrors) {
            val ctx = RetryContext(req, Call.NONE, null, err, null)
            assertTrue(
                Retry.defaultPredicate().shouldRetry(ctx),
                "uninterrupted ${err.javaClass.simpleName} should retry",
            )
            Thread.currentThread().interrupt()
            try {
                assertFalse(
                    Retry.defaultPredicate().shouldRetry(ctx),
                    "interrupted thread must return false for ${err.javaClass.simpleName}",
                )
            } finally {
                Thread.interrupted()
            }
        }

        // End-to-end sync check: transport throws SocketTimeoutException while thread is interrupted
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()
        val transport =
            object : HttpTransport {
                val calls = AtomicInteger(0)

                override fun execute(
                    request: Request,
                    call: Call,
                ): Response {
                    calls.incrementAndGet()
                    Thread.currentThread().interrupt()
                    throw SocketTimeoutException("read timed out during interrupt")
                }
            }
        val pipeline = HttpPipeline.builder(transport).install(retry).build()
        try {
            org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException> { pipeline.send(req) }
            assertEquals(1, transport.calls.get(), "Interrupted failure must not be retried")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `interrupt during blocking backoff restores flag and attaches prior attempt exception as suppressed`() {
        val io1 = NetworkException("attempt 1 failed")
        val interruptClock =
            object : Clock {
                override fun now(): Instant = Instant.EPOCH

                override fun nanoTime(): Long = 0L

                override fun sleep(duration: Duration) {
                    throw InterruptedException("interrupted during backoff")
                }
            }
        val transport =
            FakeHttpTransport()
                .enqueueFailure(io1)
                .enqueueSync { r, _ -> response(r, Status.OK) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(interruptClock)
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ofSeconds(1)).build())
                .build()
        try {
            val thrown =
                org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException> {
                    pipeline.send(
                        request(),
                    )
                }
            assertTrue(Thread.currentThread().isInterrupted, "Interrupt flag must be restored")
            assertEquals(1, transport.requestCount)
            assertTrue(thrown.suppressed.any { it === io1 }, "Prior failure must be attached as suppressed")
        } finally {
            Thread.interrupted()
        }
    }

    // ---- Retry-safety: method arm / replayable arm / header arm (3 mutation plants!) ----

    private class SafetyCase(
        val label: String,
        val req: Request,
        val expectedRetries: Boolean,
        val plugin: Retry,
    )

    private fun buildSafetyCases(): List<SafetyCase> {
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
        val customKey = HttpHeaderName.of("X-Custom-Idempotency")
        val customRetry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).idempotencyHeader(customKey).build()
        return listOf(
            SafetyCase("body-less GET", request(Method.GET), true, retry),
            SafetyCase("body-less HEAD", request(Method.HEAD), true, retry),
            SafetyCase("body-less OPTIONS", request(Method.OPTIONS), true, retry),
            SafetyCase("body-less PUT", request(Method.PUT), true, retry),
            SafetyCase("body-less DELETE", request(Method.DELETE), true, retry),
            SafetyCase("body-less POST", request(Method.POST), false, retry),
            SafetyCase("body-less PATCH", request(Method.PATCH), false, retry),
            SafetyCase("body-less TRACE", request(Method.TRACE), false, retry),
            SafetyCase(
                "body-less POST with Idempotency-Key",
                request(Method.POST, headers = mapOf(HttpHeaderName.IDEMPOTENCY_KEY to "k-1")),
                true,
                retry,
            ),
            SafetyCase(
                "body-less PATCH with Idempotency-Key",
                request(Method.PATCH, headers = mapOf(HttpHeaderName.IDEMPOTENCY_KEY to "k-2")),
                true,
                retry,
            ),
            SafetyCase(
                "body-less POST with custom idempotencyHeader",
                request(Method.POST, headers = mapOf(customKey to "k-3")),
                true,
                customRetry,
            ),
            SafetyCase(
                "body-less POST with default key when custom header configured",
                request(Method.POST, headers = mapOf(HttpHeaderName.IDEMPOTENCY_KEY to "k-4")),
                false,
                customRetry,
            ),
            SafetyCase("POST with replayable body", request(Method.POST, body = replayableBody()), true, retry),
            SafetyCase("PUT with replayable body", request(Method.PUT, body = replayableBody()), true, retry),
            SafetyCase("PUT with one-shot body", request(Method.PUT, body = oneShotBody()), false, retry),
            SafetyCase("POST with one-shot body", request(Method.POST, body = oneShotBody()), false, retry),
            SafetyCase(
                "POST with one-shot body AND Idempotency-Key",
                request(
                    Method.POST,
                    body = oneShotBody(),
                    headers = mapOf(HttpHeaderName.IDEMPOTENCY_KEY to "k-5"),
                ),
                false,
                retry,
            ),
        )
    }

    @Test
    fun `retry-safety enforces method, replayable body, and idempotency header arms across responses and errors`() {
        val cases = buildSafetyCases()
        for (mode in drivers) {
            for (c in cases) {
                val respTransport =
                    FakeHttpTransport()
                        .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                        .enqueueSync { r, _ -> response(r, Status.OK) }
                val res = runCall(mode, respTransport, c.plugin, c.req)
                res.close()
                if (c.expectedRetries) {
                    assertEquals(200, res.status.code, "[$mode] ${c.label} should retry on 503")
                    assertEquals(2, respTransport.requestCount, "[$mode] ${c.label} attempt count on 503")
                } else {
                    assertEquals(503, res.status.code, "[$mode] ${c.label} must not retry on 503")
                    assertEquals(1, respTransport.requestCount, "[$mode] ${c.label} must run 1 attempt on 503")
                }

                val freshReq =
                    if (c.req.body != null && !c.req.body.isReplayable()) {
                        c.req.newBuilder().body(oneShotBody()).build()
                    } else {
                        c.req
                    }
                val ioTransport =
                    FakeHttpTransport()
                        .enqueueFailure(NetworkException("boom"))
                        .enqueueSync { r, _ -> response(r, Status.OK) }
                if (c.expectedRetries) {
                    val ok = runCall(mode, ioTransport, c.plugin, freshReq)
                    ok.close()
                    assertEquals(200, ok.status.code, "[$mode] ${c.label} should retry on IOException")
                    assertEquals(2, ioTransport.requestCount)
                } else {
                    org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException>(
                        "[$mode] ${c.label} must not retry on IOException",
                    ) {
                        runCall(mode, ioTransport, c.plugin, freshReq)
                    }
                    assertEquals(1, ioTransport.requestCount)
                }
            }
        }
    }

    // ---- Budgets, per-call maxRetries, sequential reuse, and 503->503->200 ----

    @Test
    fun `maxRetries budget boundaries and per-call overrides work on both drivers`() {
        for (mode in drivers) {
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()

            val t1 =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, t1, retry).use { assertEquals(200, it.status.code) }
            assertEquals(2, t1.requestCount)

            val t2 =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, t2, retry).use { assertEquals(200, it.status.code) }
            assertEquals(3, t2.requestCount)

            val lastBody = CloseCountingResponseBody.ofText("final-503")
            val t3 =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE, body = lastBody) }
            val exhausted = runCall(mode, t3, retry)
            assertEquals(503, exhausted.status.code)
            assertEquals(0, lastBody.closeCount, "Returned exhausted response must be left OPEN")
            exhausted.close()
            assertEquals(3, t3.requestCount)

            val tZero =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val opts0 = RequestOptions.builder().maxRetries(0).build()
            runCall(mode, tZero, retry, options = opts0).use { assertEquals(503, it.status.code) }
            assertEquals(1, tZero.requestCount)

            val tFour = FakeHttpTransport()
            repeat(4) { tFour.enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) } }
            tFour.enqueueSync { r, _ -> response(r, Status.OK) }
            val opts4 = RequestOptions.builder().maxRetries(4).build()
            runCall(mode, tFour, retry, options = opts4).use { assertEquals(200, it.status.code) }
            assertEquals(5, tFour.requestCount)
        }
    }

    @Test
    fun `reused pipeline gives each sequential call the full retry budget`() {
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()
        for (mode in drivers) {
            val clock = ManualClock(Instant.parse("2026-12-16T00:00:00Z"))
            val scheduler = ManualScheduler(clock)
            val sharedTransport = FakeHttpTransport()
            repeat(2) {
                sharedTransport.enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                sharedTransport.enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                sharedTransport.enqueueSync { r, _ -> response(r, Status.OK) }
            }
            val pipelineBuilder = HttpPipeline.builder(sharedTransport).clock(clock).install(retry)
            if (mode == DriverMode.ASYNC_SCHEDULER) {
                pipelineBuilder.executor(directExecutor).scheduler(scheduler)
            }
            val sharedPipeline = pipelineBuilder.build()
            repeat(2) {
                val res =
                    if (mode == DriverMode.SYNC) {
                        sharedPipeline.send(request())
                    } else {
                        val f = sharedPipeline.sendAsync(request())
                        scheduler.runAll()
                        unwrapFuture(f)
                    }
                res.close()
                assertEquals(200, res.status.code)
            }
            assertEquals(6, sharedTransport.requestCount)
        }
    }

    // ---- Delay precedence, backoff, jitter ----

    @Test
    fun `delay precedence gives custom RetryDelayStrategy then pacing header priority over fixedDelay`() {
        val start = Instant.parse("2026-12-16T00:00:00Z")
        for (mode in drivers) {
            val clock1 = ManualClock(start)
            val sched1 = ManualScheduler(clock1)
            val retry1 = Retry.builder().maxRetries(1).fixedDelay(Duration.ofSeconds(1)).build()
            val t1 =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.TOO_MANY_REQUESTS, headers = mapOf("Retry-After" to "5"))
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, t1, retry1, clock = clock1, scheduler = sched1).close()
            assertEquals(Duration.ofSeconds(5), Duration.between(start, clock1.now()))

            val clock2 = ManualClock(start)
            val sched2 = ManualScheduler(clock2)
            val seenHint = AtomicReference<Duration?>()
            val retry2 =
                Retry.builder()
                    .maxRetries(1)
                    .fixedDelay(Duration.ofSeconds(1))
                    .delayStrategy { ctx ->
                        seenHint.set(ctx.retryAfter)
                        Duration.ofMillis(750)
                    }
                    .build()
            val t2 =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.TOO_MANY_REQUESTS, headers = mapOf("Retry-After" to "5"))
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, t2, retry2, clock = clock2, scheduler = sched2).close()
            assertEquals(Duration.ofSeconds(5), seenHint.get())
            assertEquals(Duration.ofMillis(750), Duration.between(start, clock2.now()))
        }
    }

    @Test
    fun `null RetryDelayStrategy falls through to pacing header and exception path uses fixedDelay`() {
        val start = Instant.parse("2026-12-16T00:00:00Z")
        for (mode in drivers) {
            val clock3 = ManualClock(start)
            val sched3 = ManualScheduler(clock3)
            val retry3 = Retry.builder().maxRetries(1).fixedDelay(Duration.ofSeconds(1)).delayStrategy { null }.build()
            val t3 =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("retry-after-ms" to "3200"))
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, t3, retry3, clock = clock3, scheduler = sched3).close()
            assertEquals(Duration.ofMillis(3200), Duration.between(start, clock3.now()))

            val clock4 = ManualClock(start)
            val sched4 = ManualScheduler(clock4)
            val retry4 = Retry.builder().maxRetries(1).fixedDelay(Duration.ofMillis(400)).build()
            val t4 =
                FakeHttpTransport()
                    .enqueueFailure(NetworkException("conn reset"))
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, t4, retry4, clock = clock4, scheduler = sched4).close()
            assertEquals(Duration.ofMillis(400), Duration.between(start, clock4.now()))
        }
    }

    @Test
    fun `exponential backoff caps at maxDelay, saturates past shift limit, and jitters within 20 percent`() {
        assertFailsWith<IllegalArgumentException> {
            RetryBackoff.computeDelay(0, Duration.ofMillis(200), Duration.ofSeconds(8))
        }
        assertFailsWith<IllegalArgumentException> {
            RetryBackoff.computeDelay(-1, Duration.ofMillis(200), Duration.ofSeconds(8))
        }

        // Unjittered progression: 200ms, 400ms, 800ms, 1600ms, 3200ms, 6400ms, 8000ms (cap)
        val base = Duration.ofMillis(200)
        val cap = Duration.ofSeconds(8)
        val expectedMs = listOf(200L, 400L, 800L, 1600L, 3200L, 6400L, 8000L, 8000L)
        for (i in expectedMs.indices) {
            assertEquals(
                Duration.ofMillis(expectedMs[i]),
                RetryBackoff.computeDelay(i + 1, base, cap, jitter = 0.0),
                "attempt ${i + 1}",
            )
        }

        // Past shift limit (attempt 1000) saturates cleanly to maxDelay without overflow
        assertEquals(cap, RetryBackoff.computeDelay(1000, base, cap, jitter = 0.0))

        // Jitter bounds over 1,000 draws: every draw in [0.9 * base, 1.1 * base] (j = 0.2)
        val baseNanos = Duration.ofSeconds(1).toNanos()
        val low = (baseNanos * 0.9).toLong()
        val high = (baseNanos * 1.1).toLong()
        val distinct = HashSet<Long>()
        repeat(1_000) {
            val draw = RetryBackoff.computeDelay(1, Duration.ofSeconds(1), cap).toNanos()
            assertTrue(draw in low..high, "jitter draw $draw outside [$low, $high]")
            distinct.add(draw)
        }
        assertTrue(distinct.size > 10, "expected jitter variation across 1,000 draws")
    }

    @Test
    fun `exponential backoff doubles the wait before each successive retry`() {
        // RETRY-9: baseDelay x 2^(attempt-1), each draw within the 20 percent jitter band (RETRY-10).
        for (mode in drivers) {
            val scheduled = CopyOnWriteArrayList<RetryScheduled>()
            val transport =
                FakeHttpTransport(nonBlocking = mode == DriverMode.ASYNC_SCHEDULER)
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val retry =
                Retry.builder()
                    .maxRetries(3)
                    .baseDelay(Duration.ofSeconds(1))
                    .maxDelay(Duration.ofSeconds(60))
                    .build()
            runCall(mode, transport, retry) { addEventSink(retryScheduledSink(scheduled)) }.use {
                assertEquals(200, it.status.code, "[$mode]")
            }
            assertEquals(3, scheduled.size, "[$mode]")
            for ((index, event) in scheduled.withIndex()) {
                val unjitteredMs = 1_000L shl index
                val delayMs = event.delay.toMillis()
                assertTrue(
                    delayMs in (unjitteredMs * 9 / 10)..(unjitteredMs * 11 / 10),
                    "[$mode] wait before attempt ${event.nextAttempt} was ${delayMs}ms, expected ~${unjitteredMs}ms",
                )
                assertFalse(event.isServerDirected, "[$mode]")
            }
        }
    }

    @Test
    fun `a custom RetryDelayStrategy over a Retry-After hint reports that no pacing hint set the wait`() {
        // RETRY-39: the delay function's non-null result wins over the hint; RETRY-48: the event
        // says whether a pacing hint set the wait. A null result falls through to the hint.
        for (mode in drivers) {
            for (custom in listOf<Duration?>(Duration.ofMillis(750), null)) {
                val scheduled = CopyOnWriteArrayList<RetryScheduled>()
                val transport =
                    FakeHttpTransport(nonBlocking = mode == DriverMode.ASYNC_SCHEDULER)
                        .enqueueSync { r, _ ->
                            response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("Retry-After" to "5"))
                        }
                        .enqueueSync { r, _ -> response(r, Status.OK) }
                val retry = Retry.builder().maxRetries(1).delayStrategy { custom }.build()
                runCall(mode, transport, retry) { addEventSink(retryScheduledSink(scheduled)) }.close()
                val event = scheduled.single()
                assertEquals(custom ?: Duration.ofSeconds(5), event.delay, "[$mode] custom=$custom")
                assertEquals(custom == null, event.isServerDirected, "[$mode] custom=$custom")
            }
        }
    }

    // ---- maxWait give-up (mutation plant!) ----

    @Test
    fun `maxWait gives up without waiting when chosen delay exceeds maxWait and waits when equal`() {
        for (mode in drivers) {
            val start = Instant.parse("2026-12-16T00:00:00Z")
            val clock = ManualClock(start)
            val scheduler = ManualScheduler(clock)
            val events = CopyOnWriteArrayList<RetryScheduled>()
            val body = CloseCountingResponseBody.ofText("retry-after-61")
            val transport =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(
                            r,
                            Status.SERVICE_UNAVAILABLE,
                            headers = mapOf("Retry-After" to "61"),
                            body = body,
                        )
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }

            val res =
                runCall(
                    mode = mode,
                    transport = transport,
                    // default maxWait = 60s
                    retry = Retry.builder().maxRetries(2).build(),
                    clock = clock,
                    scheduler = scheduler,
                ) {
                    addEventSink(retryScheduledSink(events))
                }
            assertEquals(503, res.status.code, "[$mode] Retry-After: 61 must give up under 60s maxWait")
            assertEquals(1, transport.requestCount)
            assertEquals(0, body.closeCount, "[$mode] Given-up response must stay OPEN")
            assertEquals(start, clock.now(), "[$mode] Must not sleep/advance clock when giving up")
            assertTrue(scheduler.recordedDelays.isEmpty(), "[$mode] Must not schedule task when giving up")
            assertTrue(events.isEmpty(), "[$mode] Must not emit RetryScheduled when giving up")
            res.close()
        }
    }

    @Test
    fun `maxWait gives up on oversized retry-after-ms and waits when delay equals maxWait`() {
        val start = Instant.parse("2026-12-16T00:00:00Z")
        for (mode in drivers) {
            val clockHuge = ManualClock(start)
            val schedHuge = ManualScheduler(clockHuge)
            val tHuge =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("retry-after-ms" to "9223372036855"))
                    }
            runCall(mode, tHuge, Retry.builder().maxRetries(2).build(), clock = clockHuge, scheduler = schedHuge).use {
                assertEquals(503, it.status.code)
            }
            assertEquals(1, tHuge.requestCount)

            val clockEq = ManualClock(start)
            val schedEq = ManualScheduler(clockEq)
            val tEq =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("Retry-After" to "60"))
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, tEq, Retry.builder().maxRetries(1).build(), clock = clockEq, scheduler = schedEq).use {
                assertEquals(200, it.status.code)
            }
            assertEquals(2, tEq.requestCount)
            assertEquals(Duration.ofSeconds(60), Duration.between(start, clockEq.now()))
        }
    }

    @Test
    fun `maxWait ZERO gives up on positive delay and re-sends on zero delay`() {
        for (mode in drivers) {
            val tZeroWaitGiveUp =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
            runCall(
                mode,
                tZeroWaitGiveUp,
                Retry.builder().maxRetries(1).maxWait(Duration.ZERO).fixedDelay(Duration.ofMillis(1)).build(),
            ).use { assertEquals(503, it.status.code) }
            assertEquals(1, tZeroWaitGiveUp.requestCount)

            val tZeroWaitImmediate =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(
                mode,
                tZeroWaitImmediate,
                Retry.builder().maxRetries(1).maxWait(Duration.ZERO).fixedDelay(Duration.ZERO).build(),
            ).use { assertEquals(200, it.status.code) }
            assertEquals(2, tZeroWaitImmediate.requestCount)
        }
    }

    // ---- Deadlines: call deadline vs attemptTimeout (SD-21 mutation plant!) ----

    @Test
    fun `Retry judges waits by call deadline and not attemptTimeout, and gives up when delay reaches call deadline`() {
        for (mode in drivers) {
            val start = Instant.parse("2026-12-16T00:00:00Z")

            // SD-21 deciding input: timeout 60s, attemptTimeout 2s, 503 with Retry-After: 5 at t=0.5s
            // Attempt deadline is NOT in force during backoff, so Retry waits 5s and re-sends!
            val clock1 = ManualClock(start)
            val sched1 = ManualScheduler(clock1)
            val t1 =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        clock1.advance(Duration.ofMillis(500))
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("Retry-After" to "5"))
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val opts1 =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(60))
                    .attemptTimeout(Duration.ofSeconds(2))
                    .build()
            runCall(
                mode,
                t1,
                Retry.builder().maxRetries(1).build(),
                options = opts1,
                clock = clock1,
                scheduler = sched1,
            ).use { assertEquals(200, it.status.code, "[$mode] Retry must wait 5s past 2s attemptTimeout") }
            assertEquals(2, t1.requestCount)
            assertEquals(Duration.ofMillis(5500), Duration.between(start, clock1.now()))

            // Delay equal to remaining call time -> gives up without waiting, response left OPEN
            val clock2 = ManualClock(start)
            val sched2 = ManualScheduler(clock2)
            val body2 = CloseCountingResponseBody.ofText("equal-deadline")
            val t2 =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("Retry-After" to "5"), body = body2)
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val opts2 = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
            val res2 =
                runCall(
                    mode,
                    t2,
                    Retry.builder().maxRetries(1).build(),
                    options = opts2,
                    clock = clock2,
                    scheduler = sched2,
                )
            assertEquals(503, res2.status.code, "[$mode] Delay == remaining must give up without waiting")
            assertEquals(1, t2.requestCount)
            assertEquals(0, body2.closeCount)
            assertEquals(start, clock2.now())
            res2.close()
        }
    }

    @Test
    fun `attemptTimeout failure retries when call time remains while call deadline failure is terminal`() {
        for (mode in drivers) {
            val start = Instant.parse("2026-12-16T00:00:00Z")

            val clock3 = ManualClock(start)
            val sched3 = ManualScheduler(clock3)
            val t3 =
                FakeHttpTransport()
                    .enqueueSync { _, call ->
                        clock3.advance(Duration.ofSeconds(3))
                        call.checkFlagsAndDeadlines()
                        error("unreachable")
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val opts3 =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(60))
                    .attemptTimeout(Duration.ofSeconds(2))
                    .build()
            runCall(
                mode,
                t3,
                Retry.builder().maxRetries(1).fixedDelay(Duration.ofSeconds(1)).build(),
                options = opts3,
                clock = clock3,
                scheduler = sched3,
            ).use { assertEquals(200, it.status.code) }
            assertEquals(2, t3.requestCount)

            val clock4 = ManualClock(start)
            val sched4 = ManualScheduler(clock4)
            val t4 =
                FakeHttpTransport()
                    .enqueueSync { _, call ->
                        clock4.advance(Duration.ofSeconds(10))
                        call.checkFlagsAndDeadlines()
                        error("unreachable")
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val opts4 = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
                runCall(
                    mode,
                    t4,
                    Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build(),
                    options = opts4,
                    clock = clock4,
                    scheduler = sched4,
                )
            }
            assertEquals(1, t4.requestCount)
        }
    }

    // ---- Close before backoff & close-throws resilience (mutation plant!) ----

    @Test
    fun `retryable response is closed before backoff wait on both sync and async drivers`() {
        // Async: inspect closeCount when ManualScheduler has the pending backoff task BEFORE running it
        val start = Instant.parse("2026-12-16T00:00:00Z")
        val clock = ManualClock(start)
        val scheduler = ManualScheduler(clock)
        val body503 = CloseCountingResponseBody.ofText("503-async")
        val transport =
            FakeHttpTransport()
                .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE, body = body503) }
                .enqueueSync { r, _ -> response(r, Status.OK) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .executor(directExecutor)
                .scheduler(scheduler)
                .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ofSeconds(2)).build())
                .build()

        val future = pipeline.sendAsync(request())
        assertFalse(future.isDone, "Future must be pending while backoff is scheduled")
        assertEquals(1, scheduler.pendingCount, "Backoff task must be scheduled")
        assertEquals(1, transport.requestCount, "Only attempt 1 should have run before scheduler fires")
        assertEquals(1, body503.closeCount, "503 response body must be closed BEFORE backoff wait")

        scheduler.runNext()
        unwrapFuture(future).use { assertEquals(200, it.status.code) }
        assertEquals(2, transport.requestCount)
        assertEquals(1, body503.closeCount)

        // Sync: verify closeCount inside Clock.sleep
        val syncBody = CloseCountingResponseBody.ofText("503-sync")
        val closeCountDuringSleep = AtomicInteger(-1)
        val probingClock =
            object : Clock {
                override fun now(): Instant = start

                override fun nanoTime(): Long = 0L

                override fun sleep(duration: Duration) {
                    closeCountDuringSleep.set(syncBody.closeCount)
                }
            }
        val syncTransport =
            FakeHttpTransport()
                .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE, body = syncBody) }
                .enqueueSync { r, _ -> response(r, Status.OK) }
        val syncPipeline =
            HttpPipeline.builder(syncTransport)
                .clock(probingClock)
                .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ofSeconds(1)).build())
                .build()
        syncPipeline.send(request()).close()
        assertEquals(1, closeCountDuringSleep.get(), "Sync 503 body must be closed before Clock.sleep")
    }

    @Test
    fun `retryable response whose close throws does not strand the retry on either driver`() {
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ofMillis(10)).build()
        for (mode in drivers) {
            val failingCloseBody =
                object : org.dexpace.sdk.core.http.response.ResponseBody() {
                    override fun mediaType() = null

                    override fun contentLength(): Long = 0L

                    override fun source() = throw UnsupportedOperationException()

                    override fun close() {
                        throw IOException("close failed")
                    }
                }
            val transport =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        Response.builder()
                            .request(r)
                            .status(Status.SERVICE_UNAVAILABLE)
                            .protocol(Protocol.HTTP_1_1)
                            .body(failingCloseBody)
                            .build()
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, transport, retry).use { assertEquals(200, it.status.code) }
            assertEquals(2, transport.requestCount)
        }
    }

    // ---- Suppressed trail & skip-self (#222, #284) ----

    @Test
    fun `suppressed trail records prior failures in order, skips reused self, and discards on success`() {
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()
        for (mode in drivers) {
            // Distinct failures across 3 attempts
            val e1 = NetworkException("e1")
            val e2 = NetworkException("e2")
            val e3 = NetworkException("e3")
            val t1 = FakeHttpTransport().enqueueFailure(e1).enqueueFailure(e2).enqueueFailure(e3)
            val thrown = org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> { runCall(mode, t1, retry) }
            assertSame(e3, thrown)
            assertEquals(listOf<Throwable>(e1, e2), thrown.suppressed.toList())

            // Same exception instance reused on every attempt: no IllegalArgumentException self-suppression
            val shared = NetworkException("shared-instance")
            val t2 = FakeHttpTransport().enqueueFailure(shared).enqueueFailure(shared).enqueueFailure(shared)
            val thrownShared =
                org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> {
                    runCall(
                        mode,
                        t2,
                        retry,
                    )
                }
            assertSame(shared, thrownShared)
            assertEquals(0, thrownShared.suppressed.size)

            // Eventual success discards trail
            val t3 =
                FakeHttpTransport()
                    .enqueueFailure(NetworkException("transient"))
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, t3, retry).use { assertEquals(200, it.status.code) }
        }
    }

    // ---- Throwing retryPredicate and RetryDelayStrategy (SD-23, RETRY-40, #284) ----

    @Test
    fun `throwing retryPredicate or RetryDelayStrategy on response path closes response and propagates unchanged`() {
        for (mode in drivers) {
            val body1 = CloseCountingResponseBody.ofText("503")
            val boom1 = IllegalStateException("predicate boom")
            val t1 = FakeHttpTransport().enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE, body = body1) }
            val r1 = Retry.builder().maxRetries(2).retryPredicate { throw boom1 }.build()
            val thrown1 = assertFailsWith<IllegalStateException> { runCall(mode, t1, r1) }
            assertSame(boom1, thrown1)
            assertEquals(1, body1.closeCount, "[$mode] Throwing shouldRetry must close response")

            val body2 = CloseCountingResponseBody.ofText("503")
            val boom2 = IllegalArgumentException("delay boom")
            val t2 = FakeHttpTransport().enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE, body = body2) }
            val r2 = Retry.builder().maxRetries(2).delayStrategy { throw boom2 }.build()
            val thrown2 = assertFailsWith<IllegalArgumentException> { runCall(mode, t2, r2) }
            assertSame(boom2, thrown2)
            assertEquals(1, body2.closeCount, "[$mode] Throwing RetryDelayStrategy must close response")
        }
    }

    @Test
    fun `throwing retryPredicate or RetryDelayStrategy on exception path propagates unchanged with suppressed trail`() {
        for (mode in drivers) {
            val io1 = NetworkException("io1")
            val io2 = NetworkException("io2")
            val boom3 = IllegalStateException("predicate boom on attempt 2")
            val t3 = FakeHttpTransport().enqueueFailure(io1).enqueueFailure(io2)
            val r3 =
                Retry.builder()
                    .maxRetries(2)
                    .fixedDelay(Duration.ZERO)
                    .retryPredicate { ctx ->
                        if (ctx.call.attempt == 2) {
                            throw boom3
                        }
                        true
                    }
                    .build()
            val thrown3 = assertFailsWith<IllegalStateException> { runCall(mode, t3, r3) }
            assertSame(boom3, thrown3)
            assertEquals(listOf<Throwable>(io1, io2), thrown3.suppressed.toList())

            val io4 = NetworkException("io4")
            val boom4 = IllegalStateException("delay boom on io")
            val t4 = FakeHttpTransport().enqueueFailure(io4)
            val r4 = Retry.builder().maxRetries(2).delayStrategy { throw boom4 }.build()
            val thrown4 = assertFailsWith<IllegalStateException> { runCall(mode, t4, r4) }
            assertSame(boom4, thrown4)
            assertEquals(listOf<Throwable>(io4), thrown4.suppressed.toList())
        }
    }

    // ---- ResponseHeaderRetryPredicate ----

    @Test
    fun `ResponseHeaderRetryPredicate handles truthy, falsy, unrecognized, and exception paths`() {
        for (mode in drivers) {
            val predicate = ResponseHeaderRetryPredicate()
            val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).retryPredicate(predicate).build()

            for (token in listOf("true", "TRUE", " 1 ", "yes", "RETRY")) {
                val t =
                    FakeHttpTransport()
                        .enqueueSync { r, _ ->
                            response(r, Status.CONFLICT, headers = mapOf("X-Should-Retry" to token))
                        }
                        .enqueueSync { r, _ -> response(r, Status.OK) }
                runCall(mode, t, retry).use { assertEquals(200, it.status.code, "token '$token'") }
                assertEquals(2, t.requestCount)
            }

            for (token in listOf("false", "FALSE", " 0 ", "no", "STOP")) {
                val t =
                    FakeHttpTransport()
                        .enqueueSync { r, _ ->
                            response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("X-Should-Retry" to token))
                        }
                        .enqueueSync { r, _ -> response(r, Status.OK) }
                runCall(mode, t, retry).use { assertEquals(503, it.status.code, "token '$token'") }
                assertEquals(1, t.requestCount)
            }

            val tUnrec =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("X-Should-Retry" to "maybe"))
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, tUnrec, retry).use { assertEquals(200, it.status.code) }

            val tErr =
                FakeHttpTransport()
                    .enqueueFailure(NetworkException("io"))
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, tErr, retry).use { assertEquals(200, it.status.code) }
        }
    }

    @Test
    fun `ResponseHeaderRetryPredicate honors custom header name and respects safety gate`() {
        for (mode in drivers) {
            val customHeader = HttpHeaderName.of("X-Retry-Me")
            val customRetry =
                Retry.builder()
                    .maxRetries(1)
                    .fixedDelay(Duration.ZERO)
                    .retryPredicate(ResponseHeaderRetryPredicate(customHeader))
                    .build()
            val tCustom =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.CONFLICT, headers = mapOf("X-Retry-Me" to "true")) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, tCustom, customRetry).use { assertEquals(200, it.status.code) }

            val defaultRetry =
                Retry.builder()
                    .maxRetries(1)
                    .fixedDelay(Duration.ZERO)
                    .retryPredicate(ResponseHeaderRetryPredicate())
                    .build()
            val tUnsafe =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("X-Should-Retry" to "true"))
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, tUnsafe, defaultRetry, request(Method.POST, body = oneShotBody())).use {
                assertEquals(503, it.status.code)
            }
            assertEquals(1, tUnsafe.requestCount)
        }
    }

    // ---- Per-attempt header (RETRY-38, closed #44) ----

    @Test
    fun `attemptHeader stamps 1-based attempt ordinal on fresh copies without mutating template request`() {
        val attemptHeader = HttpHeaderName.of("X-Retry-Attempt")
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).attemptHeader(attemptHeader).build()
        for (mode in drivers) {
            val template =
                request(
                    Method.POST,
                    headers = mapOf(HttpHeaderName.IDEMPOTENCY_KEY to "idem-42"),
                )
            val transport =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            runCall(mode, transport, retry, template).use { assertEquals(200, it.status.code) }

            assertNull(template.headers.get(attemptHeader), "Template request must never be mutated")
            assertEquals(listOf("1", "2", "3"), transport.requests.map { it.headers.get(attemptHeader) })
            assertEquals(
                listOf("idem-42", "idem-42", "idem-42"),
                transport.requests.map { it.headers.get(HttpHeaderName.IDEMPOTENCY_KEY) },
            )
        }
    }

    // ---- Events (RETRY-48) & downstream re-execution (RETRY-44) ----

    @Test
    fun `Retry emits RetryScheduled between attempt events and re-runs ATTEMPT hooks on each attempt`() {
        for (mode in drivers) {
            val events = CopyOnWriteArrayList<Any>()
            val seenAttemptsInHook = CopyOnWriteArrayList<Int>()
            val transport =
                FakeHttpTransport()
                    .enqueueSync { r, _ ->
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("Retry-After" to "2"))
                    }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val res =
                runCall(
                    mode = mode,
                    transport = transport,
                    retry = Retry.builder().maxRetries(1).build(),
                ) {
                    onRequest(Position.ATTEMPT) { req, call ->
                        seenAttemptsInHook.add(call.attempt)
                        req.newBuilder().setHeader("X-Hook-Attempt", call.attempt.toString()).build()
                    }
                    addEventSink(
                        object : EventSink {
                            override fun observes(definition: EventDefinition<*>): Boolean =
                                definition === CoreEvents.ATTEMPT_STARTED ||
                                    definition === CoreEvents.ATTEMPT_FINISHED ||
                                    definition === CoreEvents.RETRY_SCHEDULED

                            override fun <T : Any> accept(
                                definition: EventDefinition<T>,
                                payload: T,
                                callId: Long,
                            ) {
                                events.add(payload)
                            }
                        },
                    )
                }
            res.close()
            assertEquals(listOf(1, 2), seenAttemptsInHook)
            assertEquals(listOf("1", "2"), transport.requests.map { it.headers.get("X-Hook-Attempt") })

            assertEquals(
                5,
                events.size,
                "Expected AttemptStarted, AttemptFinished, RetryScheduled, AttemptStarted, AttemptFinished",
            )
            assertIs<AttemptStarted>(events[0])
            assertIs<AttemptFinished>(events[1])
            val scheduled = assertIs<RetryScheduled>(events[2])
            assertEquals("status:503", scheduled.reason)
            assertEquals(Duration.ofSeconds(2), scheduled.delay)
            assertTrue(scheduled.isServerDirected)
            assertEquals(2, scheduled.nextAttempt)
            assertIs<AttemptStarted>(events[3])
            assertIs<AttemptFinished>(events[4])
        }
    }

    // ---- Async-specific: cancel during backoff, scheduler rejection, real scheduler, no scheduler, stack safety ----

    @Test
    fun `cancelling async call during backoff cancels scheduled task and prevents second attempt`() {
        val clock = ManualClock(Instant.parse("2026-12-16T00:00:00Z"))
        val scheduler = ManualScheduler(clock)
        val transport =
            FakeHttpTransport()
                .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                .enqueueSync { r, _ -> response(r, Status.OK) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .executor(directExecutor)
                .scheduler(scheduler)
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ofSeconds(10)).build())
                .build()

        val future = pipeline.sendAsync(request())
        assertEquals(1, scheduler.pendingCount)
        assertTrue(future.cancel(false))
        assertEquals(0, scheduler.pendingCount, "Cancelling future must cancel scheduled backoff task")
        scheduler.runAll()
        assertEquals(1, transport.requestCount, "No second attempt may run after cancellation")
    }

    @Test
    fun `scheduler rejecting backoff fails async future with RejectedExecutionException and closes 503`() {
        val clock = ManualClock(Instant.parse("2026-12-16T00:00:00Z"))
        val scheduler = ManualScheduler(clock)
        scheduler.close() // rejects schedule() with RejectedExecutionException
        val body503 = CloseCountingResponseBody.ofText("503")
        val transport =
            FakeHttpTransport().enqueueSync { r, _ ->
                response(r, Status.SERVICE_UNAVAILABLE, body = body503)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .executor(directExecutor)
                .scheduler(scheduler)
                .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ofSeconds(1)).build())
                .build()

        val future = pipeline.sendAsync(request())
        assertTrue(future.isCompletedExceptionally)
        assertFailsWith<RejectedExecutionException> { unwrapFuture(future) }
        assertEquals(1, body503.closeCount, "503 response must be closed before scheduler rejection")
    }

    @Test
    fun `async call without scheduler falls back to interruptible clock sleep and completes retries`() {
        val clock = ManualClock(Instant.parse("2026-12-16T00:00:00Z"))
        val pool = Executors.newSingleThreadExecutor()
        try {
            val transport =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .executor(pool)
                    .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ofMillis(250)).build())
                    .build()
            val res = unwrapFuture(pipeline.sendAsync(request()))
            res.close()
            assertEquals(200, res.status.code)
            assertEquals(2, transport.requestCount)
            assertEquals(
                Duration.ofMillis(250),
                Duration.between(Instant.parse("2026-12-16T00:00:00Z"), clock.now()),
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `retries on a real multi-threaded scheduler complete without stranding and never shut down caller scheduler`() {
        val executor = Executors.newFixedThreadPool(2)
        val scheduler: ScheduledExecutorService = Executors.newScheduledThreadPool(2)
        try {
            val transport =
                FakeHttpTransport()
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(executor)
                    .scheduler(scheduler)
                    .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(5)).build())
                    .build()
            val res = pipeline.sendAsync(request()).get(5, TimeUnit.SECONDS)
            res.close()
            assertEquals(200, res.status.code)
            assertEquals(3, transport.requestCount)
            assertFalse(scheduler.isShutdown, "SDK must never shut down caller-supplied scheduler (RETRY-45)")
            assertFalse(executor.isShutdown, "SDK must never shut down caller-supplied executor (RETRY-45)")
        } finally {
            executor.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    @Test
    fun `long zero-delay retry sequence is iterative and does not overflow the stack`() {
        val retries = 10_000
        val retry = Retry.builder().maxRetries(retries).fixedDelay(Duration.ZERO).build()
        for (mode in drivers) {
            val attempts = AtomicInteger(0)
            val transport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response =
                        if (attempts.incrementAndGet() <= retries) {
                            response(request, Status.SERVICE_UNAVAILABLE)
                        } else {
                            response(request, Status.OK)
                        }

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> = CompletableFuture.completedFuture(execute(request, call))
                }
            runCall(mode, transport, retry).use { assertEquals(200, it.status.code) }
            assertEquals(retries + 1, attempts.get())
        }
    }

    @Test
    fun `Retry installs, replaces by id, removes cleanly, and appears in pipeline describe`() {
        val transport = FakeHttpTransport().respond { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
        val p1 =
            HttpPipeline.builder(transport)
                .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build())
                .build()
        assertTrue(p1.describe().contains("dexpace.retry"))
        assertTrue(p1.describe().contains("Retry(maxRetries=1"))

        val pReplaced =
            p1.newBuilder()
                .install(Retry.builder().maxRetries(3).fixedDelay(Duration.ZERO).build())
                .build()
        assertTrue(pReplaced.describe().contains("Retry(maxRetries=3"))

        val pRemoved = pReplaced.newBuilder().remove(Retry.ID).build()
        assertFalse(pRemoved.describe().contains("dexpace.retry"))
        pRemoved.send(request()).close()
        assertEquals(1, transport.requestCount)
    }

    @Test
    fun `concurrent calls sharing one Retry plugin have zero cross-call state`() {
        val threads = 16
        val pool = Executors.newFixedThreadPool(threads)
        val latch = CountDownLatch(threads)
        try {
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()
            val perMarkerCount = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
            val transport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        val marker = request.headers.get("X-Marker") ?: ""
                        val n = perMarkerCount.computeIfAbsent(marker) { AtomicInteger(0) }.incrementAndGet()
                        return if (n < 3) {
                            response(request, Status.SERVICE_UNAVAILABLE, headers = mapOf("X-Echo" to marker))
                        } else {
                            response(request, Status.OK, headers = mapOf("X-Echo" to marker))
                        }
                    }
                }
            val pipeline = HttpPipeline.builder(transport).install(retry).build()
            val futures =
                (1..threads).map { idx ->
                    pool.submit {
                        latch.countDown()
                        latch.await(5, TimeUnit.SECONDS)
                        val marker = "call-$idx"
                        val req = request(headers = mapOf(HttpHeaderName.of("X-Marker") to marker))
                        pipeline.send(req).use { res ->
                            assertEquals(200, res.status.code)
                            assertEquals(marker, res.headers.get("X-Echo"))
                        }
                    }
                }
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            for (idx in 1..threads) {
                assertEquals(3, perMarkerCount["call-$idx"]?.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `bound side call Retry gives up at parent attempt deadline without scheduling a retry`() {
        for (mode in drivers) {
            verifyBoundSideCallGivesUpAtParentAttemptTimeout(mode)
            // Without a call timeout only the parent's attempt deadline bounds the side call's wait.
            verifyBoundSideCallJudgesRetryAfterAgainstParentAttemptDeadline(mode, callTimeout = Duration.ofSeconds(60))
            verifyBoundSideCallJudgesRetryAfterAgainstParentAttemptDeadline(mode, callTimeout = null)
        }
    }

    @Test
    fun `transport and nested asTransport with RetryClassifiable false or DeadlineExceededException do not retry`() {
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()
        for (mode in drivers) {
            val cases: List<() -> IOException> =
                listOf(
                    { CustomRetryableIo(isRetryable = false) },
                    { IOException("wrapped false", CustomRetryableIo(isRetryable = false)) },
                    { DeadlineExceededException("inner deadline") },
                )
            for (factory in cases) {
                val err = factory()
                val directTransport =
                    FakeHttpTransport(nonBlocking = mode == DriverMode.ASYNC_SCHEDULER)
                        .enqueueFailure(err)
                        .enqueueSync { r, _ -> response(r, Status.OK) }
                val thrown =
                    org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> {
                        runCall(
                            mode,
                            directTransport,
                            retry,
                        )
                    }
                assertSame(err, thrown, "[$mode] direct transport ${err.javaClass.simpleName} must not wrap or retry")
                assertEquals(1, directTransport.requestCount, "[$mode] must not retry ${err.javaClass.simpleName}")

                val innerErr = factory()
                val innerTransport = FakeHttpTransport().enqueueFailure(innerErr)
                val innerPipeline = HttpPipeline.builder(innerTransport).remove(Retry.ID).build()
                val outerPipeline =
                    HttpPipeline.builder(innerPipeline.asTransport())
                        .install(retry)
                        .executor(directExecutor)
                        .build()
                val nestedThrown =
                    org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> {
                        if (mode == DriverMode.SYNC) {
                            outerPipeline.send(request())
                        } else {
                            try {
                                outerPipeline.sendAsync(request()).get(5, TimeUnit.SECONDS)
                            } catch (e: ExecutionException) {
                                throw e.cause ?: e
                            }
                        }
                    }
                assertSame(innerErr, nestedThrown, "[$mode] nested ${innerErr.javaClass.simpleName} must propagate")
                assertEquals(1, innerTransport.requestCount, "[$mode] nested non-retryable IO must not retry")
            }
        }
    }

    private fun verifyBoundSideCallGivesUpAtParentAttemptTimeout(mode: DriverMode) {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val sideCallIds = CopyOnWriteArrayList<Long>()
        val scheduled = CopyOnWriteArrayList<RetryScheduled>()
        val sideCalls = AtomicInteger(0)
        val parentAttempts = AtomicInteger(0)
        val sideReq = request(path = "/bound-side-timeout")
        val transport =
            FakeHttpTransport(nonBlocking = mode == DriverMode.ASYNC_SCHEDULER).respond { r, call ->
                if (r.url.path == "/bound-side-timeout") {
                    sideCallIds.add(call.id)
                    if (sideCalls.incrementAndGet() == 1) {
                        clock.advance(Duration.ofSeconds(2))
                        throw IOException("side timed out at parent attemptTimeout")
                    }
                }
                response(r, Status.OK)
            }
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(100)).build()
        val opts =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(60))
                .attemptTimeout(Duration.ofSeconds(2))
                .build()
        val resp =
            runCall(mode, transport, retry, clock = clock, scheduler = scheduler, options = opts) {
                addEventSink(retryScheduledSink(scheduled))
                onRequest(Position.ATTEMPT) { r, call ->
                    parentAttempts.incrementAndGet()
                    call.sendSubrequest(sideReq).close()
                    r
                }
            }
        resp.use { assertEquals(200, it.status.code, "[$mode]") }
        assertEquals(2, parentAttempts.get(), "[$mode] parent must retry attempt 2 after side hit attemptTimeout")
        assertEquals(2, sideCalls.get(), "[$mode] side call must make exactly 1 attempt per parent attempt")
        val sideRetries = scheduled.filter { it.callId in sideCallIds }
        assertTrue(sideRetries.isEmpty(), "[$mode] bound side Retry must emit zero RetryScheduled past attemptTimeout")
    }

    private fun verifyBoundSideCallJudgesRetryAfterAgainstParentAttemptDeadline(
        mode: DriverMode,
        callTimeout: Duration?,
    ) {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val scheduled = CopyOnWriteArrayList<RetryScheduled>()
        val sideStatusRef = AtomicReference<Int>()
        val sideBody = CloseCountingResponseBody.ofText("side-503")
        val sideReqTooLong = request(path = "/side-hint-too-long")
        val sideReqFits = request(path = "/side-hint-fits")
        val fitsCount = AtomicInteger(0)
        val transport =
            FakeHttpTransport(nonBlocking = mode == DriverMode.ASYNC_SCHEDULER).respond { r, _ ->
                when (r.url.path) {
                    "/side-hint-too-long" -> {
                        clock.advance(Duration.ofMillis(500))
                        response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("Retry-After" to "2"), body = sideBody)
                    }
                    "/side-hint-fits" -> {
                        if (fitsCount.incrementAndGet() == 1) {
                            response(r, Status.SERVICE_UNAVAILABLE, headers = mapOf("Retry-After" to "1"))
                        } else {
                            response(r, Status.OK)
                        }
                    }
                    else -> response(r, Status.OK)
                }
            }
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(50)).build()
        val opts =
            RequestOptions.builder()
                .timeout(callTimeout)
                .attemptTimeout(Duration.ofSeconds(2))
                .build()
        val resp =
            runCall(mode, transport, retry, clock = clock, scheduler = scheduler, options = opts) {
                addEventSink(retryScheduledSink(scheduled))
                onRequest(Position.ATTEMPT) { r, call ->
                    val tooLongResp = call.sendSubrequest(sideReqTooLong)
                    sideStatusRef.set(tooLongResp.status.code)
                    assertEquals(0, sideBody.closeCount, "[$mode] give-up 503 must be returned unclosed")
                    tooLongResp.close()
                    call.sendSubrequest(sideReqFits).use { assertEquals(200, it.status.code, "[$mode]") }
                    r
                }
            }
        resp.use { assertEquals(200, it.status.code, "[$mode]") }
        assertEquals(503, sideStatusRef.get(), "[$mode] Retry-After: 2 with 1.5s left must give up")
        assertEquals(2, fitsCount.get(), "[$mode] Retry-After: 1 with 1.5s left must wait and retry")
        assertEquals(1, scheduled.size, "[$mode] only the fitting side retry may emit RetryScheduled")
        assertEquals(Duration.ofSeconds(1), scheduled.single().delay)
    }

    @Test
    fun `an earlier attempt's abort hook stays silent when a later attempt is aborted`() {
        // CALL-7: an attempt's abort hooks stay live only until the next attempt starts.
        val earlierHookRuns = AtomicInteger(0)
        val attempts = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { r, call ->
                if (attempts.incrementAndGet() == 1) {
                    call.onAbort { earlierHookRuns.incrementAndGet() }
                    throw IOException("attempt 1 fails")
                }
                call.sleep(Duration.ofSeconds(10))
                response(r, Status.OK)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build())
                .build()
        val options = RequestOptions.builder().timeout(Duration.ofMillis(300)).build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(request(), options) }
        assertEquals(2, attempts.get())
        assertEquals(0, earlierHookRuns.get(), "attempt 1's hook must not fire when the deadline aborts attempt 2")
    }

    @Test
    fun `a custom RetryDelayStrategy below zero waits zero`() {
        for (mode in drivers) {
            val scheduled = CopyOnWriteArrayList<RetryScheduled>()
            val transport =
                FakeHttpTransport(nonBlocking = mode == DriverMode.ASYNC_SCHEDULER)
                    .enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val retry = Retry.builder().maxRetries(1).delayStrategy { Duration.ofSeconds(-5) }.build()
            runCall(mode, transport, retry) { addEventSink(retryScheduledSink(scheduled)) }.close()
            assertEquals(Duration.ZERO, scheduled.single().delay, "[$mode]")
        }
    }

    @Test
    fun `RetryScheduled after a failed attempt names the next attempt`() {
        // RETRY-48 on the exception path; the status path is held by the events tests.
        for (mode in drivers) {
            val scheduled = CopyOnWriteArrayList<RetryScheduled>()
            val transport =
                FakeHttpTransport(nonBlocking = mode == DriverMode.ASYNC_SCHEDULER)
                    .enqueueFailure(IOException("reset"))
                    .enqueueSync { r, _ -> response(r, Status.OK) }
            val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build()
            runCall(mode, transport, retry) { addEventSink(retryScheduledSink(scheduled)) }.close()
            assertEquals(2, scheduled.single().nextAttempt, "[$mode]")
        }
    }

    private fun retryScheduledSink(out: MutableList<RetryScheduled>): EventSink =
        recordingEventSink(CoreEvents.RETRY_SCHEDULED, out)

    // ---- Cross-slot integration: #238 (Auth + Idempotency across retry) & SD-21 replay input ----

    @Test
    fun `issue 238 retried POST carries Auth header and the first attempt Idempotency-Key across both drivers`() {
        for (mode in drivers) {
            val sent = CopyOnWriteArrayList<Request>()
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    sent.add(req)
                    if (sent.size == 1) {
                        response(req, Status.SERVICE_UNAVAILABLE)
                    } else {
                        response(req, Status.OK)
                    }
                }
            val bearer =
                HttpBearerAuthenticator(
                    "bearer",
                    TokenCredential { _, _ -> org.dexpace.sdk.core.auth.BearerToken("tok-238", null) },
                )
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()
            val postReq = request(method = Method.POST, body = replayableBody("order"))
            runCall(mode, transport, retry, request = postReq) {
                install(Idempotency.builder().build())
                install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("bearer"))
                        .build(),
                )
            }.use { assertEquals(200, it.status.code, "[$mode]") }

            assertEquals(2, sent.size, "[$mode] POST with Idempotency-Key must retry once")
            val key1 = sent[0].headers.get(HttpHeaderName.IDEMPOTENCY_KEY)
            val key2 = sent[1].headers.get(HttpHeaderName.IDEMPOTENCY_KEY)
            assertTrue(!key1.isNullOrEmpty(), "[$mode] first attempt must carry generated Idempotency-Key")
            assertEquals(key1, key2, "[$mode] retried attempt must carry the exact same Idempotency-Key")
            assertEquals("Bearer tok-238", sent[0].headers.get(HttpHeaderName.AUTHORIZATION), "[$mode]")
            assertEquals("Bearer tok-238", sent[1].headers.get(HttpHeaderName.AUTHORIZATION), "[$mode]")
        }
    }

    @Test
    fun `SD-21 auth challenge replay past attemptTimeout with call time left surfaces retryable failure and retries`() {
        for (mode in drivers) {
            val clock = ManualClock()
            val scheduler = ManualScheduler(clock)
            val transportEntries = AtomicInteger(0)
            val challenges = AtomicInteger(0)
            val transport =
                HttpTransport { req, call ->
                    val entry = transportEntries.incrementAndGet()
                    TransportFailures.checkBeforeSend(call)
                    if (entry == 1) {
                        response(
                            req,
                            Status.UNAUTHORIZED,
                            headers = mapOf("WWW-Authenticate" to "Bearer realm=\"api\""),
                        )
                    } else {
                        response(req, Status.OK)
                    }
                }
            val slowChallengeAuth = slowChallengeAuthenticator(clock, challenges)
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build()
            val scheduled = CopyOnWriteArrayList<RetryScheduled>()
            val opts =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(60))
                    .attemptTimeout(Duration.ofSeconds(2))
                    .build()
            runCall(mode, transport, retry, clock = clock, scheduler = scheduler, options = opts) {
                addEventSink(retryScheduledSink(scheduled))
                install(
                    Auth.builder()
                        .addAuthenticator(slowChallengeAuth)
                        .defaultSecurity(SecurityRequirement.of("b"))
                        .build(),
                )
            }.use { assertEquals(200, it.status.code, "[$mode] attemptTimeout on replay must retry and succeed") }
            assertEquals(1, challenges.get(), "[$mode] onChallenge must run on attempt 1")
            assertEquals(2, transportEntries.get(), "[$mode] initial 401 + retried 200 (expired replay never sent)")
            assertEquals(1, scheduled.size, "[$mode] expired replay attemptTimeout must schedule one retry")
            assertEquals(NetworkException::class.java.name, scheduled.single().reason, "[$mode]")
        }
    }

    private fun slowChallengeAuthenticator(
        clock: ManualClock,
        challenges: AtomicInteger,
    ): Authenticator =
        object : Authenticator {
            override val scheme: String = "b"

            override fun authenticate(
                request: Request,
                call: Call,
                scopes: List<String>,
            ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Bearer v1").build()

            override fun onChallenge(
                rejected: Request,
                response: Response,
                call: Call,
                scopes: List<String>,
            ): Request {
                challenges.incrementAndGet()
                // Advance past the 2s attemptTimeout while 57s of the 60s call timeout remains.
                clock.advance(Duration.ofSeconds(3))
                return rejected.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Bearer v2").build()
            }
        }

    @Test
    fun `cancelling call inside retryPredicate or RetryDelayStrategy emits no RetryScheduled and aborts`() {
        for (mode in drivers) {
            for (cancelInDelay in listOf(false, true)) {
                for (onError in listOf(false, true)) {
                    val scheduled = CopyOnWriteArrayList<RetryScheduled>()
                    val transport = FakeHttpTransport()
                    if (onError) {
                        transport.enqueueFailure(IOException("transient"))
                    } else {
                        transport.enqueueSync { r, _ -> response(r, Status.SERVICE_UNAVAILABLE) }
                    }
                    transport.enqueueSync { r, _ -> response(r, Status.OK) }
                    val retryBuilder = Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO)
                    if (cancelInDelay) {
                        retryBuilder.delayStrategy { ctx ->
                            ctx.call.cancel(byDeadline = false)
                            Duration.ZERO
                        }
                    } else {
                        retryBuilder.retryPredicate { ctx ->
                            ctx.call.cancel(byDeadline = false)
                            true
                        }
                    }
                    org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException>(
                        "[$mode, cancelInDelay=$cancelInDelay, onError=$onError] must abort immediately",
                    ) {
                        runCall(mode, transport, retryBuilder.build()) {
                            addEventSink(retryScheduledSink(scheduled))
                        }
                    }
                    assertEquals(
                        0,
                        scheduled.size,
                        "[$mode, cancelInDelay=$cancelInDelay, onError=$onError] must emit no RetryScheduled",
                    )
                    assertEquals(
                        1,
                        transport.requestCount,
                        "[$mode, cancelInDelay=$cancelInDelay, onError=$onError] must not issue a second attempt",
                    )
                }
            }
        }
    }

    @Test
    fun `retryPredicate throwing attaches response close IOException as suppressed and promotes VirtualMachineError`() {
        for (vmCloseError in listOf(false, true)) {
            val primary = IllegalStateException("predicate-boom")
            val closeErr: Throwable =
                if (vmCloseError) StackOverflowError("close-vm-boom") else IOException("close-io-boom")
            val failingCloseBody =
                object : org.dexpace.sdk.core.http.response.ResponseBody() {
                    override fun mediaType() = null

                    override fun contentLength(): Long = 0L

                    override fun source() = Io.provider.source(ByteArray(0))

                    override fun close() {
                        throw closeErr
                    }
                }
            val transport =
                FakeHttpTransport().enqueueSync { r, _ ->
                    Response.builder()
                        .request(r)
                        .status(Status.SERVICE_UNAVAILABLE)
                        .protocol(Protocol.HTTP_1_1)
                        .body(failingCloseBody)
                        .build()
                }
            val retry = Retry.builder().maxRetries(1).retryPredicate { throw primary }.build()
            val thrown = assertFailsWith<Throwable> { runCall(DriverMode.SYNC, transport, retry) }
            if (vmCloseError) {
                assertSame(closeErr, thrown, "VirtualMachineError from close() must be promoted")
                assertTrue(thrown.suppressed.any { it === primary }, "primary must be suppressed on VM error")
            } else {
                assertSame(primary, thrown, "primary exception must propagate")
                assertTrue(
                    thrown.suppressed.any { it === closeErr },
                    "close IOException must be attached as suppressed",
                )
            }
        }
    }
}
