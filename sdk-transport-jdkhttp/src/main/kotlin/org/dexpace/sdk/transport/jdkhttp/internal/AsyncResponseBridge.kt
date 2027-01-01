/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.io.InputStream
import java.io.UncheckedIOException
import java.net.http.HttpResponse
import java.util.IdentityHashMap
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import org.dexpace.sdk.core.http.response.Response as SdkResponse

/**
 * Bridges a JDK `sendAsync` future into an SDK response future under [call] (SD-32, #394, #401):
 *
 *  1. **Unified classification** — failures delivered through [inFlight] route through
 *     [TransportFailures.classifyAsync] with [call], never silently falling back to an identity
 *     mapper (#401).
 *  2. **Runtime-aware cancellation** — cancelling the returned future cancels [inFlight] only when
 *     [supportsNativeCancel] is `true` (JDK 16+); on JDK 11–15, cancelling the native future first
 *     would complete it with [CancellationException] and prevent `whenComplete` from closing a
 *     late-arriving response (#243, TRANSPORT-36).
 *  3. **No leaked body** — any response arriving after the returned future has already settled
 *     (cancelled or completed) is closed immediately so its connection returns to the pool.
 */
internal fun bridgeAsyncResponse(
    inFlight: CompletableFuture<HttpResponse<InputStream>>,
    call: Call,
    supportsNativeCancel: Boolean = Runtime.version().feature() >= NATIVE_CANCEL_MIN_JDK,
    adapt: (HttpResponse<InputStream>) -> SdkResponse,
): CompletableFuture<SdkResponse> {
    val result = CompletableFuture<SdkResponse>()
    inFlight.whenComplete { jdkResponse, error ->
        when {
            error != null ->
                result.completeExceptionally(
                    TransportFailures.classifyAsync(normalizeTransportFailure(error), call),
                )
            jdkResponse == null ->
                result.completeExceptionally(IllegalStateException("JDK client delivered null response"))
            result.isDone -> closeQuietly(jdkResponse.body())
            call.isCancelled -> {
                val reported =
                    closeSuppressing(
                        jdkResponse.body(),
                        TransportFailures.classifyAsync(IOException("Call cancelled"), call),
                    )
                result.completeExceptionally(reported)
            }
            else -> {
                val adapted =
                    try {
                        adapt(jdkResponse)
                    } catch (t: Throwable) {
                        result.completeExceptionally(t)
                        return@whenComplete
                    }
                if (!result.complete(adapted)) {
                    closeQuietly(adapted)
                }
            }
        }
    }
    result.whenComplete { _, error ->
        if (error is CancellationException && supportsNativeCancel) {
            inFlight.cancel(true)
        }
    }
    return result
}

/**
 * Classifies [error], what a JDK `sendAsync` future failed with, on the thread that called `execute` and
 * awaited it. The JDK delivers it as it does to an async caller, but an interrupt of this thread is the
 * caller's own and ends the call whatever the failure's type (TRANSPORT-32).
 */
internal fun classifyExecutionFailure(
    error: ExecutionException,
    call: Call,
): Throwable {
    val cause = normalizeTransportFailure(error)
    val io = cause as? IOException ?: (cause as? UncheckedIOException)?.let { IOException(it.message, it) }
    return if (io != null && Thread.currentThread().isInterrupted) {
        TransportFailures.classify(io, call)
    } else {
        Futures.unwrap(TransportFailures.classifyAsync(cause, call))
    }
}

/**
 * Returns the original failure carried by a [BodyWriteFailure] in [error]'s cause chain, if any,
 * so non-`IOException` body failures propagate unchanged and non-retryable length-mismatch or
 * classified [org.dexpace.sdk.core.client.NetworkException]s keep their flags (TRANSPORT-18).
 * Otherwise unwraps [error] and turns the JDK client's own [InternalError] (raised when an HTTP/2
 * upload takes window just after the server's early answer closed its stream) into an
 * [IOException] (TRANSPORT-20).
 */
private fun normalizeTransportFailure(error: Throwable): Throwable {
    findBodyWriteFailure(error)?.let { return it.original }
    val cause = Futures.unwrap(error)
    return if (cause is InternalError) IOException(cause.message, cause) else cause
}

private fun findBodyWriteFailure(error: Throwable): BodyWriteFailure? {
    var cur: Throwable? = error
    val seen = IdentityHashMap<Throwable, Boolean>()
    while (cur != null && seen.put(cur, java.lang.Boolean.TRUE) == null) {
        if (cur is BodyWriteFailure) {
            return cur
        }
        cur = cur.cause
    }
    return null
}

internal const val NATIVE_CANCEL_MIN_JDK: Int = 16
