/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.operation

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.common.QueryParams
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.MultipartBody
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.pagination.ItemsExtractor
import org.dexpace.sdk.core.pagination.LinkHeaderPaginationStrategy
import org.dexpace.sdk.core.pagination.Paginator
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerializationException
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class OperationRequestTest {
    private object StubSerde : Serde {
        override val mediaType: MediaType = CommonMediaTypes.APPLICATION_JSON

        override fun <T : Any> encode(
            value: T,
            type: TypeRef<T>,
            output: OutputStream,
        ) {
            output.write("{\"v\":\"$value\"}".toByteArray(Charsets.UTF_8))
        }

        override fun <T : Any> decode(
            input: InputStream,
            type: TypeRef<T>,
        ): T = throw UnsupportedOperationException("not used")
    }

    /** Fully-specified test operation. */
    private class TestOp(
        override val method: Method,
        override val pathTemplate: String,
        private val path: Map<String, String> = emptyMap(),
        private val query: QueryParams = QueryParams.EMPTY,
        private val hdrs: Headers = Headers.EMPTY,
        private val bodyProvider: (Serde) -> RequestBody? = { null },
        override val options: RequestOptions = RequestOptions.EMPTY,
    ) : OperationRequest {
        override fun pathParams(): Map<String, String> = path

        override fun queryParams(): QueryParams = query

        override fun headers(): Headers = hdrs

        override fun body(serde: Serde): RequestBody? = bodyProvider(serde)
    }

    /** Minimal operation — exercises every default projection. */
    private class MinimalOp : OperationRequest {
        override val method: Method = Method.GET
        override val pathTemplate: String = "/ping"
    }

    private val base = "https://api.example.com"

    private fun drainBody(body: RequestBody): String {
        val buf = Io.provider.buffer()
        body.writeTo(buf)
        return buf.readUtf8()
    }

    @Test
    fun `toRequest builds method and url from base and static path`() {
        val request = TestOp(Method.GET, "/pets").toRequest(base, StubSerde)
        assertEquals(Method.GET, request.method)
        assertEquals("https://api.example.com/pets", request.url.toExternalForm())
    }

    @Test
    fun `toRequest substitutes and percent-encodes path params`() {
        val request = TestOp(Method.GET, "/pets/{petId}", path = mapOf("petId" to "a b/c")).toRequest(base, StubSerde)
        assertEquals("https://api.example.com/pets/a%20b%2Fc", request.url.toExternalForm())
    }

    @Test
    fun `toRequest reserved expansion keeps slashes and encodes query fragment percent and spaces`() {
        val request =
            TestOp(
                Method.GET,
                "/files/{+path}",
                path = mapOf("path" to "dir/sub dir/file?a=1#frag%2e"),
            ).toRequest(base, StubSerde)
        assertEquals(
            "https://api.example.com/files/dir/sub%20dir/file%3Fa%3D1%23frag%252e",
            request.url.toExternalForm(),
        )
    }

    @Test
    fun `toRequest encodes percent in single-segment path parameter so pre-encoded dots stay literal`() {
        val request =
            TestOp(Method.GET, "/accounts/{id}/statements", path = mapOf("id" to "%2e%2e")).toRequest(base, StubSerde)
        assertEquals("https://api.example.com/accounts/%252e%252e/statements", request.url.toExternalForm())
    }

    @Test
    fun `toRequest allows three-dot and hidden-file segment names`() {
        val triple = TestOp(Method.GET, "/files/{name}", path = mapOf("name" to "...")).toRequest(base, StubSerde)
        assertEquals("https://api.example.com/files/...", triple.url.toExternalForm())
        val hidden = TestOp(Method.GET, "/files/{name}", path = mapOf("name" to ".env")).toRequest(base, StubSerde)
        assertEquals("https://api.example.com/files/.env", hidden.url.toExternalForm())
    }

    @Test
    fun `toRequest rejects empty path parameter values in both forms`() {
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets/{id}", path = mapOf("id" to "")).toRequest(base, StubSerde)
        }
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/files/{+path}", path = mapOf("path" to "")).toRequest(base, StubSerde)
        }
    }

    @Test
    fun `toRequest rejects dot segments in assembled paths`() {
        val rejected =
            listOf(
                "/accounts/{id}/statements" to mapOf("id" to ".."),
                "/accounts/{id}/statements" to mapOf("id" to "."),
                "/accounts/{a}{b}/statements" to mapOf("a" to ".", "b" to "."),
                "/accounts/%2e{b}/statements" to mapOf("b" to "."),
                "/accounts/{a}%2E/statements" to mapOf("a" to "."),
                "/accounts/%2e/statements" to emptyMap(),
                "/accounts/%2E%2e/statements" to emptyMap(),
                "/files/{+p}" to mapOf("p" to "a/../b"),
                "/files/{+p}" to mapOf("p" to "./a"),
                "/files/{+p}" to mapOf("p" to "a/."),
                "/files/{+p}" to mapOf("p" to ".."),
                "/files/{+p}" to mapOf("p" to "."),
                "/{id}" to mapOf("id" to ".."),
                "{id}" to mapOf("id" to "."),
            )
        for ((template, params) in rejected) {
            assertFailsWith<IllegalArgumentException>("expected dot-segment refusal for $template with $params") {
                TestOp(Method.GET, template, path = params).toRequest(base, StubSerde)
            }
        }
    }

    @Test
    fun `toRequest appends query params in order`() {
        val query = QueryParams.builder().add("tag", "a").add("tag", "b").add("page", "2").build()
        val request = TestOp(Method.GET, "/pets", query = query).toRequest(base, StubSerde)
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
            ).toRequest(base, StubSerde)
        assertEquals("https://api.example.com/pets/7?limit=10", request.url.toExternalForm())
        assertEquals("application/json", request.headers.get("Accept"))
    }

    @Test
    fun `toRequest supports JSON, form, multipart, and file bodies`() {
        val jsonReq =
            TestOp(
                Method.POST,
                "/pets",
                bodyProvider = { serde -> RequestBody.encoded(serde, "fido", TypeRef.of(String::class.java)) },
            ).toRequest(base, StubSerde)
        assertEquals(CommonMediaTypes.APPLICATION_JSON, jsonReq.body?.mediaType())
        assertEquals("{\"v\":\"fido\"}", drainBody(assertNotNull(jsonReq.body)))

        val formParams = QueryParams.builder().add("name", "fido").add("tag", "a").add("tag", "b").build()
        val formReq =
            TestOp(
                Method.POST,
                "/pets",
                bodyProvider = { RequestBody.form(formParams) },
            ).toRequest(base, StubSerde)
        assertEquals("name=fido&tag=a&tag=b", drainBody(assertNotNull(formReq.body)))

        val multipartBody =
            MultipartBody.builder()
                .addPart(
                    MultipartBody.Part.create(
                        "meta",
                        RequestBody.encoded(StubSerde, "x", TypeRef.of(String::class.java)),
                    ),
                )
                .build()
        val multiReq =
            TestOp(Method.POST, "/upload", bodyProvider = { multipartBody }).toRequest(base, StubSerde)
        assertSame(multipartBody, multiReq.body)

        val tempFile = Files.createTempFile("op-body-", ".txt")
        try {
            Files.write(tempFile, "hello file".toByteArray(Charsets.UTF_8))
            val fileReq =
                TestOp(
                    Method.PUT,
                    "/upload",
                    bodyProvider = { RequestBody.create(tempFile, CommonMediaTypes.TEXT_PLAIN) },
                ).toRequest(base, StubSerde)
            assertEquals("hello file", drainBody(assertNotNull(fileReq.body)))
        } finally {
            Files.deleteIfExists(tempFile)
        }
    }

    @Test
    fun `toRequest wraps IOException from body into SerializationException with mayHaveReachedServer false`() {
        val missing = Paths.get("/nonexistent/dexpace-test-missing-file-${System.nanoTime()}.bin")
        val op =
            TestOp(
                Method.PUT,
                "/upload",
                bodyProvider = { RequestBody.create(missing, CommonMediaTypes.APPLICATION_OCTET_STREAM) },
            )
        val ex = assertFailsWith<SerializationException> { op.toRequest(base, StubSerde) }
        assertIs<NoSuchFileException>(ex.cause)
        assertFalse(ex.mayHaveReachedServer, "body failure before send must report mayHaveReachedServer=false")
    }

    @Test
    fun `toRequest marks SerializationException thrown directly by body as mayHaveReachedServer false`() {
        val direct = SerializationException("cannot encode")
        val op = TestOp(Method.POST, "/pets", bodyProvider = { throw direct })
        val ex = assertFailsWith<SerializationException> { op.toRequest(base, StubSerde) }
        assertSame(direct, ex)
        assertFalse(ex.mayHaveReachedServer)
    }

    @Test
    fun `toRequest attaches operation options and honors security and maxRetries on send and sendAsync`() {
        val apiKeyHeader = HttpHeaderName.of("X-Api-Key")
        val opOptions =
            RequestOptions.builder()
                .operationName("CreatePayment")
                .security(SecurityRequirement.of("apiKey"))
                .maxRetries(0)
                .build()
        val op = TestOp(Method.PUT, "/payments", options = opOptions)
        val request = op.toRequest(base, StubSerde)
        assertEquals(opOptions, request.options)

        val seenKeys = mutableListOf<String?>()
        val attempts = AtomicInteger(0)
        val transport =
            FakeHttpTransport().respond { req, _ ->
                attempts.incrementAndGet()
                seenKeys.add(req.headers.get(apiKeyHeader))
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.SERVICE_UNAVAILABLE)
                    .build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(Executor(Runnable::run))
                .install(Retry.builder().maxRetries(3).build())
                .install(
                    Auth.builder()
                        .addAuthenticator(ApiKeyAuthenticator.header("apiKey", apiKeyHeader, "secret-key"))
                        .build(),
                )
                .build()

        // Blocking send: nothing passed beside the request.
        pipeline.send(request).use { resp ->
            assertEquals(Status.SERVICE_UNAVAILABLE, resp.status)
        }
        assertEquals(1, attempts.get(), "maxRetries(0) on operation options must prevent retries on send")
        assertEquals(
            listOf<String?>("secret-key"),
            seenKeys,
            "security requirement on operation options must reach Auth",
        )

        // Async send: nothing passed beside the request.
        attempts.set(0)
        seenKeys.clear()
        pipeline.sendAsync(request).get(5, TimeUnit.SECONDS).use { resp ->
            assertEquals(Status.SERVICE_UNAVAILABLE, resp.status)
        }
        assertEquals(1, attempts.get(), "maxRetries(0) on operation options must prevent retries on sendAsync")
        assertEquals(
            listOf<String?>("secret-key"),
            seenKeys,
            "security requirement on operation options must reach Auth",
        )
    }

    @Test
    fun `toRequest operation security requirement reaches Auth on every page of a paginator`() {
        val apiKeyHeader = HttpHeaderName.of("X-Api-Key")
        val pageKeys = mutableListOf<String?>()
        val pageTransport =
            FakeHttpTransport().respond { req, _ ->
                pageKeys.add(req.headers.get(apiKeyHeader))
                val isFirst = req.url.query == null
                val headers =
                    if (isFirst) {
                        Headers.builder().add("Link", """<$base/payments?page=2>; rel="next"""").build()
                    } else {
                        Headers.EMPTY
                    }
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .headers(headers)
                    .body(CloseCountingResponseBody.ofText(if (isFirst) "p1" else "p2"))
                    .build()
            }
        val pagePipeline =
            HttpPipeline.builder(pageTransport)
                .install(
                    Auth.builder()
                        .addAuthenticator(ApiKeyAuthenticator.header("apiKey", apiKeyHeader, "secret-key"))
                        .build(),
                )
                .build()
        val listOp =
            TestOp(
                Method.GET,
                "/payments",
                options = RequestOptions.builder().security(SecurityRequirement.of("apiKey")).build(),
            )
        val strategy = LinkHeaderPaginationStrategy(ItemsExtractor { resp -> listOf(resp.body.string()) })
        val items = Paginator(pagePipeline, listOp.toRequest(base, StubSerde), strategy).toList()
        assertEquals(listOf("p1", "p2"), items)
        assertEquals(
            listOf<String?>("secret-key", "secret-key"),
            pageKeys,
            "security requirement on operation options must reach Auth on every page of a paginator",
        )
    }

    @Test
    fun `toRequest trims a trailing slash on the base before joining`() {
        val request = TestOp(Method.GET, "/pets").toRequest("https://api.example.com/", StubSerde)
        assertEquals("https://api.example.com/pets", request.url.toExternalForm())
    }

    @Test
    fun `toRequest joins a base that already has a path prefix`() {
        val request = TestOp(Method.GET, "/pets").toRequest("https://api.example.com/v1", StubSerde)
        assertEquals("https://api.example.com/v1/pets", request.url.toExternalForm())
    }

    @Test
    fun `toRequest throws when a template variable has no value`() {
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets/{petId}").toRequest(base, StubSerde)
        }
    }

    @Test
    fun `toRequest fails fast on a template variable containing a slash rather than emitting it literally`() {
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets/{a/b}").toRequest(base, StubSerde)
        }
    }

    @Test
    fun `minimal operation uses empty defaults`() {
        val op = MinimalOp()
        assertTrue(op.pathParams().isEmpty())
        assertTrue(op.queryParams().isEmpty())
        assertTrue(op.headers().names().isEmpty())
        assertNull(op.body(StubSerde))
        assertEquals(RequestOptions.EMPTY, op.options)
        assertEquals("https://api.example.com/ping", op.toRequest(base, StubSerde).url.toExternalForm())
    }

    @Test
    fun `operation options do not affect wire request equality`() {
        val unnamed = TestOp(Method.GET, "/pets").toRequest(base, StubSerde)
        val named =
            TestOp(
                Method.GET,
                "/pets",
                options = RequestOptions.builder().operationName("ListPets").build(),
            ).toRequest(base, StubSerde)
        assertEquals("ListPets", named.options.operationName)
        assertEquals(unnamed, named)
    }

    @Test
    fun `toRequest merges a base URL query ahead of the operation query`() {
        val query = QueryParams.builder().add("limit", "20").build()
        val request =
            TestOp(Method.GET, "/pets", query = query).toRequest("https://api.example.com/v1?sv=X&sig=Y", StubSerde)
        assertEquals("https://api.example.com/v1/pets?sv=X&sig=Y&limit=20", request.url.toExternalForm())
    }

    @Test
    fun `toRequest preserves a base URL query when the operation contributes none`() {
        val request = TestOp(Method.GET, "/pets").toRequest("https://api.example.com?sv=X", StubSerde)
        assertEquals("https://api.example.com/pets?sv=X", request.url.toExternalForm())
    }

    @Test
    fun `toRequest preserves a significant trailing slash when the path is empty`() {
        val request = TestOp(Method.GET, "").toRequest("https://api.example.com/v1/", StubSerde)
        assertEquals("https://api.example.com/v1/", request.url.toExternalForm())
    }

    @Test
    fun `toRequest does not double the separator when the base query ends with an ampersand`() {
        val query = QueryParams.builder().add("b", "2").build()
        val request = TestOp(Method.GET, "/pets", query = query).toRequest("https://api.example.com/v1?a=1&", StubSerde)
        assertEquals("https://api.example.com/v1/pets?a=1&b=2", request.url.toExternalForm())
    }

    @Test
    fun `toRequest drops a dangling base query separator when the operation contributes none`() {
        val request = TestOp(Method.GET, "/pets").toRequest("https://api.example.com/v1?a=1&", StubSerde)
        assertEquals("https://api.example.com/v1/pets?a=1", request.url.toExternalForm())
    }

    @Test
    fun `toRequest rejects a base URL carrying a fragment`() {
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets").toRequest("https://api.example.com/v1#frag", StubSerde)
        }
    }

    @Test
    fun `toRequest throws IllegalArgumentException for a malformed base URL`() {
        assertFailsWith<IllegalArgumentException> {
            TestOp(Method.GET, "/pets").toRequest("api.example.com", StubSerde)
        }
    }

    @Test
    fun `toRequest base URL errors never echo the base URL userinfo path or query`() {
        val withFragment =
            assertFailsWith<IllegalArgumentException> {
                TestOp(Method.GET, "/pets")
                    .toRequest("https://user:s3cret@api.example.com/bot123/v1?sig=s3cret#frag", StubSerde)
            }
        assertTrue(
            withFragment.message.orEmpty().startsWith("Base URL must not contain a fragment"),
            withFragment.message,
        )
        assertFalse(withFragment.stackTraceToString().contains("s3cret"), withFragment.stackTraceToString())
        assertFalse(withFragment.stackTraceToString().contains("bot123"), withFragment.stackTraceToString())

        val malformed =
            assertFailsWith<IllegalArgumentException> {
                TestOp(Method.GET, "/pets")
                    .toRequest("//user:s3cret@api.example.com/bot123/v1?sig=s3cret", StubSerde)
            }
        assertTrue(malformed.message.orEmpty().startsWith("Cannot assemble a request"), malformed.message)
        assertFalse(malformed.stackTraceToString().contains("s3cret"), malformed.stackTraceToString())
        assertFalse(malformed.stackTraceToString().contains("bot123"), malformed.stackTraceToString())
    }
}
