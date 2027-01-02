/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

/**
 * Unchecked root of every failure the SDK raises to callers for a wire, protocol, timeout,
 * cancellation, or codec failure (`XCUT-4`).
 *
 * Five disjoint branches derive from this root:
 *  - [HttpException] — the server answered with a non-2xx HTTP status (subclasses
 *    [ClientErrorException] for 4xx and [ServerErrorException] for 5xx).
 *  - [TransportException] — no usable HTTP response arrived (connection failure, TLS error, peer
 *    reset, read timeout, protocol violation, or stream I/O error).
 *  - [CallTimeoutException] — the call's overall
 *    [org.dexpace.sdk.core.http.request.RequestOptions.timeout] deadline ran out.
 *  - [CallCancelledException] — the call was cancelled or the calling thread was interrupted.
 *  - [org.dexpace.sdk.core.serde.SerdeException] — encoding or decoding failed.
 *
 * The constructor is `internal` so external callers cannot introduce direct sibling branches;
 * service-client codegen and adapters extend [HttpException] (or one of its status subclasses) or
 * [org.dexpace.sdk.core.serde.SerdeException].
 *
 * @property mayHaveReachedServer `true` unless it was proven that the request did not reach a
 *   server by any attempt or interceptor path of the call. Safe to inspect in a multi-catch
 *   (`catch (TransportException | CallTimeoutException e)`) before deciding whether to repeat a
 *   non-idempotent operation.
 */
public abstract class SdkException internal constructor(
    message: String?,
    cause: Throwable?,
    mayHaveReachedServer: Boolean,
) : RuntimeException(message, cause) {
    @Volatile
    private var reachedServer: Boolean = mayHaveReachedServer

    /**
     * `true` unless it was proven that the request did not reach a server by any attempt or
     * interceptor path of the call.
     */
    @get:JvmName("mayHaveReachedServer")
    public val mayHaveReachedServer: Boolean
        get() = reachedServer

    @JvmSynthetic
    internal fun markMayHaveReachedServer() {
        reachedServer = true
    }

    @JvmSynthetic
    internal fun markNotReachedServer() {
        reachedServer = false
    }
}
