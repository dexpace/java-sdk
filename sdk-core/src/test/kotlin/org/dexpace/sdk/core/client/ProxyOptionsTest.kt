/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.auth.AuthChallenge
import org.dexpace.sdk.core.auth.AuthorizationHeader
import org.dexpace.sdk.core.auth.ChallengeHandler
import org.dexpace.sdk.core.config.Configuration
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.slf4j.event.Level
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI
import java.net.URISyntaxException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ProxyOptionsTest {
    // ----- Builder construction -----

    @Test
    fun `builder with type and address only`() {
        val po = proxyOptions(ProxyOptions.Type.HTTP, InetSocketAddress("proxy", 8080))
        assertEquals(ProxyOptions.Type.HTTP, po.type)
        assertEquals("proxy", po.address.hostString)
        assertEquals(8080, po.address.port)
        assertTrue(po.nonProxyHosts.isEmpty())
        assertNull(po.username)
        assertNull(po.password)
        assertNull(po.challengeHandler)
    }

    @Test
    fun `builder accepts SOCKS4 and SOCKS5 types`() {
        val s4 = proxyOptions(ProxyOptions.Type.SOCKS4, InetSocketAddress("p", 1080))
        val s5 = proxyOptions(ProxyOptions.Type.SOCKS5, InetSocketAddress("p", 1080))
        assertEquals(ProxyOptions.Type.SOCKS4, s4.type)
        assertEquals(ProxyOptions.Type.SOCKS5, s5.type)
    }

    // ----- bypassesProxy: glob patterns -----

    @Test
    fun `bypassesProxy matches subdomain wildcard`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                nonProxyHosts = listOf("*.example.com"),
            )
        assertTrue(po.bypassesProxy("internal.example.com"))
        assertTrue(po.bypassesProxy("api.example.com"))
    }

    @Test
    fun `bypassesProxy does not match unrelated hosts`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                nonProxyHosts = listOf("*.example.com"),
            )
        assertFalse(po.bypassesProxy("external.com"))
        // `*.example.com` requires at least one prefix character before the dot — bare
        // `example.com` does not match. Matches Java's StreamHandler / OkHttp behavior.
        assertFalse(po.bypassesProxy("other.org"))
    }

    @Test
    fun `bypassesProxy matches prefix wildcard like 127 dot star`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                nonProxyHosts = listOf("127.*"),
            )
        assertTrue(po.bypassesProxy("127.0.0.1"))
        assertTrue(po.bypassesProxy("127.5.5.5"))
        assertFalse(po.bypassesProxy("10.0.0.1"))
    }

    @Test
    fun `bypassesProxy matches exact literal host`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                nonProxyHosts = listOf("localhost"),
            )
        assertTrue(po.bypassesProxy("localhost"))
        assertFalse(po.bypassesProxy("localhost.example.com"))
    }

    @Test
    fun `bypassesProxy handles multiple wildcards`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                nonProxyHosts = listOf("*.internal.*"),
            )
        assertTrue(po.bypassesProxy("api.internal.com"))
        assertTrue(po.bypassesProxy("svc.internal.net"))
        assertFalse(po.bypassesProxy("api.external.com"))
    }

    @Test
    fun `bypassesProxy is case-insensitive`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                nonProxyHosts = listOf("*.example.com"),
            )
        assertTrue(po.bypassesProxy("API.EXAMPLE.COM"))
        assertTrue(po.bypassesProxy("Internal.Example.Com"))
    }

    @Test
    fun `bypassesProxy with empty list never bypasses`() {
        val po = proxyOptions(ProxyOptions.Type.HTTP, InetSocketAddress("proxy", 8080))
        assertFalse(po.bypassesProxy("anywhere.com"))
        assertFalse(po.bypassesProxy("localhost"))
    }

    @Test
    fun `bypassesProxy escapes regex metacharacters in glob literal`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                // Literal `.` should not match `a` or `?` — without escaping it would.
                nonProxyHosts = listOf("api.example.com"),
            )
        assertTrue(po.bypassesProxy("api.example.com"))
        assertFalse(po.bypassesProxy("apixexample-com"))
    }

    @Test
    fun `bypassesProxy multiple patterns linear scan`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                nonProxyHosts = listOf("*.example.com", "localhost", "127.*"),
            )
        assertTrue(po.bypassesProxy("a.example.com"))
        assertTrue(po.bypassesProxy("localhost"))
        assertTrue(po.bypassesProxy("127.0.0.1"))
        assertFalse(po.bypassesProxy("10.0.0.1"))
    }

    // ----- fromConfiguration: system properties -----

    @Test
    fun `fromConfiguration reads https proxyHost and proxyPort sysprops`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy.example.com"
                        "https.proxyPort" -> "8443"
                        else -> null
                    }
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(ProxyOptions.Type.HTTP, po.type)
        assertEquals("proxy.example.com", po.address.hostString)
        assertEquals(8443, po.address.port)
    }

    @Test
    fun `fromConfiguration reads https proxyUser and proxyPassword sysprops`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "8443"
                        "https.proxyUser" -> "alice"
                        "https.proxyPassword" -> "wonderland"
                        else -> null
                    }
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("alice", po.username)
        assertEquals("wonderland", po.password)
    }

    @Test
    fun `fromConfiguration falls back from https to http proxyHost`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "http.proxyHost" -> "fallback.example.com"
                        "http.proxyPort" -> "3128"
                        else -> null
                    }
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("fallback.example.com", po.address.hostString)
        assertEquals(3128, po.address.port)
    }

    @Test
    fun `fromConfiguration https proxyHost wins over http proxyHost`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "secure.proxy"
                        "https.proxyPort" -> "8443"
                        "http.proxyHost" -> "plain.proxy"
                        "http.proxyPort" -> "3128"
                        else -> null
                    }
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("secure.proxy", po.address.hostString)
        assertEquals(8443, po.address.port)
    }

    @Test
    fun `fromConfiguration system property wins over env var`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTPS_PROXY") "http://env.proxy:9000" else null
                }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "sys.proxy"
                        "https.proxyPort" -> "8443"
                        else -> null
                    }
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("sys.proxy", po.address.hostString)
        assertEquals(8443, po.address.port)
    }

    // ----- fromConfiguration: env vars -----

    @Test
    fun `fromConfiguration parses HTTPS_PROXY with embedded credentials`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTPS_PROXY") "http://user:pass@proxy.example.com:8080" else null
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("proxy.example.com", po.address.hostString)
        assertEquals(8080, po.address.port)
        assertEquals("user", po.username)
        assertEquals("pass", po.password)
    }

    @Test
    fun `fromConfiguration refuses an HTTPS_PROXY username holding an encoded colon`() {
        // AUTH-14: `dom%3Aalice:pw` is user `dom:alice` with password `pw`. Split after decoding,
        // it became user `dom` with password `alice:pw`, the re-split this refusal exists to stop.
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTPS_PROXY") "http://dom%3Aalice:pw@proxy.example.com:8080" else null
                }
                .propertySource { null }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration decodes each half of HTTPS_PROXY userinfo after splitting it`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTPS_PROXY") "http://al%40ice:p%3Aw%25d@proxy.example.com:8080" else null
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("al@ice", po.username)
        assertEquals("p:w%d", po.password)
    }

    @Test
    fun `fromConfiguration decodes an HTTPS_PROXY username given with no password`() {
        // The userinfo holds no literal colon, so it is all username: decoded, and refused when
        // the decoding yields a colon (AUTH-14).
        fun resolve(url: String): ProxyOptions? =
            ProxyOptions.fromConfiguration(
                Configuration.Builder()
                    .environmentSource { name -> if (name == "HTTPS_PROXY") url else null }
                    .propertySource { null }
                    .build(),
            )
        val decoded = resolve("http://al%40ice@proxy.example.com:8080")
        assertNotNull(decoded)
        assertEquals("al@ice", decoded.username)
        assertNull(decoded.password)
        assertNull(resolve("http://dom%3Aalice@proxy.example.com:8080"))
    }

    @Test
    fun `fromConfiguration refuses an https proxyUser holding a colon`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy.example.com"
                        "https.proxyPort" -> "8080"
                        "https.proxyUser" -> "dom:alice"
                        "https.proxyPassword" -> "pw"
                        else -> null
                    }
                }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration parses HTTPS_PROXY without credentials`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTPS_PROXY") "http://proxy.example.com:8080" else null
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("proxy.example.com", po.address.hostString)
        assertEquals(8080, po.address.port)
        assertNull(po.username)
        assertNull(po.password)
    }

    @Test
    fun `fromConfiguration parses env-var URL with username only (no colon, no password)`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTPS_PROXY") "http://justuser@proxy.example.com:8080" else null
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("justuser", po.username)
        assertNull(po.password)
    }

    @Test
    fun `fromConfiguration falls back from HTTPS_PROXY to HTTP_PROXY env var`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTP_PROXY") "http://only.http.proxy:3128" else null
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("only.http.proxy", po.address.hostString)
        assertEquals(3128, po.address.port)
    }

    @Test
    fun `fromConfiguration returns null when no proxy is configured`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { null }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration returns null on empty env var URL`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name -> if (name == "HTTPS_PROXY") "" else null }
                .propertySource { null }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    // ----- fromConfiguration: port validation -----

    @Test
    fun `fromConfiguration returns null on non-numeric port sysprop`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "not-a-number"
                        else -> null
                    }
                }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration returns null on negative port sysprop`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "-1"
                        else -> null
                    }
                }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration returns null on out-of-range port sysprop`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "70000"
                        else -> null
                    }
                }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration accepts the port bounds 0 and 65535 from sysprops and from a proxy URL`() {
        // CFG-25: a port within 0..65535 is valid, both ends included, on each parsing path.
        for (port in listOf(0, 65535)) {
            val fromSysprop =
                Configuration.Builder()
                    .environmentSource { null }
                    .propertySource { name ->
                        when (name) {
                            "https.proxyHost" -> "proxy"
                            "https.proxyPort" -> port.toString()
                            else -> null
                        }
                    }
                    .build()
            assertEquals(port, assertNotNull(ProxyOptions.fromConfiguration(fromSysprop), "sysprop $port").address.port)

            val fromUrl =
                Configuration.Builder()
                    .environmentSource { name -> if (name == "HTTPS_PROXY") "http://proxy:$port" else null }
                    .propertySource { null }
                    .build()
            assertEquals(port, assertNotNull(ProxyOptions.fromConfiguration(fromUrl), "URL $port").address.port)
        }
    }

    @Test
    fun `fromConfiguration returns null when sysprop has host but no port`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name -> if (name == "https.proxyHost") "proxy" else null }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration returns null on malformed env var URL`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name -> if (name == "HTTPS_PROXY") "::::::not-a-url" else null }
                .propertySource { null }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration returns null when env var URL is missing host`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name -> if (name == "HTTPS_PROXY") "http://:8080" else null }
                .propertySource { null }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration returns null when env var URL has no port`() {
        // URI.getPort() returns -1 when absent → rejected.
        val cfg =
            Configuration.Builder()
                .environmentSource { name -> if (name == "HTTPS_PROXY") "http://proxy.example.com" else null }
                .propertySource { null }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `the warning for an unusable proxy URL holds none of its credentials`() {
        // XCUT-19: URLs failing each check; some hide their userinfo from `URI`, `URL` or `UrlRedactor`.
        val urls =
            listOf(
                // No port, or one out of range.
                "http://alice:hunter2@proxy.corp",
                "http://alice:hunter2@proxy.corp:99999",
                // The same, read by the parser as a host and a port.
                "http://alice:99999",
                "http://alice:99999/hunter2@proxy.corp:8080",
                "http://alice:#hunter2@proxy.corp:8080",
                "http://alice:?hunter2@proxy.corp:8080",
                // No valid host.
                "http://alice:hunter2@:8080",
                "http://alice:x@hunter2@proxy.corp:8080",
                "http://alice:x#hunter2@proxy.corp:8080",
                "http://alice:x?hunter2@proxy.corp:8080",
                "alice:hunter2@proxy.corp:8080",
                "alice:hunter2",
                "/alice:hunter2@proxy.corp:8080",
                "http://alice:hunter2",
                // Not a URI, which `URISyntaxException` quotes.
                "http://alice:hunter2 @proxy.corp:8080",
                "http://alice:%zzhunter2@proxy.corp:8080",
                "http://alice:hunter2@[::1",
                // A user name holding `:` (AUTH-14); the parser reads the second's host and port from its password.
                "http://corp%3Aalice:hunter2@127.0.0.1:8080",
                "http://corp%3Aalice:x@10.9.8.7:1234/hunter2@proxy.corp:8080",
            )
        for (url in urls) {
            val record = proxyWarningFor(url)
            val causes = generateSequence(record.cause) { it.cause }.toList()
            val logged = "${record.message} ${record.keyValues} $causes"
            for (credential in listOf("alice", "hunter2", "99999", "10.9.8.7", "1234")) {
                assertFalse(credential in logged, "$credential of $url logged: $logged")
            }
        }
    }

    @Test
    fun `the warning for a proxy URL that does not parse gives the reason`() {
        val url = "http://alice:%zzhunter2@proxy.corp:8080"
        val reason = assertFailsWith<URISyntaxException> { URI(url) }.reason
        assertEquals(reason, proxyWarningFor(url).keyValues.single { it.key == "reason" }.value)
    }

    @Test
    fun `the warning for a proxy user name holding a colon keeps the cause`() {
        val cause = proxyWarningFor("http://corp%3Aalice:hunter2@127.0.0.1:8080").cause
        assertEquals("username must not contain ':' (RFC 7617 section 2)", cause?.message)
    }

    /** The one record logged when `HTTPS_PROXY` is [url], which must configure no proxy. */
    private fun proxyWarningFor(url: String): RecordingSlf4jLogger.LogRecord {
        val fake = RecordingSlf4jLogger()
        val savedLogger = ProxyOptions.logger
        ProxyOptions.logger = ClientLogger.forTesting(fake)
        try {
            val cfg =
                Configuration.Builder()
                    .environmentSource { name -> if (name == "HTTPS_PROXY") url else null }
                    .propertySource { null }
                    .build()
            assertNull(ProxyOptions.fromConfiguration(cfg), url)
        } finally {
            ProxyOptions.logger = savedLogger
        }
        assertEquals(listOf(Level.WARN), fake.eventLevels("proxy.config.invalid"), url)
        return fake.records.single()
    }

    // ----- fromConfiguration: nonProxyHosts -----

    @Test
    fun `fromConfiguration reads http nonProxyHosts sysprop with pipe separator`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "8443"
                        "http.nonProxyHosts" -> "*.internal.com|localhost|127.*"
                        else -> null
                    }
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(listOf("*.internal.com", "localhost", "127.*"), po.nonProxyHosts)
        assertTrue(po.bypassesProxy("api.internal.com"))
        assertTrue(po.bypassesProxy("localhost"))
        assertTrue(po.bypassesProxy("127.0.0.1"))
    }

    @Test
    fun `fromConfiguration reads NO_PROXY env var with comma separator`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    when (name) {
                        "HTTPS_PROXY" -> "http://proxy:8080"
                        "NO_PROXY" -> "*.example.com,localhost,127.*"
                        else -> null
                    }
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(listOf("*.example.com", "localhost", "127.*"), po.nonProxyHosts)
    }

    @Test
    fun `fromConfiguration sysprop nonProxyHosts wins over env var NO_PROXY`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    when (name) {
                        "HTTPS_PROXY" -> "http://proxy:8080"
                        "NO_PROXY" -> "from-env.com"
                        else -> null
                    }
                }
                .propertySource { name ->
                    if (name == "http.nonProxyHosts") "from-sysprop.com" else null
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(listOf("from-sysprop.com"), po.nonProxyHosts)
    }

    @Test
    fun `fromConfiguration NO_PROXY equals star returns null bypass everything`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    when (name) {
                        "HTTPS_PROXY" -> "http://proxy:8080"
                        "NO_PROXY" -> "*"
                        else -> null
                    }
                }
                .propertySource { null }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration sysprop nonProxyHosts equals star returns null bypass everything`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "8443"
                        "http.nonProxyHosts" -> "*"
                        else -> null
                    }
                }
                .build()
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration NO_PROXY honors backslash escape on comma`() {
        // `a\,b,c` → ["a,b", "c"] — first element contains a literal comma.
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    when (name) {
                        "HTTPS_PROXY" -> "http://proxy:8080"
                        "NO_PROXY" -> "a\\,b,c"
                        else -> null
                    }
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(listOf("a,b", "c"), po.nonProxyHosts)
    }

    @Test
    fun `fromConfiguration http nonProxyHosts honors backslash escape on pipe`() {
        // `a\|b|c` → ["a|b", "c"]
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "8443"
                        "http.nonProxyHosts" -> "a\\|b|c"
                        else -> null
                    }
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(listOf("a|b", "c"), po.nonProxyHosts)
    }

    // ----- IPv6 -----

    @Test
    fun `direct constructor accepts IPv6 address`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("::1", 8080),
            )
        assertEquals(8080, po.address.port)
        // InetSocketAddress canonicalises to the resolved (or unresolved) form. We assert
        // that the address is non-null and the port stuck — that's all that matters.
        assertNotNull(po.address.address ?: po.address.hostString)
    }

    @Test
    fun `fromConfiguration parses IPv6 bracketed proxy URL`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name -> if (name == "HTTPS_PROXY") "http://[::1]:8080" else null }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(8080, po.address.port)
        // URI strips the brackets; the resulting host is `::1` or `0:0:0:0:0:0:0:1` post-normalisation.
        val host = po.address.hostString
        assertTrue(
            host == "::1" || host == "0:0:0:0:0:0:0:1" || host.contains(":"),
            "Expected IPv6-looking host, got '$host'",
        )
    }

    // ----- Credentials & ChallengeHandler interaction -----

    @Test
    fun `username and password without challengeHandler implies Basic auth`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                username = "u",
                password = "p",
            )
        assertEquals("u", po.username)
        assertEquals("p", po.password)
        assertNull(po.challengeHandler)
    }

    @Test
    fun `challengeHandler can be supplied directly`() {
        val handler = StubChallengeHandler()
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                challengeHandler = handler,
            )
        assertSame(handler, po.challengeHandler)
    }

    @Test
    fun `challengeHandler is retained alongside username and password`() {
        // When both are present we keep both verbatim. challengeHandler is a reserved slot:
        // no shipped transport reads it today (the OkHttp transport applies Basic auth from
        // username/password, the JDK transport delegates Basic/Digest negotiation to the JDK
        // stack from the same credentials). ProxyOptions itself stores the handler without
        // enforcing any precedence; this test pins that both fields survive construction.
        val handler = StubChallengeHandler()
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                username = "u",
                password = "p",
                challengeHandler = handler,
            )
        assertEquals("u", po.username)
        assertEquals("p", po.password)
        assertSame(handler, po.challengeHandler)
    }

    // ----- compileGlob direct -----

    @Test
    fun `compileGlob escapes regex metacharacters`() {
        val p = ProxyOptions.compileGlob("a.b")
        assertTrue(p.matcher("a.b").matches())
        // A literal `.` must NOT match an arbitrary character.
        assertFalse(p.matcher("axb").matches())
    }

    @Test
    fun `compileGlob expands star to dot-star`() {
        val p = ProxyOptions.compileGlob("*.example.com")
        assertTrue(p.matcher("api.example.com").matches())
        assertTrue(p.matcher("api.v2.example.com").matches())
        assertFalse(p.matcher("example.org").matches())
    }

    @Test
    fun `compileGlob expands question mark to single character`() {
        val p = ProxyOptions.compileGlob("a?c")
        assertTrue(p.matcher("abc").matches())
        assertTrue(p.matcher("axc").matches())
        assertFalse(p.matcher("ac").matches())
        assertFalse(p.matcher("abcd").matches())
    }

    @Test
    fun `compileGlob is case-insensitive`() {
        val p = ProxyOptions.compileGlob("*.example.com")
        assertTrue(p.matcher("API.EXAMPLE.COM").matches())
    }

    @Test
    fun `compileGlob escapes every regex metacharacter handled by the switch`() {
        // Each char in `.\+()[]{}^$|` must be escaped so it is treated as a literal in the
        // resulting pattern. Exercise them all in one pattern to drive the metachar branches.
        val p = ProxyOptions.compileGlob(".\\+()[]{}^\$|")
        assertTrue(p.matcher(".\\+()[]{}^\$|").matches())
        // None of the chars must function as regex operators — assert a literal next char
        // doesn't accidentally turn into "anything".
        assertFalse(p.matcher("axxxxxxxxxxx").matches())
    }

    // ----- fromConfiguration: env var URL userinfo edge cases -----

    @Test
    fun `fromConfiguration env URL with username-only userinfo no colon`() {
        // Userinfo `user@host:port` (no `:password`) — exercises the `colon < 0` branch
        // of the userinfo split in parseProxyUrl.
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTPS_PROXY") "http://alice@proxy.example.com:8080" else null
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("alice", po.username)
        assertNull(po.password)
    }

    @Test
    fun `fromConfiguration env URL with password containing colon retains colons in pass`() {
        // Password may itself contain colons. The split-at-first-colon behaviour preserves them.
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    if (name == "HTTPS_PROXY") "http://user:p:a:s:s@proxy:8080" else null
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals("user", po.username)
        assertEquals("p:a:s:s", po.password)
    }

    @Test
    fun `fromConfiguration drops empty fragments in NO_PROXY env var`() {
        // `"foo,,bar"` → ["foo", "bar"] — exercises the `filter { it.isNotEmpty() }`
        // branch in splitAndUnescape where some splits ARE empty.
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    when (name) {
                        "HTTPS_PROXY" -> "http://proxy:8080"
                        "NO_PROXY" -> "foo,,bar"
                        else -> null
                    }
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(listOf("foo", "bar"), po.nonProxyHosts)
    }

    @Test
    fun `fromConfiguration single-non-star nonProxyHost stays in the list`() {
        // sysProp size==1 but parts[0] != "*" → returns the list, not BYPASS_ALL.
        // Verifies the AND-branch where the first conjunct (size==1) is true but the
        // second (parts[0]=="*") is false.
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "8443"
                        "http.nonProxyHosts" -> "single.host"
                        else -> null
                    }
                }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(listOf("single.host"), po.nonProxyHosts)
    }

    @Test
    fun `fromConfiguration single-non-star nonProxyHost via env var NO_PROXY`() {
        // env-var path mirror of the previous test: size==1 but != "*" — exercises the
        // env-var branch's size==1 && != "*" predicate.
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    when (name) {
                        "HTTPS_PROXY" -> "http://proxy:8080"
                        "NO_PROXY" -> "single.host"
                        else -> null
                    }
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertEquals(listOf("single.host"), po.nonProxyHosts)
    }

    // ----- toString masking -----

    @Test
    fun `toString masks both username and password when present`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                username = "alice",
                password = "wonderland",
            )
        val s = po.toString()
        // The literal credentials must never appear in the rendered form.
        assertFalse(s.contains("alice"), "username leaked into toString: $s")
        assertFalse(s.contains("wonderland"), "password leaked into toString: $s")
        assertTrue(s.contains("username=***"), "expected masked username, got: $s")
        assertTrue(s.contains("password=***"), "expected masked password, got: $s")
    }

    @Test
    fun `toString renders null credentials as the literal null token`() {
        val po = proxyOptions(ProxyOptions.Type.HTTP, InetSocketAddress("proxy", 8080))
        val s = po.toString()
        // Both fields are absent → JVM `null` representation in the rendered output.
        assertTrue(s.contains("username=null"), "expected username=null, got: $s")
        assertTrue(s.contains("password=null"), "expected password=null, got: $s")
    }

    @Test
    fun `toString includes type, address, and nonProxyHosts`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.SOCKS5,
                InetSocketAddress("p.example", 1080),
                nonProxyHosts = listOf("*.internal"),
            )
        val s = po.toString()
        assertTrue(s.contains("type=SOCKS5"), s)
        assertTrue(s.contains("nonProxyHosts=[*.internal]"), s)
    }

    @Test
    fun `toString masks username when only username present`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                username = "u",
            )
        val s = po.toString()
        assertFalse(s.contains("=u,"), s)
        assertTrue(s.contains("username=***"), s)
        assertTrue(s.contains("password=null"), s)
    }

    // ----- isBypassAllHosts flag -----

    @Test
    fun `isBypassAllHosts=true makes bypassesProxy return true for any host`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                isBypassAllHosts = true,
            )
        assertTrue(po.bypassesProxy("api.example.com"))
        assertTrue(po.bypassesProxy("localhost"))
        assertTrue(po.bypassesProxy("127.0.0.1"))
        assertTrue(po.bypassesProxy("completely-unrelated.org"))
    }

    @Test
    fun `isBypassAllHosts=false defers to nonProxyHosts list`() {
        val po =
            proxyOptions(
                ProxyOptions.Type.HTTP,
                InetSocketAddress("proxy", 8080),
                nonProxyHosts = listOf("*.internal.com"),
                isBypassAllHosts = false,
            )
        assertTrue(po.bypassesProxy("api.internal.com"))
        assertFalse(po.bypassesProxy("external.com"))
    }

    @Test
    fun `isBypassAllHosts defaults to false`() {
        val po = proxyOptions(ProxyOptions.Type.HTTP, InetSocketAddress("proxy", 8080))
        assertFalse(po.isBypassAllHosts)
        assertFalse(po.bypassesProxy("any.host"))
    }

    @Test
    fun `fromConfiguration NO_PROXY=star sets isBypassAllHosts and returns null`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    when (name) {
                        "HTTPS_PROXY" -> "http://proxy:8080"
                        "NO_PROXY" -> "*"
                        else -> null
                    }
                }
                .propertySource { null }
                .build()
        // The bypass-all case causes fromConfiguration to return null (no proxy).
        assertNull(ProxyOptions.fromConfiguration(cfg))
    }

    @Test
    fun `fromConfiguration normal nonProxyHosts does not set isBypassAllHosts`() {
        val cfg =
            Configuration.Builder()
                .environmentSource { name ->
                    when (name) {
                        "HTTPS_PROXY" -> "http://proxy:8080"
                        "NO_PROXY" -> "*.internal.com,localhost"
                        else -> null
                    }
                }
                .propertySource { null }
                .build()
        val po = ProxyOptions.fromConfiguration(cfg)
        assertNotNull(po)
        assertFalse(po.isBypassAllHosts)
        assertEquals(listOf("*.internal.com", "localhost"), po.nonProxyHosts)
    }

    // ----- Type enum values -----

    @Test
    fun `Type enum exposes HTTP SOCKS4 SOCKS5 values`() {
        val values = ProxyOptions.Type.values().toSet()
        assertEquals(setOf(ProxyOptions.Type.HTTP, ProxyOptions.Type.SOCKS4, ProxyOptions.Type.SOCKS5), values)
        assertEquals(ProxyOptions.Type.HTTP, ProxyOptions.Type.valueOf("HTTP"))
        assertEquals(ProxyOptions.Type.SOCKS4, ProxyOptions.Type.valueOf("SOCKS4"))
        assertEquals(ProxyOptions.Type.SOCKS5, ProxyOptions.Type.valueOf("SOCKS5"))
    }

    // ----- @JvmStatic bridge methods (static side of ProxyOptions) -----

    @Test
    fun `static bridge for fromConfiguration is callable via reflection`() {
        // The `@JvmStatic` static method on `ProxyOptions` (distinct from the Companion's
        // implementation) is invoked when Java callers write `ProxyOptions.fromConfiguration(cfg)`.
        // Kotlin call sites go to the Companion; only reflective or Java-side calls exercise
        // the static-bridge body line, so cover it explicitly here.
        val cfg =
            Configuration.Builder()
                .environmentSource { null }
                .propertySource { name ->
                    when (name) {
                        "https.proxyHost" -> "proxy"
                        "https.proxyPort" -> "8443"
                        else -> null
                    }
                }
                .build()
        val method =
            ProxyOptions::class.java.getMethod(
                "fromConfiguration",
                org.dexpace.sdk.core.config.Configuration::class.java,
            )
        val result = method.invoke(null, cfg)
        assertNotNull(result)
        assertTrue(result is ProxyOptions)
    }

    @Test
    fun `compileGlob is accessible from Kotlin as a companion function`() {
        // `internal fun compileGlob` lives on the Companion object. Without @JvmStatic
        // there is no static bridge on the outer class; callers use Kotlin accessor syntax.
        val pattern = ProxyOptions.compileGlob("*.example.com")
        // Verify the result is a non-null compiled regex.
        assertTrue(pattern.matcher("api.example.com").matches())
        assertFalse(pattern.matcher("api.other.com").matches())
    }

    // ----- fromEnvironment: convenience over process env and system properties -----

    private fun withSystemProperties(
        vararg entries: Pair<String, String?>,
        block: () -> Unit,
    ) {
        val saved = entries.associate { (k, _) -> k to System.getProperty(k) }
        try {
            for ((k, v) in entries) {
                if (v == null) {
                    System.clearProperty(k)
                } else {
                    System.setProperty(k, v)
                }
            }
            block()
        } finally {
            for ((k, v) in saved) {
                if (v == null) {
                    System.clearProperty(k)
                } else {
                    System.setProperty(k, v)
                }
            }
        }
    }

    @Test
    fun `fromEnvironment resolves the proxy from system properties`() {
        withSystemProperties(
            "https.proxyHost" to "global.proxy",
            "https.proxyPort" to "8443",
            "http.nonProxyHosts" to "non-matching.invalid",
            "no.proxy" to null,
        ) {
            val po = ProxyOptions.fromEnvironment()
            assertNotNull(po)
            assertEquals("global.proxy", po.address.hostString)
            assertEquals(8443, po.address.port)
        }
    }

    @Test
    fun `fromEnvironment matches fromConfiguration with no overrides`() {
        withSystemProperties(
            "https.proxyHost" to null,
            "https.proxyPort" to null,
            "http.proxyHost" to null,
            "http.proxyPort" to null,
            "https.proxy" to null,
            "http.proxy" to null,
            "http.nonProxyHosts" to null,
            "no.proxy" to null,
        ) {
            val expected = ProxyOptions.fromConfiguration(Configuration.builder().build())
            val actual = ProxyOptions.fromEnvironment()
            if (expected == null) {
                assertNull(actual)
            } else {
                assertNotNull(actual)
                assertEquals(expected.type, actual.type)
                assertEquals(expected.address, actual.address)
                assertEquals(expected.nonProxyHosts, actual.nonProxyHosts)
                assertEquals(expected.username, actual.username)
                assertEquals(expected.password, actual.password)
                assertEquals(expected.challengeHandler, actual.challengeHandler)
                assertEquals(expected.isBypassAllHosts, actual.isBypassAllHosts)
            }
        }
    }

    @Test
    fun `fromEnvironment bypass-all star returns null`() {
        withSystemProperties(
            "https.proxyHost" to "proxy",
            "https.proxyPort" to "8080",
            "http.nonProxyHosts" to "*",
            "no.proxy" to null,
        ) {
            assertNull(ProxyOptions.fromEnvironment())
        }
    }

    // ----- Builder validation, newBuilder, and defensive copy -----

    @Test
    fun `builder requires type and address`() {
        val typeEx =
            assertFailsWith<IllegalStateException> {
                ProxyOptions.builder()
                    .address(InetSocketAddress("proxy", 8080))
                    .build()
            }
        assertEquals("type is required", typeEx.message)

        val addressEx =
            assertFailsWith<IllegalStateException> {
                ProxyOptions.builder()
                    .type(ProxyOptions.Type.HTTP)
                    .build()
            }
        assertEquals("address is required", addressEx.message)
    }

    @Test
    fun `newBuilder copies all fields and leaves original unchanged`() {
        val handler = StubChallengeHandler()
        val original =
            ProxyOptions.builder()
                .type(ProxyOptions.Type.SOCKS5)
                .address(InetSocketAddress("proxy", 1080))
                .nonProxyHosts(listOf("*.internal.example.com"))
                .username("alice")
                .password("secret")
                .challengeHandler(handler)
                .bypassAllHosts(false)
                .build()

        val derived =
            original.newBuilder()
                .type(ProxyOptions.Type.HTTP)
                .bypassAllHosts(true)
                .build()

        assertEquals(ProxyOptions.Type.SOCKS5, original.type)
        assertFalse(original.isBypassAllHosts)
        assertEquals(ProxyOptions.Type.HTTP, derived.type)
        assertEquals(original.address, derived.address)
        assertEquals(original.nonProxyHosts, derived.nonProxyHosts)
        assertEquals("alice", derived.username)
        assertEquals("secret", derived.password)
        assertSame(handler, derived.challengeHandler)
        assertTrue(derived.isBypassAllHosts)
    }

    @Test
    fun `newBuilder round trip keeps every field the original set`() {
        // Every setter takes a non-default value, so a field the copy drops falls back to its
        // default and differs (HTTP-3).
        val handler = StubChallengeHandler()
        val original =
            ProxyOptions.builder()
                .type(ProxyOptions.Type.SOCKS5)
                .address(InetSocketAddress("proxy", 1080))
                .nonProxyHosts(listOf("*.internal.example.com"))
                .username("alice")
                .password("secret")
                .challengeHandler(handler)
                .bypassAllHosts(true)
                .build()

        val derived = original.newBuilder().build()

        assertEquals(ProxyOptions.Type.SOCKS5, derived.type)
        assertEquals(InetSocketAddress("proxy", 1080), derived.address)
        assertEquals(listOf("*.internal.example.com"), derived.nonProxyHosts)
        assertEquals("alice", derived.username)
        assertEquals("secret", derived.password)
        assertSame(handler, derived.challengeHandler)
        assertTrue(derived.isBypassAllHosts)
    }

    @Test
    fun `nonProxyHosts is defensively copied and unmodifiable`() {
        val input = mutableListOf("*.internal.example.com")
        val po =
            ProxyOptions.builder()
                .type(ProxyOptions.Type.HTTP)
                .address(InetSocketAddress("proxy", 8080))
                .nonProxyHosts(input)
                .build()

        input.add("*.evil.example.com")
        assertEquals(listOf("*.internal.example.com"), po.nonProxyHosts)
        assertFalse(po.bypassesProxy("a.evil.example.com"))
        assertFailsWith<UnsupportedOperationException> {
            (po.nonProxyHosts as MutableList<String>).add("*.mutated.example.com")
        }
    }

    @Test
    fun `toProxySelector bypasses matching hosts and URIs without a host`() {
        val addr = InetSocketAddress.createUnresolved("proxy.example", 8080)
        val po =
            proxyOptions(
                type = ProxyOptions.Type.HTTP,
                address = addr,
                nonProxyHosts = listOf("localhost", "*.internal.example"),
            )
        val selector = po.toProxySelector()

        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI.create("https://localhost:8443/health")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI.create("https://api.internal.example/v1")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI.create("mailto:user@example.com")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(null))
        assertEquals(
            listOf(Proxy(Proxy.Type.HTTP, addr)),
            selector.select(URI.create("https://public.example/v1")),
        )
        // connectFailed is a documented no-op and must not throw.
        selector.connectFailed(URI.create("https://public.example/v1"), addr, IOException("refused"))
    }

    @Test
    fun `toProxySelector honours isBypassAllHosts and maps SOCKS proxy types`() {
        val addr = InetSocketAddress.createUnresolved("socks.example", 1080)
        val socks4 = proxyOptions(type = ProxyOptions.Type.SOCKS4, address = addr).toProxySelector()
        val socks5 = proxyOptions(type = ProxyOptions.Type.SOCKS5, address = addr).toProxySelector()
        assertEquals(listOf(Proxy(Proxy.Type.SOCKS, addr)), socks4.select(URI.create("https://public.example/")))
        assertEquals(listOf(Proxy(Proxy.Type.SOCKS, addr)), socks5.select(URI.create("https://public.example/")))

        val bypassed =
            proxyOptions(
                type = ProxyOptions.Type.HTTP,
                address = addr,
                isBypassAllHosts = true,
            ).toProxySelector()
        assertEquals(listOf(Proxy.NO_PROXY), bypassed.select(URI.create("https://public.example/")))
    }

    private fun proxyOptions(
        type: ProxyOptions.Type,
        address: InetSocketAddress,
        nonProxyHosts: List<String> = emptyList(),
        username: String? = null,
        password: String? = null,
        challengeHandler: ChallengeHandler? = null,
        isBypassAllHosts: Boolean = false,
    ): ProxyOptions =
        ProxyOptions.builder()
            .type(type)
            .address(address)
            .nonProxyHosts(nonProxyHosts)
            .username(username)
            .password(password)
            .challengeHandler(challengeHandler)
            .bypassAllHosts(isBypassAllHosts)
            .build()

    // ----- Stub ChallengeHandler for tests -----

    private class StubChallengeHandler : ChallengeHandler {
        override fun handleChallenges(
            method: Method,
            uri: URI,
            challenges: List<AuthChallenge>,
            isProxy: Boolean,
        ): AuthorizationHeader? = if (isProxy) AuthorizationHeader("Proxy-Authorization", "stub") else null

        override fun canHandle(challenges: List<AuthChallenge>): Boolean = true
    }

    @Test
    fun `a Basic proxy username containing a colon fails build`() {
        // AUTH-14: a server splits the Basic pair at its first colon, so `al:ice` with `pw` would
        // be read as user `al` with password `ice:pw`.
        val builder =
            ProxyOptions.builder()
                .type(ProxyOptions.Type.HTTP)
                .address(InetSocketAddress.createUnresolved("proxy.example", 8080))
                .username("al:ice")
                .password("pw")
        val failure = assertFailsWith<IllegalArgumentException> { builder.build() }
        assertEquals("username must not contain ':' (RFC 7617 section 2)", failure.message)
    }

    @Test
    fun `a SOCKS proxy username may contain a colon`() {
        // RFC 1929 section 2 lets a SOCKS5 username hold any octet; only Basic splits at a colon.
        for (type in listOf(ProxyOptions.Type.SOCKS4, ProxyOptions.Type.SOCKS5)) {
            val options =
                ProxyOptions.builder()
                    .type(type)
                    .address(InetSocketAddress.createUnresolved("proxy.example", 1080))
                    .username("al:ice")
                    .password("pw")
                    .build()
            assertEquals("al:ice", options.username, "type=$type")
        }
    }
}
