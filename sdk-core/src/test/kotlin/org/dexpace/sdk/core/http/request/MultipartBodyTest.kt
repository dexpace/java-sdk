/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.TypeRef
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class MultipartBodyTest {
    private val tempFiles = mutableListOf<Path>()

    @AfterTest
    fun cleanup() {
        for (path in tempFiles.reversed()) {
            try {
                Files.deleteIfExists(path)
            } catch (_: Throwable) {
                // best effort
            }
        }
        tempFiles.clear()
    }

    private fun tempFile(content: ByteArray): Path {
        val p = Files.createTempFile("multipart-test", ".bin")
        Files.write(p, content)
        tempFiles.add(p)
        return p
    }

    /** A trivial [Serde] that encodes any value as raw UTF-8 — no Jackson in core. */
    private object StringSerde : Serde {
        override val mediaType: MediaType = CommonMediaTypes.TEXT_PLAIN

        override fun <T : Any> encode(
            value: T,
            type: TypeRef<T>,
            output: OutputStream,
        ) {
            output.write(value.toString().toByteArray(Charsets.UTF_8))
        }

        override fun <T : Any> decode(
            input: InputStream,
            type: TypeRef<T>,
        ): T = throw UnsupportedOperationException()
    }

    private val stringType = TypeRef.of(String::class.java)

    private fun encodedPart(
        name: String,
        value: String,
        mediaType: MediaType = StringSerde.mediaType,
    ): MultipartBody.Part =
        MultipartBody.Part.create(
            name,
            RequestBody.encoded(StringSerde, value, stringType, mediaType),
        )

    private fun drain(body: RequestBody): ByteArray {
        val buf = Io.provider.buffer()
        body.writeTo(buf)
        return buf.snapshot()
    }

    // ---------------------------------------------------------------------
    // Boundary + content type
    // ---------------------------------------------------------------------

    @Test
    fun `generated boundary is unique per call and token-safe`() {
        val a = MultipartBody.generateBoundary()
        val b = MultipartBody.generateBoundary()
        assertNotEquals(a, b)
        assertTrue(a.startsWith("dexpace-"))
        assertTrue(a.all { it.isLetterOrDigit() || it == '-' })
    }

    @Test
    fun `media type is multipart form-data with boundary parameter`() {
        val body =
            MultipartBody.builder()
                .boundary("abc123")
                .addPart(encodedPart("field", "value"))
                .build()
        val mediaType = body.mediaType()
        assertEquals("multipart", mediaType.type)
        assertEquals("form-data", mediaType.subtype)
        assertEquals("abc123", mediaType.parameters["boundary"])
        assertEquals("multipart/form-data;boundary=abc123", mediaType.toString())
    }

    @Test
    fun `empty body is rejected`() {
        assertFailsWith<IllegalArgumentException> { MultipartBody.builder().build() }
    }

    @Test
    fun `empty boundary is rejected`() {
        assertFailsWith<IllegalArgumentException> { MultipartBody.builder().boundary("") }
    }

    // ---------------------------------------------------------------------
    // contentLength matches writeTo — the core invariant
    // ---------------------------------------------------------------------

    @Test
    fun `contentLength matches bytes written for value parts`() {
        val body =
            MultipartBody.builder()
                .boundary("len-check")
                .addPart(encodedPart("a", "hello", CommonMediaTypes.TEXT_PLAIN))
                .addPart(encodedPart("b", "world"))
                .build()
        val written = drain(body)
        assertEquals(written.size.toLong(), body.contentLength())
    }

    @Test
    fun `contentLength matches bytes written for mixed file and value parts`() {
        val file = tempFile("file-contents-1234567890".toByteArray())
        val body =
            MultipartBody.builder()
                .boundary("mixed-check")
                .addPart(encodedPart("meta", "some-json", CommonMediaTypes.APPLICATION_JSON))
                .addFile("upload", file, "report.bin", CommonMediaTypes.APPLICATION_OCTET_STREAM)
                .build()
        val written = drain(body)
        assertEquals(written.size.toLong(), body.contentLength())
    }

    @Test
    fun `contentLength is unknown when a part body length is unknown`() {
        val unknownBody =
            object : RequestBody() {
                override fun mediaType(): MediaType? = null

                override fun contentLength(): Long = -1

                override fun writeTo(sink: BufferedSink) {
                    sink.writeUtf8("x")
                }
            }
        val body =
            MultipartBody.builder()
                .boundary("unknown")
                .addPart(MultipartBody.Part.create("a", unknownBody))
                .build()
        assertEquals(-1L, body.contentLength())
    }

    // ---------------------------------------------------------------------
    // Wire-format round trip
    // ---------------------------------------------------------------------

    @Test
    fun `multi-part wire format is correct`() {
        val body =
            MultipartBody.builder()
                .boundary("BOUNDARY")
                .addPart(encodedPart("name", "Omar", CommonMediaTypes.TEXT_PLAIN))
                .build()
        val wire = String(drain(body), Charsets.UTF_8)
        val expected =
            "--BOUNDARY\r\n" +
                "Content-Disposition: form-data; name=\"name\"\r\n" +
                "Content-Type: text/plain\r\n" +
                "\r\n" +
                "Omar\r\n" +
                "--BOUNDARY--\r\n"
        assertEquals(expected, wire)
    }

    @Test
    fun `file part emits filename in content disposition`() {
        val file = tempFile("PNGDATA".toByteArray())
        val body =
            MultipartBody.builder()
                .boundary("B")
                .addFile("image", file, "photo.png", CommonMediaTypes.IMAGE_PNG)
                .build()
        val wire = String(drain(body), Charsets.UTF_8)
        assertContains(wire, "Content-Disposition: form-data; name=\"image\"; filename=\"photo.png\"")
        assertContains(wire, "Content-Type: image/png")
        assertContains(wire, "PNGDATA")
    }

    @Test
    fun `closing delimiter terminates the body exactly once`() {
        val body =
            MultipartBody.builder()
                .boundary("END")
                .addPart(encodedPart("a", "1"))
                .addPart(encodedPart("b", "2"))
                .build()
        val wire = String(drain(body), Charsets.UTF_8)
        assertTrue(wire.endsWith("--END--\r\n"))
        assertEquals(2, "--END\r\n".toRegex().findAll(wire).count())
    }

    @Test
    fun `name and filename with special characters are escaped`() {
        val file = tempFile("x".toByteArray())
        val body =
            MultipartBody.builder()
                .boundary("B")
                .addFile("na\"me", file, "a\r\nb\"c.txt")
                .build()
        val wire = String(drain(body), Charsets.UTF_8)
        assertContains(wire, "name=\"na%22me\"")
        assertContains(wire, "filename=\"a%0D%0Ab%22c.txt\"")
        assertFalse(wire.contains("a\r\nb"))
    }

    // ---------------------------------------------------------------------
    // Replayability
    // ---------------------------------------------------------------------

    @Test
    fun `body of all replayable parts is replayable and produces identical bytes`() {
        val file = tempFile("filedata".toByteArray())
        val body =
            MultipartBody.builder()
                .boundary("REPLAY")
                .addPart(encodedPart("a", "value"))
                .addFile("f", file)
                .build()
        assertTrue(body.isReplayable())
        assertSame(body, body.toReplayable(1024L))
        val first = drain(body)
        val second = drain(body)
        assertEquals(String(first, Charsets.UTF_8), String(second, Charsets.UTF_8))
    }

    @Test
    fun `body with a non-replayable part is not replayable but can be buffered`() {
        val oneShot =
            object : RequestBody() {
                override fun mediaType(): MediaType = CommonMediaTypes.TEXT_PLAIN

                override fun contentLength(): Long = 8

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: BufferedSink) {
                    sink.writeUtf8("streamed")
                }
            }
        val body =
            MultipartBody.builder()
                .boundary("ONESHOT")
                .addPart(MultipartBody.Part.create("a", oneShot))
                .build()
        assertFalse(body.isReplayable())
        val replayable = body.toReplayable(1024L)
        assertNotEquals(body, replayable)
        assertTrue(replayable.isReplayable())
        val rendered = String(drain(replayable), Charsets.UTF_8)
        assertContains(rendered, "streamed")
        assertContains(rendered, "--ONESHOT--\r\n")
    }

    @Test
    fun `encoded part uses the serde and carries the declared media type`() {
        val body =
            MultipartBody.builder()
                .boundary("S")
                .addPart(encodedPart("payload", "raw-value", CommonMediaTypes.APPLICATION_JSON))
                .build()
        val wire = String(drain(body), Charsets.UTF_8)
        assertContains(wire, "Content-Type: application/json")
        assertContains(wire, "raw-value")
    }

    @Test
    fun `encoded part without an explicit media type defaults its Content-Type to the serde mediaType`() {
        val body =
            MultipartBody.builder()
                .boundary("D")
                .addPart(
                    MultipartBody.Part.create("payload", RequestBody.encoded(StringSerde, "raw-value", stringType)),
                )
                .build()
        val wire = String(drain(body), Charsets.UTF_8)
        assertContains(wire, "Content-Type: text/plain")
        assertContains(wire, "raw-value")
    }

    @Test
    fun `parts is a defensive copy`() {
        val builder = MultipartBody.builder().boundary("B").addPart(encodedPart("a", "1"))
        val body = builder.build()
        assertEquals(1, body.parts.size)
        builder.addPart(encodedPart("b", "2"))
        assertEquals(1, body.parts.size)
    }

    @Test
    fun `empty part name is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            MultipartBody.Part.create("", RequestBody.encoded(StringSerde, "v", stringType))
        }
    }

    // ---------------------------------------------------------------------
    // Boundary validation (RFC 2046)
    // ---------------------------------------------------------------------

    @Test
    fun `boundary containing CRLF is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            MultipartBody.builder().boundary("x\r\nX-Injected: evil")
        }
    }

    @Test
    fun `boundary containing a space is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            MultipartBody.builder().boundary("has space")
        }
    }

    @Test
    fun `boundary longer than 70 characters is rejected`() {
        assertFailsWith<IllegalArgumentException> {
            MultipartBody.builder().boundary("a".repeat(71))
        }
    }

    @Test
    fun `boundary of allowed bcharsnospace characters is accepted`() {
        val allowed = "AaZz09'()+_,-./:=?"
        val body =
            MultipartBody.builder()
                .boundary(allowed)
                .addPart(encodedPart("a", "1"))
                .build()
        assertEquals(allowed, body.boundary)
        assertEquals(allowed, body.mediaType().parameters["boundary"])
        assertContains(String(drain(body), Charsets.UTF_8), "--$allowed\r\n")
    }

    // ---------------------------------------------------------------------
    // newBuilder
    // ---------------------------------------------------------------------

    @Test
    fun `newBuilder preserves boundary and parts and supports appending`() {
        val original =
            MultipartBody.builder()
                .boundary("orig")
                .addPart(encodedPart("a", "1"))
                .build()
        val derived =
            original.newBuilder()
                .addPart(encodedPart("b", "2"))
                .build()
        assertEquals("orig", derived.boundary)
        assertEquals(2, derived.parts.size)
        assertEquals(1, original.parts.size)
        val wire = String(drain(derived), Charsets.UTF_8)
        assertContains(wire, "--orig\r\n")
        assertContains(wire, "name=\"a\"")
        assertContains(wire, "name=\"b\"")
    }
}
