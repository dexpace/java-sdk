/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.async.netty

import io.netty.util.concurrent.DefaultEventExecutor
import io.netty.util.concurrent.DefaultEventExecutorGroup
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import org.dexpace.sdk.plugin.testing.WireCancelProbeServer
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.MDCAdapter
import java.io.IOException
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
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

private const val FAILSAFE_TIMEOUT_SECONDS = 30L
private const val RACE_RUNS = 10
private const val RACES_PER_RUN = 1_000

class NettyTest {
    private val promiseExecutor = DefaultEventExecutor()
    private val workerExecutor: ExecutorService = namedExecutor("netty-sdk-worker")

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    @AfterTest
    fun shutdown() {
        promiseExecutor.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        workerExecutor.shutdownNow()
    }

    @Test
    fun `sendNetty bridges Sender sendAsync onto Netty promise on promiseExecutor`() {
        val seenWorker = AtomicReference<String?>()
        val sender =
            Sender { request, _ ->
                seenWorker.set(Thread.currentThread().name)
                mockResponse(request, 200)
            }
        val listenerInEventLoop = AtomicBoolean(false)
        val listenerDone = CountDownLatch(1)
        val future = sender.sendNetty(getRequest(), promiseExecutor, RequestOptions.EMPTY, workerExecutor)
        future.addListener {
            listenerInEventLoop.set(promiseExecutor.inEventLoop())
            listenerDone.countDown()
        }
        assertTrue(future.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue(listenerDone.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue(future.isSuccess)
        future.now.use { assertEquals(200, it.status.code) }
        assertEquals("netty-sdk-worker", seenWorker.get())
        assertTrue(listenerInEventLoop.get(), "Netty listeners must fire on promiseExecutor")
    }

    @Test
    fun `sendNetty uses sender executor when explicit executor is null`() {
        val transport = FakeHttpTransport()
        transport.respond { request, _ -> mockResponse(request, 201) }
        val pipeline = HttpPipeline.builder(transport).executor(workerExecutor).build()
        val future = pipeline.sendNetty(getRequest(), promiseExecutor)
        assertTrue(future.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue(future.isSuccess)
        future.now.use { assertEquals(201, it.status.code) }
    }

    @Test
    fun `sendNetty fails synchronously with IllegalStateException when no executor is configured`() {
        val transport = FakeHttpTransport()
        transport.respond { request, _ -> mockResponse(request, 200) }
        val pipeline = HttpPipeline.builder(transport).build()
        assertFailsWith<IllegalStateException> {
            pipeline.sendNetty(getRequest(), promiseExecutor)
        }
        assertEquals(0, transport.callCount, "missing executor must fail before reaching transport")
    }

    @Test
    fun `Netty EventExecutor is rejected synchronously by sendAsync and sendNetty`() {
        val transport = FakeHttpTransport()
        transport.respond { request, _ -> mockResponse(request, 200) }
        val pipeline = HttpPipeline.builder(transport).build()
        assertFailsWith<IllegalStateException> {
            pipeline.sendAsync(getRequest(), RequestOptions.EMPTY, promiseExecutor)
        }
        assertFailsWith<IllegalStateException> {
            pipeline.sendNetty(getRequest(), promiseExecutor, RequestOptions.EMPTY, promiseExecutor)
        }
        val group = DefaultEventExecutorGroup(1)
        try {
            assertFailsWith<IllegalStateException> {
                pipeline.sendAsync(getRequest(), RequestOptions.EMPTY, group)
            }
            assertFailsWith<IllegalStateException> {
                pipeline.sendNetty(getRequest(), promiseExecutor, RequestOptions.EMPTY, group)
            }
        } finally {
            group.shutdownGracefully(0, 0, TimeUnit.SECONDS).await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }
        assertEquals(0, transport.callCount, "rejected event-loop executor must never hit transport")
    }

    @Test
    fun `sendNetty forwards RequestOptions unchanged`() {
        val seen = AtomicReference<RequestOptions?>()
        val sender =
            Sender { request, options ->
                seen.set(options)
                mockResponse(request, 200)
            }
        val options = RequestOptions.builder().maxRetries(0).timeout(Duration.ofSeconds(5)).build()
        val future = sender.sendNetty(getRequest(), promiseExecutor, options, workerExecutor)
        assertTrue(future.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        future.now.close()
        assertEquals(options, seen.get())
    }

    @Test
    fun `sendNetty unwraps CompletionException into original failure`() {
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
        val future = sender.sendNetty(getRequest(), promiseExecutor, RequestOptions.EMPTY, workerExecutor)
        assertTrue(future.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertFalse(future.isSuccess)
        assertSame(sentinel, future.cause())
    }

    @Test
    fun `cancelling Netty future aborts the call at the wire`() {
        WireCancelProbeServer(headersHoldMs = 10_000L).use { probe ->
            OkHttpTransport.builder().build().use { transport ->
                val pipeline = HttpPipeline.builder(transport).executor(workerExecutor).build()
                val request = Request.builder().method(Method.GET).url(probe.url("/netty-cancel")).build()
                val nettyFuture = pipeline.sendNetty(request, promiseExecutor)
                assertTrue(
                    probe.awaitRequestArrived(FAILSAFE_TIMEOUT_SECONDS * 1_000L),
                    "request must reach probe server",
                )
                nettyFuture.cancel(false)
                assertTrue(
                    probe.awaitServerDone(3_000L),
                    "cancelling Netty future must abort the wire exchange before headers",
                )
                assertTrue(
                    probe.abortedBeforeHeaders.get(),
                    "cancelling Netty future must abort the call before headers arrive",
                )
            }
        }
    }

    @Test
    fun `cancelling underlying future cancels Netty promise`() {
        val sourceFuture = CompletableFuture<Response>()
        val sender = futureSender(sourceFuture)
        val nettyFuture = sender.sendNetty(getRequest(), promiseExecutor, RequestOptions.EMPTY, workerExecutor)
        sourceFuture.cancel(true)
        assertTrue(nettyFuture.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        assertTrue(nettyFuture.isCancelled, "cancelling underlying future must cancel Netty promise")
    }

    @Test
    fun `a Sender completing with a null response fails the Netty future`() {
        // A future completing with no response is a broken Sender (ASYNC-1, PIPE-57): the promise fails
        // with a message naming that, rather than succeeding with null.
        val sourceFuture = CompletableFuture<Response>()
        val nettyFuture =
            futureSender(sourceFuture).sendNetty(getRequest(), promiseExecutor, RequestOptions.EMPTY, workerExecutor)
        sourceFuture.complete(null)
        assertTrue(nettyFuture.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        val cause = assertIs<IllegalStateException>(nettyFuture.cause())
        assertEquals("Sender completed with null response", cause.message)
    }

    @Test
    fun `completion versus Netty cancel race closes every orphaned response`() {
        val racePool = Executors.newFixedThreadPool(2)
        try {
            repeat(RACE_RUNS) { runIndex ->
                var leaked = 0
                var doubleClosed = 0
                repeat(RACES_PER_RUN) {
                    val outcome = runSingleNettyCancelRace(racePool)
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
    fun `mdc propagates from caller to pipeline hook via MdcPropagator`() {
        LoggerFactory.getLogger(NettyTest::class.java)
        val originalAdapter = MDC.getMDCAdapter()
        installBasicMdcAdapter()
        MDC.put("trace.id", "netty-propagator-test")
        try {
            val seenInHook = AtomicReference<String?>()
            val transport = FakeHttpTransport()
            transport.respond { request, _ -> mockResponse(request, 200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(workerExecutor)
                    .onRequest(Position.CALL) { req, _ ->
                        seenInHook.set(MDC.get("trace.id"))
                        req
                    }
                    .build()
            val future = pipeline.sendNetty(getRequest(), promiseExecutor)
            assertTrue(future.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            future.now.close()
            assertEquals("netty-propagator-test", seenInHook.get())
            assertEquals("netty-propagator-test", MDC.get("trace.id"))
        } finally {
            MDC.clear()
            restoreMdcAdapter(originalAdapter)
        }
    }

    private fun runSingleNettyCancelRace(racePool: ExecutorService): RaceOutcome {
        val sourceFuture = CompletableFuture<Response>()
        val body = CloseCountingResponseBody.ofText("netty-race")
        val response = responseWithBody(getRequest(), body)
        val sender = futureSender(sourceFuture)
        val nettyFuture = sender.sendNetty(getRequest(), promiseExecutor, RequestOptions.EMPTY, workerExecutor)

        val barrier = CyclicBarrier(2)
        val completeTask =
            racePool.submit {
                barrier.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                if (!sourceFuture.complete(response)) {
                    response.close()
                }
            }
        val cancelTask =
            racePool.submit {
                barrier.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                nettyFuture.cancel(false)
            }
        completeTask.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        cancelTask.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        assertTrue(nettyFuture.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        // The cancel's listener runs on the event loop and cancels the source, and a cancel can run the
        // source's pending completion action itself, closing the orphan there after complete() has
        // returned. The listener was queued before the cancel returned, so a task queued now runs
        // after it, and the close it may run has happened by then.
        assertTrue(promiseExecutor.submit {}.await(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))

        var deliveredClosedPrematurely = false
        if (nettyFuture.isSuccess) {
            val delivered = nettyFuture.now
            if (body.closeCount != 0) {
                deliveredClosedPrematurely = true
            }
            delivered.close()
        }
        return classifyRaceOutcome(deliveredClosedPrematurely, body.closeCount)
    }

    private fun futureSender(future: CompletableFuture<Response>): Sender =
        object : Sender {
            override fun send(
                request: Request,
                options: RequestOptions,
            ): Response = error("unused")

            override fun sendAsync(
                request: Request,
                options: RequestOptions,
                executor: Executor,
            ): CompletableFuture<Response> = future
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
