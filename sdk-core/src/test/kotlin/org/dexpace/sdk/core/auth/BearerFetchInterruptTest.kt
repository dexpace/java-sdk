/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.TestExecutors
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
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
import java.util.concurrent.locks.LockSupport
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
        assertEquals(
            false,
            flagAtTaskEndAfterCancel(ownerInterruptFirst = false),
            "the pooled thread must end the SDK's task with its flag clear",
        )
    }

    @Test
    fun `an interrupt the pooled thread already had when the call was cancelled survives the fetch`() {
        // ASYNC-4: a flag already set when the cancel reaches the thread (its owner's, such as an
        // executor's shutdown) is not the cancel's to clear; the credential's sleep consumes it and
        // the fetch must restore it.
        assertEquals(
            true,
            flagAtTaskEndAfterCancel(ownerInterruptFirst = true),
            "the owner's interrupt must outlive the SDK's task",
        )
    }

    @Test
    fun `an interrupt the pooled thread already had survives a cancelled fetch blocking in getTokenAsync`() {
        // The same, where the credential blocks before getTokenAsync returns its stage: no blocking
        // region covers that, so no cancel delivers the interrupt the credential's sleep consumes.
        assertEquals(
            true,
            flagAtTaskEndAfterCancel(ownerInterruptFirst = true, blockInGetTokenAsync = true),
            "the owner's interrupt must outlive the SDK's task",
        )
    }

    /**
     * Runs a Bearer-authenticated call on a one-thread pool whose token fetch runs inline, cancels
     * the call while the credential works, and returns the pooled thread's interrupt flag at the
     * end of the SDK's task. The credential blocks in `getToken`, inside a blocking region, or with
     * [blockInGetTokenAsync] before `getTokenAsync` returns its stage. With [ownerInterruptFirst],
     * the pooled thread is interrupted before the cancel, so the cancel finds its flag set and
     * delivers nothing. The credential sleeps only once the cancel has happened, so the sleep
     * consumes whichever interrupt the thread then holds.
     */
    private fun flagAtTaskEndAfterCancel(
        ownerInterruptFirst: Boolean,
        blockInGetTokenAsync: Boolean = false,
    ): Boolean? {
        val pool = Executors.newSingleThreadExecutor()
        val cancelled = CountDownLatch(1)
        try {
            val flagAtTaskEnd = AtomicReference<Boolean?>()
            val worker = AtomicReference<Thread>()
            val firstTask = AtomicBoolean(true)
            val observing =
                Executor { task ->
                    pool.execute {
                        val first = firstTask.getAndSet(false)
                        if (first) {
                            worker.set(Thread.currentThread())
                        }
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
            val work = {
                fetchStarted.countDown()
                val spinDeadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                // Waits without consuming an interrupt: an interrupted await throws at once.
                while (cancelled.count > 0 && System.nanoTime() - spinDeadlineNanos < 0L) {
                    LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1))
                }
                Thread.sleep(TimeUnit.SECONDS.toMillis(10))
                BearerToken("tok", null)
            }
            val credential =
                if (blockInGetTokenAsync) {
                    object : TokenCredential {
                        override fun getToken(
                            request: TokenRequest,
                            sender: Sender,
                        ): BearerToken = BearerToken("tok", null)

                        override fun getTokenAsync(
                            request: TokenRequest,
                            sender: Sender,
                        ): CompletionStage<BearerToken> = CompletableFuture.completedFuture(work())
                    }
                } else {
                    TokenCredential { _, _ -> work() }
                }
            val pipeline =
                HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) })
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", credential))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .executor(observing)
                    .build()
            // A call timeout with no scheduler makes the fetch run inline, inside a blocking region.
            val options = RequestOptions.builder().timeout(Duration.ofSeconds(30)).build()
            val future = pipeline.sendAsync(request, options)
            assertTrue(fetchStarted.await(5, TimeUnit.SECONDS))
            if (ownerInterruptFirst) {
                worker.get().interrupt()
            }
            assertTrue(future.cancel(true))
            cancelled.countDown()
            val drained = CountDownLatch(1)
            pool.execute { drained.countDown() }
            assertTrue(drained.await(15, TimeUnit.SECONDS))
            return flagAtTaskEnd.get()
        } finally {
            cancelled.countDown()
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
        val transport =
            FakeHttpTransport().respond { req, _ -> sends.incrementAndGet().let { TestExecutors.okResponse(req) } }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(HttpBearerAuthenticator("oauth", credential))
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

        val thrown = assertIs<org.dexpace.sdk.core.errors.CallCancelledException>(failure.get(), "got ${failure.get()}")
        assertIs<InterruptedIOException>(thrown.cause, "got ${thrown.cause}")
        assertTrue(flagAfter.get(), "the caller's interrupt flag must stay set")
        assertEquals(0, sends.get(), "nothing reaches the transport")
    }
}
