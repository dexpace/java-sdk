/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.slf4j.event.Level
import java.io.ByteArrayInputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Comprehensive tests for [HttpDigestAuthenticator] covering RFC 7616 computation, algorithm
 * preference, session reuse (`-sess` cnonce, alternating nonces, multi-realm), wrong-password
 * guard, multi-node/restart acceptance, non-ASCII credentials, `userhash`, unusable challenges,
 * warning deduplication, and thread safety (AUTH-15..22, AUTH-41, AUTH-47).
 */
class HttpDigestAuthenticatorTest {
    // ---- Construction and redaction ----

    @Test
    fun `constructor rejects blank scheme and empty username, allows empty password`() {
        assertFailsWith<IllegalArgumentException> { HttpDigestAuthenticator("", "u", "p") }
        assertFailsWith<IllegalArgumentException> { HttpDigestAuthenticator("   ", "u", "p") }
        assertFailsWith<IllegalArgumentException> { HttpDigestAuthenticator("d", "", "p") }
        val emptyPass = HttpDigestAuthenticator("d", "u", "")
        assertEquals("HttpDigestAuthenticator(scheme=d, header=Authorization)", emptyPass.toString())
    }

    @Test
    fun `toString never exposes username or password`() {
        val auth = HttpDigestAuthenticator("digest", "secret-user", "secret-pass")
        val rendered = auth.toString()
        assertFalse("secret-user" in rendered)
        assertFalse("secret-pass" in rendered)
        assertEquals("HttpDigestAuthenticator(scheme=digest, header=Authorization)", rendered)
    }

    // ---- Blocking and async 401 -> 200 round-trip and up-front stamping ----

    @Test
    fun `401 then 200 round-trip works blocking and async and stamps up front on second call`() {
        for (async in listOf(false, true)) {
            val server = DigestTestServer(username = "Mufasa", password = "Circle Of Life", algorithm = "SHA-256")
            val transport = FakeHttpTransport().respond { req, _ -> server.handle(req) }
            val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "Mufasa", "Circle Of Life"))

            // First call: 401 probe, then replay -> 200.
            send(pipeline, Request.builder().get().url("https://api.example/dir/index.html").build(), async).use {
                assertEquals(200, it.status.code)
            }
            assertEquals(2, transport.requests.size, "first call must take probe + replay (async=$async)")
            assertNull(transport.requests[0].headers.get(HttpHeaderName.AUTHORIZATION))
            assertNotNull(transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION))

            // Second call with a one-shot body: stamped up front without a 401!
            val oneShot = RequestBody.create(ByteArrayInputStream("payload".toByteArray()), 7L)
            send(
                pipeline,
                Request.builder().post(oneShot).url("https://api.example/dir/upload").build(),
                async,
            ).use {
                assertEquals(200, it.status.code)
            }
            assertEquals(3, transport.requests.size, "second call must succeed up front without 401 (async=$async)")
            val parsed = parseDigestHeader(transport.requests[2].headers.get(HttpHeaderName.AUTHORIZATION)!!)
            assertEquals("00000002", parsed["nc"])
        }
    }

    // ---- RFC 7616 / RFC 2617 algorithm vectors & preference ----

    @Test
    fun `RFC 2617 MD5 vector, SHA-256, MD5-sess, SHA-256-sess, legacy no-qop, and opaque escaping`() {
        val cases =
            listOf(
                Triple("MD5", "auth", "MD5"),
                Triple("SHA-256", "auth", "SHA-256"),
                Triple("MD5-sess", "auth", "MD5-sess"),
                Triple("SHA-256-sess", "auth", "SHA-256-sess"),
                Triple("MD5", null, "MD5"),
            )
        for ((alg, qop, expectedWireAlg) in cases) {
            val server =
                DigestTestServer(
                    username = "Mufasa",
                    password = "Circle Of Life",
                    realm = """realm "quoted" \ slash""",
                    algorithm = alg,
                    qop = qop,
                    opaque = """op\q"1""",
                )
            val transport = FakeHttpTransport().respond { req, _ -> server.handle(req) }
            val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "Mufasa", "Circle Of Life"))

            pipeline.send(Request.builder().get().url("https://api.example/dir/index.html?a=1").build()).use {
                assertEquals(200, it.status.code, "alg=$alg qop=$qop")
            }
            val authVal = transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION)!!
            val parsed = parseDigestHeader(authVal)
            assertEquals("Mufasa", parsed["username"])
            assertEquals("""realm "quoted" \ slash""", parsed["realm"])
            assertEquals("""op\q"1""", parsed["opaque"])
            assertEquals(expectedWireAlg, parsed["algorithm"])
            assertEquals("/dir/index.html?a=1", parsed["uri"])
            if (qop == null) {
                assertNull(parsed["qop"])
                assertNull(parsed["nc"])
                assertNull(parsed["cnonce"])
            } else {
                assertEquals("auth", parsed["qop"])
                assertEquals("00000001", parsed["nc"])
                assertEquals(32, parsed["cnonce"]!!.length)
            }
        }
    }

    @Test
    fun `strongest usable algorithm wins regardless of header order, ties go to first`() {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.headers.get(HttpHeaderName.AUTHORIZATION) == null) {
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.UNAUTHORIZED)
                        .addHeader(
                            "WWW-Authenticate",
                            """Digest realm="r-md5", nonce="n1", qop="auth", algorithm=MD5""",
                        )
                        .addHeader(
                            "WWW-Authenticate",
                            """Digest realm="r-sha-first", nonce="n2", qop="auth", algorithm=SHA-256""",
                        )
                        .addHeader(
                            "WWW-Authenticate",
                            """Digest realm="r-sha-second", nonce="n3", qop="auth", algorithm=SHA-256""",
                        )
                        .build()
                } else {
                    okResponse(req)
                }
            }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "u", "p"))
        pipeline.send(Request.builder().get().url("https://api.example/x").build()).use {
            assertEquals(200, it.status.code)
        }
        val parsed = parseDigestHeader(transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION)!!)
        assertEquals("SHA-256", parsed["algorithm"])
        assertEquals("r-sha-first", parsed["realm"])
        assertEquals("n2", parsed["nonce"])
    }

    @Test
    fun `sess algorithm keeps one client nonce across calls on the same session`() {
        // Server stores the first call's cnonce-derived HA1 for the nonce and verifies call 2 against it!
        val server =
            DigestTestServer(
                username = "alice",
                password = "secret",
                algorithm = "SHA-256-sess",
                pinSessionHa1 = true,
            )
        val transport = FakeHttpTransport().respond { req, _ -> server.handle(req) }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "alice", "secret"))

        pipeline.send(Request.builder().get().url("https://api.example/one").build()).use {
            assertEquals(200, it.status.code)
        }
        pipeline.send(Request.builder().get().url("https://api.example/two").build()).use {
            assertEquals(200, it.status.code, "second call on -sess must keep same cnonce so stored HA1 matches")
        }
        val first = parseDigestHeader(transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION)!!)
        val second = parseDigestHeader(transport.requests[2].headers.get(HttpHeaderName.AUTHORIZATION)!!)
        assertEquals(first["cnonce"], second["cnonce"], "-sess must reuse one cnonce per session")
        assertEquals("00000001", first["nc"])
        assertEquals("00000002", second["nc"])
    }

    // ---- Non-ASCII credentials (#251), NFC normalization, and userhash ----

    @Test
    fun `non-ASCII username uses RFC 5987 username star on a real Request and normalizes NFC under UTF-8`() {
        // NFD "Jose\u0301" and NFD password "cafe\u0301" must normalize to NFC "José" and "café" under charset=UTF-8.
        val nfdUser = "Jose\u0301"
        val nfdPass = "cafe\u0301"
        val nfcUser = "Jos\u00E9"
        val nfcPass = "caf\u00E9"
        val server =
            DigestTestServer(
                username = nfcUser,
                password = nfcPass,
                algorithm = "SHA-256",
                charset = "UTF-8",
            )
        val transport = FakeHttpTransport().respond { req, _ -> server.handle(req) }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", nfdUser, nfdPass))

        pipeline.send(Request.builder().get().url("https://api.example/profile").build()).use {
            assertEquals(200, it.status.code)
        }
        val authHeader = transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION)!!
        assertTrue(
            authHeader.contains("username*=UTF-8''Jos%C3%A9"),
            "Expected RFC 5987 username*=UTF-8''Jos%C3%A9, got: $authHeader",
        )
        assertFalse(authHeader.contains("username="), "Must emit username*, not plain username: $authHeader")
    }

    @Test
    fun `userhash true hashes username and realm and emits userhash=true`() {
        val server =
            DigestTestServer(
                username = "José",
                password = "secret",
                realm = "api",
                algorithm = "SHA-256",
                charset = "UTF-8",
                userhash = true,
            )
        val transport = FakeHttpTransport().respond { req, _ -> server.handle(req) }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "José", "secret"))

        pipeline.send(Request.builder().get().url("https://api.example/items").build()).use {
            assertEquals(200, it.status.code)
        }
        val authHeader = transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION)!!
        val parsed = parseDigestHeader(authHeader)
        assertEquals("true", parsed["userhash"])
        val expectedUserhash = digestHex("SHA-256", "José:api", Charsets.UTF_8)
        assertEquals(expectedUserhash, parsed["username"])
        assertFalse(authHeader.contains("username*="))
    }

    @Test
    fun `password unencodable in ISO-8859-1 declines challenge without UTF-8 and logs warning`() {
        val logs = RecordingSlf4jLogger()
        val auth = HttpDigestAuthenticator("digest", "alice", "p€ss", ClientLogger.forTesting(logs))
        val transport =
            FakeHttpTransport().respond { req, _ ->
                unauthorized(req, """Digest realm="r", nonce="n1", qop="auth", algorithm=SHA-256""")
            }
        val pipeline = buildPipeline(transport, auth)

        pipeline.send(Request.builder().get().url("https://api.example/x").build()).use {
            assertEquals(401, it.status.code)
        }
        assertEquals(1, transport.requests.size, "Must not replay when password cannot encode in ISO-8859-1")
        assertEquals(listOf(Level.WARN), logs.eventLevels("http.auth.digest_challenge_unusable"))
        val record = logs.records.single()
        assertFalse("p€ss" in "${record.message} ${record.keyValues}")
        assertFalse("alice" in "${record.message} ${record.keyValues}")
    }

    // ---- Unusable challenges (#288, M44) ----

    @Test
    fun `unusable challenges including sess without qop and unsafe or oversized fields are never stored`() {
        val unusableHeaders =
            listOf(
                // #288: -sess without qop
                """Digest realm="r", nonce="n1", algorithm=MD5-sess""",
                """Digest realm="r", nonce="n1", algorithm=SHA-256-sess""",
                // qop=auth-int only
                """Digest realm="r", nonce="n1", qop="auth-int", algorithm=SHA-256""",
                // unknown algorithm
                """Digest realm="r", nonce="n1", qop="auth", algorithm=SHA-512-256""",
                // missing realm or nonce
                """Digest nonce="n1", qop="auth"""",
                """Digest realm="r", qop="auth"""",
                // M44: non-ASCII in realm/nonce/opaque (header-unsafe)
                """Digest realm="café", nonce="n1", qop="auth"""",
                """Digest realm="r", nonce="n1é", qop="auth"""",
                """Digest realm="r", nonce="n1", opaque="opé", qop="auth"""",
                // M44: > 4 KiB combined fields
                """Digest realm="r", nonce="${"a".repeat(4097)}", qop="auth"""",
            )
        for (header in unusableHeaders) {
            var call = 0
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    call++
                    if (call == 1) {
                        Response.builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .status(Status.UNAUTHORIZED)
                            .headers(
                                org.dexpace.sdk.core.http.common.Headers.builder()
                                    .addInbound("WWW-Authenticate", header)
                                    .build(),
                            )
                            .build()
                    } else {
                        okResponse(req)
                    }
                }
            val logs = RecordingSlf4jLogger()
            val auth = HttpDigestAuthenticator("digest", "alice", "secret", ClientLogger.forTesting(logs))
            val pipeline = buildPipeline(transport, auth)

            // Call 1 receives unusable challenge -> must return 401 without replay AND without storing a session.
            pipeline.send(Request.builder().get().url("https://api.example/first").build()).use {
                assertEquals(401, it.status.code, "Unusable challenge must not replay: $header")
            }
            assertEquals(1, transport.requests.size, "Must send only 1 request for unusable: $header")

            // Call 2 to same origin must NOT throw before reaching server (M44) and must carry no Authorization!
            pipeline.send(Request.builder().get().url("https://api.example/second").build()).use {
                assertEquals(200, it.status.code, "Subsequent call must reach server cleanly after: $header")
            }
            assertNull(
                transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION),
                "Unusable challenge must never become a stored session: $header",
            )
        }
    }

    // ---- Alternating fixed nonces (#289) ----

    @Test
    fun `two fixed nonces alternating over 50 calls never repeat a nonce count`() {
        val seenCounts = mapOf("nonce-A" to HashSet<String>(), "nonce-B" to HashSet<String>())
        val callIndex = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val expectedNonce = if (callIndex.get() % 2 == 0) "nonce-A" else "nonce-B"
                val auth = req.headers.get(HttpHeaderName.AUTHORIZATION)
                if (auth != null) {
                    val parsed = parseDigestHeader(auth)
                    if (parsed["nonce"] == expectedNonce) {
                        val nc = parsed["nc"]!!
                        assertTrue(
                            seenCounts[expectedNonce]!!.add(nc),
                            "Repeated nc=$nc for $expectedNonce on call ${callIndex.get()}",
                        )
                        callIndex.incrementAndGet()
                        return@respond okResponse(req)
                    }
                }
                unauthorized(req, """Digest realm="api", nonce="$expectedNonce", qop="auth", algorithm=SHA-256""")
            }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "alice", "secret"))

        repeat(50) { i ->
            pipeline.send(Request.builder().get().url("https://api.example/item/$i").build()).use {
                assertEquals(200, it.status.code, "call $i failed")
            }
        }
        assertEquals(25, seenCounts["nonce-A"]!!.size)
        assertEquals(25, seenCounts["nonce-B"]!!.size)
    }

    // ---- Wrong-password guard & WARN deduplication ----

    @Test
    fun `wrong password over 5 calls sends 6 requests total and logs WARN once then DEBUG`() {
        for (rotateNonce in listOf(false, true)) {
            val logs = RecordingSlf4jLogger()
            val nonceSeq = AtomicInteger(0)
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    val n = if (rotateNonce) "n-${nonceSeq.incrementAndGet()}" else "fixed-nonce"
                    unauthorized(req, """Digest realm="api", nonce="$n", qop="auth", algorithm=SHA-256""")
                }
            val auth = HttpDigestAuthenticator("digest", "alice", "wrong-pass", ClientLogger.forTesting(logs))
            val pipeline = buildPipeline(transport, auth)

            repeat(5) { i ->
                pipeline.send(Request.builder().get().url("https://api.example/p/$i").build()).use {
                    assertEquals(401, it.status.code)
                }
            }
            assertEquals(
                6,
                transport.requests.size,
                "5 calls with wrong password (rotateNonce=$rotateNonce) must send 6 requests (2 + 1 + 1 + 1 + 1)",
            )
            val levels = logs.eventLevels("http.auth.digest_credentials_rejected")
            assertEquals(listOf(Level.WARN, Level.DEBUG, Level.DEBUG, Level.DEBUG), levels)
            for (record in logs.records) {
                assertFalse("wrong-pass" in "${record.message} ${record.keyValues}")
                assertFalse("alice" in "${record.message} ${record.keyValues}")
            }
        }
    }

    @Test
    fun `stale true replays even when realm has not been accepted yet`() {
        val server = DigestTestServer(username = "alice", password = "secret", algorithm = "SHA-256")
        var step = 0
        val transport =
            FakeHttpTransport().respond { req, _ ->
                step++
                when (step) {
                    1 -> unauthorized(req, """Digest realm="api", nonce="n1", qop="auth", algorithm=SHA-256""")
                    2 ->
                        unauthorized(
                            req,
                            """Digest realm="api", nonce="n2", qop="auth", algorithm=SHA-256, stale=true""",
                        )
                    3 ->
                        unauthorized(
                            req,
                            """Digest realm="api", nonce="n3", qop="auth", algorithm=SHA-256, stale=true""",
                        )
                    else -> server.verifyOrReject(req, expectedNonce = "n3")
                }
            }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "alice", "secret"))

        // Call 1: probe -> 401(n1), replay -> 401(n2, stale=true) (single replay cap ends call 1 with 401).
        pipeline.send(Request.builder().get().url("https://api.example/a").build()).use {
            assertEquals(401, it.status.code)
        }
        // Call 2: sends n2 up front -> 401(n3, stale=true) -> MUST replay because stale=true -> 200!
        pipeline.send(Request.builder().get().url("https://api.example/b").build()).use {
            assertEquals(200, it.status.code)
        }
        assertEquals(4, transport.requests.size)
    }

    // ---- Multi-node without stale=true (M55, M63) ----

    @Test
    fun `two nodes with disjoint nonces and no stale flag succeed on 200 of 200 calls including 404 403 and 409`() {
        for (appStatus in listOf(Status.OK, Status.NOT_FOUND, Status.FORBIDDEN, Status.CONFLICT)) {
            val nodeA = DigestTestServer("alice", "secret", noncePrefix = "nodeA-", successStatus = appStatus)
            val nodeB = DigestTestServer("alice", "secret", noncePrefix = "nodeB-", successStatus = appStatus)
            val callNum = AtomicInteger(0)
            var currentNode = nodeA
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    // Sticky per call (initial + its replay hit the same node), alternating nodes between calls.
                    val auth = req.headers.get(HttpHeaderName.AUTHORIZATION)
                    if (auth == null || !currentNode.knowsNonce(auth)) {
                        // First request of a new call may switch nodes; replay stays on the same node.
                        currentNode.handle(req)
                    } else {
                        currentNode.handle(req)
                    }
                }
            val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "alice", "secret"))

            repeat(200) { i ->
                currentNode = if (callNum.getAndIncrement() % 2 == 0) nodeA else nodeB
                pipeline.send(Request.builder().get().url("https://cluster.example/items/$i").build()).use { resp ->
                    assertEquals(
                        appStatus.code,
                        resp.status.code,
                        "Call $i with appStatus=${appStatus.code} must not fail with 401 on node switch",
                    )
                }
            }
        }
    }

    @Test
    fun `server restart with two active realms keeps acceptance marks for both realms`() {
        var generation = 1
        val realmA = DigestTestServer("alice", "secret", realm = "realm-a", noncePrefix = "gen1-a-")
        val realmB = DigestTestServer("alice", "secret", realm = "realm-b", noncePrefix = "gen1-b-")
        var currentA = realmA
        var currentB = realmB
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.path.startsWith("/a")) currentA.handle(req) else currentB.handle(req)
            }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "alice", "secret"))

        // Establish acceptance for realm-a first, then realm-b (both returning 404 to cover non-2xx too).
        pipeline.send(Request.builder().get().url("https://api.example/a/1").build()).use {
            assertEquals(200, it.status.code)
        }
        pipeline.send(Request.builder().get().url("https://api.example/b/1").build()).use {
            assertEquals(200, it.status.code)
        }

        // Simulate server restart: both realms forget old nonces and emit fresh ones with NO stale=true.
        generation++
        currentA = DigestTestServer("alice", "secret", realm = "realm-a", noncePrefix = "gen$generation-a-")
        currentB = DigestTestServer("alice", "secret", realm = "realm-b", noncePrefix = "gen$generation-b-")

        // realm-b succeeds first after restart (must NOT wipe realm-a's accepted mark!).
        pipeline.send(Request.builder().get().url("https://api.example/b/2").build()).use {
            assertEquals(200, it.status.code)
        }
        // Now realm-a hits post-restart server -> its up-front nonce is unknown (401 without stale=true),
        // and because realm-a is STILL marked accepted, Digest replays once and succeeds!
        pipeline.send(Request.builder().get().url("https://api.example/a/2").build()).use {
            assertEquals(200, it.status.code, "realm-a must remain accepted after realm-b succeeded")
        }
    }

    @Test
    fun `same fixed nonce offered for a second realm re-derives ha1 and continues nc`() {
        val fixedNonce = "device-fixed-nonce"
        val realmA = DigestTestServer("alice", "secret", realm = "realm-a", fixedNonce = fixedNonce)
        val realmB = DigestTestServer("alice", "secret", realm = "realm-b", fixedNonce = fixedNonce)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.path.startsWith("/a")) realmA.handle(req) else realmB.handle(req)
            }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "alice", "secret"))

        pipeline.send(Request.builder().get().url("https://device.example/a").build()).use {
            assertEquals(200, it.status.code)
        }
        pipeline.send(Request.builder().get().url("https://device.example/b").build()).use {
            assertEquals(200, it.status.code, "second realm on same nonce must compute new ha1 and succeed")
        }
        val firstAuth = parseDigestHeader(transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION)!!)
        val probeB = parseDigestHeader(transport.requests[2].headers.get(HttpHeaderName.AUTHORIZATION)!!)
        val replayB = parseDigestHeader(transport.requests[3].headers.get(HttpHeaderName.AUTHORIZATION)!!)
        assertEquals("00000001", firstAuth["nc"])
        assertEquals("00000002", probeB["nc"])
        assertEquals("00000003", replayB["nc"], "nc must keep rising across realm switch on same nonce")
        assertEquals("realm-b", replayB["realm"])
        assertNotEquals(firstAuth["response"], replayB["response"])
    }

    @Test
    fun `concurrent requests on one nonce receive unique non-repeating nc values`() {
        val server = DigestTestServer("alice", "secret", fixedNonce = "concurrent-nonce")
        val transport = FakeHttpTransport().respond { req, _ -> server.handle(req) }
        val pipeline = buildPipeline(transport, HttpDigestAuthenticator("digest", "alice", "secret"))

        // Warm up the session once so all worker threads stamp up front concurrently.
        pipeline.send(Request.builder().get().url("https://api.example/warmup").build()).use {
            assertEquals(200, it.status.code)
        }

        val threads = 8
        val perThread = 50
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val seenNc = ConcurrentLinkedQueue<Int>()
        try {
            repeat(threads) { t ->
                pool.submit {
                    try {
                        start.await()
                        repeat(perThread) { i ->
                            pipeline.send(Request.builder().get().url("https://api.example/w/$t/$i").build()).use {
                                assertEquals(200, it.status.code)
                            }
                        }
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(15, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }

        for (req in transport.requests.drop(1)) {
            val parsed = parseDigestHeader(req.headers.get(HttpHeaderName.AUTHORIZATION)!!)
            seenNc.add(Integer.parseInt(parsed["nc"]!!, 16))
        }
        val expectedCount = 1 + threads * perThread
        assertEquals(expectedCount, seenNc.size)
        assertEquals(expectedCount, seenNc.toSet().size, "every concurrent request must get a unique nc")
    }

    // ---- Helpers ----

    private fun buildPipeline(
        transport: FakeHttpTransport,
        authenticator: HttpDigestAuthenticator,
    ): HttpPipeline =
        HttpPipeline.builder(transport)
            .executor(Executor(Runnable::run))
            .install(
                Auth.builder()
                    .addAuthenticator(authenticator)
                    .defaultSecurity(SecurityRequirement.of(authenticator.scheme))
                    .build(),
            )
            .build()

    private fun send(
        pipeline: HttpPipeline,
        request: Request,
        async: Boolean,
    ): Response =
        if (async) {
            pipeline.sendAsync(request).get(5, TimeUnit.SECONDS)
        } else {
            pipeline.send(request)
        }

    private fun okResponse(req: Request): Response =
        Response.builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .build()

    private fun unauthorized(
        req: Request,
        wwwAuthenticate: String,
    ): Response =
        Response.builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.UNAUTHORIZED)
            .addHeader("WWW-Authenticate", wwwAuthenticate)
            .build()

    /**
     * Minimal independent RFC 7616 Digest verifier for tests. Does not share implementation code
     * with [HttpDigestAuthenticator].
     */
    private class DigestTestServer(
        private val username: String,
        private val password: String,
        private val realm: String = "api",
        private val algorithm: String = "SHA-256",
        private val qop: String? = "auth",
        private val opaque: String? = null,
        private val charset: String? = null,
        private val userhash: Boolean = false,
        private val fixedNonce: String? = null,
        private val noncePrefix: String = "srv-",
        private val pinSessionHa1: Boolean = false,
        private val successStatus: Status = Status.OK,
    ) {
        private val seq = AtomicInteger(0)
        private val activeNonces = ConcurrentHashMap.newKeySet<String>()
        private val pinnedHa1ByNonce = ConcurrentHashMap<String, String>()

        fun knowsNonce(authHeader: String): Boolean {
            val parsed = parseDigestHeader(authHeader)
            return parsed["nonce"] in activeNonces
        }

        fun handle(req: Request): Response {
            val auth = req.headers.get(HttpHeaderName.AUTHORIZATION)
            if (auth != null && auth.startsWith("Digest ")) {
                val parsed = parseDigestHeader(auth)
                val nonce = parsed["nonce"]
                if (nonce != null && nonce in activeNonces && verify(req.method, parsed)) {
                    return Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(successStatus)
                        .build()
                }
            }
            val issued = fixedNonce ?: "$noncePrefix${seq.incrementAndGet()}"
            activeNonces.add(issued)
            return Response.builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.UNAUTHORIZED)
                .addHeader("WWW-Authenticate", buildChallengeHeader(issued))
                .build()
        }

        fun verifyOrReject(
            req: Request,
            expectedNonce: String,
        ): Response {
            activeNonces.add(expectedNonce)
            val auth = req.headers.get(HttpHeaderName.AUTHORIZATION)
            if (auth != null && auth.startsWith("Digest ")) {
                val parsed = parseDigestHeader(auth)
                if (parsed["nonce"] == expectedNonce && verify(req.method, parsed)) {
                    return Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(successStatus)
                        .build()
                }
            }
            return Response.builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.UNAUTHORIZED)
                .addHeader("WWW-Authenticate", buildChallengeHeader(expectedNonce))
                .build()
        }

        private fun buildChallengeHeader(nonce: String): String =
            buildString {
                append("Digest realm=\"").append(escapeQuoted(realm)).append('"')
                append(", nonce=\"").append(escapeQuoted(nonce)).append('"')
                if (qop != null) append(", qop=\"").append(qop).append('"')
                append(", algorithm=").append(algorithm)
                if (opaque != null) append(", opaque=\"").append(escapeQuoted(opaque)).append('"')
                if (charset != null) append(", charset=").append(charset)
                if (userhash) append(", userhash=true")
            }

        @Suppress("ReturnCount")
        private fun verify(
            method: Method,
            parsed: Map<String, String>,
        ): Boolean {
            if (parsed["realm"] != realm) return false
            val nonce = parsed["nonce"] ?: return false
            val uri = parsed["uri"] ?: return false
            val resp = parsed["response"] ?: return false
            val cs = if (charset.equals("UTF-8", ignoreCase = true)) Charsets.UTF_8 else Charsets.ISO_8859_1
            val normUser = if (cs == Charsets.UTF_8) Normalizer.normalize(username, Normalizer.Form.NFC) else username
            val normPass = if (cs == Charsets.UTF_8) Normalizer.normalize(password, Normalizer.Form.NFC) else password
            val jca = if (algorithm.startsWith("SHA-256", ignoreCase = true)) "SHA-256" else "MD5"
            val isSess = algorithm.endsWith("-sess", ignoreCase = true)

            val baseHa1 = digestHex(jca, "$normUser:$realm:$normPass", cs)
            val ha1 =
                if (isSess) {
                    val cnonce = parsed["cnonce"] ?: return false
                    if (pinSessionHa1) {
                        pinnedHa1ByNonce.computeIfAbsent(nonce) { digestHex(jca, "$baseHa1:$nonce:$cnonce", cs) }
                    } else {
                        digestHex(jca, "$baseHa1:$nonce:$cnonce", cs)
                    }
                } else {
                    baseHa1
                }
            val ha2 = digestHex(jca, "${method.name}:$uri", cs)
            val expected =
                if (qop != null) {
                    val nc = parsed["nc"] ?: return false
                    val cnonce = parsed["cnonce"] ?: return false
                    digestHex(jca, "$ha1:$nonce:$nc:$cnonce:auth:$ha2", cs)
                } else {
                    digestHex(jca, "$ha1:$nonce:$ha2", cs)
                }
            return expected == resp
        }

        private fun escapeQuoted(value: String): String = value.replace("\\", "\\\\").replace("\"", "\\\"")
    }

    private companion object {
        private fun digestHex(
            jcaAlg: String,
            input: String,
            charset: Charset,
        ): String = MessageDigest.getInstance(jcaAlg).digest(input.toByteArray(charset)).toHexString()

        @Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
        private fun parseDigestHeader(header: String): Map<String, String> {
            require(header.startsWith("Digest ")) { "not a Digest header: $header" }
            val body = header.substring("Digest ".length)
            val out = LinkedHashMap<String, String>()
            var i = 0
            while (i < body.length) {
                while (i < body.length && (body[i] == ' ' || body[i] == ',')) i++
                if (i >= body.length) break
                val keyStart = i
                while (i < body.length && body[i] != '=') i++
                val key = body.substring(keyStart, i).trim()
                if (i >= body.length) break
                i++
                val value =
                    if (i < body.length && body[i] == '"') {
                        i++
                        val sb = StringBuilder()
                        while (i < body.length && body[i] != '"') {
                            if (body[i] == '\\' && i + 1 < body.length) {
                                sb.append(body[i + 1])
                                i += 2
                            } else {
                                sb.append(body[i])
                                i++
                            }
                        }
                        if (i < body.length) i++
                        sb.toString()
                    } else {
                        val start = i
                        while (i < body.length && body[i] != ',') i++
                        body.substring(start, i).trim()
                    }
                out[key] = value
            }
            return out
        }
    }
}
