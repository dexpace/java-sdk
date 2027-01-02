/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.plugins.RedirectStage
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import java.io.IOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference

/**
 * Inherited trusted-origin and secret-registry overrides collected from ancestor pipelines of a
 * nested call for unbound side senders (`Call.detachedSideSender`, detached `FetchBoundSender`) whose
 * runtime calls carry `parent = null`.
 */
internal class AncestorSideOverrides(
    val trustedOrigins: Array<Origin>?,
    val secretHeaders: Array<HttpHeaderName>?,
    val secretHeaderNames: Set<String>?,
    val secretQueryParamNames: Set<String>?,
)

/**
 * Lazy side-pipeline factory and bound/unbound side-call dispatchers (SD-52, CALL-13, CALL-14,
 * TRUST-8).
 *
 * The side pipeline is compiled on first use from the main pipeline's [CallPlan] without running
 * any `install()` pass: it shares the transport, clock, executor, scheduler, propagators, event
 * sinks, redaction settings, trusted origins, secret registry, and Redirect/Retry/Tracing/Logging
 * slots, with no Auth slot and no CALL/ATTEMPT handlers.
 */
internal object SidePipeline {
    /**
     * Compiles the side [CallPlan] from [mainPlan] on first use. Pure and idempotent so a lost
     * publication race simply discards its copy without side effects (SD-52).
     */
    @JvmSynthetic
    internal fun compileSidePlan(mainPlan: CallPlan): CallPlan {
        val sideStages = ArrayList<Stage>(mainPlan.stages.size)
        for (stage in mainPlan.stages) {
            when (stage) {
                is Stage.SlotDescriptor -> {
                    when (stage.kind) {
                        SlotKind.AUTH, SlotKind.RATE_LIMIT, SlotKind.DECOMPRESSION -> Unit
                        SlotKind.REDIRECT -> {
                            val sideStage =
                                if (stage.stage is RedirectStage) {
                                    stage.stage.forSidePipeline()
                                } else {
                                    stage.stage
                                }
                            sideStages.add(Stage.SlotDescriptor(SlotKind.REDIRECT, sideStage))
                        }
                        SlotKind.RETRY, SlotKind.TRACING, SlotKind.LOGGING -> sideStages.add(stage)
                    }
                }
                Stage.OutboundSecretFilterStage, Stage.TransportStage -> sideStages.add(stage)
                is Stage.PositionStage -> {
                    // Side pipelines carry no CALL or ATTEMPT handlers (SD-52).
                }
            }
        }
        return CallPlan(
            transport = mainPlan.transport,
            executor = mainPlan.executor,
            scheduler = mainPlan.scheduler,
            clock = mainPlan.clock,
            mergedDefaults = mainPlan.mergedDefaults,
            stages = sideStages.toTypedArray(),
            callSpanLifecycle = mainPlan.callSpanLifecycle,
            propagators = mainPlan.propagators,
            // Side calls are never their own trust root and must always pass OutboundSecretFilterStage.
            canUseFastPath = false,
            describeText = mainPlan.describeText,
            snapshot = mainPlan.snapshot,
            eventSinks = mainPlan.eventSinks,
            allowedHeaderNames = mainPlan.allowedHeaderNames,
            allowedQueryParameterNames = mainPlan.allowedQueryParameterNames,
            secretHeaderNames = mainPlan.secretHeaderNames,
            secretQueryParamNames = mainPlan.secretQueryParamNames,
            trustedOrigins = mainPlan.trustedOrigins,
            secretHeaders = mainPlan.secretHeaders,
            transportIsNonBlocking = mainPlan.transportIsNonBlocking,
        )
    }

    /**
     * Executes a bound side request via `call.sendSubrequest(request)` (SD-21, SD-27, SD-52, CALL-14).
     */
    @Throws(IOException::class)
    @JvmSynthetic
    internal fun sendBound(
        parent: Call,
        request: Request,
    ): Response {
        val mainPlan =
            checkNotNull(parent.plan) {
                "Call does not belong to a pipeline and cannot send side requests"
            }
        val sidePlan = mainPlan.sidePlan()
        val sideCall =
            newSideCall(
                effectivePlan = sidePlan,
                mergedOptions = sidePlan.mergedDefaults.merge(request.options),
                request = request,
                trustRoot = parent.trustRoot,
                parent = parent,
                captured = null,
                callExecutor = parent.callExecutor ?: sidePlan.executor,
            )
        return SyncDriver(sideCall).runCall()
    }

    /**
     * Creates an unbound [Sender] carrying [originCall]'s trusted set and ancestor secret registry
     * for work that outlives [originCall], such as shared token fetches (SD-52, CALL-14).
     */
    @JvmSynthetic
    internal fun createSideSender(originCall: Call): Sender {
        val mainPlan =
            checkNotNull(originCall.plan) {
                "Call does not belong to a pipeline and has no detachedSideSender"
            }
        return SideSender(
            mainPlan = mainPlan,
            trustRoot = originCall.trustRoot,
            ancestorOverrides = collectAncestorSideOverrides(originCall),
        )
    }

    /**
     * Collects trusted origins and custom registered secrets from bound ancestors of [originCall],
     * returning `null` when [originCall] has no parent or no ancestor adds overrides (zero
     * allocation on non-nested calls).
     */
    @JvmSynthetic
    internal fun collectAncestorSideOverrides(originCall: Call): AncestorSideOverrides? {
        if (originCall.parent == null) {
            return null
        }
        val origins = collectAncestorExtraOrigins(originCall)
        val headers = collectAncestorExtraSecretHeaders(originCall)
        val queryParams = collectAncestorExtraSecretQueryParams(originCall)
        if (origins == null && headers == null && queryParams == null) {
            return null
        }
        val headerNames = headers?.mapTo(HashSet(headers.size)) { it.canonicalName }
        return AncestorSideOverrides(origins, headers, headerNames, queryParams)
    }

    /**
     * Resolves the effective side [CallPlan] for [mainPlan] and optional [ancestorOverrides],
     * caching the derived plan in [cachedOverridePlan] via lock-free CAS so repeated calls on the
     * same side sender do not re-allocate [CallPlan].
     */
    @JvmSynthetic
    internal fun resolveEffectiveSidePlan(
        mainPlan: CallPlan?,
        ancestorOverrides: AncestorSideOverrides?,
        cachedOverridePlan: AtomicReference<CallPlan?>,
    ): CallPlan {
        val plan =
            checkNotNull(mainPlan) {
                "Call.NONE does not belong to a pipeline and has no detachedSideSender"
            }
        val base = plan.sidePlan()
        if (ancestorOverrides == null) {
            return base
        }
        val existing = cachedOverridePlan.get()
        if (existing != null) {
            return existing
        }
        val derived =
            base.withAncestorOverrides(
                origins = ancestorOverrides.trustedOrigins ?: base.trustedOrigins,
                headers = ancestorOverrides.secretHeaders ?: base.secretHeaders,
                headerNames = ancestorOverrides.secretHeaderNames ?: base.secretHeaderNames,
                queryParamNames = ancestorOverrides.secretQueryParamNames ?: base.secretQueryParamNames,
            )
        return if (cachedOverridePlan.compareAndSet(null, derived)) {
            derived
        } else {
            cachedOverridePlan.get() ?: derived
        }
    }

    @Suppress("LongParameterList")
    @JvmSynthetic
    internal fun newSideCall(
        effectivePlan: CallPlan,
        mergedOptions: RequestOptions,
        request: Request,
        trustRoot: URL?,
        parent: Call?,
        captured: CapturedContext?,
        callExecutor: Executor?,
    ): Call {
        val context =
            captured ?: if (effectivePlan.hasCallSpan) CapturedContext.forCallSpanOnly() else CapturedContext.empty
        return Call(
            id = Call.nextId(),
            options = mergedOptions,
            clock = effectivePlan.clock,
            trustRoot = trustRoot,
            parent = parent,
            isSideCall = true,
            plan = effectivePlan,
            initialRequest = request,
            context = context,
            callExecutor = callExecutor,
            hasCapturedContext = captured != null,
        )
    }

    private fun collectAncestorExtraOrigins(originCall: Call): Array<Origin>? {
        var cur: Call? = originCall.parent
        var collected: LinkedHashSet<Origin>? = null
        while (cur != null) {
            val origins = cur.plan?.trustedOrigins
            if (!origins.isNullOrEmpty()) {
                val target =
                    collected
                        ?: LinkedHashSet<Origin>().also { set ->
                            originCall.plan?.trustedOrigins?.let { set.addAll(it) }
                            collected = set
                        }
                target.addAll(origins)
            }
            cur = cur.parent
        }
        return collected?.toTypedArray()
    }

    private fun collectAncestorExtraSecretHeaders(originCall: Call): Array<HttpHeaderName>? {
        val ownNames = originCall.plan?.secretHeaderNames ?: emptySet()
        var cur: Call? = originCall.parent
        var collected: LinkedHashSet<HttpHeaderName>? = null
        while (cur != null) {
            val headers = cur.plan?.secretHeaders
            if (headers != null) {
                for (i in headers.indices) {
                    val header = headers[i]
                    if (header.canonicalName !in ownNames) {
                        val target =
                            collected
                                ?: LinkedHashSet<HttpHeaderName>().also { set ->
                                    originCall.plan?.secretHeaders?.let { set.addAll(it) }
                                    collected = set
                                }
                        target.add(header)
                    }
                }
            }
            cur = cur.parent
        }
        return collected?.toTypedArray()
    }

    private fun collectAncestorExtraSecretQueryParams(originCall: Call): Set<String>? {
        val own = originCall.plan?.secretQueryParamNames ?: emptySet()
        var cur: Call? = originCall.parent
        var collected: HashSet<String>? = null
        while (cur != null) {
            val names = cur.plan?.secretQueryParamNames
            if (!names.isNullOrEmpty()) {
                val target =
                    collected
                        ?: HashSet<String>(own.size + names.size).also { set ->
                            set.addAll(own)
                            collected = set
                        }
                target.addAll(names)
            }
            cur = cur.parent
        }
        return collected
    }
}

/**
 * Unbound [Sender] returned by [Call.detachedSideSender] carrying the originating call's trusted set and
 * ancestor secret registry without binding deadlines or cancellation to that call (SD-52, CALL-14).
 */
private class SideSender(
    private val mainPlan: CallPlan,
    private val trustRoot: URL?,
    private val ancestorOverrides: AncestorSideOverrides?,
) : Sender {
    private val cachedOverridePlan: AtomicReference<CallPlan?> = AtomicReference(null)

    override fun send(
        request: Request,
        options: RequestOptions,
    ): Response {
        val effectivePlan = SidePipeline.resolveEffectiveSidePlan(mainPlan, ancestorOverrides, cachedOverridePlan)
        val callLayer = request.options.merge(options)
        val merged = effectivePlan.mergedDefaults.merge(callLayer)
        val effectiveRequest = request.withOptions(callLayer)
        val call =
            SidePipeline.newSideCall(
                effectivePlan = effectivePlan,
                mergedOptions = merged,
                request = effectiveRequest,
                trustRoot = trustRoot,
                parent = null,
                captured = null,
                callExecutor = null,
            )
        return try {
            SyncDriver(call).runCall()
        } catch (io: IOException) {
            throw io.toSdkException(call)
        }
    }

    override fun sendAsync(
        request: Request,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<Response> {
        EventLoopCheck.checkExecutor(executor)
        val effectivePlan = SidePipeline.resolveEffectiveSidePlan(mainPlan, ancestorOverrides, cachedOverridePlan)
        val callLayer = request.options.merge(options)
        val merged = effectivePlan.mergedDefaults.merge(callLayer)
        val effectiveRequest = request.withOptions(callLayer)
        return AsyncDriver.capturing(effectivePlan, forCaller = true) { captured ->
            val call =
                SidePipeline.newSideCall(
                    effectivePlan = effectivePlan,
                    mergedOptions = merged,
                    request = effectiveRequest,
                    trustRoot = trustRoot,
                    parent = null,
                    captured = captured,
                    callExecutor = executor,
                )
            AsyncDriver.start(call, executor, forCaller = true)
        }
    }

    override fun executor(): Executor? = mainPlan.executor

    override fun toString(): String = "SideSender(transport=${describeTransportClass(mainPlan.transport.javaClass)})"
}
