/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.instrumentation.LeakTesting
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unit and concurrency tests for [ObservedResponseBody] (SD-63, SD-107, BODY-26, BODY-27,
 * BODY-29, BODY-38, OBS-36, OBS-42, #257, #448, #476).
 *
 * Covers preview cap boundaries, close-once idempotency, zero-read fail-fast, lock discipline on
 * source open failure, concurrent read/close races, and leak-detector deregistration.
 */
class ObservedResponseBodyTest {
    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `reports original mediaType and contentLength regardless of preview cap`() {
        val mediaType = MediaType.parse("application/json; charset=utf-8")
        val raw = ResponseBody.create(OkioIoProvider.source("0123456789".toByteArray()), mediaType, 10L)
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 4) {}

        assertEquals(mediaType, observed.mediaType())
        assertEquals(10L, observed.contentLength())
        assertEquals("0123456789", observed.string())

        val unknownLengthRaw = ResponseBody.create(OkioIoProvider.source("abc".toByteArray()), mediaType, -1L)
        val observedUnknown = ObservedResponseBody(unknownLengthRaw, maxPreviewBytes = 64) {}
        assertEquals(-1L, observedUnknown.contentLength())
        observedUnknown.close()
    }

    @Test
    fun `preview cap boundaries minus-1 exact plus-1 and zero deliver all bytes and set truncated accurately`() {
        val cap = 8
        for (len in listOf(0, cap - 1, cap, cap + 1)) {
            val payload = "a".repeat(len).toByteArray()
            val observations = CopyOnWriteArrayList<BodyObservation>()
            val raw = ResponseBody.create(OkioIoProvider.source(payload), MediaType.parse("text/plain"), len.toLong())
            val observed = ObservedResponseBody(raw, maxPreviewBytes = cap) { observations.add(it) }

            val readBack = observed.bytes()
            assertContentEquals(payload, readBack, "caller must receive every byte for len=$len")

            val obs = observations.single()
            assertEquals(len.toLong(), obs.totalBytes, "totalBytes for len=$len")
            assertEquals(minOf(len, cap), obs.preview.size, "preview size for len=$len")
            assertEquals(len > cap, obs.truncated, "truncated flag for len=$len")
            assertNull(obs.error)
        }

        // Zero preview cap still counts totalBytes and delivers full body.
        val observations = CopyOnWriteArrayList<BodyObservation>()
        val raw = ResponseBody.create(OkioIoProvider.source("hello".toByteArray()))
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 0) { observations.add(it) }
        assertEquals("hello", observed.string())
        val obs = observations.single()
        assertEquals(5L, obs.totalBytes)
        assertEquals(0, obs.preview.size)
        assertTrue(obs.truncated)
    }

    @Test
    fun `closes original at most once across all close paths including throwing close`() {
        // 1. Explicit double close where original.close() throws on first close.
        val closeCalls = AtomicInteger(0)
        val observations = CopyOnWriteArrayList<BodyObservation>()
        val throwingOriginal =
            object : ResponseBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = 3L

                override fun source(): BufferedSource = OkioIoProvider.source("abc".toByteArray())

                override fun close() {
                    closeCalls.incrementAndGet()
                    throw IOException("close exploded")
                }
            }
        val observed = ObservedResponseBody(throwingOriginal, maxPreviewBytes = 16) { observations.add(it) }
        assertFailsWith<IOException> { observed.close() }
        // Second close must not invoke original.close() again and must not throw.
        observed.close()
        assertEquals(1, closeCalls.get(), "original.close() must run at most once")
        assertEquals(1, observations.size, "body event must be logged once")

        // 2. Read to EOF followed by source().close() and body.close().
        val eofCloseCalls = AtomicInteger(0)
        val eofObservations = CopyOnWriteArrayList<BodyObservation>()
        val eofOriginal =
            object : ResponseBody() {
                private val src = OkioIoProvider.source("hello".toByteArray())

                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = 5L

                override fun source(): BufferedSource = src

                override fun close() {
                    eofCloseCalls.incrementAndGet()
                    src.close()
                }
            }
        val eofObserved = ObservedResponseBody(eofOriginal, maxPreviewBytes = 16) { eofObservations.add(it) }
        val src = eofObserved.source()
        assertEquals("hello", src.readUtf8())
        src.close()
        eofObserved.close()
        assertEquals(1, eofCloseCalls.get(), "original must close once across EOF + source.close + body.close")
        assertEquals(1, eofObservations.size, "body event must emit once")
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    fun `zero read from delegate source fails fast with IOException and does not spin`() {
        val closeCalls = AtomicInteger(0)
        val observations = CopyOnWriteArrayList<BodyObservation>()
        val zeroSource = ZeroReturningBufferedSource()
        val raw =
            object : ResponseBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource = zeroSource

                override fun close() {
                    closeCalls.incrementAndGet()
                    zeroSource.close()
                }
            }
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 64) { observations.add(it) }

        val ex = assertFailsWith<IOException> { observed.bytes() }
        assertTrue(
            ex.message?.contains("Source.read contract") == true,
            "expected contract-violation message, got: ${ex.message}",
        )
        assertEquals(1, closeCalls.get(), "original must be closed once after zero-read failure")
        val obs = observations.single()
        assertSame(ex, obs.error)
    }

    @Test
    fun `mid-read failure propagates original exception and reports partial preview and error`() {
        val boom = IOException("stream broke mid-body")
        val closeCalls = AtomicInteger(0)
        val observations = CopyOnWriteArrayList<BodyObservation>()
        val failingSource =
            object : Source {
                private var delivered = false

                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (!delivered) {
                        delivered = true
                        val data = "part-1".toByteArray()
                        sink.write(data)
                        return data.size.toLong()
                    }
                    throw boom
                }

                override fun close() {}
            }
        val raw =
            object : ResponseBody() {
                private val buffered = OkioIoProvider.bufferedSource(failingSource)

                override fun mediaType(): MediaType? = MediaType.parse("text/plain")

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource = buffered

                override fun close() {
                    closeCalls.incrementAndGet()
                    buffered.close()
                }
            }
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 64) { observations.add(it) }

        val thrown = assertFailsWith<IOException> { observed.string() }
        assertSame(boom, thrown)
        assertEquals(1, closeCalls.get())
        val obs = observations.single()
        assertContentEquals("part-1".toByteArray(), obs.preview)
        assertEquals(6L, obs.totalBytes)
        assertFalse(obs.truncated)
        assertSame(boom, obs.error)
    }

    @Test
    fun `read and source-open errors route close through closeSuppressing and promote VirtualMachineError`() {
        val readBoom = IOException("read failed")
        val closeBoom = IOException("close failed")
        val oom = OutOfMemoryError("close OOM")

        val readThrown =
            assertFailsWith<IOException> {
                ObservedResponseBody(failingReadBody(readBoom, closeBoom), 16) {}.bytes()
            }
        assertSame(readBoom, readThrown)
        assertTrue(readThrown.suppressed.any { it === closeBoom }, "close IOException must be attached as suppressed")

        val readVme =
            assertFailsWith<OutOfMemoryError> {
                ObservedResponseBody(failingReadBody(readBoom, oom), 16) {}.bytes()
            }
        assertSame(oom, readVme)
        assertTrue(readVme.suppressed.any { it === readBoom }, "primary read error must be suppressed on promoted VME")

        val openThrown =
            assertFailsWith<IOException> {
                ObservedResponseBody(failingOpenBody(readBoom, closeBoom), 16) {}.source()
            }
        assertSame(readBoom, openThrown)
        assertTrue(openThrown.suppressed.any { it === closeBoom }, "close IOException must be suppressed on open error")

        val openOom = OutOfMemoryError("open close OOM")
        val openVme =
            assertFailsWith<OutOfMemoryError> {
                ObservedResponseBody(failingOpenBody(readBoom, openOom), 16) {}.source()
            }
        assertSame(openOom, openVme)
        assertTrue(openVme.suppressed.any { it === readBoom }, "primary open error must be suppressed on promoted VME")
    }

    private fun failingReadBody(
        readErr: Throwable,
        closeErr: Throwable,
    ): ResponseBody =
        object : ResponseBody() {
            private val src =
                OkioIoProvider.bufferedSource(
                    object : Source {
                        override fun read(
                            sink: Buffer,
                            byteCount: Long,
                        ): Long = throw readErr

                        override fun close() {}
                    },
                )

            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = src

            override fun close() = throw closeErr
        }

    private fun failingOpenBody(
        openErr: Throwable,
        closeErr: Throwable,
    ): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = throw openErr

            override fun close() = throw closeErr
        }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    fun `close returns promptly while reader is blocked in delegate read with no lock held across read`() {
        val readEntered = CountDownLatch(1)
        val allowReadToExit = CountDownLatch(1)
        val closeCalled = CountDownLatch(1)
        val observations = CopyOnWriteArrayList<BodyObservation>()
        val raw = blockingChunkedBody(readEntered, allowReadToExit, closeCalled)
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 64) { observations.add(it) }
        val src = observed.source()
        assertEquals("chunk-1", src.readUtf8(7L))

        val readerExec = Executors.newSingleThreadExecutor()
        try {
            val readerFuture =
                readerExec.submit {
                    try {
                        src.readByte()
                    } catch (_: IOException) {
                        // Expected once close unblocks the blocked read.
                    }
                }
            assertTrue(readEntered.await(5, TimeUnit.SECONDS), "reader must enter blocking delegate read")

            // Closing from another thread must complete immediately without blocking on the reader (#257).
            observed.close()
            assertTrue(closeCalled.await(10, TimeUnit.SECONDS), "original.close() must run promptly")
            assertEquals(1, observations.size, "body event must have been logged on close")
            assertContentEquals("chunk-1".toByteArray(), observations.single().preview)

            allowReadToExit.countDown()
            readerFuture.get(5, TimeUnit.SECONDS)
            // After reader finishes, still exactly one observation!
            assertEquals(1, observations.size, "once-guard must prevent second emission after reader exits")
        } finally {
            allowReadToExit.countDown()
            readerExec.shutdownNow()
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    fun `source open failure releases sourceLock before invoking onComplete and original close`() {
        val probePool = Executors.newSingleThreadExecutor()
        try {
            for (probeInClose in listOf(false, true)) {
                val openError = IOException("open failed")
                val observations = CopyOnWriteArrayList<BodyObservation>()
                val closeCalls = AtomicInteger(0)
                val openCalls = AtomicInteger(0)
                lateinit var observed: ObservedResponseBody

                fun probeSourceLockFree(stage: String) {
                    val secondOpen =
                        probePool.submit<Throwable?> {
                            runCatching { observed.source() }.exceptionOrNull()
                        }
                    assertTrue(
                        secondOpen.get(5, TimeUnit.SECONDS) is IOException,
                        "another thread calling source() during $stage must not deadlock on sourceLock",
                    )
                }
                val raw =
                    object : ResponseBody() {
                        override fun mediaType(): MediaType? = null

                        override fun contentLength(): Long = -1L

                        override fun source(): BufferedSource {
                            if (openCalls.incrementAndGet() == 1) {
                                throw openError
                            }
                            throw IOException("already closed")
                        }

                        override fun close() {
                            closeCalls.incrementAndGet()
                            if (probeInClose) {
                                probeSourceLockFree("original.close()")
                            }
                        }
                    }
                observed =
                    ObservedResponseBody(raw, maxPreviewBytes = 16) { obs ->
                        observations.add(obs)
                        if (!probeInClose) {
                            probeSourceLockFree("onComplete")
                        }
                    }

                val thrown = assertFailsWith<IOException> { observed.source() }
                assertSame(openError, thrown)
                assertEquals(1, closeCalls.get(), "original.close() must run exactly once")
                val obs = observations.single()
                assertSame(openError, obs.error)
                assertEquals(0L, obs.totalBytes)
            }
        } finally {
            probePool.shutdownNow()
        }
    }

    @Test
    fun `multi-chunk reads past preview cap report exact totalBytes and capped preview`() {
        val chunkCount = 200
        val chunkBytes = "0123456789abcdef".toByteArray()
        val observations = CopyOnWriteArrayList<BodyObservation>()
        val chunkedSource =
            object : Source {
                private var remaining = chunkCount

                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (remaining == 0) {
                        return -1L
                    }
                    remaining -= 1
                    sink.write(chunkBytes)
                    return chunkBytes.size.toLong()
                }

                override fun close() {}
            }
        val raw = ResponseBody.create(OkioIoProvider.bufferedSource(chunkedSource))
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 24) { observations.add(it) }

        val full = observed.bytes()
        assertEquals(chunkCount * chunkBytes.size, full.size)
        val obs = observations.single()
        assertEquals(full.size.toLong(), obs.totalBytes)
        assertContentEquals(full.copyOf(24), obs.preview)
        assertTrue(obs.truncated)
        assertNull(obs.error)
    }

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `EOF raced against close emits body event exactly once across 1000 races`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            val payload = "race-payload".toByteArray()
            repeat(1_000) { iteration ->
                runEofVsCloseRace(pool, payload, iteration)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun blockingChunkedBody(
        readEntered: CountDownLatch,
        allowReadToExit: CountDownLatch,
        closeCalled: CountDownLatch,
    ): ResponseBody {
        val blockingSource =
            object : Source {
                private var chunks = 0

                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (chunks == 0) {
                        chunks += 1
                        val first = "chunk-1".toByteArray()
                        sink.write(first)
                        return first.size.toLong()
                    }
                    readEntered.countDown()
                    allowReadToExit.await(5, TimeUnit.SECONDS)
                    throw IOException("closed while blocked")
                }

                override fun close() {}
            }
        return object : ResponseBody() {
            private val buffered = OkioIoProvider.bufferedSource(blockingSource)

            override fun mediaType(): MediaType? = MediaType.parse("text/plain")

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                closeCalled.countDown()
            }
        }
    }

    private fun runEofVsCloseRace(
        pool: java.util.concurrent.ExecutorService,
        payload: ByteArray,
        iteration: Int,
    ) {
        val emitCount = AtomicInteger(0)
        val closeCount = AtomicInteger(0)
        val barrier = CyclicBarrier(2)
        val raw = eofBarrierBody(payload, barrier, closeCount)
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 64) { emitCount.incrementAndGet() }
        val src = observed.source()
        // Read first chunk so next read enters the EOF barrier.
        assertContentEquals(payload, src.readByteArray(payload.size.toLong()))

        val readerTask =
            pool.submit {
                try {
                    src.exhausted()
                } catch (_: IOException) {
                    // Allowed if close won first.
                }
            }
        val closerTask =
            pool.submit {
                barrier.await(5, TimeUnit.SECONDS)
                observed.close()
            }
        readerTask.get(5, TimeUnit.SECONDS)
        closerTask.get(5, TimeUnit.SECONDS)

        assertEquals(1, emitCount.get(), "iteration $iteration must emit http.response.body exactly once")
        assertEquals(1, closeCount.get(), "iteration $iteration must close original exactly once")
    }

    private fun eofBarrierBody(
        payload: ByteArray,
        barrier: CyclicBarrier,
        closeCount: AtomicInteger,
    ): ResponseBody {
        val gateSource =
            object : Source {
                private var sent = false

                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (!sent) {
                        sent = true
                        sink.write(payload)
                        return payload.size.toLong()
                    }
                    barrier.await(5, TimeUnit.SECONDS)
                    return -1L
                }

                override fun close() {}
            }
        return object : ResponseBody() {
            private val buffered = OkioIoProvider.bufferedSource(gateSource)

            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = payload.size.toLong()

            override fun source(): BufferedSource = buffered

            override fun close() {
                closeCount.incrementAndGet()
            }
        }
    }

    @Test
    fun `leak detector deregisters observed body on EOF, failed read, and close mid-read`() {
        val (fake, settings) = LeakTesting.recordingSettings()
        LeakTesting.withLeakDetection(settings) {
            val sentinels =
                listOf(
                    dropObservedReleasedByEof(),
                    dropObservedReleasedByFailedRead(),
                    dropObservedReleasedByCloseMidRead(),
                )
            LeakTesting.assertOnlyControlReported(
                fake = fake,
                settings = settings,
                sentinels = sentinels,
                dropUnclosedControl = {
                    WeakReference(ResponseBody.create(OkioIoProvider.source("control".toByteArray())))
                },
            )
        }
    }

    private fun dropObservedReleasedByEof(): WeakReference<ResponseBody> {
        val raw = ResponseBody.create(OkioIoProvider.source("eof-body".toByteArray()))
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 64) {}
        assertEquals("eof-body", observed.source().readUtf8())
        return WeakReference(raw)
    }

    private fun dropObservedReleasedByFailedRead(): WeakReference<ResponseBody> {
        val failing =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long = throw IOException("read boom")

                override fun close() {}
            }
        val raw = ResponseBody.create(OkioIoProvider.bufferedSource(failing))
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 64) {}
        assertFailsWith<IOException> { observed.source().readUtf8() }
        return WeakReference(raw)
    }

    private fun dropObservedReleasedByCloseMidRead(): WeakReference<ResponseBody> {
        val raw = ResponseBody.create(OkioIoProvider.source("mid-read-body".toByteArray()))
        val observed = ObservedResponseBody(raw, maxPreviewBytes = 64) {}
        assertEquals("mid", observed.source().readUtf8(3L))
        observed.close()
        return WeakReference(raw)
    }

    private class ZeroReturningBufferedSource : BufferedSource {
        override val buffer: Buffer = Io.provider.buffer()

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            if (Thread.interrupted()) {
                throw AssertionError("Read loop spun on 0-byte reads until interrupted by timeout")
            }
            return 0L
        }

        override fun exhausted(): Boolean = false

        override fun readByte(): Byte = throw IOException("zero read")

        override fun readByteArray(): ByteArray = throw IOException("zero read")

        override fun readByteArray(byteCount: Long): ByteArray = throw IOException("zero read")

        override fun readUtf8(): String = throw IOException("zero read")

        override fun readUtf8(byteCount: Long): String = throw IOException("zero read")

        override fun readString(charset: java.nio.charset.Charset): String = throw IOException("zero read")

        override fun readUtf8Line(): String? = throw IOException("zero read")

        override fun skip(byteCount: Long) {
            throw IOException("zero read")
        }

        override fun peek(): BufferedSource = this

        override fun slice(
            offset: Long,
            byteCount: Long,
        ): BufferedSource = this

        override fun inputStream(): java.io.InputStream = throw IOException("zero read")

        override fun close() {}
    }
}
