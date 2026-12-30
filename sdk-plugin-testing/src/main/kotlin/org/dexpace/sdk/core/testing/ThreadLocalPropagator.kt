/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.ContextScope
import org.dexpace.sdk.core.instrumentation.ContextSnapshot

/**
 * Returns a [ContextPropagator] that captures and restores [local]'s value across async hops,
 * removing the thread-local entry whenever the captured or prior value is `null`.
 */
public fun <T> threadLocalPropagator(local: ThreadLocal<T>): ContextPropagator =
    ContextPropagator {
        val captured = local.get()
        ContextSnapshot {
            val previous = local.get()
            local.setOrRemove(captured)
            ContextScope { local.setOrRemove(previous) }
        }
    }

private fun <T> ThreadLocal<T>.setOrRemove(value: T?) {
    if (value == null) {
        remove()
    } else {
        set(value)
    }
}
