/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.AbortableLeaf
import org.dexpace.sdk.core.client.CALL_DEADLINE_EXCEEDED
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.applyReachedServer
import org.dexpace.sdk.core.client.nanosUntilOnClock
import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.client.withoutForkFrame
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.closeAfter
import org.dexpace.sdk.core.instrumentation.foldFailure
import org.dexpace.sdk.core.internal.ExternalCompletionFuture
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.internal.closeUndeliveredResult
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/**
 * Asynchronous engine entry point (SD-26, §6.2.3).
 *
 * Allocates only the [CallFuture] itself, which simultaneously serves as the returned
 * [CompletableFuture], the coroutine's terminal continuation, its [EngineDriver], and the first
 * executor [Runnable] task. A call with a `timeout` and a scheduler adds a [QueuedCall], which is then
 * that first task, and its timer.
 */
internal object AsyncDriver {
    /**
     * Captures the calling thread's context through [plan]'s propagators and hands it to [send]. A
     * propagator that throws fails the returned future, as any other user code of the call does,
     * instead of the caller (ASYNC-2).
     */
    @JvmSynthetic
    internal inline fun capturing(
        plan: CallPlan,
        forCaller: Boolean = true,
        send: (CapturedContext) -> CompletableFuture<Response>,
    ): CompletableFuture<Response> {
        val captured =
            try {
                CapturedContext.capture(plan.propagators, bindCallSpan = plan.hasCallSpan)
            } catch (vm: VirtualMachineError) {
                throw vm
            } catch (t: Throwable) {
                val wrapped = wrapForeignCancellation(t)
                val reported =
                    if (forCaller && wrapped is IOException) {
                        wrapped.toSdkException(null, defaultReached = false)
                    } else {
                        wrapped
                    }
                return Futures.failed(reported)
            }
        return send(captured)
    }

    @JvmSynthetic
    internal fun start(
        call: Call,
        executor: Executor,
        forCaller: Boolean = true,
    ): CallFuture {
        call.markAsync()
        call.phase = Call.PHASE_QUEUED
        val future = CallFuture(call, executor, forCaller)
        try {
            startCallSpan(call)
            executor.execute(QueuedCall.timing(call, future) ?: future)
        } catch (vm: VirtualMachineError) {
            future.completeFailureFromStart(vm)
            closeUndeliveredResult(future, vm)
            throw vm
        } catch (t: Throwable) {
            future.completeFailureFromStart(t)
        }
        return future
    }
}

/**
 * First executor task of a call whose `timeout` has begun and whose pipeline has a scheduler: a timer
 * ends the call at its deadline while the executor has no thread for it (CALL-4, CALL-18).
 *
 * Whichever comes first, the executor or the timer, claims the call. The timer fails the future on the
 * scheduler's thread, unless the executor runs this task at that moment and fails it first, and leaves
 * the call's events to the executor, which raises them if it ever runs this task (EVT-5). A cancelled
 * call releases its timer through [abort].
 */
private class QueuedCall(
    private val call: Call,
    private val future: CallFuture,
) : AtomicBoolean(false),
    AbortableLeaf,
    TimerTarget,
    Runnable {
    @Volatile
    private var timerTask: LeafTimerTask? = null

    @Volatile
    private var timer: ScheduledFuture<*>? = null

    override fun run() {
        Suspensions.clearActiveLeafIfSelf(call, this)
        releaseTimer()
        if (compareAndSet(false, true)) {
            future.run()
        } else {
            future.runExpired()
        }
    }

    override fun onDeadlineTimer(isCallDeadline: Boolean) {
        if (compareAndSet(false, true) && call.cancel(byDeadline = true)) {
            future.completeExpired()
        }
    }

    override fun onDelayTimer() {
        // A queued call waits for its executor, not for a delay.
    }

    override fun abort(byDeadline: Boolean) = releaseTimer()

    override fun abortAttemptDeadline() {
        // No attempt has started.
    }

    private fun arm(scheduler: ScheduledExecutorService): Boolean {
        val task = LeafTimerTask(this, isDeadlineExpiry = true, isCallDeadline = true)
        timerTask = task
        call.activeLeaf = this
        val delayNanos = nanosUntilOnClock(call.clock, call.callDeadlineNanos).coerceAtLeast(0L)
        try {
            timer = scheduler.schedule(task, delayNanos, TimeUnit.NANOSECONDS)
        } catch (_: RejectedExecutionException) {
            // The call may still get a thread in time and need no timer again: let it run, its
            // deadline checked when it does.
            task.leaf = null
            timerTask = null
            Suspensions.clearActiveLeafIfSelf(call, this)
            return false
        } catch (t: Throwable) {
            task.leaf = null
            timerTask = null
            Suspensions.clearActiveLeafIfSelf(call, this)
            throw t
        }
        if (call.isAborted()) {
            releaseTimer()
        }
        return true
    }

    private fun releaseTimer() {
        timerTask?.leaf = null
        timer?.cancel(false)
    }

    companion object {
        /** Returns the task that times [call] in the queue, or `null` when nothing can or need time it. */
        fun timing(
            call: Call,
            future: CallFuture,
        ): QueuedCall? {
            val scheduler = call.plan?.scheduler
            if (scheduler == null || !call.hasCallDeadline) {
                return null
            }
            return QueuedCall(call, future).takeIf { it.arm(scheduler) }
        }
    }
}

/**
 * Combined [CompletableFuture], [EngineDriver], coroutine completion, and first executor [Runnable]
 * for a single asynchronous [Call] (SD-26, SD-27, §6.2.3 rule 2).
 *
 * - Every external completion (`cancel`, `complete`, `completeExceptionally`, `obtrudeValue`,
 *   `obtrudeException`, `orTimeout`) aborts the in-flight call unless the engine has already
 *   committed via `Call.tryMarkDone()`.
 * - If the engine produces a [Response] whose delivery loses to an external completion, the
 *   response is closed immediately (ASYNC-5).
 * - If [executor] rejects a resumption task, the carried response is closed, the call is cancelled,
 *   and the coroutine unwinds on the rejecting thread so held responses close and `FailureHook`s
 *   run; the future fails with the [RejectedExecutionException] (SD-26). An executor that throws
 *   anything else is taken the same way, and one that ran the task before throwing has the call
 *   cancelled and the future failed with what it threw, unless the call already ended, so a call it
 *   already resumed sends nothing more. A virtual-machine error is rethrown: from `sendAsync` for
 *   the first task, after closing a response its future already holds, which nobody receives
 *   (SEAM-30); to the thread dispatching a resumption, or via the thread's uncaught-exception
 *   handler inside a stage's completion callback or a scheduler's timer task where
 *   `CompletableFuture` or the scheduler would otherwise swallow a rethrow (PIPE-57). A scheduler
 *   that rejects Retry's backoff fails the call the same way, so the retryable response it was
 *   waiting to re-send is closed, not returned (#317 records this for the deleted RetryRecovery).
 */
internal class CallFuture(
    private val call: Call,
    private val executor: Executor,
    private val forCaller: Boolean = true,
) : ExternalCompletionFuture<Response>(), EngineDriver, Runnable {
    @Volatile
    @field:JvmSynthetic
    @JvmField
    internal var rejectionError: Throwable? = null

    override val context: CoroutineContext
        get() = this

    override val isAsync: Boolean
        get() = true

    override fun recordRejection(cause: Throwable) {
        val normalized = wrapForeignCancellation(cause)
        while (true) {
            val cur = rejectionError
            when {
                cur == null -> {
                    if (rejectionErrorUpdater.compareAndSet(this, null, normalized)) {
                        return
                    }
                }
                cur !is VirtualMachineError && normalized is VirtualMachineError -> {
                    if (normalized.suppressed.none { it === cur }) {
                        normalized.addSuppressed(cur)
                    }
                    if (rejectionErrorUpdater.compareAndSet(this, cur, normalized)) {
                        return
                    }
                }
                else -> return
            }
        }
    }

    override fun run() {
        if (call.isAborted() || call.isDone()) {
            endSpanOfUnstartedCall()
            return
        }
        if (call.isCallDeadlineExceededNow()) {
            call.cancel(byDeadline = true)
        } else {
            call.phase = Call.PHASE_HANDLER
        }
        runFirstSegment()
    }

    /**
     * Raises the events of a call its queue's timer claimed. The timer may not have aborted the call yet,
     * so it is aborted here too and no handler of an expired call runs; whichever abort comes second does
     * nothing, and the future fails on whichever of the two threads gets to it first.
     */
    @JvmSynthetic
    internal fun runExpired() {
        call.cancel(byDeadline = true)
        if (call.isCancelled) {
            endSpanOfUnstartedCall()
        } else {
            runFirstSegment()
        }
    }

    /**
     * Ends the span of a call that never reached [runCall], which ends the span of every other call
     * (OBS-44): with [failure], or with the call's own abort. A call already done did reach [runCall]; its
     * executor threw after running the first task.
     */
    private fun endSpanOfUnstartedCall(failure: Throwable? = null) {
        if (call.callSpan != null && !call.isDone()) {
            finishCallSpan(call, delivered = null, failure = failure ?: call.abortException())
        }
    }

    /** Fails the future of a call whose deadline passed before [executor] ran it. */
    @JvmSynthetic
    internal fun completeExpired() {
        fail(DeadlineExceededException(CALL_DEADLINE_EXCEEDED))
    }

    private fun runFirstSegment() {
        call.withoutForkFrame {
            val scope =
                try {
                    EventLoopCheck.checkCurrentThread()
                    call.context.restore()
                } catch (t: Throwable) {
                    failUnstarted(t)
                    return
                }
            var outcome: Any? = null
            var failure: Throwable? = null
            try {
                outcome = (Call::runCall).startCoroutineUninterceptedOrReturn(call, this)
            } catch (t: Throwable) {
                failure = t
            }
            failure = scope.closeAfter(failure)
            when {
                outcome === COROUTINE_SUSPENDED -> failure?.let { failSegmentExit(it) }
                failure == null -> deliverResponse(outcome as Response)
                else -> {
                    val reported = closeSuppressing(outcome as Response?, failure)
                    deliverFailure(reported)
                }
            }
        }
    }

    /** Ends the span of a call whose first segment cannot run, and fails its future whatever the tracer does. */
    private fun failUnstarted(error: Throwable) {
        val failure = normalizeCallFailure(call, error)
        try {
            endSpanOfUnstartedCall(failure)
        } finally {
            deliverFailure(failure)
        }
    }

    /**
     * Cancels the call and fails its future with [cause]. A call that already ended has reported its
     * outcome, so [cause] is thrown to the executor, as a virtual-machine error is in any case.
     */
    override fun failSegmentExit(cause: Throwable) {
        recordRejection(cause)
        val isEnded = !call.cancel(byDeadline = false)
        if (isEnded || cause is VirtualMachineError) {
            throw cause
        }
    }

    override fun dispatch(task: Runnable) {
        val toRun =
            if (task is ResumptionTask) {
                task
            } else {
                Runnable {
                    val scope = call.context.restore()
                    try {
                        task.run()
                    } finally {
                        scope.close()
                    }
                }
            }
        try {
            executor.execute(toRun)
        } catch (vm: VirtualMachineError) {
            unwindOnExecutorFailure(task, vm)
            throw vm
        } catch (t: Throwable) {
            unwindOnExecutorFailure(task, t)
        }
    }

    override fun resumeWith(result: Result<Response>) {
        val error = result.exceptionOrNull()
        if (error != null) {
            deliverFailure(error)
        } else {
            deliverResponse(result.getOrThrow())
        }
    }

    override fun onExternalCompletion() {
        call.cancel(byDeadline = false)
    }

    /**
     * Fails the call with what its executor threw while taking the first task. The executor may
     * have run that task before throwing, so the failure is recorded and the call cancelled first:
     * one it already started stops there and sends nothing more, and its unwinding reports this
     * failure, as a call whose resumption the executor failed does.
     */
    @JvmSynthetic
    internal fun completeFailureFromStart(error: Throwable) {
        recordRejection(error)
        call.cancel(byDeadline = false)
        val reported = rejectionError ?: wrapForeignCancellation(error)
        fail(reported)
        endSpanOfUnstartedCall(reported)
    }

    private fun fail(error: Throwable): Boolean {
        applyReachedServer(call, error)
        val toDeliver =
            if (forCaller && error is IOException) {
                error.toSdkException(call)
            } else {
                error
            }
        return completeExceptionallyInternal(toDeliver)
    }

    private fun deliverResponse(response: Response) {
        if (!completeInternal(response)) {
            closeQuietly(response)
        }
    }

    private fun deliverFailure(error: Throwable) {
        val mapped = normalizeCallFailure(call, error)
        call.tryMarkDone()
        if (mapped is VirtualMachineError) {
            recordRejection(mapped)
            val reported = attachDistinctFailure(rejectionError ?: mapped, mapped)
            if (unwindingFuture.get() !== this) {
                fail(reported)
            }
            throw reported
        }
        if (unwindingFuture.get() !== this) {
            fail(rejectionError ?: mapped)
        }
    }

    /**
     * Ends the call with [cause], which [executor] threw while taking [task]: unwinds through a
     * resumption task it never ran, or cancels the call and fails the future with [cause] when it
     * ran the task or the task is no resumption, unless the call already ended, whose future keeps
     * its outcome.
     */
    private fun unwindOnExecutorFailure(
        task: Runnable,
        cause: Throwable,
    ) {
        if (task is ResumptionTask && task.tryClaim()) {
            unwindClaimed(task, cause)
        } else {
            recordRejection(cause)
            call.cancel(byDeadline = false)
            deliverFailure(cause)
        }
    }

    /** Unwinds the call through [task], whose resumption the caller has claimed. */
    private fun unwindClaimed(
        task: ResumptionTask,
        cause: Throwable,
    ) {
        val reported = task.closeCarriedResponseSuppressing(cause)
        recordRejection(reported)
        call.cancel(byDeadline = false)
        var unwindFailure: Throwable? = null
        val prevUnwinding = unwindingFuture.get()
        unwindingFuture.set(this)
        try {
            task.unwindRejected(reported)
        } catch (unwindErr: Throwable) {
            unwindFailure = unwindErr
            recordRejection(unwindErr)
        } finally {
            if (prevUnwinding == null) {
                unwindingFuture.remove()
            } else {
                unwindingFuture.set(prevUnwinding)
            }
        }
        val winning = rejectionError ?: reported
        if (reported is VirtualMachineError) {
            attachDistinctFailure(winning, reported)
        }
        val toThrow =
            when {
                unwindFailure != null && winning is VirtualMachineError -> attachDistinctFailure(winning, unwindFailure)
                unwindFailure != null -> unwindFailure
                winning is VirtualMachineError -> winning
                else -> null
            }
        fail(winning)
        if (toThrow != null) {
            throw toThrow
        }
    }

    private fun attachDistinctFailure(
        primary: Throwable,
        secondary: Throwable,
    ): Throwable =
        if (primary !== secondary && primary.suppressed.none { it === secondary }) {
            foldFailure(primary, secondary)
        } else {
            primary
        }

    companion object {
        private val rejectionErrorUpdater: AtomicReferenceFieldUpdater<CallFuture, Throwable?> =
            AtomicReferenceFieldUpdater.newUpdater(CallFuture::class.java, Throwable::class.java, "rejectionError")

        private val unwindingFuture: ThreadLocal<CallFuture?> = ThreadLocal()
    }
}
