package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.exception.HttpExceptionFactory
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.Source
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.assertTimeoutPreemptively
import java.io.IOException
import java.io.InputStream
import java.time.Duration
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertFailsWith

class ZeroReadBodyLoopTest {
    @BeforeTest
    fun installProvider() {
        Io.installProvider(OkioIoProvider)
    }

    private fun response(
        status: Status,
        body: ResponseBody,
    ): Response =
        Response.builder()
            .request(Request.builder().url("https://api.example.test/p").method(Method.GET).build())
            .protocol(Protocol.HTTP_1_1)
            .status(status)
            .body(body)
            .build()

    private fun bodyOf(source: BufferedSource): ResponseBody =
        object : ResponseBody() {
            override fun mediaType(): MediaType? = null

            override fun contentLength(): Long = -1

            override fun source(): BufferedSource = source

            override fun close() {}
        }

    /** A source whose read returns 0 for a positive byteCount, breaking the Source.read contract. */
    private fun zeroReadBody(): ResponseBody {
        val seed = Io.provider.buffer().also { it.writeUtf8("ignored") }
        return bodyOf(
            object : BufferedSource by seed.peek() {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long = 0L

                override fun close() {}
            },
        )
    }

    @Test
    fun `throwOnError fails instead of spinning on a zero-read error body`() {
        val response = response(Status.INTERNAL_SERVER_ERROR, zeroReadBody())
        assertTimeoutPreemptively(Duration.ofSeconds(2)) {
            assertFails { response.throwOnError() }
        }
    }

    @Test
    fun `ResponseHandler empty fails instead of spinning on a zero-read body`() {
        val response = response(Status.OK, zeroReadBody())
        assertTimeoutPreemptively(Duration.ofSeconds(2)) {
            assertFailsWith<IOException> { ResponseHandler.empty().handle(response) }
        }
    }

    // bodySnapshot reads through peek().inputStream(); reach its own loop with a peek view whose
    // InputStream returns 0.
    @Test
    fun `bodySnapshot fails instead of spinning when the peek stream returns 0`() {
        val seed = Io.provider.buffer().also { it.writeUtf8("ignored") }
        val zeroStream =
            object : InputStream() {
                override fun read(): Int = 0

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = 0
            }
        val peekView = object : BufferedSource by seed.peek() {
            override fun inputStream(): InputStream = zeroStream
        }
        val source = object : BufferedSource by seed.peek() {
            override fun peek(): BufferedSource = peekView
        }
        val exception = HttpExceptionFactory.fromResponse(response(Status.INTERNAL_SERVER_ERROR, bodyOf(source)))
        assertTimeoutPreemptively(Duration.ofSeconds(2)) {
            assertFails { exception.bodySnapshot() }
        }
    }

    // Same, but the body is the shipped Okio provider's buffered view of a zero-read Source.
    @Test
    fun `bodySnapshot over the Okio provider and a zero-read Source`() {
        val zero =
            object : Source {
                override fun read(
                    sink: Buffer,
                    byteCount: Long,
                ): Long = 0L

                override fun close() {}
            }
        val exception =
            HttpExceptionFactory.fromResponse(
                response(Status.INTERNAL_SERVER_ERROR, bodyOf(Io.provider.bufferedSource(zero))),
            )
        assertTimeoutPreemptively(Duration.ofSeconds(2)) {
            assertFails { exception.bodySnapshot() }
        }
    }
}
