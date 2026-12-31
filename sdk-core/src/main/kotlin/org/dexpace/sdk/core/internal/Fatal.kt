/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

/**
 * Hands a fatal [VirtualMachineError] to the current thread's uncaught-exception handler when
 * running inside a runtime callback (such as `CompletableFuture` or a scheduled executor task)
 * that would otherwise swallow a rethrow (`PIPE-57`). Any throwable raised by the handler itself
 * is swallowed, matching the JVM's own uncaught-exception dispatch.
 */
@JvmSynthetic
internal fun reportFatal(error: VirtualMachineError) {
    val thread = Thread.currentThread()
    try {
        thread.uncaughtExceptionHandler?.uncaughtException(thread, error)
    } catch (_: Throwable) {
        // As the JVM does for a handler that throws.
    }
}
