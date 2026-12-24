/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.http.common.JdkUrlParsing
import java.net.MalformedURLException
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OriginAuthorityTest {
    @Test
    fun `each RFC 3986 authority character keeps the authority plain`() {
        for (ch in RFC_3986_USERINFO_CHARS) {
            val spec = "https://u${ch}x@api.example/a"
            if (JdkUrlParsing.refusesAtConstruction && JdkUrlParsing.refusedInUserInfo(ch)) {
                assertFailsWith<MalformedURLException>("'$ch' in the userinfo") { URL(spec) }
            } else {
                val url = URL(spec)
                assertEquals("api.example", url.host, "precondition: '$ch' stays in the userinfo")
                assertTrue(Origin.hasValidOrigin(url), "'$ch' in the userinfo must keep the authority plain")
            }
        }
        // RFC 3986 §3.2.2 reg-name allows neither ':' (which starts the port) nor '[' / ']' (IP-literal only).
        for (ch in RFC_3986_REG_NAME_CHARS) {
            val host = "a${ch}b.example"
            if (JdkUrlParsing.refusesAtConstruction && JdkUrlParsing.refusedInHost(ch)) {
                assertFailsWith<MalformedURLException>("'$ch' in the host") { URL("https://$host/a") }
            } else {
                val url = URL("https://$host/a")
                assertEquals(host, url.host, "precondition: '$ch' stays in the host")
                assertTrue(Origin.hasValidOrigin(url), "'$ch' in the host must keep the authority plain")
            }
        }
    }

    @Test
    fun `any other ASCII character in the authority makes it not plain`() {
        // '/', '?' and '#' end the authority, and '@' delimits its userinfo. Brackets '[' and ']'
        // are forbidden in RFC 3986 §3.2.1 userinfo and outside an IP-literal host in §3.2.2.
        val nonUserInfo = (0 until 0x80).map { it.toChar() }.filter { it !in RFC_3986_USERINFO_CHARS && it !in "/?#@" }
        for (ch in nonUserInfo) {
            val code = "U+%04X".format(ch.code)
            val spec = "https://u${ch}x@api.example/a"
            if (JdkUrlParsing.refusesAtConstruction && JdkUrlParsing.refusedInUserInfo(ch)) {
                assertFailsWith<MalformedURLException>("$code in the userinfo") { URL(spec) }
            } else {
                val url = URL(spec)
                assertEquals("api.example", url.host, "precondition: $code stays in the userinfo")
                assertFalse(Origin.hasValidOrigin(url), "$code in the userinfo must make the authority not plain")
            }
        }
        // java.net.URL refuses a control character or DEL in a host on every JDK measured (8u514,
        // 11.0.33, 21.0.13).
        val nonRegName =
            (0x20..0x7E).map { it.toChar() }.filter { it !in RFC_3986_REG_NAME_CHARS && it !in ":/?#@" }
        for (ch in nonRegName) {
            val code = "U+%04X".format(ch.code)
            val host = "a${ch}b.example"
            if (JdkUrlParsing.refusesAtConstruction && JdkUrlParsing.refusedInHost(ch)) {
                assertFailsWith<MalformedURLException>("$code in the host") { URL("https://$host/a") }
            } else {
                val url = URL("https://$host/a")
                assertEquals(host, url.host, "precondition: $code stays in the host")
                assertFalse(Origin.hasValidOrigin(url), "$code in the host must make the authority not plain")
            }
        }
    }

    @Test
    fun `a non-ASCII host is not plain`() {
        val hosts =
            listOf(
                "\u0131bm.example",
                "\u0130bm.example",
                "\u017Fey.example",
                "\u212Aey.example",
                "b\u00FCcher.example",
            )
        for (host in hosts) {
            val url = URL("https://$host/a")
            assertEquals(host, url.host, "precondition: java.net.URL keeps the host as written")
            assertFalse(Origin.hasValidOrigin(url), "$host must not be plain")
        }
    }

    @Test
    fun `an absent or empty authority or host is not plain`() {
        val noAuthority = URL("https:/ibm.example/a")
        assertEquals(null, noAuthority.authority, "precondition: no authority")
        val emptyAuthority = URL("https:///ibm.example/a")
        assertEquals("", emptyAuthority.authority, "precondition: an empty authority")
        // No '@' to count, only RFC 3986 characters and a port of digits: only the empty host
        // makes this one not plain.
        val emptyHost = URL("https://:443/a")
        assertEquals("", emptyHost.host, "precondition: java.net.URL reads no host from ':443'")

        for (url in listOf(noAuthority, emptyAuthority, emptyHost)) {
            assertFalse(Origin.hasValidOrigin(url), "$url must not be plain")
        }
    }

    @Test
    fun `an authority with two at-signs is not plain`() {
        val parsed = URL("https://a@b@ibm.example/a")
        val parsedHost = if (JdkUrlParsing.splitsTwoAtAuthorityAtFirst) "b@ibm.example" else ""
        assertEquals(parsedHost, parsed.host, "precondition: the host java.net.URL reads from two '@'")
        assertFalse(Origin.hasValidOrigin(parsed), "$parsed must not be plain")

        // URL(protocol, host, port, file) keeps the '@' in the host before JDK 20, so only the '@'
        // count makes this one not plain; from JDK 20 the constructor refuses it.
        if (JdkUrlParsing.refusesAtConstruction) {
            assertFailsWith<MalformedURLException> { URL("https", "a@b@ibm.example", -1, "/a") }
        } else {
            val constructed = URL("https", "a@b@ibm.example", -1, "/a")
            assertEquals("a@b@ibm.example", constructed.host, "precondition: java.net.URL keeps the '@' in the host")
            assertFalse(Origin.hasValidOrigin(constructed), "$constructed must not be plain")
        }
    }

    @Test
    fun `a port of digits alone keeps the authority plain`() {
        val plain =
            listOf(
                "https://api.example:/a",
                "https://api.example:08443/a",
                "https://[2001:db8::1]:8443/a",
                "https://[2001:db8::1]/a",
                // A ':' in the userinfo is not a port.
                "https://user:pass@api.example/a",
                "https://user:pass@api.example:8443/a",
            )
        for (spec in plain) {
            assertTrue(Origin.hasValidOrigin(URL(spec)), "$spec must be plain")
        }
    }

    @Test
    fun `a signed port makes the authority not plain`() {
        // java.net.URL reads these ports as 443 and as none; OkHttp reads 443 and refuses -1.
        for (spec in listOf("https://api.example:+443/a", "https://api.example:-1/a", "https://u:p@[::1]:+80/a")) {
            assertFalse(Origin.hasValidOrigin(URL(spec)), "$spec must not be plain")
        }
    }

    private companion object {
        /**
         * Characters RFC 3986 §3.2.1 permits in `userinfo`: `unreserved`, `'%'` of `pct-encoded`,
         * `sub-delims`, and `':'` (never `'['` or `']'`).
         */
        val RFC_3986_USERINFO_CHARS: Set<Char> =
            (('a'..'z') + ('A'..'Z') + ('0'..'9') + "-._~".toList() + '%' + "!$&'()*+,;=".toList() + ':')
                .toSet()

        /**
         * Characters RFC 3986 §3.2.2 permits in `reg-name`: `unreserved`, `'%'` of `pct-encoded`,
         * and `sub-delims` (neither `':'` nor `'['`/`']'`).
         */
        val RFC_3986_REG_NAME_CHARS: Set<Char> = RFC_3986_USERINFO_CHARS - ':'
    }
}
