/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.internal.UrlParts
import java.net.URL

/**
 * Redacts sensitive parts of a URL for safe logging.
 *
 * Three redactions are applied:
 *  - **Userinfo** (everything in the authority up to its last `@`) is ALWAYS replaced with
 *    `***:***@`, and the text after that `@` is written as host and port. This is the single
 *    most credential-leaking part of a URL, so the allow-list does not apply here.
 *  - **Query parameter values** are replaced with `***` unless the parameter name (decoded,
 *    compared case-insensitively) appears in the supplied allow-list, is not a registered secret
 *    query parameter, and its value holds no `;`. Multi-value keys are treated atomically — either
 *    all values for a key are kept, or all are redacted.
 *  - **Fragment tokens** that have the form `key=value` are redacted under the same rules as
 *    query parameters. Plain fragments (no `=`) are preserved verbatim.
 *
 * The path and scheme are not modified.
 *
 * Designed for hot-path logging: the fast path (non-empty authority for `http`/`https`, no `@`
 * in the authority, no `?`, no fragment) returns `url.toString()` with no rebuild. An
 * `http`/`https` URL with no authority or any unexpected failure returns `"[malformed url]"`
 * rather than throwing or leaking userinfo — logging must never break the caller.
 *
 * Thread-safe: stateless singleton.
 */
public object UrlRedactor {
    /**
     * Default allow-list: just `api-version`, the canonical safe-to-log REST query param.
     * This allow-list also governs fragment redaction — `key=value` tokens in the fragment
     * are redacted under the same rules as query parameters.
     */
    @JvmField
    public val DEFAULT_ALLOWED: Set<String> = setOf("api-version")

    private const val REDACTED = "***"

    /**
     * Pre-encoded form of [REDACTED] for query-value substitution. The three asterisks
     * are all unreserved-equivalent under `application/x-www-form-urlencoded`, so the
     * encoded representation is identical to the raw literal — no `URLEncoder.encode`
     * call is needed on the hot path.
     */
    private const val REDACTED_ENCODED = REDACTED
    private const val USERINFO_REDACTED = "***:***"
    private const val MALFORMED = "[malformed url]"
    private const val SCHEME_SEPARATOR = "://"
    private const val AUTHORITY_SLASHES = 2
    private const val HTTPS_SCHEME_PREFIX = "https:"

    // StringBuilder slack reserved for the userinfo + scheme insertion on rebuild. Tuned,
    // not load-bearing.
    private const val REBUILD_BUILDER_SLACK = 16

    /**
     * Returns a loggable URL string with userinfo and disallowed query values redacted, or
     * `"[malformed url]"` for an `http`/`https` URL with no authority or on an unexpected failure.
     *
     * @param allowedQueryParams query parameter names (case-insensitive, decoded form) whose
     *   values should be kept. Empty set means redact every query value.
     */
    @JvmStatic
    @JvmOverloads
    public fun redact(
        url: URL,
        allowedQueryParams: Set<String> = DEFAULT_ALLOWED,
    ): String = redact(url, allowedQueryParams, emptySet())

    @JvmSynthetic
    internal fun redact(
        url: URL,
        allowedQueryParams: Set<String>,
        secretQueryParams: Set<String>,
    ): String =
        try {
            val authority = url.authority
            // Reject http/https URLs with no authority (e.g. `https:/u:secret@h/x`), where
            // `java.net.URL` places userinfo in the path with `userInfo == null` while OkHttp
            // parses it as credentials. A two-`@` authority is non-empty and is handled below.
            if (UrlParts.hasNoAuthority(url)) {
                MALFORMED
            } else {
                val atIndex = UrlParts.userinfoEndIndex(authority)
                val hasUserInfo = atIndex >= 0
                // Drive the query branch off the actual query component, not a whole-string scan:
                // a URL whose only '?' lives in the fragment (e.g. http://h/p#a?b=c) has
                // url.query == null and must NOT be treated as having a query. An empty query
                // string (https://h/x?) has url.query == "" (non-null) and is still preserved.
                val hasQuery = url.query != null
                val hasFragment = url.ref != null

                if (!hasUserInfo && !hasQuery && !hasFragment) {
                    url.toString()
                } else {
                    rebuild(
                        url = url,
                        authority = authority,
                        atIndex = atIndex,
                        allowedNormalized = UrlParts.normalizeQueryParamNames(allowedQueryParams),
                        secretNormalized = UrlParts.normalizeQueryParamNames(secretQueryParams),
                    )
                }
            }
        } catch (_: Throwable) {
            MALFORMED
        }

    /**
     * Redacts a URL that arrives as a header value (e.g. `Location`, `Content-Location`), which may
     * be absolute, scheme-relative, or relative. A parseable absolute value is redacted like
     * [redact], and a scheme-relative value (`//…`) is redacted as the `https` URL it denotes and
     * written back without the scheme. Any other value with an authority (such as an unknown
     * scheme like `wss://…`, a leading `\\`, or a missing scheme) masks the authority's userinfo up to
     * its last `@`, and an unparseable or relative value drops any query or fragment behind `?***`
     * while keeping its path.
     *
     * @param allowedQueryParams query parameter names whose values are kept (see [redact]).
     */
    @JvmStatic
    @JvmOverloads
    public fun redactUrlValue(
        value: String,
        allowedQueryParams: Set<String> = DEFAULT_ALLOWED,
    ): String = redactUrlValue(value, allowedQueryParams, emptySet())

    @JvmSynthetic
    internal fun redactUrlValue(
        rawValue: String,
        allowedQueryParams: Set<String>,
        secretQueryParams: Set<String>,
    ): String {
        // `URL` ignores leading blanks and control characters, so they must not hide an authority here.
        val value = rawValue.trimStart { it <= ' ' }
        val redacted = redactTrimmedValue(value, allowedQueryParams, secretQueryParams)
        return if (redacted == value) rawValue else redacted
    }

    private fun redactTrimmedValue(
        value: String,
        allowedQueryParams: Set<String>,
        secretQueryParams: Set<String>,
    ): String {
        if (value.startsWith("//")) {
            return redactSchemeRelative(value, allowedQueryParams, secretQueryParams)
        }
        return try {
            redact(URL(value), allowedQueryParams, secretQueryParams)
        } catch (_: Throwable) {
            redactUnparseableValue(value)
        }
    }

    private fun redactSchemeRelative(
        value: String,
        allowedQueryParams: Set<String>,
        secretQueryParams: Set<String>,
    ): String {
        if (value.startsWith("///")) {
            return MALFORMED
        }
        return try {
            redact(URL("$HTTPS_SCHEME_PREFIX$value"), allowedQueryParams, secretQueryParams)
                .removePrefix(HTTPS_SCHEME_PREFIX)
        } catch (_: Throwable) {
            redactUnparseableValue(value)
        }
    }

    private fun redactUnparseableValue(value: String): String {
        val base = value.substringBefore('?').substringBefore('#')
        val suffix = if (base.length == value.length) "" else "?$REDACTED"
        val schemeSep = base.indexOf(SCHEME_SEPARATOR)
        val colon = base.indexOf(':')
        // Clients read a leading backslash as a slash, so `\\` and `/\` open an authority as `//` does.
        val leadingSlashes = base.takeWhile { it == '/' || it == '\\' }.length
        return when {
            leadingSlashes > AUTHORITY_SLASHES -> MALFORMED
            leadingSlashes == AUTHORITY_SLASHES -> maskAuthorityUserinfo(base, authStart = AUTHORITY_SLASHES) + suffix
            schemeSep > 0 && isValidScheme(base, schemeSep) -> redactUnparseableSchemeAuthority(base, schemeSep, suffix)
            colon > 0 && isAuthorityRequiredScheme(base.substring(0, colon)) -> MALFORMED
            leadingSlashes == 0 -> maskAuthorityUserinfo(base, authStart = likelyAuthorityStart(base)) + suffix
            else -> base + suffix
        }
    }

    /**
     * Where the authority the caller meant starts in a value that names no valid scheme: at the start for
     * `user:secret@host/x`, whose scheme is missing, and after the slashes for `https//user:secret@host/x`,
     * whose scheme is mistyped.
     */
    private fun likelyAuthorityStart(base: String): Int {
        val firstSlash = base.indexOf('/')
        val isDoubled = firstSlash >= 0 && base.startsWith("//", firstSlash)
        if (!isDoubled || base.lastIndexOf('@', firstSlash) >= 0) {
            return 0
        }
        var start = firstSlash
        while (start < base.length && base[start] == '/') {
            start++
        }
        return start
    }

    private fun redactUnparseableSchemeAuthority(
        base: String,
        schemeSep: Int,
        suffix: String,
    ): String {
        val authStart = schemeSep + SCHEME_SEPARATOR.length
        return if (authStart == base.length || base[authStart] == '/') {
            MALFORMED
        } else {
            maskAuthorityUserinfo(base, authStart) + suffix
        }
    }

    private fun isAuthorityRequiredScheme(scheme: String): Boolean =
        UrlParts.isHttpScheme(scheme) ||
            UrlParts.asciiEqualsIgnoreCase(scheme, "ws") ||
            UrlParts.asciiEqualsIgnoreCase(scheme, "wss")

    private fun maskAuthorityUserinfo(
        base: String,
        authStart: Int,
    ): String {
        val slashIndex = base.indexOf('/', authStart)
        val authEnd = if (slashIndex < 0) base.length else slashIndex
        if (authEnd <= authStart) {
            return base
        }
        val atIndex = base.lastIndexOf('@', authEnd - 1)
        if (atIndex < authStart) {
            return base
        }
        return buildString(base.length + REBUILD_BUILDER_SLACK) {
            append(base, 0, authStart)
            append(USERINFO_REDACTED)
            append(base, atIndex, base.length)
        }
    }

    private fun isValidScheme(
        value: String,
        endExclusive: Int,
    ): Boolean {
        if (endExclusive <= 0 || !isAsciiLetter(value[0])) {
            return false
        }
        for (i in 1 until endExclusive) {
            if (!isSchemeChar(value[i])) {
                return false
            }
        }
        return true
    }

    private fun isSchemeChar(c: Char): Boolean = isAsciiLetter(c) || c in '0'..'9' || c in "+-."

    private fun isAsciiLetter(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z'

    private fun rebuild(
        url: URL,
        authority: String?,
        atIndex: Int,
        allowedNormalized: Set<String>,
        secretNormalized: Set<String>,
    ): String {
        val raw = url.toString()
        val out = StringBuilder(raw.length + REBUILD_BUILDER_SLACK)
        out.append(url.protocol)
        if (authority != null) {
            out.append(SCHEME_SEPARATOR)
            if (atIndex >= 0) {
                out.append(USERINFO_REDACTED).append('@')
                out.append(authority, atIndex + 1, authority.length)
            } else {
                out.append(authority)
            }
        } else {
            out.append(':')
        }

        val path = url.path
        if (!path.isNullOrEmpty()) {
            out.append(path)
        }

        // Preserve `?` even if the query is empty — some servers care. Drive this off the
        // real query component (url.query) rather than scanning `raw` for '?', so a '?' that
        // only appears inside the fragment (e.g. http://h/p#a?b=c, url.query == null) does
        // not get a spurious '?' inserted before the fragment.
        val rawQuery = url.query
        if (rawQuery != null) {
            out.append('?')
            if (rawQuery.isNotEmpty()) {
                appendRedactedQuery(out, rawQuery, allowedNormalized, secretNormalized)
            }
        }

        val fragment = url.ref
        if (fragment != null) {
            out.append('#')
            appendRedactedQuery(out, fragment, allowedNormalized, secretNormalized)
        }

        return out.toString()
    }

    private fun appendRedactedQuery(
        out: StringBuilder,
        rawQuery: String,
        allowedNormalized: Set<String>,
        secretNormalized: Set<String>,
    ) {
        var first = true
        var cursor = 0
        val length = rawQuery.length
        while (cursor < length) {
            val ampIndex = rawQuery.indexOf('&', cursor)
            val end = if (ampIndex < 0) length else ampIndex
            val pair = rawQuery.substring(cursor, end)
            if (!first) {
                out.append('&')
            }
            first = false
            appendRedactedPair(out, pair, allowedNormalized, secretNormalized)
            cursor = end + 1
        }
        // Trailing `&` — for both query strings and fragment strings — produces a final
        // empty pair which the loop above swallows (appendRedactedPair is a no-op on an
        // empty pair). We intentionally do not re-emit the trailing `&`; an input of
        // "a=1&" or a fragment of "a=1&" would produce "a=1" or "a=***" without the
        // trailing separator.
    }

    private fun appendRedactedPair(
        out: StringBuilder,
        pair: String,
        allowedNormalized: Set<String>,
        secretNormalized: Set<String>,
    ) {
        if (pair.isEmpty()) {
            return
        }
        val eq = pair.indexOf('=')
        if (eq < 0) {
            // Bare name with no '=' — emit verbatim; there is no value to redact.
            out.append(pair)
            return
        }

        val encodedName = pair.substring(0, eq)
        val value = pair.substring(eq + 1)
        out.append(encodedName)
        out.append('=')
        val normalizedName = UrlParts.normalizeQueryParamName(encodedName)
        if (
            normalizedName in allowedNormalized &&
            normalizedName !in secretNormalized &&
            !value.contains(';')
        ) {
            out.append(value)
        } else {
            out.append(REDACTED_ENCODED)
        }
    }
}
