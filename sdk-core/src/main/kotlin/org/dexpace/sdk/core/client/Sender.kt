/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.pipeline.EventLoopCheck
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.completeAsyncThroughOverrides
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Supplier

/**
 * Caller-facing HTTP send seam implemented by [HttpPipeline], paginators, adapters, and caller
 * decorators (SD-14).
 *
 * Only [send] (`(Request, RequestOptions)`) is abstract so callers and tests can implement a
 * `Sender` with a single lambda. Default methods supply the `Request`-only sync overload,
 * cancellation-propagating `sendAsync` overloads backed by [SdkTask], and response-handler
 * overloads that guarantee the response is closed on every exit.
 *
 * ## Executor requirement
 * The `sendAsync` overloads without an explicit [Executor] parameter use [executor]. If no
 * executor is configured (`executor() == null`), they fail fast with [IllegalStateException]
 * synchronously at the call site rather than returning a failed future.
 * ## Forwarding contract (SD-44)
 * A decorator or forwarding `Sender` implementation MUST pass [RequestOptions] through unchanged or
 * derive from it via [RequestOptions.newBuilder] so internal trust-anchor metadata (such as a
 * paginator's seed-origin anchor) is preserved.
 */
public fun interface Sender {
    /**
     * Executes [request] synchronously with per-call [options].
     *
     * The caller owns the returned [Response] and MUST close it.
     *
     * @throws IOException on transport, deadline, cancellation, or hook failure.
     */
    @Throws(IOException::class)
    public fun send(
        request: Request,
        options: RequestOptions,
    ): Response

    /**
     * Executes [request] synchronously with [RequestOptions.EMPTY].
     *
     * @throws IOException on transport, deadline, cancellation, or hook failure.
     */
    @Throws(IOException::class)
    public fun send(request: Request): Response = send(request, RequestOptions.EMPTY)

    /**
     * Executes [request] asynchronously on [executor] with per-call [options].
     *
     * External completion of the returned future (including `cancel(false)`, `cancel(true)`,
     * `complete`, `completeExceptionally`, and `obtrude*`) aborts the in-flight work and closes
     * any response produced after completion.
     *
     * Event-loop executors implementing Netty's `EventExecutorGroup` are rejected synchronously
     * with [IllegalStateException] (SD-53).
     *
     * @throws IllegalStateException synchronously if [executor] is a rejected event-loop executor.
     */
    public fun sendAsync(
        request: Request,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<Response> {
        EventLoopCheck.checkExecutor(executor)
        return SdkTask.submit(
            executor,
            {
                EventLoopCheck.checkCurrentThread()
                send(request, options)
            },
        )
    }

    /**
     * Executes [request] asynchronously on [executor] with per-call [options].
     *
     * @throws IllegalStateException synchronously if [executor] returns `null`.
     */
    public fun sendAsync(
        request: Request,
        options: RequestOptions,
    ): CompletableFuture<Response> = sendAsync(request, options, requireExecutor())

    /**
     * Executes [request] asynchronously on [executor] with [RequestOptions.EMPTY].
     *
     * @throws IllegalStateException synchronously if [executor] returns `null`.
     */
    public fun sendAsync(request: Request): CompletableFuture<Response> =
        sendAsync(request, RequestOptions.EMPTY, requireExecutor())

    /**
     * Executes [request] asynchronously on [executor], applies [handler] to the response, closes
     * the response on every exit (normal return, handler failure, or arrival after cancellation),
     * and completes with the handler's result. The handler never runs on the calling thread, unless
     * [executor] runs its tasks there.
     *
     * External completion of the returned future cancels the underlying call directly.
     */
    public fun <T> sendAsync(
        request: Request,
        handler: ResponseHandler<T>,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<T> = sendAsyncWithHandler(sendAsync(request, options, executor), handler, executor)

    /**
     * Executes [request] asynchronously on [executor] and transforms the response via [handler].
     *
     * @throws IllegalStateException synchronously if [executor] returns `null`.
     */
    public fun <T> sendAsync(
        request: Request,
        handler: ResponseHandler<T>,
        options: RequestOptions,
    ): CompletableFuture<T> = sendAsync(request, handler, options, requireExecutor())

    /**
     * Executes [request] asynchronously on [executor] with [RequestOptions.EMPTY] and transforms
     * the response via [handler].
     *
     * @throws IllegalStateException synchronously if [executor] returns `null`.
     */
    public fun <T> sendAsync(
        request: Request,
        handler: ResponseHandler<T>,
    ): CompletableFuture<T> = sendAsync(request, handler, RequestOptions.EMPTY, requireExecutor())

    /**
     * Returns the default [Executor] used by `sendAsync` overloads that omit one, or `null` when
     * none is configured.
     */
    public fun executor(): Executor? = null

    public companion object {
        /**
         * Returns an empty [HttpPipeline] backed directly by [transport], with no plugins
         * installed (SD-13, PIPE-47).
         */
        @JvmStatic
        public fun of(transport: HttpTransport): Sender = HttpPipeline.emptyBuilder(transport).build()
    }
}

private fun Sender.requireExecutor(): Executor =
    checkNotNull(executor()) {
        "No executor configured on this Sender; pass an Executor to sendAsync or configure one on the pipeline"
    }

/**
 * Applies [handler] once [inner] completes. A response that arrived before the handler was attached
 * would run it inline, on the thread calling `sendAsync`; it is handed to [executor] instead, so a
 * handler never blocks that caller (PIPE-42). An executor that throws fails the future with what it
 * threw and closes the response (ASYNC-2, PIPE-57). A failed send runs no handler, so it completes
 * the future with the call's own failure in place, as before.
 */
private fun <T> sendAsyncWithHandler(
    inner: CompletableFuture<Response>,
    handler: ResponseHandler<T>,
    executor: Executor,
): CompletableFuture<T> {
    val outer = HandlerFuture<T>(inner)
    val caller = Thread.currentThread()
    val attaching = AtomicBoolean(true)
    inner.whenComplete { response, error ->
        val inline = attaching.get() && Thread.currentThread() === caller
        if (inline && error == null && response != null) {
            try {
                executor.execute { applyHandler(outer, handler, response, null) }
            } catch (vm: VirtualMachineError) {
                closeQuietly(response)
                outer.finishExceptionally(vm)
                throw vm
            } catch (t: Throwable) {
                closeQuietly(response)
                outer.finishExceptionally(t)
            }
        } else {
            applyHandler(outer, handler, response, error)
        }
    }
    attaching.set(false)
    return outer
}

private fun <T> applyHandler(
    outer: HandlerFuture<T>,
    handler: ResponseHandler<T>,
    response: Response?,
    error: Throwable?,
) {
    when {
        error != null -> outer.finishExceptionally(normalizeHandlerError(Futures.unwrap(error)))
        response == null -> outer.finishExceptionally(IllegalStateException("Sender completed with null response"))
        outer.isDone -> closeQuietly(response)
        else ->
            try {
                val value = response.use { handler.handle(it) }
                if (!outer.finishNormally(value) && value is AutoCloseable) {
                    // The caller completed or cancelled the future while the handler ran, so
                    // nobody receives this result: close it, as SdkTask closes its orphan (ASYNC-5).
                    closeQuietly(value)
                }
            } catch (vm: VirtualMachineError) {
                outer.finishExceptionally(vm)
                throw vm
            } catch (t: Throwable) {
                outer.finishExceptionally(normalizeHandlerError(t))
            }
    }
}

private fun normalizeHandlerError(error: Throwable): Throwable =
    if (error is CancellationException) {
        IOException("Response handler or call failed with cancellation", error)
    } else {
        error
    }

private class HandlerFuture<T>(
    private val inner: CompletableFuture<Response>,
) : CompletableFuture<T>() {
    fun finishNormally(value: T): Boolean = super.complete(value)

    fun finishExceptionally(ex: Throwable): Boolean = super.completeExceptionally(ex)

    override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
        val changed = super.cancel(mayInterruptIfRunning)
        if (changed) {
            inner.cancel(true)
        }
        return changed
    }

    override fun complete(value: T): Boolean {
        val changed = super.complete(value)
        if (changed) {
            inner.cancel(true)
        }
        return changed
    }

    override fun completeExceptionally(ex: Throwable): Boolean {
        val changed = super.completeExceptionally(ex)
        if (changed) {
            inner.cancel(true)
        }
        return changed
    }

    override fun obtrudeValue(value: T) {
        super.obtrudeValue(value)
        inner.cancel(true)
    }

    override fun obtrudeException(ex: Throwable) {
        super.obtrudeException(ex)
        inner.cancel(true)
    }

    /** Overrides JDK 9+'s `completeAsync`, which bypasses the overrides above. */
    fun completeAsync(
        supplier: Supplier<out T>,
        executor: Executor,
    ): CompletableFuture<T> = completeAsyncThroughOverrides(this, supplier, executor)
}
