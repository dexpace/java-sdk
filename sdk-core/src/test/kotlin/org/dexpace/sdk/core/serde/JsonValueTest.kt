/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class JsonValueTest {
    // ----- JsonObject -----

    @Test
    fun `JsonObject preserves insertion order and exposes member lookups`() {
        val obj =
            JsonValue.JsonObject.of(
                linkedMapOf("b" to JsonValue.JsonString("1"), "a" to JsonValue.JsonString("2")),
            )
        assertEquals(listOf("b", "a"), obj.members.keys.toList())
        assertEquals(2, obj.size)
        assertFalse(obj.isEmpty())
        assertEquals(JsonValue.JsonString("1"), obj["b"])
        assertTrue("a" in obj)
        assertFalse("z" in obj)
        assertNull(obj["z"])
    }

    @Test
    fun `JsonObject of an empty map returns the EMPTY singleton`() {
        assertSame(JsonValue.JsonObject.EMPTY, JsonValue.JsonObject.of(emptyMap()))
        assertTrue(JsonValue.JsonObject.EMPTY.isEmpty())
        assertEquals("{}", JsonValue.JsonObject.EMPTY.toString())
    }

    @Test
    fun `JsonObject defensively copies its input`() {
        val mutable = linkedMapOf<String, JsonValue>("k" to JsonValue.JsonBoolean.TRUE)
        val obj = JsonValue.JsonObject.of(mutable)
        mutable["k"] = JsonValue.JsonBoolean.FALSE
        mutable["new"] = JsonValue.JsonNull
        assertEquals(JsonValue.JsonBoolean.TRUE, obj["k"])
        assertEquals(1, obj.size)
    }

    @Test
    fun `JsonObject equality is structural and ignores member order`() {
        val a =
            JsonValue.JsonObject.of(
                linkedMapOf("x" to JsonValue.JsonNumber.of(1), "y" to JsonValue.JsonNumber.of(2)),
            )
        val b =
            JsonValue.JsonObject.of(
                linkedMapOf("y" to JsonValue.JsonNumber.of(2), "x" to JsonValue.JsonNumber.of(1)),
            )
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals<JsonValue>(a, JsonValue.JsonObject.EMPTY)
        assertNotEquals<Any>(a, "not json")
    }

    // ----- JsonArray -----

    @Test
    fun `JsonArray exposes ordered elements`() {
        val arr = JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of(1), JsonValue.JsonNumber.of(2)))
        assertEquals(2, arr.size)
        assertFalse(arr.isEmpty())
        assertEquals(JsonValue.JsonNumber.of(2), arr[1])
        assertEquals(listOf(JsonValue.JsonNumber.of(1), JsonValue.JsonNumber.of(2)), arr.elements)
        assertFailsWith<IndexOutOfBoundsException> { arr[2] }
    }

    @Test
    fun `JsonArray of an empty list returns the EMPTY singleton`() {
        assertSame(JsonValue.JsonArray.EMPTY, JsonValue.JsonArray.of(emptyList()))
        assertTrue(JsonValue.JsonArray.EMPTY.isEmpty())
        assertEquals("[]", JsonValue.JsonArray.EMPTY.toString())
    }

    @Test
    fun `JsonArray defensively copies its input and compares structurally`() {
        val mutable = mutableListOf<JsonValue>(JsonValue.JsonString("x"))
        val arr = JsonValue.JsonArray.of(mutable)
        mutable.add(JsonValue.JsonString("y"))
        assertEquals(1, arr.size)
        assertEquals(JsonValue.JsonArray.of(listOf(JsonValue.JsonString("x"))), arr)
        assertEquals(JsonValue.JsonArray.of(listOf(JsonValue.JsonString("x"))).hashCode(), arr.hashCode())
        assertNotEquals<Any>(arr, JsonValue.JsonString("x"))
    }

    // ----- JsonNumber: grammar -----

    @Test
    fun `JsonNumber of accepts every RFC 8259 number form verbatim`() {
        val valid =
            listOf(
                "0", "-0", "7", "-7", "10", "1234567890", "0.0", "-0.0", "1.10", "100.000",
                "1e5", "1E5", "1e+5", "1e-5", "1.5E-10", "-0e0", "9007199254740993",
                "1.000000000000000001", "1e400", "-1e-400", "123456789012345678901234567890",
            )
        for (literal in valid) {
            assertEquals(literal, JsonValue.JsonNumber.of(literal).literal, "literal $literal")
        }
    }

    @Test
    fun `JsonNumber of rejects text outside the RFC 8259 number grammar`() {
        val invalid =
            listOf(
                "", "-", "+1", "01", "-01", "00", ".5", "1.", "1.e5", "1e", "1e+", "1E-",
                "NaN", "Infinity", "-Infinity", "0x10", " 1", "1 ", "1_000", "1,5", "--1", "1e5.0", "abc",
            )
        for (literal in invalid) {
            val error =
                assertFailsWith<IllegalArgumentException>("literal '$literal'") {
                    JsonValue.JsonNumber.of(literal)
                }
            assertTrue(error.message!!.contains("RFC 8259"))
        }
    }

    // ----- JsonNumber: typed views -----

    @Test
    fun `JsonNumber keeps a large long id exact`() {
        val num = JsonValue.JsonNumber.of("9007199254740993") // 2^53 + 1, not representable as a Double
        assertEquals(9007199254740993L, num.toLongOrNull())
        assertEquals(BigDecimal("9007199254740993"), num.toBigDecimal())
    }

    @Test
    fun `JsonNumber integer views return null for fractions exponents and out-of-range values`() {
        assertNull(JsonValue.JsonNumber.of("1.5").toLongOrNull())
        assertNull(JsonValue.JsonNumber.of("1.5").toIntOrNull())
        assertNull(JsonValue.JsonNumber.of("1e2").toLongOrNull())
        assertNull(JsonValue.JsonNumber.of("99999999999999999999").toLongOrNull())
        assertNull(JsonValue.JsonNumber.of("2147483648").toIntOrNull())
        assertEquals(42, JsonValue.JsonNumber.of("42").toIntOrNull())
    }

    @Test
    fun `JsonNumber toDouble is lossy but never throws for a valid literal`() {
        assertEquals(1.5, JsonValue.JsonNumber.of("1.5").toDouble())
        assertEquals(1.0, JsonValue.JsonNumber.of("1.000000000000000001").toDouble())
        assertEquals(Double.POSITIVE_INFINITY, JsonValue.JsonNumber.of("1e400").toDouble())
        assertEquals(Double.NEGATIVE_INFINITY, JsonValue.JsonNumber.of("-1e400").toDouble())
        assertEquals(0.0, JsonValue.JsonNumber.of("1e-400").toDouble())
    }

    @Test
    fun `JsonNumber toBigDecimal is exact and fails only when the scale leaves the Int range`() {
        assertEquals(BigDecimal("1.000000000000000001"), JsonValue.JsonNumber.of("1.000000000000000001").toBigDecimal())
        assertEquals(BigDecimal("1E+400"), JsonValue.JsonNumber.of("1e400").toBigDecimal())
        // Scale = fraction digits - exponent; the edges of the Int range still parse.
        assertEquals(Int.MIN_VALUE + 1, JsonValue.JsonNumber.of("1e2147483647").toBigDecimal().scale())
        assertEquals(Int.MAX_VALUE, JsonValue.JsonNumber.of("1e-2147483647").toBigDecimal().scale())
        for (literal in listOf("1e9999999999", "1e-2147483648", "0.5e-2147483647", "1e2147483648")) {
            assertFailsWith<NumberFormatException>(literal) { JsonValue.JsonNumber.of(literal).toBigDecimal() }
        }
    }

    @Test
    fun `JsonNumber equality is lexical`() {
        assertEquals(JsonValue.JsonNumber.of("1.0"), JsonValue.JsonNumber.of("1.0"))
        assertEquals(JsonValue.JsonNumber.of("1.0").hashCode(), JsonValue.JsonNumber.of("1.0").hashCode())
        assertNotEquals(JsonValue.JsonNumber.of("1.0"), JsonValue.JsonNumber.of("1.00"))
        assertNotEquals<Any>(JsonValue.JsonNumber.of("1"), JsonValue.JsonString("1"))
        assertEquals(
            0,
            JsonValue.JsonNumber.of("1.0").toBigDecimal().compareTo(JsonValue.JsonNumber.of("1.00").toBigDecimal()),
        )
    }

    @Test
    fun `JsonNumber factories render valid literals`() {
        assertEquals("42", JsonValue.JsonNumber.of(42).literal)
        assertEquals("-42", JsonValue.JsonNumber.of(-42L).literal)
        assertEquals("1.50", JsonValue.JsonNumber.of(BigDecimal("1.50")).literal)
        // BigDecimal.toString keeps a negative scale as an exponent instead of expanding it.
        assertEquals("1E+400", JsonValue.JsonNumber.of(BigDecimal("1e400")).literal)
        assertEquals("1E-400", JsonValue.JsonNumber.of(BigDecimal("1e-400")).literal)
        assertEquals(JsonValue.JsonNumber.of("1E+400"), JsonValue.JsonNumber.of(BigDecimal("1e400")))
    }

    // ----- JsonString / JsonBoolean / JsonNull -----

    @Test
    fun `JsonBoolean of returns the matching singleton`() {
        assertSame(JsonValue.JsonBoolean.TRUE, JsonValue.JsonBoolean.of(true))
        assertSame(JsonValue.JsonBoolean.FALSE, JsonValue.JsonBoolean.of(false))
        assertEquals("false", JsonValue.JsonBoolean.FALSE.toString())
        assertTrue(JsonValue.JsonBoolean.TRUE.value)
        assertEquals(true.hashCode(), JsonValue.JsonBoolean.TRUE.hashCode())
        assertNotEquals<JsonValue>(JsonValue.JsonBoolean.TRUE, JsonValue.JsonBoolean.FALSE)
        assertNotEquals<Any>(JsonValue.JsonBoolean.TRUE, JsonValue.JsonString("true"))
    }

    @Test
    fun `Null is a singleton and reports isNull`() {
        assertTrue(JsonValue.JsonNull.isNull)
        assertFalse(JsonValue.JsonString("x").isNull)
        assertFalse(JsonValue.JsonNumber.of(0).isNull)
        assertEquals("null", JsonValue.JsonNull.toString())
    }

    // ----- toString rendering -----

    @Test
    fun `toString renders compact JSON with string escaping`() {
        val tree =
            JsonValue.JsonObject.of(
                linkedMapOf(
                    "name" to JsonValue.JsonString("a\"b\\c\nd\re\tf\bg\u000Ch\u0001"),
                    "list" to
                        JsonValue.JsonArray.of(
                            listOf(JsonValue.JsonNumber.of("1.50"), JsonValue.JsonBoolean.TRUE, JsonValue.JsonNull),
                        ),
                ),
            )
        assertEquals(
            """{"name":"a\"b\\c\nd\re\tf\bg\fh\u0001","list":[1.50,true,null]}""",
            tree.toString(),
        )
    }
}
