/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("Locks")

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import java.util.concurrent.locks.ReentrantLock
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.InvocationKind
import kotlin.contracts.contract

/**
 * Acquires [this] lock via non-blocking `tryLock()` + `Thread.yield()`, never parking inside
 * `AbstractQueuedSynchronizer.acquire` where a contended thread's interrupt flag interacts with
 * cancel inspection (ASYNC-4).
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun ReentrantLock.lockYielding() {
    while (!tryLock()) {
        Thread.yield()
    }
}

/**
 * Runs [action] holding [this] lock, taken by [lockYielding] and released on every exit.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
@OptIn(ExperimentalContracts::class)
public inline fun <T> ReentrantLock.withLockYielding(action: () -> T): T {
    contract { callsInPlace(action, InvocationKind.EXACTLY_ONCE) }
    lockYielding()
    try {
        return action()
    } finally {
        unlock()
    }
}
