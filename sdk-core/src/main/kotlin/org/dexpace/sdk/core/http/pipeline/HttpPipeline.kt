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
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.SdkInfo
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
     * Returns a new [Builder] seeded with this pipeline's plugin entries, handlers, defaults, and
     * settings so callers can derive a variant without affecting this pipeline (PIPE-49).
     *
     * Calling [Builder.build] on the derived builder shares the transport and plugin instances,
     * re-runs every plugin's [HttpPlugin.install] with a fresh install scope, and re-validates.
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
     * installed plugins, resolved handler orders, interceptors, slots, unmatched constraints,
     * trust policy, secret registry names, and side pipeline (SD-39).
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
     * During [build], each installed [HttpPlugin.install] receives a dedicated install-scope
     * instance of this class that rejects application-only methods and closes once `install()`
     * returns (SD-35, PLUG-17).
     */
    public class Builder internal constructor(
        private val transport: HttpTransport,
        private val installScope: InstallScopeState?,
    ) : SdkBuilder<HttpPipeline> {
        private val entries = ArrayList<BuilderEntry>()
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

        internal constructor(transport: HttpTransport) : this(transport, installScope = null)

        internal constructor(snapshot: BuilderSnapshot) : this(snapshot.transport, installScope = null) {
            entries.addAll(snapshot.entries)
            propagators.addAll(snapshot.propagators)
            eventSinks.addAll(snapshot.eventSinks)
            anonymousSeq = snapshot.anonymousSeq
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

        /**
         * Installs [plugin] onto this builder (SD-35, PLUG-1).
         *
         * If a plugin with the same [HttpPlugin.id] is already present, it is replaced in place so
         * its entry position is preserved; installing the same instance twice is idempotent and
         * leaves one entry.
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun install(plugin: HttpPlugin): Builder {
            requireApplicationBuilder("install")
            require(plugin.id.isNotBlank()) { "Plugin id must not be blank" }
            val existingIdx =
                entries.indexOfFirst { it is BuilderEntry.PluginEntry && it.plugin.id == plugin.id }
            if (existingIdx >= 0) {
                entries[existingIdx] = BuilderEntry.PluginEntry(plugin)
            } else {
                entries.add(BuilderEntry.PluginEntry(plugin))
            }
            return this
        }

        /**
         * Removes any installed plugin whose [HttpPlugin.id] equals [pluginId] (SD-35, PLUG-1).
         *
         * Removing an absent id is a no-op. Application-only: throws [IllegalStateException] if
         * called on a plugin install scope.
         */
        public fun remove(pluginId: String): Builder {
            requireApplicationBuilder("remove")
            entries.removeAll { it is BuilderEntry.PluginEntry && it.plugin.id == pluginId }
            return this
        }

        /** Registers an inline [RequestHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onRequest(
            position: Position,
            order: Order = Order.NONE,
            hook: RequestHook,
        ): Builder {
            recordHandler("onRequest", position, HandlerKind.ON_REQUEST, order, hook)
            return this
        }

        /** Registers an inline [ResponseHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onResponse(
            position: Position,
            order: Order = Order.NONE,
            hook: ResponseHook,
        ): Builder {
            recordHandler("onResponse", position, HandlerKind.ON_RESPONSE, order, hook)
            return this
        }

        /** Registers an inline [FailureHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onFailure(
            position: Position,
            order: Order = Order.NONE,
            hook: FailureHook,
        ): Builder {
            recordHandler("onFailure", position, HandlerKind.ON_FAILURE, order, hook)
            return this
        }

        /** Registers an around-style [Interceptor] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun intercept(
            position: Position,
            order: Order = Order.NONE,
            interceptor: Interceptor,
        ): Builder {
            recordHandler("intercept", position, HandlerKind.INTERCEPT, order, interceptor)
            return this
        }

        /**
         * Merges [options] per field on top of any defaults already configured on this builder
         * (SD-16, PIPE-48).
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun defaults(options: RequestOptions): Builder {
            requireApplicationBuilder("defaults")
            defaults = defaults.merge(options)
            return this
        }

        /**
         * Configures the default [Executor] used by `sendAsync` overloads that omit one.
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun executor(executor: Executor): Builder {
            requireApplicationBuilder("executor")
            this.executor = executor
            return this
        }

        /**
         * Configures the [ScheduledExecutorService] used for non-blocking async retries and
         * deadline timers.
         *
         * Callers using a `ScheduledThreadPoolExecutor` are strongly encouraged to enable
         * `setRemoveOnCancelPolicy(true)` so cancelled timers are removed immediately.
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun scheduler(scheduler: ScheduledExecutorService): Builder {
            requireApplicationBuilder("scheduler")
            this.scheduler = scheduler
            return this
        }

        /**
         * Configures the [Clock] used for deadlines, sleeps, and timestamps.
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun clock(clock: Clock): Builder {
            requireApplicationBuilder("clock")
            this.clock = clock
            return this
        }

        /**
         * Registers a [ContextPropagator] whose context is captured once on `sendAsync` and
         * restored around each engine segment after the built-in MDC propagator and before the
         * call span (SD-47, CALL-10).
         */
        public fun propagate(propagator: ContextPropagator): Builder {
            val scope = installScope
            if (scope != null) {
                scope.configureSlot("propagate") { it.propagators.add(propagator) }
            } else {
                propagators.add(propagator)
            }
            return this
        }

        /**
         * Registers an [EventSink] to receive observed pipeline events in registration order
         * (SD-70, EVT-3).
         */
        public fun eventSink(sink: EventSink): Builder {
            val scope = installScope
            if (scope != null) {
                scope.configureSlot("eventSink") { it.eventSinks.add(sink) }
            } else {
                eventSinks.add(sink)
            }
            return this
        }

        // ---- Internal slot configuration methods (SD-36, S4 Provisions) -----------------------

        @JvmSynthetic
        internal fun configureRedirectSlot(stage: SlotStage?): Builder {
            val scope = installScope
            if (scope != null) {
                scope.configureSlot("configureRedirectSlot") { it.redirectSlot = stage }
            } else {
                redirectSlot = stage
            }
            return this
        }

        @JvmSynthetic
        internal fun configureRetrySlot(stage: SlotStage?): Builder {
            val scope = installScope
            if (scope != null) {
                scope.configureSlot("configureRetrySlot") { it.retrySlot = stage }
            } else {
                retrySlot = stage
            }
            return this
        }

        @JvmSynthetic
        internal fun configureAuthSlot(stage: SlotStage?): Builder {
            val scope = installScope
            if (scope != null) {
                scope.configureSlot("configureAuthSlot") { it.authSlot = stage }
            } else {
                authSlot = stage
            }
            return this
        }

        @JvmSynthetic
        internal fun configureLoggingSlot(stage: SlotStage?): Builder {
            val scope = installScope
            if (scope != null) {
                scope.configureSlot("configureLoggingSlot") { it.loggingSlot = stage }
            } else {
                loggingSlot = stage
            }
            return this
        }

        @JvmSynthetic
        internal fun configureCallSpan(lifecycle: CallSpanLifecycle?): Builder {
            val scope = installScope
            if (scope != null) {
                scope.configureSlot("configureCallSpan") { it.callSpanLifecycle = lifecycle }
            } else {
                callSpanLifecycle = lifecycle
            }
            return this
        }

        @JvmSynthetic
        internal fun configureEventRedaction(
            allowedHeaders: Set<HttpHeaderName>,
            allowedQueryParams: Set<String>,
        ): Builder {
            val headers = allowedHeaders.mapTo(HashSet(allowedHeaders.size)) { it.caseInsensitiveName }
            val queryParams = LinkedHashSet(allowedQueryParams)
            val scope = installScope
            if (scope != null) {
                scope.configureSlot("configureEventRedaction") {
                    it.allowedHeaderNames = headers
                    it.allowedQueryParamNames = queryParams
                }
            } else {
                allowedHeaderNames = headers
                allowedQueryParamNames = queryParams
            }
            return this
        }

        /**
         * Validates plugin metadata, dependencies, SDK version constraints, and handler ordering,
         * runs each plugin's [HttpPlugin.install] in `requires`-topological order with an isolated
         * scope, compiles the immutable [CallPlan], and returns the built [HttpPipeline]
         * (SD-35, SD-36, SD-38, SD-39, PLUG-7..9, PLUG-15, PLUG-17).
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         *
         * @throws IllegalStateException if any configuration, dependency, SDK version, reserved id,
         * or ordering problem is detected (all collected and sorted in one exception).
         */
        override fun build(): HttpPipeline {
            requireApplicationBuilder("build")
            return buildWithVersion(SdkInfo.sdkVersion)
        }

        @JvmSynthetic
        internal fun buildWithVersion(
            runningSdkVersion: String,
            logger: ClientLogger? = resolveLogger(),
        ): HttpPipeline {
            requireApplicationBuilder("build")
            val snapshot =
                BuilderSnapshot(
                    transport = transport,
                    entries = ArrayList(entries),
                    anonymousSeq = anonymousSeq,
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
            val plan = PipelineCompiler.compile(snapshot, runningSdkVersion, logger)
            return HttpPipeline(plan)
        }

        private fun requireApplicationBuilder(methodName: String) {
            val scope = installScope ?: return
            throw IllegalStateException(
                "Plugin '${scope.pluginId}' cannot call '$methodName' on its install scope; " +
                    "'$methodName' is application-only.",
            )
        }

        private fun recordHandler(
            methodName: String,
            position: Position,
            kind: HandlerKind,
            order: Order,
            handler: Any,
        ) {
            val scope = installScope
            if (scope != null) {
                scope.recordHandler(methodName, position, kind, order, handler)
            } else {
                anonymousSeq += 1
                entries.add(
                    BuilderEntry.AnonymousHandlerEntry(
                        position = position,
                        kind = kind,
                        order = order,
                        handler = handler,
                        label = "anonymous#$anonymousSeq",
                    ),
                )
            }
        }
    }

    public companion object {
        private val defaultLogger: ClientLogger? by lazy(LazyThreadSafetyMode.PUBLICATION) {
            try {
                ClientLogger(HttpPipeline::class.java)
            } catch (_: LinkageError) {
                null
            }
        }

        @Volatile
        internal var loggerOverride: ClientLogger? = null

        internal fun resolveLogger(): ClientLogger? = loggerOverride ?: defaultLogger

        /** Starts building a new [HttpPipeline] backed by [transport]. */
        @JvmStatic
        public fun builder(transport: HttpTransport): Builder = Builder(transport)
    }
}
