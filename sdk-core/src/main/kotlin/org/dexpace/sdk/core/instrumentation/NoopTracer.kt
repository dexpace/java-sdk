/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.instrumentation

/**
 * [Tracer] implementation that returns the shared [Span.NOOP] singleton for every [startSpan]
 * call — zero allocation, no recording. Stands in where a [Tracer] is required but nothing should
 * be recorded; a pipeline that installs no [org.dexpace.sdk.core.http.pipeline.plugins.Tracing]
 * needs none.
 */
public object NoopTracer : Tracer {
    override fun startSpan(
        name: String,
        attributes: Map<String, Any>,
    ): Span = Span.NOOP
}
