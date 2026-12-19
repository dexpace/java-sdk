/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.AbortableLeaf
import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.SdkTask
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.internal.closeQuietly
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater
import java.util.function.BiConsumer
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * Engine driver stored in the coroutine context of every call execution so suspension leaves can
 * hand off resumptions without knowing whether the caller is sync or async (SD-25, SD-26).
 */
internal interface EngineDriver : Continuation<Response>, CoroutineContext.Element {
    override val key: CoroutineContext.Key<*>
        get() = Key

    /** `true` for the async driver, `false` for [SyncDriver]. */
    val isAsync: Boolean

    /** Schedules [task] to execute on the driver's owning thread or executor. */
    fun dispatch(task: Runnable)

    /** Records an executor or scheduler rejection so the async future fails with it (SD-26). */
    fun recordRejection(cause: Throwable) {}

    companion object Key : CoroutineContext.Key<EngineDriver>
}

/**
 * Contract implemented directly by leaf resumption tasks so [CallFuture.dispatch] can unwind a
 * rejected resumption without allocating any wrapper object (SD-26, §6.2.3).
 */
internal interface ResumptionTask : Runnable {
    fun hasStarted(): Boolean

    fun closeCarriedResponse()

    fun unwindRejected(cause: Throwable)
}

/** Internal target invoked by [LeafTimerTask] on deadline or backoff timer expiry. */
internal interface TimerTarget {
    fun onDeadlineTimer(isCallDeadline: Boolean)

    fun onDelayTimer()
}

/**
 * Timer [Runnable] scheduled on a [ScheduledExecutorService] for a suspended leaf (SD-25 (7)).
 *
 * Holds its [leaf] in a single volatile field cleared by the CAS winner or on timer fire so a
 * default-policy `ScheduledThreadPoolExecutor` (where cancelled tasks stay queued until their
 * delay elapses) never retains the leaf, continuation, or call.
 */
internal class LeafTimerTask(
    @Volatile
    internal var leaf: TimerTarget?,
    private val isDeadlineExpiry: Boolean,
    private val isCallDeadline: Boolean,
) : Runnable {
    override fun run() {
        val target = leaf ?: return
        leaf = null
        if (isDeadlineExpiry) {
            target.onDeadlineTimer(isCallDeadline)
        } else {
            target.onDelayTimer()
        }
    }
}

/**
 * The sole home of engine leaf suspension operations: [awaitStage] and [delay] (SD-25).
 *
 * No other file in the SDK calls `suspendCoroutine*`.
 */
internal object Suspensions {
    private const val MAX_UNWRAP_DEPTH = 32

    /**
     * Suspends until [stage] completes, or returns immediately with zero allocation when [stage]
     * is already done (SD-25 (1)–(7)).
     *
     * In async mode without a scheduler, a non-transport stage with an active deadline is awaited
     * blocking inside a [BlockingRegions] region so cancellation and deadlines both bound it
     * (SD-21, CALL-18). Before parking or blocking on an unstarted [SdkTask], claims and runs it
     * inline to avoid starvation on single-threaded executors (SD-26).
     */
    @Throws(IOException::class)
    internal suspend fun <T> awaitStage(
        call: Call,
        stage: CompletionStage<T>,
        isTransportStage: Boolean = true,
        restorePhase: Int = call.phase,
    ): T {
        if (stage is CompletableFuture<T> && stage.isDone) {
            try {
                return unwrapDoneFuture(call, stage, isTransportStage)
            } finally {
                call.phase = restorePhase
            }
        }

        val driver = coroutineContext[EngineDriver]!!
        val shouldBlock =
            !isTransportStage && driver.isAsync && call.plan?.scheduler == null && call.hasAnyDeadlineInForce()
        if (!driver.isAsync || shouldBlock) {
            if (stage is SdkTask<*>) {
                stage.claimAndRunInline()
                if (stage.isDone) {
                    try {
                        @Suppress("UNCHECKED_CAST")
                        return unwrapDoneFuture(call, stage as CompletableFuture<T>, isTransportStage)
                    } finally {
                        call.phase = restorePhase
                    }
                }
            }
        }

        if (shouldBlock) {
            return awaitStageBlocking(call, stage, restorePhase)
        }
        return awaitStageSuspended(call, stage, driver, isTransportStage, restorePhase)
    }

    /**
     * Delays for [duration] bounded by [call]'s active deadlines (SD-25 (8)).
     *
     * Suspends non-blockingly only in async mode when a scheduler is configured; otherwise sleeps
     * through [Call.sleep] inside a blocking region using the pipeline clock.
     */
    @Throws(IOException::class)
    internal suspend fun delay(
        call: Call,
        duration: Duration,
    ) {
        if (duration.isZero || duration.isNegative) {
            call.checkFlagsAndDeadlines()
            return
        }
        val driver = coroutineContext[EngineDriver]
        val scheduler = call.plan?.scheduler
        if (driver == null || !driver.isAsync || scheduler == null) {
            call.sleep(duration)
            return
        }
        delayScheduled(call, duration, driver, scheduler)
    }

    private suspend fun <T> awaitStageSuspended(
        call: Call,
        stage: CompletionStage<T>,
        driver: EngineDriver,
        isTransportStage: Boolean,
        restorePhase: Int,
    ): T =
        suspendCoroutineUninterceptedOrReturn { cont ->
            val leaf = StageLeaf(call, driver, cont, isTransportStage, restorePhase)
            // (1) Record leaf before arming timer or registering callback (SD-25 (6)).
            call.activeLeaf = leaf
            // (2) Arm deadline timer in async mode when scheduler + deadline exist (SD-25 (7)).
            if (driver.isAsync && call.hasAnyDeadlineInForce()) {
                val scheduler = call.plan?.scheduler
                if (scheduler != null) {
                    leaf.armDeadlineTimer(scheduler)
                }
            }
            // (3) Register completion callback BEFORE re-reading flags so late Responses close.
            stage.whenComplete(leaf)
            // (4) Re-read flags ONLY (never touch activeLeaf: stage may have completed inline!).
            recheckFlagsAfterRegister(call, leaf)
            COROUTINE_SUSPENDED
        }

    private suspend fun delayScheduled(
        call: Call,
        duration: Duration,
        driver: EngineDriver,
        scheduler: ScheduledExecutorService,
    ) = suspendCoroutineUninterceptedOrReturn<Unit> { cont ->
        val prevPhase = call.phase
        call.phase = Call.PHASE_WAIT
        val leaf = DelayLeaf(call, driver, cont, prevPhase)
        // (1) Record leaf before scheduling so cancel always meets it (SD-25 (6)).
        call.activeLeaf = leaf
        // (2) Schedule delay / deadline task (SD-25 (7)).
        leaf.schedule(scheduler, duration)
        // (3) Re-read flags ONLY (SD-25 (6)).
        recheckFlagsAfterRegister(call, leaf)
        COROUTINE_SUSPENDED
    }

    private fun recheckFlagsAfterRegister(
        call: Call,
        leaf: AbortableLeaf,
    ) {
        val flags = call.flags
        if ((flags and Call.ABORT_MASK) != 0) {
            val byDeadline = (flags and Call.FLAG_CALL_DEADLINE) != 0 && (flags and Call.FLAG_CANCELLED) == 0
            leaf.abort(byDeadline)
        }
    }

    @Throws(IOException::class)
    private fun <T> unwrapDoneFuture(
        call: Call,
        cf: CompletableFuture<T>,
        isTransportStage: Boolean,
    ): T {
        if (call.isAborted()) {
            closeCompletedResponse(cf)
            throw call.abortException()
        }
        val value = readDoneFutureValue(call, cf, isTransportStage)
        if (isTransportStage && value == null) {
            throw IOException("Async transport completed with null response")
        }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    private fun <T> readDoneFutureValue(
        call: Call,
        cf: CompletableFuture<T>,
        isTransportStage: Boolean,
    ): T? =
        try {
            cf.getNow(null)
        } catch (e: CancellationException) {
            throw mapStageThrowable(call, e, isTransportStage)
        } catch (e: CompletionException) {
            throw mapStageThrowable(call, e, isTransportStage)
        }

    private fun <T> closeCompletedResponse(cf: CompletableFuture<T>) {
        val value =
            try {
                cf.getNow(null)
            } catch (_: Throwable) {
                null
            }
        if (value is Response) {
            closeQuietly(value)
        }
    }

    @Throws(IOException::class)
    private fun <T> awaitStageBlocking(
        call: Call,
        stage: CompletionStage<T>,
        restorePhase: Int,
    ): T {
        val future = stage.toCompletableFuture()
        call.phase = Call.PHASE_WAIT
        try {
            return BlockingRegions.run(call) {
                awaitFutureBoundedInRegion(call, future)
            }
        } finally {
            call.phase = restorePhase
        }
    }

    @Throws(IOException::class)
    private fun <T> awaitFutureBoundedInRegion(
        call: Call,
        future: CompletableFuture<T>,
    ): T {
        val remNanos = call.remainingNanosUnchecked()
        if (remNanos <= 0L) {
            throw handleBlockingDeadlineExpiry(call, null)
        }
        return try {
            future.get(remNanos, TimeUnit.NANOSECONDS)
        } catch (e: Throwable) {
            throw translateBlockingAwaitError(call, e)
        }
    }

    private fun translateBlockingAwaitError(
        call: Call,
        e: Throwable,
    ): Throwable =
        when (e) {
            is TimeoutException -> handleBlockingDeadlineExpiry(call, e)
            is InterruptedException -> {
                Thread.currentThread().interrupt()
                if (call.isAborted()) {
                    call.abortException(e)
                } else {
                    InterruptedIOException("Await interrupted").apply { initCause(e) }
                }
            }
            is ExecutionException, is CancellationException -> mapStageThrowable(call, e, isTransportStage = false)
            else -> e
        }

    private fun handleBlockingDeadlineExpiry(
        call: Call,
        cause: Throwable?,
    ): IOException =
        if (call.isCallDeadlineExceededNow()) {
            call.cancel(byDeadline = true)
            DeadlineExceededException("Call deadline exceeded", cause)
        } else {
            call.fireAbortHooks(finalAbort = false)
            NetworkException("Attempt deadline exceeded", cause)
        }

    internal fun mapStageThrowable(
        call: Call,
        error: Throwable,
        isTransportStage: Boolean,
    ): Throwable {
        val unwrapped = unwrapWrapper(error)
        return when (unwrapped) {
            is CancellationException ->
                if (call.isAborted()) {
                    call.abortException(unwrapped)
                } else {
                    IOException("Async stage was cancelled", unwrapped)
                }
            is IOException -> mapStageIo(call, unwrapped, isTransportStage)
            is RuntimeException, is Error -> unwrapped
            else -> IOException(unwrapped.message ?: "Async stage failed", unwrapped)
        }
    }

    private fun mapStageIo(
        call: Call,
        io: IOException,
        isTransportStage: Boolean,
    ): IOException =
        when {
            call.isCancelled ->
                if (io is InterruptedIOException && io !is SocketTimeoutException) {
                    io
                } else {
                    call.abortException(io)
                }
            call.isCallDeadlineFlagSet() ->
                if (io is DeadlineExceededException) io else call.abortException(io)
            isTransportStage -> TransportFailures.classify(io, call)
            else -> io
        }

    private fun unwrapWrapper(error: Throwable): Throwable {
        var cur = error
        var depth = 0
        while ((cur is CompletionException || cur is ExecutionException) && depth < MAX_UNWRAP_DEPTH) {
            val next = cur.cause
            if (next == null || next === cur) {
                return cur
            }
            cur = next
            depth += 1
        }
        return cur
    }

    internal fun isEarliestDeadlineCallDeadline(call: Call): Boolean {
        var minCall = Long.MAX_VALUE
        var minAttempt = Long.MAX_VALUE
        var cur: Call? = call
        while (cur != null) {
            if (cur.hasCallDeadline && cur.callDeadlineNanos < minCall) {
                minCall = cur.callDeadlineNanos
            }
            if (cur.hasAttemptDeadline && cur.attemptDeadlineNanos < minAttempt) {
                minAttempt = cur.attemptDeadlineNanos
            }
            cur = cur.parent
        }
        return minCall <= minAttempt
    }

    internal fun clearActiveLeafIfSelf(
        call: Call,
        leaf: Any,
    ) {
        ACTIVE_LEAF_UPDATER.compareAndSet(call, leaf, null)
    }

    private val ACTIVE_LEAF_UPDATER: AtomicReferenceFieldUpdater<Call, Any?> =
        AtomicReferenceFieldUpdater.newUpdater(Call::class.java, Any::class.java, "activeLeaf")
}

private const val LEAF_STATE_PENDING = 0
private const val LEAF_STATE_DECIDED = 1

/**
 * Single-object leaf for [Suspensions.awaitStage]: extends [AtomicInteger] for the one-shot CAS
 * state and simultaneously serves as the [BiConsumer] callback, [AbortableLeaf], [TimerTarget],
 * and [ResumptionTask] handed to the driver (SD-25 (3), §6.2.3).
 */
private class StageLeaf<T>(
    private val call: Call,
    private val driver: EngineDriver,
    private val continuation: Continuation<T>,
    private val isTransportStage: Boolean,
    private val restorePhase: Int,
) : AtomicInteger(LEAF_STATE_PENDING),
    BiConsumer<T?, Throwable?>,
    AbortableLeaf,
    TimerTarget,
    ResumptionTask {
    @Volatile
    private var timerTask: LeafTimerTask? = null

    @Volatile
    private var timerFuture: ScheduledFuture<*>? = null

    @Volatile
    private var started: Boolean = false

    private var outcomeValue: T? = null
    private var outcomeError: Throwable? = null
    private var hasError: Boolean = false

    override fun toByte(): Byte = toInt().toByte()

    override fun toShort(): Short = toInt().toShort()

    fun armDeadlineTimer(scheduler: ScheduledExecutorService) {
        if (!call.hasAnyDeadlineInForce()) {
            return
        }
        val isCallDeadline = Suspensions.isEarliestDeadlineCallDeadline(call)
        val delayNanos = call.remainingNanosUnchecked().coerceAtLeast(0L)
        val task = LeafTimerTask(this, isDeadlineExpiry = true, isCallDeadline = isCallDeadline)
        timerTask = task
        val future =
            try {
                scheduler.schedule(task, delayNanos, TimeUnit.NANOSECONDS)
            } catch (re: RejectedExecutionException) {
                task.leaf = null
                timerTask = null
                driver.recordRejection(re)
                call.cancel(byDeadline = false)
                return
            }
        timerFuture = future
        if (get() != LEAF_STATE_PENDING) {
            clearAndCancel(task, future)
        }
    }

    override fun accept(
        value: T?,
        error: Throwable?,
    ) {
        if (compareAndSet(LEAF_STATE_PENDING, LEAF_STATE_DECIDED)) {
            clearAndCancelTimer()
            Suspensions.clearActiveLeafIfSelf(call, this)
            if (error != null) {
                outcomeError = error
                hasError = true
            } else {
                outcomeValue = value
            }
            driver.dispatch(this)
        } else if (value is Response) {
            closeQuietly(value)
        }
    }

    override fun abort(byDeadline: Boolean) {
        if (compareAndSet(LEAF_STATE_PENDING, LEAF_STATE_DECIDED)) {
            clearAndCancelTimer()
            Suspensions.clearActiveLeafIfSelf(call, this)
            outcomeError =
                if (byDeadline) {
                    DeadlineExceededException("Call deadline exceeded")
                } else {
                    InterruptedIOException("Call cancelled")
                }
            hasError = true
            driver.dispatch(this)
        }
    }

    override fun abortAttemptDeadline() {
        onDeadlineTimer(isCallDeadline = false)
    }

    override fun onDeadlineTimer(isCallDeadline: Boolean) {
        if (isCallDeadline || call.isCallDeadlineExceededNow()) {
            call.cancel(byDeadline = true)
            return
        }
        if (compareAndSet(LEAF_STATE_PENDING, LEAF_STATE_DECIDED)) {
            clearAndCancelTimer()
            Suspensions.clearActiveLeafIfSelf(call, this)
            // Fire this attempt's onAbort hooks BEFORE handing resumption to the driver (SD-27).
            call.fireAbortHooks(finalAbort = false)
            outcomeError = NetworkException("Attempt deadline exceeded")
            hasError = true
            driver.dispatch(this)
        }
    }

    override fun onDelayTimer() {
        // Not used by StageLeaf.
    }

    override fun hasStarted(): Boolean = started

    override fun closeCarriedResponse() {
        val value = outcomeValue
        outcomeValue = null
        if (value is Response) {
            closeQuietly(value)
        }
    }

    override fun unwindRejected(cause: Throwable) {
        started = true
        call.phase = restorePhase
        val scope = call.context.enterSegment()
        try {
            val err = InterruptedIOException("Executor rejected resumption").apply { initCause(cause) }
            continuation.resumeWith(Result.failure(err))
        } finally {
            scope.close()
        }
    }

    override fun run() {
        started = true
        call.phase = restorePhase
        val scope = call.context.enterSegment()
        try {
            deliverOutcome()
        } finally {
            scope.close()
        }
    }

    private fun deliverOutcome() {
        if (hasError) {
            val mapped = Suspensions.mapStageThrowable(call, outcomeError!!, isTransportStage)
            continuation.resumeWith(Result.failure(mapped))
            return
        }
        val value = outcomeValue
        outcomeValue = null
        if (call.isAborted()) {
            if (value is Response) {
                closeQuietly(value)
            }
            continuation.resumeWith(Result.failure(call.abortException()))
            return
        }
        if (isTransportStage && value == null) {
            continuation.resumeWith(Result.failure(IOException("Async transport completed with null response")))
            return
        }
        @Suppress("UNCHECKED_CAST")
        continuation.resumeWith(Result.success(value as T))
    }

    private fun clearAndCancelTimer() {
        val task = timerTask
        val future = timerFuture
        timerTask = null
        timerFuture = null
        if (task != null) {
            task.leaf = null
        }
        if (future != null) {
            future.cancel(false)
        }
    }

    private fun clearAndCancel(
        task: LeafTimerTask,
        future: ScheduledFuture<*>,
    ) {
        timerTask = null
        timerFuture = null
        task.leaf = null
        future.cancel(false)
    }
}

/**
 * Single-object leaf for scheduler-backed async [Suspensions.delay] (SD-25 (6)–(8)).
 */
private class DelayLeaf(
    private val call: Call,
    private val driver: EngineDriver,
    private val continuation: Continuation<Unit>,
    private val restorePhase: Int,
) : AtomicInteger(LEAF_STATE_PENDING), AbortableLeaf, TimerTarget, ResumptionTask {
    @Volatile
    private var timerTask: LeafTimerTask? = null

    @Volatile
    private var timerFuture: ScheduledFuture<*>? = null

    @Volatile
    private var started: Boolean = false

    private var outcomeError: Throwable? = null

    override fun toByte(): Byte = toInt().toByte()

    override fun toShort(): Short = toInt().toShort()

    fun schedule(
        scheduler: ScheduledExecutorService,
        duration: Duration,
    ) {
        val rawNanos = Call.toNanosOrMinValue(duration)
        val targetNanos = if (rawNanos == Long.MIN_VALUE) Long.MAX_VALUE else rawNanos
        var delayNanos = targetNanos
        var isDeadlineExpiry = false
        var isCallDeadline = false
        if (call.hasAnyDeadlineInForce()) {
            val remNanos = call.remainingNanosUnchecked().coerceAtLeast(0L)
            if (remNanos <= targetNanos) {
                delayNanos = remNanos
                isDeadlineExpiry = true
                isCallDeadline = Suspensions.isEarliestDeadlineCallDeadline(call)
            }
        }
        val task = LeafTimerTask(this, isDeadlineExpiry = isDeadlineExpiry, isCallDeadline = isCallDeadline)
        timerTask = task
        val future =
            try {
                scheduler.schedule(task, delayNanos, TimeUnit.NANOSECONDS)
            } catch (re: RejectedExecutionException) {
                task.leaf = null
                timerTask = null
                driver.recordRejection(re)
                call.cancel(byDeadline = false)
                return
            }
        timerFuture = future
        if (get() != LEAF_STATE_PENDING) {
            clearAndCancel(task, future)
        }
    }

    override fun onDelayTimer() {
        if (compareAndSet(LEAF_STATE_PENDING, LEAF_STATE_DECIDED)) {
            clearAndCancelTimer()
            Suspensions.clearActiveLeafIfSelf(call, this)
            driver.dispatch(this)
        }
    }

    override fun onDeadlineTimer(isCallDeadline: Boolean) {
        if (isCallDeadline || call.isCallDeadlineExceededNow()) {
            call.cancel(byDeadline = true)
            return
        }
        if (compareAndSet(LEAF_STATE_PENDING, LEAF_STATE_DECIDED)) {
            clearAndCancelTimer()
            Suspensions.clearActiveLeafIfSelf(call, this)
            call.fireAbortHooks(finalAbort = false)
            outcomeError = NetworkException("Attempt deadline exceeded")
            driver.dispatch(this)
        }
    }

    override fun abort(byDeadline: Boolean) {
        if (compareAndSet(LEAF_STATE_PENDING, LEAF_STATE_DECIDED)) {
            clearAndCancelTimer()
            Suspensions.clearActiveLeafIfSelf(call, this)
            outcomeError =
                if (byDeadline) {
                    DeadlineExceededException("Call deadline exceeded")
                } else {
                    InterruptedIOException("Call cancelled")
                }
            driver.dispatch(this)
        }
    }

    override fun abortAttemptDeadline() {
        onDeadlineTimer(isCallDeadline = false)
    }

    override fun hasStarted(): Boolean = started

    override fun closeCarriedResponse() {
        // DelayLeaf carries no Response.
    }

    override fun unwindRejected(cause: Throwable) {
        started = true
        call.phase = restorePhase
        val scope = call.context.enterSegment()
        try {
            val err = InterruptedIOException("Executor rejected resumption").apply { initCause(cause) }
            continuation.resumeWith(Result.failure(err))
        } finally {
            scope.close()
        }
    }

    override fun run() {
        started = true
        call.phase = restorePhase
        val scope = call.context.enterSegment()
        try {
            val err = outcomeError
            when {
                err != null -> continuation.resumeWith(Result.failure(err))
                call.isAborted() -> continuation.resumeWith(Result.failure(call.abortException()))
                else -> continuation.resumeWith(Result.success(Unit))
            }
        } finally {
            scope.close()
        }
    }

    private fun clearAndCancelTimer() {
        val task = timerTask
        val future = timerFuture
        timerTask = null
        timerFuture = null
        if (task != null) {
            task.leaf = null
        }
        if (future != null) {
            future.cancel(false)
        }
    }

    private fun clearAndCancel(
        task: LeafTimerTask,
        future: ScheduledFuture<*>,
    ) {
        timerTask = null
        timerFuture = null
        task.leaf = null
        future.cancel(false)
    }
}
