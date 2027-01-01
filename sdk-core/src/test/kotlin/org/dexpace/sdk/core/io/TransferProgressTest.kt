/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.errors.SdkException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.TestExecutors
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.MultipartBody
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Timeout(30)
class TransferProgressTest {
    private val sampleReq = Request.post("https://api.example.com/upload", RequestBody.create(ByteArray(0)))

    @Test
    fun `counts file upload, multipart upload, and unknown-length stream upload accurately`(
        @TempDir tempDir: Path,
    ) {
        // (1) File upload (> IO_CHUNK_BYTES so multiple incremental progress callbacks fire).
        val fileBytes = ByteArray(200_000) { (it % 251).toByte() }
        val file = tempDir.resolve("payload.bin")
        Files.write(file, fileBytes)
        val fileEvents = ArrayList<Pair<Long, Long>>()
        val fileBody = RequestBody.create(file).withProgress { done, total -> fileEvents.add(done to total) }

        val writtenFile = drainRequestBody(fileBody)
        assertContentEquals(fileBytes, writtenFile)
        assertTrue(fileEvents.size >= 2, "200 KB file upload must report incremental progress, got: $fileEvents")
        assertStrictlyIncreasing(fileEvents, expectedTotal = fileBytes.size.toLong())

        // (2) Multipart body counts full encoded wire size including boundaries and headers.
        val mpEvents = ArrayList<Pair<Long, Long>>()
        val multipart =
            MultipartBody.builder()
                .addPart(MultipartBody.Part.create("meta", RequestBody.create("{\"id\":1}")))
                .addPart(MultipartBody.Part.create("file", RequestBody.create("hello-world"), "a.txt"))
                .build()
        val countedMp = multipart.withProgress { done, total -> mpEvents.add(done to total) }
        val writtenMp = drainRequestBody(countedMp)
        assertEquals(writtenMp.size.toLong(), mpEvents.last().first)
        assertEquals(multipart.contentLength(), mpEvents.last().second)

        // (3) Unknown-length InputStream reports totalBytes == -1.
        val streamBytes = ByteArray(10_000) { (it % 97).toByte() }
        val streamEvents = ArrayList<Pair<Long, Long>>()
        val streamBody =
            RequestBody.create(ByteArrayInputStream(streamBytes), contentLength = -1L)
                .withProgress { done, total -> streamEvents.add(done to total) }
        assertContentEquals(streamBytes, drainRequestBody(streamBody))
        assertStrictlyIncreasing(streamEvents, expectedTotal = -1L)
        assertEquals(streamBytes.size.toLong(), streamEvents.last().first)
    }

    @Test
    fun `each retry writeTo starts progress from zero independently`() {
        val payload = ByteArray(20_000) { (it % 127).toByte() }
        val events = CopyOnWriteArrayList<Pair<Long, Long>>()
        val body =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = payload.size.toLong()

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: BufferedSink) {
                    sink.write(payload, 0, 8_000)
                    sink.write(payload, 8_000, 12_000)
                }
            }.withProgress { done, total -> events.add(done to total) }

        val attempts = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val n = attempts.incrementAndGet()
                val buf = Io.provider.buffer()
                val sink = Io.provider.bufferedSink(buf)
                req.body!!.writeTo(sink)
                sink.flush()
                buf.close()
                if (n == 1) {
                    throw NetworkException("retry me")
                }
                TestExecutors.okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(Retry.builder().maxRetries(1).fixedDelay(Duration.ZERO).build())
                .build()

        val req =
            Request.builder()
                .post(body)
                .url(sampleReq.url)
                .setHeader("Idempotency-Key", "k-1")
                .build()
        pipeline.send(req).use { assertEquals(Status.OK, it.status) }
        // Attempt 1: (8000, 20000), (20000, 20000); Attempt 2 resets to 0: (8000, 20000), (20000, 20000).
        assertEquals(
            listOf(8_000L to 20_000L, 20_000L to 20_000L, 8_000L to 20_000L, 20_000L to 20_000L),
            events,
        )
    }

    @Test
    fun `toReplayable and Logging preview read inside wrapper without invoking listener`(
        @TempDir tempDir: Path,
    ) {
        // (1) toReplayable copies inner one-shot body without firing listener, then re-wraps for transfer.
        val raw = "one-shot-to-replayable".toByteArray()
        val copyEvents = ArrayList<Pair<Long, Long>>()
        val nestedEvents = ArrayList<Pair<Long, Long>>()
        val wrapped =
            RequestBody.create(ByteArrayInputStream(raw), raw.size.toLong())
                .withProgress { done, total -> copyEvents.add(done to total) }
                .withProgress { done, total -> nestedEvents.add(done to total) }

        val replayable = wrapped.toReplayable(1024L)
        assertTrue(copyEvents.isEmpty(), "toReplayable must not fire outer listener")
        assertTrue(nestedEvents.isEmpty(), "toReplayable must not fire inner listener")
        assertTrue(replayable.isReplayable())

        assertContentEquals(raw, drainRequestBody(replayable))
        assertEquals(listOf(raw.size.toLong() to raw.size.toLong()), copyEvents)
        assertEquals(listOf(raw.size.toLong() to raw.size.toLong()), nestedEvents)

        // (2) Logging(BODY_AND_HEADERS) previews inner body without firing listener; transfer fires once.
        val file = tempDir.resolve("logged.txt")
        val text = "logged-upload-content"
        Files.write(file, text.toByteArray())
        val uploadEvents = ArrayList<Pair<Long, Long>>()
        val countedFile = RequestBody.create(file).withProgress { done, total -> uploadEvents.add(done to total) }
        val fakeLog = RecordingSlf4jLogger()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                assertEquals(0, uploadEvents.size, "Logging preview must not have fired upload listener")
                drainRequestBody(req.body!!)
                TestExecutors.okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.BODY_AND_HEADERS)
                        .logger(ClientLogger.forTesting(fakeLog))
                        .build(),
                )
                .build()
        pipeline.send(sampleReq.newBuilder().body(countedFile).build()).close()
        assertEquals(listOf(text.length.toLong() to text.length.toLong()), uploadEvents)
    }

    @Test
    fun `counts response download progress for known length, unread close, and unknown length`() {
        // (1) Known length + abort handle transfer.
        val payload = ByteArray(20_000) { (it % 233).toByte() }
        val dlEvents = ArrayList<Pair<Long, Long>>()
        val abortFired = AtomicBoolean(false)
        val rawResp =
            Response.builder()
                .request(sampleReq)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(ResponseBody.create(Io.provider.source(payload), null, payload.size.toLong()))
                .build()
        rawResp.abortHandle = Runnable { abortFired.set(true) }
        val counted = rawResp.withProgress { done, total -> dlEvents.add(done to total) }
        counted.use {
            assertContentEquals(payload, it.body.bytes())
            it.fireAbortHandle()
        }
        assertTrue(abortFired.get(), "abortHandle must transfer to wrapped response")
        assertStrictlyIncreasing(dlEvents, expectedTotal = payload.size.toLong())
        assertEquals(payload.size.toLong(), dlEvents.last().first)

        // (2) Closing unread response fires 0 progress callbacks and closes delegate once.
        val unreadDelegate = CloseCountingResponseBody.ofText("unread")
        val unreadEvents = ArrayList<Pair<Long, Long>>()
        val unreadResp =
            Response.builder()
                .request(sampleReq)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(unreadDelegate)
                .build()
                .withProgress { done, total -> unreadEvents.add(done to total) }
        unreadResp.close()
        assertTrue(unreadEvents.isEmpty())
        assertEquals(1, unreadDelegate.closeCount)

        // (3) Over Decompression: unknown contentLength (-1), counts decoded bytes.
        val decodedText = "decompressed-download-progress ".repeat(100)
        val gzOut = ByteArrayOutputStream()
        GZIPOutputStream(gzOut).use { it.write(decodedText.toByteArray()) }
        val gzBytes = gzOut.toByteArray()
        val pipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader("Content-Encoding", "gzip")
                        .body(ResponseBody.create(Io.provider.source(gzBytes), null, gzBytes.size.toLong()))
                        .build()
                },
            ).remove(Retry.ID).install(Decompression.INSTANCE).build()
        val decEvents = ArrayList<Pair<Long, Long>>()
        pipeline.send(Request.get("https://api.example.com/gz")).withProgress { d, t -> decEvents.add(d to t) }.use {
            assertEquals(decodedText, it.body.string())
        }
        assertStrictlyIncreasing(decEvents, expectedTotal = -1L)
        assertEquals(decodedText.length.toLong(), decEvents.last().first)
    }

    @Test
    fun `listener exception aborts upload and download transfers immediately`() {
        val boom = IllegalStateException("stop-transfer")
        val failingUpload = RequestBody.create("abc").withProgress(failingListener(boom))
        val uploadThrown = assertFailsWith<IllegalStateException> { drainRequestBody(failingUpload) }
        assertEquals(boom, uploadThrown)

        val failingDownload =
            Response.builder()
                .request(sampleReq)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(ResponseBody.create(Io.provider.source("abc".toByteArray()), null, 3L))
                .build()
                .withProgress(failingListener(boom))
        val downloadThrown = assertFailsWith<IllegalStateException> { failingDownload.body.bytes() }
        assertEquals(boom, downloadThrown)

        val ioBoom = IOException("io-abort")
        val ioFailingDownload =
            Response.builder()
                .request(sampleReq)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .body(ResponseBody.create(Io.provider.source("abc".toByteArray()), null, 3L))
                .build()
                .withProgress(failingListener(ioBoom))
        assertFailsWith<SdkException> { ioFailingDownload.body.bytes() }
    }

    private fun failingListener(error: Throwable): ProgressListener = ProgressListener { _, _ -> throw error }

    private fun drainRequestBody(body: RequestBody): ByteArray {
        val buf = Io.provider.buffer()
        try {
            val sink = Io.provider.bufferedSink(buf)
            body.writeTo(sink)
            sink.flush()
            return buf.readByteArray()
        } finally {
            buf.close()
        }
    }

    private fun assertStrictlyIncreasing(
        events: List<Pair<Long, Long>>,
        expectedTotal: Long,
    ) {
        assertTrue(events.isNotEmpty(), "expected at least one progress callback")
        var prev = 0L
        for ((transferred, total) in events) {
            assertEquals(expectedTotal, total)
            assertTrue(transferred > prev, "transferredBytes must strictly increase: $events")
            prev = transferred
        }
    }
}
