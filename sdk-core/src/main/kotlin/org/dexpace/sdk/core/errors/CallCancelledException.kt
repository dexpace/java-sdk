/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import java.io.IOException

/**
 * Raised when a call was cancelled or its calling thread was interrupted before completion.
 *
 * Sibling of [TransportException] and [CallTimeoutException] under [SdkException]; callers should
 * never automatically retry a cancelled call. Earlier attempt failures and close failures
 * suppressed during the call hang from `getCause().getSuppressed()`, not from this wrapper.
 *
 * @param message Human-readable summary of the cancellation.
 * @param cause The underlying [IOException] (typically [java.io.InterruptedIOException]).
 * @param mayHaveReachedServer `true` unless it was proven that the request did not reach a server.
 */
public class CallCancelledException
    @JvmOverloads
    constructor(
        message: String?,
        cause: IOException,
        mayHaveReachedServer: Boolean = true,
    ) : SdkException(message, cause, mayHaveReachedServer)
