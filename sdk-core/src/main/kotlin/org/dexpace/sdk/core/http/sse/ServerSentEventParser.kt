/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import java.io.ByteArrayOutputStream
import java.time.Duration
import java.util.ArrayDeque

/**
 * Stateful push parser for Server-Sent Event byte streams (SD-83, SSE-2, SSE-12, SSE-14, SSE-16,
 * SSE-42).
 *
 * Accepts arbitrary byte chunks via [feed], signals end of input via [endOfInput], and yields
 * completed [ServerSentEvent] instances in FIFO order via [poll]. Lines are split at LF (`\n`),
 * CR (`\r`), and CRLF (`\r\n`): a CR ends its line immediately without waiting for the following
 * byte, and a single LF immediately following it (in the same chunk or the next) is swallowed
 * (#258). Partial lines are stored as raw bytes in a [ByteArrayOutputStream] and decoded once as
 * UTF-8 at line end so multi-byte sequences split across chunk boundaries decode whole; lines that
 * start and end inside a single chunk are decoded directly from the chunk without copying.
 *
 * **Out of scope / limits.** The broader body and I/O model redesign (#474) is outside this
 * change; this push parser is the one hedge (SD-83). No line or event size cap is imposed
 * (SSE-19): a server that never terminates a line grows the line buffer without bound.
 *
 * **Threading**: not thread-safe. Drive from a single thread.
 */
internal class ServerSentEventParser(
    private val incomplete: IncompleteEvent = IncompleteEvent.DISPATCH,
) {
    private var lineBuffer = ByteArrayOutputStream()
    private val pendingEvents = ArrayDeque<ServerSentEvent>()

    private var bomResolved: Boolean = false
    private var bomMatched: Int = 0
    private var pendingCr: Boolean = false
    private var ended: Boolean = false

    private var id: String? = null
    private var event: String? = null
    private var comment: String? = null
    private var retry: Duration? = null

    // Created on an event's first `data` line, at a small capacity, and dropped at dispatch: an
    // event without data allocates no list, and ServerSentEvent copies the list it is given.
    private var data: MutableList<String>? = null

    private var hasField: Boolean = false

    // At most one event is ever dispatched by endOfInput() (always the last enqueued event);
    // identity comparison tells EventStream whether an event was cut off by EOF.
    private var trailingIncompleteEvent: ServerSentEvent? = null

    /** Feeds `bytes[offset until offset + length]` into the parser. */
    fun feed(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ) {
        if (ended || length == 0) {
            return
        }
        val end = offset + length
        var pos = if (bomResolved) offset else consumeBom(bytes, offset, end)
        if (pos >= end) {
            return
        }
        pos = scanLines(bytes, pos, end)
        if (pos < end) {
            lineBuffer.write(bytes, pos, end - pos)
        }
    }

    /**
     * Signals end of input (idempotent). Under [IncompleteEvent.DISPATCH], flushes any held
     * partial BOM prefix as content (SSE-12), processes any unterminated final line (SSE-14), and
     * dispatches any pending event with at least one field seen (marking it incomplete). Under
     * [IncompleteEvent.DISCARD], drops any pending unterminated line and pending event fields.
     */
    fun endOfInput() {
        if (ended) {
            return
        }
        ended = true
        if (incomplete == IncompleteEvent.DISCARD) {
            clearPending()
            return
        }
        // SSE-12 keeps a partial BOM as content. No event can show it here: the held bytes form a
        // final line whose field name is unknown, which SSE-7 discards.
        if (!bomResolved && bomMatched > 0) {
            bomResolved = true
            lineBuffer.write(BOM_BYTES, 0, bomMatched)
            bomMatched = 0
        }
        if (lineBuffer.size() > 0) {
            val line = lineBuffer.toString(UTF_8_NAME)
            clearLineBuffer()
            processLine(line)
        }
        if (hasField) {
            enqueueEvent()
            trailingIncompleteEvent = pendingEvents.peekLast()
        }
    }

    /** Whether [poll] has an event to return. */
    val hasEvent: Boolean get() = pendingEvents.isNotEmpty()

    /** Whether [event] was cut off by end of input (dispatched without a trailing blank line). */
    fun isIncomplete(event: ServerSentEvent): Boolean = event === trailingIncompleteEvent

    /** Returns the next completed [ServerSentEvent], or `null` if none is queued. */
    fun poll(): ServerSentEvent? = pendingEvents.pollFirst()

    private fun clearPending() {
        clearLineBuffer()
        bomResolved = true
        bomMatched = 0
        pendingCr = false
        id = null
        event = null
        comment = null
        retry = null
        data = null
        hasField = false
    }

    private fun consumeBom(
        bytes: ByteArray,
        offset: Int,
        end: Int,
    ): Int {
        var pos = offset
        while (pos < end) {
            val b = bytes[pos]
            if (b == BOM_BYTES[bomMatched]) {
                bomMatched++
                pos++
                if (bomMatched == BOM_BYTES.size) {
                    bomResolved = true
                    bomMatched = 0
                    return pos
                }
            } else {
                bomResolved = true
                if (bomMatched > 0) {
                    lineBuffer.write(BOM_BYTES, 0, bomMatched)
                    bomMatched = 0
                }
                return pos
            }
        }
        return pos
    }

    private fun scanLines(
        bytes: ByteArray,
        startPos: Int,
        end: Int,
    ): Int {
        var pos = startPos
        var lineStart = startPos
        if (pendingCr) {
            pendingCr = false
            if (bytes[pos] == LF) {
                pos++
                lineStart = pos
            }
        }
        while (pos < end) {
            when (bytes[pos]) {
                CR -> {
                    processLine(decodeLine(bytes, lineStart, pos))
                    pos++
                    if (pos == end) {
                        pendingCr = true
                    } else if (bytes[pos] == LF) {
                        pos++
                    }
                    lineStart = pos
                }
                LF -> {
                    processLine(decodeLine(bytes, lineStart, pos))
                    pos++
                    lineStart = pos
                }
                else -> pos++
            }
        }
        return lineStart
    }

    private fun decodeLine(
        bytes: ByteArray,
        start: Int,
        end: Int,
    ): String {
        if (lineBuffer.size() == 0) {
            return if (start == end) "" else String(bytes, start, end - start, Charsets.UTF_8)
        }
        if (start < end) {
            lineBuffer.write(bytes, start, end - start)
        }
        val line = lineBuffer.toString(UTF_8_NAME)
        clearLineBuffer()
        return line
    }

    private fun processLine(line: String) {
        if (line.isEmpty()) {
            if (hasField) {
                enqueueEvent()
            }
            return
        }
        if (line[0] == ':') {
            comment = valueFrom(line, 1)
            hasField = true
            return
        }
        val colon = line.indexOf(':')
        if (colon < 0) {
            applyField(line, "")
        } else {
            applyField(line.substring(0, colon), valueFrom(line, colon + 1))
        }
    }

    private fun applyField(
        field: String,
        rawValue: String,
    ) {
        when (field) {
            "id" -> {
                if (NULL_CHAR !in rawValue) {
                    id = rawValue
                    hasField = true
                }
            }
            "event" -> {
                event = rawValue
                hasField = true
            }
            "data" -> {
                val accumulator = data ?: ArrayList<String>(DATA_ACCUMULATOR_INITIAL_CAP).also { data = it }
                accumulator.add(rawValue)
                hasField = true
            }
            "retry" -> {
                val parsed = parseRetryMillis(rawValue) ?: return
                retry = Duration.ofMillis(parsed)
                hasField = true
            }
        }
    }

    private fun enqueueEvent() {
        pendingEvents.addLast(
            ServerSentEvent(
                id = id,
                type = event,
                data = data ?: emptyList(),
                comment = comment,
                retry = retry,
            ),
        )
        id = null
        event = null
        comment = null
        retry = null
        data = null
        hasField = false
    }

    private fun parseRetryMillis(value: String): Long? =
        if (value.all { it in '0'..'9' }) value.toLongOrNull() else null

    private fun valueFrom(
        line: String,
        start: Int,
    ): String =
        if (start < line.length && line[start] == ' ') {
            line.substring(start + 1)
        } else {
            line.substring(start)
        }

    /**
     * `reset()` keeps the buffer's peak capacity, so one long line would pin its memory for the rest
     * of the stream; a buffer grown past [RETAINED_LINE_BUFFER_BYTES] is dropped instead.
     */
    private fun clearLineBuffer() {
        if (lineBuffer.size() > RETAINED_LINE_BUFFER_BYTES) {
            lineBuffer = ByteArrayOutputStream()
        } else {
            lineBuffer.reset()
        }
    }

    private companion object {
        private const val RETAINED_LINE_BUFFER_BYTES: Int = 8 * 1024

        private const val LF: Byte = 0x0A
        private const val CR: Byte = 0x0D
        private const val NULL_CHAR: Char = '\u0000'
        private const val UTF_8_NAME: String = "UTF-8"
        private val BOM_BYTES: ByteArray = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        private const val DATA_ACCUMULATOR_INITIAL_CAP = 4
    }
}
