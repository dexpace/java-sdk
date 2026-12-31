/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import com.sun.management.ThreadMXBean
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlResolver
import org.dexpace.sdk.core.internal.UrlSyntax
import org.dexpace.sdk.core.pagination.LinkHeaderPaginationStrategy
import org.dexpace.sdk.core.pagination.PageResult
import org.dexpace.sdk.core.pagination.PaginationStrategy
import org.dexpace.sdk.core.pagination.Paginator
import org.dexpace.sdk.core.pagination.RequestRebuilder
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.core.testing.RecordingTracer
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.lang.management.ManagementFactory
import java.net.MalformedURLException
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Derived boundary-guard sweep covering authority/userinfo/path separation across [UrlSyntax],
 * [OutboundSecretFilter], [Paginator], [Origin], and [UrlRedactor] (TRUST-3, TRUST-9, PAGE-37,
 * TRANSPORT-38, OBS-16, XCUT-19), plus deferred query-strip allocation checks.
 */
class UrlBoundaryGuardSweepTest {
    private val defaultCanSendTransport = HttpTransport { req, _ -> okResponse(req) }

    private fun tryUrl(
        protocol: String,
        host: String,
        port: Int,
        file: String,
    ): URL? = runCatching { URL(protocol, host, port, file) }.getOrNull()

    private fun emptyAuthorityCandidates(): List<Pair<String, URL>> =
        buildList {
            add("empty-auth + non-slash path" to URL("http", "", -1, "relative/steal?api_key=K1&keep=1#frag"))
            add(
                "empty-auth + cred path" to
                    URL("http", "", -1, "user:SECRET_PW@evil.example/steal?api_key=K1&keep=1#frag"),
            )
            add("empty-auth + slash path" to URL("http", "", -1, "/steal?api_key=K1&keep=1#frag"))
            add("empty-auth + double-slash path" to URL("http", "", -1, "//evil.example/steal?api_key=K1&keep=1#frag"))
            add("x@ + slash path" to URL("http://x@/steal?api_key=K1&keep=1#frag"))
            add("x@ + double-slash path" to URL("http://x@//evil.example/steal?api_key=K1&keep=1#frag"))
            add("x@ + query only" to URL("http://x@?api_key=K1&keep=1#frag"))
            tryUrl("http", "x@", -1, "relative/steal?api_key=K1&keep=1#frag")?.let {
                add("x@ + non-slash path" to it)
            }
            tryUrl("http", "x@", -1, "user:SECRET_PW@evil.example/steal?api_key=K1&keep=1#frag")?.let {
                add("x@ + cred path" to it)
            }
        }

    @Test
    fun `UrlSyntax stripUserinfo never promotes path text into an authority across boundary combinations`() {
        for ((label, url) in emptyAuthorityCandidates()) {
            val stripped = UrlSyntax.stripUserinfo(url)
            assertEquals("", stripped.authority, "$label: authority must stay empty, was $stripped")
            assertEquals("", stripped.host, "$label: host must stay empty, was $stripped")
            assertTrue(UrlSyntax.hasNoAuthority(stripped), "$label: hasNoAuthority must be true")
            assertFalse(defaultCanSendTransport.canSend(stripped), "$label: canSend must reject")
            assertEquals(url.path, stripped.path, "$label: path must stay intact")
            assertEquals(url.query, stripped.query, "$label: query must stay intact")
            assertEquals(url.ref, stripped.ref, "$label: ref must stay intact")
        }

        val twoAt = URL("http://a@b@host.example:8080/p?k=1#frag")
        val strippedTwoAt = UrlSyntax.stripUserinfo(twoAt)
        assertEquals("http://host.example:8080/p?k=1#frag", strippedTwoAt.toExternalForm())
        assertEquals("host.example", strippedTwoAt.host)
        assertFalse(UrlSyntax.hasNoAuthority(strippedTwoAt))

        tryUrl("http", "x@good.example", -1, "@evil.example/steal?k=1#frag")?.let { nonSlashWithAuth ->
            assertFailsWith<MalformedURLException>("fused authority+path must throw on stripUserinfo") {
                UrlSyntax.stripUserinfo(nonSlashWithAuth)
            }
        }
    }

    private fun fusedAuthorityPathCandidates(): List<Pair<String, URL>> =
        buildList {
            add("auth + @evil path" to URL("http", "good.example", -1, "@evil.example/steal?api_key=K1&keep=1#frag"))
            add("auth + .evil path" to URL("http", "good.example", -1, ".evil.example/steal?api_key=K1&keep=1#frag"))
            add(
                "auth + :SECRET_PW@evil path" to
                    URL("http", "good.example", -1, ":SECRET_PW@evil.example/steal?api_key=K1&keep=1#frag"),
            )
            add("auth + relative path" to URL("http", "good.example", -1, "relative/steal?api_key=K1&keep=1#frag"))
            tryUrl("http", "x@good.example", -1, "@evil.example/steal?api_key=K1&keep=1#frag")?.let {
                add("userinfo@auth + @evil path" to it)
            }
            tryUrl("http", "user:pass@[bad", -1, "relative?api_key=K1&keep=1#frag")?.let {
                add("userinfo@[bad + relative path" to it)
            }
        }

    @Test
    fun `fused authority and non-slash path is rejected across UrlSyntax, Origin, RequestRebuilder, and UrlRedactor`() {
        val goodRoot = URL("http://good.example/v1")
        val trustedPipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> okResponse(req) })
                .addTrustedOrigin("http://good.example")
                .build()
        val call =
            Call(
                id = 1L,
                options = RequestOptions.EMPTY,
                clock = Clock.SYSTEM,
                trustRoot = goodRoot,
                plan = trustedPipeline.plan,
            )

        for ((label, fusedUrl) in fusedAuthorityPathCandidates()) {
            assertFailsWith<MalformedURLException>("$label: stripUserinfo must reject fused authority+path") {
                UrlSyntax.stripUserinfo(fusedUrl)
            }
            assertFalse(defaultCanSendTransport.canSend(fusedUrl), "$label: default canSend must reject fused URL")
            assertFailsWith<IllegalArgumentException>("$label: requireValidAuthorityAndPath must reject fused URL") {
                UrlSyntax.requireValidAuthorityAndPath(fusedUrl)
            }
            assertFalse(Origin.hasValidOrigin(fusedUrl), "$label: hasValidOrigin must be false")
            assertNull(Origin.of(fusedUrl), "$label: Origin.of must be null")
            assertFalse(Origin.isSameOriginOrIdentity(fusedUrl, goodRoot), "$label: must not match trustRoot")
            assertFalse(Origin.isSameOriginOrIdentity(goodRoot, fusedUrl), "$label: trustRoot must not match fused")
            assertFalse(Origin.isSameOriginOrIdentity(fusedUrl, fusedUrl), "$label: must not trust itself")
            assertFalse(Origin.isTrusted(call, fusedUrl), "$label: call must not trust fused URL")
            assertEquals(UrlRedactor.MALFORMED, Origin.redactedTargetOrigin(fusedUrl), "$label: targetOrigin")

            assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(fusedUrl), "$label: UrlRedactor.redact")
            assertFailsWith<MalformedURLException>("$label: RequestRebuilder.setQueryParam must reject fused URL") {
                RequestRebuilder.setQueryParam(fusedUrl, "page", "2")
            }
        }

        // Malformed authority throws consistently whether path has a leading slash or not.
        tryUrl("http", "user:pass@[bad", -1, "/relative")?.let { slashMalformed ->
            assertFailsWith<MalformedURLException>("malformed authority with leading slash must throw") {
                UrlSyntax.stripUserinfo(slashMalformed)
            }
        }
    }

    @Test
    fun `fused authority and non-slash path is stripped by OutboundSecretFilter and ends Paginator`() {
        val goodRoot = URL("http://good.example/v1")
        val initial =
            Request.builder()
                .get()
                .url(goodRoot)
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer SEED_TOKEN")
                .build()

        for ((label, fusedUrl) in fusedAuthorityPathCandidates()) {
            val events = mutableListOf<SecretStripped>()
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .addTrustedOrigin("http://good.example")
                    .addSecretQueryParameter("api_key")
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        req.newBuilder()
                            .rewrittenUrl(fusedUrl)
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                            .build()
                    }
                    .addEventSink(secretStrippedSink(events))
                    .build()
            pipeline.send(Request.builder().get().url(goodRoot).build()).close()

            val sent = transport.requests.single()
            assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION), "$label: Authorization must strip")
            assertEquals("", sent.url.authority, "$label: authority must be dropped, was ${sent.url}")
            assertEquals("", sent.url.host, "$label: host must be dropped, was ${sent.url}")
            assertTrue(UrlSyntax.hasNoAuthority(sent.url), "$label: hasNoAuthority must be true")
            assertFalse(defaultCanSendTransport.canSend(sent.url), "$label: canSend must reject")
            assertEquals("keep=1", sent.url.query, "$label: secret query must strip")
            assertEquals("frag", sent.url.ref, "$label: fragment must stay intact")
            assertEquals(UrlRedactor.MALFORMED, events.single().targetOrigin, "$label: event targetOrigin")

            assertPaginatorStopsAtPageOne(label, initial, fusedUrl)
        }
    }

    private fun assertPaginatorStopsAtPageOne(
        label: String,
        initial: Request,
        nextUrl: URL,
    ) {
        val pipelineSeen = mutableListOf<Request>()
        val paginatorPipeline =
            HttpPipeline.builder(
                HttpTransport { req, _ ->
                    pipelineSeen.add(req)
                    okResponse(req)
                },
            ).build()
        val items = Paginator(paginatorPipeline, initial, singleNextTargetStrategy(nextUrl)).items().toList()
        assertEquals(listOf("page-1"), items, "$label: pipeline paginator must stop at page 1")
        assertEquals(1, pipelineSeen.size, "$label: transport must not receive page 2")

        val senderSeen = mutableListOf<Request>()
        val bareSender =
            Sender { req, _ ->
                senderSeen.add(req)
                okResponse(req)
            }
        val senderItems = Paginator(bareSender, initial, singleNextTargetStrategy(nextUrl)).items().toList()
        assertEquals(listOf("page-1"), senderItems, "$label: bare Sender paginator must stop at page 1")
        assertEquals(1, senderSeen.size, "$label: bare Sender must not receive page 2")
    }

    @Test
    fun `RequestRebuilder setQueryParam never promotes empty or userinfo-only authority paths into hosts`() {
        val emptyAuth = URL("http", "", -1, "evil.example/steal?page=1#frag")
        val rebuiltEmpty = RequestRebuilder.setQueryParam(emptyAuth, "page", "2")
        assertEquals("", rebuiltEmpty.authority)
        assertEquals("", rebuiltEmpty.host)
        assertTrue(UrlSyntax.hasNoAuthority(rebuiltEmpty))
        assertEquals("evil.example/steal", rebuiltEmpty.path)
        assertEquals("page=2", rebuiltEmpty.query)
        assertEquals("frag", rebuiltEmpty.ref)

        val userinfoOnlySlash = URL("http://x@/p?page=1")
        val rebuiltUserinfoSlash = RequestRebuilder.setQueryParam(userinfoOnlySlash, "page", "2")
        assertEquals("x@", rebuiltUserinfoSlash.authority)
        assertEquals("", rebuiltUserinfoSlash.host)
        assertEquals("/p", rebuiltUserinfoSlash.path)
        assertEquals("page=2", rebuiltUserinfoSlash.query)

        tryUrl("http", "x@", -1, "evil.example/steal?page=1")?.let { userinfoNonSlash ->
            assertFailsWith<MalformedURLException>("x@ with non-slash path must not promote path into host") {
                RequestRebuilder.setQueryParam(userinfoNonSlash, "page", "2")
            }
        }
    }

    @Test
    fun `OutboundSecretFilter strips secrets without promoting empty-authority or non-slash paths into hosts`() {
        for ((label, url) in emptyAuthorityCandidates()) {
            val events = mutableListOf<SecretStripped>()
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .addSecretQueryParameter("api_key")
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        req.newBuilder()
                            .rewrittenUrl(url)
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                            .build()
                    }
                    .addEventSink(secretStrippedSink(events))
                    .build()

            pipeline.send(Request.builder().method(Method.GET).url("https://seed.example/start").build()).close()

            val sent = transport.requests.single()
            assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION), "$label: Authorization must strip")
            assertEquals("", sent.url.authority, "$label: authority must stay empty, was ${sent.url}")
            assertEquals("", sent.url.host, "$label: host must stay empty, was ${sent.url}")
            assertTrue(UrlSyntax.hasNoAuthority(sent.url), "$label: hasNoAuthority must be true")
            assertFalse(defaultCanSendTransport.canSend(sent.url), "$label: canSend must reject")
            assertEquals(url.path, sent.url.path, "$label: path must stay intact")
            assertEquals("keep=1", sent.url.query, "$label: secret query must strip while keeping non-secret")
            assertEquals("frag", sent.url.ref, "$label: fragment must stay intact")
            assertEquals(UrlRedactor.MALFORMED, events.single().targetOrigin, "$label: targetOrigin must be malformed")
        }

        // Two-'@' authority keeps host while stripping userinfo and secret query.
        val twoAtTransport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val twoAtPipeline =
            HttpPipeline.builder(twoAtTransport)
                .addSecretQueryParameter("api_key")
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().url(URL("http://a@b@evil.example/p?api_key=K1&keep=1#frag")).build()
                }
                .build()
        twoAtPipeline.send(Request.builder().get().url("https://seed.example/").build()).close()
        assertEquals("http://evil.example/p?keep=1#frag", twoAtTransport.requests.single().url.toExternalForm())

        // Fused authority+path without headers/query still drops its authority to an unaddressable
        // URL without emitting SecretStripped.
        val fusedOnlyUrl = URL("http", "good.example", -1, ":SECRET_PW@evil.example/steal")
        val fusedEvents = mutableListOf<SecretStripped>()
        val fusedOnlyTransport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val fusedOnlyPipeline =
            HttpPipeline.builder(fusedOnlyTransport)
                .onRequest(Position.ATTEMPT) { req, _ -> req.newBuilder().url(fusedOnlyUrl).build() }
                .addEventSink(secretStrippedSink(fusedEvents))
                .build()
        fusedOnlyPipeline.send(Request.builder().get().url("http://good.example/").build()).close()
        val sentFusedOnly = fusedOnlyTransport.requests.single().url
        assertEquals("", sentFusedOnly.authority)
        assertEquals("", sentFusedOnly.host)
        assertTrue(UrlSyntax.hasNoAuthority(sentFusedOnly))
        assertTrue(fusedEvents.isEmpty(), "malformed-only neutralization must not emit SecretStripped")
    }

    @Test
    fun `Paginator ends stream on empty-remaining-authority targets and never promotes path into host`() {
        for ((label, nextUrl) in emptyAuthorityCandidates()) {
            val pipelineSeen = mutableListOf<Request>()
            val transport =
                HttpTransport { req, _ ->
                    pipelineSeen.add(req)
                    okResponse(req)
                }
            val pipeline = HttpPipeline.builder(transport).build()
            val strategy = singleNextTargetStrategy(nextUrl)
            val initial =
                Request.builder()
                    .get()
                    .url("https://seed.example/p1")
                    .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer SEED_TOKEN")
                    .build()

            val items = Paginator(pipeline, initial, strategy).items().toList()
            assertEquals(listOf("page-1"), items, "$label: pipeline paginator must stop before page 2")
            assertEquals(1, pipelineSeen.size, "$label: transport must not receive page 2")

            // Even over a bare lambda Sender, page 2 never promotes path into host and drops built-in secrets.
            val lambdaSeen = mutableListOf<Request>()
            val lambdaSender =
                Sender { req, _ ->
                    lambdaSeen.add(req)
                    okResponse(req)
                }
            Paginator(lambdaSender, initial, singleNextTargetStrategy(nextUrl)).items().toList()
            if (lambdaSeen.size > 1) {
                val page2 = lambdaSeen[1]
                assertNull(page2.headers.get(HttpHeaderName.AUTHORIZATION), "$label: lambda page 2 must drop auth")
                assertEquals("", page2.url.authority, "$label: lambda page 2 authority must stay empty")
                assertTrue(UrlSyntax.hasNoAuthority(page2.url), "$label: lambda page 2 hasNoAuthority must be true")
            }
        }
    }

    @Test
    fun `Paginator strips two-at userinfo and built-in secrets while following to the host`() {
        val twoAtSeen = mutableListOf<Request>()
        val twoAtPipeline =
            HttpPipeline.builder(
                HttpTransport { req, _ ->
                    twoAtSeen.add(req)
                    okResponse(req)
                },
            ).build()
        val initial =
            Request.builder()
                .get()
                .url("https://seed.example/p1")
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer SEED_TOKEN")
                .build()
        val twoAtItems =
            Paginator(twoAtPipeline, initial, singleNextTargetStrategy(URL("http://a@b@other.example/p2")))
                .items()
                .toList()
        assertEquals(listOf("page-1", "page-2"), twoAtItems)
        assertEquals("http://other.example/p2", twoAtSeen[1].url.toExternalForm())
        assertNull(twoAtSeen[1].headers.get(HttpHeaderName.AUTHORIZATION))
    }

    @Test
    fun `UrlRedactor masks or rejects unparseable URLs carrying credentials without breaking valid spellings`() {
        val malformedCases =
            listOf(
                "https://user:p/w@evil.example/x",
                "http://user:p/w@evil.example/x?token=SECRET_Q",
                "HTTPS://user:p/w@evil.example/x",
                "//user:p/w@evil.example/x",
                "https://user:SECRET_PASS",
                "http://user:SECRET_PASS/path",
                "https://user:SECRET_PASS?api_key=SECRET_Q",
                "https://[::1]:SECRET_PASS/x",
                "https://[user:SECRET_PASS]/x",
                "//user:SECRET_PASS",
                "wss://user:SECRET_PASS",
                "wss://user:p/w@evil.example/x",
            )
        for (raw in malformedCases) {
            val redacted = UrlRedactor.redact(raw)
            assertEquals(UrlRedactor.MALFORMED, redacted, "expected malformed sentinel for $raw")
            assertFalse(redacted.contains("SECRET_PASS"), "leaked password for $raw: $redacted")
            assertFalse(redacted.contains("SECRET_Q"), "leaked query for $raw: $redacted")
            assertFalse(redacted.contains("user:p"), "leaked slash-password for $raw: $redacted")
        }

        val customCases =
            listOf(
                "custom:/user:SECRET_PASS@evil.example/x",
                "custom:/user:SECRET_PASS@evil.example/x?token=SECRET_Q",
                "custom:user:SECRET_PASS@evil.example/x",
            )
        for (raw in customCases) {
            val redacted = UrlRedactor.redact(raw)
            assertFalse(redacted.contains("SECRET_PASS"), "leaked password for $raw: $redacted")
            assertFalse(redacted.contains("SECRET_Q"), "leaked query for $raw: $redacted")
            assertFalse(redacted.contains("user:"), "leaked username for $raw: $redacted")
        }

        assertEquals("ftp:/path", UrlRedactor.redact("ftp:/path"))
        assertEquals("ftp:/path", UrlRedactor.redact(URL("ftp:/path")))
        assertEquals("file:/tmp/a", UrlRedactor.redact("file:/tmp/a"))
        assertEquals("file:/tmp/a", UrlRedactor.redact(URL("file:/tmp/a")))
        assertEquals("custom:/path", UrlRedactor.redact("custom:/path"))
        assertEquals("custom:/path?***", UrlRedactor.redact("custom:/path?token=SECRET"))
        assertEquals("wss://h.example/users/@me", UrlRedactor.redact("wss://h.example/users/@me"))
        assertEquals(
            "https://[::1]:8443/p?api-version=1",
            UrlRedactor.redact("https://[::1]:8443/p?api-version=1"),
        )
        assertEquals(
            UrlRedactor.MALFORMED,
            Origin.redactedTargetOrigin(URL("http", "", -1, "user:SECRET_PW@evil.example/steal")),
        )
        assertEquals(UrlRedactor.MALFORMED, Origin.redactedTargetOrigin(URL("http://x@/p")))
    }

    @Test
    fun `UrlRedactor rejects authority-less non-http URLs with at-sign in path and single leading backslash`() {
        val authorityLessCredUrls =
            listOf(
                "ftp:user:SECRET@host/p",
                "ftp:/user:SECRET@host/p",
                "file:/user:SECRET@host/p",
                "jar:http://user:SECRET@host/a.jar!/b",
            )
        for (raw in authorityLessCredUrls) {
            val redactedUrl = UrlRedactor.redact(URL(raw))
            assertEquals(UrlRedactor.MALFORMED, redactedUrl, "redact(URL) must reject $raw")
            assertFalse(redactedUrl.contains("SECRET"), "redact(URL) leaked secret for $raw: $redactedUrl")

            val redactedValue = UrlRedactor.redact(raw)
            assertEquals(UrlRedactor.MALFORMED, redactedValue, "redact must reject $raw")
            assertFalse(redactedValue.contains("SECRET"), "redact leaked secret for $raw: $redactedValue")
        }

        val singleBackslashValues =
            listOf(
                "\\user:SECRET@host/p",
                "\\user:SECRET@host/p?token=SECRET_Q",
                " \\user:SECRET@host/p",
                "\\user:SECRET",
            )
        for (raw in singleBackslashValues) {
            val redacted = UrlRedactor.redact(raw)
            assertEquals(UrlRedactor.MALFORMED, redacted, "redact must reject single leading backslash: $raw")
            assertFalse(redacted.contains("SECRET"), "leaked secret for $raw: $redacted")
        }

        // Benign authority-less non-HTTP paths remain intact.
        assertEquals("ftp:/path", UrlRedactor.redact(URL("ftp:/path")))
        assertEquals("ftp:/path", UrlRedactor.redact("ftp:/path"))
        assertEquals("file:/tmp/a", UrlRedactor.redact(URL("file:/tmp/a")))
        assertEquals("file:/tmp/a", UrlRedactor.redact("file:/tmp/a"))
    }

    @Test
    fun `UrlSyntax boundary predicates and UrlRedactor normalizeAllowedSet enforce shared invariants`() {
        val fused = URL("http", "good.example", -1, "@evil.example/steal")
        val noAuth = URL("http", "", -1, "relative/path")
        val validSlash = URL("http", "good.example", -1, "/ok")
        val validEmpty = URL("http", "good.example", -1, "")

        assertTrue(UrlSyntax.hasFusedAuthorityPath(fused))
        assertTrue(UrlSyntax.hasMalformedAuthorityOrPath(fused))
        assertFalse(UrlSyntax.hasFusedAuthorityPath(noAuth))
        assertTrue(UrlSyntax.hasMalformedAuthorityOrPath(noAuth))
        assertFalse(UrlSyntax.hasFusedAuthorityPath(validSlash))
        assertFalse(UrlSyntax.hasMalformedAuthorityOrPath(validSlash))
        assertFalse(UrlSyntax.hasFusedAuthorityPath(validEmpty))
        assertFalse(UrlSyntax.hasMalformedAuthorityOrPath(validEmpty))

        assertEquals(1, UrlSyntax.indexOfChar("a=b=c", '=', 1, 4))
        assertEquals(3, UrlSyntax.indexOfChar("a=b=c", '=', 2, 4))
        assertEquals(-1, UrlSyntax.indexOfChar("a=b=c", '=', 2, 3))
        assertTrue(UrlSyntax.allAsciiDigits("12345"))
        assertTrue(UrlSyntax.allAsciiDigits("ab12cd", 2, 4))
        assertTrue(UrlSyntax.allAsciiDigits("abc", 3, 3))
        assertFalse(UrlSyntax.allAsciiDigits("12a4"))

        assertSame(UrlRedactor.DEFAULT_ALLOWED, UrlRedactor.normalizeAllowedSet(UrlRedactor.DEFAULT_ALLOWED))
        assertSame(UrlRedactor.DEFAULT_ALLOWED, UrlRedactor.normalizeAllowedSet(setOf("API-VERSION")))
        assertEquals(setOf("foo", "bar"), UrlRedactor.normalizeAllowedSet(setOf("Foo", "BAR")))
    }

    @Test
    fun `UrlRedactor pre-normalized overloads do not copy or iterate supplied query parameter sets`() {
        val noIterateAllowed = IterationTrackingSet(setOf("api-version", "api_key"))
        val noIterateSecret = IterationTrackingSet(setOf("api_key"))

        val url = URL("https://u:pw@api.example/v1?Api-Version=2026-01&API_KEY=SECRET&other=VAL#tok=FRAG")
        val redactedUrl = UrlRedactor.redactPreNormalized(url, noIterateAllowed, noIterateSecret)
        assertEquals(
            "https://***:***@api.example/v1?Api-Version=2026-01&API_KEY=***&other=***#tok=***",
            redactedUrl,
        )
        assertFalse(noIterateAllowed.iterated.get(), "redactPreNormalized must not iterate allowed set")
        assertFalse(noIterateSecret.iterated.get(), "redactPreNormalized must not iterate secret set")

        val redactedHeader =
            UrlRedactor.redactPreNormalized(
                "//u:pw@api.example/next?api-version=1&api_key=SECRET",
                noIterateAllowed,
                noIterateSecret,
            )
        assertEquals("//***:***@api.example/next?api-version=1&api_key=***", redactedHeader)
        assertFalse(noIterateAllowed.iterated.get(), "redactPreNormalized must not iterate allowed set")
        assertFalse(noIterateSecret.iterated.get(), "redactPreNormalized must not iterate secret set")
    }

    private class IterationTrackingSet(
        private val delegate: Set<String>,
    ) : AbstractSet<String>() {
        val iterated: AtomicBoolean = AtomicBoolean(false)

        override val size: Int get() = delegate.size

        override fun contains(element: String): Boolean = element in delegate

        override fun iterator(): Iterator<String> {
            iterated.set(true)
            return delegate.iterator()
        }
    }

    @Test
    fun `OutboundSecretFilter defers segment and rebuild allocation when untrusted query has no matching secret`() {
        val threads = ManagementFactory.getThreadMXBean() as? ThreadMXBean
        assumeTrue(
            threads != null && threads.isThreadAllocatedMemorySupported && threads.isThreadAllocatedMemoryEnabled,
            "this runtime cannot count per-thread allocations",
        )
        val counter = checkNotNull(threads)
        val self = Thread.currentThread().id

        val longValue = "v".repeat(LONG_QUERY_VALUE_LEN)
        val url = URL("https://evil.example/path?a=$longValue&b=$longValue&c=$longValue;d=$longValue")
        val request = Request.builder().method(Method.GET).url(url).build()
        val secretHeaders = CallPlan.defaultSecretHeaders
        val secretQueryParams = setOf("api_key", "access_token")

        repeat(ALLOC_WARMUP_CALLS) {
            assertSame(
                request,
                OutboundSecretFilter.stripUntrusted(request, Call.NONE, secretHeaders, secretQueryParams),
            )
        }
        counter.getThreadAllocatedBytes(self)
        val before = counter.getThreadAllocatedBytes(self)
        repeat(ALLOC_MEASURED_CALLS) {
            assertSame(
                request,
                OutboundSecretFilter.stripUntrusted(request, Call.NONE, secretHeaders, secretQueryParams),
            )
        }
        val allocated = counter.getThreadAllocatedBytes(self) - before
        val bytesPerCall = allocated / ALLOC_MEASURED_CALLS

        // Copying full segments or building a KeptSegment list over 4 x 2048-char values allocates
        // > 16 KiB/call; scanning parameter names only stays well under 2 KiB/call.
        assertTrue(
            bytesPerCall < MAX_NO_MATCH_BYTES_PER_CALL,
            "no-match stripUntrusted allocated $bytesPerCall B/call " +
                "($allocated B total over $ALLOC_MEASURED_CALLS calls)",
        )
    }

    private fun authorityDelimiterCandidates(): List<Pair<String, URL>> =
        buildList {
            tryUrl("http", "good.example?api_key=TOP_SECRET", -1, "/p?api_key=K1&keep=1#frag")?.let {
                add("authority query delimiter" to it)
            }
            tryUrl("http", "good.example#tok=TOP_SECRET", -1, "/p?api_key=K1&keep=1#frag")?.let {
                add("authority fragment delimiter" to it)
            }
            tryUrl("http", "good.example/evil", -1, "/p?api_key=K1&keep=1#frag")?.let {
                add("authority slash delimiter" to it)
            }
            tryUrl("http", "good.example\\evil", -1, "/p?api_key=K1&keep=1#frag")?.let {
                add("authority backslash host delimiter" to it)
            }
            runCatching { URL("http://localhost:8080\\@good.example/steal?api_key=K1&keep=1#frag") }.getOrNull()?.let {
                add("authority backslash before at-sign" to it)
            }
        }

    @Test
    fun `authority-embedded delimiters are rejected across UrlSyntax, Origin, Redactor, and canSend`() {
        val goodRoot = URL("http://good.example/v1")
        val trustedPipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> okResponse(req) })
                .addTrustedOrigin("http://good.example")
                .build()
        val call =
            Call(
                id = 1L,
                options = RequestOptions.EMPTY,
                clock = Clock.SYSTEM,
                trustRoot = goodRoot,
                plan = trustedPipeline.plan,
            )

        val candidates = authorityDelimiterCandidates()
        assertTrue(candidates.isNotEmpty(), "expected authority delimiter URLs on this JDK")
        for ((label, url) in candidates) {
            assertTrue(UrlSyntax.hasAuthorityDelimiter(url.authority), "$label: hasAuthorityDelimiter must be true")
            assertTrue(UrlSyntax.hasMalformedAuthorityOrPath(url), "$label: hasMalformedAuthorityOrPath must be true")
            assertFalse(defaultCanSendTransport.canSend(url), "$label: default canSend must reject")
            val reqErr =
                assertFailsWith<IllegalArgumentException>("$label: requireValidAuthorityAndPath must reject") {
                    UrlSyntax.requireValidAuthorityAndPath(url)
                }
            assertTrue(reqErr.message.orEmpty().contains(UrlRedactor.MALFORMED), "$label: ${reqErr.message}")
            assertFalse(reqErr.message.orEmpty().contains("TOP_SECRET"), "$label: leaked secret in ${reqErr.message}")

            assertFailsWith<MalformedURLException>("$label: stripUserinfo must reject") {
                UrlSyntax.stripUserinfo(url)
            }
            val fallback =
                UrlSyntax.rebuildUrl(
                    url = url,
                    authority = url.authority,
                    atIndex = UrlSyntax.userinfoEndIndex(url.authority),
                    query = url.query,
                    fallbackOnMalformed = true,
                )
            assertEquals("", fallback.authority, "$label: fallback rebuildUrl must drop authority")
            assertTrue(UrlSyntax.hasNoAuthority(fallback), "$label: fallback must report hasNoAuthority")

            assertFalse(Origin.hasValidOrigin(url), "$label: hasValidOrigin must be false")
            assertNull(Origin.of(url), "$label: Origin.of must be null")
            assertFalse(Origin.isSameOriginOrIdentity(url, goodRoot), "$label: must not match trustRoot")
            assertFalse(Origin.isSameOriginOrIdentity(goodRoot, url), "$label: trustRoot must not match delimiter URL")
            assertFalse(Origin.isSameOriginOrIdentity(url, url), "$label: must not trust itself")
            assertFalse(Origin.isTrusted(call, url), "$label: call must not trust delimiter URL")
            assertEquals(UrlRedactor.MALFORMED, Origin.redactedTargetOrigin(url), "$label: targetOrigin")

            assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(url), "$label: UrlRedactor.redact")
            assertFailsWith<MalformedURLException>("$label: RequestRebuilder.setQueryParam must reject") {
                RequestRebuilder.setQueryParam(url, "page", "2")
            }
        }
        assertEquals(
            UrlRedactor.MALFORMED,
            UrlRedactor.redact("http://localhost:8080\\@good.example/steal?api_key=TOP_SECRET"),
        )
    }

    @Test
    fun `authority-embedded delimiters are neutralized by OutboundSecretFilter and end Paginator`() {
        val goodRoot = URL("http://good.example/v1")
        val initial =
            Request.builder()
                .get()
                .url(goodRoot)
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer SEED_TOKEN")
                .build()

        for ((label, delimiterUrl) in authorityDelimiterCandidates()) {
            val events = mutableListOf<SecretStripped>()
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .addTrustedOrigin("http://good.example")
                    .addSecretQueryParameter("api_key")
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        req.newBuilder()
                            .rewrittenUrl(delimiterUrl)
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                            .build()
                    }
                    .addEventSink(secretStrippedSink(events))
                    .build()
            pipeline.send(Request.builder().get().url(goodRoot).build()).close()

            val sent = transport.requests.single()
            assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION), "$label: Authorization must strip")
            assertEquals("", sent.url.authority, "$label: authority must be dropped")
            assertTrue(UrlSyntax.hasNoAuthority(sent.url), "$label: hasNoAuthority must be true")
            assertEquals("keep=1", sent.url.query, "$label: secret query must strip")
            assertEquals(UrlRedactor.MALFORMED, events.single().targetOrigin, "$label: event targetOrigin")

            assertPaginatorStopsAtPageOne(label, initial, delimiterUrl)
        }

        // Delimiter URL without secrets drops authority without emitting SecretStripped.
        val cleanDelimiterUrl = URL("http", "good.example?x=1", -1, "/p")
        val noSecretEvents = mutableListOf<SecretStripped>()
        val noSecretTransport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        HttpPipeline.builder(noSecretTransport)
            .onRequest(Position.ATTEMPT) { req, _ -> req.newBuilder().rewrittenUrl(cleanDelimiterUrl).build() }
            .addEventSink(secretStrippedSink(noSecretEvents))
            .build()
            .send(Request.builder().get().url(goodRoot).build())
            .close()
        assertTrue(UrlSyntax.hasNoAuthority(noSecretTransport.requests.single().url))
        assertTrue(noSecretEvents.isEmpty(), "delimiter-only neutralization must not emit SecretStripped")
    }

    @Test
    fun `side-call hop 0 neutralizes malformed boundaries without secrets and rejects when carrying secrets`() {
        val goodRoot = URL("https://good.example/v1")
        val noSecretMalformedUrls =
            buildList {
                add("fused path" to URL("http", "good.example", -1, "@evil.example/steal"))
                add(
                    "fused path with non-URI query space" to
                        URL("http", "good.example", -1, "@evil.example/steal?q=a b"),
                )
                tryUrl("http", "good.example?x=1", -1, "/steal")?.let { add("authority query delimiter" to it) }
                tryUrl("http", "good.example#frag", -1, "/steal")?.let { add("authority fragment delimiter" to it) }
                tryUrl("http", "good.example\\evil", -1, "/steal")?.let { add("authority backslash delimiter" to it) }
            }

        for ((label, badUrl) in noSecretMalformedUrls) {
            val sideEvents = mutableListOf<SecretStripped>()
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .onRequest(Position.CALL) { req, call ->
                        call.detachedSideSender.send(Request.builder().get().rewrittenUrl(badUrl).build()).close()
                        req
                    }
                    .addEventSink(secretStrippedSink(sideEvents))
                    .build()
            pipeline.send(Request.builder().get().url(goodRoot).build()).close()

            val sideSent = transport.requests.first()
            assertEquals("", sideSent.url.authority, "$label: side-call hop 0 must drop malformed authority")
            assertEquals("", sideSent.url.host, "$label: side-call hop 0 must drop host")
            assertTrue(UrlSyntax.hasNoAuthority(sideSent.url), "$label: side-call hop 0 must report hasNoAuthority")
            assertFalse(defaultCanSendTransport.canSend(sideSent.url), "$label: canSend must reject neutralized URL")
            assertTrue(sideEvents.isEmpty(), "$label: malformed-only side-call must not emit SecretStripped")
        }

        // Side-call hop 0 carrying secrets to fused or delimiter URL still rejects with redacted sentinel.
        assertSideCallRejectsSecretMalformedUrl(
            goodRoot,
            URL("http", "good.example", -1, ":SECRET_PW@evil.example/steal?api_key=TOP_SECRET"),
        )
        assertSideCallRejectsSecretMalformedUrl(
            goodRoot,
            URL("http://localhost:8080\\@good.example/steal?api_key=TOP_SECRET"),
        )
    }

    private fun assertSideCallRejectsSecretMalformedUrl(
        goodRoot: URL,
        badUrl: URL,
    ) {
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretQueryParameter("api_key")
                .onRequest(Position.CALL) { req, call ->
                    val sideReq =
                        Request.builder()
                            .get()
                            .rewrittenUrl(badUrl)
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                            .build()
                    val err =
                        assertFailsWith<IllegalStateException> {
                            call.detachedSideSender.send(sideReq).close()
                        }
                    val msg = err.message.orEmpty()
                    assertTrue(msg.contains(UrlRedactor.MALFORMED), "expected malformed sentinel: $msg")
                    assertFalse(msg.contains("SECRET_PW"), "leaked password: $msg")
                    assertFalse(msg.contains("TOP_SECRET"), "leaked token: $msg")
                    req
                }
                .build()
        pipeline.send(Request.builder().get().url(goodRoot).build()).close()
    }

    @Test
    fun `invalid bracketed and colon-bearing authorities are rejected in UrlSyntax, Origin, and UrlRedactor`() {
        val invalidAuthorities =
            listOf(
                "[user:SECRET_PW]",
                "[::1:SECRET_IPV6]",
                "[::1%25eth0:SECRET_PASS]",
                "[bad",
                "[]",
                "[::1]extra",
                "user:SECRET_PASS",
                "[::1]:SECRET_PASS",
            )
        for (auth in invalidAuthorities) {
            assertTrue(UrlSyntax.hasInvalidAuthorityColon(auth, 0, auth.length), "expected invalid: $auth")
            val raw = "https://$auth/x?token=SECRET_Q"
            val redactedValue = UrlRedactor.redact(raw)
            assertEquals(UrlRedactor.MALFORMED, redactedValue, "redact must reject $raw")
            assertFalse(redactedValue.contains("SECRET"), "redact leaked secret for $raw: $redactedValue")

            runCatching { URL(raw) }.getOrNull()?.let { parsed ->
                assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(parsed), "redact(URL) must reject $raw")
                assertFalse(Origin.hasValidOrigin(parsed), "hasValidOrigin must reject $raw")
                assertNull(Origin.of(parsed), "Origin.of must reject $raw")
                assertEquals(
                    UrlRedactor.MALFORMED,
                    Origin.redactedTargetOrigin(parsed),
                    "redactedTargetOrigin must reject $raw",
                )
            }
        }

        // Strict RFC 3986 port syntax rejects signed ports, while parsed-URL redaction permits +port.
        assertTrue(UrlSyntax.hasInvalidAuthorityColon("api.example:+443", 0, "api.example:+443".length))
        assertFalse(
            UrlSyntax.hasInvalidAuthorityColon(
                "api.example:+443",
                0,
                "api.example:+443".length,
                allowLeadingPlus = true,
            ),
        )
        assertTrue(
            UrlSyntax.hasInvalidAuthorityColon(
                "api.example:+",
                0,
                "api.example:+".length,
                allowLeadingPlus = true,
            ),
        )

        val validAuthorities =
            listOf("[::1]", "[::1]:8443", "[::1]:", "[fe80::1%25eth0]:8443", "api.example:8443", "api.example:")
        for (auth in validAuthorities) {
            assertFalse(UrlSyntax.hasInvalidAuthorityColon(auth, 0, auth.length), "expected valid: $auth")
        }
    }

    @Test
    fun `UrlResolver refuses relative resolution on malformed bases and never promotes empty-authority paths`() {
        val malformedBases =
            buildList {
                add("empty authority relative" to URL("http", "", -1, "evil.example/steal"))
                add("no authority slash" to URL("http:/evil.example/steal"))
                add("fused at-sign path" to URL("http", "good.example", -1, "@evil.example/steal"))
                add("fused relative path" to URL("http", "good.example", -1, "relative/steal"))
                tryUrl("http", "good.example?x=1", -1, "/p")?.let { add("authority query delimiter" to it) }
                tryUrl("http", "good.example#frag", -1, "/p")?.let { add("authority fragment delimiter" to it) }
                runCatching { URL("http://localhost:8080\\@good.example/p") }.getOrNull()?.let {
                    add("authority backslash delimiter" to it)
                }
            }
        val relativeRefs = listOf("/next", "next", "?page=2", "#frag")
        for ((label, base) in malformedBases) {
            for (ref in relativeRefs) {
                assertNull(UrlResolver.resolveReference(base, ref), "$label + '$ref' must return null")
                assertIs<UrlResolver.LinkResolution.Unresolvable>(
                    UrlResolver.resolveHttpTarget(base, ref),
                    "$label + '$ref' must be Unresolvable",
                )
            }
        }

        // Empty-authority non-HTTP base keeps authority empty instead of promoting path text into a host.
        val ftpBase = URL("ftp", "", -1, "dir/a")
        val ftpResolved = assertNotNull(UrlResolver.resolveReference(ftpBase, "evil.example/b"))
        assertEquals("", ftpResolved.authority)
        assertEquals("", ftpResolved.host)
        assertEquals("dir/evil.example/b", ftpResolved.path)

        // Empty-authority network-path references keep empty authority and never promote `//h/p` into host `h`.
        val validBase = URL("https://api.example/v1")
        for (emptyAuthRef in listOf("///h/p", "////h/p")) {
            val resolved = assertNotNull(UrlResolver.resolveReference(validBase, emptyAuthRef))
            assertEquals("", resolved.authority, "$emptyAuthRef must keep empty authority")
            assertEquals("", resolved.host, "$emptyAuthRef must keep empty host")
            assertTrue(UrlSyntax.hasNoAuthority(resolved), "$emptyAuthRef must satisfy hasNoAuthority")
            assertIs<UrlResolver.LinkResolution.Unresolvable>(
                UrlResolver.resolveHttpTarget(validBase, emptyAuthRef),
                "$emptyAuthRef must be Unresolvable",
            )
        }

        // Redirect and LinkHeaderPaginationStrategy refuse relative links against a malformed base URL.
        for ((label, base) in malformedBases) {
            val redirectTransport =
                FakeHttpTransport().enqueueSync { req, _ ->
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.fromCode(302))
                        .addHeader("Location", "?page=2")
                        .build()
                }
            val redirectPipeline = HttpPipeline.builder(redirectTransport).build()
            redirectPipeline.send(Request.builder().get().rewrittenUrl(base).build()).use { resp ->
                assertEquals(302, resp.status.code, "$label: Redirect must not follow relative Location")
            }
            assertEquals(1, redirectTransport.requestCount, "$label: Redirect must issue only 1 request")

            val pageTransport =
                FakeHttpTransport().enqueueSync { req, _ ->
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .addHeader("Link", "<?page=2>; rel=\"next\"")
                        .build()
                }
            val pagePipeline = HttpPipeline.builder(pageTransport).build()
            val strategy = LinkHeaderPaginationStrategy<String>(itemsExtractor = { listOf("page-1") })
            val pageReq = Request.builder().get().rewrittenUrl(base).build()
            val items = Paginator(pagePipeline, pageReq, strategy).items().toList()
            assertEquals(listOf("page-1"), items, "$label: Paginator must stop at page 1")
            assertEquals(1, pageTransport.requestCount, "$label: Paginator must issue only 1 request")
        }
    }

    @Test
    fun `UrlRedactor preserves empty-authority non-http syntax on rebuild and short-circuits malformed URLs early`() {
        assertEquals("ftp:/p?token=***", UrlRedactor.redact(URL("ftp", "", -1, "/p?token=SECRET")))
        assertEquals("file:/tmp/a?token=***", UrlRedactor.redact(URL("file", "", -1, "/tmp/a?token=SECRET")))

        // Early short-circuit on malformed URLs must not normalize/iterate allowedQueryParams even
        // when the URL carries a non-empty query string.
        val fusedWithQuery = URL("http", "good.example", -1, "@evil.example/steal?token=SECRET")
        val trackedAllowed = IterationTrackingSet(setOf("api-version"))
        assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(fusedWithQuery, trackedAllowed))
        assertFalse(trackedAllowed.iterated.get(), "malformed URL short-circuit must not iterate allowedQueryParams")

        // FakeHttpTransport reports its configured execution mode via isNonBlocking().
        assertFalse(FakeHttpTransport(nonBlocking = false).isNonBlocking())
        assertTrue(FakeHttpTransport(nonBlocking = true).isNonBlocking())
    }

    @Test
    fun `UrlSyntax hasAuthorityDelimiter rejects delimiters, whitespace, and controls on strings and slices`() {
        val rejected = listOf("a?b", "a#b", "a/b", "a\\b", "a b", "a\tb", "a\nb", "a\rb", "a\u0000b", "a\u007fb")
        for (sample in rejected) {
            assertTrue(UrlSyntax.hasAuthorityDelimiter(sample), "expected true for ${sample.map { it.code }}")
            assertTrue(UrlSyntax.hasAuthorityDelimiter("xx${sample}yy", 2, 2 + sample.length), "slice must match")
        }
        assertFalse(UrlSyntax.hasAuthorityDelimiter(null))
        assertFalse(UrlSyntax.hasAuthorityDelimiter(""))
        assertFalse(UrlSyntax.hasAuthorityDelimiter("good.example:443"))
        assertFalse(UrlSyntax.hasAuthorityDelimiter("[::1]:8443"))
        assertFalse(UrlSyntax.hasAuthorityDelimiter("?good.example:443 ", 1, 17))
        assertFalse(UrlSyntax.hasAuthorityDelimiter("a?b", 1, 1))
    }

    @Test
    fun `authority whitespace and control characters are rejected across UrlSyntax, Redactor, Logging, and Redirect`() {
        val spaceValue = "https:// /user:TOP_SECRET@evil.example/steal"
        val tabWss = "wss://\t/user:TOP_SECRET@evil.example/steal"
        val delWss = "wss://\u007f/user:TOP_SECRET@evil.example/steal"
        val nulWss = "wss://\u0000/user:TOP_SECRET@evil.example/steal"
        for (raw in listOf(spaceValue, tabWss, delWss, nulWss)) {
            assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(raw), "redact must reject $raw")
        }

        runCatching { URL(spaceValue) }.getOrNull()?.let { spaceUrl ->
            assertTrue(UrlSyntax.hasAuthorityDelimiter(spaceUrl.authority))
            assertTrue(UrlSyntax.hasMalformedAuthorityOrPath(spaceUrl))
            assertFalse(defaultCanSendTransport.canSend(spaceUrl))
            assertFalse(Origin.hasValidOrigin(spaceUrl))
            assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(spaceUrl))
            assertFailsWith<MalformedURLException> { UrlSyntax.stripUserinfo(spaceUrl) }
            val err = assertFailsWith<IllegalArgumentException> { UrlSyntax.requireValidAuthorityAndPath(spaceUrl) }
            assertFalse(err.message.orEmpty().contains("TOP_SECRET"), "leaked secret: ${err.message}")
        }

        // Location headers carrying authority whitespace/control characters must be redacted in Logging and Redirect.
        for (location in listOf(spaceValue, tabWss)) {
            val loggingFake = RecordingSlf4jLogger()
            val redirectFake = RecordingSlf4jLogger()
            val transport =
                FakeHttpTransport().enqueueSync { req, _ ->
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.fromCode(302))
                        .addHeader("Location", location)
                        .build()
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Redirect.builder().logger(ClientLogger.forTesting(redirectFake)).build())
                    .install(
                        Logging.builder()
                            .level(HttpLogLevel.HEADERS)
                            .logger(ClientLogger.forTesting(loggingFake))
                            .build(),
                    )
                    .build()
            pipeline.send(Request.builder().get().url("https://api.example/start").build()).use { resp ->
                assertEquals(302, resp.status.code)
            }
            assertEquals(1, transport.requestCount)
            val allLogs =
                (loggingFake.records + redirectFake.records).joinToString("\n") { "${it.message} ${it.keyValues}" }
            assertFalse(allLogs.contains("TOP_SECRET"), "logs leaked TOP_SECRET for $location:\n$allLogs")
            assertTrue(allLogs.contains(UrlRedactor.MALFORMED), "expected malformed sentinel in logs:\n$allLogs")
        }
    }

    @Test
    fun `strict RFC 3986 IPv6, RFC 6874 zone ID, stray brackets, and userinfo brackets are enforced`() {
        val invalidHosts =
            listOf(
                "[deadbeef]",
                "[:]",
                "[:::]",
                "[1::2::3]",
                "[dead:beef]",
                "[:%TOP_SECRET]",
                "[::1%TOP_SECRET]",
                "[::1%25foo bar]",
                "[::1%]",
                "[::1%25]",
                "[::1%25a[b]",
                "[::1%25eth0:SECRET_PASS]",
                "[1:2:3:4:5:6:7:8::]",
                "[::ffff:256.0.0.1]",
                "[::ffff:01.0.0.1]",
                "[v1.fe80::a+en1]",
                "foo[bar]:443",
                "foo]bar",
                "[::1%a@b]",
            )
        for (host in invalidHosts) {
            val at = UrlSyntax.userinfoEndIndex(host)
            assertTrue(UrlSyntax.hasInvalidAuthorityColon(host, at + 1, host.length), "expected invalid host: $host")
            val redacted = UrlRedactor.redact("https://$host/steal")
            assertEquals(UrlRedactor.MALFORMED, redacted, "redact must reject $host")
        }

        // Userinfo brackets are forbidden by RFC 3986 §3.2.1; 4-arg URL auto-bracketing yields trailing ']'.
        for (spec in listOf("https://user[1]@api.example/p", "https://[user]@api.example/p")) {
            assertFailsWith<IllegalArgumentException> { Origin.parseTrustedOrigin(spec) }
            runCatching { URL(spec) }.getOrNull()?.let { assertFalse(Origin.hasValidOrigin(it), "reject $spec") }
        }
        tryUrl("http", "user:TOP_SECRET@good.example", 8080, "/p")?.let { autoBracketed ->
            assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(autoBracketed))
            assertFalse(Origin.hasValidOrigin(autoBracketed))
            assertEquals(UrlRedactor.MALFORMED, Origin.redactedTargetOrigin(autoBracketed))
        }

        val validIpv6 =
            listOf(
                "[::]",
                "[::1]",
                "[2001:db8::1]",
                "[::ffff:127.0.0.1]",
                "[fe80::1%25eth0]",
                "[fe80::1%25en0%201]:8443",
                "[2001:0db8:0000:0000:0000:ff00:0042:8329]",
                "[1:2:3:4:5:6:7::]",
            )
        for (host in validIpv6) {
            assertFalse(UrlSyntax.hasInvalidAuthorityColon(host, 0, host.length), "expected valid IPv6: $host")
        }
    }

    @Test
    fun `TracingStage attempt span omits server address and port for malformed and credential-shaped URLs`() {
        val badUrls =
            buildList {
                add(URL("https://[::1%TOP_SECRET]/steal"))
                add(URL("https://[::1%25eth0:TOP_SECRET]/steal"))
                tryUrl("http", "user:TOP_SECRET", 8080, "/p")?.let { add(it) }
                tryUrl("http", "user:TOP_SECRET@good.example", 8080, "/p")?.let { add(it) }
                runCatching { URL("https:// /user:TOP_SECRET@evil.example/steal") }.getOrNull()?.let { add(it) }
            }
        for (badUrl in badUrls) {
            val tracer = RecordingTracer()
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Tracing.create(tracer))
                    .build()
            pipeline.send(Request.builder().get().rewrittenUrl(badUrl).build()).close()

            val attemptSpan = tracer.spans[1]
            assertEquals(UrlRedactor.MALFORMED, attemptSpan.initialAttributes["url.full"], "$badUrl")
            assertNull(attemptSpan.initialAttributes["server.address"], "must omit server.address for $badUrl")
            assertNull(attemptSpan.initialAttributes["server.port"], "must omit server.port for $badUrl")
            val serialized = attemptSpan.initialAttributes.toString()
            assertFalse(serialized.contains("TOP_SECRET"), "span leaked TOP_SECRET for $badUrl: $serialized")
        }

        // Valid URLs still populate server.address and server.port normally.
        val validTracer = RecordingTracer()
        val validPipeline =
            HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                .install(Tracing.create(validTracer))
                .build()
        validPipeline.send(Request.builder().get().url("https://api.example:8443/v1").build()).close()
        validPipeline.send(Request.builder().get().url("https://[::1]:8443/v1").build()).close()

        assertEquals("api.example", validTracer.spans[1].initialAttributes["server.address"])
        assertEquals(8443, validTracer.spans[1].initialAttributes["server.port"])
        assertEquals("::1", validTracer.spans[3].initialAttributes["server.address"])
        assertEquals(8443, validTracer.spans[3].initialAttributes["server.port"])
    }

    @Test
    fun `UrlRedactor rethrows VirtualMachineError instead of collapsing to malformed sentinel`() {
        val oomHandler =
            object : URLStreamHandler() {
                override fun openConnection(u: URL): URLConnection = throw UnsupportedOperationException("not used")

                override fun toExternalForm(u: URL): String = throw OutOfMemoryError("oom-redactor-probe")
            }
        val fastPathUrl = URL("https", "api.example", 443, "/ok", oomHandler)
        val rebuildPathUrl = URL("https", "api.example", 443, "/ok?token=SECRET", oomHandler)

        assertFailsWith<OutOfMemoryError> { UrlRedactor.redact(fastPathUrl) }
        assertFailsWith<OutOfMemoryError> { UrlRedactor.redact(rebuildPathUrl) }
        assertFailsWith<OutOfMemoryError> { UrlRedactor.redactPreNormalized(fastPathUrl, emptySet(), emptySet()) }
        assertFailsWith<OutOfMemoryError> { UrlRedactor.redactPreNormalized(rebuildPathUrl, emptySet(), emptySet()) }
    }

    @Test
    fun `UrlRedactor pins all OBS-16 Conformance examples`() {
        val malformedExamples =
            listOf(
                "https://\\u:SECRET@h",
                "https://user:SECRET_PASS",
                "https://h /p@SECRET",
                "\\u:SECRET@h/x",
            )
        for (raw in malformedExamples) {
            assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(raw), "OBS-16 malformed example: $raw")
        }
        assertEquals("https://h/p@SECRET", UrlRedactor.redact("https://h/p@SECRET"))
        assertEquals("/cb?***", UrlRedactor.redact("/cb?code=SECRET"))
        assertEquals("/users/@me", UrlRedactor.redact("/users/@me"))
        assertEquals("a/b//c@d", UrlRedactor.redact("a/b//c@d"))
    }

    private fun singleNextTargetStrategy(nextUrl: URL): PaginationStrategy<String> {
        var page = 0
        return PaginationStrategy { _, initial ->
            page++
            if (page == 1) {
                PageResult(listOf("page-1"), initial.newBuilder().rewrittenUrl(nextUrl).build())
            } else {
                PageResult(listOf("page-$page"), null)
            }
        }
    }

    companion object {
        private const val LONG_QUERY_VALUE_LEN = 2048
        private const val ALLOC_WARMUP_CALLS = 50
        private const val ALLOC_MEASURED_CALLS = 200
        private const val MAX_NO_MATCH_BYTES_PER_CALL = 2048L
    }
}
