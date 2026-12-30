/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What `attemptTimeout` bounds, and what an attempt it aborted leaves behind (CALL-4, CALL-7). */
class AttemptBoundTest {
    private val sampleReq = TestExecutors.sampleRequest("/attempt-bound")

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    /** The slots a pipeline keeps: which of them owns the attempt differs in each. */
    private enum class Slots(
        val redirect: Boolean,
        val retry: Boolean,
    ) {
        REDIRECT_AND_RETRY(redirect = true, retry = true),
        RETRY_ONLY(redirect = false, retry = true),
        REDIRECT_ONLY(redirect = true, retry = false),
        NEITHER(redirect = false, retry = false),
        ;

        fun builder(transport: FakeHttpTransport): HttpPipeline.Builder =
            HttpPipeline.builder(transport).apply {
                if (!redirect) remove(Redirect.ID)
                if (!retry) remove(Retry.ID)
            }
    }

    @Test
    fun `a second proceed after an attempt deadline is not aborted by the first one's expiry`() {
        for (slots in Slots.values()) {
            val clock = ManualClock()
            val abortsByAttempt = ArrayList<AtomicInteger>()
            val pipeline =
                slots.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) })
                    .clock(clock)
                    .install(authExpiringFirst(clock))
                    .onRequest(Position.ATTEMPT) { req, call ->
                        val aborts = AtomicInteger().also { abortsByAttempt.add(it) }
                        call.onAbort { aborts.incrementAndGet() }
                        req
                    }
                    .intercept(Position.CALL) { req, chain ->
                        try {
                            chain.proceed(req)
                        } catch (_: NetworkException) {
                            chain.proceed(req)
                        }
                    }.build()
            pipeline.send(sampleReq, attemptTimeout(Duration.ofSeconds(1))).use {
                assertEquals(Status.OK, it.status, "$slots")
                assertEquals(listOf(1, 0), abortsByAttempt.map { aborts -> aborts.get() }, "$slots: only the first")
            }
        }
    }

    @Test
    fun `a fallback transport given the call after an attempt deadline is not aborted by its expiry`() {
        for (slots in Slots.values()) {
            for (isPipeline in listOf(false, true)) {
                val clock = ManualClock()
                val fallbackAborts = AtomicInteger()
                val answering =
                    FakeHttpTransport().respond { req, call ->
                        call.onAbort { fallbackAborts.incrementAndGet() }
                        TestExecutors.okResponse(req)
                    }
                val fallback: HttpTransport =
                    if (isPipeline) HttpPipeline.builder(answering).build().asTransport() else answering
                val pipeline =
                    slots.builder(FakeHttpTransport())
                        .clock(clock)
                        .install(authExpiringFirst(clock))
                        .intercept(Position.CALL) { req, chain ->
                            try {
                                chain.proceed(req)
                            } catch (_: NetworkException) {
                                fallback.execute(req, chain.call)
                            }
                        }.build()
                pipeline.send(sampleReq, attemptTimeout(Duration.ofSeconds(1))).use {
                    assertEquals(1, answering.requestCount, "$slots, pipeline=$isPipeline")
                    assertEquals(0, fallbackAborts.get(), "$slots, pipeline=$isPipeline")
                }
            }
        }
    }

    /**
     * Holds the first attempt at its authenticator's stage while the attempt deadline of 1 s passes. A
     * transport's stage cannot: an interceptor's thread runs the exchange itself, bounded by the transport.
     */
    private fun authExpiringFirst(clock: ManualClock): Auth {
        val attempts = AtomicInteger()
        return TestExecutors.authAwaiting { request ->
            if (attempts.incrementAndGet() == 1) {
                clock.advance(Duration.ofSeconds(1))
                CompletableFuture()
            } else {
                CompletableFuture.completedFuture(request)
            }
        }
    }

    @Test
    fun `an abort hook an expired attempt registers during the wait before the next one runs at once`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val transport =
            FakeHttpTransport(nonBlocking = true)
                .enqueueHandler { _, _ -> CompletableFuture() }
                .enqueueHandler { req, _ -> CompletableFuture.completedFuture(TestExecutors.okResponse(req)) }
        val pipeline = HttpPipeline.builder(transport).clock(clock).scheduler(scheduler).executor(DIRECT).build()
        val options = RequestOptions.builder().attemptTimeout(Duration.ofSeconds(1)).maxRetries(1).build()

        val sent = pipeline.sendAsync(sampleReq, options)
        clock.advance(Duration.ofSeconds(1))
        scheduler.runDue()
        assertEquals(1, transport.requestCount, "the call must be waiting to retry")
        val lateAborts = AtomicInteger()
        transport.calls[0].onAbort { lateAborts.incrementAndGet() }
        assertEquals(1, lateAborts.get())

        scheduler.runAll()
        sent.get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
        assertEquals(1, lateAborts.get())
    }

    @Test
    fun `an abort hook the last expired attempt registers after the call failed runs at once`() {
        for (slots in Slots.values()) {
            for (maxRetries in 0..1) {
                val clock = ManualClock()
                val scheduler = ManualScheduler(clock)
                val transport = FakeHttpTransport(nonBlocking = true)
                repeat(2) { transport.enqueueHandler { _, _ -> CompletableFuture() } }
                val pipeline =
                    slots.builder(transport).clock(clock).scheduler(scheduler).executor(DIRECT).build()
                val options =
                    RequestOptions.builder().attemptTimeout(Duration.ofSeconds(1)).maxRetries(maxRetries).build()
                val sent = pipeline.sendAsync(sampleReq, options)
                // Each round ends an attempt or the wait before the next one.
                repeat(MAX_ROUNDS) {
                    clock.advance(Duration.ofSeconds(10))
                    scheduler.runDue()
                }
                assertTrue(sent.isCompletedExceptionally, "$slots, maxRetries=$maxRetries")
                val lateAborts = AtomicInteger()
                transport.calls[0].onAbort { lateAborts.incrementAndGet() }
                assertEquals(1, lateAborts.get(), "$slots, maxRetries=$maxRetries")
            }
        }
    }

    @Test
    fun `an abort hook registered once the response was delivered does not run at once`() {
        for (slots in Slots.values()) {
            val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
            val options = attemptTimeout(Duration.ofMinutes(1))
            slots.builder(transport).build().send(sampleReq, options).use {
                val aborts = AtomicInteger()
                transport.calls[0].onAbort { aborts.incrementAndGet() }
                assertEquals(0, aborts.get(), "$slots: the response being read must not be aborted")
            }
        }
    }

    @Test
    fun `an abort hook registered before the first attempt stays live during it`() {
        for (slots in Slots.values()) {
            val aborts = AtomicInteger()
            val inTransport = CountDownLatch(1)
            val transport =
                FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ ->
                    CompletableFuture<Response>().also { inTransport.countDown() }
                }
            val pool = Executors.newSingleThreadExecutor()
            try {
                val pipeline =
                    slots.builder(transport)
                        .executor(pool)
                        .onRequest(Position.CALL) { req, call ->
                            call.onAbort { aborts.incrementAndGet() }
                            req
                        }.build()
                val options = RequestOptions.builder().attemptTimeout(Duration.ofMinutes(1)).build()
                val future = pipeline.sendAsync(sampleReq, options)
                assertTrue(inTransport.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
                future.cancel(true)
                assertEquals(1, aborts.get(), "$slots")
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun `an attempt deadline is not in force in a CALL handler, whichever slots are installed`() {
        for (slots in Slots.values()) {
            TestExecutors.forEachDriver { send, driver ->
                val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
                val pipeline =
                    slots.builder(transport)
                        .clock(ManualClock())
                        .defaults(attemptTimeout(Duration.ofMillis(100)))
                        .intercept(Position.CALL) { req, chain ->
                            chain.call.sleep(Duration.ofMillis(300))
                            chain.proceed(req).also { chain.call.sleep(Duration.ofMillis(300)) }
                        }.build()

                val response = send(pipeline, sampleReq)
                assertEquals(Status.OK, response.status, "$slots, $driver")
                assertEquals(1, transport.requestCount, "$slots, $driver")
                response.close()
            }
        }
    }

    @Test
    fun `an attempt deadline bounds the ATTEMPT handlers and the transport, whichever slots are installed`() {
        for (slots in Slots.values()) {
            TestExecutors.forEachDriver { send, driver ->
                val body = CloseCountingResponseBody.ofText("late")
                val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req, body) }
                val pipeline =
                    slots.builder(transport)
                        .clock(ManualClock())
                        .defaults(attemptTimeout(Duration.ofMillis(100)))
                        .onResponse(Position.ATTEMPT) { response, call ->
                            call.sleep(Duration.ofMillis(300))
                            response
                        }.build()

                val failure = assertFailsWith<IOException>("$slots, $driver") { send(pipeline, sampleReq) }
                assertEquals(NetworkException::class, failure::class, "$slots, $driver")
                assertEquals(1, body.closeCount, "$slots, $driver")
            }
        }
    }

    @Test
    fun `each redirect hop gets an attempt deadline of its own when no Retry is installed`() {
        TestExecutors.forEachDriver { send, driver ->
            val remaining = ArrayList<Duration?>()
            val clock = ManualClock()
            val transport =
                FakeHttpTransport()
                    .enqueueSync { req, call ->
                        remaining.add(call.remainingTime())
                        clock.advance(Duration.ofMillis(80))
                        TestExecutors.okResponse(req).newBuilder()
                            .status(Status.FOUND)
                            .addHeader("Location", "https://api.example/next")
                            .build()
                    }.enqueueSync { req, call ->
                        remaining.add(call.remainingTime())
                        TestExecutors.okResponse(req)
                    }
            val pipeline =
                Slots.REDIRECT_ONLY.builder(transport)
                    .clock(clock)
                    .defaults(attemptTimeout(Duration.ofMillis(100)))
                    .build()
            send(pipeline, sampleReq).close()
            assertEquals(listOf<Duration?>(Duration.ofMillis(100), Duration.ofMillis(100)), remaining, driver)
        }
    }

    private fun attemptTimeout(duration: Duration): RequestOptions =
        RequestOptions.builder().attemptTimeout(duration).maxRetries(0).build()

    private companion object {
        const val FAILSAFE_SECONDS = 30L
        const val MAX_ROUNDS = 4
        val DIRECT = Executor { it.run() }
    }
}
