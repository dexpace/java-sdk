/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.OutboundHeaderPolicy
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.http.HttpRequest
import java.time.Duration
import org.dexpace.sdk.core.http.request.Request as SdkRequest

/**
 * Adapts an SDK [SdkRequest] into a JDK [HttpRequest], delegating outbound header filtering,
 * rejected-header deduplication, and explicit-vs-derived `Content-Type` precedence to
 * [OutboundHeaderPolicy].
 */
internal class RequestAdapter(
    private val logger: ClientLogger,
    droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.ONCE_PER_HEADER,
) {
    private val headerPolicy: OutboundHeaderPolicy =
        OutboundHeaderPolicy(
            restrictedNames = restrictedHeaders,
            droppedHeaderLogging = droppedHeaderLogging,
        )

    /**
     * Adapts [request] into a JDK [HttpRequest]. [responseTimeout] is applied per-request via
     * `HttpRequest.Builder.timeout(...)` when non-null.
     *
     * @throws IllegalArgumentException if [request.method] is [Method.CONNECT] or if
     *         [request.url] fails URI conversion or `HttpRequest.Builder.uri(URI)` refuses it.
     */
    fun adapt(
        request: SdkRequest,
        responseTimeout: Duration?,
    ): HttpRequest {
        val uri = adaptUri(request.url)
        val builder =
            try {
                HttpRequest.newBuilder().uri(uri)
            } catch (_: IllegalArgumentException) {
                // Intentionally omit the native cause: its message can quote the raw URI (XCUT-19).
                throw IllegalArgumentException(
                    "Unsupported request URI (${refusalReason(uri)}): ${safeRedactUrl(request.url)}",
                )
            }
        attachMethod(builder, request)
        headerPolicy.copyHeaders(
            headers = request.headers,
            logger = logger,
            droppedEvent = "transport.jdkhttp.header.dropped",
            rejectedEvent = "transport.jdkhttp.header.rejected",
            rejectedMessage = "JDK rejected header name/value it cannot encode; dropping before dispatch",
        ) { name, value ->
            builder.header(name, value)
        }
        attachDerivedContentType(builder, request)
        responseTimeout?.let { builder.timeout(it) }
        return builder.build()
    }

    private fun adaptUri(url: URL): URI =
        try {
            url.toURI()
        } catch (e: URISyntaxException) {
            // The index counts into the raw URL, which the message does not print.
            val indexPart = if (e.index >= 0) " at index ${e.index} of the unredacted URL" else ""
            // Intentionally omit the native cause: URISyntaxException.message quotes the raw URL (XCUT-19).
            throw IllegalArgumentException(
                "Invalid request URI (${e.reason}$indexPart): ${safeRedactUrl(url)}",
            )
        }

    private fun refusalReason(uri: URI): String =
        if (uri.scheme.equals("http", ignoreCase = true) || uri.scheme.equals("https", ignoreCase = true)) {
            "missing host"
        } else {
            "scheme '${uri.scheme}' is not http or https"
        }

    private fun safeRedactUrl(url: URL): String =
        if (url.host.isNullOrEmpty()) {
            "[malformed url]"
        } else {
            UrlRedactor.redact(url)
        }

    private fun attachDerivedContentType(
        builder: HttpRequest.Builder,
        request: SdkRequest,
    ) {
        val derived = OutboundHeaderPolicy.derivedContentType(request) ?: return
        try {
            builder.header("Content-Type", derived)
        } catch (e: IllegalArgumentException) {
            logger.atVerbose()
                .event("transport.jdkhttp.header.rejected")
                .field("name", "Content-Type")
                .cause(e)
                .log("JDK rejected body-derived Content-Type; sending without it")
        }
    }

    private fun attachMethod(
        builder: HttpRequest.Builder,
        request: SdkRequest,
    ) {
        when (request.method) {
            Method.GET -> builder.GET()
            Method.HEAD -> builder.method("HEAD", HttpRequest.BodyPublishers.noBody())
            Method.TRACE -> builder.method("TRACE", HttpRequest.BodyPublishers.noBody())
            Method.POST -> builder.POST(BodyPublishers.adaptBody(request.body))
            Method.PUT -> builder.PUT(BodyPublishers.adaptBody(request.body))
            Method.DELETE -> builder.method("DELETE", BodyPublishers.adaptBody(request.body))
            Method.PATCH -> builder.method("PATCH", BodyPublishers.adaptBody(request.body))
            Method.OPTIONS -> builder.method("OPTIONS", BodyPublishers.adaptBody(request.body))
            Method.CONNECT -> throw IllegalArgumentException(
                "java.net.http.HttpClient does not support user-issued CONNECT requests. " +
                    "Configure a proxy on the underlying HttpClient instead.",
            )
        }
    }

    internal companion object {
        // Headers the JDK client rejects (`DISALLOWED_HEADERS_SET`) or recomputes for framing.
        internal val restrictedHeaders: Set<String> =
            setOf(
                "connection",
                "content-length",
                "expect",
                "host",
                "transfer-encoding",
                "upgrade",
            )
    }
}
