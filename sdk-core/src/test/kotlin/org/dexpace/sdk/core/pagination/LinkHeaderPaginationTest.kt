/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.http.common.JdkUrlParsing
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.net.MalformedURLException
import java.net.URL
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class LinkHeaderPaginationTest {
    @BeforeTest
    fun setup() {
        installIoProvider()
    }

    private fun initialRequest(): Request =
        Request.builder()
            .url("https://api.example.com/repo/issues")
            .method(Method.GET)
            .build()

    private val itemsExtractor =
        ItemsExtractor<String> { resp ->
            val body = resp.body!!.source().use { it.readUtf8() }
            if (body.isEmpty()) emptyList() else body.split(",")
        }

    @Test
    fun `link strategy accepts a Java-style SAM extractor and walks two pages`() {
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "i1,i2",
                extraHeaders = mapOf("Link" to "<https://api.example.com/repo/issues?page=2>; rel=\"next\""),
            )
        }
        client.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "i3,i4")
        }
        // Java caller path: an explicit ItemsExtractor implementation, not a Kotlin function type.
        val javaStyle =
            object : ItemsExtractor<String> {
                override fun extract(response: Response): List<String> {
                    val body = response.body!!.source().use { it.readUtf8() }
                    return if (body.isEmpty()) emptyList() else body.split(",")
                }
            }
        val paginator = Paginator(client, initialRequest(), LinkHeaderPaginationStrategy(javaStyle))
        assertEquals(listOf("i1", "i2", "i3", "i4"), paginator.iterateAll().toList())
        assertEquals(2, client.callCount)
    }

    @Test
    fun `link header rel next is followed across multiple link values`() {
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            val linkHeader =
                "<https://api.example.com/repo/issues?page=2>; rel=\"next\", " +
                    "<https://api.example.com/repo/issues?page=10>; rel=\"last\""
            textResponse(req, "i1,i2", extraHeaders = mapOf("Link" to linkHeader))
        }
        client.on("https://api.example.com/repo/issues?page=2") { req ->
            val linkHeader =
                "<https://api.example.com/repo/issues?page=3>; rel=\"next\", " +
                    "<https://api.example.com/repo/issues?page=1>; rel=\"prev\""
            textResponse(req, "i3,i4", extraHeaders = mapOf("Link" to linkHeader))
        }
        client.on("https://api.example.com/repo/issues?page=3") { req ->
            // No Link header → end of pagination.
            textResponse(req, "i5")
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("i1", "i2", "i3", "i4", "i5"), paginator.iterateAll().toList())
        assertEquals(3, client.callCount)
    }

    @Test
    fun `multiple Link header instances are concatenated`() {
        // GitHub historically emitted a single Link header, but some servers (and proxies)
        // split into multiple header lines. The strategy joins them with commas so a single
        // parser handles both wire shapes.
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            val response =
                Response.builder()
                    .request(req)
                    .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                    .status(org.dexpace.sdk.core.http.response.Status.OK)
                    .addHeader(
                        "Link",
                        "<https://api.example.com/repo/issues?page=2>; rel=\"next\"",
                    )
                    .addHeader(
                        "Link",
                        "<https://api.example.com/repo/issues?page=99>; rel=\"last\"",
                    )
                    .body(stringBody("only"))
                    .build()
            response
        }
        client.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "tail")
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("only", "tail"), paginator.iterateAll().toList())
        assertEquals(2, client.callCount)
    }

    @Test
    fun `unquoted rel value is supported`() {
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "x",
                extraHeaders =
                    mapOf(
                        "Link" to "<https://api.example.com/repo/issues?page=2>; rel=next",
                    ),
            )
        }
        client.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "y")
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("x", "y"), paginator.iterateAll().toList())
    }

    @Test
    fun `multi-relation rel attribute matches next when listed among others`() {
        // RFC 5988 allows multiple relations in one `rel` parameter, e.g. `rel="next first"`.
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "a",
                extraHeaders =
                    mapOf(
                        "Link" to
                            "<https://api.example.com/repo/issues?page=2>; rel=\"first next\"",
                    ),
            )
        }
        client.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "b")
        }
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("a", "b"), paginator.iterateAll().toList())
    }

    @Test
    fun `relative rel next link is resolved against the page URL and paginated`() {
        // RFC 8288 permits relative Link targets; real APIs emit them. The strategy must
        // resolve them against the originating page's response URL, not feed them to a bare
        // single-arg URL(...) (which throws MalformedURLException on a relative reference).
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "i1,i2",
                extraHeaders = mapOf("Link" to "</repo/issues?page=2>; rel=\"next\""),
            )
        }
        client.on("https://api.example.com/repo/issues?page=2") { req ->
            // A relative reference resolved against the page-2 URL resolves the path the same way.
            textResponse(
                req,
                "i3,i4",
                extraHeaders = mapOf("Link" to "</repo/issues?page=3>; rel=\"next\""),
            )
        }
        client.on("https://api.example.com/repo/issues?page=3") { req ->
            // No Link header → end of pagination.
            textResponse(req, "i5")
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("i1", "i2", "i3", "i4", "i5"), paginator.iterateAll().toList())
        assertEquals(3, client.callCount)
        assertEquals(
            listOf(
                "https://api.example.com/repo/issues",
                "https://api.example.com/repo/issues?page=2",
                "https://api.example.com/repo/issues?page=3",
            ),
            client.receivedUrls,
        )
    }

    @Test
    fun `query-only relative rel next link preserves the full base path`() {
        // RFC 3986: a query-only reference ("?page=2") resolves against the base's FULL path,
        // yielding ".../repo/issues?page=2". Java's URL(base, ref) AND URI.resolve both follow the
        // older RFC 2396 and drop the base's last path segment (".../repo/?page=2"), which points
        // the next page at the wrong resource.
        val initial = initialRequest() // https://api.example.com/repo/issues
        val response =
            textResponse(initial, "i1,i2", extraHeaders = mapOf("Link" to "<?page=2>; rel=\"next\""))

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val info = strategy.parse(response, initial)

        assertEquals(
            "https://api.example.com/repo/issues?page=2",
            info.nextRequest?.url?.toString(),
            "a query-only relative next link must keep the full base path",
        )
    }

    @Test
    fun `query-only relative rel next link is followed end-to-end`() {
        // The same query-only case, driven through the paginator: the resolved URL must match the
        // registered page-2 handler, proving the next request actually targets ".../issues?page=2".
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            textResponse(req, "i1,i2", extraHeaders = mapOf("Link" to "<?page=2>; rel=\"next\""))
        }
        client.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "i3")
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("i1", "i2", "i3"), paginator.iterateAll().toList())
        assertEquals(
            listOf(
                "https://api.example.com/repo/issues",
                "https://api.example.com/repo/issues?page=2",
            ),
            client.receivedUrls,
        )
    }

    @Test
    fun `unparseable next link target ends the stream instead of aborting iteration`() {
        // An unparseable next-link target cannot be resolved into a valid URI/URL; the strategy
        // must treat it as end-of-stream rather than letting URISyntaxException or
        // MalformedURLException escape and abort the whole iteration.
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "i1,i2",
                extraHeaders = mapOf("Link" to "<wat://%%%bad>; rel=\"next\""),
            )
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("i1", "i2"), paginator.iterateAll().toList())
        assertEquals(1, client.callCount)
    }

    @Test
    fun `quoted comma inside parameter value does not split link values`() {
        // A `title="hello, world"` parameter must not cause the parser to split the link value
        // at the embedded comma.
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            val linkHeader =
                "<https://api.example.com/repo/issues?page=2>; " +
                    "title=\"hello, world\"; rel=\"next\""
            textResponse(req, "p", extraHeaders = mapOf("Link" to linkHeader))
        }
        client.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "q")
        }
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("p", "q"), paginator.iterateAll().toList())
    }

    @Test
    fun `backslash authority in rel next link ends the stream without sending a request`() {
        // On JDK 8/11/17, URL(base, "https://evil.example\\@api.example.com/p2") parses host
        // api.example.com while OkHttp connects to evil.example. RFC 3986 / URI rejects '\' and
        // the strategy must treat the link as unresolvable (end of stream).
        val client = StubHttpClient()
        client.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "i1,i2",
                extraHeaders =
                    mapOf("Link" to "<https://evil.example\\@api.example.com/p2>; rel=\"next\""),
            )
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(client, initialRequest(), strategy)
        assertEquals(listOf("i1", "i2"), paginator.iterateAll().toList())
        assertEquals(1, client.callCount)
    }

    @Test
    fun `malformed or unresolvable next links end the stream`() {
        val hostileLinks =
            listOf(
                "<https://bob@corp.example:S3CR3T@api.example.com/p2>; rel=\"next\"",
                "<https:///evil.example/p2>; rel=\"next\"",
                "<https:/evil.example/p2>; rel=\"next\"",
                "<not a url>; rel=\"next\"",
                "<https://\u0131bm.example/p2>; rel=\"next\"",
                // Valid RFC 3986 URI with an unknown scheme: passes URI(ref) and exercises
                // URL(base, ref) throwing MalformedURLException.
                "<wat://example.com/p2>; rel=\"next\"",
                // Signed ports, outside RFC 3986's `port = *DIGIT`: java.net.URL reads -1 and 443,
                // OkHttp refuses -1, and java.net.URI finds no host in either.
                "<https://api.example.com:-1/p2>; rel=\"next\"",
                "<https://api.example.com:+443/p2>; rel=\"next\"",
                // Not an RFC 3986 reference ('|'), though URL(base, ref) drops the segment holding
                // it: only URI(ref) refuses this one.
                "<a|b/../p2>; rel=\"next\"",
                // An authority with an empty host, which OkHttp refuses: only the host check ends it.
                "<https://:443/p2>; rel=\"next\"",
            )
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val initial = initialRequest()
        for (linkHeader in hostileLinks) {
            val headers =
                org.dexpace.sdk.core.http.common.Headers.Builder()
                    .addUnsafeNonAscii("Link", linkHeader)
                    .build()
            val response =
                Response.builder()
                    .request(initial)
                    .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                    .status(org.dexpace.sdk.core.http.response.Status.OK)
                    .headers(headers)
                    .body(stringBody("i1"))
                    .build()
            val info = strategy.parse(response, initial)
            assertEquals(null, info.nextRequest, "expected end-of-stream for Link: $linkHeader")
        }
    }

    @Test
    fun `relative next link against a non-URI base URL ends the stream`() {
        // Exercises URI(resolved.toExternalForm()): `?page=2` is a valid URI reference and the
        // resolved authority is valid, so only the post-resolution URI validation rejects the
        // unencoded space inherited from the base path.
        val baseWithSpace =
            Request.builder()
                .method(Method.GET)
                .url("https://api.example.com/repo/my issues")
                .build()
        val response = textResponse(baseWithSpace, "i1", mapOf("Link" to "<?page=2>; rel=\"next\""))
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        assertEquals(null, strategy.parse(response, baseWithSpace).nextRequest)
    }

    @Test
    fun `relative next link against a base URL whose host holds two at signs ends the stream`() {
        // URL(protocol, host, port, file) keeps an '@' in the host before JDK 20, as parsing a
        // second '@' does on JDK 8 updates before 8u121; a relative link inherits that host, and
        // OkHttp splits the authority at its last '@'. Only the '@' count ends this one. From
        // JDK 20 the constructor refuses the '@', so no such base URL exists.
        if (JdkUrlParsing.refusesAtConstruction) {
            assertFailsWith<MalformedURLException> {
                URL("https", "user@corp.example@api.example.com", -1, "/repo/issues")
            }
        } else {
            val base =
                Request.builder()
                    .method(Method.GET)
                    .url(URL("https", "user@corp.example@api.example.com", -1, "/repo/issues"))
                    .build()
            val response = textResponse(base, "i1", mapOf("Link" to "</repo/issues?page=2>; rel=\"next\""))
            val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
            assertEquals(null, strategy.parse(response, base).nextRequest)
        }
    }

    @Test
    fun `valid RFC 3986 authorities of every character class resolve unchanged`() {
        val validTargets =
            listOf(
                "https://API-1.example.com:8443/repo/issues?page=2",
                "https://[2001:db8::1]:8443/repo/issues?page=2",
                "https://user:pass@api.example.com/repo/issues?page=2",
                // RFC 3986 allows an empty port and leading zeros (`port = *DIGIT`).
                "https://api.example.com:/repo/issues?page=2",
                "https://api.example.com:08443/repo/issues?page=2",
                // Percent-encoded, sub-delimiter and unreserved characters RFC 3986 allows.
                "https://user:p%40ss@api.example.com/repo/issues?page=2",
                "https://u!\$&'()*+,;=@api.example.com/repo/issues?page=2",
                "https://a~b_c.example/repo/issues?page=2",
            )
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val initial = initialRequest()
        for (target in validTargets) {
            val response = textResponse(initial, "i1", mapOf("Link" to "<$target>; rel=\"next\""))
            val info = strategy.parse(response, initial)
            assertEquals(target, info.nextRequest?.url?.toExternalForm())
        }
    }

    private fun stringBody(content: String): org.dexpace.sdk.core.http.response.ResponseBody {
        val bytes = content.toByteArray(Charsets.UTF_8)
        return object : org.dexpace.sdk.core.http.response.ResponseBody() {
            private var cached: org.dexpace.sdk.core.io.BufferedSource? = null

            override fun mediaType(): org.dexpace.sdk.core.http.common.MediaType? = null

            override fun contentLength(): Long = bytes.size.toLong()

            override fun source(): org.dexpace.sdk.core.io.BufferedSource =
                cached ?: org.dexpace.sdk.core.io.Io.provider.source(bytes).also { cached = it }

            override fun close() {
                cached?.close()
            }
        }
    }
}
