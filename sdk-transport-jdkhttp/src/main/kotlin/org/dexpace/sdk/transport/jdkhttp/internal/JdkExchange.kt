/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.internal.closeQuietly
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpHeaders
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Optional
import java.util.concurrent.CompletableFuture
import javax.net.ssl.SSLSession

/**
 * One blocking exchange sent with `HttpClient.sendAsync`, whose [head] completes once the response's headers
 * arrive (TRANSPORT-31).
 *
 * The future `sendAsync` returns completes on `ForkJoinPool.commonPool()`, so a caller waiting on it would also
 * wait for a free thread of that pool, which the application may keep busy or be blocking on this very call. The
 * client calls the body handler as soon as it has the headers, on a thread of its own, so [head] completes there.
 * A failure before the headers, and a response the client returns without calling the handler (an unanswered
 * `CONNECT` 407), still arrive through that future.
 *
 * Whatever ends the wait first settles [head]; a response that arrives afterwards is closed (TRANSPORT-36).
 */
internal class JdkExchange(
    private val request: HttpRequest,
    private val supportsNativeCancel: Boolean,
) : HttpResponse.BodyHandler<InputStream> {
    val head: CompletableFuture<HttpResponse<InputStream>> = CompletableFuture()

    @Volatile
    private var inFlight: CompletableFuture<HttpResponse<InputStream>>? = null

    fun send(client: HttpClient) {
        val sent = client.sendAsync(request, this)
        inFlight = sent
        sent.whenComplete { response, error ->
            when {
                error != null -> head.completeExceptionally(error)
                response == null ->
                    head.completeExceptionally(IllegalStateException("JDK client delivered null response"))
                else -> deliver(response)
            }
        }
    }

    override fun apply(info: HttpResponse.ResponseInfo): HttpResponse.BodySubscriber<InputStream> {
        val subscriber = HttpResponse.BodySubscribers.ofInputStream()
        // `ofInputStream`'s body is complete from the start: the stream blocks its reader until bytes arrive.
        val body = subscriber.body.toCompletableFuture().join()
        deliver(ArrivedResponse(request, info, body))
        return subscriber
    }

    /**
     * Ends the exchange: fails [head] with [cause] and, on JDK 16 and later, cancels the exchange, or closes the
     * response body when the headers have arrived.
     */
    fun abort(cause: Throwable) {
        if (head.completeExceptionally(cause)) {
            if (supportsNativeCancel) {
                inFlight?.cancel(true)
            }
        } else {
            closeQuietly(arrivedBody())
        }
    }

    private fun deliver(arrived: HttpResponse<InputStream>) {
        // The handler and the future both deliver a response; only one that lost to a failure is nobody's.
        if (!head.complete(arrived) && arrivedBody() !== arrived.body()) {
            closeQuietly(arrived.body())
        }
    }

    private fun arrivedBody(): InputStream? = if (head.isCompletedExceptionally) null else head.getNow(null)?.body()

    /** The response as its headers describe it, before the client completes the one it returns. */
    private class ArrivedResponse(
        private val request: HttpRequest,
        private val info: HttpResponse.ResponseInfo,
        private val body: InputStream,
    ) : HttpResponse<InputStream> {
        override fun statusCode(): Int = info.statusCode()

        override fun request(): HttpRequest = request

        override fun previousResponse(): Optional<HttpResponse<InputStream>> = Optional.empty()

        override fun headers(): HttpHeaders = info.headers()

        override fun body(): InputStream = body

        override fun sslSession(): Optional<SSLSession> = Optional.empty()

        override fun uri(): URI = request.uri()

        override fun version(): HttpClient.Version = info.version()
    }
}
