/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.testing.ManualClock
import org.jetbrains.lincheck.Lincheck
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Timeout
import java.time.Duration
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PermitClockTest {
    @Test
    @Timeout(30)
    fun `steady load with cancellations and expectedWait probes sends full quota with exact spacing`() {
        val intervalNanos = Duration.ofMillis(10).toNanos()
        val permits = PermitClock(intervalNanos = intervalNanos, burst = 1)
        val clock = ManualClock()
        val maxWaitNanos = Duration.ofSeconds(10).toNanos()
        val targetTicks = 200
        val pending = ArrayList<Pair<Permit, Boolean>>() // (permit, willCancel)
        val sentDueTimes = ArrayList<Long>(targetTicks)
        var callerSeq = 0

        // Drive arrivals across 200 intervals: each tick brings 2 arrivals (so waiters queue up and
        // ~1 in 3 cancels before its permit falls due, returning its permit to PermitClock) while
        // every 10th caller first probes expectedWait ahead without mutating state (M43, M54).
        repeat(targetTicks) {
            val now = clock.nanoTime()
            val it = pending.iterator()
            while (it.hasNext()) {
                val (permit, willCancel) = it.next()
                if (willCancel && permit.due > now) {
                    permits.giveBack(permit, now)
                    it.remove()
                } else if (!willCancel && now >= permit.due) {
                    sentDueTimes.add(permit.due)
                    it.remove()
                }
            }
            repeat(2) {
                callerSeq += 1
                if (callerSeq % 10 == 0) {
                    val ahead = permits.expectedWait(now + intervalNanos)
                    assertTrue(ahead >= 0L, "expectedWait must be non-negative")
                }
                val permit = permits.reserve(now, maxWaitNanos)
                assertTrue(permit.isGranted, "permit must be granted under generous maxWait")
                val willCancel = callerSeq % 3 == 0 && permit.wait > intervalNanos
                if (permit.wait == 0L) {
                    sentDueTimes.add(permit.due)
                } else {
                    pending.add(permit to willCancel)
                }
            }
            clock.advance(Duration.ofNanos(intervalNanos))
        }
        // Return any remaining cancelling waiters at current time and replace them, then drain all due permits.
        val drainNow = clock.nanoTime()
        val drainIt = pending.iterator()
        while (drainIt.hasNext()) {
            val (permit, willCancel) = drainIt.next()
            if (willCancel) {
                permits.giveBack(permit, drainNow)
                drainIt.remove()
                val replacement = permits.reserve(drainNow, maxWaitNanos)
                assertTrue(replacement.isGranted)
                sentDueTimes.add(replacement.due)
            } else {
                sentDueTimes.add(permit.due)
                drainIt.remove()
            }
        }

        sentDueTimes.sort()
        assertTrue(sentDueTimes.size >= targetTicks, "must send at least full quota, sent=${sentDueTimes.size}")
        val distinct = HashSet<Long>(sentDueTimes.size)
        for (i in sentDueTimes.indices) {
            assertTrue(distinct.add(sentDueTimes[i]), "permit due=${sentDueTimes[i]} used twice")
            if (i > 0) {
                val gap = sentDueTimes[i] - sentDueTimes[i - 1]
                assertTrue(gap >= intervalNanos, "gap $gap < interval $intervalNanos at index $i")
            }
        }
        val expectedWindow = sentDueTimes.last() - sentDueTimes.first()
        val maxSlots = (expectedWindow / intervalNanos).toInt() + 1
        assertEquals(maxSlots, sentDueTimes.size, "every interval slot must be used without gaps from dropped returns")
    }

    @Test
    @Timeout(30)
    fun `expectedWait does not consume or drop returned permits and burst recovers after idle`() {
        val interval = 100L
        val permits = PermitClock(intervalNanos = interval, burst = 3)

        // Burst of 3 fires with zero wait at t=0.
        val p1 = permits.reserve(0L, 1_000L)
        val p2 = permits.reserve(0L, 1_000L)
        val p3 = permits.reserve(0L, 1_000L)
        val p4 = permits.reserve(0L, 1_000L)
        assertEquals(0L, p1.wait)
        assertEquals(0L, p2.wait)
        assertEquals(0L, p3.wait)
        assertEquals(100L, p4.wait)

        // Give back p4 (due=300) at t=50; probing expectedWait at t=1000 must NOT clear returned(300)!
        permits.giveBack(p4, 50L)
        assertEquals(0L, permits.expectedWait(1_000L))
        // Caller arriving at t=50 still reclaims p4's due=300 with wait=50 (not 150!).
        val reclaimed = permits.reserve(50L, 1_000L)
        assertTrue(reclaimed.isGranted)
        assertEquals(300L, reclaimed.due)
        assertEquals(50L, reclaimed.wait)

        // Refusal mutates nothing.
        val refused = permits.reserve(50L, 100L)
        assertFalse(refused.isGranted)
        assertEquals(150L, refused.wait)

        // After idle period past due + headStart, full burst of 3 is available again.
        val afterIdle1 = permits.reserve(10_000L, 0L)
        val afterIdle2 = permits.reserve(10_000L, 0L)
        val afterIdle3 = permits.reserve(10_000L, 0L)
        val afterIdle4 = permits.reserve(10_000L, 0L)
        assertTrue(afterIdle1.isGranted && afterIdle2.isGranted && afterIdle3.isGranted)
        assertFalse(afterIdle4.isGranted)
    }

    @Test
    @Tag("lincheck")
    fun `lincheck reserve against giveBack never issues a permit twice or drops a returned permit`() {
        val interval = 100L
        Lincheck.runConcurrentTest(invocations = 100) {
            val clock = PermitClock(intervalNanos = interval, burst = 1)
            val p0 = clock.reserve(0L, 1_000L)
            val p1 = clock.reserve(0L, 1_000L) // due = 100, wait = 100
            val p2 = clock.reserve(0L, 1_000L) // due = 200, wait = 200
            assertTrue(p0.isGranted && p1.isGranted && p2.isGranted)

            val takenByT2 = AtomicReference<Permit>()
            val t1 = Thread { clock.giveBack(p1, 50L) }
            val t2 = Thread { takenByT2.set(clock.reserve(50L, 1_000L)) }
            t1.start()
            t2.start()
            t1.join()
            t2.join()

            val g2 = checkNotNull(takenByT2.get())
            assertTrue(g2.isGranted)
            // After both threads finish, reserve once more: p1 (due=100) must be issued exactly once
            // among {g2, g3}, and no two granted due times may collide.
            val g3 = clock.reserve(50L, 1_000L)
            assertTrue(g3.isGranted)
            val all = listOf(p0.due, p2.due, g2.due, g3.due)
            assertEquals(all.size, all.toSet().size, "duplicate permit due times: $all")
            assertTrue(100L in all, "returned permit due=100 must be reclaimed: $all")
        }
    }
}
