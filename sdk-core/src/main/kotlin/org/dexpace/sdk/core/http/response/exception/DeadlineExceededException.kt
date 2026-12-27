/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response.exception

import java.io.IOException

/**
 * Thrown when a call's overall [org.dexpace.sdk.core.http.request.RequestOptions.timeout]
 * deadline expires before the final response headers arrive.
 *
 * Extends [IOException] directly (not [java.io.InterruptedIOException]) so callers catching
 * `IOException` observe it without any interrupt-flag restoration. Implements [RetryClassifiable] with
 * [isRetryable] always `false` — once the call deadline has passed, retrying is pointless; an
 * individual attempt timeout with call time remaining surfaces as a retryable [NetworkException]
 * instead.
 */
public class DeadlineExceededException
    @JvmOverloads
    constructor(
        message: String,
        cause: Throwable? = null,
    ) : IOException(message, cause), RetryClassifiable {
        /** Always `false`; the call's whole-call deadline has expired. */
        override val isRetryable: Boolean = false
    }
