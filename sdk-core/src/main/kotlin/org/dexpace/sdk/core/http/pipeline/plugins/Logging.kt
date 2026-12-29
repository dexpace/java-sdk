/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.request.AttributeKey
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import java.util.Collections

/**
 * Built-in HTTP logging plugin for [HttpPipeline] (SD-62, SD-63, SD-64, OBS-17, OBS-18,
 * OBS-34, OBS-45, OBS-46, TRUST-5).
 *
 * Emits structured `http.request`, `http.response`, and `http.response.body` log events with
 * allow-listed headers and redacted URLs, and configures pipeline-wide event redaction allow-lists.
 * For distributed tracing spans, install [Tracing] separately.
 *
 * ## Effective log level (`OBS-46`, `CALL-13`)
 * - Base level: [LEVEL] from the call's merged
 *   [org.dexpace.sdk.core.http.request.RequestOptions], falling back to this plugin's configured
 *   level.
 * - Downstream narrowing: a [LEVEL] attribute attached by an upstream interceptor via
 *   [org.dexpace.sdk.core.http.pipeline.Chain.with] applies only when strictly lower than the base
 *   level; interceptors can quiet logging but can never raise it.
 * - Side calls: capped at [HttpLogLevel.HEADERS] so side requests never log bodies.
 *
 * ## Zero-cost [HttpLogLevel.NONE] (`OBS-45`)
 * Installing `Logging` at [HttpLogLevel.NONE] keeps the slot in the compiled plan so per-call
 * options can still raise the level, while the engine skips the slot inline without allocating a
 * frame for every call whose effective level is [HttpLogLevel.NONE].
 *
 * ## Secret hygiene (`TRUST-5`, `OBS-18`)
 * Any header or query parameter in the pipeline's secret registry (built-in secret headers plus
 * registered secret header / query parameter names) is never logged verbatim, even when
 * allow-listed.
 *
 * ## Thread-safety
 * Immutable after [Builder.build] and safe to share concurrently across calls and derived
 * pipelines.
 */
@Suppress("LongParameterList")
public class Logging private constructor(
    @get:JvmSynthetic
    internal val level: HttpLogLevel,
    @get:JvmSynthetic
    internal val allowedHeaderNames: Set<HttpHeaderName>,
    @get:JvmSynthetic
    internal val allowedHeaderLowerNames: Set<String>,
    @get:JvmSynthetic
    internal val allowedQueryParameterNames: Set<String>,
    @get:JvmSynthetic
    internal val allowedQueryParameterLowerNames: Set<String>,
    @get:JvmSynthetic
    internal val logRedactedHeaderNames: Boolean,
    @get:JvmSynthetic
    internal val bodyPreviewMaxBytes: Int,
    @get:JvmSynthetic
    internal val enableReadAheadPreview: Boolean,
    private val configuredLogger: ClientLogger?,
) : HttpPlugin {
    override val id: String
        get() = ID

    @JvmSynthetic
    internal fun effectiveLogger(): ClientLogger? = configuredLogger ?: defaultLogger

    override fun install(builder: HttpPipeline.Builder) {
        builder.configureLoggingSlot(LoggingStage(this))
        builder.configureEventRedaction(allowedHeaderLowerNames, allowedQueryParameterLowerNames)
    }

    /**
     * Returns a new [Builder] seeded with this instance's configuration so callers can derive a
     * modified variant without mutating this plugin.
     */
    public fun newBuilder(): Builder = Builder.from(this)

    override fun toString(): String =
        "Logging(level=$level, bodyPreviewMaxBytes=$bodyPreviewMaxBytes, " +
            "enableReadAheadPreview=$enableReadAheadPreview)"

    /**
     * Mutable builder for [Logging]. Obtain via [Logging.builder] or [Logging.newBuilder].
     *
     * Not thread-safe; confine to one thread until [build] returns an immutable [Logging] plugin.
     */
    public class Builder private constructor() : SdkBuilder<Logging> {
        private var level: HttpLogLevel = HttpLogLevel.NONE
        private var allowedHeaderNames: Set<HttpHeaderName> = DEFAULT_ALLOWED_HEADERS
        private var allowedQueryParameterNames: Set<String> = UrlRedactor.DEFAULT_ALLOWED
        private var logRedactedHeaderNames: Boolean = true
        private var bodyPreviewMaxBytes: Int = DEFAULT_BODY_PREVIEW_MAX_BYTES
        private var enableReadAheadPreview: Boolean = false
        private var configuredLogger: ClientLogger? = null

        /**
         * Sets the default [HttpLogLevel] applied when per-call options omit [LEVEL]. Defaults to
         * [HttpLogLevel.NONE].
         */
        public fun level(value: HttpLogLevel): Builder = apply { level = value }

        /**
         * Sets the header names allowed to be logged verbatim (unless registered as secrets), in place of
         * [DEFAULT_ALLOWED_HEADERS]. To add a name to those, pass `DEFAULT_ALLOWED_HEADERS + name`, or from
         * Java a copy of the set with the name added.
         *
         * Copies [value] defensively so later caller mutations never affect the built plugin.
         */
        public fun allowedHeaderNames(value: Set<HttpHeaderName>): Builder =
            apply {
                allowedHeaderNames =
                    if (value === DEFAULT_ALLOWED_HEADERS) {
                        DEFAULT_ALLOWED_HEADERS
                    } else {
                        Collections.unmodifiableSet(LinkedHashSet(value))
                    }
            }

        /**
         * Sets the query parameter names allowed to appear unredacted in logged URLs, URL-valued
         * headers, pipeline event payloads (`EVT-6`), and [Tracing] span `url.full` attributes
         * (`OBS-44`), unless registered as secrets. Defaults to [UrlRedactor.DEFAULT_ALLOWED].
         *
         * Copies [value] defensively so later caller mutations never affect the built plugin.
         */
        public fun allowedQueryParameterNames(value: Set<String>): Builder =
            apply {
                allowedQueryParameterNames =
                    if (value === UrlRedactor.DEFAULT_ALLOWED) {
                        UrlRedactor.DEFAULT_ALLOWED
                    } else {
                        Collections.unmodifiableSet(LinkedHashSet(value))
                    }
            }

        /**
         * Controls whether non-allow-listed and secret headers are emitted with `"REDACTED"`
         * (`true`, the default) or omitted from log lines (`false`).
         */
        public fun logRedactedHeaderNames(value: Boolean): Builder = apply { logRedactedHeaderNames = value }

        /**
         * Sets the maximum number of body bytes retained for logging previews under
         * [HttpLogLevel.BODY_AND_HEADERS]. Defaults to 8 KiB. A negative value fails [build].
         */
        public fun bodyPreviewMaxBytes(value: Int): Builder = apply { bodyPreviewMaxBytes = value }

        /**
         * Enables opt-in bounded read-ahead preview via [org.dexpace.sdk.core.http.response.peek]
         * for known-length non-SSE responses at or below [bodyPreviewMaxBytes]. Defaults to `false`.
         */
        public fun enableReadAheadPreview(value: Boolean): Builder = apply { enableReadAheadPreview = value }

        @JvmSynthetic
        internal fun logger(value: ClientLogger): Builder = apply { configuredLogger = value }

        private fun copyFrom(source: Logging): Builder =
            apply {
                level = source.level
                allowedHeaderNames = source.allowedHeaderNames
                allowedQueryParameterNames = source.allowedQueryParameterNames
                logRedactedHeaderNames = source.logRedactedHeaderNames
                bodyPreviewMaxBytes = source.bodyPreviewMaxBytes
                enableReadAheadPreview = source.enableReadAheadPreview
                configuredLogger = source.configuredLogger
            }

        /**
         * Validates configuration and constructs an immutable [Logging] plugin.
         *
         * @throws IllegalArgumentException if [bodyPreviewMaxBytes] is negative.
         */
        override fun build(): Logging {
            require(bodyPreviewMaxBytes >= 0) { "bodyPreviewMaxBytes must be non-negative, was $bodyPreviewMaxBytes" }
            val copiedHeaders = allowedHeaderNames
            val lowerHeaders =
                if (copiedHeaders === DEFAULT_ALLOWED_HEADERS) {
                    defaultAllowedHeaderLowerNames
                } else {
                    Collections.unmodifiableSet(
                        copiedHeaders.mapTo(HashSet(copiedHeaders.size)) { it.canonicalName },
                    )
                }
            val copiedQuery = allowedQueryParameterNames
            val normalizedQuery = UrlRedactor.normalizeAllowedSet(copiedQuery)
            val lowerQuery =
                if (normalizedQuery === UrlRedactor.DEFAULT_ALLOWED) {
                    UrlRedactor.DEFAULT_ALLOWED
                } else {
                    Collections.unmodifiableSet(normalizedQuery)
                }
            return Logging(
                level = level,
                allowedHeaderNames = copiedHeaders,
                allowedHeaderLowerNames = lowerHeaders,
                allowedQueryParameterNames = copiedQuery,
                allowedQueryParameterLowerNames = lowerQuery,
                logRedactedHeaderNames = logRedactedHeaderNames,
                bodyPreviewMaxBytes = bodyPreviewMaxBytes,
                enableReadAheadPreview = enableReadAheadPreview,
                configuredLogger = configuredLogger,
            )
        }

        override fun toString(): String =
            "Logging.Builder(level=$level, bodyPreviewMaxBytes=$bodyPreviewMaxBytes, " +
                "enableReadAheadPreview=$enableReadAheadPreview)"

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: Logging): Builder = Builder().copyFrom(source)
        }
    }

    public companion object {
        /** Plugin identifier (`"dexpace.logging"`) used for installation and replacement. */
        public const val ID: String = "dexpace.logging"

        /**
         * Typed attribute key controlling per-call log verbosity in
         * [org.dexpace.sdk.core.http.request.RequestOptions] (base level) and downstream
         * narrowing in [org.dexpace.sdk.core.http.pipeline.Chain] (SD-64, OBS-46).
         */
        @JvmField
        public val LEVEL: AttributeKey<HttpLogLevel> =
            AttributeKey.of("dexpace.logging.level", HttpLogLevel::class.java)

        private const val DEFAULT_BODY_PREVIEW_MAX_BYTES: Int = 8 * 1024

        /**
         * Header names logged verbatim unless [Builder.allowedHeaderNames] replaces them: diagnostic
         * ones that carry no credential or session state. Unmodifiable.
         */
        @JvmField
        public val DEFAULT_ALLOWED_HEADERS: Set<HttpHeaderName> =
            Collections.unmodifiableSet(
                linkedSetOf(
                    HttpHeaderName.ACCEPT,
                    HttpHeaderName.ACCEPT_ENCODING,
                    HttpHeaderName.ACCEPT_LANGUAGE,
                    HttpHeaderName.CACHE_CONTROL,
                    HttpHeaderName.CONNECTION,
                    HttpHeaderName.CONTENT_DISPOSITION,
                    HttpHeaderName.CONTENT_ENCODING,
                    HttpHeaderName.CONTENT_LENGTH,
                    HttpHeaderName.CONTENT_RANGE,
                    HttpHeaderName.CONTENT_TYPE,
                    HttpHeaderName.DATE,
                    HttpHeaderName.ETAG,
                    HttpHeaderName.EXPIRES,
                    HttpHeaderName.HOST,
                    HttpHeaderName.LAST_MODIFIED,
                    HttpHeaderName.LOCATION,
                    HttpHeaderName.RANGE,
                    HttpHeaderName.RETRY_AFTER,
                    HttpHeaderName.TRANSFER_ENCODING,
                    HttpHeaderName.USER_AGENT,
                    HttpHeaderName.VIA,
                    HttpHeaderName.X_FORWARDED_FOR,
                    HttpHeaderName.X_REQUEST_ID,
                ),
            )

        @get:JvmSynthetic
        internal val defaultAllowedHeaderLowerNames: Set<String> =
            Collections.unmodifiableSet(
                DEFAULT_ALLOWED_HEADERS.mapTo(HashSet(DEFAULT_ALLOWED_HEADERS.size)) { it.canonicalName },
            )

        private val defaultLogger: ClientLogger? by lazy(LazyThreadSafetyMode.PUBLICATION) {
            try {
                ClientLogger(Logging::class.java)
            } catch (_: LinkageError) {
                null
            }
        }

        /** Returns a fresh [Builder] with all options at their defaults. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()
    }
}
