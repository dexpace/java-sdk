/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.internal.immutableSet
import java.util.Collections

/**
 * Single owner of header redaction rules across logging, pipeline events, and model `toString()`
 * output (CD-7, #303, #375, OBS-17, OBS-18).
 *
 * Owns the default header allow-list (exposed publicly via
 * [org.dexpace.sdk.core.http.pipeline.plugins.Logging.DEFAULT_ALLOWED_HEADERS]), the set of
 * URL-valued headers whose values must be passed through [UrlRedactor], and the single
 * show / redact-URL / hide decision shared by [org.dexpace.sdk.core.http.pipeline.events.EventRedactor],
 * [org.dexpace.sdk.core.http.pipeline.plugins.LoggingStage], and [Headers.toString].
 */
internal object HeaderRedactor {
    private const val TO_STRING_REDACTED: String = "***"

    /** Disposition for a header name under a given allow-list and secret predicate. */
    internal enum class Disposition {
        /** Emit values verbatim. */
        SHOW,

        /** Pass each value through [UrlRedactor] before emitting. */
        REDACT_URL,

        /** Hide the header's values with the caller's marker (`REDACTED` or `***`). */
        HIDE,
    }

    /**
     * Default diagnostic headers safe to log or render verbatim because they carry no credential
     * or session state. Unmodifiable.
     */
    @get:JvmSynthetic
    internal val DEFAULT_ALLOWED_HEADERS: Set<HttpHeaderName> =
        immutableSet(
            listOf(
                HttpHeaderName.ACCEPT,
                HttpHeaderName.ACCEPT_ENCODING,
                HttpHeaderName.ACCEPT_LANGUAGE,
                HttpHeaderName.CACHE_CONTROL,
                HttpHeaderName.CONNECTION,
                HttpHeaderName.CONTENT_DISPOSITION,
                HttpHeaderName.CONTENT_ENCODING,
                HttpHeaderName.CONTENT_LENGTH,
                HttpHeaderName.CONTENT_RANGE,
                HttpHeaderName.CONTENT_TYPE,
                HttpHeaderName.DATE,
                HttpHeaderName.ETAG,
                HttpHeaderName.EXPIRES,
                HttpHeaderName.HOST,
                HttpHeaderName.LAST_MODIFIED,
                HttpHeaderName.LOCATION,
                HttpHeaderName.RANGE,
                HttpHeaderName.RETRY_AFTER,
                HttpHeaderName.TRANSFER_ENCODING,
                HttpHeaderName.USER_AGENT,
                HttpHeaderName.VIA,
                HttpHeaderName.X_FORWARDED_FOR,
                HttpHeaderName.X_REQUEST_ID,
            ),
        )

    /** Canonical lower-case names of [DEFAULT_ALLOWED_HEADERS], backed by a `HashSet` for O(1) lookup. */
    @get:JvmSynthetic
    internal val defaultAllowedHeaderLowerNames: Set<String> =
        Collections.unmodifiableSet(
            DEFAULT_ALLOWED_HEADERS.mapTo(HashSet(DEFAULT_ALLOWED_HEADERS.size)) { it.canonicalName },
        )

    /**
     * Plain-URL-valued headers whose query/fragment may carry credentials (an OAuth code, a
     * pre-signed signature, an implicit-flow token) and therefore pass through [UrlRedactor] even
     * when allow-listed. Unmodifiable.
     */
    @get:JvmSynthetic
    internal val URL_VALUED_HEADERS: Set<HttpHeaderName> =
        immutableSet(listOf(HttpHeaderName.LOCATION, HttpHeaderName.CONTENT_LOCATION))

    /** Canonical lower-case names of [URL_VALUED_HEADERS]. */
    @get:JvmSynthetic
    internal val urlValuedLowerNames: Set<String> =
        Collections.unmodifiableSet(
            URL_VALUED_HEADERS.mapTo(HashSet(URL_VALUED_HEADERS.size)) { it.canonicalName },
        )

    /**
     * Classifies a canonical lower-case header [nameLower] as shown, URL-redacted, or hidden.
     */
    @JvmSynthetic
    internal fun disposition(
        nameLower: String,
        allowedHeaderLowerNames: Set<String>,
        isSecret: Boolean = false,
    ): Disposition =
        when {
            isSecret || nameLower !in allowedHeaderLowerNames -> Disposition.HIDE
            nameLower in urlValuedLowerNames -> Disposition.REDACT_URL
            else -> Disposition.SHOW
        }

    /**
     * Redacts one or more values of a URL-valued header using pre-normalized [allowedQueryLower]
     * and [secretQueryLower] sets, avoiding per-header set copying on hot logging paths.
     */
    @JvmSynthetic
    internal fun redactUrlValuesPreNormalized(
        values: List<String>,
        allowedQueryLower: Set<String>,
        secretQueryLower: Set<String>,
    ): String =
        if (values.size == 1) {
            UrlRedactor.redactPreNormalized(values[0], allowedQueryLower, secretQueryLower)
        } else {
            values.joinToString(", ") {
                UrlRedactor.redactPreNormalized(it, allowedQueryLower, secretQueryLower)
            }
        }

    /**
     * Renders [headers] for [Headers.toString] using the default allow-list: allow-listed names
     * render their value list (with URL-valued headers passed through [UrlRedactor]), and every
     * unlisted name renders as `***` (e.g. `{accept=[application/json], authorization=***}`).
     */
    @JvmSynthetic
    internal fun formatHeaders(headers: Headers): String {
        if (headers.isEmpty()) return "{}"
        return buildString {
            append('{')
            var first = true
            for ((name, values) in headers.entries()) {
                if (!first) {
                    append(", ")
                }
                first = false
                append(name).append('=')
                when (disposition(name, defaultAllowedHeaderLowerNames)) {
                    Disposition.HIDE -> append(TO_STRING_REDACTED)
                    Disposition.REDACT_URL -> {
                        append('[')
                        for (i in values.indices) {
                            if (i > 0) append(", ")
                            append(UrlRedactor.redactPreNormalized(values[i], UrlRedactor.DEFAULT_ALLOWED, emptySet()))
                        }
                        append(']')
                    }
                    Disposition.SHOW -> append(values)
                }
            }
            append('}')
        }
    }
}
