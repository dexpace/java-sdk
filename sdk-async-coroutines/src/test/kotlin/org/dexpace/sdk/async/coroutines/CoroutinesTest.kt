/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.async.coroutines

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.sse.IncompleteEvent
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.SseTestBodies
import org.dexpace.sdk.core.testing.StalledResponseBody
import org.dexpace.sdk.core.testing.StubAsyncSender
import org.dexpace.sdk.plugin.testing.DelayedHeadersTestServer
import org.dexpace.sdk.plugin.testing.StalledSseTestServer
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.MDCAdapter
import java.io.IOException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val FAILSAFE_TIMEOUT_SECONDS = 30L
private const val RACE_RUNS = 10
private const val RACES_PER_RUN = 1_000

class CoroutinesTest {
    @Test
    fun `sendAwait returns response from Sender sendAsync`() =
        runBlocking {
            val sender = Sender { request, _ -> mockResponse(request, 200) }
            sender.sendAwait(getRequest()).use { response ->
                assertEquals(200, response.status.code)
            }
        }

    @Test
    fun `sendAwait sends through HttpPipeline`() =
        runBlocking {
            val transport = FakeHttpTransport()
            transport.respond { request, _ -> mockResponse(request, 204) }
            val pipeline = HttpPipeline.builder(transport).build()
            pipeline.sendAwait(getRequest()).use { response ->
                assertEquals(204, response.status.code)
            }
        }

    @Test
    fun `sendAwait forwards RequestOptions unchanged`() =
        runBlocking {
            val seen = AtomicReference<RequestOptions?>()
            val sender =
                Sender { request, options ->
                    seen.set(options)
                    mockResponse(request, 200)
                }
            val options = RequestOptions.builder().maxRetries(0).timeout(Duration.ofSeconds(5)).build()
            sender.sendAwait(getRequest(), options).use { response ->
                assertEquals(200, response.status.code)
            }
            assertEquals(options, seen.get())
        }

    @Test
    fun `sendAwait defaults to sender executor else Dispatchers IO`() =
        runBlocking {
            val pool = namedExecutor("sender-owned-worker")
            try {
                val senderThread = AtomicReference<String?>()
                val senderWithExecutor =
                    object : Sender {
                        override fun executor(): Executor = pool

                        override fun send(
                            request: Request,
                            options: RequestOptions,
                        ): Response {
                            senderThread.set(Thread.currentThread().name)
                            return mockResponse(request, 200)
                        }
                    }
                senderWithExecutor.sendAwait(getRequest()).close()
                assertEquals("sender-owned-worker", senderThread.get())

                val callerThread = Thread.currentThread().name
                val ioThread = AtomicReference<String?>()
                val senderWithoutExecutor =
                    Sender { request, _ ->
                        ioThread.set(Thread.currentThread().name)
                        mockResponse(request, 200)
                    }
                senderWithoutExecutor.sendAwait(getRequest()).close()
                assertNotEquals(callerThread, ioThread.get(), "default executor must dispatch onto Dispatchers.IO")
            } finally {
                pool.shutdownNow()
            }
        }

    @Test
    fun `sendAwait uses explicit executor over sender executor`() =
        runBlocking {
            val senderPool = namedExecutor("sender-pool")
            val explicitPool = namedExecutor("explicit-pool")
            try {
                val seenThread = AtomicReference<String?>()
                val sender =
                    object : Sender {
                        override fun executor(): Executor = senderPool

                        override fun send(
                            request: Request,
                            options: RequestOptions,
                        ): Response {
                            seenThread.set(Thread.currentThread().name)
                            return mockResponse(request, 200)
                        }
                    }
                sender.sendAwait(getRequest(), RequestOptions.EMPTY, explicitPool).close()
                assertEquals("explicit-pool", seenThread.get())
            } finally {
                senderPool.shutdownNow()
                explicitPool.shutdownNow()
            }
        }

    @Test
    fun `sendAwait surfaces unwrapped failure from sendAsync`() =
        runBlocking {
            val sender =
                StubAsyncSender {
                    CompletableFuture<Response>().apply {
                        completeExceptionally(
                            CompletionException(IOException("net")),
                        )
                    }
                }
            val thrown = assertFailsWith<IOException> { sender.sendAwait(getRequest()) }
            assertEquals("net", thrown.message)
        }

    @Test
    fun `cancelling underlying future cancels awaiting coroutine`() =
        runBlocking {
            val started = CountDownLatch(1)
            val underlying = CompletableFuture<Response>()
            val sender =
                StubAsyncSender {
                    started.countDown()
                    underlying
                }
            val caught = AtomicReference<Throwable?>()
            val job =
                launch(Dispatchers.Default) {
                    try {
                        sender.sendAwait(getRequest()).close()
                    } catch (t: Throwable) {
                        caught.set(t)
                    }
                }
            assertTrue(started.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            underlying.cancel(true)
            job.joinBounded()
            assertTrue(caught.get() is CancellationException, "expected CancellationException, got ${caught.get()}")
        }

    @Test
    fun `cancelling coroutine aborts the call at the wire`() =
        runBlocking {
            DelayedHeadersTestServer(headersHoldMs = 10_000L).use { probe ->
                OkHttpTransport.builder().build().use { transport ->
                    val pipeline = HttpPipeline.builder(transport).build()
                    val request = Request.builder().method(Method.GET).url(probe.url("/cancel-wire")).build()
                    val job =
                        launch(Dispatchers.Default) {
                            pipeline.sendAwait(request).close()
                        }
                    assertTrue(
                        probe.awaitRequestArrived(FAILSAFE_TIMEOUT_SECONDS * 1_000L),
                        "request must reach probe server",
                    )
                    job.cancel()
                    job.joinBounded()
                    assertTrue(
                        probe.awaitServerDone(3_000L),
                        "server exchange must abort promptly before headers after coroutine cancel",
                    )
                    assertTrue(
                        probe.abortedBeforeHeaders.get(),
                        "coroutine cancel must abort the in-flight call before headers arrive",
                    )
                }
            }
        }

    @Test
    fun `completion versus coroutine cancellation race closes every orphaned response`() {
        val racePool = Executors.newFixedThreadPool(2)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            repeat(RACE_RUNS) { runIndex ->
                var leaked = 0
                var doubleClosed = 0
                repeat(RACES_PER_RUN) {
                    val outcome = runSingleCompletionCancelRace(scope, racePool)
                    if (outcome == RaceOutcome.LEAKED) {
                        leaked++
                    } else if (outcome == RaceOutcome.DOUBLE_CLOSED) {
                        doubleClosed++
                    }
                }
                assertEquals(0, leaked, "run $runIndex leaked $leaked response(s)")
                assertEquals(0, doubleClosed, "run $runIndex double-closed $doubleClosed response(s)")
            }
        } finally {
            scope.cancel()
            racePool.shutdownNow()
        }
    }

    @Test
    fun `mdc propagates from caller to pipeline hook via MdcPropagator`() =
        runBlocking {
            LoggerFactory.getLogger(CoroutinesTest::class.java)
            val originalAdapter = MDC.getMDCAdapter()
            installBasicMdcAdapter()
            MDC.put("trace.id", "coroutines-propagator-test")
            try {
                val seenInHook = AtomicReference<String?>()
                val transport = FakeHttpTransport()
                transport.respond { request, _ -> mockResponse(request, 200) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .onRequest(Position.CALL) { req, _ ->
                            seenInHook.set(MDC.get("trace.id"))
                            req
                        }
                        .build()
                pipeline.sendAwait(getRequest()).close()
                assertEquals("coroutines-propagator-test", seenInHook.get())
                assertEquals("coroutines-propagator-test", MDC.get("trace.id"))
            } finally {
                MDC.clear()
                restoreMdcAdapter(originalAdapter)
            }
        }

    @Test
    fun `serverSentEvents sends one call per collection and closes response on completion`() =
        runBlocking {
            val requestCount = AtomicInteger(0)
            val bodies = ArrayList<CloseCountingResponseBody>()
            val sender =
                Sender { request, _ ->
                    val n = requestCount.incrementAndGet()
                    val body = CloseCountingResponseBody.ofText("data: e$n-1\n\ndata: e$n-2\n\n")
                    bodies.add(body)
                    responseWithBody(request, body)
                }
            val flow = sender.serverSentEvents(getRequest())
            val first = flow.toList()
            val second = flow.toList()
            assertEquals(2, requestCount.get(), "each collection must send its own call")
            assertEquals(listOf(listOf("e1-1"), listOf("e1-2")), first.map { it.data })
            assertEquals(listOf(listOf("e2-1"), listOf("e2-2")), second.map { it.data })
            assertEquals(listOf(1, 1), bodies.map { it.closeCount })
        }

    @Test
    fun `serverSentEvents reads on blocking executor never collector thread`() =
        runBlocking {
            val collectorPool = namedExecutor("collector-compute")
            val ioPool = namedExecutor("sse-blocking-io")
            try {
                val readThread = AtomicReference<String?>()
                val sender =
                    object : Sender {
                        override fun executor(): Executor = ioPool

                        override fun send(
                            request: Request,
                            options: RequestOptions,
                        ): Response {
                            val body = SseTestBodies.threadRecording("data: hi\n\n", readThread)
                            return responseWithBody(request, body)
                        }
                    }
                val events =
                    withContext(collectorPool.asCoroutineDispatcher()) {
                        sender.serverSentEvents(getRequest()).toList()
                    }
                assertEquals(listOf(listOf("hi")), events.map { it.data })
                assertEquals("sse-blocking-io", readThread.get())
            } finally {
                collectorPool.shutdownNow()
                ioPool.shutdownNow()
            }
        }

    @Test
    fun `serverSentEvents queues on the executor once per read, not once per event`() =
        runBlocking {
            val pool = namedExecutor("sse-blocking-io")
            val tasks = AtomicInteger(0)
            try {
                val sender =
                    object : Sender {
                        override fun executor(): Executor =
                            Executor {
                                tasks.incrementAndGet()
                                pool.execute(it)
                            }

                        override fun send(
                            request: Request,
                            options: RequestOptions,
                        ): Response {
                            val text = (1..50).joinToString("") { "data: $it\n\n" }
                            return responseWithBody(request, CloseCountingResponseBody.ofText(text))
                        }
                    }
                val events = sender.serverSentEvents(getRequest()).toList()
                assertEquals((1..50).map { listOf("$it") }, events.map { it.data })
                assertEquals(3, tasks.get(), "the send, the read that brings all 50 events and the read of the end")
            } finally {
                pool.shutdownNow()
            }
        }

    @Test
    fun `serverSentEvents ends between two events of one read on cancel and on take`() =
        runBlocking {
            val bodies = ArrayList<CloseCountingResponseBody>()
            val sender =
                Sender { request, _ ->
                    val body = CloseCountingResponseBody.ofText((1..50).joinToString("") { "data: $it\n\n" })
                    bodies.add(body)
                    responseWithBody(request, body)
                }
            val flow = sender.serverSentEvents(getRequest())
            assertEquals(listOf(listOf("1"), listOf("2")), flow.take(2).toList().map { it.data })
            val seen = AtomicInteger(0)
            launch {
                flow.collect { if (seen.incrementAndGet() == 2) currentCoroutineContext().cancel() }
            }.join()
            assertEquals(2, seen.get(), "a cancel must stop the events that are already parsed too")
            assertEquals(listOf(1, 1), bodies.map { it.closeCount })
        }

    @Test
    fun `serverSentEvents honors backpressure and closes response on partial take`() =
        runBlocking {
            val chunkReads = AtomicInteger(0)
            val closed = AtomicInteger(0)
            val body =
                SseTestBodies.countingChunks(
                    listOf("data: one\n\n", "data: two\n\n", "data: three\n\n"),
                    chunkReads,
                    closed,
                )
            val sender = Sender { request, _ -> responseWithBody(request, body) }
            val taken = sender.serverSentEvents(getRequest()).take(1).toList()
            assertEquals(listOf(listOf("one")), taken.map { it.data })
            assertEquals(1, chunkReads.get(), "taking 1 event must read at most 1 chunk")
            assertEquals(1, closed.get(), "cancelling flow after take(1) must close response once")
        }

    @Test
    fun `serverSentEvents closes response on mid-stream error`() =
        runBlocking {
            val closed = AtomicInteger(0)
            val body = SseTestBodies.failingAfterFirstEvent("data: first\n\n", closed)
            val sender = Sender { request, _ -> responseWithBody(request, body) }
            val seen = ArrayList<ServerSentEvent>()
            val thrown =
                assertFailsWith<TransportException> {
                    sender.serverSentEvents(getRequest()).collect { seen.add(it) }
                }
            assertEquals("stream broken", thrown.cause?.message)
            assertEquals(1, seen.size)
            assertEquals(1, closed.get(), "response must close once on mid-stream error")
        }

    @Test
    fun `serverSentEvents attaches close error as suppressed when opening stream fails`() =
        runBlocking {
            val sourceBoom = IllegalStateException("source boom")
            val closeBoom = IOException("close boom")
            val body = SseTestBodies.failingOnOpen(sourceBoom, closeBoom)
            val sender = Sender { request, _ -> responseWithBody(request, body) }
            val thrown = assertFailsWith<IllegalStateException> { sender.serverSentEvents(getRequest()).toList() }
            assertEquals(sourceBoom, thrown)
            assertEquals(listOf<Throwable>(closeBoom), thrown.suppressed.toList())
        }

    @Test
    fun `serverSentEvents failOnStatus pre-claim failure suppresses close IOException and promotes VME`() =
        runBlocking {
            val rejectedForIo = RejectedExecutionException("pool rejected before claim (io)")
            val closeIo = IOException("close io boom")
            val ioThrown =
                assertFailsWith<RejectedExecutionException> {
                    nonSuccessRejectingSender(rejectedForIo, closeIo).serverSentEvents(getRequest()).toList()
                }
            assertEquals(rejectedForIo.message, ioThrown.message)
            assertEquals(listOf<Throwable>(closeIo), ioThrown.suppressed.toList())

            val rejectedForVme = RejectedExecutionException("pool rejected before claim (vme)")
            val closeOom = OutOfMemoryError("close oom boom")
            val vmeThrown =
                assertFailsWith<OutOfMemoryError> {
                    nonSuccessRejectingSender(rejectedForVme, closeOom).serverSentEvents(getRequest()).toList()
                }
            assertSame(closeOom, vmeThrown)
            val suppressedRejected = vmeThrown.suppressed.single()
            assertTrue(suppressedRejected is RejectedExecutionException)
            assertEquals(rejectedForVme.message, suppressedRejected.message)
        }

    private fun nonSuccessRejectingSender(
        rejectError: Throwable,
        closeError: Throwable,
    ): Sender =
        object : Sender {
            override fun send(
                request: Request,
                options: RequestOptions,
            ): Response = error("unused")

            override fun sendAsync(
                request: Request,
                options: RequestOptions,
                executor: Executor,
            ): CompletableFuture<Response> =
                CompletableFuture.completedFuture(
                    Response.builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.INTERNAL_SERVER_ERROR)
                        .body(SseTestBodies.failingOnOpen(IllegalStateException("unused"), closeError))
                        .build(),
                )

            override fun executor(): Executor = Executor { throw rejectError }
        }

    @Test
    fun `serverSentEvents cancellation mid-stream aborts blocked read and closes response`() =
        runBlocking {
            StalledSseTestServer().use { probe ->
                OkHttpTransport.builder().readTimeout(Duration.ZERO).build().use { transport ->
                    val pipeline = HttpPipeline.builder(transport).build()
                    val request = Request.builder().method(Method.GET).url(probe.url("/sse")).build()
                    val firstSeen = CountDownLatch(1)
                    val job =
                        launch(Dispatchers.Default) {
                            pipeline.serverSentEvents(request).collect {
                                firstSeen.countDown()
                            }
                        }
                    assertTrue(firstSeen.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    job.cancel()
                    job.joinBounded()
                    assertTrue(
                        probe.awaitClientDisconnected(6_000L),
                        "cancelling stalled SSE flow must close the socket promptly",
                    )
                }
            }
        }

    @Test
    fun `serverSentEvents handles null response body cleanly`() =
        runBlocking {
            val sender = Sender { request, _ -> mockResponse(request, 204) }
            val events = sender.serverSentEvents(getRequest()).toList()
            assertTrue(events.isEmpty())
        }

    @Test
    fun `serverSentEvents fails on an error status instead of reading its body as events`() =
        runBlocking {
            val body = CloseCountingResponseBody.ofText("data: not-an-event\n\n")
            val sender =
                Sender { request, _ ->
                    Response.builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.UNAUTHORIZED)
                        .body(body)
                        .build()
                }
            val failure = assertFailsWith<HttpException> { sender.serverSentEvents(getRequest()).toList() }
            assertEquals(401, failure.status.code)
            assertTrue(body.closeCount >= 1, "the error response is closed")
        }

    @Test
    fun `serverSentEvents reads an error body off the collector's thread, where cancellation reaches it`() {
        val collectorThread = namedExecutor("collector")
        val ioPool = namedExecutor("io")
        try {
            val errorBody = StalledResponseBody()
            val pipeline =
                HttpPipeline.builder(
                    FakeHttpTransport().respond { req, call -> errorBody.toNotFoundResponse(req, call) },
                )
                    .executor(ioPool)
                    .build()
            runBlocking {
                val collecting =
                    launch(collectorThread.asCoroutineDispatcher()) {
                        pipeline.serverSentEvents(getRequest()).toList()
                    }
                assertTrue(withContext(Dispatchers.IO) { errorBody.awaitRead() })
                assertEquals("io", errorBody.readerThread)
                collectorThread.submit {}.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                collecting.cancel()
                assertTrue(errorBody.isAborted, "cancelling must abort the exchange")
                collecting.joinBounded()
            }
            ioPool.submit {}.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            assertTrue(errorBody.closeCount >= 1, "the error response is closed")
        } finally {
            collectorThread.shutdownNow()
            ioPool.shutdownNow()
        }
    }

    @Test
    fun `serverSentEvents cancelled before its error body is read closes the response unread`() =
        runBlocking {
            val errorBody = StalledResponseBody()
            val queued = LinkedBlockingQueue<Runnable>()
            val pipeline =
                HttpPipeline.builder(
                    FakeHttpTransport().respond { req, call -> errorBody.toNotFoundResponse(req, call) },
                )
                    .executor { queued.add(it) }
                    .build()
            val collecting = launch(Dispatchers.IO) { pipeline.serverSentEvents(getRequest()).toList() }
            val send = withContext(Dispatchers.IO) { queued.poll(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
            checkNotNull(send).run()
            val read = withContext(Dispatchers.IO) { queued.poll(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS) }
            collecting.cancel()
            collecting.joinBounded()
            assertEquals(1, errorBody.closeCount)
            // The executor gets to the read only now: it must leave the closed response alone.
            checkNotNull(read).run()
            assertEquals(null, errorBody.readerThread)
            assertEquals(1, errorBody.closeCount)
        }

    @Test
    fun `serverSentEvents fails on a non-2xx status that is not an error, closing the response`() =
        runBlocking {
            // The flow never hands the response to its collector, so it must close it (ASYNC-26).
            val body = CloseCountingResponseBody.ofText("")
            val sender =
                Sender { request, _ ->
                    Response.builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.NOT_MODIFIED)
                        .body(body)
                        .build()
                }
            val failure = assertFailsWith<HttpException> { sender.serverSentEvents(getRequest()).toList() }
            assertEquals(304, failure.status.code)
            assertEquals(1, body.closeCount, "the refused response is closed once")
        }

    @Test
    fun `serverSentEvents respects IncompleteEvent DISPATCH and DISCARD`() =
        runBlocking {
            val payload = "data: ok\n\ndata: {\"tok"
            val sender = Sender { request, _ -> responseWithBody(request, CloseCountingResponseBody.ofText(payload)) }

            val dispatched = sender.serverSentEvents(getRequest(), incomplete = IncompleteEvent.DISPATCH).toList()
            assertEquals(listOf("ok", "{\"tok"), dispatched.map { it.joinedData })

            val discarded = sender.serverSentEvents(getRequest(), incomplete = IncompleteEvent.DISCARD).toList()
            assertEquals(listOf("ok"), discarded.map { it.joinedData })
        }

    @Test
    fun `serverSentEvents rejects non-event-stream and unparseable Content-Type on 2xx and closes response`() =
        runBlocking {
            for (badType in listOf("application/json", "not/a/valid;type")) {
                val body = CloseCountingResponseBody.ofText("""{"ok":true}""")
                val sender =
                    Sender { request, _ ->
                        Response.builder()
                            .request(request)
                            .protocol(Protocol.HTTP_1_1)
                            .status(Status.OK)
                            .setHeader("Content-Type", badType)
                            .body(body)
                            .build()
                    }
                val failure =
                    assertFailsWith<DeserializationException> {
                        sender.serverSentEvents(getRequest()).toList()
                    }
                assertTrue(failure.message.orEmpty().contains(badType), failure.message)
                assertEquals(1, body.closeCount, "rejected response for '$badType' must be closed once")
            }
        }

    @Test
    fun `serverSentEvents cancel clears delivered interrupt on pooled worker`() =
        runBlocking {
            val pool = namedExecutor("sse-cancel-pool")
            try {
                val enteredRead = CountDownLatch(1)
                val readExited = CountDownLatch(1)
                val body = interruptibleBlockingSseBody(enteredRead, readExited)
                val sender =
                    object : Sender {
                        override fun executor(): Executor = pool

                        override fun send(
                            request: Request,
                            options: RequestOptions,
                        ): Response = responseWithBody(request, body)
                    }
                val job =
                    launch(Dispatchers.Default) {
                        sender.serverSentEvents(getRequest()).toList()
                    }
                assertTrue(enteredRead.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                job.cancel()
                job.joinBounded()
                assertTrue(readExited.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                val nextTaskInterrupted =
                    pool.submit<Boolean> { Thread.currentThread().isInterrupted }
                        .get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                assertEquals(
                    false,
                    nextTaskInterrupted,
                    "cancelling a blocked SSE read must not leave the pooled worker interrupted",
                )
            } finally {
                pool.shutdownNow()
            }
        }

    @Test
    fun `serverSentEvents cancel preserves pre-existing interrupt on worker`() =
        runBlocking {
            val pool = namedExecutor("sse-preexisting-int-pool")
            try {
                val enteredRead = CountDownLatch(1)
                val closeReleased = AtomicBoolean(false)
                val flagAfterRead = CompletableFuture<Boolean>()
                val observingExecutor =
                    Executor { task ->
                        pool.execute {
                            try {
                                task.run()
                            } finally {
                                val flag = Thread.interrupted()
                                if (enteredRead.count == 0L) {
                                    flagAfterRead.complete(flag)
                                }
                            }
                        }
                    }
                val body = preInterruptedBlockingSseBody(enteredRead, closeReleased)
                val sender =
                    object : Sender {
                        override fun executor(): Executor = observingExecutor

                        override fun send(
                            request: Request,
                            options: RequestOptions,
                        ): Response = responseWithBody(request, body)
                    }
                val job =
                    launch(Dispatchers.Default) {
                        sender.serverSentEvents(getRequest()).toList()
                    }
                assertTrue(enteredRead.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                job.cancel()
                job.joinBounded()
                // This response has no abort handle, so the read ends only when the body lets it.
                closeReleased.set(true)
                assertTrue(
                    flagAfterRead.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "pre-existing interrupt on worker must survive WorkerCancellationState exit",
                )
            } finally {
                pool.shutdownNow()
            }
        }

    private fun runSingleCompletionCancelRace(
        scope: CoroutineScope,
        racePool: ExecutorService,
    ): RaceOutcome {
        val future = CompletableFuture<Response>()
        val body = CloseCountingResponseBody.ofText("race")
        val response = responseWithBody(getRequest(), body)
        val subscribed = CountDownLatch(1)
        val sender = futureSender(future, subscribed)
        val deliveredClosedPrematurely = AtomicBoolean(false)
        val job =
            scope.launch {
                val res = sender.sendAwait(getRequest(), RequestOptions.EMPTY, Executor { it.run() })
                if (body.closeCount != 0) {
                    deliveredClosedPrematurely.set(true)
                }
                res.close()
            }
        assertTrue(subscribed.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        // The future's dependents show sendAwait waiting on it through whichever stage method it uses, where
        // a latch would need a hook in that one method, so poll them under the module failsafe (#606). Nothing
        // completes the future before the race, so a future already done was finished before it, waited on or not.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_TIMEOUT_SECONDS)
        while (future.numberOfDependents == 0) {
            assertFalse(future.isDone, "sendAwait finished the future before the race")
            assertTrue(System.nanoTime() - deadline < 0, "sendAwait never waited on the future")
            Thread.yield()
        }
        val barrier = CyclicBarrier(2)
        val completeTask =
            racePool.submit {
                barrier.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (!future.complete(response)) {
                    response.close()
                }
            }
        val cancelTask =
            racePool.submit {
                barrier.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                job.cancel()
            }
        completeTask.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        cancelTask.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        runBlocking { job.joinBounded() }

        return classifyRaceOutcome(deliveredClosedPrematurely.get(), body.closeCount)
    }

    /** A sender returning [future] that counts [subscribed] down on each `sendAsync`. */
    private fun futureSender(
        future: CompletableFuture<Response>,
        subscribed: CountDownLatch,
    ): Sender =
        StubAsyncSender {
            subscribed.countDown()
            future
        }

    private fun classifyRaceOutcome(
        deliveredClosedPrematurely: Boolean,
        closeCount: Int,
    ): RaceOutcome =
        when {
            deliveredClosedPrematurely -> RaceOutcome.DOUBLE_CLOSED
            closeCount == 0 -> RaceOutcome.LEAKED
            closeCount == 1 -> RaceOutcome.OK
            else -> RaceOutcome.DOUBLE_CLOSED
        }

    private enum class RaceOutcome { OK, LEAKED, DOUBLE_CLOSED }

    private fun getRequest(): Request =
        Request.builder()
            .method(Method.GET)
            .url(URL("https://api.example.com/"))
            .build()

    private fun mockResponse(
        request: Request,
        code: Int,
    ): Response =
        Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.fromCode(code))
            .build()

    private fun responseWithBody(
        request: Request,
        body: ResponseBody,
    ): Response =
        Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .body(body)
            .build()

    private fun namedExecutor(name: String): ExecutorService =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, name).apply { isDaemon = true }
        }

    private suspend fun Job.joinBounded() {
        withTimeout(TimeUnit.SECONDS.toMillis(FAILSAFE_TIMEOUT_SECONDS)) { join() }
    }

    private fun interruptibleBlockingSseBody(
        enteredRead: CountDownLatch,
        readExited: CountDownLatch,
    ): ResponseBody {
        val gate = CountDownLatch(1)
        val raw =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    enteredRead.countDown()
                    try {
                        gate.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                        return -1L
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw java.io.InterruptedIOException("interrupted").apply { initCause(ie) }
                    } finally {
                        readExited.countDown()
                    }
                }

                override fun close() {
                    gate.countDown()
                }
            }
        val buffered = Io.provider.bufferedSource(raw)
        return object : ResponseBody() {
            override fun mediaType(): MediaType = MediaType.of("text", "event-stream")

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                gate.countDown()
                buffered.close()
            }
        }
    }

    private fun preInterruptedBlockingSseBody(
        enteredRead: CountDownLatch,
        closeReleased: AtomicBoolean,
    ): ResponseBody {
        val raw =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    Thread.currentThread().interrupt()
                    enteredRead.countDown()
                    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_TIMEOUT_SECONDS)
                    while (!closeReleased.get() && System.nanoTime() < deadline) {
                        Thread.yield()
                    }
                    throw IOException("closed")
                }

                override fun close() {
                    closeReleased.set(true)
                }
            }
        val buffered = Io.provider.bufferedSource(raw)
        return object : ResponseBody() {
            override fun mediaType(): MediaType = MediaType.of("text", "event-stream")

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                closeReleased.set(true)
                buffered.close()
            }
        }
    }
}

private fun installBasicMdcAdapter() {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
    field.isAccessible = true
    if (field.get(null) !is BasicMDCAdapter) {
        field.set(null, BasicMDCAdapter())
    }
}

private fun restoreMdcAdapter(adapter: MDCAdapter?) {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
    field.isAccessible = true
    field.set(null, adapter)
}
