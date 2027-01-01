/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

/**
 * SPI for carrying thread-bound context across asynchronous thread hops (SD-47, CALL-10).
 *
 * On `sendAsync`, the pipeline invokes [capture] once on the calling thread for every registered
 * propagator and restores the resulting [ContextSnapshot]s around each engine execution segment on the
 * executing thread. Blocking `send` captures nothing.
 *
 * Implementations whose [capture] finds nothing to carry SHOULD return a shared [ContextSnapshot] that
 * installs that empty state without per-call allocation.
 */
public fun interface ContextPropagator {
    /**
     * Captures the calling thread's context into an immutable, shareable [ContextSnapshot].
     */
    public fun capture(): ContextSnapshot
}

/**
 * Immutable, shareable snapshot of thread-bound context captured by a [ContextPropagator]
 * (SD-47, OBS-24, ASYNC-9).
 *
 * May be restored zero, one, or multiple times on any thread, including concurrently across
 * engine segments, forks, and body reads. Each [restore] call MUST save the executing thread's
 * prior context, install the captured context, and return a [ContextScope] that puts the prior
 * context back when closed.
 */
public fun interface ContextSnapshot {
    /**
     * Saves the executing thread's current context, installs the captured context, and returns a
     * [ContextScope] whose [ContextScope.close] restores the prior context.
     */
    public fun restore(): ContextScope
}

/**
 * Scope handle returned by [ContextSnapshot.restore] and [CapturedContext.restore] (SD-47).
 *
 * Closing the scope restores the executing thread's prior context. Unlike raw [AutoCloseable],
 * [close] declares no checked exception so Java callers can use `try`-with-resources without a
 * mandatory `catch (Exception)`.
 */
public fun interface ContextScope : AutoCloseable {
    override fun close()
}

/**
 * Closes this scope after a segment that failed with [prior], or did not fail when it is `null`, and
 * returns the failure to report, as [foldFailure] folds in what [ContextScope.close] threw.
 */
@JvmSynthetic
internal fun ContextScope.closeAfter(prior: Throwable?): Throwable? =
    try {
        close()
        prior
    } catch (t: Throwable) {
        foldFailure(prior, t)
    }

/**
 * Returns the failure to report when [later] follows [prior]: [prior] with [later] attached, or [later]
 * when there was no other, or when it alone is a virtual-machine error, which then carries [prior].
 */
@JvmSynthetic
internal fun foldFailure(
    prior: Throwable?,
    later: Throwable,
): Throwable =
    when {
        prior == null || prior === later -> later
        later is VirtualMachineError && prior !is VirtualMachineError -> later.apply { addSuppressed(prior) }
        else -> prior.apply { addSuppressed(later) }
    }

/** Shared zero-allocation no-op [ContextScope] used when nothing needs restoring on exit. */
@get:JvmSynthetic
internal val noopContextScope: ContextScope = ContextScope { }
