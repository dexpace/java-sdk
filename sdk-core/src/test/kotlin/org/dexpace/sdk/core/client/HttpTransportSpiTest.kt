/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.ManualClock
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class HttpTransportSpiTest {
    @Test
    fun `lambda HttpTransport defaults forward Call NONE, return null executeAsync, true canSend, and no-op close`() {
        var seenCall: Call? = null
        val transport =
            HttpTransport { req, call ->
                seenCall = call
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val req = Request.builder().method(Method.GET).url(URL("https://api.example/items")).build()

        val resp = transport.execute(req)
        assertEquals(Status.OK, resp.status)
        assertSame(Call.NONE, seenCall, "execute(request) must delegate with Call.NONE")
        assertNull(transport.executeAsync(req, Call.NONE), "default executeAsync must return null")
        assertTrue(transport.canSend(req.url), "default canSend must return true")

        // close() is an idempotent no-op
        transport.close()
        transport.close()
    }

    @Test
    fun `default canSend refuses an http or https URL with no authority and allows the rest`() {
        // TRANSPORT-38: every transport refuses an http(s) URL with no host (RFC 9110 section
        // 4.2.1), so the SPI's default answers false for one, as such a transport's execute refuses.
        val transport = HttpTransport { _, _ -> error("not sent") }
        assertFalse(transport.canSend(URL("http:/a.example/p")))
        assertFalse(transport.canSend(URL("https:/a.example/p")))
        assertTrue(transport.canSend(URL("http://a.example/p")))
        assertTrue(transport.canSend(URL("ftp:/a.example/p")))
    }

    @Test
    fun `delegating HttpTransport forwards the exact Call object unchanged`() {
        var innerCall: Call? = null
        val delegate =
            HttpTransport { req, call ->
                innerCall = call
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val wrapper = HttpTransport { req, call -> delegate.execute(req, call) }
        val req = Request.builder().method(Method.GET).url(URL("https://api.example/items")).build()
        val liveCall = Call(Call.nextId(), RequestOptions.EMPTY, ManualClock())

        wrapper.execute(req, liveCall)
        assertSame(liveCall, innerCall)
    }

    @Test
    fun `HttpPipeline asTransport answers canSend identically to its underlying transport`() {
        val selective =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = Response.builder().request(request).status(Status.OK).protocol(Protocol.HTTP_1_1).build()

                override fun canSend(url: URL): Boolean = url.protocol == "https" && url.host == "allowed.example"
            }
        val asTransport = HttpPipeline.builder(selective).build().asTransport()

        assertTrue(asTransport.canSend(URL("https://allowed.example/ok")))
        assertFalse(asTransport.canSend(URL("http://allowed.example/plain")))
        assertFalse(asTransport.canSend(URL("https://other.example/no")))
    }
}
