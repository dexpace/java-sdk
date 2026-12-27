/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class JsonFieldTest {
    @Test
    fun `sentinels render stable identity-free strings`() {
        assertEquals("Absent", JsonField.Absent.toString())
        assertEquals("Null", JsonField.Null.toString())
        assertEquals("Known(value=hi)", JsonField.Known("hi").toString())
        assertEquals("Raw(json=\"x\")", JsonField.Raw(JsonValue.JsonString("x")).toString())
    }

    @Test
    fun `predicates report exactly the active state`() {
        val states: List<JsonField<Int>> =
            listOf(JsonField.Absent, JsonField.Null, JsonField.Known(1), JsonField.Raw(JsonValue.JsonString("x")))
        val flags = states.map { listOf(it.isAbsent, it.isNull, it.isKnown, it.isRaw) }
        assertEquals(
            listOf(
                listOf(true, false, false, false),
                listOf(false, true, false, false),
                listOf(false, false, true, false),
                listOf(false, false, false, true),
            ),
            flags,
        )
    }

    @Test
    fun `factories return the matching state`() {
        assertSame(JsonField.Absent, JsonField.absent<String>())
        assertSame(JsonField.Null, JsonField.nullValue<String>())
        assertEquals(JsonField.Known("v"), JsonField.known("v"))
        val raw: JsonField<String> = JsonField.raw(JsonValue.JsonBoolean.TRUE)
        assertEquals(JsonField.Raw(JsonValue.JsonBoolean.TRUE), raw)
    }

    @Test
    fun `Raw rejects the JSON null so it cannot alias Null`() {
        val direct = assertFailsWith<IllegalArgumentException> { JsonField.Raw(JsonValue.JsonNull) }
        assertTrue(direct.message!!.contains("JsonField.Null"), direct.message)
        assertFailsWith<IllegalArgumentException> { JsonField.raw<String>(JsonValue.JsonNull) }
    }

    @Test
    fun `ofNullable maps null to Null and a value to Known`() {
        assertSame(JsonField.Null, JsonField.ofNullable<String>(null))
        assertEquals(JsonField.Known("x"), JsonField.ofNullable("x"))
    }

    @Test
    fun `Known never equals another state carrying the same text`() {
        val known: JsonField<String> = JsonField.known("anything")
        assertNotEquals<JsonField<String>>(known, JsonField.Null)
        assertNotEquals<JsonField<String>>(known, JsonField.Absent)
        assertNotEquals<JsonField<String>>(known, JsonField.Raw(JsonValue.JsonString("anything")))
    }

    @Test
    fun `getOrNull yields the value only for Known`() {
        assertEquals("v", JsonField.known("v").getOrNull())
        assertNull(JsonField.Null.getOrNull())
        assertNull(JsonField.Absent.getOrNull())
        assertNull(JsonField.Raw(JsonValue.JsonString("v")).getOrNull())
    }

    @Test
    fun `fold dispatches to the matching branch`() {
        fun <T> label(field: JsonField<T>): String =
            field.fold(
                onMissing = { "missing" },
                onNull = { "null" },
                onKnown = { "known:$it" },
                onRaw = { "raw:$it" },
            )
        assertEquals("missing", label(JsonField.Absent))
        assertEquals("null", label(JsonField.Null))
        assertEquals("known:7", label(JsonField.known(7)))
        assertEquals("raw:[1.0]", label(JsonField.Raw(JsonValue.JsonArray.of(listOf(JsonValue.JsonNumber.of("1.0"))))))
    }

    @Test
    fun `fromTristate maps the three states and never produces Raw`() {
        assertSame(JsonField.Absent, JsonField.fromTristate(Tristate.absent<String>()))
        assertSame(JsonField.Null, JsonField.fromTristate(Tristate.nullValue<String>()))
        assertEquals(JsonField.Known("v"), JsonField.fromTristate(Tristate.present("v")))
        assertFalse(JsonField.fromTristate(Tristate.present("v")).isRaw)
    }

    @Test
    fun `covariance lets a Known of a subtype stand in for the supertype`() {
        val narrow: JsonField<String> = JsonField.known("x")
        val wide: JsonField<CharSequence> = narrow
        assertTrue(wide.isKnown)
        assertEquals("x", wide.getOrNull())
    }
}
