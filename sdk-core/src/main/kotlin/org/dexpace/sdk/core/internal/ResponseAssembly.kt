/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.instrumentation.ClientLogger

/**
 * Shared inbound response-assembly helpers for reference [org.dexpace.sdk.core.client.HttpTransport]
 * adapters (SD-105).
 *
 * Centralises:
 * - lenient inbound header copying (preserving non-ASCII obs-text while dropping control characters),
 * - `Content-Type` and `Content-Length` parsing with safe fallbacks,
 * - closing both the constructed [ResponseBody] and native response resource when adaptation throws
 *   (TRANSPORT-22), and
 * - attaching a transport's abort hook to a response produced under [Call.NONE] so direct callers
 *   still abort blocked body reads on cross-thread close (SD-27, SD-105).
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public object ResponseAssembly {
    /**
     * Copies one inbound response header into [headersBuilder], preserving non-ASCII obs-text via
     * [Headers.Builder.addUnsafeNonAscii] and dropping any header carrying forbidden control bytes
     * with a verbose log under [droppedEvent].
     */
    public fun addInboundHeader(
        headersBuilder: Headers.Builder,
        name: String,
        value: String,
        logger: ClientLogger,
        droppedEvent: String,
    ) {
        try {
            headersBuilder.addUnsafeNonAscii(name, value)
        } catch (e: IllegalArgumentException) {
            logger.atVerbose()
                .event(droppedEvent)
                .field("name", name)
                .cause(e)
                .log("dropping malformed inbound header from response")
        }
    }

    /**
     * Parses a `Content-Type` header value into an SDK [MediaType], returning `null` when [rawValue]
     * is absent or malformed.
     */
    public fun parseContentType(rawValue: String?): MediaType? {
        if (rawValue == null) {
            return null
        }
        return try {
            MediaType.parse(rawValue)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    /**
     * Parses a `Content-Length` header value into a non-negative [Long], or `-1L` when [rawValue] is
     * absent, non-numeric, or negative.
     */
    public fun parseContentLength(rawValue: String?): Long {
        if (rawValue == null) {
            return -1L
        }
        val parsed = rawValue.toLongOrNull() ?: return -1L
        return if (parsed >= 0L) parsed else -1L
    }

    /**
     * Runs [assemble] to construct a [Response], closing any tracked [ResponseBody] and then
     * [nativeResource] if [assemble] throws. Close failures are attached as suppressed exceptions on
     * the original throwable so the primary failure always propagates (TRANSPORT-22).
     */
    public fun adaptOrClose(
        nativeResource: AutoCloseable?,
        assemble: (trackBody: (ResponseBody) -> Unit) -> Response,
    ): Response {
        var sdkBody: ResponseBody? = null
        return try {
            assemble { created -> sdkBody = created }
        } catch (t: Throwable) {
            try {
                sdkBody?.close()
            } catch (closeError: Throwable) {
                t.addSuppressed(closeError)
            } finally {
                try {
                    nativeResource?.close()
                } catch (closeError: Throwable) {
                    t.addSuppressed(closeError)
                }
            }
            throw t
        }
    }

    /**
     * Attaches [abortHook] directly to [response] when [call] is [Call.NONE] (a direct
     * `execute(request)` call or fast path 1, where `Call.onAbort` is a no-op), so cross-thread
     * stream close can still abort a blocked socket read (SD-27, SD-105). For pipeline calls
     * (`call !== Call.NONE`) the engine attaches [call] itself before delivery.
     */
    public fun attachAbortHook(
        response: Response,
        call: Call,
        abortHook: Runnable,
    ): Response {
        if (call === Call.NONE) {
            response.abortHandle = abortHook
        }
        return response
    }
}
