/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.HeaderRedactor
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.SdkInfo
import java.io.IOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService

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
    @get:JvmSynthetic
    internal val plan: CallPlan,
) : Sender {
    /**
     * Executes [request] synchronously with per-call [options] merged on top of pipeline defaults.
     *
     * **No re-entrant sends (`PIPE-61`):** a handler (`RequestHook`, `ResponseHook`, `FailureHook`,
     * or `Interceptor`) MUST NOT call its own pipeline's `send` or `sendAsync`; re-entering runs
     * every plugin again (including `Auth`, which may be awaiting the handler's result). Use
     * [Call.sendSubrequest], [Call.detachedSideSender], or [Call.fork] for side work instead.
     *
     * @throws org.dexpace.sdk.core.errors.SdkException on transport, deadline, cancellation, HTTP
     *   error, or hook failure.
     */
    override fun send(
        request: Request,
        options: RequestOptions,
    ): Response = sendInternal(request, options, parent = null, forCaller = true)

    /**
     * Executes [request] asynchronously on [executor] through the suspend engine without holding a
     * thread across non-blocking transport stages or scheduled waits, capturing context once on the
     * calling thread through every registered [ContextPropagator] (SD-26, SD-47, SD-53, ASYNC-2,
     * CALL-10, PIPE-42).
     *
     * **No re-entrant sends (`PIPE-61`):** a handler MUST NOT call its own pipeline's `send` or
     * `sendAsync`; use [Call.sendSubrequest], [Call.detachedSideSender], or [Call.fork] for side work instead.
     *
     * When a direct executor (`Runnable::run`) is supplied, resumptions run on the thread that
     * completed the stage or ran the scheduled task while still passing through [Executor.execute].
     *
     * What a caller chains to the returned future without an executor of its own may run on the thread that
     * completes the future. For a call whose `timeout` passed while it was queued on [executor], that may
     * be a thread of the [Builder.scheduler], where blocking work can delay other timers, a second call's
     * `timeout` included: chain such work with the `*Async` methods and an executor.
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
    ): CompletableFuture<Response> = sendAsyncInternal(request, options, executor, forCaller = true)

    @JvmSynthetic
    internal fun sendAsyncInternal(
        request: Request,
        options: RequestOptions,
        executor: Executor,
        forCaller: Boolean,
    ): CompletableFuture<Response> {
        EventLoopCheck.checkExecutor(executor)
        val callLayer = request.options.merge(options)
        val merged = plan.mergedDefaults.merge(callLayer)
        val effectiveRequest = request.withOptions(callLayer)
        return AsyncDriver.capturing(plan, forCaller = forCaller) { captured ->
            val call =
                Call(
                    id = Call.nextId(),
                    options = merged,
                    clock = plan.clock,
                    trustRoot = merged.trustAnchor ?: effectiveRequest.url,
                    parent = null,
                    plan = plan,
                    initialRequest = effectiveRequest,
                    context = captured,
                    callExecutor = executor,
                    hasCapturedContext = true,
                )
            AsyncDriver.start(call, executor, forCaller = forCaller)
        }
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
    public fun newBuilder(): Builder = Builder.fromSnapshot(plan.snapshot)

    /**
     * Exposes this pipeline as an [HttpTransport] for nesting inside another pipeline (SD-15,
     * SD-45, PIPE-44, TRANSPORT-38).
     *
     * Calls made through the returned transport inherit the outer [Call]'s deadlines, cancellation,
     * trusted origins, and registered secrets (never trusting the received request's own origin
     * when invoked under a parent call) and report [HttpTransport.canSend] identically to this
     * pipeline's underlying transport. When this pipeline's underlying transport supports
     * non-blocking `executeAsync`, the returned transport exposes non-blocking `executeAsync` so
     * nested async pipelines neither pin threads nor deadlock single-threaded executors; otherwise
     * it inherits [HttpTransport]'s blocking default. Where the outer call holds its thread, being
     * blocking or inside an interceptor, this pipeline runs on that thread.
     *
     * Under an outer call, the `timeout` and `attemptTimeout` in this pipeline's own `defaults` do not
     * apply (CALL-4): set them on the outer pipeline or call.
     *
     * To add `Auth` to an existing pipeline, use `newBuilder().install(auth)` rather than nesting.
     * Under an outer pipeline with `Auth`, build this one without [Redirect]: its Redirect drops
     * `Authorization` on every hop (REDIR-7), and the outer `Auth` does not run again to restore it.
     */
    public fun asTransport(): HttpTransport =
        if (plan.transportIsNonBlocking) {
            AsyncPipelineTransport(this)
        } else {
            BlockingPipelineTransport(this)
        }

    /**
     * Returns a deterministic multi-line description of this pipeline's transport, executors,
     * installed plugins, resolved handler orders, interceptors, slots, unmatched constraints,
     * trusted origins, registered secret names, side pipeline, and any mismatch between an
     * installed `Idempotency` plugin's header and `Retry`'s `idempotencyHeader` (SD-39, SD-54,
     * PIPE-50, TRUST-2).
     */
    public fun describe(): String = plan.describeText

    override fun toString(): String = "HttpPipeline(transport=${describeTransportClass(plan.transport.javaClass)})"

    @JvmSynthetic
    @Throws(IOException::class)
    internal fun sendInternal(
        request: Request,
        options: RequestOptions,
        parent: Call?,
        forCaller: Boolean,
    ): Response {
        val callLayer = request.options.merge(options)
        val merged = plan.mergedDefaults.merge(callLayer)
        val effectiveRequest = request.withOptions(callLayer)
        if (canTakeFastPath(effectiveRequest, merged, parent)) {
            if (plan.eventSinks.isEmpty() && merged.timeout == null && merged.attemptTimeout == null) {
                return sendDirectPassthrough(plan.transport, effectiveRequest, forCaller)
            }
            return sendDirectWithCall(plan, effectiveRequest, merged, parent = null, forCaller = forCaller)
        }
        val trustRoot = parent?.trustRoot ?: merged.trustAnchor ?: effectiveRequest.url
        val call =
            Call(
                id = Call.nextId(),
                options = merged,
                clock = plan.clock,
                trustRoot = trustRoot,
                parent = parent,
                plan = plan,
                initialRequest = effectiveRequest,
                context = if (plan.hasCallSpan) CapturedContext.forCallSpanOnly() else CapturedContext.empty,
                callExecutor = parent?.callExecutor ?: plan.executor,
            )
        return try {
            SyncDriver(call).runCall()
        } catch (io: IOException) {
            throw if (forCaller) io.toSdkException(call) else io
        }
    }

    private fun canTakeFastPath(
        request: Request,
        merged: RequestOptions,
        parent: Call?,
    ): Boolean =
        plan.canUseFastPath && parent == null && merged.trustAnchor == null && Origin.hasValidOrigin(request.url)

    /**
     * Mutable builder for constructing an [HttpPipeline].
     *
     * Not thread-safe; confine to a single thread until [build] returns an immutable pipeline.
     * During [build], each installed [HttpPlugin.install] receives a dedicated install-scope
     * instance of this class that rejects application-only methods and closes once `install()`
     * returns (SD-35, PLUG-17).
     */
    public class Builder private constructor(
        private val transport: HttpTransport,
        private val installScope: InstallScopeState?,
    ) : SdkBuilder<HttpPipeline> {
        private val entries = ArrayList<BuilderEntry>()
        private val propagators = ArrayList<ContextPropagator>()
        private val eventSinks = ArrayList<EventSink>()
        private val trustedOrigins = LinkedHashSet<Origin>()
        private val secretHeaders = LinkedHashSet<HttpHeaderName>()
        private val secretQueryParameters = LinkedHashSet<String>()
        private var defaults: RequestOptions = RequestOptions.EMPTY
        private var executor: Executor? = null
        private var scheduler: ScheduledExecutorService? = null
        private var clock: Clock = Clock.SYSTEM
        private var redirectSlot: SlotStage? = null
        private var retrySlot: SlotStage? = null
        private var authSlot: SlotStage? = null
        private var tracingSlot: SlotStage? = null
        private var loggingSlot: SlotStage? = null
        private var callSpanLifecycle: CallSpanLifecycle? = null
        private var allowedHeaderNames: Set<String> = HeaderRedactor.defaultAllowedHeaderLowerNames
        private var allowedQueryParameterNames: Set<String> = UrlRedactor.DEFAULT_ALLOWED
        private var anonymousSeq: Int = 0

        private constructor(snapshot: BuilderSnapshot) : this(snapshot.transport, installScope = null) {
            entries.addAll(snapshot.entries)
            propagators.addAll(snapshot.propagators)
            eventSinks.addAll(snapshot.eventSinks)
            trustedOrigins.addAll(snapshot.trustedOrigins)
            secretHeaders.addAll(snapshot.secretHeaders)
            secretQueryParameters.addAll(snapshot.secretQueryParameters)
            anonymousSeq = snapshot.anonymousSeq
            defaults = snapshot.defaults
            executor = snapshot.executor
            scheduler = snapshot.scheduler
            clock = snapshot.clock
            redirectSlot = snapshot.redirectSlot
            retrySlot = snapshot.retrySlot
            authSlot = snapshot.authSlot
            tracingSlot = snapshot.tracingSlot
            loggingSlot = snapshot.loggingSlot
            callSpanLifecycle = snapshot.callSpanLifecycle
            allowedHeaderNames = snapshot.allowedHeaderNames
            allowedQueryParameterNames = snapshot.allowedQueryParameterNames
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
        public fun install(plugin: HttpPlugin): Builder =
            apply {
                requireApplicationBuilder("install")
                require(plugin.id.isNotBlank()) { "Plugin id must not be blank" }
                val existingIdx =
                    entries.indexOfFirst { it is BuilderEntry.PluginEntry && it.plugin.id == plugin.id }
                if (existingIdx >= 0) {
                    entries[existingIdx] = BuilderEntry.PluginEntry(plugin)
                } else {
                    entries.add(BuilderEntry.PluginEntry(plugin))
                }
            }

        /**
         * Removes any installed plugin whose [HttpPlugin.id] equals [pluginId] (SD-35, PLUG-1).
         *
         * Removing an absent id is a no-op. Application-only: throws [IllegalStateException] if
         * called on a plugin install scope.
         */
        public fun remove(pluginId: String): Builder =
            apply {
                requireApplicationBuilder("remove")
                entries.removeAll { it is BuilderEntry.PluginEntry && it.plugin.id == pluginId }
            }

        /** Registers an inline [RequestHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onRequest(
            position: Position,
            order: Order = Order.NONE,
            hook: RequestHook,
        ): Builder = apply { recordHandler("onRequest", position, HandlerKind.ON_REQUEST, order, hook) }

        /** Registers an inline [ResponseHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onResponse(
            position: Position,
            order: Order = Order.NONE,
            hook: ResponseHook,
        ): Builder = apply { recordHandler("onResponse", position, HandlerKind.ON_RESPONSE, order, hook) }

        /** Registers an inline [FailureHook] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun onFailure(
            position: Position,
            order: Order = Order.NONE,
            hook: FailureHook,
        ): Builder = apply { recordHandler("onFailure", position, HandlerKind.ON_FAILURE, order, hook) }

        /** Registers an around-style [Interceptor] at [position] with optional ordering [order]. */
        @JvmOverloads
        public fun intercept(
            position: Position,
            order: Order = Order.NONE,
            interceptor: Interceptor,
        ): Builder = apply { recordHandler("intercept", position, HandlerKind.INTERCEPT, order, interceptor) }

        /**
         * Adds [origin] to the pipeline's trusted-origin set (SD-40, TRUST-1, TRUST-10).
         *
         * Accepts an absolute `http` or `https` URL whose host is non-empty and holds no `'*'`
         * and whose authority passes RFC 3986 §3.2 validation. Only the normalized origin
         * `(scheme, host, effectivePort)` is retained; any userinfo, path, query, or fragment is
         * discarded.
         *
         * **Application-only:** plugins cannot widen the trusted set (`PLUG-17`, `TRUST-10`);
         * calling `addTrustedOrigin` on a plugin install scope always throws [IllegalStateException].
         *
         * @throws IllegalArgumentException if [origin] is relative, uses a scheme other than
         *   `http`/`https`, contains a wildcard host, or has an authority outside RFC 3986 §3.2.
         * @throws IllegalStateException if invoked on a plugin install scope.
         */
        public fun addTrustedOrigin(origin: String): Builder =
            apply {
                requireApplicationBuilder("addTrustedOrigin")
                trustedOrigins.add(Origin.parseTrustedOrigin(origin))
            }

        /**
         * Registers [name] as a secret header stripped from requests bound for untrusted origins
         * and redacted in logs and events (SD-41, TRUST-2, TRUST-6).
         *
         * Header names match case-insensitively (`Authorization`, `Proxy-Authorization`, and
         * `Cookie` are always registered as built-in secret headers).
         *
         * **Scope and limits (`TRUST-6`):**
         * - A header the caller sets itself (outside the built-in secret headers) is treated as a
         *   secret **only when its name is registered** via `addSecretHeader` or declared by an
         *   installed authenticator.
         * - The secret check covers **headers, query parameters, and URL userinfo**; a secret
         *   written into a **request body** (for example by a third-party handler) is outside the
         *   secret check's scope.
         *
         * @throws IllegalStateException if invoked on a closed plugin install scope.
         */
        public fun addSecretHeader(name: HttpHeaderName): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("addSecretHeader") { it.secretHeaders.add(name) }
                } else {
                    secretHeaders.add(name)
                }
            }

        /**
         * Registers [name] as a secret query parameter stripped from requests bound for untrusted
         * origins and redacted in logs and events (SD-41, TRUST-2).
         *
         * Matching compares query parameter names after UTF-8 percent-decoding and lower-casing
         * (the same normalization `UrlRedactor` applies), so registering `"api_key"` strips
         * `api_key`, `API_KEY`, and `api%5Fkey` while keeping all remaining query parameters
         * byte-exact.
         *
         * @throws IllegalArgumentException if [name] is blank.
         * @throws IllegalStateException if invoked on a closed plugin install scope.
         */
        public fun addSecretQueryParameter(name: String): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("addSecretQueryParameter") {
                        require(name.isNotBlank()) { "addSecretQueryParameter name must not be blank" }
                        it.secretQueryParameters.add(name)
                    }
                } else {
                    require(name.isNotBlank()) { "addSecretQueryParameter name must not be blank" }
                    secretQueryParameters.add(name)
                }
            }

        /**
         * Merges [options] per field on top of any defaults already configured on this builder
         * (SD-16, PIPE-48).
         *
         * Options carried on [Request.options] win over any pipeline default (a derived pipeline's
         * included), while per-call options passed to `send`/`sendAsync` or `remove(Retry.ID)`
         * overrule them.
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun defaults(options: RequestOptions): Builder =
            apply {
                requireApplicationBuilder("defaults")
                defaults = defaults.merge(options)
            }

        /**
         * Configures the default [Executor] used by `sendAsync` overloads that omit one.
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun executor(executor: Executor): Builder =
            apply {
                requireApplicationBuilder("executor")
                this.executor = executor
            }

        /**
         * Configures the [ScheduledExecutorService] used for non-blocking async retries and
         * deadline timers, including the `timeout` of a call still queued on its executor. A call that
         * has suspended needs a free executor thread to deliver its outcome, a timeout included.
         *
         * A queued call that times out may complete its future on a thread of this scheduler, which then
         * also runs what the caller chained to that future without an executor. Work there must not block.
         *
         * Callers using a `ScheduledThreadPoolExecutor` are strongly encouraged to enable
         * `setRemoveOnCancelPolicy(true)` so cancelled timers are removed immediately.
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun scheduler(scheduler: ScheduledExecutorService): Builder =
            apply {
                requireApplicationBuilder("scheduler")
                this.scheduler = scheduler
            }

        /**
         * Configures the [Clock] used for deadlines, sleeps, and timestamps.
         *
         * Application-only: throws [IllegalStateException] if called on a plugin install scope.
         */
        public fun clock(clock: Clock): Builder =
            apply {
                requireApplicationBuilder("clock")
                this.clock = clock
            }

        /**
         * Registers a [ContextPropagator] whose context is captured once on `sendAsync` and
         * restored around each engine segment after the built-in MDC propagator and before the
         * call span (SD-47, CALL-10).
         */
        public fun addContextPropagator(propagator: ContextPropagator): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("addContextPropagator") { it.propagators.add(propagator) }
                } else {
                    propagators.add(propagator)
                }
            }

        /**
         * Registers an [EventSink] to receive observed pipeline events in registration order
         * (SD-70, EVT-3).
         */
        public fun addEventSink(sink: EventSink): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("addEventSink") { it.eventSinks.add(sink) }
                } else {
                    eventSinks.add(sink)
                }
            }

        // ---- Internal slot configuration methods (SD-36) --------------------------------------

        @JvmSynthetic
        internal fun configureRedirectSlot(stage: SlotStage?): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("configureRedirectSlot") { it.redirectSlot = stage }
                } else {
                    redirectSlot = stage
                }
            }

        @JvmSynthetic
        internal fun configureRetrySlot(stage: SlotStage?): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("configureRetrySlot") { it.retrySlot = stage }
                } else {
                    retrySlot = stage
                }
            }

        @JvmSynthetic
        internal fun configureAuthSlot(stage: SlotStage?): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("configureAuthSlot") { it.authSlot = stage }
                } else {
                    authSlot = stage
                }
            }

        @JvmSynthetic
        internal fun configureTracingSlot(stage: SlotStage?): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("configureTracingSlot") { it.tracingSlot = stage }
                } else {
                    tracingSlot = stage
                }
            }

        @JvmSynthetic
        internal fun configureLoggingSlot(stage: SlotStage?): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("configureLoggingSlot") { it.loggingSlot = stage }
                } else {
                    loggingSlot = stage
                }
            }

        @JvmSynthetic
        internal fun configureCallSpan(lifecycle: CallSpanLifecycle?): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("configureCallSpan") { it.callSpanLifecycle = lifecycle }
                } else {
                    callSpanLifecycle = lifecycle
                }
            }

        @JvmSynthetic
        internal fun configureEventRedaction(
            allowedHeaderLowerNames: Set<String>,
            allowedQueryParamLowerNames: Set<String>,
        ): Builder =
            apply {
                if (installScope != null) {
                    installScope.mutateBuildState("configureEventRedaction") {
                        it.allowedHeaderNames = allowedHeaderLowerNames
                        it.allowedQueryParameterNames = allowedQueryParamLowerNames
                    }
                } else {
                    allowedHeaderNames = allowedHeaderLowerNames
                    allowedQueryParameterNames = allowedQueryParamLowerNames
                }
            }

        /**
         * Validates plugin metadata, dependencies, SDK version constraints, and handler ordering,
         * runs each plugin's [HttpPlugin.install] in `requiredPlugins`-topological order with an isolated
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

        override fun toString(): String =
            "HttpPipeline.Builder(transport=${describeTransportClass(transport.javaClass)})"

        @JvmSynthetic
        internal fun buildWithVersion(
            runningSdkVersion: String,
            logger: ClientLogger = defaultLogger,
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
                    tracingSlot = tracingSlot,
                    loggingSlot = loggingSlot,
                    callSpanLifecycle = callSpanLifecycle,
                    propagators = ArrayList(propagators),
                    eventSinks = ArrayList(eventSinks),
                    allowedHeaderNames = allowedHeaderNames,
                    allowedQueryParameterNames = allowedQueryParameterNames,
                    trustedOrigins = ArrayList(trustedOrigins),
                    secretHeaders = ArrayList(secretHeaders),
                    secretQueryParameters = ArrayList(secretQueryParameters),
                )
            val plan = PipelineCompiler.compile(snapshot, runningSdkVersion, logger)
            return HttpPipeline(plan)
        }

        private fun requireApplicationBuilder(methodName: String) {
            val scope = installScope ?: return
            error(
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
            if (installScope != null) {
                installScope.recordHandler(methodName, position, kind, order, handler)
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

        internal companion object {
            @JvmSynthetic
            internal fun create(
                transport: HttpTransport,
                installScope: InstallScopeState?,
            ): Builder = Builder(transport, installScope)

            @JvmSynthetic
            internal fun fromSnapshot(snapshot: BuilderSnapshot): Builder = Builder(snapshot)
        }
    }

    public companion object {
        private val defaultLogger: ClientLogger = ClientLogger(HttpPipeline::class.java)

        /**
         * Starts building a new [HttpPipeline] backed by [transport] with the built-in [Redirect]
         * and [Retry] plugins installed by default (SD-13, PIPE-47).
         *
         * Call `remove(Redirect.ID)` or `remove(Retry.ID)` to omit either default, or use
         * [Sender.of] for an empty pipeline with no plugins.
         */
        @JvmStatic
        public fun builder(transport: HttpTransport): Builder =
            Builder.create(transport, installScope = null)
                .install(Redirect.builder().build())
                .install(Retry.builder().build())

        @JvmSynthetic
        internal fun emptyBuilder(transport: HttpTransport): Builder = Builder.create(transport, installScope = null)
    }
}

/** Runs each task on the thread that hands it over (PIPE-58), where a call has no executor to run on. */
internal val directExecutor: Executor = Executor { it.run() }

private open class BlockingPipelineTransport(
    protected val pipeline: HttpPipeline,
) : HttpTransport {
    override fun isNonBlocking(): Boolean = false

    @Throws(IOException::class)
    override fun execute(
        request: Request,
        call: Call,
    ): Response {
        if (call === Call.NONE) {
            return pipeline.sendInternal(request, RequestOptions.EMPTY, parent = null, forCaller = false)
        }
        val nestedCall =
            Call(
                id = Call.nextId(),
                options = pipeline.plan.mergedDefaults.merge(request.options),
                clock = pipeline.plan.clock,
                trustRoot = call.trustRoot,
                parent = call,
                plan = pipeline.plan,
                initialRequest = request,
                context = if (pipeline.plan.hasCallSpan) CapturedContext.forCallSpanOnly() else CapturedContext.empty,
                callExecutor = call.callExecutor ?: pipeline.plan.executor,
            )
        val response = SyncDriver(nestedCall).runCall()
        // SD-45: register one onAbort hook on the outer attempt holding nestedCall directly
        // (never reading response.abortHandle when firing, since the outer engine overwrites
        // response.abortHandle with the outer call before delivering).
        call.onAbort { nestedCall.fireAbortHooks(finalAbort = true) }
        return response
    }

    override fun canSend(url: URL): Boolean = pipeline.plan.transport.canSend(url)
}

private class AsyncPipelineTransport(
    pipeline: HttpPipeline,
) : BlockingPipelineTransport(pipeline) {
    override fun isNonBlocking(): Boolean = true

    override fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response> {
        val plan = pipeline.plan
        if (call === Call.NONE) {
            return pipeline.sendAsyncInternal(
                request = request,
                options = RequestOptions.EMPTY,
                executor = plan.executor ?: directExecutor,
                forCaller = false,
            )
        }
        if (call.isSelfOrAncestorAborted()) {
            return Futures.failed(call.selfOrAncestorAbortException())
        }
        val exec = call.callExecutor ?: plan.executor ?: directExecutor
        EventLoopCheck.checkExecutor(exec)
        return AsyncDriver.capturing(plan, forCaller = false) { captured ->
            val nestedCall =
                Call(
                    id = Call.nextId(),
                    options = plan.mergedDefaults.merge(request.options),
                    clock = plan.clock,
                    trustRoot = call.trustRoot,
                    parent = call,
                    plan = plan,
                    initialRequest = request,
                    context = captured,
                    callExecutor = exec,
                    hasCapturedContext = true,
                )
            // TRUST-8 / CALL-7 / SD-45: cancel the nested call while in flight, and once it has
            // committed a response (where cancel is a no-op) still fire its abort hooks so an
            // outer abort or delivered-response handle aborts the nested exchange.
            call.onAbort {
                nestedCall.cancel(byDeadline = call.isCallDeadlineFlagSet() && !call.isCancelled)
                nestedCall.fireAbortHooks(finalAbort = true)
            }
            AsyncDriver.start(nestedCall, exec, forCaller = false)
        }
    }
}
