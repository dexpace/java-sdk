/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.steps

import org.dexpace.sdk.core.auth.KeyCredential
import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipelineBuilder
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import java.net.URL
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CrossOriginRedirectMarkerTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `non-ASCII lookalike hosts are treated as cross-origin`() {
        // Kotlin's String.equals(..., ignoreCase = true) folds U+0130, U+0131, U+017F, and
        // U+212A to ASCII letters, whereas transports canonicalise them to distinct punycode
        // domains (or refuse them). Every one must be judged cross-origin.
        val pairs =
            listOf(
                // dotless i (ı)
                "https://ibm.example/start" to "https://\u0131bm.example/next",
                // dotted I (İ)
                "https://ibm.example/start" to "https://\u0130bm.example/next",
                // long s (ſ)
                "https://sey.example/start" to "https://\u017Fey.example/next",
                // Kelvin sign (K)
                "https://key.example/start" to "https://\u212Aey.example/next",
            )
        for ((origin, target) in pairs) {
            assertTrue(
                CrossOriginRedirectMarker.isCrossOrigin(URL(origin), URL(target)),
                "expected cross-origin for $origin -> $target",
            )
            assertTrue(
                CrossOriginRedirectMarker.isCrossOrigin(URL(target), URL(origin)),
                "expected cross-origin for $target -> $origin",
            )
        }
    }

    @Test
    fun `non-ASCII lookalike host has no valid origin even against itself`() {
        val lookalike = URL("https://\u0131bm.example/next")
        assertTrue(
            CrossOriginRedirectMarker.isCrossOrigin(lookalike, lookalike),
            "authority outside RFC 3986 must have no valid origin",
        )
    }

    @Test
    fun `URL with backslash or two-at or empty authority is treated as cross-origin`() {
        val seed = URL("https://ibm.example/start")
        val hostile =
            listOf(
                URL("https://evil.example\\@ibm.example/next"),
                URL("https://bob@corp.example:secret@ibm.example/next"),
                URL("https:/ibm.example/next"),
                URL("https:///ibm.example/next"),
            )
        for (target in hostile) {
            assertTrue(
                CrossOriginRedirectMarker.isCrossOrigin(seed, target),
                "expected cross-origin for hostile target: $target",
            )
            assertTrue(
                CrossOriginRedirectMarker.isCrossOrigin(target, seed),
                "expected cross-origin for hostile origin: $target",
            )
        }
    }

    @Test
    fun `ASCII case differences in scheme and host remain same-origin`() {
        assertFalse(
            CrossOriginRedirectMarker.isCrossOrigin(
                URL("HTTPS://API.EXAMPLE.COM:443/a"),
                URL("https://api.example.com/b"),
            ),
        )
        assertFalse(
            CrossOriginRedirectMarker.isCrossOrigin(
                URL("http://[2001:DB8::1]:80/a"),
                URL("http://[2001:db8::1]/b"),
            ),
        )
        assertFalse(
            CrossOriginRedirectMarker.isCrossOrigin(
                URL("https://user:pass@MY-Z-API.example.com/a"),
                URL("https://my-z-api.example.com/b"),
            ),
            "valid single-@ userinfo, hyphenated host, and 'Z' upper-case folding remain same-origin",
        )
    }

    @Test
    fun `prefix host and scheme-only mismatch with equal explicit port are cross-origin`() {
        assertTrue(
            CrossOriginRedirectMarker.isCrossOrigin(
                URL("https://api.example/a"),
                URL("https://api.example.com/b"),
            ),
        )
        assertTrue(
            CrossOriginRedirectMarker.isCrossOrigin(
                URL("https://api.example.com/b"),
                URL("https://api.example/a"),
            ),
        )
        assertTrue(
            CrossOriginRedirectMarker.isCrossOrigin(
                URL("https://api.example.com:8443/a"),
                URL("http://api.example.com:8443/b"),
            ),
            "differing scheme with equal explicit port must be cross-origin",
        )
    }

    @Test
    fun `redirect to non-ASCII lookalike host strips credentials and does not stamp key`() {
        val recorded = mutableListOf<Request>()
        val client =
            HttpClient { req ->
                recorded += req
                val responseBuilder =
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                if (recorded.size == 1) {
                    val headers =
                        Headers.Builder()
                            .addUnsafeNonAscii("Location", "https://\u0131bm.example/next")
                            .build()
                    responseBuilder
                        .status(Status.fromCode(302))
                        .headers(headers)
                        .build()
                } else {
                    responseBuilder
                        .status(Status.OK)
                        .build()
                }
            }

        val pipeline =
            HttpPipelineBuilder(client)
                .append(DefaultRedirectStep())
                .append(KeyCredentialAuthStep(KeyCredential("secret")))
                .build()

        val initial =
            Request.builder()
                .method(Method.GET)
                .url("https://ibm.example/start")
                .addHeader(HttpHeaderName.COOKIE, "sid=abc")
                .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic cHJveHk=")
                .build()

        val response = pipeline.send(initial)
        assertEquals(200, response.status.code)
        assertEquals(2, recorded.size)
        assertEquals("secret", recorded[0].headers.get(HttpHeaderName.AUTHORIZATION))

        val hopped = recorded[1]
        assertNull(
            hopped.headers.get(HttpHeaderName.AUTHORIZATION),
            "Authorization must not be re-stamped onto lookalike host",
        )
        assertNull(hopped.headers.get(HttpHeaderName.COOKIE), "Cookie must be stripped for lookalike host")
        assertNull(
            hopped.headers.get(HttpHeaderName.PROXY_AUTHORIZATION),
            "Proxy-Authorization must be stripped for lookalike host",
        )
        assertFalse(
            CrossOriginRedirectMarker.isMarked(hopped),
            "Internal cross-origin marker header must be stripped before reaching the transport",
        )
    }
}
