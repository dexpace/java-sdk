/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.config.Configuration
import java.net.URL
import java.time.Duration
import java.util.Collections
import java.util.Objects
import org.dexpace.sdk.core.Builder as SdkBuilder

/**
 * Per-call operational overrides threaded alongside a [Request] through the pipeline and into the
 * transport.
 *
 * A [Request] models only what goes on the wire (method, URL, headers, body). Operational knobs —
 * whole-call and per-attempt deadlines, retry budget, security requirement, operation name, and
 * typed plugin attributes — are not part of the wire form, so they live here instead.
 *
 * Every field is nullable or empty by default and means "**use the pipeline default**":
 *  - [timeout] — deadline for the whole call until the final response's headers arrive, across
 *    redirects, retries, and waits. Note: the legacy `org.dexpace.sdk.core.http.pipeline.legacy`
 *    runtime still applies [timeout] per attempt rather than across the whole call.
 *  - [attemptTimeout] — deadline for each individual retry attempt until its response headers
 *    arrive (auth challenge replays stay inside their attempt).
 *  - [maxRetries] — per-call retry budget (`0` means one attempt with no retries).
 *  - [security] — per-call [SecurityRequirement] overriding the Auth plugin's default security.
 *  - [operationName] — advisory operation identifier labeling call spans and call events; never
 *    alters the wire request.
 *  - [attribute] — typed per-call attributes keyed by identity-compared [AttributeKey]s.
 *
 * Options merge per field in order: pipeline defaults, derived pipeline defaults in derivation
 * order, then per-call options. For each scalar field the last non-null value wins; attributes
 * merge per key with the last write winning.
 *
 * [EMPTY] is the canonical "override nothing" instance.
 *
 * ## Thread-safety
 * Instances are immutable and safe to share across threads. All maps are snapshotted at
 * [Builder.build] time.
 */
@Suppress("LongParameterList")
public class RequestOptions private constructor(
    /** Whole-call timeout until the final response's headers, or `null` to use the pipeline default. */
    public val timeout: Duration?,
    /** Per-attempt timeout until response headers, or `null` to use the pipeline default. */
    public val attemptTimeout: Duration?,
    /** Per-call retry budget (`0` disables retries), or `null` to use the pipeline default. */
    public val maxRetries: Int?,
    /** Per-call security requirement, or `null` to use the Auth plugin's default security. */
    public val security: SecurityRequirement?,
    /** Advisory operation identifier for spans and events, or `null` when unnamed. */
    public val operationName: String?,
    @get:JvmSynthetic
    internal val attributes: Map<AttributeKey<*>, Any>,
    /** Legacy string-keyed opaque tags. Read-only; never `null`, may be empty. */
    public val tags: Map<String, Any>,
    @get:JvmSynthetic
    internal val trustAnchor: URL?,
) {
    /**
     * Returns the attribute stored under [key], or `null` if absent.
     *
     * The stored value is verified against [AttributeKey.type] on read.
     *
     * @throws ClassCastException if a value of an incompatible type was stored via a raw key.
     */
    public fun <T : Any> attribute(key: AttributeKey<T>): T? {
        val raw = attributes[key] ?: return null
        return key.type.cast(raw)
    }

    /** Returns a new [Builder] initialized with this instance's fields. */
    public fun newBuilder(): Builder = Builder(this)

    /**
     * Merges [override] on top of this [RequestOptions] per field. When either side is [EMPTY] the
     * other is returned directly without allocating.
     */
    @JvmSynthetic
    internal fun merge(override: RequestOptions): RequestOptions {
        if (override === EMPTY) {
            return this
        }
        if (this === EMPTY) {
            return override
        }
        val mergedAttributes =
            when {
                override.attributes.isEmpty() -> this.attributes
                this.attributes.isEmpty() -> override.attributes
                else ->
                    Collections.unmodifiableMap(
                        LinkedHashMap<AttributeKey<*>, Any>(this.attributes.size + override.attributes.size).apply {
                            putAll(this@RequestOptions.attributes)
                            putAll(override.attributes)
                        },
                    )
            }
        val mergedTags =
            when {
                override.tags.isEmpty() -> this.tags
                this.tags.isEmpty() -> override.tags
                else ->
                    Collections.unmodifiableMap(
                        LinkedHashMap<String, Any>(this.tags.size + override.tags.size).apply {
                            putAll(this@RequestOptions.tags)
                            putAll(override.tags)
                        },
                    )
            }
        return RequestOptions(
            timeout = override.timeout ?: this.timeout,
            attemptTimeout = override.attemptTimeout ?: this.attemptTimeout,
            maxRetries = override.maxRetries ?: this.maxRetries,
            security = override.security ?: this.security,
            operationName = override.operationName ?: this.operationName,
            attributes = mergedAttributes,
            tags = mergedTags,
            trustAnchor = override.trustAnchor ?: this.trustAnchor,
        )
    }

    /** Value equality over all public fields, attributes, and tags. */
    override fun equals(other: Any?): Boolean {
        if (this === other) {
            return true
        }
        if (other !is RequestOptions) {
            return false
        }
        return timeout == other.timeout &&
            attemptTimeout == other.attemptTimeout &&
            maxRetries == other.maxRetries &&
            security == other.security &&
            operationName == other.operationName &&
            attributes == other.attributes &&
            tags == other.tags
    }

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int =
        Objects.hash(timeout, attemptTimeout, maxRetries, security, operationName, attributes, tags)

    override fun toString(): String =
        "RequestOptions(timeout=$timeout, attemptTimeout=$attemptTimeout, maxRetries=$maxRetries, " +
            "security=$security, operationName=$operationName, attributes=${attributes.keys}, tags=${tags.keys})"

    /**
     * Mutable builder for [RequestOptions]. Implements the generic [org.dexpace.sdk.core.Builder]
     * contract so it can be driven by builder-folding helpers.
     */
    public class Builder : SdkBuilder<RequestOptions> {
        private var timeout: Duration? = null
        private var attemptTimeout: Duration? = null
        private var maxRetries: Int? = null
        private var security: SecurityRequirement? = null
        private var operationName: String? = null
        private var attributes: MutableMap<AttributeKey<*>, Any>? = null
        private val tags: MutableMap<String, Any> = LinkedHashMap()
        private var trustAnchor: URL? = null

        /** Creates a fresh empty builder. */
        public constructor()

        /** Creates a builder initialized with the data from [options]. */
        public constructor(options: RequestOptions) {
            this.timeout = options.timeout
            this.attemptTimeout = options.attemptTimeout
            this.maxRetries = options.maxRetries
            this.security = options.security
            this.operationName = options.operationName
            if (options.attributes.isNotEmpty()) {
                this.attributes = LinkedHashMap(options.attributes)
            }
            this.tags.putAll(options.tags)
            this.trustAnchor = options.trustAnchor
        }

        /**
         * Sets the whole-call timeout override, or clears it when [timeout] is `null`.
         *
         * @throws IllegalArgumentException if [timeout] is zero or negative.
         */
        public fun timeout(timeout: Duration?): Builder =
            apply {
                require(timeout == null || (!timeout.isZero && !timeout.isNegative)) {
                    "timeout must be positive (or null to use the pipeline default), was $timeout"
                }
                this.timeout = timeout
            }

        /**
         * Sets the per-attempt timeout override, or clears it when [attemptTimeout] is `null`.
         *
         * @throws IllegalArgumentException if [attemptTimeout] is zero or negative.
         */
        public fun attemptTimeout(attemptTimeout: Duration?): Builder =
            apply {
                require(attemptTimeout == null || (!attemptTimeout.isZero && !attemptTimeout.isNegative)) {
                    "attemptTimeout must be positive (or null to use the pipeline default), was $attemptTimeout"
                }
                this.attemptTimeout = attemptTimeout
            }

        /**
         * Sets the per-call retry-count override, or clears it when [maxRetries] is `null`.
         * Pass `0` to disable retries for the call.
         *
         * @throws IllegalArgumentException if [maxRetries] is negative.
         */
        public fun maxRetries(maxRetries: Int?): Builder =
            apply {
                require(maxRetries == null || maxRetries >= 0) {
                    "maxRetries must be non-negative (or null to use the pipeline default), was $maxRetries"
                }
                this.maxRetries = maxRetries
            }

        /** Sets the per-call [SecurityRequirement], or clears it when `null`. */
        public fun security(security: SecurityRequirement?): Builder =
            apply {
                this.security = security
            }

        /** Sets the advisory operation name for spans and events, or clears it when `null`. */
        public fun operationName(operationName: String?): Builder =
            apply {
                this.operationName = operationName
            }

        /** Associates [value] with the typed [key]. Replaces any previous value for [key]. */
        public fun <T : Any> attribute(
            key: AttributeKey<T>,
            value: T,
        ): Builder =
            apply {
                val map = attributes ?: LinkedHashMap<AttributeKey<*>, Any>().also { attributes = it }
                map[key] = value
            }

        /** Adds or replaces the legacy tag stored under [key]. Insertion order is preserved. */
        public fun tag(
            key: String,
            value: Any,
        ): Builder =
            apply {
                this.tags[key] = value
            }

        @JvmSynthetic
        internal fun trustAnchor(anchor: URL?): Builder =
            apply {
                this.trustAnchor = anchor
            }

        /**
         * Reads a whole-call timeout from [source] under [key] and sets [timeout] when the value
         * parses as a positive duration that fits `Duration.toNanos()`. Unset or unusable values
         * leave [timeout] unchanged and never throw.
         */
        public fun timeoutFrom(
            source: Configuration,
            key: String,
        ): Builder =
            apply {
                parsePositiveNanosDuration(source.get(key))?.let { this.timeout = it }
            }

        /**
         * Reads a per-attempt timeout from [source] under [key] and sets [attemptTimeout] when the
         * value parses as a positive duration that fits `Duration.toNanos()`. Unset or unusable
         * values leave [attemptTimeout] unchanged and never throw.
         */
        public fun attemptTimeoutFrom(
            source: Configuration,
            key: String,
        ): Builder =
            apply {
                parsePositiveNanosDuration(source.get(key))?.let { this.attemptTimeout = it }
            }

        /**
         * Reads a retry count from [source] under [key] and sets [maxRetries] when the value
         * parses as a non-negative `Int`. Unset or unusable values leave [maxRetries] unchanged
         * and never throw.
         */
        public fun maxRetriesFrom(
            source: Configuration,
            key: String,
        ): Builder =
            apply {
                val parsed = source.get(key)?.toIntOrNull()
                if (parsed != null && parsed >= 0) {
                    this.maxRetries = parsed
                }
            }

        private fun parsePositiveNanosDuration(raw: String?): Duration? {
            val parsed = raw?.let { Configuration.parseDuration(it) } ?: return null
            if (parsed.isZero || parsed.isNegative) {
                return null
            }
            return try {
                parsed.toNanos()
                parsed
            } catch (_: ArithmeticException) {
                null
            }
        }

        /** Builds an immutable [RequestOptions] with defensive copies of attributes and tags. */
        override fun build(): RequestOptions {
            val attrSnapshot =
                attributes.let { map ->
                    if (map.isNullOrEmpty()) emptyMap() else Collections.unmodifiableMap(LinkedHashMap(map))
                }
            val tagSnapshot =
                if (tags.isEmpty()) emptyMap() else Collections.unmodifiableMap(LinkedHashMap(tags))
            return RequestOptions(
                timeout = timeout,
                attemptTimeout = attemptTimeout,
                maxRetries = maxRetries,
                security = security,
                operationName = operationName,
                attributes = attrSnapshot,
                tags = tagSnapshot,
                trustAnchor = trustAnchor,
            )
        }
    }

    public companion object {
        /** Java-friendly entry point matching the `RequestOptions.builder()` idiom. */
        @JvmStatic
        public fun builder(): Builder = Builder()

        /**
         * The canonical "override nothing" instance. Threaded by `send(request)` when no options
         * are supplied, so the no-options path keeps the pipeline defaults without allocating.
         */
        @JvmField
        public val EMPTY: RequestOptions = Builder().build()
    }
}
