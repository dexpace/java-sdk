/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.ATTEMPT_DEADLINE_EXCEEDED
import org.dexpace.sdk.core.client.AbortableLeaf
import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.CALL_CANCELLED
import org.dexpace.sdk.core.client.CALL_DEADLINE_EXCEEDED
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.ClaimableFutureTask
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.isCancellationIo
import org.dexpace.sdk.core.client.nanosUntilOnClock
import org.dexpace.sdk.core.client.remainingOnClock
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.client.wireFailure
import org.dexpace.sdk.core.client.withEarliestDeadline
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.closeAfter
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.io.InterruptedIOException
import java.time.Duration
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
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

private const val NULL_STAGE_RESPONSE: String = "Async transport completed with null response"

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

    /** Records an executor's failure or a scheduler's rejection so the async future fails with it (SD-26). */
    fun recordRejection(cause: Throwable) {}

    /**
     * Ends the call with [cause], which putting back a thread's own context threw after a resumed
     * segment. An asynchronous call that segment ended has delivered its outcome, which stands. A
     * blocking one has not returned yet: it keeps a failure of its own, with [cause] attached, unless
     * [cause] is a virtual-machine error, and otherwise closes its response and fails with [cause].
     */
    fun failSegmentExit(cause: Throwable): Unit = throw cause

    companion object Key : CoroutineContext.Key<EngineDriver>
}

/**
 * Contract implemented directly by leaf resumption tasks so [CallFuture.dispatch] can unwind a
 * rejected resumption without allocating any wrapper object (SD-26, §6.2.3).
 */
internal interface ResumptionTask : Runnable {
    /**
     * Claims the task's one resumption, `false` once [run] or an unwind has claimed it, so an
     * executor that throws after taking the task and runs it later resumes the call only once.
     */
    fun tryClaim(): Boolean

    fun closeCarriedResponseSuppressing(primary: Throwable): Throwable

    /** Resumes the call with [cause]; only after [tryClaim] returned `true` to the caller. */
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
        // The scheduler catches what this task throws, so a virtual-machine error from the
        // resumption it dispatches never leaves the scheduler's thread (#602).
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
    /**
     * Suspends until [stage] completes, or returns immediately with zero allocation when [stage]
     * is already done (SD-25 (1)–(7)).
     *
     * In async mode without a scheduler, a non-transport stage with an active deadline is awaited
     * blocking inside a [BlockingRegions] region so cancellation and deadlines both bound it
     * (SD-21, CALL-18). Before parking or blocking on an unstarted [ClaimableFutureTask], claims and runs it
     * inline to avoid starvation on single-threaded executors (SD-26).
     */
    @Throws(IOException::class)
    internal suspend fun <T> awaitStage(
        call: Call,
        stage: CompletionStage<T>,
        isTransportStage: Boolean = true,
        restorePhase: Int = call.phase,
    ): T {
        // JDK 9's minimal stages are CompletableFutures that refuse isDone and getNow; for any other,
        // toCompletableFuture() is the stage itself.
        val awaited = if (stage is CompletableFuture<T>) stage.toCompletableFuture() else stage
        if (awaited is CompletableFuture<T> && awaited.isDone) {
            try {
                return unwrapDoneFuture(call, awaited, isTransportStage)
            } finally {
                call.phase = restorePhase
            }
        }

        val driver = checkNotNull(coroutineContext[EngineDriver]) { "Suspensions requires an active EngineDriver" }
        val shouldBlock =
            !isTransportStage && driver.isAsync && call.plan?.scheduler == null && call.hasActiveDeadline()
        if (!driver.isAsync || shouldBlock) {
            if (awaited is ClaimableFutureTask<*>) {
                awaited.claimAndRunInline()
                if (awaited.isDone) {
                    try {
                        return unwrapDoneFuture(call, awaited as CompletableFuture<T>, isTransportStage)
                    } finally {
                        call.phase = restorePhase
                    }
                }
            }
        }

        if (shouldBlock) {
            return awaitStageBlocking(call, awaited, restorePhase)
        }
        return awaitStageSuspended(call, awaited, driver, isTransportStage, restorePhase)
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
            if (call.isAsync) {
                call.checkFlagsAndDeadlinesAsync()
            } else {
                call.checkFlagsAndDeadlines()
            }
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
            var registeringStage = false
            try {
                // (2) Arm deadline timer in async mode when scheduler + deadline exist (SD-25 (7)).
                if (driver.isAsync) {
                    val scheduler = call.plan?.scheduler
                    if (scheduler != null) {
                        leaf.armDeadlineTimer(scheduler)
                    }
                }
                // (3) Register completion callback BEFORE re-reading flags so late Responses close.
                registeringStage = true
                stage.whenComplete(leaf)
            } catch (vm: VirtualMachineError) {
                val claimed = leaf.cancelBeforeSuspend()
                if (!registeringStage) {
                    attachLateResponseCloserQuietly(stage, leaf)
                }
                if (claimed) {
                    call.phase = restorePhase
                } else {
                    driver.recordRejection(vm)
                    call.cancel(byDeadline = false)
                }
                throw vm
            } catch (t: Throwable) {
                val claimed = leaf.cancelBeforeSuspend()
                if (!registeringStage) {
                    attachLateResponseCloserQuietly(stage, leaf)
                }
                if (claimed) {
                    call.phase = restorePhase
                    throw t
                }
                return@suspendCoroutineUninterceptedOrReturn COROUTINE_SUSPENDED
            }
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
        try {
            leaf.schedule(scheduler, duration)
        } catch (vm: VirtualMachineError) {
            if (leaf.cancelBeforeSuspend()) {
                call.phase = prevPhase
            } else {
                driver.recordRejection(vm)
                call.cancel(byDeadline = false)
            }
            throw vm
        } catch (t: Throwable) {
            if (leaf.cancelBeforeSuspend()) {
                call.phase = prevPhase
                throw t
            }
            return@suspendCoroutineUninterceptedOrReturn COROUTINE_SUSPENDED
        }
        // (3) Re-read flags ONLY (SD-25 (6)).
        recheckFlagsAfterRegister(call, leaf)
        COROUTINE_SUSPENDED
    }

    private fun <T> attachLateResponseCloserQuietly(
        stage: CompletionStage<T>,
        leaf: StageLeaf<T>,
    ) {
        try {
            stage.whenComplete(leaf)
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (_: Throwable) {
            // Best-effort cleanup so a late Response still closes; the primary failure is propagating.
        }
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
        if (call.isSelfOrAncestorAborted()) {
            throw closeCompletedResponseSuppressing(cf, call.selfOrAncestorAbortException())
        }
        val value = readDoneFutureValue(call, cf, isTransportStage)
        return finalizeStageValue(call, value, isTransportStage)
    }

    @Throws(IOException::class)
    internal fun <T> finalizeStageValue(
        call: Call,
        value: T?,
        isTransportStage: Boolean,
    ): T {
        if (call.isSelfOrAncestorAborted() || (!call.isAsync && Thread.currentThread().isInterrupted)) {
            if (!call.isSelfOrAncestorAborted()) {
                call.cancel(byDeadline = false)
            }
            throw closeSuppressing(value as? Response, call.selfOrAncestorAbortException())
        }
        if (isTransportStage) {
            adoptTransportResponse(value as Response? ?: throw IOException(NULL_STAGE_RESPONSE))
        }
        @Suppress("UNCHECKED_CAST")
        return value as T
    }

    internal fun finalizeStageFailure(
        call: Call,
        error: Throwable,
    ): Throwable {
        if (error is VirtualMachineError) {
            return error
        }
        if (!call.isAsync && Thread.currentThread().isInterrupted) {
            if (!call.isSelfOrAncestorAborted()) {
                if (error is DeadlineExceededException || call.isCallDeadlineExceededNow()) {
                    call.cancel(byDeadline = true)
                } else {
                    call.cancel(byDeadline = false)
                }
            }
            return when {
                call.isCancelled && isCancellationIo(error) -> error
                !call.isCancelled && error is DeadlineExceededException -> error
                else -> call.selfOrAncestorAbortException(error)
            }
        }
        return error
    }

    private fun <T> readDoneFutureValue(
        call: Call,
        cf: CompletableFuture<T>,
        isTransportStage: Boolean,
    ): T? =
        try {
            cf.getNow(null)
        } catch (e: CancellationException) {
            throw finalizeStageFailure(call, mapStageThrowable(call, e, isTransportStage))
        } catch (e: CompletionException) {
            throw finalizeStageFailure(call, mapStageThrowable(call, e, isTransportStage))
        }

    private fun <T> closeCompletedResponseSuppressing(
        cf: CompletableFuture<T>,
        primary: Throwable,
    ): Throwable {
        val value =
            try {
                cf.getNow(null)
            } catch (_: CancellationException) {
                // Stage was cancelled, so it holds no Response to close.
                null
            } catch (_: CompletionException) {
                // Stage completed exceptionally, so it holds no Response to close.
                null
            }
        return closeSuppressing(value as? Response, primary)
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
    ): T =
        call.withEarliestDeadline { ownerClock, ownerDeadlineNanos, isCallDeadline ->
            val remNanos = nanosUntilOnClock(ownerClock, ownerDeadlineNanos)
            if (remNanos <= 0L) {
                throw handleBlockingDeadlineExpiry(call, null, isCallDeadline)
            }
            // As a call's await does, this wait keeps the deadline in force when it began: one stopped,
            // re-armed or coming into force while it waits is not followed, a known limitation against
            // CALL-8 and CALL-5 (#604).
            try {
                call.getBeforeDeadline(future, ownerClock, ownerDeadlineNanos, remNanos)
            } catch (e: Throwable) {
                throw translateBlockingAwaitError(call, e, isCallDeadline)
            }
        }

    private fun translateBlockingAwaitError(
        call: Call,
        e: Throwable,
        boundWasCallDeadline: Boolean,
    ): Throwable =
        when (e) {
            is TimeoutException -> handleBlockingDeadlineExpiry(call, e, boundWasCallDeadline)
            is InterruptedException -> {
                Thread.currentThread().interrupt()
                if (call.isSelfOrAncestorAborted()) {
                    call.selfOrAncestorAbortException(e)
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
        boundWasCallDeadline: Boolean,
    ): IOException =
        if (boundWasCallDeadline || call.isCallDeadlineExceededNow()) {
            call.cancel(byDeadline = true)
            DeadlineExceededException(CALL_DEADLINE_EXCEEDED, cause)
        } else {
            call.fireAbortHooks(finalAbort = false)
            NetworkException(ATTEMPT_DEADLINE_EXCEEDED, cause)
        }

    internal fun mapStageThrowable(
        call: Call,
        error: Throwable,
        isTransportStage: Boolean,
    ): Throwable {
        val unwrapped = Futures.unwrap(error)
        if (unwrapped is CancellationException) {
            return if (call.isSelfOrAncestorAborted()) {
                call.selfOrAncestorAbortException(unwrapped)
            } else {
                IOException("Async stage was cancelled", unwrapped)
            }
        }
        val wire = unwrapped.wireFailure()
        return when {
            wire != null -> mapStageIo(call, wire, isTransportStage)
            unwrapped is RuntimeException || unwrapped is Error -> unwrapped
            else -> IOException(unwrapped.message ?: "Async stage failed", unwrapped)
        }
    }

    private fun mapStageIo(
        call: Call,
        io: IOException,
        isTransportStage: Boolean,
    ): IOException =
        when {
            call.isCancelled -> mapCancelledIo(call, io)
            call.isCallDeadlineFlagSet() ->
                if (io is DeadlineExceededException) io else call.abortException(io)
            isTransportStage -> classifyStageIo(call, io)
            else -> io
        }

    /**
     * Classifies what a transport's stage failed with (TRANSPORT-32). Only a call whose driver holds no
     * thread awaits one, and the thread it learns of the failure on is whichever completed the stage or
     * runs the executor's task, so that thread's interrupt flag says nothing about the call.
     */
    internal fun classifyStageIo(
        call: Call,
        io: IOException,
    ): IOException {
        val classified = TransportFailures.classifyAsyncFromEngine(io, call) as IOException
        if (classified is NetworkException && !classified.mayHaveReachedServer) {
            call.decrementOpenAttempts()
        }
        return classified
    }

    internal fun clearActiveLeafIfSelf(
        call: Call,
        leaf: Any,
    ) {
        activeLeafUpdater.compareAndSet(call, leaf, null)
    }

    private val activeLeafUpdater: AtomicReferenceFieldUpdater<Call, Any?> =
        AtomicReferenceFieldUpdater.newUpdater(Call::class.java, Any::class.java, "activeLeaf")
}

private const val LEAF_STATE_PENDING = 0
private const val LEAF_STATE_DECIDED = 1
private const val LEAF_STATE_RESUMED = 2

/**
 * One-shot suspension leaf shared by [StageLeaf] and [DelayLeaf]: extends [AtomicInteger] for the
 * CAS state and serves as the [AbortableLeaf], [TimerTarget], and [ResumptionTask] handed to the
 * driver, so each suspension still allocates one object (SD-25 (3), §6.2.3).
 */
private abstract class TimedLeaf<T>(
    protected val call: Call,
    protected val driver: EngineDriver,
    protected val continuation: Continuation<T>,
    private val restorePhase: Int,
) : AtomicInteger(LEAF_STATE_PENDING),
    AbortableLeaf,
    TimerTarget,
    ResumptionTask {
    @Volatile
    private var timerTask: LeafTimerTask? = null

    @Volatile
    private var timerFuture: ScheduledFuture<*>? = null

    protected var outcomeError: Throwable? = null

    override fun toByte(): Byte = toInt().toByte()

    override fun toShort(): Short = toInt().toShort()

    /** Resumes [continuation] with the decided outcome; runs inside the call's context segment. */
    protected abstract fun deliverOutcome()

    /**
     * Disarms this leaf before suspension returns when setup (timer arming or stage registration)
     * throws, preventing any concurrent cancel or timer from also resuming [continuation].
     */
    fun cancelBeforeSuspend(): Boolean = tryDecide()

    protected fun scheduleTimer(
        scheduler: ScheduledExecutorService,
        delayNanos: Long,
        isDeadlineExpiry: Boolean,
        isCallDeadline: Boolean,
    ) {
        val task = LeafTimerTask(this, isDeadlineExpiry = isDeadlineExpiry, isCallDeadline = isCallDeadline)
        timerTask = task
        val future =
            try {
                scheduler.schedule(task, delayNanos, TimeUnit.NANOSECONDS)
            } catch (vm: VirtualMachineError) {
                task.leaf = null
                timerTask = null
                throw vm
            } catch (t: Throwable) {
                task.leaf = null
                timerTask = null
                driver.recordRejection(t)
                call.cancel(byDeadline = false)
                return
            }
        timerFuture = future
        if (get() != LEAF_STATE_PENDING) {
            clearAndCancel(task, future)
        }
    }

    /**
     * Claims the leaf's one-shot decision by compare-and-set; the winner disarms the timer and
     * clears the call's active leaf before returning `true`.
     */
    protected fun tryDecide(): Boolean {
        if (!compareAndSet(LEAF_STATE_PENDING, LEAF_STATE_DECIDED)) {
            return false
        }
        clearAndCancelTimer()
        Suspensions.clearActiveLeafIfSelf(call, this)
        return true
    }

    override fun abort(byDeadline: Boolean) {
        if (tryDecide()) {
            outcomeError =
                if (byDeadline) {
                    DeadlineExceededException(CALL_DEADLINE_EXCEEDED)
                } else {
                    InterruptedIOException(CALL_CANCELLED)
                }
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
        if (tryDecide()) {
            // Fire this attempt's onAbort hooks BEFORE handing resumption to the driver (SD-27).
            call.fireAbortHooks(finalAbort = false)
            outcomeError = NetworkException(ATTEMPT_DEADLINE_EXCEEDED)
            driver.dispatch(this)
        }
    }

    override fun tryClaim(): Boolean = compareAndSet(LEAF_STATE_DECIDED, LEAF_STATE_RESUMED)

    override fun unwindRejected(cause: Throwable) {
        resumeInSegment {
            val err = InterruptedIOException("Executor did not run the resumption").apply { initCause(cause) }
            continuation.resumeWith(Result.failure(err))
        }
    }

    override fun run() {
        if (tryClaim()) {
            resumeInSegment { deliverOutcome() }
        }
    }

    /**
     * Runs [block], which resumes [continuation], in the call's context. A context that cannot be
     * restored resumes the call with that failure instead, so it unwinds and its future completes
     * (PIPE-57); one that cannot be put back afterwards ends the call through the driver when
     * [block] returned normally, or folds into what [block] threw so a `VirtualMachineError` is
     * never swallowed.
     */
    private inline fun resumeInSegment(block: () -> Unit) {
        call.phase = restorePhase
        val scope =
            try {
                call.context.restore()
            } catch (t: Throwable) {
                val reported = closeCarriedResponseSuppressing(t)
                continuation.resumeWith(Result.failure(reported))
                return
            }
        var thrown: Throwable? = null
        try {
            block()
        } catch (t: Throwable) {
            thrown = t
        }
        val failure = scope.closeAfter(thrown)
        if (failure != null) {
            if (thrown == null) {
                driver.failSegmentExit(failure)
            } else {
                throw failure
            }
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

/**
 * Leaf for [Suspensions.awaitStage], which is also the stage's [BiConsumer] completion callback
 * (SD-25 (3)).
 */
private class StageLeaf<T>(
    call: Call,
    driver: EngineDriver,
    continuation: Continuation<T>,
    private val isTransportStage: Boolean,
    restorePhase: Int,
) : TimedLeaf<T>(call, driver, continuation, restorePhase),
    BiConsumer<T?, Throwable?> {
    private var outcomeValue: T? = null

    fun armDeadlineTimer(scheduler: ScheduledExecutorService) {
        // The timer is armed for the deadline in force when the wait begins: one stopped, re-armed or
        // coming into force before it fires is not followed, a known limitation against CALL-8 and
        // CALL-5 (#604), as for the blocking wait.
        call.withEarliestDeadline { ownerClock, ownerDeadlineNanos, isCallDeadline ->
            if (ownerDeadlineNanos == Call.NO_DEADLINE) {
                return
            }
            val delayNanos = remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime()).coerceAtLeast(0L)
            scheduleTimer(scheduler, delayNanos, isDeadlineExpiry = true, isCallDeadline = isCallDeadline)
        }
    }

    override fun accept(
        value: T?,
        error: Throwable?,
    ) {
        if (tryDecide()) {
            if (error != null) {
                outcomeError = error
            } else {
                outcomeValue = value
            }
            driver.dispatch(this)
        } else if (value is Response) {
            closeQuietly(value)
        }
    }

    override fun onDelayTimer() {
        // Not used by StageLeaf.
    }

    override fun closeCarriedResponseSuppressing(primary: Throwable): Throwable {
        val value = outcomeValue
        outcomeValue = null
        return closeSuppressing(value as? Response, primary)
    }

    override fun deliverOutcome() {
        val err = outcomeError
        if (err != null) {
            val mapped =
                Suspensions.finalizeStageFailure(call, Suspensions.mapStageThrowable(call, err, isTransportStage))
            continuation.resumeWith(Result.failure(mapped))
            return
        }
        val value = outcomeValue
        outcomeValue = null
        val finalized =
            try {
                Suspensions.finalizeStageValue(call, value, isTransportStage)
            } catch (t: Throwable) {
                continuation.resumeWith(Result.failure(t))
                return
            }
        continuation.resumeWith(Result.success(finalized))
    }
}

/**
 * Leaf for scheduler-backed async [Suspensions.delay] (SD-25 (6)–(8)).
 */
private class DelayLeaf(
    call: Call,
    driver: EngineDriver,
    continuation: Continuation<Unit>,
    restorePhase: Int,
) : TimedLeaf<Unit>(call, driver, continuation, restorePhase) {
    fun schedule(
        scheduler: ScheduledExecutorService,
        duration: Duration,
    ) {
        val rawNanos = Call.toNanosOrMinValue(duration)
        val targetNanos = if (rawNanos == Long.MIN_VALUE) Long.MAX_VALUE else rawNanos
        var delayNanos = targetNanos
        var isDeadlineExpiry = false
        var isCallDeadline = false
        // As the stage's timer is, this one is armed for the deadline in force when the delay begins:
        // one stopped, re-armed or coming into force before it fires is not followed, a known
        // limitation against CALL-8 and CALL-5 (#604).
        call.withEarliestDeadline { ownerClock, ownerDeadlineNanos, winnerIsCall ->
            if (ownerDeadlineNanos != Call.NO_DEADLINE) {
                val remNanos = remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime()).coerceAtLeast(0L)
                // Parity with Call.sleep (CALL-8): only a duration strictly longer than remaining time
                // (or an already-expired deadline) fails with the deadline error; duration == remaining
                // completes normally.
                if (remNanos == 0L || rawNanos == Long.MIN_VALUE || remNanos < targetNanos) {
                    delayNanos = remNanos
                    isDeadlineExpiry = true
                    isCallDeadline = winnerIsCall
                }
            }
        }
        scheduleTimer(scheduler, delayNanos, isDeadlineExpiry = isDeadlineExpiry, isCallDeadline = isCallDeadline)
    }

    override fun onDelayTimer() {
        if (tryDecide()) {
            driver.dispatch(this)
        }
    }

    override fun closeCarriedResponseSuppressing(primary: Throwable): Throwable = primary

    override fun deliverOutcome() {
        val err = outcomeError
        when {
            err != null -> continuation.resumeWith(Result.failure(err))
            call.isSelfOrAncestorAborted() ->
                continuation.resumeWith(Result.failure(call.selfOrAncestorAbortException()))
            else -> continuation.resumeWith(Result.success(Unit))
        }
    }
}
