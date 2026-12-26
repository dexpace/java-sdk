/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.closeQuietly
import java.io.IOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Thread-safe test [HttpTransport] backed by a FIFO queue of scripted actions (responses,
 * failures, or custom handlers) with optional non-blocking [executeAsync] support.
 */
class FakeHttpTransport
    @JvmOverloads
    constructor(
        private val asyncMode: Boolean = false,
        private val canSendPredicate: (URL) -> Boolean = { true },
    ) : HttpTransport {
        private val lock = ReentrantLock()
        private val queue: ArrayDeque<(Request, Call) -> CompletionStage<Response>> = ArrayDeque()

        @Volatile
        private var defaultHandler: ((Request, Call) -> CompletionStage<Response>)? = null

        private val recorder = RequestRecorder()
        private val recordedCalls = CopyOnWriteArrayList<Call>()
        private val closes = AtomicInteger(0)

        /** Immutable snapshot of every [Request] received so far. */
        val requests: List<Request>
            get() = recorder.snapshot()

        /** Immutable snapshot of every [Call] received so far. */
        val calls: List<Call>
            get() = recordedCalls.toList()

        /** Total number of transport dispatches received so far. */
        val callCount: Int
            get() = recorder.callCount

        /** Alias for [callCount]. */
        val requestCount: Int
            get() = recorder.callCount

        /** Number of times [close] has been invoked. */
        val closeCount: Int
            get() = closes.get()

        /** Sets a fallback synchronous handler used whenever the script queue is empty. */
        fun respond(handler: (Request, Call) -> Response): FakeHttpTransport =
            apply {
                defaultHandler = { req, call ->
                    try {
                        CompletableFuture.completedFuture(handler(req, call))
                    } catch (t: Throwable) {
                        CompletableFuture<Response>().apply { completeExceptionally(t) }
                    }
                }
            }

        /** Enqueues a canned [MockResponse]. */
        fun enqueue(response: MockResponse): FakeHttpTransport =
            enqueueHandler { req, _ -> CompletableFuture.completedFuture(response.toResponse(req)) }

        /** Enqueues a [MockResponse] configured via DSL. */
        fun enqueue(build: MockResponse.Builder.() -> Unit): FakeHttpTransport =
            enqueue(MockResponse.Builder().apply(build).build())

        /** Enqueues a failure to be thrown (sync) or delivered via a failed stage (async). */
        fun enqueueFailure(error: Throwable): FakeHttpTransport =
            enqueueHandler { _, _ ->
                CompletableFuture<Response>().apply { completeExceptionally(error) }
            }

        /** Enqueues a synchronous handler invoked during [execute] (or completing [executeAsync]). */
        fun enqueueSync(handler: (Request, Call) -> Response): FakeHttpTransport =
            enqueueHandler { req, call ->
                try {
                    CompletableFuture.completedFuture(handler(req, call))
                } catch (t: Throwable) {
                    CompletableFuture<Response>().apply { completeExceptionally(t) }
                }
            }

        /** Enqueues a full async handler returning a [CompletionStage] of [Response]. */
        fun enqueueHandler(handler: (Request, Call) -> CompletionStage<Response>): FakeHttpTransport =
            apply {
                lock.withLock { queue.addLast(handler) }
            }

        @Throws(IOException::class)
        override fun execute(
            request: Request,
            call: Call,
        ): Response {
            TransportFailures.checkBeforeSend(call)
            val handler = recordAndDequeue(request, call)
            val answer = handler(request, call).toCompletableFuture()
            return try {
                call.await(answer)
            } catch (t: Throwable) {
                // As a real transport does, close a response that arrives once nobody waits for it.
                answer.whenComplete { late, _ -> closeQuietly(late) }
                throw t
            }
        }

        override fun executeAsync(
            request: Request,
            call: Call,
        ): CompletionStage<Response>? {
            if (!asyncMode) {
                return null
            }
            return try {
                TransportFailures.checkBeforeSend(call)
                val handler = recordAndDequeue(request, call)
                handler(request, call)
            } catch (t: Throwable) {
                CompletableFuture<Response>().apply { completeExceptionally(t) }
            }
        }

        override fun isNonBlocking(): Boolean = asyncMode

        override fun canSend(url: URL): Boolean = canSendPredicate(url)

        override fun close() {
            closes.incrementAndGet()
        }

        private fun recordAndDequeue(
            request: Request,
            call: Call,
        ): (Request, Call) -> CompletionStage<Response> {
            recorder.record(request)
            recordedCalls.add(call)
            return lock.withLock {
                queue.removeFirstOrNull()
                    ?: defaultHandler
                    ?: throw IllegalStateException(
                        "FakeHttpTransport: no response enqueued for request to ${request.url}",
                    )
            }
        }
    }
