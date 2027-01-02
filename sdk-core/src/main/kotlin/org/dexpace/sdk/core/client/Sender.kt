/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.pipeline.EventLoopCheck
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.wrapForeignCancellation
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.instrumentation.ContextSnapshot
import org.dexpace.sdk.core.instrumentation.MdcPropagator
import org.dexpace.sdk.core.instrumentation.closeAfter
import org.dexpace.sdk.core.internal.ExternalCompletionFuture
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.internal.closeUndeliveredResult
import org.dexpace.sdk.core.internal.reportFatal
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Caller-facing HTTP send seam implemented by [HttpPipeline], paginators, adapters, and caller
 * decorators (SD-14).
 *
 * Only [send] (`(Request, RequestOptions)`) is abstract so callers and tests can implement a
 * `Sender` with a single lambda. Default methods supply the `Request`-only sync overload,
 * cancellation-propagating `sendAsync` overloads backed by [ClaimableFutureTask], and response-handler
 * overloads that guarantee the response is closed on every exit.
 *
 * ## Executor requirement
 * The `sendAsync` overloads without an explicit [Executor] parameter use [executor]. If no
 * executor is configured (`executor() == null`), they fail fast with [IllegalStateException]
 * synchronously at the call site rather than returning a failed future.
 * ## Forwarding contract (SD-44)
 * A decorator or forwarding `Sender` implementation MUST pass [RequestOptions] through unchanged or
 * derive from it via [RequestOptions.newBuilder] so internal trust-anchor metadata (such as a
 * paginator's seed-origin anchor) is preserved. When filling in a default option, inspect
 * [Request.options] before supplying a fallback so options carried on the request are not
 * overwritten. Note that an [HttpPipeline] merges [Request.options] above its defaults and below
 * per-call [RequestOptions], whereas a custom `Sender` that is not a pipeline may ignore
 * [Request.options].
 */
public fun interface Sender {
    /**
     * Executes [request] synchronously with per-call [options].
     *
     * The caller owns the returned [Response] and MUST close it.
     *
     * @throws org.dexpace.sdk.core.errors.SdkException on transport, deadline, cancellation, HTTP
     *   error, or hook failure.
     */
    public fun send(
        request: Request,
        options: RequestOptions,
    ): Response

    /**
     * Executes [request] synchronously with [RequestOptions.EMPTY].
     *
     * @throws org.dexpace.sdk.core.errors.SdkException on transport, deadline, cancellation, HTTP
     *   error, or hook failure.
     */
    public fun send(request: Request): Response = send(request, RequestOptions.EMPTY)

    /**
     * Executes [request] asynchronously on [executor] with per-call [options].
     *
     * External completion of the returned future (including `cancel(false)`, `cancel(true)`,
     * `complete`, `completeExceptionally`, and `obtrude*`) aborts the in-flight work and closes
     * any response produced after completion.
     *
     * An implementation returns a future that supports `CompletableFuture`'s own methods, which the
     * SDK calls on it to cancel it and to read its state; one that refuses them, such as a stage
     * from `minimalCompletionStage()` cast to `CompletableFuture`, is not supported.
     *
     * Event-loop executors implementing Netty's `EventExecutorGroup` are rejected synchronously
     * with [IllegalStateException] (SD-53).
     *
     * A fatal [VirtualMachineError] thrown inside an asynchronous completion callback or scheduled
     * timer is delivered to that thread's uncaught-exception handler (which prints the error on the
     * standard JVM and terminates the process on Android) in addition to failing the future when
     * not already settled (`PIPE-57`).
     *
     * @throws IllegalStateException synchronously if [executor] is a rejected event-loop executor.
     */
    public fun sendAsync(
        request: Request,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<Response> {
        EventLoopCheck.checkExecutor(executor)
        return capturingMdc { mdcRestorer ->
            ClaimableFutureTask.submit(
                executor = executor,
                task = {
                    withRestoredMdc(mdcRestorer) {
                        EventLoopCheck.checkCurrentThread()
                        send(request, options)
                    }
                },
                forCaller = true,
            )
        }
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
     * and completes with the handler's result. The handler runs as a task on [executor] with the
     * caller's SLF4J MDC restored around it, so never inside this call on the calling thread unless
     * [executor] runs its tasks there.
     *
     * External completion of the returned future cancels the underlying call directly. A fatal
     * [VirtualMachineError] thrown during asynchronous hand-off after `sendAsync` has returned or
     * on another thread is delivered to that thread's uncaught-exception handler (terminating the
     * process on Android) (`PIPE-57`).
     */
    public fun <T> sendAsync(
        request: Request,
        handler: ResponseHandler<T>,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<T> {
        EventLoopCheck.checkExecutor(executor)
        return capturingMdc { mdcRestorer ->
            sendAsyncWithHandler(sendAsync(request, options, executor), handler, executor, mdcRestorer)
        }
    }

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

private inline fun <R> capturingMdc(block: (ContextSnapshot) -> CompletableFuture<R>): CompletableFuture<R> {
    val mdcRestorer =
        try {
            MdcPropagator.instance.capture()
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (t: Throwable) {
            val wrapped = wrapForeignCancellation(t)
            val reported =
                if (wrapped is IOException) {
                    wrapped.toSdkException(null, defaultReached = false)
                } else {
                    wrapped
                }
            return Futures.failed(reported)
        }
    return block(mdcRestorer)
}

private inline fun <R> withRestoredMdc(
    restorer: ContextSnapshot,
    block: () -> R,
): R {
    val scope = restorer.restore()
    var result: R? = null
    var failure: Throwable? = null
    try {
        result = block()
    } catch (t: Throwable) {
        failure = t
    }
    failure = scope.closeAfter(failure)
    if (failure != null) {
        throw closeSuppressing(result as? AutoCloseable, failure)
    }
    @Suppress("UNCHECKED_CAST")
    return result as R
}

/**
 * Applies [handler] once [inner] completes, always as a task on [executor]: so, unless [executor]
 * runs its tasks in place, never inline in `sendAsync` on its caller's thread (PIPE-42), and never
 * inside the completion of [inner], where a virtual-machine error the handler threw would be
 * recorded in a stage nobody reads instead of leaving the task (PIPE-57). An executor that throws
 * before running the task fails the future with what it threw and closes the response (ASYNC-2);
 * one that runs it and then throws leaves the handler's outcome in place. A virtual-machine error it,
 * or a handler it runs in place, throws while `sendAsync` attaches the handler is also rethrown to
 * that caller in place of the future, which is failed first: a handler still running then closes
 * its own result, and a result the future already holds is closed, as nobody receives either. A
 * send that failed or gave no response runs no handler, so it completes the future in place.
 *
 * A virtual-machine error caught once `sendAsync` has returned, or on another thread, from an
 * executor or from a handler it runs in place, is delivered to that thread's uncaught-exception
 * handler via [reportFatal], since `CompletableFuture.whenComplete` would otherwise swallow a
 * rethrow (PIPE-57).
 */
private fun <T> sendAsyncWithHandler(
    inner: CompletableFuture<Response>,
    handler: ResponseHandler<T>,
    executor: Executor,
    mdcRestorer: ContextSnapshot?,
): CompletableFuture<T> {
    val outer = HandlerFuture<T>(inner)
    val caller = Thread.currentThread()
    var attaching = true
    var callerError: VirtualMachineError? = null
    var callerResponse: Response? = null
    try {
        inner.whenComplete { response, error ->
            if (response == null) {
                completeWithoutHandler(outer, error)
            } else {
                try {
                    handOff(outer, handler, response, executor, mdcRestorer)
                } catch (vm: VirtualMachineError) {
                    if (Thread.currentThread() === caller && attaching) {
                        // On the caller's thread while attaching, capture and rethrow once
                        // `whenComplete` returns without also reporting to the uncaught handler.
                        callerError = vm
                        callerResponse = response
                    } else {
                        reportFatal(vm)
                    }
                }
            }
        }
    } finally {
        attaching = false
    }
    callerError?.let {
        // sendAsync throws in place of returning outer, so nobody receives it: fail it, so a handler
        // still running closes its own result, or close the result it already holds (SEAM-30).
        if (!outer.finishExceptionally(it)) {
            closeUndeliveredResult(outer, it, alreadyClosed = callerResponse)
        }
        throw it
    }
    return outer
}

/** Completes [outer] for a send that ran no handler: with its failure, or for a `null` response (ASYNC-1). */
private fun completeWithoutHandler(
    outer: HandlerFuture<*>,
    error: Throwable?,
) {
    if (error != null) {
        outer.finishExceptionally(normalizeHandlerError(Futures.unwrap(error)))
    } else {
        outer.finishExceptionally(IllegalStateException("Sender completed with null response"))
    }
}

/**
 * Runs [handler] on [response] as a task on [executor]. An executor that throws fails [outer] with
 * what it threw, a cancellation as a [TransportException] since no caller cancelled, and closes [response],
 * unless the task already began; the task does nothing if that happened first, so the response is
 * closed at most once however the executor misbehaves (ASYNC-5), and not at all by one that drops the
 * task unrun. A virtual-machine error is rethrown, also one the task threw when [executor] ran it in
 * place.
 */
private fun <T> handOff(
    outer: HandlerFuture<T>,
    handler: ResponseHandler<T>,
    response: Response,
    executor: Executor,
    mdcRestorer: ContextSnapshot?,
) {
    val claimed = AtomicBoolean(false)

    fun failUnlessClaimed(cause: Throwable) {
        if (claimed.compareAndSet(false, true)) {
            failHandlerAndCloseResponse(outer, response, cause)
        }
    }
    try {
        executor.execute {
            if (claimed.compareAndSet(false, true)) {
                runHandlerWithMdc(outer, handler, response, mdcRestorer)
            }
        }
    } catch (vm: VirtualMachineError) {
        failUnlessClaimed(vm)
        throw vm
    } catch (t: Throwable) {
        failUnlessClaimed(t)
    }
}

private fun <T> runHandlerWithMdc(
    outer: HandlerFuture<T>,
    handler: ResponseHandler<T>,
    response: Response,
    mdcRestorer: ContextSnapshot?,
) {
    if (mdcRestorer == null) {
        runHandler(outer, handler, response)
        return
    }
    val scope =
        try {
            mdcRestorer.restore()
        } catch (t: Throwable) {
            failHandlerAndCloseResponse(outer, response, t)
            return
        }
    var thrown: Throwable? = null
    try {
        runHandler(outer, handler, response)
    } catch (t: Throwable) {
        thrown = t
    }
    val failure = scope.closeAfter(thrown)
    if (failure != null) {
        throw failure
    }
}

private fun failHandlerAndCloseResponse(
    outer: HandlerFuture<*>,
    response: Response,
    primary: Throwable,
) {
    val closed = closeSuppressing(response, wrapForeignCancellation(primary))
    val reported = if (closed is VirtualMachineError) closed else normalizeHandlerError(closed)
    outer.finishExceptionally(reported)
    if (reported is VirtualMachineError) {
        throw reported
    }
}

private fun <T> runHandler(
    outer: HandlerFuture<T>,
    handler: ResponseHandler<T>,
    response: Response,
) {
    if (!outer.startHandling(response)) {
        closeQuietly(response)
        return
    }
    try {
        val value = invokeHandlerAndClose(outer, handler, response)
        if (!outer.finishNormally(value) && value is AutoCloseable && value !== response) {
            // The future was settled while the handler ran, by its caller or by sendAsync failing
            // it before rethrowing, so nobody receives this result: close it, as ClaimableFutureTask closes
            // its orphan (ASYNC-5).
            closeQuietly(value)
        }
    } catch (vm: VirtualMachineError) {
        outer.finishExceptionally(vm)
        throw vm
    } catch (t: Throwable) {
        outer.finishExceptionally(normalizeHandlerError(t))
    }
}

private fun <T> invokeHandlerAndClose(
    outer: HandlerFuture<T>,
    handler: ResponseHandler<T>,
    response: Response,
): T {
    val value =
        try {
            try {
                handler.handle(response)
            } finally {
                outer.stopHandling()
            }
        } catch (t: Throwable) {
            throw closeSuppressing(response, wrapForeignCancellation(t))
        }
    try {
        response.closeBody()
    } catch (t: Throwable) {
        val orphan = if (value is AutoCloseable && value !== response) value else null
        throw closeSuppressing(orphan, t)
    }
    return value
}

private fun normalizeHandlerError(error: Throwable): Throwable =
    when (error) {
        is CancellationException -> {
            val io = IOException("Response handler or call failed with cancellation", error)
            TransportException(io.message, io)
        }
        is IOException -> error.toSdkException()
        else -> error
    }

private class HandlerFuture<T>(
    private val inner: CompletableFuture<Response>,
) : ExternalCompletionFuture<T>() {
    /** The response the handler is reading, whose call has ended, so cancelling [inner] cannot reach it. */
    @Volatile
    private var handling: Response? = null

    /**
     * Begins the handling of [response], which settling this future from outside aborts until
     * [stopHandling] (PIPE-43). Returns `false` when it is settled already.
     */
    fun startHandling(response: Response): Boolean {
        // Set before the check, so a caller settling the future meanwhile sees it, or is seen here.
        handling = response
        if (isDone) {
            handling = null
            return false
        }
        return true
    }

    fun stopHandling() {
        handling = null
    }

    fun finishNormally(value: T): Boolean = completeInternal(value)

    fun finishExceptionally(ex: Throwable): Boolean = completeExceptionallyInternal(ex)

    override fun onExternalCompletion() = abortSend()

    private fun abortSend() {
        inner.cancel(true)
        handling?.fireAbortHandle()
    }
}
