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
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.StubAsyncSender
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.util.concurrent.CancellationException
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
        val wire2 = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(ex2.cause!!)
        assertEquals("parse-failed", wire2.message)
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
        org.dexpace.sdk.core.testing.unwrapWireCause<InterruptedIOException>(ioEx.cause!!)
    }

    @Test
    fun `sendAsync with handler wraps foreign CancellationException as IOException with isCancelled false`() {
        val direct = Executor { it.run() }

        // 1. ResponseHandler throws CancellationException
        val handlerCancel = CancellationException("foreign-handler-cancel")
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
        val handlerWire = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(handlerEx.cause!!)
        assertEquals(handlerCancel, handlerWire.cause)
        assertEquals(1, handlerBody.closeCount, "response must be closed when handler throws CancellationException")

        // 2. Underlying sendAsync completes with a foreign CancellationException
        val innerCancel = CancellationException("foreign-inner-cancel")
        val customSender =
            StubAsyncSender {
                CompletableFuture<Response>().apply { completeExceptionally(innerCancel) }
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
        val innerWire = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(innerEx.cause!!)
        assertEquals(innerCancel, innerWire.cause)

        // 3. Cyclic CompletionException chain terminates without infinite loop (XCUT-9, ASYNC-13)
        val c1 = object : java.util.concurrent.CompletionException() {}
        val c2 = java.util.concurrent.CompletionException(c1)
        c1.initCause(c2)
        val cyclicSender = StubAsyncSender { CompletableFuture<Response>().apply { completeExceptionally(c1) } }
        val cyclicFuture =
            cyclicSender.sendAsync(sampleReq, ResponseHandler { it.status.code }, RequestOptions.EMPTY, direct)
        val cyclicEx = assertFailsWith<ExecutionException> { cyclicFuture.get(5, TimeUnit.SECONDS) }
        assertIs<java.util.concurrent.CompletionException>(cyclicEx.cause)
    }

    @Test
    @Timeout(30)
    fun `a handler result the caller no longer awaits is closed`() {
        // The caller cancels while the handler runs: the Closeable it then returns has no receiver,
        // so it is closed, as ClaimableFutureTask closes its orphan (ASYNC-5).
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
    fun `a cancellation an executor throws from the default sendAsync does not read as the caller's`() {
        val foreign = CancellationException("foreign")
        val future = Sender { req, _ -> okResponse(req) }.sendAsync(sampleReq, RequestOptions.EMPTY) { throw foreign }
        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }.cause!!
        assertFalse(assertIs<org.dexpace.sdk.core.errors.TransportException>(failure).mayHaveReachedServer)
        val wire = org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(failure)
        assertSame<Throwable?>(foreign, wire.cause)
        assertFalse(future.isCancelled)
    }

    @Test
    fun `an executor that throws after taking the task closes the response once and runs no handler`() {
        // ASYNC-5: an executor that keeps the task, throws, and runs it later fails the future with
        // what it threw; the task it runs then finds the hand-off settled, so the response the
        // failure closed is not closed again and no handler reads it.
        val body = CloseCountingResponseBody.ofText("ok")
        val sender = completedSender(okResponse(sampleReq, body))
        val kept = AtomicReference<Runnable>()
        val thrown = IllegalStateException("took the task, then failed")
        val handled = AtomicBoolean(false)
        val future =
            sender.sendAsync(
                sampleReq,
                ResponseHandler { handled.set(true) },
                RequestOptions.EMPTY,
                Executor { task ->
                    kept.set(task)
                    throw thrown
                },
            )

        kept.get().run()

        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(thrown, failure.cause)
        assertFalse(handled.get(), "no handler runs once the hand-off failed")
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `the handler task and an executor that throws after taking it settle the hand-off once (1000 races)`() {
        // ASYNC-5: the task, run on another thread, and the executor's failure race to claim the
        // hand-off; whichever wins, the handler runs at most once, the response is closed once, and
        // the future holds the handler's result exactly when the handler ran.
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(THOUSAND_RACES) { race ->
                val body = CloseCountingResponseBody.ofText("raced")
                val handled = AtomicInteger(0)
                val ran = CountDownLatch(1)
                val executor =
                    Executor { task ->
                        val go = CountDownLatch(1)
                        pool.execute {
                            try {
                                go.await()
                                task.run()
                            } finally {
                                ran.countDown()
                            }
                        }
                        go.countDown()
                        error("took the task, then failed")
                    }
                val future =
                    completedSender(okResponse(sampleReq, body)).sendAsync(
                        sampleReq,
                        ResponseHandler {
                            handled.incrementAndGet()
                            it.status.code
                        },
                        RequestOptions.EMPTY,
                        executor,
                    )

                assertTrue(ran.await(5, TimeUnit.SECONDS), "race $race: the task must run")
                val outcome = runCatching { future.get(5, TimeUnit.SECONDS) }
                assertTrue(handled.get() <= 1, "race $race: the handler ran ${handled.get()} times")
                assertEquals(handled.get() == 1, outcome.isSuccess, "race $race: $outcome")
                assertEquals(1, body.closeCount, "race $race: the response must be closed once")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a response nobody receives is closed when a sender's executor runs it and then throws a VM error`() {
        // SEAM-30: the default sendAsync rethrows the error in place of its future, so the response
        // the send already returned reaches nobody and is closed.
        val body = CloseCountingResponseBody.ofText("unreceived")
        val sender = Sender { request, _ -> okResponse(request, body) }
        val overflow = InternalError("ran the send, then failed")
        val executor =
            Executor { task ->
                task.run()
                throw overflow
            }

        assertSame(
            overflow,
            assertFailsWith<InternalError> { sender.sendAsync(sampleReq, RequestOptions.EMPTY, executor) },
        )
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `a handler result nobody receives is closed when the executor runs it and then throws a VM error`() {
        // As SEAM-30 has it for a response: sendAsync rethrows the error in place of its future, so
        // the handler's result reaches nobody and is closed, as the response the handler read is.
        val body = CloseCountingResponseBody.ofText("read")
        val result = CloseCountingResponseBody.ofText("result")
        val overflow = InternalError("ran the handler, then failed")
        val executor =
            Executor { task ->
                task.run()
                throw overflow
            }

        assertSame(
            overflow,
            assertFailsWith<InternalError> {
                completedSender(okResponse(sampleReq, body)).sendAsync(
                    sampleReq,
                    ResponseHandler { result },
                    RequestOptions.EMPTY,
                    executor,
                )
            },
        )
        assertEquals(1, result.closeCount, "the handler's result must be closed once")
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `the rethrow closes an unreceived handler result from the response it captured`() {
        // SEAM-30: sendAsync rethrows the executor's error in place of its future and closes the
        // handler's result, using the response captured with the error rather than reading the
        // send's future back. This future refuses getNow, so a read-back would replace the error
        // and leave the result open.
        val body = CloseCountingResponseBody.ofText("read")
        val result = CloseCountingResponseBody.ofText("result")
        val overflow = InternalError("ran the handler, then failed")
        val refusesGetNow =
            object : CompletableFuture<Response>() {
                override fun getNow(valueIfAbsent: Response?): Response = throw UnsupportedOperationException("getNow")
            }
        refusesGetNow.complete(okResponse(sampleReq, body))
        val executor =
            Executor { task ->
                task.run()
                throw overflow
            }

        assertSame(
            overflow,
            assertFailsWith<InternalError> {
                StubAsyncSender { refusesGetNow }.sendAsync(
                    sampleReq,
                    ResponseHandler { result },
                    RequestOptions.EMPTY,
                    executor,
                )
            },
        )
        assertEquals(1, result.closeCount, "the handler's result must be closed once")
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    @Timeout(30)
    fun `a handler result nobody receives is closed when the executor hands it off and then throws a VM error`() {
        // As SEAM-30 has it for a response: the executor hands the handler to another thread and
        // throws while sendAsync attaches it, so sendAsync rethrows in place of its future; the future
        // fails first, so the handler, finishing later, finds it settled and closes its own result.
        val pool = Executors.newSingleThreadExecutor()
        try {
            val body = CloseCountingResponseBody.ofText("read")
            val result = CloseCountingResponseBody.ofText("result")
            val handlerStarted = CountDownLatch(1)
            val release = CountDownLatch(1)
            val overflow = InternalError("handed the handler off, then failed")
            val executor =
                Executor { task ->
                    pool.execute(task)
                    handlerStarted.await(5, TimeUnit.SECONDS)
                    throw overflow
                }
            val handler =
                ResponseHandler {
                    handlerStarted.countDown()
                    release.await()
                    result
                }

            val thrown =
                assertFailsWith<InternalError> {
                    completedSender(
                        okResponse(sampleReq, body),
                    ).sendAsync(sampleReq, handler, RequestOptions.EMPTY, executor)
                }
            release.countDown()
            pool.submit {}.get(5, TimeUnit.SECONDS)

            assertSame(overflow, thrown)
            assertEquals(1, result.closeCount, "the handler's result must be closed once")
            assertEquals(1, body.closeCount, "the response must be closed once")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a handler that returns the response it was handed has it closed once when nobody receives it`() {
        // The hand-off closes the response once the handler returns; a result that is that response
        // is not closed a second time, when sendAsync rethrows in place of its future (SEAM-30) or
        // when the caller cancelled the future while the handler ran (ASYNC-5).
        val body = CloseCountingResponseBody.ofText("returned")
        val overflow = InternalError("ran the handler, then failed")
        val inPlaceThenOverflow =
            Executor { task ->
                task.run()
                throw overflow
            }
        assertSame(
            overflow,
            assertFailsWith<InternalError> {
                completedSender(okResponse(sampleReq, body)).sendAsync(
                    sampleReq,
                    ResponseHandler { it },
                    RequestOptions.EMPTY,
                    inPlaceThenOverflow,
                )
            },
        )
        assertEquals(1, body.closeCount, "rethrow path: the response must be closed once")

        val cancelledBody = CloseCountingResponseBody.ofText("returned after a cancel")
        val pending = CompletableFuture<Response>()
        val outer = AtomicReference<CompletableFuture<Response>>()
        outer.set(
            StubAsyncSender { pending }.sendAsync(
                sampleReq,
                ResponseHandler { response ->
                    assertTrue(outer.get().cancel(false))
                    response
                },
                RequestOptions.EMPTY,
                Executor { it.run() },
            ),
        )
        pending.complete(okResponse(sampleReq, cancelledBody))
        assertTrue(outer.get().isCancelled)
        assertEquals(1, cancelledBody.closeCount, "cancel path: the response must be closed once")
    }

    @Test
    fun `a failed send completes the future with its own failure, whatever the executor does`() {
        // PIPE-57: the future completes with the call's failure; a failed send runs no handler, so
        // the executor is not asked and its rejection cannot take the failure's place.
        val sendFailure = IOException("connection reset")
        val sender = StubAsyncSender { CompletableFuture<Response>().apply { completeExceptionally(sendFailure) } }
        val future =
            sender.sendAsync(
                sampleReq,
                ResponseHandler { it.status.code },
                RequestOptions.EMPTY,
                Executor { throw RejectedExecutionException("full") },
            )

        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(sendFailure, org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(failure.cause!!))
    }

    @Test
    fun `a send completed after sendAsync returned still runs the handler on the executor`() {
        // PIPE-57: the handler runs as an executor task, never inside the send's completion, where a
        // virtual-machine error it threw would be recorded and lost.
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pending = CompletableFuture<Response>()
            val handlerThread = AtomicReference<Thread>()
            val future =
                StubAsyncSender { pending }.sendAsync(
                    sampleReq,
                    ResponseHandler {
                        handlerThread.set(Thread.currentThread())
                        it.status.code
                    },
                    RequestOptions.EMPTY,
                    pool,
                )

            pending.complete(okResponse(sampleReq))

            assertEquals(200, future.get(5, TimeUnit.SECONDS))
            assertNotSame(Thread.currentThread(), handlerThread.get(), "the handler ran inside the completion")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a handler's virtual-machine error fails the future and leaves the executor's task`() {
        // PIPE-57: the error completes the future and is rethrown out of the task the executor ran.
        val body = CloseCountingResponseBody.ofText("ok")
        val overflow = StackOverflowError("handler")
        val thrownFromTask = AtomicReference<Throwable>()
        val executor =
            Executor { task ->
                thread {
                    try {
                        task.run()
                    } catch (t: Throwable) {
                        thrownFromTask.set(t)
                    }
                }.join()
            }
        val pending = CompletableFuture<Response>()
        val future =
            StubAsyncSender { pending }.sendAsync(
                sampleReq,
                ResponseHandler<Int> { throw overflow },
                RequestOptions.EMPTY,
                executor,
            )

        pending.complete(okResponse(sampleReq, body))

        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(overflow, failure.cause)
        assertSame(overflow, thrownFromTask.get(), "the error must leave the executor's task")
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `an executor's virtual-machine error while the handler is attached is rethrown to the caller`() {
        // PIPE-57, ASYNC-2: the error completes the future and is rethrown on the thread that caught
        // it, here the caller's, still inside sendAsync.
        val body = CloseCountingResponseBody.ofText("ok")
        val overflow = StackOverflowError("executor")
        val sender = completedSender(okResponse(sampleReq, body))

        val thrown =
            assertFailsWith<StackOverflowError> {
                sender.sendAsync(
                    sampleReq,
                    ResponseHandler { it.status.code },
                    RequestOptions.EMPTY,
                    Executor { throw overflow },
                )
            }

        assertSame(overflow, thrown)
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `a handler's virtual-machine error on a direct executor reaches the caller and closes the response once`() {
        // ASYNC-2: on a direct executor the thread that caught the error is the caller's. The task
        // ran, so the response it closed is not closed again.
        val body = CloseCountingResponseBody.ofText("ok")
        val overflow = StackOverflowError("handler")
        val sender = completedSender(okResponse(sampleReq, body))

        val thrown =
            assertFailsWith<StackOverflowError> {
                sender.sendAsync(
                    sampleReq,
                    ResponseHandler<Int> { throw overflow },
                    RequestOptions.EMPTY,
                    Executor { it.run() },
                )
            }

        assertSame(overflow, thrown)
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `an executor's virtual-machine error on another thread is not thrown to the caller`() {
        // Only the thread that caught the error rethrows it: a send another thread completes while
        // sendAsync attaches the handler leaves the caller unthrown, and the future failed with it.
        val body = CloseCountingResponseBody.ofText("ok")
        val overflow = StackOverflowError("executor")
        val completesDuringAttach =
            object : CompletableFuture<Response>() {
                override fun whenComplete(action: BiConsumer<in Response, in Throwable>): CompletableFuture<Response> {
                    val dependent = super.whenComplete(action)
                    thread { complete(okResponse(sampleReq, body)) }.join()
                    return dependent
                }
            }

        val future =
            StubAsyncSender { completesDuringAttach }.sendAsync(
                sampleReq,
                ResponseHandler { it.status.code },
                RequestOptions.EMPTY,
                Executor { throw overflow },
            )

        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(overflow, failure.cause)
        assertEquals(1, body.closeCount, "the response must be closed once")
    }

    @Test
    fun `a null response fails the future as such, whatever the executor does`() {
        // ASYNC-1: a send with no response completes through the failure channel; it runs no handler,
        // so the executor is not asked and its failure cannot take that failure's place.
        val future =
            StubAsyncSender { CompletableFuture<Response>().apply { complete(null) } }.sendAsync(
                sampleReq,
                ResponseHandler { it.status.code },
                RequestOptions.EMPTY,
                Executor { throw IllegalStateException("executor") },
            )

        val failure = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertIs<IllegalStateException>(failure.cause)
        assertEquals("Sender completed with null response", failure.cause?.message)
    }

    /** A Sender whose sendAsync returns an already-completed future holding [response]. */
    private fun completedSender(response: Response): Sender =
        StubAsyncSender { CompletableFuture.completedFuture(response) }

    @Test
    fun `a response arriving after the caller cancelled is closed when the send ignored the cancel`() {
        // PIPE-43: a response that arrives after the handler future was cancelled is closed, also
        // when the cancel did not reach the send, as when the send had already committed to it.
        val inner =
            object : CompletableFuture<Response>() {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false
            }
        val handled = AtomicBoolean(false)
        val sender = StubAsyncSender { inner }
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

    private companion object {
        const val THOUSAND_RACES: Int = 1_000
    }
}
