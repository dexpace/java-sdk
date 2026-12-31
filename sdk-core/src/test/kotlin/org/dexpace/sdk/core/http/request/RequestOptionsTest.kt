/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.auth.HttpBasicAuthenticator
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.pagination.AsyncPaginator
import org.dexpace.sdk.core.pagination.ItemsExtractor
import org.dexpace.sdk.core.pagination.LinkHeaderPaginationStrategy
import org.dexpace.sdk.core.pagination.Paginator
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RequestOptionsTest {
    private val markerKey = AttributeKey.of("test.marker", String::class.java)
    private val direct = Executor { it.run() }

    private fun okResponse(
        req: Request,
        text: String? = null,
        headers: Headers = Headers.EMPTY,
    ): Response =
        Response.builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .headers(headers)
            .apply {
                if (text != null) body(CloseCountingResponseBody.ofText(text))
            }
            .build()

    private fun unavailableResponse(req: Request): Response =
        Response.builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.SERVICE_UNAVAILABLE)
            .build()

    private fun opts(
        opName: String? = null,
        maxRetries: Int? = null,
        marker: String? = null,
        security: SecurityRequirement? = null,
    ): RequestOptions =
        RequestOptions.builder()
            .apply {
                if (opName != null) operationName(opName)
                if (maxRetries != null) maxRetries(maxRetries)
                if (marker != null) attribute(markerKey, marker)
                if (security != null) security(security)
            }
            .build()

    @Test
    fun `EMPTY carries no overrides`() {
        val empty = RequestOptions.EMPTY
        val key = AttributeKey.of("k", String::class.java)
        assertNull(empty.timeout)
        assertNull(empty.attemptTimeout)
        assertNull(empty.maxRetries)
        assertNull(empty.security)
        assertNull(empty.operationName)
        assertNull(empty.attribute(key))
    }

    @Test
    fun `builder sets every field`() {
        val key = AttributeKey.of("region", String::class.java)
        val security = SecurityRequirement.of("oauth", "read")
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(5))
                .attemptTimeout(Duration.ofSeconds(2))
                .maxRetries(0)
                .security(security)
                .operationName("orders.create")
                .attribute(key, "us-east-1")
                .build()

        assertEquals(Duration.ofSeconds(5), options.timeout)
        assertEquals(Duration.ofSeconds(2), options.attemptTimeout)
        assertEquals(0, options.maxRetries)
        assertEquals(security, options.security)
        assertEquals("orders.create", options.operationName)
        assertEquals("us-east-1", options.attribute(key))
    }

    @Test
    fun `timeout and attemptTimeout reject zero and negative durations and accept maximal values`() {
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().timeout(Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().timeout(Duration.ofMillis(-1)) }
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().attemptTimeout(Duration.ZERO) }
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().attemptTimeout(Duration.ofNanos(-1)) }

        val maxDuration = Duration.ofSeconds(Long.MAX_VALUE, 999_999_999L)
        val options =
            RequestOptions.builder()
                .timeout(maxDuration)
                .attemptTimeout(Duration.ofNanos(1))
                .maxRetries(Int.MAX_VALUE)
                .build()
        assertEquals(maxDuration, options.timeout)
        assertEquals(Duration.ofNanos(1), options.attemptTimeout)
        assertEquals(Int.MAX_VALUE, options.maxRetries)
    }

    @Test
    fun `maxRetries rejects negative values and accepts zero`() {
        assertFailsWith<IllegalArgumentException> { RequestOptions.builder().maxRetries(-1) }
        assertEquals(0, RequestOptions.builder().maxRetries(0).build().maxRetries)
    }

    @Test
    fun `null clears previously set scalar fields`() {
        val options =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(3))
                .attemptTimeout(Duration.ofSeconds(1))
                .maxRetries(2)
                .security(SecurityRequirement.ANONYMOUS)
                .operationName("op")
                .timeout(null)
                .attemptTimeout(null)
                .maxRetries(null)
                .security(null)
                .operationName(null)
                .build()

        assertNull(options.timeout)
        assertNull(options.attemptTimeout)
        assertNull(options.maxRetries)
        assertNull(options.security)
        assertNull(options.operationName)
    }

    @Test
    fun `attribute keys compare by identity even with identical names`() {
        val keyA = AttributeKey.of("trace", String::class.java)
        val keyB = AttributeKey.of("trace", String::class.java)
        assertNotEquals(keyA, keyB)
        assertEquals("trace", keyA.name)
        assertEquals(String::class.java, keyA.type)
        assertTrue(keyA.toString().contains("trace"))

        val options =
            RequestOptions.builder()
                .attribute(keyA, "from-a")
                .attribute(keyB, "from-b")
                .build()

        assertEquals("from-a", options.attribute(keyA))
        assertEquals("from-b", options.attribute(keyB))
    }

    @Test
    fun `AttributeKey rejects blank name`() {
        assertFailsWith<IllegalArgumentException> { AttributeKey.of("", String::class.java) }
        assertFailsWith<IllegalArgumentException> { AttributeKey.of("   ", String::class.java) }
    }

    @Test
    fun `per-field merge keeps unset fields from defaults and merges attributes per key`() {
        val keyA = AttributeKey.of("a", String::class.java)
        val keyB = AttributeKey.of("b", Int::class.javaObjectType)
        val keyC = AttributeKey.of("c", String::class.java)
        val defaults =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(10))
                .attemptTimeout(Duration.ofSeconds(3))
                .maxRetries(5)
                .security(SecurityRequirement.of("apiKey"))
                .operationName("default.op")
                .attribute(keyA, "default-a")
                .attribute(keyB, 1)
                .trustAnchor(URL("https://ignored-default.example/"))
                .build()
        val callOptions =
            RequestOptions.builder()
                .maxRetries(0)
                .attribute(keyB, 2)
                .attribute(keyC, "call-c")
                .trustAnchor(URL("https://call-anchor.example/"))
                .build()

        val merged = defaults.merge(callOptions)

        assertEquals(Duration.ofSeconds(10), merged.timeout)
        assertEquals(Duration.ofSeconds(3), merged.attemptTimeout)
        assertEquals(0, merged.maxRetries)
        assertEquals(SecurityRequirement.of("apiKey"), merged.security)
        assertEquals("default.op", merged.operationName)
        assertEquals("default-a", merged.attribute(keyA))
        assertEquals(2, merged.attribute(keyB))
        assertEquals("call-c", merged.attribute(keyC))
        assertEquals(URL("https://call-anchor.example/"), merged.trustAnchor)
    }

    @Test
    fun `merge with EMPTY returns the non-empty side without allocating`() {
        val options = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
        assertSame(options, options.merge(RequestOptions.EMPTY))
        assertSame(options, RequestOptions.EMPTY.merge(options))
        assertSame(RequestOptions.EMPTY, RequestOptions.EMPTY.merge(RequestOptions.EMPTY))
        assertSame(RequestOptions.EMPTY, RequestOptions.builder().build())
    }

    @Test
    fun `built options snapshot is decoupled from later builder mutations`() {
        val key1 = AttributeKey.of("k1", String::class.java)
        val key2 = AttributeKey.of("k2", String::class.java)
        val builder = RequestOptions.builder().attribute(key1, "v1")
        val built = builder.build()

        builder.attribute(key2, "v2").timeout(Duration.ofSeconds(9))

        assertEquals("v1", built.attribute(key1))
        assertNull(built.attribute(key2))
        assertNull(built.timeout)
    }

    @Test
    fun `newBuilder round-trips all fields including trustAnchor`() {
        val key = AttributeKey.of("k", String::class.java)
        val anchor = URL("https://anchor.example/")
        val original =
            RequestOptions.builder()
                .timeout(Duration.ofMillis(750))
                .attemptTimeout(Duration.ofMillis(250))
                .maxRetries(4)
                .security(SecurityRequirement.of("bearer", "write"))
                .operationName("items.list")
                .attribute(key, "val")
                .trustAnchor(anchor)
                .build()

        val copy = original.newBuilder().build()

        assertEquals(original, copy)
        assertEquals(original.hashCode(), copy.hashCode())
        assertEquals(anchor, copy.trustAnchor)
        assertNotSame(original, copy)
    }

    @Test
    fun `equals and hashCode compare every public field`() {
        val key = AttributeKey.of("k", String::class.java)
        val base =
            RequestOptions.builder()
                .timeout(Duration.ofSeconds(2))
                .attemptTimeout(Duration.ofSeconds(1))
                .maxRetries(1)
                .security(SecurityRequirement.of("oauth"))
                .operationName("op1")
                .attribute(key, "v1")
                .build()

        assertEquals(base, base.newBuilder().build())
        assertEquals(base.hashCode(), base.newBuilder().build().hashCode())
        assertFalse(base == base.newBuilder().timeout(Duration.ofSeconds(3)).build())
        assertFalse(base == base.newBuilder().attemptTimeout(Duration.ofMillis(500)).build())
        assertFalse(base == base.newBuilder().maxRetries(2).build())
        assertFalse(base == base.newBuilder().security(SecurityRequirement.ANONYMOUS).build())
        assertFalse(base == base.newBuilder().operationName("op2").build())
        assertFalse(base == base.newBuilder().attribute(key, "v2").build())
        assertEquals(RequestOptions.EMPTY, RequestOptions.builder().build())
    }

    @Test
    fun `SecurityRequirement builds, combines with or, round-trips, and validates`() {
        assertEquals(listOf(emptyMap<String, List<String>>()), SecurityRequirement.ANONYMOUS.alternatives)

        val oauth = SecurityRequirement.of("oauth", "read", "write")
        val apiKey = SecurityRequirement.of("apiKey")
        val combined = oauth.or(apiKey).or(SecurityRequirement.ANONYMOUS)
        assertEquals(
            listOf(
                mapOf("oauth" to listOf("read", "write")),
                mapOf("apiKey" to emptyList()),
                emptyMap(),
            ),
            combined.alternatives,
        )

        val multi =
            SecurityRequirement.builder()
                .addAlternative(mapOf("apiKey" to emptyList(), "hmac" to listOf("sign")))
                .addAlternative(emptyMap())
                .build()
        val copy = multi.newBuilder().build()
        assertEquals(multi, copy)
        assertEquals(multi.hashCode(), copy.hashCode())
        assertTrue(multi.toString().contains("hmac"))

        assertFailsWith<IllegalArgumentException> { SecurityRequirement.of("  ") }
        assertFailsWith<IllegalArgumentException> {
            SecurityRequirement.builder().addAlternative(mapOf("" to emptyList()))
        }

        val callerScopes = mutableListOf("read")
        val callerAlt = mutableMapOf<String, List<String>>("oauth" to callerScopes)
        val built = SecurityRequirement.builder().addAlternative(callerAlt).build()
        callerScopes.add("admin")
        callerAlt["injected"] = listOf("all")
        assertEquals(listOf(mapOf("oauth" to listOf("read"))), built.alternatives)

        assertFailsWith<UnsupportedOperationException> {
            (built.alternatives as MutableList<Map<String, List<String>>>).add(emptyMap())
        }
        assertFailsWith<UnsupportedOperationException> {
            (built.alternatives[0] as MutableMap<String, List<String>>)["x"] = emptyList()
        }
        assertFailsWith<UnsupportedOperationException> {
            (built.alternatives[0]["oauth"] as MutableList<String>).add("write")
        }
    }

    // ---- Request.options: equality, toString, newBuilder, and precedence ----

    @Test
    fun `Request options do not affect equality, hashCode, or toString, and survive newBuilder`() {
        val reqOpts = opts(opName = "CreateOrder", maxRetries = 0, marker = "hidden-value")
        val plain = Request.get("https://api.example/orders")
        val carried =
            Request.builder()
                .url("https://api.example/orders")
                .get()
                .options(reqOpts)
                .build()

        assertSame(RequestOptions.EMPTY, plain.options)
        assertSame(reqOpts, carried.options)
        assertEquals(plain, carried)
        assertEquals(plain.hashCode(), carried.hashCode())
        assertFalse(carried.toString().contains("CreateOrder"), carried.toString())
        assertFalse(carried.toString().contains("hidden-value"), carried.toString())

        val rebuilt = carried.newBuilder().addHeader("X-Trace", "1").build()
        assertSame(reqOpts, rebuilt.options)
    }

    @Test
    fun `PUT with maxRetries 0 sends once against 503 across sync, async, derived defaults, and call options`() {
        for (asyncMode in listOf(false, true)) {
            val attempts = AtomicInteger(0)
            val observedCallOpts = CopyOnWriteArrayList<RequestOptions>()
            val transport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        attempts.incrementAndGet()
                        observedCallOpts.add(call.options)
                        return unavailableResponse(request)
                    }

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> = CompletableFuture.completedFuture(execute(request, call))
                }
            val pipeline =
                HttpPipeline.builder(transport)
                    .defaults(opts(opName = "DefaultPut", maxRetries = 2, marker = "from-default"))
                    .install(Retry.builder().maxRetries(2).baseDelay(Duration.ofMillis(1)).build())
                    .onRequest(Position.CALL) { req, _ ->
                        // Mutating Request.options inside a hook must not alter the active call.
                        req.newBuilder().options(opts(maxRetries = 5)).build()
                    }
                    .build()

            fun sendReq(
                p: HttpPipeline,
                r: Request,
                callOpts: RequestOptions = RequestOptions.EMPTY,
            ) {
                val resp =
                    if (asyncMode) {
                        p.sendAsync(r, callOpts, direct).get(5, TimeUnit.SECONDS)
                    } else {
                        p.send(r, callOpts)
                    }
                resp.close()
            }

            val put =
                Request.builder()
                    .url("https://api.example/orders/1")
                    .put(RequestBody.create("{}"))
                    .options(opts(opName = "PutOrder", maxRetries = 0))
                    .build()

            // 1) Request's maxRetries(0) beats pipeline default 2 even when another call option is passed.
            attempts.set(0)
            sendReq(pipeline, put, opts(marker = "from-call"))
            assertEquals(1, attempts.get(), "PUT with maxRetries(0) must send once (async=$asyncMode)")
            assertEquals("PutOrder", observedCallOpts.last().operationName)
            assertEquals("from-call", observedCallOpts.last().attribute(markerKey))

            // 2) newBuilder() preserves request.options.
            attempts.set(0)
            sendReq(pipeline, put.newBuilder().addHeader("X-Id", "42").build())
            assertEquals(1, attempts.get(), "newBuilder() must keep request.options (async=$asyncMode)")

            // 3) A derived pipeline's defaults still lose to request.options.
            attempts.set(0)
            val derived = pipeline.newBuilder().defaults(opts(maxRetries = 3)).build()
            sendReq(derived, put)
            assertEquals(1, attempts.get(), "derived pipeline default must lose to request.options (async=$asyncMode)")

            // 4) Call's own maxRetries(1) overrules request.options.maxRetries(0) -> 2 attempts.
            attempts.set(0)
            sendReq(pipeline, put, opts(maxRetries = 1))
            assertEquals(2, attempts.get(), "call option maxRetries(1) must beat request.options (async=$asyncMode)")
        }
    }

    // ---- All ways to send: asTransport (outer & inner), sendSubrequest, custom transport calling send ----

    @Test
    fun `maxRetries 0 is honored over and inside asTransport and through a custom transport calling send`() {
        for (nonBlocking in listOf(false, true)) {
            val attempts = AtomicInteger(0)
            val innerObserved = AtomicReference<RequestOptions?>()
            val leaf =
                if (nonBlocking) {
                    object : HttpTransport {
                        override fun execute(
                            request: Request,
                            call: Call,
                        ): Response {
                            attempts.incrementAndGet()
                            innerObserved.set(call.options)
                            return unavailableResponse(request)
                        }

                        override fun executeAsync(
                            request: Request,
                            call: Call,
                        ): CompletionStage<Response> = CompletableFuture.completedFuture(execute(request, call))
                    }
                } else {
                    HttpTransport { request, call ->
                        attempts.incrementAndGet()
                        innerObserved.set(call.options)
                        unavailableResponse(request)
                    }
                }

            val inner =
                HttpPipeline.builder(leaf)
                    .install(Retry.builder().maxRetries(2).baseDelay(Duration.ofMillis(1)).build())
                    .defaults(opts(opName = "InnerDefault", marker = "inner-default"))
                    .build()

            val outerAsTransport =
                HttpPipeline.builder(inner.asTransport())
                    .remove(Retry.ID)
                    .defaults(opts(opName = "OuterDefault", maxRetries = 5, marker = "outer-default"))
                    .build()

            fun executeOuter(
                sender: Sender,
                req: Request,
                callOpts: RequestOptions = RequestOptions.EMPTY,
            ) {
                val resp =
                    if (nonBlocking) {
                        sender.sendAsync(req, callOpts, direct).get(5, TimeUnit.SECONDS)
                    } else {
                        sender.send(req, callOpts)
                    }
                resp.close()
            }

            // Way 1: over a pipeline nested by asTransport(), maxRetries(0) on the request.
            attempts.set(0)
            val reqZero =
                Request.builder()
                    .url("https://api.example/nested")
                    .get()
                    .options(opts(opName = "NestedReq", maxRetries = 0))
                    .build()
            executeOuter(outerAsTransport, reqZero)
            assertEquals(1, attempts.get(), "asTransport outer must pass request maxRetries(0) (nb=$nonBlocking)")
            assertEquals("NestedReq", innerObserved.get()?.operationName)
            assertEquals("inner-default", innerObserved.get()?.attribute(markerKey), "outer defaults must not leak")

            // Way 2: over asTransport(), maxRetries(0) on the call (forwarded on effectiveRequest).
            attempts.set(0)
            executeOuter(outerAsTransport, Request.get("https://api.example/nested"), opts(maxRetries = 0))
            assertEquals(1, attempts.get(), "call maxRetries(0) must reach nested pipeline (nb=$nonBlocking)")

            // Way 2b: call's maxRetries(1) overrides request's maxRetries(0) inside nested pipeline -> 2 attempts.
            attempts.set(0)
            executeOuter(outerAsTransport, reqZero, opts(maxRetries = 1))
            assertEquals(
                2,
                attempts.get(),
                "call maxRetries(1) must override request 0 inside nested (nb=$nonBlocking)",
            )

            // Outer default maxRetries(5) does NOT leak into inner -> inner uses its own Retry(2) (3 attempts).
            attempts.set(0)
            executeOuter(outerAsTransport, Request.get("https://api.example/nested"))
            assertEquals(3, attempts.get(), "inner must keep its own Retry(2), not outer default 5 (nb=$nonBlocking)")

            // Way 3: directly inside a pipeline by asTransport() with Call.NONE.
            attempts.set(0)
            val directResp =
                if (nonBlocking) {
                    inner.asTransport().executeAsync(reqZero, Call.NONE)!!.toCompletableFuture()
                        .get(5, TimeUnit.SECONDS)
                } else {
                    inner.asTransport().execute(reqZero, Call.NONE)
                }
            directResp.close()
            assertEquals(1, attempts.get(), "asTransport(Call.NONE) must merge request options (nb=$nonBlocking)")

            // Way 4 & 5: custom transport that calls inner.send(req), with maxRetries(0) on request AND on call.
            val forwardingTransport = HttpTransport { req, _ -> inner.send(req) }
            val outerForwarding =
                HttpPipeline.builder(forwardingTransport)
                    .remove(Retry.ID)
                    .defaults(opts(maxRetries = 5))
                    .build()

            attempts.set(0)
            executeOuter(outerForwarding, reqZero)
            assertEquals(1, attempts.get(), "custom transport calling send must honor request maxRetries(0)")

            attempts.set(0)
            executeOuter(outerForwarding, Request.get("https://api.example/nested"), opts(maxRetries = 0))
            assertEquals(1, attempts.get(), "custom transport calling send must honor call maxRetries(0)")
        }
    }

    @Test
    fun `sendSubrequest and detachedSideSender merge request options in sync and async`() {
        val sideAttemptsByPath = LinkedHashMap<String, AtomicInteger>()
        val sideOptsByPath = LinkedHashMap<String, RequestOptions>()
        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response {
                    val path = request.url.path
                    sideAttemptsByPath.computeIfAbsent(path) { AtomicInteger(0) }.incrementAndGet()
                    sideOptsByPath[path] = call.options
                    return if (path.startsWith("/retry503")) unavailableResponse(request) else okResponse(request)
                }

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> = CompletableFuture.completedFuture(execute(request, call))
            }

        val sideSenderRef = AtomicReference<Sender>()
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Retry.builder().maxRetries(2).baseDelay(Duration.ofMillis(1)).build())
                .defaults(opts(opName = "MainDefault", maxRetries = 2, marker = "default"))
                .onRequest(Position.CALL) { req, call ->
                    sideSenderRef.set(call.detachedSideSender)
                    val subReq =
                        Request.builder()
                            .url("https://api.example/retry503-sub")
                            .get()
                            .options(opts(opName = "SubOp", maxRetries = 0, marker = "sub"))
                            .build()
                    call.sendSubrequest(subReq).close()
                    req
                }
                .build()

        pipeline.send(Request.get("https://api.example/main")).close()

        // Way 6: Call.sendSubrequest with maxRetries(0) sends once against 503.
        assertEquals(1, sideAttemptsByPath["/retry503-sub"]?.get(), "sendSubrequest must honor request maxRetries(0)")
        assertEquals("SubOp", sideOptsByPath["/retry503-sub"]?.operationName)
        assertEquals("sub", sideOptsByPath["/retry503-sub"]?.attribute(markerKey))

        // detachedSideSender sync & async.
        val sideSender = sideSenderRef.get()
        val syncSideReq =
            Request.builder()
                .url("https://api.example/retry503-side-sync")
                .get()
                .options(opts(opName = "SideSync", maxRetries = 0, marker = "side-req"))
                .build()
        sideSender.send(syncSideReq, opts(marker = "call-sync")).close()
        assertEquals(1, sideAttemptsByPath["/retry503-side-sync"]?.get())
        assertEquals("SideSync", sideOptsByPath["/retry503-side-sync"]?.operationName)
        assertEquals("call-sync", sideOptsByPath["/retry503-side-sync"]?.attribute(markerKey))

        val asyncSideReq =
            Request.builder()
                .url("https://api.example/retry503-side-async")
                .get()
                .options(opts(opName = "SideAsync", maxRetries = 0, marker = "side-req"))
                .build()
        sideSender.sendAsync(asyncSideReq, opts(marker = "call-async"), direct).get(5, TimeUnit.SECONDS).close()
        assertEquals(1, sideAttemptsByPath["/retry503-side-async"]?.get())
        assertEquals("SideAsync", sideOptsByPath["/retry503-side-async"]?.operationName)
        assertEquals("call-async", sideOptsByPath["/retry503-side-async"]?.attribute(markerKey))
    }

    @Test
    fun `FetchBoundSender merges request options during sync and async token fetches`() {
        for (useAsyncFetch in listOf(false, true)) {
            val tokenAttempts = AtomicInteger(0)
            val tokenCallOpts = AtomicReference<RequestOptions?>()
            val tokenTransport =
                object : HttpTransport {
                    override fun execute(
                        request: Request,
                        call: Call,
                    ): Response {
                        if (request.url.path == "/token") {
                            tokenAttempts.incrementAndGet()
                            tokenCallOpts.set(call.options)
                            return unavailableResponse(request)
                        }
                        return okResponse(request)
                    }

                    override fun executeAsync(
                        request: Request,
                        call: Call,
                    ): CompletionStage<Response> = CompletableFuture.completedFuture(execute(request, call))
                }
            val credential =
                TokenCredential { _, sender ->
                    val tokenReq =
                        Request.builder()
                            .url("https://api.example/token")
                            .get()
                            .options(opts(opName = "FetchToken", maxRetries = 0, marker = "token-req"))
                            .build()
                    val callAttr = if (useAsyncFetch) "token-async-call" else "token-sync-call"
                    val resp =
                        if (useAsyncFetch) {
                            sender.sendAsync(tokenReq, opts(marker = callAttr)).get(5, TimeUnit.SECONDS)
                        } else {
                            sender.send(tokenReq, opts(marker = callAttr))
                        }
                    resp.close()
                    BearerToken("tok", null)
                }
            val exec = Executors.newFixedThreadPool(2)
            try {
                val authPipeline =
                    HttpPipeline.builder(tokenTransport)
                        .executor(exec)
                        .install(Retry.builder().maxRetries(2).baseDelay(Duration.ofMillis(1)).build())
                        .defaults(opts(opName = "Default", maxRetries = 2))
                        .install(
                            Auth.builder()
                                .addAuthenticator(HttpBearerAuthenticator("oauth", credential))
                                .defaultSecurity(SecurityRequirement.of("oauth"))
                                .build(),
                        )
                        .build()
                authPipeline.send(Request.get("https://api.example/resource")).close()
                assertEquals(
                    1,
                    tokenAttempts.get(),
                    "FetchBoundSender must honor request maxRetries(0) (async=$useAsyncFetch)",
                )
                assertEquals("FetchToken", tokenCallOpts.get()?.operationName)
                assertEquals(
                    if (useAsyncFetch) "token-async-call" else "token-sync-call",
                    tokenCallOpts.get()?.attribute(markerKey),
                )
            } finally {
                exec.shutdownNow()
            }
        }
    }

    // ---- Paginator page 2 on another origin through a custom transport calling inner.send ----

    @Test
    fun `paginated page 2 on another origin receives no Basic login through a custom transport calling inner send`() {
        val pool = Executors.newFixedThreadPool(2)
        try {
            for (asyncMode in listOf(false, true)) {
                val authByHost = LinkedHashMap<String, String?>()
                val leaf =
                    FakeHttpTransport().respond { req, _ ->
                        authByHost[req.url.host] = req.headers.get(HttpHeaderName.AUTHORIZATION)
                        if (req.url.host == "api.example") {
                            okResponse(
                                req,
                                text = "item1",
                                headers =
                                    Headers.builder()
                                        .add("Link", """<https://other.example/page2>; rel="next"""")
                                        .build(),
                            )
                        } else {
                            okResponse(req, text = "item2")
                        }
                    }
                val inner =
                    HttpPipeline.builder(leaf)
                        .install(
                            Auth.builder()
                                .addAuthenticator(HttpBasicAuthenticator("basic", "alice", "s3cret"))
                                .defaultSecurity(SecurityRequirement.of("basic"))
                                .build(),
                        )
                        .build()

                // Custom transport forwards to inner.send(req); outer pipeline wraps it (no asTransport()).
                val outer = Sender.of(HttpTransport { req, _ -> inner.send(req) })
                val strategy = LinkHeaderPaginationStrategy(ItemsExtractor { resp -> listOf(resp.body.string()) })
                val initial = Request.get("https://api.example/page1")

                val items =
                    if (asyncMode) {
                        AsyncPaginator(outer, initial, strategy, executor = pool)
                            .collectAllAsync()
                            .get(5, TimeUnit.SECONDS)
                    } else {
                        Paginator(outer, initial, strategy).items().toList()
                    }

                assertEquals(listOf("item1", "item2"), items, "async=$asyncMode")
                assertNotNull(authByHost["api.example"], "page 1 on seed origin must carry Basic login")
                assertNull(
                    authByHost["other.example"],
                    "page 2 on foreign origin must receive no Basic login (trustAnchor travels on effectiveRequest)",
                )
            }
        } finally {
            pool.shutdownNow()
        }
    }

    // ---- Backup pipeline with different auth schemes ----

    @Test
    fun `request carrying security fails on a backup pipeline with other schemes unless options are replaced`() {
        val backupAuthHeader = AtomicReference<String?>()
        val backupTransport =
            FakeHttpTransport().respond { req, _ ->
                backupAuthHeader.set(req.headers.get("X-Backup-Key"))
                okResponse(req)
            }
        val backup =
            HttpPipeline.builder(backupTransport)
                .install(
                    Auth.builder()
                        .addAuthenticator(ApiKeyAuthenticator.header("backup", HttpHeaderName.of("X-Backup-Key"), "bk"))
                        .defaultSecurity(SecurityRequirement.of("backup"))
                        .build(),
                )
                .build()

        val reqWithPrimarySecurity =
            Request.builder()
                .url("https://api.example/data")
                .get()
                .options(opts(security = SecurityRequirement.of("primary")))
                .build()

        val err = assertFailsWith<IllegalStateException> { backup.send(reqWithPrimarySecurity) }
        assertTrue(
            err.message.orEmpty().contains("No security alternative"),
            "expected 'No security alternative' failure, got: ${err.message}",
        )

        // Clearing or replacing options via newBuilder().options(...) lets backup authenticate with its own scheme.
        val adapted = reqWithPrimarySecurity.newBuilder().options(RequestOptions.EMPTY).build()
        backup.send(adapted).close()
        assertEquals("bk", backupAuthHeader.get())
    }

    // ---- RedirectStage 303 hop preserves Request.options ----

    @Test
    fun `RedirectStage 303 See Other hop preserves Request options on the rewritten GET`() {
        val secondHopOptions = AtomicReference<RequestOptions?>()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                if (req.url.path == "/submit") {
                    Response.builder()
                        .request(req)
                        .protocol(Protocol.HTTP_1_1)
                        .status(Status.SEE_OTHER)
                        .headers(Headers.builder().add(HttpHeaderName.LOCATION, "https://api.example/result").build())
                        .build()
                } else {
                    secondHopOptions.set(req.options)
                    okResponse(req)
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .install(Redirect.builder().followSeeOther(true).build())
                .build()
        val reqOpts = opts(opName = "SubmitForm", marker = "keep-me")
        val post =
            Request.builder()
                .url("https://api.example/submit")
                .post(RequestBody.create("payload"))
                .options(reqOpts)
                .build()

        pipeline.send(post).close()

        val observed = secondHopOptions.get()!!
        assertEquals("SubmitForm", observed.operationName)
        assertEquals("keep-me", observed.attribute(markerKey))
    }
}
