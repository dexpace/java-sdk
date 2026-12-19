/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.MdcPropagator
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import java.io.IOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import org.dexpace.sdk.core.Builder as SdkBuilder

/**
 * Immutable HTTP execution pipeline implementing [Sender] over a single [HttpTransport] (SD-13,
 * SD-15, PIPE-10, PIPE-44, PIPE-45).
 *
 * An `HttpPipeline` owns no resources — it never closes its transport or shuts down any configured
 * executor or scheduler. Every call runs through one unified engine with per-call state held on
 * [Call] and its active coroutine frames.
 *
 * To nest one pipeline inside another as its transport, call [asTransport]. To derive a modified
 * copy without mutating this pipeline, call [newBuilder].
 *
 * ## Thread-safety
 * Instances are immutable after [Builder.build] and safe to share concurrently across threads.
 */
public class HttpPipeline private constructor(
    internal val plan: CallPlan,
) : Sender {
    /**
     * Executes [request] synchronously with per-call [options] merged on top of pipeline defaults.
     *
     * @throws IOException on transport, deadline, cancellation, or hook failure.
     */
    @Throws(IOException::class)
    override fun send(
        request: Request,
        options: RequestOptions,
    ): Response = sendInternal(request, options, parent = null)

    /**
     * Executes [request] asynchronously on [executor] through the suspend engine without holding a
     * thread across non-blocking transport stages or scheduled waits, capturing context once on the
     * calling thread through every registered [ContextPropagator] (SD-26, SD-47, SD-53, ASYNC-2,
     * CALL-10, PIPE-42).
     *
     * When a direct executor (`Runnable::run`) is supplied, resumptions run on the thread that
     * completed the stage or ran the scheduled task while still passing through [Executor.execute].
     *
     * Event-loop executors implementing Netty's `EventExecutorGroup` are rejected synchronously
     * with [IllegalStateException]; Reactor `NonBlocking` threads fail the returned future when the
     * first task executes. Note that a consumer shrinker renaming those third-party types, or a
     * custom wrapper forwarding to a Netty event loop, bypasses these class-name checks (SD-53).
     *
     * @throws IllegalStateException synchronously if [executor] is a rejected event-loop executor.
     */
    override fun sendAsync(
        request: Request,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<Response> {
        EventLoopCheck.checkExecutor(executor)
        val merged = plan.mergedDefaults.merge(options)
        val captured = CapturedContext.capture(plan.propagators, bindCallSpan = plan.hasCallSpan)
        val call =
            Call(
                id = Call.nextId(),
                options = merged,
                clock = plan.clock,
                trustRoot = request.url,
                parent = null,
                plan = plan,
                initialRequest = request,
                context = captured,
            )
        return AsyncDriver.start(call, executor)
    }

    /**
     * Returns the default [Executor] configured on this pipeline, or `null` if none was set.
     */
    override fun executor(): Executor? = plan.executor

    /**
     * Returns a new [Builder] seeded with this pipeline's handlers, slots, defaults, and settings
     * so callers can derive a variant without affecting this pipeline (PIPE-49).
     */
    public fun newBuilder(): Builder = Builder(plan.snapshot)

    /**
     * Exposes this pipeline as an [HttpTransport] for nesting inside another pipeline (SD-15,
     * PIPE-44, TRANSPORT-38).
     *
     * Calls made through the returned transport inherit the outer [Call]'s deadlines and report
     * [HttpTransport.canSend] identically to this pipeline's underlying transport.
     */
    public fun asTransport(): HttpTransport =
        object : HttpTransport {
            override fun execute(
                request: Request,
                call: Call,
            ): Response =
                sendInternal(
                    request = request,
                    options = RequestOptions.EMPTY,
                    parent = if (call === Call.NONE) null else call,
                )

            override fun canSend(url: URL): Boolean = plan.transport.canSend(url)
        }

    /**
     * Returns a deterministic multi-line description of this pipeline's transport, executors,
     * resolved handler orders, unmatched constraints, interceptors, and slots (SD-39).
     */
    public fun describe(): String = plan.describeText

    @Throws(IOException::class)
    internal fun sendInternal(
        request: Request,
        options: RequestOptions,
        parent: Call?,
    ): Response {
        val merged = plan.mergedDefaults.merge(options)
        if (plan.canUseFastPath && parent == null) {
            if (plan.eventSinks.isEmpty() && merged.timeout == null && merged.attemptTimeout == null) {
                return sendFastPath1(plan.transport, request)
            }
            return sendFastPath2(plan, request, merged, parent = null)
        }
        val call =
            Call(
                id = Call.nextId(),
                options = merged,
                clock = plan.clock,
                trustRoot = parent?.trustRoot ?: request.url,
                parent = parent,
                plan = plan,
                initialRequest = request,
                context = if (plan.hasCallSpan) CapturedContext.forCallSpanOnly() else CapturedContext.EMPTY,
            )
        return SyncDriver(call).runCall()
    }

    /**
     * Mutable builder for constructing an [HttpPipeline].
     *
     * Not thread-safe; confine to a single thread until [build] returns an immutable pipeline.
     */
    public class Builder internal constructor(
        private val transport: HttpTransport,
    ) : SdkBuilder<HttpPipeline> {
        private val entries = ArrayList<HandlerEntry>()
        private val propagators = ArrayList<ContextPropagator>()
        private val eventSinks = ArrayList<EventSink>()
        private var defaults: RequestOptions = RequestOptions.EMPTY
        private var executor: Executor? = null
        private var scheduler: ScheduledExecutorService? = null
        private var clock: Clock = Clock.SYSTEM
        private var redirectSlot: SlotStage? = null
        private var retrySlot: SlotStage? = null
        private var authSlot: SlotStage? = null
        private var loggingSlot: SlotStage? = null
        private var callSpanLifecycle: CallSpanLifecycle? = null
        private var allowedHeaderNames: Set<String> = EventRedactor.DEFAULT_ALLOWED_HEADER_NAMES
        private var allowedQueryParamNames: Set<String> = UrlRedactor.DEFAULT_ALLOWED
        private var anonymousSeq: Int = 0

        internal constructor(snapshot: BuilderSnapshot) : this(snapshot.transport) {
            entries.addAll(snapshot.entries)
            propagators.addAll(snapshot.propagators)
            eventSinks.addAll(snapshot.eventSinks)
            defaults = snapshot.defaults
            executor = snapshot.executor
            scheduler = snapshot.scheduler
            clock = snapshot.clock
            redirectSlot = snapshot.redirectSlot
            retrySlot = snapshot.retrySlot
            authSlot = snapshot.authSlot
            loggingSlot = snapshot.loggingSlot
            callSpanLifecycle = snapshot.callSpanLifecycle
            allowedHeaderNames = snapshot.allowedHeaderNames
            allowedQueryParamNames = snapshot.allowedQueryParamNames
        }

        /** Registers an inline [RequestHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onRequest(
            position: Position,
            order: Order = Order.NONE,
            hook: RequestHook,
        ): Builder {
            anonymousSeq += 1
            entries.add(HandlerEntry(position, HandlerKind.ON_REQUEST, order, hook, null, "anonymous#$anonymousSeq"))
            return this
        }

        /** Registers an inline [ResponseHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onResponse(
            position: Position,
            order: Order = Order.NONE,
            hook: ResponseHook,
        ): Builder {
            anonymousSeq += 1
            entries.add(HandlerEntry(position, HandlerKind.ON_RESPONSE, order, hook, null, "anonymous#$anonymousSeq"))
            return this
        }

        /** Registers an inline [FailureHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onFailure(
            position: Position,
            order: Order = Order.NONE,
            hook: FailureHook,
        ): Builder {
            anonymousSeq += 1
            entries.add(HandlerEntry(position, HandlerKind.ON_FAILURE, order, hook, null, "anonymous#$anonymousSeq"))
            return this
        }

        /** Registers an around-style [Interceptor] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun intercept(
            position: Position,
            order: Order = Order.NONE,
            interceptor: Interceptor,
        ): Builder {
            anonymousSeq += 1
            entries.add(
                HandlerEntry(position, HandlerKind.INTERCEPT, order, interceptor, null, "anonymous#$anonymousSeq"),
            )
            return this
        }

        /**
         * Merges [options] per field on top of any defaults already configured on this builder
         * (SD-16, PIPE-48).
         */
        public fun defaults(options: RequestOptions): Builder {
            defaults = defaults.merge(options)
            return this
        }

        /** Configures the default [Executor] used by `sendAsync` overloads that omit one. */
        public fun executor(executor: Executor): Builder {
            this.executor = executor
            return this
        }

        /**
         * Configures the [ScheduledExecutorService] used for non-blocking async retries and
         * deadline timers.
         *
         * Callers using a `ScheduledThreadPoolExecutor` are strongly encouraged to enable
         * `setRemoveOnCancelPolicy(true)` so cancelled timers are removed immediately.
         */
        public fun scheduler(scheduler: ScheduledExecutorService): Builder {
            this.scheduler = scheduler
            return this
        }

        /** Configures the [Clock] used for deadlines, sleeps, and timestamps. */
        public fun clock(clock: Clock): Builder {
            this.clock = clock
            return this
        }

        /**
         * Registers a [ContextPropagator] whose context is captured once on `sendAsync` and
         * restored around each engine segment after the built-in MDC propagator and before the
         * call span (SD-47, CALL-10).
         */
        public fun propagate(propagator: ContextPropagator): Builder {
            propagators.add(propagator)
            return this
        }

        /**
         * Registers an [EventSink] to receive observed pipeline events in registration order
         * (SD-70, EVT-3).
         */
        public fun eventSink(sink: EventSink): Builder {
            eventSinks.add(sink)
            return this
        }

        // ---- Internal slot configuration methods (SD-36, S4 Provisions) -----------------------

        @JvmSynthetic
        internal fun configureRedirectSlot(stage: SlotStage?): Builder {
            redirectSlot = stage
            return this
        }

        @JvmSynthetic
        internal fun configureRetrySlot(stage: SlotStage?): Builder {
            retrySlot = stage
            return this
        }

        @JvmSynthetic
        internal fun configureAuthSlot(stage: SlotStage?): Builder {
            authSlot = stage
            return this
        }

        @JvmSynthetic
        internal fun configureLoggingSlot(stage: SlotStage?): Builder {
            loggingSlot = stage
            return this
        }

        @JvmSynthetic
        internal fun configureCallSpan(lifecycle: CallSpanLifecycle?): Builder {
            callSpanLifecycle = lifecycle
            return this
        }

        @JvmSynthetic
        internal fun configureEventRedaction(
            allowedHeaders: Set<HttpHeaderName>,
            allowedQueryParams: Set<String>,
        ): Builder {
            allowedHeaderNames = allowedHeaders.mapTo(HashSet(allowedHeaders.size)) { it.caseInsensitiveName }
            allowedQueryParamNames = LinkedHashSet(allowedQueryParams)
            return this
        }

        /**
         * Validates ordering constraints, compiles the immutable [CallPlan], and returns the built
         * [HttpPipeline].
         *
         * @throws IllegalStateException if any ordering cycle or configuration problem is detected.
         */
        override fun build(): HttpPipeline {
            val problems = ArrayList<String>()
            val unmatched = ArrayList<String>()
            val nonBlockingTransport = isNonBlockingTransport(transport)
            val description = StringBuilder()
            description.append("HttpPipeline\n")
            description.append("  transport: ").append(transport.javaClass.simpleName)
                .append(if (nonBlockingTransport) " (transport non-blocking)" else " (transport blocking)")
                .append('\n')
            description.append("  executor: ").append(if (executor != null) "configured" else "none").append('\n')
            description.append("  scheduler: ").append(if (scheduler != null) "configured" else "none").append('\n')

            val callStage = resolvePosition(Position.CALL, problems, unmatched, description)
            val attemptStage = resolvePosition(Position.ATTEMPT, problems, unmatched, description)

            if (problems.isNotEmpty()) {
                problems.sort()
                throw IllegalStateException(
                    "Invalid HttpPipeline configuration:\n" + problems.joinToString("\n"),
                )
            }

            val stages = buildStageArray(callStage, attemptStage)
            val compiledPropagators = buildPropagatorArray()
            appendSlotsAndUnmatched(description, unmatched)

            val hasHandlers = callStage != null || attemptStage != null
            val hasSlots = redirectSlot != null || retrySlot != null || authSlot != null || loggingSlot != null
            val hasCallSpan = callSpanLifecycle != null
            val snapshot =
                BuilderSnapshot(
                    transport = transport,
                    entries = ArrayList(entries),
                    defaults = defaults,
                    executor = executor,
                    scheduler = scheduler,
                    clock = clock,
                    redirectSlot = redirectSlot,
                    retrySlot = retrySlot,
                    authSlot = authSlot,
                    loggingSlot = loggingSlot,
                    callSpanLifecycle = callSpanLifecycle,
                    propagators = ArrayList(propagators),
                    eventSinks = ArrayList(eventSinks),
                    allowedHeaderNames = allowedHeaderNames,
                    allowedQueryParamNames = allowedQueryParamNames,
                )
            val compiledSinks =
                if (eventSinks.isEmpty()) CallPlan.EMPTY_EVENT_SINKS else eventSinks.toTypedArray()
            val plan =
                CallPlan(
                    transport = transport,
                    executor = executor,
                    scheduler = scheduler,
                    clock = clock,
                    mergedDefaults = defaults,
                    stages = stages,
                    hasRetrySlot = retrySlot != null,
                    hasCallSpan = hasCallSpan,
                    callSpanLifecycle = callSpanLifecycle,
                    propagators = compiledPropagators,
                    canUseFastPath = !hasHandlers && !hasSlots && !hasCallSpan && !nonBlockingTransport,
                    describeText = description.toString(),
                    snapshot = snapshot,
                    eventSinks = compiledSinks,
                    allowedHeaderNames = allowedHeaderNames,
                    allowedQueryParamNames = allowedQueryParamNames,
                )
            return HttpPipeline(plan)
        }

        private fun isNonBlockingTransport(transport: HttpTransport): Boolean =
            try {
                transport.javaClass
                    .getMethod("executeAsync", Request::class.java, Call::class.java)
                    .declaringClass != HttpTransport::class.java
            } catch (_: NoSuchMethodException) {
                false
            }

        private fun buildPropagatorArray(): Array<ContextPropagator> {
            val mdc = MdcPropagator.instance
            if (mdc == null) {
                return propagators.toTypedArray()
            }
            return Array(1 + propagators.size) { index ->
                if (index == 0) mdc else propagators[index - 1]
            }
        }

        private fun resolvePosition(
            position: Position,
            problems: MutableList<String>,
            unmatched: MutableList<String>,
            description: StringBuilder,
        ): Stage.PositionStage? {
            val interceptors =
                resolveKind<Interceptor>(position, HandlerKind.INTERCEPT, problems, unmatched, description)
            val onRequest =
                resolveKind<RequestHook>(position, HandlerKind.ON_REQUEST, problems, unmatched, description)
            val onResponse =
                resolveKind<ResponseHook>(position, HandlerKind.ON_RESPONSE, problems, unmatched, description)
            val onFailure =
                resolveKind<FailureHook>(position, HandlerKind.ON_FAILURE, problems, unmatched, description)
            if (listOf(interceptors, onRequest, onResponse, onFailure).all { it.isEmpty() }) {
                return null
            }
            return Stage.PositionStage(
                position = position,
                interceptors = interceptors.toTypedArray(),
                onRequest = onRequest.toTypedArray(),
                onResponse = onResponse.toTypedArray(),
                onFailure = onFailure.toTypedArray(),
            )
        }

        @Suppress("UNCHECKED_CAST")
        private fun <T> resolveKind(
            position: Position,
            kind: HandlerKind,
            problems: MutableList<String>,
            unmatched: MutableList<String>,
            description: StringBuilder,
        ): List<T> {
            val nodes = ArrayList<OrderResolver.Node<T>>()
            for (i in entries.indices) {
                val e = entries[i]
                if (e.position == position && e.kind == kind) {
                    nodes.add(
                        OrderResolver.Node(
                            item = e.handler as T,
                            pluginId = e.pluginId,
                            label = e.label,
                            entryIndex = i,
                            regSeq = 0,
                            beforeIds = e.order.beforeIds,
                            afterIds = e.order.afterIds,
                        ),
                    )
                }
            }
            if (nodes.isEmpty()) {
                return emptyList()
            }
            val resolution = OrderResolver.resolve(nodes)
            for (u in resolution.unmatched) {
                unmatched.add("${position.name}.${kind.displayName}: ${u.describe()}")
            }
            if (resolution.cycleMembers.isNotEmpty()) {
                problems.add(
                    "Ordering cycle at ${position.name}.${kind.displayName}: " +
                        resolution.cycleMembers.joinToString(", "),
                )
            }
            description.append("  ").append(position.name).append('.').append(kind.displayName).append(":\n")
            for (resolved in resolution.ordered) {
                description.append("    - ").append(resolved.label)
                    .append(" (").append(resolved.reason).append(")\n")
            }
            return resolution.ordered.map { it.item }
        }

        private fun buildStageArray(
            callStage: Stage.PositionStage?,
            attemptStage: Stage.PositionStage?,
        ): Array<Stage> {
            val list = ArrayList<Stage>()
            if (callStage != null) {
                list.add(callStage)
            }
            redirectSlot?.let { list.add(Stage.SlotDescriptor(SlotKind.REDIRECT, it)) }
            retrySlot?.let { list.add(Stage.SlotDescriptor(SlotKind.RETRY, it)) }
            if (attemptStage != null) {
                list.add(attemptStage)
            }
            authSlot?.let { list.add(Stage.SlotDescriptor(SlotKind.AUTH, it)) }
            loggingSlot?.let { list.add(Stage.SlotDescriptor(SlotKind.LOGGING, it)) }
            list.add(Stage.TransportStage)
            return list.toTypedArray()
        }

        private fun appendSlotsAndUnmatched(
            description: StringBuilder,
            unmatched: List<String>,
        ) {
            val activeSlots = ArrayList<String>()
            redirectSlot?.let { activeSlots.add("Redirect: ${it.description}") }
            retrySlot?.let { activeSlots.add("Retry: ${it.description}") }
            authSlot?.let { activeSlots.add("Auth: ${it.description}") }
            loggingSlot?.let { activeSlots.add("Logging: ${it.description}") }
            description.append("  slots: ")
                .append(if (activeSlots.isEmpty()) "none" else activeSlots.joinToString(", "))
                .append('\n')
            if (unmatched.isNotEmpty()) {
                description.append("  unmatched constraints:\n")
                for (u in unmatched) {
                    description.append("    - ").append(u).append('\n')
                }
            }
        }
    }

    public companion object {
        /** Starts building a new [HttpPipeline] backed by [transport]. */
        @JvmStatic
        public fun builder(transport: HttpTransport): Builder = Builder(transport)
    }
}
