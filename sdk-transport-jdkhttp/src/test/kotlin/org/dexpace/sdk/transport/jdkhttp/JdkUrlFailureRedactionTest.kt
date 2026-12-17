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
    fun `execute and executeAsync redact query and userinfo on URISyntaxException without native cause`() {
        JdkHttpTransport.builder().build().use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("https://u:S3CR3T@localhost:1/search?q=a b&api_key=planted"))
                    .build()

            val syncEx = assertFailsWith<IllegalArgumentException> { transport.execute(req) }
            assertRedactedSyntaxFailure(syncEx)

            val asyncEx = assertFailsWith<ExecutionException> { transport.executeAsync(req).get() }
            val asyncCause = assertIs<IllegalArgumentException>(asyncEx.cause)
            assertRedactedSyntaxFailure(asyncCause)
        }
    }

    @Test
    fun `execute and executeAsync redact query secrets on non-ASCII host with null URI host`() {
        JdkHttpTransport.builder().build().use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("https://\u0131bm.example/x?api_key=planted"))
                    .build()

            val syncEx = assertFailsWith<IllegalArgumentException> { transport.execute(req) }
            val syncMsg = syncEx.message.orEmpty()
            assertFalse(syncMsg.contains("planted"), "query secret leaked in message: $syncMsg")
            assertTrue(syncMsg.contains("api_key=***"), "expected redacted query in message: $syncMsg")
            assertNull(syncEx.cause, "native cause must not be attached")

            val asyncEx = assertFailsWith<ExecutionException> { transport.executeAsync(req).get() }
            val asyncCause = assertIs<IllegalArgumentException>(asyncEx.cause)
            val asyncMsg = asyncCause.message.orEmpty()
            assertFalse(asyncMsg.contains("planted"), "query secret leaked on async path: $asyncMsg")
            assertTrue(asyncMsg.contains("api_key=***"), "expected redacted query on async path: $asyncMsg")
            assertNull(asyncCause.cause, "native cause must not be attached on async path")
        }
    }

    @Test
    fun `execute and executeAsync redact authority-less and two-at URLs without leaking userinfo`() {
        val urls =
            listOf(
                "http:/u:S3CR3T@localhost:1/p",
                "https://bob@corp.com:S3CR3T@api.example/x",
            )
        JdkHttpTransport.builder().build().use { transport ->
            for (raw in urls) {
                val req = Request.builder().method(Method.GET).url(URL(raw)).build()
                val syncEx = assertFailsWith<IllegalArgumentException> { transport.execute(req) }
                val syncMsg = syncEx.message.orEmpty()
                assertFalse(syncMsg.contains("S3CR3T"), "userinfo leaked for $raw: $syncMsg")
                assertTrue(syncMsg.contains("[malformed url]"), "expected malformed sentinel for $raw: $syncMsg")
                assertNull(syncEx.cause, "native cause must not be attached for $raw")

                val asyncEx = assertFailsWith<ExecutionException> { transport.executeAsync(req).get() }
                val asyncCause = assertIs<IllegalArgumentException>(asyncEx.cause)
                val asyncMsg = asyncCause.message.orEmpty()
                assertFalse(asyncMsg.contains("S3CR3T"), "userinfo leaked on async path for $raw: $asyncMsg")
                assertTrue(
                    asyncMsg.contains("[malformed url]"),
                    "expected malformed sentinel on async path for $raw: $asyncMsg",
                )
                assertNull(asyncCause.cause, "native cause must not be attached on async path for $raw")
            }
        }
    }

    @Test
    fun `execute and executeAsync redact unsupported non-http scheme rejected by HttpRequest Builder`() {
        JdkHttpTransport.builder().build().use { transport ->
            val req =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("ftp://u:S3CR3T@localhost/p?api_key=planted"))
                    .build()

            val syncEx = assertFailsWith<IllegalArgumentException> { transport.execute(req) }
            assertRedactedUnsupportedUri(syncEx)

            val asyncEx = assertFailsWith<ExecutionException> { transport.executeAsync(req).get() }
            val asyncCause = assertIs<IllegalArgumentException>(asyncEx.cause)
            assertRedactedUnsupportedUri(asyncCause)
        }
    }

    private fun assertRedactedSyntaxFailure(ex: IllegalArgumentException) {
        val msg = ex.message.orEmpty()
        assertFalse(msg.contains("planted"), "query secret leaked in message: $msg")
        assertFalse(msg.contains("S3CR3T"), "userinfo secret leaked in message: $msg")
        assertTrue(msg.contains("Illegal character in query"), "expected syntax reason in message: $msg")
        assertTrue(msg.contains("index 39"), "expected syntax error index in message: $msg")
        assertTrue(msg.contains("***:***@"), "expected redacted userinfo in message: $msg")
        assertTrue(msg.contains("api_key=***"), "expected redacted query in message: $msg")
        assertNull(ex.cause, "native URISyntaxException cause must not be attached (it quotes raw URL)")
    }

    private fun assertRedactedUnsupportedUri(ex: IllegalArgumentException) {
        val msg = ex.message.orEmpty()
        assertTrue(msg.startsWith("Unsupported request URI:"), "unexpected message prefix: $msg")
        assertFalse(msg.contains("S3CR3T"), "userinfo secret leaked in message: $msg")
        assertFalse(msg.contains("planted"), "query secret leaked in message: $msg")
        assertTrue(msg.contains("***:***@"), "expected redacted userinfo in message: $msg")
        assertTrue(msg.contains("api_key=***"), "expected redacted query in message: $msg")
        assertNull(ex.cause, "native IllegalArgumentException cause must not be attached")
    }
}
