/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Sender
import java.io.IOException
import java.util.concurrent.CompletionStage

/**
 * Source of OAuth / bearer access tokens used by [HttpBearerAuthenticator] (SD-57, SD-75,
 * AUTH-11, AUTH-42).
 *
 * A credential receives the fetch-bound [Sender] on each invocation rather than at construction so
 * token requests run over the originating call's side pipeline under its trusted-origin set
 * (TRUST-8) and cancel automatically when the fetch is cancelled.
 *
 * ## Sending token requests
 * Send them through that [Sender]. The call's `timeout` may not end a fetch made through another
 * HTTP client, so set that client's own timeouts. Never send them through the pipeline this
 * credential authenticates: that call would wait for this same fetch.
 *
 * ## Non-blocking fetches
 * Override [getTokenAsync] ONLY when the implementation never blocks the calling thread on that
 * path, delivering failures through the returned [CompletionStage]. Returning `null` (the default)
 * directs [HttpBearerAuthenticator] to invoke [getToken] instead.
 *
 * ## Failures
 * Fail each fetch with a new exception, also when a circuit breaker remembers the last failure: a retried
 * call attaches its earlier failures to the exception it surfaces, so one instance thrown again and again
 * would gather those of every call.
 */
public fun interface TokenCredential {
    /**
     * Fetches a fresh [BearerToken] for [request] using [sender] for any outbound HTTP calls
     * (AUTH-42). May block; fetch errors propagate and are never cached (AUTH-11, AUTH-35), each a new
     * exception.
     *
     * @throws IOException on transport, cancellation, or deadline failure.
     */
    @Throws(IOException::class)
    public fun getToken(
        request: TokenRequest,
        sender: Sender,
    ): BearerToken

    /**
     * Optional non-blocking token fetch path (AUTH-42).
     *
     * Return a non-null [CompletionStage] ONLY when this path never blocks the calling thread;
     * returning `null` (the default) falls back to [getToken].
     *
     * It serves blocking calls too. `sender.sendAsync` starts the token request on the calling thread,
     * never on the call's executor, whose threads may all be waiting for this token: a transport that
     * only blocks finishes the exchange there, and what follows another's response may run on one of
     * its threads. Pass `sendAsync` an executor of your own to run it elsewhere, as a request sent from
     * an event-loop thread needs.
     */
    public fun getTokenAsync(
        request: TokenRequest,
        sender: Sender,
    ): CompletionStage<BearerToken>? = null
}
