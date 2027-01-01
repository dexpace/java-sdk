/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.request.withQueryParameter
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Core behaviour tests for [Paginator]: non-advancing cursor detection, resuming via [Paginator.pagesFrom],
 * one-shot body refusal, initial-request option inheritance, typed envelope pages, early-exit
 * connection release, `TransportException` exits, and `VirtualMachineError` promotion from `close`.
 */
class PaginatorTest {
    private val initialUrl = "https://api.example.com/items"

    private fun initialRequest(): Request = Request.get(initialUrl)

    private fun oneShotBody(): RequestBody =
        object : RequestBody() {
            override fun mediaType(): MediaType? = null

            override fun isReplayable(): Boolean = false

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8("payload")
            }
        }

    private class EnvelopePage(
        response: Response,
        val total: Int,
        items: List<String>,
        nextRequest: Request?,
    ) : Page<String>(response, items, nextRequest)

    // ---- Non-advancing cursor detection ----

    @Test
    fun `repeating cursor with empty items ends cleanly after one fetch`() {
        val calls = AtomicInteger(0)
        val sender =
            Sender { req, _ ->
                calls.incrementAndGet()
                textResponse(req, "empty")
            }
        val strategy =
            PaginationStrategy<Page<String>> { resp, init ->
                // Same cursor on an empty page -> same request as sent.
                Page(resp, emptyList(), init.withQueryParameter("cursor", "same"))
            }
        val start = initialRequest().withQueryParameter("cursor", "same")
        val paginator = Paginator(sender, start, strategy)

        assertEquals(emptyList(), paginator.toList())
        assertEquals(1, calls.get())
    }

    @Test
    fun `repeating cursor with items delivers the page first and fails on the next pull`() {
        val calls = AtomicInteger(0)
        val sender =
            Sender { req, _ ->
                calls.incrementAndGet()
                textResponse(req, "a,b")
            }
        val start = initialRequest().withQueryParameter("cursor", "stuck")
        val strategy =
            PaginationStrategy<Page<String>> { resp, init ->
                Page(resp, listOf("a", "b"), init.withQueryParameter("cursor", "stuck"))
            }
        val paginator = Paginator(sender, start, strategy)

        val pagesIter = paginator.pages().iterator()
        assertTrue(pagesIter.hasNext())
        val first = pagesIter.next()
        assertEquals(listOf("a", "b"), first.items)
        assertEquals(1, calls.get())

        val ex = assertFailsWith<TransportException> { pagesIter.hasNext() }
        assertFalse(ex.isRetryable, "stuck cursor must be non-retryable")
        assertFalse(ex.mayHaveReachedServer, "no second request was sent")
        val net = assertIs<NetworkException>(ex.cause)
        assertIs<ProtocolException>(net.cause)
        assertTrue(ex.message.orEmpty().contains("page 1"), "message must name page number: ${ex.message}")
        assertEquals(1, calls.get(), "failing on next pull must not send another request")
    }

    @Test
    fun `stopping immediately after a page that leads back succeeds without throwing`() {
        val calls = AtomicInteger(0)
        val sender =
            Sender { req, _ ->
                calls.incrementAndGet()
                textResponse(req, "a")
            }
        val start = initialRequest().withQueryParameter("cursor", "stuck")
        val strategy =
            PaginationStrategy<Page<String>> { resp, init ->
                Page(resp, listOf("a"), init.withQueryParameter("cursor", "stuck"))
            }
        val paginator = Paginator(sender, start, strategy)

        val received = mutableListOf<Page<String>>()
        for (page in paginator.pages()) {
            received.add(page)
            if (received.size == 1) {
                break
            }
        }
        assertEquals(1, received.size)
        assertEquals(listOf("a"), received.single().items)
        assertEquals(1, calls.get())
    }

    @Test
    fun `last page leading back to initialRequest delivers the page then fails on next pull`() {
        val calls = AtomicInteger(0)
        val sender =
            Sender { req, _ ->
                val n = calls.incrementAndGet()
                textResponse(req, "p$n")
            }
        val strategy =
            PaginationStrategy<Page<String>> { resp, init ->
                when (resp.request.url.query) {
                    null -> Page(resp, listOf("p1"), init.withQueryParameter("cursor", "c2"))
                    "cursor=c2" -> Page(resp, listOf("p2"), init) // leads back to initialRequest
                    else -> error("unexpected URL ${resp.request.url}")
                }
            }
        val paginator = Paginator(sender, initialRequest(), strategy)

        val iter = paginator.pages().iterator()
        assertEquals(listOf("p1"), iter.next().items)
        assertEquals(listOf("p2"), iter.next().items)
        val ex = assertFailsWith<TransportException> { iter.hasNext() }
        assertTrue(ex.message.orEmpty().contains("page 2"), "message must name page 2: ${ex.message}")
        assertFalse(ex.isRetryable)
        assertFalse(ex.mayHaveReachedServer)
        assertEquals(2, calls.get())
    }

    @Test
    fun `resumed walk at page 7 whose page 8 leads back to 7 delivers page 8 then fails on next pull`() {
        val calls = AtomicInteger(0)
        val sender =
            Sender { req, _ ->
                calls.incrementAndGet()
                textResponse(req, req.url.query.orEmpty())
            }
        val page7 = initialRequest().withQueryParameter("page", "7")
        val page8 = initialRequest().withQueryParameter("page", "8")
        val strategy =
            PaginationStrategy<Page<String>> { resp, _ ->
                when (resp.request.url.query) {
                    "page=7" -> Page(resp, listOf("seven"), page8)
                    "page=8" -> Page(resp, listOf("eight"), page7) // leads back to start (page 7)
                    else -> error("unexpected URL ${resp.request.url}")
                }
            }
        val paginator = Paginator(sender, initialRequest(), strategy)

        val iter = paginator.pagesFrom(page7).iterator()
        assertEquals(listOf("seven"), iter.next().items)
        assertEquals(listOf("eight"), iter.next().items)
        val ex = assertFailsWith<TransportException> { iter.hasNext() }
        assertTrue(ex.message.orEmpty().contains("page 2"), "message must name walk page count: ${ex.message}")
        assertFalse(ex.isRetryable)
        assertEquals(2, calls.get())
    }

    // ---- One-shot body refusal & pagesFrom validation ----

    @Test
    fun `constructor rejects initialRequest with one-shot body naming toReplayable`() {
        val req = Request.builder().method(Method.POST).url(initialUrl).body(oneShotBody()).build()
        val strategy = PaginationStrategy<Page<String>> { resp, _ -> Page(resp, emptyList(), null) }
        val ex =
            assertFailsWith<IllegalArgumentException> {
                Paginator(StubSender(), req, strategy)
            }
        assertTrue(
            ex.message.orEmpty().contains("toReplayable(maxBytes)"),
            "message must name toReplayable(maxBytes): ${ex.message}",
        )
    }

    private fun resumeAuthPaginator(
        apiKeyHeader: HttpHeaderName,
        seen: MutableList<Request>,
    ): Paginator<String, Page<String>> {
        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response {
                    seen.add(request)
                    return textResponse(request, "resumed")
                }

                override fun canSend(url: URL): Boolean = url.host != "blocked.example"
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(ApiKeyAuthenticator.header("apiKey", apiKeyHeader, "TOP_SECRET"))
                        .defaultSecurity(SecurityRequirement.of("apiKey"))
                        .build(),
                )
                .build()
        val strategy = PaginationStrategy<Page<String>> { resp, _ -> Page(resp, listOf("ok"), null) }
        return Paginator(pipeline, initialRequest(), strategy)
    }

    @Test
    fun `pagesFrom sanitizes foreign request and refuses non-http, canSend-rejected, and one-shot requests`() {
        val apiKeyHeader = HttpHeaderName.of("X-Api-Key")
        val seen = mutableListOf<Request>()
        val paginator = resumeAuthPaginator(apiKeyHeader, seen)

        // Foreign saved request: built-in secrets & userinfo stripped, pipeline Auth skips untrusted origin.
        val foreign =
            Request.builder()
                .method(Method.GET)
                .url("https://user:PASS@other.example/items?page=7")
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer SECRET")
                .addHeader(HttpHeaderName.COOKIE, "sid=SECRET")
                .addHeader(HttpHeaderName.ACCEPT, "application/json")
                .build()
        val pages = paginator.pagesFrom(foreign).toList()
        assertEquals(1, pages.size)
        val sent = seen.single()
        assertEquals("https://other.example/items?page=7", sent.url.toExternalForm())
        assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION))
        assertNull(sent.headers.get(HttpHeaderName.COOKIE))
        assertNull(sent.headers.get(apiKeyHeader), "pipeline Auth must not authenticate untrusted foreign origin")
        assertEquals("application/json", sent.headers.get(HttpHeaderName.ACCEPT))

        // Non-http(s) scheme refused synchronously with IllegalArgumentException (origin only, no secret path).
        val fileReq = Request.builder().method(Method.GET).url("file:///secret/bot-token/file").build()
        val fileEx = assertFailsWith<IllegalArgumentException> { paginator.pagesFrom(fileReq) }
        assertFalse(fileEx.message.orEmpty().contains("bot-token"), fileEx.message)

        // Transport canSend == false refused synchronously with IllegalArgumentException.
        val blockedReq = Request.get("https://blocked.example/bot-token/items?k=secret")
        val blockedEx = assertFailsWith<IllegalArgumentException> { paginator.pagesFrom(blockedReq) }
        assertFalse(blockedEx.message.orEmpty().contains("bot-token"), blockedEx.message)
        assertFalse(blockedEx.message.orEmpty().contains("secret"), blockedEx.message)

        // One-shot body refused synchronously naming toReplayable(maxBytes).
        val oneShotReq = Request.builder().method(Method.POST).url(initialUrl).body(oneShotBody()).build()
        val bodyEx = assertFailsWith<IllegalArgumentException> { paginator.pagesFrom(oneShotReq) }
        assertTrue(bodyEx.message.orEmpty().contains("toReplayable(maxBytes)"), bodyEx.message)
    }

    // ---- Initial request options carried onto every page ----

    private fun bareLinkAuthPaginator(
        attemptsByPath: MutableMap<String, Int>,
        keysByPath: MutableMap<String, MutableList<String?>>,
    ): Paginator<String, Page<String>> {
        val apiKeyHeader = HttpHeaderName.of("X-Api-Key")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val key = req.url.file
                attemptsByPath[key] = (attemptsByPath[key] ?: 0) + 1
                keysByPath.getOrPut(key) { mutableListOf() }.add(req.headers.get(apiKeyHeader))
                val status = if (key == "/items?page=3") Status.SERVICE_UNAVAILABLE else Status.OK
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(status)
                    .body(CloseCountingResponseBody.ofText(key))
                    .build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Retry.builder().maxRetries(3).build())
                .install(
                    Auth.builder()
                        .addAuthenticator(ApiKeyAuthenticator.header("apiKey", apiKeyHeader, "KEY-123"))
                        .build(),
                )
                .build()
        val initial =
            Request.builder()
                .method(Method.GET)
                .url(initialUrl)
                .options(
                    RequestOptions.builder()
                        .security(SecurityRequirement.of("apiKey"))
                        .maxRetries(0)
                        .build(),
                )
                .build()
        val bareLinkStrategy =
            PaginationStrategy<Page<String>> { resp, _ ->
                val next =
                    when (resp.request.url.query) {
                        null -> Request.get("$initialUrl?page=2")
                        "page=2" -> Request.get("$initialUrl?page=3")
                        else -> null
                    }
                Page(resp, listOf(resp.status.code.toString()), next)
            }
        return Paginator(pipeline, initial, bareLinkStrategy)
    }

    @Test
    fun `strategy building next request from bare link and pagesFrom both carry initial security and maxRetries 0`() {
        val attemptsByPath = mutableMapOf<String, Int>()
        val keysByPath = mutableMapOf<String, MutableList<String?>>()
        val paginator = bareLinkAuthPaginator(attemptsByPath, keysByPath)

        val pages = paginator.pages().toList()
        assertEquals(listOf(Status.OK, Status.OK, Status.SERVICE_UNAVAILABLE), pages.map { it.status })
        assertEquals(1, attemptsByPath["/items?page=3"], "maxRetries(0) from initialRequest must apply on page 3")
        assertEquals(listOf<String?>("KEY-123"), keysByPath["/items"].orEmpty())
        assertEquals(listOf<String?>("KEY-123"), keysByPath["/items?page=2"].orEmpty())
        assertEquals(listOf<String?>("KEY-123"), keysByPath["/items?page=3"].orEmpty())

        // Resuming from a bare saved Request (RequestOptions.EMPTY) also inherits initial security & maxRetries(0).
        attemptsByPath.clear()
        keysByPath.clear()
        val resumed = paginator.pagesFrom(Request.get("$initialUrl?page=3")).toList()
        assertEquals(listOf(Status.SERVICE_UNAVAILABLE), resumed.map { it.status })
        assertEquals(1, attemptsByPath["/items?page=3"], "maxRetries(0) must apply to pagesFrom saved request")
        assertEquals(listOf<String?>("KEY-123"), keysByPath["/items?page=3"].orEmpty())
    }

    // ---- Typed envelope subclass ----

    @Test
    fun `paginator supports typed Page subclasses for API envelopes`() {
        val sender =
            StubSender()
                .on(initialUrl) { req -> textResponse(req, "a,b") }
                .on("$initialUrl?page=2") { req -> textResponse(req, "c") }
        val strategy =
            PaginationStrategy<EnvelopePage> { resp, init ->
                val items = resp.body.string().split(",")
                val next = if (resp.request.url.query == null) init.withQueryParameter("page", "2") else null
                EnvelopePage(resp, total = 3, items = items, nextRequest = next)
            }
        val paginator: Paginator<String, EnvelopePage> = Paginator(sender, initialRequest(), strategy)

        val pages: List<EnvelopePage> = paginator.pages().toList()
        assertEquals(listOf(3, 3), pages.map { it.total })
        assertEquals(listOf(listOf("a", "b"), listOf("c")), pages.map { it.items })
        assertEquals(listOf("a", "b", "c"), paginator.toList())
    }

    // ---- Failing send, failing body, and VME from close after parse failure ----

    @Test
    fun `failing send and failing response body surface as TransportException`() {
        val failingSendPipeline =
            HttpPipeline.builder(
                HttpTransport { _, _ ->
                    throw NetworkException(
                        "connection refused",
                        ConnectException("connection refused"),
                        isRetryable = true,
                        mayHaveReachedServer = false,
                    )
                },
            )
                .remove(Retry.ID)
                .build()
        val strategy = PaginationStrategy<Page<String>> { resp, _ -> Page(resp, listOf(resp.body.string()), null) }
        val sendEx =
            assertFailsWith<TransportException> {
                Paginator(failingSendPipeline, initialRequest(), strategy).toList()
            }
        assertFalse(sendEx.mayHaveReachedServer)
        val netCause = assertIs<NetworkException>(sendEx.cause)
        assertIs<ConnectException>(netCause.cause)

        val failingBodySender =
            Sender { req, _ ->
                val badBody =
                    object : ResponseBody() {
                        override fun mediaType(): MediaType? = null

                        override fun contentLength(): Long = -1L

                        override fun source(): BufferedSource = throw IOException("stream broken")

                        override fun close() = Unit
                    }
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .body(badBody)
                    .build()
            }
        val bodyEx =
            assertFailsWith<TransportException> {
                Paginator(failingBodySender, initialRequest(), strategy).toList()
            }
        val ioCause = assertIs<IOException>(bodyEx.cause)
        assertEquals("stream broken", ioCause.message)
    }

    @Test
    fun `VirtualMachineError from close after parse failure is promoted instead of suppressed`() {
        val parseErr = IOException("parse failed")
        val closeOom = OutOfMemoryError("close oom")
        val sender =
            Sender { req, _ ->
                val body =
                    CloseCountingResponseBody.ofText("x", type = null) {
                        throw closeOom
                    }
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .body(body)
                    .build()
            }
        val strategy = PaginationStrategy<Page<String>> { _, _ -> throw parseErr }
        val paginator = Paginator(sender, initialRequest(), strategy)

        val thrown = assertFailsWith<OutOfMemoryError> { paginator.pages().toList() }
        assertSame(closeOom, thrown)
        assertTrue(thrown.suppressed.any { it === parseErr }, "parse failure must hang as suppressed on VME")
    }
}
