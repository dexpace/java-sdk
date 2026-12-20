/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.MdcPropagator
import org.dexpace.sdk.core.internal.UrlParts
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Per-install scope guard handed to [HttpPlugin.install] (SD-35, PLUG-17).
 *
 * Confines mutations made during one plugin's `install()` to that plugin's entry index and to the
 * current `build()` call's accumulators. Uses a [ReentrantLock] (non-pinning under Loom) so once
 * [close] returns, no concurrent or late call from any thread can mutate builder state.
 */
internal class InstallScopeState(
    val pluginId: String,
    val entryIndex: Int,
    val targetHandlers: MutableList<RegisteredHandler>,
    val targetSlots: BuildSlotAccumulator,
) {
    val lock: ReentrantLock = ReentrantLock()
    private var closed: Boolean = false
    private var regSeq: Int = 0

    fun recordHandler(
        methodName: String,
        position: Position,
        kind: HandlerKind,
        order: Order,
        handler: Any,
    ) {
        lock.withLock {
            checkOpen(methodName)
            val seq = regSeq
            regSeq += 1
            targetHandlers.add(
                RegisteredHandler(
                    position = position,
                    kind = kind,
                    order = order,
                    handler = handler,
                    pluginId = pluginId,
                    label = pluginId,
                    entryIndex = entryIndex,
                    regSeq = seq,
                ),
            )
        }
    }

    inline fun configureSlot(
        methodName: String,
        action: (BuildSlotAccumulator) -> Unit,
    ) {
        lock.withLock {
            checkOpen(methodName)
            action(targetSlots)
        }
    }

    fun close() {
        lock.withLock {
            closed = true
        }
    }

    private fun checkOpen(methodName: String) {
        check(!closed) {
            "Plugin '$pluginId' cannot call '$methodName' on its install scope after install() has returned."
        }
    }
}

/**
 * Mutable per-build accumulator seeded from direct application-builder registrations and updated
 * by plugins during their `install()` pass.
 */
@Suppress("LongParameterList")
internal class BuildSlotAccumulator(
    var redirectSlot: SlotStage?,
    var retrySlot: SlotStage?,
    var authSlot: SlotStage?,
    var loggingSlot: SlotStage?,
    var callSpanLifecycle: CallSpanLifecycle?,
    val propagators: MutableList<ContextPropagator>,
    val eventSinks: MutableList<EventSink>,
    var allowedHeaderNames: Set<String>,
    var allowedQueryParamNames: Set<String>,
    val secretHeaders: MutableList<HttpHeaderName>,
    val secretQueryParameters: MutableSet<String>,
)

/** Concrete handler registration produced during [HttpPipeline.Builder.build]. */
@Suppress("LongParameterList")
internal class RegisteredHandler(
    val position: Position,
    val kind: HandlerKind,
    val order: Order,
    val handler: Any,
    val pluginId: String?,
    val label: String,
    val entryIndex: Int,
    val regSeq: Int,
)

/**
 * Compiles [HttpPipeline.Builder] entries into an immutable [CallPlan]: validates plugins
 * (reserved ids, `requiresSdk`, missing `requires`, `requires` cycles), executes `install()` in
 * Kahn `requires`-topological order with isolated scopes, resolves handler ordering per
 * `(position, event)`, collects all problems sorted, and formats [HttpPipeline.describe]
 * (SD-35, SD-36, SD-38, SD-39).
 */
internal object PipelineCompiler {
    private const val UNKNOWN_SDK_VERSION: String = "unknown"

    private class IndexedPlugin(
        val entryIndex: Int,
        val plugin: HttpPlugin,
        val requires: Set<String>,
    )

    private class ResolvedPosition(
        val stage: Stage.PositionStage?,
        val interceptorLabels: List<String>,
        val eventDescriptions: List<Pair<String, List<OrderResolver.ResolvedEntry<Any>>>>,
    )

    internal fun compile(
        snapshot: BuilderSnapshot,
        runningSdkVersion: String,
        logger: ClientLogger?,
    ): CallPlan {
        val problems = ArrayList<String>()
        val unmatched = ArrayList<String>()
        val collectedHandlers = ArrayList<RegisteredHandler>()
        val buildSlots =
            BuildSlotAccumulator(
                redirectSlot = snapshot.redirectSlot,
                retrySlot = snapshot.retrySlot,
                authSlot = snapshot.authSlot,
                loggingSlot = snapshot.loggingSlot,
                callSpanLifecycle = snapshot.callSpanLifecycle,
                propagators = ArrayList(snapshot.propagators),
                eventSinks = ArrayList(snapshot.eventSinks),
                allowedHeaderNames = snapshot.allowedHeaderNames,
                allowedQueryParamNames = snapshot.allowedQueryParamNames,
                secretHeaders = ArrayList(snapshot.secretHeaders),
                secretQueryParameters = LinkedHashSet(snapshot.secretQueryParameters),
            )

        val indexedPlugins = extractPlugins(snapshot.entries)
        validateAndInstallPlugins(
            transport = snapshot.transport,
            indexedPlugins = indexedPlugins,
            runningSdkVersion = runningSdkVersion,
            logger = logger,
            problems = problems,
            collectedHandlers = collectedHandlers,
            buildSlots = buildSlots,
        )
        collectAnonymousHandlers(snapshot.entries, collectedHandlers)

        val callResolved = resolvePosition(Position.CALL, collectedHandlers, problems, unmatched)
        val attemptResolved = resolvePosition(Position.ATTEMPT, collectedHandlers, problems, unmatched)

        if (problems.isNotEmpty()) {
            problems.sort()
            throw IllegalStateException(
                "Invalid HttpPipeline configuration:\n" + problems.joinToString("\n"),
            )
        }

        return assembleCallPlan(
            snapshot = snapshot,
            indexedPlugins = indexedPlugins,
            callResolved = callResolved,
            attemptResolved = attemptResolved,
            buildSlots = buildSlots,
            unmatched = unmatched,
        )
    }

    @Suppress("LongParameterList")
    private fun assembleCallPlan(
        snapshot: BuilderSnapshot,
        indexedPlugins: List<IndexedPlugin>,
        callResolved: ResolvedPosition,
        attemptResolved: ResolvedPosition,
        buildSlots: BuildSlotAccumulator,
        unmatched: List<String>,
    ): CallPlan {
        val compiledSecretHeaders = compileSecretHeaders(buildSlots.secretHeaders)
        val compiledSecretHeaderNames =
            compiledSecretHeaders.mapTo(HashSet(compiledSecretHeaders.size)) { it.caseInsensitiveName }
        val compiledSecretQueryParams = UrlParts.normalizeQueryParamNames(buildSlots.secretQueryParameters)
        val compiledTrustedOrigins =
            if (snapshot.trustedOrigins.isEmpty()) CallPlan.emptyOrigins else snapshot.trustedOrigins.toTypedArray()
        val compiledSinks =
            if (buildSlots.eventSinks.isEmpty()) CallPlan.emptyEventSinks else buildSlots.eventSinks.toTypedArray()
        val describeText =
            buildDescription(
                snapshot,
                indexedPlugins,
                callResolved,
                attemptResolved,
                buildSlots,
                compiledSecretHeaders,
                unmatched,
            )
        val hasCallSpan = buildSlots.callSpanLifecycle != null
        return CallPlan(
            transport = snapshot.transport,
            executor = snapshot.executor,
            scheduler = snapshot.scheduler,
            clock = snapshot.clock,
            mergedDefaults = snapshot.defaults,
            stages = buildStageArray(callResolved.stage, attemptResolved.stage, buildSlots),
            hasRetrySlot = buildSlots.retrySlot != null,
            hasCallSpan = hasCallSpan,
            callSpanLifecycle = buildSlots.callSpanLifecycle,
            propagators = buildPropagatorArray(buildSlots.propagators),
            canUseFastPath =
                canUseFastPath(
                    snapshot,
                    callResolved,
                    attemptResolved,
                    buildSlots,
                    compiledTrustedOrigins,
                ),
            describeText = describeText,
            snapshot = snapshot,
            eventSinks = compiledSinks,
            allowedHeaderNames = buildSlots.allowedHeaderNames,
            allowedQueryParamNames = buildSlots.allowedQueryParamNames,
            secretHeaderNames = compiledSecretHeaderNames,
            secretQueryParamNames = compiledSecretQueryParams,
            trustedOrigins = compiledTrustedOrigins,
            secretHeaders = compiledSecretHeaders,
        )
    }

    private fun canUseFastPath(
        snapshot: BuilderSnapshot,
        callResolved: ResolvedPosition,
        attemptResolved: ResolvedPosition,
        buildSlots: BuildSlotAccumulator,
        compiledTrustedOrigins: Array<Origin>,
    ): Boolean {
        val hasHandlers = callResolved.stage != null || attemptResolved.stage != null
        val hasSlots =
            buildSlots.redirectSlot != null ||
                buildSlots.retrySlot != null ||
                buildSlots.authSlot != null ||
                buildSlots.loggingSlot != null
        return !hasHandlers &&
            !hasSlots &&
            buildSlots.callSpanLifecycle == null &&
            !isTransportNonBlocking(snapshot.transport) &&
            compiledTrustedOrigins.isEmpty()
    }

    private fun compileSecretHeaders(registered: List<HttpHeaderName>): Array<HttpHeaderName> {
        if (registered.isEmpty()) {
            return CallPlan.emptySecretHeaders
        }
        val all = LinkedHashSet<HttpHeaderName>(SecretCheck.builtInHeaders.size + registered.size)
        all.addAll(SecretCheck.builtInHeaders)
        all.addAll(registered)
        return all.toTypedArray()
    }

    private fun buildPropagatorArray(registered: List<ContextPropagator>): Array<ContextPropagator> {
        val mdc = MdcPropagator.instance
        if (mdc == null) {
            return registered.toTypedArray()
        }
        return Array(1 + registered.size) { index ->
            if (index == 0) mdc else registered[index - 1]
        }
    }

    private fun extractPlugins(entries: List<BuilderEntry>): List<IndexedPlugin> {
        val result = ArrayList<IndexedPlugin>()
        for (i in entries.indices) {
            val entry = entries[i]
            if (entry is BuilderEntry.PluginEntry) {
                result.add(IndexedPlugin(i, entry.plugin, LinkedHashSet(entry.plugin.requires)))
            }
        }
        return result
    }

    private fun collectAnonymousHandlers(
        entries: List<BuilderEntry>,
        target: MutableList<RegisteredHandler>,
    ) {
        for (i in entries.indices) {
            val entry = entries[i]
            if (entry is BuilderEntry.AnonymousHandlerEntry) {
                target.add(
                    RegisteredHandler(
                        position = entry.position,
                        kind = entry.kind,
                        order = entry.order,
                        handler = entry.handler,
                        pluginId = null,
                        label = entry.label,
                        entryIndex = i,
                        regSeq = 0,
                    ),
                )
            }
        }
    }

    @Suppress("LongParameterList")
    private fun validateAndInstallPlugins(
        transport: HttpTransport,
        indexedPlugins: List<IndexedPlugin>,
        runningSdkVersion: String,
        logger: ClientLogger?,
        problems: MutableList<String>,
        collectedHandlers: MutableList<RegisteredHandler>,
        buildSlots: BuildSlotAccumulator,
    ) {
        if (indexedPlugins.isEmpty()) {
            return
        }
        val installedIds = indexedPlugins.mapTo(HashSet(indexedPlugins.size)) { it.plugin.id }
        val disqualified = HashSet<String>()

        for (indexed in indexedPlugins) {
            validatePluginPreconditions(indexed, installedIds, runningSdkVersion, logger, problems, disqualified)
        }

        val pluginNodes =
            indexedPlugins.map { indexed ->
                val validRequires =
                    indexed.requires.filterTo(LinkedHashSet()) { reqId ->
                        reqId in installedIds && reqId != indexed.plugin.id
                    }
                OrderResolver.Node(
                    item = indexed,
                    pluginId = indexed.plugin.id,
                    label = indexed.plugin.id,
                    entryIndex = indexed.entryIndex,
                    regSeq = 0,
                    beforeIds = emptySet(),
                    afterIds = validRequires,
                )
            }
        val resolution = OrderResolver.resolve(pluginNodes)
        if (resolution.cycleMembers.isNotEmpty()) {
            problems.add("Plugin requires cycle: " + resolution.cycleMembers.joinToString(", "))
        }

        for (resolved in resolution.ordered) {
            val indexed = resolved.item
            val pid = indexed.plugin.id
            if (pid in disqualified || indexed.requires.any { it in disqualified }) {
                disqualified.add(pid)
                continue
            }
            val scopeState = InstallScopeState(pid, indexed.entryIndex, collectedHandlers, buildSlots)
            val scope = HttpPipeline.Builder(transport, scopeState)
            try {
                indexed.plugin.install(scope)
            } finally {
                scopeState.close()
            }
        }
    }

    @Suppress("LongParameterList")
    private fun validatePluginPreconditions(
        indexed: IndexedPlugin,
        installedIds: Set<String>,
        runningSdkVersion: String,
        logger: ClientLogger?,
        problems: MutableList<String>,
        disqualified: MutableSet<String>,
    ) {
        val plugin = indexed.plugin
        if (plugin.id.startsWith(RESERVED_PLUGIN_ID_PREFIX) && plugin.javaClass !in builtInPluginClasses) {
            problems.add(
                "Plugin '${plugin.id}' uses reserved '$RESERVED_PLUGIN_ID_PREFIX' id prefix " +
                    "(${plugin.javaClass.name})",
            )
            disqualified.add(plugin.id)
        }

        validateRequiresSdk(plugin, runningSdkVersion, logger, problems, disqualified)

        for (reqId in indexed.requires) {
            if (reqId == plugin.id) {
                problems.add("Plugin requires cycle: ${plugin.id}")
                disqualified.add(plugin.id)
            } else if (reqId !in installedIds) {
                problems.add("Missing required plugin '$reqId' (required by '${plugin.id}')")
                disqualified.add(plugin.id)
            }
        }
    }

    private fun validateRequiresSdk(
        plugin: HttpPlugin,
        runningSdkVersion: String,
        logger: ClientLogger?,
        problems: MutableList<String>,
        disqualified: MutableSet<String>,
    ) {
        val minSdk = plugin.requiresSdk ?: return
        val required = SemVer.parseOrNull(minSdk)
        if (required == null) {
            problems.add("Plugin '${plugin.id}' has malformed requiresSdk '$minSdk'")
            disqualified.add(plugin.id)
            return
        }
        val running = if (runningSdkVersion == UNKNOWN_SDK_VERSION) null else SemVer.parseOrNull(runningSdkVersion)
        if (running == null) {
            logger?.atWarning()
                ?.event("http.pipeline.requires_sdk_skipped")
                ?.field("plugin.id", plugin.id)
                ?.field("requires.sdk", minSdk)
                ?.log(
                    "Skipping requiresSdk check for plugin '${plugin.id}' (requires SDK $minSdk): " +
                        "running SDK version is $runningSdkVersion",
                )
            return
        }
        if (running < required) {
            problems.add(
                "Plugin '${plugin.id}' requires SDK >= $minSdk (running $runningSdkVersion)",
            )
            disqualified.add(plugin.id)
        }
    }

    private fun resolvePosition(
        position: Position,
        handlers: List<RegisteredHandler>,
        problems: MutableList<String>,
        unmatched: MutableList<String>,
    ): ResolvedPosition {
        val eventDescriptions = ArrayList<Pair<String, List<OrderResolver.ResolvedEntry<Any>>>>()
        val interceptRes = resolveKind<Interceptor>(position, HandlerKind.INTERCEPT, handlers, problems, unmatched)
        if (interceptRes.isNotEmpty()) {
            eventDescriptions.add("${position.name}.${HandlerKind.INTERCEPT.displayName}" to interceptRes.asAny())
        }
        val reqRes = resolveKind<RequestHook>(position, HandlerKind.ON_REQUEST, handlers, problems, unmatched)
        if (reqRes.isNotEmpty()) {
            eventDescriptions.add("${position.name}.${HandlerKind.ON_REQUEST.displayName}" to reqRes.asAny())
        }
        val respRes = resolveKind<ResponseHook>(position, HandlerKind.ON_RESPONSE, handlers, problems, unmatched)
        if (respRes.isNotEmpty()) {
            eventDescriptions.add("${position.name}.${HandlerKind.ON_RESPONSE.displayName}" to respRes.asAny())
        }
        val failRes = resolveKind<FailureHook>(position, HandlerKind.ON_FAILURE, handlers, problems, unmatched)
        if (failRes.isNotEmpty()) {
            eventDescriptions.add("${position.name}.${HandlerKind.ON_FAILURE.displayName}" to failRes.asAny())
        }

        val stage =
            if (eventDescriptions.isEmpty()) {
                null
            } else {
                Stage.PositionStage(
                    position = position,
                    interceptors = interceptRes.map { it.item }.toTypedArray(),
                    onRequest = reqRes.map { it.item }.toTypedArray(),
                    onResponse = respRes.map { it.item }.toTypedArray(),
                    onFailure = failRes.map { it.item }.toTypedArray(),
                )
            }
        return ResolvedPosition(
            stage = stage,
            interceptorLabels = interceptRes.map { it.label },
            eventDescriptions = eventDescriptions,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> List<OrderResolver.ResolvedEntry<T>>.asAny(): List<OrderResolver.ResolvedEntry<Any>> =
        this as List<OrderResolver.ResolvedEntry<Any>>

    @Suppress("UNCHECKED_CAST")
    private fun <T> resolveKind(
        position: Position,
        kind: HandlerKind,
        handlers: List<RegisteredHandler>,
        problems: MutableList<String>,
        unmatched: MutableList<String>,
    ): List<OrderResolver.ResolvedEntry<T>> {
        val matching =
            handlers
                .filter { it.position == position && it.kind == kind }
                .sortedWith(compareBy<RegisteredHandler> { it.entryIndex }.thenBy { it.regSeq })
        if (matching.isEmpty()) {
            return emptyList()
        }

        val pluginCounts = HashMap<String, Int>()
        for (h in matching) {
            val pid = h.pluginId
            if (pid != null) {
                pluginCounts[pid] = (pluginCounts[pid] ?: 0) + 1
            }
        }
        val pluginSeen = HashMap<String, Int>()
        val nodes =
            matching.map { h ->
                val pid = h.pluginId
                val label =
                    if (pid != null && (pluginCounts[pid] ?: 0) > 1) {
                        val seq = (pluginSeen[pid] ?: 0) + 1
                        pluginSeen[pid] = seq
                        "$pid#$seq"
                    } else {
                        h.label
                    }
                OrderResolver.Node(
                    item = h.handler as T,
                    pluginId = pid,
                    label = label,
                    entryIndex = h.entryIndex,
                    regSeq = h.regSeq,
                    beforeIds = h.order.beforeIds,
                    afterIds = h.order.afterIds,
                )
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
        return resolution.ordered
    }

    private fun buildStageArray(
        callStage: Stage.PositionStage?,
        attemptStage: Stage.PositionStage?,
        slots: BuildSlotAccumulator,
    ): Array<Stage> {
        val list = ArrayList<Stage>()
        if (callStage != null) {
            list.add(callStage)
        }
        slots.redirectSlot?.let { list.add(Stage.SlotDescriptor(SlotKind.REDIRECT, it)) }
        slots.retrySlot?.let { list.add(Stage.SlotDescriptor(SlotKind.RETRY, it)) }
        if (attemptStage != null) {
            list.add(attemptStage)
        }
        slots.authSlot?.let { list.add(Stage.SlotDescriptor(SlotKind.AUTH, it)) }
        list.add(Stage.SecretCheckStage)
        slots.loggingSlot?.let { list.add(Stage.SlotDescriptor(SlotKind.LOGGING, it)) }
        list.add(Stage.TransportStage)
        return list.toTypedArray()
    }

    @Suppress("LongParameterList")
    private fun buildDescription(
        snapshot: BuilderSnapshot,
        indexedPlugins: List<IndexedPlugin>,
        callResolved: ResolvedPosition,
        attemptResolved: ResolvedPosition,
        slots: BuildSlotAccumulator,
        compiledSecretHeaders: Array<HttpHeaderName>,
        unmatched: List<String>,
    ): String {
        val sb = StringBuilder()
        val transportName = describeTransportClass(snapshot.transport.javaClass)
        val transportMode = if (isTransportNonBlocking(snapshot.transport)) "non-blocking" else "blocking"
        sb.append("HttpPipeline\n")
        sb.append("  transport: ").append(transportName).append(" (").append(transportMode).append(")\n")
        sb.append("  executor: ").append(if (snapshot.executor != null) "configured" else "none").append('\n')
        sb.append("  scheduler: ").append(if (snapshot.scheduler != null) "configured" else "none").append('\n')
        appendPluginsDescription(sb, indexedPlugins)
        appendEventsDescription(sb, callResolved.eventDescriptions)
        appendEventsDescription(sb, attemptResolved.eventDescriptions)
        appendInterceptorsDescription(sb, callResolved.interceptorLabels, attemptResolved.interceptorLabels)
        appendSlotsAndUnmatched(sb, slots, unmatched)
        appendWarningsDescription(sb, indexedPlugins)
        sb.append("  trusted origins: ")
            .append(
                if (snapshot.trustedOrigins.isEmpty()) {
                    "call trust root only"
                } else {
                    "call trust root, " + snapshot.trustedOrigins.joinToString(", ")
                },
            )
            .append('\n')
        sb.append("  secret headers: ")
            .append(compiledSecretHeaders.map { it.caseSensitiveName }.sorted().joinToString(", "))
            .append('\n')
        sb.append("  secret query parameters: ")
            .append(
                if (slots.secretQueryParameters.isEmpty()) {
                    "none"
                } else {
                    slots.secretQueryParameters.distinct().sorted().joinToString(", ")
                },
            )
            .append('\n')
        sb.append("  side pipeline: built on first use (inherits transport, executor, scheduler, clock, trust)\n")
        return sb.toString()
    }

    private fun appendPluginsDescription(
        sb: StringBuilder,
        indexedPlugins: List<IndexedPlugin>,
    ) {
        if (indexedPlugins.isEmpty()) {
            sb.append("  plugins: none\n")
            return
        }
        sb.append("  plugins:\n")
        for (indexed in indexedPlugins) {
            val plugin = indexed.plugin
            val versionText = plugin.version ?: "none"
            val requiresText = indexed.requires.sorted().joinToString(", ", "[", "]")
            sb.append("    - ").append(plugin.id)
                .append(" (version=").append(versionText)
                .append(", requires=").append(requiresText)
                .append(")\n")
        }
    }

    private fun appendEventsDescription(
        sb: StringBuilder,
        eventDescriptions: List<Pair<String, List<OrderResolver.ResolvedEntry<Any>>>>,
    ) {
        for ((header, ordered) in eventDescriptions) {
            sb.append("  ").append(header).append(":\n")
            for (resolved in ordered) {
                sb.append("    - ").append(resolved.label)
                    .append(" (").append(resolved.reason).append(")\n")
            }
        }
    }

    private fun appendInterceptorsDescription(
        sb: StringBuilder,
        callInterceptors: List<String>,
        attemptInterceptors: List<String>,
    ) {
        if (callInterceptors.isEmpty() && attemptInterceptors.isEmpty()) {
            sb.append("  interceptors (hold threads): none\n")
            return
        }
        sb.append("  interceptors (hold threads):\n")
        for (label in callInterceptors) {
            sb.append("    - CALL: ").append(label).append('\n')
        }
        for (label in attemptInterceptors) {
            sb.append("    - ATTEMPT: ").append(label).append('\n')
        }
    }

    private fun appendSlotsAndUnmatched(
        sb: StringBuilder,
        slots: BuildSlotAccumulator,
        unmatched: List<String>,
    ) {
        val activeSlots = ArrayList<String>()
        slots.redirectSlot?.let { activeSlots.add("Redirect: ${it.description}") }
        slots.retrySlot?.let { activeSlots.add("Retry: ${it.description}") }
        slots.authSlot?.let { activeSlots.add("Auth: ${it.description}") }
        slots.loggingSlot?.let { activeSlots.add("Logging: ${it.description}") }
        sb.append("  slots: ")
            .append(if (activeSlots.isEmpty()) "none" else activeSlots.joinToString(", "))
            .append('\n')
        if (unmatched.isNotEmpty()) {
            sb.append("  unmatched constraints:\n")
            for (u in unmatched) {
                sb.append("    - ").append(u).append('\n')
            }
        }
    }

    private fun appendWarningsDescription(
        sb: StringBuilder,
        indexedPlugins: List<IndexedPlugin>,
    ) {
        val idempotency = indexedPlugins.firstOrNull { it.plugin is Idempotency }?.plugin as? Idempotency ?: return
        val retry = indexedPlugins.firstOrNull { it.plugin is Retry }?.plugin as? Retry ?: return
        if (idempotency.header != retry.idempotencyHeader) {
            sb.append("  warnings:\n")
            sb.append("    - Idempotency header '")
                .append(idempotency.header.caseSensitiveName)
                .append("' differs from Retry idempotencyHeader '")
                .append(retry.idempotencyHeader.caseSensitiveName)
                .append("'\n")
        }
    }

    private fun isTransportNonBlocking(transport: HttpTransport): Boolean =
        try {
            val method =
                transport.javaClass.getMethod(
                    "executeAsync",
                    Request::class.java,
                    Call::class.java,
                )
            method.declaringClass != HttpTransport::class.java
        } catch (_: NoSuchMethodException) {
            false
        }
}

/**
 * Names a transport's class for `describe()`. A lambda's class name carries a per-run suffix (a
 * hidden class's address, `$$Lambda/0x…`, or a JDK 8 sequence and hash), so it is cut back to the
 * class that wrote the lambda, keeping the description deterministic (PIPE-50).
 */
internal fun describeTransportClass(transportClass: Class<*>): String {
    val name = transportClass.simpleName.ifEmpty { transportClass.name }
    val lambda = name.indexOf(LAMBDA_CLASS_MARKER)
    return if (lambda >= 0) name.substring(0, lambda) + " lambda" else name
}

private const val LAMBDA_CLASS_MARKER: String = "$$" + "Lambda"
