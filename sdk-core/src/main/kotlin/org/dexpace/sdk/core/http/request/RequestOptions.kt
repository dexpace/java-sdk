/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.config.Configuration
import java.net.URL
import java.time.Duration
import java.util.Collections
import java.util.Objects

/**
 * Operational call options that control pipeline behavior without altering the wire request.
 *
 * A [Request]'s wire fields are its method, URL, headers, and body; operational knobs — whole-call
 * and per-attempt deadlines, retry budget, security requirement, operation name, and typed plugin
 * attributes — live in [RequestOptions] and may be configured as pipeline defaults, carried on
 * [Request.options], or passed per call.
 *
 * Every field is nullable or empty by default and means "**use the pipeline default**":
 *  - [timeout] — deadline for the whole call until the final response's headers arrive, across
 *    redirects, retries, and waits.
 *  - [attemptTimeout] — deadline for each individual retry attempt until its response headers
 *    arrive (auth challenge replays stay inside their attempt).
 *  - [maxRetries] — per-call retry budget (`0` means one attempt with no retries).
 *  - [security] — per-call [SecurityRequirement] overriding the Auth plugin's default security.
 *  - [operationName] — advisory operation identifier labeling call spans and call events; never
 *    alters the wire request.
 *  - [attribute] — typed per-call attributes keyed by identity-compared [AttributeKey]s.
 *
 * Options merge per field in order: pipeline defaults, derived pipeline defaults in derivation
 * order, [Request.options] carried by the request, then per-call options. For each scalar field
 * the last non-null value wins; attributes merge per key with the last write winning.
 *
 * [EMPTY] is the canonical "override nothing" instance.
 *
 * ## Thread-safety
 * Instances are immutable and safe to share across threads. All maps are snapshotted at
 * [Builder.build] time.
 */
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
    public fun <T : Any> attribute(key: AttributeKey<T>): T? = attributes[key]?.let { key.type.cast(it) }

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
        return RequestOptions(
            timeout = override.timeout ?: this.timeout,
            attemptTimeout = override.attemptTimeout ?: this.attemptTimeout,
            maxRetries = override.maxRetries ?: this.maxRetries,
            security = override.security ?: this.security,
            operationName = override.operationName ?: this.operationName,
            attributes = mergedAttributes,
            trustAnchor = override.trustAnchor ?: this.trustAnchor,
        )
    }

    /** Value equality over all public fields and attributes. */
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
            attributes == other.attributes
    }

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int =
        Objects.hash(timeout, attemptTimeout, maxRetries, security, operationName, attributes)

    override fun toString(): String =
        "RequestOptions(timeout=$timeout, attemptTimeout=$attemptTimeout, maxRetries=$maxRetries, " +
            "security=$security, operationName=$operationName, attributes=${attributes.keys})"

    /**
     * Mutable builder for [RequestOptions]. Implements the generic [org.dexpace.sdk.core.SdkBuilder]
     * contract so it can be driven by builder-folding helpers.
     */
    public class Builder : SdkBuilder<RequestOptions> {
        private var timeout: Duration? = null
        private var attemptTimeout: Duration? = null
        private var maxRetries: Int? = null
        private var security: SecurityRequirement? = null
        private var operationName: String? = null
        private var attributes: MutableMap<AttributeKey<*>, Any>? = null
        private var trustAnchor: URL? = null

        /** Creates a fresh empty builder. */
        public constructor()

        /** Creates a builder initialized with the data from [options]. */
        public constructor(options: RequestOptions) {
            timeout = options.timeout
            attemptTimeout = options.attemptTimeout
            maxRetries = options.maxRetries
            security = options.security
            operationName = options.operationName
            if (options.attributes.isNotEmpty()) {
                attributes = LinkedHashMap(options.attributes)
            }
            trustAnchor = options.trustAnchor
        }

        /**
         * Sets the whole-call timeout override, or clears it when [timeout] is `null`.
         *
         * Without an [attemptTimeout], one attempt may use all of it and leave no time for a retry. Either
         * takes the place of the transport's own limit on the wait for response headers, such as OkHttp's
         * read timeout, shorter or longer. The transport's other limits still apply: on connecting, on
         * reading the body and, with OkHttp, on writing the request and on the whole OkHttp call. A duration
         * too large to add to the clock, such as `Duration.ofMillis(Long.MAX_VALUE)`, sets no deadline, so
         * the transport's own limit applies.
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
         * It takes the place of the transport's own limit on the wait for response headers, as [timeout]
         * does; the one that ends first counts.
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

        @JvmSynthetic
        internal fun trustAnchor(anchor: URL?): Builder =
            apply {
                trustAnchor = anchor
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
                parsePositiveNanosDuration(source.get(key))?.let { timeout = it }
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
                parsePositiveNanosDuration(source.get(key))?.let { attemptTimeout = it }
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
                    maxRetries = parsed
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

        private fun isUnset(): Boolean {
            val noScalar = timeout == null && attemptTimeout == null && maxRetries == null
            val noMeta = security == null && operationName == null && trustAnchor == null
            return noScalar && noMeta && attributes.isNullOrEmpty()
        }

        /** Builds an immutable [RequestOptions] with a defensive copy of attributes. */
        override fun build(): RequestOptions {
            if (isUnset()) {
                return EMPTY
            }
            val attrSnapshot =
                attributes.let { map ->
                    if (map.isNullOrEmpty()) emptyMap() else Collections.unmodifiableMap(LinkedHashMap(map))
                }
            return RequestOptions(
                timeout = timeout,
                attemptTimeout = attemptTimeout,
                maxRetries = maxRetries,
                security = security,
                operationName = operationName,
                attributes = attrSnapshot,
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
        public val EMPTY: RequestOptions =
            RequestOptions(
                timeout = null,
                attemptTimeout = null,
                maxRetries = null,
                security = null,
                operationName = null,
                attributes = emptyMap(),
                trustAnchor = null,
            )
    }
}
