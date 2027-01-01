/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.SlotKind
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.Stage
import org.dexpace.sdk.core.http.pipeline.Suspensions
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.RetryScheduled
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.IDEMPOTENT_METHODS
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.RetryClassifier
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.time.Duration

/**
 * Runtime [SlotStage] backing the [Retry] plugin (SD-54, SD-55, RETRY-1..50).
 *
 * Drives an iterative retry loop over `call.descend(...)` for both blocking and asynchronous
 * callers. With the default predicate and no custom delay, final responses and failures allocate
 * zero per-call retry state (RETRY-50).
 */
internal class RetryStage(
    private val config: Retry,
) : SlotStage {
    private val isDefaultPredicate: Boolean = config.retryPredicate === Retry.defaultPredicate()
    private val hasCustomDelay: Boolean = config.delayStrategy != null

    override val description: String =
        buildString {
            append("Retry(maxRetries=").append(config.maxRetries)
            append(", baseDelay=").append(config.baseDelay)
            append(", maxDelay=").append(config.maxDelay)
            append(", maxWait=").append(config.maxWait)
            append(", idempotencyHeader=").append(config.idempotencyHeader)
            if (config.attemptHeader != null) {
                append(", attemptHeader=").append(config.attemptHeader)
            }
            append(')')
        }

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        val maxRetries = call.options.maxRetries ?: config.maxRetries
        var retriesUsed = 0
        var lastDiscardedStatus = -1
        var suppressed: ArrayList<Throwable>? = null

        try {
            while (true) {
                val attemptNumber = attemptNumberFor(retriesUsed)
                call.attempt = attemptNumber
                if (retriesUsed > 0) {
                    call.resetAttemptAbortHooks()
                }
                var response: Response? = null
                var failure: IOException? = null
                call.startAttemptDeadline()
                try {
                    response = call.descend(nextStage, stampAttemptHeader(request, attemptNumber), chainAttributes)
                } catch (io: IOException) {
                    failure = io
                } catch (e: Error) {
                    throw e
                } catch (t: Throwable) {
                    attachSuppressed(t, suppressed)
                    throw t
                } finally {
                    call.stopAttemptDeadline()
                }

                val waitDelay =
                    if (response != null) {
                        val statusCode = response.status.code
                        prepareResponseWait(call, request, response, retriesUsed, maxRetries, suppressed)
                            ?.also { lastDiscardedStatus = statusCode }
                            ?: return response
                    } else {
                        val io = checkNotNull(failure) { "Attempt ended with neither a response nor a failure" }
                        val delay =
                            try {
                                prepareErrorWait(call, request, io, retriesUsed, maxRetries, suppressed)
                            } catch (refused: RateLimitedException) {
                                if (lastDiscardedStatus > 0) {
                                    refused.addSuppressed(
                                        IOException(
                                            "Retry discarded HTTP $lastDiscardedStatus response " +
                                                "before rate-limit refusal",
                                        ),
                                    )
                                }
                                throw refused
                            }
                        suppressed = appendSuppressed(suppressed, io)
                        delay
                    }

                try {
                    Suspensions.delay(call, waitDelay)
                } catch (e: Error) {
                    throw e
                } catch (t: Throwable) {
                    attachSuppressed(t, suppressed)
                    throw t
                }
                retriesUsed += 1
            }
        } finally {
            call.clearExpiredAttemptAbortMarker()
        }
    }

    private fun appendSuppressed(
        existing: ArrayList<Throwable>?,
        io: IOException,
    ): ArrayList<Throwable> = (existing ?: ArrayList()).apply { add(io) }

    @JvmSynthetic
    internal fun attemptNumberFor(retriesUsed: Int): Int =
        if (retriesUsed == Int.MAX_VALUE) Int.MAX_VALUE else retriesUsed + 1

    private fun nextAttemptNumber(retriesUsed: Int): Int =
        if (retriesUsed >= Int.MAX_VALUE - 1) Int.MAX_VALUE else retriesUsed + 2

    private fun prepareResponseWait(
        call: Call,
        request: Request,
        response: Response,
        retriesUsed: Int,
        maxRetries: Int,
        suppressed: List<Throwable>?,
    ): Duration? {
        val wait =
            try {
                decideResponseWait(call, request, response, retriesUsed, maxRetries, suppressed)
            } catch (t: Throwable) {
                // One guard for the region: a throwing predicate, delay or clock abandons the response
                // this attempt holds, closed here once (SEAM-30).
                throw closeSuppressing(response, t)
            } ?: return null
        val statusCode = response.status.code
        closeDiscardedResponse(response)
        emitRetryScheduled(call, "status:$statusCode", wait, nextAttemptNumber(retriesUsed))
        return wait.delay
    }

    @Throws(IOException::class)
    private fun prepareErrorWait(
        call: Call,
        request: Request,
        io: IOException,
        retriesUsed: Int,
        maxRetries: Int,
        suppressed: List<Throwable>?,
    ): Duration {
        val wait = decideErrorWait(call, request, io, retriesUsed, maxRetries, suppressed)
        if (wait == null) {
            attachSuppressed(io, suppressed)
            throw io
        }
        emitRetryScheduled(call, io.javaClass.name, wait, nextAttemptNumber(retriesUsed))
        return wait.delay
    }

    private class ScheduledWait(
        val delay: Duration,
        val isServerDirected: Boolean,
    )

    @Suppress("ReturnCount")
    private fun decideResponseWait(
        call: Call,
        request: Request,
        response: Response,
        retriesUsed: Int,
        maxRetries: Int,
        suppressed: List<Throwable>?,
    ): ScheduledWait? {
        if (retriesUsed >= maxRetries) {
            return null
        }
        val attempt = attemptNumberFor(retriesUsed)
        if (isDefaultPredicate) {
            if (!RetryClassifier.isRetryable(response.status.code)) {
                return null
            }
            if (DefaultRetryPredicate.isTerminalForRetry(call) || !isRetrySafe(request)) {
                return null
            }
            return resolveResponseDelay(call, request, response, attempt, null, suppressed)
        }
        if (DefaultRetryPredicate.isTerminalForRetry(call) || !isRetrySafe(request)) {
            return null
        }
        val parsedHint = RetryAfter.parse(response.headers, config.retryAfterHeaders, call.clock)
        val context = RetryContext.create(request, call, response, null, parsedHint)
        val shouldRetry =
            try {
                config.retryPredicate.shouldRetry(context)
            } catch (e: Error) {
                throw e
            } catch (t: Throwable) {
                attachSuppressed(t, suppressed)
                throw t
            }
        if (!shouldRetry) {
            return null
        }
        return resolveResponseDelay(call, request, response, attempt, context, suppressed)
    }

    private fun resolveResponseDelay(
        call: Call,
        request: Request,
        response: Response,
        attempt: Int,
        existingContext: RetryContext?,
        suppressed: List<Throwable>?,
    ): ScheduledWait? {
        val parsedHint =
            if (existingContext != null) {
                existingContext.retryAfter
            } else {
                RetryAfter.parse(response.headers, config.retryAfterHeaders, call.clock)
            }
        val customDelay =
            if (hasCustomDelay) {
                val ctx = existingContext ?: RetryContext.create(request, call, response, null, parsedHint)
                invokeCustomDelayForResponse(ctx, suppressed)
            } else {
                null
            }
        val wait = selectDelay(attempt, customDelay, parsedHint)
        if (shouldGiveUpBeforeWait(call, wait.delay)) {
            return null
        }
        return wait
    }

    @Suppress("ReturnCount")
    private fun decideErrorWait(
        call: Call,
        request: Request,
        error: IOException,
        retriesUsed: Int,
        maxRetries: Int,
        suppressed: List<Throwable>?,
    ): ScheduledWait? {
        if (retriesUsed >= maxRetries || DefaultRetryPredicate.isTerminalForRetry(call) || !isRetrySafe(request)) {
            return null
        }
        val attempt = attemptNumberFor(retriesUsed)
        val context: RetryContext?
        if (isDefaultPredicate) {
            if (!DefaultRetryPredicate.classifyRetryableError(error)) {
                return null
            }
            context = null
        } else {
            val ctx = RetryContext.create(request, call, null, error, null)
            val shouldRetry =
                try {
                    config.retryPredicate.shouldRetry(ctx)
                } catch (e: Error) {
                    throw e
                } catch (t: Throwable) {
                    attachSuppressedWithCurrent(t, suppressed, error)
                    throw t
                }
            if (!shouldRetry) {
                return null
            }
            context = ctx
        }
        val customDelay =
            if (hasCustomDelay) {
                val ctx = context ?: RetryContext.create(request, call, null, error, null)
                invokeCustomDelayForError(ctx, error, suppressed)
            } else {
                null
            }
        val wait = selectDelay(attempt, customDelay, parsedHint = null)
        if (shouldGiveUpBeforeWait(call, wait.delay)) {
            return null
        }
        return wait
    }

    private fun invokeCustomDelayForResponse(
        context: RetryContext,
        suppressed: List<Throwable>?,
    ): Duration? =
        try {
            config.delayStrategy?.delay(context)
        } catch (e: Error) {
            throw e
        } catch (t: Throwable) {
            attachSuppressed(t, suppressed)
            throw t
        }

    private fun invokeCustomDelayForError(
        context: RetryContext,
        error: IOException,
        suppressed: List<Throwable>?,
    ): Duration? =
        try {
            config.delayStrategy?.delay(context)
        } catch (e: Error) {
            throw e
        } catch (t: Throwable) {
            attachSuppressedWithCurrent(t, suppressed, error)
            throw t
        }

    private fun selectDelay(
        attempt: Int,
        customDelay: Duration?,
        parsedHint: Duration?,
    ): ScheduledWait {
        val delay =
            customDelay
                ?: parsedHint
                ?: config.fixedDelay
                ?: RetryBackoff.computeDelay(attempt, config.baseDelay, config.maxDelay)
        return ScheduledWait(
            RetryAfter.clampPacingDelay(delay),
            isServerDirected = customDelay == null && parsedHint != null,
        )
    }

    private fun shouldGiveUpBeforeWait(
        call: Call,
        delay: Duration,
    ): Boolean =
        DefaultRetryPredicate.isTerminalForRetry(call) ||
            delay > config.maxWait ||
            exceedsRemainingDeadline(call, delay) ||
            findRateLimitStage(call)?.wouldRefuse(call, delay) == true

    private fun findRateLimitStage(call: Call): RateLimitStage? {
        val stages = call.plan?.stages ?: return null
        for (i in stages.indices) {
            val stage = stages[i]
            if (stage is Stage.SlotDescriptor && stage.kind == SlotKind.RATE_LIMIT) {
                return stage.stage as? RateLimitStage
            }
        }
        return null
    }

    private fun exceedsRemainingDeadline(
        call: Call,
        delay: Duration,
    ): Boolean {
        // A backoff is outside the attempt, so the call's own attempt deadline does not bound it,
        // while a bound parent's still does (CALL-4, RETRY-46).
        if (!call.hasActiveDeadline(includeOwnAttempt = false)) {
            return false
        }
        val remNanos = call.remainingNanos(includeOwnAttempt = false)
        if (remNanos <= 0L) {
            return true
        }
        val delayNanos = Call.toNanosOrMinValue(delay)
        return delayNanos == Long.MIN_VALUE || delayNanos >= remNanos
    }

    private fun isRetrySafe(request: Request): Boolean {
        if (!TransportFailures.isBodyResendable(request)) {
            return false
        }
        if (request.body != null) {
            return true
        }
        return request.method in IDEMPOTENT_METHODS || request.headers.get(config.idempotencyHeader) != null
    }

    private fun stampAttemptHeader(
        request: Request,
        attempt: Int,
    ): Request {
        val header = config.attemptHeader ?: return request
        return request.newBuilder().setHeader(header, attempt.toString()).build()
    }

    private fun emitRetryScheduled(
        call: Call,
        reason: String,
        wait: ScheduledWait,
        nextAttempt: Int,
    ) {
        call.emitIfObserved(CoreEvents.RETRY_SCHEDULED) {
            RetryScheduled(
                callId = call.id,
                reason = reason,
                delay = wait.delay,
                isServerDirected = wait.isServerDirected,
                nextAttempt = nextAttempt,
            )
        }
    }

    private fun closeDiscardedResponse(response: Response) {
        try {
            response.closeBody()
        } catch (e: Error) {
            throw e
        } catch (_: Throwable) {
            // Closing a retryable response before retry; non-fatal close failures must not strand the retry.
        }
    }

    private fun attachSuppressed(
        target: Throwable,
        prior: List<Throwable>?,
    ) {
        if (prior == null) {
            return
        }
        for (i in prior.indices) {
            val prev = prior[i]
            if (prev !== target) {
                target.addSuppressed(prev)
            }
        }
    }

    private fun attachSuppressedWithCurrent(
        target: Throwable,
        prior: List<Throwable>?,
        current: IOException,
    ) {
        attachSuppressed(target, prior)
        if (current !== target) {
            target.addSuppressed(current)
        }
    }
}
