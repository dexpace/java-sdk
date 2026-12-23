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
import org.dexpace.sdk.core.http.pipeline.SecretCheck
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.instrumentation.HeaderValueRedactor
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import java.net.URL

/**
 * Internal marker implemented by sinks (such as `Monitor`'s sink) that can report cheaply whether
 * any subscriber is currently registered, letting the engine skip async continuation frames when
 * every installed sink is idle (NFR-18, EVT-2).
 */
internal interface IdleAwareEventSink {
    val hasSubscribers: Boolean
}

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

    internal val emptyHeaders: Headers = Headers.builder().build()

    /** Logging's default allow-list, so events and logs reveal the same header values. */
    internal val defaultAllowedHeaderNames: Set<String> =
        Logging.defaultAllowedHeaders.mapTo(HashSet()) { it.caseInsensitiveName }

    /** The secret check's built-in secret headers, so events redact what it strips. */
    internal val defaultSecretHeaderNames: Set<String> =
        SecretCheck.builtInHeaders.mapTo(HashSet()) { it.caseInsensitiveName }

    internal fun redactUrl(
        call: Call,
        url: URL,
    ): String {
        val plan = call.plan
        val allowedQuery = plan?.allowedQueryParamNames ?: UrlRedactor.DEFAULT_ALLOWED
        return UrlRedactor.redact(url, allowedQuery, call.effectiveSecretQueryParamNames())
    }

    internal fun redactHeaders(
        call: Call,
        headers: Headers,
    ): Headers {
        if (headers.isEmpty()) {
            return emptyHeaders
        }
        val plan = call.plan
        val allowedHeaderNames = plan?.allowedHeaderNames ?: defaultAllowedHeaderNames
        val allowedQueryParamNames = plan?.allowedQueryParamNames ?: UrlRedactor.DEFAULT_ALLOWED
        val secretQueryParamNames = call.effectiveSecretQueryParamNames()
        val builder = Headers.builder()
        headers.forEachEntry { name, values ->
            appendRedactedHeader(
                builder = builder,
                name = name,
                values = values,
                allowed = name in allowedHeaderNames && !call.isSecretHeader(name),
                allowedQueryParamNames = allowedQueryParamNames,
                secretQueryParamNames = secretQueryParamNames,
            )
        }
        return builder.build()
    }

    internal fun redactHeaders(
        headers: Headers,
        allowedHeaderNames: Set<String>,
        secretHeaderNames: Set<String>,
        allowedQueryParamNames: Set<String>,
        secretQueryParamNames: Set<String>,
    ): Headers {
        if (headers.isEmpty()) {
            return emptyHeaders
        }
        val builder = Headers.builder()
        headers.forEachEntry { name, values ->
            appendRedactedHeader(
                builder = builder,
                name = name,
                values = values,
                allowed = name in allowedHeaderNames && name !in secretHeaderNames,
                allowedQueryParamNames = allowedQueryParamNames,
                secretQueryParamNames = secretQueryParamNames,
            )
        }
        return builder.build()
    }

    @Suppress("LongParameterList")
    private fun appendRedactedHeader(
        builder: Headers.Builder,
        name: String,
        values: List<String>,
        allowed: Boolean,
        allowedQueryParamNames: Set<String>,
        secretQueryParamNames: Set<String>,
    ) {
        if (!allowed) {
            repeat(values.size) {
                builder.addUnsafeNonAscii(name, REDACTED_VALUE)
            }
        } else if (name in HeaderValueRedactor.urlValuedLowerNames) {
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
}
