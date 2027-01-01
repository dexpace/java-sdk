/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.slf4j.MDC

/**
 * Built-in SLF4J MDC context propagator (CALL-10, OBS-24, ASYNC-9, ASYNC-11).
 */
internal object MdcPropagator {
    /** The built-in MDC [ContextPropagator]. */
    @get:JvmSynthetic
    internal val instance: ContextPropagator = Slf4jMdcPropagator

    /**
     * Shared [ContextSnapshot] returned when the caller's MDC was empty (zero per-call allocation).
     */
    @get:JvmSynthetic
    internal val emptyRestorer: ContextSnapshot = Slf4jMdcPropagator.emptyRestorer

    /**
     * Activates [span] on the current thread, pushing `trace.id`/`span.id` onto SLF4J MDC.
     */
    @JvmSynthetic
    internal fun activateSpan(span: Span): TracingScope = span.makeCurrentWithMdc()
}

/** SLF4J-backed implementation of [ContextPropagator]. */
private object Slf4jMdcPropagator : ContextPropagator {
    /**
     * Shared restorer for an empty caller MDC (§6.2.3 rule 3, OBS-24, ASYNC-9).
     *
     * When the executing thread's MDC is also empty, returns the shared [clearMdcScope] with zero
     * allocation, so what user code puts there during the segment does not stay on the thread. When
     * the executing thread carries stale entries (e.g. from an earlier pooled task), clears MDC for
     * the segment and restores the stale map on close.
     */
    val emptyRestorer: ContextSnapshot =
        ContextSnapshot {
            val previous = MDC.getCopyOfContextMap()
            if (previous.isNullOrEmpty()) {
                clearMdcScope
            } else {
                MDC.clear()
                ContextScope {
                    MDC.setContextMap(previous)
                }
            }
        }

    override fun capture(): ContextSnapshot {
        val captured = MDC.getCopyOfContextMap()
        return if (captured.isNullOrEmpty()) emptyRestorer else NonEmptyMdcRestorer(captured)
    }
}

private class NonEmptyMdcRestorer(
    private val captured: Map<String, String>,
) : ContextSnapshot {
    override fun restore(): ContextScope {
        val previous = MDC.getCopyOfContextMap()
        MDC.setContextMap(captured)
        return if (previous.isNullOrEmpty()) {
            clearMdcScope
        } else {
            ContextScope {
                MDC.setContextMap(previous)
            }
        }
    }
}

private val clearMdcScope: ContextScope =
    ContextScope {
        MDC.clear()
    }
