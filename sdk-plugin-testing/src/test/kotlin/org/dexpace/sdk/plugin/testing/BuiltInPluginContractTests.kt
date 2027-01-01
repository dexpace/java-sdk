/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.auth.HttpBasicAuthenticator
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.HttpDigestAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.DateHeader
import org.dexpace.sdk.core.http.pipeline.plugins.Decompression
import org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.RateLimit
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.Tracing
import org.dexpace.sdk.core.http.pipeline.plugins.UserAgent
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.RecordingTracer
import java.net.URL
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/** Base class installing [Io.provider] before every built-in plugin contract case. */
abstract class BuiltInPluginContractBase : HttpPluginContract()

/** Contract suite for the built-in [Redirect] plugin (§10.2). */
class RedirectPluginContractTest : BuiltInPluginContractBase() {
    private val instance = Redirect.builder().build()

    override fun plugin(): HttpPlugin = instance

    override fun request(): Request =
        Request.builder()
            .method(Method.GET)
            .url(URL("https://trusted.example/redirect-start"))
            .build()

    override fun configureHarness(harness: PluginHarness) {
        harness.transport.respond { req, _ ->
            if (req.url.path == "/redirect-start") {
                ContractDefaults.redirectResponse(req, "https://trusted.example/redirect-final")
            } else {
                ContractDefaults.okResponse(req, "redirected-ok")
            }
        }
    }
}

/** Contract suite for the built-in [Retry] plugin (§10.2). */
class RetryPluginContractTest : BuiltInPluginContractBase() {
    private val instance = Retry.builder().build()

    override fun plugin(): HttpPlugin = instance

    override fun configureHarness(harness: PluginHarness) {
        harness.transport.respond { req, call ->
            if (call.attempt == 1) {
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.SERVICE_UNAVAILABLE)
                    .body(CloseCountingResponseBody.ofText("retry-me"))
                    .build()
            } else {
                ContractDefaults.okResponse(req, "retried-ok")
            }
        }
    }
}

/** Contract suite for built-in [Auth] with [ApiKeyAuthenticator.header] (§10.2). */
class AuthApiKeyHeaderPluginContractTest : BuiltInPluginContractBase() {
    private val headerName = HttpHeaderName.of("X-Contract-Api-Key")
    private val secretKey = "api-key-header-secret-value"
    private val instance =
        Auth.builder()
            .addAuthenticator(ApiKeyAuthenticator.header("apiKeyHeader", headerName, secretKey))
            .defaultSecurity(SecurityRequirement.of("apiKeyHeader"))
            .build()

    override fun plugin(): HttpPlugin = instance

    override fun secretHeaders(): Set<HttpHeaderName> = setOf(headerName)

    override fun secretValues(): Set<String> = setOf(secretKey)
}

/** Contract suite for built-in [Auth] with [ApiKeyAuthenticator.query] (§10.2). */
class AuthApiKeyQueryPluginContractTest : BuiltInPluginContractBase() {
    private val paramName = "api_key_secret"
    private val secretKey = "api-key-query-secret-value"
    private val instance =
        Auth.builder()
            .addAuthenticator(ApiKeyAuthenticator.query("apiKeyQuery", paramName, secretKey))
            .defaultSecurity(SecurityRequirement.of("apiKeyQuery"))
            .build()

    override fun plugin(): HttpPlugin = instance

    override fun secretQueryParameters(): Set<String> = setOf(paramName)

    override fun secretValues(): Set<String> = setOf(secretKey)
}

/** Contract suite for built-in [Auth] with [ApiKeyAuthenticator.cookie] (§10.2). */
class AuthApiKeyCookiePluginContractTest : BuiltInPluginContractBase() {
    private val secretKey = "api-key-cookie-secret-value"
    private val instance =
        Auth.builder()
            .addAuthenticator(ApiKeyAuthenticator.cookie("apiKeyCookie", "session_key", secretKey))
            .defaultSecurity(SecurityRequirement.of("apiKeyCookie"))
            .build()

    override fun plugin(): HttpPlugin = instance

    override fun secretValues(): Set<String> = setOf(secretKey)
}

/** Contract suite for built-in [Auth] with [HttpBasicAuthenticator] (§10.2). */
class AuthBasicPluginContractTest : BuiltInPluginContractBase() {
    private val user = "contract-user"
    private val password = "basic-secret-password"
    private val encoded = Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))
    private val instance =
        Auth.builder()
            .addAuthenticator(HttpBasicAuthenticator("basicAuth", user, password))
            .defaultSecurity(SecurityRequirement.of("basicAuth"))
            .build()

    override fun plugin(): HttpPlugin = instance

    override fun secretValues(): Set<String> = setOf(password, encoded)
}

/** Contract suite for built-in [Auth] with [HttpBearerAuthenticator] (§10.2). */
class AuthBearerPluginContractTest : BuiltInPluginContractBase() {
    private val bearerSecret = "bearer-access-token-secret"
    private val credential = TokenCredential { _, _ -> BearerToken(bearerSecret, expiresAt = null) }
    private val instance =
        Auth.builder()
            .addAuthenticator(HttpBearerAuthenticator("bearerAuth", credential))
            .defaultSecurity(SecurityRequirement.of("bearerAuth"))
            .build()

    override fun plugin(): HttpPlugin = instance

    override fun secretValues(): Set<String> = setOf(bearerSecret)
}

/** Contract suite for built-in [Auth] with [HttpDigestAuthenticator] (§10.2). */
class AuthDigestPluginContractTest : BuiltInPluginContractBase() {
    private val user = "contract-user"
    private val password = "digest-secret-password"
    private val instance =
        Auth.builder()
            .addAuthenticator(HttpDigestAuthenticator("digestAuth", user, password))
            .defaultSecurity(SecurityRequirement.of("digestAuth"))
            .build()

    override fun plugin(): HttpPlugin = instance

    override fun secretValues(): Set<String> = setOf(password)

    override fun configureHarness(harness: PluginHarness) {
        harness.transport.respond { req, _ ->
            val auth = req.headers.get(HttpHeaderName.AUTHORIZATION)
            if (auth == null || !auth.startsWith("Digest ")) {
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.UNAUTHORIZED)
                    .addHeader(
                        HttpHeaderName.WWW_AUTHENTICATE.rawName,
                        "Digest realm=\"contract\", nonce=\"contract-nonce-1\", qop=\"auth\", algorithm=SHA-256",
                    )
                    .body(CloseCountingResponseBody.ofText("challenge"))
                    .build()
            } else {
                ContractDefaults.okResponse(req, "digest-ok")
            }
        }
    }
}

/** Contract suite for built-in [Logging] at [HttpLogLevel.NONE] (§10.2). */
class LoggingNonePluginContractTest : BuiltInPluginContractBase() {
    private val instance = Logging.builder().level(HttpLogLevel.NONE).build()

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for built-in [Logging] at [HttpLogLevel.HEADERS] (§10.2). */
class LoggingHeadersPluginContractTest : BuiltInPluginContractBase() {
    private val instance = Logging.builder().level(HttpLogLevel.HEADERS).build()

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for built-in [Logging] at [HttpLogLevel.BODY_AND_HEADERS] (§10.2). */
class LoggingBodyAndHeadersPluginContractTest : BuiltInPluginContractBase() {
    private val instance = Logging.builder().level(HttpLogLevel.BODY_AND_HEADERS).build()

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for the built-in [Tracing] plugin (§10.2). */
class TracingPluginContractTest : BuiltInPluginContractBase() {
    private val instance = Tracing.create(RecordingTracer())

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for the built-in [Idempotency] plugin (§10.2). */
class IdempotencyPluginContractTest : BuiltInPluginContractBase() {
    private val instance = Idempotency.builder().build()

    override fun plugin(): HttpPlugin = instance

    override fun request(): Request =
        Request.builder()
            .method(Method.POST)
            .url(URL("https://trusted.example/items"))
            .build()
}

/** Contract suite for the built-in [UserAgent] plugin (§10.2). */
class UserAgentPluginContractTest : BuiltInPluginContractBase() {
    private val instance = UserAgent.builder().addToken("contract-suite/1.0").build()

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for the built-in [DateHeader] plugin (§10.2). */
class DateHeaderPluginContractTest : BuiltInPluginContractBase() {
    private val instance = DateHeader.INSTANCE

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for the built-in [HttpErrorMapping] plugin (§10.2). */
class HttpErrorMappingPluginContractTest : BuiltInPluginContractBase() {
    private val instance = HttpErrorMapping.INSTANCE

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for the built-in [Monitor] plugin with an active subscriber (§10.2). */
class MonitorPluginContractTest : BuiltInPluginContractBase() {
    private val seenEvents = AtomicInteger(0)
    private val instance =
        Monitor.create().apply {
            subscribe(CoreEvents.CALL_FINISHED) { _, _ ->
                seenEvents.incrementAndGet()
            }
        }

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for the built-in [RateLimit] plugin (§10.2). */
class RateLimitPluginContractTest : BuiltInPluginContractBase() {
    private val instance = RateLimit.builder().permits(1_000, Duration.ofSeconds(1)).burst(128).build()

    override fun plugin(): HttpPlugin = instance
}

/** Contract suite for the built-in [Decompression] plugin (§10.2). */
class DecompressionPluginContractTest : BuiltInPluginContractBase() {
    override fun plugin(): HttpPlugin = Decompression.INSTANCE
}
