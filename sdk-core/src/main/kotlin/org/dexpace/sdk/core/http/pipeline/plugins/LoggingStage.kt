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
import org.dexpace.sdk.core.instrumentation.LogLevel
import org.dexpace.sdk.core.instrumentation.LoggingEvent
import org.dexpace.sdk.core.instrumentation.MdcPropagator
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.UrlHeaderRedactor
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.ResponseAssembly
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.io.Buffer
import java.io.IOException

private const val NANOS_PER_MILLI_DOUBLE: Double = 1_000_000.0

private class LoggingResponseState(
    val response: Response,
    val readAheadObservation: BodyObservation?,
    val mediaType: MediaType?,
)

private class AttemptLogContext(
    val call: Call,
    plugin: Logging,
    val level: HttpLogLevel,
    // `null` when the backend has INFO and WARN off (for instance if turned off between
    // `isActiveFor` and `execute`): no log event of this stage could be emitted.
    val logger: ClientLogger?,
    val startNanos: Long,
    val preparedReq: PreparedRequest,
    attemptTrace: AttemptTraceContext?,
) {
    val plan: CallPlan = call.requirePlan()
    val maxPreview: Int = minOf(plugin.bodyPreviewMaxBytes, Buffer.MAX_BYTE_ARRAY_SIZE)
    val attemptSpan: Span? = attemptTrace?.span

    // Whether the request, response and read-ahead body events, all INFO, can be logged.
    val infoEnabled: Boolean = logger != null && logger.isEnabled(LogLevel.INFO)

    private val reusableTrace: AttemptTraceContext? =
        attemptTrace?.takeIf { it.allowedQueryParameterNames === plugin.allowedQueryParameterLowerNames }

    val secretQueryParams: Set<String> =
        when {
            reusableTrace != null -> reusableTrace.secretQueryParamNames
            logger != null -> call.effectiveSecretQueryParamNames()
            else -> plan.secretQueryParamNames
        }

    // Only a log event reads it, so a call with logging off skips the redaction; when Tracing
    // already redacted the same URL with the same allow-list, reuse that result.
    val redactedUrl: String =
        when {
            logger == null -> ""
            reusableTrace != null -> reusableTrace.redactedUrl
            else ->
                UrlRedactor.redactPreNormalized(
                    preparedReq.outgoing.url,
                    plugin.allowedQueryParameterLowerNames,
                    secretQueryParams,
                )
        }
}

/**
 * Runtime slot stage installed by [Logging] (SD-62, SD-63, SD-64, OBS-17, OBS-18, OBS-20, OBS-24,
 * OBS-34, OBS-36, OBS-37, OBS-39, OBS-44, OBS-45, OBS-46, BODY-17, BODY-34, BODY-38, BODY-41,
 * CALL-11, TRUST-5).
 */
internal class LoggingStage(
    private val plugin: Logging,
) : SlotStage {
    override val description: String = "level=${plugin.level}"

    override fun isActiveFor(
        call: Call,
        chainAttributes: ChainAttributes?,
    ): Boolean {
        if (resolveEffectiveLevel(plugin.level, call, chainAttributes) == HttpLogLevel.NONE) {
            return false
        }
        return plugin.effectiveLogger()?.let { it.isEnabled(LogLevel.INFO) || it.isEnabled(LogLevel.WARN) } == true
    }

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        val ctx = buildAttemptLogContext(call, request, chainAttributes)
        var received: Response? = null
        var rawStatusCode = -1
        var downstreamFailed = false
        try {
            val logger = ctx.logger
            // logger may still be null if the backend's enabled level changed after isActiveFor.
            if (logger != null && ctx.infoEnabled) {
                withOptionalSpanScope(ctx.attemptSpan) {
                    logRequest(logger, ctx, plugin)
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
            rawStatusCode = raw.status.code
            val responseState =
                try {
                    prepareResponseForLogging(raw, ctx)
                } catch (t: Throwable) {
                    received = null
                    downstreamFailed = true
                    throw t
                }
            received = responseState.response
            logSuccessEvents(ctx, responseState)
            return responseState.response
        } catch (t: Throwable) {
            val toThrow = handleAttemptFailure(ctx, received, downstreamFailed, t)
            if (rawStatusCode >= 0) {
                // Record response status on any active attempt span when response handling fails
                // before TracingStage can observe the returned response (OBS-44).
                ctx.attemptSpan?.setAttribute("http.response.status_code", rawStatusCode)
            }
            throw toThrow
        }
    }

    @Throws(IOException::class)
    private fun buildAttemptLogContext(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
    ): AttemptLogContext {
        val level = resolveEffectiveLevel(plugin.level, call, chainAttributes)
        // Re-checked once per attempt in case the backend's level changed after isActiveFor, so a
        // disabled backend costs no redaction, body wrapping, clock read (PIPE-56), or event build.
        val logger = plugin.effectiveLogger()?.takeIf { it.isEnabled(LogLevel.INFO) || it.isEnabled(LogLevel.WARN) }
        val maxPreview = minOf(plugin.bodyPreviewMaxBytes, Buffer.MAX_BYTE_ARRAY_SIZE)
        val startNanos = readStartNanos(call, logger)
        val preparedReq = prepareRequestForLogging(call, request, level, maxPreview, logger)
        val attemptTrace = chainAttributes?.get(ATTEMPT_TRACE_CONTEXT_KEY)
        return AttemptLogContext(call, plugin, level, logger, startNanos, preparedReq, attemptTrace)
    }

    private fun readStartNanos(
        call: Call,
        logger: ClientLogger?,
    ): Long {
        // logger may be null if the backend's enabled level changed after isActiveFor.
        if (logger == null) {
            return 0L
        }
        return try {
            call.clock.nanoTime()
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (t: Throwable) {
            logInstrumentationError(logger, "http.instrumentation.clock_failed", "start_time", t)
            0L
        }
    }

    private fun logSuccessEvents(
        ctx: AttemptLogContext,
        responseState: LoggingResponseState,
    ) {
        val logger = ctx.logger
        if (logger == null || !ctx.infoEnabled) {
            return
        }
        val request = ctx.preparedReq.outgoing
        withOptionalSpanScope(ctx.attemptSpan) {
            logResponse(
                logger = logger,
                response = responseState.response,
                ctx = ctx,
                plugin = plugin,
            )
            val readAhead = responseState.readAheadObservation
            if (readAhead != null) {
                logResponseBody(
                    logger = logger,
                    request = request,
                    response = responseState.response,
                    redactedUrl = ctx.redactedUrl,
                    mediaType = responseState.mediaType,
                    observation = readAhead,
                )
            }
        }
    }

    private fun prepareResponseForLogging(
        raw: Response,
        ctx: AttemptLogContext,
    ): LoggingResponseState {
        val body = raw.body
        val logger = ctx.logger
        if (ctx.level != HttpLogLevel.BODY_AND_HEADERS || body == null || logger == null) {
            return LoggingResponseState(raw, readAheadObservation = null, mediaType = null)
        }
        val mediaType: MediaType?
        val canReadAhead: Boolean
        try {
            mediaType = effectiveMediaType(body, raw)
            val declaredLength = body.contentLength()
            canReadAhead =
                ctx.infoEnabled &&
                plugin.enableReadAheadPreview &&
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
        ctx: AttemptLogContext,
        mediaType: MediaType?,
    ): LoggingResponseState {
        // Response.peek already closes `raw` on throw (BODY-26, BODY-40).
        // Peek one byte past maxPreview so an under-reported contentLength() still marks truncated (OBS-36).
        val peekLimit = minOf(ctx.maxPreview.toLong() + 1L, Buffer.MAX_BYTE_ARRAY_SIZE.toLong())
        val peeked = raw.peek(peekLimit)
        return try {
            val peekedBytes = peeked.preview()
            val truncated = peekedBytes.size > ctx.maxPreview
            val previewBytes = if (truncated) peekedBytes.copyOf(ctx.maxPreview) else peekedBytes
            val obs = BodyObservation(previewBytes, peekedBytes.size.toLong(), truncated = truncated, error = null)
            LoggingResponseState(peeked.response, readAheadObservation = obs, mediaType = mediaType)
        } catch (t: Throwable) {
            throw closeSuppressing(peeked.response, t)
        }
    }

    private fun wrapObservedResponse(
        raw: Response,
        body: ResponseBody,
        logger: ClientLogger,
        ctx: AttemptLogContext,
        mediaType: MediaType?,
    ): LoggingResponseState {
        val request = ctx.preparedReq.outgoing
        val redactedUrl = ctx.redactedUrl
        val callContext = ctx.call.context
        return try {
            val observedBody =
                ObservedResponseBody(body, ctx.maxPreview) { observation ->
                    logDeferredResponseBody(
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
            LoggingResponseState(wrapped, readAheadObservation = null, mediaType = mediaType)
        } catch (t: Throwable) {
            throw closeSuppressing(raw, t)
        }
    }

    private fun handleAttemptFailure(
        ctx: AttemptLogContext,
        receivedResponse: Response?,
        downstreamFailed: Boolean,
        error: Throwable,
    ): Throwable {
        val toThrow = closeSuppressing(receivedResponse, error)
        val logger = ctx.logger
        if (downstreamFailed && logger != null) {
            withOptionalSpanScope(ctx.attemptSpan) {
                logAttemptFailure(
                    logger = logger,
                    cause = toThrow,
                    ctx = ctx,
                )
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

private fun logRequest(
    logger: ClientLogger,
    ctx: AttemptLogContext,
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
        logInstrumentationError(logger, "http.instrumentation.emit_request_failed", "request_event", t)
    }
}

private fun logResponse(
    logger: ClientLogger,
    response: Response,
    ctx: AttemptLogContext,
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
        logInstrumentationError(logger, "http.instrumentation.emit_response_failed", "response_event", t)
    }
}

private fun logAttemptFailure(
    logger: ClientLogger,
    cause: Throwable,
    ctx: AttemptLogContext,
) {
    val request = ctx.preparedReq.outgoing
    try {
        val elapsedMs = elapsedMillis(ctx.call.clock, ctx.startNanos)
        val capturedRequest = resolveCapturedRequestBody(ctx.preparedReq, ctx.maxPreview)
        val ev =
            logger.atWarn()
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
        logInstrumentationError(logger, "http.instrumentation.emit_failure_failed", "failure_event", t)
    }
}

private fun logDeferredResponseBody(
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
            logResponseBody(logger, request, response, redactedUrl, mediaType, observation)
        }
    } catch (vm: VirtualMachineError) {
        throw vm
    } catch (t: Throwable) {
        logInstrumentationError(logger, "http.instrumentation.emit_response_body_failed", "response_body_event", t)
    }
}

private fun logResponseBody(
    logger: ClientLogger,
    request: Request,
    response: Response,
    redactedUrl: String,
    mediaType: MediaType?,
    observation: BodyObservation,
) {
    try {
        val err = observation.error
        val level = if (err != null) LogLevel.WARN else LogLevel.INFO
        if (!logger.isEnabled(level)) {
            return
        }
        val ev = if (err != null) logger.atWarn() else logger.atInfo()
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
        logInstrumentationError(logger, "http.instrumentation.emit_response_body_failed", "response_body_event", t)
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
    ctx: AttemptLogContext,
    plugin: Logging,
) {
    val allowedHeaders = plugin.allowedHeaderLowerNames
    val allowedQuery = plugin.allowedQueryParameterLowerNames
    val secretQuery = ctx.secretQueryParams
    headers.forEachEntry { nameLower, values ->
        val allowed = nameLower in allowedHeaders && !ctx.call.isSecretHeader(nameLower)
        when {
            !allowed -> {
                if (plugin.logRedactedHeaderNames) {
                    ev.field(prefix + nameLower, EventRedactor.REDACTED_VALUE)
                }
            }
            nameLower in UrlHeaderRedactor.urlValuedLowerNames -> {
                val rendered =
                    UrlHeaderRedactor.redactUrlValuesPreNormalized(values, allowedQuery, secretQuery)
                ev.field(prefix + nameLower, rendered)
            }
            else -> {
                val rendered = if (values.size == 1) values[0] else values.joinToString(", ")
                ev.field(prefix + nameLower, rendered)
            }
        }
    }
}

internal fun logInstrumentationError(
    logger: ClientLogger,
    event: String,
    phase: String,
    t: Throwable,
) {
    try {
        logger.atWarn()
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
): Double = (clock.nanoTime() - startNanos) / NANOS_PER_MILLI_DOUBLE
