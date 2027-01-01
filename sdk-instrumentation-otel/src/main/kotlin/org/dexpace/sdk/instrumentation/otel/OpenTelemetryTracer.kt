/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.instrumentation.otel

import io.opentelemetry.api.trace.SpanKind
import org.dexpace.sdk.core.instrumentation.NoopSpan
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import io.opentelemetry.api.trace.Tracer as OtelTracer

private const val HTTP_REQUEST_METHOD_ATTRIBUTE: String = "http.request.method"

/**
 * [Tracer] implementation backed by an OpenTelemetry [OtelTracer] (SD-102, OBS-30, OBS-44).
 *
 * Applies the SDK span-kind convention: spans whose initial attributes carry
 * `"http.request.method"` start as [SpanKind.CLIENT]; all others start as [SpanKind.INTERNAL].
 * Callbacks never throw non-fatal exceptions into the request path.
 */
public class OpenTelemetryTracer private constructor(
    private val delegate: OtelTracer,
) : Tracer {
    override fun startSpan(
        name: String,
        attributes: Map<String, Any>,
    ): Span =
        try {
            val kind =
                if (attributes.containsKey(HTTP_REQUEST_METHOD_ATTRIBUTE)) {
                    SpanKind.CLIENT
                } else {
                    SpanKind.INTERNAL
                }
            val builder = delegate.spanBuilder(name).setSpanKind(kind)
            for ((key, value) in attributes) {
                applyAttribute(
                    key = key,
                    value = value,
                    putString = { k, v -> builder.setAttribute(k, v) },
                    putLong = { k, v -> builder.setAttribute(k, v) },
                    putDouble = { k, v -> builder.setAttribute(k, v) },
                    putBoolean = { k, v -> builder.setAttribute(k, v) },
                )
            }
            OpenTelemetrySpan(builder.startSpan())
        } catch (_: Exception) {
            NoopSpan
        }

    override fun toString(): String = "OpenTelemetryTracer"

    public companion object {
        /** Wraps an OpenTelemetry [OtelTracer] in an SDK [Tracer]. */
        @JvmStatic
        public fun create(delegate: OtelTracer): Tracer = OpenTelemetryTracer(delegate)
    }
}
