/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.legacy.steps

import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.pipeline.legacy.HttpPipelineBuilder
import org.dexpace.sdk.core.http.pipeline.legacy.Stage
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.FakeSlf4jLogger
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpClient
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.event.Level
import java.util.EnumSet
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

class RedirectStepTest {
    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @AfterTest
    fun tearDown() {
        // No globals to clean up.
    }

    // ----------------- Type-level invariants -----------------

    @Test
    fun `stage is REDIRECT and final`() {
        val step = DefaultRedirectStep()
        assertEquals(Stage.REDIRECT, step.stage)

        // Custom subclass still inherits REDIRECT — final override at the abstract base.
        val custom =
            object : RedirectStep() {
                override fun process(
                    request: Request,
                    next: org.dexpace.sdk.core.http.pipeline.legacy.PipelineNext,
                ): Response = next.process()
            }
        assertEquals(Stage.REDIRECT, custom.stage)
    }

    // ----------------- Happy-path follow -----------------

    @Test
    fun `follows 301 with Location header on a GET request`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "https://api.example.com/v2/x") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/x"))
        assertEquals(200, response.status.code)
        assertEquals(2, fake.callCount)
        assertEquals("https://api.example.com/x", fake.requests[0].url.toString())
        assertEquals("https://api.example.com/v2/x", fake.requests[1].url.toString())
    }

    @Test
    fun `follows 302 on GET`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://api.example.com/moved") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/orig"))
        assertEquals(200, response.status.code)
        assertEquals("https://api.example.com/moved", fake.requests[1].url.toString())
    }

    @Test
    fun `follows 307 on POST with replayable body`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(307).header("Location", "https://api.example.com/v2") }
                .enqueue { status(201) }

        val pipeline =
            HttpPipelineBuilder(fake)
                // 307/308 reuse the original method, so POST must be in allowedMethods.
                .append(
                    DefaultRedirectStep(
                        HttpRedirectOptions(
                            allowedMethods = EnumSet.of(Method.GET, Method.HEAD, Method.POST),
                        ),
                    ),
                )
                .build()

        val body = RequestBody.create("payload".toByteArray(Charsets.UTF_8), MediaType.parse("text/plain"))
        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/v1")
                .body(body)
                .build()

        val response = pipeline.send(request)
        assertEquals(201, response.status.code)
        assertEquals(Method.POST, fake.requests[1].method)
        // Body is preserved.
        assertNotNull(fake.requests[1].body)
        assertEquals(body, fake.requests[1].body)
    }

    @Test
    fun `follows 308 on PUT with replayable body`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(308).header("Location", "https://api.example.com/new-loc") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(
                    DefaultRedirectStep(
                        HttpRedirectOptions(allowedMethods = EnumSet.allOf(Method::class.java)),
                    ),
                )
                .build()

        val body = RequestBody.create("doc".toByteArray(Charsets.UTF_8))
        val request =
            Request.builder()
                .method(Method.PUT)
                .url("https://api.example.com/old-loc")
                .body(body)
                .build()

        val response = pipeline.send(request)
        assertEquals(200, response.status.code)
        assertEquals(Method.PUT, fake.requests[1].method)
        assertNotNull(fake.requests[1].body)
    }

    // ----------------- Default allow-list behavior -----------------

    @Test
    fun `does NOT follow 301 on POST by default`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "https://api.example.com/v2") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep()) // default: GET, HEAD only
                .build()

        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/v1")
                .body(RequestBody.create("x".toByteArray()))
                .build()

        val response = pipeline.send(request)
        assertEquals(301, response.status.code)
        assertEquals(1, fake.callCount)
    }

    // ----------------- Security: Authorization stripping -----------------

    @Test
    fun `strips Authorization header on redirect`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://other.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val request =
            Request.builder()
                .method(Method.GET)
                .url("https://api.example.com/x")
                .addHeader("Authorization", "Bearer secret-token")
                .build()

        pipeline.send(request)

        val reissued = fake.requests[1]
        assertNull(reissued.headers.get(HttpHeaderName.AUTHORIZATION))
        // Original request, however, still has it (immutable).
        assertEquals("Bearer secret-token", request.headers.get(HttpHeaderName.AUTHORIZATION))
    }

    // ----------------- Security: Cookie / Proxy-Authorization stripping (S-2) -----------------

    @Test
    fun `strips Cookie and Proxy-Authorization on a cross-origin redirect`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://other.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val request =
            Request.builder()
                .method(Method.GET)
                .url("https://api.example.com/x")
                .addHeader("Authorization", "Bearer secret-token")
                .addHeader("Cookie", "session=abc123")
                .addHeader("Proxy-Authorization", "Basic cHJveHk=")
                .build()

        pipeline.send(request)

        val reissued = fake.requests[1]
        assertNull(reissued.headers.get(HttpHeaderName.AUTHORIZATION), "Authorization must be stripped")
        assertNull(reissued.headers.get(HttpHeaderName.COOKIE), "Cookie must be stripped cross-origin")
        assertNull(
            reissued.headers.get(HttpHeaderName.PROXY_AUTHORIZATION),
            "Proxy-Authorization must be stripped cross-origin",
        )
    }

    @Test
    fun `retains Cookie on a same-origin redirect`() {
        // Cookie is origin-scoped — it may legitimately follow a same-origin redirect.
        // (Authorization is still stripped; re-stamping is the AuthStep's job.)
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://api.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val request =
            Request.builder()
                .method(Method.GET)
                .url("https://api.example.com/x")
                .addHeader("Cookie", "session=abc123")
                .build()

        pipeline.send(request)

        val reissued = fake.requests[1]
        assertEquals("session=abc123", reissued.headers.get(HttpHeaderName.COOKIE))
    }

    @Test
    fun `strips Cookie and Proxy-Authorization on a 303 cross-origin redirect`() {
        // The 303 GET-rebuild path must also drop origin-scoped credentials cross-origin.
        val fake =
            FakeHttpClient()
                .enqueue { status(303).header("Location", "https://other.example.com/done") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(follow303 = true)))
                .build()

        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/submit")
                .addHeader("Cookie", "session=abc123")
                .addHeader("Proxy-Authorization", "Basic cHJveHk=")
                .addHeader("Authorization", "Bearer secret")
                .body(RequestBody.create("{}".toByteArray()))
                .build()

        pipeline.send(request)

        val reissued = fake.requests[1]
        assertNull(reissued.headers.get(HttpHeaderName.COOKIE), "Cookie stripped on 303 cross-origin")
        assertNull(
            reissued.headers.get(HttpHeaderName.PROXY_AUTHORIZATION),
            "Proxy-Authorization stripped on 303 cross-origin",
        )
        assertNull(reissued.headers.get(HttpHeaderName.AUTHORIZATION))
    }

    @Test
    fun `strips Authorization even on same-origin redirect`() {
        // Defensive: auth re-stamping is the AuthStep's job, not ours.
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://api.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val request =
            Request.builder()
                .method(Method.GET)
                .url("https://api.example.com/v1")
                .addHeader("Authorization", "Bearer secret-token")
                .build()

        pipeline.send(request)

        val reissued = fake.requests[1]
        assertNull(reissued.headers.get(HttpHeaderName.AUTHORIZATION))
    }

    // ----------------- Loop detection -----------------

    @Test
    fun `loop detection returns last response without infinite loop`() {
        // a -> b -> a   → URI set already contains a → return current redirect to a.
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://a.example.com/y") }
                .enqueue { status(302).header("Location", "https://a.example.com/x") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://a.example.com/x"))
        assertEquals(302, response.status.code)
        // Two upstream calls: original + first hop. The second redirect's `Location`
        // re-points at the seed URI, so we bail out and return the loop-causing response.
        assertEquals(2, fake.callCount)
    }

    // ----------------- Resource lifecycle on loop detection -----------------

    @Test
    fun `loop detection returns response with body still open`() {
        // a → b → a: the redirect chain visits /x → /y → /x.
        //   - The first response (302→/y) is legitimately closed before reissue (correct behavior).
        //   - The second response (302→/x) triggers loop detection and must be RETURNED unclosed.
        //     The caller owns close-responsibility, matching every other `return current` path.
        //
        // We verify by tracking which response bodies were closed: the second-issued response
        // (the loop-detected one) must NOT have been closed when returned.
        val secondResponseClosed = java.util.concurrent.atomic.AtomicBoolean(false)
        val client = LoopDetectionBodyTrackingClient(secondResponseClosed)
        val pipeline =
            HttpPipelineBuilder(client)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://a.example.com/x"))
        assertEquals(302, response.status.code)
        // The loop-detected response (second response) must NOT have been closed by the step.
        assertFalse(
            secondResponseClosed.get(),
            "loop-detected response body must NOT be closed before returning",
        )
    }

    @Test
    fun `exception from recreateRedirectRequest closes current response before propagating`() {
        // Force an IllegalStateException via a 307 redirect with a non-replayable body AND
        // allowedMethods that permit POST — recreateRedirectRequest throws before returning.
        val closedCount = java.util.concurrent.atomic.AtomicInteger(0)
        val client = ThrowOnRecreateTrackingClient(closedCount)
        val pipeline =
            HttpPipelineBuilder(client)
                .append(
                    DefaultRedirectStep(
                        HttpRedirectOptions(
                            allowedMethods = java.util.EnumSet.allOf(Method::class.java),
                        ),
                    ),
                )
                .build()

        val nonReplayable =
            object : RequestBody() {
                override fun mediaType() = MediaType.parse("text/plain")

                override fun contentLength(): Long = 5

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                    sink.write("hello".toByteArray(Charsets.UTF_8))
                }
            }

        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/v1")
                .body(nonReplayable)
                .build()

        assertFailsWith<IllegalStateException> {
            pipeline.send(request)
        }
        assertTrue(
            closedCount.get() >= 1,
            "response must be closed when recreateRedirectRequest throws; closed=${closedCount.get()}",
        )
    }

    // ----------------- Max attempts -----------------

    @Test
    fun `max hops returns the last redirect response without throwing`() {
        // maxHops = 2 + 3 redirects in a row → after 2 redirect hops, return the 3rd.
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "https://api.example.com/2") }
                .enqueue { status(301).header("Location", "https://api.example.com/3") }
                .enqueue { status(301).header("Location", "https://api.example.com/4") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(maxHops = 2)))
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/1"))
        // After two redirect hops we hit maxHops; the returned response is the third
        // (last) 301 — the redirect itself, not its target.
        assertEquals(301, response.status.code)
        assertEquals("https://api.example.com/4", response.headers.get(HttpHeaderName.LOCATION))
        assertEquals(3, fake.callCount)
    }

    @Test
    fun `maxHops zero disables redirect following entirely`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "https://api.example.com/v2") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(maxHops = 0)))
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1"))
        assertEquals(301, response.status.code)
        assertEquals(1, fake.callCount)
    }

    // ----------------- Location header edge cases -----------------

    @Test
    fun `missing Location header returns the redirect response unchanged`() {
        val fake = FakeHttpClient().enqueue { status(301) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/x"))
        assertEquals(301, response.status.code)
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `empty Location header returns the current response`() {
        val fake = FakeHttpClient().enqueue { status(302).header("Location", "") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/x"))
        assertEquals(302, response.status.code)
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `relative Location URL is resolved against current request URI`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "/v2/x") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1/x"))
        assertEquals(200, response.status.code)
        assertEquals("https://api.example.com/v2/x", fake.requests[1].url.toString())
    }

    @Test
    fun `malformed Location URL returns current response without redirecting`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "::not a url::") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/x"))
        assertEquals(302, response.status.code)
        assertEquals(1, fake.callCount)
    }

    // ----------------- 303 (See Other) handling -----------------

    @Test
    fun `303 with follow303 false does not follow`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(303).header("Location", "https://api.example.com/done") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep()) // follow303 = false by default
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/submit"))
        assertEquals(303, response.status.code)
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `303 with follow303 true re-issues as GET and drops body`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(303).header("Location", "https://api.example.com/done") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(follow303 = true)))
                .build()

        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/submit")
                .addHeader("Content-Type", "application/json")
                .addHeader("Content-Length", "11")
                .body(RequestBody.create("{\"x\":\"y\"}".toByteArray()))
                .build()

        val response = pipeline.send(request)
        assertEquals(200, response.status.code)

        val reissued = fake.requests[1]
        assertEquals(Method.GET, reissued.method)
        assertNull(reissued.body)
        assertNull(reissued.headers.get("Content-Type"))
        assertNull(reissued.headers.get("Content-Length"))
    }

    // ----------------- Custom predicate -----------------

    @Test
    fun `custom shouldRedirect predicate overrides the default`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "https://api.example.com/v2") }
        // Custom predicate refuses every redirect → the default's "follow on 301/GET" doesn't fire.
        val opts = HttpRedirectOptions(shouldRedirect = { false })
        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(opts))
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1"))
        assertEquals(301, response.status.code)
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `custom shouldRedirect predicate receives accurate condition`() {
        val seenConditions = mutableListOf<HttpRedirectCondition>()
        val opts =
            HttpRedirectOptions(
                shouldRedirect = { c ->
                    seenConditions.add(c)
                    true // delegate to the default behavior of recreating the request
                },
                allowedMethods = EnumSet.of(Method.GET),
            )
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "https://api.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(opts))
                .build()

        pipeline.send(getRequest("https://api.example.com/v1"))

        assertEquals(1, seenConditions.size)
        val cond = seenConditions[0]
        assertEquals(0, cond.tryCount)
        assertTrue(cond.redirectedUris.contains("https://api.example.com/v1"))
    }

    // ----------------- No redirect path -----------------

    @Test
    fun `200 response returns immediately without consulting predicate`() {
        var predicateCalls = 0
        val opts =
            HttpRedirectOptions(shouldRedirect = {
                predicateCalls++
                true
            })
        val fake = FakeHttpClient().enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(opts))
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/x"))
        assertEquals(200, response.status.code)
        assertEquals(0, predicateCalls, "predicate must not be consulted on non-redirect status")
    }

    // ----------------- Location parse failures: alternate exception paths -----------------

    @Test
    fun `Location header with invalid characters triggers IllegalArgumentException path`() {
        // A space in the path is illegal for URIs. `URI.resolve(String)` parses the Location with
        // `URI.create`, which wraps the URISyntaxException in an IllegalArgumentException, so the
        // step's IllegalArgumentException catch fires. It logs at warning and returns the current
        // response.
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://api.example.com/with space") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1"))
        // The malformed Location triggers the catch path; we return the 302 unchanged.
        assertEquals(302, response.status.code)
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `unresolvable relative Location is logged at WARN with its query dropped`() {
        val record = malformedLocationRecord("https://api.example.com/v1", "/a b?api_key=SECRET")

        assertEquals(Level.WARN, record.level)
        assertEquals("/a b?***", record.field("location.raw"))
        assertEquals("IllegalArgumentException", record.field("error.type"))
    }

    @Test
    fun `unresolvable absolute Location is logged with its fragment token redacted`() {
        val record =
            malformedLocationRecord(
                "https://api.example.com/v1",
                "https://api.example.com/with space#access_token=SECRET",
            )

        assertEquals("https://api.example.com/with space#access_token=***", record.field("location.raw"))
        assertEquals("IllegalArgumentException", record.field("error.type"))
    }

    @Test
    fun `unresolvable Location the redactor parses is logged with its userinfo redacted`() {
        val record =
            malformedLocationRecord("https://api.example.com/v1", "https://user:SECRET@api.example.com/with space")

        assertEquals("https://***:***@api.example.com/with space", record.field("location.raw"))
        assertEquals("IllegalArgumentException", record.field("error.type"))
    }

    @Test
    fun `unresolvable Location the redactor cannot parse is logged with its userinfo`() {
        // A known leak (#230), pinned so that fixing it fails here and the comment at
        // logMalformedLocation changes with it: of a value java.net.URL cannot parse, the redactor
        // keeps whatever precedes the first `?` or `#`, userinfo included.
        val record =
            malformedLocationRecord("https://api.example.com/v1", "//user:SECRET@h.example/a b?api_key=SECRET")

        assertEquals("//user:SECRET@h.example/a b?***", record.field("location.raw"))
        assertEquals("IllegalArgumentException", record.field("error.type"))
    }

    @Test
    fun `unresolvable Location the redactor parses keeps allow-listed query values in the log`() {
        val record =
            malformedLocationRecord(
                "https://api.example.com/v1",
                "https://api.example.com/with space?api-version=2024-01-01&api_key=SECRET",
            )

        assertEquals(
            "https://api.example.com/with space?api-version=2024-01-01&api_key=***",
            record.field("location.raw"),
        )
    }

    @Test
    fun `Location with an unknown scheme is logged with its query dropped`() {
        val record =
            malformedLocationRecord("https://api.example.com/v1", "fake-scheme://api.example.com/path?api_key=SECRET")

        assertEquals("fake-scheme://api.example.com/path?***", record.field("location.raw"))
        assertEquals("MalformedURLException", record.field("error.type"))
    }

    @Test
    fun `Location is logged redacted when the request URL itself fails URI parsing`() {
        // Request.url accepts what java.net.URL accepts, a space included, which java.net.URI
        // refuses, so a well-formed Location fails on its base and takes the URISyntaxException path.
        val record = malformedLocationRecord("https://api.example.com/v 1", "/next?api_key=SECRET")

        assertEquals("/next?***", record.field("location.raw"))
        assertEquals("URISyntaxException", record.field("error.type"))
    }

    @Test
    fun `303 with follow303 preserves non-content non-auth headers verbatim`() {
        // Drives the branch in stripContentAndAuthHeaders where a header does NOT start with
        // "content-" — the loop must traverse all headers but only flag the content-* ones.
        // Includes a custom X-Trace-Id header that must survive the strip pass.
        val fake =
            FakeHttpClient()
                .enqueue { status(303).header("Location", "https://api.example.com/done") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(follow303 = true)))
                .build()

        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/submit")
                .addHeader("Content-Type", "application/json")
                .addHeader("X-Trace-Id", "trace-abc")
                .addHeader("Accept", "application/json")
                .body(RequestBody.create("{}".toByteArray()))
                .build()

        pipeline.send(request)

        val reissued = fake.requests[1]
        assertNull(reissued.headers.get("Content-Type"), "Content-Type must be stripped")
        // Non-content, non-auth headers must survive the strip.
        assertEquals("trace-abc", reissued.headers.get("X-Trace-Id"))
        assertEquals("application/json", reissued.headers.get("Accept"))
    }

    @Test
    fun `Location header with unsupported scheme triggers MalformedURLException path`() {
        // A scheme like "fake-scheme" parses as a valid URI but URI.toURL() throws
        // MalformedURLException ("unknown protocol"). The step's third catch block fires.
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "weirdscheme://api.example.com/path") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1"))
        assertEquals(302, response.status.code)
        assertEquals(1, fake.callCount)
    }

    // ----------------- 307/308 with non-replayable body -----------------

    @Test
    fun `307 with non-replayable body throws IllegalStateException`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(307).header("Location", "https://api.example.com/v2") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(
                    DefaultRedirectStep(
                        HttpRedirectOptions(allowedMethods = EnumSet.allOf(Method::class.java)),
                    ),
                )
                .build()

        // Single-use body: a BufferedSource-backed body has isReplayable() = false by default.
        val nonReplayable =
            object : RequestBody() {
                override fun mediaType() = MediaType.parse("text/plain")

                override fun contentLength(): Long = 5

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                    sink.write("hello".toByteArray(Charsets.UTF_8))
                }
            }

        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/v1")
                .body(nonReplayable)
                .build()

        val ex =
            assertFailsWith<IllegalStateException> {
                pipeline.send(request)
            }
        assertTrue(
            ex.message?.contains("replayable") == true,
            "expected 'replayable' in message but was: ${ex.message}",
        )
    }

    // ----------------- 301/302 method-preserving body replay check (R-4) -----------------

    @Test
    fun `301 POST with non-replayable body throws IllegalStateException when POST is allowed`() {
        // R-4: when a caller widens allowedMethods to include POST, a 301/302 preserves the
        // method AND body — so the same replayability check the 307/308 path enforces must
        // apply, producing a clean IllegalStateException rather than a corrupt re-send.
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "https://api.example.com/v2") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(
                    DefaultRedirectStep(
                        HttpRedirectOptions(allowedMethods = EnumSet.allOf(Method::class.java)),
                    ),
                )
                .build()

        val nonReplayable =
            object : RequestBody() {
                override fun mediaType() = MediaType.parse("text/plain")

                override fun contentLength(): Long = 5

                override fun isReplayable(): Boolean = false

                override fun writeTo(sink: org.dexpace.sdk.core.io.BufferedSink) {
                    sink.write("hello".toByteArray(Charsets.UTF_8))
                }
            }

        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/v1")
                .body(nonReplayable)
                .build()

        val ex =
            assertFailsWith<IllegalStateException> {
                pipeline.send(request)
            }
        assertTrue(
            ex.message?.contains("replayable") == true,
            "expected 'replayable' in message but was: ${ex.message}",
        )
        // The redirect was never followed — only the original call happened.
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `302 PUT with replayable body is followed when PUT is allowed`() {
        // Counterpart to the throwing case: a replayable body on a method-preserving 302
        // follows cleanly with the body re-sent.
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://api.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(
                    DefaultRedirectStep(
                        HttpRedirectOptions(allowedMethods = EnumSet.allOf(Method::class.java)),
                    ),
                )
                .build()

        val body = RequestBody.create("doc".toByteArray(Charsets.UTF_8))
        val request =
            Request.builder()
                .method(Method.PUT)
                .url("https://api.example.com/v1")
                .body(body)
                .build()

        val response = pipeline.send(request)
        assertEquals(200, response.status.code)
        assertEquals(Method.PUT, fake.requests[1].method)
        assertNotNull(fake.requests[1].body)
    }

    // ----------------- Defensive copy of allowedMethods (I-4) -----------------

    @Test
    fun `allowedMethods is a defensive copy decoupled from the caller's EnumSet`() {
        val mutable = EnumSet.of(Method.GET, Method.HEAD)
        val options = HttpRedirectOptions(allowedMethods = mutable)

        // Mutating the caller's set after construction must not change the stored policy.
        mutable.add(Method.POST)
        assertFalse(options.allowedMethods.contains(Method.POST), "stored set must be decoupled from caller's set")
    }

    // ----------------- Integration: full pipeline -----------------

    @Test
    fun `full pipeline integration with append and build follows redirect end-to-end`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", "https://api.example.com/v2") }
                .enqueue { status(200).body("done", MediaType.parse("text/plain")) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1"))
        assertEquals(200, response.status.code)
        assertNotNull(response.body)
        response.close()
    }

    // ----------------- Closes prior redirect response -----------------

    @Test
    fun `prior response is closed before reissuing`() {
        val closed = java.util.concurrent.atomic.AtomicInteger(0)
        val tracking = TrackingCloseClient(closed)
        val pipeline =
            HttpPipelineBuilder(tracking)
                .append(DefaultRedirectStep())
                .build()

        pipeline.send(getRequest("https://api.example.com/v1"))

        // At least the first response should have been closed.
        assertTrue(closed.get() >= 1, "expected the redirect response to be closed before reissue")
    }

    // ----------------- Userinfo handling -----------------

    @Test
    fun `userinfo in Location is stripped before reissue`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://user:pass@api.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        pipeline.send(getRequest("https://api.example.com/v1"))

        val reissued = fake.requests[1]
        assertNull(reissued.url.userInfo, "userinfo must be stripped before reissue")
        assertEquals("api.example.com", reissued.url.host)
    }

    @Test
    fun `stripping userinfo preserves percent-encoding in path and query`() {
        // Clearing the userinfo must not re-encode the Location. A path segment carrying
        // %2F and a query value carrying %26 must survive verbatim — rebuilding via URI's
        // decoded multi-arg constructor would turn %2F into '/' and %26 into '&', silently
        // changing the path/query structure of the reissued request.
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "https://user:pass@api.example.com/a%2Fb?x=%26") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        pipeline.send(getRequest("https://api.example.com/v1"))

        val reissued = fake.requests[1]
        assertNull(reissued.url.userInfo, "userinfo must be stripped")
        val target = reissued.url.toString()
        assertTrue(target.contains("/a%2Fb"), "encoded path segment %2F must be preserved: $target")
        assertTrue(target.contains("x=%26"), "encoded query value %26 must be preserved: $target")
    }

    @Test
    fun `stripping userinfo preserves an IPv6 literal host with brackets, port, path, and query`() {
        // An IPv6 literal authority carries its host inside square brackets in the URI
        // (URI.getHost() returns "[2001:db8::1]"), and the userinfo-stripping rebuild appends
        // that bracketed host verbatim. Clearing the userinfo must leave the IPv6 host, its
        // port, the path, and the query byte-exact — the brackets in particular must survive.
        val fake =
            FakeHttpClient()
                .enqueue {
                    status(302).header(
                        "Location",
                        "https://user:pass@[2001:db8::1]:8443/v2/resource?q=1",
                    )
                }.enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1"))

        // Pin that the redirect was actually followed exactly once, so a regression that skips
        // the reissue fails on these assertions rather than an IndexOutOfBoundsException below.
        assertEquals(200, response.status.code)
        assertEquals(2, fake.callCount)

        val reissued = fake.requests[1]
        assertNull(reissued.url.userInfo, "userinfo must be stripped from an IPv6 Location")
        // The bracketed IPv6 literal host and port are preserved exactly.
        assertEquals("[2001:db8::1]", reissued.url.host, "IPv6 literal host (with brackets) must be preserved")
        assertEquals(8443, reissued.url.port, "port must be preserved")
        assertEquals("/v2/resource", reissued.url.path, "path must be preserved")
        assertEquals("q=1", reissued.url.query, "query must be preserved")
        // The reissued target is byte-exact apart from the dropped userinfo.
        assertEquals("https://[2001:db8::1]:8443/v2/resource?q=1", reissued.url.toString())
    }

    @Test
    fun `IPv6 literal host without userinfo passes through with brackets preserved`() {
        // The early-return branch (no userinfo to strip) hands the resolved IPv6 URI through
        // unchanged via toURL(); confirm the bracketed host, port, path, and query survive on
        // that non-rebuilding path too.
        val fake =
            FakeHttpClient()
                .enqueue {
                    status(302).header(
                        "Location",
                        "https://[2001:db8::1]:8443/v2/resource?q=1",
                    )
                }.enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1"))

        assertEquals(200, response.status.code)
        assertEquals(2, fake.callCount)

        val reissued = fake.requests[1]
        assertNull(reissued.url.userInfo, "no userinfo was present")
        assertEquals("[2001:db8::1]", reissued.url.host, "IPv6 literal host (with brackets) must be preserved")
        assertEquals(8443, reissued.url.port, "port must be preserved")
        assertEquals("/v2/resource", reissued.url.path, "path must be preserved")
        assertEquals("q=1", reissued.url.query, "query must be preserved")
        assertEquals("https://[2001:db8::1]:8443/v2/resource?q=1", reissued.url.toString())
    }

    // ----------------- Other non-3xx status codes don't trigger redirect -----------------

    @Test
    fun `404 status does not trigger redirect`() {
        val fake = FakeHttpClient().enqueue { status(404).header("Location", "https://api.example.com/v2") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/x"))
        assertEquals(404, response.status.code)
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `300 multiple-choices is not auto-followed`() {
        val fake = FakeHttpClient().enqueue { status(300).header("Location", "https://api.example.com/v2") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/x"))
        assertEquals(300, response.status.code)
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `304 not-modified is not auto-followed`() {
        val fake = FakeHttpClient().enqueue { status(304).header("Location", "https://api.example.com/v2") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep())
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/x"))
        assertEquals(304, response.status.code)
        assertEquals(1, fake.callCount)
    }

    // ----------------- Scheme downgrade policy -----------------

    @Test
    fun `HTTPS to HTTP downgrade throws IllegalStateException by default`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "http://api.example.com/insecure") }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep()) // allowSchemeDowngrade = false by default
                .build()

        val ex =
            assertFailsWith<IllegalStateException> {
                pipeline.send(getRequest("https://api.example.com/secure"))
            }
        assertTrue(
            ex.message?.contains("scheme downgrade") == true,
            "message must explain the rejection: ${ex.message}",
        )
        // Only the original call should have happened; the redirect target was rejected.
        assertEquals(1, fake.callCount)
    }

    @Test
    fun `HTTPS to HTTP downgrade is followed when allowSchemeDowngrade is true`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "http://api.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(allowSchemeDowngrade = true)))
                .build()

        val response = pipeline.send(getRequest("https://api.example.com/v1"))
        assertEquals(200, response.status.code)
        assertEquals(2, fake.callCount)
        assertEquals("http", fake.requests[1].url.protocol)
    }

    @Test
    fun `HTTP to HTTP redirect is unaffected by scheme downgrade policy`() {
        // Both legs are HTTP — no downgrade, no policy check.
        val fake =
            FakeHttpClient()
                .enqueue { status(302).header("Location", "http://api.example.com/v2") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep()) // allowSchemeDowngrade defaults to false
                .build()

        val response = pipeline.send(getRequest("http://api.example.com/v1"))
        assertEquals(200, response.status.code)
    }

    // ----------------- Mixed-case content-* headers stripped on 303 -----------------

    @Test
    fun `303 with follow303 strips mixed-case Content-Type and Content-Length`() {
        val fake =
            FakeHttpClient()
                .enqueue { status(303).header("Location", "https://api.example.com/done") }
                .enqueue { status(200) }

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(follow303 = true)))
                .build()

        // Build the request with EXPLICITLY mixed-case header names — this exercises the
        // case-insensitive content-* prefix check in stripContentAndAuthHeaders.
        val request =
            Request.builder()
                .method(Method.POST)
                .url("https://api.example.com/submit")
                .addHeader("Content-Type", "application/json")
                .addHeader("CONTENT-LENGTH", "11")
                .addHeader("Content-Encoding", "gzip")
                .body(RequestBody.create("{\"x\":\"y\"}".toByteArray()))
                .build()

        pipeline.send(request)
        val reissued = fake.requests[1]
        assertNull(reissued.headers.get("Content-Type"), "Content-Type must be stripped")
        assertNull(reissued.headers.get("Content-Length"), "Content-Length must be stripped")
        assertNull(reissued.headers.get("Content-Encoding"), "Content-Encoding must be stripped")
    }

    // ----------------- Diagnostic field coverage -----------------

    @Test
    fun `redirect hop computes from and target URLs correctly for redirect_from_url and redirect_target_url fields`() {
        val fromUrl = "https://api.example.com/v1"
        val targetUrl = "https://api.example.com/v2"

        val fake =
            FakeHttpClient()
                .enqueue { status(301).header("Location", targetUrl) }
                .enqueue { status(200) }

        val fakeSlf4j = FakeSlf4jLogger("test.redirect")
        val clientLogger = ClientLogger.forTesting(fakeSlf4j)

        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(), clientLogger))
                .build()

        pipeline.send(getRequest(fromUrl))

        val redirectRecord =
            fakeSlf4j.records.first { rec ->
                rec.keyValues.any { it.key == "event" && it.value == "http.redirect" }
            }
        val kv = redirectRecord.keyValues.associate { it.key to it.value }

        val expectedFromUrl = UrlRedactor.redact(java.net.URL(fromUrl))
        val expectedTargetUrl = UrlRedactor.redact(java.net.URL(targetUrl))

        assertEquals(expectedFromUrl, kv["redirect.from_url"])
        assertEquals(expectedTargetUrl, kv["redirect.target_url"])
    }

    // ----------------- Helpers -----------------

    private fun getRequest(url: String): Request =
        Request.builder()
            .method(Method.GET)
            .url(url)
            .build()

    /**
     * Sends a GET for [requestUrl] that the fake answers with a 302 to [location], checks the 302
     * comes back unfollowed, and returns the one `http.redirect.malformed_location` record logged.
     */
    private fun malformedLocationRecord(
        requestUrl: String,
        location: String,
    ): FakeSlf4jLogger.Recorded {
        val fake = FakeHttpClient().enqueue { status(302).header("Location", location) }
        val fakeSlf4j = FakeSlf4jLogger("test.redirect.malformed")
        val pipeline =
            HttpPipelineBuilder(fake)
                .append(DefaultRedirectStep(HttpRedirectOptions(), ClientLogger.forTesting(fakeSlf4j)))
                .build()

        assertEquals(302, pipeline.send(getRequest(requestUrl)).status.code)
        assertEquals(1, fake.callCount)
        return fakeSlf4j.records.single { rec ->
            rec.keyValues.any { it.key == "event" && it.value == "http.redirect.malformed_location" }
        }
    }

    private fun FakeSlf4jLogger.Recorded.field(key: String): Any? = keyValues.single { it.key == key }.value

    /**
     * Wraps [FakeHttpClient]'s behavior with a counter so we can confirm
     * [Response.close] is called before reissue. Each response's body is replaced
     * with a tracking [org.dexpace.sdk.core.http.response.ResponseBody].
     */
    private class TrackingCloseClient(
        private val closedCounter: java.util.concurrent.atomic.AtomicInteger,
    ) : HttpClient {
        private var calls = 0

        override fun execute(request: Request): Response {
            calls++
            val body = TrackingResponseBody(closedCounter)
            // First call: return a 302; second call: return a 200.
            val statusCode = if (calls == 1) 302 else 200
            val headersBuilder = org.dexpace.sdk.core.http.common.Headers.Builder()
            if (calls == 1) headersBuilder.add("Location", "https://api.example.com/v2")
            return Response.builder()
                .request(request)
                .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                .status(org.dexpace.sdk.core.http.response.Status.fromCode(statusCode))
                .headers(headersBuilder.build())
                .body(body)
                .build()
        }
    }

    private class TrackingResponseBody(
        private val closedCounter: java.util.concurrent.atomic.AtomicInteger,
    ) : org.dexpace.sdk.core.http.response.ResponseBody() {
        override fun mediaType(): MediaType? = null

        override fun contentLength(): Long = 0

        override fun source(): org.dexpace.sdk.core.io.BufferedSource =
            fail("not expected to read this body in close-tracking test")

        override fun close() {
            closedCounter.incrementAndGet()
        }
    }

    /**
     * Returns a 307 redirect on the first call; subsequent calls return 200. The close counter
     * is incremented whenever the step closes the redirect response.  The request carries a
     * non-replayable body so `recreateRedirectRequest` throws [IllegalStateException].
     */
    private class ThrowOnRecreateTrackingClient(
        private val closedCounter: java.util.concurrent.atomic.AtomicInteger,
    ) : HttpClient {
        private var calls = 0

        override fun execute(request: Request): Response {
            calls++
            val headersBuilder = org.dexpace.sdk.core.http.common.Headers.Builder()
            headersBuilder.add("Location", "https://api.example.com/v2")
            val statusCode = if (calls == 1) 307 else 200
            return Response.builder()
                .request(request)
                .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                .status(org.dexpace.sdk.core.http.response.Status.fromCode(statusCode))
                .headers(headersBuilder.build())
                .body(CloseCountingBody(closedCounter))
                .build()
        }
    }

    private class CloseCountingBody(
        private val closedCounter: java.util.concurrent.atomic.AtomicInteger,
    ) : org.dexpace.sdk.core.http.response.ResponseBody() {
        override fun mediaType(): MediaType? = null

        override fun contentLength(): Long = 0

        override fun source(): org.dexpace.sdk.core.io.BufferedSource =
            fail("not expected to read this body in close-counting test")

        override fun close() {
            closedCounter.incrementAndGet()
        }
    }

    /**
     * Returns redirect responses where only the SECOND response body tracks its close call.
     * Call 1 → 302 pointing to /y (body not tracked).
     * Call 2 → 302 pointing back to /x (body tracks close via [secondResponseClosed]).
     * This lets us verify that the loop-detected response is returned unclosed, without
     * conflating it with the legitimate close of the first redirect response.
     */
    private class LoopDetectionBodyTrackingClient(
        private val secondResponseClosed: java.util.concurrent.atomic.AtomicBoolean,
    ) : HttpClient {
        private var calls = 0

        override fun execute(request: Request): Response {
            calls++
            val headersBuilder = org.dexpace.sdk.core.http.common.Headers.Builder()
            val location = if (calls == 1) "https://a.example.com/y" else "https://a.example.com/x"
            headersBuilder.add("Location", location)
            val body: org.dexpace.sdk.core.http.response.ResponseBody =
                if (calls == 2) {
                    object : org.dexpace.sdk.core.http.response.ResponseBody() {
                        override fun mediaType(): MediaType? = null

                        override fun contentLength(): Long = 0

                        override fun source(): org.dexpace.sdk.core.io.BufferedSource =
                            fail("not expected to read this body in loop-detect test")

                        override fun close() {
                            secondResponseClosed.set(true)
                        }
                    }
                } else {
                    object : org.dexpace.sdk.core.http.response.ResponseBody() {
                        override fun mediaType(): MediaType? = null

                        override fun contentLength(): Long = 0

                        override fun source(): org.dexpace.sdk.core.io.BufferedSource =
                            fail("not expected to read this body")

                        override fun close() { /* first response close is OK */ }
                    }
                }
            return Response.builder()
                .request(request)
                .protocol(org.dexpace.sdk.core.http.common.Protocol.HTTP_1_1)
                .status(org.dexpace.sdk.core.http.response.Status.fromCode(302))
                .headers(headersBuilder.build())
                .body(body)
                .build()
        }
    }
}
