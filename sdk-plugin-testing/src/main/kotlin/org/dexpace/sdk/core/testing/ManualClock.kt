/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.config.Clock
import java.time.Duration
import java.time.Instant
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe test [Clock] that advances time only when [advance], [sleep], or a coupled
 * [ManualScheduler] advances it.
 *
 * Replaces real `Thread.sleep` in tests of time-dependent code (retry back-off, token expiry,
 * deadlines). Safe to share across executor threads during async pipeline tests.
 */
public class ManualClock
    @JvmOverloads
    public constructor(
        initial: Instant = Instant.EPOCH,
    ) : Clock {
        private val lock = ReentrantLock()
        private val start: Instant = initial
        private var currentInstant: Instant = initial
        private val readCounter = AtomicLong(0L)

        /** The current wall-clock instant returned by [now]. */
        public var current: Instant
            get() = lock.withLock { currentInstant }
            set(value) {
                lock.withLock { currentInstant = value }
            }

        /** Total number of calls to [now] or [nanoTime]. Useful for asserting zero clock reads (PIPE-56). */
        public val readCount: Long
            get() = readCounter.get()

        override fun now(): Instant {
            readCounter.incrementAndGet()
            return lock.withLock { currentInstant }
        }

        /**
         * Returns the number of nanoseconds elapsed between the clock's construction-time
         * instant and the present [current]. Monotonically non-decreasing while [advance]
         * and [sleep] only move [current] forward.
         */
        override fun nanoTime(): Long {
            readCounter.incrementAndGet()
            return lock.withLock { Duration.between(start, currentInstant).toNanos() }
        }

        /**
         * Advances [current] by [duration] without blocking the calling thread. Rejects negative
         * durations and respects a pre-set interrupt flag to match [Clock.SYSTEM] semantics.
         */
        override fun sleep(duration: Duration) {
            require(!duration.isNegative) { "duration must be non-negative (got $duration)" }
            if (Thread.interrupted()) {
                Thread.currentThread().interrupt()
                throw InterruptedException("ManualClock.sleep interrupted")
            }
            lock.withLock {
                currentInstant = currentInstant.plus(duration)
            }
        }

        /**
         * Advances [current] by [duration]. Helper for tests that want to move time forward
         * without expressing it as a "sleep". Rejects negative durations.
         */
        public fun advance(duration: Duration) {
            require(!duration.isNegative) { "duration must be non-negative (got $duration)" }
            lock.withLock {
                currentInstant = currentInstant.plus(duration)
            }
        }

        /** Advances [current] so [nanoTime] reaches at least [targetMonotonicNanos]. */
        @JvmSynthetic
        internal fun advanceMonotonicTo(targetMonotonicNanos: Long) {
            lock.withLock {
                val nowNanos = Duration.between(start, currentInstant).toNanos()
                if (targetMonotonicNanos > nowNanos) {
                    currentInstant = currentInstant.plusNanos(targetMonotonicNanos - nowNanos)
                }
            }
        }
    }
