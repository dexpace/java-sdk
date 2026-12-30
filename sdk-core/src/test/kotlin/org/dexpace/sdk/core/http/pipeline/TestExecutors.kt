/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal object TestExecutors {
    private const val FAILSAFE_SECONDS: Long = 10L
    private val directExecutor = Executor { command -> command.run() }

    fun virtualThreadExecutorOrNull(): ExecutorService? =
        try {
            val method = Executors::class.java.getMethod("newVirtualThreadPerTaskExecutor")
            method.invoke(null) as ExecutorService
        } catch (_: ReflectiveOperationException) {
            null
        }

    fun isVirtualThread(thread: Thread): Boolean =
        try {
            val method = Thread::class.java.getMethod("isVirtual")
            method.invoke(thread) as Boolean
        } catch (_: ReflectiveOperationException) {
            false
        }

    fun invokeOrTimeoutIfSupported(
        future: CompletableFuture<*>,
        timeout: Long,
        unit: TimeUnit,
    ): Boolean =
        try {
            val method =
                CompletableFuture::class.java.getMethod(
                    "orTimeout",
                    Long::class.javaPrimitiveType,
                    TimeUnit::class.java,
                )
            method.invoke(future, timeout, unit)
            true
        } catch (_: ReflectiveOperationException) {
            false
        }

    fun sampleRequest(path: String = "/test"): Request =
        Request.builder().method(Method.GET).url(URL("https://api.example$path")).build()

    fun okResponse(
        req: Request,
        body: CloseCountingResponseBody = CloseCountingResponseBody.ofText("ok"),
    ): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .body(body)
            .build()

    /**
     * Runs [block] once per driver: labelled `sync`, `send` calls [HttpPipeline.send]; labelled
     * `async`, it awaits [HttpPipeline.sendAsync] on a direct executor with a failsafe bound and
     * rethrows a failure's cause rather than its [ExecutionException].
     */
    fun forEachDriver(block: (send: (HttpPipeline, Request) -> Response, label: String) -> Unit) {
        block({ pipeline, req -> pipeline.send(req) }, "sync")
        block(::sendAsync, "async")
    }

    /** The `async` driver of [forEachDriver], for what only an asynchronous call does. */
    fun sendAsync(
        pipeline: HttpPipeline,
        request: Request,
    ): Response =
        try {
            pipeline
                .sendAsync(request, RequestOptions.EMPTY, directExecutor)
                .get(FAILSAFE_SECONDS, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        }

    /**
     * An Auth whose authenticator answers with [stage]. A blocking caller, or an interceptor's `proceed`,
     * waits for a stage only here: it runs the transport's exchange itself.
     */
    fun authAwaiting(stage: (Request) -> CompletionStage<Request>): Auth =
        Auth.builder()
            .addAuthenticator(
                object : Authenticator {
                    override val scheme: String = "staged"

                    override fun authenticate(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): Request = error("authenticateAsync answers")

                    override fun authenticateAsync(
                        request: Request,
                        call: Call,
                        scopes: List<String>,
                    ): CompletionStage<Request> = stage(request)
                },
            ).defaultSecurity(SecurityRequirement.of("staged"))
            .build()
}

/** An executor whose thread stays busy until [runQueued]. */
internal class BusyExecutor : Executor {
    private val queue = ArrayDeque<Runnable>()

    override fun execute(command: Runnable) {
        queue.addLast(command)
    }

    fun runQueued() {
        while (true) {
            (queue.removeFirstOrNull() ?: return).run()
        }
    }
}
