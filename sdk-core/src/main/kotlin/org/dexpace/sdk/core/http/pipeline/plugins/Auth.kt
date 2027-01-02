/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.HttpDigestAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.challenges
import org.dexpace.sdk.core.client.BlockingRegions
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.client.callUserCode
import org.dexpace.sdk.core.client.selfOrAncestorAbortException
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.ChainAttributes
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Origin
import org.dexpace.sdk.core.http.pipeline.SlotKind
import org.dexpace.sdk.core.http.pipeline.SlotStage
import org.dexpace.sdk.core.http.pipeline.Suspensions
import org.dexpace.sdk.core.http.pipeline.asNullable
import org.dexpace.sdk.core.http.pipeline.descend
import org.dexpace.sdk.core.http.pipeline.events.AuthChallenged
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.events.emitIfObserved
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.internal.UrlSyntax
import org.dexpace.sdk.core.internal.closeQuietly
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.net.URL
import java.util.Collections

/**
 * Built-in pipeline plugin that owns the Auth runtime slot (SD-43, SD-56, AUTH-1..7, AUTH-27..33,
 * AUTH-39, AUTH-40, AUTH-41).
 *
 * The Auth slot runs at `ATTEMPT` after `ATTEMPT` handlers and immediately before the pipeline
 * secret check, inside `Redirect` and `Retry`, so credentials are applied per hop and per attempt.
 *
 * ## Selection
 * Registering an authenticator does not apply it. It runs only for a call whose security
 * requirement names its scheme: the call's `RequestOptions.security`, else [Builder.defaultSecurity].
 * A call with neither is anonymous and sends no credential (AUTH-4), so a pipeline that should
 * authenticate every call sets [Builder.defaultSecurity]; `describe()` prints `defaultSecurity=none`
 * when it is unset.
 *
 * ## Security invariants
 * 1. **Trust first (AUTH-29):** requests bound for an untrusted origin skip all authenticator
 *    members (`authenticate`, `authenticateAsync`, `onChallenge`, `onChallengeAsync`) and forward
 *    unchanged so allowed downgrade hops proceed credential-free and untrusted `401`s never reach
 *    authenticators.
 * 2. **HTTPS required (AUTH-28):** trusted requests with a non-empty selected alternative fail
 *    with [IllegalStateException] before any authenticator runs if the URL scheme is not `https`
 *    (case-insensitive). The same guard applies to challenge replays (AUTH-31).
 * 3. **Registration order (AUTH-40):** authenticators in a multi-scheme selected alternative run
 *    in the order they were registered with [Builder.addAuthenticator], not the requirement map's key
 *    order, so signers registered last see every header earlier authenticators wrote.
 * 4. **Single replay on 401 (AUTH-30..33):** a `401` with `WWW-Authenticate` on a trusted request
 *    consults selected authenticators' `onChallengeAsync` (falling back to `onChallenge`) in
 *    registration order; the first non-null replacement is replayed once iff its origin is trusted,
 *    its scheme is `https`, and its body is absent or replayable. The authenticators registered after
 *    the one that returned it run again on it first, so a signature covers the credential sent.
 *
 * ## Thread-safety and redaction
 * Immutable after construction and safe to share across pipelines and threads. [toString] and
 * [HttpPipeline.describe] render authenticators via their [Authenticator.toString], never printing
 * secret values.
 */
public class Auth private constructor(
    private val orderedAuthenticators: List<Authenticator>,
    private val authenticatorsByScheme: Map<String, Authenticator>,
    private val defaultSecurity: SecurityRequirement?,
) : HttpPlugin {
    override val id: String = ID

    /** Returns a new [Builder] prefilled with this plugin's authenticators and default security. */
    public fun newBuilder(): Builder = Builder.from(this)

    override fun install(builder: HttpPipeline.Builder) {
        for (authenticator in orderedAuthenticators) {
            val headersCopy = ArrayList(authenticator.secretHeaders)
            for (header in headersCopy) {
                builder.addSecretHeader(header)
            }
            val queryParamsCopy = ArrayList(authenticator.secretQueryParameters)
            for (param in queryParamsCopy) {
                builder.addSecretQueryParameter(param)
            }
        }
        builder.configureSlot(
            SlotKind.AUTH,
            AuthStage(
                orderedAuthenticators = orderedAuthenticators,
                authenticatorsByScheme = authenticatorsByScheme,
                defaultSecurity = defaultSecurity,
            ),
        )
    }

    override fun toString(): String = "Auth(authenticators=$orderedAuthenticators, defaultSecurity=$defaultSecurity)"

    /**
     * Mutable builder for [Auth]. Construct via [Auth.builder] or [Auth.newBuilder].
     */
    public class Builder private constructor() : SdkBuilder<Auth> {
        private val authenticators: LinkedHashMap<String, Authenticator> = LinkedHashMap()
        private var defaultSecurity: SecurityRequirement? = null

        private constructor(source: Auth) : this() {
            for (authenticator in source.orderedAuthenticators) {
                authenticators[authenticator.scheme] = authenticator
            }
            defaultSecurity = source.defaultSecurity
        }

        /**
         * Registers [value] under its [Authenticator.scheme]. Registering another authenticator
         * with the same scheme replaces the previous entry in place, preserving registration order.
         * A registered authenticator runs only for calls whose security requirement names its scheme
         * (see [defaultSecurity]). An authenticator with a blank scheme fails [build].
         */
        public fun addAuthenticator(value: Authenticator): Builder =
            apply {
                authenticators[value.scheme] = value
            }

        /**
         * Sets the fallback [SecurityRequirement] applied when a call's merged
         * [org.dexpace.sdk.core.http.request.RequestOptions.security] is unset, or clears it when
         * `null` (AUTH-4).
         */
        public fun defaultSecurity(value: SecurityRequirement?): Builder =
            apply {
                defaultSecurity = value
            }

        /**
         * Builds an immutable [Auth] plugin instance.
         *
         * @throws IllegalArgumentException if a registered authenticator's scheme is blank.
         */
        override fun build(): Auth {
            require(authenticators.keys.none { it.isBlank() }) { "Authenticator scheme must not be blank" }
            return if (authenticators.isEmpty()) {
                Auth(emptyList(), emptyMap(), defaultSecurity)
            } else {
                Auth(
                    orderedAuthenticators = Collections.unmodifiableList(ArrayList(authenticators.values)),
                    authenticatorsByScheme = Collections.unmodifiableMap(LinkedHashMap(authenticators)),
                    defaultSecurity = defaultSecurity,
                )
            }
        }

        override fun toString(): String =
            "Auth.Builder(schemes=${authenticators.keys}, defaultSecurity=$defaultSecurity)"

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: Auth): Builder = Builder(source)
        }
    }

    /** Constants and factory for [Auth]. */
    public companion object {
        /** Reserved built-in plugin identifier for [Auth]. */
        public const val ID: String = "dexpace.auth"

        /** Returns a fresh [Builder]. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()
    }
}

private class SelectedAuthenticator(
    val authenticator: Authenticator,
    val scopes: List<String>,
) {
    /** The request as this authenticator left it, without what those after it wrote (AUTH-30). */
    lateinit var written: Request
}

/**
 * Runtime [SlotStage] backing the [Auth] plugin (SD-43, SD-56).
 */
internal class AuthStage(
    private val orderedAuthenticators: List<Authenticator>,
    private val authenticatorsByScheme: Map<String, Authenticator>,
    private val defaultSecurity: SecurityRequirement?,
) : SlotStage {
    // Unset, a call without a security option is anonymous (AUTH-4): say so, as it sends no credential.
    override val description: String =
        "authenticators=$orderedAuthenticators, defaultSecurity=${defaultSecurity ?: "none"}"

    override fun isActiveFor(
        call: Call,
        chainAttributes: ChainAttributes?,
    ): Boolean {
        val effective = call.options.security ?: defaultSecurity
        return effective != null && effective != SecurityRequirement.ANONYMOUS
    }

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        // Trust check comes first (SD-43, AUTH-29): untrusted origins never reach any authenticator
        // and never trip the HTTPS guard.
        if (!Origin.isTrusted(call, request.url)) {
            return call.descend(nextStage, request, chainAttributes)
        }

        val requirement = call.options.security ?: defaultSecurity ?: SecurityRequirement.ANONYMOUS
        val selected = selectAuthenticators(requirement)
        if (selected.isEmpty()) {
            return call.descend(nextStage, request, chainAttributes)
        }

        checkHttps(request.url, selected)
        val authorized = applyAuthenticators(call, request, selected)
        val response = call.descend(nextStage, authorized, chainAttributes)
        notifyOutcomes(selected, response, isReplay = false)

        if (response.status.code != Status.UNAUTHORIZED.code ||
            response.headers.get(HttpHeaderName.WWW_AUTHENTICATE) == null ||
            !Origin.isTrusted(call, authorized.url)
        ) {
            return response
        }

        return handleChallenge(call, response, selected, chainAttributes, nextStage)
    }

    private fun selectAuthenticators(requirement: SecurityRequirement): List<SelectedAuthenticator> {
        for (alternative in requirement.alternatives) {
            if (alternative.isEmpty()) {
                return emptyList()
            }
            if (alternative.keys.all { it in authenticatorsByScheme }) {
                return orderSelectedByRegistration(alternative)
            }
        }
        val requiredDesc =
            requirement.alternatives.joinToString(", ", "[", "]") { alt ->
                alt.keys.joinToString(" + ", "{", "}")
            }
        val registeredDesc = orderedAuthenticators.joinToString(", ", "[", "]") { it.scheme }
        error(
            "No security alternative in $requiredDesc can be satisfied by registered schemes $registeredDesc",
        )
    }

    private fun orderSelectedByRegistration(alternative: Map<String, List<String>>): List<SelectedAuthenticator> {
        val selected = ArrayList<SelectedAuthenticator>(alternative.size)
        for (authenticator in orderedAuthenticators) {
            val scopes = alternative[authenticator.scheme]
            if (scopes != null) {
                selected.add(SelectedAuthenticator(authenticator, scopes))
            }
        }
        return selected
    }

    private fun checkHttps(
        url: URL,
        selected: List<SelectedAuthenticator>,
    ) {
        check(UrlSyntax.asciiEqualsIgnoreCase(url.protocol, HTTPS_SCHEME)) {
            val schemes = selected.joinToString(", ") { it.authenticator.scheme }
            "Refusing to attach credentials for scheme(s) [$schemes] over non-HTTPS URL scheme '${url.protocol}'"
        }
    }

    @Throws(IOException::class)
    private suspend fun applyAuthenticators(
        call: Call,
        initial: Request,
        selected: List<SelectedAuthenticator>,
    ): Request {
        var current = initial
        for (item in selected) {
            val stage = callUserCode { item.authenticator.authenticateAsync(current, call, item.scopes) }
            // Bound to a local, not assigned to `current` directly: across the suspension in
            // `awaitStage` that form costs this function's continuation one more field per call.
            val next =
                if (stage != null) {
                    val resolved = Suspensions.awaitStage(call, stage, isTransportStage = false)
                    checkNotNull(resolved) {
                        "Authenticator '${item.authenticator.scheme}' returned null from authenticateAsync"
                    }
                } else {
                    val resolved =
                        BlockingRegions.run(call) {
                            invokeAuthenticateNullSafe(item.authenticator, current, call, item.scopes)
                        }
                    if (call.isSelfOrAncestorAborted()) {
                        throw call.selfOrAncestorAbortException()
                    }
                    checkNotNull(resolved) {
                        "Authenticator '${item.authenticator.scheme}' returned null from authenticate"
                    }
                }
            item.written = next
            current = next
        }
        return current
    }

    @Suppress("RedundantNullableReturnType")
    @Throws(IOException::class)
    private fun invokeAuthenticateNullSafe(
        authenticator: Authenticator,
        request: Request,
        call: Call,
        scopes: List<String>,
    ): Request? = callUserCode { asNullable(authenticator.authenticate(request, call, scopes)) }

    @Throws(IOException::class)
    private suspend fun handleChallenge(
        call: Call,
        response: Response,
        selected: List<SelectedAuthenticator>,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        var replacement: Request? = null
        var handling = 0
        try {
            for (index in selected.indices) {
                val item = selected[index]
                val stage =
                    callUserCode { item.authenticator.onChallengeAsync(item.written, response, call, item.scopes) }
                val candidate =
                    if (stage != null) {
                        Suspensions.awaitStage(call, stage, isTransportStage = false)
                    } else {
                        BlockingRegions.run(call) {
                            callUserCode { item.authenticator.onChallenge(item.written, response, call, item.scopes) }
                        }
                    }
                if (call.isSelfOrAncestorAborted()) {
                    throw call.selfOrAncestorAbortException()
                }
                if (candidate != null) {
                    replacement = candidate
                    handling = index
                    break
                }
            }
        } catch (t: Throwable) {
            throw failChallenge(call, response, selected, t)
        }

        if (replacement == null) {
            emitAuthChallenged(
                call = call,
                scheme = firstChallengeScheme(response) ?: selected[0].authenticator.scheme,
                isReplayed = false,
                reason = REASON_DECLINED,
            )
            return response
        }

        return replayOrReturn(call, response, replacement, selected, handling, chainAttributes, nextStage)
    }

    private fun failChallenge(
        call: Call,
        response: Response,
        selected: List<SelectedAuthenticator>,
        failure: Throwable,
    ): Throwable {
        val scheme = firstChallengeScheme(response) ?: selected[0].authenticator.scheme
        val toThrow = closeSuppressing(response, failure)
        emitAuthChallenged(call, scheme, isReplayed = false, reason = REASON_ERROR)
        return toThrow
    }

    @Throws(IOException::class)
    private suspend fun replayOrReturn(
        call: Call,
        original401: Response,
        replacement: Request,
        selected: List<SelectedAuthenticator>,
        handling: Int,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        val scheme = selected[handling].authenticator.scheme
        if (!Origin.isTrusted(call, replacement.url)) {
            emitAuthChallenged(call, scheme, isReplayed = false, reason = REASON_UNTRUSTED_ORIGIN)
            return original401
        }
        if (!UrlSyntax.asciiEqualsIgnoreCase(replacement.url.protocol, HTTPS_SCHEME)) {
            val error =
                IllegalStateException(
                    "Refusing to replay credentials for scheme [$scheme] over non-HTTPS URL scheme " +
                        "'${replacement.url.protocol}'",
                )
            val toThrow = closeSuppressing(original401, error)
            emitAuthChallenged(call, scheme, isReplayed = false, reason = REASON_NON_HTTPS)
            throw toThrow
        }
        if (!TransportFailures.isBodyResendable(replacement)) {
            emitAuthChallenged(call, scheme, isReplayed = false, reason = REASON_NON_REPLAYABLE_BODY)
            return original401
        }

        // The authenticators after the one that answered ran on the credential the server refused.
        val replay =
            try {
                applyAuthenticators(call, replacement, selected.subList(handling + 1, selected.size))
            } catch (t: Throwable) {
                throw failChallenge(call, original401, selected, t)
            }

        closeQuietly(original401)
        emitAuthChallenged(call, scheme, isReplayed = true, reason = REASON_REPLAYED)
        val prevReplay = call.isReplay
        call.isReplay = true
        val replayResponse =
            try {
                call.descend(nextStage, replay, chainAttributes)
            } finally {
                call.isReplay = prevReplay
            }
        selected[handling].written = replacement
        notifyOutcomes(selected, replayResponse, isReplay = true)
        return replayResponse
    }

    private fun notifyOutcomes(
        selected: List<SelectedAuthenticator>,
        response: Response,
        isReplay: Boolean,
    ) {
        for (i in selected.indices) {
            val item = selected[i]
            val digest = item.authenticator as? HttpDigestAuthenticator ?: continue
            digest.onOutcome(item.written, response, isReplay)
        }
    }

    private fun emitAuthChallenged(
        call: Call,
        scheme: String,
        isReplayed: Boolean,
        reason: String,
    ) {
        call.emitIfObserved(CoreEvents.AUTH_CHALLENGED) {
            AuthChallenged(
                callId = call.id,
                scheme = scheme,
                isReplayed = isReplayed,
                reason = reason,
            )
        }
    }

    private fun firstChallengeScheme(response: Response): String? = response.challenges().firstOrNull()?.scheme

    private companion object {
        private const val HTTPS_SCHEME: String = "https"
        private const val REASON_REPLAYED: String = "replayed"
        private const val REASON_DECLINED: String = "declined"
        private const val REASON_UNTRUSTED_ORIGIN: String = "untrusted_origin"
        private const val REASON_NON_HTTPS: String = "non_https"
        private const val REASON_NON_REPLAYABLE_BODY: String = "non_replayable_body"
        private const val REASON_ERROR: String = "error"
    }
}
