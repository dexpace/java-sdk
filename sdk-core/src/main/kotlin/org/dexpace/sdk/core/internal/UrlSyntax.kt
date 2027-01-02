/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.http.common.PercentEncoding
import org.dexpace.sdk.core.instrumentation.UrlRedactor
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
 * for both Kotlin and Java callers. Only [isHttpScheme], [hasMalformedAuthorityOrPath], and
 * [requireValidAuthorityAndPath] are public, for the transports.
 */
@InternalDexpaceApi
public object UrlSyntax {
    private const val SCHEME_SEPARATOR_LENGTH: Int = 3
    private const val ASCII_DEL: Char = '\u007f'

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
     * removed, or [url] unchanged when it has no `'@'` in its authority and a valid authority/path
     * boundary.
     *
     * When stripping leaves an empty authority (e.g. `http://x@…`), builds an authority-less URL
     * (`authority == ""`, [hasNoAuthority] `true`) rather than concatenating `"://"` onto the path,
     * so path text can never be promoted into a host or userinfo (TRUST-3, TRUST-9, PAGE-37,
     * TRANSPORT-38). Throws [MalformedURLException] when a non-empty remaining authority is paired
     * with a non-empty path that does not begin with `'/'` (RFC 3986 §3.3 `path-abempty`), or when
     * the authority contains an embedded delimiter (`'?'`, `'#'`, `'/'`, or `'\\'`), ASCII
     * whitespace, or a control character.
     */
    @JvmSynthetic
    internal fun stripUserinfo(url: URL): URL {
        val authority = url.authority
        val at = userinfoEndIndex(authority)
        if (at < 0) {
            if (hasFusedAuthorityPath(url)) {
                throw MalformedURLException("Authority-bearing URL path must start with '/'")
            }
            if (hasAuthorityDelimiter(authority)) {
                throw MalformedURLException(
                    "Authority must not contain '?', '#', '/', '\\', whitespace, or control characters",
                )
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
     * Whenever the authority contains an embedded delimiter (`'?'`, `'#'`, `'/'`, or `'\\'`),
     * ASCII whitespace, or a control character, or whenever the remaining authority is non-empty
     * and the path is non-empty without a leading `'/'`, never returns a smuggled or fused `URL`:
     * throws [MalformedURLException] when [fallbackOnMalformed] is `false`, or returns an
     * authority-less `URL` when [fallbackOnMalformed] is `true`. Whenever the remaining authority
     * is empty (`authority.isNullOrEmpty()` or `atIndex + 1 >= authority.length`), constructs
     * `URL(url.protocol, "", -1, file)` directly instead of concatenating `"://"` onto the path,
     * keeping `authority == ""` and [hasNoAuthority] `true` so transports reject it (TRANSPORT-38)
     * and path text is never promoted into a host or userinfo (TRUST-3, TRUST-9, PAGE-37).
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
        if (hasAuthorityDelimiter(authority)) {
            if (!fallbackOnMalformed) {
                throw MalformedURLException(
                    "Authority must not contain '?', '#', '/', '\\', whitespace, or control characters",
                )
            }
            return withoutAuthority(url.protocol, path, query, ref)
        }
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
        val rebuilt = buildRebuiltUrlString(url.protocol, authority, remainingStart, path, query, ref)
        return if (!fallbackOnMalformed) {
            URL(rebuilt)
        } else {
            parseOrRebuildFromParts(rebuilt, url.protocol, authority, remainingStart, path, query, ref)
        }
    }

    private fun buildRebuiltUrlString(
        protocol: String,
        authority: String,
        remainingStart: Int,
        path: String?,
        query: String?,
        ref: String?,
    ): String {
        val capacity =
            protocol.length +
                SCHEME_SEPARATOR_LENGTH +
                (authority.length - remainingStart) +
                (path?.length ?: 0) +
                (if (query != null) query.length + 1 else 0) +
                (if (ref != null) ref.length + 1 else 0)
        return buildString(capacity) {
            append(protocol).append("://")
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
    }

    private fun parseOrRebuildFromParts(
        rebuilt: String,
        protocol: String,
        authority: String,
        remainingStart: Int,
        path: String?,
        query: String?,
        ref: String?,
    ): URL =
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
            rebuildFromParts(protocol, hostPort, buildFile(path, query, ref))
        }

    /**
     * Builds an authority-less `URL` (`authority == ""`, [hasNoAuthority] `true` for `http`/`https`)
     * carrying [path], optional [query], and optional [ref].
     */
    @JvmSynthetic
    internal fun withoutAuthority(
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
        val capacity =
            (path?.length ?: 0) +
                (if (query != null) query.length + 1 else 0) +
                (if (ref != null) ref.length + 1 else 0)
        return buildString(capacity) {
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
     * re-parse reads with host `h`.
     */
    @JvmSynthetic
    internal fun hasNoAuthority(url: URL): Boolean = isHttpScheme(url.protocol) && url.authority.isNullOrEmpty()

    /**
     * Returns `true` when [url] has a non-empty authority paired with a non-empty path that does
     * not begin with `'/'` (violating RFC 3986 §3.3 `path-abempty`). `java.net.URL.toExternalForm()`
     * and `toURI()` concatenate authority and path verbatim in that state, fusing path text such as
     * `@evil.example/steal` or `.evil.example/steal` into the authority (TRUST-1, TRUST-3,
     * TRANSPORT-38, OBS-11, OBS-16).
     */
    @JvmSynthetic
    internal fun hasFusedAuthorityPath(url: URL): Boolean {
        val path = url.path
        return !url.authority.isNullOrEmpty() && !path.isNullOrEmpty() && !path.startsWith("/")
    }

    /**
     * Returns `true` iff [authority] is non-null and contains an embedded URI delimiter (`'?'`,
     * `'#'`, `'/'`, or `'\\'`), ASCII whitespace, or an ASCII control character (`<= ' '` or
     * `'\u007f'`). Serializing such an authority via `toExternalForm()` or `toURI()` terminates,
     * splits, or shifts the authority in downstream parsers (TRUST-1, TRUST-3, TRANSPORT-38,
     * OBS-11, OBS-16).
     */
    @JvmSynthetic
    internal fun hasAuthorityDelimiter(authority: String?): Boolean =
        !authority.isNullOrEmpty() && hasAuthorityDelimiter(authority, 0, authority.length)

    /**
     * Zero-allocation slice overload of [hasAuthorityDelimiter] scanning `text[start until end]`.
     */
    @JvmSynthetic
    internal fun hasAuthorityDelimiter(
        text: String,
        start: Int,
        end: Int,
    ): Boolean {
        for (i in start until end) {
            if (isAuthorityDelimiterOrControl(text[i])) {
                return true
            }
        }
        return false
    }

    private fun isAuthorityDelimiterOrControl(c: Char): Boolean =
        when (c) {
            '?', '#', '/', '\\', ASCII_DEL -> true
            else -> c <= ' '
        }

    /**
     * Returns `true` when [url] is an `http` or `https` URL with no authority ([hasNoAuthority]),
     * pairs a non-empty authority with a non-slash path ([hasFusedAuthorityPath]), or holds an
     * embedded delimiter (`'?'`, `'#'`, `'/'`, or `'\\'`), ASCII whitespace, or a control character
     * in its authority ([hasAuthorityDelimiter]). Public in the internal tier for the transports.
     */
    public fun hasMalformedAuthorityOrPath(url: URL): Boolean =
        hasNoAuthority(url) || hasFusedAuthorityPath(url) || hasAuthorityDelimiter(url.authority)

    /**
     * Validates that [url] has a non-empty authority (for `http`/`https`), a slash-prefixed path
     * when an authority is present, and no authority-embedded delimiter (`'?'`, `'#'`, `'/'`, or
     * `'\\'`), ASCII whitespace, or control character, throwing [IllegalArgumentException] with
     * only the origin or `"[malformed url]"` on violation (TRANSPORT-38, XCUT-19). Public in the
     * internal tier for the transports.
     *
     * @param kind label included in the rejection message (for example `"URL"` or `"URI"`).
     * @throws IllegalArgumentException if [url] fails any authority or path boundary check.
     */
    public fun requireValidAuthorityAndPath(
        url: URL,
        kind: String = "URL",
    ) {
        require(!hasNoAuthority(url)) { "Unsupported request $kind (missing host): ${UrlRedactor.origin(url)}" }
        require(!hasFusedAuthorityPath(url)) {
            "Unsupported request $kind (authority-bearing path must start with '/'): ${UrlRedactor.origin(url)}"
        }
        require(!hasAuthorityDelimiter(url.authority)) {
            "Unsupported request $kind (invalid delimiter or control char in authority): ${UrlRedactor.origin(url)}"
        }
    }

    /**
     * Returns `true` when `text[hostStart until authEnd]` holds a `':'` or bracket that is neither
     * a valid numeric port (or empty RFC 3986 port) nor a valid bracketed RFC 3986 §3.2.2 IPv6
     * literal (with optional RFC 6874 §2 `%25` zone ID and optional port), catching
     * credential-shaped or malformed authorities such as `https://user:SECRET_PASS`,
     * `https://[user:SECRET_PW]/x`, `https://[::1:SECRET_IPV6]/x`, `foo[bar]:443`, or `foo]bar`.
     *
     * @param allowLeadingPlus when `true`, accepts a signed positive port such as `:+443` that
     *   `java.net.URL` already parsed (used by [UrlRedactor] so valid `URL` instances are not
     *   collapsed to `"[malformed url]"`). Strict RFC 3986 callers pass `false`.
     */
    @JvmSynthetic
    internal fun hasInvalidAuthorityColon(
        text: String,
        hostStart: Int,
        authEnd: Int,
        allowLeadingPlus: Boolean = false,
    ): Boolean {
        if (hostStart >= authEnd) {
            return false
        }
        if (text[hostStart] == '[') {
            return !isValidBracketedIpv6HostPort(text, hostStart, authEnd, allowLeadingPlus)
        }
        var colon = -1
        for (i in hostStart until authEnd) {
            val c = text[i]
            if (c == '[' || c == ']') {
                return true
            }
            if (c == ':' && colon < 0) {
                colon = i
            }
        }
        return colon >= 0 && !isValidPortSlice(text, colon + 1, authEnd, allowLeadingPlus)
    }

    private fun isValidBracketedIpv6HostPort(
        text: String,
        hostStart: Int,
        authEnd: Int,
        allowLeadingPlus: Boolean,
    ): Boolean {
        val close = indexOfChar(text, ']', hostStart + 1, authEnd)
        if (close <= hostStart + 1 || !isIpv6LiteralContent(text, hostStart + 1, close)) {
            return false
        }
        return when {
            close + 1 == authEnd -> true
            text[close + 1] != ':' -> false
            else -> isValidPortSlice(text, close + 2, authEnd, allowLeadingPlus)
        }
    }

    private fun isValidPortSlice(
        text: String,
        start: Int,
        end: Int,
        allowLeadingPlus: Boolean,
    ): Boolean {
        if (start >= end) {
            return true
        }
        val digitsStart = if (allowLeadingPlus && text[start] == '+' && start + 1 < end) start + 1 else start
        return allAsciiDigits(text, digitsStart, end)
    }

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

private const val ZONE_PREFIX_LENGTH: Int = 3
private const val PCT_ENCODED_LENGTH: Int = 3
private const val IPV6_MAX_GROUPS: Int = 8
private const val IPV6_H16_MAX_CHARS: Int = 4
private const val IPV4_OCTETS: Int = 4
private const val DECIMAL_BASE: Int = 10
private const val MAX_IPV4_OCTET: Int = 255

/**
 * Validates `text[start until end]` as a strict RFC 3986 §3.2.2 `IPv6address` with an optional
 * RFC 6874 §2 `"%25" ZoneID` suffix (`ZoneID = 1*( unreserved / pct-encoded )`). Zero allocation.
 */
@OptIn(InternalDexpaceApi::class)
private fun isIpv6LiteralContent(
    text: String,
    start: Int,
    end: Int,
): Boolean {
    val pct = UrlSyntax.indexOfChar(text, '%', start, end)
    val addrEnd =
        if (pct >= 0) {
            if (!isValidZoneIdSuffix(text, pct, end)) {
                return false
            }
            pct
        } else {
            end
        }
    return isValidIpv6Address(text, start, addrEnd)
}

private fun isValidZoneIdSuffix(
    text: String,
    pct: Int,
    end: Int,
): Boolean {
    if (pct + ZONE_PREFIX_LENGTH >= end || text[pct + 1] != '2' || text[pct + 2] != '5') {
        return false
    }
    var i = pct + ZONE_PREFIX_LENGTH
    while (i < end) {
        val c = text[i]
        if (c == '%') {
            if (i + 2 >= end || !isHexDigit(text[i + 1]) || !isHexDigit(text[i + 2])) {
                return false
            }
            i += PCT_ENCODED_LENGTH
        } else if (isUnreservedChar(c)) {
            i++
        } else {
            return false
        }
    }
    return true
}

private fun isValidIpv6Address(
    text: String,
    start: Int,
    end: Int,
): Boolean {
    if (start >= end) {
        return false
    }
    var i = start
    var compressed = false
    if (text[i] == ':') {
        if (i + 1 >= end || text[i + 1] != ':') {
            return false
        }
        compressed = true
        i += 2
        if (i == end) {
            return true
        }
    }
    return scanIpv6Groups(text, i, end, compressed)
}

private fun scanIpv6Groups(
    text: String,
    start: Int,
    end: Int,
    initialCompressed: Boolean,
): Boolean {
    var i = start
    var groups = 0
    var compressed = initialCompressed
    var valid = true
    while (valid && i < end) {
        val tokenStart = i
        var sawDot = false
        while (i < end && text[i] != ':') {
            if (text[i] == '.') {
                sawDot = true
            }
            i++
        }
        if (sawDot) {
            valid = i == end && isValidIpv4Address(text, tokenStart, i)
            groups += 2
        } else {
            valid = isValidH16(text, tokenStart, i)
            groups++
        }
        if (valid && i < end) {
            val next = advanceIpv6Separator(text, i, end, compressed)
            if (next < 0) {
                valid = false
            } else {
                if (next - i == 2) {
                    compressed = true
                }
                i = next
            }
        }
    }
    return valid && if (compressed) groups < IPV6_MAX_GROUPS else groups == IPV6_MAX_GROUPS
}

private fun isValidH16(
    text: String,
    start: Int,
    end: Int,
): Boolean {
    val len = end - start
    if (len !in 1..IPV6_H16_MAX_CHARS) {
        return false
    }
    for (i in start until end) {
        if (!isHexDigit(text[i])) {
            return false
        }
    }
    return true
}

private fun advanceIpv6Separator(
    text: String,
    colonIndex: Int,
    end: Int,
    alreadyCompressed: Boolean,
): Int {
    val afterFirst = colonIndex + 1
    if (afterFirst >= end) {
        return -1
    }
    if (text[afterFirst] != ':') {
        return afterFirst
    }
    val afterSecond = afterFirst + 1
    return if (alreadyCompressed || (afterSecond < end && text[afterSecond] == ':')) -1 else afterSecond
}

private fun isValidIpv4Address(
    text: String,
    start: Int,
    end: Int,
): Boolean {
    var i = start
    var octets = 0
    while (i < end && octets < IPV4_OCTETS) {
        val next = readIpv4OctetEnd(text, i, end)
        if (next < 0) {
            return false
        }
        octets++
        i = next
        if (i < end) {
            if (text[i] != '.' || i + 1 >= end) {
                return false
            }
            i++
        }
    }
    return octets == IPV4_OCTETS && i == end
}

private fun readIpv4OctetEnd(
    text: String,
    start: Int,
    end: Int,
): Int {
    var i = start
    var value = 0
    while (i < end && text[i] != '.') {
        val c = text[i]
        if (c !in '0'..'9') {
            return -1
        }
        value = value * DECIMAL_BASE + (c - '0')
        if (value > MAX_IPV4_OCTET) {
            return -1
        }
        i++
    }
    val digits = i - start
    return if (digits == 0 || (digits > 1 && text[start] == '0')) -1 else i
}

private fun isHexDigit(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

private fun isUnreservedChar(c: Char): Boolean =
    c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '-' || c == '.' || c == '_' || c == '~'
