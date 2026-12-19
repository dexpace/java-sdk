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
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.FakeSlf4jLogger
import org.dexpace.sdk.core.instrumentation.InstrumentationContext
import org.dexpace.sdk.core.instrumentation.NoopInstrumentationContext
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.instrumentation.TracingScope
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.event.Level
import java.io.IOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.function.Function
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Conformance tests for [Logging] and [HttpLogLevel] (SD-62, SD-64, OBS-17, OBS-18, OBS-20,
 * OBS-30, OBS-34, OBS-35, OBS-39, OBS-45, OBS-46, TRUST-5).
 *
 * Replaces `InstrumentationStepTest` and `AsyncInstrumentationStepTest` (level, redaction, span,
 * and failure-containment rows; body rows are added in L2).
 */
class LoggingTest {
    private enum class Driver {
        SYNC,
        ASYNC_BLOCKING,
        ASYNC_NON_BLOCKING,
    }

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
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

    private fun kvMap(record: FakeSlf4jLogger.Recorded): Map<String, Any?> =
        record.keyValues.associate { it.key to it.value }

    private fun eventsNamed(
        fake: FakeSlf4jLogger,
        name: String,
    ): List<FakeSlf4jLogger.Recorded> = fake.records.filter { kvMap(it)["event"] == name }

    // ---- SD-62 / OBS-45: NONE level & per-call override ----------------------------------------

    @Test
    fun `NONE level with no tracer emits no logs and reports stage inactive`() =
        runBothDrivers { driver ->
            val fake = FakeSlf4jLogger()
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
            val fake = FakeSlf4jLogger()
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
    fun `LoggingStage isActiveFor returns false at NONE without tracer or per-call override`() {
        val logging = Logging.builder().level(HttpLogLevel.NONE).build()
        val stage = LoggingStage(logging)
        val req = Request.builder().get().url("https://api.example/v1/items").build()
        val noneCall =
            Call(
                id = 1L,
                options = RequestOptions.EMPTY,
                clock = FixedClock(),
                initialRequest = req,
            )
        assertFalse(stage.isActiveFor(noneCall, null), "NONE without override or tracer must be inactive")

        val raisedCall =
            Call(
                id = 2L,
                options = RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.HEADERS).build(),
                clock = FixedClock(),
                initialRequest = req,
            )
        assertTrue(stage.isActiveFor(raisedCall, null), "per-call HEADERS override must activate stage")

        val tracedStage = LoggingStage(Logging.builder().level(HttpLogLevel.NONE).tracer(RecordingTracer()).build())
        assertTrue(tracedStage.isActiveFor(noneCall, null), "configured tracer must activate stage at NONE")
    }

    // ---- SD-64 / OBS-46: Level precedence & narrowing ------------------------------------------

    @Test
    fun `SD-64 deciding inputs - chain attribute can only lower level, never raise it`() =
        runBothDrivers { driver ->
            // 1. Plugin HEADERS + interceptor chain attribute BODY_AND_HEADERS -> effective HEADERS
            run {
                val logging = Logging.builder().level(HttpLogLevel.HEADERS).build()
                val req = Request.builder().get().url("https://api.example/v1/items").build()
                var observedLevel: HttpLogLevel? = null
                val pipeline =
                    HttpPipeline.builder(makeTransport(driver) { r, _ -> simpleResponse(r) })
                        .install(logging)
                        .intercept(Position.ATTEMPT) { r, chain ->
                            val derived = chain.with(Logging.LEVEL, HttpLogLevel.BODY_AND_HEADERS)
                            observedLevel = resolveEffectiveLevel(logging.level, derived.call, derived.attributes)
                            derived.proceed(r)
                        }
                        .build()
                execute(driver, pipeline, req).close()
                assertEquals(
                    HttpLogLevel.HEADERS,
                    observedLevel,
                    "chain attribute must not raise HEADERS to BODY_AND_HEADERS on $driver",
                )
            }

            // 2. Plugin NONE + interceptor chain attribute HEADERS -> stays NONE (zero log events)
            run {
                val fake = FakeSlf4jLogger()
                val logging =
                    Logging.builder()
                        .level(HttpLogLevel.NONE)
                        .logger(ClientLogger.forTesting(fake))
                        .build()
                val pipeline =
                    HttpPipeline.builder(makeTransport(driver) { r, _ -> simpleResponse(r) })
                        .install(logging)
                        .intercept(Position.ATTEMPT) { r, chain ->
                            chain.with(Logging.LEVEL, HttpLogLevel.HEADERS).proceed(r)
                        }
                        .build()
                execute(driver, pipeline, Request.builder().get().url("https://api.example/v1").build()).close()
                assertTrue(fake.records.isEmpty(), "chain attribute must not raise NONE to HEADERS on $driver")
            }

            // 3. Options BODY_AND_HEADERS + no chain attribute -> BODY_AND_HEADERS
            run {
                val logging = Logging.builder().level(HttpLogLevel.HEADERS).build()
                val req = Request.builder().get().url("https://api.example/v1/items").build()
                val opts = RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.BODY_AND_HEADERS).build()
                var observedLevel: HttpLogLevel? = null
                val pipeline =
                    HttpPipeline.builder(makeTransport(driver) { r, _ -> simpleResponse(r) })
                        .install(logging)
                        .intercept(Position.ATTEMPT) { r, chain ->
                            observedLevel = resolveEffectiveLevel(logging.level, chain.call, chain.attributes)
                            chain.proceed(r)
                        }
                        .build()
                execute(driver, pipeline, req, opts).close()
                assertEquals(HttpLogLevel.BODY_AND_HEADERS, observedLevel, "options must set base level on $driver")
            }

            // 4. Options BODY_AND_HEADERS + chain attribute NONE -> NONE (no logs emitted)
            run {
                val fake = FakeSlf4jLogger()
                val logging =
                    Logging.builder()
                        .level(HttpLogLevel.HEADERS)
                        .logger(ClientLogger.forTesting(fake))
                        .build()
                val opts = RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.BODY_AND_HEADERS).build()
                val pipeline =
                    HttpPipeline.builder(makeTransport(driver) { r, _ -> simpleResponse(r) })
                        .install(logging)
                        .intercept(Position.ATTEMPT) { r, chain ->
                            chain.with(Logging.LEVEL, HttpLogLevel.NONE).proceed(r)
                        }
                        .build()
                execute(driver, pipeline, Request.builder().get().url("https://api.example/v1").build(), opts).close()
                assertTrue(fake.records.isEmpty(), "chain NONE must silence options BODY_AND_HEADERS on $driver")
            }
        }

    @Test
    fun `side call caps effective level at HEADERS even when plugin or options ask for BODY_AND_HEADERS`() {
        val req = Request.builder().get().url("https://api.example/v1/token").build()
        val sideCallPlugin =
            Call(
                id = 10L,
                options = RequestOptions.EMPTY,
                clock = FixedClock(),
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
                clock = FixedClock(),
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
            val fake = FakeSlf4jLogger()
            val apiKeyHeader = HttpHeaderName.fromString("X-Api-Key")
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
                    .secretHeader(apiKeyHeader)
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
                listOf(
                    "TOP_SECRET_TOKEN",
                    "COOKIE_SECRET",
                    "REQ_SECRET_KEY",
                    "RESP_SECRET_KEY",
                    "SESSION_SECRET",
                )
            for (secret in secrets) {
                assertFalse(allRendered.contains(secret), "secret '$secret' leaked in logs on $driver")
            }
        }

    @Test
    fun `redactedHeaderNamesLogged false omits non-allowed and secret headers`() =
        runBothDrivers { driver ->
            val fake = FakeSlf4jLogger()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .redactedHeaderNamesLogged(false)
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
            val fake = FakeSlf4jLogger()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .allowedQueryParamNames(setOf("api_key", "safe"))
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val capturedEvents = CopyOnWriteArrayList<AttemptFinished>()
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { req, _ ->
                        simpleResponse(
                            req,
                            headers =
                                Headers.builder()
                                    .add(
                                        HttpHeaderName.LOCATION,
                                        "https://api.example/next" +
                                            "?api_key=LOC1&API_KEY=LOC2&api%5Fkey=LOC3&safe=keep&code=OAUTH",
                                    )
                                    .build(),
                        )
                    },
                )
                    .secretQueryParameter("api_key")
                    .install(logging)
                    .eventSink(
                        object : EventSink {
                            override fun observes(definition: EventDefinition<*>): Boolean =
                                definition === CoreEvents.ATTEMPT_FINISHED

                            @Suppress("UNCHECKED_CAST")
                            override fun <T : Any> accept(
                                definition: EventDefinition<T>,
                                payload: T,
                                callId: Long,
                            ) {
                                capturedEvents.add(payload as AttemptFinished)
                            }
                        },
                    )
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

            val event = capturedEvents.single()
            assertEquals(expectedLocation, event.headers.get(HttpHeaderName.LOCATION))
        }

    @Test
    fun `URL userinfo with one and two at-signs and Location header are redacted on both events`() =
        runBothDrivers { driver ->
            val fake = FakeSlf4jLogger()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.HEADERS)
                    .allowedHeaderNames(setOf(HttpHeaderName.LOCATION, HttpHeaderName.CONTENT_LOCATION))
                    .allowedQueryParamNames(setOf("page"))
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

            val oneAtReq =
                Request.builder()
                    .get()
                    .url("https://alice:PASS1@api.example/v1/items?page=1&secret=S1")
                    .build()
            execute(driver, pipeline, oneAtReq).close()
            assertEquals(
                "https://***:***@api.example/v1/items?page=1&secret=***",
                kvMap(eventsNamed(fake, "http.request").last())["url.full"],
            )
            assertEquals(
                "https://***:***@api.example/v1/items?page=1&secret=***",
                kvMap(eventsNamed(fake, "http.response").last())["url.full"],
            )
            assertEquals(
                "https://target.example/cb?page=2&code=***",
                kvMap(eventsNamed(fake, "http.response").last())["http.response.header.location"],
            )
            assertEquals(
                "/items?***",
                kvMap(eventsNamed(fake, "http.response").last())["http.response.header.content-location"],
            )

            fake.records.clear()
            val twoAtReq =
                Request.builder()
                    .get()
                    .url("https://bob@corp.example:PASS2@api.example/v1/items?page=3&secret=S2")
                    .build()
            execute(driver, pipeline, twoAtReq).close()
            assertEquals(
                "https://***:***@api.example/v1/items?page=3&secret=***",
                kvMap(eventsNamed(fake, "http.request").single())["url.full"],
            )
            assertEquals(
                "https://***:***@api.example/v1/items?page=3&secret=***",
                kvMap(eventsNamed(fake, "http.response").single())["url.full"],
            )
        }

    // ---- SD-62 / OBS-34 / #262 / #312: Spans & Tracing -----------------------------------------

    @Test
    fun `NONE level with tracer emits no log events while starting and ending call and attempt spans`() =
        runBothDrivers { driver ->
            val fake = FakeSlf4jLogger()
            val tracer = RecordingTracer()
            val logging =
                Logging.builder()
                    .level(HttpLogLevel.NONE)
                    .tracer(tracer)
                    .logger(ClientLogger.forTesting(fake))
                    .build()
            val pipeline =
                HttpPipeline.builder(makeTransport(driver) { req, _ -> simpleResponse(req, Status.OK) })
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
            assertTrue(callSpan.ended)
            assertNull(callSpan.errorType)
            assertNull(callSpan.endedThrowable)

            assertSame(callSpan, attemptSpan.parentAtStart, "attempt span must be child of call span on $driver")
            assertEquals("http GET", attemptSpan.name)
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
            assertTrue(attemptSpan.ended)
            assertNull(attemptSpan.errorType)
            assertNull(attemptSpan.endedThrowable)
        }

    @Test
    fun `unnamed call uses HTTP method as call span name and marks 404 and 503 as errors`() =
        runBothDrivers { driver ->
            for (errorStatus in listOf(Status.NOT_FOUND, Status.SERVICE_UNAVAILABLE)) {
                val tracer = RecordingTracer()
                val pipeline =
                    HttpPipeline.builder(makeTransport(driver) { req, _ -> simpleResponse(req, errorStatus) })
                        .install(Logging.builder().level(HttpLogLevel.NONE).tracer(tracer).build())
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
                assertTrue(callSpan.ended)

                assertEquals("http POST", attemptSpan.name)
                assertEquals(443, attemptSpan.initialAttributes["server.port"])
                assertEquals(errorStatus.code, attemptSpan.attributes["http.response.status_code"])
                assertEquals(errorStatus.code.toString(), attemptSpan.errorType)
                assertTrue(attemptSpan.ended)
            }
        }

    @Test
    fun `downstream IOException logs WARN http_response and ends both spans with error`() =
        runBothDrivers { driver ->
            val fake = FakeSlf4jLogger()
            val clock = FixedClock()
            val tracer = RecordingTracer()
            val boom = IOException("connection reset")
            val pipeline =
                HttpPipeline.builder(
                    makeTransport(driver) { _, _ ->
                        clock.advance(Duration.ofMillis(25))
                        throw boom
                    },
                )
                    .clock(clock)
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.HEADERS)
                            .tracer(tracer)
                            .logger(ClientLogger.forTesting(fake))
                            .build(),
                    )
                    .build()

            val req = Request.builder().get().url("https://api.example/v1/items?secret=TOP").build()
            val thrown = assertFailsWith<IOException> { execute(driver, pipeline, req) }
            val expectedType = thrown.javaClass.simpleName
            assertEquals("NetworkException", expectedType)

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
            assertTrue(callSpan.ended)
            assertEquals(expectedType, callSpan.errorType)
            assertSame(thrown, callSpan.endedThrowable)
            assertTrue(attemptSpan.ended)
            assertEquals(expectedType, attemptSpan.errorType)
            assertSame(thrown, attemptSpan.endedThrowable)
        }

    @Test
    fun `unchecked exception still ends both spans on abnormal exit`() =
        runBothDrivers { driver ->
            val tracer = RecordingTracer()
            val boom = IllegalStateException("unexpected bug")
            val pipeline =
                HttpPipeline.builder(makeTransport(driver) { _, _ -> throw boom })
                    .install(Logging.builder().level(HttpLogLevel.NONE).tracer(tracer).build())
                    .build()

            val req = Request.builder().get().url("https://api.example/v1/items").build()
            val thrown = assertFailsWith<IllegalStateException> { execute(driver, pipeline, req) }
            assertSame(boom, thrown)

            assertEquals(2, tracer.spans.size)
            assertTrue(tracer.spans[0].ended)
            assertTrue(tracer.spans[1].ended)
            assertEquals("IllegalStateException", tracer.spans[1].errorType)
            assertSame(boom, tracer.spans[1].endedThrowable)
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
                    .install(Logging.builder().level(HttpLogLevel.HEADERS).tracer(throwingTracer).build())
                    .build()

            val req = Request.builder().get().url("https://api.example/v1/items").build()
            val thrown = assertFailsWith<IllegalStateException> { execute(driver, pipeline, req) }
            assertSame(boom, thrown)
        }

    @Test
    fun `failing logger does not break the request and emits best-effort diagnostic`() =
        runBothDrivers { driver ->
            val inner = FakeSlf4jLogger()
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
    fun `Logging builder defensively copies sets, validates preview cap, and supports newBuilder`() {
        val headers = mutableSetOf(HttpHeaderName.CONTENT_TYPE)
        val queryParams = mutableSetOf("page")
        val original =
            Logging.builder()
                .level(HttpLogLevel.HEADERS)
                .allowedHeaderNames(headers)
                .allowedQueryParamNames(queryParams)
                .redactedHeaderNamesLogged(false)
                .bodyPreviewMaxBytes(1024)
                .readAheadPreview(true)
                .build()

        headers.add(HttpHeaderName.ACCEPT)
        queryParams.add("extra")

        assertEquals(setOf(HttpHeaderName.CONTENT_TYPE), original.allowedHeaderNames)
        assertEquals(setOf("page"), original.allowedQueryParamNames)
        assertFailsWith<UnsupportedOperationException> {
            (original.allowedHeaderNames as MutableSet<HttpHeaderName>).add(HttpHeaderName.HOST)
        }
        assertFailsWith<UnsupportedOperationException> {
            (original.allowedQueryParamNames as MutableSet<String>).add("mutated")
        }

        val derived = original.newBuilder().level(HttpLogLevel.BODY_AND_HEADERS).build()
        assertEquals(HttpLogLevel.HEADERS, original.level)
        assertEquals(HttpLogLevel.BODY_AND_HEADERS, derived.level)
        assertEquals(1024, derived.bodyPreviewMaxBytes)
        assertTrue(derived.readAheadPreview)
        assertFalse(derived.redactedHeaderNamesLogged)

        assertFailsWith<IllegalArgumentException> {
            Logging.builder().bodyPreviewMaxBytes(-1)
        }

        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .install(original)
                .build()
        assertTrue(pipeline.describe().contains("Logging: level=HEADERS, tracer=none"))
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
                    .envSource(Function { env[it] })
                    .propsSource(Function { props[it] })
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

    // ---- Test fake Tracer / Span ---------------------------------------------------------------

    private class RecordingTracer : Tracer {
        val spans: MutableList<RecordingSpan> = CopyOnWriteArrayList()
        private val currentSpan: ThreadLocal<RecordingSpan?> = ThreadLocal()

        override fun startSpan(
            name: String,
            attributes: Map<String, Any>,
        ): Span {
            val span = RecordingSpan(name, LinkedHashMap(attributes), currentSpan.get(), currentSpan)
            spans.add(span)
            return span
        }
    }

    private class RecordingSpan(
        val name: String,
        val initialAttributes: Map<String, Any>,
        val parentAtStart: RecordingSpan?,
        private val currentSpan: ThreadLocal<RecordingSpan?>,
    ) : Span {
        override val isRecording: Boolean = true
        override val context: InstrumentationContext = NoopInstrumentationContext
        val attributes: MutableMap<String, Any> = LinkedHashMap(initialAttributes)
        var errorType: String? = null
        var ended: Boolean = false
        var endedThrowable: Throwable? = null

        override fun setAttribute(
            key: String,
            value: Any,
        ): Span {
            attributes[key] = value
            return this
        }

        override fun setError(errorType: String): Span {
            this.errorType = errorType
            return this
        }

        override fun makeCurrent(): TracingScope {
            val previous = currentSpan.get()
            currentSpan.set(this)
            return TracingScope { currentSpan.set(previous) }
        }

        override fun end() {
            ended = true
        }

        override fun end(throwable: Throwable) {
            ended = true
            endedThrowable = throwable
        }
    }
}
