/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.sse.EventStream
import org.dexpace.sdk.core.http.sse.events
import org.dexpace.sdk.core.instrumentation.LeakTesting.assertOnlyControlReported
import org.dexpace.sdk.core.instrumentation.LeakTesting.awaitUntil
import org.dexpace.sdk.core.instrumentation.LeakTesting.keepAlive
import org.dexpace.sdk.core.instrumentation.LeakTesting.leakWarnings
import org.dexpace.sdk.core.instrumentation.LeakTesting.recordingSettings
import org.dexpace.sdk.core.instrumentation.LeakTesting.requestFullCollection
import org.dexpace.sdk.core.instrumentation.LeakTesting.settle
import org.dexpace.sdk.core.instrumentation.LeakTesting.trackerOf
import org.dexpace.sdk.core.instrumentation.LeakTesting.withLeakDetection
import org.dexpace.sdk.core.instrumentation.LeakTesting.withLeakSystemProperties
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * End-to-end wiring of the leak detector into [ResponseBody.create] and [EventStream]. Each test
 * enables detection process-wide through the internal settings seam. It creates resources only
 * on the test thread inside that window, so every tracked resource reports to this test's fake
 * logger, and it counts only the resources registered under its own settings.
 *
 * A "no WARN" claim is checked two ways: deterministically, by asserting that closing deregistered
 * the resource; and through the collector, by letting the closed resource be collected and then
 * proving with an unclosed control body that reports were flowing meanwhile.
 */
class LeakDetectionEndToEndTest {
    @Test
    fun `an unclosed ResponseBody that is dropped produces exactly one WARN`() {
        val (fake, settings) = recordingSettings()

        withLeakDetection(settings) { createBody(close = false) }

        awaitUntil("the ResponseBody leak report") { leakWarnings(fake).isNotEmpty() }
        // Give a second report, were there one, time to land before counting.
        settle()
        assertEquals(listOf<Any?>("ResponseBody"), leakWarnings(fake).map(LeakTesting::resourceOf))
        // Deregistered by the reaper, so no second report can follow.
        assertEquals(0, LeakDetector.liveCount(settings))
    }

    @Test
    fun `a closed ResponseBody produces no WARN`() {
        val (fake, settings) = recordingSettings()

        val closed = withLeakDetection(settings) { createBody(close = true) }
        assertEquals(0, LeakDetector.liveCount(settings), "close() must deregister the body")

        assertOnlyControlReported(fake, settings, listOf(closed)) { dropUnclosedBody(settings) }
    }

    @Test
    fun `a ResponseBody whose source fails to close is still deregistered`() {
        val (fake, settings) = recordingSettings()

        val closed =
            withLeakDetection(settings) {
                val failingClose =
                    object : BufferedSource by Io.provider.source("payload".toByteArray()) {
                        override fun close(): Unit = throw IOException("close failed")
                    }
                val body = ResponseBody.create(failingClose)
                assertFailsWith<IOException> { body.close() }
                WeakReference(body)
            }
        // The body deregisters before it releases its source, so a failing release is not a leak.
        assertEquals(0, LeakDetector.liveCount(settings))

        assertOnlyControlReported(fake, settings, listOf(closed)) { dropUnclosedBody(settings) }
    }

    @Test
    fun `bodies and streams created while detection is disabled are not tracked`() {
        withLeakDetection(null) {
            val body = ResponseBody.create(Io.provider.source(PAYLOAD))
            val stream = sseResponse(body).events()
            assertNull(trackerOf(body))
            assertNull(trackerOf(stream))
            stream.close()
        }
        // Control: the same probe does see a tracker while detection is enabled.
        val (_, settings) = recordingSettings()
        withLeakDetection(settings) {
            ResponseBody.create(Io.provider.source(PAYLOAD)).use { assertNotNull(trackerOf(it)) }
        }
        assertEquals(0, LeakDetector.liveCount(settings))
    }

    @Test
    fun `enabling detection in the configuration after the first body has no effect`() {
        // The detector has already resolved its settings; enablement is read once, then never again.
        withLeakDetection(null) {
            withLeakSystemProperties("dexpace.leak.detection" to "true") {
                ResponseBody.create(Io.provider.source(PAYLOAD)).use { body ->
                    assertNull(trackerOf(body), "a configuration change after initialisation must not enable tracking")
                }
            }
        }
    }

    @Test
    fun `the detector reports a leaked body without closing what it wraps`() {
        val (fake, settings) = recordingSettings()
        val streamClosed = AtomicBoolean(false)
        val stream =
            object : InputStream() {
                override fun read(): Int = -1

                override fun close() {
                    streamClosed.set(true)
                }
            }

        // Only the body is dropped: this test keeps the stream it wraps.
        withLeakDetection(settings) { dropBodyOver(stream) }

        awaitUntil("the ResponseBody leak report") { leakWarnings(fake).isNotEmpty() }
        settle()
        assertEquals(listOf<Any?>("ResponseBody"), leakWarnings(fake).map(LeakTesting::resourceOf))
        assertFalse(streamClosed.get(), "the detector is log-only: it must never close a leaked resource")
        keepAlive(stream)
    }

    @Test
    fun `a closed body the collector moved to the old generation while in use is still collected`() {
        val (fake, settings) = recordingSettings()

        val closed =
            withLeakDetection(settings) {
                val body = ResponseBody.create(Io.provider.source(PAYLOAD), null, PAYLOAD.size.toLong())
                requestFullCollection() // Promotes what is still reachable.
                body.close()
                WeakReference(body)
            }

        assertOnlyControlReported(fake, settings, listOf(closed)) { dropUnclosedBody(settings) }
    }

    // --- Logging body observation over a tracked body --------------------------------------

    @Test
    fun `a body observed by Logging and read to end releases its tracked delegate`() {
        val (fake, settings) = recordingSettings()

        val delegate =
            withLeakDetection(settings) {
                val body = ResponseBody.create(Io.provider.source(PAYLOAD), null, PAYLOAD.size.toLong())
                val pipeline = loggingPipelineFor(body)
                val response = pipeline.send(leakRequest())
                assertContentEquals(PAYLOAD, assertNotNull(response.body).source().readByteArray())
                response.close()
                WeakReference(body)
            }
        assertEquals(0, LeakDetector.liveCount(settings), "reading to end and closing must deregister the body")

        assertOnlyControlReported(fake, settings, listOf(delegate)) { dropUnclosedBody(settings) }
    }

    @Test
    fun `a body observed by Logging whose read fails releases its tracked delegate`() {
        val (fake, settings) = recordingSettings()

        val delegate =
            withLeakDetection(settings) {
                val failing =
                    object : InputStream() {
                        override fun read(): Int = throw IOException("connection reset")
                    }
                val body = ResponseBody.create(Io.provider.source(failing))
                val pipeline = loggingPipelineFor(body)
                pipeline.send(leakRequest()).use { response ->
                    assertFailsWith<IOException> { assertNotNull(response.body).source().readByteArray() }
                }
                WeakReference(body)
            }
        assertEquals(0, LeakDetector.liveCount(settings), "a failed read must release the body through its close")

        assertOnlyControlReported(fake, settings, listOf(delegate)) { dropUnclosedBody(settings) }
    }

    @Test
    fun `a body observed by Logging closed mid-read releases its tracked delegate`() {
        val (fake, settings) = recordingSettings()

        val delegate =
            withLeakDetection(settings) {
                val large = ByteArray(PREVIEW_BYTES * 4) { 'x'.code.toByte() }
                val body = ResponseBody.create(Io.provider.source(large), null, large.size.toLong())
                val pipeline = loggingPipelineFor(body)
                val response = pipeline.send(leakRequest())
                val prefix = assertNotNull(response.body).source().readByteArray(16L)
                assertEquals(16, prefix.size)
                assertEquals(1, LeakDetector.liveCount(settings), "a half-read observed body stays open until closed")
                response.close()
                WeakReference(body)
            }
        assertEquals(0, LeakDetector.liveCount(settings))

        assertOnlyControlReported(fake, settings, listOf(delegate)) { dropUnclosedBody(settings) }
    }

    @Test
    fun `a response logged at BODY_AND_HEADERS and then closed produces no WARN`() {
        val (fake, settings) = recordingSettings()

        val delegate =
            withLeakDetection(settings) {
                val textPlain = MediaType.parse("text/plain")
                val body = ResponseBody.create(Io.provider.source(PAYLOAD), textPlain, PAYLOAD.size.toLong())
                val pipeline = loggingPipelineFor(body)
                pipeline.send(leakRequest()).use { response ->
                    assertContentEquals(PAYLOAD, assertNotNull(response.body).source().readByteArray())
                }
                WeakReference(body)
            }
        assertEquals(0, LeakDetector.liveCount(settings), "closing the logged response must deregister its body")

        assertOnlyControlReported(fake, settings, listOf(delegate)) { dropUnclosedBody(settings) }
    }

    private fun loggingPipelineFor(body: ResponseBody): HttpPipeline {
        val transport =
            FakeHttpTransport().respond { request, _ ->
                Response.builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .body(body)
                    .build()
            }
        val logging =
            Logging.builder()
                .level(HttpLogLevel.BODY_AND_HEADERS)
                .bodyPreviewMaxBytes(PREVIEW_BYTES)
                .build()
        return HttpPipeline.builder(transport).install(logging).build()
    }

    private fun leakRequest(): Request =
        Request.builder().method(Method.GET).url("https://api.example.com/leak").build()

    // --- EventStream ----------------------------------------------------------------------

    @Test
    fun `an EventStream dropped without close is reported along with its body`() {
        val (fake, settings) = recordingSettings()

        withLeakDetection(settings) { openStream(consume = false) }

        awaitUntil("both leak reports") { leakWarnings(fake).size >= 2 }
        settle()
        assertEquals(
            setOf<Any?>("EventStream", "ResponseBody"),
            leakWarnings(fake).map(LeakTesting::resourceOf).toSet(),
        )
        assertEquals(2, leakWarnings(fake).size)
        assertEquals(0, LeakDetector.liveCount(settings))
    }

    @Test
    fun `an EventStream dropped after its response was closed directly is reported on its own`() {
        val (fake, settings) = recordingSettings()

        // The documented caveat: closing the response settles the body, not the stream over it.
        withLeakDetection(settings) { dropStreamOverClosedBody() }

        awaitUntil("the EventStream leak report") {
            LeakDetector.liveCount(settings) == 0 && leakWarnings(fake).isNotEmpty()
        }
        settle()
        assertEquals(listOf<Any?>("EventStream"), leakWarnings(fake).map(LeakTesting::resourceOf))
    }

    @Test
    fun `an EventStream released at end of stream deregisters itself and its body`() {
        val (fake, settings) = recordingSettings()

        val sentinels = withLeakDetection(settings) { openStream(consume = true) }
        assertEquals(0, LeakDetector.liveCount(settings))

        assertOnlyControlReported(fake, settings, sentinels) { dropUnclosedBody(settings) }
    }

    @Test
    fun `an EventStream released by a mid-stream failure deregisters itself and its body`() {
        val (fake, settings) = recordingSettings()

        val sentinels =
            withLeakDetection(settings) {
                // One complete event, then the connection drops.
                val dropping =
                    SequenceInputStream(
                        ByteArrayInputStream("data: a\n\n".toByteArray()),
                        object : InputStream() {
                            override fun read(): Int = throw IOException("connection reset")
                        },
                    )
                val body = ResponseBody.create(Io.provider.source(dropping))
                val stream = sseResponse(body).events()
                val events = stream.iterator()
                assertEquals(listOf("a"), events.next().data)
                assertFailsWith<TransportException> { events.hasNext() }
                listOf(WeakReference<Any>(stream), WeakReference<Any>(body))
            }
        assertEquals(0, LeakDetector.liveCount(settings))

        assertOnlyControlReported(fake, settings, sentinels) { dropUnclosedBody(settings) }
    }

    @Test
    fun `an explicitly closed EventStream deregisters itself and its body`() {
        val (fake, settings) = recordingSettings()

        val sentinels =
            withLeakDetection(settings) {
                val body = ResponseBody.create(Io.provider.source("data: a\n\n".toByteArray()))
                val stream = sseResponse(body).events()
                stream.close()
                listOf(WeakReference<Any>(stream), WeakReference<Any>(body))
            }
        assertEquals(0, LeakDetector.liveCount(settings))

        assertOnlyControlReported(fake, settings, sentinels) { dropUnclosedBody(settings) }
    }

    @Test
    fun `an EventStream whose resource fails to close is still deregistered`() {
        val (fake, settings) = recordingSettings()

        val stream =
            withLeakDetection(settings) {
                val failing =
                    failingCloseBody(
                        Io.provider.source("data: a\n\n".toByteArray()),
                        IOException("release failed"),
                    )
                val stream = sseResponse(failing).events()
                assertFailsWith<TransportException> { stream.close() }
                WeakReference(stream)
            }
        // The stream deregisters before it releases its resource, so a failing release is not a leak.
        assertEquals(0, LeakDetector.liveCount(settings))

        assertOnlyControlReported(fake, settings, listOf(stream)) { dropUnclosedBody(settings) }
    }

    @Test
    fun `an EventStream whose resource fails to close at end of stream is still deregistered`() {
        val (fake, settings) = recordingSettings()

        val stream =
            withLeakDetection(settings) {
                val failing =
                    failingCloseBody(
                        Io.provider.source("data: a\n\n".toByteArray()),
                        IOException("release failed"),
                    )
                val stream = sseResponse(failing).events()
                // The end-of-stream release logs and swallows the failure: the events were delivered.
                assertEquals(listOf("a"), stream.single().data)
                WeakReference(stream)
            }
        assertEquals(0, LeakDetector.liveCount(settings), "the end-of-stream release must deregister first")

        assertOnlyControlReported(fake, settings, listOf(stream)) { dropUnclosedBody(settings) }
    }

    @Test
    fun `an EventStream whose resource fails to close after a mid-stream failure is still deregistered`() {
        val (fake, settings) = recordingSettings()
        val releaseFailure = IOException("release failed")

        val stream =
            withLeakDetection(settings) {
                // One complete event, then the connection drops.
                val dropping =
                    SequenceInputStream(
                        ByteArrayInputStream("data: a\n\n".toByteArray()),
                        object : InputStream() {
                            override fun read(): Int = throw IOException("connection reset")
                        },
                    )
                val body = failingCloseBody(Io.provider.source(dropping), releaseFailure)
                val stream = sseResponse(body).events()
                val events = stream.iterator()
                assertEquals(listOf("a"), events.next().data)
                val readFailure = assertFailsWith<TransportException> { events.hasNext() }
                assertEquals("connection reset", readFailure.cause?.message)
                // The read failure stays the outcome; the release failure rides along as suppressed on its cause.
                assertEquals(listOf<Throwable>(releaseFailure), readFailure.cause?.suppressed?.toList())
                WeakReference(stream)
            }
        assertEquals(0, LeakDetector.liveCount(settings), "the failure-path release must deregister first")

        assertOnlyControlReported(fake, settings, listOf(stream)) { dropUnclosedBody(settings) }
    }

    /** Creates a body through the public factory, optionally closes it, and returns only a weak sentinel. */
    private fun createBody(close: Boolean): WeakReference<ResponseBody> {
        val body = ResponseBody.create(Io.provider.source(PAYLOAD), null, PAYLOAD.size.toLong())
        if (close) {
            body.close()
        }
        return WeakReference(body)
    }

    /** Creates a body over [stream] and drops it unclosed, so only [stream] stays reachable. */
    private fun dropBodyOver(stream: InputStream) {
        ResponseBody.create(Io.provider.source(stream))
    }

    /**
     * Drops an unclosed control body registered under [settings] and returns a weak sentinel for it;
     * [assertOnlyControlReported] awaits its report.
     */
    private fun dropUnclosedBody(settings: LeakDetector.Settings): WeakReference<ResponseBody> =
        withLeakDetection(settings) { createBody(close = false) }

    /** Opens a stream over a fresh body, closes only the response, and drops the stream unclosed. */
    private fun dropStreamOverClosedBody() {
        val body = ResponseBody.create(Io.provider.source("data: a\n\n".toByteArray()))
        val response = sseResponse(body)
        response.events()
        response.close()
    }

    /**
     * Opens a stream over a fresh body; when [consume] is set, iterates it to its end-of-stream
     * release. Returns weak sentinels for the stream and its body.
     */
    private fun openStream(consume: Boolean): List<WeakReference<Any>> {
        val body = ResponseBody.create(Io.provider.source("data: a\n\n".toByteArray()))
        val stream = sseResponse(body).events()
        if (consume) {
            assertEquals(listOf("a"), stream.single().data)
        }
        return listOf(WeakReference<Any>(stream), WeakReference<Any>(body))
    }

    private fun sseResponse(body: ResponseBody): Response =
        Response.builder()
            .request(leakRequest())
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .body(body)
            .build()

    private fun failingCloseBody(
        src: BufferedSource,
        closeError: Throwable,
    ): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = -1L

            override fun source(): BufferedSource = src

            override fun close() {
                throw closeError
            }
        }

    private companion object {
        val PAYLOAD: ByteArray = "payload".toByteArray()

        /** The default instrumentation body-preview cap. */
        const val PREVIEW_BYTES = 8 * 1024
    }
}
