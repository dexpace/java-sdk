/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.slf4j.MDC

/**
 * Built-in SLF4J MDC context propagator and class-presence probe (SD-48, §6.2.3 rule 3, OBS-24,
 * ASYNC-9, ASYNC-11).
 *
 * Probes `org.slf4j.MDC` once via `Class.forName(..., false, loader)`. Every direct reference to
 * `org.slf4j.MDC` is isolated in separate classes ([Slf4jMdcPropagator], [NonEmptyMdcRestorer],
 * [Slf4jSpanActivator]) so loading [MdcPropagator] when SLF4J is absent from the runtime classpath
 * never triggers `NoClassDefFoundError`.
 */
internal object MdcPropagator {
    /** `true` iff `org.slf4j.MDC` is loadable by this class loader. */
    internal val isSlf4jAvailable: Boolean = probeSlf4jMdc()

    /** The built-in MDC [ContextPropagator], or `null` when SLF4J is absent from the classpath. */
    internal val instance: ContextPropagator? =
        if (isSlf4jAvailable) {
            Slf4jMdcPropagator
        } else {
            null
        }

    /**
     * Shared [Restorer] returned when the caller's MDC was empty (zero per-call allocation), or
     * `null` when SLF4J is absent.
     */
    internal val emptyRestorer: Restorer? =
        if (isSlf4jAvailable) {
            Slf4jMdcPropagator.EMPTY_RESTORER
        } else {
            null
        }

    /**
     * Activates [span] on the current thread, pushing `trace.id`/`span.id` onto SLF4J MDC when
     * SLF4J is available and falling back to [Span.makeCurrent] when SLF4J is absent.
     */
    internal fun activateSpan(span: Span): TracingScope =
        if (isSlf4jAvailable) {
            Slf4jSpanActivator.activate(span)
        } else {
            span.makeCurrent()
        }

    private fun probeSlf4jMdc(): Boolean =
        try {
            Class.forName("org.slf4j.MDC", false, MdcPropagator::class.java.classLoader)
            true
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }
}

/**
 * SLF4J-backed implementation of [ContextPropagator], loaded only when
 * [MdcPropagator.isSlf4jAvailable] is `true`.
 */
private object Slf4jMdcPropagator : ContextPropagator {
    /**
     * Shared restorer for an empty caller MDC (§6.2.3 rule 3, OBS-24, ASYNC-9).
     *
     * When the executing thread's MDC is also empty, returns [NOOP_CONTEXT_SCOPE] with zero
     * allocation. When the executing thread carries stale entries (e.g. from an earlier pooled
     * task), clears MDC for the segment and restores the stale map on close.
     */
    val EMPTY_RESTORER: Restorer =
        Restorer {
            val previous = MDC.getCopyOfContextMap()
            if (previous == null || previous.isEmpty()) {
                NOOP_CONTEXT_SCOPE
            } else {
                MDC.clear()
                ContextScope {
                    MDC.setContextMap(previous)
                }
            }
        }

    override fun capture(): Restorer {
        val captured = MDC.getCopyOfContextMap()
        if (captured == null || captured.isEmpty()) {
            return EMPTY_RESTORER
        }
        return NonEmptyMdcRestorer(captured)
    }
}

private class NonEmptyMdcRestorer(
    private val captured: Map<String, String>,
) : Restorer {
    override fun restore(): ContextScope {
        val previous = MDC.getCopyOfContextMap()
        MDC.setContextMap(captured)
        return if (previous == null || previous.isEmpty()) {
            CLEAR_MDC_SCOPE
        } else {
            ContextScope {
                MDC.setContextMap(previous)
            }
        }
    }
}

private val CLEAR_MDC_SCOPE: ContextScope =
    ContextScope {
        MDC.clear()
    }

/** Separate class so `SpanLoggingExtensions` (which imports `org.slf4j.MDC`) loads only when SLF4J is present. */
private object Slf4jSpanActivator {
    fun activate(span: Span): TracingScope = span.makeCurrentWithLoggingContext()
}
