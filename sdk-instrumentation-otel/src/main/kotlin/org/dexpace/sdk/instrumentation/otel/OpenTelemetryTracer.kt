/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.instrumentation.otel

import io.opentelemetry.api.trace.SpanBuilder
import io.opentelemetry.api.trace.SpanKind
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import io.opentelemetry.api.trace.Tracer as OtelTracer

internal const val HTTP_REQUEST_METHOD_ATTRIBUTE: String = "http.request.method"

/**
 * [Tracer] implementation backed by an OpenTelemetry [OtelTracer] (SD-102, OBS-30, OBS-44).
 *
 * Applies the SDK span-kind convention: spans whose initial attributes carry
 * `"http.request.method"` start as [SpanKind.CLIENT]; all others start as [SpanKind.INTERNAL].
 * Callbacks never throw non-fatal exceptions into the request path.
 */
internal class OpenTelemetryTracer internal constructor(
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
                applyAttribute(builder, key, value)
            }
            OpenTelemetrySpan(builder.startSpan())
        } catch (_: Exception) {
            Span.NOOP
        }

    override fun toString(): String = "OpenTelemetryTracer"
}

private fun applyAttribute(
    builder: SpanBuilder,
    key: String,
    value: Any,
) {
    if (key.isEmpty()) {
        return
    }
    try {
        when (value) {
            is String -> builder.setAttribute(key, value)
            is Long -> builder.setAttribute(key, value)
            is Int -> builder.setAttribute(key, value.toLong())
            is Short -> builder.setAttribute(key, value.toLong())
            is Byte -> builder.setAttribute(key, value.toLong())
            is Double -> builder.setAttribute(key, value)
            is Float -> builder.setAttribute(key, value.toDouble())
            is Boolean -> builder.setAttribute(key, value)
            else -> builder.setAttribute(key, value.toString())
        }
    } catch (_: Exception) {
        // OBS-30: attribute conversion failures must never propagate into the request path.
    }
}
