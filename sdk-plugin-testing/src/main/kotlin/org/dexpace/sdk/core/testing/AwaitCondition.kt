/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import java.util.concurrent.TimeUnit

private const val DEFAULT_AWAIT_TIMEOUT_MS: Long = 5_000L
private const val DEFAULT_AWAIT_POLL_MILLIS: Long = 10L

/**
 * Polls [predicate] every [pollMillis] ms until it returns `true` or [timeoutMs] ms elapses,
 * throwing [AssertionError] with [description] on timeout.
 *
 * Bounded polling is reserved for external or unhookable state (for example, `Thread.State`,
 * `CompletableFuture.numberOfDependents`, or native client internals) where no deterministic latch
 * or hook can fire (#606).
 */
public fun awaitCondition(
    description: String = "condition",
    timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
    pollMillis: Long = DEFAULT_AWAIT_POLL_MILLIS,
    predicate: () -> Boolean,
) {
    val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (!predicate()) {
        if (System.nanoTime() >= deadlineNanos) {
            throw AssertionError("Timed out after ${timeoutMs}ms waiting for: $description")
        }
        Thread.sleep(pollMillis)
    }
}
