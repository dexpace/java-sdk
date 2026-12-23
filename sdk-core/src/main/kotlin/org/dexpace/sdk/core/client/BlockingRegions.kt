/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract
import org.dexpace.sdk.core.internal.lockYielding as internalLockYielding
import org.dexpace.sdk.core.internal.withLockYielding as internalWithLockYielding

/**
 * Internal handle for a suspended engine leaf (`awaitStage` or `delay`) so [Call.cancel] can
 * resume it without referencing the engine package from `client`.
 */
internal interface AbortableLeaf {
    /** Resumes this leaf due to call cancellation or call-deadline expiry. */
    fun abort(byDeadline: Boolean)

    /** Resumes this leaf due to attempt-deadline expiry while call time remains. */
    fun abortAttemptDeadline()
}

/**
 * Internal handle for an active fork owned by a call or interceptor scope so [Call.cancel] and
 * owner-return abandonment can cancel forks outside the region-table lock.
 */
internal interface RegisteredFork {
    /** The owner token (`call` or an interceptor scope token) that created this fork. */
    val owner: Any

    /** Cancels and abandons this fork. Must not block. */
    fun cancelFork()
}

/**
 * Per-call escalated region table allocated on demand when a call is cancelled, registers a fork
 * or bound child call, or has a second thread enter a blocking region concurrently.
 *
 * Every acquisition of [lock] MUST go through [lockYielding] (`tryLock` + `Thread.yield`), never
 * `lock.lock()`, so a thread waiting on the lock never has its interrupt flag misread by a cancel
 * holding the lock.
 */
internal class RegionTable(
    initialThread: Thread?,
) {
    val lock: ReentrantLock = ReentrantLock()

    // Active threads in blocking regions of this call -> whether THIS call's cancel delivered an
    // interrupt (found flag clear and set it under lock).
    val threads: MutableList<ThreadEntry> =
        ArrayList<ThreadEntry>(2).apply {
            if (initialThread != null) {
                add(ThreadEntry(initialThread))
            }
        }

    // Bound child calls (nested pipelines, call.send, inline token fetches) that receive cascaded aborts.
    var boundCalls: MutableList<BoundCallEntry>? = null

    // Registered forks owned by the call or an interceptor scope.
    var forks: MutableList<RegisteredFork>? = null

    // Returned fork owners (interceptor scope tokens or the call itself) so late fork registrations
    // racing owner return are refused under the table lock.
    var returnedOwners: MutableList<Any>? = null

    class ThreadEntry(
        val thread: Thread,
        var deliveredInterrupt: Boolean = false,
    )

    class BoundCallEntry(
        val child: Call,
        val forkOwner: Any?,
    )

    fun findThread(thread: Thread): ThreadEntry? {
        for (i in 0 until threads.size) {
            val entry = threads[i]
            if (entry.thread === thread) {
                return entry
            }
        }
        return null
    }

    fun removeThread(thread: Thread): ThreadEntry? {
        for (i in 0 until threads.size) {
            if (threads[i].thread === thread) {
                return threads.removeAt(i)
            }
        }
        return null
    }

    fun removeBoundCall(child: Call) {
        val list = boundCalls ?: return
        for (i in 0 until list.size) {
            if (list[i].child === child) {
                list.removeAt(i)
                return
            }
        }
    }

    fun isOwnerReturned(owner: Any): Boolean {
        val list = returnedOwners ?: return false
        for (i in 0 until list.size) {
            if (list[i] === owner) {
                return true
            }
        }
        return false
    }

    /** Removes and returns every registered fork, or returns `null` when none is registered. */
    fun drainAllForks(): List<RegisteredFork>? {
        val list = forks
        if (list.isNullOrEmpty()) {
            return null
        }
        return ArrayList(list).also { list.clear() }
    }

    /** Removes every bound call and returns their child calls, or returns `null` when none is bound. */
    fun drainAllBoundCalls(): List<Call>? {
        val list = boundCalls
        if (list.isNullOrEmpty()) {
            return null
        }
        val children = ArrayList<Call>(list.size)
        for (i in 0 until list.size) {
            children.add(list[i].child)
        }
        list.clear()
        return children
    }

    fun drainForksForOwner(owner: Any): List<RegisteredFork>? {
        val list = forks ?: return null
        var drained: MutableList<RegisteredFork>? = null
        var i = list.size - 1
        while (i >= 0) {
            val fork = list[i]
            if (fork.owner === owner) {
                list.removeAt(i)
                val target = drained ?: ArrayList<RegisteredFork>(2).also { drained = it }
                target.add(fork)
            }
            i -= 1
        }
        return drained
    }

    fun drainBoundCallsForOwner(owner: Any): List<Call>? {
        val list = boundCalls ?: return null
        var drained: MutableList<Call>? = null
        var i = list.size - 1
        while (i >= 0) {
            val entry = list[i]
            if (entry.forkOwner === owner) {
                list.removeAt(i)
                val target = drained ?: ArrayList<Call>(2).also { drained = it }
                target.add(entry.child)
            }
            i -= 1
        }
        return drained
    }
}

/** Delegates to [org.dexpace.sdk.core.internal.lockYielding]. */
internal fun ReentrantLock.lockYielding() {
    internalLockYielding()
}

/** Delegates to [org.dexpace.sdk.core.internal.withLockYielding]. */
@OptIn(ExperimentalContracts::class)
internal inline fun <T> ReentrantLock.withLockYielding(action: () -> T): T {
    contract { callsInPlace(action, InvocationKind.EXACTLY_ONCE) }
    return internalWithLockYielding(action)
}

/**
 * Lock-free fast-path and escalated-table protocol for blocking regions on a [Call].
 *
 * An uncancelled single-threaded call enters and exits a region with one compare-and-set on
 * `Call.regionState` and zero heap allocations. Escalation to [RegionTable] happens only on
 * cancellation, concurrent regions, forks, or bound calls.
 */
internal object BlockingRegions {
    private const val TOKEN_NOOP = 0
    private const val TOKEN_NESTED = 1
    private const val TOKEN_OUTERMOST = 2

    /**
     * Enters a blocking region of [call] on the current thread.
     *
     * Throws [InterruptedIOException] or [org.dexpace.sdk.core.http.response.exception.DeadlineExceededException]
     * without entering if [call] is already aborted.
     */
    @Throws(IOException::class)
    internal fun enter(call: Call): Int {
        if (call === Call.NONE) {
            return TOKEN_NOOP
        }
        val current = Thread.currentThread()
        while (true) {
            val state = call.regionState
            when {
                state === current -> {
                    call.throwIfAborted()
                    return TOKEN_NESTED
                }
                state == null -> {
                    call.throwIfAborted()
                    if (call.casRegionState(null, current)) {
                        if (call.isAborted()) {
                            leaveOutermost(call, current)
                            call.throwIfAborted()
                        }
                        return TOKEN_OUTERMOST
                    }
                }
                state is Thread -> {
                    val table = RegionTable(state)
                    call.casRegionState(state, table)
                }
                state is RegionTable -> {
                    return enterUnderTable(call, state, current)
                }
            }
        }
    }

    /**
     * Leaves the blocking region identified by [token] on [call].
     *
     * For synchronous calls (`!call.isAsync`) when [checkSyncInterrupt] is `true`, the region
     * returned normally or threw an [InterruptedIOException] (excluding
     * [java.net.SocketTimeoutException]), the current thread's interrupt flag remains set after
     * clearing any interrupt delivered by [call]'s own cancel, and neither [call] nor any ancestor
     * bound call is already aborted, cancels [call] so downstream code and failure hooks observe
     * cancellation rather than a normal response or mapped error. Asynchronous calls ignore the
     * executing thread's ambient interrupt flag because that thread is not the caller's.
     */
    internal fun exit(
        call: Call,
        token: Int,
        thrown: Throwable? = null,
        checkSyncInterrupt: Boolean = true,
    ) {
        if (token == TOKEN_OUTERMOST) {
            leaveOutermost(call, Thread.currentThread())
        }
        if (checkSyncInterrupt && !call.isAsync && call !== Call.NONE) {
            val interruptRelevant =
                thrown == null || isCancellationIo(thrown)
            if (interruptRelevant && Thread.currentThread().isInterrupted && !call.isSelfOrAncestorAborted()) {
                call.cancel(byDeadline = false)
            }
        }
    }

    /**
     * Returns `true` when [call]'s cancel delivered an interrupt to the current thread inside one
     * of the call's blocking regions: it found the flag clear and set it (ASYNC-4). Read it while
     * still inside the region, before leaving the outermost one clears that interrupt, to tell an
     * interrupt a blocking wait has consumed from the caller's own, which must be restored.
     */
    internal fun isInterruptDeliveredByCancel(call: Call): Boolean {
        val table = call.regionState as? RegionTable ?: return false
        val current = Thread.currentThread()
        return table.lock.withLockYielding { table.findThread(current)?.deliveredInterrupt == true }
    }

    /**
     * Runs [block] inside a blocking region of [call], guaranteeing [exit] runs in `finally`.
     */
    @Throws(IOException::class)
    internal inline fun <R> run(
        call: Call,
        checkSyncInterrupt: Boolean = true,
        block: () -> R,
    ): R {
        val token = enter(call)
        var thrown: Throwable? = null
        return try {
            block()
        } catch (t: Throwable) {
            thrown = t
            throw t
        } finally {
            exit(call, token, thrown, checkSyncInterrupt)
        }
    }

    /**
     * Ensures [call] has an escalated [RegionTable], creating and installing one via compare-and-set
     * if needed, and returns it.
     */
    internal fun ensureTable(call: Call): RegionTable {
        while (true) {
            when (val state = call.regionState) {
                is RegionTable -> return state
                null -> {
                    val table = RegionTable(null)
                    if (call.casRegionState(null, table)) {
                        return table
                    }
                }
                is Thread -> {
                    val table = RegionTable(state)
                    if (call.casRegionState(state, table)) {
                        return table
                    }
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun enterUnderTable(
        call: Call,
        table: RegionTable,
        current: Thread,
    ): Int {
        table.lock.withLockYielding {
            if (call.isAborted()) {
                throw call.abortException()
            }
            if (table.findThread(current) != null) {
                return TOKEN_NESTED
            }
            table.threads.add(RegionTable.ThreadEntry(current))
            return TOKEN_OUTERMOST
        }
    }

    private fun leaveOutermost(
        call: Call,
        current: Thread,
    ) {
        if (call.casRegionState(current, null)) {
            return
        }
        val state = call.regionState
        if (state is RegionTable) {
            var delivered = false
            state.lock.withLockYielding {
                val entry = state.removeThread(current)
                if (entry != null) {
                    delivered = entry.deliveredInterrupt
                }
            }
            if (delivered) {
                // Clear ONLY the interrupt this call's cancel delivered so pooled threads are never
                // poisoned while pre-existing interrupts survive.
                Thread.interrupted()
            }
        }
    }
}
