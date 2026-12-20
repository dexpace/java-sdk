/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.async.reactor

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
import org.dexpace.sdk.core.http.sse.ServerSentEventReader
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.MDCAdapter
import reactor.core.scheduler.Schedulers
import reactor.test.StepVerifier
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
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
private val FAILSAFE_TIMEOUT: Duration = Duration.ofSeconds(FAILSAFE_TIMEOUT_SECONDS)
private const val RACE_RUNS = 10
private const val RACES_PER_RUN = 1_000

class ReactorTest {
    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `sendMono completes with the response on subscribe`() {
        val sender = Sender { request, _ -> mockResponse(request, 200) }
        StepVerifier.create(sender.sendMono(getRequest()))
            .assertNext { response ->
                response.use { assertEquals(200, it.status.code) }
            }
            .verifyComplete()
    }

    @Test
    fun `sendMono delegates to HttpPipeline`() {
        val transport = FakeHttpTransport()
        transport.respond { request, _ -> mockResponse(request, 201) }
        val pipeline = HttpPipeline.builder(transport).build()
        StepVerifier.create(pipeline.sendMono(getRequest()))
            .assertNext { response ->
                response.use { assertEquals(201, it.status.code) }
            }
            .verifyComplete()
    }

    @Test
    fun `sendMono forwards RequestOptions unchanged`() {
        val seen = AtomicReference<RequestOptions?>()
        val sender =
            Sender { request, options ->
                seen.set(options)
                mockResponse(request, 200)
            }
        val options = RequestOptions.builder().maxRetries(0).timeout(Duration.ofSeconds(5)).build()
        sender.sendMono(getRequest(), options).block(FAILSAFE_TIMEOUT)?.close()
        assertEquals(options, seen.get())
    }

    @Test
    fun `sendMono defaults to sender executor else boundedElastic`() {
        val senderPool = namedExecutor("reactor-sender-pool")
        try {
            val seenConfigured = AtomicReference<String?>()
            val withExecutor =
                object : Sender {
                    override fun executor(): Executor = senderPool

                    override fun send(
                        request: Request,
                        options: RequestOptions,
                    ): Response {
                        seenConfigured.set(Thread.currentThread().name)
                        return mockResponse(request, 200)
                    }
                }
            withExecutor.sendMono(getRequest()).block(FAILSAFE_TIMEOUT)?.close()
            assertEquals("reactor-sender-pool", seenConfigured.get())

            val seenDefault = AtomicReference<String?>()
            val withoutExecutor =
                Sender { request, _ ->
                    seenDefault.set(Thread.currentThread().name)
                    mockResponse(request, 200)
                }
            withoutExecutor.sendMono(getRequest()).block(FAILSAFE_TIMEOUT)?.close()
            assertTrue(
                seenDefault.get().orEmpty().startsWith("boundedElastic-"),
                "expected boundedElastic thread, got ${seenDefault.get()}",
            )
        } finally {
            senderPool.shutdownNow()
        }
    }

    @Test
    fun `sendMono uses explicit executor over sender executor`() {
        val senderPool = namedExecutor("reactor-sender-pool")
        val explicitPool = namedExecutor("reactor-explicit-pool")
        try {
            val seen = AtomicReference<String?>()
            val sender =
                object : Sender {
                    override fun executor(): Executor = senderPool

                    override fun send(
                        request: Request,
                        options: RequestOptions,
                    ): Response {
                        seen.set(Thread.currentThread().name)
                        return mockResponse(request, 200)
                    }
                }
            sender.sendMono(getRequest(), RequestOptions.EMPTY, explicitPool).block(FAILSAFE_TIMEOUT)?.close()
            assertEquals("reactor-explicit-pool", seen.get())
        } finally {
            senderPool.shutdownNow()
            explicitPool.shutdownNow()
        }
    }

    @Test
    fun `sendMono is cold — two subscriptions make two requests`() {
        val subscribeCount = AtomicInteger(0)
        val sender =
            Sender { request, _ ->
                subscribeCount.incrementAndGet()
                mockResponse(request, 200)
            }
        val mono = sender.sendMono(getRequest())
        mono.block(FAILSAFE_TIMEOUT)?.close()
        mono.block(FAILSAFE_TIMEOUT)?.close()
        assertEquals(2, subscribeCount.get(), "each subscription must send its own call")
    }

    @Test
    fun `sendMono surfaces unwrapped errors via onError`() {
        val sentinel = IOException("net")
        val sender =
            object : Sender {
                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response = throw sentinel

                override fun sendAsync(
                    request: Request,
                    options: RequestOptions,
                    executor: Executor,
                ): CompletableFuture<Response> {
                    val future = CompletableFuture<Response>()
                    future.completeExceptionally(sentinel)
                    return future
                }
            }
        StepVerifier.create(sender.sendMono(getRequest()))
            .expectErrorMatches { it === sentinel }
            .verify(FAILSAFE_TIMEOUT)
    }

    @Test
    fun `cancelling sendMono subscription aborts the call at the wire`() {
        WireCancelProbeServer(headersHoldMs = 10_000L).use { probe ->
            OkHttpTransport.builder().build().use { transport ->
                val pipeline = HttpPipeline.builder(transport).build()
                val request = Request.builder().method(Method.GET).url(probe.url("/reactor-cancel")).build()
                val disposable = pipeline.sendMono(request).subscribe({ it.close() }, {})
                try {
                    assertTrue(
                        probe.awaitRequestArrived(FAILSAFE_TIMEOUT_SECONDS * 1_000L),
                        "request must reach probe server",
                    )
                    disposable.dispose()
                    assertTrue(
                        probe.awaitServerDone(3_000L),
                        "disposing Mono must abort the wire exchange before headers",
                    )
                    assertTrue(
                        probe.abortedBeforeHeaders.get(),
                        "disposing Mono must abort the call before headers arrive",
                    )
                } finally {
                    disposable.dispose()
                }
            }
        }
    }

    @Test
    fun `cancelling underlying future terminates sendMono`() {
        val underlying = CompletableFuture<Response>()
        val sender = futureSender(underlying, CountDownLatch(1))
        val mono = sender.sendMono(getRequest())
        StepVerifier.create(mono)
            .then { underlying.cancel(true) }
            .expectError(java.util.concurrent.CancellationException::class.java)
            .verify(FAILSAFE_TIMEOUT)
    }

    @Test
    fun `completion versus Mono dispose race closes every discarded response`() {
        val racePool = Executors.newFixedThreadPool(2)
        try {
            repeat(RACE_RUNS) { runIndex ->
                var leaked = 0
                var doubleClosed = 0
                repeat(RACES_PER_RUN) {
                    val outcome = runSingleMonoDiscardRace(racePool)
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
            racePool.shutdownNow()
        }
    }

    @Test
    fun `Reactor NonBlocking thread running first task is rejected with IllegalStateException`() {
        val transport = FakeHttpTransport()
        transport.respond { request, _ -> mockResponse(request, 200) }
        val pipeline = HttpPipeline.builder(transport).build()
        val parallelExecutor = Executor { command -> Schedulers.parallel().schedule(command) }

        val thrown =
            assertFailsWith<java.util.concurrent.ExecutionException> {
                pipeline.sendAsync(getRequest(), RequestOptions.EMPTY, parallelExecutor)
                    .get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            }
        assertTrue(
            thrown.cause is IllegalStateException,
            "expected IllegalStateException on Reactor NonBlocking thread, got ${thrown.cause}",
        )
        assertEquals(0, transport.callCount, "rejected NonBlocking call must never hit transport")

        StepVerifier.create(pipeline.sendMono(getRequest(), RequestOptions.EMPTY, parallelExecutor))
            .expectError(IllegalStateException::class.java)
            .verify(FAILSAFE_TIMEOUT)
    }

    @Test
    fun `mdc is captured per subscription via MdcPropagator not at assembly time`() {
        LoggerFactory.getLogger(ReactorTest::class.java)
        val originalAdapter = MDC.getMDCAdapter()
        installBasicMdcAdapter()
        try {
            val seenTraceIds = CopyOnWriteArrayList<String?>()
            val transport = FakeHttpTransport()
            transport.respond { request, _ -> mockResponse(request, 200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .onRequest(Position.CALL) { req, _ ->
                        seenTraceIds.add(MDC.get("trace.id"))
                        req
                    }
                    .build()

            MDC.put("trace.id", "assembly-time")
            val mono = pipeline.sendMono(getRequest())

            MDC.put("trace.id", "subscribe-first")
            mono.block(FAILSAFE_TIMEOUT)?.close()
            assertEquals("subscribe-first", MDC.get("trace.id"))

            MDC.put("trace.id", "subscribe-second")
            mono.block(FAILSAFE_TIMEOUT)?.close()
            assertEquals("subscribe-second", MDC.get("trace.id"))

            assertEquals(listOf("subscribe-first", "subscribe-second"), seenTraceIds.toList())
        } finally {
            MDC.clear()
            restoreMdcAdapter(originalAdapter)
        }
    }

    @Test
    fun `toFlux honors request(1) backpressure and does not close caller-owned source`() {
        val reads = AtomicInteger(0)
        val closes = AtomicInteger(0)
        val source = countingChunkSource(listOf("data: one\n\n", "data: two\n\n"), reads, closes)
        val reader = ServerSentEventReader(source)
        StepVerifier.create(reader.toFlux(), 1)
            .assertNext { event ->
                assertEquals(listOf("one"), event.data)
                assertEquals(1, reads.get(), "request(1) must read at most 1 chunk")
            }
            .thenRequest(1)
            .assertNext { event ->
                assertEquals(listOf("two"), event.data)
                assertEquals(2, reads.get(), "second request(1) must read second chunk")
            }
            .thenRequest(1)
            .verifyComplete()
        assertEquals(0, closes.get(), "toFlux must never close the caller-owned source")
    }

    @Test
    fun `toFlux completes immediately on empty source and propagates source exceptions`() {
        val empty = Io.provider.source(ByteArray(0))
        StepVerifier.create(ServerSentEventReader(empty).toFlux())
            .verifyComplete()

        val closes = AtomicInteger(0)
        val failingSource = failingAfterFirstChunkSource("data: ok\n\n", closes)
        StepVerifier.create(ServerSentEventReader(failingSource).toFlux())
            .assertNext { assertEquals(listOf("ok"), it.data) }
            .expectErrorMatches { it is IOException && it.message == "source broken" }
            .verify(FAILSAFE_TIMEOUT)
        assertEquals(0, closes.get(), "toFlux must not close caller-owned source on error")
    }

    @Test
    fun `toFlux rejects a second subscriber with IllegalStateException`() {
        val source = Io.provider.source("data: solo\n\n".toByteArray(Charsets.UTF_8))
        val flux = ServerSentEventReader(source).toFlux()
        StepVerifier.create(flux)
            .assertNext { assertEquals(listOf("solo"), it.data) }
            .verifyComplete()
        StepVerifier.create(flux)
            .expectError(IllegalStateException::class.java)
            .verify(FAILSAFE_TIMEOUT)
    }

    @Test
    fun `serverSentEvents sends one call per subscription and closes response on completion`() {
        val requests = AtomicInteger(0)
        val bodies = CopyOnWriteArrayList<CloseCountingResponseBody>()
        val sender =
            Sender { request, _ ->
                val n = requests.incrementAndGet()
                val body = CloseCountingResponseBody.ofText("data: s$n-a\n\ndata: s$n-b\n\n")
                bodies.add(body)
                responseWithBody(request, body)
            }
        val flux = sender.serverSentEvents(getRequest())
        StepVerifier.create(flux)
            .assertNext { assertEquals(listOf("s1-a"), it.data) }
            .assertNext { assertEquals(listOf("s1-b"), it.data) }
            .verifyComplete()
        StepVerifier.create(flux)
            .assertNext { assertEquals(listOf("s2-a"), it.data) }
            .assertNext { assertEquals(listOf("s2-b"), it.data) }
            .verifyComplete()
        assertEquals(2, requests.get())
        assertEquals(listOf(1, 1), bodies.map { it.closeCount })
    }

    @Test
    fun `serverSentEvents fails on an error status instead of reading its body as events`() {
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
        val failure = assertFailsWith<HttpException> { sender.serverSentEvents(getRequest()).collectList().block() }
        assertEquals(401, failure.status.code)
        assertTrue(body.closeCount >= 1, "the error response is closed")
    }

    @Test
    fun `serverSentEvents reads on boundedElastic when requested from parallel`() {
        val readThread = AtomicReference<String?>()
        val sender =
            Sender { request, _ ->
                responseWithBody(request, threadRecordingSseBody("data: hi\n\n", readThread))
            }
        val subscriberThread = AtomicReference<String?>()
        val done = CountDownLatch(1)
        val received = CopyOnWriteArrayList<ServerSentEvent>()
        Schedulers.parallel().schedule {
            subscriberThread.set(Thread.currentThread().name)
            sender.serverSentEvents(getRequest())
                .subscribe(
                    { received.add(it) },
                    { done.countDown() },
                    { done.countDown() },
                )
        }
        assertTrue(done.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertEquals(listOf(listOf("hi")), received.map { it.data })
        assertTrue(
            readThread.get().orEmpty().startsWith("boundedElastic-"),
            "expected read on boundedElastic, got ${readThread.get()}",
        )
        assertNotEquals(subscriberThread.get(), readThread.get())
    }

    @Test
    fun `serverSentEvents honors request(1) backpressure and closes response on cancel`() {
        val reads = AtomicInteger(0)
        val closes = AtomicInteger(0)
        val body =
            countingChunkSseBody(
                listOf("data: one\n\n", "data: two\n\n", "data: three\n\n"),
                reads,
                closes,
            )
        val sender = Sender { request, _ -> responseWithBody(request, body) }
        StepVerifier.create(sender.serverSentEvents(getRequest()), 1)
            .assertNext { event ->
                assertEquals(listOf("one"), event.data)
                assertEquals(1, reads.get(), "request(1) must read at most 1 chunk")
            }
            .thenCancel()
            .verify(FAILSAFE_TIMEOUT)
        assertEquals(1, closes.get(), "cancelling Flux must close response once")
    }

    @Test
    fun `serverSentEvents closes response on mid-stream error`() {
        val closes = AtomicInteger(0)
        val body = failingAfterFirstEventSseBody("data: first\n\n", closes)
        val sender = Sender { request, _ -> responseWithBody(request, body) }
        StepVerifier.create(sender.serverSentEvents(getRequest()))
            .assertNext { assertEquals(listOf("first"), it.data) }
            .expectErrorMatches { it is IOException && it.message == "stream broken" }
            .verify(FAILSAFE_TIMEOUT)
        assertEquals(1, closes.get(), "mid-stream error must close response once")
    }

    @Test
    fun `serverSentEvents cancel mid-stream aborts blocked read on OkHttp`() {
        StalledSseProbeServer().use { probe ->
            OkHttpTransport.builder().readTimeout(Duration.ZERO).build().use { transport ->
                val pipeline = HttpPipeline.builder(transport).build()
                val request = Request.builder().method(Method.GET).url(probe.url("/sse")).build()
                val firstSeen = CountDownLatch(1)
                val disposable =
                    pipeline.serverSentEvents(request)
                        .subscribe({ firstSeen.countDown() }, {})
                try {
                    assertTrue(firstSeen.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
                    disposable.dispose()
                    assertTrue(
                        probe.awaitClientDisconnected(6_000L),
                        "disposing stalled SSE Flux must close the socket promptly",
                    )
                } finally {
                    disposable.dispose()
                }
            }
        }
    }

    @Test
    fun `serverSentEvents handles null response body cleanly`() {
        val sender = Sender { request, _ -> mockResponse(request, 204) }
        StepVerifier.create(sender.serverSentEvents(getRequest()))
            .verifyComplete()
    }

    private fun runSingleMonoDiscardRace(racePool: ExecutorService): RaceOutcome {
        val future = CompletableFuture<Response>()
        val body = CloseCountingResponseBody.ofText("race")
        val response = responseWithBody(getRequest(), body)
        val subscribed = CountDownLatch(1)
        val sender = futureSender(future, subscribed)
        val subRef = AtomicReference<Subscription?>()
        val deliveredClosedPrematurely = AtomicBoolean(false)
        val subscriber = recordingSubscriber(subRef, body, deliveredClosedPrematurely)
        sender.sendMono(getRequest(), RequestOptions.EMPTY, Executor { it.run() }).subscribe(subscriber)
        assertTrue(subscribed.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        val subscription = checkNotNull(subRef.get()) { "onSubscribe must run synchronously" }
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
                subscription.cancel()
            }
        completeTask.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        cancelTask.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        return classifyRaceOutcome(deliveredClosedPrematurely.get(), body.closeCount)
    }

    private fun recordingSubscriber(
        subRef: AtomicReference<Subscription?>,
        body: CloseCountingResponseBody,
        deliveredClosedPrematurely: AtomicBoolean,
    ): Subscriber<Response> =
        object : Subscriber<Response> {
            override fun onSubscribe(s: Subscription) {
                subRef.set(s)
                s.request(Long.MAX_VALUE)
            }

            override fun onNext(t: Response) {
                if (body.closeCount != 0) {
                    deliveredClosedPrematurely.set(true)
                }
                t.close()
            }

            override fun onError(t: Throwable) {
                // Expected if cancelled before completion.
            }

            override fun onComplete() {
                // Normal completion.
            }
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

    private fun countingChunkSource(
        chunks: List<String>,
        reads: AtomicInteger,
        closes: AtomicInteger,
    ): BufferedSource {
        val index = AtomicInteger(0)
        val raw =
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
                    closes.incrementAndGet()
                }
            }
        return Io.provider.bufferedSource(raw)
    }

    private fun failingAfterFirstChunkSource(
        firstChunk: String,
        closes: AtomicInteger,
    ): BufferedSource {
        val step = AtomicInteger(0)
        val raw =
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
                    throw IOException("source broken")
                }

                override fun close() {
                    closes.incrementAndGet()
                }
            }
        return Io.provider.bufferedSource(raw)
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
        val dummySourceCloses = AtomicInteger(0)
        val buffered = countingChunkSource(chunks, reads, dummySourceCloses)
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
        val raw =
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
        val buffered = Io.provider.bufferedSource(raw)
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
            serverSocket.accept().use { socket ->
                val input = socket.getInputStream()
                readHeaders(input)
                arrived.countDown()
                if (watchForDisconnect(socket, input)) {
                    abortedBeforeHeaders.set(true)
                }
            }
        } catch (_: IOException) {
            // Closed during teardown.
        } finally {
            done.countDown()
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
