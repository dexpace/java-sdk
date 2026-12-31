/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.NetworkException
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
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.UrlResolver
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.core.testing.recordingEventSink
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
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Dual-driver (`send` and `sendAsync`) test suite for [Redirect], [RedirectContext],
 * [RedirectPredicate], and [UrlResolver] (REDIR-1..31, TRUST-1..8, CALL-4..7).
 *
 * Covers status/method/body following, 303 GET rewriting and `Content-*` stripping, same-origin
 * vs cross-origin credential hygiene, RFC 3986 relative resolution and userinfo stripping, HTTPS
 * downgrade enforcement, loop detection, `maxHops` bounds, custom predicates, response closing,
 * structured logs and `RedirectFollowed` events, and deadline/cancellation handling between hops.
 */
class RedirectTest {
    private enum class DriverMode {
        SYNC,
        ASYNC,
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor()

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
    ): FakeHttpTransport =
        FakeHttpTransport(nonBlocking = mode == DriverMode.ASYNC, canSendPredicate = canSendPredicate)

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
            headersBuilder.addInbound(headerName.rawName, location)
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
        val followSeeOther: Boolean,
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
                        .followSeeOther(row.followSeeOther)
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
                assertEquals(2, transport.requestCount, "mode=$mode row=$row")
                assertEquals(row.method, transport.requests[1].method, "mode=$mode row=$row")
                assertEquals(row.bodyKind != BodyKind.ABSENT, transport.requests[1].body != null, "mode=$mode row=$row")
                assertEquals(1, firstBody.closeCount, "prior 3xx must close: mode=$mode row=$row")
                resp.close()
            }
            MatrixOutcome.FOLLOW_AS_GET -> {
                val resp = execute(mode, pipeline, request)
                assertEquals(200, resp.status.code, "mode=$mode row=$row")
                assertEquals(2, transport.requestCount, "mode=$mode row=$row")
                assertEquals(Method.GET, transport.requests[1].method, "mode=$mode row=$row")
                assertNull(transport.requests[1].body, "303 must drop body: mode=$mode row=$row")
                assertEquals(1, firstBody.closeCount, "prior 303 must close: mode=$mode row=$row")
                resp.close()
            }
            MatrixOutcome.UNFOLLOWED -> {
                val resp = execute(mode, pipeline, request)
                assertEquals(row.status, resp.status.code, "mode=$mode row=$row")
                assertEquals(1, transport.requestCount, "mode=$mode row=$row")
                assertEquals(0, firstBody.closeCount, "unfollowed 3xx must remain open: mode=$mode row=$row")
                resp.close()
            }
            MatrixOutcome.THROW_ONE_SHOT -> {
                val err =
                    assertFailsWith<org.dexpace.sdk.core.errors.TransportException>("mode=$mode row=$row") {
                        execute(mode, pipeline, request)
                    }
                assertFalse(err.isRetryable, "one-shot redirect refusal must not be retryable: mode=$mode row=$row")
                assertIs<java.net.ProtocolException>(
                    err.cause?.cause,
                    "cause must be ProtocolException: mode=$mode row=$row",
                )
                assertTrue(
                    err.message.orEmpty().contains("replayable", ignoreCase = true),
                    "error must name replayability: ${err.message}",
                )
                assertEquals(1, transport.requestCount, "must not re-send non-replayable body: mode=$mode row=$row")
                assertEquals(1, firstBody.closeCount, "3xx must close on throw: mode=$mode row=$row")
            }
        }
    }

    // ----------------- 2. 303 via followSeeOther OR custom predicate (#246, REDIR-5) -----------------

    @Test
    fun `303 followed by followSeeOther or custom predicate re-issues as body-less GET`() {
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
                    redirectBuilder.followSeeOther(false).redirectPredicate { true }
                } else {
                    redirectBuilder.followSeeOther(true)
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
                assertEquals(2, transport.requestCount)
                val second = transport.requests[1]
                assertEquals(Method.GET, second.method, "303 must always become GET ($row)")
                assertNull(second.body, "303 must drop body ($row)")
                assertNull(second.headers.get(HttpHeaderName.AUTHORIZATION), "REDIR-7 ($row)")
                if (sameOrigin) {
                    assertEquals("sid=secret", second.headers.get(HttpHeaderName.COOKIE), "REDIR-10 ($row)")
                    assertEquals("Basic proxy", second.headers.get(HttpHeaderName.PROXY_AUTHORIZATION), row)
                } else {
                    assertNull(
                        second.headers.get(HttpHeaderName.COOKIE),
                        "cross-origin Cookie stripped by OutboundSecretFilter",
                    )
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
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(request, options) }
        assertEquals(2, transport.requestCount)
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
                .addSecretHeader(HttpHeaderName.of("X-Api-Key"))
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
                .addTrustedOrigin("https://partner.example")
                .install(
                    Redirect.builder()
                        .redirectPredicate { ctx ->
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
        assertEquals("sid=abc", second.headers.get(HttpHeaderName.COOKIE), "SD-46 keeps Cookie on addTrustedOrigin")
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
                        .redirectPredicate { ctx ->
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
                        .redirectPredicate { ctx ->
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
                        .redirectPredicate { ctx ->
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
                assertEquals(2, transport.requestCount, "mode=$mode location=$location")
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
                assertEquals(2, transport.requestCount)
                resp.close()
            }

            // Non-http(s) schemes are returned unfollowed, open, with redacted WARN log
            for (blocked in blockedSchemes) {
                val fakeLogger = RecordingSlf4jLogger()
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
                assertEquals(1, transport.requestCount, "must not follow non-http(s): mode=$mode blocked=$blocked")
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
                assertEquals(2, transport.requestCount)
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
        val fakeLogger = RecordingSlf4jLogger()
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
                        .redirectPredicate {
                            predicateCalled.set(true)
                            true
                        }
                        .build(),
                )
                .build()

        val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
        assertEquals(302, resp.status.code, "mode=$mode loc=$loc")
        assertEquals(1, transport.requestCount, "must not follow unresolvable: mode=$mode loc=$loc")
        assertEquals(0, body.closeCount, "unfollowed 302 must remain open: mode=$mode loc=$loc")
        assertFalse(predicateCalled.get(), "REDIR-21 must not consult predicate on unresolvable loc=$loc")

        val record = fakeLogger.records.single()
        assertEquals(Level.WARN, record.level, "mode=$mode loc=$loc")
        val rawField = record.keyValues.single { it.key == "location.raw" }.value.toString()
        assertFalse(rawField.contains("SECRET"), "WARN location.raw leaked SECRET for loc=$loc: $rawField")
        assertEquals("HTTP redirect Location cannot be followed; the redirect response is returned", record.message)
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
        assertEquals(2, transport.requestCount)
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
            val fakeLogger = RecordingSlf4jLogger()
            val transport =
                newTransport(mode)
                    .enqueueSync { req, _ -> redirectResponse(req, 302, rawLoc) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Redirect.builder().logger(ClientLogger.forTesting(fakeLogger)).build())
                    .build()
            val req = Request.builder().method(Method.GET).rewrittenUrl(URL(baseUrl)).build()
            execute(mode, pipeline, req).close()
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
                assertEquals(2, transport.requestCount)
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
                assertEquals(2, transport.requestCount)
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
                                .redirectPredicate {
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
                                .redirectPredicate {
                                    count.incrementAndGet()
                                    true
                                }
                                .build(),
                        )
                        .build()
                val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
                assertEquals(code, resp.status.code, "mode=$mode code=$code")
                assertEquals(1, transport.requestCount)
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
                        .redirectPredicate {
                            count.incrementAndGet()
                            true
                        }
                        .build(),
                )
                .build()
        val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
        assertEquals(302, resp.status.code)
        assertEquals(1, transport.requestCount)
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
            assertEquals(redirects + 1, transport.requestCount)
            for (i in 0 until redirects) {
                assertEquals(1, bodies[i].closeCount)
            }
            assertEquals(0, bodies[redirects].closeCount)
        } else {
            assertEquals(302, resp.status.code, "N+1 returns final 3xx unfollowed: mode=$mode")
            assertEquals(3, transport.requestCount)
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
            val fakeLogger = RecordingSlf4jLogger()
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
            assertEquals(2, transport.requestCount)
            assertEquals(1, firstBody.closeCount)
            assertEquals(0, loopBody.closeCount, "loop response must be returned open")
            assertTrue(
                fakeLogger.records.any { r ->
                    r.level == Level.WARN &&
                        r.message == "HTTP redirect loop; the redirect response is returned" &&
                        r.keyValues.any { it.key == "url.repeat" && it.value == "https://api.example/a" }
                },
            )
            resp.close()
        }
    }

    @Test
    fun `looped scheme downgrade with allowSchemeDowngrade does not log downgrade`() {
        forEachDriver { mode ->
            val fakeLogger = RecordingSlf4jLogger()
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
            assertEquals(2, transport.requestCount)
            val events = fakeLogger.records.flatMap { it.keyValues }.filter { it.key == "event" }.map { it.value }
            assertTrue("http.redirect.loop_detected" in events)
            assertFalse("http.redirect.scheme_downgrade" in events)
            resp.close()
        }
    }

    // ----------------- 12. Predicate context & throw cleanup (#282, REDIR-20, 22) -----------------

    @Test
    fun `custom redirectPredicate overrides default, inspects context, and closes on throw`() {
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
                .install(Redirect.builder().redirectPredicate { false }.build())
                .build()
        val resp = execute(mode, pipeline, getRequest("https://api.example/v1"))
        assertEquals(302, resp.status.code)
        assertEquals(1, transport.requestCount)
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
                        .redirectPredicate { ctx ->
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
                        .redirectPredicate { throw IllegalArgumentException("predicate boom") }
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
                val downgradeEx =
                    assertFailsWith<org.dexpace.sdk.core.errors.TransportException> {
                        execute(mode, pipeline, getRequest("https://api.example/secure"))
                    }
                assertFalse(downgradeEx.isRetryable)
                assertIs<java.net.ProtocolException>(downgradeEx.cause?.cause)
                assertEquals(1, transport.requestCount)
                assertEquals(1, body.closeCount)
            }

            // Opt-in follows HTTPS -> HTTP and logs WARN with redacted URLs
            run {
                val fakeLogger = RecordingSlf4jLogger()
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
                assertEquals(2, transport.requestCount)
                val warn = fakeLogger.records.single { it.level == Level.WARN }
                assertFalse(warn.toString().contains("SECRET"))
                assertEquals(
                    "HTTP redirect downgrades https to http: https://api.example/secure?api_key=*** -> " +
                        "http://api.example/plain?token=***",
                    warn.message,
                )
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
                assertEquals(2, transport.requestCount)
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
            val fakeLogger = RecordingSlf4jLogger()
            val followedEvents = mutableListOf<RedirectFollowed>()
            val customHeader = HttpHeaderName.of("X-Redirect-To")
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
                    .addEventSink(redirectFollowedSink(followedEvents))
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
        recordingEventSink(CoreEvents.REDIRECT_FOLLOWED, followedEvents)

    private fun assertRedirectFollowedEventAndLog(
        followedEvents: List<RedirectFollowed>,
        fakeLogger: RecordingSlf4jLogger,
    ) {
        assertEquals(1, followedEvents.size)
        val ev = followedEvents.single()
        assertEquals(302, ev.status)
        assertTrue(ev.isCrossOrigin)
        assertEquals(setOf("Authorization"), ev.removedHeaderNames)
        assertEquals("https://api.example/start?token=***", ev.fromUrl)
        assertEquals("https://other.example/next?secret=***", ev.toUrl)
        assertFailsWith<UnsupportedOperationException> {
            (ev.removedHeaderNames as MutableSet<String>).add("X-Mutated")
        }

        val info = fakeLogger.records.single { it.level == Level.INFO }
        val fromField = info.keyValues.single { it.key == "redirect.from_url" }.value
        val toField = info.keyValues.single { it.key == "redirect.target_url" }.value
        assertEquals("https://api.example/start?token=***", fromField)
        assertEquals("https://other.example/next?secret=***", toField)
        assertEquals(1L, info.keyValues.single { it.key == "http.redirect.attempt" }.value)
        assertEquals(
            "HTTP redirect 302 https://api.example/start?token=*** -> https://other.example/next?secret=***",
            info.message,
        )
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
        val clock = ManualClock()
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
                .addEventSink(hopLifecycleSink(followedEvents, finishedEvents))
                .install(
                    Redirect.builder()
                        .redirectPredicate {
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
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException>("mode=$mode") {
            execute(mode, pipeline, getRequest("https://api.example/hop0"), options)
        }
        assertEquals(1, transport.requestCount, "hop 1 must not dispatch after call deadline")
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
                .addEventSink(hopLifecycleSink(followedEvents, finishedEvents))
                .onFailure(Position.CALL) { _, _ -> IOException("mapped-by-call-hook") }
                .install(
                    Redirect.builder()
                        .redirectPredicate { ctx ->
                            if (mode == DriverMode.SYNC) {
                                Thread.currentThread().interrupt()
                            } else {
                                ctx.call.cancel(byDeadline = false)
                            }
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
            org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException>("mode=$mode") {
                execute(mode, pipeline, getRequest("https://api.example/hop0"))
            }
            if (mode == DriverMode.SYNC) {
                assertTrue(Thread.interrupted(), "SYNC interrupt flag must remain set per PIPE-59")
            }
        } finally {
            Thread.interrupted()
        }
        assertEquals(1, transport.requestCount, "hop 1 must not dispatch when aborted")
        assertEquals(1, attemptHooks.get(), "hop 1 ATTEMPT hooks must not run")
        assertEquals(1, firstBody.closeCount, "3xx must be closed on abort")
        assertTrue(followedEvents.isEmpty(), "RedirectFollowed must not emit when aborted")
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
        val clock = ManualClock()
        var observedRemaining: Duration? = null
        var hop1Remaining: Duration? = null
        val transport =
            newTransport(mode)
                .enqueueSync { req, _ -> redirectResponse(req, 302, "https://api.example/hop1") }
                .enqueueSync { req, call ->
                    hop1Remaining = call.remainingTime()
                    okResponse(req)
                }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Redirect.builder()
                        .redirectPredicate { ctx ->
                            clock.advance(Duration.ofSeconds(2))
                            observedRemaining = ctx.call.remainingTime()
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
        assertEquals(2, transport.requestCount)
        resp.close()
    }

    private fun assertAttemptTimeoutStoppedForCallFailureHook(mode: DriverMode) {
        val clock = ManualClock()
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
                    failureHookRemaining = call.remainingTime()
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

        org.dexpace.sdk.core.testing.assertFailsOnWire<IOException>("mode=$mode") {
            execute(mode, pipeline, getRequest("https://api.example/fail"), options)
        }
        assertEquals(Duration.ofSeconds(28), failureHookRemaining, "mode=$mode")
    }

    private fun assertAttemptTimeoutRearmedOnSecondCallProceed(mode: DriverMode) {
        val clock = ManualClock()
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
            org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException>("mode=$mode") {
                execute(mode, pipeline, getRequest("https://api.example/reproceed"), options)
            }
        assertTrue(err.isRetryable, "attemptTimeout must raise retryable NetworkException")
        assertEquals(2, transport.requestCount)
    }

    private fun assertParentAttemptDeadlineExpiredBetweenNestedHops(mode: DriverMode) {
        val clock = ManualClock()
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
                .addEventSink(hopLifecycleSink(followedEvents, finishedEvents))
                .install(
                    Redirect.builder()
                        .redirectPredicate {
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

        org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException>("mode=$mode") {
            execute(mode, outer, getRequest("https://api.example/hop0"), options)
        }
        assertEquals(1, transport.requestCount, "hop 1 must not dispatch after parent attemptTimeout")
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
        assertFalse(defaults.followSeeOther)
        assertFalse(defaults.allowSchemeDowngrade)
        assertNull(defaults.redirectPredicate)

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
            (built.allowedMethods as MutableSet<Method>).add(Method.PUT)
        }

        // newBuilder round-trip
        val predicate = RedirectPredicate { false }
        val customHeader = HttpHeaderName.of("X-Next-Location")
        val customized =
            Redirect.builder()
                .maxHops(5)
                .allowedMethods(EnumSet.of(Method.GET, Method.HEAD, Method.POST))
                .locationHeader(customHeader)
                .followSeeOther(true)
                .allowSchemeDowngrade(true)
                .redirectPredicate(predicate)
                .build()
        val roundTripped = customized.newBuilder().build()
        assertEquals(5, roundTripped.maxHops)
        assertEquals(setOf(Method.GET, Method.HEAD, Method.POST), roundTripped.allowedMethods)
        assertEquals(customHeader, roundTripped.locationHeader)
        assertTrue(roundTripped.followSeeOther)
        assertTrue(roundTripped.allowSchemeDowngrade)
        assertEquals(predicate, roundTripped.redirectPredicate)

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
                .addAuthenticator(bearer)
                .defaultSecurity(org.dexpace.sdk.core.auth.SecurityRequirement.of("bearer"))
                .build()
        for (async in listOf(false, true)) {
            val step = AtomicInteger(0)
            val transport =
                FakeHttpTransport(nonBlocking = async).respond { req, _ ->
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
