/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import org.dexpace.sdk.core.testing.withIoProvider
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Exercises [Io.provider], [Io.installProvider], and [withIoProvider] (CD-3, `SEAM-5`,
 * `IO-31`..`IO-33`, `IO-39`, #310).
 */
class IoTest {
    private var savedProvider: IoProvider? = null

    @BeforeTest
    fun saveProvider() {
        savedProvider = Io.swapProvider(null)
    }

    @AfterTest
    fun restoreProvider() {
        Io.swapProvider(savedProvider)
    }

    @Test
    fun `provider defaults to built-in JdkIoProvider when nothing is installed`() {
        assertSame(JdkIoProvider, Io.provider)
        val buffer = Io.provider.buffer()
        buffer.writeUtf8("built-in")
        assertEquals("built-in", buffer.readUtf8())
    }

    @Test
    fun `installProvider succeeds even after built-in provider was already handed out`() {
        assertSame(JdkIoProvider, Io.provider)
        val custom = object : IoProvider by JdkIoProvider {}
        Io.installProvider(custom)
        assertSame(custom, Io.provider)
    }

    @Test
    fun `installProvider is idempotent for the same instance`() {
        val custom = object : IoProvider by JdkIoProvider {}
        Io.installProvider(custom)
        Io.installProvider(custom)
        Io.installProvider(custom)
        assertSame(custom, Io.provider)
    }

    @Test
    fun `installProvider rejects a different provider when one is already installed`() {
        val first = object : IoProvider by JdkIoProvider {}
        val second = object : IoProvider by JdkIoProvider {}
        Io.installProvider(first)
        val thrown =
            assertFailsWith<IllegalStateException> {
                Io.installProvider(second)
            }
        assertTrue(thrown.message!!.contains("already installed"))
        assertTrue(thrown.message!!.contains("withIoProvider"))
        assertSame(first, Io.provider)
    }

    @Test
    fun `concurrent installProvider of two providers elects exactly one winner`() {
        val threadCount = minOf(4, Runtime.getRuntime().availableProcessors().coerceAtLeast(2))
        val workerCount = threadCount - 1
        val rounds = 4_000
        val pool = Executors.newFixedThreadPool(workerCount)
        try {
            val ready = AtomicInteger(0)
            val done = AtomicInteger(0)
            val aWins = AtomicInteger(0)
            val bWins = AtomicInteger(0)
            val failures = AtomicInteger(0)
            val unexpected = AtomicReference<Throwable?>(null)
            val currentA = AtomicReference<IoProvider>(JdkIoProvider)
            val currentB = AtomicReference<IoProvider>(JdkIoProvider)
            val startEpoch = AtomicInteger(0)

            fun tryInstall(
                idx: Int,
                providerA: IoProvider,
                providerB: IoProvider,
            ) {
                val candidate = if (idx % 2 == 0) providerA else providerB
                try {
                    Io.installProvider(candidate)
                    if (candidate === providerA) aWins.incrementAndGet() else bWins.incrementAndGet()
                } catch (_: IllegalStateException) {
                    failures.incrementAndGet()
                } catch (t: Throwable) {
                    unexpected.compareAndSet(null, t)
                }
            }

            val workers =
                (0 until workerCount).map { idx ->
                    pool.submit {
                        var seenEpoch = 0
                        while (true) {
                            ready.incrementAndGet()
                            while (startEpoch.get() == seenEpoch) {
                                // Busy-spin so worker threads stay on cores and collide within nanoseconds.
                            }
                            val epoch = startEpoch.get()
                            if (epoch < 0) return@submit
                            seenEpoch = epoch
                            tryInstall(idx, currentA.get(), currentB.get())
                            done.incrementAndGet()
                        }
                    }
                }

            try {
                for (round in 1..rounds) {
                    while (ready.get() < workerCount) Thread.yield()
                    ready.set(0)
                    done.set(0)
                    aWins.set(0)
                    bWins.set(0)
                    failures.set(0)
                    Io.swapProvider(null)
                    val providerA = object : IoProvider by JdkIoProvider {}
                    val providerB = object : IoProvider by JdkIoProvider {}
                    currentA.set(providerA)
                    currentB.set(providerB)
                    startEpoch.set(round)
                    tryInstall(workerCount, providerA, providerB)
                    while (done.get() < workerCount) Thread.yield()
                    unexpected.get()?.let {
                        throw AssertionError("Unexpected failure during installProvider race (round $round)", it)
                    }
                    assertSingleWinner(
                        round = round,
                        threadCount = threadCount,
                        providerA = providerA,
                        providerB = providerB,
                        aWins = aWins.get(),
                        bWins = bWins.get(),
                        failures = failures.get(),
                    )
                }
            } finally {
                startEpoch.set(-1)
                workers.forEach { it.get() }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun assertSingleWinner(
        round: Int,
        threadCount: Int,
        providerA: IoProvider,
        providerB: IoProvider,
        aWins: Int,
        bWins: Int,
        failures: Int,
    ) {
        val installed = Io.provider
        assertTrue(installed === providerA || installed === providerB)
        val aCount = (threadCount + 1) / 2
        val bCount = threadCount / 2
        if (installed === providerA) {
            assertEquals(aCount, aWins, "Round $round: all threads installing winner A must succeed")
            assertEquals(0, bWins, "Round $round: no thread installing loser B may succeed")
            assertEquals(bCount, failures, "Round $round: all threads installing loser B must fail")
        } else {
            assertEquals(0, aWins, "Round $round: no thread installing loser A may succeed")
            assertEquals(bCount, bWins, "Round $round: all threads installing winner B must succeed")
            assertEquals(aCount, failures, "Round $round: all threads installing loser A must fail")
        }
    }

    // ---- org.dexpace.sdk.core.testing.withIoProvider seam -------------------------

    @Test
    fun `withIoProvider scopes a temporary provider and restores previous on exit`() {
        val base = object : IoProvider by JdkIoProvider {}
        val scoped = object : IoProvider by JdkIoProvider {}
        Io.installProvider(base)
        withIoProvider(scoped) {
            assertSame(scoped, Io.provider)
        }
        assertSame(base, Io.provider)
    }

    @Test
    fun `withIoProvider restores previous provider when block throws`() {
        val scoped = object : IoProvider by JdkIoProvider {}
        assertFailsWith<IllegalStateException> {
            withIoProvider(scoped) {
                error("boom")
            }
        }
        assertSame(JdkIoProvider, Io.provider)
    }

    @Test
    fun `withIoProvider returns block result and supports nesting`() {
        val a = object : IoProvider by JdkIoProvider {}
        val b = object : IoProvider by JdkIoProvider {}
        val result =
            withIoProvider(a) {
                assertSame(a, Io.provider)
                withIoProvider(b) {
                    assertSame(b, Io.provider)
                    42
                }.also {
                    assertSame(a, Io.provider)
                }
            }
        assertEquals(42, result)
        assertSame(JdkIoProvider, Io.provider)
        assertNotNull(Io.provider)
    }
}
