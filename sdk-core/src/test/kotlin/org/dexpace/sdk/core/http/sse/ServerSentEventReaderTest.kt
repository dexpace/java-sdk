/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ServerSentEventReaderTest {
    private fun source(text: String): BufferedSource = Io.provider.source(text.toByteArray(Charsets.UTF_8))

    private fun source(bytes: ByteArray): BufferedSource = Io.provider.source(bytes)

    @Test
    fun `single simple event with data field`() {
        val src = source("data: hello\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(ServerSentEvent(data = listOf("hello")), event)
    }

    @Test
    fun `multi-line data accumulates into list`() {
        val src = source("data: line1\ndata: line2\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(listOf("line1", "line2"), event?.data)
    }

    @Test
    fun `event with id field`() {
        val src = source("id: 1\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("1", event?.id)
        assertEquals(listOf("x"), event?.data)
    }

    @Test
    fun `event with event-type field`() {
        val src = source("event: foo\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("foo", event?.type)
        assertEquals(listOf("x"), event?.data)
    }

    @Test
    fun `retry parses as Duration of millis`() {
        val src = source("retry: 5000\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(Duration.ofMillis(5000), event?.retry)
    }

    @Test
    fun `retry with non-integer value is ignored`() {
        val src = source("retry: bad\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event?.retry)
        // data field still emitted so the event isn't lost
        assertEquals(listOf("x"), event?.data)
    }

    @Test
    fun `retry with embedded non-digit is ignored`() {
        val src = source("retry: 12a3\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event?.retry)
    }

    @Test
    fun `retry with negative sign is ignored per spec`() {
        val src = source("retry: -100\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event?.retry)
    }

    @Test
    fun `retry with empty value is ignored`() {
        val src = source("retry:\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event?.retry)
    }

    @Test
    fun `comment line is captured into comment field`() {
        val src = source(":keep-alive\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("keep-alive", event?.comment)
        assertEquals(listOf("x"), event?.data)
    }

    @Test
    fun `comment line with optional leading space strips that space per WHATWG spec`() {
        // WHATWG SSE §9.2.6: `: hello` — the space after `:` is stripped.
        val src = source(": hello\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("hello", event?.comment)
    }

    @Test
    fun `comment line with no space after colon is preserved verbatim`() {
        // `:hello` — no space to strip, value stays `hello`.
        val src = source(":hello\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("hello", event?.comment)
    }

    @Test
    fun `comment line with two spaces preserves one after stripping the first`() {
        // `:  hello` — strip exactly one leading space, leaving ` hello`.
        val src = source(":  hello\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(" hello", event?.comment)
    }

    @Test
    fun `comment-only event is emitted because comment counts as a field`() {
        // Per implementation guardrail: comment lines DO count as 'hasField' so that
        // server keep-alives are visible. The spec is silent on whether to expose
        // them; we expose them for observability.
        val src = source(":keep-alive\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("keep-alive", event?.comment)
        assertEquals(emptyList(), event?.data)
    }

    @Test
    fun `blank-only event is not emitted`() {
        // Single \n then EOF — no fields seen, should return null
        val src = source("\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event)
    }

    @Test
    fun `multiple blank lines do not emit empty events`() {
        val src = source("\n\n\ndata: x\n\n")
        val reader = ServerSentEventReader(src)
        val event = reader.next()
        assertEquals(listOf("x"), event?.data)
        // No follow-up event
        assertNull(reader.next())
    }

    @Test
    fun `unknown field is silently discarded`() {
        val src = source("foo: bar\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(listOf("x"), event?.data)
        // No leakage into other fields
        assertNull(event?.type)
        assertNull(event?.id)
    }

    @Test
    fun `BOM at stream start is consumed`() {
        // UTF-8 BOM is EF BB BF. The reader must strip it once at start.
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val rest = "data: x\n\n".toByteArray(Charsets.UTF_8)
        val src = source(bom + rest)
        val event = ServerSentEventReader(src).next()
        assertEquals(listOf("x"), event?.data)
        // BOM did NOT end up in any field
        assertNull(event?.id)
        assertNull(event?.type)
    }

    @Test
    fun `BOM is only consumed once at stream start`() {
        // A BOM in the middle of the stream should be treated as data, not stripped.
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        val first = "data: x\n\n".toByteArray(Charsets.UTF_8)
        val second = "data: ".toByteArray(Charsets.UTF_8) + bom + "y\n\n".toByteArray(Charsets.UTF_8)
        val src = source(first + second)
        val reader = ServerSentEventReader(src)
        val e1 = reader.next()
        val e2 = reader.next()
        assertEquals(listOf("x"), e1?.data)
        // Second event's data still contains the BOM bytes as text
        assertNotNull(e2)
        assertEquals(1, e2.data.size)
        // The BOM character (U+FEFF) is present as part of the data string
        assertTrue(
            e2.data[0].contains('﻿'),
            "expected mid-stream BOM to be preserved as data, got: ${e2.data[0]}",
        )
    }

    @Test
    fun `multiple events emitted in sequence then null`() {
        val src = source("data: 1\n\ndata: 2\n\n")
        val reader = ServerSentEventReader(src)
        assertEquals(listOf("1"), reader.next()?.data)
        assertEquals(listOf("2"), reader.next()?.data)
        assertNull(reader.next())
    }

    @Test
    fun `stream end without trailing blank line emits partial event`() {
        val src = source("data: hello")
        val reader = ServerSentEventReader(src)
        val event = reader.next()
        assertEquals(listOf("hello"), event?.data)
        assertNull(reader.next())
    }

    @Test
    fun `stream end mid-event after newline emits partial event`() {
        val src = source("data: a\ndata: b\n")
        val reader = ServerSentEventReader(src)
        val event = reader.next()
        assertEquals(listOf("a", "b"), event?.data)
        assertNull(reader.next())
    }

    @Test
    fun `CRLF line endings work`() {
        val src = source("data: a\r\ndata: b\r\n\r\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(listOf("a", "b"), event?.data)
    }

    @Test
    fun `bare CR line endings work`() {
        val src = source("data: a\rdata: b\r\r")
        val event = ServerSentEventReader(src).next()
        assertEquals(listOf("a", "b"), event?.data)
    }

    @Test
    fun `bare LF line endings work`() {
        val src = source("data: a\ndata: b\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(listOf("a", "b"), event?.data)
    }

    @Test
    fun `mixed line endings within a stream work`() {
        val src = source("data: a\r\ndata: b\rdata: c\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(listOf("a", "b", "c"), event?.data)
    }

    @Test
    fun `single space after colon is consumed`() {
        val src = source("data: hello\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("hello", event?.data?.first())
    }

    @Test
    fun `further spaces after colon are preserved`() {
        val src = source("data:   hello\n\n")
        val event = ServerSentEventReader(src).next()
        // Only ONE space is consumed; the other two remain.
        assertEquals("  hello", event?.data?.first())
    }

    @Test
    fun `field with no space after colon retains value as-is`() {
        val src = source("data:hello\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("hello", event?.data?.first())
    }

    @Test
    fun `field with no colon is treated as field with empty value`() {
        // "data" alone (no colon) should add an empty entry to data.
        val src = source("data\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(listOf(""), event?.data)
    }

    @Test
    fun `id field with embedded NUL is ignored entirely per WHATWG spec`() {
        // WHATWG SSE §9.2.6: an `id:` value containing U+0000 NULL is ignored — the id is
        // left unset rather than sanitised to a replacement char. The data field is still
        // emitted so the event is visible; only the id is dropped.
        val src = source("id: a b\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event?.id, "id containing a NUL byte must be ignored, not surfaced")
        assertEquals(listOf("x"), event?.data)
    }

    @Test
    fun `id-only event whose id has a NUL does not dispatch`() {
        // The only field on the wire is an invalid (NUL-bearing) id. Because the id is ignored
        // and sets no field, the block carries nothing and no event is dispatched at the blank
        // line — the last-event-id the caller tracks stays unchanged.
        val src = source("id: bad id\n\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event, "a block whose only field is a NUL-bearing id must not dispatch")
    }

    @Test
    fun `NUL-bearing id does not overwrite a valid id seen earlier in the same block`() {
        // First a valid id, then a second `id:` line whose value contains a NUL. The invalid
        // line must be ignored, leaving the earlier valid id intact (last-event-id unchanged).
        val src = source("id: good\nid: a b\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("good", event?.id)
        assertEquals(listOf("x"), event?.data)
    }

    @Test
    fun `id without null bytes is preserved verbatim`() {
        val src = source("id: abc123\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("abc123", event?.id)
    }

    @Test
    fun `id-only event emits with empty data list`() {
        val src = source("id: 42\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("42", event?.id)
        assertEquals(emptyList(), event?.data)
    }

    @Test
    fun `latest comment in event wins`() {
        val src = source(":first\n:second\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("second", event?.comment)
    }

    @Test
    fun `very long data line over 64KB succeeds`() {
        // 100 KB of digits — well above the 64 KB threshold we want to cover.
        val payload =
            buildString(100_000) {
                for (i in 0 until 100_000) append((i % 10).toString())
            }
        val src = source("data: $payload\n\n")
        val event = ServerSentEventReader(src).next()
        assertNotNull(event)
        assertEquals(1, event.data.size)
        assertEquals(payload.length, event.data[0].length)
        assertEquals(payload, event.data[0])
    }

    @Test
    fun `id field is reset between events`() {
        // Per spec, "id" is the only field that persists across events (in the
        // browser's "last event id"), but our parser surfaces what the wire sent
        // for each event independently. The second event should NOT carry the
        // first event's id.
        val src = source("id: 1\ndata: a\n\ndata: b\n\n")
        val reader = ServerSentEventReader(src)
        val e1 = reader.next()
        val e2 = reader.next()
        assertEquals("1", e1?.id)
        assertNull(e2?.id)
    }

    @Test
    fun `multi-event stream with mixed terminators and fields`() {
        val sse =
            buildString {
                append(":welcome\r\n")
                append("retry: 1500\r\n")
                append("\r\n")
                append("id: m1\n")
                append("event: message\n")
                append("data: hello\n")
                append("data: world\n")
                append("\n")
                append("event: close\r")
                append("\r")
            }
        val src = source(sse)
        val reader = ServerSentEventReader(src)

        val e1 = reader.next()
        assertNotNull(e1)
        assertEquals("welcome", e1.comment)
        assertEquals(Duration.ofMillis(1500), e1.retry)

        val e2 = reader.next()
        assertNotNull(e2)
        assertEquals("m1", e2.id)
        assertEquals("message", e2.type)
        assertEquals(listOf("hello", "world"), e2.data)

        val e3 = reader.next()
        assertNotNull(e3)
        assertEquals("close", e3.type)

        assertNull(reader.next())
    }

    // ---------------------------------------------------------------------
    // parseRetryMillis overflow path
    // ---------------------------------------------------------------------

    @Test
    fun `retry value at exactly Long MAX VALUE parses`() {
        val src = source("retry: ${Long.MAX_VALUE}\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(Duration.ofMillis(Long.MAX_VALUE), event?.retry)
    }

    @Test
    fun `retry value one above Long MAX VALUE is rejected via overflow guard`() {
        // 9223372036854775808 — Long.MAX_VALUE + 1; one past the representable
        // boundary, so parseRetryMillis rejects it rather than wrapping.
        val src = source("retry: 9223372036854775808\ndata: x\n\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event?.retry, "value exceeding Long.MAX_VALUE must be rejected")
        // Data still emitted so the event is visible.
        assertEquals(listOf("x"), event?.data)
    }

    @Test
    fun `retry value many digits over the overflow boundary is rejected`() {
        // 30+ digit value is unambiguously over Long.MAX_VALUE — guards the
        // overflow path for multi-digit inputs.
        val src = source("retry: 999999999999999999999999999999\n\n")
        val event = ServerSentEventReader(src).next()
        assertNull(event?.retry)
    }

    // ---------------------------------------------------------------------
    // Very long lines (the parser's line buffer grows past its initial size)
    // ---------------------------------------------------------------------

    @Test
    fun `line longer than the line buffer's initial size is read whole`() {
        // A 200-char data value is longer than ByteArrayOutputStream's default 32-byte buffer.
        val payload = "a".repeat(200)
        val src = source("data: $payload\n\n")
        val event = ServerSentEventReader(src).next()
        assertNotNull(event)
        assertEquals(payload, event.data[0])
    }

    @Test
    fun `line longer than 8KB is read whole`() {
        // Longer than one 8 KiB read chunk, so the line spans several chunks and buffer growths.
        val payload = "x".repeat(10_000)
        val src = source("data: $payload\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals(10_000, event?.data?.first()?.length)
    }

    // ---------------------------------------------------------------------
    // Unknown field branch and dispatch-on-EOF branches
    // ---------------------------------------------------------------------

    @Test
    fun `unknown field followed by known fields keeps only known fields`() {
        val src = source("garbage: zzz\nfooBar: more-zz\nevent: kept\ndata: payload\n\n")
        val event = ServerSentEventReader(src).next()
        assertEquals("kept", event?.type)
        assertEquals(listOf("payload"), event?.data)
        // Unknown fields produce no field, no comment, no id.
        assertNull(event?.id)
        assertNull(event?.comment)
    }

    @Test
    fun `unknown field only with no other fields and no trailing blank produces no event`() {
        val src = source("garbage: zzz\n")
        val event = ServerSentEventReader(src).next()
        // Unknown field doesn't set hasField, so EOF returns null.
        assertNull(event)
    }

    @Test
    fun `data list produced by the reader collects multi-line data in order`() {
        // End-to-end: consecutive `data:` lines accumulate into the parsed event's data list,
        // in order. The list is a defensive copy taken at event construction, exposed through
        // Kotlin's read-only List type.
        val src = source("data: a\ndata: b\n\n")
        val event = ServerSentEventReader(src).next()
        assertNotNull(event)
        assertEquals(listOf("a", "b"), event.data)
    }

    @Test
    fun `next on an interrupted thread throws InterruptedIOException, flag kept, though events are buffered`() {
        // Each call checks the flag first, so a loop over buffered events stops (docs/architecture.md,
        // "Cancellation"); EventStream releases its response when a read fails.
        val reader = ServerSentEventReader(source("data: a\n\ndata: b\n\n"))
        assertEquals(listOf("a"), reader.next()?.data)
        try {
            Thread.currentThread().interrupt()
            assertFailsWith<java.io.InterruptedIOException> { reader.next() }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
        assertEquals(listOf("b"), reader.next()?.data)
    }

    @Test
    fun `IncompleteEvent DISPATCH delivers trailing incomplete event and flags lastWasIncomplete`() {
        val reader = ServerSentEventReader(source("id: 1\ndata: full\n\nid: 2\ndata: {\"tok"), IncompleteEvent.DISPATCH)
        val first = assertNotNull(reader.next())
        assertEquals(listOf("full"), first.data)
        assertEquals(false, reader.lastWasIncomplete)

        val second = assertNotNull(reader.next())
        assertEquals("2", second.id)
        assertEquals(listOf("{\"tok"), second.data)
        assertTrue(reader.lastWasIncomplete, "EOF-dispatched event must set lastWasIncomplete")

        assertNull(reader.next())
        assertEquals(false, reader.lastWasIncomplete)
    }

    @Test
    fun `IncompleteEvent DISCARD drops trailing event without blank line`() {
        val reader = ServerSentEventReader(source("id: 1\ndata: full\n\nid: 2\ndata: {\"tok"), IncompleteEvent.DISCARD)
        val first = assertNotNull(reader.next())
        assertEquals(listOf("full"), first.data)
        assertEquals(false, reader.lastWasIncomplete)

        assertNull(reader.next())
        assertEquals(false, reader.lastWasIncomplete)
    }
}
