/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.testing.FixedClock
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class WaitsTest {
    @Test
    fun `sleep completes in time, handles zero and negative durations, and enforces call and attempt deadlines`() {
        val clock = FixedClock()
        val call = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(10)).build(), clock)

        call.sleep(Duration.ZERO)
        call.sleep(Duration.ofMillis(-5))
        assertEquals(0L, clock.monotonic())

        call.sleep(Duration.ofSeconds(4))
        assertEquals(Duration.ofSeconds(4).toNanos(), clock.monotonic())

        // Exceeding call deadline sleeps to deadline and throws DeadlineExceededException
        assertFailsWith<DeadlineExceededException> { call.sleep(Duration.ofSeconds(10)) }
        assertEquals(Duration.ofSeconds(10).toNanos(), clock.monotonic())

        // Attempt deadline with call time left throws retryable NetworkException
        val attemptClock = FixedClock()
        val attemptCall =
            Call(
                Call.nextId(),
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(30))
                    .attemptTimeout(Duration.ofSeconds(2))
                    .build(),
                attemptClock,
            )
        attemptCall.startAttemptDeadline()
        val netEx = assertFailsWith<NetworkException> { attemptCall.sleep(Duration.ofSeconds(5)) }
        assertTrue(netEx.isRetryable)
        assertEquals(Duration.ofSeconds(2).toNanos(), attemptClock.monotonic())
    }

    @Test
    fun `a sleep the call deadline ends returns with that deadline passed`() {
        // CALL-8: the wait ends when the deadline passes, so a call on a clock that follows real time
        // is never marked past a deadline its clock has not reached. The timeouts spread the
        // sub-millisecond part of the time left, which Thread.sleep on JDK 8 and 11 rounds to a whole
        // millisecond.
        repeat(20) { run ->
            val timeout = Duration.ofMillis(2).plusNanos(run * 50_000L)
            val call = Call(Call.nextId(), RequestOptions.builder().timeout(timeout).build(), Clock.SYSTEM)

            assertFailsWith<DeadlineExceededException> { call.sleep(Duration.ofSeconds(5)) }

            val left = call.remainingNanosUnchecked()
            assertTrue(left <= 0L, "timeout $timeout: the deadline had ${left}ns left when the sleep ended")
        }
    }

    @Test
    fun `a sleep on a clock that wakes early ends with the call deadline passed`() {
        // CALL-8: a clock's sleep that ends short of the time left is followed by another, for
        // what is left, so the deadline is declared only once the clock reaches it.
        val sleeps = java.util.concurrent.CopyOnWriteArrayList<Long>()
        val wakesEarly =
            object : Clock {
                override fun now(): java.time.Instant = Clock.SYSTEM.now()

                override fun monotonic(): Long = System.nanoTime()

                override fun sleep(duration: Duration) {
                    sleeps.add(duration.toNanos())
                    Thread.sleep(duration.toMillis())
                }
            }
        repeat(20) { run ->
            sleeps.clear()
            val timeout = Duration.ofMillis(2).plusNanos(run * 50_000L)
            val call = Call(Call.nextId(), RequestOptions.builder().timeout(timeout).build(), wakesEarly)

            assertFailsWith<DeadlineExceededException> { call.sleep(Duration.ofSeconds(5)) }

            val left = call.remainingNanosUnchecked()
            assertTrue(left <= 0L, "timeout $timeout: the deadline had ${left}ns left when the sleep ended")
            assertTrue(sleeps.zipWithNext().all { (a, b) -> b < a }, "timeout $timeout: sleeps $sleeps")
        }
    }

    @Test
    fun `an await whose future times out early ends with the call deadline passed`() {
        // CALL-8: a foreign future's timed get that ends short of the time left is followed by
        // another, for what is left, so the deadline is declared only once the clock reaches it.
        repeat(20) { run ->
            val timesOutEarly = TimesOutEarlyFuture<String>()
            val timeout = Duration.ofMillis(2).plusNanos(run * 50_000L)
            val call = Call(Call.nextId(), RequestOptions.builder().timeout(timeout).build(), Clock.SYSTEM)

            assertFailsWith<DeadlineExceededException> { call.await(timesOutEarly) }

            val left = call.remainingNanosUnchecked()
            val bounds = timesOutEarly.bounds
            assertTrue(left <= 0L, "timeout $timeout: the deadline had ${left}ns left when the await ended")
            assertTrue(bounds.zipWithNext().all { (a, b) -> b < a }, "timeout $timeout: timed gets $bounds")
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    fun `waits on a clock that lags real time or does not move end soon after the time first given`() {
        // CALL-8: a clock that moves a millisecond with each read, not with real time, or that does
        // not move, keeps showing time left after a real wait; no wait goes past the real time first
        // given, when the clock is taken to have reached the deadline.
        val ticks = java.util.concurrent.atomic.AtomicLong()
        val clocks =
            mapOf(
                "lagging" to fakeClock { ticks.addAndGet(1_000_000L) },
                "still" to fakeClock { 0L },
            )
        val waits =
            mapOf<String, (Call) -> Unit>(
                "await" to { call -> call.await(CompletableFuture<String>()) },
                "sleep" to { call -> call.sleep(Duration.ofSeconds(5)) },
                "awaitUntil" to { call ->
                    call.awaitUntil { left ->
                        Thread.sleep(minOf(left.toMillis(), 20L))
                        false
                    }
                },
                "awaitUntil, each try waiting all it is given" to { call ->
                    call.awaitUntil { left ->
                        Clock.SYSTEM.sleep(left)
                        false
                    }
                },
            )
        val options = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
        for ((clockName, clock) in clocks) {
            for ((waitName, wait) in waits) {
                val call = Call(Call.nextId(), options, clock)
                val start = System.nanoTime()

                assertFailsWith<DeadlineExceededException> { wait(call) }

                val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                assertTrue(
                    elapsedMillis in 180L until 330L,
                    "$waitName on a $clockName clock took ${elapsedMillis}ms for a 200ms deadline",
                )
            }
        }
    }

    @Test
    fun `waits on a clock at half real speed end at the time first given, each cut to the time left`() {
        // CALL-8: a wait that ends at half its bound leaves this clock showing time left; it is
        // repeated, each time given no more than the real time left of the first bound, until that
        // real time has passed, never ending before it.
        val base = System.nanoTime()
        val halfSpeed = fakeClock(::sleepHalf) { (System.nanoTime() - base) / 2 }
        val waits =
            mapOf<String, (Call, MutableList<Long>) -> Unit>(
                "await" to { call, ends -> call.await(HalfBoundFuture<String>(ends)) },
                "sleep" to { call, ends ->
                    sleepEnds.set(ends)
                    try {
                        call.sleep(Duration.ofSeconds(5))
                    } finally {
                        sleepEnds.remove()
                    }
                },
            )
        val options = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
        for ((name, wait) in waits) {
            val ends = java.util.concurrent.CopyOnWriteArrayList<Long>()
            val call = Call(Call.nextId(), options, halfSpeed)
            val start = System.nanoTime()

            assertFailsWith<DeadlineExceededException> { wait(call, ends) }

            val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
            assertTrue(elapsedMillis in 190L until 500L, "$name took ${elapsedMillis}ms for a 200ms deadline")
            val firstEnd = ends.first()
            val past = ends.map { TimeUnit.NANOSECONDS.toMicros(it - firstEnd) }
            assertTrue(past.all { it <= 5_000L }, "$name: each wait's end past the first's, in µs: $past")
        }
    }

    @Test
    fun `an await keeps waiting under a deadline whose real end overflows a nanoTime reading`() {
        // CALL-8: the real end of the first bound is compared by subtraction, so a deadline near
        // Long.MAX_VALUE nanoseconds on a clock that starts near zero still leaves time to wait.
        val base = System.nanoTime()
        val fromZero = fakeClock { System.nanoTime() - base }
        val options = RequestOptions.builder().timeout(Duration.ofNanos(Long.MAX_VALUE - 1_000_000_000L)).build()
        val call = Call(Call.nextId(), options, fromZero)
        val gets = AtomicInteger()
        val timesOutOnce =
            object : java.util.concurrent.Future<String> {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

                override fun isCancelled(): Boolean = false

                override fun isDone(): Boolean = false

                override fun get(): String = throw UnsupportedOperationException("untimed get")

                override fun get(
                    timeout: Long,
                    unit: TimeUnit,
                ): String = if (gets.incrementAndGet() == 1) throw java.util.concurrent.TimeoutException() else "done"
            }

        assertEquals("done", call.await(timesOutOnce))
        assertEquals(2, gets.get())
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    fun `an awaitUntil on a clock that does not move names the attempt deadline when it comes first`() {
        // CALL-5 and CALL-8: once the real time first given has passed, the deadline taken as
        // reached is the earliest one, here the attempt's, with call time left.
        val options =
            RequestOptions.builder().timeout(Duration.ofSeconds(10)).attemptTimeout(Duration.ofMillis(100)).build()
        val call = Call(Call.nextId(), options, fakeClock { 0L })
        call.startAttemptDeadline()

        val thrown =
            assertFailsWith<NetworkException> {
                call.awaitUntil { left ->
                    Clock.SYSTEM.sleep(left)
                    false
                }
            }

        assertTrue(thrown.isRetryable)
        assertFalse(call.isCallDeadlineFlagSet(), "the call deadline must not be marked")
    }

    @Test
    fun `an awaitUntil reads the clock before real time for its real end`() {
        // CALL-8: with a clock that follows real time, a deadline is thrown only once the clock has
        // reached it. The clock pauses on its first read inside awaitUntil's loop, where the real end
        // is taken; reading real time first would put that end before the clock's deadline.
        val paused = java.util.concurrent.atomic.AtomicBoolean()
        val pausesOnce =
            fakeClock {
                val inLoop = Thread.currentThread().stackTrace.any { it.methodName.contains("awaitUntilInsideRegion") }
                if (inLoop && paused.compareAndSet(false, true)) {
                    Thread.sleep(30)
                }
                System.nanoTime()
            }
        val call = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofMillis(200)).build(), pausesOnce)

        assertFailsWith<DeadlineExceededException> {
            call.awaitUntil { left ->
                Thread.sleep(minOf(left.toMillis(), 5L))
                false
            }
        }

        assertTrue(paused.get(), "the clock must have paused inside the loop")
        val left = call.remainingNanosUnchecked()
        assertTrue(left <= 0L, "the deadline had ${left}ns left when awaitUntil ended")
    }

    @Test
    fun `a sync call waiting on a stage on a clock that lags real time or does not move ends`() {
        // CALL-8: the sync driver's park for a stage takes a clock that has not kept pace with real
        // time by the end of the time first given to have reached the deadline, as an async call's
        // wait for a stage does; a park woken early waits on toward that same end.
        val ticks = java.util.concurrent.atomic.AtomicLong()
        val rows =
            listOf(
                Triple("lagging", fakeClock { ticks.addAndGet(1_000_000L) }, false),
                Triple("still", fakeClock { 0L }, false),
                Triple("still, woken every 50 ms", fakeClock { 0L }, true),
            )
        val options = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
        val waker = Executors.newSingleThreadScheduledExecutor()
        try {
            for ((name, clock, wakeEarly) in rows) {
                val start = System.nanoTime()

                val outcome =
                    sendSyncOnStage(clock, options, CompletableFuture()) { stageThread ->
                        if (wakeEarly) {
                            waker.scheduleAtFixedRate(
                                { java.util.concurrent.locks.LockSupport.unpark(stageThread) },
                                50,
                                50,
                                TimeUnit.MILLISECONDS,
                            )
                        }
                    }

                val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                assertTrue(outcome.exceptionOrNull() is DeadlineExceededException, "$name clock: $outcome")
                assertTrue(elapsedMillis in 180L until 500L, "$name clock: took ${elapsedMillis}ms for 200ms")
            }
        } finally {
            waker.shutdownNow()
        }
    }

    @Test
    fun `a sync call whose stage completes before the deadline delivers on any clock`() {
        // CALL-8: the park's real end decides only when no resumption has arrived, so a stage that
        // completes in time delivers on a clock that follows real time and on one that does not move.
        val options = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
        val completer = Executors.newSingleThreadScheduledExecutor()
        try {
            for ((name, clock) in listOf("system" to Clock.SYSTEM, "still" to fakeClock { 0L })) {
                val stage = CompletableFuture<Unit>()
                completer.schedule({ stage.complete(Unit) }, 50, TimeUnit.MILLISECONDS)

                val outcome = sendSyncOnStage(clock, options, stage)

                assertEquals(200, outcome.getOrNull()?.status?.code, "$name clock: $outcome")
                outcome.getOrNull()?.close()
            }
        } finally {
            completer.shutdownNow()
        }
    }

    @Test
    fun `a sync call parked on a stage on a clock that does not move names the attempt deadline`() {
        // CALL-5 and CALL-8: once the real time first given has passed, the park takes the earliest
        // deadline, here the attempt's, to have been reached, so the call fails as an attempt does.
        val options =
            RequestOptions.builder().timeout(Duration.ofSeconds(10)).attemptTimeout(Duration.ofMillis(100)).build()

        val outcome = sendSyncOnStage(fakeClock { 0L }, options, CompletableFuture())

        assertTrue(outcome.exceptionOrNull() is NetworkException, "outcome: $outcome")
    }

    /**
     * Sends one sync call whose auth slot waits on [stage], from a thread of its own, and returns what
     * it gave within 10 s; [onStageThread] gets the thread parked on [stage].
     */
    private fun sendSyncOnStage(
        clock: Clock,
        options: RequestOptions,
        stage: CompletableFuture<Unit>,
        onStageThread: (Thread) -> Unit = {},
    ): Result<org.dexpace.sdk.core.http.response.Response> {
        val slot =
            object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                override val description: String = "waits-on-a-stage"

                override suspend fun execute(
                    call: Call,
                    request: org.dexpace.sdk.core.http.request.Request,
                    chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                    nextStage: Int,
                ): org.dexpace.sdk.core.http.response.Response {
                    onStageThread(Thread.currentThread())
                    org.dexpace.sdk.core.http.pipeline.Suspensions.awaitStage(
                        call = call,
                        stage = stage,
                        isTransportStage = false,
                    )
                    return call.descend(nextStage, request, chainAttributes)
                }
            }
        val pipeline =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(
                org.dexpace.sdk.core.testing.FakeHttpTransport().respond { r, _ ->
                    org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r)
                },
            )
                .clock(clock)
                .configureAuthSlot(slot)
                .build()
        val req =
            org.dexpace.sdk.core.http.request.Request.builder()
                .method(org.dexpace.sdk.core.http.request.Method.GET)
                .url(java.net.URL("https://api.example/sync-stage"))
                .build()
        val runner = Executors.newSingleThreadExecutor()
        try {
            return runner.submit<Result<org.dexpace.sdk.core.http.response.Response>> {
                runCatching { pipeline.send(req, options) }
            }.get(10, TimeUnit.SECONDS)
        } finally {
            runner.shutdownNow()
        }
    }

    @Test
    fun `an engine wait on a stage that times out early ends with the call deadline passed`() {
        // CALL-8 at the engine's blocking wait for a stage, which an async call with a deadline and
        // no scheduler takes: a timed get that ends short of the time left is followed by another.
        // The timeout leaves each call time to reach the stage on a slow machine; the time left
        // when the wait begins has an arbitrary sub-millisecond part, which the stage's get drops.
        val leftAtEnd = java.util.concurrent.ConcurrentLinkedQueue<Long>()
        val slot =
            object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                override val description: String = "early-timeout-stage"

                override suspend fun execute(
                    call: Call,
                    request: org.dexpace.sdk.core.http.request.Request,
                    chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                    nextStage: Int,
                ): org.dexpace.sdk.core.http.response.Response {
                    try {
                        org.dexpace.sdk.core.http.pipeline.Suspensions.awaitStage(
                            call = call,
                            stage = TimesOutEarlyStage<Unit>(),
                            isTransportStage = false,
                        )
                    } catch (e: DeadlineExceededException) {
                        leftAtEnd.add(call.remainingNanosUnchecked())
                        throw e
                    }
                    return call.descend(nextStage, request, chainAttributes)
                }
            }
        val pool = Executors.newSingleThreadExecutor()
        try {
            val transport =
                org.dexpace.sdk.core.testing.FakeHttpTransport().respond { r, _ ->
                    org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r)
                }
            val pipeline =
                org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(transport)
                    .executor(pool)
                    .configureAuthSlot(slot)
                    .build()
            val req =
                org.dexpace.sdk.core.http.request.Request.builder()
                    .method(org.dexpace.sdk.core.http.request.Method.GET)
                    .url(java.net.URL("https://api.example/early-stage-deadline"))
                    .build()
            val options = RequestOptions.builder().timeout(Duration.ofMillis(250)).build()
            repeat(10) { run ->
                val ex =
                    assertFailsWith<java.util.concurrent.ExecutionException> {
                        pipeline.sendAsync(req, options).get(5, TimeUnit.SECONDS)
                    }
                assertTrue(ex.cause is DeadlineExceededException, "run $run: ${ex.cause}")
            }

            assertEquals(10, leftAtEnd.size, "every call must reach the stage's wait")
            assertTrue(leftAtEnd.all { it <= 0L }, "time left when the waits ended: $leftAtEnd")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `sleep with maximal duration slices safely and stops on interrupt`() {
        val call = Call(Call.nextId(), RequestOptions.EMPTY, Clock.SYSTEM)
        val started = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val future =
                pool.submit {
                    started.countDown()
                    assertFailsWith<InterruptedIOException> {
                        call.sleep(Duration.ofSeconds(Long.MAX_VALUE))
                    }
                    assertTrue(Thread.interrupted(), "interrupt flag must be restored")
                }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            pool.shutdownNow()
            future.get(5, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `sleep on cancelled call fails immediately without sleeping`() {
        val clock = FixedClock()
        val call = Call(Call.nextId(), RequestOptions.EMPTY, clock)
        call.cancel()
        assertFailsWith<InterruptedIOException> { call.sleep(Duration.ofSeconds(5)) }
        assertEquals(0L, clock.monotonic())
    }

    @Test
    fun `sleep on NONE completes for zero duration and honors interrupt`() {
        Call.NONE.sleep(Duration.ZERO)
        Call.NONE.sleep(Duration.ofMillis(-1))
        Thread.currentThread().interrupt()
        try {
            assertFailsWith<InterruptedIOException> { Call.NONE.sleep(Duration.ofSeconds(1)) }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `await unwraps errors, wraps foreign cancel, and keeps timed-out future running`() {
        val clock = FixedClock()
        val call = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(5)).build(), clock)

        // Normal completion
        assertEquals("ok", call.await(CompletableFuture.completedFuture("ok")))

        // Unwrapping IOException, RuntimeException, Error, and checked Exception
        val io = IOException("io-err")
        val ioFuture = CompletableFuture<String>().apply { completeExceptionally(io) }
        assertSame(io, assertFailsWith<IOException> { call.await(ioFuture) })

        val rt = IllegalStateException("rt-err")
        val rtFuture = CompletableFuture<String>().apply { completeExceptionally(rt) }
        assertSame(rt, assertFailsWith<IllegalStateException> { call.await(rtFuture) })

        val err = AssertionError("err")
        val errFuture = CompletableFuture<String>().apply { completeExceptionally(err) }
        assertSame(err, assertFailsWith<AssertionError> { call.await(errFuture) })

        val checked = Exception("checked-err")
        val checkedFuture = CompletableFuture<String>().apply { completeExceptionally(checked) }
        val wrapped = assertFailsWith<IOException> { call.await(checkedFuture) }
        assertSame(checked, wrapped.cause)

        // Foreign cancellation becomes IOException carrying CancellationException
        val cancelledFuture = CompletableFuture<String>().apply { cancel(false) }
        val cancelWrapped = assertFailsWith<IOException> { call.await(cancelledFuture) }
        assertTrue(cancelWrapped.cause is java.util.concurrent.CancellationException)

        // Timed-out await with real 50ms deadline leaves foreign future uncancelled
        val realCall =
            Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofMillis(50)).build(), Clock.SYSTEM)
        val neverCompletes = CompletableFuture<String>()
        val startNanos = System.nanoTime()
        assertFailsWith<DeadlineExceededException> { realCall.await(neverCompletes) }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        assertTrue(elapsedMs >= 40L, "expected wait close to 50ms deadline, elapsed=${elapsedMs}ms")
        assertFalse(neverCompletes.isCancelled, "await must never cancel a foreign future on timeout")
    }

    @Test
    fun `await cancels cleanly when call is cancelled while waiting or before starting`() {
        val call = Call(Call.nextId(), RequestOptions.EMPTY, Clock.SYSTEM)
        val pending = CompletableFuture<String>()
        val started = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            val worker =
                pool.submit {
                    started.countDown()
                    assertFailsWith<InterruptedIOException> { call.await(pending) }
                }
            assertTrue(started.await(5, TimeUnit.SECONDS))
            // Wait until worker is parked inside await's blocking region
            while (call.regionState == null) {
                Thread.yield()
            }
            call.cancel()
            worker.get(5, TimeUnit.SECONDS)
            assertFalse(pending.isCancelled, "cancelling call must not cancel a foreign future")

            // Already cancelled throws immediately
            assertFailsWith<InterruptedIOException> { call.await(CompletableFuture.completedFuture("late")) }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `awaitUntil repeats until true, passes non-negative remaining, and stops at deadline or cancel`() {
        val clock = FixedClock()
        val call = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(5)).build(), clock)

        // Returns true on 2nd call
        val attempts = AtomicInteger(0)
        call.awaitUntil { rem ->
            assertTrue(!rem.isNegative, "remaining must never be negative")
            if (attempts.incrementAndGet() == 1) {
                clock.advance(Duration.ofSeconds(1))
                false
            } else {
                assertEquals(Duration.ofSeconds(4), rem)
                true
            }
        }
        assertEquals(2, attempts.get())

        // Never succeeds -> throws DeadlineExceededException when clock passes deadline
        assertFailsWith<DeadlineExceededException> {
            call.awaitUntil { _ ->
                clock.advance(Duration.ofSeconds(2))
                false
            }
        }

        // Unbounded wait receives Duration.ofNanos(Long.MAX_VALUE)
        val unbounded = Call(Call.nextId(), RequestOptions.EMPTY, clock)
        unbounded.awaitUntil { rem ->
            assertEquals(Duration.ofNanos(Long.MAX_VALUE), rem)
            true
        }

        // Throwing wait propagates unchanged
        val boom = IllegalArgumentException("bad wait")
        assertSame(boom, assertFailsWith<IllegalArgumentException> { unbounded.awaitUntil { throw boom } })

        // NONE passes unbounded duration and returns on true
        Call.NONE.awaitUntil { rem ->
            assertEquals(Duration.ofNanos(Long.MAX_VALUE), rem)
            true
        }
    }

    @Test
    fun `sendAsync waits work on pool and direct executors with deadlines and cancellation`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            verifyAsyncWaitsOnExecutor(pool, testExternalCancel = true)
            verifyAsyncWaitsOnExecutor(java.util.concurrent.Executor { it.run() }, testExternalCancel = false)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `sendAsync waits work on virtual thread executor with deadlines and cancellation`() {
        val vt = org.dexpace.sdk.core.http.pipeline.TestExecutors.virtualThreadExecutorOrNull()
        org.junit.jupiter.api.Assumptions.assumeTrue(vt != null, "Virtual threads require JDK 21+")
        try {
            verifyAsyncWaitsOnExecutor(vt!!, testExternalCancel = true)
        } finally {
            vt?.shutdownNow()
        }
    }

    private fun verifyAsyncWaitsOnExecutor(
        executor: java.util.concurrent.Executor,
        testExternalCancel: Boolean,
    ) {
        val req = org.dexpace.sdk.core.http.pipeline.TestExecutors.sampleRequest("/waits-async")
        val transport =
            org.dexpace.sdk.core.testing.FakeHttpTransport().respond { r, _ ->
                org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r)
            }
        // Normal sleep + await + awaitUntil inside an async pipeline call
        val clock = FixedClock()
        val pipeline =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(transport)
                .clock(clock)
                .executor(executor)
                .intercept(org.dexpace.sdk.core.http.pipeline.Position.CALL) { r, chain ->
                    chain.call.sleep(Duration.ofMillis(10))
                    val v = chain.call.await(CompletableFuture.completedFuture("ok"))
                    assertEquals("ok", v)
                    chain.call.awaitUntil { true }
                    chain.proceed(r)
                }
                .build()
        pipeline.sendAsync(req).get(5, TimeUnit.SECONDS).close()
        assertEquals(Duration.ofMillis(10).toNanos(), clock.monotonic())

        // Deadline exceeded during call.sleep inside sendAsync -> DeadlineExceededException
        val deadlineOpts = RequestOptions.builder().timeout(Duration.ofMillis(5)).build()
        val deadlineEx =
            assertFailsWith<java.util.concurrent.ExecutionException> {
                pipeline.sendAsync(req, deadlineOpts).get(5, TimeUnit.SECONDS)
            }
        assertTrue(
            deadlineEx.cause is DeadlineExceededException,
            "expected DeadlineExceededException, got ${deadlineEx.cause}",
        )

        if (testExternalCancel) {
            verifyAsyncWaitExternalCancel(req, executor)
        }
    }

    private fun verifyAsyncWaitExternalCancel(
        req: org.dexpace.sdk.core.http.request.Request,
        executor: java.util.concurrent.Executor,
    ) {
        val entered = CountDownLatch(1)
        val sawInterrupted = java.util.concurrent.atomic.AtomicBoolean(false)
        val never = CompletableFuture<String>()
        val transport =
            org.dexpace.sdk.core.testing.FakeHttpTransport().respond { r, _ ->
                org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r)
            }
        val pipeline =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(transport)
                .executor(executor)
                .intercept(org.dexpace.sdk.core.http.pipeline.Position.CALL) { r, chain ->
                    entered.countDown()
                    try {
                        chain.call.await(never)
                    } catch (e: InterruptedIOException) {
                        sawInterrupted.set(true)
                        throw e
                    }
                    chain.proceed(r)
                }
                .build()
        val future = pipeline.sendAsync(req)
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertTrue(future.cancel(false))
        val done = CountDownLatch(1)
        executor.execute { done.countDown() }
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertTrue(sawInterrupted.get(), "cancelling async future must interrupt call.await")
        assertFalse(never.isCancelled, "cancelling call must not cancel foreign future")
    }

    @Test
    fun `FixedClock call await and awaitStageBlocking throw DeadlineExceededException when only call timeout is set`() {
        val clock = FixedClock()
        val call =
            Call(
                id = 101L,
                options = RequestOptions.builder().timeout(Duration.ofMillis(50)).build(),
                clock = clock,
                trustRoot = java.net.URL("https://api.example/fixed-deadline"),
            )
        val never = CompletableFuture<String>()
        assertFailsWith<DeadlineExceededException> {
            call.await(never)
        }
        assertFalse(call.isCancelled, "call deadline abort must not set isCancelled")
        assertTrue((call.flags and Call.FLAG_CALL_DEADLINE) != 0, "call deadline abort must set FLAG_CALL_DEADLINE")

        val clock2 = FixedClock()
        val neverStage = CompletableFuture<String>()
        val pool = java.util.concurrent.Executors.newSingleThreadExecutor()
        try {
            val slot =
                object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                    override val description: String = "fixed-clock-await-stage"

                    override suspend fun execute(
                        call: Call,
                        request: org.dexpace.sdk.core.http.request.Request,
                        chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                        nextStage: Int,
                    ): org.dexpace.sdk.core.http.response.Response {
                        org.dexpace.sdk.core.http.pipeline.Suspensions.awaitStage(
                            call = call,
                            stage = neverStage,
                            isTransportStage = false,
                        )
                        return call.descend(nextStage, request, chainAttributes)
                    }
                }
            val transport =
                org.dexpace.sdk.core.testing.FakeHttpTransport().respond { r, _ ->
                    org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r)
                }
            val pipeline =
                org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(transport)
                    .clock(clock2)
                    .executor(pool)
                    .configureAuthSlot(slot)
                    .build()
            val req =
                org.dexpace.sdk.core.http.request.Request.builder()
                    .method(org.dexpace.sdk.core.http.request.Method.GET)
                    .url(java.net.URL("https://api.example/fixed-stage-deadline"))
                    .build()
            val ex =
                assertFailsWith<java.util.concurrent.ExecutionException> {
                    pipeline.sendAsync(req, RequestOptions.builder().timeout(Duration.ofMillis(50)).build())
                        .get(5, TimeUnit.SECONDS)
                }
            assertTrue(
                ex.cause is DeadlineExceededException,
                "expected DeadlineExceededException from awaitStageBlocking, got ${ex.cause}",
            )
        } finally {
            pool.shutdownNow()
        }
    }
}

/** A future that never completes and whose timed `get` ends early, sleeping whole milliseconds only. */
private class TimesOutEarlyFuture<T> : java.util.concurrent.Future<T> {
    /** The time each timed `get` was given, in nanoseconds. */
    val bounds: MutableList<Long> = java.util.concurrent.CopyOnWriteArrayList()

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

    override fun isCancelled(): Boolean = false

    override fun isDone(): Boolean = false

    override fun get(): T = throw UnsupportedOperationException("untimed get")

    override fun get(
        timeout: Long,
        unit: TimeUnit,
    ): T {
        bounds.add(unit.toNanos(timeout))
        Thread.sleep(unit.toMillis(timeout))
        throw java.util.concurrent.TimeoutException()
    }
}

/** A stage that never completes and whose timed `get` ends early, sleeping whole milliseconds only. */
private class TimesOutEarlyStage<T> : CompletableFuture<T>() {
    override fun get(
        timeout: Long,
        unit: TimeUnit,
    ): T {
        Thread.sleep(unit.toMillis(timeout))
        throw java.util.concurrent.TimeoutException()
    }
}

/** A clock whose [monotonic] reading [reads] gives and whose sleep is [sleeps]. */
private fun fakeClock(
    sleeps: (Duration) -> Unit = Clock.SYSTEM::sleep,
    reads: () -> Long,
): Clock =
    object : Clock {
        override fun now(): java.time.Instant = Clock.SYSTEM.now()

        override fun monotonic(): Long = reads()

        override fun sleep(duration: Duration) = sleeps(duration)
    }

/** Where [sleepHalf] records the real end of each sleep's bound, for the thread that sleeps. */
private val sleepEnds = ThreadLocal<MutableList<Long>>()

/** Sleeps half of [duration] in real time, recording the real time at which [duration] would end. */
private fun sleepHalf(duration: Duration) {
    sleepEnds.get()?.add(System.nanoTime() + duration.toNanos())
    Clock.SYSTEM.sleep(duration.dividedBy(2))
}

/** A future that never completes and whose timed `get` ends at half its bound, recording where it would end. */
private class HalfBoundFuture<T>(
    private val ends: MutableList<Long>,
) : java.util.concurrent.Future<T> {
    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

    override fun isCancelled(): Boolean = false

    override fun isDone(): Boolean = false

    override fun get(): T = throw UnsupportedOperationException("untimed get")

    override fun get(
        timeout: Long,
        unit: TimeUnit,
    ): T {
        val nanos = unit.toNanos(timeout)
        ends.add(System.nanoTime() + nanos)
        Clock.SYSTEM.sleep(Duration.ofNanos(nanos / 2))
        throw java.util.concurrent.TimeoutException()
    }
}
