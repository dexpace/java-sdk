/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.errors.BadRequestException
import org.dexpace.sdk.core.errors.UnauthorizedException
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.slf4j.event.Level
import java.io.InputStream
import java.io.OutputStream
import java.math.BigDecimal
import java.math.BigInteger
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for [ClientCredentialsGrant] and [ClientAuthentication] covering RFC 6749 §2.3.1 encoding,
 * body credentials, scopes, extra parameters, `expires_in` edge cases, `AUTH-46` redaction,
 * `HttpBearerAuthenticator` end-to-end integration (same-origin and cross-origin `TRUST-8`), and
 * builder validation.
 */
class ClientCredentialsGrantTest {
    private val serde = SimpleJsonMapSerde()

    // ---- Builder validation & redaction ----

    @Test
    fun `builder enforces required fields, https, non-empty creds, reserved params, and lifetime bounds`() {
        // Missing required fields
        assertFailsWith<IllegalStateException> { ClientCredentialsGrant.builder().build() }
        assertFailsWith<IllegalStateException> {
            ClientCredentialsGrant.builder().tokenUrl("https://auth.example/token").build()
        }
        assertFailsWith<IllegalStateException> {
            ClientCredentialsGrant.builder().tokenUrl("https://auth.example/token").clientId("id").build()
        }
        assertFailsWith<IllegalStateException> {
            ClientCredentialsGrant.builder()
                .tokenUrl("https://auth.example/token")
                .clientId("id")
                .clientSecret("sec")
                .build()
        }

        // Plaintext HTTP refused (AUTH-46), URL path/query/userinfo not leaked in message
        val httpEx =
            assertFailsWith<IllegalArgumentException> {
                ClientCredentialsGrant.builder().tokenUrl("http://user:SECRET_PW@auth.example/token?k=SECRET_Q")
            }
        assertFalse("SECRET_PW" in (httpEx.message ?: ""))
        assertFalse("SECRET_Q" in (httpEx.message ?: ""))

        // Fragment refused
        assertFailsWith<IllegalArgumentException> {
            ClientCredentialsGrant.builder().tokenUrl("https://auth.example/token#frag")
        }

        // Empty clientId / clientSecret refused
        assertFailsWith<IllegalArgumentException> { ClientCredentialsGrant.builder().clientId("") }
        assertFailsWith<IllegalArgumentException> { ClientCredentialsGrant.builder().clientSecret("") }

        // Reserved or blank parameter names refused
        for (reserved in listOf("", "   ", "grant_type", "scope", "client_id", "client_secret")) {
            assertFailsWith<IllegalArgumentException>("Expected refusal for parameter '$reserved'") {
                ClientCredentialsGrant.builder().parameter(reserved, "x")
            }
        }

        // Non-positive or Instant-overflowing defaultLifetime refused
        assertFailsWith<IllegalArgumentException> {
            ClientCredentialsGrant.builder().defaultLifetime(Duration.ZERO)
        }
        assertFailsWith<IllegalArgumentException> {
            ClientCredentialsGrant.builder().defaultLifetime(Duration.ofSeconds(-1))
        }
        assertFailsWith<IllegalArgumentException> {
            ClientCredentialsGrant.builder()
                .tokenUrl("https://auth.example/token")
                .clientId("id")
                .clientSecret("sec")
                .serde(serde)
                .defaultLifetime(Duration.ofSeconds(Long.MAX_VALUE))
                .build()
        }
    }

    @Test
    fun `toString and newBuilder preserve config and never expose secrets`() {
        val builder =
            ClientCredentialsGrant.builder()
                .tokenUrl("https://auth.example/oauth/token?secret_q=LEAK_Q")
                .clientId("LEAK_ID")
                .clientSecret("LEAK_SECRET")
                .serde(serde)
                .clientAuthentication(ClientAuthentication.REQUEST_BODY)
                .parameter("audience", "LEAK_AUD")
                .defaultLifetime(Duration.ofMinutes(15))
        val grant = builder.build()

        for (rendered in listOf(builder.toString(), grant.toString())) {
            assertTrue("https://auth.example" in rendered, rendered)
            for (secret in listOf("LEAK_ID", "LEAK_SECRET", "LEAK_AUD", "LEAK_Q", "/oauth/token")) {
                assertFalse(secret in rendered, "Secret '$secret' leaked in: $rendered")
            }
        }

        // newBuilder preserves every setting cleanly.
        val copy = grant.newBuilder().clientAuthentication(ClientAuthentication.BASIC).build()
        assertTrue("BASIC" in copy.toString())
        assertTrue("REQUEST_BODY" in grant.toString())
    }

    // ---- Wire format: BASIC (RFC 6749 §2.3.1), REQUEST_BODY, scopes, parameters ----

    @Test
    fun `BASIC authentication form-encodes clientId and clientSecret before Base64 per RFC 6749 section 2-3-1`() {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                jsonOk(req, """{"access_token":"tok-1","token_type":"Bearer","expires_in":3600}""")
            }
        val pipeline = HttpPipeline.builder(transport).build()
        val clock = ManualClock(Instant.parse("2026-06-01T12:00:00Z"))
        val grant =
            ClientCredentialsGrant.builder()
                .tokenUrl("https://auth.example/oauth/token")
                .clientId("a:b%")
                .clientSecret("c:d% e")
                .serde(serde)
                .parameter("audience", "https://api.example")
                .clock(clock)
                .build()

        val token = grant.getToken(TokenRequest.of(listOf("read", "write")), pipeline)
        assertEquals("tok-1", token.token)
        assertEquals(Instant.parse("2026-06-01T13:00:00Z"), token.expiresAt)

        val sent = transport.requests.single()
        assertEquals("POST", sent.method.name)
        assertEquals("application/json", sent.headers.get(HttpHeaderName.ACCEPT))
        assertEquals("application/x-www-form-urlencoded", sent.body?.mediaType()?.toString())
        val expectedBasic =
            "Basic " + Base64.getEncoder().encodeToString("a%3Ab%25:c%3Ad%25+e".toByteArray(Charsets.UTF_8))
        assertEquals(expectedBasic, sent.headers.get(HttpHeaderName.AUTHORIZATION))

        val bodyText = readBodyText(sent)
        assertEquals(
            "grant_type=client_credentials&scope=read+write&audience=https%3A%2F%2Fapi.example",
            bodyText,
        )
    }

    @Test
    fun `REQUEST_BODY authentication puts client_id and client_secret in form body and omits empty scope`() {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                jsonOk(req, """{"access_token":"tok-body","token_type":"bearer","expires_in":120}""")
            }
        val pipeline = HttpPipeline.builder(transport).build()
        val grant =
            ClientCredentialsGrant.builder()
                .tokenUrl("https://auth.example/oauth/token")
                .clientId("cid")
                .clientSecret("csec")
                .serde(serde)
                .clientAuthentication(ClientAuthentication.REQUEST_BODY)
                .build()

        val token = grant.getToken(TokenRequest.of(emptyList()), pipeline)
        assertEquals("tok-body", token.token)

        val sent = transport.requests.single()
        assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION))
        val bodyText = readBodyText(sent)
        assertEquals("grant_type=client_credentials&client_id=cid&client_secret=csec", bodyText)
        assertFalse("scope=" in bodyText)
    }

    // ---- expires_in handling & clock captured before send ----

    @Test
    fun `expires_in is measured from clock before send and handles integer, digit string, absent, null, and invalid`() {
        val base = Instant.parse("2026-06-01T10:00:00Z")
        val defaultLife = Duration.ofMinutes(30)

        // Advance clock inside transport to prove startedAt was captured BEFORE send!
        run {
            val clock = ManualClock(base)
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    clock.advance(Duration.ofSeconds(15))
                    jsonOk(req, """{"access_token":"t","token_type":"Bearer","expires_in":60}""")
                }
            val logs = RecordingSlf4jLogger()
            val grant = grantWith(clock, defaultLife, logs)
            val token = grant.getToken(TokenRequest.of(emptyList()), HttpPipeline.builder(transport).build())
            assertEquals(base.plusSeconds(60), token.expiresAt, "Expiry must be measured from before send")
            assertTrue(logs.records.isEmpty())
        }

        // Valid string digits `"3599"` -> 3599s, NO WARN
        run {
            val clock = ManualClock(base)
            val logs = RecordingSlf4jLogger()
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    jsonOk(req, """{"access_token":"t","token_type":"Bearer","expires_in":"3599"}""")
                }
            val token =
                grantWith(clock, defaultLife, logs).getToken(
                    TokenRequest.of(emptyList()),
                    HttpPipeline.builder(transport).build(),
                )
            assertEquals(base.plusSeconds(3599), token.expiresAt)
            assertTrue(logs.records.isEmpty())
        }

        // Absent and null expires_in -> defaultLifetime, NO WARN
        for (body in listOf(
            """{"access_token":"t","token_type":"Bearer"}""",
            """{"access_token":"t","token_type":"Bearer","expires_in":null}""",
        )) {
            val clock = ManualClock(base)
            val logs = RecordingSlf4jLogger()
            val transport = FakeHttpTransport().respond { req, _ -> jsonOk(req, body) }
            val token =
                grantWith(clock, defaultLife, logs).getToken(
                    TokenRequest.of(emptyList()),
                    HttpPipeline.builder(transport).build(),
                )
            assertEquals(base.plus(defaultLife), token.expiresAt, "body=$body")
            assertTrue(logs.records.isEmpty(), "absent/null expires_in must not warn: $body")
        }

        // Unreadable / non-positive / fractional / overflowing expires_in -> 1 WARN (no secret/value) + defaultLifetime
        val invalidBodies =
            listOf(
                """{"access_token":"SECRET_TOK","token_type":"Bearer","expires_in":0}""",
                """{"access_token":"SECRET_TOK","token_type":"Bearer","expires_in":-10}""",
                """{"access_token":"SECRET_TOK","token_type":"Bearer","expires_in":1e30}""",
                """{"access_token":"SECRET_TOK","token_type":"Bearer","expires_in":3.5}""",
                """{"access_token":"SECRET_TOK","token_type":"Bearer","expires_in":"0"}""",
                """{"access_token":"SECRET_TOK","token_type":"Bearer","expires_in":"abc_BAD_VAL"}""",
                """{"access_token":"SECRET_TOK","token_type":"Bearer","expires_in":true}""",
                """{"access_token":"SECRET_TOK","token_type":"Bearer","expires_in":9223372036854775807}""",
            )
        for (body in invalidBodies) {
            val clock = ManualClock(base)
            val logs = RecordingSlf4jLogger()
            val transport = FakeHttpTransport().respond { req, _ -> jsonOk(req, body) }
            val token =
                grantWith(clock, defaultLife, logs).getToken(
                    TokenRequest.of(emptyList()),
                    HttpPipeline.builder(transport).build(),
                )
            assertEquals(base.plus(defaultLife), token.expiresAt, "Invalid expires_in must use defaultLifetime: $body")
            assertEquals(listOf(Level.WARN), logs.eventLevels("http.auth.token_expires_in_invalid"), body)
            val logged = "${logs.records.single().message} ${logs.records.single().keyValues}"
            assertFalse("SECRET_TOK" in logged, "Token leaked in log: $logged")
            assertFalse("abc_BAD_VAL" in logged, "Raw expires_in leaked in log: $logged")
        }
    }

    @Test
    fun `expires_in handles Double, Float, BigDecimal, and BigInteger variants safely`() {
        val base = Instant.parse("2026-06-01T10:00:00Z")
        val defaultLife = Duration.ofMinutes(30)
        val validNumericValues = listOf<Any>(3600.0, 3600.0f, BigDecimal("3600.00"), BigInteger.valueOf(3600L))
        for (num in validNumericValues) {
            val clock = ManualClock(base)
            val logs = RecordingSlf4jLogger()
            val fixedSerde = fixedMapSerde(mapOf("access_token" to "t", "token_type" to "Bearer", "expires_in" to num))
            val grant =
                ClientCredentialsGrant.builder()
                    .tokenUrl("https://auth.example/token")
                    .clientId("cid")
                    .clientSecret("csec")
                    .serde(fixedSerde)
                    .clock(clock)
                    .logger(ClientLogger.forTesting(logs))
                    .build()
            val transport = FakeHttpTransport().respond { req, _ -> jsonOk(req, "{}") }
            val token = grant.getToken(TokenRequest.of(emptyList()), HttpPipeline.builder(transport).build())
            assertEquals(base.plusSeconds(3600), token.expiresAt, "num=$num (${num::class.simpleName})")
            assertTrue(logs.records.isEmpty(), "valid numeric expires_in must not warn: $num")
        }

        val badNumericValues =
            listOf<Any>(
                Double.NaN,
                Double.POSITIVE_INFINITY,
                Float.NaN,
                BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE),
                BigDecimal("3600.5"),
            )
        for (num in badNumericValues) {
            val clock = ManualClock(base)
            val logs = RecordingSlf4jLogger()
            val fixedSerde = fixedMapSerde(mapOf("access_token" to "t", "token_type" to "Bearer", "expires_in" to num))
            val grant =
                ClientCredentialsGrant.builder()
                    .tokenUrl("https://auth.example/token")
                    .clientId("cid")
                    .clientSecret("csec")
                    .serde(fixedSerde)
                    .defaultLifetime(defaultLife)
                    .clock(clock)
                    .logger(ClientLogger.forTesting(logs))
                    .build()
            val transport = FakeHttpTransport().respond { req, _ -> jsonOk(req, "{}") }
            val token = grant.getToken(TokenRequest.of(emptyList()), HttpPipeline.builder(transport).build())
            assertEquals(base.plus(defaultLife), token.expiresAt, "bad num=$num")
            assertEquals(listOf(Level.WARN), logs.eventLevels("http.auth.token_expires_in_invalid"), "bad num=$num")
        }
    }

    // ---- Secret hygiene on malformed/wrong 2xx token responses (AUTH-46) ----

    @Test
    fun `unparseable or invalid 2xx token response never leaks token in message, cause, or suppressed`() {
        val secret = "PLANTED_ACCESS_TOKEN_9941"
        val bad2xxBodies =
            listOf(
                secret,
                """"$secret"""",
                """{"access_token":"$secret"""",
                """{"access_token":"$secret","token_type":"MAC"}""",
                """{"access_token":"$secret"}""",
                """{"access_token":"","token_type":"Bearer"}""",
                """{"token_type":"Bearer","extra":"$secret"}""",
                "",
            )
        for (body in bad2xxBodies) {
            val logs = RecordingSlf4jLogger()
            val transport = FakeHttpTransport().respond { req, _ -> jsonOk(req, body) }
            val grant = grantWith(ManualClock(), Duration.ofMinutes(10), logs)
            val ex =
                assertFailsWith<DeserializationException>("Expected DeserializationException for body=[$body]") {
                    grant.getToken(TokenRequest.of(emptyList()), HttpPipeline.builder(transport).build())
                }
            val dump = dumpThrowableTree(ex)
            assertFalse(secret in dump, "Access token leaked in exception tree for body=[$body]: $dump")
            assertNull(ex.cause, "Cause must be omitted so decoder quotes cannot leak token: body=[$body]")
            assertTrue(ex.suppressed.isEmpty(), "Suppressed must be empty: body=[$body]")
            assertTrue(logs.records.isEmpty())
        }
    }

    @Test
    fun `non-2xx token response throws mapped HttpException`() {
        val transport =
            FakeHttpTransport().respond { req, _ ->
                val errBytes = """{"error":"invalid_client"}""".toByteArray(Charsets.UTF_8)
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.UNAUTHORIZED)
                    .body(
                        ResponseBody.create(
                            Io.provider.source(errBytes),
                            CommonMediaTypes.APPLICATION_JSON,
                            errBytes.size.toLong(),
                        ),
                    )
                    .build()
            }
        val grant = grantWith(ManualClock(), Duration.ofMinutes(10), RecordingSlf4jLogger())
        val unauthEx =
            assertFailsWith<UnauthorizedException> {
                grant.getToken(TokenRequest.of(emptyList()), HttpPipeline.builder(transport).build())
            }
        assertEquals("https://auth.example/oauth/token", unauthEx.response.url)

        val badReqTransport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.BAD_REQUEST)
                    .build()
            }
        val badReqEx =
            assertFailsWith<BadRequestException> {
                grant.getToken(TokenRequest.of(emptyList()), HttpPipeline.builder(badReqTransport).build())
            }
        assertEquals("https://auth.example/oauth/token", badReqEx.response.url)
    }

    // ---- End-to-end with HttpBearerAuthenticator (same-origin, cross-origin TRUST-8, 401 refresh) ----

    @Test
    fun `unreadable or missing expires_in is replaced after defaultLifetime against 401 without WWW-Authenticate`() {
        val cases =
            listOf(
                Triple("missing", null, Duration.ofMinutes(10)),
                Triple("string-3599", "\"3599\"", Duration.ofSeconds(3599)),
                Triple("zero", "0", Duration.ofMinutes(10)),
                Triple("overflow-1e30", "1e30", Duration.ofMinutes(10)),
            )
        for ((label, expiresJson, expectedLifetime) in cases) {
            val base = Instant.parse("2026-06-01T12:00:00Z")
            val clock = ManualClock(base)
            val logs = RecordingSlf4jLogger()
            val fetches = AtomicInteger(0)
            var currentValidToken = ""
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    if (req.url.path == "/oauth/token") {
                        val n = fetches.incrementAndGet()
                        currentValidToken = "tok-$label-$n"
                        val expField = if (expiresJson != null) ""","expires_in":$expiresJson""" else ""
                        jsonOk(req, """{"access_token":"$currentValidToken","token_type":"Bearer"$expField}""")
                    } else {
                        val auth = req.headers.get(HttpHeaderName.AUTHORIZATION)
                        if (auth == "Bearer $currentValidToken") {
                            Response.builder().request(req).protocol(Protocol.HTTP_1_1).status(Status.OK).build()
                        } else {
                            // API answers expired tokens with 401 and NO WWW-Authenticate header.
                            Response.builder()
                                .request(req)
                                .protocol(Protocol.HTTP_1_1)
                                .status(Status.UNAUTHORIZED)
                                .build()
                        }
                    }
                }
            val grant =
                ClientCredentialsGrant.builder()
                    .tokenUrl("https://api.example/oauth/token")
                    .clientId("cid")
                    .clientSecret("csec")
                    .serde(serde)
                    .defaultLifetime(Duration.ofMinutes(10))
                    .clock(clock)
                    .logger(ClientLogger.forTesting(logs))
                    .build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", grant, Duration.ZERO))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            // Initial call fetches tok-1.
            pipeline.send(Request.builder().get().url("https://api.example/items").build()).use {
                assertEquals(200, it.status.code, "initial call failed for $label")
            }
            assertEquals(1, fetches.get(), "label=$label")

            // Just before expiry, cached tok-1 is reused without refetching.
            clock.advance(expectedLifetime.minusSeconds(1))
            pipeline.send(Request.builder().get().url("https://api.example/items").build()).use {
                assertEquals(200, it.status.code, "cached call failed for $label")
            }
            assertEquals(1, fetches.get(), "token must stay cached until expiry for $label")

            // Server expires tok-1 once expectedLifetime elapses; API sends 401 with NO WWW-Authenticate.
            // Because ClientCredentialsGrant assigned a bounded expiry (never unlimited), the cache
            // must replace tok-1 with tok-2 on the next call instead of getting stuck on 401.
            clock.advance(Duration.ofSeconds(2))
            currentValidToken = "tok-$label-expired"
            pipeline.send(Request.builder().get().url("https://api.example/items").build()).use {
                assertEquals(200, it.status.code, "expired token must be replaced after $expectedLifetime for $label")
            }
            assertEquals(2, fetches.get(), "expected second token fetch after lifetime for $label")
            assertEquals(
                "Bearer tok-$label-2",
                transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION),
                "label=$label",
            )
        }
    }

    @Test
    fun `malformed 2xx token response through HttpBearerAuthenticator leaks no token in exception or logs`() {
        val secret = "PLANTED_REFRESH_TOKEN_7731"
        val badBodies =
            listOf(
                secret,
                """"$secret"""",
                """{"access_token":"$secret"""",
            )
        for (body in badBodies) {
            val clock = ManualClock(Instant.parse("2026-06-01T12:00:00Z"))
            val logs = RecordingSlf4jLogger()
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    if (req.url.path == "/oauth/token") {
                        jsonOk(req, body)
                    } else {
                        Response.builder().request(req).protocol(Protocol.HTTP_1_1).status(Status.OK).build()
                    }
                }
            val grant =
                ClientCredentialsGrant.builder()
                    .tokenUrl("https://api.example/oauth/token")
                    .clientId("cid")
                    .clientSecret("csec")
                    .serde(serde)
                    .clock(clock)
                    .logger(ClientLogger.forTesting(logs))
                    .build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .clock(clock)
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", grant))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            val ex =
                assertFailsWith<DeserializationException> {
                    pipeline.send(Request.builder().get().url("https://api.example/items").build())
                }
            val dump = dumpThrowableTree(ex)
            assertFalse(secret in dump, "Token leaked in exception chain for body=[$body]: $dump")
            assertNull(ex.cause, "Cause must be omitted for body=[$body]")
            assertTrue(ex.suppressed.isEmpty(), "Suppressed must be empty for body=[$body]")
            for (record in logs.records) {
                val rendered = "${record.message} ${record.keyValues} ${record.cause?.let(::dumpThrowableTree)}"
                assertFalse(secret in rendered, "Token leaked in logs for body=[$body]: $rendered")
            }
        }
    }

    @Test
    fun `cross-origin BASIC requires addTrustedOrigin while REQUEST_BODY works without it`() {
        val clock = ManualClock(Instant.parse("2026-06-01T12:00:00Z"))
        val tokenCounter = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.host == "auth.example") {
                    val n = tokenCounter.incrementAndGet()
                    jsonOk(req, """{"access_token":"tok-$n","token_type":"Bearer","expires_in":300}""")
                } else {
                    Response.builder().request(req).protocol(Protocol.HTTP_1_1).status(Status.OK).build()
                }
            }
        val basicGrant =
            ClientCredentialsGrant.builder()
                .tokenUrl("https://auth.example/oauth/token")
                .clientId("cid")
                .clientSecret("csec")
                .serde(serde)
                .clock(clock)
                .build()

        // Cross-origin BASIC without addTrustedOrigin must fail loudly (TRUST-8) naming addTrustedOrigin.
        val untrustedPipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Auth.builder()
                        .addAuthenticator(HttpBearerAuthenticator("oauth", basicGrant))
                        .defaultSecurity(SecurityRequirement.of("oauth", "read"))
                        .build(),
                )
                .build()
        val trustFailure =
            assertFailsWith<IllegalStateException> {
                untrustedPipeline.send(Request.builder().get().url("https://api.example/items").build())
            }
        assertTrue(
            trustFailure.message?.contains("addTrustedOrigin") == true,
            "Expected TRUST-8 failure naming addTrustedOrigin, got: ${trustFailure.message}",
        )

        // REQUEST_BODY carries no secret header/query/userinfo, so cross-origin works without addTrustedOrigin!
        val bodyGrant = basicGrant.newBuilder().clientAuthentication(ClientAuthentication.REQUEST_BODY).build()
        val bodyPipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Auth.builder()
                        .addAuthenticator(HttpBearerAuthenticator("oauth", bodyGrant))
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()
        bodyPipeline.send(Request.builder().get().url("https://api.example/items").build()).use {
            assertEquals(200, it.status.code)
        }
        assertEquals(1, tokenCounter.get())
    }

    @Test
    fun `works end-to-end with HttpBearerAuthenticator across addTrustedOrigin and 401 eviction`() {
        val clock = ManualClock(Instant.parse("2026-06-01T12:00:00Z"))
        val tokenCounter = AtomicInteger(0)
        var rejectFirstApiCall = true
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.host == "auth.example") {
                    val n = tokenCounter.incrementAndGet()
                    jsonOk(req, """{"access_token":"tok-$n","token_type":"Bearer","expires_in":300}""")
                } else if (rejectFirstApiCall && req.headers.get(HttpHeaderName.AUTHORIZATION) == "Bearer tok-1") {
                    rejectFirstApiCall = false
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.UNAUTHORIZED)
                        .addHeader("WWW-Authenticate", """Bearer error="invalid_token"""")
                        .build()
                } else {
                    Response.builder().request(req).protocol(Protocol.HTTP_1_1).status(Status.OK).build()
                }
            }
        val grant =
            ClientCredentialsGrant.builder()
                .tokenUrl("https://auth.example/oauth/token")
                .clientId("cid")
                .clientSecret("csec")
                .serde(serde)
                .clock(clock)
                .build()
        val trustedPipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .addTrustedOrigin("https://auth.example")
                .install(
                    Auth.builder()
                        .addAuthenticator(HttpBearerAuthenticator("oauth", grant))
                        .defaultSecurity(SecurityRequirement.of("oauth", "read"))
                        .build(),
                )
                .build()
        trustedPipeline.send(Request.builder().get().url("https://api.example/items").build()).use {
            assertEquals(200, it.status.code)
        }
        assertEquals(2, tokenCounter.get())
        assertEquals("Bearer tok-2", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
    }

    // ---- Helpers ----

    private fun grantWith(
        clock: ManualClock,
        defaultLifetime: Duration,
        logs: RecordingSlf4jLogger,
    ): ClientCredentialsGrant =
        ClientCredentialsGrant.builder()
            .tokenUrl("https://auth.example/oauth/token")
            .clientId("cid")
            .clientSecret("csec")
            .serde(serde)
            .defaultLifetime(defaultLifetime)
            .clock(clock)
            .logger(ClientLogger.forTesting(logs))
            .build()

    private fun jsonOk(
        req: Request,
        body: String,
    ): Response {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val responseBody =
            ResponseBody.create(
                Io.provider.source(bytes),
                CommonMediaTypes.APPLICATION_JSON,
                bytes.size.toLong(),
            )
        return Response.builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .body(responseBody)
            .build()
    }

    private fun readBodyText(request: Request): String {
        val body = requireNotNull(request.body)
        val buf = Io.provider.buffer()
        body.writeTo(buf)
        return buf.readUtf8()
    }

    private fun dumpThrowableTree(root: Throwable): String =
        buildString {
            var cur: Throwable? = root
            while (cur != null) {
                append(cur.javaClass.name).append(':').append(cur.message).append('\n')
                for (sup in cur.suppressed) {
                    append("  suppressed=").append(sup.javaClass.name).append(':').append(sup.message).append('\n')
                }
                cur = cur.cause
            }
        }

    private fun fixedMapSerde(map: Map<String, Any?>): Serde =
        object : Serde {
            override val mediaType: MediaType = CommonMediaTypes.APPLICATION_JSON

            override fun <T : Any> encode(
                value: T,
                type: TypeRef<T>,
                output: OutputStream,
            ) = throw UnsupportedOperationException()

            @Suppress("UNCHECKED_CAST")
            override fun <T : Any> decode(
                input: InputStream,
                type: TypeRef<T>,
            ): T = map as T
        }

    /**
     * Minimal test [Serde] decoding flat JSON objects into `Map<String, Any?>` and deliberately
     * quoting offending input text in [DeserializationException] (just like Jackson/Gson do) so
     * tests prove [ClientCredentialsGrant] never leaks that message.
     */
    private class SimpleJsonMapSerde : Serde {
        override val mediaType: MediaType = CommonMediaTypes.APPLICATION_JSON

        override fun <T : Any> encode(
            value: T,
            type: TypeRef<T>,
            output: OutputStream,
        ) {
            throw UnsupportedOperationException("encode not used in ClientCredentialsGrantTest")
        }

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any> decode(
            input: InputStream,
            type: TypeRef<T>,
        ): T {
            val raw = input.readBytes().toString(Charsets.UTF_8).trim()
            if (!raw.startsWith("{") || !raw.endsWith("}")) {
                throw DeserializationException("Unexpected JSON input: $raw")
            }
            val inner = raw.substring(1, raw.length - 1).trim()
            val map = LinkedHashMap<String, Any?>()
            if (inner.isEmpty()) return map as T
            val entries = splitTopLevelCommas(inner)
            for (entry in entries) {
                val colon = entry.indexOf(':')
                if (colon < 0) throw DeserializationException("Missing colon in: $raw")
                val k = parseJsonString(entry.substring(0, colon).trim(), raw)
                val v = parseJsonValue(entry.substring(colon + 1).trim(), raw)
                map[k] = v
            }
            return map as T
        }

        private fun splitTopLevelCommas(s: String): List<String> {
            val out = ArrayList<String>()
            val cur = StringBuilder()
            var inQuotes = false
            for (c in s) {
                if (c == '"') inQuotes = !inQuotes
                if (c == ',' && !inQuotes) {
                    out.add(cur.toString())
                    cur.setLength(0)
                } else {
                    cur.append(c)
                }
            }
            out.add(cur.toString())
            return out
        }

        private fun parseJsonString(
            token: String,
            fullRaw: String,
        ): String {
            if (token.length < 2 || !token.startsWith("\"") || !token.endsWith("\"")) {
                throw DeserializationException("Expected JSON string in: $fullRaw")
            }
            return token.substring(1, token.length - 1)
        }

        @Suppress("ReturnCount")
        private fun parseJsonValue(
            token: String,
            fullRaw: String,
        ): Any? {
            if (token == "null") return null
            if (token == "true") return true
            if (token == "false") return false
            if (token.startsWith("\"")) return parseJsonString(token, fullRaw)
            token.toIntOrNull()?.let { return it }
            token.toLongOrNull()?.let { return it }
            runCatching { BigInteger(token) }.getOrNull()?.let { return it }
            runCatching { BigDecimal(token) }.getOrNull()?.let { return it.toDouble() }
            throw DeserializationException("Invalid JSON value '$token' in: $fullRaw")
        }
    }
}
