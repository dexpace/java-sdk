/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.AbortableLeaf
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ContextScope
import org.dexpace.sdk.core.instrumentation.closeAfter
import org.dexpace.sdk.core.instrumentation.foldFailure
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater
import java.util.concurrent.locks.LockSupport
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.startCoroutineUninterceptedOrReturn

/**
 * Synchronous [EngineDriver] owned by the calling thread (SD-26, §6.2.3).
 *
 * Runs the coroutine inline until it either returns directly (zero mailbox overhead) or suspends
 * on a non-blocking stage, in which case the owning thread parks on a single-slot [LockSupport]
 * mailbox (timed when a deadline is in force) and runs each handed-off resumption itself.
 *
 * Never clears the owning thread's interrupt flag: on interrupt for a synchronous call (or an
 * asynchronous nested proceed whose thread was interrupted after entering the driver, such as a
 * direct-executor call cancelled before `sendAsync` returns), cancels [call] only if neither [call]
 * nor any ancestor bound call is already aborted, still checks active deadlines when an ambient
 * interrupt was already present at entry, and yields in a loop awaiting the cancellation resumption
 * so a virtual-thread carrier is never starved (SD-26).
 */
internal class SyncDriver(
    private val call: Call,
) : EngineDriver {
    private val ownerThread: Thread = Thread.currentThread()

    @Volatile
    @field:JvmSynthetic
    @JvmField
    internal var pendingTask: Runnable? = null

    @Volatile
    private var terminalResult: Any? = null

    private var segmentExitFailure: Throwable? = null

    override val context: CoroutineContext
        get() = this

    override val isAsync: Boolean
        get() = false

    override fun dispatch(task: Runnable) {
        while (!pendingUpdater.compareAndSet(this, null, task)) {
            Thread.yield()
        }
        LockSupport.unpark(ownerThread)
    }

    override fun resumeWith(result: Result<Response>) {
        terminalResult = result.fold(onSuccess = { it }, onFailure = { it })
        LockSupport.unpark(ownerThread)
    }

    /** Starts [Call.runCall] synchronously on this thread, parking only if it suspends. */
    @Throws(IOException::class)
    internal fun runCall(): Response {
        val scope = enterFirstSegment()
        var outcome: Any? = null
        var failure: Throwable? = null
        try {
            outcome = (Call::runCall).startCoroutineUninterceptedOrReturn(call, this)
        } catch (t: Throwable) {
            failure = t
        }
        val ownFailure = failure
        failure = scope.closeAfter(ownFailure)
        if (failure != null) {
            if (outcome !== COROUTINE_SUSPENDED) {
                val primary =
                    if (failure === ownFailure) {
                        normalizeCallerFailure(failure)
                    } else {
                        wrapForeignCancellation(failure)
                    }
                throw closeSuppressing(outcome as Response?, primary)
            }
            failSegmentExit(failure)
        }
        try {
            return finishOrPark(outcome, ignoreAmbientInterrupt = false)
        } catch (e: CancellationException) {
            throw normalizeCallerFailure(e)
        }
    }

    /** Starts the call's span and makes it current for the first segment. */
    private fun enterFirstSegment(): ContextScope =
        try {
            startCallSpan(call)
            call.context.restore()
        } catch (e: CancellationException) {
            throw normalizeCallerFailure(e)
        }

    /**
     * Returns what the call ended with as `send` throws it: a cancellation is the call's own once the call
     * was cancelled, and foreign otherwise, as an asynchronous call reports it. What closing the segment's
     * scope threw is foreign either way.
     */
    private fun normalizeCallerFailure(error: Throwable): Throwable =
        if (call.isCancelled) error else wrapForeignCancellation(error)

    /**
     * Cancels the call, and [finishOrPark] fails what this driver runs with [cause] once that has
     * unwound. This driver may run only an interceptor's proceed: the interceptor then sees [cause], and
     * the call ends as cancelled. A segment that ended what this driver runs leaves nothing to unwind, so
     * the call is left alone and the interceptor may recover. A failure the segment ended with, or an
     * earlier exit's, comes first, as [foldFailure] orders the two.
     */
    override fun failSegmentExit(cause: Throwable) {
        val ownFailure = terminalResult as? Throwable
        val reported = foldFailure(segmentExitFailure ?: ownFailure, cause)
        if (reported !== ownFailure) {
            segmentExitFailure = reported
        }
        if (terminalResult == null) {
            call.cancel(byDeadline = false)
        }
    }

    /** Drives downstream stages synchronously for a nested [Chain.proceed] call (SD-24). */
    @Throws(IOException::class)
    internal fun runNested(
        stage: Stage.PositionStage,
        nextStage: Int,
        request: Request,
        chainAttributes: ChainAttributes?,
    ): Response {
        val ignoreAmbientInterrupt = call.isAsync && ownerThread.isInterrupted
        val outcome =
            suspend {
                call.runPositionAfterInterceptors(stage, nextStage, request, chainAttributes)
            }.startCoroutineUninterceptedOrReturn(this)
        return finishOrPark(outcome, ignoreAmbientInterrupt)
    }

    @Throws(IOException::class)
    private fun finishOrPark(
        outcome: Any?,
        ignoreAmbientInterrupt: Boolean,
    ): Response {
        if (outcome !== COROUTINE_SUSPENDED) {
            return outcome as Response
        }
        parkLoop(ignoreAmbientInterrupt)
        val res = terminalResult
        segmentExitFailure?.let {
            throw closeSuppressing(res as? Response, wrapForeignCancellation(it))
        }
        if (res is Throwable) {
            throw res
        }
        return res as Response
    }

    private fun parkLoop(ignoreAmbientInterrupt: Boolean) {
        while (terminalResult == null) {
            val task = pendingUpdater.getAndSet(this, null)
            if (task != null) {
                if (task is ResumptionTask) {
                    task.run()
                } else {
                    val scope = call.context.restore()
                    try {
                        task.run()
                    } finally {
                        scope.close()
                    }
                }
            } else if (terminalResult == null) {
                parkOrYieldOnce(ignoreAmbientInterrupt)
            }
        }
    }

    private fun parkOrYieldOnce(ignoreAmbientInterrupt: Boolean) {
        if (Thread.currentThread().isInterrupted) {
            if (!ignoreAmbientInterrupt && !call.isSelfOrAncestorAborted()) {
                call.cancel(byDeadline = false)
            } else if (call.hasActiveDeadline() && call.remainingNanos() <= 0L) {
                handleDeadlineAtPark()
            }
            // Yield rather than parking (park returns immediately when interrupted) so the
            // aborting thread can finish handing off its resumption even on a 1-carrier VT pool.
            Thread.yield()
        } else if (call.hasActiveDeadline()) {
            // The park follows the clock alone (CALL-8). Each park is bounded by the time left when
            // it begins, unbounded with no deadline in force, and the deadlines are read again when it
            // returns, on its bound or a resumption, so a deadline stopped, re-armed or coming into
            // force is seen only then and a park can run past a new one, a known limitation (#604). A
            // clock that lags real time, or does not move, holds the park until it reaches the deadline.
            val remNanos = call.remainingNanos()
            if (remNanos <= 0L) {
                handleDeadlineAtPark()
                Thread.yield()
            } else {
                LockSupport.parkNanos(this, remNanos)
            }
        } else {
            LockSupport.park(this)
        }
    }

    private fun handleDeadlineAtPark() {
        if (call.isCallDeadlineExceededNow()) {
            call.cancel(byDeadline = true)
        } else {
            (call.activeLeaf as? AbortableLeaf)?.abortAttemptDeadline()
        }
    }

    companion object {
        private val pendingUpdater: AtomicReferenceFieldUpdater<SyncDriver, Runnable?> =
            AtomicReferenceFieldUpdater.newUpdater(SyncDriver::class.java, Runnable::class.java, "pendingTask")
    }
}
