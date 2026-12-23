/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.io.OkioIoProvider
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** A call's `timeout` bounds the time it waits for an executor thread too (CALL-4, CALL-18). */
class QueuedDeadlineTest {
    private val sampleReq = TestExecutors.sampleRequest("/queued")
    private val clock = FixedClock()
    private val scheduler = ManualScheduler(clock)
    private val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
    private val options = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()

    /** An executor whose thread stays busy until [runQueued]. */
    private class BusyExecutor : Executor {
        private val queue = ArrayDeque<Runnable>()

        override fun execute(command: Runnable) {
            queue.addLast(command)
        }

        fun runQueued() {
            while (true) {
                (queue.removeFirstOrNull() ?: return).run()
            }
        }
    }

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun pipeline(
        executor: Executor,
        events: MutableList<String> = ArrayList(),
    ): HttpPipeline =
        HttpPipeline.builder(transport)
            .clock(clock)
            .scheduler(scheduler)
            .executor(executor)
            .eventSink(namingSink(events))
            .build()

    @Test
    fun `a queued call fails at its deadline and never sends`() {
        val executor = BusyExecutor()
        val events = CopyOnWriteArrayList<String>()
        val future = pipeline(executor, events).sendAsync(sampleReq, options)

        clock.advance(Duration.ofMillis(999))
        scheduler.runDue()
        assertFalse(future.isDone, "the deadline has not passed yet")

        clock.advance(Duration.ofMillis(1))
        scheduler.runDue()
        assertTrue(future.isDone, "the deadline passed with the executor still busy")
        val failure = assertFailsWith<ExecutionException> { future.get() }
        assertIs<DeadlineExceededException>(failure.cause)
        assertEquals(emptyList(), events.toList(), "events are raised on the call's own thread (EVT-5)")

        executor.runQueued()
        assertEquals(0, transport.callCount)
        assertEquals(listOf("CallStarted", "DeadlineExceeded", "CallFinished"), events.toList())
    }

    @Test
    fun `a call that leaves the queue in time runs and holds no timer`() {
        val executor = BusyExecutor()
        val future = pipeline(executor).sendAsync(sampleReq, options)
        assertEquals(1, scheduler.pendingCount)
        executor.runQueued()
        future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
        assertEquals(1, transport.callCount)
        assertEquals(0, scheduler.pendingCount)
    }

    @Test
    fun `cancelling a queued call releases its timer`() {
        val executor = BusyExecutor()
        val future = pipeline(executor).sendAsync(sampleReq, options)
        future.cancel(false)
        assertEquals(0, scheduler.pendingCount)
        executor.runQueued()
        assertEquals(0, transport.callCount)
    }

    @Test
    fun `an executor that rejects the call releases its timer`() {
        val refusal = RejectedExecutionException("full")
        val future = pipeline(Executor { throw refusal }).sendAsync(sampleReq, options)
        assertEquals(refusal, assertFailsWith<ExecutionException> { future.get() }.cause)
        assertEquals(0, scheduler.pendingCount)
    }

    @Test
    fun `a call the executor takes as its timer claims it runs no handler`() {
        // The timer has claimed the call and is about to cancel it when the executor runs its task.
        val handled = AtomicInteger()
        val events = CopyOnWriteArrayList<String>()
        val call =
            queuedCall(events) {
                it.onRequest(Position.CALL) { req, _ ->
                    handled.incrementAndGet()
                    req
                }
            }
        val future = CallFuture(call) { it.run() }
        clock.advance(Duration.ofSeconds(1))
        future.runExpired()
        assertIs<DeadlineExceededException>(assertFailsWith<ExecutionException> { future.get() }.cause)
        assertEquals(0, handled.get())
        assertEquals(listOf("CallStarted", "DeadlineExceeded", "CallFinished"), events.toList())
    }

    @Test
    fun `a call cancelled before its timer claimed it raises no event when the executor takes it`() {
        val events = CopyOnWriteArrayList<String>()
        val call = queuedCall(events) { it }
        val future = CallFuture(call) { it.run() }
        future.cancel(false)
        clock.advance(Duration.ofSeconds(1))
        future.runExpired()
        assertTrue(future.isCancelled)
        assertEquals(emptyList(), events.toList())
    }

    @Test
    fun `a call cancelled before it is queued leaves no timer`() {
        // As a token fetch can be, between registering its call and starting it.
        val call = queuedCall(ArrayList()) { it }
        call.cancel()
        AsyncDriver.start(call, BusyExecutor())
        assertEquals(0, scheduler.pendingCount)
    }

    private fun queuedCall(
        events: MutableList<String>,
        configure: (HttpPipeline.Builder) -> HttpPipeline.Builder,
    ): Call {
        val pipeline =
            configure(HttpPipeline.builder(transport).clock(clock).scheduler(scheduler).eventSink(namingSink(events)))
                .build()
        return Call(
            id = Call.nextId(),
            options = options,
            clock = clock,
            trustRoot = sampleReq.url,
            plan = pipeline.plan,
            initialRequest = sampleReq,
            hasCapturedContext = true,
        )
    }

    @Test
    fun `a scheduler that rejects the timer leaves the call to run`() {
        scheduler.shutdownNow()
        val future = pipeline(Executor { it.run() }).sendAsync(sampleReq, options)
        future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()
        assertEquals(1, transport.callCount)
    }

    private fun namingSink(events: MutableList<String>): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = true

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                events.add(payload.javaClass.simpleName)
            }
        }

    private companion object {
        const val FAILSAFE_SECONDS = 30L
    }
}
