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
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.dexpace.sdk.core.client.Sender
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
import org.dexpace.sdk.core.http.response.exception.HttpException
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.MDCAdapter
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

private const val FAILSAFE_TIMEOUT_SECONDS = 30L
private const val RACE_RUNS = 10
private const val RACES_PER_RUN = 1_000

class CoroutinesTest {
    @BeforeTest
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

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
                object : Sender {
                    override fun send(
                        request: Request,
                        options: RequestOptions,
                    ): Response = throw IOException("net")

                    override fun sendAsync(
                        request: Request,
                        options: RequestOptions,
                        executor: Executor,
                    ): CompletableFuture<Response> =
                        CompletableFuture<Response>().apply { completeExceptionally(IOException("net")) }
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
                object : Sender {
                    override fun send(
                        request: Request,
                        options: RequestOptions,
                    ): Response = error("unused")

                    override fun sendAsync(
                        request: Request,
                        options: RequestOptions,
                        executor: Executor,
                    ): CompletableFuture<Response> {
                        started.countDown()
                        return underlying
                    }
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
            job.join()
            assertTrue(caught.get() is CancellationException, "expected CancellationException, got ${caught.get()}")
        }

    @Test
    fun `cancelling coroutine aborts the call at the wire`() =
        runBlocking {
            WireCancelProbeServer(headersHoldMs = 10_000L).use { probe ->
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
                    job.join()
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
                            val body = threadRecordingSseBody("data: hi\n\n", readThread)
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
    fun `serverSentEvents honors backpressure and closes response on partial take`() =
        runBlocking {
            val chunkReads = AtomicInteger(0)
            val closed = AtomicInteger(0)
            val body =
                countingChunkSseBody(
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
            val body = failingAfterFirstEventSseBody("data: first\n\n", closed)
            val sender = Sender { request, _ -> responseWithBody(request, body) }
            val seen = ArrayList<ServerSentEvent>()
            val thrown =
                assertFailsWith<IOException> {
                    sender.serverSentEvents(getRequest()).collect { seen.add(it) }
                }
            assertEquals("stream broken", thrown.message)
            assertEquals(1, seen.size)
            assertEquals(1, closed.get(), "response must close once on mid-stream error")
        }

    @Test
    fun `serverSentEvents cancellation mid-stream aborts blocked read and closes response`() =
        runBlocking {
            StalledSseProbeServer().use { probe ->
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
                    job.join()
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
    fun `serverSentEvents fails on a non-2xx status that is not an error`() =
        runBlocking {
            val sender = Sender { request, _ -> mockResponse(request, 304) }
            val failure = assertFailsWith<IOException> { sender.serverSentEvents(getRequest()).toList() }
            assertTrue(failure.message.orEmpty().contains("304"), failure.message)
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
                job.join()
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
                job.join()
                assertTrue(
                    flagAfterRead.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS),
                    "pre-existing interrupt on worker must survive ReadCancelState exit",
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
        while (future.numberOfDependents == 0 && !future.isDone) {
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
        runBlocking { job.join() }

        return classifyRaceOutcome(deliveredClosedPrematurely.get(), body.closeCount)
    }

    private fun futureSender(
        future: CompletableFuture<Response>,
        subscribed: CountDownLatch,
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
            ): CompletableFuture<Response> {
                subscribed.countDown()
                return future
            }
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

    private fun threadRecordingSseBody(
        text: String,
        readThread: AtomicReference<String?>,
    ): ResponseBody {
        val delegate = Io.provider.source(text.toByteArray(Charsets.UTF_8))
        val recordingSource =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    readThread.compareAndSet(null, Thread.currentThread().name)
                    return delegate.read(sink, byteCount)
                }

                override fun close() {
                    delegate.close()
                }
            }
        val buffered = Io.provider.bufferedSource(recordingSource)
        return object : ResponseBody() {
            override fun mediaType(): MediaType = MediaType.of("text", "event-stream")

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                buffered.close()
            }
        }
    }

    private fun countingChunkSseBody(
        chunks: List<String>,
        reads: AtomicInteger,
        closes: AtomicInteger,
    ): ResponseBody {
        val index = AtomicInteger(0)
        val source =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    val i = index.getAndIncrement()
                    if (i >= chunks.size) {
                        return -1L
                    }
                    reads.incrementAndGet()
                    val bytes = chunks[i].toByteArray(Charsets.UTF_8)
                    sink.write(bytes, 0, bytes.size)
                    return bytes.size.toLong()
                }

                override fun close() {
                    // Handled by ResponseBody.close().
                }
            }
        val buffered = Io.provider.bufferedSource(source)
        return object : ResponseBody() {
            override fun mediaType(): MediaType = MediaType.of("text", "event-stream")

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                closes.incrementAndGet()
                buffered.close()
            }
        }
    }

    private fun failingAfterFirstEventSseBody(
        firstChunk: String,
        closes: AtomicInteger,
    ): ResponseBody {
        val step = AtomicInteger(0)
        val source =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (step.getAndIncrement() == 0) {
                        val bytes = firstChunk.toByteArray(Charsets.UTF_8)
                        sink.write(bytes, 0, bytes.size)
                        return bytes.size.toLong()
                    }
                    throw IOException("stream broken")
                }

                override fun close() {
                    // Handled by ResponseBody.close().
                }
            }
        val buffered = Io.provider.bufferedSource(source)
        return object : ResponseBody() {
            override fun mediaType(): MediaType = MediaType.of("text", "event-stream")

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                closes.incrementAndGet()
                buffered.close()
            }
        }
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

private class WireCancelProbeServer(
    private val headersHoldMs: Long,
) : AutoCloseable {
    private val serverSocket = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
    private val arrived = CountDownLatch(1)
    private val done = CountDownLatch(1)
    val abortedBeforeHeaders: AtomicBoolean = AtomicBoolean(false)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    init {
        executor.execute { serve() }
    }

    fun url(path: String): URL = URL("http://127.0.0.1:${serverSocket.localPort}$path")

    fun awaitRequestArrived(timeoutMs: Long): Boolean = arrived.await(timeoutMs, TimeUnit.MILLISECONDS)

    fun awaitServerDone(timeoutMs: Long): Boolean = done.await(timeoutMs, TimeUnit.MILLISECONDS)

    private fun serve() {
        try {
            serverSocket.accept().use { socket -> handleConnection(socket) }
        } catch (_: IOException) {
            // Closed during teardown.
        } finally {
            done.countDown()
        }
    }

    private fun handleConnection(socket: Socket) {
        val input = socket.getInputStream()
        readHeaders(input)
        arrived.countDown()
        if (watchForDisconnect(socket, input)) {
            abortedBeforeHeaders.set(true)
        }
    }

    private fun readHeaders(input: java.io.InputStream) {
        var state = 0
        while (state < 4) {
            val b = input.read()
            if (b == -1) {
                return
            }
            state =
                when {
                    (state == 0 || state == 2) && b == '\r'.code -> state + 1
                    (state == 1 || state == 3) && b == '\n'.code -> state + 1
                    b == '\r'.code -> 1
                    else -> 0
                }
        }
    }

    private fun watchForDisconnect(
        socket: Socket,
        input: java.io.InputStream,
    ): Boolean {
        socket.soTimeout = 50
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(headersHoldMs)
        while (System.nanoTime() < deadline) {
            try {
                if (input.read() == -1) {
                    return true
                }
            } catch (_: SocketTimeoutException) {
                // Still holding headers.
            } catch (_: IOException) {
                return true
            }
        }
        return false
    }

    override fun close() {
        try {
            serverSocket.close()
        } catch (_: IOException) {
            // Ignore close failures on teardown.
        }
        executor.shutdownNow()
    }
}

private class StalledSseProbeServer : AutoCloseable {
    private val serverSocket = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
    private val disconnected = CountDownLatch(1)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    init {
        executor.execute { serve() }
    }

    fun url(path: String): URL = URL("http://127.0.0.1:${serverSocket.localPort}$path")

    fun awaitClientDisconnected(timeoutMs: Long): Boolean = disconnected.await(timeoutMs, TimeUnit.MILLISECONDS)

    private fun serve() {
        try {
            serverSocket.accept().use { socket ->
                val input = socket.getInputStream()
                drainHeaders(input)
                val out = socket.getOutputStream()
                val header =
                    "HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nConnection: close\r\n\r\n"
                out.write(header.toByteArray(Charsets.US_ASCII))
                out.write("data: first\n\n".toByteArray(Charsets.UTF_8))
                out.flush()
                socket.soTimeout = 50
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L)
                while (System.nanoTime() < deadline) {
                    try {
                        if (input.read() == -1) {
                            disconnected.countDown()
                            return
                        }
                    } catch (_: SocketTimeoutException) {
                        // Keep waiting for disconnect.
                    } catch (_: IOException) {
                        disconnected.countDown()
                        return
                    }
                }
            }
        } catch (_: IOException) {
            disconnected.countDown()
        }
    }

    private fun drainHeaders(input: java.io.InputStream) {
        var state = 0
        while (state < 4) {
            val b = input.read()
            if (b == -1) {
                return
            }
            state =
                when {
                    (state == 0 || state == 2) && b == '\r'.code -> state + 1
                    (state == 1 || state == 3) && b == '\n'.code -> state + 1
                    b == '\r'.code -> 1
                    else -> 0
                }
        }
    }

    override fun close() {
        try {
            serverSocket.close()
        } catch (_: IOException) {
            // Ignore close failures on teardown.
        }
        executor.shutdownNow()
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
