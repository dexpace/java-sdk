/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseHandler
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Timeout
import java.lang.reflect.InvocationTargetException
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import java.lang.reflect.Method as JavaMethod

/**
 * JDK 9's `CompletableFuture.completeAsync` completes through a package-private path that no
 * `complete` override sees, so it must abort the call like every other external completion
 * (ASYNC-3, PIPE-42). The method is absent from JDK 8, so these rows run where it exists:
 * `testOnJdk21` runs them on JDK 21.
 */
@Timeout(30)
class CompleteAsyncAbortTest {
    private val request = Request.builder().method(Method.GET).url(URL("https://api.example/c")).build()
    private val direct = Executor { it.run() }

    private fun ok(body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("ok")): Response =
        Response.builder().request(request).status(Status.OK).protocol(Protocol.HTTP_1_1).body(body).build()

    private fun completeAsyncMethod(): JavaMethod {
        val method =
            runCatching {
                CompletableFuture::class.java.getMethod("completeAsync", Supplier::class.java, Executor::class.java)
            }.getOrNull()
        assumeTrue(method != null, "CompletableFuture.completeAsync needs JDK 9+")
        return method!!
    }

    private fun <T> completeAsync(
        future: CompletableFuture<T>,
        value: T,
    ) {
        completeAsyncMethod().invoke(future, Supplier { value }, direct)
    }

    @Test
    fun `completeAsync on sendAsync's future aborts the in-flight call and closes the late response`() {
        completeAsyncMethod()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val aborts = AtomicInteger()
            val stage = CompletableFuture<Response>()
            val registered = CountDownLatch(1)
            val transport =
                FakeHttpTransport(nonBlocking = true).enqueueHandler { _, call ->
                    call.onAbort { aborts.incrementAndGet() }
                    registered.countDown()
                    stage
                }
            val future = HttpPipeline.builder(transport).executor(pool).build().sendAsync(request)
            assertTrue(registered.await(5, TimeUnit.SECONDS))

            completeAsync(future, ok())

            assertEquals(1, aborts.get(), "completeAsync must fire onAbort once")
            val late = CloseCountingResponseBody.ofText("late")
            stage.complete(ok(late))
            pool.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, late.closeCount, "the response the call produced late must be closed")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `completeAsync on a handler future aborts the call under it`() {
        completeAsyncMethod()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val aborts = AtomicInteger()
            val registered = CountDownLatch(1)
            val transport =
                FakeHttpTransport(nonBlocking = true).enqueueHandler { _, call ->
                    call.onAbort { aborts.incrementAndGet() }
                    registered.countDown()
                    CompletableFuture<Response>()
                }
            val pipeline = HttpPipeline.builder(transport).executor(pool).build()
            val future = pipeline.sendAsync(request, ResponseHandler { it.status.code })
            assertTrue(registered.await(5, TimeUnit.SECONDS))

            completeAsync(future, 0)

            pool.submit {}.get(5, TimeUnit.SECONDS)
            assertEquals(1, aborts.get(), "completeAsync on the handler future must abort the call")
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `a virtual-machine error from completeAsync's supplier fails the future and leaves the task`() {
        // PIPE-57: the error completes the future and is rethrown on the thread that caught it, here
        // the direct executor's, the caller's, rather than only recorded in the future. One row per
        // future the SDK returns: a default Sender's task, an engine call's and a handler's.
        completeAsyncMethod()
        val senderPool = Executors.newSingleThreadExecutor()
        val pipelinePool = Executors.newSingleThreadExecutor()
        try {
            val started = CountDownLatch(1)
            val task =
                Sender { _, _ ->
                    started.countDown()
                    Thread.sleep(TimeUnit.SECONDS.toMillis(20))
                    ok()
                }.sendAsync(request, RequestOptions.EMPTY, senderPool)
            assertTrue(started.await(5, TimeUnit.SECONDS))
            assertSupplierErrorFailsAndLeaves(task, "a default Sender's task")

            val registered = CountDownLatch(2)
            val transport =
                FakeHttpTransport(nonBlocking = true).apply {
                    repeat(2) {
                        enqueueHandler { _, _ ->
                            registered.countDown()
                            CompletableFuture<Response>()
                        }
                    }
                }
            val pipeline = HttpPipeline.builder(transport).executor(pipelinePool).build()
            val call = pipeline.sendAsync(request)
            val handled = pipeline.sendAsync(request, ResponseHandler { it.status.code })
            assertTrue(registered.await(5, TimeUnit.SECONDS))
            assertSupplierErrorFailsAndLeaves(call, "an engine call's future")
            assertSupplierErrorFailsAndLeaves(handled, "a handler's future")
        } finally {
            senderPool.shutdownNow()
            pipelinePool.shutdownNow()
        }
    }

    private fun assertSupplierErrorFailsAndLeaves(
        future: CompletableFuture<*>,
        row: String,
    ) {
        val overflow = InternalError("supplier failed")

        val thrown =
            runCatching {
                completeAsyncMethod().invoke(future, Supplier<Any> { throw overflow }, direct)
            }.exceptionOrNull()

        assertSame(overflow, (thrown as? InvocationTargetException)?.targetException, "$row: thrown $thrown")
        assertTrue(future.isCompletedExceptionally, "$row: the future must fail")
        assertSame(overflow, runCatching { future.getNow(null) }.exceptionOrNull()?.cause, row)
    }

    @Test
    fun `completeAsync on a default Sender sendAsync interrupts the running send`() {
        completeAsyncMethod()
        val pool = Executors.newSingleThreadExecutor()
        try {
            val started = CountDownLatch(1)
            val interrupted = CountDownLatch(1)
            val sender =
                Sender { _, _ ->
                    started.countDown()
                    try {
                        Thread.sleep(TimeUnit.SECONDS.toMillis(20))
                    } catch (_: InterruptedException) {
                        interrupted.countDown()
                    }
                    ok()
                }
            val future = sender.sendAsync(request, RequestOptions.EMPTY, pool)
            assertTrue(started.await(5, TimeUnit.SECONDS))

            completeAsync(future, ok())

            assertTrue(interrupted.await(5, TimeUnit.SECONDS), "completeAsync must interrupt the running send")
        } finally {
            pool.shutdownNow()
        }
    }
}
