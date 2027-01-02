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
import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.internal.withLockYielding
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.locks.ReentrantLock

/**
 * Side-pipeline [Sender] bound to a single bearer token fetch (SD-52, SD-57, AUTH-42, CALL-15).
 *
 * Carries the starting call's trusted-origin set and ancestor secret registry, and cancels every
 * active side request when [cancelAll] is invoked (for example when the last waiter leaves a
 * detached fetch).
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
    private val ancestorOverrides: AncestorSideOverrides?,
    private val boundCall: Call?,
    private val starterExecutor: Executor?,
) : Sender {
    private val lock = ReentrantLock()
    private val cachedOverridePlan: AtomicReference<CallPlan?> = AtomicReference(null)
    private var cancelled: Boolean = false
    private val activeCalls: MutableList<Call> = ArrayList(2)
    private val activeFutures: MutableList<CompletableFuture<Response>> = ArrayList(2)

    override fun send(
        request: Request,
        options: RequestOptions,
    ): Response {
        val effectivePlan = SidePipeline.resolveEffectiveSidePlan(mainPlan, ancestorOverrides, cachedOverridePlan)
        val callLayer = request.options.merge(options)
        val merged = effectivePlan.mergedDefaults.merge(callLayer)
        val effectiveRequest = request.withOptions(callLayer)
        val call = createSideCall(effectivePlan, merged, effectiveRequest, captured = null, callExecutor = null)
        registerCallOrThrow(call)
        return try {
            SyncDriver(call).runCall()
        } catch (io: IOException) {
            throw io.toSdkException(call)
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
        val effectivePlan = SidePipeline.resolveEffectiveSidePlan(mainPlan, ancestorOverrides, cachedOverridePlan)
        val callLayer = request.options.merge(options)
        val merged = effectivePlan.mergedDefaults.merge(callLayer)
        val effectiveRequest = request.withOptions(callLayer)
        return AsyncDriver.capturing(effectivePlan, forCaller = true) { captured ->
            val call =
                createSideCall(effectivePlan, merged, effectiveRequest, captured = captured, callExecutor = executor)
            if (!registerCallIfActive(call)) {
                return Futures.failed(tokenFetchCancelled())
            }
            var started: CompletableFuture<Response>? = null
            try {
                val future = AsyncDriver.start(call, executor, forCaller = true)
                started = future
                registerFutureOrCancel(future)
                future.whenComplete { _, _ ->
                    unregisterCall(call)
                    unregisterFuture(future)
                }
                future
            } catch (t: Throwable) {
                unregisterCall(call)
                started?.let { unregisterFuture(it) }
                throw t
            }
        }
    }

    /**
     * Always [directExecutor], whatever executor the call has (AUTH-42). The thread running the fetch
     * does its work already, while the calls waiting for the token may hold every thread of the call's
     * executor, so a credential's `sendAsync` queued there could wait for good.
     */
    override fun executor(): Executor = directExecutor

    /** Cancels all in-flight side calls and refuses any new sends on this sender. */
    @JvmSynthetic
    internal fun cancelAll() {
        val callsToCancel: List<Call>
        val futuresToCancel: List<CompletableFuture<Response>>
        lock.withLockYielding {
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
        "FetchBoundSender(transport=${mainPlan?.let { describeTransportClass(it.transport.javaClass) } ?: "none"})"

    private fun createSideCall(
        effectivePlan: CallPlan,
        mergedOptions: RequestOptions,
        request: Request,
        captured: CapturedContext?,
        callExecutor: Executor?,
    ): Call =
        SidePipeline.newSideCall(
            effectivePlan = effectivePlan,
            mergedOptions = mergedOptions,
            request = request,
            trustRoot = trustRoot,
            parent = boundCall?.takeIf { it !== Call.NONE },
            captured = captured,
            callExecutor = callExecutor ?: boundCall?.callExecutor ?: starterExecutor,
        )

    private fun registerCallOrThrow(call: Call) {
        lock.withLockYielding {
            if (cancelled) {
                throw tokenFetchCancelled()
            }
            activeCalls.add(call)
        }
    }

    private fun tokenFetchCancelled(): CallCancelledException {
        val io = InterruptedIOException("Token fetch cancelled")
        return CallCancelledException(io.message, io, mayHaveReachedServer = false)
    }

    private fun registerCallIfActive(call: Call): Boolean =
        lock.withLockYielding {
            if (cancelled) {
                false
            } else {
                activeCalls.add(call)
                true
            }
        }

    private fun registerFutureOrCancel(future: CompletableFuture<Response>) {
        val cancelNow =
            lock.withLockYielding {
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
        lock.withLockYielding {
            activeCalls.remove(call)
        }
    }

    private fun unregisterFuture(future: CompletableFuture<Response>) {
        lock.withLockYielding {
            activeFutures.remove(future)
        }
    }

    internal companion object {
        @JvmSynthetic
        internal fun create(
            starterCall: Call,
            boundCall: Call?,
        ): FetchBoundSender =
            FetchBoundSender(
                mainPlan = starterCall.plan,
                trustRoot = starterCall.trustRoot,
                ancestorOverrides = SidePipeline.collectAncestorSideOverrides(starterCall),
                boundCall = boundCall,
                starterExecutor = starterCall.callExecutor ?: starterCall.plan?.executor,
            )
    }
}
