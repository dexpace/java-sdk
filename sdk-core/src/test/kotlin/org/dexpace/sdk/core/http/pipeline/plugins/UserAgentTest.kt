/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.SdkInfo
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import java.util.concurrent.Executor
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Port of `ClientIdentityStepTest` for the [UserAgent] built-in CALL plugin (SD-66, RECOV-33).
 * Every behavioural assertion runs through both the blocking (`send`) and asynchronous
 * (`sendAsync`) drivers.
 *
 * Legacy `ClientIdentityStepTest` dispositions (design §10.1 / plan §2.2):
 * - `default step on a request with no User-Agent sets dexpace-sdk and jvm tokens` → *row*:
 *   `default plugin on request with no User-Agent sets dexpace-sdk and jvm tokens`.
 * - `append mode prepends caller's User-Agent to the SDK tokens` → *row*: `append mode appends
 *   SDK tokens after existing User-Agent`.
 * - `replace mode overwrites caller's User-Agent with the SDK tokens` → *row*: `replace mode
 *   overwrites all existing header values with token line`.
 * - `custom token list joins tokens with single spaces` → *row*: `custom tokens join with single
 *   spaces and discard default seed on first addToken`.
 * - `custom header name emits the token line on that header instead of User-Agent` → *row*:
 *   `custom header name writes to that header instead of User-Agent`.
 * - `empty token list is a no-op — request is returned unchanged` → *changed*: `empty token is a
 *   no-op and leaves existing header unchanged` (via `addToken("")`, as `Builder.tokens` is
 *   omitted by §6.8).
 * - `append mode preserves every pre-existing value of a multi-valued header` → *row*: `append
 *   mode preserves every pre-existing value of a multi-valued header`.
 * - `an all-blank token list is a no-op and emits no header` → *row*: `blank token list is a
 *   no-op and emits no header`.
 * - `builder addToken with name and version composes the slash-separated form` → *dropped*:
 *   two-arg `addToken(name, version)` overload is omitted by §6.8.
 * - `builder addToken discards the default seed on first explicit token` → *row*: `custom tokens
 *   join with single spaces and discard default seed on first addToken`.
 * - `step is invocable via the RequestPipelineStep execute method` → *changed*: invoked through
 *   `HttpPipeline.send` / `sendAsync` (no `RequestPipelineStep` contract).
 * - `newBuilder round-trips an instance's tokens, header, and mode` → *row*: `newBuilder
 *   round-trips configuration without mutating original`.
 * - `newBuilder preserves the original when a derived field is changed` → *row*: `newBuilder
 *   round-trips configuration without mutating original`.
 * - `newBuilder treats copied tokens as caller-owned so addToken appends` → *row*: `newBuilder
 *   round-trips configuration without mutating original`.
 * - `newBuilder round-trips the default-seeded tokens` → *row*: `newBuilder round-trips
 *   default-seeded tokens`.
 * - `case-insensitive existing User-Agent header is still detected for Append` → *row*:
 *   `case-insensitive existing User-Agent header is detected for APPEND`.
 */
class UserAgentTest {
    private val directExecutor = Executor { command -> command.run() }

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun forEachDriver(block: (send: (HttpPipeline, Request) -> Response, label: String) -> Unit) {
        block({ pipeline, req -> pipeline.send(req) }, "sync")
        block({ pipeline, req -> pipeline.sendAsync(req, RequestOptions.EMPTY, directExecutor).join() }, "async")
    }

    private fun baseRequest(): Request =
        Request.builder()
            .method(Method.GET)
            .url("https://api.example.com/x")
            .build()

    private fun sendWith(
        plugin: UserAgent,
        req: Request,
        send: (HttpPipeline, Request) -> Response,
    ): Request {
        val transport = FakeHttpTransport(asyncMode = true).enqueue { status(200) }
        val pipeline = HttpPipeline.builder(transport).install(plugin).build()
        send(pipeline, req).close()
        return transport.requests.single()
    }

    @Test
    fun `default plugin on request with no User-Agent sets dexpace-sdk and jvm tokens`() {
        val plugin = UserAgent.builder().build()
        val expected = "dexpace-sdk/${SdkInfo.sdkVersion} jvm/${SdkInfo.javaVersion}"
        forEachDriver { send, label ->
            val sent = sendWith(plugin, baseRequest(), send)
            val ua = assertNotNull(sent.headers.get(HttpHeaderName.USER_AGENT), "[$label] User-Agent missing")
            assertTrue(ua.startsWith("dexpace-sdk/"), "[$label] Expected dexpace-sdk/ prefix, got $ua")
            assertTrue(ua.contains(" jvm/"), "[$label] Expected jvm/ token, got $ua")
            assertEquals(expected, ua, "[$label]")
        }
    }

    @Test
    fun `append mode appends SDK tokens after existing User-Agent`() {
        val plugin = UserAgent.builder().build()
        val req = baseRequest().newBuilder().setHeader(HttpHeaderName.USER_AGENT, "MyApp/1.0").build()
        val expected = "MyApp/1.0 dexpace-sdk/${SdkInfo.sdkVersion} jvm/${SdkInfo.javaVersion}"
        forEachDriver { send, label ->
            val sent = sendWith(plugin, req, send)
            assertEquals(expected, sent.headers.get(HttpHeaderName.USER_AGENT), "[$label]")
        }
    }

    @Test
    fun `replace mode overwrites all existing header values with token line`() {
        val customHeader = HttpHeaderName.fromString("X-Client")
        val plugin =
            UserAgent.builder()
                .headerName(customHeader)
                .mode(UserAgent.Mode.REPLACE)
                .build()
        val req =
            baseRequest().newBuilder()
                .addHeader(customHeader, "MyApp/1.0")
                .addHeader(customHeader, "Extra/2.0")
                .build()
        val expected = "dexpace-sdk/${SdkInfo.sdkVersion} jvm/${SdkInfo.javaVersion}"
        forEachDriver { send, label ->
            val sent = sendWith(plugin, req, send)
            assertEquals(listOf(expected), sent.headers.values(customHeader), "[$label]")
        }
    }

    @Test
    fun `append mode preserves every pre-existing value of a multi-valued header`() {
        val customHeader = HttpHeaderName.fromString("X-Client")
        val plugin =
            UserAgent.builder()
                .headerName(customHeader)
                .addToken("foo/1")
                .build()
        val req =
            baseRequest().newBuilder()
                .addHeader(customHeader, "A/1")
                .addHeader(customHeader, "B/2")
                .build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, req, send)
            assertEquals(listOf("A/1 foo/1", "B/2"), sent.headers.values(customHeader), "[$label]")
        }
    }

    @Test
    fun `append mode treats empty first existing value as absent with no leading space`() {
        val customHeader = HttpHeaderName.fromString("X-Client")
        val plugin =
            UserAgent.builder()
                .headerName(customHeader)
                .addToken("foo/1")
                .build()
        val req =
            baseRequest().newBuilder()
                .addHeader(customHeader, "")
                .addHeader(customHeader, "B/2")
                .build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, req, send)
            assertEquals(listOf("foo/1", "B/2"), sent.headers.values(customHeader), "[$label]")
        }
    }

    @Test
    fun `custom tokens join with single spaces and discard default seed on first addToken`() {
        val plugin =
            UserAgent.builder()
                .addToken("foo/1")
                .addToken("bar/2")
                .build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, baseRequest(), send)
            assertEquals("foo/1 bar/2", sent.headers.get(HttpHeaderName.USER_AGENT), "[$label]")
        }
    }

    @Test
    fun `custom header name writes to that header instead of User-Agent`() {
        val customHeader = HttpHeaderName.fromString("X-Dexpace-Client")
        val plugin = UserAgent.builder().headerName(customHeader).build()
        val expected = "dexpace-sdk/${SdkInfo.sdkVersion} jvm/${SdkInfo.javaVersion}"
        forEachDriver { send, label ->
            val sent = sendWith(plugin, baseRequest(), send)
            assertEquals(expected, sent.headers.get(customHeader), "[$label]")
            assertNull(sent.headers.get(HttpHeaderName.USER_AGENT), "[$label]")
        }
    }

    @Test
    fun `blank token list is a no-op and emits no header`() {
        val plugin =
            UserAgent.builder()
                .addToken("  ")
                .addToken("\t")
                .build()
        val existing = baseRequest().newBuilder().setHeader(HttpHeaderName.USER_AGENT, "MyApp/1.0").build()
        forEachDriver { send, label ->
            val absentOut = sendWith(plugin, baseRequest(), send)
            assertNull(absentOut.headers.get(HttpHeaderName.USER_AGENT), "[$label] must emit no blank header")

            val existingOut = sendWith(plugin, existing, send)
            assertEquals("MyApp/1.0", existingOut.headers.get(HttpHeaderName.USER_AGENT), "[$label]")
        }
    }

    @Test
    fun `empty token is a no-op and leaves existing header unchanged`() {
        val plugin = UserAgent.builder().addToken("").build()
        val req = baseRequest().newBuilder().setHeader(HttpHeaderName.USER_AGENT, "MyApp/1.0").build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, req, send)
            assertEquals("MyApp/1.0", sent.headers.get(HttpHeaderName.USER_AGENT), "[$label]")
        }
    }

    @Test
    fun `newBuilder round-trips configuration without mutating original`() {
        val customHeader = HttpHeaderName.fromString("X-Dexpace-Client")
        val original =
            UserAgent.builder()
                .addToken("foo/1")
                .headerName(customHeader)
                .mode(UserAgent.Mode.APPEND)
                .build()
        val derived = original.newBuilder().mode(UserAgent.Mode.REPLACE).addToken("bar/2").build()
        val copyOfDerived = derived.newBuilder().build()
        val req = baseRequest().newBuilder().setHeader(customHeader, "Caller/2").build()
        forEachDriver { send, label ->
            assertEquals("Caller/2 foo/1", sendWith(original, req, send).headers.get(customHeader), "[$label]")
            assertEquals("foo/1 bar/2", sendWith(derived, req, send).headers.get(customHeader), "[$label]")
            assertEquals("foo/1 bar/2", sendWith(copyOfDerived, req, send).headers.get(customHeader), "[$label] copy")
        }
    }

    @Test
    fun `runs at CALL so ATTEMPT interceptor sees stamped header before proceed`() {
        val plugin = UserAgent.builder().addToken("call-ua/1").build()
        forEachDriver { send, label ->
            val seenBeforeProceed = mutableListOf<String?>()
            val transport =
                FakeHttpTransport(asyncMode = true)
                    .enqueue { status(200) }
                    .enqueue { status(200) }
            val pipeline =
                HttpPipeline.builder(transport)
                    .install(plugin)
                    .intercept(Position.ATTEMPT) { req, chain ->
                        seenBeforeProceed.add(req.headers.get(HttpHeaderName.USER_AGENT))
                        chain.proceed(req).close()
                        chain.proceed(req)
                    }
                    .build()

            send(pipeline, baseRequest()).close()

            assertEquals(listOf<String?>("call-ua/1"), seenBeforeProceed, "[$label]")
            assertEquals(2, transport.requests.size, "[$label]")
            assertEquals("call-ua/1", transport.requests[0].headers.get(HttpHeaderName.USER_AGENT), "[$label] #1")
            assertEquals("call-ua/1", transport.requests[1].headers.get(HttpHeaderName.USER_AGENT), "[$label] #2")
        }
    }

    @Test
    fun `newBuilder round-trips default-seeded tokens`() {
        val original = UserAgent.builder().build()
        val copy = original.newBuilder().build()
        val expected = "dexpace-sdk/${SdkInfo.sdkVersion} jvm/${SdkInfo.javaVersion}"
        forEachDriver { send, label ->
            val origUa = sendWith(original, baseRequest(), send).headers.get(HttpHeaderName.USER_AGENT)
            val copyUa = sendWith(copy, baseRequest(), send).headers.get(HttpHeaderName.USER_AGENT)
            assertEquals(expected, origUa, "[$label]")
            assertEquals(expected, copyUa, "[$label]")
        }
    }

    @Test
    fun `case-insensitive existing User-Agent header is detected for APPEND`() {
        val plugin = UserAgent.builder().addToken("foo/1").build()
        val req = baseRequest().newBuilder().setHeader("user-agent", "MyApp/1.0").build()
        forEachDriver { send, label ->
            val sent = sendWith(plugin, req, send)
            assertEquals("MyApp/1.0 foo/1", sent.headers.get(HttpHeaderName.USER_AGENT), "[$label]")
        }
    }

    @Test
    fun `plugin id is reserved built-in id and toString hides token values`() {
        val secretToken = "SUPER_SECRET_TOKEN_9876"
        val plugin = UserAgent.builder().addToken(secretToken).build()
        assertEquals("dexpace.user-agent", plugin.id)
        assertEquals(UserAgent.ID, plugin.id)
        assertTrue(plugin.toString().contains("tokenCount=1"))
        assertTrue(!plugin.toString().contains(secretToken))
    }
}
