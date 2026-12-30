/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.Sender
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
 * response to [strategy], and drives the page-to-page walk through a chain of
 * [CompletableFuture]s. No thread blocks waiting on a page: each page is fetched, parsed,
 * drained to the caller's consumer, and the next page is re-armed inside the future's
 * completion graph. The same wire conventions ([PaginationStrategy], [Page]) back both the
 * sync and async paginators, so a strategy written for [Paginator] works here unchanged.
 *
 * ## Trust anchor and cross-origin hygiene
 *
 * Every page is sent with [initialRequest]'s URL set as the call's internal trust anchor (SD-44,
 * TRUST-9, PAGE-37), so a cross-origin next page is untrusted by the pipeline: Auth skips it and
 * the secret check strips every registered secret. The paginator also strips built-in secret
 * headers (`Authorization`, `Proxy-Authorization`, `Cookie`) and URL userinfo itself before
 * dispatching a cross-origin or origin-less page (so even a non-pipeline `Sender` is protected),
 * keeps non-secret headers, and ends the stream on non-`http(s)` targets or targets refused by a
 * pipeline transport's `canSend` (PAGE-19, PAGE-23).
 *
 * ## Laziness and the fetch budget
 *
 * Iteration is page-lazy in the same sense as [Paginator]: exactly one HTTP exchange happens
 * per page consumed. A new page is fetched only after the previous page has been drained to
 * the consumer and the strategy reports a non-null next request. Empty pages still count
 * toward the [maxPages] budget.
 *
 * ## Termination
 *
 * The walk completes when any of:
 *
 * - the strategy returns a `null` next request (end of stream), or
 * - [maxPages] pages have been fetched (the safety cap), or
 * - the consumer throws, or a send/parse failure occurs (the result future completes
 *   exceptionally).
 *
 * ## Safety cap
 *
 * [maxPages] defaults to `Long.MAX_VALUE` (effectively unbounded). A misbehaving server that
 * never advances its paging cursor would otherwise drive an unbounded fetch loop. **Production
 * callers should set a finite cap.** The cap counts pages fetched (HTTP exchanges), not items.
 *
 * ## Response lifecycle
 *
 * Each [Page] holds the live transport [Response]. The paginator closes that response exactly
 * once per page: after the page has been drained to the consumer (page- or item-level), or, if
 * the page is dropped undrained because the walk was settled externally, when it is discarded.
 * A page whose strategy `parse(...)` throws or returns `null` is never built — its response is
 * closed inline on that exceptional path before the result future completes exceptionally.
 * Strategies MUST read everything they need synchronously inside `parse(...)` and MUST NOT retain
 * the response or its body past the call. A page's raw [Response] is open only while that page is
 * being delivered (see [forEachPageAsync]) — its body is typically already drained by the strategy,
 * so only per-page metadata is reliably readable there; [Page.items] and the derived metadata
 * outlive close.
 *
 * ## Consumer threading and executor requirement
 *
 * The walk and every consumer invocation run on the walk's executor: [executor] when supplied,
 * otherwise [Sender.executor] (PAGE-29, SD-84). If neither provides an executor, starting a walk
 * ([forEachAsync], [collectAllAsync], [forEachPageAsync]) fails synchronously with
 * [IllegalStateException] before any exchange is dispatched. For a single walk the consumer is
 * never invoked concurrently, items are delivered one at a time in server order, and the consumer
 * MUST NOT assume a particular thread of that executor. A consumer that throws aborts the walk and
 * surfaces through the result future. That holds for a virtual-machine error (out of memory, stack
 * overflow) too, and for one from the strategy's parse, a page's close or the send: the walk records
 * it in the result future and does not rethrow it on the executor's thread, as PIPE-57's rethrow
 * covers only the future `sendAsync` returns (#603). One the executor throws as the walk starts is
 * rethrown to the caller of the method that started it.
 *
 * The walk carries the context of the thread that started it to its page requests, the strategy and
 * the consumer: the MDC, and with an [HttpPipeline] as [sender] whatever the pipeline's registered
 * [ContextPropagator][org.dexpace.sdk.core.instrumentation.ContextPropagator]s capture. Pages are
 * sent from the executor, so a tracer sees the caller's current span as the parent of a page's call
 * span only when a propagator carries it.
 *
 * ## Cancellation
 *
 * Completing the future returned by [forEachAsync], [collectAllAsync], or [forEachPageAsync] from
 * the outside — `cancel(true)`, `cancel(false)`, `complete(...)`, `completeExceptionally(...)`,
 * `orTimeout(...)` — halts the walk: the driver fetches no further pages, and the page exchange
 * currently in flight is aborted by cancelling its `sendAsync` future (which aborts that call per
 * ASYNC-3 / SEAM-30). When the walk is cancelled while a page's call is in flight, a response that
 * call produces later never reaches the paginator — the call closes it (SEAM-30, PAGE-33).
 * Conversely, a page request already dispatched may still complete after the abort; if it completes
 * successfully the paginator closes and discards that response without invoking the strategy or
 * consumer.
 *
 * Cancellation takes effect at page granularity. If the result is settled while a page is
 * mid-drain, the items already being delivered from that page still reach the consumer — the
 * driver stops at the next page boundary rather than interrupting an in-progress drain. A page
 * that has been fetched but not yet drained when the result settles is dropped undrained and
 * closed.
 *
 * ## Stack safety
 *
 * The driver is trampolined: synchronously completed page futures (e.g. from an in-memory
 * fake sender, or a cache hit) are processed in a loop rather than via recursive
 * `thenCompose`, so a long run of already-complete pages does not overflow the stack.
 *
 * ## Thread-safety
 *
 * `AsyncPaginator` itself holds only immutable fields and is safe to share. Each call to
 * [forEachAsync] / [collectAllAsync] / [forEachPageAsync] starts an independent walk with its own
 * state.
 *
 * ## Java interop
 *
 * ```
 * AsyncPaginator<Item> paginator = new AsyncPaginator<>(sender, request, strategy);
 * paginator.forEachAsync(item -> handle(item))
 *          .thenRun(() -> done());
 * paginator.collectAllAsync().thenAccept(items -> ...);
 * // A sender with no executor of its own:
 * new AsyncPaginator<>(sender, request, strategy, executor).collectAllAsync();
 * ```
 *
 * @param T Element type yielded by the paginator.
 * @property sender Sender used to execute each page request via `sendAsync`.
 * @property initialRequest Request used to fetch the first page; also passed to the strategy
 *   as a template for building subsequent page requests and used as the trust anchor.
 * @property strategy Strategy that parses each response into a [PageResult].
 * @property maxPages Safety cap on the total number of pages (HTTP exchanges) the walk will
 *   fetch. Defaults to `Long.MAX_VALUE` (unbounded). Must be positive.
 * @property options Per-call overrides applied to every page fetch (passed to
 *   `Sender.sendAsync(request, options, executor)`). Each page is its own call, so `timeout`
 *   bounds each page, not the walk. Defaults to [RequestOptions.EMPTY].
 * @property executor Executor on which the walk and consumer run, or `null` to use
 *   [Sender.executor]. If both are `null`, starting a walk throws [IllegalStateException].
 */
public class AsyncPaginator<T>
    @JvmOverloads
    constructor(
        private val sender: Sender,
        private val initialRequest: Request,
        private val strategy: PaginationStrategy<T>,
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
            strategy: PaginationStrategy<T>,
            executor: Executor,
        ) : this(sender, initialRequest, strategy, Long.MAX_VALUE, RequestOptions.EMPTY, executor)

        init {
            requirePositiveMaxPages(maxPages)
        }

        /**
         * Walks every item across every page, invoking [consumer] for each item in server-defined
         * order on the walk's executor. The returned future completes (with `null`) once the walk
         * has terminated normally, or completes exceptionally if the send fails, a strategy
         * `parse` throws, or [consumer] throws.
         *
         * Each call starts a fresh walk from [initialRequest]. Cancelling (or otherwise
         * completing) the returned future halts the walk and aborts the in-flight page call.
         *
         * @param consumer Invoked once per item on the walk's executor.
         * @return A future that completes when the walk finishes.
         * @throws IllegalStateException synchronously if neither this paginator nor [sender] has
         *   an executor configured, or if that executor is a rejected event-loop executor.
         */
        public fun forEachAsync(consumer: Consumer<in T>): CompletableFuture<Void> =
            startWalk({ page -> page.items.forEach(consumer::accept) }) { it.complete(null) }

        /**
         * Collects every item across every page into a single list, in server-defined order.
         * The returned future completes with the accumulated list, or completes exceptionally
         * on send/parse failure. Cancelling the returned future directly halts the walk and
         * aborts any in-flight page exchange.
         *
         * Buffers all items in memory — prefer [forEachAsync] for large or unbounded result sets.
         *
         * @return A future that completes with all items.
         * @throws IllegalStateException synchronously if neither this paginator nor [sender] has
         *   an executor configured, or if that executor is a rejected event-loop executor.
         */
        public fun collectAllAsync(): CompletableFuture<List<T>> {
            val items = ArrayList<T>()
            return startWalk({ page -> items.addAll(page.items) }) { it.complete(items) }
        }

        /**
         * Walks every page, invoking [consumer] for each [Page] in server-defined order on the
         * walk's executor. The page passed to [consumer] is **live**: its [Page.response] is still
         * open for the duration of the callback, so per-page metadata (status, headers) is
         * readable. The body, however, is single-use and every shipped strategy drains it inside
         * `parse(...)` to materialize [Page.items], so it is typically already consumed — do not
         * rely on re-reading it. The driver closes the response immediately after `accept` returns,
         * so the consumer MUST NOT retain the page; [Page.items] and the derived metadata (status
         * code, headers, request) survive close.
         *
         * Cancellation, executor, and ordering semantics are identical to [forEachAsync].
         *
         * @param consumer Invoked once per page on the walk's executor, with the page live for
         *   the callback's duration.
         * @return A future that completes when the walk finishes.
         * @throws IllegalStateException synchronously if neither this paginator nor [sender] has
         *   an executor configured, or if that executor is a rejected event-loop executor.
         */
        public fun forEachPageAsync(consumer: Consumer<in Page<T>>): CompletableFuture<Void> =
            startWalk({ page -> consumer.accept(page) }) { it.complete(null) }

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
            pageSink: (Page<T>) -> Unit,
            completeResult: (CompletableFuture<R>) -> Unit,
        ): CompletableFuture<R> {
            val walkExecutor = resolveExecutor()
            val captured =
                try {
                    captureContext()
                } catch (vm: VirtualMachineError) {
                    throw vm
                } catch (t: Throwable) {
                    return Futures.failed(wrapForeignCancellation(t))
                }
            val result = CompletableFuture<R>()
            Walk(pageSink, walkExecutor, captured, result, completeResult).start()
            return result
        }

        /** What a pipeline's own `sendAsync` would capture here; of any other sender only the MDC is known. */
        private fun captureContext(): CapturedContext {
            val propagators =
                (sender as? HttpPipeline)?.plan?.propagators
                    ?: listOfNotNull(MdcPropagator.instance).toTypedArray()
            return CapturedContext.capture(propagators, bindCallSpan = false)
        }

        /**
         * Drives one independent walk. Single-call state; never reused across walk invocations.
         */
        private inner class Walk<R>(
            private val pageSink: (Page<T>) -> Unit,
            private val walkExecutor: Executor,
            private val captured: CapturedContext,
            private val result: CompletableFuture<R>,
            private val completeResult: (CompletableFuture<R>) -> Unit,
        ) {
            private var nextRequest: Request? = initialRequest
            private var pagesFetched: Long = 0L

            // Guards against re-entrant driving: a page future that completes synchronously
            // would otherwise recurse into the loop that scheduled it. We trampoline instead —
            // whichever stack frame owns the loop picks up the staged work.
            private val driving = AtomicBoolean(false)
            private val pendingResponse = AtomicReference<Response?>(null)

            // The sendAsync future for the page currently being fetched: null until the first
            // fetch, thereafter the most recently dispatched exchange (it is never reset to null,
            // so after a fetch settles it retains that now-completed future — cancelling it is a
            // harmless no-op). Written by the loop owner (in [fetchPage]); read by the
            // cancellation hook on a possibly different thread, hence @Volatile.
            @Volatile
            private var inFlight: CompletableFuture<Response>? = null

            fun start() {
                result.whenComplete { _, _ -> inFlight?.cancel(true) }
                resume()
            }

            /**
             * Dispatches the trampoline loop onto [walkExecutor]. An executor that throws, whether
             * a rejection (shut down or saturated) or anything else, fails the walk with what it
             * threw, unless the walk already ended (PAGE-30). The dispatch and its task claim the
             * loop once between them: if the executor threw before the task began, the dispatch
             * closes any staged response; if the task won, it finds the walk settled at its next
             * step and closes it, so no page is closed twice or dropped. A virtual-machine error is
             * also rethrown, which reaches a thread from the first dispatch only: a re-entry runs
             * inside a page's completion callback, where `CompletableFuture` records what it
             * throws (#602).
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
                    val reported = closeSuppressing(staged, wrapForeignCancellation(cause))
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
                val reported = closeSuppressing(staged, wrapForeignCancellation(cause))
                // Record in result without rethrowing out of the walk task (#603).
                result.completeExceptionally(reported)
            }

            /**
             * Trampoline loop running on [walkExecutor]. Each [step] advances the walk by one unit
             * of synchronously available work and reports back via [Step]: keep looping
             * ([Step.CONTINUE]), terminate ([Step.DONE]), or yield the loop to an async completion
             * callback ([Step.SUSPEND]). On `SUSPEND` the `driving` flag is left set — the callback
             * owns it and clears it before re-entering [drive] — so this frame must not clear it.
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
             * a staged response, finish the walk, or fetch the next page. A synchronously completed
             * fetch yields [Step.CONTINUE]; a genuinely pending fetch arms a completion callback
             * and yields [Step.SUSPEND].
             */
            private fun step(): Step {
                val staged = pendingResponse.getAndSet(null)
                if (staged != null) {
                    return drainStaged(staged)
                }
                val request = nextRequest
                if (request == null || result.isDone || pagesFetched >= maxPages) {
                    completeResult(result)
                    return Step.DONE
                }
                nextRequest = null
                val responseFuture = fetchPage(request)
                if (responseFuture.isDone) {
                    return if (stageResponse(responseFuture)) Step.CONTINUE else Step.DONE
                }
                responseFuture.whenComplete { _, _ ->
                    if (stageResponse(responseFuture)) {
                        driving.set(false)
                        resume()
                    }
                }
                return Step.SUSPEND
            }

            /**
             * Handles the raw response staged in [pendingResponse] on [walkExecutor]: if the result
             * was settled externally, drops and closes it without parsing; otherwise parses and
             * prepares the next request via [parseAndPrepareOrClose] and drains the page, unless
             * the result settled during the parse, which drops and closes the parsed page.
             */
            private fun drainStaged(staged: Response): Step {
                if (result.isDone) {
                    closeQuietly(staged)
                    return Step.DONE
                }
                val prepared: PreparedPage<T> =
                    try {
                        strategy.parseAndPrepareOrClose(staged, initialRequest, sender)
                    } catch (t: Throwable) {
                        result.completeExceptionally(t)
                        return Step.DONE
                    }
                if (result.isDone) {
                    // Settled during parse: the page is still undrained (PAGE-26).
                    closeQuietly(prepared.page)
                    return Step.DONE
                }
                return if (drainPage(prepared)) Step.CONTINUE else Step.DONE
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
                        result.completeExceptionally(Futures.unwrap(t))
                        return false
                    }
                if (response == null) {
                    return false
                }
                pendingResponse.set(response)
                return true
            }

            /**
             * Delivers a parsed page to the page sink, schedules the next request, and closes the
             * page's [Response] before completing [result] on any failure.
             */
            private fun drainPage(prepared: PreparedPage<T>): Boolean {
                var failure: Throwable? = null
                try {
                    pageSink(prepared.page)
                    nextRequest = prepared.nextRequest
                } catch (t: Throwable) {
                    failure = t
                }
                failure =
                    if (failure != null) {
                        closeSuppressing(prepared.page, failure)
                    } else {
                        try {
                            prepared.page.close()
                            null
                        } catch (t: Throwable) {
                            t
                        }
                    }
                if (failure != null) {
                    // Record in result without rethrowing out of the walk task (#603).
                    result.completeExceptionally(failure)
                    return false
                }
                return true
            }

            /**
             * Executes [request] through [sender]'s `sendAsync` and normalizes completion errors,
             * null responses, and late responses arriving after external settlement. Parsing runs
             * later inside [drive] on [walkExecutor] (PAGE-29).
             */
            private fun fetchPage(request: Request): CompletableFuture<Response?> {
                pagesFetched++
                val sendFuture: CompletableFuture<Response> =
                    try {
                        sender.sendAsync(request, pageOptions, walkExecutor)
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

/** Outcome of a single step of [AsyncPaginator]'s trampoline loop. */
private enum class Step { CONTINUE, DONE, SUSPEND }
