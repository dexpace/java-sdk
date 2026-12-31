/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.errors

import org.dexpace.sdk.core.http.pipeline.plugins.DefaultRetryPredicate
import java.io.IOException

/**
 * Raised when a call fails without a usable HTTP response — connection refused, DNS failure, TLS
 * handshake error, peer reset, socket read timeout, protocol violation, or stream I/O failure.
 *
 * Sibling of [CallTimeoutException] and [CallCancelledException] under [SdkException] so
 * `catch (TransportException)` never swallows a cancelled or timed-out call.
 *
 * Earlier attempt failures and close failures suppressed during the call hang from
 * `getCause().getSuppressed()`, not from this wrapper.
 *
 * @param message Human-readable summary of the failure.
 * @param cause The underlying [IOException] from the transport, stream, or SPI handler.
 * @param mayHaveReachedServer `true` unless it was proven that the request did not reach a server.
 */
public class TransportException
    @JvmOverloads
    constructor(
        message: String?,
        cause: IOException,
        mayHaveReachedServer: Boolean = true,
    ) : SdkException(message, cause, mayHaveReachedServer) {
        /**
         * Whether another attempt could succeed for the underlying failure condition, using the
         * same classification as the Retry plugin's default predicate (for example `false` for an
         * untrusted certificate, an unverified peer, or a protocol violation).
         */
        public val isRetryable: Boolean = DefaultRetryPredicate.classifyRetryableError(cause)
    }
