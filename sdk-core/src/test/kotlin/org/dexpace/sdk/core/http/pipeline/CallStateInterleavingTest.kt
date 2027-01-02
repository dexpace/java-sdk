/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.RegisteredFork
import org.dexpace.sdk.core.client.onForkOwnerReturn
import org.dexpace.sdk.core.client.registerBoundCall
import org.dexpace.sdk.core.client.registerFork
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.core.testing.StubAsyncSender
import org.jetbrains.lincheck.Lincheck
import org.junit.jupiter.api.BeforeEach
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Delayed
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BiConsumer
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Lincheck model-checking and ordered interleaving suite for SD-25–SD-27 per-call state
 * (design §10.9). Runs exclusively under the JDK 8 `interleavingTest` task without Kover
 * instrumentation.
 */
class CallStateInterleavingTest {
    private val sampleReq = TestExecutors.sampleRequest("/interleave")

    @BeforeEach
    fun requireJdk8Launcher() {
        assertEquals(
            "1.8",
            System.getProperty("java.specification.version"),
            "CallStateInterleavingTest must run on the JDK 8 launcher (design §10.9)",
        )
    }

    // ---- Lincheck scenarios (200 invocations each, §10.9 non-fork single-call set) ------------

    @Test
    fun `lincheck 1 - stage that never completes against cancel always ends and resumes at most once`() {
        Lincheck.runConcurrentTest(INVOCATIONS) {
            val stage = CompletableFuture<Response>()
            val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            val resumes = AtomicInteger(0)
            val driver =
                object : EngineDriver {
                    override val context: CoroutineContext
                        get() = this
                    override val isAsync: Boolean
                        get() = true

                    override fun dispatch(task: Runnable) {
                        task.run()
                    }

                    override fun resumeWith(result: Result<Response>) {
                        resumes.incrementAndGet()
                    }
                }

            val t1 =
                Thread {
                    val outcome =
                        suspend {
                            Suspensions.awaitStage(call, stage)
                        }.startCoroutineUninterceptedOrReturn(driver)
                    if (outcome !== COROUTINE_SUSPENDED) {
                        resumes.incrementAndGet()
                    }
                }
            val t2 = Thread { call.cancel(byDeadline = false) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertEquals(1, resumes.get(), "suspended coroutine must resume and end on cancel")
        }
    }

    @Test
    fun `lincheck 2 - stage completed with Response by third thread against cancel closes or delivers once`() {
        var stage = CompletableFuture<Response>()
        var resumes = AtomicInteger(0)
        var transportCalled = AtomicBoolean(false)
        val pipeline =
            barePipelineBuilder(
                asyncTransport { _, _ ->
                    transportCalled.set(true)
                    stage
                },
            )
                .withSlot(SlotKind.RETRY, countingResumeSlot { resumes.incrementAndGet() })
                .build()
        Lincheck.runConcurrentTest(INVOCATIONS) {
            stage = CompletableFuture()
            resumes = AtomicInteger(0)
            transportCalled = AtomicBoolean(false)
            val body = CloseCountingResponseBody.ofText("lc2")
            val resp = TestExecutors.okResponse(sampleReq, body)
            val call = newCall(pipeline.plan, RequestOptions.EMPTY)
            val future = CallFuture(call, DIRECT)

            val t1 = Thread { future.run() }
            val t2 = Thread { future.cancel(false) }
            val t3 = Thread { stage.complete(resp) }
            t1.start()
            t2.start()
            t3.start()
            t1.join()
            t2.join()
            t3.join()

            assertTrue(future.isDone, "future must complete")
            assertTrue(resumes.get() <= 1, "continuation resumed ${resumes.get()} times")
            if (transportCalled.get()) {
                if (!future.isCancelled && future.getNow(null) != null) {
                    assertEquals(0, body.closeCount, "delivered response must stay open")
                } else {
                    assertEquals(1, body.closeCount, "undelivered response must close exactly once")
                }
            } else {
                assertTrue(future.isCancelled, "unstarted call must have been cancelled")
            }
        }
    }

    @Test
    fun `lincheck 3 - leaf arming deadline timer against cancel leaves no timer holding its leaf`() {
        var stage = CompletableFuture<Response>()
        var scheduler = MinimalRecordingScheduler()
        val clock = ManualClock()
        val delegatingScheduler =
            object : MinimalRecordingScheduler() {
                override fun schedule(
                    command: Runnable,
                    delay: Long,
                    unit: TimeUnit,
                ): ScheduledFuture<*> = scheduler.schedule(command, delay, unit)
            }
        val pipeline =
            barePipelineBuilder(asyncTransport { _, _ -> stage })
                .clock(clock)
                .scheduler(delegatingScheduler)
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(30)).build()
        Lincheck.runConcurrentTest(INVOCATIONS) {
            stage = CompletableFuture()
            scheduler = MinimalRecordingScheduler()
            val call = newCall(pipeline.plan, opts)
            val future = CallFuture(call, DIRECT)

            val t1 = Thread { future.run() }
            val t2 = Thread { future.cancel(false) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertTrue(future.isDone, "future must complete")
            val task = scheduler.lastTask.get()
            if (task != null) {
                assertNull(task.leaf, "timer task must not retain its leaf after call ends")
                assertTrue(scheduler.lastCancelled.get(), "armed timer future must be cancelled")
            }
        }
    }

    @Test
    fun `lincheck 4 - engine delivery against cancel fires no hook on delivered response`() {
        var stage = CompletableFuture<Response>()
        var abortCount = AtomicInteger(0)
        val pipeline =
            barePipelineBuilder(
                asyncTransport { _, call ->
                    call.onAbort { abortCount.incrementAndGet() }
                    stage
                },
            ).build()
        Lincheck.runConcurrentTest(INVOCATIONS) {
            stage = CompletableFuture()
            abortCount = AtomicInteger(0)
            val body = CloseCountingResponseBody.ofText("lc4")
            val resp = TestExecutors.okResponse(sampleReq, body)
            val call = newCall(pipeline.plan, RequestOptions.EMPTY)
            val future = CallFuture(call, DIRECT)
            future.run()

            val t1 = Thread { stage.complete(resp) }
            val t2 = Thread { call.cancel(byDeadline = true) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertTrue(future.isDone, "future must complete")
            val delivered = runCatching { future.getNow(null) }.getOrNull()
            if (delivered != null) {
                assertEquals(0, abortCount.get(), "no abort hook may run on delivered response")
                assertEquals(0, body.closeCount, "delivered response must stay open")
            } else {
                assertEquals(1, abortCount.get(), "aborted call must fire onAbort once")
                assertEquals(1, body.closeCount, "undelivered response must close once")
            }
        }
    }

    @Test
    fun `lincheck 5 - onAbort registration against cancel runs hook exactly once`() {
        Lincheck.runConcurrentTest(INVOCATIONS) {
            val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            val ran = AtomicInteger(0)

            val t1 = Thread { call.onAbort { ran.incrementAndGet() } }
            val t2 = Thread { call.cancel(byDeadline = false) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertEquals(1, ran.get(), "onAbort hook must run exactly once")
        }
    }

    @Test
    fun `lincheck 6 - attempt hook with leaf ending at re-read against cancel runs hook once`() {
        var stage = CompletableFuture<Response>()
        var hookRegistered = AtomicBoolean(false)
        var abortCount = AtomicInteger(0)
        val pipeline =
            barePipelineBuilder(
                asyncTransport { _, call ->
                    call.onAbort { abortCount.incrementAndGet() }
                    hookRegistered.set(true)
                    stage
                },
            ).build()
        Lincheck.runConcurrentTest(INVOCATIONS) {
            stage = CompletableFuture()
            hookRegistered = AtomicBoolean(false)
            abortCount = AtomicInteger(0)
            val call = newCall(pipeline.plan, RequestOptions.EMPTY)
            val future = CallFuture(call, DIRECT)

            val t1 = Thread { future.run() }
            val t2 = Thread { future.cancel(false) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertTrue(future.isDone, "future must complete")
            if (hookRegistered.get()) {
                assertEquals(1, abortCount.get(), "registered attempt hook must run once on abort")
            }
        }
    }

    @Test
    fun `lincheck 7 - thread entering and leaving region against cancel leaves flag clear`() {
        Lincheck.runConcurrentTest(INVOCATIONS) {
            val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            BlockingRegions.ensureTable(call)
            val entered = AtomicBoolean(false)
            val cancelDone = AtomicBoolean(false)
            val flagAfterExit = AtomicBoolean(false)

            val t1 =
                Thread {
                    try {
                        BlockingRegions.run(call, checkSyncInterrupt = false) {
                            entered.set(true)
                        }
                    } catch (_: java.io.IOException) {
                        entered.set(true)
                    }
                    // Stay alive like a pooled worker until cancel completes so any stale interrupt
                    // delivered after leaving the region is observed (interrupt on a dead Thread is a no-op).
                    while (!cancelDone.get()) {
                        Thread.yield()
                    }
                    flagAfterExit.set(Thread.currentThread().isInterrupted)
                    Thread.interrupted()
                }
            val t2 =
                Thread {
                    while (!entered.get()) {
                        Thread.yield()
                    }
                    call.cancel(byDeadline = false)
                    cancelDone.set(true)
                }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertFalse(flagAfterExit.get(), "cancel interrupt must not poison thread after leaving region")
        }
    }

    @Test
    fun `lincheck 8 - thread with prior interrupt flag entering and leaving region against cancel keeps flag`() {
        Lincheck.runConcurrentTest(INVOCATIONS) {
            val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            BlockingRegions.ensureTable(call)
            val entered = AtomicBoolean(false)
            val cancelDone = AtomicBoolean(false)
            val flagAfterExit = AtomicBoolean(false)

            val t1 =
                Thread {
                    Thread.currentThread().interrupt()
                    try {
                        BlockingRegions.run(call, checkSyncInterrupt = false) {
                            entered.set(true)
                        }
                    } catch (_: java.io.IOException) {
                        entered.set(true)
                    }
                    while (!cancelDone.get()) {
                        Thread.yield()
                    }
                    flagAfterExit.set(Thread.currentThread().isInterrupted)
                    Thread.interrupted()
                }
            val t2 =
                Thread {
                    while (!entered.get()) {
                        Thread.yield()
                    }
                    call.cancel(byDeadline = false)
                    cancelDone.set(true)
                }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertTrue(flagAfterExit.get(), "prior interrupt flag must survive region exit")
        }
    }

    @Test
    fun `lincheck 9 - fork registering against cancel is either refused or cancelled`() {
        Lincheck.runConcurrentTest(INVOCATIONS) {
            val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            val cancelled = AtomicBoolean(false)
            val refused = AtomicBoolean(false)
            val fork =
                object : RegisteredFork {
                    override val owner: Any = call

                    override fun cancelFork() {
                        cancelled.set(true)
                    }
                }

            val t1 =
                Thread {
                    try {
                        call.registerFork(fork)
                    } catch (_: IllegalStateException) {
                        refused.set(true)
                    }
                }
            val t2 = Thread { call.cancel(byDeadline = false) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertTrue(refused.get() || cancelled.get(), "fork racing cancel must be refused or cancelled")
        }
    }

    @Test
    fun `lincheck 10 - fork registering against owner return is either refused or cancelled`() {
        Lincheck.runConcurrentTest(INVOCATIONS) {
            val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            val ownerToken = Any()
            val cancelled = AtomicBoolean(false)
            val refused = AtomicBoolean(false)
            val fork =
                object : RegisteredFork {
                    override val owner: Any = ownerToken

                    override fun cancelFork() {
                        cancelled.set(true)
                    }
                }

            val t1 =
                Thread {
                    try {
                        call.registerFork(fork)
                    } catch (_: IllegalStateException) {
                        refused.set(true)
                    }
                }
            val t2 = Thread { call.onForkOwnerReturn(ownerToken) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertTrue(refused.get() || cancelled.get(), "fork racing owner return must be refused or cancelled")
        }
    }

    @Test
    fun `lincheck 11 - prior interrupt survives entering second call region against first cancel`() {
        Lincheck.runConcurrentTest(INVOCATIONS) {
            val call1 = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            val call2 = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
            BlockingRegions.ensureTable(call2)
            val flagAfterExit = AtomicBoolean(false)
            val fork =
                object : RegisteredFork {
                    override val owner: Any = call2

                    override fun cancelFork() {}
                }

            val t1 =
                Thread {
                    Thread.currentThread().interrupt()
                    try {
                        BlockingRegions.run(call1, checkSyncInterrupt = false) {
                            try {
                                BlockingRegions.run(call2, checkSyncInterrupt = false) {}
                            } catch (_: IOException) {
                                // Expected if call2 aborted.
                            }
                        }
                    } catch (_: IOException) {
                        // Expected if call1 cancelled before entry.
                    }
                    flagAfterExit.set(Thread.currentThread().isInterrupted)
                    Thread.interrupted()
                }
            val t2 =
                Thread {
                    try {
                        call2.registerFork(fork)
                    } catch (_: IllegalStateException) {
                        // Expected if call2 closed.
                    }
                }
            val t3 = Thread { call1.cancel(byDeadline = false) }
            t1.start()
            t2.start()
            t3.start()
            t1.join()
            t2.join()
            t3.join()

            assertTrue(
                flagAfterExit.get(),
                "prior interrupt flag must survive nested call2 region entry against call1 cancel",
            )
        }
    }

    @Test
    fun `lincheck 12 - call bound two levels down ends with DeadlineExceededException on ancestor deadline cancel`() {
        var stage = CompletableFuture<Request>()
        val pipeline =
            barePipelineBuilder(HttpTransport { _, _ -> error("the authenticator never answers") })
                .install(TestExecutors.authAwaiting { stage })
                .build()
        Lincheck.runConcurrentTest(TWO_LEVEL_INVOCATIONS) {
            stage = CompletableFuture()
            val clock = ManualClock()
            val outer = Call(Call.nextId(), RequestOptions.EMPTY, clock)
            val middle = Call(Call.nextId(), RequestOptions.EMPTY, clock, parent = outer)
            val inner =
                Call(
                    id = Call.nextId(),
                    options = RequestOptions.EMPTY,
                    clock = clock,
                    trustRoot = sampleReq.url,
                    parent = middle,
                    plan = pipeline.plan,
                    initialRequest = sampleReq,
                )
            assertTrue(outer.registerBoundCall(middle))
            val innerError = AtomicReference<Throwable?>()

            val t1 =
                Thread {
                    try {
                        BlockingRegions.run(outer, checkSyncInterrupt = false) {
                            try {
                                BlockingRegions.run(inner, checkSyncInterrupt = true) {}
                            } catch (_: IOException) {
                                // Expected if cascade already reached inner.
                            }
                            try {
                                SyncDriver(inner).runCall()
                            } catch (t: Throwable) {
                                innerError.set(t)
                            }
                        }
                    } catch (_: IOException) {
                        // Expected if outer aborted before outer region entry.
                    }
                    Thread.interrupted()
                }
            val t2 = Thread { outer.cancel(byDeadline = true) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertFalse(
                inner.isCancelled,
                "bound call aborted by grandparent call deadline must never be marked cancelled",
            )
            val err = innerError.get()
            if (err != null) {
                assertTrue(
                    err is DeadlineExceededException,
                    "bound call aborted by grandparent deadline must throw DeadlineExceededException, got $err",
                )
            }
        }
    }

    @Test
    fun `lincheck 13 - resumption task and its executor's failure claim the resumption once`() {
        // The executor keeps the resumption, throws, and the task runs on another thread: whichever
        // claims the resumption first, the call resumes once and neither thread throws, and the
        // response is delivered open or closed exactly once. The stage hands its completion callback
        // to the test, which calls it directly, so a throw on that side is seen rather than recorded
        // by a CompletableFuture. The model checker finds no switch inside the leaf's own atomic,
        // so a check and a set in place of its compare-and-set pass here; EngineTest's race test
        // catches them with a yield between the two.
        var completion: BiConsumer<in Response?, in Throwable?>? = null
        var resumes = AtomicInteger(0)
        val kept = AtomicReference<Runnable?>()
        val keepAndThrow =
            Executor { task ->
                kept.set(task)
                error("took the resumption, then failed")
            }
        val pipeline =
            barePipelineBuilder(
                asyncTransport { _, _ ->
                    object : CompletableFuture<Response>() {
                        override fun whenComplete(
                            action: BiConsumer<in Response?, in Throwable?>,
                        ): CompletableFuture<Response> {
                            completion = action
                            return this
                        }
                    }
                },
            )
                .withSlot(SlotKind.RETRY, countingResumeSlot { resumes.incrementAndGet() })
                .build()
        Lincheck.runConcurrentTest(INVOCATIONS) {
            completion = null
            resumes = AtomicInteger(0)
            kept.set(null)
            val body = CloseCountingResponseBody.ofText("lc13")
            val resp = TestExecutors.okResponse(sampleReq, body)
            val future = CallFuture(newCall(pipeline.plan, RequestOptions.EMPTY), keepAndThrow)
            future.run()
            val onStage = checkNotNull(completion) { "the call must await its stage" }
            val failures = AtomicReference<Throwable?>()

            val t1 =
                Thread {
                    try {
                        onStage.accept(resp, null)
                    } catch (t: Throwable) {
                        failures.set(t)
                    }
                }
            val t2 =
                Thread {
                    try {
                        kept.get()?.run()
                    } catch (t: Throwable) {
                        failures.set(t)
                    }
                }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertNull(failures.get(), "a side of the race threw")
            assertTrue(future.isDone, "future must complete")
            assertTrue(resumes.get() <= 1, "continuation resumed ${resumes.get()} times")
            if (!future.isCompletedExceptionally) {
                assertEquals(0, body.closeCount, "delivered response must stay open")
            } else {
                assertEquals(1, body.closeCount, "undelivered response must close exactly once")
            }
        }
    }

    @Test
    fun `lincheck 14 - handler task and its executor's failure claim the hand-off once`() {
        // sendAsync's executor keeps the handler task, throws, and the task runs on another thread:
        // whichever claims the hand-off first, the handler runs at most once, the response is closed
        // once, and the future holds the handler's result exactly when it ran.
        Lincheck.runConcurrentTest(INVOCATIONS) {
            val body = CloseCountingResponseBody.ofText("lc14")
            val kept = AtomicReference<Runnable?>()
            val handled = AtomicInteger(0)
            val sender =
                StubAsyncSender {
                    CompletableFuture.completedFuture(TestExecutors.okResponse(sampleReq, body))
                }
            val future = AtomicReference<CompletableFuture<Int>>()

            val t1 =
                Thread {
                    future.set(
                        sender.sendAsync(
                            sampleReq,
                            ResponseHandler {
                                handled.incrementAndGet()
                                it.status.code
                            },
                            RequestOptions.EMPTY,
                            Executor { task ->
                                kept.set(task)
                                error("took the task, then failed")
                            },
                        ),
                    )
                }
            val t2 = Thread { kept.get()?.run() }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            assertTrue(handled.get() <= 1, "the handler ran ${handled.get()} times")
            assertEquals(1, body.closeCount, "the response must be closed once")
            assertEquals(handled.get() == 1, !future.get().isCompletedExceptionally, "result held exactly when handled")
        }
    }

    // ---- Ordered tests (§10.9 seam-ordered rows) ----------------------------------------------

    @Test
    fun `ordered - rejecting executor unwinds responses, completes future, and resumes once`() {
        val submits = AtomicInteger(0)
        val rejectSecond =
            Executor { task ->
                if (submits.incrementAndGet() == 1) {
                    task.run()
                } else {
                    throw RejectedExecutionException("reject-2")
                }
            }
        val stage = CompletableFuture<Response>()
        val resumes = AtomicInteger(0)
        val pipeline =
            barePipelineBuilder(asyncTransport { _, _ -> stage })
                .executor(rejectSecond)
                .withSlot(SlotKind.RETRY, countingResumeSlot(resumes))
                .build()
        val future = pipeline.sendAsync(sampleReq)
        val body = CloseCountingResponseBody.ofText("rej")
        stage.complete(TestExecutors.okResponse(sampleReq, body))

        assertTrue(future.isDone)
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertIs<RejectedExecutionException>(ex.cause)
        assertEquals(1, body.closeCount)
        assertEquals(1, resumes.get(), "continuation must resume once on rejection unwind")
    }

    @Test
    fun `ordered - rejecting scheduler resumes continuation once and closes late Response`() {
        val closedScheduler = ManualScheduler().apply { shutdown() }
        val stage = CompletableFuture<Response>()
        val resumes = AtomicInteger(0)
        val pipeline =
            barePipelineBuilder(asyncTransport { _, _ -> stage })
                .executor(DIRECT)
                .scheduler(closedScheduler)
                .withSlot(SlotKind.RETRY, countingResumeSlot(resumes))
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
        val future = pipeline.sendAsync(sampleReq, opts)

        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertIs<RejectedExecutionException>(ex.cause)
        assertEquals(1, resumes.get(), "rejected schedule must resume continuation exactly once")
        val lateBody = CloseCountingResponseBody.ofText("late")
        stage.complete(TestExecutors.okResponse(sampleReq, lateBody))
        assertEquals(1, lateBody.closeCount)
    }

    @Test
    fun `ordered - attempt deadline fires attempt 1 hook before attempt 2 starts and call deadline ends call`() {
        val clock = ManualClock()
        val scheduler = ManualScheduler(clock)
        val attempt1Abort = AtomicInteger(0)
        val attempt2Abort = AtomicInteger(0)
        val attemptNum = AtomicInteger(0)
        val stage1 = CompletableFuture<Response>()
        val stage2 = CompletableFuture<Response>()
        val transport =
            asyncTransport { _, call ->
                if (attemptNum.incrementAndGet() == 1) {
                    call.onAbort { attempt1Abort.incrementAndGet() }
                    stage1
                } else {
                    call.onAbort { attempt2Abort.incrementAndGet() }
                    stage2
                }
            }
        val twoAttemptSlot =
            object : SlotStage {
                override val description: String = "two-attempt"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response {
                    call.startAttemptDeadline()
                    try {
                        return call.descend(nextStage, request, chainAttributes)
                    } catch (e: NetworkException) {
                        if (call.isAborted()) {
                            throw e
                        }
                        call.stopAttemptDeadline()
                        call.resetAttemptAbortHooks()
                        call.attempt = 2
                        call.startAttemptDeadline()
                        return call.descend(nextStage, request, chainAttributes)
                    } finally {
                        call.stopAttemptDeadline()
                    }
                }
            }
        val pipeline =
            barePipelineBuilder(transport)
                .clock(clock)
                .executor(DIRECT)
                .scheduler(scheduler)
                .withSlot(SlotKind.RETRY, twoAttemptSlot)
                .build()
        val opts =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(10))
                .attemptTimeout(Duration.ofSeconds(2))
                .build()

        val future = pipeline.sendAsync(sampleReq, opts)
        clock.advance(Duration.ofSeconds(2))
        scheduler.runDue()

        assertEquals(2, attemptNum.get(), "attempt 2 must have started after attempt 1 deadline")
        assertEquals(1, attempt1Abort.get(), "attempt 1 hook must have fired once")
        assertEquals(0, attempt2Abort.get(), "attempt 1 deadline must never fire attempt 2 hook")

        // Advance past call deadline -> DeadlineExceededException + attempt 2 hook fires once
        clock.advance(Duration.ofSeconds(9))
        scheduler.runDue()
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        org.dexpace.sdk.core.testing.unwrapWireCause<DeadlineExceededException>(ex.cause!!)
        assertEquals(1, attempt2Abort.get(), "call deadline must fire attempt 2 hook once")
    }

    @Test
    fun `ordered - nested driver parked before call deadline keeps flag clear and before interrupt keeps flag set`() {
        val interceptorFlagOnDeadline = AtomicBoolean(true)
        val pipeline =
            barePipelineBuilder(HttpTransport { _, _ -> error("the authenticator never answers") })
                .install(TestExecutors.authAwaiting { CompletableFuture() })
                .intercept(Position.CALL) { req, chain ->
                    try {
                        chain.proceed(req)
                    } catch (e: DeadlineExceededException) {
                        interceptorFlagOnDeadline.set(Thread.currentThread().isInterrupted)
                        throw e
                    }
                }
                .build()
        val opts = RequestOptions.builder().timeout(Duration.ofMillis(100)).build()
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> { pipeline.send(sampleReq, opts) }
        assertFalse(interceptorFlagOnDeadline.get(), "call deadline must never interrupt thread running cancel")
        assertFalse(Thread.currentThread().isInterrupted)

        // Caller interrupt keeps flag set
        val parked = CountDownLatch(1)
        val intPipeline =
            barePipelineBuilder(HttpTransport { _, _ -> error("the authenticator never answers") })
                .install(
                    TestExecutors.authAwaiting {
                        parked.countDown()
                        CompletableFuture()
                    },
                )
                .intercept(Position.CALL) { req, chain -> chain.proceed(req) }
                .build()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val threadRef = AtomicReference<Thread>()
            val flagSet = AtomicBoolean(false)
            val errRef = AtomicReference<Throwable?>()
            val f =
                pool.submit {
                    threadRef.set(Thread.currentThread())
                    try {
                        intPipeline.send(sampleReq)
                    } catch (t: Throwable) {
                        errRef.set(t)
                        flagSet.set(Thread.currentThread().isInterrupted)
                    } finally {
                        Thread.interrupted()
                    }
                }
            assertTrue(parked.await(5, TimeUnit.SECONDS))
            threadRef.get().interrupt()
            f.get(5, TimeUnit.SECONDS)
            org.dexpace.sdk.core.testing.unwrapWireCause<InterruptedIOException>(errRef.get()!!)
            assertTrue(flagSet.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `ordered - onAbort hook never runs while holding the region table lock`() {
        val call = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
        val table = BlockingRegions.ensureTable(call)
        val heldLockDuringHook = AtomicBoolean(true)
        call.onAbort {
            heldLockDuringHook.set(table.lock.isHeldByCurrentThread)
        }
        assertTrue(call.cancel(byDeadline = false))
        assertFalse(heldLockDuringHook.get(), "no abort hook may run under the region table lock")
    }

    @Test
    fun `ordered - prior interrupt survives contended entry into second call region against first cancel`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            repeat(20) { run ->
                val call1 = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
                val call2 = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())
                val table2 = BlockingRegions.ensureTable(call2)
                val lockHeld = CountDownLatch(1)
                val releaseLock = CountDownLatch(1)
                val enteringCall2 = CountDownLatch(1)
                val t1Ref = AtomicReference<Thread>()
                val flagAfterExit = AtomicBoolean(false)

                val holder =
                    pool.submit {
                        table2.lock.lock()
                        try {
                            lockHeld.countDown()
                            releaseLock.await(5, TimeUnit.SECONDS)
                        } finally {
                            table2.lock.unlock()
                        }
                    }
                assertTrue(lockHeld.await(5, TimeUnit.SECONDS))

                val worker =
                    pool.submit {
                        t1Ref.set(Thread.currentThread())
                        Thread.currentThread().interrupt()
                        try {
                            BlockingRegions.run(call1, checkSyncInterrupt = false) {
                                enteringCall2.countDown()
                                BlockingRegions.run(call2, checkSyncInterrupt = false) {}
                            }
                        } catch (_: IOException) {
                            // Expected if call aborted.
                        }
                        flagAfterExit.set(Thread.currentThread().isInterrupted)
                        Thread.interrupted()
                    }
                assertTrue(enteringCall2.await(5, TimeUnit.SECONDS))
                val t1 = t1Ref.get()
                // Polling Thread.State is required here (#606) because BlockingRegions.run exposes no
                // test hook when parking on call2's contended lock.
                val waitDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(25)
                while (t1.state != Thread.State.WAITING && System.nanoTime() < waitDeadline) {
                    Thread.sleep(1L)
                }
                call1.cancel(byDeadline = false)
                releaseLock.countDown()
                holder.get(5, TimeUnit.SECONDS)
                worker.get(5, TimeUnit.SECONDS)
                assertTrue(
                    flagAfterExit.get(),
                    "run $run: prior interrupt must survive contended entry into call2 against call1 cancel",
                )
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `ordered - nested pipeline cancel, post-commit abort, and delivered handle each fire inner abort once`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            verifyNestedInFlightCancel(pool)
            verifyNestedPostCommitOuterCancel(pool)
            verifyNestedDeliveredAbortHandle()
            verifyNestedLateCancelNoOp(pool)
        } finally {
            pool.shutdownNow()
        }
    }

    private fun verifyNestedInFlightCancel(pool: Executor) {
        val inFlightEntered = CountDownLatch(1)
        val inFlightAbortRelease = CountDownLatch(1)
        val inFlightAborts = AtomicInteger(0)
        val ignoreInterruptTransport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response {
                    call.onAbort {
                        inFlightAborts.incrementAndGet()
                        inFlightAbortRelease.countDown()
                    }
                    inFlightEntered.countDown()
                    awaitUninterruptibly(inFlightAbortRelease)
                    throw IOException("aborted-by-hook")
                }
            }
        val innerInFlight = barePipelineBuilder(ignoreInterruptTransport).build()
        val outerInFlight =
            barePipelineBuilder(innerInFlight.asTransport())
                .executor(pool)
                .build()
        val inFlightFuture = outerInFlight.sendAsync(sampleReq)
        assertTrue(inFlightEntered.await(5, TimeUnit.SECONDS))
        assertTrue(inFlightFuture.cancel(false))
        assertTrue(
            inFlightAbortRelease.await(5, TimeUnit.SECONDS),
            "outer cancel must cascade through bound-call registration to nested transport onAbort",
        )
        assertEquals(1, inFlightAborts.get(), "in-flight nested transport onAbort must fire once")
    }

    private fun awaitUninterruptibly(latch: CountDownLatch) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            try {
                if (latch.await(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                    return
                }
                return
            } catch (_: InterruptedException) {
                // Ignore interrupt like OkHttp over HTTP/1.1 once connected.
            }
        }
    }

    private fun verifyNestedPostCommitOuterCancel(pool: Executor) {
        val postCommitAborts = AtomicInteger(0)
        val heldByOuter = CountDownLatch(1)
        val releaseOuterInterceptor = CountDownLatch(1)
        val postCommitInner = barePipelineBuilder(recordingAbortTransport(postCommitAborts)).build()
        val postCommitOuter =
            barePipelineBuilder(postCommitInner.asTransport())
                .executor(pool)
                .intercept(Position.CALL) { req, chain ->
                    val resp = chain.proceed(req)
                    heldByOuter.countDown()
                    try {
                        releaseOuterInterceptor.await(5, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                    resp
                }
                .build()
        val postCommitFuture = postCommitOuter.sendAsync(sampleReq)
        assertTrue(heldByOuter.await(5, TimeUnit.SECONDS))
        assertTrue(postCommitFuture.cancel(false))
        releaseOuterInterceptor.countDown()
        assertEquals(
            1,
            postCommitAborts.get(),
            "outer cancel while holding nested response must fire nested transport onAbort once (SD-45)",
        )
    }

    private fun verifyNestedDeliveredAbortHandle() {
        val handleAborts = AtomicInteger(0)
        val handleInner = barePipelineBuilder(recordingAbortTransport(handleAborts)).build()
        val handleOuter =
            barePipelineBuilder(handleInner.asTransport())
                .onRequest(Position.CALL) { req, _ -> req }
                .build()
        val delivered = handleOuter.send(sampleReq)
        try {
            delivered.fireAbortHandle()
            assertEquals(
                1,
                handleAborts.get(),
                "delivered outer response abortHandle must reach nested transport onAbort once (SD-45)",
            )
        } finally {
            delivered.close()
        }
    }

    private fun verifyNestedLateCancelNoOp(pool: Executor) {
        val lateCancelAborts = AtomicInteger(0)
        val lateInner = barePipelineBuilder(recordingAbortTransport(lateCancelAborts)).build()
        val lateOuter =
            barePipelineBuilder(lateInner.asTransport())
                .executor(pool)
                .build()
        val lateFuture = lateOuter.sendAsync(sampleReq)
        val lateDelivered = lateFuture.get(5, TimeUnit.SECONDS)
        try {
            lateFuture.cancel(true)
            assertEquals(
                0,
                lateCancelAborts.get(),
                "late cancel after outer delivery must never fire nested transport onAbort",
            )
        } finally {
            lateDelivered.close()
        }
    }

    private fun recordingAbortTransport(counter: AtomicInteger): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response {
                call.onAbort { counter.incrementAndGet() }
                return TestExecutors.okResponse(request)
            }
        }

    // ---- Helpers ------------------------------------------------------------------------------

    private fun barePipelineBuilder(transport: HttpTransport): HttpPipeline.Builder =
        HttpPipeline.builder(transport).remove(Redirect.ID).remove(Retry.ID)

    private fun newCall(
        plan: CallPlan,
        options: RequestOptions,
    ): Call =
        Call(
            id = Call.nextId(),
            options = options,
            clock = plan.clock,
            trustRoot = sampleReq.url,
            parent = null,
            plan = plan,
            initialRequest = sampleReq,
        )

    private fun asyncTransport(handler: (Request, Call) -> CompletionStage<Response>): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response = error("unexpected blocking execute")

            override fun executeAsync(
                request: Request,
                call: Call,
            ): CompletionStage<Response> = handler(request, call)
        }

    private fun countingResumeSlot(counter: AtomicInteger): SlotStage = countingResumeSlot { counter.incrementAndGet() }

    private fun countingResumeSlot(onResume: () -> Unit): SlotStage =
        object : SlotStage {
            override val description: String = "count-resume"

            override suspend fun execute(
                call: Call,
                request: Request,
                chainAttributes: ChainAttributes?,
                nextStage: Int,
            ): Response =
                try {
                    val r = call.descend(nextStage, request, chainAttributes)
                    onResume()
                    r
                } catch (t: Throwable) {
                    onResume()
                    throw t
                }
        }

    private open class MinimalRecordingScheduler : ScheduledExecutorService {
        val lastTask = AtomicReference<LeafTimerTask?>()
        val lastCancelled = AtomicBoolean(false)

        override fun schedule(
            command: Runnable,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> {
            if (command is LeafTimerTask) {
                lastTask.set(command)
            }
            return object : ScheduledFuture<Any?> {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                    lastCancelled.set(true)
                    return true
                }

                override fun isCancelled(): Boolean = lastCancelled.get()

                override fun isDone(): Boolean = lastCancelled.get()

                override fun get(): Any? = null

                override fun get(
                    timeout: Long,
                    unit: TimeUnit,
                ): Any? = null

                override fun getDelay(unit: TimeUnit): Long = 0L

                override fun compareTo(other: Delayed): Int = 0
            }
        }

        override fun <V : Any?> schedule(
            callable: Callable<V>,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<V> = throw UnsupportedOperationException()

        override fun scheduleAtFixedRate(
            command: Runnable,
            initialDelay: Long,
            period: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = throw UnsupportedOperationException()

        override fun scheduleWithFixedDelay(
            command: Runnable,
            initialDelay: Long,
            delay: Long,
            unit: TimeUnit,
        ): ScheduledFuture<*> = throw UnsupportedOperationException()

        override fun shutdown() {}

        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

        override fun isShutdown(): Boolean = false

        override fun isTerminated(): Boolean = false

        override fun awaitTermination(
            timeout: Long,
            unit: TimeUnit,
        ): Boolean = true

        override fun <T : Any?> submit(task: Callable<T>): java.util.concurrent.Future<T> =
            throw UnsupportedOperationException()

        override fun <T : Any?> submit(
            task: Runnable,
            result: T,
        ): java.util.concurrent.Future<T> = throw UnsupportedOperationException()

        override fun submit(task: Runnable): java.util.concurrent.Future<*> = throw UnsupportedOperationException()

        override fun <T : Any?> invokeAll(
            tasks: MutableCollection<out Callable<T>>,
        ): MutableList<java.util.concurrent.Future<T>> = throw UnsupportedOperationException()

        override fun <T : Any?> invokeAll(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): MutableList<java.util.concurrent.Future<T>> = throw UnsupportedOperationException()

        override fun <T : Any?> invokeAny(tasks: MutableCollection<out Callable<T>>): T =
            throw UnsupportedOperationException()

        override fun <T : Any?> invokeAny(
            tasks: MutableCollection<out Callable<T>>,
            timeout: Long,
            unit: TimeUnit,
        ): T = throw UnsupportedOperationException()

        override fun execute(command: Runnable) {
            command.run()
        }
    }

    companion object {
        private const val INVOCATIONS = 200
        private const val TWO_LEVEL_INVOCATIONS = 350
        private val DIRECT = Executor { it.run() }
    }
}
