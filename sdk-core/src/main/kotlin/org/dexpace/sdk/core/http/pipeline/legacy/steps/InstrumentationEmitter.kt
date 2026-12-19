/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.legacy.steps

import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.request.LoggableRequestBody
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.LoggableResponseBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.HeaderValueRedactor
import org.dexpace.sdk.core.instrumentation.LoggingEvent
import org.dexpace.sdk.core.instrumentation.metrics.DoubleHistogram
import org.dexpace.sdk.core.instrumentation.metrics.LongCounter
import org.dexpace.sdk.core.io.Io

/**
 * Shared emission surface for [DefaultInstrumentationStep] and [DefaultAsyncInstrumentationStep].
 *
 * Owns the request-count / latency instruments, body wrapping for preview capture, the
 * `http.request` / `http.response` / failure events (including header allow-listing and
 * URL-valued header redaction via [HeaderValueRedactor]), metric recording, and the best-effort
 * `http.instrumentation.*` diagnostics. Each step constructs one emitter and delegates to it, so
 * the event shape and redaction policy cannot drift between the sync and async paths. The steps
 * keep only their control flow and span lifecycle.
 *
 * The single sync/async difference is explicit at the call site: [wrapResponseForLogging]'s
 * `skipUnknownLength` flag, which the async step sets so an unknown-length body is never drained on
 * a future-completion thread.
 *
 * Stateless after construction (the [ClientLogger], counter, and histogram are reused). Safe to
 * share across concurrent requests.
 */
internal class InstrumentationEmitter(
    private val options: HttpInstrumentationOptions,
    private val clock: Clock,
    private val logger: ClientLogger,
) {
    // Lazily constructed so a step instance never installed in a pipeline doesn't pay
    // the counter/histogram registration cost. `PUBLICATION` mode avoids the synchronized
    // block that the default `SYNCHRONIZED` mode uses for first-read coordination — that
    // monitor would pin a virtual-thread carrier during init (see CLAUDE.md "ReentrantLock
    // over synchronized"). With OTel meter implementations being idempotent on register-by-
    // name, racing initializers cost at most one redundant registration that is discarded.
    private val requestCounter: LongCounter by lazy(LazyThreadSafetyMode.PUBLICATION) {
        options.meter.counter(
            name = "http.client.request.count",
            description = "Total HTTP requests sent through this pipeline.",
            unit = "{request}",
        )
    }
    private val latencyHistogram: DoubleHistogram by lazy(LazyThreadSafetyMode.PUBLICATION) {
        options.meter.histogram(
            name = "http.client.request.duration",
            description = "End-to-end duration of the downstream pipeline per request.",
            unit = "ms",
        )
    }

    private fun shouldCaptureBody(): Boolean = options.logLevel == HttpLogLevel.BODY_AND_HEADERS

    /**
     * Wraps the request body in a [LoggableRequestBody] when body capture is enabled.
     * Returns the (possibly rewritten) outgoing request and the wrapper (or null when
     * capture is disabled or the original request has no body).
     */
    internal fun wrapRequestForLogging(request: Request): Pair<Request, LoggableRequestBody?> {
        val requestBody = request.body
        val wrappedRequestBody =
            if (shouldCaptureBody() && requestBody != null) {
                // Cap the request-side tap so a multi-GB upload only mirrors a bounded preview
                // into memory while still streaming the full payload to the transport.
                LoggableRequestBody.bounded(requestBody, Io.provider, options.bodyPreviewMaxBytes.toLong())
            } else {
                null
            }
        val outgoing =
            if (wrappedRequestBody != null) {
                request.newBuilder().body(wrappedRequestBody).build()
            } else {
                request
            }
        return outgoing to wrappedRequestBody
    }

    /**
     * Wraps the response body in a bounded [LoggableResponseBody] and forces the bounded drain so a
     * preview is available to log.
     *
     * When [skipUnknownLength] is true an unknown-length (`contentLength() < 0`) body is returned
     * unwrapped with no preview. The async step passes true: its drain runs on the
     * future-completion thread, and a streaming body could block that thread on a slow/idle
     * producer. The sync step passes false and keeps the bounded drain for every body.
     */
    internal fun wrapResponseForLogging(
        response: Response,
        skipUnknownLength: Boolean,
    ): Response {
        val responseBody = response.body
        if (!shouldCaptureBody() || responseBody == null) return response
        if (skipUnknownLength && responseBody.contentLength() < 0L) return response
        // Bound the in-memory capture to the preview size. The full body still streams to the
        // caller via the wrapper's live tail; only a preview prefix is buffered.
        val wrapped = LoggableResponseBody.bounded(responseBody, Io.provider, options.bodyPreviewMaxBytes.toLong())
        // Force drain so we have bytes to log. Done here (not in the event emit) so a logging
        // failure can't mask the drain error from the caller — they still get the wrapped body
        // with the cached exception surfaced on source().
        try {
            wrapped.snapshot(options.bodyPreviewMaxBytes)
        } catch (t: Throwable) {
            // Drain itself records the exception on the wrapper; capture for emit, but don't
            // let it propagate — the caller will see it on next source() call.
            logger.atWarning()
                .event("http.instrumentation.response_drain_failed")
                .field("error.type", t.javaClass.simpleName ?: "Throwable")
                .cause(t)
                .log()
        }
        return response.newBuilder().body(wrapped).build()
    }

    internal fun emitRequestEvent(
        request: Request,
        redactedUrl: String,
    ) {
        if (options.logLevel == HttpLogLevel.NONE) return
        try {
            val ev =
                logger.atInfo()
                    .event("http.request")
                    .field("http.request.method", request.method.name)
                    .field("url.full", redactedUrl)
                    .field("request.content.length", request.body?.contentLength() ?: -1L)
            appendHeadersFields(ev, request.headers, prefix = "http.request.header.")
            ev.log()
        } catch (t: Throwable) {
            emitInstrumentationError("http.instrumentation.emit_request_failed", "request_event", t)
        }
    }

    internal fun emitResponseEvent(
        request: Request,
        response: Response,
        redactedUrl: String,
        elapsedMs: Double,
        requestBody: LoggableRequestBody?,
    ) {
        if (options.logLevel == HttpLogLevel.NONE) return
        try {
            val ev =
                logger.atInfo()
                    .event("http.response")
                    .field("http.request.method", request.method.name)
                    .field("url.full", redactedUrl)
                    .field("http.response.status_code", response.status.code.toLong())
                    .field("http.response.duration_ms", elapsedMs)
                    .field("response.content.length", response.body?.contentLength() ?: -1L)
            appendHeadersFields(ev, response.headers, prefix = "http.response.header.")
            if (shouldCaptureBody()) {
                if (requestBody != null) {
                    val preview = requestBody.snapshot(options.bodyPreviewMaxBytes)
                    ev.field("request.body.size", preview.size.toLong())
                        .field("request.body.preview", BodyPreview.render(preview, requestBody.mediaType()))
                }
                val responseBody = response.body
                if (responseBody is LoggableResponseBody) {
                    val preview = responseBody.snapshot(options.bodyPreviewMaxBytes)
                    ev.field("response.body.size", preview.size.toLong())
                        .field("response.body.preview", BodyPreview.render(preview, responseBody.mediaType()))
                    responseBody.captureException?.let {
                        ev.field("response.body.drain_error", it.javaClass.simpleName ?: "Throwable")
                    }
                }
            }
            ev.log()
        } catch (t: Throwable) {
            emitInstrumentationError("http.instrumentation.emit_response_failed", "response_event", t)
        }
    }

    internal fun emitFailureEvent(
        request: Request,
        redactedUrl: String,
        cause: Throwable,
        elapsedMs: Double,
        requestBody: LoggableRequestBody?,
    ) {
        if (options.logLevel == HttpLogLevel.NONE) return
        try {
            val ev =
                logger.atWarning()
                    .event("http.response")
                    .field("http.request.method", request.method.name)
                    .field("url.full", redactedUrl)
                    .field("error.type", cause.javaClass.simpleName ?: "Throwable")
                    .field("http.response.duration_ms", elapsedMs)
                    .cause(cause)
            if (shouldCaptureBody() && requestBody != null) {
                val preview = requestBody.snapshot(options.bodyPreviewMaxBytes)
                ev.field("request.body.size", preview.size.toLong())
                    .field("request.body.preview", BodyPreview.render(preview, requestBody.mediaType()))
            }
            ev.log()
        } catch (t: Throwable) {
            emitInstrumentationError("http.instrumentation.emit_failure_failed", "failure_event", t)
        }
    }

    private fun appendHeadersFields(
        ev: LoggingEvent,
        headers: Headers,
        prefix: String,
    ) {
        // Iterate the headers actually present rather than the allow-list — the allow-list is
        // usually larger than the headers on any one request.
        for ((nameLower, values) in headers.entries()) {
            val typed = HttpHeaderName.fromString(nameLower)
            when {
                options.allowedHeaderNames.contains(typed) ->
                    ev.field(
                        prefix + nameLower,
                        HeaderValueRedactor.render(typed, values, options.allowedQueryParamNames),
                    )
                options.isRedactedHeaderNamesLoggingEnabled ->
                    ev.field(prefix + nameLower, "REDACTED")
                // else: silently omit
            }
        }
    }

    internal fun spanAttributes(
        request: Request,
        redactedUrl: String,
    ): Map<String, Any> =
        mapOf(
            "http.request.method" to request.method.name,
            "url.full" to redactedUrl,
        )

    internal fun recordMetrics(
        request: Request,
        statusCode: Int,
        elapsedMs: Double,
        errorType: String?,
    ) {
        val attrs: Map<String, Any> =
            if (errorType != null) {
                mapOf(
                    "http.request.method" to request.method.name,
                    "error.type" to errorType,
                )
            } else {
                mapOf(
                    "http.request.method" to request.method.name,
                    "http.response.status_code" to statusCode,
                )
            }
        requestCounter.add(1L, attrs)
        latencyHistogram.record(elapsedMs, attrs)
    }

    internal fun elapsedMillis(startNanos: Long): Double = (clock.monotonic() - startNanos) / NANOS_PER_MILLI_DOUBLE

    private fun emitInstrumentationError(
        event: String,
        phase: String,
        t: Throwable,
    ) {
        // Best-effort secondary log. If this also throws, swallow — we're inside the logging
        // path already, and a thrown exception would corrupt the outer caller's flow.
        try {
            logger.atWarning()
                .event(event)
                .field("error.phase", phase)
                .field("error.type", t.javaClass.simpleName ?: "Throwable")
                .cause(t)
                .log()
        } catch (_: Throwable) {
            // Intentionally swallowed — logging is best-effort.
        }
    }

    private companion object {
        // Nanoseconds in one millisecond, expressed as Double so the division returns
        // millisecond fractions (e.g. 1.234 ms) for high-resolution latency histograms.
        private const val NANOS_PER_MILLI_DOUBLE = 1_000_000.0
    }
}
