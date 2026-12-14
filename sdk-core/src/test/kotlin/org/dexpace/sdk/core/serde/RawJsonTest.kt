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

class RawJsonTest {
    // ----- Obj -----

    @Test
    fun `Obj preserves insertion order and exposes member lookups`() {
        val obj = RawJson.Obj.of(linkedMapOf("b" to RawJson.Str("1"), "a" to RawJson.Str("2")))
        assertEquals(listOf("b", "a"), obj.members.keys.toList())
        assertEquals(2, obj.size)
        assertFalse(obj.isEmpty())
        assertEquals(RawJson.Str("1"), obj["b"])
        assertTrue("a" in obj)
        assertFalse("z" in obj)
        assertNull(obj["z"])
    }

    @Test
    fun `Obj of an empty map returns the EMPTY singleton`() {
        assertSame(RawJson.Obj.EMPTY, RawJson.Obj.of(emptyMap()))
        assertTrue(RawJson.Obj.EMPTY.isEmpty())
        assertEquals("{}", RawJson.Obj.EMPTY.toString())
    }

    @Test
    fun `Obj defensively copies its input`() {
        val mutable = linkedMapOf<String, RawJson>("k" to RawJson.Bool.TRUE)
        val obj = RawJson.Obj.of(mutable)
        mutable["k"] = RawJson.Bool.FALSE
        mutable["new"] = RawJson.Null
        assertEquals(RawJson.Bool.TRUE, obj["k"])
        assertEquals(1, obj.size)
    }

    @Test
    fun `Obj equality is structural and ignores member order`() {
        val a = RawJson.Obj.of(linkedMapOf("x" to RawJson.Num.of(1), "y" to RawJson.Num.of(2)))
        val b = RawJson.Obj.of(linkedMapOf("y" to RawJson.Num.of(2), "x" to RawJson.Num.of(1)))
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals<RawJson>(a, RawJson.Obj.EMPTY)
        assertNotEquals<Any>(a, "not json")
    }

    // ----- Arr -----

    @Test
    fun `Arr exposes ordered elements`() {
        val arr = RawJson.Arr.of(listOf(RawJson.Num.of(1), RawJson.Num.of(2)))
        assertEquals(2, arr.size)
        assertFalse(arr.isEmpty())
        assertEquals(RawJson.Num.of(2), arr[1])
        assertEquals(listOf(RawJson.Num.of(1), RawJson.Num.of(2)), arr.elements)
        assertFailsWith<IndexOutOfBoundsException> { arr[2] }
    }

    @Test
    fun `Arr of an empty list returns the EMPTY singleton`() {
        assertSame(RawJson.Arr.EMPTY, RawJson.Arr.of(emptyList()))
        assertTrue(RawJson.Arr.EMPTY.isEmpty())
        assertEquals("[]", RawJson.Arr.EMPTY.toString())
    }

    @Test
    fun `Arr defensively copies its input and compares structurally`() {
        val mutable = mutableListOf<RawJson>(RawJson.Str("x"))
        val arr = RawJson.Arr.of(mutable)
        mutable.add(RawJson.Str("y"))
        assertEquals(1, arr.size)
        assertEquals(RawJson.Arr.of(listOf(RawJson.Str("x"))), arr)
        assertEquals(RawJson.Arr.of(listOf(RawJson.Str("x"))).hashCode(), arr.hashCode())
        assertNotEquals<Any>(arr, RawJson.Str("x"))
    }

    // ----- Num: grammar -----

    @Test
    fun `Num of accepts every RFC 8259 number form verbatim`() {
        val valid =
            listOf(
                "0", "-0", "7", "-7", "10", "1234567890", "0.0", "-0.0", "1.10", "100.000",
                "1e5", "1E5", "1e+5", "1e-5", "1.5E-10", "-0e0", "9007199254740993",
                "1.000000000000000001", "1e400", "-1e-400", "123456789012345678901234567890",
            )
        for (literal in valid) {
            assertEquals(literal, RawJson.Num.of(literal).literal, "literal $literal")
        }
    }

    @Test
    fun `Num of rejects text outside the RFC 8259 number grammar`() {
        val invalid =
            listOf(
                "", "-", "+1", "01", "-01", "00", ".5", "1.", "1.e5", "1e", "1e+", "1E-",
                "NaN", "Infinity", "-Infinity", "0x10", " 1", "1 ", "1_000", "1,5", "--1", "1e5.0", "abc",
            )
        for (literal in invalid) {
            val error = assertFailsWith<IllegalArgumentException>("literal '$literal'") { RawJson.Num.of(literal) }
            assertTrue(error.message!!.contains("RFC 8259"))
        }
    }

    // ----- Num: typed views -----

    @Test
    fun `Num keeps a large long id exact`() {
        val num = RawJson.Num.of("9007199254740993") // 2^53 + 1, not representable as a Double
        assertEquals(9007199254740993L, num.toLongOrNull())
        assertEquals(BigDecimal("9007199254740993"), num.toBigDecimal())
    }

    @Test
    fun `Num integer views return null for fractions exponents and out-of-range values`() {
        assertNull(RawJson.Num.of("1.5").toLongOrNull())
        assertNull(RawJson.Num.of("1.5").toIntOrNull())
        assertNull(RawJson.Num.of("1e2").toLongOrNull())
        assertNull(RawJson.Num.of("99999999999999999999").toLongOrNull())
        assertNull(RawJson.Num.of("2147483648").toIntOrNull())
        assertEquals(42, RawJson.Num.of("42").toIntOrNull())
    }

    @Test
    fun `Num toDouble is lossy but never throws for a valid literal`() {
        assertEquals(1.5, RawJson.Num.of("1.5").toDouble())
        assertEquals(1.0, RawJson.Num.of("1.000000000000000001").toDouble())
        assertEquals(Double.POSITIVE_INFINITY, RawJson.Num.of("1e400").toDouble())
        assertEquals(Double.NEGATIVE_INFINITY, RawJson.Num.of("-1e400").toDouble())
        assertEquals(0.0, RawJson.Num.of("1e-400").toDouble())
    }

    @Test
    fun `Num toBigDecimal is exact and fails only when the scale leaves the Int range`() {
        assertEquals(BigDecimal("1.000000000000000001"), RawJson.Num.of("1.000000000000000001").toBigDecimal())
        assertEquals(BigDecimal("1E+400"), RawJson.Num.of("1e400").toBigDecimal())
        // Scale = fraction digits - exponent; the edges of the Int range still parse.
        assertEquals(Int.MIN_VALUE + 1, RawJson.Num.of("1e2147483647").toBigDecimal().scale())
        assertEquals(Int.MAX_VALUE, RawJson.Num.of("1e-2147483647").toBigDecimal().scale())
        for (literal in listOf("1e9999999999", "1e-2147483648", "0.5e-2147483647", "1e2147483648")) {
            assertFailsWith<NumberFormatException>(literal) { RawJson.Num.of(literal).toBigDecimal() }
        }
    }

    @Test
    fun `Num equality is lexical`() {
        assertEquals(RawJson.Num.of("1.0"), RawJson.Num.of("1.0"))
        assertEquals(RawJson.Num.of("1.0").hashCode(), RawJson.Num.of("1.0").hashCode())
        assertNotEquals(RawJson.Num.of("1.0"), RawJson.Num.of("1.00"))
        assertNotEquals<Any>(RawJson.Num.of("1"), RawJson.Str("1"))
        assertEquals(0, RawJson.Num.of("1.0").toBigDecimal().compareTo(RawJson.Num.of("1.00").toBigDecimal()))
    }

    @Test
    fun `Num factories render valid literals`() {
        assertEquals("42", RawJson.Num.of(42).literal)
        assertEquals("-42", RawJson.Num.of(-42L).literal)
        assertEquals("1.50", RawJson.Num.of(BigDecimal("1.50")).literal)
        // BigDecimal.toString keeps a negative scale as an exponent instead of expanding it.
        assertEquals("1E+400", RawJson.Num.of(BigDecimal("1e400")).literal)
        assertEquals("1E-400", RawJson.Num.of(BigDecimal("1e-400")).literal)
        assertEquals(RawJson.Num.of("1E+400"), RawJson.Num.of(BigDecimal("1e400")))
    }

    // ----- Str / Bool / Null -----

    @Test
    fun `Bool of returns the matching singleton`() {
        assertSame(RawJson.Bool.TRUE, RawJson.Bool.of(true))
        assertSame(RawJson.Bool.FALSE, RawJson.Bool.of(false))
        assertEquals("false", RawJson.Bool.FALSE.toString())
        assertTrue(RawJson.Bool.TRUE.value)
        assertEquals(true.hashCode(), RawJson.Bool.TRUE.hashCode())
        assertNotEquals<RawJson>(RawJson.Bool.TRUE, RawJson.Bool.FALSE)
        assertNotEquals<Any>(RawJson.Bool.TRUE, RawJson.Str("true"))
    }

    @Test
    fun `Null is a singleton and reports isNull`() {
        assertTrue(RawJson.Null.isNull)
        assertFalse(RawJson.Str("x").isNull)
        assertFalse(RawJson.Num.of(0).isNull)
        assertEquals("null", RawJson.Null.toString())
    }

    // ----- toString rendering -----

    @Test
    fun `toString renders compact JSON with string escaping`() {
        val tree =
            RawJson.Obj.of(
                linkedMapOf(
                    "name" to RawJson.Str("a\"b\\c\nd\re\tf\bg\u000Ch\u0001"),
                    "list" to RawJson.Arr.of(listOf(RawJson.Num.of("1.50"), RawJson.Bool.TRUE, RawJson.Null)),
                ),
            )
        assertEquals(
            """{"name":"a\"b\\c\nd\re\tf\bg\fh\u0001","list":[1.50,true,null]}""",
            tree.toString(),
        )
    }
}
