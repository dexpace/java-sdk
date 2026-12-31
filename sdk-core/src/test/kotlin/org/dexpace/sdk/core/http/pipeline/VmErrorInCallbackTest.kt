/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.junit.jupiter.api.Timeout
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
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
