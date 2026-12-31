/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HttpSyntaxTest {
    @Test
    fun `isTokenChar matches RFC 9110 tchar exactly across all ASCII and non-ASCII chars`() {
        val expectedSpecials = "!#$%&'*+-.^_`|~".toSet()
        for (code in 0..255) {
            val ch = code.toChar()
            val expected =
                ch in 'a'..'z' ||
                    ch in 'A'..'Z' ||
                    ch in '0'..'9' ||
                    ch in expectedSpecials
            assertEquals(
                expected,
                HttpSyntax.isTokenChar(ch),
                "Mismatch for code point 0x${code.toString(16)} ('$ch')",
            )
        }
        assertFalse(HttpSyntax.isTokenChar('\u0100'))
        assertFalse(HttpSyntax.isTokenChar('\u20AC'))
    }

    @Test
    fun `isToken requires non-empty all-tchar strings`() {
        assertFalse(HttpSyntax.isToken(""))
        assertFalse(HttpSyntax.isToken(" "))
        assertFalse(HttpSyntax.isToken("a b"))
        assertFalse(HttpSyntax.isToken("a/b"))
        assertFalse(HttpSyntax.isToken("a;b"))
        assertFalse(HttpSyntax.isToken("a=b"))
        assertFalse(HttpSyntax.isToken("a\"b"))
        assertFalse(HttpSyntax.isToken("a\\b"))
        assertFalse(HttpSyntax.isToken("café"))

        assertTrue(HttpSyntax.isToken("*"))
        assertTrue(HttpSyntax.isToken("utf-8"))
        assertTrue(HttpSyntax.isToken("application"))
        assertTrue(HttpSyntax.isToken("vnd.api+json"))
        assertTrue(HttpSyntax.isToken("!#$%&'*+-.^_`|~09AZaz"))
    }

    @Test
    fun `quote wraps and escapes backslash and double quote`() {
        assertEquals("\"\"", HttpSyntax.quote(""))
        assertEquals("\"hello\"", HttpSyntax.quote("hello"))
        assertEquals("\"a\\\"b\\\\c\"", HttpSyntax.quote("a\"b\\c"))
        assertEquals("\"\\\\\"", HttpSyntax.quote("\\"))
        assertEquals("\"\\\"\"", HttpSyntax.quote("\""))
    }

    @Test
    fun `tokenOrQuoted leaves tokens bare and quotes empty or non-token values`() {
        assertEquals("utf-8", HttpSyntax.tokenOrQuoted("utf-8"))
        assertEquals("*", HttpSyntax.tokenOrQuoted("*"))
        assertEquals("\"\"", HttpSyntax.tokenOrQuoted(""))
        assertEquals("\"hello world\"", HttpSyntax.tokenOrQuoted("hello world"))
        assertEquals("\"a;b\"", HttpSyntax.tokenOrQuoted("a;b"))
        assertEquals("\"a\\\"b\\\\c\"", HttpSyntax.tokenOrQuoted("a\"b\\c"))
    }

    @Test
    fun `unquote strips outer quotes and unescapes quoted pairs`() {
        assertEquals("", HttpSyntax.unquote("\"\""))
        assertEquals("utf-8", HttpSyntax.unquote("\"utf-8\""))
        assertEquals("a\"b\\c", HttpSyntax.unquote("\"a\\\"b\\\\c\""))
        assertEquals("ends\\", HttpSyntax.unquote("\"ends\\\\\""))
        assertEquals("ends\"", HttpSyntax.unquote("\"ends\\\"\""))
        assertEquals("x", HttpSyntax.unquote("\"\\x\""))
    }

    @Test
    fun `unquote leaves unquoted and malformed-quote strings intact without crashing`() {
        assertEquals("", HttpSyntax.unquote(""))
        assertEquals("\"", HttpSyntax.unquote("\""))
        assertEquals("bare", HttpSyntax.unquote("bare"))
        assertEquals("\"unclosed", HttpSyntax.unquote("\"unclosed"))
        assertEquals("unopened\"", HttpSyntax.unquote("unopened\""))
        // Trailing bare backslash inside outer quotes must not crash.
        assertEquals("\\", HttpSyntax.unquote("\"\\\""))
    }

    @Test
    fun `quote and unquote round-trip arbitrary values`() {
        val values = listOf("", "simple", "a;b", "a=b", "a\"b", "a\\b", "ends\\", "ends\"", "tab\there", "a\"\\;<>b")
        for (v in values) {
            assertEquals(v, HttpSyntax.unquote(HttpSyntax.quote(v)), "quote/unquote failed for [$v]")
            assertEquals(v, HttpSyntax.unquote(HttpSyntax.tokenOrQuoted(v)), "tokenOrQuoted/unquote failed for [$v]")
        }
    }

    @Test
    fun `split respects double quotes and escaped characters`() {
        assertEquals(
            listOf("multipart/form-data", " boundary=\"a;b\"", " charset=utf-8"),
            HttpSyntax.split("multipart/form-data; boundary=\"a;b\"; charset=utf-8", ';'),
        )
        assertEquals(
            listOf("a=\"x\\\";y\"", "b=1"),
            HttpSyntax.split("a=\"x\\\";y\";b=1", ';'),
        )
        assertEquals(
            listOf("a=\"ends\\\\\"", "b=2"),
            HttpSyntax.split("a=\"ends\\\\\";b=2", ';'),
        )
        assertEquals(listOf(""), HttpSyntax.split("", ';'))
        assertEquals(listOf("", "", ""), HttpSyntax.split(";;", ';'))
    }

    @Test
    fun `split with skipAngles ignores delimiters inside angle brackets and quotes`() {
        val linkHeader =
            "<https://api.example/items?a=1,2>; rel=\"next,first\", " +
                "<https://api.example/last?x=\"a,b\">; rel=\"last\"; title=\"a, \\\"b\\\"\""
        assertEquals(
            listOf(
                "<https://api.example/items?a=1,2>; rel=\"next,first\"",
                " <https://api.example/last?x=\"a,b\">; rel=\"last\"; title=\"a, \\\"b\\\"\"",
            ),
            HttpSyntax.split(linkHeader, ',', skipAngles = true),
        )
        // With skipAngles = false (default), commas inside angle brackets split normally.
        assertEquals(
            listOf("<https://api.example/items?a=1", "2>"),
            HttpSyntax.split("<https://api.example/items?a=1,2>", ',', skipAngles = false),
        )
        // Angle brackets inside double quotes do not enter angle-bracket mode.
        assertEquals(
            listOf("a=\"<x\"", "b=2"),
            HttpSyntax.split("a=\"<x\",b=2", ',', skipAngles = true),
        )
    }
}
