/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PaginatorCapTest {
    private fun initialRequest(): Request =
        Request.builder()
            .url("https://api.example.com/loop")
            .method(Method.GET)
            .build()

    private val itemsExtractor =
        ItemsExtractor<String> { resp ->
            val body = resp.body.source().use { it.readUtf8() }
            if (body.isEmpty()) emptyList() else body.split(",")
        }

    /**
     * A server that emits an ever-advancing `rel="next"` cursor (`?page=2`, `?page=3`, …).
     * [Paginator.maxPages] must stop the walk after exactly [maxPages] fetches.
     */
    private fun advancingSender(calls: AtomicInteger): Sender =
        Sender { req, _ ->
            val page = calls.incrementAndGet()
            textResponse(
                req,
                "item-$page",
                extraHeaders = mapOf("Link" to "<https://api.example.com/loop?page=${page + 1}>; rel=\"next\""),
            )
        }

    @Test
    fun `maxPages caps a server with an advancing cursor`() {
        val calls = AtomicInteger(0)
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(advancingSender(calls), initialRequest(), strategy, maxPages = 3L)

        assertEquals(listOf("item-1", "item-2", "item-3"), paginator.toList())
        assertEquals(3, calls.get())
    }

    @Test
    fun `maxPages of one fetches only the first page`() {
        val calls = AtomicInteger(0)
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(advancingSender(calls), initialRequest(), strategy, maxPages = 1L)

        assertEquals(listOf("item-1"), paginator.toList())
        assertEquals(1, calls.get())
    }

    @Test
    fun `default maxPages does not interfere with a normally-terminating stream`() {
        val client = StubSender()
        client.on("https://api.example.com/loop") { req ->
            textResponse(
                req,
                "a,b",
                extraHeaders =
                    mapOf("Link" to "<https://api.example.com/loop?page=2>; rel=\"next\""),
            )
        }
        client.on("https://api.example.com/loop?page=2") { req ->
            textResponse(req, "c")
        }
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)

        assertEquals(listOf("a", "b", "c"), paginator.toList())
        assertEquals(2, client.callCount)
    }

    @Test
    fun `non-positive maxPages is rejected`() {
        val client = StubSender()
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        assertFailsWith<IllegalArgumentException> {
            Paginator(client, initialRequest(), strategy, maxPages = 0L)
        }
    }
}
