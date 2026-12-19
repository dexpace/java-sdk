/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.legacy.steps

import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.pipeline.legacy.PipelineNext
import org.dexpace.sdk.core.http.request.LoggableRequestBody
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.LoggableResponseBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.instrumentation.makeCurrentWithLoggingContext
import java.io.IOException

/**
 * Default [InstrumentationStep]. Emits per-request `http.request` and `http.response` structured
 * events, wraps the request/response body in [LoggableRequestBody] / [LoggableResponseBody] when
 * [HttpLogLevel.BODY_AND_HEADERS] is configured, starts/ends a span via the configured
 * [org.dexpace.sdk.core.instrumentation.Tracer], and records request count + latency on the
 * configured [org.dexpace.sdk.core.instrumentation.metrics.Meter].
 *
 * The event, redaction, body-wrapping, and metric logic is shared with
 * [DefaultAsyncInstrumentationStep] through an internal emitter; this step owns only the
 * synchronous control flow and the span lifecycle.
 *
 * ## Body capture semantics
 *
 * - **Request body**: wrapped before send; bytes are captured during the transport's `writeTo`
 *   via a `TeeSink`. The tap is capped at `bodyPreviewMaxBytes`, so a large upload mirrors only
 *   a bounded preview into memory while the full payload streams to the transport. After send
 *   returns, the captured snapshot is emitted in the `http.response` event.
 * - **Response body**: wrapped after send with the in-memory capture bounded to
 *   `bodyPreviewMaxBytes`. The wrapper drains lazily on first `source()` / `snapshot()`; this
 *   step calls `snapshot(bodyPreviewMaxBytes)` to force the bounded drain and log a preview.
 *   A body larger than the cap still streams in full to the caller (the wrapper replays the
 *   captured prefix then continues from the live tail); a body within the cap stays fully
 *   repeatable.
 *
 * ## Failure handling
 *
 * If the downstream pipeline throws, this step emits an `http.response` event with the
 * exception class / message attached, ends the span via [Span.end] (throwable variant), and
 * rethrows. Logging itself never fails the request — exceptions inside the logging path are
 * caught and re-emitted as an `http.instrumentation.error` warning.
 *
 * ## Thread-safety
 *
 * Stateless after construction (the `ClientLogger`, counters, and histograms are reused). Safe
 * to share across concurrent requests.
 *
 * ## Cancellation
 *
 * Inherits the SDK-wide convention: blocking calls in the wrapped pipeline respect
 * `Thread.interrupt()`; this step does not introduce additional blocking.
 */
public class DefaultInstrumentationStep
    @JvmOverloads
    constructor(
        private val options: HttpInstrumentationOptions = HttpInstrumentationOptions(),
        private val clock: Clock = Clock.SYSTEM,
        internal val logger: ClientLogger = ClientLogger(DefaultInstrumentationStep::class.java),
    ) : InstrumentationStep() {
        private val emitter = InstrumentationEmitter(options, clock, logger)

        @Throws(IOException::class)
        override fun process(
            request: Request,
            next: PipelineNext,
        ): Response {
            val redactedUrl = UrlRedactor.redact(request.url, options.allowedQueryParamNames)
            val span =
                options.tracer.startSpan(
                    name = "http ${request.method.name}",
                    attributes = emitter.spanAttributes(request, redactedUrl),
                )
            val startNanos = clock.monotonic()

            val (outgoing, wrappedRequestBody) = emitter.wrapRequestForLogging(request)

            val response: Response =
                span.makeCurrentWithLoggingContext().use {
                    emitter.emitRequestEvent(outgoing, redactedUrl)
                    try {
                        val raw = next.process(outgoing)
                        val wrapped = emitter.wrapResponseForLogging(raw, skipUnknownLength = false)
                        val elapsedMs = emitter.elapsedMillis(startNanos)
                        emitter.emitResponseEvent(outgoing, wrapped, redactedUrl, elapsedMs, wrappedRequestBody)
                        emitter.recordMetrics(request, statusCode = wrapped.status.code, elapsedMs, errorType = null)
                        span.end()
                        wrapped
                    } catch (t: Throwable) {
                        val elapsedMs = emitter.elapsedMillis(startNanos)
                        emitter.emitFailureEvent(outgoing, redactedUrl, t, elapsedMs, wrappedRequestBody)
                        emitter.recordMetrics(
                            request,
                            statusCode = -1,
                            elapsedMs,
                            errorType = t::class.java.simpleName ?: "Throwable",
                        )
                        span.end(t)
                        throw t
                    }
                }
            return response
        }
    }
