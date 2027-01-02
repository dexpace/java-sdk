/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.operation

import org.dexpace.sdk.core.http.common.PercentEncoding
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerdeException
import org.dexpace.sdk.core.serde.SerializationException
import java.io.IOException

/**
 * Assembles a [Request] from an [OperationRequest] projection, a base URL, and a [Serde].
 * Internal — callers go through [OperationRequest.toRequest].
 *
 * The path template is resolved by substituting each `{name}` (single segment) and `{+name}`
 * (per-segment encoding, keeping `/`) with non-empty percent-encoded values and rejecting any
 * assembled `.` or `..` segment (`%2e`/`%2E` counting as a dot). The query is rendered by
 * [org.dexpace.sdk.core.http.common.QueryParams.encode], and the base URL's scheme/host/port/path
 * carry through unchanged. The resolved path is inserted after the base path and before any query
 * the base URL carries, and the operation's query is appended after the base query. A fragment on
 * the base URL is rejected.
 */
internal object OperationRequestAssembler {
    // A `{name}` or `{+name}` placeholder: any run of characters up to the first '}'. The class is
    // `[^}]` (not `[^/}]`) so a stray '/' inside the braces is captured as the variable name and
    // fails fast as a missing path parameter, rather than leaving an unsubstituted `{a/b}` literal.
    private val TEMPLATE_VARIABLE = Regex("""\{([^}]+)}""")

    private const val PERCENT_ESCAPE_LENGTH = 3
    private const val MAX_DOT_SEGMENT_DOTS = 2

    @JvmSynthetic
    internal fun assemble(
        baseUrl: String,
        params: OperationRequest,
        serde: Serde,
    ): Request {
        val path = resolvePath(params.pathTemplate, params.pathParams())
        val query = params.queryParams().encode()
        val url = buildUrl(baseUrl, path, query)
        val builder = Request.builder().method(params.method)
        // Guard only the URL resolution: `url(String)` rejects a malformed base URL with an
        // IllegalArgumentException whose generic "Invalid URL: …" message drops the base-URL /
        // operation context. Re-throw it with that context restored, and keep the guard tight so
        // an unrelated IllegalArgumentException from build() (e.g. a missing required field) is not
        // mislabelled as a URL problem.
        try {
            builder.url(url)
        } catch (e: IllegalArgumentException) {
            throw IllegalArgumentException(
                "Cannot assemble a request: base URL '${UrlRedactor.origin(baseUrl)}' resolved to a " +
                    "malformed URL '${UrlRedactor.origin(url)}'",
                e,
            )
        }
        val body = buildBody(params, serde)
        return builder
            .headers(params.headers())
            .body(body)
            .options(params.options)
            .build()
    }

    private fun buildBody(
        params: OperationRequest,
        serde: Serde,
    ) = try {
        params.body(serde)
    } catch (e: SerdeException) {
        e.markNotReachedServer()
        throw e
    } catch (e: IOException) {
        throw SerializationException(
            "Failed to build request body for ${params.method.name} ${params.pathTemplate}",
            e,
        ).apply { markNotReachedServer() }
    }

    private fun resolvePath(
        template: String,
        pathParams: Map<String, String>,
    ): String {
        val resolved =
            TEMPLATE_VARIABLE.replace(template) { match ->
                val rawName = match.groupValues[1]
                val isReserved = rawName.startsWith("+")
                val name = if (isReserved) rawName.substring(1) else rawName
                val value =
                    requireNotNull(pathParams[name]) {
                        "Missing path parameter '$name' for template '$template'"
                    }
                require(value.isNotEmpty()) {
                    "Path parameter '$name' must not be empty for template '$template'"
                }
                if (isReserved) {
                    value.split('/').joinToString("/") { PercentEncoding.encodeComponent(it) }
                } else {
                    PercentEncoding.encodeComponent(value)
                }
            }
        require(resolved.split('/').none(::isDotSegment)) {
            "Resolved path must not contain dot segments ('.' or '..') for template '$template'"
        }
        return resolved
    }

    private fun isDotSegment(segment: String): Boolean {
        var idx = 0
        var dots = 0
        while (idx < segment.length && dots < MAX_DOT_SEGMENT_DOTS) {
            if (segment[idx] == '.') {
                idx++
                dots++
            } else if (isEncodedDot(segment, idx)) {
                idx += PERCENT_ESCAPE_LENGTH
                dots++
            } else {
                return false
            }
        }
        return dots in 1..MAX_DOT_SEGMENT_DOTS && idx == segment.length
    }

    private fun isEncodedDot(
        segment: String,
        idx: Int,
    ): Boolean {
        if (idx + PERCENT_ESCAPE_LENGTH > segment.length) {
            return false
        }
        val hex2 = segment[idx + 2]
        return segment[idx] == '%' && segment[idx + 1] == '2' && (hex2 == 'e' || hex2 == 'E')
    }

    private fun buildUrl(
        baseUrl: String,
        path: String,
        query: String,
    ): String {
        require('#' !in baseUrl) {
            "Base URL must not contain a fragment ('#'): '${UrlRedactor.origin(baseUrl)}'"
        }
        val prefix = baseUrl.substringBefore('?')
        val baseQuery = baseUrl.substringAfter('?', "").removeSuffix("&")
        val joinedPath =
            if (path.isEmpty()) prefix else "${prefix.removeSuffix("/")}/${path.removePrefix("/")}"
        val mergedQuery = listOf(baseQuery, query).filter(String::isNotEmpty).joinToString("&")
        return if (mergedQuery.isEmpty()) joinedPath else "$joinedPath?$mergedQuery"
    }
}
