/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import io.netty.util.concurrent.EventExecutorGroup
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
import org.dexpace.sdk.core.http.pipeline.Position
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
import org.dexpace.sdk.core.instrumentation.ContextScope
import org.dexpace.sdk.core.instrumentation.ContextSnapshot
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.withMdcAdapter
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import java.io.IOException
import java.net.ProtocolException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unit and concurrency tests for [AsyncPaginator] over [Sender] (SD-84, PAGE-25..37, OBS-24,
 * ASYNC-8).
 */
class AsyncPaginatorTest {
    private val itemsExtractor =
        ItemsExtractor<String> { resp ->
            val body = checkNotNull(resp.body).source().use { it.readUtf8() }
            if (body.isEmpty()) emptyList() else body.split(",")
        }

    private fun initialRequest(): Request =
        Request.builder()
            .url("https://api.example.com/items")
            .method(Method.GET)
            .build()

    private fun strategy(): LinkHeaderPaginationStrategy<String> = LinkHeaderPaginationStrategy(itemsExtractor)

    private fun asyncSender(
        defaultExecutor: Executor? = Executor(Runnable::run),
        handler: (Request) -> CompletableFuture<Response>,
    ): Sender =
        object : Sender {
            override fun executor(): Executor? = defaultExecutor

            override fun send(
                request: Request,
                options: RequestOptions,
            ): Response = error("AsyncPaginator must call sendAsync")

            override fun sendAsync(
                request: Request,
                options: RequestOptions,
                executor: Executor,
            ): CompletableFuture<Response> = handler(request)
        }

    private fun threePageSender(completionExecutor: Executor? = null): StubSender {
        val sender = StubSender(completionExecutor = completionExecutor)
        sender.on("https://api.example.com/items") { req ->
            textResponse(
                req,
                "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=2") { req ->
            textResponse(
                req,
                "c,d",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=3>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=3") { req ->
            textResponse(req, "e")
        }
        return sender
    }

    private fun manyPageSender(pageCount: Int): StubSender {
        val sender = StubSender()
        for (page in 0 until pageCount) {
            val url =
                if (page == 0) {
                    "https://api.example.com/items"
                } else {
                    "https://api.example.com/items?page=$page"
                }
            val isLast = page == pageCount - 1
            sender.on(url) { req ->
                if (isLast) {
                    textResponse(req, "p$page")
                } else {
                    textResponse(
                        req,
                        "p$page",
                        extraHeaders =
                            mapOf("Link" to "<https://api.example.com/items?page=${page + 1}>; rel=\"next\""),
                    )
                }
            }
        }
        return sender
    }

    @Test
    fun `collectAllAsync walks every page synchronously-completed`() {
        val sender = threePageSender()
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val items = paginator.collectAllAsync().get(5, TimeUnit.SECONDS)

        assertEquals(listOf("a", "b", "c", "d", "e"), items)
        assertEquals(3, sender.callCount)
        assertEquals(
            listOf(
                "https://api.example.com/items",
                "https://api.example.com/items?page=2",
                "https://api.example.com/items?page=3",
            ),
            sender.receivedUrls,
        )
    }

    @Test
    fun `forEachAsync visits each item in order`() {
        val sender = threePageSender()
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val seen = ArrayList<String>()
        paginator.forEachAsync { seen.add(it) }.get(5, TimeUnit.SECONDS)

        assertEquals(listOf("a", "b", "c", "d", "e"), seen)
    }

    @Test
    fun `walk completes when pages complete on a background executor`() {
        val executor = Executors.newFixedThreadPool(2)
        try {
            val sender = threePageSender(completionExecutor = executor)
            val paginator = AsyncPaginator(sender, initialRequest(), strategy())

            val items = paginator.collectAllAsync().get(5, TimeUnit.SECONDS)

            assertEquals(listOf("a", "b", "c", "d", "e"), items)
            assertEquals(3, sender.callCount)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `maxPages caps a server with an advancing cursor`() {
        val calls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                val page = calls.incrementAndGet()
                CompletableFuture.completedFuture(
                    textResponse(
                        req,
                        "x-$page",
                        extraHeaders =
                            mapOf("Link" to "<https://api.example.com/items?page=${page + 1}>; rel=\"next\""),
                    ),
                )
            }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy(), maxPages = 3L)

        val items = paginator.collectAllAsync().get(5, TimeUnit.SECONDS)

        assertEquals(listOf("x-1", "x-2", "x-3"), items)
        assertEquals(3, calls.get())
    }

    @Test
    fun `maxPages of one fetches only the first page`() {
        val calls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                val page = calls.incrementAndGet()
                CompletableFuture.completedFuture(
                    textResponse(
                        req,
                        "only",
                        extraHeaders =
                            mapOf("Link" to "<https://api.example.com/items?page=${page + 1}>; rel=\"next\""),
                    ),
                )
            }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy(), maxPages = 1L)

        assertEquals(listOf("only"), paginator.collectAllAsync().get(5, TimeUnit.SECONDS))
        assertEquals(1, calls.get())
    }

    @Test
    fun `non-positive maxPages is rejected`() {
        val sender = StubSender()
        assertFailsWith<IllegalArgumentException> {
            AsyncPaginator(sender, initialRequest(), strategy(), maxPages = 0L)
        }
    }

    @Test
    fun `starting a walk with neither paginator nor sender executor fails synchronously and sends nothing`() {
        val calls = AtomicInteger(0)
        val noExecSender =
            Sender { req, _ ->
                calls.incrementAndGet()
                textResponse(req, "a")
            }
        val paginator = AsyncPaginator(noExecSender, initialRequest(), strategy())

        assertFailsWith<IllegalStateException> { paginator.forEachAsync { } }
        assertFailsWith<IllegalStateException> { paginator.collectAllAsync() }
        assertFailsWith<IllegalStateException> { paginator.forEachPageAsync { } }
        assertEquals(0, calls.get(), "no HTTP exchange may be dispatched when no executor is configured")
    }

    @Test
    fun `walk uses sender executor when paginator executor is null`() {
        val senderPool = Executors.newSingleThreadExecutor { r -> Thread(r, "sender-exec") }
        try {
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    if (req.url.query == null) {
                        textResponse(
                            req,
                            "a,b",
                            extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
                        )
                    } else {
                        textResponse(req, "c")
                    }
                }
            val pipeline = HttpPipeline.builder(transport).executor(senderPool).build()
            val paginator = AsyncPaginator(pipeline, initialRequest(), strategy())

            val threads = ConcurrentHashMap.newKeySet<String>()
            val seen = ArrayList<String>()
            paginator
                .forEachAsync { item ->
                    threads.add(Thread.currentThread().name)
                    seen.add(item)
                }.get(5, TimeUnit.SECONDS)

            assertEquals(listOf("a", "b", "c"), seen)
            assertEquals(setOf("sender-exec"), threads, "walk and consumer must run on sender's executor")
        } finally {
            senderPool.shutdownNow()
        }
    }

    @Test
    fun `transport failure completes the result future exceptionally with the original cause`() {
        val sender = StubSender()
        sender.on("https://api.example.com/items") { error("boom from transport") }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.collectAllAsync().get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is IllegalStateException, "cause was ${ex.cause}")
        assertEquals("boom from transport", ex.cause?.message)
    }

    @Test
    fun `strategy parse failure surfaces as TransportException and still closes the response`() {
        val closed = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            countingResponse(req, "a,b", closed)
        }
        val failing = PaginationStrategy<Page<String>> { _, _ -> throw IOException("parse exploded") }
        val paginator = AsyncPaginator(sender, initialRequest(), failing)

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.collectAllAsync().get(5, TimeUnit.SECONDS)
            }
        val transport = assertIs<TransportException>(ex.cause, "cause was ${ex.cause}")
        assertIs<IOException>(transport.cause)
        assertEquals("parse exploded", transport.cause?.message)
        assertEquals(1, closed.get(), "response must be closed even when parse throws")
    }

    @Test
    fun `async paginator closes the page response when a Java strategy returns null`() {
        val closed = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            closeRecordingResponse(req, closed, "items=a")
        }
        val paginator = AsyncPaginator(sender, initialRequest(), NullReturningPaginationStrategy())

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.collectAllAsync().get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is NullPointerException, "cause was ${ex.cause}")
        assertTrue(
            ex.cause?.message?.contains(NullReturningPaginationStrategy::class.java.name) == true,
            "NPE message must name the strategy class, was: ${ex.cause?.message}",
        )
        assertEquals(1, closed.get(), "response must be closed when a Java strategy returns null (#477)")
    }

    @Test
    fun `consumer throwing aborts the walk, closes the page, and surfaces the exception`() {
        val page1Closes = AtomicInteger(0)
        val page2Closes = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            closeRecordingResponse(
                req,
                page1Closes,
                body = "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=2") { req ->
            closeRecordingResponse(
                req,
                page2Closes,
                body = "c,d",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=3>; rel=\"next\""),
            )
        }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val ex =
            assertFailsWith<ExecutionException> {
                paginator
                    .forEachAsync { item ->
                        if (item == "c") {
                            error("stop at c")
                        }
                    }.get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is IllegalStateException, "cause was ${ex.cause}")
        assertEquals("stop at c", ex.cause?.message)
        assertEquals(2, sender.callCount)
        assertEquals(1, page1Closes.get(), "page 1 response must be closed once")
        assertEquals(1, page2Closes.get(), "page 2 response must be closed once when forEachAsync consumer throws")
    }

    @Test
    fun `forEachPageAsync consumer throwing closes the page response once and stops the walk`() {
        val closes = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            closeRecordingResponse(
                req,
                closes,
                body = "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val ex =
            assertFailsWith<ExecutionException> {
                paginator
                    .forEachPageAsync { error("stop on page 1") }
                    .get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is IllegalStateException, "cause was ${ex.cause}")
        assertEquals("stop on page 1", ex.cause?.message)
        assertEquals(1, sender.callCount, "no subsequent page may be fetched after consumer throws")
        assertEquals(1, closes.get(), "page response must be closed once when forEachPageAsync consumer throws")
    }

    @Test
    fun `each response is closed exactly once after parsing`() {
        val closes = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            countingResponse(
                req,
                "a",
                closes,
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=2") { req ->
            countingResponse(req, "b", closes)
        }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        assertEquals(listOf("a", "b"), paginator.collectAllAsync().get(5, TimeUnit.SECONDS))
        assertEquals(2, closes.get(), "both responses must be closed")
    }

    @Test
    fun `empty terminal page yields no extra items and stops`() {
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            textResponse(
                req,
                "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=2") { req -> textResponse(req, "") }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        assertEquals(listOf("a", "b"), paginator.collectAllAsync().get(5, TimeUnit.SECONDS))
        assertEquals(2, sender.callCount)
    }

    @Test
    fun `deep run of 10_000 synchronously-completed pages stays stack-safe`() {
        val pageCount = 10_000
        val sender = manyPageSender(pageCount)
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val items = paginator.collectAllAsync().get(30, TimeUnit.SECONDS)
        assertEquals(pageCount, items.size)
        assertEquals("p0", items.first())
        assertEquals("p${pageCount - 1}", items.last())
    }

    @Test
    fun `collectAllAsync wrapper rethrows as CompletionException on join`() {
        val sender = StubSender()
        sender.on("https://api.example.com/items") { error("kaboom") }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val future = paginator.collectAllAsync()
        assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertFailsWith<CompletionException> { future.join() }
    }

    @Test
    fun `cancelling the result future aborts the in-flight exchange and stops the walk`() {
        val sendFuture = CompletableFuture<Response>()
        val callCount = AtomicInteger(0)
        val sender =
            asyncSender {
                callCount.incrementAndGet()
                sendFuture
            }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val result = paginator.forEachAsync { }
        assertFalse(result.isDone, "walk should be suspended on the in-flight page")

        result.cancel(true)

        assertTrue(sendFuture.isCancelled, "in-flight sendAsync future must be cancelled")
        assertTrue(result.isCancelled)
        assertEquals(1, callCount.get(), "no further pages fetched after cancellation")
    }

    @Test
    fun `cancelling collectAllAsync aborts the in-flight page and fetches no further pages`() {
        // #237: collectAllAsync must return the walk's own future directly, not a derived
        // thenApply wrapper whose cancellation never reaches the walk.
        val page1Future = CompletableFuture<Response>()
        val page2Calls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                if (req.url.toString() == "https://api.example.com/items") {
                    page1Future
                } else {
                    page2Calls.incrementAndGet()
                    CompletableFuture.completedFuture(textResponse(req, "c,d"))
                }
            }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val result = paginator.collectAllAsync()
        assertFalse(result.isDone, "walk must be suspended on page 1")

        result.cancel(true)

        assertTrue(page1Future.isCancelled, "cancelling collectAllAsync must cancel page 1's sendAsync future (#237)")
        assertTrue(result.isCancelled)
        assertEquals(0, page2Calls.get(), "page 2 must never be requested after collectAllAsync cancel (#237)")
    }

    @Test
    fun `late page response arriving after collectAllAsync cancel is closed and fetches no page 2`() {
        // PAGE-33 + #237: if an already-dispatched sendAsync future ignores cancel and still
        // completes with a Response, the paginator must close and discard it without fetching page 2.
        val lateFuture =
            object : CompletableFuture<Response>() {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false
            }
        val page1Closes = AtomicInteger(0)
        val page2Calls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                if (req.url.toString() == "https://api.example.com/items") {
                    lateFuture
                } else {
                    page2Calls.incrementAndGet()
                    CompletableFuture.completedFuture(textResponse(req, "c,d"))
                }
            }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val result = paginator.collectAllAsync()
        result.cancel(true)

        lateFuture.complete(
            closeRecordingResponse(
                initialRequest(),
                page1Closes,
                body = "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            ),
        )

        assertEquals(1, page1Closes.get(), "late response after cancel must be closed and discarded (PAGE-33)")
        assertEquals(0, page2Calls.get(), "page 2 must not be fetched after cancel (#237)")
    }

    @Test
    fun `completing the result during the walk stops it before the next fetch`() {
        val page1 = CompletableFuture<Response>()
        val page2Calls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                if (req.url.toString() == "https://api.example.com/items") {
                    page1
                } else {
                    page2Calls.incrementAndGet()
                    CompletableFuture.completedFuture(textResponse(req, "c,d"))
                }
            }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val resultRef = AtomicReference<CompletableFuture<Void>>()
        val seen = ArrayList<String>()
        val result =
            paginator.forEachAsync { item ->
                seen.add(item)
                if (item == "b") {
                    resultRef.get().complete(null)
                }
            }
        resultRef.set(result)

        assertTrue(seen.isEmpty(), "consumer should not run before page 1 completes")

        page1.complete(
            textResponse(
                initialRequest(),
                "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            ),
        )

        result.get(5, TimeUnit.SECONDS)
        assertEquals(listOf("a", "b"), seen)
        assertEquals(0, page2Calls.get(), "page 2 must not be fetched after the result is settled")
    }

    @Test
    fun `a null Response completion fails the walk cleanly`() {
        @Suppress("UNCHECKED_CAST")
        val sender =
            asyncSender {
                CompletableFuture.completedFuture<Response?>(null) as CompletableFuture<Response>
            }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.collectAllAsync().get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is IllegalStateException, "cause was ${ex.cause}")
    }

    @Test
    fun `a parse failure on a subsequent page surfaces through the result future`() {
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            textResponse(
                req,
                "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=2") { req -> textResponse(req, "c") }
        val delegate = strategy()
        var callCount = 0
        val erroring =
            PaginationStrategy<Page<String>> { response, request ->
                if (++callCount > 1) {
                    error("cannot parse subsequent page")
                }
                delegate.parse(response, request)
            }
        val paginator = AsyncPaginator(sender, initialRequest(), erroring)

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.collectAllAsync().get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is IllegalStateException, "cause was ${ex.cause}")
        assertEquals("cannot parse subsequent page", ex.cause?.message)
    }

    @Test
    fun `an eager throw from sendAsync fails the walk instead of escaping`() {
        val sender = asyncSender { throw IllegalStateException("eager sendAsync failure") }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.collectAllAsync().get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is IllegalStateException, "cause was ${ex.cause}")
        assertEquals("eager sendAsync failure", ex.cause?.message)
    }

    @Test
    fun `forEachAsync with an executor runs the consumer on that executor`() {
        val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "consumer") }
        try {
            val sender = threePageSender()
            val paginator = AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)

            val threads = ConcurrentHashMap.newKeySet<String>()
            val seen = ArrayList<String>()
            val recorder =
                Consumer<String> { item ->
                    threads.add(Thread.currentThread().name)
                    seen.add(item)
                }
            paginator.forEachAsync(recorder).get(5, TimeUnit.SECONDS)

            assertEquals(listOf("a", "b", "c", "d", "e"), seen)
            assertEquals(setOf("consumer"), threads, "consumer must run only on the supplied executor")
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `executor isolates the consumer from the transport callback thread`() {
        val transport = Executors.newFixedThreadPool(2) { r -> Thread(r, "transport") }
        val consumerExec = Executors.newSingleThreadExecutor { r -> Thread(r, "consumer") }
        try {
            val sender = threePageSender(completionExecutor = transport)
            val delegate = strategy()
            val parseThreads = ConcurrentHashMap.newKeySet<String>()
            val trackingStrategy =
                PaginationStrategy<Page<String>> { response, initial ->
                    parseThreads.add(Thread.currentThread().name)
                    delegate.parse(response, initial)
                }
            val paginator = AsyncPaginator(sender, initialRequest(), trackingStrategy, executor = consumerExec)

            val consumerThreads = ConcurrentHashMap.newKeySet<String>()
            val recorder = Consumer<String> { consumerThreads.add(Thread.currentThread().name) }
            paginator.forEachAsync(recorder).get(5, TimeUnit.SECONDS)

            assertEquals(setOf("consumer"), parseThreads, "strategy.parse must run on the walk executor (PAGE-29)")
            assertEquals(setOf("consumer"), consumerThreads, "consumer ran on a transport thread")
        } finally {
            transport.shutdownNow()
            consumerExec.shutdownNow()
        }
    }

    @Test
    fun `collectAllAsync with an executor collects every item in order`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            val sender = threePageSender()
            val paginator = AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)

            val items = paginator.collectAllAsync().get(5, TimeUnit.SECONDS)

            assertEquals(listOf("a", "b", "c", "d", "e"), items)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `deep run on an executor stays stack-safe`() {
        val pageCount = 5_000
        val sender = manyPageSender(pageCount)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val paginator = AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)
            val items = paginator.collectAllAsync().get(30, TimeUnit.SECONDS)
            assertEquals(pageCount, items.size)
            assertEquals("p${pageCount - 1}", items.last())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `a rejected executor dispatch fails the walk`() {
        val executor = Executors.newSingleThreadExecutor()
        executor.shutdownNow()
        val sender = threePageSender()
        val paginator = AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)

        val noop = Consumer<String> { }
        val ex =
            assertFailsWith<ExecutionException> {
                paginator.forEachAsync(noop).get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is RejectedExecutionException, "cause was ${ex.cause}")
    }

    @Test
    fun `a virtual-machine error from the first walk dispatch is rethrown to the caller`() {
        // PIPE-57: the error is rethrown on the thread that caught it, here the caller's, where the
        // first dispatch is made; the walk's future, which it also fails, is never returned.
        val overflow = InternalError("walk executor failed")
        val paginator =
            AsyncPaginator(threePageSender(), initialRequest(), strategy(), executor = Executor { throw overflow })

        assertSame(overflow, assertFailsWith<InternalError> { paginator.forEachAsync(Consumer<String> { }) })
    }

    @Test
    fun `an executor that hands the re-entry off and then throws fails the walk and closes the page once`() {
        // PAGE-30, PAGE-27: the executor hands the re-entry dispatch to another thread and throws;
        // the dispatch claims the loop first, so it closes the staged page and fails the walk with
        // what the executor threw. The handed-off loop is let run while that page is being closed,
        // where it would otherwise find no staged page and end the walk as a success, missing it.
        for (thrown in listOf(RejectedExecutionException("handed off, then rejected"), InternalError("handed off"))) {
            val pool = Executors.newSingleThreadExecutor()
            try {
                val page1Transport = CompletableFuture<Response>()
                val page1Closes = AtomicInteger(0)
                val handedOff = CountDownLatch(1)
                val loopRan = CountDownLatch(1)
                val sender =
                    asyncSender { req ->
                        if (req.url.toString() == "https://api.example.com/items") {
                            page1Transport
                        } else {
                            CompletableFuture.completedFuture(textResponse(req, "c,d"))
                        }
                    }
                val dispatches = AtomicInteger(0)
                val executor =
                    Executor { task ->
                        if (dispatches.incrementAndGet() == 1) {
                            task.run()
                        } else {
                            pool.execute {
                                handedOff.await(5, TimeUnit.SECONDS)
                                task.run()
                                loopRan.countDown()
                            }
                            throw thrown
                        }
                    }
                val items = CopyOnWriteArrayList<String>()
                val walk =
                    AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)
                        .forEachAsync { items.add(it) }

                val reportedFatal = AtomicReference<Throwable?>()
                val priorHandler = Thread.currentThread().uncaughtExceptionHandler
                Thread.currentThread().uncaughtExceptionHandler =
                    Thread.UncaughtExceptionHandler { _, e -> reportedFatal.set(e) }
                try {
                    page1Transport.complete(
                        closeRecordingResponse(
                            initialRequest(),
                            page1Closes,
                            body = "a,b",
                            extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
                            onClose = {
                                handedOff.countDown()
                                loopRan.await(5, TimeUnit.SECONDS)
                            },
                        ),
                    )
                } finally {
                    Thread.currentThread().uncaughtExceptionHandler = priorHandler
                }
                handedOff.countDown()
                assertTrue(loopRan.await(5, TimeUnit.SECONDS), "the handed-off loop must run")

                val failure = assertFailsWith<ExecutionException>("$thrown") { walk.get(5, TimeUnit.SECONDS) }
                assertSame(thrown, failure.cause)
                if (thrown is VirtualMachineError) {
                    assertSame(thrown, reportedFatal.get(), "VME on re-dispatch must reach uncaughtExceptionHandler")
                }
                assertEquals(emptyList(), items.toList(), "no page reaches the consumer after the walk failed")
                assertEquals(1, page1Closes.get(), "the staged page must be closed once")
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun `an executor that throws after the re-entry began fails the walk and stops it`() {
        // PAGE-30: the handed-off loop claims the dispatch and is delivering a page when the executor
        // throws; the walk still fails with what the executor threw, and the loop, finding it settled,
        // closes the page and fetches no further one.
        val pool = Executors.newSingleThreadExecutor()
        try {
            val page1Transport = CompletableFuture<Response>()
            val page1Closes = AtomicInteger(0)
            val page2Fetches = AtomicInteger(0)
            val inSink = CountDownLatch(1)
            val released = CountDownLatch(1)
            val sender =
                asyncSender { req ->
                    if (req.url.toString() == "https://api.example.com/items") {
                        page1Transport
                    } else {
                        page2Fetches.incrementAndGet()
                        CompletableFuture.completedFuture(textResponse(req, "c,d"))
                    }
                }
            val thrown = RejectedExecutionException("handed off, then rejected")
            val dispatches = AtomicInteger(0)
            val executor =
                Executor { task ->
                    if (dispatches.incrementAndGet() == 1) {
                        task.run()
                    } else {
                        pool.execute(task)
                        inSink.await(5, TimeUnit.SECONDS)
                        throw thrown
                    }
                }
            val walk =
                AsyncPaginator(sender, initialRequest(), strategy(), executor = executor).forEachAsync {
                    inSink.countDown()
                    released.await(5, TimeUnit.SECONDS)
                }

            page1Transport.complete(
                closeRecordingResponse(
                    initialRequest(),
                    page1Closes,
                    body = "a,b",
                    extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
                ),
            )
            released.countDown()

            val failure = assertFailsWith<ExecutionException> { walk.get(5, TimeUnit.SECONDS) }
            assertSame(thrown, failure.cause)
            pool.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, page1Closes.get(), "the page the loop was delivering must be closed once")
            assertEquals(0, page2Fetches.get(), "no page may be fetched after the walk failed")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `forEachPageAsync delivers rich pages in order`() {
        val sender = threePageSender()
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val collectedPages = CopyOnWriteArrayList<Page<String>>()
        paginator.forEachPageAsync { page -> collectedPages.add(page) }.get(5, TimeUnit.SECONDS)

        assertEquals(3, collectedPages.size)
        assertEquals(listOf("a", "b"), collectedPages[0].items)
        assertEquals(listOf("c", "d"), collectedPages[1].items)
        assertEquals(listOf("e"), collectedPages[2].items)
        assertTrue(collectedPages.all { it.status == Status.OK }, "all pages must carry HTTP 200")
    }

    @Test
    fun `forEachPageAsync delivers materialized pages whose responses are already closed`() {
        val counters = listOf(AtomicInteger(0), AtomicInteger(0), AtomicInteger(0))
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            closeRecordingResponse(
                req,
                counters[0],
                body = "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=2") { req ->
            closeRecordingResponse(
                req,
                counters[1],
                body = "c,d",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=3>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=3") { req ->
            closeRecordingResponse(req, counters[2], body = "e")
        }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val index = AtomicInteger(0)
        val failure = AtomicReference<String?>(null)
        paginator
            .forEachPageAsync { page ->
                val i = index.getAndIncrement()
                if (page.status != Status.OK || page.items.isEmpty()) {
                    failure.compareAndSet(null, "page $i metadata or items unreadable")
                }
                if (i < 2 && page.headers.get("Link") == null) {
                    failure.compareAndSet(null, "page $i Link header not readable")
                }
                if (counters[i].get() != 1) {
                    failure.compareAndSet(null, "page $i must be closed before callback (counter=${counters[i].get()})")
                }
            }.get(5, TimeUnit.SECONDS)

        assertEquals(null, failure.get(), "closed-value-page invariant violated")
        assertEquals(3, index.get(), "all three pages must be delivered")
        counters.forEachIndexed { i, counter ->
            assertEquals(1, counter.get(), "page $i response must be closed exactly once")
        }
    }

    @Test
    fun `a page fetched but dropped on external settle is closed and never leaks`() {
        val page1Transport = CompletableFuture<Response>()
        val page1Closes = AtomicInteger(0)
        val secondPageCalls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                if (req.url.toString() == "https://api.example.com/items") {
                    page1Transport
                } else {
                    secondPageCalls.incrementAndGet()
                    CompletableFuture.completedFuture(textResponse(req, "c,d"))
                }
            }
        val executor = ManualExecutor()
        val paginator = AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)

        val pagesDelivered = AtomicInteger(0)
        val result = paginator.forEachPageAsync { pagesDelivered.incrementAndGet() }

        assertTrue(executor.runNext(), "the initial drive task must be queued")
        assertFalse(result.isDone, "walk must be suspended on the in-flight page")

        page1Transport.complete(
            closeRecordingResponse(
                initialRequest(),
                page1Closes,
                body = "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            ),
        )
        assertEquals(0, page1Closes.get(), "staged page must still be live before draining")

        result.cancel(true)

        assertTrue(executor.runNext(), "the drain task must be queued")
        executor.runAll()

        assertTrue(result.isCancelled)
        assertEquals(0, pagesDelivered.get(), "a dropped page must not reach the consumer")
        assertEquals(1, page1Closes.get(), "dropped page's response must be closed exactly once (no leak)")
        assertEquals(0, secondPageCalls.get(), "no further page is fetched after the result settles")
    }

    @Test
    fun `a page whose walk settles during its parse is closed and never delivered`() {
        val page1Closes = AtomicInteger(0)
        val secondPageCalls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                if (req.url.toString() == "https://api.example.com/items") {
                    CompletableFuture.completedFuture(
                        closeRecordingResponse(
                            req,
                            page1Closes,
                            body = "a,b",
                            extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
                        ),
                    )
                } else {
                    secondPageCalls.incrementAndGet()
                    CompletableFuture.completedFuture(textResponse(req, "c,d"))
                }
            }
        val walk = AtomicReference<CompletableFuture<Void>>()
        val cancelDuringParse =
            LinkHeaderPaginationStrategy(
                ItemsExtractor { resp ->
                    walk.get().cancel(true)
                    itemsExtractor.extract(resp)
                },
            )
        val executor = ManualExecutor()
        val paginator = AsyncPaginator(sender, initialRequest(), cancelDuringParse, executor = executor)

        val pagesDelivered = AtomicInteger(0)
        walk.set(paginator.forEachPageAsync { pagesDelivered.incrementAndGet() })
        executor.runAll()

        assertTrue(walk.get().isCancelled)
        assertEquals(0, pagesDelivered.get(), "a page settled during its parse must not reach the consumer")
        assertEquals(1, page1Closes.get(), "the dropped page's response must be closed exactly once")
        assertEquals(0, secondPageCalls.get(), "no further page is fetched after the result settles")
    }

    @Test
    fun `forEachAsync closes each page after draining its items`() {
        val counters = listOf(AtomicInteger(0), AtomicInteger(0))
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            closeRecordingResponse(
                req,
                counters[0],
                body = "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=2") { req ->
            closeRecordingResponse(req, counters[1], body = "c,d")
        }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val seen = ArrayList<String>()
        paginator.forEachAsync { seen.add(it) }.get(5, TimeUnit.SECONDS)

        assertEquals(listOf("a", "b", "c", "d"), seen)
        assertEquals(1, counters[0].get(), "page 1 must be closed after draining")
        assertEquals(1, counters[1].get(), "page 2 must be closed after draining")
    }

    @Test
    fun `a parse failure on a subsequent page closes that page's response and fails the walk`() {
        val page1Closes = AtomicInteger(0)
        val page2Closes = AtomicInteger(0)
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            closeRecordingResponse(
                req,
                page1Closes,
                body = "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/items?page=2") { req ->
            closeRecordingResponse(req, page2Closes, body = "c")
        }
        val delegate = strategy()
        var callCount = 0
        val erroring =
            PaginationStrategy<Page<String>> { response, request ->
                if (++callCount > 1) {
                    error("cannot parse subsequent page")
                }
                delegate.parse(response, request)
            }
        val paginator = AsyncPaginator(sender, initialRequest(), erroring)

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.collectAllAsync().get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is IllegalStateException, "cause was ${ex.cause}")
        assertEquals("cannot parse subsequent page", ex.cause?.message)
        assertEquals(1, page1Closes.get(), "page 1 was drained → response closed once")
        assertEquals(1, page2Closes.get(), "page 2 parse failed → response closed once on the parse path")
    }

    @Test
    fun `a staged page's response is closed when the re-entry dispatch is rejected`() {
        val page1Transport = CompletableFuture<Response>()
        val page1Closes = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                if (req.url.toString() == "https://api.example.com/items") {
                    page1Transport
                } else {
                    CompletableFuture.completedFuture(textResponse(req, "c,d"))
                }
            }
        val executor = RejectAfterNExecutor(allowed = 1)
        val paginator = AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)

        val result = paginator.forEachAsync { }
        assertFalse(result.isDone, "walk must be suspended on the in-flight page")

        page1Transport.complete(
            closeRecordingResponse(
                initialRequest(),
                page1Closes,
                body = "a,b",
                extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
            ),
        )

        val ex =
            assertFailsWith<ExecutionException> {
                result.get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is RejectedExecutionException, "cause was ${ex.cause}")
        assertEquals(
            1,
            page1Closes.get(),
            "staged page's response must be closed on a rejected re-dispatch (no leak)",
        )
    }

    @Test
    fun `a throwing close on the receive path completes the result with TransportException instead of hanging`() {
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req ->
            closeThrowingResponse(req, "a,b")
        }
        val paginator = AsyncPaginator(sender, initialRequest(), strategy())

        val seen = ArrayList<String>()
        val ex =
            assertFailsWith<ExecutionException> {
                paginator.forEachAsync { seen.add(it) }.get(5, TimeUnit.SECONDS)
            }
        val transport = assertIs<TransportException>(ex.cause, "cause was ${ex.cause}")
        assertIs<IOException>(transport.cause)
        assertEquals(emptyList(), seen, "response closes before page items are delivered to the sink")
    }

    @Test
    fun `a throwing parse over a throwing close surfaces the parse failure with close suppressed`() {
        val sender = StubSender()
        sender.on("https://api.example.com/items") { req -> closeThrowingResponse(req, "a,b") }
        val parseBoom = RuntimeException("parse exploded")
        val failingStrategy = PaginationStrategy<Page<String>> { _, _ -> throw parseBoom }
        val paginator = AsyncPaginator(sender, initialRequest(), failingStrategy)

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.forEachAsync { }.get(5, TimeUnit.SECONDS)
            }
        assertSame(parseBoom, ex.cause, "the parse failure must be the surfaced cause, not the close IOException")
        assertEquals(1, parseBoom.suppressed.size)
        assertIs<IOException>(parseBoom.suppressed.single())
    }

    @Test
    fun `a throwing close on a staged page dropped by a rejected re-dispatch is swallowed`() {
        val page1Transport = CompletableFuture<Response>()
        val sender =
            asyncSender { req ->
                if (req.url.toString() == "https://api.example.com/items") {
                    page1Transport
                } else {
                    CompletableFuture.completedFuture(textResponse(req, "c,d"))
                }
            }
        val executor = RejectAfterNExecutor(allowed = 1)
        val paginator = AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)

        val result = paginator.forEachAsync { }
        assertFalse(result.isDone, "walk must be suspended on the in-flight page")

        page1Transport.complete(closeThrowingResponse(initialRequest(), "a,b"))

        val ex =
            assertFailsWith<ExecutionException> {
                result.get(5, TimeUnit.SECONDS)
            }
        assertTrue(
            ex.cause is RejectedExecutionException,
            "the rejection must survive the swallowed close error, cause was ${ex.cause}",
        )
    }

    @Test
    fun `a throwing close on a page dropped by external settle is swallowed, leaving a clean cancellation`() {
        val page1Transport = CompletableFuture<Response>()
        val sender =
            asyncSender { req ->
                if (req.url.toString() == "https://api.example.com/items") {
                    page1Transport
                } else {
                    CompletableFuture.completedFuture(textResponse(req, "c,d"))
                }
            }
        val executor = ManualExecutor()
        val paginator = AsyncPaginator(sender, initialRequest(), strategy(), executor = executor)

        val pagesDelivered = AtomicInteger(0)
        val result = paginator.forEachPageAsync { pagesDelivered.incrementAndGet() }

        assertTrue(executor.runNext(), "the initial drive task must be queued")
        assertFalse(result.isDone, "walk must be suspended on the in-flight page")

        page1Transport.complete(closeThrowingResponse(initialRequest(), "a,b"))
        result.cancel(true)

        assertTrue(executor.runNext(), "the drop task must be queued")
        executor.runAll()

        assertTrue(result.isCancelled, "external cancellation stands; the swallowed close error must not override it")
        assertEquals(0, pagesDelivered.get(), "a dropped page must not reach the consumer")
    }

    @Test
    fun `async paginator respects pipeline transport canSend`() {
        val refusingBacking =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.host == "api.example.com") {
                    textResponse(req, "p1", extraHeaders = mapOf("Link" to "<http://my_host/p2>; rel=\"next\""))
                } else {
                    textResponse(req, "p2")
                }
            }
        val refusingTransport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = refusingBacking.execute(request, call)

                override fun canSend(url: URL): Boolean = !url.host.contains('_')
            }
        val paginator =
            AsyncPaginator(
                sender = Sender.of(refusingTransport),
                initialRequest = initialRequest(),
                strategy = strategy(),
                executor = Executor(Runnable::run),
            )
        assertEquals(listOf("p1"), paginator.collectAllAsync().get(5, TimeUnit.SECONDS))
        assertEquals(1, refusingBacking.requests.size)
    }

    @Test
    fun `async paginator closes the page response when pipeline transport canSend throws`() {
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
                        body = "a,b",
                        extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
                    )

                override fun canSend(url: URL): Boolean = error("canSend exploded")
            }
        val paginator =
            AsyncPaginator(
                sender = Sender.of(throwingTransport),
                initialRequest = initialRequest(),
                strategy = strategy(),
                executor = Executor(Runnable::run),
            )

        val ex =
            assertFailsWith<ExecutionException> {
                paginator.collectAllAsync().get(5, TimeUnit.SECONDS)
            }
        assertTrue(ex.cause is IllegalStateException, "cause was ${ex.cause}")
        assertEquals("canSend exploded", ex.cause?.message)
        assertEquals(1, closes.get(), "response must be closed when transport canSend throws (PAGE-27)")
    }

    @Test
    fun `event-loop executor on paginator or sender fails synchronously at walk start with zero exchanges`() {
        val eventLoop =
            object : EventExecutorGroup {
                override fun execute(command: Runnable) = command.run()
            }
        val calls = AtomicInteger(0)
        val plainSender =
            Sender { req, _ ->
                calls.incrementAndGet()
                textResponse(req, "a")
            }
        val paginatorWithEventLoop = AsyncPaginator(plainSender, initialRequest(), strategy(), executor = eventLoop)
        assertFailsWith<IllegalStateException> { paginatorWithEventLoop.forEachAsync { } }
        assertFailsWith<IllegalStateException> { paginatorWithEventLoop.collectAllAsync() }
        assertFailsWith<IllegalStateException> { paginatorWithEventLoop.forEachPageAsync { } }

        val eventLoopSender =
            object : Sender {
                override fun executor(): Executor = eventLoop

                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response {
                    calls.incrementAndGet()
                    return textResponse(request, "a")
                }
            }
        val paginatorWithSenderEventLoop = AsyncPaginator(eventLoopSender, initialRequest(), strategy())
        assertFailsWith<IllegalStateException> { paginatorWithSenderEventLoop.forEachAsync { } }
        assertFailsWith<IllegalStateException> { paginatorWithSenderEventLoop.collectAllAsync() }
        assertFailsWith<IllegalStateException> { paginatorWithSenderEventLoop.forEachPageAsync { } }
        assertEquals(0, calls.get(), "event-loop rejection must happen before any exchange")
    }

    @Test
    fun `caller MDC propagates across sendAsync, strategy parse, and consumer callbacks on walkExecutor`() {
        withMdcAdapter(BasicMDCAdapter()) {
            val walkPool = Executors.newSingleThreadExecutor()
            val ioPool = Executors.newSingleThreadExecutor()
            try {
                // Seed worker thread BEFORE setting caller MDC so InheritableThreadLocal cannot explain propagation.
                walkPool.submit {
                    MDC.clear()
                    MDC.put("stale", "worker-value")
                }.get(10, TimeUnit.SECONDS)

                val sendMdc = CopyOnWriteArrayList<Pair<String?, String?>>()
                val parseMdc = CopyOnWriteArrayList<Pair<String?, String?>>()
                val consumerMdc = CopyOnWriteArrayList<Pair<String?, String?>>()
                val sender = twoPageMdcSender(ioPool, sendMdc)
                val delegateStrategy = strategy()
                val observingStrategy =
                    PaginationStrategy<Page<String>> { resp, template ->
                        parseMdc.add(MDC.get("reqId") to MDC.get("stale"))
                        delegateStrategy.parse(resp, template)
                    }
                val paginator = AsyncPaginator(sender, initialRequest(), observingStrategy, executor = walkPool)

                MDC.clear()
                MDC.put("reqId", "caller-42")
                val future =
                    paginator.forEachAsync {
                        consumerMdc.add(MDC.get("reqId") to MDC.get("stale"))
                    }
                // Clear caller MDC immediately to ensure snapshot was captured at startWalk.
                MDC.clear()

                future.get(10, TimeUnit.SECONDS)

                val expectedMdc = listOf<Pair<String?, String?>>("caller-42" to null, "caller-42" to null)
                assertEquals(expectedMdc, sendMdc)
                assertEquals(expectedMdc, parseMdc)
                assertEquals(expectedMdc, consumerMdc)

                val restoredWorkerMdc =
                    walkPool.submit<Pair<String?, String?>> {
                        MDC.get("reqId") to MDC.get("stale")
                    }.get(10, TimeUnit.SECONDS)
                assertEquals(
                    null to "worker-value",
                    restoredWorkerMdc,
                    "walkExecutor thread must restore its prior MDC after each task",
                )
            } finally {
                walkPool.shutdownNow()
                ioPool.shutdownNow()
                MDC.clear()
            }
        }
    }

    @Test
    fun `a pipeline's registered propagators reach every page's hooks, the strategy and the consumer`() {
        val tenant = ThreadLocal<String?>()
        val pool = Executors.newSingleThreadExecutor()
        val transport =
            HttpTransport { request, _ ->
                val next = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\"")
                textResponse(request, "a", extraHeaders = if (request.url.query == null) next else emptyMap())
            }
        val seen = CopyOnWriteArrayList<String>()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(pool)
                    .addContextPropagator {
                        val captured = tenant.get()
                        ContextSnapshot {
                            val prior = tenant.get()
                            tenant.set(captured)
                            ContextScope { tenant.set(prior) }
                        }
                    }
                    .onRequest(Position.CALL) { request, _ -> request.also { seen.add("hook ${tenant.get()}") } }
                    .build()
            val observing =
                PaginationStrategy<Page<String>> { response, template ->
                    seen.add("strategy ${tenant.get()}")
                    strategy().parse(response, template)
                }
            tenant.set("acme")
            val walk =
                AsyncPaginator(pipeline, initialRequest(), observing)
                    .forEachAsync { seen.add("item ${tenant.get()}") }
            tenant.remove()
            walk.get(10, TimeUnit.SECONDS)

            val page = listOf("hook acme", "strategy acme", "item acme")
            assertEquals(page + page, seen)
            assertEquals(null, pool.submit<String?> { tenant.get() }.get(10, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
    }

    private fun oneShotBody(): RequestBody =
        object : RequestBody() {
            override fun mediaType(): MediaType? = null

            override fun isReplayable(): Boolean = false

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8("payload")
            }
        }

    private class AsyncEnvelopePage(
        response: Response,
        val total: Int,
        items: List<String>,
        nextRequest: Request?,
    ) : Page<String>(response, items, nextRequest)

    @Test
    fun `constructor rejects initialRequest with one-shot body naming toReplayable`() {
        val req = Request.builder().method(Method.POST).url("https://api.example.com/items").body(oneShotBody()).build()
        val ex =
            assertFailsWith<IllegalArgumentException> {
                AsyncPaginator(StubSender(), req, strategy())
            }
        assertTrue(ex.message.orEmpty().contains("toReplayable(maxBytes)"), ex.message)
    }

    @Test
    fun `repeating cursor with empty items ends cleanly after one fetch`() {
        val calls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                calls.incrementAndGet()
                CompletableFuture.completedFuture(textResponse(req, ""))
            }
        val start = initialRequest().withQueryParameter("cursor", "same")
        val stuckEmpty =
            PaginationStrategy<Page<String>> { resp, init ->
                Page(resp, emptyList(), init.withQueryParameter("cursor", "same"))
            }
        val items = AsyncPaginator(sender, start, stuckEmpty).collectAllAsync().get(5, TimeUnit.SECONDS)
        assertEquals(emptyList(), items)
        assertEquals(1, calls.get())
    }

    @Test
    fun `repeating cursor with items delivers page first then fails with TransportException`() {
        val calls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                calls.incrementAndGet()
                CompletableFuture.completedFuture(textResponse(req, "a,b"))
            }
        val start = initialRequest().withQueryParameter("cursor", "stuck")
        val stuckStrategy =
            PaginationStrategy<Page<String>> { resp, init ->
                Page(resp, listOf("a", "b"), init.withQueryParameter("cursor", "stuck"))
            }
        val seen = CopyOnWriteArrayList<Page<String>>()
        val ex =
            assertFailsWith<ExecutionException> {
                AsyncPaginator(sender, start, stuckStrategy)
                    .forEachPageAsync { seen.add(it) }
                    .get(5, TimeUnit.SECONDS)
            }
        assertEquals(1, seen.size, "page that leads back must be delivered before walk fails")
        assertEquals(listOf("a", "b"), seen.single().items)
        val transport = assertIs<TransportException>(ex.cause)
        assertFalse(transport.isRetryable)
        assertFalse(transport.mayHaveReachedServer)
        val net = assertIs<NetworkException>(transport.cause)
        assertIs<ProtocolException>(net.cause)
        assertTrue(transport.message.orEmpty().contains("page 1"), transport.message)
        assertEquals(1, calls.get())
    }

    @Test
    fun `loop back to initialRequest and forEachPageFromAsync loop back to start fail after delivery`() {
        val initial = initialRequest()
        val calls = AtomicInteger(0)
        val sender =
            asyncSender { req ->
                calls.incrementAndGet()
                CompletableFuture.completedFuture(textResponse(req, req.url.query.orEmpty()))
            }
        val loopToInitial =
            PaginationStrategy<Page<String>> { resp, init ->
                when (resp.request.url.query) {
                    null -> Page(resp, listOf("p1"), init.withQueryParameter("cursor", "c2"))
                    "cursor=c2" -> Page(resp, listOf("p2"), init)
                    else -> error("unexpected ${resp.request.url}")
                }
            }
        val delivered = CopyOnWriteArrayList<List<String>>()
        val ex1 =
            assertFailsWith<ExecutionException> {
                AsyncPaginator(sender, initial, loopToInitial)
                    .forEachPageAsync { delivered.add(it.items) }
                    .get(5, TimeUnit.SECONDS)
            }
        assertEquals(listOf(listOf("p1"), listOf("p2")), delivered)
        val t1 = assertIs<TransportException>(ex1.cause)
        assertTrue(t1.message.orEmpty().contains("page 2"), t1.message)
        assertEquals(2, calls.get())

        // Resumed walk at page 7 whose page 8 leads back to page 7.
        calls.set(0)
        delivered.clear()
        val page7 = initial.withQueryParameter("page", "7")
        val page8 = initial.withQueryParameter("page", "8")
        val loopToStart =
            PaginationStrategy<Page<String>> { resp, _ ->
                when (resp.request.url.query) {
                    "page=7" -> Page(resp, listOf("seven"), page8)
                    "page=8" -> Page(resp, listOf("eight"), page7)
                    else -> error("unexpected ${resp.request.url}")
                }
            }
        val ex2 =
            assertFailsWith<ExecutionException> {
                AsyncPaginator(sender, initial, loopToStart)
                    .forEachPageFromAsync(page7) { delivered.add(it.items) }
                    .get(5, TimeUnit.SECONDS)
            }
        assertEquals(listOf(listOf("seven"), listOf("eight")), delivered)
        val t2 = assertIs<TransportException>(ex2.cause)
        assertTrue(t2.message.orEmpty().contains("page 2"), t2.message)
        assertEquals(2, calls.get())
    }

    @Test
    fun `forEachPageFromAsync sanitizes foreign request and refuses invalid or one-shot requests synchronously`() {
        val apiKeyHeader = HttpHeaderName.of("X-Api-Key")
        val seen = CopyOnWriteArrayList<Request>()
        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response {
                    seen.add(request)
                    return textResponse(request, "ok")
                }

                override fun canSend(url: URL): Boolean = url.host != "blocked.example"
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(Executor(Runnable::run))
                .install(
                    Auth.builder()
                        .addAuthenticator(ApiKeyAuthenticator.header("apiKey", apiKeyHeader, "TOP_SECRET"))
                        .defaultSecurity(SecurityRequirement.of("apiKey"))
                        .build(),
                )
                .build()
        val singlePage = PaginationStrategy<Page<String>> { resp, _ -> Page(resp, listOf("ok"), null) }
        val paginator = AsyncPaginator(pipeline, initialRequest(), singlePage)

        val foreign =
            Request.builder()
                .method(Method.GET)
                .url("https://user:PASS@other.example/items?page=7")
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer SECRET")
                .addHeader(HttpHeaderName.ACCEPT, "application/json")
                .build()
        paginator.forEachPageFromAsync(foreign) { }.get(5, TimeUnit.SECONDS)
        val sent = seen.single()
        assertEquals("https://other.example/items?page=7", sent.url.toExternalForm())
        assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION))
        assertNull(sent.headers.get(apiKeyHeader))
        assertEquals("application/json", sent.headers.get(HttpHeaderName.ACCEPT))

        assertFailsWith<IllegalArgumentException> {
            paginator.forEachPageFromAsync(Request.get("file:///etc/hosts")) { }
        }
        assertFailsWith<IllegalArgumentException> {
            paginator.forEachPageFromAsync(Request.get("https://blocked.example/items")) { }
        }
        val oneShot =
            Request.builder().method(Method.POST).url("https://api.example.com/items").body(oneShotBody()).build()
        val bodyEx =
            assertFailsWith<IllegalArgumentException> {
                paginator.forEachPageFromAsync(oneShot) { }
            }
        assertTrue(bodyEx.message.orEmpty().contains("toReplayable(maxBytes)"), bodyEx.message)
    }

    private fun bareLinkAsyncAuthPaginator(
        attemptsByPath: ConcurrentHashMap<String, AtomicInteger>,
        keysByPath: ConcurrentHashMap<String, CopyOnWriteArrayList<String?>>,
    ): AsyncPaginator<String, Page<String>> {
        val apiKeyHeader = HttpHeaderName.of("X-Api-Key")
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val path = req.url.file
                attemptsByPath.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
                keysByPath.computeIfAbsent(path) { CopyOnWriteArrayList() }.add(req.headers.get(apiKeyHeader))
                val status = if (path == "/items?page=3") Status.SERVICE_UNAVAILABLE else Status.OK
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(status)
                    .body(CloseCountingResponseBody.ofText(path))
                    .build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(Executor(Runnable::run))
                .install(Retry.builder().maxRetries(3).build())
                .install(
                    Auth.builder()
                        .addAuthenticator(ApiKeyAuthenticator.header("apiKey", apiKeyHeader, "KEY-ASYNC"))
                        .build(),
                )
                .build()
        val initial =
            Request.builder()
                .method(Method.GET)
                .url("https://api.example.com/items")
                .options(
                    RequestOptions.builder()
                        .security(SecurityRequirement.of("apiKey"))
                        .maxRetries(0)
                        .build(),
                )
                .build()
        val bareStrategy =
            PaginationStrategy<Page<String>> { resp, _ ->
                val next =
                    when (resp.request.url.query) {
                        null -> Request.get("https://api.example.com/items?page=2")
                        "page=2" -> Request.get("https://api.example.com/items?page=3")
                        else -> null
                    }
                Page(resp, listOf(resp.status.code.toString()), next)
            }
        return AsyncPaginator(pipeline, initial, bareStrategy)
    }

    @Test
    fun `async walk and forEachPageFromAsync carry initial security and maxRetries 0 onto bare link requests`() {
        val attemptsByPath = ConcurrentHashMap<String, AtomicInteger>()
        val keysByPath = ConcurrentHashMap<String, CopyOnWriteArrayList<String?>>()
        val paginator = bareLinkAsyncAuthPaginator(attemptsByPath, keysByPath)

        val statuses = CopyOnWriteArrayList<Status>()
        paginator.forEachPageAsync { statuses.add(it.status) }.get(5, TimeUnit.SECONDS)
        assertEquals(listOf(Status.OK, Status.OK, Status.SERVICE_UNAVAILABLE), statuses)
        assertEquals(1, attemptsByPath["/items?page=3"]?.get())
        assertEquals(listOf<String?>("KEY-ASYNC"), keysByPath["/items"]?.toList().orEmpty())
        assertEquals(listOf<String?>("KEY-ASYNC"), keysByPath["/items?page=2"]?.toList().orEmpty())
        assertEquals(listOf<String?>("KEY-ASYNC"), keysByPath["/items?page=3"]?.toList().orEmpty())

        attemptsByPath.clear()
        keysByPath.clear()
        statuses.clear()
        paginator
            .forEachPageFromAsync(Request.get("https://api.example.com/items?page=3")) { statuses.add(it.status) }
            .get(5, TimeUnit.SECONDS)
        assertEquals(listOf(Status.SERVICE_UNAVAILABLE), statuses)
        assertEquals(1, attemptsByPath["/items?page=3"]?.get())
        assertEquals(listOf<String?>("KEY-ASYNC"), keysByPath["/items?page=3"]?.toList().orEmpty())
    }

    @Test
    fun `forEachPageAsync supports typed envelope Page subclasses`() {
        val sender =
            StubSender()
                .on("https://api.example.com/items") { req -> textResponse(req, "a,b") }
                .on("https://api.example.com/items?page=2") { req -> textResponse(req, "c") }
        val strategy =
            PaginationStrategy<AsyncEnvelopePage> { resp, init ->
                val items = resp.body.string().split(",")
                val next = if (resp.request.url.query == null) init.withQueryParameter("page", "2") else null
                AsyncEnvelopePage(resp, total = 3, items = items, nextRequest = next)
            }
        val paginator: AsyncPaginator<String, AsyncEnvelopePage> = AsyncPaginator(sender, initialRequest(), strategy)
        val totals = CopyOnWriteArrayList<Int>()
        paginator.forEachPageAsync { page -> totals.add(page.total) }.get(5, TimeUnit.SECONDS)
        assertEquals(listOf(3, 3), totals)
    }

    @Test
    fun `VirtualMachineError from consumer fails future and rethrows out of walk task`() {
        val soe = StackOverflowError("consumer soe")
        val tasks = ArrayDeque<Runnable>()
        val paginator =
            AsyncPaginator(
                sender = asyncSender { req -> CompletableFuture.completedFuture(textResponse(req, "a")) },
                initialRequest = initialRequest(),
                strategy = strategy(),
                executor = Executor { tasks.add(it) },
            )
        val future = paginator.forEachAsync { throw soe }
        val taskErr = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        assertSame(soe, taskErr, "consumer VME must rethrow out of walk task")
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(soe, ex.cause)
    }

    @Test
    fun `VirtualMachineError from strategy parse fails future and rethrows out of walk task`() {
        val soe = StackOverflowError("strategy soe")
        val tasks = ArrayDeque<Runnable>()
        val failingStrategy = PaginationStrategy<Page<String>> { _, _ -> throw soe }
        val paginator =
            AsyncPaginator(
                sender = asyncSender { req -> CompletableFuture.completedFuture(textResponse(req, "a")) },
                initialRequest = initialRequest(),
                strategy = failingStrategy,
                executor = Executor { tasks.add(it) },
            )
        val future = paginator.collectAllAsync()
        val taskErr = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        assertSame(soe, taskErr, "strategy VME must rethrow out of walk task")
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(soe, ex.cause)
    }

    @Test
    fun `VirtualMachineError from response close fails future and rethrows out of walk task`() {
        val soe = StackOverflowError("close soe")
        val tasks = ArrayDeque<Runnable>()
        val paginator =
            AsyncPaginator(
                sender =
                    asyncSender { req ->
                        val body = CloseCountingResponseBody.ofText("a", type = null) { throw soe }
                        CompletableFuture.completedFuture(
                            Response.builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .status(Status.OK)
                                .body(body)
                                .build(),
                        )
                    },
                initialRequest = initialRequest(),
                strategy = strategy(),
                executor = Executor { tasks.add(it) },
            )
        val future = paginator.collectAllAsync()
        val taskErr = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        assertSame(soe, taskErr, "close VME must rethrow out of walk task")
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(soe, ex.cause)
    }

    @Test
    fun `VirtualMachineError thrown directly by sendAsync fails future and rethrows out of walk task`() {
        val soe = StackOverflowError("sendAsync eager soe")
        val tasks = ArrayDeque<Runnable>()
        val paginator =
            AsyncPaginator(
                sender = asyncSender { throw soe },
                initialRequest = initialRequest(),
                strategy = strategy(),
                executor = Executor { tasks.add(it) },
            )
        val future = paginator.collectAllAsync()
        val taskErr = runCatching { tasks.removeFirst().run() }.exceptionOrNull()
        assertSame(soe, taskErr, "fetchPage must rethrow VME thrown synchronously by sendAsync")
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(soe, ex.cause)
    }

    @Test
    fun `VirtualMachineError on re-dispatch inside step completion reaches uncaughtExceptionHandler`() {
        val page1Transport = CompletableFuture<Response>()
        val oom = OutOfMemoryError("re-dispatch oom")
        val dispatches = AtomicInteger(0)
        val paginator =
            AsyncPaginator(
                sender = asyncSender { page1Transport },
                initialRequest = initialRequest(),
                strategy = strategy(),
                executor =
                    Executor { task ->
                        if (dispatches.incrementAndGet() == 1) {
                            task.run()
                        } else {
                            throw oom
                        }
                    },
            )
        val future = paginator.collectAllAsync()
        val reported = AtomicReference<Throwable?>()
        val priorHandler = Thread.currentThread().uncaughtExceptionHandler
        Thread.currentThread().uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> reported.set(e) }
        try {
            page1Transport.complete(textResponse(initialRequest(), "a"))
        } finally {
            Thread.currentThread().uncaughtExceptionHandler = priorHandler
        }
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(oom, ex.cause)
        assertSame(oom, reported.get(), "fatal error swallowed by CompletableFuture.whenComplete must reach handler")
    }

    private fun twoPageMdcSender(
        ioPool: Executor,
        sendMdc: MutableList<Pair<String?, String?>>,
    ): Sender =
        asyncSender(defaultExecutor = null) { req ->
            sendMdc.add(MDC.get("reqId") to MDC.get("stale"))
            CompletableFuture.supplyAsync(
                {
                    if (req.url.toString().endsWith("/items")) {
                        textResponse(
                            req,
                            "a",
                            extraHeaders = mapOf("Link" to "<https://api.example.com/items?page=2>; rel=\"next\""),
                        )
                    } else {
                        textResponse(req, "b")
                    }
                },
                ioPool,
            )
        }
}

private class ManualExecutor : Executor {
    private val tasks = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()

    override fun execute(command: Runnable) {
        tasks.add(command)
    }

    fun runNext(): Boolean {
        val task = tasks.poll() ?: return false
        task.run()
        return true
    }

    fun runAll() {
        while (runNext()) {
            // keep draining
        }
    }
}

private class RejectAfterNExecutor(
    private val allowed: Int,
) : Executor {
    private val dispatches = AtomicInteger(0)

    override fun execute(command: Runnable) {
        if (dispatches.getAndIncrement() < allowed) {
            command.run()
        } else {
            throw RejectedExecutionException("executor rejected dispatch")
        }
    }
}

private fun closeThrowingResponse(
    request: Request,
    body: String,
): Response {
    val delegate = textResponse(request, body)
    val throwingBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = delegate.body.mediaType()

            override fun contentLength(): Long = delegate.body.contentLength()

            override fun source(): BufferedSource = delegate.body.source()

            override fun close() {
                throw IOException("close exploded on drain")
            }
        }
    return delegate.newBuilder().body(throwingBody).build()
}

private fun countingResponse(
    request: Request,
    body: String,
    closeCounter: AtomicInteger,
    extraHeaders: Map<String, String> = emptyMap(),
): Response {
    val delegate = textResponse(request, body, extraHeaders)
    val countingBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = delegate.body.mediaType()

            override fun contentLength(): Long = delegate.body.contentLength()

            override fun source(): BufferedSource = delegate.body.source()

            override fun close() {
                closeCounter.incrementAndGet()
                delegate.close()
            }
        }
    return delegate.newBuilder().body(countingBody).build()
}
