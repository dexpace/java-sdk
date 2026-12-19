/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import java.util.concurrent.Executor
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.atomic.AtomicReference

/**
 * Immutable compiled representation of an [HttpPipeline] built once in [HttpPipeline.Builder.build]
 * (SD-24, PLUG-10).
 *
 * Shared safely across all concurrent calls and derived pipelines without mutable runtime state.
 */
@Suppress("LongParameterList")
internal class CallPlan(
    val transport: HttpTransport,
    val executor: Executor?,
    val scheduler: ScheduledExecutorService?,
    val clock: Clock,
    val mergedDefaults: RequestOptions,
    val stages: Array<Stage>,
    val hasRetrySlot: Boolean,
    val hasCallSpan: Boolean,
    val callSpanLifecycle: CallSpanLifecycle?,
    val propagators: Array<ContextPropagator>,
    val canUseFastPath: Boolean,
    val describeText: String,
    val snapshot: BuilderSnapshot,
    val eventSinks: Array<EventSink> = EMPTY_EVENT_SINKS,
    val allowedHeaderNames: Set<String> = EventRedactor.DEFAULT_ALLOWED_HEADER_NAMES,
    val allowedQueryParamNames: Set<String> = UrlRedactor.DEFAULT_ALLOWED,
    val secretHeaderNames: Set<String> = EventRedactor.DEFAULT_SECRET_HEADER_NAMES,
    val secretQueryParamNames: Set<String> = emptySet(),
    val trustedOrigins: Array<Origin> = EMPTY_ORIGINS,
    val secretHeaders: Array<HttpHeaderName> = EMPTY_SECRET_HEADERS,
) {
    private val sidePlanRef: AtomicReference<CallPlan?> = AtomicReference(null)

    /**
     * Returns the lazily built side-pipeline [CallPlan], published via lock-free `compareAndSet`
     * without monitors so virtual-thread carriers are never pinned (SD-52).
     */
    internal fun sidePlan(): CallPlan {
        val existing = sidePlanRef.get()
        if (existing != null) {
            return existing
        }
        val created = SidePipeline.compileSidePlan(this)
        return if (sidePlanRef.compareAndSet(null, created)) {
            created
        } else {
            sidePlanRef.get()!!
        }
    }

    internal fun hasCompiledSidePlan(): Boolean = sidePlanRef.get() != null

    internal fun withTrustedOrigins(origins: Array<Origin>): CallPlan =
        CallPlan(
            transport = transport,
            executor = executor,
            scheduler = scheduler,
            clock = clock,
            mergedDefaults = mergedDefaults,
            stages = stages,
            hasRetrySlot = hasRetrySlot,
            hasCallSpan = hasCallSpan,
            callSpanLifecycle = callSpanLifecycle,
            propagators = propagators,
            canUseFastPath = canUseFastPath,
            describeText = describeText,
            snapshot = snapshot,
            eventSinks = eventSinks,
            allowedHeaderNames = allowedHeaderNames,
            allowedQueryParamNames = allowedQueryParamNames,
            secretHeaderNames = secretHeaderNames,
            secretQueryParamNames = secretQueryParamNames,
            trustedOrigins = origins,
            secretHeaders = secretHeaders,
        )

    companion object {
        val EMPTY_EVENT_SINKS: Array<EventSink> = emptyArray()
        val EMPTY_ORIGINS: Array<Origin> = emptyArray()
        val EMPTY_SECRET_HEADERS: Array<HttpHeaderName> = SecretCheck.BUILT_IN_HEADERS.toTypedArray()
    }
}

/**
 * Immutable snapshot of builder entries and settings captured at `build()` so
 * [HttpPipeline.newBuilder] reconstructs an independent derived builder (PIPE-49).
 */
@Suppress("LongParameterList")
internal class BuilderSnapshot(
    val transport: HttpTransport,
    val entries: List<BuilderEntry>,
    val anonymousSeq: Int,
    val defaults: RequestOptions,
    val executor: Executor?,
    val scheduler: ScheduledExecutorService?,
    val clock: Clock,
    val redirectSlot: SlotStage?,
    val retrySlot: SlotStage?,
    val authSlot: SlotStage?,
    val loggingSlot: SlotStage?,
    val callSpanLifecycle: CallSpanLifecycle?,
    val propagators: List<ContextPropagator>,
    val eventSinks: List<EventSink> = emptyList(),
    val allowedHeaderNames: Set<String> = EventRedactor.DEFAULT_ALLOWED_HEADER_NAMES,
    val allowedQueryParamNames: Set<String> = UrlRedactor.DEFAULT_ALLOWED,
    val trustedOrigins: List<Origin> = emptyList(),
    val secretHeaders: List<HttpHeaderName> = emptyList(),
    val secretQueryParameters: List<String> = emptyList(),
)

/** Ordered entry recorded on [HttpPipeline.Builder] (SD-35). */
internal sealed class BuilderEntry {
    internal class PluginEntry(
        val plugin: HttpPlugin,
    ) : BuilderEntry()

    internal class AnonymousHandlerEntry(
        val position: Position,
        val kind: HandlerKind,
        val order: Order,
        val handler: Any,
        val label: String,
    ) : BuilderEntry()
}

internal enum class HandlerKind(
    val displayName: String,
) {
    INTERCEPT("intercept"),
    ON_REQUEST("onRequest"),
    ON_RESPONSE("onResponse"),
    ON_FAILURE("onFailure"),
}
