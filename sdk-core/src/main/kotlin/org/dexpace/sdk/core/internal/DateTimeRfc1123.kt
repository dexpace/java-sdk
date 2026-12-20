/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * RFC 1123 HTTP date-time formatter for the `Date`, `If-Modified-Since` and `If-Unmodified-Since`
 * headers the SDK writes, in the canonical form `Sun, 06 Nov 1994 08:49:37 GMT`. The SDK reads an
 * HTTP date only in a `Retry-After`, whose parser (`RetryAfter.parseHttpDateInstant`) accepts the
 * three forms RFC 9110 section 5.6.7 lists.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public object DateTimeRfc1123 {
    /**
     * RFC 7231 §7.1.1.1 mandates a two-digit day-of-month (`06`, not `6`), whereas the
     * JDK's [DateTimeFormatter.RFC_1123_DATE_TIME] omits the leading zero on output. This
     * pattern matches the spec exactly.
     */
    private val EMITTER: DateTimeFormatter =
        DateTimeFormatter
            .ofPattern("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US)

    /** Formats [instant] as an RFC 1123 string in UTC (`Thu, 01 Jan 2024 00:00:00 GMT`). */
    @JvmStatic
    public fun format(instant: Instant): String = EMITTER.format(instant.atOffset(ZoneOffset.UTC))
}
