/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Side-pipeline [Sender] bound to a single bearer token fetch (SD-52, SD-57, AUTH-42, CALL-15).
 *
 * Carries the starting call's trusted-origin set (trust root plus ancestor `trustOrigin` entries)
 * and cancels every active side request when [cancelAll] is invoked (for example when the last
 * waiter leaves a detached fetch).
 *
 * - When [boundCall] is `null` (detached executor fetch), each side call has `parent = null` and
 *   uses only the side pipeline's defaults merged with per-request [RequestOptions] (never the
 *   starter's deadline).
 * - When [boundCall] is non-null (inline fetch run on a caller's thread), each side call is bound
 *   to [boundCall] so that caller's deadlines and cancellation govern the fetch directly.
 */
internal class FetchBoundSender private constructor(
    private val mainPlan: CallPlan?,
    private val trustRoot: URL?,
    private val ancestorExtraOrigins: Array<Origin>?,
    private val boundCall: Call?,
) : Sender {
    private val lock = ReentrantLock()
    private var cancelled: Boolean = false
    private val activeCalls: MutableList<Call> = ArrayList(2)
    private val activeFutures: MutableList<CompletableFuture<Response>> = ArrayList(2)

    @Throws(IOException::class)
    override fun send(
        request: Request,
        options: RequestOptions,
    ): Response {
        val effectivePlan = resolveEffectivePlan()
        val merged = effectivePlan.mergedDefaults.merge(options)
        val call = createSideCall(effectivePlan, merged, request, captured = null, callExecutor = null)
        registerCallOrThrow(call)
        return try {
            SyncDriver(call).runCall()
        } finally {
            unregisterCall(call)
        }
    }

    override fun sendAsync(
        request: Request,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<Response> {
        EventLoopCheck.checkExecutor(executor)
        val effectivePlan = resolveEffectivePlan()
        val merged = effectivePlan.mergedDefaults.merge(options)
        val captured = CapturedContext.capture(effectivePlan.propagators, bindCallSpan = effectivePlan.hasCallSpan)
        val call = createSideCall(effectivePlan, merged, request, captured = captured, callExecutor = executor)
        if (!registerCallIfActive(call)) {
            return CompletableFuture<Response>().apply {
                completeExceptionally(InterruptedIOException("Token fetch cancelled"))
            }
        }
        val future = AsyncDriver.start(call, executor)
        registerFutureOrCancel(future)
        future.whenComplete { _, _ ->
            unregisterCall(call)
            unregisterFuture(future)
        }
        return future
    }

    override fun executor(): Executor? = boundCall?.callExecutor ?: mainPlan?.executor

    /** Cancels all in-flight side calls and refuses any new sends on this sender. */
    internal fun cancelAll() {
        val callsToCancel: List<Call>
        val futuresToCancel: List<CompletableFuture<Response>>
        lock.withLock {
            if (cancelled) {
                return
            }
            cancelled = true
            callsToCancel = ArrayList(activeCalls)
            futuresToCancel = ArrayList(activeFutures)
            activeCalls.clear()
            activeFutures.clear()
        }
        for (active in callsToCancel) {
            active.cancel(byDeadline = false)
        }
        for (future in futuresToCancel) {
            future.cancel(true)
        }
    }

    override fun toString(): String =
        "FetchBoundSender(transport=${mainPlan?.transport?.javaClass?.simpleName ?: "none"})"

    private fun resolveEffectivePlan(): CallPlan {
        val plan =
            checkNotNull(mainPlan) {
                "Call.NONE does not belong to a pipeline and has no sideSender"
            }
        val base = plan.sidePlan()
        val extra = ancestorExtraOrigins ?: return base
        return base.withTrustedOrigins(extra)
    }

    private fun createSideCall(
        effectivePlan: CallPlan,
        mergedOptions: RequestOptions,
        request: Request,
        captured: CapturedContext?,
        callExecutor: Executor?,
    ): Call {
        val parent = if (boundCall != null && boundCall !== Call.NONE) boundCall else null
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
            callExecutor = callExecutor ?: boundCall?.callExecutor ?: effectivePlan.executor,
            hasCapturedContext = captured != null,
        )
    }

    @Throws(IOException::class)
    private fun registerCallOrThrow(call: Call) {
        lock.withLock {
            if (cancelled) {
                throw InterruptedIOException("Token fetch cancelled")
            }
            activeCalls.add(call)
        }
    }

    private fun registerCallIfActive(call: Call): Boolean =
        lock.withLock {
            if (cancelled) {
                false
            } else {
                activeCalls.add(call)
                true
            }
        }

    private fun registerFutureOrCancel(future: CompletableFuture<Response>) {
        val cancelNow =
            lock.withLock {
                if (cancelled) {
                    true
                } else {
                    activeFutures.add(future)
                    false
                }
            }
        if (cancelNow) {
            future.cancel(true)
        }
    }

    private fun unregisterCall(call: Call) {
        lock.withLock {
            activeCalls.remove(call)
        }
    }

    private fun unregisterFuture(future: CompletableFuture<Response>) {
        lock.withLock {
            activeFutures.remove(future)
        }
    }

    internal companion object {
        internal fun create(
            starterCall: Call,
            boundCall: Call?,
        ): FetchBoundSender =
            FetchBoundSender(
                mainPlan = starterCall.plan,
                trustRoot = starterCall.trustRoot,
                ancestorExtraOrigins = collectAncestorExtraOrigins(starterCall),
                boundCall = boundCall,
            )

        private fun collectAncestorExtraOrigins(originCall: Call): Array<Origin>? {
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
}
