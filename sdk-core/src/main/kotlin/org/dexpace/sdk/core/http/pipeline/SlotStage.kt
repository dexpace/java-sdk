/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.Span
import java.io.IOException

/** Fixed runtime slot identifiers in outer-to-inner execution order (PIPE-46). */
internal enum class SlotKind(
    val displayName: String,
) {
    REDIRECT("Redirect"),
    RETRY("Retry"),
    RATE_LIMIT("RateLimit"),
    AUTH("Auth"),
    TRACING("Tracing"),
    LOGGING("Logging"),
    DECOMPRESSION("Decompression"),
}

/**
 * Runtime stage contract implemented by the seven built-in plugin slots (Redirect, Retry,
 * RateLimit, Auth, Tracing, Logging, Decompression). Configured exclusively via
 * `@JvmSynthetic internal` builder methods (SD-36).
 */
internal interface SlotStage {
    /** Human-readable slot description included in [HttpPipeline.describe]. */
    val description: String

    /**
     * Returns `true` when this slot has work for [call]; returning `false` lets [Call.descend]
     * skip the slot inline without allocating a coroutine frame (SD-62).
     */
    fun isActiveFor(
        call: Call,
        chainAttributes: ChainAttributes?,
    ): Boolean = true

    /**
     * Executes this slot around downstream stage [nextStage], invoking `call.descend(...)` zero,
     * one, or multiple times as the slot's policy dictates.
     */
    @Throws(IOException::class)
    suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response
}

/**
 * Call-span lifecycle registered by [org.dexpace.sdk.core.http.pipeline.plugins.Tracing] (SD-62).
 */
internal interface CallSpanLifecycle {
    /**
     * Starts the call-level span for [call] and [request] on the thread that called `send` or
     * `sendAsync`, whose current span is its parent, or returns `null` to open none.
     */
    fun start(
        call: Call,
        request: Request,
    ): Span?

    /**
     * Ends [span] once the call ended with [response] or [error], letting a throwing tracer's
     * exception propagate (`OBS-20`).
     */
    fun finish(
        span: Span,
        response: Response?,
        error: Throwable?,
    )
}

/** Compiled stage descriptor stored in [CallPlan.stages]. */
internal sealed class Stage {
    internal class PositionStage(
        val position: Position,
        val interceptors: Array<Interceptor>,
        val onRequest: Array<RequestHook>,
        val onResponse: Array<ResponseHook>,
        val onFailure: Array<FailureHook>,
    ) : Stage() {
        val hasInterceptors: Boolean = interceptors.isNotEmpty()
        val hasAfter: Boolean = onResponse.isNotEmpty() || onFailure.isNotEmpty()
    }

    internal class SlotDescriptor(
        val kind: SlotKind,
        val stage: SlotStage,
    ) : Stage()

    internal object OutboundSecretFilterStage : Stage()

    internal object TransportStage : Stage()
}
