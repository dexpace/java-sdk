/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.TestExecutors
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** One token fetch serving many calls: how it ends when it hangs, and what each call gets when it fails. */
class BearerSharedFetchTest {
    private val clock = ManualClock()
    private val sampleReq = TestExecutors.sampleRequest("/shared-fetch")
    private lateinit var pool: ExecutorService

    @BeforeTest
    fun setUp() {
        pool = Executors.newCachedThreadPool()
    }

    @AfterTest
    fun tearDown() {
        pool.shutdownNow()
    }

    /** Hands out one-minute tokens, except that fetch [hangingFetch] never answers. */
    private inner class HangingCredential(
        private val isAsync: Boolean,
        private val hangingFetch: Int,
    ) : TokenCredential {
        val fetches = AtomicInteger()
        val release = CountDownLatch(1)

        private fun token(n: Int) = BearerToken("tok-$n", clock.now().plusSeconds(TOKEN_SECONDS))

        override fun getToken(
            request: TokenRequest,
            sender: Sender,
        ): BearerToken {
            val n = fetches.incrementAndGet()
            if (n == hangingFetch) {
                release.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
            }
            return token(n)
        }

        override fun getTokenAsync(
            request: TokenRequest,
            sender: Sender,
        ): CompletionStage<BearerToken>? {
            if (!isAsync) {
                return null
            }
            val n = fetches.incrementAndGet()
            return if (n == hangingFetch) CompletableFuture() else CompletableFuture.completedFuture(token(n))
        }
    }

    @Test
    fun `a hung refresh ahead of expiry is cancelled once the last call that joined it gives up`() {
        for (isAsync in listOf(true, false)) {
            clock.current = Instant.EPOCH
            val credential = HangingCredential(isAsync, hangingFetch = 2)
            val bearer = HttpBearerAuthenticator("oauth", credential)
            val pipeline = pipeline(bearer).executor(pool).build()

            assertEquals("Bearer tok-1", authorizationOf(pipeline))
            clock.advance(Duration.ofSeconds(TOKEN_SECONDS - 10))
            assertEquals("Bearer tok-1", authorizationOf(pipeline), "the refresh ahead of expiry is detached")
            await { credential.fetches.get() == 2 }

            clock.advance(Duration.ofSeconds(20))
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
                pipeline.send(
                    sampleReq,
                    SHORT,
                )
            }
            assertFalse(bearer.hasInFlight(emptyList()), "async=$isAsync: the hung refresh must be given up")
            assertEquals("Bearer tok-3", authorizationOf(pipeline), "async=$isAsync")
            credential.release.countDown()
        }
    }

    @Test
    fun `a hung refresh that ran on its caller is cancelled when that caller gives up`() {
        val credential = HangingCredential(isAsync = true, hangingFetch = 2)
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val pipeline = pipeline(bearer).build()

        assertEquals("Bearer tok-1", authorizationOf(pipeline))
        clock.advance(Duration.ofSeconds(TOKEN_SECONDS - 10))
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(sampleReq, SHORT) }
        assertFalse(bearer.hasInFlight(emptyList()))
        clock.advance(Duration.ofSeconds(20))
        assertEquals("Bearer tok-3", authorizationOf(pipeline))
    }

    @Test
    fun `a refresh ahead of expiry that no call joined outlives the call that started it`() {
        val credential = HangingCredential(isAsync = false, hangingFetch = 2)
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val pipeline = pipeline(bearer).executor(pool).build()

        assertEquals("Bearer tok-1", authorizationOf(pipeline))
        clock.advance(Duration.ofSeconds(TOKEN_SECONDS - 10))
        assertEquals("Bearer tok-1", authorizationOf(pipeline))
        await { credential.fetches.get() == 2 }
        assertTrue(bearer.hasInFlight(emptyList()))
        credential.release.countDown()
        await { !bearer.hasInFlight(emptyList()) }
        assertEquals("Bearer tok-2", authorizationOf(pipeline))
    }

    @Test
    fun `calls sharing a failed fetch each get an exception of its type holding only their own failures`() {
        val failures =
            listOf(
                NetworkException("down"),
                DeadlineExceededException("down"),
                IOException("down"),
                SocketException("down"),
                ConnectException("down"),
                SocketTimeoutException("down").apply { bytesTransferred = 7 },
                InterruptedIOException("down").apply { bytesTransferred = 7 },
                UnknownHostException("down"),
                NoRouteToHostException("down"),
                EOFException("down"),
                SSLException("down"),
                SSLHandshakeException("down"),
                SSLPeerUnverifiedException("down"),
            )
        for ((isAsyncDriver, calls) in listOf(false to 2, true to 2, false to CALLS, true to CALLS)) {
            for (shared in failures) {
                val received = failShared(shared, isAsyncDriver, calls)
                val label = "${shared.javaClass.simpleName}, async=$isAsyncDriver, calls=$calls"
                assertEquals(calls, received.distinctBy { System.identityHashCode(it) }.size, label)
                for (failure in received) {
                    assertEquals<Class<*>>(shared.javaClass, failure.javaClass, label)
                    assertEquals("down", failure.message, label)
                    assertSame(shared, failure.cause, label)
                    if (shared is InterruptedIOException) {
                        assertEquals(7, assertIs<InterruptedIOException>(failure).bytesTransferred, label)
                    }
                }
                assertEquals(0, shared.suppressed.size, "$label: the shared failure must stay untouched")
            }
        }
    }

    @Test
    fun `retries over shared failed fetches link a call's failures to no other call's`() {
        val gate = CyclicBarrier(CALLS)
        val credential = TokenCredential { _, _ -> throw NetworkException("down") }
        val pipeline =
            pipeline(HttpBearerAuthenticator("oauth", credential))
                .install(Retry.builder().maxRetries(RETRIES).fixedDelay(Duration.ZERO).build())
                .executor(pool)
                .build()
        val calls =
            List(CALLS) {
                pool.submit<Throwable> {
                    gate.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)
                    org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> { pipeline.send(sampleReq) }
                }
            }
        for (call in calls) {
            val failure = call.get(FAILSAFE_SECONDS, TimeUnit.SECONDS)
            assertEquals(RETRIES, failure.suppressed.size)
            for (earlier in failure.suppressed) {
                assertEquals(0, earlier.suppressed.size)
            }
        }
    }

    @Test
    fun `a call past its deadline reports that, not the cancellation of the call that ran its fetch`() {
        val options = RequestOptions.builder().timeout(Duration.ofSeconds(60)).build()
        for (isAsyncDriver in listOf(false, true)) {
            val credential = HangingCredential(isAsync = false, hangingFetch = 1)
            val bearer = HttpBearerAuthenticator("oauth", credential)
            val runner = pool.submit<String?> { authorizationOf(pipeline(bearer).build()) }
            await { credential.fetches.get() == 1 }
            // The timer never runs, as when the fetch ends just before it would.
            val call = AtomicReference<Call>()
            val thread = AtomicReference<Thread>()
            val joining =
                pipeline(bearer).executor(pool).scheduler(ManualScheduler(clock))
                    .onRequest(Position.CALL) { req, itsCall ->
                        call.set(itsCall)
                        thread.set(Thread.currentThread())
                        req
                    }.build()
            val joined: Future<Response> =
                if (isAsyncDriver) {
                    joining.sendAsync(sampleReq, options)
                } else {
                    pool.submit<Response> { joining.send(sampleReq, options) }
                }
            // Polling activeWaiterCount and Thread.State / activeLeaf is required here (#606) because
            // no test hook fires when the joining call parks on the in-flight fetch.
            await { bearer.activeWaiterCount(emptyList()) == 2 }
            // A call that found its deadline passed before it waited would not read the fetch's end.
            await {
                if (isAsyncDriver) call.get().activeLeaf != null else thread.get().state == Thread.State.TIMED_WAITING
            }

            clock.advance(Duration.ofSeconds(61))
            runner.cancel(true)
            val failure = assertFailsWith<ExecutionException> { joined.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }
            org.dexpace.sdk.core.testing.unwrapWireCause<DeadlineExceededException>(
                failure.cause!!,
                "async=$isAsyncDriver",
            )
        }
    }

    @Test
    fun `a call waiting for a token outlives the attempt timeout of the call that ran its fetch`() {
        val firstFetch = CountDownLatch(1)
        val transport =
            FakeHttpTransport(nonBlocking = true)
                .enqueueHandler { _, call ->
                    // A token endpoint that does not answer; the client fails the exchange once it is aborted.
                    CompletableFuture<Response>().also { answer ->
                        call.onAbort {
                            val aborted = IOException("Call cancelled")
                            answer.completeExceptionally(TransportFailures.classifyAsync(aborted, call))
                        }
                        firstFetch.countDown()
                    }
                }.respond { req, _ -> TestExecutors.okResponse(req) }
        val credential =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("getTokenAsync answers")

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> =
                    sender.sendAsync(TestExecutors.sampleRequest("/token")).thenApply {
                        it.close()
                        BearerToken("tok", null)
                    }
            }
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()
        val short = RequestOptions.builder().attemptTimeout(Duration.ofMillis(500)).maxRetries(0).build()
        val runner = pool.submit<Response> { pipeline.send(sampleReq, short) }
        assertTrue(firstFetch.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        val waiter = pool.submit<Response> { pipeline.send(sampleReq, RequestOptions.builder().maxRetries(0).build()) }
        // On a slow machine the runner may be done before the waiter joins, which then fetches for itself.
        await { bearer.activeWaiterCount(emptyList()) == 2 || runner.isDone }

        val timedOut = assertFailsWith<ExecutionException> { runner.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }
        org.dexpace.sdk.core.testing.unwrapWireCause<NetworkException>(timedOut.cause!!)
        waiter.get(FAILSAFE_SECONDS, TimeUnit.SECONDS).use {
            assertEquals("Bearer tok", it.request.headers.get(HttpHeaderName.AUTHORIZATION))
        }
    }

    @Test
    fun `a call that shared its fetch with none gets the credential's own failure`() {
        val own = NetworkException("dns", UnknownHostException("token.example"))
        val pipeline = pipeline(HttpBearerAuthenticator("oauth", TokenCredential { _, _ -> throw own })).build()
        val options = RequestOptions.builder().maxRetries(0).build()
        assertSame(
            own,
            org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> { pipeline.send(sampleReq, options) },
        )
        val sent = pipeline.sendAsync(sampleReq, options, pool)
        assertSame(
            own,
            org.dexpace.sdk.core.testing.unwrapWireCause<NetworkException>(
                assertFailsWith<ExecutionException> { sent.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }.cause!!,
            ),
        )
    }

    @Test
    fun `a refresh ahead of expiry its caller runs is not cancelled when a call that joined it leaves`() {
        val credential = HangingCredential(isAsync = false, hangingFetch = 2)
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val pipeline = pipeline(bearer).build()
        assertEquals("Bearer tok-1", authorizationOf(pipeline))
        clock.advance(Duration.ofSeconds(TOKEN_SECONDS - 10))
        val runner = pool.submit<String?> { authorizationOf(pipeline) }
        await { credential.fetches.get() == 2 }

        clock.advance(Duration.ofSeconds(20))
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(sampleReq, SHORT) }
        assertTrue(bearer.hasInFlight(emptyList()), "the call running the fetch still waits on it")
        credential.release.countDown()
        assertEquals("Bearer tok-2", runner.get(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        assertEquals(2, credential.fetches.get())
    }

    @Test
    fun `a failure of a type the SDK cannot rebuild reaches every call as it is`() {
        class CustomFailure(
            val code: Int,
        ) : IOException("custom")
        val shared = CustomFailure(code = 7)
        for (failure in failShared(shared, isAsyncDriver = false, calls = CALLS)) {
            assertSame<Throwable>(shared, failure)
        }
    }

    @Test
    fun `a certificate failure shared by two calls ends both after one attempt with flags preserved`() {
        val fetches = AtomicInteger(0)
        val firstFetch = CountDownLatch(1)
        val answer = CompletableFuture<BearerToken>()
        val credential =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("getTokenAsync answers")

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> {
                    fetches.incrementAndGet()
                    firstFetch.countDown()
                    return answer
                }
            }
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val pipeline =
            pipeline(bearer)
                .install(Retry.builder().maxRetries(3).fixedDelay(Duration.ZERO).build())
                .executor(pool)
                .build()

        val c1 = pool.submit { pipeline.send(sampleReq) }
        val c2 = pool.submit { pipeline.send(sampleReq) }
        assertTrue(firstFetch.await(FAILSAFE_SECONDS, TimeUnit.SECONDS))
        await { bearer.activeWaiterCount(emptyList()) == 2 }

        val certFailure =
            TransportFailures.classify(
                SSLHandshakeException("PKIX path building failed").apply {
                    initCause(java.security.cert.CertificateException("untrusted"))
                },
                Call.NONE,
            ) as NetworkException
        assertFalse(certFailure.isRetryable)
        assertFalse(certFailure.mayHaveReachedServer)
        answer.completeExceptionally(certFailure)

        for (fut in listOf(c1, c2)) {
            val err =
                Futures.unwrap(
                    assertFailsWith<ExecutionException> { fut.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) },
                )
            val transportEx = assertIs<org.dexpace.sdk.core.errors.TransportException>(err)
            assertFalse(transportEx.isRetryable, "rebuildFailure must preserve isRetryable=false for every waiter")
            assertFalse(transportEx.mayHaveReachedServer, "rebuildFailure must preserve mayHaveReachedServer=false")
        }
        assertEquals(
            1,
            fetches.get(),
            "non-retryable shared certificate failure must not trigger retries on any waiter",
        )
    }

    @Test
    fun `async token stage TransportException unwraps to distinct rebuilt NetworkExceptions per waiter`() {
        val stage = CompletableFuture<BearerToken>()
        val cred =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("getTokenAsync answers")

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> = stage
            }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val pipeline = pipeline(bearer).executor(pool).build()
        val opts = RequestOptions.builder().maxRetries(0).build()
        val f1 = pipeline.sendAsync(sampleReq, opts)
        val f2 = pipeline.sendAsync(sampleReq, opts)
        await { bearer.activeWaiterCount(emptyList()) == 2 }

        val innerWire = NetworkException("token host reset")
        stage.completeExceptionally(org.dexpace.sdk.core.errors.TransportException("token wire", innerWire))

        val e1 = Futures.unwrap(assertFailsWith<ExecutionException> { f1.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) })
        val e2 = Futures.unwrap(assertFailsWith<ExecutionException> { f2.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) })
        val c1 = assertIs<NetworkException>(assertIs<org.dexpace.sdk.core.errors.TransportException>(e1).cause)
        val c2 = assertIs<NetworkException>(assertIs<org.dexpace.sdk.core.errors.TransportException>(e2).cause)
        assertTrue(c1 !== c2, "each waiter must receive its own rebuilt NetworkException cause")
    }

    @Test
    fun `async token stage TransportException triggers waiter retry when parked runner attempt deadline elapsed`() {
        val manualClock = ManualClock()
        val manualScheduler = ManualScheduler(manualClock)
        val fetches = AtomicInteger(0)
        val firstStage = CompletableFuture<BearerToken>()
        val cred =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("getTokenAsync answers")

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> =
                    if (fetches.incrementAndGet() == 1) {
                        firstStage
                    } else {
                        CompletableFuture.completedFuture(BearerToken("recovered-tok", null))
                    }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { r, _ -> TestExecutors.okResponse(r) })
                .clock(manualClock)
                .scheduler(manualScheduler)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        val shortAttempt = RequestOptions.builder().attemptTimeout(Duration.ofSeconds(1)).maxRetries(0).build()
        val runner = pool.submit<Response> { pipeline.send(sampleReq, shortAttempt) }
        await { bearer.activeWaiterCount(emptyList()) == 1 }
        val waiter = pool.submit<Response> { pipeline.send(sampleReq, RequestOptions.builder().maxRetries(0).build()) }
        await { bearer.activeWaiterCount(emptyList()) == 2 }

        // Advance past runner's attemptTimeout WITHOUT firing its scheduler (runner is still parked, !isDone).
        manualClock.advance(Duration.ofSeconds(2))
        firstStage.completeExceptionally(
            org.dexpace.sdk.core.errors.TransportException(
                "attempt timed out",
                NetworkException("attempt timed out"),
            ),
        )

        assertIs<org.dexpace.sdk.core.errors.TransportException>(
            Futures.unwrap(assertFailsWith<ExecutionException> { runner.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }),
        )
        waiter.get(FAILSAFE_SECONDS, TimeUnit.SECONDS).use { resp ->
            assertEquals("Bearer recovered-tok", resp.request.headers.get(HttpHeaderName.AUTHORIZATION))
        }
        assertEquals(2, fetches.get())
    }

    @Test
    fun `a second waiter fetches again after the shared fetch failed on its runner's attempt timeout in sender send`() {
        // Covers getToken (sync), getTokenAsync (sync throw), and getTokenAsync (failed stage) —
        // proves callUserCode / wireFailure strips TransportException back into NetworkException
        // so the shared-fetch runner-abort rule recognizes it.
        for (mode in listOf("getToken", "getTokenAsync-throw", "getTokenAsync-stage")) {
            val firstFetch = CountDownLatch(1)
            val fetches = AtomicInteger(0)
            val transport =
                FakeHttpTransport(nonBlocking = true)
                    .enqueueHandler { _, call ->
                        CompletableFuture<Response>().also { stage ->
                            call.onAbort {
                                stage.completeExceptionally(
                                    TransportFailures.classifyAsync(IOException("aborted"), call),
                                )
                            }
                            firstFetch.countDown()
                        }
                    }
                    .respond { req, _ -> TestExecutors.okResponse(req) }
            val credential =
                object : TokenCredential {
                    override fun getToken(
                        request: TokenRequest,
                        sender: Sender,
                    ): BearerToken {
                        if (fetches.incrementAndGet() == 1) {
                            sender.send(sampleReq).close()
                        }
                        return BearerToken("tok-$mode", null)
                    }

                    override fun getTokenAsync(
                        request: TokenRequest,
                        sender: Sender,
                    ): CompletionStage<BearerToken>? =
                        when (mode) {
                            "getToken" -> null
                            "getTokenAsync-throw" -> {
                                if (fetches.incrementAndGet() == 1) {
                                    sender.send(sampleReq).close()
                                }
                                CompletableFuture.completedFuture(BearerToken("tok-$mode", null))
                            }
                            else -> {
                                if (fetches.incrementAndGet() == 1) {
                                    sender.sendAsync(sampleReq)
                                        .thenApply { resp ->
                                            resp.close()
                                            BearerToken("tok-$mode", null)
                                        }
                                } else {
                                    CompletableFuture.completedFuture(BearerToken("tok-$mode", null))
                                }
                            }
                        }
                }
            val bearer = HttpBearerAuthenticator("oauth", credential)
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()
            val shortAttempt = RequestOptions.builder().attemptTimeout(Duration.ofMillis(300)).maxRetries(0).build()
            val runner = pool.submit<Response> { pipeline.send(sampleReq, shortAttempt) }
            assertTrue(firstFetch.await(FAILSAFE_SECONDS, TimeUnit.SECONDS), "mode=$mode")
            val waiter =
                pool.submit<Response> {
                    pipeline.send(sampleReq, RequestOptions.builder().maxRetries(0).build())
                }
            await { bearer.activeWaiterCount(emptyList()) == 2 || runner.isDone }

            val runnerErr =
                Futures.unwrap(
                    assertFailsWith<ExecutionException>(
                        "mode=$mode",
                    ) { runner.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) },
                )
            assertIs<org.dexpace.sdk.core.errors.TransportException>(runnerErr, "mode=$mode")
            waiter.get(FAILSAFE_SECONDS, TimeUnit.SECONDS).use { resp ->
                assertEquals(
                    "Bearer tok-$mode",
                    resp.request.headers.get(HttpHeaderName.AUTHORIZATION),
                    "second waiter must recover with its own fetch in mode=$mode",
                )
            }
        }
    }

    /** Fails one fetch with [shared] once [calls] calls wait on it, and returns what each call got. */
    private fun failShared(
        shared: IOException,
        isAsyncDriver: Boolean,
        calls: Int,
    ): List<Throwable> {
        val answer = CompletableFuture<BearerToken>()
        val credential =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("getTokenAsync answers")

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> = answer
            }
        val bearer = HttpBearerAuthenticator("oauth", credential)
        val pipeline = pipeline(bearer).executor(pool).build()
        val options = RequestOptions.builder().maxRetries(0).build()
        val sent =
            List(calls) {
                if (isAsyncDriver) {
                    pipeline.sendAsync(sampleReq, options)
                } else {
                    pool.submit { pipeline.send(sampleReq, options) }
                }
            }
        await { bearer.activeWaiterCount(emptyList()) == calls }
        answer.completeExceptionally(shared)
        return sent.map { call ->
            org.dexpace.sdk.core.testing.unwrapWireCause<IOException>(
                Futures.unwrap(assertFailsWith<Exception> { call.get(FAILSAFE_SECONDS, TimeUnit.SECONDS) }),
            )
        }
    }

    private fun pipeline(bearer: HttpBearerAuthenticator): HttpPipeline.Builder =
        HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) })
            .clock(clock)
            .install(Auth.builder().addAuthenticator(bearer).defaultSecurity(SecurityRequirement.of("oauth")).build())

    private fun authorizationOf(pipeline: HttpPipeline): String? =
        pipeline.send(sampleReq).use { it.request.headers.get(HttpHeaderName.AUTHORIZATION) }

    private fun await(condition: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
        while (!condition()) {
            assertTrue(System.nanoTime() < end, "condition not reached")
            Thread.sleep(1)
        }
    }

    private companion object {
        const val FAILSAFE_SECONDS = 30L
        const val TOKEN_SECONDS = 60L
        const val CALLS = 4
        const val RETRIES = 2
        val SHORT: RequestOptions = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
    }
}
