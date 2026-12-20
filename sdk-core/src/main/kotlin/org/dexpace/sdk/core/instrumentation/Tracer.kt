/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

/**
 * Factory for [Span] instances. The OpenTelemetry adapter lives in the separate
 * `sdk-instrumentation-otel` module (`OpenTelemetryTracing.tracer(...)`); `sdk-core` ships
 * [NoopTracer] as the default so a tracer can be plugged into
 * [org.dexpace.sdk.core.http.pipeline.plugins.Logging] without pulling a tracing runtime into
 * the core.
 *
 * Span kind convention (OBS-44, SD-62): this interface takes no span kind parameter. Bridges to
 * tracing backends treat a span whose [startSpan] attributes carry `"http.request.method"` (an
 * attempt span) as a `CLIENT` span, and any other span (including the call span) as an
 * `INTERNAL` span.
 *
 * Thread-safety: implementations must be safe to invoke from multiple threads — pipelines call
 * [startSpan] per call and per attempt, and pipelines are shared across concurrent sends.
 */
public interface Tracer {
    /**
     * Starts a new span with no initial attributes. Delegates to [startSpan] with an empty map.
     */
    public fun startSpan(name: String): Span = startSpan(name, emptyMap())

    /**
     * Starts a new span. The returned span is `recording` if and only if the tracer has an active
     * sampler that selected this trace; consumers should call [Span.end] regardless to mark the
     * lifecycle, since `end` on a non-recording span is a documented no-op.
     */
    public fun startSpan(
        name: String,
        attributes: Map<String, Any>,
    ): Span
}
