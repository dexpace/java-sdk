/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.requireNonNullResult
import org.dexpace.sdk.core.http.request.Method
import java.util.Collections
import java.util.EnumSet
import java.util.UUID
import org.dexpace.sdk.core.Builder as SdkBuilder

/**
 * Built-in [HttpPlugin] that stamps an idempotency key header once per call at [Position.CALL]
 * `onRequest` (SD-65, RECOV-32).
 *
 * Because the hook runs at [Position.CALL], outside Retry and Redirect, every retry attempt of a
 * matching request carries the same key. Requests whose method is not in the configured method
 * set (default `POST`, `PUT`, `PATCH`) pass through untouched without invoking the generator. When
 * `respectExisting` is `true` (the default), a request that already carries the configured header
 * (default `Idempotency-Key`, matched case-insensitively) is left unchanged and the generator is
 * not invoked.
 *
 * Instances are immutable and safe to share across concurrent calls (XCUT-11); thread-safety of
 * a custom [IdempotencyKeyGenerator] is the caller's responsibility.
 */
public class Idempotency private constructor(
    @get:JvmSynthetic
    internal val headerName: HttpHeaderName,
    private val methods: Set<Method>,
    private val keyGenerator: IdempotencyKeyGenerator,
    private val respectExisting: Boolean,
) : HttpPlugin {
    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            if (request.method !in methods || (respectExisting && request.headers.contains(headerName))) {
                request
            } else {
                val key = requireNonNullResult(keyGenerator.newKey(), "IdempotencyKeyGenerator.newKey")
                request.newBuilder().setHeader(headerName, key).build()
            }
        }
    }

    /** Returns a [Builder] pre-filled with this plugin's current configuration. */
    public fun newBuilder(): Builder = Builder(this)

    override fun toString(): String =
        "Idempotency(headerName=${headerName.caseSensitiveName}, methods=$methods, respectExisting=$respectExisting)"

    /** Mutable builder for [Idempotency]. */
    public class Builder private constructor() : SdkBuilder<Idempotency> {
        private var headerName: HttpHeaderName = DEFAULT_HEADER_NAME
        private var methods: Set<Method> = DEFAULT_METHODS
        private var keyGenerator: IdempotencyKeyGenerator = defaultKeyGenerator
        private var respectExisting: Boolean = DEFAULT_RESPECT_EXISTING

        private constructor(plugin: Idempotency) : this() {
            headerName = plugin.headerName
            methods = plugin.methods
            keyGenerator = plugin.keyGenerator
            respectExisting = plugin.respectExisting
        }

        /** Sets the header name to write. Defaults to [HttpHeaderName.IDEMPOTENCY_KEY]. */
        public fun headerName(value: HttpHeaderName): Builder =
            apply {
                headerName = value
            }

        /**
         * Sets the HTTP methods that trigger key injection. The set is copied immediately into an
         * unmodifiable snapshot so later mutations to [value] cannot leak into the plugin.
         */
        public fun methods(value: Set<Method>): Builder =
            apply {
                methods = freezeMethods(value)
            }

        /** Sets the [IdempotencyKeyGenerator] used to produce keys. */
        public fun keyGenerator(value: IdempotencyKeyGenerator): Builder =
            apply {
                keyGenerator = value
            }

        /**
         * Sets whether an existing [headerName] on the request is preserved without invoking
         * [keyGenerator]. Defaults to `true`.
         */
        public fun respectExisting(value: Boolean): Builder =
            apply {
                respectExisting = value
            }

        /** Builds an immutable [Idempotency] plugin. */
        override fun build(): Idempotency =
            Idempotency(
                headerName = headerName,
                methods = methods,
                keyGenerator = keyGenerator,
                respectExisting = respectExisting,
            )

        override fun toString(): String =
            "Idempotency.Builder(headerName=${headerName.caseSensitiveName}, methods=$methods, " +
                "respectExisting=$respectExisting)"

        internal companion object {
            @JvmSynthetic
            internal operator fun invoke(): Builder = Builder()

            @JvmSynthetic
            internal operator fun invoke(plugin: Idempotency): Builder = Builder(plugin)
        }
    }

    public companion object {
        /** Reserved built-in plugin id for [Idempotency]. */
        public const val ID: String = "dexpace.idempotency"

        /** Default idempotency header name (`Idempotency-Key`). */
        @JvmField
        public val DEFAULT_HEADER_NAME: HttpHeaderName = HttpHeaderName.IDEMPOTENCY_KEY

        /** Default method set: `POST`, `PUT`, and `PATCH`. */
        @JvmField
        public val DEFAULT_METHODS: Set<Method> =
            Collections.unmodifiableSet(EnumSet.of(Method.POST, Method.PUT, Method.PATCH))

        /** Default behaviour: preserve a caller-supplied idempotency header. */
        public const val DEFAULT_RESPECT_EXISTING: Boolean = true

        private val defaultKeyGenerator: IdempotencyKeyGenerator =
            IdempotencyKeyGenerator { UUID.randomUUID().toString() }

        /** Returns a fresh [Builder] seeded with the documented defaults. */
        @JvmStatic
        public fun builder(): Builder = Builder()

        private fun freezeMethods(methods: Set<Method>): Set<Method> =
            if (methods.isEmpty()) {
                emptySet()
            } else {
                Collections.unmodifiableSet(EnumSet.copyOf(methods))
            }
    }
}
