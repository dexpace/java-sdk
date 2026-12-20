/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.CallSpanLifecycle
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies context propagation and pipeline execution when SLF4J is completely absent from the
 * runtime classpath (SD-48, ASYNC-11, §6.7).
 *
 * Executed exclusively by `:sdk-core:noSlf4jTest`, whose classpath excludes all `slf4j-*` jars.
 * This class MUST NOT reference any `org.slf4j.*` type directly.
 */
class NoSlf4jPropagationTest {
    private val customLocal = ThreadLocal<String?>()

    @Test
    fun `slf4j is absent from classpath and MdcPropagator is not registered`() {
        val loader = NoSlf4jPropagationTest::class.java.classLoader
        assertFailsWith<ClassNotFoundException> {
            Class.forName("org.slf4j.MDC", false, loader)
        }
        assertFailsWith<ClassNotFoundException> {
            Class.forName("org.slf4j.LoggerFactory", false, loader)
        }
        assertFalse(MdcPropagator.isSlf4jAvailable)
        assertNull(MdcPropagator.instance)
        assertNull(MdcPropagator.emptyRestorer)
    }

    @Test
    fun `sendAsync succeeds end to end without SLF4J and propagates custom context and call span`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit { customLocal.set("worker-prior") }.get(5, TimeUnit.SECONDS)

            val spanActivated = AtomicBoolean(false)
            val spanClosed = AtomicBoolean(false)
            val seenCustom = AtomicReference<String?>()
            val capturedCall = AtomicReference<Call?>()

            val span =
                object : Span {
                    override val isRecording: Boolean = true
                    override val traceId: String = INVALID_TRACE_ID
                    override val spanId: String = INVALID_SPAN_ID

                    override fun setAttribute(
                        key: String,
                        value: Any,
                    ): Span = this

                    override fun setError(errorType: String): Span = this

                    override fun makeCurrent(): TracingScope {
                        spanActivated.set(true)
                        return TracingScope { spanClosed.set(true) }
                    }

                    override fun end() = Unit

                    override fun end(throwable: Throwable) = Unit
                }

            val propagator =
                ContextPropagator {
                    val captured = customLocal.get()
                    Restorer {
                        val prev = customLocal.get()
                        if (captured == null) {
                            customLocal.remove()
                        } else {
                            customLocal.set(captured)
                        }
                        ContextScope {
                            if (prev == null) {
                                customLocal.remove()
                            } else {
                                customLocal.set(prev)
                            }
                        }
                    }
                }

            val pipeline =
                HttpPipeline.builder(okTransport())
                    .propagate(propagator)
                    .configureCallSpan(
                        object : CallSpanLifecycle {
                            override fun start(
                                call: Call,
                                request: Request,
                            ): Span = span

                            override fun finish(
                                span: Span,
                                response: Response?,
                                error: Throwable?,
                            ) = Unit
                        },
                    )
                    .onRequest(Position.CALL) { req, call ->
                        capturedCall.set(call)
                        seenCustom.set(customLocal.get())
                        req
                    }
                    .build()

            customLocal.set("no-slf4j-caller")
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()

            assertEquals("no-slf4j-caller", seenCustom.get())
            assertTrue(spanActivated.get())
            assertTrue(spanClosed.get())
            assertEquals("worker-prior", pool.submit<String?> { customLocal.get() }.get(5, TimeUnit.SECONDS))

            // Restoring call.context on another thread and Call.NONE.context work without SLF4J
            capturedCall.get()!!.context.restore().close()
            Call.NONE.context.restore().close()
        } finally {
            customLocal.remove()
            pool.shutdownNow()
        }
    }

    @Test
    fun `empty pipeline sendAsync runs without LinkageError when SLF4J is absent`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pipeline = HttpPipeline.builder(okTransport()).build()
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).use { response ->
                assertEquals(Status.OK, response.status)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `throwing EventSink observes and accept do not fail with NoClassDefFoundError when SLF4J is absent`() {
        val throwingObserves =
            object : org.dexpace.sdk.core.http.pipeline.events.EventSink {
                override fun observes(
                    definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<*>,
                ): Boolean = error("observes boom")

                override fun <T : Any> accept(
                    definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) = Unit
            }
        val throwingAccept =
            object : org.dexpace.sdk.core.http.pipeline.events.EventSink {
                override fun observes(
                    definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<*>,
                ): Boolean = true

                override fun <T : Any> accept(
                    definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ): Unit = error("accept boom")
            }
        val pipeline =
            HttpPipeline.builder(okTransport())
                .eventSink(throwingObserves)
                .eventSink(throwingAccept)
                .build()

        pipeline.send(sampleRequest()).use { response ->
            assertEquals(Status.OK, response.status)
        }
    }

    private fun okTransport(): HttpTransport =
        HttpTransport { req, _ ->
            Response.builder()
                .request(req)
                .status(Status.OK)
                .protocol(Protocol.HTTP_1_1)
                .build()
        }

    private fun sampleRequest(): Request =
        Request.builder()
            .method(Method.GET)
            .url(URL("https://api.example/no-slf4j"))
            .build()
}
