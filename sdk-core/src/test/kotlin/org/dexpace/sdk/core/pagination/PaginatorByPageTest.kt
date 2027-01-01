/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Status
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.StreamSupport
import kotlin.test.Test
import kotlin.test.assertEquals

class PaginatorByPageTest {
    private fun initialRequest(): Request =
        Request.builder()
            .url("https://api.example.com/items")
            .method(Method.GET)
            .build()

    private val extractor =
        CursorExtractor<String> { resp ->
            val body = resp.body.source().use { it.readUtf8() }
            val itemsLine = body.lineSequence().firstOrNull { it.startsWith("items=") } ?: "items="
            val cursorLine = body.lineSequence().firstOrNull { it.startsWith("cursor=") } ?: "cursor="
            val itemsRaw = itemsLine.removePrefix("items=")
            val cursorRaw = cursorLine.removePrefix("cursor=")
            val items = if (itemsRaw.isEmpty()) emptyList() else itemsRaw.split(",")
            CursorResult(items, cursorRaw.ifEmpty { null })
        }

    @Test
    fun `pages exposes one value page per HTTP exchange with its response already closed`() {
        val closes = AtomicInteger(0)
        val client = StubSender()
        client.on(
            "https://api.example.com/items",
        ) { req -> closeRecordingResponse(req, closes, "items=a,b\ncursor=abc") }
        client.on(
            "https://api.example.com/items?cursor=abc",
        ) { req -> closeRecordingResponse(req, closes, "items=c\ncursor=") }
        val paginator = Paginator(client, initialRequest(), CursorPaginationStrategy(extractor, "cursor"))

        val collectedItems = mutableListOf<List<String>>()
        val collectedStatuses = mutableListOf<Status>()
        var idx = 0
        for (p in paginator.pages()) {
            idx++
            // Each page's response is closed before the page is delivered to the caller.
            assertEquals(idx, closes.get(), "response must already be closed when Page $idx is delivered")
            collectedStatuses += p.status
            collectedItems += p.items
        }

        assertEquals(listOf(listOf("a", "b"), listOf("c")), collectedItems)
        assertEquals(listOf(Status.OK, Status.OK), collectedStatuses)
        assertEquals(2, client.callCount)
        assertEquals(2, closes.get())
    }

    @Test
    fun `StreamSupport over pages yields one page per HTTP exchange and closes each`() {
        val closes = AtomicInteger(0)
        val client = StubSender()
        client.on(
            "https://api.example.com/items",
        ) { req -> closeRecordingResponse(req, closes, "items=a,b\ncursor=abc") }
        client.on(
            "https://api.example.com/items?cursor=abc",
        ) { req -> closeRecordingResponse(req, closes, "items=c\ncursor=") }
        val paginator = Paginator(client, initialRequest(), CursorPaginationStrategy(extractor, "cursor"))

        val count = StreamSupport.stream(paginator.pages().spliterator(), false).count()

        assertEquals(2L, count)
        assertEquals(2, client.callCount)
        assertEquals(2, closes.get())
    }
}
