/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.dexpace.sdk.core.http.request.FileRequestBody
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.OutboundHeaderPolicy
import org.dexpace.sdk.core.internal.UrlParts
import org.dexpace.sdk.core.http.request.Request as SdkRequest
import org.dexpace.sdk.core.http.request.RequestBody as SdkRequestBody

/**
 * Adapts an SDK [SdkRequest] into OkHttp's [Request].
 *
 * Adaptation steps:
 *  1. URL: refused when it has no authority, so no host (RFC 9110 section 4.2.1), or when a
 *     non-empty authority is paired with a non-empty path not starting with `'/'` (RFC 3986 §3.3
 *     `path-abempty`), which would fuse authority and path on `toExternalForm()`; otherwise
 *     `request.url.toExternalForm()` → `Request.Builder.url(String)`.
 *  2. Headers: copied via [OutboundHeaderPolicy], dropping [restrictedHeaders] (which OkHttp
 *     computes from the body / connection) and logging any header OkHttp's grammar rejects.
 *  3. Method + body: a [FileRequestBody] is wrapped in [FileRequestBodyAdapter]; any other SDK
 *     body is wrapped in [SdkRequestBodyAdapter]. Body-less POST/PUT/PATCH requests receive an
 *     empty zero-length body per [OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent] (TRANSPORT-26).
 *
 * Stateless beyond [headerPolicy]'s bounded dedup set and safe to share across threads.
 */
internal class RequestAdapter(
    private val logger: ClientLogger,
    droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.ONCE_PER_HEADER,
) {
    private val headerPolicy =
        OutboundHeaderPolicy(
            restrictedNames = restrictedHeaders,
            droppedHeaderLogging = droppedHeaderLogging,
        )

    fun adapt(request: SdkRequest): Request {
        val url = request.url
        require(!UrlParts.hasNoAuthority(url)) { "Unsupported request URL (missing host): ${UrlRedactor.redact(url)}" }
        require(!UrlParts.hasFusedAuthorityPath(url)) {
            "Unsupported request URL (authority-bearing path must start with '/'): ${UrlRedactor.redact(url)}"
        }
        val builder = Request.Builder().url(url.toExternalForm())
        headerPolicy.copyHeaders(
            headers = request.headers,
            logger = logger,
            droppedEvent = "transport.okhttp.header.dropped",
            rejectedEvent = "transport.okhttp.header.rejected",
            rejectedMessage = "OkHttp rejected header name/value it cannot encode; dropping before dispatch",
        ) { name, value ->
            builder.addHeader(name, value)
        }
        val methodToken = request.method.method
        val body = request.body
        val explicitContentType = request.headers.get("Content-Type")
        val okhttpBody =
            when {
                body != null -> toOkHttpBody(body, explicitContentType)
                OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(request.method) -> emptyBody
                else -> null
            }
        builder.method(methodToken, okhttpBody)
        return builder.build()
    }

    private fun toOkHttpBody(
        body: SdkRequestBody,
        explicitContentType: String?,
    ): RequestBody =
        when (body) {
            is FileRequestBody -> FileRequestBodyAdapter(body, explicitContentType)
            else -> SdkRequestBodyAdapter(body, explicitContentType)
        }

    private companion object {
        // Headers OkHttp recomputes from the body or connection. `Connection` is intentionally
        // excluded because OkHttp accepts a `Connection: close` hint.
        private val restrictedHeaders: Set<String> =
            setOf(
                "content-length",
                "host",
                "transfer-encoding",
            )

        // Shared zero-length body substituted for a body-less POST/PUT/PATCH (TRANSPORT-26).
        private val emptyBody: RequestBody = ByteArray(0).toRequestBody()
    }
}
