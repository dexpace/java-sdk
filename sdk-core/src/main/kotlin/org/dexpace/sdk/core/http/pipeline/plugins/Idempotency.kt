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
 * matching request carries the same key. Requests whose method is not in [methods] pass through
 * untouched without invoking [keyGenerator]. When [respectExisting] is `true` (the default), a
 * request that already carries [header] (matched case-insensitively) is left unchanged and
 * [keyGenerator] is not invoked.
 *
 * Instances are immutable and safe to share across concurrent calls (XCUT-11); thread-safety of
 * a custom [keyGenerator] is the caller's responsibility.
 *
 * @property header Header name written when injecting a key. Defaults to `Idempotency-Key`.
 * @property methods Read-only snapshot of HTTP methods that trigger injection. Defaults to `POST`,
 *   `PUT`, and `PATCH`.
 * @property keyGenerator Generator invoked at most once per applicable call.
 * @property respectExisting Whether a pre-existing [header] on the request is preserved.
 */
public class Idempotency private constructor(
    public val header: HttpHeaderName,
    public val methods: Set<Method>,
    public val keyGenerator: IdempotencyKeyGenerator,
    public val respectExisting: Boolean,
) : HttpPlugin {
    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            if (request.method !in methods) {
                return@onRequest request
            }
            if (respectExisting && request.headers.contains(header)) {
                return@onRequest request
            }
            request.newBuilder()
                .setHeader(header, keyGenerator.newKey())
                .build()
        }
    }

    /** Returns a [Builder] pre-filled with this plugin's current configuration. */
    public fun newBuilder(): Builder = Builder(this)

    override fun toString(): String =
        "Idempotency(header=${header.caseSensitiveName}, methods=$methods, respectExisting=$respectExisting)"

    /** Mutable builder for [Idempotency]. */
    public class Builder internal constructor() : SdkBuilder<Idempotency> {
        private var header: HttpHeaderName = DEFAULT_HEADER
        private var methods: Set<Method> = DEFAULT_METHODS
        private var keyGenerator: IdempotencyKeyGenerator = defaultKeyGenerator
        private var respectExisting: Boolean = DEFAULT_RESPECT_EXISTING

        internal constructor(plugin: Idempotency) : this() {
            this.header = plugin.header
            this.methods = plugin.methods
            this.keyGenerator = plugin.keyGenerator
            this.respectExisting = plugin.respectExisting
        }

        /** Sets the header name to write. Defaults to [HttpHeaderName.IDEMPOTENCY_KEY]. */
        public fun header(value: HttpHeaderName): Builder =
            apply {
                this.header = value
            }

        /**
         * Sets the HTTP methods that trigger key injection. The set is copied immediately into an
         * unmodifiable snapshot so later mutations to [value] cannot leak into the plugin.
         */
        public fun methods(value: Set<Method>): Builder =
            apply {
                this.methods = freezeMethods(value)
            }

        /** Sets the [IdempotencyKeyGenerator] used to produce keys. */
        public fun keyGenerator(value: IdempotencyKeyGenerator): Builder =
            apply {
                this.keyGenerator = value
            }

        /**
         * Sets whether an existing [header] on the request is preserved without invoking
         * [keyGenerator]. Defaults to `true`.
         */
        public fun respectExisting(value: Boolean): Builder =
            apply {
                this.respectExisting = value
            }

        /** Builds an immutable [Idempotency] plugin. */
        override fun build(): Idempotency =
            Idempotency(
                header = header,
                methods = methods,
                keyGenerator = keyGenerator,
                respectExisting = respectExisting,
            )
    }

    public companion object {
        /** Reserved built-in plugin id for [Idempotency]. */
        public const val ID: String = "dexpace.idempotency"

        /** Default idempotency header name (`Idempotency-Key`). */
        @JvmField
        public val DEFAULT_HEADER: HttpHeaderName = HttpHeaderName.IDEMPOTENCY_KEY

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
