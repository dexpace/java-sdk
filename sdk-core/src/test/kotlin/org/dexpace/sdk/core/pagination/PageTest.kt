/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame

class PageTest {
    private fun request(url: String = "https://api.example.com/items"): Request =
        Request.builder().method(Method.GET).url(URL(url)).build()

    private fun response(
        closeCount: AtomicInteger,
        status: Status = Status.OK,
        headerName: String = "X-Total",
        headerValue: String = "9",
    ): Response {
        val body =
            object : ResponseBody() {
                override fun mediaType() = null

                override fun contentLength() = -1L

                override fun source() = throw UnsupportedOperationException("not needed")

                override fun close() {
                    closeCount.incrementAndGet()
                }
            }
        return Response.builder()
            .request(request())
            .protocol(Protocol.HTTP_1_1)
            .status(status)
            .headers(Headers.builder().add(headerName, headerValue).build())
            .body(body)
            .build()
    }

    private class EnvelopePage(
        response: Response,
        val totalCount: Int,
        items: List<String>,
        nextRequest: Request?,
    ) : Page<String>(response, items, nextRequest)

    @Test
    fun `copies status, headers, request, items, and nextRequest without holding or closing Response`() {
        val closeCount = AtomicInteger(0)
        val response = response(closeCount, status = Status.NO_CONTENT)
        val next = request("https://api.example.com/items?page=2")
        val mutable = mutableListOf(1, 2, 3)
        val page = Page(response, items = mutable, nextRequest = next)
        mutable.add(4)

        assertEquals(listOf(1, 2, 3), page.items)
        assertFailsWith<UnsupportedOperationException> { (page.items as MutableList<Int>).add(9) }
        assertEquals(Status.NO_CONTENT, page.status)
        assertEquals(listOf("9"), page.headers.values("X-Total"))
        assertEquals("https://api.example.com/items", page.request.url.toString())
        assertSame(next, page.nextRequest)
        assertEquals(0, closeCount.get(), "constructing a Page must not close the response")
        assertFalse(page is AutoCloseable, "Page is a connection-free value, not AutoCloseable")
        assertFalse(
            Page::class.java.declaredFields.any { it.type == Response::class.java },
            "Page must not retain a reference to Response",
        )
    }

    @Test
    fun `nextRequest may be null at end of stream`() {
        val page = Page(response(AtomicInteger(0)), items = listOf("a", "b"), nextRequest = null)
        assertNull(page.nextRequest)
    }

    @Test
    fun `Page is open for typed envelope subclasses`() {
        val resp = response(AtomicInteger(0), status = Status.OK)
        val next = request("https://api.example.com/items?cursor=c2")
        val envelope = EnvelopePage(resp, totalCount = 42, items = listOf("a", "b"), nextRequest = next)
        assertEquals(42, envelope.totalCount)
        assertEquals(listOf("a", "b"), envelope.items)
        assertEquals(Status.OK, envelope.status)
        assertSame(next, envelope.nextRequest)
    }
}
