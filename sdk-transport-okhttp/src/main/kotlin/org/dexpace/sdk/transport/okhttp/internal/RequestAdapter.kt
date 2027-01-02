/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.OutboundHeaderPolicy
import org.dexpace.sdk.core.internal.UrlSyntax
import org.dexpace.sdk.core.http.request.Request as SdkRequest

/**
 * Adapts an SDK [SdkRequest] into OkHttp's [Request].
 *
 * Adaptation steps:
 *  1. URL: validated via [UrlSyntax.requireValidAuthorityAndPath] (rejecting missing authority for
 *     `http`/`https`, fused authority+non-slash path, and authority-embedded delimiters
 *     `?`/`#`/`/`/`\`, whitespace, or control characters), then parsed via
 *     `url.toExternalForm().toHttpUrl()` so `ws:`/`wss:` are rejected identically to
 *     [org.dexpace.sdk.transport.okhttp.OkHttpTransport.canSend]. Any [IllegalArgumentException]
 *     from OkHttp is rethrown with only [UrlRedactor.origin] and no native cause (TRANSPORT-38,
 *     XCUT-19).
 *  2. Headers: copied via [OutboundHeaderPolicy], dropping [RESTRICTED_HEADERS] (which OkHttp
 *     computes from the body / connection) and logging any header OkHttp's grammar rejects. When
 *     [sendIdentityAcceptEncoding] is `true` (SDK-managed clients only; caller-supplied clients are
 *     left untouched) and the request sets no `Accept-Encoding`, adds `Accept-Encoding: identity`
 *     so OkHttp does not add `gzip` and inflate responses behind the pipeline's back (TRANSPORT-39).
 *  3. Method + body: an SDK body is wrapped in [SdkRequestBodyAdapter]. Body-less POST/PUT/PATCH
 *     requests receive an empty zero-length body per
 *     [OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent] (TRANSPORT-26).
 *
 * Stateless beyond [headerPolicy]'s bounded dedup set and safe to share across threads.
 */
internal class RequestAdapter(
    private val logger: ClientLogger,
    droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER,
    private val sendIdentityAcceptEncoding: Boolean = false,
) {
    private val headerPolicy =
        OutboundHeaderPolicy(
            restrictedNames = RESTRICTED_HEADERS,
            droppedHeaderLogging = droppedHeaderLogging,
        )

    fun adapt(request: SdkRequest): Request {
        val url = request.url
        UrlSyntax.requireValidAuthorityAndPath(url, "URL")
        val builder =
            try {
                // Parse via toHttpUrl() rather than Request.Builder.url(String), which silently
                // rewrites ws:/wss: to http:/https: and would disagree with canSend (TRANSPORT-38).
                val httpUrl = url.toExternalForm().toHttpUrl()
                Request.Builder().url(httpUrl)
            } catch (_: IllegalArgumentException) {
                // Intentionally omit the native cause: its message can quote unredacted URL parts (XCUT-19).
                throw IllegalArgumentException("Invalid request URL: ${UrlRedactor.origin(url)}")
            }
        headerPolicy.copyHeaders(
            headers = request.headers,
            logger = logger,
            droppedEvent = "transport.okhttp.header.dropped",
            rejectedEvent = "transport.okhttp.header.rejected",
            rejectedMessage = "OkHttp rejected header name/value it cannot encode; dropping before dispatch",
        ) { name, value ->
            builder.addHeader(name, value)
        }
        if (sendIdentityAcceptEncoding && request.headers.get("Accept-Encoding") == null) {
            builder.header("Accept-Encoding", "identity")
        }
        val methodToken = request.method.name
        val body = request.body
        val explicitContentType = request.headers.get("Content-Type")
        val okhttpBody =
            when {
                body != null -> SdkRequestBodyAdapter(body, explicitContentType)
                OutboundHeaderPolicy.requiresEmptyBodyWhenAbsent(request.method) -> EMPTY_BODY
                else -> null
            }
        builder.method(methodToken, okhttpBody)
        return builder.build()
    }

    private companion object {
        // Headers OkHttp recomputes from the body or connection. `Connection` is intentionally
        // excluded because OkHttp accepts a `Connection: close` hint.
        private val RESTRICTED_HEADERS: Set<String> =
            setOf(
                "content-length",
                "host",
                "transfer-encoding",
            )

        // Shared zero-length body substituted for a body-less POST/PUT/PATCH (TRANSPORT-26).
        private val EMPTY_BODY: RequestBody = ByteArray(0).toRequestBody()
    }
}
