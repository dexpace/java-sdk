/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.pipeline.wrapForeignCancellation
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.closeAfter
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.internal.closeUndeliveredResult
import org.dexpace.sdk.core.internal.lockYielding
import org.dexpace.sdk.core.internal.withLockYielding
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/**
 * Thread-local frame active while a thread executes a [Call.fork] task (either on an executor
 * worker or claimed inline), tracking the fork's [call], [owner], and [attemptDeadlineNanos] so:
 * - nested `call.fork(...)` inside a fork inherits its parent fork's [owner] (SD-51),
 * - `call.sendSubrequest(...)` inside a fork binds its registration to the fork's [owner] so owner return
 *   cancels or refuses it (SD-27),
 * - `Chain.proceed(...)` inside a fork (including inline claim on the interceptor's own thread)
 *   is rejected with [IllegalStateException] (SD-51), and
 * - waits and child calls inside a fork obey the attempt deadline snapshotted when the fork was
 *   created (or [Call.NO_DEADLINE] for a `CALL`-level fork), never whichever attempt happens to be
 *   running concurrently (CALL-5, CALL-8).
 */
private class ForkFrame(
    val call: Call,
    val owner: Any,
    val attemptDeadlineNanos: Long,
    val parent: ForkFrame?,
)

private val activeForkFrame: ThreadLocal<ForkFrame?> = ThreadLocal()

@JvmSynthetic
internal fun Call.isCurrentThreadInsideFork(): Boolean = regionState is RegionTable && currentThreadForkOwner() != null

@JvmSynthetic
internal fun Call.currentThreadForkOwner(): Any? {
    var frame = activeForkFrame.get()
    while (frame != null) {
        if (frame.call === this) {
            return frame.owner
        }
        frame = frame.parent
    }
    return null
}

/**
 * Returns the attempt deadline bounding this call on the current thread: the innermost active
 * [ForkFrame]'s snapshot for this call when running inside a fork, else the running attempt's
 * deadline, or [Call.NO_DEADLINE] when none is in force. Reads no thread-local unless this call
 * has an escalated [RegionTable].
 */
@JvmSynthetic
internal fun Call.activeAttemptDeadlineNanos(): Long {
    if (regionState is RegionTable) {
        var frame = activeForkFrame.get()
        while (frame != null) {
            if (frame.call === this) {
                return frame.attemptDeadlineNanos
            }
            frame = frame.parent
        }
    }
    return if (hasAttemptDeadline) attemptDeadlineNanos else Call.NO_DEADLINE
}

@JvmSynthetic
internal fun detachForkFrame(): Any? {
    val prev = activeForkFrame.get() ?: return null
    activeForkFrame.remove()
    return prev
}

@JvmSynthetic
internal fun restoreForkFrame(saved: Any?) {
    if (saved != null) {
        activeForkFrame.set(saved as ForkFrame)
    }
}

/**
 * Runs [block] with any thread-local fork frame temporarily set aside so an engine segment resumed
 * inline on a caller-runs executor while a fork is on the stack is not mistaken for that fork.
 * Skips the thread-local lookup when this call has no [RegionTable].
 */
@JvmSynthetic
internal inline fun <R> Call.withoutForkFrame(block: () -> R): R {
    if (regionState !is RegionTable) {
        return block()
    }
    val saved = detachForkFrame() ?: return block()
    return try {
        block()
    } finally {
        restoreForkFrame(saved)
    }
}

@JvmSynthetic
internal fun <T> Call.forkInternal(task: Callable<T>): CompletableFuture<T> {
    if (this === Call.NONE) {
        return ClaimableFutureTask(task = task, claimable = true)
    }
    val owner = currentThreadForkOwner() ?: currentForkOwner ?: this
    val capturedAttemptDeadline = activeAttemptDeadlineNanos()
    val forkContext = captureContextForFork()
    val effectiveExecutor = callExecutor ?: plan?.executor
    val forkTask =
        ForkTask(
            call = this,
            owner = owner,
            capturedAttemptDeadlineNanos = capturedAttemptDeadline,
            forkContext = forkContext,
            task = task,
        ) { finished -> unregisterFork(finished as RegisteredFork) }
    registerFork(forkTask)
    if (effectiveExecutor != null && !forkTask.isDone) {
        submitForkToExecutor(this, effectiveExecutor, forkTask)
    }
    return forkTask
}

@JvmSynthetic
internal fun <T> executeForkBody(
    call: Call,
    owner: Any,
    attemptDeadlineNanos: Long,
    forkContext: CapturedContext,
    task: Callable<T>,
): T {
    val contextScope = forkContext.restore()
    val prevFrame = activeForkFrame.get()
    activeForkFrame.set(ForkFrame(call, owner, attemptDeadlineNanos, prevFrame))
    var result: T? = null
    var failure: Throwable? = null
    try {
        result = BlockingRegions.run(call, checkSyncInterrupt = false) { task.call() }
    } catch (t: Throwable) {
        failure = t
    } finally {
        if (prevFrame == null) {
            activeForkFrame.remove()
        } else {
            activeForkFrame.set(prevFrame)
        }
    }
    failure = contextScope.closeAfter(failure)
    if (failure != null) {
        // A scope that throws as it closes fails the fork, so nobody receives what it computed.
        throw closeSuppressing(result as? AutoCloseable, failure)
    }
    @Suppress("UNCHECKED_CAST")
    return result as T
}

private fun <T> submitForkToExecutor(
    call: Call,
    executor: Executor,
    forkTask: ForkTask<T>,
) {
    try {
        executor.execute(forkTask)
    } catch (vm: VirtualMachineError) {
        forkTask.completeExceptionally(vm)
        call.unregisterFork(forkTask)
        closeUndeliveredResult(forkTask, vm)
        throw vm
    } catch (t: Throwable) {
        forkTask.completeExceptionally(wrapForeignCancellation(t))
        call.unregisterFork(forkTask)
    }
}

private fun Call.captureContextForFork(): CapturedContext {
    if (hasCapturedContext) {
        return context
    }
    val activePlan = plan ?: return context
    val captured = CapturedContext.capture(activePlan.propagators, bindCallSpan = activePlan.hasCallSpan)
    val span = callSpan
    if (span != null) {
        captured.attachCallSpan(span)
    }
    return captured
}

@JvmSynthetic
internal fun Call.registerFork(fork: RegisteredFork) {
    val table = BlockingRegions.ensureTable(this)
    table.lock.withLockYielding {
        check(!isDone()) { "Cannot fork on a call that has already ended" }
        check(!isAborted()) { "Cannot fork on an aborted call" }
        check(!table.isOwnerReturned(fork.owner)) { "Cannot fork for an owner that has already returned" }
        val list = table.forks ?: ArrayList<RegisteredFork>(2).also { table.forks = it }
        list.add(fork)
    }
}

@JvmSynthetic
internal fun Call.unregisterFork(fork: RegisteredFork) {
    val state = regionState
    if (state is RegionTable) {
        state.lock.withLockYielding {
            state.forks?.remove(fork)
        }
    }
}

/**
 * Marks [owner] as returned under the region table's lock and then cancels all unfinished forks
 * and fork-owned bound calls outside the lock (SD-27, SD-51).
 */
@JvmSynthetic
internal fun Call.onForkOwnerReturn(owner: Any) {
    val table = BlockingRegions.ensureTable(this)
    val forksToCancel: List<RegisteredFork>?
    val boundToCancel: List<Call>?
    table.lock.withLockYielding {
        val returned = table.returnedOwners ?: ArrayList<Any>(2).also { table.returnedOwners = it }
        returned.add(owner)
        forksToCancel = table.drainForksForOwner(owner)
        boundToCancel = table.drainBoundCallsForOwner(owner)
    }
    cancelForkList(forksToCancel)
    cancelBoundCallList(boundToCancel, byDeadline = false)
}

/**
 * Registers [child] as a bound child call of `this` under the region table lock so cancellation
 * and call-deadline aborts cascade to [child] (SD-27).
 *
 * If `this` is already aborted, ended, or called from a fork whose owner has returned, [child] is
 * cancelled immediately with this call's abort kind (CALL-6) before returning `false`.
 */
@JvmSynthetic
internal fun Call.registerBoundCall(child: Call): Boolean {
    val forkOwner = currentThreadForkOwner()
    val table = BlockingRegions.ensureTable(this)
    var rejected = false
    var rejectByDeadline = false
    table.lock.withLockYielding {
        when {
            isAborted() -> {
                rejected = true
                rejectByDeadline = isCallDeadlineFlagSet() && !isCancelled
            }
            isDone() || (forkOwner != null && table.isOwnerReturned(forkOwner)) -> rejected = true
            else -> {
                val list = table.boundCalls ?: ArrayList<RegionTable.BoundCallEntry>(2).also { table.boundCalls = it }
                list.add(RegionTable.BoundCallEntry(child, forkOwner))
            }
        }
    }
    if (rejected) {
        child.cancel(byDeadline = rejectByDeadline)
        return false
    }
    return true
}

@JvmSynthetic
internal fun Call.unregisterBoundCall(child: Call) {
    val state = regionState
    if (state is RegionTable) {
        state.lock.withLockYielding {
            state.removeBoundCall(child)
        }
    }
}

/**
 * Cancels any remaining forks and bound calls still registered in the region table when `this`
 * transitions to done (`FLAG_DONE`), outside the table lock (SD-27, SD-51).
 */
@JvmSynthetic
internal fun Call.cancelRemainingOnCallEnd() {
    val state = regionState
    if (state !is RegionTable) {
        return
    }
    val forksToCancel: List<RegisteredFork>?
    val boundToCancel: List<Call>?
    // Written out rather than through withLockYielding, under which Kotlin 2.4.0 boxes
    // forksToCancel and boundToCancel in a Ref object each, allocated on every run.
    state.lock.lockYielding()
    try {
        forksToCancel = state.drainAllForks()
        boundToCancel = state.drainAllBoundCalls()
    } finally {
        state.lock.unlock()
    }
    cancelForkList(forksToCancel)
    cancelBoundCallList(boundToCancel, byDeadline = false)
}

@JvmSynthetic
internal fun cancelForkList(forks: List<RegisteredFork>?) {
    if (forks != null) {
        for (i in 0 until forks.size) {
            forks[i].cancelFork()
        }
    }
}

@JvmSynthetic
internal fun cancelBoundCallList(
    boundCalls: List<Call>?,
    byDeadline: Boolean,
) {
    if (boundCalls != null) {
        for (i in 0 until boundCalls.size) {
            boundCalls[i].cancel(byDeadline)
        }
    }
}

/** Returns the exception matching this call's or any bound ancestor's abort flag. */
@JvmSynthetic
internal fun Call.selfOrAncestorAbortException(cause: Throwable? = null): IOException {
    var cur: Call? = this
    var sawDeadline = false
    while (cur != null) {
        val f = cur.flags
        if ((f and Call.FLAG_CANCELLED) != 0) {
            return InterruptedIOException(CALL_CANCELLED).apply {
                if (cause != null) {
                    initCause(cause)
                }
            }
        }
        if ((f and Call.FLAG_CALL_DEADLINE) != 0) {
            sawDeadline = true
        }
        cur = cur.parent
    }
    return if (sawDeadline) {
        DeadlineExceededException(CALL_DEADLINE_EXCEEDED, cause)
    } else {
        InterruptedIOException(CALL_CANCELLED).apply {
            if (cause != null) {
                initCause(cause)
            }
        }
    }
}

@JvmSynthetic
internal fun Call.performCancelActionsInternal(byDeadline: Boolean) {
    val current = Thread.currentThread()
    val table = BlockingRegions.ensureTable(this)
    val forksToCancel: List<RegisteredFork>?
    val boundToCancel: List<Call>?
    // Written out rather than through withLockYielding, under which Kotlin 2.4.0 boxes
    // forksToCancel and boundToCancel in a Ref object each, allocated on every run.
    table.lock.lockYielding()
    try {
        for (i in 0 until table.threads.size) {
            val entry = table.threads[i]
            val t = entry.thread
            // Never interrupt the thread running cancel; record delivered ONLY when flag was clear.
            if (t !== current && !t.isInterrupted) {
                t.interrupt()
                entry.deliveredInterrupt = true
            }
        }
        forksToCancel = table.drainAllForks()
        boundToCancel = table.drainAllBoundCalls()
    } finally {
        table.lock.unlock()
    }

    cancelForkList(forksToCancel)
    cancelBoundCallList(boundToCancel, byDeadline)
    fireAbortHooks(finalAbort = true)
    (activeLeaf as? AbortableLeaf)?.abort(byDeadline)
}
