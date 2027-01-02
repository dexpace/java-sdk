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
import org.dexpace.sdk.core.internal.UrlSyntax
import java.net.URL
import java.util.Collections

/**
 * Pipeline secret check enforcing trusted-origin credential hygiene (SD-41, TRUST-2, TRUST-3,
 * TRUST-4).
 *
 * Runs inline on every attempt (including auth challenge replays) after Auth and before Tracing,
 * Logging and the transport with zero coroutine frame allocation. Requests bound for a trusted origin are returned
 * untouched with zero allocation. Requests bound for an untrusted origin have every registered
 * secret header, every registered secret query parameter (matched after UTF-8 percent-decoding and
 * lower-casing via [UrlSyntax.normalizeQueryParamName], keeping the remaining query byte-exact), and
 * URL userinfo (everything before the authority's last `'@'` via [UrlSyntax.userinfoEndIndex])
 * stripped. Untrusted requests carrying a malformed authority/path boundary (a non-empty authority
 * paired with a non-slash path or an authority containing `'?'`, `'#'`, `'/'`, `'\\'`, ASCII
 * whitespace, or a control character) also allocate to drop the authority so transports cannot
 * fuse or smuggle it, even when no secrets or query parameters are present. Never throws in the
 * main pipeline.
 */
internal object OutboundSecretFilter {
    /**
     * Built-in secret header names stripped from untrusted requests and shared with `Paginator`
     * (SD-41, SD-44).
     */
    @get:JvmSynthetic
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
     * Allocates nothing when the target is trusted, or when an untrusted request carries a valid
     * authority/path boundary, no secrets, and either no secret query parameters are registered or
     * the URL has no query string. Untrusted requests whose authority/path boundary is malformed
     * (fused non-slash path or authority-embedded delimiters, whitespace, or control characters)
     * allocate to drop the authority even without secrets or query parameters. When an untrusted
     * request carries a non-empty query string and secret query parameters are registered, a
     * lightweight name scan runs first and defers rebuild allocations until a secret parameter
     * actually matches.
     */
    @JvmSynthetic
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
            return neutralizeMalformedBoundary(request)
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
     * secret(s) and redacted origin (never secret values) and stating either that
     * `addTrustedOrigin(...)` allows it or, for origin-less URLs, that no setting does.
     */
    private fun rejectUntrustedSideRequest(
        request: Request,
        call: Call,
        plan: CallPlan,
    ) {
        val presentHeaders = findPresentSecretHeadersForCall(request, call, plan)
        val url = request.url
        val hasUserinfo = UrlSyntax.userinfoEndIndex(url.authority) >= 0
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
                    "configure addTrustedOrigin(\"$originStr\") on HttpPipeline.Builder to allow it."
            } else {
                val redacted = Origin.redactedTargetOrigin(url)
                "Side request carries registered secret ($secretNames) to untrusted URL '$redacted' " +
                    "which has no valid origin; no addTrustedOrigin setting can allow it."
            }
        error(message)
    }

    private fun hasMalformedAuthorityBoundary(url: URL): Boolean =
        UrlSyntax.hasFusedAuthorityPath(url) || UrlSyntax.hasAuthorityDelimiter(url.authority)

    private fun neutralizeMalformedBoundary(request: Request): Request {
        val url = request.url
        if (!hasMalformedAuthorityBoundary(url)) {
            return request
        }
        val cleanedUrl = UrlSyntax.withoutAuthority(url.protocol, url.path, url.query, url.ref)
        return request.newBuilder().rewrittenUrl(cleanedUrl).build()
    }

    private fun formatSecretDescriptions(
        headers: Set<HttpHeaderName>?,
        queryNames: Set<String>?,
        hasUserinfo: Boolean,
    ): String =
        buildList {
            headers?.forEach { add("header '${it.rawName}'") }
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
                val eq = UrlSyntax.indexOfChar(rawQuery, '=', cursor, end)
                val nameEnd = if (eq < 0) end else eq
                val normalized = UrlSyntax.normalizeQueryParamName(rawQuery.substring(cursor, nameEnd))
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
     * Strips registered secrets and userinfo from an untrusted [request] and drops the authority
     * when the request URL has a malformed authority/path boundary (fused non-slash path or
     * authority-embedded delimiters), even without secrets or query parameters. Never throws.
     */
    @JvmSynthetic
    internal fun stripUntrusted(
        request: Request,
        call: Call,
        secretHeaders: Array<HttpHeaderName>,
        secretQueryParamsNormalized: Set<String>,
    ): Request {
        val removedHeaderNames = findPresentSecretHeaders(request, secretHeaders)
        val rawQuery = request.url.query
        val queryStrip =
            if (secretQueryParamsNormalized.isNotEmpty() && !rawQuery.isNullOrEmpty()) {
                stripQueryParameters(rawQuery) { it in secretQueryParamsNormalized }
            } else {
                null
            }
        return applyStripping(request, call, removedHeaderNames, queryStrip)
    }

    private fun stripUntrustedWithAncestors(
        request: Request,
        call: Call,
        plan: CallPlan,
    ): Request {
        val removedHeaderNames = findPresentSecretHeadersForCall(request, call, plan)
        val rawQuery = request.url.query
        val queryStrip =
            if (call.hasAnySecretQueryParams() && !rawQuery.isNullOrEmpty()) {
                stripQueryParameters(rawQuery) { call.isSecretQueryParam(it) }
            } else {
                null
            }
        return applyStripping(request, call, removedHeaderNames, queryStrip)
    }

    private fun applyStripping(
        request: Request,
        call: Call,
        removedHeaderNames: LinkedHashSet<HttpHeaderName>?,
        queryStrip: QueryStripResult?,
    ): Request {
        val url = request.url
        val authority = url.authority
        val atIndex = UrlSyntax.userinfoEndIndex(authority)
        val hasUserinfo = atIndex >= 0
        val hasMalformedBoundary = hasMalformedAuthorityBoundary(url)
        val hasStrippedSecrets = removedHeaderNames != null || hasUserinfo || queryStrip != null

        if (!hasStrippedSecrets && !hasMalformedBoundary) {
            return request
        }

        val cleanedUrl =
            if (hasUserinfo || queryStrip != null || hasMalformedBoundary) {
                rebuildUrl(url, authority, atIndex, queryStrip)
            } else {
                url
            }
        val cleanedRequest =
            request.newBuilder()
                .apply {
                    if (cleanedUrl !== url) {
                        rewrittenUrl(cleanedUrl)
                    }
                    if (removedHeaderNames != null) {
                        for (header in removedHeaderNames) {
                            removeHeader(header)
                        }
                    }
                }.build()

        if (hasStrippedSecrets) {
            call.emitIfObserved(CoreEvents.SECRET_STRIPPED) {
                SecretStripped(
                    callId = call.id,
                    headerNames =
                        removedHeaderNames?.mapTo(LinkedHashSet(removedHeaderNames.size)) { it.rawName }
                            ?: emptySet(),
                    queryParameterNames = queryStrip?.removedNames ?: emptySet(),
                    targetOrigin = Origin.redactedTargetOrigin(url),
                )
            }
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
            val secretHeaders = cur.plan?.secretHeaders ?: CallPlan.defaultSecretHeaders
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

    /**
     * Strips every `&`- or `;`-separated query segment whose normalized name (RFC 3986 UTF-8
     * decoded and lower-cased via [UrlSyntax.normalizeQueryParamName]) satisfies [isSecret]. Keeps
     * all other segments byte-exact. Returns `null` when nothing matched without allocating a
     * rebuild buffer or segment list.
     */
    private inline fun stripQueryParameters(
        rawQuery: String,
        isSecret: (String) -> Boolean,
    ): QueryStripResult? {
        if (!hasMatchingSecretQueryParam(rawQuery, isSecret)) {
            return null
        }
        val removed = LinkedHashSet<String>()
        val rebuilt = StringBuilder(rawQuery.length)
        var hasKept = false
        var cursor = 0
        var precedingSep = '\u0000'
        val length = rawQuery.length
        while (cursor < length) {
            val end = nextQuerySeparator(rawQuery, cursor)
            if (end > cursor) {
                val eq = UrlSyntax.indexOfChar(rawQuery, '=', cursor, end)
                val nameEnd = if (eq < 0) end else eq
                val normalized = UrlSyntax.normalizeQueryParamName(rawQuery.substring(cursor, nameEnd))
                if (isSecret(normalized)) {
                    removed.add(normalized)
                } else {
                    if (hasKept) {
                        rebuilt.append(if (precedingSep == '\u0000') '&' else precedingSep)
                    }
                    rebuilt.append(rawQuery, cursor, end)
                    hasKept = true
                }
            }
            if (end < length) {
                precedingSep = rawQuery[end]
            }
            cursor = end + 1
        }
        return QueryStripResult(
            strippedQuery = if (hasKept) rebuilt.toString() else null,
            removedNames = removed,
        )
    }

    private inline fun hasMatchingSecretQueryParam(
        rawQuery: String,
        isSecret: (String) -> Boolean,
    ): Boolean {
        var cursor = 0
        val length = rawQuery.length
        while (cursor < length) {
            val end = nextQuerySeparator(rawQuery, cursor)
            if (end > cursor) {
                val eq = UrlSyntax.indexOfChar(rawQuery, '=', cursor, end)
                val nameEnd = if (eq < 0) end else eq
                val normalized = UrlSyntax.normalizeQueryParamName(rawQuery.substring(cursor, nameEnd))
                if (isSecret(normalized)) {
                    return true
                }
            }
            cursor = end + 1
        }
        return false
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
    ): URL =
        UrlSyntax.rebuildUrl(
            url = url,
            authority = authority,
            atIndex = atIndex,
            query = if (queryStrip != null) queryStrip.strippedQuery else url.query,
            fallbackOnMalformed = true,
        )
}
