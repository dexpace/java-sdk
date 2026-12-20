/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BiConsumer
import kotlin.concurrent.thread
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SenderTest {
    private val sampleReq = Request.builder().method(Method.GET).url(URL("https://api.example/s")).build()

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `sendAsync without an executor throws IllegalStateException synchronously and reaches no transport`() {
        val calls = AtomicInteger(0)
        val sender =
            Sender { req, _ ->
                calls.incrementAndGet()
                okResponse(req)
            }
        assertNull(sender.executor())
        assertFailsWith<IllegalStateException> { sender.sendAsync(sampleReq) }
        assertFailsWith<IllegalStateException> { sender.sendAsync(sampleReq, RequestOptions.EMPTY) }
        assertFailsWith<IllegalStateException> { sender.sendAsync(sampleReq, ResponseHandler.string()) }
        assertFailsWith<IllegalStateException> {
            sender.sendAsync(sampleReq, ResponseHandler.string(), RequestOptions.EMPTY)
        }
        assertEquals(0, calls.get(), "transport must never be called when executor is absent")
    }

    @Test
    fun `Sender of wraps transport and default sendAsync overloads use executor`() {
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val ofSender = Sender.of(transport)
        ofSender.send(sampleReq).use { assertEquals(Status.OK, it.status) }
        assertEquals(1, transport.requestCount)

        val direct = Executor { it.run() }
        val withExec =
            object : Sender {
                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response = okResponse(request)

                override fun executor(): Executor = direct
            }
        withExec.sendAsync(sampleReq).get().use { assertEquals(Status.OK, it.status) }
        assertEquals("ok", withExec.sendAsync(sampleReq, ResponseHandler.string()).get())
        assertEquals("ok", withExec.sendAsync(sampleReq, ResponseHandler.string(), RequestOptions.EMPTY).get())
    }

    @Test
    fun `handler overloads close response on normal return, handler failure, and late arrival after cancel`() {
        val direct = Executor { it.run() }

        // Normal return: handler does NOT close response -> overload closes it once
        val body1 = CloseCountingResponseBody.ofText("hello")
        val s1 = Sender { req, _ -> okResponse(req, body1) }
        val v1 = s1.sendAsync(sampleReq, ResponseHandler { r -> r.status.code }, RequestOptions.EMPTY, direct).get()
        assertEquals(200, v1)
        assertEquals(1, body1.closeCount)

        // Handler throws -> response closed once, future fails with unwrapped cause
        val body2 = CloseCountingResponseBody.ofText("boom")
        val s2 = Sender { req, _ -> okResponse(req, body2) }
        val f2 =
            s2.sendAsync(
                sampleReq,
                ResponseHandler<String> { throw IOException("parse-failed") },
                RequestOptions.EMPTY,
                direct,
            )
        val ex2 = assertFailsWith<ExecutionException> { f2.get() }
        assertIs<IOException>(ex2.cause)
        assertEquals("parse-failed", ex2.cause?.message)
        assertEquals(1, body2.closeCount)

        // Cancelling handler future aborts the underlying call and closes a late response once
        val pool = Executors.newSingleThreadExecutor()
        try {
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val interrupted = AtomicBoolean(false)
            val lateBody = CloseCountingResponseBody.ofText("late")
            val s3 =
                Sender { req, _ ->
                    started.countDown()
                    try {
                        release.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        interrupted.set(true)
                    }
                    okResponse(req, lateBody)
                }
            val f3 =
                s3.sendAsync(
                    sampleReq,
                    ResponseHandler {
                            r ->
                        r.body?.string() ?: ""
                    },
                    RequestOptions.EMPTY,
                    pool,
                )
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertTrue(f3.cancel(false))
            release.countDown()
            // Wait for worker task to finish and discard late response
            val done = CountDownLatch(1)
            pool.execute { done.countDown() }
            assertTrue(done.await(5, TimeUnit.SECONDS))
            assertTrue(interrupted.get(), "cancelling handler future must interrupt underlying send")
            assertEquals(1, lateBody.closeCount, "late response must be closed once")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `default sendAsync cancel and complete interrupt runner and leave pooled thread clean`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            for (action in listOf("cancelFalse", "cancelTrue", "completeValue")) {
                val started = CountDownLatch(1)
                val interrupted = AtomicBoolean(false)
                val lateBody = CloseCountingResponseBody.ofText("late-$action")
                val sender =
                    Sender { req, _ ->
                        started.countDown()
                        try {
                            Thread.sleep(5_000L)
                        } catch (_: InterruptedException) {
                            interrupted.set(true)
                        }
                        okResponse(req, lateBody)
                    }
                val future = sender.sendAsync(sampleReq, RequestOptions.EMPTY, pool)
                assertTrue(started.await(5, TimeUnit.SECONDS))
                when (action) {
                    "cancelFalse" -> assertTrue(future.cancel(false))
                    "cancelTrue" -> assertTrue(future.cancel(true))
                    "completeValue" -> assertTrue(future.complete(okResponse(sampleReq)))
                }
                val nextTaskSawInterrupt = AtomicBoolean(true)
                val probeDone = CountDownLatch(1)
                pool.execute {
                    nextTaskSawInterrupt.set(Thread.currentThread().isInterrupted)
                    probeDone.countDown()
                }
                assertTrue(probeDone.await(5, TimeUnit.SECONDS))
                assertTrue(interrupted.get(), "$action must interrupt blocked runner")
                assertFalse(nextTaskSawInterrupt.get(), "$action must not poison pooled thread")
                assertEquals(1, lateBody.closeCount, "$action must close discarded response once")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `queued cancel skips run, direct executor keeps interrupt, rejected executor fails future`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val blocker = CountDownLatch(1)
            val blockerStarted = CountDownLatch(1)
            pool.execute {
                blockerStarted.countDown()
                blocker.await(5, TimeUnit.SECONDS)
            }
            assertTrue(blockerStarted.await(5, TimeUnit.SECONDS))

            val ran = AtomicBoolean(false)
            val queued =
                Sender { req, _ ->
                    ran.set(true)
                    okResponse(req)
                }.sendAsync(sampleReq, RequestOptions.EMPTY, pool)
            assertTrue(queued.cancel(true))
            blocker.countDown()
            val flush = CountDownLatch(1)
            pool.execute { flush.countDown() }
            assertTrue(flush.await(5, TimeUnit.SECONDS))
            assertFalse(ran.get(), "cancelled queued task must never execute")
        } finally {
            pool.shutdownNow()
        }

        // Direct executor with caller thread already interrupted keeps the interrupt flag (#259)
        val direct = Executor { it.run() }
        val body = CloseCountingResponseBody.ofText("direct")
        Thread.currentThread().interrupt()
        try {
            val resp =
                Sender {
                        req,
                        _,
                    ->
                    okResponse(req, body)
                }.sendAsync(sampleReq, RequestOptions.EMPTY, direct).get()
            assertTrue(Thread.currentThread().isInterrupted, "pre-existing caller interrupt flag must survive")
            assertEquals(0, body.closeCount, "delivered response must remain open for caller")
            resp.close()
            assertEquals(1, body.closeCount)
        } finally {
            Thread.interrupted()
        }

        // Rejected executor completes future exceptionally, never throws synchronously (ASYNC-2, CFG-20)
        val rejecting = Executor { throw RejectedExecutionException("pool closed") }
        val rejectedFuture = Sender { req, _ -> okResponse(req) }.sendAsync(sampleReq, RequestOptions.EMPTY, rejecting)
        val ex = assertFailsWith<ExecutionException> { rejectedFuture.get() }
        assertIs<RejectedExecutionException>(ex.cause)

        // IOException propagates through future
        val ioFuture =
            Sender {
                    _,
                    _,
                ->
                throw InterruptedIOException("aborted")
            }.sendAsync(sampleReq, RequestOptions.EMPTY, direct)
        val ioEx = assertFailsWith<ExecutionException> { ioFuture.get() }
        assertIs<InterruptedIOException>(ioEx.cause)
    }

    @Test
    fun `sendAsync with handler wraps foreign CancellationException as IOException with isCancelled false`() {
        val direct = Executor { it.run() }

        // 1. ResponseHandler throws CancellationException
        val handlerCancel = java.util.concurrent.CancellationException("foreign-handler-cancel")
        val handlerBody = CloseCountingResponseBody.ofText("handler-cancel")
        val handlerFuture =
            Sender { req, _ -> okResponse(req, handlerBody) }
                .sendAsync<String>(
                    sampleReq,
                    ResponseHandler { throw handlerCancel },
                    RequestOptions.EMPTY,
                    direct,
                )
        assertFalse(
            handlerFuture.isCancelled,
            "foreign CancellationException from handler must not mark future cancelled",
        )
        val handlerEx = assertFailsWith<ExecutionException> { handlerFuture.get() }
        assertIs<IOException>(handlerEx.cause)
        assertEquals(handlerCancel, handlerEx.cause?.cause)
        assertEquals(1, handlerBody.closeCount, "response must be closed when handler throws CancellationException")

        // 2. Underlying sendAsync completes with a foreign CancellationException
        val innerCancel = java.util.concurrent.CancellationException("foreign-inner-cancel")
        val customSender =
            object : Sender {
                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response = okResponse(request)

                override fun sendAsync(
                    request: Request,
                    options: RequestOptions,
                    executor: Executor,
                ): java.util.concurrent.CompletableFuture<Response> =
                    java.util.concurrent.CompletableFuture<Response>().apply {
                        completeExceptionally(innerCancel)
                    }
            }
        val innerFuture =
            customSender.sendAsync(
                sampleReq,
                ResponseHandler { it.status.code },
                RequestOptions.EMPTY,
                direct,
            )
        assertFalse(
            innerFuture.isCancelled,
            "foreign CancellationException from inner future must not mark outer cancelled",
        )
        val innerEx = assertFailsWith<ExecutionException> { innerFuture.get() }
        assertIs<IOException>(innerEx.cause)
        assertEquals(innerCancel, innerEx.cause?.cause)

        // 3. Cyclic CompletionException chain terminates without infinite loop (XCUT-9, ASYNC-13)
        val c1 = object : java.util.concurrent.CompletionException() {}
        val c2 = java.util.concurrent.CompletionException(c1)
        c1.initCause(c2)
        val cyclicSender =
            object : Sender {
                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response = okResponse(request)

                override fun sendAsync(
                    request: Request,
                    options: RequestOptions,
                    executor: Executor,
                ): java.util.concurrent.CompletableFuture<Response> =
                    java.util.concurrent.CompletableFuture<Response>().apply {
                        completeExceptionally(c1)
                    }
            }
        val cyclicFuture =
            cyclicSender.sendAsync(sampleReq, ResponseHandler { it.status.code }, RequestOptions.EMPTY, direct)
        val cyclicEx = assertFailsWith<ExecutionException> { cyclicFuture.get(5, TimeUnit.SECONDS) }
        assertIs<java.util.concurrent.CompletionException>(cyclicEx.cause)
    }

    @Test
    @Timeout(30)
    fun `a handler result the caller no longer awaits is closed`() {
        // The caller cancels while the handler runs: the Closeable it then returns has no receiver,
        // so it is closed, as SdkTask closes its orphan (ASYNC-5).
        val pool = Executors.newSingleThreadExecutor()
        try {
            val handlerRunning = CountDownLatch(1)
            val release = CountDownLatch(1)
            val closes = AtomicInteger()
            val sender = Sender { req, _ -> okResponse(req) }
            val future =
                sender.sendAsync(
                    sampleReq,
                    ResponseHandler {
                        handlerRunning.countDown()
                        // No timeout: the handler must not return before the cancel, however
                        // long the test thread takes to reach it.
                        release.await()
                        java.io.Closeable { closes.incrementAndGet() }
                    },
                    RequestOptions.EMPTY,
                    pool,
                )
            try {
                assertTrue(handlerRunning.await(5, TimeUnit.SECONDS))
                assertTrue(future.cancel(false))
            } finally {
                release.countDown()
            }
            pool.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, closes.get(), "the orphaned result must be closed once")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a handler runs off the calling thread when the send has already completed`() {
        // PIPE-42: a send whose future is complete before the handler is attached must not run the
        // handler inline in sendAsync, where a handler that blocks would block the caller.
        val pool = Executors.newSingleThreadExecutor()
        try {
            val sender = completedSender(okResponse(sampleReq))
            val handlerThread = AtomicReference<Thread>()
            val future =
                sender.sendAsync(
                    sampleReq,
                    ResponseHandler { handlerThread.set(Thread.currentThread()) },
                    RequestOptions.EMPTY,
                    pool,
                )
            future.get(5, TimeUnit.SECONDS)
            assertNotSame(Thread.currentThread(), handlerThread.get(), "the handler ran on the calling thread")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `an executor rejecting the handler fails the future and closes the response`() {
        // ASYNC-2: an executor that rejects the task completes the future exceptionally; the response
        // the handler would have read is closed, not left open.
        val body = CloseCountingResponseBody.ofText("ok")
        val sender = completedSender(okResponse(sampleReq, body))
        val handled = AtomicBoolean(false)
        val rejection = RejectedExecutionException("full")
        val future =
            sender.sendAsync(
                sampleReq,
                ResponseHandler { handled.set(true) },
                RequestOptions.EMPTY,
                Executor { throw rejection },
            )

        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(rejection, failure.cause)
        assertFalse(handled.get(), "no handler runs on a rejected task")
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `an executor that throws fails the future with what it threw and closes the response`() {
        // PIPE-57: the future completes on every terminal path, an executor failing in any way included.
        val body = CloseCountingResponseBody.ofText("ok")
        val sender = completedSender(okResponse(sampleReq, body))
        val thrown = IllegalStateException("executor shut down")
        val future =
            sender.sendAsync(
                sampleReq,
                ResponseHandler { it.status.code },
                RequestOptions.EMPTY,
                Executor { throw thrown },
            )

        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(thrown, failure.cause)
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `a failed send completes the future with its own failure, whatever the executor does`() {
        // PIPE-57: the future completes with the call's failure; a failed send runs no handler, so
        // the executor is not asked and its rejection cannot take the failure's place.
        val sendFailure = IOException("connection reset")
        val sender = senderReturning(CompletableFuture<Response>().apply { completeExceptionally(sendFailure) })
        val future =
            sender.sendAsync(
                sampleReq,
                ResponseHandler { it.status.code },
                RequestOptions.EMPTY,
                Executor { throw RejectedExecutionException("full") },
            )

        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(sendFailure, failure.cause)
    }

    @Test
    fun `a send completed after sendAsync returned runs the handler on the completing thread`() {
        // The hand-off covers only a send already complete when sendAsync attaches the handler. Once
        // sendAsync has returned, the thread completing the send runs the handler, the calling thread
        // included, so an executor that has since shut down is never asked.
        val pending = CompletableFuture<Response>()
        val handlerThread = AtomicReference<Thread>()
        val future =
            senderReturning(pending).sendAsync(
                sampleReq,
                ResponseHandler {
                    handlerThread.set(Thread.currentThread())
                    it.status.code
                },
                RequestOptions.EMPTY,
                Executor { throw RejectedExecutionException("shut down") },
            )

        pending.complete(okResponse(sampleReq))

        assertEquals(200, future.get(5, TimeUnit.SECONDS))
        assertSame(Thread.currentThread(), handlerThread.get())
    }

    @Test
    fun `a send another thread completes while the handler is attached runs the handler there`() {
        // The hand-off keeps the handler off the calling thread only: a send another thread completes
        // while sendAsync attaches the handler runs it on that thread, so the executor is not asked.
        val completer = AtomicReference<Thread>()
        val completesDuringAttach =
            object : CompletableFuture<Response>() {
                override fun whenComplete(action: BiConsumer<in Response, in Throwable>): CompletableFuture<Response> {
                    val dependent = super.whenComplete(action)
                    thread {
                        completer.set(Thread.currentThread())
                        complete(okResponse(sampleReq))
                    }.join()
                    return dependent
                }
            }
        val handlerThread = AtomicReference<Thread>()
        val future =
            senderReturning(completesDuringAttach).sendAsync(
                sampleReq,
                ResponseHandler {
                    handlerThread.set(Thread.currentThread())
                    it.status.code
                },
                RequestOptions.EMPTY,
                Executor { throw RejectedExecutionException("full") },
            )

        assertEquals(200, future.get(5, TimeUnit.SECONDS))
        assertSame(completer.get(), handlerThread.get())
    }

    /** A Sender whose sendAsync returns an already-completed future holding [response]. */
    private fun completedSender(response: Response): Sender =
        senderReturning(CompletableFuture.completedFuture(response))

    /** A Sender whose sendAsync returns [future]. */
    private fun senderReturning(future: CompletableFuture<Response>): Sender =
        object : Sender {
            override fun send(
                request: Request,
                options: RequestOptions,
            ): Response = error("not called: sendAsync is overridden")

            override fun sendAsync(
                request: Request,
                options: RequestOptions,
                executor: Executor,
            ): CompletableFuture<Response> = future
        }

    @Test
    fun `a response arriving after the caller cancelled is closed when the send ignored the cancel`() {
        // PIPE-43: a response that arrives after the handler future was cancelled is closed, also
        // when the cancel did not reach the send, as when the send had already committed to it.
        val inner =
            object : CompletableFuture<Response>() {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false
            }
        val handled = AtomicBoolean(false)
        val sender =
            object : Sender {
                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response = error("not called: sendAsync is overridden")

                override fun sendAsync(
                    request: Request,
                    options: RequestOptions,
                    executor: Executor,
                ): CompletableFuture<Response> = inner
            }
        val future =
            sender.sendAsync(
                sampleReq,
                ResponseHandler {
                    handled.set(true)
                    it.status.code
                },
                RequestOptions.EMPTY,
                Executor { it.run() },
            )

        assertTrue(future.cancel(false))
        val lateBody = CloseCountingResponseBody.ofText("late")
        inner.complete(okResponse(sampleReq, lateBody))

        assertFalse(handled.get(), "no handler runs for a future already cancelled")
        assertEquals(1, lateBody.closeCount, "the late response must be closed once")
    }
}
