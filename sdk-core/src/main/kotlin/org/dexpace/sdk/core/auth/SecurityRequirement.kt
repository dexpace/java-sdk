/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import java.util.Collections
import java.util.Objects
import org.dexpace.sdk.core.Builder as SdkBuilder

/**
 * OpenAPI-style authentication requirement expressed as an ordered list of alternatives (OR),
 * where each alternative is a map of required security scheme names to their OAuth/operation
 * scopes (AND).
 *
 * An empty alternative map (`{}`) denotes anonymous access and is always satisfiable. Use
 * [ANONYMOUS] for an explicitly unauthenticated call, [of] for a single-scheme requirement,
 * [or] to combine alternatives in preference order, or [builder] for multi-scheme (AND)
 * alternatives.
 *
 * ## Thread-safety
 * Instances are immutable and safe to share across threads. All maps and scope lists inside
 * [alternatives] are unmodifiable defensive copies.
 *
 * @property alternatives ordered list of security alternatives; the Auth plugin picks the first
 *   alternative whose schemes are all registered.
 */
public class SecurityRequirement private constructor(
    public val alternatives: List<Map<String, List<String>>>,
) {
    /**
     * Returns a new [SecurityRequirement] containing this requirement's alternatives followed by
     * [other]'s alternatives.
     */
    public fun or(other: SecurityRequirement): SecurityRequirement =
        SecurityRequirement(Collections.unmodifiableList(alternatives + other.alternatives))

    /** Returns a new [Builder] prefilled with this requirement's alternatives. */
    public fun newBuilder(): Builder = Builder.from(this)

    /** Value equality over [alternatives]. */
    override fun equals(other: Any?): Boolean =
        this === other || (other is SecurityRequirement && alternatives == other.alternatives)

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int = Objects.hash(alternatives)

    /** Returns a diagnostic summary listing alternative scheme names and scopes. */
    override fun toString(): String = "SecurityRequirement(alternatives=$alternatives)"

    /**
     * Mutable builder for [SecurityRequirement]. Construct via [SecurityRequirement.builder] or
     * [SecurityRequirement.newBuilder].
     */
    public class Builder private constructor() : SdkBuilder<SecurityRequirement> {
        private val alternatives: MutableList<Map<String, List<String>>> = mutableListOf()

        private constructor(source: SecurityRequirement) : this() {
            alternatives.addAll(source.alternatives)
        }

        /**
         * Appends one alternative (AND-group of security schemes and their required scopes).
         * An empty map represents an anonymous alternative.
         *
         * @throws IllegalArgumentException if any scheme name in [schemes] is blank.
         */
        public fun alternative(schemes: Map<String, List<String>>): Builder =
            apply {
                if (schemes.isEmpty()) {
                    alternatives.add(emptyMap())
                } else {
                    val copy = LinkedHashMap<String, List<String>>(schemes.size)
                    for ((scheme, scopes) in schemes) {
                        require(scheme.isNotBlank()) { "Security scheme name must not be blank" }
                        copy[scheme] =
                            if (scopes.isEmpty()) {
                                emptyList()
                            } else {
                                Collections.unmodifiableList(ArrayList(scopes))
                            }
                    }
                    alternatives.add(Collections.unmodifiableMap(copy))
                }
            }

        /** Builds an immutable [SecurityRequirement] from the configured alternatives. */
        override fun build(): SecurityRequirement =
            SecurityRequirement(
                if (alternatives.isEmpty()) {
                    emptyList()
                } else {
                    Collections.unmodifiableList(ArrayList(alternatives))
                },
            )

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: SecurityRequirement): Builder = Builder(source)
        }
    }

    public companion object {
        /** Explicit anonymous security requirement (one empty alternative, always satisfiable). */
        @JvmField
        public val ANONYMOUS: SecurityRequirement =
            SecurityRequirement(Collections.singletonList(emptyMap()))

        /**
         * Creates a single-alternative [SecurityRequirement] requiring [scheme] with the optional
         * [scopes].
         *
         * @throws IllegalArgumentException if [scheme] is blank.
         */
        @JvmStatic
        public fun of(
            scheme: String,
            vararg scopes: String,
        ): SecurityRequirement {
            require(scheme.isNotBlank()) { "Security scheme name must not be blank" }
            val scopeList =
                if (scopes.isEmpty()) {
                    emptyList()
                } else {
                    Collections.unmodifiableList(scopes.toList())
                }
            return SecurityRequirement(
                Collections.singletonList(Collections.singletonMap(scheme, scopeList)),
            )
        }

        /** Returns a fresh empty [Builder]. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()
    }
}
