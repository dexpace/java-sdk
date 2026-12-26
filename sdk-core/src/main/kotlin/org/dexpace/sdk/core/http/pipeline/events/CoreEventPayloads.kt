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
 *
 * @property callId Unique identifier of the call.
 * @property operationName Logical operation name from request options, or `null` when unset.
 * @property method HTTP method of the initial request.
 * @property url Redacted initial request URL.
 * @property isSideCall `true` when this call runs on the side pipeline.
 */
public class CallStarted private constructor(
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            operationName: String?,
            method: Method,
            url: String,
            isSideCall: Boolean,
        ): CallStarted = CallStarted(callId, operationName, method, url, isSideCall)
    }
}

/**
 * Payload for [CoreEvents.CALL_FINISHED] (SD-70, EVT-4).
 *
 * [status] is absent (`null`) when no HTTP response arrived. [errorType] is the exception's
 * fully-qualified class name (`Class.getName()`), never a message (EVT-6).
 *
 * @property callId Unique identifier of the call.
 * @property operationName Logical operation name from request options, or `null` when unset.
 * @property method HTTP method of the initial request.
 * @property url Redacted URL of the initial request.
 * @property outcome Terminal outcome category of the call.
 * @property status HTTP status code of the final response, or `null` if no response arrived.
 * @property errorType Fully-qualified class name of the terminal error, or `null` on success.
 * @property durationNanos Elapsed call duration in nanoseconds.
 * @property attempts Number of transport attempts executed during the call.
 * @property hops Number of redirect hops followed during the call.
 * @property isSideCall `true` when this call ran on the side pipeline.
 */
@Suppress("LongParameterList")
public class CallFinished private constructor(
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
        /** The call completed with a response and no unhandled failure. */
        SUCCESS,

        /** The call terminated with an error other than cancellation or deadline expiry. */
        FAILURE,

        /** The call was cancelled by the caller or via thread interruption. */
        CANCELLED,

        /** The call exceeded its configured total deadline. */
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

    internal companion object {
        @Suppress("LongParameterList")
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            operationName: String?,
            method: Method,
            url: String,
            outcome: Outcome,
            status: Int?,
            errorType: String?,
            durationNanos: Long,
            attempts: Int,
            hops: Int,
            isSideCall: Boolean,
        ): CallFinished =
            CallFinished(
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
    }
}

/**
 * Payload for [CoreEvents.ATTEMPT_STARTED] (SD-70, EVT-4).
 *
 * [url] is redacted before construction (EVT-6).
 *
 * @property callId Unique identifier of the call.
 * @property attempt One-based retry attempt number for the current hop.
 * @property hop Zero-based redirect hop index.
 * @property isReplay `true` when this attempt is an authentication-challenge replay.
 * @property url Redacted request URL for this attempt.
 */
public class AttemptStarted private constructor(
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            attempt: Int,
            hop: Int,
            isReplay: Boolean,
            url: String,
        ): AttemptStarted = AttemptStarted(callId, attempt, hop, isReplay, url)
    }
}

/**
 * Payload for [CoreEvents.ATTEMPT_FINISHED] (SD-70, EVT-4).
 *
 * [status] is `null` and [headers] is empty when the attempt failed before receiving headers.
 * Response [headers] are default-deny redacted with URL-valued headers scrubbed through
 * `UrlRedactor.redactUrlValue` (EVT-6).
 *
 * @property callId Unique identifier of the call.
 * @property attempt One-based retry attempt number for the current hop.
 * @property hop Zero-based redirect hop index.
 * @property isReplay `true` when this attempt was an authentication-challenge replay.
 * @property status HTTP status code of the response, or `null` when no response arrived.
 * @property headers Default-deny redacted response headers, or empty when no response arrived.
 * @property errorType Fully-qualified class name of the attempt failure, or `null` on response.
 * @property timeToHeadersNanos Elapsed nanoseconds from attempt start until headers or failure.
 */
@Suppress("LongParameterList")
public class AttemptFinished private constructor(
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

    internal companion object {
        @Suppress("LongParameterList")
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            attempt: Int,
            hop: Int,
            isReplay: Boolean,
            status: Int?,
            headers: Headers,
            errorType: String?,
            timeToHeadersNanos: Long,
        ): AttemptFinished =
            AttemptFinished(
                callId,
                attempt,
                hop,
                isReplay,
                status,
                headers,
                errorType,
                timeToHeadersNanos,
            )
    }
}

/**
 * Payload for [CoreEvents.RETRY_SCHEDULED] (SD-70, EVT-4, RETRY-48).
 *
 * @property callId Unique identifier of the call.
 * @property reason Machine-readable reason the previous attempt is being retried.
 * @property delay Delay scheduled before the next attempt begins.
 * @property isRetryAfterUsed `true` when the delay came from a `Retry-After` response header.
 * @property nextAttempt One-based index of the upcoming attempt.
 */
public class RetryScheduled private constructor(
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            reason: String,
            delay: Duration,
            isRetryAfterUsed: Boolean,
            nextAttempt: Int,
        ): RetryScheduled = RetryScheduled(callId, reason, delay, isRetryAfterUsed, nextAttempt)
    }
}

/**
 * Payload for [CoreEvents.REDIRECT_FOLLOWED] (SD-70, EVT-4, REDIR-30).
 *
 * [from] and [to] are redacted URLs; [removedHeaders] is an unmodifiable copy (EVT-6).
 *
 * @property callId Unique identifier of the call.
 * @property from Redacted source URL that returned the redirect response.
 * @property to Redacted destination URL resolved from the `Location` header.
 * @property status Redirect HTTP status code (e.g. `301`, `302`, `307`, `308`).
 * @property isCrossOrigin `true` when [to]'s origin is not in the call's trusted origin set (REDIR-8).
 */
public class RedirectFollowed private constructor(
    public val callId: Long,
    public val from: String,
    public val to: String,
    public val status: Int,
    public val isCrossOrigin: Boolean,
    removedHeaders: Set<String>,
) {
    /** Unmodifiable set of header names removed before following the redirect. */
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            from: String,
            to: String,
            status: Int,
            isCrossOrigin: Boolean,
            removedHeaders: Set<String>,
        ): RedirectFollowed = RedirectFollowed(callId, from, to, status, isCrossOrigin, removedHeaders)
    }
}

/**
 * Payload for [CoreEvents.AUTH_CHALLENGED] (SD-70, EVT-4, AUTH-30).
 *
 * @property callId Unique identifier of the call.
 * @property scheme Authentication scheme named by the challenge.
 * @property isReplayed `true` when the authenticator triggered a replay attempt.
 * @property reason Short machine-readable outcome or challenge reason.
 */
public class AuthChallenged private constructor(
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            scheme: String,
            isReplayed: Boolean,
            reason: String,
        ): AuthChallenged = AuthChallenged(callId, scheme, isReplayed, reason)
    }
}

/**
 * Payload for [CoreEvents.CREDENTIAL_REFRESHED] (SD-70, EVT-4, AUTH-44).
 *
 * @property callId Unique identifier of the call.
 * @property scheme Authentication scheme whose credential was refreshed.
 * @property isAheadOfExpiry `true` for a proactive pre-expiry refresh, `false` for reactive.
 */
public class CredentialRefreshed private constructor(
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            scheme: String,
            isAheadOfExpiry: Boolean,
        ): CredentialRefreshed = CredentialRefreshed(callId, scheme, isAheadOfExpiry)
    }
}

/**
 * Payload for [CoreEvents.SECRET_STRIPPED] (SD-70, EVT-4, TRUST-3).
 *
 * [headerNames] and [queryParameterNames] are unmodifiable copies holding names only, never
 * values; [targetOrigin] is redacted (EVT-6).
 *
 * @property callId Unique identifier of the call.
 * @property targetOrigin Redacted origin or authority of the untrusted target URL.
 */
public class SecretStripped private constructor(
    public val callId: Long,
    headerNames: Set<String>,
    queryParameterNames: Set<String>,
    public val targetOrigin: String,
) {
    /** Unmodifiable set of secret header names stripped from the outgoing request. */
    public val headerNames: Set<String> = unmodifiableCopy(headerNames)

    /** Unmodifiable set of secret query parameter names stripped from the outgoing URL. */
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            headerNames: Set<String>,
            queryParameterNames: Set<String>,
            targetOrigin: String,
        ): SecretStripped = SecretStripped(callId, headerNames, queryParameterNames, targetOrigin)
    }
}

/**
 * Payload for [CoreEvents.DEADLINE_EXCEEDED] (SD-70, EVT-4, EVT-5).
 *
 * @property callId Unique identifier of the call.
 * @property phase Lifecycle phase the call was in when its deadline expired.
 * @property elapsedNanos Elapsed call duration in nanoseconds at deadline expiry.
 */
public class DeadlineExceeded private constructor(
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            phase: CallPhase,
            elapsedNanos: Long,
        ): DeadlineExceeded = DeadlineExceeded(callId, phase, elapsedNanos)
    }
}

/**
 * Payload for [CoreEvents.CALL_CANCELLED] (SD-70, EVT-4, EVT-5).
 *
 * @property callId Unique identifier of the call.
 * @property phase Lifecycle phase the call was in when cancellation was observed.
 * @property elapsedNanos Elapsed call duration in nanoseconds at cancellation.
 */
public class CallCancelled private constructor(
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

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            callId: Long,
            phase: CallPhase,
            elapsedNanos: Long,
        ): CallCancelled = CallCancelled(callId, phase, elapsedNanos)
    }
}

private fun unmodifiableCopy(source: Set<String>): Set<String> =
    if (source.isEmpty()) {
        Collections.emptySet()
    } else {
        Collections.unmodifiableSet(LinkedHashSet(source))
    }
