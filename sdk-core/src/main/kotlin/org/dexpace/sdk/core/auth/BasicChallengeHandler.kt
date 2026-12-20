/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.http.request.Method
import java.net.URI

/**
 * RFC 7617 `Basic` authentication handler.
 *
 * Encodes the credential pair once at construction (`Basic base64(username:password)`)
 * and returns it verbatim on every matching challenge. No per-call allocation.
 *
 * Thread-safety: immutable after construction.
 *
 * Security: `Basic` transmits the password in a trivially reversible form. Use only
 * over HTTPS or trusted-network tunnels.
 *
 * @throws IllegalArgumentException if [username] or [password] is empty, or [username] contains
 *   `:`, which RFC 7617 section 2 makes invalid.
 */
public class BasicChallengeHandler(username: String, password: String) : ChallengeHandler {
    private val authHeaderValue: String

    init {
        // Non-empty, not non-blank: RFC 7617 permits whitespace-only credentials, where
        // DigestChallengeHandler's isNotBlank follows RFC 7616. basicCredential also refuses a
        // username holding ':' (RFC 7617 section 2).
        authHeaderValue = basicCredential("username", username, password)
    }

    override fun canHandle(challenges: List<AuthenticateChallenge>): Boolean =
        challenges.any { it.scheme.equals("Basic", ignoreCase = true) }

    override fun handleChallenges(
        method: Method,
        uri: URI,
        challenges: List<AuthenticateChallenge>,
        isProxy: Boolean,
    ): AuthorizationHeader? {
        if (!canHandle(challenges)) return null
        val headerName = if (isProxy) "Proxy-Authorization" else "Authorization"
        return AuthorizationHeader(headerName, authHeaderValue)
    }
}
