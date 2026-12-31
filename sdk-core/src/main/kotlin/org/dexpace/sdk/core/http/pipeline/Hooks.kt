/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException

/**
 * Inline request-transforming hook executed before downstream stages at its [Position] (PLUG-3).
 *
 * Hooks run inline without allocating a blocking frame and MUST NOT block. A handler MUST NOT
 * call its own pipeline's `send` or `sendAsync` (`PIPE-61`); side work goes through [Call.sendSubrequest],
 * [Call.detachedSideSender], or [Call.fork].
 */
public fun interface RequestHook {
    /** Inspects or transforms [request] for [call], returning the request to send downstream. */
    @Throws(IOException::class)
    public fun onRequest(
        request: Request,
        call: Call,
    ): Request
}

/**
 * Inline response-transforming hook executed after downstream stages return at its [Position]
 * (PLUG-3).
 *
 * Hooks run inline and MUST NOT block. A handler MUST NOT call its own pipeline's `send` or
 * `sendAsync` (`PIPE-61`); side work goes through [Call.sendSubrequest], [Call.detachedSideSender], or [Call.fork].
 */
public fun interface ResponseHook {
    /**
     * Inspects or transforms [response] for [call], returning the response to propagate upstream. A hook
     * that returns another one in its place, not a copy that still reads [response]'s body, MUST close
     * [response], or its connection stays open (PIPE-53).
     */
    @Throws(IOException::class)
    public fun onResponse(
        response: Response,
        call: Call,
    ): Response
}

/**
 * Inline failure-mapping hook executed when an [IOException] is raised by its position's
 * [RequestHook]s, anything downstream, or its position's [ResponseHook]s (PLUG-16).
 *
 * Multiple `FailureHook`s at one position fold in resolved order; throwing an [IOException]
 * replaces the error (attaching the previous error as suppressed) and continues the fold.
 * Unchecked exceptions skip `onFailure` and propagate immediately. On a call its deadline ended, the
 * hooks receive the `DeadlineExceededException` and their result stands; on a cancelled call they
 * observe the failure, but the call ends cancelled whatever they return.
 *
 * A custom [IOException] subtype returned by a `FailureHook` arrives at callers as the `cause` of
 * [org.dexpace.sdk.core.errors.TransportException]. A hook that wants its own exception type to
 * reach the caller directly throws an unchecked exception.
 *
 * A handler MUST NOT call its own pipeline's `send` or `sendAsync` (`PIPE-61`); side work goes
 * through [Call.sendSubrequest], [Call.detachedSideSender], or [Call.fork].
 */
public fun interface FailureHook {
    /** Observes or replaces [error] for [call], returning the [IOException] to propagate. */
    @Throws(IOException::class)
    public fun onFailure(
        error: IOException,
        call: Call,
    ): IOException
}

/**
 * Around-style handler wrapping a [Position]'s hooks and all downstream stages (PLUG-3, PLUG-4).
 *
 * Unlike hooks, an `Interceptor` may block (holding its thread for downstream execution),
 * short-circuit by returning a response without calling [Chain.proceed], or call [Chain.proceed]
 * multiple times (each re-proceed closes the previous response and re-runs the position's hooks).
 *
 * When sending the request through a backup pipeline or client (such as failover or hedging),
 * prefer `backup.asTransport().execute(request, chain.call)` so the call's server-reach accounting
 * (`mayHaveReachedServer`) tracks the backup automatically; if using another client or pipeline's
 * `send` and rethrowing an earlier failure, attach the hidden send's failure as a suppressed
 * throwable so the call never falsely reports `mayHaveReachedServer == false`. Because [Request.options]
 * is read once when a send starts and travels with the request (`security` included), a backup
 * pipeline whose `Auth` uses different schemes needs `request.newBuilder().options(...)` or it
 * fails with `"No security alternative"`.
 *
 * A handler MUST NOT call its own pipeline's `send` or `sendAsync` (`PIPE-61`); side work goes
 * through [Call.sendSubrequest], [Call.detachedSideSender], or [Call.fork].
 */
public fun interface Interceptor {
    /**
     * Handles [request] by invoking [Chain.proceed] zero or more times and returning a [Response]. An
     * interceptor that returns another response than the one [Chain.proceed] last gave it, not a copy that
     * still reads its body, MUST close that one, or its connection stays open (PIPE-53).
     */
    @Throws(IOException::class)
    public fun intercept(
        request: Request,
        chain: Chain,
    ): Response
}
