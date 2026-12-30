/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared `text/event-stream` [ResponseBody] test doubles used across async SSE adapter suites.
 */
public object SseTestBodies {
    private val EVENT_STREAM: MediaType = MediaType.of("text", "event-stream")

    /**
     * Returns an SSE [ResponseBody] streaming UTF-8 [text] that captures the first reader thread's
     * name in [readThread].
     */
    @JvmStatic
    public fun threadRecording(
        text: String,
        readThread: AtomicReference<String?>,
    ): ResponseBody {
        val delegate = Io.provider.source(text.toByteArray(Charsets.UTF_8))
        val recordingSource =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    readThread.compareAndSet(null, Thread.currentThread().name)
                    return delegate.read(sink, byteCount)
                }

                override fun close() {
                    delegate.close()
                }
            }
        return sseBody(Io.provider.bufferedSource(recordingSource))
    }

    /**
     * Returns a [BufferedSource] yielding each entry in [chunks] one read at a time, incrementing
     * [reads] per chunk read and [sourceCloses] on [Source.close].
     */
    @JvmStatic
    public fun countingChunkSource(
        chunks: List<String>,
        reads: AtomicInteger,
        sourceCloses: AtomicInteger = AtomicInteger(0),
    ): BufferedSource {
        val index = AtomicInteger(0)
        val raw =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    val i = index.getAndIncrement()
                    if (i >= chunks.size) {
                        return -1L
                    }
                    reads.incrementAndGet()
                    val bytes = chunks[i].toByteArray(Charsets.UTF_8)
                    sink.write(bytes, 0, bytes.size)
                    return bytes.size.toLong()
                }

                override fun close() {
                    sourceCloses.incrementAndGet()
                }
            }
        return Io.provider.bufferedSource(raw)
    }

    /**
     * Returns an SSE [ResponseBody] backed by [countingChunkSource], incrementing [reads] on each
     * chunk read and [closes] on [ResponseBody.close].
     */
    @JvmStatic
    public fun countingChunks(
        chunks: List<String>,
        reads: AtomicInteger,
        closes: AtomicInteger,
    ): ResponseBody = sseBody(countingChunkSource(chunks, reads), closes)

    /**
     * Returns an SSE [ResponseBody] that delivers [firstChunk] on the first read and throws an
     * [IOException] on the second, incrementing [closes] on [ResponseBody.close].
     */
    @JvmStatic
    public fun failingAfterFirstEvent(
        firstChunk: String,
        closes: AtomicInteger,
    ): ResponseBody {
        val step = AtomicInteger(0)
        val raw =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (step.getAndIncrement() == 0) {
                        val bytes = firstChunk.toByteArray(Charsets.UTF_8)
                        sink.write(bytes, 0, bytes.size)
                        return bytes.size.toLong()
                    }
                    throw IOException("stream broken")
                }

                override fun close() = Unit
            }
        return sseBody(Io.provider.bufferedSource(raw), closes)
    }

    /**
     * Returns an SSE [ResponseBody] whose [ResponseBody.source] throws [openError] and whose
     * [ResponseBody.close] throws [closeError] when non-null.
     */
    @JvmStatic
    @JvmOverloads
    public fun failingOnOpen(
        openError: Throwable,
        closeError: Throwable? = null,
    ): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType = EVENT_STREAM

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = throw openError

            override fun close() {
                if (closeError != null) {
                    throw closeError
                }
            }
        }

    private fun sseBody(
        buffered: BufferedSource,
        closes: AtomicInteger? = null,
    ): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType = EVENT_STREAM

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = buffered

            override fun close() {
                closes?.incrementAndGet()
                buffered.close()
            }
        }
}
