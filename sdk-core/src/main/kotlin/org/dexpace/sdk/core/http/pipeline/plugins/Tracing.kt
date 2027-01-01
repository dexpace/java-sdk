/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.SlotKind
import org.dexpace.sdk.core.instrumentation.NoopTracer
import org.dexpace.sdk.core.instrumentation.Tracer

/**
 * Built-in distributed tracing plugin for [HttpPipeline] (SD-62, OBS-20, OBS-30, OBS-34, OBS-44).
 *
 * Opens one call span around the whole call and one child span per transport attempt, recording
 * semantic HTTP attributes with URL redaction governed by the pipeline's secret registry and
 * [Logging.Builder.allowedQueryParameterNames] (defaulting to
 * [org.dexpace.sdk.core.instrumentation.UrlRedactor.DEFAULT_ALLOWED] when [Logging] is absent).
 *
 * The call span starts on the thread that calls `send` or `sendAsync`, so the span current there
 * is its parent, and it ends once on every exit. A call cancelled in its executor's queue ends its
 * span when the executor reaches it; an executor that drops the call instead, as `shutdownNow`
 * does, leaves the span open.
 *
 * In hooks, and on the thread that runs the transport, the current span is the call span, not the
 * attempt span, so a `traceparent` injected there names the call span.
 *
 * Fills a slot of its own (PIPE-46), so spans open whatever the level of [Logging], and with no
 * [Logging] installed. SD-62 made the tracer an option of [Logging]; this plugin supersedes that part.
 * When configured with [NoopTracer], [install] configures neither slot nor call span so tracing
 * adds zero per-call overhead.
 *
 * When [Logging] is also installed, `Tracing` wraps it so structured request, response, and failure
 * log events correlate with the active attempt span's MDC context (`trace.id`, `span.id`).
 *
 * ## Thread-safety
 * Immutable after construction and safe to share concurrently across calls and derived pipelines.
 */
public class Tracing private constructor(
    @get:JvmSynthetic
    internal val tracer: Tracer,
) : HttpPlugin {
    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        if (tracer === NoopTracer) {
            return
        }
        builder.configureSlot(SlotKind.TRACING, TracingStage(tracer))
        builder.configureCallSpan(TracingCallSpanLifecycle(tracer))
    }

    /**
     * Returns a new [Builder] seeded with this instance's configuration so callers can derive a
     * modified variant without mutating this plugin.
     */
    public fun newBuilder(): Builder = Builder.from(this)

    override fun toString(): String = "Tracing(tracer=configured)"

    /**
     * Mutable builder for [Tracing]. Obtain via [Tracing.builder] or [Tracing.newBuilder].
     *
     * Not thread-safe; confine to one thread until [build] returns an immutable [Tracing] plugin.
     */
    public class Builder private constructor() : SdkBuilder<Tracing> {
        private var tracer: Tracer? = null

        /**
         * Sets the [Tracer] used to open one call span per call and one child span per transport
         * attempt.
         *
         * The call span starts on the thread that calls `send` or `sendAsync`, so the span current
         * there is its parent, and it ends once on every exit. A call cancelled in its executor's
         * queue ends its span when the executor reaches it; an executor that drops the call instead,
         * as `shutdownNow` does, leaves the span open.
         *
         * In hooks, and on the thread that runs the transport, the current span is the call span,
         * not the attempt span, so a `traceparent` injected there names the call span.
         */
        public fun tracer(value: Tracer): Builder = apply { tracer = value }

        private fun copyFrom(source: Tracing): Builder =
            apply {
                tracer = source.tracer
            }

        /**
         * Validates configuration and constructs an immutable [Tracing] plugin.
         *
         * @throws IllegalStateException if [tracer] was not configured.
         */
        override fun build(): Tracing {
            val configured = checkNotNull(tracer) { "Tracing requires a tracer" }
            return Tracing(configured)
        }

        override fun toString(): String = "Tracing.Builder(tracer=${if (tracer != null) "configured" else "none"})"

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: Tracing): Builder = Builder().copyFrom(source)
        }
    }

    public companion object {
        /** Plugin identifier (`"dexpace.tracing"`) used for installation and replacement. */
        public const val ID: String = "dexpace.tracing"

        /** Creates an immutable [Tracing] plugin backed by [tracer]. */
        @JvmStatic
        public fun create(tracer: Tracer): Tracing = Tracing(tracer)

        /** Returns a fresh [Builder]. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()
    }
}
