/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.HttpSyntax
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.util.Locale
import java.util.Random
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Seeded RFC 9110 header grammar suite driving [AuthChallengeParser], [Response.challenges],
 * [MediaType], and [HttpBearerAuthenticator] 401 eviction across single- and multi-line
 * `WWW-Authenticate` responses.
 */
class HeaderGrammarTest {
    private class GeneratedChallenge(
        val challenge: AuthChallenge,
        val isToken68: Boolean,
    )

    @Test
    fun `named grammar and multi-line edge cases`() {
        // Empty element between scheme and first param stays in one challenge.
        assertEquals(
            listOf(AuthChallenge("digest", mapOf("realm" to "x"))),
            AuthChallengeParser.parse("""Digest , realm="x""""),
        )

        // Unquoted base64 padding after a param value does not produce a phantom challenge named `realm`.
        val afterBarePad = AuthChallengeParser.parse("""Digest nonce=dGVzdA==, realm="x"""")
        assertEquals(1, afterBarePad.size, "Expected 1 challenge, got: $afterBarePad")
        assertEquals("digest", afterBarePad[0].scheme)

        // Token68 starting with `/` parses cleanly.
        assertEquals(
            listOf(AuthChallenge("negotiate", mapOf("token68" to "/w8AAA=="))),
            AuthChallengeParser.parse("Negotiate /w8AAA=="),
        )

        // A single challenge split across two WWW-Authenticate field lines joins into one challenge.
        val splitChallenge =
            unauthorizedWithLines(
                """Digest realm="api"""",
                """nonce="n1", qop="auth"""",
            )
        assertEquals(
            listOf(AuthChallenge("digest", mapOf("realm" to "api", "nonce" to "n1", "qop" to "auth"))),
            splitChallenge.challenges(),
        )

        // An unclosed quote on line 1 falls back to per-line parsing so line 2 survives intact.
        val openQuoteThenValid =
            unauthorizedWithLines(
                """Basic realm="x""",
                """Bearer realm="y", error="invalid_token"""",
            )
        assertEquals(
            listOf(AuthChallenge("bearer", mapOf("realm" to "y", "error" to "invalid_token"))),
            openQuoteThenValid.challenges(),
        )
    }

    @Test
    fun `seeded RFC 9110 challenge lists round-trip across single and split field lines`() {
        val rng = Random(0x5EED_0516L)
        repeat(4_000) { iter ->
            val generated = generateChallengeList(rng)
            val lines = renderAcrossLines(rng, generated)
            val response = unauthorizedWithLines(*lines.toTypedArray())
            val parsed = response.challenges()
            assertEquals(
                generated.map { it.challenge },
                parsed,
                "Mismatch at iter=$iter lines=$lines",
            )
        }
    }

    @Test
    fun `seeded RFC 9110 grammar drives MediaType round-trip`() {
        val rng = Random(0x5EED_0517L)
        repeat(2_000) { iter ->
            var type = randomToken(rng, 1, 8)
            var subtype = randomToken(rng, 1, 8)
            if (type == "*" && subtype != "*") subtype = "*"
            val paramCount = rng.nextInt(5)
            val params = LinkedHashMap<String, String>(paramCount)
            val seen = HashSet<String>(paramCount)
            repeat(paramCount) {
                val key = randomToken(rng, 1, 6)
                if (seen.add(key.lowercase(Locale.US))) {
                    params[key] = randomQuotedParamValue(rng, allowEmpty = false)
                }
            }
            val original = MediaType.of(type, subtype, params)
            val reparsed = MediaType.parse(original.toString())
            assertEquals(original, reparsed, "MediaType mismatch at iter=$iter wire=$original")
        }
    }

    @Test
    fun `401 multi-line WWW-Authenticate evicts bearer token iff any line holds a Bearer challenge`() {
        // Named cases first: Bearer on line 2, split Bearer challenge, open quote on line 1 + Bearer on line 2,
        // and non-Bearer mentioning "Bearer" only inside a parameter value.
        val namedCases =
            listOf(
                listOf("""Basic realm="a"""", """Bearer realm="b"""") to true,
                listOf("""Basic realm="x""", """Bearer realm="y"""") to true,
                listOf("""Digest realm="a"""", """nonce="n1"""", """Bearer error="invalid_token"""") to true,
                listOf("""Bearer""", """realm="api", error="invalid_token"""") to true,
                listOf("""Basic realm="Bearer"""") to false,
                listOf("""Digest realm="x"""", """nonce="Bearer"""") to false,
                listOf("""Basic realm="x""", """Digest realm="y", nonce="z"""") to false,
            )
        for ((lines, expectEviction) in namedCases) {
            verifyBearerEviction(lines, expectEviction, async = false)
            verifyBearerEviction(lines, expectEviction, async = true)
        }

        // Seeded multi-line lists generated from the RFC 9110 grammar.
        val rng = Random(0x5EED_0518L)
        var withBearer = 0
        var withoutBearer = 0
        repeat(120) { iter ->
            val includeBearer = iter % 2 == 0
            val generated = generateChallengeList(rng, forceBearer = includeBearer)
            val lines = renderAcrossLines(rng, generated)
            val expectEviction = generated.any { it.challenge.scheme == "bearer" }
            if (expectEviction) withBearer++ else withoutBearer++
            verifyBearerEviction(lines, expectEviction, async = iter % 3 == 0)
        }
        assertTrue(withBearer > 0 && withoutBearer > 0)
    }

    private fun verifyBearerEviction(
        lines: List<String>,
        expectEviction: Boolean,
        async: Boolean,
    ) {
        val fetches = AtomicInteger(0)
        val credential = TokenCredential { _, _ -> BearerToken("tok-${fetches.incrementAndGet()}", null) }
        val authenticator = HttpBearerAuthenticator("oauth", credential)
        var first = true
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (first) {
                    first = false
                    val hb = Headers.builder()
                    for (line in lines) {
                        hb.add(HttpHeaderName.WWW_AUTHENTICATE, line)
                    }
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.UNAUTHORIZED)
                        .headers(hb.build())
                        .build()
                } else {
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .build()
                }
            }
        val challengedEvents = mutableListOf<org.dexpace.sdk.core.http.pipeline.events.AuthChallenged>()
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(java.util.concurrent.Executor(Runnable::run))
                .addEventSink(
                    object : org.dexpace.sdk.core.http.pipeline.events.EventSink {
                        override fun observes(
                            definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<*>,
                        ): Boolean = definition == org.dexpace.sdk.core.http.pipeline.events.CoreEvents.AUTH_CHALLENGED

                        override fun <T : Any> accept(
                            definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<T>,
                            payload: T,
                            callId: Long,
                        ) {
                            if (payload is org.dexpace.sdk.core.http.pipeline.events.AuthChallenged) {
                                challengedEvents.add(payload)
                            }
                        }
                    },
                )
                .install(
                    Auth.builder()
                        .addAuthenticator(authenticator)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()
        val req = Request.builder().get().url("https://api.example/resource").build()
        val resp =
            if (async) {
                pipeline.sendAsync(req).get(5, TimeUnit.SECONDS)
            } else {
                pipeline.send(req)
            }
        resp.use {
            assertEquals(1, challengedEvents.size, "Expected one AuthChallenged event for lines=$lines")
            assertEquals(expectEviction, challengedEvents.single().isReplayed)
            if (lines == listOf("""Basic realm="x""", """Digest realm="y", nonce="z"""")) {
                assertEquals("digest", challengedEvents.single().scheme)
            }
            if (expectEviction) {
                assertEquals(200, it.status.code, "Expected eviction & replay for lines=$lines")
                assertEquals(2, fetches.get(), "Expected fresh token fetch for lines=$lines")
                assertEquals(
                    "Bearer tok-2",
                    transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION),
                )
            } else {
                assertEquals(401, it.status.code, "Expected no eviction for lines=$lines")
                assertEquals(1, fetches.get(), "Expected no second fetch for lines=$lines")
            }
        }
    }

    private fun generateChallengeList(
        rng: Random,
        forceBearer: Boolean? = null,
    ): List<GeneratedChallenge> {
        val count = 1 + rng.nextInt(4)
        val out = ArrayList<GeneratedChallenge>(count)
        val bearerIdx = if (forceBearer == true) rng.nextInt(count) else -1
        for (i in 0 until count) {
            val scheme =
                when {
                    i == bearerIdx -> randomCase(rng, "Bearer")
                    forceBearer == false -> randomNonBearerScheme(rng)
                    rng.nextInt(5) == 0 -> randomCase(rng, "Bearer")
                    else -> randomNonBearerScheme(rng)
                }
            val kind = rng.nextInt(3)
            val generated =
                when (kind) {
                    0 -> GeneratedChallenge(AuthChallenge(scheme.lowercase(Locale.US), emptyMap()), isToken68 = false)
                    1 ->
                        GeneratedChallenge(
                            AuthChallenge(scheme.lowercase(Locale.US), mapOf("token68" to randomToken68(rng))),
                            isToken68 = true,
                        )
                    else -> {
                        val paramCount = 1 + rng.nextInt(4)
                        val map = LinkedHashMap<String, String>(paramCount)
                        repeat(paramCount) {
                            val name = randomToken(rng, 1, 8).lowercase(Locale.US)
                            val value =
                                if (rng.nextBoolean()) {
                                    randomToken(rng, 1, 10)
                                } else {
                                    randomQuotedParamValue(rng, allowEmpty = true)
                                }
                            map[name] = value
                        }
                        GeneratedChallenge(AuthChallenge(scheme.lowercase(Locale.US), map), isToken68 = false)
                    }
                }
            out.add(generated)
        }
        return out
    }

    private fun renderAcrossLines(
        rng: Random,
        challenges: List<GeneratedChallenge>,
    ): List<String> {
        // Build segments (challenge fragments and commas) so a single challenge with multiple params
        // can also be split across multiple WWW-Authenticate header lines.
        val segments = ArrayList<String>()
        for ((idx, item) in challenges.withIndex()) {
            val challenge = item.challenge
            val scheme = randomCase(rng, challenge.scheme)
            val params = challenge.parameters
            when {
                params.isEmpty() -> {
                    val trailing = if (rng.nextInt(4) == 0 && idx < challenges.lastIndex) "," else ""
                    segments.add(scheme + trailing)
                }
                item.isToken68 -> {
                    segments.add("$scheme${randomOws(rng, min = 1)}${params["token68"]}")
                }
                else -> {
                    val entries = params.entries.toList()
                    val emptyBeforeFirst = rng.nextInt(4) == 0
                    val firstRendered = renderParam(rng, entries[0].key, entries[0].value)
                    if (emptyBeforeFirst) {
                        val commas = ",".repeat(1 + rng.nextInt(2))
                        segments.add("$scheme${randomOws(rng, 0)}$commas${randomOws(rng, 0)}$firstRendered")
                    } else {
                        segments.add("$scheme${randomOws(rng, min = 1)}$firstRendered")
                    }
                    for (p in 1 until entries.size) {
                        val emptyMiddle = if (rng.nextInt(4) == 0) ",${randomOws(rng, 0)}" else ""
                        segments.add(emptyMiddle + renderParam(rng, entries[p].key, entries[p].value))
                    }
                }
            }
        }
        // Randomly partition segments across 1..segments.size header lines.
        val lines = ArrayList<String>()
        val current = StringBuilder()
        for ((i, seg) in segments.withIndex()) {
            if (i > 0 && rng.nextInt(3) == 0) {
                lines.add(current.toString())
                current.setLength(0)
            } else if (current.isNotEmpty()) {
                val extraCommas = if (rng.nextInt(5) == 0) "," else ""
                current.append(randomOws(rng, 0)).append(',').append(extraCommas).append(randomOws(rng, 0))
            }
            current.append(seg)
        }
        if (current.isNotEmpty()) {
            lines.add(current.toString())
        }
        return lines
    }

    private fun renderParam(
        rng: Random,
        key: String,
        value: String,
    ): String {
        val casedKey = randomCase(rng, key)
        val renderedValue =
            if (HttpSyntax.isToken(value) && rng.nextBoolean()) {
                value
            } else {
                HttpSyntax.quote(value)
            }
        return "$casedKey${randomOws(rng, 0)}=${randomOws(rng, 0)}$renderedValue"
    }

    private fun randomNonBearerScheme(rng: Random): String {
        val presets = arrayOf("Basic", "Digest", "Negotiate", "HOBA", "Mutual", "SCRAM-SHA-256")
        var candidate = if (rng.nextBoolean()) presets[rng.nextInt(presets.size)] else randomToken(rng, 2, 10)
        while (candidate.equals("bearer", ignoreCase = true)) {
            candidate = randomToken(rng, 2, 10)
        }
        return randomCase(rng, candidate)
    }

    private fun randomToken(
        rng: Random,
        minLen: Int,
        maxLen: Int,
    ): String {
        val len = minLen + rng.nextInt(maxLen - minLen + 1)
        return buildString(len) {
            repeat(len) { append(TOKEN_CHARS[rng.nextInt(TOKEN_CHARS.length)]) }
        }
    }

    private fun randomToken68(rng: Random): String {
        val len = 1 + rng.nextInt(16)
        val pad = rng.nextInt(4)
        return buildString(len + pad) {
            // Ensure leading `/` is exercised frequently.
            if (rng.nextInt(3) == 0) {
                append('/')
                repeat(len - 1) { append(TOKEN68_CHARS[rng.nextInt(TOKEN68_CHARS.length)]) }
            } else {
                repeat(len) { append(TOKEN68_CHARS[rng.nextInt(TOKEN68_CHARS.length)]) }
            }
            repeat(pad) { append('=') }
        }
    }

    private fun randomQuotedParamValue(
        rng: Random,
        allowEmpty: Boolean,
    ): String {
        val min = if (allowEmpty) 0 else 1
        val len = min + rng.nextInt(14)
        return buildString(len) {
            repeat(len) { append(QUOTED_VALUE_CHARS[rng.nextInt(QUOTED_VALUE_CHARS.length)]) }
        }
    }

    private fun randomOws(
        rng: Random,
        min: Int,
    ): String {
        val len = min + rng.nextInt(3)
        return buildString(len) {
            repeat(len) { append(if (rng.nextInt(4) == 0) '\t' else ' ') }
        }
    }

    private fun randomCase(
        rng: Random,
        s: String,
    ): String =
        buildString(s.length) {
            for (c in s) {
                append(if (rng.nextBoolean()) c.uppercaseChar() else c.lowercaseChar())
            }
        }

    private fun unauthorizedWithLines(vararg lines: String): Response {
        val hb = Headers.builder()
        for (line in lines) {
            hb.add(HttpHeaderName.WWW_AUTHENTICATE, line)
        }
        return Response.builder()
            .request(Request.builder().get().url("https://api.example/resource").build())
            .protocol(Protocol.HTTP_1_1)
            .status(Status.UNAUTHORIZED)
            .headers(hb.build())
            .build()
    }

    private companion object {
        private val TOKEN_CHARS: String =
            buildString {
                for (c in 'a'..'z') append(c)
                for (c in 'A'..'Z') append(c)
                for (c in '0'..'9') append(c)
                append("!#$%&'*+-.^_`|~")
            }

        private val TOKEN68_CHARS: String =
            buildString {
                for (c in 'a'..'z') append(c)
                for (c in 'A'..'Z') append(c)
                for (c in '0'..'9') append(c)
                append("-._~+/")
            }

        private val QUOTED_VALUE_CHARS: String =
            buildString {
                append('\t')
                for (code in 0x20..0x7E) append(code.toChar())
                repeat(6) { append(",=\"\\; \t") }
            }
    }
}
