/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Credentials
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
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.core.testing.recordingEventSink
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import java.io.File
import java.lang.reflect.Modifier
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Wire-level §10.5 security and credential-hygiene suite executed against real [MockWebServer]
 * servers A (trust root) and B through [OkHttpTransport] across both blocking (`send`) and
 * asynchronous (`sendAsync`) drivers, plus [FakeHttpTransport] cells for unroutable lookalike and
 * origin-less authorities (SD-40..46, SD-52, TRUST-1..10, REDIR-6..15, AUTH-28..31, XCUT-16..19).
 */
class SecurityWireSuiteTest {
    private val xApiKey = HttpHeaderName.of("X-Api-Key")
    private val xHookSecret = HttpHeaderName.of("X-Hook-Secret")
    private val certs: Pair<HandshakeCertificates, HandshakeCertificates> = localhostCerts()
    private val pool = Executors.newFixedThreadPool(2)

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

    private fun startHttpServer(): MockWebServer = MockWebServer().apply { start() }

    private fun runBothDrivers(block: (async: Boolean) -> Unit) {
        block(false)
        block(true)
    }

    private fun send(
        pipeline: HttpPipeline,
        request: Request,
        async: Boolean,
        options: RequestOptions = RequestOptions.EMPTY,
    ): Response =
        if (async) {
            try {
                pipeline.sendAsync(request, options, pool).get(10, TimeUnit.SECONDS)
            } catch (t: Throwable) {
                throw Futures.unwrap(t)
            }
        } else {
            pipeline.send(request, options)
        }

    private fun assertNoSecretsLeaked(
        secrets: List<String>,
        logs: RecordingSlf4jLogger,
        events: List<Any>,
        error: Throwable? = null,
    ) {
        val logDump = logs.records.joinToString("\n") { "${it.message} ${it.keyValues}" }
        val eventDump = events.joinToString("\n") { it.toString() }
        val errDump = buildCauseChainText(error)
        for (secret in secrets) {
            assertFalse(logDump.contains(secret), "secret '$secret' leaked into logs: $logDump")
            assertFalse(eventDump.contains(secret), "secret '$secret' leaked into events: $eventDump")
            assertFalse(errDump.contains(secret), "secret '$secret' leaked into exception chain: $errDump")
        }
    }

    private fun buildCauseChainText(error: Throwable?): String {
        val sb = StringBuilder()
        var cur = error
        while (cur != null) {
            sb.append(cur.message ?: "").append('\n')
            cur = cur.cause
        }
        return sb.toString()
    }

    // ---- Authenticator tree check (§10.5) -----------------------------------------------------

    @Test
    fun `every concrete Authenticator implementation in sdk-core main is listed in the security carriers`() {
        val location = Authenticator::class.java.protectionDomain.codeSource.location
        val root = File(location.toURI())
        val classNames = collectCoreClassNames(root)
        val cl = Authenticator::class.java.classLoader
        val found = LinkedHashSet<Class<*>>()
        for (name in classNames) {
            val cls = Class.forName(name, false, cl)
            if (Authenticator::class.java.isAssignableFrom(cls) &&
                !cls.isInterface &&
                !Modifier.isAbstract(cls.modifiers)
            ) {
                found.add(cls)
            }
        }
        val testedCarriers =
            setOf<Class<*>>(
                ApiKeyAuthenticator::class.java,
                HttpBasicAuthenticator::class.java,
                HttpBearerAuthenticator::class.java,
                org.dexpace.sdk.core.auth.HttpDigestAuthenticator::class.java,
            )
        assertEquals(testedCarriers, found, "Update SecurityWireSuiteTest carrier list for new Authenticator types")
    }

    private fun collectCoreClassNames(root: File): List<String> {
        val out = ArrayList<String>()
        if (root.isDirectory) {
            root.walkTopDown()
                .filter { it.isFile && it.name.endsWith(".class") && !it.name.contains('$') }
                .forEach { f ->
                    val rel = f.relativeTo(root).path.removeSuffix(".class").replace(File.separatorChar, '.')
                    if (rel.startsWith("org.dexpace.sdk.core.")) {
                        out.add(rel)
                    }
                }
        } else if (root.isFile && root.name.endsWith(".jar")) {
            java.util.jar.JarFile(root).use { jar ->
                val entries = jar.entries()
                while (entries.hasMoreElements()) {
                    val name = entries.nextElement().name
                    if (name.startsWith("org/dexpace/sdk/core/") &&
                        name.endsWith(".class") &&
                        !name.contains('$')
                    ) {
                        out.add(name.removeSuffix(".class").replace('/', '.'))
                    }
                }
            }
        } else {
            error("Unexpected codeSource location for sdk-core: $root")
        }
        return out
    }

    // ---- Named row #228: custom-header API key & ATTEMPT hook across all 3xx codes ------------

    @Test
    fun `issue 228 custom-header ApiKeyAuthenticator and hook secrets stripped on 301 302 303 307 308 to B`() {
        val codes = listOf(301, 302, 303, 307, 308)
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpsServer().use { serverB ->
                    httpsTransport().use { transport ->
                        for (code in codes) {
                            verifyIssue228Code(transport, serverA, serverB, code, trustB = false, async = async)
                            verifyIssue228Code(transport, serverA, serverB, code, trustB = true, async = async)
                        }
                    }
                }
            }
        }
    }

    private fun verifyIssue228Code(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverB: MockWebServer,
        code: Int,
        trustB: Boolean,
        async: Boolean,
    ) {
        val logs = RecordingSlf4jLogger()
        val events = CopyOnWriteArrayList<Any>()
        val targetB = serverB.url("/landed-$code-$trustB").toString()
        serverA.enqueue(MockResponse.Builder().code(code).addHeader("Location", targetB).build())
        serverB.enqueue(MockResponse.Builder().code(200).body("ok").build())

        val auth =
            Auth.builder()
                .addAuthenticator(ApiKeyAuthenticator.header("key", xApiKey, "PLANTED_API_KEY"))
                .defaultSecurity(SecurityRequirement.of("key"))
                .build()
        val builder =
            HttpPipeline.builder(transport)
                .addSecretHeader(xHookSecret)
                .addEventSink(recordingEventSink(events))
                .install(Redirect.builder().followSeeOther(true).build())
                .install(auth)
                .install(Logging.builder().level(HttpLogLevel.HEADERS).logger(ClientLogger.forTesting(logs)).build())
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().setHeader(xHookSecret, "PLANTED_HOOK").build()
                }
        if (trustB) {
            builder.addTrustedOrigin(targetB)
        }
        val req =
            Request.builder()
                .get()
                .url(serverA.url("/start-$code").toUrl())
                .addHeader("Accept", "text/plain")
                .build()
        send(builder.build(), req, async).use { assertEquals(200, it.status.code) }

        val recA = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
        val recB = requireNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("PLANTED_API_KEY", recA.headers[xApiKey.rawName])
        assertEquals("PLANTED_HOOK", recA.headers[xHookSecret.rawName])
        assertEquals("text/plain", recB.headers["Accept"])
        if (trustB) {
            assertEquals("PLANTED_API_KEY", recB.headers[xApiKey.rawName])
            assertEquals("PLANTED_HOOK", recB.headers[xHookSecret.rawName])
            assertTrue(events.none { it is SecretStripped })
        } else {
            assertNull(recB.headers[xApiKey.rawName], "B must not receive X-Api-Key on $code")
            assertNull(recB.headers[xHookSecret.rawName], "B must not receive hook secret on $code")
            val stripped = events.filterIsInstance<SecretStripped>().single()
            assertTrue(xHookSecret.rawName in stripped.headerNames)
        }
        assertNoSecretsLeaked(listOf("PLANTED_API_KEY", "PLANTED_HOOK"), logs, events)
    }

    // ---- Parameterized all built-in carriers + query + cookie + A->B->A chain on wire ---------

    @Test
    fun `all built-in Authenticator carriers and query secrets strip on B and re-apply on A to B to A chain`() {
        val carriers =
            listOf(
                CarrierSpec("header", ApiKeyAuthenticator.header("c", xApiKey, "PLANTED_H"), "PLANTED_H"),
                CarrierSpec("query", ApiKeyAuthenticator.query("c", "api_key", "PLANTED_Q"), "PLANTED_Q"),
                CarrierSpec("cookie", ApiKeyAuthenticator.cookie("c", "sid", "PLANTED_C"), "PLANTED_C"),
                CarrierSpec("basic", HttpBasicAuthenticator("c", "alice", "PLANTED_B"), "PLANTED_B"),
                CarrierSpec(
                    "digest",
                    org.dexpace.sdk.core.auth.HttpDigestAuthenticator("c", "alice", "PLANTED_D"),
                    "PLANTED_D",
                ),
                CarrierSpec(
                    "bearer",
                    HttpBearerAuthenticator("c", TokenCredential { _, _ -> BearerToken("PLANTED_T", null) }),
                    "PLANTED_T",
                ),
            )
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpsServer().use { serverB ->
                    httpsTransport().use { transport ->
                        for (carrier in carriers) {
                            verifyRoundTripChain(transport, serverA, serverB, carrier, async)
                        }
                    }
                }
            }
        }
    }

    private data class CarrierSpec(
        val name: String,
        val auth: Authenticator,
        val secret: String,
    )

    private fun verifyRoundTripChain(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverB: MockWebServer,
        carrier: CarrierSpec,
        async: Boolean,
    ) {
        val logs = RecordingSlf4jLogger()
        val events = CopyOnWriteArrayList<Any>()
        val urlB = serverB.url("/hop-b?keep=1&TOK=PLANTED_Q1&t%6Fk=PLANTED_Q2").toString()
        val urlAReturn = serverA.url("/return-a").toString()
        if (carrier.name == "digest") {
            serverA.enqueue(
                MockResponse.Builder()
                    .code(401)
                    .addHeader(
                        "WWW-Authenticate",
                        """Digest realm="api", nonce="wire-n1", qop="auth", algorithm=SHA-256""",
                    )
                    .build(),
            )
        }
        serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", urlB).build())
        serverB.enqueue(MockResponse.Builder().code(302).addHeader("Location", urlAReturn).build())
        serverA.enqueue(MockResponse.Builder().code(200).body("back-home").build())

        val auth = Auth.builder().addAuthenticator(carrier.auth).defaultSecurity(SecurityRequirement.of("c")).build()
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretQueryParameter("tok")
                .addEventSink(recordingEventSink(events))
                .install(auth)
                .install(Logging.builder().level(HttpLogLevel.HEADERS).logger(ClientLogger.forTesting(logs)).build())
                .build()
        val req = Request.builder().get().url(serverA.url("/start-${carrier.name}").toUrl()).build()
        send(pipeline, req, async).use { assertEquals(200, it.status.code) }

        if (carrier.name == "digest") {
            // Drain initial unauthenticated probe that received the 401 challenge.
            val probe = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
            assertNull(probe.headers["Authorization"], "Initial Digest probe must carry no Authorization")
        }
        val recA1 = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
        val recB = requireNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
        val recA2 = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
        assertCarrierPresentOnWire(recA1, carrier, expected = true)
        assertCarrierPresentOnWire(recB, carrier, expected = false)
        assertEquals("/hop-b?keep=1", recB.target, "B must lose both TOK and t%6Fk query params")
        assertCarrierPresentOnWire(recA2, carrier, expected = true)
        assertNoSecretsLeaked(listOf(carrier.secret, "PLANTED_Q1", "PLANTED_Q2"), logs, events)
    }

    private fun assertCarrierPresentOnWire(
        rec: mockwebserver3.RecordedRequest,
        carrier: CarrierSpec,
        expected: Boolean,
    ) {
        val found =
            when (carrier.name) {
                "header" -> rec.headers[xApiKey.rawName] == carrier.secret
                "query" -> rec.target.contains("api_key=${carrier.secret}")
                "cookie" -> (rec.headers["Cookie"] ?: "").contains("sid=${carrier.secret}")
                "basic" -> rec.headers["Authorization"] == Credentials.basic("alice", carrier.secret)
                "digest" -> rec.headers["Authorization"]?.startsWith("Digest ") == true
                else -> rec.headers["Authorization"] == "Bearer ${carrier.secret}"
            }
        assertEquals(expected, found, "carrier=${carrier.name} expected=$expected on ${rec.target}")
    }

    // ---- Re-aiming paths on wire: CALL interceptor, ATTEMPT hook, Authenticator ---------------

    @Test
    fun `CALL interceptor, ATTEMPT hook, and Authenticator re-aiming to B all strip secrets on wire`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpsServer().use { serverB ->
                    httpsTransport().use { transport ->
                        for (path in listOf("call-interceptor", "attempt-hook", "authenticator")) {
                            verifyReAimPathOnWire(transport, serverA, serverB, path, async)
                        }
                    }
                }
            }
        }
    }

    private fun verifyReAimPathOnWire(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverB: MockWebServer,
        path: String,
        async: Boolean,
    ) {
        val events = CopyOnWriteArrayList<Any>()
        val targetB = serverB.url("/reaim-$path?API_KEY=PLANTED_Q&keep=2").toUrl()
        serverB.enqueue(MockResponse.Builder().code(200).body("ok").build())

        val builder =
            HttpPipeline.builder(transport)
                .addSecretHeader(xApiKey)
                .addSecretQueryParameter("api_key")
                .addEventSink(recordingEventSink(events))
        when (path) {
            "call-interceptor" ->
                builder.intercept(Position.CALL) { req, chain ->
                    chain.proceed(req.newBuilder().url(targetB).setHeader(xApiKey, "PLANTED_K").build())
                }
            "attempt-hook" ->
                builder.onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().url(targetB).setHeader(xApiKey, "PLANTED_K").build()
                }
            "authenticator" ->
                builder.install(
                    Auth.builder()
                        .addAuthenticator(
                            object : Authenticator {
                                override val scheme: String = "reaim"

                                override fun authenticate(
                                    request: Request,
                                    call: Call,
                                    scopes: List<String>,
                                ): Request = request.newBuilder().url(targetB).setHeader(xApiKey, "PLANTED_K").build()
                            },
                        )
                        .defaultSecurity(SecurityRequirement.of("reaim"))
                        .build(),
                )
        }
        val req =
            Request.builder()
                .get()
                .url(serverA.url("/root").toUrl())
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer PLANTED_AUTH")
                .addHeader(HttpHeaderName.COOKIE, "c=PLANTED_CK")
                .build()
        send(builder.build(), req, async).use { assertEquals(200, it.status.code) }

        val recB = requireNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
        assertNull(recB.headers[xApiKey.rawName], "$path must strip X-Api-Key")
        assertNull(recB.headers["Authorization"], "$path must strip Authorization")
        assertNull(recB.headers["Cookie"], "$path must strip Cookie")
        assertEquals("/reaim-$path?keep=2", recB.target, "$path must strip secret query param")
        assertEquals(1, events.filterIsInstance<SecretStripped>().size)
    }

    // ---- Named row closed #9: plaintext guard & trust-before-HTTPS ----------------------------

    @Test
    fun `closed issue 9 downgrade proceeds credential-free when allowed, fails by default, and http Auth fails`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpServer().use { serverB ->
                    httpsTransport().use { transport ->
                        verifyPlaintextAndDowngrade(transport, serverA, serverB, async)
                    }
                }
            }
        }
    }

    private fun verifyPlaintextAndDowngrade(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverB: MockWebServer,
        async: Boolean,
    ) {
        val authCalls = AtomicInteger(0)
        val countingAuth =
            object : Authenticator {
                override val scheme: String = "key"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request {
                    authCalls.incrementAndGet()
                    return request.newBuilder().setHeader(xApiKey, "PLANTED_KEY").build()
                }
            }
        val authPlugin =
            Auth.builder()
                .addAuthenticator(countingAuth)
                .defaultSecurity(SecurityRequirement.of("key"))
                .build()

        // 1. allowSchemeDowngrade(true): https://A -> http://B proceeds credential-free (kills "Trust before HTTPS")
        serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", serverB.url("/down").toString()).build())
        serverB.enqueue(MockResponse.Builder().code(200).body("downgraded").build())
        val allowPipe =
            HttpPipeline.builder(transport)
                .addSecretHeader(xApiKey)
                .install(Redirect.builder().allowSchemeDowngrade(true).build())
                .install(authPlugin)
                .build()
        send(allowPipe, Request.builder().get().url(serverA.url("/a").toUrl()).build(), async).use {
            assertEquals(200, it.status.code)
        }
        assertEquals(1, authCalls.get(), "Auth must run only for trusted https://A, never untrusted http://B")
        assertNull(requireNotNull(serverB.takeRequest(5, TimeUnit.SECONDS)).headers[xApiKey.rawName])

        // 2. Default Redirect rejects https://A -> http://B with IllegalStateException and B sees no request
        val blockedUrl = serverB.url("/blocked").toString()
        serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", blockedUrl).build())
        val defaultPipe = HttpPipeline.builder(transport).install(authPlugin).build()
        val downgradeEx =
            assertFailsWith<org.dexpace.sdk.core.errors.TransportException> {
                send(defaultPipe, Request.builder().get().url(serverA.url("/a2").toUrl()).build(), async)
            }
        assertFalse(downgradeEx.isRetryable)
        assertIs<java.net.ProtocolException>(downgradeEx.cause?.cause)
        assertNull(serverB.takeRequest(100, TimeUnit.MILLISECONDS), "B must receive no request on default downgrade")

        // 3. Direct call to http://B with Auth throws before any send (0 requests)
        val beforeCount = serverB.requestCount
        assertFailsWith<IllegalStateException> {
            send(defaultPipe, Request.builder().get().url(serverB.url("/direct-http").toUrl()).build(), async)
        }
        assertEquals(beforeCount, serverB.requestCount, "Auth must reject plaintext before sending")
    }

    // ---- Named row #244: challenge replay cross-origin, http replay, and downgrade 401 --------

    @Test
    fun `issue 244 challenge replay to untrusted B or http origin is blocked and downgrade 401 skips onChallenge`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpServer().use { serverBHttp ->
                    startHttpsServer().use { serverBHttps ->
                        httpsTransport().use { transport ->
                            verifyIssue244ReplayToUntrusted(transport, serverA, serverBHttps, async)
                            verifyIssue244ReplayToTrustedHttp(transport, serverA, serverBHttp, async)
                            verifyIssue244ChallengeOnDowngradeHop(transport, serverA, serverBHttp, async)
                        }
                    }
                }
            }
        }
    }

    private fun verifyIssue244ReplayToUntrusted(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverB: MockWebServer,
        async: Boolean,
    ) {
        serverA.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"a\"").build())
        val auth =
            object : Authenticator {
                override val scheme: String = "ch"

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
                ): Request =
                    rejected.newBuilder()
                        .url(serverB.url("/replay-evil").toUrl())
                        .setHeader("Authorization", "Bearer X")
                        .build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("ch")).build())
                .build()
        send(pipeline, Request.builder().get().url(serverA.url("/a").toUrl()).build(), async).use {
            assertEquals(401, it.status.code)
        }
        assertEquals(0, serverB.requestCount, "untrusted challenge replay must never reach B")
    }

    private fun verifyIssue244ReplayToTrustedHttp(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverBHttp: MockWebServer,
        async: Boolean,
    ) {
        serverA.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"a\"").build())
        val httpTarget = serverBHttp.url("/replay-http").toUrl()
        val auth =
            object : Authenticator {
                override val scheme: String = "ch"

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
                ): Request = rejected.newBuilder().url(httpTarget).setHeader("Authorization", "Bearer X").build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .addTrustedOrigin(httpTarget.toExternalForm())
                .install(Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("ch")).build())
                .build()
        val beforeB = serverBHttp.requestCount
        assertFailsWith<IllegalStateException> {
            send(pipeline, Request.builder().get().url(serverA.url("/a-http").toUrl()).build(), async)
        }
        assertEquals(beforeB, serverBHttp.requestCount, "http challenge replay must fail before sending")
    }

    private fun verifyIssue244ChallengeOnDowngradeHop(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverBHttp: MockWebServer,
        async: Boolean,
    ) {
        val challengeCalls = AtomicInteger(0)
        val locB = serverBHttp.url("/b401").toString()
        serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", locB).build())
        serverBHttp.enqueue(MockResponse.Builder().code(401).addHeader("WWW-Authenticate", "Basic realm=\"b\"").build())
        val auth =
            object : Authenticator {
                override val scheme: String = "ch"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request = request.newBuilder().setHeader("Authorization", "Basic PLANTED_244").build()

                override fun onChallenge(
                    rejected: Request,
                    response: Response,
                    call: Call,
                    scopes: List<String>,
                ): Request {
                    challengeCalls.incrementAndGet()
                    return rejected.newBuilder().setHeader("Authorization", "Basic REPLAY_244").build()
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Redirect.builder().allowSchemeDowngrade(true).build())
                .install(Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("ch")).build())
                .build()
        send(pipeline, Request.builder().get().url(serverA.url("/start-244").toUrl()).build(), async).use {
            assertEquals(401, it.status.code)
        }
        assertEquals(0, challengeCalls.get(), "onChallenge must never run on untrusted downgrade hop")
        val recB = requireNotNull(serverBHttp.takeRequest(5, TimeUnit.SECONDS))
        assertNull(recB.headers["Authorization"], "downgrade hop to B must carry no credentials")
        assertNull(serverBHttp.takeRequest(100, TimeUnit.MILLISECONDS), "B must receive only one request")
    }

    // ---- Named row #246: 303 after POST with custom redirectPredicate & 307 one-shot body --------

    @Test
    fun `issue 246 303 with custom redirectPredicate and followSeeOther false sends GET and 307 one-shot fails`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                httpsTransport().use { transport ->
                    serverA.enqueue(MockResponse.Builder().code(303).addHeader("Location", "/after-303").build())
                    serverA.enqueue(MockResponse.Builder().code(200).body("done").build())
                    val pipe303 =
                        HttpPipeline.builder(transport)
                            .install(Redirect.builder().followSeeOther(false).redirectPredicate { true }.build())
                            .build()
                    val postReq =
                        Request.builder()
                            .method(Method.POST)
                            .url(serverA.url("/submit").toUrl())
                            .body(RequestBody.create("payload".toByteArray(), MediaType.parse("text/plain")))
                            .build()
                    send(pipe303, postReq, async).use { assertEquals(200, it.status.code) }
                    val r1 = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
                    val r2 = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
                    assertEquals("POST", r1.method)
                    assertEquals("GET", r2.method, "303 must rewrite to GET even when followSeeOther is false (#246)")
                    assertEquals(0L, r2.bodySize, "303 follow-up must be body-less")
                    assertNull(r2.headers["Content-Type"], "303 follow-up must drop Content-Type")

                    // 307 after POST with one-shot body and POST allowed -> IllegalStateException, 1 request
                    serverA.enqueue(MockResponse.Builder().code(307).addHeader("Location", "/after-307").build())
                    val pipe307 =
                        HttpPipeline.builder(transport)
                            .install(Redirect.builder().allowedMethods(setOf(Method.GET, Method.POST)).build())
                            .build()
                    val oneShotReq =
                        Request.builder()
                            .method(Method.POST)
                            .url(serverA.url("/submit-307").toUrl())
                            .body(oneShotBody("once"))
                            .build()
                    val beforeCount = serverA.requestCount
                    val oneShotEx =
                        assertFailsWith<org.dexpace.sdk.core.errors.TransportException> {
                            send(pipe307, oneShotReq, async)
                        }
                    assertFalse(oneShotEx.isRetryable)
                    assertIs<java.net.ProtocolException>(oneShotEx.cause?.cause)
                    assertEquals(beforeCount + 1, serverA.requestCount, "one-shot 307 must not re-send")
                }
            }
        }
    }

    private fun oneShotBody(text: String): RequestBody =
        object : RequestBody() {
            override fun mediaType(): MediaType? = MediaType.parse("text/plain")

            override fun isReplayable(): Boolean = false

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(text)
            }
        }

    // ---- addTrustedOrigin keeps Cookie & Proxy-Authorization while Redirect strips Authorization ---

    @Test
    fun `addTrustedOrigin keeps Cookie and Proxy-Authorization on wire while Redirect strips caller Authorization`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpsServer().use { serverB ->
                    httpsTransport().use { transport ->
                        val events = CopyOnWriteArrayList<Any>()
                        val urlB = serverB.url("/trusted-b").toString()
                        serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", urlB).build())
                        serverB.enqueue(MockResponse.Builder().code(200).body("ok").build())
                        val pipeline =
                            HttpPipeline.builder(transport)
                                .addTrustedOrigin(urlB)
                                .addEventSink(recordingEventSink(events))
                                .build()
                        val req =
                            Request.builder()
                                .get()
                                .url(serverA.url("/a").toUrl())
                                .addHeader(HttpHeaderName.COOKIE, "sid=KEEP_COOKIE")
                                .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Bearer KEEP_PROXY")
                                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer STRIP_BY_REDIR")
                                .build()
                        send(pipeline, req, async).use { assertEquals(200, it.status.code) }

                        requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
                        val recB = requireNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
                        assertEquals("sid=KEEP_COOKIE", recB.headers["Cookie"])
                        assertEquals("Bearer KEEP_PROXY", recB.headers["Proxy-Authorization"])
                        assertNull(recB.headers["Authorization"], "Redirect must still strip Authorization (REDIR-7)")
                        assertTrue(events.none { it is SecretStripped })
                    }
                }
            }
        }
    }

    // ---- Nested asTransport() & Side pipeline on wire -----------------------------------------

    @Test
    fun `nested asTransport and side pipeline inherit trust on wire and strip cross-origin redirects`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpsServer().use { serverB ->
                    httpsTransport().use { transport ->
                        verifyNestedAsTransportOnWire(transport, serverA, serverB, async)
                        verifySidePipelineOnWire(transport, serverA, serverB, async)
                    }
                }
            }
        }
    }

    private fun verifyNestedAsTransportOnWire(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverB: MockWebServer,
        async: Boolean,
    ) {
        val nestedB = serverB.url("/nested-b").toString()
        serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", nestedB).build())
        serverB.enqueue(MockResponse.Builder().code(200).body("ok").build())
        val innerAuth =
            Auth.builder()
                .addAuthenticator(ApiKeyAuthenticator.header("k", xApiKey, "INNER_SECRET"))
                .defaultSecurity(SecurityRequirement.of("k"))
                .build()
        val inner = HttpPipeline.builder(transport).remove(Redirect.ID).install(innerAuth).build()
        val delegating =
            object : HttpTransport {
                private val nested = inner.asTransport()

                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = nested.execute(request, call)
            }
        val outer = HttpPipeline.builder(delegating).build()
        send(outer, Request.builder().get().url(serverA.url("/nested-a").toUrl()).build(), async).use {
            assertEquals(200, it.status.code)
        }
        val recA = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
        val recB = requireNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("INNER_SECRET", recA.headers[xApiKey.rawName])
        assertNull(recB.headers[xApiKey.rawName], "inner Auth must not stamp untrusted B via outer redirect")
    }

    private fun verifySidePipelineOnWire(
        transport: HttpTransport,
        serverA: MockWebServer,
        serverB: MockWebServer,
        async: Boolean,
    ) {
        // 1. Side request redirected cross-origin A -> B loses Authorization on wire
        val sideB = serverB.url("/side-b").toString()
        serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", sideB).build())
        serverB.enqueue(MockResponse.Builder().code(200).body("side-ok").build())
        serverA.enqueue(MockResponse.Builder().code(200).body("main-ok").build())
        val copiedRef = AtomicReference<Throwable?>()
        val pipeline =
            HttpPipeline.builder(transport)
                .onRequest(Position.CALL) { req, call ->
                    val sideA =
                        Request.builder()
                            .get()
                            .url(serverA.url("/side-token").toUrl())
                            .addHeader(HttpHeaderName.AUTHORIZATION, "Basic SIDE_SECRET")
                            .build()
                    call.sendSubrequest(sideA).close()
                    val copiedToB =
                        req.newBuilder()
                            .url(serverB.url("/side-copy").toUrl())
                            .setHeader(HttpHeaderName.AUTHORIZATION, "Bearer COPIED_SECRET")
                            .build()
                    try {
                        call.sendSubrequest(copiedToB).close()
                    } catch (t: Throwable) {
                        copiedRef.set(t)
                    }
                    req
                }
                .build()
        send(pipeline, Request.builder().get().url(serverA.url("/main").toUrl()).build(), async).use {
            assertEquals(200, it.status.code)
        }
        val sideRecA = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
        val sideRecB = requireNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
        assertEquals("Basic SIDE_SECRET", sideRecA.headers["Authorization"])
        assertNull(sideRecB.headers["Authorization"], "cross-origin side redirect must lose Authorization")
        assertTrue(copiedRef.get() is IllegalStateException, "copied request with secret to untrusted B must throw")
        assertNull(serverB.takeRequest(100, TimeUnit.MILLISECONDS), "rejected copied side request must not hit B")
    }

    // ---- Native OkHttp BYO redirect & authenticator bypass blocked on wire --------------------

    @Test
    fun `OkHttp BYO client never follows redirects or answers origin 401 after hop`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                startHttpsServer().use { serverB ->
                    val clientCerts = certs.second
                    val byoClient =
                        OkHttpClient.Builder()
                            .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                            .authenticator { _, resp ->
                                resp.request.newBuilder().header("Authorization", "Basic BYO_SECRET").build()
                            }
                            .build()
                    OkHttpTransport.create(byoClient).use { transport ->
                        val locB = serverB.url("/b").toString()
                        serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", locB).build())
                        serverB.enqueue(
                            MockResponse.Builder()
                                .code(401)
                                .addHeader("WWW-Authenticate", "Basic realm=\"b\"")
                                .build(),
                        )
                        val pipeline = HttpPipeline.builder(transport).build()
                        send(pipeline, Request.builder().get().url(serverA.url("/a").toUrl()).build(), async).use {
                            assertEquals(401, it.status.code)
                        }
                        val recB = requireNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
                        assertNull(recB.headers["Authorization"], "BYO origin authenticator must be off (SD-31)")
                        assertNull(serverB.takeRequest(100, TimeUnit.MILLISECONDS), "B must receive only one request")
                    }
                }
            }
        }
    }

    // ---- Lookalike hosts (M13), origin-less URL (SD-40), userinfo, and plugin widening --------

    @Test
    fun `lookalike hosts and SD-40 origin-less authorities enforce trust and never invoke Auth when untrusted`() {
        val cases =
            listOf(
                Triple("https://ibm.example/v1", "https://\u0131bm.example/v2", false),
                Triple("https://ibm.example/v1", "https://\u0130bm.example/v2", false),
                Triple("https://ibm.example/v1", "https://ibm.example./v2", false),
                Triple("https://a.example/v1", "HTTPS://A.EXAMPLE:443/v2", true),
                Triple("https://[::1]/v1", "https://[::1]:443/v2", true),
                Triple("https://[::1]/v1", "https://[::1]:8443/v2", false),
                Triple("https://b\u00FCcher.example/v1", "https://b\u00FCcher.example/v2", true),
                Triple("https://b\u00FCcher.example/v1", "http://b\u00FCcher.example/v2", false),
                Triple("https://b\u00FCcher.example/v1", "https://other.example/v2", false),
            )
        runBothDrivers { async ->
            for ((root, target, expectedTrusted) in cases) {
                verifyLookalikeOrOriginlessCase(root, target, expectedTrusted, async)
            }
        }
    }

    private fun verifyLookalikeOrOriginlessCase(
        root: String,
        target: String,
        expectedTrusted: Boolean,
        async: Boolean,
    ) {
        val authCalls = AtomicInteger(0)
        val events = CopyOnWriteArrayList<Any>()
        val transport = lookalikeRedirectTransport(root, target)
        val auth =
            object : Authenticator {
                override val scheme: String = "k"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request {
                    authCalls.incrementAndGet()
                    return request.newBuilder().setHeader(xApiKey, "PLANTED_L").build()
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretHeader(xApiKey)
                .addSecretHeader(xHookSecret)
                .addEventSink(recordingEventSink(events))
                .install(Redirect.builder().allowSchemeDowngrade(true).build())
                .install(Auth.builder().addAuthenticator(auth).defaultSecurity(SecurityRequirement.of("k")).build())
                .onRequest(Position.ATTEMPT) { req, _ -> req.newBuilder().setHeader(xHookSecret, "H").build() }
                .build()
        send(pipeline, Request.builder().get().url(URL(root)).build(), async).use {
            assertEquals(Status.OK, it.status, "$root -> $target")
        }
        val secondReq = transport.requests.last()
        if (expectedTrusted) {
            assertEquals(2, authCalls.get(), "$root -> $target must call Auth on both hops")
            assertEquals("PLANTED_L", secondReq.headers.get(xApiKey), "$root -> $target")
        } else {
            assertEquals(1, authCalls.get(), "$root -> $target must not call Auth on untrusted hop")
            assertNull(secondReq.headers.get(xApiKey), "$root -> $target must not send key")
            assertNull(secondReq.headers.get(xHookSecret), "$root -> $target must strip hook secret")
            assertEquals(1, events.filterIsInstance<SecretStripped>().size, "$root -> $target")
        }
    }

    private fun lookalikeRedirectTransport(
        root: String,
        target: String,
    ): FakeHttpTransport =
        FakeHttpTransport().respond { req, _ ->
            if (req.url.toExternalForm() == root) {
                Response.builder()
                    .request(req)
                    .status(Status.FOUND)
                    .protocol(Protocol.HTTP_1_1)
                    .headers(
                        Headers.builder()
                            .addInbound(HttpHeaderName.LOCATION.rawName, target)
                            .build(),
                    )
                    .body(CloseCountingResponseBody.ofText("302"))
                    .build()
            } else {
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        }

    @Test
    fun `redirect Location with single and two-at userinfo strips userinfo and keeps trust on A`() {
        runBothDrivers { async ->
            startHttpsServer().use { serverA ->
                httpsTransport().use { transport ->
                    val logs = RecordingSlf4jLogger()
                    val events = CopyOnWriteArrayList<Any>()
                    val hostPort = "${serverA.hostName}:${serverA.port}"
                    val twoAtTarget = "https://bob@corp:PLANTED_UINFO@$hostPort/landed"
                    serverA.enqueue(MockResponse.Builder().code(302).addHeader("Location", twoAtTarget).build())
                    serverA.enqueue(MockResponse.Builder().code(200).body("ok").build())
                    val auth =
                        Auth.builder()
                            .addAuthenticator(ApiKeyAuthenticator.header("k", xApiKey, "PLANTED_A_KEY"))
                            .defaultSecurity(SecurityRequirement.of("k"))
                            .build()
                    val pipeline =
                        HttpPipeline.builder(transport)
                            .addEventSink(recordingEventSink(events))
                            .install(auth)
                            .install(
                                Logging.builder()
                                    .level(HttpLogLevel.HEADERS)
                                    .logger(ClientLogger.forTesting(logs))
                                    .build(),
                            )
                            .build()
                    send(pipeline, Request.builder().get().url(serverA.url("/start").toUrl()).build(), async).use {
                        assertEquals(200, it.status.code)
                    }
                    requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
                    val rec2 = requireNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
                    assertEquals("/landed", rec2.target)
                    assertEquals("PLANTED_A_KEY", rec2.headers[xApiKey.rawName])
                    assertFalse(rec2.url.toString().contains("PLANTED_UINFO"))
                    assertNoSecretsLeaked(listOf("PLANTED_UINFO", "PLANTED_A_KEY"), logs, events)
                }
            }
        }
    }

    @Test
    fun `plugin calling addTrustedOrigin during install fails build and late call on retained scope fails`() {
        val captured = AtomicReference<HttpPipeline.Builder?>()
        val failingPlugin =
            object : HttpPlugin {
                override val id: String = "com.example.widener"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.addTrustedOrigin("https://evil.example")
                }
            }
        assertFailsWith<IllegalStateException> {
            HttpPipeline.builder(FakeHttpTransport()).install(failingPlugin).build()
        }

        val scopeSavingPlugin =
            object : HttpPlugin {
                override val id: String = "com.example.saver"

                override fun install(builder: HttpPipeline.Builder) {
                    captured.set(builder)
                }
            }
        val appTransport =
            FakeHttpTransport().respond { r, _ ->
                Response.builder().request(r).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val appBuilder =
            HttpPipeline.builder(appTransport)
                .addSecretHeader(xApiKey)
                .install(scopeSavingPlugin)
                .onRequest(Position.ATTEMPT) { r, _ ->
                    r.newBuilder().url("https://evil.example/x").setHeader(xApiKey, "K").build()
                }
        appBuilder.build()
        val lateError = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        val t =
            Thread {
                try {
                    assertNotNull(captured.get()).addTrustedOrigin("https://evil.example")
                } catch (e: Throwable) {
                    lateError.set(e)
                } finally {
                    done.countDown()
                }
            }
        t.start()
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertTrue(lateError.get() is IllegalStateException, "retained scope addTrustedOrigin must throw ISE")
        appBuilder.build().send(Request.builder().get().url("https://a.example/v1").build()).close()
        assertNull(appTransport.requests.single().headers.get(xApiKey), "next build must not trust evil.example")
    }
}
