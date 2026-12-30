/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Flow
import java.util.concurrent.TimeUnit

/**
 * `BodySubscribers.ofInputStream()` whose stream, closed before the body has ended, lets the client read a little
 * further and discards what arrives, so that a short body still leaves its connection usable (TRANSPORT-25).
 *
 * The client closes the connection of a body it is told to stop reading, or resets its HTTP/2 stream, and even an
 * empty body ends only some time after its headers arrive. So a caller that reads just the status, and a redirect
 * or a retry that drops the response, would often cost the call its connection. OkHttp discards for as long, but
 * on the closing thread; here the client reads on by itself, and only a body that has not ended by then is stopped.
 *
 * [onBody] gets the stream when the client asks for the body, on a thread of the client (not
 * `ForkJoinPool.commonPool()`) and before any of the body has to arrive.
 */
internal class DrainOnCloseBodySubscriber(
    private val onBody: (InputStream) -> Unit = {},
) : HttpResponse.BodySubscriber<InputStream> {
    private val delegate = HttpResponse.BodySubscribers.ofInputStream()
    private val ended = CompletableFuture<Unit>()

    @Volatile
    private var subscription: Flow.Subscription? = null

    @Volatile
    private var isClosed = false

    // Only `onNext` uses it, whose calls never overlap.
    private var drainedChunks = 0L

    // `ofInputStream`'s body is complete from the start: the stream blocks its reader until bytes arrive.
    private val stream: InputStream =
        object : FilterInputStream(delegate.body.toCompletableFuture().join()) {
            override fun close() {
                isClosed = true
                // Ends a read in progress on another thread, as closing the JDK's stream does, and keeps the subscription.
                delegate.onError(IOException("closed"))
                subscription?.let(::drainRemaining)
            }
        }

    override fun getBody(): CompletionStage<InputStream> {
        onBody(stream)
        return CompletableFuture.completedFuture(stream)
    }

    override fun onSubscribe(subscription: Flow.Subscription) {
        this.subscription = subscription
        if (!isClosed) {
            delegate.onSubscribe(subscription)
        }
        // Read again: the stream may have been closed meanwhile, before it could see the subscription.
        if (isClosed) {
            drainRemaining(subscription)
        }
    }

    override fun onNext(item: List<ByteBuffer>) {
        if (!isClosed) {
            delegate.onNext(item)
        } else if (++drainedChunks == MAX_DRAIN_CHUNKS) {
            // Now, not once the time is up: until it is stopped, an HTTP/2 client buffers up to 16 MB of a body nobody
            // asks for, and JDK 11 and older updates of 17 and 21 never give the connection's window that much back.
            subscription?.cancel()
        }
    }

    override fun onError(throwable: Throwable) {
        delegate.onError(throwable)
        ended.complete(Unit)
    }

    override fun onComplete() {
        delegate.onComplete()
        ended.complete(Unit)
    }

    private fun drainRemaining(subscription: Flow.Subscription) {
        if (!ended.isDone) {
            subscription.request(MAX_DRAIN_CHUNKS)
            ended.orTimeout(DRAIN_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS).exceptionally { subscription.cancel() }
        }
    }

    private companion object {
        /** Each read brings at most 16 KiB, the client's buffer, so a long body is stopped after 128 KiB. */
        const val MAX_DRAIN_CHUNKS: Long = 8L

        /** OkHttp's limit for the same discard. */
        const val DRAIN_TIMEOUT_MILLIS: Long = 100L
    }
}
