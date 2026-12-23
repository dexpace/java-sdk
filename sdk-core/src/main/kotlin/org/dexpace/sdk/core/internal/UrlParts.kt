/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.http.common.PercentEncoding
import java.net.MalformedURLException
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
 * for both Kotlin and Java callers. Only [isHttpScheme], [hasNoAuthority],
 * [hasFusedAuthorityPath], and [hasMalformedAuthorityOrPath] are public, for the transports.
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
     *
     * When stripping leaves an empty authority (e.g. `http://x@…`), builds an authority-less URL
     * (`authority == ""`, [hasNoAuthority] `true`) rather than concatenating `"://"` onto the path,
     * so path text can never be promoted into a host or userinfo (TRUST-3, TRUST-9, PAGE-37,
     * TRANSPORT-38). Throws [MalformedURLException] when a non-empty remaining authority is paired
     * with a non-empty path that does not begin with `'/'` (RFC 3986 §3.3 `path-abempty`).
     */
    @JvmSynthetic
    internal fun stripUserinfo(url: URL): URL {
        val authority = url.authority
        val at = userinfoEndIndex(authority)
        if (at < 0) {
            if (hasFusedAuthorityPath(url)) {
                throw MalformedURLException("Authority-bearing URL path must start with '/'")
            }
            return url
        }
        return rebuildUrl(
            url = url,
            authority = authority,
            atIndex = at,
            query = url.query,
            fallbackOnMalformed = false,
        )
    }

    /**
     * Rebuilds [url] without authority userinfo up to [atIndex] and with [query] replacing
     * `url.query`.
     *
     * Whenever the remaining authority is empty (`authority.isNullOrEmpty()` or
     * `atIndex + 1 >= authority.length`), constructs `URL(url.protocol, "", -1, file)` directly
     * instead of concatenating `"://"` onto the path, keeping `authority == ""` and
     * [hasNoAuthority] `true` so transports reject it (TRANSPORT-38) and path text is never
     * promoted into a host or userinfo (TRUST-3, TRUST-9, PAGE-37). When the remaining authority
     * is non-empty and the path is non-empty without a leading `'/'`, never returns a fused
     * authority+path `URL`: throws [MalformedURLException] when [fallbackOnMalformed] is `false`,
     * or returns an authority-less `URL` when [fallbackOnMalformed] is `true`.
     */
    @JvmSynthetic
    internal fun rebuildUrl(
        url: URL,
        authority: String?,
        atIndex: Int,
        query: String?,
        fallbackOnMalformed: Boolean,
    ): URL {
        val path = url.path
        val ref = url.ref
        val remainingStart = if (atIndex >= 0) atIndex + 1 else 0
        if (authority.isNullOrEmpty() || remainingStart >= authority.length) {
            return withoutAuthority(url.protocol, path, query, ref)
        }
        if (!path.isNullOrEmpty() && !path.startsWith("/")) {
            if (!fallbackOnMalformed) {
                throw MalformedURLException("Authority-bearing URL path must start with '/'")
            }
            return withoutAuthority(url.protocol, path, query, ref)
        }
        val rebuilt =
            buildString(url.toExternalForm().length) {
                append(url.protocol).append("://")
                append(authority, remainingStart, authority.length)
                if (!path.isNullOrEmpty()) {
                    append(path)
                }
                if (query != null) {
                    append('?').append(query)
                }
                if (ref != null) {
                    append('#').append(ref)
                }
            }
        return if (!fallbackOnMalformed) {
            URL(rebuilt)
        } else {
            try {
                URL(rebuilt)
            } catch (_: MalformedURLException) {
                // The rebuilt spelling did not parse, as when the original's authority holds
                // characters `URL` only tolerated there. Build from components instead, never
                // falling back to the original, which still carries what was stripped (TRUST-3).
                val hostPort = if (remainingStart > 0) authority.substring(remainingStart) else authority
                // `URL.host` reads no host from an authority such as `x@[bad`, where TRUST-3 reads
                // `[bad`, everything after the last `@`. Keep that host, so the rebuilt URL names
                // the origin the check judged and its path cannot take the host's place.
                rebuildFromParts(url.protocol, hostPort, buildFile(path, query, ref))
            }
        }
    }

    /**
     * Builds an authority-less `URL` (`authority == ""`, [hasNoAuthority] `true`) carrying [path],
     * optional [query], and optional [ref].
     */
    private fun withoutAuthority(
        protocol: String,
        path: String?,
        query: String?,
        ref: String?,
    ): URL = URL(protocol, "", -1, buildFile(path, query, ref))

    /**
     * Assembles the `file` argument (`path`, optional `?query`, optional `#ref`) for
     * `URL(protocol, host, port, file)`.
     */
    private fun buildFile(
        path: String?,
        query: String?,
        ref: String?,
    ): String {
        if (query == null && ref == null) {
            return path.orEmpty()
        }
        return buildString {
            if (!path.isNullOrEmpty()) {
                append(path)
            }
            if (query != null) {
                append('?').append(query)
            }
            if (ref != null) {
                append('#').append(ref)
            }
        }
    }

    /**
     * A URL of [protocol] and [file] whose authority is [hostAndPort], so it names the origin the
     * check judged, except in two cases, where the authority is dropped rather than throwing
     * (TRUST-3). One is an authority that names no origin (SD-40) in a way `URL` would hide: a
     * port that is not all digits or no `Int` holds, or a host with a colon that is not one
     * bracketed literal, which `URL` would bracket into an IPv6 literal nobody wrote. The other is
     * a host this JDK's `URL` refuses, as JDK 21's does a bracketed one that is no IPv6 literal. No
     * transport sends a URL with no authority (TRANSPORT-38), so none reads a host from what
     * remains. A host that is neither stays, even one no transport reads, as JDK 8's `URL` keeps
     * `[v1.x]`; the SDK's transports refuse it as they refuse no authority.
     */
    private fun rebuildFromParts(
        protocol: String,
        hostAndPort: String,
        file: String,
    ): URL {
        val portSeparator = portSeparatorIndex(hostAndPort)
        val host = if (portSeparator < 0) hostAndPort else hostAndPort.substring(0, portSeparator)
        val portText = if (portSeparator < 0) "" else hostAndPort.substring(portSeparator + 1)
        val port = if (portText.isEmpty()) -1 else portText.takeIf { allAsciiDigits(it) }?.toIntOrNull()
        val kept =
            if (port == null || (':' in host && !isOneBracketedLiteral(host))) {
                null
            } else {
                try {
                    URL(protocol, host, port, file)
                } catch (_: MalformedURLException) {
                    null
                }
            }
        return kept ?: URL(protocol, "", -1, file)
    }

    /** Whether [host] is one bracketed literal: `[`, then text holding no bracket, then `]`. */
    private fun isOneBracketedLiteral(host: String): Boolean =
        host.startsWith("[") && host.indexOf(']') == host.length - 1 && host.lastIndexOf('[') == 0

    /** The index of the `:` before a port in [hostAndPort], or `-1`; an IPv6 literal's own colons are not it. */
    private fun portSeparatorIndex(hostAndPort: String): Int =
        if (hostAndPort.startsWith("[")) {
            val close = hostAndPort.indexOf(']')
            if (close >= 0 && hostAndPort.startsWith(":", close + 1)) close + 1 else -1
        } else {
            hostAndPort.lastIndexOf(':')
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
     * Returns `true` when [url] has a non-empty authority paired with a non-empty path that does
     * not begin with `'/'` (violating RFC 3986 §3.3 `path-abempty`). `java.net.URL.toExternalForm()`
     * and `toURI()` concatenate authority and path verbatim in that state, fusing path text such as
     * `@evil.example/steal` or `.evil.example/steal` into the authority (TRUST-1, TRUST-3,
     * TRANSPORT-38, OBS-16). Public in the internal tier for the transports.
     */
    @InternalDexpaceApi
    public fun hasFusedAuthorityPath(url: URL): Boolean {
        val path = url.path
        return !url.authority.isNullOrEmpty() && !path.isNullOrEmpty() && !path.startsWith("/")
    }

    /**
     * Returns `true` when [url] either is an `http` or `https` URL with no authority
     * ([hasNoAuthority]) or pairs a non-empty authority with a non-slash path
     * ([hasFusedAuthorityPath]). Public in the internal tier for the transports.
     */
    @InternalDexpaceApi
    public fun hasMalformedAuthorityOrPath(url: URL): Boolean = hasNoAuthority(url) || hasFusedAuthorityPath(url)

    /**
     * Returns the index of the first occurrence of [ch] in `text[start until end]`, or `-1` if
     * absent.
     */
    @JvmSynthetic
    internal fun indexOfChar(
        text: String,
        ch: Char,
        start: Int,
        end: Int,
    ): Int {
        for (i in start until end) {
            if (text[i] == ch) {
                return i
            }
        }
        return -1
    }

    /**
     * Returns `true` iff every character in `text[start until end]` is an ASCII digit (`'0'..'9'`).
     * Returns `true` for an empty slice (`start >= end`).
     */
    @JvmSynthetic
    internal fun allAsciiDigits(
        text: String,
        start: Int = 0,
        end: Int = text.length,
    ): Boolean {
        for (i in start until end) {
            if (text[i] !in '0'..'9') {
                return false
            }
        }
        return true
    }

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
