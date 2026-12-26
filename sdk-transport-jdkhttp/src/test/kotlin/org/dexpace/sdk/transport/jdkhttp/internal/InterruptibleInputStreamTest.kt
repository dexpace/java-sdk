/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class InterruptibleInputStreamTest {
    @AfterTest
    fun clearInterrupt() {
        Thread.interrupted()
    }

    private fun failingWith(failure: IOException): InputStream =
        object : InputStream() {
            override fun read(): Int = throw failure

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int = throw failure
        }

    @Test
    fun `a read on an interrupted thread fails with the flag kept, though bytes are buffered`() {
        val stream = InterruptibleInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)))
        Thread.currentThread().interrupt()

        assertFailsWith<InterruptedIOException> { stream.read() }
        assertFailsWith<InterruptedIOException> { stream.read(ByteArray(3), 0, 3) }
        assertTrue(Thread.currentThread().isInterrupted)
    }

    @Test
    fun `an IOException caused by an interrupt becomes an InterruptedIOException, flag restored`() {
        // JDK 16+ ofInputStream: IOException(InterruptedException) after the flag was cleared.
        val jdkFailure = IOException(InterruptedException("sleep interrupted"))
        val stream = InterruptibleInputStream(failingWith(jdkFailure))

        val failure = assertFailsWith<InterruptedIOException> { stream.read(ByteArray(8), 0, 8) }

        assertSame(jdkFailure, failure.cause)
        assertTrue(Thread.currentThread().isInterrupted)
    }

    @Test
    fun `other read failures pass through unchanged and leave the flag clear`() {
        val plain = IOException("connection reset")
        val failure = assertFailsWith<IOException> { InterruptibleInputStream(failingWith(plain)).read() }
        assertSame(plain, failure)

        val timeout = InterruptedIOException("timeout")
        assertSame(timeout, assertFailsWith<IOException> { InterruptibleInputStream(failingWith(timeout)).read() })
        assertFalse(Thread.currentThread().isInterrupted)
    }

    @Test
    fun `reads on a thread that is not interrupted pass through`() {
        val stream = InterruptibleInputStream(ByteArrayInputStream(byteArrayOf(7, 8)))
        assertEquals(7, stream.read())
        val buffer = ByteArray(4)
        assertEquals(1, stream.read(buffer, 0, 4))
        assertEquals(8.toByte(), buffer[0])
        assertEquals(-1, stream.read())
    }
}
