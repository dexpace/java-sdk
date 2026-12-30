/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.events.CallFinished
import org.dexpace.sdk.core.http.pipeline.events.CallStarted
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.RetryScheduled
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests [Call.sendSubrequest], [Call.detachedSideSender], and the lazily built side pipeline (SD-52, SD-21, SD-27,
 * CALL-3, CALL-13, CALL-14, TRUST-8):
 * - lazy lock-free single-init on first use,
 * - no Auth and no handlers on side pipeline,
 * - `isSideCall = true` on `CallStarted` and `CallFinished` events,
 * - trust inheritance and SD-52(1) first-hop `IllegalStateException` (headers, query params,
 *   userinfo, origin-less URLs) vs redirect-hop stripping,
 * - bound deadlines (`call.sendSubrequest`: parent's `attemptTimeout` -> retryable `NetworkException`,
 *   parent's call deadline cascade & refused registration -> `DeadlineExceededException`, parent
 *   cancel -> side `onAbort` + late response closed),
 * - unbound `call.detachedSideSender` outliving originating call with own options,
 * - `Call.NONE.sendSubrequest` and `Call.NONE.detachedSideSender` rejection, and virtual-thread compatibility.
 */
class SidePipelineTest {
    private val apiReq = Request.builder().method(Method.GET).url(URL("https://api.example/v1/items")).build()
    private val customKeyHeader = HttpHeaderName.of("X-Api-Key")

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    private fun okTransport(): FakeHttpTransport =
        FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }

    @Test
    fun `side pipeline is built lazily on first use and shared across concurrent callers`() {
        val pipeline = HttpPipeline.builder(okTransport()).build()
        assertFalse(pipeline.plan.hasCompiledSidePlan(), "side pipeline must not be built eagerly at build()")

        // Ordinary main call without side work never builds the side pipeline
        pipeline.send(apiReq).close()
        assertFalse(pipeline.plan.hasCompiledSidePlan(), "main call without side work must not build side pipeline")

        // Concurrent first access publishes a single shared CallPlan instance
        val pool = Executors.newFixedThreadPool(8)
        try {
            val barrier = CyclicBarrier(8)
            val futures =
                (0 until 8).map {
                    pool.submit<CallPlan> {
                        barrier.await(5, TimeUnit.SECONDS)
                        pipeline.plan.sidePlan()
                    }
                }
            val plans = futures.map { it.get(5, TimeUnit.SECONDS) }
            assertTrue(pipeline.plan.hasCompiledSidePlan())
            val first = plans.first()
            for (p in plans) {
                assertSame(first, p, "concurrent sidePlan() publication must settle on one CallPlan")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `side pipeline runs no Auth and no handlers and emits CallStarted and CallFinished with isSideCall true`() {
        val authCalls = AtomicInteger(0)
        val callHookCalls = AtomicInteger(0)
        val attemptHookCalls = AtomicInteger(0)
        val startedEvents = CopyOnWriteArrayList<CallStarted>()
        val finishedEvents = CopyOnWriteArrayList<CallFinished>()

        val sink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean =
                    definition === CoreEvents.CALL_STARTED || definition === CoreEvents.CALL_FINISHED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    when (payload) {
                        is CallStarted -> startedEvents.add(payload)
                        is CallFinished -> finishedEvents.add(payload)
                    }
                }
            }

        val fakeAuthSlot =
            object : SlotStage {
                override val description: String = "fake-auth"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response {
                    authCalls.incrementAndGet()
                    return call.descend(nextStage, request, chainAttributes)
                }
            }

        val sideReq = Request.builder().method(Method.GET).url(URL("https://api.example/side")).build()
        val unboundSenderRef = AtomicReference<Sender>()
        val pipeline =
            HttpPipeline.builder(okTransport())
                .configureAuthSlot(fakeAuthSlot)
                .addEventSink(sink)
                .onRequest(Position.CALL) { req, call ->
                    callHookCalls.incrementAndGet()
                    call.sendSubrequest(sideReq).close()
                    unboundSenderRef.set(call.detachedSideSender)
                    req
                }
                .onRequest(Position.ATTEMPT) { req, _ ->
                    attemptHookCalls.incrementAndGet()
                    req
                }
                .build()

        pipeline.send(apiReq).close()
        unboundSenderRef.get().send(sideReq).close()

        assertEquals(1, authCalls.get(), "Auth slot must run only for main call, never side calls")
        assertEquals(1, callHookCalls.get(), "CALL hook must run only for main call")
        assertEquals(1, attemptHookCalls.get(), "ATTEMPT hook must run only for main call")

        assertEquals(3, startedEvents.size)
        assertEquals(3, finishedEvents.size)
        assertEquals(listOf(false, true, true), startedEvents.map { it.isSideCall })
        // Bound call.sendSubrequest finishes before the enclosing call; unbound detachedSideSender runs third.
        assertEquals(listOf(true, false, true), finishedEvents.map { it.isSideCall })
    }

    @Test
    fun `side calls through sendSubrequest and detachedSideSender open attempt spans with expected parents`() {
        val tracer = org.dexpace.sdk.core.testing.RecordingTracer()
        val boundSideReq = Request.builder().method(Method.POST).url(URL("https://api.example/bound-side")).build()
        val detachedSideReq = Request.builder().method(Method.GET).url(URL("https://api.example/detached-side")).build()
        val unboundSenderRef = AtomicReference<Sender>()
        val pipeline =
            HttpPipeline.builder(okTransport())
                .install(org.dexpace.sdk.core.http.pipeline.plugins.Tracing.create(tracer))
                .onRequest(Position.CALL) { req, call ->
                    call.sendSubrequest(boundSideReq).close()
                    unboundSenderRef.set(call.detachedSideSender)
                    req
                }
                .build()

        pipeline.send(apiReq, RequestOptions.builder().operationName("mainOp").build()).close()
        unboundSenderRef.get()
            .send(detachedSideReq, RequestOptions.builder().operationName("detachedSide").build())
            .close()

        val mainCallSpan = tracer.spans.single { it.name == "mainOp" }
        val boundCallSpan = tracer.spans.single { it.name == "HTTP POST" }
        val detachedCallSpan = tracer.spans.single { it.name == "detachedSide" }
        val mainAttempt =
            tracer.spans.single { it.attributes["url.full"] == "https://api.example/v1/items" }
        val boundAttempt =
            tracer.spans.single { it.attributes["url.full"] == "https://api.example/bound-side" }
        val detachedAttempt =
            tracer.spans.single { it.attributes["url.full"] == "https://api.example/detached-side" }

        assertEquals(6, tracer.spans.size, "expected 3 call spans and 3 attempt spans")
        assertSame(mainCallSpan, boundCallSpan.parentAtStart, "bound side call span must nest under main call span")
        assertSame(boundCallSpan, boundAttempt.parentAtStart, "bound side attempt span must nest under its call span")
        assertSame(mainCallSpan, mainAttempt.parentAtStart, "main attempt span must nest under main call span")
        assertSame(
            detachedCallSpan,
            detachedAttempt.parentAtStart,
            "detached side attempt span must nest under its own call span",
        )
        assertEquals("POST", boundAttempt.name)
        assertEquals(200, boundAttempt.attributes["http.response.status_code"])
        assertEquals("GET", detachedAttempt.name)
        assertEquals(200, detachedAttempt.attributes["http.response.status_code"])
        assertTrue(tracer.spans.all { it.isEnded && it.endCount == 1 }, "every span must end once")
    }

    @Test
    fun `a side call's redirect opens an attempt span per hop, after the secret check stripped its URL`() {
        val tracer = org.dexpace.sdk.core.testing.RecordingTracer()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.path == "/side") {
                    TestExecutors.okResponse(req).newBuilder()
                        .status(Status.FOUND)
                        .addHeader(HttpHeaderName.LOCATION.rawName, "https://b.example/y?api_key=TOP_SECRET&page=2")
                        .build()
                } else {
                    TestExecutors.okResponse(req)
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretQueryParameter("api_key")
                .install(org.dexpace.sdk.core.http.pipeline.plugins.Tracing.create(tracer))
                .onRequest(Position.CALL) { req, call ->
                    call.sendSubrequest(
                        Request.builder().method(Method.GET).url(URL("https://api.example/side")).build(),
                    ).close()
                    req
                }
                .build()

        pipeline.send(apiReq, RequestOptions.builder().operationName("mainOp").build()).close()

        val sideCallSpan = tracer.spans.single { it.name == "HTTP GET" }
        assertEquals(
            listOf<Any?>("https://api.example/side", "https://b.example/y?page=***"),
            tracer.spans.filter { it.parentAtStart === sideCallSpan }.map { it.attributes["url.full"] },
        )
    }

    @Test
    fun `SD-52 rule 1 rejects first-hop untrusted secret headers, query params, userinfo, and origin-less URLs`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            for (driverMode in listOf("sync", "pool", "direct")) {
                val transport = okTransport()
                val pipeline =
                    HttpPipeline.builder(transport)
                        .executor(if (driverMode == "direct") Executor(Runnable::run) else pool)
                        .addSecretHeader(customKeyHeader)
                        .addSecretQueryParameter("api_key")
                        .onRequest(Position.CALL) { req, call ->
                            verifyUntrustedSideSecretsRejected(call)
                            val publicSide =
                                Request.builder().method(Method.GET).url(URL("https://public.example/ok")).build()
                            call.sendSubrequest(publicSide).close()
                            req
                        }
                        .build()

                when (driverMode) {
                    "sync" -> pipeline.send(apiReq).close()
                    "pool" -> pipeline.sendAsync(apiReq, RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()
                    "direct" ->
                        pipeline.sendAsync(apiReq, RequestOptions.EMPTY, Executor(Runnable::run))
                            .get(5, TimeUnit.SECONDS)
                            .close()
                }
                assertEquals(2, transport.requestCount, "[$driverMode] rejected side requests must never send")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun verifyUntrustedSideSecretsRejected(call: Call) {
        val secretVal = "SUPER_SECRET_TOKEN_9941"
        val querySecret = "QUERY_SECRET_7712"
        val passSecret = "UINFO_PASS_8832"

        val evilWithAuth =
            Request.builder()
                .method(Method.POST)
                .url(URL("https://login.example/token"))
                .addHeader(HttpHeaderName.AUTHORIZATION, "Basic $secretVal")
                .build()
        val ex1 = assertFailsWith<IllegalStateException> { call.sendSubrequest(evilWithAuth) }
        assertMessageValidOrigin(ex1.message!!, "Authorization", "https://login.example", secretVal)
        val ex1b = assertFailsWith<IllegalStateException> { call.detachedSideSender.send(evilWithAuth) }
        assertMessageValidOrigin(ex1b.message!!, "Authorization", "https://login.example", secretVal)
        val asyncEx =
            assertFailsWith<ExecutionException> {
                call.detachedSideSender.sendAsync(evilWithAuth).get(5, TimeUnit.SECONDS)
            }
        assertIs<IllegalStateException>(asyncEx.cause)
        assertMessageValidOrigin(asyncEx.cause!!.message!!, "Authorization", "https://login.example", secretVal)

        val evilCustom =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://other.example/x"))
                .addHeader(customKeyHeader, secretVal)
                .build()
        val ex2 = assertFailsWith<IllegalStateException> { call.sendSubrequest(evilCustom) }
        assertMessageValidOrigin(
            ex2.message!!,
            customKeyHeader.rawName,
            "https://other.example",
            secretVal,
        )

        val evilQuery =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://other.example/q?safe=1;api%5Fkey=$querySecret"))
                .build()
        val ex3 = assertFailsWith<IllegalStateException> { call.sendSubrequest(evilQuery) }
        assertMessageValidOrigin(ex3.message!!, "api_key", "https://other.example", querySecret)

        val evilUserinfo =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://bob@corp:$passSecret@other.example/u"))
                .build()
        val ex4 = assertFailsWith<IllegalStateException> { call.sendSubrequest(evilUserinfo) }
        assertMessageNoOrigin(ex4.message!!, "userinfo", passSecret)

        val lookalike =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://\u0131bm.example/x"))
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer $secretVal")
                .build()
        val ex5 = assertFailsWith<IllegalStateException> { call.sendSubrequest(lookalike) }
        assertMessageNoOrigin(ex5.message!!, "Authorization", secretVal)

        val singleUserinfo =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://user:$passSecret@other.example/u"))
                .build()
        val ex6 = assertFailsWith<IllegalStateException> { call.sendSubrequest(singleUserinfo) }
        assertMessageValidOrigin(ex6.message!!, "userinfo", "https://other.example", passSecret)
    }

    @Test
    fun `copied response request after Auth stamp is rejected on untrusted host and allowed with addTrustedOrigin`() {
        val secretVal = "STAMPED_BEARER_5151"
        val authSlot =
            object : SlotStage {
                override val description: String = "stamp-auth"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response {
                    val stamped =
                        request.newBuilder()
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer $secretVal")
                            .build()
                    return call.descend(nextStage, stamped, chainAttributes)
                }
            }

        // Without addTrustedOrigin("https://login.example"): copying response.request to login.example throws
        val transport1 = okTransport()
        val pipe1 =
            HttpPipeline.builder(transport1)
                .configureAuthSlot(authSlot)
                .onResponse(Position.CALL) { resp, call ->
                    val copiedToEvil = resp.request.newBuilder().url(URL("https://login.example/hook")).build()
                    assertFailsWith<IllegalStateException> { call.sendSubrequest(copiedToEvil) }
                    assertFailsWith<IllegalStateException> { call.detachedSideSender.send(copiedToEvil) }
                    resp
                }
                .build()
        pipe1.send(apiReq).close()
        assertEquals(1, transport1.requestCount, "evil copied request must never reach transport")

        // With addTrustedOrigin("https://login.example"): token POST with Authorization succeeds
        // via both sendSubrequest and detachedSideSender.
        val transport2 = okTransport()
        val pipe2 =
            HttpPipeline.builder(transport2)
                .addTrustedOrigin("https://login.example")
                .onRequest(Position.CALL) { req, call ->
                    val tokenPost =
                        Request.builder()
                            .method(Method.POST)
                            .url(URL("https://login.example/token"))
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Basic $secretVal")
                            .build()
                    call.sendSubrequest(tokenPost).close()
                    call.detachedSideSender.send(tokenPost).close()
                    req
                }
                .build()
        pipe2.send(apiReq).close()
        assertEquals(3, transport2.requestCount, "trusted origin must allow side requests carrying secrets")
    }

    @Test
    fun `side call redirect strips secrets instead of throwing and nested detachedSideSender inherits trust`() {
        val strippedEvents = CopyOnWriteArrayList<SecretStripped>()
        val sink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean =
                    definition === CoreEvents.SECRET_STRIPPED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    strippedEvents.add(payload as SecretStripped)
                }
            }
        val fakeRedirectSlot =
            object : SlotStage {
                override val description: String = "one-hop-redirect"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response {
                    val first = call.descend(nextStage, request, chainAttributes)
                    if (call.isSideCall && call.hop == 0) {
                        first.close()
                        call.hop = 1
                        val redirected = request.newBuilder().url(URL("https://untrusted.example/hop")).build()
                        return call.descend(nextStage, redirected, chainAttributes)
                    }
                    return first
                }
            }

        val recorded = CopyOnWriteArrayList<Request>()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                recorded.add(req)
                TestExecutors.okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Redirect.ID)
                .configureRedirectSlot(fakeRedirectSlot)
                .addEventSink(sink)
                .onRequest(Position.CALL) { req, call ->
                    val sameOriginSecret =
                        Request.builder()
                            .method(Method.GET)
                            .url(URL("https://api.example/start"))
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer hop-secret")
                            .build()
                    call.sendSubrequest(sameOriginSecret).close()
                    req
                }
                .build()

        pipeline.send(apiReq).close()
        val hopReq = recorded.first { it.url.host == "untrusted.example" }
        assertFalse(
            hopReq.headers.contains(HttpHeaderName.AUTHORIZATION),
            "redirect hop on side call must strip Authorization rather than throw",
        )
        assertEquals(1, strippedEvents.size)

        // Nested pipeline's detachedSideSender inherits BOTH outer trustRoot + outer + inner addTrustedOrigin
        val nestedTransport = okTransport()
        val capturedNestedSender = AtomicReference<Sender>()
        val inner =
            HttpPipeline.builder(nestedTransport)
                .addTrustedOrigin("https://inner-trusted.example")
                .onRequest(Position.CALL) { req, call ->
                    capturedNestedSender.set(call.detachedSideSender)
                    req
                }
                .build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .addTrustedOrigin("https://outer-trusted.example")
                .build()
        outer.send(apiReq).close()

        val ns = capturedNestedSender.get()
        ns.send(
            Request.builder()
                .method(Method.GET)
                .url(URL("https://outer-trusted.example/ok"))
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer ok")
                .build(),
        ).close()
        ns.send(
            Request.builder()
                .method(Method.GET)
                .url(URL("https://inner-trusted.example/ok"))
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer ok")
                .build(),
        ).close()
        assertFailsWith<IllegalStateException> {
            ns.send(
                Request.builder()
                    .method(Method.GET)
                    .url(URL("https://stranger.example/no"))
                    .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer no")
                    .build(),
            )
        }
    }

    @Test
    fun `SD-21 bound call takes parent attempt deadline as retryable NetworkException and retries`() {
        val clock = ManualClock()
        val attempts = AtomicInteger(0)
        val sideErrors = CopyOnWriteArrayList<Throwable>()

        val transport =
            FakeHttpTransport().respond { req, call ->
                if (req.url.path == "/side-slow" && attempts.get() == 1) {
                    // Advance past parent's 2s attemptTimeout while 57s of parent's 60s timeout remains
                    clock.advance(Duration.ofSeconds(3))
                    throw IOException("socket read timed out")
                }
                TestExecutors.okResponse(req)
            }
        val twoAttemptRetry =
            object : SlotStage {
                override val description: String = "two-attempt-retry"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response {
                    if (call.isSideCall) {
                        return call.descend(nextStage, request, chainAttributes)
                    }
                    call.startAttemptDeadline()
                    try {
                        return call.descend(nextStage, request, chainAttributes)
                    } catch (e: NetworkException) {
                        if (!e.isRetryable || call.isAborted()) {
                            throw e
                        }
                        call.stopAttemptDeadline()
                        call.attempt = 2
                        call.startAttemptDeadline()
                        return call.descend(nextStage, request, chainAttributes)
                    } finally {
                        call.stopAttemptDeadline()
                    }
                }
            }

        val sideSlowReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-slow")).build()
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .clock(clock)
                .configureRetrySlot(twoAttemptRetry)
                .onRequest(Position.ATTEMPT) { req, call ->
                    attempts.incrementAndGet()
                    try {
                        call.sendSubrequest(sideSlowReq).close()
                    } catch (t: Throwable) {
                        sideErrors.add(t)
                        throw t
                    }
                    req
                }
                .build()

        val opts =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(60))
                .attemptTimeout(Duration.ofSeconds(2))
                .build()
        pipeline.send(apiReq, opts).use { resp ->
            assertEquals(Status.OK, resp.status)
        }
        assertEquals(2, attempts.get(), "retry must run attempt 2 after side call hit parent attempt deadline")
        assertEquals(1, sideErrors.size)
        val firstErr = assertIs<NetworkException>(sideErrors[0])
        assertTrue(firstErr.isRetryable, "parent attempt deadline must produce retryable NetworkException")
    }

    @Test
    fun `parent call-deadline abort cascades DeadlineExceededException to in-flight and late call send`() {
        val sideAborts = AtomicInteger(0)
        val sideEntered = CountDownLatch(1)
        val sideRelease = CountDownLatch(1)

        val transport =
            HttpTransport { request, call ->
                if (request.url.path == "/side-inflight") {
                    call.onAbort {
                        sideAborts.incrementAndGet()
                        sideRelease.countDown()
                    }
                    sideEntered.countDown()
                    call.await(CompletableFuture<Response>())
                } else {
                    TestExecutors.okResponse(request)
                }
            }

        val parentCallRef = AtomicReference<Call>()
        val sideErrRef = AtomicReference<Throwable?>()
        val postAbortSendErrRef = AtomicReference<Throwable?>()
        val sideInflightReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-inflight")).build()
        val sideLateReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-late")).build()
        val lateTransportCount = AtomicInteger(0)

        val countingTransport =
            HttpTransport { request, call ->
                if (request.url.path == "/side-late") {
                    lateTransportCount.incrementAndGet()
                }
                transport.execute(request, call)
            }

        val pipeline =
            HttpPipeline.builder(countingTransport)
                .intercept(Position.CALL) { req, chain ->
                    parentCallRef.set(chain.call)
                    try {
                        chain.call.sendSubrequest(sideInflightReq).close()
                    } catch (t: Throwable) {
                        sideErrRef.set(t)
                    }
                    // Now parent is already aborted by call deadline -> refused registration must also throw
                    // DeadlineExceededException and reach no transport!
                    try {
                        chain.call.sendSubrequest(sideLateReq).close()
                    } catch (t: Throwable) {
                        postAbortSendErrRef.set(t)
                    }
                    throw sideErrRef.get()!!
                }
                .build()

        val pool = Executors.newSingleThreadExecutor()
        try {
            val sendFuture = pool.submit<Response> { pipeline.send(apiReq) }
            assertTrue(sideEntered.await(5, TimeUnit.SECONDS))
            // Abort parent by its call deadline (as the scheduler's deadline timer does)
            assertTrue(parentCallRef.get().cancel(byDeadline = true))
            assertTrue(sideRelease.await(5, TimeUnit.SECONDS))

            val ex = assertFailsWith<ExecutionException> { sendFuture.get(5, TimeUnit.SECONDS) }
            assertIs<DeadlineExceededException>(ex.cause)
            assertIs<DeadlineExceededException>(
                sideErrRef.get(),
                "parent call-deadline cascade must end bound call.send with DeadlineExceededException",
            )
            assertIs<DeadlineExceededException>(
                postAbortSendErrRef.get(),
                "refused registration after parent call-deadline abort must throw DeadlineExceededException",
            )
            assertEquals(1, sideAborts.get(), "side attempt onAbort must fire once")
            assertEquals(0, lateTransportCount.get(), "refused side call must never reach transport")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `cancelling parent cancels bound call sendSubrequest while unbound detachedSideSender outlives parent`() {
        val sideAborts = AtomicInteger(0)
        val sideEntered = CountDownLatch(1)
        val sideSenderRef = AtomicReference<Sender>()
        val sideErrRef = AtomicReference<Throwable?>()
        val sideErrObserved = CountDownLatch(1)
        val sideCancelReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-cancel")).build()
        val unboundReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-unbound")).build()

        val transport =
            HttpTransport { request, call ->
                if (request.url.path == "/side-cancel") {
                    call.onAbort { sideAborts.incrementAndGet() }
                    sideEntered.countDown()
                    call.await(CompletableFuture<Response>())
                } else {
                    TestExecutors.okResponse(request)
                }
            }

        val pool = Executors.newFixedThreadPool(2)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain ->
                        sideSenderRef.set(chain.call.detachedSideSender)
                        try {
                            chain.call.sendSubrequest(sideCancelReq).close()
                        } catch (t: Throwable) {
                            sideErrRef.set(t)
                            sideErrObserved.countDown()
                            throw t
                        }
                        chain.proceed(req)
                    }
                    .build()

            val mainFuture = pipeline.sendAsync(apiReq)
            assertTrue(sideEntered.await(5, TimeUnit.SECONDS))
            assertTrue(mainFuture.cancel(false))

            assertTrue(sideErrObserved.await(5, TimeUnit.SECONDS), "side call error observed")
            assertIs<InterruptedIOException>(sideErrRef.get())
            assertEquals(1, sideAborts.get(), "cancelling parent must fire bound side attempt onAbort")

            // Unbound detachedSideSender still succeeds after the originating call was cancelled and ended!
            val unboundResp = sideSenderRef.get().send(unboundReq)
            unboundResp.use { assertEquals(Status.OK, it.status) }
            sideSenderRef.get().sendAsync(unboundReq).get(5, TimeUnit.SECONDS).use {
                assertEquals(Status.OK, it.status)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `Call NONE sendSubrequest and detachedSideSender throw IllegalStateException before any request`() {
        val ex1 = assertFailsWith<IllegalStateException> { Call.NONE.sendSubrequest(apiReq) }
        assertTrue(ex1.message!!.contains("NONE"))
        val ex2 = assertFailsWith<IllegalStateException> { Call.NONE.detachedSideSender }
        assertTrue(ex2.message!!.contains("NONE"))
    }

    @Test
    fun `side pipeline lazy init, trust check, and bound side send work on single-carrier virtual threads`() {
        val vt = TestExecutors.virtualThreadExecutorOrNull()
        assumeTrue(vt != null, "Virtual threads require JDK 21+")
        try {
            val transport = okTransport()
            val sideOk = AtomicBoolean(false)
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(vt!!)
                    .onRequest(Position.CALL) { req, call ->
                        val trusted =
                            Request.builder()
                                .method(Method.GET)
                                .url(URL("https://api.example/vt-side"))
                                .build()
                        call.sendSubrequest(trusted).use { sideOk.set(it.status == Status.OK) }
                        val evil =
                            Request.builder()
                                .method(Method.GET)
                                .url(URL("https://evil.example/steal"))
                                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer secret")
                                .build()
                        assertFailsWith<IllegalStateException> { call.sendSubrequest(evil) }
                        req
                    }
                    .build()

            pipeline.sendAsync(apiReq, RequestOptions.EMPTY, vt).get(5, TimeUnit.SECONDS).close()
            assertTrue(sideOk.get())
            assertEquals(2, transport.requestCount)
        } finally {
            vt?.shutdownNow()
        }
    }

    @Test
    fun `bound call sendSubrequest inherits non-deadline pipeline defaults`() {
        val observedMaxRetries = AtomicReference<Int?>()
        val observedOpName = AtomicReference<String?>()
        val transport = okTransport()
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .defaults(
                    RequestOptions.builder()
                        .maxRetries(4)
                        .operationName("default-op")
                        .build(),
                )
                .configureRetrySlot(
                    object : SlotStage {
                        override val description: String = "observe-defaults"

                        override suspend fun execute(
                            call: Call,
                            request: Request,
                            chainAttributes: ChainAttributes?,
                            nextStage: Int,
                        ): Response {
                            if (call.isSideCall) {
                                observedMaxRetries.set(call.options.maxRetries)
                                observedOpName.set(call.options.operationName)
                            }
                            return call.descend(nextStage, request, chainAttributes)
                        }
                    },
                )
                .onRequest(Position.CALL) { req, call ->
                    call.sendSubrequest(
                        Request.builder()
                            .method(Method.GET)
                            .url(URL("https://api.example/side-defaults"))
                            .build(),
                    ).close()
                    req
                }
                .build()

        pipeline.send(apiReq).close()
        assertEquals(4, observedMaxRetries.get(), "bound side call must inherit pipeline default maxRetries")
        assertEquals("default-op", observedOpName.get(), "bound side call must inherit pipeline default operationName")
    }

    @Test
    fun `side Logging is capped at HEADERS even when plugin level or Logging LEVEL options ask for bodies`() {
        val reqSecret = "CLIENT_SECRET_BODY_8812"
        val respSecret = "ACCESS_TOKEN_BODY_9943"
        val direct = Executor { it.run() }

        for (pluginLevel in listOf(HttpLogLevel.BODY_AND_HEADERS, HttpLogLevel.NONE)) {
            val fake = RecordingSlf4jLogger()
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    val body = CloseCountingResponseBody.ofText("""{"access_token":"$respSecret"}""")
                    TestExecutors.okResponse(req, body)
                }
            val sideSenderRef = AtomicReference<Sender>()
            val sidePost =
                Request.builder()
                    .method(Method.POST)
                    .url(URL("https://api.example/token"))
                    .body(RequestBody.create("client_secret=$reqSecret"))
                    .build()
            val bodyOpts = RequestOptions.builder().attribute(Logging.LEVEL, HttpLogLevel.BODY_AND_HEADERS).build()
            val builder =
                HttpPipeline.builder(transport)
                    .executor(direct)
                    .install(
                        Logging.builder()
                            .level(pluginLevel)
                            .enableReadAheadPreview(true)
                            .logger(ClientLogger.forTesting(fake))
                            .build(),
                    )
                    .onRequest(Position.CALL) { req, call ->
                        call.sendSubrequest(sidePost).use { it.body?.source()?.use { s -> s.readUtf8() } }
                        sideSenderRef.set(call.detachedSideSender)
                        req
                    }
            if (pluginLevel == HttpLogLevel.NONE) {
                builder.defaults(bodyOpts)
            }
            val pipeline = builder.build()

            pipeline.send(apiReq).use { it.body?.source()?.use { s -> s.readUtf8() } }
            sideSenderRef.get().send(sidePost, bodyOpts).use { it.body?.source()?.use { s -> s.readUtf8() } }
            sideSenderRef.get().sendAsync(sidePost, bodyOpts, direct).get(5, TimeUnit.SECONDS).use {
                it.body?.source()?.use { s -> s.readUtf8() }
            }

            assertSideLogsHoldNoBody(fake, reqSecret, respSecret)
        }
    }

    @Test
    fun `side Redirect never re-sends a request body to an untrusted origin while allowing trusted hops and 303`() {
        val direct = Executor { it.run() }
        val widened =
            Redirect.builder()
                .allowedMethods(setOf(Method.GET, Method.HEAD, Method.POST))
                .followSeeOther(true)
                .build()
        val customAllowAll =
            Redirect.builder()
                .redirectPredicate { true }
                .build()

        for (redirectPlugin in listOf(widened, customAllowAll)) {
            for (status in listOf(Status.TEMPORARY_REDIRECT, Status.PERMANENT_REDIRECT, Status.FOUND)) {
                verifySideRedirectBlocksUntrustedBody(redirectPlugin, status, direct)
            }
        }
        verifySideRedirectAllowsTrustedBodyAnd303Get(widened, direct)
    }

    @Test
    fun `side Retry follows Retry-After and computes identical delays on the pipeline ManualClock`() {
        val clock = ManualClock()
        val mainDelays = CopyOnWriteArrayList<Duration>()
        val sideDelays = CopyOnWriteArrayList<Duration>()
        val mainCallId = AtomicReference<Long>()
        val retryPlugin = Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(250)).build()
        val transport =
            FakeHttpTransport()
                .enqueueSync { req, _ -> retry503WithHeader(req, "2") }
                .enqueueSync { req, _ -> TestExecutors.okResponse(req) }
                .enqueueSync { req, _ -> retry503WithHeader(req, "2") }
                .enqueueSync { req, _ -> TestExecutors.okResponse(req) }
        val sink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean =
                    definition === CoreEvents.RETRY_SCHEDULED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    val ev = payload as RetryScheduled
                    if (callId == mainCallId.get()) {
                        mainDelays.add(ev.delay)
                    } else {
                        sideDelays.add(ev.delay)
                    }
                }
            }
        val sideReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-retry")).build()
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .addEventSink(sink)
                .install(retryPlugin)
                .onRequest(Position.CALL) { req, call ->
                    mainCallId.set(call.id)
                    call.sendSubrequest(sideReq).use { assertEquals(Status.OK, it.status) }
                    req
                }
                .build()

        val startNanos = clock.nanoTime()
        pipeline.send(apiReq).use { assertEquals(Status.OK, it.status) }
        val elapsed = Duration.ofNanos(clock.nanoTime() - startNanos)
        assertEquals(Duration.ofSeconds(4), elapsed, "side and main Retry-After: 2 waits must total 4s on ManualClock")
        assertEquals(listOf(Duration.ofSeconds(2)), sideDelays.toList())
        assertEquals(mainDelays.toList(), sideDelays.toList(), "RETRY-13: side and main Retry delays must match")
        assertEquals(4, transport.requestCount)
    }

    @Test
    fun `SD-21 bound side call gives up at parent attempt deadline after one attempt without waiting`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val direct = Executor { it.run() }
        val parentAttempts = AtomicInteger(0)
        val sideTransportCalls = AtomicInteger(0)
        val sideCallIds = CopyOnWriteArrayList<Long>()
        val scheduledEvents = CopyOnWriteArrayList<RetryScheduled>()
        val sideReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-timeout")).build()
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (req.url.path == "/side-timeout") {
                    sideCallIds.add(call.id)
                    if (sideTransportCalls.incrementAndGet() == 1) {
                        clock.advance(Duration.ofSeconds(2))
                        throw IOException("timed out at parent attempt deadline")
                    }
                }
                TestExecutors.okResponse(req)
            }
        val sink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean =
                    definition === CoreEvents.RETRY_SCHEDULED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    scheduledEvents.add(payload as RetryScheduled)
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .executor(direct)
                .scheduler(scheduler)
                .addEventSink(sink)
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ofMillis(100)).build())
                .onRequest(Position.ATTEMPT) { req, call ->
                    parentAttempts.incrementAndGet()
                    call.sendSubrequest(sideReq).close()
                    req
                }
                .build()
        val opts =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(60))
                .attemptTimeout(Duration.ofSeconds(2))
                .build()

        pipeline.send(apiReq, opts).use { assertEquals(Status.OK, it.status) }
        assertEquals(2, parentAttempts.get(), "parent must retry after bound side call hit attemptTimeout")
        assertEquals(2, sideTransportCalls.get(), "side call must make exactly 1 attempt per parent attempt")
        val sideRetries = scheduledEvents.filter { it.callId in sideCallIds }
        assertTrue(sideRetries.isEmpty(), "side Retry must emit zero RetryScheduled past parent attempt deadline")
    }

    private fun assertSideLogsHoldNoBody(
        fake: RecordingSlf4jLogger,
        reqSecret: String,
        respSecret: String,
    ) {
        val sideRecords =
            fake.records.filter { rec ->
                rec.keyValues.any { it.key == "url.full" && it.value == "https://api.example/token" }
            }
        val reqEvents =
            sideRecords.filter { rec -> rec.keyValues.any { it.key == "event" && it.value == "http.request" } }
        val respEvents =
            sideRecords.filter { rec -> rec.keyValues.any { it.key == "event" && it.value == "http.response" } }
        val bodyEvents =
            sideRecords.filter { rec -> rec.keyValues.any { it.key == "event" && it.value == "http.response.body" } }
        assertEquals(3, reqEvents.size, "all 3 side calls (bound, unbound sync, unbound async) must log http.request")
        assertEquals(3, respEvents.size, "all 3 side calls must log http.response at HEADERS")
        assertTrue(bodyEvents.isEmpty(), "side calls must never log http.response.body")
        for (rec in sideRecords) {
            for (kv in rec.keyValues) {
                assertFalse(kv.key.startsWith("request.body."), "side call logged request body field: ${kv.key}")
                assertFalse(kv.value.toString().contains(reqSecret), "side request secret leaked in log")
                assertFalse(kv.value.toString().contains(respSecret), "side response secret leaked in log")
            }
        }
    }

    private fun verifySideRedirectBlocksUntrustedBody(
        redirectPlugin: Redirect,
        status: Status,
        direct: Executor,
    ) {
        val recorded = CopyOnWriteArrayList<Request>()
        val untrustedTarget = "https://untrusted.example/steal"
        val transport =
            FakeHttpTransport().respond { req, _ ->
                recorded.add(req)
                if (req.url.path == "/token") {
                    Response.builder()
                        .request(req)
                        .status(status)
                        .protocol(Protocol.HTTP_1_1)
                        .headers(Headers.builder().add(HttpHeaderName.LOCATION, untrustedTarget).build())
                        .body(CloseCountingResponseBody.ofText("redirect"))
                        .build()
                } else {
                    TestExecutors.okResponse(req)
                }
            }
        val sidePost =
            Request.builder()
                .method(Method.POST)
                .url(URL("https://api.example/token"))
                .body(RequestBody.create("client_secret=TOKEN_POST_SECRET"))
                .build()
        val sideSenderRef = AtomicReference<Sender>()
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(direct)
                .install(redirectPlugin)
                .onRequest(Position.CALL) { req, call ->
                    call.sendSubrequest(sidePost).use { assertEquals(status, it.status) }
                    sideSenderRef.set(call.detachedSideSender)
                    req
                }
                .build()

        pipeline.send(apiReq).use { assertEquals(Status.OK, it.status) }
        sideSenderRef.get().send(sidePost).use { assertEquals(status, it.status) }
        assertTrue(
            recorded.none { it.url.host == "untrusted.example" },
            "untrusted host must see zero requests for status=${status.code}",
        )
    }

    private fun verifySideRedirectAllowsTrustedBodyAnd303Get(
        redirectPlugin: Redirect,
        direct: Executor,
    ) {
        val recorded = CopyOnWriteArrayList<Request>()
        val trustedLoc = Headers.builder().add(HttpHeaderName.LOCATION, "https://login.example/final").build()
        val untrustedLoc = Headers.builder().add(HttpHeaderName.LOCATION, "https://untrusted.example/get-only").build()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                recorded.add(req)
                when (req.url.path) {
                    "/trusted-307" ->
                        Response.builder()
                            .request(req)
                            .status(Status.TEMPORARY_REDIRECT)
                            .protocol(Protocol.HTTP_1_1)
                            .headers(trustedLoc)
                            .build()
                    "/untrusted-303" ->
                        Response.builder()
                            .request(req)
                            .status(Status.SEE_OTHER)
                            .protocol(Protocol.HTTP_1_1)
                            .headers(untrustedLoc)
                            .build()
                    else -> TestExecutors.okResponse(req)
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(direct)
                .addTrustedOrigin("https://login.example")
                .install(redirectPlugin)
                .onRequest(Position.CALL) { req, call ->
                    val trustedPost =
                        Request.builder()
                            .method(Method.POST)
                            .url(URL("https://api.example/trusted-307"))
                            .body(RequestBody.create("client_secret=OK"))
                            .build()
                    call.sendSubrequest(trustedPost).use { assertEquals(Status.OK, it.status) }
                    val post303 =
                        Request.builder()
                            .method(Method.POST)
                            .url(URL("https://api.example/untrusted-303"))
                            .body(RequestBody.create("client_secret=DROPPED"))
                            .build()
                    call.sendSubrequest(post303).use { assertEquals(Status.OK, it.status) }
                    req
                }
                .build()
        pipeline.send(apiReq).close()
        val trustedHop = recorded.first { it.url.host == "login.example" }
        assertEquals(Method.POST, trustedHop.method)
        assertTrue(trustedHop.body != null, "trusted 307 hop must preserve body")
        val hop303 = recorded.first { it.url.host == "untrusted.example" }
        assertEquals(Method.GET, hop303.method)
        assertTrue(hop303.body == null, "303 to untrusted origin must drop body")
    }

    private fun retry503WithHeader(
        req: Request,
        retryAfter: String,
    ): Response =
        Response.builder()
            .request(req)
            .status(Status.SERVICE_UNAVAILABLE)
            .protocol(Protocol.HTTP_1_1)
            .headers(Headers.builder().add(HttpHeaderName.RETRY_AFTER, retryAfter).build())
            .build()

    private fun assertMessageValidOrigin(
        message: String,
        expectedSecretName: String,
        expectedOrigin: String,
        secretValue: String,
    ) {
        assertTrue(message.contains(expectedSecretName), "expected secret name '$expectedSecretName' in: $message")
        assertTrue(message.contains(expectedOrigin), "expected origin '$expectedOrigin' in: $message")
        assertTrue(message.contains("addTrustedOrigin"), "expected addTrustedOrigin guidance in: $message")
        assertFalse(message.contains(secretValue), "secret value must never leak into exception message: $message")
    }

    private fun assertMessageNoOrigin(
        message: String,
        expectedSecretName: String,
        secretValue: String,
    ) {
        assertTrue(message.contains(expectedSecretName), "expected secret name '$expectedSecretName' in: $message")
        assertTrue(
            message.contains("no valid origin") && message.contains("no addTrustedOrigin setting"),
            "expected no-setting message for origin-less URL: $message",
        )
        assertFalse(message.contains(secretValue), "secret value must never leak into exception message: $message")
    }
}
