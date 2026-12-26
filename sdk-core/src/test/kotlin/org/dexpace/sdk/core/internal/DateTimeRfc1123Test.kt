/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.http.pipeline.plugins.RetryAfter
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals

class DateTimeRfc1123Test {
    @Test
    fun `format epoch produces canonical RFC 1123 string`() {
        assertEquals(
            "Thu, 01 Jan 1970 00:00:00 GMT",
            DateTimeRfc1123.format(Instant.EPOCH),
        )
    }

    @Test
    fun `format 2024-01-01 midnight UTC`() {
        assertEquals(
            "Mon, 01 Jan 2024 00:00:00 GMT",
            DateTimeRfc1123.format(Instant.parse("2024-01-01T00:00:00Z")),
        )
    }

    @Test
    fun `format pre-EPOCH instant`() {
        assertEquals(
            "Wed, 31 Dec 1969 23:59:59 GMT",
            DateTimeRfc1123.format(Instant.parse("1969-12-31T23:59:59Z")),
        )
    }

    @Test
    fun `formatted dates read back through the Retry-After parser`() {
        val samples =
            listOf(
                Instant.parse("2024-01-01T00:00:00Z"),
                Instant.parse("1994-11-06T08:49:37Z"),
                Instant.parse("2099-12-31T23:59:59Z"),
                Instant.parse("1970-01-01T00:00:00Z"),
                Instant.parse("1999-06-15T12:34:56Z"),
            )
        for (sample in samples) {
            val formatted = DateTimeRfc1123.format(sample)
            val parsed = RetryAfter.parseHttpDateInstant(formatted, sample)
            assertEquals(sample, parsed, "round-trip failed for $sample (formatted=$formatted)")
        }
    }
}
