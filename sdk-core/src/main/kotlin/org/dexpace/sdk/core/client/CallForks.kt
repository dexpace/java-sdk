/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.instrumentation.CapturedContext
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/**
 * Thread-local frame active while a thread executes a [Call.fork] task (either on an executor
 * worker or claimed inline), tracking the fork's [call] and [owner] so:
 * - nested `call.fork(...)` inside a fork inherits its parent fork's [owner] (SD-51),
 * - `call.send(...)` inside a fork binds its registration to the fork's [owner] so owner return
 *   cancels or refuses it (SD-27), and
 * - `Chain.proceed(...)` inside a fork (including inline claim on the interceptor's own thread)
 *   is rejected with [IllegalStateException] (SD-51).
 */
private class ForkFrame(
    val call: Call,
    val owner: Any,
    val parent: ForkFrame?,
)

private val activeForkFrame: ThreadLocal<ForkFrame?> = ThreadLocal()

internal fun Call.isCurrentThreadInsideFork(): Boolean {
    if (regionState !is RegionTable) {
        return false
    }
    var frame = activeForkFrame.get()
    while (frame != null) {
        if (frame.call === this) {
            return true
        }
        frame = frame.parent
    }
    return false
}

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

internal fun <T> Call.forkInternal(task: Callable<T>): CompletableFuture<T> {
    if (this === Call.NONE) {
        return SdkTask(task = task, claimable = true)
    }
    val owner = currentThreadForkOwner() ?: currentForkOwner ?: this
    val forkContext = captureContextForFork()
    val effectiveExecutor = callExecutor ?: plan?.executor
    val wrapped =
        Callable {
            executeForkBody(this, owner, forkContext, task)
        }
    val forkTask = ForkTask(owner = owner, task = wrapped) { finished -> unregisterFork(finished as RegisteredFork) }
    registerFork(forkTask)
    if (effectiveExecutor != null && !forkTask.isDone) {
        submitForkToExecutor(this, effectiveExecutor, forkTask)
    }
    return forkTask
}

private fun <T> executeForkBody(
    call: Call,
    owner: Any,
    forkContext: CapturedContext,
    task: Callable<T>,
): T {
    val contextScope = forkContext.restore()
    val prevFrame = activeForkFrame.get()
    activeForkFrame.set(ForkFrame(call, owner, prevFrame))
    try {
        return BlockingRegions.run(call, checkSyncInterrupt = false) {
            task.call()
        }
    } finally {
        if (prevFrame == null) {
            activeForkFrame.remove()
        } else {
            activeForkFrame.set(prevFrame)
        }
        contextScope.close()
    }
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
        throw vm
    } catch (t: Throwable) {
        forkTask.completeExceptionally(t)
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
            isDone() -> {
                rejected = true
                rejectByDeadline = false
            }
            forkOwner != null && table.isOwnerReturned(forkOwner) -> {
                rejected = true
                rejectByDeadline = false
            }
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
        forksToCancel =
            state.forks?.let { list ->
                if (list.isEmpty()) {
                    null
                } else {
                    ArrayList(list).also { list.clear() }
                }
            }
        boundToCancel =
            state.boundCalls?.let { list ->
                if (list.isEmpty()) {
                    null
                } else {
                    ArrayList<Call>(list.size).apply {
                        for (i in 0 until list.size) {
                            add(list[i].child)
                        }
                        list.clear()
                    }
                }
            }
    } finally {
        state.lock.unlock()
    }
    cancelForkList(forksToCancel)
    cancelBoundCallList(boundToCancel, byDeadline = false)
}

internal fun cancelForkList(forks: List<RegisteredFork>?) {
    if (forks != null) {
        for (i in 0 until forks.size) {
            forks[i].cancelFork()
        }
    }
}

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
internal fun Call.selfOrAncestorAbortException(cause: Throwable? = null): java.io.IOException {
    var cur: Call? = this
    var sawDeadline = false
    while (cur != null) {
        val f = cur.flags
        if ((f and Call.FLAG_CANCELLED) != 0) {
            return java.io.InterruptedIOException(CALL_CANCELLED).apply {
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
        org.dexpace.sdk.core.http.response.exception.DeadlineExceededException(CALL_DEADLINE_EXCEEDED, cause)
    } else {
        java.io.InterruptedIOException(CALL_CANCELLED).apply {
            if (cause != null) {
                initCause(cause)
            }
        }
    }
}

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
        forksToCancel =
            table.forks?.let { list ->
                if (list.isEmpty()) {
                    null
                } else {
                    ArrayList(list).also { list.clear() }
                }
            }
        boundToCancel =
            table.boundCalls?.let { list ->
                if (list.isEmpty()) {
                    null
                } else {
                    ArrayList<Call>(list.size).apply {
                        for (i in 0 until list.size) {
                            add(list[i].child)
                        }
                        list.clear()
                    }
                }
            }
    } finally {
        table.lock.unlock()
    }

    cancelForkList(forksToCancel)
    cancelBoundCallList(boundToCancel, byDeadline)
    fireAbortHooks(finalAbort = true)
    val leaf = activeLeaf as? AbortableLeaf
    if (leaf != null) {
        leaf.abort(byDeadline)
    }
}
