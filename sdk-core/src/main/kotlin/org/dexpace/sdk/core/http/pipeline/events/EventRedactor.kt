/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.events

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.instrumentation.HeaderValueRedactor
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import java.net.URL

/**
 * Default-deny redaction for event payload URLs and headers (SD-70, EVT-6, TRUST-5, XCUT-19).
 *
 * Mirrors Logging's allow-lists (falling back to the safe defaults when Logging is absent) while
 * unconditionally redacting any registered secret header or secret query parameter and passing
 * allow-listed URL-valued headers (`Location`, `Content-Location`) through
 * [UrlRedactor.redactUrlValue].
 */
internal object EventRedactor {
    internal const val REDACTED_VALUE: String = "REDACTED"

    internal val EMPTY_HEADERS: Headers = Headers.builder().build()

    internal val DEFAULT_ALLOWED_HEADER_NAMES: Set<String> =
        setOf(
            HttpHeaderName.ACCEPT.caseInsensitiveName,
            HttpHeaderName.ACCEPT_ENCODING.caseInsensitiveName,
            HttpHeaderName.ACCEPT_LANGUAGE.caseInsensitiveName,
            HttpHeaderName.CACHE_CONTROL.caseInsensitiveName,
            HttpHeaderName.CONNECTION.caseInsensitiveName,
            HttpHeaderName.CONTENT_DISPOSITION.caseInsensitiveName,
            HttpHeaderName.CONTENT_ENCODING.caseInsensitiveName,
            HttpHeaderName.CONTENT_LENGTH.caseInsensitiveName,
            HttpHeaderName.CONTENT_RANGE.caseInsensitiveName,
            HttpHeaderName.CONTENT_TYPE.caseInsensitiveName,
            HttpHeaderName.DATE.caseInsensitiveName,
            HttpHeaderName.ETAG.caseInsensitiveName,
            HttpHeaderName.EXPIRES.caseInsensitiveName,
            HttpHeaderName.HOST.caseInsensitiveName,
            HttpHeaderName.LAST_MODIFIED.caseInsensitiveName,
            HttpHeaderName.LOCATION.caseInsensitiveName,
            HttpHeaderName.RANGE.caseInsensitiveName,
            HttpHeaderName.RETRY_AFTER.caseInsensitiveName,
            HttpHeaderName.TRANSFER_ENCODING.caseInsensitiveName,
            HttpHeaderName.USER_AGENT.caseInsensitiveName,
            HttpHeaderName.VIA.caseInsensitiveName,
            HttpHeaderName.X_FORWARDED_FOR.caseInsensitiveName,
            HttpHeaderName.X_REQUEST_ID.caseInsensitiveName,
        )

    internal val DEFAULT_SECRET_HEADER_NAMES: Set<String> =
        setOf(
            HttpHeaderName.AUTHORIZATION.caseInsensitiveName,
            HttpHeaderName.COOKIE.caseInsensitiveName,
            HttpHeaderName.PROXY_AUTHORIZATION.caseInsensitiveName,
        )

    internal fun redactUrl(
        call: Call,
        url: URL,
    ): String {
        val plan = call.plan
        val allowedQuery = plan?.allowedQueryParamNames ?: UrlRedactor.DEFAULT_ALLOWED
        val secretQuery = plan?.secretQueryParamNames ?: emptySet()
        return UrlRedactor.redact(url, allowedQuery, secretQuery)
    }

    internal fun redactHeaders(
        call: Call,
        headers: Headers,
    ): Headers {
        val plan = call.plan
        return redactHeaders(
            headers = headers,
            allowedHeaderNames = plan?.allowedHeaderNames ?: DEFAULT_ALLOWED_HEADER_NAMES,
            secretHeaderNames = plan?.secretHeaderNames ?: DEFAULT_SECRET_HEADER_NAMES,
            allowedQueryParamNames = plan?.allowedQueryParamNames ?: UrlRedactor.DEFAULT_ALLOWED,
            secretQueryParamNames = plan?.secretQueryParamNames ?: emptySet(),
        )
    }

    internal fun redactHeaders(
        headers: Headers,
        allowedHeaderNames: Set<String>,
        secretHeaderNames: Set<String>,
        allowedQueryParamNames: Set<String>,
        secretQueryParamNames: Set<String>,
    ): Headers {
        val entries = headers.entries()
        if (entries.isEmpty()) {
            return EMPTY_HEADERS
        }
        val builder = Headers.builder()
        for (entry in entries) {
            val name = entry.key
            val values = entry.value
            val allowed = name in allowedHeaderNames && name !in secretHeaderNames
            if (!allowed) {
                for (i in values.indices) {
                    builder.addUnsafeNonAscii(name, REDACTED_VALUE)
                }
            } else if (name in HeaderValueRedactor.URL_VALUED_LOWER_NAMES) {
                for (i in values.indices) {
                    builder.addUnsafeNonAscii(
                        name,
                        UrlRedactor.redactUrlValue(values[i], allowedQueryParamNames, secretQueryParamNames),
                    )
                }
            } else {
                for (i in values.indices) {
                    builder.addUnsafeNonAscii(name, values[i])
                }
            }
        }
        return builder.build()
    }
}
