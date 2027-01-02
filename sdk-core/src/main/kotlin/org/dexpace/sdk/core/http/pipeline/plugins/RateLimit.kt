/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.remainingOnClock
import org.dexpace.sdk.core.client.withEarliestDeadline
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.SlotKind
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.Suspensions
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.RateLimitWait
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException
import java.time.Duration

/**
 * Built-in client-side rate-limiting plugin occupying the pipeline's `RateLimit` slot between
 * [Retry] and `ATTEMPT` handlers (`PIPE-46`, `PLUG-18`).
 *
 * Every initial attempt, retry attempt, and redirect hop draws one permit; authentication replays
 * run below this slot and do not draw an additional permit. Side requests run on the side pipeline,
 * which omits this slot.
 *
 * Waits use [Suspensions.delay], so asynchronous pipelines configured with a scheduler release
 * their executor thread while waiting. Waiting for a permit pauses the current attempt's deadline
 * (`attemptTimeout`) and starts a fresh attempt deadline once the permit is acquired so client-side
 * pacing is not counted against server latency. A cancelled wait returns its unused permit so
 * waiting callers are not stalled by abandoned reservations.
 *
 * If the wait for the next permit would exceed [Builder.maxWait] or an active call/parent deadline,
 * the attempt fails immediately with [RateLimitedException] (surfaced to callers as the cause of
 * [org.dexpace.sdk.core.errors.TransportException]). Every wait above zero and every refusal raises
 * [CoreEvents.RATE_LIMIT_WAIT].
 *
 * ## Throughput and burst
 * Permits fall due at a steady interval of `per / count`. An unused permit whose due moment passes
 * without a caller is not accumulated beyond [Builder.burst]; at rates above a few hundred permits
 * per second, scheduler wake-up jitter can reduce effective throughput unless [Builder.burst] is
 * raised above `1`.
 *
 * ## Shared quota and clock
 * Quota state lives on the `RateLimit` instance, so derived pipelines created via
 * [HttpPipeline.newBuilder] share one quota and MUST share the same pipeline
 * [org.dexpace.sdk.core.config.Clock]. Safe to share concurrently across threads (XCUT-11).
 */
public class RateLimit private constructor(
    @get:JvmSynthetic
    internal val permitsPerWindow: Int,
    @get:JvmSynthetic
    internal val window: Duration,
    @get:JvmSynthetic
    internal val burst: Int,
    @get:JvmSynthetic
    internal val maxWait: Duration,
    intervalNanos: Long,
) : HttpPlugin {
    private val permitClock: PermitClock = PermitClock(intervalNanos, burst)
    private val stage: RateLimitStage = RateLimitStage(this, permitClock)

    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.configureSlot(SlotKind.RATE_LIMIT, stage)
    }

    /** Returns a new [Builder] seeded with this plugin's configuration (creating a fresh quota on [Builder.build]). */
    public fun newBuilder(): Builder = Builder.from(this)

    override fun toString(): String = "RateLimit(permits=$permitsPerWindow/$window, burst=$burst, maxWait=$maxWait)"

    /**
     * Mutable builder for [RateLimit]. Obtain via [RateLimit.builder] or [RateLimit.newBuilder].
     *
     * Not thread-safe; confine to a single thread until [build] returns.
     */
    public class Builder private constructor() : SdkBuilder<RateLimit> {
        private var permitCount: Int? = null
        private var permitWindow: Duration? = null
        private var burst: Int = DEFAULT_BURST
        private var maxWait: Duration = DEFAULT_MAX_WAIT

        /**
         * Sets the steady-state rate to [count] permits per [per] window (required).
         *
         * @param count number of permits per window; must be `>= 1`.
         * @param per positive window duration; `per / count` must be at least 1 nanosecond.
         * @throws IllegalArgumentException if [count] `< 1`, [per] is zero/negative, or the
         *   computed interval is invalid or overflows nanoseconds.
         */
        public fun permits(
            count: Int,
            per: Duration,
        ): Builder =
            apply {
                require(count >= 1) { "permits count must be >= 1, was $count" }
                require(!per.isZero && !per.isNegative) { "permits period must be positive, was $per" }
                val intervalNanos = computeIntervalNanos(count, per)
                require(intervalNanos >= 1L) {
                    "permits rate exceeds 1 permit per nanosecond ($count per $per)"
                }
                permitCount = count
                permitWindow = per
            }

        /**
         * Sets the burst allowance — how many permits may fire back-to-back without waiting after
         * an idle period (default `1`).
         *
         * @throws IllegalArgumentException if [count] `< 1`.
         */
        public fun burst(count: Int): Builder =
            apply {
                require(count >= 1) { "burst must be >= 1, was $count" }
                burst = count
            }

        /**
         * Sets the maximum time a call may wait for a permit before failing fast with
         * [RateLimitedException] (default `60s`). Pass [Duration.ZERO] to reject immediately
         * whenever no permit is available without waiting.
         *
         * @throws IllegalArgumentException if [duration] is negative.
         */
        public fun maxWait(duration: Duration): Builder =
            apply {
                require(!duration.isNegative) { "maxWait must not be negative, was $duration" }
                maxWait = duration
            }

        private fun copyFrom(source: RateLimit): Builder =
            apply {
                permitCount = source.permitsPerWindow
                permitWindow = source.window
                burst = source.burst
                maxWait = source.maxWait
            }

        /**
         * Validates configuration and constructs an immutable [RateLimit] plugin with a fresh quota.
         *
         * @throws IllegalStateException if [permits] was not configured.
         * @throws IllegalArgumentException if `burst` times the permit interval overflows nanoseconds.
         */
        override fun build(): RateLimit {
            val count = checkNotNull(permitCount) { "RateLimit requires permits(count, per)" }
            val window = checkNotNull(permitWindow) { "RateLimit requires permits(count, per)" }
            val intervalNanos = computeIntervalNanos(count, window)
            try {
                Math.multiplyExact((burst - 1).toLong(), intervalNanos)
            } catch (e: ArithmeticException) {
                throw IllegalArgumentException(
                    "RateLimit burst=$burst with interval=${intervalNanos}ns overflows nanoseconds",
                    e,
                )
            }
            return RateLimit(
                permitsPerWindow = count,
                window = window,
                burst = burst,
                maxWait = maxWait,
                intervalNanos = intervalNanos,
            )
        }

        override fun toString(): String =
            "RateLimit.Builder(permits=$permitCount/$permitWindow, burst=$burst, maxWait=$maxWait)"

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: RateLimit): Builder = Builder().copyFrom(source)
        }
    }

    public companion object {
        /** Reserved built-in plugin id (`"dexpace.rate-limit"`) for installation and replacement. */
        public const val ID: String = "dexpace.rate-limit"

        /** Default burst allowance (`1`). */
        public const val DEFAULT_BURST: Int = 1

        /** Default maximum wait for a permit (`60s`), matching [Retry.DEFAULT_MAX_WAIT]. */
        @JvmField
        public val DEFAULT_MAX_WAIT: Duration = Duration.ofSeconds(60)

        /** Returns a fresh [Builder]. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()
    }
}

private fun computeIntervalNanos(
    count: Int,
    per: Duration,
): Long {
    val perNanos =
        try {
            per.toNanos()
        } catch (e: ArithmeticException) {
            throw IllegalArgumentException("permits period overflows nanoseconds: $per", e)
        }
    return perNanos / count.toLong()
}

internal class RateLimitStage(
    private val config: RateLimit,
    private val permits: PermitClock,
) : SlotStage {
    private val maxWaitNanos: Long =
        Call.toNanosOrMinValue(config.maxWait).let { if (it == Long.MIN_VALUE) Long.MAX_VALUE else it }

    override val description: String =
        "RateLimit(permits=${config.permitsPerWindow}/${config.window}, " +
            "burst=${config.burst}, maxWait=${config.maxWait})"

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        checkBeforeReserve(call)
        val remaining = call.remainingNanos(includeOwnAttempt = false)
        val deadlineCap =
            when {
                remaining == Call.NO_DEADLINE -> Call.NO_DEADLINE
                remaining <= 0L -> -1L
                else -> remaining - 1L
            }
        val permit = permits.reserve(call.clock.nanoTime(), minOf(maxWaitNanos, deadlineCap))
        if (!permit.isGranted) {
            checkBeforeReserve(call)
            val waitDuration = Duration.ofNanos(permit.wait)
            call.emitIfObserved(CoreEvents.RATE_LIMIT_WAIT) {
                RateLimitWait(callId = call.id, wait = waitDuration, isRefused = true)
            }
            throw refusal(call, permit.wait)
        }
        if (permit.wait > 0L) {
            val waitDuration = Duration.ofNanos(permit.wait)
            call.stopAttemptDeadline()
            try {
                call.emitIfObserved(CoreEvents.RATE_LIMIT_WAIT) {
                    RateLimitWait(callId = call.id, wait = waitDuration, isRefused = false)
                }
                Suspensions.delay(call, waitDuration)
            } catch (t: Throwable) {
                permits.giveBack(permit, call.clock.nanoTime())
                throw t
            }
            call.startAttemptDeadline()
        }
        return call.descend(nextStage, request, chainAttributes)
    }

    /**
     * Speculative check invoked by [RetryStage] before discarding a retryable response: returns
     * `true` if a permit requested [delay] from now would be refused by `maxWait` or by an active
     * deadline. Mutates no permit state.
     */
    @JvmSynthetic
    internal fun wouldRefuse(
        call: Call,
        delay: Duration,
    ): Boolean {
        val delayNanos = Call.toNanosOrMinValue(delay)
        if (delayNanos == Long.MIN_VALUE) {
            return true
        }
        val wait = permits.expectedWait(call.clock.nanoTime() + delayNanos)
        if (wait > maxWaitNanos) {
            return true
        }
        val remaining = call.remainingNanos(includeOwnAttempt = false)
        if (remaining == Call.NO_DEADLINE) {
            return false
        }
        return remaining <= 0L || delayNanos >= remaining || wait >= remaining - delayNanos
    }

    private fun checkBeforeReserve(call: Call) {
        if (call.isAsync) {
            call.checkFlagsAndDeadlinesAsync()
        } else {
            call.checkFlagsAndDeadlines()
        }
    }

    private fun refusal(
        call: Call,
        waitNanos: Long,
    ): RateLimitedException {
        val waitDuration = Duration.ofNanos(waitNanos)
        return call.withEarliestDeadline(includeOwnAttempt = false) { ownerClock, ownerDeadlineNanos, isCallDeadline ->
            val remNanos =
                if (ownerDeadlineNanos == Call.NO_DEADLINE) {
                    Call.NO_DEADLINE
                } else {
                    remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime())
                }
            val refusedByMaxWait =
                waitNanos > maxWaitNanos && (remNanos == Call.NO_DEADLINE || maxWaitNanos < remNanos)
            when {
                refusedByMaxWait ->
                    RateLimitedException(
                        "Rate limit wait $waitDuration exceeds maxWait ${config.maxWait}",
                        isRetryable = false,
                    )
                isCallDeadline ->
                    RateLimitedException(
                        "Rate limit wait $waitDuration exceeds remaining call deadline",
                        isRetryable = false,
                    )
                else ->
                    RateLimitedException(
                        "Rate limit wait $waitDuration exceeds remaining enclosing attempt deadline",
                        isRetryable = true,
                    )
            }
        }
    }
}
