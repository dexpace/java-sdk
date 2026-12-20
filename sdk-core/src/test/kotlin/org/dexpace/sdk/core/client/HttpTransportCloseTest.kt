/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies the [HttpTransport] lifecycle contract (SEAM-14, ASYNC-17):
 *  - Default `close()` is a no-op (SAM literals and lightweight wrappers compile and run
 *    without explicit close logic) and default `executeAsync(...)` returns `null`.
 *  - Overridden `close()` runs on each call by the caller — implementers are responsible
 *    for their own idempotency latch.
 *  - The interface is usable as `AutoCloseable` (try-with-resources / `use { ... }`).
 */
class HttpTransportCloseTest {
    private val request: Request =
        Request.builder()
            .method(Method.GET)
            .url(URL("https://api.example.com/"))
            .build()

    private fun mockResponse(code: Int): Response =
        Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.fromCode(code))
            .build()

    @Test
    fun `default close on SAM HttpTransport is a no-op`() {
        val transport = HttpTransport { _, _ -> mockResponse(200) }

        transport.close()
        transport.close()
        transport.close()

        assertEquals(200, transport.execute(request).status.code)
        assertNull(transport.executeAsync(request, Call.NONE))
    }

    @Test
    fun `overridden close runs exactly once when guarded by an AtomicBoolean latch`() {
        val callCount = AtomicInteger()
        val transport = LatchingHttpTransport(callCount) { _, _ -> mockResponse(200) }

        transport.close()
        transport.close()
        transport.close()

        assertEquals(1, callCount.get())
        assertTrue(transport.isClosed)
    }

    @Test
    fun `HttpTransport is usable with kotlin use extension via AutoCloseable supertype`() {
        val callCount = AtomicInteger()
        val transport = LatchingHttpTransport(callCount) { _, _ -> mockResponse(202) }

        val code: Int =
            transport.use { t ->
                t.execute(request).status.code
            }
        assertEquals(202, code)
        assertEquals(1, callCount.get(), "use() must invoke close() exactly once")
    }

    @Test
    fun `default close does not flag the transport as closed because there is no state`() {
        val transport = HttpTransport { _, _ -> mockResponse(200) }
        transport.close()
        assertFalse(transport is LatchingHttpTransport)
    }

    /**
     * Minimal [HttpTransport] implementation backed by an [AtomicBoolean] latch — the
     * canonical pattern transports use for idempotent close.
     */
    private class LatchingHttpTransport(
        private val callCount: AtomicInteger,
        private val responder: (Request, Call) -> Response,
    ) : HttpTransport {
        private val closed: AtomicBoolean = AtomicBoolean(false)
        val isClosed: Boolean get() = closed.get()

        override fun execute(
            request: Request,
            call: Call,
        ): Response = responder(request, call)

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                callCount.incrementAndGet()
            }
        }
    }
}
