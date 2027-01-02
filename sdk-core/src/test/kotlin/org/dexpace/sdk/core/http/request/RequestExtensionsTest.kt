/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.Headers
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests for [withQueryParameter], [withoutQueryParameter], and internal [getQueryParam].
 */
class RequestExtensionsTest {
    private fun req(spec: String): Request = Request.builder().method(Method.GET).url(spec).build()

    @Test
    fun `withQueryParameter appends a new param when absent`() {
        val result = req("https://api.example.com/items").withQueryParameter("page", "2")
        assertEquals("page=2", result.url.query)
    }

    @Test
    fun `withQueryParameter replaces an existing param in place and drops duplicates`() {
        val result = req("https://api.example.com/items?page=1&sort=asc&page=9").withQueryParameter("page", "2")
        assertEquals("page=2&sort=asc", result.url.query)
    }

    @Test
    fun `withoutQueryParameter removes the param while keeping others`() {
        val result = req("https://api.example.com/items?page=1&sort=asc&page=3").withoutQueryParameter("page")
        assertEquals("sort=asc", result.url.query)
    }

    @Test
    fun `withoutQueryParameter dropping the only param yields no query`() {
        val result = req("https://api.example.com/items?page=1").withoutQueryParameter("page")
        assertNull(result.url.query)
    }

    @Test
    fun `withQueryParameter encodes space as percent-20 and encodes reserved characters`() {
        val withSpace = req("https://api.example.com/items").withQueryParameter("q", "a b")
        assertEquals("q=a%20b", withSpace.url.query)

        val withReserved = req("https://api.example.com/items").withQueryParameter("token", "a+b/c=")
        assertEquals("token=a%2Bb%2Fc%3D", withReserved.url.query)
    }

    @Test
    fun `withQueryParameter and withoutQueryParameter preserve untouched params verbatim`() {
        val keptFlag = req("https://api.example.com/items?flag&page=1").withQueryParameter("page", "2")
        assertEquals("flag&page=2", keptFlag.url.query)

        val replacedFlag = req("https://api.example.com/items?page&sort=asc").withQueryParameter("page", "2")
        assertEquals("https://api.example.com/items?page=2&sort=asc", replacedFlag.url.toExternalForm())

        val removedFlag = req("https://api.example.com/items?flag&page=1").withoutQueryParameter("flag")
        assertEquals("https://api.example.com/items?page=1", removedFlag.url.toExternalForm())

        val keptReserved = req("https://api.example.com/items?filter=a:b&page=1").withQueryParameter("page", "2")
        assertEquals("filter=a:b&page=2", keptReserved.url.query)
    }

    @Test
    fun `withQueryParameter preserves method, headers, options, userinfo, and fragment`() {
        val opts = RequestOptions.builder().operationName("ListItems").maxRetries(0).build()
        val original =
            Request.builder()
                .method(Method.POST)
                .url("https://user:pass@api.example.com:8443/v1/items?a=1#frag")
                .headers(Headers.builder().add("Accept", "application/json").build())
                .body(RequestBody.create("payload"))
                .options(opts)
                .build()

        val updated = original.withQueryParameter("cursor", "c2")
        assertEquals(Method.POST, updated.method)
        assertEquals("https://user:pass@api.example.com:8443/v1/items?a=1&cursor=c2#frag", updated.url.toExternalForm())
        assertEquals("application/json", updated.headers.get("Accept"))
        assertEquals(original.body, updated.body)
        assertEquals(opts, updated.options)
    }

    @Test
    fun `getQueryParam reads decoded value, literal plus, value-less flag, and absent`() {
        assertEquals("2", getQueryParam(URL("https://api.example.com/items?page=2"), "page"))
        assertNull(getQueryParam(URL("https://api.example.com/items?page=2"), "cursor"))
        assertNull(getQueryParam(URL("https://api.example.com/items"), "page"))
        assertEquals("a b", getQueryParam(URL("https://api.example.com/items?q=a%20b"), "q"))
        assertEquals("a+b", getQueryParam(URL("https://api.example.com/items?q=a+b"), "q"))
        assertEquals("", getQueryParam(URL("https://api.example.com/items?flag&page=2"), "flag"))
    }
}
