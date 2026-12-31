/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import java.io.IOException

/**
 * SPI-level exception thrown when the transport fails before a complete HTTP response is available
 * — connection refused, TLS handshake failure, DNS lookup failure, socket read timeout, peer
 * reset, protocol violation, and similar transport-level conditions.
 *
 * Callers outside the SPI boundary do not catch this type directly; it arrives as the `cause` of
 * [org.dexpace.sdk.core.errors.TransportException]. Plugin code (transports, hooks, interceptors,
 * authenticators, and token credentials) continues to work with [IOException] and `NetworkException`.
 *
 * ## Retryability and server-reach tracking
 *
 * Implements [RetryClassifiable]. [isRetryable] defaults to `true` for transient transport failures
 * and is `false` for terminal ones (untrusted certificate, unverified peer, protocol violation,
 * etc.). Whether a request is *safe* to replay depends on idempotency and [mayHaveReachedServer]:
 * `true` unless the transport proved that nothing was sent to the server (such as a refused
 * connection or failed DNS lookup on the first attempt).
 *
 * **Create a fresh instance per failure.** The pipeline engine updates [mayHaveReachedServer] to
 * `true` in place when an earlier attempt or interceptor in the same call may have reached a
 * server; reusing a single `NetworkException` instance across failures would retain that `true`.
 *
 * @property isRetryable Whether another attempt could succeed for this failure condition.
 * @property mayHaveReachedServer `true` unless it was proven that the request did not reach a
 *   server.
 */
public open class NetworkException
    @JvmOverloads
    constructor(
        message: String? = null,
        cause: Throwable? = null,
        override val isRetryable: Boolean = true,
        mayHaveReachedServer: Boolean = true,
    ) : IOException(message, cause), RetryClassifiable {
        @Volatile
        private var reachedServer: Boolean = mayHaveReachedServer

        /**
         * `true` unless it was proven that the request did not reach a server.
         *
         * Updated in place to `true` by the pipeline engine when an earlier attempt or another path
         * in the same call may already have reached a server.
         */
        @get:JvmName("mayHaveReachedServer")
        public val mayHaveReachedServer: Boolean
            get() = reachedServer

        @JvmSynthetic
        internal fun markMayHaveReachedServer() {
            reachedServer = true
        }
    }
