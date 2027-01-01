/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.CALL_INTERRUPTED
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.RegionTable
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.applyReachedServer
import org.dexpace.sdk.core.client.callUserCode
import org.dexpace.sdk.core.client.hasActiveEventSinks
import org.dexpace.sdk.core.client.isCancellationIo
import org.dexpace.sdk.core.client.isProvenNotReached
import org.dexpace.sdk.core.client.onForkOwnerReturn
import org.dexpace.sdk.core.client.registerBoundCall
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.client.unregisterBoundCall
import org.dexpace.sdk.core.client.wireFailure
import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.CompositeAbortHandle
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.bindAbortHandle
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletionStage
import kotlin.coroutines.coroutineContext

/**
 * Single suspend call shell executed by both synchronous and asynchronous drivers (SD-24, §6.2.3).
 *
 * Designed as an extension on [Call] with zero extra parameters so drivers start it via a static
 * function reference (`Call::runCall`) with zero capturing lambda allocation. The driver has started
 * the call's span ([startCallSpan]); this shell ends it.
 */
@Throws(IOException::class)
@JvmSynthetic
internal suspend fun Call.runCall(): Response {
    val delivered =
        try {
            prepareRunCall(this)
            commitCallResponse(this, descend(0, requireInitialRequest(), null))
        } catch (t: Throwable) {
            throw finishRunCallFailure(this, t)
        }
    finishRunCallSuccess(this, delivered)
    return delivered
}

/**
 * Starts the call's span, if its plan has one, on the thread that sends the call, which for `sendAsync`
 * too is the caller's: the span current there is the parent (OBS-44).
 */
@JvmSynthetic
internal fun startCallSpan(call: Call) {
    val span = call.requirePlan().callSpanLifecycle?.start(call, call.requireInitialRequest()) ?: return
    call.attachCallSpan(span)
}

/** Ends the call's span, if it has one, with the status of [delivered] or as [failure]. */
@JvmSynthetic
internal fun finishCallSpan(
    call: Call,
    delivered: Response?,
    failure: Throwable?,
) {
    val span = call.callSpan ?: return
    call.requirePlan().callSpanLifecycle?.finish(span, delivered, failure)
}

@Throws(IOException::class)
private fun prepareRunCall(call: Call) {
    call.parent?.registerBoundCall(call)
    onCallStart(call, call.requireInitialRequest())
    if (call.isAborted()) {
        throw call.abortException()
    }
}

/**
 * Finishes a call committed to [delivered]. A tracer that throws as the call's span ends, against its
 * contract (OBS-20), fails the call here, so nobody receives [delivered]: it is closed (PIPE-52), and
 * the call, already finished, is not finished again as a failure.
 */
private fun finishRunCallSuccess(
    call: Call,
    delivered: Response,
) {
    try {
        completeRunCallFinally(call, delivered = delivered, failure = null)
    } catch (t: Throwable) {
        throw closeSuppressing(delivered, t)
    }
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
    if (delivered == null) {
        call.tryMarkDone()
        call.sealAbortHooksAsAborted()
    }
    onCallFinish(call, call.requireInitialRequest(), delivered, failure)
    finishCallSpan(call, delivered, failure)
}

/**
 * Tail-call-optimized stage descent (SD-24, §6.2.3 rule 1).
 *
 * Runs request-only positions, inactive slots, and blocking transports inline without allocating a
 * coroutine state machine. Every suspend call inside this function is a pure tail `return` outside
 * any `try`/`catch`, so the Kotlin compiler emits zero continuation frames for `descend`.
 */
@Throws(IOException::class)
@JvmSynthetic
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
                    return invokeInterceptorAt(this, stage, idx + 1, 0, req, chainAttributes)
                }
                if (stage.hasAfter) {
                    return runPositionWithPostHooks(stage, idx + 1, req, chainAttributes)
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
            Stage.OutboundSecretFilterStage -> {
                req = OutboundSecretFilter.check(req, this, activePlan)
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
@JvmSynthetic
internal suspend fun Call.runPositionAfterInterceptors(
    stage: Stage.PositionStage,
    nextStage: Int,
    request: Request,
    chainAttributes: ChainAttributes?,
): Response {
    if (stage.hasAfter) {
        return runPositionWithPostHooks(stage, nextStage, request, chainAttributes)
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
@JvmSynthetic
internal suspend fun Call.runPositionWithPostHooks(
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
            val next =
                callUserCode {
                    requireNonNullResult(responseHooks[i].onResponse(current, this), "ResponseHook.onResponse")
                }
            current = next
            response = next
        }
        return current
    } catch (io: IOException) {
        val closed = closeSuppressing(response, io)
        throw if (closed is IOException) foldFailureHooks(this, stage.onFailure, closed) else closed
    } catch (t: Throwable) {
        val closed = closeSuppressing(response, t)
        throw if (closed === t) mapPositionFailure(this, stage.onFailure, t) else closed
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
        req =
            callUserCode {
                requireNonNullResult(hooks[i].onRequest(req, call), "RequestHook.onRequest")
            }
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
    applyReachedServer(call, current)
    for (i in hooks.indices) {
        try {
            val replaced = callUserCode { asNullable(hooks[i].onFailure(current, call)) }
            if (replaced == null) {
                // Keep the failure the hook was given rather than throw an unnamed NPE in its place.
                current.addSuppressed(IllegalStateException("FailureHook.onFailure returned null"))
            } else {
                current = replaced
                applyReachedServer(call, current)
            }
        } catch (replacement: IOException) {
            if (replacement !== current) {
                replacement.addSuppressed(current)
            }
            current = replacement
            applyReachedServer(call, current)
        }
    }
    // Once a call is cancelled, FailureHooks still observe the failure but cannot replace the
    // cancellation outcome (SD-22, PIPE-59).
    val mapped = mapCancelledIo(call, current)
    applyReachedServer(call, mapped)
    return mapped
}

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
            BlockingRegions.run(call, checkSyncInterrupt = !call.isAsync) {
                runInterceptorBody(call, invocation, interceptor, request, chain)
            }
        call.markSentElsewhere()
        invocation.finishNormally()
    } catch (t: Throwable) {
        throw invocation.finishAbnormally(t)
    } finally {
        call.currentForkOwner = prevOwner
        if (call.regionState is RegionTable) {
            call.onForkOwnerReturn(invocation)
        }
    }
    if (call.isAborted()) {
        throw closeSuppressing(returned, call.abortException())
    }
    return returned
}

@Throws(IOException::class)
private fun runInterceptorBody(
    call: Call,
    invocation: ChainInvocation,
    interceptor: Interceptor,
    request: Request,
    chain: Chain,
): Response =
    try {
        // A null fails here, and finishAbnormally closes the response it proceeded to.
        requireNonNullResult(interceptor.intercept(request, chain), "Interceptor.intercept")
    } catch (t: Throwable) {
        if (!invocation.isUnmodifiedProceedFailure(t) && !isProvenNotReached(t)) {
            call.markSentElsewhere()
        }
        throw t.wireFailure() ?: t
    }

/**
 * Shared transport execution invoked by [Call.descend] (SD-29, SD-33, §6.2.3).
 *
 * Under the async driver it calls `transport.executeAsync(request, call)` first; with no active event
 * sink (including an idle `Monitor` with zero subscribers, NFR-18 / EVT-2) it tail-calls
 * [Suspensions.awaitStage] when that is non-null, so this function allocates zero coroutine frames.
 * When it is null, and always under a driver that holds its thread (a blocking caller's, or an
 * interceptor's), it runs `transport.execute` through [executeBlockingBody] inside a blocking region.
 * The attempt events cost one observation check when no sink takes them.
 */
@Throws(IOException::class)
@JvmSynthetic
internal suspend fun executeTransportStage(
    call: Call,
    request: Request,
): Response {
    val transport = call.requirePlan().transport
    if (call.isAsync) {
        TransportFailures.checkBeforeSendAsync(call)
    } else {
        TransportFailures.checkBeforeSend(call)
    }
    call.totalAttempts += 1
    call.incrementOpenAttempts()
    emitAttemptStarted(call, request)
    val measureAttempt = call.isObserved(CoreEvents.ATTEMPT_FINISHED)
    val attemptStartNanos = if (measureAttempt) call.clock.nanoTime() else 0L
    val prevPhase = call.phase
    call.phase = Call.PHASE_TRANSPORT
    // A driver that holds its thread runs the exchange on it: waiting for a stage would hold the thread too,
    // and a nested pipeline's stage needs another thread of the call's executor to complete.
    val isHeld = !checkNotNull(coroutineContext[EngineDriver]).isAsync
    val stage =
        if (isHeld) {
            null
        } else {
            startAsyncStageOrNull(transport, request, call, measureAttempt, attemptStartNanos, prevPhase)
        }
    if (stage == null) {
        // Interrupting the thread an interceptor of an asynchronous call holds cancels the call, as it does
        // where that thread parks on a stage (SyncDriver); a flag set before is not that interrupt.
        val isCancelledByInterrupt = isHeld && call.isAsync && !Thread.currentThread().isInterrupted
        return executeBlockingBody(
            transport,
            call,
            request,
            measureAttempt,
            attemptStartNanos,
            prevPhase,
            isCancelledByInterrupt,
        )
    }
    if (!call.hasActiveEventSinks()) {
        return Suspensions.awaitStage(call, stage, isTransportStage = true, restorePhase = prevPhase)
    }
    return awaitTransportStageWithEvents(call, stage, measureAttempt, attemptStartNanos, prevPhase)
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
        emitAttemptFinished(call, raw, null, measureAttempt, attemptStartNanos)
        return raw
    } catch (t: Throwable) {
        throw failAttempt(call, t, response, measureAttempt, attemptStartNanos)
    } finally {
        call.phase = prevPhase
    }
}

@Throws(IOException::class)
@JvmSynthetic
internal fun executeBlockingTransport(
    transport: HttpTransport,
    call: Call,
    request: Request,
): Response {
    TransportFailures.checkBeforeSend(call)
    call.totalAttempts += 1
    call.incrementOpenAttempts()
    emitAttemptStarted(call, request)
    val measureAttempt = call.isObserved(CoreEvents.ATTEMPT_FINISHED)
    val attemptStartNanos = if (measureAttempt) call.clock.nanoTime() else 0L
    val prevPhase = call.phase
    call.phase = Call.PHASE_TRANSPORT
    return executeBlockingBody(transport, call, request, measureAttempt, attemptStartNanos, prevPhase)
}

@Throws(IOException::class)
private fun startAsyncStageOrNull(
    transport: HttpTransport,
    request: Request,
    call: Call,
    measureAttempt: Boolean,
    attemptStartNanos: Long,
    prevPhase: Int,
): CompletionStage<Response>? =
    try {
        callUserCode { transport.executeAsync(request, call) }
    } catch (io: IOException) {
        call.phase = prevPhase
        throw failAttempt(call, Suspensions.classifyStageIo(call, io), null, measureAttempt, attemptStartNanos)
    } catch (t: Throwable) {
        call.phase = prevPhase
        throw failAttempt(call, t, null, measureAttempt, attemptStartNanos)
    }

@Throws(IOException::class)
private fun executeBlockingBody(
    transport: HttpTransport,
    call: Call,
    request: Request,
    measureAttempt: Boolean,
    attemptStartNanos: Long,
    prevPhase: Int,
    isCancelledByInterrupt: Boolean = false,
): Response {
    var response: Response? = null
    try {
        val raw =
            BlockingRegions.run(call, checkSyncInterrupt = !call.isAsync) {
                runTransportExecute(transport, request, call)
            }
        response = raw
        checkUnabortedAfterTransport(call)
        emitAttemptFinished(call, raw, null, measureAttempt, attemptStartNanos)
        return raw
    } catch (t: Throwable) {
        if (isCancelledByInterrupt && Thread.currentThread().isInterrupted) {
            call.cancel(byDeadline = false)
        }
        throw failAttempt(call, t, response, measureAttempt, attemptStartNanos)
    } finally {
        call.phase = prevPhase
    }
}

/**
 * Ends a failed transport attempt and returns the error to throw: closes the response [held] by
 * the attempt, if any, maps an I/O [error] to the cancellation outcome once the call is cancelled
 * (SD-22, PIPE-59), records the transport abort phase, and emits `AttemptFinished` (EVT-4).
 */
private fun failAttempt(
    call: Call,
    error: Throwable,
    held: Response?,
    measureAttempt: Boolean,
    attemptStartNanos: Long,
): Throwable {
    val mapped = if (error is IOException) mapCancelledIo(call, error) else error
    val failure = closeSuppressing(held, mapped)
    recordTransportAbortPhaseIfNeeded(call, failure)
    emitAttemptFinished(call, null, failure, measureAttempt, attemptStartNanos)
    return failure
}

@Throws(IOException::class)
private fun checkUnabortedAfterTransport(call: Call) {
    if (call.isSelfOrAncestorAborted()) {
        throw call.selfOrAncestorAbortException()
    }
}

/**
 * Takes [response] over from the transport for the call that sent it, whether the transport blocked or
 * answered through a stage. The call reaches the exchange through the hooks the transport registered on
 * it (TRANSPORT-33), so a call that delivered the response before, a nested pipeline's or one the
 * transport answered with the same response, has no more part in it. An exchange that call had got the
 * response from is reached by no such hook, so it stays.
 */
@JvmSynthetic
internal fun adoptTransportResponse(response: Response): Response {
    when (val handle = response.abortHandle) {
        is Call -> response.abortHandle = null
        is CompositeAbortHandle -> response.abortHandle = handle.exchange
    }
    return response
}

@Throws(IOException::class)
private fun runTransportExecute(
    transport: HttpTransport,
    request: Request,
    call: Call,
): Response =
    try {
        adoptTransportResponse(
            callUserCode {
                asNullable(transport.execute(request, call)) ?: throw IOException(NULL_TRANSPORT_RESPONSE)
            },
        )
    } catch (io: IOException) {
        val classified = TransportFailures.classifyFromEngine(io, call)
        if (classified is NetworkException && !classified.mayHaveReachedServer) {
            call.decrementOpenAttempts()
        }
        throw classified
    }

/**
 * Once [call] is cancelled, keeps [io] if it already reports the cancellation and otherwise maps it
 * to the call's abort error; before that, returns [io] (SD-22, PIPE-59).
 */
@JvmSynthetic
internal fun mapCancelledIo(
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
 * sink (SD-18, SD-33, PIPE-55). Zero allocations beyond the transport itself on the happy path
 * while matching the engine's pre-send interrupt check and `IOException` classification.
 */
@Throws(IOException::class)
@JvmSynthetic
internal fun sendDirectPassthrough(
    transport: HttpTransport,
    request: Request,
    forCaller: Boolean,
): Response {
    checkDirectPassthroughBeforeSend(forCaller)
    return try {
        val response = runTransportExecute(transport, request, Call.NONE)
        if (Thread.currentThread().isInterrupted) {
            throw closeSuppressing(response, InterruptedIOException(CALL_INTERRUPTED))
        }
        response
    } catch (io: IOException) {
        throw if (forCaller) io.toSdkException(null) else io
    }
}

@Throws(IOException::class)
private fun checkDirectPassthroughBeforeSend(forCaller: Boolean) {
    try {
        TransportFailures.checkBeforeSend(Call.NONE)
    } catch (io: IOException) {
        throw if (forCaller) CallCancelledException(io.message, io, mayHaveReachedServer = false) else io
    }
}

/**
 * Fast path 2: no handlers, slots, or call span, with a timeout or event sink (SD-18).
 * Reuses the exact same [onCallStart], [executeBlockingTransport], [commitCallResponse],
 * [normalizeCallFailure], and [onCallFinish] helpers as [runCall] so fast path 2 and the engine
 * cannot diverge.
 */
@Throws(IOException::class)
@JvmSynthetic
internal fun sendDirectWithCall(
    plan: CallPlan,
    request: Request,
    options: RequestOptions,
    parent: Call?,
    forCaller: Boolean,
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
    val delivered =
        try {
            onCallStart(call, request)
            call.startAttemptDeadline()
            val raw = executeBlockingTransport(plan.transport, call, request)
            call.stopAttemptDeadline()
            commitCallResponse(call, raw)
        } catch (t: Throwable) {
            call.stopAttemptDeadline()
            val mapped = normalizeCallFailure(call, t)
            call.tryMarkDone()
            call.sealAbortHooksAsAborted()
            onCallFinish(call, request, delivered = null, failure = mapped)
            throw if (forCaller && mapped is IOException) mapped.toSdkException(call) else mapped
        }
    try {
        onCallFinish(call, request, delivered = delivered, failure = null)
    } catch (t: Throwable) {
        val closed = closeSuppressing(delivered, t)
        throw if (forCaller && closed is IOException) closed.toSdkException(call) else closed
    }
    return delivered
}

/**
 * Atomically marks [call] done and attaches [call] to [response]'s internal abort handle before
 * delivering [response] to the caller (SD-27). If cancellation or the call deadline beat delivery,
 * closes [response] (leaving [call]'s abort hooks intact for the cancelling thread) and throws the
 * abort error.
 */
@Throws(IOException::class)
@JvmSynthetic
internal fun commitCallResponse(
    call: Call,
    response: Response,
): Response {
    if (!call.tryMarkDone()) {
        throw closeSuppressing(response, call.abortException())
    }
    response.abortHandle = bindAbortHandle(call, response.abortHandle)
    return response
}

/**
 * Returns [error], or an I/O error carrying it when it is a cancellation that is not this call's own, so
 * a future failed with it does not read as cancelled by its caller (PIPE-57).
 */
@JvmSynthetic
internal fun wrapForeignCancellation(error: Throwable): Throwable =
    if (error is CancellationException) IOException("Foreign cancellation during call", error) else error

@JvmSynthetic
internal fun normalizeCallFailure(
    call: Call,
    error: Throwable,
): Throwable {
    val mapped =
        when {
            error is CancellationException && !call.isCancelled -> wrapForeignCancellation(error)
            call.isCancelled && error is IOException -> mapCancelledIo(call, error)
            call.isCallDeadlineFlagSet() && error is IOException && isCancellationIo(error) ->
                call.abortException(
                    error,
                )
            else -> error
        }
    applyReachedServer(call, mapped)
    return mapped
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
@JvmSynthetic
internal fun <T : Any> requireNonNullResult(
    value: T?,
    source: String,
): T = value ?: error("$source returned null")

/**
 * Widens a value Kotlin types as non-null to nullable, so a null a Java implementation returned
 * can be tested without the compiler calling the test senseless.
 */
@JvmSynthetic
internal fun <T : Any> asNullable(value: T?): T? = value
