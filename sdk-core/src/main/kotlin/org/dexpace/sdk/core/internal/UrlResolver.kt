/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.client.HttpTransport
import java.net.MalformedURLException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL

/**
 * Shared RFC 3986 reference resolver and followable-link validator used by `Redirect`, `Paginator`,
 * and `UrlCorpusTest` (SD-59, REDIR-14, REDIR-18, REDIR-31, PAGE-19, TRANSPORT-38).
 */
internal object UrlResolver {
    private const val MIN_PORT: Int = 1
    private const val MAX_PORT: Int = 65535
    private const val NETWORK_PATH_PREFIX: String = "//"
    private const val PREFIX_UP: String = "../"
    private const val PREFIX_CURRENT: String = "./"
    private const val PREFIX_SLASH_CURRENT: String = "/./"
    private const val PREFIX_SLASH_UP: String = "/../"
    private const val SLASH_DOT: String = "/."
    private const val SLASH_DOT_DOT: String = "/.."
    private const val DELIMITER_CAPACITY_SLACK: Int = 6

    internal sealed class LinkResolution {
        internal class Resolved(
            val rawUrl: URL,
            val strippedUrl: URL,
        ) : LinkResolution()

        internal class Unresolvable(
            val reason: String,
        ) : LinkResolution()
    }

    /**
     * Resolves [reference] against [base] per RFC 3986 §5.2.2 and §5.2.4, returning `null` when
     * `java.net.URL` refuses the resulting spelling (e.g. an unparseable port or unknown scheme),
     * when a relative reference holds a colon in its first path segment, or when a non-network-path
     * relative reference is resolved against a malformed [base]
     * ([UrlSyntax.hasMalformedAuthorityOrPath] is `true`).
     *
     * Absolute references (those beginning with a valid RFC 3986 scheme followed by `':'`) are
     * parsed as written without dot-segment removal (REDIR-14). Relative references — including
     * network-path references (`//…`), empty-authority spellings (`///…`, `////…`), absolute-path
     * references, relative-path references, query-only references (`?…`), and fragment-only
     * references (`#…`) — follow RFC 3986 §5.2.2–§5.2.4 exactly.
     */
    @JvmSynthetic
    internal fun resolveReference(
        base: URL,
        reference: String,
    ): URL? =
        try {
            when {
                hasScheme(reference) -> URL(reference)
                // RFC 3986 §4.2: a relative-path reference's first segment holds no colon, so a
                // colon there without a valid scheme before it makes the reference invalid, as
                // `java.net.URI` judges it (REDIR-18, PAGE-19).
                hasColonInFirstSegment(reference) -> null
                else -> resolveRelative(base, reference)
            }
        } catch (_: MalformedURLException) {
            null
        }

    /**
     * Resolves [reference] against [base] and validates that the target can be followed as an
     * `http`/`https` link:
     * 1. [resolveReference] succeeds (`java.net.URL` accepts the resolved spelling and, for
     *    non-network-path relative references, [base] is not malformed under
     *    [UrlSyntax.hasMalformedAuthorityOrPath]).
     * 2. `java.net.URI` accepts the resolved text with userinfo still present (rejecting spaces,
     *    backslashes, and other characters outside `URI` syntax identically across JDK versions).
     * 3. The scheme is `http` or `https` (REDIR-31).
     * 4. After stripping userinfo via [UrlSyntax.stripUserinfo], the host is non-empty and any
     *    explicit port is in `1..65535`.
     * 5. When [transport] is non-null, [HttpTransport.canSend] returns `true` for the stripped URL.
     */
    @Suppress("ReturnCount")
    @JvmSynthetic
    internal fun resolveHttpTarget(
        base: URL,
        reference: String,
        transport: HttpTransport? = null,
    ): LinkResolution {
        val resolved = resolveReference(base, reference) ?: return LinkResolution.Unresolvable("MalformedURLException")
        try {
            URI(resolved.toExternalForm())
        } catch (_: URISyntaxException) {
            return LinkResolution.Unresolvable("URISyntaxException")
        }
        if (!UrlSyntax.isHttpScheme(resolved.protocol)) {
            return LinkResolution.Unresolvable("UnsupportedScheme")
        }
        val stripped =
            try {
                UrlSyntax.stripUserinfo(resolved)
            } catch (_: MalformedURLException) {
                return LinkResolution.Unresolvable("MalformedURLException")
            }
        if (stripped.host.isNullOrEmpty()) {
            return LinkResolution.Unresolvable("EmptyHost")
        }
        val port = stripped.port
        if (port != -1 && port !in MIN_PORT..MAX_PORT) {
            return LinkResolution.Unresolvable("InvalidPort")
        }
        if (transport != null && !transport.canSend(stripped)) {
            return LinkResolution.Unresolvable("TransportCannotSend")
        }
        return LinkResolution.Resolved(rawUrl = resolved, strippedUrl = stripped)
    }

    private fun resolveRelative(
        base: URL,
        reference: String,
    ): URL? {
        val hashIdx = reference.indexOf('#')
        val beforeFrag = if (hashIdx >= 0) reference.substring(0, hashIdx) else reference
        val refFragment = if (hashIdx >= 0) reference.substring(hashIdx + 1) else null

        val queryIdx = beforeFrag.indexOf('?')
        val beforeQuery = if (queryIdx >= 0) beforeFrag.substring(0, queryIdx) else beforeFrag
        val refQuery = if (queryIdx >= 0) beforeFrag.substring(queryIdx + 1) else null

        if (beforeQuery.startsWith(NETWORK_PATH_PREFIX)) {
            return resolveNetworkPath(base.protocol, beforeQuery, refQuery, refFragment)
        }
        if (UrlSyntax.hasMalformedAuthorityOrPath(base)) {
            return null
        }
        val targetPath =
            when {
                beforeQuery.isEmpty() -> base.path.orEmpty()
                beforeQuery.startsWith("/") -> removeDotSegments(beforeQuery)
                else -> removeDotSegments(mergePath(base, beforeQuery))
            }
        val targetQuery = if (beforeQuery.isEmpty()) refQuery ?: base.query else refQuery
        return buildResolvedUrl(base.protocol, base.authority, targetPath, targetQuery, refFragment)
    }

    private fun resolveNetworkPath(
        protocol: String,
        beforeQuery: String,
        query: String?,
        fragment: String?,
    ): URL {
        val slashIdx = beforeQuery.indexOf('/', startIndex = NETWORK_PATH_PREFIX.length)
        val authority: String
        val path: String
        if (slashIdx >= 0) {
            authority = beforeQuery.substring(NETWORK_PATH_PREFIX.length, slashIdx)
            path = removeDotSegments(beforeQuery.substring(slashIdx))
        } else {
            authority = beforeQuery.substring(NETWORK_PATH_PREFIX.length)
            path = ""
        }
        return buildResolvedUrl(protocol, authority, path, query, fragment)
    }

    private fun buildResolvedUrl(
        protocol: String,
        authority: String?,
        path: String,
        query: String?,
        fragment: String?,
    ): URL {
        // Build empty/absent-authority results directly via UrlSyntax.withoutAuthority rather than
        // string-assembling `scheme://` or `scheme:` onto a path (which would promote a non-slash
        // path or a `//`-prefixed path from `////h/p` into an authority host).
        if (authority.isNullOrEmpty()) {
            return UrlSyntax.withoutAuthority(protocol = protocol, path = path, query = query, ref = fragment)
        }
        return URL(assembleUrl(protocol, authority, path, query, fragment))
    }

    private fun mergePath(
        base: URL,
        refPath: String,
    ): String {
        val basePath = base.path.orEmpty()
        if (base.authority != null && basePath.isEmpty()) {
            return "/$refPath"
        }
        val lastSlash = basePath.lastIndexOf('/')
        return if (lastSlash >= 0) {
            basePath.substring(0, lastSlash + 1) + refPath
        } else {
            refPath
        }
    }

    /**
     * Removes `.` and `..` path segments per RFC 3986 §5.2.4, walking [path] by index so each step
     * costs only the segment it consumes: a server sends the path, in a `Location` or `Link`, and
     * copying the remainder at each step made a 256 KiB one take tens of seconds.
     */
    @JvmSynthetic
    internal fun removeDotSegments(path: String): String {
        if (path.indexOf('.') < 0) {
            return path
        }
        val end = path.length
        val output = StringBuilder(end)
        var i = 0
        while (i < end) {
            val rest = end - i
            when {
                // A: drop a leading "../" or "./".
                path.startsWith(PREFIX_UP, i) -> i += PREFIX_UP.length
                path.startsWith(PREFIX_CURRENT, i) -> i += PREFIX_CURRENT.length
                // B: "/./" and a final "/." become "/".
                path.startsWith(PREFIX_SLASH_CURRENT, i) -> i += PREFIX_SLASH_CURRENT.length - 1
                rest == SLASH_DOT.length && path.startsWith(SLASH_DOT, i) -> {
                    output.append('/')
                    i = end
                }
                // C: "/../" and a final "/.." become "/" and drop the last output segment.
                path.startsWith(PREFIX_SLASH_UP, i) -> {
                    i += PREFIX_SLASH_UP.length - 1
                    popLastSegment(output)
                }
                rest == SLASH_DOT_DOT.length && path.startsWith(SLASH_DOT_DOT, i) -> {
                    popLastSegment(output)
                    output.append('/')
                    i = end
                }
                // D: a remaining "." or "..".
                (rest == 1 && path[i] == '.') || (rest == 2 && path.startsWith("..", i)) -> i = end
                // E: move the first segment, with its leading "/", to the output.
                else -> {
                    val nextSlash = path.indexOf('/', if (path[i] == '/') i + 1 else i)
                    val segmentEnd = if (nextSlash < 0) end else nextSlash
                    output.append(path, i, segmentEnd)
                    i = segmentEnd
                }
            }
        }
        return output.toString()
    }

    private fun popLastSegment(output: StringBuilder) {
        val lastSlash = output.lastIndexOf("/")
        if (lastSlash >= 0) {
            output.setLength(lastSlash)
        } else {
            output.setLength(0)
        }
    }

    private fun assembleUrl(
        scheme: String,
        authority: String,
        path: String,
        query: String?,
        fragment: String?,
    ): String {
        val capacity =
            scheme.length +
                authority.length +
                path.length +
                (query?.length ?: 0) +
                (fragment?.length ?: 0) +
                DELIMITER_CAPACITY_SLACK
        return buildString(capacity) {
            append(scheme).append("://").append(authority).append(path)
            if (query != null) {
                append('?').append(query)
            }
            if (fragment != null) {
                append('#').append(fragment)
            }
        }
    }

    private fun hasScheme(ref: String): Boolean {
        val colon = ref.indexOf(':')
        return colon > 0 && UrlSyntax.isValidScheme(ref, colon)
    }

    private fun hasColonInFirstSegment(ref: String): Boolean {
        for (c in ref) {
            when (c) {
                ':' -> return true
                '/', '?', '#' -> return false
            }
        }
        return false
    }
}
