/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.testing.ManualClock
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Unit tests for internal [RetryAfter] and [maxPacingDelay] (SD-55, RETRY-13, RETRY-15..22).
 *
 * Covers numeric delay-seconds (integer and fractional), RFC 9110 §5.6.7 HTTP-dates (IMF-fixdate,
 * RFC 850 with the 50-year two-digit-year rule, and ANSI C `asctime()`), millisecond pacing
 * headers, `X-RateLimit-Reset` with positive jitter, ordered header precedence, lazy clock reads,
 * and the single-exit 365-day ceiling.
 */
class RetryAfterTest {
    private val now: Instant = Instant.parse("2024-06-01T12:00:00Z")

    private fun headers(vararg pairs: Pair<String, String>): Headers {
        val builder = Headers.Builder()
        for ((name, value) in pairs) {
            builder.set(name, value)
        }
        return builder.build()
    }

    private fun parseValue(
        name: HttpHeaderName,
        value: String,
        instant: Instant = now,
    ): Duration? = RetryAfter.parse(Headers.Builder().set(name, value).build(), listOf(name), ManualClock(instant))

    private fun formatImfDate(instant: Instant): String =
        DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.ofInstant(instant, ZoneOffset.UTC))

    // ---- Numeric Retry-After ----

    @Test
    fun `numeric Retry-After integer, zero, fractional, and whitespace parse accurately`() {
        assertEquals(Duration.ofSeconds(5), parseValue(HttpHeaderName.RETRY_AFTER, "5", now))
        assertEquals(Duration.ZERO, parseValue(HttpHeaderName.RETRY_AFTER, "0", now))
        assertEquals(Duration.ofSeconds(7), parseValue(HttpHeaderName.RETRY_AFTER, "  7  ", now))
        assertEquals(Duration.ofMillis(1500), parseValue(HttpHeaderName.RETRY_AFTER, "1.5", now))
        assertEquals(Duration.ofMillis(250), parseValue(HttpHeaderName.RETRY_AFTER, "0.25", now))
        assertEquals(Duration.ofMillis(2500), parseValue(HttpHeaderName.RETRY_AFTER, "2.5", now))
    }

    @Test
    fun `numeric Retry-After rejects negative, non-decimal, float suffix, hex-float, and NaN or Infinity`() {
        val rejected =
            listOf(
                "-5",
                "-1.5",
                "NaN",
                "Infinity",
                "-Infinity",
                "30d",
                "30f",
                "30D",
                "0x1p4",
                "+30",
                "1e3",
                ".5",
                "5.",
                "",
                "   ",
                "not-a-number",
            )
        for (raw in rejected) {
            assertNull(parseValue(HttpHeaderName.RETRY_AFTER, raw, now), "expected null for '$raw'")
        }
    }

    @Test
    fun `numeric Retry-After far-future and Long MAX_VALUE clamp to 365 days`() {
        val tenYearsSeconds = Duration.ofDays(3650).seconds.toString()
        assertEquals(maxPacingDelay, parseValue(HttpHeaderName.RETRY_AFTER, tenYearsSeconds, now))
        assertEquals(
            maxPacingDelay,
            parseValue(HttpHeaderName.RETRY_AFTER, Long.MAX_VALUE.toString(), now),
        )
        assertEquals(
            maxPacingDelay,
            parseValue(HttpHeaderName.RETRY_AFTER, "9".repeat(400), now),
        )
    }

    // ---- HTTP-date Retry-After (IMF-fixdate, RFC 850, asctime) ----

    @Test
    fun `IMF-fixdate Retry-After parses future, past, single-digit day, informational weekday, and zone aliases`() {
        assertEquals(
            Duration.ofSeconds(60),
            parseValue(HttpHeaderName.RETRY_AFTER, formatImfDate(now.plusSeconds(60)), now),
        )
        assertEquals(
            Duration.ZERO,
            parseValue(HttpHeaderName.RETRY_AFTER, formatImfDate(now.minusSeconds(60)), now),
        )
        // Single-digit day with inconsistent weekday (1 Jun 2024 is Saturday, not Monday)
        assertEquals(
            Duration.ofSeconds(30),
            parseValue(HttpHeaderName.RETRY_AFTER, "Mon, 1 Jun 2024 12:00:30 GMT", now),
        )
        // Zone aliases UTC, +0000, +00:00
        assertEquals(
            Duration.ofSeconds(15),
            parseValue(HttpHeaderName.RETRY_AFTER, "Sat, 01 Jun 2024 12:00:15 UTC", now),
        )
        assertEquals(
            Duration.ofSeconds(15),
            parseValue(HttpHeaderName.RETRY_AFTER, "Sat, 1 Jun 2024 12:00:15 +0000", now),
        )
        assertEquals(
            Duration.ofSeconds(15),
            parseValue(HttpHeaderName.RETRY_AFTER, "Sat, 1 Jun 2024 12:00:15 +00:00", now),
        )
        // Far-future clamps to 365 days
        assertEquals(
            maxPacingDelay,
            parseValue(HttpHeaderName.RETRY_AFTER, "Fri, 31 Dec 9999 23:59:59 GMT", now),
        )
        // Invalid calendar date and invalid weekday prefixes return null (RFC 9110 §5.6.7 / RETRY-15)
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "Sat, 31 Feb 2025 12:00:00 GMT", now))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "not-a-date", now))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "M, 01 Jun 2024 12:00:30 GMT", now))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "Mo, 01 Jun 2024 12:00:30 GMT", now))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "123, 01 Jun 2024 12:00:30 GMT", now))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "Xxx, 01 Jun 2024 12:00:30 GMT", now))
    }

    @Test
    fun `RFC 850 Retry-After applies RFC 9110 50-year rule`() {
        val clock = ManualClock(Instant.parse("2026-12-16T00:00:00Z"))
        val ref = clock.now()

        // Classic RFC 9110 example: Sunday, 06-Nov-94 08:49:37 GMT -> 1994 (past -> ZERO, NOT 2094!)
        val parsed94 = RetryAfter.parseHttpDateInstant("Sunday, 06-Nov-94 08:49:37 GMT", ref)
        assertEquals(Instant.parse("1994-11-06T08:49:37Z"), parsed94)
        assertEquals(
            Duration.ZERO,
            parseValue(HttpHeaderName.RETRY_AFTER, "Sunday, 06-Nov-94 08:49:37 GMT", ref),
        )

        // Either side of the 50-year cutoff from 2026-12-16: -75 -> 2075 (future), -77 -> 1977 (past)
        val parsed75 = RetryAfter.parseHttpDateInstant("Sunday, 06-Nov-75 08:49:37 GMT", ref)
        assertEquals(Instant.parse("2075-11-06T08:49:37Z"), parsed75)
        assertEquals(
            maxPacingDelay,
            parseValue(HttpHeaderName.RETRY_AFTER, "Sunday, 06-Nov-75 08:49:37 GMT", ref),
        )

        val parsed77 = RetryAfter.parseHttpDateInstant("Sunday, 06-Nov-77 08:49:37 GMT", ref)
        assertEquals(Instant.parse("1977-11-06T08:49:37Z"), parsed77)
        assertEquals(
            Duration.ZERO,
            parseValue(HttpHeaderName.RETRY_AFTER, "Sunday, 06-Nov-77 08:49:37 GMT", ref),
        )

        // Exact 50-year boundary year 2076: Dec 15 -> 2076, Dec 17 -> 1976
        assertEquals(
            Instant.parse("2076-12-15T00:00:00Z"),
            RetryAfter.parseHttpDateInstant("Tuesday, 15-Dec-76 00:00:00 GMT", ref),
        )
        assertEquals(
            Instant.parse("1976-12-17T00:00:00Z"),
            RetryAfter.parseHttpDateInstant("Friday, 17-Dec-76 00:00:00 GMT", ref),
        )
    }

    @Test
    fun `RFC 850 Retry-After parses near-future, single-digit day, century wrap, and rejects malformed`() {
        val ref = Instant.parse("2026-12-16T00:00:00Z")
        assertEquals(
            Duration.ofSeconds(45),
            parseValue(
                HttpHeaderName.RETRY_AFTER,
                "Monday, 16-Dec-26 00:00:45 GMT",
                ref,
            ),
        )
        assertEquals(
            Duration.ofSeconds(60),
            parseValue(
                HttpHeaderName.RETRY_AFTER,
                "Monday, 6-Nov-94 08:49:37 GMT",
                Instant.parse("1994-11-06T08:48:37Z"),
            ),
        )

        // Century wrap: in 2080, -10 is 2110 (30 years ahead, <= 50)
        val ref2080 = Instant.parse("2080-06-01T00:00:00Z")
        assertEquals(
            Instant.parse("2110-06-01T00:00:00Z"),
            RetryAfter.parseHttpDateInstant("Sunday, 01-Jun-10 00:00:00 GMT", ref2080),
        )

        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "Funday, 06-Nov-94 08:49:37 GMT", ref))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "Sunday, 31-Feb-26 08:49:37 GMT", ref))
    }

    @Test
    fun `asctime Retry-After parses double-space single-digit day, two-digit day, future, and past`() {
        val beforeNov6 = Instant.parse("1994-11-06T08:48:37Z")
        assertEquals(
            Duration.ofMinutes(1),
            parseValue(HttpHeaderName.RETRY_AFTER, "Sun Nov  6 08:49:37 1994", beforeNov6),
        )
        // Single space before single-digit day and inconsistent weekday
        assertEquals(
            Duration.ofMinutes(1),
            parseValue(HttpHeaderName.RETRY_AFTER, "Mon Nov 6 08:49:37 1994", beforeNov6),
        )
        // Past asctime yields ZERO
        assertEquals(
            Duration.ZERO,
            parseValue(HttpHeaderName.RETRY_AFTER, "Sun Nov  6 08:49:37 1994", now),
        )
        // Two-digit day in future
        assertEquals(
            Duration.ofSeconds(20),
            parseValue(
                HttpHeaderName.RETRY_AFTER,
                "Sat Jun 01 12:00:20 2024",
                now,
            ),
        )
        // Malformed asctime
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "Xxx Nov  6 08:49:37 1994", now))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER, "Sun Feb 30 08:49:37 2026", now))
    }

    // ---- Millisecond variants ----

    @Test
    fun `retry-after-ms, x-ms-retry-after-ms, and custom headers parse milliseconds and clamp at 365 days`() {
        assertEquals(Duration.ofMillis(1500), parseValue(HttpHeaderName.RETRY_AFTER_MS, "1500", now))
        assertEquals(
            Duration.ofMillis(2500),
            parseValue(HttpHeaderName.X_MS_RETRY_AFTER_MS, "2500", now),
        )
        assertEquals(Duration.ZERO, parseValue(HttpHeaderName.RETRY_AFTER_MS, "0", now))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER_MS, "-100", now))
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER_MS, "soon", now))

        // Unknown header falls back to ms
        val custom = HttpHeaderName.of("X-Custom-Retry-After-Ms")
        assertEquals(Duration.ofMillis(640), parseValue(custom, "640", now))

        // Oversized millisecond hints clamp cleanly to 365 days (never overflow toNanos())
        val hugeMs = parseValue(HttpHeaderName.RETRY_AFTER_MS, "9223372036855", now)
        assertEquals(maxPacingDelay, hugeMs)
        assertEquals(maxPacingDelay.toNanos(), hugeMs?.toNanos())

        val maxLongMs = parseValue(HttpHeaderName.X_MS_RETRY_AFTER_MS, Long.MAX_VALUE.toString(), now)
        assertEquals(maxPacingDelay, maxLongMs)

        // Overflow past Long returns null
        assertNull(parseValue(HttpHeaderName.RETRY_AFTER_MS, "99999999999999999999999999", now))
    }

    // ---- X-RateLimit-Reset & single exit clamp ----

    @Test
    fun `X-RateLimit-Reset parses epoch jittered to 100-120 percent, past to zero, negative and malformed to null`() {
        val header = HttpHeaderName.of("X-RateLimit-Reset")
        val resetAt = now.plusSeconds(10).epochSecond
        val baseNanos = Duration.ofSeconds(10).toNanos()
        val upperNanos = (baseNanos.toDouble() * 1.2).toLong()
        repeat(50) {
            val result = parseValue(header, resetAt.toString(), now)
            assertNotNull(result)
            val nanos = result.toNanos()
            assertTrue(nanos in baseNanos..upperNanos, "jittered nanos $nanos must be in [$baseNanos, $upperNanos]")
        }

        val pastEpoch = now.minusSeconds(5).epochSecond.toString()
        assertEquals(Duration.ZERO, parseValue(header, pastEpoch, now))
        assertEquals(Duration.ZERO, parseValue(header, now.epochSecond.toString(), now))
        assertNull(parseValue(header, "-1", now))
        assertNull(parseValue(header, "not-an-epoch", now))
    }

    @Test
    fun `X-RateLimit-Reset values below one billion are delta seconds and one billion or more are Unix epochs`() {
        val header = HttpHeaderName.of("X-RateLimit-Reset")
        val unusedClock =
            object : org.dexpace.sdk.core.config.Clock {
                override fun now(): Instant = error("delta-seconds must not read clock.now()")

                override fun nanoTime(): Long = 0L

                override fun sleep(duration: Duration) = Unit
            }
        // 0 -> Duration.ZERO without reading clock
        assertEquals(Duration.ZERO, RetryAfter.parse(headers("X-RateLimit-Reset" to "0"), listOf(header), unusedClock))

        // 30 -> 30s..36s jittered delta without reading clock
        val min30 = Duration.ofSeconds(30).toNanos()
        val max30 = (min30.toDouble() * 1.2).toLong()
        repeat(50) {
            val d = RetryAfter.parse(headers("X-RateLimit-Reset" to "30"), listOf(header), unusedClock)
            assertNotNull(d)
            assertTrue(d.toNanos() in min30..max30, "expected 30s..36s, got $d")
        }

        // 999_999_999 (just below 1e9) -> delta seconds clamped to 365 days without reading clock
        assertEquals(
            maxPacingDelay,
            RetryAfter.parse(headers("X-RateLimit-Reset" to "999999999"), listOf(header), unusedClock),
        )

        // 1_000_000_000 (2001-09-09) -> Unix epoch in the past relative to 2024 -> Duration.ZERO
        assertEquals(Duration.ZERO, parseValue(header, "1000000000", now))
    }

    @Test
    fun `X-RateLimit-Reset far-future and Long MAX_VALUE over 2 clamp strictly to 365 days at the single exit`() {
        val header = HttpHeaderName.of("X-RateLimit-Reset")
        val extremeInputs =
            listOf(
                now.plus(Duration.ofDays(400)).epochSecond.toString(),
                "99999999999",
                (Long.MAX_VALUE / 2).toString(),
                Long.MAX_VALUE.toString(),
            )
        // Multiple draws ensure any jitter applied AFTER the clamp would exceed maxPacingDelay.
        for (input in extremeInputs) {
            repeat(50) {
                val result = parseValue(header, input, now)
                assertNotNull(result, "expected clamped duration for X-RateLimit-Reset=$input")
                assertTrue(
                    result <= maxPacingDelay,
                    "X-RateLimit-Reset=$input exceeded 365-day ceiling: $result > $maxPacingDelay",
                )
                assertEquals(maxPacingDelay, result)
            }
        }
    }

    // ---- Ordered header list precedence ----

    @Test
    fun `parse walks configured header list in order, falls through malformed values, and ignores unlisted headers`() {
        val defaultHeaders = Retry.defaultRetryAfterHeaders
        val rateLimitReset = HttpHeaderName.of("X-RateLimit-Reset")
        val futureEpoch = now.plusSeconds(60).epochSecond.toString()

        // First parseable header wins
        assertEquals(
            Duration.ofSeconds(4),
            RetryAfter.parse(
                headers("Retry-After" to "4", "retry-after-ms" to "9999"),
                defaultHeaders,
                ManualClock(now),
            ),
        )
        // Malformed earlier header falls through to next header
        assertEquals(
            Duration.ofMillis(1750),
            RetryAfter.parse(
                headers("Retry-After" to "bad", "retry-after-ms" to "bad", "x-ms-retry-after-ms" to "1750"),
                defaultHeaders,
                ManualClock(now),
            ),
        )
        // X-RateLimit-Reset is ignored under the default header list
        assertNull(RetryAfter.parse(headers("X-RateLimit-Reset" to futureEpoch), defaultHeaders, ManualClock(now)))
        // X-RateLimit-Reset IS parsed when caller lists it
        val withRateLimit = defaultHeaders + rateLimitReset
        val parsed = RetryAfter.parse(headers("X-RateLimit-Reset" to futureEpoch), withRateLimit, ManualClock(now))
        assertNotNull(parsed)
        assertTrue(parsed >= Duration.ofSeconds(60))

        // Reversed custom precedence puts retry-after-ms first
        val reversed = listOf(HttpHeaderName.RETRY_AFTER_MS, HttpHeaderName.RETRY_AFTER)
        assertEquals(
            Duration.ofMillis(200),
            RetryAfter.parse(headers("Retry-After" to "10", "retry-after-ms" to "200"), reversed, ManualClock(now)),
        )
        // Empty headers returns null
        assertNull(RetryAfter.parse(Headers.builder().build(), defaultHeaders, ManualClock(now)))
    }

    @Test
    fun `parse with Clock defers clock reads to HTTP-date and X-RateLimit-Reset only`() {
        val defaultHeaders = Retry.defaultRetryAfterHeaders

        val absentClock = ManualClock(now)
        assertNull(RetryAfter.parse(headers("Content-Type" to "application/json"), defaultHeaders, absentClock))
        assertEquals(0L, absentClock.readCount, "Clock must not be read when no pacing header is present")

        val numericClock = ManualClock(now)
        assertEquals(
            Duration.ofSeconds(5),
            RetryAfter.parse(headers("Retry-After" to "5"), defaultHeaders, numericClock),
        )
        assertEquals(0L, numericClock.readCount, "Clock must not be read for numeric Retry-After")

        val msClock = ManualClock(now)
        assertEquals(
            Duration.ofMillis(1500),
            RetryAfter.parse(headers("retry-after-ms" to "1500"), defaultHeaders, msClock),
        )
        assertEquals(0L, msClock.readCount, "Clock must not be read for retry-after-ms")

        val dateClock = ManualClock(now)
        assertEquals(
            Duration.ofSeconds(30),
            RetryAfter.parse(headers("Retry-After" to formatImfDate(now.plusSeconds(30))), defaultHeaders, dateClock),
        )
        assertEquals(1L, dateClock.readCount, "Clock should be read once for HTTP-date Retry-After")
    }

    @Test
    fun `clampPacingDelay floors negative durations to zero and caps at 365 days`() {
        assertEquals(Duration.ZERO, RetryAfter.clampPacingDelay(Duration.ofSeconds(-5)))
        assertEquals(Duration.ZERO, RetryAfter.clampPacingDelay(Duration.ZERO))
        assertEquals(Duration.ofSeconds(30), RetryAfter.clampPacingDelay(Duration.ofSeconds(30)))
        assertEquals(maxPacingDelay, RetryAfter.clampPacingDelay(Duration.ofDays(366)))
    }

    @Test
    fun `a clock that throws while dating a Retry-After reads as no hint`() {
        val throwingClock =
            object : Clock {
                override fun now(): Instant = error("clock-now-boom")

                override fun nanoTime(): Long = 0L

                override fun sleep(duration: Duration) {}
            }
        val dated = headers("Retry-After" to "Wed, 21 Oct 2099 07:28:00 GMT")
        assertNull(RetryAfter.parse(dated, Retry.defaultRetryAfterHeaders, throwingClock))
        // A later header that needs no clock is still read.
        assertEquals(
            Duration.ofMillis(250),
            RetryAfter.parse(
                headers("Retry-After" to "Wed, 21 Oct 2099 07:28:00 GMT", "retry-after-ms" to "250"),
                Retry.defaultRetryAfterHeaders,
                throwingClock,
            ),
        )
    }
}
