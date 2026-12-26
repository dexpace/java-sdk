/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.http.common.HttpHeaderName

/**
 * Identifies URL-valued headers whose values must be passed through [UrlRedactor] when logged or
 * emitted in events.
 *
 * Shared by [org.dexpace.sdk.core.http.pipeline.plugins.Logging] and
 * [org.dexpace.sdk.core.http.pipeline.events.EventRedactor] so the URL-valued header set lives in
 * one place without drift.
 */
internal object HeaderValueRedactor {
    /**
     * Allowed headers whose value is a URL: their query/fragment can carry credentials (an OAuth
     * code, a pre-signed signature, an implicit-flow token), so they are redacted through
     * [UrlRedactor] rather than logged verbatim. Kept to the plain-URL-valued headers only —
     * headers like `Link`/`Refresh` have non-plain-URL syntax [UrlRedactor.redactUrlValue] is not
     * built for.
     */
    internal val URL_VALUED_HEADERS: Set<HttpHeaderName> =
        setOf(HttpHeaderName.LOCATION, HttpHeaderName.CONTENT_LOCATION)

    internal val urlValuedLowerNames: Set<String> =
        URL_VALUED_HEADERS.mapTo(HashSet()) { it.caseInsensitiveName }

    /**
     * Redacts one or more values of a URL-valued header using pre-normalized [allowedQueryLower]
     * and [secretQueryLower] sets, avoiding per-header set copying on hot logging paths.
     */
    internal fun redactUrlValuesPreNormalized(
        values: List<String>,
        allowedQueryLower: Set<String>,
        secretQueryLower: Set<String>,
    ): String =
        if (values.size == 1) {
            UrlRedactor.redactUrlValuePreNormalized(values[0], allowedQueryLower, secretQueryLower)
        } else {
            values.joinToString(", ") {
                UrlRedactor.redactUrlValuePreNormalized(it, allowedQueryLower, secretQueryLower)
            }
        }
}
