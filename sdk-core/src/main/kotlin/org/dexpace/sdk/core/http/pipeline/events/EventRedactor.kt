/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.events

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.effectiveSecretQueryParamNames
import org.dexpace.sdk.core.client.isSecretHeader
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.forEachEntry
import org.dexpace.sdk.core.http.pipeline.OutboundSecretFilter
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.instrumentation.UrlHeaderRedactor
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import java.net.URL

/**
 * Default-deny redaction for event payload URLs and headers (SD-70, EVT-6, TRUST-5, XCUT-19).
 *
 * Mirrors Logging's allow-lists (falling back to Logging's defaults when Logging is absent) while
 * unconditionally redacting any registered secret header or secret query parameter (including those
 * registered on ancestor pipelines of a nested or bound side call) and passing allow-listed
 * URL-valued headers (`Location`, `Content-Location`) through [UrlRedactor.redactUrlValue].
 */
internal object EventRedactor {
    internal const val REDACTED_VALUE: String = "REDACTED"

    /** The secret check's built-in secret headers, so events redact what it strips. */
    internal val defaultSecretHeaderNames: Set<String> =
        OutboundSecretFilter.builtInHeaders.mapTo(HashSet()) { it.canonicalName }

    internal fun redactUrl(
        call: Call,
        url: URL,
    ): String = redactUrl(call, url, call.effectiveSecretQueryParamNames())

    internal fun redactUrl(
        call: Call,
        url: URL,
        secretQueryParamNames: Set<String>,
    ): String {
        val allowedQuery = call.plan?.allowedQueryParameterNames ?: UrlRedactor.DEFAULT_ALLOWED
        return UrlRedactor.redactPreNormalized(url, allowedQuery, secretQueryParamNames)
    }

    internal fun redactHeaders(
        call: Call,
        headers: Headers,
    ): Headers {
        if (headers.isEmpty()) {
            return Headers.EMPTY
        }
        val plan = call.plan
        val allowedHeaderNames = plan?.allowedHeaderNames ?: Logging.defaultAllowedHeaderLowerNames
        val allowedQueryParameterNames = plan?.allowedQueryParameterNames ?: UrlRedactor.DEFAULT_ALLOWED
        val secretQueryParamNames = call.effectiveSecretQueryParamNames()
        val builder = Headers.builder()
        headers.forEachEntry { name, values ->
            appendRedactedHeader(
                builder = builder,
                name = name,
                values = values,
                allowed = name in allowedHeaderNames && !call.isSecretHeader(name),
                allowedQueryParameterNames = allowedQueryParameterNames,
                secretQueryParamNames = secretQueryParamNames,
            )
        }
        return builder.build()
    }

    private fun appendRedactedHeader(
        builder: Headers.Builder,
        name: String,
        values: List<String>,
        allowed: Boolean,
        allowedQueryParameterNames: Set<String>,
        secretQueryParamNames: Set<String>,
    ) {
        if (!allowed) {
            repeat(values.size) {
                builder.addInbound(name, REDACTED_VALUE)
            }
        } else if (name in UrlHeaderRedactor.urlValuedLowerNames) {
            for (i in values.indices) {
                builder.addInbound(
                    name,
                    UrlRedactor.redactPreNormalized(values[i], allowedQueryParameterNames, secretQueryParamNames),
                )
            }
        } else {
            for (i in values.indices) {
                builder.addInbound(name, values[i])
            }
        }
    }
}
