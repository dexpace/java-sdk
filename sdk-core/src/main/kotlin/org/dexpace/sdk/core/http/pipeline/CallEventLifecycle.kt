/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.hasEventSinks
import org.dexpace.sdk.core.client.recordAbortPhaseIfUnset
import org.dexpace.sdk.core.client.resolveAbortPhase
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished
import org.dexpace.sdk.core.http.pipeline.events.AttemptStarted
import org.dexpace.sdk.core.http.pipeline.events.CallCancelled
import org.dexpace.sdk.core.http.pipeline.events.CallFinished
import org.dexpace.sdk.core.http.pipeline.events.CallStarted
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.DeadlineExceeded
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.HttpException
import java.io.InterruptedIOException

/**
 * Shared call and attempt event lifecycle helpers invoked identically by [Call.runCall] and
 * [sendFastPath2] so fast path 2 cannot diverge from the engine (SD-18, SD-70, EVT-4, EVT-5).
 */
internal fun onCallStart(
    call: Call,
    request: Request,
) {
    if (!call.hasEventSinks()) {
        return
    }
    if (!call.hasStartNanos && isAnyCallTimingEventObserved(call)) {
        call.startNanos = call.clock.monotonic()
        call.hasStartNanos = true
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
 * Raises terminal abort (`DEADLINE_EXCEEDED` / `CALL_CANCELLED`) and `CALL_FINISHED` events on the
 * engine's own thread as the call unwinds (SD-70, EVT-5, PIPE-58).
 */
internal fun onCallFinish(
    call: Call,
    request: Request,
    delivered: Response?,
    failure: Throwable?,
) {
    if (!call.hasEventSinks()) {
        return
    }
    val outcome = resolveCallOutcome(call, delivered, failure)
    var elapsedNanos = -1L
    when (outcome) {
        CallFinished.Outcome.DEADLINE_EXCEEDED -> {
            call.emitIfObserved(CoreEvents.DEADLINE_EXCEEDED) {
                if (elapsedNanos < 0L) {
                    elapsedNanos = computeCallElapsedNanos(call)
                }
                DeadlineExceeded(
                    callId = call.id,
                    phase = call.resolveAbortPhase(),
                    elapsedNanos = elapsedNanos,
                )
            }
        }
        CallFinished.Outcome.CANCELLED -> {
            call.emitIfObserved(CoreEvents.CALL_CANCELLED) {
                if (elapsedNanos < 0L) {
                    elapsedNanos = computeCallElapsedNanos(call)
                }
                CallCancelled(
                    callId = call.id,
                    phase = call.resolveAbortPhase(),
                    elapsedNanos = elapsedNanos,
                )
            }
        }
        else -> Unit
    }
    call.emitIfObserved(CoreEvents.CALL_FINISHED) {
        if (elapsedNanos < 0L) {
            elapsedNanos = computeCallElapsedNanos(call)
        }
        CallFinished(
            callId = call.id,
            operationName = call.options.operationName,
            method = request.method,
            url = EventRedactor.redactUrl(call, request.url),
            outcome = outcome,
            status = delivered?.status?.code ?: (failure as? HttpException)?.status?.code,
            errorType = if (delivered == null) failure?.javaClass?.name else null,
            durationNanos = elapsedNanos,
            attempts = call.totalAttempts,
            hops = call.hop,
            isSideCall = call.isSideCall,
        )
    }
}

internal fun emitAttemptStarted(
    call: Call,
    attempt: Int,
    hop: Int,
    isReplay: Boolean,
    request: Request,
) {
    call.emitIfObserved(CoreEvents.ATTEMPT_STARTED) {
        AttemptStarted(
            callId = call.id,
            attempt = attempt,
            hop = hop,
            isReplay = isReplay,
            url = EventRedactor.redactUrl(call, request.url),
        )
    }
}

@Suppress("LongParameterList")
internal fun emitAttemptFinished(
    call: Call,
    attempt: Int,
    hop: Int,
    isReplay: Boolean,
    response: Response?,
    error: Throwable?,
    measureAttempt: Boolean,
    attemptStartNanos: Long,
) {
    call.emitIfObserved(CoreEvents.ATTEMPT_FINISHED) {
        val timeToHeadersNanos =
            if (measureAttempt) {
                (call.clock.monotonic() - attemptStartNanos).coerceAtLeast(0L)
            } else {
                0L
            }
        AttemptFinished(
            callId = call.id,
            attempt = attempt,
            hop = hop,
            isReplay = isReplay,
            status = response?.status?.code,
            headers =
                if (response != null) {
                    EventRedactor.redactHeaders(call, response.headers)
                } else {
                    EventRedactor.EMPTY_HEADERS
                },
            errorType = error?.javaClass?.name,
            timeToHeadersNanos = timeToHeadersNanos,
        )
    }
}

internal fun recordTransportAbortPhaseIfNeeded(
    call: Call,
    error: Throwable,
) {
    if (call.isAborted() || error is DeadlineExceededException || error is InterruptedIOException) {
        call.recordAbortPhaseIfUnset(Call.PHASE_TRANSPORT)
    }
}

private fun isAnyCallTimingEventObserved(call: Call): Boolean =
    call.isObserved(CoreEvents.CALL_FINISHED) ||
        call.isObserved(CoreEvents.DEADLINE_EXCEEDED) ||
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
        call.isCancelled || failure is InterruptedIOException ->
            CallFinished.Outcome.CANCELLED
        else -> CallFinished.Outcome.FAILURE
    }

private fun computeCallElapsedNanos(call: Call): Long =
    if (call.hasStartNanos) {
        (call.clock.monotonic() - call.startNanos).coerceAtLeast(0L)
    } else {
        0L
    }
