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
import org.dexpace.sdk.core.internal.UrlSyntax
import java.lang.reflect.InvocationTargetException
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.net.http.HttpRequest
import java.time.Duration
import org.dexpace.sdk.core.http.request.Request as SdkRequest

/**
 * Adapts an SDK [SdkRequest] into a JDK [HttpRequest], delegating outbound header filtering,
 * rejected-header deduplication, and explicit-vs-derived `Content-Type` precedence to
 * [OutboundHeaderPolicy], and validating/redacting request URLs per SD-29 (#560, M16).
 */
internal class RequestAdapter(
    private val logger: ClientLogger,
    droppedHeaderLogging: DroppedHeaderLogging = DroppedHeaderLogging.WARN_ONCE_PER_HEADER,
) {
    private val headerPolicy =
        OutboundHeaderPolicy(
            restrictedNames = RESTRICTED_HEADERS,
            droppedHeaderLogging = droppedHeaderLogging,
        )

    /**
     * Adapts [request] into a JDK [HttpRequest]. [requestTimeout] is applied per-request via
     * `HttpRequest.Builder.timeout(...)` when non-null, which the transport passes on JDK 11-15 only.
     *
     * @throws IllegalArgumentException if [request.method] is [Method.CONNECT] or if
     *         [request.url] fails URI conversion, has a non-HTTP(S) scheme, has no host, pairs an
     *         authority with a non-slash path, carries an embedded delimiter (`'?'`, `'#'`, `'/'`,
     *         or `'\\'`) in its authority, or has a port above 65535. The message names the reason
     *         and the URL only through [UrlRedactor.origin], with no native cause (SD-29, XCUT-19).
     */
    fun adapt(
        request: SdkRequest,
        requestTimeout: Duration?,
    ): HttpRequest {
        val uri = adaptUri(request.url)
        val builder =
            try {
                HttpRequest.newBuilder().uri(uri)
            } catch (_: IllegalArgumentException) {
                // Intentionally omit the native cause: its message can quote the raw URI (XCUT-19).
                throw IllegalArgumentException(
                    "Unsupported request URI (${refusalReason(uri)}): ${UrlRedactor.origin(request.url)}",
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
        requestTimeout?.let { builder.timeout(it) }
        return builder.build()
    }

    private fun adaptUri(url: URL): URI {
        require(UrlSyntax.isHttpScheme(url.protocol)) {
            "Unsupported request URI (scheme '${url.protocol}' is not http or https): ${UrlRedactor.origin(url)}"
        }
        // Before the re-parse: a URL with no authority whose path starts `//` re-parses with a host,
        // an authority paired with a non-slash path fuses into a different authority on `toURI()`,
        // and authority-embedded delimiters split or terminate the authority early.
        UrlSyntax.requireValidAuthorityAndPath(url, "URI")
        val uri =
            try {
                url.toURI()
            } catch (e: URISyntaxException) {
                // The index counts into the raw URL, which the message does not print.
                val indexPart = if (e.index >= 0) " at index ${e.index} of the unredacted URL" else ""
                // Intentionally omit the native cause: URISyntaxException.message quotes the raw URL (XCUT-19).
                throw IllegalArgumentException(
                    "Invalid request URI (${e.reason}$indexPart): ${UrlRedactor.origin(url)}",
                )
            }
        // `HttpRequest.Builder.uri` also rejects a URI with no host, with the same message once
        // caught, but `canSend` refuses by this predicate, and TRANSPORT-38 has the two agree.
        require(uri.host != null) { "Unsupported request URI (missing host): ${UrlRedactor.origin(url)}" }
        require(uri.port <= MAX_PORT) {
            "Unsupported request URI (port ${uri.port} out of range): ${UrlRedactor.origin(url)}"
        }
        return uri
    }

    private fun refusalReason(uri: URI): String =
        if (UrlSyntax.isHttpScheme(uri.scheme)) {
            "missing host"
        } else {
            "scheme '${uri.scheme}' is not http or https"
        }

    private fun attachDerivedContentType(
        builder: HttpRequest.Builder,
        request: SdkRequest,
    ) {
        val derived = OutboundHeaderPolicy.fallbackBodyContentType(request) ?: return
        try {
            builder.header("Content-Type", derived)
        } catch (e: IllegalArgumentException) {
            logger.atDebug()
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
            Method.HEAD -> attachHead(builder)
            Method.TRACE -> builder.method("TRACE", HttpRequest.BodyPublishers.noBody())
            Method.POST -> builder.POST(JdkRequestBodyAdapter.adaptBody(request.body))
            Method.PUT -> builder.PUT(JdkRequestBodyAdapter.adaptBody(request.body))
            Method.DELETE ->
                if (request.body == null) {
                    builder.DELETE()
                } else {
                    builder.method("DELETE", JdkRequestBodyAdapter.adaptBody(request.body))
                }
            Method.PATCH -> builder.method("PATCH", JdkRequestBodyAdapter.adaptBody(request.body))
            Method.OPTIONS -> builder.method("OPTIONS", JdkRequestBodyAdapter.adaptBody(request.body))
            Method.CONNECT -> throw IllegalArgumentException(
                "java.net.http.HttpClient does not support user-issued CONNECT requests. " +
                    "Configure a proxy on the underlying HttpClient instead.",
            )
        }
    }

    private fun attachHead(builder: HttpRequest.Builder) {
        val method = HEAD_METHOD
        if (method != null) {
            try {
                method.invoke(builder)
                return
            } catch (e: InvocationTargetException) {
                throw e.cause ?: e
            }
        }
        builder.method("HEAD", HttpRequest.BodyPublishers.noBody())
    }

    internal companion object {
        private const val MAX_PORT: Int = 65535

        /** `HttpRequest.Builder.HEAD()` added in JDK 18; `null` on JDK 11–17. */
        private val HEAD_METHOD: java.lang.reflect.Method? =
            try {
                HttpRequest.Builder::class.java.getMethod("HEAD")
            } catch (_: NoSuchMethodException) {
                null
            }

        // Headers the JDK client rejects (`DISALLOWED_HEADERS_SET`) or recomputes for framing.
        @get:JvmSynthetic
        internal val RESTRICTED_HEADERS: Set<String> =
            setOf(
                "connection",
                "content-length",
                "expect",
                "host",
                "transfer-encoding",
                "upgrade",
            )

        /**
         * Returns `true` when [url] has an ASCII `http` or `https` scheme, a valid authority/path
         * boundary, converts cleanly to [URI] with a non-null host, and carries a port of at most
         * 65535 (SD-29, TRANSPORT-38).
         */
        @JvmSynthetic
        internal fun canSend(url: URL): Boolean {
            if (!UrlSyntax.isHttpScheme(url.protocol) || UrlSyntax.hasMalformedAuthorityOrPath(url)) {
                return false
            }
            val uri =
                try {
                    url.toURI()
                } catch (_: URISyntaxException) {
                    return false
                }
            return uri.host != null && uri.port <= MAX_PORT
        }
    }
}
