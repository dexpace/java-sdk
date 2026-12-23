/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.http.common.PercentEncoding
import java.net.URL
import java.util.Locale

/**
 * Shared internal URL parsing helpers used by `UrlRedactor`, the secret check, `Redirect`,
 * `Origin`, and `Paginator`.
 *
 * Centralizing userinfo extraction, scheme validation, and query-parameter name normalization here
 * guarantees that what logs and events redact matches what the secret check strips.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers. Only [isHttpScheme] and [hasNoAuthority] are public, for the transports.
 */
@InternalDexpaceApi
public object UrlParts {
    /**
     * Returns the index of the last `'@'` in [authority], or `-1` when [authority] is null, empty,
     * or holds no `'@'`.
     *
     * `URL.userInfo` and `URI.userInfo` return `null` when an authority holds two `'@'` characters
     * (e.g. `bob@corp.example:secret@api.example`), whereas OkHttp reads everything before the last
     * `'@'` as userinfo. Reading up to the last `'@'` closes that gap.
     */
    @JvmSynthetic
    internal fun userinfoEndIndex(authority: String?): Int = authority?.lastIndexOf('@') ?: -1

    /**
     * Returns a copy of [url] with everything in its authority up to and including the last `'@'`
     * removed, or [url] unchanged when it has no authority or no `'@'` in its authority.
     */
    @JvmSynthetic
    internal fun stripUserinfo(url: URL): URL {
        val authority = url.authority
        val at = userinfoEndIndex(authority)
        if (at < 0) {
            return url
        }
        val hostPort = authority.substring(at + 1)
        val stripped =
            buildString(url.toExternalForm().length) {
                append(url.protocol).append("://").append(hostPort)
                val file = url.file
                if (!file.isNullOrEmpty()) {
                    append(file)
                }
                val ref = url.ref
                if (ref != null) {
                    append('#').append(ref)
                }
            }
        return URL(stripped)
    }

    /**
     * Percent-decodes a wire query-parameter name using RFC 3986 semantics (a literal `'+'` stays
     * `'+'`, never a space), returning it as-is when no `'%'` is present or an escape is malformed.
     */
    @JvmSynthetic
    internal fun decodeQueryParamName(encodedName: String): String = PercentEncoding.decodeComponent(encodedName)

    /**
     * Normalizes a wire-encoded query-parameter name by RFC 3986 UTF-8 percent-decoding (falling
     * back to the raw name on malformed escapes) and lower-casing with [Locale.ROOT].
     */
    @JvmSynthetic
    internal fun normalizeQueryParamName(encodedName: String): String =
        decodeQueryParamName(encodedName).lowercase(Locale.ROOT)

    /**
     * Normalizes an already-decoded (literal) registered or allow-listed query-parameter name by
     * lower-casing with [Locale.ROOT] without percent-decoding it.
     */
    @JvmSynthetic
    internal fun normalizeLiteralQueryParamName(name: String): String = name.lowercase(Locale.ROOT)

    /**
     * Normalizes every literal (already-decoded) entry of [names] through
     * [normalizeLiteralQueryParamName].
     */
    @JvmSynthetic
    internal fun normalizeLiteralQueryParamNames(names: Set<String>): Set<String> =
        if (names.isEmpty()) emptySet() else names.mapTo(HashSet(names.size), ::normalizeLiteralQueryParamName)

    /**
     * Returns `true` iff [scheme] is a valid RFC 3986 §3.1 scheme (`ALPHA *( ALPHA / DIGIT / "+" / "-" / "." )`).
     */
    @JvmSynthetic
    internal fun isValidScheme(scheme: String): Boolean = isValidScheme(scheme, scheme.length)

    /**
     * Returns `true` iff `value[0 until endExclusive]` is a valid RFC 3986 §3.1 scheme without
     * allocating a substring.
     */
    @JvmSynthetic
    internal fun isValidScheme(
        value: String,
        endExclusive: Int,
    ): Boolean {
        if (endExclusive <= 0 || endExclusive > value.length || !isAsciiAlpha(value[0])) {
            return false
        }
        for (i in 1 until endExclusive) {
            if (!isSchemeChar(value[i])) {
                return false
            }
        }
        return true
    }

    /**
     * Returns `true` when [scheme] is `"http"` or `"https"` under ASCII-only case folding, and
     * `false` for `null`. Public in the internal tier for the JDK transport's request adapter.
     */
    public fun isHttpScheme(scheme: String?): Boolean =
        scheme != null && (asciiEqualsIgnoreCase(scheme, "http") || asciiEqualsIgnoreCase(scheme, "https"))

    /**
     * Returns `true` for an `http` or `https` [url] with no authority, so no host, which every
     * transport refuses (TRANSPORT-38, RFC 9110 section 4.2.1). Read from [url] itself, never from a
     * re-parse of its external form: `URL("http", "", -1, "//h/p")` prints as `http://h/p`, which a
     * re-parse reads with host `h`. Public in the internal tier for the transports.
     */
    public fun hasNoAuthority(url: URL): Boolean = isHttpScheme(url.protocol) && url.authority.isNullOrEmpty()

    /**
     * Compares [a] and [b] for equality folding ASCII `'A'`..`'Z'` to `'a'`..`'z'` and nothing
     * else (no Unicode case folding such as U+0131 / U+017F / U+212A).
     */
    @JvmSynthetic
    internal fun asciiEqualsIgnoreCase(
        a: String,
        b: String,
    ): Boolean {
        if (a.length != b.length) {
            return false
        }
        for (i in a.indices) {
            if (asciiLower(a[i]) != asciiLower(b[i])) {
                return false
            }
        }
        return true
    }

    private fun asciiLower(c: Char): Char = if (c in 'A'..'Z') c + ('a' - 'A') else c

    private fun isSchemeChar(c: Char): Boolean = isAsciiAlpha(c) || c in '0'..'9' || c in "+-."

    private fun isAsciiAlpha(c: Char): Boolean = c in 'A'..'Z' || c in 'a'..'z'
}
