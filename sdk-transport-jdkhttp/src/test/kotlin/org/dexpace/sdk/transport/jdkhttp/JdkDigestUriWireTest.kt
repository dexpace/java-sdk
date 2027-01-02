/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.dexpace.sdk.core.auth.HttpDigestAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Request
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.net.http.HttpClient
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * Verifies over real HTTPS [JdkHttpTransport] wire exchanges that [HttpDigestAuthenticator] signs
 * the exact request-target the transport puts on the wire across non-ASCII paths/queries,
 * decomposed characters, single quotes in queries, dot segments (including `%2e`), and empty
 * queries (AUTH-22).
 */
class JdkDigestUriWireTest {
    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    fun `signed Digest uri matches exact JdkHttpTransport wire target across tricky URLs`() {
        val held =
            HeldCertificate.Builder()
                .addSubjectAlternativeName("localhost")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(held).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()

        val observedTargets = mutableListOf<Pair<String, String>>()
        MockWebServer().use { server ->
            server.useHttps(serverCerts.sslSocketFactory())
            server.dispatcher =
                object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        val auth = request.headers["Authorization"]
                        if (auth == null || !auth.startsWith("Digest ")) {
                            return MockResponse.Builder()
                                .code(401)
                                .addHeader(
                                    "WWW-Authenticate",
                                    """Digest realm="wire", nonce="jdk-nonce", qop="auth", algorithm=SHA-256""",
                                )
                                .build()
                        }
                        val params = parseDigestParams(auth)
                        val signedUri = params["uri"]!!
                        observedTargets.add(request.target to signedUri)
                        if (!verifySha256("GET", request.target, params, "alice", "wire", "secret")) {
                            return MockResponse.Builder().code(401).body("digest mismatch").build()
                        }
                        return MockResponse.Builder().code(200).body("ok").build()
                    }
                }
            server.start()

            val baseBuilder = HttpClient.newBuilder().sslContext(clientCerts.sslContext())
            JdkHttpTransport.builder()
                .httpVersion(JdkHttpTransport.HttpVersion.HTTP_1_1)
                .buildWith(baseBuilder)
                .use { transport ->
                    val pipeline =
                        HttpPipeline.builder(transport)
                            .install(
                                Auth.builder()
                                    .addAuthenticator(HttpDigestAuthenticator("digest", "alice", "secret"))
                                    .defaultSecurity(SecurityRequirement.of("digest"))
                                    .build(),
                            )
                            .build()

                    val base = "https://localhost:${server.port}"
                    for (suffix in TRICKY_URL_SUFFIXES) {
                        val req = Request.builder().get().url("$base$suffix").build()
                        pipeline.send(req).use { resp ->
                            assertEquals(200, resp.status.code, "Digest failed on JdkHttpTransport for suffix=$suffix")
                        }
                    }
                }
            assertEquals(TRICKY_URL_SUFFIXES.size, observedTargets.size)
            for ((wireTarget, signedUri) in observedTargets) {
                assertEquals(wireTarget, signedUri, "Wire target differed from signed uri")
            }
        }
    }

    private companion object {
        private val TRICKY_URL_SUFFIXES =
            listOf(
                "",
                "/",
                "/café",
                "/cafe\u0301",
                "/a/日本語/b",
                "/emoji/\uD83D\uDE00",
                "/items?q='hello'",
                "/items?q=café&k='v'",
                "/items?q=cafe\u0301",
                "/it's/path",
                "/a/b/../c",
                "/a/./b",
                "/a/b/..",
                "/a/%2e/b",
                "/a/%2E/b",
                "/a/%2e%2e/b",
                "/a/.%2e/b",
                "/a/%2E./b",
                "/a/foo%2ebar/b",
                "/empty-query?",
                "?a=1",
                "/a//b?x=1+2&y=a%20b",
            )

        private fun verifySha256(
            method: String,
            wireTarget: String,
            params: Map<String, String>,
            user: String,
            realm: String,
            pass: String,
        ): Boolean {
            if (params["uri"] != wireTarget) return false
            val nonce = params["nonce"]
            val nc = params["nc"]
            val cnonce = params["cnonce"]
            if (nonce == null || nc == null || cnonce == null) return false
            val ha1 = sha256("$user:$realm:$pass")
            val ha2 = sha256("$method:$wireTarget")
            val expected = sha256("$ha1:$nonce:$nc:$cnonce:auth:$ha2")
            return expected == params["response"]
        }

        private fun sha256(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.ISO_8859_1)).toHexString()

        private fun parseDigestParams(header: String): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            val regex = Regex("""(\w+)=(?:"([^"]*)"|([^,\s]+))""")
            for (m in regex.findAll(header.removePrefix("Digest "))) {
                val key = m.groupValues[1]
                val value = if (m.groups[2] != null) m.groupValues[2] else m.groupValues[3]
                out[key] = value
            }
            assertNotNull(out["uri"])
            return out
        }
    }
}
