/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.events

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.request.Method
import java.time.Duration
import java.util.Collections
import java.util.Objects

/**
 * Payload for [CoreEvents.CALL_STARTED] (SD-70, EVT-4).
 *
 * All URL strings are redacted before construction (EVT-6).
 */
public class CallStarted internal constructor(
    public val callId: Long,
    public val operationName: String?,
    public val method: Method,
    public val url: String,
    public val isSideCall: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is CallStarted &&
                    callId == other.callId &&
                    operationName == other.operationName &&
                    method == other.method &&
                    url == other.url &&
                    isSideCall == other.isSideCall
            )

    override fun hashCode(): Int = Objects.hash(callId, operationName, method, url, isSideCall)

    override fun toString(): String =
        "CallStarted(callId=$callId, operationName=$operationName, method=$method, url=$url, " +
            "isSideCall=$isSideCall)"
}

/**
 * Payload for [CoreEvents.CALL_FINISHED] (SD-70, EVT-4).
 *
 * [status] is absent (`null`) when no HTTP response arrived. [errorType] is the exception's
 * fully-qualified class name (`Class.getName()`), never a message (EVT-6).
 */
@Suppress("LongParameterList")
public class CallFinished internal constructor(
    public val callId: Long,
    public val operationName: String?,
    public val method: Method,
    public val url: String,
    public val outcome: Outcome,
    public val status: Int?,
    public val errorType: String?,
    public val durationNanos: Long,
    public val attempts: Int,
    public val hops: Int,
    public val isSideCall: Boolean,
) {
    /** Terminal outcome category of a pipeline call. */
    public enum class Outcome {
        SUCCESS,
        FAILURE,
        CANCELLED,
        DEADLINE_EXCEEDED,
    }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is CallFinished &&
                    callId == other.callId &&
                    operationName == other.operationName &&
                    method == other.method &&
                    url == other.url &&
                    outcome == other.outcome &&
                    status == other.status &&
                    errorType == other.errorType &&
                    durationNanos == other.durationNanos &&
                    attempts == other.attempts &&
                    hops == other.hops &&
                    isSideCall == other.isSideCall
            )

    override fun hashCode(): Int =
        Objects.hash(
            callId,
            operationName,
            method,
            url,
            outcome,
            status,
            errorType,
            durationNanos,
            attempts,
            hops,
            isSideCall,
        )

    override fun toString(): String =
        "CallFinished(callId=$callId, operationName=$operationName, method=$method, url=$url, " +
            "outcome=$outcome, status=$status, errorType=$errorType, durationNanos=$durationNanos, " +
            "attempts=$attempts, hops=$hops, isSideCall=$isSideCall)"
}

/**
 * Payload for [CoreEvents.ATTEMPT_STARTED] (SD-70, EVT-4).
 *
 * [url] is redacted before construction (EVT-6).
 */
public class AttemptStarted internal constructor(
    public val callId: Long,
    public val attempt: Int,
    public val hop: Int,
    public val isReplay: Boolean,
    public val url: String,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is AttemptStarted &&
                    callId == other.callId &&
                    attempt == other.attempt &&
                    hop == other.hop &&
                    isReplay == other.isReplay &&
                    url == other.url
            )

    override fun hashCode(): Int = Objects.hash(callId, attempt, hop, isReplay, url)

    override fun toString(): String =
        "AttemptStarted(callId=$callId, attempt=$attempt, hop=$hop, isReplay=$isReplay, url=$url)"
}

/**
 * Payload for [CoreEvents.ATTEMPT_FINISHED] (SD-70, EVT-4).
 *
 * [status] is `null` and [headers] is empty when the attempt failed before receiving headers.
 * Response [headers] are default-deny redacted with URL-valued headers scrubbed through
 * `UrlRedactor.redactUrlValue` (EVT-6).
 */
@Suppress("LongParameterList")
public class AttemptFinished internal constructor(
    public val callId: Long,
    public val attempt: Int,
    public val hop: Int,
    public val isReplay: Boolean,
    public val status: Int?,
    public val headers: Headers,
    public val errorType: String?,
    public val timeToHeadersNanos: Long,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is AttemptFinished &&
                    callId == other.callId &&
                    attempt == other.attempt &&
                    hop == other.hop &&
                    isReplay == other.isReplay &&
                    status == other.status &&
                    headers == other.headers &&
                    errorType == other.errorType &&
                    timeToHeadersNanos == other.timeToHeadersNanos
            )

    override fun hashCode(): Int =
        Objects.hash(
            callId,
            attempt,
            hop,
            isReplay,
            status,
            headers,
            errorType,
            timeToHeadersNanos,
        )

    override fun toString(): String =
        "AttemptFinished(callId=$callId, attempt=$attempt, hop=$hop, isReplay=$isReplay, " +
            "status=$status, headers=$headers, errorType=$errorType, " +
            "timeToHeadersNanos=$timeToHeadersNanos)"
}

/**
 * Payload for [CoreEvents.RETRY_SCHEDULED] (SD-70, EVT-4, RETRY-48).
 */
public class RetryScheduled internal constructor(
    public val callId: Long,
    public val reason: String,
    public val delay: Duration,
    public val isRetryAfterUsed: Boolean,
    public val nextAttempt: Int,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is RetryScheduled &&
                    callId == other.callId &&
                    reason == other.reason &&
                    delay == other.delay &&
                    isRetryAfterUsed == other.isRetryAfterUsed &&
                    nextAttempt == other.nextAttempt
            )

    override fun hashCode(): Int = Objects.hash(callId, reason, delay, isRetryAfterUsed, nextAttempt)

    override fun toString(): String =
        "RetryScheduled(callId=$callId, reason=$reason, delay=$delay, " +
            "isRetryAfterUsed=$isRetryAfterUsed, nextAttempt=$nextAttempt)"
}

/**
 * Payload for [CoreEvents.REDIRECT_FOLLOWED] (SD-70, EVT-4, REDIR-30).
 *
 * [from] and [to] are redacted URLs; [removedHeaders] is an unmodifiable copy (EVT-6).
 */
public class RedirectFollowed internal constructor(
    public val callId: Long,
    public val from: String,
    public val to: String,
    public val status: Int,
    public val isCrossOrigin: Boolean,
    removedHeaders: Set<String>,
) {
    public val removedHeaders: Set<String> = unmodifiableCopy(removedHeaders)

    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is RedirectFollowed &&
                    callId == other.callId &&
                    from == other.from &&
                    to == other.to &&
                    status == other.status &&
                    isCrossOrigin == other.isCrossOrigin &&
                    removedHeaders == other.removedHeaders
            )

    override fun hashCode(): Int = Objects.hash(callId, from, to, status, isCrossOrigin, removedHeaders)

    override fun toString(): String =
        "RedirectFollowed(callId=$callId, from=$from, to=$to, status=$status, " +
            "isCrossOrigin=$isCrossOrigin, removedHeaders=$removedHeaders)"
}

/**
 * Payload for [CoreEvents.AUTH_CHALLENGED] (SD-70, EVT-4, AUTH-30).
 */
public class AuthChallenged internal constructor(
    public val callId: Long,
    public val scheme: String,
    public val isReplayed: Boolean,
    public val reason: String,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is AuthChallenged &&
                    callId == other.callId &&
                    scheme == other.scheme &&
                    isReplayed == other.isReplayed &&
                    reason == other.reason
            )

    override fun hashCode(): Int = Objects.hash(callId, scheme, isReplayed, reason)

    override fun toString(): String =
        "AuthChallenged(callId=$callId, scheme=$scheme, isReplayed=$isReplayed, reason=$reason)"
}

/**
 * Payload for [CoreEvents.CREDENTIAL_REFRESHED] (SD-70, EVT-4, AUTH-44).
 */
public class CredentialRefreshed internal constructor(
    public val callId: Long,
    public val scheme: String,
    public val isAheadOfExpiry: Boolean,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is CredentialRefreshed &&
                    callId == other.callId &&
                    scheme == other.scheme &&
                    isAheadOfExpiry == other.isAheadOfExpiry
            )

    override fun hashCode(): Int = Objects.hash(callId, scheme, isAheadOfExpiry)

    override fun toString(): String =
        "CredentialRefreshed(callId=$callId, scheme=$scheme, isAheadOfExpiry=$isAheadOfExpiry)"
}

/**
 * Payload for [CoreEvents.SECRET_STRIPPED] (SD-70, EVT-4, TRUST-3).
 *
 * [headerNames] and [queryParameterNames] are unmodifiable copies holding names only, never
 * values; [targetOrigin] is redacted (EVT-6).
 */
public class SecretStripped internal constructor(
    public val callId: Long,
    headerNames: Set<String>,
    queryParameterNames: Set<String>,
    public val targetOrigin: String,
) {
    public val headerNames: Set<String> = unmodifiableCopy(headerNames)
    public val queryParameterNames: Set<String> = unmodifiableCopy(queryParameterNames)

    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is SecretStripped &&
                    callId == other.callId &&
                    headerNames == other.headerNames &&
                    queryParameterNames == other.queryParameterNames &&
                    targetOrigin == other.targetOrigin
            )

    override fun hashCode(): Int = Objects.hash(callId, headerNames, queryParameterNames, targetOrigin)

    override fun toString(): String =
        "SecretStripped(callId=$callId, headerNames=$headerNames, " +
            "queryParameterNames=$queryParameterNames, targetOrigin=$targetOrigin)"
}

/**
 * Payload for [CoreEvents.DEADLINE_EXCEEDED] (SD-70, EVT-4, EVT-5).
 */
public class DeadlineExceeded internal constructor(
    public val callId: Long,
    public val phase: CallPhase,
    public val elapsedNanos: Long,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is DeadlineExceeded &&
                    callId == other.callId &&
                    phase == other.phase &&
                    elapsedNanos == other.elapsedNanos
            )

    override fun hashCode(): Int = Objects.hash(callId, phase, elapsedNanos)

    override fun toString(): String = "DeadlineExceeded(callId=$callId, phase=$phase, elapsedNanos=$elapsedNanos)"
}

/**
 * Payload for [CoreEvents.CALL_CANCELLED] (SD-70, EVT-4, EVT-5).
 */
public class CallCancelled internal constructor(
    public val callId: Long,
    public val phase: CallPhase,
    public val elapsedNanos: Long,
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (
                other is CallCancelled &&
                    callId == other.callId &&
                    phase == other.phase &&
                    elapsedNanos == other.elapsedNanos
            )

    override fun hashCode(): Int = Objects.hash(callId, phase, elapsedNanos)

    override fun toString(): String = "CallCancelled(callId=$callId, phase=$phase, elapsedNanos=$elapsedNanos)"
}

private fun unmodifiableCopy(source: Set<String>): Set<String> =
    if (source.isEmpty()) {
        Collections.emptySet()
    } else {
        Collections.unmodifiableSet(LinkedHashSet(source))
    }
