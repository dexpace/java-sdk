/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("Closeables")

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.http.response.Response

/**
 * Best-effort close that swallows any non-[VirtualMachineError] failure. Use on a discard path —
 * where the value is already being dropped (a computed result that lost a completion race, a
 * response being released before a retry), so a failure to close it has nothing actionable to
 * surface. [VirtualMachineError]s are always rethrown (`PIPE-57`, `RETRY-25`). Null-safe.
 *
 * Call sites closing a resource on an error exit should use [closeSuppressing] so close failures
 * are attached as suppressed exceptions (and [VirtualMachineError]s are promoted) rather than
 * silently dropped; call sites that need to *log* a dropped close error keep their own local
 * variant.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun closeQuietly(closeable: AutoCloseable?) {
    if (closeable == null) {
        return
    }
    try {
        closeTarget(closeable)
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (_: Throwable) {
        // Intentionally ignored: the value is already being discarded.
    }
}

/**
 * Closes [closeable] on an error exit while preserving [primary] (and promoting any
 * [VirtualMachineError] thrown by [AutoCloseable.close] over a non-VM [primary] per `PIPE-57`).
 *
 * - Returns [primary] unchanged when [closeable] is `null` or closes normally.
 * - If closing throws a [VirtualMachineError] while [primary] is not a [VirtualMachineError],
 *   attaches [primary] as suppressed on the VM error and returns the VM error.
 * - Otherwise, if the close failure is distinct from [primary] and [primary] is not a
 *   [VirtualMachineError], attaches the close failure as suppressed on [primary] and returns
 *   [primary].
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun closeSuppressing(
    closeable: AutoCloseable?,
    primary: Throwable,
): Throwable {
    if (closeable == null) {
        return primary
    }
    return try {
        closeTarget(closeable)
        primary
    } catch (vm: VirtualMachineError) {
        if (primary !is VirtualMachineError) {
            vm.addSuppressed(primary)
            vm
        } else {
            primary
        }
    } catch (closeErr: Throwable) {
        if (closeErr !== primary && primary !is VirtualMachineError) {
            primary.addSuppressed(closeErr)
        }
        primary
    }
}

private fun closeTarget(closeable: AutoCloseable) {
    if (closeable is Response) {
        closeable.closeBody()
    } else {
        closeable.close()
    }
}
