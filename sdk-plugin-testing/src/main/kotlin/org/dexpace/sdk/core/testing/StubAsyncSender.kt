/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executor

/**
 * Test [Sender] whose `sendAsync` returns the future [next] supplies on each call, so a test decides
 * when and how the send completes, or races its completion against a cancel. The blocking [send] is
 * not supported: a test of that path uses [FakeHttpTransport].
 */
public class StubAsyncSender(
    private val next: () -> CompletableFuture<Response>,
) : Sender {
    override fun send(
        request: Request,
        options: RequestOptions,
    ): Response = error("StubAsyncSender answers sendAsync only")

    override fun sendAsync(
        request: Request,
        options: RequestOptions,
        executor: Executor,
    ): CompletableFuture<Response> = next()
}
