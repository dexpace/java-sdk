/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.CallSpanLifecycle
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.EngineDriver
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.slf4j.MDC
import org.slf4j.event.Level
import org.slf4j.helpers.NOPMDCAdapter
import org.slf4j.spi.MDCAdapter
import java.io.IOException
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.intrinsics.COROUTINE_SUSPENDED
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.coroutines.resume
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PropagationTest {
    private var originalAdapter: MDCAdapter? = null
    private val customLocal = ThreadLocal<String?>()
    private val secondLocal = ThreadLocal<String?>()
    private val currentSpanLocal = ThreadLocal<Span?>()

    @BeforeTest
    fun setUp() {
        originalAdapter = MDC.getMDCAdapter()
        installBasicMdcAdapter()
        MDC.clear()
        customLocal.remove()
        secondLocal.remove()
        currentSpanLocal.remove()
    }

    @AfterTest
    fun tearDown() {
        MDC.clear()
        customLocal.remove()
        secondLocal.remove()
        currentSpanLocal.remove()
        restoreMdcAdapter(originalAdapter)
    }

    @Test
    fun `custom propagator saves and restores prior thread state on return and throw`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit { customLocal.set("worker-prior") }.get(5, TimeUnit.SECONDS)

            val seenInHook = AtomicReference<String?>()
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .propagate(threadLocalPropagator(customLocal))
                    .onRequest(Position.CALL) { req, _ ->
                        seenInHook.set(customLocal.get())
                        req
                    }
                    .build()

            customLocal.set("caller-ctx")
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()
            assertEquals("caller-ctx", seenInHook.get())
            assertEquals("worker-prior", pool.submit<String?> { customLocal.get() }.get(5, TimeUnit.SECONDS))

            val failingPipeline =
                HttpPipeline.builder(okTransport())
                    .propagate(threadLocalPropagator(customLocal))
                    .onRequest(Position.CALL) { _, _ -> throw IOException("boom") }
                    .build()

            assertFailsWith<ExecutionException> {
                failingPipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS)
            }
            assertEquals("worker-prior", pool.submit<String?> { customLocal.get() }.get(5, TimeUnit.SECONDS))
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `mdc propagates across pool and direct executor and restores prior mdc on return and throw`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit { MDC.put("worker", "keep") }.get(5, TimeUnit.SECONDS)

            val seenReq = AtomicReference<String?>()
            val seenWorker = AtomicReference<String?>()
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { req, _ ->
                        seenReq.set(MDC.get("req"))
                        seenWorker.set(MDC.get("worker"))
                        req
                    }
                    .build()

            MDC.put("req", "42")
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()
            assertEquals("42", seenReq.get())
            assertNull(seenWorker.get())
            val afterNormal = pool.submit<Map<String, String>?> { MDC.getCopyOfContextMap() }.get(5, TimeUnit.SECONDS)
            assertEquals(mapOf("worker" to "keep"), afterNormal)

            // Direct executor preserves caller MDC after segment
            val directSeen = AtomicReference<String?>()
            val directPipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { req, _ ->
                        directSeen.set(MDC.get("req"))
                        MDC.put("req", "mutated-in-hook")
                        req
                    }
                    .build()
            directPipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, Executor(Runnable::run))
                .get(5, TimeUnit.SECONDS)
                .close()
            assertEquals("42", directSeen.get())
            assertEquals("42", MDC.get("req"))

            // Throwing hook still restores worker's prior MDC
            val throwingPipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { _, _ -> throw IOException("hook-fail") }
                    .build()
            assertFailsWith<ExecutionException> {
                throwingPipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS)
            }
            val afterThrow = pool.submit<Map<String, String>?> { MDC.getCopyOfContextMap() }.get(5, TimeUnit.SECONDS)
            assertEquals(mapOf("worker" to "keep"), afterThrow)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `captured mdc snapshot is immutable against later mutations on calling thread`() {
        val gate = CountDownLatch(1)
        val started = CountDownLatch(1)
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit {
                started.countDown()
                gate.await(5, TimeUnit.SECONDS)
            }
            assertTrue(started.await(5, TimeUnit.SECONDS))

            val seen = AtomicReference<String?>()
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { req, _ ->
                        seen.set(MDC.get("req"))
                        req
                    }
                    .build()

            MDC.put("req", "before-send")
            val future = pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool)
            MDC.put("req", "mutated-after-send")
            gate.countDown()

            future.get(5, TimeUnit.SECONDS).close()
            assertEquals("before-send", seen.get())
        } finally {
            gate.countDown()
            pool.shutdownNow()
        }
    }

    @Test
    fun `empty caller mdc clears stale mdc on pooled thread and restores stale mdc on close`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            pool.submit { MDC.put("stale", "1") }.get(5, TimeUnit.SECONDS)

            val seenInHook = AtomicReference<Map<String, String>?>()
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { req, _ ->
                        seenInHook.set(MDC.getCopyOfContextMap())
                        req
                    }
                    .build()

            MDC.clear()
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()

            val observed = seenInHook.get()
            assertTrue(observed == null || observed.isEmpty(), "Expected empty MDC in hook, got $observed")
            assertEquals(
                mapOf("stale" to "1"),
                pool.submit<Map<String, String>?> { MDC.getCopyOfContextMap() }.get(5, TimeUnit.SECONDS),
            )

            // Same guarantee when hook throws
            val failingPipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { _, _ ->
                        assertNull(MDC.get("stale"))
                        throw IOException("boom")
                    }
                    .build()
            assertFailsWith<ExecutionException> {
                failingPipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS)
            }
            assertEquals(
                mapOf("stale" to "1"),
                pool.submit<Map<String, String>?> { MDC.getCopyOfContextMap() }.get(5, TimeUnit.SECONDS),
            )
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `mdc a hook, interceptor or fork leaves behind never outlives the call on a pooled thread`() {
        val pool = Executors.newFixedThreadPool(2)
        // The adapter's map is inheritable, so a thread the pool started during the call would begin with
        // a copy of what the interceptor put there, as a prior context of its own.
        (pool as ThreadPoolExecutor).prestartAllCoreThreads()
        try {
            val threads = CopyOnWriteArrayList<Thread>()
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { req, _ ->
                        MDC.put("hook", "left")
                        req
                    }
                    .intercept(Position.CALL) { req, chain ->
                        threads.add(Thread.currentThread())
                        MDC.put("interceptor", "left")
                        val forked = CountDownLatch(1)
                        val fork =
                            chain.call.fork {
                                threads.add(Thread.currentThread())
                                MDC.put("fork", "left")
                                forked.countDown()
                            }
                        // Awaited by latch, so the pool's other thread runs the fork, not this one.
                        assertTrue(forked.await(5, TimeUnit.SECONDS))
                        fork.get(5, TimeUnit.SECONDS)
                        chain.proceed(req)
                    }
                    .build()
            MDC.clear()
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()

            assertEquals(2, threads.distinct().size, "the fork must have run on a thread of its own")
            val bothBusy = CyclicBarrier(2)
            val leftOver =
                List(2) {
                    pool.submit<Map<String, String>?> {
                        bothBusy.await(5, TimeUnit.SECONDS)
                        MDC.getCopyOfContextMap()
                    }
                }
            for (left in leftOver) {
                assertTrue(left.get(5, TimeUnit.SECONDS).isNullOrEmpty(), "left on a pooled thread: ${left.get()}")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `empty mdc capture shares CapturedContext and returns shared noop scope on empty target thread`() {
        MDC.clear()
        val propagators = arrayOf(MdcPropagator.instance!!)
        val first = CapturedContext.capture(propagators, bindCallSpan = false)
        val second = CapturedContext.capture(propagators, bindCallSpan = false)
        assertSame(first, second)

        val scope1 = first.restore()
        val scope2 = second.restore()
        assertSame(scope1, scope2)
        scope1.close()
        scope2.close()
    }

    @Test
    fun `restore order is mdc first then user propagators in registration order then call span last`() {
        val pool = Executors.newSingleThreadExecutor()
        val bodyThread = Executors.newSingleThreadExecutor()
        try {
            pool.submit {
                MDC.put("stale", "1")
                customLocal.set("worker-custom")
                secondLocal.set("worker-second")
            }.get(5, TimeUnit.SECONDS)

            val traceId = "0123456789abcdef0123456789abcdef"
            val spanId = "0123456789abcdef"
            val orderLog = CopyOnWriteArrayList<String>()
            val callSpan = trackingSpan(traceId, spanId, orderLog)
            val capturedCall = AtomicReference<Call?>()
            val reqHookMdc = AtomicReference<Map<String, String>?>()
            val respHookMdc = AtomicReference<Map<String, String>?>()
            val respHookCustom = AtomicReference<String?>()
            val respHookSpan = AtomicReference<Span?>()

            val p1 =
                recordingPropagator("p1", customLocal, orderLog) {
                    "req=${MDC.get("req")},trace=${MDC.get("trace.id")}"
                }
            val p2 =
                recordingPropagator("p2", secondLocal, orderLog) {
                    "p1=${customLocal.get()},trace=${MDC.get("trace.id")}"
                }
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .propagate(p1)
                    .propagate(p2)
                    .configureCallSpan(fixedSpanLifecycle(callSpan))
                    .configureLoggingSlot(SuspendingSlotStage)
                    .onRequest(Position.CALL) { req, call ->
                        capturedCall.set(call)
                        reqHookMdc.set(MDC.getCopyOfContextMap())
                        req
                    }
                    .onResponse(Position.CALL) { resp, _ ->
                        respHookMdc.set(MDC.getCopyOfContextMap())
                        respHookCustom.set(customLocal.get())
                        respHookSpan.set(currentSpanLocal.get())
                        resp
                    }
                    .build()

            MDC.put("req", "1")
            customLocal.set("user-1")
            secondLocal.set("user-2")

            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()

            assertEquals("1", reqHookMdc.get()?.get("req"))
            assertEquals(traceId, reqHookMdc.get()?.get("trace.id"))
            assertEquals(spanId, reqHookMdc.get()?.get("span.id"))

            assertEquals("1", respHookMdc.get()?.get("req"))
            assertEquals(traceId, respHookMdc.get()?.get("trace.id"))
            assertEquals(spanId, respHookMdc.get()?.get("span.id"))
            assertEquals("user-1", respHookCustom.get())
            assertSame(callSpan, respHookSpan.get())

            val workerMdc = pool.submit<Map<String, String>?> { MDC.getCopyOfContextMap() }.get(5, TimeUnit.SECONDS)
            assertEquals(mapOf("stale" to "1"), workerMdc)
            assertEquals("worker-custom", pool.submit<String?> { customLocal.get() }.get(5, TimeUnit.SECONDS))
            assertEquals("worker-second", pool.submit<String?> { secondLocal.get() }.get(5, TimeUnit.SECONDS))

            verifyBodyWrapperRestoreOrder(bodyThread, capturedCall.get()!!, callSpan, traceId, spanId, orderLog)
        } finally {
            pool.shutdownNow()
            bodyThread.shutdownNow()
        }
    }

    private fun recordingPropagator(
        name: String,
        local: ThreadLocal<String?>,
        orderLog: MutableList<String>,
        contextSummary: () -> String,
    ): ContextPropagator =
        ContextPropagator {
            val value = local.get()
            Restorer {
                orderLog.add("restore:$name(${contextSummary()})")
                val prev = local.get()
                local.set(value)
                ContextScope {
                    orderLog.add("close:$name")
                    if (prev == null) {
                        local.remove()
                    } else {
                        local.set(prev)
                    }
                }
            }
        }

    private fun verifyBodyWrapperRestoreOrder(
        bodyThread: java.util.concurrent.ExecutorService,
        call: Call,
        callSpan: Span,
        traceId: String,
        spanId: String,
        orderLog: MutableList<String>,
    ) {
        orderLog.clear()
        bodyThread.submit {
            MDC.clear()
            MDC.put("body-prior", "yes")
            customLocal.set("body-p1")
            secondLocal.set("body-p2")

            call.context.restore().use {
                assertEquals("1", MDC.get("req"))
                assertEquals(traceId, MDC.get("trace.id"))
                assertEquals(spanId, MDC.get("span.id"))
                assertNull(MDC.get("body-prior"))
                assertEquals("user-1", customLocal.get())
                assertEquals("user-2", secondLocal.get())
                assertSame(callSpan, currentSpanLocal.get())
            }

            assertEquals(mapOf("body-prior" to "yes"), MDC.getCopyOfContextMap())
            assertEquals("body-p1", customLocal.get())
            assertEquals("body-p2", secondLocal.get())
            assertNull(currentSpanLocal.get())
        }.get(5, TimeUnit.SECONDS)

        assertEquals(
            listOf(
                "restore:p1(req=1,trace=null)",
                "restore:p2(p1=user-1,trace=null)",
                "restore:span(p1=user-1,p2=user-2)",
                "close:span",
                "close:p2",
                "close:p1",
            ),
            orderLog.toList(),
        )
    }

    @Test
    fun `blocking send captures no context`() {
        val captures = AtomicInteger(0)
        val pipeline =
            HttpPipeline.builder(okTransport())
                .propagate {
                    captures.incrementAndGet()
                    Restorer { noopContextScope }
                }
                .onRequest(Position.CALL) { req, call ->
                    call.context.restore().close()
                    req
                }
                .build()

        MDC.put("req", "sync-only")
        pipeline.send(sampleRequest()).close()
        assertEquals(0, captures.get())
    }

    @Test
    fun `caller mdc key outside allow-list reaches hook but not default ClientLogger events`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val fakeSlf4j = FakeSlf4jLogger("test.propagation", threshold = Level.INFO)
            val logger = ClientLogger.forTesting(fakeSlf4j)
            val seenInHook = AtomicReference<String?>()

            val pipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { req, _ ->
                        seenInHook.set(MDC.get("session"))
                        logger.atInfo().event("sdk.hook.test").log("running")
                        req
                    }
                    .build()

            MDC.put("session", "planted")
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()

            assertEquals("planted", seenInHook.get())
            assertEquals(1, fakeSlf4j.records.size)
            val keys = fakeSlf4j.records.single().keyValues.map { it.key }
            assertFalse("session" in keys, "Non-allow-listed MDC key leaked into SDK log event: $keys")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `no-backend NOPMDCAdapter is safe on sendAsync`() {
        restoreMdcAdapter(NOPMDCAdapter())
        val pool = Executors.newSingleThreadExecutor()
        try {
            val seen = AtomicReference<Map<String, String>?>()
            val pipeline =
                HttpPipeline.builder(okTransport())
                    .onRequest(Position.CALL) { req, _ ->
                        seen.set(MDC.getCopyOfContextMap())
                        req
                    }
                    .build()

            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()
            assertNull(seen.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `Call NONE context restore and close is a safe noop`() {
        MDC.put("keep", "1")
        customLocal.set("stay")
        Call.NONE.context.restore().use {
            assertEquals("1", MDC.get("keep"))
            assertEquals("stay", customLocal.get())
        }
        assertEquals("1", MDC.get("keep"))
        assertEquals("stay", customLocal.get())
    }

    @Test
    fun `newBuilder preserves registered propagators`() {
        val pool = Executors.newSingleThreadExecutor()
        try {
            val seen = AtomicReference<String?>()
            val base =
                HttpPipeline.builder(okTransport())
                    .propagate(threadLocalPropagator(customLocal))
                    .build()
            val derived =
                base.newBuilder()
                    .onRequest(Position.CALL) { req, _ ->
                        seen.set(customLocal.get())
                        req
                    }
                    .build()

            customLocal.set("inherited")
            derived.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()
            assertEquals("inherited", seen.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `propagator a plugin registers from its install scope is captured and restored`() {
        // CALL-10: a propagator registered through a plugin's install scope is captured on
        // sendAsync like one the application registers.
        val pool = Executors.newSingleThreadExecutor()
        try {
            val seenInHook = AtomicReference<String?>()
            val contextPlugin =
                object : HttpPlugin {
                    override val id: String = "acme.context"

                    override fun install(builder: HttpPipeline.Builder) {
                        builder.propagate(threadLocalPropagator(customLocal))
                        builder.onRequest(Position.CALL) { req, _ ->
                            seenInHook.set(customLocal.get())
                            req
                        }
                    }
                }
            val pipeline = HttpPipeline.builder(okTransport()).install(contextPlugin).build()

            customLocal.set("plugin-ctx")
            pipeline.sendAsync(sampleRequest(), RequestOptions.EMPTY, pool).get(5, TimeUnit.SECONDS).close()
            assertEquals("plugin-ctx", seenInHook.get())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `partial restore failure closes earlier scopes and close failure still closes outer scopes`() {
        val log = CopyOnWriteArrayList<String>()
        val p1 =
            ContextPropagator {
                Restorer {
                    log.add("open:1")
                    ContextScope { log.add("close:1") }
                }
            }
        val failingRestore =
            ContextPropagator {
                Restorer {
                    log.add("open:2-boom")
                    error("restore failed")
                }
            }

        val ctx1 = CapturedContext.capture(arrayOf(p1, failingRestore), bindCallSpan = false)
        assertFailsWith<IllegalStateException> { ctx1.restore() }
        assertEquals(listOf("open:1", "open:2-boom", "close:1"), log.toList())

        log.clear()
        val failingClose =
            ContextPropagator {
                Restorer {
                    log.add("open:2")
                    ContextScope {
                        log.add("close:2-boom")
                        error("close failed")
                    }
                }
            }
        val ctx2 = CapturedContext.capture(arrayOf(p1, failingClose), bindCallSpan = false)
        val scope = ctx2.restore()
        assertFailsWith<IllegalStateException> { scope.close() }
        assertEquals(listOf("open:1", "open:2", "close:2-boom", "close:1"), log.toList())
    }

    private fun threadLocalPropagator(local: ThreadLocal<String?>): ContextPropagator =
        ContextPropagator {
            val captured = local.get()
            Restorer {
                val prev = local.get()
                if (captured == null) {
                    local.remove()
                } else {
                    local.set(captured)
                }
                ContextScope {
                    if (prev == null) {
                        local.remove()
                    } else {
                        local.set(prev)
                    }
                }
            }
        }

    private fun trackingSpan(
        traceId: String,
        spanId: String,
        orderLog: MutableList<String>,
    ): Span =
        object : Span {
            override val isRecording: Boolean = true
            override val traceId: String = traceId
            override val spanId: String = spanId

            override fun setAttribute(
                key: String,
                value: Any,
            ): Span = this

            override fun setError(errorType: String): Span = this

            override fun makeCurrent(): TracingScope {
                orderLog.add("restore:span(p1=${customLocal.get()},p2=${secondLocal.get()})")
                val prev = currentSpanLocal.get()
                currentSpanLocal.set(this)
                return TracingScope {
                    orderLog.add("close:span")
                    if (prev == null) {
                        currentSpanLocal.remove()
                    } else {
                        currentSpanLocal.set(prev)
                    }
                }
            }

            override fun end() = Unit

            override fun end(throwable: Throwable) = Unit
        }

    private fun fixedSpanLifecycle(span: Span): CallSpanLifecycle =
        object : CallSpanLifecycle {
            override fun start(
                call: Call,
                request: Request,
            ): Span = span

            override fun finish(
                span: Span,
                response: Response?,
                error: Throwable?,
            ) = Unit
        }

    private fun okTransport(): HttpTransport =
        HttpTransport { req, _ ->
            Response.builder()
                .request(req)
                .status(Status.OK)
                .protocol(Protocol.HTTP_1_1)
                .build()
        }

    private fun sampleRequest(): Request =
        Request.builder()
            .method(Method.GET)
            .url(URL("https://api.example/propagate"))
            .build()
}

/** Test slot that suspends once and hands resumption back through the call's [EngineDriver] so segment 2 runs. */
private object SuspendingSlotStage : SlotStage {
    override val description: String = "SuspendingTestSlot"

    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        val response = call.descend(nextStage, request, chainAttributes)
        suspendCoroutineUninterceptedOrReturn<Unit> { cont ->
            val driver = cont.context[EngineDriver]!!
            val resumer =
                Thread {
                    driver.dispatch { cont.resume(Unit) }
                }
            resumer.isDaemon = true
            resumer.start()
            COROUTINE_SUSPENDED
        }
        return response
    }
}

private fun restoreMdcAdapter(adapter: MDCAdapter?) {
    val field = MDC::class.java.getDeclaredField("MDC_ADAPTER")
    field.isAccessible = true
    field.set(null, adapter)
}
