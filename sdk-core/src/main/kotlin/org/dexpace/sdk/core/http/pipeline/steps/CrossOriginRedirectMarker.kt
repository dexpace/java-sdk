/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.steps

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.request.Request
import java.net.URL

/**
 * Internal coordination point between the REDIRECT and AUTH pillar stages.
 *
 * The REDIRECT stage (order 100) wraps the AUTH stage (order 400): when [DefaultRedirectStep]
 * re-issues a request against a `Location` URL, that re-issued request flows back through the
 * AUTH step, which would otherwise unconditionally re-stamp the caller's credential. On a
 * **cross-origin** redirect that re-stamp would leak the bearer/key credential to a
 * server-chosen foreign host — exactly the leak the redirect step's `Authorization` strip is
 * meant to prevent.
 *
 * To close that gap without giving [Request] a generic attribute bag, the redirect step tags a
 * cross-origin re-issued request with a private sentinel header ([MARKER_HEADER]). The shipped
 * [AuthStep] base recognises the marker, skips credential stamping, and strips the marker before
 * the request continues downstream — so it never reaches the wire. A user-supplied `Location`
 * cannot forge the marker into a leak: the marker only *suppresses* stamping; it never *causes* a
 * credential to be sent.
 */
internal object CrossOriginRedirectMarker {
    /**
     * Private, SDK-internal request header set by [DefaultRedirectStep] on a cross-origin
     * re-issue and consumed (then removed) by [AuthStep]. The `X-Dexpace-Internal-` prefix and
     * the unconditional strip in [AuthStep.process] guarantee it never escapes to a transport.
     */
    const val MARKER_HEADER: String = "X-Dexpace-Internal-Cross-Origin-Redirect"

    /** Marker value; the presence of the header is what matters, the value is informational. */
    const val MARKER_VALUE: String = "1"

    /**
     * Returns `true` when [a] and [b] differ in scheme, host, or effective port (the RFC 6454
     * origin tuple), or when either URL has no valid RFC 3986 authority/host. Scheme and host
     * comparison use ASCII-only case folding so non-ASCII lookalike hosts (`ı`, `İ`, `ſ`, `K`)
     * are never treated as same-origin with ASCII hosts. IDNA normalisation of
     * application-supplied URLs is deliberately out of scope here.
     */
    fun isCrossOrigin(
        a: URL,
        b: URL,
    ): Boolean {
        if (!hasValidOrigin(a) || !hasValidOrigin(b)) return true
        if (!asciiEqualsIgnoreCase(a.protocol, b.protocol)) return true
        if (!asciiEqualsIgnoreCase(a.host, b.host)) return true
        return effectivePort(a) != effectivePort(b)
    }

    /** Returns `true` when [request] carries the cross-origin marker header. */
    fun isMarked(request: Request): Boolean = request.headers.contains(MARKER_HEADER)

    /** Returns a copy of [headers] with the marker header removed. */
    fun strip(headers: Headers): Headers = headers.newBuilder().remove(MARKER_HEADER).build()

    private fun hasValidOrigin(url: URL): Boolean {
        val authority = url.authority
        // The empty-host test also refuses an authority holding two '@', as java.net.URL reads
        // no host for one (JDK 8u514, 11.0.33 and 21.0.13), so no '@' is counted.
        if (authority.isNullOrEmpty() || url.host.isNullOrEmpty()) return false
        return authority.all(::isRfc3986AuthorityChar)
    }

    /**
     * True if [ch] may appear in an RFC 3986 §3.2 authority: an ASCII letter or digit, or one of
     * the [AUTHORITY_PUNCTUATION] characters.
     */
    private fun isRfc3986AuthorityChar(ch: Char): Boolean =
        ch in 'a'..'z' ||
            ch in 'A'..'Z' ||
            ch in '0'..'9' ||
            ch in AUTHORITY_PUNCTUATION

    private fun asciiEqualsIgnoreCase(
        a: String,
        b: String,
    ): Boolean {
        if (a.length != b.length) return false
        for (i in a.indices) {
            if (asciiLower(a[i]) != asciiLower(b[i])) return false
        }
        return true
    }

    private fun asciiLower(ch: Char): Char = if (ch in 'A'..'Z') (ch.code + ASCII_CASE_DELTA).toChar() else ch

    private fun effectivePort(url: URL): Int = if (url.port == -1) url.defaultPort else url.port

    private const val ASCII_CASE_DELTA: Int = 'a'.code - 'A'.code

    /**
     * The punctuation RFC 3986 §3.2 allows in an authority: `unreserved`'s `-._~`, the `%` of
     * `pct-encoded`, `sub-delims`, the `:` before a port or inside userinfo, the `@` ending the
     * userinfo, and the `[` `]` around an IP literal.
     */
    private const val AUTHORITY_PUNCTUATION: String = "-._~%!$&'()*+,;=:@[]"
}
