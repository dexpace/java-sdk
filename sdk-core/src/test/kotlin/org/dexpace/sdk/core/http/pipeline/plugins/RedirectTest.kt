/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.CallFinished
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.RedirectFollowed
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.FakeSlf4jLogger
import org.dexpace.sdk.core.internal.UrlResolver
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.event.Level
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.time.Duration
import java.util.EnumSet
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Exhaustive dual-driver (`send` and `sendAsync`) test suite for [Redirect], [RedirectContext],
 * [RedirectPredicate], and [UrlResolver].
 *
 * ## Dispositions of `RedirectStepTest` and `HttpRedirectOptionsBuilderTest`
 * - `stage is REDIRECT and final` -> dropped (legacy `Stage` enum retired; slot registration and
 *   class finality verified here and in `RedactedToStringTest`).
 * - `follows 301 with Location header on a GET request`, `follows 302 on GET`,
 *   `follows 307 on POST with replayable body`, `follows 308 on PUT with replayable body`,
 *   `does NOT follow 301 on POST by default`, `303 with follow303 false does not follow`,
 *   `307 with non-replayable body throws IllegalStateException`,
 *   `301 POST with non-replayable body throws IllegalStateException when POST is allowed`,
 *   `302 PUT with replayable body is followed when PUT is allowed`,
 *   `exception from recreateRedirectRequest closes current response before propagating`
 *   -> ported to `status x method x body matrix across both drivers`.
 * - `strips Authorization header on redirect`,
 *   `strips Cookie and Proxy-Authorization on a cross-origin redirect`,
 *   `retains Cookie on a same-origin redirect`,
 *   `strips Authorization even on same-origin redirect`
 *   -> ported to `credential hygiene across same-origin, trusted-origin, foreign, and origin-less hops`
 *   (cross-origin `Cookie` and `Proxy-Authorization` stripping now enforced by `SecretCheck`).
 * - `303 with follow303 true re-issues as GET and drops body`,
 *   `strips Cookie and Proxy-Authorization on a 303 cross-origin redirect`,
 *   `303 with follow303 preserves non-content non-auth headers verbatim`,
 *   `303 with follow303 strips mixed-case Content-Type and Content-Length`
 *   -> ported to `303 followed by follow303 or custom predicate re-issues as body-less GET`.
 * - `loop detection returns last response without infinite loop`,
 *   `loop detection returns response with body still open`
 *   -> ported to `loop detection returns current redirect response with body open`.
 * - `max hops returns the last redirect response without throwing`,
 *   `maxHops zero disables redirect following entirely`
 *   -> ported to `maxHops zero, N - 1, N, and N + 1 boundary behavior`.
 * - `missing Location header returns the redirect response unchanged`,
 *   `empty Location header returns the current response`
 *   -> ported to `missing and empty Location return unfollowed without consulting predicate`.
 * - `relative Location URL is resolved against current request URI`
 *   -> ported to `RFC 3986 relative Location resolution and absolute Location preservation`.
 * - `malformed Location URL returns current response without redirecting`,
 *   `Location header with invalid characters triggers IllegalArgumentException path`,
 *   `unresolvable relative Location is logged at WARN with its query dropped`,
 *   `unresolvable absolute Location is logged with its fragment token redacted`,
 *   `unresolvable Location the redactor parses is logged with its userinfo redacted`,
 *   `unresolvable scheme-relative Location is logged with its userinfo and query redacted`,
 *   `unresolvable Location the redactor parses keeps allow-listed query values in the log`,
 *   `Location with an unknown scheme is logged with its query dropped`,
 *   `Location is logged redacted when the request URL itself fails URI parsing`
 *   -> ported to `unresolvable and malformed Locations return unfollowed with redacted WARN logs`.
 * - `Location header with unsupported scheme triggers MalformedURLException path`
 *   -> ported to `target schemes follow only http and https`.
 * - `custom shouldRedirect predicate overrides the default`,
 *   `custom shouldRedirect predicate receives accurate condition`
 *   -> ported to `custom shouldRedirect predicate overrides default, inspects context, and closes on throw`.
 * - `200 response returns immediately without consulting predicate`,
 *   `404 status does not trigger redirect`,
 *   `300 multiple-choices is not auto-followed`,
 *   `304 not-modified is not auto-followed`
 *   -> ported to `non-redirect status codes return unfollowed without consulting predicate`.
 * - `userinfo in Location is stripped before reissue`,
 *   `stripping userinfo preserves percent-encoding in path and query`,
 *   `stripping userinfo preserves an IPv6 literal host with brackets, port, path, and query`,
 *   `IPv6 literal host without userinfo passes through with brackets preserved`
 *   -> ported to `host forms, userinfo stripping, IPv6 brackets, explicit ports, and percent-encoding`.
 * - `HTTPS to HTTP downgrade throws IllegalStateException by default`,
 *   `HTTPS to HTTP downgrade is followed when allowSchemeDowngrade is true`,
 *   `HTTP to HTTP redirect is unaffected by scheme downgrade policy`
 *   -> ported to `scheme downgrade rejects HTTPS to HTTP by default and logs WARN when opted in`.
 * - `prior response is closed before reissuing`
 *   -> ported to `prior 3xx response is closed before issuing follow-up hop`.
 * - `redirect hop computes from and target URLs correctly for redirect_from_url and redirect_target_url fields`
 *   -> ported to `followed hops emit RedirectFollowed event and structured log with redacted URLs`.
 * - `allowedMethods is a defensive copy decoupled from the caller's EnumSet`,
 *   `builder sets maxHops and leaves other fields at defaults`,
 *   `newBuilder round-trips scalar fields`
 *   -> ported to `builder defaults, validation, newBuilder round-trip, and unmodifiable allowedMethods`.
 * - `full pipeline integration with append and build follows redirect end-to-end`
 *   -> covered across every dual-driver pipeline test below.
 */
class RedirectTest {
    private enum class DriverMode {
        SYNC,
        ASYNC,
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @AfterTest
    fun tearDown() {
        executor.shutdownNow()
    }

    private fun forEachDriver(block: (DriverMode) -> Unit) {
        for (mode in DriverMode.entries) {
            block(mode)
        }
    }

    private fun newTransport(
        mode: DriverMode,
        canSendPredicate: (URL) -> Boolean = { true },
    ): FakeHttpTransport = FakeHttpTransport(asyncMode = mode == DriverMode.ASYNC, canSendPredicate = canSendPredicate)

    private fun execute(
        mode: DriverMode,
        pipeline: HttpPipeline,
        request: Request,
        options: RequestOptions = RequestOptions.EMPTY,
    ): Response =
        when (mode) {
            DriverMode.SYNC -> pipeline.send(request, options)
            DriverMode.ASYNC -> {
                try {
                    pipeline.sendAsync(request, options, executor).get(5, TimeUnit.SECONDS)
                } catch (e: ExecutionException) {
                    throw e.cause ?: e
                }
            }
        }

    private fun getRequest(
        url: String,
        headers: Headers = Headers.builder().build(),
    ): Request =
        Request.builder()
            .method(Method.GET)
            .url(url)
            .headers(headers)
            .build()

    private fun oneShotBody(payload: String = "one-shot"): RequestBody =
        object : RequestBody() {
            override fun mediaType(): MediaType = MediaType.parse("text/plain")

            override fun contentLength(): Long = payload.length.toLong()

            override fun isReplayable(): Boolean = false

            override fun writeTo(sink: BufferedSink) {
                sink.write(payload.toByteArray(Charsets.UTF_8))
            }
        }

    private fun redirectResponse(
        req: Request,
        status: Int,
        location: String?,
        headerName: HttpHeaderName = HttpHeaderName.LOCATION,
        body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("redirect"),
    ): Response {
        val headersBuilder = Headers.builder()
        if (location != null) {
            headersBuilder.addUnsafeNonAscii(headerName.caseSensitiveName, location)
        }
        return Response.builder()
            .request(req)
            .status(Status.fromCode(status))
            .protocol(Protocol.HTTP_1_1)
            .headers(headersBuilder.build())
            .body(body)
            .build()
    }

    private fun okResponse(
        req: Request,
        bodyText: String = "ok",
    ): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(CloseCountingResponseBody.ofText(bodyText))
            .build()

    // ----------------- 1. Status x Method x Body matrix -----------------

    private enum class BodyKind {
        ABSENT,
        REPLAYABLE,
        ONE_SHOT,
    }

    private enum class MatrixOutcome {
        FOLLOW_PRESERVE,
        FOLLOW_AS_GET,
        UNFOLLOWED,
        THROW_ONE_SHOT,
    }

    private data class MatrixRow(
        val status: Int,
        val method: Method,
        val bodyKind: BodyKind,
        val allowedMethods: Set<Method>,
        val follow303: Boolean,
        val outcome: MatrixOutcome,
    )

    @Test
    fun `status x method x body matrix across both drivers`() {
        val defaultAllowed = setOf(Method.GET, Method.HEAD)
        val allAllowed = EnumSet.allOf(Method::class.java)
        val rows =
            listOf(
                MatrixRow(301, Method.GET, BodyKind.ABSENT, defaultAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(302, Method.GET, BodyKind.ABSENT, defaultAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(301, Method.HEAD, BodyKind.ABSENT, defaultAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(302, Method.HEAD, BodyKind.ABSENT, defaultAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(307, Method.GET, BodyKind.ABSENT, defaultAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(308, Method.GET, BodyKind.ABSENT, defaultAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(301, Method.POST, BodyKind.REPLAYABLE, defaultAllowed, false, MatrixOutcome.UNFOLLOWED),
                MatrixRow(302, Method.POST, BodyKind.REPLAYABLE, defaultAllowed, false, MatrixOutcome.UNFOLLOWED),
                MatrixRow(307, Method.POST, BodyKind.REPLAYABLE, defaultAllowed, false, MatrixOutcome.UNFOLLOWED),
                MatrixRow(308, Method.PUT, BodyKind.REPLAYABLE, defaultAllowed, false, MatrixOutcome.UNFOLLOWED),
                MatrixRow(301, Method.POST, BodyKind.REPLAYABLE, allAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(302, Method.PUT, BodyKind.REPLAYABLE, allAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(307, Method.POST, BodyKind.REPLAYABLE, allAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(308, Method.PUT, BodyKind.REPLAYABLE, allAllowed, false, MatrixOutcome.FOLLOW_PRESERVE),
                MatrixRow(301, Method.POST, BodyKind.ONE_SHOT, allAllowed, false, MatrixOutcome.THROW_ONE_SHOT),
                MatrixRow(302, Method.POST, BodyKind.ONE_SHOT, allAllowed, false, MatrixOutcome.THROW_ONE_SHOT),
                MatrixRow(307, Method.POST, BodyKind.ONE_SHOT, allAllowed, false, MatrixOutcome.THROW_ONE_SHOT),
                MatrixRow(308, Method.PUT, BodyKind.ONE_SHOT, allAllowed, false, MatrixOutcome.THROW_ONE_SHOT),
                MatrixRow(303, Method.POST, BodyKind.REPLAYABLE, defaultAllowed, false, MatrixOutcome.UNFOLLOWED),
                MatrixRow(303, Method.POST, BodyKind.ONE_SHOT, defaultAllowed, true, MatrixOutcome.FOLLOW_AS_GET),
                MatrixRow(303, Method.PUT, BodyKind.REPLAYABLE, defaultAllowed, true, MatrixOutcome.FOLLOW_AS_GET),
                MatrixRow(303, Method.GET, BodyKind.ABSENT, defaultAllowed, true, MatrixOutcome.FOLLOW_AS_GET),
            )

        forEachDriver { mode ->
            for (row in rows) {
                runMatrixRow(mode, row)
            }
        }
    }

    private fun runMatrixRow(
        mode: DriverMode,
        row: MatrixRow,
    ) {
        val firstBody = CloseCountingResponseBody.ofText("3xx")
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ ->
                    redirectResponse(req, row.status, "https://api.example/target", body = firstBody)
                }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Redirect.builder()
                        .allowedMethods(row.allowedMethods)
                        .follow303(row.follow303)
                        .build(),
                )
                .build()
        val reqBuilder = Request.builder().method(row.method).url("https://api.example/start")
        when (row.bodyKind) {
            BodyKind.ABSENT -> Unit
            BodyKind.REPLAYABLE ->
                reqBuilder.body(
                    RequestBody.create("payload".toByteArray(Charsets.UTF_8), MediaType.parse("text/plain")),
                )
            BodyKind.ONE_SHOT -> reqBuilder.body(oneShotBody("payload"))
        }
        assertMatrixOutcome(mode, row, pipeline, transport, reqBuilder.build(), firstBody)
    }

    private fun assertMatrixOutcome(
        mode: DriverMode,
        row: MatrixRow,
        pipeline: HttpPipeline,
        transport: FakeHttpTransport,
        request: Request,
        firstBody: CloseCountingResponseBody,
    ) {
        when (row.outcome) {
            MatrixOutcome.FOLLOW_PRESERVE -> {
                val resp = execute(mode, pipeline, request)
                assertEquals(200, resp.status.code, "mode=$mode row=$row")
                assertEquals(2, transport.callCount, "mode=$mode row=$row")
                assertEquals(row.method, transport.requests[1].method, "mode=$mode row=$row")
                assertEquals(row.bodyKind != BodyKind.ABSENT, transport.requests[1].body != null, "mode=$mode row=$row")
                assertEquals(1, firstBody.closeCount, "prior 3xx must close: mode=$mode row=$row")
                resp.close()
            }
            MatrixOutcome.FOLLOW_AS_GET -> {
                val resp = execute(mode, pipeline, request)
                assertEquals(200, resp.status.code, "mode=$mode row=$row")
                assertEquals(2, transport.callCount, "mode=$mode row=$row")
                assertEquals(Method.GET, transport.requests[1].method, "mode=$mode row=$row")
                assertNull(transport.requests[1].body, "303 must drop body: mode=$mode row=$row")
                assertEquals(1, firstBody.closeCount, "prior 303 must close: mode=$mode row=$row")
                resp.close()
            }
            MatrixOutcome.UNFOLLOWED -> {
                val resp = execute(mode, pipeline, request)
                assertEquals(row.status, resp.status.code, "mode=$mode row=$row")
                assertEquals(1, transport.callCount, "mode=$mode row=$row")
                assertEquals(0, firstBody.closeCount, "unfollowed 3xx must remain open: mode=$mode row=$row")
                resp.close()
            }
            MatrixOutcome.THROW_ONE_SHOT -> {
                val err =
                    assertFailsWith<IllegalStateException>("mode=$mode row=$row") {
                        execute(mode, pipeline, request)
                    }
                assertTrue(
                    err.message.orEmpty().contains("replayable", ignoreCase = true),
                    "error must name replayability: ${err.message}",
                )
                assertEquals(1, transport.callCount, "must not re-send non-replayable body: mode=$mode row=$row")
                assertEquals(1, firstBody.closeCount, "3xx must close on throw: mode=$mode row=$row")
            }
        }
    }

    // ----------------- 2. 303 via follow303 OR custom predicate (#246, REDIR-5) -----------------

    @Test
    fun `303 followed by follow303 or custom predicate re-issues as body-less GET`() {
        forEachDriver { mode ->
            // The same-origin target holds REDIR-7's own strip: a cross-origin hop also loses
            // Authorization to the secret check (REDIR-9), which would hide a 303 rebuild keeping it.
            for ((viaPredicate, target) in listOf(false, true).flatMap { p -> TARGETS_303.map { p to it } }) {
                val sameOrigin = target.startsWith("https://api.example/")
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 303, target) }
                        .enqueueSync { req, _ -> okResponse(req) }
                val redirectBuilder = Redirect.builder()
                if (viaPredicate) {
                    redirectBuilder.follow303(false).shouldRedirect { true }
                } else {
                    redirectBuilder.follow303(true)
                }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .install(redirectBuilder.build())
                        .build()

                val request =
                    Request.builder()
                        .method(Method.POST)
                        .url("https://api.example/submit")
                        .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer secret")
                        .addHeader(HttpHeaderName.COOKIE, "sid=secret")
                        .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic proxy")
                        .addHeader("cOnTeNt-TyPe", "application/json")
                        .addHeader("Content-Length", "11")
                        .addHeader("Content-Encoding", "gzip")
                        .addHeader("X-Trace-Id", "trace-123")
                        .body(
                            RequestBody.create(
                                "{\"ok\":true}".toByteArray(Charsets.UTF_8),
                                MediaType.parse("application/json"),
                            ),
                        )
                        .build()

                val resp = execute(mode, pipeline, request)
                val row = "mode=$mode viaPredicate=$viaPredicate target=$target"
                assertEquals(200, resp.status.code, row)
                assertEquals(2, transport.callCount)
                val second = transport.requests[1]
                assertEquals(Method.GET, second.method, "303 must always become GET ($row)")
                assertNull(second.body, "303 must drop body ($row)")
                assertNull(second.headers.get(HttpHeaderName.AUTHORIZATION), "REDIR-7 ($row)")
                if (sameOrigin) {
                    assertEquals("sid=secret", second.headers.get(HttpHeaderName.COOKIE), "REDIR-10 ($row)")
                    assertEquals("Basic proxy", second.headers.get(HttpHeaderName.PROXY_AUTHORIZATION), row)
                } else {
                    assertNull(second.headers.get(HttpHeaderName.COOKIE), "cross-origin Cookie stripped by SecretCheck")
                    assertNull(second.headers.get(HttpHeaderName.PROXY_AUTHORIZATION), row)
                }
                assertNull(second.headers.get("Content-Type"))
                assertNull(second.headers.get("Content-Length"))
                assertNull(second.headers.get("Content-Encoding"))
                assertEquals("trace-123", second.headers.get("X-Trace-Id"), "non-content non-auth headers preserved")
                resp.close()
            }
        }
    }

    @Test
    fun `an earlier hop's abort hook stays silent when a later hop is aborted`() {
        // CALL-7: an attempt's abort hooks stay live only until the next attempt starts, and each
        // hop starts at attempt 1, where Retry clears none.
        val earlierHookRuns = AtomicInteger(0)
        val transport =
            FakeHttpTransport()
                .enqueueSync { req, call ->
                    call.onAbort { earlierHookRuns.incrementAndGet() }
                    redirectResponse(req, 302, "https://api.example/hop2")
                }
                .enqueueSync { req, call ->
                    call.sleep(Duration.ofSeconds(10))
                    okResponse(req)
                }
        val pipeline = HttpPipeline.builder(transport).build()
        val request = Request.builder().get().url("https://api.example/hop1").build()
        val options = RequestOptions.builder().timeout(Duration.ofMillis(300)).build()
        assertFailsWith<DeadlineExceededException> { pipeline.send(request, options) }
        assertEquals(2, transport.callCount)
        assertEquals(0, earlierHookRuns.get(), "hop 1's hook must not fire when the deadline aborts hop 2")
    }

    // ----------------- 3. Credential hygiene & Origin rules (SD-40, SD-46, REDIR-7..10) -----------------

    @Test
    fun `credential hygiene across same-origin, trusted-origin, foreign, and origin-less hops`() {
        forEachDriver { mode ->
            assertSameOriginHygiene(mode)
            assertUntrustedCrossOriginHygiene(mode)
            assertTrustOriginHygiene(mode)
            assertMultiHopOriginFlags(mode)
            assertOriginLessNonAsciiHygiene(mode)
            assertLookalikeHostIsCrossOrigin(mode)
        }
    }

    private fun assertSameOriginHygiene(mode: DriverMode) {
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://API.EXAMPLE:443/v2") }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline = HttpPipeline.builder(transport).install(Redirect.builder().build()).build()
        val req =
            Request.builder()
                .get()
                .url("https://api.example/v1")
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer tok")
                .addHeader(HttpHeaderName.COOKIE, "sid=abc")
                .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic px")
                .build()
        execute(mode, pipeline, req).close()
        val second = transport.requests[1]
        assertNull(second.headers.get(HttpHeaderName.AUTHORIZATION), "REDIR-7 strips Authorization same-origin")
        assertEquals("sid=abc", second.headers.get(HttpHeaderName.COOKIE), "REDIR-10 keeps Cookie same-origin")
        assertEquals("Basic px", second.headers.get(HttpHeaderName.PROXY_AUTHORIZATION))
    }

    private fun assertUntrustedCrossOriginHygiene(mode: DriverMode) {
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://other.example/v2") }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .secretHeader(HttpHeaderName.fromString("X-Api-Key"))
                .install(Redirect.builder().build())
                .build()
        val req =
            Request.builder()
                .get()
                .url("https://api.example/v1")
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer tok")
                .addHeader(HttpHeaderName.COOKIE, "sid=abc")
                .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic px")
                .addHeader("X-Api-Key", "k-secret")
                .addHeader("Accept", "application/json")
                .build()
        execute(mode, pipeline, req).close()
        val second = transport.requests[1]
        assertNull(second.headers.get(HttpHeaderName.AUTHORIZATION))
        assertNull(second.headers.get(HttpHeaderName.COOKIE))
        assertNull(second.headers.get(HttpHeaderName.PROXY_AUTHORIZATION))
        assertNull(second.headers.get("X-Api-Key"))
        assertEquals("application/json", second.headers.get("Accept"))
    }

    private fun assertTrustOriginHygiene(mode: DriverMode) {
        val observedCrossOrigin = mutableListOf<Boolean>()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://partner.example/v2") }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .trustOrigin("https://partner.example")
                .install(
                    Redirect.builder()
                        .shouldRedirect { ctx ->
                            observedCrossOrigin += ctx.isCrossOrigin
                            true
                        }
                        .build(),
                )
                .build()
        val req =
            Request.builder()
                .get()
                .url("https://api.example/v1")
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer tok")
                .addHeader(HttpHeaderName.COOKIE, "sid=abc")
                .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic px")
                .build()
        execute(mode, pipeline, req).close()
        assertEquals(listOf(false), observedCrossOrigin)
        val second = transport.requests[1]
        assertNull(second.headers.get(HttpHeaderName.AUTHORIZATION), "REDIR-7 always strips Authorization")
        assertEquals("sid=abc", second.headers.get(HttpHeaderName.COOKIE), "SD-46 keeps Cookie on trustOrigin")
        assertEquals("Basic px", second.headers.get(HttpHeaderName.PROXY_AUTHORIZATION))
    }

    private fun assertMultiHopOriginFlags(mode: DriverMode) {
        val flags = mutableListOf<Boolean>()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://foreign.example/1") }
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://foreign.example/2") }
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/back") }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Redirect.builder()
                        .maxHops(4)
                        .shouldRedirect { ctx ->
                            flags += ctx.isCrossOrigin
                            true
                        }
                        .build(),
                )
                .build()
        execute(mode, pipeline, getRequest("https://api.example/start")).close()
        assertEquals(listOf(true, true, false), flags, "A->B cross, B->B stays cross, B->A trusted again")
    }

    private fun assertOriginLessNonAsciiHygiene(mode: DriverMode) {
        val flags = mutableListOf<Boolean>()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://b\u00FCcher.example/next") }
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://b\u00FCcher.example:443/port") }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Redirect.builder()
                        .shouldRedirect { ctx ->
                            flags += ctx.isCrossOrigin
                            true
                        }
                        .build(),
                )
                .build()
        val req =
            Request.builder()
                .get()
                .url("https://b\u00FCcher.example/start")
                .addHeader(HttpHeaderName.COOKIE, "sid=idn")
                .build()
        execute(mode, pipeline, req).close()
        assertEquals(listOf(false, true), flags)
        assertEquals("sid=idn", transport.requests[1].headers.get(HttpHeaderName.COOKIE))
        assertNull(transport.requests[2].headers.get(HttpHeaderName.COOKIE))
    }

    private fun assertLookalikeHostIsCrossOrigin(mode: DriverMode) {
        val flags = mutableListOf<Boolean>()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://\u0131bm.example/next") }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Redirect.builder()
                        .shouldRedirect { ctx ->
                            flags += ctx.isCrossOrigin
                            true
                        }
                        .build(),
                )
                .build()
        val req =
            Request.builder()
                .get()
                .url("https://ibm.example/start")
                .addHeader(HttpHeaderName.COOKIE, "sid=ibm")
                .build()
        execute(mode, pipeline, req).close()
        assertEquals(listOf(true), flags)
        assertNull(transport.requests[1].headers.get(HttpHeaderName.COOKIE))
    }

    // ----------------- 4. Host forms, userinfo stripping, IPv6, percent-encoding (REDIR-12, 13) -----------------

    @Test
    fun `host forms, userinfo stripping, IPv6 brackets, explicit ports, and percent-encoding`() {
        val cases =
            listOf(
                "https://user:pass@api.example/v2" to "https://api.example/v2",
                "https://bob@corp.example:secret@api.example/v2" to "https://api.example/v2",
                "https://user:pass@127.0.0.1:8443/v2" to "https://127.0.0.1:8443/v2",
                "https://user:pass@[::1]:8443/a%2Fb?k=1%262#frag" to "https://[::1]:8443/a%2Fb?k=1%262#frag",
                "https://[::1]/plain%20path?x=a%2Fb" to "https://[::1]/plain%20path?x=a%2Fb",
                "https://user:pass@api.example/a%2Fb?k=1%262" to "https://api.example/a%2Fb?k=1%262",
            )
        forEachDriver { mode ->
            for ((location, expected) in cases) {
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, location) }
                        .enqueueSync { req, _ -> okResponse(req) }
                val pipeline = HttpPipeline.builder(transport).install(Redirect.builder().build()).build()
                execute(mode, pipeline, getRequest("https://api.example/v1")).close()
                assertEquals(2, transport.callCount, "mode=$mode location=$location")
                assertEquals(expected, transport.requests[1].url.toExternalForm(), "mode=$mode location=$location")
                assertNull(transport.requests[1].url.userInfo)
            }
        }
    }

    // ----------------- 5. Target schemes: http/https only (REDIR-31, #245) -----------------

    @Test
    fun `target schemes follow only http and https`() {
        val blockedSchemes =
            listOf(
                "file:///etc/hosts?api_key=SECRET",
                "ftp://files.example/pub?api_key=SECRET",
                "jar:file:///tmp/app.jar!/entry?api_key=SECRET",
                "mailto:user@example.com?subject=SECRET",
                "fake-scheme://api.example/path?api_key=SECRET",
            )
        forEachDriver { mode ->
            // http and https are followed (with allowSchemeDowngrade=true for https->http)
            for (target in listOf("https://api.example/ok", "http://api.example/ok")) {
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, target) }
                        .enqueueSync { req, _ -> okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .install(Redirect.builder().allowSchemeDowngrade(true).build())
                        .build()
                val resp = execute(mode, pipeline, getRequest("https://api.example/start"))
                assertEquals(200, resp.status.code, "mode=$mode target=$target")
                assertEquals(2, transport.callCount)
                resp.close()
            }

            // Non-http(s) schemes are returned unfollowed, open, with redacted WARN log
            for (blocked in blockedSchemes) {
                val fakeLogger = FakeSlf4jLogger()
                val body = CloseCountingResponseBody.ofText("blocked")
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, blocked, body = body) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .install(Redirect.builder().logger(ClientLogger.forTesting(fakeLogger)).build())
                        .build()
                val resp = execute(mode, pipeline, getRequest("https://api.example/start"))
                assertEquals(302, resp.status.code, "mode=$mode blocked=$blocked")
                assertEquals(1, transport.callCount, "must not follow non-http(s): mode=$mode blocked=$blocked")
                assertEquals(0, body.closeCount, "unfollowed 302 must remain open")
                val record = fakeLogger.records.single()
                assertEquals(Level.WARN, record.level)
                assertFalse(record.toString().contains("SECRET"), "WARN record leaked SECRET for $blocked: $record")
                resp.close()
            }
        }
    }

    // ----------------- 6. RFC 3986 relative resolution & absolute preservation (SD-59, REDIR-14) -----------------

    @Test
    fun `RFC 3986 relative Location resolution and absolute Location preservation`() {
        val base = "https://api.example/v1/items?page=1"
        val cases =
            listOf(
                "?page=2" to "https://api.example/v1/items?page=2",
                "/v1/../v2" to "https://api.example/v2",
                "../../../x" to "https://api.example/x",
                "//api.example/a/./b/../c" to "https://api.example/a/c",
                "sub/item" to "https://api.example/v1/sub/item",
                // Absolute URL keeps dot segments as written (REDIR-14 / SD-59)
                "https://api.example/v1/../v2" to "https://api.example/v1/../v2",
            )
        forEachDriver { mode ->
            for ((location, expected) in cases) {
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, location) }
                        .enqueueSync { req, _ -> okResponse(req) }
                val pipeline = HttpPipeline.builder(transport).install(Redirect.builder().build()).build()
                val resp = execute(mode, pipeline, getRequest(base))
                assertEquals(200, resp.status.code, "mode=$mode location=$location")
                assertEquals(2, transport.callCount)
                assertEquals(expected, transport.requests[1].url.toExternalForm(), "mode=$mode location=$location")
                resp.close()
            }
        }
    }

    @Test
    fun `UrlResolver resolves RFC 3986 section 5_4 normal and abnormal examples`() {
        val rfcBase = URL("http://a/b/c/d;p?q")
        val rfcCases =
            listOf(
                "g" to "http://a/b/c/g",
                "./g" to "http://a/b/c/g",
                "g/" to "http://a/b/c/g/",
                "/g" to "http://a/g",
                "//g" to "http://g",
                "?y" to "http://a/b/c/d;p?y",
                "g?y" to "http://a/b/c/g?y",
                "#s" to "http://a/b/c/d;p?q#s",
                "g#s" to "http://a/b/c/g#s",
                "g?y#s" to "http://a/b/c/g?y#s",
                ";x" to "http://a/b/c/;x",
                "g;x" to "http://a/b/c/g;x",
                "g;x?y#s" to "http://a/b/c/g;x?y#s",
                "" to "http://a/b/c/d;p?q",
                "." to "http://a/b/c/",
                "./" to "http://a/b/c/",
                ".." to "http://a/b/",
                "../" to "http://a/b/",
                "../g" to "http://a/b/g",
                "../.." to "http://a/",
                "../../" to "http://a/",
                "../../g" to "http://a/g",
                "../../../g" to "http://a/g",
                "../../../../g" to "http://a/g",
                "/./g" to "http://a/g",
                "/../g" to "http://a/g",
                "g." to "http://a/b/c/g.",
                ".g" to "http://a/b/c/.g",
                "g.." to "http://a/b/c/g..",
                "..g" to "http://a/b/c/..g",
                "./../g" to "http://a/b/g",
                "./g/." to "http://a/b/c/g/",
                "g/./h" to "http://a/b/c/g/h",
                "g/../h" to "http://a/b/c/h",
                "g;x=1/./y" to "http://a/b/c/g;x=1/y",
                "g;x=1/../y" to "http://a/b/c/y",
                "g?y/./x" to "http://a/b/c/g?y/./x",
                "g?y/../x" to "http://a/b/c/g?y/../x",
                "g#s/./x" to "http://a/b/c/g#s/./x",
                "g#s/../x" to "http://a/b/c/g#s/../x",
            )
        for ((ref, expected) in rfcCases) {
            val resolved = UrlResolver.resolveReference(rfcBase, ref)
            assertNotNull(resolved, "expected RFC 3986 resolution for '$ref'")
            assertEquals(expected, resolved.toExternalForm(), "RFC 3986 §5.4 mismatch for '$ref'")
        }
    }

    // ----------------- 7. Unresolvable Locations + redacted WARN logs (SD-59, REDIR-18, 28) -----------------

    @Test
    fun `unresolvable and malformed Locations return unfollowed with redacted WARN logs`() {
        val unresolvableLocations =
            listOf(
                "http://h:x/p?api_key=SECRET",
                "::not a url::?api_key=SECRET",
                "/a b?api_key=SECRET",
                "https://B\\@A/?api_key=SECRET",
                "//?api_key=SECRET",
                "///h/p?api_key=SECRET",
                "////h/p?api_key=SECRET",
                "http://api.example:0/?api_key=SECRET",
                "http://api.example:65536/?api_key=SECRET",
                "http://my_host/?api_key=SECRET",
            )

        forEachDriver { mode ->
            for (loc in unresolvableLocations) {
                assertUnresolvableLocationLoggedRedacted(mode, loc)
            }
            assertAcceptedByTransportCanSend(mode)
            assertSpecificRedactionPatterns(mode)
        }
    }

    private fun assertUnresolvableLocationLoggedRedacted(
        mode: DriverMode,
        loc: String,
    ) {
        val fakeLogger = FakeSlf4jLogger()
        val body = CloseCountingResponseBody.ofText("bad-loc")
        val predicateCalled = AtomicBoolean(false)
        val transport =
            newTransport(mode, canSendPredicate = { it.host != "my_host" })
                .enqueueSync { req, _ -> redirectResponse(req, 302, loc, body = body) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Redirect.builder()
                        .logger(ClientLogger.forTesting(fakeLogger))
                        .shouldRedirect {
                            predicateCalled.set(true)
                            true
                        }
                        .build(),
                )
                .build()

        val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
        assertEquals(302, resp.status.code, "mode=$mode loc=$loc")
        assertEquals(1, transport.callCount, "must not follow unresolvable: mode=$mode loc=$loc")
        assertEquals(0, body.closeCount, "unfollowed 302 must remain open: mode=$mode loc=$loc")
        assertFalse(predicateCalled.get(), "REDIR-21 must not consult predicate on unresolvable loc=$loc")

        val record = fakeLogger.records.single()
        assertEquals(Level.WARN, record.level, "mode=$mode loc=$loc")
        val rawField = record.keyValues.single { it.key == "location.raw" }.value.toString()
        assertFalse(rawField.contains("SECRET"), "WARN location.raw leaked SECRET for loc=$loc: $rawField")
        resp.close()
    }

    private fun assertAcceptedByTransportCanSend(mode: DriverMode) {
        val transport =
            newTransport(mode, canSendPredicate = { true })
                .enqueueSync { req, _ -> redirectResponse(req, 302, "http://my_host/ok") }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Redirect.builder().allowSchemeDowngrade(true).build())
                .build()
        val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
        assertEquals(200, resp.status.code, "mode=$mode")
        assertEquals(2, transport.callCount)
        assertEquals("http://my_host/ok", transport.requests[1].url.toExternalForm())
        resp.close()
    }

    private fun assertSpecificRedactionPatterns(mode: DriverMode) {
        val redactionCases =
            listOf(
                Triple("https://api.example/v1", "/a b?api_key=SECRET", "/a b?***"),
                Triple(
                    "https://api.example/v1",
                    "https://api.example/with space#access_token=SECRET",
                    "https://api.example/with space#access_token=***",
                ),
                Triple(
                    "https://api.example/v1",
                    "https://user:SECRET@api.example/with space",
                    "https://***:***@api.example/with space",
                ),
                Triple(
                    "https://api.example/v1",
                    "//user:SECRET@h.example/a b?api_key=SECRET",
                    "//***:***@h.example/a b?api_key=***",
                ),
                Triple(
                    "https://api.example/v1",
                    "https://api.example/with space?api-version=2024-01-01&api_key=SECRET",
                    "https://api.example/with space?api-version=2024-01-01&api_key=***",
                ),
                Triple("https://api.example/v 1/page", "next?api_key=SECRET", "next?***"),
            )
        for ((baseUrl, rawLoc, expectedField) in redactionCases) {
            val fakeLogger = FakeSlf4jLogger()
            val transport =
                newTransport(mode)
                    .enqueueSync { req, _ -> redirectResponse(req, 302, rawLoc) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Redirect.builder().logger(ClientLogger.forTesting(fakeLogger)).build())
                    .build()
            execute(mode, pipeline, getRequest(baseUrl)).close()
            val record = fakeLogger.records.single()
            assertEquals(Level.WARN, record.level)
            assertEquals(expectedField, record.keyValues.single { it.key == "location.raw" }.value)
        }
    }

    // ----------------- 8. SD-42 / TRUST-7 / PIPE-14: hop built from Redirect's own input -----------------

    @Test
    fun `hop and relative Location build from Redirect input rather than ATTEMPT-rewritten wire request`() {
        forEachDriver { mode ->
            // (a) SD-42 deciding input: ATTEMPT hook prefixes path with /v2; /x -> /v2/x -> Location: y -> /v2/y
            run {
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, "y") }
                        .enqueueSync { req, _ -> okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .install(Redirect.builder().build())
                        .onRequest(Position.ATTEMPT) { req, _ ->
                            val prefixed = URL(req.url.protocol, req.url.host, req.url.port, "/v2${req.url.file}")
                            req.newBuilder().url(prefixed).build()
                        }
                        .build()
                val resp = execute(mode, pipeline, getRequest("https://api.example/x"))
                assertEquals(200, resp.status.code, "mode=$mode")
                assertEquals(2, transport.callCount)
                assertEquals("https://api.example/v2/x", transport.requests[0].url.toExternalForm())
                assertEquals("https://api.example/v2/y", transport.requests[1].url.toExternalForm())
                resp.close()
            }

            // (b) ATTEMPT-hook query & header added on hop 0 must NOT carry into hop 1
            run {
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/hop2") }
                        .enqueueSync { req, _ -> okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .onRequest(Position.CALL) { req, _ ->
                            req.newBuilder().addHeader("X-From-Call", "kept").build()
                        }
                        .install(Redirect.builder().build())
                        .onRequest(Position.ATTEMPT) { req, call ->
                            if (call.hop == 0) {
                                req.newBuilder()
                                    .url("${req.url}?attempt_only=secret")
                                    .addHeader("X-Attempt-Only", "hop0-only")
                                    .build()
                            } else {
                                req
                            }
                        }
                        .build()
                val resp = execute(mode, pipeline, getRequest("https://api.example/hop1"))
                assertEquals(200, resp.status.code, "mode=$mode")
                assertEquals(2, transport.callCount)
                assertEquals("https://api.example/hop1?attempt_only=secret", transport.requests[0].url.toExternalForm())
                assertEquals("hop0-only", transport.requests[0].headers.get("X-Attempt-Only"))
                assertEquals("kept", transport.requests[1].headers.get("X-From-Call"), "CALL hook header persists")
                assertNull(transport.requests[1].headers.get("X-Attempt-Only"), "ATTEMPT hook header must not leak")
                assertEquals("https://api.example/hop2", transport.requests[1].url.toExternalForm())
                resp.close()
            }
        }
    }

    // ----------------- 9. Missing/empty Location & non-redirect statuses (REDIR-1, 2, 19, 21) -----------------

    @Test
    fun `missing and empty Location return unfollowed without consulting predicate`() {
        forEachDriver { mode ->
            for (loc in listOf<String?>(null, "")) {
                val count = AtomicInteger(0)
                val body = CloseCountingResponseBody.ofText("no-loc")
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, loc, body = body) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .install(
                            Redirect.builder()
                                .shouldRedirect {
                                    count.incrementAndGet()
                                    true
                                }
                                .build(),
                        )
                        .build()
                val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
                assertEquals(302, resp.status.code)
                assertEquals(0, count.get(), "REDIR-21: predicate not called when Location is '$loc'")
                assertEquals(0, body.closeCount)
                resp.close()
            }
        }
    }

    @Test
    fun `non-redirect status codes return unfollowed without consulting predicate`() {
        forEachDriver { mode ->
            for (code in listOf(200, 300, 304, 305, 404, 500)) {
                val count = AtomicInteger(0)
                val body = CloseCountingResponseBody.ofText("body")
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, code, "https://api.example/other", body = body) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .remove(Retry.ID)
                        .install(
                            Redirect.builder()
                                .shouldRedirect {
                                    count.incrementAndGet()
                                    true
                                }
                                .build(),
                        )
                        .build()
                val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
                assertEquals(code, resp.status.code, "mode=$mode code=$code")
                assertEquals(1, transport.callCount)
                assertEquals(0, count.get(), "predicate must not run on non-redirect status $code")
                assertEquals(0, body.closeCount)
                resp.close()
            }
        }
    }

    // ----------------- 10. maxHops boundaries (REDIR-17) -----------------

    @Test
    fun `maxHops zero, N - 1, N, and N + 1 boundary behavior`() {
        forEachDriver { mode ->
            assertMaxHopsZeroDisabled(mode)
            for (redirects in listOf(1, 2, 3)) {
                assertMaxHopsBoundary(mode, redirects)
            }
        }
    }

    private fun assertMaxHopsZeroDisabled(mode: DriverMode) {
        val count = AtomicInteger(0)
        val body = CloseCountingResponseBody.ofText("302")
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/next", body = body) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Redirect.builder()
                        .maxHops(0)
                        .shouldRedirect {
                            count.incrementAndGet()
                            true
                        }
                        .build(),
                )
                .build()
        val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
        assertEquals(302, resp.status.code)
        assertEquals(1, transport.callCount)
        assertEquals(0, count.get())
        assertEquals(0, body.closeCount)
        resp.close()
    }

    private fun assertMaxHopsBoundary(
        mode: DriverMode,
        redirects: Int,
    ) {
        val bodies = List(redirects + 1) { CloseCountingResponseBody.ofText("b$it") }
        val transport = newTransport(mode)
        for (i in 0 until redirects) {
            transport.enqueueSync { req, _ ->
                redirectResponse(req, 302, "https://api.example/hop${i + 1}", body = bodies[i])
            }
        }
        transport.enqueueSync { req, _ ->
            Response.builder()
                .request(req)
                .status(Status.OK)
                .protocol(Protocol.HTTP_1_1)
                .body(bodies[redirects])
                .build()
        }
        val pipeline = HttpPipeline.builder(transport).install(Redirect.builder().maxHops(2).build()).build()
        val resp = execute(mode, pipeline, getRequest("https://api.example/hop0"))
        if (redirects <= 2) {
            assertEquals(200, resp.status.code, "mode=$mode redirects=$redirects")
            assertEquals(redirects + 1, transport.callCount)
            for (i in 0 until redirects) {
                assertEquals(1, bodies[i].closeCount)
            }
            assertEquals(0, bodies[redirects].closeCount)
        } else {
            assertEquals(302, resp.status.code, "N+1 returns final 3xx unfollowed: mode=$mode")
            assertEquals(3, transport.callCount)
            assertEquals(1, bodies[0].closeCount)
            assertEquals(1, bodies[1].closeCount)
            assertEquals(0, bodies[2].closeCount, "final unfollowed 302 must remain open")
        }
        resp.close()
    }

    // ----------------- 11. Loop detection (REDIR-16) -----------------

    @Test
    fun `loop detection returns current redirect response with body open`() {
        forEachDriver { mode ->
            val fakeLogger = FakeSlf4jLogger()
            val firstBody = CloseCountingResponseBody.ofText("hop1")
            val loopBody = CloseCountingResponseBody.ofText("loop")
            val transport =
                newTransport(mode)
                    .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/b", body = firstBody) }
                    .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/a", body = loopBody) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Redirect.builder().logger(ClientLogger.forTesting(fakeLogger)).build())
                    .build()

            val resp = execute(mode, pipeline, getRequest("https://api.example/a"))
            assertEquals(302, resp.status.code)
            assertEquals(2, transport.callCount)
            assertEquals(1, firstBody.closeCount)
            assertEquals(0, loopBody.closeCount, "loop response must be returned open")
            assertTrue(
                fakeLogger.records.any { r ->
                    r.level == Level.WARN &&
                        r.keyValues.any { it.key == "url.repeat" && it.value == "https://api.example/a" }
                },
            )
            resp.close()
        }
    }

    @Test
    fun `looped scheme downgrade with allowSchemeDowngrade does not log downgrade`() {
        forEachDriver { mode ->
            val fakeLogger = FakeSlf4jLogger()
            val transport =
                newTransport(mode)
                    .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/secure") }
                    .enqueueSync { req, _ -> redirectResponse(req, 302, "http://api.example/start") }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Redirect.builder()
                            .allowSchemeDowngrade(true)
                            .logger(ClientLogger.forTesting(fakeLogger))
                            .build(),
                    )
                    .build()
            val resp = execute(mode, pipeline, getRequest("http://api.example/start"))
            assertEquals(302, resp.status.code)
            assertEquals(2, transport.callCount)
            val events = fakeLogger.records.flatMap { it.keyValues }.filter { it.key == "event" }.map { it.value }
            assertTrue("http.redirect.loop_detected" in events)
            assertFalse("http.redirect.scheme_downgrade" in events)
            resp.close()
        }
    }

    // ----------------- 12. Predicate context & throw cleanup (#282, REDIR-20, 22) -----------------

    @Test
    fun `custom shouldRedirect predicate overrides default, inspects context, and closes on throw`() {
        forEachDriver { mode ->
            assertPredicateDeclinesRedirect(mode)
            assertPredicateInspectsContext(mode)
            assertThrowingPredicateClosesResponse(mode)
        }
    }

    private fun assertPredicateDeclinesRedirect(mode: DriverMode) {
        val body = CloseCountingResponseBody.ofText("declined")
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/v2", body = body) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Redirect.builder().shouldRedirect { false }.build())
                .build()
        val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
        assertEquals(302, resp.status.code)
        assertEquals(1, transport.callCount)
        assertEquals(0, body.closeCount)
        resp.close()
    }

    private fun assertPredicateInspectsContext(mode: DriverMode) {
        val contexts = mutableListOf<Triple<String, Int, Boolean>>()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://u:p@api.example/hop1") }
                .enqueueSync { req, _ -> redirectResponse(req, 301, "https://foreign.example/hop2") }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Redirect.builder()
                        .shouldRedirect { ctx ->
                            contexts += Triple(ctx.location.toExternalForm(), ctx.call.hop, ctx.isCrossOrigin)
                            assertTrue(ctx.call.id > 0L)
                            val expectedReq =
                                if (ctx.call.hop == 0) {
                                    "https://api.example/hop0"
                                } else {
                                    "https://api.example/hop1"
                                }
                            assertEquals(expectedReq, ctx.request.url.toExternalForm())
                            true
                        }
                        .build(),
                )
                .build()
        execute(mode, pipeline, getRequest("https://api.example/hop0")).close()
        assertEquals(
            listOf(
                Triple("https://api.example/hop1", 0, false),
                Triple("https://foreign.example/hop2", 1, true),
            ),
            contexts,
        )
    }

    private fun assertThrowingPredicateClosesResponse(mode: DriverMode) {
        val body = CloseCountingResponseBody.ofText("boom")
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/next", body = body) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Redirect.builder()
                        .shouldRedirect { throw IllegalArgumentException("predicate boom") }
                        .build(),
                )
                .build()
        val err =
            assertFailsWith<IllegalArgumentException> {
                execute(mode, pipeline, getRequest("https://api.example/v1"))
            }
        assertEquals("predicate boom", err.message)
        assertEquals(1, body.closeCount, "3xx must be closed when predicate throws")
    }

    // ----------------- 13. Scheme downgrade (REDIR-15, REDIR-22) -----------------

    @Test
    fun `scheme downgrade rejects HTTPS to HTTP by default and logs WARN when opted in`() {
        forEachDriver { mode ->
            // Default rejects HTTPS -> HTTP and closes 3xx
            run {
                val body = CloseCountingResponseBody.ofText("downgrade")
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, "http://api.example/plain", body = body) }
                val pipeline = HttpPipeline.builder(transport).install(Redirect.builder().build()).build()
                assertFailsWith<IllegalStateException> {
                    execute(mode, pipeline, getRequest("https://api.example/secure"))
                }
                assertEquals(1, transport.callCount)
                assertEquals(1, body.closeCount)
            }

            // Opt-in follows HTTPS -> HTTP and logs WARN with redacted URLs
            run {
                val fakeLogger = FakeSlf4jLogger()
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, "http://api.example/plain?token=SECRET") }
                        .enqueueSync { req, _ -> okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .install(
                            Redirect.builder()
                                .allowSchemeDowngrade(true)
                                .logger(ClientLogger.forTesting(fakeLogger))
                                .build(),
                        )
                        .build()
                val resp = execute(mode, pipeline, getRequest("https://api.example/secure?api_key=SECRET"))
                assertEquals(200, resp.status.code)
                assertEquals(2, transport.callCount)
                val warn = fakeLogger.records.single { it.level == Level.WARN }
                assertFalse(warn.toString().contains("SECRET"))
                resp.close()
            }

            // HTTP -> HTTP unaffected
            run {
                val transport =
                    newTransport(mode)
                        .enqueueSync { req, _ -> redirectResponse(req, 302, "http://api.example/b") }
                        .enqueueSync { req, _ -> okResponse(req) }
                val pipeline = HttpPipeline.builder(transport).install(Redirect.builder().build()).build()
                val resp = execute(mode, pipeline, getRequest("http://api.example/a"))
                assertEquals(200, resp.status.code)
                assertEquals(2, transport.callCount)
                resp.close()
            }
        }
    }

    // ----------------- 14. Prior close order, custom header, events & logs (REDIR-22, 27, 28, 30) -----------------

    @Test
    fun `prior 3xx response is closed before issuing follow-up hop`() {
        forEachDriver { mode ->
            val firstBody = CloseCountingResponseBody.ofText("first")
            val closedBeforeSecond = AtomicBoolean(false)
            val transport =
                newTransport(mode)
                    .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/v2", body = firstBody) }
                    .enqueueSync { req, _ ->
                        closedBeforeSecond.set(firstBody.closeCount == 1)
                        okResponse(req)
                    }
            val pipeline = HttpPipeline.builder(transport).install(Redirect.builder().build()).build()
            execute(mode, pipeline, getRequest("https://api.example/v1")).close()
            assertTrue(closedBeforeSecond.get(), "prior 3xx must be closed before hop 1 dispatches")
        }
    }

    @Test
    fun `followed hops emit RedirectFollowed event and structured log with redacted URLs`() {
        forEachDriver { mode ->
            val fakeLogger = FakeSlf4jLogger()
            val followedEvents = mutableListOf<RedirectFollowed>()
            val customHeader = HttpHeaderName.fromString("X-Redirect-To")
            val transport =
                newTransport(mode)
                    .enqueueSync { req, _ ->
                        redirectResponse(
                            req,
                            302,
                            "https://other.example/next?secret=HIDDEN",
                            headerName = customHeader,
                        )
                    }
                    .enqueueSync { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .eventSink(redirectFollowedSink(followedEvents))
                    .install(
                        Redirect.builder()
                            .locationHeader(customHeader)
                            .logger(ClientLogger.forTesting(fakeLogger))
                            .build(),
                    )
                    .build()
            val req =
                Request.builder()
                    .get()
                    .url("https://api.example/start?token=HIDDEN")
                    .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer tok")
                    .build()
            execute(mode, pipeline, req).close()

            assertRedirectFollowedEventAndLog(followedEvents, fakeLogger)
        }
    }

    private fun redirectFollowedSink(followedEvents: MutableList<RedirectFollowed>): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.REDIRECT_FOLLOWED

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                if (definition === CoreEvents.REDIRECT_FOLLOWED) {
                    followedEvents += payload as RedirectFollowed
                }
            }
        }

    private fun assertRedirectFollowedEventAndLog(
        followedEvents: List<RedirectFollowed>,
        fakeLogger: FakeSlf4jLogger,
    ) {
        assertEquals(1, followedEvents.size)
        val ev = followedEvents.single()
        assertEquals(302, ev.status)
        assertTrue(ev.isCrossOrigin)
        assertEquals(setOf("Authorization"), ev.removedHeaders)
        assertEquals("https://api.example/start?token=***", ev.from)
        assertEquals("https://other.example/next?secret=***", ev.to)
        assertFailsWith<UnsupportedOperationException> {
            @Suppress("UNCHECKED_CAST")
            (ev.removedHeaders as MutableSet<String>).add("X-Mutated")
        }

        val info = fakeLogger.records.single { it.level == Level.INFO }
        val fromField = info.keyValues.single { it.key == "redirect.from_url" }.value
        val toField = info.keyValues.single { it.key == "redirect.target_url" }.value
        assertEquals("https://api.example/start?token=***", fromField)
        assertEquals("https://other.example/next?secret=***", toField)
        assertEquals(1L, info.keyValues.single { it.key == "http.redirect.attempt" }.value)
    }

    // ----------------- 15. Deadline expiry & cancellation between hops (CALL-4, CALL-6, REDIR-30) -----------------

    @Test
    fun `deadline expiry and interruption between hops close 3xx without emitting RedirectFollowed`() {
        forEachDriver { mode ->
            assertDeadlineExpiredBetweenHops(mode)
            assertInterruptedBetweenHops(mode)
        }
    }

    private fun assertDeadlineExpiredBetweenHops(mode: DriverMode) {
        val clock = FixedClock()
        val firstBody = CloseCountingResponseBody.ofText("302")
        val attemptHooks = AtomicInteger(0)
        val followedEvents = mutableListOf<RedirectFollowed>()
        val finishedEvents = mutableListOf<CallFinished>()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/hop1", body = firstBody) }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .eventSink(hopLifecycleSink(followedEvents, finishedEvents))
                .install(
                    Redirect.builder()
                        .shouldRedirect {
                            clock.advance(Duration.ofSeconds(10))
                            true
                        }
                        .build(),
                )
                .onRequest(Position.ATTEMPT) { req, _ ->
                    attemptHooks.incrementAndGet()
                    req
                }
                .build()

        val options = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
        assertFailsWith<DeadlineExceededException>("mode=$mode") {
            execute(mode, pipeline, getRequest("https://api.example/hop0"), options)
        }
        assertEquals(1, transport.callCount, "hop 1 must not dispatch after call deadline")
        assertEquals(1, attemptHooks.get(), "hop 1 ATTEMPT hooks must not run")
        assertEquals(1, firstBody.closeCount, "3xx must be closed on deadline expiry")
        assertTrue(followedEvents.isEmpty(), "RedirectFollowed must not emit after deadline")
        assertEquals(0, finishedEvents.single().hops, "CallFinished.hops must not count aborted hop")
    }

    private fun assertInterruptedBetweenHops(mode: DriverMode) {
        val firstBody = CloseCountingResponseBody.ofText("302")
        val attemptHooks = AtomicInteger(0)
        val followedEvents = mutableListOf<RedirectFollowed>()
        val finishedEvents = mutableListOf<CallFinished>()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/hop1", body = firstBody) }
                .enqueueSync { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .eventSink(hopLifecycleSink(followedEvents, finishedEvents))
                .onFailure(Position.CALL) { _, _ -> IOException("mapped-by-call-hook") }
                .install(
                    Redirect.builder()
                        .shouldRedirect {
                            Thread.currentThread().interrupt()
                            true
                        }
                        .build(),
                )
                .onRequest(Position.ATTEMPT) { req, _ ->
                    attemptHooks.incrementAndGet()
                    req
                }
                .build()

        try {
            assertFailsWith<InterruptedIOException>("mode=$mode") {
                execute(mode, pipeline, getRequest("https://api.example/hop0"))
            }
            if (mode == DriverMode.SYNC) {
                assertTrue(Thread.interrupted(), "SYNC interrupt flag must remain set per PIPE-59")
            }
        } finally {
            Thread.interrupted()
        }
        assertEquals(1, transport.callCount, "hop 1 must not dispatch when interrupted")
        assertEquals(1, attemptHooks.get(), "hop 1 ATTEMPT hooks must not run")
        assertEquals(1, firstBody.closeCount, "3xx must be closed on interruption")
        assertTrue(followedEvents.isEmpty(), "RedirectFollowed must not emit when interrupted")
        assertEquals(CallFinished.Outcome.CANCELLED, finishedEvents.single().outcome)
        assertEquals(0, finishedEvents.single().hops, "CallFinished.hops must not count aborted hop")
    }

    @Test
    fun `attemptTimeout is stopped during redirect decision, CALL failure hooks, and re-armed on re-proceed`() {
        forEachDriver { mode ->
            assertAttemptTimeoutStoppedDuringRedirectDecision(mode)
            assertAttemptTimeoutStoppedForCallFailureHook(mode)
            assertAttemptTimeoutRearmedOnSecondCallProceed(mode)
            assertParentAttemptDeadlineExpiredBetweenNestedHops(mode)
        }
    }

    private fun assertAttemptTimeoutStoppedDuringRedirectDecision(mode: DriverMode) {
        val clock = FixedClock()
        var observedRemaining: Duration? = null
        var hop1Remaining: Duration? = null
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/hop1") }
                .enqueueSync { req, call ->
                    hop1Remaining = call.remaining()
                    okResponse(req)
                }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Redirect.builder()
                        .shouldRedirect { ctx ->
                            clock.advance(Duration.ofSeconds(2))
                            observedRemaining = ctx.call.remaining()
                            ctx.call.sleep(Duration.ofSeconds(2))
                            true
                        }
                        .build(),
                )
                .build()
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(30))
                .attemptTimeout(Duration.ofSeconds(1))
                .build()

        val resp = execute(mode, pipeline, getRequest("https://api.example/hop0"), options)
        assertEquals(200, resp.status.code, "mode=$mode")
        assertEquals(Duration.ofSeconds(28), observedRemaining, "mode=$mode")
        assertEquals(Duration.ofSeconds(1), hop1Remaining, "mode=$mode")
        assertEquals(2, transport.callCount)
        resp.close()
    }

    private fun assertAttemptTimeoutStoppedForCallFailureHook(mode: DriverMode) {
        val clock = FixedClock()
        var failureHookRemaining: Duration? = null
        val transport =
            newTransport(mode)
                .enqueueSync { _, _ ->
                    clock.advance(Duration.ofSeconds(2))
                    throw IOException("transport-boom")
                }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .clock(clock)
                .onFailure(Position.CALL) { err, call ->
                    failureHookRemaining = call.remaining()
                    call.sleep(Duration.ofSeconds(2))
                    err
                }
                .install(Redirect.builder().build())
                .build()
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(30))
                .attemptTimeout(Duration.ofSeconds(1))
                .build()

        assertFailsWith<IOException>("mode=$mode") {
            execute(mode, pipeline, getRequest("https://api.example/fail"), options)
        }
        assertEquals(Duration.ofSeconds(28), failureHookRemaining, "mode=$mode")
    }

    private fun assertAttemptTimeoutRearmedOnSecondCallProceed(mode: DriverMode) {
        val clock = FixedClock()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> okResponse(req, "first") }
                .enqueueSync { req, call ->
                    clock.advance(Duration.ofSeconds(2))
                    call.sleep(Duration.ofMillis(10))
                    okResponse(req, "unreachable")
                }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .clock(clock)
                .intercept(Position.CALL) { req, chain ->
                    chain.proceed(req).close()
                    chain.proceed(req)
                }
                .install(Redirect.builder().build())
                .build()
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(30))
                .attemptTimeout(Duration.ofSeconds(1))
                .build()

        val err =
            assertFailsWith<NetworkException>("mode=$mode") {
                execute(mode, pipeline, getRequest("https://api.example/reproceed"), options)
            }
        assertTrue(err.isRetryable, "attemptTimeout must raise retryable NetworkException")
        assertEquals(2, transport.callCount)
    }

    private fun assertParentAttemptDeadlineExpiredBetweenNestedHops(mode: DriverMode) {
        val clock = FixedClock()
        val firstBody = CloseCountingResponseBody.ofText("302")
        val attemptHooks = AtomicInteger(0)
        val followedEvents = mutableListOf<RedirectFollowed>()
        val finishedEvents = mutableListOf<CallFinished>()
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/hop1", body = firstBody) }
                .enqueueSync { req, _ -> okResponse(req) }
        val inner =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .clock(clock)
                .eventSink(hopLifecycleSink(followedEvents, finishedEvents))
                .install(
                    Redirect.builder()
                        .shouldRedirect {
                            clock.advance(Duration.ofSeconds(2))
                            true
                        }
                        .build(),
                )
                .onRequest(Position.ATTEMPT) { req, _ ->
                    attemptHooks.incrementAndGet()
                    req
                }
                .build()
        val outer = HttpPipeline.builder(inner.asTransport()).remove(Retry.ID).clock(clock).build()
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(30))
                .attemptTimeout(Duration.ofSeconds(1))
                .build()

        assertFailsWith<NetworkException>("mode=$mode") {
            execute(mode, outer, getRequest("https://api.example/hop0"), options)
        }
        assertEquals(1, transport.callCount, "hop 1 must not dispatch after parent attemptTimeout")
        assertEquals(1, attemptHooks.get(), "hop 1 ATTEMPT hooks must not run")
        assertEquals(1, firstBody.closeCount, "3xx must be closed on parent attemptTimeout")
        assertTrue(followedEvents.isEmpty(), "RedirectFollowed must not emit after parent attemptTimeout")
        assertEquals(0, finishedEvents.single().hops, "CallFinished.hops must remain 0")
    }

    private fun hopLifecycleSink(
        followedEvents: MutableList<RedirectFollowed>,
        finishedEvents: MutableList<CallFinished>,
    ): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean =
                definition === CoreEvents.REDIRECT_FOLLOWED || definition === CoreEvents.CALL_FINISHED

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                when (definition) {
                    CoreEvents.REDIRECT_FOLLOWED -> followedEvents += payload as RedirectFollowed
                    CoreEvents.CALL_FINISHED -> finishedEvents += payload as CallFinished
                }
            }
        }

    // ----------------- 16. Builder, immutability, downcast-and-mutate (REDIR-26, SD-75) -----------------

    @Test
    fun `builder defaults, validation, newBuilder round-trip, and unmodifiable allowedMethods`() {
        val defaults = Redirect.builder().build()
        assertEquals(Redirect.ID, defaults.id)
        assertEquals("dexpace.redirect", Redirect.ID)
        assertEquals(3, defaults.maxHops)
        assertEquals(setOf(Method.GET, Method.HEAD), defaults.allowedMethods)
        assertEquals(HttpHeaderName.LOCATION, defaults.locationHeader)
        assertFalse(defaults.follow303)
        assertFalse(defaults.allowSchemeDowngrade)
        assertNull(defaults.shouldRedirect)

        // Negative maxHops rejected
        assertFailsWith<IllegalArgumentException> {
            Redirect.builder().maxHops(-1).build()
        }

        // Defensive copy decoupled from caller EnumSet before and after build()
        val callerSet = EnumSet.of(Method.GET, Method.POST)
        val builder = Redirect.builder().allowedMethods(callerSet)
        callerSet.add(Method.DELETE)
        val built = builder.build()
        callerSet.clear()
        assertEquals(setOf(Method.GET, Method.POST), built.allowedMethods)

        // Downcast-and-mutate fails with UnsupportedOperationException (SD-75)
        assertFailsWith<UnsupportedOperationException> {
            @Suppress("UNCHECKED_CAST")
            (built.allowedMethods as MutableSet<Method>).add(Method.PUT)
        }

        // newBuilder round-trip
        val predicate = RedirectPredicate { false }
        val customHeader = HttpHeaderName.fromString("X-Next-Location")
        val customized =
            Redirect.builder()
                .maxHops(5)
                .allowedMethods(EnumSet.of(Method.GET, Method.HEAD, Method.POST))
                .locationHeader(customHeader)
                .follow303(true)
                .allowSchemeDowngrade(true)
                .shouldRedirect(predicate)
                .build()
        val roundTripped = customized.newBuilder().build()
        assertEquals(5, roundTripped.maxHops)
        assertEquals(setOf(Method.GET, Method.HEAD, Method.POST), roundTripped.allowedMethods)
        assertEquals(customHeader, roundTripped.locationHeader)
        assertTrue(roundTripped.follow303)
        assertTrue(roundTripped.allowSchemeDowngrade)
        assertEquals(predicate, roundTripped.shouldRedirect)

        // Pipeline describe includes Redirect slot when installed
        val pipeline = HttpPipeline.builder(FakeHttpTransport()).install(customized).build()
        assertTrue(pipeline.describe().contains("dexpace.redirect"))
        assertTrue(pipeline.describe().contains("Redirect:"))
    }

    @Test
    fun `Redirect strips Authorization per hop while Auth re-stamps trusted hops and skips untrusted hops`() {
        val bearer =
            org.dexpace.sdk.core.auth.HttpBearerAuthenticator(
                "bearer",
                org.dexpace.sdk.core.auth.TokenCredential { _, _ ->
                    org.dexpace.sdk.core.auth.BearerToken("fresh-hop-tok", null)
                },
            )
        val auth =
            Auth.builder()
                .authenticator(bearer)
                .defaultSecurity(org.dexpace.sdk.core.auth.SecurityRequirement.of("bearer"))
                .build()
        for (async in listOf(false, true)) {
            val step = AtomicInteger(0)
            val transport =
                FakeHttpTransport(asyncMode = async).respond { req, _ ->
                    val nextLoc =
                        when (step.getAndIncrement()) {
                            0 -> "https://a.example/hop1"
                            1 -> "https://b.example/hop2"
                            2 -> "https://a.example/final"
                            else -> null
                        }
                    if (nextLoc != null) {
                        Response.builder()
                            .request(req)
                            .status(Status.FOUND)
                            .protocol(Protocol.HTTP_1_1)
                            .headers(Headers.builder().add(HttpHeaderName.LOCATION, nextLoc).build())
                            .build()
                    } else {
                        Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
                    }
                }
            val pipeline = HttpPipeline.builder(transport).install(auth).build()
            val req = Request.builder().get().url("https://a.example/start").build()
            val resp =
                if (async) {
                    val exec = Executors.newSingleThreadExecutor()
                    try {
                        pipeline.sendAsync(req, RequestOptions.EMPTY, exec).get(5, TimeUnit.SECONDS)
                    } finally {
                        exec.shutdownNow()
                    }
                } else {
                    pipeline.send(req)
                }
            resp.use { assertEquals(200, it.status.code) }
            assertEquals(4, transport.requests.size, "async=$async")
            assertEquals("Bearer fresh-hop-tok", transport.requests[0].headers.get(HttpHeaderName.AUTHORIZATION))
            assertEquals("Bearer fresh-hop-tok", transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION))
            assertNull(transport.requests[2].headers.get(HttpHeaderName.AUTHORIZATION), "untrusted B must have no auth")
            assertEquals("Bearer fresh-hop-tok", transport.requests[3].headers.get(HttpHeaderName.AUTHORIZATION))
        }
    }
}

/** A cross-origin and a same-origin target for the 303 rebuild, from `https://api.example/submit`. */
private val TARGETS_303: List<String> = listOf("https://foreign.example/result", "https://api.example/result")
