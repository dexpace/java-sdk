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
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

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

    @Test
    fun `closeQuietly rethrows VirtualMachineError while swallowing IOException and AssertionError`() {
        var closed = 0
        val countAndThrow = { error: Throwable ->
            AutoCloseable {
                closed += 1
                throw error
            }
        }
        closeQuietly(countAndThrow(IOException("io")))
        closeQuietly(countAndThrow(AssertionError("assert")))
        assertEquals(2, closed)

        val oom = OutOfMemoryError("close-oom")
        val thrownOom = assertFailsWith<OutOfMemoryError> { closeQuietly(countAndThrow(oom)) }
        assertSame(oom, thrownOom)

        val soe = StackOverflowError("close-soe")
        val thrownSoe = assertFailsWith<StackOverflowError> { closeQuietly(countAndThrow(soe)) }
        assertSame(soe, thrownSoe)
        assertEquals(4, closed)
    }

    @Test
    fun `closeSuppressing returns primary for null or clean close`() {
        val primary = IOException("primary")
        assertSame(primary, closeSuppressing(null, primary))
        var closed = 0
        assertSame(primary, closeSuppressing(AutoCloseable { closed += 1 }, primary))
        assertEquals(1, closed)
        assertEquals(0, primary.suppressed.size)
    }

    @Test
    fun `closeSuppressing attaches non-VM close failure as suppressed and ignores self`() {
        val primary = IOException("primary")
        val closeErr = IOException("close")
        val returned = closeSuppressing(AutoCloseable { throw closeErr }, primary)
        assertSame(primary, returned)
        assertEquals(1, returned.suppressed.size)
        assertSame(closeErr, returned.suppressed[0])

        val selfPrimary = IOException("same")
        val selfReturned = closeSuppressing(AutoCloseable { throw selfPrimary }, selfPrimary)
        assertSame(selfPrimary, selfReturned)
        assertEquals(0, selfReturned.suppressed.size)
    }

    @Test
    fun `closeSuppressing promotes VirtualMachineError from close over non-VM primary`() {
        val primary = IOException("primary")
        val vmErr = StackOverflowError("close-vm")
        val returned = closeSuppressing(AutoCloseable { throw vmErr }, primary)
        assertSame(vmErr, returned)
        assertTrue(returned.suppressed.any { it === primary })
    }

    @Test
    fun `closeSuppressing preserves VirtualMachineError primary without mutating it`() {
        val primaryVm = StackOverflowError("primary-vm")
        val closeIo = IOException("close-io")
        val returned1 = closeSuppressing(AutoCloseable { throw closeIo }, primaryVm)
        assertSame(primaryVm, returned1)
        assertEquals(0, returned1.suppressed.size)

        val closeVm = OutOfMemoryError("close-oom")
        val returned2 = closeSuppressing(AutoCloseable { throw closeVm }, primaryVm)
        assertSame(primaryVm, returned2)
        assertEquals(0, returned2.suppressed.size)
    }
}
