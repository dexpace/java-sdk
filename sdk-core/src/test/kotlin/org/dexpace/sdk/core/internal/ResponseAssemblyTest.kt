/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import java.io.IOException
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ResponseAssemblyTest {
    private val logger = ClientLogger("test.ResponseAssemblyTest")

    @Test
    fun `addInboundHeader preserves obs-text and drops headers with control bytes`() {
        val builder = Headers.Builder()
        val del = 127.toChar()
        ResponseAssembly.addInboundHeader(builder, "X-Good", "ok", logger, "test.dropped")
        ResponseAssembly.addInboundHeader(builder, "X-Latin1", "caf\u00e9", logger, "test.dropped")
        ResponseAssembly.addInboundHeader(builder, "X-Bad", "a${del}b", logger, "test.dropped")

        val headers = builder.build()
        assertEquals("ok", headers.get("X-Good"))
        assertEquals("caf\u00e9", headers.get("X-Latin1"))
        assertNull(headers.get("X-Bad"))
    }

    @Test
    fun `parseContentType and parseContentLength return safe fallbacks on malformed input`() {
        assertNull(ResponseAssembly.parseContentType(null))
        assertNull(ResponseAssembly.parseContentType("not a media type"))
        assertEquals("application/json", ResponseAssembly.parseContentType("application/json")?.toString())

        assertEquals(-1L, ResponseAssembly.parseContentLength(null))
        assertEquals(-1L, ResponseAssembly.parseContentLength("abc"))
        assertEquals(-1L, ResponseAssembly.parseContentLength("-5"))
        assertEquals(0L, ResponseAssembly.parseContentLength("0"))
        assertEquals(42L, ResponseAssembly.parseContentLength("42"))
    }

    @Test
    fun `adaptOrClose closes tracked body and native resource and suppresses close errors on failure`() {
        val primary = IllegalStateException("adapt boom")
        val nativeErr = IOException("native close failed")
        val nativeCloses = AtomicInteger()
        val body = CloseCountingResponseBody("abc".toByteArray())
        val nativeRes =
            AutoCloseable {
                nativeCloses.incrementAndGet()
                throw nativeErr
            }

        val thrown =
            assertFailsWith<IllegalStateException> {
                ResponseAssembly.adaptOrClose(nativeRes) { track ->
                    track(body)
                    throw primary
                }
            }

        assertSame(primary, thrown)
        assertEquals(1, body.closeCount)
        assertEquals(1, nativeCloses.get())
        assertEquals(listOf<Throwable>(nativeErr), thrown.suppressed.toList())
    }

    @Test
    fun `attachAbortHook sets abortHandle on Call NONE and leaves pipeline calls alone`() {
        val req = Request.builder().method(Method.GET).url(URL("https://example.test/")).build()
        val fired = AtomicBoolean(false)
        val hook = Runnable { fired.set(true) }

        val directResp =
            Response.builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .build()
        ResponseAssembly.attachAbortHook(directResp, Call.NONE, hook)
        assertSame(hook, directResp.abortHandle)
        directResp.fireAbortHandle()
        assertTrue(fired.get(), "fireAbortHandle on Call.NONE response must run attached transport hook")

        val pipelineCall = Call(id = 1L, options = RequestOptions.EMPTY, clock = Clock.SYSTEM)
        val pipelineResp =
            Response.builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .build()
        val firedPipeline = AtomicBoolean(false)
        ResponseAssembly.attachAbortHook(pipelineResp, pipelineCall, Runnable { firedPipeline.set(true) })
        assertNull(pipelineResp.abortHandle, "pipeline call must not have abortHandle overwritten by transport")
        assertFalse(firedPipeline.get())
    }
}
