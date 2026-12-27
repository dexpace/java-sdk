/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.effectiveSecretQueryParamNames
import org.dexpace.sdk.core.http.pipeline.CallSpanLifecycle
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlSyntax
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.net.URL

private const val HTTP_ERROR_STATUS_THRESHOLD: Int = 400
private const val ATTEMPT_SPAN_ATTR_CAPACITY: Int = 6

/**
 * Call-span lifecycle registered by [Tracing] (SD-62, OBS-20, OBS-30, OBS-34).
 *
 * Opens one call span named `operationName ?: "HTTP <method>"` with empty initial attributes so
 * OpenTelemetry adapters classify it as `INTERNAL` rather than `CLIENT`. Tracer exceptions are
 * never swallowed (OBS-20 / OBS-30).
 */
internal class TracingCallSpanLifecycle(
    private val tracer: Tracer,
) : CallSpanLifecycle {
    override fun start(
        call: Call,
        request: Request,
    ): Span {
        val name = call.options.operationName ?: "HTTP ${request.method.name}"
        return tracer.startSpan(name, emptyMap())
    }

    override fun finish(
        span: Span,
        response: Response?,
        error: Throwable?,
    ) {
        if (error != null) {
            span.setError(errorTypeOf(error))
            span.end(error)
        } else if (response != null && response.status.code >= HTTP_ERROR_STATUS_THRESHOLD) {
            span.setError(response.status.code.toString())
            span.end()
        } else {
            span.end()
        }
    }
}

/**
 * Runtime slot stage installed by [Tracing] (SD-62, OBS-20, OBS-30, OBS-34, OBS-44).
 *
 * Wraps the inner [Logging] slot (when installed) and the transport so each attempt has a child
 * span that downstream structured logging can correlate via [Call.activeAttemptSpan].
 */
internal class TracingStage(
    private val tracer: Tracer,
) : SlotStage {
    override val description: String = "tracer=${tracer.javaClass.simpleName}"

    override fun isActiveFor(
        call: Call,
        chainAttributes: ChainAttributes?,
    ): Boolean = true

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        val plan = call.requirePlan()
        val secretQueryParams = call.effectiveSecretQueryParamNames()
        val redactedUrl =
            UrlRedactor.redactPreNormalized(request.url, plan.allowedQueryParameterNames, secretQueryParams)
        val span = startAttemptSpan(tracer, request, call, redactedUrl)
        var spanEnded = false
        var received: Response? = null
        call.activeAttemptSpan = span
        try {
            val response = call.descend(nextStage, request, chainAttributes)
            received = response
            span.setAttribute("http.response.status_code", response.status.code)
            val statusCode = response.status.code
            if (statusCode >= HTTP_ERROR_STATUS_THRESHOLD) {
                span.setError(statusCode.toString())
            }
            call.activeAttemptSpan = null
            spanEnded = true
            span.end()
            return response
        } catch (t: Throwable) {
            call.activeAttemptSpan = null
            val toThrow = closeSuppressing(received, t)
            if (!spanEnded) {
                span.setError(errorTypeOf(toThrow))
                span.end(toThrow)
            }
            throw toThrow
        }
    }
}

private fun startAttemptSpan(
    tracer: Tracer,
    request: Request,
    call: Call,
    redactedUrl: String,
): Span {
    val attrs = LinkedHashMap<String, Any>(ATTEMPT_SPAN_ATTR_CAPACITY)
    attrs["http.request.method"] = request.method.name
    attrs["url.full"] = redactedUrl
    // Omit server.address and server.port whenever the URL or its host is malformed or
    // credential-shaped so secrets never leak into span attributes (OBS-44, XCUT-19, TRUST-5).
    if (redactedUrl != UrlRedactor.MALFORMED) {
        appendServerAddressAttributes(attrs, request.url)
    }
    attrs["attempt"] = call.attempt
    attrs["hop"] = call.hop
    return tracer.startSpan(request.method.name, attrs)
}

@OptIn(InternalDexpaceApi::class)
private fun appendServerAddressAttributes(
    attrs: MutableMap<String, Any>,
    url: URL,
) {
    val host = url.host
    if (UrlSyntax.hasMalformedAuthorityOrPath(url) || host.isNullOrEmpty()) {
        return
    }
    if (UrlSyntax.hasAuthorityDelimiter(host) || !isSafeServerHost(host)) {
        return
    }
    val address = stripIpv6Brackets(host)
    if (address.isEmpty()) {
        return
    }
    attrs["server.address"] = address
    val port = if (url.port != -1) url.port else url.defaultPort
    if (port > 0) {
        attrs["server.port"] = port
    }
}

@OptIn(InternalDexpaceApi::class)
private fun isSafeServerHost(host: String): Boolean =
    if (host[0] == '[') {
        host.endsWith(']') && !UrlSyntax.hasInvalidAuthorityColon(host, 0, host.length)
    } else {
        '@' !in host && ':' !in host && '[' !in host && ']' !in host
    }

private fun stripIpv6Brackets(host: String): String =
    if (host.startsWith('[') && host.endsWith(']') && host.length > 2) {
        host.substring(1, host.length - 1)
    } else {
        host
    }
