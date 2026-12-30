/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.request.FileRequestBody
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.io.okio.OkioIoProvider
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Unit tests for replayable and one-shot request body preview capture (SD-63, PIPE-57, XCUT-1,
 * BODY-17, BODY-41).
 */
class RequestBodyPreviewTest {
    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun newCall(): Call = Call(id = 1L, options = RequestOptions.EMPTY, clock = Clock.SYSTEM)

    private fun postRequest(body: RequestBody): Request =
        Request.builder()
            .method(Method.POST)
            .url("https://api.example/upload")
            .body(body)
            .build()

    @Test
    fun `VirtualMachineError thrown during replayable body preview propagates instead of being swallowed`() {
        val fake = RecordingSlf4jLogger()
        val logger = ClientLogger.forTesting(fake)
        val oom = OutOfMemoryError("simulated preview OOM")
        val body =
            object : RequestBody() {
                override fun mediaType(): MediaType? = MediaType.parse("text/plain")

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: BufferedSink) {
                    throw oom
                }
            }

        val thrown =
            assertFailsWith<OutOfMemoryError> {
                prepareRequestForLogging(newCall(), postRequest(body), HttpLogLevel.BODY_AND_HEADERS, 64, logger)
            }
        assertSame(oom, thrown)
        assertTrue(fake.records.isEmpty(), "VME must propagate rather than be logged as an instrumentation error")
    }

    @Test
    fun `FileRequestBody preview propagates ClosedByInterruptException as InterruptedIOException`() {
        val fake = RecordingSlf4jLogger()
        val logger = ClientLogger.forTesting(fake)
        val tempFile = Files.createTempFile("preview-interrupt", ".txt")
        try {
            Files.write(tempFile, "0123456789abcdef".toByteArray())
            val req = postRequest(FileRequestBody(tempFile, MediaType.parse("text/plain")))
            val call = newCall()
            Thread.currentThread().interrupt()
            try {
                assertFailsWith<InterruptedIOException> {
                    prepareRequestForLogging(call, req, HttpLogLevel.BODY_AND_HEADERS, 8, logger)
                }
                assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
                assertTrue(fake.records.isEmpty(), "interrupted preview must not be swallowed into diagnostic log")
            } finally {
                Thread.interrupted()
            }
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    @Test
    fun `replayable body preview propagates thread interruption from writeTo`() {
        val fake = RecordingSlf4jLogger()
        val logger = ClientLogger.forTesting(fake)
        val body =
            object : RequestBody() {
                override fun mediaType(): MediaType? = MediaType.parse("text/plain")

                override fun isReplayable(): Boolean = true

                override fun writeTo(sink: BufferedSink) {
                    Thread.currentThread().interrupt()
                    throw IOException("interrupted mid-write")
                }
            }
        val call = newCall()
        try {
            assertFailsWith<InterruptedIOException> {
                prepareRequestForLogging(call, postRequest(body), HttpLogLevel.BODY_AND_HEADERS, 64, logger)
            }
            assertTrue(Thread.currentThread().isInterrupted, "interrupt flag must remain set")
            assertTrue(fake.records.isEmpty(), "interrupt must not be swallowed as an instrumentation warning")
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `replayable body preview caps bytes at maxPreviewBytes and reports truncation`() {
        val fake = RecordingSlf4jLogger()
        val logger = ClientLogger.forTesting(fake)
        val payload = "0123456789abcdef".toByteArray()
        val req = postRequest(RequestBody.create(payload, MediaType.parse("text/plain")))

        val prepared = prepareRequestForLogging(newCall(), req, HttpLogLevel.BODY_AND_HEADERS, 6, logger)
        val captured = assertNotNull(prepared.replayablePreview)
        assertContentEquals("012345".toByteArray(), captured.preview)
        assertEquals(payload.size.toLong(), captured.totalBytes)
        assertTrue(captured.truncated)
    }
}
