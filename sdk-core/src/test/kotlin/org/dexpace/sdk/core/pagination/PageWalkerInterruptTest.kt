/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.withQueryParameter
import java.io.InterruptedIOException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Interruption handling on [Paginator] (blocking) vs [AsyncPaginator] (non-blocking).
 *
 * A blocking [Paginator] checks `Thread.currentThread().isInterrupted` before each page fetch
 * (even over a bare non-pipeline [Sender]) and fails with [CallCancelledException] while keeping
 * the interrupt flag set. An [AsyncPaginator] never checks the worker thread's interrupt flag so a
 * stray flag on a pool thread does not abort an unrelated walk (RETRY-47).
 */
class PageWalkerInterruptTest {
    private val initial = Request.builder().method(Method.GET).url("https://api.example/items").build()

    private fun twoPageStrategy(counter: AtomicInteger): PaginationStrategy<Page<String>> =
        PaginationStrategy { response, init ->
            val page = counter.incrementAndGet()
            val next = if (page < 3) init.withQueryParameter("page", (page + 1).toString()) else null
            Page(response, listOf("item-$page"), next)
        }

    @Test
    fun `pre-interrupted thread fails before fetching first page over non-pipeline Sender with flag preserved`() {
        val fetches = AtomicInteger(0)
        val bareSender =
            Sender { req, _ ->
                fetches.incrementAndGet()
                textResponse(req, "a")
            }
        val paginator = Paginator(bareSender, initial, twoPageStrategy(AtomicInteger(0)))
        Thread.currentThread().interrupt()
        try {
            val iter = paginator.pages().iterator()
            val ex = assertFailsWith<CallCancelledException> { iter.hasNext() }
            assertIs<InterruptedIOException>(ex.cause)
            assertFalse(ex.mayHaveReachedServer)
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
            assertEquals(0, fetches.get(), "sender must not be invoked when thread is already interrupted")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `interrupt between pages stops before fetching next page over non-pipeline Sender with flag preserved`() {
        val fetches = AtomicInteger(0)
        val bareSender =
            Sender { req, _ ->
                fetches.incrementAndGet()
                textResponse(req, "a")
            }
        val paginator = Paginator(bareSender, initial, twoPageStrategy(AtomicInteger(0)))
        try {
            val iter = paginator.iterator()
            assertTrue(iter.hasNext())
            assertEquals("item-1", iter.next())
            assertEquals(1, fetches.get())

            Thread.currentThread().interrupt()
            val ex = assertFailsWith<CallCancelledException> { iter.hasNext() }
            assertIs<InterruptedIOException>(ex.cause)
            assertFalse(ex.mayHaveReachedServer)
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
            assertEquals(1, fetches.get(), "sender must not fetch page 2 after thread interrupt")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `async walk continues when its pool thread carries a stray interrupt flag`() {
        val pool = Executors.newSingleThreadExecutor()
        val interruptedPool =
            Executor { task ->
                pool.execute {
                    Thread.currentThread().interrupt()
                    try {
                        task.run()
                    } finally {
                        Thread.interrupted()
                    }
                }
            }
        try {
            val fetches = AtomicInteger(0)
            val interruptedPages = AtomicInteger(0)
            val bareSender =
                Sender { req, _ ->
                    fetches.incrementAndGet()
                    textResponse(req, "ok")
                }
            val pageCounter = AtomicInteger(0)
            val strategy =
                PaginationStrategy<Page<String>> { response, init ->
                    assertTrue(
                        Thread.currentThread().isInterrupted,
                        "walk task must execute while the worker thread carries a stray interrupt flag",
                    )
                    interruptedPages.incrementAndGet()
                    val page = pageCounter.incrementAndGet()
                    val next = if (page < 3) init.withQueryParameter("page", (page + 1).toString()) else null
                    Page(response, listOf("item-$page"), next)
                }
            val paginator = AsyncPaginator(bareSender, initial, strategy, executor = interruptedPool)
            val items = paginator.collectAllAsync().get(5, TimeUnit.SECONDS)

            assertEquals(listOf("item-1", "item-2", "item-3"), items)
            assertEquals(3, fetches.get())
            assertEquals(3, interruptedPages.get())
        } finally {
            pool.shutdownNow()
        }
    }
}
