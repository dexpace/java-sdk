/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class HeaderRedactorTest {
    @Test
    fun `Logging DEFAULT_ALLOWED_HEADERS returns HeaderRedactor default set`() {
        assertSame(HeaderRedactor.DEFAULT_ALLOWED_HEADERS, Logging.DEFAULT_ALLOWED_HEADERS)
    }

    @Test
    fun `disposition enforces show, redact-url, and hide rules consistently`() {
        val allowed = HeaderRedactor.defaultAllowedHeaderLowerNames
        assertEquals(HeaderRedactor.Disposition.SHOW, HeaderRedactor.disposition("accept", allowed))
        assertEquals(HeaderRedactor.Disposition.REDACT_URL, HeaderRedactor.disposition("location", allowed))
        assertEquals(HeaderRedactor.Disposition.HIDE, HeaderRedactor.disposition("authorization", allowed))
        assertEquals(HeaderRedactor.Disposition.HIDE, HeaderRedactor.disposition("x-custom", allowed))

        // Secret always wins even if allow-listed or URL-valued.
        assertEquals(HeaderRedactor.Disposition.HIDE, HeaderRedactor.disposition("accept", allowed, isSecret = true))
        assertEquals(HeaderRedactor.Disposition.HIDE, HeaderRedactor.disposition("location", allowed, isSecret = true))

        // Content-Location is URL-valued when explicitly allow-listed, hidden by default.
        assertEquals(HeaderRedactor.Disposition.HIDE, HeaderRedactor.disposition("content-location", allowed))
        assertEquals(
            HeaderRedactor.Disposition.REDACT_URL,
            HeaderRedactor.disposition("content-location", setOf("content-location")),
        )
        assertEquals(
            setOf(HttpHeaderName.LOCATION, HttpHeaderName.CONTENT_LOCATION),
            HeaderRedactor.URL_VALUED_HEADERS,
        )
    }

    @Test
    fun `formatHeaders redacts multi-value Location headers and hides unlisted names`() {
        val headers =
            Headers.builder()
                .add("Location", "https://u:pw@a.example/1?secret=s1")
                .add("Location", "https://b.example/2?api-version=1&code=s2")
                .add("X-Token", "secret1")
                .add("X-Token", "secret2")
                .build()
        assertEquals(
            "{location=[https://***:***@a.example/1?secret=***, https://b.example/2?api-version=1&code=***], " +
                "x-token=***}",
            HeaderRedactor.formatHeaders(headers),
        )
    }
}
