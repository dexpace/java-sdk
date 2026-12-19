/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.legacy.steps

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.UrlAuthority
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
 * the request continues downstream — so it never reaches the wire through a pipeline with an
 * auth step. A pipeline with none, such as `HttpPipeline.standard`'s, forwards it to the
 * transport (#219). A user-supplied `Location` cannot forge the marker into a leak: the marker
 * only *suppresses* stamping; it never *causes* a credential to be sent.
 */
internal object CrossOriginRedirectMarker {
    /**
     * Private, SDK-internal request header set by [DefaultRedirectStep] on a cross-origin
     * re-issue and consumed (then removed) by [AuthStep]. The unconditional strip in
     * [AuthStep.process] keeps it from the transport in a pipeline with an auth step; a pipeline
     * with none forwards it (#219).
     */
    const val MARKER_HEADER: String = "X-Dexpace-Internal-Cross-Origin-Redirect"

    /** Marker value; the presence of the header is what matters, the value is informational. */
    const val MARKER_VALUE: String = "1"

    /**
     * Returns `true` when a redirect from the seed [a] to [b] is cross-origin, as `REDIR-8` in
     * `docs/product-spec.md` judges it. [b] is same-origin when its scheme matches [a]'s and
     * either its authority is identical to [a]'s non-empty authority, character for character,
     * whatever characters it holds, or both authorities are plain ([UrlAuthority.isPlain]) and
     * name the same host and effective port (the RFC 6454 origin tuple).
     *
     * Both shipped transports parse a URL from its external form, which holds the authority
     * verbatim, and one authority reaches one server under any one deterministic parser: a
     * redirect from `https://bücher.example` to the same authority keeps its credentials. Two
     * authorities that differ are compared by host and port only when both are plain, as
     * `java.net.URL` and a transport can read different hosts from any other
     * ([UrlAuthority.isPlain] says how). That is what makes a host spelled with a non-ASCII letter
     * (`ı`, `İ`, `ſ`, `K`) cross-origin to its ASCII lookalike and to every other spelling, with
     * no IDNA conversion attempted.
     *
     * Scheme and host are compared folding ASCII `A`–`Z` alone. That fold changes no verdict
     * today, as `java.net.URL` lowercases the scheme and a plain authority is ASCII, but
     * `String.equals(ignoreCase = true)` folds `ı`, `İ`, `ſ` and `K` onto ASCII letters, so it
     * would trust a lookalike host were the plain-authority check ever relaxed.
     */
    fun isCrossOrigin(
        a: URL,
        b: URL,
    ): Boolean {
        if (!asciiEqualsIgnoreCase(a.protocol, b.protocol)) return true
        return !hasIdenticalAuthority(a, b) && !hasSameHostAndPort(a, b)
    }

    /** Returns `true` when [request] carries the cross-origin marker header. */
    fun isMarked(request: Request): Boolean = request.headers.contains(MARKER_HEADER)

    /** Returns a copy of [headers] with the marker header removed. */
    fun strip(headers: Headers): Headers = headers.newBuilder().remove(MARKER_HEADER).build()

    /**
     * An absent or empty authority is never identical to another: OkHttp reads the host of
     * `https:/evil.example/p`, which has none, from its path.
     */
    private fun hasIdenticalAuthority(
        a: URL,
        b: URL,
    ): Boolean {
        val authority = a.authority
        return !authority.isNullOrEmpty() && authority == b.authority
    }

    private fun hasSameHostAndPort(
        a: URL,
        b: URL,
    ): Boolean =
        UrlAuthority.isPlain(a) &&
            UrlAuthority.isPlain(b) &&
            asciiEqualsIgnoreCase(a.host, b.host) &&
            effectivePort(a) == effectivePort(b)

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
}
