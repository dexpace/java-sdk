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
import org.dexpace.sdk.core.http.common.JdkUrlParsing
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipelineBuilder
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import java.net.MalformedURLException
import java.net.URL
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
        // U+212A to ASCII letters. OkHttp 5.0.0 sends the first two to other punycode domains
        // (xn--ibm-8dc.example, xn--bm-gpa.example) and the last two to the ASCII host itself,
        // and java.net.URI reads no host from any of them, so the comparison cannot tell where
        // one leads: every one must be judged cross-origin. The authority check decides it by
        // refusing any non-ASCII authority, and the ASCII-only host fold would too: this test
        // stays green with either one undone and reddens with both.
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
    fun `non-ASCII lookalike host has no origin even against itself`() {
        val lookalike = URL("https://\u0131bm.example/next")
        assertTrue(
            CrossOriginRedirectMarker.isCrossOrigin(lookalike, lookalike),
            "an authority outside RFC 3986's characters leaves no origin",
        )
    }

    @Test
    fun `URL with backslash or two-at or empty authority is treated as cross-origin`() {
        val seed = URL("https://ibm.example/start")
        val hostile =
            mutableListOf(
                URL("https://bob@corp.example@ibm.example/next"),
                URL("https:/ibm.example/next"),
                URL("https:///ibm.example/next"),
            )
        // From JDK 20 java.net.URL refuses a '\' in the userinfo; before it, it reads host
        // ibm.example from this one, where OkHttp connects to evil.example.
        val backslash = "https://evil.example\\@ibm.example/next"
        if (JdkUrlParsing.refusesAtConstruction) {
            assertFailsWith<MalformedURLException> { URL(backslash) }
        } else {
            hostile += URL(backslash)
        }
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
    fun `two-at authorities naming different hosts are cross-origin where the URL type reads no host`() {
        // From JDK 8u121 java.net.URL reads an empty host for an authority holding two '@', where
        // OkHttp connects to the host after the last one: these two match on (scheme, host, port),
        // yet OkHttp sends the first to ibm.example and the second to evil.example. The empty-host
        // test and the '@' count each refuse them. JDK 8 before 8u121 reads the hosts after the
        // first '@', which differ.
        val seed = URL("https://a@b@ibm.example/start")
        val target = URL("https://a@b@evil.example/next")
        val first = JdkUrlParsing.splitsTwoAtAuthorityAtFirst
        assertEquals(if (first) "b@ibm.example" else "", seed.host, "precondition: the host read from two '@'")
        assertEquals(if (first) "b@evil.example" else "", target.host, "precondition: the host read from two '@'")

        assertTrue(CrossOriginRedirectMarker.isCrossOrigin(seed, target), "$seed -> $target")
        assertTrue(CrossOriginRedirectMarker.isCrossOrigin(target, seed), "$target -> $seed")
        assertTrue(CrossOriginRedirectMarker.isCrossOrigin(seed, seed), "two '@' leave no origin")
    }

    @Test
    fun `an empty host leaves no origin even when the authority holds no at-sign`() {
        // No '@' to count here: only the empty-host test refuses these.
        val seed = URL("https://:443/a")
        val target = URL("https://:443/b")
        assertEquals("", seed.host, "precondition: java.net.URL reads no host for ':443'")

        assertTrue(CrossOriginRedirectMarker.isCrossOrigin(seed, target), "an empty host has no origin")
    }

    @Test
    fun `an authority with two at-signs has no origin even where the URL type reads a host`() {
        // URL(protocol, host, port, file) keeps an '@' in the host before JDK 20, where OkHttp
        // splits such an authority at its last '@'. Only the '@' count refuses these. From JDK 20
        // the constructor refuses the '@'.
        if (JdkUrlParsing.refusesAtConstruction) {
            assertFailsWith<MalformedURLException> { URL("https", "a@b@ibm.example", -1, "/x") }
        } else {
            val seed = URL("https", "a@b@ibm.example", -1, "/x")
            val target = URL("https", "a@b@ibm.example", -1, "/y")
            assertEquals("a@b@ibm.example", seed.host, "precondition: java.net.URL keeps the '@' in the host")

            assertTrue(CrossOriginRedirectMarker.isCrossOrigin(seed, target), "two '@' are not plain")
        }
    }

    @Test
    fun `an authority outside RFC 3986's characters or with a signed port has no origin`() {
        val target = URL("https://api.example/b")
        // java.net.URL accepts a '|' in the userinfo on every JDK measured (8u514, 11.0.33, 21.0.13).
        assertTrue(CrossOriginRedirectMarker.isCrossOrigin(URL("https://u|x@api.example/a"), target))
        assertFalse(
            CrossOriginRedirectMarker.isCrossOrigin(URL("https://u!x@api.example/a"), target),
            "a sub-delimiter in the userinfo keeps the authority plain",
        )
        // java.net.URL reads port 443, as OkHttp does, but the port is not RFC 3986's.
        assertTrue(CrossOriginRedirectMarker.isCrossOrigin(URL("https://api.example:+443/a"), target))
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
        val recorded = sendThroughRedirect("https://ibm.example/start", "https://\u0131bm.example/next")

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

    /**
     * Sends a GET for [seed], carrying `Cookie` and `Proxy-Authorization`, through
     * [DefaultRedirectStep] and a [KeyCredentialAuthStep] whose key is `secret`, to a client that
     * answers the first request with a 302 to [location] and the next with a 200, and returns the
     * requests the client received.
     */
    private fun sendThroughRedirect(
        seed: String,
        location: String,
    ): List<Request> {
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
                            .addUnsafeNonAscii("Location", location)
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
                .url(seed)
                .addHeader(HttpHeaderName.COOKIE, "sid=abc")
                .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic cHJveHk=")
                .build()

        assertEquals(200, pipeline.send(initial).status.code)
        return recorded
    }
}
