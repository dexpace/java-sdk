/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.pipeline.plugins.RedirectStage
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import java.io.IOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/**
 * Lazy side-pipeline factory and bound/unbound side-call dispatchers (SD-52, CALL-13, CALL-14,
 * TRUST-8).
 *
 * The side pipeline is compiled on first use from the main pipeline's [CallPlan] without running
 * any `install()` pass: it shares the transport, clock, executor, scheduler, propagators, event
 * sinks, redaction settings, trusted origins, secret registry, and Redirect/Retry/Logging slots,
 * with no Auth slot and no CALL/ATTEMPT handlers.
 */
internal object SidePipeline {
    /**
     * Compiles the side [CallPlan] from [mainPlan] on first use. Pure and idempotent so a lost
     * publication race simply discards its copy without side effects (SD-52).
     */
    internal fun compileSidePlan(mainPlan: CallPlan): CallPlan {
        val sideStages = ArrayList<Stage>(mainPlan.stages.size)
        for (stage in mainPlan.stages) {
            when (stage) {
                is Stage.SlotDescriptor -> {
                    when (stage.kind) {
                        SlotKind.AUTH -> Unit
                        SlotKind.REDIRECT -> {
                            val sideStage =
                                if (stage.stage is RedirectStage) {
                                    stage.stage.forSidePipeline()
                                } else {
                                    stage.stage
                                }
                            sideStages.add(Stage.SlotDescriptor(SlotKind.REDIRECT, sideStage))
                        }
                        SlotKind.RETRY, SlotKind.LOGGING -> sideStages.add(stage)
                    }
                }
                Stage.SecretCheckStage, Stage.TransportStage -> sideStages.add(stage)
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
            hasRetrySlot = mainPlan.hasRetrySlot,
            hasCallSpan = mainPlan.hasCallSpan,
            callSpanLifecycle = mainPlan.callSpanLifecycle,
            propagators = mainPlan.propagators,
            // Side calls are never their own trust root and must always pass SecretCheckStage.
            canUseFastPath = false,
            describeText = mainPlan.describeText,
            snapshot = mainPlan.snapshot,
            eventSinks = mainPlan.eventSinks,
            allowedHeaderNames = mainPlan.allowedHeaderNames,
            allowedQueryParamNames = mainPlan.allowedQueryParamNames,
            secretHeaderNames = mainPlan.secretHeaderNames,
            secretQueryParamNames = mainPlan.secretQueryParamNames,
            trustedOrigins = mainPlan.trustedOrigins,
            secretHeaders = mainPlan.secretHeaders,
        )
    }

    /**
     * Executes a bound side request via `call.send(request)` (SD-21, SD-27, SD-52, CALL-14).
     */
    @Throws(IOException::class)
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
            Call(
                id = Call.nextId(),
                options = sidePlan.mergedDefaults,
                clock = sidePlan.clock,
                trustRoot = parent.trustRoot,
                parent = parent,
                isSideCall = true,
                plan = sidePlan,
                initialRequest = request,
                context = if (sidePlan.hasCallSpan) CapturedContext.forCallSpanOnly() else CapturedContext.empty,
                callExecutor = parent.callExecutor ?: sidePlan.executor,
            )
        return SyncDriver(sideCall).runCall()
    }

    /**
     * Creates an unbound [Sender] carrying [originCall]'s trusted set (trust root plus the
     * effective `trustOrigin` entries of [originCall] and any ancestor calls) for work that
     * outlives [originCall], such as shared token fetches (SD-52, CALL-14).
     */
    internal fun createSideSender(originCall: Call): Sender {
        val mainPlan =
            checkNotNull(originCall.plan) {
                "Call does not belong to a pipeline and has no sideSender"
            }
        val ancestorExtraOrigins = collectAncestorExtraOrigins(originCall)
        return SideSender(
            mainPlan = mainPlan,
            trustRoot = originCall.trustRoot,
            ancestorExtraOrigins = ancestorExtraOrigins,
        )
    }

    internal fun collectAncestorExtraOrigins(originCall: Call): Array<Origin>? {
        var cur: Call? = originCall.parent ?: return null
        var collected: LinkedHashSet<Origin>? = null
        while (cur != null) {
            val origins = cur.plan?.trustedOrigins
            if (origins != null && origins.isNotEmpty()) {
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
}

/**
 * Unbound [Sender] returned by [Call.sideSender] carrying the originating call's trusted set
 * without binding deadlines or cancellation to that call (SD-52, CALL-14).
 */
private class SideSender(
    private val mainPlan: CallPlan,
    private val trustRoot: URL?,
    private val ancestorExtraOrigins: Array<Origin>?,
) : Sender {
    @Throws(IOException::class)
    override fun send(
        request: Request,
        options: RequestOptions,
    ): Response {
        val effectivePlan = resolvePlan()
        val merged = effectivePlan.mergedDefaults.merge(options)
        val call =
            Call(
                id = Call.nextId(),
                options = merged,
                clock = effectivePlan.clock,
                trustRoot = trustRoot,
                parent = null,
                isSideCall = true,
                plan = effectivePlan,
                initialRequest = request,
                context = if (effectivePlan.hasCallSpan) CapturedContext.forCallSpanOnly() else CapturedContext.empty,
            )
        return SyncDriver(call).runCall()
    }

    override fun sendAsync(
        request: Request,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<Response> {
        EventLoopCheck.checkExecutor(executor)
        val effectivePlan = resolvePlan()
        val merged = effectivePlan.mergedDefaults.merge(options)
        val captured = CapturedContext.capture(effectivePlan.propagators, bindCallSpan = effectivePlan.hasCallSpan)
        val call =
            Call(
                id = Call.nextId(),
                options = merged,
                clock = effectivePlan.clock,
                trustRoot = trustRoot,
                parent = null,
                isSideCall = true,
                plan = effectivePlan,
                initialRequest = request,
                context = captured,
                callExecutor = executor,
                hasCapturedContext = true,
            )
        return AsyncDriver.start(call, executor)
    }

    override fun executor(): Executor? = mainPlan.executor

    override fun toString(): String = "SideSender(transport=${mainPlan.transport.javaClass.simpleName})"

    private fun resolvePlan(): CallPlan {
        val base = mainPlan.sidePlan()
        val extra = ancestorExtraOrigins ?: return base
        return base.withTrustedOrigins(extra)
    }
}
