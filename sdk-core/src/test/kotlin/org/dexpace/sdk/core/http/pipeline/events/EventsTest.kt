/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.events

import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.errors.NotFoundException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.SlotKind
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.withEventRedaction
import org.dexpace.sdk.core.http.pipeline.withSlot
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EventsTest {
    private data class RecordedEvent(
        val definition: EventDefinition<*>,
        val payload: Any,
        val callId: Long,
        val thread: Thread,
    )

    private class RecordingSink(
        private val predicate: (EventDefinition<*>) -> Boolean = { true },
    ) : EventSink {
        val events: CopyOnWriteArrayList<RecordedEvent> = CopyOnWriteArrayList()

        override fun observes(definition: EventDefinition<*>): Boolean = predicate(definition)

        override fun <T : Any> accept(
            definition: EventDefinition<T>,
            payload: T,
            callId: Long,
        ) {
            events.add(RecordedEvent(definition, payload, callId, Thread.currentThread()))
        }
    }

    private val passThroughSlot =
        object : SlotStage {
            override val description: String = "noop-slot"

            override suspend fun execute(
                call: Call,
                request: Request,
                chainAttributes: ChainAttributes?,
                nextStage: Int,
            ): Response = call.descend(nextStage, request, chainAttributes)
        }

    private val sampleReq = Request.builder().method(Method.GET).url(URL("https://api.example/items")).build()

    private fun response(
        req: Request = sampleReq,
        status: Status = Status.OK,
        headers: Headers = Headers.builder().build(),
        body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("ok"),
    ): Response =
        Response.builder()
            .request(req)
            .status(status)
            .protocol(Protocol.HTTP_1_1)
            .headers(headers)
            .body(body)
            .build()

    private fun buildPipelinesWithAndWithoutSlot(
        transport: HttpTransport,
        clock: ManualClock,
        configure: (HttpPipeline.Builder) -> Unit = {},
    ): Pair<HttpPipeline, HttpPipeline> {
        val withoutSlot =
            HttpPipeline.builder(transport)
                .clock(clock)
                .apply(configure)
                .build()
        val withSlot =
            HttpPipeline.builder(transport)
                .clock(clock)
                .withSlot(SlotKind.LOGGING, passThroughSlot)
                .apply(configure)
                .build()
        return withoutSlot to withSlot
    }

    @Test
    fun `EventDefinition is identity-keyed and rejects blank names`() {
        assertFailsWith<IllegalArgumentException> { EventDefinition.of("", String::class.java) }
        assertFailsWith<IllegalArgumentException> { EventDefinition.of("   ", String::class.java) }

        val defA = EventDefinition.of("shared.name", String::class.java)
        val defB = EventDefinition.of("shared.name", String::class.java)
        assertNotEquals(defA, defB, "two definitions with the same name must be distinct (EVT-1)")

        val sinkA = RecordingSink { it === defA }
        val transport = FakeHttpTransport().respond { req, _ -> response(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(sinkA)
                .onRequest(Position.CALL) { req, call ->
                    call.emitIfObserved(defA) { "from-A" }
                    call.emitIfObserved(defB) { "from-B" }
                    req
                }
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(1, sinkA.events.size)
        assertEquals(defA, sinkA.events[0].definition)
        assertEquals("from-A", sinkA.events[0].payload)
    }

    @Test
    fun `two sinks receive observed events in registration order with the call id`() {
        val log = ArrayList<String>()
        val callIds = ArrayList<Long>()
        val sink1 =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.CALL_STARTED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    log.add("sink1:${definition.name}")
                    callIds.add(callId)
                }
            }
        val sink2 =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.CALL_STARTED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    log.add("sink2:${definition.name}")
                    callIds.add(callId)
                }
            }
        val transport = FakeHttpTransport().respond { req, _ -> response(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(sink1)
                .addEventSink(sink2)
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(listOf("sink1:dexpace.call.started", "sink2:dexpace.call.started"), log)
        assertEquals(2, callIds.size)
        assertTrue(callIds[0] > 0L)
        assertEquals(callIds[0], callIds[1])

        // Derived pipeline via newBuilder inherits registered sinks.
        log.clear()
        pipeline.newBuilder().build().send(sampleReq).close()
        assertEquals(listOf("sink1:dexpace.call.started", "sink2:dexpace.call.started"), log)
    }

    @Test
    fun `a sink observing nothing alongside a sink observing everything receives no accept`() {
        val observeNothing = RecordingSink { false }
        val observeAll = RecordingSink { true }
        val selectiveFinish = RecordingSink { it === CoreEvents.CALL_FINISHED }
        val clock = ManualClock()
        val transport = FakeHttpTransport().respond { req, _ -> response(req) }

        val (fastPath2, withSlot) =
            buildPipelinesWithAndWithoutSlot(transport, clock) { b ->
                b.addEventSink(observeNothing)
                b.addEventSink(observeAll)
                b.addEventSink(selectiveFinish)
            }

        for (pipeline in listOf(fastPath2, withSlot)) {
            observeNothing.events.clear()
            observeAll.events.clear()
            selectiveFinish.events.clear()

            pipeline.send(sampleReq).close()

            assertEquals(0, observeNothing.events.size, "sink observing nothing must never receive accept")
            assertEquals(
                listOf(
                    CoreEvents.CALL_STARTED,
                    CoreEvents.ATTEMPT_STARTED,
                    CoreEvents.ATTEMPT_FINISHED,
                    CoreEvents.CALL_FINISHED,
                ),
                observeAll.events.map { it.definition },
            )
            assertEquals(listOf(CoreEvents.CALL_FINISHED), selectiveFinish.events.map { it.definition })
        }
    }

    @Test
    fun `dynamic observation change mid-call delivers subsequent events`() {
        val enabled = AtomicBoolean(false)
        val dynamicSink = RecordingSink { enabled.get() }
        val transport = FakeHttpTransport().respond { req, _ -> response(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(dynamicSink)
                .onRequest(Position.CALL) { req, _ ->
                    enabled.set(true)
                    req
                }
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(
            listOf(CoreEvents.ATTEMPT_STARTED, CoreEvents.ATTEMPT_FINISHED, CoreEvents.CALL_FINISHED),
            dynamicSink.events.map { it.definition },
        )
    }

    @Test
    fun `fast path 2 and slotted engine emit identical call and attempt lifecycle events on success`() {
        val req =
            Request.builder()
                .method(Method.POST)
                .url(URL("https://api.example/orders?api-version=2026-01&token=SECRET"))
                .build()
        val opts = RequestOptions.builder().operationName("createOrder").build()
        val respHeaders =
            Headers.builder()
                .add(HttpHeaderName.CONTENT_TYPE, "application/json")
                .add(HttpHeaderName.X_REQUEST_ID, "req-42")
                .build()

        fun runCase(withSlot: Boolean): List<RecordedEvent> {
            val clock = ManualClock()
            val sink = RecordingSink()
            val transport =
                HttpTransport { r, _ ->
                    clock.advance(Duration.ofMillis(15))
                    response(r, Status.CREATED, respHeaders)
                }
            val builder =
                HttpPipeline.builder(transport)
                    .remove(Redirect.ID)
                    .remove(Retry.ID)
                    .clock(clock)
                    .addEventSink(sink)
            if (withSlot) {
                builder.withSlot(SlotKind.LOGGING, passThroughSlot)
            }
            builder.build().send(req, opts).close()
            return sink.events.toList()
        }

        val fastEvents = runCase(withSlot = false)
        val slotEvents = runCase(withSlot = true)

        assertEquals(
            listOf(
                CoreEvents.CALL_STARTED,
                CoreEvents.ATTEMPT_STARTED,
                CoreEvents.ATTEMPT_FINISHED,
                CoreEvents.CALL_FINISHED,
            ),
            fastEvents.map { it.definition },
        )
        assertEquals(fastEvents.map { it.definition }, slotEvents.map { it.definition })

        for (events in listOf(fastEvents, slotEvents)) {
            val callId = events[0].callId
            assertTrue(callId > 0L)
            assertTrue(events.all { it.callId == callId }, "all events of one call must carry the same callId")

            val started = assertIs<CallStarted>(events[0].payload)
            assertEquals(callId, started.callId)
            assertEquals("createOrder", started.operationName)
            assertEquals(Method.POST, started.method)
            assertEquals("https://api.example/orders?api-version=2026-01&token=***", started.url)
            assertFalse(started.isSideCall)

            val attemptStarted = assertIs<AttemptStarted>(events[1].payload)
            assertEquals(callId, attemptStarted.callId)
            assertEquals(1, attemptStarted.attempt)
            assertEquals(0, attemptStarted.hop)
            assertFalse(attemptStarted.isReplay)
            assertEquals("https://api.example/orders?api-version=2026-01&token=***", attemptStarted.url)

            val attemptFinished = assertIs<AttemptFinished>(events[2].payload)
            assertEquals(callId, attemptFinished.callId)
            assertEquals(1, attemptFinished.attempt)
            assertEquals(0, attemptFinished.hop)
            assertFalse(attemptFinished.isReplay)
            assertEquals(201, attemptFinished.status)
            assertEquals("application/json", attemptFinished.headers.get(HttpHeaderName.CONTENT_TYPE))
            assertEquals("req-42", attemptFinished.headers.get(HttpHeaderName.X_REQUEST_ID))
            assertNull(attemptFinished.errorType)
            assertEquals(Duration.ofMillis(15).toNanos(), attemptFinished.timeToHeadersNanos)

            val finished = assertIs<CallFinished>(events[3].payload)
            assertEquals(callId, finished.callId)
            assertEquals("createOrder", finished.operationName)
            assertEquals(Method.POST, finished.method)
            assertEquals("https://api.example/orders?api-version=2026-01&token=***", finished.url)
            assertEquals(CallFinished.Outcome.SUCCESS, finished.outcome)
            assertEquals(201, finished.status)
            assertNull(finished.errorType)
            assertEquals(Duration.ofMillis(15).toNanos(), finished.durationNanos)
            assertEquals(1, finished.attempts)
            assertEquals(0, finished.hops)
            assertFalse(finished.isSideCall)
        }
    }

    @Test
    fun `fast path 2 and slotted engine emit identical failure events with class name and no message`() {
        val secretMsg = "failed connecting to https://u:S3CR3T@api.example/v1?token=PLANTED"

        fun runCase(withSlot: Boolean): List<RecordedEvent> {
            val clock = ManualClock()
            val sink = RecordingSink()
            val transport =
                HttpTransport { _, _ ->
                    clock.advance(Duration.ofMillis(7))
                    throw IOException(secretMsg)
                }
            val builder =
                HttpPipeline.builder(transport)
                    .remove(Redirect.ID)
                    .remove(Retry.ID)
                    .clock(clock)
                    .addEventSink(sink)
            if (withSlot) {
                builder.withSlot(SlotKind.LOGGING, passThroughSlot)
            }
            org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> { builder.build().send(sampleReq) }
            return sink.events.toList()
        }

        for (events in listOf(runCase(false), runCase(true))) {
            assertEquals(
                listOf(
                    CoreEvents.CALL_STARTED,
                    CoreEvents.ATTEMPT_STARTED,
                    CoreEvents.ATTEMPT_FINISHED,
                    CoreEvents.CALL_FINISHED,
                ),
                events.map { it.definition },
            )
            val attemptFinished = assertIs<AttemptFinished>(events[2].payload)
            assertNull(attemptFinished.status)
            assertTrue(attemptFinished.headers.names().isEmpty())
            assertEquals(NetworkException::class.java.name, attemptFinished.errorType)
            assertFalse(attemptFinished.toString().contains("S3CR3T"))
            assertFalse(attemptFinished.toString().contains("PLANTED"))
            assertEquals(Duration.ofMillis(7).toNanos(), attemptFinished.timeToHeadersNanos)

            val finished = assertIs<CallFinished>(events[3].payload)
            assertEquals(CallFinished.Outcome.FAILURE, finished.outcome)
            assertNull(finished.status)
            assertEquals(NetworkException::class.java.name, finished.errorType)
            assertEquals(1, finished.attempts)
            assertEquals(0, finished.hops)
            assertFalse(finished.toString().contains("S3CR3T"))
        }
    }

    @Test
    fun `deadline exceeded during transport reports TRANSPORT phase on fast path 2 and slotted engine`() {
        for (withSlot in listOf(false, true)) {
            val clock = ManualClock()
            val sink = RecordingSink()
            val transport =
                HttpTransport { _, _ ->
                    clock.advance(Duration.ofSeconds(2))
                    throw SocketTimeoutException("read timed out")
                }
            val builder =
                HttpPipeline.builder(transport)
                    .remove(Redirect.ID)
                    .remove(Retry.ID)
                    .clock(clock)
                    .addEventSink(sink)
            if (withSlot) {
                builder.withSlot(SlotKind.LOGGING, passThroughSlot)
            }
            val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
                builder.build().send(sampleReq, opts)
            }

            assertEquals(
                listOf(
                    CoreEvents.CALL_STARTED,
                    CoreEvents.ATTEMPT_STARTED,
                    CoreEvents.ATTEMPT_FINISHED,
                    CoreEvents.CALL_DEADLINE_EXCEEDED,
                    CoreEvents.CALL_FINISHED,
                ),
                sink.events.map { it.definition },
            )
            val deadlineEvt = assertIs<CallDeadlineExceeded>(sink.events[3].payload)
            assertEquals(CallPhase.TRANSPORT, deadlineEvt.phase)
            assertEquals(Duration.ofSeconds(2).toNanos(), deadlineEvt.durationNanos)

            val finished = assertIs<CallFinished>(sink.events[4].payload)
            assertEquals(CallFinished.Outcome.DEADLINE_EXCEEDED, finished.outcome)
            assertNull(finished.status)
            assertEquals(DeadlineExceededException::class.java.name, finished.errorType)
            assertEquals(1, finished.attempts)
        }
    }

    @Test
    fun `deadline exceeded in handler and wait phases report exact phase and zero attempts`() {
        // 1. HANDLER phase before transport
        run {
            val clock = ManualClock()
            val sink = RecordingSink()
            val transport = FakeHttpTransport().respond { req, _ -> response(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .addEventSink(sink)
                    .onRequest(Position.CALL) { req, _ ->
                        clock.advance(Duration.ofSeconds(3))
                        req
                    }
                    .build()
            val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(sampleReq, opts) }

            assertEquals(
                listOf(CoreEvents.CALL_STARTED, CoreEvents.CALL_DEADLINE_EXCEEDED, CoreEvents.CALL_FINISHED),
                sink.events.map { it.definition },
            )
            val deadlineEvt = assertIs<CallDeadlineExceeded>(sink.events[1].payload)
            assertEquals(CallPhase.HANDLER, deadlineEvt.phase)
            val finished = assertIs<CallFinished>(sink.events[2].payload)
            assertEquals(CallFinished.Outcome.DEADLINE_EXCEEDED, finished.outcome)
            assertEquals(0, finished.attempts)
        }

        // 2. WAIT phase (Call.sleep)
        run {
            val clock = ManualClock()
            val sink = RecordingSink()
            val transport = FakeHttpTransport().respond { req, _ -> response(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .addEventSink(sink)
                    .onRequest(Position.CALL) { req, call ->
                        call.sleep(Duration.ofSeconds(5))
                        req
                    }
                    .build()
            val opts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(sampleReq, opts) }

            assertEquals(
                listOf(CoreEvents.CALL_STARTED, CoreEvents.CALL_DEADLINE_EXCEEDED, CoreEvents.CALL_FINISHED),
                sink.events.map { it.definition },
            )
            val deadlineEvt = assertIs<CallDeadlineExceeded>(sink.events[1].payload)
            assertEquals(CallPhase.WAIT, deadlineEvt.phase)
            val finished = assertIs<CallFinished>(sink.events[2].payload)
            assertEquals(CallFinished.Outcome.DEADLINE_EXCEEDED, finished.outcome)
            assertEquals(0, finished.attempts)
        }
    }

    @Test
    fun `cancellation raises CallCancelled on engine thread before CallFinished never on cancelling thread`() {
        val callerThread = Thread.currentThread()
        val cancellingThreadRef = AtomicReference<Thread>()
        val sink = RecordingSink()

        for (withSlot in listOf(false, true)) {
            sink.events.clear()
            val inRun = CountDownLatch(1)
            val doneCancel = CountDownLatch(1)
            val callRef = AtomicReference<Call>()
            val body = CloseCountingResponseBody.ofText("aborted-body")
            val blockingTransport =
                HttpTransport { req, call ->
                    callRef.set(call)
                    inRun.countDown()
                    while (doneCancel.count > 0L) {
                        try {
                            doneCancel.await(5, TimeUnit.SECONDS)
                        } catch (_: InterruptedException) {
                            // External cancel interrupted this blocking region; return late response
                        }
                    }
                    response(req, body = body)
                }
            val builder =
                HttpPipeline.builder(blockingTransport)
                    .remove(Redirect.ID)
                    .remove(Retry.ID)
                    .addEventSink(sink)
            if (withSlot) {
                builder.withSlot(SlotKind.LOGGING, passThroughSlot)
            }
            val pipeline = builder.build()

            val canceller =
                Thread(
                    {
                        cancellingThreadRef.set(Thread.currentThread())
                        assertTrue(inRun.await(5, TimeUnit.SECONDS))
                        callRef.get().cancel(byDeadline = false)
                        doneCancel.countDown()
                    },
                    "external-canceller",
                )
            canceller.start()
            try {
                org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException> { pipeline.send(sampleReq) }
            } finally {
                canceller.join(5000)
                Thread.interrupted()
            }

            assertEquals(1, body.closeCount, "aborted response must be closed once")
            assertEquals(
                listOf(
                    CoreEvents.CALL_STARTED,
                    CoreEvents.ATTEMPT_STARTED,
                    CoreEvents.ATTEMPT_FINISHED,
                    CoreEvents.CALL_CANCELLED,
                    CoreEvents.CALL_FINISHED,
                ),
                sink.events.map { it.definition },
            )
            assertTrue(
                sink.events.all { it.thread === callerThread && it.thread !== cancellingThreadRef.get() },
                "every event including CallCancelled must run on the engine thread, " +
                    "never the cancelling thread (PIPE-58)",
            )
            val cancelledEvt = assertIs<CallCancelled>(sink.events[3].payload)
            assertEquals(CallPhase.TRANSPORT, cancelledEvt.phase)
            val finished = assertIs<CallFinished>(sink.events[4].payload)
            assertEquals(CallFinished.Outcome.CANCELLED, finished.outcome)
            assertNull(finished.status)
            assertEquals(InterruptedIOException::class.java.name, finished.errorType)
            assertEquals(1, finished.attempts)
        }
    }

    @Test
    fun `event headers are default-deny and redact Set-Cookie, custom tokens, and secret headers`() {
        val respHeaders =
            Headers.builder()
                .add(HttpHeaderName.CONTENT_TYPE, "application/json; charset=utf-8")
                .add(HttpHeaderName.SET_COOKIE, "session=super-secret-session-cookie")
                .add(HttpHeaderName.SET_COOKIE, "csrf=second-secret-cookie")
                .add("X-Subject-Token", "tok-secret-999")
                .add(HttpHeaderName.AUTHORIZATION, "Bearer server-secret-token")
                .addInbound("Content-Disposition", "attachment; filename=\"caf\u00e9.txt\"")
                .build()
        val transport = FakeHttpTransport().respond { req, _ -> response(req, Status.OK, respHeaders) }

        val sink = RecordingSink { it === CoreEvents.ATTEMPT_FINISHED }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(sink)
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(1, sink.events.size)
        val attemptFinished = assertIs<AttemptFinished>(sink.events[0].payload)

        assertEquals("application/json; charset=utf-8", attemptFinished.headers.get(HttpHeaderName.CONTENT_TYPE))
        assertEquals(
            "attachment; filename=\"caf\u00e9.txt\"",
            attemptFinished.headers.get(HttpHeaderName.CONTENT_DISPOSITION),
        )
        assertEquals("REDACTED", attemptFinished.headers.get(HttpHeaderName.SET_COOKIE))
        assertEquals(listOf("REDACTED", "REDACTED"), attemptFinished.headers.values(HttpHeaderName.SET_COOKIE))
        assertEquals("REDACTED", attemptFinished.headers.get("X-Subject-Token"))
        assertEquals("REDACTED", attemptFinished.headers.get(HttpHeaderName.AUTHORIZATION))
        assertFalse(attemptFinished.headers.toString().contains("super-secret-session-cookie"))
        assertFalse(attemptFinished.headers.toString().contains("tok-secret-999"))
        assertFalse(attemptFinished.headers.toString().contains("server-secret-token"))

        // Even if Authorization is explicitly allow-listed, built-in secret header still redacts (TRUST-5).
        val sink2 = RecordingSink { it === CoreEvents.ATTEMPT_FINISHED }
        val allowAuthPipeline =
            HttpPipeline.builder(transport)
                .withEventRedaction(
                    allowedHeaderLowerNames =
                        setOf(
                            HttpHeaderName.AUTHORIZATION.canonicalName,
                            HttpHeaderName.CONTENT_TYPE.canonicalName,
                        ),
                    allowedQueryParamLowerNames = setOf("api-version"),
                )
                .addEventSink(sink2)
                .build()
        allowAuthPipeline.send(sampleReq).close()
        val attempt2 = assertIs<AttemptFinished>(sink2.events[0].payload)
        assertEquals("REDACTED", attempt2.headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals("application/json; charset=utf-8", attempt2.headers.get(HttpHeaderName.CONTENT_TYPE))
    }

    @Test
    fun `URL-valued headers Location and Content-Location pass through UrlRedactor redact`() {
        val respHeaders =
            Headers.builder()
                .add(HttpHeaderName.LOCATION, "https://b.example/cb?code=planted&api-version=2026-01")
                .add(HttpHeaderName.LOCATION, "//u:planted-pass@b.example/rel?token=planted-tok")
                .add(HttpHeaderName.CONTENT_LOCATION, "https://u:planted-cl@b.example/res?secret=planted-s")
                .build()
        val transport = FakeHttpTransport().respond { req, _ -> response(req, Status.FOUND, respHeaders) }

        // Default allow-list includes Location (redacted via redact) and excludes Content-Location (REDACTED).
        val defaultSink = RecordingSink { it === CoreEvents.ATTEMPT_FINISHED }
        HttpPipeline.builder(transport)
            .addEventSink(defaultSink)
            .build()
            .send(sampleReq)
            .close()

        val defaultAttempt = assertIs<AttemptFinished>(defaultSink.events[0].payload)
        val locations = defaultAttempt.headers.values(HttpHeaderName.LOCATION)
        assertEquals(2, locations.size)
        assertEquals("https://b.example/cb?code=***&api-version=2026-01", locations[0])
        assertEquals("//***:***@b.example/rel?token=***", locations[1])
        assertEquals("REDACTED", defaultAttempt.headers.get(HttpHeaderName.CONTENT_LOCATION))
        assertFalse(defaultAttempt.headers.toString().contains("planted"))

        // When Content-Location is allow-listed, it also passes through UrlRedactor.redact.
        val customSink = RecordingSink { it === CoreEvents.ATTEMPT_FINISHED }
        HttpPipeline.builder(transport)
            .withEventRedaction(
                allowedHeaderLowerNames =
                    setOf(
                        HttpHeaderName.LOCATION.canonicalName,
                        HttpHeaderName.CONTENT_LOCATION.canonicalName,
                    ),
                allowedQueryParamLowerNames = setOf("api-version"),
            )
            .addEventSink(customSink)
            .build()
            .send(sampleReq)
            .close()
        val customAttempt = assertIs<AttemptFinished>(customSink.events[0].payload)
        assertEquals(
            "https://***:***@b.example/res?secret=***",
            customAttempt.headers.get(HttpHeaderName.CONTENT_LOCATION),
        )
        assertFalse(customAttempt.headers.toString().contains("planted"))
    }

    @Test
    fun `URL fields redact single-at and two-at userinfo and query secrets`() {
        val urls =
            listOf(
                URL("https://user:S3CR3T@api.example/v1/items?api-version=1&token=MYSECRET") to
                    "https://***:***@api.example/v1/items?api-version=1&token=***",
                URL("https://bob@corp.com:S3CR3T@api.example/v1/items?token=MYSECRET") to
                    "https://***:***@api.example/v1/items?token=***",
            )
        val transport = FakeHttpTransport().respond { req, _ -> response(req) }

        for ((rawUrl, expectedUrl) in urls) {
            val sink = RecordingSink()
            val pipeline = HttpPipeline.builder(transport).addEventSink(sink).build()
            val req = Request.builder().method(Method.GET).url(rawUrl).build()
            pipeline.send(req).close()

            val started = assertIs<CallStarted>(sink.events[0].payload)
            val attemptStarted = assertIs<AttemptStarted>(sink.events[1].payload)
            val finished = assertIs<CallFinished>(sink.events[3].payload)

            assertEquals(expectedUrl, started.url)
            assertEquals(expectedUrl, attemptStarted.url)
            assertEquals(expectedUrl, finished.url)
            for (evt in sink.events) {
                assertFalse(evt.payload.toString().contains("S3CR3T"))
                assertFalse(evt.payload.toString().contains("MYSECRET"))
            }
        }
    }

    @Test
    fun `a registered secret query parameter stays masked in event URLs though Logging allows its name`() {
        val sink = RecordingSink()
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> response(req) })
                .addEventSink(sink)
                .addSecretQueryParameter("api_key")
                .install(Logging.builder().allowedQueryParameterNames(setOf("api_key", "page")).build())
                .build()
        val url = URL("https://api.example/v1/items?api_key=TOP_SECRET&page=2")

        pipeline.send(Request.builder().method(Method.GET).url(url).build()).close()

        val started = assertIs<CallStarted>(sink.events[0].payload)
        assertEquals("https://api.example/v1/items?api_key=***&page=2", started.url)
        for (evt in sink.events) {
            assertFalse(evt.payload.toString().contains("TOP_SECRET"), evt.payload.toString())
        }
    }

    @Test
    fun `throwing raw EventSink is caught and call and subsequent sinks continue`() {
        val throwingObservesCalls = AtomicInteger(0)
        val throwingAcceptCalls = AtomicInteger(0)
        val throwingObservesSink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean {
                    throwingObservesCalls.incrementAndGet()
                    error("observes-boom")
                }

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) = Unit
            }
        val throwingAcceptSink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = true

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    throwingAcceptCalls.incrementAndGet()
                    throw RuntimeException("accept-boom")
                }
            }
        val healthySink = RecordingSink()
        val transport = FakeHttpTransport().respond { req, _ -> response(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(throwingObservesSink)
                .addEventSink(throwingAcceptSink)
                .addEventSink(healthySink)
                .build()

        val resp = pipeline.send(sampleReq)
        try {
            assertEquals(Status.OK, resp.status)
        } finally {
            resp.close()
        }
        assertTrue(throwingObservesCalls.get() > 0)
        assertEquals(4, throwingAcceptCalls.get())
        assertEquals(
            listOf(
                CoreEvents.CALL_STARTED,
                CoreEvents.ATTEMPT_STARTED,
                CoreEvents.ATTEMPT_FINISHED,
                CoreEvents.CALL_FINISHED,
            ),
            healthySink.events.map { it.definition },
        )
    }

    @Test
    fun `custom event raised via Call isObserved and emit reaches registered sink`() {
        val pluginEvent = EventDefinition.of("test.plugin.custom", Int::class.java)
        val sink = RecordingSink { it === pluginEvent }
        val transport = FakeHttpTransport().respond { req, _ -> response(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(sink)
                .onRequest(Position.CALL) { req, call ->
                    if (call.isObserved(pluginEvent)) {
                        call.emit(pluginEvent, 42)
                    }
                    req
                }
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(1, sink.events.size)
        assertEquals(pluginEvent, sink.events[0].definition)
        assertEquals(42, sink.events[0].payload)
        assertTrue(sink.events[0].callId > 0L)
    }

    @Test
    fun `protocol HttpException thrown by hook populates status and errorType on CallFinished`() {
        val sink = RecordingSink { it === CoreEvents.CALL_FINISHED }
        val transport = FakeHttpTransport().respond { req, _ -> response(req, Status.NOT_FOUND) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(sink)
                .onResponse(Position.CALL) { resp, _ ->
                    throw HttpException.from(resp)
                }
                .build()

        assertFailsWith<NotFoundException> { pipeline.send(sampleReq) }
        assertEquals(1, sink.events.size)
        val finished = assertIs<CallFinished>(sink.events[0].payload)
        assertEquals(CallFinished.Outcome.FAILURE, finished.outcome)
        assertEquals(404, finished.status)
        assertEquals(NotFoundException::class.java.name, finished.errorType)
    }

    @Test
    fun `all 11 CoreEvents definitions and payload classes support value equality and unmodifiable sets`() {
        val allDefs =
            listOf(
                CoreEvents.CALL_STARTED,
                CoreEvents.CALL_FINISHED,
                CoreEvents.ATTEMPT_STARTED,
                CoreEvents.ATTEMPT_FINISHED,
                CoreEvents.RETRY_SCHEDULED,
                CoreEvents.REDIRECT_FOLLOWED,
                CoreEvents.AUTH_CHALLENGED,
                CoreEvents.CREDENTIAL_REFRESHED,
                CoreEvents.SECRET_STRIPPED,
                CoreEvents.CALL_DEADLINE_EXCEEDED,
                CoreEvents.CALL_CANCELLED,
            )
        assertEquals(11, allDefs.toSet().size)
        assertEquals(11, allDefs.map { it.name }.toSet().size)

        // RetryScheduled
        val retry1 = RetryScheduled(1L, "503", Duration.ofMillis(200), true, 2)
        val retry2 = RetryScheduled(1L, "503", Duration.ofMillis(200), true, 2)
        assertEquals(retry1, retry2)
        assertEquals(retry1.hashCode(), retry2.hashCode())
        assertTrue(retry1.toString().contains("nextAttempt=2"))

        // RedirectFollowed — defensive unmodifiable set copy
        val mutableRemoved = linkedSetOf("Authorization")
        val redir1 = RedirectFollowed(1L, "https://a.example", "https://b.example", 302, true, mutableRemoved)
        mutableRemoved.add("Cookie")
        assertEquals(setOf("Authorization"), redir1.removedHeaderNames)
        assertFailsWith<UnsupportedOperationException> {
            (redir1.removedHeaderNames as MutableSet<String>).add("X")
        }
        val redir2 = RedirectFollowed(1L, "https://a.example", "https://b.example", 302, true, setOf("Authorization"))
        assertEquals(redir1, redir2)
        assertEquals(redir1.hashCode(), redir2.hashCode())

        // AuthChallenged
        val auth1 = AuthChallenged(1L, "Bearer", true, "401")
        val auth2 = AuthChallenged(1L, "Bearer", true, "401")
        assertEquals(auth1, auth2)
        assertEquals(auth1.hashCode(), auth2.hashCode())

        // CredentialRefreshed
        val cred1 = CredentialRefreshed(1L, "Bearer", false)
        val cred2 = CredentialRefreshed(1L, "Bearer", false)
        assertEquals(cred1, cred2)
        assertEquals(cred1.hashCode(), cred2.hashCode())

        // SecretStripped — defensive unmodifiable set copies
        val mutableHeaders = linkedSetOf("Authorization")
        val mutableQuery = linkedSetOf("api_key")
        val stripped1 = SecretStripped(1L, mutableHeaders, mutableQuery, "https://b.example")
        mutableHeaders.add("X-Api-Key")
        mutableQuery.add("token")
        assertEquals(setOf("Authorization"), stripped1.headerNames)
        assertEquals(setOf("api_key"), stripped1.queryParameterNames)
        assertFailsWith<UnsupportedOperationException> {
            (stripped1.headerNames as MutableSet<String>).add("X")
        }
        assertFailsWith<UnsupportedOperationException> {
            (stripped1.queryParameterNames as MutableSet<String>).add("Y")
        }
        val stripped2 = SecretStripped(1L, setOf("Authorization"), setOf("api_key"), "https://b.example")
        assertEquals(stripped1, stripped2)
        assertEquals(stripped1.hashCode(), stripped2.hashCode())

        // Empty set copy check
        val emptyStripped = SecretStripped(1L, emptySet(), emptySet(), "https://b.example")
        assertTrue(emptyStripped.headerNames.isEmpty())
        assertTrue(emptyStripped.queryParameterNames.isEmpty())

        // CallDeadlineExceeded & CallCancelled
        val dl1 = CallDeadlineExceeded(1L, CallPhase.QUEUED, 100L)
        val dl2 = CallDeadlineExceeded(1L, CallPhase.QUEUED, 100L)
        assertEquals(dl1, dl2)
        assertEquals(dl1.hashCode(), dl2.hashCode())

        val cc1 = CallCancelled(1L, CallPhase.HANDLER, 200L)
        val cc2 = CallCancelled(1L, CallPhase.HANDLER, 200L)
        assertEquals(cc1, cc2)
        assertEquals(cc1.hashCode(), cc2.hashCode())
    }

    @Test
    fun `uncancelled SocketTimeoutException reports FAILURE outcome rather than CANCELLED`() {
        for (withSlot in listOf(false, true)) {
            val sink = RecordingSink()
            val transport =
                HttpTransport { _, _ ->
                    throw java.net.SocketTimeoutException("read timed out")
                }
            val builder =
                HttpPipeline.builder(transport)
                    .remove(Redirect.ID)
                    .remove(Retry.ID)
                    .addEventSink(sink)
            if (withSlot) {
                builder.withSlot(SlotKind.LOGGING, passThroughSlot)
            }
            val pipeline = builder.build()
            val thrown = org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> { pipeline.send(sampleReq) }
            assertIs<java.net.SocketTimeoutException>(thrown.cause)

            assertFalse(
                sink.events.any { it.definition === CoreEvents.CALL_CANCELLED },
                "SocketTimeoutException must not emit CallCancelled (withSlot=$withSlot)",
            )
            val finished = assertIs<CallFinished>(sink.events.last().payload)
            assertEquals(CallFinished.Outcome.FAILURE, finished.outcome)
            assertEquals(NetworkException::class.java.name, finished.errorType)
        }
    }

    @Test
    fun `queued async call whose call deadline expires before running reports CallPhase QUEUED`() {
        val clock = ManualClock()
        val sink = RecordingSink()
        val transport = FakeHttpTransport().respond { req, _ -> response(req) }
        val heldTasks = java.util.ArrayDeque<Runnable>()
        val deferredExecutor = java.util.concurrent.Executor { task -> heldTasks.addLast(task) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .executor(deferredExecutor)
                .addEventSink(sink)
                .onRequest(Position.CALL) { req, _ -> req }
                .build()

        val future = pipeline.sendAsync(sampleReq, RequestOptions.builder().timeout(Duration.ofSeconds(1)).build())
        // Advance clock past call deadline while the call is still queued on the executor
        clock.advance(Duration.ofSeconds(2))
        while (heldTasks.isNotEmpty()) {
            heldTasks.removeFirst().run()
        }

        val ex = assertFailsWith<java.util.concurrent.ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        org.dexpace.sdk.core.testing.unwrapWireCause<DeadlineExceededException>(ex.cause!!)
        val deadlineEvt =
            assertIs<CallDeadlineExceeded>(
                sink.events.first { it.definition === CoreEvents.CALL_DEADLINE_EXCEEDED }.payload,
            )
        assertEquals(CallPhase.QUEUED, deadlineEvt.phase)
    }

    @Test
    fun `503 then 302 then 200 emits RetryScheduled and RedirectFollowed in occurrence order across both drivers`() {
        val direct = Executor { it.run() }
        for (async in listOf(false, true)) {
            val clock = ManualClock()
            val scheduler = ManualScheduler(clock)
            val sink = RecordingSink()
            val transport = scripted503Then302Transport(async)
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .executor(direct)
                    .scheduler(scheduler)
                    .addEventSink(sink)
                    .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(50)).build())
                    .build()
            if (async) {
                val future = pipeline.sendAsync(sampleReq)
                scheduler.runAll()
                future.get(5, TimeUnit.SECONDS).close()
            } else {
                pipeline.send(sampleReq).close()
            }
            assertEquals(
                listOf(
                    CoreEvents.CALL_STARTED,
                    CoreEvents.ATTEMPT_STARTED,
                    CoreEvents.ATTEMPT_FINISHED,
                    CoreEvents.RETRY_SCHEDULED,
                    CoreEvents.ATTEMPT_STARTED,
                    CoreEvents.ATTEMPT_FINISHED,
                    CoreEvents.REDIRECT_FOLLOWED,
                    CoreEvents.ATTEMPT_STARTED,
                    CoreEvents.ATTEMPT_FINISHED,
                    CoreEvents.CALL_FINISHED,
                ),
                sink.events.map { it.definition },
                "async=$async event order must match EVT-5",
            )
            assertEquals(2, assertIs<RetryScheduled>(sink.events[3].payload).nextAttempt)
            assertEquals(302, assertIs<RedirectFollowed>(sink.events[6].payload).status)
            val finished = assertIs<CallFinished>(sink.events.last().payload)
            assertEquals(CallFinished.Outcome.SUCCESS, finished.outcome)
            assertEquals(3, finished.attempts)
            assertEquals(1, finished.hops)
        }
    }

    private fun scripted503Then302Transport(async: Boolean): FakeHttpTransport {
        val step = AtomicInteger(0)
        return FakeHttpTransport(nonBlocking = async).respond { req, _ ->
            when (step.getAndIncrement()) {
                0 -> response(req, Status.SERVICE_UNAVAILABLE)
                1 ->
                    response(
                        req,
                        Status.FOUND,
                        Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example/hop2").build(),
                    )
                else -> response(req, Status.OK)
            }
        }
    }

    @Test
    fun `scripted call across Auth challenge refresh Redirect and SecretStripped emits all slot events`() {
        val xSecret = HttpHeaderName.of("X-Hook-Secret")
        val sink = RecordingSink()
        val tokenSeq = AtomicInteger(0)
        val bearer =
            HttpBearerAuthenticator(
                "bearer",
                TokenCredential { _, _ ->
                    org.dexpace.sdk.core.auth.BearerToken("SECRET_TOK_${tokenSeq.incrementAndGet()}", null)
                },
            )
        val pipeline =
            HttpPipeline.builder(scripted401Then302Transport())
                .clock(ManualClock())
                .addSecretHeader(xSecret)
                .addEventSink(sink)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("bearer"))
                        .build(),
                )
                .onRequest(Position.ATTEMPT) { req, _ -> req.newBuilder().setHeader(xSecret, "SECRET_H").build() }
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(
            listOf(
                CoreEvents.CALL_STARTED,
                CoreEvents.CREDENTIAL_REFRESHED,
                CoreEvents.ATTEMPT_STARTED,
                CoreEvents.ATTEMPT_FINISHED,
                CoreEvents.CREDENTIAL_REFRESHED,
                CoreEvents.AUTH_CHALLENGED,
                CoreEvents.ATTEMPT_STARTED,
                CoreEvents.ATTEMPT_FINISHED,
                CoreEvents.REDIRECT_FOLLOWED,
                CoreEvents.SECRET_STRIPPED,
                CoreEvents.ATTEMPT_STARTED,
                CoreEvents.ATTEMPT_FINISHED,
                CoreEvents.CALL_FINISHED,
            ),
            sink.events.map { it.definition },
        )
        assertTrue(assertIs<AttemptStarted>(sink.events[6].payload).isReplay, "replay must mark isReplay=true")
        assertTrue(assertIs<AuthChallenged>(sink.events[5].payload).isReplayed)
        assertFalse(assertIs<CredentialRefreshed>(sink.events[1].payload).isProactive)
        assertTrue(xSecret.rawName in assertIs<SecretStripped>(sink.events[9].payload).headerNames)
        val callId = sink.events.first().callId
        assertTrue(sink.events.all { it.callId == callId }, "every event in one call must share callId")
        assertTrue(sink.events.none { it.payload.toString().contains("SECRET_") }, "no secret may appear in events")
    }

    private fun scripted401Then302Transport(): FakeHttpTransport {
        val step = AtomicInteger(0)
        return FakeHttpTransport().respond { req, _ ->
            when (step.getAndIncrement()) {
                0 ->
                    response(
                        req,
                        Status.UNAUTHORIZED,
                        Headers.builder().add(HttpHeaderName.WWW_AUTHENTICATE, "Bearer realm=\"api\"").build(),
                    )
                1 ->
                    response(
                        req,
                        Status.FOUND,
                        Headers.builder().add(HttpHeaderName.LOCATION, "https://other.example/next").build(),
                    )
                else -> response(req, Status.OK)
            }
        }
    }

    @Test
    fun `cancelled async call emits CallCancelled on executor thread before CallFinished never cancelling thread`() {
        val workerThread = AtomicReference<Thread>()
        val pool =
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "evt-worker").also { workerThread.set(it) }
            }
        try {
            val sink = RecordingSink()
            val stage = CompletableFuture<Response>()
            val entered = CountDownLatch(1)
            val transport =
                FakeHttpTransport(nonBlocking = true).enqueueHandler { _, _ ->
                    entered.countDown()
                    stage
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(pool)
                    .addEventSink(sink)
                    .build()
            val future = pipeline.sendAsync(sampleReq)
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val flush = CountDownLatch(1)
            pool.execute { flush.countDown() }
            assertTrue(flush.await(5, TimeUnit.SECONDS))

            val cancellingThread = Thread.currentThread()
            assertTrue(future.cancel(false))
            val afterCancel = CountDownLatch(1)
            pool.execute { afterCancel.countDown() }
            assertTrue(afterCancel.await(5, TimeUnit.SECONDS))

            val cancelRec = sink.events.single { it.definition === CoreEvents.CALL_CANCELLED }
            val finishedRec = sink.events.single { it.definition === CoreEvents.CALL_FINISHED }
            assertTrue(
                sink.events.indexOf(cancelRec) < sink.events.indexOf(finishedRec),
                "CallCancelled must arrive before CallFinished (EVT-5)",
            )
            assertTrue(
                cancelRec.thread === workerThread.get() && cancelRec.thread !== cancellingThread,
                "CallCancelled must run on executor thread, never cancelling thread (EVT-5, PIPE-58)",
            )
        } finally {
            pool.shutdownNow()
        }
    }
}
