/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.events.AuthChallenged
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.core.testing.recordingEventSink
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for non-blocking [Authenticator.onChallengeAsync], [HttpBearerAuthenticator] 401 refresh
 * on single-threaded executors, [BearerTokenCache] failure/clock/saturation hardening,
 * [ApiKeyAuthenticator] construction validation, and [Auth.Builder.defaultSecurity] clearing.
 */
@Timeout(30)
class AuthChallengeAndHardeningTest {
    // ---- Non-blocking onChallengeAsync & single-threaded executor deadlock regression ---------

    @Test
    fun `401 Bearer refresh via getTokenAsync and sender sendAsync does not deadlock a single-threaded executor`() {
        val singleThread = Executors.newSingleThreadExecutor()
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val tokenFetches = AtomicInteger(0)
            val transport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response = error("executeAsync should run")

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> {
                        if (request.url.path == "/token") {
                            val n = tokenFetches.incrementAndGet()
                            return CompletableFuture.completedFuture(
                                Response.builder()
                                    .request(request)
                                    .status(Status.OK)
                                    .protocol(Protocol.HTTP_1_1)
                                    .body(CloseCountingResponseBody.ofText("tok-$n"))
                                    .build(),
                            )
                        }
                        val auth = request.headers.get(HttpHeaderName.AUTHORIZATION)
                        return if (auth == "Bearer tok-1") {
                            CompletableFuture.completedFuture(unauthorizedBearer(request))
                        } else {
                            CompletableFuture.completedFuture(okResponse(request))
                        }
                    }
                }
            val credential =
                object : TokenCredential {
                    override fun getToken(
                        request: TokenRequest,
                        sender: Sender,
                    ): BearerToken = error("getTokenAsync should run")

                    override fun getTokenAsync(
                        request: TokenRequest,
                        sender: Sender,
                    ): CompletionStage<BearerToken> =
                        sender.sendAsync(Request.builder().get().url("https://api.example/token").build())
                            .thenApply { resp -> resp.use { BearerToken(checkNotNull(it.body).string(), null) } }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(singleThread)
                    .scheduler(scheduler)
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", credential))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            val options = RequestOptions.builder().timeout(Duration.ofSeconds(10)).build()
            pipeline.sendAsync(getRequest("https://api.example/resource"), options)
                .get(5, TimeUnit.SECONDS)
                .use { response ->
                    assertEquals(200, response.status.code)
                    assertEquals("Bearer tok-2", response.request.headers.get(HttpHeaderName.AUTHORIZATION))
                }
            assertEquals(2, tokenFetches.get())
        } finally {
            scheduler.shutdownNow()
            singleThread.shutdownNow()
        }
    }

    @Test
    fun `onChallengeAsync non-null stage is awaited without invoking blocking onChallenge`() {
        val asyncCalls = AtomicInteger(0)
        val syncCalls = AtomicInteger(0)
        val custom =
            object : Authenticator {
                override val scheme: String = "custom"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Custom old").build()

                override fun onChallenge(
                    rejected: Request,
                    response: Response,
                    call: Call,
                    scopes: List<String>,
                ): Request? {
                    syncCalls.incrementAndGet()
                    error("blocking onChallenge must not run when onChallengeAsync returns non-null")
                }

                override fun onChallengeAsync(
                    rejected: Request,
                    response: Response,
                    call: Call,
                    scopes: List<String>,
                ): CompletionStage<Request?> {
                    asyncCalls.incrementAndGet()
                    return CompletableFuture.completedFuture(
                        rejected.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Custom fresh").build(),
                    )
                }
            }
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.headers.get(HttpHeaderName.AUTHORIZATION) == "Custom old") {
                    unauthorizedBearer(req)
                } else {
                    okResponse(req)
                }
            }
        val pool = Executors.newFixedThreadPool(2)
        try {
            val auth =
                Auth.builder()
                    .addAuthenticator(custom)
                    .defaultSecurity(SecurityRequirement.of("custom"))
                    .build()
            val pipeline = HttpPipeline.builder(transport).executor(pool).install(auth).build()

            pipeline.send(getRequest()).use { assertEquals(200, it.status.code) }
            pipeline.sendAsync(getRequest()).get(5, TimeUnit.SECONDS).use { assertEquals(200, it.status.code) }
            assertEquals(2, asyncCalls.get())
            assertEquals(0, syncCalls.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `onChallengeAsync completing with null declines and advances to the next authenticator`() {
        val events = CopyOnWriteArrayList<Any>()
        val firstDeclinesAsync =
            object : Authenticator {
                override val scheme: String = "first"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request = request.newBuilder().addHeader("X-First", "1").build()

                override fun onChallenge(
                    rejected: Request,
                    response: Response,
                    call: Call,
                    scopes: List<String>,
                ): Request? = error("onChallenge must not run when onChallengeAsync returns completed null")

                override fun onChallengeAsync(
                    rejected: Request,
                    response: Response,
                    call: Call,
                    scopes: List<String>,
                ): CompletionStage<Request?> = CompletableFuture.completedFuture(null)
            }
        val secondHandles =
            object : Authenticator {
                override val scheme: String = "second"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Second old").build()

                override fun onChallengeAsync(
                    rejected: Request,
                    response: Response,
                    call: Call,
                    scopes: List<String>,
                ): CompletionStage<Request?> =
                    CompletableFuture.completedFuture(
                        rejected.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Second new").build(),
                    )
            }
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.headers.get(HttpHeaderName.AUTHORIZATION) == "Second old") {
                    unauthorizedBearer(req)
                } else {
                    okResponse(req)
                }
            }
        val security =
            SecurityRequirement.builder()
                .addAlternative(mapOf("first" to emptyList(), "second" to emptyList()))
                .build()
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(recordingEventSink(events))
                .install(
                    Auth.builder()
                        .addAuthenticator(firstDeclinesAsync)
                        .addAuthenticator(secondHandles)
                        .defaultSecurity(security)
                        .build(),
                )
                .build()

        pipeline.send(getRequest()).use { resp ->
            assertEquals(200, resp.status.code)
            assertEquals("Second new", resp.request.headers.get(HttpHeaderName.AUTHORIZATION))
        }
        val challenged = events.filterIsInstance<AuthChallenged>().single()
        assertEquals("second", challenged.scheme)
        assertTrue(challenged.isReplayed)
    }

    @Test
    fun `onChallengeAsync failure closes the open 401 and emits error`() {
        val body401 = CloseCountingResponseBody.ofText("unauthorized")
        val events = CopyOnWriteArrayList<Any>()
        val failingAsync =
            object : Authenticator {
                override val scheme: String = "fail"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Fail tok").build()

                override fun onChallengeAsync(
                    rejected: Request,
                    response: Response,
                    call: Call,
                    scopes: List<String>,
                ): CompletionStage<Request?> = Futures.failed(IOException("refresh failed"))
            }
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.UNAUTHORIZED)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(Headers.builder().add(HttpHeaderName.WWW_AUTHENTICATE, "Bearer").build())
                    .body(body401)
                    .build()
            }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .executor(pool)
                    .addEventSink(recordingEventSink(events))
                    .install(
                        Auth.builder()
                            .addAuthenticator(failingAsync)
                            .defaultSecurity(SecurityRequirement.of("fail"))
                            .build(),
                    )
                    .build()

            val err = assertFailsWith<Throwable> { pipeline.sendAsync(getRequest()).get(5, TimeUnit.SECONDS) }
            org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(Futures.unwrap(err))
            assertEquals(1, body401.closeCount, "401 response body must be closed when onChallengeAsync fails")
            val challenged = events.filterIsInstance<AuthChallenged>().single()
            assertEquals("error", challenged.reason)
            assertFalse(challenged.isReplayed)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `HttpBearerAuthenticator onChallengeAsync returns fresh completed null on non-Bearer or missing Auth`() {
        val fetches = AtomicInteger(0)
        val credential =
            TokenCredential { _, _ ->
                BearerToken("tok-${fetches.incrementAndGet()}", null)
            }
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val reqNoAuth = getRequest()
        val reqWithAuth = reqNoAuth.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Bearer tok-1").build()
        val basic401 =
            Response.builder()
                .request(reqWithAuth)
                .status(Status.UNAUTHORIZED)
                .protocol(Protocol.HTTP_1_1)
                .headers(Headers.builder().add(HttpHeaderName.WWW_AUTHENTICATE, "Basic realm=\"r\"").build())
                .build()
        val bearer401 = unauthorizedBearer(reqNoAuth)

        val stage1 = bearer.onChallengeAsync(reqWithAuth, basic401, Call.NONE, emptyList()).toCompletableFuture()
        assertTrue(stage1.isDone)
        assertNull(stage1.getNow(reqWithAuth))
        // Mutating a returned future must not poison later declines.
        stage1.obtrudeValue(reqWithAuth)

        val stage2 = bearer.onChallengeAsync(reqWithAuth, basic401, Call.NONE, emptyList()).toCompletableFuture()
        assertTrue(stage2.isDone)
        assertNull(stage2.getNow(reqWithAuth))

        val stage3 = bearer.onChallengeAsync(reqNoAuth, bearer401, Call.NONE, emptyList()).toCompletableFuture()
        assertTrue(stage3.isDone)
        assertNull(stage3.getNow(reqNoAuth))
        assertEquals(0, fetches.get())
    }

    // ---- BearerTokenCache hardening: throwing Clock, Instant.MAX saturation, scheme in error --

    @Test
    fun `throwing Clock now in validateAndFinish fails async and sync futures without hanging`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            for (useAsyncCredential in listOf(false, true)) {
                val nowCalls = AtomicInteger(0)
                val throwingClock =
                    testClock(
                        nowFn = {
                            if (nowCalls.incrementAndGet() >= 2) {
                                error("clock.now boom")
                            }
                            Instant.EPOCH
                        },
                    )
                val credential =
                    if (useAsyncCredential) {
                        object : TokenCredential {
                            override fun getToken(
                                request: TokenRequest,
                                sender: Sender,
                            ): BearerToken = error("getTokenAsync should run")

                            override fun getTokenAsync(
                                request: TokenRequest,
                                sender: Sender,
                            ): CompletionStage<BearerToken> =
                                CompletableFuture.supplyAsync(
                                    { BearerToken("tok", Instant.EPOCH.plusSeconds(60)) },
                                    pool,
                                )
                        }
                    } else {
                        TokenCredential { _, _ -> BearerToken("tok", Instant.EPOCH.plusSeconds(60)) }
                    }
                val bearer = HttpBearerAuthenticator("oauth", credential)
                val auth =
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build()
                val pipeline =
                    HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                        .clock(throwingClock)
                        .executor(pool)
                        .install(auth)
                        .build()

                val err = assertFailsWith<Throwable> { pipeline.sendAsync(getRequest()).get(5, TimeUnit.SECONDS) }
                val cause = Futures.unwrap(err)
                assertIs<IllegalStateException>(cause, "asyncCred=$useAsyncCredential got $cause")
                assertEquals("clock.now boom", cause.message)
                assertFalse(bearer.hasInFlight(emptyList()))
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `throwing Clock now on authenticateAsync entry returns failed stage instead of throwing synchronously`() {
        val brokenClock = testClock(nowFn = { error("entry clock boom") })
        val bearer = HttpBearerAuthenticator("oauth", TokenCredential { _, _ -> BearerToken("tok", null) })
        val pool = Executors.newSingleThreadExecutor()
        try {
            val auth =
                Auth.builder()
                    .addAuthenticator(bearer)
                    .defaultSecurity(SecurityRequirement.of("oauth"))
                    .build()
            val pipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                    .clock(brokenClock)
                    .executor(pool)
                    .install(auth)
                    .build()

            val future = pipeline.sendAsync(getRequest())
            val err = assertFailsWith<Throwable> { future.get(5, TimeUnit.SECONDS) }
            assertEquals("entry clock boom", Futures.unwrap(err).message)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `throwing Clock nanoTime during async waiter failure handling detaches waiter and fails future`() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val fetchEntered = CountDownLatch(1)
            val segmentParked = CountDownLatch(1)
            val failMonotonic = AtomicBoolean(false)
            val scheduler = ManualScheduler()
            val flakyClock =
                testClock(
                    nowFn = { Instant.EPOCH },
                    monotonicFn = {
                        if (failMonotonic.get()) {
                            error("monotonic boom")
                        }
                        System.nanoTime()
                    },
                )
            val credential =
                TokenCredential { _, _ ->
                    fetchEntered.countDown()
                    Thread.sleep(TimeUnit.SECONDS.toMillis(5))
                    BearerToken("tok", null)
                }
            val bearer = HttpBearerAuthenticator("oauth", credential)
            val auth =
                Auth.builder()
                    .addAuthenticator(bearer)
                    .defaultSecurity(SecurityRequirement.of("oauth"))
                    .build()
            val runnerPipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                    .clock(ManualClock(Instant.EPOCH))
                    .install(auth)
                    .build()
            val waiterExecutor =
                Executor { task ->
                    pool.execute {
                        try {
                            task.run()
                        } finally {
                            segmentParked.countDown()
                        }
                    }
                }
            val waiterPipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                    .clock(flakyClock)
                    .executor(waiterExecutor)
                    .scheduler(scheduler)
                    .install(auth)
                    .build()

            val runner = pool.submit { runnerPipeline.send(getRequest()).close() }
            assertTrue(fetchEntered.await(5, TimeUnit.SECONDS))

            val asyncWaiter =
                waiterPipeline.sendAsync(
                    getRequest(),
                    RequestOptions.builder().timeout(Duration.ofSeconds(30)).build(),
                )
            assertTrue(segmentParked.await(5, TimeUnit.SECONDS))
            assertEquals(2, bearer.activeWaiterCount(emptyList()))
            assertEquals(1, scheduler.pendingCount)

            // Break nanoTime() on waiterPipeline, then cancel the inline runner so
            // handleAsyncOutcome runs canAsyncWaiterRetry -> isCallDeadlineExceededNow -> nanoTime().
            failMonotonic.set(true)
            runner.cancel(true)

            val err = assertFailsWith<Throwable> { asyncWaiter.get(5, TimeUnit.SECONDS) }
            assertEquals("monotonic boom", Futures.unwrap(err).message)
            assertEquals(0, bearer.activeWaiterCount(emptyList()))
            assertFalse(bearer.hasInFlight(emptyList()))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `throwing Clock now during retryAsyncWaiter fails waiter cleanly without hanging`() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val fetchEntered = CountDownLatch(1)
            val segmentParked = CountDownLatch(1)
            val failNow = AtomicBoolean(false)
            val flakyClock =
                testClock(
                    nowFn = {
                        if (failNow.get()) {
                            error("retry clock.now boom")
                        }
                        Instant.EPOCH
                    },
                )
            val credential =
                TokenCredential { _, _ ->
                    fetchEntered.countDown()
                    Thread.sleep(TimeUnit.SECONDS.toMillis(5))
                    BearerToken("tok", null)
                }
            val bearer = HttpBearerAuthenticator("oauth", credential)
            val auth =
                Auth.builder()
                    .addAuthenticator(bearer)
                    .defaultSecurity(SecurityRequirement.of("oauth"))
                    .build()
            val runnerPipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                    .clock(ManualClock(Instant.EPOCH))
                    .install(auth)
                    .build()
            val waiterExecutor =
                Executor { task ->
                    pool.execute {
                        try {
                            task.run()
                        } finally {
                            segmentParked.countDown()
                        }
                    }
                }
            val waiterPipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                    .clock(flakyClock)
                    .executor(waiterExecutor)
                    .install(auth)
                    .build()

            val runner = pool.submit { runnerPipeline.send(getRequest()).close() }
            assertTrue(fetchEntered.await(5, TimeUnit.SECONDS))

            val asyncWaiter = waiterPipeline.sendAsync(getRequest())
            assertTrue(segmentParked.await(5, TimeUnit.SECONDS))
            assertEquals(2, bearer.activeWaiterCount(emptyList()))

            failNow.set(true)
            runner.cancel(true)

            val err = assertFailsWith<Throwable> { asyncWaiter.get(5, TimeUnit.SECONDS) }
            assertEquals("retry clock.now boom", Futures.unwrap(err).message)
            assertEquals(0, bearer.activeWaiterCount(emptyList()))
            assertFalse(bearer.hasInFlight(emptyList()))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `ahead-of-expiry failure survives Instant MAX adjacent wall clock without overflow`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val clock = ManualClock(Instant.MAX.minusSeconds(1))
            val fetches = AtomicInteger(0)
            val credential =
                TokenCredential { _, _ ->
                    if (fetches.incrementAndGet() == 1) {
                        BearerToken("near-max-tok", Instant.MAX)
                    } else {
                        throw IOException("refresh down")
                    }
                }
            val bearer = HttpBearerAuthenticator("oauth", credential, Duration.ofSeconds(30))
            val auth =
                Auth.builder()
                    .addAuthenticator(bearer)
                    .defaultSecurity(SecurityRequirement.of("oauth"))
                    .build()
            val pipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                    .clock(clock)
                    .executor(pool)
                    .install(auth)
                    .build()

            // First call caches near-max-tok expiring at Instant.MAX.
            pipeline.sendAsync(getRequest()).get(5, TimeUnit.SECONDS).use {
                assertEquals("Bearer near-max-tok", it.request.headers.get(HttpHeaderName.AUTHORIZATION))
            }
            // Second call sees now = Instant.MAX - 1s within refreshAhead=30s (must not overflow),
            // starts detached refresh which fails and saturates proactiveRefreshPausedUntil to Instant.MAX.
            pipeline.sendAsync(getRequest()).get(5, TimeUnit.SECONDS).use {
                assertEquals("Bearer near-max-tok", it.request.headers.get(HttpHeaderName.AUTHORIZATION))
            }
            // Drain the single-threaded executor so the queued detached refresh has finished.
            pool.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(2, fetches.get())
            assertFalse(bearer.hasInFlight(emptyList()))

            // Third call while paused at Instant.MAX - 1s does NOT launch another refresh.
            pipeline.sendAsync(getRequest()).get(5, TimeUnit.SECONDS).use {
                assertEquals("Bearer near-max-tok", it.request.headers.get(HttpHeaderName.AUTHORIZATION))
            }
            assertEquals(2, fetches.get())
        } finally {
            pool.shutdownNow()
        }

        // Verify saturatingPlus boundary arithmetic directly.
        assertEquals(Instant.MAX, BearerTokenCache.saturatingPlus(Instant.MAX, Duration.ofSeconds(3)))
        assertEquals(Instant.MAX, BearerTokenCache.saturatingPlus(Instant.MAX, Duration.ofNanos(1)))
        assertEquals(Instant.MAX, BearerTokenCache.saturatingPlus(Instant.MAX.minusSeconds(1), Duration.ofSeconds(3)))
        assertEquals(Instant.MAX, BearerTokenCache.saturatingPlus(Instant.MAX.minusSeconds(1), Duration.ofSeconds(1)))
        assertEquals(Instant.MAX, BearerTokenCache.saturatingPlus(Instant.EPOCH, Duration.ofSeconds(Long.MAX_VALUE)))
    }

    @Test
    fun `ahead-of-expiry submission failure with throwing Clock now clears inFlight cleanly`() {
        var currentNow = Instant.EPOCH
        val clock = testClock(nowFn = { currentNow })
        val reject = AtomicBoolean(false)
        val rejectingExecutor =
            Executor { task ->
                if (reject.get()) {
                    throw RejectedExecutionException("pool full")
                }
                task.run()
            }
        val bearer =
            HttpBearerAuthenticator(
                "oauth",
                TokenCredential { _, _ -> BearerToken("tok", currentNow.plusSeconds(60)) },
                Duration.ofSeconds(30),
            )
        val auth =
            Auth.builder()
                .addAuthenticator(bearer)
                .defaultSecurity(SecurityRequirement.of("oauth"))
                .build()
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                .clock(clock)
                .executor(rejectingExecutor)
                .install(auth)
                .build()

        // Seed cache.
        pipeline.send(getRequest()).close()

        // Advance into refreshAhead window, reject executor submission, and fail clock.now() inside failSubmission.
        currentNow = Instant.EPOCH.plusSeconds(45)
        reject.set(true)
        var calls = 0
        val secondClock =
            testClock(
                nowFn = {
                    calls += 1
                    if (calls >= 2) {
                        error("submission clock boom")
                    }
                    currentNow
                },
            )
        val pipeline2 =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                .clock(secondClock)
                .executor(rejectingExecutor)
                .install(auth)
                .build()

        // Still-valid cached token serves cleanly even though ahead-refresh submission and clock.now() threw.
        pipeline2.send(getRequest()).use {
            assertEquals("Bearer tok", it.request.headers.get(HttpHeaderName.AUTHORIZATION))
        }
        assertFalse(bearer.hasInFlight(emptyList()))
    }

    @Test
    fun `null and already-expired token errors include the authenticator scheme name`() {
        val clock = ManualClock(Instant.EPOCH)
        val expiredBearer =
            HttpBearerAuthenticator(
                "my-oauth",
                TokenCredential { _, _ -> BearerToken("stale", clock.now().minusSeconds(1)) },
            )
        val expiredAuth =
            Auth.builder()
                .addAuthenticator(expiredBearer)
                .defaultSecurity(SecurityRequirement.of("my-oauth"))
                .build()
        val expiredPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                .clock(clock)
                .install(expiredAuth)
                .build()
        val expiredErr = assertFailsWith<IllegalStateException> { expiredPipeline.send(getRequest()) }
        assertTrue(
            expiredErr.message.orEmpty().contains("for scheme 'my-oauth'"),
            "got: ${expiredErr.message}",
        )

        val nullCred =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("getTokenAsync should run")

                @Suppress("UNCHECKED_CAST")
                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> =
                    CompletableFuture.completedFuture(null) as CompletionStage<BearerToken>
            }
        val nullBearer = HttpBearerAuthenticator("null-scheme", nullCred)
        val nullAuth =
            Auth.builder()
                .addAuthenticator(nullBearer)
                .defaultSecurity(SecurityRequirement.of("null-scheme"))
                .build()
        val nullPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                .clock(clock)
                .install(nullAuth)
                .build()
        val nullErr = assertFailsWith<IllegalStateException> { nullPipeline.send(getRequest()) }
        assertTrue(
            nullErr.message.orEmpty().contains("for scheme 'null-scheme'"),
            "got: ${nullErr.message}",
        )
    }

    @Test
    fun `direct authenticate blocking miss shares single-flight fetch and checks pre-interrupt on Call NONE`() {
        val fetches = AtomicInteger(0)
        val bearer =
            HttpBearerAuthenticator(
                "oauth",
                TokenCredential { _, _ -> BearerToken("direct-${fetches.incrementAndGet()}", null) },
            )

        // Pre-interrupted Call.NONE must fail immediately without calling credential.
        Thread.currentThread().interrupt()
        try {
            assertFailsWith<InterruptedIOException> {
                bearer.authenticate(getRequest(), Call.NONE, emptyList())
            }
            assertEquals(0, fetches.get())
        } finally {
            Thread.interrupted()
        }

        // Normal blocking miss populates cache and warms subsequent hits.
        val stamped1 = bearer.authenticate(getRequest(), Call.NONE, emptyList())
        val stamped2 = bearer.authenticate(getRequest(), Call.NONE, emptyList())
        assertEquals("Bearer direct-1", stamped1.headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals("Bearer direct-1", stamped2.headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals(1, fetches.get())
    }

    @Test
    fun `onChallengeAsync honors call deadline and cancels detached refresh when last waiter times out`() {
        val pool = Executors.newFixedThreadPool(2)
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        try {
            val fetch2Started = CountDownLatch(1)
            val fetch2Aborted = CountDownLatch(1)
            val fetches = AtomicInteger(0)
            val credential =
                TokenCredential { _, sender ->
                    val n = fetches.incrementAndGet()
                    if (n == 1) {
                        BearerToken("tok-1", null)
                    } else {
                        sender.send(Request.builder().get().url("https://api.example/token/$n").build()).use {
                            BearerToken("tok-$n", null)
                        }
                    }
                }
            val transport =
                FakeHttpTransport().respond { req, call ->
                    when {
                        req.url.path.startsWith("/token/") -> {
                            call.onAbort { fetch2Aborted.countDown() }
                            fetch2Started.countDown()
                            call.sleep(Duration.ofSeconds(10))
                            okResponse(req)
                        }
                        else -> unauthorizedBearer(req)
                    }
                }
            val bearer = HttpBearerAuthenticator("oauth", credential)
            val auth =
                Auth.builder()
                    .addAuthenticator(bearer)
                    .defaultSecurity(SecurityRequirement.of("oauth"))
                    .build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .executor(pool)
                    .scheduler(scheduler)
                    .install(auth)
                    .build()

            val options = RequestOptions.builder().timeout(Duration.ofMillis(250)).build()
            val err = assertFailsWith<Throwable> { pipeline.sendAsync(getRequest(), options).get(5, TimeUnit.SECONDS) }
            org.dexpace.sdk.core.testing.unwrapWireCause<DeadlineExceededException>(Futures.unwrap(err))
            assertTrue(fetch2Started.await(5, TimeUnit.SECONDS))
            assertTrue(fetch2Aborted.await(5, TimeUnit.SECONDS), "last waiter timeout must abort detached 401 refresh")
        } finally {
            scheduler.shutdownNow()
            pool.shutdownNow()
        }
    }

    // ---- ApiKeyAuthenticator construction validation & empty-query fast path ------------------

    @Test
    fun `ApiKeyAuthenticator header and cookie reject CR LF control and non-ASCII characters at construction`() {
        val headerName = HttpHeaderName.of("X-Api-Key")
        val badValues =
            listOf(
                "secret\r\nX-Injected: evil",
                "secret\rvalue",
                "secret\nvalue",
                "secret\u0000nul",
                "secret\u007fdel",
                "secret-café",
            )
        for (bad in badValues) {
            val headerErr =
                assertFailsWith<IllegalArgumentException>("header must reject $bad") {
                    ApiKeyAuthenticator.header("h", headerName, bad)
                }
            assertFalse(headerErr.message.orEmpty().contains("secret"), "must not leak key: ${headerErr.message}")

            val cookieKeyErr =
                assertFailsWith<IllegalArgumentException>("cookie key must reject $bad") {
                    ApiKeyAuthenticator.cookie("c", "sid", bad)
                }
            assertFalse(cookieKeyErr.message.orEmpty().contains("secret"), "must not leak key: ${cookieKeyErr.message}")

            val cookieNameErr =
                assertFailsWith<IllegalArgumentException>("cookie name must reject $bad") {
                    ApiKeyAuthenticator.cookie("c", bad, "val")
                }
            assertFalse(
                cookieNameErr.message.orEmpty().contains("secret"),
                "must not leak name: ${cookieNameErr.message}",
            )
        }

        // Horizontal tab and printable ASCII remain valid.
        val tabHeader = ApiKeyAuthenticator.header("h", headerName, "part1\tpart2")
        val stamped = tabHeader.authenticate(getRequest(), Call.NONE, emptyList())
        assertEquals("part1\tpart2", stamped.headers.get(headerName))
    }

    @Test
    fun `ApiKeyAuthenticator query handles query-less and empty-query URLs with and without fragments`() {
        val auth = ApiKeyAuthenticator.query("q", "api_key", "v")
        val cases =
            mapOf(
                "https://api.example/items" to "https://api.example/items?api_key=v",
                "https://api.example/items#frag" to "https://api.example/items?api_key=v#frag",
                "https://api.example/items?" to "https://api.example/items?api_key=v",
                "https://api.example/items?#frag" to "https://api.example/items?api_key=v#frag",
            )
        for ((input, expected) in cases) {
            val stamped = auth.authenticate(getRequest(input), Call.NONE, emptyList())
            assertEquals(expected, stamped.url.toExternalForm())
        }
    }

    // ---- Auth.Builder.defaultSecurity(null) ---------------------------------------------------

    @Test
    fun `Auth Builder defaultSecurity accepts null to clear inherited default back to anonymous`() {
        val keyHeader = HttpHeaderName.of("X-Api-Key")
        val initial =
            Auth.builder()
                .addAuthenticator(ApiKeyAuthenticator.header("k", keyHeader, "secret"))
                .defaultSecurity(SecurityRequirement.of("k"))
                .build()
        val cleared = initial.newBuilder().defaultSecurity(null).build()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline = HttpPipeline.builder(transport).install(cleared).build()

        assertTrue(pipeline.describe().contains("defaultSecurity=none"), pipeline.describe())
        pipeline.send(getRequest()).close()
        assertNull(transport.requests.single().headers.get(keyHeader))
    }

    // ---- Sync pre-interrupt / deadline fail-fast, Auth close ordering, async ambient interrupt -

    @Test
    fun `sync pipeline send with pre-interrupted thread or expired deadline fails fast without calling credential`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            for (useExecutor in listOf(false, true)) {
                val fetches = AtomicInteger(0)
                val bearer =
                    HttpBearerAuthenticator(
                        "oauth",
                        TokenCredential { _, _ -> BearerToken("tok-${fetches.incrementAndGet()}", null) },
                    )
                val clock = ManualClock(Instant.EPOCH)
                val builder =
                    HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                        .clock(clock)
                        .remove(Retry.ID)
                        .onRequest(org.dexpace.sdk.core.http.pipeline.Position.ATTEMPT) { req, _ ->
                            if (req.url.path == "/expired") {
                                clock.advance(Duration.ofSeconds(2))
                            }
                            req
                        }
                        .install(
                            Auth.builder()
                                .addAuthenticator(bearer)
                                .defaultSecurity(SecurityRequirement.of("oauth"))
                                .build(),
                        )
                if (useExecutor) {
                    builder.executor(pool)
                }
                val pipeline = builder.build()

                Thread.currentThread().interrupt()
                try {
                    org.dexpace.sdk.core.testing.assertFailsOnWire<InterruptedIOException> {
                        pipeline.send(
                            getRequest(),
                        )
                    }
                    assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must stay set")
                } finally {
                    Thread.interrupted()
                }
                assertEquals(
                    0,
                    fetches.get(),
                    "pre-interrupted sync send must not invoke credential (exec=$useExecutor)",
                )

                val expiredOpts = RequestOptions.builder().timeout(Duration.ofSeconds(1)).build()
                org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
                    pipeline.send(getRequest("https://api.example/expired"), expiredOpts)
                }
                assertEquals(0, fetches.get(), "expired sync send must not invoke credential (exec=$useExecutor)")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `Auth closes 401 response before emitting AuthChallenged on replay, non-HTTPS, and challenge error`() {
        val log = CopyOnWriteArrayList<String>()

        // 1. Replayed: close precedes AuthChallenged(replayed).
        assertNull(
            runAuthCloseOrderingCase(log, "replay") {
                it.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Custom 2").build()
            },
        )
        assertEquals(listOf("close:replay", "event:replayed"), log)

        // 2. Non-HTTPS replay: close precedes AuthChallenged(non_https), close IOException suppressed on ISE.
        val closeIo = IOException("401 close boom")
        val nonHttpsErr =
            assertIs<IllegalStateException>(
                runAuthCloseOrderingCase(log, "non_https", closeIo) {
                    Request.builder().get().url("http://api.example/v1/items").build()
                },
            )
        assertEquals(listOf("close:non_https", "event:non_https"), log)
        assertTrue(nonHttpsErr.suppressed.any { it === closeIo }, "close failure must be suppressed on non-HTTPS error")

        // 3. Challenge error: close precedes AuthChallenged(error), close VME promoted over primary IOException.
        val primaryIo = IOException("challenge boom")
        val closeVme = OutOfMemoryError("close OOM")
        val promoted = assertIs<OutOfMemoryError>(runAuthCloseOrderingCase(log, "error", closeVme) { throw primaryIo })
        assertEquals(listOf("close:error", "event:error"), log)
        assertTrue(promoted.suppressed.any { it === primaryIo }, "primary error must be suppressed on promoted VME")
    }

    private fun runAuthCloseOrderingCase(
        log: MutableList<String>,
        label: String,
        closeError: Throwable? = null,
        onChallengeAction: (Request) -> Request?,
    ): Throwable? {
        log.clear()
        var first = true
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (first) {
                    first = false
                    Response.builder()
                        .request(req)
                        .status(Status.UNAUTHORIZED)
                        .protocol(Protocol.HTTP_1_1)
                        .headers(Headers.builder().add(HttpHeaderName.WWW_AUTHENTICATE, "Bearer").build())
                        .body(recordingCloseBody(log, label, closeError))
                        .build()
                } else {
                    okResponse(req)
                }
            }
        val custom = challengeAuthenticator(onChallengeAction)
        val sink = authChallengedRecordingSink(log)
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .addTrustedOrigin("http://api.example")
                .addEventSink(sink)
                .install(
                    Auth.builder()
                        .addAuthenticator(custom)
                        .defaultSecurity(SecurityRequirement.of("custom"))
                        .build(),
                )
                .build()
        return try {
            pipeline.send(getRequest()).close()
            null
        } catch (t: Throwable) {
            t
        }
    }

    private fun recordingCloseBody(
        log: MutableList<String>,
        label: String,
        closeError: Throwable?,
    ): org.dexpace.sdk.core.http.response.ResponseBody =
        object : org.dexpace.sdk.core.http.response.ResponseBody() {
            override fun mediaType() = null

            override fun contentLength(): Long = 0L

            override fun source() = Io.provider.source(ByteArray(0))

            override fun close() {
                log.add("close:$label")
                if (closeError != null) {
                    throw closeError
                }
            }
        }

    private fun challengeAuthenticator(onChallengeAction: (Request) -> Request?): Authenticator =
        object : Authenticator {
            override val scheme: String = "custom"

            override fun authenticate(
                request: Request,
                call: Call,
                scopes: List<String>,
            ): Request = request

            override fun onChallenge(
                rejected: Request,
                response: Response,
                call: Call,
                scopes: List<String>,
            ): Request? = onChallengeAction(rejected)
        }

    private fun authChallengedRecordingSink(log: MutableList<String>): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = true

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                if (payload is AuthChallenged) {
                    log.add("event:${payload.reason}")
                }
            }
        }

    @Test
    fun `BearerTokenCache isCallerBoundFailure ignores ambient thread interrupt on async call`() {
        val syncCall = Call(id = 1L, options = RequestOptions.EMPTY, clock = ManualClock())
        val asyncCall = Call(id = 2L, options = RequestOptions.EMPTY, clock = ManualClock()).apply { markAsync() }
        val ioInterrupt = InterruptedIOException("upstream reset")

        Thread.currentThread().interrupt()
        try {
            assertTrue(
                BearerTokenCache.isCallerBoundFailure(ioInterrupt, syncCall),
                "sync call must treat interrupted thread + cancellation IO as caller-bound",
            )
            assertFalse(
                BearerTokenCache.isCallerBoundFailure(ioInterrupt, asyncCall),
                "async call must ignore ambient thread interrupt when not cancelled",
            )
            assertTrue(
                BearerTokenCache.canSyncWaiterRetry(asyncCall),
                "async waiter must ignore ambient thread interrupt when deciding retry",
            )
            assertFalse(
                BearerTokenCache.canSyncWaiterRetry(syncCall),
                "sync waiter must stop retrying when its thread is interrupted",
            )
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `BearerTokenCache attachAsyncTokenStage reports VirtualMachineError to thread uncaught handler`() {
        val fatal = OutOfMemoryError("stage-oom")
        val failNow = AtomicBoolean(false)
        val reported = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val reportedLatch = CountDownLatch(1)
        val stageFuture = CompletableFuture<BearerToken>()
        val flakyClock =
            testClock(
                nowFn = {
                    if (failNow.get()) {
                        throw fatal
                    }
                    Instant.EPOCH
                },
            )
        val credential =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = throw UnsupportedOperationException()

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> = stageFuture
            }
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .clock(flakyClock)
                .executor(Executor(Runnable::run))
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()
        val call =
            Call(
                id = 6021L,
                options = RequestOptions.EMPTY,
                clock = flakyClock,
                plan = pipeline.plan,
                initialRequest = getRequest(),
            ).apply { markAsync() }
        val waiter = bearer.authenticateAsync(getRequest(), call, emptyList()).toCompletableFuture()

        // Flip clock to throw fatal only after authenticateAsync has attached to stageFuture.
        failNow.set(true)
        val completer =
            Thread {
                stageFuture.complete(BearerToken("tok", Instant.parse("2030-01-01T00:00:00Z")))
            }.apply {
                uncaughtExceptionHandler =
                    Thread.UncaughtExceptionHandler { _, e ->
                        reported.set(e)
                        reportedLatch.countDown()
                    }
            }
        completer.start()
        completer.join(5_000)

        assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "reportFatal must invoke handler")
        assertSame(fatal, reported.get())
        val failure =
            assertFailsWith<java.util.concurrent.ExecutionException> {
                waiter.get(5, TimeUnit.SECONDS)
            }
        assertSame(fatal, failure.cause)
    }

    @Test
    fun `BearerTokenCache attachAsyncListener reports VirtualMachineError to thread uncaught handler`() {
        val fatal = OutOfMemoryError("listener-oom")
        val reported = java.util.concurrent.atomic.AtomicReference<Throwable>()
        val reportedLatch = CountDownLatch(1)
        val fetchEntered = CountDownLatch(1)
        val failNow = AtomicBoolean(false)
        val flakyClock =
            testClock(
                nowFn = {
                    if (failNow.get()) {
                        throw fatal
                    }
                    Instant.EPOCH
                },
            )
        val credential =
            TokenCredential { _, _ ->
                fetchEntered.countDown()
                Thread.sleep(TimeUnit.SECONDS.toMillis(5))
                BearerToken("tok", null)
            }
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val auth =
            Auth.builder()
                .addAuthenticator(bearer)
                .defaultSecurity(SecurityRequirement.of("oauth"))
                .build()
        val runnerPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                .clock(ManualClock(Instant.EPOCH))
                .install(auth)
                .build()
        val waiterPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                .clock(flakyClock)
                .executor(Executor(Runnable::run))
                .install(auth)
                .build()

        // Run the blocking fetch on a dedicated thread with a recording uncaught-exception handler;
        // interrupting it causes sharedOutcome to complete on that thread and trigger attachAsyncListener.
        val runnerThread =
            Thread {
                runCatching { runnerPipeline.send(getRequest()).close() }
            }.apply {
                uncaughtExceptionHandler =
                    Thread.UncaughtExceptionHandler { _, e ->
                        reported.set(e)
                        reportedLatch.countDown()
                    }
            }
        runnerThread.start()
        assertTrue(fetchEntered.await(5, TimeUnit.SECONDS))

        val waiterCall =
            Call(
                id = 6022L,
                options = RequestOptions.EMPTY,
                clock = flakyClock,
                plan = waiterPipeline.plan,
                initialRequest = getRequest(),
            ).apply { markAsync() }
        val waiter = bearer.authenticateAsync(getRequest(), waiterCall, emptyList()).toCompletableFuture()
        assertEquals(2, bearer.activeWaiterCount(emptyList()))

        failNow.set(true)
        runnerThread.interrupt()
        runnerThread.join(5_000)

        assertTrue(reportedLatch.await(5, TimeUnit.SECONDS), "reportFatal must invoke handler")
        assertSame(fatal, reported.get())
        val failure =
            assertFailsWith<java.util.concurrent.ExecutionException> {
                waiter.get(5, TimeUnit.SECONDS)
            }
        assertSame(fatal, failure.cause)
    }

    // ---- Helpers ------------------------------------------------------------------------------

    private fun testClock(
        nowFn: () -> Instant,
        monotonicFn: () -> Long = { System.nanoTime() },
    ): Clock =
        object : Clock {
            override fun now(): Instant = nowFn()

            override fun nanoTime(): Long = monotonicFn()

            override fun sleep(duration: Duration) {
                Clock.SYSTEM.sleep(duration)
            }
        }

    private fun getRequest(url: String = "https://api.example/v1/items"): Request =
        Request.builder().get().url(url).build()

    private fun okResponse(request: Request): Response =
        Response.builder()
            .request(request)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .build()

    private fun unauthorizedBearer(request: Request): Response =
        Response.builder()
            .request(request)
            .status(Status.UNAUTHORIZED)
            .protocol(Protocol.HTTP_1_1)
            .headers(Headers.builder().add(HttpHeaderName.WWW_AUTHENTICATE, "Bearer realm=\"api\"").build())
            .build()
}
