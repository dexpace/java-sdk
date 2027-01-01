/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.junit.jupiter.api.Timeout
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Timeout(30)
class DecompressionTest {
    private val sampleReq = Request.get("https://api.example.com/items")

    @Test
    fun `decodes gzip, x-gzip, zlib deflate, and raw deflate in any case and restores request`() {
        val text = "Hello compressed world! ".repeat(50)
        val plainBytes = text.toByteArray(StandardCharsets.UTF_8)
        val cases =
            listOf(
                "gzip" to gzipBytes(plainBytes),
                "GZIP" to gzipBytes(plainBytes),
                "X-Gzip" to gzipBytes(plainBytes),
                "deflate" to deflateBytes(plainBytes, nowrap = false),
                "DEFLATE" to deflateBytes(plainBytes, nowrap = true),
            )
        for ((encoding, wireBytes) in cases) {
            val seenAcceptEncoding = AtomicReference<String?>()
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    seenAcceptEncoding.set(req.headers.get(HttpHeaderName.ACCEPT_ENCODING))
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, encoding)
                        .addHeader(HttpHeaderName.CONTENT_LENGTH.rawName, wireBytes.size.toString())
                        .addHeader(HttpHeaderName.ETAG.rawName, "\"etag-gz\"")
                        .body(ResponseBody.create(Io.provider.source(wireBytes), null, wireBytes.size.toLong()))
                        .build()
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .install(Decompression.INSTANCE)
                    .build()

            pipeline.send(sampleReq).use { resp ->
                assertEquals("gzip, deflate", seenAcceptEncoding.get(), encoding)
                assertNull(resp.request.headers.get(HttpHeaderName.ACCEPT_ENCODING), "$encoding: restored request")
                assertNull(resp.headers.get(HttpHeaderName.CONTENT_ENCODING), "$encoding: CE stripped")
                assertNull(resp.headers.get(HttpHeaderName.CONTENT_LENGTH), "$encoding: CL stripped")
                assertEquals("\"etag-gz\"", resp.headers.get(HttpHeaderName.ETAG), "$encoding: ETag preserved")
                assertEquals(-1L, resp.body.contentLength(), encoding)
                assertEquals(text, resp.body.string(), encoding)
            }
        }
    }

    @Test
    fun `decodes multi-member gzip delivered in tiny pieces without dropping trailing members`() {
        val part1 = "first-member-payload-"
        val part2 = "second-member-payload!"
        val multiMember = gzipBytes(part1.toByteArray()) + gzipBytes(part2.toByteArray())

        // Piece-by-piece Source delivering at most 3 bytes per read (available() on raw would be 0).
        val piecewiseBody =
            ResponseBody.create(
                Io.provider.bufferedSource(PiecewiseSource(multiMember, maxStep = 3)),
                null,
                multiMember.size.toLong(),
            )
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                    .addHeader(HttpHeaderName.CONTENT_LENGTH.rawName, multiMember.size.toString())
                    .body(piecewiseBody)
                    .build()
            }
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).install(Decompression.INSTANCE).build()

        pipeline.send(sampleReq).use { resp ->
            assertEquals(part1 + part2, resp.body.string())
        }
    }

    @Test
    fun `handles stacked codings up to two layers and leaves unknown or more than two codings untouched`() {
        val plain = "stacked-encoding-payload".toByteArray(StandardCharsets.UTF_8)

        // (1) gzip, gzip (2 layers): both decoded.
        val doubleGzip = gzipBytes(gzipBytes(plain))
        sendWithEncoding("gzip, gzip", doubleGzip).use { resp ->
            assertNull(resp.headers.get(HttpHeaderName.CONTENT_ENCODING))
            assertNull(resp.headers.get(HttpHeaderName.CONTENT_LENGTH))
            assertContentEquals(plain, resp.body.bytes())
        }

        // (2) br, gzip (outermost known, innermost unknown): gzip decoded, br left in Content-Encoding.
        val fakeBrPayload = "raw-brotli-bytes".toByteArray(StandardCharsets.UTF_8)
        val brThenGzip = gzipBytes(fakeBrPayload)
        sendWithEncoding("br, gzip", brThenGzip).use { resp ->
            assertEquals("br", resp.headers.get(HttpHeaderName.CONTENT_ENCODING))
            assertNull(resp.headers.get(HttpHeaderName.CONTENT_LENGTH))
            assertContentEquals(fakeBrPayload, resp.body.bytes())
        }

        // (3) gzip, br (outermost unknown): delivered completely untouched.
        val rawBytes = "unmodified-wire-bytes".toByteArray(StandardCharsets.UTF_8)
        sendWithEncoding("gzip, br", rawBytes).use { resp ->
            assertEquals("gzip, br", resp.headers.get(HttpHeaderName.CONTENT_ENCODING))
            assertEquals(rawBytes.size.toString(), resp.headers.get(HttpHeaderName.CONTENT_LENGTH))
            assertContentEquals(rawBytes, resp.body.bytes())
        }

        // (4) gzip, gzip, gzip (> 2 codings): delivered completely untouched.
        val tripleGzip = gzipBytes(doubleGzip)
        sendWithEncoding("gzip, gzip, gzip", tripleGzip).use { resp ->
            assertEquals("gzip, gzip, gzip", resp.headers.get(HttpHeaderName.CONTENT_ENCODING))
            assertEquals(tripleGzip.size.toString(), resp.headers.get(HttpHeaderName.CONTENT_LENGTH))
            assertContentEquals(tripleGzip, resp.body.bytes())
        }
    }

    @Test
    fun `skips requests with Accept-Encoding, Range, HEAD, or Accept text event-stream and side calls`() {
        val rawGzip = gzipBytes("should-stay-raw".toByteArray())
        val skippedRequests =
            listOf(
                sampleReq.newBuilder().setHeader(HttpHeaderName.ACCEPT_ENCODING, "gzip").build(),
                sampleReq.newBuilder().setHeader(HttpHeaderName.ACCEPT_ENCODING, "identity").build(),
                sampleReq.newBuilder().setHeader(HttpHeaderName.RANGE, "bytes=0-10").build(),
                Request.builder().method(Method.HEAD).url(sampleReq.url).build(),
                sampleReq.newBuilder().setHeader(HttpHeaderName.ACCEPT, "text/event-stream").build(),
                sampleReq.newBuilder()
                    .setHeader(HttpHeaderName.ACCEPT, "application/json, text/event-stream;q=0.9")
                    .build(),
            )
        for (req in skippedRequests) {
            val seenAe = AtomicReference<String?>()
            val transport =
                FakeHttpTransport().respond { sent, _ ->
                    seenAe.set(sent.headers.get(HttpHeaderName.ACCEPT_ENCODING))
                    Response.builder()
                        .request(sent)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .addHeader(HttpHeaderName.CONTENT_LENGTH.rawName, rawGzip.size.toString())
                        .body(ResponseBody.create(Io.provider.source(rawGzip), null, rawGzip.size.toLong()))
                        .build()
                }
            val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).install(Decompression.INSTANCE).build()
            pipeline.send(req).use { resp ->
                assertEquals(req.headers.get(HttpHeaderName.ACCEPT_ENCODING), seenAe.get())
                assertEquals("gzip", resp.headers.get(HttpHeaderName.CONTENT_ENCODING))
                assertContentEquals(rawGzip, resp.body.bytes())
            }
        }

        // Side call omits Decompression: no Accept-Encoding added and gzip response untouched.
        val sideSeenAe = AtomicReference<String?>()
        val sideTransport =
            FakeHttpTransport().respond { sent, _ ->
                if (sent.url.path == "/side") {
                    sideSeenAe.set(sent.headers.get(HttpHeaderName.ACCEPT_ENCODING))
                }
                Response.builder()
                    .request(sent)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                    .body(ResponseBody.create(Io.provider.source(rawGzip), null, rawGzip.size.toLong()))
                    .build()
            }
        val sidePipeline =
            HttpPipeline.builder(sideTransport)
                .remove(Retry.ID)
                .install(Decompression.INSTANCE)
                .onRequest(Position.CALL) { req, call ->
                    call.sendSubrequest(Request.get("https://api.example.com/side")).use { sideResp ->
                        assertEquals("gzip", sideResp.headers.get(HttpHeaderName.CONTENT_ENCODING))
                        assertContentEquals(rawGzip, sideResp.body.bytes())
                    }
                    req
                }
                .build()
        sidePipeline.send(sampleReq).use { assertEquals("should-stay-raw", it.body.string()) }
        assertNull(sideSeenAe.get())
    }

    @Test
    fun `bodyless 204 and 304 keep headers, empty 200 decodes empty, unread close is lazy, Logging previews text`() {
        // 204 / 304 keep headers unchanged.
        for (status in listOf(Status.NO_CONTENT, Status.NOT_MODIFIED)) {
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(status)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .addHeader(HttpHeaderName.CONTENT_LENGTH.rawName, "42")
                        .build()
                }
            val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).install(Decompression.INSTANCE).build()
            pipeline.send(sampleReq).use { resp ->
                assertEquals("gzip", resp.headers.get(HttpHeaderName.CONTENT_ENCODING))
                assertEquals("42", resp.headers.get(HttpHeaderName.CONTENT_LENGTH))
            }
        }

        // Empty 200 body stream with Content-Encoding: gzip decodes to empty bytes without error.
        sendWithEncoding("gzip", ByteArray(0)).use { resp ->
            assertEquals(0, resp.body.bytes().size)
        }

        // Closing unread invalid gzip body never initializes GZIPInputStream and closes delegate once.
        val corruptDelegate = CloseCountingResponseBody.ofText("not-gzip")
        val lazyPipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(corruptDelegate)
                        .build()
                },
            ).remove(Retry.ID).install(Decompression.INSTANCE).build()
        lazyPipeline.send(sampleReq).close()
        assertEquals(1, corruptDelegate.closeCount)

        // Logging sits outside Decompression so Logging(BODY_AND_HEADERS) previews decoded text.
        val fakeLog = RecordingSlf4jLogger()
        val msg = "readable-json-body"
        val logPipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    val gz = gzipBytes(msg.toByteArray())
                    val body =
                        ResponseBody.create(
                            Io.provider.source(gz),
                            MediaType.parse("application/json"),
                            gz.size.toLong(),
                        )
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(body)
                        .build()
                },
            )
                .remove(Retry.ID)
                .install(
                    Logging.builder()
                        .level(HttpLogLevel.BODY_AND_HEADERS)
                        .logger(ClientLogger.forTesting(fakeLog))
                        .build(),
                )
                .install(Decompression.INSTANCE)
                .build()
        logPipeline.send(sampleReq).use { assertEquals(msg, it.body.string()) }
        val bodyEvent =
            fakeLog.records.firstOrNull { record ->
                record.keyValues.any { kv -> kv.key == "event" && kv.value == "http.response.body" }
            }
        assertTrue(bodyEvent != null && bodyEvent.keyValues.any { it.value.toString().contains(msg) })
    }

    @Test
    fun `cross-thread close wakes blocked reader cleanly and does not cancel an ongoing Retry call`() {
        val gzipPrefix = gzipBytes("stalled-payload".toByteArray()).copyOf(10)
        val attempts = AtomicInteger(0)
        val readerEntered = CountDownLatch(1)
        val readerError = AtomicReference<Throwable?>()
        val readerDone = CountDownLatch(1)
        val stalledClosed = AtomicInteger(0)
        val aborted = AtomicBoolean(false)
        val attempt2Aborted = AtomicBoolean(false)

        val transport =
            FakeHttpTransport().respond { req, call ->
                if (attempts.incrementAndGet() == 1) {
                    val abortLatch = CountDownLatch(1)
                    call.onAbort {
                        aborted.set(true)
                        abortLatch.countDown()
                    }
                    val src = stalledGzipSource(gzipPrefix, readerEntered, abortLatch, stalledClosed)
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.SERVICE_UNAVAILABLE)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(ResponseBody.create(Io.provider.bufferedSource(src), null, -1L))
                        .build()
                } else {
                    call.onAbort { attempt2Aborted.set(true) }
                    val okGz = gzipBytes("attempt-2-ok".toByteArray())
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(ResponseBody.create(Io.provider.source(okGz), null, okGz.size.toLong()))
                        .build()
                }
            }

        // An ATTEMPT response hook spawns a reader thread on attempt 1's 503 body; then Retry closes
        // that 503 body from the pipeline thread and proceeds to attempt 2.
        var readerThread: Thread? = null
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(Retry.builder().maxRetries(1).fixedDelay(java.time.Duration.ZERO).build())
                .install(Decompression.INSTANCE)
                .onResponse(Position.ATTEMPT) { resp, call ->
                    if (call.attempt == 1) {
                        readerThread =
                            Thread {
                                runCatching { resp.body.bytes() }.onFailure { readerError.set(it) }
                                readerDone.countDown()
                            }.also { it.start() }
                        assertTrue(readerEntered.await(5, TimeUnit.SECONDS), "reader must block inside gzip read")
                    }
                    resp
                }
                .build()

        pipeline.send(sampleReq).use { resp ->
            assertEquals(Status.OK, resp.status)
            assertEquals("attempt-2-ok", resp.body.string())
        }
        assertTrue(readerDone.await(5, TimeUnit.SECONDS), "blocked reader must wake on cross-thread close")
        readerThread?.join(5_000)
        assertTrue(aborted.get(), "cross-thread close must fire attempt abort hook")
        assertFalse(attempt2Aborted.get(), "attempt 2 onAbort must not fire from attempt 1 close marker")
        assertFalse(readerError.get() is NullPointerException, "reader must not hit NPE: ${readerError.get()}")
        assertEquals(1, stalledClosed.get(), "stalled raw body must be closed once after reader unlocks")
        assertEquals(2, attempts.get())
    }

    @Test
    fun `handles 2000 codings, truncated gzip, and second call built from response request`() {
        // (1) 2,000 codings delivered untouched without stack overflow.
        val manyCodings = List(2_000) { "gzip" }.joinToString(", ")
        val rawMarker = "not-decoded".toByteArray()
        sendWithEncoding(manyCodings, rawMarker).use { resp ->
            assertEquals(manyCodings, resp.headers.get(HttpHeaderName.CONTENT_ENCODING))
            assertContentEquals(rawMarker, resp.body.bytes())
        }

        // (2) Truncated gzip body fails with SdkException wrapping EOFException/IOException.
        val truncated = gzipBytes("complete-message".toByteArray()).copyOf(14)
        sendWithEncoding("gzip", truncated).use { resp ->
            kotlin.test.assertFailsWith<org.dexpace.sdk.core.errors.SdkException> { resp.body.bytes() }
        }

        // (3) Second request built from response.request still negotiates and decodes gzip.
        val secondPayload = "second-request-ok"
        val secondGz = gzipBytes(secondPayload.toByteArray())
        val twoCallPipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    assertEquals("gzip, deflate", req.headers.get(HttpHeaderName.ACCEPT_ENCODING))
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(ResponseBody.create(Io.provider.source(secondGz), null, secondGz.size.toLong()))
                        .build()
                },
            ).remove(Retry.ID).install(Decompression.INSTANCE).build()
        val firstResp = twoCallPipeline.send(sampleReq)
        val nextReq = firstResp.request.newBuilder().build()
        firstResp.use { assertEquals(secondPayload, it.body.string()) }
        twoCallPipeline.send(nextReq).use { assertEquals(secondPayload, it.body.string()) }
    }

    @Test
    fun `5 MiB gzip body decodes lazily without consuming the whole wire stream on a 1 KiB read`() {
        val largePlain = ByteArray(5 * 1024 * 1024) { (it * 31 % 251).toByte() }
        val largeGz = gzipBytes(largePlain)
        val wireBytesRead = AtomicInteger(0)
        val countingWire =
            object : Source {
                private var offset = 0

                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long {
                    if (offset >= largeGz.size) return -1L
                    val step = minOf(4_096, byteCount.toInt(), largeGz.size - offset)
                    sink.write(largeGz, offset, step)
                    offset += step
                    wireBytesRead.addAndGet(step)
                    return step.toLong()
                }

                override fun close() = Unit
            }
        val lazyBigPipeline =
            HttpPipeline.builder(
                FakeHttpTransport().respond { req, _ ->
                    val body =
                        ResponseBody.create(
                            Io.provider.bufferedSource(countingWire),
                            null,
                            largeGz.size.toLong(),
                        )
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(body)
                        .build()
                },
            ).remove(Retry.ID).install(Decompression.INSTANCE).build()
        lazyBigPipeline.send(sampleReq).use { resp ->
            assertEquals(0, wireBytesRead.get(), "opening response must not read compressed bytes eagerly")
            val head = resp.body.source().readByteArray(1_024)
            assertEquals(1_024, head.size)
            assertTrue(wireBytesRead.get() < largeGz.size, "lazy read must not consume the full 5 MiB stream")
        }
    }

    @Test
    fun `300 concurrent close races against a gzip reader never throw NullPointerException`() {
        val sampleGz = gzipBytes("race-payload-".repeat(2_000).toByteArray())
        val npeCount = AtomicInteger(0)
        repeat(300) {
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    val piecewise = PiecewiseSource(sampleGz, maxStep = 32)
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(ResponseBody.create(Io.provider.bufferedSource(piecewise), null, -1L))
                        .build()
                }
            val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).install(Decompression.INSTANCE).build()
            val resp = pipeline.send(sampleReq)
            val closer = Thread { resp.close() }
            closer.start()
            try {
                resp.body.bytes()
            } catch (_: NullPointerException) {
                npeCount.incrementAndGet()
            } catch (_: Throwable) {
                // Expected IOException/SdkException when close wins the race.
            }
            closer.join(5_000)
            resp.close()
        }
        assertEquals(0, npeCount.get(), "concurrent close racing read must never throw NullPointerException")
    }

    @Test
    fun `interceptor closing a stalled decompressed body may proceed again on the same call`() {
        val gzipPrefix = gzipBytes("stalled-interceptor".toByteArray()).copyOf(10)
        val attempts = AtomicInteger(0)
        val readerBlocked = CountDownLatch(1)
        val readerDone = CountDownLatch(1)
        val attempt2Aborted = AtomicBoolean(false)
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (attempts.incrementAndGet() == 1) {
                    val abortLatch = CountDownLatch(1)
                    call.onAbort { abortLatch.countDown() }
                    val src = stalledGzipSource(gzipPrefix, readerBlocked, abortLatch, AtomicInteger())
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.SERVICE_UNAVAILABLE)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(ResponseBody.create(Io.provider.bufferedSource(src), null, -1L))
                        .build()
                } else {
                    call.onAbort { attempt2Aborted.set(true) }
                    val okGz = gzipBytes("interceptor-200".toByteArray())
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, "gzip")
                        .body(ResponseBody.create(Io.provider.source(okGz), null, okGz.size.toLong()))
                        .build()
                }
            }
        var bgReader: Thread? = null
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(Decompression.INSTANCE)
                .intercept(Position.ATTEMPT) { req, chain ->
                    val first = chain.proceed(req)
                    bgReader =
                        Thread {
                            runCatching { first.body.bytes() }
                            readerDone.countDown()
                        }.also { it.start() }
                    assertTrue(readerBlocked.await(5, TimeUnit.SECONDS))
                    first.close()
                    chain.proceed(req)
                }
                .build()
        pipeline.send(sampleReq).use { resp ->
            assertEquals(Status.OK, resp.status)
            assertEquals("interceptor-200", resp.body.string())
        }
        assertTrue(readerDone.await(5, TimeUnit.SECONDS))
        bgReader?.join(5_000)
        assertFalse(attempt2Aborted.get(), "attempt 2 onAbort must not fire from cleared attempt 1 marker")
        assertEquals(2, attempts.get())
    }

    @Test
    fun `second read after corrupt gzip throws IOException and cleanup promotes VirtualMachineError`() {
        val corrupt = "not-valid-gzip".toByteArray(StandardCharsets.UTF_8)
        sendWithEncoding("gzip", corrupt).use { resp ->
            val src = resp.body.source()
            val buf = Io.provider.buffer()
            try {
                kotlin.test.assertFailsWith<IOException> { src.read(buf, 1_024) }
                val second = kotlin.test.assertFailsWith<IOException> { src.read(buf, 1_024) }
                assertTrue(second.cause is IOException, "second read must wrap init IOException, got ${second.cause}")
            } finally {
                buf.close()
            }
        }

        // Cleanup VirtualMachineError during initialization failure must be promoted over the primary IOException.
        val primary = IOException("bad header")
        val oom = OutOfMemoryError("cleanup oom")
        val failingStream =
            object : java.io.InputStream() {
                override fun read(): Int = -1

                override fun close() {
                    throw oom
                }
            }
        val merged = closeDecompressionResources(failingStream, ArrayList(), primary)
        assertEquals(oom, merged, "VirtualMachineError during cleanup must be promoted over primary IOException")
        assertTrue(oom.suppressed.contains(primary), "primary IOException must be preserved as suppressed")
    }

    @Test
    fun `StreamedResponseBody releases delegate only after unlocking the read lock`() {
        val readerInside = CountDownLatch(1)
        val allowReadReturn = CountDownLatch(1)
        val closeCount = AtomicInteger(0)
        val holdCountDuringClose = AtomicInteger(-1)
        val streamedRef = AtomicReference<org.dexpace.sdk.core.http.response.StreamedResponseBody>()
        val lockField =
            org.dexpace.sdk.core.http.response.StreamedResponseBody::class.java
                .getDeclaredField("lock")
                .apply { isAccessible = true }
        val delegate =
            latchedSingleByteBody(readerInside, allowReadReturn) {
                closeCount.incrementAndGet()
                val lock = lockField.get(streamedRef.get()) as java.util.concurrent.locks.ReentrantLock
                holdCountDuringClose.set(lock.holdCount)
            }
        val streamed =
            org.dexpace.sdk.core.http.response.StreamedResponseBody(
                delegate = delegate,
                abort = { allowReadReturn.countDown() },
            ) { it }
        streamedRef.set(streamed)

        val readerDone = CountDownLatch(1)
        val reader =
            Thread {
                val buf = Io.provider.buffer()
                try {
                    streamed.source().read(buf, 1L)
                } finally {
                    buf.close()
                    readerDone.countDown()
                }
            }
        reader.start()
        assertTrue(readerInside.await(5, TimeUnit.SECONDS))
        // Close fires while reader holds lock -> fails tryLock(), calls abort() waking reader ->
        // reader MUST unlock read lock first, then call release() (holdCount == 1, NOT 2).
        streamed.close()
        assertTrue(readerDone.await(5, TimeUnit.SECONDS))
        reader.join(5_000)
        assertEquals(1, closeCount.get(), "delegate must be closed once after reader exits")
        assertEquals(1, holdCountDuringClose.get(), "release() must run after read's lock.unlock(), not while held")
    }

    private fun latchedSingleByteBody(
        readerInside: CountDownLatch,
        allowReadReturn: CountDownLatch,
        onClose: () -> Unit,
    ): ResponseBody =
        object : ResponseBody() {
            private val src =
                Io.provider.bufferedSource(
                    object : Source {
                        override fun read(
                            sink: Buffer,
                            byteCount: Long,
                        ): Long {
                            readerInside.countDown()
                            assertTrue(allowReadReturn.await(5, TimeUnit.SECONDS))
                            sink.write("x".toByteArray())
                            return 1L
                        }

                        override fun close() = Unit
                    },
                )

            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = 1L

            override fun source(): org.dexpace.sdk.core.io.BufferedSource = src

            override fun close() = onClose()
        }

    private fun stalledGzipSource(
        prefix: ByteArray,
        readerEntered: CountDownLatch,
        abortLatch: CountDownLatch,
        closedCounter: AtomicInteger,
    ): Source =
        object : Source {
            private var sentPrefix = false

            override fun read(
                sink: Buffer,
                byteCount: Long,
            ): Long {
                if (!sentPrefix) {
                    sentPrefix = true
                    sink.write(prefix)
                    return prefix.size.toLong()
                }
                readerEntered.countDown()
                abortLatch.await(5, TimeUnit.SECONDS)
                throw IOException("stream aborted")
            }

            override fun close() {
                closedCounter.incrementAndGet()
            }
        }

    private fun sendWithEncoding(
        contentEncoding: String,
        wireBytes: ByteArray,
    ): Response {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .addHeader(HttpHeaderName.CONTENT_ENCODING.rawName, contentEncoding)
                    .addHeader(HttpHeaderName.CONTENT_LENGTH.rawName, wireBytes.size.toString())
                    .body(ResponseBody.create(Io.provider.source(wireBytes), null, wireBytes.size.toLong()))
                    .build()
            }
        val pipeline = HttpPipeline.builder(transport).remove(Retry.ID).install(Decompression.INSTANCE).build()
        return pipeline.send(sampleReq)
    }

    private fun gzipBytes(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(input) }
        return out.toByteArray()
    }

    private fun deflateBytes(
        input: ByteArray,
        nowrap: Boolean,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, nowrap)
        try {
            DeflaterOutputStream(out, deflater).use { it.write(input) }
        } finally {
            deflater.end()
        }
        return out.toByteArray()
    }

    private class PiecewiseSource(
        private val bytes: ByteArray,
        private val maxStep: Int,
    ) : Source {
        private var offset: Int = 0

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            if (offset >= bytes.size) {
                return -1L
            }
            val n = minOf(maxStep.toLong(), byteCount, (bytes.size - offset).toLong()).toInt()
            sink.write(bytes, offset, n)
            offset += n
            return n.toLong()
        }

        override fun close() {
            // In-memory array; nothing to close.
        }
    }
}
