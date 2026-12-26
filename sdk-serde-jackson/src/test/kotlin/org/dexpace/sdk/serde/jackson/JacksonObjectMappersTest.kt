/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.serde.jackson

import com.fasterxml.jackson.databind.exc.MismatchedInputException
import com.fasterxml.jackson.module.kotlin.readValue
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class JacksonObjectMappersTest {
    data class Simple(val name: String, val count: Int)

    data class WithInstant(val occurredAt: Instant)

    data class Numbers(val count: Int, val ratio: Double)

    data class Flag(val enabled: Boolean)

    data class Label(val text: String)

    @Test
    fun `default mapper deserializes JSON with extra field successfully`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        // The DTO has fields name+count; the JSON adds an unknown 'extra'. FAIL_ON_UNKNOWN=false
        // must allow this and yield a well-formed Simple.
        val json = """{"name":"alice","count":3,"extra":"ignored"}"""
        val parsed: Simple = mapper.readValue(json)
        assertEquals(Simple("alice", 3), parsed)
    }

    @Test
    fun `ISO-8601 instant round-trip not numeric timestamp`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        val moment = Instant.parse("2026-01-15T10:30:00Z")
        val serialized = mapper.writeValueAsString(WithInstant(moment))
        // WRITE_DATES_AS_TIMESTAMPS=false → string form, not a number.
        assertTrue(
            serialized.contains("\"2026-01-15T10:30:00Z\""),
            "Expected ISO-8601 string form, got: $serialized",
        )
        val parsed: WithInstant = mapper.readValue(serialized)
        assertEquals(moment, parsed.occurredAt)
    }

    @Test
    fun `default mapper is a fresh instance each call`() {
        val a = JacksonObjectMappers.defaultObjectMapper()
        val b = JacksonObjectMappers.defaultObjectMapper()
        // Distinct mappers — caller-owned, no shared mutable state.
        assertTrue(a !== b)
    }

    // ----- Coercion lockdown (#24): mismatched scalar shapes must fail, not coerce silently -----

    @Test
    fun `default mapper leaves the caller's streams open on write and read`() {
        // Jackson closes a stream it writes to or reads from unless told not to; the SDK's mapper
        // leaves a caller-owned stream open, so the caller can keep using it.
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        val sink = ByteArrayOutputStream()
        var outputCloses = 0
        val output =
            object : FilterOutputStream(sink) {
                override fun close() {
                    outputCloses++
                }
            }
        mapper.writeValue(output, Simple("alice", 3))
        assertEquals(0, outputCloses, "writeValue must not close the caller's OutputStream")

        var inputCloses = 0
        val input =
            object : FilterInputStream(ByteArrayInputStream(sink.toByteArray())) {
                override fun close() {
                    inputCloses++
                }
            }
        assertEquals(Simple("alice", 3), mapper.readValue<Simple>(input))
        assertEquals(0, inputCloses, "readValue must not close the caller's InputStream")
    }

    @Test
    fun `string for an integer field is rejected, not coerced`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        // The headline case: a wire string "5" must NOT slip into a numeric field.
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Numbers>("""{"count":"5","ratio":1.5}""")
        }
    }

    @Test
    fun `string for a floating-point field is rejected, not coerced`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Numbers>("""{"count":5,"ratio":"1.5"}""")
        }
    }

    @Test
    fun `string for a boolean field is rejected, not coerced`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Flag>("""{"enabled":"true"}""")
        }
    }

    @Test
    fun `number for a string field is rejected, not coerced`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Label>("""{"text":5}""")
        }
    }

    @Test
    fun `boolean for a string field is rejected, not coerced`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Label>("""{"text":true}""")
        }
    }

    @Test
    fun `genuine numeric, floating-point, boolean and string values still bind`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        // The lockdown must not break correctly-typed payloads.
        assertEquals(Numbers(5, 1.5), mapper.readValue<Numbers>("""{"count":5,"ratio":1.5}"""))
        assertEquals(Flag(true), mapper.readValue<Flag>("""{"enabled":true}"""))
        assertEquals(Label("hi"), mapper.readValue<Label>("""{"text":"hi"}"""))
    }

    @Test
    fun `integer for a floating-point field still widens`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        // int -> double is a numeric widening, not a cross-shape coercion: it must keep working.
        assertEquals(Numbers(1, 2.0), mapper.readValue<Numbers>("""{"count":1,"ratio":2}"""))
    }

    @Test
    fun `floating-point for an integer field is rejected, not truncated`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        // 1.5 -> Int would silently truncate to 1; the lossy narrowing must fail loudly instead.
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Numbers>("""{"count":1.5,"ratio":2.0}""")
        }
    }

    @Test
    fun `boolean for a floating-point field is rejected, not coerced`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        // Symmetric with the boolean<->integer rejections: true must not become 1.0.
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Numbers>("""{"count":1,"ratio":true}""")
        }
    }

    @Test
    fun `empty string for an integer field is rejected, not coerced to null or zero`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        // Jackson otherwise turns "" into a null/zero scalar, masking a malformed payload.
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Numbers>("""{"count":"","ratio":1.5}""")
        }
    }

    @Test
    fun `empty string for a floating-point field is rejected, not coerced to null or zero`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Numbers>("""{"count":5,"ratio":""}""")
        }
    }

    @Test
    fun `empty string for a boolean field is rejected, not coerced to null`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        assertFailsWith<MismatchedInputException> {
            mapper.readValue<Flag>("""{"enabled":""}""")
        }
    }

    @Test
    fun `empty string still binds to a string field`() {
        val mapper = JacksonObjectMappers.defaultObjectMapper()
        // "" is a legitimate string value: the lockdown must not reject it for a textual target.
        assertEquals(Label(""), mapper.readValue<Label>("""{"text":""}"""))
    }
}
