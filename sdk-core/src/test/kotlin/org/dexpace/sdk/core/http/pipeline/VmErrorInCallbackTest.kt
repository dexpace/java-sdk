/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.auth.TokenRequest
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.pagination.AsyncPaginator
import org.dexpace.sdk.core.pagination.Page
import org.dexpace.sdk.core.pagination.PaginationStrategy
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.junit.jupiter.api.Timeout
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@Timeout(30)
class VmErrorInCallbackTest {
    private val sampleReq = Request.get("https://api.example.com/vm-callback")

    @Test
    fun `StageLeaf accept reports VirtualMachineError from dispatch to worker thread uncaught handler`() {
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val workerPool =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "stage-leaf-dispatch-vm").apply {
                    uncaughtExceptionHandler =
                        Thread.UncaughtExceptionHandler { _, e ->
                            reported.set(e)
                            reportedLatch.countDown()
                        }
                }
            }
        try {
            val vme = OutOfMemoryError("stage-leaf dispatch oom")
            val stage = CompletableFuture<Response>()
            val transport = asyncTransport { _, _ -> stage }
            val submits = AtomicInteger(0)
            val executor =
                Executor { task ->
                    if (submits.incrementAndGet() == 1) {
                        task.run()
                    } else {
                        throw vme
                    }
                }
            val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).executor(executor).build()
            val callFuture = pipeline.sendAsync(sampleReq)

            workerPool.execute { stage.complete(TestExecutors.okResponse(sampleReq)) }

            assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "uncaught handler must be called")
            assertSame(vme, reported.get())
            val failure = assertFailsWith<ExecutionException> { callFuture.get(5, TimeUnit.SECONDS) }
            assertSame(vme, failure.cause)
        } finally {
            workerPool.shutdownNow()
        }
    }

    @Test
    fun `StageLeaf accept reports VirtualMachineError from late response close to worker thread uncaught handler`() {
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val workerPool =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "stage-leaf-close-vm").apply {
                    uncaughtExceptionHandler =
                        Thread.UncaughtExceptionHandler { _, e ->
                            reported.set(e)
                            reportedLatch.countDown()
                        }
                }
            }
        try {
            val vme = OutOfMemoryError("late close oom")
            val stage = CompletableFuture<Response>()
            val transport = asyncTransport { _, _ -> stage }
            val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).executor(Runnable::run).build()
            val callFuture = pipeline.sendAsync(sampleReq)
            callFuture.cancel(true)

            val lateResponse =
                Response.builder()
                    .request(sampleReq)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .body(
                        object : ResponseBody() {
                            override fun mediaType(): MediaType? = null

                            override fun contentLength(): Long = 0L

                            override fun source(): BufferedSource = Io.provider.source(ByteArray(0))

                            override fun close() {
                                throw vme
                            }
                        },
                    )
                    .build()

            workerPool.execute { stage.complete(lateResponse) }

            assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "uncaught handler must be called on late close VME")
            assertSame(vme, reported.get())
        } finally {
            workerPool.shutdownNow()
        }
    }

    @Test
    fun `LeafTimerTask run reports VirtualMachineError on deadline timer to scheduler uncaught handler`() {
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val scheduler =
            ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "leaf-deadline-timer-vm").apply {
                    uncaughtExceptionHandler =
                        Thread.UncaughtExceptionHandler { _, e ->
                            reported.set(e)
                            reportedLatch.countDown()
                        }
                }
            }
        try {
            val vme = OutOfMemoryError("deadline timer dispatch oom")
            val stage = CompletableFuture<Response>()
            val transport = asyncTransport { _, _ -> stage }
            val submits = AtomicInteger(0)
            val executor =
                Executor { task ->
                    if (submits.incrementAndGet() == 1) {
                        task.run()
                    } else {
                        throw vme
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .executor(executor)
                    .scheduler(scheduler)
                    .build()
            val opts = RequestOptions.builder().attemptTimeout(Duration.ofMillis(20)).build()
            val callFuture = pipeline.sendAsync(sampleReq, opts)

            assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "deadline timer uncaught handler must be called")
            assertSame(vme, reported.get())
            val failure = assertFailsWith<ExecutionException> { callFuture.get(5, TimeUnit.SECONDS) }
            assertSame(vme, failure.cause)
        } finally {
            scheduler.shutdownNow()
        }
    }

    @Test
    fun `LeafTimerTask run reports VirtualMachineError on delay timer to scheduler uncaught handler`() {
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val scheduler =
            ScheduledThreadPoolExecutor(1) { runnable ->
                Thread(runnable, "leaf-delay-timer-vm").apply {
                    uncaughtExceptionHandler =
                        Thread.UncaughtExceptionHandler { _, e ->
                            reported.set(e)
                            reportedLatch.countDown()
                        }
                }
            }
        try {
            val vme = OutOfMemoryError("delay timer dispatch oom")
            val transport =
                asyncTransport { req, _ ->
                    CompletableFuture.completedFuture(
                        Response.builder()
                            .request(req)
                            .status(Status.SERVICE_UNAVAILABLE)
                            .protocol(Protocol.HTTP_1_1)
                            .build(),
                    )
                }
            val submits = AtomicInteger(0)
            val executor =
                Executor { task ->
                    if (submits.incrementAndGet() == 1) {
                        task.run()
                    } else {
                        throw vme
                    }
                }
            val retry = Retry.builder().maxRetries(1).fixedDelay(Duration.ofMillis(20)).build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(retry)
                    .executor(executor)
                    .scheduler(scheduler)
                    .build()
            val callFuture = pipeline.sendAsync(sampleReq)

            assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "delay timer uncaught handler must be called")
            assertSame(vme, reported.get())
            val failure = assertFailsWith<ExecutionException> { callFuture.get(5, TimeUnit.SECONDS) }
            assertSame(vme, failure.cause)
        } finally {
            scheduler.shutdownNow()
        }
    }

    @Test
    fun `sendAsyncWithHandler rethrows synchronously on caller thread without double-reporting`() {
        val vme = OutOfMemoryError("sync handler attach oom")
        val sender =
            object : Sender {
                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response = error("unused")

                override fun sendAsync(
                    request: Request,
                    options: RequestOptions,
                    executor: Executor,
                ): CompletableFuture<Response> = CompletableFuture.completedFuture(TestExecutors.okResponse(request))
            }
        val caller = Thread.currentThread()
        val previous = caller.uncaughtExceptionHandler
        val reported = AtomicReference<Throwable?>()
        caller.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> reported.set(e) }
        try {
            val thrown =
                assertFailsWith<OutOfMemoryError> {
                    sender.sendAsync(
                        sampleReq,
                        ResponseHandler { "ok" },
                        RequestOptions.EMPTY,
                        Executor { throw vme },
                    )
                }
            assertSame(vme, thrown)
            assertNull(reported.get(), "synchronous caller-thread rethrow must not double-report")
        } finally {
            caller.uncaughtExceptionHandler = previous
        }
    }

    @Test
    fun `sendAsyncWithHandler reports VirtualMachineError when completed on another thread after return`() {
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val workerPool =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "handler-other-thread-after").apply {
                    uncaughtExceptionHandler =
                        Thread.UncaughtExceptionHandler { _, e ->
                            reported.set(e)
                            reportedLatch.countDown()
                        }
                }
            }
        try {
            val vme = OutOfMemoryError("other thread after return oom")
            val inner = CompletableFuture<Response>()
            val sender =
                object : Sender {
                    override fun send(
                        request: Request,
                        options: RequestOptions,
                    ): Response = error("unused")

                    override fun sendAsync(
                        request: Request,
                        options: RequestOptions,
                        executor: Executor,
                    ): CompletableFuture<Response> = inner
                }
            val outer =
                sender.sendAsync(
                    sampleReq,
                    ResponseHandler { "ok" },
                    RequestOptions.EMPTY,
                    Executor { throw vme },
                )

            workerPool.execute { inner.complete(TestExecutors.okResponse(sampleReq)) }

            assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "uncaught handler must be called")
            assertSame(vme, reported.get())
            val failure = assertFailsWith<ExecutionException> { outer.get(5, TimeUnit.SECONDS) }
            assertSame(vme, failure.cause)
        } finally {
            workerPool.shutdownNow()
        }
    }

    @Test
    fun `sendAsyncWithHandler reports VirtualMachineError when completed on another thread before sendAsync returns`() {
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val workerPool =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "handler-other-thread-before").apply {
                    uncaughtExceptionHandler =
                        Thread.UncaughtExceptionHandler { _, e ->
                            reported.set(e)
                            reportedLatch.countDown()
                        }
                }
            }
        try {
            val vme = OutOfMemoryError("other thread before return oom")
            val completionDone = CountDownLatch(1)
            val inner =
                object : CompletableFuture<Response>() {
                    override fun whenComplete(
                        action: java.util.function.BiConsumer<in Response, in Throwable>,
                    ): CompletableFuture<Response> {
                        val stage = super.whenComplete(action)
                        // Complete on another thread while sendAsync is still on the caller's stack.
                        workerPool.execute {
                            try {
                                complete(TestExecutors.okResponse(sampleReq))
                            } finally {
                                completionDone.countDown()
                            }
                        }
                        assertTrue(completionDone.await(5, TimeUnit.SECONDS))
                        return stage
                    }
                }
            val sender =
                object : Sender {
                    override fun send(
                        request: Request,
                        options: RequestOptions,
                    ): Response = error("unused")

                    override fun sendAsync(
                        request: Request,
                        options: RequestOptions,
                        executor: Executor,
                    ): CompletableFuture<Response> = inner
                }
            val outer =
                sender.sendAsync(
                    sampleReq,
                    ResponseHandler { "ok" },
                    RequestOptions.EMPTY,
                    Executor { throw vme },
                )

            assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "uncaught handler on worker thread must be called")
            assertSame(vme, reported.get())
            val failure = assertFailsWith<ExecutionException> { outer.get(5, TimeUnit.SECONDS) }
            assertSame(vme, failure.cause)
        } finally {
            workerPool.shutdownNow()
        }
    }

    @Test
    fun `sendAsyncWithHandler reports VirtualMachineError when completed on caller thread after sendAsync returns`() {
        val vme = OutOfMemoryError("caller thread after return oom")
        val inner = CompletableFuture<Response>()
        val sender =
            object : Sender {
                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response = error("unused")

                override fun sendAsync(
                    request: Request,
                    options: RequestOptions,
                    executor: Executor,
                ): CompletableFuture<Response> = inner
            }
        val outer =
            sender.sendAsync(
                sampleReq,
                ResponseHandler { "ok" },
                RequestOptions.EMPTY,
                Executor { throw vme },
            )

        val caller = Thread.currentThread()
        val previous = caller.uncaughtExceptionHandler
        val reported = AtomicReference<Throwable?>()
        caller.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> reported.set(e) }
        try {
            inner.complete(TestExecutors.okResponse(sampleReq))
        } finally {
            caller.uncaughtExceptionHandler = previous
        }

        assertSame(vme, reported.get(), "caller-thread completion after sendAsync returned must report via handler")
        val failure = assertFailsWith<ExecutionException> { outer.get(5, TimeUnit.SECONDS) }
        assertSame(vme, failure.cause)
    }

    @Test
    fun `AsyncPaginator step completion reports VirtualMachineError to worker thread uncaught handler`() {
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val workerPool =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "paginator-step-vm").apply {
                    uncaughtExceptionHandler =
                        Thread.UncaughtExceptionHandler { _, e ->
                            reported.set(e)
                            reportedLatch.countDown()
                        }
                }
            }
        try {
            val vme = OutOfMemoryError("paginator step re-dispatch oom")
            val pageFuture = CompletableFuture<Response>()
            val sender =
                object : Sender {
                    override fun send(
                        request: Request,
                        options: RequestOptions,
                    ): Response = error("unused")

                    override fun sendAsync(
                        request: Request,
                        options: RequestOptions,
                        executor: Executor,
                    ): CompletableFuture<Response> = pageFuture
                }
            val dispatches = AtomicInteger(0)
            val paginator =
                AsyncPaginator(
                    sender = sender,
                    initialRequest = sampleReq,
                    strategy = PaginationStrategy { response, _ -> Page(response, listOf("item"), nextRequest = null) },
                    executor =
                        Executor { task ->
                            if (dispatches.incrementAndGet() == 1) {
                                task.run()
                            } else {
                                throw vme
                            }
                        },
                )
            val walkFuture = paginator.collectAllAsync()

            workerPool.execute { pageFuture.complete(TestExecutors.okResponse(sampleReq)) }

            assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "paginator worker uncaught handler must be called")
            assertSame(vme, reported.get())
            val failure = assertFailsWith<ExecutionException> { walkFuture.get(5, TimeUnit.SECONDS) }
            assertSame(vme, failure.cause)
        } finally {
            workerPool.shutdownNow()
        }
    }

    @Test
    fun `BearerTokenCache attachAsyncTokenStage reports VirtualMachineError to worker thread uncaught handler`() {
        val vme = OutOfMemoryError("bearer token stage oom")
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val stageFuture = CompletableFuture<BearerToken>()
        val failNow = AtomicBoolean(false)
        val flakyClock = testClock { if (failNow.get()) throw vme else Instant.EPOCH }
        val credential =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("unused")

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> = stageFuture
            }
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .clock(flakyClock)
                .executor(Executor(Runnable::run))
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()
        val call =
            Call(
                id = 6021L,
                options = RequestOptions.EMPTY,
                clock = flakyClock,
                plan = pipeline.plan,
                initialRequest = sampleReq,
            ).apply { markAsync() }
        val waiter = bearer.authenticateAsync(sampleReq, call, emptyList()).toCompletableFuture()

        failNow.set(true)
        val worker =
            Thread(
                { stageFuture.complete(BearerToken("tok", Instant.parse("2030-01-01T00:00:00Z"))) },
                "bearer-stage-vm",
            ).apply {
                uncaughtExceptionHandler =
                    Thread.UncaughtExceptionHandler { _, e ->
                        reported.set(e)
                        reportedLatch.countDown()
                    }
            }
        worker.start()
        worker.join(5_000)

        assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "token stage uncaught handler must be called")
        assertSame(vme, reported.get())
        val failure = assertFailsWith<ExecutionException> { waiter.get(5, TimeUnit.SECONDS) }
        assertSame(vme, failure.cause)
    }

    @Test
    fun `BearerTokenCache attachAsyncListener reports VirtualMachineError to runner thread uncaught handler`() {
        val vme = OutOfMemoryError("bearer listener oom")
        val reported = AtomicReference<Throwable?>()
        val reportedLatch = CountDownLatch(1)
        val fetchEntered = CountDownLatch(1)
        val failNow = AtomicBoolean(false)
        val flakyClock = testClock { if (failNow.get()) throw vme else Instant.EPOCH }
        val credential =
            TokenCredential { _, _ ->
                fetchEntered.countDown()
                Thread.sleep(TimeUnit.SECONDS.toMillis(5))
                BearerToken("tok", null)
            }
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val auth =
            Auth.builder()
                .addAuthenticator(bearer)
                .defaultSecurity(SecurityRequirement.of("oauth"))
                .build()
        val runnerPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) })
                .clock(ManualClock(Instant.EPOCH))
                .install(auth)
                .build()
        val waiterPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) })
                .clock(flakyClock)
                .executor(Executor(Runnable::run))
                .install(auth)
                .build()

        val runnerThread =
            Thread(
                { runCatching { runnerPipeline.send(sampleReq).close() } },
                "bearer-listener-runner-vm",
            ).apply {
                uncaughtExceptionHandler =
                    Thread.UncaughtExceptionHandler { _, e ->
                        reported.set(e)
                        reportedLatch.countDown()
                    }
            }
        runnerThread.start()
        assertTrue(fetchEntered.await(5, TimeUnit.SECONDS))

        val waiterCall =
            Call(
                id = 6022L,
                options = RequestOptions.EMPTY,
                clock = flakyClock,
                plan = waiterPipeline.plan,
                initialRequest = sampleReq,
            ).apply { markAsync() }
        val waiter = bearer.authenticateAsync(sampleReq, waiterCall, emptyList()).toCompletableFuture()
        assertEquals(2, bearer.activeWaiterCount(emptyList()))

        failNow.set(true)
        runnerThread.interrupt()
        runnerThread.join(5_000)

        assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "runner uncaught handler must be called")
        assertSame(vme, reported.get())
        val failure = assertFailsWith<ExecutionException> { waiter.get(5, TimeUnit.SECONDS) }
        assertSame(vme, failure.cause)
    }

    private fun testClock(nowFn: () -> Instant): Clock =
        object : Clock {
            override fun now(): Instant = nowFn()

            override fun nanoTime(): Long = System.nanoTime()

            override fun sleep(duration: Duration) {
                Clock.SYSTEM.sleep(duration)
            }
        }

    private fun asyncTransport(fn: (Request, Call) -> CompletionStage<Response>): HttpTransport =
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
}
