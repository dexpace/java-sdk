/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

/**
 * Shared RFC 9110 §5.6 HTTP field-value syntax helpers (`tchar`, `token`, `quoted-string`, and
 * quote-aware splitting).
 *
 * Keeps token validation, quoting/unquoting, and delimiter splitting in one place so every parser
 * and renderer (media types, auth challenges, Digest credentials, Link headers) agrees on the same
 * grammar.
 */
internal object HttpSyntax {
    /** RFC 9110 §5.6.2 `tchar` punctuation (the non-alphanumeric members of the token set). */
    private const val TOKEN_SPECIALS: String = "!#$%&'*+-.^_`|~"

    /**
     * Returns `true` if [value] is a non-empty RFC 9110 §5.6.2 `token` (`1*tchar`).
     */
    @JvmSynthetic
    internal fun isToken(value: String): Boolean = value.isNotEmpty() && value.all(::isTokenChar)

    /**
     * Returns `true` if [c] is an RFC 9110 §5.6.2 `tchar`: an ASCII letter, ASCII digit, or one of
     * `!#$%&'*+-.^_`|~`.
     */
    @JvmSynthetic
    internal fun isTokenChar(c: Char): Boolean =
        c in 'a'..'z' ||
            c in 'A'..'Z' ||
            c in '0'..'9' ||
            c in TOKEN_SPECIALS

    /**
     * Wraps [value] in double quotes, escaping `\` and `"` as quoted-pairs (`\\`, `\"`) per
     * RFC 9110 §5.6.4.
     */
    @JvmSynthetic
    internal fun quote(value: String): String =
        buildString(value.length + 2) {
            append('"')
            for (i in 0 until value.length) {
                val ch = value[i]
                if (ch == '\\' || ch == '"') {
                    append('\\')
                }
                append(ch)
            }
            append('"')
        }

    /**
     * Renders [value] bare when it is a valid RFC 9110 `token`, or as a `quoted-string` via
     * [quote] otherwise (including for an empty string).
     */
    @JvmSynthetic
    internal fun tokenOrQuoted(value: String): String = if (isToken(value)) value else quote(value)

    /**
     * Strips surrounding double quotes from a `quoted-string` and unescapes quoted-pairs (`\x` →
     * `x`) per RFC 9110 §5.6.4. Returns [value] unchanged when it is not wrapped in double quotes.
     */
    @JvmSynthetic
    internal fun unquote(value: String): String {
        if (value.length < 2 || value[0] != '"' || value[value.length - 1] != '"') {
            return value
        }
        val innerEnd = value.length - 1
        return buildString(innerEnd - 1) {
            var i = 1
            while (i < innerEnd) {
                val ch = value[i]
                if (ch == '\\' && i + 1 < innerEnd) {
                    append(value[i + 1])
                    i += 2
                } else {
                    append(ch)
                    i++
                }
            }
        }
    }

    /**
     * Splits [value] on [delimiter], ignoring delimiters inside `"..."` (honouring `\` escapes
     * inside quotes) and, when [skipAngles] is `true`, ignoring delimiters inside `<...>` (for RFC
     * 8288 `Link` headers).
     */
    @JvmSynthetic
    internal fun split(
        value: String,
        delimiter: Char,
        skipAngles: Boolean = false,
    ): List<String> {
        val result = ArrayList<String>()
        val current = StringBuilder()
        var inQuotes = false
        var inAngles = false
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            when {
                inQuotes && ch == '\\' && i + 1 < value.length -> {
                    current.append(ch).append(value[i + 1])
                    i += 2
                    continue
                }
                ch == '"' && !inAngles -> {
                    inQuotes = !inQuotes
                    current.append(ch)
                }
                skipAngles && !inQuotes && ch == '<' -> {
                    inAngles = true
                    current.append(ch)
                }
                skipAngles && !inQuotes && ch == '>' -> {
                    inAngles = false
                    current.append(ch)
                }
                ch == delimiter && !inQuotes && !inAngles -> {
                    result.add(current.toString())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
            i++
        }
        result.add(current.toString())
        return result
    }
}
