/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.HttpHeaderName
import java.util.Locale

/**
 * Opt-in composable [RetryPredicate] that lets the server steer the retry classification via an
 * explicit response header ([DEFAULT_HEADER_NAME], `X-Should-Retry`, by default) (SD-54, RETRY-29).
 *
 * When a response carries [headerName]:
 * - Truthy values (`true`, `1`, `yes`, `retry`, case-insensitive, trimmed) force a retry.
 * - Falsy values (`false`, `0`, `no`, `stop`, case-insensitive, trimmed) suppress a retry.
 * - Absent or unrecognized values, and exception outcomes without a response, defer to [delegate].
 *
 * The override affects only classification — it never bypasses [Retry.maxRetries], request
 * re-sendability (idempotent method / idempotency header / replayable body), or call cancellation
 * and deadlines.
 *
 * ## Thread-safety
 * Immutable and stateless; safe to share concurrently across pipelines and calls.
 *
 * @property headerName Response header consulted for the server's retry directive.
 * @property delegate Fallback predicate consulted when the header is absent or unrecognized, or on
 *   exception outcomes.
 */
public class ServerOverrideRetryPredicate
    @JvmOverloads
    constructor(
        public val headerName: HttpHeaderName = DEFAULT_HEADER_NAME,
        public val delegate: RetryPredicate = Retry.defaultShouldRetry(),
    ) : RetryPredicate {
        override fun shouldRetry(context: RetryContext): Boolean {
            val response = context.response ?: return delegate.shouldRetry(context)
            val raw = response.headers.get(headerName) ?: return delegate.shouldRetry(context)
            return when (raw.trim().lowercase(Locale.US)) {
                in truthy -> true
                in falsy -> false
                else -> delegate.shouldRetry(context)
            }
        }

        override fun toString(): String = "ServerOverrideRetryPredicate(headerName=$headerName)"

        public companion object {
            /** Default response header name (`X-Should-Retry`). */
            @JvmField
            public val DEFAULT_HEADER_NAME: HttpHeaderName = HttpHeaderName.X_SHOULD_RETRY

            private val truthy: Set<String> = setOf("true", "1", "yes", "retry")
            private val falsy: Set<String> = setOf("false", "0", "no", "stop")
        }
    }
