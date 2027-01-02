/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.TestExecutors
import org.dexpace.sdk.core.http.pipeline.events.CallFinished
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.RateLimitWait
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

@Timeout(30)
class RateLimitTest {
    private val sampleReq = Request.get("https://api.example.com/resource")
    private val sideReq = Request.get("https://api.example.com/side")

    @Test
    fun `builder validates parameters, preserves config via newBuilder, and renders describe`() {
        assertFailsWith<IllegalStateException> { RateLimit.builder().build() }
        assertFailsWith<IllegalArgumentException> { RateLimit.builder().permits(0, Duration.ofSeconds(1)) }
        assertFailsWith<IllegalArgumentException> { RateLimit.builder().permits(1, Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { RateLimit.builder().permits(1, Duration.ofSeconds(-1)) }
        assertFailsWith<IllegalArgumentException> { RateLimit.builder().permits(2, Duration.ofNanos(1)) }
        assertFailsWith<IllegalArgumentException> { RateLimit.builder().permits(1, Duration.ofSeconds(Long.MAX_VALUE)) }
        assertFailsWith<IllegalArgumentException> { RateLimit.builder().burst(0) }
        assertFailsWith<IllegalArgumentException> { RateLimit.builder().maxWait(Duration.ofMillis(-1)) }
        assertFailsWith<IllegalArgumentException> {
            RateLimit.builder().permits(1, Duration.ofDays(365 * 200L)).burst(10).build()
        }

        val plugin =
            RateLimit.builder()
                .permits(10, Duration.ofSeconds(1))
                .burst(3)
                .maxWait(Duration.ofSeconds(5))
                .build()
        assertEquals(RateLimit.ID, plugin.id)
        val copied = plugin.newBuilder().build()
        assertEquals(plugin.toString(), copied.toString())

        val pipeline = HttpPipeline.builder(FakeHttpTransport()).install(plugin).build()
        assertTrue(pipeline.describe().contains("RateLimit: RateLimit(permits=10/PT1S, burst=3, maxWait=PT5S)"))
    }

    @Test
    fun `enforces steady rate, burst, idle recovery, and raises RateLimitWait events (blocking and async)`() {
        for (async in listOf(false, true)) {
            val clock = ManualClock()
            val scheduler = ManualScheduler(clock)
            val sendTimes = CopyOnWriteArrayList<Long>()
            val waitEvents = CopyOnWriteArrayList<RateLimitWait>()
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    sendTimes.add(clock.nanoTime())
                    TestExecutors.okResponse(req)
                }
            val pool = Executors.newFixedThreadPool(2)
            try {
                val pipeline =
                    HttpPipeline.builder(transport)
                        .remove(Retry.ID)
                        .clock(clock)
                        .executor(pool)
                        .scheduler(scheduler)
                        .addEventSink(recordingWaitSink(waitEvents))
                        .install(RateLimit.builder().permits(10, Duration.ofSeconds(1)).burst(2).build())
                        .build()

                // First 2 calls consume burst immediately (no RateLimitWait event).
                repeat(2) { sendAndDrain(pipeline, sampleReq, RequestOptions.EMPTY, async, scheduler).close() }
                assertTrue(waitEvents.isEmpty(), "async=$async: immediate permits must raise no wait event")

                // 3rd call waits 100 ms; 4th call waits another 100 ms.
                repeat(2) { sendAndDrain(pipeline, sampleReq, RequestOptions.EMPTY, async, scheduler).close() }
                assertEquals(listOf(0L, 0L, 100_000_000L, 200_000_000L), sendTimes, "async=$async")
                assertEquals(2, waitEvents.size, "async=$async")
                assertTrue(waitEvents.all { !it.isRefused && it.wait == Duration.ofMillis(100) }, "async=$async")

                // Idle for 500 ms -> full burst of 2 fires immediately at t=700ms.
                clock.advance(Duration.ofMillis(500))
                repeat(2) { sendAndDrain(pipeline, sampleReq, RequestOptions.EMPTY, async, scheduler).close() }
                assertEquals(700_000_000L, sendTimes[4], "async=$async")
                assertEquals(700_000_000L, sendTimes[5], "async=$async")
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun `async wait with scheduler releases executor thread on a single-threaded executor`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val transport = FakeHttpTransport(nonBlocking = true).respond { req, _ -> TestExecutors.okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .clock(clock)
                    .executor(pool)
                    .scheduler(scheduler)
                    .install(RateLimit.builder().permits(1, Duration.ofSeconds(1)).burst(1).build())
                    .build()

            // Call 1 takes immediate permit at t=0.
            pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()

            // Call 2 suspends in DelayLeaf for 1 s and MUST release the single executor thread so
            // independent work on `pool` runs immediately while Call 2 is still waiting!
            val call2 = pipeline.sendAsync(sampleReq)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (scheduler.pendingCount == 0 && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            assertEquals(1, scheduler.pendingCount, "Call 2 must be suspended on scheduler")
            val otherWorkRan = CountDownLatch(1)
            pool.execute { otherWorkRan.countDown() }
            assertTrue(otherWorkRan.await(5, TimeUnit.SECONDS), "Single executor thread must be free while waiting")
            assertFalse(call2.isDone, "Call 2 must still be waiting on scheduler")

            scheduler.runAll()
            call2.get(5, TimeUnit.SECONDS).use { assertEquals(Status.OK, it.status) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `waiting for a permit pauses attemptTimeout and starts a fresh attemptTimeout afterwards`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val transport =
            FakeHttpTransport().respond { req, call ->
                // Verify fresh attemptTimeout=50ms is in force after the 200ms permit wait.
                assertEquals(Duration.ofMillis(50), call.remainingTime())
                call.sleep(Duration.ofMillis(30))
                TestExecutors.okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .clock(clock)
                .scheduler(scheduler)
                .install(RateLimit.builder().permits(1, Duration.ofMillis(200)).burst(1).build())
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(5)).attemptTimeout(Duration.ofMillis(50)).build()

        // Call 1 takes t=0 permit; Call 2 waits 200ms (> 50ms attemptTimeout!) and still succeeds!
        pipeline.send(sampleReq, opts).close()
        clock.advance(Duration.ofMillis(0))
        // Reset clock to t=0? No, Call 1 slept 30ms so clock is at 30ms -> Call 2 waits 170ms (> 50ms).
        pipeline.send(sampleReq, opts).use { assertEquals(Status.OK, it.status) }
    }

    @Test
    fun `cancelled wait returns its unused permit so the following call takes it (blocking and async)`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val sendTimes = CopyOnWriteArrayList<Long>()
            val transport =
                FakeHttpTransport(nonBlocking = true).respond { req, _ ->
                    sendTimes.add(clock.nanoTime())
                    TestExecutors.okResponse(req)
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .clock(clock)
                    .executor(pool)
                    .scheduler(scheduler)
                    .install(RateLimit.builder().permits(1, Duration.ofMillis(100)).burst(1).build())
                    .build()

            // Call 1 takes permit at t=0.
            pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()

            // Call 2 reserves due=100ms, suspends, and is cancelled before due=100ms -> gives back due=100ms!
            val call2 = pipeline.sendAsync(sampleReq)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (scheduler.pendingCount == 0 && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            assertTrue(call2.cancel(true))

            // Call 3 must reclaim due=100ms (NOT due=200ms)!
            val call3 = pipeline.sendAsync(sampleReq)
            while (scheduler.pendingCount == 0 && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            scheduler.runAll()
            call3.get(5, TimeUnit.SECONDS).use { assertEquals(Status.OK, it.status) }
            assertEquals(listOf(0L, 100_000_000L), sendTimes, "Call 3 must reuse cancelled Call 2's permit at 100ms")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `interrupted blocking wait returns its unused permit to the next caller`() {
        val waitingLatch = CountDownLatch(1)
        val blockingClock =
            object : org.dexpace.sdk.core.config.Clock {
                private val now = java.util.concurrent.atomic.AtomicLong(0L)

                override fun now(): java.time.Instant = java.time.Instant.ofEpochSecond(1_700_000_000L)

                override fun nanoTime(): Long = now.get()

                override fun sleep(duration: Duration) {
                    waitingLatch.countDown()
                    Thread.sleep(duration.toMillis().coerceAtLeast(1L))
                }
            }
        val waitEvents = CopyOnWriteArrayList<RateLimitWait>()
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) })
                .remove(Retry.ID)
                .clock(blockingClock)
                .addEventSink(recordingWaitSink(waitEvents))
                .install(
                    RateLimit.builder()
                        .permits(1, Duration.ofSeconds(10))
                        .burst(1)
                        .maxWait(Duration.ofSeconds(10))
                        .build(),
                )
                .build()
        pipeline.send(sampleReq).close() // takes t=0 permit

        // Blocking call 2 reserves due=10s and sleeps; interrupt it -> gives back due=10s and keeps interrupt flag!
        val call2Error = AtomicReference<Throwable>()
        val interruptPreserved = java.util.concurrent.atomic.AtomicBoolean(false)
        val waiter =
            Thread {
                try {
                    pipeline.send(sampleReq).close()
                } catch (t: Throwable) {
                    call2Error.set(t)
                    interruptPreserved.set(Thread.currentThread().isInterrupted)
                }
            }
        waiter.start()
        assertTrue(waitingLatch.await(5, TimeUnit.SECONDS))
        waiter.interrupt()
        waiter.join(5_000)
        assertIs<org.dexpace.sdk.core.errors.CallCancelledException>(call2Error.get())
        assertTrue(interruptPreserved.get(), "interrupting a blocking permit wait must preserve the interrupt flag")

        // Call 3 with timeout=5s is refused with wait=10s (proving due=10s was given back, NOT 20s!).
        assertFailsWith<TransportException> {
            pipeline.send(sampleReq, RequestOptions.builder().timeout(Duration.ofSeconds(5)).build())
        }
        assertEquals(Duration.ofSeconds(10), waitEvents.last().wait)
        assertTrue(waitEvents.last().isRefused)
    }

    @Test
    fun `cancelling waiters through a pipeline never starves following callers (blocking and async)`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val pool = Executors.newFixedThreadPool(4)
        try {
            val sent = AtomicInteger(0)
            val transport =
                FakeHttpTransport(nonBlocking = true).respond { req, _ ->
                    sent.incrementAndGet()
                    TestExecutors.okResponse(req)
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .clock(clock)
                    .executor(pool)
                    .scheduler(scheduler)
                    .install(
                        RateLimit.builder()
                            .permits(1, Duration.ofMillis(100))
                            .burst(1)
                            .maxWait(Duration.ofMillis(500))
                            .build(),
                    )
                    .build()

            // First call takes t=0 permit.
            pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()

            // Repeatedly start a waiting call and cancel it before its permit falls due: without
            // giveBack(), 10 cancellations would push next to t=1100ms > maxWait(500ms) and starve!
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            repeat(10) {
                val doomed = pipeline.sendAsync(sampleReq)
                while (scheduler.pendingCount == 0 && System.nanoTime() < deadline) {
                    Thread.sleep(2)
                }
                assertTrue(doomed.cancel(true))
                // Wait briefly for cancellation handler to return permit to PermitClock.
                while (scheduler.pendingCount > 0 && System.nanoTime() < deadline) {
                    Thread.sleep(2)
                }
            }
            // A fresh blocking call and async call must STILL succeed within maxWait=500ms!
            val asyncAfter = pipeline.sendAsync(sampleReq)
            while (scheduler.pendingCount == 0 && System.nanoTime() < deadline) {
                Thread.sleep(2)
            }
            scheduler.runAll()
            asyncAfter.get(5, TimeUnit.SECONDS).use { assertEquals(Status.OK, it.status) }
            pipeline.send(sampleReq).use { assertEquals(Status.OK, it.status) }
            assertEquals(3, sent.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `Retry-After delay composes cleanly with RateLimit permit interval`() {
        val manualClock = ManualClock()
        val retryAfterCalls = AtomicInteger(0)
        val retryTransport =
            FakeHttpTransport().respond { req, _ ->
                if (retryAfterCalls.incrementAndGet() == 1) {
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.TOO_MANY_REQUESTS)
                        .addHeader("Retry-After", "1")
                        .body(CloseCountingResponseBody.ofText("slow-down"))
                        .build()
                } else {
                    TestExecutors.okResponse(req)
                }
            }
        val retryPipeline =
            HttpPipeline.builder(retryTransport)
                .remove(Retry.ID)
                .install(Retry.builder().maxRetries(1).build())
                .install(
                    RateLimit.builder()
                        .permits(1, Duration.ofMillis(500))
                        .burst(1)
                        .maxWait(Duration.ofSeconds(5))
                        .build(),
                )
                .clock(manualClock)
                .build()
        // 429 with Retry-After: 1s sleeps 1s; at t=1s the next 500ms permit is already due -> succeeds at t=1s!
        retryPipeline.send(sampleReq).use { assertEquals(Status.OK, it.status) }
        assertEquals(2, retryAfterCalls.get())
        assertEquals(Duration.ofSeconds(1).toNanos(), manualClock.nanoTime())
    }

    @Test
    fun `refusal on maxWait fails fast with RateLimitedException, emits event, and reports errorType`() {
        val clock = ManualClock()
        val waitEvents = CopyOnWriteArrayList<RateLimitWait>()
        val finishedEvents = CopyOnWriteArrayList<CallFinished>()
        val attempts = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                attempts.incrementAndGet()
                TestExecutors.okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .addEventSink(recordingWaitSink(waitEvents))
                .addEventSink(recordingFinishedSink(finishedEvents))
                .install(
                    RateLimit.builder()
                        .permits(1, Duration.ofSeconds(1))
                        .burst(1)
                        .maxWait(Duration.ofMillis(200))
                        .build(),
                )
                .build()

        // First call succeeds immediately.
        pipeline.send(sampleReq).close()
        // Second call would wait 1s > maxWait(200ms) -> fails fast without retrying or advancing clock.
        val thrown = assertFailsWith<TransportException> { pipeline.send(sampleReq) }
        val cause = assertIs<RateLimitedException>(thrown.cause)
        assertFalse(cause.isRetryable)
        assertFalse(cause.mayHaveReachedServer)
        assertTrue(cause.message.orEmpty().contains("maxWait"), "message must name maxWait: ${cause.message}")
        assertEquals(0L, clock.nanoTime(), "refusal must fail fast without sleeping")
        assertEquals(1, attempts.get(), "Retry must not retry a maxWait refusal")

        val refusedWait = waitEvents.single()
        assertTrue(refusedWait.isRefused)
        assertEquals(Duration.ofSeconds(1), refusedWait.wait)
        assertEquals(RateLimitedException::class.java.name, finishedEvents.last().errorType)
    }

    @Test
    fun `refusal on call deadline fails fast while already-expired deadline throws DeadlineExceededException`() {
        val clock = ManualClock()
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) })
                .remove(Retry.ID)
                .clock(clock)
                .install(RateLimit.builder().permits(1, Duration.ofSeconds(1)).burst(1).build())
                .build()

        pipeline.send(sampleReq).close()

        // Call deadline 200ms in future < 1s permit wait -> immediate RateLimitedException (not DeadlineExceeded).
        val shortOpts = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
        val refused = assertFailsWith<TransportException> { pipeline.send(sampleReq, shortOpts) }
        val cause = assertIs<RateLimitedException>(refused.cause)
        assertFalse(cause.isRetryable)
        assertTrue(cause.message.orEmpty().contains("call deadline"), "got: ${cause.message}")
        assertEquals(0L, clock.nanoTime())

        // Deadline that HAS already passed before entering RateLimit -> DeadlineExceededException.
        val expiredPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) })
                .remove(Retry.ID)
                .clock(clock)
                .onRequest(Position.CALL) { req, _ ->
                    clock.advance(Duration.ofMillis(500))
                    req
                }
                .install(RateLimit.builder().permits(1, Duration.ofSeconds(1)).burst(1).build())
                .build()
        val expired =
            assertFailsWith<org.dexpace.sdk.core.errors.CallTimeoutException> {
                expiredPipeline.send(sampleReq, shortOpts)
            }
        assertIs<DeadlineExceededException>(expired.cause)
    }

    @Test
    fun `nested pipeline refusal on enclosing attempt deadline is retryable so outer Retry sends again`() {
        val clock = ManualClock()
        val innerCalls = AtomicInteger(0)
        val inner =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    innerCalls.incrementAndGet()
                    TestExecutors.okResponse(req)
                },
            )
                .remove(Retry.ID)
                .clock(clock)
                .install(RateLimit.builder().permits(1, Duration.ofMillis(200)).burst(1).build())
                .build()
        // Consume the t=0 permit on inner so next call needs a 200 ms wait.
        inner.send(sampleReq).close()

        val outerRetry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(250)).build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .remove(Retry.ID)
                .install(outerRetry)
                .clock(clock)
                .build()
        // Enclosing attemptTimeout=100ms < 200ms permit wait, while call timeout=5s leaves plenty of room:
        // attempt 1 gets retryable RateLimitedException -> outer Retry backs off 250ms -> attempt 2 succeeds!
        val opts =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(5))
                .attemptTimeout(Duration.ofMillis(100))
                .build()
        outer.send(sampleReq, opts).use { assertEquals(Status.OK, it.status) }
        assertEquals(2, innerCalls.get(), "inner ran once for warm-up and once on outer attempt 2")
    }

    @Test
    fun `Retry keeps 503 response unclosed when RateLimit wouldRefuse after backoff`() {
        val clock = ManualClock()
        val body503 = CloseCountingResponseBody.ofText("overloaded")
        val attempts = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                attempts.incrementAndGet()
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.SERVICE_UNAVAILABLE)
                    .addHeader("X-Overload", "yes")
                    .body(body503)
                    .build()
            }
        val rateLimit =
            RateLimit.builder()
                .permits(1, Duration.ofSeconds(10))
                .burst(1)
                .maxWait(Duration.ofMillis(500))
                .build()
        val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(100)).build()
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(retry)
                .install(rateLimit)
                .clock(clock)
                .build()

        // Attempt 1 takes t=0 permit and receives 503. Retry asks RateLimit.wouldRefuse(100ms):
        // next permit is at t=10s (wait 9.9s > maxWait 500ms) -> Retry gives up and returns 503 unclosed!
        val response = pipeline.send(sampleReq)
        try {
            assertEquals(Status.SERVICE_UNAVAILABLE, response.status)
            assertEquals("yes", response.headers.get("X-Overload"))
            assertEquals(0, body503.closeCount, "returned 503 body must still be open for caller")
            assertEquals("overloaded", response.body.string())
        } finally {
            response.close()
        }
        assertEquals(1, attempts.get())
    }

    @Test
    fun `Retry keeps 503 response unclosed when RateLimit wouldRefuse due to call deadline`() {
        val clock = ManualClock()
        val body503 = CloseCountingResponseBody.ofText("deadline-503")
        val attempts = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                attempts.incrementAndGet()
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.SERVICE_UNAVAILABLE)
                    .body(body503)
                    .build()
            }
        val rateLimit =
            RateLimit.builder()
                .permits(1, Duration.ofMillis(500))
                .burst(1)
                .maxWait(Duration.ofSeconds(60))
                .build()
        val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ofMillis(200)).build()
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(retry)
                .install(rateLimit)
                .clock(clock)
                .build()

        // Permit interval 500ms, retry delay 200ms -> at t=200ms wait is 300ms (total 500ms >= 450ms timeout).
        // maxWait=60s allows it, so ONLY the call-deadline check in wouldRefuse keeps the 503 unclosed!
        val opts = RequestOptions.builder().timeout(Duration.ofMillis(450)).build()
        pipeline.send(sampleReq, opts).use { resp ->
            assertEquals(Status.SERVICE_UNAVAILABLE, resp.status)
            assertEquals(0, body503.closeCount, "returned 503 body must still be open for caller")
            assertEquals("deadline-503", resp.body.string())
        }
        assertEquals(1, attempts.get())
    }

    @Test
    fun `Retry adds suppressed IOException naming discarded status when permit is taken during backoff`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val pool = Executors.newFixedThreadPool(2)
        val finishedEvents = CopyOnWriteArrayList<CallFinished>()
        try {
            val rateLimit =
                RateLimit.builder()
                    .permits(1, Duration.ofSeconds(2))
                    .burst(2)
                    .maxWait(Duration.ofMillis(500))
                    .build()
            val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ofMillis(100)).build()
            val attempts = AtomicInteger(0)
            val transport =
                FakeHttpTransport(nonBlocking = true).respond { req, _ ->
                    if (attempts.incrementAndGet() == 1) {
                        Response.builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .status(Status.SERVICE_UNAVAILABLE)
                            .body(CloseCountingResponseBody.ofText("retry-me"))
                            .build()
                    } else {
                        TestExecutors.okResponse(req)
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .install(rateLimit)
                    .addEventSink(recordingFinishedSink(finishedEvents))
                    .clock(clock)
                    .executor(pool)
                    .scheduler(scheduler)
                    .build()

            // Call 1 takes 1 of 2 burst permits, gets 503; wouldRefuse(100ms) is FALSE because 2nd burst
            // permit is still free -> Retry closes 503 and schedules 100ms backoff!
            val call1 = pipeline.sendAsync(sampleReq)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (scheduler.pendingCount == 0 && System.nanoTime() < deadline) {
                Thread.sleep(5)
            }
            // Meanwhile, another caller takes the 2nd burst permit (so next permit is at t=2s > maxWait 500ms)!
            pipeline.send(sampleReq).close()

            // Now Retry's backoff fires and attempt 2 hits RateLimit -> refused with suppressed IOException naming 503!
            scheduler.runAll()
            val execEx = assertFailsWith<ExecutionException> { call1.get(5, TimeUnit.SECONDS) }
            val transportEx = assertIs<TransportException>(execEx.cause)
            assertTrue(transportEx.mayHaveReachedServer, "attempt 1 already reached the server before refusal")
            val refused = assertIs<RateLimitedException>(transportEx.cause)
            assertTrue(
                refused.suppressed.any { it is IOException && it.message.orEmpty().contains("503") },
                "refusal must carry suppressed IOException naming discarded status 503, got: " +
                    refused.suppressed.map { "${it.javaClass.simpleName}: ${it.message}" },
            )
            val call1Finished = finishedEvents.first { it.errorType != null }
            assertEquals(RateLimitedException::class.java.name, call1Finished.errorType)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `redirect hops and retries draw permits, Auth replay does not, side pipeline omits it, derived shares quota`() {
        val clock = ManualClock()
        val sendTimes = CopyOnWriteArrayList<Long>()
        val authChallengedOnce = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                sendTimes.add(clock.nanoTime())
                when (req.url.path) {
                    "/start" ->
                        Response.builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .status(Status.FOUND)
                            .addHeader(HttpHeaderName.LOCATION.rawName, "https://api.example.com/auth")
                            .build()
                    "/auth" ->
                        if (authChallengedOnce.incrementAndGet() == 1) {
                            Response.builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .status(Status.UNAUTHORIZED)
                                .addHeader("WWW-Authenticate", "Bearer realm=\"test\"")
                                .build()
                        } else {
                            TestExecutors.okResponse(req)
                        }
                    else -> TestExecutors.okResponse(req)
                }
            }
        val authenticator =
            object : Authenticator {
                override val scheme: String = "testAuth"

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
                ): Request = rejected.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Bearer v2").build()
            }
        val rateLimit = RateLimit.builder().permits(1, Duration.ofMillis(100)).burst(1).build()
        val sideResult = AtomicReference<Status>()
        val authPlugin =
            Auth.builder()
                .addAuthenticator(authenticator)
                .defaultSecurity(SecurityRequirement.of("testAuth"))
                .build()
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .clock(clock)
                .install(rateLimit)
                .install(authPlugin)
                .onRequest(Position.CALL) { req, call ->
                    if (req.url.path == "/start") {
                        // Side call runs on side pipeline (omits RateLimit), so it takes no permit!
                        sideResult.set(call.sendSubrequest(sideReq).use { it.status })
                    }
                    req
                }
                .build()

        // Hop 0 (/start) takes permit at t=0; side call takes 0 permits at t=0;
        // Hop 1 (/auth) takes permit at t=100ms, gets 401, Auth replays immediately at t=100ms (NO new permit!).
        pipeline.send(Request.get("https://api.example.com/start")).use { assertEquals(Status.OK, it.status) }
        assertEquals(Status.OK, sideResult.get())
        assertEquals(listOf(0L, 0L, 100_000_000L, 100_000_000L), sendTimes)

        // Derived pipeline shares the same RateLimit instance and quota -> next call waits until t=200ms!
        val derived = pipeline.newBuilder().build()
        derived.send(sampleReq).use { assertEquals(Status.OK, it.status) }
        assertEquals(200_000_000L, sendTimes.last())
    }

    private fun sendAndDrain(
        pipeline: HttpPipeline,
        request: Request,
        options: RequestOptions,
        async: Boolean,
        scheduler: ManualScheduler,
    ): Response {
        if (!async) {
            return pipeline.send(request, options)
        }
        val future = pipeline.sendAsync(request, options)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!future.isDone && System.nanoTime() < deadline) {
            if (scheduler.pendingCount > 0) {
                scheduler.runNext()
            } else {
                Thread.sleep(2)
            }
        }
        return future.get(5, TimeUnit.SECONDS)
    }

    private fun recordingWaitSink(target: CopyOnWriteArrayList<RateLimitWait>): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.RATE_LIMIT_WAIT

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                target.add(payload as RateLimitWait)
            }
        }

    private fun recordingFinishedSink(target: CopyOnWriteArrayList<CallFinished>): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.CALL_FINISHED

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                target.add(payload as CallFinished)
            }
        }
}
