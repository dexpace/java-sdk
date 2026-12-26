/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

class TimeoutsTest {
    @Test
    fun `a native timeout is never zero and never shorter than the duration`() {
        val cases =
            listOf(
                Duration.ZERO to 1L,
                Duration.ofMillis(-5) to 1L,
                Duration.ofNanos(1) to 1L,
                Duration.ofMillis(1) to 1L,
                Duration.ofMillis(1).plusNanos(1) to 2L,
                Duration.ofSeconds(3) to 3_000L,
                Duration.ofMillis(Long.MAX_VALUE) to Long.MAX_VALUE,
                Duration.ofSeconds(Long.MAX_VALUE) to Long.MAX_VALUE,
            )
        for ((duration, millis) in cases) {
            assertEquals(millis, ceilMillisAtLeastOne(duration), "$duration")
        }
    }
}
