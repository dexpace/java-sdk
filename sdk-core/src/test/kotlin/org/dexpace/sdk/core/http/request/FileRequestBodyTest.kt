/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.io.Io
import java.io.IOException
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FileRequestBodyTest {
    private val tempFiles = mutableListOf<Path>()

    @AfterTest
    fun cleanup() {
        // Delete in reverse order so any held mappings on Windows aren't blocking
        // earlier files. Failure to delete is non-fatal for the test outcome.
        for (path in tempFiles.reversed()) {
            try {
                Files.deleteIfExists(path)
            } catch (_: Throwable) {
                // best effort
            }
        }
        tempFiles.clear()
    }

    private fun tempFile(
        prefix: String = "frb-test",
        suffix: String = ".bin",
    ): Path {
        val p = Files.createTempFile(prefix, suffix)
        tempFiles.add(p)
        return p
    }

    // ---------------------------------------------------------------------
    // mediaType / contentLength / writeTo / isReplayable / toReplayable
    // ---------------------------------------------------------------------

    @Test
    fun `mediaType returns the value supplied to the constructor`() {
        val file = tempFile()
        Files.write(file, "x".toByteArray())
        val type = MediaType.parse("application/octet-stream")
        val body = FileRequestBody(file, type)
        assertSame(type, body.mediaType())
    }

    @Test
    fun `mediaType is null when not supplied`() {
        val file = tempFile()
        Files.write(file, "x".toByteArray())
        assertNull(FileRequestBody(file).mediaType())
    }

    @Test
    fun `contentLength equals file size for full file`() {
        val file = tempFile()
        Files.write(file, ByteArray(123) { it.toByte() })
        val body = FileRequestBody(file)
        assertEquals(123L, body.contentLength())
        assertEquals(123L, body.length)
    }

    @Test
    fun `contentLength equals explicit count when slice is specified`() {
        val file = tempFile()
        Files.write(file, ByteArray(100) { it.toByte() })
        val body = FileRequestBody(file = file, offset = 10, length = 50)
        assertEquals(50L, body.contentLength())
    }

    @Test
    fun `writeTo emits the full file contents via the buffered sink`() {
        val file = tempFile()
        val payload = ByteArray(256) { it.toByte() }
        Files.write(file, payload)

        val sink = Io.provider.buffer()
        FileRequestBody(file).writeTo(sink)

        assertContentEquals(payload, sink.snapshot())
    }

    @Test
    fun `writeTo emits only the requested slice when offset and length are set`() {
        val file = tempFile()
        val payload = ByteArray(64) { it.toByte() }
        Files.write(file, payload)

        val body = FileRequestBody(file = file, offset = 8L, length = 16L)
        val sink = Io.provider.buffer()
        body.writeTo(sink)

        val emitted = sink.snapshot()
        assertEquals(16, emitted.size)
        for (i in 0 until 16) {
            assertEquals((8 + i).toByte(), emitted[i])
        }
    }

    @Test
    fun `isReplayable returns true and supports repeated writes`() {
        val file = tempFile()
        val payload = "replayable".toByteArray()
        Files.write(file, payload)

        val body = FileRequestBody(file)
        assertTrue(body.isReplayable())

        val firstSink = Io.provider.buffer()
        body.writeTo(firstSink)
        val secondSink = Io.provider.buffer()
        body.writeTo(secondSink)

        assertContentEquals(payload, firstSink.snapshot())
        assertContentEquals(payload, secondSink.snapshot())
    }

    @Test
    fun `toReplayable returns this because the file is the source of truth`() {
        val file = tempFile()
        Files.write(file, "x".toByteArray())
        val body = FileRequestBody(file)
        assertSame(body, body.toReplayable(64L))
    }

    @Test
    fun `constructor rejects negative offset`() {
        val file = tempFile()
        Files.write(file, "x".toByteArray())
        assertFailsWith<IllegalArgumentException> {
            FileRequestBody(file = file, offset = -1L)
        }
    }

    @Test
    fun `constructor rejects negative explicit count except minus one`() {
        val file = tempFile()
        Files.write(file, "x".toByteArray())
        assertFailsWith<IllegalArgumentException> {
            FileRequestBody(file = file, length = -2L)
        }
    }

    @Test
    fun `constructor rejects offset larger than file size`() {
        val file = tempFile()
        Files.write(file, ByteArray(4) { it.toByte() })
        assertFailsWith<IllegalArgumentException> {
            FileRequestBody(file = file, offset = 99L)
        }
    }

    @Test
    fun `constructor rejects offset plus length larger than file size`() {
        val file = tempFile()
        Files.write(file, ByteArray(4) { it.toByte() })
        val ex =
            assertFailsWith<IllegalArgumentException> {
                FileRequestBody(file = file, offset = 2L, length = 10L)
            }
        assertTrue(ex.message!!.contains("offset 2"))
        assertTrue(ex.message!!.contains("length 10"))
    }

    @Test
    fun `constructor rejects offset plus Long MAX_VALUE without signed overflow`() {
        val file = tempFile()
        Files.write(file, ByteArray(10) { it.toByte() })
        val ex =
            assertFailsWith<IllegalArgumentException> {
                FileRequestBody(file = file, offset = 1L, length = Long.MAX_VALUE)
            }
        assertTrue(ex.message!!.contains("offset 1"), "expected offset in message: ${ex.message}")
        assertTrue(ex.message!!.contains("length ${Long.MAX_VALUE}"), "expected length in message: ${ex.message}")
    }

    @Test
    fun `constructor rejects missing file`() {
        val dir = Files.createTempDirectory("frb-missing")
        val missing = dir.resolve("does-not-exist.bin")
        tempFiles.add(dir)
        assertFailsWith<NoSuchFileException> {
            FileRequestBody(missing)
        }
    }

    @Test
    fun `constructor rejects directory paths`() {
        val dir = Files.createTempDirectory("frb-dir")
        tempFiles.add(dir)
        assertFailsWith<IllegalArgumentException> {
            FileRequestBody(dir)
        }
    }

    @Test
    fun `interrupting a writer leaves its sink to it`() {
        val file = tempFile()
        Files.write(file, ByteArray(1 shl 20))
        val inWrite = CountDownLatch(1)
        val release = Semaphore(0)
        val closedBy = AtomicReference<Thread?>()
        val out =
            object : OutputStream() {
                override fun write(b: Int) = Unit

                override fun write(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ) {
                    if (inWrite.count > 0) {
                        inWrite.countDown()
                        release.acquireUninterruptibly()
                    }
                }

                override fun close() {
                    closedBy.compareAndSet(null, Thread.currentThread())
                }
            }
        val writer = thread { runCatching { Io.provider.sink(out).use { FileRequestBody(file).writeTo(it) } } }
        assertTrue(inWrite.await(5, TimeUnit.SECONDS))
        try {
            writer.interrupt()
            assertNull(closedBy.get(), "the interrupting thread must not close the stream the writer is using")
        } finally {
            release.release()
            writer.join(5_000)
        }
        assertSame(writer, closedBy.get())
    }

    @Test
    fun `a file that ends early fails the write naming how much of it was sent`() {
        val file = tempFile()
        Files.write(file, ByteArray(100))
        val body = FileRequestBody(file = file, offset = 10L, length = 80L)
        Files.write(file, ByteArray(40))

        val failure = assertFailsWith<IOException> { body.writeTo(Io.provider.buffer()) }

        assertTrue("30 of 80" in failure.message.orEmpty(), "got: ${failure.message}")
    }

    @Test
    fun `contentLength is stable across later file growth`() {
        val file = tempFile()
        Files.write(file, ByteArray(100))
        val body = FileRequestBody(file)
        assertEquals(100L, body.contentLength())
        Files.write(file, ByteArray(200))
        assertEquals(100L, body.contentLength())
    }

    @Test
    fun `RequestBody create for Path returns FileRequestBody`() {
        val file = tempFile()
        Files.write(file, "factory".toByteArray())
        val body = RequestBody.create(file)
        assertTrue(body is FileRequestBody)
        val buf = Io.provider.buffer()
        body.writeTo(buf)
        assertContentEquals("factory".toByteArray(), buf.snapshot())
    }
}
