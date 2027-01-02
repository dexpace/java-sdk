/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Response-close coverage for the sync [Paginator]: parse-failure release, close-failure
 * conversion, eager close on early break, null strategy/extractor guards, and `canSend` failure.
 */
class PaginatorCloseTest {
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

    /** Two-page cursor stub whose page responses record their close count into [closes]. */
    private fun twoPageSender(closes: AtomicInteger): StubSender =
        StubSender()
            .on("https://api.example.com/items") { req ->
                closeRecordingResponse(req, closes, "items=a,b\ncursor=abc")
            }
            .on("https://api.example.com/items?cursor=abc") { req ->
                closeRecordingResponse(req, closes, "items=c\ncursor=")
            }

    @Test
    fun `sync strategy parse failure converts IOException to TransportException and closes the response`() {
        val closes = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req -> closeRecordingResponse(req, closes, "items=a,b") }
        val failing = PaginationStrategy<Page<String>> { _, _ -> throw IOException("parse exploded") }
        val paginator = Paginator(sender, initialRequest(), failing)

        val ex =
            assertFailsWith<TransportException> {
                paginator.iterator().hasNext()
            }
        val cause = assertIs<IOException>(ex.cause)
        assertEquals("parse exploded", cause.message)
        assertEquals(1, closes.get(), "response must be closed even when parse throws")
    }

    @Test
    fun `sync parse failure attaches a throwing close as suppressed on the underlying IOException`() {
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req -> closeFailingResponse(req, "items=a,b", "close exploded") }
        val failing = PaginationStrategy<Page<String>> { _, _ -> throw IOException("parse exploded") }
        val paginator = Paginator(sender, initialRequest(), failing)

        val ex =
            assertFailsWith<TransportException> {
                paginator.iterator().hasNext()
            }
        val cause = assertIs<IOException>(ex.cause)
        assertEquals("parse exploded", cause.message, "the parse failure must propagate, not the close failure")
        val suppressed = cause.suppressed.toList()
        assertEquals(1, suppressed.size, "the close failure must be attached as suppressed on the IOException cause")
        assertEquals("close exploded", suppressed.first().message)
    }

    @Test
    fun `sync failing close after successful parse fails the walk with TransportException`() {
        val sender =
            StubSender().on("https://api.example.com/items") { req ->
                closeFailingResponse(req, "items=a,b\ncursor=abc", "page close exploded")
            }
        val paginator = Paginator(sender, initialRequest(), CursorPaginationStrategy(extractor, "cursor"))

        val ex = assertFailsWith<TransportException> { paginator.pages().iterator().hasNext() }
        val cause = assertIs<IOException>(ex.cause)
        assertEquals("page close exploded", cause.message)
    }

    @Test
    fun `early break from pages loop leaves no connection held open`() {
        val closes = AtomicInteger(0)
        val sender = twoPageSender(closes)
        val paginator = Paginator(sender, initialRequest(), CursorPaginationStrategy(extractor, "cursor"))

        var seen = 0
        for (page in paginator.pages()) {
            assertEquals(listOf("a", "b"), page.items)
            assertEquals(1, closes.get(), "page 1 response must already be closed before page is yielded")
            if (++seen == 1) {
                break
            }
        }
        assertEquals(1, sender.callCount, "early break must not fetch page 2")
        assertEquals(1, closes.get(), "no connection may remain open after early break")
    }

    @Test
    fun `sync paginator closes the page response when a Java strategy returns null`() {
        val closes = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req -> closeRecordingResponse(req, closes, "items=a") }
        val ex =
            assertFailsWith<NullPointerException> {
                Paginator(sender, initialRequest(), NullReturningPaginationStrategy()).toList()
            }
        assertTrue(
            ex.message?.contains(NullReturningPaginationStrategy::class.java.name) == true,
            "NPE message must name the strategy class, was: ${ex.message}",
        )
        assertEquals(1, closes.get(), "response must be closed when a Java strategy returns null")
    }

    @Test
    fun `built-in strategies close the response when a Java extractor returns null`() {
        val strategies =
            listOf(
                LinkHeaderPaginationStrategy(NullReturningPaginationStrategy.nullItems()),
                PageNumberPaginationStrategy(NullReturningPaginationStrategy.nullItems()),
                CursorPaginationStrategy(NullReturningPaginationStrategy.nullCursorResult()),
            )
        for (strategy in strategies) {
            val closes = AtomicInteger(0)
            val sender = StubSender()
            sender.on("https://api.example.com/items") { req -> closeRecordingResponse(req, closes, "items=a") }
            assertFailsWith<NullPointerException> {
                Paginator(sender, initialRequest(), strategy).toList()
            }
            assertEquals(1, closes.get(), "response must be closed for ${strategy.javaClass.simpleName}")
        }
    }

    @Test
    fun `sync paginator closes the page response when pipeline transport canSend throws`() {
        val closes = AtomicInteger(0)
        val throwingTransport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response =
                    closeRecordingResponse(
                        request,
                        closes,
                        body = "items=a,b\ncursor=next",
                    )

                override fun canSend(url: URL): Boolean = error("canSend exploded")
            }
        val paginator =
            Paginator(
                sender = Sender.of(throwingTransport),
                initialRequest = initialRequest(),
                strategy = CursorPaginationStrategy(extractor, "cursor"),
            )

        val ex =
            assertFailsWith<IllegalStateException> {
                paginator.toList()
            }
        assertEquals("canSend exploded", ex.message)
        assertEquals(1, closes.get(), "response must be closed when transport canSend throws (PAGE-13)")
    }
}
