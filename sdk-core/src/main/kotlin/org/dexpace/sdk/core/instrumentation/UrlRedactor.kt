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
    internal const val MALFORMED: String = "[malformed url]"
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
            if (isMalformedUrl(url, url.authority)) {
                MALFORMED
            } else {
                val needsParams = !url.query.isNullOrEmpty() || !url.ref.isNullOrEmpty()
                val allowedLower = if (!needsParams) emptySet() else normalizeAllowedSet(allowedQueryParams)
                val secretLower =
                    if (!needsParams) {
                        emptySet()
                    } else {
                        UrlParts.normalizeLiteralQueryParamNames(secretQueryParams)
                    }
                redactPreNormalized(url, allowedLower, secretLower)
            }
        } catch (_: Throwable) {
            MALFORMED
        }

    /**
     * Variant of [redact] for callers whose [allowedLower] and [secretLower] sets are already
     * normalized via [UrlParts.normalizeLiteralQueryParamNames], avoiding per-URL set copying and
     * lower-casing on hot paths.
     */
    @JvmSynthetic
    internal fun redactPreNormalized(
        url: URL,
        allowedLower: Set<String>,
        secretLower: Set<String>,
    ): String =
        try {
            val authority = url.authority
            // Reject http/https URLs with no authority (e.g. `https:/u:secret@h/x`), URLs whose
            // non-empty authority fuses into a non-slash path (RFC 3986 §3.3 `path-abempty`), and
            // authority-less URLs carrying `@` in their path (e.g. `ftp:u:pw@h/p`,
            // `jar:http://u:pw@h/a.jar!/b`). A two-`@` authority is non-empty and is handled below.
            if (isMalformedUrl(url, authority)) {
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
                        allowedNormalized = allowedLower,
                        secretNormalized = secretLower,
                    )
                }
            }
        } catch (_: Throwable) {
            MALFORMED
        }

    private fun isMalformedUrl(
        url: URL,
        authority: String?,
    ): Boolean =
        UrlParts.hasMalformedAuthorityOrPath(url) ||
            (authority.isNullOrEmpty() && !url.path.isNullOrEmpty() && '@' in url.path)

    /**
     * Redacts a URL that arrives as a header value (e.g. `Location`, `Content-Location`), which may
     * be absolute, scheme-relative, or relative. A parseable absolute value is redacted like
     * [redact], and a scheme-relative value (`//…`) is redacted as the `https` URL it denotes and
     * written back without the scheme. Any other value with an authority (such as an unknown
     * scheme like `wss://…`, a leading `\\`, or a missing scheme) masks the authority's userinfo up
     * to its last `@`, and an unparseable or relative value drops any query or fragment behind
     * `?***` while keeping its path. Unparseable values with malformed or credential-shaped
     * authorities — such as an empty authority, `///…`, a backslash immediately after `://`, an
     * invalid authority colon, an unmasked `@`, or a single leading `\` — return `"[malformed url]"`.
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
        val needsParams = '?' in rawValue || '#' in rawValue
        val allowedLower = if (!needsParams) emptySet() else normalizeAllowedSet(allowedQueryParams)
        val secretLower =
            if (!needsParams) {
                emptySet()
            } else {
                UrlParts.normalizeLiteralQueryParamNames(secretQueryParams)
            }
        return redactUrlValuePreNormalized(rawValue, allowedLower, secretLower)
    }

    /**
     * Variant of [redactUrlValue] for callers whose [allowedLower] and [secretLower] sets are
     * already normalized via [UrlParts.normalizeLiteralQueryParamNames], avoiding per-value set
     * copying and lower-casing on hot paths.
     */
    @JvmSynthetic
    internal fun redactUrlValuePreNormalized(
        rawValue: String,
        allowedLower: Set<String>,
        secretLower: Set<String>,
    ): String {
        // `URL` ignores leading blanks and control characters, so they must not hide an authority here.
        val value = rawValue.trimStart { it <= ' ' }
        val redacted = redactTrimmedValue(value, allowedLower, secretLower)
        return if (redacted == value) rawValue else redacted
    }

    @JvmSynthetic
    internal fun normalizeAllowedSet(allowedQueryParams: Set<String>): Set<String> {
        if (allowedQueryParams === DEFAULT_ALLOWED) {
            return DEFAULT_ALLOWED
        }
        val normalized = UrlParts.normalizeLiteralQueryParamNames(allowedQueryParams)
        return if (normalized == DEFAULT_ALLOWED) DEFAULT_ALLOWED else normalized
    }

    private fun redactTrimmedValue(
        value: String,
        allowedLower: Set<String>,
        secretLower: Set<String>,
    ): String {
        if (value.startsWith("//")) {
            return redactSchemeRelative(value, allowedLower, secretLower)
        }
        return try {
            redactPreNormalized(URL(value), allowedLower, secretLower)
        } catch (_: Throwable) {
            redactUnparseableValue(value)
        }
    }

    private fun redactSchemeRelative(
        value: String,
        allowedLower: Set<String>,
        secretLower: Set<String>,
    ): String {
        if (value.startsWith("///")) {
            return MALFORMED
        }
        return try {
            redactPreNormalized(URL("$HTTPS_SCHEME_PREFIX$value"), allowedLower, secretLower)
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
            leadingSlashes == AUTHORITY_SLASHES ->
                redactUnparseableAuthority(
                    base = base,
                    authStart = AUTHORITY_SLASHES,
                    suffix = suffix,
                    rejectUnmaskedAt = value.startsWith("//"),
                )
            schemeSep > 0 && UrlParts.isValidScheme(base, schemeSep) ->
                redactUnparseableSchemeAuthority(base, schemeSep, suffix)
            colon > 0 && isAuthorityRequiredScheme(base.substring(0, colon)) -> MALFORMED
            leadingSlashes == 0 -> redactNoLeadingSlashUnparseable(base, colon, suffix)
            base.startsWith('\\') -> MALFORMED
            else -> base + suffix
        }
    }

    private fun redactNoLeadingSlashUnparseable(
        base: String,
        colon: Int,
        suffix: String,
    ): String {
        val masked = maskAuthorityUserinfo(base, authStart = likelyAuthorityStart(base))
        val hasUnmaskedCustomSchemeAt =
            masked == base &&
                colon > 0 &&
                UrlParts.isValidScheme(base, colon) &&
                base.indexOf('@', colon + 1) >= 0
        return if (hasUnmaskedCustomSchemeAt) MALFORMED else masked + suffix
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
        if (authStart == base.length || base[authStart] == '/' || base[authStart] == '\\') {
            return MALFORMED
        }
        val scheme = base.substring(0, schemeSep)
        return redactUnparseableAuthority(
            base = base,
            authStart = authStart,
            suffix = suffix,
            rejectUnmaskedAt = UrlParts.isHttpScheme(scheme),
        )
    }

    private fun redactUnparseableAuthority(
        base: String,
        authStart: Int,
        suffix: String,
        rejectUnmaskedAt: Boolean,
    ): String {
        val slashIndex = base.indexOf('/', authStart)
        val authEnd = if (slashIndex < 0) base.length else slashIndex
        if (authEnd <= authStart) {
            return MALFORMED
        }
        val atIndex = base.lastIndexOf('@', authEnd - 1)
        val hasMaskedUserinfo = atIndex >= authStart
        val hostStart = if (hasMaskedUserinfo) atIndex + 1 else authStart
        val hasLeakedCreds =
            (rejectUnmaskedAt && !hasMaskedUserinfo && base.indexOf('@', authStart) >= 0) ||
                hasInvalidAuthorityColon(base, hostStart, authEnd)
        return if (hasLeakedCreds) MALFORMED else maskAuthorityUserinfo(base, authStart) + suffix
    }

    /**
     * Returns `true` when `base[hostStart until authEnd]` holds a `':'` that is neither a valid
     * numeric port nor a valid bracketed IPv6 literal (with optional numeric port), catching
     * unparseable credential-shaped authorities such as `https://user:SECRET_PASS`.
     */
    private fun hasInvalidAuthorityColon(
        base: String,
        hostStart: Int,
        authEnd: Int,
    ): Boolean {
        if (hostStart >= authEnd) {
            return false
        }
        if (base[hostStart] == '[') {
            return !isValidBracketedIpv6HostPort(base, hostStart, authEnd)
        }
        val colon = UrlParts.indexOfChar(base, ':', hostStart, authEnd)
        return colon >= 0 && (colon + 1 >= authEnd || !UrlParts.allAsciiDigits(base, colon + 1, authEnd))
    }

    private fun isValidBracketedIpv6HostPort(
        base: String,
        hostStart: Int,
        authEnd: Int,
    ): Boolean {
        val close = UrlParts.indexOfChar(base, ']', hostStart + 1, authEnd)
        if (close <= hostStart + 1 || !isIpv6LiteralContent(base, hostStart + 1, close)) {
            return false
        }
        return when {
            close + 1 == authEnd -> true
            base[close + 1] != ':' -> false
            else -> close + 2 < authEnd && UrlParts.allAsciiDigits(base, close + 2, authEnd)
        }
    }

    private fun isIpv6LiteralContent(
        text: String,
        start: Int,
        end: Int,
    ): Boolean {
        var sawColon = false
        var inZone = false
        for (i in start until end) {
            val c = text[i]
            if (inZone) {
                if (c == ':' || c == '[' || c == ']') {
                    return false
                }
            } else if (c == '%') {
                inZone = true
            } else if (c == ':') {
                sawColon = true
            } else if (!isIpv6AddressChar(c)) {
                return false
            }
        }
        return sawColon
    }

    private fun isIpv6AddressChar(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F' || c == '.'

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
