/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import org.dexpace.sdk.core.client.RetryClassifiable
import java.io.IOException

/**
 * Thrown when materializing a request body ([org.dexpace.sdk.core.http.request.RequestBody.toReplayable])
 * or response body ([org.dexpace.sdk.core.http.response.buffer]) exceeds the caller-supplied byte limit.
 *
 * Declares itself non-retryable via [RetryClassifiable] so retry stages do not replay a payload
 * that already exceeds the configured memory bound.
 */
public class BodyTooLargeException(
    message: String,
) : IOException(message), RetryClassifiable {
    override val isRetryable: Boolean = false
}
