/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.instrumentation.otel

import io.opentelemetry.api.trace.SpanId
import io.opentelemetry.api.trace.StatusCode
import io.opentelemetry.api.trace.TraceId
import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.TracingScope
import java.util.concurrent.atomic.AtomicBoolean
import io.opentelemetry.api.trace.Span as OtelSpan

private const val ERROR_TYPE_ATTRIBUTE: String = "error.type"
private val NOOP_SCOPE = TracingScope { }

/**
 * [Span] implementation wrapping an OpenTelemetry [OtelSpan] (SD-102, OBS-21, OBS-26, OBS-30).
 *
 * Exposes W3C hex trace and span identifiers (or the all-zero sentinels for invalid/no-op spans),
 * guards [end] idempotently with an atomic flag, keeps mutators inert once non-recording or ended,
 * and never throws non-fatal exceptions into the request path.
 */
internal class OpenTelemetrySpan internal constructor(
    private val delegate: OtelSpan,
) : Span {
    private val ended = AtomicBoolean(false)

    override val traceId: String = extractTraceId(delegate)

    override val spanId: String = extractSpanId(delegate)

    override val isRecording: Boolean
        get() =
            if (ended.get()) {
                false
            } else {
                try {
                    delegate.isRecording
                } catch (_: Exception) {
                    false
                }
            }

    override fun setAttribute(
        key: String,
        value: Any,
    ): Span {
        if (key.isNotEmpty() && isRecording) {
            applyAttribute(
                key = key,
                value = value,
                putString = { k, v -> delegate.setAttribute(k, v) },
                putLong = { k, v -> delegate.setAttribute(k, v) },
                putDouble = { k, v -> delegate.setAttribute(k, v) },
                putBoolean = { k, v -> delegate.setAttribute(k, v) },
            )
        }
        return this
    }

    override fun setError(errorType: String): Span {
        if (!isRecording) {
            return this
        }
        try {
            if (errorType.isNotEmpty()) {
                delegate.setAttribute(ERROR_TYPE_ATTRIBUTE, errorType)
            }
            delegate.setStatus(StatusCode.ERROR)
        } catch (_: Exception) {
            // OBS-30: callbacks must not throw into the request path.
        }
        return this
    }

    override fun makeCurrent(): TracingScope =
        try {
            val scope = delegate.makeCurrent()
            TracingScope {
                try {
                    scope.close()
                } catch (_: Exception) {
                    // OBS-30: scope teardown must not throw into the request path.
                }
            }
        } catch (_: Exception) {
            NOOP_SCOPE
        }

    override fun end() {
        if (!ended.compareAndSet(false, true)) {
            return
        }
        try {
            delegate.end()
        } catch (_: Exception) {
            // OBS-30: span end must not throw into the request path.
        }
    }

    override fun end(throwable: Throwable) {
        if (!ended.compareAndSet(false, true)) {
            return
        }
        try {
            if (delegate.isRecording) {
                delegate.setStatus(StatusCode.ERROR)
                delegate.recordException(throwable)
            }
        } catch (_: Exception) {
            // OBS-30: error recording must not skip span end or propagate.
        } finally {
            try {
                delegate.end()
            } catch (_: Exception) {
                // OBS-30: span end must not throw into the request path.
            }
        }
    }

    override fun toString(): String = "OpenTelemetrySpan(traceId=$traceId, spanId=$spanId, isRecording=$isRecording)"
}

private fun extractTraceId(span: OtelSpan): String =
    try {
        span.spanContext?.traceId.takeUnless { it.isNullOrEmpty() } ?: TraceId.getInvalid()
    } catch (_: Exception) {
        TraceId.getInvalid()
    }

private fun extractSpanId(span: OtelSpan): String =
    try {
        span.spanContext?.spanId.takeUnless { it.isNullOrEmpty() } ?: SpanId.getInvalid()
    } catch (_: Exception) {
        SpanId.getInvalid()
    }

internal inline fun applyAttribute(
    key: String,
    value: Any,
    putString: (String, String) -> Unit,
    putLong: (String, Long) -> Unit,
    putDouble: (String, Double) -> Unit,
    putBoolean: (String, Boolean) -> Unit,
) {
    if (key.isEmpty()) {
        return
    }
    try {
        when (value) {
            is String -> putString(key, value)
            is Long -> putLong(key, value)
            is Int -> putLong(key, value.toLong())
            is Short -> putLong(key, value.toLong())
            is Byte -> putLong(key, value.toLong())
            is Double -> putDouble(key, value)
            is Float -> putDouble(key, value.toDouble())
            is Boolean -> putBoolean(key, value)
            else -> putString(key, value.toString())
        }
    } catch (_: Exception) {
        // OBS-30: attribute conversion failures must never propagate into the request path.
    }
}
