/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.async.netty

import io.netty.util.concurrent.DefaultEventExecutor
import io.netty.util.concurrent.EventExecutor
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.plugins.UserAgent
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.dexpace.sdk.plugin.testing.CallDriver
import org.dexpace.sdk.plugin.testing.HttpPluginContract
import org.dexpace.sdk.plugin.testing.PinnedThreadListener
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val SHUTDOWN_TIMEOUT_SECONDS = 30L

/**
 * Runs the full [HttpPluginContract] suite with the Netty [sendNettyFuture] route added (§6.12, §6.15).
 */
class NettyPluginContractTest : HttpPluginContract() {
    private val subject = UserAgent.builder().build()
    private var promiseExecutor: EventExecutor? = null
    private var workerExecutor: ExecutorService? = null

    @BeforeEach
    fun setUp() {
        Io.installProvider(OkioIoProvider)
        promiseExecutor = DefaultEventExecutor()
        workerExecutor =
            Executors.newCachedThreadPool { runnable ->
                Thread(runnable, "netty-contract-worker").apply { isDaemon = true }
            }
    }

    @AfterEach
    fun tearDown() {
        promiseExecutor?.shutdownGracefully(0, 0, TimeUnit.SECONDS)
            ?.await(SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        promiseExecutor = null
        workerExecutor?.shutdownNow()
        workerExecutor = null
    }

    override fun plugin(): HttpPlugin = subject

    override fun callDrivers(): Map<String, CallDriver> =
        mapOf(
            "netty" to
                CallDriver { pipeline, request, options ->
                    val promiseExec = checkNotNull(promiseExecutor) { "promiseExecutor not initialized" }
                    val workerExec = checkNotNull(workerExecutor) { "workerExecutor not initialized" }
                    val nettyFuture = pipeline.sendNettyFuture(request, promiseExec, options, workerExec)
                    bridgeNettyToCompletableFuture(nettyFuture)
                },
        )

    @Test
    fun pinnedThreadListenerIsActiveWhenTracingEnabled() {
        assumeTrue(
            !System.getProperty("jdk.tracePinnedThreads").isNullOrBlank(),
            "Pinning check requires -Djdk.tracePinnedThreads=full",
        )
        assertTrue(
            PinnedThreadListener.isActive(),
            "PinnedThreadListener must be active via test META-INF/services when -Djdk.tracePinnedThreads is set",
        )
    }

    private fun bridgeNettyToCompletableFuture(
        nettyFuture: io.netty.util.concurrent.Future<Response>,
    ): CompletableFuture<Response> {
        val cf = CompletableFuture<Response>()
        nettyFuture.addListener { f ->
            if (f.isCancelled) {
                cf.cancel(false)
            } else if (f.isSuccess) {
                val res = nettyFuture.now
                if (!cf.complete(res)) {
                    res.close()
                }
            } else {
                cf.completeExceptionally(f.cause())
            }
        }
        cf.whenComplete { _, _ ->
            if (cf.isCancelled && !nettyFuture.isDone) {
                nettyFuture.cancel(true)
            }
        }
        return cf
    }
}
