/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import java.net.URL

/**
 * The authority check that `CrossOriginRedirectMarker.isCrossOrigin`, which judges a redirect's
 * origin, and `LinkHeaderPaginationStrategy`, which validates a `rel="next"` link, both call.
 */
internal object UrlAuthority {
    /**
     * Returns `true` when [url]'s authority is plain: non-empty, with a non-empty host, at most one
     * `@`, only RFC 3986 §3.2's authority characters (ASCII letters and digits and
     * [AUTHORITY_PUNCTUATION]) and a port of digits alone. `java.net.URL` and a transport can read
     * different hosts from any other authority:
     *
     * - OkHttp reads the host of `https:/evil.example/p`, which has no authority, from its path.
     * - For an authority with two `@`, `java.net.URL` reads an empty host from JDK 8u121 on and the
     *   text after the first `@` before it, and `URL(protocol, host, port, file)` keeps an `@` in
     *   the host before JDK 20, while OkHttp reads the host after the last `@`.
     * - OkHttp ends an authority at a `\`, which `java.net.URL` keeps in the userinfo before
     *   JDK 20. OkHttp maps a non-ASCII host to its own IDNA A-label, where `java.net.IDN` maps
     *   `straße` to `strasse`, and the JDK transport refuses one, as `java.net.URI` reads no host
     *   from it.
     * - `java.net.URL` reads a signed port (`:+443` as 443, `:-1` as no port), which OkHttp reads as
     *   443 or refuses and in which `java.net.URI` finds no host.
     *
     * Refusing an authority here can only make a redirect hop cross-origin or end a pagination
     * walk, so it never adds a credential to a request. The port clause keeps the paginator from
     * following a link OkHttp refuses (`:-1`); for a redirect it can only strip the credentials
     * from a hop to the seed's own server (`:+443`).
     */
    fun isPlain(url: URL): Boolean {
        val authority = url.authority
        if (authority.isNullOrEmpty() || url.host.isNullOrEmpty()) return false
        return authority.count { it == '@' } <= 1 &&
            authority.all(::isRfc3986AuthorityChar) &&
            hasDigitsOnlyPort(authority)
    }

    /**
     * Returns whether the port of [authority], which holds at most one `@` and may have no port or
     * an empty one, is RFC 3986 §3.2.3's `port = *DIGIT`.
     */
    private fun hasDigitsOnlyPort(authority: String): Boolean {
        // After the userinfo and past an IP literal's ']', the port is what follows a ':'.
        val afterHost = authority.substringAfter('@').substringAfterLast(']')
        return afterHost.substringAfter(':', missingDelimiterValue = "").all { it in '0'..'9' }
    }

    private fun isRfc3986AuthorityChar(ch: Char): Boolean =
        ch in 'a'..'z' ||
            ch in 'A'..'Z' ||
            ch in '0'..'9' ||
            ch in AUTHORITY_PUNCTUATION

    /**
     * The punctuation RFC 3986 §3.2 allows in an authority: `unreserved`'s `-._~`, the `%` of
     * `pct-encoded`, `sub-delims`, the `:` before a port and inside userinfo or an IP literal, the
     * `@` ending the userinfo, and the `[` `]` around an IP literal.
     */
    private const val AUTHORITY_PUNCTUATION: String = "-._~%!$&'()*+,;=:@[]"
}
