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
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.Suspensions
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.RetryScheduled
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.IDEMPOTENT_METHODS
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.RetryUtils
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
    private val isDefaultPredicate: Boolean = config.retryIf === Retry.defaultRetryIf()
    private val hasCustomDelay: Boolean = config.delay != null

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
        var attempt = 1
        var suppressed: ArrayList<Throwable>? = null

        while (true) {
            call.attempt = attempt
            if (attempt > 1) {
                call.resetAttemptAbortHooks()
            }
            var response: Response? = null
            var failure: IOException? = null
            call.startAttemptDeadline()
            try {
                response = call.descend(nextStage, stampAttemptHeader(request, attempt), chainAttributes)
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
                    prepareResponseWait(call, request, response, attempt, maxRetries, suppressed) ?: return response
                } else {
                    // descend returns a response or throws; the engine fails a null from user code at its
                    // boundary, so an attempt with neither outcome is a runtime defect, never a re-send.
                    val io = checkNotNull(failure) { "Attempt ended with neither a response nor a failure" }
                    val wait = decideErrorWait(call, request, io, attempt, maxRetries, suppressed)
                    if (wait == null) {
                        attachSuppressed(io, suppressed)
                        throw io
                    }
                    val trail = suppressed ?: ArrayList()
                    suppressed = trail
                    trail.add(io)
                    emitRetryScheduled(call, io.javaClass.name, wait, attempt + 1)
                    wait.delay
                }

            try {
                Suspensions.delay(call, waitDelay)
            } catch (e: Error) {
                throw e
            } catch (t: Throwable) {
                attachSuppressed(t, suppressed)
                throw t
            }
            attempt += 1
        }
    }

    @Suppress("LongParameterList")
    private fun prepareResponseWait(
        call: Call,
        request: Request,
        response: Response,
        attempt: Int,
        maxRetries: Int,
        suppressed: List<Throwable>?,
    ): Duration? {
        val wait =
            try {
                decideResponseWait(call, request, response, attempt, maxRetries, suppressed)
            } catch (t: Throwable) {
                // One guard for the region: a throwing predicate, delay or clock abandons the response
                // this attempt holds, closed here once (SEAM-30).
                closeDiscardedResponse(response)
                throw t
            } ?: return null
        val statusCode = response.status.code
        closeDiscardedResponse(response)
        emitRetryScheduled(call, "status:$statusCode", wait, attempt + 1)
        return wait.delay
    }

    private class ScheduledWait(
        val delay: Duration,
        val isRetryAfterUsed: Boolean,
    )

    @Suppress("LongParameterList", "ReturnCount")
    private fun decideResponseWait(
        call: Call,
        request: Request,
        response: Response,
        attempt: Int,
        maxRetries: Int,
        suppressed: List<Throwable>?,
    ): ScheduledWait? {
        if (attempt > maxRetries) {
            return null
        }
        if (isDefaultPredicate) {
            if (!RetryUtils.isRetryable(response.status.code)) {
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
        val context = RetryContext(request, call, response, null, parsedHint)
        val shouldRetry =
            try {
                config.retryIf.shouldRetry(context)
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

    @Suppress("LongParameterList", "ReturnCount")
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
                val ctx = existingContext ?: RetryContext(request, call, response, null, parsedHint)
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

    @Suppress("LongParameterList", "ReturnCount")
    private fun decideErrorWait(
        call: Call,
        request: Request,
        error: IOException,
        attempt: Int,
        maxRetries: Int,
        suppressed: List<Throwable>?,
    ): ScheduledWait? {
        if (attempt > maxRetries || DefaultRetryPredicate.isTerminalForRetry(call) || !isRetrySafe(request)) {
            return null
        }
        val context: RetryContext?
        if (isDefaultPredicate) {
            if (!DefaultRetryPredicate.classifyRetryableError(error)) {
                return null
            }
            context = null
        } else {
            val ctx = RetryContext(request, call, null, error, null)
            val shouldRetry =
                try {
                    config.retryIf.shouldRetry(ctx)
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
                val ctx = context ?: RetryContext(request, call, null, error, null)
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
            config.delay?.delay(context)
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
            config.delay?.delay(context)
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
        if (customDelay != null) {
            return ScheduledWait(RetryAfter.clampPacingDelay(customDelay), isRetryAfterUsed = false)
        }
        if (parsedHint != null) {
            return ScheduledWait(RetryAfter.clampPacingDelay(parsedHint), isRetryAfterUsed = true)
        }
        val fixed = config.fixedDelay
        if (fixed != null) {
            return ScheduledWait(RetryAfter.clampPacingDelay(fixed), isRetryAfterUsed = false)
        }
        val backoff = RetryBackoff.computeDelay(attempt, config.baseDelay, config.maxDelay)
        return ScheduledWait(RetryAfter.clampPacingDelay(backoff), isRetryAfterUsed = false)
    }

    private fun shouldGiveUpBeforeWait(
        call: Call,
        delay: Duration,
    ): Boolean =
        DefaultRetryPredicate.isTerminalForRetry(call) ||
            delay > config.maxWait ||
            hasWaitDeadlineExceeded(call, delay)

    private fun hasWaitDeadlineExceeded(
        call: Call,
        delay: Duration,
    ): Boolean {
        if (!hasWaitDeadline(call)) {
            return false
        }
        val remNanos = remainingWaitDeadlineNanos(call)
        if (remNanos <= 0L) {
            return true
        }
        val delayNanos = Call.toNanosOrMinValue(delay)
        return delayNanos == Long.MIN_VALUE || delayNanos >= remNanos
    }

    private fun hasWaitDeadline(call: Call): Boolean {
        if (call.hasCallDeadline) {
            return true
        }
        var cur = call.parent
        while (cur != null) {
            if (cur.hasCallDeadline || cur.hasAttemptDeadline) {
                return true
            }
            cur = cur.parent
        }
        return false
    }

    private fun remainingWaitDeadlineNanos(call: Call): Long {
        val now = call.clock.monotonic()
        var minDeadline = Long.MAX_VALUE
        if (call.hasCallDeadline) {
            minDeadline = call.callDeadlineNanos
        }
        var cur = call.parent
        while (cur != null) {
            if (cur.hasCallDeadline && cur.callDeadlineNanos < minDeadline) {
                minDeadline = cur.callDeadlineNanos
            }
            if (cur.hasAttemptDeadline && cur.attemptDeadlineNanos < minDeadline) {
                minDeadline = cur.attemptDeadlineNanos
            }
            cur = cur.parent
        }
        return minDeadline - now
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
                isRetryAfterUsed = wait.isRetryAfterUsed,
                nextAttempt = nextAttempt,
            )
        }
    }

    private fun closeDiscardedResponse(response: Response) {
        try {
            response.close()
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
