/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

/**
 * Identity-keyed typed key for per-call attributes carried on [RequestOptions] and
 * `Chain` attribute scopes.
 *
 * Two keys constructed with the same [name] are distinct: equality and hashing are by object
 * identity so independent plugins choosing the same display name never collide. Values read
 * through a key are checked against [type] with `type.cast`.
 *
 * ## Thread-safety
 * Instances are immutable and safe to share as static constants across threads.
 *
 * @param T the non-null value type associated with this key.
 * @property name non-blank diagnostic name for this key.
 * @property type runtime class token used to validate values on read.
 */
public class AttributeKey<T : Any> private constructor(
    public val name: String,
    public val type: Class<T>,
) {
    /** Returns a diagnostic description of this key without exposing any stored value. */
    override fun toString(): String = "AttributeKey($name, ${type.simpleName})"

    public companion object {
        /**
         * Creates a new distinct [AttributeKey] with the given [name] and [type].
         *
         * @throws IllegalArgumentException if [name] is blank.
         */
        @JvmStatic
        public fun <T : Any> of(
            name: String,
            type: Class<T>,
        ): AttributeKey<T> {
            require(name.isNotBlank()) { "AttributeKey name must not be blank" }
            return AttributeKey(name, type)
        }
    }
}
