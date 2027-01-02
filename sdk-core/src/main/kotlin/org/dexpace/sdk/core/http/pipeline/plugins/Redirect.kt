/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.SlotKind
import org.dexpace.sdk.core.http.pipeline.events.EventRedactor
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.instrumentation.ClientLogger
import java.net.URL
import java.util.Collections
import java.util.EnumSet

/**
 * Built-in HTTP redirect plugin occupying the pipeline's `Redirect` slot (SD-42, SD-46, SD-59,
 * REDIR-1..31).
 *
 * Follows HTTP `301`, `302`, `307`, and `308` responses (plus `303` when [Builder.followSeeOther] is
 * enabled or when a custom [Builder.redirectPredicate] predicate opts in) up to [Builder.maxHops]
 * hops on both synchronous and asynchronous calls. Each hop is built from the request `Redirect`
 * passed downstream — never from `response.request` — so headers, query parameters, or path
 * rewrites added by `ATTEMPT` handlers or `Auth` do not leak across hops (TRUST-7, REDIR-14).
 *
 * ## Security and RFC departures
 * - **Authorization stripping (`REDIR-7`):** `Authorization` is removed on every hop (same-origin
 *   and cross-origin); the `Auth` slot re-applies credentials per hop when the target is trusted.
 *   Cross-origin stripping of `Cookie`, `Proxy-Authorization`, and other registered secrets is
 *   enforced by the pipeline secret check against the call's trusted origin set (REDIR-8, REDIR-9).
 * - **Userinfo stripping (`REDIR-12`):** Userinfo embedded in a `Location` header is stripped
 *   before re-issue and the hop is judged by the target origin the transport connects to. This
 *   deliberately departs from RFC 9110 §4.2.4's `SHOULD` to reject userinfo as an error: once
 *   userinfo is removed, an untrusted target is sent credential-free identically to the same
 *   `Location` without userinfo.
 * - **Schemes (`REDIR-31`):** Only `http` and `https` redirect targets are followed; all other
 *   schemes (`file`, `ftp`, `jar`, `mailto`, etc.) are logged redacted and returned unfollowed.
 * - **HTTPS downgrades (`REDIR-15`):** `https` to `http` transitions fail with a non-retryable
 *   [org.dexpace.sdk.core.client.NetworkException] wrapping [java.net.ProtocolException] (surfacing
 *   to callers as a non-retryable [org.dexpace.sdk.core.errors.TransportException]) by default
 *   (closing the 3xx response first); opt in via [Builder.allowSchemeDowngrade].
 *
 * ## Thread-safety
 * Instances are immutable and stateless after [Builder.build] and safe to share concurrently
 * across pipelines and calls. Per-call state is allocated lazily only when the first redirect is
 * followed (REDIR-29).
 */
public class Redirect private constructor(
    @get:JvmSynthetic
    internal val maxHops: Int,
    allowedMethods: Set<Method>,
    @get:JvmSynthetic
    internal val locationHeader: HttpHeaderName,
    @get:JvmSynthetic
    internal val followSeeOther: Boolean,
    @get:JvmSynthetic
    internal val allowSchemeDowngrade: Boolean,
    @get:JvmSynthetic
    internal val redirectPredicate: RedirectPredicate?,
    private val logger: ClientLogger,
) : HttpPlugin {
    @get:JvmSynthetic
    internal val allowedMethods: Set<Method> = unmodifiableMethodCopy(allowedMethods)

    override val id: String = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.configureSlot(SlotKind.REDIRECT, RedirectStage(this, logger))
    }

    /** Returns a new [Builder] initialized with this instance's configuration. */
    public fun newBuilder(): Builder = Builder.from(this)

    override fun toString(): String =
        "Redirect(maxHops=$maxHops, allowedMethods=$allowedMethods, " +
            "locationHeader=${locationHeader.rawName}, followSeeOther=$followSeeOther, " +
            "allowSchemeDowngrade=$allowSchemeDowngrade, hasCustomPredicate=${redirectPredicate != null})"

    /**
     * Mutable builder for [Redirect]. Obtain via [Redirect.builder] or [Redirect.newBuilder].
     *
     * Not thread-safe; confine to a single thread until [build] returns.
     */
    public class Builder private constructor() : SdkBuilder<Redirect> {
        private var maxHops: Int = DEFAULT_MAX_HOPS
        private var allowedMethods: EnumSet<Method> = copyMethodEnumSet(defaultAllowedMethods)
        private var locationHeader: HttpHeaderName = HttpHeaderName.LOCATION
        private var followSeeOther: Boolean = false
        private var allowSchemeDowngrade: Boolean = false
        private var redirectPredicate: RedirectPredicate? = null
        private var logger: ClientLogger = defaultLogger

        private constructor(source: Redirect) : this() {
            maxHops = source.maxHops
            allowedMethods = copyMethodEnumSet(source.allowedMethods)
            locationHeader = source.locationHeader
            followSeeOther = source.followSeeOther
            allowSchemeDowngrade = source.allowSchemeDowngrade
            redirectPredicate = source.redirectPredicate
            logger = source.logger
        }

        /**
         * Sets the maximum number of redirect hops followed after the initial request
         * (default `3`; `0` disables redirect following entirely). Must be non-negative.
         */
        public fun maxHops(value: Int): Builder =
            apply {
                maxHops = value
            }

        /**
         * Sets the HTTP methods eligible for method-preserving redirects (`301`, `302`, `307`,
         * `308`). Defaults to `{GET, HEAD}`. A defensive copy is taken immediately so later
         * mutations to [value] cannot alter this builder or the built [Redirect] (REDIR-26).
         *
         * **Body-borne secrets limitation:** Allowing a body-carrying method such as `POST` or
         * `PUT` re-sends that request body on a followed method-preserving redirect (REDIR-3,
         * REDIR-4). The pipeline secret check covers headers, query parameters, and URL userinfo
         * — never request bodies (TRUST-6) — so callers widening `allowedMethods` are responsible
         * for ensuring sensitive request bodies are not re-sent to untrusted origins.
         */
        public fun allowedMethods(value: Set<Method>): Builder =
            apply {
                allowedMethods = copyMethodEnumSet(value)
            }

        /** Sets the response header from which the redirect target is read (default `Location`). */
        public fun locationHeader(value: HttpHeaderName): Builder =
            apply {
                locationHeader = value
            }

        /**
         * Enables or disables following `303 See Other` responses (default `false`).
         *
         * Any followed `303` — whether enabled here or chosen by [redirectPredicate] — is always
         * re-issued as a body-less `GET` with all `Content-*` headers removed (REDIR-5).
         */
        public fun followSeeOther(value: Boolean): Builder =
            apply {
                followSeeOther = value
            }

        /**
         * Permits (`true`) or rejects (`false`, default) `https` to `http` scheme downgrades
         * across a redirect hop (REDIR-15).
         */
        public fun allowSchemeDowngrade(value: Boolean): Builder =
            apply {
                allowSchemeDowngrade = value
            }

        /**
         * Sets a custom [RedirectPredicate] that fully overrides the built-in follow decision
         * once a recognized `3xx` response's `Location` resolves to a usable target (REDIR-20,
         * REDIR-21). Pass `null` to restore the default policy.
         */
        public fun redirectPredicate(value: RedirectPredicate?): Builder =
            apply {
                redirectPredicate = value
            }

        @JvmSynthetic
        internal fun logger(value: ClientLogger): Builder =
            apply {
                logger = value
            }

        /**
         * Validates configuration and constructs an immutable [Redirect] plugin.
         *
         * @throws IllegalArgumentException if [maxHops] is negative.
         */
        override fun build(): Redirect {
            require(maxHops >= 0) { "maxHops must be non-negative, was $maxHops" }
            return Redirect(
                maxHops = maxHops,
                allowedMethods = allowedMethods,
                locationHeader = locationHeader,
                followSeeOther = followSeeOther,
                allowSchemeDowngrade = allowSchemeDowngrade,
                redirectPredicate = redirectPredicate,
                logger = logger,
            )
        }

        override fun toString(): String =
            "Redirect.Builder(maxHops=$maxHops, allowedMethods=$allowedMethods, " +
                "locationHeader=${locationHeader.rawName}, followSeeOther=$followSeeOther, " +
                "allowSchemeDowngrade=$allowSchemeDowngrade, hasCustomPredicate=${redirectPredicate != null})"

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: Redirect): Builder = Builder(source)
        }
    }

    public companion object {
        /** Reserved built-in plugin identifier for [Redirect]. */
        public const val ID: String = "dexpace.redirect"

        private const val DEFAULT_MAX_HOPS: Int = 3

        private val defaultAllowedMethods: Set<Method> =
            Collections.unmodifiableSet(EnumSet.of(Method.GET, Method.HEAD))

        private val defaultLogger: ClientLogger = ClientLogger(Redirect::class.java)

        /** Returns a fresh [Builder] initialized with default redirect settings. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()

        private fun copyMethodEnumSet(methods: Set<Method>): EnumSet<Method> =
            EnumSet.noneOf(Method::class.java).apply { addAll(methods) }

        private fun unmodifiableMethodCopy(methods: Set<Method>): Set<Method> =
            if (methods.isEmpty()) {
                Collections.emptySet()
            } else {
                Collections.unmodifiableSet(copyMethodEnumSet(methods))
            }
    }
}

/**
 * Read-only context supplied to [RedirectPredicate.shouldRedirect] for a recognized `3xx` response
 * whose `Location` resolved to a usable `http`/`https` target (SD-59, REDIR-20, REDIR-21).
 *
 * The number of redirects already followed in this call is available via `call.hop` (`0` on the
 * first redirect decision).
 *
 * [toString] redacts [location] and never prints request or response header/query values (SD-75).
 */
public class RedirectContext private constructor(
    /** The hop's request as [Redirect] passed it downstream (before `ATTEMPT` handlers ran). */
    public val request: Request,
    /** The `3xx` response being evaluated. */
    public val response: Response,
    /** Resolved target URL with any embedded userinfo stripped. */
    public val location: URL,
    /** `true` when [location]'s origin is not in [call]'s trusted origin set (REDIR-8). */
    public val isCrossOrigin: Boolean,
    /** Active [Call] carrying `call.hop`, merged options, deadlines, and cancellation state. */
    public val call: Call,
) {
    override fun toString(): String =
        "RedirectContext(method=${request.method}, status=${response.status.code}, " +
            "location=${EventRedactor.redactUrl(call, location)}, isCrossOrigin=$isCrossOrigin, " +
            "hop=${call.hop}, callId=${call.id})"

    internal companion object {
        @JvmSynthetic
        internal operator fun invoke(
            request: Request,
            response: Response,
            location: URL,
            isCrossOrigin: Boolean,
            call: Call,
        ): RedirectContext = RedirectContext(request, response, location, isCrossOrigin, call)
    }
}

/**
 * Custom predicate deciding whether [Redirect] should follow a resolved redirect described by
 * [RedirectContext] (SD-59, REDIR-20).
 *
 * If [shouldRedirect] throws, [Redirect] closes the `3xx` response before propagating the
 * exception (REDIR-22).
 */
public fun interface RedirectPredicate {
    /** Returns `true` to follow the redirect described by [context], or `false` to return the `3xx`. */
    public fun shouldRedirect(context: RedirectContext): Boolean
}
