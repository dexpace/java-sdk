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
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.buffer
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.http.response.fireAbortHandle
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What still reaches the exchange of a response once the call that sent it has ended (PIPE-43, SSE-31). */
class AbortHandleTest {
    private val sampleReq = TestExecutors.sampleRequest("/abort-handle")

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private enum class Settle(
        val apply: (CompletableFuture<String>) -> Unit,
    ) {
        CANCEL({ it.cancel(false) }),
        COMPLETE({ it.complete("mine") }),
        COMPLETE_EXCEPTIONALLY({ it.completeExceptionally(IllegalStateException("mine")) }),
        OBTRUDE_VALUE({ it.obtrudeValue("mine") }),
        OBTRUDE_EXCEPTION({ it.obtrudeException(IllegalStateException("mine")) }),
    }

    @Test
    fun `settling a handler's future from outside aborts the exchange its running handler reads`() {
        for (settle in Settle.values()) {
            val pool = Executors.newSingleThreadExecutor()
            try {
                val body = CloseCountingResponseBody.ofText("slow")
                val inHandler = CountDownLatch(1)
                val aborted = CountDownLatch(1)
                val pipeline =
                    HttpPipeline.builder(abortSignallingTransport(aborted, body)).executor(pool).build()
                val future =
                    pipeline.sendAsync(
                        sampleReq,
                        ResponseHandler {
                            inHandler.countDown()
                            // Stands in for a body read that only the transport's abort ends.
                            check(aborted.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)) { "never aborted" }
                            "handled"
                        },
                    )
                assertTrue(inHandler.await(FAILSAFE_SECONDS, TimeUnit.SECONDS), "$settle")
                settle.apply(future)
                assertEquals(0L, aborted.count, "$settle: the exchange was not aborted")
                pool.submit {}.get(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                assertEquals(1, body.closeCount, "$settle")
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun `cancelling a handler's future as its handler starts never leaves the handler reading (10000 races)`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(RACES) { race ->
                val body = CloseCountingResponseBody.ofText("slow")
                val aborted = CountDownLatch(1)
                val barrier = CyclicBarrier(2)
                val stuck = AtomicBoolean(false)
                val pipeline =
                    HttpPipeline.builder(abortSignallingTransport(aborted, body))
                        .executor { task ->
                            pool.execute {
                                barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                                task.run()
                            }
                        }.build()
                val future =
                    pipeline.sendAsync(
                        sampleReq,
                        ResponseHandler { stuck.set(!aborted.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)) },
                    )
                barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                barrier.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                future.cancel(false)
                val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
                while (body.closeCount == 0 && System.nanoTime() < end) {
                    Thread.yield()
                }
                assertFalse(stuck.get(), "race $race")
                assertEquals(1, body.closeCount, "race $race")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `settling a handler's future after its handler returned aborts nothing`() {
        val aborts = AtomicInteger()
        val pipeline = HttpPipeline.builder(countingTransport(aborts)).executor { it.run() }.build()
        val future = pipeline.sendAsync(sampleReq, ResponseHandler { it.status.code })
        assertEquals(200, future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        future.cancel(true)
        future.obtrudeValue(1)
        assertEquals(0, aborts.get())
    }

    @Test
    fun `a side call's response returned by an interceptor keeps its own exchange's abort`() {
        TestExecutors.forEachDriver { send, driver ->
            val aborts = AtomicInteger()
            val pipeline =
                HttpPipeline.builder(countingTransport(aborts))
                    .intercept(Position.CALL) { req, chain -> chain.call.sendSubrequest(req) }
                    .build()
            val response = send(pipeline, sampleReq)
            response.fireAbortHandle()
            assertEquals(1, aborts.get(), driver)
            response.close()
        }
    }

    @Test
    fun `a rebuilt side response and one from another sender keep their exchange's abort`() {
        TestExecutors.forEachDriver { send, driver ->
            val aborts = AtomicInteger()
            val other = Sender.of(countingTransport(aborts))
            val rebuilt =
                HttpPipeline.builder(countingTransport(aborts))
                    .intercept(Position.CALL) { req, chain ->
                        chain.call.sendSubrequest(req).newBuilder().addHeader("X-Side", "1").build()
                    }.build()
            val foreign =
                HttpPipeline.builder(countingTransport(AtomicInteger()))
                    .intercept(Position.CALL) { req, _ -> other.send(req, ONE_MINUTE) }
                    .build()
            for (pipeline in listOf(rebuilt, foreign)) {
                aborts.set(0)
                val response = send(pipeline, sampleReq)
                response.fireAbortHandle()
                assertEquals(1, aborts.get(), driver)
                response.close()
            }
        }
    }

    @Test
    fun `a side response sent in place of an expired attempt is delivered with its exchange live`() {
        val clock = ManualClock()
        val sideAborts = AtomicInteger()
        val transport =
            FakeHttpTransport().respond { req, call ->
                call.onAbort { sideAborts.incrementAndGet() }
                TestExecutors.okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    // The attempt expires here, at the one stage it waits for; a side request has no Auth.
                    TestExecutors.authAwaiting {
                        clock.advance(Duration.ofSeconds(2))
                        CompletableFuture()
                    },
                )
                .intercept(Position.CALL) { req, chain ->
                    try {
                        chain.proceed(req)
                    } catch (_: NetworkException) {
                        chain.call.sendSubrequest(req)
                    }
                }.build()
        val options = RequestOptions.builder().attemptTimeout(Duration.ofSeconds(1)).maxRetries(0).build()

        val response = pipeline.send(sampleReq, options)
        assertEquals(0, sideAborts.get(), "delivering the side response must not abort it")
        response.fireAbortHandle()
        assertEquals(1, sideAborts.get())
        response.close()
    }

    @Test
    fun `a hook on the call runs with the abort of the exchange a returned response came from`() {
        TestExecutors.forEachDriver { send, driver ->
            val exchangeAborts = AtomicInteger()
            val callAborts = AtomicInteger()
            val pipeline =
                HttpPipeline.builder(countingTransport(exchangeAborts))
                    .intercept(Position.CALL) { req, chain ->
                        chain.call.onAbort { callAborts.incrementAndGet() }
                        chain.call.sendSubrequest(req)
                    }.build()
            val response = send(pipeline, sampleReq)
            response.fireAbortHandle()
            assertEquals(1, callAborts.get(), "$driver: the hooks live until the response is closed (CALL-7)")
            assertEquals(1, exchangeAborts.get(), driver)
            response.close()
        }
    }

    @Test
    fun `closing a response from another exchange drops the hooks of both`() {
        val aborts = AtomicInteger()
        val pipeline =
            HttpPipeline.builder(countingTransport(aborts))
                .intercept(Position.CALL) { req, chain ->
                    chain.call.onAbort { aborts.incrementAndGet() }
                    chain.call.sendSubrequest(req)
                }.build()
        val response = pipeline.send(sampleReq)
        val handle = response.abortHandle
        response.close()
        fireAbortHandle(handle)
        assertEquals(0, aborts.get())
    }

    @Test
    fun `a side response given the main one's body reaches the main exchange`() {
        val mainAborts = AtomicInteger()
        val sideAborts = AtomicInteger()
        val transport =
            HttpTransport { req, call ->
                val aborts = if (call.isSideCall) sideAborts else mainAborts
                call.onAbort { aborts.incrementAndGet() }
                TestExecutors.okResponse(req)
            }
        TestExecutors.forEachDriver { send, driver ->
            mainAborts.set(0)
            val pipeline =
                HttpPipeline.builder(transport)
                    .intercept(Position.CALL) { req, chain ->
                        val main = chain.proceed(req)
                        chain.call.sendSubrequest(req).newBuilder().body(main.body).build()
                    }.build()
            send(pipeline, sampleReq).fireAbortHandle()
            assertEquals(1, mainAborts.get(), driver)
        }
    }

    @Test
    fun `closing a copy with no body or another one leaves the response it came from abortable`() {
        val copies =
            mapOf<String, (Response) -> Response>(
                "no body" to { it.newBuilder().body(null).build() },
                "another body" to { it.newBuilder().body(CloseCountingResponseBody.ofText("copy")).build() },
                "a copy of such a copy" to { response ->
                    val copy = response.newBuilder().body(CloseCountingResponseBody.ofText("copy")).build()
                    copy.newBuilder().addHeader("X-Copy", "1").build()
                },
            )
        for ((name, copyOf) in copies) {
            val aborts = AtomicInteger()
            val delivered = HttpPipeline.builder(countingTransport(aborts)).build().send(sampleReq)
            copyOf(delivered).close()
            assertEquals(0, aborts.get(), name)
            delivered.fireAbortHandle()
            assertEquals(1, aborts.get(), "$name: the exchange is still open")
            delivered.close()
        }
    }

    @Test
    fun `a cached body delivered in a new copy each time links none of those calls together`() {
        val deliveries = ArrayList<Int>()
        var cachedBody: ResponseBody? = null
        val pipeline =
            HttpPipeline.builder(countingTransport(AtomicInteger()))
                .intercept(Position.CALL) { req, chain ->
                    val delivery = deliveries.size + 1
                    deliveries.add(delivery)
                    chain.call.onAbort { deliveries.add(-delivery) }
                    // As an ETag cache answers a 304: the network's response with the kept body.
                    val network = chain.proceed(req)
                    val kept = cachedBody ?: checkNotNull(network.buffer(MAX_BUFFERED).body).also { cachedBody = it }
                    network.newBuilder().body(kept).build()
                }.build()
        // Read but not closed, as `response.body.string()` leaves it.
        repeat(DELIVERIES - 1) { pipeline.send(sampleReq) }
        val last = pipeline.send(sampleReq)
        assertTrue(last.abortHandle is Call, "a delivery must hold only its own call: ${last.abortHandle}")
        last.fireAbortHandle()
        assertEquals(listOf(-DELIVERIES), deliveries.filter { it < 0 })
    }

    @Test
    fun `a response a nested pipeline hands to every call links none of those calls together`() {
        for (isCopied in listOf(false, true)) {
            val exchangeAborts = AtomicInteger()
            var cached: Response? = null
            val nested =
                HttpPipeline.builder(countingTransport(exchangeAborts))
                    .intercept(Position.CALL) { req, chain ->
                        val kept = cached ?: chain.proceed(req)
                        val answer = if (isCopied) kept.newBuilder().setHeader("Age", "1").build() else kept
                        answer.also { cached = it }
                    }.build()
            val outer = HttpPipeline.builder(nested.asTransport()).build()
            // Never closed. A chain this long overflows the stack when an abort follows it.
            repeat(NESTED_DELIVERIES) { outer.send(sampleReq) }
            outer.send(sampleReq).fireAbortHandle()
            assertEquals(1, exchangeAborts.get(), "copied=$isCopied: the exchange behind the cached response")
        }
    }

    @Test
    fun `a new response around an earlier call's body belongs to the call that delivers it`() {
        val calls = ArrayList<Int>()
        var body: ResponseBody? = null
        val pipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> TestExecutors.okResponse(req) })
                .intercept(Position.CALL) { req, chain ->
                    val delivery = calls.size + 1
                    calls.add(delivery)
                    chain.call.onAbort { calls.add(-delivery) }
                    val kept = body
                    if (kept == null) {
                        chain.proceed(req).also { body = it.body }
                    } else {
                        Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(kept).build()
                    }
                }.build()
        pipeline.send(sampleReq)
        pipeline.send(sampleReq).fireAbortHandle()
        assertEquals(listOf(-2), calls.filter { it < 0 })
    }

    @Test
    fun `a nested pipeline hands over the exchange its interceptor's response came from`() {
        TestExecutors.forEachDriver { send, driver ->
            val aborts = AtomicInteger()
            val nested =
                HttpPipeline.builder(countingTransport(aborts))
                    .intercept(Position.CALL) { req, chain -> chain.call.sendSubrequest(req) }
                    .build()
            val response = send(HttpPipeline.builder(nested.asTransport()).build(), sampleReq)
            response.fireAbortHandle()
            assertEquals(1, aborts.get(), driver)
            response.close()
        }
    }

    @Test
    fun `a response a transport hands to every call aborts through the call that delivered it last`() {
        for (isAsync in listOf(false, true)) {
            for (hasSink in listOf(false, true)) {
                val shared = TestExecutors.okResponse(sampleReq)
                val aborted = ArrayList<Int>()
                val sends = AtomicInteger()
                val transport =
                    FakeHttpTransport(nonBlocking = isAsync).respond { _, call ->
                        val send = sends.incrementAndGet()
                        call.onAbort { aborted.add(send) }
                        shared
                    }
                val builder = HttpPipeline.builder(transport)
                if (hasSink) {
                    builder.addEventSink(allObservingSink)
                }
                val pipeline = builder.build()
                // Never closed, as a caller may leave a response with no body.
                repeat(3) { pipeline.send(sampleReq) }
                shared.fireAbortHandle()
                assertEquals(listOf(3), aborted, "async=$isAsync, sink=$hasSink: no call may reach the ones before it")
            }
        }
    }

    @Test
    fun `a response an interceptor hands to every call links none of those calls together`() {
        val aborts = AtomicInteger()
        val calls = ArrayList<Int>()
        var cached: Response? = null
        val pipeline =
            HttpPipeline.builder(countingTransport(aborts))
                .intercept(Position.CALL) { req, chain ->
                    val delivery = calls.size + 1
                    calls.add(delivery)
                    chain.call.onAbort { calls.add(-delivery) }
                    cached ?: chain.proceed(req).also { cached = it }
                }.build()
        repeat(4) { pipeline.send(sampleReq) }
        checkNotNull(cached).fireAbortHandle()
        assertEquals(1, aborts.get(), "the exchange the response came from is aborted")
        // The first call sent that exchange and the last delivered the response; the others are let go.
        assertEquals(listOf(-4, -1), calls.filter { it < 0 })
    }

    @Test
    fun `a response a transport got with no call of its own keeps that exchange's abort`() {
        val aborts = AtomicInteger()
        val wrapping =
            HttpTransport { req, _ ->
                TestExecutors.okResponse(req).also { it.abortHandle = Runnable { aborts.incrementAndGet() } }
            }
        TestExecutors.forEachDriver { send, driver ->
            aborts.set(0)
            val response = send(HttpPipeline.builder(wrapping).build(), sampleReq)
            response.fireAbortHandle()
            assertEquals(1, aborts.get(), driver)
            response.close()
        }
    }

    @Test
    fun `a copy of a delivered response reaches its exchange's abort`() {
        val aborts = AtomicInteger()
        val copy =
            HttpPipeline.builder(countingTransport(aborts)).build()
                .send(sampleReq)
                .newBuilder()
                .addHeader("X-Copy", "1")
                .build()
        copy.fireAbortHandle()
        assertEquals(1, aborts.get())
        copy.close()
    }

    private fun countingTransport(aborts: AtomicInteger): HttpTransport =
        HttpTransport { req, call ->
            call.onAbort { aborts.incrementAndGet() }
            TestExecutors.okResponse(req)
        }

    private fun abortSignallingTransport(
        aborted: CountDownLatch,
        body: CloseCountingResponseBody,
    ): HttpTransport =
        HttpTransport { req, call: Call ->
            call.onAbort { aborted.countDown() }
            TestExecutors.okResponse(req, body)
        }

    private val allObservingSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = true

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) = Unit
        }

    private companion object {
        const val FAILSAFE_SECONDS = 30L
        const val RACES = 10_000
        const val DELIVERIES = 5
        const val NESTED_DELIVERIES = 20_000
        const val MAX_BUFFERED = 1_024L

        // Any option that takes the send off the empty pipeline's Call.NONE path.
        val ONE_MINUTE: RequestOptions = RequestOptions.builder().timeout(Duration.ofMinutes(1)).build()
    }
}
