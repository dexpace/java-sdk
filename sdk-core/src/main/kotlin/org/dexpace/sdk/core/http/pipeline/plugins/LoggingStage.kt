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
import org.dexpace.sdk.core.client.isSecretHeader
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.forEachEntry
import org.dexpace.sdk.core.http.pipeline.CallPlan
import org.dexpace.sdk.core.http.pipeline.CallSpanLifecycle
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.peek
import org.dexpace.sdk.core.instrumentation.CapturedContext
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.HeaderValueRedactor
import org.dexpace.sdk.core.instrumentation.LogLevel
import org.dexpace.sdk.core.instrumentation.LoggingEvent
import org.dexpace.sdk.core.instrumentation.MdcPropagator
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.ResponseAssembly
import org.dexpace.sdk.core.internal.UrlParts
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.io.Buffer
import java.io.IOException
import java.net.URL

private const val NANOS_PER_MILLI_DOUBLE: Double = 1_000_000.0
private const val HTTP_ERROR_STATUS_THRESHOLD: Int = 400
private const val ATTEMPT_SPAN_ATTR_CAPACITY: Int = 6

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

private class PreparedResponse(
    val response: Response,
    val readAheadObservation: BodyObservation?,
    val mediaType: MediaType?,
)

private class AttemptContext(
    val call: Call,
    plugin: Logging,
    request: Request,
    val level: HttpLogLevel,
    // `null` when the backend has INFO and WARNING off: no event of this stage could be emitted.
    val logger: ClientLogger?,
    val startNanos: Long,
    val preparedReq: PreparedRequest,
) {
    val plan: CallPlan = call.requirePlan()
    val maxPreview: Int = minOf(plugin.bodyPreviewMaxBytes, Buffer.MAX_BYTE_ARRAY_SIZE)

    // Whether the request, response and read-ahead body events, all INFO, can be emitted.
    val infoEnabled: Boolean = logger != null && logger.canLog(LogLevel.INFO)

    val secretQueryParams: Set<String> =
        if (logger != null || plugin.tracer != null) {
            call.effectiveSecretQueryParamNames()
        } else {
            plan.secretQueryParamNames
        }

    // Only an event or the span reads it, so a call with neither skips the redaction.
    val redactedUrl: String =
        if (logger != null || plugin.tracer != null) {
            UrlRedactor.redactPreNormalized(request.url, plugin.allowedQueryParamLowerNames, secretQueryParams)
        } else {
            ""
        }
    val span: Span? = plugin.tracer?.let { startAttemptSpan(it, request, call, redactedUrl) }
}

/**
 * Runtime slot stage installed by [Logging] (SD-62, SD-63, SD-64, OBS-17, OBS-18, OBS-20, OBS-24,
 * OBS-34, OBS-36, OBS-37, OBS-39, OBS-44, OBS-45, OBS-46, BODY-17, BODY-34, BODY-38, BODY-41,
 * CALL-11, TRUST-5).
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
        if (resolveEffectiveLevel(plugin.level, call, chainAttributes) == HttpLogLevel.NONE) {
            return false
        }
        return plugin.effectiveLogger()?.let { it.canLog(LogLevel.INFO) || it.canLog(LogLevel.WARNING) } == true
    }

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        val ctx = buildAttemptContext(call, request, chainAttributes)
        var spanEnded = false
        var received: Response? = null
        var downstreamFailed = false
        try {
            val logger = ctx.logger
            if (ctx.level != HttpLogLevel.NONE && logger != null && ctx.infoEnabled) {
                withOptionalSpanScope(ctx.span) {
                    emitRequestEvent(logger, ctx, plugin)
                }
            }
            val raw =
                try {
                    call.descend(nextStage, ctx.preparedReq.outgoing, chainAttributes)
                } catch (t: Throwable) {
                    downstreamFailed = true
                    throw t
                }
            received = raw
            ctx.span?.setAttribute("http.response.status_code", raw.status.code)
            val preparedResp =
                try {
                    prepareResponseForLogging(raw, ctx)
                } catch (t: Throwable) {
                    received = null
                    downstreamFailed = true
                    throw t
                }
            received = preparedResp.response
            emitSuccessLogs(ctx, preparedResp)
            ctx.span?.let { span ->
                val statusCode = preparedResp.response.status.code
                if (statusCode >= HTTP_ERROR_STATUS_THRESHOLD) {
                    span.setError(statusCode.toString())
                }
                spanEnded = true
                span.end()
            }
            return preparedResp.response
        } catch (t: Throwable) {
            throw handleAttemptFailure(ctx, received, downstreamFailed, spanEnded, t)
        }
    }

    @Throws(IOException::class)
    private fun buildAttemptContext(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
    ): AttemptContext {
        val level = resolveEffectiveLevel(plugin.level, call, chainAttributes)
        // Decided once per attempt, so a backend with the levels off costs no redaction, body
        // wrapping, clock read (PIPE-56), or event building.
        val logger = plugin.effectiveLogger()?.takeIf { it.canLog(LogLevel.INFO) || it.canLog(LogLevel.WARNING) }
        val maxPreview = minOf(plugin.bodyPreviewMaxBytes, Buffer.MAX_BYTE_ARRAY_SIZE)
        val startNanos = readStartNanos(call, level, logger)
        val preparedReq = prepareRequestForLogging(call, request, level, maxPreview, logger)
        return AttemptContext(call, plugin, request, level, logger, startNanos, preparedReq)
    }

    private fun readStartNanos(
        call: Call,
        level: HttpLogLevel,
        logger: ClientLogger?,
    ): Long {
        if (level == HttpLogLevel.NONE || logger == null) {
            return 0L
        }
        return try {
            call.clock.monotonic()
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (t: Throwable) {
            emitInstrumentationError(logger, "http.instrumentation.clock_failed", "start_time", t)
            0L
        }
    }

    private fun emitSuccessLogs(
        ctx: AttemptContext,
        preparedResp: PreparedResponse,
    ) {
        val logger = ctx.logger
        if (ctx.level == HttpLogLevel.NONE || logger == null || !ctx.infoEnabled) {
            return
        }
        val request = ctx.preparedReq.outgoing
        withOptionalSpanScope(ctx.span) {
            emitResponseEvent(
                logger = logger,
                response = preparedResp.response,
                ctx = ctx,
                plugin = plugin,
            )
            val readAhead = preparedResp.readAheadObservation
            if (readAhead != null) {
                emitResponseBodyEvent(
                    logger = logger,
                    request = request,
                    response = preparedResp.response,
                    redactedUrl = ctx.redactedUrl,
                    mediaType = preparedResp.mediaType,
                    observation = readAhead,
                )
            }
        }
    }

    private fun prepareResponseForLogging(
        raw: Response,
        ctx: AttemptContext,
    ): PreparedResponse {
        val body = raw.body
        val logger = ctx.logger
        if (ctx.level != HttpLogLevel.BODY_AND_HEADERS || body == null || logger == null) {
            return PreparedResponse(raw, readAheadObservation = null, mediaType = null)
        }
        val mediaType: MediaType?
        val canReadAhead: Boolean
        try {
            mediaType = effectiveMediaType(body, raw)
            val declaredLength = body.contentLength()
            canReadAhead =
                ctx.infoEnabled &&
                plugin.readAheadPreview &&
                declaredLength in 0L..ctx.maxPreview.toLong() &&
                !isEventStream(mediaType)
        } catch (t: Throwable) {
            throw closeSuppressing(raw, t)
        }
        if (canReadAhead) {
            return prepareReadAheadResponse(raw, ctx, mediaType)
        }
        return wrapObservedResponse(raw, body, logger, ctx, mediaType)
    }

    private fun prepareReadAheadResponse(
        raw: Response,
        ctx: AttemptContext,
        mediaType: MediaType?,
    ): PreparedResponse {
        // Response.peek already closes `raw` on throw (BODY-26, BODY-40).
        // Peek one byte past maxPreview so an under-reported contentLength() still marks truncated (OBS-36).
        val peekLimit = minOf(ctx.maxPreview.toLong() + 1L, Buffer.MAX_BYTE_ARRAY_SIZE.toLong())
        val peeked = raw.peek(peekLimit)
        return try {
            val peekedBytes = peeked.preview()
            val truncated = peekedBytes.size > ctx.maxPreview
            val previewBytes = if (truncated) peekedBytes.copyOf(ctx.maxPreview) else peekedBytes
            val obs = BodyObservation(previewBytes, peekedBytes.size.toLong(), truncated = truncated, error = null)
            PreparedResponse(peeked.response, readAheadObservation = obs, mediaType = mediaType)
        } catch (t: Throwable) {
            throw closeSuppressing(peeked.response, t)
        }
    }

    private fun wrapObservedResponse(
        raw: Response,
        body: ResponseBody,
        logger: ClientLogger,
        ctx: AttemptContext,
        mediaType: MediaType?,
    ): PreparedResponse {
        val request = ctx.preparedReq.outgoing
        val redactedUrl = ctx.redactedUrl
        val callContext = ctx.call.context
        return try {
            val observedBody =
                ObservedResponseBody(body, ctx.maxPreview) { observation ->
                    emitDeferredResponseBodyEvent(
                        callContext = callContext,
                        logger = logger,
                        request = request,
                        response = raw,
                        redactedUrl = redactedUrl,
                        mediaType = mediaType,
                        observation = observation,
                    )
                }
            val wrapped = raw.newBuilder().body(observedBody).build()
            val handle = raw.abortHandle
            if (handle != null) {
                wrapped.abortHandle = handle
                raw.abortHandle = null
            }
            PreparedResponse(wrapped, readAheadObservation = null, mediaType = mediaType)
        } catch (t: Throwable) {
            throw closeSuppressing(raw, t)
        }
    }

    private fun handleAttemptFailure(
        ctx: AttemptContext,
        receivedResponse: Response?,
        downstreamFailed: Boolean,
        spanEnded: Boolean,
        error: Throwable,
    ): Throwable {
        val toThrow = closeSuppressing(receivedResponse, error)
        val span = ctx.span
        try {
            val logger = ctx.logger
            if (downstreamFailed && ctx.level != HttpLogLevel.NONE && logger != null) {
                withOptionalSpanScope(span) {
                    emitFailureEvent(
                        logger = logger,
                        cause = toThrow,
                        ctx = ctx,
                    )
                }
            }
        } finally {
            if (span != null && !spanEnded) {
                span.setError(errorTypeOf(toThrow))
                span.end(toThrow)
            }
        }
        return toThrow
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
    val effective =
        if (chainLevel != null && chainLevel.ordinal < base.ordinal) {
            chainLevel
        } else {
            base
        }
    return if (call.isSideCall && effective.ordinal > HttpLogLevel.HEADERS.ordinal) HttpLogLevel.HEADERS else effective
}

@OptIn(InternalDexpaceApi::class)
private fun effectiveMediaType(
    body: ResponseBody,
    response: Response,
): MediaType? = body.mediaType() ?: ResponseAssembly.parseContentType(response.headers.get(HttpHeaderName.CONTENT_TYPE))

private fun isEventStream(mediaType: MediaType?): Boolean =
    mediaType != null && mediaType.type == "text" && mediaType.subtype == "event-stream"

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
    if (UrlParts.hasMalformedAuthorityOrPath(url) || host.isNullOrEmpty()) {
        return
    }
    if (UrlParts.hasAuthorityDelimiter(host) || !isSafeServerHost(host)) {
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
        host.endsWith(']') && !UrlParts.hasInvalidAuthorityColon(host, 0, host.length)
    } else {
        '@' !in host && ':' !in host && '[' !in host && ']' !in host
    }

private fun stripIpv6Brackets(host: String): String =
    if (host.startsWith('[') && host.endsWith(']') && host.length > 2) {
        host.substring(1, host.length - 1)
    } else {
        host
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
    ctx: AttemptContext,
    plugin: Logging,
) {
    val request = ctx.preparedReq.outgoing
    try {
        val ev =
            logger.atInfo()
                .event("http.request")
                .field("http.request.method", request.method.name)
                .field("url.full", ctx.redactedUrl)
                .field("request.content.length", request.body?.contentLength() ?: -1L)
        appendRedactedHeaders(ev, request.headers, "http.request.header.", ctx, plugin)
        ev.log("HTTP request ${request.method.name} ${ctx.redactedUrl}")
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (t: Throwable) {
        emitInstrumentationError(logger, "http.instrumentation.emit_request_failed", "request_event", t)
    }
}

private fun emitResponseEvent(
    logger: ClientLogger,
    response: Response,
    ctx: AttemptContext,
    plugin: Logging,
) {
    val request = ctx.preparedReq.outgoing
    try {
        val elapsedMs = elapsedMillis(ctx.call.clock, ctx.startNanos)
        val capturedRequest = resolveCapturedRequestBody(ctx.preparedReq, ctx.maxPreview)
        val ev =
            logger.atInfo()
                .event("http.response")
                .field("http.request.method", request.method.name)
                .field("url.full", ctx.redactedUrl)
                .field("http.response.status_code", response.status.code.toLong())
                .field("http.response.duration_ms", elapsedMs)
                .field("response.content.length", response.body?.contentLength() ?: -1L)
        appendRedactedHeaders(ev, response.headers, "http.response.header.", ctx, plugin)
        appendRequestBodyFields(ev, capturedRequest)
        ev.log(
            "HTTP response ${response.status.code} ${request.method.name} ${ctx.redactedUrl} " +
                "(${elapsedMs.toLong()} ms)",
        )
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (t: Throwable) {
        emitInstrumentationError(logger, "http.instrumentation.emit_response_failed", "response_event", t)
    }
}

private fun emitFailureEvent(
    logger: ClientLogger,
    cause: Throwable,
    ctx: AttemptContext,
) {
    val request = ctx.preparedReq.outgoing
    try {
        val elapsedMs = elapsedMillis(ctx.call.clock, ctx.startNanos)
        val capturedRequest = resolveCapturedRequestBody(ctx.preparedReq, ctx.maxPreview)
        val ev =
            logger.atWarning()
                .event("http.response")
                .field("http.request.method", request.method.name)
                .field("url.full", ctx.redactedUrl)
                .field("error.type", errorTypeOf(cause))
                .field("http.response.duration_ms", elapsedMs)
                .cause(cause)
        appendRequestBodyFields(ev, capturedRequest)
        ev.log("HTTP request failed ${request.method.name} ${ctx.redactedUrl} (${elapsedMs.toLong()} ms)")
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (t: Throwable) {
        emitInstrumentationError(logger, "http.instrumentation.emit_failure_failed", "failure_event", t)
    }
}

private fun emitDeferredResponseBodyEvent(
    callContext: CapturedContext,
    logger: ClientLogger,
    request: Request,
    response: Response,
    redactedUrl: String,
    mediaType: MediaType?,
    observation: BodyObservation,
) {
    try {
        callContext.restore().use {
            emitResponseBodyEvent(logger, request, response, redactedUrl, mediaType, observation)
        }
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (t: Throwable) {
        emitInstrumentationError(logger, "http.instrumentation.emit_response_body_failed", "response_body_event", t)
    }
}

private fun emitResponseBodyEvent(
    logger: ClientLogger,
    request: Request,
    response: Response,
    redactedUrl: String,
    mediaType: MediaType?,
    observation: BodyObservation,
) {
    try {
        val err = observation.error
        val level = if (err != null) LogLevel.WARNING else LogLevel.INFO
        if (!logger.canLog(level)) {
            return
        }
        val ev = if (err != null) logger.atWarning() else logger.atInfo()
        ev.event("http.response.body")
            .field("http.request.method", request.method.name)
            .field("url.full", redactedUrl)
            .field("http.response.status_code", response.status.code.toLong())
            .field("response.body.size", observation.totalBytes)
            .field("response.body.preview", BodyPreviewFormat.render(observation.preview, mediaType))
            .field("response.body.truncated", observation.truncated)
        if (err != null) {
            ev.field("error.type", errorTypeOf(err)).cause(err)
        }
        ev.log("HTTP response body ${request.method.name} $redactedUrl (${observation.totalBytes} bytes)")
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (t: Throwable) {
        emitInstrumentationError(logger, "http.instrumentation.emit_response_body_failed", "response_body_event", t)
    }
}

private fun appendRequestBodyFields(
    ev: LoggingEvent,
    captured: CapturedRequestBody?,
) {
    if (captured == null) {
        return
    }
    ev.field("request.body.size", captured.totalBytes)
        .field("request.body.preview", BodyPreviewFormat.render(captured.preview, captured.mediaType))
        .field("request.body.truncated", captured.truncated)
}

private fun appendRedactedHeaders(
    ev: LoggingEvent,
    headers: Headers,
    prefix: String,
    ctx: AttemptContext,
    plugin: Logging,
) {
    val allowedHeaders = plugin.allowedHeaderLowerNames
    val allowedQuery = plugin.allowedQueryParamLowerNames
    val secretQuery = ctx.secretQueryParams
    headers.forEachEntry { nameLower, values ->
        val allowed = nameLower in allowedHeaders && !ctx.call.isSecretHeader(nameLower)
        when {
            !allowed -> {
                if (plugin.redactedHeaderNamesLogged) {
                    ev.field(prefix + nameLower, EventRedactor.REDACTED_VALUE)
                }
            }
            nameLower in HeaderValueRedactor.urlValuedLowerNames -> {
                val rendered =
                    HeaderValueRedactor.redactUrlValuesPreNormalized(values, allowedQuery, secretQuery)
                ev.field(prefix + nameLower, rendered)
            }
            else -> {
                val rendered = if (values.size == 1) values[0] else values.joinToString(", ")
                ev.field(prefix + nameLower, rendered)
            }
        }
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
            .log("HTTP logging failed ($phase)")
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (_: Throwable) {
        // Intentionally swallowed — logging diagnostics are best-effort (OBS-20).
    }
}

internal fun elapsedMillis(
    clock: Clock,
    startNanos: Long,
): Double = (clock.monotonic() - startNanos) / NANOS_PER_MILLI_DOUBLE

internal fun errorTypeOf(t: Throwable): String = t.javaClass.name
