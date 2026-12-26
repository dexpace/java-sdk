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
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Proves the paginators thread their per-call [RequestOptions] and seed-origin trust anchor into
 * every page fetch (PAGE-36, TRUST-9).
 */
class PaginatorOptionsTest {
    @BeforeTest
    fun setup() {
        installIoProvider()
    }

    private fun initialRequest(): Request =
        Request.builder()
            .url("https://api.example.com/items")
            .method(Method.GET)
            .build()

    private val itemsExtractor =
        ItemsExtractor<String> { resp ->
            val body = checkNotNull(resp.body).source().use { it.readUtf8() }
            if (body.isEmpty()) emptyList() else body.split(",")
        }

    private fun options(): RequestOptions =
        RequestOptions.builder()
            .timeout(Duration.ofSeconds(5))
            .maxRetries(0)
            .operationName("listItems")
            .build()

    @Test
    fun `sync paginator threads its RequestOptions and trustAnchor into every page fetch`() {
        val opts = options()
        val seen = mutableListOf<RequestOptions>()
        val initial = initialRequest()
        val sender =
            Sender { request, options ->
                seen.add(options)
                val body = if (request.url.query == null) "a,b" else ""
                textResponse(request, body)
            }
        val paginator =
            Paginator(sender, initial, PageNumberPaginationStrategy(itemsExtractor), options = opts)

        assertEquals(listOf("a", "b"), paginator.iterateAll().toList())
        assertEquals(listOf(opts, opts), seen, "the paginator's options must reach the sender on every page")
        for (received in seen) {
            assertEquals(initial.url, received.trustAnchor, "every page must carry the seed request's trust anchor")
        }
    }

    @Test
    fun `async paginator threads its RequestOptions and trustAnchor into every page fetch`() {
        val opts = options()
        val seen = mutableListOf<RequestOptions>()
        val initial = initialRequest()
        val sender =
            object : Sender {
                override fun send(
                    request: Request,
                    options: RequestOptions,
                ): Response = error("AsyncPaginator must call sendAsync, not send")

                override fun sendAsync(
                    request: Request,
                    options: RequestOptions,
                    executor: Executor,
                ): CompletableFuture<Response> {
                    seen.add(options)
                    val body = if (request.url.query == null) "a,b" else ""
                    return CompletableFuture.completedFuture(textResponse(request, body))
                }
            }
        val paginator =
            AsyncPaginator(
                sender = sender,
                initialRequest = initial,
                strategy = PageNumberPaginationStrategy(itemsExtractor),
                options = opts,
                executor = Executor(Runnable::run),
            )

        assertEquals(listOf("a", "b"), paginator.collectAllAsync().get())
        assertEquals(listOf(opts, opts), seen, "the async paginator's options must reach the sender on every page")
        for (received in seen) {
            assertEquals(initial.url, received.trustAnchor, "every page must carry the seed request's trust anchor")
        }
    }
}
