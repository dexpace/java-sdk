/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.net.URL
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OutboundSecretFilterTest {
    private val xApiKey = HttpHeaderName.of("X-Api-Key")

    @Test
    fun `builtInHeaders contains exactly Authorization, Proxy-Authorization, and Cookie`() {
        assertEquals(
            setOf(
                HttpHeaderName.AUTHORIZATION,
                HttpHeaderName.PROXY_AUTHORIZATION,
                HttpHeaderName.COOKIE,
            ),
            OutboundSecretFilter.builtInHeaders,
        )
        assertFalse(xApiKey in OutboundSecretFilter.builtInHeaders)
    }

    @Test
    fun `trusted origin request is returned untouched on both https and http`() {
        val events = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretHeader(xApiKey)
                .addSecretQueryParameter("api_key")
                .addEventSink(secretStrippedSink(events))
                .build()

        // TRUST-4: trusted http:// keeps caller-set Cookie, Authorization, query param, and userinfo.
        val httpReq =
            Request.builder()
                .get()
                .url("http://user:pass@api.example/v1?api_key=k1&a=1")
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer tok")
                .addHeader(HttpHeaderName.COOKIE, "sid=abc")
                .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic cDp4")
                .addHeader(xApiKey, "secret-key")
                .build()

        pipeline.send(httpReq).close()
        assertEquals(0, events.size)
        val sent = transport.requests.single()
        assertSame(httpReq, sent)
        assertEquals("sid=abc", sent.headers.get(HttpHeaderName.COOKIE))
        assertEquals("secret-key", sent.headers.get(xApiKey))
    }

    @Test
    fun `strips built-in, repeated, and case-insensitive registered headers while keeping non-secret ones`() {
        val events = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretHeader(xApiKey)
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder()
                        .url("https://evil.example/v1")
                        .addHeader("x-api-key", "k1")
                        .addHeader("X-API-KEY", "k2")
                        .addHeader(HttpHeaderName.COOKIE, "c1=v1")
                        .addHeader(HttpHeaderName.COOKIE, "c2=v2")
                        .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer tok")
                        .addHeader(HttpHeaderName.PROXY_AUTHORIZATION, "Basic cDp4")
                        .addHeader("X-Caller-Unregistered", "keep-me")
                        .addHeader(HttpHeaderName.ACCEPT, "application/json")
                        .build()
                }
                .addEventSink(secretStrippedSink(events))
                .build()

        pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()

        val sent = transport.requests.single()
        assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION))
        assertNull(sent.headers.get(HttpHeaderName.PROXY_AUTHORIZATION))
        assertNull(sent.headers.get(HttpHeaderName.COOKIE))
        assertTrue(sent.headers.values(HttpHeaderName.COOKIE).isEmpty())
        assertNull(sent.headers.get(xApiKey))
        assertTrue(sent.headers.values(xApiKey).isEmpty())
        // TRUST-2 / TRUST-6: unregistered caller header and non-secret headers survive.
        assertEquals("keep-me", sent.headers.get("X-Caller-Unregistered"))
        assertEquals("application/json", sent.headers.get(HttpHeaderName.ACCEPT))

        assertEquals(1, events.size)
        assertEquals(
            setOf("Authorization", "Proxy-Authorization", "Cookie", xApiKey.rawName),
            events.single().headerNames,
        )
        assertEquals("https://evil.example", events.single().targetOrigin)
    }

    @Test
    fun `strips single-at and two-at userinfo whole on untrusted origin`() {
        val events = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder()
                        .url("https://bob@corp.example:S3CR3T@evil.example:8443/v1/items?a=1#frag")
                        .build()
                }
                .addEventSink(secretStrippedSink(events))
                .build()

        pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()

        val sent = transport.requests.single()
        assertEquals("https://evil.example:8443/v1/items?a=1#frag", sent.url.toExternalForm())
        assertFalse(sent.url.toExternalForm().contains("S3CR3T"))
        assertFalse(sent.url.toExternalForm().contains("bob"))
        assertEquals(1, events.size)
        assertEquals("https://evil.example:8443", events.single().targetOrigin)
        assertFalse(events.single().targetOrigin.contains("S3CR3T"))
    }

    @Test
    fun `strips userinfo and secret query even when the stripped spelling no longer parses`() {
        // URL accepts this two-at spelling, but the rebuilt `http://x@[bad/...` does not parse; the
        // request must still leave without what was stripped, never fall back to the original (TRUST-3).
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretQueryParameter("api_key")
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().rewrittenUrl(URL("http://u:pw@x@[bad/p?api_key=SECRET&k=v")).build()
                }
                .build()

        pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()

        val sent = transport.requests.single().url.toExternalForm()
        assertFalse(sent.contains("pw"), sent)
        assertFalse(sent.contains("SECRET"), sent)
        assertTrue(sent.contains("k=v"), sent)
        // The host TRUST-3 judged stays the host where this JDK's URL holds it, as JDK 8's does
        // `[bad`; where it refuses it, as JDK 21's does, the authority is dropped. A path segment
        // never becomes the host.
        assertEquals(if (urlHolds("[bad", -1)) "http://[bad/p?k=v" else "http:/p?k=v", sent)
    }

    @Test
    fun `a stripped spelling that no longer parses keeps a bracketed host's port where URL holds it`() {
        // `http://x@[bad]:8443/...` does not parse once stripped, so the URL is rebuilt from its
        // parts: where this JDK's URL holds `[bad]`, it stays the host and 8443 the port, never
        // folded into the host; where it refuses it, the authority is dropped (TRUST-3).
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretQueryParameter("api_key")
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder().rewrittenUrl(URL("http://u:pw@x@[bad]:8443/p?api_key=SECRET&k=v")).build()
                }
                .build()

        pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()

        val sent = transport.requests.single().url
        if (urlHolds("[bad]", 8443)) {
            assertEquals("[bad]", sent.host)
            assertEquals(8443, sent.port)
        } else {
            assertTrue(sent.authority.isNullOrEmpty(), "$sent")
        }
        assertEquals("/p?k=v", sent.file)
    }

    @Test
    fun `a stripped host stays where this JDK's URL holds it and is dropped where it refuses it`() {
        // JDK 21's URL refuses a bracketed host that is no IPv6 literal, and an unclosed `[`, which
        // JDK 8's holds as written. The check never throws (TRUST-3): it keeps such a host where
        // this JDK's URL holds it and drops the authority where it refuses it.
        val hosts = listOf("[a:b]" to 80, "[g::1]" to 80, "[]" to -1, "[v1.x]" to 80, "[bad]" to 8443, "[bad" to -1)
        val sent =
            hosts.associate { (host, port) ->
                val hostAndPort = if (port < 0) host else "$host:$port"
                val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .addSecretQueryParameter("api_key")
                        .onRequest(Position.ATTEMPT) { req, _ ->
                            val target = URL("http://u:pw@x@$hostAndPort/p?api_key=SECRET&k=v")
                            req.newBuilder().rewrittenUrl(target).build()
                        }
                        .build()
                pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()
                hostAndPort to transport.requests.single().url.toExternalForm()
            }

        val expected =
            hosts.associate { (host, port) ->
                val hostAndPort = if (port < 0) host else "$host:$port"
                hostAndPort to if (urlHolds(host, port)) "http://$hostAndPort/p?k=v" else "http:/p?k=v"
            }
        assertEquals(expected, sent)
    }

    /** Whether this JDK's `URL` holds [host] and [port] as written: JDK 8's holds `[bad]`, JDK 21's does not. */
    private fun urlHolds(
        host: String,
        port: Int,
    ): Boolean = runCatching { URL("http", host, port, "/") }.isSuccess

    @Test
    fun `a stripped spelling with no origin loses its authority rather than throwing`() {
        // `b:-5`, `b:abc` and `b:99999999999` name no port a URL can hold as written; `a:b:80` and
        // `1:2:3:4:5:6:7:8:80` a host with a colon outside brackets, which URL would bracket into an
        // IPv6 literal nobody wrote; and `[a]b:c:80`, `[1:2`, `[1:2]x]`, `[a:1][b]` and `[a[1:2]` a
        // host with a colon that is not one bracketed literal. The check never throws (TRUST-3): it
        // drops the authority, which no transport sends, and never folds the port into the host or
        // brackets the host.
        val authorities =
            listOf(
                "b:-5",
                "b:abc",
                "b:99999999999",
                "a:b:80",
                "1:2:3:4:5:6:7:8:80",
                "[a]b:c:80",
                "[1:2",
                "[1:2]x]",
                "[a:1][b]",
                "[a[1:2]",
            )
        val sent =
            authorities.associateWith { authority ->
                val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
                val pipeline =
                    HttpPipeline.builder(transport)
                        .addSecretQueryParameter("api_key")
                        .onRequest(Position.ATTEMPT) { req, _ ->
                            req.newBuilder().rewrittenUrl(URL("http://u:pw@x@$authority/p?api_key=SECRET&k=v")).build()
                        }
                        .build()
                pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()
                transport.requests.single().url.toExternalForm()
            }

        // Every row is checked, so one run names each authority that kept a host.
        assertEquals(authorities.associateWith { "http:/p?k=v" }, sent)
    }

    @Test
    fun `strips secret query names decoded and case-insensitively while keeping remaining query byte-exact`() {
        val events = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretQueryParameter("api_key")
                .onRequest(Position.ATTEMPT) { req, _ ->
                    // SD-41 deciding input: API_KEY and api%5Fkey both match api_key.
                    req.newBuilder()
                        .url("https://evil.example/v1?API_KEY=k1&a=1&api%5Fkey=k2")
                        .build()
                }
                .addEventSink(secretStrippedSink(events))
                .build()

        pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()

        val sent = transport.requests.single()
        assertEquals("https://evil.example/v1?a=1", sent.url.toExternalForm())
        assertEquals(1, events.size)
        assertEquals(setOf("api_key"), events.single().queryParameterNames)
    }

    @Test
    fun `strips secret query parameters across semicolon separators and preserves percent-encoding`() {
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretQueryParameter("api_key")
                .onRequest(Position.ATTEMPT) { req, _ -> req }
                .build()

        // Run direct untrusted stripping across semicolon and byte-exact preservation cases.
        val cases =
            listOf(
                "https://evil.example/p?api-version=1;api_key=S3CR3T&b=2%20c%2F%26" to
                    "https://evil.example/p?api-version=1&b=2%20c%2F%26",
                "https://evil.example/p?a=1;API_KEY=S3CR3T;b=2" to
                    "https://evil.example/p?a=1;b=2",
                "https://evil.example/p?api%5Fkey=S3CR3T;a=1" to
                    "https://evil.example/p?a=1",
                "https://evil.example/p?api_key=S3CR3T" to
                    "https://evil.example/p",
                "https://evil.example/p?api_key=S3CR3T#keep" to
                    "https://evil.example/p#keep",
                "https://evil.example/p?api_key&a=1" to
                    "https://evil.example/p?a=1",
            )
        for ((input, expected) in cases) {
            val req = Request.builder().get().url(input).build()
            val cleaned =
                OutboundSecretFilter.stripUntrusted(
                    request = req,
                    call = Call.NONE,
                    secretHeaders = pipeline.plan.secretHeaders,
                    secretQueryParamsNormalized = pipeline.plan.secretQueryParamNames,
                )
            assertEquals(expected, cleaned.url.toExternalForm(), "mismatch for input=$input")
        }
    }

    @Test
    fun `does not emit SecretStripped when untrusted request carries no secrets`() {
        val events = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretHeader(xApiKey)
                .addSecretQueryParameter("api_key")
                .onRequest(Position.ATTEMPT) { req, _ ->
                    req.newBuilder()
                        .url("https://evil.example/v1?safe=1")
                        .addHeader(HttpHeaderName.ACCEPT, "application/json")
                        .build()
                }
                .addEventSink(secretStrippedSink(events))
                .build()

        pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()
        assertEquals(0, events.size)
        assertEquals("https://evil.example/v1?safe=1", transport.requests.single().url.toExternalForm())
    }

    @Test
    fun `secret check runs after Auth slot and judges Auth output origin`() {
        val events = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val reAimingAuthSlot =
            object : SlotStage {
                override val description: String = "test-reaiming-auth"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response {
                    val stampedAndReAimed =
                        request.newBuilder()
                            .url("https://evil.example/reaimed")
                            .setHeader(xApiKey, "AUTH_STAMPED_SECRET")
                            .build()
                    return call.descend(nextStage, stampedAndReAimed, chainAttributes)
                }
            }

        val pipeline =
            HttpPipeline.builder(transport)
                .addSecretHeader(xApiKey)
                .withSlot(SlotKind.AUTH, reAimingAuthSlot)
                .addEventSink(secretStrippedSink(events))
                .build()

        pipeline.send(Request.builder().get().url("https://a.example/v1").build()).close()

        val sent = transport.requests.single()
        assertEquals("https://evil.example/reaimed", sent.url.toExternalForm())
        assertNull(sent.headers.get(xApiKey))
        assertEquals(1, events.size)
        assertEquals(setOf(xApiKey.rawName), events.single().headerNames)
    }

    @Test
    fun `no-authority URL never throws and strips secrets`() {
        val events = mutableListOf<SecretStripped>()
        val transport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .addEventSink(secretStrippedSink(events))
                .build()

        val req =
            Request.builder()
                .get()
                .url(URL("https:evil.example/p"))
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer secret")
                .build()

        // An origin-less URL is untrusted: the check strips its secrets and never throws (TRUST-3).
        // The engine runs it, as Redirect and Retry are installed; the next test covers the fast paths.
        pipeline.send(req).close()
        val sent = transport.requests.single()
        assertNull(sent.headers.get(HttpHeaderName.AUTHORIZATION))
        assertEquals(1, events.size)
        assertEquals("[malformed url]", events.single().targetOrigin)
    }

    @Test
    fun `empty pipeline strips secrets from a URL with no origin on both fast-path shapes`() {
        // SD-18: an empty pipeline's fast paths, with and without a timeout, stand down for a URL
        // with no valid origin, so the engine still strips its secrets. The transport is
        // blocking-only: FakeHttpTransport overrides executeAsync, which keeps a pipeline off both
        // fast paths whatever the URL.
        val sent = ArrayList<Request>()
        val sender =
            Sender.of(
                HttpTransport { req, _ ->
                    sent.add(req)
                    okResponse(req)
                },
            )
        val req =
            Request.builder()
                .get()
                .url(URL("https:evil.example/p"))
                .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer secret")
                .build()

        sender.send(req).close()
        sender.send(req, RequestOptions.builder().timeout(Duration.ofSeconds(30)).build()).close()

        assertEquals(2, sent.size)
        for (each in sent) {
            assertNull(each.headers.get(HttpHeaderName.AUTHORIZATION))
        }
    }

    @Test
    fun `describe lists trusted origins and secret registry names and newBuilder preserves them`() {
        val transport = FakeHttpTransport()
        val original =
            HttpPipeline.builder(transport)
                .addTrustedOrigin("HTTPS://u:S3CR3T@Partner.Example:443/v1?q=SECRET")
                .addSecretHeader(xApiKey)
                .addSecretQueryParameter("api_key")
                .build()

        val desc = original.describe()
        assertTrue(desc.contains("https://partner.example"))
        assertTrue(desc.contains("Authorization"))
        assertTrue(desc.contains("Proxy-Authorization"))
        assertTrue(desc.contains("Cookie"))
        assertTrue(desc.contains(xApiKey.rawName))
        assertTrue(desc.contains("api_key"))
        assertFalse(desc.contains("S3CR3T"))
        assertFalse(desc.contains("SECRET"))

        val derived =
            original.newBuilder()
                .addTrustedOrigin("https://cdn.example")
                .addSecretHeader(HttpHeaderName.of("X-Extra-Secret"))
                .build()

        assertFalse(original.describe().contains("https://cdn.example"))
        assertFalse(original.describe().contains("X-Extra-Secret"))
        assertTrue(derived.describe().contains("https://partner.example"))
        assertTrue(derived.describe().contains("https://cdn.example"))
        assertTrue(derived.describe().contains(xApiKey.rawName))
        assertTrue(derived.describe().contains("X-Extra-Secret"))
    }
}
