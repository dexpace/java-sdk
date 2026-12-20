/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * One execution route through which [HttpPluginContract] drives a call against an [HttpPipeline]
 * (SD-76, SD-78, §6.15).
 *
 * Cancelling the returned [CompletableFuture] MUST cancel the underlying call. Ecosystem adapter
 * suites (coroutines, Reactor, Netty) supply their own [Route] via [HttpPluginContract.routes].
 */
public fun interface Route {
    /** Starts a single call for [request] with [options] through [pipeline]. */
    public fun start(
        pipeline: HttpPipeline,
        request: Request,
        options: RequestOptions,
    ): CompletableFuture<Response>
}

/**
 * Built-in execution routes (`blocking`, `pool`, `direct`, and `virtual-thread` on JDK 21+)
 * managed for one contract invocation.
 */
internal object BuiltInRoutes {
    const val BLOCKING: String = "blocking"
    const val POOL: String = "pool"
    const val DIRECT: String = "direct"
    const val VIRTUAL_THREAD: String = "virtual-thread"

    private const val POOL_THREADS: Int = 16
    private val directExecutor: Executor = Executor { task -> task.run() }
    private val blockingThreadSeq: AtomicInteger = AtomicInteger(0)
    private val poolThreadSeq: AtomicInteger = AtomicInteger(0)

    fun isVirtualThreadSupported(): Boolean =
        try {
            Executors::class.java.getMethod("newVirtualThreadPerTaskExecutor")
            true
        } catch (_: ReflectiveOperationException) {
            false
        }

    fun newVirtualThreadExecutorOrNull(): ExecutorService? =
        try {
            val method = Executors::class.java.getMethod("newVirtualThreadPerTaskExecutor")
            method.invoke(null) as ExecutorService
        } catch (_: ReflectiveOperationException) {
            null
        }

    fun blockingRoute(): Route =
        Route { pipeline, request, options ->
            startBlockingRouteCall(pipeline, request, options)
        }

    fun directRoute(): Route =
        Route { pipeline, request, options ->
            pipeline.sendAsync(request, options, directExecutor)
        }

    fun newPoolExecutor(): ExecutorService =
        Executors.newFixedThreadPool(
            POOL_THREADS,
            ThreadFactory { runnable ->
                Thread(runnable, "plugin-contract-pool-${poolThreadSeq.incrementAndGet()}").apply {
                    isDaemon = true
                }
            },
        )

    fun executorRoute(executor: Executor): Route =
        Route { pipeline, request, options ->
            pipeline.sendAsync(request, options, executor)
        }

    private fun startBlockingRouteCall(
        pipeline: HttpPipeline,
        request: Request,
        options: RequestOptions,
    ): CompletableFuture<Response> {
        val workerRef = AtomicReference<Thread?>(null)
        val cancelledBeforeStart = AtomicBoolean(false)
        val future =
            object : CompletableFuture<Response>() {
                override fun cancel(mayInterruptIfRunning: Boolean): Boolean {
                    val changed = super.cancel(mayInterruptIfRunning)
                    if (changed) {
                        cancelledBeforeStart.set(true)
                        if (mayInterruptIfRunning) {
                            workerRef.get()?.interrupt()
                        }
                    }
                    return changed
                }
            }
        val worker =
            Thread(
                { runBlockingCall(pipeline, request, options, workerRef, cancelledBeforeStart, future) },
                "plugin-contract-blocking-${blockingThreadSeq.incrementAndGet()}",
            )
        worker.isDaemon = true
        workerRef.set(worker)
        worker.start()
        return future
    }

    @Suppress("LongParameterList")
    private fun runBlockingCall(
        pipeline: HttpPipeline,
        request: Request,
        options: RequestOptions,
        workerRef: AtomicReference<Thread?>,
        cancelledBeforeStart: AtomicBoolean,
        future: CompletableFuture<Response>,
    ) {
        if (cancelledBeforeStart.get() || future.isCancelled) {
            workerRef.set(null)
            return
        }
        try {
            val response = pipeline.send(request, options)
            if (!future.complete(response)) {
                closeQuietly(response)
            }
        } catch (t: Throwable) {
            future.completeExceptionally(t)
        } finally {
            workerRef.set(null)
        }
    }

    private fun closeQuietly(response: Response) {
        try {
            response.close()
        } catch (_: Throwable) {
            // Preserve the cancellation/completion outcome.
        }
    }
}
