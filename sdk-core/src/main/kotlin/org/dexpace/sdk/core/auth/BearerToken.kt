/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import java.time.Duration
import java.time.Instant
import java.util.Objects

/**
 * OAuth-style access token + optional expiry.
 *
 * A null [expiresAt] models a long-lived token that never expires ([HttpBearerAuthenticator] does
 * not refresh it, but replaces it after a `401` with a `Bearer` challenge). When [expiresAt] is
 * non-null, callers can pre-emptively refresh by passing a `marginBefore` to [isExpiredAt] — useful
 * for avoiding mid-flight expiries during long requests.
 *
 * Value semantics ([equals]/[hashCode]) compare [token] and [expiresAt], while [toString]
 * redacts [token].
 *
 * @property token the bearer token string; must not be blank.
 * @property expiresAt the instant the token becomes invalid, or null for a non-expiring token.
 * @throws IllegalArgumentException if [token] is blank.
 */
public class BearerToken(
    public val token: String,
    public val expiresAt: Instant?,
) {
    init {
        require(token.isNotBlank()) { "token must not be blank" }
    }

    /**
     * Returns true if this token is expired at [now] plus the optional [marginBefore]
     * grace window. A non-expiring token (one with `expiresAt == null`) is never expired.
     *
     * The grace window is *additive*: `isExpiredAt(now, 30s)` returns true 30 seconds
     * before the actual expiry — use it to pro-actively refresh.
     *
     * @param now the reference instant; usually `clock.now()`.
     * @param marginBefore extra time treated as "already expired"; defaults to zero.
     */
    @JvmOverloads
    public fun isExpiredAt(
        now: Instant,
        marginBefore: Duration = Duration.ZERO,
    ): Boolean = expiresAt != null && now.plus(marginBefore).isAfter(expiresAt)

    /** Value equality on [token] and [expiresAt]. */
    override fun equals(other: Any?): Boolean =
        this === other || (other is BearerToken && token == other.token && expiresAt == other.expiresAt)

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int = Objects.hash(token, expiresAt)

    /**
     * Redacts the secret token so any log line, exception message, or debugger that stringifies
     * a token emits `token=***` instead of the clear-text secret. Value [equals]/[hashCode] are
     * unaffected.
     */
    override fun toString(): String = "BearerToken(token=***, expiresAt=$expiresAt)"
}
