/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("CoroutineAdapters")

package org.dexpace.sdk.async.coroutines

import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.EventStream
import org.dexpace.sdk.core.http.sse.IncompleteEvent
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import org.dexpace.sdk.core.http.sse.events
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.abortExchange
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.internal.hasBufferedEvent
import org.dexpace.sdk.core.internal.withLockYielding
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Sends [request] asynchronously through [Sender.sendAsync] and suspends until the [Response]
 * arrives, using [executor] (defaulting to [Sender.executor], else `Dispatchers.IO.asExecutor()`).
 *
 * Cancellation propagates bidirectionally: cancelling the awaiting coroutine cancels the underlying
 * [CompletableFuture] (aborting the call), and cancelling the underlying future cancels the
 * coroutine. Any [Response] that completes after cancellation or cannot be delivered to the
 * coroutine is closed automatically so its connection is never leaked.
 *
 * Thread-bound diagnostic context (such as SLF4J MDC) is captured by the pipeline's built-in
 * context propagators on the calling thread when [Sender.sendAsync] runs.
 */
public suspend fun Sender.sendAwait(
    request: Request,
    options: RequestOptions = RequestOptions.EMPTY,
    executor: Executor = executor() ?: Dispatchers.IO.asExecutor(),
): Response {
    currentCoroutineContext().ensureActive()
    val future = sendAsync(request, options, executor)
    return awaitResponse(future)
}

/**
 * Returns a cold [Flow] of [ServerSentEvent]s produced by sending [request] on each collection.
 *
 * Each collection issues a fresh call through [sendAwait], reads events one at a time, and an error
 * response's body, on the sender's [Executor] (defaulting to `Dispatchers.IO.asExecutor()`, never the
 * collector's thread), honors downstream backpressure without eager read-ahead, and closes the
 * underlying [Response] on normal completion, failure, or cancellation (aborting any in-flight call
 * or blocked read). A non-2xx response fails the flow with its
 * [org.dexpace.sdk.core.errors.HttpException], and a 2xx response declaring an invalid or
 * non-`text/event-stream` `Content-Type` header fails with
 * [org.dexpace.sdk.core.serde.DeserializationException], closing the response either way.
 *
 * Keep-alive comments and bare `id:` lines are delivered with an empty [ServerSentEvent.data] list;
 * skip events where `event.data.isEmpty()` before decoding [ServerSentEvent.joinedData]. A [Flow]
 * tracks no `lastEventId` of its own — read [ServerSentEvent.id] directly when resuming.
 *
 * Each read is a task of its own on that executor: the flow holds no thread while the collector works, but
 * waits in the executor's queue before every read. When other calls keep that executor busy, collect from a
 * pipeline with one of its own (`pipeline.newBuilder().executor(streams).build()`).
 *
 * @param request The HTTP request to issue on each collection.
 * @param options Per-call request options.
 * @param incomplete How to handle a pending event without a trailing blank line at end of input;
 *   defaults to [IncompleteEvent.DISPATCH].
 */
public fun Sender.serverSentEvents(
    request: Request,
    options: RequestOptions = RequestOptions.EMPTY,
    incomplete: IncompleteEvent = IncompleteEvent.DISPATCH,
): Flow<ServerSentEvent> =
    flow {
        val callExecutor = executor() ?: Dispatchers.IO.asExecutor()
        val response = sendAwait(request, options, callExecutor)
        if (!response.status.isSuccessful) {
            failOnStatus(response, incomplete, callExecutor)
            return@flow
        }
        val stream = response.events(incomplete)
        stream.use { sse ->
            val iterator = sse.iterator()
            while (true) {
                // An event the last read already parsed needs no turn in the executor's queue.
                val event =
                    if (hasBufferedEvent(sse)) {
                        iterator.next()
                    } else {
                        readNextEvent(iterator, sse, callExecutor) ?: break
                    }
                emit(event)
            }
        }
    }

private suspend fun awaitResponse(future: CompletableFuture<Response>): Response =
    suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation {
            future.cancel(true)
        }
        future.whenComplete { response, error ->
            when {
                error != null -> {
                    val cause = Futures.unwrap(error)
                    if (cause is CancellationException) {
                        cont.cancel(cause)
                    } else if (cont.isActive) {
                        cont.resumeWithException(cause)
                    }
                }
                response != null ->
                    cont.resume(response) { _, orphaned, _ ->
                        closeQuietly(orphaned)
                    }
                cont.isActive -> cont.resumeWithException(IllegalStateException("Sender completed with null response"))
            }
        }
    }

/**
 * Fails the flow of a [response] that is no 2xx, reading and closing it on [executor] via
 * [events], where cancelling the flow aborts the read. A flow cancelled before that began closes
 * it here.
 */
private suspend fun failOnStatus(
    response: Response,
    incomplete: IncompleteEvent,
    executor: Executor,
) {
    val isClaimed = AtomicBoolean(false)
    try {
        runBlockingOnExecutor(executor, onCancel = { abortExchange(response) }) {
            if (isClaimed.compareAndSet(false, true)) {
                response.events(incomplete).close()
            }
        }
    } catch (t: Throwable) {
        if (isClaimed.compareAndSet(false, true)) {
            throw closeSuppressing(response, t)
        }
        throw t
    } finally {
        if (isClaimed.compareAndSet(false, true)) {
            closeQuietly(response)
        }
    }
}

private suspend fun readNextEvent(
    iterator: Iterator<ServerSentEvent>,
    stream: EventStream<ServerSentEvent>,
    executor: Executor,
): ServerSentEvent? =
    runBlockingOnExecutor(executor, onCancel = { closeQuietly(stream) }) {
        if (iterator.hasNext()) iterator.next() else null
    }

/**
 * Runs the blocking [task] on [executor] and suspends until it returns. Cancelling the coroutine
 * interrupts the thread running it and calls [onCancel], which must end a task that ignores
 * interrupts; a [task] not begun by then never runs.
 */
private suspend fun <T> runBlockingOnExecutor(
    executor: Executor,
    onCancel: () -> Unit,
    task: () -> T,
): T =
    suspendCancellableCoroutine { cont ->
        val state = WorkerCancellationState()
        val finished = AtomicBoolean(false)
        cont.invokeOnCancellation {
            state.cancelAndInterrupt()
            onCancel()
        }
        submitBlockingTask(executor, state, finished, task, cont)
    }

private fun <T> submitBlockingTask(
    executor: Executor,
    state: WorkerCancellationState,
    finished: AtomicBoolean,
    task: () -> T,
    cont: CancellableContinuation<T>,
) {
    try {
        executor.execute {
            executeBlockingTask(state, finished, task, cont)
        }
    } catch (vm: VirtualMachineError) {
        resumeFailureOnce(finished, cont, vm)
        throw vm
    } catch (t: Throwable) {
        resumeFailureOnce(finished, cont, t)
    }
}

private fun <T> executeBlockingTask(
    state: WorkerCancellationState,
    finished: AtomicBoolean,
    task: () -> T,
    cont: CancellableContinuation<T>,
) {
    if (!state.enterWorker()) {
        return
    }
    try {
        val result = task()
        if (finished.compareAndSet(false, true) && cont.isActive) {
            cont.resume(result)
        }
    } catch (vm: VirtualMachineError) {
        resumeFailureOnce(finished, cont, vm)
        throw vm
    } catch (t: Throwable) {
        resumeFailureOnce(finished, cont, t)
    } finally {
        state.exitWorker()
    }
}

private fun resumeFailureOnce(
    finished: AtomicBoolean,
    cont: CancellableContinuation<*>,
    error: Throwable,
) {
    if (finished.compareAndSet(false, true) && cont.isActive) {
        cont.resumeWithException(error)
    }
}

/**
 * Coordinates worker-thread registration and cancellation interrupt delivery without holding a
 * monitor or poisoning a pooled thread after the blocking task exits.
 */
private class WorkerCancellationState {
    private val lock = ReentrantLock()
    private var worker: Thread? = null
    private var cancelled = false
    private var deliveredInterrupt = false

    fun enterWorker(): Boolean =
        lock.withLockYielding {
            if (cancelled) {
                false
            } else {
                worker = Thread.currentThread()
                true
            }
        }

    fun exitWorker() {
        lock.withLockYielding {
            worker = null
            if (deliveredInterrupt) {
                Thread.interrupted()
            }
        }
    }

    fun cancelAndInterrupt() {
        lock.withLockYielding {
            cancelled = true
            val t = worker
            if (t != null && t !== Thread.currentThread() && !t.isInterrupted) {
                deliveredInterrupt = true
                t.interrupt()
            }
        }
    }
}
