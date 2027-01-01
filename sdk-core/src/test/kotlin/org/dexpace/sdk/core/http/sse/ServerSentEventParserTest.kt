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
import org.dexpace.sdk.core.testing.StubZeroReadBufferedSource
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerSentEventParserTest {
    private fun parseChunks(chunks: List<ByteArray>): List<ServerSentEvent> {
        val parser = ServerSentEventParser()
        val events = mutableListOf<ServerSentEvent>()
        for (chunk in chunks) {
            parser.feed(chunk, 0, chunk.size)
            drain(parser, events)
        }
        parser.endOfInput()
        drain(parser, events)
        return events
    }

    private fun drain(
        parser: ServerSentEventParser,
        out: MutableList<ServerSentEvent>,
    ) {
        while (true) {
            val event = parser.poll() ?: return
            out.add(event)
        }
    }

    @Test
    fun `every WHATWG terminator split at every offset across two chunks yields identical events`() {
        val streams =
            listOf(
                "data: a\ndata: b\n\ndata: c\n\n" to
                    listOf(ServerSentEvent(data = listOf("a", "b")), ServerSentEvent(data = listOf("c"))),
                "data: a\rdata: b\r\rdata: c\r\r" to
                    listOf(ServerSentEvent(data = listOf("a", "b")), ServerSentEvent(data = listOf("c"))),
                "data: a\r\ndata: b\r\n\r\ndata: c\r\n\r\n" to
                    listOf(ServerSentEvent(data = listOf("a", "b")), ServerSentEvent(data = listOf("c"))),
                "data: a\rdata: b\ndata: c\n\ndata: d\r\n\r\n" to
                    listOf(ServerSentEvent(data = listOf("a", "b", "c")), ServerSentEvent(data = listOf("d"))),
            )
        for ((raw, expected) in streams) {
            val bytes = raw.toByteArray(Charsets.UTF_8)
            for (split in 0..bytes.size) {
                val c1 = bytes.copyOfRange(0, split)
                val c2 = bytes.copyOfRange(split, bytes.size)
                assertEquals(expected, parseChunksBeforeEnd(listOf(c1, c2)), "two-chunk split=$split")
                assertEquals(expected, parseChunks(listOf(c1, c2)), "two-chunk eof split=$split")
            }
        }
    }

    @Test
    fun `every WHATWG terminator split at every offset across three chunks yields identical events`() {
        val streams =
            listOf(
                "id: 1\nevent: msg\ndata: a\n\n" to
                    listOf(ServerSentEvent(id = "1", type = "msg", data = listOf("a"))),
                "id: 1\revent: msg\rdata: a\r\r" to
                    listOf(ServerSentEvent(id = "1", type = "msg", data = listOf("a"))),
                "id: 1\r\nevent: msg\r\ndata: a\r\n\r\n" to
                    listOf(ServerSentEvent(id = "1", type = "msg", data = listOf("a"))),
                "data: a\rdata: b\ndata: c\n\ndata: d\r\n\r\n" to
                    listOf(ServerSentEvent(data = listOf("a", "b", "c")), ServerSentEvent(data = listOf("d"))),
            )
        for ((raw, expected) in streams) {
            val bytes = raw.toByteArray(Charsets.UTF_8)
            for (s1 in 0..bytes.size) {
                for (s2 in s1..bytes.size) {
                    val chunks =
                        listOf(
                            bytes.copyOfRange(0, s1),
                            bytes.copyOfRange(s1, s2),
                            bytes.copyOfRange(s2, bytes.size),
                        )
                    assertEquals(expected, parseChunksBeforeEnd(chunks), "three-chunk split=($s1,$s2)")
                }
            }
        }
    }

    private fun parseChunksBeforeEnd(chunks: List<ByteArray>): List<ServerSentEvent> {
        val parser = ServerSentEventParser()
        val events = mutableListOf<ServerSentEvent>()
        for (chunk in chunks) {
            parser.feed(chunk, 0, chunk.size)
            drain(parser, events)
        }
        return events
    }

    @Test
    fun `leading BOM split across chunks is stripped once and mid-stream BOM survives`() {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val first = "data: x\n\n".toByteArray(Charsets.UTF_8)
        val second = "data: ".toByteArray(Charsets.UTF_8) + bom + "y\n\n".toByteArray(Charsets.UTF_8)
        val full = bom + first + second
        for (split in 1..2) {
            val events = parseChunks(listOf(full.copyOfRange(0, split), full.copyOfRange(split, full.size)))
            assertEquals(2, events.size, "split=$split")
            assertEquals(listOf("x"), events[0].data, "leading BOM must be stripped")
            assertEquals(listOf("\uFEFFy"), events[1].data, "mid-stream BOM must survive")
        }
    }

    @Test
    fun `partial BOM prefix that does not complete is kept as content`() {
        val partialBom = byteArrayOf(0xEF.toByte(), 0xBB.toByte())
        // If EF BB were dropped as a partial BOM, "data: x" would parse as a data event.
        val events = parseChunks(listOf(partialBom, "data: x\n\n".toByteArray(Charsets.UTF_8)))
        assertTrue(events.isEmpty(), "partial BOM prefix must remain part of the first field name")

        // Ending input directly after EF BB emits nothing and does not throw. Whether the prefix is
        // kept is not observable there: as content it is a final line naming an unknown field.
        val eofEvents = parseChunks(listOf(byteArrayOf(0xEF.toByte()), byteArrayOf(0xBB.toByte())))
        assertTrue(eofEvents.isEmpty())
    }

    @Test
    fun `CR-only event dispatches immediately before any further feed or endOfInput`() {
        val parser = ServerSentEventParser()
        val bytes = "data: a\r\r".toByteArray(Charsets.UTF_8)
        parser.feed(bytes, 0, bytes.size)

        val event = parser.poll()
        assertNotNull(event, "CR-only event must dispatch before any further byte or endOfInput")
        assertEquals(listOf("a"), event.data)
        assertNull(parser.poll())
    }

    @Test
    fun `reader does not read past a CR-only blank line before delivering the event`() {
        val bytes = "data: a\r\r".toByteArray(Charsets.UTF_8)
        val reads = AtomicInteger(0)
        val backing = Io.provider.buffer()
        val source =
            object : BufferedSource by backing {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (reads.incrementAndGet() > 1) {
                        error("reader must not read again before delivering CR-terminated event (#258)")
                    }
                    sink.write(bytes)
                    return bytes.size.toLong()
                }
            }

        val event = ServerSentEventReader(source).next()
        assertNotNull(event)
        assertEquals(listOf("a"), event.data)
        assertEquals(1, reads.get())
    }

    @Test
    fun `trailing LF in next chunk after CR is swallowed without extra blank line`() {
        val parser = ServerSentEventParser()
        val c1 = "data: a\r".toByteArray(Charsets.UTF_8)
        val c2 = "\n".toByteArray(Charsets.UTF_8)
        val c3 = "data: b\r\n\r\n".toByteArray(Charsets.UTF_8)

        parser.feed(c1, 0, c1.size)
        assertNull(parser.poll())
        parser.feed(c2, 0, c2.size)
        assertNull(parser.poll())
        parser.feed(c3, 0, c3.size)

        val event = parser.poll()
        assertNotNull(event)
        assertEquals(listOf("a", "b"), event.data)
        assertNull(parser.poll())
    }

    @Test
    fun `multi-byte UTF-8 sequence split across chunk boundaries decodes whole`() {
        val payload = "caf\u00E9 \u4E2D\u6587 \uD83D\uDE80"
        val bytes = "data: $payload\n\n".toByteArray(Charsets.UTF_8)
        val expected = listOf(ServerSentEvent(data = listOf(payload)))
        for (split in 1 until bytes.size) {
            val actual = parseChunks(listOf(bytes.copyOfRange(0, split), bytes.copyOfRange(split, bytes.size)))
            assertEquals(expected, actual, "UTF-8 split at byte $split")
        }
        val singleByteChunks = bytes.map { byteArrayOf(it) }
        assertEquals(expected, parseChunks(singleByteChunks))
    }

    @Test
    fun `endOfInput inside an unterminated event dispatches pending fields once`() {
        val parser = ServerSentEventParser()
        val bytes = "data: x".toByteArray(Charsets.UTF_8)
        parser.feed(bytes, 0, bytes.size)
        assertNull(parser.poll())

        parser.endOfInput()
        assertEquals(ServerSentEvent(data = listOf("x")), parser.poll())
        assertNull(parser.poll())

        parser.endOfInput()
        assertNull(parser.poll())
    }

    @Test
    fun `empty input yields null immediately`() {
        assertTrue(parseChunks(emptyList()).isEmpty())
    }

    @Test
    fun `reader only reads from source when no complete event is queued`() {
        val bytes = "data: 1\n\ndata: 2\n\n".toByteArray(Charsets.UTF_8)
        val reads = AtomicInteger(0)
        val backing = Io.provider.buffer()
        val source =
            object : BufferedSource by backing {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    return if (reads.getAndIncrement() == 0) {
                        sink.write(bytes)
                        bytes.size.toLong()
                    } else {
                        -1L
                    }
                }
            }
        val reader = ServerSentEventReader(source)

        assertEquals(listOf("1"), reader.next()?.data)
        assertEquals(1, reads.get(), "first chunk supplied both events")
        assertEquals(listOf("2"), reader.next()?.data)
        assertEquals(1, reads.get(), "second event must be polled without another read")
        assertNull(reader.next())
        assertEquals(2, reads.get())
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    fun `source returning zero for a positive read fails next with IOException`() {
        assertFailsWith<IOException> {
            ServerSentEventReader(StubZeroReadBufferedSource()).next()
        }
    }

    @Test
    fun `feed uses offset and length slices correctly`() {
        val parser = ServerSentEventParser()
        val padded = "XXXdata: sliced\n\nYYY".toByteArray(Charsets.UTF_8)
        parser.feed(padded, 3, padded.size - 6)
        parser.endOfInput()
        assertEquals(ServerSentEvent(data = listOf("sliced")), parser.poll())
        assertNull(parser.poll())
    }

    @Test
    fun `a long line's buffer is dropped once the line ends, a short line's kept`() {
        val parser = ServerSentEventParser()
        val field = ServerSentEventParser::class.java.getDeclaredField("lineBuffer").apply { isAccessible = true }

        fun feedInTwoChunks(line: String) {
            // Split so the line is buffered rather than decoded in place from one chunk.
            val bytes = line.toByteArray(Charsets.UTF_8)
            val half = bytes.size / 2
            parser.feed(bytes, 0, half)
            parser.feed(bytes, half, bytes.size - half)
        }

        val initial = field.get(parser)
        feedInTwoChunks("data: short\n")
        assertTrue(field.get(parser) === initial, "a short line keeps the buffer")

        feedInTwoChunks("data: " + "x".repeat(1 shl 20) + "\n")
        assertTrue(field.get(parser) !== initial, "a 1 MiB line's buffer must not be kept for the stream's life")
        feedInTwoChunks("\n")
        assertEquals(listOf("short", "x".repeat(1 shl 20)), parser.poll()!!.data)
    }

    @Test
    fun `IncompleteEvent DISPATCH delivers unterminated final event and marks it incomplete`() {
        val parser = ServerSentEventParser(IncompleteEvent.DISPATCH)
        val bytes = "id: 1\ndata: complete\n\nid: 2\ndata: {\"tok".toByteArray(Charsets.UTF_8)
        parser.feed(bytes, 0, bytes.size)
        val complete = assertNotNull(parser.poll())
        assertEquals(listOf("complete"), complete.data)
        assertEquals(false, parser.isIncomplete(complete))
        assertNull(parser.poll())

        parser.endOfInput()
        val cutOff = assertNotNull(parser.poll())
        assertEquals("2", cutOff.id)
        assertEquals(listOf("{\"tok"), cutOff.data)
        assertTrue(parser.isIncomplete(cutOff), "EOF-dispatched event must be flagged incomplete")
        assertNull(parser.poll())
    }

    @Test
    fun `IncompleteEvent DISCARD drops pending event without trailing blank line`() {
        val cases =
            listOf(
                "data: complete\n\ndata: {\"tok",
                "data: complete\n\nid: 2\ndata: cut\n",
                "data: only-cut\r",
            )
        for (raw in cases) {
            val parser = ServerSentEventParser(IncompleteEvent.DISCARD)
            val bytes = raw.toByteArray(Charsets.UTF_8)
            parser.feed(bytes, 0, bytes.size)
            parser.endOfInput()
            val events = mutableListOf<ServerSentEvent>()
            drain(parser, events)
            val expected =
                if (raw.startsWith("data: complete")) {
                    listOf(ServerSentEvent(data = listOf("complete")))
                } else {
                    emptyList()
                }
            assertEquals(expected, events, "DISCARD failed for input: $raw")
        }
    }

    @Test
    fun `IncompleteEvent DISCARD still delivers events properly terminated by blank line`() {
        val parser = ServerSentEventParser(IncompleteEvent.DISCARD)
        val bytes = "id: 1\ndata: ok\n\nid: 2\ndata: also-ok\r\n\r\n".toByteArray(Charsets.UTF_8)
        parser.feed(bytes, 0, bytes.size)
        parser.endOfInput()
        val first = assertNotNull(parser.poll())
        val second = assertNotNull(parser.poll())
        assertNull(parser.poll())
        assertEquals(listOf("ok"), first.data)
        assertEquals(listOf("also-ok"), second.data)
        assertEquals(false, parser.isIncomplete(first))
        assertEquals(false, parser.isIncomplete(second))
    }
}
