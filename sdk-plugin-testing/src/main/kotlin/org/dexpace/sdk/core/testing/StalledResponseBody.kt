/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The body of a 404 whose server sent the headers and then stalled: a read of it blocks, through
 * interrupts as a socket read does, until the exchange is aborted.
 */
public class StalledResponseBody : ResponseBody() {
    private val reading = CountDownLatch(1)
    private val aborted = CountDownLatch(1)
    private val closes = AtomicInteger()
    private val source: BufferedSource = Io.provider.bufferedSource(StalledSource())

    /** The name of the thread that read the body last, or `null` before any did. */
    @Volatile
    public var readerThread: String? = null
        private set

    /** Whether the exchange was aborted. */
    public val isAborted: Boolean
        get() = aborted.count == 0L

    /** Number of times [close] has been invoked on this body. */
    public val closeCount: Int
        get() = closes.get()

    /** Waits for a read to begin, returning `false` when none does in time. */
    public fun awaitRead(): Boolean = reading.await(FAILSAFE_SECONDS, TimeUnit.SECONDS)

    /** Answers [request] with a 404 carrying this body, whose abort [call] reaches. */
    public fun toNotFoundResponse(
        request: Request,
        call: Call,
    ): Response {
        call.onAbort { aborted.countDown() }
        return Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.NOT_FOUND)
            .body(this)
            .build()
    }

    override fun mediaType(): MediaType = MediaType.of("application", "json")

    override fun contentLength(): Long = -1L

    override fun source(): BufferedSource = source

    override fun close() {
        closes.incrementAndGet()
    }

    private inner class StalledSource : Source {
        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            readerThread = Thread.currentThread().name
            reading.countDown()
            val giveUpAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(FAILSAFE_SECONDS)
            var isInterrupted = false
            while (!isAborted && System.nanoTime() < giveUpAt) {
                try {
                    aborted.await(giveUpAt - System.nanoTime(), TimeUnit.NANOSECONDS)
                } catch (_: InterruptedException) {
                    isInterrupted = true
                }
            }
            if (isInterrupted) {
                Thread.currentThread().interrupt()
            }
            throw IOException(if (isAborted) "socket closed" else "never aborted")
        }

        override fun close() = Unit
    }

    private companion object {
        const val FAILSAFE_SECONDS = 10L
    }
}
