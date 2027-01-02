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
import org.dexpace.sdk.core.http.pipeline.OutboundSecretFilter
import org.dexpace.sdk.core.instrumentation.HeaderRedactor
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import java.net.URL

/**
 * Default-deny redaction for event payload URLs and headers (SD-70, EVT-6, TRUST-5, XCUT-19).
 *
 * Mirrors Logging's allow-lists (falling back to Logging's defaults when Logging is absent) while
 * unconditionally redacting any registered secret header or secret query parameter (including those
 * registered on ancestor pipelines of a nested or bound side call) and passing allow-listed
 * URL-valued headers (`Location`, `Content-Location`) through [UrlRedactor.redact].
 */
internal object EventRedactor {
    internal const val REDACTED_VALUE: String = "REDACTED"

    /** The secret check's built-in secret headers, so events redact what it strips. */
    @get:JvmSynthetic
    internal val defaultSecretHeaderNames: Set<String> =
        OutboundSecretFilter.builtInHeaders.mapTo(HashSet()) { it.canonicalName }

    @JvmSynthetic
    internal fun redactUrl(
        call: Call,
        url: URL,
    ): String = redactUrl(call, url, call.effectiveSecretQueryParamNames())

    @JvmSynthetic
    internal fun redactUrl(
        call: Call,
        url: URL,
        secretQueryParamNames: Set<String>,
    ): String {
        val allowedQuery = call.plan?.allowedQueryParameterNames ?: UrlRedactor.DEFAULT_ALLOWED
        return UrlRedactor.redactPreNormalized(url, allowedQuery, secretQueryParamNames)
    }

    @JvmSynthetic
    internal fun redactHeaders(
        call: Call,
        headers: Headers,
    ): Headers {
        if (headers.isEmpty()) {
            return Headers.EMPTY
        }
        val plan = call.plan
        val allowedHeaderNames = plan?.allowedHeaderNames ?: HeaderRedactor.defaultAllowedHeaderLowerNames
        val allowedQueryParameterNames = plan?.allowedQueryParameterNames ?: UrlRedactor.DEFAULT_ALLOWED
        val secretQueryParamNames = call.effectiveSecretQueryParamNames()
        val builder = Headers.builder()
        for ((name, values) in headers.entries()) {
            appendRedactedHeader(
                builder = builder,
                name = name,
                values = values,
                disposition = HeaderRedactor.disposition(name, allowedHeaderNames, call.isSecretHeader(name)),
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
        disposition: HeaderRedactor.Disposition,
        allowedQueryParameterNames: Set<String>,
        secretQueryParamNames: Set<String>,
    ) {
        when (disposition) {
            HeaderRedactor.Disposition.HIDE -> {
                repeat(values.size) {
                    builder.addInbound(name, REDACTED_VALUE)
                }
            }
            HeaderRedactor.Disposition.REDACT_URL -> {
                for (i in values.indices) {
                    builder.addInbound(
                        name,
                        UrlRedactor.redactPreNormalized(values[i], allowedQueryParameterNames, secretQueryParamNames),
                    )
                }
            }
            HeaderRedactor.Disposition.SHOW -> {
                for (i in values.indices) {
                    builder.addInbound(name, values[i])
                }
            }
        }
    }
}
