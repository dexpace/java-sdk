/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals

class CursorResultTest {
    @Test
    fun `equality and hashCode compare items and nextCursor`() {
        val a = CursorResult(listOf("one", "two"), "cur-2")
        val b = CursorResult(listOf("one", "two"), "cur-2")
        val diffItems = CursorResult(listOf("one"), "cur-2")
        val diffCursor = CursorResult(listOf("one", "two"), "cur-3")
        val nullCursor = CursorResult(listOf("one", "two"), null)

        assertEquals(a, a)
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, diffItems)
        assertNotEquals(a, diffCursor)
        assertNotEquals(a, nullCursor)
        assertFalse(a.equals("not-a-cursor-result"))
    }

    @Test
    fun `toString renders items and nextCursor`() {
        val result = CursorResult(listOf("a", "b"), "next")
        assertEquals("CursorResult(items=[a, b], nextCursor=next)", result.toString())
        assertEquals("CursorResult(items=[], nextCursor=null)", CursorResult(emptyList<String>(), null).toString())
    }
}
