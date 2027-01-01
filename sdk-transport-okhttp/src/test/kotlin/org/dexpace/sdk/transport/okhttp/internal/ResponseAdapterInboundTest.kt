/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.Headers
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.instrumentation.ClientLogger
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import okhttp3.Request as OkRequest
import org.dexpace.sdk.core.http.request.Request as SdkRequest

/**
 * Verifies that [ResponseAdapter] drops a malformed inbound (response) header rather than letting
 * the model layer's outbound validation fail the whole response. OkHttp parses response headers
 * leniently and can surface a control byte (notably over HTTP/2); the adapter must catch the
 * model-layer rejection per header and keep the rest of the response intact.
 */
class ResponseAdapterInboundTest {
    @Test
    fun `adapt drops a malformed inbound response header instead of failing the response`() {
        // DEL (0x7F) is rejected by the model layer yet allowed past OkHttp's lenient
        // addUnsafeNonAscii, standing in for a control byte a server delivers over the wire.
        val del = 127.toChar()
        val headers =
            Headers.Builder()
                .add("X-Good", "fine")
                .addUnsafeNonAscii("X-Bad", "a" + del + "b")
                .build()
        val okResponse =
            Response.Builder()
                .request(OkRequest.Builder().url("http://example.test/inbound").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .headers(headers)
                .body("ok".toResponseBody(null))
                .build()
        val adapter = ResponseAdapter(ClientLogger("test.ResponseAdapterInboundTest"))

        val sdkResponse = adapter.adapt(simpleRequest(), okResponse)

        sdkResponse.use {
            assertEquals("fine", it.headers.get("X-Good"), "well-formed inbound header must survive")
            assertNull(it.headers.get("X-Bad"), "malformed inbound header must be dropped, not throw")
        }
    }

    @Test
    fun `adapt unfolds obs-fold entries, trims OWS, drops orphan fold, and parses unfolded Content-Type`() {
        // Use OkHttp's internal Headers.Builder.addLenient (the same method HeadersReader calls on
        // HTTP/1.1 sockets) because the public addUnsafeNonAscii still rejects leading whitespace
        // in header names.
        val builder = Headers.Builder()
        val addLenient =
            Headers.Builder::class.java.getDeclaredMethod("addLenient\$okhttp", String::class.java, String::class.java)
        addLenient.isAccessible = true
        addLenient.invoke(builder, " X-Orphan", "ignored")
        addLenient.invoke(builder, "X-Url", "one")
        addLenient.invoke(builder, "  http", "//h/x: two")
        addLenient.invoke(builder, "X-Tab", "alpha")
        addLenient.invoke(builder, "\tbeta", "gamma")
        addLenient.invoke(builder, "Location", "")
        addLenient.invoke(builder, " https", "//example.test/dest")
        addLenient.invoke(builder, "Content-Type", "text/plain;")
        addLenient.invoke(builder, "", "charset=ISO-8859-1")
        val okResponse =
            Response.Builder()
                .request(OkRequest.Builder().url("http://example.test/inbound").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .headers(builder.build())
                .body("caf\u00e9".toByteArray(Charsets.ISO_8859_1).toResponseBody(null))
                .build()
        val adapter = ResponseAdapter(ClientLogger("test.ResponseAdapterInboundTest"))

        adapter.adapt(simpleRequest(), okResponse).use { sdkResponse ->
            assertNull(sdkResponse.headers.get(" X-Orphan"))
            assertEquals("one http://h/x: two", sdkResponse.headers.get("X-Url"))
            assertEquals("alpha beta:gamma", sdkResponse.headers.get("X-Tab"))
            assertEquals("https://example.test/dest", sdkResponse.headers.get("Location"))
            assertEquals(Charsets.ISO_8859_1, sdkResponse.body.mediaType()?.charset)
            assertEquals("café", sdkResponse.body.string())
        }
    }

    @Test
    fun `adapt unfolds 10000 obs-fold continuation lines in linear time`() {
        val builder = Headers.Builder()
        val addLenient =
            Headers.Builder::class.java.getDeclaredMethod("addLenient\$okhttp", String::class.java, String::class.java)
        addLenient.isAccessible = true
        addLenient.invoke(builder, "X-Fold", "a")
        val continuations = 10_000
        repeat(continuations) {
            addLenient.invoke(builder, "", "b")
        }
        val okResponse =
            Response.Builder()
                .request(OkRequest.Builder().url("http://example.test/inbound").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .headers(builder.build())
                .body("ok".toResponseBody(null))
                .build()
        val adapter = ResponseAdapter(ClientLogger("test.ResponseAdapterInboundTest"))

        val startNanos = System.nanoTime()
        adapter.adapt(simpleRequest(), okResponse).use { sdkResponse ->
            val unfolded = sdkResponse.headers.get("X-Fold")
            assertEquals(1 + continuations * 2, unfolded?.length)
            assertEquals("a" + " b".repeat(continuations), unfolded)
        }
        val elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)
        kotlin.test.assertTrue(elapsedMs < 2_000L, "unfolding 10,000 lines must stay linear, took $elapsedMs ms")
    }

    private fun simpleRequest(): SdkRequest =
        SdkRequest.builder()
            .method(Method.GET)
            .url(URL("http://example.test/inbound"))
            .build()
}
