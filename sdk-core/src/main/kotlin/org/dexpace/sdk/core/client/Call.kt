/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.config.maxSleepSlice
import org.dexpace.sdk.core.http.pipeline.CallPlan
import org.dexpace.sdk.core.http.pipeline.SidePipeline
import org.dexpace.sdk.core.http.pipeline.events.CallPhase
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.IdleAwareEventSink
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.Span
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.URL
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater

/**
 * Per-call state passed to transports, hooks, interceptors, and authenticators across every
 * hop, retry, and thread of a single pipeline call.
 *
 * Each live call carries a process-unique positive [id], its merged [options], current [hop] and
 * [attempt] counters, cancellation state ([isCancelled]), active deadlines ([remainingTime]),
 * deadline-aware blocking waits ([sleep], [await], [awaitCondition]), structured concurrent subtasks
 * ([fork]), bound and unbound side requests ([sendSubrequest], [detachedSideSender]), and per-attempt abort hooks
 * ([onAbort]).
 *
 * Use [NONE] when calling [HttpTransport.execute] directly outside a pipeline.
 *
 * ## Thread-safety
 * Safe to share across threads participating in the same call. Flags, blocking regions, and abort
 * hooks coordinate through atomic compare-and-set operations without monitors.
 */
public class Call private constructor(
    /** Process-unique call identifier (`0` for [NONE]). */
    public val id: Long,
    /** Effective merged [RequestOptions] for this call. */
    public val options: RequestOptions,
    clock: Clock,
    trustRoot: URL? = null,
    @get:JvmSynthetic
    internal val parent: Call? = null,
    isSideCall: Boolean = false,
    plan: CallPlan? = null,
    @get:JvmSynthetic
    internal val initialRequest: Request? = null,
    /**
     * Thread-bound context captured at `sendAsync` (and any active call span), restorable on any
     * thread via [CapturedContext.restore] (SD-47, CALL-11). Empty on blocking `send` and [NONE].
     */
    public val context: CapturedContext = CapturedContext.empty,
    @get:JvmSynthetic
    internal val callExecutor: Executor? = null,
    hasCapturedContext: Boolean = false,
) {
    // Holds `plan` directly on normal pipeline calls, `clock` on plan-less test calls, or a tiny
    // wrapper carrying an explicit trust root (only used by unbound `detachedSideSender` calls).
    private val clockOrPlan: Any

    @get:JvmSynthetic
    internal val plan: CallPlan? get() = resolvePlan(clockOrPlan)

    @get:JvmSynthetic
    internal val clock: Clock get() = resolveClock(clockOrPlan)

    @get:JvmSynthetic
    internal val trustRoot: URL? get() = resolveTrustRoot(clockOrPlan, parent, options, initialRequest)

    @get:JvmSynthetic
    internal val isSideCall: Boolean get() = (flags and FLAG_SIDE_CALL) != 0

    @get:JvmSynthetic
    internal val hasCapturedContext: Boolean get() = (flags and FLAG_CAPTURED_CONTEXT) != 0

    @get:JvmSynthetic
    internal val isAsync: Boolean get() = (flags and FLAG_ASYNC) != 0

    @get:JvmSynthetic
    internal val callSpan: Span? get() = context.callSpan

    /** Current redirect hop count (starts at `0` and increments on each followed redirect). */
    @Volatile
    public var hop: Int = 0
        @JvmSynthetic
        internal set

    /** Current transport attempt count within the active hop (starts at `1`, resets on each hop). */
    @Volatile
    public var attempt: Int = 1
        @JvmSynthetic
        internal set

    /** Total transport attempts dispatched across all hops of this call (for events). */
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var totalAttempts: Int = 0

    /** Innermost running interceptor invocation on the main path, or `null` when outside one. */
    @Volatile
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var currentForkOwner: Any? = null

    /** True when the current transport send is an auth challenge replay inside the active attempt. */
    @Volatile
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var isReplay: Boolean = false

    @Volatile
    private var phaseByte: Byte = PHASE_HANDLER.toByte()

    @Volatile
    private var abortPhaseByte: Byte = -1

    /** Current lifecycle phase encoded as one of `PHASE_*` for event reporting. */
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var phase: Int
        get() = phaseByte.toInt()
        set(value) {
            phaseByte = value.toByte()
        }

    // First lifecycle phase observed when aborting (cancel or call-deadline expiry), or -1 if unset.
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var abortPhase: Int
        get() = abortPhaseByte.toInt()
        set(value) {
            abortPhaseByte = value.toByte()
        }

    // The state fields below are JVM fields for their atomic updaters; @field:JvmSynthetic keeps
    // Java code, which a hook, transport or authenticator handed this Call could be, from naming them.
    // Flags word: FLAG_CANCELLED (1), FLAG_CALL_DEADLINE (2), FLAG_DONE (4), plus construction/driver
    // bits FLAG_HAS_CALL_DEADLINE (8), FLAG_SIDE_CALL (16), FLAG_CAPTURED_CONTEXT (32), FLAG_ASYNC (64),
    // and FLAG_SENT_ELSEWHERE (128).
    // Updated after construction exclusively via FLAGS_UPDATER compare-and-set loops (Lincheck-safe).
    @Volatile
    @field:JvmSynthetic
    @JvmField
    internal var flags: Int = 0

    // Number of transport attempts that have reached a transport on this call (or non-side descendants)
    // and have not been proven never to have reached a server.
    @Volatile
    @field:JvmSynthetic
    @JvmField
    internal var openAttempts: Int = 0

    /**
     * `true` if any attempt or interceptor path of this call (or a non-side descendant) may have
     * reached a server (`XCUT-4`).
     */
    @get:JvmSynthetic
    internal val mayHaveReachedServer: Boolean
        get() = (flags and FLAG_SENT_ELSEWHERE) != 0 || openAttempts > 0

    // Single-thread fast path (Thread) or escalated RegionTable.
    @Volatile
    @field:JvmSynthetic
    @JvmField
    internal var regionState: Any? = null

    // Per-attempt abort hooks: null, single Runnable, Array<Any>, ATTEMPT_ABORTED, or CALL_ABORTED.
    @Volatile
    @field:JvmSynthetic
    @JvmField
    internal var abortHooks: Any? = null

    // Currently suspended engine leaf (AbortableLeaf) when in async/sync suspension.
    @Volatile
    @field:JvmSynthetic
    @JvmField
    internal var activeLeaf: Any? = null

    // Call deadline computed once at construction, saturating (CALL-4): absent when bound, with no timeout,
    // or when it would end at or past NO_DEADLINE.
    @get:JvmSynthetic
    internal val hasCallDeadline: Boolean
        get() = (flags and FLAG_HAS_CALL_DEADLINE) != 0

    @get:JvmSynthetic
    internal val callDeadlineNanos: Long

    // Attempt deadline managed by Retry, AttemptDeadlineStage in its place, or the empty pipeline's fast path.
    @Volatile
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var hasAttemptDeadline: Boolean = false

    @Volatile
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var attemptDeadlineNanos: Long = 0L

    // Snapshot of the parent's active attempt deadline when this child call was created; ancestor
    // deadline walks read this copy rather than the parent's live attempt fields (CALL-5, CALL-8).
    @get:JvmSynthetic
    internal val parentAttemptDeadlineNanos: Long = parent?.activeAttemptDeadlineNanos() ?: NO_DEADLINE

    // Call start timestamp (monotonic nanos), recorded only when needed (deadline or observed event).
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var startNanos: Long = UNSET_START_NANOS

    @get:JvmSynthetic
    internal val hasStartNanos: Boolean
        get() = startNanos != UNSET_START_NANOS

    @JvmSynthetic
    internal fun recordStartNanos(now: Long) {
        startNanos = if (now == UNSET_START_NANOS) UNSET_START_NANOS + 1L else now
    }

    init {
        val defaultRoot = parent?.trustRoot ?: options.trustAnchor ?: initialRequest?.url
        val explicitRoot = if (trustRoot !== defaultRoot) trustRoot else null
        clockOrPlan =
            when {
                explicitRoot == null -> plan ?: clock
                plan != null -> PlanWithTrustRoot(plan, explicitRoot)
                else -> ClockWithTrustRoot(clock, explicitRoot)
            }
        var initFlags = 0
        if (isSideCall) {
            initFlags = initFlags or FLAG_SIDE_CALL
        }
        if (hasCapturedContext) {
            initFlags = initFlags or FLAG_CAPTURED_CONTEXT
        }
        val timeout = if (parent != null) null else options.timeout
        if (timeout == null) {
            callDeadlineNanos = 0L
        } else {
            val nanos = toNanosOrMinValue(timeout)
            if (nanos == Long.MIN_VALUE) {
                callDeadlineNanos = 0L
            } else {
                val now = clock.nanoTime()
                recordStartNanos(now)
                if (now >= NO_DEADLINE - nanos) {
                    callDeadlineNanos = 0L
                } else {
                    initFlags = initFlags or FLAG_HAS_CALL_DEADLINE
                    callDeadlineNanos = now + nanos
                }
            }
        }
        flags = initFlags
    }

    /** `true` once this call has been cancelled (never `true` for a call-deadline abort or [NONE]). */
    public val isCancelled: Boolean
        get() = (flags and FLAG_CANCELLED) != 0

    /**
     * Unbound [Sender] running through this pipeline's lazily built side pipeline (no Auth and no
     * handlers) with this call's trusted origin set and independent per-call options (SD-52,
     * CALL-14, TRUST-8).
     *
     * Use for side work shared across calls (such as token fetches) that should outlive this call.
     *
     * @throws IllegalStateException if read on [NONE].
     */
    public val detachedSideSender: Sender
        get() {
            check(this !== NONE) { "Call.NONE does not belong to a pipeline and has no detachedSideSender" }
            return SidePipeline.createSideSender(this)
        }

    /**
     * Returns the time remaining until the earliest active deadline (call deadline or active
     * attempt deadline, including any parent call's active deadlines when bound), `null` when no
     * deadline is in force, or [Duration.ZERO] once a deadline has passed. Never negative.
     */
    public fun remainingTime(): Duration? =
        withEarliestDeadline { ownerClock, ownerDeadlineNanos, _ ->
            if (ownerDeadlineNanos == NO_DEADLINE) {
                null
            } else {
                val rem = remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime())
                if (rem <= 0L) Duration.ZERO else Duration.ofNanos(rem)
            }
        }

    /**
     * Sleeps interruptibly for [duration] using the pipeline [Clock], bounded by the active
     * deadlines of this call.
     *
     * A zero or negative [duration] returns immediately after checking cancellation and deadlines.
     * If [duration] exceeds [remainingTime], sleeps until the earliest active deadline and throws that
     * deadline's exception ([DeadlineExceededException] for the call deadline, or a retryable
     * [NetworkException] for an attempt deadline with call time left). A sleep that ends while the
     * clock shows time left, and has moved, is followed by another for what is left, never past the
     * time first given in real time, when a clock that lags real time is taken to have reached the
     * deadline (CALL-8); the clock's own sleep lasts as long as that clock makes it.
     *
     * @throws InterruptedIOException if the thread is interrupted or the call is cancelled.
     * @throws DeadlineExceededException if the call deadline passes before [duration] finishes.
     * @throws NetworkException if an attempt deadline passes with call time remaining.
     */
    @Throws(IOException::class)
    public fun sleep(duration: Duration) {
        if (this === NONE) {
            sleepUnbounded(duration)
            return
        }
        checkFlagsAndDeadlines()
        if (duration.isZero || duration.isNegative) {
            return
        }
        runWaitRegion {
            sleepInsideRegion(duration)
        }
    }

    /**
     * Blocks interruptibly waiting for [future] up to the earliest active deadline of this call. A
     * timed `get` that ends while the clock shows time left, and has moved, is repeated for what is
     * left, never past the time first given in real time: with a clock that follows real time, one
     * that returns at once spins until the deadline (CALL-8).
     *
     * Does NOT cancel a foreign [future] on timeout. Unwraps [ExecutionException] (rethrowing
     * `IOException`, `RuntimeException`, or `Error` directly and wrapping any other checked cause
     * in [IOException]). A foreign [CancellationException] surfaces as an [IOException] carrying it
     * as cause.
     *
     * @throws InterruptedIOException if the thread is interrupted or the call is cancelled.
     * @throws DeadlineExceededException if the call deadline passes before [future] completes.
     * @throws NetworkException if an attempt deadline passes with call time remaining.
     * @throws IOException if [future] failed with an `IOException`, another checked exception, or
     *   foreign cancellation.
     */
    @Throws(IOException::class)
    public fun <T> await(future: Future<T>): T {
        if (this === NONE) {
            return awaitUnbounded(future)
        }
        checkFlagsAndDeadlines()
        return runWaitRegion {
            awaitInsideRegion(future)
        }
    }

    /**
     * Repeatedly invokes [condition] with the non-negative time remaining until the earliest active
     * deadline (or `Duration.ofNanos(Long.MAX_VALUE)` when unbounded) until [TimedCondition.await]
     * returns `true` or a deadline or cancellation ends the call. Each round passes [condition] the time
     * left when it begins, unbounded with no deadline in force, and reads the deadlines again when
     * that round's wait returns. The deadline is the clock's alone, so a clock that lags real time, or
     * does not move, holds the wait until it reaches it (CALL-8).
     *
     * @throws InterruptedIOException if the thread is interrupted or the call is cancelled.
     * @throws DeadlineExceededException if the call deadline passes before [condition] succeeds.
     * @throws NetworkException if an attempt deadline passes with call time remaining.
     */
    @Throws(IOException::class)
    public fun awaitCondition(condition: TimedCondition) {
        if (this === NONE) {
            awaitUntilUnbounded(condition)
            return
        }
        checkFlagsAndDeadlines()
        runWaitRegion {
            awaitUntilInsideRegion(condition)
        }
    }

    /**
     * Submits [task] as a structured concurrent subtask of this call on the call's executor
     * (per-call executor when set, else the pipeline's), carrying this call's context, deadlines,
     * and cancellation as a blocking region of this call (SD-51, SD-26, CALL-12).
     *
     * The fork snapshots the attempt deadline in force when created: a fork started at `CALL`
     * belongs to no attempt and outlives individual attempt timeouts, whereas a fork started inside
     * an attempt keeps that attempt's deadline even if it runs or continues into a later attempt.
     * If the task has not yet started when a caller blocks on the returned future via
     * [CompletableFuture.get], timed `get`, [CompletableFuture.join], [await], or a synchronous
     * engine driver about to park on it, the waiting thread claims and runs [task] inline so a
     * bounded or single-threaded executor never deadlocks a call on its own fork. A fork claimed
     * inline is bounded by the earlier of its snapshotted deadline and the waiting thread's active
     * deadline; if it fails for that waiting thread's attempt deadline, it has failed for every
     * later attempt that awaits it. With no executor configured (or on [NONE]), [task] runs inline
     * only when awaited.
     *
     * **Side requests from a `CALL` fork:** send side requests with [sendSubrequest]. Calling
     * `pipeline.asTransport().executeAsync(request, call)` from a `CALL` fork still registers an
     * abort hook on the running attempt, so that nested async send is aborted when the running
     * attempt times out.
     *
     * **Compositions do not claim:** combinators such as [CompletableFuture.allOf] and
     * [CompletableFuture.thenCombine] do not claim unstarted forks and can starve on a saturated
     * executor; await each fork directly instead.
     *
     * Calling [org.dexpace.sdk.core.http.pipeline.Chain.proceed] inside a fork throws
     * [IllegalStateException], including when the fork is claimed inline on the interceptor's own
     * thread.
     *
     * Each fork is owned by the innermost running interceptor invocation on the main path when
     * created, else by this call; a fork created inside a fork inherits its parent's owner. When
     * its owner returns, unfinished owned forks are cancelled and abandoned, late [AutoCloseable]
     * results are closed, and new forks for that owner are refused.
     *
     * @throws IllegalStateException if this call has already ended or been aborted, or if the
     *   fork's owner has already returned.
     */
    public fun <T> fork(task: Callable<T>): CompletableFuture<T> = forkInternal(task)

    /**
     * Executes a bound side [request] through this pipeline's lazily built side pipeline (no Auth
     * and no handlers) (SD-21, SD-27, SD-52, CALL-13, CALL-14, TRUST-8).
     *
     * The side call inherits this call's trusted origin set (and is never its own trust root),
     * takes this call's deadlines directly (so an active attempt deadline ends it as a retryable
     * [NetworkException] and the call deadline as [DeadlineExceededException]), cancels when this
     * call cancels, and emits events with `isSideCall = true`.
     *
     * If the initial side request carries any registered secret header, registered secret query
     * parameter, or URL userinfo to an untrusted origin, throws [IllegalStateException] before
     * sending.
     *
     * Transport, deadline, and cancellation failures surface here in the SPI language — as an
     * [IOException] (such as [NetworkException], [DeadlineExceededException], or
     * [InterruptedIOException]), never as a caller-side
     * [org.dexpace.sdk.core.errors.TransportException], so catching `TransportException` around
     * `sendSubrequest` will not match.
     *
     * @throws IllegalStateException if called on [NONE], or if the initial request carries a
     *   registered secret to an untrusted origin.
     * @throws IOException on transport, deadline, or cancellation failure.
     */
    @Throws(IOException::class)
    public fun sendSubrequest(request: Request): Response {
        check(this !== NONE) { "Call.NONE does not belong to a pipeline and cannot send side requests" }
        return SidePipeline.sendBound(this, request)
    }

    /**
     * Registers a non-blocking [hook] to be invoked if the current attempt or the whole call is
     * aborted.
     *
     * Each hook runs at most once, on the aborting thread; hooks MUST NOT block or interrupt any
     * thread. A hook registered after the current attempt or call has already been aborted runs
     * immediately on the calling thread. A throwing hook is logged at `WARN` and remaining hooks
     * still run. No-op on [NONE].
     */
    public fun onAbort(hook: Runnable) {
        if (this === NONE) {
            return
        }
        var registered = false
        while (!registered) {
            val cur = abortHooks
            registered =
                when {
                    cur === callAborted || cur === attemptAborted -> {
                        runHookSafely(hook)
                        true
                    }
                    cur == null -> abortHooksUpdater.compareAndSet(this, null, hook)
                    cur is Runnable -> abortHooksUpdater.compareAndSet(this, cur, arrayOf(cur, hook))
                    cur is Array<*> -> {
                        val next = Array<Runnable>(cur.size + 1) { i -> if (i < cur.size) cur[i] as Runnable else hook }
                        abortHooksUpdater.compareAndSet(this, cur, next)
                    }
                    else -> true
                }
        }
    }

    /**
     * Returns `true` if at least one [EventSink] registered on this call's pipeline currently
     * observes [event] (SD-70, EVT-2).
     *
     * Always returns `false` on [NONE] or when no sinks are registered. Guard payload construction
     * with this check before calling [emit] so unobserved events allocate no payload.
     */
    public fun isObserved(event: EventDefinition<*>): Boolean = isEventObserved(plan, event)

    /**
     * Delivers [payload] for [event] synchronously to each registered [EventSink] that observes
     * [event], in registration order (SD-70, EVT-3, EVT-14).
     *
     * Callers should check [isObserved] before constructing [payload] so unobserved events allocate
     * nothing. Calling `emit` without guarding pays the payload allocation and nothing else — no
     * unobserved sink receives it. Any non-fatal exception thrown by a sink is caught and logged at
     * `WARN` so the call continues. No-op on [NONE].
     */
    public fun <T : Any> emit(
        event: EventDefinition<T>,
        payload: T,
    ) {
        deliverEvent(plan, event, payload, id)
    }

    // ---- Internal deadline, secret & slot lifecycle helpers -----------------------------------

    @JvmSynthetic
    internal fun markAsync() {
        while (true) {
            val cur = flags
            if ((cur and FLAG_ASYNC) != 0) {
                return
            }
            if (flagsUpdater.compareAndSet(this, cur, cur or FLAG_ASYNC)) {
                return
            }
        }
    }

    @JvmSynthetic
    internal fun attachCallSpan(span: Span) {
        context.attachCallSpan(span)
    }

    @JvmSynthetic
    internal fun startAttemptDeadline() {
        if (parent != null) {
            return
        }
        val attemptTimeout = options.attemptTimeout ?: return
        val nanos = toNanosOrMinValue(attemptTimeout)
        if (nanos == Long.MIN_VALUE) {
            return
        }
        val now = clock.nanoTime()
        if (now >= NO_DEADLINE - nanos) {
            hasAttemptDeadline = false
            attemptDeadlineNanos = 0L
        } else {
            attemptDeadlineNanos = now + nanos
            hasAttemptDeadline = true
        }
    }

    @JvmSynthetic
    internal fun stopAttemptDeadline() {
        hasAttemptDeadline = false
    }

    /**
     * Whether a call or attempt deadline of this call or a bound parent is in force. With
     * [includeOwnAttempt] `false` this call's own attempt deadline is left out, as for a Retry backoff,
     * which no attempt deadline of its own bounds (CALL-4, RETRY-46).
     */
    @JvmSynthetic
    internal fun hasActiveDeadline(includeOwnAttempt: Boolean = true): Boolean {
        var prev: Call? = null
        var cur: Call? = this
        while (cur != null) {
            if (cur.hasCallDeadline || attemptDeadlineNanosFor(cur, prev, includeOwnAttempt) != NO_DEADLINE) {
                return true
            }
            prev = cur
            cur = cur.parent
        }
        return false
    }

    @JvmSynthetic
    internal fun isCallDeadlineFlagSet(): Boolean = (flags and FLAG_CALL_DEADLINE) != 0

    @JvmSynthetic
    internal fun isDone(): Boolean = (flags and FLAG_DONE) != 0

    @JvmSynthetic
    internal fun isAborted(): Boolean = (flags and ABORT_MASK) != 0

    @JvmSynthetic
    internal fun isSelfOrAncestorAborted(): Boolean {
        var cur: Call? = this
        while (cur != null) {
            if ((cur.flags and ABORT_MASK) != 0) {
                return true
            }
            cur = cur.parent
        }
        return false
    }

    @JvmSynthetic
    internal fun isCallDeadlineExceededNow(): Boolean = isCallDeadlineExceededOnOwners()

    @JvmSynthetic
    internal fun isAttemptDeadlineExceededNow(): Boolean = isAttemptDeadlineExceededOnOwners()

    /**
     * Returns the time left before the earliest active deadline across this call and all bound
     * parents, evaluated on the winning deadline's own clock, leaving out this call's own attempt
     * deadline when [includeOwnAttempt] is `false`: `Long.MAX_VALUE` with none in force, as when
     * one is stopped after a caller checked [hasActiveDeadline].
     */
    @JvmSynthetic
    internal fun remainingNanos(includeOwnAttempt: Boolean = true): Long =
        withEarliestDeadline(includeOwnAttempt) { ownerClock, ownerDeadlineNanos, _ ->
            nanosUntilOnClock(ownerClock, ownerDeadlineNanos)
        }

    /**
     * Checks flags and active deadlines without allocating a [Duration], throwing the exact
     * cancellation or deadline exception if this call cannot proceed. Asynchronous calls ignore
     * the executing thread's interrupt flag because that thread is not the caller's.
     */
    @JvmSynthetic
    @Throws(IOException::class)
    internal fun checkFlagsAndDeadlines() {
        val failure: IOException? =
            when {
                isCancelled -> InterruptedIOException(CALL_CANCELLED)
                isCallDeadlineExceededNow() -> DeadlineExceededException(CALL_DEADLINE_EXCEEDED)
                !isAsync && Thread.currentThread().isInterrupted -> InterruptedIOException(CALL_INTERRUPTED)
                isAttemptDeadlineExceededNow() -> NetworkException(ATTEMPT_DEADLINE_EXCEEDED)
                else -> null
            }
        if (failure != null) {
            throw failure
        }
    }

    /**
     * Non-blocking pre-send check for `HttpTransport.executeAsync`: enforces call cancellation and
     * call/attempt deadlines without rejecting an ambient interrupt on the submitting thread
     * (async calls are cancelled via [Call], not the caller thread's interrupt flag).
     */
    @JvmSynthetic
    @Throws(IOException::class)
    internal fun checkFlagsAndDeadlinesAsync() {
        val failure: IOException? =
            when {
                isCancelled -> InterruptedIOException(CALL_CANCELLED)
                isCallDeadlineExceededNow() -> DeadlineExceededException(CALL_DEADLINE_EXCEEDED)
                isAttemptDeadlineExceededNow() -> NetworkException(ATTEMPT_DEADLINE_EXCEEDED)
                else -> null
            }
        if (failure != null) {
            throw failure
        }
    }

    /** Returns the exception matching this call's current abort flag. */
    @JvmSynthetic
    internal fun abortException(cause: Throwable? = null): IOException =
        if (isCallDeadlineFlagSet() && !isCancelled) {
            DeadlineExceededException(CALL_DEADLINE_EXCEEDED, cause)
        } else {
            InterruptedIOException(CALL_CANCELLED).apply {
                if (cause != null) {
                    initCause(cause)
                }
            }
        }

    @JvmSynthetic
    internal fun requirePlan(): CallPlan = checkNotNull(plan) { "Call has no attached CallPlan" }

    @JvmSynthetic
    internal fun requireInitialRequest(): Request = checkNotNull(initialRequest) { "Call has no initial Request" }

    /**
     * Returns the exception matching whichever deadline fired (call deadline wins over attempt
     * deadline).
     */
    @JvmSynthetic
    internal fun deadlineException(
        cause: Throwable? = null,
        boundWasCallDeadline: Boolean = false,
    ): IOException =
        if (boundWasCallDeadline || isCallDeadlineExceededNow()) {
            cancel(byDeadline = true)
            DeadlineExceededException(CALL_DEADLINE_EXCEEDED, cause)
        } else {
            NetworkException(ATTEMPT_DEADLINE_EXCEEDED, cause)
        }

    // ---- Internal flags, cancellation, and hook transitions -----------------------------------

    @JvmSynthetic
    internal fun casRegionState(
        expected: Any?,
        update: Any?,
    ): Boolean = regionStateUpdater.compareAndSet(this, expected, update)

    /**
     * Marks this call done (delivery or terminal failure) iff no abort flag is set.
     * Returns `true` if delivery/completion won the race against cancellation/deadline.
     */
    @JvmSynthetic
    internal fun tryMarkDone(): Boolean {
        while (true) {
            val cur = flags
            if ((cur and ABORT_MASK) != 0) {
                return false
            }
            if ((cur and FLAG_DONE) != 0) {
                return true
            }
            if (flagsUpdater.compareAndSet(this, cur, cur or FLAG_DONE)) {
                cancelRemainingOnCallEnd()
                return true
            }
        }
    }

    /**
     * Aborts this call by cancellation (`byDeadline = false`) or call-deadline expiry
     * (`byDeadline = true`). No-op if [FLAG_DONE] is already set or already aborted.
     *
     * Order (SD-27):
     * 1. CAS the abort flag while `FLAG_DONE` is clear.
     * 2. Under the region table's yielding lock: snapshot active region threads, bound calls, and
     *    forks, and interrupt every region thread except the thread running `cancel`.
     * 3. Outside the lock: cancel snapshotted forks, cascade to bound calls with this abort kind,
     *    fire attempt `onAbort` hooks, and resume any active suspended leaf.
     */
    @JvmSynthetic
    internal fun cancel(byDeadline: Boolean = false): Boolean {
        if (this === NONE) {
            return false
        }
        val bit = if (byDeadline) FLAG_CALL_DEADLINE else FLAG_CANCELLED
        while (true) {
            val cur = flags
            if ((cur and FLAG_DONE) != 0 || (cur and ABORT_MASK) != 0) {
                return false
            }
            if (flagsUpdater.compareAndSet(this, cur, cur or bit)) {
                recordAbortPhaseIfUnset(phase)
                break
            }
        }
        performCancelActionsInternal(byDeadline)
        return true
    }

    @JvmSynthetic
    internal fun fireAbortHooks(finalAbort: Boolean) {
        val marker = if (finalAbort) callAborted else attemptAborted
        while (true) {
            val cur = abortHooks
            if (cur === callAborted) {
                return
            }
            if (!finalAbort && cur === attemptAborted) {
                return
            }
            if (abortHooksUpdater.compareAndSet(this, cur, marker)) {
                when (cur) {
                    is Runnable -> runHookSafely(cur)
                    is Array<*> -> {
                        for (element in cur) {
                            runHookSafely(element as Runnable)
                        }
                    }
                }
                return
            }
        }
    }

    @JvmSynthetic
    internal fun resetAttemptAbortHooks() {
        while (true) {
            val cur = abortHooks
            if (cur === callAborted || cur == null) {
                return
            }
            if (abortHooksUpdater.compareAndSet(this, cur, null)) {
                return
            }
        }
    }

    /**
     * Forgets that the last attempt expired, once no attempt follows it, so what an interceptor sends
     * in its place, by proceeding again or through another transport, is not aborted for it (CALL-7).
     * Live hooks, such as the delivered response's, stay, which [resetAttemptAbortHooks] would drop.
     */
    @JvmSynthetic
    internal fun clearExpiredAttemptAbortMarker() {
        abortHooksUpdater.compareAndSet(this, attemptAborted, null)
    }

    /**
     * Makes a hook registered from now on run at once (CALL-7). For a call that ended with no response:
     * an attempt that expired may register one still, which nothing would run otherwise.
     */
    @JvmSynthetic
    internal fun sealAbortHooksAsAborted() {
        abortHooksUpdater.compareAndSet(this, null, attemptAborted)
    }

    // ---- Internal wait helpers (SD-50) --------------------------------------------------------

    @JvmSynthetic
    @Throws(IOException::class)
    internal fun throwIfAborted() {
        if (isAborted()) {
            throw abortException()
        }
    }

    @Throws(IOException::class)
    private fun sleepInsideRegion(duration: Duration) {
        withEarliestDeadline { ownerClock, ownerDeadlineNanos, isCallDeadline ->
            if (ownerDeadlineNanos == NO_DEADLINE) {
                sleepInSlices(duration)
                return
            }
            val remNanos = remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime())
            if (remNanos <= 0L) {
                throw deadlineException(boundWasCallDeadline = isCallDeadline)
            }
            val targetNanos = toNanosOrMinValue(duration)
            if (targetNanos != Long.MIN_VALUE && targetNanos <= remNanos) {
                sleepClockInterruptibly(duration)
                throwIfAborted()
            } else {
                val realEndNanos = realEndAfter(remNanos)
                var clockLeft = remNanos
                var boundNanos = remNanos
                do {
                    sleepClockInterruptibly(Duration.ofNanos(boundNanos))
                    throwIfAborted()
                    val left = remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime())
                    boundNanos = nanosToWaitAgain(left, clockLeft, realEndNanos)
                    clockLeft = left
                } while (boundNanos > 0L)
                throw deadlineException(boundWasCallDeadline = isCallDeadline)
            }
        }
    }

    /**
     * Waits for [future] for [boundNanos], the time left on [ownerClock] before [deadlineNanos]
     * (the earliest deadline in force read when the wait began), and again for as long as
     * [nanosToWaitAgain] gives toward that deadline, then throws the last wait's
     * [TimeoutException]. With [NO_DEADLINE], as when the deadline a caller checked for stopped
     * before its reading, it waits without a bound.
     */
    @JvmSynthetic
    @Throws(InterruptedException::class, ExecutionException::class, TimeoutException::class)
    internal fun <T> getBeforeDeadline(
        future: Future<T>,
        ownerClock: Clock,
        deadlineNanos: Long,
        boundNanos: Long,
    ): T {
        if (deadlineNanos == NO_DEADLINE) {
            return future.get()
        }
        val realEndNanos = realEndAfter(boundNanos)
        var clockLeft = boundNanos
        var bound = boundNanos
        while (true) {
            try {
                return future.get(bound, TimeUnit.NANOSECONDS)
            } catch (e: TimeoutException) {
                val left = remainingOnClock(deadlineNanos, ownerClock.nanoTime())
                bound = nanosToWaitAgain(left, clockLeft, realEndNanos)
                if (bound == 0L) {
                    throw e
                }
                clockLeft = left
            }
        }
    }

    @Throws(IOException::class)
    private fun <T> awaitInsideRegion(future: Future<T>): T {
        var isCallDeadline = false
        return try {
            withEarliestDeadline { ownerClock, ownerDeadlineNanos, winnerIsCall ->
                if (ownerDeadlineNanos == NO_DEADLINE) {
                    future.get()
                } else {
                    val remNanos = remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime())
                    isCallDeadline = winnerIsCall
                    if (remNanos <= 0L) {
                        throw deadlineException(boundWasCallDeadline = isCallDeadline)
                    }
                    getBeforeDeadline(future, ownerClock, ownerDeadlineNanos, remNanos)
                }
            }
        } catch (e: Throwable) {
            throw translateAwaitThrowable(e, bounded = true, boundWasCallDeadline = isCallDeadline)
        }
    }

    @JvmSynthetic
    internal fun incrementOpenAttempts() {
        var cur: Call? = this
        while (cur != null && cur !== NONE) {
            openAttemptsUpdater.incrementAndGet(cur)
            if (cur.isSideCall) {
                break
            }
            cur = cur.parent
        }
    }

    @JvmSynthetic
    internal fun decrementOpenAttempts() {
        var cur: Call? = this
        while (cur != null && cur !== NONE) {
            openAttemptsUpdater.decrementAndGet(cur)
            if (cur.isSideCall) {
                break
            }
            cur = cur.parent
        }
    }

    @JvmSynthetic
    internal fun markSentElsewhere() {
        var cur: Call? = this
        while (cur != null && cur !== NONE) {
            cur.setFlagBit(FLAG_SENT_ELSEWHERE)
            if (cur.isSideCall) {
                break
            }
            cur = cur.parent
        }
    }

    private fun setFlagBit(bit: Int) {
        while (true) {
            val cur = flags
            if ((cur and bit) != 0) {
                return
            }
            if (flagsUpdater.compareAndSet(this, cur, cur or bit)) {
                return
            }
        }
    }

    override fun toString(): String = "Call(id=$id, hop=$hop, attempt=$attempt, cancelled=$isCancelled)"

    public companion object {
        internal const val FLAG_CANCELLED: Int = 1
        internal const val FLAG_CALL_DEADLINE: Int = 2
        internal const val FLAG_DONE: Int = 4
        internal const val FLAG_HAS_CALL_DEADLINE: Int = 8
        internal const val FLAG_SIDE_CALL: Int = 16
        internal const val FLAG_CAPTURED_CONTEXT: Int = 32
        internal const val FLAG_ASYNC: Int = 64
        internal const val FLAG_SENT_ELSEWHERE: Int = 128
        internal const val ABORT_MASK: Int = FLAG_CANCELLED or FLAG_CALL_DEADLINE

        /** What [withEarliestDeadline] passes with no deadline in force; a deadline is always earlier. */
        internal const val NO_DEADLINE: Long = Long.MAX_VALUE

        internal const val PHASE_QUEUED: Int = 0
        internal const val PHASE_HANDLER: Int = 1
        internal const val PHASE_TRANSPORT: Int = 2
        internal const val PHASE_WAIT: Int = 3

        private const val UNSET_START_NANOS: Long = Long.MIN_VALUE

        private val callIdSeq: AtomicLong = AtomicLong(0L)
        private val attemptAborted: Any = Any()
        private val callAborted: Any = Any()

        private val flagsUpdater: AtomicIntegerFieldUpdater<Call> =
            AtomicIntegerFieldUpdater.newUpdater(Call::class.java, "flags")

        private val openAttemptsUpdater: AtomicIntegerFieldUpdater<Call> =
            AtomicIntegerFieldUpdater.newUpdater(Call::class.java, "openAttempts")

        private val regionStateUpdater: AtomicReferenceFieldUpdater<Call, Any?> =
            AtomicReferenceFieldUpdater.newUpdater(Call::class.java, Any::class.java, "regionState")

        private val abortHooksUpdater: AtomicReferenceFieldUpdater<Call, Any?> =
            AtomicReferenceFieldUpdater.newUpdater(Call::class.java, Any::class.java, "abortHooks")

        /**
         * Shared inert [Call] instance (`id == 0`, no deadlines, no-op [onAbort]) used when
         * invoking [HttpTransport.execute] directly without a pipeline.
         */
        @JvmField
        public val NONE: Call = Call(id = 0L, options = RequestOptions.EMPTY, clock = Clock.SYSTEM)

        @JvmSynthetic
        @Suppress("LongParameterList")
        internal operator fun invoke(
            id: Long,
            options: RequestOptions,
            clock: Clock,
            trustRoot: URL? = null,
            parent: Call? = null,
            isSideCall: Boolean = false,
            plan: CallPlan? = null,
            initialRequest: Request? = null,
            context: CapturedContext = CapturedContext.empty,
            callExecutor: Executor? = null,
            hasCapturedContext: Boolean = false,
        ): Call =
            Call(
                id = id,
                options = options,
                clock = clock,
                trustRoot = trustRoot,
                parent = parent,
                isSideCall = isSideCall,
                plan = plan,
                initialRequest = initialRequest,
                context = context,
                callExecutor = callExecutor,
                hasCapturedContext = hasCapturedContext,
            )

        @JvmSynthetic
        internal fun nextId(): Long = callIdSeq.incrementAndGet()

        @JvmSynthetic
        internal fun toNanosOrMinValue(duration: Duration): Long =
            try {
                duration.toNanos()
            } catch (_: ArithmeticException) {
                Long.MIN_VALUE
            }

        private fun runHookSafely(hook: Runnable) {
            try {
                hook.run()
            } catch (e: VirtualMachineError) {
                throw e
            } catch (t: Throwable) {
                CallAbortLogger.logAbortHookFailure(t)
            }
        }
    }
}

private fun Call.isCallDeadlineExceededOnOwners(): Boolean {
    var anyDeadline = false
    var cur: Call? = this
    while (cur != null) {
        if (cur.isCallDeadlineFlagSet()) {
            return true
        }
        if (cur.hasCallDeadline) {
            anyDeadline = true
        }
        cur = cur.parent
    }
    if (!anyDeadline) {
        return false
    }
    return hasExpiredDeadline(checkCallDeadline = true)
}

@JvmSynthetic
internal fun attemptDeadlineNanosFor(
    cur: Call,
    childOfCur: Call?,
    includeOwnAttempt: Boolean,
): Long =
    when {
        childOfCur != null -> childOfCur.parentAttemptDeadlineNanos
        includeOwnAttempt -> cur.activeAttemptDeadlineNanos()
        else -> Call.NO_DEADLINE
    }

private fun Call.isAttemptDeadlineExceededOnOwners(): Boolean {
    var anyAttempt = false
    var prev: Call? = null
    var cur: Call? = this
    while (cur != null) {
        if (attemptDeadlineNanosFor(cur, prev, includeOwnAttempt = true) != Call.NO_DEADLINE) {
            anyAttempt = true
            break
        }
        prev = cur
        cur = cur.parent
    }
    return anyAttempt && hasExpiredDeadline(checkCallDeadline = false)
}

private fun Call.hasExpiredDeadline(checkCallDeadline: Boolean): Boolean {
    var thisNow = 0L
    var hasThisNow = false
    var prev: Call? = null
    var cur: Call? = this
    while (cur != null) {
        val deadlineNanos =
            if (checkCallDeadline) {
                if (cur.hasCallDeadline) cur.callDeadlineNanos else Call.NO_DEADLINE
            } else {
                attemptDeadlineNanosFor(cur, prev, includeOwnAttempt = true)
            }
        if (deadlineNanos != Call.NO_DEADLINE) {
            val curNow =
                if (cur.clock === clock) {
                    if (!hasThisNow) {
                        thisNow = clock.nanoTime()
                        hasThisNow = true
                    }
                    thisNow
                } else {
                    cur.clock.nanoTime()
                }
            if (curNow >= deadlineNanos) {
                return true
            }
        }
        prev = cur
        cur = cur.parent
    }
    return false
}

/**
 * Evaluates the earliest active deadline across this call and all bound parents, invoking [action]
 * with `(ownerClock, ownerDeadlineNanos, isCallDeadline)` where `ownerDeadlineNanos` is in
 * `ownerClock`'s monotonic frame (or [Call.NO_DEADLINE] when none is in force) and `isCallDeadline`
 * records whether the winning deadline is a call deadline (call deadline winning ties).
 *
 * When every active deadline shares `this.clock`, reads no clock and allocates nothing; when a
 * bound ancestor uses a different [Clock], evaluates each deadline in its owner's monotonic frame
 * and passes the winning owner's clock and deadline directly without projecting onto `this.clock`
 * (CALL-4, CALL-5, TRUST-8, CFG-15, CFG-16).
 */
@JvmSynthetic
internal inline fun <R> Call.withEarliestDeadline(
    includeOwnAttempt: Boolean = true,
    action: (ownerClock: Clock, ownerDeadlineNanos: Long, isCallDeadline: Boolean) -> R,
): R {
    var minDeadline = Call.NO_DEADLINE
    var winnerIsCall = false
    var prev: Call? = null
    var cur: Call? = this
    while (cur != null) {
        val hasCall = cur.hasCallDeadline
        val attemptDeadline = attemptDeadlineNanosFor(cur, prev, includeOwnAttempt)
        val hasAttempt = attemptDeadline != Call.NO_DEADLINE
        if (hasCall || hasAttempt) {
            if (cur.clock !== clock) {
                return withCrossClockEarliestDeadline(includeOwnAttempt, action)
            }
            if (hasCall && cur.callDeadlineNanos <= minDeadline) {
                minDeadline = cur.callDeadlineNanos
                winnerIsCall = true
            }
            if (hasAttempt && attemptDeadline < minDeadline) {
                minDeadline = attemptDeadline
                winnerIsCall = false
            }
        }
        prev = cur
        cur = cur.parent
    }
    return action(clock, minDeadline, winnerIsCall)
}

@JvmSynthetic
internal inline fun <R> Call.withCrossClockEarliestDeadline(
    includeOwnAttempt: Boolean,
    action: (ownerClock: Clock, ownerDeadlineNanos: Long, isCallDeadline: Boolean) -> R,
): R {
    var thisNow = 0L
    var hasThisNow = false
    var found = false
    var minRem = Long.MAX_VALUE
    var bestClock: Clock = clock
    var bestDeadline = Call.NO_DEADLINE
    var winnerIsCall = false
    var prev: Call? = null
    var cur: Call? = this
    while (cur != null) {
        val hasCall = cur.hasCallDeadline
        val attemptDeadline = attemptDeadlineNanosFor(cur, prev, includeOwnAttempt)
        val hasAttempt = attemptDeadline != Call.NO_DEADLINE
        if (hasCall || hasAttempt) {
            val curNow =
                if (cur.clock === clock) {
                    if (!hasThisNow) {
                        thisNow = clock.nanoTime()
                        hasThisNow = true
                    }
                    thisNow
                } else {
                    cur.clock.nanoTime()
                }
            if (hasCall) {
                val rem = remainingOnClock(cur.callDeadlineNanos, curNow)
                val isEarlier = !found || rem < minRem
                val winsTie = !winnerIsCall && rem == minRem
                if (isEarlier || winsTie) {
                    minRem = rem
                    bestClock = cur.clock
                    bestDeadline = cur.callDeadlineNanos
                    winnerIsCall = true
                    found = true
                }
            }
            if (hasAttempt) {
                val rem = remainingOnClock(attemptDeadline, curNow)
                if (!found || rem < minRem) {
                    minRem = rem
                    bestClock = cur.clock
                    bestDeadline = attemptDeadline
                    winnerIsCall = false
                    found = true
                }
            }
        }
        prev = cur
        cur = cur.parent
    }
    return action(bestClock, bestDeadline, winnerIsCall)
}

@JvmSynthetic
internal fun nanosUntilOnClock(
    ownerClock: Clock,
    deadlineNanos: Long,
): Long =
    if (deadlineNanos == Call.NO_DEADLINE) {
        Call.NO_DEADLINE
    } else {
        remainingOnClock(deadlineNanos, ownerClock.nanoTime())
    }

@JvmSynthetic
internal fun remainingOnClock(
    deadlineNanos: Long,
    nowNanos: Long,
): Long =
    if (nowNanos >= deadlineNanos) {
        if (deadlineNanos < 0L && nowNanos > Long.MAX_VALUE + deadlineNanos) {
            Long.MIN_VALUE
        } else {
            deadlineNanos - nowNanos
        }
    } else if (nowNanos < 0L && deadlineNanos > Long.MAX_VALUE + nowNanos) {
        Long.MAX_VALUE
    } else {
        deadlineNanos - nowNanos
    }

@JvmSynthetic
internal fun isCancellationIo(error: Throwable?): Boolean =
    error is InterruptedIOException && error !is SocketTimeoutException

private class PlanWithTrustRoot(
    val plan: CallPlan,
    val trustRoot: URL,
)

private class ClockWithTrustRoot(
    val clock: Clock,
    val trustRoot: URL,
)

private fun resolvePlan(clockOrPlan: Any): CallPlan? =
    when (clockOrPlan) {
        is CallPlan -> clockOrPlan
        is PlanWithTrustRoot -> clockOrPlan.plan
        else -> null
    }

private fun resolveClock(clockOrPlan: Any): Clock =
    when (clockOrPlan) {
        is CallPlan -> clockOrPlan.clock
        is PlanWithTrustRoot -> clockOrPlan.plan.clock
        is ClockWithTrustRoot -> clockOrPlan.clock
        else -> clockOrPlan as Clock
    }

private fun resolveTrustRoot(
    clockOrPlan: Any,
    parent: Call?,
    options: RequestOptions,
    initialRequest: Request?,
): URL? =
    when (clockOrPlan) {
        is PlanWithTrustRoot -> clockOrPlan.trustRoot
        is ClockWithTrustRoot -> clockOrPlan.trustRoot
        else -> parent?.trustRoot ?: options.trustAnchor ?: initialRequest?.url
    }

private object CallAbortLogger {
    private val logger: ClientLogger = ClientLogger(Call::class.java)

    fun logAbortHookFailure(error: Throwable) {
        logger.atWarn()
            .event("http.call.abort_hook_failed")
            .cause(error)
            .log("Call.onAbort hook threw; continuing with remaining hooks")
    }

    fun logEventSinkFailure(
        eventName: String,
        message: String,
        error: Throwable,
    ) {
        logger.atWarn()
            .event("http.event.sink_failed")
            .field("event.name", eventName)
            .cause(error)
            .log(message)
    }
}

/**
 * Returns `true` iff this call's pipeline has at least one registered [EventSink] that is not a
 * known-idle [IdleAwareEventSink]. Allows the engine to skip async continuation frames when an
 * installed `Monitor` has zero subscribers (NFR-18, EVT-2).
 */
@JvmSynthetic
internal fun Call.hasActiveEventSinks(): Boolean {
    val sinks = plan?.eventSinks
    if (sinks.isNullOrEmpty()) {
        return false
    }
    for (i in sinks.indices) {
        val sink = sinks[i]
        if (sink !is IdleAwareEventSink || sink.isActive) {
            return true
        }
    }
    return false
}

@JvmSynthetic
internal fun Call.recordAbortPhaseIfUnset(phaseAtAbort: Int) {
    if (abortPhase < 0) {
        abortPhase = phaseAtAbort
    }
}

@JvmSynthetic
internal fun Call.resolveAbortPhase(): CallPhase = phaseCodeToCallPhase(if (abortPhase >= 0) abortPhase else phase)

private inline fun <R> Call.runWaitRegion(block: () -> R): R {
    val inFork = isCurrentThreadInsideFork()
    val prevPhase = phase
    if (!inFork) {
        phase = Call.PHASE_WAIT
    }
    try {
        return BlockingRegions.run(this, checkSyncInterrupt = !inFork) {
            block()
        }
    } catch (io: IOException) {
        if (!inFork) {
            recordWaitAbortPhaseIfNeeded(io)
        }
        throw io
    } finally {
        if (!inFork) {
            phase = prevPhase
        }
    }
}

private fun Call.recordWaitAbortPhaseIfNeeded(io: IOException) {
    if (isAborted() || io is DeadlineExceededException || isCancellationIo(io)) {
        recordAbortPhaseIfUnset(Call.PHASE_WAIT)
    }
}

private fun isEventObserved(
    plan: CallPlan?,
    event: EventDefinition<*>,
): Boolean {
    val sinks = plan?.eventSinks
    if (sinks.isNullOrEmpty()) {
        return false
    }
    for (i in sinks.indices) {
        if (safeObserves(sinks[i], event)) {
            return true
        }
    }
    return false
}

private fun <T : Any> deliverEvent(
    plan: CallPlan?,
    event: EventDefinition<T>,
    payload: T,
    callId: Long,
) {
    val sinks = plan?.eventSinks
    if (sinks.isNullOrEmpty()) {
        return
    }
    for (i in sinks.indices) {
        val sink = sinks[i]
        if (safeObserves(sink, event)) {
            safeAccept(sink, event, payload, callId)
        }
    }
}

private fun phaseCodeToCallPhase(code: Int): CallPhase =
    when (code) {
        Call.PHASE_QUEUED -> CallPhase.QUEUED
        Call.PHASE_HANDLER -> CallPhase.HANDLER
        Call.PHASE_TRANSPORT -> CallPhase.TRANSPORT
        Call.PHASE_WAIT -> CallPhase.WAIT
        else -> CallPhase.HANDLER
    }

private fun safeObserves(
    sink: EventSink,
    event: EventDefinition<*>,
): Boolean =
    try {
        sink.observes(event)
    } catch (e: VirtualMachineError) {
        throw e
    } catch (t: Throwable) {
        CallAbortLogger.logEventSinkFailure(
            event.name,
            "EventSink.observes threw; treating event as unobserved for this sink",
            t,
        )
        false
    }

private fun <T : Any> safeAccept(
    sink: EventSink,
    event: EventDefinition<T>,
    payload: T,
    callId: Long,
) {
    try {
        sink.accept(event, payload, callId)
    } catch (e: VirtualMachineError) {
        throw e
    } catch (t: Throwable) {
        CallAbortLogger.logEventSinkFailure(event.name, "EventSink.accept threw; continuing call", t)
    }
}

private val unboundedWait: Duration = Duration.ofNanos(Long.MAX_VALUE)

/**
 * The `System.nanoTime` reading at which a wait given [clockLeftNanos], the time the winning
 * deadline's clock showed left just before, runs out in real time. The clock is read first, so with
 * a clock that follows real time this is at or after the clock's deadline (CALL-8).
 */
private fun realEndAfter(clockLeftNanos: Long): Long = System.nanoTime() + clockLeftNanos

/**
 * The time a wait may be given: [clockLeftNanos], cut to the real time left before [realEndNanos]
 * (a [realEndAfter] reading, compared by subtraction so it may wrap), or `0` once either has run
 * out (CALL-8).
 */
private fun nanosWithin(
    clockLeftNanos: Long,
    realEndNanos: Long,
): Long {
    val realLeft = realEndNanos - System.nanoTime()
    return if (clockLeftNanos <= 0L || realLeft <= 0L) 0L else minOf(clockLeftNanos, realLeft)
}

@Throws(IOException::class)
private fun Call.sleepUnbounded(duration: Duration) {
    if (Thread.currentThread().isInterrupted) {
        throw InterruptedIOException(CALL_INTERRUPTED)
    }
    if (duration.isZero || duration.isNegative) {
        return
    }
    sleepInSlices(duration)
}

@Throws(IOException::class)
private fun Call.sleepInSlices(duration: Duration) {
    var remaining = duration
    while (!remaining.isZero && !remaining.isNegative) {
        val slice = remaining.coerceAtMost(maxSleepSlice)
        sleepClockInterruptibly(slice)
        throwIfAborted()
        remaining = remaining.minus(slice)
    }
}

@Throws(IOException::class)
private fun Call.sleepClockInterruptibly(slice: Duration) {
    try {
        clock.sleep(slice)
    } catch (e: InterruptedException) {
        throw handleInterruptedWait(e, "Sleep interrupted")
    }
}

private fun Call.handleInterruptedWait(
    e: InterruptedException,
    fallbackMessage: String,
): IOException {
    Thread.currentThread().interrupt()
    return if (isSelfOrAncestorAborted()) {
        selfOrAncestorAbortException(e)
    } else {
        InterruptedIOException(fallbackMessage).apply { initCause(e) }
    }
}

private fun unwrapExecutionException(e: ExecutionException): Throwable =
    when (val cause = e.cause) {
        is IOException, is RuntimeException, is Error -> cause
        null -> IOException("Awaited future failed", e)
        else -> IOException(cause.message ?: "Awaited future failed", cause)
    }

@Throws(IOException::class)
private fun Call.tryWaitOnce(
    wait: TimedCondition,
    arg: Duration,
): Boolean =
    try {
        wait.await(arg)
    } catch (e: InterruptedException) {
        throw handleInterruptedWait(e, "Wait interrupted")
    }

@Throws(IOException::class)
private fun Call.awaitUntilUnbounded(wait: TimedCondition) {
    while (true) {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedIOException(CALL_INTERRUPTED)
        }
        if (tryWaitOnce(wait, unboundedWait)) {
            return
        }
    }
}

/**
 * Returns `true` iff [lowerName] (already lower-cased) is registered as a secret header on this
 * call's pipeline or any bound ancestor pipeline (TRUST-2, TRUST-5, TRUST-8). Allocates nothing.
 */
@JvmSynthetic
internal fun Call.isSecretHeader(lowerName: String): Boolean {
    if (parent == null) {
        return lowerName in (plan?.secretHeaderNames ?: EventRedactor.defaultSecretHeaderNames)
    }
    var cur: Call? = this
    while (cur != null) {
        if (lowerName in (cur.plan?.secretHeaderNames ?: EventRedactor.defaultSecretHeaderNames)) {
            return true
        }
        cur = cur.parent
    }
    return false
}

/**
 * Returns `true` iff [lowerName] (already decoded and lower-cased via `Locale.ROOT`) is registered
 * as a secret query parameter on this call's pipeline or any bound ancestor pipeline (TRUST-2,
 * TRUST-5, TRUST-8). Allocates nothing.
 */
@JvmSynthetic
internal fun Call.isSecretQueryParam(lowerName: String): Boolean {
    if (parent == null) {
        val names = plan?.secretQueryParamNames ?: return false
        return lowerName in names
    }
    var cur: Call? = this
    while (cur != null) {
        val names = cur.plan?.secretQueryParamNames
        if (names != null && lowerName in names) {
            return true
        }
        cur = cur.parent
    }
    return false
}

/**
 * Returns `true` iff this call or any bound ancestor pipeline registers at least one secret query
 * parameter. Allocates nothing.
 */
@JvmSynthetic
internal fun Call.hasAnySecretQueryParams(): Boolean {
    if (parent == null) {
        return !plan?.secretQueryParamNames.isNullOrEmpty()
    }
    var cur: Call? = this
    while (cur != null) {
        if (!cur.plan?.secretQueryParamNames.isNullOrEmpty()) {
            return true
        }
        cur = cur.parent
    }
    return false
}

/**
 * Returns the effective normalized secret query-parameter set across this call and all bound
 * ancestors. Zero allocation for top-level calls (`parent == null`) and when no ancestor defines
 * secret query parameters.
 */
@JvmSynthetic
internal fun Call.effectiveSecretQueryParamNames(): Set<String> {
    val own = plan?.secretQueryParamNames ?: emptySet()
    if (parent == null) {
        return own
    }
    var merged: HashSet<String>? = null
    var cur: Call? = parent
    while (cur != null) {
        val ancestorNames = cur.plan?.secretQueryParamNames
        if (!ancestorNames.isNullOrEmpty()) {
            val target =
                merged
                    ?: HashSet<String>(own.size + ancestorNames.size).also {
                        it.addAll(own)
                        merged = it
                    }
            target.addAll(ancestorNames)
        }
        cur = cur.parent
    }
    return merged ?: own
}

/**
 * Returns how long to wait again after a wait bounded by the earliest deadline in force ended
 * at its bound, with [leftNanos] the time the winning deadline's clock shows left now and
 * [lastLeftNanos] the time it showed left when that wait began; `0` when the deadline is taken
 * as reached. A wait can end short of its bound (a foreign future's timed `get`, a clock whose
 * `sleep` is short), so it is repeated for the time left while the clock moved during the last
 * wait, and never past [realEndNanos], the `System.nanoTime` reading at which the first bound
 * runs out, each wait cut to the real time left (CALL-8). With a clock that follows real time
 * the two agree, and the deadline is reached once the clock says so. A clock that has not
 * moved, or that has not kept pace with real time by then, such as a fake one, is taken to
 * have reached it.
 */
private fun nanosToWaitAgain(
    leftNanos: Long,
    lastLeftNanos: Long,
    realEndNanos: Long,
): Long {
    if (leftNanos !in 1 until lastLeftNanos) {
        return 0L
    }
    return nanosWithin(leftNanos, realEndNanos)
}

@Throws(IOException::class)
private fun <T> Call.awaitUnbounded(future: Future<T>): T {
    if (Thread.currentThread().isInterrupted) {
        throw InterruptedIOException(CALL_INTERRUPTED)
    }
    return try {
        future.get()
    } catch (e: Throwable) {
        throw translateAwaitThrowable(e, bounded = false, boundWasCallDeadline = false)
    }
}

private fun Call.translateAwaitThrowable(
    e: Throwable,
    bounded: Boolean,
    boundWasCallDeadline: Boolean,
): Throwable =
    when (e) {
        is TimeoutException -> deadlineException(e, boundWasCallDeadline)
        is InterruptedException -> {
            Thread.currentThread().interrupt()
            if (bounded && isSelfOrAncestorAborted()) {
                selfOrAncestorAbortException(e)
            } else {
                InterruptedIOException("Await interrupted").apply { initCause(e) }
            }
        }
        is ExecutionException -> unwrapExecutionException(e)
        is CancellationException ->
            if (bounded && isSelfOrAncestorAborted()) {
                selfOrAncestorAbortException(e)
            } else {
                IOException("Awaited future was cancelled", e)
            }
        else -> e
    }

@Throws(IOException::class)
private fun Call.awaitUntilInsideRegion(wait: TimedCondition) {
    while (true) {
        checkFlagsAndDeadlines()
        val arg = nextWaitArgument()
        if (tryWaitOnce(wait, arg)) {
            return
        }
        withEarliestDeadline { ownerClock, ownerDeadlineNanos, isCallDeadline ->
            if (ownerDeadlineNanos != Call.NO_DEADLINE &&
                remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime()) <= 0L
            ) {
                throw deadlineException(boundWasCallDeadline = isCallDeadline)
            }
        }
    }
}

@Throws(IOException::class)
private fun Call.nextWaitArgument(): Duration =
    withEarliestDeadline { ownerClock, ownerDeadlineNanos, isCallDeadline ->
        if (ownerDeadlineNanos == Call.NO_DEADLINE) {
            unboundedWait
        } else {
            val remNanos = remainingOnClock(ownerDeadlineNanos, ownerClock.nanoTime())
            if (remNanos <= 0L) {
                throw deadlineException(boundWasCallDeadline = isCallDeadline)
            }
            Duration.ofNanos(remNanos)
        }
    }
