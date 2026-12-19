/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.pipeline.CallPlan
import org.dexpace.sdk.core.http.pipeline.CallSpanLifecycle
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.HeaderValueRedactor
import org.dexpace.sdk.core.instrumentation.LoggingEvent
import org.dexpace.sdk.core.instrumentation.MdcPropagator
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.closeQuietly
import java.io.IOException

private const val NANOS_PER_MILLI_DOUBLE: Double = 1_000_000.0
private const val HTTP_ERROR_STATUS_THRESHOLD: Int = 400
private const val REDACTED_HEADER_VALUE: String = "REDACTED"

/**
 * Call-span lifecycle registered by [Logging] when a [Tracer] is configured (SD-62, OBS-20,
 * OBS-30, OBS-34).
 *
 * Opens one call span named `operationName ?: "HTTP <method>"` with empty initial attributes so
 * OpenTelemetry adapters classify it as `INTERNAL` rather than `CLIENT`. Tracer exceptions are
 * never swallowed (OBS-20 / OBS-30).
 */
internal class LoggingCallSpanLifecycle(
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
 * Runtime slot stage installed by [Logging] (SD-62, SD-64, OBS-17, OBS-18, OBS-20, OBS-34,
 * OBS-39, OBS-45, OBS-46, TRUST-5).
 */
internal class LoggingStage(
    private val plugin: Logging,
) : SlotStage {
    override val description: String =
        "level=${plugin.level}, tracer=${if (plugin.tracer != null) "configured" else "none"}"

    override fun isActiveFor(
        call: Call,
        chainAttributes: ChainAttributes?,
    ): Boolean {
        if (plugin.tracer != null) {
            return true
        }
        return resolveEffectiveLevel(plugin.level, call, chainAttributes) != HttpLogLevel.NONE
    }

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        val effectiveLevel = resolveEffectiveLevel(plugin.level, call, chainAttributes)
        val plan = call.requirePlan()
        val logger = plugin.effectiveLogger()
        val redactedUrl = UrlRedactor.redact(request.url, plugin.allowedQueryParamNames, plan.secretQueryParamNames)
        val attemptSpan = plugin.tracer?.let { startAttemptSpan(it, request, call, redactedUrl) }
        val startNanos = if (effectiveLevel != HttpLogLevel.NONE) call.clock.monotonic() else 0L
        var spanEnded = false
        var receivedResponse: Response? = null
        var downstreamFailed = false
        try {
            if (effectiveLevel != HttpLogLevel.NONE && logger != null) {
                withOptionalSpanScope(attemptSpan) {
                    emitRequestEvent(logger, request, redactedUrl, plan, plugin)
                }
            }
            val response =
                try {
                    call.descend(nextStage, request, chainAttributes)
                } catch (t: Throwable) {
                    downstreamFailed = true
                    throw t
                }
            receivedResponse = response
            if (effectiveLevel != HttpLogLevel.NONE && logger != null) {
                val elapsedMs = elapsedMillis(call.clock, startNanos)
                withOptionalSpanScope(attemptSpan) {
                    emitResponseEvent(logger, request, response, redactedUrl, elapsedMs, plan, plugin)
                }
            }
            if (attemptSpan != null) {
                spanEnded = true
                finishAttemptSpan(attemptSpan, response)
            }
            return response
        } catch (t: Throwable) {
            handleAttemptFailure(
                call = call,
                request = request,
                redactedUrl = redactedUrl,
                effectiveLevel = effectiveLevel,
                logger = logger,
                startNanos = startNanos,
                receivedResponse = receivedResponse,
                downstreamFailed = downstreamFailed,
                attemptSpan = attemptSpan,
                spanEnded = spanEnded,
                error = t,
            )
            throw t
        }
    }

    @Suppress("LongParameterList")
    private fun handleAttemptFailure(
        call: Call,
        request: Request,
        redactedUrl: String,
        effectiveLevel: HttpLogLevel,
        logger: ClientLogger?,
        startNanos: Long,
        receivedResponse: Response?,
        downstreamFailed: Boolean,
        attemptSpan: Span?,
        spanEnded: Boolean,
        error: Throwable,
    ) {
        if (receivedResponse != null) {
            closeQuietly(receivedResponse)
        }
        if (downstreamFailed && effectiveLevel != HttpLogLevel.NONE && logger != null) {
            val elapsedMs = elapsedMillis(call.clock, startNanos)
            withOptionalSpanScope(attemptSpan) {
                emitFailureEvent(logger, request, redactedUrl, error, elapsedMs)
            }
        }
        if (attemptSpan != null && !spanEnded) {
            attemptSpan.setError(errorTypeOf(error))
            attemptSpan.end(error)
        }
    }
}

/**
 * Resolves the effective log level for [call] (SD-64, SD-52, OBS-46, CALL-13).
 *
 * Base level comes from `call.options.attribute(Logging.LEVEL)` or else [pluginLevel]. A chain
 * attribute set by an upstream interceptor applies only when strictly lower than the base. Side
 * calls are capped at [HttpLogLevel.HEADERS].
 */
internal fun resolveEffectiveLevel(
    pluginLevel: HttpLogLevel,
    call: Call,
    chainAttributes: ChainAttributes?,
): HttpLogLevel {
    val base = call.options.attribute(Logging.LEVEL) ?: pluginLevel
    val chainLevel = chainAttributes?.get(Logging.LEVEL)
    var effective =
        if (chainLevel != null && chainLevel.ordinal < base.ordinal) {
            chainLevel
        } else {
            base
        }
    if (call.isSideCall && effective.ordinal > HttpLogLevel.HEADERS.ordinal) {
        effective = HttpLogLevel.HEADERS
    }
    return effective
}

private const val ATTEMPT_SPAN_ATTR_CAPACITY: Int = 6

private fun startAttemptSpan(
    tracer: Tracer,
    request: Request,
    call: Call,
    redactedUrl: String,
): Span {
    val attrs = LinkedHashMap<String, Any>(ATTEMPT_SPAN_ATTR_CAPACITY)
    attrs["http.request.method"] = request.method.name
    attrs["url.full"] = redactedUrl
    val url = request.url
    val host = url.host
    if (!host.isNullOrEmpty()) {
        attrs["server.address"] = host
    }
    val port = if (url.port != -1) url.port else url.defaultPort
    if (port > 0) {
        attrs["server.port"] = port
    }
    attrs["attempt"] = call.attempt
    attrs["hop"] = call.hop
    return tracer.startSpan("http ${request.method.name}", attrs)
}

private fun finishAttemptSpan(
    span: Span,
    response: Response,
) {
    val statusCode = response.status.code
    span.setAttribute("http.response.status_code", statusCode)
    if (statusCode >= HTTP_ERROR_STATUS_THRESHOLD) {
        span.setError(statusCode.toString())
    }
    span.end()
}

private inline fun withOptionalSpanScope(
    span: Span?,
    block: () -> Unit,
) {
    if (span == null) {
        block()
        return
    }
    MdcPropagator.activateSpan(span).use {
        block()
    }
}

private fun emitRequestEvent(
    logger: ClientLogger,
    request: Request,
    redactedUrl: String,
    plan: CallPlan,
    plugin: Logging,
) {
    try {
        val ev =
            logger.atInfo()
                .event("http.request")
                .field("http.request.method", request.method.name)
                .field("url.full", redactedUrl)
                .field("request.content.length", request.body?.contentLength() ?: -1L)
        appendRedactedHeaders(ev, request.headers, "http.request.header.", plan, plugin)
        ev.log()
    } catch (t: Throwable) {
        emitInstrumentationError(logger, "http.instrumentation.emit_request_failed", "request_event", t)
    }
}

@Suppress("LongParameterList")
private fun emitResponseEvent(
    logger: ClientLogger,
    request: Request,
    response: Response,
    redactedUrl: String,
    elapsedMs: Double,
    plan: CallPlan,
    plugin: Logging,
) {
    try {
        val ev =
            logger.atInfo()
                .event("http.response")
                .field("http.request.method", request.method.name)
                .field("url.full", redactedUrl)
                .field("http.response.status_code", response.status.code.toLong())
                .field("http.response.duration_ms", elapsedMs)
                .field("response.content.length", response.body?.contentLength() ?: -1L)
        appendRedactedHeaders(ev, response.headers, "http.response.header.", plan, plugin)
        ev.log()
    } catch (t: Throwable) {
        emitInstrumentationError(logger, "http.instrumentation.emit_response_failed", "response_event", t)
    }
}

private fun emitFailureEvent(
    logger: ClientLogger,
    request: Request,
    redactedUrl: String,
    cause: Throwable,
    elapsedMs: Double,
) {
    try {
        logger.atWarning()
            .event("http.response")
            .field("http.request.method", request.method.name)
            .field("url.full", redactedUrl)
            .field("error.type", errorTypeOf(cause))
            .field("http.response.duration_ms", elapsedMs)
            .cause(cause)
            .log()
    } catch (t: Throwable) {
        emitInstrumentationError(logger, "http.instrumentation.emit_failure_failed", "failure_event", t)
    }
}

private fun appendRedactedHeaders(
    ev: LoggingEvent,
    headers: Headers,
    prefix: String,
    plan: CallPlan,
    plugin: Logging,
) {
    val allowedHeaders = plugin.allowedHeaderLowerNames
    val secretHeaders = plan.secretHeaderNames
    val allowedQuery = plugin.allowedQueryParamNames
    val secretQuery = plan.secretQueryParamNames
    for ((nameLower, values) in headers.entries()) {
        val allowed = nameLower !in secretHeaders && nameLower in allowedHeaders
        if (allowed) {
            ev.field(
                prefix + nameLower,
                renderAllowedHeaderValues(nameLower, values, allowedQuery, secretQuery),
            )
        } else if (plugin.redactedHeaderNamesLogged) {
            ev.field(prefix + nameLower, REDACTED_HEADER_VALUE)
        }
    }
}

private fun renderAllowedHeaderValues(
    nameLower: String,
    values: List<String>,
    allowedQuery: Set<String>,
    secretQuery: Set<String>,
): String =
    if (nameLower in HeaderValueRedactor.urlValuedLowerNames) {
        if (values.size == 1) {
            UrlRedactor.redactUrlValue(values[0], allowedQuery, secretQuery)
        } else {
            values.joinToString(", ") { UrlRedactor.redactUrlValue(it, allowedQuery, secretQuery) }
        }
    } else {
        if (values.size == 1) {
            values[0]
        } else {
            values.joinToString(", ")
        }
    }

internal fun emitInstrumentationError(
    logger: ClientLogger,
    event: String,
    phase: String,
    t: Throwable,
) {
    try {
        logger.atWarning()
            .event(event)
            .field("error.phase", phase)
            .field("error.type", errorTypeOf(t))
            .cause(t)
            .log()
    } catch (_: Throwable) {
        // Intentionally swallowed — logging diagnostics are best-effort (OBS-20).
    }
}

internal fun elapsedMillis(
    clock: Clock,
    startNanos: Long,
): Double = (clock.monotonic() - startNanos) / NANOS_PER_MILLI_DOUBLE

internal fun errorTypeOf(t: Throwable): String = t.javaClass.simpleName.ifEmpty { t.javaClass.name }
