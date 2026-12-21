/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.AbortableLeaf
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.isEarliestDeadlineCallDeadline
import org.dexpace.sdk.core.client.nanosWithin
import org.dexpace.sdk.core.client.realEndAfter
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException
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
 * Never clears the owning thread's interrupt flag: on interrupt, cancels [call] only if neither
 * [call] nor any ancestor bound call is already aborted, then yields in a loop awaiting the
 * cancellation resumption so a virtual-thread carrier is never starved (SD-26).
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

    // The real end of the wait the caller's thread is parked in, from realEndAfter, set by the
    // first park with a deadline and dropped once a task is taken (CALL-8). Only the caller's
    // thread, which runs parkLoop, reads or writes them.
    private var parkRealEndNanos: Long = 0L
    private var hasParkRealEnd: Boolean = false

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
        val scope = call.context.enterSegment()
        val outcome =
            try {
                (Call::runCall).startCoroutineUninterceptedOrReturn(call, this)
            } finally {
                scope.close()
            }
        return finishOrPark(outcome)
    }

    /** Drives downstream stages synchronously for a nested [Chain.proceed] call (SD-24). */
    @Throws(IOException::class)
    internal fun runNested(
        stage: Stage.PositionStage,
        nextStage: Int,
        request: Request,
        chainAttributes: ChainAttributes?,
    ): Response {
        val outcome =
            suspend {
                call.runPositionAfterInterceptors(stage, nextStage, request, chainAttributes)
            }.startCoroutineUninterceptedOrReturn(this)
        return finishOrPark(outcome)
    }

    @Throws(IOException::class)
    private fun finishOrPark(outcome: Any?): Response {
        if (outcome !== COROUTINE_SUSPENDED) {
            return outcome as Response
        }
        parkLoop()
        val res = terminalResult
        if (res is Throwable) {
            throw res
        }
        return res as Response
    }

    private fun parkLoop() {
        while (terminalResult == null) {
            val task = pendingUpdater.getAndSet(this, null)
            if (task != null) {
                hasParkRealEnd = false
                if (task is ResumptionTask) {
                    task.run()
                } else {
                    val scope = call.context.enterSegment()
                    try {
                        task.run()
                    } finally {
                        scope.close()
                    }
                }
            } else if (terminalResult == null) {
                parkOrYieldOnce()
            }
        }
    }

    private fun parkOrYieldOnce() {
        if (Thread.currentThread().isInterrupted) {
            if (!call.isSelfOrAncestorAborted()) {
                call.cancel(byDeadline = false)
            }
            // Yield rather than parking (park returns immediately when interrupted) so the
            // aborting thread can finish handing off its resumption even on a 1-carrier VT pool.
            Thread.yield()
        } else if (call.hasAnyDeadlineInForce()) {
            val remNanos = call.remainingNanosUnchecked()
            if (remNanos <= 0L) {
                handleDeadlineAtPark()
                Thread.yield()
            } else {
                if (!hasParkRealEnd) {
                    parkRealEndNanos = realEndAfter(remNanos)
                    hasParkRealEnd = true
                }
                val boundNanos = nanosWithin(remNanos, parkRealEndNanos)
                if (boundNanos > 0L) {
                    LockSupport.parkNanos(this, boundNanos)
                } else {
                    // No task arrived by the real end of this wait and the clock still shows time
                    // left: a clock that lags real time is taken to have reached the deadline, as a
                    // call's waits and an async call's wait for a stage take it (CALL-8).
                    handleDeadlineAtPark(isCallDeadline = call.isEarliestDeadlineCallDeadline())
                    Thread.yield()
                }
            }
        } else {
            LockSupport.park(this)
        }
    }

    private fun handleDeadlineAtPark(isCallDeadline: Boolean = call.isCallDeadlineExceededNow()) {
        if (isCallDeadline) {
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
