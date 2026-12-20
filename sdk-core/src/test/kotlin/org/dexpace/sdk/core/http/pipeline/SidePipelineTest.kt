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
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.events.CallFinished
import org.dexpace.sdk.core.http.pipeline.events.CallStarted
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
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
 * Tests [Call.send], [Call.sideSender], and the lazily built side pipeline (SD-52, SD-21, SD-27,
 * CALL-3, CALL-13, CALL-14, TRUST-8):
 * - lazy lock-free single-init on first use,
 * - no Auth and no handlers on side pipeline,
 * - `isSideCall = true` on `CallStarted` and `CallFinished` events,
 * - trust inheritance and SD-52(1) first-hop `IllegalStateException` (headers, query params,
 *   userinfo, origin-less URLs) vs redirect-hop stripping,
 * - bound deadlines (`call.send`: parent's `attemptTimeout` -> retryable `NetworkException`,
 *   parent's call deadline cascade & refused registration -> `DeadlineExceededException`, parent
 *   cancel -> side `onAbort` + late response closed),
 * - unbound `call.sideSender` outliving originating call with own options,
 * - `Call.NONE.send` and `Call.NONE.sideSender` rejection, and virtual-thread compatibility.
 */
class SidePipelineTest {
    private val apiReq = Request.builder().method(Method.GET).url(URL("https://api.example/v1/items")).build()
    private val customKeyHeader = HttpHeaderName.fromString("X-Api-Key")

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
                .eventSink(sink)
                .onRequest(Position.CALL) { req, call ->
                    callHookCalls.incrementAndGet()
                    call.send(sideReq).close()
                    unboundSenderRef.set(call.sideSender)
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
        // Bound call.send finishes before the enclosing main call finishes; unbound sideSender runs third.
        assertEquals(listOf(true, false, true), finishedEvents.map { it.isSideCall })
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
                        .secretHeader(customKeyHeader)
                        .secretQueryParameter("api_key")
                        .onRequest(Position.CALL) { req, call ->
                            verifyUntrustedSideSecretsRejected(call)
                            val publicSide =
                                Request.builder().method(Method.GET).url(URL("https://public.example/ok")).build()
                            call.send(publicSide).close()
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
        val ex1 = assertFailsWith<IllegalStateException> { call.send(evilWithAuth) }
        assertMessageValidOrigin(ex1.message!!, "Authorization", "https://login.example", secretVal)
        val ex1b = assertFailsWith<IllegalStateException> { call.sideSender.send(evilWithAuth) }
        assertMessageValidOrigin(ex1b.message!!, "Authorization", "https://login.example", secretVal)
        val asyncEx =
            assertFailsWith<ExecutionException> {
                call.sideSender.sendAsync(evilWithAuth).get(5, TimeUnit.SECONDS)
            }
        assertIs<IllegalStateException>(asyncEx.cause)
        assertMessageValidOrigin(asyncEx.cause!!.message!!, "Authorization", "https://login.example", secretVal)

        val evilCustom =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://other.example/x"))
                .addHeader(customKeyHeader, secretVal)
                .build()
        val ex2 = assertFailsWith<IllegalStateException> { call.send(evilCustom) }
        assertMessageValidOrigin(
            ex2.message!!,
            customKeyHeader.caseSensitiveName,
            "https://other.example",
            secretVal,
        )

        val evilQuery =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://other.example/q?safe=1;api%5Fkey=$querySecret"))
                .build()
        val ex3 = assertFailsWith<IllegalStateException> { call.send(evilQuery) }
        assertMessageValidOrigin(ex3.message!!, "api_key", "https://other.example", querySecret)

        val evilUserinfo =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://bob@corp:$passSecret@other.example/u"))
                .build()
        val ex4 = assertFailsWith<IllegalStateException> { call.send(evilUserinfo) }
        assertMessageNoOrigin(ex4.message!!, "userinfo", passSecret)

        val lookalike =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://\u0131bm.example/x"))
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer $secretVal")
                .build()
        val ex5 = assertFailsWith<IllegalStateException> { call.send(lookalike) }
        assertMessageNoOrigin(ex5.message!!, "Authorization", secretVal)

        val singleUserinfo =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://user:$passSecret@other.example/u"))
                .build()
        val ex6 = assertFailsWith<IllegalStateException> { call.send(singleUserinfo) }
        assertMessageValidOrigin(ex6.message!!, "userinfo", "https://other.example", passSecret)
    }

    @Test
    fun `copied response request after Auth stamp is rejected on untrusted host and allowed with trustOrigin`() {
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

        // Without trustOrigin("https://login.example"): copying response.request to login.example throws
        val transport1 = okTransport()
        val pipe1 =
            HttpPipeline.builder(transport1)
                .configureAuthSlot(authSlot)
                .onResponse(Position.CALL) { resp, call ->
                    val copiedToEvil = resp.request.newBuilder().url(URL("https://login.example/hook")).build()
                    assertFailsWith<IllegalStateException> { call.send(copiedToEvil) }
                    assertFailsWith<IllegalStateException> { call.sideSender.send(copiedToEvil) }
                    resp
                }
                .build()
        pipe1.send(apiReq).close()
        assertEquals(1, transport1.requestCount, "evil copied request must never reach transport")

        // With trustOrigin("https://login.example"): token POST with Authorization succeeds via send & sideSender
        val transport2 = okTransport()
        val pipe2 =
            HttpPipeline.builder(transport2)
                .trustOrigin("https://login.example")
                .onRequest(Position.CALL) { req, call ->
                    val tokenPost =
                        Request.builder()
                            .method(Method.POST)
                            .url(URL("https://login.example/token"))
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Basic $secretVal")
                            .build()
                    call.send(tokenPost).close()
                    call.sideSender.send(tokenPost).close()
                    req
                }
                .build()
        pipe2.send(apiReq).close()
        assertEquals(3, transport2.requestCount, "trusted origin must allow side requests carrying secrets")
    }

    @Test
    fun `side call redirect hop strips secrets instead of throwing and nested sideSender inherits outer trust`() {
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
                .eventSink(sink)
                .onRequest(Position.CALL) { req, call ->
                    val sameOriginSecret =
                        Request.builder()
                            .method(Method.GET)
                            .url(URL("https://api.example/start"))
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer hop-secret")
                            .build()
                    call.send(sameOriginSecret).close()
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

        // Nested pipeline's sideSender inherits BOTH outer trustRoot + outer trustOrigin + inner trustOrigin
        val nestedTransport = okTransport()
        val capturedNestedSender = AtomicReference<Sender>()
        val inner =
            HttpPipeline.builder(nestedTransport)
                .trustOrigin("https://inner-trusted.example")
                .onRequest(Position.CALL) { req, call ->
                    capturedNestedSender.set(call.sideSender)
                    req
                }
                .build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .trustOrigin("https://outer-trusted.example")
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
        val clock = FixedClock()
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
                        call.send(sideSlowReq).close()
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
        val lateSideBody = CloseCountingResponseBody.ofText("late-side-body")
        val sideStage = CompletableFuture<Response>()

        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = error("unexpected blocking execute")

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    if (request.url.path == "/side-inflight") {
                        call.onAbort {
                            sideAborts.incrementAndGet()
                            sideRelease.countDown()
                        }
                        sideEntered.countDown()
                        return sideStage
                    }
                    return CompletableFuture.completedFuture(TestExecutors.okResponse(request))
                }
            }

        val parentCallRef = AtomicReference<Call>()
        val sideErrRef = AtomicReference<Throwable?>()
        val postAbortSendErrRef = AtomicReference<Throwable?>()
        val sideInflightReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-inflight")).build()
        val sideLateReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-late")).build()
        val lateTransportCount = AtomicInteger(0)

        val countingTransport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = transport.execute(request, call)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response>? {
                    if (request.url.path == "/side-late") {
                        lateTransportCount.incrementAndGet()
                    }
                    return transport.executeAsync(request, call)
                }
            }

        val pipeline =
            HttpPipeline.builder(countingTransport)
                .intercept(Position.CALL) { req, chain ->
                    parentCallRef.set(chain.call)
                    try {
                        chain.call.send(sideInflightReq).close()
                    } catch (t: Throwable) {
                        sideErrRef.set(t)
                    }
                    // Now parent is already aborted by call deadline -> refused registration must also throw
                    // DeadlineExceededException and reach no transport!
                    try {
                        chain.call.send(sideLateReq).close()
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

            // Late response arriving on side stage must be closed once
            sideStage.complete(TestExecutors.okResponse(sideInflightReq, lateSideBody))
            assertEquals(1, lateSideBody.closeCount, "late side response must close once")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `cancelling parent cancels bound call send while unbound sideSender outlives parent`() {
        val sideAborts = AtomicInteger(0)
        val sideEntered = CountDownLatch(1)
        val sideStage = CompletableFuture<Response>()
        val lateBody = CloseCountingResponseBody.ofText("cancelled-side")
        val sideSenderRef = AtomicReference<Sender>()
        val sideErrRef = AtomicReference<Throwable?>()
        val sideCancelReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-cancel")).build()
        val unboundReq = Request.builder().method(Method.GET).url(URL("https://api.example/side-unbound")).build()

        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = TestExecutors.okResponse(request)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    if (request.url.path == "/side-cancel") {
                        call.onAbort { sideAborts.incrementAndGet() }
                        sideEntered.countDown()
                        return sideStage
                    }
                    return CompletableFuture.completedFuture(TestExecutors.okResponse(request))
                }
            }

        val pool = Executors.newFixedThreadPool(2)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain ->
                        sideSenderRef.set(chain.call.sideSender)
                        try {
                            chain.call.send(sideCancelReq).close()
                        } catch (t: Throwable) {
                            sideErrRef.set(t)
                            throw t
                        }
                        chain.proceed(req)
                    }
                    .build()

            val mainFuture = pipeline.sendAsync(apiReq)
            assertTrue(sideEntered.await(5, TimeUnit.SECONDS))
            assertTrue(mainFuture.cancel(false))

            waitUntil { sideErrRef.get() != null }
            assertIs<InterruptedIOException>(sideErrRef.get())
            assertEquals(1, sideAborts.get(), "cancelling parent must fire bound side attempt onAbort")

            sideStage.complete(TestExecutors.okResponse(sideCancelReq, lateBody))
            assertEquals(1, lateBody.closeCount, "late side response must close once")

            // Unbound sideSender still succeeds after the originating call was cancelled and ended!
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
    fun `Call NONE send and sideSender throw IllegalStateException before any request`() {
        val ex1 = assertFailsWith<IllegalStateException> { Call.NONE.send(apiReq) }
        assertTrue(ex1.message!!.contains("NONE"))
        val ex2 = assertFailsWith<IllegalStateException> { Call.NONE.sideSender }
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
                        call.send(trusted).use { sideOk.set(it.status == Status.OK) }
                        val evil =
                            Request.builder()
                                .method(Method.GET)
                                .url(URL("https://evil.example/steal"))
                                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer secret")
                                .build()
                        assertFailsWith<IllegalStateException> { call.send(evil) }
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
    fun `bound call send inherits non-deadline pipeline defaults`() {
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
                    call.send(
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

    private fun assertMessageValidOrigin(
        message: String,
        expectedSecretName: String,
        expectedOrigin: String,
        secretValue: String,
    ) {
        assertTrue(message.contains(expectedSecretName), "expected secret name '$expectedSecretName' in: $message")
        assertTrue(message.contains(expectedOrigin), "expected origin '$expectedOrigin' in: $message")
        assertTrue(message.contains("trustOrigin"), "expected trustOrigin guidance in: $message")
        assertFalse(message.contains(secretValue), "secret value must never leak into exception message: $message")
    }

    private fun assertMessageNoOrigin(
        message: String,
        expectedSecretName: String,
        secretValue: String,
    ) {
        assertTrue(message.contains(expectedSecretName), "expected secret name '$expectedSecretName' in: $message")
        assertTrue(
            message.contains("no valid origin") && message.contains("no trustOrigin setting"),
            "expected no-setting message for origin-less URL: $message",
        )
        assertFalse(message.contains(secretValue), "secret value must never leak into exception message: $message")
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            Thread.sleep(5L)
        }
    }
}
