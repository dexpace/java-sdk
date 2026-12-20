/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.RegionTable
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.hasEventSinks
import org.dexpace.sdk.core.client.isCancellationIo
import org.dexpace.sdk.core.client.onForkOwnerReturn
import org.dexpace.sdk.core.client.registerBoundCall
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.client.unregisterBoundCall
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.closeQuietly
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionStage

/**
 * Single suspend call shell executed by both synchronous and asynchronous drivers (SD-24, §6.2.3).
 *
 * Designed as an extension on [Call] with zero extra parameters so drivers start it via a static
 * function reference (`Call::runCall`) with zero capturing lambda allocation.
 */
@Throws(IOException::class)
internal suspend fun Call.runCall(): Response {
    startCallSpan(this)
    try {
        prepareRunCall(this)
        val raw = descend(0, requireInitialRequest(), null)
        return finishRunCallSuccess(this, raw)
    } catch (t: Throwable) {
        throw finishRunCallFailure(this, t)
    }
}

private fun startCallSpan(call: Call) {
    val span = call.requirePlan().callSpanLifecycle?.start(call, call.requireInitialRequest()) ?: return
    call.attachCallSpan(span)
}

@Throws(IOException::class)
private fun prepareRunCall(call: Call) {
    val boundParent = call.parent
    if (boundParent != null) {
        boundParent.registerBoundCall(call)
    }
    onCallStart(call, call.requireInitialRequest())
    if (call.isAborted()) {
        throw call.abortException()
    }
    if (!call.requirePlan().hasRetrySlot) {
        call.startAttemptDeadline()
    }
}

@Throws(IOException::class)
private fun finishRunCallSuccess(
    call: Call,
    raw: Response,
): Response {
    val delivered = commitCallResponse(call, raw)
    completeRunCallFinally(call, delivered = delivered, failure = null)
    return delivered
}

private fun finishRunCallFailure(
    call: Call,
    error: Throwable,
): Throwable {
    val mapped = normalizeCallFailure(call, error)
    completeRunCallFinally(call, delivered = null, failure = mapped)
    return mapped
}

private fun completeRunCallFinally(
    call: Call,
    delivered: Response?,
    failure: Throwable?,
) {
    call.parent?.unregisterBoundCall(call)
    val activePlan = call.requirePlan()
    if (!activePlan.hasRetrySlot) {
        call.stopAttemptDeadline()
    }
    if (delivered == null) {
        call.tryMarkDone()
    }
    onCallFinish(call, call.requireInitialRequest(), delivered, failure)
    val span = call.callSpan
    if (span != null) {
        activePlan.callSpanLifecycle?.finish(span, delivered, failure)
    }
}

/**
 * Tail-call-optimized stage descent (SD-24, §6.2.3 rule 1).
 *
 * Runs request-only positions, inactive slots, and blocking transports inline without allocating a
 * coroutine state machine. Every suspend call inside this function is a pure tail `return` outside
 * any `try`/`catch`, so the Kotlin compiler emits zero continuation frames for `descend`.
 */
@Throws(IOException::class)
internal suspend fun Call.descend(
    startIndex: Int,
    initialRequest: Request,
    chainAttributes: ChainAttributes?,
): Response {
    val activePlan = requirePlan()
    val stages = activePlan.stages
    var idx = startIndex
    var req = initialRequest
    while (true) {
        when (val stage = stages[idx]) {
            is Stage.PositionStage -> {
                if (stage.hasInterceptors) {
                    return executeInterceptors(this, stage, idx + 1, req, chainAttributes)
                }
                if (stage.hasAfter) {
                    return runPositionWithAfter(stage, idx + 1, req, chainAttributes)
                }
                req = runRequestHooks(this, stage.onRequest, req)
                idx += 1
            }
            is Stage.SlotDescriptor -> {
                if (!stage.stage.isActiveFor(this, chainAttributes)) {
                    idx += 1
                } else {
                    return stage.stage.execute(this, req, chainAttributes, idx + 1)
                }
            }
            Stage.SecretCheckStage -> {
                req = SecretCheck.check(req, this, activePlan)
                idx += 1
            }
            Stage.TransportStage -> {
                return executeTransportStage(this, req)
            }
        }
    }
}

/**
 * Drives the hooks and downstream stages of a position after its interceptors (used by
 * [SyncDriver.runNested] for [Chain.proceed]).
 */
@Throws(IOException::class)
internal suspend fun Call.runPositionAfterInterceptors(
    stage: Stage.PositionStage,
    nextStage: Int,
    request: Request,
    chainAttributes: ChainAttributes?,
): Response {
    if (stage.hasAfter) {
        return runPositionWithAfter(stage, nextStage, request, chainAttributes)
    }
    val updated = runRequestHooks(this, stage.onRequest, request)
    return descend(nextStage, updated, chainAttributes)
}

/**
 * Runs a position that has `onResponse` or `onFailure` hooks, taking one suspend frame (SD-24,
 * PLUG-16, PIPE-52, SD-22, SD-23).
 *
 * Covers `IOException` raised by this position's own `onRequest` hooks, by anything downstream,
 * and by this position's own `onResponse` hooks. Unchecked exceptions skip `onFailure` and close
 * any response held by this position.
 */
@Throws(IOException::class)
internal suspend fun Call.runPositionWithAfter(
    stage: Stage.PositionStage,
    nextStage: Int,
    request: Request,
    chainAttributes: ChainAttributes?,
): Response {
    var response: Response? = null
    try {
        val updated = runRequestHooks(this, stage.onRequest, request)
        val downstream = descend(nextStage, updated, chainAttributes)
        response = downstream
        var current = downstream
        val responseHooks = stage.onResponse
        for (i in responseHooks.indices) {
            // Throwing before `response` moves on leaves it holding `current`, which the catch closes.
            val next = requireNonNullResult(responseHooks[i].onResponse(current, this), "ResponseHook.onResponse")
            current = next
            response = next
        }
        return current
    } catch (io: IOException) {
        closeIfHeld(response)
        throw foldFailureHooks(this, stage.onFailure, io)
    } catch (t: Throwable) {
        closeIfHeld(response)
        throw mapPositionFailure(this, stage.onFailure, t)
    }
}

private fun mapPositionFailure(
    call: Call,
    hooks: Array<FailureHook>,
    t: Throwable,
): Throwable =
    if (t is CancellationException && !call.isCancelled) {
        foldFailureHooks(call, hooks, IOException("Foreign cancellation in handler", t))
    } else {
        t
    }

@Throws(IOException::class)
private fun runRequestHooks(
    call: Call,
    hooks: Array<RequestHook>,
    initial: Request,
): Request {
    var req = initial
    for (i in hooks.indices) {
        req = requireNonNullResult(hooks[i].onRequest(req, call), "RequestHook.onRequest")
    }
    return req
}

@Throws(IOException::class)
private fun foldFailureHooks(
    call: Call,
    hooks: Array<FailureHook>,
    initialError: IOException,
): IOException {
    var current = initialError
    for (i in hooks.indices) {
        try {
            val replaced = asReturnedByJava(hooks[i].onFailure(current, call))
            if (replaced == null) {
                // Keep the failure the hook was given rather than throw an unnamed NPE in its place.
                current.addSuppressed(IllegalStateException("FailureHook.onFailure returned null"))
            } else {
                current = replaced
            }
        } catch (replacement: IOException) {
            if (replacement !== current) {
                replacement.addSuppressed(current)
            }
            current = replacement
        }
    }
    // Once a call is cancelled, FailureHooks still observe the failure but cannot replace the
    // cancellation outcome (SD-22, PIPE-59).
    if (call.isCancelled) {
        return if (isCancellationIo(current)) current else call.abortException(current)
    }
    return current
}

@Throws(IOException::class)
private fun executeInterceptors(
    call: Call,
    stage: Stage.PositionStage,
    nextStage: Int,
    request: Request,
    chainAttributes: ChainAttributes?,
): Response = invokeInterceptorAt(call, stage, nextStage, 0, request, chainAttributes)

@Throws(IOException::class)
private fun invokeInterceptorAt(
    call: Call,
    stage: Stage.PositionStage,
    nextStage: Int,
    interceptorIndex: Int,
    request: Request,
    chainAttributes: ChainAttributes?,
): Response {
    val interceptor = stage.interceptors[interceptorIndex]
    val invocation = ChainInvocation(Thread.currentThread())
    val chain =
        Chain(call, invocation, chainAttributes) { nextReq, nextAttrs ->
            if (interceptorIndex + 1 < stage.interceptors.size) {
                invokeInterceptorAt(call, stage, nextStage, interceptorIndex + 1, nextReq, nextAttrs)
            } else {
                SyncDriver(call).runNested(stage, nextStage, nextReq, nextAttrs)
            }
        }
    val prevOwner = call.currentForkOwner
    call.currentForkOwner = invocation
    var returned: Response? = null
    try {
        returned =
            BlockingRegions.run(call) {
                // A null fails here, and finishAbnormally closes the response it proceeded to.
                requireNonNullResult(interceptor.intercept(request, chain), "Interceptor.intercept")
            }
        invocation.finishNormally()
    } catch (t: Throwable) {
        invocation.finishAbnormally()
        throw t
    } finally {
        call.currentForkOwner = prevOwner
        if (call.regionState is RegionTable) {
            call.onForkOwnerReturn(invocation)
        }
    }
    if (call.isAborted()) {
        closeQuietly(returned)
        throw call.abortException()
    }
    return returned
}

/**
 * Shared transport execution invoked by [Call.descend] (SD-29, SD-33, §6.2.3).
 *
 * Checks `transport.executeAsync(request, call)` first in both sync and async mode and tail-calls
 * [Suspensions.awaitStage] when non-null so this function allocates zero coroutine frames. Falls
 * back to [executeBlockingBodyNoEvents] inside a blocking region when `executeAsync` returns null.
 */
@Throws(IOException::class)
internal suspend fun executeTransportStage(
    call: Call,
    request: Request,
): Response {
    if (call.hasEventSinks()) {
        return executeTransportStageWithEvents(call, request)
    }
    val transport = call.requirePlan().transport
    TransportFailures.checkBeforeSend(call)
    call.totalAttempts += 1
    val prevPhase = call.phase
    call.phase = Call.PHASE_TRANSPORT
    val stage = startAsyncStageOrNull(transport, request, call, prevPhase)
    if (stage != null) {
        return Suspensions.awaitStage(call, stage, isTransportStage = true, restorePhase = prevPhase)
    }
    return executeBlockingBodyNoEvents(transport, call, request, prevPhase)
}

@Throws(IOException::class)
private suspend fun executeTransportStageWithEvents(
    call: Call,
    request: Request,
): Response {
    val transport = call.requirePlan().transport
    TransportFailures.checkBeforeSend(call)
    call.totalAttempts += 1
    emitAttemptStarted(call, call.attempt, call.hop, call.isReplay, request)
    val measureAttempt = call.isObserved(CoreEvents.ATTEMPT_FINISHED)
    val attemptStartNanos = if (measureAttempt) call.clock.monotonic() else 0L
    val prevPhase = call.phase
    call.phase = Call.PHASE_TRANSPORT
    val stage = startAsyncStageOrNullWithEvents(transport, request, call, measureAttempt, attemptStartNanos, prevPhase)
    if (stage != null) {
        return awaitTransportStageWithEvents(call, stage, measureAttempt, attemptStartNanos, prevPhase)
    }
    return executeBlockingBodyWithEvents(transport, call, request, measureAttempt, attemptStartNanos, prevPhase)
}

@Throws(IOException::class)
private fun startAsyncStageOrNullWithEvents(
    transport: HttpTransport,
    request: Request,
    call: Call,
    measureAttempt: Boolean,
    attemptStartNanos: Long,
    prevPhase: Int,
): CompletionStage<Response>? =
    try {
        startAsyncStageOrNull(transport, request, call, prevPhase)
    } catch (io: IOException) {
        val mapped = mapTransportIo(call, io)
        recordTransportAbortPhaseIfNeeded(call, mapped)
        emitAttemptFinished(
            call,
            call.attempt,
            call.hop,
            call.isReplay,
            null,
            mapped,
            measureAttempt,
            attemptStartNanos,
        )
        throw mapped
    } catch (t: Throwable) {
        recordTransportAbortPhaseIfNeeded(call, t)
        emitAttemptFinished(call, call.attempt, call.hop, call.isReplay, null, t, measureAttempt, attemptStartNanos)
        throw t
    }

@Throws(IOException::class)
private suspend fun awaitTransportStageWithEvents(
    call: Call,
    stage: CompletionStage<Response>,
    measureAttempt: Boolean,
    attemptStartNanos: Long,
    prevPhase: Int,
): Response {
    var response: Response? = null
    try {
        val raw = Suspensions.awaitStage(call, stage, isTransportStage = true, restorePhase = prevPhase)
        response = raw
        checkUnabortedAfterTransport(call)
        emitAttemptFinished(call, call.attempt, call.hop, call.isReplay, raw, null, measureAttempt, attemptStartNanos)
        return raw
    } catch (io: IOException) {
        closeIfHeld(response)
        val mapped = mapTransportIo(call, io)
        recordTransportAbortPhaseIfNeeded(call, mapped)
        emitAttemptFinished(
            call,
            call.attempt,
            call.hop,
            call.isReplay,
            null,
            mapped,
            measureAttempt,
            attemptStartNanos,
        )
        throw mapped
    } catch (t: Throwable) {
        closeIfHeld(response)
        recordTransportAbortPhaseIfNeeded(call, t)
        emitAttemptFinished(call, call.attempt, call.hop, call.isReplay, null, t, measureAttempt, attemptStartNanos)
        throw t
    } finally {
        call.phase = prevPhase
    }
}

@Throws(IOException::class)
private fun executeBlockingBodyWithEvents(
    transport: HttpTransport,
    call: Call,
    request: Request,
    measureAttempt: Boolean,
    attemptStartNanos: Long,
    prevPhase: Int,
): Response {
    var response: Response? = null
    try {
        val raw = BlockingRegions.run(call) { runTransportExecute(transport, request, call) }
        response = raw
        checkUnabortedAfterTransport(call)
        emitAttemptFinished(call, call.attempt, call.hop, call.isReplay, raw, null, measureAttempt, attemptStartNanos)
        return raw
    } catch (io: IOException) {
        closeIfHeld(response)
        val mapped = mapTransportIo(call, io)
        recordTransportAbortPhaseIfNeeded(call, mapped)
        emitAttemptFinished(
            call,
            call.attempt,
            call.hop,
            call.isReplay,
            null,
            mapped,
            measureAttempt,
            attemptStartNanos,
        )
        throw mapped
    } catch (t: Throwable) {
        closeIfHeld(response)
        recordTransportAbortPhaseIfNeeded(call, t)
        emitAttemptFinished(call, call.attempt, call.hop, call.isReplay, null, t, measureAttempt, attemptStartNanos)
        throw t
    } finally {
        call.phase = prevPhase
    }
}

@Throws(IOException::class)
internal fun executeBlockingTransport(
    transport: HttpTransport,
    call: Call,
    request: Request,
): Response {
    TransportFailures.checkBeforeSend(call)
    call.totalAttempts += 1
    val prevPhase = call.phase
    if (!call.hasEventSinks()) {
        call.phase = Call.PHASE_TRANSPORT
        return executeBlockingBodyNoEvents(transport, call, request, prevPhase)
    }
    emitAttemptStarted(call, call.attempt, call.hop, call.isReplay, request)
    val measureAttempt = call.isObserved(CoreEvents.ATTEMPT_FINISHED)
    val attemptStartNanos = if (measureAttempt) call.clock.monotonic() else 0L
    call.phase = Call.PHASE_TRANSPORT
    return executeBlockingBodyWithEvents(transport, call, request, measureAttempt, attemptStartNanos, prevPhase)
}

@Throws(IOException::class)
private fun startAsyncStageOrNull(
    transport: HttpTransport,
    request: Request,
    call: Call,
    prevPhase: Int,
) = try {
    transport.executeAsync(request, call)
} catch (io: IOException) {
    call.phase = prevPhase
    throw mapTransportIo(call, TransportFailures.classify(io, call))
} catch (t: Throwable) {
    call.phase = prevPhase
    throw t
}

@Throws(IOException::class)
private fun executeBlockingBodyNoEvents(
    transport: HttpTransport,
    call: Call,
    request: Request,
    prevPhase: Int,
): Response {
    var response: Response? = null
    try {
        val raw = BlockingRegions.run(call) { runTransportExecute(transport, request, call) }
        response = raw
        checkUnabortedAfterTransport(call)
        return raw
    } catch (io: IOException) {
        closeIfHeld(response)
        val mapped = mapTransportIo(call, io)
        recordTransportAbortPhaseIfNeeded(call, mapped)
        throw mapped
    } catch (t: Throwable) {
        closeIfHeld(response)
        recordTransportAbortPhaseIfNeeded(call, t)
        throw t
    } finally {
        call.phase = prevPhase
    }
}

@Throws(IOException::class)
private fun checkUnabortedAfterTransport(call: Call) {
    if (call.isSelfOrAncestorAborted()) {
        throw call.selfOrAncestorAbortException()
    }
}

@Throws(IOException::class)
private fun runTransportExecute(
    transport: HttpTransport,
    request: Request,
    call: Call,
): Response =
    try {
        asReturnedByJava(transport.execute(request, call)) ?: throw IOException(NULL_TRANSPORT_RESPONSE)
    } catch (io: IOException) {
        throw TransportFailures.classify(io, call)
    }

private fun mapTransportIo(
    call: Call,
    io: IOException,
): IOException =
    if (call.isCancelled) {
        if (isCancellationIo(io)) io else call.abortException(io)
    } else {
        io
    }

/**
 * Fast path 1: empty pipeline with no timeout, no handlers, no slots, no call span, and no event
 * sink (SD-18, SD-33). Zero allocations beyond the transport itself.
 */
@Throws(IOException::class)
internal fun sendFastPath1(
    transport: HttpTransport,
    request: Request,
): Response {
    val response = asReturnedByJava(transport.execute(request, Call.NONE)) ?: throw IOException(NULL_TRANSPORT_RESPONSE)
    if (Thread.currentThread().isInterrupted) {
        closeQuietly(response)
        throw InterruptedIOException("Call interrupted")
    }
    return response
}

/**
 * Fast path 2: no handlers, slots, or call span, with a timeout or event sink (SD-18).
 * Reuses the exact same [onCallStart], [executeBlockingTransport], [commitCallResponse],
 * [normalizeCallFailure], and [onCallFinish] helpers as [runCall] so fast path 2 and the engine
 * cannot diverge.
 */
@Throws(IOException::class)
internal fun sendFastPath2(
    plan: CallPlan,
    request: Request,
    options: RequestOptions,
    parent: Call?,
): Response {
    val call =
        Call(
            id = Call.nextId(),
            options = options,
            clock = plan.clock,
            trustRoot = request.url,
            parent = parent,
            plan = plan,
            initialRequest = request,
        )
    var delivered: Response? = null
    var failure: Throwable? = null
    try {
        onCallStart(call, request)
        call.startAttemptDeadline()
        val raw = executeBlockingTransport(plan.transport, call, request)
        delivered = commitCallResponse(call, raw)
        return delivered
    } catch (t: Throwable) {
        val mapped = normalizeCallFailure(call, t)
        failure = mapped
        throw mapped
    } finally {
        call.stopAttemptDeadline()
        if (delivered == null) {
            call.tryMarkDone()
        }
        onCallFinish(call, request, delivered, failure)
    }
}

/**
 * Atomically marks [call] done and attaches [call] as [response]'s internal abort handle before
 * delivering [response] to the caller (SD-27). If cancellation or the call deadline beat delivery,
 * closes [response] (leaving [call]'s abort hooks intact for the cancelling thread) and throws the
 * abort error.
 */
@Throws(IOException::class)
internal fun commitCallResponse(
    call: Call,
    response: Response,
): Response {
    if (!call.tryMarkDone()) {
        closeQuietly(response)
        throw call.abortException()
    }
    response.abortHandle = call
    return response
}

internal fun normalizeCallFailure(
    call: Call,
    error: Throwable,
): Throwable =
    when {
        error is CancellationException && !call.isCancelled ->
            IOException("Foreign cancellation during call", error)
        call.isCancelled && error is IOException ->
            if (isCancellationIo(error)) error else call.abortException(error)
        call.isCallDeadlineFlagSet() && !call.isCancelled && error is IOException ->
            if (error is org.dexpace.sdk.core.http.response.exception.DeadlineExceededException) {
                error
            } else {
                call.abortException(error)
            }
        else -> error
    }

private fun closeIfHeld(response: Response?) {
    if (response != null) {
        closeQuietly(response)
    }
}

/**
 * A transport that returns null fails the attempt as an I/O error, as `Suspensions` fails an async
 * transport stage that completes with null (SEAM-16, ASYNC-1).
 */
private const val NULL_TRANSPORT_RESPONSE: String = "Transport returned null response"

/**
 * Returns [value], or fails the call naming [source] when a Java implementation returned null where
 * Kotlin declares a non-null result. A stage reading that null would otherwise take it for "no
 * outcome" (the Retry slot re-sent without limit) or fail later with an unnamed
 * `NullPointerException`.
 */
internal fun <T : Any> requireNonNullResult(
    value: T?,
    source: String,
): T = value ?: throw IllegalStateException("$source returned null")

/**
 * Widens a value Kotlin types as non-null to nullable, so a null a Java implementation returned
 * can be tested without the compiler calling the test senseless.
 */
internal fun <T : Any> asReturnedByJava(value: T?): T? = value
