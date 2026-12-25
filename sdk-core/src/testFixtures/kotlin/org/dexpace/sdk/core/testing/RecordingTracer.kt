/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.instrumentation.Span
import org.dexpace.sdk.core.instrumentation.Tracer
import org.dexpace.sdk.core.instrumentation.TracingScope
import java.util.Collections
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Thread-safe test [Tracer] recording every started [RecordingSpan] along with its parent at
 * start, attributes, error status, and completion latch.
 */
class RecordingTracer : Tracer {
    /** All spans started through this tracer, in start order. */
    val spans: MutableList<RecordingSpan> = CopyOnWriteArrayList()

    private val currentSpan: ThreadLocal<RecordingSpan?> = ThreadLocal()

    override fun startSpan(
        name: String,
        attributes: Map<String, Any>,
    ): Span {
        val span = RecordingSpan(name, LinkedHashMap(attributes), currentSpan.get(), currentSpan)
        spans.add(span)
        return span
    }
}

/**
 * Span produced by [RecordingTracer], exposing recorded attributes, error type, end state, and a
 * [CountDownLatch] that counts down on [end].
 */
class RecordingSpan internal constructor(
    val name: String,
    val initialAttributes: Map<String, Any>,
    val parentAtStart: RecordingSpan?,
    private val currentSpan: ThreadLocal<RecordingSpan?>,
) : Span {
    override val isRecording: Boolean = true
    override val traceId: String = "00000000000000000000000000000000"
    override val spanId: String = "0000000000000000"

    /** Synchronized view of initial and later-set attributes. */
    val attributes: MutableMap<String, Any> = Collections.synchronizedMap(LinkedHashMap(initialAttributes))

    /** Counts down once [end] is called. */
    val endedLatch: CountDownLatch = CountDownLatch(1)

    /** Error type passed to [setError], or `null` if unset. */
    @Volatile
    var errorType: String? = null
        private set

    private val ends = AtomicInteger()

    /** How many times [end] has been called. */
    val endCount: Int
        get() = ends.get()

    /** `true` once [end] has been called. */
    val ended: Boolean
        get() = endCount > 0

    /** Throwable passed to [end], or `null` when ended normally or still open. */
    @Volatile
    var endedThrowable: Throwable? = null
        private set

    override fun setAttribute(
        key: String,
        value: Any,
    ): Span {
        attributes[key] = value
        return this
    }

    override fun setError(errorType: String): Span {
        this.errorType = errorType
        return this
    }

    override fun makeCurrent(): TracingScope {
        val previous = currentSpan.get()
        currentSpan.set(this)
        return TracingScope {
            if (previous == null) {
                currentSpan.remove()
            } else {
                currentSpan.set(previous)
            }
        }
    }

    override fun end() {
        ends.incrementAndGet()
        endedLatch.countDown()
    }

    override fun end(throwable: Throwable) {
        endedThrowable = throwable
        ends.incrementAndGet()
        endedLatch.countDown()
    }
}
