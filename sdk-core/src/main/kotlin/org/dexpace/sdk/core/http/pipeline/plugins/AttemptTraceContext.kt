/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.request.AttributeKey
import org.dexpace.sdk.core.instrumentation.Span

/**
 * Per-attempt tracing state propagated downstream from [TracingStage] to [LoggingStage] via
 * attempt-scoped [org.dexpace.sdk.core.http.pipeline.ChainAttributes].
 *
 * Carrying the span and pre-redacted URL in chain attributes keeps untraced calls free of extra
 * fields on [org.dexpace.sdk.core.client.Call] (`PIPE-56`) and avoids redacting the same request
 * URL twice when both [Tracing] and [Logging] are installed. The URL needs no second allow-list:
 * [Logging.install] gives the plan the list its own stage reads, so both redact alike.
 */
internal class AttemptTraceContext(
    val span: Span,
    val redactedUrl: String,
    val secretQueryParamNames: Set<String>,
)

@get:JvmSynthetic
internal val ATTEMPT_TRACE_CONTEXT_KEY: AttributeKey<AttemptTraceContext> =
    AttributeKey.of("dexpace.internal.attempt-trace", AttemptTraceContext::class.java)

@JvmSynthetic
internal fun errorTypeOf(t: Throwable): String = t.javaClass.name
