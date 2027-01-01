/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.hasActiveEventSinks
import org.dexpace.sdk.core.client.isCancellationIo
import org.dexpace.sdk.core.client.recordAbortPhaseIfUnset
import org.dexpace.sdk.core.client.resolveAbortPhase
import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished
import org.dexpace.sdk.core.http.pipeline.events.AttemptStarted
import org.dexpace.sdk.core.http.pipeline.events.CallCancelled
import org.dexpace.sdk.core.http.pipeline.events.CallDeadlineExceeded
import org.dexpace.sdk.core.http.pipeline.events.CallFinished
import org.dexpace.sdk.core.http.pipeline.events.CallStarted
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response

/**
 * Shared call and attempt event lifecycle helpers invoked identically by [Call.runCall] and
 * [sendDirectWithCall] so fast path 2 cannot diverge from the engine (SD-18, SD-70, EVT-4, EVT-5).
 */
@JvmSynthetic
internal fun onCallStart(
    call: Call,
    request: Request,
) {
    if (!call.hasActiveEventSinks()) {
        return
    }
    if (!call.hasStartNanos && isAnyCallTimingEventObserved(call)) {
        call.recordStartNanos(call.clock.nanoTime())
    }
    call.emitIfObserved(CoreEvents.CALL_STARTED) {
        CallStarted(
            callId = call.id,
            operationName = call.options.operationName,
            method = request.method,
            url = EventRedactor.redactUrl(call, request.url),
            isSideCall = call.isSideCall,
        )
    }
}

/**
 * Raises terminal abort (`CALL_DEADLINE_EXCEEDED` / `CALL_CANCELLED`) and `CALL_FINISHED` events on the
 * engine's own thread as the call unwinds (SD-70, EVT-5, PIPE-58).
 */
@JvmSynthetic
internal fun onCallFinish(
    call: Call,
    request: Request,
    delivered: Response?,
    failure: Throwable?,
) {
    if (!call.hasActiveEventSinks()) {
        return
    }
    val outcome = resolveCallOutcome(call, delivered, failure)
    var durationNanos = -1L
    when (outcome) {
        CallFinished.Outcome.DEADLINE_EXCEEDED -> {
            call.emitIfObserved(CoreEvents.CALL_DEADLINE_EXCEEDED) {
                if (durationNanos < 0L) {
                    durationNanos = computeCallDurationNanos(call)
                }
                CallDeadlineExceeded(
                    callId = call.id,
                    phase = call.resolveAbortPhase(),
                    durationNanos = durationNanos,
                )
            }
        }
        CallFinished.Outcome.CANCELLED -> {
            call.emitIfObserved(CoreEvents.CALL_CANCELLED) {
                if (durationNanos < 0L) {
                    durationNanos = computeCallDurationNanos(call)
                }
                CallCancelled(
                    callId = call.id,
                    phase = call.resolveAbortPhase(),
                    durationNanos = durationNanos,
                )
            }
        }
        else -> Unit
    }
    call.emitIfObserved(CoreEvents.CALL_FINISHED) {
        if (durationNanos < 0L) {
            durationNanos = computeCallDurationNanos(call)
        }
        CallFinished(
            callId = call.id,
            operationName = call.options.operationName,
            method = request.method,
            url = EventRedactor.redactUrl(call, request.url),
            outcome = outcome,
            status = delivered?.status?.code ?: (failure as? HttpException)?.status?.code,
            errorType = if (delivered == null) failure?.javaClass?.name else null,
            durationNanos = durationNanos,
            attempts = call.totalAttempts,
            hops = call.hop,
            isSideCall = call.isSideCall,
        )
    }
}

@JvmSynthetic
internal fun emitAttemptStarted(
    call: Call,
    request: Request,
) {
    call.emitIfObserved(CoreEvents.ATTEMPT_STARTED) {
        AttemptStarted(
            callId = call.id,
            attempt = call.attempt,
            hop = call.hop,
            isReplay = call.isReplay,
            url = EventRedactor.redactUrl(call, request.url),
        )
    }
}

@JvmSynthetic
internal fun emitAttemptFinished(
    call: Call,
    response: Response?,
    error: Throwable?,
    measureAttempt: Boolean,
    attemptStartNanos: Long,
) {
    call.emitIfObserved(CoreEvents.ATTEMPT_FINISHED) {
        val timeToHeadersNanos =
            if (measureAttempt) {
                (call.clock.nanoTime() - attemptStartNanos).coerceAtLeast(0L)
            } else {
                0L
            }
        AttemptFinished(
            callId = call.id,
            attempt = call.attempt,
            hop = call.hop,
            isReplay = call.isReplay,
            status = response?.status?.code,
            headers =
                if (response != null) {
                    EventRedactor.redactHeaders(call, response.headers)
                } else {
                    Headers.EMPTY
                },
            errorType = error?.javaClass?.name,
            timeToHeadersNanos = timeToHeadersNanos,
        )
    }
}

@JvmSynthetic
internal fun recordTransportAbortPhaseIfNeeded(
    call: Call,
    error: Throwable,
) {
    if (call.isAborted() || error is DeadlineExceededException || isCancellationIo(error)) {
        call.recordAbortPhaseIfUnset(Call.PHASE_TRANSPORT)
    }
}

private fun isAnyCallTimingEventObserved(call: Call): Boolean =
    call.isObserved(CoreEvents.CALL_FINISHED) ||
        call.isObserved(CoreEvents.CALL_DEADLINE_EXCEEDED) ||
        call.isObserved(CoreEvents.CALL_CANCELLED)

private fun resolveCallOutcome(
    call: Call,
    delivered: Response?,
    failure: Throwable?,
): CallFinished.Outcome =
    when {
        delivered != null -> CallFinished.Outcome.SUCCESS
        failure is DeadlineExceededException || (call.isCallDeadlineFlagSet() && !call.isCancelled) ->
            CallFinished.Outcome.DEADLINE_EXCEEDED
        call.isCancelled || isCancellationIo(failure) ->
            CallFinished.Outcome.CANCELLED
        else -> CallFinished.Outcome.FAILURE
    }

private fun computeCallDurationNanos(call: Call): Long =
    if (call.hasStartNanos) {
        (call.clock.nanoTime() - call.startNanos).coerceAtLeast(0L)
    } else {
        0L
    }
