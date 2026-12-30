/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.instrumentation.otel

import io.opentelemetry.api.OpenTelemetry
import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.SpanBuilder
import io.opentelemetry.api.trace.SpanContext
import io.opentelemetry.api.trace.SpanKind
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.TraceId
import io.opentelemetry.context.Context
import io.opentelemetry.context.Scope
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter
import io.opentelemetry.sdk.trace.SdkTracerProvider
import io.opentelemetry.sdk.trace.data.SpanData
import io.opentelemetry.sdk.trace.export.SimpleSpanProcessor
import io.opentelemetry.sdk.trace.samplers.Sampler
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.TracingScope
import org.dexpace.sdk.core.instrumentation.makeCurrentWithMdc
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.MDCAdapter
import java.lang.reflect.Proxy
import java.net.ServerSocket
import java.net.URL
import java.time.Duration
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import io.opentelemetry.api.trace.Span as OtelSpan
import io.opentelemetry.api.trace.SpanId as OtelSpanId
import io.opentelemetry.api.trace.Tracer as OtelTracer

/**
 * Conformance tests for [OpenTelemetryTracer] (SD-102, SD-62, OBS-21, OBS-23, OBS-26, OBS-30,
 * OBS-44, XCUT-19, #262).
 */
class OpenTelemetryTracerTest {
    private var exporter: InMemorySpanExporter? = null
    private var tracerProvider: SdkTracerProvider? = null
    private var originalMdcAdapter: MDCAdapter? = null

    private fun activeExporter(): InMemorySpanExporter = checkNotNull(exporter)

    private fun activeProvider(): SdkTracerProvider = checkNotNull(tracerProvider)

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
        originalMdcAdapter = MDC.getMDCAdapter()
        installBasicMdcAdapter()
        MDC.clear()
        val createdExporter = InMemorySpanExporter.create()
        exporter = createdExporter
        tracerProvider =
            SdkTracerProvider.builder()
                .addSpanProcessor(SimpleSpanProcessor.create(createdExporter))
                .build()
    }

    @AfterTest
    fun tearDown() {
        tracerProvider?.close()
        MDC.clear()
        restoreMdcAdapter(originalMdcAdapter)
    }

    @Test
    fun `503 then 200 exports call span and two child client attempt spans with MDC correlation`() {
        val attempt = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val status = if (attempt.incrementAndGet() == 1) Status.SERVICE_UNAVAILABLE else Status.OK
                Response.builder()
                    .request(req)
                    .status(status)
                    .protocol(Protocol.HTTP_1_1)
                    .body(CloseCountingResponseBody.ofText("body"))
                    .build()
            }
        val observedMdc = ArrayList<Pair<String?, String?>>()
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build())
                .install(Tracing.create(sdkTracer))
                .onRequest(Position.ATTEMPT) { req, _ ->
                    observedMdc.add(MDC.get("trace.id") to MDC.get("span.id"))
                    req
                }
                .build()
        val request =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://api.example.com:8443/v1/items?api-version=2026-01&token=secret-tok"))
                .build()
        val options = RequestOptions.builder().operationName("listItems").build()

        pipeline.send(request, options).use { response ->
            assertEquals(Status.OK, response.status)
        }
        assertNull(MDC.get("trace.id"))
        assertNull(MDC.get("span.id"))

        val spans = activeExporter().finishedSpanItems
        assertEquals(3, spans.size)
        val callSpan = spans.single { it.name == "listItems" }
        val attempts = spans.filter { it.name == "GET" }.sortedBy { it.attributes.get(ATTEMPT_KEY) }
        assertCallSpanAndAttempts(callSpan, attempts, observedMdc)
    }

    private fun assertCallSpanAndAttempts(
        callSpan: SpanData,
        attempts: List<SpanData>,
        observedMdc: List<Pair<String?, String?>>,
    ) {
        assertEquals(SpanKind.INTERNAL, callSpan.kind)
        assertEquals(OtelSpanId.getInvalid(), callSpan.parentSpanId)
        assertEquals(StatusCode.UNSET, callSpan.status.statusCode)
        assertTrue(TraceId.isValid(callSpan.traceId))
        assertTrue(OtelSpanId.isValid(callSpan.spanId))
        assertEquals(2, observedMdc.size)
        for ((mdcTraceId, mdcSpanId) in observedMdc) {
            assertEquals(callSpan.traceId, mdcTraceId)
            assertEquals(callSpan.spanId, mdcSpanId)
        }

        assertEquals(2, attempts.size)
        val expectedUrl = "https://api.example.com:8443/v1/items?api-version=2026-01&token=***"
        for (span in attempts) {
            assertEquals(SpanKind.CLIENT, span.kind)
            assertEquals(callSpan.traceId, span.traceId)
            assertEquals(callSpan.spanId, span.parentSpanId)
            assertEquals("GET", span.attributes.get(METHOD_KEY))
            assertEquals(expectedUrl, span.attributes.get(URL_FULL_KEY))
            assertEquals("api.example.com", span.attributes.get(SERVER_ADDRESS_KEY))
            assertEquals(8443L, span.attributes.get(SERVER_PORT_KEY))
            assertEquals(0L, span.attributes.get(HOP_KEY))
        }
        val first = attempts[0]
        assertEquals(1L, first.attributes.get(ATTEMPT_KEY))
        assertEquals(503L, first.attributes.get(STATUS_CODE_KEY))
        assertEquals("503", first.attributes.get(ERROR_TYPE_KEY))
        assertEquals(StatusCode.ERROR, first.status.statusCode)

        val second = attempts[1]
        assertEquals(2L, second.attributes.get(ATTEMPT_KEY))
        assertEquals(200L, second.attributes.get(STATUS_CODE_KEY))
        assertNull(second.attributes.get(ERROR_TYPE_KEY))
        assertEquals(StatusCode.UNSET, second.status.statusCode)
    }

    @Test
    fun `sendAsync on a pool joins the trace of the span current at the call`() {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val otelTracer = activeProvider().get("test")
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(pool)
                    .install(Tracing.create(OpenTelemetryTracer.create(otelTracer)))
                    .build()
            val request = Request.builder().method(Method.GET).url(URL("https://api.example.com/items")).build()
            val serverSpan = otelTracer.spanBuilder("server").startSpan()

            val future = serverSpan.makeCurrent().use { pipeline.sendAsync(request) }
            future.get(FAILSAFE_SECONDS, TimeUnit.SECONDS).close()

            val spans = activeExporter().finishedSpanItems
            val callSpan = spans.single { it.name == "HTTP GET" }
            val attemptSpan = spans.single { it.name == "GET" }
            assertEquals(serverSpan.spanContext.traceId, callSpan.traceId)
            assertEquals(serverSpan.spanContext.spanId, callSpan.parentSpanId)
            assertEquals(callSpan.traceId, attemptSpan.traceId)
            assertEquals(callSpan.spanId, attemptSpan.parentSpanId)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `transport failure marks attempt and call spans as error with exception class and event`() {
        val transport =
            FakeHttpTransport().respond { _, _ ->
                throw NetworkException("connection reset")
            }
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(Tracing.create(sdkTracer))
                .build()
        val request = Request.builder().method(Method.GET).url(URL("https://api.example.com/items")).build()

        assertFailsWith<NetworkException> { pipeline.send(request) }

        val spans = activeExporter().finishedSpanItems
        assertEquals(2, spans.size)
        val callSpan = spans.single { it.kind == SpanKind.INTERNAL }
        val attemptSpan = spans.single { it.kind == SpanKind.CLIENT }
        assertEquals("HTTP GET", callSpan.name)
        assertEquals("GET", attemptSpan.name)
        assertEquals(callSpan.spanId, attemptSpan.parentSpanId)
        for (span in listOf(callSpan, attemptSpan)) {
            assertEquals(StatusCode.ERROR, span.status.statusCode)
            assertEquals(NetworkException::class.java.name, span.attributes.get(ERROR_TYPE_KEY))
            assertNull(span.attributes.get(STATUS_CODE_KEY))
            assertTrue(span.events.any { it.name == "exception" })
        }
    }

    @Test
    fun `structured request, response, and failure logs correlate MDC with the active attempt span`() {
        val captured = ArrayList<Triple<String, String?, String?>>()
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val logging =
            Logging.builder()
                .level(org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel.HEADERS)
                .build()
        val request = Request.builder().method(Method.GET).url(URL("https://api.example.com/items")).build()

        TestSlf4jProvider.delegate = mdcCapturingLogger(captured)
        try {
            // 1. Success path: request and response logs correlate with the attempt span (not the call span).
            val okTransport =
                FakeHttpTransport().respond { req, _ ->
                    Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
                }
            HttpPipeline.builder(okTransport)
                .remove(Retry.ID)
                .install(Tracing.create(sdkTracer))
                .install(logging)
                .build()
                .send(request)
                .close()

            assertAttemptSpanMdcCorrelation(
                captured,
                "request and response log records must carry the attempt span's trace.id and span.id in MDC",
            )

            // 2. Failure path: request and failure logs correlate with the failed attempt span.
            captured.clear()
            activeExporter().reset()
            val failTransport = FakeHttpTransport().respond { _, _ -> throw NetworkException("reset") }
            val failPipeline =
                HttpPipeline.builder(failTransport)
                    .remove(Retry.ID)
                    .install(Tracing.create(sdkTracer))
                    .install(logging)
                    .build()
            assertFailsWith<NetworkException> { failPipeline.send(request) }

            assertAttemptSpanMdcCorrelation(
                captured,
                "request and failure log records must carry the attempt span's trace.id and span.id in MDC",
            )
        } finally {
            TestSlf4jProvider.delegate = null
        }
    }

    private fun assertAttemptSpanMdcCorrelation(
        captured: List<Triple<String, String?, String?>>,
        message: String,
    ) {
        val spans = activeExporter().finishedSpanItems
        val callSpan = spans.single { it.kind == SpanKind.INTERNAL }
        val attemptSpan = spans.single { it.kind == SpanKind.CLIENT }
        assertTrue(callSpan.spanId != attemptSpan.spanId)
        assertEquals(
            listOf(
                Triple("http.request", attemptSpan.traceId, attemptSpan.spanId),
                Triple("http.response", attemptSpan.traceId, attemptSpan.spanId),
            ),
            captured,
            message,
        )
    }

    private fun mdcCapturingLogger(captured: MutableList<Triple<String, String?, String?>>): org.slf4j.Logger {
        val delegate = org.dexpace.sdk.core.testing.RecordingSlf4jLogger()
        return object : org.slf4j.Logger by delegate {
            override fun atLevel(level: org.slf4j.event.Level): org.slf4j.spi.LoggingEventBuilder {
                val inner = delegate.atLevel(level)
                var eventName: String? = null
                return object : org.slf4j.spi.LoggingEventBuilder by inner {
                    override fun addKeyValue(
                        key: String?,
                        value: Any?,
                    ): org.slf4j.spi.LoggingEventBuilder {
                        if (key == "event" && value is String) {
                            eventName = value
                        }
                        inner.addKeyValue(key, value)
                        return this
                    }

                    override fun log() {
                        eventName?.let { captured.add(Triple(it, MDC.get("trace.id"), MDC.get("span.id"))) }
                        inner.log()
                    }

                    override fun log(msg: String?) {
                        eventName?.let { captured.add(Triple(it, MDC.get("trace.id"), MDC.get("span.id"))) }
                        inner.log(msg)
                    }
                }
            }
        }
    }

    @Test
    fun `sampled-out OpenTelemetry span with valid ids pushes MDC keys and drops mutators`() {
        val unsampledExporter = InMemorySpanExporter.create()
        val unsampledProvider =
            SdkTracerProvider.builder()
                .setSampler(Sampler.alwaysOff())
                .addSpanProcessor(SimpleSpanProcessor.create(unsampledExporter))
                .build()
        try {
            val sdkTracer = OpenTelemetryTracer.create(unsampledProvider.get("test"))
            val span = sdkTracer.startSpan("dropped")
            assertFalse(span.isRecording)
            assertTrue(TraceId.isValid(span.traceId))
            assertTrue(OtelSpanId.isValid(span.spanId))

            span.makeCurrentWithMdc().use {
                assertEquals(span.traceId, MDC.get("trace.id"))
                assertEquals(span.spanId, MDC.get("span.id"))
            }
            assertNull(MDC.get("trace.id"))
            assertNull(MDC.get("span.id"))

            span.setAttribute("k", "v").setError("500").end()
            assertTrue(unsampledExporter.finishedSpanItems.isEmpty())
        } finally {
            unsampledProvider.close()
        }
    }

    @Test
    fun `no-op and all-zero spans report W3C invalid sentinels and push no MDC keys`() {
        val noopOtelSpan = OpenTelemetryTracer.create(OpenTelemetry.noop().getTracer("test")).startSpan("noop")
        assertFalse(noopOtelSpan.isRecording)
        assertEquals(TraceId.getInvalid(), noopOtelSpan.traceId)
        assertEquals(OtelSpanId.getInvalid(), noopOtelSpan.spanId)
        noopOtelSpan.makeCurrentWithMdc().use {
            assertNull(MDC.get("trace.id"))
            assertNull(MDC.get("span.id"))
        }

        assertEquals(TraceId.getInvalid(), Span.NOOP.traceId)
        assertEquals(OtelSpanId.getInvalid(), Span.NOOP.spanId)
        Span.NOOP.makeCurrentWithMdc().use {
            assertNull(MDC.get("trace.id"))
            assertNull(MDC.get("span.id"))
        }

        val validTrace = "0af7651916cd43dd8448eb211c80319c"
        val validSpan = "00f067aa0ba902b7"
        testSpanWithIds(validTrace, OtelSpanId.getInvalid()).makeCurrentWithMdc().use {
            assertNull(MDC.get("trace.id"))
            assertNull(MDC.get("span.id"))
        }
        testSpanWithIds(TraceId.getInvalid(), validSpan).makeCurrentWithMdc().use {
            assertNull(MDC.get("trace.id"))
            assertNull(MDC.get("span.id"))
        }
    }

    @Test
    fun `empty ids from another OpenTelemetry implementation report the W3C invalid sentinels`() {
        // The OpenTelemetry SDK's SpanContext never holds an empty id, but SpanContext is an interface
        // another implementation may answer with one; the bridge reports the sentinels (OBS-26).
        val emptyIds: SpanContext =
            recordingProxy(mutableListOf()) { method ->
                when (method.name) {
                    "getTraceId", "getSpanId" -> ""
                    else -> chainedOrDefault(method, null)
                }
            }
        val otelSpan: io.opentelemetry.api.trace.Span =
            recordingProxy(mutableListOf()) { method ->
                if (method.name == "getSpanContext") emptyIds else chainedOrDefault(method, null)
            }

        val span = OpenTelemetrySpan(otelSpan)

        assertEquals(TraceId.getInvalid(), span.traceId)
        assertEquals(OtelSpanId.getInvalid(), span.spanId)
    }

    @Test
    fun `secret header and secret query parameter never leak into exported spans`() {
        val authSecret = "planted-auth-secret-991"
        val querySecret = "planted-query-secret-773"
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val transport = OkHttpTransport.builder().build()
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .addSecretQueryParameter("api_key")
                    .install(Logging.builder().allowedQueryParameterNames(setOf("api_key")).build())
                    .install(Tracing.create(sdkTracer))
                    .build()

            val answeredReq =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("http://127.0.0.1:${server.port}/items?api_key=$querySecret"))
                    .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer $authSecret")
                    .build()
            pipeline.send(answeredReq).use { assertEquals(Status.OK, it.status) }

            val closedPort = allocateClosedPort()
            val refusedReq =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("http://127.0.0.1:$closedPort/items?api_key=$querySecret"))
                    .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer $authSecret")
                    .build()
            assertFailsWith<NetworkException> { pipeline.send(refusedReq) }

            assertNoSecretInSpans(activeExporter().finishedSpanItems, listOf(authSecret, querySecret))
        } finally {
            server.close()
            transport.close()
        }
    }

    @Test
    fun `two-at userinfo URL never leaks into exported spans on success or refused connection`() {
        val userinfoSecret = "planted-userinfo-pw-554"
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val transport = OkHttpTransport.builder().build()
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(Tracing.create(sdkTracer))
                    .build()

            val answeredReq =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("http://user:$userinfoSecret@extra@127.0.0.1:${server.port}/items"))
                    .build()
            pipeline.send(answeredReq).use { assertEquals(Status.OK, it.status) }

            val closedPort = allocateClosedPort()
            val refusedReq =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("http://user:$userinfoSecret@extra@127.0.0.1:$closedPort/items"))
                    .build()
            assertFailsWith<NetworkException> { pipeline.send(refusedReq) }

            assertNoSecretInSpans(activeExporter().finishedSpanItems, listOf(userinfoSecret))
        } finally {
            server.close()
            transport.close()
        }
    }

    @Test
    fun `attribute types map to OpenTelemetry types and empty keys are ignored`() {
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val startAttrs =
            linkedMapOf<String, Any>(
                "" to "ignored",
                "s" to "str",
                "l" to 10L,
                "i" to 20,
                "sh" to 3.toShort(),
                "b" to 4.toByte(),
                "d" to 1.5,
                "f" to 2.5f,
                "bool" to true,
                "obj" to Duration.ofSeconds(5),
            )
        val span = sdkTracer.startSpan("typed", startAttrs)
        span.setAttribute("", "ignored2")
            .setAttribute("post.s", "hello")
            .setAttribute("post.l", 11L)
            .setAttribute("post.i", 21)
            .setAttribute("post.sh", 5.toShort())
            .setAttribute("post.b", 6.toByte())
            .setAttribute("post.d", 3.5)
            .setAttribute("post.f", 4.5f)
            .setAttribute("post.bool", false)
            .setAttribute("post.obj", Duration.ofSeconds(9))
        span.end()

        val exported = activeExporter().finishedSpanItems.single()
        assertEquals("str", exported.attributes.get(AttributeKey.stringKey("s")))
        assertEquals(10L, exported.attributes.get(AttributeKey.longKey("l")))
        assertEquals(20L, exported.attributes.get(AttributeKey.longKey("i")))
        assertEquals(3L, exported.attributes.get(AttributeKey.longKey("sh")))
        assertEquals(4L, exported.attributes.get(AttributeKey.longKey("b")))
        assertEquals(1.5, exported.attributes.get(AttributeKey.doubleKey("d")))
        assertEquals(2.5, exported.attributes.get(AttributeKey.doubleKey("f")))
        assertEquals(true, exported.attributes.get(AttributeKey.booleanKey("bool")))
        assertEquals("PT5S", exported.attributes.get(AttributeKey.stringKey("obj")))
        assertEquals("hello", exported.attributes.get(AttributeKey.stringKey("post.s")))
        assertEquals(11L, exported.attributes.get(AttributeKey.longKey("post.l")))
        assertEquals(21L, exported.attributes.get(AttributeKey.longKey("post.i")))
        assertEquals(5L, exported.attributes.get(AttributeKey.longKey("post.sh")))
        assertEquals(6L, exported.attributes.get(AttributeKey.longKey("post.b")))
        assertEquals(3.5, exported.attributes.get(AttributeKey.doubleKey("post.d")))
        assertEquals(4.5, exported.attributes.get(AttributeKey.doubleKey("post.f")))
        assertEquals(false, exported.attributes.get(AttributeKey.booleanKey("post.bool")))
        assertEquals("PT9S", exported.attributes.get(AttributeKey.stringKey("post.obj")))
        assertNull(exported.attributes.get(AttributeKey.stringKey("")))
    }

    @Test
    fun `empty attribute keys never reach the OpenTelemetry span builder or span`() {
        // The OpenTelemetry SDK drops an empty key itself, so these proxies record what the bridge
        // passes on: another implementation of the API need not drop it.
        val keys = mutableListOf<String>()
        lateinit var otelSpan: io.opentelemetry.api.trace.Span
        otelSpan =
            recordingProxy(keys) { method ->
                when (method.name) {
                    "isRecording" -> true
                    "getSpanContext" -> SpanContext.getInvalid()
                    else -> chainedOrDefault(method, otelSpan)
                }
            }
        lateinit var builder: SpanBuilder
        builder =
            recordingProxy(keys) { method ->
                if (method.name == "startSpan") otelSpan else chainedOrDefault(method, builder)
            }
        val otelTracer: io.opentelemetry.api.trace.Tracer =
            recordingProxy(keys) { method ->
                if (method.name == "spanBuilder") builder else chainedOrDefault(method, null)
            }

        OpenTelemetryTracer.create(otelTracer)
            .startSpan("s", linkedMapOf<String, Any>("" to "a", "start" to "v"))
            .setAttribute("", "b")
            .setAttribute("later", 1L)

        assertEquals(listOf("start", "later"), keys)

        // Direct OpenTelemetrySpan.setAttribute("") must also ignore empty keys without touching the delegate.
        val directCalls = mutableListOf<String>()
        lateinit var directSpan: io.opentelemetry.api.trace.Span
        directSpan =
            recordingProxy(directCalls) { method ->
                when (method.name) {
                    "isRecording" -> {
                        directCalls += "isRecording"
                        true
                    }
                    "getSpanContext" -> SpanContext.getInvalid()
                    else -> chainedOrDefault(method, directSpan)
                }
            }
        OpenTelemetrySpan(directSpan).setAttribute("", "ignored")
        assertEquals(emptyList(), directCalls, "empty key must be skipped before checking isRecording or setAttribute")
    }

    /**
     * A dynamic proxy of [T] that records the key of every `setAttribute` call in [keys] and returns
     * itself for it, answering every other method by [answer].
     */
    private inline fun <reified T : Any> recordingProxy(
        keys: MutableList<String>,
        crossinline answer: (java.lang.reflect.Method) -> Any?,
    ): T {
        val type = T::class.java
        lateinit var self: T
        self =
            type.cast(
                Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                    when (method.name) {
                        "setAttribute" -> {
                            val key = args!![0]
                            keys += if (key is AttributeKey<*>) key.key else key as String
                            self
                        }
                        "toString" -> "recordingProxy(${type.simpleName})"
                        "hashCode" -> System.identityHashCode(self)
                        "equals" -> args!![0] === self
                        else -> answer(method)
                    }
                },
            )
        return self
    }

    /** [self] for a method returning its own type (a builder or span chain), else a zero value. */
    private fun chainedOrDefault(
        method: java.lang.reflect.Method,
        self: Any?,
    ): Any? =
        when {
            self != null && method.returnType.isInstance(self) -> self
            method.returnType == java.lang.Boolean.TYPE -> false
            else -> null
        }

    @Test
    fun `end is idempotent and post-end mutators are no-ops`() {
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val span = sdkTracer.startSpan("once")
        assertTrue(span.isRecording)
        span.end()
        assertFalse(span.isRecording)
        span.setAttribute("late", "value").setError("late").end(IllegalStateException("late"))
        span.end()

        val errorSpan = sdkTracer.startSpan("errOnce")
        errorSpan.end(IllegalStateException("boom"))
        errorSpan.end(IllegalStateException("second"))

        val exported = activeExporter().finishedSpanItems
        assertEquals(2, exported.size)
        val okData = exported.single { it.name == "once" }
        assertEquals(StatusCode.UNSET, okData.status.statusCode)
        assertNull(okData.attributes.get(AttributeKey.stringKey("late")))
        assertTrue(okData.events.isEmpty())

        val errData = exported.single { it.name == "errOnce" }
        assertEquals(StatusCode.ERROR, errData.status.statusCode)
        assertEquals(1, errData.events.size)
    }

    @Test
    fun `throwing delegate and throwing attribute values never throw and toString leaks nothing`() {
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val badValue =
            object {
                override fun toString(): String = error("toString boom")
            }
        val span = sdkTracer.startSpan("safe", mapOf("secret" to "planted-attr", "bad" to badValue))
        span.setAttribute("bad2", badValue)
        assertEquals("OpenTelemetryTracer", sdkTracer.toString())
        assertFalse(span.toString().contains("planted-attr"))
        span.end()

        val throwingTracer = OpenTelemetryTracer.create(ThrowingOtelTracer)
        assertEquals(Span.NOOP, throwingTracer.startSpan("ignored"))

        val throwingSpan = OpenTelemetrySpan(ThrowingOtelSpan)
        assertEquals(TraceId.getInvalid(), throwingSpan.traceId)
        assertEquals(OtelSpanId.getInvalid(), throwingSpan.spanId)
        assertFalse(throwingSpan.isRecording)
        throwingSpan.setAttribute("k", "v").setError("E").makeCurrent().use { }
        throwingSpan.end()

        val throwingEndSpan = OpenTelemetrySpan(ThrowingEndOtelSpan)
        throwingEndSpan.setError("E").makeCurrent().use { }
        throwingEndSpan.end(IllegalStateException("boom"))
    }

    @Test
    fun `end with throwable whose getMessage throws still ends and exports error span`() {
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val span = sdkTracer.startSpan("throwing-message-span")
        val broken =
            object : RuntimeException() {
                override val message: String
                    get() = error("message boom")
            }
        span.end(broken)
        val exported = activeExporter().finishedSpanItems
        assertEquals(1, exported.size, "span must still end and export even when recordException throws")
        assertEquals(StatusCode.ERROR, exported.single().status.statusCode)
    }

    @Test
    fun `tracer and span callbacks are safe under concurrent start, mutation, and end`() {
        val sdkTracer = OpenTelemetryTracer.create(activeProvider().get("test"))
        val shared = sdkTracer.startSpan("shared-concurrent-span")
        val threads = 8
        val barrier = CyclicBarrier(threads)
        val pool = Executors.newFixedThreadPool(threads)
        val failure = AtomicReference<Throwable?>()
        try {
            val futures =
                (0 until threads).map { i ->
                    pool.submit {
                        try {
                            barrier.await(5, TimeUnit.SECONDS)
                            val perThread = sdkTracer.startSpan("thread-$i", mapOf("http.request.method" to "GET"))
                            perThread.setAttribute("worker", i.toLong())
                            perThread.makeCurrent().use { }
                            shared.setAttribute("k-$i", "v-$i")
                            shared.setError("E-$i")
                            shared.makeCurrent().use { }
                            shared.end()
                            perThread.end()
                        } catch (t: Throwable) {
                            failure.compareAndSet(null, t)
                        }
                    }
                }
            futures.forEach { it.get(5, TimeUnit.SECONDS) }
            assertNull(failure.get(), "concurrent tracer/span callbacks must not throw")
            assertEquals(threads + 1, activeExporter().finishedSpanItems.size)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun assertNoSecretInSpans(
        spans: List<SpanData>,
        secrets: List<String>,
    ) {
        assertTrue(spans.size >= 4, "expected spans for both answered and refused calls, got ${spans.size}")
        for (span in spans) {
            for (secret in secrets) {
                assertFalse(span.name.contains(secret), "secret leaked in span name: ${span.name}")
                assertFalse(
                    span.status.description.contains(secret),
                    "secret leaked in status description: ${span.status.description}",
                )
                span.attributes.forEach { key, value ->
                    assertFalse(
                        value.toString().contains(secret),
                        "secret leaked in span attribute ${key.key}: $value",
                    )
                }
                for (event in span.events) {
                    event.attributes.forEach { key, value ->
                        assertFalse(
                            value.toString().contains(secret),
                            "secret leaked in span event ${event.name}.${key.key}: $value",
                        )
                    }
                }
            }
        }
    }

    private fun allocateClosedPort(): Int = ServerSocket(0).use { it.localPort }

    private fun testSpanWithIds(
        traceId: String,
        spanId: String,
    ): Span =
        object : Span {
            override val isRecording: Boolean = true
            override val traceId: String = traceId
            override val spanId: String = spanId

            override fun setAttribute(
                key: String,
                value: Any,
            ): Span = this

            override fun setError(errorType: String): Span = this

            override fun makeCurrent(): TracingScope = TracingScope { }

            override fun end() = Unit

            override fun end(throwable: Throwable) = Unit
        }

    private companion object {
        const val FAILSAFE_SECONDS: Long = 10L
        val METHOD_KEY: AttributeKey<String> = AttributeKey.stringKey("http.request.method")
        val URL_FULL_KEY: AttributeKey<String> = AttributeKey.stringKey("url.full")
        val SERVER_ADDRESS_KEY: AttributeKey<String> = AttributeKey.stringKey("server.address")
        val SERVER_PORT_KEY: AttributeKey<Long> = AttributeKey.longKey("server.port")
        val STATUS_CODE_KEY: AttributeKey<Long> = AttributeKey.longKey("http.response.status_code")
        val ERROR_TYPE_KEY: AttributeKey<String> = AttributeKey.stringKey("error.type")
        val ATTEMPT_KEY: AttributeKey<Long> = AttributeKey.longKey("attempt")
        val HOP_KEY: AttributeKey<Long> = AttributeKey.longKey("hop")
    }
}

private fun installBasicMdcAdapter() {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
    field.isAccessible = true
    field.set(null, BasicMDCAdapter())
}

private fun restoreMdcAdapter(adapter: MDCAdapter?) {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
    field.isAccessible = true
    field.set(null, adapter)
}

private object ThrowingOtelTracer : OtelTracer {
    override fun spanBuilder(spanName: String): SpanBuilder = error("builder failed")
}

private object ThrowingOtelSpan : OtelSpan {
    override fun <T : Any> setAttribute(
        key: AttributeKey<T>,
        value: T?,
    ): OtelSpan = error("attr failed")

    override fun addEvent(
        name: String,
        attributes: Attributes,
    ): OtelSpan = this

    override fun addEvent(
        name: String,
        attributes: Attributes,
        timestamp: Long,
        unit: TimeUnit,
    ): OtelSpan = this

    override fun setStatus(
        statusCode: StatusCode,
        description: String,
    ): OtelSpan = error("status failed")

    override fun recordException(
        exception: Throwable,
        additionalAttributes: Attributes,
    ): OtelSpan = error("record failed")

    override fun updateName(name: String): OtelSpan = this

    override fun end() = error("end failed")

    override fun end(
        timestamp: Long,
        unit: TimeUnit,
    ) = error("end failed")

    override fun getSpanContext(): SpanContext = error("ctx failed")

    override fun isRecording(): Boolean = error("recording failed")

    override fun storeInContext(context: Context): Context = error("context failed")
}

private object ThrowingEndOtelSpan : OtelSpan {
    override fun <T : Any> setAttribute(
        key: AttributeKey<T>,
        value: T?,
    ): OtelSpan = error("attr failed")

    override fun addEvent(
        name: String,
        attributes: Attributes,
    ): OtelSpan = this

    override fun addEvent(
        name: String,
        attributes: Attributes,
        timestamp: Long,
        unit: TimeUnit,
    ): OtelSpan = this

    override fun setStatus(
        statusCode: StatusCode,
        description: String,
    ): OtelSpan = error("status failed")

    override fun recordException(
        exception: Throwable,
        additionalAttributes: Attributes,
    ): OtelSpan = error("record failed")

    override fun updateName(name: String): OtelSpan = this

    override fun end() = error("end failed")

    override fun end(
        timestamp: Long,
        unit: TimeUnit,
    ) = error("end failed")

    override fun getSpanContext(): SpanContext = SpanContext.getInvalid()

    override fun isRecording(): Boolean = true

    override fun makeCurrent(): Scope = Scope { error("close failed") }

    override fun storeInContext(context: Context): Context = Context.current()
}
