/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.ForkTask
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Timeout(30)
class ForkDeadlineTest {
    private val sampleReq = Request.get("https://api.example.com/resource")
    private val sideReq = Request.get("https://api.example.com/side")

    @Test
    fun `CALL fork sleeps its full duration across an attempt timeout and retry (blocking and async)`() {
        for (async in listOf(false, true)) {
            verifyCallForkOutlivesAttemptTimeout(async)
        }
    }

    private fun verifyCallForkOutlivesAttemptTimeout(async: Boolean) {
        withPools { pool, scheduler ->
            val forkResult = AtomicReference<CompletableFuture<String>>()
            val forkStarted = CountDownLatch(1)
            val attempt1TimedOut = CountDownLatch(1)
            val attempts = AtomicInteger(0)
            val transport =
                attempt1TimingOutTransport(
                    async = async,
                    attempts = attempts,
                    beforeAttempt1Wait = { assertTrue(forkStarted.await(5, TimeUnit.SECONDS)) },
                    onAttempt1Timeout = { attempt1TimedOut.countDown() },
                )
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(10)).build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .executor(pool)
                    .scheduler(scheduler)
                    .intercept(Position.CALL) { req, chain ->
                        val forked =
                            chain.call.fork {
                                forkStarted.countDown()
                                chain.call.sleep(Duration.ofMillis(200))
                                "fork-ok"
                            }
                        forkResult.set(forked)
                        val response = chain.proceed(req)
                        assertEquals("fork-ok", chain.call.await(forked))
                        response
                    }
                    .build()
            val opts =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(5))
                    .attemptTimeout(Duration.ofMillis(80))
                    .build()
            sendMode(pipeline, sampleReq, opts, async).use { assertEquals(Status.OK, it.status) }
            assertTrue(attempt1TimedOut.await(5, TimeUnit.SECONDS), "async=$async: attempt 1 must time out")
            assertEquals(2, attempts.get(), "async=$async: must retry into attempt 2")
            assertEquals("fork-ok", forkResult.get().get(5, TimeUnit.SECONDS), "async=$async")
        }
    }

    @Test
    fun `ATTEMPT interceptor fork ends with its attempt (blocking and async)`() {
        for (async in listOf(false, true)) {
            withPools { pool, scheduler ->
                val attempt1ForkFailure = AtomicReference<Throwable>()
                val forkFinished = CountDownLatch(1)
                val attempts = AtomicInteger(0)
                val transport = attempt1TimingOutTransport(async = async, attempts = attempts)
                val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(10)).build()
                val pipeline =
                    HttpPipeline.builder(transport)
                        .remove(Retry.ID)
                        .install(retry)
                        .executor(pool)
                        .scheduler(scheduler)
                        .intercept(Position.ATTEMPT) { req, chain ->
                            if (chain.call.attempt == 1) {
                                chain.call.fork {
                                    try {
                                        chain.call.sleep(Duration.ofSeconds(5))
                                    } catch (t: Throwable) {
                                        attempt1ForkFailure.set(t)
                                        throw t
                                    } finally {
                                        forkFinished.countDown()
                                    }
                                }
                            }
                            chain.proceed(req)
                        }
                        .build()
                val opts =
                    RequestOptions.builder()
                        .timeout(Duration.ofSeconds(5))
                        .attemptTimeout(Duration.ofMillis(80))
                        .build()
                sendMode(pipeline, sampleReq, opts, async).use { assertEquals(Status.OK, it.status) }
                assertTrue(forkFinished.await(5, TimeUnit.SECONDS), "async=$async: ATTEMPT interceptor fork must end")
                assertIs<IOException>(attempt1ForkFailure.get(), "async=$async")
            }
        }
    }

    @Test
    fun `ATTEMPT hook stepping and delayed-start forks both end at attempt 1 deadline`() {
        for (async in listOf(false, true)) {
            verifyAttemptHookForksKeepAttempt1Deadline(async)
        }
    }

    private fun verifyAttemptHookForksKeepAttempt1Deadline(async: Boolean) {
        withPools { pool, scheduler ->
            val steppingForkFuture = AtomicReference<CompletableFuture<String>>()
            val delayedStartForkFuture = AtomicReference<CompletableFuture<String>>()
            val delayedForkRan = CountDownLatch(1)
            val delayedQueuedTask = AtomicReference<Runnable>()
            val steppingStarted = CountDownLatch(1)
            val forkSubmits = AtomicInteger(0)
            val busyExecutor =
                Executor { task ->
                    if (task is ForkTask<*> && forkSubmits.incrementAndGet() == 2) {
                        delayedQueuedTask.set(task)
                    } else {
                        pool.execute(task)
                    }
                }
            val transport =
                attempt1TimingOutTransport(
                    async = async,
                    attempts = AtomicInteger(0),
                    beforeAttempt1Wait = { assertTrue(steppingStarted.await(5, TimeUnit.SECONDS)) },
                    onAttempt2 = { call ->
                        pool.execute(checkNotNull(delayedQueuedTask.get()))
                        assertTrue(delayedForkRan.await(5, TimeUnit.SECONDS))
                        if (async) Thread.sleep(20) else call.sleep(Duration.ofMillis(20))
                    },
                )
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(20)).build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .executor(busyExecutor)
                    .scheduler(scheduler)
                    .onRequest(Position.ATTEMPT) { req, call ->
                        if (call.attempt == 1) {
                            steppingForkFuture.set(
                                call.fork {
                                    steppingStarted.countDown()
                                    repeat(30) { call.sleep(Duration.ofMillis(15)) }
                                    "should-not-finish"
                                },
                            )
                            delayedStartForkFuture.set(
                                call.fork {
                                    try {
                                        call.sleep(Duration.ofMillis(20))
                                        "should-not-finish"
                                    } finally {
                                        delayedForkRan.countDown()
                                    }
                                },
                            )
                        }
                        req
                    }
                    .build()
            val opts =
                RequestOptions.builder().timeout(Duration.ofSeconds(5)).attemptTimeout(Duration.ofMillis(120)).build()
            sendMode(pipeline, sampleReq, opts, async).use { assertEquals(Status.OK, it.status) }
            val stepFail = assertFailsWith<ExecutionException> { steppingForkFuture.get().get(5, TimeUnit.SECONDS) }
            assertIs<NetworkException>(stepFail.cause, "async=$async")
            val delayFail =
                assertFailsWith<ExecutionException> { delayedStartForkFuture.get().get(5, TimeUnit.SECONDS) }
            assertIs<NetworkException>(delayFail.cause, "async=$async")
        }
    }

    @Test
    fun `inline-claimed CALL fork obeys waiter deadline and stays failed for later attempts`() {
        for (async in listOf(false, true)) {
            verifyInlineClaimedCallFork(async)
        }
    }

    private fun verifyInlineClaimedCallFork(async: Boolean) {
        withPools { pool, scheduler ->
            val forkedRef = AtomicReference<CompletableFuture<String>>()
            val attempt2SawFailure = AtomicBoolean(false)
            val attempts = AtomicInteger(0)
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    attempts.incrementAndGet()
                    TestExecutors.okResponse(req)
                }
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(10)).build()
            val heldForks = CopyOnWriteArrayList<Runnable>()
            val executor =
                Executor { task ->
                    if (task is ForkTask<*>) heldForks.add(task) else pool.execute(task)
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .executor(executor)
                    .scheduler(scheduler)
                    .onRequest(Position.CALL) { req, call ->
                        forkedRef.set(
                            call.fork {
                                call.sleep(Duration.ofSeconds(5))
                                "never"
                            },
                        )
                        req
                    }
                    .onRequest(Position.ATTEMPT) { req, call ->
                        val forked = checkNotNull(forkedRef.get())
                        if (call.attempt == 1) {
                            call.await(forked)
                        } else {
                            val ex = assertFailsWith<NetworkException> { call.await(forked) }
                            assertTrue(ex.message.orEmpty().contains("Attempt deadline"), "got: ${ex.message}")
                            attempt2SawFailure.set(true)
                        }
                        req
                    }
                    .build()
            val opts =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(5))
                    .attemptTimeout(Duration.ofMillis(60))
                    .build()
            sendMode(pipeline, sampleReq, opts, async).use { assertEquals(Status.OK, it.status) }
            assertTrue(attempt2SawFailure.get(), "async=$async: attempt 2 must see inline-claimed failure")
            assertEquals(1, attempts.get(), "async=$async: attempt 1 failed before transport")
        }
    }

    @Test
    fun `CALL fork won by latched executor thread does not inherit waiter deadline`() {
        for (async in listOf(false, true)) {
            verifyExecutorWonCallFork(async)
        }
    }

    private fun verifyExecutorWonCallFork(async: Boolean) {
        withPools { pool, scheduler ->
            val forkedRef = AtomicReference<CompletableFuture<String>>()
            val executorEntered = CountDownLatch(1)
            val waiterTimedOut = CountDownLatch(1)
            val attempt2Result = AtomicReference<String>()
            val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(10)).build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .executor(pool)
                    .scheduler(scheduler)
                    .onRequest(Position.CALL) { req, call ->
                        forkedRef.set(
                            call.fork {
                                executorEntered.countDown()
                                assertTrue(waiterTimedOut.await(5, TimeUnit.SECONDS))
                                call.sleep(Duration.ofMillis(30))
                                "executor-won"
                            },
                        )
                        req
                    }
                    .onRequest(Position.ATTEMPT) { req, call ->
                        val forked = checkNotNull(forkedRef.get())
                        if (call.attempt == 1) {
                            assertTrue(executorEntered.await(5, TimeUnit.SECONDS))
                            try {
                                call.await(forked)
                            } catch (e: NetworkException) {
                                waiterTimedOut.countDown()
                                throw e
                            }
                        } else {
                            attempt2Result.set(call.await(forked))
                        }
                        req
                    }
                    .build()
            val opts =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(5))
                    .attemptTimeout(Duration.ofMillis(60))
                    .build()
            sendMode(pipeline, sampleReq, opts, async).use { assertEquals(Status.OK, it.status) }
            assertEquals("executor-won", attempt2Result.get(), "async=$async")
        }
    }

    @Test
    fun `side call from CALL fork lives past attempt 1 timeout while side call from ATTEMPT fork does not`() {
        for (async in listOf(false, true)) {
            verifySideCallsFromForks(async)
        }
    }

    private fun verifySideCallsFromForks(async: Boolean) {
        withPools { pool, scheduler ->
            val sideStarted = CountDownLatch(1)
            val attempt1TimedOut = CountDownLatch(1)
            val sideOutcome = AtomicReference<Status>()
            val attemptSideFailure = AtomicReference<Throwable>()
            val mainAttempts = AtomicInteger(0)
            val transport =
                object : HttpTransport {
                    override fun isNonBlocking(): Boolean = async

                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        if (request.url == sideReq.url) {
                            sideStarted.countDown()
                            call.sleep(Duration.ofMillis(160))
                            return TestExecutors.okResponse(request)
                        }
                        if (mainAttempts.incrementAndGet() == 1) {
                            assertTrue(sideStarted.await(5, TimeUnit.SECONDS))
                            try {
                                call.sleep(Duration.ofSeconds(5))
                            } catch (e: NetworkException) {
                                attempt1TimedOut.countDown()
                                throw e
                            }
                        }
                        return TestExecutors.okResponse(request)
                    }

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> {
                        if (request.url == sideReq.url) {
                            return CompletableFuture.completedFuture(execute(request, call))
                        }
                        if (mainAttempts.incrementAndGet() == 1) {
                            assertTrue(sideStarted.await(5, TimeUnit.SECONDS))
                            val pending = CompletableFuture<Response>()
                            call.onAbort {
                                attempt1TimedOut.countDown()
                                pending.completeExceptionally(NetworkException("aborted"))
                            }
                            return pending
                        }
                        return CompletableFuture.completedFuture(TestExecutors.okResponse(request))
                    }
                }
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(10)).build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .executor(pool)
                    .scheduler(scheduler)
                    .intercept(Position.CALL) { req, chain ->
                        val sideFork = chain.call.fork { chain.call.sendSubrequest(sideReq).use { it.status } }
                        val response = chain.proceed(req)
                        sideOutcome.set(chain.call.await(sideFork))
                        response
                    }
                    .onRequest(Position.ATTEMPT) { req, call ->
                        if (call.attempt == 1) {
                            call.fork {
                                runCatching { call.sendSubrequest(sideReq).close() }
                                    .onFailure { attemptSideFailure.set(it) }
                            }
                        }
                        req
                    }
                    .build()
            val opts =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(5))
                    .attemptTimeout(Duration.ofMillis(60))
                    .build()
            sendMode(pipeline, sampleReq, opts, async).use { assertEquals(Status.OK, it.status) }
            assertTrue(attempt1TimedOut.await(5, TimeUnit.SECONDS), "async=$async")
            assertEquals(Status.OK, sideOutcome.get(), "async=$async: CALL fork side call must survive")
            assertIs<IOException>(attemptSideFailure.get(), "async=$async: ATTEMPT fork side call must end")
        }
    }

    @Test
    fun `blocking asTransport from CALL fork lives past attempt 1 timeout`() {
        for (outerAsync in listOf(false, true)) {
            withPools { pool, scheduler ->
                val nestedStarted = CountDownLatch(1)
                val nestedTransport =
                    FakeHttpTransport().respond { req, call ->
                        nestedStarted.countDown()
                        call.sleep(Duration.ofMillis(160))
                        TestExecutors.okResponse(req)
                    }
                val nestedAsTransport = HttpPipeline.builder(nestedTransport).remove(Retry.ID).build().asTransport()
                val mainAttempts = AtomicInteger(0)
                val mainTransport =
                    attempt1TimingOutTransport(
                        async = outerAsync,
                        attempts = mainAttempts,
                        beforeAttempt1Wait = { assertTrue(nestedStarted.await(5, TimeUnit.SECONDS)) },
                    )
                val nestedStatus = AtomicReference<Status>()
                val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(10)).build()
                val outer =
                    HttpPipeline.builder(mainTransport)
                        .remove(Retry.ID)
                        .install(retry)
                        .executor(pool)
                        .scheduler(scheduler)
                        .intercept(Position.CALL) { req, chain ->
                            val forked =
                                chain.call.fork {
                                    nestedAsTransport.execute(sideReq, chain.call).use { it.status }
                                }
                            val resp = chain.proceed(req)
                            nestedStatus.set(chain.call.await(forked))
                            resp
                        }
                        .build()
                val opts =
                    RequestOptions.builder()
                        .timeout(Duration.ofSeconds(5))
                        .attemptTimeout(Duration.ofMillis(60))
                        .build()
                sendMode(outer, sampleReq, opts, outerAsync).use { assertEquals(Status.OK, it.status) }
                assertEquals(Status.OK, nestedStatus.get(), "outerAsync=$outerAsync: blocking asTransport must survive")
            }
        }
    }

    @Test
    fun `async asTransport from CALL fork aborts with running attempt per documented limit`() {
        withPools { pool, scheduler ->
            val nestedStarted = CountDownLatch(1)
            val attempt1Started = CountDownLatch(1)
            val nestedTransport =
                asyncOnlyTransport { _, call ->
                    nestedStarted.countDown()
                    val pending = CompletableFuture<Response>()
                    call.onAbort { pending.completeExceptionally(NetworkException("nested aborted")) }
                    pending
                }
            val nestedAsTransport =
                HttpPipeline.builder(nestedTransport)
                    .remove(Retry.ID)
                    .executor(pool)
                    .scheduler(scheduler)
                    .build()
                    .asTransport()
            val mainAttempts = AtomicInteger(0)
            val mainTransport =
                asyncOnlyTransport { req, call ->
                    if (mainAttempts.incrementAndGet() == 1) {
                        attempt1Started.countDown()
                        assertTrue(nestedStarted.await(5, TimeUnit.SECONDS))
                        val pending = CompletableFuture<Response>()
                        call.onAbort { pending.completeExceptionally(NetworkException("attempt 1 aborted")) }
                        pending
                    } else {
                        CompletableFuture.completedFuture(TestExecutors.okResponse(req))
                    }
                }
            val asyncNestedFailure = AtomicReference<Throwable>()
            val asyncForkRef = AtomicReference<CompletableFuture<Unit>>()
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(10)).build()
            val outer =
                HttpPipeline.builder(mainTransport)
                    .remove(Retry.ID)
                    .install(retry)
                    .executor(pool)
                    .scheduler(scheduler)
                    .onRequest(Position.CALL) { req, call ->
                        asyncForkRef.set(
                            call.fork {
                                assertTrue(attempt1Started.await(5, TimeUnit.SECONDS))
                                val stage = checkNotNull(nestedAsTransport.executeAsync(sideReq, call))
                                runCatching { call.await(stage.toCompletableFuture()).close() }
                                    .onFailure { asyncNestedFailure.set(it) }
                                Unit
                            },
                        )
                        req
                    }
                    .onResponse(Position.CALL) { resp, call ->
                        call.await(checkNotNull(asyncForkRef.get()))
                        resp
                    }
                    .build()
            val opts =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(5))
                    .attemptTimeout(Duration.ofMillis(60))
                    .build()
            outer.sendAsync(sampleReq, opts).get(5, TimeUnit.SECONDS).use { assertEquals(Status.OK, it.status) }
            assertNotNull(asyncNestedFailure.get(), "async asTransport from CALL fork aborts with running attempt")
        }
    }

    @Test
    fun `caller-runs executor resuming attempt 2 inside CALL fork allows Chain proceed`() {
        val forkPool = Executors.newSingleThreadExecutor()
        try {
            val clock = ManualClock()
            val manualScheduler = ManualScheduler(clock)
            val backoffScheduled = CountDownLatch(1)
            val scheduler = signalingScheduler(manualScheduler, Duration.ofMillis(25), backoffScheduled)
            val attempt2ProceedError = AtomicReference<Throwable?>()
            val attempts = AtomicInteger(0)
            val executor = callerRunsExceptForks(forkPool)
            val transport = failFirstAttemptTransport(attempts)
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(25)).build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .clock(clock)
                    .executor(executor)
                    .scheduler(scheduler)
                    .onRequest(Position.CALL) { req, call ->
                        call.fork {
                            assertTrue(backoffScheduled.await(5, TimeUnit.SECONDS))
                            clock.advance(Duration.ofMillis(25))
                            manualScheduler.runAll()
                        }
                        req
                    }
                    .intercept(Position.ATTEMPT) { req, chain ->
                        runCatching { chain.proceed(req) }
                            .onFailure { if (chain.call.attempt == 2) attempt2ProceedError.set(it) }
                            .getOrThrow()
                    }
                    .build()
            pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).use { assertEquals(Status.OK, it.status) }
            assertNull(attempt2ProceedError.get(), "attempt 2 resumed inside fork must allow Chain.proceed")
            assertEquals(2, attempts.get())
        } finally {
            forkPool.shutdownNow()
        }
    }

    @Test
    fun `caller-runs executor resuming attempt 2 inside attempt 1 fork sees attempt 2 deadline`() {
        val forkPool = Executors.newSingleThreadExecutor()
        try {
            val clock = ManualClock()
            val manualScheduler = ManualScheduler(clock)
            val backoffScheduled = CountDownLatch(1)
            val scheduler = signalingScheduler(manualScheduler, Duration.ofMillis(25), backoffScheduled)
            val attempt2Remaining = AtomicReference<Duration?>()
            val attempts = AtomicInteger(0)
            val executor = callerRunsExceptForks(forkPool)
            val transport = failFirstAttemptTransport(attempts)
            val retry = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(25)).build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .clock(clock)
                    .executor(executor)
                    .scheduler(scheduler)
                    .onRequest(Position.ATTEMPT) { req, call ->
                        if (call.attempt == 1) {
                            call.fork {
                                assertTrue(backoffScheduled.await(5, TimeUnit.SECONDS))
                                clock.advance(Duration.ofMillis(200))
                                manualScheduler.runAll()
                            }
                        } else {
                            attempt2Remaining.set(call.remainingTime())
                        }
                        req
                    }
                    .build()
            val opts =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(5))
                    .attemptTimeout(Duration.ofMillis(100))
                    .build()
            pipeline.sendAsync(sampleReq, opts).get(5, TimeUnit.SECONDS).use { assertEquals(Status.OK, it.status) }
            assertEquals(
                Duration.ofMillis(100),
                attempt2Remaining.get(),
                "attempt 2 must see its own fresh deadline, not attempt 1's expired fork deadline",
            )
            assertEquals(2, attempts.get())
        } finally {
            forkPool.shutdownNow()
        }
    }

    private fun withPools(block: (Executor, ScheduledExecutorService) -> Unit) {
        val pool = Executors.newFixedThreadPool(4)
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            block(pool, scheduler)
        } finally {
            pool.shutdownNow()
            scheduler.shutdownNow()
        }
    }

    private fun sendMode(
        pipeline: HttpPipeline,
        request: Request,
        options: RequestOptions,
        async: Boolean,
    ): Response =
        if (async) {
            pipeline.sendAsync(request, options).get(5, TimeUnit.SECONDS)
        } else {
            pipeline.send(request, options)
        }

    private fun attempt1TimingOutTransport(
        async: Boolean,
        attempts: AtomicInteger,
        beforeAttempt1Wait: () -> Unit = {},
        onAttempt1Timeout: () -> Unit = {},
        onAttempt2: (Call) -> Unit = {},
    ): HttpTransport =
        object : HttpTransport {
            override fun isNonBlocking(): Boolean = async

            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                if (attempts.incrementAndGet() == 1) {
                    beforeAttempt1Wait()
                    try {
                        call.sleep(Duration.ofSeconds(5))
                    } catch (e: NetworkException) {
                        onAttempt1Timeout()
                        throw e
                    }
                }
                onAttempt2(call)
                return TestExecutors.okResponse(request)
            }

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response> {
                if (attempts.incrementAndGet() == 1) {
                    beforeAttempt1Wait()
                    val pending = CompletableFuture<Response>()
                    call.onAbort {
                        onAttempt1Timeout()
                        pending.completeExceptionally(NetworkException("aborted"))
                    }
                    return pending
                }
                val future = CompletableFuture<Response>()
                CompletableFuture.runAsync {
                    onAttempt2(call)
                    future.complete(TestExecutors.okResponse(request))
                }
                return future
            }
        }

    private fun asyncOnlyTransport(fn: (Request, Call) -> CompletionStage<Response>): HttpTransport =
        object : HttpTransport {
            override fun isNonBlocking(): Boolean = true

            override fun execute(
                request: Request,
                call: Call,
            ): Response = error("unused")

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response> = fn(request, call)
        }

    private fun failFirstAttemptTransport(attempts: AtomicInteger): HttpTransport =
        FakeHttpTransport().respond { request, _ ->
            if (attempts.incrementAndGet() == 1) {
                throw NetworkException("transient")
            }
            TestExecutors.okResponse(request)
        }

    private fun callerRunsExceptForks(forkPool: Executor): Executor =
        Executor { task ->
            if (task is ForkTask<*>) forkPool.execute(task) else task.run()
        }

    private fun signalingScheduler(
        delegate: ManualScheduler,
        targetDelay: Duration,
        latch: CountDownLatch,
    ): ScheduledExecutorService =
        object : ScheduledExecutorService by delegate {
            override fun schedule(
                command: Runnable,
                delay: Long,
                unit: TimeUnit,
            ): ScheduledFuture<*> {
                val future = delegate.schedule(command, delay, unit)
                if (delay == targetDelay.toNanos()) {
                    latch.countDown()
                }
                return future
            }
        }
}
