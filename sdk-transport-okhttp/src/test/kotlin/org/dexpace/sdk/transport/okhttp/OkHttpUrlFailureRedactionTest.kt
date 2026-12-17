/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import java.net.URL
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The OkHttp twin of the JDK transport's `JdkUrlFailureRedactionTest`: a request URL OkHttp refuses fails,
 * through both `execute` and `executeAsync`, with an [IllegalArgumentException] whose message and causes
 * quote no userinfo or query secret. OkHttp's own messages name at most the scheme, the host or the port,
 * so this transport keeps them.
 */
class OkHttpUrlFailureRedactionTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun `a scheme other than http or https is refused without quoting a secret`() {
        assertRejectedWithoutSecrets("ftp://u:S3CR3T@localhost/p?api_key=planted")
    }

    @Test
    fun `an empty host is refused without quoting a secret`() {
        assertRejectedWithoutSecrets("https://u:S3CR3T@:1/p?api_key=planted")
    }

    @Test
    fun `a port out of range is refused without quoting a secret`() {
        assertRejectedWithoutSecrets("https://u:S3CR3T@localhost:99999/p?api_key=planted")
    }

    private fun assertRejectedWithoutSecrets(url: String) {
        val request = Request.builder().method(Method.GET).url(URL(url)).build()
        OkHttpTransport.builder().build().use { transport ->
            val sync = assertFailsWith<IllegalArgumentException>("execute($url)") { transport.execute(request) }
            assertNoSecret(sync, "execute($url)")

            val future = transport.executeAsync(request)
            assertTrue(future.isCompletedExceptionally, "executeAsync($url) must return an already-failed future")
            val failure = assertFailsWith<ExecutionException>("executeAsync($url)") { future.get(5, TimeUnit.SECONDS) }
            val async = assertIs<IllegalArgumentException>(failure.cause, "executeAsync($url) cause")
            assertNoSecret(async, "executeAsync($url)")
        }
    }

    private fun assertNoSecret(
        failure: Throwable,
        call: String,
    ) {
        var current: Throwable? = failure
        while (current != null) {
            val text = current.toString()
            for (secret in listOf("S3CR3T", "planted")) {
                assertTrue(!text.contains(secret), "$call leaked $secret in $text")
            }
            current = current.cause
        }
    }
}
