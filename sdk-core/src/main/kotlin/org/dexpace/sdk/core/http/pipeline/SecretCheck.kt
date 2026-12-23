/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.hasAnySecretQueryParams
import org.dexpace.sdk.core.client.isSecretQueryParam
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.internal.UrlParts
import java.net.MalformedURLException
import java.net.URL
import java.util.Collections

/**
 * Pipeline secret check enforcing trusted-origin credential hygiene (SD-41, TRUST-2, TRUST-3,
 * TRUST-4).
 *
 * Runs inline on every attempt (including auth challenge replays) after Auth and before Logging /
 * Transport with zero coroutine frame allocation. Requests bound for a trusted origin are returned
 * untouched with zero allocation. Requests bound for an untrusted origin have every registered
 * secret header, every registered secret query parameter (matched after UTF-8 percent-decoding and
 * lower-casing via [UrlParts.normalizeQueryParamName], keeping the remaining query byte-exact), and
 * URL userinfo (everything before the authority's last `'@'` via [UrlParts.userinfoEndIndex])
 * stripped. Never throws in the main pipeline.
 */
internal object SecretCheck {
    /**
     * Built-in secret header names stripped from untrusted requests and shared with `Paginator`
     * (SD-41, SD-44, S4 Provisions).
     */
    internal val builtInHeaders: Set<HttpHeaderName> =
        Collections.unmodifiableSet(
            LinkedHashSet(
                listOf(
                    HttpHeaderName.AUTHORIZATION,
                    HttpHeaderName.PROXY_AUTHORIZATION,
                    HttpHeaderName.COOKIE,
                ),
            ),
        )

    /**
     * Inspects [request] against [call]'s trusted set and strips registered secrets when the
     * target origin is untrusted.
     *
     * Allocates nothing when the target is trusted or when an untrusted request carries no secrets.
     */
    internal fun check(
        request: Request,
        call: Call,
        plan: CallPlan,
    ): Request {
        if (Origin.isTrusted(call, request.url)) {
            return request
        }
        if (call.isSideCall && call.hop == 0) {
            rejectUntrustedSideRequest(request, call, plan)
            return request
        }
        if (call.parent == null) {
            return stripUntrusted(
                request = request,
                call = call,
                secretHeaders = plan.secretHeaders,
                secretQueryParamsNormalized = plan.secretQueryParamNames,
            )
        }
        return stripUntrustedWithAncestors(request, call, plan)
    }

    /**
     * Enforces SD-52 rule (1) on a side call's first hop: if an untrusted [request] carries any
     * registered secret header, registered secret query parameter, or URL userinfo (including
     * secrets registered on ancestor pipelines), throws [IllegalStateException] naming the
     * secret(s) and redacted origin (never secret values) and stating either that `trustOrigin(...)`
     * allows it or, for origin-less URLs, that no setting does.
     */
    private fun rejectUntrustedSideRequest(
        request: Request,
        call: Call,
        plan: CallPlan,
    ) {
        val presentHeaders = findPresentSecretHeadersForCall(request, call, plan)
        val url = request.url
        val hasUserinfo = UrlParts.userinfoEndIndex(url.authority) >= 0
        val rawQuery = url.query
        val presentQueryNames =
            if (call.hasAnySecretQueryParams() && !rawQuery.isNullOrEmpty()) {
                findPresentSecretQueryParams(rawQuery) { call.isSecretQueryParam(it) }
            } else {
                null
            }
        if (presentHeaders == null && !hasUserinfo && presentQueryNames == null) {
            return
        }
        val secretNames = formatSecretDescriptions(presentHeaders, presentQueryNames, hasUserinfo)
        val validOrigin = Origin.of(url)
        val message =
            if (validOrigin != null) {
                val originStr = validOrigin.toOriginString()
                "Side request carries registered secret ($secretNames) to untrusted origin '$originStr'; " +
                    "configure trustOrigin(\"$originStr\") on HttpPipeline.Builder to allow it."
            } else {
                val redacted = Origin.redactedTargetOrigin(url)
                "Side request carries registered secret ($secretNames) to untrusted URL '$redacted' " +
                    "which has no valid origin; no trustOrigin setting can allow it."
            }
        error(message)
    }

    private fun formatSecretDescriptions(
        headers: Set<HttpHeaderName>?,
        queryNames: Set<String>?,
        hasUserinfo: Boolean,
    ): String =
        buildList {
            headers?.forEach { add("header '${it.caseSensitiveName}'") }
            queryNames?.forEach { add("query parameter '$it'") }
            if (hasUserinfo) {
                add("URL userinfo")
            }
        }.joinToString(", ")

    private inline fun findPresentSecretQueryParams(
        rawQuery: String,
        isSecret: (String) -> Boolean,
    ): LinkedHashSet<String>? {
        var found: LinkedHashSet<String>? = null
        var cursor = 0
        val length = rawQuery.length
        while (cursor < length) {
            val end = nextQuerySeparator(rawQuery, cursor)
            if (end > cursor) {
                val segment = rawQuery.substring(cursor, end)
                val eq = segment.indexOf('=')
                val encodedName = if (eq < 0) segment else segment.substring(0, eq)
                val normalized = UrlParts.normalizeQueryParamName(encodedName)
                if (isSecret(normalized)) {
                    val set = found ?: LinkedHashSet<String>().also { found = it }
                    set.add(normalized)
                }
            }
            cursor = end + 1
        }
        return found
    }

    /**
     * Strips registered secrets and userinfo from an untrusted [request]. Never throws.
     */
    internal fun stripUntrusted(
        request: Request,
        call: Call,
        secretHeaders: Array<HttpHeaderName>,
        secretQueryParamsNormalized: Set<String>,
    ): Request {
        val removedHeaders = findPresentSecretHeaders(request, secretHeaders)
        val rawQuery = request.url.query
        val queryStrip =
            if (secretQueryParamsNormalized.isNotEmpty() && !rawQuery.isNullOrEmpty()) {
                stripQueryParameters(rawQuery) { it in secretQueryParamsNormalized }
            } else {
                null
            }
        return applyStripping(request, call, removedHeaders, queryStrip)
    }

    private fun stripUntrustedWithAncestors(
        request: Request,
        call: Call,
        plan: CallPlan,
    ): Request {
        val removedHeaders = findPresentSecretHeadersForCall(request, call, plan)
        val rawQuery = request.url.query
        val queryStrip =
            if (call.hasAnySecretQueryParams() && !rawQuery.isNullOrEmpty()) {
                stripQueryParameters(rawQuery) { call.isSecretQueryParam(it) }
            } else {
                null
            }
        return applyStripping(request, call, removedHeaders, queryStrip)
    }

    private fun applyStripping(
        request: Request,
        call: Call,
        removedHeaders: LinkedHashSet<HttpHeaderName>?,
        queryStrip: QueryStripResult?,
    ): Request {
        val url = request.url
        val authority = url.authority
        val atIndex = UrlParts.userinfoEndIndex(authority)
        val hasUserinfo = atIndex >= 0

        if (removedHeaders == null && !hasUserinfo && queryStrip == null) {
            return request
        }

        val cleanedUrl =
            if (hasUserinfo || queryStrip != null) {
                rebuildUrl(url, authority, atIndex, queryStrip)
            } else {
                url
            }
        val cleanedRequest =
            request.newBuilder()
                .apply {
                    if (cleanedUrl !== url) {
                        url(cleanedUrl)
                    }
                    if (removedHeaders != null) {
                        for (header in removedHeaders) {
                            removeHeader(header)
                        }
                    }
                }.build()

        call.emitIfObserved(CoreEvents.SECRET_STRIPPED) {
            SecretStripped(
                callId = call.id,
                headerNames =
                    removedHeaders?.mapTo(LinkedHashSet(removedHeaders.size)) { it.caseSensitiveName }
                        ?: emptySet(),
                queryParameterNames = queryStrip?.removedNames ?: emptySet(),
                targetOrigin = Origin.redactedTargetOrigin(url),
            )
        }
        return cleanedRequest
    }

    private fun findPresentSecretHeadersForCall(
        request: Request,
        call: Call,
        plan: CallPlan,
    ): LinkedHashSet<HttpHeaderName>? {
        if (call.parent == null) {
            return findPresentSecretHeaders(request, plan.secretHeaders)
        }
        var removed: LinkedHashSet<HttpHeaderName>? = null
        val headers = request.headers
        var cur: Call? = call
        while (cur != null) {
            val secretHeaders = cur.plan?.secretHeaders ?: CallPlan.emptySecretHeaders
            for (i in secretHeaders.indices) {
                val name = secretHeaders[i]
                if (headers.contains(name)) {
                    val set = removed ?: LinkedHashSet<HttpHeaderName>().also { removed = it }
                    set.add(name)
                }
            }
            cur = cur.parent
        }
        return removed
    }

    private fun findPresentSecretHeaders(
        request: Request,
        secretHeaders: Array<HttpHeaderName>,
    ): LinkedHashSet<HttpHeaderName>? {
        var removed: LinkedHashSet<HttpHeaderName>? = null
        val headers = request.headers
        for (i in secretHeaders.indices) {
            val name = secretHeaders[i]
            if (headers.contains(name)) {
                val set = removed ?: LinkedHashSet<HttpHeaderName>().also { removed = it }
                set.add(name)
            }
        }
        return removed
    }

    private class QueryStripResult(
        val strippedQuery: String?,
        val removedNames: Set<String>,
    )

    private class KeptSegment(
        val precedingSeparator: Char,
        val rawSegment: String,
    )

    /**
     * Strips every `&`- or `;`-separated query segment whose normalized name (RFC 3986 UTF-8
     * decoded and lower-cased via [UrlParts.normalizeQueryParamName]) satisfies [isSecret]. Keeps
     * all other segments byte-exact. Returns `null` when nothing matched.
     */
    private inline fun stripQueryParameters(
        rawQuery: String,
        isSecret: (String) -> Boolean,
    ): QueryStripResult? {
        var removed: LinkedHashSet<String>? = null
        val kept = ArrayList<KeptSegment>()
        var cursor = 0
        var precedingSep = '\u0000'
        val length = rawQuery.length
        while (cursor < length) {
            val end = nextQuerySeparator(rawQuery, cursor)
            val segment = rawQuery.substring(cursor, end)
            if (segment.isNotEmpty()) {
                val eq = segment.indexOf('=')
                val encodedName = if (eq < 0) segment else segment.substring(0, eq)
                val normalized = UrlParts.normalizeQueryParamName(encodedName)
                if (isSecret(normalized)) {
                    val set = removed ?: LinkedHashSet<String>().also { removed = it }
                    set.add(normalized)
                } else {
                    kept.add(KeptSegment(precedingSep, segment))
                }
            }
            if (end < length) {
                precedingSep = rawQuery[end]
            }
            cursor = end + 1
        }
        val removedSet = removed ?: return null
        if (kept.isEmpty()) {
            return QueryStripResult(strippedQuery = null, removedNames = removedSet)
        }
        val rebuilt = StringBuilder(rawQuery.length)
        for (i in kept.indices) {
            val item = kept[i]
            if (i > 0) {
                rebuilt.append(if (item.precedingSeparator == '\u0000') '&' else item.precedingSeparator)
            }
            rebuilt.append(item.rawSegment)
        }
        return QueryStripResult(strippedQuery = rebuilt.toString(), removedNames = removedSet)
    }

    private fun nextQuerySeparator(
        query: String,
        start: Int,
    ): Int {
        for (i in start until query.length) {
            val c = query[i]
            if (c == '&' || c == ';') {
                return i
            }
        }
        return query.length
    }

    private fun rebuildUrl(
        url: URL,
        authority: String?,
        atIndex: Int,
        queryStrip: QueryStripResult?,
    ): URL {
        val raw = url.toExternalForm()
        val out = StringBuilder(raw.length)
        out.append(url.protocol)
        if (authority != null) {
            out.append("://")
            if (atIndex >= 0) {
                out.append(authority, atIndex + 1, authority.length)
            } else {
                out.append(authority)
            }
        } else {
            out.append(':')
        }
        val path = url.path
        if (!path.isNullOrEmpty()) {
            out.append(path)
        }
        val finalQuery = if (queryStrip != null) queryStrip.strippedQuery else url.query
        if (finalQuery != null) {
            out.append('?').append(finalQuery)
        }
        val ref = url.ref
        if (ref != null) {
            out.append('#').append(ref)
        }
        return try {
            URL(out.toString())
        } catch (_: MalformedURLException) {
            // The rebuilt spelling did not parse, as when the original's authority holds characters
            // `URL` only tolerated there. Build it from components instead, never fall back to the
            // original, which still carries what was stripped (TRUST-3).
            val file = StringBuilder()
            if (!path.isNullOrEmpty()) {
                file.append(path)
            }
            if (finalQuery != null) {
                file.append('?').append(finalQuery)
            }
            if (ref != null) {
                file.append('#').append(ref)
            }
            // `URL.host` reads no host from an authority such as `x@[bad`, where TRUST-3 reads
            // `[bad`, everything after the last `@`. Keep that host, so the rebuilt URL names the
            // origin the check judged and its path cannot take the host's place.
            rebuildFromParts(url.protocol, authority?.substring(atIndex + 1) ?: url.host, file.toString())
        }
    }

    /**
     * A URL of [protocol] and [file] whose authority is [hostAndPort], so it names the origin the
     * check judged, except in two cases, where the authority is dropped rather than the check
     * throwing (TRUST-3). One is an authority that names no origin (SD-40) in a way `URL` would
     * hide: a port that is not all digits or no `Int` holds, or a host with a colon that is not one
     * bracketed literal, which `URL` would bracket into an IPv6 literal nobody wrote. The other is a
     * host this JDK's `URL` refuses, as JDK 21's does a bracketed one that is no IPv6 literal. No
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
        val port = if (portText.isEmpty()) -1 else portText.takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()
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
}
