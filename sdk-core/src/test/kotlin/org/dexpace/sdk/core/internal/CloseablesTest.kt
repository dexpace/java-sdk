/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals

class CloseablesTest {
    @Test
    fun `closeQuietly ignores null`() {
        closeQuietly(null)
    }

    @Test
    fun `closeQuietly invokes close on a normal AutoCloseable`() {
        var closed = 0
        closeQuietly(AutoCloseable { closed += 1 })
        assertEquals(1, closed)
    }

    @Test
    fun `closeQuietly swallows IOException`() {
        var closed = 0
        closeQuietly(
            AutoCloseable {
                closed += 1
                throw IOException("boom")
            },
        )
        assertEquals(1, closed)
    }

    @Test
    fun `closeQuietly swallows RuntimeException`() {
        var closed = 0
        closeQuietly(
            AutoCloseable {
                closed += 1
                error("boom")
            },
        )
        assertEquals(1, closed)
    }

    @Test
    fun `closeQuietly swallows Error`() {
        var closed = 0
        closeQuietly(
            AutoCloseable {
                closed += 1
                throw AssertionError("boom")
            },
        )
        assertEquals(1, closed)
    }
}
