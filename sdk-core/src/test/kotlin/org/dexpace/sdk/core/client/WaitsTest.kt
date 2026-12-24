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
import kotlin.test.assertNotNull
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
    fun `a deadline read once keeps its kind however the attempt deadline changes after`() {
        // CALL-5: withEarliestDeadline returns (ownerClock, ownerDeadlineNanos, isCallDeadline) from
        // one reading, so stopping or starting an attempt deadline after cannot rename it.
        val clock = FixedClock()
        val options =
            RequestOptions.builder().timeout(
                Duration.ofMillis(400),
            ).attemptTimeout(Duration.ofMillis(100)).build()
        val call = Call(Call.nextId(), options, clock)
        call.startAttemptDeadline()
        call.withEarliestDeadline { ownerClock, deadlineNanos, isCall ->
            assertSame(clock, ownerClock)
            assertEquals(Duration.ofMillis(100).toNanos(), deadlineNanos)
            assertFalse(isCall, "the attempt deadline read before stopping")
        }
        call.stopAttemptDeadline()

        call.withEarliestDeadline { ownerClock, deadlineNanos, isCall ->
            assertSame(clock, ownerClock)
            assertEquals(Duration.ofMillis(400).toNanos(), deadlineNanos)
            assertTrue(isCall, "the call deadline read after attempt stopped")
        }
        call.startAttemptDeadline()

        val child = Call(Call.nextId(), RequestOptions.EMPTY, clock, parent = call)
        child.withEarliestDeadline { ownerClock, deadlineNanos, isCall ->
            assertSame(clock, ownerClock)
            assertEquals(Duration.ofMillis(100).toNanos(), deadlineNanos)
            assertFalse(isCall, "a bound parent's attempt deadline")
        }
        child.withEarliestDeadline(includeOwnAttempt = false) { _, _, isCall ->
            assertFalse(isCall, "RETRY-46: parent's attempt deadline still counts between child's attempts")
        }
        call.withEarliestDeadline(includeOwnAttempt = false) { _, _, isCall ->
            assertTrue(isCall, "RETRY-46: own attempt deadline excluded between own attempts")
        }
    }

    @Test
    fun `cross-clock child near Long MAX_VALUE preserves parent deadline in remaining, sleep, and awaitUntil`() {
        // CALL-4, CALL-5, CFG-16: evaluating each deadline on its owner clock avoids lossy projection
        // onto a child clock whose monotonic counter is near Long.MAX_VALUE.
        for (childReading in listOf(Long.MAX_VALUE, Long.MAX_VALUE - 1L, Long.MAX_VALUE - 1_000_000L)) {
            val parentClock = FixedClock()
            val parentOpts = RequestOptions.builder().timeout(Duration.ofSeconds(10)).build()
            val parent = Call(Call.nextId(), parentOpts, parentClock)
            val slept = ArrayList<Duration>()
            val childClock =
                fakeClock(
                    sleeps = { d ->
                        slept.add(d)
                        parentClock.advance(d)
                    },
                ) { childReading }
            val child = Call(Call.nextId(), RequestOptions.EMPTY, childClock, parent = parent)

            assertEquals(Duration.ofSeconds(10), child.remaining(), "childClock=$childReading: full 10s remaining")
            child.withEarliestDeadline { ownerClock, ownerDeadline, isCall ->
                assertSame(parentClock, ownerClock)
                assertEquals(Duration.ofSeconds(10).toNanos(), ownerDeadline)
                assertTrue(isCall, "childClock=$childReading: parent call deadline must stay classified as call")
            }

            // awaitUntil must receive the full 10s remaining and succeed without false deadline failure.
            val seenWaitArgs = ArrayList<Duration>()
            child.awaitUntil { rem ->
                seenWaitArgs.add(rem)
                true
            }
            assertEquals(listOf(Duration.ofSeconds(10)), seenWaitArgs, "childClock=$childReading: awaitUntil budget")

            // Sleep within parent budget succeeds and advances parent clock by 3s.
            child.sleep(Duration.ofSeconds(3))
            assertEquals(listOf(Duration.ofSeconds(3)), slept, "childClock=$childReading: sleep 3s")
            assertEquals(Duration.ofSeconds(7), child.remaining(), "childClock=$childReading: 7s left after 3s sleep")

            // Exceeding parent budget during awaitUntil throws DeadlineExceededException, never attempt timeout.
            val expiredInAwait =
                assertFailsWith<DeadlineExceededException> {
                    child.awaitUntil { rem ->
                        assertEquals(Duration.ofSeconds(7), rem)
                        parentClock.advance(Duration.ofSeconds(7))
                        false
                    }
                }
            assertEquals(CALL_DEADLINE_EXCEEDED, expiredInAwait.message)
        }
    }

    @Test
    fun `the time left reads as unbounded with no deadline in force on a clock reading below zero`() {
        // CFG-16 allows a monotonic reading below zero, where the time left before no deadline would
        // overflow into a passed one.
        val belowZero = fakeClock { -5_000_000_000L }
        val options = RequestOptions.builder().attemptTimeout(Duration.ofMillis(100)).build()
        val call = Call(Call.nextId(), options, belowZero)
        call.startAttemptDeadline()
        call.stopAttemptDeadline()
        assertEquals(Long.MAX_VALUE, call.remainingNanos(), "a deadline stopped after a caller's check")
    }

    @Test
    fun `a deadline that would end at or past the largest value a monotonic reading can hold is none`() {
        // CALL-4: the largest value a monotonic reading can hold is kept for none in force, so a call
        // or attempt deadline that would end there, or past it as one too large to add would, is none,
        // while one ending a nanosecond earlier is in force.
        for ((nanosBeforeTheEnd, inForce) in listOf(999L to false, 1_000L to false, 1_001L to true)) {
            val clock = fakeClock { Long.MAX_VALUE - nanosBeforeTheEnd }
            val timeout = RequestOptions.builder().timeout(Duration.ofNanos(1_000L)).build()
            assertEquals(
                inForce,
                Call(Call.nextId(), timeout, clock).hasAnyDeadlineInForce(),
                "a 1000 ns call deadline from $nanosBeforeTheEnd ns before Long.MAX_VALUE",
            )
            val attemptTimeout = RequestOptions.builder().attemptTimeout(Duration.ofNanos(1_000L)).build()
            val call = Call(Call.nextId(), attemptTimeout, clock)
            call.startAttemptDeadline()
            assertEquals(
                inForce,
                call.hasAnyDeadlineInForce(),
                "a 1000 ns attempt deadline from $nanosBeforeTheEnd ns before Long.MAX_VALUE",
            )
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    fun `a bounded wait given no deadline waits without a bound`() {
        // CALL-8: the engine's blocking wait for a stage checks that a deadline is in force before it
        // reads it, so the deadline can stop in between; its wait is then unbounded, even on a clock
        // reading below zero or one that does not move, where a timed get ending early once read as
        // the deadline passed. The wait holds until its future completes, without a timed get.
        for (clock in listOf(fakeClock { -5_000_000_000L }, FixedClock())) {
            val call = Call(Call.nextId(), RequestOptions.EMPTY, clock)
            val future =
                object : CompletableFuture<String>() {
                    override fun get(
                        timeout: Long,
                        unit: TimeUnit,
                    ): String = throw java.util.concurrent.TimeoutException()
                }
            val result = java.util.concurrent.atomic.AtomicReference<Result<String>>()
            val waiter =
                Thread {
                    result.set(runCatching { call.getBeforeDeadline(future, clock, Call.NO_DEADLINE, Long.MAX_VALUE) })
                }
            waiter.start()
            try {
                // Polling Thread.State is required here (#606) because CompletableFuture.get() exposes no hook on park.
                val parkDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                while (waiter.isAlive && waiter.state != Thread.State.WAITING && System.nanoTime() < parkDeadline) {
                    Thread.sleep(1)
                }

                assertTrue(waiter.isAlive, "the wait ended before its future completed: ${result.get()}")
                assertEquals(Thread.State.WAITING, waiter.state, "waiter thread did not park within 5 s")
                future.complete("done")
                waiter.join(5_000)
                assertEquals("done", result.get()?.getOrNull(), "${result.get()}")
            } finally {
                future.complete("done")
                waiter.interrupt()
                waiter.join(5_000)
            }
        }
    }

    @Test
    fun `an async stage wait arms its deadline timer only with a deadline in force`() {
        // CALL-9: with no deadline in force a stage wait leaves the scheduler alone, so no timer of
        // an unbounded delay stays queued in the caller's scheduler after the call.
        val scheduled = AtomicInteger()
        val sched =
            object : java.util.concurrent.ScheduledThreadPoolExecutor(1) {
                override fun schedule(
                    command: Runnable,
                    delay: Long,
                    unit: TimeUnit,
                ): java.util.concurrent.ScheduledFuture<*> {
                    scheduled.incrementAndGet()
                    return super.schedule(command, delay, unit)
                }
            }
        val pool = Executors.newSingleThreadExecutor()
        val engine = Executors.newSingleThreadExecutor()
        try {
            val slot =
                object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                    override val description: String = "awaits-a-later-stage"

                    override suspend fun execute(
                        call: Call,
                        request: org.dexpace.sdk.core.http.request.Request,
                        chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                        nextStage: Int,
                    ): org.dexpace.sdk.core.http.response.Response {
                        // The stage completes only once the wait has begun (or after 5 s, should it never
                        // begin), so the wait never takes the fast path for a stage already done, which
                        // arms no timer.
                        val stage = CompletableFuture<Unit>()
                        pool.execute {
                            // Polling activeLeaf is required here (#606) because Suspensions.awaitStage
                            // exposes no test hook when the leaf is published before suspending.
                            val giveUpAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
                            while (call.activeLeaf == null && System.nanoTime() < giveUpAt) {
                                Thread.sleep(1)
                            }
                            stage.complete(Unit)
                        }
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
                    .executor(engine)
                    .scheduler(sched)
                    .configureAuthSlot(slot)
                    .build()
            val req =
                org.dexpace.sdk.core.http.request.Request.builder()
                    .method(org.dexpace.sdk.core.http.request.Method.GET)
                    .url(java.net.URL("https://api.example/awaits-a-later-stage"))
                    .build()
            val deadline = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()

            for ((options, armed) in listOf(RequestOptions.EMPTY to false, deadline to true)) {
                scheduled.set(0)
                pipeline.sendAsync(req, options).get(5, TimeUnit.SECONDS).use { assertEquals(200, it.status.code) }
                assertEquals(armed, scheduled.get() > 0, "timeout=${options.timeout}: ${scheduled.get()} scheduled")
            }
        } finally {
            sched.shutdownNow()
            pool.shutdownNow()
            engine.shutdownNow()
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    fun `a wait names the deadline it read though its attempt deadline stops as it reads the clock`() {
        // CALL-5 at each wait that keeps the deadline it began with (#604): the clock stops the
        // attempt deadline the first time the wait reads it, just after the wait read its deadline,
        // so the wait still ends at that attempt deadline and names it, and the call, with time left,
        // goes on.
        val options =
            RequestOptions.builder().timeout(
                Duration.ofMillis(1000),
            ).attemptTimeout(Duration.ofMillis(100)).build()
        val direct =
            mapOf<String, (Call) -> Unit>(
                "Call.sleepInsideRegion" to { call -> call.sleep(Duration.ofSeconds(5)) },
                "Call.awaitInsideRegion" to { call -> call.await(CompletableFuture<Unit>()) },
            )
        for ((site, wait) in direct) {
            val holder = java.util.concurrent.atomic.AtomicReference<Call>()
            val clock = StopsAttemptAtRead(site, holder)
            val call = Call(Call.nextId(), options, clock)
            holder.set(call)
            call.startAttemptDeadline()

            val thrown = runCatching { wait(call) }.exceptionOrNull()

            assertTrue(clock.hasStopped, "$site never read the clock")
            assertTrue(thrown is NetworkException, "$site: $thrown")
            assertFalse(call.isCallDeadlineFlagSet(), "$site: the call deadline was named")
        }

        val sched = Executors.newSingleThreadScheduledExecutor()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val staged =
                listOf<Triple<String, Boolean, suspend (Call) -> Unit>>(
                    Triple("Suspensions.awaitFutureBoundedInRegion", false, { call -> awaitNeverDone(call) }),
                    Triple("StageLeaf.armDeadlineTimer", true, { call -> awaitNeverDone(call) }),
                    Triple("DelayLeaf.schedule", true, { call ->
                        org.dexpace.sdk.core.http.pipeline.Suspensions.delay(call, Duration.ofSeconds(5))
                    }),
                )
            for ((site, scheduled, wait) in staged) {
                val holder = java.util.concurrent.atomic.AtomicReference<Call>()
                val clock = StopsAttemptAtRead(site, holder)
                val thrown = java.util.concurrent.atomic.AtomicReference<Throwable?>()
                val slot =
                    object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                        override val description: String = "stops-attempt-at-read"

                        override suspend fun execute(
                            call: Call,
                            request: org.dexpace.sdk.core.http.request.Request,
                            chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                            nextStage: Int,
                        ): org.dexpace.sdk.core.http.response.Response {
                            if (call.attempt == 1) {
                                holder.set(call)
                                val failure = runCatching { wait(call) }.exceptionOrNull()
                                thrown.set(failure)
                                failure?.let { throw it }
                            }
                            return call.descend(nextStage, request, chainAttributes)
                        }
                    }
                val builder =
                    org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(
                        org.dexpace.sdk.core.testing.FakeHttpTransport().respond { r, _ ->
                            org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r)
                        },
                    )
                        .executor(pool)
                        .clock(clock)
                        .configureAuthSlot(slot)
                if (scheduled) {
                    builder.scheduler(sched)
                }
                val req =
                    org.dexpace.sdk.core.http.request.Request.builder()
                        .method(org.dexpace.sdk.core.http.request.Method.GET)
                        .url(java.net.URL("https://api.example/stops-attempt-at-read"))
                        .build()

                val status =
                    runCatching {
                        builder.build().sendAsync(
                            req,
                            options,
                        ).get(5, TimeUnit.SECONDS).use { it.status.code }
                    }

                assertTrue(clock.hasStopped, "$site never read the clock")
                assertTrue(thrown.get() is NetworkException, "$site: ${thrown.get()}")
                assertFalse(holder.get().isCallDeadlineFlagSet(), "$site: the call deadline was named")
                assertEquals(200, status.getOrNull(), "$site: the retried attempt: $status")
            }
        } finally {
            sched.shutdownNow()
            pool.shutdownNow()
        }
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

            val left = call.remainingNanos()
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

            val left = call.remainingNanos()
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

            val left = call.remainingNanos()
            val bounds = timesOutEarly.bounds
            assertTrue(left <= 0L, "timeout $timeout: the deadline had ${left}ns left when the await ended")
            assertTrue(bounds.zipWithNext().all { (a, b) -> b < a }, "timeout $timeout: timed gets $bounds")
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    fun `a sleep or await on a clock that lags real time or does not move ends at the time first given`() {
        // CALL-8: a clock that moves a millisecond with each read, not with real time, or that does
        // not move, keeps showing time left after a real wait; a sleep's or an await's repeats go on
        // no longer than the real time first given, when the clock is taken to have reached the deadline.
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
    fun `a sleep or await on a clock at half real speed ends at the time first given, each cut to the time left`() {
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
    fun `a sleep or await whose wait ends early keeps the deadline it began with`() {
        // CALL-8 and CALL-5, as the known limitation sleep's and await's docs state (#604): a wait
        // that ends short of its bound is repeated toward the deadline in force when it began, so an
        // attempt deadline stopped while it waits still ends it, named, and one coming into force
        // does not.
        val wakesEarly =
            fakeClock({ duration -> Thread.sleep(minOf(duration.toMillis(), 20L)) }) { System.nanoTime() }
        val waits =
            mapOf<String, (Call) -> Unit>(
                "await" to { call -> call.await(TimesOutWithin20Ms<String>()) },
                "sleep" to { call -> call.sleep(Duration.ofSeconds(5)) },
            )
        val options =
            RequestOptions.builder().timeout(
                Duration.ofMillis(400),
            ).attemptTimeout(Duration.ofMillis(100)).build()
        val sched = Executors.newSingleThreadScheduledExecutor()
        try {
            for ((name, wait) in waits) {
                for (stopped in listOf(true, false)) {
                    val start = System.nanoTime()
                    val call = Call(Call.nextId(), options, if (name == "sleep") wakesEarly else Clock.SYSTEM)
                    if (stopped) {
                        call.startAttemptDeadline()
                        sched.schedule({ call.stopAttemptDeadline() }, 30, TimeUnit.MILLISECONDS)
                    } else {
                        sched.schedule({ call.startAttemptDeadline() }, 30, TimeUnit.MILLISECONDS)
                    }

                    val thrown = runCatching { wait(call) }.exceptionOrNull()

                    val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                    if (stopped) {
                        assertTrue(thrown is NetworkException, "$name, stopped: $thrown")
                        assertTrue(elapsedMillis in 95L until 300L, "$name, stopped: ended after ${elapsedMillis}ms")
                    } else {
                        assertTrue(thrown is DeadlineExceededException, "$name, arriving: $thrown")
                        assertTrue(elapsedMillis in 380L until 600L, "$name, arriving: ended after ${elapsedMillis}ms")
                    }
                }
            }
        } finally {
            sched.shutdownNow()
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    fun `an engine wait on a stage that times out early keeps the deadline it began with`() {
        // As for await above, at the engine's blocking wait for a stage, which an async call with a
        // deadline and no scheduler takes: an attempt deadline stopped while it waits still ends the
        // wait, named, and one coming into force does not (#604). Each end is measured from the
        // deadline the wait began with, which the engine set before the stage ran.
        val sched = Executors.newSingleThreadScheduledExecutor()
        val pool = Executors.newSingleThreadExecutor()
        try {
            for (stopped in listOf(true, false)) {
                val ended = java.util.concurrent.atomic.AtomicReference<Pair<Throwable?, Long>>()
                val slot =
                    object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                        override val description: String = "attempt-deadline-changes-while-waiting"

                        override suspend fun execute(
                            call: Call,
                            request: org.dexpace.sdk.core.http.request.Request,
                            chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                            nextStage: Int,
                        ): org.dexpace.sdk.core.http.response.Response {
                            if (call.attempt == 1) {
                                if (stopped) {
                                    sched.schedule({ call.stopAttemptDeadline() }, 30, TimeUnit.MILLISECONDS)
                                } else {
                                    call.stopAttemptDeadline()
                                    sched.schedule({ call.startAttemptDeadline() }, 30, TimeUnit.MILLISECONDS)
                                }
                                val thrown =
                                    runCatching {
                                        org.dexpace.sdk.core.http.pipeline.Suspensions.awaitStage(
                                            call = call,
                                            stage = TimesOutWithin20Ms<Unit>(),
                                            isTransportStage = false,
                                        )
                                    }.exceptionOrNull()
                                val began = if (stopped) call.attemptDeadlineNanos else call.callDeadlineNanos
                                ended.set(thrown to call.clock.monotonic() - began)
                                thrown?.let { throw it }
                            }
                            return call.descend(nextStage, request, chainAttributes)
                        }
                    }
                val pipeline =
                    org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(
                        org.dexpace.sdk.core.testing.FakeHttpTransport().respond { r, _ ->
                            org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r)
                        },
                    )
                        .executor(pool)
                        .configureAuthSlot(slot)
                        .build()
                val options =
                    RequestOptions.builder().timeout(
                        Duration.ofMillis(400),
                    ).attemptTimeout(Duration.ofMillis(100)).build()
                val req =
                    org.dexpace.sdk.core.http.request.Request.builder()
                        .method(org.dexpace.sdk.core.http.request.Method.GET)
                        .url(java.net.URL("https://api.example/attempt-deadline-changes-while-waiting"))
                        .build()

                runCatching { pipeline.sendAsync(req, options).get(5, TimeUnit.SECONDS).close() }

                val (thrown, pastNanos) = assertNotNull(ended.get(), "stopped=$stopped: the stage's wait must run")
                val pastMillis = TimeUnit.NANOSECONDS.toMillis(pastNanos)
                if (stopped) {
                    assertTrue(thrown is NetworkException, "stopped: $thrown")
                } else {
                    assertTrue(thrown is DeadlineExceededException, "arriving: $thrown")
                }
                assertTrue(
                    pastNanos >= 0L && pastMillis < 200L,
                    "stopped=$stopped: ended ${pastMillis}ms past the deadline it began with",
                )
            }
        } finally {
            sched.shutdownNow()
            pool.shutdownNow()
        }
    }

    @Test
    @org.junit.jupiter.api.Timeout(30)
    fun `an awaitUntil follows an attempt deadline stopped or re-armed while it waits`() {
        // CALL-5 and CALL-8: awaitUntil reads the clock each round, so an attempt deadline stopped while
        // it waits leaves the call deadline to end it, and one re-armed ends it at its new end.
        val options =
            RequestOptions.builder().timeout(
                Duration.ofMillis(400),
            ).attemptTimeout(Duration.ofMillis(100)).build()
        val sched = Executors.newSingleThreadScheduledExecutor()
        try {
            for (rearm in listOf(false, true)) {
                val start = System.nanoTime()
                val call = Call(Call.nextId(), options, Clock.SYSTEM)
                call.startAttemptDeadline()
                sched.schedule({ call.stopAttemptDeadline() }, 20, TimeUnit.MILLISECONDS)
                if (rearm) {
                    sched.schedule({ call.startAttemptDeadline() }, 50, TimeUnit.MILLISECONDS)
                }

                val thrown =
                    runCatching {
                        call.awaitUntil { left ->
                            Thread.sleep(minOf(left.toMillis(), 10L))
                            false
                        }
                    }.exceptionOrNull()

                val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)
                if (rearm) {
                    assertTrue(thrown is NetworkException, "re-armed: $thrown")
                    assertTrue(
                        elapsedMillis in 140L until 300L,
                        "re-armed: ended after ${elapsedMillis}ms, not at its new end",
                    )
                } else {
                    assertTrue(thrown is DeadlineExceededException, "stopped: $thrown")
                    assertTrue(
                        elapsedMillis in 380L until 600L,
                        "stopped: ended after ${elapsedMillis}ms, not at the call deadline",
                    )
                }
            }
        } finally {
            sched.shutdownNow()
        }
    }

    @Test
    fun `a sync call parked on a stage is not ended by its attempt deadline stopped or re-armed while it parks`() {
        // CALL-5 and CALL-8: the sync park reads the deadlines again when a park returns, so a stage
        // completing after an attempt deadline that was stopped, or re-armed to end later, still
        // delivers.
        val sched = Executors.newScheduledThreadPool(2)
        val runner = Executors.newSingleThreadExecutor()
        try {
            for ((rearm, completeAtMs) in listOf(false to 200L, true to 120L)) {
                val slot =
                    object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                        override val description: String = "attempt-deadline-changes-while-parked"

                        override suspend fun execute(
                            call: Call,
                            request: org.dexpace.sdk.core.http.request.Request,
                            chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                            nextStage: Int,
                        ): org.dexpace.sdk.core.http.response.Response {
                            sched.schedule({ call.stopAttemptDeadline() }, 20, TimeUnit.MILLISECONDS)
                            if (rearm) {
                                sched.schedule({ call.startAttemptDeadline() }, 50, TimeUnit.MILLISECONDS)
                            }
                            val stage = CompletableFuture<Unit>()
                            sched.schedule({ stage.complete(Unit) }, completeAtMs, TimeUnit.MILLISECONDS)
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
                        .configureAuthSlot(slot)
                        .build()
                val options =
                    RequestOptions.builder().timeout(
                        Duration.ofMillis(1000),
                    ).attemptTimeout(Duration.ofMillis(100)).build()
                val req =
                    org.dexpace.sdk.core.http.request.Request.builder()
                        .method(org.dexpace.sdk.core.http.request.Method.GET)
                        .url(java.net.URL("https://api.example/attempt-deadline-changes"))
                        .build()

                val outcome =
                    runner.submit<Result<Int>> {
                        runCatching { pipeline.send(req, options).use { it.status.code } }
                    }.get(5, TimeUnit.SECONDS)

                assertEquals(200, outcome.getOrNull(), "re-armed=$rearm: $outcome")
            }
        } finally {
            sched.shutdownNow()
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
                        leftAtEnd.add(call.remainingNanos())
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

    @Test
    fun `cross-clock child awaits spurious wake, looping sleep, and early-timeout future on owner clock`() {
        val nearMax = Long.MAX_VALUE - 1_000_000L

        // (1) Call.awaitUntilInsideRegion: non-expired spurious wake must re-read ownerClock.
        val awaitUntilParentClock = FixedClock()
        val awaitUntilParent =
            Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(10)).build(), awaitUntilParentClock)
        val awaitUntilChild =
            Call(Call.nextId(), RequestOptions.EMPTY, fakeClock { nearMax }, parent = awaitUntilParent)
        val rounds = AtomicInteger(0)
        val observedRemaining = ArrayList<Duration>()
        awaitUntilChild.awaitUntil { rem ->
            observedRemaining.add(rem)
            if (rounds.incrementAndGet() == 1) {
                awaitUntilParentClock.advance(Duration.ofSeconds(1))
                false
            } else {
                true
            }
        }
        assertEquals(2, rounds.get(), "spurious wake with 9s left on parent clock must loop")
        assertEquals(listOf(Duration.ofSeconds(10), Duration.ofSeconds(9)), observedRemaining)

        // (2) Call.sleepInsideRegion loop: sleep exceeding parent budget repeats on ownerClock.
        val sleepParentClock = FixedClock()
        val sleepParent =
            Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(5)).build(), sleepParentClock)
        val slept = ArrayList<Duration>()
        val sleepChildClock =
            fakeClock(
                sleeps = { d ->
                    slept.add(d)
                    sleepParentClock.advance(minOf(d, Duration.ofSeconds(2)))
                },
            ) { nearMax }
        val sleepChild = Call(Call.nextId(), RequestOptions.EMPTY, sleepChildClock, parent = sleepParent)
        assertFailsWith<DeadlineExceededException> { sleepChild.sleep(Duration.ofSeconds(10)) }
        assertEquals(3, slept.size, "early-waking sleep must repeat until owner clock reaches deadline: $slept")
        assertEquals(Duration.ofSeconds(5).toNanos(), sleepParentClock.monotonic())

        // (3) Call.awaitInsideRegion & Call.getBeforeDeadline: early timeout repeats on ownerClock.
        val awaitParentClock = FixedClock()
        val awaitParent =
            Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(5)).build(), awaitParentClock)
        val awaitChild = Call(Call.nextId(), RequestOptions.EMPTY, fakeClock { nearMax }, parent = awaitParent)
        val getBounds = ArrayList<Long>()
        val gets = AtomicInteger(0)
        val future =
            object : java.util.concurrent.Future<String> {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

                override fun isCancelled(): Boolean = false

                override fun isDone(): Boolean = false

                override fun get(): String = throw UnsupportedOperationException("untimed get")

                override fun get(
                    timeout: Long,
                    unit: TimeUnit,
                ): String {
                    getBounds.add(unit.toNanos(timeout))
                    if (gets.incrementAndGet() == 1) {
                        awaitParentClock.advance(Duration.ofSeconds(1))
                        throw java.util.concurrent.TimeoutException()
                    }
                    return "ok"
                }
            }
        assertEquals("ok", awaitChild.await(future))
        assertEquals(2, getBounds.size, "early-timeout future must repeat on ownerClock")
        assertEquals(Duration.ofSeconds(5).toNanos(), getBounds[0])
        assertTrue(
            getBounds[1] in Duration.ofSeconds(3).toNanos()..Duration.ofSeconds(4).toNanos(),
            "second get bound should reflect 4s left on parent clock, got ${getBounds[1]}",
        )
    }

    @Test
    fun `cross-clock tie between child attempt deadline and parent call deadline picks parent call deadline`() {
        // Call.withCrossClockEarliestDeadline: call deadline must win exact ties across clocks.
        val parentClock = FixedClock()
        val childBase = FixedClock().apply { advance(Duration.ofHours(1)) }
        val parent = Call(Call.nextId(), RequestOptions.builder().timeout(Duration.ofSeconds(5)).build(), parentClock)
        val childClock =
            fakeClock(
                sleeps = { d ->
                    parentClock.advance(d)
                    childBase.advance(d)
                },
            ) { childBase.monotonic() }
        val child =
            Call(
                Call.nextId(),
                RequestOptions.builder().attemptTimeout(Duration.ofSeconds(5)).build(),
                childClock,
                parent = parent,
            )
        child.startAttemptDeadline()

        child.withEarliestDeadline { ownerClock, ownerDeadlineNanos, isCallDeadline ->
            assertSame(parentClock, ownerClock, "parent call deadline must win tie over child attempt deadline")
            assertEquals(Duration.ofSeconds(5).toNanos(), ownerDeadlineNanos)
            assertTrue(isCallDeadline, "tie must classify as call deadline, not attempt deadline")
        }

        val thrown = assertFailsWith<DeadlineExceededException> { child.sleep(Duration.ofSeconds(10)) }
        assertEquals(CALL_DEADLINE_EXCEEDED, thrown.message)
    }

    @Test
    fun `cross-clock child near Long MAX_VALUE uses owner clock in blocking awaitStage, StageLeaf, and DelayLeaf`() {
        val nearMax = Long.MAX_VALUE - 1_000_000L
        val direct = java.util.concurrent.Executor { it.run() }
        val req = org.dexpace.sdk.core.http.pipeline.TestExecutors.sampleRequest("/cross-clock-suspensions")
        val parentOpts = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()

        // (1) Suspensions.awaitFutureBoundedInRegion
        verifyCrossClockBlockingAwaitStage(nearMax, direct, req, parentOpts)

        // (2) StageLeaf.armDeadlineTimer
        verifyCrossClockStageLeafTimer(nearMax, direct, req, parentOpts)

        // (3) DelayLeaf.schedule
        verifyCrossClockDelayLeafTimer(nearMax, direct, req, parentOpts)
    }

    private fun verifyCrossClockBlockingAwaitStage(
        nearMax: Long,
        direct: java.util.concurrent.Executor,
        req: org.dexpace.sdk.core.http.request.Request,
        parentOpts: RequestOptions,
    ) {
        val outerClock = FixedClock()
        val seenTimeouts = ArrayList<Long>()
        val gets = AtomicInteger(0)
        val stage =
            object : CompletableFuture<Unit>() {
                override fun get(
                    timeout: Long,
                    unit: TimeUnit,
                ) {
                    seenTimeouts.add(unit.toNanos(timeout))
                    if (gets.incrementAndGet() == 1) {
                        outerClock.advance(Duration.ofSeconds(1))
                        throw java.util.concurrent.TimeoutException()
                    }
                }
            }
        val slot =
            object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                override val description: String = "cross-clock-blocking-stage"

                override suspend fun execute(
                    call: Call,
                    request: org.dexpace.sdk.core.http.request.Request,
                    chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                    nextStage: Int,
                ): org.dexpace.sdk.core.http.response.Response {
                    org.dexpace.sdk.core.http.pipeline.Suspensions.awaitStage(
                        call = call,
                        stage = stage,
                        isTransportStage = false,
                    )
                    return call.descend(nextStage, request, chainAttributes)
                }
            }
        val leaf =
            org.dexpace.sdk.core.testing.FakeHttpTransport(asyncMode = true).enqueueHandler { r, _ ->
                CompletableFuture.completedFuture(org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r))
            }
        val inner =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(leaf)
                .clock(fakeClock { nearMax })
                .executor(direct)
                .configureAuthSlot(slot)
                .build()
        val outer =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(inner.asTransport())
                .clock(outerClock)
                .executor(direct)
                .build()

        outer.sendAsync(req, parentOpts).get(5, TimeUnit.SECONDS).use { assertEquals(200, it.status.code) }
        assertEquals(2, seenTimeouts.size)
        assertEquals(Duration.ofSeconds(5).toNanos(), seenTimeouts[0])
        assertTrue(
            seenTimeouts[1] in Duration.ofSeconds(3).toNanos()..Duration.ofSeconds(4).toNanos(),
            "second stage get bound should reflect 4s left on outer clock, got ${seenTimeouts[1]}",
        )
    }

    private fun verifyCrossClockStageLeafTimer(
        nearMax: Long,
        direct: java.util.concurrent.Executor,
        req: org.dexpace.sdk.core.http.request.Request,
        parentOpts: RequestOptions,
    ) {
        val outerClock = FixedClock()
        val scheduler = RecordingDelayScheduler()
        val pending = CompletableFuture<org.dexpace.sdk.core.http.response.Response>()
        val leaf = org.dexpace.sdk.core.testing.FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ -> pending }
        val inner =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(leaf)
                .clock(fakeClock { nearMax })
                .executor(direct)
                .scheduler(scheduler)
                .build()
        val outer =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(inner.asTransport())
                .clock(outerClock)
                .executor(direct)
                .build()

        val future = outer.sendAsync(req, parentOpts)
        assertEquals(
            listOf(Duration.ofSeconds(5).toNanos()),
            scheduler.delaysNanos,
            "StageLeaf.armDeadlineTimer must schedule parent remaining 5s, not 0 from child clock",
        )
        pending.complete(org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(req))
        future.get(5, TimeUnit.SECONDS).use { assertEquals(200, it.status.code) }
    }

    private fun verifyCrossClockDelayLeafTimer(
        nearMax: Long,
        direct: java.util.concurrent.Executor,
        req: org.dexpace.sdk.core.http.request.Request,
        parentOpts: RequestOptions,
    ) {
        val outerClock = FixedClock()
        val scheduler = RecordingDelayScheduler()
        val delaySlot =
            object : org.dexpace.sdk.core.http.pipeline.SlotStage {
                override val description: String = "cross-clock-delay"

                override suspend fun execute(
                    call: Call,
                    request: org.dexpace.sdk.core.http.request.Request,
                    chainAttributes: org.dexpace.sdk.core.http.pipeline.ChainAttributes?,
                    nextStage: Int,
                ): org.dexpace.sdk.core.http.response.Response {
                    org.dexpace.sdk.core.http.pipeline.Suspensions.delay(call, Duration.ofSeconds(2))
                    return call.descend(nextStage, request, chainAttributes)
                }
            }
        val leaf =
            org.dexpace.sdk.core.testing.FakeHttpTransport(asyncMode = true).enqueueHandler { r, _ ->
                CompletableFuture.completedFuture(org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse(r))
            }
        val inner =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(leaf)
                .clock(fakeClock { nearMax })
                .executor(direct)
                .scheduler(scheduler)
                .configureAuthSlot(delaySlot)
                .build()
        val outer =
            org.dexpace.sdk.core.http.pipeline.HttpPipeline.builder(inner.asTransport())
                .clock(outerClock)
                .executor(direct)
                .build()

        val future = outer.sendAsync(req, parentOpts)
        assertEquals(
            listOf(Duration.ofSeconds(2).toNanos()),
            scheduler.delaysNanos,
            "DelayLeaf.schedule must schedule full 2s delay against 5s parent budget, not 0 from child clock",
        )
        scheduler.tasks.single().run()
        future.get(5, TimeUnit.SECONDS).use { assertEquals(200, it.status.code) }
    }
}

private class RecordingDelayScheduler : java.util.concurrent.ScheduledExecutorService {
    val delaysNanos = ArrayList<Long>()
    val tasks = ArrayList<Runnable>()

    override fun schedule(
        command: Runnable,
        delay: Long,
        unit: TimeUnit,
    ): java.util.concurrent.ScheduledFuture<*> {
        delaysNanos.add(unit.toNanos(delay))
        tasks.add(command)
        return InertScheduledFuture
    }

    override fun <V : Any?> schedule(
        callable: java.util.concurrent.Callable<V>,
        delay: Long,
        unit: TimeUnit,
    ): java.util.concurrent.ScheduledFuture<V> = throw UnsupportedOperationException()

    override fun scheduleAtFixedRate(
        command: Runnable,
        initialDelay: Long,
        period: Long,
        unit: TimeUnit,
    ): java.util.concurrent.ScheduledFuture<*> = throw UnsupportedOperationException()

    override fun scheduleWithFixedDelay(
        command: Runnable,
        initialDelay: Long,
        delay: Long,
        unit: TimeUnit,
    ): java.util.concurrent.ScheduledFuture<*> = throw UnsupportedOperationException()

    override fun shutdown() = Unit

    override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

    override fun isShutdown(): Boolean = false

    override fun isTerminated(): Boolean = false

    override fun awaitTermination(
        timeout: Long,
        unit: TimeUnit,
    ): Boolean = true

    override fun <T : Any?> submit(task: java.util.concurrent.Callable<T>): java.util.concurrent.Future<T> =
        throw UnsupportedOperationException()

    override fun <T : Any?> submit(
        task: Runnable,
        result: T,
    ): java.util.concurrent.Future<T> = throw UnsupportedOperationException()

    override fun submit(task: Runnable): java.util.concurrent.Future<*> = throw UnsupportedOperationException()

    override fun <T : Any?> invokeAll(
        tasks: MutableCollection<out java.util.concurrent.Callable<T>>,
    ): MutableList<java.util.concurrent.Future<T>> = throw UnsupportedOperationException()

    override fun <T : Any?> invokeAll(
        tasks: MutableCollection<out java.util.concurrent.Callable<T>>,
        timeout: Long,
        unit: TimeUnit,
    ): MutableList<java.util.concurrent.Future<T>> = throw UnsupportedOperationException()

    override fun <T : Any?> invokeAny(tasks: MutableCollection<out java.util.concurrent.Callable<T>>): T =
        throw UnsupportedOperationException()

    override fun <T : Any?> invokeAny(
        tasks: MutableCollection<out java.util.concurrent.Callable<T>>,
        timeout: Long,
        unit: TimeUnit,
    ): T = throw UnsupportedOperationException()

    override fun execute(command: Runnable) = throw UnsupportedOperationException()
}

private object InertScheduledFuture : java.util.concurrent.ScheduledFuture<Any?> {
    override fun getDelay(unit: TimeUnit): Long = 0L

    override fun compareTo(other: java.util.concurrent.Delayed?): Int = 0

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

    override fun isCancelled(): Boolean = false

    override fun isDone(): Boolean = false

    override fun get(): Any? = null

    override fun get(
        timeout: Long,
        unit: TimeUnit,
    ): Any? = null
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

/** A stage that never completes and whose timed `get` ends after at most 20 ms. */
private class TimesOutWithin20Ms<T> : CompletableFuture<T>() {
    override fun get(): T = throw UnsupportedOperationException("untimed get")

    override fun get(
        timeout: Long,
        unit: TimeUnit,
    ): T {
        Thread.sleep(minOf(unit.toMillis(timeout), 20L))
        throw java.util.concurrent.TimeoutException()
    }
}

/** Waits through the engine for a stage that never completes. */
private suspend fun awaitNeverDone(call: Call) {
    org.dexpace.sdk.core.http.pipeline.Suspensions.awaitStage(
        call = call,
        stage = CompletableFuture<Unit>(),
        isTransportStage = false,
    )
}

/**
 * A real-time clock that stops the attempt deadline of the call [call] holds the first time [site],
 * a method named by its class's simple name, reads it.
 */
private class StopsAttemptAtRead(
    private val site: String,
    private val call: java.util.concurrent.atomic.AtomicReference<Call>,
) : Clock {
    private val stopped = java.util.concurrent.atomic.AtomicBoolean()

    /** Whether [site] has read this clock and the attempt deadline was stopped. */
    val hasStopped: Boolean get() = stopped.get()

    override fun now(): java.time.Instant = Clock.SYSTEM.now()

    override fun monotonic(): Long {
        val atSite =
            Thread.currentThread().stackTrace.any {
                "${it.className.substringAfterLast('.')}.${it.methodName}" == site
            }
        if (!stopped.get() && atSite) {
            val current = call.get()
            if (current != null && stopped.compareAndSet(false, true)) {
                current.stopAttemptDeadline()
            }
        }
        return System.nanoTime()
    }

    override fun sleep(duration: Duration) = Clock.SYSTEM.sleep(duration)
}
