/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlParts
import java.net.MalformedURLException
import java.net.URL

/**
 * Normalized RFC 6454 origin tuple `(scheme, host, effectivePort)` for trusted-origin comparison
 * (SD-40, TRUST-1).
 *
 * Comparison uses ASCII-only case folding (`A`..`Z` to `a`..`z`) on scheme and host, with the
 * scheme's default port (`80` for `http`, `443` for `https`) filled in when omitted. No Unicode
 * case folding, no IDNA conversion, no trailing-dot removal, and no IP canonicalization are
 * performed.
 *
 * A URL whose authority is absent/empty, has an empty host, pairs a non-empty authority with a
 * non-empty path not starting with `'/'` (RFC 3986 §3.3 `path-abempty`), contains any character
 * outside RFC 3986 §3.2's authority character set, contains more than one `'@'`, or has a port
 * containing any non-digit character has no origin (`of(url) == null`). Such a URL is trusted ONLY
 * when its authority is non-empty, its path boundary is valid, its scheme matches the trust root's
 * (ASCII case-insensitively), and its raw authority is identical character-for-character to the
 * trust root's.
 */
internal class Origin private constructor(
    val scheme: String,
    val host: String,
    val port: Int,
) {
    /**
     * Zero-allocation match against [url] assuming [hasValidOrigin] already succeeded for [url].
     */
    fun matchesValidUrl(url: URL): Boolean =
        UrlParts.asciiEqualsIgnoreCase(scheme, url.protocol) &&
            UrlParts.asciiEqualsIgnoreCase(host, url.host) &&
            port == effectivePort(url.protocol, url.port)

    /** Returns the canonical `scheme://host` (or `scheme://host:port` for non-default ports). */
    fun toOriginString(): String =
        if (port == defaultPort(scheme)) {
            "$scheme://$host"
        } else {
            "$scheme://$host:$port"
        }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is Origin && scheme == other.scheme && host == other.host && port == other.port)

    override fun hashCode(): Int {
        var result = scheme.hashCode()
        result = HASH_MULTIPLIER * result + host.hashCode()
        result = HASH_MULTIPLIER * result + port
        return result
    }

    override fun toString(): String = toOriginString()

    companion object {
        private const val HTTP_DEFAULT_PORT: Int = 80
        private const val HTTPS_DEFAULT_PORT: Int = 443
        private const val MIN_PORT: Int = 1
        private const val MAX_PORT: Int = 65535
        private const val HASH_MULTIPLIER: Int = 31
        private const val ASCII_CASE_DELTA: Int = 'a'.code - 'A'.code

        /**
         * Returns `true` iff [url] has a valid RFC 3986 authority, valid authority/path boundary,
         * and non-empty host that yields an origin tuple under SD-40. Allocates nothing.
         */
        fun hasValidOrigin(url: URL): Boolean {
            if (UrlParts.hasFusedAuthorityPath(url)) {
                return false
            }
            val authority = url.authority
            val host = url.host
            if (authority.isNullOrEmpty() || host.isNullOrEmpty() || host.indexOf('@') >= 0) {
                return false
            }
            val lastAt = scanAuthority(authority)
            if (lastAt == INVALID_AUTHORITY) {
                return false
            }
            val hostStart = lastAt + 1
            return hostStart < authority.length && hasValidPortSyntax(authority, hostStart)
        }

        /**
         * Extracts the normalized [Origin] of [url], or `null` when [url] has no valid origin
         * under SD-40.
         */
        fun of(url: URL): Origin? {
            if (!hasValidOrigin(url)) {
                return null
            }
            val scheme = asciiLowercase(url.protocol)
            return Origin(
                scheme = scheme,
                host = asciiLowercase(url.host),
                port = effectivePort(scheme, url.port),
            )
        }

        /**
         * Parses and validates a `trustOrigin(...)` string per SD-40 / TRUST-1:
         * accepts an absolute `http` or `https` URL whose host is non-empty and contains no `'*'`,
         * whose authority passes the RFC 3986 scan, and whose explicit port (if any) is in
         * `1..65535`. Keeps only its origin (ignoring userinfo, path, query, and fragment).
         *
         * @throws IllegalArgumentException if [origin] is not a valid trustable origin.
         */
        fun parseTrustedOrigin(origin: String): Origin {
            // Messages show the input redacted: its userinfo may hold a password (OBS-11).
            val shown = UrlRedactor.redactUrlValue(origin)
            val url =
                try {
                    URL(origin)
                } catch (_: MalformedURLException) {
                    // No cause: its message quotes the origin unredacted (XCUT-19).
                    throw IllegalArgumentException(
                        "Invalid trusted origin '$shown': must be an absolute http or https URL",
                    )
                }
            require(UrlParts.isHttpScheme(url.protocol)) {
                "Invalid trusted origin '$shown': scheme must be http or https"
            }
            require(hasValidOrigin(url)) {
                "Invalid trusted origin '$shown': authority must be a valid RFC 3986 authority with a non-empty host"
            }
            require(url.host.indexOf('*') < 0) {
                "Invalid trusted origin '$shown': wildcard hosts are not supported"
            }
            val port = url.port
            require(port == -1 || port in MIN_PORT..MAX_PORT) {
                "Invalid trusted origin '$shown': port $port is out of range $MIN_PORT..$MAX_PORT"
            }
            val scheme = asciiLowercase(url.protocol)
            return Origin(
                scheme = scheme,
                host = asciiLowercase(url.host),
                port = effectivePort(scheme, port),
            )
        }

        /**
         * Compares the origins of [a] and [b], both of which MUST already pass [hasValidOrigin].
         * Allocates nothing.
         */
        fun originsEqual(
            a: URL,
            b: URL,
        ): Boolean =
            UrlParts.asciiEqualsIgnoreCase(a.protocol, b.protocol) &&
                UrlParts.asciiEqualsIgnoreCase(a.host, b.host) &&
                effectivePort(a.protocol, a.port) == effectivePort(b.protocol, b.port)

        /**
         * Returns `true` iff [target] is trusted against [trustRoot] alone under SD-40:
         * - neither has a fused authority+path boundary, AND
         * - [target] has a non-empty authority identical to [trustRoot]'s non-empty authority AND
         *   their schemes match (ASCII case-insensitively), OR
         * - both have valid origins and their normalized origins are equal.
         *
         * Allocates nothing.
         */
        fun isSameOriginOrIdentity(
            target: URL,
            trustRoot: URL,
        ): Boolean {
            val targetAuth = target.authority
            if (
                targetAuth.isNullOrEmpty() ||
                UrlParts.hasFusedAuthorityPath(target) ||
                UrlParts.hasFusedAuthorityPath(trustRoot)
            ) {
                return false
            }
            val rootAuth = trustRoot.authority
            val sameSchemeAndAuthority =
                !rootAuth.isNullOrEmpty() &&
                    UrlParts.asciiEqualsIgnoreCase(target.protocol, trustRoot.protocol) &&
                    targetAuth == rootAuth
            return sameSchemeAndAuthority ||
                (hasValidOrigin(target) && hasValidOrigin(trustRoot) && originsEqual(target, trustRoot))
        }

        /**
         * Zero-allocation trust check for [call] against [url], covering [call]'s `trustRoot` and
         * the `trustOrigin` entries of [call]'s pipeline plus any ancestor pipeline when running
         * nested or as a side call (SD-40, SD-45, TRUST-1).
         */
        fun isTrusted(
            call: Call,
            url: URL,
        ): Boolean {
            if (url.authority.isNullOrEmpty() || UrlParts.hasFusedAuthorityPath(url)) {
                return false
            }
            val root = call.trustRoot
            if (root != null && isSameOriginOrIdentity(url, root)) {
                return true
            }
            return hasValidOrigin(url) && matchesAnyCallOrigin(call, url)
        }

        private fun matchesAnyCallOrigin(
            call: Call,
            url: URL,
        ): Boolean {
            var cur: Call? = call
            while (cur != null) {
                val origins = cur.plan?.trustedOrigins
                if (origins != null && matchesAnyOrigin(origins, url)) {
                    return true
                }
                cur = cur.parent
            }
            return false
        }

        private fun matchesAnyOrigin(
            origins: Array<Origin>,
            url: URL,
        ): Boolean = origins.any { it.matchesValidUrl(url) }

        /**
         * Formats a redacted target-origin string for `SecretStripped` without leaking userinfo,
         * path, query, or fragment.
         */
        fun redactedTargetOrigin(url: URL): String {
            val valid = of(url)
            if (valid != null) {
                return valid.toOriginString()
            }
            val authority = url.authority
            if (authority.isNullOrEmpty() || UrlParts.hasFusedAuthorityPath(url)) {
                return UrlRedactor.MALFORMED
            }
            val at = UrlParts.userinfoEndIndex(authority)
            val hostPort = if (at >= 0) authority.substring(at + 1) else authority
            return if (hostPort.isEmpty()) {
                UrlRedactor.MALFORMED
            } else {
                "${asciiLowercase(url.protocol)}://$hostPort"
            }
        }

        private const val INVALID_AUTHORITY: Int = -2

        /**
         * Scans [authority] for RFC 3986 §3.2 authority characters and at most one `'@'`.
         * Returns `-1` if no `'@'` is present, the index of the single `'@'` if one is present, or
         * [INVALID_AUTHORITY] if the authority contains an illegal character or more than one `'@'`.
         */
        private fun scanAuthority(authority: String): Int {
            var atIndex = -1
            for (i in 0 until authority.length) {
                val c = authority[i]
                if (!isAuthorityChar(c)) {
                    return INVALID_AUTHORITY
                }
                if (c == '@') {
                    if (atIndex >= 0) {
                        return INVALID_AUTHORITY
                    }
                    atIndex = i
                }
            }
            return atIndex
        }

        private fun hasValidPortSyntax(
            authority: String,
            hostStart: Int,
        ): Boolean =
            if (authority[hostStart] == '[') {
                hasValidBracketedPortSyntax(authority, hostStart)
            } else {
                val colon = authority.indexOf(':', hostStart)
                colon < 0 || UrlParts.allAsciiDigits(authority, colon + 1)
            }

        private fun hasValidBracketedPortSyntax(
            authority: String,
            hostStart: Int,
        ): Boolean {
            val close = authority.indexOf(']', hostStart + 1)
            return when {
                close < 0 -> false
                close + 1 == authority.length -> true
                authority[close + 1] != ':' -> false
                else -> UrlParts.allAsciiDigits(authority, close + 2)
            }
        }

        private fun isAuthorityChar(c: Char): Boolean =
            (c in 'a'..'z') ||
                (c in 'A'..'Z') ||
                (c in '0'..'9') ||
                isAuthoritySymbol(c)

        private fun isAuthoritySymbol(c: Char): Boolean =
            when (c) {
                '-', '.', '_', '~',
                '%', '!', '$', '&',
                '\'', '(', ')', '*',
                '+', ',', ';', '=',
                ':', '[', ']', '@',
                -> true
                else -> false
            }

        private fun effectivePort(
            scheme: String,
            port: Int,
        ): Int = if (port != -1) port else defaultPort(scheme)

        private fun defaultPort(scheme: String): Int =
            when {
                UrlParts.asciiEqualsIgnoreCase(scheme, "http") -> HTTP_DEFAULT_PORT
                UrlParts.asciiEqualsIgnoreCase(scheme, "https") -> HTTPS_DEFAULT_PORT
                else -> -1
            }

        private fun asciiLowercase(s: String): String {
            if (s.none { it in 'A'..'Z' }) {
                return s
            }
            val chars = CharArray(s.length)
            for (i in 0 until s.length) {
                val c = s[i]
                chars[i] = if (c in 'A'..'Z') (c.code + ASCII_CASE_DELTA).toChar() else c
            }
            return String(chars)
        }
    }
}
