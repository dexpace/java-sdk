/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("ReactorAdapters")

package org.dexpace.sdk.async.reactor

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import org.dexpace.sdk.core.http.sse.ServerSentEventReader
import org.dexpace.sdk.core.http.sse.SseStream
import org.dexpace.sdk.core.internal.abortExchange
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.internal.requireSseSuccess
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import reactor.core.scheduler.Scheduler
import reactor.core.scheduler.Schedulers
import java.io.Closeable
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

private val BOUNDED_ELASTIC_EXECUTOR: Executor =
    Executor { command -> Schedulers.boundedElastic().schedule(command) }

/**
 * Wraps [Sender.sendAsync] in a cold [Mono]. Each subscription invokes [Sender.sendAsync] afresh on
 * the subscribing thread using [executor] if non-null, else [Sender.executor], else Reactor's
 * [Schedulers.boundedElastic].
 *
 * Cancellation propagates bidirectionally: disposing the [Mono] cancels the underlying
 * [java.util.concurrent.CompletableFuture] (aborting the call), and cancelling the underlying
 * future terminates the [Mono]. Any [Response] discarded by Reactor when disposal races completion
 * is closed via `doOnDiscard` so its connection is never leaked.
 *
 * ## Context propagation
 *
 * Thread-bound diagnostic context (such as SLF4J MDC) on the subscribing thread is captured per
 * subscription by the pipeline's built-in context propagators when [Sender.sendAsync] runs.
 * Mapping Reactor's `Context` into thread-locals requires an application-defined key mapping and
 * is deliberately out of scope here (tracked in `#567`).
 */
@JvmOverloads
public fun Sender.sendMono(
    request: Request,
    options: RequestOptions = RequestOptions.EMPTY,
    executor: Executor? = null,
): Mono<Response> =
    Mono.fromFuture {
        val callExecutor = executor ?: executor() ?: BOUNDED_ELASTIC_EXECUTOR
        sendAsync(request, options, callExecutor)
    }.doOnDiscard(Response::class.java) { response ->
        closeQuietly(response)
    }

/**
 * Returns a cold [Flux] of [ServerSentEvent]s backed by [Sender.sendAsync], issuing one call per
 * subscription and reading events lazily, and an error response's body, on [scheduler] (defaulting
 * to [Schedulers.boundedElastic], never the subscriber's thread).
 *
 * Downstream demand governs reading via [Flux.generate] with no eager read-ahead, and the
 * underlying [Response] is closed on normal completion, error, or cancellation (cancellation also
 * aborts any in-flight call or blocked read). A non-2xx response fails the [Flux], a 4xx or 5xx
 * with its `HttpException`, rather than read its body as events.
 *
 * As with [sendMono], thread-bound context on the subscribing thread is captured by the pipeline's
 * built-in propagators; Reactor `Context` to thread-local mapping is out of scope (`#567`).
 */
@JvmOverloads
public fun Sender.serverSentEvents(
    request: Request,
    options: RequestOptions = RequestOptions.EMPTY,
    scheduler: Scheduler = Schedulers.boundedElastic(),
): Flux<ServerSentEvent> {
    val callExecutor = executor() ?: schedulerExecutor(scheduler)
    return Flux.usingWhen(
        sendMono(request, options, callExecutor)
            .map { response -> prepareSseHandle(response) }
            .doOnDiscard(SseResponseHandle::class.java) { handle -> closeQuietly(handle) },
        { handle -> handle.toFlux(scheduler) },
        { handle -> closeHandleMono(handle) },
        { handle, _ -> closeHandleMono(handle) },
        { handle -> closeHandleMono(handle) },
    )
}

/**
 * Exposes a caller-owned [ServerSentEventReader] as a single-subscriber Reactor [Flux].
 *
 * Backpressure is honored via [Flux.generate]: the reader is polled at most once per unit of
 * downstream demand that finds no queued event. The [Flux] completes when
 * [ServerSentEventReader.next] returns `null`, propagates non-fatal [Exception]s as `onError`
 * without swallowing fatal [Error]s, and never closes the caller-owned source on any termination.
 * A second subscriber receives an [IllegalStateException] error signal.
 */
public fun ServerSentEventReader.toFlux(): Flux<ServerSentEvent> {
    val subscribed = AtomicBoolean(false)
    return Flux.defer {
        if (!subscribed.compareAndSet(false, true)) {
            Flux.error(
                IllegalStateException(
                    "ServerSentEventReader is single-subscriber; create a fresh reader per subscription",
                ),
            )
        } else {
            Flux.generate { sink ->
                val event =
                    try {
                        next()
                    } catch (e: Exception) {
                        // Do not swallow Error; only handle Exception subclasses.
                        sink.error(e)
                        return@generate
                    }
                if (event == null) {
                    sink.complete()
                } else {
                    sink.next(event)
                }
            }
        }
    }
}

private fun schedulerExecutor(scheduler: Scheduler): Executor = Executor { command -> scheduler.schedule(command) }

private fun prepareSseHandle(response: Response): SseResponseHandle {
    val body = response.body
    if (body === org.dexpace.sdk.core.http.response.ResponseBody.EMPTY || !response.status.isSuccessful) {
        return SseResponseHandle(stream = null, response = response)
    }
    return try {
        SseResponseHandle(stream = SseStream.of(body.source(), response), response = response)
    } catch (t: Throwable) {
        throw closeSuppressing(response, t)
    }
}

private fun closeHandleMono(handle: SseResponseHandle): Mono<Void> =
    Mono.fromRunnable {
        closeQuietly(handle)
    }

/** A [response] and the [stream] over its body, or no stream when it has no events to read. */
private class SseResponseHandle(
    private val stream: SseStream?,
    private val response: Response,
) : Closeable {
    /** Set by whichever closes a [response] with no stream: the read of its error body, or [close]. */
    private val isClaimed = AtomicBoolean(false)

    fun toFlux(scheduler: Scheduler): Flux<ServerSentEvent> {
        if (!response.status.isSuccessful) {
            return Mono.fromRunnable<ServerSentEvent> {
                if (isClaimed.compareAndSet(false, true)) {
                    requireSseSuccess(response)
                }
            }.subscribeOn(scheduler).flux()
        }
        val activeStream = stream ?: return Flux.empty()
        return Flux.generate<ServerSentEvent, Iterator<ServerSentEvent>>(
            { activeStream.iterator() },
            { iterator, sink ->
                val event =
                    try {
                        if (iterator.hasNext()) iterator.next() else null
                    } catch (e: Exception) {
                        sink.error(e)
                        return@generate iterator
                    }
                if (event == null) {
                    sink.complete()
                } else {
                    sink.next(event)
                }
                iterator
            },
        ).subscribeOn(scheduler)
    }

    override fun close() {
        if (stream != null) {
            stream.close()
        } else if (isClaimed.compareAndSet(false, true)) {
            response.close()
        } else {
            // The scheduler's thread reads the error body, or has, and closes it.
            abortExchange(response)
        }
    }
}
