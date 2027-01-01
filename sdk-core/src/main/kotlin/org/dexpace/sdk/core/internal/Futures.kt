/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import java.util.Objects
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.function.Supplier

/**
 * Small helpers for [CompletableFuture] that the SDK uses repeatedly. Kept in `internal/` so
 * sibling SDK modules can share them without duplicating.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public object Futures {
    /**
     * Returns a future already completed exceptionally with [t]. Equivalent to JDK 9's
     * `CompletableFuture.failedFuture(...)` but Java 8 compatible (the SDK targets Java 8
     * bytecode, see `CLAUDE.md`).
     */
    @JvmStatic
    public fun <T> failed(t: Throwable): CompletableFuture<T> =
        CompletableFuture<T>().apply { completeExceptionally(t) }

    /**
     * Unwraps [CompletionException] / [java.util.concurrent.ExecutionException] wrappers to
     * surface the original cause. Returns [t] unchanged if it is not a wrapper.
     *
     * `CompletableFuture` wraps every exceptional completion in `CompletionException` when
     * the caller blocks via `join()` / `get()`; callers writing `catch (IOException e)` lose
     * the typing without this unwrap.
     *
     * Walks the cause chain through wrappers, terminating on the first non-wrapper, a null
     * cause, or a cycle (detected via identity in a `HashSet`).
     */
    @JvmStatic
    public fun unwrap(t: Throwable): Throwable {
        var current: Throwable = t
        // Created on the first wrapper only, so an error that needs no unwrapping allocates nothing.
        var seen: HashSet<Throwable>? = null
        while (current is CompletionException || current is ExecutionException) {
            val visited = seen ?: HashSet<Throwable>().also { seen = it }
            if (!visited.add(current)) {
                return current
            }
            current = current.cause ?: return current
        }
        return current
    }
}

/**
 * Closes the value [future] completed with normally, if it is [AutoCloseable], for a caller that will
 * never receive [future]: an executor that ran the task in place and then threw a virtual-machine
 * error has that error rethrown in place of [future], so nobody else would close its value. SEAM-30
 * requires this for a response; the SDK does the same for any other closeable value. A value that is
 * [alreadyClosed], as a response handler may return the response it was handed, is not closed again.
 * Routes the close through [closeSuppressing] with [primary] so a secondary close failure, including
 * another [VirtualMachineError], never replaces the primary failure being rethrown.
 */
@JvmSynthetic
internal fun closeUndeliveredResult(
    future: CompletableFuture<*>,
    primary: Throwable,
    alreadyClosed: Any? = null,
) {
    if (future.isDone && !future.isCompletedExceptionally) {
        val value = future.getNow(null)
        if (value !== alreadyClosed) {
            closeSuppressing(value as? AutoCloseable, primary)
        }
    }
}

/**
 * Zero-field [CompletableFuture] base class that intercepts every external completion entry point
 * (`cancel`, `complete`, `completeExceptionally`, `obtrudeValue`, `obtrudeException`, and JDK 9+'s
 * `completeAsync`) and forwards to [onExternalCompletion], while letting subclasses settle the
 * future internally through [completeInternal] and [completeExceptionallyInternal] without firing
 * the external-completion hook (ASYNC-3).
 */
internal abstract class ExternalCompletionFuture<T> : CompletableFuture<T>() {
    protected abstract fun onExternalCompletion()

    protected fun completeInternal(value: T): Boolean = super.complete(value)

    protected fun completeExceptionallyInternal(ex: Throwable): Boolean = super.completeExceptionally(ex)

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        val changed = super.cancel(mayInterruptIfRunning)
        if (changed) {
            onExternalCompletion()
        }
        return changed
    }

    override fun complete(value: T): Boolean {
        val changed = super.complete(value)
        if (changed) {
            onExternalCompletion()
        }
        return changed
    }

    override fun completeExceptionally(ex: Throwable): Boolean {
        val changed = super.completeExceptionally(ex)
        if (changed) {
            onExternalCompletion()
        }
        return changed
    }

    override fun obtrudeValue(value: T) {
        super.obtrudeValue(value)
        onExternalCompletion()
    }

    override fun obtrudeException(ex: Throwable) {
        super.obtrudeException(ex)
        onExternalCompletion()
    }

    /** Overrides JDK 9+'s `completeAsync`, which bypasses the overrides above. */
    public fun completeAsync(
        supplier: Supplier<out T>,
        executor: Executor,
    ): CompletableFuture<T> = completeAsyncThroughOverrides(this, supplier, executor)
}

/**
 * Completes [future] with [supplier]'s value on [executor], through the future's public `complete`
 * and `completeExceptionally`, and returns it. A virtual-machine error the supplier throws fails
 * [future] and then leaves the task (PIPE-57), where the JDK's `completeAsync` only records it.
 *
 * JDK 9 added `CompletableFuture.completeAsync`, which completes through a package-private path that
 * no `complete` override sees, so an SDK future that aborts its call on external completion (ASYNC-3)
 * missed that one. [ExternalCompletionFuture] declares `completeAsync(Supplier, Executor)` calling
 * this: JDK 8, which the SDK compiles against, has no such method, so the declaration is no override
 * at compile time, and on JDK 9+ it overrides the JDK's (whose one-argument form calls this
 * two-argument one).
 */
private fun <T> completeAsyncThroughOverrides(
    future: CompletableFuture<T>,
    supplier: Supplier<out T>,
    executor: Executor,
): CompletableFuture<T> {
    Objects.requireNonNull(supplier, "supplier")
    Objects.requireNonNull(executor, "executor")
    executor.execute {
        try {
            future.complete(supplier.get())
        } catch (vm: VirtualMachineError) {
            future.completeExceptionally(vm)
            throw vm
        } catch (t: Throwable) {
            future.completeExceptionally(t)
        }
    }
    return future
}
