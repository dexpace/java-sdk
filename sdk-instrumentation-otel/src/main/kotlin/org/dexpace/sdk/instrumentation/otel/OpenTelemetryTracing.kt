/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.instrumentation.otel

import org.dexpace.sdk.core.instrumentation.Tracer
import io.opentelemetry.api.trace.Tracer as OtelTracer

/**
 * Entry point for adapting an OpenTelemetry [OtelTracer] to the SDK's [Tracer] SPI (SD-102,
 * OBS-23, OBS-26, OBS-30, OBS-44).
 *
 * Pass the returned [Tracer] to
 * `org.dexpace.sdk.core.http.pipeline.plugins.Logging.Builder.tracer` so the pipeline opens one
 * `INTERNAL` call span around each call and one `CLIENT` child span per transport attempt.
 *
 * Thread-safety: the returned [Tracer] is immutable and safe to share concurrently across calls
 * and derived pipelines, delegating to the thread-safe OpenTelemetry [OtelTracer].
 */
public object OpenTelemetryTracing {
    /**
     * Wraps an OpenTelemetry [tracer] as a dexpace SDK [Tracer].
     *
     * Spans whose `startSpan` attributes include `"http.request.method"` (attempt spans opened by
     * `Logging`) are started with `SpanKind.CLIENT`; all other spans (including the call span) are
     * started with `SpanKind.INTERNAL`.
     */
    @JvmStatic
    public fun tracer(tracer: OtelTracer): Tracer = OpenTelemetryTracer(tracer)
}
