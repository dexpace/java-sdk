/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.events

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class EmitTest {
    private val sampleReq = Request.builder().method(Method.GET).url(URL("https://api.example/emit")).build()
    private val customEvent = EventDefinition.of("test.emit.custom", String::class.java)
    private val otherEvent = EventDefinition.of("test.emit.other", String::class.java)

    private fun okResponse(req: Request = sampleReq): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .build()

    @Test
    fun `emitIfObserved does not invoke payload factory when no sink is registered`() {
        val factoryCalls = AtomicInteger(0)
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .onRequest(Position.CALL) { req, call ->
                    assertFalse(call.isObserved(customEvent))
                    call.emitIfObserved(customEvent) {
                        factoryCalls.incrementAndGet()
                        "never-built"
                    }
                    req
                }
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(0, factoryCalls.get(), "unobserved event with no sinks must allocate no payload")
    }

    @Test
    fun `emitIfObserved does not invoke payload factory when sinks observe only other definitions`() {
        val factoryCalls = AtomicInteger(0)
        val received = ArrayList<Any>()
        val otherOnlySink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = definition === otherEvent

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    received.add(payload)
                }
            }
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(otherOnlySink)
                .onRequest(Position.CALL) { req, call ->
                    assertFalse(call.isObserved(customEvent))
                    call.emitIfObserved(customEvent) {
                        factoryCalls.incrementAndGet()
                        "unobserved-payload"
                    }
                    req
                }
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(0, factoryCalls.get(), "unobserved event must never invoke the payload factory")
        assertTrue(received.isEmpty())
    }

    @Test
    fun `emitIfObserved invokes payload factory once when a sink observes the definition`() {
        val factoryCalls = AtomicInteger(0)
        val delivered = ArrayList<Pair<Long, String>>()
        val sink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = definition === customEvent

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    delivered.add(callId to payload as String)
                }
            }
        var observedCallId = -1L
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(sink)
                .onRequest(Position.CALL) { req, call ->
                    observedCallId = call.id
                    assertTrue(call.isObserved(customEvent))
                    call.emitIfObserved(customEvent) {
                        factoryCalls.incrementAndGet()
                        "built-once"
                    }
                    req
                }
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(1, factoryCalls.get(), "observed event must build payload exactly once")
        assertEquals(listOf(observedCallId to "built-once"), delivered)
    }

    @Test
    fun `Call NONE is never observed and emit and emitIfObserved are no-ops`() {
        val factoryCalls = AtomicInteger(0)
        assertFalse(Call.NONE.isObserved(CoreEvents.CALL_STARTED))
        assertFalse(Call.NONE.isObserved(customEvent))

        Call.NONE.emitIfObserved(customEvent) {
            factoryCalls.incrementAndGet()
            "none-payload"
        }
        assertEquals(0, factoryCalls.get(), "Call.NONE.emitIfObserved must never invoke factory")

        // Direct emit on Call.NONE must also be a silent no-op.
        Call.NONE.emit(customEvent, "direct-none")
    }

    @Test
    fun `direct emit without isObserved delivers nothing to an unobserved sink`() {
        val accepted = AtomicInteger(0)
        val silentSink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = false

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    accepted.incrementAndGet()
                }
            }
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(silentSink)
                .onRequest(Position.CALL) { req, call ->
                    call.emit(customEvent, "unguarded-payload")
                    req
                }
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(0, accepted.get(), "unobserved sink must never receive direct emit")
    }

    @Test
    fun `call with no deadline and no observed event performs zero clock reads`() {
        val clock = ManualClock()
        val idleSink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean = false

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) = Unit
            }
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .addEventSink(idleSink)
                .build()

        pipeline.send(sampleReq).close()
        assertEquals(0L, clock.readCount, "idle sink with no deadline must never read the clock (PIPE-56)")
    }
}
