/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.immutableList
import org.dexpace.sdk.core.internal.immutableSet
import java.util.AbstractMap.SimpleImmutableEntry

// Public API surface — not every accessor/mutator on this class is referenced within this module; SDK consumers may use any.

/**
 * Immutable, ordered, multi-valued model of a URL query string (or URL-encoded form fields).
 *
 * Stored as an ordered list of `(name, value)` pairs so interleaved repeated names such as
 * `a=1&b=2&a=3` preserve their exact wire order through [parse], [entries], and [encode]:
 *
 * 1. **Names are case-sensitive.** Unlike header field names, query-parameter names are
 *    opaque to HTTP and case-sensitive by convention (`?page=1` and `?Page=1` are distinct
 *    parameters), so no normalisation is applied.
 * 2. **Values may be empty or value-less.** `?flag` (a name with no `=`) and `?flag=` (a
 *    name with an empty value) both occur in the wild; the former is modelled as an empty
 *    string value.
 * 3. **Equality is order-sensitive.** Two [QueryParams] are equal only if they carry the
 *    same `(name, value)` pairs in the same order — i.e. equality agrees with [encode].
 *
 * [toString] redacts every value whose name is not allow-listed by [UrlRedactor] (printing
 * `***` instead) so credentials or form secrets such as `client_secret` never leak into logs.
 *
 * ## Role: building queries, not editing URLs
 *
 * [QueryParams] is an *origination* model — it builds a query string from decoded
 * names/values (e.g. projecting an operation's inputs into a request). It is **not** a
 * fidelity-preserving editor of an existing URL: [encode] re-renders every parameter in
 * canonical form, so round-tripping an arbitrary URL through [parse] then [encode] may
 * change the wire form of untouched parameters (`?flag` → `flag=`, reserved characters
 * percent-encoded). Code that must edit one parameter of an existing URL while leaving the
 * rest byte-for-byte (e.g. pagination's rebuilder) should splice the raw query instead.
 *
 * ## External vs encoded form
 *
 * The model stores **decoded** names and values. [encode] renders the query string with
 * RFC 3986 percent-encoding (space → `%20`, literal `+` → `%2B`) via [PercentEncoding];
 * [parse] is its inverse. Round-tripping `parse(encode(...))` preserves names, values, and
 * order. A query rendered as an `application/x-www-form-urlencoded` *body* is a separate
 * concern (it uses `+` for spaces) and is not what [encode] produces.
 *
 * ## Thread-safety
 *
 * [QueryParams] itself is immutable and therefore freely shareable. [Builder] is **not**
 * thread-safe — confine each builder instance to a single thread or guard externally.
 */
@Suppress("unused", "TooManyFunctions")
public class QueryParams private constructor(
    private val params: List<Map.Entry<String, String>>,
) {
    /**
     * Returns the first value for the given parameter name, or `null` if the name is absent.
     *
     * A value-less parameter (`?flag`) reports `""` here, which is distinct from `null`
     * (absent). Use [contains] to disambiguate "present but empty" from "absent".
     */
    public fun get(name: String): String? = params.firstOrNull { it.key == name }?.value

    /**
     * Returns an unmodifiable list of all values for the given parameter name in appearance order,
     * or an empty list if the name is absent.
     */
    public fun values(name: String): List<String> {
        var matched: MutableList<String>? = null
        for (entry in params) {
            if (entry.key == name) {
                val list = matched ?: ArrayList<String>().also { matched = it }
                list.add(entry.value)
            }
        }
        return if (matched == null) emptyList() else immutableList(matched)
    }

    /**
     * Returns `true` if any value is present for the given parameter name.
     */
    public fun contains(name: String): Boolean = params.any { it.key == name }

    /**
     * Returns an unmodifiable set of all distinct parameter names in first-seen order.
     */
    public fun names(): Set<String> {
        if (params.isEmpty()) return emptySet()
        val seen = LinkedHashSet<String>(params.size)
        for (entry in params) {
            seen.add(entry.key)
        }
        return immutableSet(seen)
    }

    /**
     * Returns an unmodifiable ordered list of all `(name, value)` pairs; both the list and every
     * [Map.Entry] refuse mutation.
     */
    public fun entries(): List<Map.Entry<String, String>> = params

    /**
     * Returns `true` if no parameters are present.
     */
    public fun isEmpty(): Boolean = params.isEmpty()

    /**
     * Returns the total number of `(name, value)` pairs (not the number of distinct names).
     *
     * `?a=1&b=2&a=3` reports `3`.
     */
    public fun size(): Int = params.size

    /**
     * Renders this query string with RFC 3986 percent-encoding (space → `%20`, literal `+`
     * → `%2B`), via [PercentEncoding]. Exact pair order is preserved, including interleaved
     * repeated names (`a=1&b=2&a=3`). Returns an empty string when there are no parameters.
     *
     * The leading `?` is **not** included — callers splice it in when assembling a URL.
     */
    public fun encode(): String {
        if (params.isEmpty()) return ""
        return buildString {
            for (i in params.indices) {
                if (i > 0) append('&')
                val entry = params[i]
                append(PercentEncoding.encodeComponent(entry.key))
                    .append('=')
                    .append(PercentEncoding.encodeComponent(entry.value))
            }
        }
    }

    /**
     * Returns a new [Builder] initialised with these parameters.
     */
    public fun newBuilder(): Builder = Builder(this)

    /**
     * Renders parameters with values shown only for names allow-listed by [UrlRedactor] (and
     * carrying no `;`); every other value prints `***` (e.g. `{page=***, api-version=2}`).
     */
    override fun toString(): String {
        if (params.isEmpty()) return "{}"
        return buildString {
            append('{')
            for (i in params.indices) {
                if (i > 0) append(", ")
                val entry = params[i]
                append(entry.key).append('=').append(UrlRedactor.redactQueryValue(entry.key, entry.value))
            }
            append('}')
        }
    }

    /**
     * Value equality over `(name, value)` pairs **in order**. Two instances are equal iff they
     * carry the same pairs in the same order (and therefore [encode] identically).
     */
    override fun equals(other: Any?): Boolean = this === other || (other is QueryParams && params == other.params)

    override fun hashCode(): Int = params.hashCode()

    /**
     * Builder for constructing [QueryParams] instances. Mutators return `this` so calls can
     * be chained.
     */
    @Suppress("TooManyFunctions")
    public class Builder {
        private val params: MutableList<Map.Entry<String, String>> = ArrayList()

        /** Creates an empty builder. */
        public constructor()

        /** Creates a builder pre-filled with the parameters from [params]. */
        public constructor(params: QueryParams) : this() {
            this.params.addAll(params.params)
        }

        /**
         * Appends a single `(name, value)` pair. Repeated calls accumulate in order, preserving
         * interleaving with other names (`?a=1&b=2&a=3`). A `null` [value] is stored as the empty
         * string, modelling a value-less parameter (`?flag`).
         */
        public fun add(
            name: String,
            value: String?,
        ): Builder = apply { params.add(SimpleImmutableEntry(name, value ?: "")) }

        /**
         * Appends all [values] under [name] in order. Existing entries are kept.
         */
        public fun add(
            name: String,
            values: List<String>,
        ): Builder =
            apply {
                for (value in values) {
                    params.add(SimpleImmutableEntry(name, value))
                }
            }

        /**
         * Replaces [name] at its first occurrence with the single [value] and drops any later
         * occurrences (or appends at the end if absent). A `null` [value] removes all occurrences
         * of [name] (matching [Headers.Builder.set]).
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
         * Replaces [name] at its first occurrence with [values] and drops any later occurrences
         * (or appends at the end if absent). An empty [values] list removes all occurrences of
         * [name].
         */
        public fun set(
            name: String,
            values: List<String>,
        ): Builder =
            apply {
                val firstIndex = params.indexOfFirst { it.key == name }
                if (values.isEmpty()) {
                    if (firstIndex >= 0) {
                        params.removeAll { it.key == name }
                    }
                } else if (firstIndex < 0) {
                    for (value in values) {
                        params.add(SimpleImmutableEntry(name, value))
                    }
                } else {
                    params.removeAll { it.key == name }
                    val replacements = ArrayList<Map.Entry<String, String>>(values.size)
                    for (value in values) {
                        replacements.add(SimpleImmutableEntry(name, value))
                    }
                    params.addAll(firstIndex, replacements)
                }
            }

        /**
         * Removes all occurrences of [name]. A no-op if the name is absent.
         */
        public fun remove(name: String): Builder = apply { params.removeAll { it.key == name } }

        /**
         * Appends every `(name, value)` pair from [params] into this builder in order.
         */
        public fun addAll(params: QueryParams): Builder = apply { this.params.addAll(params.params) }

        /** Builds an immutable [QueryParams] from the builder's current state. */
        public fun build(): QueryParams = if (params.isEmpty()) EMPTY else QueryParams(immutableList(params))
    }

    public companion object {
        /** Returns an empty builder. */
        @JvmStatic
        public fun builder(): Builder = Builder()

        // Follows the deeply-immutable-constant naming used by RequestOptions.EMPTY; see #590.

        /** Empty [QueryParams] singleton. */
        @JvmField
        public val EMPTY: QueryParams = QueryParams(emptyList())

        /**
         * Parses a raw query string (the part after `?`, without the leading `?`) into a
         * [QueryParams], decoding names and values with RFC 3986 semantics (space `%20`,
         * literal `+`) via [PercentEncoding].
         *
         * - A `null` or blank input yields [EMPTY].
         * - A leading `?` is tolerated and stripped.
         * - Exact pair order is preserved, including interleaved repeated names (`a=1&b=2&a=3`).
         * - `flag` (no `=`) becomes `flag` → `""`; `flag=` becomes `flag` → `""`.
         * - Empty segments (a stray `&`) are skipped.
         * - Malformed percent-encoding falls back to the raw text rather than throwing.
         */
        @JvmStatic
        public fun parse(query: String?): QueryParams {
            if (query.isNullOrBlank()) return EMPTY
            val raw = query.removePrefix("?")
            if (raw.isEmpty()) return EMPTY
            val builder = Builder()
            for (segment in raw.split('&')) {
                if (segment.isEmpty()) continue
                val eq = segment.indexOf('=')
                if (eq < 0) {
                    builder.add(PercentEncoding.decodeComponent(segment), "")
                } else {
                    val name = PercentEncoding.decodeComponent(segment.substring(0, eq))
                    val value = PercentEncoding.decodeComponent(segment.substring(eq + 1))
                    builder.add(name, value)
                }
            }
            return builder.build()
        }
    }
}
