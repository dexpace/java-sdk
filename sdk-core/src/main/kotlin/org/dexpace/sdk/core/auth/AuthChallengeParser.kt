/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.HttpSyntax
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.immutableList
import java.util.Locale

/**
 * Parses RFC 9110 §11.2 `WWW-Authenticate` / `Proxy-Authenticate` header values.
 *
 * Grammar (RFC 9110 §11.2):
 * ```
 * challenge   = auth-scheme [ 1*SP ( token68 / #auth-param ) ]
 * auth-param  = token BWS "=" BWS ( token / quoted-string )
 * token68     = 1*( ALPHA / DIGIT / "-" / "." / "_" / "~" / "+" / "/" ) *"="
 * ```
 *
 * Multiple challenges may appear in one header separated by commas, and empty list elements are
 * ignored both between challenges and within a challenge's `#auth-param` list. Quoted-string
 * values may contain commas and `=` characters, which must NOT be treated as delimiters. Escape
 * sequences (`\"`, `\\`) inside quoted strings are unescaped on read; surrounding quotes are
 * stripped from the stored value.
 *
 * Malformed challenges are skipped — the parser does not throw on bad input.
 */
public object AuthChallengeParser {
    /**
     * Parses [header] and returns an unmodifiable list of challenges it contains. Returns an
     * empty list for blank input or input that contains no recognisable scheme.
     *
     * Both scheme and parameter names are normalised to lower case (US locale);
     * values are stored verbatim with quoting and escaping removed.
     */
    @JvmStatic
    public fun parse(header: String): List<AuthChallenge> {
        if (header.isBlank()) return emptyList()
        val cursor = Cursor(header)
        val out = ArrayList<AuthChallenge>(2)
        while (true) {
            cursor.skipOwsAndCommas()
            if (!cursor.hasMore()) return immutableList(out)
            // A malformed challenge yields null after parseChallenge recovered past it; skip it.
            parseChallenge(cursor)?.let(out::add)
        }
    }

    /**
     * Parses one challenge starting at the cursor. Advances the cursor past the
     * challenge (and any trailing whitespace/commas). Returns null and recovers to
     * the next top-level comma on malformed input.
     *
     * Per-challenge parser: each guard branch (no scheme, bare-scheme challenge,
     * token68 challenge, malformed first param, malformed continuation param) is a
     * distinct recovery path. Combining would force a sentinel result and obscure the
     * per-mode recovery.
     */
    @Suppress("ReturnCount")
    private fun parseChallenge(cursor: Cursor): AuthChallenge? {
        val rawScheme =
            cursor.readToken() ?: run {
                cursor.recoverToNextChallenge()
                return null
            }
        // Normalise the scheme to lower case so callers can compare with a simple
        // `==` (matches the same treatment we give to parameter names below).
        val scheme = rawScheme.lowercase(Locale.US)
        cursor.skipOws()

        if (!cursor.hasMore()) {
            return AuthChallenge(scheme, emptyMap())
        }

        val params = LinkedHashMap<String, String>()
        if (cursor.peek() != ',') {
            val first =
                parseAuthParamOrToken68(cursor) ?: run {
                    cursor.recoverToNextChallenge()
                    return null
                }
            params[first.name] = first.value
            if (first.isToken68) {
                cursor.skipOws()
                if (cursor.hasMore() && cursor.peek() != ',') {
                    cursor.recoverToNextChallenge()
                }
                return AuthChallenge(scheme, params)
            }
        }

        parseContinuationParams(cursor, params)
        return AuthChallenge(scheme, params)
    }

    /**
     * Parses subsequent `auth-param` entries (or the first param after empty list elements such
     * as `Digest , realm="x"`). Empty list elements inside `#auth-param` are skipped, and after a
     * comma `token BWS "="` always belongs to the current challenge; any other token rewinds so
     * the outer loop can parse the next challenge's scheme.
     */
    @Suppress("LoopWithTooManyJumpStatements")
    private fun parseContinuationParams(
        cursor: Cursor,
        params: MutableMap<String, String>,
    ) {
        while (true) {
            cursor.skipOws()
            if (!cursor.hasMore()) break
            if (cursor.peek() != ',') {
                // After a valid auth-param the grammar only permits a comma (another param or the
                // next challenge) or end-of-input. Skip any stray trailing token to the next
                // top-level comma so it is not misread as a phantom second challenge's scheme,
                // preserving the params already parsed.
                cursor.recoverToNextChallenge()
                break
            }
            val saved = cursor.position
            cursor.skipOwsAndCommas()
            if (!cursor.hasMore()) break

            val nextToken = cursor.readToken()
            if (nextToken == null) {
                cursor.position = saved
                break
            }
            cursor.skipOws()
            if (cursor.hasMore() && cursor.peek() == '=') {
                cursor.advance()
                cursor.skipOws()
                val value = cursor.readTokenOrQuotedString() ?: break
                params[nextToken.lowercase(Locale.US)] = value
            } else {
                // The token we just consumed is actually the next challenge's
                // scheme — rewind so the outer loop can pick it up.
                cursor.position = saved
                break
            }
        }
    }

    /**
     * Parses either an `auth-param` (`token BWS "=" BWS (token / quoted-string)`) or, failing
     * that, treats the input as a `token68` value stored under the synthetic key `"token68"`.
     * Returns null on unrecoverable malformation.
     */
    @Suppress("ReturnCount")
    private fun parseAuthParamOrToken68(cursor: Cursor): ParsedFirst? {
        val saved = cursor.position

        fun rewindAsToken68(): ParsedFirst? {
            cursor.position = saved
            val token68 = cursor.readToken68() ?: return null
            return ParsedFirst("token68", token68, isToken68 = true)
        }

        // A token68 may begin with `/`, which is not a `tchar`, so try token68 before giving up.
        val name = cursor.readToken() ?: return rewindAsToken68()
        cursor.skipOws()
        if (!cursor.hasMore() || cursor.peek() != '=') {
            return rewindAsToken68()
        }
        cursor.advance() // consume the first `=`

        // Token68 may carry one or more `=` pad chars (e.g. `cmVhbA==`). If the next character is
        // another `=`, rewind and parse as token68 so doubly-padded base64 tokens are preserved.
        if (cursor.hasMore() && cursor.peek() == '=') {
            return rewindAsToken68()
        }
        cursor.skipOws()

        // Looked like `key=` with nothing after — try to treat the whole thing as token68.
        if (!cursor.hasMore() || cursor.peek() == ',') {
            return rewindAsToken68()
        }
        val value = cursor.readTokenOrQuotedString() ?: return null
        return ParsedFirst(name.lowercase(Locale.US), value, isToken68 = false)
    }

    private class ParsedFirst(
        val name: String,
        val value: String,
        val isToken68: Boolean,
    )

    // ---- internal cursor ---------------------------------------------------------

    /**
     * Mutable position over a header string. Methods that "read" advance the
     * position past whatever they consume; methods that "peek" do not.
     */
    private class Cursor(private val src: String) {
        var position = 0

        fun hasMore(): Boolean = position < src.length

        fun peek(): Char = src[position]

        fun advance() {
            position++
        }

        fun skipOws() {
            while (position < src.length && isOws(src[position])) position++
        }

        fun skipOwsAndCommas() {
            while (position < src.length && (isOws(src[position]) || src[position] == ',')) position++
        }

        /**
         * Reads a token per RFC 9110 §5.6.2. Returns null if no valid token char is
         * present at the current position.
         */
        fun readToken(): String? {
            val start = position
            while (position < src.length && HttpSyntax.isTokenChar(src[position])) position++
            return if (position == start) null else src.substring(start, position)
        }

        /**
         * Reads either a quoted string (with unescaping) or a token. Returns the
         * value with quotes stripped and escapes resolved.
         */
        fun readTokenOrQuotedString(): String? = if (hasMore() && peek() == '"') readQuotedString() else readToken()

        /**
         * Reads a quoted-string per RFC 9110 §5.6.4, assuming the cursor is positioned at the
         * opening `"`. Handles `\"`, `\\`, and any other escaped char by stripping the backslash.
         * Returns null if the string is unterminated and advances the cursor to end-of-input.
         */
        fun readQuotedString(): String? {
            position++ // opening quote
            val sb = StringBuilder()
            while (position < src.length) {
                when (val c = src[position]) {
                    '\\' -> {
                        position++
                        if (position >= src.length) return null // dangling escape
                        sb.append(src[position])
                        position++
                    }
                    '"' -> {
                        position++ // closing quote
                        return sb.toString()
                    }
                    else -> {
                        sb.append(c)
                        position++
                    }
                }
            }
            // Ran off the end without seeing closing quote.
            return null
        }

        /**
         * Reads a token68 (RFC 9110 §11.2):
         * `1*( ALPHA / DIGIT / "-" / "." / "_" / "~" / "+" / "/" ) *"="`.
         *
         * Requires at least one non-`=` character before any trailing `=` padding, and rejects
         * tokens immediately followed by non-delimiter characters.
         */
        fun readToken68(): String? {
            val start = position
            while (position < src.length && isToken68Char(src[position])) position++
            if (position == start) return null
            while (position < src.length && src[position] == '=') position++
            if (position < src.length && !isOws(src[position]) && src[position] != ',') return null
            return src.substring(start, position)
        }

        /** Advances to the next top-level comma (skipping over quoted strings). */
        fun recoverToNextChallenge() {
            while (position < src.length) {
                when (src[position]) {
                    ',' -> return
                    // Reuse the escape-aware reader; on an unterminated string it
                    // consumes through to EOF, exactly where recovery wants to land.
                    '"' -> readQuotedString()
                    else -> position++
                }
            }
        }
    }

    private const val TOKEN68_PUNCTUATION = "-._~+/"

    /** RFC 9110 optional whitespace (OWS) char: SP or HTAB. */
    private fun isOws(c: Char): Boolean = c == ' ' || c == '\t'

    /** RFC 9110 token68 char (excluding the trailing "=" pad, handled separately). */
    private fun isToken68Char(c: Char): Boolean =
        (c in 'a'..'z') || (c in 'A'..'Z') || (c in '0'..'9') || c in TOKEN68_PUNCTUATION
}

/**
 * Parses all `WWW-Authenticate` header lines on this response. Joins multiple field lines with
 * `", "` so a challenge split across header lines parses as one; if the joined text ends inside an
 * unterminated quoted string, parses each header line separately instead so one server's open quote
 * cannot swallow a following line's challenge.
 */
@JvmSynthetic
internal fun Response.challenges(): List<AuthChallenge> {
    val lines = headers.values(HttpHeaderName.WWW_AUTHENTICATE)
    if (lines.isEmpty()) return emptyList()
    if (lines.size == 1) return AuthChallengeParser.parse(lines[0])
    val joined = lines.joinToString(", ")
    return if (endsInsideQuotedString(joined)) {
        lines.flatMap(AuthChallengeParser::parse)
    } else {
        AuthChallengeParser.parse(joined)
    }
}

private fun endsInsideQuotedString(value: String): Boolean {
    var inQuotes = false
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (inQuotes && c == '\\') {
            i += 2
            continue
        }
        if (c == '"') {
            inQuotes = !inQuotes
        }
        i++
    }
    return inQuotes
}
