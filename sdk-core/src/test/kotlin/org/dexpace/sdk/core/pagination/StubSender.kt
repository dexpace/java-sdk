/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.Futures
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/**
 * Scripted [Sender] test double keyed by request URL, replacing the legacy `StubHttpClient` and
 * `StubAsyncHttpClient` fixtures (§6.10).
 *
 * Supports both synchronous completion (`completionExecutor == null`, exercising the trampoline's
 * already-done fast path) and deferred completion (`completionExecutor != null`, exercising async
 * callback re-arm). By default exposes a direct [defaultExecutor] (`Runnable::run`) so async
 * paginator tests can focus on paging behaviour without boilerplate; pass `defaultExecutor = null`
 * to test the no-executor failure path.
 */
internal class StubSender(
    private val completionExecutor: Executor? = null,
    private val defaultExecutor: Executor? = Executor(Runnable::run),
) : Sender {
    private val responders: MutableMap<String, (Request) -> Response> = LinkedHashMap()
    private val urls: MutableList<String> = ArrayList()
    private val recordedRequests: MutableList<Request> = ArrayList()
    private val recordedOptions: MutableList<RequestOptions> = ArrayList()

    fun on(
        url: String,
        responseBuilder: (Request) -> Response,
    ): StubSender {
        responders[url] = responseBuilder
        return this
    }

    /** All URLs received, in call order. */
    val receivedUrls: List<String> get() = urls.toList()

    /** All requests received, in call order. */
    val requests: List<Request> get() = recordedRequests.toList()

    /** All options received, in call order. */
    val receivedOptions: List<RequestOptions> get() = recordedOptions.toList()

    /** Number of HTTP calls executed. */
    val callCount: Int get() = urls.size

    override fun executor(): Executor? = defaultExecutor

    override fun send(
        request: Request,
        options: RequestOptions,
    ): Response {
        val url = request.url.toString()
        urls.add(url)
        recordedRequests.add(request)
        recordedOptions.add(options)
        val responder =
            responders[url]
                ?: error("StubSender: no canned response for URL: $url\nKnown: ${responders.keys}")
        return responder(request)
    }

    override fun sendAsync(
        request: Request,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<Response> {
        val url = request.url.toString()
        urls.add(url)
        recordedRequests.add(request)
        recordedOptions.add(options)
        val responder =
            responders[url]
                ?: error("StubSender: no canned response for URL: $url\nKnown: ${responders.keys}")
        val asyncExec = completionExecutor
        if (asyncExec == null) {
            return try {
                CompletableFuture.completedFuture(responder(request))
            } catch (t: Throwable) {
                Futures.failed(t)
            }
        }
        val future = CompletableFuture<Response>()
        asyncExec.execute {
            try {
                future.complete(responder(request))
            } catch (t: Throwable) {
                future.completeExceptionally(t)
            }
        }
        return future
    }
}
