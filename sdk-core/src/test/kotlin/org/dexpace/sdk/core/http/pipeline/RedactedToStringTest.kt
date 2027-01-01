/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.BearerToken
import org.dexpace.sdk.core.auth.HttpBasicAuthenticator
import org.dexpace.sdk.core.auth.HttpBearerAuthenticator
import org.dexpace.sdk.core.auth.HttpDigestAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.auth.TokenCredential
import org.dexpace.sdk.core.auth.TokenRequest
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.request.AttributeKey
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.PeekedResponse
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.peek
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.io.File
import java.lang.reflect.Modifier
import java.net.InetSocketAddress
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies SD-75: SDK-implemented types are final, never `data class`es, and their `toString()`
 * prints no header value, no query value, and no unredacted URL (including two-`@` userinfo).
 *
 * Also checks the `sdk-core/src/main` source tree under `client`, `http.pipeline`, and `auth`
 * so every new public class added by the redesign is listed and tested here.
 */
class RedactedToStringTest {
    companion object {
        private const val PLANTED_AUTH = "PLANTED_AUTH_TOK_9182"
        private const val PLANTED_COOKIE = "PLANTED_COOKIE_VAL_7364"
        private const val PLANTED_API_KEY = "PLANTED_API_KEY_5519"
        private const val PLANTED_QUERY = "PLANTED_QUERY_SEC_4021"
        private const val PLANTED_USERINFO_PASS = "PLANTED_UINFO_PASS_8831"
        private const val PLANTED_USERINFO_USER = "bob@corp.example"

        private val PLANTED_SECRETS =
            listOf(
                PLANTED_AUTH,
                PLANTED_COOKIE,
                PLANTED_API_KEY,
                PLANTED_QUERY,
                PLANTED_USERINFO_PASS,
                PLANTED_USERINFO_USER,
            )

        /**
         * Pre-existing classes in `client` and `auth` covered by their own test suites rather than
         * the pipeline-plugin `toString()` matrix below.
         */
        private val LEGACY_EXCLUDED_CLASSES: Set<String> =
            setOf(
                "org.dexpace.sdk.core.auth.AuthChallengeParser",
                "org.dexpace.sdk.core.auth.AuthChallenge",
                "org.dexpace.sdk.core.auth.BearerToken",
                "org.dexpace.sdk.core.client.ProxyOptions",
            )

        /**
         * Public non-exception classes under `client`, `http.pipeline*`, and `auth` covered by
         * this suite (SD-75).
         */
        private val COVERED_TREE_CLASSES: Set<String> =
            setOf(
                "org.dexpace.sdk.core.auth.ApiKeyAuthenticator",
                "org.dexpace.sdk.core.auth.ClientCredentialsGrant",
                "org.dexpace.sdk.core.auth.HttpBasicAuthenticator",
                "org.dexpace.sdk.core.auth.HttpBearerAuthenticator",
                "org.dexpace.sdk.core.auth.HttpDigestAuthenticator",
                "org.dexpace.sdk.core.auth.SecurityRequirement",
                "org.dexpace.sdk.core.auth.TokenRequest",
                "org.dexpace.sdk.core.client.Call",
                "org.dexpace.sdk.core.client.DeadlineExceededException",
                "org.dexpace.sdk.core.client.NetworkException",
                "org.dexpace.sdk.core.http.pipeline.Chain",
                "org.dexpace.sdk.core.http.pipeline.HttpPipeline",
                "org.dexpace.sdk.core.http.pipeline.Order",
                "org.dexpace.sdk.core.http.pipeline.events.AttemptFinished",
                "org.dexpace.sdk.core.http.pipeline.events.AttemptStarted",
                "org.dexpace.sdk.core.http.pipeline.events.AuthChallenged",
                "org.dexpace.sdk.core.http.pipeline.events.CallCancelled",
                "org.dexpace.sdk.core.http.pipeline.events.CallFinished",
                "org.dexpace.sdk.core.http.pipeline.events.CallStarted",
                "org.dexpace.sdk.core.http.pipeline.events.CredentialRefreshed",
                "org.dexpace.sdk.core.http.pipeline.events.CallDeadlineExceeded",
                "org.dexpace.sdk.core.http.pipeline.events.EventDefinition",
                "org.dexpace.sdk.core.http.pipeline.events.RateLimitWait",
                "org.dexpace.sdk.core.http.pipeline.events.RedirectFollowed",
                "org.dexpace.sdk.core.http.pipeline.events.RetryScheduled",
                "org.dexpace.sdk.core.http.pipeline.events.SecretStripped",
                "org.dexpace.sdk.core.http.pipeline.plugins.Auth",
                "org.dexpace.sdk.core.http.pipeline.plugins.DateHeader",
                "org.dexpace.sdk.core.http.pipeline.plugins.Decompression",
                "org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping",
                "org.dexpace.sdk.core.http.pipeline.plugins.Idempotency",
                "org.dexpace.sdk.core.http.pipeline.plugins.Logging",
                "org.dexpace.sdk.core.http.pipeline.plugins.Monitor",
                "org.dexpace.sdk.core.http.pipeline.plugins.RateLimit",
                "org.dexpace.sdk.core.http.pipeline.plugins.RateLimitedException",
                "org.dexpace.sdk.core.http.pipeline.plugins.Redirect",
                "org.dexpace.sdk.core.http.pipeline.plugins.RedirectContext",
                "org.dexpace.sdk.core.http.pipeline.plugins.ResponseHeaderRetryPredicate",
                "org.dexpace.sdk.core.http.pipeline.plugins.Retry",
                "org.dexpace.sdk.core.http.pipeline.plugins.RetryContext",
                "org.dexpace.sdk.core.http.pipeline.plugins.Tracing",
                "org.dexpace.sdk.core.http.pipeline.plugins.UserAgent",
            )
    }

    private fun okResponse(
        req: Request,
        bodyText: String = "ok",
    ): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
            .headers(
                org.dexpace.sdk.core.http.common.Headers.builder()
                    .add(HttpHeaderName.SET_COOKIE, "sid=$PLANTED_COOKIE")
                    .add(HttpHeaderName.AUTHORIZATION, "Bearer $PLANTED_AUTH")
                    .add("X-Api-Key", PLANTED_API_KEY)
                    .add(HttpHeaderName.LOCATION, "https://api.example/next?api_key=$PLANTED_QUERY")
                    .build(),
            )
            .body(CloseCountingResponseBody.ofText(bodyText))
            .build()

    private fun plantedRequest(): Request =
        Request.builder()
            .get()
            .url(
                "https://$PLANTED_USERINFO_USER:$PLANTED_USERINFO_PASS@api.example/v1/items" +
                    "?api_key=$PLANTED_QUERY&safe=1",
            )
            .addHeader(HttpHeaderName.AUTHORIZATION, "Bearer $PLANTED_AUTH")
            .addHeader(HttpHeaderName.COOKIE, "sid=$PLANTED_COOKIE")
            .addHeader("X-Api-Key", PLANTED_API_KEY)
            .build()

    @Test
    fun `SDK-implemented types never expose planted secrets in toString or describe`() {
        val req = plantedRequest()
        val requestKey = AttributeKey.of("req", Request::class.java)
        val options =
            RequestOptions.builder()
                .operationName("getItems")
                .security(SecurityRequirement.of("bearer", "read"))
                .attribute(requestKey, req)
                .trustAnchor(req.url)
                .build()

        val capturedEvents = mutableListOf<Any>()
        val transport = FakeHttpTransport().respond { r, _ -> okResponse(r, "body-bytes") }
        val builder =
            HttpPipeline.builder(transport)
                .addTrustedOrigin("https://u:$PLANTED_USERINFO_PASS@partner.example/v1?api_key=$PLANTED_QUERY")
                .addSecretHeader(HttpHeaderName.of("X-Api-Key"))
                .addSecretQueryParameter("api_key")
                .addEventSink(capturingSink(capturedEvents))
        val pipeline = builder.build()
        pipeline.send(req).close()

        val call =
            Call(
                id = 42L,
                options = options,
                clock = Clock.SYSTEM,
                trustRoot = req.url,
                plan = pipeline.plan,
                initialRequest = req,
            )
        val response: Response = okResponse(req, "hello-world")
        val peeked: PeekedResponse = response.peek(16)
        try {
            val samples = mutableListOf<Pair<String, String>>()
            samples.addAll(sampleCorePipelineTypes(call, options, requestKey, peeked, pipeline, builder))
            samples.addAll(sampleAuthSamples(transport))
            samples.addAll(sampleLoggingToStrings())
            samples.addAll(sampleRedirectTypes(call, req, response))
            samples.addAll(sampleRetryToStrings(call, req, peeked.response))
            samples.addAll(sampleSmallPluginToStrings())
            samples.addAll(sampleCoreEventPayloads(call, req))
            for (event in capturedEvents) {
                samples.add(event.javaClass.simpleName to event.toString())
            }
            assertNoPlantedSecrets(samples)
            assertTrue(
                Modifier.isFinal(org.dexpace.sdk.core.instrumentation.CapturedContext::class.java.modifiers),
                "SD-75 requires CapturedContext to be final",
            )
        } finally {
            peeked.response.close()
        }
    }

    private fun sampleCorePipelineTypes(
        call: Call,
        options: RequestOptions,
        requestKey: AttributeKey<Request>,
        peeked: PeekedResponse,
        pipeline: HttpPipeline,
        builder: HttpPipeline.Builder,
    ): List<Pair<String, String>> {
        val chain = Chain(call, ChainInvocation(Thread.currentThread()), null) { r, _ -> okResponse(r) }
        val order = Order.before("com.example.a").andAfter("com.example.b")
        val security = SecurityRequirement.of("apiKey", "items:read")
        val proxy =
            ProxyOptions.builder()
                .address(InetSocketAddress.createUnresolved("proxy.example", 8080))
                .username(PLANTED_USERINFO_USER)
                .password(PLANTED_USERINFO_PASS)
                .build()
        return listOf(
            "Call" to call.toString(),
            "CapturedContext" to sampleCapturedContext().toString(),
            "Chain" to chain.toString(),
            "Order" to order.toString(),
            "RequestOptions" to options.toString(),
            "AttributeKey" to requestKey.toString(),
            "PeekedResponse" to peeked.toString(),
            "SecurityRequirement" to security.toString(),
            "HttpPipeline" to pipeline.toString(),
            "HttpPipeline.describe" to pipeline.describe(),
            "HttpPipeline.Builder" to builder.toString(),
            "ProxyOptions" to proxy.toString(),
            "EventDefinition" to
                org.dexpace.sdk.core.http.pipeline.events.CoreEvents.CALL_STARTED.toString(),
        )
    }

    private fun sampleRedirectTypes(
        call: Call,
        req: Request,
        response: Response,
    ): List<Pair<String, String>> {
        val redirectPredicate =
            object : org.dexpace.sdk.core.http.pipeline.plugins.RedirectPredicate {
                override fun shouldRedirect(
                    context: org.dexpace.sdk.core.http.pipeline.plugins.RedirectContext,
                ): Boolean = false

                override fun toString(): String = "SecretPredicate($PLANTED_AUTH, $PLANTED_QUERY)"
            }
        val redirectBuilder =
            org.dexpace.sdk.core.http.pipeline.plugins.Redirect.builder()
                .maxHops(3)
                .redirectPredicate(redirectPredicate)
        val redirect = redirectBuilder.build()
        val redirectContext =
            org.dexpace.sdk.core.http.pipeline.plugins.RedirectContext(
                request = req,
                response = response,
                location = req.url,
                isCrossOrigin = true,
                call = call,
            )
        return listOf(
            "Redirect" to redirect.toString(),
            "Redirect.Builder" to redirectBuilder.toString(),
            "RedirectContext" to redirectContext.toString(),
        )
    }

    private fun sampleRetryToStrings(
        call: Call,
        req: Request,
        resp: Response,
    ): List<Pair<String, String>> {
        val retryPlugin =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder()
                .retryPredicate { true }
                .delayStrategy { java.time.Duration.ofMillis(10) }
                .attemptHeader(HttpHeaderName.of("X-Attempt"))
                .build()
        val retryBuilder = retryPlugin.newBuilder()
        assertTrue(
            retryBuilder.toString().contains("retryAfterHeaders="),
            "Retry.Builder.toString() must include retryAfterHeaders: $retryBuilder",
        )
        val serverOverride = org.dexpace.sdk.core.http.pipeline.plugins.ResponseHeaderRetryPredicate()
        val retryContextResponse =
            org.dexpace.sdk.core.http.pipeline.plugins.RetryContext(
                request = req,
                call = call,
                response = resp,
                error = null,
                retryAfter = java.time.Duration.ofSeconds(1),
            )
        val retryContextError =
            org.dexpace.sdk.core.http.pipeline.plugins.RetryContext(
                request = req,
                call = call,
                response = null,
                error =
                    java.io.IOException(
                        "failed Bearer $PLANTED_AUTH " +
                            "https://$PLANTED_USERINFO_USER:$PLANTED_USERINFO_PASS@api.example" +
                            "?api_key=$PLANTED_QUERY",
                    ),
                retryAfter = null,
            )
        return listOf(
            "Retry" to retryPlugin.toString(),
            "Retry.Builder" to retryBuilder.toString(),
            "RetryContext(response)" to retryContextResponse.toString(),
            "RetryContext(error)" to retryContextError.toString(),
            "ResponseHeaderRetryPredicate" to serverOverride.toString(),
        )
    }

    @Test
    fun `Retry returned retryAfterHeaders is an unmodifiable copy`() {
        val input = mutableListOf(HttpHeaderName.RETRY_AFTER)
        val retry =
            org.dexpace.sdk.core.http.pipeline.plugins.Retry.builder()
                .retryAfterHeaders(input)
                .build()
        input.add(HttpHeaderName.RETRY_AFTER_MS)
        assertTrue(retry.retryAfterHeaders.size == 1, "Mutating input list must not mutate Retry")
        val asMutable = retry.retryAfterHeaders as MutableList<HttpHeaderName>
        kotlin.test.assertFailsWith<UnsupportedOperationException> {
            asMutable.add(HttpHeaderName.X_MS_RETRY_AFTER_MS)
        }
    }

    private fun sampleAuthSamples(transport: FakeHttpTransport): List<Pair<String, String>> {
        val apiKeyHeader =
            ApiKeyAuthenticator.header("apiKeyHeader", HttpHeaderName.of("X-Api-Key"), PLANTED_API_KEY)
        val apiKeyQuery = ApiKeyAuthenticator.query("apiKeyQuery", "api_key", PLANTED_QUERY)
        val apiKeyCookie = ApiKeyAuthenticator.cookie("apiKeyCookie", "sid", PLANTED_COOKIE)
        val basicAuth = HttpBasicAuthenticator("basic", PLANTED_USERINFO_USER, PLANTED_USERINFO_PASS)
        val digestAuth = HttpDigestAuthenticator("digest", PLANTED_USERINFO_USER, PLANTED_USERINFO_PASS)
        val dummySerde =
            object : org.dexpace.sdk.core.serde.Serde {
                override val mediaType = org.dexpace.sdk.core.http.common.CommonMediaTypes.APPLICATION_JSON

                override fun <T : Any> encode(
                    value: T,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                    output: java.io.OutputStream,
                ) = Unit

                override fun <T : Any> decode(
                    input: java.io.InputStream,
                    type: org.dexpace.sdk.core.serde.TypeRef<T>,
                ): T = throw UnsupportedOperationException()
            }
        val grantBuilder =
            org.dexpace.sdk.core.auth.ClientCredentialsGrant.builder()
                .tokenUrl("https://u:$PLANTED_USERINFO_PASS@auth.example/token?k=$PLANTED_QUERY")
                .clientId(PLANTED_API_KEY)
                .clientSecret(PLANTED_AUTH)
                .parameter("audience", PLANTED_COOKIE)
                .serde(dummySerde)
        val grant = grantBuilder.build()
        val bearerAuth =
            HttpBearerAuthenticator(
                "bearer",
                TokenCredential { _, _ -> BearerToken(PLANTED_AUTH, null) },
            )
        val tokenRequest = TokenRequest.of(listOf("read", "write"))
        val authBuilder =
            Auth.builder()
                .addAuthenticator(apiKeyHeader)
                .addAuthenticator(apiKeyQuery)
                .addAuthenticator(apiKeyCookie)
                .addAuthenticator(basicAuth)
                .addAuthenticator(digestAuth)
                .addAuthenticator(bearerAuth)
                .defaultSecurity(SecurityRequirement.of("apiKeyHeader"))
        val authPlugin = authBuilder.build()
        val secretCustomAuth =
            object : org.dexpace.sdk.core.auth.Authenticator {
                override val scheme: String = "custom"

                override fun authenticate(
                    request: Request,
                    call: Call,
                    scopes: List<String>,
                ): Request = request

                override fun toString(): String = "SecretAuth($PLANTED_AUTH, $PLANTED_API_KEY)"
            }
        val customBuilder = Auth.builder().addAuthenticator(secretCustomAuth)
        assertTrue(
            authBuilder.toString().startsWith("Auth.Builder("),
            "Auth.Builder must override toString(): $authBuilder",
        )
        assertTrue(
            customBuilder.toString().contains("custom"),
            "Auth.Builder.toString() must include configured scheme names: $customBuilder",
        )
        val authPipeline = HttpPipeline.builder(transport).install(authPlugin).build()
        return listOf(
            "ApiKeyAuthenticator.header" to apiKeyHeader.toString(),
            "ApiKeyAuthenticator.query" to apiKeyQuery.toString(),
            "ApiKeyAuthenticator.cookie" to apiKeyCookie.toString(),
            "HttpBasicAuthenticator" to basicAuth.toString(),
            "HttpDigestAuthenticator" to digestAuth.toString(),
            "ClientCredentialsGrant" to grant.toString(),
            "ClientCredentialsGrant.Builder" to grantBuilder.toString(),
            "HttpBearerAuthenticator" to bearerAuth.toString(),
            "TokenRequest" to tokenRequest.toString(),
            "Auth" to authPlugin.toString(),
            "Auth.Builder" to authBuilder.toString(),
            "Auth.Builder(custom)" to customBuilder.toString(),
            "AuthPipeline.describe" to authPipeline.describe(),
        )
    }

    private fun sampleLoggingToStrings(): List<Pair<String, String>> {
        val loggingBuilder =
            org.dexpace.sdk.core.http.pipeline.plugins.Logging.builder()
                .level(org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel.HEADERS)
                .allowedQueryParameterNames(setOf(PLANTED_QUERY))
        return listOf(
            "Logging" to loggingBuilder.build().toString(),
            "Logging.Builder" to loggingBuilder.toString(),
        )
    }

    private fun assertNoPlantedSecrets(samples: List<Pair<String, String>>) {
        for ((label, rendered) in samples) {
            for (secret in PLANTED_SECRETS) {
                assertFalse(
                    rendered.contains(secret),
                    "$label leaked planted secret '$secret' in: $rendered",
                )
            }
        }
    }

    private fun capturingSink(capturedEvents: MutableList<Any>): org.dexpace.sdk.core.http.pipeline.events.EventSink =
        object : org.dexpace.sdk.core.http.pipeline.events.EventSink {
            override fun observes(definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<*>): Boolean =
                true

            override fun <T : Any> accept(
                definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<T>,
                payload: T,
                callId: Long,
            ) {
                capturedEvents.add(payload)
            }
        }

    private fun sampleCapturedContext(): org.dexpace.sdk.core.instrumentation.CapturedContext =
        org.dexpace.sdk.core.instrumentation.CapturedContext.capture(
            arrayOf(
                org.dexpace.sdk.core.instrumentation.ContextPropagator {
                    val secret = PLANTED_AUTH
                    org.dexpace.sdk.core.instrumentation.ContextSnapshot {
                        require(secret.isNotEmpty())
                        org.dexpace.sdk.core.instrumentation.noopContextScope
                    }
                },
            ),
            bindCallSpan = false,
        )

    private fun sampleSmallPluginToStrings(): List<Pair<String, String>> {
        val monitor = org.dexpace.sdk.core.http.pipeline.plugins.Monitor.create()
        val secretHandler =
            object : org.dexpace.sdk.core.http.pipeline.plugins.EventHandler<
                org.dexpace.sdk.core.http.pipeline.events.CallStarted,
                > {
                override fun handle(
                    payload: org.dexpace.sdk.core.http.pipeline.events.CallStarted,
                    callId: Long,
                ) = Unit

                override fun toString(): String = "SecretHandler($PLANTED_AUTH, $PLANTED_QUERY)"
            }
        val sub =
            monitor.subscribe(
                org.dexpace.sdk.core.http.pipeline.events.CoreEvents.CALL_STARTED,
                secretHandler,
            )
        val secretKeyGen =
            object : org.dexpace.sdk.core.http.pipeline.plugins.IdempotencyKeyGenerator {
                override fun newKey(): String = PLANTED_API_KEY

                override fun toString(): String = "SecretKeyGen($PLANTED_API_KEY)"
            }
        val idempotencyBuilder =
            org.dexpace.sdk.core.http.pipeline.plugins.Idempotency.builder()
                .keyGenerator(secretKeyGen)
        val userAgentBuilder =
            org.dexpace.sdk.core.http.pipeline.plugins.UserAgent.builder()
                .headerName(HttpHeaderName.of("X-Api-Key"))
                .addToken(PLANTED_API_KEY)
        val secretTracer =
            object : org.dexpace.sdk.core.instrumentation.Tracer {
                override fun startSpan(
                    name: String,
                    attributes: Map<String, Any>,
                ): org.dexpace.sdk.core.instrumentation.Span = org.dexpace.sdk.core.instrumentation.NoopSpan

                override fun toString(): String = "SecretTracer($PLANTED_API_KEY)"
            }
        val tracingBuilder =
            org.dexpace.sdk.core.http.pipeline.plugins.Tracing.builder()
                .tracer(secretTracer)
        assertTrue(
            idempotencyBuilder.toString().startsWith("Idempotency.Builder("),
            "Idempotency.Builder must override toString(): $idempotencyBuilder",
        )
        assertTrue(
            tracingBuilder.toString().startsWith("Tracing.Builder("),
            "Tracing.Builder must override toString(): $tracingBuilder",
        )
        assertTrue(
            userAgentBuilder.toString().startsWith("UserAgent.Builder("),
            "UserAgent.Builder must override toString(): $userAgentBuilder",
        )
        val rateLimitBuilder =
            org.dexpace.sdk.core.http.pipeline.plugins.RateLimit.builder()
                .permits(10, java.time.Duration.ofSeconds(1))
        assertTrue(
            rateLimitBuilder.toString().startsWith("RateLimit.Builder("),
            "RateLimit.Builder must override toString(): $rateLimitBuilder",
        )
        return listOf(
            "Idempotency" to idempotencyBuilder.build().toString(),
            "Idempotency.Builder" to idempotencyBuilder.toString(),
            "Monitor" to monitor.toString(),
            "Subscription" to sub.toString(),
            "DateHeader" to org.dexpace.sdk.core.http.pipeline.plugins.DateHeader.INSTANCE.toString(),
            "Decompression" to org.dexpace.sdk.core.http.pipeline.plugins.Decompression.INSTANCE.toString(),
            "HttpErrorMapping" to org.dexpace.sdk.core.http.pipeline.plugins.HttpErrorMapping.INSTANCE.toString(),
            "RateLimit" to rateLimitBuilder.build().toString(),
            "RateLimit.Builder" to rateLimitBuilder.toString(),
            "RateLimitedException" to
                org.dexpace.sdk.core.http.pipeline.plugins.RateLimitedException("refused").toString(),
            "Tracing" to tracingBuilder.build().toString(),
            "Tracing.Builder" to tracingBuilder.toString(),
            "UserAgent" to userAgentBuilder.build().toString(),
            "UserAgent.Builder" to userAgentBuilder.toString(),
        )
    }

    private fun sampleCoreEventPayloads(
        call: Call,
        req: Request,
    ): List<Pair<String, String>> {
        val redactedUrl = org.dexpace.sdk.core.http.pipeline.events.EventRedactor.redactUrl(call, req.url)
        return listOf(
            "RateLimitWait" to
                org.dexpace.sdk.core.http.pipeline.events.RateLimitWait(
                    callId = 42L,
                    wait = java.time.Duration.ofMillis(50),
                    isRefused = false,
                ).toString(),
            "RetryScheduled" to
                org.dexpace.sdk.core.http.pipeline.events.RetryScheduled(
                    callId = 42L,
                    reason = "status:503",
                    delay = java.time.Duration.ofMillis(100),
                    isServerDirected = false,
                    nextAttempt = 2,
                ).toString(),
            "RedirectFollowed" to
                org.dexpace.sdk.core.http.pipeline.events.RedirectFollowed(
                    callId = 42L,
                    fromUrl = redactedUrl,
                    toUrl = redactedUrl,
                    status = 302,
                    isCrossOrigin = true,
                    removedHeaderNames = setOf("Authorization", "Cookie"),
                ).toString(),
            "AuthChallenged" to
                org.dexpace.sdk.core.http.pipeline.events.AuthChallenged(
                    callId = 42L,
                    scheme = "Bearer",
                    isReplayed = true,
                    reason = "expired",
                ).toString(),
            "CredentialRefreshed" to
                org.dexpace.sdk.core.http.pipeline.events.CredentialRefreshed(
                    callId = 42L,
                    scheme = "Bearer",
                    isProactive = true,
                ).toString(),
            "SecretStripped" to
                org.dexpace.sdk.core.http.pipeline.events.SecretStripped(
                    callId = 42L,
                    headerNames = setOf("Authorization", "X-Api-Key"),
                    queryParameterNames = setOf("api_key"),
                    targetOrigin = redactedUrl,
                ).toString(),
            "CallDeadlineExceeded" to
                org.dexpace.sdk.core.http.pipeline.events.CallDeadlineExceeded(
                    callId = 42L,
                    phase = org.dexpace.sdk.core.http.pipeline.events.CallPhase.TRANSPORT,
                    durationNanos = 1_000L,
                ).toString(),
            "CallCancelled" to
                org.dexpace.sdk.core.http.pipeline.events.CallCancelled(
                    callId = 42L,
                    phase = org.dexpace.sdk.core.http.pipeline.events.CallPhase.WAIT,
                    durationNanos = 500L,
                ).toString(),
        )
    }

    @Test
    fun `all public non-legacy classes in client, http_pipeline, and auth are covered, final, and non-data`() {
        val mainRoot = locateSdkCoreMainKotlin()
        val roots =
            listOf(
                File(mainRoot, "org/dexpace/sdk/core/client"),
                File(mainRoot, "org/dexpace/sdk/core/http/pipeline"),
                File(mainRoot, "org/dexpace/sdk/core/auth"),
            )
        val topLevelClassRegex =
            Regex("""^public\s+(data\s+|open\s+|abstract\s+|sealed\s+)?class\s+([A-Z][A-Za-z0-9_]*)""")
        val packageRegex = Regex("""^package\s+([a-zA-Z0-9_.]+)""")

        val discovered = LinkedHashSet<String>()
        val dataClassViolations = mutableListOf<String>()

        for (dir in roots) {
            assertTrue(dir.isDirectory, "expected source dir to exist: ${dir.absolutePath}")
            dir.walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .forEach { file ->
                    scanFileForPublicClasses(file, packageRegex, topLevelClassRegex, discovered, dataClassViolations)
                }
        }

        assertTrue(
            dataClassViolations.isEmpty(),
            "SD-75 forbids data class for SDK-implemented types: $dataClassViolations",
        )

        val missing = discovered - COVERED_TREE_CLASSES
        assertTrue(
            missing.isEmpty(),
            "Public class(es) missing from RedactedToStringTest.COVERED_TREE_CLASSES: $missing",
        )

        val stale = COVERED_TREE_CLASSES - discovered
        assertTrue(
            stale.isEmpty(),
            "Stale entries in RedactedToStringTest.COVERED_TREE_CLASSES not found in tree: $stale",
        )

        for (fqcn in COVERED_TREE_CLASSES) {
            val clazz = Class.forName(fqcn)
            if (!Throwable::class.java.isAssignableFrom(clazz)) {
                assertTrue(
                    Modifier.isFinal(clazz.modifiers),
                    "SD-75 requires $fqcn to be final",
                )
            }
        }
    }

    private fun scanFileForPublicClasses(
        file: File,
        packageRegex: Regex,
        topLevelClassRegex: Regex,
        discovered: MutableSet<String>,
        dataClassViolations: MutableList<String>,
    ) {
        val lines = file.readLines()
        val pkg =
            lines.firstNotNullOfOrNull { packageRegex.find(it)?.groupValues?.get(1) }
                ?: error("No package declaration in ${file.absolutePath}")
        for (line in lines) {
            val match = topLevelClassRegex.find(line) ?: continue
            val modifier = match.groupValues[1].trim()
            val fqcn = "$pkg.${match.groupValues[2]}"
            if (fqcn !in LEGACY_EXCLUDED_CLASSES) {
                discovered.add(fqcn)
                if (modifier == "data") {
                    dataClassViolations.add(fqcn)
                }
            }
        }
    }

    private fun locateSdkCoreMainKotlin(): File {
        val candidates =
            listOf(
                File("src/main/kotlin"),
                File("sdk-core/src/main/kotlin"),
            )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate sdk-core/src/main/kotlin from working dir ${File(".").absolutePath}")
    }
}
