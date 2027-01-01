/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.NetworkException

/**
 * SPI-level exception thrown by [RateLimit] when a call is refused before reaching the transport
 * because waiting for the next permit would exceed [RateLimit.Builder.maxWait] or an active
 * deadline (`PLUG-20`).
 *
 * Callers outside the SPI boundary receive this exception as the `cause` of
 * [org.dexpace.sdk.core.errors.TransportException]. Always carries `mayHaveReachedServer = false`
 * on the attempt that was refused (promoted to `true` by the engine only if an earlier attempt
 * of the same call may already have reached a server).
 *
 * [isRetryable] is `false` for refusals caused by `maxWait` or a call deadline, and `true` only
 * when an enclosing call's attempt deadline was the tighter limit in a nested pipeline so the
 * outer retry slot can send again (`CALL-5`).
 *
 * @param message human-readable description naming the limit that refused the call.
 * @param isRetryable whether an outer retry loop may attempt the call again; defaults to `false`.
 */
public class RateLimitedException
    @JvmOverloads
    constructor(
        message: String,
        isRetryable: Boolean = false,
    ) : NetworkException(
            message = message,
            cause = null,
            isRetryable = isRetryable,
            mayHaveReachedServer = false,
        )
