/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.example

import mockwebserver3.MockResponse
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.serde.jackson.JacksonSerde
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Smoke test driving `ExampleApp.kt`'s wiring end-to-end against an embedded HTTPS
 * [mockwebserver3.MockWebServer]: built-in plugins, [Monitor] events, derived pipelines via
 * `newBuilder()`, and per-call [org.dexpace.sdk.core.http.request.RequestOptions].
 */
class ExampleAppTest {
    private var tls: TlsServer? = null

    @BeforeTest
    fun setUp() {
        installIoProvider()
        val server = newTlsServer()
        server.server.start()
        tls = server
    }

    @AfterTest
    fun tearDown() {
        tls?.server?.close()
        tls = null
    }

    @Test
    fun createUserAndDerivedPipelineRoundTripWithPluginsAndOptions() {
        val activeTls = checkNotNull(tls)
        activeTls.server.enqueue(
            MockResponse.Builder()
                .code(Status.CREATED.code)
                .addHeader(
                    HttpHeaderName.CONTENT_TYPE.toString(),
                    CommonMediaTypes.APPLICATION_JSON.toString(),
                )
                .body("""{"id":7,"name":"Ada Lovelace","email":"ada@example.org"}""")
                .build(),
        )
        activeTls.server.enqueue(MockResponse.Builder().code(Status.OK.code).body("ok").build())

        val monitor = Monitor.create()
        val operations = mutableListOf<String?>()
        val subscription =
            monitor.subscribe(CoreEvents.CALL_FINISHED) { event, _ ->
                operations.add(event.operationName)
            }
        val serde = JacksonSerde.withDefaults()

        subscription.use {
            activeTls.createTrustedTransport().use { transport ->
                val pipeline = buildPipeline(transport, monitor)
                val quietPipeline = deriveHealthCheckPipeline(pipeline)
                assertTrue(pipeline.describe().contains(Retry.ID))
                assertFalse(quietPipeline.describe().contains(Retry.ID))

                val user =
                    createUser(
                        pipeline = pipeline,
                        serde = serde,
                        endpoint = activeTls.server.url("/v1/users").toUrl(),
                        request = CreateUserRequest(name = "Ada Lovelace", email = "ada@example.org"),
                    )
                assertEquals(User(id = 7, name = "Ada Lovelace", email = "ada@example.org"), user)

                val health = checkHealth(quietPipeline, activeTls.server.url("/health").toUrl())
                assertEquals(Status.OK, health)
            }
        }

        val postRequest = activeTls.server.takeRequest()
        assertEquals("example-api-key", postRequest.headers[API_KEY_HEADER.toString()])
        assertNotNull(postRequest.headers[HttpHeaderName.IDEMPOTENCY_KEY.toString()])
        assertEquals("onboarding", postRequest.headers[REQUEST_TAG_HEADER.toString()])
        assertTrue(postRequest.headers[HttpHeaderName.USER_AGENT.toString()].orEmpty().contains("dexpace-example/1.0"))
        assertEquals("""{"name":"Ada Lovelace","email":"ada@example.org"}""", postRequest.body?.utf8())

        val healthRequest = activeTls.server.takeRequest()
        assertEquals("example-api-key", healthRequest.headers[API_KEY_HEADER.toString()])
        assertNull(healthRequest.headers[REQUEST_TAG_HEADER.toString()])
        assertEquals<List<String?>>(listOf("createUser", "healthCheck"), operations)
    }

    @Test
    fun basicDigestAndClientCredentialsAuthFlowsRoundTrip() {
        val activeTls = checkNotNull(tls)
        val serde = JacksonSerde.withDefaults()

        // 1. Basic auth
        activeTls.server.enqueue(MockResponse.Builder().code(Status.OK.code).body("basic-ok").build())
        // 2. Digest 401 challenge + 200 replay
        activeTls.server.enqueue(
            MockResponse.Builder()
                .code(Status.UNAUTHORIZED.code)
                .addHeader(
                    HttpHeaderName.WWW_AUTHENTICATE.rawName,
                    "Digest realm=\"example\", nonce=\"example-nonce-1\", qop=\"auth\", algorithm=SHA-256",
                )
                .build(),
        )
        activeTls.server.enqueue(MockResponse.Builder().code(Status.OK.code).body("digest-ok").build())
        // 3. OAuth 2.0 token response + 200 protected resource
        activeTls.server.enqueue(
            MockResponse.Builder()
                .code(Status.OK.code)
                .addHeader(HttpHeaderName.CONTENT_TYPE.toString(), CommonMediaTypes.APPLICATION_JSON.toString())
                .body("""{"access_token":"example-access-token","token_type":"Bearer","expires_in":3600}""")
                .build(),
        )
        activeTls.server.enqueue(MockResponse.Builder().code(Status.OK.code).body("oauth-ok").build())

        activeTls.createTrustedTransport().use { transport ->
            assertEquals("basic-ok", callWithBasicAuth(transport, activeTls.server.url("/v1/basic").toUrl()))
            assertEquals("digest-ok", callWithDigestAuth(transport, activeTls.server.url("/v1/digest").toUrl()))
            assertEquals(
                "oauth-ok",
                callWithClientCredentials(
                    transport = transport,
                    serde = serde,
                    tokenUrl = activeTls.server.url("/oauth/token").toString(),
                    endpoint = activeTls.server.url("/v1/protected").toUrl(),
                ),
            )
        }

        val basicReq = activeTls.server.takeRequest()
        assertTrue(basicReq.headers["Authorization"].orEmpty().startsWith("Basic "))

        val digestInitial = activeTls.server.takeRequest()
        assertNull(digestInitial.headers["Authorization"])
        val digestReplay = activeTls.server.takeRequest()
        val digestHeader = digestReplay.headers["Authorization"].orEmpty()
        assertTrue(digestHeader.startsWith("Digest "), "expected Digest header, got $digestHeader")
        assertTrue(digestHeader.contains("realm=\"example\""), digestHeader)
        assertTrue(digestHeader.contains("nonce=\"example-nonce-1\""), digestHeader)

        val tokenReq = activeTls.server.takeRequest()
        assertEquals("/oauth/token", tokenReq.url.encodedPath)
        assertTrue(tokenReq.headers["Authorization"].orEmpty().startsWith("Basic "))
        assertEquals("grant_type=client_credentials", tokenReq.body?.utf8())

        val protectedReq = activeTls.server.takeRequest()
        assertEquals("/v1/protected", protectedReq.url.encodedPath)
        assertEquals("Bearer example-access-token", protectedReq.headers["Authorization"])
    }
}
