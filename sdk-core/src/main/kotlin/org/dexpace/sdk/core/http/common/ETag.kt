/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

/**
 * Typed value for the HTTP `ETag`, `If-Match`, and `If-None-Match` headers (RFC 7232).
 *
 * Three flavours:
 * - **Strong**: `"opaque"` — produced by [strong]; matches only byte-identical entities.
 * - **Weak**: `W/"opaque"` — produced by [weak]; matches semantically-equivalent entities.
 * - **Any**: `*` — the [ANY] singleton; matches any entity.
 *
 * The opaque value is exposed unquoted via [opaqueTag]; the raw header form is exposed via
 * [toHeaderValue]. Round-trips with [parse] preserve the textual form exactly.
 *
 * A plain immutable final class (not a `value class`): the factories and accessors are
 * header helpers where the boxing an inline class would avoid is irrelevant, and keeping
 * it a plain class gives every factory and accessor a clean, unmangled JVM name so the
 * whole conditional-request surface is reachable from Java.
 */
public class ETag private constructor(private val raw: String) {
    /** Returns the raw header form, e.g. `"\"foo\""`, `W/"foo"`, or `*`. */
    public fun toHeaderValue(): String = raw

    override fun toString(): String = raw

    /** Value equality over the raw header form. */
    override fun equals(other: Any?): Boolean = this === other || (other is ETag && other.raw == raw)

    override fun hashCode(): Int = raw.hashCode()

    /** `true` when this is a weak validator (`W/"opaque"`). */
    public val isWeak: Boolean get() = raw.startsWith("W/")

    /** `true` when this is a strong validator (`"opaque"` with no `W/` prefix and not `*`). */
    public val isStrong: Boolean get() = !isWeak && raw != "*"

    /** `true` when this is the [ANY] singleton (`*`). */
    public val isAny: Boolean get() = raw == "*"

    /** The opaque (unquoted) tag value, or `"*"` for [ANY]. */
    public val opaqueTag: String
        get() = if (isAny) "*" else raw.removePrefix("W/").trim('"')

    public companion object {
        /**
         * Matches any entity: `If-Match: *` / `If-None-Match: *`.
         *
         * Exposed as a `@JvmField` static field, so Java callers see `ETag.ANY` (a field)
         * and Kotlin callers see `ETag.ANY`.
         */
        @JvmField
        public val ANY: ETag = ETag("*")

        /**
         * Strong validator: `"opaque"`. The supplied [opaque] value is quote-wrapped. An empty
         * [opaque] (producing `""`) is permitted per RFC 9110 §8.8.3.
         *
         * @throws IllegalArgumentException if [opaque] contains a character outside ASCII `etagc`
         *   (`%x21 / %x23-7E`) — a literal double-quote, space, control character, `DEL`, or
         *   non-ASCII character.
         */
        @JvmStatic
        public fun strong(opaque: String): ETag = fromOpaque(opaque, weak = false)

        /**
         * Weak validator: `W/"opaque"`. Empty [opaque] (producing `W/""`) is permitted per
         * RFC 9110 §8.8.3.
         *
         * @throws IllegalArgumentException if [opaque] contains a character outside ASCII `etagc`
         *   (`%x21 / %x23-7E`) — a literal double-quote, space, control character, `DEL`, or
         *   non-ASCII character.
         */
        @JvmStatic
        public fun weak(opaque: String): ETag = fromOpaque(opaque, weak = true)

        /**
         * Parses a raw header form. Returns [ANY] for `*`, `null` for blank or missing
         * input.
         *
         * Validates the opaque tag against the same ASCII `etagc` rule as [strong] and [weak] so
         * no parsed tag can carry control characters, double-quotes, whitespace, or non-ASCII
         * characters into an `If-Match` / `If-None-Match` header.
         *
         * @throws IllegalArgumentException if [raw] is non-blank and does not match a
         *   recognised ETag form or contains a character outside ASCII `etagc`.
         */
        @JvmStatic
        public fun parse(raw: String?): ETag? {
            val trimmed = raw?.trim() ?: return null
            if (trimmed.isEmpty()) return null
            if (trimmed == "*") return ANY
            return when {
                trimmed.length >= WEAK_FORM_MIN_LEN &&
                    trimmed.startsWith("W/\"") &&
                    trimmed.endsWith("\"") ->
                    fromOpaque(trimmed.substring(WEAK_PREFIX_LEN, trimmed.length - 1), weak = true)
                trimmed.length >= 2 &&
                    trimmed.startsWith("\"") &&
                    trimmed.endsWith("\"") ->
                    fromOpaque(trimmed.substring(1, trimmed.length - 1), weak = false)
                else -> throw IllegalArgumentException("malformed ETag: $raw")
            }
        }

        /**
         * Shared construction path for [strong], [weak], and [parse]: validates that [opaque]
         * contains only ASCII `etagc` characters (`%x21 / %x23-7E`), then quote-wraps it (prefixed
         * with `W/` when [weak]). Rejecting illegal characters here keeps a raw double-quote,
         * whitespace, control character, `DEL`, or non-ASCII byte from breaking out of the quoted
         * entity-tag or failing outbound header validation.
         */
        private fun fromOpaque(
            opaque: String,
            weak: Boolean,
        ): ETag {
            require(opaque.all(::isEtagChar)) {
                "opaque must contain only ASCII RFC 9110 etagc characters " +
                    "(no double-quote, whitespace, control characters, DEL, or non-ASCII)"
            }
            val quoted = "\"$opaque\""
            return ETag(if (weak) "W/$quoted" else quoted)
        }

        /**
         * True when [ch] is an ASCII RFC 9110 §8.8.3 `etagc` character: `%x21 / %x23-7E`.
         * Excludes the double-quote (`%x22`), controls and space (below `%x21`), `DEL` (`%x7F`),
         * and non-ASCII characters (`>= %x80`) so every ETag is legal in outbound headers.
         */
        private fun isEtagChar(ch: Char): Boolean {
            val code = ch.code
            return code in ETAGC_PRINTABLE_LOW..ETAGC_PRINTABLE_HIGH && code != DOUBLE_QUOTE
        }

        // Length of `W/"` prefix before the opaque tag of a weak ETag.
        private const val WEAK_PREFIX_LEN = 3

        // Minimum length for a weak-form ETag: `W/""` is 4 chars (`W/"` + closing `"`).
        private const val WEAK_FORM_MIN_LEN = 4

        /** First printable ASCII byte allowed in RFC 9110 §8.8.3 `etagc` (`!`). */
        private const val ETAGC_PRINTABLE_LOW: Int = 0x21

        /** The double-quote (`"`) — excluded from `etagc` so it cannot close the entity-tag. */
        private const val DOUBLE_QUOTE: Int = 0x22

        /** Last printable ASCII byte allowed in `etagc` (`~`); `DEL` (`0x7F`) sits just above it. */
        private const val ETAGC_PRINTABLE_HIGH: Int = 0x7E
    }
}
