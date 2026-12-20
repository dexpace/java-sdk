/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.junit.jupiter.api.Timeout
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Timeout(30)
class TeeOutputStreamTest {
    @Test
    fun `a write returns while the original stream blocks, and drain waits for every byte and line`() {
        // A pinned virtual thread printing its trace must not wait on the test runner's stream,
        // which takes locks of its own; the capture's thread does that waiting instead.
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val copied = ByteArrayOutputStream()
        val downstream =
            object : OutputStream() {
                override fun write(b: Int) {
                    write(byteArrayOf(b.toByte()), 0, 1)
                }

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    entered.countDown()
                    release.await()
                    copied.write(b, off, len)
                }
            }
        val lines = CopyOnWriteArrayList<String>()
        val tee = TeeOutputStream(downstream) { lines.add(it) }
        try {
            tee.write("first\n".toByteArray(StandardCharsets.UTF_8))
            assertTrue(entered.await(5, TimeUnit.SECONDS), "the capture's thread must reach the original stream")
            assertEquals(listOf("first"), lines, "a chunk's lines are recorded before it is copied")

            val writer = thread { tee.write("second\r\npartial".toByteArray(StandardCharsets.UTF_8)) }
            writer.join(TimeUnit.SECONDS.toMillis(5))
            assertFalse(writer.isAlive, "a write must not wait on the original stream")

            release.countDown()
            tee.drain()
            assertEquals(listOf("first", "second", "partial"), lines)
            assertEquals("first\nsecond\r\npartial", String(copied.toByteArray(), StandardCharsets.UTF_8))
        } finally {
            release.countDown()
            tee.stop()
        }
    }
}
