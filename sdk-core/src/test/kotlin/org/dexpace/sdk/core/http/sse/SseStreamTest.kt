/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.FakeSlf4jLogger
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.event.Level
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SseStreamTest {
    @BeforeTest
    fun installProvider() {
        Io.installProvider(OkioIoProvider)
    }

    private fun source(text: String): BufferedSource = Io.provider.source(text.toByteArray(Charsets.UTF_8))

    /**
     * A source that replays [text] and then throws on the next read, standing in for a transport
     * whose connection drops mid-stream.
     */
    private fun failingSourceAfter(text: String): BufferedSource {
        val backing = Io.provider.buffer().also { it.write(text.toByteArray(Charsets.UTF_8)) }
        return object : BufferedSource by backing {
            override fun read(
                sink: org.dexpace.sdk.core.io.Buffer,
                byteCount: Long,
            ): Long {
                if (backing.size == 0L) {
                    throw IOException("simulated connection drop")
                }
                return backing.read(sink, byteCount)
            }
        }
    }

    /** Records how many times close() ran, standing in for a Response/body. */
    private class CountingCloseable : Closeable {
        val closeCount = AtomicInteger(0)

        override fun close() {
            closeCount.incrementAndGet()
        }

        val isClosed: Boolean get() = closeCount.get() > 0
    }

    @Test
    fun `full iteration yields all events and auto-closes the resource`() {
        val resource = CountingCloseable()
        val stream = SseStream.from(source("data: a\n\ndata: b\n\n"), resource)

        val events = stream.toList()

        assertEquals(2, events.size)
        assertEquals(listOf("a"), events[0].data)
        assertEquals(listOf("b"), events[1].data)
        // Clean end-of-stream closes the resource exactly once without an explicit close().
        assertEquals(1, resource.closeCount.get())
    }

    @Test
    fun `explicit close propagates to the resource`() {
        val resource = CountingCloseable()
        val stream = SseStream.from(source("data: a\n\n"), resource)

        assertFalse(resource.isClosed)
        stream.close()
        assertTrue(resource.isClosed)
    }

    @Test
    fun `use block closes the resource even on partial consume`() {
        val resource = CountingCloseable()
        val first =
            SseStream.from(source("data: a\n\ndata: b\n\ndata: c\n\n"), resource).use { stream ->
                // Pull only the first event, then leave the use block — the rest are abandoned.
                stream.iterator().next()
            }

        assertEquals(listOf("a"), first.data)
        // Partial consume must not strand the resource: use{} closed it.
        assertEquals(1, resource.closeCount.get())
    }

    @Test
    fun `close is idempotent`() {
        val resource = CountingCloseable()
        val stream = SseStream.from(source("data: a\n\n"), resource)

        stream.close()
        stream.close()
        stream.close()

        assertEquals(1, resource.closeCount.get())
    }

    @Test
    fun `iterator may only be taken once`() {
        val stream = SseStream.from(source("data: a\n\n"), CountingCloseable())

        stream.iterator()
        assertFailsWith<IllegalStateException> { stream.iterator() }
    }

    @Test
    fun `iterator on a closed stream throws`() {
        val stream = SseStream.from(source("data: a\n\n"), CountingCloseable())
        stream.close()

        assertFailsWith<IllegalStateException> { stream.iterator() }
    }

    @Test
    fun `out-of-band close ends an in-flight iteration cleanly`() {
        val resource = CountingCloseable()
        val stream = SseStream.from(source("data: a\n\ndata: b\n\ndata: c\n\n"), resource)
        val iter = stream.iterator()

        // Consume the first event, then close mid-iteration (e.g. cancellation).
        assertTrue(iter.hasNext())
        assertEquals(listOf("a"), iter.next().data)
        stream.close()

        // The next pull observes the closed state and terminates without error.
        assertFalse(iter.hasNext())
        assertEquals(1, resource.closeCount.get())
    }

    @Test
    fun `mid-stream reader failure propagates and releases the resource`() {
        val resource = CountingCloseable()
        val stream = SseStream.from(failingSourceAfter("data: good\n\n"), resource)
        val iter = stream.iterator()

        assertEquals(listOf("good"), iter.next().data)
        // The mid-stream drop surfaces on the next pull...
        assertFailsWith<IOException> { iter.hasNext() }
        // ...and releases the response on the way out, so a consumer iterating without use{}
        // never strands the connection.
        assertEquals(1, resource.closeCount.get())
        // close() remains a safe, idempotent no-op after the automatic release.
        stream.close()
        assertEquals(1, resource.closeCount.get())
    }

    @Test
    fun `toList propagates a mid-stream failure but still releases the resource`() {
        val resource = CountingCloseable()
        val stream = SseStream.from(failingSourceAfter("data: good\n\n"), resource)

        // A bare terminal operation (no use{}) still releases the response on a mid-stream drop.
        assertFailsWith<IOException> { stream.toList() }
        assertEquals(1, resource.closeCount.get())
    }

    @Test
    fun `a resource close failure on clean end-of-stream does not discard already-read events`() {
        val stream =
            SseStream.from(source("data: a\n\ndata: b\n\n"), Closeable { throw IOException("release failed") })

        // Every event was read successfully; a failure to release the connection on the terminal
        // pull must not turn that into a thrown result and lose the collected events.
        val events = stream.toList()

        assertEquals(2, events.size)
        assertEquals(listOf("a"), events[0].data)
        assertEquals(listOf("b"), events[1].data)
    }

    @Test
    fun `explicit close surfaces a resource close failure`() {
        val stream = SseStream.from(source("data: a\n\n"), Closeable { throw IOException("release failed") })

        // Unlike automatic end-of-stream cleanup, an explicit close() is the caller asking to
        // release, so a release failure is propagated to them.
        assertFailsWith<IOException> { stream.close() }
    }

    @Test
    fun `a close failure during end-of-stream cleanup is logged at warning`() {
        val fakeSlf4j = FakeSlf4jLogger("test.sse")
        val stream =
            SseStream.fromReader(
                ServerSentEventReader(source("data: a\n\n")),
                Closeable { throw IOException("release failed") },
                ClientLogger.forTesting(fakeSlf4j),
            )

        val events = stream.toList()

        // Iteration still completes with the delivered events...
        assertEquals(listOf("a"), events.single().data)
        // ...and the otherwise-dropped close failure is surfaced as a WARN rather than vanishing.
        val warning = fakeSlf4j.records.single { it.level == Level.WARN }
        assertEquals("sse.close.failed", warning.keyValues.single { it.key == "event" }.value)
        assertTrue(warning.cause is IOException)
    }

    @Test
    fun `close during a blocked read fires response abort handle and leaves close to reader`() {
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
                            sink: org.dexpace.sdk.core.io.Buffer,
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
                .request(Request.builder().method(Method.GET).url("https://example.test/stream").build())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(body)
                .build()
        response.abortHandle = Runnable { aborted.countDown() }
        val stream = response.sseStream()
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
            assertTrue(failure.get() is IOException, "expected IOException, got ${failure.get()}")
            assertEquals(1, closeCount.get())
        } finally {
            aborted.countDown()
            readerThread.interrupt()
            readerThread.join(TimeUnit.SECONDS.toMillis(5))
        }
    }

    @Test
    fun `close during a blocked read aborts the exchange of a body or a rebuilt response`() {
        val openers =
            mapOf<String, (Response) -> SseStream>(
                "body" to { SseStream.from(checkNotNull(it.body).source(), checkNotNull(it.body)) },
                "rebuilt response" to { it.newBuilder().addHeader("X-Copy", "1").build().sseStream() },
                "rebuilt response's body" to { response ->
                    val copy = response.newBuilder().build()
                    SseStream.from(checkNotNull(copy.body).source(), checkNotNull(copy.body))
                },
            )
        for ((name, open) in openers) {
            val readStarted = CountDownLatch(1)
            val aborted = CountDownLatch(1)
            val closeCount = AtomicInteger(0)
            val response = blockedResponse(readStarted, aborted, closeCount)
            response.abortHandle = Runnable { aborted.countDown() }
            val stream = open(response)
            val iter = stream.iterator()
            val failure = AtomicReference<Throwable?>()
            val readerThread = Thread { runCatching { iter.hasNext() }.onFailure { failure.set(it) } }
            readerThread.start()
            try {
                assertTrue(readStarted.await(10, TimeUnit.SECONDS), name)
                stream.close()
                assertEquals(0L, aborted.count, "$name: close must abort the exchange the reader waits on")
                readerThread.join(TimeUnit.SECONDS.toMillis(10))
                assertFalse(readerThread.isAlive, "$name: reader thread must exit promptly")
                assertTrue(failure.get() is IOException, "$name: expected IOException, got ${failure.get()}")
                assertEquals(1, closeCount.get(), name)
            } finally {
                aborted.countDown()
                readerThread.interrupt()
                readerThread.join(TimeUnit.SECONDS.toMillis(5))
            }
        }
    }

    /** A response whose body's one read blocks until [aborted]. */
    private fun blockedResponse(
        readStarted: CountDownLatch,
        aborted: CountDownLatch,
        closeCount: AtomicInteger,
    ): Response {
        val source =
            object : BufferedSource by Io.provider.buffer() {
                override fun read(
                    sink: org.dexpace.sdk.core.io.Buffer,
                    byteCount: Long,
                ): Long {
                    readStarted.countDown()
                    aborted.await(10, TimeUnit.SECONDS)
                    throw IOException("aborted during read")
                }
            }
        val body =
            object : ResponseBody() {
                override fun mediaType() = null

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource = source

                override fun close() {
                    closeCount.incrementAndGet()
                }
            }
        return Response.builder()
            .request(Request.builder().method(Method.GET).url("https://example.test/stream").build())
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .body(body)
            .build()
    }

    @Test
    fun `close on a resource with no abort handle waits for read return before releasing`() {
        val readStarted = CountDownLatch(1)
        val unblockRead = CountDownLatch(1)
        val closeCount = AtomicInteger(0)
        val inRead = AtomicBoolean(false)
        val closedDuringRead = AtomicBoolean(false)
        val resource =
            Closeable {
                if (inRead.get()) {
                    closedDuringRead.set(true)
                }
                closeCount.incrementAndGet()
            }
        val blockingSource =
            object : BufferedSource by Io.provider.buffer() {
                override fun read(
                    sink: org.dexpace.sdk.core.io.Buffer,
                    byteCount: Long,
                ): Long {
                    inRead.set(true)
                    readStarted.countDown()
                    try {
                        assertTrue(unblockRead.await(10, TimeUnit.SECONDS), "test must unblock reader")
                        throw IOException("source ended")
                    } finally {
                        inRead.set(false)
                    }
                }
            }
        val stream = SseStream.from(blockingSource, resource)
        val iter = stream.iterator()
        val failure = AtomicReference<Throwable?>()
        val readerThread = Thread { runCatching { iter.hasNext() }.onFailure { failure.set(it) } }
        readerThread.start()
        try {
            assertTrue(readStarted.await(10, TimeUnit.SECONDS), "reader must enter blocked read")
            stream.close()
            assertEquals(0, closeCount.get(), "close must leave resource to reader while read is in flight")
            unblockRead.countDown()
            readerThread.join(TimeUnit.SECONDS.toMillis(10))
            assertFalse(readerThread.isAlive, "reader thread must exit promptly after unblock")

            assertFalse(closedDuringRead.get())
            assertTrue(failure.get() is IOException, "expected IOException, got ${failure.get()}")
            assertEquals(1, closeCount.get())
        } finally {
            unblockRead.countDown()
            readerThread.interrupt()
            readerThread.join(TimeUnit.SECONDS.toMillis(5))
        }
    }

    @Test
    fun `Response sseStream binds the stream to the response body lifecycle`() {
        val closed = AtomicInteger(0)
        val backing = source("data: a\n\ndata: b\n\n")
        val body =
            object : ResponseBody() {
                override fun mediaType() = null

                override fun contentLength(): Long = -1L

                override fun source(): BufferedSource = backing

                override fun close() {
                    closed.incrementAndGet()
                    backing.close()
                }
            }
        val response =
            Response.builder()
                .request(Request.builder().method(Method.GET).url("https://example.test/stream").build())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(body)
                .build()

        val events = response.sseStream().use { it.toList() }

        assertEquals(2, events.size)
        // Closing the SSE stream closed the response body.
        assertEquals(1, closed.get())
    }

    @Test
    fun `Response sseStream throws when the response has no body`() {
        val response =
            Response.builder()
                .request(Request.builder().method(Method.GET).url("https://example.test/stream").build())
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .build()

        assertFailsWith<IllegalStateException> { response.sseStream() }
    }

    @Test
    fun `fromReader binds an existing reader to a resource`() {
        val resource = CountingCloseable()
        val reader = ServerSentEventReader(source("data: x\n\n"))
        val stream = SseStream.fromReader(reader, resource)

        val events = stream.toList()
        assertEquals(listOf("x"), events.single().data)
        assertEquals(1, resource.closeCount.get())
    }

    @Test
    fun `ServerSentEventReader checks interrupts inside read loop on comment-only streams`() {
        val reads = AtomicInteger(0)
        val commentOnlySource =
            object : BufferedSource by Io.provider.buffer() {
                override fun read(
                    sink: org.dexpace.sdk.core.io.Buffer,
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
            assertFailsWith<java.io.InterruptedIOException> { reader.next() }
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain preserved")
            assertEquals(2, reads.get(), "reader must stop immediately after interrupt without reading another chunk")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `ServerSentEventReader parses multi-chunk streams larger than scratch buffer cleanly`() {
        val largeData = "a".repeat(20_000)
        val payload = "event: big\ndata: $largeData\n\ndata: tail\n\n"
        val reader = ServerSentEventReader(source(payload))

        val first = reader.next()
        val second = reader.next()
        val end = reader.next()

        assertEquals("big", first?.event)
        assertEquals(listOf(largeData), first?.data)
        assertEquals(listOf("tail"), second?.data)
        assertEquals(null, end)
    }
}
