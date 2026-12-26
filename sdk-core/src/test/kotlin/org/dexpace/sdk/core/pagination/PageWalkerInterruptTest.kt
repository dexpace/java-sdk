/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Unit tests for [PageWalker] interruption handling (XCUT-1). */
class PageWalkerInterruptTest {
    @BeforeTest
    fun setup() {
        installIoProvider()
    }

    private fun pageOf(vararg items: String): Page<String> {
        val req = Request.builder().method(Method.GET).url("https://api.example/items").build()
        return Page(textResponse(req, items.joinToString(",")), items.toList())
    }

    @Test
    fun `pre-interrupted thread fails before fetching first page with interrupt flag preserved`() {
        val fetches = AtomicInteger(0)
        val walker =
            PageWalker<String>(
                source = {
                    fetches.incrementAndGet()
                    pageOf("a")
                },
                maxPages = 10L,
            )
        Thread.currentThread().interrupt()
        try {
            val iter = walker.pages()
            assertFailsWith<InterruptedIOException> { iter.hasNext() }
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
            assertEquals(0, fetches.get(), "source must not be invoked when thread is already interrupted")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `interrupt between pages stops before fetching next page with interrupt flag preserved`() {
        val fetches = AtomicInteger(0)
        val walker =
            PageWalker<String>(
                source = {
                    val idx = fetches.incrementAndGet()
                    pageOf("item-$idx")
                },
                maxPages = 10L,
            )
        try {
            val iter = walker.items()
            assertTrue(iter.hasNext())
            assertEquals("item-1", iter.next())
            assertEquals(1, fetches.get())

            Thread.currentThread().interrupt()
            assertFailsWith<InterruptedIOException> { iter.hasNext() }
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
            assertEquals(1, fetches.get(), "source must not fetch page 2 after thread interrupt")
        } finally {
            Thread.interrupted()
        }
    }
}
