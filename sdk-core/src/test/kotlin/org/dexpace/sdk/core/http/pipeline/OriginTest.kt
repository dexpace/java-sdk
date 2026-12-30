/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.request.RequestOptions
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OriginTest {
    @Test
    fun `ASCII case folding and explicit default ports match`() {
        val root = URL("https://ibm.example/v1/items")
        assertTrue(Origin.isSameOriginOrIdentity(URL("https://ibm.example/other"), root))
        assertTrue(Origin.isSameOriginOrIdentity(URL("HTTPS://IBM.EXAMPLE:443/other"), root))
        assertTrue(Origin.isSameOriginOrIdentity(URL("https://user:pass@IBM.EXAMPLE:443/other"), root))

        val httpRoot = URL("http://api.example/v1")
        assertTrue(Origin.isSameOriginOrIdentity(URL("HTTP://API.EXAMPLE:80/v2"), httpRoot))
        assertFalse(Origin.isSameOriginOrIdentity(URL("http://api.example:443/v2"), httpRoot))
        assertFalse(Origin.isSameOriginOrIdentity(URL("https://api.example:80/v2"), httpRoot))
    }

    @Test
    fun `ASCII case folding lowers the A and Z range bounds`() {
        assertEquals("a.example", Origin.parseTrustedOrigin("https://A.example").host)
        assertEquals("z.example", assertNotNull(Origin.of(URL("https://Z.example/p"))).host)
        assertEquals("https://a.example", Origin.redactedTargetOrigin(URL("https://A.example/p")))
    }

    @Test
    fun `different port, different scheme, and trailing dot are untrusted`() {
        val root = URL("https://ibm.example/")
        assertFalse(Origin.isSameOriginOrIdentity(URL("https://ibm.example:8443/"), root))
        assertFalse(Origin.isSameOriginOrIdentity(URL("http://ibm.example/"), root))
        assertFalse(Origin.isSameOriginOrIdentity(URL("https://ibm.example./"), root))
    }

    @Test
    fun `IPv6 literal origins normalize default port and case`() {
        val root = URL("https://[::1]/v1")
        assertTrue(Origin.isSameOriginOrIdentity(URL("HTTPS://[::1]:443/v2"), root))
        assertFalse(Origin.isSameOriginOrIdentity(URL("https://[::1]:8443/v2"), root))
        assertFalse(Origin.isSameOriginOrIdentity(URL("http://[::1]/v2"), root))

        val v6HexRoot = URL("https://[2001:db8::1]:8443/")
        assertTrue(Origin.isSameOriginOrIdentity(URL("https://[2001:DB8::1]:8443/x"), v6HexRoot))
    }

    @Test
    fun `lookalike hosts have no origin and are untrusted against ASCII root`() {
        val ibmRoot = URL("https://ibm.example/")
        val dotlessI = URL("https://\u0131bm.example/")
        val dottedI = URL("https://\u0130bm.example/")
        assertNull(Origin.of(dotlessI))
        assertNull(Origin.of(dottedI))
        assertFalse(Origin.isSameOriginOrIdentity(dotlessI, ibmRoot))
        assertFalse(Origin.isSameOriginOrIdentity(dottedI, ibmRoot))

        val strasseRoot = URL("https://strasse.kiosk.example/")
        val eszett = URL("https://stra\u00DFe.kiosk.example/")
        val longS = URL("https://\u017Ftrasse.kiosk.example/")
        val kelvin = URL("https://strasse.\u212Aiosk.example/")
        assertNull(Origin.of(eszett))
        assertNull(Origin.of(longS))
        assertNull(Origin.of(kelvin))
        assertFalse(Origin.isSameOriginOrIdentity(eszett, strasseRoot))
        assertFalse(Origin.isSameOriginOrIdentity(longS, strasseRoot))
        assertFalse(Origin.isSameOriginOrIdentity(kelvin, strasseRoot))
    }

    @Test
    fun `backslash authority has no origin when accepted by JVM URL parser`() {
        val root = URL("https://ibm.example/")
        val backslashUrl =
            try {
                URL("https://evil.example\\@ibm.example/p2")
            } catch (_: Exception) {
                null
            }
        if (backslashUrl != null) {
            assertNull(Origin.of(backslashUrl))
            assertFalse(Origin.isSameOriginOrIdentity(backslashUrl, root))
        }
    }

    @Test
    fun `no-authority URLs have no origin and are untrusted even as their own trust root`() {
        val noAuth = URL("https:evil.example/p")
        val singleSlash = URL("https:/u:secret@evil.example/p")
        val tripleSlash = URL("https:///u:secret@evil.example/p")
        val fileUrl = URL("file:///etc/hosts")

        assertNull(Origin.of(noAuth))
        assertNull(Origin.of(singleSlash))
        assertNull(Origin.of(tripleSlash))
        assertNull(Origin.of(fileUrl))

        assertFalse(Origin.isSameOriginOrIdentity(noAuth, URL("https://evil.example/")))
        assertFalse(Origin.isSameOriginOrIdentity(noAuth, noAuth))
        assertFalse(Origin.isSameOriginOrIdentity(singleSlash, singleSlash))
        assertFalse(Origin.isSameOriginOrIdentity(tripleSlash, tripleSlash))
        assertFalse(Origin.isSameOriginOrIdentity(fileUrl, fileUrl))
    }

    @Test
    fun `two-at authority has no origin and differing two-at authorities are untrusted`() {
        val ibmTwoAt = URL("https://a@b@ibm.example/")
        val evilTwoAt = URL("https://a@b@evil.example/")
        assertNull(Origin.of(ibmTwoAt))
        assertNull(Origin.of(evilTwoAt))
        assertFalse(Origin.isSameOriginOrIdentity(evilTwoAt, ibmTwoAt))
        assertFalse(Origin.isSameOriginOrIdentity(ibmTwoAt, URL("https://ibm.example/")))
    }

    @Test
    fun `trust root own scheme and raw authority are trusted even without an RFC 3986 origin`() {
        val buecherRoot = URL("https://b\u00FCcher.example/")
        assertNull(Origin.of(buecherRoot))

        assertTrue(Origin.isSameOriginOrIdentity(URL("https://b\u00FCcher.example/"), buecherRoot))
        assertTrue(Origin.isSameOriginOrIdentity(URL("https://b\u00FCcher.example/next?a=1"), buecherRoot))
        assertTrue(Origin.isSameOriginOrIdentity(URL("HTTPS://b\u00FCcher.example/next"), buecherRoot))

        assertFalse(Origin.isSameOriginOrIdentity(URL("https://b\u00FCcher.example:443/"), buecherRoot))
        assertFalse(Origin.isSameOriginOrIdentity(URL("http://b\u00FCcher.example/"), buecherRoot))

        val twoAtRoot = URL("https://a@b@ibm.example/")
        assertTrue(Origin.isSameOriginOrIdentity(URL("https://a@b@ibm.example/next"), twoAtRoot))
        assertFalse(Origin.isSameOriginOrIdentity(URL("http://a@b@ibm.example/next"), twoAtRoot))
    }

    @Test
    fun `non-digit ports have no origin`() {
        val root = URL("https://ibm.example/")
        val plusPort =
            try {
                URL("https://ibm.example:+443/p")
            } catch (_: Exception) {
                null
            }
        if (plusPort != null) {
            assertNull(Origin.of(plusPort))
            assertFalse(Origin.isSameOriginOrIdentity(plusPort, root))
        }
    }

    @Test
    fun `parseTrustedOrigin reduces valid URLs to normalized origin and rejects invalid ones`() {
        val reduced = Origin.parseTrustedOrigin("HTTPS://user:secret@Partner.Example:443/v1/items?k=v#frag")
        assertEquals("https", reduced.scheme)
        assertEquals("partner.example", reduced.host)
        assertEquals(443, reduced.port)
        assertEquals("https://partner.example", reduced.toOriginString())

        val customPort = Origin.parseTrustedOrigin("http://partner.example:8080/api")
        assertEquals("http://partner.example:8080", customPort.toOriginString())

        val ipv6 = Origin.parseTrustedOrigin("https://[::1]/v1")
        assertEquals("https://[::1]", ipv6.toOriginString())

        val invalid =
            listOf(
                "",
                "   ",
                "/relative/path",
                "partner.example",
                "//partner.example",
                "ftp://partner.example",
                "file:///etc/hosts",
                "https://*.example.com",
                "https://a.*.example.com",
                "https://evil.example\\@partner.example",
                "https://b\u00FCcher.example",
                "https://a@b@partner.example",
                "https:partner.example/p",
                "https:///p",
                "https://partner.example:0",
                "https://partner.example:65536",
                "https://partner.example:+443",
                "https://partner.example:-1",
            )
        for (raw in invalid) {
            assertFailsWith<IllegalArgumentException>("expected IAE for '$raw'") {
                Origin.parseTrustedOrigin(raw)
            }
        }
    }

    @Test
    fun `isTrusted checks the call's trust root and its pipeline's trusted origins`() {
        val pipeline =
            HttpPipeline.builder(HttpTransport { _, _ -> error("not called") })
                .addTrustedOrigin("https://b.example/ignored?q=1")
                .build()
        val call =
            Call(
                id = 1L,
                options = RequestOptions.EMPTY,
                clock = Clock.SYSTEM,
                trustRoot = URL("https://a.example/v1"),
                plan = pipeline.plan,
            )

        assertTrue(Origin.isTrusted(call, URL("https://a.example/v2")))
        assertTrue(Origin.isTrusted(call, URL("HTTPS://B.EXAMPLE:443/v2")))
        assertFalse(Origin.isTrusted(call, URL("https://b.example:8443/v2")))
        assertFalse(Origin.isTrusted(call, URL("https://c.example/v2")))
        assertFalse(Origin.isTrusted(call, URL("https://\u0131bm.example/")))
        assertFalse(Origin.isTrusted(call, URL("https:b.example/p")))
    }

    @Test
    fun `redactedTargetOrigin omits userinfo, path, query, and fragment`() {
        assertEquals(
            "https://evil.example",
            Origin.redactedTargetOrigin(URL("https://u:S3CR3T@EVIL.EXAMPLE:443/p?api_key=k#f")),
        )
        assertEquals(
            "https://evil.example:8443",
            Origin.redactedTargetOrigin(URL("https://bob@corp.example:S3CR3T@evil.example:8443/p?q=1")),
        )
        assertEquals(
            "https://b\u00FCcher.example",
            Origin.redactedTargetOrigin(URL("https://b\u00FCcher.example/p?q=1")),
        )
        assertEquals("[malformed url]", Origin.redactedTargetOrigin(URL("https:evil.example/p")))
        val valid = Origin.of(URL("https://api.example/x"))
        assertNotNull(valid)
        assertEquals("https://api.example", valid.toString())
    }

    @Test
    fun `parseTrustedOrigin rejections never echo the userinfo or query they were given`() {
        val rejected =
            listOf(
                "https://user:s3cret@api.example:99999",
                "ftp://user:s3cret@api.example",
                "https://user:s3cret@*.example",
                "https://user:s3cret@ap i.example/?token=s3cret",
                "https:/user:s3cret@api.example",
                // `URL` quotes the whole input when it finds no scheme.
                "//user:s3cret@api.example",
                "user:s3cret@api.example",
                "\\\\user:s3cret@api.example",
            )
        for (input in rejected) {
            val failure = assertFailsWith<IllegalArgumentException> { Origin.parseTrustedOrigin(input) }
            val message = failure.message.orEmpty()
            assertTrue(message.startsWith("Invalid trusted origin"), message)
            assertFalse(failure.stackTraceToString().contains("s3cret"), "$input -> ${failure.stackTraceToString()}")
        }
    }
}
