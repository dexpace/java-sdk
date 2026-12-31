/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.IO_CHUNK_BYTES
import org.dexpace.sdk.core.io.IO_CHUNK_BYTES_INT
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.readStrict
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/**
 * Parses a Server-Sent Event stream from a [BufferedSource], per the WHATWG spec
 * (https://html.spec.whatwg.org/multipage/server-sent-events.html).
 *
 * Delegates parsing to the internal push-based [ServerSentEventParser] (SD-83). Each call to
 * [next] polls the parser first and reads one chunk from [source] via the zero-read-safe
 * [readStrict] helper (SD-107, IO-1) only when no complete event is already queued.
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
    private var readStream: InputStream? = null
    private var scratch: ByteArray? = null
    private var eof: Boolean = false

    /** Whether [next] returns an event it has already parsed, reading nothing. */
    @get:JvmSynthetic
    internal val hasBufferedEvent: Boolean get() = parser.hasEvent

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
     * @throws InterruptedIOException if the calling thread is interrupted, its flag kept: checked
     *   on every iteration of the read loop so buffered events and comment-only streams both stop
     *   promptly (`docs/architecture.md`, "Cancellation").
     */
    @Throws(IOException::class)
    public fun next(): ServerSentEvent? {
        while (true) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Server-sent event read interrupted")
            }
            parser.poll()?.let { return it }
            if (eof) {
                return null
            }
            val buffer = readBuffer ?: Io.provider.buffer().also { readBuffer = it }
            val bytesRead = source.readStrict(buffer, IO_CHUNK_BYTES)
            if (bytesRead == -1L) {
                eof = true
                parser.endOfInput()
            } else {
                feedChunk(buffer, bytesRead)
            }
        }
    }

    private fun feedChunk(
        buffer: Buffer,
        bytesRead: Long,
    ) {
        val stream = readStream ?: buffer.inputStream().also { readStream = it }
        val chunk = scratch ?: ByteArray(IO_CHUNK_BYTES_INT).also { scratch = it }
        var remaining = bytesRead
        while (remaining > 0L) {
            val toRead = minOf(remaining, chunk.size.toLong()).toInt()
            val n = stream.read(chunk, 0, toRead)
            if (n <= 0) {
                break
            }
            parser.feed(chunk, 0, n)
            remaining -= n.toLong()
        }
    }
}
