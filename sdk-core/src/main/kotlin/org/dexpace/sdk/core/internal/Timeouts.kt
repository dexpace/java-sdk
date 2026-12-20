/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("Timeouts")

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import java.time.Duration

private const val NANOS_PER_MILLI: Int = 1_000_000

/**
 * Rounds [duration] up to whole milliseconds, and to at least one, for a native timeout that reads
 * `0` as "no timeout": a zero or negative duration gives `1`, a sub-millisecond remainder rounds up,
 * and a duration past `Long.MAX_VALUE` milliseconds gives `Long.MAX_VALUE` (SD-30).
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun ceilMillisAtLeastOne(duration: Duration): Long {
    if (duration.isZero || duration.isNegative) {
        return 1L
    }
    val millis =
        try {
            duration.toMillis()
        } catch (_: ArithmeticException) {
            return Long.MAX_VALUE
        }
    return when {
        millis == 0L -> 1L
        duration.nano % NANOS_PER_MILLI > 0 && millis < Long.MAX_VALUE -> millis + 1L
        else -> millis
    }
}
