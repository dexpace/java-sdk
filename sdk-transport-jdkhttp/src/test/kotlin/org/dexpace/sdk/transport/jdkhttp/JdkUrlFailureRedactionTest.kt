/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import java.net.URL
import java.util.concurrent.ExecutionException
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class JdkUrlFailureRedactionTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `execute redacts query secrets on URISyntaxException without attaching native cause`() {
        JdkHttpTransport.builder().build().use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("https://localhost:1/search?q=a b&api_key=planted"))
                    .build()

            val ex = assertFailsWith<IllegalArgumentException> { transport.execute(req) }
            val msg = ex.message.orEmpty()
            assertFalse(msg.contains("planted"), "query secret leaked in message: $msg")
            assertTrue(msg.contains("api_key=***"), "expected redacted query in message: $msg")
            assertTrue(msg.contains("index 30"), "expected syntax error index in message: $msg")
            assertNull(ex.cause, "native URISyntaxException cause must not be attached (it quotes raw URL)")
        }
    }

    @Test
    fun `executeAsync redacts query secrets on URISyntaxException without attaching native cause`() {
        JdkHttpTransport.builder().build().use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("https://localhost:1/search?q=a b&api_key=planted"))
                    .build()

            val ex = assertFailsWith<ExecutionException> { transport.executeAsync(req).get() }
            val cause = assertIs<IllegalArgumentException>(ex.cause)
            val msg = cause.message.orEmpty()
            assertFalse(msg.contains("planted"), "query secret leaked in async failure: $msg")
            assertTrue(msg.contains("api_key=***"), "expected redacted query in async failure: $msg")
            assertNull(cause.cause, "native URISyntaxException cause must not be attached")
        }
    }

    @Test
    fun `execute redacts query secrets on non-ASCII host with null URI host`() {
        JdkHttpTransport.builder().build().use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("https://\u0131bm.example/x?api_key=planted"))
                    .build()

            val ex = assertFailsWith<IllegalArgumentException> { transport.execute(req) }
            val msg = ex.message.orEmpty()
            assertFalse(msg.contains("planted"), "query secret leaked in message: $msg")
            assertTrue(msg.contains("api_key=***"), "expected redacted query in message: $msg")
            assertNull(ex.cause, "native cause must not be attached")
        }
    }

    @Test
    fun `execute redacts authority-less and two-at URLs without leaking userinfo`() {
        val urls =
            listOf(
                "http:/u:S3CR3T@localhost:1/p",
                "https://bob@corp.com:S3CR3T@api.example/x",
            )
        JdkHttpTransport.builder().build().use { transport ->
            for (raw in urls) {
                val req = Request.builder().method(Method.GET).url(URL(raw)).build()
                val ex = assertFailsWith<IllegalArgumentException> { transport.execute(req) }
                val msg = ex.message.orEmpty()
                assertFalse(msg.contains("S3CR3T"), "userinfo leaked for $raw: $msg")
                assertTrue(msg.contains("[malformed url]"), "expected malformed sentinel for $raw: $msg")
                assertNull(ex.cause, "native cause must not be attached for $raw")

                val asyncEx = assertFailsWith<ExecutionException> { transport.executeAsync(req).get() }
                val asyncCause = assertIs<IllegalArgumentException>(asyncEx.cause)
                assertFalse(
                    asyncCause.message.orEmpty().contains("S3CR3T"),
                    "userinfo leaked on async path for $raw: ${asyncCause.message}",
                )
                assertNull(asyncCause.cause, "native cause must not be attached on async path for $raw")
            }
        }
    }
}
