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
 * propagator and restores the resulting [Restorer]s around each engine execution segment on the
 * executing thread. Blocking `send` captures nothing.
 *
 * Implementations whose [capture] finds nothing to carry SHOULD return a shared [Restorer] that
 * installs that empty state without per-call allocation.
 */
public fun interface ContextPropagator {
    /**
     * Captures the calling thread's context into an immutable, shareable [Restorer].
     */
    public fun capture(): Restorer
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
public fun interface Restorer {
    /**
     * Saves the executing thread's current context, installs the captured context, and returns a
     * [ContextScope] whose [ContextScope.close] restores the prior context.
     */
    public fun restore(): ContextScope
}

/**
 * Scope handle returned by [Restorer.restore] and [CapturedContext.restore] (SD-47).
 *
 * Closing the scope restores the executing thread's prior context. Unlike raw [AutoCloseable],
 * [close] declares no checked exception so Java callers can use `try`-with-resources without a
 * mandatory `catch (Exception)`.
 */
public fun interface ContextScope : AutoCloseable {
    override fun close()
}

/** Shared zero-allocation no-op [ContextScope] used when nothing needs restoring on exit. */
internal val NOOP_CONTEXT_SCOPE: ContextScope = ContextScope { }
