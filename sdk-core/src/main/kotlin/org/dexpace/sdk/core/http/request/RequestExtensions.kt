/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("RequestExtensions")

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.PercentEncoding
import org.dexpace.sdk.core.internal.UrlSyntax
import java.net.URL

/**
 * Returns a copy of this [Request] with query parameter [name] set to [value].
 *
 * Operates on the raw query string directly so every untouched parameter keeps its exact wire
 * spelling (for example a value-less `?flag` stays value-less and reserved characters in other
 * parameters are not rewritten). Only [name] and [value] are RFC 3986 percent-encoded (space to
 * `%20`). If [name] already appears in the query string, its first occurrence is replaced in place
 * and any duplicate occurrences are dropped; otherwise the parameter is appended at the end.
 *
 * [value] is non-null by design: removing a parameter uses [withoutQueryParameter] so a `null`
 * cursor on a final page never silently resets a paginated request back to page 1.
 *
 * Preserves the request's method, headers, body, options, and the URL's userinfo, host, port,
 * path, and fragment.
 */
public fun Request.withQueryParameter(
    name: String,
    value: String,
): Request = newBuilder().url(setQueryParam(url, name, value)).build()

/**
 * Returns a copy of this [Request] with every occurrence of query parameter [name] removed.
 *
 * Untouched parameters keep their exact wire spelling, and removing the only query parameter drops
 * the query component cleanly. Preserves the request's method, headers, body, options, and the
 * URL's userinfo, host, port, path, and fragment.
 */
public fun Request.withoutQueryParameter(name: String): Request =
    newBuilder().url(setQueryParam(url, name, null)).build()

/**
 * Returns a copy of [url] with query parameter [name] set to [value], or removed when [value] is
 * `null`. Splices the raw query string directly so untouched segments are copied byte-for-byte.
 */
@JvmSynthetic
internal fun setQueryParam(
    url: URL,
    name: String,
    value: String?,
): URL {
    val existing = url.query
    val outParams = mutableListOf<String>()
    var replaced = false
    if (!existing.isNullOrEmpty()) {
        for (segment in existing.split('&')) {
            if (segment.isEmpty()) continue
            val key = segment.substringBefore('=')
            if (PercentEncoding.decodeComponent(key) == name) {
                if (!replaced && value != null) {
                    outParams.add(encodeParam(name, value))
                    replaced = true
                }
            } else {
                outParams.add(segment)
            }
        }
    }
    if (!replaced && value != null) {
        outParams.add(encodeParam(name, value))
    }
    return rebuildUrl(url, outParams.joinToString("&"))
}

/**
 * Returns the decoded value of query parameter [name] from [url], or `null` if absent. First match
 * wins, and a value-less `?flag` reports `""`.
 */
@JvmSynthetic
internal fun getQueryParam(
    url: URL,
    name: String,
): String? {
    val existing = url.query
    if (existing.isNullOrEmpty()) return null
    for (segment in existing.split('&')) {
        if (segment.isEmpty()) continue
        if (PercentEncoding.decodeComponent(segment.substringBefore('=')) == name) {
            return PercentEncoding.decodeComponent(segment.substringAfter('=', missingDelimiterValue = ""))
        }
    }
    return null
}

private fun encodeParam(
    name: String,
    value: String,
): String = PercentEncoding.encodeComponent(name) + "=" + PercentEncoding.encodeComponent(value)

private fun rebuildUrl(
    source: URL,
    query: String,
): URL =
    UrlSyntax.rebuildUrl(
        url = source,
        authority = source.authority,
        atIndex = -1,
        query = query.ifEmpty { null },
        fallbackOnMalformed = false,
    )
