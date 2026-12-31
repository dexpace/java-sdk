/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished
import org.dexpace.sdk.core.http.pipeline.events.AttemptStarted
import org.dexpace.sdk.core.http.pipeline.events.AuthChallenged
import org.dexpace.sdk.core.http.pipeline.events.CredentialRefreshed
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.awaitCondition
import org.dexpace.sdk.core.testing.recordingEventSink
import org.dexpace.sdk.core.testing.threadLocalPropagator
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Tests for the [Auth] plugin, [Authenticator] SPI, [ApiKeyAuthenticator],
 * [HttpBasicAuthenticator], [TokenRequest], [TokenCredential], and [HttpBearerAuthenticator]
 * across both synchronous (`send`) and asynchronous (`sendAsync`) drivers
 * (SD-43, SD-56, SD-57, SD-75, AUTH-1..11, AUTH-26, AUTH-28..45, CALL-15, XCUT-12, XCUT-14).
 */
class AuthTest {
    private enum class Driver {
        SYNC,
        ASYNC,
    }

    /** The paths a token fetch takes through a [TokenCredential] (AUTH-42). */
    private enum class FetchPath {
        /** `getToken`. */
        GET_TOKEN,

        /** `getTokenAsync` returning a stage already complete, so the fetch's callback runs inline. */
        GET_TOKEN_ASYNC_DONE,

        /** `getTokenAsync` returning a stage another thread completes once the fetch waits on it. */
        GET_TOKEN_ASYNC_LATER,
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
                        pipeline.sendAsync(request, options, executor).get(10, TimeUnit.SECONDS)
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

    private fun recordingSink(events: MutableList<Any>): EventSink = recordingEventSink(events)

    // ---- Alternative selection (AUTH-1..7, SD-56) -------------------------------------------

    @Test
    fun `selection picks first satisfiable alternative in requirement order`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val oauth = ApiKeyAuthenticator.header("oauth", HttpHeaderName.of("X-OAuth"), "oa-tok")
            val apiKey = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-Api-Key"), "ak-tok")
            val requirement = SecurityRequirement.of("oauth").or(SecurityRequirement.of("apiKey"))

            val bothPipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(apiKey)
                            .addAuthenticator(oauth)
                            .defaultSecurity(requirement)
                            .build(),
                    )
                    .build()
            execute(driver, bothPipeline, getRequest()).close()
            assertEquals("oa-tok", transport.requests.last().headers.get("X-OAuth"))
            assertNull(transport.requests.last().headers.get("X-Api-Key"))

            val onlyKeyPipeline =
                HttpPipeline.builder(transport)
                    .install(Auth.builder().addAuthenticator(apiKey).defaultSecurity(requirement).build())
                    .build()
            execute(driver, onlyKeyPipeline, getRequest()).close()
            assertEquals("ak-tok", transport.requests.last().headers.get("X-Api-Key"))
            assertNull(transport.requests.last().headers.get("X-OAuth"))
        }

    @Test
    fun `per-call security overrides defaultSecurity and never falls through when unsatisfiable`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val apiKey = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-Api-Key"), "k1")
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(apiKey)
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
                    .install(Auth.builder().addAuthenticator(tracking).defaultSecurity(requirement).build())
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
            val apiKey = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-Api-Key"), "k1")
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(Auth.builder().addAuthenticator(apiKey).build())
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
                    .install(Auth.builder().addAuthenticator(auth).build())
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

    // ---- Registration order (AUTH-40, SD-56) -----------------------------------------------

    @Test
    fun `authenticators in a multi-scheme alternative run in registration order not requirement key order`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val seenKeyBySigner = AtomicReference<String?>()
            val apiKey = ApiKeyAuthenticator.header("apiKey", HttpHeaderName.of("X-Api-Key"), "secret-key")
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
            val reqSecurity = SecurityRequirement.builder().addAlternative(alt).build()

            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(apiKey)
                            .addAuthenticator(hmacSigner)
                            .defaultSecurity(reqSecurity)
                            .build(),
                    )
                    .build()

            execute(driver, pipeline, getRequest()).close()
            assertEquals("secret-key", seenKeyBySigner.get())
            assertEquals("sig:secret-key", transport.requests.single().headers.get("X-Signature"))
        }

    @Test
    fun `an authenticator with a blank scheme registers and fails build`() {
        val blank =
            object : Authenticator {
                override val scheme: String = " "

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request = request
            }
        val builder = Auth.builder().addAuthenticator(blank)
        val failure = assertFailsWith<IllegalArgumentException> { builder.build() }
        assertEquals("Authenticator scheme must not be blank", failure.message)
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
        val sec = SecurityRequirement.builder().addAlternative(alt).build()
        val original = Auth.builder().addAuthenticator(firstV1).addAuthenticator(second).defaultSecurity(sec).build()
        val derived = original.newBuilder().addAuthenticator(firstV2).build()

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
            val headerAuth = ApiKeyAuthenticator.header("hKey", HttpHeaderName.of("X-Api-Key"), "hdr-val")
            val queryAuth = ApiKeyAuthenticator.query("qKey", "api_key", "q+val&1")
            val cookieAuth = ApiKeyAuthenticator.cookie("cKey", "session", "ck-val")
            assertEquals(setOf(HttpHeaderName.of("X-Api-Key")), headerAuth.secretHeaders)
            assertTrue(headerAuth.secretQueryParameters.isEmpty())
            assertTrue(queryAuth.secretHeaders.isEmpty())
            assertEquals(setOf("api_key"), queryAuth.secretQueryParameters)
            assertEquals(setOf(HttpHeaderName.COOKIE), cookieAuth.secretHeaders)
            assertTrue(cookieAuth.secretQueryParameters.isEmpty())
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(headerAuth)
                            .addAuthenticator(queryAuth)
                            .addAuthenticator(cookieAuth)
                            .build(),
                    )
                    .build()
            assertApiKeyPlacements(driver, pipeline, transport)
        }

    private fun assertApiKeyPlacements(
        driver: Driver,
        pipeline: HttpPipeline,
        transport: FakeHttpTransport,
    ) {
        val hOpts = RequestOptions.builder().security(SecurityRequirement.of("hKey")).build()
        val reqWithOldHeader = getRequest().newBuilder().addHeader("X-Api-Key", "stale").build()
        execute(driver, pipeline, reqWithOldHeader, hOpts).close()
        assertEquals(
            listOf("hdr-val"),
            transport.requests.last().headers.values(HttpHeaderName.of("X-Api-Key")),
        )
        val qOpts = RequestOptions.builder().security(SecurityRequirement.of("qKey")).build()
        execute(driver, pipeline, getRequest("https://api.example/items"), qOpts).close()
        assertEquals("https://api.example/items?api_key=q%2Bval%261", transport.requests.last().url.toExternalForm())
        execute(driver, pipeline, getRequest("https://api.example/items?a=1#frag"), qOpts).close()
        assertEquals(
            "https://api.example/items?a=1&api_key=q%2Bval%261#frag",
            transport.requests.last().url.toExternalForm(),
        )
        val cOpts = RequestOptions.builder().security(SecurityRequirement.of("cKey")).build()
        execute(driver, pipeline, getRequest(), cOpts).close()
        assertEquals("session=ck-val", transport.requests.last().headers.get(HttpHeaderName.COOKIE))
        val reqWithCookie = getRequest().newBuilder().addHeader(HttpHeaderName.COOKIE, "theme=dark").build()
        execute(driver, pipeline, reqWithCookie, cOpts).close()
        assertEquals("theme=dark; session=ck-val", transport.requests.last().headers.get(HttpHeaderName.COOKIE))
    }

    @Test
    fun `a query API key replaces the parameters of its name a URL already carries`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(ApiKeyAuthenticator.query("qKey", "api_key", "new"))
                            .defaultSecurity(SecurityRequirement.of("qKey"))
                            .build(),
                    ).build()
            val stamped =
                mapOf(
                    "?api_key=new" to "?api_key=new",
                    "?api_key=old&page=2" to "?page=2&api_key=new",
                    "?page=2&api%5Fkey=old&api_key#top" to "?page=2&api_key=new#top",
                    "?api_key=a&api_key=b" to "?api_key=new",
                    // Other names and every other byte stay as they were.
                    "?API_KEY=1&my_api_key=2&x=%zz&&y=a+b" to "?API_KEY=1&my_api_key=2&x=%zz&&y=a+b&api_key=new",
                    "?q=api_key" to "?q=api_key&api_key=new",
                )
            for ((before, after) in stamped) {
                val req = Request.builder().get().rewrittenUrl(URL("https://api.example/items$before")).build()
                execute(driver, pipeline, req, RequestOptions.EMPTY).close()
                assertEquals("https://api.example/items$after", transport.requests.last().url.toExternalForm())
            }
        }

    @Test
    fun `a query API key a server echoes in a redirect is sent once`() =
        runBothDrivers { driver ->
            val transport =
                FakeHttpTransport()
                    .enqueueSync { req, _ ->
                        okResponse(req).newBuilder()
                            .status(Status.FOUND)
                            .addHeader("Location", "https://api.example/moved?${req.url.query}")
                            .build()
                    }.respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(ApiKeyAuthenticator.query("qKey", "api_key", "new"))
                            .defaultSecurity(SecurityRequirement.of("qKey"))
                            .build(),
                    ).build()
            execute(driver, pipeline, getRequest("https://api.example/items?a=1"), RequestOptions.EMPTY).close()
            assertEquals("https://api.example/moved?a=1&api_key=new", transport.requests.last().url.toExternalForm())
        }

    @Test
    fun `HttpBasicAuthenticator encodes UTF-8 credentials up front and takes every pair RFC 7617 allows`() =
        runBothDrivers { driver ->
            // An API that takes its key as the user name wants an empty password.
            val pairs = listOf("aladdin" to "päss:word", " " to " ", "sk_test_123" to "")
            for ((user, password) in pairs) {
                val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .install(
                            Auth.builder()
                                .addAuthenticator(HttpBasicAuthenticator("basic", user, password))
                                .defaultSecurity(SecurityRequirement.of("basic"))
                                .build(),
                        )
                        .build()

                execute(driver, pipeline, getRequest(), RequestOptions.EMPTY).close()

                val expected =
                    "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
                assertEquals(expected, transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
            }
        }

    @Test
    fun `authenticator factories validate blank and empty arguments`() {
        val headerName = HttpHeaderName.of("X-Key")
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
        // RFC 7617 section 2: a user-id holding a colon is invalid (AUTH-14).
        assertFailsWith<IllegalArgumentException> { HttpBasicAuthenticator("s", "al:ice", "pw") }
    }

    @Test
    fun `authenticator toString and pipeline describe name scheme and placement without secrets`() {
        val headerAuth =
            ApiKeyAuthenticator.header(
                "hdrScheme",
                HttpHeaderName.of("X-Custom-Key"),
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
                        .addAuthenticator(headerAuth)
                        .addAuthenticator(queryAuth)
                        .addAuthenticator(cookieAuth)
                        .addAuthenticator(basicAuth)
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

    // ---- HTTPS x Trust table (SD-43, AUTH-28, AUTH-29) -------------------------------------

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
                        Auth.builder()
                            .addAuthenticator(auth)
                            .defaultSecurity(SecurityRequirement.of("myScheme"))
                            .build(),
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
            val apiKey = ApiKeyAuthenticator.header("k", HttpHeaderName.of("X-Key"), "secret")
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(apiKey)
                            .defaultSecurity(SecurityRequirement.of("k"))
                            .build(),
                    )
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
                        Auth.builder().addAuthenticator(spyAuth).defaultSecurity(SecurityRequirement.of("spy")).build(),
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
                            req.newBuilder().rewrittenUrl(parsed).build()
                        }
                        .install(
                            Auth.builder().addAuthenticator(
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
            val apiKey = ApiKeyAuthenticator.header("k", HttpHeaderName.of("X-Key"), "partner-secret")
            val pipeline =
                HttpPipeline.builder(transport)
                    .addTrustedOrigin("https://partner.example")
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        req.newBuilder().url("https://partner.example/data").build()
                    }
                    .install(
                        Auth.builder()
                            .addAuthenticator(apiKey)
                            .defaultSecurity(SecurityRequirement.of("k"))
                            .build(),
                    )
                    .build()

            execute(driver, pipeline, getRequest("https://api.example/start")).close()
            assertEquals("partner-secret", transport.requests.single().headers.get("X-Key"))
        }

    // ---- Secret check judges its own input's origin (SD-41) --------------------------------

    @Test
    fun `secret check judges Auth output origin when authenticator rewrites URL to untrusted host`() =
        runBothDrivers { driver ->
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val events = mutableListOf<Any>()
            val secretHeader = HttpHeaderName.of("X-Rewritten-Secret")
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
                    .addEventSink(recordingSink(events))
                    .install(
                        Auth.builder().addAuthenticator(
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
                        Auth.builder().addAuthenticator(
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
                        Auth.builder().addAuthenticator(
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
                    .addEventSink(recordingSink(events))
                    .install(Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("s")).build())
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
            val auth = replayingCustomAuth(challengeCalls)
            val pipeline =
                HttpPipeline.builder(transport)
                    .addEventSink(recordingSink(events))
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        attemptHookRuns.incrementAndGet()
                        req
                    }
                    .install(
                        Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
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
                assertChallengeReplayEvents(events)
            } finally {
                response.close()
            }
        }

    private fun replayingCustomAuth(challengeCalls: AtomicInteger): Authenticator =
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

    private fun assertChallengeReplayEvents(events: List<Any>) {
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
    }

    @Test
    fun `authenticators registered after the one that answers a challenge run again on its replacement`() =
        runBothDrivers { driver ->
            val fetches = AtomicInteger()
            val bearer =
                HttpBearerAuthenticator("oauth", { _, _ -> BearerToken("tok${fetches.incrementAndGet()}", null) })
            val signature = HttpHeaderName.of("Signature")
            val signer =
                object : Authenticator {
                    override val scheme: String = "signature"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        val signed = request.headers.get(HttpHeaderName.AUTHORIZATION)
                        return request.newBuilder().addHeader(signature.rawName, "over $signed").build()
                    }
                }
            val transport =
                FakeHttpTransport()
                    .enqueueSync { req, _ -> unauthorizedResponse(req, listOf("Bearer error=\"invalid_token\"")) }
                    .respond { req, _ -> okResponse(req) }
            val auth =
                Auth.builder()
                    .addAuthenticator(bearer)
                    .addAuthenticator(ApiKeyAuthenticator.cookie("session", "sid", "v"))
                    .addAuthenticator(signer)
                    .defaultSecurity(
                        SecurityRequirement.builder()
                            .addAlternative(
                                listOf("oauth", "session", "signature").associateWith { emptyList<String>() },
                            )
                            .build(),
                    ).build()
            val pipeline = HttpPipeline.builder(transport).install(auth).build()

            execute(driver, pipeline, getRequest()).use { assertEquals(200, it.status.code) }

            val replay = transport.requests[1].headers
            assertEquals("Bearer tok2", replay.get(HttpHeaderName.AUTHORIZATION))
            assertEquals(listOf("over Bearer tok2"), replay.values(signature))
            assertEquals(listOf("sid=v"), replay.values(HttpHeaderName.COOKIE))
        }

    @Test
    fun `an authenticator that fails on a challenge's replacement closes the open 401`() =
        runBothDrivers { driver ->
            val events = mutableListOf<Any>()
            val body401 = CloseCountingResponseBody.ofText("401-closed-on-throw")
            val transport =
                FakeHttpTransport().respond { req, _ -> unauthorizedResponse(req, listOf("Custom"), body401) }
            val runs = AtomicInteger()
            val failing =
                object : Authenticator {
                    override val scheme: String = "signature"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = if (runs.incrementAndGet() == 1) request else throw IOException("no key")
                }
            val auth =
                Auth.builder()
                    .addAuthenticator(replayingCustomAuth(AtomicInteger()))
                    .addAuthenticator(failing)
                    .defaultSecurity(
                        SecurityRequirement.builder()
                            .addAlternative(mapOf("custom" to emptyList(), "signature" to emptyList()))
                            .build(),
                    ).build()
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .addEventSink(recordingSink(events))
                    .install(auth)
                    .build()

            val ex =
                org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> {
                    execute(
                        driver,
                        pipeline,
                        getRequest(),
                    )
                }
            assertEquals("no key", ex.message)
            assertEquals(1, transport.requests.size)
            assertEquals(1, body401.closeCount)
            assertEquals("error", events.filterIsInstance<AuthChallenged>().single().reason)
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
                        Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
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
                    .addEventSink(recordingSink(events))
                    .install(
                        Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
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
                    .addEventSink(recordingSink(events))
                    .install(
                        Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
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
                    .addTrustedOrigin("http://partner.example")
                    .addEventSink(recordingSink(events))
                    .install(
                        Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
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
                    .remove(Retry.ID)
                    .install(
                        Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
                    )
                    .build()

            val ex =
                org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> {
                    execute(
                        driver,
                        pipeline,
                        getRequest(),
                    )
                }
            assertEquals("refresh failed", ex.message)
            assertEquals(1, body401.closeCount)
        }

    // ---- SD-75 Immutability & defensive copy tests -----------------------------------------

    @Test
    fun `mutating user authenticator secret sets after build does not alter compiled secret registry`() {
        val mutableHeaders = linkedSetOf(HttpHeaderName.of("X-Mutable-Secret"))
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
                    Auth.builder().addAuthenticator(customAuth).defaultSecurity(SecurityRequirement.of("mut")).build(),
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
        val headerAuth = ApiKeyAuthenticator.header("h", HttpHeaderName.of("X-K"), "v")
        val queryAuth = ApiKeyAuthenticator.query("q", "k", "v")
        val cookieAuth = ApiKeyAuthenticator.cookie("c", "k", "v")
        val basicAuth = HttpBasicAuthenticator("b", "u", "p")

        assertFailsWith<UnsupportedOperationException> {
            (headerAuth.secretHeaders as MutableSet<HttpHeaderName>).clear()
        }
        assertFailsWith<UnsupportedOperationException> {
            (queryAuth.secretQueryParameters as MutableSet<String>).clear()
        }
        assertFailsWith<UnsupportedOperationException> {
            (cookieAuth.secretHeaders as MutableSet<HttpHeaderName>).clear()
        }
        assertFailsWith<UnsupportedOperationException> {
            (basicAuth.secretHeaders as MutableSet<HttpHeaderName>).clear()
        }
        assertNotNull(basicAuth.secretQueryParameters)
    }

    // ---- A2: TokenRequest immutability & value equality (SD-57, SD-75, AUTH-43) ------------

    @Test
    fun `TokenRequest copies input scopes defensively rejects downcast mutation and compares by value`() {
        val input = mutableListOf("read", "write")
        val req1 = TokenRequest.of(input)
        val req2 = TokenRequest.of(listOf("read", "write"))
        val req3 = TokenRequest.of(listOf("write", "read"))

        // Mutating caller's input list must not alter TokenRequest.
        input.add("admin")
        assertEquals(listOf("read", "write"), req1.scopes)
        assertEquals(req1, req2)
        assertEquals(req1.hashCode(), req2.hashCode())
        assertNotEquals(req1, req3)
        assertTrue(req1.toString().contains("read"))

        // SD-75 downcast-and-mutate check on TokenRequest.scopes.
        assertFailsWith<UnsupportedOperationException> {
            (req1.scopes as MutableList<String>).add("mutated")
        }
        assertEquals(listOf("read", "write"), req1.scopes)

        val empty = TokenRequest.of(emptyList())
        assertTrue(empty.scopes.isEmpty())
    }

    @Test
    fun `HttpBearerAuthenticator validates arguments and redacts token in toString and describe`() {
        val cred = TokenCredential { _, _ -> BearerToken("SECRET_BEARER_TOK_99", null) }
        assertFailsWith<IllegalArgumentException> { HttpBearerAuthenticator(" ", cred) }
        assertFailsWith<IllegalArgumentException> {
            HttpBearerAuthenticator("bearer", cred, Duration.ofSeconds(-1))
        }

        val bearer = HttpBearerAuthenticator("oauth2", cred)
        assertTrue(bearer.toString().contains("oauth2"))
        assertTrue(bearer.toString().contains("Authorization"))
        assertFalse(bearer.toString().contains("SECRET_BEARER_TOK_99"))

        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth2"))
                        .build(),
                )
                .build()
        val described = pipeline.describe()
        assertTrue(described.contains("oauth2"))
        assertFalse(described.contains("SECRET_BEARER_TOK_99"))
    }

    // ---- A2: Bearer expiry, refreshAhead, pause windows via pipeline ManualClock ------------

    @Test
    fun `bearer cache reads call pipeline ManualClock for expiry refreshAhead and failure pause`() =
        runBothDrivers { driver ->
            val fixture = BearerClockFixture(driver)
            try {
                fixture.assertFreshAndAheadRefresh()
                fixture.assertFailurePauseAndExpiry()
            } finally {
                fixture.close()
            }
        }

    private inner class BearerClockFixture(
        private val driver: Driver,
    ) {
        // ManualClock starts at Instant.EPOCH (far from Clock.SYSTEM) so reading Clock.SYSTEM
        // fails immediately.
        private val clock = ManualClock(Instant.EPOCH)
        private val fetches = AtomicInteger(0)
        private val failedFetches = AtomicInteger(0)
        private val events = CopyOnWriteArrayList<Any>()
        private val aheadRefreshed = CountDownLatch(1)
        private val failRefresh = AtomicReference<Boolean>(false)
        private val cred =
            TokenCredential { _, _ ->
                val shouldFail = failRefresh.get()
                val n = fetches.incrementAndGet()
                if (shouldFail) {
                    failedFetches.incrementAndGet()
                    throw IOException("token endpoint down #$n")
                }
                BearerToken("tok-$n", clock.now().plusSeconds(120))
            }
        private val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(30))
        private val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        private val executor = Executors.newFixedThreadPool(2)
        private val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .executor(executor)
                .addEventSink(
                    object : EventSink {
                        override fun observes(definition: EventDefinition<*>): Boolean = true

                        override fun <T : Any> accept(
                            definition: EventDefinition<T>,
                            payload: T,
                            callId: Long,
                        ) {
                            events.add(payload)
                            if (payload is CredentialRefreshed && payload.isProactive) {
                                aheadRefreshed.countDown()
                            }
                        }
                    },
                )
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth", "s1"))
                        .build(),
                )
                .build()

        fun assertFreshAndAheadRefresh() {
            // Cold fetch at EPOCH -> token expires at EPOCH+120s.
            execute(driver, pipeline, getRequest()).close()
            assertEquals(1, fetches.get())
            assertEquals("Bearer tok-1", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))

            // Fresh zone (EPOCH+60s, >30s left): zero fetches, authenticateAsync returns done stage.
            clock.advance(Duration.ofSeconds(60))
            val clockCall = Call(id = 1L, options = RequestOptions.EMPTY, clock = clock)
            val cachedStage = bearer.authenticateAsync(getRequest(), clockCall, listOf("s1")).toCompletableFuture()
            assertTrue(cachedStage.isDone)
            execute(driver, pipeline, getRequest()).close()
            assertEquals(1, fetches.get())

            // Inside refreshAhead (EPOCH+100s, 20s left < 30s): stamps tok-1 and starts 1 detached refresh.
            clock.advance(Duration.ofSeconds(40))
            execute(driver, pipeline, getRequest()).close()
            assertTrue(aheadRefreshed.await(5, TimeUnit.SECONDS), "ahead-of-expiry CredentialRefreshed event")
            assertEquals(2, fetches.get())
            val refreshedEvents = events.filterIsInstance<CredentialRefreshed>()
            assertTrue(refreshedEvents.any { it.scheme == "oauth" && !it.isProactive })
            assertTrue(refreshedEvents.any { it.scheme == "oauth" && it.isProactive })

            // Next call stamps tok-2 (expires at EPOCH+220s).
            execute(driver, pipeline, getRequest()).close()
            assertEquals("Bearer tok-2", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
        }

        fun assertFailurePauseAndExpiry() {
            // 1,000 calls inside refreshAhead make ONE ahead-refresh attempt per 3s pause (AUTH-44).
            failRefresh.set(true)
            clock.advance(Duration.ofSeconds(100))
            val beforeBurst = fetches.get()
            repeat(1_000) {
                pipeline.send(getRequest()).close()
            }
            // Polling hasInFlight is required here (#606) because BearerTokenCache.onFetchFailure
            // exposes no test hook when a failed detached refresh clears inFlight and installs its pause.
            awaitCondition("first failed ahead refresh cleared from inFlight") {
                failedFetches.get() == 1 && !bearer.hasInFlight(listOf("s1"))
            }
            assertEquals(beforeBurst + 1, fetches.get())

            // Advance to EPOCH+218s (past previous 3s pause): triggers one more failed refresh until EPOCH+221s.
            clock.advance(Duration.ofSeconds(18))
            pipeline.send(getRequest()).close()
            // Polling hasInFlight is required here (#606) for the same reason: no hook fires when
            // the failed detached refresh finishes clearing inFlight.
            awaitCondition("second failed ahead refresh cleared from inFlight") {
                failedFetches.get() == 2 && !bearer.hasInFlight(listOf("s1"))
            }
            assertEquals(beforeBurst + 2, fetches.get())

            // Advance to EPOCH+220.5s (past expiry 220s, inside 221s pause): expired caller MUST fetch (AUTH-44).
            failRefresh.set(false)
            clock.advance(Duration.ofMillis(2_500))
            execute(driver, pipeline, getRequest()).close()
            assertEquals(beforeBurst + 3, fetches.get())
            assertEquals(
                "Bearer tok-${beforeBurst + 3}",
                transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION),
            )
        }

        fun close() {
            executor.shutdownNow()
        }
    }

    @Test
    fun `authenticateAsync returns completed stage when a valid token is cached`() {
        val clock = ManualClock(Instant.EPOCH)
        val cred = TokenCredential { _, _ -> BearerToken("cached-tok", clock.now().plusSeconds(300)) }
        val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(30))
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        pipeline.send(getRequest()).close()
        val fakeCall = Call(id = 1L, options = RequestOptions.EMPTY, clock = clock)
        val stage = bearer.authenticateAsync(getRequest(), fakeCall, emptyList()).toCompletableFuture()
        assertTrue(stage.isDone, "Valid cached token must return an already-completed stage")
        assertEquals("Bearer cached-tok", stage.join().headers.get(HttpHeaderName.AUTHORIZATION))
    }

    @Test
    fun `with no executor a failed refresh ahead of expiry leaves caller the still-valid token`() {
        val clock = ManualClock(Instant.EPOCH)
        val fetches = AtomicInteger(0)
        val cred =
            TokenCredential { _, _ ->
                if (fetches.incrementAndGet() == 1) {
                    BearerToken("valid-tok", clock.now().plusSeconds(60))
                } else {
                    throw IOException("endpoint unavailable")
                }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(30))
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        pipeline.send(getRequest()).close()
        assertEquals("Bearer valid-tok", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))

        // Inside refreshAhead (45s elapsed, 15s left): inline refresh fails, caller still stamps valid-tok.
        clock.advance(Duration.ofSeconds(45))
        pipeline.send(getRequest()).close()
        assertEquals(2, fetches.get())
        assertEquals("Bearer valid-tok", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
    }

    @Test
    fun `a failed refresh ahead of expiry pauses a refresh that passed the pause check before it failed`() {
        // AUTH-44: after an ahead-of-expiry refresh fails, no other one starts for refreshAhead / 10.
        // With no executor each stage refreshes when it runs, so two callers inside refreshAhead
        // can both find no pause and no refresh in flight; the second must still see the pause.
        val clock = ManualClock(Instant.EPOCH)
        val fetches = AtomicInteger(0)
        val cred =
            TokenCredential { _, _ ->
                when (fetches.incrementAndGet()) {
                    1 -> BearerToken("valid-tok", clock.now().plusSeconds(60))
                    2 -> throw IOException("endpoint unavailable")
                    else -> BearerToken("fresh-tok", clock.now().plusSeconds(60))
                }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(30))

        fun newCall(): Call = Call(id = 1L, options = RequestOptions.EMPTY, clock = clock)

        assertEquals("Bearer valid-tok", stampedAuthorization(bearer, newCall()))
        clock.advance(Duration.ofSeconds(45))
        val first = bearer.authenticateAsync(getRequest(), newCall(), emptyList()).toCompletableFuture()
        val second = bearer.authenticateAsync(getRequest(), newCall(), emptyList()).toCompletableFuture()
        assertEquals("Bearer valid-tok", first.join().headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals(2, fetches.get())
        assertEquals("Bearer valid-tok", second.join().headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals(2, fetches.get(), "a refresh must not start inside the pause")

        // A blocking caller inside the pause does not refresh either; one after it does.
        clock.advance(Duration.ofMillis(2_999))
        assertEquals("Bearer valid-tok", stampedAuthorization(bearer, newCall()))
        assertEquals(2, fetches.get())
        clock.advance(Duration.ofMillis(1))
        assertEquals("Bearer fresh-tok", stampedAuthorization(bearer, newCall()))
        assertEquals(3, fetches.get())
    }

    @Test
    fun `an ahead refresh failing after its own call was cancelled ends that call and pauses no later refresh`() {
        // A failure on a cancelled call is the call's: it ends that call with the cancellation
        // rather than fall back to the still-valid token. AUTH-44's pause answers a failing token
        // endpoint, and this failure says nothing about the endpoint, so the next caller inside
        // refreshAhead refreshes at once.
        val clock = ManualClock(Instant.EPOCH)
        val fetches = AtomicInteger(0)
        val runningCall = AtomicReference<Call>()
        val cred =
            TokenCredential { _, _ ->
                when (fetches.incrementAndGet()) {
                    1 -> BearerToken("valid-tok", clock.now().plusSeconds(60))
                    2 -> {
                        runningCall.get().cancel()
                        throw IOException("connection closed")
                    }
                    else -> BearerToken("fresh-tok", clock.now().plusSeconds(60))
                }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(30))

        fun newCall(): Call = Call(id = 1L, options = RequestOptions.EMPTY, clock = clock).also { runningCall.set(it) }

        assertEquals("Bearer valid-tok", stampedAuthorization(bearer, newCall()))
        clock.advance(Duration.ofSeconds(45))
        assertFailsWith<InterruptedIOException> { bearer.authenticate(getRequest(), newCall(), emptyList()) }
        assertEquals(2, fetches.get())

        assertEquals("Bearer fresh-tok", stampedAuthorization(bearer, newCall()))
        assertEquals(3, fetches.get())
    }

    @Test
    fun `an InterruptedIOException from the token endpoint on Call NONE falls back to the still-valid token`() {
        // AUTH-44: a failed ahead-of-expiry refresh leaves the caller its still-valid token. On
        // Call.NONE an InterruptedIOException with the thread not interrupted is the endpoint's
        // (such as an HTTP client's timeout), not the caller's, so it does not end the call.
        val fetches = AtomicInteger(0)
        val cred =
            TokenCredential { _, _ ->
                if (fetches.incrementAndGet() == 1) {
                    BearerToken("valid-tok", Instant.now().plusSeconds(600))
                } else {
                    throw InterruptedIOException("timeout")
                }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(900))

        assertEquals("Bearer valid-tok", stampedAuthorization(bearer, Call.NONE))
        assertEquals("Bearer valid-tok", stampedAuthorization(bearer, Call.NONE))
        assertEquals(2, fetches.get())
        assertFalse(Thread.currentThread().isInterrupted)
    }

    private fun stampedAuthorization(
        bearer: HttpBearerAuthenticator,
        call: Call,
    ): String? = bearer.authenticate(getRequest(), call, emptyList()).headers.get(HttpHeaderName.AUTHORIZATION)

    @Test
    fun `expired token or throwing credential is rejected and never cached`() =
        runBothDrivers { driver ->
            val clock = ManualClock(Instant.EPOCH)
            val fetches = AtomicInteger(0)
            val cred =
                TokenCredential { _, _ ->
                    when (fetches.incrementAndGet()) {
                        1 -> BearerToken("already-expired", clock.now().minusSeconds(1))
                        2 -> throw IOException("transient failure")
                        else -> BearerToken("good-tok", clock.now().plusSeconds(600))
                    }
                }
            val bearer = HttpBearerAuthenticator("oauth", cred)
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .clock(clock)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            assertFailsWith<IllegalStateException> { execute(driver, pipeline, getRequest()) }
            org.dexpace.sdk.core.testing.assertFailsOnWire<IOException> { execute(driver, pipeline, getRequest()) }
            execute(driver, pipeline, getRequest()).close()
            assertEquals(3, fetches.get())
            assertEquals("Bearer good-tok", transport.requests.single().headers.get(HttpHeaderName.AUTHORIZATION))
        }

    @Test
    fun `token expiring within refreshAhead is accepted at fetch time because validation uses no margin`() {
        val clock = ManualClock(Instant.EPOCH)
        val cred = TokenCredential { _, _ -> BearerToken("short-lived", clock.now().plusSeconds(10)) }
        val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(30))
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        pipeline.send(getRequest()).use { assertEquals(200, it.status.code) }
        assertEquals("Bearer short-lived", transport.requests.single().headers.get(HttpHeaderName.AUTHORIZATION))
    }

    @Test
    fun `valid cached token read takes no lock while another scope key fetch is blocked`() {
        val keyBBlocked = CountDownLatch(1)
        val releaseKeyB = CountDownLatch(1)
        val cred =
            TokenCredential { req, _ ->
                if (req.scopes == listOf("keyB")) {
                    keyBBlocked.countDown()
                    releaseKeyB.await(10, TimeUnit.SECONDS)
                }
                BearerToken("tok-${req.scopes.first()}", null)
            }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(executor)
                    .install(Auth.builder().addAuthenticator(bearer).build())
                    .build()

            val optsA = RequestOptions.builder().security(SecurityRequirement.of("oauth", "keyA")).build()
            val optsB = RequestOptions.builder().security(SecurityRequirement.of("oauth", "keyB")).build()
            pipeline.send(getRequest(), optsA).close()

            val keyBFuture = pipeline.sendAsync(getRequest(), optsB)
            assertTrue(keyBBlocked.await(5, TimeUnit.SECONDS))

            // While keyB is blocked mid-fetch, cached keyA reads complete immediately without blocking.
            repeat(16) {
                pipeline.send(getRequest(), optsA).use { resp ->
                    assertEquals("Bearer tok-keyA", resp.request.headers.get(HttpHeaderName.AUTHORIZATION))
                }
            }
            releaseKeyB.countDown()
            keyBFuture.get(5, TimeUnit.SECONDS).close()
        } finally {
            releaseKeyB.countDown()
            executor.shutdownNow()
        }
    }

    // ---- Single-flight concurrency (SD-57, CALL-15, XCUT-12) -------------------------------

    @Test
    fun `single-flight token fetch serves 32 concurrent callers with one fetch across 10 runs`() {
        val threadCount = 32
        repeat(10) { runIndex ->
            val fetches = AtomicInteger(0)
            val cred =
                TokenCredential { _, _ ->
                    val n = fetches.incrementAndGet()
                    Thread.sleep(15)
                    BearerToken("sf-$runIndex-$n", null)
                }
            val bearer = HttpBearerAuthenticator("oauth", cred)
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipelineExecutor = Executors.newFixedThreadPool(4)
            val callerPool = Executors.newFixedThreadPool(threadCount)
            try {
                val pipeline =
                    HttpPipeline.builder(transport)
                        .executor(pipelineExecutor)
                        .install(
                            Auth.builder()
                                .addAuthenticator(bearer)
                                .defaultSecurity(SecurityRequirement.of("oauth", "read"))
                                .build(),
                        )
                        .build()
                val barrier = CyclicBarrier(threadCount)
                val results =
                    (0 until threadCount).map { idx ->
                        callerPool.submit<String> {
                            barrier.await(5, TimeUnit.SECONDS)
                            val resp =
                                if (idx % 2 == 0) {
                                    pipeline.send(getRequest())
                                } else {
                                    pipeline.sendAsync(getRequest()).join()
                                }
                            resp.close()
                            resp.request.headers.get(HttpHeaderName.AUTHORIZATION).orEmpty()
                        }
                    }
                val stamped = results.map { it.get(10, TimeUnit.SECONDS) }.toSet()
                assertEquals(1, fetches.get(), "run $runIndex must perform exactly one token fetch")
                assertEquals(setOf("Bearer sf-$runIndex-1"), stamped)
            } finally {
                callerPool.shutdownNow()
                pipelineExecutor.shutdownNow()
            }
        }
    }

    // ---- A2: Scope key sharing & bounded 64-key approximate LRU (AUTH-43, XCUT-14) ---------

    @Test
    fun `equal scope lists share one fetch and 65th distinct scope key evicts least recently used`() {
        val fetches = AtomicInteger(0)
        val fetchedScopes = CopyOnWriteArrayList<List<String>>()
        val cred =
            TokenCredential { req, _ ->
                fetches.incrementAndGet()
                fetchedScopes.add(req.scopes)
                BearerToken("tok-${req.scopes.joinToString("-")}", null)
            }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Auth.builder().addAuthenticator(bearer).build())
                .build()

        // Equal scope lists share one fetch.
        val optsA = RequestOptions.builder().security(SecurityRequirement.of("oauth", "s0", "common")).build()
        pipeline.send(getRequest(), optsA).close()
        pipeline.send(getRequest(), optsA).close()
        assertEquals(1, fetches.get())

        // Insert keys 1..63 (total 64 keys in cache: key 0 is oldest).
        for (i in 1 until 64) {
            val opts = RequestOptions.builder().security(SecurityRequirement.of("oauth", "s$i")).build()
            pipeline.send(getRequest(), opts).close()
        }
        assertEquals(64, bearer.cacheSize())

        // Touch key 0 so key 1 becomes the least recently used.
        pipeline.send(getRequest(), optsA).close()
        assertEquals(64, fetches.get())

        // Insert 65th distinct key ("s64"): cache stays bounded at 64, key 1 is evicted, key 0 remains!
        val opts64 = RequestOptions.builder().security(SecurityRequirement.of("oauth", "s64")).build()
        pipeline.send(getRequest(), opts64).close()
        assertEquals(64, bearer.cacheSize())
        assertEquals(65, fetches.get())

        // Key 0 is still cached (no fetch).
        pipeline.send(getRequest(), optsA).close()
        assertEquals(65, fetches.get())

        // Key 1 was evicted and must refetch.
        val opts1 = RequestOptions.builder().security(SecurityRequirement.of("oauth", "s1")).build()
        pipeline.send(getRequest(), opts1).close()
        assertEquals(66, fetches.get())
        assertEquals(64, bearer.cacheSize())
    }

    @Test
    fun `concurrent insert burst converges to hard cap of 64 entries`() {
        val cred = TokenCredential { req, _ -> BearerToken("t-${req.scopes.first()}", null) }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Auth.builder().addAuthenticator(bearer).build())
                .build()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val futures =
                (0 until 200).map { i ->
                    pool.submit {
                        val opts = RequestOptions.builder().security(SecurityRequirement.of("oauth", "k$i")).build()
                        pipeline.send(getRequest(), opts).close()
                    }
                }
            for (f in futures) {
                f.get(10, TimeUnit.SECONDS)
            }
            assertTrue(bearer.cacheSize() <= 64, "cacheSize=${bearer.cacheSize()} must not exceed 64")
        } finally {
            pool.shutdownNow()
        }
    }

    // ---- Detached fetch outliving starter & cancelled on last waiter -----------------------

    @Test
    fun `detached fetch outlives starter deadline while another waiter remains and cancels when last waiter leaves`() {
        val fetchStarted = CountDownLatch(1)
        val releaseFetch = CountDownLatch(1)
        val fetches = AtomicInteger(0)
        val bearer = HttpBearerAuthenticator("oauth", countingTokenCredential("det", fetches))
        val transport = gatedTokenTransport(fetchStarted, releaseFetch)
        val executor = Executors.newFixedThreadPool(4)
        val scheduler: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(executor)
                    .scheduler(scheduler)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            val starterFuture =
                pipeline.sendAsync(
                    getRequest("https://api.example/resource-1"),
                    RequestOptions.builder().timeout(Duration.ofMillis(250)).build(),
                )
            assertTrue(fetchStarted.await(5, TimeUnit.SECONDS))

            val waiterFuture =
                pipeline.sendAsync(
                    getRequest("https://api.example/resource-2"),
                    RequestOptions.builder().timeout(Duration.ofSeconds(10)).build(),
                )
            // Polling activeWaiterCount is required here (#606) because BearerTokenCache exposes
            // no test hook when a second waiter attaches to an in-flight fetch.
            awaitCondition("second waiter attached to in-flight fetch") {
                bearer.activeWaiterCount(emptyList()) == 2
            }

            val starterErr = assertFailsWith<Throwable> { starterFuture.get(5, TimeUnit.SECONDS) }
            org.dexpace.sdk.core.testing.unwrapWireCause<DeadlineExceededException>(Futures.unwrap(starterErr))

            releaseFetch.countDown()
            waiterFuture.get(5, TimeUnit.SECONDS).use { waiterResp ->
                assertEquals(200, waiterResp.status.code)
                assertEquals("Bearer det-1", waiterResp.request.headers.get(HttpHeaderName.AUTHORIZATION))
            }
            assertEquals(1, fetches.get(), "Detached fetch must outlive starter and make only one token request")
        } finally {
            scheduler.shutdownNow()
            executor.shutdownNow()
        }
    }

    private fun countingTokenCredential(
        prefix: String,
        fetches: AtomicInteger,
    ): TokenCredential =
        TokenCredential { _, sender ->
            val n = fetches.incrementAndGet()
            val resp = sender.send(Request.builder().get().url("https://api.example/token/$n").build())
            resp.use { BearerToken("$prefix-$n", null) }
        }

    private fun gatedTokenTransport(
        fetchStarted: CountDownLatch,
        releaseFetch: CountDownLatch,
    ): FakeHttpTransport =
        FakeHttpTransport().respond { req, _ ->
            if (req.url.path.startsWith("/token/")) {
                fetchStarted.countDown()
                releaseFetch.await(10, TimeUnit.SECONDS)
            }
            okResponse(req)
        }

    @Test
    fun `detached fetch is cancelled when its last waiter leaves and next caller starts a new fetch`() {
        val fetch1Entered = CountDownLatch(1)
        val fetch1Aborted = CountDownLatch(1)
        val fetches = AtomicInteger(0)
        val cred =
            TokenCredential { _, sender ->
                val n = fetches.incrementAndGet()
                val resp = sender.send(Request.builder().get().url("https://api.example/token/$n").build())
                resp.use { BearerToken("tok-$n", null) }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (req.url.path == "/token/1") {
                    call.onAbort { fetch1Aborted.countDown() }
                    fetch1Entered.countDown()
                    call.sleep(Duration.ofSeconds(10))
                }
                okResponse(req)
            }
        val executor = Executors.newFixedThreadPool(4)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(executor)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            val f1 = pipeline.sendAsync(getRequest("https://api.example/r1"))
            assertTrue(fetch1Entered.await(5, TimeUnit.SECONDS))
            val f2 = pipeline.sendAsync(getRequest("https://api.example/r2"))
            // Polling activeWaiterCount is required here (#606) because BearerTokenCache exposes
            // no test hook when a second waiter attaches to an in-flight fetch.
            awaitCondition("second waiter attached to in-flight fetch") {
                bearer.activeWaiterCount(emptyList()) == 2
            }

            // Cancelling f1 leaves f2 waiting, so fetch 1 is NOT aborted yet.
            assertTrue(f1.cancel(false))
            assertFalse(fetch1Aborted.await(100, TimeUnit.MILLISECONDS))

            // Cancelling f2 (the last waiter) cancels fetch 1 and its side HTTP request!
            assertTrue(f2.cancel(false))
            assertTrue(fetch1Aborted.await(5, TimeUnit.SECONDS), "Last waiter leaving must cancel detached fetch")

            // Next caller starts a brand-new fetch 2 and succeeds.
            val r3 = pipeline.sendAsync(getRequest("https://api.example/r3")).get(5, TimeUnit.SECONDS)
            try {
                assertEquals(200, r3.status.code)
                assertEquals("Bearer tok-2", r3.request.headers.get(HttpHeaderName.AUTHORIZATION))
            } finally {
                r3.close()
            }
            assertEquals(2, fetches.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `an abandoned getTokenAsync fetch aborts its token request`() {
        val tokenRequestSent = CountDownLatch(1)
        val tokenRequestAborted = CountDownLatch(1)
        val cred =
            asyncTokenCredential(AtomicInteger(0)) { sender ->
                val tokenRequest = getRequest("https://api.example/token")
                sender.sendAsync(tokenRequest, { resp -> BearerToken(resp.body!!.string(), null) })
            }
        val transport =
            FakeHttpTransport(nonBlocking = true).enqueueHandler { _, call ->
                call.onAbort { tokenRequestAborted.countDown() }
                tokenRequestSent.countDown()
                CompletableFuture()
            }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(executor)
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", cred))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            val onlyWaiter = pipeline.sendAsync(getRequest())
            assertTrue(tokenRequestSent.await(5, TimeUnit.SECONDS))
            assertTrue(onlyWaiter.cancel(false))

            // No thread is inside the fetch, so only cancelling its sender can end the request (AUTH-42).
            assertTrue(tokenRequestAborted.await(5, TimeUnit.SECONDS), "the token request must be aborted")
            assertEquals(1, transport.requestCount)
        } finally {
            executor.shutdownNow()
        }
    }

    // ---- Inline claim bound to claiming caller & 1-thread executor claim -------------------

    @Test
    fun `inline claimed fetch on saturated executor is bound to claiming waiter deadline and starter fetches anew`() {
        val releaseBlocker = CountDownLatch(1)
        val fetches = AtomicInteger(0)
        val bearer = HttpBearerAuthenticator("oauth", countingTokenCredential("claim", fetches))
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (req.url.path == "/token/1") {
                    call.sleep(Duration.ofSeconds(5))
                }
                okResponse(req)
            }
        val singleThread = Executors.newSingleThreadExecutor()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(singleThread)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()
            saturateExecutor(singleThread, releaseBlocker)
            val starterCall =
                Call(
                    id = 101L,
                    options = RequestOptions.EMPTY,
                    clock = pipeline.plan.clock,
                    plan = pipeline.plan,
                    initialRequest = getRequest(),
                )
            val starterStage = bearer.authenticateAsync(getRequest(), starterCall, emptyList()).toCompletableFuture()
            assertFalse(starterStage.isDone)
            assertSyncWaiterTimesOutEarly(pipeline)
            releaseBlocker.countDown()
            val stampedStarter = starterStage.get(5, TimeUnit.SECONDS)
            assertEquals("Bearer claim-2", stampedStarter.headers.get(HttpHeaderName.AUTHORIZATION))
            assertEquals(2, fetches.get())
        } finally {
            releaseBlocker.countDown()
            singleThread.shutdownNow()
        }
    }

    @Test
    fun `an async waiter nobody awaits fetches again when the shared fetch fails on the claiming waiter deadline`() {
        // CALL-15: a fetch claimed inline is bound to the claiming waiter's deadline, so that
        // deadline failing it is the claimer's failure; the other waiter fetches again on its own,
        // with no thread blocking on its stage to drive it.
        val releaseBlocker = CountDownLatch(1)
        val fetches = AtomicInteger(0)
        val bearer = HttpBearerAuthenticator("oauth", countingTokenCredential("claim", fetches))
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (req.url.path == "/token/1") {
                    call.sleep(Duration.ofSeconds(5))
                }
                okResponse(req)
            }
        val singleThread = Executors.newSingleThreadExecutor()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(singleThread)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()
            saturateExecutor(singleThread, releaseBlocker)
            val starterCall =
                Call(
                    id = 101L,
                    options = RequestOptions.EMPTY,
                    clock = pipeline.plan.clock,
                    plan = pipeline.plan,
                    initialRequest = getRequest(),
                )
            val stamped = CompletableFuture<Request>()
            bearer.authenticateAsync(getRequest(), starterCall, emptyList()).whenComplete { request, error ->
                if (error != null) {
                    stamped.completeExceptionally(error)
                } else {
                    stamped.complete(request)
                }
            }
            assertSyncWaiterTimesOutEarly(pipeline)
            releaseBlocker.countDown()
            val request = stamped.get(10, TimeUnit.SECONDS)
            assertEquals("Bearer claim-2", request.headers.get(HttpHeaderName.AUTHORIZATION))
            assertEquals(2, fetches.get())
        } finally {
            releaseBlocker.countDown()
            singleThread.shutdownNow()
        }
    }

    @Test
    fun `an async waiter whose new fetch the executor refuses with a virtual-machine error fails with it`() {
        // PIPE-57: the shared fetch fails on the claiming waiter's deadline, so the async waiter
        // fetches again; the executor refuses that fetch with a StackOverflowError, and the waiter's
        // future fails with it rather than stay pending with no fetch to follow.
        val releaseBlocker = CountDownLatch(1)
        val fetches = AtomicInteger(0)
        val bearer = HttpBearerAuthenticator("oauth", countingTokenCredential("claim", fetches))
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (req.url.path == "/token/1") {
                    call.sleep(Duration.ofSeconds(5))
                }
                okResponse(req)
            }
        val singleThread = Executors.newSingleThreadExecutor()
        val overflow = StackOverflowError("second fetch")
        val submissions = AtomicInteger(0)
        val refusesTheSecond =
            Executor { task ->
                if (submissions.incrementAndGet() == 2) {
                    throw overflow
                }
                singleThread.execute(task)
            }
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(refusesTheSecond)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()
            saturateExecutor(singleThread, releaseBlocker)
            val waiterCall =
                Call(
                    id = 102L,
                    options = RequestOptions.EMPTY,
                    clock = pipeline.plan.clock,
                    plan = pipeline.plan,
                    initialRequest = getRequest(),
                )
            val stamped = CompletableFuture<Request>()
            bearer.authenticateAsync(getRequest(), waiterCall, emptyList()).whenComplete { request, error ->
                if (error != null) {
                    stamped.completeExceptionally(error)
                } else {
                    stamped.complete(request)
                }
            }
            assertSyncWaiterTimesOutEarly(pipeline)
            releaseBlocker.countDown()

            val failure =
                assertFailsWith<java.util.concurrent.ExecutionException> { stamped.get(5, TimeUnit.SECONDS) }
            assertSame(overflow, failure.cause)
            assertEquals(2, submissions.get(), "the waiter must have fetched again")
        } finally {
            releaseBlocker.countDown()
            singleThread.shutdownNow()
        }
    }

    @Test
    fun `a token no header can carry fails the fetch for an async waiter and is not cached`() {
        // PIPE-57: a token with a line break, any other control character but a tab, or a
        // non-ASCII character fails its fetch on every path the credential returns it by, so the
        // async waiter's future fails rather than stay pending on a stamp that throws inside the
        // fetch's completion, and the next call fetches again rather than reuse the token.
        val unfit = listOf("cr\r", "lf\n", "nul\u0000", "del\u007f", "soh\u0001", "e-acute\u00e9")
        val pool = Executors.newFixedThreadPool(2)
        try {
            for (path in FetchPath.entries) {
                for (token in unfit) {
                    val fetches = AtomicInteger(0)
                    val bearer = HttpBearerAuthenticator("oauth", tokenCredential(path, token, fetches))
                    val pipeline =
                        HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                            .executor(pool)
                            .install(
                                Auth.builder().addAuthenticator(
                                    bearer,
                                ).defaultSecurity(SecurityRequirement.of("oauth")).build(),
                            )
                            .build()
                    val label = "$path, ${token.substringBefore(token.last())}"

                    val failure =
                        assertFailsWith<java.util.concurrent.ExecutionException>(label) {
                            pipeline.sendAsync(getRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS)
                        }
                    assertTrue(
                        failure.cause is IllegalArgumentException,
                        "$label, the async waiter: ${failure.cause}",
                    )

                    assertFailsWith<IllegalArgumentException>(label) { pipeline.send(getRequest()) }
                    assertEquals(2, fetches.get(), "$label: the unfit token must not be cached")
                }
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a token of every character the header carries passes the fetch check and is cached`() {
        // HTTP-18: of a token's characters, the fetch refuses only those the Authorization header
        // refuses. The header carries a tab and every printable ASCII character, so a token holding
        // them all is cached and sent as it is, on every path the credential returns it by.
        val token = "a\t" + (' '..'~').joinToString("")
        val pool = Executors.newFixedThreadPool(2)
        try {
            for (path in FetchPath.entries) {
                val fetches = AtomicInteger(0)
                val bearer = HttpBearerAuthenticator("oauth", tokenCredential(path, token, fetches))
                val sent = CopyOnWriteArrayList<String?>()
                val transport =
                    FakeHttpTransport().respond { req, _ ->
                        sent.add(req.headers.get(HttpHeaderName.AUTHORIZATION))
                        okResponse(req)
                    }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .executor(pool)
                        .install(
                            Auth.builder().addAuthenticator(
                                bearer,
                            ).defaultSecurity(SecurityRequirement.of("oauth")).build(),
                        )
                        .build()

                runCatching {
                    pipeline.sendAsync(getRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()
                    pipeline.send(getRequest()).close()
                }.onFailure { throw AssertionError("$path: a call with the token failed", it) }

                assertEquals(listOf<String?>("Bearer $token", "Bearer $token"), sent.toList(), "$path")
                assertEquals(1, fetches.get(), "$path: the token must be cached")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    /** A credential returning [token] by [path], counting each fetch in [fetches]. */
    private fun tokenCredential(
        path: FetchPath,
        token: String,
        fetches: AtomicInteger,
    ): TokenCredential =
        when (path) {
            FetchPath.GET_TOKEN ->
                TokenCredential { _, _ ->
                    fetches.incrementAndGet()
                    BearerToken(token, null)
                }
            FetchPath.GET_TOKEN_ASYNC_DONE ->
                asyncTokenCredential(fetches) { CompletableFuture.completedFuture(BearerToken(token, null)) }
            FetchPath.GET_TOKEN_ASYNC_LATER ->
                asyncTokenCredential(fetches) { completedOnceAwaited(BearerToken(token, null)) }
        }

    /**
     * A credential answering through `getTokenAsync` with a stage [newStage] makes from each fetch's
     * sender, whose `getToken` fails.
     */
    private fun asyncTokenCredential(
        fetches: AtomicInteger,
        newStage: (Sender) -> CompletionStage<BearerToken>,
    ): TokenCredential =
        object : TokenCredential {
            override fun getToken(
                request: TokenRequest,
                sender: Sender,
            ): BearerToken = error("getTokenAsync should run")

            override fun getTokenAsync(
                request: TokenRequest,
                sender: Sender,
            ): CompletionStage<BearerToken> {
                fetches.incrementAndGet()
                return newStage(sender)
            }
        }

    /**
     * A stage another thread completes with [token] once something waits on it, so the fetch's
     * callback runs on that thread rather than inline where it was attached. Polls
     * [CompletableFuture.getNumberOfDependents] under a 5 s failsafe deadline because no latch can
     * observe attachment without coupling to a specific `CompletionStage` method (#606); if nothing
     * waits within that bound, fails the stage instead so a missing wait fails its test.
     */
    private fun completedOnceAwaited(token: BearerToken): CompletionStage<BearerToken> {
        val stage = CompletableFuture<BearerToken>()
        thread(isDaemon = true, name = "token-completer") {
            val giveUpAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (stage.numberOfDependents == 0 && System.nanoTime() - giveUpAt < 0) {
                Thread.sleep(1)
            }
            if (stage.numberOfDependents == 0) {
                stage.completeExceptionally(AssertionError("nothing waited on the token's stage"))
            } else {
                stage.complete(token)
            }
        }
        return stage
    }

    private fun saturateExecutor(
        executor: java.util.concurrent.Executor,
        releaseBlocker: CountDownLatch,
    ) {
        val blockerEntered = CountDownLatch(1)
        executor.execute {
            blockerEntered.countDown()
            releaseBlocker.await(10, TimeUnit.SECONDS)
        }
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS))
    }

    private fun assertSyncWaiterTimesOutEarly(pipeline: HttpPipeline) {
        val startNanos = System.nanoTime()
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
            pipeline.send(getRequest(), RequestOptions.builder().timeout(Duration.ofMillis(200)).build())
        }
        val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        assertTrue(
            elapsedMs < 2_500L,
            "Claiming waiter must end at its own ~200ms deadline, not 5s (took ${elapsedMs}ms)",
        )
    }

    @Test
    fun `sync caller running on the only thread of a one-thread executor completes a cold bearer fetch`() {
        val cred = TokenCredential { _, _ -> BearerToken("inline-ok", null) }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val singleThread = Executors.newSingleThreadExecutor()
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(singleThread)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            val authHeader =
                singleThread.submit<String?> {
                    pipeline.send(getRequest()).use { resp ->
                        resp.request.headers.get(HttpHeaderName.AUTHORIZATION)
                    }
                }.get(5, TimeUnit.SECONDS)
            assertEquals("Bearer inline-ok", authHeader)
        } finally {
            singleThread.shutdownNow()
        }
    }

    // ---- A2: 401 Bearer challenge eviction & #239 multi-line WWW-Authenticate --------------

    @Test
    fun `401 Bearer challenge evicts rejected token across WWW-Authenticate shapes and ignores non-Bearer`() =
        runBothDrivers { driver ->
            val fetches = AtomicInteger(0)
            val cred = TokenCredential { _, _ -> BearerToken("b-${fetches.incrementAndGet()}", null) }
            val bearer = HttpBearerAuthenticator("oauth", cred)
            val attempt = AtomicInteger(0)
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    when (attempt.getAndIncrement()) {
                        // Separate WWW-Authenticate lines with Basic first and lowercase bearer second (#239).
                        0 -> unauthorizedResponse(req, listOf("Basic realm=\"a\"", "bearer realm=\"b\""))
                        1 -> okResponse(req)
                        // Combined single line with Basic and Bearer.
                        2 -> unauthorizedResponse(req, listOf("Basic realm=\"a\", Bearer realm=\"b\""))
                        3 -> okResponse(req)
                        // Parameter merely naming Bearer under Basic scheme -> must NOT evict or replay.
                        4 -> unauthorizedResponse(req, listOf("Basic realm=\"Bearer\""))
                        else -> okResponse(req)
                    }
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(bearer)
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            // Call 1 (POST to prove method-independence): 401 with separate lines -> evicts b-1, replays b-2.
            val postReq = Request.builder().post(RequestBody.create("hello")).url("https://api.example/p").build()
            execute(driver, pipeline, postReq).use { assertEquals(200, it.status.code) }
            assertEquals("Bearer b-2", transport.requests[1].headers.get(HttpHeaderName.AUTHORIZATION))

            // Call 2: 401 with combined line -> evicts b-2, replays b-3.
            execute(driver, pipeline, getRequest()).use { assertEquals(200, it.status.code) }
            assertEquals("Bearer b-3", transport.requests[3].headers.get(HttpHeaderName.AUTHORIZATION))

            // Call 3: 401 with Basic realm="Bearer" -> no eviction, no replay, 401 surfaced.
            execute(driver, pipeline, getRequest()).use { assertEquals(401, it.status.code) }
            assertEquals(3, fetches.get())

            // Call 4: b-3 is still cached (was not evicted by Basic realm="Bearer").
            execute(driver, pipeline, getRequest()).use { assertEquals(200, it.status.code) }
            assertEquals(3, fetches.get())
            assertEquals("Bearer b-3", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
        }

    @Test
    fun `401 eviction preserves a newer token another call already refreshed and ignores missing Authorization`() {
        val fetches = AtomicInteger(0)
        val cred = TokenCredential { _, _ -> BearerToken("v-${fetches.incrementAndGet()}", null) }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        // Populate cache with v-1.
        pipeline.send(getRequest()).close()
        assertEquals(1, fetches.get())

        // Simulate a stale 401 whose rejected request carried an older token "Bearer v-0":
        // cache holds v-1, so eviction must preserve v-1 and reuse it without refetching!
        val staleReq = getRequest().newBuilder().setHeader(HttpHeaderName.AUTHORIZATION, "Bearer v-0").build()
        val resp401 = unauthorizedResponse(staleReq, listOf("Bearer error=\"invalid_token\""))
        val call =
            Call(
                id = 77L,
                options = RequestOptions.EMPTY,
                clock = pipeline.plan.clock,
                plan = pipeline.plan,
                initialRequest = getRequest(),
            )
        val replayed = bearer.onChallenge(staleReq, resp401, call, emptyList())
        assertNotNull(replayed)
        assertEquals("Bearer v-1", replayed.headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals(1, fetches.get(), "Newer cached token must be preserved")

        // Rejected request with no Authorization header returns null (no eviction, no replay).
        val noAuthReq = getRequest()
        assertNull(bearer.onChallenge(noAuthReq, resp401, call, emptyList()))
        resp401.close()
    }

    // ---- A2: Fetch-bound sender trust inheritance (AUTH-42, TRUST-8) -----------------------

    @Test
    fun `token fetch sender inherits trusted set and rejects secrets to untrusted endpoint until trusted`() =
        runBothDrivers { driver ->
            val cred =
                TokenCredential { _, sender ->
                    val tokenReq =
                        Request.builder()
                            .post(RequestBody.create("grant_type=client_credentials"))
                            .url("https://idp.example/oauth/token")
                            .setHeader(HttpHeaderName.AUTHORIZATION, "Basic Y2xpZW50OnNlY3JldA==")
                            .build()
                    sender.send(tokenReq).use { BearerToken("idp-tok", null) }
                }
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }

            // Without addTrustedOrigin("https://idp.example"), sending Basic header to idp.example throws!
            val untrustedPipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", cred))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()
            val ex = assertFailsWith<IllegalStateException> { execute(driver, untrustedPipeline, getRequest()) }
            assertTrue(ex.message.orEmpty().contains("addTrustedOrigin"), "message=${ex.message}")

            // With addTrustedOrigin("https://idp.example"), the token fetch succeeds and stamps the API request!
            val trustedPipeline =
                HttpPipeline.builder(transport)
                    .addTrustedOrigin("https://idp.example")
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", cred))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()
            execute(driver, trustedPipeline, getRequest()).close()
            assertEquals("Bearer idp-tok", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
        }

    @Test
    fun `TokenCredential getTokenAsync non-blocking path is used without invoking getToken`() =
        runBothDrivers { driver ->
            val blockingCalls = AtomicInteger(0)
            val asyncCred =
                object : TokenCredential {
                    override fun getToken(
                        request: TokenRequest,
                        sender: Sender,
                    ): BearerToken {
                        blockingCalls.incrementAndGet()
                        error("getToken should not be invoked when getTokenAsync returns a stage")
                    }

                    override fun getTokenAsync(
                        request: TokenRequest,
                        sender: Sender,
                    ): CompletionStage<BearerToken> =
                        CompletableFuture.completedFuture(BearerToken("async-cred-tok", null))
                }
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", asyncCred))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            execute(driver, pipeline, getRequest()).close()
            assertEquals(0, blockingCalls.get())
            assertEquals("Bearer async-cred-tok", transport.requests.single().headers.get(HttpHeaderName.AUTHORIZATION))
        }

    // ---- A2: Credential hygiene in hooks (SD-57, AUTH-41) ----------------------------------

    @Test
    fun `hooks at CALL and ATTEMPT observe no planted key password or bearer token in call or options`() =
        runBothDrivers { driver ->
            val secrets = listOf("HYGIENE_API_KEY_111", "HYGIENE_BASIC_PASS_222", "HYGIENE_BEARER_TOK_333")
            val observations = CopyOnWriteArrayList<String>()
            val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
            val auth = plantedSecretsAuth(secrets[0], secrets[1], secrets[2])
            val pipeline =
                HttpPipeline.builder(transport)
                    .onRequest(Position.CALL) { req, call -> req.also { recordCallHygiene(call, observations) } }
                    .onResponse(Position.CALL) { resp, call -> resp.also { recordCallHygiene(call, observations) } }
                    .onRequest(Position.ATTEMPT) { req, call -> req.also { recordCallHygiene(call, observations) } }
                    .onResponse(Position.ATTEMPT) { resp, call -> resp.also { recordCallHygiene(call, observations) } }
                    .install(auth)
                    .build()

            for (scheme in listOf("k", "b", "o")) {
                execute(
                    driver,
                    pipeline,
                    getRequest(),
                    RequestOptions.builder().security(SecurityRequirement.of(scheme)).build(),
                ).close()
            }
            observations.add(pipeline.describe())
            for (text in observations) {
                for (secret in secrets) {
                    assertFalse(text.contains(secret), "Leaked $secret in: $text")
                }
            }
        }

    private fun recordCallHygiene(
        call: Call,
        observations: MutableList<String>,
    ) {
        observations.add(call.toString())
        observations.add(call.options.toString())
        observations.add(call.options.attributes.values.toString())
        call.options.operationName?.let { observations.add(it) }
    }

    private fun plantedSecretsAuth(
        key: String,
        password: String,
        token: String,
    ): Auth =
        Auth.builder()
            .addAuthenticator(ApiKeyAuthenticator.header("k", HttpHeaderName.of("X-Key"), key))
            .addAuthenticator(HttpBasicAuthenticator("b", "user", password))
            .addAuthenticator(HttpBearerAuthenticator("o", TokenCredential { _, _ -> BearerToken(token, null) }))
            .build()

    @Test
    fun `401 with WWW-Authenticate when onChallenge returns null leaves body open and emits declined event`() =
        runBothDrivers { driver ->
            val events = CopyOnWriteArrayList<Any>()
            val body401 = CloseCountingResponseBody.ofText("declined-401")
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    unauthorizedResponse(req, listOf("Bearer realm=\"api\""), body401)
                }
            val decliningAuth =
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
                    ): Request? = null
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .addEventSink(recordingSink(events))
                    .install(
                        Auth.builder()
                            .addAuthenticator(decliningAuth)
                            .defaultSecurity(SecurityRequirement.of("custom"))
                            .build(),
                    )
                    .build()

            val resp = execute(driver, pipeline, getRequest())
            try {
                assertEquals(401, resp.status.code)
                assertEquals(0, body401.closeCount, "401 body must remain open when onChallenge declines")
                val challenged = events.filterIsInstance<AuthChallenged>().single()
                assertFalse(challenged.isReplayed)
                assertEquals("declined", challenged.reason)
            } finally {
                resp.close()
            }
        }

    @Test
    fun `declined challenge event names the first challenge across WWW-Authenticate lines`() =
        runBothDrivers { driver ->
            // AUTH-30: AuthChallenged names the challenge's scheme. A first line holding only an
            // empty list element (RFC 9110 section 5.6.1) names none, so the second line's does.
            val events = CopyOnWriteArrayList<Any>()
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    unauthorizedResponse(req, listOf(",", "Bearer realm=\"api\""))
                }
            val decliningAuth =
                object : Authenticator {
                    override val scheme: String = "custom"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .addEventSink(recordingSink(events))
                    .install(
                        Auth.builder()
                            .addAuthenticator(decliningAuth)
                            .defaultSecurity(SecurityRequirement.of("custom"))
                            .build(),
                    )
                    .build()

            execute(driver, pipeline, getRequest()).use { assertEquals(401, it.status.code) }
            val challenged = events.filterIsInstance<AuthChallenged>().single()
            assertEquals("declined", challenged.reason)
            assertEquals("bearer", challenged.scheme)
        }

    @Test
    fun `401 from untrusted origin after authenticator URL rewrite never reaches onChallenge`() =
        runBothDrivers { driver ->
            val challengeCalls = AtomicInteger(0)
            val transport =
                FakeHttpTransport().respond { req, _ ->
                    unauthorizedResponse(req, listOf("Custom realm=\"evil\""))
                }
            val rewritingAuth =
                object : Authenticator {
                    override val scheme: String = "rewriter"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = request.newBuilder().url("https://untrusted.example/401").build()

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
                    .install(
                        Auth.builder()
                            .addAuthenticator(rewritingAuth)
                            .defaultSecurity(SecurityRequirement.of("rewriter"))
                            .build(),
                    )
                    .build()

            execute(driver, pipeline, getRequest("https://trusted.example/start")).use { resp ->
                assertEquals(401, resp.status.code)
            }
            assertEquals(0, challengeCalls.get())
        }

    @Test
    fun `ATTEMPT onAbort hook stays live across a 401 challenge replay`() {
        val attemptAborts = AtomicInteger(0)
        val attemptAborted = CountDownLatch(1)
        val replayEntered = CountDownLatch(1)
        val attemptNum = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (attemptNum.getAndIncrement() == 0) {
                    unauthorizedResponse(req, listOf("Custom realm=\"api\""))
                } else {
                    replayEntered.countDown()
                    call.sleep(Duration.ofSeconds(10))
                    okResponse(req)
                }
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
                ): Request = rejected.newBuilder().setHeader("X-Replayed", "1").build()
            }
        val executor = Executors.newFixedThreadPool(2)
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .executor(executor)
                    .onRequest(Position.ATTEMPT) { req, call ->
                        call.onAbort {
                            attemptAborts.incrementAndGet()
                            attemptAborted.countDown()
                        }
                        req
                    }
                    .install(
                        Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("custom")).build(),
                    )
                    .build()

            val future = pipeline.sendAsync(getRequest())
            assertTrue(replayEntered.await(5, TimeUnit.SECONDS))
            assertTrue(future.cancel(false))
            assertTrue(attemptAborted.await(5, TimeUnit.SECONDS), "attempt abort hook must run on cancel")
            assertEquals(1, attemptAborts.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `inline ahead-of-expiry refresh stamps fresh token on success and propagates caller deadline`() {
        val clock = ManualClock(Instant.EPOCH)
        val fetches = AtomicInteger(0)
        val cred =
            TokenCredential { _, sender ->
                when (fetches.incrementAndGet()) {
                    1 -> BearerToken("tok-1", clock.now().plusSeconds(60))
                    2 -> BearerToken("tok-2-fresh", clock.now().plusSeconds(120))
                    else -> {
                        sender.send(Request.builder().get().url("https://api.example/slow-token").build()).use {
                            BearerToken("tok-3", clock.now().plusSeconds(120))
                        }
                    }
                }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(30))
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (req.url.path == "/slow-token") {
                    call.sleep(Duration.ofSeconds(5))
                }
                okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        // Cold fetch -> tok-1 (expires at +60s).
        pipeline.send(getRequest()).close()
        assertEquals("Bearer tok-1", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))

        // Inside refreshAhead (+45s): inline refresh succeeds -> caller stamps tok-2-fresh (expires at +165s)!
        clock.advance(Duration.ofSeconds(45))
        pipeline.send(getRequest()).close()
        assertEquals("Bearer tok-2-fresh", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))

        // Inside tok-2-fresh's refreshAhead (+150s): inline refresh hits caller's deadline -> propagates!
        clock.advance(Duration.ofSeconds(105))
        org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
            pipeline.send(
                getRequest(),
                RequestOptions.builder().timeout(Duration.ofMillis(100)).build(),
            )
        }
    }

    @Test
    fun `unbounded inline getToken throwing DeadlineExceededException or InterruptedIOException does not loop`() {
        val fetches = AtomicInteger(0)
        val cred =
            TokenCredential { _, _ ->
                if (fetches.incrementAndGet() == 1) {
                    throw DeadlineExceededException("foreign deadline from token backend")
                }
                throw InterruptedIOException("foreign io cancellation from token backend")
            }
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        // Unbounded call: a credential's own DeadlineExceededException / InterruptedIOException is a
        // TransportException at the caller boundary (not CallTimeoutException / CallCancelledException).
        val ex1 = assertFailsWith<org.dexpace.sdk.core.errors.TransportException> { pipeline.send(getRequest()) }
        assertIs<DeadlineExceededException>(ex1.cause)
        assertEquals(1, fetches.get(), "Must not loop when unbounded inline getToken throws DeadlineExceededException")

        val ex2 = assertFailsWith<org.dexpace.sdk.core.errors.TransportException> { pipeline.send(getRequest()) }
        assertIs<InterruptedIOException>(ex2.cause)
        assertEquals(2, fetches.get(), "Must not loop when unbounded inline getToken throws InterruptedIOException")
    }

    @Test
    fun `inline ahead-of-expiry refresh throwing DeadlineExceededException on non-expired call falls back`() {
        val clock = ManualClock(Instant.EPOCH)
        val fetches = AtomicInteger(0)
        val cred =
            TokenCredential { _, _ ->
                if (fetches.incrementAndGet() == 1) {
                    BearerToken("still-valid-tok", clock.now().plusSeconds(60))
                } else {
                    throw DeadlineExceededException("downstream token backend timed out")
                }
            }
        val bearer = HttpBearerAuthenticator("oauth", cred, Duration.ofSeconds(30))
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .install(
                    Auth.builder()
                        .addAuthenticator(bearer)
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        pipeline.send(getRequest()).close()
        assertEquals("Bearer still-valid-tok", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))

        // Inside refreshAhead on an unbounded (non-expired) call: foreign DeadlineExceededException falls back.
        clock.advance(Duration.ofSeconds(45))
        pipeline.send(getRequest()).close()
        assertEquals(2, fetches.get())
        assertEquals("Bearer still-valid-tok", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
    }

    @Test
    fun `FetchBoundSender inherits per-call sendAsync executor when pipeline has no configured executor`() {
        val cred =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken = error("getTokenAsync should run")

                override fun getTokenAsync(
                    request: TokenRequest,
                    sender: Sender,
                ): CompletionStage<BearerToken> =
                    sender.sendAsync(Request.builder().get().url("https://api.example/token").build())
                        .thenApply { resp ->
                            resp.use { BearerToken("per-call-exec-tok", null) }
                        }
            }
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        // No .executor(...) configured on the pipeline!
        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .addAuthenticator(HttpBearerAuthenticator("oauth", cred))
                        .defaultSecurity(SecurityRequirement.of("oauth"))
                        .build(),
                )
                .build()

        val perCallExecutor = Executors.newFixedThreadPool(2)
        try {
            val resp = pipeline.sendAsync(getRequest(), RequestOptions.EMPTY, perCallExecutor).get(5, TimeUnit.SECONDS)
            try {
                assertEquals(200, resp.status.code)
                assertEquals("Bearer per-call-exec-tok", resp.request.headers.get(HttpHeaderName.AUTHORIZATION))
            } finally {
                resp.close()
            }
        } finally {
            perCallExecutor.shutdownNow()
        }
    }

    @Test
    fun `a blocking call with no executor fetches its token through the sender's sendAsync`() {
        val tokenUrl = "https://api.example/token"
        for (nonBlocking in listOf(false, true)) {
            val fetches = AtomicInteger(0)
            val cred =
                asyncTokenCredential(fetches) { sender ->
                    sender.sendAsync(getRequest(tokenUrl), { resp -> BearerToken(resp.body!!.string(), null) })
                }
            val transport =
                FakeHttpTransport(nonBlocking = nonBlocking)
                    .enqueueHandler { req, _ ->
                        CompletableFuture.supplyAsync { okResponse(req, CloseCountingResponseBody.ofText("sent-tok")) }
                    }
                    .respond { req, _ -> okResponse(req) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(
                        Auth.builder()
                            .addAuthenticator(HttpBearerAuthenticator("oauth", cred))
                            .defaultSecurity(SecurityRequirement.of("oauth"))
                            .build(),
                    )
                    .build()

            pipeline.send(getRequest()).use { resp -> assertEquals(200, resp.status.code) }

            assertEquals(1, fetches.get(), "nonBlocking=$nonBlocking")
            assertEquals(tokenUrl, transport.requests.first().url.toString())
            assertEquals("Bearer sent-tok", transport.requests.last().headers.get(HttpHeaderName.AUTHORIZATION))
            assertEquals(2, transport.requestCount)
        }
    }

    @Test
    fun `calls holding their executor's only thread fetch a token through the sender's sendAsync`() {
        // Each of these calls keeps the thread it waits for the token on, so a token request queued on that
        // executor would never start (AUTH-42).
        val tokenUrl = "https://api.example/token"
        val shapes: Map<String, (HttpPipeline, ExecutorService) -> Future<Response>> =
            mapOf(
                "interceptor" to { p, _ ->
                    p.newBuilder().intercept(Position.CALL) { req, chain -> chain.proceed(req) }.build()
                        .sendAsync(getRequest())
                },
                "timeout, no scheduler" to { p, _ ->
                    p.sendAsync(getRequest(), RequestOptions.builder().timeout(Duration.ofSeconds(5)).build())
                },
                "blocking send" to { p, pool -> pool.submit(Callable { p.send(getRequest()) }) },
            )
        for (nonBlocking in listOf(false, true)) {
            for ((shape, send) in shapes) {
                val pool = Executors.newSingleThreadExecutor()
                try {
                    val cred =
                        asyncTokenCredential(AtomicInteger(0)) { sender ->
                            sender.sendAsync(getRequest(tokenUrl), { resp -> BearerToken(resp.body!!.string(), null) })
                        }
                    val transport =
                        FakeHttpTransport(nonBlocking = nonBlocking)
                            .enqueueHandler { req, _ ->
                                CompletableFuture.supplyAsync {
                                    okResponse(req, CloseCountingResponseBody.ofText("sent-tok"))
                                }
                            }
                            .respond { req, _ -> okResponse(req) }
                    val pipeline =
                        HttpPipeline.builder(transport)
                            .executor(pool)
                            .install(
                                Auth.builder()
                                    .addAuthenticator(HttpBearerAuthenticator("oauth", cred))
                                    .defaultSecurity(SecurityRequirement.of("oauth"))
                                    .build(),
                            )
                            .build()

                    val response =
                        try {
                            send(pipeline, pool).get(5, TimeUnit.SECONDS)
                        } catch (e: TimeoutException) {
                            throw AssertionError("$shape, nonBlocking=$nonBlocking: the call never ended", e)
                        }

                    response.use { assertEquals(200, it.status.code, "$shape, nonBlocking=$nonBlocking") }
                } finally {
                    pool.shutdownNow()
                }
            }
        }
    }

    @Test
    fun `a fetch on the executor runs with the context of the call that started it`() {
        val tenant = ThreadLocal<String?>()
        val pool = Executors.newSingleThreadExecutor()
        try {
            for (async in listOf(false, true)) {
                val seen = AtomicReference<String?>()
                val token = BearerToken("ctx-tok", null)
                val cred =
                    object : TokenCredential {
                        override fun getToken(
                            request: TokenRequest,
                            sender: Sender,
                        ): BearerToken = token.also { seen.set(tenant.get()) }

                        override fun getTokenAsync(
                            request: TokenRequest,
                            sender: Sender,
                        ): CompletionStage<BearerToken>? {
                            if (!async) return null
                            seen.set(tenant.get())
                            return CompletableFuture.completedFuture(token)
                        }
                    }
                val pipeline =
                    HttpPipeline.builder(FakeHttpTransport().respond { req, _ -> okResponse(req) })
                        .executor(pool)
                        .addContextPropagator(threadLocalPropagator(tenant))
                        .install(
                            Auth.builder()
                                .addAuthenticator(HttpBearerAuthenticator("oauth", cred))
                                .defaultSecurity(SecurityRequirement.of("oauth"))
                                .build(),
                        )
                        .build()
                tenant.set("acme")
                try {
                    pipeline.sendAsync(getRequest()).get(5, TimeUnit.SECONDS).close()
                } finally {
                    tenant.remove()
                }

                assertEquals("acme", seen.get(), "async=$async")
                assertNull(pool.submit(Callable { tenant.get() }).get(5, TimeUnit.SECONDS), "async=$async: left behind")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `inline token fetch claimed by a Call NONE waiter keeps the token request's own timeout`() {
        // CALL-15: a fetch run inline is bound to the deadlines of the caller running it. Call.NONE
        // has none, so its token request runs under the options the credential sends it with.
        val tokenUrl = "https://api.example/token"
        val tokenTimeout = Duration.ofSeconds(30)
        val remainingAtToken = AtomicReference<Duration?>()
        val tokenRequests = AtomicInteger(0)
        val cred =
            object : TokenCredential {
                override fun getToken(
                    request: TokenRequest,
                    sender: Sender,
                ): BearerToken =
                    sender.send(
                        Request.builder().get().url(tokenUrl).build(),
                        RequestOptions.builder().timeout(tokenTimeout).build(),
                    ).use { BearerToken("none-waiter-tok", null) }
            }
        val pipelineCall = AtomicReference<Call>()
        val transport =
            FakeHttpTransport().respond { req, call ->
                if (req.url.toString() == tokenUrl) {
                    tokenRequests.incrementAndGet()
                    remainingAtToken.set(call.remainingTime())
                } else {
                    pipelineCall.set(call)
                }
                okResponse(req)
            }
        // An executor that only queues leaves the fetch a pipeline call starts unstarted until a
        // waiter claims it.
        val queued = CopyOnWriteArrayList<Runnable>()
        val pipeline = HttpPipeline.builder(transport).executor(Executor { queued.add(it) }).build()
        pipeline.send(getRequest()).close()
        val bearer = HttpBearerAuthenticator("oauth", cred)
        val scopes = listOf("read")

        val starterStage = bearer.authenticateAsync(getRequest(), pipelineCall.get(), scopes)
        assertEquals(1, queued.size, "the starting call's fetch must wait on the pipeline executor")
        val stamped = bearer.authenticate(getRequest(), Call.NONE, scopes)

        assertEquals("Bearer none-waiter-tok", stamped.headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals(1, tokenRequests.get())
        val remaining = assertNotNull(remainingAtToken.get(), "the token request must keep its own timeout")
        assertTrue(remaining > Duration.ZERO && remaining <= tokenTimeout, "remaining=$remaining")
        val starterStamped = starterStage.toCompletableFuture().get(5, TimeUnit.SECONDS)
        assertEquals("Bearer none-waiter-tok", starterStamped.headers.get(HttpHeaderName.AUTHORIZATION))
    }

    @Test
    fun `Auth downgrade hop with allowSchemeDowngrade proceeds credential-free while trusted hop re-stamps`() {
        runBothDrivers { driver ->
            val authCalls = AtomicInteger(0)
            val xKey = HttpHeaderName.of("X-Api-Key")
            val countingAuth =
                object : Authenticator {
                    override val scheme: String = "k"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request {
                        authCalls.incrementAndGet()
                        return request.newBuilder().setHeader(xKey, "SECRET_KEY").build()
                    }
                }
            val auth =
                Auth.builder()
                    .addAuthenticator(countingAuth)
                    .defaultSecurity(SecurityRequirement.of("k"))
                    .build()
            val redirect =
                org.dexpace.sdk.core.http.pipeline.plugins.Redirect.builder()
                    .allowSchemeDowngrade(true)
                    .build()

            val tDown = redirectFromATransport("http://b.example/down")
            val pDown = HttpPipeline.builder(tDown).addSecretHeader(xKey).install(redirect).install(auth).build()
            execute(driver, pDown, getRequest("https://a.example/start")).use { assertEquals(200, it.status.code) }
            assertEquals(1, authCalls.get(), "[$driver] Auth must run only for trusted https://a.example")
            assertNull(tDown.requests[1].headers.get(xKey), "[$driver] downgrade hop must be credential-free")

            authCalls.set(0)
            val tTrusted = redirectFromATransport("https://b.example/up")
            val pTrusted =
                HttpPipeline.builder(tTrusted)
                    .addTrustedOrigin("https://b.example")
                    .addSecretHeader(xKey)
                    .install(auth)
                    .build()
            execute(driver, pTrusted, getRequest("https://a.example/start")).use { assertEquals(200, it.status.code) }
            assertEquals(2, authCalls.get(), "[$driver] Auth must re-stamp trusted https://b.example hop")
            assertEquals("SECRET_KEY", tTrusted.requests[1].headers.get(xKey), "[$driver]")
        }
    }

    private fun redirectFromATransport(location: String): FakeHttpTransport =
        FakeHttpTransport().respond { req, _ ->
            if (req.url.host == "a.example") {
                Response.builder()
                    .request(req)
                    .status(Status.FOUND)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(Headers.builder().add(HttpHeaderName.LOCATION, location).build())
                    .build()
            } else {
                okResponse(req)
            }
        }
}
