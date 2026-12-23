/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.io.Buffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Unit tests for [BoundedPreviewBuffer]. */
class BoundedPreviewBufferTest {
    @Test
    fun `rejects negative or oversized maxBytes`() {
        assertFailsWith<IllegalArgumentException> { BoundedPreviewBuffer(-1) }
        assertFailsWith<IllegalArgumentException> { BoundedPreviewBuffer(Buffer.MAX_BYTE_ARRAY_SIZE + 1) }
    }

    @Test
    fun `zero-cap buffer starts full and ignores appends`() {
        val buf = BoundedPreviewBuffer(0)
        assertTrue(buf.isFull)
        assertEquals(0, buf.capturedSize)
        assertEquals(0, buf.remaining)
        assertFalse(buf.append('a'.code.toByte()))
        assertEquals(0, buf.append("abc".toByteArray()))
        assertContentEquals(ByteArray(0), buf.snapshotBytes())
        assertContentEquals(ByteArray(0), buf.snapshotBytes(10))
    }

    @Test
    fun `doubles capacity across initial threshold and clamps at maxBytes`() {
        val cap = 700
        val buf = BoundedPreviewBuffer(cap)
        assertFalse(buf.isFull)
        assertEquals(cap, buf.remaining)

        val chunk = ByteArray(100) { (it % 127).toByte() }
        var expected = ByteArray(0)
        repeat(7) {
            val appended = buf.append(chunk)
            assertEquals(100, appended)
            expected += chunk
        }
        assertTrue(buf.isFull)
        assertEquals(cap, buf.capturedSize)
        assertEquals(0, buf.remaining)
        assertEquals(0, buf.append(chunk))
        assertFalse(buf.append(1))
        assertContentEquals(expected, buf.snapshotBytes())
        assertContentEquals(expected.copyOf(128), buf.snapshotBytes(128))
    }

    @Test
    fun `appends slices, single bytes, and reuses storage after clear`() {
        val buf = BoundedPreviewBuffer(8)
        assertTrue(buf.append('A'.code.toByte()))
        assertEquals(3, buf.append("xxBCDyy".toByteArray(), offset = 2, byteCount = 3))
        assertEquals(4, buf.append("EFGHIJ".toByteArray()))
        assertTrue(buf.isFull)
        assertContentEquals("ABCDEFGH".toByteArray(), buf.snapshotBytes())

        val copy = buf.snapshotBytes()
        copy[0] = 'Z'.code.toByte()
        assertContentEquals("ABCDEFGH".toByteArray(), buf.snapshotBytes(), "snapshot must be defensive copy")

        buf.clear()
        assertFalse(buf.isFull)
        assertEquals(0, buf.capturedSize)
        assertEquals(8, buf.remaining)
        assertEquals(2, buf.append("ok".toByteArray()))
        assertContentEquals("ok".toByteArray(), buf.snapshotBytes())
    }
}
