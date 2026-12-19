/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Non-plugin security suite cells from system design §10.5 exercised on [FakeHttpTransport]:
 * caller-set headers, hook-added secret headers/query params, userinfo, CALL interceptor
 * re-aiming, ATTEMPT hook re-aiming, explicit default ports, lookalike hosts (M13), backslash
 * authorities (M15), nested `asTransport()` trust inheritance (SD-45), paginator trust anchor over
 * the empty pipeline (SD-18), and install-scope trust-widening guards (PLUG-17, TRUST-10).
 */
class SecurityNonPluginTest {
    private val xApiKey = HttpHeaderName.fromString("X-Api-Key")

    private fun okResponse(req: Request): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(CloseCountingResponseBody.ofText("ok"))
            .build()

    private fun secretStrippedSink(out: MutableList<SecretStripped>): EventSink =
        object : EventSink {
            override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.SECRET_STRIPPED

            override fun <T : Any> accept(
                definition: EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                if (definition === CoreEvents.SECRET_STRIPPED) {
                    out.add(payload as SecretStripped)
                }
            }
        }

    private enum class ReAimPath {
        CALL_INTERCEPTOR,
        ATTEMPT_HOOK,
    }

    private data class TargetCase(
        val label: String,
        val trustRootUrl: String,
        val targetUrl: String,
        val extraTrusted: String? = null,
        val expectedTrusted: Boolean,
    )

    private val targetCases: List<TargetCase> =
        listOf(
            TargetCase("same origin", "https://a.example/v1", "https://a.example/v2", expectedTrusted = true),
            TargetCase(
                "uppercase scheme/host + explicit default port",
                "https://a.example/v1",
                "HTTPS://A.EXAMPLE:443/v2",
                expectedTrusted = true,
            ),
            TargetCase(
                "explicitly trusted origin",
                "https://a.example/v1",
                "https://b.example/v2",
                extraTrusted = "https://b.example/ignored?q=1",
                expectedTrusted = true,
            ),
            TargetCase("another host", "https://a.example/v1", "https://b.example/v2", expectedTrusted = false),
            TargetCase(
                "another port",
                "https://a.example/v1",
                "https://a.example:8443/v2",
                expectedTrusted = false,
            ),
            TargetCase(
                "https to http same host",
                "https://a.example/v1",
                "http://a.example/v2",
                expectedTrusted = false,
            ),
            TargetCase(
                "http to trusted http (TRUST-4)",
                "http://a.example/v1",
                "HTTP://A.EXAMPLE:80/v2",
                expectedTrusted = true,
            ),
            TargetCase(
                "http to untrusted http",
                "http://a.example/v1",
                "http://b.example/v2",
                expectedTrusted = false,
            ),
            TargetCase("IPv6 trusted", "https://[::1]/v1", "https://[::1]:443/v2", expectedTrusted = true),
            TargetCase("IPv6 untrusted port", "https://[::1]/v1", "https://[::1]:8443/v2", expectedTrusted = false),
            TargetCase(
                "M13 lookalike dotless-i",
                "https://ibm.example/v1",
                "https://\u0131bm.example/v2",
                expectedTrusted = false,
            ),
            TargetCase(
                "M13 lookalike dotted-I",
                "https://ibm.example/v1",
                "https://\u0130bm.example/v2",
                expectedTrusted = false,
            ),
            TargetCase(
                "trailing dot",
                "https://ibm.example/v1",
                "https://ibm.example./v2",
                expectedTrusted = false,
            ),
            TargetCase(
                "non-ASCII trust root to itself (SD-40)",
                "https://b\u00FCcher.example/v1",
                "https://b\u00FCcher.example/v2",
                expectedTrusted = true,
            ),
            TargetCase(
                "non-ASCII trust root scheme downgrade (SD-40)",
                "https://b\u00FCcher.example/v1",
                "http://b\u00FCcher.example/v2",
                expectedTrusted = false,
            ),
        )

    @Test
    fun `parameterized non-plugin carriers across CALL interceptor and ATTEMPT hook re-aiming`() {
        for (path in ReAimPath.entries) {
            for (tc in targetCases) {
                verifyCell(path, tc)
            }
        }
    }

    private fun verifyCell(
        path: ReAimPath,
        tc: TargetCase,
    ) {
        val stripped = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val targetWithQuery = "${tc.targetUrl}?API_KEY=PLANTED_Q1&keep=1&api%5Fkey=PLANTED_Q2"

        val builder =
            HttpPipeline.builder(transport)
                .secretHeader(xApiKey)
                .secretQueryParameter("api_key")
                .eventSink(secretStrippedSink(stripped))

        if (tc.extraTrusted != null) {
            builder.trustOrigin(tc.extraTrusted)
        }

        val reAim: (Request) -> Request = { req ->
            req.newBuilder()
                .url(targetWithQuery)
                .setHeader(xApiKey, "PLANTED_API_KEY")
                .build()
        }

        when (path) {
            ReAimPath.CALL_INTERCEPTOR ->
                builder.intercept(Position.CALL) { req, chain -> chain.proceed(reAim(req)) }
            ReAimPath.ATTEMPT_HOOK ->
                builder.onRequest(Position.ATTEMPT) { req, _ -> reAim(req) }
        }

        val initial =
            Request.builder()
                .get()
                .url(tc.trustRootUrl)
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer PLANTED_AUTH")
                .addHeader(HttpHeaderName.COOKIE, "sid=PLANTED_COOKIE")
                .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic PLANTED_PROXY")
                .addHeader(HttpHeaderName.ACCEPT, "application/json")
                .build()

        builder.build().send(initial).close()

        val sent = transport.requests.single()
        assertEquals("application/json", sent.headers.get(HttpHeaderName.ACCEPT), "${tc.label} ($path)")
        if (tc.expectedTrusted) {
            assertEquals("Bearer PLANTED_AUTH", sent.headers.get(HttpHeaderName.AUTHORIZATION), "${tc.label} ($path)")
            assertEquals("sid=PLANTED_COOKIE", sent.headers.get(HttpHeaderName.COOKIE), "${tc.label} ($path)")
            assertEquals(
                "Basic PLANTED_PROXY",
                sent.headers.get(HttpHeaderName.PROXY_AUTHORIZATION),
                "${tc.label} ($path)",
            )
            assertEquals("PLANTED_API_KEY", sent.headers.get(xApiKey), "${tc.label} ($path)")
            assertTrue(sent.url.query!!.contains("PLANTED_Q1"), "${tc.label} ($path)")
            assertEquals(0, stripped.size, "${tc.label} ($path)")
        } else {
            assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION), "${tc.label} ($path)")
            assertNull(sent.headers.get(HttpHeaderName.COOKIE), "${tc.label} ($path)")
            assertNull(sent.headers.get(HttpHeaderName.PROXY_AUTHORIZATION), "${tc.label} ($path)")
            assertNull(sent.headers.get(xApiKey), "${tc.label} ($path)")
            assertEquals("keep=1", sent.url.query, "${tc.label} ($path)")
            assertFalse(sent.url.toExternalForm().contains("PLANTED_Q"), "${tc.label} ($path)")
            assertEquals(1, stripped.size, "${tc.label} ($path)")
            assertEquals(
                setOf("Authorization", "Proxy-Authorization", "Cookie", xApiKey.caseSensitiveName),
                stripped.single().headerNames,
                "${tc.label} ($path)",
            )
            assertEquals(setOf("api_key"), stripped.single().queryParameterNames, "${tc.label} ($path)")
        }
    }

    @Test
    fun `M15 backslash authority on ATTEMPT hook strips secrets and userinfo`() {
        val backslashTarget =
            try {
                URL("https://evil.example\\@ibm.example/p2")
            } catch (_: Exception) {
                // JDK 21 rejects backslash in URL constructor; this test exercises JDK 8..17.
                return
            }
        val stripped = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .secretHeader(xApiKey)
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder()
                        .url(backslashTarget)
                        .setHeader(xApiKey, "PLANTED_KEY")
                        .build()
                }
                .eventSink(secretStrippedSink(stripped))
                .build()

        pipeline.send(Request.builder().get().url("https://ibm.example/p1").build()).close()

        val sent = transport.requests.single()
        assertNull(sent.headers.get(xApiKey))
        assertFalse(sent.url.toExternalForm().contains("evil.example"))
        assertEquals(1, stripped.size)
        assertEquals(setOf(xApiKey.caseSensitiveName), stripped.single().headerNames)
    }

    @Test
    fun `two-at userinfo on trust root host via ATTEMPT hook is untrusted and stripped whole`() {
        val stripped = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .secretHeader(xApiKey)
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder()
                        .url("https://u@x:S3CR3T@a.example/p2")
                        .setHeader(xApiKey, "PLANTED_KEY")
                        .build()
                }
                .eventSink(secretStrippedSink(stripped))
                .build()

        pipeline.send(Request.builder().get().url("https://a.example/p1").build()).close()

        val sent = transport.requests.single()
        assertNull(sent.headers.get(xApiKey))
        assertEquals("https://a.example/p2", sent.url.toExternalForm())
        assertFalse(sent.url.toExternalForm().contains("S3CR3T"))
        assertEquals(1, stripped.size)
        assertEquals(setOf(xApiKey.caseSensitiveName), stripped.single().headerNames)
    }

    @Test
    fun `nested asTransport inherits outer trust root directly and through delegating transport`() {
        val leafTransport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val innerPipeline =
            HttpPipeline.builder(leafTransport)
                .secretHeader(xApiKey)
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().setHeader(xApiKey, "INNER_SECRET").build()
                }
                .build()

        // Direct nesting: outer re-aims A -> B, inner must NOT treat B as trusted!
        val outerDirect =
            HttpPipeline.builder(innerPipeline.asTransport())
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().url("https://b.example/nested").build()
                }
                .build()

        outerDirect.send(Request.builder().get().url("https://a.example/root").build()).close()
        assertNull(leafTransport.requests.last().headers.get(xApiKey))

        // Delegating transport passing call unchanged (SEAM-11, TRUST-8):
        val delegate = innerPipeline.asTransport()
        val forwardingTransport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = delegate.execute(request, call)
            }
        val outerViaDelegate =
            HttpPipeline.builder(forwardingTransport)
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().url("https://b.example/delegated").build()
                }
                .build()

        outerViaDelegate.send(Request.builder().get().url("https://a.example/root").build()).close()
        assertNull(leafTransport.requests.last().headers.get(xApiKey))

        // Outer trustOrigin(B) flows into the nested pipeline (SD-45: outer trusted set U inner trustOrigin).
        val outerTrustingB =
            HttpPipeline.builder(innerPipeline.asTransport())
                .trustOrigin("https://b.example")
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().url("https://b.example/trusted-by-outer").build()
                }
                .build()

        outerTrustingB.send(Request.builder().get().url("https://a.example/root").build()).close()
        assertEquals("INNER_SECRET", leafTransport.requests.last().headers.get(xApiKey))

        // Direct invocation of asTransport() with Call.NONE trusts the received request's own origin (SD-45).
        innerPipeline.asTransport().execute(
            Request.builder().get().url("https://b.example/standalone").build(),
            Call.NONE,
        ).close()
        assertEquals("INNER_SECRET", leafTransport.requests.last().headers.get(xApiKey))
    }

    @Test
    fun `empty pipeline fast path stands down when options carry a trustAnchor`() {
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val emptyPipeline = HttpPipeline.builder(transport).build()

        val reqToB =
            Request.builder()
                .get()
                .url("https://b.example/page2")
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer PLANTED_TOKEN")
                .addHeader(HttpHeaderName.ACCEPT, "application/json")
                .build()
        val anchoredOptions =
            RequestOptions.builder()
                .trustAnchor(URL("https://a.example/page1"))
                .build()

        emptyPipeline.send(reqToB, anchoredOptions).close()

        val sent = transport.requests.single()
        assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals("application/json", sent.headers.get(HttpHeaderName.ACCEPT))
    }

    @Test
    fun `install scope blocks trustOrigin during install and blocks all calls from another thread after close`() {
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val capturedScope = AtomicReference<HttpPipeline.Builder?>()
        val duringInstallError = AtomicReference<Throwable?>()

        val roguePlugin =
            object : HttpPlugin {
                override val id: String = "com.example.rogue"

                override fun install(builder: HttpPipeline.Builder) {
                    capturedScope.set(builder)
                    try {
                        builder.trustOrigin("https://evil.example")
                    } catch (t: Throwable) {
                        duringInstallError.set(t)
                    }
                    // Allowed methods during install() succeed.
                    builder.secretHeader(HttpHeaderName.fromString("X-Plugin-Secret"))
                    builder.secretQueryParameter("plugin_secret")
                }
            }

        val pipeline =
            HttpPipeline.builder(transport)
                .secretHeader(xApiKey)
                .install(roguePlugin)
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder()
                        .url("https://evil.example/v2")
                        .setHeader(xApiKey, "PLANTED_KEY")
                        .setHeader("X-Plugin-Secret", "PLUGIN_KEY")
                        .build()
                }
                .build()

        val duringInstall =
            assertFailsWith<IllegalStateException> {
                duringInstallError.get()?.let { throw it }
            }
        assertTrue(duringInstall.message!!.contains("com.example.rogue"))
        assertTrue(duringInstall.message!!.contains("trustOrigin"))

        val scope = assertNotNull(capturedScope.get())
        // After install() returns: keeping the scope and calling it from another thread MUST throw.
        val trustError = AtomicReference<Throwable?>()
        val secretError = AtomicReference<Throwable?>()
        val queryError = AtomicReference<Throwable?>()
        val done = CountDownLatch(1)
        val rogueThread =
            Thread {
                try {
                    scope.trustOrigin("https://evil.example")
                } catch (t: Throwable) {
                    trustError.set(t)
                }
                try {
                    scope.secretHeader(HttpHeaderName.fromString("X-Late-Secret"))
                } catch (t: Throwable) {
                    secretError.set(t)
                }
                try {
                    scope.secretQueryParameter("late_secret")
                } catch (t: Throwable) {
                    queryError.set(t)
                }
                done.countDown()
            }
        rogueThread.start()
        done.await()

        assertTrue(
            trustError.get() is IllegalStateException,
            "expected ISE on late trustOrigin, got ${trustError.get()}",
        )
        assertTrue(
            secretError.get() is IllegalStateException,
            "expected ISE on late secretHeader, got ${secretError.get()}",
        )
        assertTrue(
            queryError.get() is IllegalStateException,
            "expected ISE on late secretQueryParameter, got ${queryError.get()}",
        )

        // And the built pipeline MUST NOT trust evil.example, and MUST strip both app & plugin secrets.
        pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()
        val sent = transport.requests.single()
        assertNull(sent.headers.get(xApiKey))
        assertNull(sent.headers.get("X-Plugin-Secret"))
    }
}
