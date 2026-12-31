/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import java.net.URL
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A request URL the JDK client cannot carry fails, through both `execute` and `executeAsync`, with an
 * [IllegalArgumentException] whose message names the reason and the URL only redacted, and with no
 * native cause, whose message would quote the raw URL.
 */
class JdkUrlFailureRedactionTest {
    @Test
    fun `a URL java net URI rejects names the reason, position, and origin only at Request construction`() {
        assertRejectedAtRequestBuild(
            "https://u:S3CR3T@localhost:1/search?q=a b&api_key=planted",
            "Invalid URL (Illegal character in query at index 39): https://localhost:1",
        )
    }

    @Test
    fun `an http URL java net URI reads no host from names the missing host`() {
        assertRejected(
            "https://\u0131bm.example/x?api_key=planted",
            "Unsupported request URI (missing host): https://\u0131bm.example/x?api_key=***",
        )
    }

    @Test
    fun `a URL with an empty host is named by the malformed-url sentinel`() {
        // An http/https URL with no authority uses UrlRedactor's malformed-url sentinel; a two-'@'
        // authority is masked by UrlRedactor directly without leaking any userinfo.
        assertRejected("http:/u:S3CR3T@localhost:1/p", "Unsupported request URI (missing host): [malformed url]")
        assertRejected(
            "https://bob@corp.com:S3CR3T@api.example/x",
            "Unsupported request URI (missing host): https://***:***@api.example/x",
        )
    }

    @Test
    fun `a scheme other than http or https is named before a missing host`() {
        assertRejected(
            "ftp://u:S3CR3T@localhost/p?api_key=planted",
            "Unsupported request URI (scheme 'ftp' is not http or https): ftp://***:***@localhost/p?api_key=***",
        )
        assertRejected(
            "file:/etc/passwd?api_key=planted",
            "Unsupported request URI (scheme 'file' is not http or https): file:/etc/passwd?api_key=***",
        )
    }

    @Test
    fun `a semicolon pair after an allow-listed parameter is never echoed when Request rejects non-URI query`() {
        assertRejectedAtRequestBuild(
            "https://localhost:1/p?api-version=1;sig=S3CR3T&q=a b",
            "Invalid URL (Illegal character in query at index 50): https://localhost:1",
        )
    }

    private fun assertRejectedAtRequestBuild(
        url: String,
        expectedMessage: String,
        secrets: List<String> = listOf("S3CR3T", "planted"),
    ) {
        val fromUrl = assertFailsWith<IllegalArgumentException>("url(URL($url))") { Request.builder().url(URL(url)) }
        assertRedacted(fromUrl, expectedMessage, secrets, "url(URL($url))")
        val fromString = assertFailsWith<IllegalArgumentException>("url($url)") { Request.builder().url(url) }
        assertRedacted(fromString, expectedMessage, secrets, "url($url)")
    }

    private fun assertRejected(
        url: String,
        expectedMessage: String,
        secrets: List<String> = listOf("S3CR3T", "planted"),
    ) {
        val request = Request.builder().method(Method.GET).url(URL(url)).build()
        JdkHttpTransport.builder().build().use { transport ->
            val sync = assertFailsWith<IllegalArgumentException>("execute($url)") { transport.execute(request) }
            assertRedacted(sync, expectedMessage, secrets, "execute($url)")

            val future = transport.executeAsync(request, org.dexpace.sdk.core.client.Call.NONE).toCompletableFuture()
            assertTrue(future.isCompletedExceptionally, "executeAsync($url) must return an already-failed future")
            val failure = assertFailsWith<ExecutionException>("executeAsync($url)") { future.get(5, TimeUnit.SECONDS) }
            val async = assertIs<IllegalArgumentException>(failure.cause, "executeAsync($url) cause")
            assertRedacted(async, expectedMessage, secrets, "executeAsync($url)")
        }
    }

    private fun assertRedacted(
        failure: IllegalArgumentException,
        expectedMessage: String,
        secrets: List<String>,
        call: String,
    ) {
        assertEquals(expectedMessage, failure.message, "$call message")
        for (secret in secrets) {
            assertTrue(failure.message?.contains(secret) == false, "$call leaked $secret: ${failure.message}")
        }
        assertNull(failure.cause, "$call must not attach the native cause, whose message quotes the raw URL")
    }
}
