/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import java.util.Collections
import java.util.Objects

/**
 * Immutable cache key and scope descriptor handed to [TokenCredential] when fetching a bearer
 * token (SD-57, SD-75, AUTH-43).
 *
 * Compares by value over [scopes] so calls requesting equal scope lists share a single cached
 * token and single-flight fetch.
 *
 * ## Thread-safety and immutability
 * Instances are immutable and safe to share across threads. [scopes] is an unmodifiable view of a
 * defensive copy; mutating the list passed to [of] or downcasting [scopes] cannot alter this
 * instance.
 *
 * @property scopes unmodifiable ordered list of scopes requested for the token.
 */
public class TokenRequest private constructor(
    public val scopes: List<String>,
) {
    /** Value equality over [scopes]. */
    override fun equals(other: Any?): Boolean = this === other || (other is TokenRequest && scopes == other.scopes)

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int = Objects.hash(scopes)

    /** Returns a diagnostic summary listing the requested scope names (never any secret). */
    override fun toString(): String = "TokenRequest(scopes=$scopes)"

    /** Factory methods for [TokenRequest]. */
    public companion object {
        /**
         * Creates a [TokenRequest] holding an unmodifiable defensive copy of [scopes].
         */
        @JvmStatic
        public fun of(scopes: List<String>): TokenRequest =
            TokenRequest(
                if (scopes.isEmpty()) {
                    emptyList()
                } else {
                    Collections.unmodifiableList(ArrayList(scopes))
                },
            )
    }
}
