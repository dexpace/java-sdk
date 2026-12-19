/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.benchmarks

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response

/**
 * Zero-allocation fake [HttpTransport] returning a single pre-built [Response] on every call so
 * the allocation gate measures only pipeline and engine overhead (SD-5).
 *
 * Mirrors the per-attempt contract of the reference transports by calling
 * [TransportFailures.checkBeforeSend], reading [Call.remaining] once, and registering one
 * pre-built [Call.onAbort] hook without allocating any per-call objects of its own.
 */
internal class ZeroAllocHttpTransport(
    private val response: Response,
) : HttpTransport {
    private val abortHook: Runnable = Runnable { }

    override fun execute(
        request: Request,
        call: Call,
    ): Response {
        TransportFailures.checkBeforeSend(call)
        call.remaining()
        call.onAbort(abortHook)
        return response
    }
}
