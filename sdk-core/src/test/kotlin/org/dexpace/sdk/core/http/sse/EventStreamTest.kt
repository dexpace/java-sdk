/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.errors.InternalServerErrorException
import org.dexpace.sdk.core.errors.NotFoundException
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.decode
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.slf4j.event.Level
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.time.Duration
import java.util.NoSuchElementException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.stream.Collectors
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EventStreamTest {
    private fun source(text: String): BufferedSource = Io.provider.source(text.toByteArray(Charsets.UTF_8))

    private fun baseRequest(lastEventId: String? = null): Request =
        Request.builder()
            .method(Method.GET)
            .url("https://example.test/events")
            .apply {
                if (lastEventId != null) {
                    addHeader("Last-Event-ID", lastEventId)
                }
            }
            .build()

    private class CountingBody(
        private val sourceProvider: () -> BufferedSource,
        private val onClose: () -> Unit = {},
    ) : ResponseBody() {
        val closeCount = AtomicInteger(0)

        override fun mediaType(): MediaType? = null

        override fun contentLength(): Long = -1L

        override fun source(): BufferedSource = sourceProvider()

        override fun close() {
            closeCount.incrementAndGet()
            onClose()
        }
    }

    private fun sseResponse(
        text: String,
        status: Status = Status.OK,
        contentType: String? = "text/event-stream",
        request: Request = baseRequest(),
        onClose: () -> Unit = {},
    ): Pair<Response, CountingBody> {
        val body = CountingBody({ source(text) }, onClose)
        val response =
            Response.builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .status(status)
                .apply {
                    if (contentType != null) {
                        setHeader("Content-Type", contentType)
                    }
                }
                .body(body)
                .build()
        return response to body
    }

    private fun responseWithSource(
        src: BufferedSource,
        status: Status = Status.OK,
        contentType: String? = "text/event-stream",
        request: Request = baseRequest(),
        onClose: () -> Unit = {},
    ): Pair<Response, CountingBody> {
        val body = CountingBody({ src }, onClose)
        val response =
            Response.builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .status(status)
                .apply {
                    if (contentType != null) {
                        setHeader("Content-Type", contentType)
                    }
                }
                .body(body)
                .build()
        return response to body
    }

    private fun failingSourceAfter(text: String): BufferedSource {
        val backing = Io.provider.buffer().also { it.write(text.toByteArray(Charsets.UTF_8)) }
        return object : BufferedSource by backing {
            override fun read(
                sink: Buffer,
                byteCount: Long,
            ): Long {
                if (backing.size == 0L) {
                    throw IOException("simulated connection drop")
                }
                return backing.read(sink, byteCount)
            }
        }
    }

    private fun chunkedSource(chunks: List<String>): BufferedSource {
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
                    val bytes = chunks[i].toByteArray(Charsets.UTF_8)
                    sink.write(bytes, 0, bytes.size)
                    return bytes.size.toLong()
                }

                override fun close() = Unit
            }
        return Io.provider.bufferedSource(raw)
    }

    private data class Chunk(val text: String)

    private class RecordingSerde : Serde {
        val decoded = mutableListOf<String>()

        override val mediaType: MediaType = MediaType.APPLICATION_JSON

        override fun <T : Any> encode(
            value: T,
            type: TypeRef<T>,
            output: OutputStream,
        ): Unit = throw UnsupportedOperationException()

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any> decode(
            input: InputStream,
            type: TypeRef<T>,
        ): T {
            val raw = input.readBytes().toString(Charsets.UTF_8)
            decoded.add(raw)
            val text = Regex("\"text\"\\s*:\\s*\"([^\"]*)\"").find(raw)?.groupValues?.get(1) ?: ""
            return Chunk(text) as T
        }
    }

    private fun chunkMapper(serde: Serde): SseMapper<Chunk> =
        SseMapper { event ->
            val data = event.joinedData
            when {
                data == "[DONE]" -> SseMapper.Result.Done
                data.isEmpty() -> SseMapper.Result.Skip
                else ->
                    SseMapper.Result.Value(
                        serde.decode(data.toByteArray(Charsets.UTF_8), TypeRef.of(Chunk::class.java)),
                    )
            }
        }

    // --- Validation: status, Content-Type, 204, empty ----------------------------------------

    @Test
    fun `events throws HttpException on 404 JSON body and closes response`() {
        val (response, body) =
            sseResponse(
                text = """{"error":"not found"}""",
                status = Status.NOT_FOUND,
                contentType = "application/json",
            )
        val thrown = assertFailsWith<NotFoundException> { response.events() }
        assertEquals(404, thrown.status.code)
        assertEquals("""{"error":"not found"}""", thrown.response.bodyString())
        assertEquals(1, body.closeCount.get())
    }

    @Test
    fun `events throws mapped HttpException on 5xx, 3xx, and 1xx and closes response`() {
        val (resp500, body500) = sseResponse("err", status = Status.INTERNAL_SERVER_ERROR, contentType = "text/plain")
        assertFailsWith<InternalServerErrorException> { resp500.events() }
        assertEquals(1, body500.closeCount.get())

        val (resp304, body304) = sseResponse("", status = Status.NOT_MODIFIED, contentType = null)
        val ex304 = assertFailsWith<HttpException> { resp304.events() }
        assertEquals(304, ex304.status.code)
        assertEquals(1, body304.closeCount.get())

        val (resp102, body102) = sseResponse("", status = Status.fromCode(102), contentType = null)
        val ex102 = assertFailsWith<HttpException> { resp102.events() }
        assertEquals(102, ex102.status.code)
        assertEquals(1, body102.closeCount.get())
    }

    @Test
    fun `events rejects 200 with non-event-stream or unparseable Content-Type and closes response`() {
        for (badContentType in listOf("application/json", "text/html; charset=utf-8", "not/a/valid;type", "")) {
            val (response, body) = sseResponse("""{"ok":true}""", contentType = badContentType)
            val thrown =
                assertFailsWith<DeserializationException>("expected failure for '$badContentType'") {
                    response.events()
                }
            assertTrue(
                thrown.message.orEmpty().contains(badContentType),
                "message must name '$badContentType', got: ${thrown.message}",
            )
            assertEquals(1, body.closeCount.get(), "response must be closed for '$badContentType'")
        }
    }

    @Test
    fun `events reads 2xx without Content-Type, with uppercase event-stream, and via header override`() {
        val (noHeader, noHeaderBody) = sseResponse("data: a\n\n", contentType = null)
        assertEquals(listOf("a"), noHeader.events().toList().single().data)
        assertEquals(1, noHeaderBody.closeCount.get())

        val (upper, upperBody) = sseResponse("data: b\n\n", contentType = "TEXT/EVENT-STREAM; charset=utf-8")
        assertEquals(listOf("b"), upper.events().toList().single().data)
        assertEquals(1, upperBody.closeCount.get())

        val (mislabelled, mislabelledBody) = sseResponse("data: c\n\n", contentType = "text/plain")
        val fixed = mislabelled.newBuilder().setHeader("Content-Type", "text/event-stream").build()
        assertEquals(listOf("c"), fixed.events().toList().single().data)
        assertEquals(1, mislabelledBody.closeCount.get())
    }

    @Test
    fun `events returns empty stream on 204 and on empty body and closes response`() {
        val resp204Empty =
            Response.builder()
                .request(baseRequest())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.NO_CONTENT)
                .build()
        resp204Empty.events().use { stream ->
            assertEquals(Status.NO_CONTENT, stream.status)
            assertTrue(stream.toList().isEmpty())
        }

        val (resp204WithBody, body204) =
            sseResponse(
                text = "data: ignored\n\n",
                status = Status.NO_CONTENT,
                contentType = null,
            )
        val events204 = resp204WithBody.events().use { it.toList() }
        assertTrue(events204.isEmpty())
        assertEquals(1, body204.closeCount.get())

        val (emptyStreamResp, emptyBody) = sseResponse("", contentType = "text/event-stream")
        assertTrue(emptyStreamResp.events().toList().isEmpty())
        assertEquals(1, emptyBody.closeCount.get())
    }

    // --- IncompleteEvent DISPATCH vs DISCARD (#305) ------------------------------------------

    @Test
    fun `IncompleteEvent DISPATCH delivers cut-off event while DISCARD drops it`() {
        val inputs =
            listOf(
                "data: ok\n\ndata: {\"tok",
                "data: ok\n\ndata: partial\n",
            )
        for (input in inputs) {
            val (dispatchResp, dispatchBody) = sseResponse(input)
            val dispatched = dispatchResp.events(IncompleteEvent.DISPATCH).toList()
            assertEquals(2, dispatched.size, "DISPATCH must deliver cut-off event for: $input")
            assertEquals("ok", dispatched[0].joinedData)
            assertEquals(1, dispatchBody.closeCount.get())

            val (discardResp, discardBody) = sseResponse(input)
            val discarded = discardResp.events(IncompleteEvent.DISCARD).toList()
            assertEquals(listOf("ok"), discarded.map { it.joinedData }, "DISCARD must drop cut-off event for: $input")
            assertEquals(1, discardBody.closeCount.get())

            val (mappedDiscardResp, _) = sseResponse(input)
            val mappedDiscarded =
                mappedDiscardResp.events(IncompleteEvent.DISCARD) { event ->
                    SseMapper.Result.Value(event.joinedData)
                }.toList()
            assertEquals(listOf("ok"), mappedDiscarded)
        }
    }

    // --- Metadata, stream(), lifecycle, single-pass, shared logger ---------------------------

    @Test
    fun `exposes status, headers, and request metadata and shares one logger across streams`() {
        val req = baseRequest("prev-1")
        val (resp1, _) = sseResponse("data: a\n\n", request = req)
        val (resp2, _) = sseResponse("data: b\n\n", request = req)
        val s1 = resp1.events()
        val s2 = resp2.events()
        s1.use {
            s2.use {
                assertEquals(Status.OK, s1.status)
                assertEquals("text/event-stream", s1.headers.get("Content-Type"))
                assertSame(req, s1.request)

                val loggerField = EventStream::class.java.getDeclaredField("logger").apply { isAccessible = true }
                assertSame(loggerField.get(s1), loggerField.get(s2), "all streams must share one logger (#423)")
            }
        }
    }

    @Test
    fun `Java stream() yields elements and closing it closes the EventStream and response`() {
        val (resp, body) = sseResponse("data: a\n\ndata: b\n\ndata: c\n\n")
        val eventStream = resp.events()
        val first =
            eventStream.stream().use { javaStream ->
                javaStream.findFirst().orElseThrow { AssertionError("expected element") }
            }
        assertEquals("a", first.joinedData)
        assertEquals(1, body.closeCount.get())

        val (resp2, body2) = sseResponse("data: x\n\ndata: y\n\n")
        val all = resp2.events().stream().use { it.map { e -> e.joinedData }.collect(Collectors.toList()) }
        assertEquals(listOf("x", "y"), all)
        assertEquals(1, body2.closeCount.get())
    }

    @Test
    fun `single-pass and closed guards reject second iterator or stream call`() {
        val (resp1, _) = sseResponse("data: a\n\n")
        val s1 = resp1.events()
        s1.iterator()
        assertFailsWith<IllegalStateException> { s1.iterator() }
        assertFailsWith<IllegalStateException> { s1.stream() }
        s1.close()

        val (resp2, body2) = sseResponse("data: a\n\n")
        val s2 = resp2.events()
        s2.close()
        s2.close()
        assertEquals(1, body2.closeCount.get())
        assertFailsWith<IllegalStateException> { s2.iterator() }
        assertFailsWith<IllegalStateException> { s2.stream() }
    }

    @Test
    fun `next on exhausted iterator throws NoSuchElementException`() {
        val (resp, _) = sseResponse("data: a\n\n")
        val iter = resp.events().iterator()
        assertEquals("a", iter.next().joinedData)
        assertFalse(iter.hasNext())
        assertFailsWith<NoSuchElementException> { iter.next() }
    }

    @Test
    fun `use block closes response on partial consume and out-of-band close ends iteration cleanly`() {
        val (resp1, body1) = sseResponse("data: a\n\ndata: b\n\ndata: c\n\n")
        val first = resp1.events().use { it.iterator().next() }
        assertEquals("a", first.joinedData)
        assertEquals(1, body1.closeCount.get())

        val (resp2, body2) = sseResponse("data: a\n\ndata: b\n\ndata: c\n\n")
        val stream = resp2.events()
        val iter = stream.iterator()
        assertEquals("a", iter.next().joinedData)
        stream.close()
        assertFalse(iter.hasNext())
        assertEquals(1, body2.closeCount.get())
    }

    // --- CR split across chunks (#336) -------------------------------------------------------

    @Test
    fun `CR split across chunks through EventStream yields exact events`() {
        val src = chunkedSource(listOf("data: line1\r", "\ndata: line2\r", "\n\r", "\ndata: next\r\n\r\n"))
        val (resp, body) = responseWithSource(src)
        val events = resp.events().toList()
        assertEquals(listOf("line1\nline2", "next"), events.map { it.joinedData })
        assertEquals(1, body.closeCount.get())
    }

    // --- Keep-alive comments and mapper behaviour --------------------------------------------

    @Test
    fun `keep-alive comments and bare id or retry never reach mapper but are returned unmapped`() {
        val payload = ":keep-alive\n\nid: 9\n\nretry: 2500\n\nevent: ping\n\ndata: hi\n\n"

        val (rawResp, _) = sseResponse(payload)
        val raw = rawResp.events().toList()
        assertEquals(5, raw.size)
        assertEquals("keep-alive", raw[0].comment)
        assertEquals("9", raw[1].id)
        assertEquals(Duration.ofMillis(2500), raw[2].retry)
        assertEquals("ping", raw[3].type)
        assertEquals("hi", raw[4].joinedData)

        val seenByMapper = mutableListOf<ServerSentEvent>()
        val (mappedResp, _) = sseResponse(payload)
        val mappedStream =
            mappedResp.events { event ->
                seenByMapper.add(event)
                SseMapper.Result.Value("${event.type ?: ""}:${event.joinedData}")
            }
        val mapped = mappedStream.toList()
        assertEquals(listOf("ping:", ":hi"), mapped)
        assertEquals(2, seenByMapper.size, "keep-alive, bare id, and bare retry must never reach mapper")
        assertEquals("9", mappedStream.lastEventId)
        assertEquals(Duration.ofMillis(2500), mappedStream.retryDelay)
    }

    @Test
    fun `mapper decodes lazily, honours Skip and Done, and closes on Done or mapper error`() {
        val serde = RecordingSerde()
        val payload =
            """data: {"text":"a"}""" + "\n\n" +
                """data: {"text":"b"}""" + "\n\n" +
                "data: [DONE]\n\n" +
                """data: {"text":"never"}""" + "\n\n"
        val (resp, body) = sseResponse(payload)
        val iter = resp.events(mapper = chunkMapper(serde)).iterator()
        assertEquals(0, serde.decoded.size, "mapping must be lazy")
        assertEquals(Chunk("a"), iter.next())
        assertEquals(1, serde.decoded.size)
        assertEquals(Chunk("b"), iter.next())
        assertEquals(2, serde.decoded.size)
        assertFalse(iter.hasNext())
        assertEquals(2, serde.decoded.size, "post-Done events must not be decoded")
        assertEquals(1, body.closeCount.get())

        val (errResp, errBody) = sseResponse("data: boom\n\n")
        val typedErr = errResp.events<String> { error("decode failed") }
        assertFailsWith<IllegalStateException> { typedErr.iterator().next() }
        assertEquals(1, errBody.closeCount.get())
        typedErr.close()
        assertEquals(1, errBody.closeCount.get())

        val closeIo = IOException("close after io mapper fail")
        val (ioResp, ioBody) = sseResponse("data: boom\n\n", onClose = { throw closeIo })
        val ioMapped = ioResp.events<String> { throw IOException("mapper io boom") }
        val ex = assertFailsWith<TransportException> { ioMapped.iterator().next() }
        assertEquals("mapper io boom", ex.cause?.message)
        assertEquals(listOf<Throwable>(closeIo), ex.cause?.suppressed?.toList())
        assertEquals(1, ioBody.closeCount.get())
    }

    // --- lastEventId and retryDelay exact rules ----------------------------------------------

    @Test
    fun `lastEventId and retryDelay stay unchanged on events without id or retry, keep-alives included`() {
        val payload =
            "id: 10\nretry: 1500\ndata: first\n\n" +
                ":keep-alive\n\n" +
                "data: no-id-or-retry\n\n"
        val (resp, _) = sseResponse(payload)
        val stream = resp.events()
        val iter = stream.iterator()

        assertEquals("first", iter.next().joinedData)
        assertEquals("10", stream.lastEventId)
        assertEquals(Duration.ofMillis(1500), stream.retryDelay)

        assertEquals("keep-alive", iter.next().comment)
        assertEquals("10", stream.lastEventId)
        assertEquals(Duration.ofMillis(1500), stream.retryDelay)

        assertEquals("no-id-or-retry", iter.next().joinedData)
        assertEquals("10", stream.lastEventId)
        assertEquals(Duration.ofMillis(1500), stream.retryDelay)
        assertFalse(iter.hasNext())
        assertEquals("10", stream.lastEventId)
        assertEquals(Duration.ofMillis(1500), stream.retryDelay)
    }

    @Test
    fun `lastEventId and retryDelay update when mapper skips or ends on an event`() {
        val payload =
            "id: 1\nretry: 100\ndata: keep\n\n" +
                "id: 2\nretry: 200\ndata: skip\n\n" +
                "id: 3\nretry: 300\ndata: [DONE]\n\n" +
                "id: 4\nretry: 400\ndata: never\n\n"
        val (resp, _) = sseResponse(payload)
        val stream =
            resp.events { event ->
                when (event.joinedData) {
                    "skip" -> SseMapper.Result.Skip
                    "[DONE]" -> SseMapper.Result.Done
                    else -> SseMapper.Result.Value(event.joinedData)
                }
            }
        val iter = stream.iterator()

        assertEquals("keep", iter.next())
        assertEquals("1", stream.lastEventId)
        assertEquals(Duration.ofMillis(100), stream.retryDelay)

        // hasNext() skips id:2 and hits Done on id:3 — both are handled.
        assertFalse(iter.hasNext())
        assertEquals("3", stream.lastEventId)
        assertEquals(Duration.ofMillis(300), stream.retryDelay)

        // Verify Skip alone (followed by a Value that is NOT consumed via next()) updates to the skipped id,
        // NOT the staged Value's id!
        val payload2 =
            "id: 1\nretry: 100\ndata: keep\n\n" +
                "id: 2\nretry: 200\ndata: skip\n\n" +
                "id: 3\nretry: 300\ndata: staged-unconsumed\n\n"
        val (resp2, _) = sseResponse(payload2)
        val stream2 =
            resp2.events { event ->
                if (event.joinedData == "skip") SseMapper.Result.Skip else SseMapper.Result.Value(event.joinedData)
            }
        stream2.use { s ->
            val it2 = s.iterator()
            assertEquals("keep", it2.next())
            assertEquals("1", s.lastEventId)
            assertEquals(Duration.ofMillis(100), s.retryDelay)

            assertTrue(it2.hasNext())
            assertEquals("2", s.lastEventId, "Skip is handled, staged Value is not")
            assertEquals(Duration.ofMillis(200), s.retryDelay, "Skip updates retryDelay, staged Value does not")
        }
    }

    @Test
    fun `lastEventId and retryDelay do not move on parser buffering or hasNext lookahead with a mapper`() {
        val singleChunk =
            "id: 1\nretry: 100\ndata: one\n\n" +
                "id: 2\nretry: 200\ndata: two\n\n" +
                "id: 3\nretry: 300\ndata: three\n\n"
        val mappedCount = AtomicInteger(0)
        val (resp, _) = sseResponse(singleChunk)
        val stream =
            resp.events { event ->
                mappedCount.incrementAndGet()
                SseMapper.Result.Value(event.joinedData)
            }
        stream.use { s ->
            val iter = s.iterator()
            assertTrue(iter.hasNext())
            assertEquals(1, mappedCount.get(), "hasNext mapped event 1")
            assertNull(s.lastEventId, "hasNext must not advance lastEventId before next()")
            assertNull(s.retryDelay, "hasNext must not advance retryDelay before next()")

            assertEquals("one", iter.next())
            assertEquals("1", s.lastEventId)
            assertEquals(Duration.ofMillis(100), s.retryDelay)

            // Call hasNext() for event 2 (mapper runs on event 2 and parser holds event 3) then stop the loop.
            assertTrue(iter.hasNext())
            assertEquals(2, mappedCount.get(), "hasNext already mapped event 2")
            assertEquals("1", s.lastEventId, "hasNext and parser buffering must not move lastEventId past event 1")
            assertEquals(
                Duration.ofMillis(100),
                s.retryDelay,
                "hasNext and parser buffering must not move retryDelay past event 1",
            )
        }
        assertEquals("1", stream.lastEventId)
        assertEquals(Duration.ofMillis(100), stream.retryDelay)

        // Same invariant on unmapped stream.
        val (rawResp, _) = sseResponse(singleChunk)
        rawResp.events().use { s ->
            val iter = s.iterator()
            assertTrue(iter.hasNext())
            assertNull(s.lastEventId)
            assertNull(s.retryDelay)
            assertEquals("one", iter.next().joinedData)
            assertTrue(iter.hasNext())
            assertEquals("1", s.lastEventId)
            assertEquals(Duration.ofMillis(100), s.retryDelay)
        }
    }

    @Test
    fun `event cut off by end of input does not move lastEventId or retryDelay even under DISPATCH`() {
        val cutOffPayload = "id: 1\nretry: 100\ndata: full\n\nid: 2\nretry: 200\ndata: cut-off"
        val (rawResp, _) = sseResponse(cutOffPayload)
        val rawStream = rawResp.events(IncompleteEvent.DISPATCH)
        val rawEvents = rawStream.toList()
        assertEquals(listOf("full", "cut-off"), rawEvents.map { it.joinedData })
        assertEquals("1", rawStream.lastEventId)
        assertEquals(Duration.ofMillis(100), rawStream.retryDelay)

        val (mappedResp, _) = sseResponse(cutOffPayload)
        val mappedStream = mappedResp.events(IncompleteEvent.DISPATCH) { SseMapper.Result.Value(it.joinedData) }
        assertEquals(listOf("full", "cut-off"), mappedStream.toList())
        assertEquals("1", mappedStream.lastEventId)
        assertEquals(Duration.ofMillis(100), mappedStream.retryDelay)

        // Cut-off bare id/retry, Skip, and Done events must never move resume state.
        val bareCutOff = "id: 1\nretry: 100\ndata: full\n\nid: 99\nretry: 9999"
        val (bareResp, _) = sseResponse(bareCutOff)
        val bareStream = bareResp.events(IncompleteEvent.DISPATCH) { SseMapper.Result.Value(it.joinedData) }
        assertEquals(listOf("full"), bareStream.toList())
        assertEquals("1", bareStream.lastEventId)
        assertEquals(Duration.ofMillis(100), bareStream.retryDelay)

        val skipCutOff = "id: 1\nretry: 100\ndata: full\n\nid: 2\nretry: 200\ndata: skip"
        val (skipResp, _) = sseResponse(skipCutOff)
        val skipStream =
            skipResp.events(IncompleteEvent.DISPATCH) { event ->
                if (event.joinedData == "skip") SseMapper.Result.Skip else SseMapper.Result.Value(event.joinedData)
            }
        assertEquals(listOf("full"), skipStream.toList())
        assertEquals("1", skipStream.lastEventId)
        assertEquals(Duration.ofMillis(100), skipStream.retryDelay)

        val doneCutOff = "id: 1\nretry: 100\ndata: full\n\nid: 2\nretry: 200\ndata: [DONE]"
        val (doneResp, _) = sseResponse(doneCutOff)
        val doneStream =
            doneResp.events(IncompleteEvent.DISPATCH) { event ->
                if (event.joinedData == "[DONE]") SseMapper.Result.Done else SseMapper.Result.Value(event.joinedData)
            }
        assertEquals(listOf("full"), doneStream.toList())
        assertEquals("1", doneStream.lastEventId)
        assertEquals(Duration.ofMillis(100), doneStream.retryDelay)
    }

    @Test
    fun `empty id clears lastEventId to null while retryDelay stays unchanged`() {
        val payload = "id: 1\nretry: 500\ndata: a\n\nid:\ndata: b\n\n"
        val (resp, _) = sseResponse(payload)
        val stream = resp.events()
        val iter = stream.iterator()
        assertEquals("a", iter.next().joinedData)
        assertEquals("1", stream.lastEventId)
        assertEquals(Duration.ofMillis(500), stream.retryDelay)

        assertEquals("b", iter.next().joinedData)
        assertNull(stream.lastEventId, "empty id: must clear lastEventId to null")
        assertEquals(Duration.ofMillis(500), stream.retryDelay)
    }

    @Test
    fun `second stream opened with Last-Event-ID retains it when ending before any id`() {
        val secondReq = baseRequest(lastEventId = "cursor-42")
        val (resp, _) = sseResponse("data: no-id\n\n", request = secondReq)
        val stream = resp.events()
        assertEquals("cursor-42", stream.lastEventId)
        assertEquals(listOf("no-id"), stream.toList().map { it.joinedData })
        assertEquals("cursor-42", stream.lastEventId)

        // A second stream that fails before any id also keeps the initial header value.
        val (failResp, _) = responseWithSource(failingSourceAfter(":ping\n\n"), request = secondReq)
        val failStream = failResp.events()
        assertFailsWith<TransportException> { failStream.toList() }
        assertEquals("cursor-42", failStream.lastEventId)

        // An empty id: on the second stream still clears it to null.
        val (clearResp, _) = sseResponse("id:\ndata: reset\n\n", request = secondReq)
        val clearStream = clearResp.events()
        assertEquals(listOf("reset"), clearStream.toList().map { it.joinedData })
        assertNull(clearStream.lastEventId)

        // An empty Last-Event-ID header on the request initializes lastEventId to null.
        val (emptyHdrResp, _) = sseResponse("data: hi\n\n", request = baseRequest(lastEventId = ""))
        emptyHdrResp.events().use { emptyHdrStream ->
            assertNull(emptyHdrStream.lastEventId)
        }
    }

    @Test
    fun `mapper throwing InterruptedIOException on an interrupted thread surfaces CallCancelledException`() {
        val (resp, body) = sseResponse("data: boom\n\n")
        val stream =
            resp.events<String> {
                Thread.currentThread().interrupt()
                throw InterruptedIOException("mapper interrupted")
            }
        try {
            val thrown = assertFailsWith<CallCancelledException> { stream.iterator().next() }
            assertTrue(thrown.cause is InterruptedIOException)
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must be preserved")
        } finally {
            Thread.interrupted()
        }
        assertEquals(1, body.closeCount.get())
    }

    @Test
    fun `body source IOException while opening events converts to TransportException and closes response`() {
        val openIo = IOException("source open failed")
        val body = CountingBody({ throw openIo })
        val response =
            Response.builder()
                .request(baseRequest())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .setHeader("Content-Type", "text/event-stream")
                .body(body)
                .build()
        val thrown = assertFailsWith<TransportException> { response.events() }
        assertSame(openIo, thrown.cause)
        assertEquals(1, body.closeCount.get())
    }

    @Test
    fun `bad Content-Type suppresses close IOException and promotes close VirtualMachineError`() {
        val closeIo = IOException("close io on bad content-type")
        val (ioResp, ioBody) = sseResponse("{}", contentType = "application/json", onClose = { throw closeIo })
        val deser = assertFailsWith<DeserializationException> { ioResp.events() }
        assertEquals(listOf<Throwable>(closeIo), deser.suppressed.toList())
        assertEquals(1, ioBody.closeCount.get())

        val closeOom = OutOfMemoryError("close oom on bad content-type")
        val (oomResp, oomBody) = sseResponse("{}", contentType = "application/json", onClose = { throw closeOom })
        val promoted = assertFailsWith<OutOfMemoryError> { oomResp.events() }
        assertSame(closeOom, promoted)
        assertTrue(promoted.suppressed.any { it is DeserializationException })
        assertEquals(1, oomBody.closeCount.get())
    }

    // --- Read failures, close failures, cross-thread close -> CallCancelledException ---------

    @Test
    fun `mid-stream failure converts to TransportException and releases response`() {
        val (resp1, body1) = responseWithSource(failingSourceAfter("data: good\n\n"))
        val stream = resp1.events()
        val iter = stream.iterator()
        assertEquals(listOf("good"), iter.next().data)
        val thrown = assertFailsWith<TransportException> { iter.hasNext() }
        assertEquals("simulated connection drop", thrown.cause?.message)
        assertEquals(1, body1.closeCount.get())
        stream.close()
        assertEquals(1, body1.closeCount.get())

        val (resp2, body2) = responseWithSource(failingSourceAfter("data: good\n\n"))
        assertFailsWith<TransportException> { resp2.events().toList() }
        assertEquals(1, body2.closeCount.get())
    }

    @Test
    fun `explicit close failure surfaces as TransportException`() {
        val (explicitResp, _) = sseResponse("data: a\n\n", onClose = { throw IOException("release failed") })
        val explicitStream = explicitResp.events()
        val explicitThrown = assertFailsWith<TransportException> { explicitStream.close() }
        assertEquals("release failed", explicitThrown.cause?.message)
    }

    @Test
    fun `clean EOS and Done close failures keep delivered events and log WARN`() {
        val fakeSlf4j = RecordingSlf4jLogger("test.sse")
        val (eosResp, _) = sseResponse("data: a\n\n", onClose = { throw IOException("eos release failed") })
        val eosStream =
            EventStream.create<ServerSentEvent>(
                response = eosResp,
                reader = ServerSentEventReader(eosResp.body.source()),
                mapper = null,
                logger = ClientLogger.forTesting(fakeSlf4j),
            )
        val events = eosStream.toList()
        assertEquals(listOf("a"), events.single().data)
        val warning = fakeSlf4j.records.single { it.level == Level.WARN }
        assertEquals("sse.close.failed", warning.keyValues.single { it.key == "event" }.value)
        assertTrue(warning.cause is IOException)

        val (doneResp, _) =
            sseResponse("data: a\n\ndata: [DONE]\n\n", onClose = { throw IOException("done release failed") })
        val doneEvents =
            doneResp.events { event ->
                if (event.joinedData == "[DONE]") SseMapper.Result.Done else SseMapper.Result.Value(event.joinedData)
            }.toList()
        assertEquals(listOf("a"), doneEvents)
    }

    @Test
    fun `close from another thread during blocked read aborts exchange and gives CallCancelledException`() {
        val readStarted = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val inRead = AtomicBoolean(false)
        val closedDuringRead = AtomicBoolean(false)
        val closeCount = AtomicInteger(0)
        val body =
            object : ResponseBody() {
                override fun mediaType() = null

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource =
                    object : BufferedSource by Io.provider.buffer() {
                        override fun read(
                            sink: Buffer,
                            byteCount: Long,
                        ): Long {
                            inRead.set(true)
                            readStarted.countDown()
                            try {
                                assertTrue(aborted.await(10, TimeUnit.SECONDS), "abort handle must fire promptly")
                                throw IOException("aborted during read")
                            } finally {
                                inRead.set(false)
                            }
                        }
                    }

                override fun close() {
                    if (inRead.get()) {
                        closedDuringRead.set(true)
                    }
                    closeCount.incrementAndGet()
                }
            }
        val response =
            Response.builder()
                .request(baseRequest())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(body)
                .build()
        response.abortHandle = Runnable { aborted.countDown() }
        val stream = response.events()
        val iter = stream.iterator()
        val failure = AtomicReference<Throwable?>()
        val readerThread = Thread { runCatching { iter.hasNext() }.onFailure { failure.set(it) } }
        readerThread.start()
        try {
            assertTrue(readStarted.await(10, TimeUnit.SECONDS), "reader must enter blocked read")
            stream.close()
            readerThread.join(TimeUnit.SECONDS.toMillis(10))
            assertFalse(readerThread.isAlive, "reader thread must exit promptly after abort")
            assertFalse(closedDuringRead.get(), "closing thread must not close body while reader is in read()")
            val thrown = assertNotNull(failure.get())
            assertTrue(thrown is CallCancelledException, "expected CallCancelledException, got $thrown")
            assertTrue(thrown.cause is IOException)
            assertEquals(1, closeCount.get())
        } finally {
            aborted.countDown()
            readerThread.interrupt()
            readerThread.join(TimeUnit.SECONDS.toMillis(5))
        }
    }

    @Test
    fun `close during blocked read aborts rebuilt response and gives CallCancelledException`() {
        val readStarted = CountDownLatch(1)
        val aborted = CountDownLatch(1)
        val closeCount = AtomicInteger(0)
        val response = blockedResponse(readStarted, aborted, closeCount)
        response.abortHandle = Runnable { aborted.countDown() }
        val stream = response.newBuilder().addHeader("X-Copy", "1").build().events()
        val iter = stream.iterator()
        val failure = AtomicReference<Throwable?>()
        val readerThread = Thread { runCatching { iter.hasNext() }.onFailure { failure.set(it) } }
        readerThread.start()
        try {
            assertTrue(readStarted.await(10, TimeUnit.SECONDS))
            stream.close()
            assertEquals(0L, aborted.count, "close must abort the exchange on a rebuilt response")
            readerThread.join(TimeUnit.SECONDS.toMillis(10))
            assertFalse(readerThread.isAlive)
            assertTrue(failure.get() is CallCancelledException, "expected CallCancelledException, got ${failure.get()}")
            assertEquals(1, closeCount.get())
        } finally {
            aborted.countDown()
            readerThread.interrupt()
            readerThread.join(TimeUnit.SECONDS.toMillis(5))
        }
    }

    @Test
    fun `close on a response without abort handle waits for read return and gives CallCancelledException`() {
        val readStarted = CountDownLatch(1)
        val unblockRead = CountDownLatch(1)
        val closeCount = AtomicInteger(0)
        val response = blockedResponse(readStarted, unblockRead, closeCount)
        val stream = response.events()
        val iter = stream.iterator()
        val failure = AtomicReference<Throwable?>()
        val readerThread = Thread { runCatching { iter.hasNext() }.onFailure { failure.set(it) } }
        readerThread.start()
        try {
            assertTrue(readStarted.await(10, TimeUnit.SECONDS))
            stream.close()
            assertEquals(0, closeCount.get(), "close must leave response to reader while read is in flight")
            unblockRead.countDown()
            readerThread.join(TimeUnit.SECONDS.toMillis(10))
            assertFalse(readerThread.isAlive)
            assertTrue(failure.get() is CallCancelledException, "expected CallCancelledException, got ${failure.get()}")
            assertEquals(1, closeCount.get())
        } finally {
            unblockRead.countDown()
            readerThread.interrupt()
            readerThread.join(TimeUnit.SECONDS.toMillis(5))
        }
    }

    @Test
    fun `iterating EventStream on an interrupted thread stops with CallCancelledException and closes response`() {
        val (resp, body) = sseResponse("data: a\n\ndata: b\n\n")
        val iterator = resp.events().iterator()
        assertEquals(listOf("a"), iterator.next().data)
        try {
            Thread.currentThread().interrupt()
            val thrown = assertFailsWith<CallCancelledException> { iterator.hasNext() }
            assertTrue(thrown.cause is InterruptedIOException)
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must be preserved")
        } finally {
            Thread.interrupted()
        }
        assertEquals(1, body.closeCount.get())
    }

    @Test
    fun `SseMapper companion helpers return the expected Result variants`() {
        val value = SseMapper.value(Chunk("v"))
        assertTrue(value is SseMapper.Result.Value)
        assertEquals(Chunk("v"), value.value)
        val skipped: SseMapper.Result<Chunk> = SseMapper.skip()
        val done: SseMapper.Result<Chunk> = SseMapper.done()
        assertSame(SseMapper.Result.Skip, skipped)
        assertSame(SseMapper.Result.Done, done)
    }

    @Test
    fun `ServerSentEventReader checks interrupts on comment-only streams and parses large multi-chunk events`() {
        val reads = AtomicInteger(0)
        val commentOnlySource =
            object : BufferedSource by Io.provider.buffer() {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (reads.incrementAndGet() == 2) {
                        Thread.currentThread().interrupt()
                    }
                    val comment = ": keepalive\n"
                    sink.writeUtf8(comment)
                    return comment.length.toLong()
                }
            }
        val reader = ServerSentEventReader(commentOnlySource)
        try {
            assertFailsWith<InterruptedIOException> { reader.next() }
            assertTrue(Thread.currentThread().isInterrupted)
            assertEquals(2, reads.get())
        } finally {
            Thread.interrupted()
        }

        val largeData = "a".repeat(20_000)
        val largeReader = ServerSentEventReader(source("event: big\ndata: $largeData\n\ndata: tail\n\n"))
        val first = largeReader.next()
        val second = largeReader.next()
        assertEquals("big", first?.type)
        assertEquals(listOf(largeData), first?.data)
        assertEquals(listOf("tail"), second?.data)
        assertNull(largeReader.next())
    }

    private fun blockedResponse(
        readStarted: CountDownLatch,
        unblock: CountDownLatch,
        closeCount: AtomicInteger,
    ): Response {
        val blockingSource =
            object : BufferedSource by Io.provider.buffer() {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    readStarted.countDown()
                    unblock.await(10, TimeUnit.SECONDS)
                    throw IOException("aborted during read")
                }
            }
        val body =
            object : ResponseBody() {
                override fun mediaType() = null

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource = blockingSource

                override fun close() {
                    closeCount.incrementAndGet()
                }
            }
        return Response.builder()
            .request(baseRequest())
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .body(body)
            .build()
    }
}
