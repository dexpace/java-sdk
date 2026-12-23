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
import org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlParts
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.pagination.PageInfo
import org.dexpace.sdk.core.pagination.PaginationStrategy
import org.dexpace.sdk.core.pagination.Paginator
import org.dexpace.sdk.core.pagination.RequestRebuilder
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.lang.management.ManagementFactory
import java.net.MalformedURLException
import java.net.URL
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Derived boundary-guard sweep covering authority/userinfo/path separation across [UrlParts],
 * [SecretCheck], [Paginator], [Origin], and [UrlRedactor] (TRUST-3, TRUST-9, PAGE-37,
 * TRANSPORT-38, OBS-16, XCUT-19), plus deferred query-strip allocation checks.
 */
class UrlBoundaryGuardSweepTest {
    private val defaultCanSendTransport = HttpTransport { req, _ -> okResponse(req) }

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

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
    fun `UrlParts stripUserinfo never promotes path text into an authority across boundary combinations`() {
        for ((label, url) in emptyAuthorityCandidates()) {
            val stripped = UrlParts.stripUserinfo(url)
            assertEquals("", stripped.authority, "$label: authority must stay empty, was $stripped")
            assertEquals("", stripped.host, "$label: host must stay empty, was $stripped")
            assertTrue(UrlParts.hasNoAuthority(stripped), "$label: hasNoAuthority must be true")
            assertFalse(defaultCanSendTransport.canSend(stripped), "$label: canSend must reject")
            assertEquals(url.path, stripped.path, "$label: path must stay intact")
            assertEquals(url.query, stripped.query, "$label: query must stay intact")
            assertEquals(url.ref, stripped.ref, "$label: ref must stay intact")
        }

        val twoAt = URL("http://a@b@host.example:8080/p?k=1#frag")
        val strippedTwoAt = UrlParts.stripUserinfo(twoAt)
        assertEquals("http://host.example:8080/p?k=1#frag", strippedTwoAt.toExternalForm())
        assertEquals("host.example", strippedTwoAt.host)
        assertFalse(UrlParts.hasNoAuthority(strippedTwoAt))

        tryUrl("http", "x@good.example", -1, "@evil.example/steal?k=1#frag")?.let { nonSlashWithAuth ->
            assertFailsWith<MalformedURLException>("fused authority+path must throw on stripUserinfo") {
                UrlParts.stripUserinfo(nonSlashWithAuth)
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
    fun `fused authority and non-slash path is rejected across UrlParts, Origin, RequestRebuilder, and UrlRedactor`() {
        val goodRoot = URL("http://good.example/v1")
        val trustedPipeline =
            HttpPipeline.builder(HttpTransport { req, _ -> okResponse(req) })
                .trustOrigin("http://good.example")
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
                UrlParts.stripUserinfo(fusedUrl)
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
                UrlParts.stripUserinfo(slashMalformed)
            }
        }
    }

    @Test
    fun `fused authority and non-slash path is stripped by SecretCheck and ends Paginator`() {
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
                    .trustOrigin("http://good.example")
                    .secretQueryParameter("api_key")
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        req.newBuilder()
                            .url(fusedUrl)
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                            .build()
                    }
                    .eventSink(secretStrippedSink(events))
                    .build()
            pipeline.send(Request.builder().get().url(goodRoot).build()).close()

            val sent = transport.requests.single()
            assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION), "$label: Authorization must strip")
            assertEquals("", sent.url.authority, "$label: authority must be dropped, was ${sent.url}")
            assertEquals("", sent.url.host, "$label: host must be dropped, was ${sent.url}")
            assertTrue(UrlParts.hasNoAuthority(sent.url), "$label: hasNoAuthority must be true")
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
        val items = Paginator(paginatorPipeline, initial, singleNextTargetStrategy(nextUrl)).iterateAll().toList()
        assertEquals(listOf("page-1"), items, "$label: pipeline paginator must stop at page 1")
        assertEquals(1, pipelineSeen.size, "$label: transport must not receive page 2")

        val senderSeen = mutableListOf<Request>()
        val bareSender =
            Sender { req, _ ->
                senderSeen.add(req)
                okResponse(req)
            }
        val senderItems = Paginator(bareSender, initial, singleNextTargetStrategy(nextUrl)).iterateAll().toList()
        assertEquals(listOf("page-1"), senderItems, "$label: bare Sender paginator must stop at page 1")
        assertEquals(1, senderSeen.size, "$label: bare Sender must not receive page 2")
    }

    @Test
    fun `RequestRebuilder setQueryParam never promotes empty or userinfo-only authority paths into hosts`() {
        val emptyAuth = URL("http", "", -1, "evil.example/steal?page=1#frag")
        val rebuiltEmpty = RequestRebuilder.setQueryParam(emptyAuth, "page", "2")
        assertEquals("", rebuiltEmpty.authority)
        assertEquals("", rebuiltEmpty.host)
        assertTrue(UrlParts.hasNoAuthority(rebuiltEmpty))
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
    fun `SecretCheck strips secrets without promoting empty-authority or non-slash paths into hosts`() {
        for ((label, url) in emptyAuthorityCandidates()) {
            val events = mutableListOf<SecretStripped>()
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .secretQueryParameter("api_key")
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        req.newBuilder()
                            .url(url)
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer TOP_SECRET")
                            .build()
                    }
                    .eventSink(secretStrippedSink(events))
                    .build()

            pipeline.send(Request.builder().method(Method.GET).url("https://seed.example/start").build()).close()

            val sent = transport.requests.single()
            assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION), "$label: Authorization must strip")
            assertEquals("", sent.url.authority, "$label: authority must stay empty, was ${sent.url}")
            assertEquals("", sent.url.host, "$label: host must stay empty, was ${sent.url}")
            assertTrue(UrlParts.hasNoAuthority(sent.url), "$label: hasNoAuthority must be true")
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
                .secretQueryParameter("api_key")
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().url(URL("http://a@b@evil.example/p?api_key=K1&keep=1#frag")).build()
                }
                .build()
        twoAtPipeline.send(Request.builder().get().url("https://seed.example/").build()).close()
        assertEquals("http://evil.example/p?keep=1#frag", twoAtTransport.requests.single().url.toExternalForm())

        // Fused authority+path without headers/query still drops its authority to an unaddressable URL.
        val fusedOnlyUrl = URL("http", "good.example", -1, ":SECRET_PW@evil.example/steal")
        val fusedOnlyTransport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val fusedOnlyPipeline =
            HttpPipeline.builder(fusedOnlyTransport)
                .onRequest(Position.ATTEMPT) { req, _ -> req.newBuilder().url(fusedOnlyUrl).build() }
                .build()
        fusedOnlyPipeline.send(Request.builder().get().url("http://good.example/").build()).close()
        val sentFusedOnly = fusedOnlyTransport.requests.single().url
        assertEquals("", sentFusedOnly.authority)
        assertEquals("", sentFusedOnly.host)
        assertTrue(UrlParts.hasNoAuthority(sentFusedOnly))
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

            val items = Paginator(pipeline, initial, strategy).iterateAll().toList()
            assertEquals(listOf("page-1"), items, "$label: pipeline paginator must stop before page 2")
            assertEquals(1, pipelineSeen.size, "$label: transport must not receive page 2")

            // Even over a bare lambda Sender, page 2 never promotes path into host and drops built-in secrets.
            val lambdaSeen = mutableListOf<Request>()
            val lambdaSender =
                Sender { req, _ ->
                    lambdaSeen.add(req)
                    okResponse(req)
                }
            Paginator(lambdaSender, initial, singleNextTargetStrategy(nextUrl)).iterateAll().toList()
            if (lambdaSeen.size > 1) {
                val page2 = lambdaSeen[1]
                assertNull(page2.headers.get(HttpHeaderName.AUTHORIZATION), "$label: lambda page 2 must drop auth")
                assertEquals("", page2.url.authority, "$label: lambda page 2 authority must stay empty")
                assertTrue(UrlParts.hasNoAuthority(page2.url), "$label: lambda page 2 hasNoAuthority must be true")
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
                .iterateAll()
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
            val redacted = UrlRedactor.redactUrlValue(raw)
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
            val redacted = UrlRedactor.redactUrlValue(raw)
            assertFalse(redacted.contains("SECRET_PASS"), "leaked password for $raw: $redacted")
            assertFalse(redacted.contains("SECRET_Q"), "leaked query for $raw: $redacted")
            assertFalse(redacted.contains("user:"), "leaked username for $raw: $redacted")
        }

        assertEquals("ftp:/path", UrlRedactor.redactUrlValue("ftp:/path"))
        assertEquals("ftp:/path", UrlRedactor.redact(URL("ftp:/path")))
        assertEquals("file:/tmp/a", UrlRedactor.redactUrlValue("file:/tmp/a"))
        assertEquals("file:/tmp/a", UrlRedactor.redact(URL("file:/tmp/a")))
        assertEquals("custom:/path", UrlRedactor.redactUrlValue("custom:/path"))
        assertEquals("custom:/path?***", UrlRedactor.redactUrlValue("custom:/path?token=SECRET"))
        assertEquals("wss://h.example/users/@me", UrlRedactor.redactUrlValue("wss://h.example/users/@me"))
        assertEquals(
            "https://[::1]:8443/p?api-version=1",
            UrlRedactor.redactUrlValue("https://[::1]:8443/p?api-version=1"),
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

            val redactedValue = UrlRedactor.redactUrlValue(raw)
            assertEquals(UrlRedactor.MALFORMED, redactedValue, "redactUrlValue must reject $raw")
            assertFalse(redactedValue.contains("SECRET"), "redactUrlValue leaked secret for $raw: $redactedValue")
        }

        val singleBackslashValues =
            listOf(
                "\\user:SECRET@host/p",
                "\\user:SECRET@host/p?token=SECRET_Q",
                " \\user:SECRET@host/p",
                "\\user:SECRET",
            )
        for (raw in singleBackslashValues) {
            val redacted = UrlRedactor.redactUrlValue(raw)
            assertEquals(UrlRedactor.MALFORMED, redacted, "redactUrlValue must reject single leading backslash: $raw")
            assertFalse(redacted.contains("SECRET"), "leaked secret for $raw: $redacted")
        }

        // Benign authority-less non-HTTP paths remain intact.
        assertEquals("ftp:/path", UrlRedactor.redact(URL("ftp:/path")))
        assertEquals("ftp:/path", UrlRedactor.redactUrlValue("ftp:/path"))
        assertEquals("file:/tmp/a", UrlRedactor.redact(URL("file:/tmp/a")))
        assertEquals("file:/tmp/a", UrlRedactor.redactUrlValue("file:/tmp/a"))
    }

    @Test
    fun `UrlParts boundary predicates and UrlRedactor normalizeAllowedSet enforce shared invariants`() {
        val fused = URL("http", "good.example", -1, "@evil.example/steal")
        val noAuth = URL("http", "", -1, "relative/path")
        val validSlash = URL("http", "good.example", -1, "/ok")
        val validEmpty = URL("http", "good.example", -1, "")

        assertTrue(UrlParts.hasFusedAuthorityPath(fused))
        assertTrue(UrlParts.hasMalformedAuthorityOrPath(fused))
        assertFalse(UrlParts.hasFusedAuthorityPath(noAuth))
        assertTrue(UrlParts.hasMalformedAuthorityOrPath(noAuth))
        assertFalse(UrlParts.hasFusedAuthorityPath(validSlash))
        assertFalse(UrlParts.hasMalformedAuthorityOrPath(validSlash))
        assertFalse(UrlParts.hasFusedAuthorityPath(validEmpty))
        assertFalse(UrlParts.hasMalformedAuthorityOrPath(validEmpty))

        assertEquals(1, UrlParts.indexOfChar("a=b=c", '=', 1, 4))
        assertEquals(3, UrlParts.indexOfChar("a=b=c", '=', 2, 4))
        assertEquals(-1, UrlParts.indexOfChar("a=b=c", '=', 2, 3))
        assertTrue(UrlParts.allAsciiDigits("12345"))
        assertTrue(UrlParts.allAsciiDigits("ab12cd", 2, 4))
        assertTrue(UrlParts.allAsciiDigits("abc", 3, 3))
        assertFalse(UrlParts.allAsciiDigits("12a4"))

        assertSame(UrlRedactor.DEFAULT_ALLOWED, UrlRedactor.normalizeAllowedSet(UrlRedactor.DEFAULT_ALLOWED))
        assertSame(UrlRedactor.DEFAULT_ALLOWED, UrlRedactor.normalizeAllowedSet(setOf("API-VERSION")))
        assertEquals(setOf("foo", "bar"), UrlRedactor.normalizeAllowedSet(setOf("Foo", "BAR")))
    }

    @Test
    fun `UrlRedactor pre-normalized overloads do not copy or iterate supplied query parameter sets`() {
        val noIterateAllowed = noIterationSet(setOf("api-version", "api_key"))
        val noIterateSecret = noIterationSet(setOf("api_key"))

        val url = URL("https://u:pw@api.example/v1?Api-Version=2026-01&API_KEY=SECRET&other=VAL#tok=FRAG")
        val redactedUrl = UrlRedactor.redactPreNormalized(url, noIterateAllowed, noIterateSecret)
        assertEquals(
            "https://***:***@api.example/v1?Api-Version=2026-01&API_KEY=***&other=***#tok=***",
            redactedUrl,
        )

        val redactedHeader =
            UrlRedactor.redactUrlValuePreNormalized(
                "//u:pw@api.example/next?api-version=1&api_key=SECRET",
                noIterateAllowed,
                noIterateSecret,
            )
        assertEquals("//***:***@api.example/next?api-version=1&api_key=***", redactedHeader)
    }

    private fun noIterationSet(delegate: Set<String>): Set<String> =
        object : AbstractSet<String>() {
            override val size: Int get() = delegate.size

            override fun contains(element: String): Boolean = element in delegate

            override fun iterator(): Iterator<String> =
                throw AssertionError("pre-normalized redaction must not iterate or copy supplied sets")
        }

    @Test
    fun `SecretCheck defers segment and rebuild allocation when untrusted query has no matching secret`() {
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
        val secretHeaders = CallPlan.emptySecretHeaders
        val secretQueryParams = setOf("api_key", "access_token")

        repeat(ALLOC_WARMUP_CALLS) {
            assertSame(
                request,
                SecretCheck.stripUntrusted(request, Call.NONE, secretHeaders, secretQueryParams),
            )
        }
        counter.getThreadAllocatedBytes(self)
        val before = counter.getThreadAllocatedBytes(self)
        repeat(ALLOC_MEASURED_CALLS) {
            assertSame(
                request,
                SecretCheck.stripUntrusted(request, Call.NONE, secretHeaders, secretQueryParams),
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

    private fun singleNextTargetStrategy(nextUrl: URL): PaginationStrategy<String> {
        var page = 0
        return PaginationStrategy { _, initial ->
            page++
            if (page == 1) {
                PageInfo(listOf("page-1"), initial.newBuilder().url(nextUrl).build())
            } else {
                PageInfo(listOf("page-$page"), null)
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
