/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.junit.jupiter.api.Timeout
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * A blocking [TokenCredential] that sleeps or waits, in `getToken` or before `getTokenAsync`
 * returns its stage, throws `InterruptedException` with the flag already cleared when its caller is
 * interrupted. The call must still end with the interrupted-I/O error and the flag set, sending
 * nothing (XCUT-1, AUTH-11), rather than retry the fetch, succeed and lose the interrupt.
 */
@Timeout(30)
class BearerFetchInterruptTest {
    private val request = Request.builder().get().url("https://api.example/v1/items").build()

    private fun ok(req: Request): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(CloseCountingResponseBody.ofText("ok"))
            .build()

    @Test
    fun `an interrupt during a blocking token fetch fails the call, flag kept, nothing sent`() {
        val fetchStarted = CountDownLatch(1)
        val credential =
            TokenCredential { _, _ ->
                fetchStarted.countDown()
                Thread.sleep(TimeUnit.SECONDS.toMillis(5))
                BearerToken("tok", null)
            }

        assertCallerInterruptEndsTheCall(credential, fetchStarted)
    }

    @Test
    fun `an interrupt while getTokenAsync blocks before returning its stage gets the same mapping`() {
        // getTokenAsync runs on the caller's thread until it returns a stage, so a credential that
        // blocks there throws the caller's InterruptedException just as a blocking getToken does.
        val fetchStarted = CountDownLatch(1)
        val credential =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = BearerToken("tok", null)

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> {
                    fetchStarted.countDown()
                    Thread.sleep(TimeUnit.SECONDS.toMillis(5))
                    return CompletableFuture.completedFuture(BearerToken("tok", null))
                }
            }

        assertCallerInterruptEndsTheCall(credential, fetchStarted)
    }

    @Test
    fun `cancelling the call during a blocking token fetch leaves the pooled thread clear`() {
        // ASYNC-4: the interrupt a cancel delivers to a pooled thread is the call's, not the thread
        // owner's, and must not outlive the SDK's task on that thread.
        val pool = Executors.newSingleThreadExecutor()
        try {
            val flagAtTaskEnd = AtomicReference<Boolean?>()
            val firstTask = AtomicBoolean(true)
            val observing =
                Executor { task ->
                    pool.execute {
                        val first = firstTask.getAndSet(false)
                        try {
                            task.run()
                        } finally {
                            if (first) {
                                flagAtTaskEnd.set(Thread.currentThread().isInterrupted)
                            }
                        }
                    }
                }
            val fetchStarted = CountDownLatch(1)
            val credential =
                TokenCredential { _, _ ->
                    fetchStarted.countDown()
                    Thread.sleep(TimeUnit.SECONDS.toMillis(10))
                    BearerToken("tok", null)
                }
            val pipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> ok(req) })
                    .install(
                        Auth.builder()
                            .authenticator(HttpBearerAuthenticator("oauth", credential))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .executor(observing)
                    .build()
            // A call timeout with no scheduler makes the fetch run inline, inside a blocking region.
            val options = RequestOptions.builder().timeout(Duration.ofSeconds(30)).build()
            val future = pipeline.sendAsync(request, options)
            assertTrue(fetchStarted.await(5, TimeUnit.SECONDS))
            assertTrue(future.cancel(true))
            val drained = CountDownLatch(1)
            pool.execute { drained.countDown() }
            assertTrue(drained.await(15, TimeUnit.SECONDS))

            assertEquals(false, flagAtTaskEnd.get(), "the pooled thread must end the SDK's task with its flag clear")
        } finally {
            pool.shutdownNow()
        }
    }

    /**
     * Sends through a Bearer-authenticated pipeline on a fresh thread, interrupts it once
     * [credential] signals [fetchStarted], and asserts the call ends with the interrupted-I/O error,
     * the thread's flag set and nothing sent.
     */
    private fun assertCallerInterruptEndsTheCall(
        credential: TokenCredential,
        fetchStarted: CountDownLatch,
    ) {
        val sends = AtomicInteger()
        val transport = FakeHttpTransport().respond { req, _ -> sends.incrementAndGet().let { ok(req) } }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .authenticator(HttpBearerAuthenticator("oauth", credential))
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        val failure = AtomicReference<Throwable?>()
        val flagAfter = AtomicBoolean()
        val caller =
            Thread {
                try {
                    pipeline.send(request).close()
                } catch (t: Throwable) {
                    failure.set(t)
                }
                flagAfter.set(Thread.currentThread().isInterrupted)
            }
        caller.start()
        assertTrue(fetchStarted.await(5, TimeUnit.SECONDS))
        caller.interrupt()
        caller.join(TimeUnit.SECONDS.toMillis(10))

        assertIs<InterruptedIOException>(failure.get(), "got ${failure.get()}")
        assertTrue(flagAfter.get(), "the caller's interrupt flag must stay set")
        assertEquals(0, sends.get(), "nothing reaches the transport")
    }
}
