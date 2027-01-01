/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.config

import java.time.Duration
import java.time.Instant

/**
 * Source of wall-clock time, monotonic time, and interruptible sleeps.
 *
 * Injected into time-dependent components (retry back-off, bearer-token expiry, redirect
 * timing) so tests can drive time deterministically via `ManualClock` (in `sdk-plugin-testing`)
 * without `Thread.sleep` or `Instant.now()` calls.
 *
 * Production code uses [SYSTEM]; tests pass a fake.
 */
public interface Clock {
    /**
     * Returns the current wall-clock instant. May go backwards if the OS clock is adjusted.
     * For elapsed-time measurement, use [nanoTime] instead.
     */
    public fun now(): Instant

    /**
     * Returns a monotonically non-decreasing nanosecond counter suitable for measuring
     * elapsed durations. The absolute value is not meaningful — only deltas between calls
     * are.
     */
    public fun nanoTime(): Long

    /**
     * Blocks the current thread for at least [duration], as [nanoTime] measures it, so a wait
     * bounded by a deadline ends with that deadline passed (CFG-17). A zero duration is allowed and
     * may return immediately or yield. Honors `Thread.interrupt()` per Rank 22.
     *
     * Implementations honor sub-millisecond precision where the underlying platform allows
     * it (the [SYSTEM] implementation forwards the nanosecond remainder to `Thread.sleep`, and
     * sleeps again for any part of [duration] that `Thread.sleep` left).
     *
     * @throws IllegalArgumentException if [duration] is negative.
     * @throws InterruptedException if the calling thread is interrupted while sleeping.
     *         Per the SDK cancellation contract, implementations re-assert the thread's
     *         interrupt status via `Thread.currentThread().interrupt()` before propagating
     *         the exception so downstream handlers observe the interrupted state.
     */
    @Throws(InterruptedException::class)
    public fun sleep(duration: Duration)

    public companion object {
        /** Shared system clock backed by [Instant.now], [System.nanoTime], and [Thread.sleep]. */
        @JvmField
        public val SYSTEM: Clock = SystemClock()
    }
}

/** The longest single sleep, so a duration of any length is slept in parts that `toMillis` holds. */
@get:JvmSynthetic
internal val maxSleepSlice: Duration = Duration.ofDays(365)

private class SystemClock : Clock {
    override fun now(): Instant = Instant.now()

    override fun nanoTime(): Long = System.nanoTime()

    @Throws(InterruptedException::class)
    override fun sleep(duration: Duration) {
        require(!duration.isNegative) { "duration must be non-negative (got $duration)" }
        // `toMillis` truncates sub-millisecond precision, so the leftover nanos are forwarded too.
        // `Thread.sleep(millis, nanos)` on JDK 8 and 11 rounds them to a whole millisecond, so it
        // can return up to half a millisecond early (JDK 21 sleeps to the nanosecond): sleep again
        // for what is left on the monotonic clock, so the whole duration passes on every JDK, as a
        // wait that ends at a deadline needs (CALL-8, CFG-17). Each sleep is capped, as a duration
        // near `Long.MAX_VALUE` seconds overflows `toMillis`, and the first runs even for a zero
        // duration, so a pending interrupt still throws.
        val start = System.nanoTime()
        var left = duration
        try {
            do {
                val slice = left.coerceAtMost(maxSleepSlice)
                Thread.sleep(slice.toMillis(), slice.nano % NANOS_PER_MILLI)
                left = duration.minusNanos(System.nanoTime() - start)
            } while (!left.isZero && !left.isNegative)
        } catch (e: InterruptedException) {
            // Per the SDK cancellation contract: `Thread.sleep` clears the interrupt flag
            // when it throws; re-assert it so downstream handlers see the interrupted state.
            Thread.currentThread().interrupt()
            throw e
        }
    }

    private companion object {
        private const val NANOS_PER_MILLI = 1_000_000
    }
}
