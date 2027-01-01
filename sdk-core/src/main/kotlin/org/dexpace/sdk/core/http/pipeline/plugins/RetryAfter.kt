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
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.format.SignStyle
import java.time.temporal.ChronoField
import java.util.Locale
import java.util.concurrent.ThreadLocalRandom

/**
 * Single 365-day ceiling shared by [RetryAfter] (its single-exit clamp) and [RetryStage] (its
 * chosen-delay clamp before `maxWait` and deadline comparisons) (SD-55, RETRY-13, RETRY-18, #412).
 */
@get:JvmSynthetic
internal val maxPacingDelay: Duration = Duration.ofDays(365)

/**
 * Internal pacing-header parser for the [Retry] plugin (SD-55, RETRY-15..22, #266, #314, #405, #412).
 *
 * Walks one ordered header list, parses each header by its name's semantics, applies the single
 * [maxPacingDelay] ceiling at its sole exit, and is total (never throws for any header value).
 */
internal object RetryAfter {
    private const val KEY_RETRY_AFTER: String = "retry-after"
    private const val KEY_X_RATELIMIT_RESET: String = "x-ratelimit-reset"
    private const val RATE_LIMIT_RESET_JITTER_MIN: Double = 1.0
    private const val RATE_LIMIT_RESET_JITTER_MAX: Double = 1.2
    private const val RATE_LIMIT_RESET_EPOCH_THRESHOLD: Long = 1_000_000_000L
    private const val NANOS_PER_SECOND: Double = 1_000_000_000.0
    private const val CENTURY_YEARS: Int = 100
    private const val RFC850_FUTURE_CUTOFF_YEARS: Int = 50
    private const val IMF_WEEKDAY_LENGTH: Int = 3
    private const val ZONE_UTC_LEN: Int = 4
    private const val ZONE_NUMERIC_COLON_LEN: Int = 7
    private const val IMF_YEAR_DIGITS: Int = 4
    private const val TWO_DIGIT_FIELD: Int = 2
    private const val RFC850_GROUP_WEEKDAY: Int = 1
    private const val RFC850_GROUP_DAY: Int = 2
    private const val RFC850_GROUP_MONTH: Int = 3
    private const val RFC850_GROUP_YEAR: Int = 4
    private const val RFC850_GROUP_HOUR: Int = 5
    private const val RFC850_GROUP_MINUTE: Int = 6
    private const val RFC850_GROUP_SECOND: Int = 7
    private const val RFC850_GROUP_ZONE: Int = 8
    private const val ASCTIME_GROUP_WEEKDAY: Int = 1
    private const val ASCTIME_GROUP_MONTH: Int = 2
    private const val ASCTIME_GROUP_DAY: Int = 3
    private const val ASCTIME_GROUP_HOUR: Int = 4
    private const val ASCTIME_GROUP_MINUTE: Int = 5
    private const val ASCTIME_GROUP_SECOND: Int = 6
    private const val ASCTIME_GROUP_YEAR: Int = 7

    private val maxDelaySeconds: Double = maxPacingDelay.seconds.toDouble()

    private val numericSeconds: Regex = Regex("""^\d+(\.\d+)?$""")

    private val rfc850Regex: Regex =
        Regex("""^([A-Za-z]+),\s*(\d{1,2})-([A-Za-z]{3})-(\d{2})\s+(\d{2}):(\d{2}):(\d{2})\s+(.+)$""")

    private val asctimeRegex: Regex =
        Regex("""^([A-Za-z]{3})\s+([A-Za-z]{3})\s+(\d{1,2})\s+(\d{2}):(\d{2}):(\d{2})\s+(\d{4})$""")

    private val shortWeekdays: Set<String> =
        setOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")

    private val longWeekdays: Set<String> =
        setOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

    private val months: Map<String, Int> =
        mapOf(
            "jan" to 1,
            "feb" to 2,
            "mar" to 3,
            "apr" to 4,
            "may" to 5,
            "jun" to 6,
            "jul" to 7,
            "aug" to 8,
            "sep" to 9,
            "oct" to 10,
            "nov" to 11,
            "dec" to 12,
        )

    private val imfSingleDayParser: DateTimeFormatter =
        DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendValue(ChronoField.DAY_OF_MONTH, 1, TWO_DIGIT_FIELD, SignStyle.NOT_NEGATIVE)
            .appendLiteral(' ')
            .appendPattern("MMM")
            .appendLiteral(' ')
            .appendValue(ChronoField.YEAR, IMF_YEAR_DIGITS)
            .appendLiteral(' ')
            .appendValue(ChronoField.HOUR_OF_DAY, TWO_DIGIT_FIELD)
            .appendLiteral(':')
            .appendValue(ChronoField.MINUTE_OF_HOUR, TWO_DIGIT_FIELD)
            .appendLiteral(':')
            .appendValue(ChronoField.SECOND_OF_MINUTE, TWO_DIGIT_FIELD)
            .appendLiteral(' ')
            .appendOffset("+HHMM", "GMT")
            .toFormatter(Locale.US)
            .withResolverStyle(ResolverStyle.STRICT)

    /**
     * Walks [headerNames] in order and returns the first parseable pacing delay from [headers],
     * reading [clock] lazily only when an HTTP-date or `X-RateLimit-Reset` branch needs an instant.
     */
    @JvmSynthetic
    internal fun parse(
        headers: Headers,
        headerNames: List<HttpHeaderName>,
        clock: Clock,
    ): Duration? {
        var cachedNow: Instant? = null
        val nowProvider: () -> Instant = { cachedNow ?: clock.now().also { cachedNow = it } }
        for (i in headerNames.indices) {
            val name = headerNames[i]
            val raw = headers.get(name) ?: continue
            val parsed =
                try {
                    parseHeaderValueLazy(name, raw, nowProvider)
                } catch (_: RuntimeException) {
                    // Only the caller's clock can throw here. The parser never throws (RETRY-16), so a
                    // value it cannot date reads as no hint and Retry falls back to backoff (RETRY-22).
                    null
                }
            parsed?.let { return it }
        }
        return null
    }

    private fun parseHeaderValueLazy(
        name: HttpHeaderName,
        value: String,
        nowProvider: () -> Instant,
    ): Duration? {
        val trimmed = value.trim()
        if (trimmed.isEmpty()) {
            return null
        }
        val parsed =
            when (name.canonicalName) {
                KEY_RETRY_AFTER -> parseNumericSeconds(trimmed) ?: parseHttpDate(trimmed, nowProvider)
                KEY_X_RATELIMIT_RESET -> parseUnixEpochWithJitter(trimmed, nowProvider)
                else -> parseMillis(trimmed)
            } ?: return null
        return clampPacingDelay(parsed)
    }

    /** Clamps [duration] into `[Duration.ZERO, maxPacingDelay]`. */
    @JvmSynthetic
    internal fun clampPacingDelay(duration: Duration): Duration =
        when {
            duration.isNegative -> Duration.ZERO
            duration > maxPacingDelay -> maxPacingDelay
            else -> duration
        }

    /**
     * Parses an RFC 9110 §5.6.7 HTTP-date (IMF-fixdate, RFC 850 with the 50-year two-digit-year
     * rule relative to [now], or ANSI C `asctime()`) into an [Instant], or `null` if malformed.
     */
    @JvmSynthetic
    internal fun parseHttpDateInstant(
        value: String,
        now: Instant,
    ): Instant? =
        parseImfFixdateInstant(value)
            ?: parseRfc850Instant(value, now)
            ?: parseAsctimeInstant(value)

    private fun parseNumericSeconds(value: String): Duration? {
        if (!numericSeconds.matches(value)) {
            return null
        }
        val seconds = value.toDoubleOrNull() ?: return null
        if (seconds >= maxDelaySeconds) {
            return maxPacingDelay
        }
        return Duration.ofNanos((seconds * NANOS_PER_SECOND).toLong())
    }

    private fun parseMillis(value: String): Duration? {
        val millis = value.toLongOrNull() ?: return null
        if (millis < 0L) {
            return null
        }
        return Duration.ofMillis(millis)
    }

    private fun parseHttpDate(
        value: String,
        nowProvider: () -> Instant,
    ): Duration? {
        val now = nowProvider()
        val parsed = parseHttpDateInstant(value, now) ?: return null
        return Duration.between(now, parsed)
    }

    private fun parseUnixEpochWithJitter(
        value: String,
        nowProvider: () -> Instant,
    ): Duration? {
        val seconds = value.toLongOrNull() ?: return null
        if (seconds < 0L) {
            return null
        }
        val baseNanos =
            when {
                seconds == 0L -> 0L
                seconds < RATE_LIMIT_RESET_EPOCH_THRESHOLD ->
                    if (seconds > maxPacingDelay.seconds) {
                        maxPacingDelay.toNanos()
                    } else {
                        Duration.ofSeconds(seconds).toNanos()
                    }
                else -> epochResetBaseNanos(seconds, nowProvider())
            }
        if (baseNanos <= 0L) {
            return Duration.ZERO
        }
        val factor = ThreadLocalRandom.current().nextDouble(RATE_LIMIT_RESET_JITTER_MIN, RATE_LIMIT_RESET_JITTER_MAX)
        val jitteredNanos = (baseNanos.toDouble() * factor).toLong().coerceAtLeast(0L)
        return Duration.ofNanos(jitteredNanos)
    }

    private fun epochResetBaseNanos(
        epochSeconds: Long,
        now: Instant,
    ): Long {
        val nowSec = now.epochSecond
        if (epochSeconds <= nowSec) {
            return 0L
        }
        val deltaSeconds =
            if (nowSec < 0L && epochSeconds > Long.MAX_VALUE + nowSec) {
                maxPacingDelay.seconds + 1L
            } else {
                epochSeconds - nowSec
            }
        return if (deltaSeconds > maxPacingDelay.seconds) {
            maxPacingDelay.toNanos()
        } else {
            Duration.ofSeconds(deltaSeconds, -now.nano.toLong()).toNanos().coerceAtLeast(0L)
        }
    }

    private fun parseImfFixdateInstant(value: String): Instant? {
        val normalized = normalizeZone(value)
        val withoutWeekday = stripShortWeekday(normalized) ?: return null
        return try {
            Instant.from(imfSingleDayParser.parse(withoutWeekday))
        } catch (_: DateTimeException) {
            null
        }
    }

    @Suppress("ReturnCount")
    private fun parseRfc850Instant(
        value: String,
        now: Instant,
    ): Instant? {
        val match = rfc850Regex.matchEntire(value) ?: return null
        val weekday = match.groupValues[RFC850_GROUP_WEEKDAY].lowercase(Locale.US)
        if (weekday !in longWeekdays && weekday !in shortWeekdays) {
            return null
        }
        val day = match.groupValues[RFC850_GROUP_DAY].toIntOrNull() ?: return null
        val month = months[match.groupValues[RFC850_GROUP_MONTH].lowercase(Locale.US)] ?: return null
        val twoDigitYear = match.groupValues[RFC850_GROUP_YEAR].toIntOrNull() ?: return null
        val hour = match.groupValues[RFC850_GROUP_HOUR].toIntOrNull() ?: return null
        val minute = match.groupValues[RFC850_GROUP_MINUTE].toIntOrNull() ?: return null
        val second = match.groupValues[RFC850_GROUP_SECOND].toIntOrNull() ?: return null
        val offset = parseZoneOffset(match.groupValues[RFC850_GROUP_ZONE]) ?: return null
        return resolveRfc850Instant(now, twoDigitYear, month, day, hour, minute, second, offset)
    }

    @Suppress("LongParameterList")
    private fun resolveRfc850Instant(
        now: Instant,
        twoDigitYear: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        offset: ZoneOffset,
    ): Instant? {
        val nowUtc = now.atOffset(ZoneOffset.UTC)
        val nowYear = nowUtc.year
        var candidateYear = (nowYear / CENTURY_YEARS) * CENTURY_YEARS + twoDigitYear
        if (candidateYear < nowYear - RFC850_FUTURE_CUTOFF_YEARS) {
            candidateYear += CENTURY_YEARS
        } else if (candidateYear > nowYear + RFC850_FUTURE_CUTOFF_YEARS) {
            candidateYear -= CENTURY_YEARS
        }
        val candidate = buildOffsetDateTime(candidateYear, month, day, hour, minute, second, offset) ?: return null
        val cutoff = nowUtc.plusYears(RFC850_FUTURE_CUTOFF_YEARS.toLong()).toInstant()
        val candidateInstant = candidate.toInstant()
        return if (candidateInstant.isAfter(cutoff)) {
            buildOffsetDateTime(candidateYear - CENTURY_YEARS, month, day, hour, minute, second, offset)?.toInstant()
        } else {
            candidateInstant
        }
    }

    @Suppress("ReturnCount")
    private fun parseAsctimeInstant(value: String): Instant? {
        val match = asctimeRegex.matchEntire(value) ?: return null
        val weekday = match.groupValues[ASCTIME_GROUP_WEEKDAY].lowercase(Locale.US)
        if (weekday !in shortWeekdays) {
            return null
        }
        val month = months[match.groupValues[ASCTIME_GROUP_MONTH].lowercase(Locale.US)] ?: return null
        val day = match.groupValues[ASCTIME_GROUP_DAY].toIntOrNull() ?: return null
        val hour = match.groupValues[ASCTIME_GROUP_HOUR].toIntOrNull() ?: return null
        val minute = match.groupValues[ASCTIME_GROUP_MINUTE].toIntOrNull() ?: return null
        val second = match.groupValues[ASCTIME_GROUP_SECOND].toIntOrNull() ?: return null
        val year = match.groupValues[ASCTIME_GROUP_YEAR].toIntOrNull() ?: return null
        return buildOffsetDateTime(year, month, day, hour, minute, second, ZoneOffset.UTC)?.toInstant()
    }

    private fun buildOffsetDateTime(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        second: Int,
        offset: ZoneOffset,
    ): OffsetDateTime? =
        try {
            OffsetDateTime.of(year, month, day, hour, minute, second, 0, offset)
        } catch (_: DateTimeException) {
            null
        }

    private fun parseZoneOffset(zoneToken: String): ZoneOffset? {
        val trimmed = zoneToken.trim()
        return when {
            trimmed.equals("GMT", ignoreCase = true) || trimmed.equals("UTC", ignoreCase = true) -> ZoneOffset.UTC
            else ->
                try {
                    ZoneOffset.of(trimmed)
                } catch (_: DateTimeException) {
                    null
                }
        }
    }

    private fun stripShortWeekday(s: String): String? {
        val comma = s.indexOf(',')
        if (comma != IMF_WEEKDAY_LENGTH) {
            return null
        }
        val weekday = s.substring(0, IMF_WEEKDAY_LENGTH).lowercase(Locale.US)
        if (weekday !in shortWeekdays) {
            return null
        }
        var idx = comma + 1
        if (idx < s.length && s[idx] == ' ') {
            idx++
        }
        return s.substring(idx)
    }

    private fun normalizeZone(s: String): String =
        when {
            s.endsWith(" UTC", ignoreCase = true) -> s.substring(0, s.length - ZONE_UTC_LEN) + " GMT"
            s.endsWith(" +00:00") -> s.substring(0, s.length - ZONE_NUMERIC_COLON_LEN) + " GMT"
            else -> s
        }
}
