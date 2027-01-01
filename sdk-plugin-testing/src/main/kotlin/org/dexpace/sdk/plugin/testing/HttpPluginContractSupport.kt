/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.Chain
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Interceptor
import org.dexpace.sdk.core.http.pipeline.Order
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.EventDefinition
import org.dexpace.sdk.core.http.pipeline.events.EventSink
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.DateHeader
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression
import org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.RateLimit
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.pipeline.plugins.UserAgent
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.RecordingTracer
import org.dexpace.sdk.core.testing.threadLocalPropagator
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URL
import java.net.URLDecoder
import java.util.EnumSet
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

internal object ContractDefaults {
    const val FAILSAFE_SECONDS: Long = 15L
    const val CONCURRENT_CALLS: Int = 64
    const val POLL_MILLIS: Long = 10L
    const val VIRTUAL_THREAD_CALLS: Int = 8
    const val UNTRUSTED_HOST: String = "untrusted.example"
    const val CONTRACT_RATE_LIMIT_PERMITS: Int = 1_000
    const val CONTRACT_RATE_LIMIT_BURST: Int = 128
    const val CONTRACT_SECRET_QUERY: String = "contract_secret"
    const val CONTRACT_SECRET_VALUE: String = "contract-secret-value"
    const val CONTRACT_AUTH_VALUE: String = "Bearer contract-auth-token"
    const val CONTRACT_COOKIE_VALUE: String = "session=contract-cookie-token"
    const val CONTRACT_QUERY_VALUE: String = "contract-query-secret"

    val CONTRACT_SECRET_HEADER: HttpHeaderName = HttpHeaderName.of("X-Contract-Secret")
    val BUILT_IN_SECRET_HEADERS: Set<HttpHeaderName> =
        setOf(
            HttpHeaderName.AUTHORIZATION,
            HttpHeaderName.PROXY_AUTHORIZATION,
            HttpHeaderName.COOKIE,
            CONTRACT_SECRET_HEADER,
        )

    fun defaultRequest(): Request =
        Request.builder()
            .method(Method.GET)
            .url(URL("https://trusted.example/resource"))
            .build()

    fun okResponse(
        request: Request,
        bodyText: String = "ok",
        onClose: (() -> Unit)? = null,
    ): Response =
        Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .body(CloseCountingResponseBody.ofText(bodyText, onClose = onClose))
            .build()

    fun redirectResponse(
        request: Request,
        location: String,
        status: Status = Status.FOUND,
    ): Response =
        Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(status)
            .setHeader(HttpHeaderName.LOCATION.rawName, location)
            .body(CloseCountingResponseBody.ofText("redirect"))
            .build()

    fun allBuiltInPlugins(): List<HttpPlugin> =
        listOf(
            Redirect.builder().build(),
            Retry.builder().build(),
            RateLimit.builder()
                .permits(CONTRACT_RATE_LIMIT_PERMITS, java.time.Duration.ofSeconds(1))
                .burst(CONTRACT_RATE_LIMIT_BURST)
                .build(),
            Auth.builder()
                .addAuthenticator(
                    ApiKeyAuthenticator.header(
                        "defaultKey",
                        HttpHeaderName.of("X-Default-Key"),
                        "key-value",
                    ),
                )
                .build(),
            Logging.builder().level(HttpLogLevel.NONE).build(),
            Tracing.create(RecordingTracer()),
            Idempotency.builder().build(),
            UserAgent.builder().build(),
            DateHeader.INSTANCE,
            Decompression.INSTANCE,
            HttpErrorMapping.INSTANCE,
            Monitor.create(),
        )
}

internal object ContractHelpers {
    fun buildOrAssume(builder: HttpPipeline.Builder): HttpPipeline =
        try {
            builder.build()
        } catch (ex: IllegalStateException) {
            assumeTrue(
                false,
                "Plugin failed initial build() (reported by installsAndBuildsAloneAndWithEveryBuiltIn): ${ex.message}",
            )
            throw ex
        }

    fun awaitResponse(
        future: CompletableFuture<Response>,
        harness: PluginHarness,
    ): Response {
        // Polling future.get with short timeouts is required here (#606) because ManualScheduler
        // exposes no hook when an arbitrary plugin under test schedules a delayed task, so this
        // loop interleaves waiting on the call future with draining ManualScheduler.
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(ContractDefaults.FAILSAFE_SECONDS)
        while (!future.isDone) {
            if (harness.scheduler.pendingCount > 0) {
                harness.scheduler.runNext()
                continue
            }
            if (System.nanoTime() > deadlineNanos) {
                fail<Unit>("Timed out waiting for call completion after ${ContractDefaults.FAILSAFE_SECONDS}s")
            }
            try {
                return future.get(ContractDefaults.POLL_MILLIS, TimeUnit.MILLISECONDS)
            } catch (_: TimeoutException) {
                // Continue polling and draining ManualScheduler.
            }
        }
        return future.get(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS)
    }

    fun extractOrderDescription(describe: String): String {
        val lines = describe.lines()
        val kept = ArrayList<String>()
        var includeSection = false
        for (line in lines) {
            if (line.startsWith("  ") && !line.startsWith("    ")) {
                includeSection =
                    line.startsWith("  plugins:") ||
                    line.startsWith("  CALL.") ||
                    line.startsWith("  ATTEMPT.") ||
                    line.startsWith("  interceptors")
            }
            if (includeSection) {
                kept.add(line)
            }
        }
        return kept.joinToString("\n")
    }

    fun withUntrustedOrigin(request: Request): Request {
        val existingQuery = request.url.query
        val target =
            if (existingQuery.isNullOrEmpty()) {
                "https://${ContractDefaults.UNTRUSTED_HOST}/probe"
            } else {
                "https://${ContractDefaults.UNTRUSTED_HOST}/probe?$existingQuery"
            }
        return request.newBuilder().url(URL(target)).build()
    }

    fun addContractSecrets(request: Request): Request {
        val raw = request.url.toExternalForm()
        val sep = if (raw.contains('?')) '&' else '?'
        val withQuery =
            URL(
                "$raw$sep${ContractDefaults.CONTRACT_SECRET_QUERY}=${ContractDefaults.CONTRACT_QUERY_VALUE}",
            )
        return request.newBuilder()
            .url(withQuery)
            .setHeader(ContractDefaults.CONTRACT_SECRET_HEADER, ContractDefaults.CONTRACT_SECRET_VALUE)
            .setHeader(HttpHeaderName.AUTHORIZATION, ContractDefaults.CONTRACT_AUTH_VALUE)
            .setHeader(HttpHeaderName.COOKIE, ContractDefaults.CONTRACT_COOKIE_VALUE)
            .build()
    }
}

internal class MarkerPlugin(
    override val id: String,
) : HttpPlugin {
    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ -> request }
        builder.onResponse(Position.CALL) { response, _ -> response }
        builder.onRequest(Position.ATTEMPT) { request, _ -> request }
        builder.onResponse(Position.ATTEMPT) { response, _ -> response }
    }
}

internal class CountingPlugin : HttpPlugin {
    val installCount: AtomicInteger = AtomicInteger(0)
    val callCount: AtomicInteger = AtomicInteger(0)

    override val id: String
        get() = "org.dexpace.contract.install-spy"

    override fun install(builder: HttpPipeline.Builder) {
        installCount.incrementAndGet()
        builder.onRequest(Position.CALL) { request, _ ->
            callCount.incrementAndGet()
            request
        }
    }
}

internal class CallFinishedSink(
    private val latch: CountDownLatch,
) : EventSink {
    override fun observes(definition: EventDefinition<*>): Boolean = definition === CoreEvents.CALL_FINISHED

    override fun <T : Any> accept(
        definition: EventDefinition<T>,
        payload: T,
        callId: Long,
    ) {
        if (definition === CoreEvents.CALL_FINISHED) {
            latch.countDown()
        }
    }
}

// One object holds every scenario the contract runs, as HttpTransportContract holds its cases.
@Suppress("LargeClass")
internal object ContractScenarios {
    fun runConcurrentCalls(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        script: (PluginHarness) -> Unit,
        route: CallDriver,
    ) {
        PluginHarness().use { harness ->
            script(harness)
            val pipeline = ContractHelpers.buildOrAssume(harness.pipelineBuilder(plugin))
            val barrier = CyclicBarrier(ContractDefaults.CONCURRENT_CALLS)
            val failures = ConcurrentHashMap<Int, Throwable>()
            val threads =
                List(ContractDefaults.CONCURRENT_CALLS) { index ->
                    Thread(
                        {
                            runOneConcurrentCall(
                                index,
                                barrier,
                                pipeline,
                                baseRequest,
                                options,
                                route,
                                harness,
                                failures,
                            )
                        },
                        "contract-concurrent-$index",
                    ).apply { isDaemon = true }
                }
            threads.forEach { it.start() }
            drainSchedulerWhileThreadsRun(threads, harness)
            assertTrue(
                failures.isEmpty(),
                "Concurrent calls reported ${failures.size} failure(s): ${failures.entries.firstOrNull()}",
            )
            assertTrue(
                harness.transport.requestCount >= ContractDefaults.CONCURRENT_CALLS,
                "Expected at least ${ContractDefaults.CONCURRENT_CALLS} transport calls",
            )
        }
    }

    @Suppress("LongParameterList")
    private fun runOneConcurrentCall(
        index: Int,
        barrier: CyclicBarrier,
        pipeline: HttpPipeline,
        baseRequest: Request,
        options: RequestOptions,
        route: CallDriver,
        harness: PluginHarness,
        failures: ConcurrentHashMap<Int, Throwable>,
    ) {
        val marker = "call-$index"
        val tagged =
            baseRequest.newBuilder()
                .setHeader(PluginHarness.CONTRACT_CALL_ID_HEADER, marker)
                .build()
        try {
            barrier.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS)
            val future = route.start(pipeline, tagged, options)
            val response = ContractHelpers.awaitResponse(future, harness)
            response.use { res ->
                val echoed = res.headers.get(PluginHarness.CONTRACT_ECHO_ID_HEADER)
                assertEquals(
                    marker,
                    echoed,
                    "Cross-call state leak for $marker: response echoed $echoed",
                )
                val reqMarker = res.request.headers.get(PluginHarness.CONTRACT_CALL_ID_HEADER)
                assertEquals(
                    marker,
                    reqMarker,
                    "Cross-call state leak for $marker: response.request carried $reqMarker",
                )
            }
        } catch (t: Throwable) {
            failures[index] = t
        }
    }

    private fun drainSchedulerWhileThreadsRun(
        threads: List<Thread>,
        harness: PluginHarness,
    ) {
        // Polling Thread.isAlive and ManualScheduler.pendingCount is required here (#606) because
        // ManualScheduler exposes no hook when concurrent plugins schedule delayed tasks, and
        // Thread.isAlive has no completion callback across multiple threads.
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(ContractDefaults.FAILSAFE_SECONDS)
        while (threads.any { it.isAlive }) {
            if (harness.scheduler.pendingCount > 0) {
                harness.scheduler.runNext()
            } else {
                Thread.sleep(ContractDefaults.POLL_MILLIS)
            }
            if (System.nanoTime() - deadlineNanos > 0L) {
                threads.forEach { it.interrupt() }
                fail<Unit>("Timed out waiting for concurrent calls to finish")
            }
        }
        val joinMillis = TimeUnit.SECONDS.toMillis(ContractDefaults.FAILSAFE_SECONDS)
        threads.forEach { thread ->
            thread.join(joinMillis)
            assertFalse(thread.isAlive, "Concurrent call thread ${thread.name} did not exit within failsafe")
        }
    }

    fun runCancellationAllPhases(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        routeName: String,
        route: CallDriver,
    ) {
        val isBlocking = routeName == BuiltInCallDrivers.BLOCKING
        val isDirect = routeName == BuiltInCallDrivers.DIRECT
        runCancelMidWait(plugin, baseRequest, options, isDirect, route)
        runCancelMidHook(plugin, baseRequest, options, isBlocking, isDirect, route)
        runCancelMidInterceptor(plugin, baseRequest, options, isBlocking, isDirect, route)
    }

    private fun runCancelMidWait(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        isDirect: Boolean,
        route: CallDriver,
    ) {
        PluginHarness(nonBlockingTransport = true).use { harness ->
            val abortRan = CountDownLatch(1)
            val entered = CountDownLatch(1)
            val callFinished = CountDownLatch(1)
            val transportFuture = CompletableFuture<Response>()
            harness.transport.enqueueHandler { _, call ->
                call.onAbort { abortRan.countDown() }
                entered.countDown()
                transportFuture
            }
            val pipeline =
                ContractHelpers.buildOrAssume(
                    harness.pipelineBuilder(plugin).addEventSink(CallFinishedSink(callFinished)),
                )
            val started = startCancelable(route, pipeline, baseRequest, options, isDirect)
            assertTrue(
                entered.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                "Call did not reach transport wait phase",
            )
            started.cancel()
            started.awaitStarter()
            assertCancelledOrFailed(started, isDirect, "mid-wait")
            assertTrue(
                abortRan.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                "transport onAbort ran mid-wait",
            )
            assertTrue(
                callFinished.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                "Call did not finish unwinding after mid-wait cancel",
            )
            completeLateResponseAndAssertClosed(transportFuture, baseRequest, harness)
        }
    }

    private fun completeLateResponseAndAssertClosed(
        transportFuture: CompletableFuture<Response>,
        baseRequest: Request,
        harness: PluginHarness,
    ) {
        val lateClosed = CountDownLatch(1)
        val lateResponse = ContractDefaults.okResponse(baseRequest, onClose = { lateClosed.countDown() })
        transportFuture.complete(lateResponse)
        assertTrue(
            lateClosed.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
            "late orphaned response closed mid-wait",
        )
        harness.assertEveryResponseClosedOnce()
    }

    private fun runCancelMidHook(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        isBlocking: Boolean,
        isDirect: Boolean,
        route: CallDriver,
    ) {
        PluginHarness(nonBlockingTransport = true).use { harness ->
            val abortRan = CountDownLatch(1)
            val transportEntered = CountDownLatch(1)
            val hookEntered = CountDownLatch(1)
            val hookRelease = CountDownLatch(1)
            val callFinished = CountDownLatch(1)
            val transportFuture = CompletableFuture<Response>()
            harness.transport.enqueueHandler { _, call ->
                call.onAbort { abortRan.countDown() }
                transportEntered.countDown()
                transportFuture
            }
            val pipeline = buildMidHookPipeline(harness, plugin, callFinished, hookEntered, hookRelease)
            val started = startCancelable(route, pipeline, baseRequest, options, isDirect)
            assertTrue(
                transportEntered.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                "Call did not reach transport before mid-hook cancel",
            )
            val completer = spawnResponseCompleter(transportFuture, baseRequest)
            try {
                assertTrue(
                    hookEntered.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                    "Call did not enter probe onResponse hook",
                )
                started.cancel()
                if (!isBlocking && !isDirect) {
                    assertTrue(
                        abortRan.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                        "transport onAbort ran mid-hook",
                    )
                }
            } finally {
                hookRelease.countDown()
                completer.join(TimeUnit.SECONDS.toMillis(ContractDefaults.FAILSAFE_SECONDS))
                started.awaitStarter()
            }
            assertCancelledOrFailed(started, isDirect, "mid-hook")
            assertTrue(
                callFinished.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                "Call did not finish unwinding after mid-hook cancel",
            )
            harness.assertEveryResponseClosedOnce()
        }
    }

    private fun buildMidHookPipeline(
        harness: PluginHarness,
        plugin: HttpPlugin,
        callFinished: CountDownLatch,
        hookEntered: CountDownLatch,
        hookRelease: CountDownLatch,
    ): HttpPipeline {
        val builder =
            harness.pipelineBuilder(plugin)
                .addEventSink(CallFinishedSink(callFinished))
                .onResponse(Position.ATTEMPT, Order.before(plugin.id)) { response, _ ->
                    hookEntered.countDown()
                    try {
                        hookRelease.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS)
                    } catch (ie: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw InterruptedIOException("cancelled mid-hook").apply { initCause(ie) }
                    }
                    // CountDownLatch.await returns normally with the interrupt still set when the
                    // cancel's interrupt lands after await's entry check and the release before it
                    // parks. Failing on that interrupt too gives the hook one outcome per route and
                    // plugin shape instead of a race.
                    if (Thread.currentThread().isInterrupted) {
                        throw InterruptedIOException("cancelled mid-hook")
                    }
                    response
                }
        return ContractHelpers.buildOrAssume(builder)
    }

    private fun spawnResponseCompleter(
        transportFuture: CompletableFuture<Response>,
        baseRequest: Request,
    ): Thread =
        Thread(
            { transportFuture.complete(ContractDefaults.okResponse(baseRequest)) },
            "contract-hook-completer",
        ).apply {
            isDaemon = true
            start()
        }

    private fun runCancelMidInterceptor(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        isBlocking: Boolean,
        isDirect: Boolean,
        route: CallDriver,
    ) {
        PluginHarness(nonBlockingTransport = false).use { harness ->
            val abortRan = CountDownLatch(1)
            val entered = CountDownLatch(1)
            val exited = CountDownLatch(1)
            val callFinished = CountDownLatch(1)
            val holdFuture = CompletableFuture<Unit>()
            harness.transport.respond { req, call ->
                call.onAbort { abortRan.countDown() }
                ContractDefaults.okResponse(req)
            }
            val pipeline = buildMidInterceptorPipeline(harness, plugin, callFinished, entered, exited, holdFuture)
            val started = startCancelable(route, pipeline, baseRequest, options, isDirect)
            try {
                assertTrue(
                    entered.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                    "Call did not enter probe interceptor",
                )
                started.cancel()
                if (!isBlocking && !isDirect) {
                    assertTrue(
                        abortRan.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                        "transport onAbort ran mid-interceptor",
                    )
                }
                assertTrue(
                    exited.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                    "Probe interceptor did not unwind after cancel",
                )
            } finally {
                holdFuture.complete(Unit)
                started.awaitStarter()
            }
            assertCancelledOrFailed(started, isDirect, "mid-interceptor")
            assertTrue(
                callFinished.await(ContractDefaults.FAILSAFE_SECONDS, TimeUnit.SECONDS),
                "Call did not finish unwinding after mid-interceptor cancel",
            )
            harness.assertEveryResponseClosedOnce()
        }
    }

    private fun buildMidInterceptorPipeline(
        harness: PluginHarness,
        plugin: HttpPlugin,
        callFinished: CountDownLatch,
        entered: CountDownLatch,
        exited: CountDownLatch,
        holdFuture: CompletableFuture<Unit>,
    ): HttpPipeline {
        val builder =
            harness.pipelineBuilder(plugin)
                .addEventSink(CallFinishedSink(callFinished))
                .intercept(Position.ATTEMPT, Order.before(plugin.id)) { req, chain ->
                    val response = chain.proceed(req)
                    entered.countDown()
                    try {
                        chain.call.await(holdFuture)
                        response
                    } finally {
                        exited.countDown()
                    }
                }
        return ContractHelpers.buildOrAssume(builder)
    }

    private fun startCancelable(
        route: CallDriver,
        pipeline: HttpPipeline,
        baseRequest: Request,
        options: RequestOptions,
        isDirect: Boolean,
    ): StartedCall {
        val futureRef = AtomicReference<CompletableFuture<Response>?>()
        val cancelRequested = AtomicBoolean(false)
        if (!isDirect) {
            futureRef.set(route.start(pipeline, baseRequest, options))
            return StartedCall(futureRef, cancelRequested, starterThread = null)
        }
        val starter =
            Thread(
                {
                    val f = route.start(pipeline, baseRequest, options)
                    futureRef.set(f)
                    if (cancelRequested.get()) {
                        f.cancel(true)
                    }
                },
                "contract-direct-cancel-starter",
            ).apply {
                isDaemon = true
                start()
            }
        return StartedCall(futureRef, cancelRequested, starterThread = starter)
    }

    private fun assertCancelledOrFailed(
        started: StartedCall,
        isDirect: Boolean,
        phase: String,
    ) {
        val future = started.future()
        assertNotNull(future, "CallDriver must produce a future ($phase)")
        if (isDirect) {
            assertTrue(
                future != null && (future.isCancelled || future.isCompletedExceptionally),
                "Direct route future must cancel or fail ($phase)",
            )
        } else {
            assertTrue(
                future != null && future.isCancelled,
                "Future must report cancelled after cancel(true) ($phase)",
            )
        }
    }

    private class StartedCall(
        private val futureRef: AtomicReference<CompletableFuture<Response>?>,
        private val cancelRequested: AtomicBoolean,
        private val starterThread: Thread?,
    ) {
        fun cancel() {
            cancelRequested.set(true)
            val future = futureRef.get()
            if (future != null) {
                future.cancel(true)
            } else {
                starterThread?.interrupt()
            }
        }

        fun awaitStarter() {
            starterThread?.join(TimeUnit.SECONDS.toMillis(ContractDefaults.FAILSAFE_SECONDS))
        }

        fun future(): CompletableFuture<Response>? = futureRef.get()
    }

    fun runProceedTwice(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        script: (PluginHarness) -> Unit,
        route: CallDriver,
    ) {
        PluginHarness().use { harness ->
            script(harness)
            val firstPassCalls = AtomicInteger(0)
            val wrappedBodies = ArrayList<CloseCountingResponseBodyWrapper>()
            val outerInterceptor =
                Interceptor { req: Request, chain: Chain ->
                    chain.proceed(req)
                    firstPassCalls.set(harness.transport.requestCount)
                    chain.proceed(req)
                }
            val bodyObserver =
                Interceptor { req: Request, chain: Chain ->
                    val response = chain.proceed(req)
                    val existing = response.body
                    val wrapper = CloseCountingResponseBodyWrapper(existing)
                    wrappedBodies.add(wrapper)
                    response.newBuilder().body(wrapper).build()
                }
            val builder =
                harness.pipelineBuilder(plugin)
                    .intercept(Position.CALL, Order.before(plugin.id), outerInterceptor)
                    .intercept(Position.CALL, Order.before(plugin.id), bodyObserver)
            val pipeline = ContractHelpers.buildOrAssume(builder)
            val future = route.start(pipeline, baseRequest, options)
            ContractHelpers.awaitResponse(future, harness).close()
            assertTrue(firstPassCalls.get() >= 1, "First proceed() must invoke transport")
            assertTrue(
                harness.transport.requestCount >= firstPassCalls.get() + 1,
                "Second proceed() must invoke transport again (total=${harness.transport.requestCount})",
            )
            assertEquals(2, wrappedBodies.size, "Expected two responses from two proceed() calls")
            assertEquals(1, wrappedBodies[0].closeCount, "First response must be closed once on second proceed()")
            assertEquals(1, wrappedBodies[1].closeCount, "Second response must be closed once by caller")
        }
    }

    fun runContextPropagation(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        script: (PluginHarness) -> Unit,
        routeName: String,
        route: CallDriver,
    ) {
        PluginHarness().use { harness ->
            script(harness)
            val contextLocal = ThreadLocal<String?>()
            val expectedToken = "ctx-$routeName-${System.nanoTime()}"
            val observed = ConcurrentHashMap<String, String>()
            val builder =
                harness.pipelineBuilder(plugin)
                    .addContextPropagator(threadLocalPropagator(contextLocal))
                    .onRequest(Position.CALL) { req, _ ->
                        observed["CALL.onRequest"] = contextLocal.get() ?: "<null>"
                        req
                    }
                    .onResponse(Position.CALL) { res, _ ->
                        observed["CALL.onResponse"] = contextLocal.get() ?: "<null>"
                        res
                    }
                    .onRequest(Position.ATTEMPT) { req, _ ->
                        observed["ATTEMPT.onRequest"] = contextLocal.get() ?: "<null>"
                        req
                    }
                    .onResponse(Position.ATTEMPT) { res, _ ->
                        observed["ATTEMPT.onResponse"] = contextLocal.get() ?: "<null>"
                        res
                    }
            val pipeline = ContractHelpers.buildOrAssume(builder)
            contextLocal.set(expectedToken)
            val future =
                try {
                    route.start(pipeline, baseRequest, options)
                } finally {
                    contextLocal.remove()
                }
            ContractHelpers.awaitResponse(future, harness).close()
            for (phase in listOf("CALL.onRequest", "CALL.onResponse", "ATTEMPT.onRequest", "ATTEMPT.onResponse")) {
                assertEquals(
                    expectedToken,
                    observed[phase],
                    "Context missing in $phase on route '$routeName'",
                )
            }
        }
    }

    fun runEveryResponseClosed(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        script: (PluginHarness) -> Unit,
        route: CallDriver,
    ) {
        PluginHarness().use { harness ->
            script(harness)
            val pipeline = ContractHelpers.buildOrAssume(harness.pipelineBuilder(plugin))
            val future = route.start(pipeline, baseRequest, options)
            try {
                ContractHelpers.awaitResponse(future, harness).close()
            } catch (_: ExecutionException) {
                // Plugin such as HttpErrorMapping may reject an error response; bodies must still close.
            }
            assertTrue(harness.transport.requestCount > 0, "Scenario must dispatch at least one transport call")
            harness.assertEveryResponseClosedOnce()
        }
        runEveryResponseClosedOnDownstreamError(plugin, baseRequest, options, script, route)
    }

    private fun runEveryResponseClosedOnDownstreamError(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        script: (PluginHarness) -> Unit,
        route: CallDriver,
    ) {
        PluginHarness().use { harness ->
            script(harness)
            val builder =
                harness.pipelineBuilder(plugin)
                    .onResponse(Position.ATTEMPT, Order.after(plugin.id)) { _, _ ->
                        throw IOException("injected downstream response-hook failure")
                    }
            val pipeline = ContractHelpers.buildOrAssume(builder)
            val future = route.start(pipeline, baseRequest, options)
            try {
                ContractHelpers.awaitResponse(future, harness).close()
            } catch (_: ExecutionException) {
                // Expected IOException from injected hook.
            }
            harness.assertEveryResponseClosedOnce()
        }
    }

    fun runNoSecretReachesUntrustedOrigin(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        secretHeaders: Set<HttpHeaderName>,
        secretQueryParams: Set<String>,
        plantedSecrets: Set<String>,
        route: CallDriver,
    ) {
        assertToStringRedacted(plugin, plantedSecrets)
        runReAimSecretCheck(plugin, baseRequest, options, secretHeaders, secretQueryParams, plantedSecrets, route)
        runRedirectSecretCheck(plugin, baseRequest, options, secretHeaders, secretQueryParams, plantedSecrets, route)
    }

    private fun assertToStringRedacted(
        plugin: HttpPlugin,
        plantedSecrets: Set<String>,
    ) {
        val text = plugin.toString()
        for (secret in plantedSecrets) {
            assertFalse(
                text.contains(secret),
                "Plugin toString() leaked secret '$secret': $text",
            )
        }
    }

    private fun runReAimSecretCheck(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        secretHeaders: Set<HttpHeaderName>,
        secretQueryParams: Set<String>,
        plantedSecrets: Set<String>,
        route: CallDriver,
    ) {
        PluginHarness().use { harness ->
            harness.transport.respond { req, _ -> ContractDefaults.okResponse(req) }
            val builder =
                harness.pipelineBuilder(plugin)
                    .addSecretHeader(ContractDefaults.CONTRACT_SECRET_HEADER)
                    .addSecretQueryParameter(ContractDefaults.CONTRACT_SECRET_QUERY)
                    .onRequest(Position.ATTEMPT, Order.after(plugin.id)) { req, _ ->
                        ContractHelpers.withUntrustedOrigin(req)
                    }
            val pipeline = ContractHelpers.buildOrAssume(builder)
            val request = ContractHelpers.addContractSecrets(baseRequest)
            ContractHelpers.awaitResponse(route.start(pipeline, request, options), harness).close()
            val untrusted =
                harness.transport.requests.filter { it.url.host == ContractDefaults.UNTRUSTED_HOST }
            assertTrue(untrusted.isNotEmpty(), "Expected at least one recorded request to untrusted origin")
            for (recorded in untrusted) {
                assertRequestCarriesNoSecrets(recorded, secretHeaders, secretQueryParams, plantedSecrets)
            }
        }
    }

    private fun runRedirectSecretCheck(
        plugin: HttpPlugin,
        baseRequest: Request,
        options: RequestOptions,
        secretHeaders: Set<HttpHeaderName>,
        secretQueryParams: Set<String>,
        plantedSecrets: Set<String>,
        route: CallDriver,
    ) {
        PluginHarness().use { harness ->
            // By call id, the request Redirect passed down, which is the one it re-sends. The plugin may give it
            // another body before the transport. A side request runs no handlers, so it has no entry and needs none.
            val hopRequests = ConcurrentHashMap<Long, Request>()
            harness.transport.respond { req, call ->
                if (req.url.host == ContractDefaults.UNTRUSTED_HOST) {
                    ContractDefaults.okResponse(req)
                } else {
                    // A followed 302 keeps the method and re-sends the body, which a one-shot body cannot be; a
                    // followed 303 is a GET without one.
                    val isOneShot = (hopRequests[call.id] ?: req).body?.isReplayable() == false
                    val status = if (isOneShot) Status.SEE_OTHER else Status.FOUND
                    val location = "https://${ContractDefaults.UNTRUSTED_HOST}/redirected"
                    ContractDefaults.redirectResponse(req, location, status)
                }
            }
            val redirect =
                Redirect.builder()
                    .allowedMethods(EnumSet.allOf(Method::class.java))
                    .followSeeOther(true)
                    .build()
            val builder =
                harness.pipelineBuilder(redirect, plugin)
                    .addSecretHeader(ContractDefaults.CONTRACT_SECRET_HEADER)
                    .addSecretQueryParameter(ContractDefaults.CONTRACT_SECRET_QUERY)
                    .intercept(Position.ATTEMPT, Order.before(plugin.id)) { req, chain ->
                        hopRequests[chain.call.id] = req
                        chain.proceed(req)
                    }
            val pipeline = ContractHelpers.buildOrAssume(builder)
            val request = ContractHelpers.addContractSecrets(baseRequest)
            ContractHelpers.awaitResponse(route.start(pipeline, request, options), harness).close()
            val untrusted =
                harness.transport.requests.filter { it.url.host == ContractDefaults.UNTRUSTED_HOST }
            assertTrue(untrusted.isNotEmpty(), "Expected the redirect to the untrusted origin to be followed")
            for (recorded in untrusted) {
                assertRequestCarriesNoSecrets(recorded, secretHeaders, secretQueryParams, plantedSecrets)
            }
        }
    }

    private fun assertRequestCarriesNoSecrets(
        recorded: Request,
        secretHeaders: Set<HttpHeaderName>,
        secretQueryParams: Set<String>,
        plantedSecrets: Set<String>,
    ) {
        val forbiddenHeaders = ContractDefaults.BUILT_IN_SECRET_HEADERS + secretHeaders
        for (header in forbiddenHeaders) {
            assertTrue(
                recorded.headers.values(header).isEmpty(),
                "Secret header '${header.rawName}' leaked to untrusted origin ${recorded.url}",
            )
        }
        val query = recorded.url.query.orEmpty()
        val forbiddenParams = secretQueryParams + ContractDefaults.CONTRACT_SECRET_QUERY
        val presentNames = extractQueryParamNames(query)
        for (param in forbiddenParams) {
            assertFalse(
                presentNames.any { it.equals(param, ignoreCase = true) },
                "Secret query parameter '$param' leaked to untrusted origin ${recorded.url}",
            )
        }
        val allSecrets =
            plantedSecrets +
                setOf(
                    ContractDefaults.CONTRACT_SECRET_VALUE,
                    ContractDefaults.CONTRACT_AUTH_VALUE,
                    ContractDefaults.CONTRACT_COOKIE_VALUE,
                    ContractDefaults.CONTRACT_QUERY_VALUE,
                )
        val headerDump =
            recorded.headers.names().joinToString("\n") { name ->
                "$name: ${recorded.headers.values(name).joinToString(",")}"
            }
        val urlText = recorded.url.toExternalForm()
        for (secret in allSecrets) {
            assertFalse(urlText.contains(secret), "Planted secret '$secret' leaked in URL: $urlText")
            assertFalse(headerDump.contains(secret), "Planted secret '$secret' leaked in headers of $urlText")
        }
    }
}

private fun extractQueryParamNames(query: String): List<String> =
    buildList {
        for (segment in query.split('&')) {
            if (segment.isEmpty()) {
                continue
            }
            val rawName = segment.substringBefore('=')
            add(rawName)
            val decoded =
                try {
                    URLDecoder.decode(rawName, "UTF-8")
                } catch (_: IllegalArgumentException) {
                    rawName
                }
            if (decoded != rawName) {
                add(decoded)
            }
        }
    }
