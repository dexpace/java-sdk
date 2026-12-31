/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.auth.HttpBasicAuthenticator
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.secretStrippedSink
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Security and credential-hygiene suite for [Paginator] and [AsyncPaginator] covering design §6.10,
 * §10.5 paginator wire cells, and §10.6 P1 mutations (SD-18, SD-40, SD-41, SD-44, SD-59, PAGE-19,
 * PAGE-23, PAGE-37, TRUST-9; #268, #514, #556, #565).
 */
class PaginatorSecurityTest {
    private val xApiKey = HttpHeaderName.of("X-Api-Key")
    private val xCustomSecret = HttpHeaderName.of("X-Custom-Secret")
    private val certs: Pair<HandshakeCertificates, HandshakeCertificates> = localhostCerts()
    private val pool = Executors.newFixedThreadPool(2)

    private val itemsExtractor =
        ItemsExtractor<String> { resp ->
            val body = checkNotNull(resp.body).source().use { it.readUtf8() }
            if (body.isEmpty()) emptyList() else body.split(",")
        }

    @AfterTest
    fun tearDown() {
        pool.shutdownNow()
    }

    private fun localhostCerts(): Pair<HandshakeCertificates, HandshakeCertificates> {
        val held =
            HeldCertificate.Builder()
                .addSubjectAlternativeName("localhost")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val server = HandshakeCertificates.Builder().heldCertificate(held).build()
        val client = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()
        return server to client
    }

    private fun httpsTransport(): OkHttpTransport {
        val clientCerts = certs.second
        val ok =
            OkHttpClient.Builder()
                .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                .build()
        return OkHttpTransport.create(ok)
    }

    private fun startHttpsServer(): MockWebServer =
        MockWebServer().apply {
            useHttps(certs.first.sslSocketFactory())
            start()
        }

    private fun runBothDrivers(block: (async: Boolean) -> Unit) {
        block(false)
        block(true)
    }

    private fun collectItems(
        sender: Sender,
        initial: Request,
        async: Boolean,
        strategy: PaginationStrategy<String> = LinkHeaderPaginationStrategy(itemsExtractor),
        options: RequestOptions = RequestOptions.EMPTY,
    ): List<String> =
        if (async) {
            AsyncPaginator(sender, initial, strategy, options = options, executor = pool)
                .collectAllAsync()
                .get(10, TimeUnit.SECONDS)
        } else {
            Paginator(sender, initial, strategy, options = options).items().toList()
        }

    private fun allBuiltInAuthenticators(): List<Pair<String, Authenticator>> =
        listOf(
            "ApiKey.header" to ApiKeyAuthenticator.header("k", xApiKey, "API_HEADER_SECRET"),
            "ApiKey.query" to ApiKeyAuthenticator.query("k", "api_key", "API_QUERY_SECRET"),
            "ApiKey.cookie" to ApiKeyAuthenticator.cookie("k", "api_cookie", "API_COOKIE_SECRET"),
            "HttpBasic" to HttpBasicAuthenticator("k", "alice", "BASIC_SECRET"),
            "HttpDigest" to org.dexpace.sdk.core.auth.HttpDigestAuthenticator("k", "alice", "DIGEST_SECRET"),
            "HttpBearer" to
                HttpBearerAuthenticator(
                    "k",
                    TokenCredential { _, _ -> BearerToken("BEARER_SECRET", null) },
                ),
        )

    @Test
    fun `wire cross-origin next page drops all secrets across all built-in authenticators and keeps Accept`() {
        for ((label, authenticator) in allBuiltInAuthenticators()) {
            runBothDrivers { async ->
                verifyWireCrossOriginCell(label, authenticator, async)
            }
        }
    }

    private fun verifyWireCrossOriginCell(
        label: String,
        authenticator: Authenticator,
        async: Boolean,
    ) {
        startHttpsServer().use { serverA ->
            startHttpsServer().use { serverB ->
                val urlA = serverA.url("/p1").toString()
                val urlB = serverB.url("/p2?keep=1&API_KEY=PLANTED_Q").toString()
                val urlA3 = serverA.url("/p3").toString()
                enqueueCrossOriginWalk(label, serverA, serverB, urlB, urlA3)

                val stripped = mutableListOf<SecretStripped>()
                val auth =
                    Auth.builder()
                        .addAuthenticator(authenticator)
                        .defaultSecurity(SecurityRequirement.of("k"))
                        .build()
                val pipeline =
                    HttpPipeline.builder(httpsTransport())
                        .install(auth)
                        .addSecretHeader(xCustomSecret)
                        .addSecretQueryParameter("api_key")
                        .addEventSink(secretStrippedSink(stripped))
                        .build()

                val initial =
                    Request.builder()
                        .url(urlA)
                        .method(Method.GET)
                        .addHeader(HttpHeaderName.ACCEPT, "application/json")
                        .addHeader(xCustomSecret, "CUSTOM_SECRET_VAL")
                        .build()

                val items = collectItems(pipeline, initial, async)
                assertEquals(listOf("a1", "a2", "b1", "a3"), items, "$label (async=$async)")
                assertCrossOriginWalkRequests(label, serverA, serverB, stripped)
            }
        }
    }

    private fun enqueueCrossOriginWalk(
        label: String,
        serverA: MockWebServer,
        serverB: MockWebServer,
        urlB: String,
        urlA3: String,
    ) {
        if (label == "HttpDigest") {
            serverA.enqueue(
                MockResponse.Builder()
                    .code(401)
                    .addHeader(
                        "WWW-Authenticate",
                        """Digest realm="api", nonce="page-n1", qop="auth", algorithm=SHA-256""",
                    )
                    .build(),
            )
        }
        serverA.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Link", "<$urlB>; rel=\"next\"")
                .body("a1,a2")
                .build(),
        )
        serverB.enqueue(
            MockResponse.Builder()
                .code(200)
                .addHeader("Link", "<$urlA3>; rel=\"next\"")
                .body("b1")
                .build(),
        )
        serverA.enqueue(MockResponse.Builder().code(200).body("a3").build())
    }

    private fun assertCrossOriginWalkRequests(
        label: String,
        serverA: MockWebServer,
        serverB: MockWebServer,
        stripped: List<SecretStripped>,
    ) {
        if (label == "HttpDigest") {
            val probe = checkNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
            assertNull(probe.headers["Authorization"], "Initial Digest probe must carry no Authorization")
        }
        val reqA1 = checkNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
        val reqB = checkNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
        val reqA3 = checkNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))

        assertEquals("CUSTOM_SECRET_VAL", reqA1.headers["X-Custom-Secret"], "$label p1")
        assertTrue(hasStampedSecret(label, reqA1), "$label A1 must receive Auth credential")
        assertEquals("application/json", reqB.headers["Accept"], "$label B must keep Accept")
        assertNull(reqB.headers["Authorization"], "$label B must get no Authorization")
        assertNull(reqB.headers["Proxy-Authorization"], "$label B must get no Proxy-Authorization")
        assertNull(reqB.headers["Cookie"], "$label B must get no Cookie")
        assertNull(reqB.headers["X-Api-Key"], "$label B must get no X-Api-Key")
        assertNull(reqB.headers["X-Custom-Secret"], "$label B must get no X-Custom-Secret")
        assertFalse(reqB.target.contains("PLANTED_Q"), "$label B must get no secret query param")
        assertFalse(reqB.target.contains("API_QUERY_SECRET"), "$label B must get no Auth query key")
        assertTrue(reqB.target.contains("keep=1"), "$label B must preserve non-secret query param")
        assertEquals("CUSTOM_SECRET_VAL", reqA3.headers["X-Custom-Secret"], "$label A->B->A restores trust")
        assertTrue(hasStampedSecret(label, reqA3), "$label A3 must receive Auth credential on return to A")
        assertEquals(1, stripped.size, "$label SecretStripped emitted once on B")
    }

    private fun hasStampedSecret(
        label: String,
        req: mockwebserver3.RecordedRequest,
    ): Boolean =
        when (label) {
            "ApiKey.header" -> req.headers["X-Api-Key"] == "API_HEADER_SECRET"
            "ApiKey.query" -> req.target.contains("api_key=API_QUERY_SECRET")
            "ApiKey.cookie" -> req.headers["Cookie"]?.contains("API_COOKIE_SECRET") == true
            "HttpBasic" -> req.headers["Authorization"]?.startsWith("Basic ") == true
            "HttpDigest" -> req.headers["Authorization"]?.startsWith("Digest ") == true
            "HttpBearer" -> req.headers["Authorization"] == "Bearer BEARER_SECRET"
            else -> error("Unknown authenticator label: $label")
        }

    @Test
    fun `wire file next link ends the stream cleanly without sending a second request`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                serverA.enqueue(
                    MockResponse.Builder()
                        .code(200)
                        .addHeader("Link", "<file:///etc/hosts>; rel=\"next\"")
                        .body("only")
                        .build(),
                )
                val pipeline =
                    HttpPipeline.builder(httpsTransport())
                        .install(
                            Auth.builder()
                                .addAuthenticator(ApiKeyAuthenticator.header("k", xApiKey, "SECRET"))
                                .defaultSecurity(SecurityRequirement.of("k"))
                                .build(),
                        )
                        .build()
                val initial =
                    Request.builder()
                        .url(serverA.url("/p1").toString())
                        .method(Method.GET)
                        .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer CALLER_SECRET")
                        .build()

                val items = collectItems(pipeline, initial, async)
                assertEquals(listOf("only"), items)
                assertEquals(1, serverA.requestCount)
            }
        }
    }

    @Test
    fun `wire backslash authority link ends stream on M15 without reaching server B`() {
        // §10.5 Authority split by '\' (M15, #556): on JDK 8/11/17 URL(base, ref) parses host A
        // while OkHttp connects to B. UrlResolver rejects '\' via URI, so B receives no request.
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpsServer().use { serverB ->
                    val hostPortA = "${serverA.hostName}:${serverA.port}"
                    val hostPortB = "${serverB.hostName}:${serverB.port}"
                    val hostileLink = "<https://$hostPortB\\@$hostPortA/p2>; rel=\"next\""
                    serverA.enqueue(
                        MockResponse.Builder()
                            .code(200)
                            .addHeader("Link", hostileLink)
                            .body("p1")
                            .build(),
                    )
                    val pipeline =
                        HttpPipeline.builder(httpsTransport())
                            .install(
                                Auth.builder()
                                    .addAuthenticator(ApiKeyAuthenticator.header("k", xApiKey, "SECRET_KEY"))
                                    .defaultSecurity(SecurityRequirement.of("k"))
                                    .build(),
                            )
                            .build()
                    val initial =
                        Request.builder()
                            .url(serverA.url("/p1").toString())
                            .method(Method.GET)
                            .build()

                    val items = collectItems(pipeline, initial, async)
                    assertEquals(listOf("p1"), items, "async=$async")
                    assertEquals(1, serverA.requestCount, "only page 1 requested on A (async=$async)")
                    assertEquals(0, serverB.requestCount, "B must receive zero requests (async=$async)")
                }
            }
        }
    }

    @Test
    fun `paginator over a lambda Sender strips built-in secrets userinfo and rejects backslash`() {
        // §10.5 Paginator over a lambda Sender + §10.6 plants:
        // - Cross-origin B: drops Authorization, Proxy-Authorization, Cookie; keeps Accept
        // - Two-'@' link to B: drops password S3CR3T and built-in secrets via SD-41
        // - Non-ASCII 'é@' link on A: judged origin-less via SD-40, drops Authorization & 'é@'
        // - Backslash link B\@A: ends walk, lambda receives no page-2 request
        runBothDrivers { async ->
            verifyLambdaSenderCrossOrigin(async)
            verifyLambdaSenderTwoAtUserinfo(async)
            verifyLambdaSenderNonAsciiUserinfo(async)
            verifyLambdaSenderBackslash(async)
        }
    }

    private fun templateWithBuiltInSecrets(url: String = "https://a.example/p1"): Request =
        Request.builder()
            .url(url)
            .method(Method.GET)
            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer LAMBDA_AUTH")
            .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic LAMBDA_PROXY")
            .addHeader(HttpHeaderName.COOKIE, "sid=LAMBDA_COOKIE")
            .addHeader(HttpHeaderName.ACCEPT, "application/json")
            .build()

    private fun verifyLambdaSenderCrossOrigin(async: Boolean) {
        val seen = mutableListOf<Request>()
        val lambda =
            Sender { req, _ ->
                seen.add(req)
                if (req.url.host == "a.example") {
                    textResponse(req, "p1", mapOf("Link" to "<https://b.example/p2>; rel=\"next\""))
                } else {
                    textResponse(req, "p2")
                }
            }
        val items = collectItems(lambda, templateWithBuiltInSecrets(), async)
        assertEquals(listOf("p1", "p2"), items)
        val reqB = seen[1]
        assertNull(reqB.headers.get(HttpHeaderName.AUTHORIZATION))
        assertNull(reqB.headers.get(HttpHeaderName.PROXY_AUTHORIZATION))
        assertNull(reqB.headers.get(HttpHeaderName.COOKIE))
        assertEquals("application/json", reqB.headers.get(HttpHeaderName.ACCEPT))
    }

    private fun verifyLambdaSenderTwoAtUserinfo(async: Boolean) {
        val seen = mutableListOf<Request>()
        val lambda =
            Sender { req, _ ->
                seen.add(req)
                if (req.url.host == "a.example") {
                    textResponse(req, "p1", mapOf("Link" to "<https://u@x:S3CR3T@b.example/p2>; rel=\"next\""))
                } else {
                    textResponse(req, "p2")
                }
            }
        val items = collectItems(lambda, templateWithBuiltInSecrets(), async)
        assertEquals(listOf("p1", "p2"), items)
        val reqB = seen[1]
        assertEquals("https://b.example/p2", reqB.url.toExternalForm())
        assertFalse(reqB.url.toExternalForm().contains("S3CR3T"), "two-'@' password must never reach B")
        assertNull(reqB.headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals("application/json", reqB.headers.get(HttpHeaderName.ACCEPT))
    }

    private fun verifyLambdaSenderNonAsciiUserinfo(async: Boolean) {
        val seen = mutableListOf<Request>()
        val lambda =
            Sender { req, _ ->
                seen.add(req)
                if (seen.size == 1) {
                    val headers =
                        Headers.Builder()
                            .addInbound("Link", "<https://\u00E9@a.example/p2>; rel=\"next\"")
                            .build()
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.OK)
                        .headers(headers)
                        .body(textResponse(req, "p1").body)
                        .build()
                } else {
                    textResponse(req, "p2")
                }
            }
        val items = collectItems(lambda, templateWithBuiltInSecrets(), async)
        assertEquals(listOf("p1", "p2"), items)
        val req2 = seen[1]
        assertEquals("https://a.example/p2", req2.url.toExternalForm())
        assertNull(req2.headers.get(HttpHeaderName.AUTHORIZATION), "é@ link has no origin so Authorization must drop")
        assertEquals("application/json", req2.headers.get(HttpHeaderName.ACCEPT))
    }

    private fun verifyLambdaSenderBackslash(async: Boolean) {
        val seen = mutableListOf<Request>()
        val lambda =
            Sender { req, _ ->
                seen.add(req)
                textResponse(req, "p1", mapOf("Link" to "<https://b.example\\@a.example/p2>; rel=\"next\""))
            }
        val items = collectItems(lambda, templateWithBuiltInSecrets(), async)
        assertEquals(listOf("p1"), items)
        assertEquals(1, seen.size, "backslash link must end the walk with no second request")
    }

    @Test
    fun `two-at link on trust root A drops built-in secrets and userinfo then trusts A for pipeline Auth`() {
        // §10.5: paginator judges origin first, sees no origin, drops built-in headers + userinfo,
        // and sends A's clean URL which is trusted for Auth and other registered secrets.
        runBothDrivers { async ->
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    if (req.url.path == "/p1") {
                        textResponse(req, "p1", mapOf("Link" to "<https://u@x:S3CR3T@a.example/p2>; rel=\"next\""))
                    } else {
                        textResponse(req, "p2")
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(ApiKeyAuthenticator.header("k", xApiKey, "PIPELINE_KEY"))
                            .defaultSecurity(SecurityRequirement.of("k"))
                            .build(),
                    )
                    .build()

            val items = collectItems(pipeline, templateWithBuiltInSecrets("https://a.example/p1"), async)
            assertEquals(listOf("p1", "p2"), items)

            val page2 = transport.requests[1]
            assertEquals("https://a.example/p2", page2.url.toExternalForm())
            assertNull(page2.headers.get(HttpHeaderName.AUTHORIZATION), "built-in Authorization dropped on two-@ link")
            assertEquals("PIPELINE_KEY", page2.headers.get(xApiKey), "stripped URL on A stays trusted for Auth")
        }
    }

    @Test
    fun `forwarding Sender deriving options via newBuilder preserves trustAnchor`() {
        // §6.10 / TRUST-9: a forwarding Sender calling options.newBuilder().timeout(...).build()
        // preserves the internal trustAnchor so Auth skips B.
        runBothDrivers { async ->
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    if (req.url.host == "a.example") {
                        textResponse(req, "p1", mapOf("Link" to "<https://b.example/p2>; rel=\"next\""))
                    } else {
                        textResponse(req, "p2")
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(ApiKeyAuthenticator.header("k", xApiKey, "SECRET_KEY"))
                            .defaultSecurity(SecurityRequirement.of("k"))
                            .build(),
                    )
                    .build()
            val forwarding =
                object : Sender {
                    override fun send(
                        request: Request,
                        options: RequestOptions,
                    ): Response = pipeline.send(request, options.newBuilder().timeout(Duration.ofSeconds(10)).build())

                    override fun sendAsync(
                        request: Request,
                        options: RequestOptions,
                        executor: Executor,
                    ): CompletableFuture<Response> =
                        pipeline.sendAsync(
                            request,
                            options.newBuilder().timeout(Duration.ofSeconds(10)).build(),
                            executor,
                        )
                }

            val items = collectItems(forwarding, Request.builder().url("https://a.example/p1").get().build(), async)
            assertEquals(listOf("p1", "p2"), items)
            assertEquals("SECRET_KEY", transport.requests[0].headers.get(xApiKey))
            assertNull(
                transport.requests[1].headers.get(xApiKey),
                "derived options must keep trustAnchor so Auth skips B",
            )
        }
    }

    @Test
    fun `paginator over Sender of empty pipeline stands down fast path 1 under trustAnchor`() {
        runBothDrivers { async ->
            val observedCalls = mutableListOf<Call>()
            val backing =
                FakeHttpTransport().respond { req, _ ->
                    if (req.url.host == "a.example") {
                        textResponse(req, "p1", mapOf("Link" to "<https://b.example/p2>; rel=\"next\""))
                    } else {
                        textResponse(req, "p2")
                    }
                }
            val spyTransport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        observedCalls.add(call)
                        return backing.execute(request, call)
                    }
                }

            val items = collectItems(Sender.of(spyTransport), templateWithBuiltInSecrets(), async)
            assertEquals(listOf("p1", "p2"), items)
            assertNull(backing.requests[1].headers.get(HttpHeaderName.AUTHORIZATION))
            assertNotEquals(Call.NONE, observedCalls[1], "fast path 1 must stand down under paginator trustAnchor")
        }
    }

    @Test
    fun `paginator over empty pipeline with addSecretHeader strips custom secret under trustAnchor`() {
        runBothDrivers { async ->
            val secretTransport =
                FakeHttpTransport().respond { req, _ ->
                    if (req.url.host == "a.example") {
                        textResponse(req, "p1", mapOf("Link" to "<https://b.example/p2>; rel=\"next\""))
                    } else {
                        textResponse(req, "p2")
                    }
                }
            val emptyWithSecret = HttpPipeline.emptyBuilder(secretTransport).addSecretHeader(xCustomSecret).build()
            val initial =
                Request.builder()
                    .url("https://a.example/p1")
                    .get()
                    .addHeader(xCustomSecret, "EMPTY_PIPE_SECRET")
                    .addHeader(HttpHeaderName.ACCEPT, "application/json")
                    .build()

            assertEquals(listOf("p1", "p2"), collectItems(emptyWithSecret, initial, async))
            assertEquals("EMPTY_PIPE_SECRET", secretTransport.requests[0].headers.get(xCustomSecret))
            assertNull(
                secretTransport.requests[1].headers.get(xCustomSecret),
                "empty pipeline must stand down fast path under paginator anchor so " +
                    "OutboundSecretFilter strips X-Custom-Secret",
            )
            assertEquals("application/json", secretTransport.requests[1].headers.get(HttpHeaderName.ACCEPT))
        }
    }

    @Test
    fun `origin-less seed URL trusts identical scheme and authority and strips on scheme or authority change`() {
        // SD-40 / PAGE-23 / PAGE-37 / TRUST-9 amendment (da8be57):
        // https://bücher.example/p1 -> https://bücher.example/p2 (and HTTPS://bücher.example/p2) stays trusted;
        // http://bücher.example/p2 and https://bücher.example:443/p2 are untrusted and drop Authorization.
        runBothDrivers { async ->
            val sameAuthoritySeen = mutableListOf<Request>()
            val sameAuthorityLambda =
                Sender { req, _ ->
                    sameAuthoritySeen.add(req)
                    when (sameAuthoritySeen.size) {
                        1 -> nonAsciiLinkResponse(req, "p1", "<HTTPS://b\u00FCcher.example/p2>; rel=\"next\"")
                        2 -> nonAsciiLinkResponse(req, "p2", "<http://b\u00FCcher.example/p3>; rel=\"next\"")
                        3 -> nonAsciiLinkResponse(req, "p3", "<https://b\u00FCcher.example:443/p4>; rel=\"next\"")
                        else -> textResponse(req, "p4")
                    }
                }
            val seed = templateWithBuiltInSecrets("https://b\u00FCcher.example/p1")
            val items = collectItems(sameAuthorityLambda, seed, async)
            assertEquals(listOf("p1", "p2", "p3", "p4"), items)

            assertNotNull(
                sameAuthoritySeen[1].headers.get(HttpHeaderName.AUTHORIZATION),
                "identical raw authority + ASCII-ci scheme must remain trusted for origin-less seed",
            )
            assertNull(
                sameAuthoritySeen[2].headers.get(HttpHeaderName.AUTHORIZATION),
                "different scheme on origin-less seed must drop Authorization",
            )
            assertNull(
                sameAuthoritySeen[3].headers.get(HttpHeaderName.AUTHORIZATION),
                "different raw authority (:443) on origin-less seed must drop Authorization",
            )
        }
    }

    @Test
    fun `custom PaginationStrategy returning cross-origin and file requests is sanitized by paginator`() {
        // Pins prepareNextPageRequest independently of LinkHeaderPaginationStrategy / RequestRebuilder.
        runBothDrivers { async ->
            val seen = mutableListOf<Request>()
            val lambda =
                Sender { req, _ ->
                    seen.add(req)
                    textResponse(req, "p${seen.size}")
                }
            val customStrategy =
                PaginationStrategy<String> { response, initial ->
                    val items = itemsExtractor.extract(response)
                    val next =
                        when (seen.size) {
                            1 -> initial.newBuilder().url("https://u@x:S3CR3T@other.example/p2").build()
                            2 -> initial.newBuilder().url("file:///etc/hosts").build()
                            else -> null
                        }
                    PageResult(items, next)
                }

            val items = collectItems(lambda, templateWithBuiltInSecrets(), async, strategy = customStrategy)
            assertEquals(listOf("p1", "p2"), items, "file: next request from custom strategy must end walk")
            assertEquals(2, seen.size)
            val req2 = seen[1]
            assertEquals("https://other.example/p2", req2.url.toExternalForm())
            assertNull(req2.headers.get(HttpHeaderName.AUTHORIZATION))
            assertNull(req2.headers.get(HttpHeaderName.PROXY_AUTHORIZATION))
            assertNull(req2.headers.get(HttpHeaderName.COOKIE))
            assertEquals("application/json", req2.headers.get(HttpHeaderName.ACCEPT))
        }
    }

    private fun nonAsciiLinkResponse(
        req: Request,
        body: String,
        link: String,
    ): Response {
        val headers = Headers.Builder().addInbound("Link", link).build()
        return Response.builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .headers(headers)
            .body(textResponse(req, body).body)
            .build()
    }
}
