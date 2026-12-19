/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.async.coroutines

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.dexpace.sdk.core.client.AsyncHttpClient
import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.legacy.AsyncHttpPipelineBuilder
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.slf4j.MDC
import org.slf4j.helpers.BasicMDCAdapter
import org.slf4j.spi.MDCAdapter
import java.io.IOException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

// Failsafe deadline for awaiting an operation that is expected to complete promptly. It exists only
// to stop a genuinely-stuck test from hanging forever, so it is kept generous: a healthy test
// returns the instant the awaited work finishes and never approaches this bound, even on a loaded
// CI host running modules in parallel.
private const val FAILSAFE_TIMEOUT_SECONDS = 30L
private const val FAILSAFE_TIMEOUT_MILLIS = FAILSAFE_TIMEOUT_SECONDS * 1000L

class CoroutinesTest {
    @Test
    fun `suspend execute awaits the underlying future`() =
        runBlocking {
            val client =
                AsyncHttpClient { request ->
                    CompletableFuture.completedFuture(mockResponse(request, 200))
                }
            val response = client.execute(getRequest())
            assertEquals(200, response.status.code)
        }

    @Test
    fun `suspend send awaits a pipeline future`() =
        runBlocking {
            val pipeline =
                AsyncHttpPipelineBuilder(
                    AsyncHttpClient { request -> CompletableFuture.completedFuture(mockResponse(request, 204)) },
                ).build()
            val response = pipeline.send(getRequest())
            assertEquals(204, response.status.code)
        }

    @Test
    fun `asAsyncCoroutines forwards per-call options to the sync client`() =
        runBlocking {
            val seen = AtomicReference<RequestOptions>()
            val syncClient =
                object : HttpClient {
                    override fun execute(request: Request): Response = execute(request, RequestOptions.EMPTY)

                    override fun execute(
                        request: Request,
                        options: RequestOptions,
                    ): Response {
                        seen.set(options)
                        return mockResponse(request, 200)
                    }
                }
            val options = RequestOptions.builder().maxRetries(0).tag("k", "v").build()
            syncClient.asAsyncCoroutines(this).executeAsync(getRequest(), options).await()
            assertEquals(options, seen.get(), "per-call options must reach the wrapped sync client, not be dropped")
        }

    @Test
    fun `suspend execute surfaces the unwrapped exception`() =
        runBlocking {
            val sentinel = IOException("net")
            val client =
                AsyncHttpClient { _ ->
                    CompletableFuture<Response>().apply { completeExceptionally(sentinel) }
                }
            val thrown = assertFails { client.execute(getRequest()) }
            // kotlinx-coroutines-jdk8's `await()` strips the CompletionException wrapper for us.
            assertEquals("net", thrown.message)
        }

    @Test
    fun `cancelling the coroutine cancels the underlying future`() =
        runBlocking {
            // `runBlocking` (not `runTest`) — we need real-time, real-dispatcher behavior to verify
            // that cancelling the coroutine causes the CompletableFuture to see `cancel(true)`.
            // `runTest` virtualises the dispatcher which doesn't play well with real
            // `CompletableFuture` callbacks observed across thread boundaries.
            val started = CompletableFuture<Unit>()
            val cancelled = CompletableFuture<Unit>()
            val client =
                AsyncHttpClient { _ ->
                    val future = CompletableFuture<Response>()
                    future.whenComplete { _, _ -> if (future.isCancelled) cancelled.complete(Unit) }
                    started.complete(Unit)
                    future
                }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val job =
                scope.launch {
                    try {
                        client.execute(getRequest())
                    } catch (_: Throwable) {
                        // Expected when cancelled.
                    }
                }
            // Suspend on the future from the started signal — no busy wait.
            started.await()
            job.cancel()
            // `cancelled` is completed by the future's listener after kotlinx-coroutines-jdk8's
            // `await()` calls `cancel(true)` on the underlying CompletableFuture.
            cancelled.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            scope.cancel()
        }

    @Test
    fun `completableFutureOf bridges a suspending block into a future`() {
        // Use a Dispatchers.Default scope so future.get() (the Java-consumer pattern this
        // bridge exists to serve) doesn't park the only dispatcher thread before the
        // suspending block can complete.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val future =
                scope.completableFutureOf {
                    delay(5)
                    42
                }
            assertEquals(42, future.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `asAsyncCoroutines wraps a sync client with coroutine cancellation semantics`() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val syncClient = HttpClient { request -> mockResponse(request, 201) }
                val asyncClient = syncClient.asAsyncCoroutines(scope)
                val response = withTimeout(FAILSAFE_TIMEOUT_MILLIS) { asyncClient.execute(getRequest()) }
                assertEquals(201, response.status.code)
            } finally {
                scope.cancel()
            }
        }

    @Test
    fun `completable future from suspending block honors cancellation of the future itself`() =
        runBlocking {
            val gate = CompletableDeferred<Unit>()
            coroutineScope {
                val future =
                    completableFutureOf {
                        gate.await() // suspend forever until cancelled
                        "ran"
                    }
                future.cancel(true)
                assertTrue(future.isCancelled)
            }
        }

    @Test
    fun `mdc propagates from caller across asAsyncCoroutines to the sync transport`() {
        val originalAdapter = MDC.getMDCAdapter()
        installBasicMdcAdapter()
        MDC.put("trace.id", "coroutines-test")
        try {
            val seenTraceId = AtomicReference<String?>()
            val sync =
                HttpClient { request ->
                    seenTraceId.set(MDC.get("trace.id"))
                    mockResponse(request, 200)
                }
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val async = sync.asAsyncCoroutines(scope)
                async.executeAsync(getRequest()).get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                assertEquals("coroutines-test", seenTraceId.get())
            } finally {
                scope.cancel()
            }
        } finally {
            MDC.clear()
            restoreMdcAdapter(originalAdapter)
        }
    }

    @Test
    fun `mdc propagates across completableFutureOf coroutine launch`() {
        val originalAdapter = MDC.getMDCAdapter()
        installBasicMdcAdapter()
        MDC.put("trace.id", "cf-of-test")
        try {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            try {
                val future =
                    scope.completableFutureOf {
                        delay(5)
                        MDC.get("trace.id") ?: "<missing>"
                    }
                assertEquals("cf-of-test", future.get(FAILSAFE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            } finally {
                scope.cancel()
            }
        } finally {
            MDC.clear()
            restoreMdcAdapter(originalAdapter)
        }
    }

    private fun getRequest(): Request =
        Request.builder()
            .method(Method.GET)
            .url(URL("https://api.example.com/"))
            .build()

    private fun mockResponse(
        request: Request,
        code: Int,
    ): Response =
        Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.fromCode(code))
            .build()
}

private fun installBasicMdcAdapter() {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
    field.isAccessible = true
    if (field.get(null) !is BasicMDCAdapter) {
        field.set(null, BasicMDCAdapter())
    }
}

private fun restoreMdcAdapter(adapter: MDCAdapter?) {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
    field.isAccessible = true
    field.set(null, adapter)
}
