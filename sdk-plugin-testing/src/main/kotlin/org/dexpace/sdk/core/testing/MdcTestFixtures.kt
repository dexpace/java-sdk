/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.slf4j.MDC
import org.slf4j.spi.MDCAdapter

/**
 * Temporarily swaps SLF4J's static `MDC.MDC_ADAPTER` for the duration of [block], restoring the
 * original adapter in a `finally` block even when [block] throws.
 *
 * Not safe for concurrent tests that mutate SLF4J's global MDC adapter in parallel.
 */
public fun <T> withMdcAdapter(
    adapter: MDCAdapter,
    block: () -> T,
): T {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER").apply { isAccessible = true }
    val original = field.get(null)
    field.set(null, adapter)
    return try {
        block()
    } finally {
        field.set(null, original)
    }
}
