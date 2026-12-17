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
     * Returns `true` when [a] or [b] has no origin, or when they differ in scheme, host, or
     * effective port (the RFC 6454 origin tuple), as `REDIR-8` in `docs/product-spec.md` judges
     * a redirect.
     *
     * A URL has no origin when it has no authority or host, or when its authority holds more
     * than one `@` or a character outside RFC 3986 §3.2's authority characters: `java.net.URL`
     * and a transport can split such an authority differently, so the host compared here would
     * not be the one the request reaches. OkHttp ends an authority at a `\`, which
     * `java.net.URL` keeps in the userinfo on JDK 8 and 11, and reads the host after the last
     * `@`, where JDK 8 before 8u121 reads it after the first. That check is what makes a host
     * spelled with a non-ASCII letter (`ı`, `İ`, `ſ`, `K`) cross-origin: it refuses every
     * non-ASCII authority, so such a URL is cross-origin to every URL, one spelled alike
     * included, and no IDNA conversion is attempted.
     *
     * Scheme and host are compared folding ASCII `A`–`Z` alone. That fold changes no verdict
     * today, as `java.net.URL` lowercases the scheme and the authority check admits only ASCII,
     * but `String.equals(ignoreCase = true)` folds `ı`, `İ`, `ſ` and `K` onto ASCII letters, so
     * it would trust a lookalike host were that check ever relaxed.
     */
    fun isCrossOrigin(
        a: URL,
        b: URL,
    ): Boolean {
        if (!hasOrigin(a) || !hasOrigin(b)) return true
        if (!asciiEqualsIgnoreCase(a.protocol, b.protocol)) return true
        if (!asciiEqualsIgnoreCase(a.host, b.host)) return true
        return effectivePort(a) != effectivePort(b)
    }

    /** Returns `true` when [request] carries the cross-origin marker header. */
    fun isMarked(request: Request): Boolean = request.headers.contains(MARKER_HEADER)

    /** Returns a copy of [headers] with the marker header removed. */
    fun strip(headers: Headers): Headers = headers.newBuilder().remove(MARKER_HEADER).build()

    private fun hasOrigin(url: URL): Boolean {
        val authority = url.authority
        if (authority.isNullOrEmpty() || url.host.isNullOrEmpty()) return false
        // java.net.URL reads no host for an authority with two '@' from JDK 8u121 on, but JDK 8
        // before it reads the host after the first '@', and URL(protocol, host, port, file)
        // keeps an '@' in the host on JDK 8 and 11, while OkHttp reads it after the last '@'.
        return authority.count { it == '@' } <= 1 && authority.all(::isRfc3986AuthorityChar)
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
     * `pct-encoded`, `sub-delims`, the `:` before a port and inside userinfo or an IP literal, the
     * `@` ending the userinfo, and the `[` `]` around an IP literal.
     */
    private const val AUTHORITY_PUNCTUATION: String = "-._~%!$&'()*+,;=:@[]"
}
