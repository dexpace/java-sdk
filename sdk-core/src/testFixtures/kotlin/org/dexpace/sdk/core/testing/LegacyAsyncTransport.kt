/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage

/**
 * A non-blocking transport interface as a library compiled with `-jvm-default=disable` ships it: its
 * [executeAsync] is abstract in bytecode, and an implementing class gets a bridge to the body.
 */
public interface LegacyAsyncTransport : HttpTransport {
    override fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response>? = CompletableFuture()
}
