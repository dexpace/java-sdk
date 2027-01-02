/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.errors.CallTimeoutException
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.pipeline.EventLoopCheck
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.wrapForeignCancellation
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.MdcPropagator
import org.dexpace.sdk.core.instrumentation.closeAfter
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.internal.reportFatal
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

/**
 * Asynchronous, strategy-driven paginator over a [Sender] — the non-blocking counterpart of
 * [Paginator].
 *
 * `AsyncPaginator` executes [initialRequest] through [sender]'s `sendAsync`, delegates each
 * response to [strategy], and drives the page-to-page walk through a trampolined chain of
 * [CompletableFuture]s. No thread blocks waiting on a page: each page is fetched, parsed, closed,
 * and delivered to the caller's consumer before the next page is requested. The same
 * [PaginationStrategy] and [Page] types back both [Paginator] and `AsyncPaginator`.
 *
 * ## Options and trust anchor
 *
 * Every page is sent with [initialRequest]'s [Request.options] layered underneath the page
 * request's own options (including the starting request of [forEachPageFromAsync]), and with
 * [initialRequest]'s URL set as the call's internal trust anchor (SD-44, TRUST-9, PAGE-37).
 * Cross-origin pages have built-in secret headers (`Authorization`, `Proxy-Authorization`,
 * `Cookie`) and URL userinfo stripped before dispatch, and non-`http(s)` targets or targets
 * refused by a pipeline transport's `canSend` end the stream (or fail [forEachPageFromAsync]
 * synchronously with [IllegalArgumentException]).
 *
 * ## Laziness, termination, and non-advancing cursors
 *
 * Exactly one HTTP exchange happens per page consumed, and the next page is fetched only after the
 * previous page has been delivered. The walk completes normally when [strategy] returns a page
 * with `nextRequest == null`, when [maxPages] pages have been fetched, or when an empty page leads
 * back to the request just sent, the walk's starting request, or [initialRequest]. If a non-empty
 * page leads back to one of those requests, that page is delivered first and the next step fails
 * the future with a [TransportException] naming the page number.
 *
 * ## Response lifecycle
 *
 * Each [Page] is a plain value holding no connection. The walk closes every response immediately
 * after [PaginationStrategy.parse] returns (or on any parse failure) before invoking the consumer,
 * and closes any staged response discarded after external cancellation or executor rejection.
 *
 * ## Consumer threading, executor requirement, and fatal errors
 *
 * The walk and every consumer invocation run on the walk's executor: [executor] when supplied,
 * otherwise [Sender.executor] (PAGE-29, SD-84). If neither provides an executor, starting a walk
 * fails synchronously with [IllegalStateException] before any exchange is dispatched. For a single
 * walk the consumer is never invoked concurrently, items are delivered one at a time in server
 * order, and the walk does not check the worker thread's interrupt flag (RETRY-47).
 *
 * Any wire or stream [IOException] fails the returned future with an
 * [org.dexpace.sdk.core.errors.SdkException]. A [VirtualMachineError] thrown by the strategy,
 * response close, consumer, or `sendAsync` fails the returned future and is also rethrown out of
 * the executor's task (or handed to the thread's uncaught-exception handler when raised inside a
 * `CompletableFuture` completion callback that would otherwise swallow it).
 *
 * The walk carries the context of the thread that started it to its page requests, the strategy,
 * and the consumer: the MDC, and with an [HttpPipeline] as [sender] whatever the pipeline's
 * registered [ContextPropagator][org.dexpace.sdk.core.instrumentation.ContextPropagator]s capture.
 *
 * ## Cancellation and stack safety
 *
 * Completing the returned future from outside (`cancel`, `complete`, `completeExceptionally`,
 * `orTimeout`) halts the walk and cancels any in-flight page exchange. Cancellation takes effect
 * at page granularity. Synchronously completed page futures are processed in a trampoline loop so
 * long runs of already-complete pages do not overflow the stack.
 *
 * @param T Element type yielded by the paginator.
 * @param P Concrete [Page] type yielded by [forEachPageAsync] and [forEachPageFromAsync].
 * @property sender Sender used to execute each page request via `sendAsync`.
 * @property initialRequest Seed request for page 1, template passed to [strategy], and origin
 *   trust anchor. Must not carry a one-shot body.
 * @property strategy Strategy that parses each response into [P].
 * @property maxPages Safety cap on total pages fetched. Defaults to `Long.MAX_VALUE`. Must be
 *   positive.
 * @property options Per-call overrides applied to every page fetch (layered above request
 *   options). Defaults to [RequestOptions.EMPTY].
 * @property executor Executor on which the walk and consumer run, or `null` to use
 *   [Sender.executor].
 */
public class AsyncPaginator<T, P : Page<T>>
    @JvmOverloads
    constructor(
        private val sender: Sender,
        private val initialRequest: Request,
        private val strategy: PaginationStrategy<P>,
        private val maxPages: Long = Long.MAX_VALUE,
        private val options: RequestOptions = RequestOptions.EMPTY,
        private val executor: Executor? = null,
    ) {
        private val pageOptions: RequestOptions = anchoredOptions(options, initialRequest)

        /**
         * Builds an unbounded paginator with no per-call options that runs on [executor]: the
         * arity a Java caller needs when its [sender] has no executor of its own.
         */
        public constructor(
            sender: Sender,
            initialRequest: Request,
            strategy: PaginationStrategy<P>,
            executor: Executor,
        ) : this(sender, initialRequest, strategy, Long.MAX_VALUE, RequestOptions.EMPTY, executor)

        init {
            requirePositiveMaxPages(maxPages)
            requireReplayableBody(initialRequest)
        }

        /**
         * Walks every item across every page, invoking [consumer] for each item in server-defined
         * order on the walk's executor.
         *
         * @throws IllegalStateException synchronously if neither this paginator nor [sender] has
         *   an executor configured, or if that executor is a rejected event-loop executor.
         */
        public fun forEachAsync(consumer: Consumer<in T>): CompletableFuture<Void> =
            startWalk(initialRequest, { page -> page.items.forEach(consumer::accept) }) { it.complete(null) }

        /**
         * Collects every item across every page into a single list in server-defined order.
         *
         * @throws IllegalStateException synchronously if neither this paginator nor [sender] has
         *   an executor configured, or if that executor is a rejected event-loop executor.
         */
        public fun collectAllAsync(): CompletableFuture<List<T>> {
            val items = ArrayList<T>()
            return startWalk(initialRequest, { page -> items.addAll(page.items) }) { it.complete(items) }
        }

        /**
         * Walks every page, invoking [consumer] for each materialized [Page] in server-defined
         * order on the walk's executor. Each page's HTTP response is already closed before
         * [consumer] runs, so pages may be retained safely.
         *
         * @throws IllegalStateException synchronously if neither this paginator nor [sender] has
         *   an executor configured, or if that executor is a rejected event-loop executor.
         */
        public fun forEachPageAsync(consumer: Consumer<in P>): CompletableFuture<Void> =
            startWalk(initialRequest, { page -> consumer.accept(page) }) { it.complete(null) }

        /**
         * Resumes an asynchronous page walk at a [Page.nextRequest] saved from an earlier walk of
         * this paginator, anchored to [initialRequest]'s origin trust rules and carrying
         * [initialRequest]'s [Request.options].
         *
         * @throws IllegalArgumentException synchronously if [request] carries a one-shot body or
         *   targets a URL refused by the origin/scheme rules or the pipeline transport's `canSend`.
         * @throws IllegalStateException synchronously if neither this paginator nor [sender] has
         *   an executor configured, or if that executor is a rejected event-loop executor.
         */
        public fun forEachPageFromAsync(
            request: Request,
            consumer: Consumer<in P>,
        ): CompletableFuture<Void> {
            val start = prepareResumeRequest(request, initialRequest, sender)
            return startWalk(start, { page -> consumer.accept(page) }) { it.complete(null) }
        }

        private fun resolveExecutor(): Executor {
            val resolved =
                executor ?: sender.executor()
                    ?: error(
                        "No executor configured for AsyncPaginator; pass an Executor to AsyncPaginator " +
                            "or use a Sender with a configured executor",
                    )
            EventLoopCheck.checkExecutor(resolved)
            return resolved
        }

        private fun <R> startWalk(
            start: Request,
            pageSink: (P) -> Unit,
            completeResult: (CompletableFuture<R>) -> Unit,
        ): CompletableFuture<R> {
            val walkExecutor = resolveExecutor()
            val captured =
                try {
                    captureContext()
                } catch (vm: VirtualMachineError) {
                    throw vm
                } catch (t: Throwable) {
                    return Futures.failed(toAsyncBoundaryFailure(wrapForeignCancellation(t), defaultReached = false))
                }
            val result = CompletableFuture<R>()
            Walk(start, pageSink, walkExecutor, captured, result, completeResult).start()
            return result
        }

        /** What a pipeline's own `sendAsync` would capture here; of any other sender only the MDC is known. */
        private fun captureContext(): CapturedContext {
            val propagators =
                (sender as? HttpPipeline)?.plan?.propagators
                    ?: arrayOf(MdcPropagator.instance)
            return CapturedContext.capture(propagators, bindCallSpan = false)
        }

        /**
         * Drives one independent walk. Single-call state; never reused across walk invocations.
         */
        private inner class Walk<R>(
            start: Request,
            private val pageSink: (P) -> Unit,
            private val walkExecutor: Executor,
            private val captured: CapturedContext,
            private val result: CompletableFuture<R>,
            private val completeResult: (CompletableFuture<R>) -> Unit,
        ) {
            private val state = PageWalk(initialRequest, strategy, maxPages, sender, start)
            private var lastSent: Request = start

            // Guards against re-entrant driving: a page future that completes synchronously
            // would otherwise recurse into the loop that scheduled it. We trampoline instead —
            // whichever stack frame owns the loop picks up the staged work.
            private val driving = AtomicBoolean(false)
            private val pendingResponse = AtomicReference<Response?>(null)

            // The sendAsync future for the page currently being fetched: null until the first
            // fetch, thereafter the most recently dispatched exchange (cancelling a settled future
            // is a harmless no-op). Written by the loop owner; read by the cancellation hook on a
            // possibly different thread, hence @Volatile.
            @Volatile
            private var inFlight: CompletableFuture<Response>? = null

            fun start() {
                result.whenComplete { _, _ -> inFlight?.cancel(true) }
                resume()
            }

            /**
             * Dispatches the trampoline loop onto [walkExecutor]. An executor that throws fails
             * the walk and closes any staged response unless the task already claimed it (PAGE-30).
             * A [VirtualMachineError] is also rethrown: on the first dispatch it propagates to the
             * caller; on a re-dispatch inside [step]'s completion callback, the callback hands it
             * to [reportFatal].
             */
            private fun resume() {
                val claimed = AtomicBoolean(false)

                fun failWalk(cause: Throwable) {
                    val staged =
                        if (claimed.compareAndSet(false, true)) {
                            pendingResponse.getAndSet(null)
                        } else {
                            null
                        }
                    val closed = closeSuppressing(staged, wrapForeignCancellation(cause))
                    val reported = toAsyncBoundaryFailure(closed, defaultReached = staged != null)
                    result.completeExceptionally(reported)
                    if (reported is VirtualMachineError) {
                        throw reported
                    }
                }
                try {
                    walkExecutor.execute {
                        if (claimed.compareAndSet(false, true)) {
                            runWalkTask()
                        }
                    }
                } catch (t: Throwable) {
                    failWalk(t)
                }
            }

            private fun runWalkTask() {
                val scope =
                    try {
                        captured.restore()
                    } catch (t: Throwable) {
                        failWalkTask(t)
                        return
                    }
                var thrown: Throwable? = null
                try {
                    drive()
                } catch (t: Throwable) {
                    thrown = t
                }
                val failure = scope.closeAfter(thrown) ?: thrown
                if (failure != null) {
                    failWalkTask(failure)
                }
            }

            private fun failWalkTask(cause: Throwable) {
                val staged = pendingResponse.getAndSet(null)
                driving.set(false)
                val closed = closeSuppressing(staged, wrapForeignCancellation(cause))
                val reported = toAsyncBoundaryFailure(closed)
                result.completeExceptionally(reported)
                if (reported is VirtualMachineError) {
                    throw reported
                }
            }

            /**
             * Trampoline loop running on [walkExecutor]. Each [step] advances the walk by one unit
             * of synchronously available work and reports [Step.CONTINUE], [Step.DONE], or
             * [Step.SUSPEND]. On `SUSPEND` the `driving` flag stays set for the completion
             * callback to clear before re-entering.
             */
            private fun drive() {
                if (!driving.compareAndSet(false, true)) {
                    return
                }
                var suspended = false
                try {
                    var outcome = step()
                    while (outcome == Step.CONTINUE) {
                        outcome = step()
                    }
                    suspended = outcome == Step.SUSPEND
                } finally {
                    if (!suspended) {
                        driving.set(false)
                    }
                }
            }

            /**
             * Performs one unit of synchronously available work on [walkExecutor]: parse and drain
             * a staged response, finish or fail the walk, or fetch the next page.
             */
            @Suppress("ReturnCount")
            private fun step(): Step {
                val staged = pendingResponse.getAndSet(null)
                if (staged != null) {
                    return drainStaged(staged)
                }
                if (result.isDone) {
                    completeResult(result)
                    return Step.DONE
                }
                val deferredFailure = state.failure
                if (deferredFailure != null) {
                    result.completeExceptionally(toAsyncBoundaryFailure(deferredFailure, defaultReached = false))
                    return Step.DONE
                }
                val request = state.nextRequest
                if (request == null) {
                    completeResult(result)
                    return Step.DONE
                }
                lastSent = request
                val responseFuture = fetchPage(state.prepareOutgoing(request))
                if (responseFuture.isDone) {
                    return if (stageResponse(responseFuture)) Step.CONTINUE else Step.DONE
                }
                responseFuture.whenComplete { _, _ ->
                    try {
                        if (stageResponse(responseFuture)) {
                            driving.set(false)
                            resume()
                        } else {
                            driving.set(false)
                        }
                    } catch (vm: VirtualMachineError) {
                        reportFatal(vm)
                    }
                }
                return Step.SUSPEND
            }

            /**
             * Handles the raw response staged in [pendingResponse] on [walkExecutor]: drops and
             * closes it if externally settled; otherwise parses and closes via [PageWalk.receive]
             * and delivers the materialized page to [pageSink].
             */
            @Suppress("ReturnCount")
            private fun drainStaged(staged: Response): Step {
                if (result.isDone) {
                    closeQuietly(staged)
                    return Step.DONE
                }
                val page: P =
                    try {
                        state.receive(lastSent, staged)
                    } catch (t: Throwable) {
                        val reported = toAsyncBoundaryFailure(t)
                        result.completeExceptionally(reported)
                        if (reported is VirtualMachineError) {
                            throw reported
                        }
                        return Step.DONE
                    }
                if (result.isDone) {
                    // Settled during parse: response was already closed by walk.receive (PAGE-26).
                    return Step.DONE
                }
                try {
                    pageSink(page)
                } catch (t: Throwable) {
                    val reported = toAsyncBoundaryFailure(t)
                    result.completeExceptionally(reported)
                    if (reported is VirtualMachineError) {
                        throw reported
                    }
                    return Step.DONE
                }
                return Step.CONTINUE
            }

            /**
             * Stages a completed response future for parsing and draining on [walkExecutor].
             * Returns `true` to continue driving, `false` if the future failed or produced no
             * response because the walk was already settled.
             */
            private fun stageResponse(future: CompletableFuture<Response?>): Boolean {
                val response: Response? =
                    try {
                        future.join()
                    } catch (t: Throwable) {
                        val reported = toAsyncBoundaryFailure(Futures.unwrap(t))
                        result.completeExceptionally(reported)
                        if (reported is VirtualMachineError) {
                            throw reported
                        }
                        return false
                    }
                if (response == null) {
                    return false
                }
                pendingResponse.set(response)
                return true
            }

            /**
             * Executes [request] through [sender]'s `sendAsync` and normalizes completion errors,
             * null responses, and late responses arriving after external settlement. Parsing runs
             * later inside [drive] on [walkExecutor] (PAGE-29).
             */
            private fun fetchPage(request: Request): CompletableFuture<Response?> {
                val sendFuture: CompletableFuture<Response> =
                    try {
                        sender.sendAsync(request, pageOptions, walkExecutor)
                    } catch (vm: VirtualMachineError) {
                        result.completeExceptionally(vm)
                        throw vm
                    } catch (t: Throwable) {
                        return Futures.failed(t)
                    }
                inFlight = sendFuture
                if (result.isDone) {
                    sendFuture.cancel(true)
                }
                return sendFuture.handle { response, error ->
                    if (error != null) {
                        throw Futures.unwrap(error)
                    }
                    if (response == null) {
                        error("Sender.sendAsync completed with a null Response")
                    }
                    if (result.isDone) {
                        closeQuietly(response)
                        null
                    } else {
                        response
                    }
                }
            }
        }
    }

/**
 * Converts an SPI/stream [IOException] at the [AsyncPaginator] boundary into an
 * [org.dexpace.sdk.core.errors.SdkException] without consulting the worker thread's interrupt flag
 * (RETRY-47).
 */
private fun toAsyncBoundaryFailure(
    error: Throwable,
    defaultReached: Boolean = true,
): Throwable {
    if (error !is IOException) {
        return error
    }
    val reached = (error as? NetworkException)?.mayHaveReachedServer ?: defaultReached
    return if (error is DeadlineExceededException) {
        CallTimeoutException(error.message, error, reached)
    } else {
        TransportException(error.message, error, reached)
    }
}

/** Outcome of a single step of [AsyncPaginator]'s trampoline loop. */
private enum class Step { CONTINUE, DONE, SUSPEND }
