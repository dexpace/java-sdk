/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.benchmarks

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.io.BufferedSource
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * Zero-allocation [ResponseBody] stub so every response returned in allocation benchmarks carries
 * a body without allocating per call.
 */
internal object ZeroAllocResponseBody : ResponseBody() {
    override fun mediaType(): MediaType? = null

    override fun contentLength(): Long = 0L

    override fun source(): BufferedSource =
        throw UnsupportedOperationException("ZeroAllocResponseBody carries no readable bytes")

    override fun close() {
        // Pre-built singleton stub; nothing to release.
    }
}

/**
 * Zero-allocation fake [HttpTransport] returning a single pre-built [Response] on every call so
 * the allocation gate measures only pipeline and engine overhead (SD-5).
 *
 * Mirrors the per-attempt contract of the reference transports by calling
 * [TransportFailures.checkBeforeSend], reading [Call.remainingTime] once, and registering one
 * pre-built [Call.onAbort] hook without allocating any per-call objects of its own.
 */
internal class ZeroAllocHttpTransport(
    private val response: Response,
) : HttpTransport {
    private val abortHook: Runnable = Runnable { }

    override fun execute(
        request: Request,
        call: Call,
    ): Response {
        TransportFailures.checkBeforeSend(call)
        call.remainingTime()
        call.onAbort(abortHook)
        return response
    }
}

/**
 * Zero-allocation fake [HttpTransport] whose [executeAsync] returns a single pre-completed
 * [CompletableFuture] so `transportDone` isolates SD-25's already-complete fast return (SD-5).
 */
internal class ZeroAllocCompletedAsyncTransport(
    private val response: Response,
) : HttpTransport {
    private val abortHook: Runnable = Runnable { }
    private val completed: CompletableFuture<Response> = CompletableFuture.completedFuture(response)

    override fun execute(
        request: Request,
        call: Call,
    ): Response {
        TransportFailures.checkBeforeSend(call)
        call.remainingTime()
        call.onAbort(abortHook)
        return response
    }

    override fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response> {
        TransportFailures.checkBeforeSendAsync(call)
        call.remainingTime()
        call.onAbort(abortHook)
        return completed
    }
}

/**
 * Single-threaded scripted [HttpTransport] cycling 302 (cross-origin) -> 503 (`Retry-After: 0`)
 * -> 200 for the `eventPath` benchmark scenario (SD-5).
 */
internal class ScriptedEventPathTransport(
    private val redirectResponse: Response,
    private val retryResponse: Response,
    private val okResponse: Response,
) : HttpTransport {
    private val abortHook: Runnable = Runnable { }
    private var step: Int = 0

    override fun execute(
        request: Request,
        call: Call,
    ): Response {
        TransportFailures.checkBeforeSend(call)
        call.remainingTime()
        call.onAbort(abortHook)
        val current = step
        return when (current) {
            0 -> {
                step = 1
                redirectResponse
            }
            1 -> {
                step = 2
                retryResponse
            }
            else -> {
                step = 0
                okResponse
            }
        }
    }
}
