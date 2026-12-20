/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.readNonZero
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Parses a Server-Sent Event stream from a [BufferedSource], per the WHATWG spec
 * (https://html.spec.whatwg.org/multipage/server-sent-events.html).
 *
 * Delegates parsing to the internal push-based [ServerSentEventParser] (SD-83). Each call to
 * [next] polls the parser first and reads one chunk from [source] via the zero-read-safe
 * [readNonZero] helper (SD-107, IO-1) only when no complete event is already queued.
 *
 * Each call to [next] returns one event, or `null` at stream end. The reader is stateful — only
 * the BOM consumption flag, partial line bytes, and pending event state persist across calls;
 * `last-event-id` is never carried forward between events (SSE-16).
 *
 * The reader does not own the underlying [source] and does not close it. Callers are responsible
 * for the source's lifecycle.
 *
 * **Threading**: not thread-safe. Drive it from one thread.
 */
public class ServerSentEventReader(private val source: BufferedSource) {
    private val parser = ServerSentEventParser()
    private var readBuffer: Buffer? = null
    private var eof: Boolean = false

    /**
     * Returns the next event from the stream, or `null` once the stream is exhausted.
     *
     * A "dispatch" happens at a blank line per the spec: the accumulated `id`, `event`,
     * `data`, `comment`, and `retry` fields collapse into a single [ServerSentEvent].
     * The spec rule "if data buffer and event type buffer are both empty, skip"
     * is interpreted permissively here: an event is emitted if **any** of the five
     * fields was set, so `id`-only or `retry`-only events are visible. Pure blank
     * lines (no fields seen) are skipped.
     *
     * @throws IOException if reading from [source] fails or returns `0` for a positive read
     *   (IO-1, SD-107).
     * @throws InterruptedIOException if the calling thread is interrupted, its flag kept: each call
     *   checks it first, so a loop over buffered events stops as the repository's cancellation
     *   rule asks (`docs/architecture.md`, "Cancellation").
     */
    @Throws(IOException::class)
    public fun next(): ServerSentEvent? {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("Server-sent event read interrupted")
        }
        while (true) {
            val queued = parser.poll()
            if (queued != null) {
                return queued
            }
            if (eof) {
                return null
            }
            val buffer = readBuffer ?: Io.provider.buffer().also { readBuffer = it }
            val bytesRead = source.readNonZero(buffer, READ_CHUNK_SIZE)
            if (bytesRead == -1L) {
                eof = true
                parser.endOfInput()
            } else {
                val chunk = buffer.readByteArray(bytesRead)
                parser.feed(chunk, 0, chunk.size)
            }
        }
    }

    private companion object {
        private const val READ_CHUNK_SIZE: Long = 8192L
    }
}
