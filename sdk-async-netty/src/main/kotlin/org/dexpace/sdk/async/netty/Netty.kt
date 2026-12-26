/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("NettyAdapters")

package org.dexpace.sdk.async.netty

import io.netty.util.concurrent.EventExecutor
import io.netty.util.concurrent.Future
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.closeQuietly
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/**
 * Sends [request] asynchronously through [Sender.sendAsync] and mirrors the result onto a Netty
 * [Future] whose listeners fire on [promiseExecutor].
 *
 * The SDK call runs on [executor] when non-null, else [Sender.executor]. Because blocking engine
 * segments must never run on a Netty event loop, this adapter never falls back to
 * [promiseExecutor]: if neither [executor] nor [Sender.executor] is configured, or if the chosen
 * executor belongs to Netty's `EventExecutorGroup` hierarchy, [Sender.sendAsync] throws
 * [IllegalStateException] synchronously at the call site.
 *
 * Cancellation propagates bidirectionally: cancelling the returned Netty [Future] cancels the
 * underlying [CompletableFuture] (aborting the call), and cancelling the underlying future cancels
 * the Netty promise. Any [Response] that arrives after the promise can no longer accept it is
 * closed automatically so its connection is never leaked.
 *
 * Thread-bound diagnostic context (such as SLF4J MDC) is captured by the pipeline's built-in
 * context propagators on the calling thread when [Sender.sendAsync] runs.
 */
@JvmOverloads
public fun Sender.sendNetty(
    request: Request,
    promiseExecutor: EventExecutor,
    options: RequestOptions = RequestOptions.EMPTY,
    executor: Executor? = null,
): Future<Response> {
    val source =
        if (executor != null) {
            sendAsync(request, options, executor)
        } else {
            sendAsync(request, options)
        }
    return bridgeToNetty(source, promiseExecutor)
}

private fun bridgeToNetty(
    source: CompletableFuture<Response>,
    promiseExecutor: EventExecutor,
): Future<Response> {
    val promise = promiseExecutor.newPromise<Response>()
    source.whenComplete { response, error ->
        when {
            error != null -> {
                val cause = Futures.unwrap(error)
                if (cause is CancellationException) {
                    promise.cancel(false)
                } else {
                    promise.tryFailure(cause)
                }
            }
            response != null -> {
                if (!promise.trySuccess(response)) {
                    closeQuietly(response)
                }
            }
            else -> promise.tryFailure(IllegalStateException("Sender completed with null response"))
        }
    }
    promise.addListener { future ->
        if (future.isCancelled && !source.isDone) {
            source.cancel(true)
        }
    }
    return promise
}
