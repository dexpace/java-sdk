/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import java.net.URL
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

internal object TestExecutors {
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
}
