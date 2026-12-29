/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.operation

import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.QueryParams
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.RequestBody
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OperationRequestTest {
    /** Fully-specified test operation. */
    private class TestOp(
        override val method: Method,
        override val pathTemplate: String,
        private val path: Map<String, String> = emptyMap(),
        private val query: QueryParams = QueryParams.EMPTY,
        private val hdrs: Headers = Headers.builder().build(),
        private val bdy: RequestBody? = null,
        override val operationName: String? = null,
    ) : OperationRequest {
        override fun pathParams(): Map<String, String> = path

        override fun queryParams(): QueryParams = query

        override fun headers(): Headers = hdrs

        override fun body(): RequestBody? = bdy
    }

    /** Minimal operation — exercises every default projection. */
    private class MinimalOp : OperationRequest {
        override val method: Method = Method.GET
        override val pathTemplate: String = "/ping"
    }

    private val base = "https://api.example.com"

    @Test
    fun `toRequest builds method and url from base and static path`() {
        val request = TestOp(Method.GET, "/pets").toRequest(base)
        assertEquals(Method.GET, request.method)
        assertEquals("https://api.example.com/pets", request.url.toExternalForm())
    }

    @Test
    fun `toRequest substitutes and percent-encodes path params`() {
        val request = TestOp(Method.GET, "/pets/{petId}", path = mapOf("petId" to "a b/c")).toRequest(base)
        assertEquals("https://api.example.com/pets/a%20b%2Fc", request.url.toExternalForm())
    }

    @Test
    fun `toRequest appends query params in order`() {
        val query = QueryParams.builder().add("tag", "a").add("tag", "b").add("page", "2").build()
        val request = TestOp(Method.GET, "/pets", query = query).toRequest(base)
        assertEquals("https://api.example.com/pets?tag=a&tag=b&page=2", request.url.toExternalForm())
    }

    @Test
    fun `toRequest composes path query and headers`() {
        val request =
            TestOp(
                Method.GET,
                "/pets/{id}",
                path = mapOf("id" to "7"),
                query = QueryParams.builder().add("limit", "10").build(),
                hdrs = Headers.builder().add("Accept", "application/json").build(),
            ).toRequest(base)
        assertEquals("https://api.example.com/pets/7?limit=10", request.url.toExternalForm())
        assertEquals("application/json", request.headers.get("Accept"))
    }

    @Test
    fun `toRequest carries the body and method`() {
        val body = RequestBody.create("{}", CommonMediaTypes.APPLICATION_JSON)
        val request = TestOp(Method.POST, "/pets", bdy = body).toRequest(base)
        assertEquals(Method.POST, request.method)
        assertSame(body, request.body)
    }

    @Test
    fun `toRequest trims a trailing slash on the base before joining`() {
        val request = TestOp(Method.GET, "/pets").toRequest("https://api.example.com/")
        assertEquals("https://api.example.com/pets", request.url.toExternalForm())
    }

    @Test
    fun `toRequest joins a base that already has a path prefix`() {
        val request = TestOp(Method.GET, "/pets").toRequest("https://api.example.com/v1")
        assertEquals("https://api.example.com/v1/pets", request.url.toExternalForm())
    }

    @Test
    fun `toRequest throws when a template variable has no value`() {
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets/{petId}").toRequest(base)
        }
    }

    @Test
    fun `toRequest fails fast on a template variable containing a slash rather than emitting it literally`() {
        // A malformed `{a/b}` placeholder is captured whole as the variable name; with no matching
        // path parameter it fails fast instead of leaking an unsubstituted `{a/b}` into the URL.
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets/{a/b}").toRequest(base)
        }
    }

    @Test
    fun `minimal operation uses empty defaults`() {
        val op = MinimalOp()
        assertTrue(op.pathParams().isEmpty())
        assertTrue(op.queryParams().isEmpty())
        assertTrue(op.headers().names().isEmpty())
        assertNull(op.body())
        assertNull(op.operationName)
        assertEquals("https://api.example.com/ping", op.toRequest(base).url.toExternalForm())
    }

    @Test
    fun `operationName does not affect the assembled request`() {
        val unnamed = TestOp(Method.GET, "/pets").toRequest(base)
        val named = TestOp(Method.GET, "/pets", operationName = "ListPets")
        assertEquals("ListPets", named.operationName)
        assertEquals(unnamed, named.toRequest(base))
    }

    @Test
    fun `toRequest merges a base URL query ahead of the operation query`() {
        val query = QueryParams.builder().add("limit", "20").build()
        val request = TestOp(Method.GET, "/pets", query = query).toRequest("https://api.example.com/v1?sv=X&sig=Y")
        assertEquals("https://api.example.com/v1/pets?sv=X&sig=Y&limit=20", request.url.toExternalForm())
    }

    @Test
    fun `toRequest preserves a base URL query when the operation contributes none`() {
        val request = TestOp(Method.GET, "/pets").toRequest("https://api.example.com?sv=X")
        assertEquals("https://api.example.com/pets?sv=X", request.url.toExternalForm())
    }

    @Test
    fun `toRequest preserves a significant trailing slash when the path is empty`() {
        // An empty path template targets the base resource itself; the base's trailing slash is
        // semantic (some routers distinguish /v1/ from /v1) and must not be silently stripped.
        val request = TestOp(Method.GET, "").toRequest("https://api.example.com/v1/")
        assertEquals("https://api.example.com/v1/", request.url.toExternalForm())
    }

    @Test
    fun `toRequest does not double the separator when the base query ends with an ampersand`() {
        val query = QueryParams.builder().add("b", "2").build()
        val request = TestOp(Method.GET, "/pets", query = query).toRequest("https://api.example.com/v1?a=1&")
        assertEquals("https://api.example.com/v1/pets?a=1&b=2", request.url.toExternalForm())
    }

    @Test
    fun `toRequest drops a dangling base query separator when the operation contributes none`() {
        // A trailing '&' on the base query is its own separator, not an empty parameter; with no
        // operation query to join it must not survive as a dangling `?a=1&`.
        val request = TestOp(Method.GET, "/pets").toRequest("https://api.example.com/v1?a=1&")
        assertEquals("https://api.example.com/v1/pets?a=1", request.url.toExternalForm())
    }

    @Test
    fun `toRequest rejects a base URL carrying a fragment`() {
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets").toRequest("https://api.example.com/v1#frag")
        }
    }

    @Test
    fun `toRequest throws IllegalArgumentException for a malformed base URL`() {
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets").toRequest("api.example.com")
        }
    }

    @Test
    fun `toRequest's base URL errors never echo the base URL's userinfo or query`() {
        // The messages quote the base URL and the URL it resolved to, redacted (OBS-11, XCUT-19).
        val withFragment =
            assertFailsWith<IllegalArgumentException> {
                TestOp(Method.GET, "/pets").toRequest("https://user:s3cret@api.example.com/v1?sig=s3cret#frag")
            }
        assertTrue(
            withFragment.message.orEmpty().startsWith("Base URL must not contain a fragment"),
            withFragment.message,
        )
        assertFalse(withFragment.stackTraceToString().contains("s3cret"), withFragment.stackTraceToString())

        val malformed =
            assertFailsWith<IllegalArgumentException> {
                // Scheme-relative, so java.net.URL's own message quotes the whole URL, secrets included.
                TestOp(Method.GET, "/pets").toRequest("//user:s3cret@api.example.com/v1?sig=s3cret")
            }
        assertTrue(malformed.message.orEmpty().startsWith("Cannot assemble a request"), malformed.message)
        assertFalse(malformed.stackTraceToString().contains("s3cret"), malformed.stackTraceToString())
    }
}
