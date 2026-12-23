/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.hasActiveEventSinks
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.common.forEachEntry
import org.dexpace.sdk.core.http.pipeline.TestExecutors.okResponse
import org.dexpace.sdk.core.http.pipeline.events.AttemptFinished
import org.dexpace.sdk.core.http.pipeline.events.CallStarted
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.events.SecretStripped
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.RetryStage
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.exception.NetworkException
import org.dexpace.sdk.core.http.response.exception.Retryable
import org.dexpace.sdk.core.instrumentation.ContextPropagator
import org.dexpace.sdk.core.instrumentation.ContextScope
import org.dexpace.sdk.core.instrumentation.Restorer
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlParts
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.FixedClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.MDCAdapter
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.time.Duration
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.function.BiConsumer
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Targeted regression tests for RFC 3986 query normalization, nested pipeline ancestor secrets and
 * non-blocking `asTransport()`, `sendFastPath1` parity, async thread-interrupt hygiene,
 * `Suspensions` error/VME/boundary handling, `RetryStage` overflow safety, `FetchBoundSender`
 * cleanup, idle `Monitor` zero-frame detection, `Sender.sendAsync` MDC propagation, and
 * `Headers.forEachEntry`.
 */
class SecurityEngineRegressionTest {
    private val directExecutor: Executor = Executor { it.run() }

    @BeforeTest
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    private fun getRequest(url: String): Request = Request.builder().method(Method.GET).url(URL(url)).build()

    // ---- 1. RFC 3986 query-parameter normalization & scheme validation ----

    @Test
    fun `plus-containing and percent-containing secret query params use RFC 3986 decoding without double-decoding`() {
        val sent = CopyOnWriteArrayList<Request>()
        val targetUrl =
            "https://other.example/x?a%2Bb=SECRET1&a+b=SECRET2&a%20b=SPACEVAL&%2520=PCTSECRET&%20=LITERALSPACE"
        val transport =
            FakeHttpTransport()
                .enqueueSync { req, _ ->
                    sent.add(req)
                    Response.builder()
                        .request(req)
                        .status(Status.FOUND)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader(HttpHeaderName.LOCATION.caseSensitiveName, targetUrl)
                        .body(CloseCountingResponseBody.ofText("302"))
                        .build()
                }
                .enqueueSync { req, _ ->
                    sent.add(req)
                    okResponse(req)
                }

        val pipeline =
            HttpPipeline.builder(transport)
                .install(
                    Auth.builder()
                        .authenticator(ApiKeyAuthenticator.query("k", "a+b", "KEYVAL"))
                        .defaultSecurity(SecurityRequirement.of("k"))
                        .build(),
                )
                .secretQueryParameter("%20")
                .build()

        pipeline.send(getRequest("https://api.example/start")).close()

        assertEquals(2, sent.size)
        val crossOriginQuery = sent[1].url.query
        assertNotNull(crossOriginQuery)
        assertFalse(crossOriginQuery.contains("SECRET1"), "a%2Bb must be stripped: $crossOriginQuery")
        assertFalse(crossOriginQuery.contains("SECRET2"), "literal a+b must be stripped: $crossOriginQuery")
        assertFalse(crossOriginQuery.contains("PCTSECRET"), "%2520 must match literal %20 secret: $crossOriginQuery")
        assertTrue(crossOriginQuery.contains("a%20b=SPACEVAL"), "a%20b is distinct from a+b: $crossOriginQuery")
        assertTrue(
            crossOriginQuery.contains("%20=LITERALSPACE"),
            "literal %20 secret must not double-decode to space: $crossOriginQuery",
        )

        // UrlRedactor enforces identical RFC 3986 semantics (secret wins over allow-list, no '+' -> ' ').
        val url = URL("https://api.example/x?a%2Bb=SECRET1&a+b=SECRET2&a%20b=PUBLIC&%2520=PCTSECRET")
        val redacted =
            UrlRedactor.redact(
                url = url,
                allowedQueryParams = setOf("a+b", "a b", "%20"),
                secretQueryParams = setOf("a+b", "%20"),
            )
        assertFalse(redacted.contains("SECRET1"), redacted)
        assertFalse(redacted.contains("SECRET2"), redacted)
        assertFalse(redacted.contains("PCTSECRET"), redacted)
        assertTrue(redacted.contains("a%20b=PUBLIC"), redacted)
    }

    @Test
    fun `query param combining literal plus and percent-escape matches decoded plus name`() {
        val sent = CopyOnWriteArrayList<Request>()
        val targetUrl = "https://other.example/x?a+b%5Fc=SECRET&a%20b_c=SPACEUNDER"
        val transport =
            FakeHttpTransport()
                .enqueueSync { req, _ ->
                    sent.add(req)
                    Response.builder()
                        .request(req)
                        .status(Status.FOUND)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader(HttpHeaderName.LOCATION.caseSensitiveName, targetUrl)
                        .body(CloseCountingResponseBody.ofText("302"))
                        .build()
                }
                .enqueueSync { req, _ ->
                    sent.add(req)
                    okResponse(req)
                }

        val pipeline =
            HttpPipeline.builder(transport)
                .secretQueryParameter("a+b_c")
                .build()

        pipeline.send(getRequest("https://api.example/start")).close()

        assertEquals(2, sent.size)
        assertEquals("a%20b_c=SPACEUNDER", sent[1].url.query)

        val redacted =
            UrlRedactor.redact(
                url = URL("https://api.example/x?a+b%5Fc=SECRET&a%20b_c=PUBLICUNDER"),
                allowedQueryParams = setOf("a+b_c", "a b_c"),
                secretQueryParams = setOf("a+b_c"),
            )
        assertFalse(redacted.contains("SECRET"), redacted)
        assertTrue(redacted.contains("a%20b_c=PUBLICUNDER"), redacted)
    }

    @Test
    fun `Turkish locale does not break query parameter secret matching or UrlRedactor`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val url = URL("https://other.example/x?api_key=S3CR3T&API_KEY=S3CR3T2&other=1")
            val redacted =
                UrlRedactor.redact(
                    url = url,
                    allowedQueryParams = setOf("API_KEY", "other"),
                    secretQueryParams = setOf("API_KEY"),
                )
            assertFalse(redacted.contains("S3CR3T"), "Turkish locale broke secret redaction: $redacted")
            assertTrue(redacted.contains("other=1"), redacted)

            val sent = CopyOnWriteArrayList<Request>()
            val transport =
                FakeHttpTransport()
                    .enqueueSync { req, _ ->
                        sent.add(req)
                        Response.builder()
                            .request(req)
                            .status(Status.FOUND)
                            .protocol(Protocol.HTTP_1_1)
                            .addHeader(
                                HttpHeaderName.LOCATION.caseSensitiveName,
                                "https://other.example/x?api_key=S3CR3T&keep=ok",
                            )
                            .body(CloseCountingResponseBody.ofText("302"))
                            .build()
                    }
                    .enqueueSync { req, _ ->
                        sent.add(req)
                        okResponse(req)
                    }
            val pipeline =
                HttpPipeline.builder(transport)
                    .secretQueryParameter("API_KEY")
                    .build()
            pipeline.send(getRequest("https://api.example/start")).close()
            assertEquals("keep=ok", sent[1].url.query)
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `UrlParts isValidScheme validates RFC 3986 scheme syntax`() {
        assertTrue(UrlParts.isValidScheme("http"))
        assertTrue(UrlParts.isValidScheme("https"))
        assertTrue(UrlParts.isValidScheme("custom+1.0-a"))
        assertFalse(UrlParts.isValidScheme(""))
        assertFalse(UrlParts.isValidScheme("1http"))
        assertFalse(UrlParts.isValidScheme("+http"))
        assertFalse(UrlParts.isValidScheme("http_s"))
        assertFalse(UrlParts.isValidScheme("http:"))
    }

    // ---- 2. Nested HttpPipeline.asTransport(): ancestor secrets + non-blocking executeAsync ----

    @Test
    fun `nested pipeline strips and redacts ancestor custom secret headers and query params`() {
        val outerHeader = HttpHeaderName.fromString("X-Outer-Secret")
        val seenByLeaf = CopyOnWriteArrayList<Request>()
        val strippedEvents = CopyOnWriteArrayList<SecretStripped>()
        val startedUrls = CopyOnWriteArrayList<String>()
        val finishedHeaders = CopyOnWriteArrayList<Headers>()

        val innerSink =
            object : EventSink {
                override fun observes(definition: EventDefinition<*>): Boolean =
                    definition === CoreEvents.SECRET_STRIPPED ||
                        definition === CoreEvents.CALL_STARTED ||
                        definition === CoreEvents.ATTEMPT_FINISHED

                override fun <T : Any> accept(
                    definition: EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    when (payload) {
                        is SecretStripped -> strippedEvents.add(payload)
                        is CallStarted -> startedUrls.add(payload.url)
                        is AttemptFinished -> finishedHeaders.add(payload.headers)
                    }
                }
            }

        val leafTransport =
            FakeHttpTransport()
                .enqueueSync { req, _ ->
                    seenByLeaf.add(req)
                    Response.builder()
                        .request(req)
                        .status(Status.FOUND)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader(
                            HttpHeaderName.LOCATION.caseSensitiveName,
                            "https://other.example/next?outer_key=QSECRET&api-version=1",
                        )
                        .addHeader(outerHeader.caseSensitiveName, "RESP_SECRET")
                        .body(CloseCountingResponseBody.ofText("302"))
                        .build()
                }
                .enqueueSync { req, _ ->
                    seenByLeaf.add(req)
                    Response.builder()
                        .request(req)
                        .status(Status.OK)
                        .protocol(Protocol.HTTP_1_1)
                        .addHeader(outerHeader.caseSensitiveName, "RESP_SECRET2")
                        .body(CloseCountingResponseBody.ofText("ok"))
                        .build()
                }

        val inner =
            HttpPipeline.builder(leafTransport)
                .eventSink(innerSink)
                .build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .secretHeader(outerHeader)
                .secretQueryParameter("outer_key")
                .build()

        val req =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://api.example/start?outer_key=QSECRET&api-version=1"))
                .setHeader(outerHeader, "HSECRET")
                .build()
        outer.send(req).close()

        assertEquals(2, seenByLeaf.size)
        assertNull(seenByLeaf[1].headers.get(outerHeader), "inner SecretCheck must strip outer secret header")
        assertEquals("api-version=1", seenByLeaf[1].url.query, "inner SecretCheck must strip outer secret query param")
        assertEquals(1, strippedEvents.size)
        assertTrue(outerHeader.caseSensitiveName in strippedEvents.single().headerNames)
        assertTrue("outer_key" in strippedEvents.single().queryParameterNames)
        assertTrue(startedUrls.all { !it.contains("QSECRET") }, "EventRedactor must redact ancestor secret query param")
        assertTrue(
            finishedHeaders.all { it.get(outerHeader) == EventRedactor.REDACTED_VALUE },
            "EventRedactor must redact ancestor secret header",
        )
    }

    @Test
    fun `empty outer pipeline with custom secrets still passes parent Call to nested pipeline`() {
        val outerHeader = HttpHeaderName.fromString("X-Empty-Outer-Secret")
        val seenByLeaf = CopyOnWriteArrayList<Request>()
        val blockingLeaf =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response {
                    seenByLeaf.add(request)
                    return if (seenByLeaf.size == 1) {
                        Response.builder()
                            .request(request)
                            .status(Status.FOUND)
                            .protocol(Protocol.HTTP_1_1)
                            .addHeader(
                                HttpHeaderName.LOCATION.caseSensitiveName,
                                "https://other.example/next?outer_key=QSECRET&keep=ok",
                            )
                            .body(CloseCountingResponseBody.ofText("302"))
                            .build()
                    } else {
                        okResponse(request)
                    }
                }
            }
        val inner = HttpPipeline.builder(blockingLeaf).build()
        val emptyOuter =
            HttpPipeline.builder(inner.asTransport())
                .remove(Redirect.ID)
                .remove(Retry.ID)
                .secretHeader(outerHeader)
                .secretQueryParameter("outer_key")
                .build()

        val req =
            Request.builder()
                .method(Method.GET)
                .url(URL("https://api.example/start?outer_key=QSECRET&keep=ok"))
                .setHeader(outerHeader, "HSECRET")
                .build()
        emptyOuter.send(req).close()

        assertEquals(2, seenByLeaf.size)
        assertNull(seenByLeaf[1].headers.get(outerHeader), "empty outer pipeline must not skip parent Call")
        assertEquals("keep=ok", seenByLeaf[1].url.query, "empty outer pipeline secret query param must strip")
    }

    @Test
    fun `nested side call rejects untrusted request carrying ancestor secret header or query param`() {
        val outerHeader = HttpHeaderName.fromString("X-Outer-Side-Secret")
        val leafTransport = FakeHttpTransport().respond { req, _ -> okResponse(req) }
        val inner =
            HttpPipeline.builder(leafTransport)
                .intercept(Position.CALL) { req, chain ->
                    val untrusted =
                        Request.builder()
                            .method(Method.GET)
                            .url(URL("https://evil.example/side?outer_q=S"))
                            .setHeader(outerHeader, "VAL")
                            .build()
                    // Both bound call.send and unbound call.sideSender must reject ancestor secrets.
                    assertFailsWith<IllegalStateException> { chain.call.send(untrusted) }
                    val sideSender = chain.call.sideSender
                    assertFailsWith<IllegalStateException> { sideSender.send(untrusted) }
                    // Second send reuses cached override plan cleanly.
                    assertFailsWith<IllegalStateException> { sideSender.send(untrusted) }
                    chain.proceed(req)
                }
                .build()
        val outer =
            HttpPipeline.builder(inner.asTransport())
                .secretHeader(outerHeader)
                .secretQueryParameter("outer_q")
                .build()
        outer.send(getRequest("https://api.example/v1")).close()
    }

    @Test
    fun `nested non-blocking asTransport does not pin single-threaded executor and cascades cancel`() {
        val singleExec = Executors.newSingleThreadExecutor()
        val ioExec = Executors.newSingleThreadExecutor()
        try {
            val enteredTransport = CountDownLatch(1)
            val stage = CompletableFuture<Response>()
            val asyncLeaf =
                FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ ->
                    enteredTransport.countDown()
                    stage
                }
            val inner = HttpPipeline.builder(asyncLeaf).build()
            val innerAsTransport = inner.asTransport()
            val outer = HttpPipeline.builder(innerAsTransport).executor(singleExec).build()

            assertTrue(outer.describe().contains("(non-blocking)"), outer.describe())
            val blockingInner = HttpPipeline.builder(HttpTransport { req, _ -> okResponse(req) }).build()
            val blockingOuter = HttpPipeline.builder(blockingInner.asTransport()).build()
            assertTrue(blockingOuter.describe().contains("(blocking)"), blockingOuter.describe())

            val future = outer.sendAsync(getRequest("https://api.example/nested-async"))
            assertTrue(enteredTransport.await(5, TimeUnit.SECONDS))
            // Prove the single-threaded executor is NOT blocked waiting on the nested pipeline!
            val executorFree = singleExec.submit<Boolean> { true }.get(5, TimeUnit.SECONDS)
            assertTrue(executorFree, "nested async asTransport must not pin executor thread")

            ioExec.execute { stage.complete(okResponse(getRequest("https://api.example/nested-async"))) }
            future.get(5, TimeUnit.SECONDS).use { resp ->
                assertEquals(Status.OK, resp.status)
            }

            // Verify outer cancel cascades to nested async transport abort hook.
            val enteredCancelLeaf = CountDownLatch(1)
            val aborted = CountDownLatch(1)
            val cancelLeaf =
                FakeHttpTransport(asyncMode = true).enqueueHandler { _, call ->
                    call.onAbort { aborted.countDown() }
                    enteredCancelLeaf.countDown()
                    CompletableFuture()
                }
            val cancelOuter =
                HttpPipeline.builder(HttpPipeline.builder(cancelLeaf).build().asTransport())
                    .executor(singleExec)
                    .build()
            val cancelFuture = cancelOuter.sendAsync(getRequest("https://api.example/cancel"))
            assertTrue(
                enteredCancelLeaf.await(5, TimeUnit.SECONDS),
                "nested async transport must enter and register onAbort before cancel",
            )
            assertTrue(cancelFuture.cancel(false))
            assertTrue(aborted.await(5, TimeUnit.SECONDS), "outer cancel must abort nested async exchange")
        } finally {
            singleExec.shutdownNow()
            ioExec.shutdownNow()
        }
    }

    // ---- 3. sendFastPath1 contract parity ----

    @Test
    fun `sendFastPath1 checks pre-send interrupt before dispatch and classifies IOException like the engine`() {
        val dispatched = AtomicInteger(0)
        val nonRetryable =
            object : IOException("permanent"), Retryable {
                override val isRetryable: Boolean = false
            }
        val transport =
            object : HttpTransport {
                var nextError: IOException? = null

                override fun execute(
                    request: Request,
                    call: Call,
                ): Response {
                    dispatched.incrementAndGet()
                    nextError?.let { throw it }
                    return okResponse(request)
                }
            }
        val bare = Sender.of(transport)

        // Pre-interrupted thread fails before invoking transport.execute
        Thread.currentThread().interrupt()
        try {
            assertFailsWith<InterruptedIOException> { bare.send(getRequest("https://api.example/fp1")) }
            assertEquals(0, dispatched.get(), "sendFastPath1 must check interrupt before dispatching")
            assertTrue(Thread.interrupted(), "interrupt flag must remain set")
        } finally {
            Thread.interrupted()
        }

        // Plain IOException is classified as retryable NetworkException
        val plain = IOException("connection reset")
        transport.nextError = plain
        val classified = assertFailsWith<NetworkException> { bare.send(getRequest("https://api.example/fp1")) }
        assertSame(plain, classified.cause)

        // Non-retryable Retryable IOException is preserved unchanged
        transport.nextError = nonRetryable
        val preserved = assertFailsWith<IOException> { bare.send(getRequest("https://api.example/fp1")) }
        assertSame(nonRetryable, preserved)
    }

    // ---- 4. Async calls must not inspect Thread.currentThread().isInterrupted ----

    @Test
    fun `async calls ignore ambient thread interrupt across transport, redirect, retry, and zero-delay suspension`() {
        val clock = FixedClock()
        val scheduler = ManualScheduler(clock)
        val dispatches = AtomicInteger(0)
        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = okResponse(request)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    TransportFailures.checkBeforeSendAsync(call)
                    return when (dispatches.incrementAndGet()) {
                        1 ->
                            CompletableFuture.completedFuture(
                                Response.builder()
                                    .request(request)
                                    .status(Status.FOUND)
                                    .protocol(Protocol.HTTP_1_1)
                                    .addHeader(HttpHeaderName.LOCATION.caseSensitiveName, "https://api.example/hop2")
                                    .body(CloseCountingResponseBody.ofText("302"))
                                    .build(),
                            )
                        2 ->
                            CompletableFuture.completedFuture(
                                Response.builder()
                                    .request(request)
                                    .status(Status.SERVICE_UNAVAILABLE)
                                    .protocol(Protocol.HTTP_1_1)
                                    .body(CloseCountingResponseBody.ofText("503"))
                                    .build(),
                            )
                        3 ->
                            CompletableFuture<Response>().apply {
                                completeExceptionally(NetworkException("transient"))
                            }
                        else -> CompletableFuture.completedFuture(okResponse(request))
                    }
                }
            }

        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .scheduler(scheduler)
                .executor(directExecutor)
                .install(Redirect.builder().build())
                .install(Retry.builder().maxRetries(2).fixedDelay(Duration.ZERO).build())
                .build()

        // Set ambient interrupt on the direct-executor calling thread before and during async call.
        Thread.currentThread().interrupt()
        try {
            val response = pipeline.sendAsync(getRequest("https://api.example/start")).get(5, TimeUnit.SECONDS)
            response.use { assertEquals(Status.OK, it.status) }
            assertEquals(4, dispatches.get(), "async redirect + retry + zero-delay must ignore thread interrupt")
        } finally {
            Thread.interrupted()
        }
    }

    // ---- 5. Suspensions.kt: VME preservation, setup cleanup, exact-boundary delay parity ----

    @Test
    fun `TimedLeaf resumeInSegment preserves VirtualMachineError when ContextScope close also throws`() {
        val stage = CompletableFuture<Response>()
        val transport = FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ -> stage }
        val vme = object : VirtualMachineError("oom-in-resumption") {}
        val closeBoom = IllegalStateException("scope-close-boom")
        val failClose = AtomicBoolean(false)
        val propagator =
            ContextPropagator {
                Restorer {
                    ContextScope {
                        if (failClose.get()) {
                            throw closeBoom
                        }
                    }
                }
            }
        val submits = AtomicInteger(0)
        val resumption = AtomicReference<Runnable?>()
        val captureResumptionExecutor =
            Executor { task ->
                if (submits.incrementAndGet() == 1) {
                    task.run()
                } else {
                    resumption.set(task)
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .executor(captureResumptionExecutor)
                .propagate(propagator)
                .onResponse(Position.CALL) { resp, _ ->
                    resp.close()
                    throw vme
                }
                .build()

        val future = pipeline.sendAsync(getRequest("https://api.example/vme"))
        stage.complete(okResponse(getRequest("https://api.example/vme")))
        val task = assertNotNull(resumption.get(), "resumption task must have been dispatched")
        failClose.set(true)
        val thrown = assertFailsWith<VirtualMachineError> { task.run() }
        assertSame(vme, thrown)
        assertTrue(thrown.suppressed.any { it === closeBoom }, "close failure must be suppressed on VME")
        val futureErr = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertSame(vme, futureErr.cause)
    }

    @Test
    fun `awaitStageSuspended cleans up activeLeaf, timer, and phase when stage whenComplete throws`() {
        val clock = FixedClock()
        val scheduler = ManualScheduler(clock)
        val observedCall = AtomicReference<Call?>()
        val brokenStage =
            object : CompletionStage<Response> by CompletableFuture<Response>() {
                override fun whenComplete(action: BiConsumer<in Response, in Throwable>): CompletionStage<Response> =
                    error("broken-whenComplete")
            }
        val transport =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = okResponse(request)

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> {
                    observedCall.set(call)
                    return brokenStage
                }
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .clock(clock)
                .scheduler(scheduler)
                .executor(directExecutor)
                .build()

        val options = RequestOptions.builder().timeout(Duration.ofSeconds(5)).build()
        val future = pipeline.sendAsync(getRequest("https://api.example/broken-stage"), options)
        val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
        assertIs<IllegalStateException>(ex.cause)
        assertEquals("broken-whenComplete", ex.cause?.message)
        assertNull(observedCall.get()?.activeLeaf, "activeLeaf must be cleared after whenComplete failure")
        // Advancing clock and firing due timers must not throw or double-resume.
        clock.advance(Duration.ofSeconds(10))
        scheduler.runDue()
    }

    @Test
    fun `scheduleTimer handles non-RejectedExecutionException and closes late Response`() {
        val stage = CompletableFuture<Response>()
        val transport = FakeHttpTransport(asyncMode = true).enqueueHandler { _, _ -> stage }
        val throwingScheduler: ScheduledExecutorService =
            object : ScheduledThreadPoolExecutor(1) {
                override fun schedule(
                    command: Runnable,
                    delay: Long,
                    unit: TimeUnit,
                ): ScheduledFuture<*> = error("scheduler-broken")
            }
        try {
            val pipeline =
                HttpPipeline.builder(transport)
                    .remove(Retry.ID)
                    .scheduler(throwingScheduler)
                    .executor(directExecutor)
                    .build()
            val future =
                pipeline.sendAsync(
                    getRequest("https://api.example/sched-err"),
                    RequestOptions.builder().attemptTimeout(Duration.ofSeconds(5)).build(),
                )
            val ex = assertFailsWith<ExecutionException> { future.get(5, TimeUnit.SECONDS) }
            assertIs<IllegalStateException>(ex.cause)
            assertEquals("scheduler-broken", ex.cause?.message)

            val lateBody = CloseCountingResponseBody.ofText("late")
            stage.complete(
                Response.builder()
                    .request(getRequest("https://api.example/sched-err"))
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .body(lateBody)
                    .build(),
            )
            assertEquals(1, lateBody.closeCount, "late Response must close after scheduleTimer failure")
        } finally {
            throwingScheduler.shutdownNow()
        }
    }

    @Test
    fun `Suspensions delay exact boundary duration equals remaining completes normally matching Call sleep`() {
        val clock = FixedClock()
        val scheduler = ManualScheduler(clock)
        val completedDelay = AtomicBoolean(false)
        val delaySlot =
            object : SlotStage {
                override val description: String = "exact-boundary-delay"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response {
                    Suspensions.delay(call, Duration.ofMillis(100))
                    completedDelay.set(true)
                    return call.descend(nextStage, request, chainAttributes)
                }
            }
        val transport = FakeHttpTransport(asyncMode = true).respond { req, _ -> okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .clock(clock)
                .scheduler(scheduler)
                .executor(directExecutor)
                .configureRetrySlot(delaySlot)
                .build()
        val future =
            pipeline.sendAsync(
                getRequest("https://api.example/boundary"),
                RequestOptions.builder().timeout(Duration.ofMillis(100)).build(),
            )
        assertFalse(future.isDone)
        clock.advance(Duration.ofMillis(100))
        scheduler.runDue()
        // Delay returned normally (no DeadlineExceededException from DelayLeaf), though transport
        // pre-send sees 0 remaining; assert completedDelay is true.
        assertTrue(completedDelay.get(), "DelayLeaf must complete normally when duration == remaining")
        future.cancel(false)
    }

    // ---- 6. RetryStage Int.MAX_VALUE overflow safety ----

    @Test
    fun `RetryStage saturates attempt numbers at Int MAX_VALUE without overflowing negative`() {
        val stage = RetryStage(Retry.builder().maxRetries(Int.MAX_VALUE).build())
        assertEquals(1, stage.attemptNumberFor(0))
        assertEquals(Int.MAX_VALUE, stage.attemptNumberFor(Int.MAX_VALUE - 1))
        assertEquals(Int.MAX_VALUE, stage.attemptNumberFor(Int.MAX_VALUE))
    }

    // ---- 7. FetchBoundSender VME cleanup ----

    @Test
    fun `FetchBoundSender unregisters call when AsyncDriver start throws VirtualMachineError`() {
        val vme = object : VirtualMachineError("exec-vme") {}
        val throwingExec = Executor { throw vme }
        val transport = FakeHttpTransport(asyncMode = true).respond { req, _ -> okResponse(req) }
        val pipeline = HttpPipeline.builder(transport).executor(directExecutor).build()
        val capturedCall = AtomicReference<Call>()
        val probe =
            pipeline.newBuilder()
                .onRequest(Position.CALL) { req, call ->
                    capturedCall.set(call)
                    req
                }
                .build()
        probe.send(getRequest("https://api.example/starter")).close()

        val sender = FetchBoundSender.create(capturedCall.get(), boundCall = null)
        val thrown =
            assertFailsWith<VirtualMachineError> {
                sender.sendAsync(getRequest("https://api.example/token"), RequestOptions.EMPTY, throwingExec)
            }
        assertSame(vme, thrown)
        // cancelAll() succeeds cleanly with no leaked activeCalls.
        sender.cancelAll()
    }

    // ---- 8. Idle Monitor zero-frame detection ----

    @Test
    fun `Monitor reports inactive sinks when zero subscribers are registered and active when subscribed`() {
        val monitor = Monitor.create()
        val observedActive = CopyOnWriteArrayList<Boolean>()
        val transport =
            FakeHttpTransport(asyncMode = true).respond { req, call ->
                observedActive.add(call.hasActiveEventSinks())
                okResponse(req)
            }
        val pipeline = HttpPipeline.builder(transport).install(monitor).executor(directExecutor).build()

        pipeline.sendAsync(getRequest("https://api.example/idle-1")).get(5, TimeUnit.SECONDS).close()
        val sub = monitor.subscribe(CoreEvents.ATTEMPT_FINISHED) { _, _ -> }
        pipeline.sendAsync(getRequest("https://api.example/active")).get(5, TimeUnit.SECONDS).close()
        sub.close()
        pipeline.sendAsync(getRequest("https://api.example/idle-2")).get(5, TimeUnit.SECONDS).close()

        assertEquals(listOf(false, true, false), observedActive)
    }

    // ---- 9. Sender.sendAsync MDC propagation ----

    @Test
    fun `Sender default sendAsync and response handler overloads propagate and restore caller MDC`() {
        val originalAdapter: MDCAdapter? = MDC.getMDCAdapter()
        val mdcField = MDC::class.java.getDeclaredField("MDC_ADAPTER").apply { isAccessible = true }
        mdcField.set(null, BasicMDCAdapter())
        MDC.clear()
        val pool = Executors.newSingleThreadExecutor()
        try {
            // Seed stale MDC on the worker thread to verify restoration (not leaking caller MDC).
            pool.submit { MDC.put("workerKey", "stale") }.get(5, TimeUnit.SECONDS)

            val seenInSend = AtomicReference<String?>()
            val seenWorkerInSend = AtomicReference<String?>()
            val seenInHandler = AtomicReference<String?>()
            val customSender =
                Sender { req, _ ->
                    seenInSend.set(MDC.get("reqId"))
                    seenWorkerInSend.set(MDC.get("workerKey"))
                    MDC.put("mutated", "yes")
                    okResponse(req)
                }

            MDC.put("reqId", "corr-123")
            val handled =
                try {
                    customSender
                        .sendAsync(
                            getRequest("https://api.example/mdc"),
                            ResponseHandler { resp ->
                                seenInHandler.set(MDC.get("reqId"))
                                resp.status.code
                            },
                            RequestOptions.EMPTY,
                            pool,
                        )
                        .get(5, TimeUnit.SECONDS)
                } finally {
                    MDC.clear()
                }
            assertEquals(200, handled)
            assertEquals("corr-123", seenInSend.get(), "default Sender.sendAsync must propagate caller MDC")
            assertNull(seenWorkerInSend.get(), "stale worker MDC must not bleed into send")
            assertEquals("corr-123", seenInHandler.get(), "ResponseHandler must receive caller MDC")

            // Verify HttpPipeline.sendAsync(req, handler, opts, pool) also restores MDC in handler.
            val seenInPipelineHandler = AtomicReference<String?>()
            val pipeline =
                HttpPipeline.builder(FakeHttpTransport(asyncMode = true).respond { req, _ -> okResponse(req) })
                    .build()
            MDC.put("reqId", "pipe-456")
            try {
                pipeline
                    .sendAsync(
                        getRequest("https://api.example/pipe-mdc"),
                        ResponseHandler { resp ->
                            seenInPipelineHandler.set(MDC.get("reqId"))
                            resp.status.code
                        },
                        RequestOptions.EMPTY,
                        pool,
                    )
                    .get(5, TimeUnit.SECONDS)
            } finally {
                MDC.clear()
            }
            assertEquals("pipe-456", seenInPipelineHandler.get(), "pipeline ResponseHandler must receive caller MDC")

            // Verify worker thread's prior MDC was restored and handler/send mutations cleared.
            val afterWorker =
                pool
                    .submit<Pair<String?, String?>> { MDC.get("workerKey") to MDC.get("mutated") }
                    .get(5, TimeUnit.SECONDS)
            assertEquals("stale" to null, afterWorker)
            pool.submit { MDC.clear() }.get(5, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
            MDC.clear()
            mdcField.set(null, originalAdapter)
        }
    }

    // ---- 10. Headers.forEachEntry ----

    @Test
    fun `Headers forEachEntry matches entries order and isEmpty reflects header presence`() {
        val empty = Headers.builder().build()
        assertTrue(empty.isEmpty())
        var visitedEmpty = 0
        empty.forEachEntry { _, _ -> visitedEmpty += 1 }
        assertEquals(0, visitedEmpty)

        val populated =
            Headers.builder()
                .add("X-First", "a")
                .add("X-First", "b")
                .set("X-Second", "c")
                .build()
        assertFalse(populated.isEmpty())
        val collected = LinkedHashMap<String, List<String>>()
        populated.forEachEntry { name, values -> collected[name] = values }
        assertEquals(populated.entries().associate { it.key to it.value }, collected)
    }
}
