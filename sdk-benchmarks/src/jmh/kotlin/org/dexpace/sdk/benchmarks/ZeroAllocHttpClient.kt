/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.benchmarks

import org.dexpace.sdk.core.client.HttpClient
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.io.BufferedSource

/**
 * Zero-allocation [ResponseBody] stub used by [ZeroAllocHttpClient] so every response returned in
 * allocation benchmarks carries a body without allocating per call.
 */
internal object ZeroAllocResponseBody : ResponseBody() {
    override fun mediaType(): MediaType? = null

    override fun contentLength(): Long = 0L

    override fun source(): BufferedSource =
        throw UnsupportedOperationException("ZeroAllocResponseBody carries no readable bytes")

    override fun close() {
        // Pre-built singleton stub; nothing to release.
    }
}

/**
 * Zero-allocation fake [HttpClient] returning a single pre-built [Response] on every call so the
 * allocation gate measures only pipeline overhead.
 */
internal class ZeroAllocHttpClient(
    private val response: Response,
) : HttpClient {
    override fun execute(request: Request): Response = response

    override fun execute(
        request: Request,
        options: RequestOptions,
    ): Response = response
}
