/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("SpanExtensions")

package org.dexpace.sdk.core.instrumentation

import org.slf4j.MDC

/**
 * Activates [this] span via [Span.makeCurrent] and additionally pushes `trace.id` and
 * `span.id` onto SLF4J MDC for the lifetime of the returned scope. Closing the scope
 * restores any previous MDC values for those keys (or removes them if previously unset),
 * then closes the underlying scope.
 *
 * For a span whose [Span.traceId] or [Span.spanId] is all zeros (no trace identity, e.g.
 * [Span.NOOP]), the MDC push is skipped and the call delegates straight to [Span.makeCurrent].
 * A non-recording span carrying valid identifiers (such as a sampled-out OpenTelemetry span)
 * still receives the MDC keys.
 *
 * ## Propagation caveat
 *
 * MDC is per-thread. The keys pushed here are visible to log events emitted on **this**
 * thread between activation and close, but they do NOT automatically propagate across
 * [java.util.concurrent.CompletableFuture] continuations or coroutine suspensions. For
 * coroutine callers, use `kotlinx-coroutines-slf4j`'s `MDCContext` element. For raw
 * future chains, capture and restore manually.
 */
public fun Span.makeCurrentWithLoggingContext(): TracingScope {
    // Check ids BEFORE calling makeCurrent so a span with no trace identity whose
    // makeCurrent() returns a distinct scope still returns that scope unwrapped.
    val trace = traceId
    val span = spanId
    if (isAllZeros(trace) || isAllZeros(span)) {
        return makeCurrent()
    }
    val inner = makeCurrent()
    val prevTraceId = MDC.get(MDC_TRACE_ID)
    val prevSpanId = MDC.get(MDC_SPAN_ID)
    MDC.put(MDC_TRACE_ID, trace)
    MDC.put(MDC_SPAN_ID, span)
    return TracingScope {
        try {
            restoreMdc(MDC_TRACE_ID, prevTraceId)
            restoreMdc(MDC_SPAN_ID, prevSpanId)
        } finally {
            inner.close()
        }
    }
}

private fun isAllZeros(id: String): Boolean {
    for (ch in id) {
        if (ch != '0') {
            return false
        }
    }
    return true
}

/**
 * Restores a single MDC [key] to its [previous] value: removes the key when it was previously
 * unset, otherwise re-puts the captured value.
 */
private fun restoreMdc(
    key: String,
    previous: String?,
) {
    if (previous == null) {
        MDC.remove(key)
    } else {
        MDC.put(key, previous)
    }
}

/** Reserved W3C invalid trace id (32 hex zeros). */
internal const val INVALID_TRACE_ID: String = "00000000000000000000000000000000"

/** Reserved W3C invalid span id (16 hex zeros). */
internal const val INVALID_SPAN_ID: String = "0000000000000000"

/** SLF4J MDC key for the W3C trace id. Lowercase-dotted to match the SDK's field-naming convention. */
internal const val MDC_TRACE_ID: String = "trace.id"

/** SLF4J MDC key for the W3C span id. */
internal const val MDC_SPAN_ID: String = "span.id"
