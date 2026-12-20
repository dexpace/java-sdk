/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.net.URL
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * Tests for [LinkHeaderPaginationStrategy] ported onto [Sender] (§6.10, PAGE-18, PAGE-19, PAGE-20).
 *
 * Dispositions (S8 P1, SD-44, SD-59, PAGE-19):
 * - All pre-redesign Link-header parsing and resolution tests are ported verbatim onto [StubSender].
 * - PR #573's `relative next link against a base URL whose host holds two at signs ends the stream`
 *   and the `UrlAuthority.isPlain`-only subcases of `malformed or unresolvable next links end the
 *   stream` (two-`@` userinfo, lookalike host `ıbm.example`, signed ports `:-1`/`+443`, `a|b/../p2`)
 *   are superseded by SD-40/SD-44/SD-59: `LinkHeaderPaginationStrategy` now resolves via the shared
 *   `UrlResolver.resolveFollowableLink` (dot segments removed per RFC 3986 §5.2.4, unaddressable
 *   targets refused via transport `canSend`, and origin-less links stripped of userinfo and built-in
 *   secrets in `PaginatorSecurityTest`).
 */
class LinkHeaderPaginationTest {
    @BeforeTest
    fun setup() {
        installIoProvider()
    }

    private fun initialRequest(url: String = "https://api.example.com/repo/issues"): Request =
        Request.builder()
            .url(url)
            .method(Method.GET)
            .build()

    private val itemsExtractor =
        ItemsExtractor<String> { resp ->
            val body = checkNotNull(resp.body).source().use { it.readUtf8() }
            if (body.isEmpty()) emptyList() else body.split(",")
        }

    @Test
    fun `link strategy accepts a Java-style SAM extractor and walks two pages`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "i1,i2",
                extraHeaders = mapOf("Link" to "<https://api.example.com/repo/issues?page=2>; rel=\"next\""),
            )
        }
        sender.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "i3,i4")
        }
        val javaStyle =
            object : ItemsExtractor<String> {
                override fun extract(response: Response): List<String> {
                    val body = checkNotNull(response.body).source().use { it.readUtf8() }
                    return if (body.isEmpty()) emptyList() else body.split(",")
                }
            }
        val paginator = Paginator(sender, initialRequest(), LinkHeaderPaginationStrategy(javaStyle))
        assertEquals(listOf("i1", "i2", "i3", "i4"), paginator.iterateAll().toList())
        assertEquals(2, sender.callCount)
    }

    @Test
    fun `link header rel next is followed across multiple link values`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            val linkHeader =
                "<https://api.example.com/repo/issues?page=2>; rel=\"next\", " +
                    "<https://api.example.com/repo/issues?page=10>; rel=\"last\""
            textResponse(req, "i1,i2", extraHeaders = mapOf("Link" to linkHeader))
        }
        sender.on("https://api.example.com/repo/issues?page=2") { req ->
            val linkHeader =
                "<https://api.example.com/repo/issues?page=3>; rel=\"next\", " +
                    "<https://api.example.com/repo/issues?page=1>; rel=\"prev\""
            textResponse(req, "i3,i4", extraHeaders = mapOf("Link" to linkHeader))
        }
        sender.on("https://api.example.com/repo/issues?page=3") { req ->
            textResponse(req, "i5")
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(sender, initialRequest(), strategy)
        assertEquals(listOf("i1", "i2", "i3", "i4", "i5"), paginator.iterateAll().toList())
        assertEquals(3, sender.callCount)
    }

    @Test
    fun `multiple Link header instances are concatenated`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            Response.builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .status(Status.OK)
                .addHeader("Link", "<https://api.example.com/repo/issues?page=2>; rel=\"next\"")
                .addHeader("Link", "<https://api.example.com/repo/issues?page=99>; rel=\"last\"")
                .body(textResponse(req, "only").body)
                .build()
        }
        sender.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "tail")
        }

        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        val paginator = Paginator(sender, initialRequest(), strategy)
        assertEquals(listOf("only", "tail"), paginator.iterateAll().toList())
        assertEquals(2, sender.callCount)
    }

    @Test
    fun `unquoted rel value is supported`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "x",
                extraHeaders = mapOf("Link" to "<https://api.example.com/repo/issues?page=2>; rel=next"),
            )
        }
        sender.on("https://api.example.com/repo/issues?page=2") { req -> textResponse(req, "y") }

        val paginator = Paginator(sender, initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("x", "y"), paginator.iterateAll().toList())
    }

    @Test
    fun `multi-relation rel attribute matches next when listed among others`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "a",
                extraHeaders =
                    mapOf("Link" to "<https://api.example.com/repo/issues?page=2>; rel=\"first next\""),
            )
        }
        sender.on("https://api.example.com/repo/issues?page=2") { req -> textResponse(req, "b") }

        val paginator = Paginator(sender, initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("a", "b"), paginator.iterateAll().toList())
    }

    @Test
    fun `relative rel next link is resolved against the page URL and paginated`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            textResponse(req, "i1,i2", extraHeaders = mapOf("Link" to "</repo/issues?page=2>; rel=\"next\""))
        }
        sender.on("https://api.example.com/repo/issues?page=2") { req ->
            textResponse(req, "i3,i4", extraHeaders = mapOf("Link" to "</repo/issues?page=3>; rel=\"next\""))
        }
        sender.on("https://api.example.com/repo/issues?page=3") { req -> textResponse(req, "i5") }

        val paginator = Paginator(sender, initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("i1", "i2", "i3", "i4", "i5"), paginator.iterateAll().toList())
        assertEquals(3, sender.callCount)
        assertEquals(
            listOf(
                "https://api.example.com/repo/issues",
                "https://api.example.com/repo/issues?page=2",
                "https://api.example.com/repo/issues?page=3",
            ),
            sender.receivedUrls,
        )
    }

    @Test
    fun `relative rel next link removes dot segments per RFC 3986`() {
        // SD-59 / §6.10: `URL(base, ref)` keeps dot segments in an absolute-path reference,
        // whereas RFC 3986 §5.2.4 resolves `/v1/../v2?page=2` to `/v2?page=2`.
        val sender = StubSender()
        sender.on("https://api.example.com/v1/items?page=1") { req ->
            textResponse(req, "i1,i2", extraHeaders = mapOf("Link" to "</v1/../v2?page=2>; rel=\"next\""))
        }
        sender.on("https://api.example.com/v2?page=2") { req -> textResponse(req, "i3") }

        val paginator =
            Paginator(
                sender,
                initialRequest("https://api.example.com/v1/items?page=1"),
                LinkHeaderPaginationStrategy(itemsExtractor),
            )
        assertEquals(listOf("i1", "i2", "i3"), paginator.iterateAll().toList())
        assertEquals(
            listOf(
                "https://api.example.com/v1/items?page=1",
                "https://api.example.com/v2?page=2",
            ),
            sender.receivedUrls,
        )
    }

    @Test
    fun `query-only relative rel next link preserves the full base path`() {
        val initial = initialRequest()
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
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            textResponse(req, "i1,i2", extraHeaders = mapOf("Link" to "<?page=2>; rel=\"next\""))
        }
        sender.on("https://api.example.com/repo/issues?page=2") { req -> textResponse(req, "i3") }

        val paginator = Paginator(sender, initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("i1", "i2", "i3"), paginator.iterateAll().toList())
        assertEquals(
            listOf(
                "https://api.example.com/repo/issues",
                "https://api.example.com/repo/issues?page=2",
            ),
            sender.receivedUrls,
        )
    }

    @Test
    fun `unparseable next link target ends the stream instead of aborting iteration`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            textResponse(req, "i1,i2", extraHeaders = mapOf("Link" to "<wat://%%%bad>; rel=\"next\""))
        }

        val paginator = Paginator(sender, initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("i1", "i2"), paginator.iterateAll().toList())
        assertEquals(1, sender.callCount)
    }

    @Test
    fun `quoted comma inside parameter value does not split link values`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            val linkHeader =
                "<https://api.example.com/repo/issues?page=2>; title=\"hello, world\"; rel=\"next\""
            textResponse(req, "p", extraHeaders = mapOf("Link" to linkHeader))
        }
        sender.on("https://api.example.com/repo/issues?page=2") { req -> textResponse(req, "q") }

        val paginator = Paginator(sender, initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("p", "q"), paginator.iterateAll().toList())
    }

    @Test
    fun `backslash authority in rel next link ends the stream without sending a request`() {
        val sender = StubSender()
        sender.on("https://api.example.com/repo/issues") { req ->
            textResponse(
                req,
                "i1,i2",
                extraHeaders =
                    mapOf("Link" to "<https://evil.example\\@api.example.com/p2>; rel=\"next\""),
            )
        }

        val paginator = Paginator(sender, initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("i1", "i2"), paginator.iterateAll().toList())
        assertEquals(1, sender.callCount)
    }

    @Test
    fun `unresolvable empty-host bad-port and non-http next links end the stream with one request`() {
        // SD-59 / §6.10 / PAGE-19: every link below must terminate the stream cleanly with the
        // sender called exactly once (no second page sent, no exception thrown).
        val unresolvableLinks =
            listOf(
                "<//>; rel=\"next\"",
                "<///h/p>; rel=\"next\"",
                "<////h/p>; rel=\"next\"",
                "<https:///evil.example/p2>; rel=\"next\"",
                "<https:/evil.example/p2>; rel=\"next\"",
                "<https://:443/p2>; rel=\"next\"",
                "<not a url>; rel=\"next\"",
                "<http://h:x/p2>; rel=\"next\"",
                "<http://api.example.com:65536/p2>; rel=\"next\"",
                "<http://api.example.com:0/p2>; rel=\"next\"",
                "<file:///etc/hosts>; rel=\"next\"",
                "<wat://example.com/p2>; rel=\"next\"",
                "<https://api.example.com/a|b>; rel=\"next\"",
            )
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        for (linkHeader in unresolvableLinks) {
            val sender = StubSender()
            sender.on("https://api.example.com/repo/issues") { req ->
                val headers = Headers.Builder().addUnsafeNonAscii("Link", linkHeader).build()
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .headers(headers)
                    .body(textResponse(req, "i1").body)
                    .build()
            }
            val paginator = Paginator(sender, initialRequest(), strategy)
            assertEquals(listOf("i1"), paginator.iterateAll().toList(), "expected end-of-stream for Link: $linkHeader")
            assertEquals(1, sender.callCount, "sender must be called once for Link: $linkHeader")
        }
    }

    @Test
    fun `pipeline transport canSend gates whether next link is followed`() {
        // SD-59 / TRANSPORT-38 / PAGE-19: `http://my_host/p2` ends the stream when the pipeline's
        // transport reports `canSend == false`, and is sent when `canSend == true`.
        val refusingBacking =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.host == "api.example.com") {
                    textResponse(req, "p1", extraHeaders = mapOf("Link" to "<http://my_host/p2>; rel=\"next\""))
                } else {
                    textResponse(req, "p2")
                }
            }
        val refusingTransport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = refusingBacking.execute(request, call)

                override fun canSend(url: URL): Boolean = !url.host.contains('_')
            }
        val refusedPaginator =
            Paginator(Sender.of(refusingTransport), initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("p1"), refusedPaginator.iterateAll().toList())
        assertEquals(1, refusingBacking.requests.size, "canSend=false must end stream without sending page 2")

        val acceptingBacking =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.host == "api.example.com") {
                    textResponse(req, "p1", extraHeaders = mapOf("Link" to "<http://my_host/p2>; rel=\"next\""))
                } else {
                    textResponse(req, "p2")
                }
            }
        val acceptingPaginator =
            Paginator(Sender.of(acceptingBacking), initialRequest(), LinkHeaderPaginationStrategy(itemsExtractor))
        assertEquals(listOf("p1", "p2"), acceptingPaginator.iterateAll().toList())
        assertEquals(
            listOf("https://api.example.com/repo/issues", "http://my_host/p2"),
            acceptingBacking.requests.map { it.url.toExternalForm() },
        )
    }

    @Test
    fun `relative next link against a non-URI base URL ends the stream`() {
        val baseWithSpace =
            Request.builder()
                .method(Method.GET)
                .url("https://api.example.com/repo/my issues")
                .build()
        val response = textResponse(baseWithSpace, "i1", mapOf("Link" to "<?page=2>; rel=\"next\""))
        val strategy = LinkHeaderPaginationStrategy(itemsExtractor)
        assertNull(strategy.parse(response, baseWithSpace).nextRequest)
    }

    @Test
    fun `valid RFC 3986 authorities of every character class resolve unchanged`() {
        val validTargets =
            listOf(
                "https://API-1.example.com:8443/repo/issues?page=2",
                "https://[2001:db8::1]:8443/repo/issues?page=2",
                "https://user:pass@api.example.com/repo/issues?page=2",
                "https://api.example.com:/repo/issues?page=2",
                "https://api.example.com:08443/repo/issues?page=2",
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

    @Test
    fun `direct strategy parse strips built-in secrets and userinfo on cross-origin link while keeping Accept`() {
        val initial =
            Request.builder()
                .url("https://api.example.com/repo/issues")
                .method(Method.GET)
                .addHeader("Authorization", "Bearer SECRET_AUTH")
                .addHeader("Proxy-Authorization", "Basic SECRET_PROXY")
                .addHeader("Cookie", "sid=SECRET_COOKIE")
                .addHeader("Accept", "application/json")
                .build()
        val response =
            textResponse(
                initial,
                "i1",
                mapOf("Link" to "<https://u@x:S3CR3T@other.example.com/p2>; rel=\"next\""),
            )
        val info = LinkHeaderPaginationStrategy(itemsExtractor).parse(response, initial)
        val next = checkNotNull(info.nextRequest)

        assertEquals("https://other.example.com/p2", next.url.toExternalForm())
        assertNull(next.headers.get("Authorization"))
        assertNull(next.headers.get("Proxy-Authorization"))
        assertNull(next.headers.get("Cookie"))
        assertEquals("application/json", next.headers.get("Accept"))
    }
}
