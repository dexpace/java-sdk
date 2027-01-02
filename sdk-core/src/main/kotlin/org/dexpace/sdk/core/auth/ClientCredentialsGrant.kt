/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.auth

import org.dexpace.sdk.core.SdkBuilder
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.QueryParams
import org.dexpace.sdk.core.http.pipeline.Origin
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.decode
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.internal.UrlSyntax
import org.dexpace.sdk.core.internal.checkRequired
import org.dexpace.sdk.core.internal.immutableList
import org.dexpace.sdk.core.serde.DeserializationException
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.serde.SerdeException
import org.dexpace.sdk.core.serde.TypeRef
import java.io.IOException
import java.math.BigDecimal
import java.math.BigInteger
import java.net.MalformedURLException
import java.net.URISyntaxException
import java.net.URL
import java.net.URLEncoder
import java.time.DateTimeException
import java.time.Duration
import java.time.Instant
import java.util.Base64

/**
 * OAuth 2.0 Client Credentials Grant [TokenCredential] (RFC 6749 §4.4, AUTH-45, AUTH-46).
 *
 * Intended to be passed to [HttpBearerAuthenticator], which provides single-flight token caching,
 * ahead-of-expiry refresh, and `401 Bearer` challenge eviction on top of this grant. OAuth 2.0
 * refresh-token grants are outside this class and tracked separately in `#214`.
 *
 * ## Wire format and authentication
 * Sends an HTTPS `POST` with `Content-Type: application/x-www-form-urlencoded` and
 * `Accept: <serde.mediaType>` carrying `grant_type=client_credentials`, `scope` (space-separated,
 * omitted when [TokenRequest.scopes] is empty), and any configured extra [Builder.parameter]s:
 * - [ClientAuthentication.BASIC] (default): sends `Authorization: Basic …` with `client_id` and
 *   `client_secret` form-encoded before Base64 per RFC 6749 §2.3.1.
 * - [ClientAuthentication.REQUEST_BODY]: sends `client_id` and `client_secret` in the form body.
 *
 * ## Token endpoint trust
 * When used inside [HttpBearerAuthenticator], each token request runs over the originating call's
 * side pipeline under that call's trusted-origin set (`TRUST-8`). If the token endpoint is on a
 * different origin from the API and uses [ClientAuthentication.BASIC], register the token
 * endpoint's origin via `HttpPipeline.Builder.addTrustedOrigin(...)` so the side pipeline permits
 * the `Authorization` header.
 *
 * ## Token lifetime and secret hygiene
 * - Expiry is measured from [Clock.now] captured immediately before the token request is sent.
 * - A missing or `null` `expires_in` uses [Builder.defaultLifetime] (default 1 hour) silently.
 * - An unreadable, non-positive, non-integer, or overflowing `expires_in` logs one warning (with
 *   no part of the response) and uses [Builder.defaultLifetime] — never an unlimited lifetime.
 * - No part of a `2xx` token response ever appears in any exception message, cause, suppressed
 *   throwable, or log record (`AUTH-46`).
 *
 * ## Thread-safety and redaction
 * Immutable and safe to share concurrently across threads and derived pipelines. [toString] prints
 * only the token endpoint's origin and [ClientAuthentication] mode, never credentials or custom
 * parameter values.
 */
public class ClientCredentialsGrant private constructor(
    private val tokenUrl: URL,
    private val credentials: ClientCredentials,
    private val serde: Serde,
    extraParameters: List<Pair<String, String>>,
    private val defaultLifetime: Duration,
    private val clock: Clock,
    private val logger: ClientLogger,
) : TokenCredential {
    private val tokenOrigin: String = UrlRedactor.origin(tokenUrl)
    private val extraParameters: List<Pair<String, String>> = immutableList(extraParameters)
    private val basicHeaderValue: String? =
        if (credentials.authentication == ClientAuthentication.BASIC) {
            formEncodedBasicHeader(credentials.clientId, credentials.clientSecret)
        } else {
            null
        }

    /** Returns a new [Builder] prefilled with this grant's settings. */
    public fun newBuilder(): Builder = Builder.from(this)

    /**
     * Fetches a fresh [BearerToken] from the configured HTTPS token endpoint using the OAuth 2.0
     * client credentials grant.
     *
     * A non-2xx token response (any `4xx` or `5xx`, including `401 Unauthorized`) throws
     * [org.dexpace.sdk.core.errors.HttpException]; inspect `HttpException.response.url` to
     * distinguish a token-endpoint `401` from an API `401`. A `2xx` response that cannot be
     * decoded or lacks a valid `access_token` / `Bearer` `token_type` throws
     * [DeserializationException] naming only the token endpoint's origin and missing/invalid field,
     * with no part of the response body or decoder exception attached (`AUTH-46`).
     */
    @Throws(IOException::class)
    override fun getToken(
        request: TokenRequest,
        sender: Sender,
    ): BearerToken {
        val formBuilder = QueryParams.builder().add("grant_type", "client_credentials")
        if (request.scopes.isNotEmpty()) {
            formBuilder.add("scope", request.scopes.joinToString(" "))
        }
        for ((name, value) in extraParameters) {
            formBuilder.add(name, value)
        }
        if (credentials.authentication == ClientAuthentication.REQUEST_BODY) {
            formBuilder.add("client_id", credentials.clientId)
            formBuilder.add("client_secret", credentials.clientSecret)
        }

        val reqBuilder =
            Request.builder()
                .post(RequestBody.form(formBuilder.build()))
                .url(tokenUrl)
                .setHeader(HttpHeaderName.ACCEPT, serde.mediaType.toString())
        val authHeader = basicHeaderValue
        if (authHeader != null) {
            reqBuilder.setHeader(HttpHeaderName.AUTHORIZATION, authHeader)
        }

        val startedAt = clock.now()
        val response = sender.send(reqBuilder.build())
        val fields = decodeTokenFields(response)
        return extractBearerToken(fields, startedAt)
    }

    override fun toString(): String =
        "ClientCredentialsGrant(tokenEndpoint=$tokenOrigin, clientAuthentication=${credentials.authentication})"

    private fun decodeTokenFields(response: Response): Map<String, Any> =
        try {
            response.decode(serde, TOKEN_RESPONSE_TYPE)
        } catch (_: SerdeException) {
            // Never attach the decoder's exception as cause or suppressed: codecs commonly quote
            // offending input text, which in a 2xx token response may contain the access token.
            throw DeserializationException("Token response from $tokenOrigin could not be decoded")
        }

    private fun extractBearerToken(
        fields: Map<String, Any>,
        startedAt: Instant,
    ): BearerToken {
        val rawToken = fields["access_token"]
        if (rawToken !is String || rawToken.isBlank()) {
            throw DeserializationException(
                "Token response from $tokenOrigin is missing a valid 'access_token' field",
            )
        }
        val rawType = fields["token_type"]
        if (rawType !is String || !UrlSyntax.asciiEqualsIgnoreCase(rawType, "Bearer")) {
            throw DeserializationException(
                "Token response from $tokenOrigin has missing or unsupported 'token_type' field",
            )
        }
        val expiresAt = resolveExpiresAt(fields["expires_in"], startedAt)
        return BearerToken(rawToken, expiresAt)
    }

    private fun resolveExpiresAt(
        rawExpiresIn: Any?,
        startedAt: Instant,
    ): Instant {
        if (rawExpiresIn == null) {
            return addLifetimeClamped(startedAt, defaultLifetime)
        }
        val seconds = parsePositiveSeconds(rawExpiresIn)
        val computed = if (seconds != null) addSecondsOrNull(startedAt, seconds) else null
        if (computed != null) {
            return computed
        }
        logger.atWarn()
            .event(EVENT_EXPIRES_IN_INVALID)
            .field("origin", tokenOrigin)
            .field("defaultLifetimeSeconds", defaultLifetime.seconds)
            .log("Token response carried an unreadable expires_in value; using defaultLifetime")
        return addLifetimeClamped(startedAt, defaultLifetime)
    }

    private class ClientCredentials(
        val clientId: String,
        val clientSecret: String,
        val authentication: ClientAuthentication,
    )

    /**
     * Mutable builder for [ClientCredentialsGrant].
     *
     * **Cross-origin token endpoints:** with the default [ClientAuthentication.BASIC], if the
     * token endpoint is on a different origin from the API being called, you must register the
     * token endpoint's origin via `HttpPipeline.Builder.addTrustedOrigin(...)` so the side
     * pipeline permits the `Authorization` header (`TRUST-8`). Note that trusting that origin
     * trusts it with every credential configured on the pipeline. [ClientAuthentication.REQUEST_BODY]
     * sends credentials in the form body and requires no `addTrustedOrigin` setting.
     *
     * Construct via [ClientCredentialsGrant.builder] or [ClientCredentialsGrant.newBuilder].
     */
    public class Builder private constructor() : SdkBuilder<ClientCredentialsGrant> {
        private var tokenUrl: URL? = null
        private var clientId: String? = null
        private var clientSecret: String? = null
        private var serde: Serde? = null
        private var clientAuthentication: ClientAuthentication = ClientAuthentication.BASIC
        private val extraParameters: MutableList<Pair<String, String>> = ArrayList()
        private var defaultLifetime: Duration = DEFAULT_LIFETIME
        private var clock: Clock = Clock.SYSTEM
        private var logger: ClientLogger = DEFAULT_LOGGER

        private constructor(source: ClientCredentialsGrant) : this() {
            tokenUrl = source.tokenUrl
            clientId = source.credentials.clientId
            clientSecret = source.credentials.clientSecret
            serde = source.serde
            clientAuthentication = source.credentials.authentication
            extraParameters.addAll(source.extraParameters)
            defaultLifetime = source.defaultLifetime
            clock = source.clock
            logger = source.logger
        }

        /**
         * Sets the OAuth 2.0 token endpoint URL. Must be an absolute `https://` URL with a valid
         * host and no fragment (`AUTH-46`). Required before [build].
         *
         * @throws IllegalArgumentException if [value] is not a valid fragment-free `https://` URL.
         */
        public fun tokenUrl(value: String): Builder =
            apply {
                tokenUrl = parseHttpsTokenUrl(value)
            }

        /**
         * Sets the OAuth 2.0 `client_id`. Must not be empty. Required before [build].
         *
         * @throws IllegalArgumentException if [value] is empty.
         */
        public fun clientId(value: String): Builder =
            apply {
                require(value.isNotEmpty()) { "clientId must not be empty" }
                clientId = value
            }

        /**
         * Sets the OAuth 2.0 `client_secret`. Must not be empty. Required before [build].
         *
         * @throws IllegalArgumentException if [value] is empty.
         */
        public fun clientSecret(value: String): Builder =
            apply {
                require(value.isNotEmpty()) { "clientSecret must not be empty" }
                clientSecret = value
            }

        /**
         * Sets the [Serde] used to decode token endpoint JSON responses. The supplied [Serde] must
         * support decoding `Map<String, Any>`. Required before [build].
         */
        public fun serde(value: Serde): Builder =
            apply {
                serde = value
            }

        /**
         * Sets how client credentials are sent to the token endpoint. Defaults to
         * [ClientAuthentication.BASIC].
         */
        public fun clientAuthentication(value: ClientAuthentication): Builder =
            apply {
                clientAuthentication = value
            }

        /**
         * Appends an extra form parameter (such as `audience` or `resource`) to the token request.
         * Refuses blank names and parameter names managed by this grant (`grant_type`, `scope`,
         * `client_id`, `client_secret`).
         *
         * @throws IllegalArgumentException if [name] is blank or reserved.
         */
        public fun parameter(
            name: String,
            value: String,
        ): Builder =
            apply {
                require(name.isNotBlank()) { "parameter name must not be blank" }
                require(name !in RESERVED_PARAMETERS) {
                    "parameter '$name' is managed by ClientCredentialsGrant and cannot be set explicitly"
                }
                extraParameters.add(name to value)
            }

        /**
         * Sets the fallback token lifetime used when `expires_in` is absent, `null`, or
         * unreadable. Must be strictly positive and must not overflow [Instant] from [clock]'s
         * current time. Defaults to 1 hour.
         *
         * @throws IllegalArgumentException if [value] is zero or negative.
         */
        public fun defaultLifetime(value: Duration): Builder =
            apply {
                require(!value.isZero && !value.isNegative) { "defaultLifetime must be positive" }
                defaultLifetime = value
            }

        /** Sets the [Clock] used to compute expiry instants. Defaults to [Clock.SYSTEM]. */
        public fun clock(value: Clock): Builder =
            apply {
                clock = value
            }

        @JvmSynthetic
        internal fun logger(value: ClientLogger): Builder =
            apply {
                logger = value
            }

        /**
         * Builds an immutable [ClientCredentialsGrant].
         *
         * @throws IllegalStateException if [tokenUrl], [clientId], [clientSecret], or [serde] was
         *   not set.
         * @throws IllegalArgumentException if [defaultLifetime] overflows [Instant] from [clock].
         */
        override fun build(): ClientCredentialsGrant {
            val resolvedUrl = checkRequired("tokenUrl", tokenUrl)
            val resolvedId = checkRequired("clientId", clientId)
            val resolvedSecret = checkRequired("clientSecret", clientSecret)
            val resolvedSerde = checkRequired("serde", serde)
            require(addDurationOrNull(clock.now(), defaultLifetime) != null) {
                "defaultLifetime exceeds Instant range from current clock time"
            }
            return ClientCredentialsGrant(
                tokenUrl = resolvedUrl,
                credentials = ClientCredentials(resolvedId, resolvedSecret, clientAuthentication),
                serde = resolvedSerde,
                extraParameters = extraParameters,
                defaultLifetime = defaultLifetime,
                clock = clock,
                logger = logger,
            )
        }

        override fun toString(): String =
            "ClientCredentialsGrant.Builder(tokenEndpoint=${tokenUrl?.let(UrlRedactor::origin)}, " +
                "clientAuthentication=$clientAuthentication)"

        internal companion object {
            @JvmSynthetic
            internal fun create(): Builder = Builder()

            @JvmSynthetic
            internal fun from(source: ClientCredentialsGrant): Builder = Builder(source)
        }
    }

    /** Factory entry point for [ClientCredentialsGrant]. */
    public companion object {
        private val DEFAULT_LIFETIME: Duration = Duration.ofHours(1L)
        private val DEFAULT_LOGGER: ClientLogger = ClientLogger(ClientCredentialsGrant::class.java)
        private val MAX_LONG_BIG_INT: BigInteger = BigInteger.valueOf(Long.MAX_VALUE)
        private val RESERVED_PARAMETERS: Set<String> = setOf("grant_type", "scope", "client_id", "client_secret")
        private val TOKEN_RESPONSE_TYPE: TypeRef<Map<String, Any>> =
            TypeRef.mapOf(TypeRef.of(String::class.java), TypeRef.of(Any::class.java))
        private const val EVENT_EXPIRES_IN_INVALID = "http.auth.token_expires_in_invalid"
        private const val HTTPS_SCHEME = "https"
        private const val MAX_LONG_DIGITS = 19L

        /** Returns a fresh [Builder]. */
        @JvmStatic
        public fun builder(): Builder = Builder.create()

        private fun parseHttpsTokenUrl(raw: String): URL {
            val shown = UrlRedactor.origin(raw)
            val parsed =
                try {
                    URL(raw)
                } catch (_: MalformedURLException) {
                    throw IllegalArgumentException("Invalid tokenUrl '$shown': must be a valid https URL")
                }
            try {
                parsed.toURI()
            } catch (_: URISyntaxException) {
                throw IllegalArgumentException("Invalid tokenUrl '$shown': must be a valid https URI")
            }
            require(UrlSyntax.asciiEqualsIgnoreCase(parsed.protocol, HTTPS_SCHEME)) {
                "tokenUrl '$shown' must use https"
            }
            require(Origin.of(parsed) != null) {
                "tokenUrl '$shown' must have a valid host"
            }
            require(parsed.ref == null) {
                "tokenUrl '$shown' must not contain a fragment"
            }
            return parsed
        }

        private fun formEncodedBasicHeader(
            clientId: String,
            clientSecret: String,
        ): String {
            val encodedId = URLEncoder.encode(clientId, "UTF-8")
            val encodedSecret = URLEncoder.encode(clientSecret, "UTF-8")
            return "Basic " +
                Base64.getEncoder().encodeToString("$encodedId:$encodedSecret".toByteArray(Charsets.UTF_8))
        }

        @Suppress("ReturnCount")
        private fun parsePositiveSeconds(raw: Any): Long? =
            when (raw) {
                is Byte, is Short, is Int, is Long -> raw.toLong().takeIf { it > 0L }
                is BigInteger ->
                    if (raw.signum() > 0 && raw <= MAX_LONG_BIG_INT) raw.toLong() else null
                is BigDecimal -> parseBigDecimalSeconds(raw)
                is Float ->
                    if (raw.isFinite() && raw > 0f) {
                        parseBigDecimalSeconds(BigDecimal.valueOf(raw.toDouble()))
                    } else {
                        null
                    }
                is Double ->
                    if (raw.isFinite() && raw > 0.0) {
                        parseBigDecimalSeconds(BigDecimal.valueOf(raw))
                    } else {
                        null
                    }
                is String -> parseDigitStringSeconds(raw)
                else -> null
            }

        @Suppress("ReturnCount")
        private fun parseBigDecimalSeconds(value: BigDecimal): Long? {
            if (value.signum() <= 0) return null
            val stripped = value.stripTrailingZeros()
            if (stripped.scale() > 0) return null
            if (stripped.precision().toLong() - stripped.scale().toLong() > MAX_LONG_DIGITS) return null
            val intVal = stripped.toBigIntegerExact()
            return if (intVal <= MAX_LONG_BIG_INT) intVal.toLong() else null
        }

        private fun parseDigitStringSeconds(value: String): Long? {
            if (value.isEmpty() || !value.all { it in '0'..'9' }) return null
            return value.toLongOrNull()?.takeIf { it > 0L }
        }

        private fun addSecondsOrNull(
            base: Instant,
            seconds: Long,
        ): Instant? =
            try {
                base.plusSeconds(seconds)
            } catch (_: DateTimeException) {
                null
            } catch (_: ArithmeticException) {
                null
            }

        private fun addDurationOrNull(
            base: Instant,
            duration: Duration,
        ): Instant? =
            try {
                base.plus(duration)
            } catch (_: DateTimeException) {
                null
            } catch (_: ArithmeticException) {
                null
            }

        private fun addLifetimeClamped(
            base: Instant,
            duration: Duration,
        ): Instant = addDurationOrNull(base, duration) ?: Instant.MAX
    }
}
