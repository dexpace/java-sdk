/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.core.testing.RecordingTracer
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.slf4j.event.Level
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * Logging at body level does nothing to a call whose logger can emit none of its events: neither
 * body is wrapped for a preview no event would carry (OBS-1). A logger with only WARN on emits none
 * of the INFO events (request, response, body) and reads no body ahead for them (OBS-36), yet still
 * logs a failed exchange and a body read error, each a WARN event (OBS-39, BODY-38).
 */
class LoggingDisabledBackendTest {
    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private val items = "https://api.example/items"

    private class Exchange(
        val sentBody: RequestBody?,
        val requestBody: RequestBody,
        val deliveredBody: Any?,
        val responseBody: ResponseBody,
    )

    private fun bodyLogging(fake: RecordingSlf4jLogger): Logging =
        Logging.builder()
            .level(HttpLogLevel.BODY_AND_HEADERS)
            .enableReadAheadPreview(true)
            .logger(ClientLogger.forTesting(fake))
            .build()

    private fun respondWith(
        request: Request,
        body: ResponseBody,
    ): Response = Response.builder().request(request).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()

    private fun exchange(
        fake: RecordingSlf4jLogger,
        responseBody: ResponseBody = CloseCountingResponseBody.ofText("ok"),
    ): Exchange {
        val sent = AtomicReference<RequestBody?>()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                sent.set(req.body)
                respondWith(req, responseBody)
            }
        val requestBody = oneShotBody("payload")
        val request = Request.builder().method(Method.POST).url(items).body(requestBody).build()
        val delivered = HttpPipeline.builder(transport).install(bodyLogging(fake)).build().send(request)
        return delivered.use { Exchange(sent.get(), requestBody, it.body, responseBody) }
    }

    @Test
    fun `a backend with INFO and WARN off leaves both bodies as they were`() {
        val exchange = exchange(RecordingSlf4jLogger(threshold = Level.ERROR))
        assertSame(exchange.requestBody, exchange.sentBody)
        assertSame(exchange.responseBody, exchange.deliveredBody)
    }

    @Test
    fun `a backend with INFO on wraps both bodies for their previews`() {
        val exchange = exchange(RecordingSlf4jLogger(threshold = Level.INFO))
        assertNotSame(exchange.requestBody, exchange.sentBody)
        assertNotSame(exchange.responseBody, exchange.deliveredBody)
    }

    @Test
    fun `a backend with only WARN on emits no INFO event and reads no body ahead`() {
        val fake = RecordingSlf4jLogger(threshold = Level.WARN)
        // Short and of known length, so read-ahead would preview it were INFO on.
        val responseBody = SourceCountingBody("ok")

        exchange(fake, responseBody)

        assertEquals(0, responseBody.sources.get(), "the body is opened only by its reader")
        assertEquals(emptyList(), fake.records)
    }

    @Test
    fun `a backend with only WARN on still logs a failed exchange with its request body preview`() {
        val fake = RecordingSlf4jLogger(threshold = Level.WARN)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                // The request is sent, so its body is written, before the exchange fails.
                req.body?.writeTo(Io.provider.buffer())
                throw IOException("connection reset")
            }
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).install(bodyLogging(fake)).build()
        val request = Request.builder().method(Method.POST).url(items).body(oneShotBody("payload")).build()

        val thrown = assertFailsWith<IOException> { pipeline.send(request) }

        val record = fake.records.single()
        assertEquals(Level.WARN, record.level)
        val fields = record.keyValues.associate { it.key to it.value }
        assertEquals("http.response", fields["event"])
        assertEquals(items, fields["url.full"])
        assertEquals(thrown.javaClass.name, fields["error.type"])
        assertEquals("payload", fields["request.body.preview"])
    }

    @Test
    fun `a backend with only WARN on still logs a response body read error`() {
        val fake = RecordingSlf4jLogger(threshold = Level.WARN)
        val boom = IOException("read reset")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                respondWith(req, ResponseBody.create(Io.provider.bufferedSource(FailingSource(boom))))
            }
        val pipeline = HttpPipeline.builder(transport).install(bodyLogging(fake)).build()

        pipeline.send(Request.builder().method(Method.GET).url(items).build()).use { response ->
            assertSame(boom, assertFailsWith<IOException> { response.body?.string() })
        }

        val record = fake.records.single()
        assertEquals(Level.WARN, record.level)
        val fields = record.keyValues.associate { it.key to it.value }
        assertEquals("http.response.body", fields["event"])
        assertEquals(IOException::class.java.name, fields["error.type"])
        assertSame(boom, record.cause)
    }

    @Test
    fun `a backend with INFO and WARN off and no tracer skips LoggingStage and never reads the clock`() {
        val fake = RecordingSlf4jLogger(threshold = Level.ERROR)
        val clockReads = AtomicInteger(0)
        val countingClock =
            object : org.dexpace.sdk.core.config.Clock {
                override fun nanoTime(): Long {
                    clockReads.incrementAndGet()
                    return 0L
                }

                override fun now(): java.time.Instant = java.time.Instant.EPOCH

                override fun sleep(duration: java.time.Duration) {}
            }
        val transport =
            FakeHttpTransport().respond { req, _ ->
                respondWith(req, CloseCountingResponseBody.ofText("ok"))
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(countingClock)
                .install(bodyLogging(fake))
                .build()

        pipeline.send(Request.builder().method(Method.GET).url(items).build()).use { response ->
            assertEquals(Status.OK, response.status)
        }

        assertEquals(0, clockReads.get(), "PIPE-56: disabled logging backend without tracer must not read the clock")
        assertEquals(emptyList(), fake.records)
    }

    @Test
    fun `a backend with INFO and WARN off still opens spans when a tracer is configured without reading the clock`() {
        val fake = RecordingSlf4jLogger(threshold = Level.ERROR)
        val clockReads = AtomicInteger(0)
        val spansStarted = AtomicInteger(0)
        val countingClock =
            object : org.dexpace.sdk.core.config.Clock {
                override fun nanoTime(): Long {
                    clockReads.incrementAndGet()
                    return 0L
                }

                override fun now(): java.time.Instant = java.time.Instant.EPOCH

                override fun sleep(duration: java.time.Duration) {}
            }
        val tracer =
            object : org.dexpace.sdk.core.instrumentation.Tracer {
                override fun startSpan(
                    name: String,
                    attributes: Map<String, Any>,
                ): org.dexpace.sdk.core.instrumentation.Span {
                    spansStarted.incrementAndGet()
                    return org.dexpace.sdk.core.instrumentation.Span.NOOP
                }
            }
        val transport =
            FakeHttpTransport().respond { req, _ ->
                respondWith(req, CloseCountingResponseBody.ofText("ok"))
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(countingClock)
                .install(Tracing.create(tracer))
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(fake))
                        .build(),
                )
                .build()

        pipeline.send(Request.builder().method(Method.GET).url(items).build()).use { response ->
            assertEquals(Status.OK, response.status)
        }

        assertEquals(2, spansStarted.get(), "call span and attempt span must open when tracer is configured")
        assertEquals(0, clockReads.get(), "PIPE-56: clock must not be read when no log event with duration can emit")
        assertEquals(emptyList(), fake.records)
    }

    @Test
    fun `backend turned off between isActiveFor and execute skips wrapping, clock reads, and logging`() {
        val delegate = RecordingSlf4jLogger(threshold = Level.INFO)
        val checks = AtomicInteger(0)
        // Returns true once for LoggingStage.isActiveFor, then disables INFO and WARN before execute runs.
        val flippingLogger =
            object : org.slf4j.Logger by delegate {
                override fun isEnabledForLevel(level: Level): Boolean =
                    checks.incrementAndGet() == 1 && (level == Level.INFO || level == Level.WARN)
            }
        val clockReads = AtomicInteger(0)
        val countingClock =
            object : org.dexpace.sdk.core.config.Clock {
                override fun nanoTime(): Long {
                    clockReads.incrementAndGet()
                    return 0L
                }

                override fun now(): java.time.Instant = java.time.Instant.EPOCH

                override fun sleep(duration: java.time.Duration) {}
            }
        val sentBody = AtomicReference<RequestBody?>()
        val responseBody = CloseCountingResponseBody.ofText("ok")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                sentBody.set(req.body)
                respondWith(req, responseBody)
            }
        val logging =
            Logging.builder()
                .level(HttpLogLevel.BODY_AND_HEADERS)
                .enableReadAheadPreview(true)
                .logger(ClientLogger.forTesting(flippingLogger))
                .build()
        val pipeline = HttpPipeline.builder(transport).clock(countingClock).install(logging).build()
        val requestBody = oneShotBody("payload")
        val request = Request.builder().method(Method.POST).url(items).body(requestBody).build()

        pipeline.send(request).use { response ->
            assertEquals(Status.OK, response.status)
            assertSame(responseBody, response.body, "response body must not be wrapped when backend turned off")
        }

        assertSame(requestBody, sentBody.get(), "request body must not be wrapped when backend turned off")
        assertEquals(0, clockReads.get(), "clock must not be read when logger becomes disabled before execute")
        assertEquals(emptyList(), delegate.records)
        assertEquals(3, checks.get(), "expected 1 check in isActiveFor plus INFO+WARN checks in execute")
    }

    @Test
    fun `a backend that throws when asked its level still ends every span once`() {
        val failure = IllegalStateException("backend closed")
        val throwingLogger =
            object : org.slf4j.Logger by RecordingSlf4jLogger() {
                override fun isEnabledForLevel(level: Level): Boolean = throw failure
            }
        val tracer = RecordingTracer()
        val transport = FakeHttpTransport().respond { _, _ -> error("the request must not be sent") }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Tracing.create(tracer))
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(throwingLogger))
                        .build(),
                )
                .build()

        val thrown =
            assertFailsWith<IllegalStateException> {
                pipeline.send(Request.builder().method(Method.GET).url(items).build())
            }

        assertSame(failure, thrown)
        assertEquals(2, tracer.spans.size, "one call span and one attempt span")
        for (span in tracer.spans) {
            assertEquals(1, span.endCount, "${span.name} span must end once")
            assertSame(failure, span.endError, "${span.name} span must end with the failure")
        }
    }

    private fun oneShotBody(text: String): RequestBody =
        object : RequestBody() {
            override fun mediaType(): MediaType? = MediaType.parse("text/plain")

            override fun isReplayable(): Boolean = false

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(text)
            }
        }

    /** A body that counts how often its source is opened, to show whether anything read it ahead. */
    private class SourceCountingBody(
        private val text: String,
    ) : ResponseBody() {
        val sources = AtomicInteger()

        override fun mediaType(): MediaType? = MediaType.parse("text/plain")

        override fun contentLength(): Long = text.length.toLong()

        override fun source(): BufferedSource {
            sources.incrementAndGet()
            return Io.provider.source(text.toByteArray())
        }

        override fun close() {}
    }

    private class FailingSource(
        private val error: IOException,
    ) : Source {
        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long = throw error

        override fun close() {}
    }
}
