/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException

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
        val seen = HashSet<Throwable>()
        while (current is CompletionException || current is java.util.concurrent.ExecutionException) {
            if (!seen.add(current)) return current
            val cause = current.cause ?: return current
            current = cause
        }
        return current
    }
}
