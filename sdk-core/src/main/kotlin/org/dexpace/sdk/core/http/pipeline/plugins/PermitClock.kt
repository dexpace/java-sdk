/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import java.util.TreeSet
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Result of asking [PermitClock] for a permit.
 *
 * @property due monotonic timestamp (in `clock.nanoTime()` nanoseconds) at which the permit falls due.
 * @property wait non-negative nanoseconds the caller must wait from the moment it asked before sending.
 * @property isGranted `true` if the permit was reserved; `false` if [wait] exceeded the caller's cap
 *   and nothing was reserved.
 */
internal class Permit(
    val due: Long,
    val wait: Long,
    val isGranted: Boolean,
)

/**
 * Thread-safe, lock-brief permit pacer handing out monotonic due times spaced [intervalNanos] apart
 * with an initial and idle-recovered [burst] allowance (`PLUG-20`).
 *
 * Every comparison of two monotonic readings uses subtraction so `nanoTime()` wrap-around is safe.
 * A caller that gives up while waiting returns its unused permit via [giveBack], so the next caller
 * reuses the earliest returned due time instead of letting cancelled reservations stall the queue.
 * Uses [ReentrantLock] (never `synchronized`) so virtual threads are never pinned.
 */
internal class PermitClock(
    private val intervalNanos: Long,
    burst: Int,
) {
    private val headStart: Long = Math.multiplyExact((burst - 1).toLong(), intervalNanos)
    private val lock: ReentrantLock = ReentrantLock()
    private var next: Long? = null
    private val returned: TreeSet<Long> = TreeSet { a, b -> (a - b).compareTo(0L) }

    /**
     * Reserves the earliest available permit at [now], or refuses without mutating state when the
     * required wait would exceed [maxWaitNanos].
     */
    @JvmSynthetic
    internal fun reserve(
        now: Long,
        maxWaitNanos: Long,
    ): Permit =
        lock.withLock {
            returned.headSet(now).clear() // nobody took expired returned permits in time
            val due = earliest(now)
            val wait = waitFor(due, now)
            val isGranted = wait <= maxWaitNanos
            if (isGranted && !returned.remove(due)) {
                next = due + intervalNanos
            }
            Permit(due, wait, isGranted)
        }

    /**
     * Returns how many nanoseconds a caller asking at [at] (a future moment) would have to wait.
     * Mutates nothing, so speculative checks from Retry never discard returned permits.
     */
    @JvmSynthetic
    internal fun expectedWait(at: Long): Long = lock.withLock { waitFor(earliest(at), at) }

    /**
     * Returns a previously granted [permit] whose waiter gave up, making it available to the next
     * caller unless its due moment has already passed at [now].
     */
    @JvmSynthetic
    internal fun giveBack(
        permit: Permit,
        now: Long,
    ) {
        lock.withLock {
            if (permit.due - now > 0L) {
                returned.add(permit.due)
            }
        }
    }

    private fun earliest(at: Long): Long = returned.ceiling(at) ?: next?.takeIf { it - at >= 0L } ?: at

    private fun waitFor(
        due: Long,
        now: Long,
    ): Long = maxOf(0L, due - now - headStart)
}
