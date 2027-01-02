/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.config.Configuration
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.request.FileRequestBody
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.instrumentation.TracingScope
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.core.testing.RecordingTracer
import org.dexpace.sdk.core.testing.recordingEventSink
import org.dexpace.sdk.core.testing.threadLocalPropagator
import org.junit.jupiter.api.Timeout
import org.slf4j.event.Level
import java.io.IOException
import java.io.InterruptedIOException
import java.io.UncheckedIOException
import java.nio.file.Files
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Function
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Conformance tests for [Logging] and [HttpLogLevel] (SD-62, SD-63, SD-64, OBS-17, OBS-18,
 * OBS-20, OBS-24, OBS-30, OBS-34..39, OBS-44..46, BODY-17, BODY-24, BODY-26, BODY-34, BODY-38,
 * BODY-41, CALL-11, TRUST-5).
 */
class LoggingTest {
    private companion object {
        const val FAILSAFE_SECONDS = 20L
    }

    private enum class Driver {
        SYNC,
        ASYNC_BLOCKING,
        ASYNC_NON_BLOCKING,
    }

    private fun runBothDrivers(block: (Driver) -> Unit) {
        for (driver in Driver.entries) {
            block(driver)
        }
    }

    private fun execute(
        driver: Driver,
        pipeline: HttpPipeline,
        request: Request,
        options: RequestOptions = RequestOptions.EMPTY,
    ): Response =
        when (driver) {
            Driver.SYNC -> pipeline.send(request, options)
            Driver.ASYNC_BLOCKING, Driver.ASYNC_NON_BLOCKING -> {
                val exec = Executors.newSingleThreadExecutor()
                try {
                    pipeline.sendAsync(request, options, exec).get()
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                } finally {
                    exec.shutdownNow()
                }
            }
        }

    private fun makeTransport(
        driver: Driver,
        handler: (Request, Call) -> Response,
    ): HttpTransport =
        if (driver == Driver.ASYNC_NON_BLOCKING) {
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = handler(request, call)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletableFuture<Response> =
                    CompletableFuture.supplyAsync {
                        try {
                            handler(request, call)
                        } catch (t: Throwable) {
                            throw java.util.concurrent.CompletionException(t)
                        }
                    }
            }
        } else {
            FakeHttpTransport().respond(handler)
        }

    private fun simpleResponse(
        request: Request,
        status: Status = Status.OK,
        headers: Headers = Headers.builder().build(),
    ): Response =
        Response.builder()
            .request(request)
            .status(status)
            .protocol(Protocol.HTTP_1_1)
            .headers(headers)
            .build()

    private fun kvMap(record: RecordingSlf4jLogger.LogRecord): Map<String, Any?> =
        record.keyValues.associate { it.key to it.value }

    private fun eventsNamed(
        fake: RecordingSlf4jLogger,
        name: String,
    ): List<RecordingSlf4jLogger.LogRecord> = fake.records.filter { kvMap(it)["event"] == name }

    // ---- SD-62 / OBS-45: NONE level & per-call override ----------------------------------------

    @Test
    fun `NONE level with no tracer emits no logs and reports stage inactive`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.NONE)
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val pipeline =
                HttpPipeline.builder(makeTransport(driver) { req, _ -> simpleResponse(req) })
                    .install(logging)
                    .build()

            val req = Request.builder().get().url("https://api.example/v1/items").build()
            execute(driver, pipeline, req).close()

            assertTrue(fake.records.isEmpty(), "expected zero log events at NONE on $driver")
        }

    @Test
    fun `SD-62 deciding input - plugin at NONE still logs headers when per-call options set HEADERS`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.NONE)
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        simpleResponse(
                            req,
                            headers = Headers.builder().add(HttpHeaderName.CONTENT_TYPE, "application/json").build(),
                        )
                    },
                )
                    .install(logging)
                    .build()

            val req =
                Request.builder()
                    .get()
                    .url("https://api.example/v1/items")
                    .addHeader(HttpHeaderName.ACCEPT, "application/json")
                    .build()
            val opts = RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.HEADERS).build()
            execute(driver, pipeline, req, opts).close()

            val reqEvents = eventsNamed(fake, "http.request")
            val respEvents = eventsNamed(fake, "http.response")
            assertEquals(1, reqEvents.size, "expected http.request on $driver")
            assertEquals(1, respEvents.size, "expected http.response on $driver")
            assertEquals("application/json", kvMap(reqEvents.single())["http.request.header.accept"])
            assertEquals("application/json", kvMap(respEvents.single())["http.response.header.content-type"])
        }

    @Test
    fun `LoggingStage isActiveFor returns false at NONE without a per-call override`() {
        val logging =
            Logging.builder()
                .level(HttpLogLevel.NONE)
                .logger(ClientLogger.forTesting(RecordingSlf4jLogger()))
                .build()
        val stage = LoggingStage(logging)
        val req = Request.builder().get().url("https://api.example/v1/items").build()
        val noneCall =
            Call(
                id = 1L,
                options = RequestOptions.EMPTY,
                clock = ManualClock(),
                initialRequest = req,
            )
        assertFalse(stage.isActiveFor(noneCall, null), "NONE without override or tracer must be inactive")

        val raisedCall =
            Call(
                id = 2L,
                options = RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.HEADERS).build(),
                clock = ManualClock(),
                initialRequest = req,
            )
        assertTrue(stage.isActiveFor(raisedCall, null), "per-call HEADERS override must activate stage")

        val disabledBackendStage =
            LoggingStage(
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .logger(ClientLogger.forTesting(RecordingSlf4jLogger(threshold = Level.ERROR)))
                    .build(),
            )
        assertFalse(
            disabledBackendStage.isActiveFor(raisedCall, null),
            "backend with INFO and WARN off must leave stage inactive",
        )

        val tracedStage = TracingStage(RecordingTracer())
        assertTrue(tracedStage.isActiveFor(noneCall, null), "TracingStage must always be active")
    }

    // ---- SD-64 / OBS-46: Level precedence & narrowing ------------------------------------------

    private fun textResponse(
        request: Request,
        text: String,
    ): Response =
        Response.builder()
            .request(request)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(ResponseBody.create(Io.provider.source(text.toByteArray()), null, text.length.toLong()))
            .build()

    private fun testLogging(
        level: HttpLogLevel,
        fake: RecordingSlf4jLogger,
    ): Logging = Logging.builder().level(level).logger(ClientLogger.forTesting(fake)).build()

    @Test
    fun `SD-64 deciding inputs - chain attribute can only lower level, never raise it`() =
        runBothDrivers { driver ->
            val postReq =
                Request.builder()
                    .post(RequestBody.create("req-body".toByteArray()))
                    .url("https://api.example/v1")
                    .build()
            val getReq = Request.builder().get().url("https://api.example/v1").build()
            assertChainCannotRaiseHeadersToBody(driver, postReq)
            assertChainCannotRaiseNoneToHeaders(driver, getReq)
            assertOptionsRaiseToBodyAndChainLowersToNone(driver, postReq, getReq)
        }

    private fun assertChainCannotRaiseHeadersToBody(
        driver: Driver,
        postReq: Request,
    ) {
        val fake = RecordingSlf4jLogger()
        val pipeline =
            HttpPipeline.builder(makeTransport(driver) { r, _ -> textResponse(r, "resp-body") })
                .install(testLogging(HttpLogLevel.HEADERS, fake))
                .intercept(Position.ATTEMPT) { r, chain ->
                    chain.with(Logging.LEVEL, HttpLogLevel.BODY_AND_HEADERS).proceed(r)
                }
                .build()
        val respBody = assertNotNull(execute(driver, pipeline, postReq).body)
        assertEquals("resp-body", respBody.string())
        assertEquals(1, eventsNamed(fake, "http.request").size, "http.request on $driver")
        val respKv = kvMap(eventsNamed(fake, "http.response").single())
        assertFalse("request.body.preview" in respKv, "chain must not raise to request body on $driver")
        assertTrue(eventsNamed(fake, "http.response.body").isEmpty(), "chain must not raise body on $driver")
    }

    private fun assertChainCannotRaiseNoneToHeaders(
        driver: Driver,
        getReq: Request,
    ) {
        val fake = RecordingSlf4jLogger()
        val pipeline =
            HttpPipeline.builder(makeTransport(driver) { r, _ -> simpleResponse(r) })
                .install(testLogging(HttpLogLevel.NONE, fake))
                .intercept(Position.ATTEMPT) { r, chain ->
                    chain.with(Logging.LEVEL, HttpLogLevel.HEADERS).proceed(r)
                }
                .build()
        execute(driver, pipeline, getReq).close()
        assertTrue(fake.records.isEmpty(), "chain attribute must not raise NONE to HEADERS on $driver")
    }

    private fun assertOptionsRaiseToBodyAndChainLowersToNone(
        driver: Driver,
        postReq: Request,
        getReq: Request,
    ) {
        val opts = RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.BODY_AND_HEADERS).build()
        val fakeBody = RecordingSlf4jLogger()
        val bodyPipeline =
            HttpPipeline.builder(makeTransport(driver) { r, _ -> textResponse(r, "resp-body") })
                .install(testLogging(HttpLogLevel.HEADERS, fakeBody))
                .build()
        val respBody = assertNotNull(execute(driver, bodyPipeline, postReq, opts).body)
        assertEquals("resp-body", respBody.string())
        val respKv = kvMap(eventsNamed(fakeBody, "http.response").single())
        assertEquals("req-body", respKv["request.body.preview"], "options must log request body on $driver")
        val bodyKv = kvMap(eventsNamed(fakeBody, "http.response.body").single())
        assertEquals("resp-body", bodyKv["response.body.preview"], "options must log response body on $driver")

        val fakeNone = RecordingSlf4jLogger()
        val nonePipeline =
            HttpPipeline.builder(makeTransport(driver) { r, _ -> simpleResponse(r) })
                .install(testLogging(HttpLogLevel.HEADERS, fakeNone))
                .intercept(Position.ATTEMPT) { r, chain ->
                    chain.with(Logging.LEVEL, HttpLogLevel.NONE).proceed(r)
                }
                .build()
        execute(driver, nonePipeline, getReq, opts).close()
        assertTrue(fakeNone.records.isEmpty(), "chain NONE must silence options BODY_AND_HEADERS on $driver")
    }

    @Test
    fun `a chain level that only lowers the options level still reaches Logging under Tracing`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { r, _ ->
                        simpleResponse(r).newBuilder().body(CloseCountingResponseBody.ofText("resp-body")).build()
                    },
                )
                    .install(testLogging(HttpLogLevel.BODY_AND_HEADERS, fake))
                    .install(Tracing.create(RecordingTracer()))
                    .intercept(Position.ATTEMPT) { r, chain ->
                        chain.with(Logging.LEVEL, HttpLogLevel.HEADERS).proceed(r)
                    }
                    .build()
            val req = Request.builder().get().url("https://api.example/v1/items").build()

            assertEquals("resp-body", assertNotNull(execute(driver, pipeline, req).body).string())

            assertEquals(1, eventsNamed(fake, "http.response").size, "headers must still be logged on $driver")
            assertTrue(eventsNamed(fake, "http.response.body").isEmpty(), "chain HEADERS must drop the body on $driver")
        }

    @Test
    fun `side call caps effective level at HEADERS even when plugin or options ask for BODY_AND_HEADERS`() {
        val req = Request.builder().get().url("https://api.example/v1/token").build()
        val sideCallPlugin =
            Call(
                id = 10L,
                options = RequestOptions.EMPTY,
                clock = ManualClock(),
                isSideCall = true,
                initialRequest = req,
            )
        assertEquals(
            HttpLogLevel.HEADERS,
            resolveEffectiveLevel(HttpLogLevel.BODY_AND_HEADERS, sideCallPlugin, null),
        )

        val sideCallOptions =
            Call(
                id = 11L,
                options = RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.BODY_AND_HEADERS).build(),
                clock = ManualClock(),
                isSideCall = true,
                initialRequest = req,
            )
        assertEquals(
            HttpLogLevel.HEADERS,
            resolveEffectiveLevel(HttpLogLevel.NONE, sideCallOptions, null),
        )
    }

    // ---- OBS-17, OBS-18, TRUST-5, SD-41, SD-64: Redaction --------------------------------------

    @Test
    fun `allow-listed secret header is still redacted and never logged verbatim`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val apiKeyHeader = HttpHeaderName.of("X-Api-Key")
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .allowedHeaderNames(
                        setOf(
                            HttpHeaderName.AUTHORIZATION,
                            HttpHeaderName.COOKIE,
                            HttpHeaderName.CONTENT_TYPE,
                            apiKeyHeader,
                        ),
                    )
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        simpleResponse(
                            req,
                            headers =
                                Headers.builder()
                                    .add(HttpHeaderName.CONTENT_TYPE, "application/json")
                                    .add(apiKeyHeader, "RESP_SECRET_KEY")
                                    .add(HttpHeaderName.SET_COOKIE, "sid=SESSION_SECRET")
                                    .build(),
                        )
                    },
                )
                    .addSecretHeader(apiKeyHeader)
                    .install(logging)
                    .build()
            val req =
                Request.builder()
                    .get()
                    .url("https://api.example/v1/items")
                    .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET_TOKEN")
                    .addHeader(HttpHeaderName.COOKIE, "auth=COOKIE_SECRET")
                    .addHeader(apiKeyHeader, "REQ_SECRET_KEY")
                    .addHeader(HttpHeaderName.CONTENT_TYPE, "text/plain")
                    .build()
            execute(driver, pipeline, req).close()
            assertSecretHeadersRedacted(fake, driver)
        }

    private fun assertSecretHeadersRedacted(
        fake: RecordingSlf4jLogger,
        driver: Driver,
    ) {
        val reqKv = kvMap(eventsNamed(fake, "http.request").single())
        val respKv = kvMap(eventsNamed(fake, "http.response").single())
        assertEquals("REDACTED", reqKv["http.request.header.authorization"], "Authorization on $driver")
        assertEquals("REDACTED", reqKv["http.request.header.cookie"], "Cookie on $driver")
        assertEquals("REDACTED", reqKv["http.request.header.x-api-key"], "secret X-Api-Key on $driver")
        assertEquals("text/plain", reqKv["http.request.header.content-type"], "Content-Type on $driver")
        assertEquals("REDACTED", respKv["http.response.header.x-api-key"], "response X-Api-Key on $driver")
        assertEquals("REDACTED", respKv["http.response.header.set-cookie"], "response Set-Cookie on $driver")
        assertEquals("application/json", respKv["http.response.header.content-type"])
        val allRendered = fake.records.joinToString("\n") { it.keyValues.toString() }
        val secrets =
            listOf("TOP_SECRET_TOKEN", "COOKIE_SECRET", "REQ_SECRET_KEY", "RESP_SECRET_KEY", "SESSION_SECRET")
        for (secret in secrets) {
            assertFalse(allRendered.contains(secret), "secret '$secret' leaked in logs on $driver")
        }
    }

    @Test
    fun `logRedactedHeaderNames false omits non-allowed and secret headers`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .logRedactedHeaderNames(false)
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        simpleResponse(
                            req,
                            headers =
                                Headers.builder()
                                    .add(HttpHeaderName.CONTENT_TYPE, "application/json")
                                    .add(HttpHeaderName.SET_COOKIE, "sid=SECRET")
                                    .build(),
                        )
                    },
                )
                    .install(logging)
                    .build()

            val req =
                Request.builder()
                    .get()
                    .url("https://api.example/v1/items")
                    .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer SECRET")
                    .addHeader(HttpHeaderName.ACCEPT, "application/json")
                    .build()
            execute(driver, pipeline, req).close()

            val reqKv = kvMap(eventsNamed(fake, "http.request").single())
            val respKv = kvMap(eventsNamed(fake, "http.response").single())
            assertFalse("http.request.header.authorization" in reqKv)
            assertEquals("application/json", reqKv["http.request.header.accept"])
            assertFalse("http.response.header.set-cookie" in respKv)
            assertEquals("application/json", respKv["http.response.header.content-type"])
        }

    @Test
    fun `allow-listed secret query parameter is redacted across case and percent-encoded variants`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .allowedQueryParameterNames(setOf("api_key", "safe"))
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val capturedEvents = CopyOnWriteArrayList<AttemptFinished>()
            val locUrl = "https://api.example/next?api_key=LOC1&API_KEY=LOC2&api%5Fkey=LOC3&safe=keep&code=OAUTH"
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        simpleResponse(req, headers = Headers.builder().add(HttpHeaderName.LOCATION, locUrl).build())
                    },
                )
                    .addSecretQueryParameter("api_key")
                    .install(logging)
                    .addEventSink(recordingEventSink(CoreEvents.ATTEMPT_FINISHED, capturedEvents))
                    .build()
            val req =
                Request.builder()
                    .get()
                    .url("https://api.example/v1/items?api_key=SEC1&API_KEY=SEC2&api%5Fkey=SEC3&safe=ok&other=HID")
                    .build()
            execute(driver, pipeline, req).close()

            val expectedUrl = "https://api.example/v1/items?api_key=***&API_KEY=***&api%5Fkey=***&safe=ok&other=***"
            val expectedLocation = "https://api.example/next?api_key=***&API_KEY=***&api%5Fkey=***&safe=keep&code=***"
            val reqKv = kvMap(eventsNamed(fake, "http.request").single())
            val respKv = kvMap(eventsNamed(fake, "http.response").single())
            assertEquals(expectedUrl, reqKv["url.full"], "http.request url.full on $driver")
            assertEquals(expectedUrl, respKv["url.full"], "http.response url.full on $driver")
            assertEquals(expectedLocation, respKv["http.response.header.location"], "Location header on $driver")
            assertEquals(expectedLocation, capturedEvents.single().headers.get(HttpHeaderName.LOCATION))
        }

    @Test
    fun `URL userinfo with one and two at-signs and Location header are redacted on both events`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .allowedHeaderNames(setOf(HttpHeaderName.LOCATION, HttpHeaderName.CONTENT_LOCATION))
                    .allowedQueryParameterNames(setOf("page"))
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        simpleResponse(
                            req,
                            headers =
                                Headers.builder()
                                    .add(HttpHeaderName.LOCATION, "https://target.example/cb?page=2&code=SECRET_CODE")
                                    .add(HttpHeaderName.CONTENT_LOCATION, "/items?token=CL_SECRET")
                                    .build(),
                        )
                    },
                )
                    .install(logging)
                    .build()
            assertRedactedUserinfoEvents(
                driver,
                pipeline,
                fake,
                "https://alice:PASS1@api.example/v1/items?page=1&secret=S1",
                "https://***:***@api.example/v1/items?page=1&secret=***",
            )
            val respKv = kvMap(eventsNamed(fake, "http.response").single())
            assertEquals("https://target.example/cb?page=2&code=***", respKv["http.response.header.location"])
            assertEquals("/items?***", respKv["http.response.header.content-location"])
            assertRedactedUserinfoEvents(
                driver,
                pipeline,
                fake,
                "https://bob@corp.example:PASS2@api.example/v1/items?page=3&secret=S2",
                "https://***:***@api.example/v1/items?page=3&secret=***",
            )
        }

    private fun assertRedactedUserinfoEvents(
        driver: Driver,
        pipeline: HttpPipeline,
        fake: RecordingSlf4jLogger,
        rawUrl: String,
        expectedUrl: String,
    ) {
        fake.records.clear()
        val req = Request.builder().get().url(rawUrl).build()
        execute(driver, pipeline, req).close()
        assertEquals(expectedUrl, kvMap(eventsNamed(fake, "http.request").single())["url.full"])
        assertEquals(expectedUrl, kvMap(eventsNamed(fake, "http.response").single())["url.full"])
    }

    @Test
    fun `each record's message names the method, redacted URL, status and duration and nothing else`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val clock = ManualClock()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        clock.advance(Duration.ofMillis(12))
                        if (req.url.path == "/down") throw IOException("connection reset")
                        textResponse(req, "secret-body")
                    },
                )
                    .remove(Retry.ID)
                    .clock(clock)
                    .install(testLogging(HttpLogLevel.BODY_AND_HEADERS, fake))
                    .build()

            val items = Request.builder().get().url("https://api.example/items?api-version=1&token=planted").build()
            execute(driver, pipeline, items).use { assertNotNull(it.body).string() }
            val down = Request.builder().get().url("https://api.example/down?token=planted").build()
            org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { execute(driver, pipeline, down) }

            assertEquals(
                listOf<String?>(
                    "HTTP request GET https://api.example/items?api-version=1&token=***",
                    "HTTP response 200 GET https://api.example/items?api-version=1&token=*** (12 ms)",
                    "HTTP response body GET https://api.example/items?api-version=1&token=*** (11 bytes)",
                    "HTTP request GET https://api.example/down?token=***",
                    "HTTP request failed GET https://api.example/down?token=*** (12 ms)",
                ),
                fake.records.map { it.message },
                "messages on $driver",
            )
        }

    // ---- SD-62 / OBS-34 / #262 / #312: Spans & Tracing -----------------------------------------

    @Test
    fun `NONE level with tracer emits no log events while starting and ending call and attempt spans`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val tracer = RecordingTracer()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.NONE)
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val pipeline =
                HttpPipeline.builder(makeTransport(driver) { req, _ -> simpleResponse(req, Status.OK) })
                    .install(Tracing.create(tracer))
                    .install(logging)
                    .build()

            val req =
                Request.builder()
                    .get()
                    .url("https://api.example:8443/v1/items?api-version=2&token=SECRET")
                    .build()
            val opts = RequestOptions.builder().operationName("listItems").build()
            execute(driver, pipeline, req, opts).close()

            assertTrue(fake.records.isEmpty(), "NONE level must emit no log lines even with tracer on $driver")
            assertEquals(2, tracer.spans.size, "expected call span + attempt span on $driver")

            val callSpan = tracer.spans[0]
            val attemptSpan = tracer.spans[1]

            assertEquals("listItems", callSpan.name)
            assertTrue(
                callSpan.initialAttributes.isEmpty(),
                "call span must omit http.request.method for INTERNAL kind",
            )
            assertTrue(callSpan.isEnded)
            assertNull(callSpan.errorType)
            assertNull(callSpan.endError)

            assertSame(callSpan, attemptSpan.parentAtStart, "attempt span must be child of call span on $driver")
            assertEquals("GET", attemptSpan.name)
            assertEquals("GET", attemptSpan.initialAttributes["http.request.method"])
            assertEquals(
                "https://api.example:8443/v1/items?api-version=2&token=***",
                attemptSpan.initialAttributes["url.full"],
            )
            assertEquals("api.example", attemptSpan.initialAttributes["server.address"])
            assertEquals(8443, attemptSpan.initialAttributes["server.port"])
            assertEquals(1, attemptSpan.initialAttributes["attempt"])
            assertEquals(0, attemptSpan.initialAttributes["hop"])
            assertEquals(200, attemptSpan.attributes["http.response.status_code"])
            assertTrue(attemptSpan.isEnded)
            assertNull(attemptSpan.errorType)
            assertNull(attemptSpan.endError)
        }

    @Test
    fun `unnamed call uses HTTP method as call span name and marks 404 and 503 as errors`() =
        runBothDrivers { driver ->
            for (errorStatus in listOf(Status.NOT_FOUND, Status.SERVICE_UNAVAILABLE)) {
                val tracer = RecordingTracer()
                val pipeline =
                    HttpPipeline.builder(makeTransport(driver) { req, _ -> simpleResponse(req, errorStatus) })
                        .install(Tracing.create(tracer))
                        .build()

                val req =
                    Request.builder()
                        .method(org.dexpace.sdk.core.http.request.Method.POST)
                        .url("https://api.example/v1/orders")
                        .build()
                execute(driver, pipeline, req).close()

                val callSpan = tracer.spans[0]
                val attemptSpan = tracer.spans[1]
                assertEquals("HTTP POST", callSpan.name)
                assertEquals(errorStatus.code.toString(), callSpan.errorType)
                assertTrue(callSpan.isEnded)

                assertEquals("POST", attemptSpan.name)
                assertEquals(443, attemptSpan.initialAttributes["server.port"])
                assertEquals(errorStatus.code, attemptSpan.attributes["http.response.status_code"])
                assertEquals(errorStatus.code.toString(), attemptSpan.errorType)
                assertTrue(attemptSpan.isEnded)
            }
        }

    @Test
    fun `downstream IOException logs WARN http_response and ends both spans with error`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val clock = ManualClock()
            val tracer = RecordingTracer()
            val boom = IOException("connection reset")
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { _, _ ->
                        clock.advance(Duration.ofMillis(25))
                        throw boom
                    },
                )
                    .remove(Retry.ID)
                    .clock(clock)
                    .install(Tracing.create(tracer))
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.HEADERS)
                            .logger(ClientLogger.forTesting(fake))
                            .build(),
                    )
                    .build()

            val req = Request.builder().get().url("https://api.example/v1/items?secret=TOP").build()
            val thrown = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { execute(driver, pipeline, req) }
            val expectedType = thrown.javaClass.name
            assertEquals("org.dexpace.sdk.core.client.NetworkException", expectedType)

            val respRecord = eventsNamed(fake, "http.response").single()
            assertEquals(Level.WARN, respRecord.level)
            val kv = kvMap(respRecord)
            assertEquals("GET", kv["http.request.method"])
            assertEquals("https://api.example/v1/items?secret=***", kv["url.full"])
            assertEquals(expectedType, kv["error.type"])
            assertEquals(25.0, kv["http.response.duration_ms"])
            assertSame(thrown, respRecord.cause)

            val callSpan = tracer.spans[0]
            val attemptSpan = tracer.spans[1]
            assertTrue(callSpan.isEnded)
            assertEquals(expectedType, callSpan.errorType)
            assertSame(thrown, callSpan.endError)
            assertTrue(attemptSpan.isEnded)
            assertEquals(expectedType, attemptSpan.errorType)
            assertSame(thrown, attemptSpan.endError)
            assertNull(attemptSpan.attributes["http.response.status_code"], "no response, so no status")
        }

    @Test
    fun `a status of 400 marks both spans as errors and 399 neither`() =
        runBothDrivers { driver ->
            for ((code, errorType) in listOf(399 to null, 400 to "400")) {
                val tracer = RecordingTracer()
                val pipeline =
                    HttpPipeline.builder(makeTransport(driver) { r, _ -> simpleResponse(r, Status.fromCode(code)) })
                        .install(Tracing.create(tracer))
                        .build()

                execute(driver, pipeline, Request.builder().get().url("https://api.example/v1").build()).close()

                assertEquals(listOf(errorType, errorType), tracer.spans.map { it.errorType }, "$code on $driver")
            }
        }

    @Test
    fun `unchecked exception still ends both spans on abnormal exit`() =
        runBothDrivers { driver ->
            val tracer = RecordingTracer()
            val boom = IllegalStateException("unexpected bug")
            val pipeline =
                HttpPipeline.builder(makeTransport(driver) { _, _ -> throw boom })
                    .install(Tracing.create(tracer))
                    .build()

            val req = Request.builder().get().url("https://api.example/v1/items").build()
            val thrown = assertFailsWith<IllegalStateException> { execute(driver, pipeline, req) }
            assertSame(boom, thrown)

            assertEquals(2, tracer.spans.size)
            assertTrue(tracer.spans[0].isEnded)
            assertTrue(tracer.spans[1].isEnded)
            assertEquals(IllegalStateException::class.java.name, tracer.spans[1].errorType)
            assertSame(boom, tracer.spans[1].endError)
        }

    // ---- OBS-20 / OBS-30: Failure containment & throwing tracer --------------------------------

    @Test
    fun `throwing tracer propagates and is not swallowed`() =
        runBothDrivers { driver ->
            val boom = IllegalStateException("broken tracer")
            val throwingTracer =
                object : Tracer {
                    override fun startSpan(
                        name: String,
                        attributes: Map<String, Any>,
                    ): Span = throw boom
                }
            val pipeline =
                HttpPipeline.builder(makeTransport(driver) { req, _ -> simpleResponse(req) })
                    .install(Tracing.create(throwingTracer))
                    .install(Logging.builder().level(HttpLogLevel.HEADERS).build())
                    .build()

            val req = Request.builder().get().url("https://api.example/v1/items").build()
            val thrown = assertFailsWith<IllegalStateException> { execute(driver, pipeline, req) }
            assertSame(boom, thrown)
        }

    @Test
    fun `an attempt span throwing after the response arrives closes that response before propagating`() =
        runBothDrivers { driver ->
            // OBS-30: a throwing span callback propagates. The response it cut off reaches no
            // caller, so the stage closes it rather than leak it. When `end()` itself throws,
            // `TracingStage` must not follow it with `setError` or a second `end(throwable)`.
            for (failingCallback in listOf("setAttribute", "end")) {
                val boom = IllegalStateException("span $failingCallback failed")
                val body = CloseCountingResponseBody.ofText("unread")
                val transport =
                    makeTransport(driver) { req, _ ->
                        Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()
                    }
                val attemptCallbacks = CopyOnWriteArrayList<String>()
                val tracing = Tracing.create(throwingSpanTracer(failingCallback, boom, attemptCallbacks))
                val pipeline = HttpPipeline.builder(transport).install(tracing).build()

                val req = Request.builder().get().url("https://api.example/v1/items").build()
                val thrown = assertFailsWith<IllegalStateException> { execute(driver, pipeline, req) }
                assertSame(boom, thrown, "[$driver] span.$failingCallback")
                assertEquals(1, body.closeCount, "[$driver] response cut off by span.$failingCallback closed once")
                if (failingCallback == "end") {
                    assertEquals(
                        listOf("setAttribute:http.response.status_code=200", "end()"),
                        attemptCallbacks,
                        "[$driver] spanEnded guard must prevent setError or second end after end() throws",
                    )
                }
            }
        }

    @Test
    fun `Tracing builder throws IllegalStateException when built without a tracer`() {
        val ex = assertFailsWith<IllegalStateException> { Tracing.builder().build() }
        assertEquals("Tracing requires a tracer", ex.message)
    }

    @Test
    fun `http response status code is written once on success when Tracing and Logging are active`() =
        runBothDrivers { driver ->
            val writes = CopyOnWriteArrayList<Any>()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.OK)
                            .protocol(Protocol.HTTP_1_1)
                            .body(CloseCountingResponseBody.ofText("hello"))
                            .build()
                    },
                )
                    .install(Tracing.create(statusCodeCountingTracer(writes)))
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .enableReadAheadPreview(true)
                            .logger(ClientLogger.forTesting(RecordingSlf4jLogger()))
                            .build(),
                    )
                    .build()

            execute(driver, pipeline, Request.builder().get().url("https://api.example/once").build()).use {
                assertEquals(Status.OK, it.status)
            }
            assertEquals(listOf<Any>(200), writes, "[$driver] status_code must be set exactly once on success")
        }

    @Test
    fun `http response status code is written once on preview failure when Tracing and Logging are active`() =
        runBothDrivers { driver ->
            val writes = CopyOnWriteArrayList<Any>()
            val boom = IOException("peek failed after headers")
            val failingBody =
                object : ResponseBody() {
                    private val src = Io.provider.bufferedSource(failingAfterChunkSource("ab", boom))

                    override fun mediaType(): MediaType = MediaType.parse("text/plain")

                    override fun contentLength(): Long = 6L

                    override fun source(): BufferedSource = src

                    override fun close() = src.close()
                }
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.SERVICE_UNAVAILABLE)
                            .protocol(Protocol.HTTP_1_1)
                            .body(failingBody)
                            .build()
                    },
                )
                    .remove(Retry.ID)
                    .install(Tracing.create(statusCodeCountingTracer(writes)))
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .bodyPreviewMaxBytes(8)
                            .enableReadAheadPreview(true)
                            .logger(ClientLogger.forTesting(RecordingSlf4jLogger()))
                            .build(),
                    )
                    .build()

            val req = Request.builder().get().url("https://api.example/once-fail").build()
            assertSame(
                boom,
                org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { execute(driver, pipeline, req) },
            )
            assertEquals(listOf<Any>(503), writes, "[$driver] status_code must be set exactly once on preview failure")
        }

    private fun statusCodeCountingTracer(recordedStatusWrites: MutableList<Any>): Tracer =
        object : Tracer {
            override fun startSpan(
                name: String,
                attributes: Map<String, Any>,
            ): Span =
                object : Span {
                    override val isRecording: Boolean = true
                    override val traceId: String = "00000000000000000000000000000000"
                    override val spanId: String = "0000000000000000"

                    override fun setAttribute(
                        key: String,
                        value: Any,
                    ): Span {
                        if (key == "http.response.status_code") {
                            recordedStatusWrites.add(value)
                        }
                        return this
                    }

                    override fun setError(errorType: String): Span = this

                    override fun makeCurrent(): TracingScope = TracingScope {}

                    override fun end() {}

                    override fun end(throwable: Throwable) {}
                }
        }

    /** A [Tracer] whose attempt spans throw [failure] from the response-status `setAttribute` or no-arg `end`. */
    private fun throwingSpanTracer(
        failingCallback: String,
        failure: RuntimeException,
        attemptCallbacks: MutableList<String>,
    ): Tracer =
        object : Tracer {
            override fun startSpan(
                name: String,
                attributes: Map<String, Any>,
            ): Span {
                val isAttempt = attributes.containsKey("http.request.method")
                return object : Span {
                    override val isRecording: Boolean = true
                    override val traceId: String = "00000000000000000000000000000000"
                    override val spanId: String = "0000000000000000"

                    override fun setAttribute(
                        key: String,
                        value: Any,
                    ): Span {
                        if (isAttempt) {
                            attemptCallbacks.add("setAttribute:$key=$value")
                        }
                        if (failingCallback == "setAttribute" && key == "http.response.status_code") {
                            throw failure
                        }
                        return this
                    }

                    override fun setError(errorType: String): Span {
                        if (isAttempt) {
                            attemptCallbacks.add("setError:$errorType")
                        }
                        return this
                    }

                    override fun makeCurrent(): TracingScope = TracingScope {}

                    override fun end() {
                        if (isAttempt) {
                            attemptCallbacks.add("end()")
                        }
                        if (failingCallback == "end") {
                            throw failure
                        }
                    }

                    override fun end(throwable: Throwable) {
                        if (isAttempt) {
                            attemptCallbacks.add("end(${throwable.javaClass.simpleName})")
                        }
                    }
                }
            }
        }

    @Test
    fun `failing logger does not break the request and emits best-effort diagnostic`() =
        runBothDrivers { driver ->
            val inner = RecordingSlf4jLogger()
            val throwingOnInfo =
                object : org.slf4j.Logger by inner {
                    override fun atLevel(level: Level): org.slf4j.spi.LoggingEventBuilder {
                        if (level == Level.INFO) {
                            throw RuntimeException("logger info exploded")
                        }
                        return inner.atLevel(level)
                    }
                }
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .logger(ClientLogger.forTesting(throwingOnInfo))
                    .build()
            val pipeline =
                HttpPipeline.builder(makeTransport(driver) { req, _ -> simpleResponse(req) })
                    .install(logging)
                    .build()

            val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/v1").build())
            resp.use { assertEquals(Status.OK, it.status) }

            val reqErrors = eventsNamed(inner, "http.instrumentation.emit_request_failed")
            val respErrors = eventsNamed(inner, "http.instrumentation.emit_response_failed")
            assertEquals(1, reqErrors.size, "expected diagnostic for request event failure on $driver")
            assertEquals(1, respErrors.size, "expected diagnostic for response event failure on $driver")
            assertEquals("request_event", kvMap(reqErrors.single())["error.phase"])
            assertEquals("response_event", kvMap(respErrors.single())["error.phase"])
        }

    // ---- Builder, SD-75, describe(), HttpLogLevel.fromConfiguration ----------------------------

    @Test
    fun `DEFAULT_ALLOWED_HEADERS is the unmodifiable default a caller can add a name to`() {
        val requestId = HttpHeaderName.of("X-Vendor-Request-Id")

        assertEquals(Logging.DEFAULT_ALLOWED_HEADERS, Logging.builder().build().allowedHeaderNames)
        assertFailsWith<UnsupportedOperationException> {
            (Logging.DEFAULT_ALLOWED_HEADERS as MutableSet<HttpHeaderName>).add(requestId)
        }
        val extended = Logging.builder().allowedHeaderNames(Logging.DEFAULT_ALLOWED_HEADERS + requestId).build()
        assertEquals(Logging.DEFAULT_ALLOWED_HEADERS + requestId, extended.allowedHeaderNames)
    }

    @Test
    fun `Logging builder defensively copies sets, validates preview cap, and supports newBuilder`() {
        val headers = mutableSetOf(HttpHeaderName.CONTENT_TYPE)
        val queryParams = mutableSetOf("page")
        val original =
            Logging.builder()
                .level(HttpLogLevel.HEADERS)
                .allowedHeaderNames(headers)
                .allowedQueryParameterNames(queryParams)
                .logRedactedHeaderNames(false)
                .bodyPreviewMaxBytes(1024)
                .enableReadAheadPreview(true)
                .build()

        headers.add(HttpHeaderName.ACCEPT)
        queryParams.add("extra")

        assertEquals(setOf(HttpHeaderName.CONTENT_TYPE), original.allowedHeaderNames)
        assertEquals(setOf("page"), original.allowedQueryParameterNames)
        assertFailsWith<UnsupportedOperationException> {
            (original.allowedHeaderNames as MutableSet<HttpHeaderName>).add(HttpHeaderName.HOST)
        }
        assertFailsWith<UnsupportedOperationException> {
            (original.allowedQueryParameterNames as MutableSet<String>).add("mutated")
        }

        val derived = original.newBuilder().level(HttpLogLevel.BODY_AND_HEADERS).build()
        assertEquals(HttpLogLevel.HEADERS, original.level)
        assertEquals(HttpLogLevel.BODY_AND_HEADERS, derived.level)
        assertEquals(1024, derived.bodyPreviewMaxBytes)
        assertTrue(derived.enableReadAheadPreview)
        assertFalse(derived.logRedactedHeaderNames)

        val negativePreview = Logging.builder().bodyPreviewMaxBytes(-1)
        assertFailsWith<IllegalArgumentException> { negativePreview.build() }

        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .install(original)
                .build()
        assertTrue(pipeline.describe().contains("Logging: level=HEADERS"))
    }

    @Test
    fun `newBuilder round trip keeps every field the original set`() {
        // Every setter takes a non-default value, so a field the copy drops falls back to its
        // default and differs (PIPE-49): a dropped tracer silently ends call spans, and a dropped
        // logger silently moves the logs to the default backend.
        val tracer = RecordingTracer()
        val logger = ClientLogger.forTesting(RecordingSlf4jLogger())
        val original =
            Logging.builder()
                .level(HttpLogLevel.HEADERS)
                .allowedHeaderNames(setOf(HttpHeaderName.CONTENT_TYPE))
                .allowedQueryParameterNames(setOf("page"))
                .logRedactedHeaderNames(false)
                .bodyPreviewMaxBytes(1024)
                .enableReadAheadPreview(true)
                .logger(logger)
                .build()

        val derived = original.newBuilder().build()
        val derivedTracing = Tracing.create(tracer).newBuilder().build()

        assertEquals(HttpLogLevel.HEADERS, derived.level)
        assertEquals(setOf(HttpHeaderName.CONTENT_TYPE), derived.allowedHeaderNames)
        assertEquals(setOf("page"), derived.allowedQueryParameterNames)
        assertFalse(derived.logRedactedHeaderNames)
        assertSame(tracer, derivedTracing.tracer)
        assertEquals(1024, derived.bodyPreviewMaxBytes)
        assertTrue(derived.enableReadAheadPreview)
        assertSame(logger, derived.effectiveLogger())
    }

    @Test
    fun `HttpLogLevel fromConfiguration resolves layered values case-insensitively with fallback`() {
        fun config(
            env: Map<String, String> = emptyMap(),
            props: Map<String, String> = emptyMap(),
            overrides: Map<String, String> = emptyMap(),
        ): Configuration {
            val builder =
                Configuration.builder()
                    .environmentSource(Function { env[it] })
                    .propertySource(Function { props[it] })
            for ((k, v) in overrides) {
                builder.put(k, v)
            }
            return builder.build()
        }

        assertEquals(
            HttpLogLevel.HEADERS,
            HttpLogLevel.fromConfiguration("MY_LOG_LEVEL", config(env = mapOf("MY_LOG_LEVEL" to "  headers  "))),
        )
        assertEquals(
            HttpLogLevel.BODY_AND_HEADERS,
            HttpLogLevel.fromConfiguration(
                "MY_LOG_LEVEL",
                config(props = mapOf("my.log.level" to "BODY_AND_HEADERS")),
            ),
        )
        assertEquals(
            HttpLogLevel.NONE,
            HttpLogLevel.fromConfiguration(
                "MY_LOG_LEVEL",
                config(env = mapOf("MY_LOG_LEVEL" to "HEADERS"), overrides = mapOf("MY_LOG_LEVEL" to "NONE")),
            ),
        )
        assertEquals(
            HttpLogLevel.HEADERS,
            HttpLogLevel.fromConfiguration("MISSING", config(), default = HttpLogLevel.HEADERS),
        )
        assertEquals(
            HttpLogLevel.NONE,
            HttpLogLevel.fromConfiguration("MY_LOG_LEVEL", config(env = mapOf("MY_LOG_LEVEL" to "   "))),
        )
        assertEquals(
            HttpLogLevel.NONE,
            HttpLogLevel.fromConfiguration("MY_LOG_LEVEL", config(env = mapOf("MY_LOG_LEVEL" to "bogus"))),
        )
        for (level in HttpLogLevel.entries) {
            assertEquals(
                level,
                HttpLogLevel.fromConfiguration("K", config(env = mapOf("K" to level.name))),
            )
        }
    }

    // ---- SD-63 / BODY-17, 24, 26, 34, 38, 41 / OBS-36, 37, 38, 39: Body logging ----------------

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    fun `SSE response with server withholding event 2 delivers event 1 first under readAhead off and on`() =
        runBothDrivers { driver ->
            for (readAhead in listOf(false, true)) {
                verifySseDeliversEventOneFirst(driver, readAhead)
            }
        }

    private fun verifySseDeliversEventOneFirst(
        driver: Driver,
        readAhead: Boolean,
    ) {
        val fake = RecordingSlf4jLogger()
        val releaseEvent2 = CountDownLatch(1)
        val sseSource = withheldEventTwoSource(releaseEvent2)
        val sseMedia = MediaType.parse("text/event-stream; charset=utf-8")
        val pipeline =
            HttpPipeline.builder(
                makeTransport(driver) { req, _ ->
                    Response.builder()
                        .request(req)
                        .status(Status.OK)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader("Content-Type", "text/event-stream; charset=utf-8")
                        .body(ResponseBody.create(Io.provider.bufferedSource(sseSource), sseMedia, 30L))
                        .build()
                },
            )
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.BODY_AND_HEADERS)
                        .enableReadAheadPreview(readAhead)
                        .logger(ClientLogger.forTesting(fake))
                        .build(),
                )
                .build()

        val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/events").build())
        try {
            assertTrue(
                eventsNamed(fake, "http.response.body").isEmpty(),
                "SSE body must not be logged before read (readAhead=$readAhead, driver=$driver)",
            )
            val src = assertNotNull(resp.body).source()
            assertEquals("data: event-1\n\n", src.readUtf8(15L))
        } finally {
            resp.close()
            releaseEvent2.countDown()
        }
        val bodyEv = kvMap(eventsNamed(fake, "http.response.body").single())
        assertEquals("data: event-1\n\n", bodyEv["response.body.preview"])
        assertEquals(15L, bodyEv["response.body.size"])
        assertEquals(false, bodyEv["response.body.truncated"])
    }

    private fun withheldEventTwoSource(releaseEvent2: CountDownLatch): Source =
        object : Source {
            private var step = 0

            override fun read(
                sink: Buffer,
                byteCount: Long,
            ): Long =
                when (step) {
                    0 -> {
                        step = 1
                        val ev1 = "data: event-1\n\n".toByteArray()
                        sink.write(ev1)
                        ev1.size.toLong()
                    }
                    1 -> {
                        step = 2
                        releaseEvent2.await(5, TimeUnit.SECONDS)
                        val ev2 = "data: event-2\n\n".toByteArray()
                        sink.write(ev2)
                        ev2.size.toLong()
                    }
                    else -> -1L
                }

            override fun close() {
                releaseEvent2.countDown()
            }
        }

    @Test
    fun `enableReadAheadPreview on previews short known-length body via peek before returning`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.OK)
                            .protocol(Protocol.HTTP_1_1)
                            .body(ResponseBody.create(Io.provider.source("12345678".toByteArray()), null, 8L))
                            .build()
                    },
                )
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .bodyPreviewMaxBytes(8)
                            .enableReadAheadPreview(true)
                            .logger(ClientLogger.forTesting(fake))
                            .build(),
                    )
                    .build()

            val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/short").build())
            val bodyEv = kvMap(eventsNamed(fake, "http.response.body").single())
            assertEquals("12345678", bodyEv["response.body.preview"])
            assertEquals(8L, bodyEv["response.body.size"])
            assertEquals(false, bodyEv["response.body.truncated"])
            assertEquals("12345678", assertNotNull(resp.body).string())
            assertEquals(1, eventsNamed(fake, "http.response.body").size)
        }

    @Test
    fun `failing enableReadAheadPreview peek closes original response body exactly once and logs failure`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val tracer = RecordingTracer()
            val closeCalls = AtomicInteger(0)
            val boom = IOException("peek read failed")
            val failingBody =
                object : ResponseBody() {
                    private val src = Io.provider.bufferedSource(failingAfterChunkSource("ab", boom))

                    override fun mediaType(): MediaType = MediaType.parse("text/plain")

                    override fun contentLength(): Long = 4L

                    override fun source(): BufferedSource = src

                    override fun close() {
                        closeCalls.incrementAndGet()
                        src.close()
                    }
                }
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.OK)
                            .protocol(Protocol.HTTP_1_1)
                            .body(failingBody)
                            .build()
                    },
                )
                    .remove(Retry.ID)
                    .install(Tracing.create(tracer))
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .bodyPreviewMaxBytes(8)
                            .enableReadAheadPreview(true)
                            .logger(ClientLogger.forTesting(fake))
                            .build(),
                    )
                    .build()

            val thrown =
                org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> {
                    execute(driver, pipeline, Request.builder().get().url("https://api.example/peek-fail").build())
                }
            assertSame(boom, thrown)
            assertEquals(1, closeCalls.get(), "original response body must be closed exactly once on peek throw")
            val failureRecord = eventsNamed(fake, "http.response").single()
            assertEquals(Level.WARN, failureRecord.level)
            assertEquals(IOException::class.java.name, kvMap(failureRecord)["error.type"])
            assertTrue(tracer.spans[1].isEnded, "attempt span must end on peek failure")
        }

    @Test
    fun `enableReadAheadPreview on skips unknown-length and over-cap bodies before returning`() =
        runBothDrivers { driver ->
            val cap = 8
            for (declaredLength in listOf(-1L, (cap + 1).toLong())) {
                val fake = RecordingSlf4jLogger()
                val readsBeforeReturn = AtomicInteger(0)
                val payload = "0123456789".toByteArray()
                val countingSource = countingByteSource(payload, readsBeforeReturn)
                val pipeline =
                    HttpPipeline.builder(
                        makeTransport(driver) { req, _ ->
                            Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(
                                    ResponseBody.create(
                                        Io.provider.bufferedSource(countingSource),
                                        MediaType.parse("text/plain"),
                                        declaredLength,
                                    ),
                                )
                                .build()
                        },
                    )
                        .install(
                            Logging.builder()
                                .level(HttpLogLevel.BODY_AND_HEADERS)
                                .bodyPreviewMaxBytes(cap)
                                .enableReadAheadPreview(true)
                                .logger(ClientLogger.forTesting(fake))
                                .build(),
                        )
                        .build()

                val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/long").build())
                assertEquals(
                    0,
                    readsBeforeReturn.get(),
                    "must not read before returning for declaredLength=$declaredLength on $driver",
                )
                assertTrue(eventsNamed(fake, "http.response.body").isEmpty())
                assertEquals("0123456789", assertNotNull(resp.body).string())

                val bodyEv = kvMap(eventsNamed(fake, "http.response.body").single())
                assertEquals("01234567", bodyEv["response.body.preview"])
                assertEquals(10L, bodyEv["response.body.size"])
                assertEquals(true, bodyEv["response.body.truncated"])
            }
        }

    @Test
    fun `FileRequestBody reaches transport unwrapped while its bounded preview is logged`() =
        runBothDrivers { driver ->
            val tmp = Files.createTempFile("dexpace-logging-file-", ".txt")
            try {
                Files.write(tmp, "file-payload-exceeds-cap".toByteArray())
                val fileBody = FileRequestBody(tmp, MediaType.parse("text/plain"))
                val fake = RecordingSlf4jLogger()
                var seenBody: RequestBody? = null
                val pipeline =
                    HttpPipeline.builder(
                        makeTransport(driver) { req, _ ->
                            seenBody = req.body
                            simpleResponse(req)
                        },
                    )
                        .install(
                            Logging.builder()
                                .level(HttpLogLevel.BODY_AND_HEADERS)
                                .bodyPreviewMaxBytes(12)
                                .logger(ClientLogger.forTesting(fake))
                                .build(),
                        )
                        .build()

                val req = Request.builder().post(fileBody).url("https://api.example/upload").build()
                execute(driver, pipeline, req).close()

                assertSame(fileBody, seenBody, "FileRequestBody must reach transport unwrapped on $driver")
                val respKv = kvMap(eventsNamed(fake, "http.response").single())
                assertEquals("file-payload", respKv["request.body.preview"])
                assertEquals(24L, respKv["request.body.size"])
                assertEquals(true, respKv["request.body.truncated"])
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

    @Test
    fun `replayable request body previews cap minus-1 exact and plus-1 and stays unwrapped`() =
        runBothDrivers { driver ->
            val cap = 8
            for (len in listOf(cap - 1, cap, cap + 1)) {
                val payload = "r".repeat(len)
                val body = RequestBody.create(payload, MediaType.parse("text/plain"))
                val fake = RecordingSlf4jLogger()
                var seenBody: RequestBody? = null
                val pipeline =
                    HttpPipeline.builder(
                        makeTransport(driver) { req, _ ->
                            seenBody = req.body
                            simpleResponse(req)
                        },
                    )
                        .install(
                            Logging.builder()
                                .level(HttpLogLevel.BODY_AND_HEADERS)
                                .bodyPreviewMaxBytes(cap)
                                .logger(ClientLogger.forTesting(fake))
                                .build(),
                        )
                        .build()

                val req = Request.builder().post(body).url("https://api.example/replayable").build()
                execute(driver, pipeline, req).close()

                assertSame(body, seenBody, "replayable body must reach transport unwrapped")
                val respKv = kvMap(eventsNamed(fake, "http.response").single())
                assertEquals(payload.take(cap), respKv["request.body.preview"])
                assertEquals(len.toLong(), respKv["request.body.size"])
                assertEquals(len > cap, respKv["request.body.truncated"])
            }
        }

    /** A replayable body of [chunks] eight-byte chunks that counts the bytes it is asked to write. */
    private class ChunkedBody(
        private val chunks: Int,
        private val declaredLength: Long,
        private val beforeChunk: () -> Unit = {},
        private val wrap: (IOException) -> Exception = { it },
    ) : RequestBody() {
        val produced = AtomicInteger()

        override fun mediaType(): MediaType = MediaType.parse("text/plain")

        override fun contentLength(): Long = declaredLength

        override fun isReplayable(): Boolean = true

        override fun writeTo(sink: BufferedSink) {
            repeat(chunks) {
                beforeChunk()
                produced.addAndGet(CHUNK.size)
                try {
                    sink.write(CHUNK)
                    sink.flush()
                } catch (e: IOException) {
                    throw wrap(e)
                }
            }
        }

        companion object {
            val CHUNK = "12345678".toByteArray()
        }
    }

    private fun bodyLoggingPipeline(
        transport: HttpTransport,
        fake: RecordingSlf4jLogger,
        cap: Int,
    ): HttpPipeline =
        HttpPipeline.builder(transport)
            .install(
                Logging.builder()
                    .level(HttpLogLevel.BODY_AND_HEADERS)
                    .bodyPreviewMaxBytes(cap)
                    .logger(ClientLogger.forTesting(fake))
                    .build(),
            ).build()

    @Test
    fun `a replayable body's preview stops writing once it is full, whatever the body makes of that`() =
        runBothDrivers { driver ->
            val wraps =
                listOf<(IOException) -> Exception>({ it }, { UncheckedIOException(it) }, { IllegalStateException(it) })
            for (declaredLength in listOf(8_000L, -1L)) {
                for (wrap in wraps) {
                    val body = ChunkedBody(chunks = 1_000, declaredLength = declaredLength, wrap = wrap)
                    val fake = RecordingSlf4jLogger()
                    val producedBeforeSend = AtomicInteger(-1)
                    val transport =
                        makeTransport(driver) { req, _ ->
                            producedBeforeSend.set(body.produced.get())
                            simpleResponse(req)
                        }
                    val req = Request.builder().post(body).url("https://api.example/large").build()
                    execute(driver, bodyLoggingPipeline(transport, fake, cap = 12), req).close()

                    assertEquals(16, producedBeforeSend.get(), "$driver: the write must end just past the cap")
                    val fields = kvMap(eventsNamed(fake, "http.response").single())
                    assertEquals("123456781234", fields["request.body.preview"], "$driver")
                    assertEquals(declaredLength, fields["request.body.size"], "$driver")
                    assertEquals(true, fields["request.body.truncated"], "$driver")
                    assertTrue(eventsNamed(fake, "http.instrumentation.request_preview_failed").isEmpty(), "$driver")
                }
            }
        }

    @Test
    fun `a replayable body that fails while previewed is still sent, without a preview`() =
        runBothDrivers { driver ->
            val failing = AtomicBoolean(true)
            val body =
                ChunkedBody(
                    chunks = 1,
                    declaredLength = 8L,
                    beforeChunk = { if (failing.getAndSet(false)) throw IOException("body") },
                )
            val fake = RecordingSlf4jLogger()
            val sent = AtomicInteger()
            val transport =
                makeTransport(driver) { req, _ ->
                    sent.incrementAndGet()
                    simpleResponse(req)
                }
            val req = Request.builder().post(body).url("https://api.example/failing").build()
            execute(driver, bodyLoggingPipeline(transport, fake, cap = 12), req).close()
            assertEquals(1, sent.get(), "$driver")
            assertEquals(1, eventsNamed(fake, "http.instrumentation.request_preview_failed").size, "$driver")
        }

    @Test
    fun `cancelling a call interrupts the preview of its body and sends nothing`() {
        val inWrite = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val body =
            ChunkedBody(
                chunks = 1,
                declaredLength = 8L,
                beforeChunk = {
                    inWrite.countDown()
                    try {
                        Thread.sleep(TimeUnit.SECONDS.toMillis(FAILSAFE_SECONDS))
                    } catch (e: InterruptedException) {
                        interrupted.countDown()
                        throw InterruptedIOException("interrupted").apply { initCause(e) }
                    }
                },
            )
        val fake = RecordingSlf4jLogger()
        val transport = FakeHttpTransport().respond { req, _ -> simpleResponse(req) }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val req = Request.builder().post(body).url("https://api.example/blocked").build()
            val future = bodyLoggingPipeline(transport, fake, cap = 12).sendAsync(req, RequestOptions.EMPTY, pool)
            assertTrue(inWrite.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
            future.cancel(true)
            assertTrue(interrupted.await(FAILSAFE_SECONDS / 2, TimeUnit.SECONDS), "the cancel must reach the body")
            assertFalse(pool.submit<Boolean> { Thread.currentThread().isInterrupted }.get())
            assertEquals(0, transport.requestCount)
            assertTrue(fake.records.isEmpty(), "a cancelled preview is no instrumentation failure: ${fake.records}")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `one-shot request body is written once and still logged if transport calls toReplayable`() =
        runBothDrivers { driver ->
            for (callToReplayable in listOf(false, true)) {
                val fake = RecordingSlf4jLogger()
                val writeCalls = AtomicInteger(0)
                val payload = "one-shot-body-data".toByteArray()
                val oneShot =
                    object : RequestBody() {
                        override fun mediaType(): MediaType = MediaType.parse("text/plain")

                        override fun isReplayable(): Boolean = false

                        override fun writeTo(sink: BufferedSink) {
                            writeCalls.incrementAndGet()
                            sink.write(payload)
                        }
                    }
                val transportReceived = CopyOnWriteArrayList<ByteArray>()
                val pipeline =
                    HttpPipeline.builder(
                        makeTransport(driver) { req, _ ->
                            val rawBody = assertNotNull(req.body)
                            val bodyToWrite = if (callToReplayable) rawBody.toReplayable(64L) else rawBody
                            val buf = Io.provider.buffer()
                            bodyToWrite.writeTo(buf)
                            transportReceived.add(buf.snapshot())
                            simpleResponse(req)
                        },
                    )
                        .install(
                            Logging.builder()
                                .level(HttpLogLevel.BODY_AND_HEADERS)
                                .bodyPreviewMaxBytes(8)
                                .logger(ClientLogger.forTesting(fake))
                                .build(),
                        )
                        .build()

                val req = Request.builder().post(oneShot).url("https://api.example/oneshot").build()
                execute(driver, pipeline, req).close()

                assertEquals(1, writeCalls.get(), "one-shot body must be written once (toReplayable=$callToReplayable)")
                assertContentEquals(payload, transportReceived.single())
                val respKv = kvMap(eventsNamed(fake, "http.response").single())
                assertEquals("one-shot", respKv["request.body.preview"])
                assertEquals(payload.size.toLong(), respKv["request.body.size"])
                assertEquals(true, respKv["request.body.truncated"])
            }
        }

    @Test
    fun `superseded response logs http_response_body before original body is closed`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val timeline = CopyOnWriteArrayList<String>()
            val bodyWithHook =
                object : ResponseBody() {
                    private val src = Io.provider.source("retry-me".toByteArray())

                    override fun mediaType(): MediaType = MediaType.parse("text/plain")

                    override fun contentLength(): Long = 8L

                    override fun source(): BufferedSource = src

                    override fun close() {
                        timeline.add("original.close:${eventsNamed(fake, "http.response.body").size}")
                        src.close()
                    }
                }
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.SERVICE_UNAVAILABLE)
                            .protocol(Protocol.HTTP_1_1)
                            .body(bodyWithHook)
                            .build()
                    },
                )
                    .remove(Retry.ID)
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .logger(ClientLogger.forTesting(fake))
                            .build(),
                    )
                    .build()

            val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/503").build())
            resp.close()

            assertEquals(listOf("original.close:1"), timeline, "http.response.body must log before close on $driver")
            val bodyEv = kvMap(eventsNamed(fake, "http.response.body").single())
            assertEquals(503L, bodyEv["http.response.status_code"])
            assertEquals(0L, bodyEv["response.body.size"])
            assertEquals("", bodyEv["response.body.preview"])
        }

    @Test
    fun `response body preview renders ISO-8859-1, undeclared UTF-8, UTF-16, empty, and binary payloads`() =
        runBothDrivers { driver ->
            val cases =
                listOf(
                    Triple(
                        "caf\u00e9".toByteArray(Charsets.ISO_8859_1),
                        MediaType.parse("text/plain; charset=ISO-8859-1"),
                        "caf\u00e9",
                    ),
                    Triple("caf\u00e9".toByteArray(Charsets.UTF_8), null, "caf\u00e9"),
                    Triple(ByteArray(0), MediaType.parse("text/plain"), ""),
                    Triple(
                        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01),
                        MediaType.parse("application/octet-stream"),
                        "[binary 6 bytes captured]",
                    ),
                    Triple(
                        "Hi!".toByteArray(Charsets.UTF_16BE),
                        MediaType.parse("text/plain; charset=UTF-16BE"),
                        "Hi!",
                    ),
                )
            for ((bytes, mediaType, expectedPreview) in cases) {
                val fake = RecordingSlf4jLogger()
                val pipeline =
                    HttpPipeline.builder(
                        makeTransport(driver) { req, _ ->
                            Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(ResponseBody.create(Io.provider.source(bytes), mediaType, bytes.size.toLong()))
                                .build()
                        },
                    )
                        .install(
                            Logging.builder()
                                .level(HttpLogLevel.BODY_AND_HEADERS)
                                .logger(ClientLogger.forTesting(fake))
                                .build(),
                        )
                        .build()
                val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/kind").build())
                assertContentEquals(bytes, assertNotNull(resp.body).bytes())
                val kv = kvMap(eventsNamed(fake, "http.response.body").single())
                assertEquals(expectedPreview, kv["response.body.preview"])
            }
        }

    @Test
    fun `response body partial read and mid-read error log observed bytes and error type`() =
        runBothDrivers { driver ->
            assertPartialReadLogsObservedBytes(driver)
            assertMidReadErrorLogsObservedBytes(driver)
        }

    @Test
    fun `a body without a final newline is read by lines to its end under body logging`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val source = chunkedSource("{\"n\":1}\n", "{\"n\":2}")
            val pipeline = bodyLoggingPipeline(driver, fake, source, -1L)

            val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/nd").build())
            val lines =
                assertNotNull(resp.body).source().inputStream().bufferedReader().use { reader ->
                    generateSequence { reader.readLine() }.toList()
                }

            assertEquals(listOf("{\"n\":1}", "{\"n\":2}"), lines, "lines on $driver")
            assertEquals(1, eventsNamed(fake, "http.response.body").size, "http.response.body on $driver")
        }

    private fun assertPartialReadLogsObservedBytes(driver: Driver) {
        val fake = RecordingSlf4jLogger()
        val chunked = chunkedSource("abcd", "efghij")
        val pipeline = bodyLoggingPipeline(driver, fake, chunked, 10L)
        val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/part").build())
        resp.use { assertEquals("abcd", assertNotNull(it.body).source().readUtf8(4L)) }
        val kv = kvMap(eventsNamed(fake, "http.response.body").single())
        assertEquals("abcd", kv["response.body.preview"])
        assertEquals(4L, kv["response.body.size"])
        assertEquals(false, kv["response.body.truncated"])
    }

    private fun assertMidReadErrorLogsObservedBytes(driver: Driver) {
        val fake = RecordingSlf4jLogger()
        val boom = IOException("mid-read-err")
        val errSource = failingAfterChunkSource("ok-", boom)
        val pipeline = bodyLoggingPipeline(driver, fake, errSource, -1L)
        val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/err").build())
        val body = assertNotNull(resp.body)
        val caught = org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { body.string() }
        assertSame(boom, caught)
        val record = eventsNamed(fake, "http.response.body").single()
        assertEquals(Level.WARN, record.level)
        assertEquals("ok-", kvMap(record)["response.body.preview"])
        assertEquals(3L, kvMap(record)["response.body.size"])
        assertEquals(IOException::class.java.name, kvMap(record)["error.type"])
        assertSame(boom, record.cause)
    }

    private fun bodyLoggingPipeline(
        driver: Driver,
        fake: RecordingSlf4jLogger,
        source: Source,
        contentLength: Long,
    ): HttpPipeline =
        HttpPipeline.builder(
            makeTransport(driver) { req, _ ->
                val body =
                    if (contentLength >= 0L) {
                        ResponseBody.create(Io.provider.bufferedSource(source), null, contentLength)
                    } else {
                        ResponseBody.create(Io.provider.bufferedSource(source))
                    }
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()
            },
        )
            .install(
                Logging.builder()
                    .level(HttpLogLevel.BODY_AND_HEADERS)
                    .logger(ClientLogger.forTesting(fake))
                    .build(),
            )
            .build()

    private fun countingByteSource(
        payload: ByteArray,
        reads: AtomicInteger,
    ): Source =
        object : Source {
            private var offset = 0

            override fun read(
                sink: Buffer,
                byteCount: Long,
            ): Long {
                reads.incrementAndGet()
                if (offset >= payload.size) {
                    return -1L
                }
                val n = minOf(byteCount.toInt(), payload.size - offset)
                sink.write(payload, offset, n)
                offset += n
                return n.toLong()
            }

            override fun close() {}
        }

    private fun failingAfterChunkSource(
        chunk: String,
        error: IOException,
    ): Source =
        object : Source {
            private var sent = false

            override fun read(
                sink: Buffer,
                byteCount: Long,
            ): Long {
                if (!sent) {
                    sent = true
                    sink.writeUtf8(chunk)
                    return chunk.length.toLong()
                }
                throw error
            }

            override fun close() {}
        }

    private fun chunkedSource(vararg chunks: String): Source =
        object : Source {
            private var index = 0

            override fun read(
                sink: Buffer,
                byteCount: Long,
            ): Long {
                if (index >= chunks.size) {
                    return -1L
                }
                val next = chunks[index++]
                sink.writeUtf8(next)
                return next.length.toLong()
            }

            override fun close() {}
        }

    // ---- Cross-slot composition: Logging + Retry + Auth (OBS-44, BODY-38, XCUT-19) -------------

    @Test
    fun `Logging over retried 503 then 200 opens one call span and two attempt spans and leaks no secrets`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val tracer = RecordingTracer()
            val step = AtomicInteger(0)
            val transport =
                makeTransport(driver) { req, _ ->
                    val status = if (step.getAndIncrement() == 0) Status.SERVICE_UNAVAILABLE else Status.OK
                    val text = if (status == Status.OK) "done" else "try again"
                    Response.builder()
                        .request(req)
                        .status(status)
                        .protocol(Protocol.HTTP_1_1)
                        .body(
                            org.dexpace.sdk.core.testing.CloseCountingResponseBody.ofText(
                                text,
                                MediaType.parse("text/plain"),
                            ),
                        )
                        .build()
                }
            val xKey = HttpHeaderName.of("X-Api-Key")
            val auth =
                Auth.builder()
                    .addAuthenticator(org.dexpace.sdk.core.auth.ApiKeyAuthenticator.header("k", xKey, "SECRET_LOG_KEY"))
                    .defaultSecurity(org.dexpace.sdk.core.auth.SecurityRequirement.of("k"))
                    .build()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.BODY_AND_HEADERS)
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build())
                    .install(auth)
                    .install(Tracing.create(tracer))
                    .install(logging)
                    .build()
            val req = Request.builder().get().url("https://api.example/orders?token=SECRET_LOG_Q").build()
            val opts = RequestOptions.builder().operationName("listOrders").build()
            execute(driver, pipeline, req, opts).use { resp ->
                assertEquals(200, resp.status.code)
                assertEquals("done", resp.body.string())
            }
            assertRetriedLoggingAndSpans(driver, fake, tracer)
        }

    private fun assertRetriedLoggingAndSpans(
        driver: Driver,
        fake: RecordingSlf4jLogger,
        tracer: RecordingTracer,
    ) {
        assertEquals(3, tracer.spans.size, "expected 1 call span + 2 attempt spans (OBS-44) on $driver")
        val callSpan = tracer.spans[0]
        val attempt1 = tracer.spans[1]
        val attempt2 = tracer.spans[2]
        assertEquals("listOrders", callSpan.name)
        assertFalse("http.request.method" in callSpan.initialAttributes)
        assertNull(callSpan.errorType)
        assertSame(callSpan, attempt1.parentAtStart)
        assertSame(callSpan, attempt2.parentAtStart)
        assertEquals("503", attempt1.errorType, "503 attempt span must carry error.type 503 (OBS-44)")
        assertEquals(503, attempt1.attributes["http.response.status_code"])
        assertNull(attempt2.errorType, "200 attempt span must not be marked error (OBS-44)")
        assertEquals(200, attempt2.attributes["http.response.status_code"])
        val eventNames = fake.records.mapNotNull { kvMap(it)["event"] as? String }
        val firstBodyIdx = eventNames.indexOf("http.response.body")
        val secondReqIdx = eventNames.lastIndexOf("http.request")
        assertTrue(firstBodyIdx in 0 until secondReqIdx, "superseded 503 body must log before retry (BODY-38)")
        val logText = fake.records.joinToString("\n") { "${it.message} ${it.keyValues}" }
        val spanText = tracer.spans.joinToString("\n") { it.attributes.toString() }
        assertFalse(logText.contains("SECRET_LOG_"), "logs must not leak secrets (XCUT-19)")
        assertFalse(spanText.contains("SECRET_LOG_"), "spans must not leak secrets (XCUT-19)")
    }

    @Test
    fun `IPv6 literal host strips enclosing brackets in attempt span server_address`() =
        runBothDrivers { driver ->
            val tracer = RecordingTracer()
            val pipeline =
                HttpPipeline.builder(makeTransport(driver) { req, _ -> simpleResponse(req) })
                    .install(Tracing.create(tracer))
                    .build()

            val req = Request.builder().get().url("https://[::1]:8443/v1/items").build()
            execute(driver, pipeline, req).close()

            val attemptSpan = tracer.spans[1]
            assertEquals("GET", attemptSpan.name)
            assertEquals("::1", attemptSpan.initialAttributes["server.address"])
            assertEquals(8443, attemptSpan.initialAttributes["server.port"])
        }

    @Test
    fun `removing Tracing plugin on derived pipeline disables call and attempt spans`() {
        val tracer = RecordingTracer()
        val base =
            HttpPipeline.builder(makeTransport(Driver.SYNC) { req, _ -> simpleResponse(req) })
                .install(Tracing.create(tracer))
                .build()
        val pipeline = base.newBuilder().remove(Tracing.ID).build()

        pipeline.send(Request.builder().get().url("https://api.example/items").build()).close()

        assertTrue(tracer.spans.isEmpty(), "removing Tracing must disable call and attempt spans")
    }

    @Test
    fun `nested asTransport pipeline redacts outer custom secret headers and query params in inner logs and spans`() {
        val fake = RecordingSlf4jLogger()
        val tracer = RecordingTracer()
        val outerSecretHeader = HttpHeaderName.of("X-Outer-Secret")
        val innerTransport =
            makeTransport(Driver.SYNC) { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .addHeader(outerSecretHeader.rawName, "OUTER_RESP_HDR_SECRET")
                    .addHeader(
                        HttpHeaderName.LOCATION.rawName,
                        "https://api.example/next?outer_tok=OUTER_LOC_SECRET&ok=1",
                    )
                    .build()
            }
        val innerPipeline =
            HttpPipeline.builder(innerTransport)
                .remove(Retry.ID)
                .remove(Redirect.ID)
                .install(Tracing.create(tracer))
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .allowedHeaderNames(setOf(outerSecretHeader, HttpHeaderName.LOCATION))
                        .allowedQueryParameterNames(setOf("outer_tok", "ok"))
                        .logger(ClientLogger.forTesting(fake))
                        .build(),
                )
                .build()
        val outerPipeline =
            HttpPipeline.builder(innerPipeline.asTransport())
                .addSecretHeader(outerSecretHeader)
                .addSecretQueryParameter("outer_tok")
                .build()

        val req =
            Request.builder()
                .get()
                .url("https://api.example/items?outer_tok=OUTER_Q_SECRET&ok=visible")
                .addHeader(outerSecretHeader, "OUTER_REQ_HDR_SECRET")
                .build()
        outerPipeline.send(req).close()

        val reqFields = kvMap(eventsNamed(fake, "http.request").single())
        assertEquals("REDACTED", reqFields["http.request.header.x-outer-secret"])
        assertEquals("https://api.example/items?outer_tok=***&ok=visible", reqFields["url.full"])

        val respFields = kvMap(eventsNamed(fake, "http.response").single())
        assertEquals("REDACTED", respFields["http.response.header.x-outer-secret"])
        assertEquals("https://api.example/next?outer_tok=***&ok=1", respFields["http.response.header.location"])

        val attemptSpan = tracer.spans.last()
        assertEquals("https://api.example/items?outer_tok=***&ok=visible", attemptSpan.initialAttributes["url.full"])
        val allLogText = fake.records.joinToString("\n") { "${it.message} ${it.keyValues}" }
        assertFalse(allLogText.contains("OUTER_"), "outer custom secrets must never leak into inner pipeline logs")
    }

    @Test
    fun `VirtualMachineError thrown by logger propagates out of request and diagnostic emission`() {
        val oom = OutOfMemoryError("simulated logger OOM")
        val delegate = RecordingSlf4jLogger()
        val throwingSlf4j =
            object : org.slf4j.Logger by delegate {
                override fun atLevel(level: Level): org.slf4j.spi.LoggingEventBuilder = throw oom
            }
        val pipeline =
            HttpPipeline.builder(makeTransport(Driver.SYNC) { req, _ -> simpleResponse(req) })
                .remove(Retry.ID)
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(throwingSlf4j))
                        .build(),
                )
                .build()

        val thrown =
            assertFailsWith<OutOfMemoryError> {
                pipeline.send(Request.builder().get().url("https://api.example/vme").build())
            }
        assertSame(oom, thrown)

        // Direct logInstrumentationError must also rethrow VME rather than swallow it (PIPE-57).
        val diagThrown =
            assertFailsWith<OutOfMemoryError> {
                logInstrumentationError(
                    ClientLogger.forTesting(throwingSlf4j),
                    "http.instrumentation.test",
                    "test",
                    IOException("cause"),
                )
            }
        assertSame(oom, diagThrown)
    }

    @Test
    fun `OBS-44 records http response status code on attempt span before preview capture can fail`() =
        runBothDrivers { driver ->
            val fake = RecordingSlf4jLogger()
            val tracer = RecordingTracer()
            val boom = IOException("peek stream failure")
            val failingBody =
                object : ResponseBody() {
                    private val src = Io.provider.bufferedSource(failingAfterChunkSource("ab", boom))

                    override fun mediaType(): MediaType = MediaType.parse("text/plain")

                    override fun contentLength(): Long = 6L

                    override fun source(): BufferedSource = src

                    override fun close() {
                        src.close()
                    }
                }
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.SERVICE_UNAVAILABLE)
                            .protocol(Protocol.HTTP_1_1)
                            .body(failingBody)
                            .build()
                    },
                )
                    .remove(Retry.ID)
                    .install(Tracing.create(tracer))
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .bodyPreviewMaxBytes(8)
                            .enableReadAheadPreview(true)
                            .logger(ClientLogger.forTesting(fake))
                            .build(),
                    )
                    .build()

            val thrown =
                org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> {
                    execute(driver, pipeline, Request.builder().get().url("https://api.example/obs44").build())
                }
            assertSame(boom, thrown)
            val attemptSpan = tracer.spans[1]
            assertEquals(503, attemptSpan.attributes["http.response.status_code"])
            assertEquals(IOException::class.java.name, attemptSpan.errorType)
            assertTrue(attemptSpan.isEnded, "attempt span must end when preview capture throws")
        }

    @Test
    fun `OBS-36 enableReadAheadPreview marks truncated when stream exceeds under-reported contentLength`() =
        runBothDrivers { driver ->
            for ((cap, declared, payload) in listOf(Triple(8, 4L, "0123456789ab"), Triple(0, 0L, "hello"))) {
                val fake = RecordingSlf4jLogger()
                val pipeline =
                    HttpPipeline.builder(
                        makeTransport(driver) { req, _ ->
                            Response.builder()
                                .request(req)
                                .status(Status.OK)
                                .protocol(Protocol.HTTP_1_1)
                                .body(
                                    ResponseBody.create(
                                        Io.provider.source(payload.toByteArray()),
                                        MediaType.parse("text/plain"),
                                        declared,
                                    ),
                                )
                                .build()
                        },
                    )
                        .install(
                            Logging.builder()
                                .level(HttpLogLevel.BODY_AND_HEADERS)
                                .bodyPreviewMaxBytes(cap)
                                .enableReadAheadPreview(true)
                                .logger(ClientLogger.forTesting(fake))
                                .build(),
                        )
                        .build()

                val resp = execute(driver, pipeline, Request.builder().get().url("https://api.example/obs36").build())
                val bodyEv = kvMap(eventsNamed(fake, "http.response.body").single())
                assertEquals(payload.substring(0, cap), bodyEv["response.body.preview"])
                assertEquals((cap + 1).toLong(), bodyEv["response.body.size"])
                assertEquals(true, bodyEv["response.body.truncated"], "under-reported body must set truncated=true")
                assertEquals(payload, assertNotNull(resp.body).string(), "caller must still receive every byte")
            }
        }

    @Test
    fun `OBS-20 throwing Clock nanoTime during success and failure logging never fails call or leaks span`() {
        val fake = RecordingSlf4jLogger()
        val tracer = RecordingTracer()
        val failMonotonic = AtomicBoolean(false)
        val flakyClock =
            object : org.dexpace.sdk.core.config.Clock {
                override fun now(): java.time.Instant = java.time.Instant.EPOCH

                override fun nanoTime(): Long {
                    if (failMonotonic.get()) {
                        error("clock boom")
                    }
                    return 0L
                }

                override fun sleep(duration: Duration) = Unit
            }
        val failTransport = AtomicBoolean(false)
        val transportBoom = IOException("downstream boom")
        val pipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    failMonotonic.set(true)
                    if (failTransport.get()) {
                        throw transportBoom
                    }
                    simpleResponse(req)
                },
            )
                .remove(Retry.ID)
                .clock(flakyClock)
                .install(Tracing.create(tracer))
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(fake))
                        .build(),
                )
                .build()

        // 1. Success path: throwing clock in logResponse logs diagnostic, returns 200, and ends span.
        pipeline.send(Request.builder().get().url("https://api.example/ok").build()).use {
            assertEquals(Status.OK, it.status)
        }
        assertTrue(tracer.spans[1].isEnded, "attempt span must end cleanly when response clock throws")
        val diagnostic = eventsNamed(fake, "http.instrumentation.emit_response_failed").single()
        assertEquals("HTTP logging failed (response_event)", diagnostic.message)

        // 2. Failure path: throwing clock in logAttemptFailure logs diagnostic, preserves transport error, ends span.
        failTransport.set(true)
        val thrown =
            org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> {
                pipeline.send(Request.builder().get().url("https://api.example/fail").build())
            }
        assertSame(transportBoom, thrown.cause)
        assertTrue(tracer.spans[3].isEnded, "attempt span must end cleanly when failure clock throws")
        assertTrue(eventsNamed(fake, "http.instrumentation.emit_failure_failed").isNotEmpty())
    }

    @Test
    fun `OBS-20 throwing logger VME during failure logging still ends attempt span`() {
        val oom = OutOfMemoryError("logger failure OOM")
        val delegate = RecordingSlf4jLogger()
        val throwingOnWarn =
            object : org.slf4j.Logger by delegate {
                override fun atLevel(level: Level): org.slf4j.spi.LoggingEventBuilder {
                    if (level == Level.WARN) {
                        throw oom
                    }
                    return delegate.atLevel(level)
                }
            }
        val tracer = RecordingTracer()
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { _, _ -> throw IOException("net down") })
                .remove(Retry.ID)
                .install(Tracing.create(tracer))
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(throwingOnWarn))
                        .build(),
                )
                .build()

        val thrown =
            assertFailsWith<OutOfMemoryError> {
                pipeline.send(Request.builder().get().url("https://api.example/vme-fail").build())
            }
        assertSame(oom, thrown)
        assertTrue(tracer.spans[1].isEnded, "attempt span must still end in finally when failure logger throws VME")
    }

    @Test
    fun `OBS-44 a logger VME after a failed preview leaves the status code on the attempt span`() =
        runBothDrivers { driver ->
            val oom = OutOfMemoryError("logger failure OOM")
            val delegate = RecordingSlf4jLogger()
            val throwingOnWarn =
                object : org.slf4j.Logger by delegate {
                    override fun atLevel(level: Level): org.slf4j.spi.LoggingEventBuilder {
                        if (level == Level.WARN) {
                            throw oom
                        }
                        return delegate.atLevel(level)
                    }
                }
            val tracer = RecordingTracer()
            val failingBody =
                object : ResponseBody() {
                    private val src =
                        Io.provider.bufferedSource(failingAfterChunkSource("ab", IOException("peek failed")))

                    override fun mediaType(): MediaType = MediaType.parse("text/plain")

                    override fun contentLength(): Long = 6L

                    override fun source(): BufferedSource = src

                    override fun close() = src.close()
                }
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.OK)
                            .protocol(Protocol.HTTP_1_1)
                            .body(failingBody)
                            .build()
                    },
                )
                    .remove(Retry.ID)
                    .install(Tracing.create(tracer))
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .bodyPreviewMaxBytes(8)
                            .enableReadAheadPreview(true)
                            .logger(ClientLogger.forTesting(throwingOnWarn))
                            .build(),
                    )
                    .build()

            val req = Request.builder().get().url("https://api.example/preview-vme").build()
            assertSame(oom, assertFailsWith<OutOfMemoryError> { execute(driver, pipeline, req) })
            val attemptSpan = tracer.spans[1]
            assertEquals(200, attemptSpan.attributes["http.response.status_code"], "[$driver] attempt span status")
            assertEquals(1, attemptSpan.endCount, "[$driver] attempt span must end once")
        }

    @Test
    fun `SEAM-30 LoggingStage closes response once when body mediaType or contentLength throws`() {
        val mediaTypeBoom = IllegalStateException("mediaType boom")
        val contentLengthBoom = IllegalStateException("contentLength boom")
        assertPrepareResponseMetadataFailureClosesOnce(throwOnMediaType = mediaTypeBoom, throwOnContentLength = null)
        assertPrepareResponseMetadataFailureClosesOnce(
            throwOnMediaType = null,
            throwOnContentLength = contentLengthBoom,
        )
    }

    private fun assertPrepareResponseMetadataFailureClosesOnce(
        throwOnMediaType: Throwable?,
        throwOnContentLength: Throwable?,
    ) {
        val expected = checkNotNull(throwOnMediaType ?: throwOnContentLength)
        val closeCount = AtomicInteger(0)
        val body =
            object : ResponseBody() {
                override fun mediaType(): MediaType? = throwOnMediaType?.let { throw it }

                override fun contentLength(): Long = throwOnContentLength?.let { throw it } ?: 4L

                override fun source(): BufferedSource = Io.provider.source("body".toByteArray())

                override fun close() {
                    closeCount.incrementAndGet()
                }
            }
        val pipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()
                },
            )
                .remove(Retry.ID)
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.BODY_AND_HEADERS)
                        .enableReadAheadPreview(true)
                        .logger(ClientLogger.forTesting(RecordingSlf4jLogger()))
                        .build(),
                )
                .build()

        val thrown =
            assertFailsWith<Throwable> {
                pipeline.send(Request.builder().get().url("https://api.example/meta-boom").build())
            }
        assertSame(expected, thrown)
        assertEquals(1, closeCount.get(), "response must be closed exactly once when metadata inspection throws")
    }

    @Test
    fun `CALL-11 and OBS-24 deferred ObservedResponseBody completion restores captured context on reader thread`() {
        val originalMdcAdapter = org.slf4j.MDC.getMDCAdapter()
        org.dexpace.sdk.core.instrumentation.installBasicMdcAdapter()
        val customCtx = ThreadLocal<String?>()
        val observedCustom = CopyOnWriteArrayList<String?>()
        val observedMdc = CopyOnWriteArrayList<String?>()
        val capturingLogger = contextCapturingLogger(customCtx, observedCustom, observedMdc)
        val propagator = threadLocalPropagator(customCtx)
        val exec = Executors.newSingleThreadExecutor()
        val readerExec = Executors.newSingleThreadExecutor()
        try {
            val pipeline =
                HttpPipeline.builder(
                    FakeHttpTransport().respond { req, _ ->
                        Response.builder()
                            .request(req)
                            .status(Status.OK)
                            .protocol(Protocol.HTTP_1_1)
                            .body(CloseCountingResponseBody.ofText("deferred-body"))
                            .build()
                    },
                )
                    .executor(exec)
                    .addContextPropagator(propagator)
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .logger(ClientLogger.forTesting(capturingLogger))
                            .build(),
                    )
                    .build()

            customCtx.set("tenant-42")
            org.slf4j.MDC.put("req_id", "mdc-99")
            val response =
                try {
                    pipeline.sendAsync(Request.builder().get().url("https://api.example/ctx").build())
                        .get(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                } finally {
                    customCtx.remove()
                    org.slf4j.MDC.remove("req_id")
                }

            observedCustom.clear()
            observedMdc.clear()
            val after = readBodyWithPriorContext(readerExec, customCtx, response)
            assertEquals(
                listOf<String?>("tenant-42"),
                observedCustom,
                "deferred body log must restore ContextPropagator value",
            )
            assertEquals(listOf<String?>("mdc-99"), observedMdc, "deferred body log must restore captured SLF4J MDC")
            assertEquals("reader-prior" to "reader-mdc", after, "reader thread context must be restored after log")
        } finally {
            readerExec.shutdownNow()
            exec.shutdownNow()
            org.slf4j.MDC.clear()
            restoreMdcAdapter(originalMdcAdapter)
        }
    }

    private fun restoreMdcAdapter(adapter: org.slf4j.spi.MDCAdapter?) {
        val field = org.slf4j.MDC::class.java.getDeclaredField("MDC_ADAPTER")
        field.isAccessible = true
        field.set(null, adapter)
    }

    private fun contextCapturingLogger(
        customCtx: ThreadLocal<String?>,
        observedCustom: MutableList<String?>,
        observedMdc: MutableList<String?>,
    ): org.slf4j.Logger {
        val base = RecordingSlf4jLogger()
        return object : org.slf4j.Logger by base {
            override fun atLevel(level: Level): org.slf4j.spi.LoggingEventBuilder {
                observedCustom.add(customCtx.get())
                observedMdc.add(org.slf4j.MDC.get("req_id"))
                return base.atLevel(level)
            }
        }
    }

    private fun readBodyWithPriorContext(
        readerExec: java.util.concurrent.ExecutorService,
        customCtx: ThreadLocal<String?>,
        response: Response,
    ): Pair<String?, String?> =
        readerExec.submit<Pair<String?, String?>> {
            customCtx.set("reader-prior")
            org.slf4j.MDC.put("req_id", "reader-mdc")
            try {
                assertEquals("deferred-body", assertNotNull(response.body).string())
                customCtx.get() to org.slf4j.MDC.get("req_id")
            } finally {
                customCtx.remove()
                org.slf4j.MDC.remove("req_id")
            }
        }.get(FAILSAFE_SECONDS, TimeUnit.SECONDS)

    @Test
    fun `LoggingStage error-exit close routes through closeSuppressing and promotes VirtualMachineError`() {
        val spanBoom = IllegalStateException("span finish boom")
        val closeIo = IOException("response close boom")
        val closeOom = OutOfMemoryError("response close OOM")

        val ioThrown = runLoggingCloseSuppressing(spanBoom, closeIo)
        assertSame(spanBoom, ioThrown)
        assertTrue(ioThrown.suppressed.any { it === closeIo }, "close IOException must be attached as suppressed")

        val vmeThrown = runLoggingCloseSuppressing(spanBoom, closeOom)
        assertSame(closeOom, vmeThrown)
        assertTrue(vmeThrown.suppressed.any { it === spanBoom }, "primary failure must be suppressed on promoted VME")
    }

    private fun runLoggingCloseSuppressing(
        spanBoom: Throwable,
        closeErr: Throwable,
    ): Throwable {
        val failingTracer =
            object : Tracer {
                override fun startSpan(
                    name: String,
                    attributes: Map<String, Any>,
                ): Span =
                    object : Span {
                        override val isRecording: Boolean = true
                        override val traceId: String = "00000000000000000000000000000000"
                        override val spanId: String = "0000000000000000"

                        override fun setAttribute(
                            key: String,
                            value: Any,
                        ): Span = this

                        override fun setError(errorType: String): Span = this

                        override fun makeCurrent(): TracingScope = TracingScope {}

                        override fun end() = throw spanBoom

                        override fun end(throwable: Throwable) = Unit
                    }
            }
        val body =
            object : ResponseBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = 0L

                override fun source(): BufferedSource = Io.provider.source(ByteArray(0))

                override fun close() = throw closeErr
            }
        val pipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()
                },
            )
                .remove(Retry.ID)
                .install(Tracing.create(failingTracer))
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(RecordingSlf4jLogger()))
                        .build(),
                )
                .build()
        return assertFailsWith<Throwable> {
            pipeline.send(Request.builder().get().url("https://api.example/close-suppress").build())
        }
    }

    @Test
    fun `RequestBodyPreview under async ambient thread interrupt logs diagnostic instead of failing call`() {
        val fake = RecordingSlf4jLogger()
        val failFirstWrite = AtomicBoolean(true)
        val body =
            object : RequestBody() {
                override fun mediaType(): MediaType = MediaType.parse("text/plain")

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: BufferedSink) {
                    if (failFirstWrite.getAndSet(false)) {
                        throw IOException("preview write failed")
                    }
                    sink.writeUtf8("sent-body")
                }
            }
        val pool = Executors.newSingleThreadExecutor()
        val ambientInterruptExecutor =
            java.util.concurrent.Executor { task ->
                pool.execute {
                    Thread.currentThread().interrupt()
                    try {
                        task.run()
                    } finally {
                        Thread.interrupted()
                    }
                }
            }
        try {
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(Driver.ASYNC_NON_BLOCKING) { req, _ ->
                        val wire = Io.provider.buffer()
                        assertNotNull(req.body).writeTo(wire)
                        assertEquals("sent-body", wire.readUtf8())
                        simpleResponse(req)
                    },
                )
                    .remove(Retry.ID)
                    .executor(ambientInterruptExecutor)
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.BODY_AND_HEADERS)
                            .logger(ClientLogger.forTesting(fake))
                            .build(),
                    )
                    .build()

            val req = Request.builder().post(body).url("https://api.example/preview-async").build()
            pipeline.sendAsync(req).get(FAILSAFE_SECONDS, TimeUnit.SECONDS).use {
                assertEquals(Status.OK, it.status)
            }
            assertEquals(1, eventsNamed(fake, "http.instrumentation.request_preview_failed").size)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `pre-normalized allowedQueryParameterLowerNames preserves default identity and redacts URL headers`() {
        val defaultAllowed = org.dexpace.sdk.core.instrumentation.UrlRedactor.DEFAULT_ALLOWED
        assertSame(
            defaultAllowed,
            Logging.builder().level(HttpLogLevel.HEADERS).build().allowedQueryParameterLowerNames,
        )
        assertSame(
            defaultAllowed,
            Logging.builder().level(HttpLogLevel.HEADERS).allowedQueryParameterNames(setOf("API-VERSION")).build()
                .allowedQueryParameterLowerNames,
        )

        val fake = RecordingSlf4jLogger()
        val pipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    Response.builder()
                        .request(req)
                        .status(Status.OK)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader("Location", "https://api.example/next?Page=2&Secret_Key=SHH&other=HIDE")
                        .addHeader("Content-Location", "https://api.example/a?Page=1&tok=NO")
                        .addHeader("Content-Location", "https://api.example/b?Page=3&tok=NO2")
                        .build()
                },
            )
                .addSecretQueryParameter("secret_key")
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .allowedHeaderNames(setOf(HttpHeaderName.LOCATION, HttpHeaderName.CONTENT_LOCATION))
                        .allowedQueryParameterNames(setOf("Page", "Secret_Key"))
                        .logger(ClientLogger.forTesting(fake))
                        .build(),
                )
                .build()

        pipeline.send(Request.builder().get().url("https://api.example/items?Page=1&Secret_Key=SHH&x=NO").build())
            .close()

        val reqFields = kvMap(eventsNamed(fake, "http.request").single())
        assertEquals("https://api.example/items?Page=1&Secret_Key=***&x=***", reqFields["url.full"])
        val respFields = kvMap(eventsNamed(fake, "http.response").single())
        assertEquals(
            "https://api.example/next?Page=2&Secret_Key=***&other=***",
            respFields["http.response.header.location"],
        )
        assertEquals(
            "https://api.example/a?Page=1&tok=***, https://api.example/b?Page=3&tok=***",
            respFields["http.response.header.content-location"],
        )

        // Without allow-listing Content-Location, Logging redacts the header value completely (#333).
        val defaultFake = RecordingSlf4jLogger()
        val defaultPipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    Response.builder()
                        .request(req)
                        .status(Status.OK)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader("Content-Location", "https://api.example/secret?token=TOPSECRET")
                        .build()
                },
            )
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(defaultFake))
                        .build(),
                )
                .build()
        defaultPipeline.send(Request.get("https://api.example/items")).close()
        val defaultRespFields = kvMap(eventsNamed(defaultFake, "http.response").single())
        assertEquals("REDACTED", defaultRespFields["http.response.header.content-location"])
    }
}
