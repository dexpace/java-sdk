/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.config.Configuration
import java.util.Locale

/**
 * Granularity of HTTP logging emitted by [Logging] (SD-62, SD-64, OBS-34, OBS-35).
 *
 * Levels are ordered by verbosity ([NONE] < [HEADERS] < [BODY_AND_HEADERS]). An application
 * configures a default level on [Logging.Builder.level] and may override it per call through
 * [Logging.LEVEL] in [org.dexpace.sdk.core.http.request.RequestOptions]; an upstream interceptor
 * may only lower the effective level via [org.dexpace.sdk.core.http.pipeline.Chain.with].
 */
public enum class HttpLogLevel {
    /**
     * No `http.request`, `http.response`, or `http.response.body` log events are emitted.
     *
     * Tracing spans still start and end when a [org.dexpace.sdk.core.instrumentation.Tracer] is
     * configured on [Logging] (OBS-34). When neither logging nor tracing is active for a call,
     * the runtime skips the logging stage without allocating a frame (OBS-45).
     */
    NONE,

    /** Logs method, redacted URL, status, duration, and allow-listed headers without body capture. */
    HEADERS,

    /**
     * Logs headers plus bounded request and response body previews capped at
     * [Logging.Builder.bodyPreviewMaxBytes].
     *
     * Response bodies are observed as the caller reads them without read-ahead by default; opt-in
     * read-ahead via [Logging.Builder.enableReadAheadPreview] applies only to known-length non-SSE
     * bodies at or below the preview cap.
     */
    BODY_AND_HEADERS,
    ;

    public companion object {
        /**
         * Resolves an [HttpLogLevel] by looking [key] up in [source] (OBS-35).
         *
         * Resolution passes through [Configuration.get] (explicit override, environment variable,
         * normalized system property). Parsing trims surrounding whitespace and matches enum names
         * case-insensitively. Returns [default] (which itself defaults to [NONE]) when [key] is
         * absent, empty, or holds an unrecognized value.
         */
        @JvmStatic
        @JvmOverloads
        public fun fromConfiguration(
            key: String,
            source: Configuration,
            default: HttpLogLevel = NONE,
        ): HttpLogLevel {
            val raw = source.get(key) ?: return default
            val name = raw.trim().uppercase(Locale.US)
            return entries.firstOrNull { it.name == name } ?: default
        }
    }
}
