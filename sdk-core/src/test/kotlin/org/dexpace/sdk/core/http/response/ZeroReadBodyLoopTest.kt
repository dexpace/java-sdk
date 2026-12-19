/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.Timeout
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.nio.charset.Charset
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Verifies that response-body read loops fail fast with an [IOException] rather than spinning
 * forever when a broken [BufferedSource] returns `0` bytes for a positive read request (IO-1).
 */
@Timeout(value = 2, unit = TimeUnit.SECONDS)
class ZeroReadBodyLoopTest {
    private val sampleRequest = Request.builder().method(Method.GET).url(URL("https://api.example/zero")).build()

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `Response buffered fails fast when source returns zero bytes`() {
        val closes = AtomicInteger(0)
        val resp = responseWithZeroReadBody(closes)
        val ex = assertFailsWith<IOException> { resp.buffered(64L) }
        assertTrue(ex.message?.contains("Source.read") == true, "unexpected message: ${ex.message}")
        assertEquals(1, closes.get(), "original body must be closed once")
    }

    @Test
    fun `Response peek fails fast when source returns zero bytes`() {
        val closes = AtomicInteger(0)
        val resp = responseWithZeroReadBody(closes)
        val ex = assertFailsWith<IOException> { resp.peek(64L) }
        assertTrue(ex.message?.contains("Source.read") == true, "unexpected message: ${ex.message}")
        assertEquals(1, closes.get(), "original body must be closed once")
    }

    private fun responseWithZeroReadBody(closes: AtomicInteger): Response =
        Response.builder()
            .request(sampleRequest)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(
                object : ResponseBody() {
                    override fun mediaType(): MediaType? = null

                    override fun contentLength(): Long = -1L

                    override fun source(): BufferedSource = ZeroReturningBufferedSource()

                    override fun close() {
                        closes.incrementAndGet()
                    }
                },
            )
            .build()

    /** Stub [BufferedSource] that always returns `0L` from [read], violating IO-1. */
    private class ZeroReturningBufferedSource : BufferedSource {
        override val buffer: Buffer = Io.provider.buffer()

        override fun read(
            sink: Buffer,
            byteCount: Long,
        ): Long {
            if (Thread.interrupted()) {
                throw AssertionError("Read loop spun on 0-byte reads until interrupted by timeout")
            }
            return 0L
        }

        override fun exhausted(): Boolean = false

        override fun readByte(): Byte = throw IOException("zero read")

        override fun readByteArray(): ByteArray = throw IOException("zero read")

        override fun readByteArray(byteCount: Long): ByteArray = throw IOException("zero read")

        override fun readUtf8(): String = throw IOException("zero read")

        override fun readUtf8(byteCount: Long): String = throw IOException("zero read")

        override fun readString(charset: Charset): String = throw IOException("zero read")

        override fun readUtf8Line(): String? = throw IOException("zero read")

        override fun skip(byteCount: Long) {
            throw IOException("zero read")
        }

        override fun peek(): BufferedSource = this

        override fun slice(
            offset: Long,
            byteCount: Long,
        ): BufferedSource = this

        override fun inputStream(): InputStream = throw IOException("zero read")

        override fun close() {}
    }
}
