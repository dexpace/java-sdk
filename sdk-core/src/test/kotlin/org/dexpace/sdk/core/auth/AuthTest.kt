/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished
import org.dexpace.sdk.core.http.pipeline.events.AttemptStarted
import org.dexpace.sdk.core.http.pipeline.events.AuthChallenged
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests for the [Auth] plugin, [Authenticator] SPI, [ApiKeyAuthenticator], and
 * [HttpBasicAuthenticator] across both synchronous (`send`) and asynchronous (`sendAsync`) drivers
 * (SD-43, SD-56, SD-57, SD-75, AUTH-1..7, AUTH-26, AUTH-28..33, AUTH-39, AUTH-40).
 */
class AuthTest {
    private enum class Driver {
        SYNC,
        ASYNC,
    }

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun runBothDrivers(block: (Driver) -> Unit) {
        block(Driver.SYNC)
        block(Driver.ASYNC)
    }

    private fun execute(
        driver: Driver,
        pipeline: HttpPipeline,
        request: Request,
        options: RequestOptions = RequestOptions.EMPTY,
    ): Response =
        when (driver) {
            Driver.SYNC -> pipeline.send(request, options)
            Driver.ASYNC -> {
                val executor = Executors.newFixedThreadPool(2)
                try {
                    try {
                        pipeline.sendAsync(request, options, executor).join()
                    } catch (e: Throwable) {
                        throw Futures.unwrap(e)
                    }
                } finally {
                    executor.shutdownNow()
                }
            }
        }

    private fun getRequest(url: String = "https://api.example/v1/items"): Request =
        Request.builder().get().url(url).build()

    private fun okResponse(
        req: Request,
        body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("ok"),
    ): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()

    private fun unauthorizedResponse(
        req: Request,
        wwwAuthenticate: List<String> = emptyList(),
        body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("unauthorized"),
    ): Response {
        val headers = Headers.builder()
        for (value in wwwAuthenticate) {
            headers.add(HttpHeaderName.WWW_AUTHENTICATE, value)
        }
        return Response.builder()
            .request(req)
            .status(Status.UNAUTHORIZED)
            .protocol(Protocol.HTTP_1_1)
            .headers(headers.build())
            .body(body)
            .build()
    }

    private fun nonReplayableBody(payload: String = "stream"): RequestBody =
        object : RequestBody() {
            override fun mediaType() = null

            override fun isReplayable(): Boolean = false

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(payload)
            }
        }

    private fun recordingSink(events: MutableList<Any>): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = true

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                events.add(payload)
            }
        }

    // ---- Alternative selection (AUTH-1..7, SD-56) -------------------------------------------

    @Test
    fun `selection picks first satisfiable alternative in requirement order`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val oauth = ApiKeyAuthenticator.header("oauth", HttpHeaderName.fromString("X-OAuth"), "oa-tok")
            val apiKey = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.fromString("X-Api-Key"), "ak-tok")
            val requirement = SecurityRequirement.of("oauth").or(SecurityRequirement.of("apiKey"))

            val bothPipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder().authenticator(apiKey).authenticator(oauth).defaultSecurity(requirement).build(),
                    )
                    .build()
            execute(driver, bothPipeline, getRequest()).close()
            assertEquals("oa-tok", transport.requests.last().headers.get("X-OAuth"))
            assertNull(transport.requests.last().headers.get("X-Api-Key"))

            val onlyKeyPipeline =
                HttpPipeline.builder(transport)
                    .install(Auth.builder().authenticator(apiKey).defaultSecurity(requirement).build())
                    .build()
            execute(driver, onlyKeyPipeline, getRequest()).close()
            assertEquals("ak-tok", transport.requests.last().headers.get("X-Api-Key"))
            assertNull(transport.requests.last().headers.get("X-OAuth"))
        }

    @Test
    fun `per-call security overrides defaultSecurity and never falls through when unsatisfiable`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val apiKey = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.fromString("X-Api-Key"), "k1")
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .authenticator(apiKey)
                            .defaultSecurity(SecurityRequirement.of("apiKey"))
                            .build(),
                    )
                    .build()

            val ex =
                assertFailsWith<IllegalStateException> {
                    execute(
                        driver,
                        pipeline,
                        getRequest(),
                        RequestOptions.builder().security(SecurityRequirement.of("missingScheme")).build(),
                    )
                }
            assertEquals(0, transport.requests.size)
            assertTrue(ex.message.orEmpty().contains("missingScheme"), "message=${ex.message}")
            assertTrue(ex.message.orEmpty().contains("apiKey"), "message=${ex.message}")
        }

    @Test
    fun `empty alternative selects anonymous and skips authentication even over http`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val calls = AtomicInteger(0)
            val tracking =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        calls.incrementAndGet()
                        return request
                    }
                }
            val requirement = SecurityRequirement.of("unregistered").or(SecurityRequirement.ANONYMOUS)
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Auth.builder().authenticator(tracking).defaultSecurity(requirement).build())
                    .build()

            execute(driver, pipeline, getRequest("http://api.example/public")).close()
            assertEquals(0, calls.get())
            assertEquals(1, transport.requests.size)

            execute(
                driver,
                pipeline,
                getRequest("http://api.example/anon"),
                RequestOptions.builder().security(SecurityRequirement.ANONYMOUS).build(),
            ).close()
            assertEquals(0, calls.get())
        }

    @Test
    fun `absent defaultSecurity and absent per-call security defaults to anonymous`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val apiKey = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.fromString("X-Api-Key"), "k1")
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Auth.builder().authenticator(apiKey).build())
                    .build()

            execute(driver, pipeline, getRequest("http://api.example/open")).close()
            assertNull(transport.requests.single().headers.get("X-Api-Key"))
        }

    @Test
    fun `empty SecurityRequirement with zero alternatives fails before sending`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .defaultSecurity(SecurityRequirement.builder().build())
                            .build(),
                    )
                    .build()

            assertFailsWith<IllegalStateException> {
                execute(driver, pipeline, getRequest())
            }
            assertEquals(0, transport.requests.size)
        }

    @Test
    fun `scopes from selected alternative reach each selected authenticator`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val captured = AtomicReference<List<String>>()
            val auth =
                object : Authenticator {
                    override val scheme: String = "oauth"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        captured.set(scopes)
                        return request.newBuilder().setHeader("X-Scopes", scopes.joinToString(",")).build()
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Auth.builder().authenticator(auth).build())
                    .build()

            execute(
                driver,
                pipeline,
                getRequest(),
                RequestOptions.builder().security(SecurityRequirement.of("oauth", "read", "write")).build(),
            ).close()
            assertEquals(listOf("read", "write"), captured.get())
            assertEquals("read,write", transport.requests.single().headers.get("X-Scopes"))
        }

    // ---- Registration order (AUTH-40, SD-56 — A1 Plant 1) ----------------------------------

    @Test
    fun `authenticators in a multi-scheme alternative run in registration order not requirement key order`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val seenKeyBySigner = AtomicReference<String?>()
            val apiKey = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.fromString("X-Api-Key"), "secret-key")
            val hmacSigner =
                object : Authenticator {
                    override val scheme: String = "hmac"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        val keyHeader = request.headers.get("X-Api-Key")
                        seenKeyBySigner.set(keyHeader)
                        return request.newBuilder()
                            .setHeader("X-Signature", "sig:${keyHeader ?: "MISSING"}")
                            .build()
                    }
                }
            // Requirement map lists `hmac` BEFORE `apiKey`, while Auth registers `apiKey` BEFORE `hmac`.
            val alt = LinkedHashMap<String, List<String>>()
            alt["hmac"] = emptyList()
            alt["apiKey"] = emptyList()
            val reqSecurity = SecurityRequirement.builder().alternative(alt).build()

            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .authenticator(apiKey)
                            .authenticator(hmacSigner)
                            .defaultSecurity(reqSecurity)
                            .build(),
                    )
                    .build()

            execute(driver, pipeline, getRequest()).close()
            assertEquals("secret-key", seenKeyBySigner.get())
            assertEquals("sig:secret-key", transport.requests.single().headers.get("X-Signature"))
        }

    @Test
    fun `replacing an authenticator with same scheme preserves registration order and newBuilder copies cleanly`() {
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val order = mutableListOf<String>()
        val firstV1 =
            object : Authenticator {
                override val scheme: String = "first"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request {
                    order.add("first-v1")
                    return request
                }
            }
        val second =
            object : Authenticator {
                override val scheme: String = "second"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request {
                    order.add("second")
                    return request
                }
            }
        val firstV2 =
            object : Authenticator {
                override val scheme: String = "first"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request {
                    order.add("first-v2")
                    return request
                }
            }
        val alt =
            LinkedHashMap<String, List<String>>().apply {
                put("second", emptyList())
                put("first", emptyList())
            }
        val sec = SecurityRequirement.builder().alternative(alt).build()
        val original = Auth.builder().authenticator(firstV1).authenticator(second).defaultSecurity(sec).build()
        val derived = original.newBuilder().authenticator(firstV2).build()

        HttpPipeline.builder(transport).install(original).build().send(getRequest()).close()
        assertEquals(listOf("first-v1", "second"), order)

        order.clear()
        HttpPipeline.builder(transport).install(derived).build().send(getRequest()).close()
        assertEquals(listOf("first-v2", "second"), order)
    }

    // ---- ApiKeyAuthenticator & HttpBasicAuthenticator (AUTH-9, AUTH-14, AUTH-26, AUTH-41) --

    @Test
    fun `ApiKeyAuthenticator header query and cookie placements stamp verbatim and declare secrets`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val headerAuth = ApiKeyAuthenticator.header("hKey", HttpHeaderName.fromString("X-Api-Key"), "hdr-val")
            val queryAuth = ApiKeyAuthenticator.query("qKey", "api_key", "q+val&1")
            val cookieAuth = ApiKeyAuthenticator.cookie("cKey", "session", "ck-val")

            assertEquals(setOf(HttpHeaderName.fromString("X-Api-Key")), headerAuth.secretHeaders)
            assertTrue(headerAuth.secretQueryParameters.isEmpty())
            assertTrue(queryAuth.secretHeaders.isEmpty())
            assertEquals(setOf("api_key"), queryAuth.secretQueryParameters)
            assertEquals(setOf(HttpHeaderName.COOKIE), cookieAuth.secretHeaders)
            assertTrue(cookieAuth.secretQueryParameters.isEmpty())

            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .authenticator(headerAuth)
                            .authenticator(queryAuth)
                            .authenticator(cookieAuth)
                            .build(),
                    )
                    .build()

            // Header placement replaces existing header value.
            val reqWithOldHeader = getRequest().newBuilder().addHeader("X-Api-Key", "stale").build()
            execute(
                driver,
                pipeline,
                reqWithOldHeader,
                RequestOptions.builder().security(SecurityRequirement.of("hKey")).build(),
            ).close()
            assertEquals(
                listOf("hdr-val"),
                transport.requests.last().headers.values(HttpHeaderName.fromString("X-Api-Key")),
            )

            // Query placement handles bare URL, existing query, and fragment cleanly.
            val qOpts = RequestOptions.builder().security(SecurityRequirement.of("qKey")).build()
            execute(driver, pipeline, getRequest("https://api.example/items"), qOpts).close()
            assertEquals(
                "https://api.example/items?api_key=q%2Bval%261",
                transport.requests.last().url.toExternalForm(),
            )

            execute(driver, pipeline, getRequest("https://api.example/items?a=1#frag"), qOpts).close()
            assertEquals(
                "https://api.example/items?a=1&api_key=q%2Bval%261#frag",
                transport.requests.last().url.toExternalForm(),
            )

            // Cookie placement sets Cookie when absent and appends to existing Cookie when present.
            execute(
                driver,
                pipeline,
                getRequest(),
                RequestOptions.builder().security(SecurityRequirement.of("cKey")).build(),
            ).close()
            assertEquals("session=ck-val", transport.requests.last().headers.get(HttpHeaderName.COOKIE))

            val reqWithCookie = getRequest().newBuilder().addHeader(HttpHeaderName.COOKIE, "theme=dark").build()
            execute(
                driver,
                pipeline,
                reqWithCookie,
                RequestOptions.builder().security(SecurityRequirement.of("cKey")).build(),
            ).close()
            assertEquals("theme=dark; session=ck-val", transport.requests.last().headers.get(HttpHeaderName.COOKIE))
        }

    @Test
    fun `HttpBasicAuthenticator encodes UTF-8 credentials up front and allows whitespace-only per RFC 7617`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val basic = HttpBasicAuthenticator("basic", "aladdin", "päss:word")
            val whitespaceBasic = HttpBasicAuthenticator("wsBasic", " ", " ")
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .authenticator(basic)
                            .authenticator(whitespaceBasic)
                            .build(),
                    )
                    .build()

            execute(
                driver,
                pipeline,
                getRequest(),
                RequestOptions.builder().security(SecurityRequirement.of("basic")).build(),
            ).close()
            val expected =
                "Basic " + Base64.getEncoder().encodeToString("aladdin:päss:word".toByteArray(Charsets.UTF_8))
            assertEquals(expected, transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))

            execute(
                driver,
                pipeline,
                getRequest(),
                RequestOptions.builder().security(SecurityRequirement.of("wsBasic")).build(),
            ).close()
            val expectedWs = "Basic " + Base64.getEncoder().encodeToString(" : ".toByteArray(Charsets.UTF_8))
            assertEquals(expectedWs, transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
        }

    @Test
    fun `authenticator factories validate blank and empty arguments`() {
        val headerName = HttpHeaderName.fromString("X-Key")
        assertFailsWith<IllegalArgumentException> { ApiKeyAuthenticator.header(" ", headerName, "k") }
        assertFailsWith<IllegalArgumentException> { ApiKeyAuthenticator.header("s", headerName, " ") }
        assertFailsWith<IllegalArgumentException> { ApiKeyAuthenticator.query(" ", "n", "k") }
        assertFailsWith<IllegalArgumentException> { ApiKeyAuthenticator.query("s", " ", "k") }
        assertFailsWith<IllegalArgumentException> { ApiKeyAuthenticator.query("s", "n", " ") }
        assertFailsWith<IllegalArgumentException> { ApiKeyAuthenticator.cookie(" ", "n", "k") }
        assertFailsWith<IllegalArgumentException> { ApiKeyAuthenticator.cookie("s", " ", "k") }
        assertFailsWith<IllegalArgumentException> { ApiKeyAuthenticator.cookie("s", "n", " ") }
        assertFailsWith<IllegalArgumentException> { HttpBasicAuthenticator(" ", "u", "p") }
        assertFailsWith<IllegalArgumentException> { HttpBasicAuthenticator("s", "", "p") }
        assertFailsWith<IllegalArgumentException> { HttpBasicAuthenticator("s", "u", "") }
        assertFailsWith<IllegalArgumentException> {
            Auth.builder().authenticator(
                object : Authenticator {
                    override val scheme: String = "  "

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request
                },
            )
        }
    }

    @Test
    fun `authenticator toString and pipeline describe name scheme and placement without secrets`() {
        val headerAuth =
            ApiKeyAuthenticator.header(
                "hdrScheme",
                HttpHeaderName.fromString("X-Custom-Key"),
                "KEY_SECRET_1",
            )
        val queryAuth = ApiKeyAuthenticator.query("qryScheme", "api_key", "KEY_SECRET_2")
        val cookieAuth = ApiKeyAuthenticator.cookie("ckScheme", "sid", "KEY_SECRET_3")
        val basicAuth = HttpBasicAuthenticator("basicScheme", "USER_SECRET_4", "PASS_SECRET_5")

        assertTrue(headerAuth.toString().contains("hdrScheme"))
        assertTrue(headerAuth.toString().contains("X-Custom-Key"))
        assertFalse(headerAuth.toString().contains("KEY_SECRET_1"))

        assertTrue(queryAuth.toString().contains("qryScheme"))
        assertTrue(queryAuth.toString().contains("api_key"))
        assertFalse(queryAuth.toString().contains("KEY_SECRET_2"))

        assertTrue(cookieAuth.toString().contains("ckScheme"))
        assertTrue(cookieAuth.toString().contains("sid"))
        assertFalse(cookieAuth.toString().contains("KEY_SECRET_3"))

        assertTrue(basicAuth.toString().contains("basicScheme"))
        assertTrue(basicAuth.toString().contains("Authorization"))
        assertFalse(basicAuth.toString().contains("USER_SECRET_4"))
        assertFalse(basicAuth.toString().contains("PASS_SECRET_5"))

        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .install(
                    Auth.builder()
                        .authenticator(headerAuth)
                        .authenticator(queryAuth)
                        .authenticator(cookieAuth)
                        .authenticator(basicAuth)
                        .defaultSecurity(SecurityRequirement.of("hdrScheme"))
                        .build(),
                )
                .build()
        val described = pipeline.describe()
        assertTrue(described.contains("hdrScheme"))
        assertTrue(described.contains("X-Custom-Key"))
        assertTrue(described.contains("qryScheme"))
        assertTrue(described.contains("basicScheme"))
        for (secret in listOf("KEY_SECRET_1", "KEY_SECRET_2", "KEY_SECRET_3", "USER_SECRET_4", "PASS_SECRET_5")) {
            assertFalse(described.contains(secret), "describe leaked $secret:\n$described")
        }
    }

    // ---- HTTPS x Trust table (SD-43, AUTH-28, AUTH-29 — A1 Plant 3) ------------------------

    @Test
    fun `trusted non-HTTPS request throws IllegalStateException naming scheme before authenticator runs`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val invoked = AtomicInteger(0)
            val auth =
                object : Authenticator {
                    override val scheme: String = "myScheme"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        invoked.incrementAndGet()
                        return request
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder().authenticator(auth).defaultSecurity(SecurityRequirement.of("myScheme")).build(),
                    )
                    .build()

            val ex =
                assertFailsWith<IllegalStateException> {
                    execute(
                        driver,
                        pipeline,
                        getRequest("http://api.example/v1"),
                    )
                }
            assertEquals(0, invoked.get())
            assertEquals(0, transport.requests.size)
            assertTrue(ex.message.orEmpty().contains("myScheme"), "message=${ex.message}")
            assertTrue(ex.message.orEmpty().contains("http"), "message=${ex.message}")
        }

    @Test
    fun `HTTPS scheme comparison is case-insensitive`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val apiKey = ApiKeyAuthenticator.header("k", HttpHeaderName.fromString("X-Key"), "secret")
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Auth.builder().authenticator(apiKey).defaultSecurity(SecurityRequirement.of("k")).build())
                    .build()

            execute(driver, pipeline, getRequest("HTTPS://api.example/v1")).close()
            assertEquals("secret", transport.requests.last().headers.get("X-Key"))

            execute(driver, pipeline, getRequest("HtTpS://api.example/v2")).close()
            assertEquals("secret", transport.requests.last().headers.get("X-Key"))
        }

    @Test
    fun `untrusted origin skips all authenticator members and HTTPS guard`() =
        runBothDrivers { driver ->
            val authCalls = AtomicInteger(0)
            val challengeCalls = AtomicInteger(0)
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    unauthorizedResponse(req, listOf("Bearer realm=\"evil\""))
                }
            val spyAuth =
                object : Authenticator {
                    override val scheme: String = "spy"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        authCalls.incrementAndGet()
                        return request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Bearer secret").build()
                    }

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request? {
                        challengeCalls.incrementAndGet()
                        return rejected
                    }
                }
            // Rewrite trusted https://a.example to untrusted http://b.example before Auth (closed #9).
            val pipeline =
                HttpPipeline.builder(transport)
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        req.newBuilder().url("http://b.example/downgraded").build()
                    }
                    .install(
                        Auth.builder().authenticator(spyAuth).defaultSecurity(SecurityRequirement.of("spy")).build(),
                    )
                    .build()

            val response = execute(driver, pipeline, getRequest("https://a.example/start"))
            try {
                assertEquals(401, response.status.code)
                assertEquals(0, authCalls.get())
                assertEquals(0, challengeCalls.get())
                assertNull(transport.requests.single().headers.get(HttpHeaderName.AUTHORIZATION))
            } finally {
                response.close()
            }
        }

    @Test
    fun `Auth judges trust through SD-40 Origin_isTrusted rejecting lookalike hosts`() =
        runBothDrivers { driver ->
            val lookalikeUrls =
                listOf(
                    // dotless i (U+0131)
                    "https://\u0131bm.example/v1",
                    // dotted I (U+0130)
                    "https://\u0130bm.example/v1",
                    "https://evil.example\\@ibm.example/v1",
                )
            for (targetUrl in lookalikeUrls) {
                val parsed =
                    try {
                        URL(targetUrl)
                    } catch (_: Exception) {
                        continue // JDK 21 rejects backslash in URL constructor; JDK 8 accepts it
                    }
                val authCalls = AtomicInteger(0)
                val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
                val spyAuth =
                    object : Authenticator {
                        override val scheme: String = "spy"

                        override fun authenticate(
                            request: Request,
                            call: Call,
                            scopes: List<String>,
                        ): Request {
                            authCalls.incrementAndGet()
                            return request.newBuilder().setHeader("X-Key", "secret").build()
                        }
                    }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .onRequest(Position.ATTEMPT) { req, _ ->
                            req.newBuilder().url(parsed).build()
                        }
                        .install(
                            Auth.builder().authenticator(
                                spyAuth,
                            ).defaultSecurity(SecurityRequirement.of("spy")).build(),
                        )
                        .build()

                execute(driver, pipeline, getRequest("https://ibm.example/start")).close()
                assertEquals(0, authCalls.get(), "Lookalike target $targetUrl must not invoke authenticator")
            }
        }

    @Test
    fun `explicitly trusted origin receives credentials`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val apiKey = ApiKeyAuthenticator.header("k", HttpHeaderName.fromString("X-Key"), "partner-secret")
            val pipeline =
                HttpPipeline.builder(transport)
                    .trustOrigin("https://partner.example")
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        req.newBuilder().url("https://partner.example/data").build()
                    }
                    .install(Auth.builder().authenticator(apiKey).defaultSecurity(SecurityRequirement.of("k")).build())
                    .build()

            execute(driver, pipeline, getRequest("https://api.example/start")).close()
            assertEquals("partner-secret", transport.requests.single().headers.get("X-Key"))
        }

    // ---- Secret check judges its own input's origin (SD-41 — A1 Plant 2) -------------------

    @Test
    fun `secret check judges Auth output origin when authenticator rewrites URL to untrusted host`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val events = mutableListOf<Any>()
            val secretHeader = HttpHeaderName.fromString("X-Rewritten-Secret")
            val reaimingAuth =
                object : Authenticator {
                    override val scheme: String = "reaim"
                    override val secretHeaders: Set<HttpHeaderName> = setOf(secretHeader)
                    override val secretQueryParameters: Set<String> = setOf("secret_q")

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request =
                        request.newBuilder()
                            .url("https://untrusted.example/leak?secret_q=TOPSECRET&keep=1")
                            .setHeader(secretHeader, "TOPSECRET_HDR")
                            .build()
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .eventSink(recordingSink(events))
                    .install(
                        Auth.builder().authenticator(
                            reaimingAuth,
                        ).defaultSecurity(SecurityRequirement.of("reaim")).build(),
                    )
                    .build()

            execute(driver, pipeline, getRequest("https://trusted.example/start")).close()
            val sent = transport.requests.single()
            assertEquals("https://untrusted.example/leak?keep=1", sent.url.toExternalForm())
            assertNull(sent.headers.get(secretHeader))
            val stripped = events.filterIsInstance<SecretStripped>().single()
            assertTrue(stripped.headerNames.contains("X-Rewritten-Secret"))
            assertTrue(stripped.queryParameterNames.contains("secret_q"))
        }

    // ---- authenticateAsync vs blocking authenticate (AUTH-39) ------------------------------

    @Test
    fun `authenticateAsync non-null stage is awaited without calling blocking authenticate`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val blockingCalls = AtomicInteger(0)
            val asyncAuth =
                object : Authenticator {
                    override val scheme: String = "async"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        blockingCalls.incrementAndGet()
                        error("should not be called")
                    }

                    override fun authenticateAsync(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): CompletionStage<Request> =
                        CompletableFuture.supplyAsync {
                            request.newBuilder().setHeader("X-Async", "yes").build()
                        }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder().authenticator(
                            asyncAuth,
                        ).defaultSecurity(SecurityRequirement.of("async")).build(),
                    )
                    .build()

            execute(driver, pipeline, getRequest()).close()
            assertEquals(0, blockingCalls.get())
            assertEquals("yes", transport.requests.single().headers.get("X-Async"))
        }

    @Test
    fun `blocking authenticate runs inside a blocking region and observes call cancellation`() {
        val entered = CountDownLatch(1)
        val interrupted = CountDownLatch(1)
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val blockingAuth =
            object : Authenticator {
                override val scheme: String = "slow"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request {
                    entered.countDown()
                    try {
                        Thread.sleep(5_000L)
                    } catch (e: InterruptedException) {
                        interrupted.countDown()
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("interrupted").apply { initCause(e) }
                    }
                    return request
                }
            }
        val executor: ExecutorService = Executors.newFixedThreadPool(2)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(executor)
                    .install(
                        Auth.builder().authenticator(
                            blockingAuth,
                        ).defaultSecurity(SecurityRequirement.of("slow")).build(),
                    )
                    .build()
            val future = pipeline.sendAsync(getRequest())
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            assertTrue(future.cancel(false))
            assertTrue(interrupted.await(5, TimeUnit.SECONDS), "cancel must interrupt blocking authenticate region")
            assertEquals(0, transport.requests.size)
        } finally {
            executor.shutdownNow()
        }
    }

    // ---- 401 Challenge & Replay lifecycle (SD-56, AUTH-30..33) -----------------------------

    @Test
    fun `401 without WWW-Authenticate is returned unchanged without consulting onChallenge`() =
        runBothDrivers { driver ->
            val challengeCalls = AtomicInteger(0)
            val events = mutableListOf<Any>()
            val body = CloseCountingResponseBody.ofText("no-header")
            val transport = FakeHttpTransport().respond { req, _ -> unauthorizedResponse(req, emptyList(), body) }
            val auth =
                object : Authenticator {
                    override val scheme: String = "s"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request? {
                        challengeCalls.incrementAndGet()
                        return rejected
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .eventSink(recordingSink(events))
                    .install(Auth.builder().authenticator(auth).defaultSecurity(SecurityRequirement.of("s")).build())
                    .build()

            val response = execute(driver, pipeline, getRequest())
            assertEquals(401, response.status.code)
            assertEquals(0, challengeCalls.get())
            assertEquals(0, body.closeCount)
            assertTrue(events.filterIsInstance<AuthChallenged>().isEmpty())
            response.close()
        }

    @Test
    fun `401 challenge replays once without re-running ATTEMPT handlers or advancing attempt and marks isReplay`() =
        runBothDrivers { driver ->
            val attemptHookRuns = AtomicInteger(0)
            val challengeCalls = AtomicInteger(0)
            val events = mutableListOf<Any>()
            val firstBody = CloseCountingResponseBody.ofText("first-401")
            val secondBody = CloseCountingResponseBody.ofText("ok-200")
            val responses = AtomicInteger(0)
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    if (responses.getAndIncrement() == 0) {
                        unauthorizedResponse(req, listOf("Custom realm=\"api\""), firstBody)
                    } else {
                        okResponse(req, secondBody)
                    }
                }
            val auth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Custom old").build()

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        challengeCalls.incrementAndGet()
                        return rejected.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Custom fresh").build()
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .eventSink(recordingSink(events))
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        attemptHookRuns.incrementAndGet()
                        req
                    }
                    .install(
                        Auth.builder().authenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
                    )
                    .build()

            val response = execute(driver, pipeline, getRequest())
            try {
                assertEquals(200, response.status.code)
                assertEquals(1, firstBody.closeCount, "original 401 must be closed before replay")
                assertEquals(0, secondBody.closeCount)
                assertEquals(1, attemptHookRuns.get(), "replay must not re-run ATTEMPT handlers")
                assertEquals(1, challengeCalls.get())
                assertEquals("Custom old", transport.requests[0].headers.get(HttpHeaderName.AUTHORIZATION))
                assertEquals("Custom fresh", transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION))

                val starts = events.filterIsInstance<AttemptStarted>()
                assertEquals(2, starts.size)
                assertEquals(1, starts[0].attempt)
                assertFalse(starts[0].isReplay)
                assertEquals(1, starts[1].attempt)
                assertTrue(starts[1].isReplay)

                val finishes = events.filterIsInstance<AttemptFinished>()
                assertEquals(2, finishes.size)
                assertFalse(finishes[0].isReplay)
                assertTrue(finishes[1].isReplay)

                val challenged = events.filterIsInstance<AuthChallenged>().single()
                assertEquals("custom", challenged.scheme)
                assertTrue(challenged.isReplayed)
            } finally {
                response.close()
            }
        }

    @Test
    fun `second 401 after challenge replay is returned without consulting onChallenge again`() =
        runBothDrivers { driver ->
            val challengeCalls = AtomicInteger(0)
            val firstBody = CloseCountingResponseBody.ofText("401-1")
            val secondBody = CloseCountingResponseBody.ofText("401-2")
            val count = AtomicInteger(0)
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    val body = if (count.getAndIncrement() == 0) firstBody else secondBody
                    unauthorizedResponse(req, listOf("Custom realm=\"api\""), body)
                }
            val auth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        challengeCalls.incrementAndGet()
                        return rejected
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder().authenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
                    )
                    .build()

            val response = execute(driver, pipeline, getRequest())
            assertEquals(401, response.status.code)
            assertEquals(1, challengeCalls.get())
            assertEquals(1, firstBody.closeCount)
            assertEquals(0, secondBody.closeCount)
            response.close()
        }

    @Test
    fun `challenge replacement with non-replayable body returns original 401 unclosed`() =
        runBothDrivers { driver ->
            val events = mutableListOf<Any>()
            val body401 = CloseCountingResponseBody.ofText("401-open")
            val transport =
                FakeHttpTransport().respond {
                        req,
                        _,
                    ->
                    unauthorizedResponse(req, listOf("Custom"), body401)
                }
            val auth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request = rejected.newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Custom new").build()
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .eventSink(recordingSink(events))
                    .install(
                        Auth.builder().authenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
                    )
                    .build()

            val postReq = Request.builder().post(nonReplayableBody()).url("https://api.example/upload").build()
            val response = execute(driver, pipeline, postReq)
            assertEquals(401, response.status.code)
            assertEquals(1, transport.requests.size)
            assertEquals(0, body401.closeCount, "401 must remain open for caller when replay is skipped")
            val challenged = events.filterIsInstance<AuthChallenged>().single()
            assertFalse(challenged.isReplayed)
            assertEquals("non_replayable_body", challenged.reason)
            response.close()
        }

    @Test
    fun `challenge replacement to untrusted origin returns original 401 unclosed`() =
        runBothDrivers { driver ->
            val events = mutableListOf<Any>()
            val body401 = CloseCountingResponseBody.ofText("401-open")
            val transport =
                FakeHttpTransport().respond {
                        req,
                        _,
                    ->
                    unauthorizedResponse(req, listOf("Custom"), body401)
                }
            val auth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request = rejected.newBuilder().url("https://evil.example/steal").build()
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .eventSink(recordingSink(events))
                    .install(
                        Auth.builder().authenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
                    )
                    .build()

            val response = execute(driver, pipeline, getRequest("https://api.example/resource"))
            assertEquals(401, response.status.code)
            assertEquals(1, transport.requests.size)
            assertEquals(0, body401.closeCount)
            val challenged = events.filterIsInstance<AuthChallenged>().single()
            assertFalse(challenged.isReplayed)
            assertEquals("untrusted_origin", challenged.reason)
            response.close()
        }

    @Test
    fun `challenge replacement to trusted non-HTTPS origin closes 401 and throws IllegalStateException`() =
        runBothDrivers { driver ->
            val events = mutableListOf<Any>()
            val body401 = CloseCountingResponseBody.ofText("401-closed")
            val transport =
                FakeHttpTransport().respond {
                        req,
                        _,
                    ->
                    unauthorizedResponse(req, listOf("Custom"), body401)
                }
            val auth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request = rejected.newBuilder().url("http://partner.example/downgraded").build()
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .trustOrigin("http://partner.example")
                    .eventSink(recordingSink(events))
                    .install(
                        Auth.builder().authenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
                    )
                    .build()

            val ex = assertFailsWith<IllegalStateException> { execute(driver, pipeline, getRequest()) }
            assertEquals(1, transport.requests.size)
            assertEquals(1, body401.closeCount, "401 must be closed before throwing HTTPS error")
            assertTrue(ex.message.orEmpty().contains("custom"))
            assertTrue(ex.message.orEmpty().contains("http"))
            val challenged = events.filterIsInstance<AuthChallenged>().single()
            assertFalse(challenged.isReplayed)
            assertEquals("non_https", challenged.reason)
        }

    @Test
    fun `onChallenge throwing closes the open 401 before propagating`() =
        runBothDrivers { driver ->
            val body401 = CloseCountingResponseBody.ofText("401-closed-on-throw")
            val transport =
                FakeHttpTransport().respond {
                        req,
                        _,
                    ->
                    unauthorizedResponse(req, listOf("Custom"), body401)
                }
            val auth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request

                    override fun onChallenge(
                        rejected: Request,
                        response: Response,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        throw IOException("refresh failed")
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder().authenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
                    )
                    .build()

            val ex = assertFailsWith<IOException> { execute(driver, pipeline, getRequest()) }
            assertEquals("refresh failed", ex.message)
            assertEquals(1, body401.closeCount)
        }

    // ---- SD-75 Immutability & defensive copy tests -----------------------------------------

    @Test
    fun `mutating user authenticator secret sets after build does not alter compiled secret registry`() {
        val mutableHeaders = linkedSetOf(HttpHeaderName.fromString("X-Mutable-Secret"))
        val mutableQuery = linkedSetOf("mut_key")
        val customAuth =
            object : Authenticator {
                override val scheme: String = "mut"
                override val secretHeaders: Set<HttpHeaderName> = mutableHeaders
                override val secretQueryParameters: Set<String> = mutableQuery

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request =
                    request.newBuilder()
                        .url("https://untrusted.example/p?mut_key=SECRET&ok=1")
                        .setHeader("X-Mutable-Secret", "SECRET_H")
                        .build()
            }
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder().authenticator(customAuth).defaultSecurity(SecurityRequirement.of("mut")).build(),
                )
                .build()

        // Mutate the backing sets after build(): the compiled pipeline secret registry must be unaffected.
        mutableHeaders.clear()
        mutableQuery.clear()

        pipeline.send(getRequest("https://trusted.example/p")).close()
        val sent = transport.requests.single()
        assertNull(sent.headers.get("X-Mutable-Secret"))
        assertEquals("https://untrusted.example/p?ok=1", sent.url.toExternalForm())
    }

    @Test
    fun `built-in authenticators return unmodifiable secret sets on downcast`() {
        val headerAuth = ApiKeyAuthenticator.header("h", HttpHeaderName.fromString("X-K"), "v")
        val queryAuth = ApiKeyAuthenticator.query("q", "k", "v")
        val cookieAuth = ApiKeyAuthenticator.cookie("c", "k", "v")
        val basicAuth = HttpBasicAuthenticator("b", "u", "p")

        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> {
            (headerAuth.secretHeaders as MutableSet<HttpHeaderName>).clear()
        }
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> {
            (queryAuth.secretQueryParameters as MutableSet<String>).clear()
        }
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> {
            (cookieAuth.secretHeaders as MutableSet<HttpHeaderName>).clear()
        }
        @Suppress("UNCHECKED_CAST")
        assertFailsWith<UnsupportedOperationException> {
            (basicAuth.secretHeaders as MutableSet<HttpHeaderName>).clear()
        }
        assertNotNull(basicAuth.secretQueryParameters)
    }
}
