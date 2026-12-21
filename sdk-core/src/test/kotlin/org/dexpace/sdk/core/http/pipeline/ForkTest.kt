/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.ContextScope
import org.dexpace.sdk.core.instrumentation.Restorer
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.IOException
import java.net.URL
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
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
 * Tests [Call.fork] (SD-51, SD-26, SD-27, CALL-3, CALL-12):
 * - inline claim on saturated/one-thread pools across `get`, timed `get`, `join`, `call.await`,
 *   and `SyncDriver`,
 * - no-executor inline execution on await only,
 * - `Chain.proceed` rejection inside a fork (worker thread and inline claim),
 * - owner-scoped abandonment (interceptor vs call vs nested fork owner) and late `AutoCloseable`
 *   and side-response closure,
 * - `allOf` composition non-claiming behavior,
 * - ended/aborted call refusal and `Call.NONE.fork`,
 * - context propagation, owner-return barrier races (1,000 × 10), and 1-carrier virtual threads.
 */
class ForkTest {
    private val sampleReq = TestExecutors.sampleRequest("/fork-main")
    private val sideReq = Request.builder().method(Method.GET).url(URL("https://api.example/fork-side")).build()
    private val customLocal = ThreadLocal<String?>()

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
        customLocal.remove()
    }

    private fun okTransport(): FakeHttpTransport =
        FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }

    private fun threadLocalPropagator(): ContextPropagator =
        ContextPropagator {
            val captured = customLocal.get()
            Restorer {
                val prev = customLocal.get()
                customLocal.set(captured)
                ContextScope {
                    if (prev == null) {
                        customLocal.remove()
                    } else {
                        customLocal.set(prev)
                    }
                }
            }
        }

    @Test
    fun `inline claim on one-thread pool completes via get, timed get, join, and call await`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            for (awaitMode in listOf("get", "timedGet", "join", "callAwait")) {
                val ranOnThread = AtomicReference<Thread>()
                val interceptorThread = AtomicReference<Thread>()
                val pipeline =
                    HttpPipeline.builder(okTransport())
                        .executor(pool)
                        .intercept(Position.CALL) { req, chain ->
                            interceptorThread.set(Thread.currentThread())
                            val f =
                                chain.call.fork(
                                    Callable {
                                        ranOnThread.set(Thread.currentThread())
                                        "claimed-$awaitMode"
                                    },
                                )
                            val value =
                                when (awaitMode) {
                                    "get" -> f.get()
                                    "timedGet" -> f.get(5, TimeUnit.SECONDS)
                                    "join" -> f.join()
                                    else -> chain.call.await(f)
                                }
                            assertEquals("claimed-$awaitMode", value)
                            chain.proceed(req)
                        }
                        .build()

                pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()
                assertTrue(
                    ranOnThread.get() === interceptorThread.get(),
                    "[$awaitMode] unstarted fork on saturated 1-thread pool must be claimed inline",
                )
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `sync driver claims unstarted fork before parking on saturated one-thread pool`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val ranInline = AtomicBoolean(false)
            val claimingSlot =
                object : SlotStage {
                    override val description: String = "claim-fork-stage"

                    override suspend fun execute(
                        call: Call,
                        request: Request,
                        chainAttributes: ChainAttributes?,
                        nextStage: Int,
                    ): Response {
                        val callerThread = Thread.currentThread()
                        val forkFuture =
                            call.fork(
                                Callable {
                                    ranInline.set(Thread.currentThread() === callerThread)
                                    "ok"
                                },
                            )
                        val result = Suspensions.awaitStage(call, forkFuture, isTransportStage = false)
                        assertEquals("ok", result)
                        return call.descend(nextStage, request, chainAttributes)
                    }
                }
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .executor(pool)
                    .configureAuthSlot(claimingSlot)
                    .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                    .build()

            // Interceptor holds the sole thread of `pool`, driving `SyncDriver` via `chain.proceed`.
            pipeline.sendAsync(sampleReq).get(5, TimeUnit.SECONDS).close()
            assertTrue(ranInline.get(), "SyncDriver must claim unstarted fork inline before parking")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `fork without executor runs only when awaited and cancels without running if unawaited`() {
        val ranAwaited = AtomicBoolean(false)
        val ranUnawaited = AtomicBoolean(false)
        val unawaitedFuture = AtomicReference<CompletableFuture<String>>()

        val pipeline =
            HttpPipeline.builder(okTransport())
                .intercept(Position.CALL) { req, chain ->
                    val f1 =
                        chain.call.fork(
                            Callable {
                                ranAwaited.set(true)
                                "ran"
                            },
                        )
                    val f2 =
                        chain.call.fork(
                            Callable {
                                ranUnawaited.set(true)
                                "never"
                            },
                        )
                    unawaitedFuture.set(f2)
                    assertFalse(ranAwaited.get(), "fork with no executor must not run before await")
                    assertFalse(ranUnawaited.get())
                    assertEquals("ran", chain.call.await(f1))
                    assertTrue(ranAwaited.get())
                    chain.proceed(req)
                }
                .build()

        pipeline.send(sampleReq).close()
        assertFalse(ranUnawaited.get(), "unawaited fork with no executor must be cancelled on owner return")
        assertTrue(unawaitedFuture.get().isCancelled)
        assertFailsWith<CancellationException> { unawaitedFuture.get().join() }
        assertFalse(ranUnawaited.get())
    }

    @Test
    fun `chain proceed inside fork throws IllegalStateException both on worker thread and when claimed inline`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            // Worker thread case
            val workerPipe =
                HttpPipeline.builder(okTransport())
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain ->
                        val f = chain.call.fork(Callable { chain.proceed(req) })
                        assertFailsWith<IllegalStateException> { chain.call.await(f) }
                        chain.proceed(req)
                    }
                    .build()
            workerPipe.send(sampleReq).close()

            // Inline claim case (no executor -> guaranteed inline on interceptor's own thread!)
            val inlineThreadMatched = AtomicBoolean(false)
            val inlinePipe =
                HttpPipeline.builder(okTransport())
                    .intercept(Position.CALL) { req, chain ->
                        val interceptorThread = Thread.currentThread()
                        val f =
                            chain.call.fork(
                                Callable {
                                    inlineThreadMatched.set(Thread.currentThread() === interceptorThread)
                                    chain.proceed(req)
                                },
                            )
                        assertFailsWith<IllegalStateException> { chain.call.await(f) }
                        // Interceptor itself can still proceed normally after inline fork exits
                        chain.proceed(req)
                    }
                    .build()
            inlinePipe.send(sampleReq).close()
            assertTrue(inlineThreadMatched.get(), "fork must have run inline on the interceptor's own thread")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `abandoned fork on interceptor return closes late AutoCloseable and late side response`() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val forkStarted = CountDownLatch(1)
            val allowForkFinish = CountDownLatch(1)
            val forkDone = CountDownLatch(1)
            val lateBody = CloseCountingResponseBody.ofText("late-closeable")
            val lateSideBody = CloseCountingResponseBody.ofText("late-side-resp")
            val sideStarted = CountDownLatch(1)
            val allowSideReturn = CountDownLatch(1)
            val sideForkDone = CountDownLatch(1)
            val forkFutureRef = AtomicReference<CompletableFuture<Response>>()
            val sideForkRef = AtomicReference<CompletableFuture<Response>>()
            val transport = blockingSideTransport(sideStarted, allowSideReturn, lateSideBody)

            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain ->
                        val resp = chain.proceed(req)
                        assertTrue(forkFutureRef.get().isCancelled, "inner fork must be cancelled on inner return")
                        assertTrue(sideForkRef.get().isCancelled, "inner side fork must be cancelled on inner return")
                        allowForkFinish.countDown()
                        allowSideReturn.countDown()
                        assertTrue(forkDone.await(5, TimeUnit.SECONDS))
                        assertTrue(sideForkDone.await(5, TimeUnit.SECONDS))
                        resp
                    }
                    .intercept(Position.CALL) { req, chain ->
                        forkFutureRef.set(
                            forkLateResponse(chain.call, req, forkStarted, allowForkFinish, forkDone, lateBody),
                        )
                        sideForkRef.set(
                            chain.call.fork(
                                Callable {
                                    try {
                                        chain.call.send(sideReq)
                                    } finally {
                                        sideForkDone.countDown()
                                    }
                                },
                            ),
                        )
                        assertTrue(forkStarted.await(5, TimeUnit.SECONDS))
                        assertTrue(sideStarted.await(5, TimeUnit.SECONDS))
                        chain.proceed(req)
                    }
                    .build()

            pipeline.send(sampleReq).close()
            waitUntil { lateBody.closeCount == 1 && lateSideBody.closeCount == 1 }
            assertEquals(1, lateBody.closeCount, "late Response returned by abandoned fork must be closed once")
            assertEquals(1, lateSideBody.closeCount, "late side response from abandoned fork must be closed once")
        } finally {
            pool.shutdownNow()
        }
    }

    private fun blockingSideTransport(
        started: CountDownLatch,
        release: CountDownLatch,
        lateBody: CloseCountingResponseBody,
    ): org.dexpace.sdk.core.client.HttpTransport =
        org.dexpace.sdk.core.client.HttpTransport { req, _ ->
            if (req.url.path == "/fork-side") {
                started.countDown()
                try {
                    release.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
                TestExecutors.okResponse(req, lateBody)
            } else {
                TestExecutors.okResponse(req)
            }
        }

    private fun forkLateResponse(
        call: Call,
        req: Request,
        started: CountDownLatch,
        release: CountDownLatch,
        done: CountDownLatch,
        body: CloseCountingResponseBody,
    ): CompletableFuture<Response> =
        call.fork(
            Callable {
                started.countDown()
                try {
                    release.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    // Ignore to produce late Response after abandonment.
                } finally {
                    done.countDown()
                }
                TestExecutors.okResponse(req, body)
            },
        )

    @Test
    fun `nested fork inherits parent fork owner and hook fork is owned by call`() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            // (1) Nested fork created inside an inner interceptor's fork inherits inner interceptor as owner
            val childForkRef = AtomicReference<CompletableFuture<String>>()
            val childCreated = CountDownLatch(1)
            val nestedPipe =
                HttpPipeline.builder(okTransport())
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain ->
                        val resp = chain.proceed(req)
                        assertTrue(childForkRef.get().isCancelled, "nested fork must inherit inner interceptor owner")
                        resp
                    }
                    .intercept(Position.CALL) { req, chain ->
                        chain.call.fork(
                            Callable {
                                childForkRef.set(
                                    chain.call.fork(
                                        Callable {
                                            Thread.sleep(5_000L)
                                            "child"
                                        },
                                    ),
                                )
                                childCreated.countDown()
                                Thread.sleep(5_000L)
                                "parent"
                            },
                        )
                        assertTrue(childCreated.await(5, TimeUnit.SECONDS))
                        chain.proceed(req)
                    }
                    .build()
            nestedPipe.send(sampleReq).close()

            // (2) Fork created by a hook outside any interceptor is owned by the call and cancelled when send returns
            val hookForkRef = AtomicReference<CompletableFuture<Response>>()
            val hookForkStarted = CountDownLatch(1)
            val allowHookFork = CountDownLatch(1)
            val hookLateBody = CloseCountingResponseBody.ofText("hook-late")
            val hookPipe =
                HttpPipeline.builder(okTransport())
                    .executor(pool)
                    .onRequest(Position.CALL) { req, call ->
                        hookForkRef.set(
                            call.fork(
                                Callable {
                                    hookForkStarted.countDown()
                                    try {
                                        allowHookFork.await(5, TimeUnit.SECONDS)
                                    } catch (_: InterruptedException) {
                                        // Produce late Response after call end.
                                    }
                                    TestExecutors.okResponse(req, hookLateBody)
                                },
                            ),
                        )
                        assertTrue(hookForkStarted.await(5, TimeUnit.SECONDS))
                        req
                    }
                    .onResponse(Position.CALL) { resp, _ ->
                        assertFalse(hookForkRef.get().isDone, "call-owned hook fork stays alive until call ends")
                        resp
                    }
                    .build()

            hookPipe.send(sampleReq).close()
            assertTrue(hookForkRef.get().isCancelled, "call-owned hook fork must cancel when send returns")
            allowHookFork.countDown()
            waitUntil { hookLateBody.closeCount == 1 }
            assertEquals(1, hookLateBody.closeCount, "late Response from call-owned fork must close once")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `allOf over two forks on one-thread pool claims neither and cancels both on interceptor return`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val started1 = AtomicBoolean(false)
            val started2 = AtomicBoolean(false)
            val forksQueued = CountDownLatch(1)
            val releaseInterceptor = CountDownLatch(1)
            val f1Ref = AtomicReference<CompletableFuture<String>>()
            val f2Ref = AtomicReference<CompletableFuture<String>>()

            val pipeline =
                HttpPipeline.builder(okTransport())
                    .executor(pool)
                    .intercept(Position.CALL) { req, chain ->
                        f1Ref.set(
                            chain.call.fork(
                                Callable {
                                    started1.set(true)
                                    "one"
                                },
                            ),
                        )
                        f2Ref.set(
                            chain.call.fork(
                                Callable {
                                    started2.set(true)
                                    "two"
                                },
                            ),
                        )
                        forksQueued.countDown()
                        assertTrue(releaseInterceptor.await(5, TimeUnit.SECONDS))
                        chain.proceed(req)
                    }
                    .build()

            val callFuture = pipeline.sendAsync(sampleReq)
            assertTrue(forksQueued.await(5, TimeUnit.SECONDS))

            val helperError = AtomicReference<Throwable?>()
            val helper =
                Thread {
                    try {
                        CompletableFuture.allOf(f1Ref.get(), f2Ref.get()).join()
                    } catch (t: Throwable) {
                        helperError.set(t)
                    }
                }
            helper.start()
            waitUntil { helper.state == Thread.State.WAITING }

            // While helper is parked in WAITING on allOf, neither fork has started
            assertFalse(started1.get(), "allOf must not claim fork 1")
            assertFalse(started2.get(), "allOf must not claim fork 2")

            releaseInterceptor.countDown()
            callFuture.get(5, TimeUnit.SECONDS).close()
            helper.join(5_000L)

            assertIs<CompletionException>(helperError.get())
            assertIs<CancellationException>(helperError.get()?.cause)
            assertFalse(started1.get(), "cancelled queued fork 1 must never run")
            assertFalse(started2.get(), "cancelled queued fork 2 must never run")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `fork on ended or aborted call throws IllegalStateException and Call NONE fork runs inline on await`() {
        val callRef = AtomicReference<Call>()
        val pipeline =
            HttpPipeline.builder(okTransport())
                .onRequest(Position.CALL) { req, call ->
                    callRef.set(call)
                    req
                }
                .build()
        pipeline.send(sampleReq).close()
        assertFailsWith<IllegalStateException> { callRef.get().fork(Callable { "late" }) }

        // Aborted call refuses fork
        val liveCall = Call(Call.nextId(), RequestOptions.EMPTY, org.dexpace.sdk.core.config.Clock.SYSTEM)
        assertTrue(liveCall.cancel())
        assertFailsWith<IllegalStateException> { liveCall.fork(Callable { "aborted" }) }

        // Call.NONE.fork runs inline only when awaited
        val noneRan = AtomicBoolean(false)
        val noneFuture =
            Call.NONE.fork(
                Callable {
                    noneRan.set(true)
                    42
                },
            )
        assertFalse(noneRan.get(), "Call.NONE.fork must not execute eagerly")
        assertEquals(42, noneFuture.get())
        assertTrue(noneRan.get())

        val noneJoin = Call.NONE.fork(Callable { "joined" })
        assertEquals("joined", noneJoin.join())

        val noneAwait = Call.NONE.fork(Callable { "awaited" })
        assertEquals("awaited", Call.NONE.await(noneAwait))
    }

    @Test
    fun `fork propagates caller context across sync, pool, direct, and rejected executor fails future`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            for (mode in listOf("sync", "pool", "direct")) {
                val seenInFork = AtomicReference<String?>()
                val pipeline =
                    HttpPipeline.builder(okTransport())
                        .executor(if (mode == "direct") Executor(Runnable::run) else pool)
                        .propagate(threadLocalPropagator())
                        .intercept(Position.CALL) { req, chain ->
                            val f = chain.call.fork(Callable { customLocal.get() })
                            seenInFork.set(chain.call.await(f))
                            chain.proceed(req)
                        }
                        .build()

                customLocal.set("ctx-$mode")
                try {
                    when (mode) {
                        "sync" -> pipeline.send(sampleReq).close()
                        "pool" ->
                            pipeline.sendAsync(sampleReq, RequestOptions.EMPTY, pool)
                                .get(5, TimeUnit.SECONDS)
                                .close()
                        "direct" ->
                            pipeline.sendAsync(sampleReq, RequestOptions.EMPTY, Executor(Runnable::run))
                                .get(5, TimeUnit.SECONDS)
                                .close()
                    }
                } finally {
                    customLocal.remove()
                }
                assertEquals("ctx-$mode", seenInFork.get(), "[$mode] fork must see caller context")
            }

            // Rejected executor fails the returned future (does not throw synchronously from fork)
            val rejectingExec = Executor { throw RejectedExecutionException("full") }
            val rejectPipe =
                HttpPipeline.builder(okTransport())
                    .executor(rejectingExec)
                    .intercept(Position.CALL) { req, chain ->
                        val f = chain.call.fork(Callable { "never" })
                        val ex = assertFailsWith<ExecutionException> { f.get() }
                        assertIs<RejectedExecutionException>(ex.cause)
                        chain.proceed(req)
                    }
                    .build()
            rejectPipe.send(sampleReq).close()
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a fork value nobody receives is closed when the executor runs it and then throws a VM error`() {
        // As SEAM-30 has it for a response: fork rethrows the error in place of its future, so the
        // value the task produced reaches nobody and is closed.
        val value = CloseCountingResponseBody.ofText("forked")
        val overflow = InternalError("ran the fork, then failed")
        val executor =
            Executor { task ->
                task.run()
                throw overflow
            }
        val pipeline =
            HttpPipeline.builder(okTransport())
                .executor(executor)
                .intercept(Position.CALL) { req, chain ->
                    chain.call.fork(Callable { value })
                    chain.proceed(req)
                }
                .build()

        assertSame(overflow, assertFailsWith<InternalError> { pipeline.send(sampleReq).close() })
        assertEquals(1, value.closeCount, "the fork's value must be closed once")
    }

    @Test
    fun `owner-return race against concurrent fork and side call leaves none running after return`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val runs = 10
            val racesPerRun = 1_000
            for (ownerKind in listOf("call", "interceptor")) {
                for (runIdx in 0 until runs) {
                    runOwnerReturnRaceBatch(pool, ownerKind, runIdx, racesPerRun)
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun runOwnerReturnRaceBatch(
        pool: Executor,
        ownerKind: String,
        runIdx: Int,
        racesPerRun: Int,
    ) {
        val sentAfterReturn = AtomicInteger(0)
        val forkRanAfterReturn = AtomicInteger(0)
        val ownerReturned = AtomicBoolean(false)
        val transport =
            FakeHttpTransport().respond { req, sideCall ->
                if (req.url.path == "/fork-side" && ownerReturned.get() && !sideCall.isAborted()) {
                    sentAfterReturn.incrementAndGet()
                }
                TestExecutors.okResponse(req)
            }

        repeat(racesPerRun) {
            ownerReturned.set(false)
            val barrier = CyclicBarrier(2)
            val ownerDoneLatch = CountDownLatch(1)
            val workerDone = CountDownLatch(1)
            val pipeline =
                buildOwnerRacePipeline(
                    transport = transport,
                    pool = pool,
                    ownerKind = ownerKind,
                    ownerReturned = ownerReturned,
                    forkRanAfterReturn = forkRanAfterReturn,
                    barrier = barrier,
                    ownerDoneLatch = ownerDoneLatch,
                    workerDone = workerDone,
                )
            pipeline.send(sampleReq).close()
            if (ownerKind == "call") {
                ownerReturned.set(true)
                ownerDoneLatch.countDown()
                assertTrue(workerDone.await(5, TimeUnit.SECONDS))
            }
            val flush = CountDownLatch(1)
            pool.execute { flush.countDown() }
            assertTrue(flush.await(5, TimeUnit.SECONDS))
        }

        assertEquals(0, forkRanAfterReturn.get(), "[$ownerKind run $runIdx] fork ran after owner returned")
        assertEquals(0, sentAfterReturn.get(), "[$ownerKind run $runIdx] side call sent after owner returned")
    }

    @Suppress("LongParameterList")
    private fun buildOwnerRacePipeline(
        transport: FakeHttpTransport,
        pool: Executor,
        ownerKind: String,
        ownerReturned: AtomicBoolean,
        forkRanAfterReturn: AtomicInteger,
        barrier: CyclicBarrier,
        ownerDoneLatch: CountDownLatch,
        workerDone: CountDownLatch,
    ): HttpPipeline {
        val racingWorker: (Call) -> Unit = { call ->
            try {
                barrier.await(5, TimeUnit.SECONDS)
                try {
                    call.fork(
                        Callable {
                            forkRanAfterReturn.incrementAndGet()
                            Unit
                        },
                    )
                } catch (_: IllegalStateException) {
                    // Refused cleanly under table lock.
                }
                try {
                    call.send(sideReq).close()
                } catch (_: IOException) {
                    // Cancelled cleanly before send.
                }
                // Keep the 1-thread pool occupied until owner return finishes so no newly queued
                // sub-fork can run before owner return completes.
                try {
                    ownerDoneLatch.await(5, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    // Owner return cancelled this worker fork; spin-wait briefly for ownerDoneLatch
                    // without losing the barrier order.
                    awaitLatchUninterruptibly(ownerDoneLatch)
                }
            } finally {
                workerDone.countDown()
            }
        }
        return if (ownerKind == "interceptor") {
            HttpPipeline.builder(transport)
                .executor(pool)
                .intercept(Position.CALL) { req, chain ->
                    val resp = chain.proceed(req)
                    ownerReturned.set(true)
                    ownerDoneLatch.countDown()
                    assertTrue(workerDone.await(5, TimeUnit.SECONDS))
                    resp
                }
                .intercept(Position.CALL) { req, chain ->
                    chain.call.fork(Callable { racingWorker(chain.call) })
                    barrier.await(5, TimeUnit.SECONDS)
                    TestExecutors.okResponse(req)
                }
                .build()
        } else {
            HttpPipeline.builder(transport)
                .executor(pool)
                .onResponse(Position.CALL) { resp, call ->
                    call.fork(Callable { racingWorker(call) })
                    barrier.await(5, TimeUnit.SECONDS)
                    resp
                }
                .build()
        }
    }

    private fun awaitLatchUninterruptibly(latch: CountDownLatch) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            try {
                if (latch.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                    return
                }
                return
            } catch (_: InterruptedException) {
                // Keep waiting until ownerDoneLatch opens.
            }
        }
    }

    @Test
    fun `fork inline claim, context propagation, and abandonment work on single-carrier virtual threads`() {
        val vt = TestExecutors.virtualThreadExecutorOrNull()
        assumeTrue(vt != null, "Virtual threads require JDK 21+")
        try {
            val sawCtx = AtomicReference<String?>()
            val sawVirtual = AtomicBoolean(false)
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .executor(vt!!)
                    .propagate(threadLocalPropagator())
                    .intercept(Position.CALL) { req, chain ->
                        val f =
                            chain.call.fork(
                                Callable {
                                    sawVirtual.set(TestExecutors.isVirtualThread(Thread.currentThread()))
                                    customLocal.get()
                                },
                            )
                        sawCtx.set(chain.call.await(f))
                        val resp = chain.proceed(req)
                        assertEquals(Status.OK, resp.status)
                        resp
                    }
                    .build()

            customLocal.set("vt-ctx")
            try {
                pipeline.sendAsync(sampleReq, RequestOptions.EMPTY, vt).get(5, TimeUnit.SECONDS).close()
            } finally {
                customLocal.remove()
            }
            assertEquals("vt-ctx", sawCtx.get())
            assertTrue(sawVirtual.get(), "fork must execute on virtual thread")
        } finally {
            vt?.shutdownNow()
        }
    }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition() && System.nanoTime() < deadline) {
            Thread.sleep(5L)
        }
    }
}
