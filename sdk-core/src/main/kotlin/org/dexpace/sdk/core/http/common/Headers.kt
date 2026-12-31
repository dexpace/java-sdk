/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import org.dexpace.sdk.core.instrumentation.HeaderRedactor
import org.dexpace.sdk.core.internal.immutableList
import org.dexpace.sdk.core.internal.immutableMapValues
import java.util.Locale

// Public API surface — not every accessor/mutator on this class is referenced within this module; SDK consumers may use any.

/**
 * Represents a collection of HTTP headers.
 *
 * Header names are normalised to lower case (via [Locale.US]) at storage time so that
 * lookup, mutation, and equality are all case-insensitive. Insertion order of distinct
 * names is preserved by the backing [LinkedHashMap]. Both a [String]-based API and an
 * [HttpHeaderName]-typed API are exposed — they are equivalent and interoperate freely:
 * a header added under one form is visible to the other.
 *
 * Multi-value semantics: [add] appends to the list of values for a name; [set] replaces
 * the entire list. This matches the HTTP requirement that some headers (`Set-Cookie`,
 * `WWW-Authenticate`, `Via`) may legitimately repeat.
 *
 * [toString] renders only allow-listed diagnostic header values (with URL-valued headers
 * redacted via [org.dexpace.sdk.core.instrumentation.UrlRedactor]); every other header name
 * prints `***` so credentials never leak into logs or diagnostics.
 *
 * ## Thread-safety
 *
 * [Headers] itself is immutable and therefore freely shareable. [Builder] is **not**
 * thread-safe — confine each builder instance to a single thread or guard externally.
 */
@Suppress("unused")
public class Headers private constructor(
    private val headersMap: Map<String, List<String>>,
) {
    /**
     * Returns the first header value for the given name, or null if none.
     *
     * @param name the header name (case-insensitive)
     */
    public fun get(name: String): String? = headersMap[sanitizeName(name)]?.firstOrNull()

    /**
     * Returns the first header value for the given typed name, or null if none.
     */
    public fun get(name: HttpHeaderName): String? = headersMap[name.canonicalName]?.firstOrNull()

    /**
     * Returns all header values for the given name.
     *
     * @param name the header name (case-insensitive)
     * @return an unmodifiable list of header values, or an empty list if none
     */
    public fun values(name: String): List<String> = headersMap[sanitizeName(name)].orEmpty()

    /**
     * Returns all header values for the given typed name.
     */
    public fun values(name: HttpHeaderName): List<String> = headersMap[name.canonicalName].orEmpty()

    /**
     * Returns true if any value is present for the given name.
     */
    public fun contains(name: String): Boolean = headersMap.containsKey(sanitizeName(name))

    /**
     * Returns true if any value is present for the given typed name.
     */
    public fun contains(name: HttpHeaderName): Boolean = headersMap.containsKey(name.canonicalName)

    /**
     * Returns an unmodifiable view of all header names in insertion order.
     */
    public fun names(): Set<String> = headersMap.keys

    /**
     * Returns an unmodifiable view of all header entries in insertion order; both the entry set
     * and each entry's value list refuse mutation.
     */
    public fun entries(): Set<Map.Entry<String, List<String>>> = headersMap.entries

    @JvmSynthetic
    internal fun isEmpty(): Boolean = headersMap.isEmpty()

    /**
     * Re-validates every header value against the strict outbound ASCII grammar so inbound
     * `obs-text` values cannot be smuggled onto an outgoing [org.dexpace.sdk.core.http.request.Request].
     */
    @JvmSynthetic
    internal fun requireOutboundValues() {
        headersMap.forEach { (name, values) ->
            requireValidHeaderValues(name, values)
        }
    }

    /** Returns a new [Builder] initialized with the existing headers. */
    public fun newBuilder(): Builder = Builder(this)

    /** Value equality over normalized header names and ordered per-name value lists. */
    override fun equals(other: Any?): Boolean = this === other || (other is Headers && headersMap == other.headersMap)

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int = headersMap.hashCode()

    /**
     * Renders headers with non-allow-listed values hidden as `***` and URL-valued headers
     * redacted (e.g. `{accept=[application/json], authorization=***}`).
     */
    override fun toString(): String = HeaderRedactor.formatHeaders(this)

    /**
     * Builder for constructing [Headers] instances.
     */
    public class Builder {
        private val headersMap: MutableMap<String, MutableList<String>> = LinkedHashMap()

        /**
         * Creates a new builder
         */
        public constructor()

        /**
         * Creates a new builder initialized with the headers from [headers].
         */
        public constructor(headers: Headers) : this() {
            headers.headersMap.forEach { (key, values) ->
                headersMap[key] = values.toMutableList()
            }
        }

        /**
         * Adds a header with the specified name and value.
         * Multiple headers with the same name are allowed.
         */
        public fun add(
            name: String,
            value: String,
        ): Builder = apply { add(name, listOf(value)) }

        /**
         * Adds all header values for the specified name.
         */
        public fun add(
            name: String,
            values: List<String>,
        ): Builder =
            apply {
                val trimmedName = requireValidHeaderName(name)
                requireValidHeaderValues(trimmedName, values)
                headersMap.computeIfAbsent(canonicalKey(trimmedName)) { mutableListOf() }.addAll(values)
            }

        /**
         * Adds an inbound (already-received) header, permitting non-ASCII (obs-text) bytes in
         * [value] that the strict outbound [add] grammar rejects.
         *
         * A transport uses this when copying a *response*'s headers into the model. RFC 9110 allows
         * obs-text (`0x80`+) in a field-value — a server legitimately puts non-ASCII bytes in values
         * such as a `Content-Disposition` filename — and both reference transports surface such
         * values on read, so validating them with the outbound grammar would silently drop
         * legitimate response headers. The name is validated strictly without trimming (RFC 9110
         * §5.1 forbids surrounding whitespace on a wire field-name, and control/non-ASCII bytes are
         * rejected); in the value, only the ASCII restriction is relaxed — control characters are
         * still rejected.
         *
         * @param name the header name (must not be empty or have surrounding whitespace)
         * @param value the header value, which may contain non-ASCII bytes
         * @throws IllegalArgumentException if [name] is empty, has surrounding whitespace, or
         *   contains a control/non-ASCII byte, or if [value] contains a prohibited control character
         */
        public fun addInbound(
            name: String,
            value: String,
        ): Builder =
            apply {
                val validatedName = requireValidInboundHeaderName(name)
                requireValidInboundHeaderValue(validatedName, value)
                headersMap.computeIfAbsent(canonicalKey(validatedName)) { mutableListOf() }.add(value)
            }

        /**
         * Adds a header with the specified typed name and value.
         */
        public fun add(
            name: HttpHeaderName,
            value: String,
        ): Builder = apply { add(name, listOf(value)) }

        /**
         * Adds all header values for the specified typed name.
         */
        public fun add(
            name: HttpHeaderName,
            values: List<String>,
        ): Builder =
            apply {
                requireValidHeaderValues(name.canonicalName, values)
                headersMap.computeIfAbsent(name.canonicalName) { mutableListOf() }.addAll(values)
            }

        /**
         * Sets the header with the specified name to the single value provided.
         * If headers with this name already exist, they are removed. Passing a `null`
         * [value] removes the header entirely (Azure / OkHttp semantics).
         */
        public fun set(
            name: String,
            value: String?,
        ): Builder =
            apply {
                if (value == null) {
                    remove(name)
                } else {
                    set(name, listOf(value))
                }
            }

        /**
         * Sets the header with the specified name to the values list provided.
         * If headers with this name already exist, they are removed.
         */
        public fun set(
            name: String,
            values: List<String>,
        ): Builder =
            apply {
                val trimmedName = requireValidHeaderName(name)
                requireValidHeaderValues(trimmedName, values)
                headersMap[canonicalKey(trimmedName)] = values.toMutableList()
            }

        /**
         * Sets the header with the specified typed name to the single value provided.
         * Passing `null` removes the header.
         */
        public fun set(
            name: HttpHeaderName,
            value: String?,
        ): Builder =
            apply {
                if (value == null) {
                    remove(name)
                } else {
                    set(name, listOf(value))
                }
            }

        /**
         * Sets the header with the specified typed name to the values list provided.
         */
        public fun set(
            name: HttpHeaderName,
            values: List<String>,
        ): Builder =
            apply {
                requireValidHeaderValues(name.canonicalName, values)
                headersMap[name.canonicalName] = values.toMutableList()
            }

        /**
         * Removes any header with the specified name.
         */
        public fun remove(name: String): Builder =
            apply {
                headersMap.remove(sanitizeName(name))
            }

        /**
         * Removes any header with the specified typed name.
         */
        public fun remove(name: HttpHeaderName): Builder =
            apply {
                headersMap.remove(name.canonicalName)
            }

        /**
         * Merges all entries from [headers] into this builder, appending values for any
         * names that already exist.
         */
        public fun addAll(headers: Headers): Builder =
            apply {
                // Read the backing map directly (as the copy constructor above does) rather
                // than entries(), whose defensively-copied snapshot would be discarded after
                // this single iteration. Keys are already canonical, so merging is unchanged.
                headers.headersMap.forEach { (key, values) ->
                    headersMap.computeIfAbsent(key) { mutableListOf() }.addAll(values)
                }
            }

        /** Builds an immutable [Headers] instance. */
        public fun build(): Headers {
            if (headersMap.isEmpty()) return EMPTY
            // Deep, defensive copy: each value list and the enclosing map are unmodifiable so
            // later builder mutations or downcast caller mutations cannot reach the built instance.
            return Headers(immutableMapValues(headersMap, ::immutableList))
        }
    }

    public companion object {
        // Follows the deeply-immutable-constant naming used by RequestOptions.EMPTY; see #590.

        /** Empty [Headers] singleton. */
        @JvmField
        public val EMPTY: Headers = Headers(emptyMap())

        /** Returns an empty builder. */
        @JvmStatic
        public fun builder(): Builder = Builder()

        /**
         * Normalises a raw, caller-supplied header name to its canonical (lower-case, trimmed)
         * storage key. Used by the accessors and `remove`, which receive untrimmed input.
         * `Locale.US` is used deliberately — HTTP header names are ASCII-only per RFC 7230,
         * so locale-sensitive folding (Turkish `i`, etc.) would be incorrect here.
         */
        private fun sanitizeName(value: String): String = value.lowercase(Locale.US).trim()

        /**
         * Canonical storage key for a name that was already trimmed and validated by
         * [requireValidHeaderName]. Only case-folding is needed — re-trimming (as [sanitizeName]
         * does for raw input) would be redundant. `Locale.US` per [sanitizeName]'s rationale.
         */
        private fun canonicalKey(validatedName: String): String = validatedName.lowercase(Locale.US)
    }
}
