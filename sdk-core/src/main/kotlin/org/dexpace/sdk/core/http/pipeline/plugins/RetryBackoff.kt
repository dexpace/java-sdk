/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import java.time.Duration
import java.util.concurrent.ThreadLocalRandom
import kotlin.math.pow

/**
 * Shared exponential backoff calculator with symmetric jitter for the [Retry] plugin
 * (SD-54, SD-55, RETRY-9..13).
 *
 * Computes `baseDelay * 2.0^(attempt - 1)` clamped to `maxDelay` (overflow-safe via `Double`
 * saturation), then draws uniformly from `[d * (1 - j/2), d * (1 + j/2)]` using
 * [ThreadLocalRandom]. Stateless and safe for concurrent calls.
 */
internal object RetryBackoff {
    /** Fixed exponential backoff multiplier (`2.0`, SD-54, RETRY-12). */
    internal const val DEFAULT_MULTIPLIER: Double = 2.0

    /** Fixed symmetric jitter fraction (`0.2`, i.e. ±10% around the midpoint, SD-54, RETRY-10). */
    internal const val DEFAULT_JITTER: Double = 0.2

    private const val HALF: Double = 2.0

    /**
     * Computes the jittered exponential backoff delay for 1-indexed [attempt] (`1` is the wait
     * before the first retry).
     *
     * @throws IllegalArgumentException if [attempt] is less than `1`.
     */
    @JvmSynthetic
    internal fun computeDelay(
        attempt: Int,
        baseDelay: Duration,
        maxDelay: Duration,
        jitter: Double = DEFAULT_JITTER,
    ): Duration {
        require(attempt >= 1) { "attempt must be >= 1 (got $attempt)" }
        val scaledNanos = exponentialNanos(attempt, baseDelay, maxDelay)
        val jitteredNanos = applySymmetricJitter(scaledNanos, jitter)
        return Duration.ofNanos(jitteredNanos)
    }

    @JvmSynthetic
    internal fun exponentialNanos(
        attempt: Int,
        baseDelay: Duration,
        maxDelay: Duration,
    ): Long {
        val initialNanos = toNanosSaturating(baseDelay).toDouble()
        val scaled = initialNanos * DEFAULT_MULTIPLIER.pow(attempt - 1)
        val maxNanos = toNanosSaturating(maxDelay)
        return when {
            scaled.isNaN() || scaled < 0.0 -> 0L
            scaled.isInfinite() || scaled >= maxNanos.toDouble() -> maxNanos
            else -> scaled.toLong()
        }
    }

    @JvmSynthetic
    internal fun applySymmetricJitter(
        baseNanos: Long,
        jitter: Double,
    ): Long {
        if (jitter <= 0.0 || baseNanos <= 0L) {
            return baseNanos
        }
        val halfRange = baseNanos.toDouble() * (jitter / HALF)
        val origin = baseNanos.toDouble() - halfRange
        val bound = baseNanos.toDouble() + halfRange
        if (origin >= bound) {
            return baseNanos
        }
        val sampled = ThreadLocalRandom.current().nextDouble(origin, bound)
        return sampled.toLong().coerceAtLeast(0L)
    }

    @JvmSynthetic
    internal fun toNanosSaturating(duration: Duration): Long =
        try {
            duration.toNanos()
        } catch (_: ArithmeticException) {
            Long.MAX_VALUE
        }
}
