/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

import org.slf4j.MDC

/**
 * Immutable snapshot of a thread's SLF4J MDC at the moment of [capture]. Internal to `sdk-core`
 * for bridging MDC across async boundaries — the boundary captures on the caller's thread,
 * then the executing thread (which may be a different worker, coroutine dispatcher, event-loop,
 * etc.) calls [withMdc] or [restore] to install the captured map for the duration of the work.
 *
 * Thread-safety: the snapshot itself is immutable and safe to share. The MDC mutations done
 * by [restore] / [withMdc] affect only the calling thread's MDC, per SLF4J semantics.
 */
internal class MdcSnapshot private constructor(
    private val snapshot: Map<String, String>?,
) {
    /**
     * Replaces the current thread's MDC with the captured snapshot. Calling this on a thread
     * that already has MDC entries discards them — use [withMdc] instead when you want to
     * preserve the executing thread's MDC after the block.
     */
    internal fun restore() {
        if (snapshot == null) {
            MDC.clear()
        } else {
            MDC.setContextMap(snapshot)
        }
    }

    /**
     * Saves the current thread's MDC, installs this snapshot for the duration of [block],
     * then restores the previously-saved MDC on exit — including when [block] throws.
     */
    internal inline fun <T> withMdc(block: () -> T): T {
        val previous = capture()
        restore()
        try {
            return block()
        } finally {
            previous.restore()
        }
    }

    internal companion object {
        /**
         * Captures the current thread's MDC into an immutable snapshot. Safe to call even when
         * no MDC adapter is installed (the captured snapshot will be `null`, treated as
         * "empty" by [restore] and [withMdc]).
         */
        internal fun capture(): MdcSnapshot = MdcSnapshot(MDC.getCopyOfContextMap())
    }
}
