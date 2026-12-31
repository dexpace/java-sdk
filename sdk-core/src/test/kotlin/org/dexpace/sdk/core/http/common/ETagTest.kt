/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ETagTest {
    @Test
    fun `strong emits quote-wrapped opaque`() {
        assertEquals("\"xyz\"", ETag.strong("xyz").toHeaderValue())
    }

    @Test
    fun `weak emits W-prefixed quote-wrapped opaque`() {
        assertEquals("W/\"xyz\"", ETag.weak("xyz").toHeaderValue())
    }

    @Test
    fun `ANY emits star`() {
        assertEquals("*", ETag.ANY.toHeaderValue())
    }

    @Test
    fun `strong flags`() {
        val tag = ETag.strong("xyz")
        assertTrue(tag.isStrong)
        assertFalse(tag.isWeak)
        assertFalse(tag.isAny)
    }

    @Test
    fun `weak flags`() {
        val tag = ETag.weak("xyz")
        assertTrue(tag.isWeak)
        assertFalse(tag.isStrong)
        assertFalse(tag.isAny)
    }

    @Test
    fun `ANY flags`() {
        assertTrue(ETag.ANY.isAny)
        assertFalse(ETag.ANY.isStrong)
        assertFalse(ETag.ANY.isWeak)
    }

    @Test
    fun `strong opaque strips quotes`() {
        assertEquals("xyz", ETag.strong("xyz").opaqueTag)
    }

    @Test
    fun `weak opaque strips W prefix and quotes`() {
        assertEquals("xyz", ETag.weak("xyz").opaqueTag)
    }

    @Test
    fun `ANY opaque is star`() {
        assertEquals("*", ETag.ANY.opaqueTag)
    }

    @Test
    fun `parse strong form returns strong`() {
        val parsed = ETag.parse("\"xyz\"")
        assertEquals(ETag.strong("xyz"), parsed)
    }

    @Test
    fun `parse weak form returns weak`() {
        val parsed = ETag.parse("W/\"xyz\"")
        assertEquals(ETag.weak("xyz"), parsed)
    }

    @Test
    fun `parse star returns ANY`() {
        assertEquals(ETag.ANY, ETag.parse("*"))
    }

    @Test
    fun `parse null returns null`() {
        assertNull(ETag.parse(null))
    }

    @Test
    fun `parse empty returns null`() {
        assertNull(ETag.parse(""))
    }

    @Test
    fun `parse blank returns null`() {
        assertNull(ETag.parse("   "))
    }

    @Test
    fun `parse malformed throws`() {
        val ex = assertFailsWith<IllegalArgumentException> { ETag.parse("malformed") }
        assertEquals(true, ex.message!!.contains("malformed"))
    }

    @Test
    fun `parse unterminated quote throws`() {
        assertFailsWith<IllegalArgumentException> { ETag.parse("\"xyz") }
    }

    @Test
    fun `strong with empty opaque is allowed per RFC 9110`() {
        val tag = ETag.strong("")
        assertEquals("\"\"", tag.toHeaderValue())
        assertEquals("", tag.opaqueTag)
        assertTrue(tag.isStrong)
        assertFalse(tag.isWeak)
        assertEquals(tag, ETag.parse("\"\""))
    }

    @Test
    fun `weak with empty opaque is allowed per RFC 9110`() {
        val tag = ETag.weak("")
        assertEquals("W/\"\"", tag.toHeaderValue())
        assertEquals("", tag.opaqueTag)
        assertTrue(tag.isWeak)
        assertEquals(tag, ETag.parse("W/\"\""))
    }

    @Test
    fun `parse and re-emit round-trips for strong`() {
        val original = ETag.strong("x")
        val parsed = ETag.parse(original.toHeaderValue())
        assertEquals(original, parsed)
    }

    @Test
    fun `parse and re-emit round-trips for weak`() {
        val original = ETag.weak("x")
        val parsed = ETag.parse(original.toHeaderValue())
        assertEquals(original, parsed)
    }

    @Test
    fun `parse trims whitespace`() {
        assertEquals(ETag.strong("x"), ETag.parse("  \"x\"  "))
    }

    @Test
    fun `toString returns raw header value`() {
        assertEquals("\"xyz\"", ETag.strong("xyz").toString())
        assertEquals("W/\"xyz\"", ETag.weak("xyz").toString())
        assertEquals("*", ETag.ANY.toString())
    }

    @Test
    fun `equal instances compare equal and share hashCode`() {
        val a = ETag.strong("xyz")
        val b = ETag.strong("xyz")
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
    }

    @Test
    fun `weak and strong with the same opaque are not equal`() {
        val weak = ETag.weak("xyz")
        val strong = ETag.strong("xyz")
        // Touch the equality path — the underlying raw values differ.
        assertEquals(false, weak == strong)
    }

    @Test
    fun `ANY singleton compares equal to itself but unequal to a concrete tag`() {
        @Suppress("KotlinConstantConditions")
        assertEquals(ETag.ANY, ETag.ANY)
        assertEquals(false, ETag.ANY == ETag.strong("x"))
    }

    @Test
    fun `parse with extra whitespace around star returns ANY`() {
        // The trimming branch is touched here.
        assertEquals(ETag.ANY, ETag.parse("  *  "))
    }

    @Test
    fun `parse rejects W only with no quotes`() {
        // Tests the negative branch of the weak-form length/prefix check.
        assertFailsWith<IllegalArgumentException> { ETag.parse("W/") }
    }

    @Test
    fun `parse rejects single quote character`() {
        // Length 1 — fails both minimum-length checks for strong and weak.
        assertFailsWith<IllegalArgumentException> { ETag.parse("\"") }
    }

    @Test
    fun `parse rejects W slash quote with no closing quote`() {
        assertFailsWith<IllegalArgumentException> { ETag.parse("W/\"") }
    }

    @Test
    fun `parse, strong, and weak reject characters outside ASCII etagc`() {
        val illegalOpaques =
            listOf(
                "a\"b",
                "a b",
                "a\tb",
                "a\r\nX-Injected: 1",
                "a\nb",
                "a\u0000b",
                "a\u001Fb",
                "a\u007Fb",
                "a\u0080b",
                "caf\u00E9",
                "a\u00FFb",
                "a\u20ACb",
            )
        for (opaque in illegalOpaques) {
            assertFailsWith<IllegalArgumentException>("strong should reject [$opaque]") {
                ETag.strong(opaque)
            }
            assertFailsWith<IllegalArgumentException>("weak should reject [$opaque]") {
                ETag.weak(opaque)
            }
            assertFailsWith<IllegalArgumentException>("parse strong should reject [$opaque]") {
                ETag.parse("\"$opaque\"")
            }
            assertFailsWith<IllegalArgumentException>("parse weak should reject [$opaque]") {
                ETag.parse("W/\"$opaque\"")
            }
        }
    }

    @Test
    fun `all ASCII etagc characters are accepted by strong, weak, parse, and Headers`() {
        val allValid =
            buildString {
                append('!')
                for (code in 0x23..0x7E) {
                    append(code.toChar())
                }
            }
        val strong = ETag.strong(allValid)
        val weak = ETag.weak(allValid)
        assertEquals(strong, ETag.parse(strong.toHeaderValue()))
        assertEquals(weak, ETag.parse(weak.toHeaderValue()))
        val headers =
            RequestConditions.builder()
                .ifMatch(strong)
                .ifNoneMatch(weak)
                .build()
                .applyTo(Headers.builder())
                .build()
        assertEquals(strong.toHeaderValue(), headers.get(HttpHeaderName.IF_MATCH))
        assertEquals(weak.toHeaderValue(), headers.get(HttpHeaderName.IF_NONE_MATCH))
    }
}
