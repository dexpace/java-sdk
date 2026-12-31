/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.annotation.JsonProperty
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.annotation.JsonDeserialize
import com.fasterxml.jackson.databind.annotation.JsonPOJOBuilder
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerdeException
import org.dexpace.sdk.core.serde.SerializationException
import org.dexpace.sdk.core.serde.Tristate
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.decode
import org.dexpace.sdk.core.serde.encodeToBytes
import org.dexpace.sdk.core.serde.typeRef
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.time.Instant
import java.util.Optional
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class JacksonSerdeTest {
    data class Inner(val tag: String, val score: Int)

    data class PatchDto(
        val name: String = "",
        val description: Tristate<String> = Tristate.Absent,
    )

    data class FullModel(
        val name: String,
        val children: List<Inner>,
        val createdAt: Instant,
        val nickname: Optional<String>,
        val description: Tristate<String> = Tristate.Absent,
    )

    data class Batch(val items: List<Inner>)

    private inline fun <reified T : Any> Serde.encodeString(value: T): String =
        encodeToBytes(value, typeRef<T>()).decodeToString()

    private inline fun <reified T : Any> Serde.decodeString(json: String): T = decode(json.toByteArray(), typeRef<T>())

    @Test
    fun `mediaType is application json`() {
        assertEquals(MediaType.APPLICATION_JSON, JacksonSerde.withDefaults().mediaType)
    }

    @Test
    fun `round-trip Kotlin data class with nested object, list, Instant, optional, Tristate`() {
        val serde = JacksonSerde.withDefaults()
        val original =
            FullModel(
                name = "root",
                children = listOf(Inner("a", 1), Inner("b", 2)),
                createdAt = Instant.parse("2026-03-01T12:00:00Z"),
                nickname = Optional.of("buddy"),
                description = Tristate.Present("readable"),
            )
        val asString = serde.encodeString(original)
        val parsed: FullModel = serde.decodeString(asString)
        assertEquals(original, parsed)
    }

    @Test
    fun `encode to byte array and round-trip`() {
        val serde = JacksonSerde.withDefaults()
        val item = Inner("x", 42)
        val type = TypeRef.of(Inner::class.java)
        val bytes = serde.encodeToBytes(item, type)
        assertEquals(item, serde.decode(bytes, type))
    }

    @Test
    fun `encode to OutputStream does not close the stream`() {
        val serde = JacksonSerde.withDefaults()
        val baos = ByteArrayOutputStream()
        val tracker = TrackingOutputStream(baos)
        serde.encode(Inner("y", 7), TypeRef.of(Inner::class.java), tracker)
        assertTrue(tracker.bytesWritten > 0)
        assertEquals(0, tracker.closeCount, "Serde.encode must not close caller-owned OutputStream")
    }

    @Test
    fun `decode with TypeRef of concrete class returns the concrete DTO type`() {
        val serde = JacksonSerde.withDefaults()
        val json = """{"tag":"t","score":99}"""
        val dto: Inner = serde.decode(json.toByteArray(), TypeRef.of(Inner::class.java))
        assertEquals(Inner("t", 99), dto)
        assertEquals("t", dto.tag)
        assertEquals(99, dto.score)
    }

    @Test
    fun `decode handles parametric TypeRef from stream and byte array without Jackson types at call site`() {
        val serde = JacksonSerde.withDefaults()
        val json = """[{"tag":"a","score":1},{"tag":"b","score":2}]"""
        val captured = object : TypeRef<List<Inner>>() {}
        val constructed = TypeRef.listOf(TypeRef.of(Inner::class.java))

        assertEquals(listOf(Inner("a", 1), Inner("b", 2)), serde.decode(json.toByteArray(), captured))
        assertEquals(
            listOf(Inner("a", 1), Inner("b", 2)),
            serde.decode(ByteArrayInputStream(json.toByteArray()), constructed),
        )
    }

    @Test
    fun `create from plain mapper leaves caller OutputStream and InputStream open`() {
        val serde = JacksonSerde.create(ObjectMapper().registerKotlinModule())
        val innerType = TypeRef.of(Inner::class.java)
        val outTracker = TrackingOutputStream(ByteArrayOutputStream())
        serde.encode(Inner("open", 1), innerType, outTracker)
        assertTrue(outTracker.bytesWritten > 0)
        assertEquals(0, outTracker.closeCount, "create(plain mapper) must not close caller OutputStream")

        val json = """{"tag":"s","score":5}"""
        val inTracker = TrackingInputStream(ByteArrayInputStream(json.toByteArray()))
        val dto = serde.decode(inTracker, innerType)
        assertEquals(Inner("s", 5), dto)
        assertEquals(0, inTracker.closeCount, "create(plain mapper) must not close caller InputStream")
    }

    @Test
    fun `an IO error of the stream while a list element is read propagates unwrapped`() {
        val serde = JacksonSerde.withDefaults()
        val reads =
            listOf<Pair<String, (InputStream) -> Any>>(
                "Batch" to { serde.decode(it, TypeRef.of(Batch::class.java)) },
                "List<Inner>" to { serde.decode(it, object : TypeRef<List<Inner>>() {}) },
            )
        for ((label, read) in reads) {
            val list = """[{"tag":"a","score":1},{"tag":"b","sc"""
            val json = if (label == "Batch") """{"items":$list""" else list
            val reset = IOException("Connection reset")
            val broken = SequenceInputStream(json.byteInputStream(), FailingInputStream(reset))
            assertSame(reset, assertFailsWith<IOException>(label) { read(broken) }, label)
            assertFailsWith<DeserializationException>(label) { read(json.byteInputStream()) }
        }
    }

    @Test
    fun `malformed UCS-4 BOM yields DeserializationException while stream CharConversionException propagates`() {
        val serde = JacksonSerde.withDefaults()
        val type = TypeRef.of(Inner::class.java)
        val ucs4 = byteArrayOf(0xFE.toByte(), 0xFF.toByte(), 0x00, 0x00)

        val streamEx = assertFailsWith<DeserializationException> { serde.decode(ByteArrayInputStream(ucs4), type) }
        assertTrue(streamEx.cause is java.io.CharConversionException, "expected CharConversionException: $streamEx")
        val bytesEx = assertFailsWith<DeserializationException> { serde.decode(ucs4, type) }
        assertTrue(bytesEx.cause is java.io.CharConversionException, "expected CharConversionException: $bytesEx")

        val streamCharErr = java.io.CharConversionException("underlying stream encoding fault")
        val thrown =
            assertFailsWith<java.io.CharConversionException> {
                serde.decode(FailingInputStream(streamCharErr), type)
            }
        assertSame(streamCharErr, thrown)
    }

    private class FailingInputStream(private val failure: IOException) : InputStream() {
        override fun read(): Int = throw failure
    }

    // ----- create(mapper) registers TristateModule on copy only -----

    @Test
    fun `create from a bare ObjectMapper round-trips Tristate present, absent, and null`() {
        val serde = JacksonSerde.create(ObjectMapper().registerKotlinModule())

        val present = serde.encodeString(PatchDto(name = "x", description = Tristate.Present("patch-value")))
        assertTrue(present.contains("\"description\""), present)
        assertTrue(present.contains("\"patch-value\""), present)

        val absent = serde.encodeString(PatchDto(name = "y", description = Tristate.Absent))
        assertFalse(absent.contains("\"description\""), absent)

        val explicitNull = serde.encodeString(PatchDto(name = "z", description = Tristate.Null))
        assertTrue(explicitNull.contains("\"description\":null"), explicitNull)
    }

    @Test
    fun `create does not mutate the caller's original mapper`() {
        val original = ObjectMapper().registerKotlinModule()
        JacksonSerde.create(original)
        val dto = PatchDto(name = "check", description = Tristate.Absent)
        val json = original.writeValueAsString(dto)
        assertTrue(json.contains("\"description\""), "Original mapper must not be mutated: $json")
    }

    @Test
    fun `create with registerTristateModule false skips auto-registration`() {
        val pre = ObjectMapper().registerKotlinModule().also { it.registerModule(TristateModule()) }
        val serde = JacksonSerde.create(pre, registerTristateModule = false)
        val dto = PatchDto(name = "a", description = Tristate.Present("v"))
        val json = serde.encodeString(dto)
        assertTrue(json.contains("\"description\""))
        assertTrue(json.contains("\"v\""))
    }

    @JsonDeserialize(builder = BuilderModel.Builder::class)
    class BuilderModel private constructor(
        val title: String,
        val priority: Int,
    ) {
        override fun equals(other: Any?): Boolean =
            other is BuilderModel && other.title == title && other.priority == priority

        override fun hashCode(): Int = title.hashCode() * 31 + priority

        @JsonPOJOBuilder(withPrefix = "set")
        class Builder {
            private var title: String = ""
            private var priority: Int = 0

            fun setTitle(
                @JsonProperty("title") value: String,
            ): Builder {
                this.title = value
                return this
            }

            fun setPriority(
                @JsonProperty("priority") value: Int,
            ): Builder {
                this.priority = value
                return this
            }

            fun build(): BuilderModel = BuilderModel(title, priority)
        }
    }

    @Test
    fun `builder-style Java class with JsonDeserialize builder deserializes correctly`() {
        val serde = JacksonSerde.withDefaults()
        val parsed: BuilderModel = serde.decodeString("""{"title":"task","priority":5}""")
        assertNotNull(parsed)
        assertEquals("task", parsed.title)
        assertEquals(5, parsed.priority)
    }

    @Test
    fun `JacksonSerde create from caller-supplied mapper produces a working serde backed by a copy`() {
        val mapper = JacksonObjectMappers.createDefault()
        val serde = JacksonSerde.create(mapper)
        assertFalse(serde.mapper === mapper, "create() must back the serde with a copy, not the original mapper")
        val dto = Inner("check", 1)
        assertEquals(dto, serde.decodeString<Inner>(serde.encodeString(dto)))
    }

    // ----- SPI error wrapping -----

    class SelfReferential {
        @Suppress("unused")
        val self: SelfReferential get() = this
    }

    @Test
    fun `decode from malformed JSON surfaces DeserializationException not a Jackson type`() {
        val serde = JacksonSerde.withDefaults()
        val innerType = TypeRef.of(Inner::class.java)
        val ex =
            assertFailsWith<DeserializationException> {
                serde.decode("""{"tag": """.toByteArray(), innerType)
            }
        assertTrue(SerdeException::class.java.isInstance(ex))
        assertFalse(JsonProcessingException::class.java.isInstance(ex))
        assertNotNull(ex.cause)
        assertTrue(JsonProcessingException::class.java.isInstance(ex.cause))

        assertFailsWith<DeserializationException> {
            serde.decode(ByteArrayInputStream("""{"tag": 1, """.toByteArray()), innerType)
        }
    }

    @Test
    fun `decoding the JSON literal null throws DeserializationException`() {
        val serde = JacksonSerde.withDefaults()
        val nullBytes = "null".toByteArray()
        val ref = TypeRef.of(Inner::class.java)
        assertFailsWith<DeserializationException> { serde.decode(nullBytes, ref) }
        assertFailsWith<DeserializationException> { serde.decode(ByteArrayInputStream(nullBytes), ref) }
    }

    @Test
    fun `type-mismatch payload surfaces DeserializationException`() {
        val serde = JacksonSerde.withDefaults()
        val ex =
            assertFailsWith<DeserializationException> {
                serde.decodeString<Inner>("""{"tag":"t","score":{"nested":1}}""")
            }
        assertTrue(JsonProcessingException::class.java.isInstance(ex.cause))
    }

    @Test
    fun `encode of an unserializable value surfaces SerializationException`() {
        val serde = JacksonSerde.withDefaults()
        val type = TypeRef.of(SelfReferential::class.java)
        val ex = assertFailsWith<SerializationException> { serde.encodeToBytes(SelfReferential(), type) }
        assertTrue(SerdeException::class.java.isInstance(ex))
        assertFalse(JsonProcessingException::class.java.isInstance(ex))
        assertNotNull(ex.cause)

        assertFailsWith<SerializationException> {
            serde.encode(SelfReferential(), type, ByteArrayOutputStream())
        }
    }

    private class TrackingOutputStream(private val sink: ByteArrayOutputStream) : java.io.OutputStream() {
        var bytesWritten: Int = 0
            private set
        var closeCount: Int = 0
            private set

        override fun write(b: Int) {
            sink.write(b)
            bytesWritten += 1
        }

        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) {
            sink.write(b, off, len)
            bytesWritten += len
        }

        override fun close() {
            closeCount += 1
            super.close()
        }
    }

    private class TrackingInputStream(private val delegate: InputStream) : InputStream() {
        var closeCount: Int = 0
            private set

        override fun read(): Int = delegate.read()

        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = delegate.read(b, off, len)

        override fun available(): Int = delegate.available()

        override fun close() {
            closeCount += 1
            delegate.close()
        }
    }
}
