/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.applyReachedServer
import org.dexpace.sdk.core.client.isCurrentThreadInsideFork
import org.dexpace.sdk.core.http.request.AttributeKey
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException

/**
 * Continuation handle passed to an [Interceptor] to invoke downstream interceptors, the
 * position's hooks, and subsequent pipeline stages (PLUG-12, PIPE-51, PIPE-60).
 *
 * - [proceed] may be called zero, one, or multiple times on the thread running the interceptor;
 *   each subsequent call closes the response returned by the previous call and re-runs the
 *   position's hooks and downstream stages.
 * - [with] returns a new `Chain` carrying an additional scoped attribute visible only to
 *   downstream interceptors and slots (never upstream).
 * - Using a `Chain` after its interceptor invocation or call has finished, calling [proceed]
 *   from another thread, or calling [proceed] from inside [Call.fork] (even when claimed inline)
 *   throws [IllegalStateException].
 */
public class Chain private constructor(
    /** Active [Call] for this pipeline execution. */
    public val call: Call,
    private val invocation: ChainInvocation,
    @get:JvmSynthetic
    internal val attributes: ChainAttributes?,
    private val proceedFn: (Request, ChainAttributes?) -> Response,
) {
    /**
     * Invokes the remainder of the current position (remaining interceptors, hooks, and
     * downstream stages) with [request].
     *
     * Calling [proceed] again within the same interceptor invocation closes the [Response]
     * returned by the previous invocation before dispatching [request] (PIPE-51). The last one is the
     * interceptor's to return or to close (PIPE-53).
     *
     * Transport, deadline, and cancellation failures surface here in the SPI language — as an
     * [IOException] (such as [org.dexpace.sdk.core.client.NetworkException],
     * [org.dexpace.sdk.core.client.DeadlineExceededException], or
     * [java.io.InterruptedIOException]), never as a caller-side
     * [org.dexpace.sdk.core.errors.TransportException], so catching `TransportException` around
     * `proceed` will not match.
     *
     * @throws IllegalStateException if this chain is no longer active, called from a thread
     *   other than the one running its interceptor, or called from inside [Call.fork].
     * @throws IOException on transport, deadline, cancellation, or hook failure.
     */
    @Throws(IOException::class)
    public fun proceed(request: Request): Response {
        invocation.checkProceedAllowed(call)
        invocation.closePreviousResponse()
        invocation.clearLastProceedFailure()
        val response =
            try {
                proceedFn(request, attributes)
            } catch (t: Throwable) {
                applyReachedServer(call, t)
                invocation.recordProceedFailure(t)
                throw t
            }
        invocation.lastResponse = response
        return response
    }

    /**
     * Returns a new [Chain] carrying [value] under [key] for downstream interceptors and slots.
     * The current chain and upstream callers are unaffected.
     *
     * @throws IllegalStateException if this chain is no longer active.
     */
    public fun <T : Any> with(
        key: AttributeKey<T>,
        value: T,
    ): Chain {
        invocation.checkActive(call)
        return Chain(call, invocation, ChainAttributes(key, value, attributes), proceedFn)
    }

    /**
     * Returns the nearest scoped value stored under [key] in this chain, or `null` if absent.
     *
     * @throws IllegalStateException if this chain is no longer active.
     * @throws ClassCastException if an incompatible value was stored under a raw key.
     */
    public fun <T : Any> attribute(key: AttributeKey<T>): T? {
        invocation.checkActive(call)
        return attributes?.get(key)
    }

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            call: Call,
            invocation: ChainInvocation,
            attributes: ChainAttributes?,
            proceedFn: (Request, ChainAttributes?) -> Response,
        ): Chain = Chain(call, invocation, attributes, proceedFn)
    }
}

/**
 * Persistent singly-linked scope node for [Chain.with] attributes so adding an attribute is O(1)
 * and never visible to upstream chains.
 */
internal class ChainAttributes(
    private val key: AttributeKey<*>,
    private val value: Any,
    private val parent: ChainAttributes?,
) {
    fun <T : Any> get(target: AttributeKey<T>): T? {
        var cur: ChainAttributes? = this
        while (cur != null) {
            if (cur.key === target) {
                return target.type.cast(cur.value)
            }
            cur = cur.parent
        }
        return null
    }
}

/**
 * Per-interceptor-invocation state shared across `Chain.with(...)` derivations so re-proceed
 * close tracking (PIPE-51), abnormal-exit cleanup (PIPE-52), and lifetime/thread guards (PIPE-60)
 * apply consistently across derived chains.
 */
internal class ChainInvocation(
    private val ownerThread: Thread,
) {
    @Volatile
    var active: Boolean = true

    var lastResponse: Response? = null

    private var lastProceedFailure: Throwable? = null
    private var lastProceedSuppressedCount: Int = 0

    fun checkActive(call: Call) {
        check(active && !call.isDone()) {
            "Chain cannot be used after its interceptor invocation or call has completed"
        }
    }

    fun checkProceedAllowed(call: Call) {
        checkActive(call)
        check(Thread.currentThread() === ownerThread) {
            "Chain.proceed() must be called on the thread running its interceptor"
        }
        check(!call.isCurrentThreadInsideFork()) {
            "Chain.proceed() cannot be called from inside Call.fork()"
        }
    }

    fun clearLastProceedFailure() {
        lastProceedFailure = null
        lastProceedSuppressedCount = 0
    }

    fun recordProceedFailure(failure: Throwable) {
        lastProceedFailure = failure
        lastProceedSuppressedCount = failure.suppressed.size
    }

    fun isUnmodifiedProceedFailure(failure: Throwable): Boolean =
        failure === lastProceedFailure && failure.suppressed.size == lastProceedSuppressedCount

    fun closePreviousResponse() {
        val prev = lastResponse
        if (prev != null) {
            lastResponse = null
            closeQuietly(prev)
        }
    }

    fun finishAbnormally(primary: Throwable): Throwable {
        active = false
        val prev = lastResponse
        lastResponse = null
        return closeSuppressing(prev, primary)
    }

    fun finishNormally() {
        active = false
        lastResponse = null
    }
}
