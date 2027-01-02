/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import java.io.IOException

/**
 * Raised when a call's overall [org.dexpace.sdk.core.http.request.RequestOptions.timeout] deadline
 * expires before the call finishes.
 *
 * Sibling of [TransportException] and [CallCancelledException] under [SdkException]. Earlier
 * attempt failures and close failures suppressed during the call hang from
 * `getCause().getSuppressed()`, not from this wrapper.
 *
 * @param message Human-readable summary of the timeout.
 * @param cause The underlying [IOException] (typically
 *   [org.dexpace.sdk.core.client.DeadlineExceededException]).
 * @param mayHaveReachedServer `true` unless it was proven that the request did not reach a server
 *   (for example `false` when the deadline passed before any attempt reached the wire or while
 *   waiting between refused connection attempts).
 */
public class CallTimeoutException
    @JvmOverloads
    constructor(
        message: String?,
        cause: IOException,
        mayHaveReachedServer: Boolean = true,
    ) : SdkException(message, cause, mayHaveReachedServer)
