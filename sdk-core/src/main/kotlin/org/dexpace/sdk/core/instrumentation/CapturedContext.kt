/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

/**
 * Immutable context snapshot carried by a `Call` for restoration on any thread (SD-47, CALL-10,
 * CALL-11).
 *
 * Restore order is fixed:
 * 1. The built-in SLF4J MDC propagator (when SLF4J is loadable on the classpath).
 * 2. Application propagators registered via `HttpPipeline.Builder.addContextPropagator(...)`, in registration
 *    order.
 * 3. The call's tracing span (`Span.makeCurrentWithMdc()`), last so `trace.id` and
 *    `span.id` sit on top of the restored MDC and the span sits on top of any restored tracing
 *    context.
 *
 * Closing the returned [ContextScope] closes every opened inner scope in exact reverse order,
 * restoring the executing thread's prior state even when work or a scope close throws.
 *
 * Usage:
 * - Kotlin: `call.context.restore().use { … }`
 * - Java: `try (ContextScope scope = call.getContext().restore()) { … }`
 */
public class CapturedContext private constructor(
    private val restorers: Array<ContextSnapshot>,
    private val supportsCallSpan: Boolean,
) {
    @Volatile
    @get:JvmSynthetic
    @set:JvmSynthetic
    internal var callSpan: Span? = null

    /**
     * Restores the captured context on the current thread in the fixed order (MDC, application
     * propagators in registration order, then the call span) and returns a [ContextScope] whose
     * [ContextScope.close] restores the thread's prior context in reverse order.
     */
    public fun restore(): ContextScope {
        val span = callSpan
        val count = restorers.size
        if (count == 0 && span == null) {
            return noopContextScope
        }
        if (count == 1 && span == null) {
            return restorers[0].restore()
        }
        if (count == 0 && span != null) {
            val spanScope = MdcPropagator.activateSpan(span)
            return ContextScope { spanScope.close() }
        }
        return restoreComposite(restorers, span)
    }

    /** Records the call's started [span], which every later [restore] makes current last. */
    @JvmSynthetic
    internal fun attachCallSpan(span: Span) {
        if (supportsCallSpan) {
            callSpan = span
        }
    }

    internal companion object {
        private val emptyRestorers: Array<ContextSnapshot> = emptyArray()

        /**
         * Shared empty context with zero restorers, used for blocking `send`, `Call.NONE`, and
         * async calls when SLF4J is absent and no application propagators are registered.
         */
        @get:JvmSynthetic
        internal val empty: CapturedContext = CapturedContext(emptyRestorers, supportsCallSpan = false)

        /**
         * Shared empty-MDC context for async calls when SLF4J is loadable, the caller's MDC is
         * empty, no application propagators are registered, and no call span is configured
         * (§6.2.3 rule 3). Allocates nothing per call while still clearing stale MDC on pooled
         * executor threads.
         */
        private val emptyMdc: CapturedContext? =
            MdcPropagator.emptyRestorer?.let { restorer ->
                CapturedContext(arrayOf(restorer), supportsCallSpan = false)
            }

        /** Allocates a per-call context carrying only the call span (used by blocking `send`). */
        @JvmSynthetic
        internal fun forCallSpanOnly(): CapturedContext = CapturedContext(emptyRestorers, supportsCallSpan = true)

        /**
         * Captures context on the calling thread through every propagator in [propagators]
         * (ordered: built-in MDC propagator first when available, then user propagators in
         * registration order).
         *
         * Shares [empty] or [emptyMdc] whenever nothing was captured and [bindCallSpan] is
         * `false` (§6.2.3 rule 3).
         */
        @JvmSynthetic
        internal fun capture(
            propagators: Array<ContextPropagator>,
            bindCallSpan: Boolean,
        ): CapturedContext {
            if (propagators.isEmpty()) {
                return if (bindCallSpan) forCallSpanOnly() else empty
            }
            if (!bindCallSpan && propagators.size == 1 && propagators[0] === MdcPropagator.instance) {
                val restorer = propagators[0].capture()
                if (restorer === MdcPropagator.emptyRestorer) {
                    return emptyMdc ?: empty
                }
                return CapturedContext(arrayOf(restorer), supportsCallSpan = false)
            }
            val captured = Array(propagators.size) { index -> propagators[index].capture() }
            return CapturedContext(captured, supportsCallSpan = bindCallSpan)
        }
    }
}

private fun openRestorers(restorers: Array<ContextSnapshot>): Array<ContextScope?> {
    if (restorers.isEmpty()) {
        return emptyScopes
    }
    val scopes = arrayOfNulls<ContextScope>(restorers.size)
    var opened = 0
    try {
        for (i in restorers.indices) {
            scopes[i] = restorers[i].restore()
            opened = i + 1
        }
        return scopes
    } catch (t: Throwable) {
        closeReverseQuietly(scopes, opened, t)
        throw t
    }
}

private fun restoreComposite(
    restorers: Array<ContextSnapshot>,
    span: Span?,
): ContextScope {
    val scopes = openRestorers(restorers)
    val spanScope =
        if (span != null) {
            try {
                MdcPropagator.activateSpan(span)
            } catch (t: Throwable) {
                closeReverseQuietly(scopes, scopes.size, t)
                throw t
            }
        } else {
            null
        }
    return CompositeContextScope(scopes, spanScope)
}

private fun closeReverseQuietly(
    scopes: Array<ContextScope?>,
    openedCount: Int,
    primary: Throwable,
) {
    for (i in openedCount - 1 downTo 0) {
        val scope = scopes[i] ?: continue
        scopes[i] = null
        try {
            scope.close()
        } catch (suppressed: Throwable) {
            if (suppressed !== primary) {
                primary.addSuppressed(suppressed)
            }
        }
    }
}

private fun closeAllReverse(
    scopes: Array<ContextScope?>,
    spanScope: TracingScope?,
) {
    var failure: Throwable? = null
    if (spanScope != null) {
        try {
            spanScope.close()
        } catch (t: Throwable) {
            failure = t
        }
    }
    for (i in scopes.size - 1 downTo 0) {
        val scope = scopes[i] ?: continue
        scopes[i] = null
        try {
            scope.close()
        } catch (t: Throwable) {
            if (failure == null) {
                failure = t
            } else if (failure !== t) {
                failure.addSuppressed(t)
            }
        }
    }
    if (failure != null) {
        throw failure
    }
}

private class CompositeContextScope(
    private val scopes: Array<ContextScope?>,
    private var spanScope: TracingScope?,
) : ContextScope {
    override fun close() {
        val activeSpan = spanScope
        spanScope = null
        closeAllReverse(scopes, activeSpan)
    }
}

private val emptyScopes: Array<ContextScope?> = emptyArray()
