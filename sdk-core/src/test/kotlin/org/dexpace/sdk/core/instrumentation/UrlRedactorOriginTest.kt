/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class UrlRedactorOriginTest {
    @Test
    fun `origin returns scheme and host-port only, stripping userinfo, path, query, and fragment`() {
        assertEquals(
            "https://api.example.com",
            UrlRedactor.origin(URL("https://alice:S3CR3T@api.example.com/v1/users?token=KEY#frag")),
        )
        assertEquals(
            "https://api.example.com:8443",
            UrlRedactor.origin(URL("https://alice:S3CR3T@api.example.com:8443/v1/users?token=KEY")),
        )
        assertEquals(
            "https://[::1]:8443",
            UrlRedactor.origin(URL("https://u:pw@[::1]:8443/p?k=v")),
        )
        assertEquals(
            "ftp://localhost",
            UrlRedactor.origin(URL("ftp://u:S3CR3T@localhost/p?api_key=planted")),
        )
        assertEquals(
            "htp://h.example",
            UrlRedactor.origin("htp://user:S3CR3T@h.example/secret?k=S3CR3T#frag"),
        )
        assertEquals(
            "wss://ws.example:9443",
            UrlRedactor.origin("WSS://user:S3CR3T@ws.example:9443/stream?token=S3CR3T"),
        )
    }

    @Test
    fun `origin returns malformed sentinel without leaking secrets on malformed or authority-less inputs`() {
        val malformedStrings =
            listOf(
                "",
                "   ",
                "h.example/p?k=S3CR3T",
                "//user:S3CR3T@h.example/p?k=S3CR3T",
                "http:/u:S3CR3T@localhost:1/p",
                "http:///u:S3CR3T@localhost:1/p",
                "file:/etc/passwd?api_key=S3CR3T",
                "file:///etc/passwd?api_key=S3CR3T",
                "mailto:user@example.com",
                "https://user:S3CR3T/p",
                "https://u:S3CR3T@:8080/p",
                "https://[user:S3CR3T]/p",
                "https://[::1:S3CR3T]/p",
                "https://h.example\\evil/p?k=S3CR3T",
                "https:// /user:S3CR3T@evil.example/steal",
                "wss://\t/user:S3CR3T@evil.example/steal",
                "wss://user:S3CR3T@:443/x",
                "wss://user:S3CR3T/x",
            )
        for (raw in malformedStrings) {
            val result = UrlRedactor.origin(raw)
            assertEquals(UrlRedactor.MALFORMED, result, "origin(String) must reject: $raw")
            assertFalse(result.contains("S3CR3T"), "origin(String) leaked secret for $raw: $result")
        }

        val malformedUrls =
            listOf(
                URL("http:/u:S3CR3T@localhost:1/p"),
                URL("file:/etc/passwd?api_key=S3CR3T"),
                URL("https://u:S3CR3T@:1/p?api_key=S3CR3T"),
                URL("http", "good.example", -1, "@evil.example/steal?k=S3CR3T"),
                URL("https://[::1%25eth0:S3CR3T]/steal"),
            )
        for (url in malformedUrls) {
            val result = UrlRedactor.origin(url)
            assertEquals(UrlRedactor.MALFORMED, result, "origin(URL) must reject: $url")
            assertFalse(result.contains("S3CR3T"), "origin(URL) leaked secret for $url: $result")
        }
    }

    @Test
    fun `origin normalizes leading whitespace and uppercase schemes and preserves valid IPv6 zone IDs`() {
        assertEquals(
            "https://api.example:8443",
            UrlRedactor.origin("  HTTPS://u:S3CR3T@api.example:8443/p?token=S3CR3T"),
        )
        assertEquals(
            "http://[fe80::1%25lo]:8080",
            UrlRedactor.origin(URL("http://u:S3CR3T@[fe80::1%25lo]:8080/p?k=S3CR3T")),
        )
        assertEquals(
            "https://api.example",
            UrlRedactor.origin("https://bob@corp.com:S3CR3T@api.example/x?k=S3CR3T"),
        )
    }
}
