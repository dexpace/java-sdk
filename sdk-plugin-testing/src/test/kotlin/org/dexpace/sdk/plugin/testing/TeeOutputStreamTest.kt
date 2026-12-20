/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.junit.jupiter.api.Assumptions.assumeTrue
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
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@Timeout(30)
class TeeOutputStreamTest {
    @Test
    fun `a queued write returns while the original stream blocks, and drain waits for every byte and line`() {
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
        val tee = TeeOutputStream(downstream, { lines.add(it) }, queuesWrite = { true })
        try {
            tee.write("first\n".toByteArray(StandardCharsets.UTF_8))
            assertTrue(entered.await(5, TimeUnit.SECONDS), "the capture's thread must reach the original stream")
            assertEquals(listOf("first"), lines, "a chunk's lines are recorded before it is copied")

            val writer = thread { tee.write("second\r\npartial".toByteArray(StandardCharsets.UTF_8)) }
            writer.join(TimeUnit.SECONDS.toMillis(5))
            assertFalse(writer.isAlive, "a write must not wait on the original stream")

            val drainer = thread { tee.drain() }
            drainer.join(DRAIN_WAIT_MILLIS)
            assertTrue(drainer.isAlive, "drain must wait while the original stream still blocks")

            release.countDown()
            drainer.join(TimeUnit.SECONDS.toMillis(5))
            assertFalse(drainer.isAlive, "drain must return once the original stream takes the bytes")
            assertEquals(listOf("first", "second", "partial"), lines)
            assertEquals("first\nsecond\r\npartial", String(copied.toByteArray(), StandardCharsets.UTF_8))
        } finally {
            release.countDown()
            tee.stop()
        }
    }

    @Test
    fun `a failing original stream loses no later queued line and drain still returns`() {
        val downstream =
            object : OutputStream() {
                override fun write(b: Int): Unit = error("runner stream failed")

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Unit = error("runner stream failed")

                override fun flush(): Unit = error("runner stream failed")
            }
        val lines = CopyOnWriteArrayList<String>()
        val tee =
            TeeOutputStream(downstream, { lines.add(it) }, TimeUnit.SECONDS.toMillis(5), queuesWrite = { true })
        try {
            tee.write("a\n".toByteArray(StandardCharsets.UTF_8))
            tee.write("b\n".toByteArray(StandardCharsets.UTF_8))
            tee.drain()
            assertEquals(listOf("a", "b"), lines)
        } finally {
            tee.stop()
        }
    }

    @Test
    fun `a drain the original stream never lets through fails rather than returning`() {
        val release = CountDownLatch(1)
        val downstream =
            object : OutputStream() {
                override fun write(b: Int) {
                    release.await()
                }
            }
        val tee = TeeOutputStream(downstream, {}, DRAIN_WAIT_MILLIS, queuesWrite = { true })
        try {
            tee.write('x'.code)
            assertFailsWith<IllegalStateException> { tee.drain() }
        } finally {
            release.countDown()
            tee.stop()
        }
    }

    @Test
    fun `single-byte and offset queued writes reach the original stream and the recorded lines`() {
        val copied = ByteArrayOutputStream()
        val lines = CopyOnWriteArrayList<String>()
        val tee = TeeOutputStream(copied, { lines.add(it) }, queuesWrite = { true })
        try {
            tee.write('a'.code)
            tee.write('\n'.code)
            tee.write("--bc\n--".toByteArray(StandardCharsets.UTF_8), 2, 3)
            tee.drain()
            assertEquals(listOf("a", "bc"), lines)
            assertEquals("a\nbc\n", String(copied.toByteArray(), StandardCharsets.UTF_8))
        } finally {
            tee.stop()
        }
    }

    @Test
    fun `a platform thread copies in place, so its bytes are there when the write returns`() {
        // The default for a platform thread: its output reaches the runner's stream before the
        // print returns, so the runner reports it with the test that printed it.
        val copied = ByteArrayOutputStream()
        val lines = CopyOnWriteArrayList<String>()
        val tee = TeeOutputStream(copied, { lines.add(it) })
        try {
            tee.write("a\nb".toByteArray(StandardCharsets.UTF_8))
            assertEquals("a\nb", String(copied.toByteArray(), StandardCharsets.UTF_8))
            tee.drain()
            assertEquals(listOf("a", "b"), lines)
            assertEquals("a\nb", String(copied.toByteArray(), StandardCharsets.UTF_8), "copied once")
        } finally {
            tee.stop()
        }
    }

    @Test
    fun `lines are recorded in the order written, whichever thread copies them`() {
        // A line a platform thread prints in place must not land inside a trace a virtual thread
        // queued before it, where it would end the trace and drop its later frames.
        val writer = Thread.currentThread()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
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
                    if (Thread.currentThread() !== writer) {
                        entered.countDown()
                        release.await()
                    }
                }
            }
        val lines = CopyOnWriteArrayList<String>()
        var queued = true
        val tee = TeeOutputStream(downstream, { lines.add(it) }, queuesWrite = { queued })
        try {
            tee.write("header\n".toByteArray(StandardCharsets.UTF_8))
            assertTrue(entered.await(5, TimeUnit.SECONDS), "the capture's thread must reach the original stream")
            tee.write("frameA\n".toByteArray(StandardCharsets.UTF_8))
            queued = false
            tee.write("xyz\n".toByteArray(StandardCharsets.UTF_8))
            queued = true
            tee.write("frameB\n".toByteArray(StandardCharsets.UTF_8))
            release.countDown()
            tee.drain()
            assertEquals(listOf("header", "frameA", "xyz", "frameB"), lines)
        } finally {
            release.countDown()
            tee.stop()
        }
    }

    @Test
    fun `a virtual thread's write is queued, so it returns while the original stream blocks`() {
        val executor = BuiltInRoutes.newVirtualThreadExecutorOrNull()
        assumeTrue(executor != null, "Virtual threads require JDK 21+")
        val release = CountDownLatch(1)
        val downstream =
            object : OutputStream() {
                override fun write(b: Int) {
                    release.await()
                }
            }
        val tee = TeeOutputStream(downstream, {})
        try {
            val written = requireNotNull(executor).submit { tee.write('x'.code) }
            written.get(5, TimeUnit.SECONDS)
        } finally {
            release.countDown()
            executor?.shutdownNow()
            tee.stop()
        }
    }

    private companion object {
        const val DRAIN_WAIT_MILLIS: Long = 300
    }
}
