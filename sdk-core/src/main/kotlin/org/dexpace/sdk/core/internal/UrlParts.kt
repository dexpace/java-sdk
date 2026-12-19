/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import java.net.URL
import java.net.URLDecoder

/**
 * Shared internal URL parsing helpers used by `UrlRedactor`, the secret check, `Redirect`,
 * `Origin`, and `Paginator`.
 *
 * Centralizing userinfo extraction and query-parameter name normalization here guarantees that
 * what logs and events redact matches what the secret check strips.
 */
internal object UrlParts {
    /**
     * Returns the index of the last `'@'` in [authority], or `-1` when [authority] is null, empty,
     * or holds no `'@'`.
     *
     * `URL.userInfo` and `URI.userInfo` return `null` when an authority holds two `'@'` characters
     * (e.g. `bob@corp.example:secret@api.example`), whereas OkHttp reads everything before the last
     * `'@'` as userinfo. Reading up to the last `'@'` closes that gap.
     */
    internal fun userinfoEndIndex(authority: String?): Int {
        if (authority.isNullOrEmpty()) {
            return -1
        }
        return authority.lastIndexOf('@')
    }

    /**
     * Returns the userinfo portion of [url]'s authority (everything before its last `'@'`), or
     * `null` when [url] has no authority or no `'@'` in its authority.
     */
    internal fun userinfoOf(url: URL): String? {
        val authority = url.authority
        val at = userinfoEndIndex(authority)
        return if (at < 0) null else authority.substring(0, at)
    }

    /**
     * Returns a copy of [url] with everything in its authority up to and including the last `'@'`
     * removed, or [url] unchanged when it has no authority or no `'@'` in its authority.
     */
    internal fun stripUserinfo(url: URL): URL {
        val authority = url.authority
        val at = userinfoEndIndex(authority)
        if (at < 0) {
            return url
        }
        val hostPort = authority.substring(at + 1)
        val raw = url.toExternalForm()
        val out = StringBuilder(raw.length)
        out.append(url.protocol).append("://").append(hostPort)
        val file = url.file
        if (!file.isNullOrEmpty()) {
            out.append(file)
        }
        val ref = url.ref
        if (ref != null) {
            out.append('#').append(ref)
        }
        return URL(out.toString())
    }

    /**
     * Normalizes an encoded query-parameter name by UTF-8 percent-decoding (falling back to the
     * raw name on malformed escapes) and lower-casing.
     */
    internal fun normalizeQueryParamName(encodedName: String): String = safeDecode(encodedName).lowercase()

    /**
     * Normalizes every entry of [names] through [normalizeQueryParamName].
     */
    internal fun normalizeQueryParamNames(names: Set<String>): Set<String> {
        if (names.isEmpty()) {
            return emptySet()
        }
        return names.mapTo(HashSet(names.size)) { normalizeQueryParamName(it) }
    }

    /**
     * Returns `true` when [scheme] is `"http"` or `"https"` under ASCII-only case folding.
     */
    internal fun isHttpScheme(scheme: String): Boolean =
        asciiEqualsIgnoreCase(scheme, "http") || asciiEqualsIgnoreCase(scheme, "https")

    /**
     * Compares [a] and [b] for equality folding ASCII `'A'`..`'Z'` to `'a'`..`'z'` and nothing
     * else (no Unicode case folding such as U+0131 / U+017F / U+212A).
     */
    internal fun asciiEqualsIgnoreCase(
        a: String,
        b: String,
    ): Boolean {
        if (a.length != b.length) {
            return false
        }
        for (i in 0 until a.length) {
            if (asciiLower(a[i]) != asciiLower(b[i])) {
                return false
            }
        }
        return true
    }

    private fun asciiLower(c: Char): Char = if (c in 'A'..'Z') (c.code + ('a'.code - 'A'.code)).toChar() else c

    private fun safeDecode(encoded: String): String =
        try {
            URLDecoder.decode(encoded, "UTF-8")
        } catch (_: Exception) {
            encoded
        }
}
