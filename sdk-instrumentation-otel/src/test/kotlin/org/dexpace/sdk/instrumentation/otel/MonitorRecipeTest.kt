/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.instrumentation.otel

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.metrics.Meter
import io.opentelemetry.sdk.metrics.SdkMeterProvider
import io.opentelemetry.sdk.metrics.data.HistogramPointData
import io.opentelemetry.sdk.metrics.data.LongPointData
import io.opentelemetry.sdk.testing.exporter.InMemoryMetricReader
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.Subscription
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import java.net.MalformedURLException
import java.net.ServerSocket
import java.net.URL
import java.time.Duration
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val HTTP_ERROR_STATUS: Int = 400
private const val NANOS_PER_SECOND: Double = 1_000_000_000.0

/**
 * Compiles and executes the documented OpenTelemetry metrics recipe over [Monitor] and
 * [CoreEvents.CALL_FINISHED] (SD-69, §6.9, OBS-32, EVT-13, #545, #263).
 */
class MonitorRecipeTest {
    private var reader: InMemoryMetricReader? = null
    private var meterProvider: SdkMeterProvider? = null

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
        val createdReader = InMemoryMetricReader.create()
        reader = createdReader
        meterProvider = SdkMeterProvider.builder().registerMetricReader(createdReader).build()
    }

    @AfterTest
    fun tearDown() {
        meterProvider?.close()
    }

    // -- Documented Monitor metrics recipe (printed verbatim in README.md) --
    private fun registerHttpMetrics(
        monitor: Monitor,
        meter: Meter,
    ): Subscription {
        val duration =
            meter.histogramBuilder("http.client.request.duration")
                .setDescription("Duration of HTTP client requests.")
                .setUnit("s")
                .build()
        val requests =
            meter.counterBuilder("http.client.request.count")
                .setDescription("Total number of HTTP client requests.")
                .setUnit("{request}")
                .build()
        return monitor.subscribe(CoreEvents.CALL_FINISHED) { event, _ ->
            val attrs = Attributes.builder().put("http.request.method", event.method.name)
            val parsed =
                try {
                    URL(event.url)
                } catch (_: MalformedURLException) {
                    null
                }
            if (parsed != null) {
                val host = parsed.host.removeSurrounding("[", "]")
                if (host.isNotEmpty()) {
                    attrs.put("server.address", host)
                }
                val port = if (parsed.port != -1) parsed.port else parsed.defaultPort
                if (port > 0) {
                    attrs.put("server.port", port.toLong())
                }
            }
            val status = event.status
            if (status != null) {
                attrs.put("http.response.status_code", status.toLong())
            }
            val errorType = event.errorType ?: status?.takeIf { it >= HTTP_ERROR_STATUS }?.toString()
            if (errorType != null) {
                attrs.put("error.type", errorType)
            }
            val built = attrs.build()
            duration.record(event.durationNanos / NANOS_PER_SECOND, built)
            requests.add(1L, built)
        }
    }

    @Test
    fun `recipe records duration in seconds and count for 200, 503, and refused connection`() {
        val activeReader = checkNotNull(reader)
        val meter = checkNotNull(meterProvider).get("dexpace-sdk")
        val monitor = Monitor.create()
        val subscription = registerHttpMetrics(monitor, meter)
        val transport = OkHttpTransport.builder().build()
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse.Builder().code(200).body("ok").build())
            server.enqueue(MockResponse.Builder().code(503).body("busy").build())
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(monitor)
                    .build()

            val okUrl = URL("http://127.0.0.1:${server.port}/items")
            pipeline.send(Request.builder().method(Method.GET).url(okUrl).build()).use {
                assertEquals(Status.OK, it.status)
            }
            pipeline.send(Request.builder().method(Method.GET).url(okUrl).build()).use {
                assertEquals(Status.SERVICE_UNAVAILABLE, it.status)
            }
            val closedPort = ServerSocket(0).use { it.localPort }
            val refusedUrl = URL("http://127.0.0.1:$closedPort/items")
            assertFailsWith<NetworkException> {
                pipeline.send(Request.builder().method(Method.GET).url(refusedUrl).build())
            }

            assertThreeOutcomeMetrics(activeReader, server.port.toLong(), closedPort.toLong())
        } finally {
            subscription.close()
            server.close()
            transport.close()
        }
    }

    private fun assertThreeOutcomeMetrics(
        activeReader: InMemoryMetricReader,
        serverPort: Long,
        closedPort: Long,
    ) {
        val metrics = activeReader.collectAllMetrics().associateBy { it.name }
        val duration = checkNotNull(metrics["http.client.request.duration"])
        assertEquals("s", duration.unit)
        val histPoints = duration.histogramData.points
        assertEquals(3, histPoints.size)
        assertOutcomePoint(histPoints.single { it.attributes.get(STATUS_CODE_KEY) == 200L }, serverPort, 200L, null)
        assertOutcomePoint(histPoints.single { it.attributes.get(STATUS_CODE_KEY) == 503L }, serverPort, 503L, "503")
        assertOutcomePoint(
            histPoints.single { it.attributes.get(STATUS_CODE_KEY) == null },
            closedPort,
            null,
            NetworkException::class.java.name,
        )

        val count = checkNotNull(metrics["http.client.request.count"])
        assertEquals("{request}", count.unit)
        val countPoints = count.longSumData.points
        assertEquals(3, countPoints.size)
        assertCountPoint(countPoints.single { it.attributes.get(STATUS_CODE_KEY) == 200L }, serverPort, 200L, null)
        assertCountPoint(countPoints.single { it.attributes.get(STATUS_CODE_KEY) == 503L }, serverPort, 503L, "503")
        assertCountPoint(
            countPoints.single { it.attributes.get(STATUS_CODE_KEY) == null },
            closedPort,
            null,
            NetworkException::class.java.name,
        )
    }

    private fun assertOutcomePoint(
        point: HistogramPointData,
        expectedPort: Long,
        expectedStatus: Long?,
        expectedErrorType: String?,
    ) {
        assertEquals(1L, point.count)
        assertTrue(point.sum >= 0.0)
        assertEquals("GET", point.attributes.get(METHOD_KEY))
        assertEquals("127.0.0.1", point.attributes.get(SERVER_ADDRESS_KEY))
        assertEquals(expectedPort, point.attributes.get(SERVER_PORT_KEY))
        assertEquals(expectedStatus, point.attributes.get(STATUS_CODE_KEY))
        assertEquals(expectedErrorType, point.attributes.get(ERROR_TYPE_KEY))
    }

    private fun assertCountPoint(
        point: LongPointData,
        expectedPort: Long,
        expectedStatus: Long?,
        expectedErrorType: String?,
    ) {
        assertEquals(1L, point.value)
        assertEquals("GET", point.attributes.get(METHOD_KEY))
        assertEquals("127.0.0.1", point.attributes.get(SERVER_ADDRESS_KEY))
        assertEquals(expectedPort, point.attributes.get(SERVER_PORT_KEY))
        assertEquals(expectedStatus, point.attributes.get(STATUS_CODE_KEY))
        assertEquals(expectedErrorType, point.attributes.get(ERROR_TYPE_KEY))
    }

    @Test
    fun `recipe records exact duration in seconds rather than milliseconds`() {
        val activeReader = checkNotNull(reader)
        val meter = checkNotNull(meterProvider).get("dexpace-sdk")
        val clock = ManualClock()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                clock.advance(Duration.ofMillis(1500))
                Response.builder()
                    .request(req)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .body(CloseCountingResponseBody.ofText("ok"))
                    .build()
            }
        val monitor = Monitor.create()
        val subscription = registerHttpMetrics(monitor, meter)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .install(monitor)
                    .build()
            val req = Request.builder().method(Method.POST).url(URL("https://api.example.com/orders")).build()
            pipeline.send(req).use { assertEquals(Status.OK, it.status) }

            val duration = activeReader.collectAllMetrics().single { it.name == "http.client.request.duration" }
            assertEquals("s", duration.unit)
            val point = duration.histogramData.points.single()
            assertEquals(1.5, point.sum, 1e-9)
            assertEquals("POST", point.attributes.get(METHOD_KEY))
            assertEquals("api.example.com", point.attributes.get(SERVER_ADDRESS_KEY))
            assertEquals(443L, point.attributes.get(SERVER_PORT_KEY))
            assertEquals(200L, point.attributes.get(STATUS_CODE_KEY))
            assertNull(point.attributes.get(ERROR_TYPE_KEY))
        } finally {
            subscription.close()
        }
    }

    @Test
    fun `recipe strips brackets from IPv6 literal host in server address`() {
        val activeReader = checkNotNull(reader)
        val meter = checkNotNull(meterProvider).get("dexpace-sdk")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .body(CloseCountingResponseBody.ofText("ok"))
                    .build()
            }
        val monitor = Monitor.create()
        val subscription = registerHttpMetrics(monitor, meter)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(monitor)
                    .build()
            val req = Request.builder().method(Method.GET).url(URL("https://[::1]:8443/orders")).build()
            pipeline.send(req).use { assertEquals(Status.OK, it.status) }

            val metrics = activeReader.collectAllMetrics().associateBy { it.name }
            val durationPoint = checkNotNull(metrics["http.client.request.duration"]).histogramData.points.single()
            assertEquals("::1", durationPoint.attributes.get(SERVER_ADDRESS_KEY))
            assertEquals(8443L, durationPoint.attributes.get(SERVER_PORT_KEY))

            val countPoint = checkNotNull(metrics["http.client.request.count"]).longSumData.points.single()
            assertEquals("::1", countPoint.attributes.get(SERVER_ADDRESS_KEY))
            assertEquals(8443L, countPoint.attributes.get(SERVER_PORT_KEY))
        } finally {
            subscription.close()
        }
    }

    private companion object {
        val METHOD_KEY: AttributeKey<String> = AttributeKey.stringKey("http.request.method")
        val SERVER_ADDRESS_KEY: AttributeKey<String> = AttributeKey.stringKey("server.address")
        val SERVER_PORT_KEY: AttributeKey<Long> = AttributeKey.longKey("server.port")
        val STATUS_CODE_KEY: AttributeKey<Long> = AttributeKey.longKey("http.response.status_code")
        val ERROR_TYPE_KEY: AttributeKey<String> = AttributeKey.stringKey("error.type")
    }
}
