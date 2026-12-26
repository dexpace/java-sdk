/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.PercentEncoding
import org.dexpace.sdk.core.http.common.requireValidHeaderValues
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.internal.UrlParts
import java.net.URL
import java.util.Collections

/**
 * Stateless [Authenticator] that stamps a static API key verbatim into exactly one placement:
 * a named HTTP header ([header]), a named URL query parameter ([query]), or a `name=key` pair
 * appended to the `Cookie` header ([cookie]) (SD-57, AUTH-9, AUTH-26, AUTH-41, AUTH-45).
 *
 * Declares the written header or query parameter in [secretHeaders] / [secretQueryParameters] so
 * the pipeline secret check strips it cross-origin and logs/events redact it.
 *
 * ## Thread-safety and redaction
 * Immutable and stateless after construction. [toString] names [scheme] and the target header,
 * query parameter, or cookie name and never prints the API key.
 */
public class ApiKeyAuthenticator private constructor(
    override val scheme: String,
    private val placement: Placement,
    private val headerName: HttpHeaderName?,
    private val paramName: String,
    private val key: String,
) : Authenticator {
    private enum class Placement {
        HEADER,
        QUERY,
        COOKIE,
    }

    private val encodedQueryPair: String? =
        if (placement == Placement.QUERY) {
            "${PercentEncoding.encodeComponent(paramName)}=${PercentEncoding.encodeComponent(key)}"
        } else {
            null
        }

    private val cookiePair: String? =
        if (placement == Placement.COOKIE) {
            "$paramName=$key"
        } else {
            null
        }

    override val secretHeaders: Set<HttpHeaderName> =
        when (placement) {
            Placement.HEADER -> Collections.singleton(checkNotNull(headerName))
            Placement.QUERY -> emptySet()
            Placement.COOKIE -> Collections.singleton(HttpHeaderName.COOKIE)
        }

    override val secretQueryParameters: Set<String> =
        if (placement == Placement.QUERY) {
            Collections.singleton(paramName)
        } else {
            emptySet()
        }

    override fun authenticate(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): Request =
        when (placement) {
            Placement.HEADER -> stampHeader(request)
            Placement.QUERY -> stampQuery(request)
            Placement.COOKIE -> stampCookie(request)
        }

    override fun toString(): String =
        when (placement) {
            Placement.HEADER -> "ApiKeyAuthenticator(scheme=$scheme, header=$paramName)"
            Placement.QUERY -> "ApiKeyAuthenticator(scheme=$scheme, query=$paramName)"
            Placement.COOKIE -> "ApiKeyAuthenticator(scheme=$scheme, cookie=$paramName)"
        }

    private fun stampHeader(request: Request): Request {
        val target = checkNotNull(headerName) { "Header placement requires a header name" }
        return request.newBuilder().setHeader(target, key).build()
    }

    private fun stampQuery(request: Request): Request {
        val pair = checkNotNull(encodedQueryPair) { "Query placement requires an encoded pair" }
        val raw = request.url.toExternalForm()
        val hashIndex = raw.indexOf('#')
        val withoutFragment = if (hashIndex < 0) raw else raw.substring(0, hashIndex)
        val fragment = if (hashIndex < 0) "" else raw.substring(hashIndex)
        val queryIndex = withoutFragment.indexOf('?')
        val updatedUrl =
            if (queryIndex < 0) {
                URL("$withoutFragment?$pair$fragment")
            } else {
                val base = withoutFragment.substring(0, queryIndex)
                val others = withoutOwnParameter(withoutFragment.substring(queryIndex + 1))
                val separator = if (others.isEmpty() || others.endsWith('&')) "" else "&"
                URL("$base?$others$separator$pair$fragment")
            }
        return request.newBuilder().url(updatedUrl).build()
    }

    /**
     * Returns [query] without the parameters this authenticator writes, every other one kept byte for
     * byte. A server echoes the query it was sent in a redirect or a next-page link, so the key would
     * otherwise be sent once more on each request that follows one (AUTH-26).
     */
    private fun withoutOwnParameter(query: String): String {
        if (query.isEmpty()) {
            return ""
        }
        return query.split('&')
            .filterNot { UrlParts.decodeQueryParamName(it.substringBefore('=')) == paramName }
            .joinToString("&")
    }

    private fun stampCookie(request: Request): Request {
        val pair = checkNotNull(cookiePair) { "Cookie placement requires a cookie pair" }
        val existing = request.headers.values(HttpHeaderName.COOKIE)
        val value =
            if (existing.isEmpty()) {
                pair
            } else {
                existing.joinToString("; ") + "; " + pair
            }
        return request.newBuilder().setHeader(HttpHeaderName.COOKIE, value).build()
    }

    /** Factory methods for constructing [ApiKeyAuthenticator] instances by placement. */
    public companion object {
        /**
         * Creates an [ApiKeyAuthenticator] that writes [key] verbatim into header [name],
         * replacing any existing value of that header, and registers [name] in [secretHeaders].
         *
         * @throws IllegalArgumentException if [scheme] or [key] is blank, or [key] contains
         *   prohibited HTTP header value characters (control characters other than HTAB, or
         *   non-ASCII bytes).
         */
        @JvmStatic
        public fun header(
            scheme: String,
            name: HttpHeaderName,
            key: String,
        ): ApiKeyAuthenticator {
            require(scheme.isNotBlank()) { "scheme must not be blank" }
            require(key.isNotBlank()) { "key must not be blank" }
            requireValidHeaderValues(name.caseInsensitiveName, Collections.singletonList(key))
            return ApiKeyAuthenticator(
                scheme = scheme,
                placement = Placement.HEADER,
                headerName = name,
                paramName = name.caseSensitiveName,
                key = key,
            )
        }

        /**
         * Creates an [ApiKeyAuthenticator] that writes [name] with value [key] as a URL query
         * parameter, replacing any the URL already has by that name, and registers [name] in
         * [secretQueryParameters].
         *
         * @throws IllegalArgumentException if [scheme], [name], or [key] is blank.
         */
        @JvmStatic
        public fun query(
            scheme: String,
            name: String,
            key: String,
        ): ApiKeyAuthenticator {
            require(scheme.isNotBlank()) { "scheme must not be blank" }
            require(name.isNotBlank()) { "name must not be blank" }
            require(key.isNotBlank()) { "key must not be blank" }
            return ApiKeyAuthenticator(
                scheme = scheme,
                placement = Placement.QUERY,
                headerName = null,
                paramName = name,
                key = key,
            )
        }

        /**
         * Creates an [ApiKeyAuthenticator] that appends `name=key` to the `Cookie` header and
         * declares [HttpHeaderName.COOKIE] in [secretHeaders].
         *
         * @throws IllegalArgumentException if [scheme], [name], or [key] is blank, or [name] or
         *   [key] contains prohibited HTTP header value characters (control characters other than
         *   HTAB, or non-ASCII bytes).
         */
        @JvmStatic
        public fun cookie(
            scheme: String,
            name: String,
            key: String,
        ): ApiKeyAuthenticator {
            require(scheme.isNotBlank()) { "scheme must not be blank" }
            require(name.isNotBlank()) { "name must not be blank" }
            require(key.isNotBlank()) { "key must not be blank" }
            requireValidHeaderValues(
                HttpHeaderName.COOKIE.caseInsensitiveName,
                Collections.singletonList("$name=$key"),
            )
            return ApiKeyAuthenticator(
                scheme = scheme,
                placement = Placement.COOKIE,
                headerName = HttpHeaderName.COOKIE,
                paramName = name,
                key = key,
            )
        }
    }
}
