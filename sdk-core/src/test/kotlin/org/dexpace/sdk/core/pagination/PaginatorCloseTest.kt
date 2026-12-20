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
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException
import java.io.UncheckedIOException
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Response-close coverage for the sync [Paginator] that the async mirror already has: the
 * parse-failure release branch, the page-level early-break release, and the stream short-circuit
 * regression (the held page is released when a short-circuited page stream is closed).
 */
class PaginatorCloseTest {
    @BeforeTest fun setup() = installIoProvider()

    private fun initialRequest(): Request =
        Request.builder()
            .url("https://api.example.com/items")
            .method(Method.GET)
            .build()

    private val extractor =
        CursorExtractor<String> { resp ->
            val body = checkNotNull(resp.body).source().use { it.readUtf8() }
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
    fun `sync strategy parse failure surfaces and still closes the response`() {
        val closes = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req -> closeRecordingResponse(req, closes, "items=a,b") }
        val failing = PaginationStrategy<String> { _, _ -> throw IOException("parse exploded") }
        val paginator = Paginator(sender, initialRequest(), failing)

        val ex =
            assertFailsWith<IOException> {
                paginator.iterateAll().iterator().hasNext()
            }
        assertEquals("parse exploded", ex.message)
        assertEquals(1, closes.get(), "response must be closed even when parse throws")
    }

    @Test
    fun `sync parse failure attaches a throwing close as suppressed and does not mask the parse error`() {
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req -> closeFailingResponse(req, "items=a,b", "close exploded") }
        val failing = PaginationStrategy<String> { _, _ -> throw IOException("parse exploded") }
        val paginator = Paginator(sender, initialRequest(), failing)

        val ex =
            assertFailsWith<IOException> {
                paginator.iterateAll().iterator().hasNext()
            }
        assertEquals("parse exploded", ex.message, "the parse failure must propagate, not the close failure")
        val suppressed = ex.suppressed.toList()
        assertEquals(1, suppressed.size, "the close failure must be attached as suppressed, not swallowed or masking")
        assertEquals("close exploded", suppressed.first().message)
    }

    @Test
    fun `byPage stream rethrows a failing page close as UncheckedIOException on stream close`() {
        val sender =
            StubSender().on("https://api.example.com/items") { req ->
                closeFailingResponse(req, "items=a,b\ncursor=abc", "held page close exploded")
            }
        val paginator = Paginator(sender, initialRequest(), CursorPaginationStrategy(extractor, "cursor"))

        val stream = paginator.byPage().stream()
        stream.findFirst() // pulls page 1, leaves it held open
        val ex = assertFailsWith<UncheckedIOException> { stream.close() }
        assertEquals("held page close exploded", ex.cause?.message, "the original IOException must be the cause")
    }

    @Test
    fun `byPage early break without use leaves one page open and close releases it`() {
        val closes = AtomicInteger(0)
        val paginator =
            Paginator(twoPageSender(closes), initialRequest(), CursorPaginationStrategy(extractor, "cursor"))

        val view = paginator.byPage()
        val pages = view.iterator()
        var advanced = 0
        while (pages.hasNext()) {
            pages.next()
            advanced++
            if (advanced == 2) {
                break // break while page 2 is still current/open
            }
        }
        assertEquals(1, closes.get(), "after breaking on page 2 only page 1 (advanced past) is closed")

        view.close()
        assertEquals(2, closes.get(), "close() must release the still-held page 2")

        view.close()
        assertEquals(2, closes.get(), "close() is idempotent — no double-close")
    }

    @Test
    fun `byPage hasNext probe without next still releases the prefetched page on close`() {
        val closes = AtomicInteger(0)
        val paginator =
            Paginator(twoPageSender(closes), initialRequest(), CursorPaginationStrategy(extractor, "cursor"))

        val view = paginator.byPage()
        val pages = view.iterator()

        assertTrue(pages.hasNext())
        assertEquals(0, closes.get(), "the probed page is still open — not yet closed")
        assertTrue(pages.hasNext())
        assertEquals(0, closes.get())

        view.close()
        assertEquals(1, closes.get(), "close() must release the page fetched by the abandoned hasNext() probe")

        view.close()
        assertEquals(1, closes.get(), "close() is idempotent — no double-close of the prefetched page")
    }

    @Test
    fun `byPage stream short-circuit releases the held page when the stream is closed`() {
        val closes = AtomicInteger(0)
        val paginator =
            Paginator(twoPageSender(closes), initialRequest(), CursorPaginationStrategy(extractor, "cursor"))

        val first: Page<String> =
            paginator.byPage().stream().use { pages ->
                pages.findFirst().orElseThrow { AssertionError("expected at least one page") }
            }

        assertEquals(listOf("a", "b"), first.items, "materialized items survive the page close")
        assertEquals(1, closes.get(), "closing the short-circuited stream must release the held page")
    }

    @Test
    fun `sync paginator closes the page response when a Java strategy returns null`() {
        val closes = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req -> closeRecordingResponse(req, closes, "items=a") }
        val ex =
            assertFailsWith<NullPointerException> {
                Paginator(sender, initialRequest(), NullReturningPaginationStrategy()).iterateAll().toList()
            }
        assertTrue(
            ex.message?.contains(NullReturningPaginationStrategy::class.java.name) == true,
            "NPE message must name the strategy class, was: ${ex.message}",
        )
        assertEquals(1, closes.get(), "response must be closed when a Java strategy returns null (#477)")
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
                Paginator(sender, initialRequest(), strategy).iterateAll().toList()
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
                paginator.iterateAll().toList()
            }
        assertEquals("canSend exploded", ex.message)
        assertEquals(1, closes.get(), "response must be closed when transport canSend throws (PAGE-13)")
    }
}
