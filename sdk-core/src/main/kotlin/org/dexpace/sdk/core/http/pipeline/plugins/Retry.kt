/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.RetryClassifiable
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.SlotKind
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.RetryClassifier
import java.io.IOException
import java.time.Duration
import java.util.Collections
import java.util.IdentityHashMap

/**
 * Built-in pipeline plugin configuring the runtime's Retry slot (SD-54, SD-55, RETRY-1..50).
 *
 * Retries failed exchanges iteratively on both blocking (`send`) and asynchronous (`sendAsync`)
 * paths when BOTH axes hold:
 * 1. **Retryable condition** — judged by [retryPredicate] (by default [defaultPredicate]: statuses `408`,
 *    `429`, and `500..599` except `501` and `505`; `IOException`s honoring [RetryClassifiable] on the
 *    error or its cause chain, falling back to `IOException`/`TimeoutException`). Cancelled calls,
 *    expired call deadlines, and interrupted threads are always terminal and never retried. Only an
 *    `IOException` fails an attempt, so a `RuntimeException` that implements [RetryClassifiable]
 *    propagates without a retry (#249 asked otherwise and was declined).
 * 2. **Re-sendable request** — a request is retry-safe iff either (a) it has no body and its
 *    method is idempotent (`GET`, `HEAD`, `OPTIONS`, `PUT`, `DELETE`) or it carries
 *    [idempotencyHeader], OR (b) it has a body and `body.isReplayable()` is `true`.
 *
 * ## RFC 9110 §9.2.2 departures (tracked in #566)
 * Two aspects of the default policy follow `docs/product-spec.md` (`RETRY-5` and `RETRY-12`) and
 * intentionally depart from RFC 9110 §9.2.2's `SHOULD NOT` guidance; whether to narrow them is
 * tracked in #566:
 * - A non-idempotent request (such as `POST` or `PATCH`) with a **replayable** body is considered
 *   re-sendable even without [idempotencyHeader]. Callers that require strict RFC 9110 §9.2.2
 *   idempotency should install an idempotency-key plugin or supply a custom [retryPredicate]
 *   that rejects non-idempotent methods without a key.
 * - The default retry budget (`maxRetries = 2`, three total sends) may retry a failed automatic
 *   retry; callers wanting at most one retry can configure `maxRetries(1)`.
 *
 * ## Delay precedence and give-up
 * Delays resolve in order: non-null [delayStrategy] override → parsed pacing header from
 * [retryAfterHeaders] (response path only) → [fixedDelay] → exponential backoff
 * (`baseDelay * 2^(attempt - 1)` capped at [maxDelay] with fixed ±10% symmetric jitter). Every
 * chosen delay is clamped to 365 days; if it exceeds [maxWait] or is not strictly shorter than
 * the time left before the call deadline, Retry gives up without waiting and returns the last
 * response unclosed (or rethrows the last failure with prior failures attached as suppressed).
 *
 * ## Thread-safety
 * Immutable and stateless after [Builder.build]; safe to share across concurrent calls and
 * derived pipelines.
 */
@Suppress("LongParameterList")
public class Retry private constructor(
    /** Default retry budget when the call's `RequestOptions.maxRetries` is absent (`0` = no retries). */
    @get:JvmSynthetic
    internal val maxRetries: Int,
    /** Initial exponential backoff delay before the first retry (`attempt == 1`). */
    @get:JvmSynthetic
    internal val baseDelay: Duration,
    /** Upper cap on computed exponential backoff delays. */
    @get:JvmSynthetic
    internal val maxDelay: Duration,
    /** Longest single wait Retry will perform (server hints included); longer delays give up. */
    @get:JvmSynthetic
    internal val maxWait: Duration,
    /** Optional flat delay replacing exponential backoff when no override or pacing hint applies. */
    @get:JvmSynthetic
    internal val fixedDelay: Duration?,
    retryAfterHeaders: List<HttpHeaderName>,
    /** Predicate deciding whether a response or `IOException` is retryable. */
    @get:JvmSynthetic
    internal val retryPredicate: RetryPredicate,
    /** Optional caller delay override consulted before pacing headers and backoff. */
    @get:JvmSynthetic
    internal val delayStrategy: RetryDelayStrategy?,
    /** Request header whose presence makes a body-less non-idempotent request re-sendable. */
    @get:JvmSynthetic
    internal val idempotencyHeader: HttpHeaderName,
    /** Optional per-attempt request header stamped with the 1-based attempt number (`1`, `2`, ...). */
    @get:JvmSynthetic
    internal val attemptHeader: HttpHeaderName?,
) : HttpPlugin {
    /** Unmodifiable ordered list of response headers consulted for server pacing hints. */
    @get:JvmSynthetic
    internal val retryAfterHeaders: List<HttpHeaderName> =
        if (retryAfterHeaders.isEmpty()) {
            Collections.emptyList()
        } else {
            Collections.unmodifiableList(ArrayList(retryAfterHeaders))
        }

    private val stage: RetryStage = RetryStage(this)

    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.configureSlot(SlotKind.RETRY, stage)
    }

    /** Returns a new [Builder] pre-populated with this [Retry] plugin's configuration. */
    public fun newBuilder(): Builder = Builder.from(this)

    override fun toString(): String =
        "Retry(maxRetries=$maxRetries, baseDelay=$baseDelay, maxDelay=$maxDelay, maxWait=$maxWait, " +
            "fixedDelay=$fixedDelay, retryAfterHeaders=$retryAfterHeaders, " +
            "idempotencyHeader=$idempotencyHeader, attemptHeader=$attemptHeader)"

    /**
     * Mutable builder for [Retry] (SD-54, RETRY-49).
     *
     * Not thread-safe; confine to a single thread until [build] returns the immutable plugin.
     */
    public class Builder private constructor() : SdkBuilder<Retry> {
        private var maxRetries: Int = DEFAULT_MAX_RETRIES
        private var baseDelay: Duration = defaultBaseDelay
        private var maxDelay: Duration = defaultMaxDelay
        private var maxWait: Duration = defaultMaxWait
        private var fixedDelay: Duration? = null
        private var retryAfterHeaders: List<HttpHeaderName> = defaultRetryAfterHeaders
        private var retryPredicate: RetryPredicate = DefaultRetryPredicate
        private var delayStrategy: RetryDelayStrategy? = null
        private var idempotencyHeader: HttpHeaderName = HttpHeaderName.IDEMPOTENCY_KEY
        private var attemptHeader: HttpHeaderName? = null

        private constructor(source: Retry) : this() {
            maxRetries = source.maxRetries
            baseDelay = source.baseDelay
            maxDelay = source.maxDelay
            maxWait = source.maxWait
            fixedDelay = source.fixedDelay
            retryAfterHeaders = ArrayList(source.retryAfterHeaders)
            retryPredicate = source.retryPredicate
            delayStrategy = source.delayStrategy
            idempotencyHeader = source.idempotencyHeader
            attemptHeader = source.attemptHeader
        }

        /**
         * Sets the maximum number of retries after the initial attempt (default `2`, i.e. 3 total
         * sends). `0` disables retries; negative values are rejected by [build].
         */
        public fun maxRetries(value: Int): Builder =
            apply {
                maxRetries = value
            }

        /**
         * Sets the initial exponential backoff delay (default `200 ms`). Zero is allowed; negative
         * durations are rejected by [build].
         */
        public fun baseDelay(value: Duration): Builder =
            apply {
                baseDelay = value
            }

        /**
         * Sets the cap on computed exponential backoff delays (default `8 s`). Zero is allowed;
         * negative durations are rejected by [build].
         */
        public fun maxDelay(value: Duration): Builder =
            apply {
                maxDelay = value
            }

        /**
         * Sets the maximum single wait Retry will perform, including server pacing hints (default
         * `60 s`). Any delay strictly greater than [value] causes Retry to give up immediately
         * without waiting. Zero is allowed (never waits for positive delays); negative durations
         * are rejected by [build].
         */
        public fun maxWait(value: Duration): Builder =
            apply {
                maxWait = value
            }

        /**
         * Sets an optional flat delay replacing exponential backoff (default `null`). Server pacing
         * hints and [delayStrategy] still take precedence over [fixedDelay]. Passing `Duration.ZERO`
         * re-sends immediately; negative durations are rejected by [build].
         */
        public fun fixedDelay(value: Duration?): Builder =
            apply {
                fixedDelay = value
            }

        /**
         * Sets the ordered list of response headers consulted for server pacing hints (default
         * `[Retry-After, retry-after-ms, x-ms-retry-after-ms]`). Defensively copied so subsequent
         * caller mutations do not affect this builder or the built plugin.
         */
        public fun retryAfterHeaders(value: List<HttpHeaderName>): Builder =
            apply {
                retryAfterHeaders = ArrayList(value)
            }

        /**
         * Sets the [RetryPredicate] deciding whether a response or `IOException` is retryable
         * (default [defaultPredicate]).
         *
         * Cancellation, call-deadline expiry, and thread interruption always prevent retries even
         * when a custom predicate returns `true`. See [Retry] class KDoc and #566 regarding RFC
         * 9110 §9.2.2 idempotency and multi-retry defaults when customizing retry policy.
         */
        public fun retryPredicate(value: RetryPredicate): Builder =
            apply {
                retryPredicate = value
            }

        /**
         * Sets a custom [RetryDelayStrategy] function consulted before server pacing hints, [fixedDelay],
         * and exponential backoff. Returning `null` falls through to the next delay source;
         * passing `null` clears any custom delay override (restoring the built-in delay
         * precedence). A negative result counts as zero, and one above 365 days as 365 days
         * (RETRY-13).
         */
        public fun delayStrategy(value: RetryDelayStrategy?): Builder =
            apply {
                delayStrategy = value
            }

        /**
         * Sets the request header whose presence makes a body-less non-idempotent request
         * re-sendable (default [HttpHeaderName.IDEMPOTENCY_KEY]).
         */
        public fun idempotencyHeader(value: HttpHeaderName): Builder =
            apply {
                idempotencyHeader = value
            }

        /**
         * Sets an optional request header stamped on each attempt with the 1-based attempt number
         * (`"1"`, `"2"`, ...) on a fresh copy of the request (default `null`, disabled).
         */
        public fun attemptHeader(value: HttpHeaderName?): Builder =
            apply {
                attemptHeader = value
            }

        /**
         * Validates all configured options and builds the immutable [Retry] plugin.
         *
         * @throws IllegalArgumentException if [maxRetries] or any configured duration is negative.
         */
        override fun build(): Retry {
            require(maxRetries >= 0) { "maxRetries must be non-negative, was $maxRetries" }
            require(!baseDelay.isNegative) { "baseDelay must be non-negative, was $baseDelay" }
            require(!maxDelay.isNegative) { "maxDelay must be non-negative, was $maxDelay" }
            require(!maxWait.isNegative) { "maxWait must be non-negative, was $maxWait" }
            val fixed = fixedDelay
            require(fixed == null || !fixed.isNegative) { "fixedDelay must be non-negative, was $fixed" }
            return Retry(
                maxRetries = maxRetries,
                baseDelay = baseDelay,
                maxDelay = maxDelay,
                maxWait = maxWait,
                fixedDelay = fixed,
                retryAfterHeaders = retryAfterHeaders,
                retryPredicate = retryPredicate,
                delayStrategy = delayStrategy,
                idempotencyHeader = idempotencyHeader,
                attemptHeader = attemptHeader,
            )
        }

        override fun toString(): String =
            "Retry.Builder(maxRetries=$maxRetries, baseDelay=$baseDelay, maxDelay=$maxDelay, " +
                "maxWait=$maxWait, fixedDelay=$fixedDelay, retryAfterHeaders=$retryAfterHeaders, " +
                "idempotencyHeader=$idempotencyHeader, attemptHeader=$attemptHeader)"

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: Retry): Builder = Builder(source)
        }
    }

    public companion object {
        /** Built-in plugin identifier for [Retry] (`"dexpace.retry"`). */
        public const val ID: String = "dexpace.retry"

        private const val DEFAULT_MAX_RETRIES: Int = 2
        private val defaultBaseDelay: Duration = Duration.ofMillis(200)
        private val defaultMaxDelay: Duration = Duration.ofSeconds(8)
        private val defaultMaxWait: Duration = Duration.ofSeconds(60)

        @get:JvmSynthetic
        internal val defaultRetryAfterHeaders: List<HttpHeaderName> =
            Collections.unmodifiableList(
                listOf(
                    HttpHeaderName.RETRY_AFTER,
                    HttpHeaderName.RETRY_AFTER_MS,
                    HttpHeaderName.X_MS_RETRY_AFTER_MS,
                ),
            )

        /** Creates a new [Builder] seeded with the SDK's default retry policy (SD-54). */
        @JvmStatic
        public fun builder(): Builder = Builder.create()

        /**
         * Returns the SDK's default [RetryPredicate] (RETRY-47):
         * 1. Call cancelled or call deadline passed → `false`.
         * 2. Current thread interrupted (blocking calls only) → `false` (regardless of error type).
         * 3. Response present → `408`, `429`, or `500..599` excluding `501` and `505`.
         * 4. Error present → first [RetryClassifiable] on the error or its cause chain, else `IOException`
         *    or `TimeoutException` anywhere in the cause chain.
         */
        @JvmStatic
        public fun defaultPredicate(): RetryPredicate = DefaultRetryPredicate
    }
}

/**
 * Immutable context passed to [RetryPredicate] and [RetryDelayStrategy] for a single attempt outcome
 * (SD-55, §6.8).
 *
 * Exactly one of [response] or [error] is non-null. The current 1-based attempt number is read
 * from `call.attempt` (and redirect hop from `call.hop`).
 *
 * [toString] never prints request/response headers, query values, URLs, or exception messages
 * (SD-75).
 */
public class RetryContext private constructor(
    /** The request for the attempt being judged. */
    public val request: Request,
    /** The active [Call] (exposes `call.attempt`, `call.hop`, `call.options`, `call.remainingTime()`). */
    public val call: Call,
    /** The received HTTP response, or `null` when the attempt failed with [error]. */
    public val response: Response?,
    /** The [IOException] thrown by the attempt, or `null` when a [response] arrived. */
    public val error: IOException?,
    /** The parsed server pacing hint from response headers, or `null` when absent or on errors. */
    public val retryAfter: Duration?,
) {
    override fun toString(): String =
        "RetryContext(callId=${call.id}, attempt=${call.attempt}, hop=${call.hop}, " +
            "status=${response?.status?.code}, errorType=${error?.javaClass?.name}, retryAfter=$retryAfter)"

    internal companion object {
        @JvmSynthetic
        internal fun create(
            request: Request,
            call: Call,
            response: Response?,
            error: IOException?,
            retryAfter: Duration?,
        ): RetryContext = RetryContext(request, call, response, error, retryAfter)

        @JvmSynthetic
        internal operator fun invoke(
            request: Request,
            call: Call,
            response: Response?,
            error: IOException?,
            retryAfter: Duration?,
        ): RetryContext = RetryContext(request, call, response, error, retryAfter)
    }
}

/**
 * Functional predicate deciding whether an attempt outcome represented by [RetryContext] warrants
 * another retry attempt (SD-54, SD-55, §6.8).
 */
public fun interface RetryPredicate {
    /** Returns `true` if the attempt described by [context] should be retried. */
    public fun shouldRetry(context: RetryContext): Boolean
}

/**
 * Functional delay calculator overriding the delay before the next retry attempt (SD-54, SD-55, §6.8).
 */
public fun interface RetryDelayStrategy {
    /**
     * Returns the desired delay before the next attempt, or `null` to fall through to server
     * pacing headers, fixed delay, or exponential backoff.
     */
    public fun delay(context: RetryContext): Duration?
}

internal object DefaultRetryPredicate : RetryPredicate {
    override fun shouldRetry(context: RetryContext): Boolean {
        if (isTerminalForRetry(context.call)) {
            return false
        }
        val response = context.response
        if (response != null) {
            return RetryClassifier.isRetryable(response.status.code)
        }
        val error = context.error ?: return false
        return classifyRetryableError(error)
    }

    @JvmSynthetic
    internal fun isTerminalForRetry(call: Call): Boolean =
        TransportFailures.isCancelledOrInterrupted(call) || call.isCallDeadlineExceededNow()

    @JvmSynthetic
    internal fun classifyRetryableError(error: Throwable): Boolean =
        findRetryableCapability(error) ?: RetryClassifier.isRetryable(error)

    private fun findRetryableCapability(error: Throwable): Boolean? {
        if (error is RetryClassifiable) {
            return error.isRetryable
        }
        val firstCause = error.cause
        return when {
            firstCause == null || firstCause === error -> null
            firstCause is RetryClassifiable -> firstCause.isRetryable
            else -> walkDeepCauseChain(error, firstCause)
        }
    }

    private fun walkDeepCauseChain(
        root: Throwable,
        firstCause: Throwable,
    ): Boolean? {
        var cur: Throwable? = firstCause.cause ?: return null
        val seen = IdentityHashMap<Throwable, Boolean>()
        seen[root] = java.lang.Boolean.TRUE
        seen[firstCause] = java.lang.Boolean.TRUE
        while (cur != null && seen.put(cur, java.lang.Boolean.TRUE) == null) {
            if (cur is RetryClassifiable) {
                return cur.isRetryable
            }
            cur = cur.cause
        }
        return null
    }
}
