/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.example

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.dexpace.sdk.core.auth.ApiKeyAuthenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.HttpLogLevel
import org.dexpace.sdk.core.http.pipeline.plugins.Idempotency
import org.dexpace.sdk.core.http.pipeline.plugins.Logging
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.pipeline.plugins.UserAgent
import org.dexpace.sdk.core.http.request.AttributeKey
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.parseWith
import org.dexpace.sdk.core.http.response.throwOnError
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.dexpace.sdk.serde.jackson.JacksonSerde
import org.dexpace.sdk.serde.jackson.jsonHandler
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import java.net.URL
import java.time.Duration

/*
 * End-to-end usage sample for the dexpace SDK.
 *
 * Wires the toolkit together over an embedded HTTPS MockWebServer so `./gradlew :sdk-example:run`
 * executes deterministically with zero external network access:
 *
 *   - OkioIoProvider installed into the Io seam,
 *   - OkHttpTransport as the terminal HttpTransport,
 *   - HttpPipeline.builder(transport) with default Redirect and Retry plus Auth (API key),
 *     Idempotency, UserAgent, Logging, Monitor, and an inline request hook reading an AttributeKey,
 *   - a derived pipeline created via pipeline.newBuilder() with overridden defaults and Retry removed,
 *   - per-call RequestOptions (timeout, attemptTimeout, operationName, Logging.LEVEL, AttributeKey),
 *   - and JacksonSerde for typed JSON request/response bodies.
 */

/** Header where the sample's [ApiKeyAuthenticator] stamps the API key. */
public val API_KEY_HEADER: HttpHeaderName = HttpHeaderName.of("X-API-Key")

/** Header stamped from the per-call [REQUEST_TAG] attribute by the pipeline's call hook. */
public val REQUEST_TAG_HEADER: HttpHeaderName = HttpHeaderName.of("X-Example-Tag")

/** Typed per-call attribute carried via [RequestOptions.Builder.attribute]. */
public val REQUEST_TAG: AttributeKey<String> =
    AttributeKey.of("com.example.requestTag", String::class.java)

private val DEFAULT_CALL_TIMEOUT: Duration = Duration.ofSeconds(10)
private val DEFAULT_ATTEMPT_TIMEOUT: Duration = Duration.ofSeconds(5)
private val CREATE_USER_CALL_TIMEOUT: Duration = Duration.ofSeconds(5)
private val CREATE_USER_ATTEMPT_TIMEOUT: Duration = Duration.ofSeconds(2)

/** A typed request payload, serialized to JSON by [JacksonSerde]. */
public data class CreateUserRequest(
    val name: String,
    val email: String,
)

/** A typed response payload, deserialized from JSON by [JacksonSerde]. */
public data class User(
    val id: Long,
    val name: String,
    val email: String,
)

/**
 * Installs the Okio-backed [Io] provider. Install is idempotent for the same provider, so calling
 * this from both [main] and the smoke test is safe.
 */
public fun installIoProvider() {
    Io.installProvider(OkioIoProvider)
}

/**
 * Generates a self-signed certificate for `localhost` and starts an HTTPS [MockWebServer] serving it.
 * The matching client trust material is returned alongside so the caller can build a transport
 * that trusts this exact certificate — see [TlsServer.createTrustedTransport].
 */
public fun newTlsServer(): TlsServer {
    val certificate =
        HeldCertificate.Builder()
            .addSubjectAlternativeName("localhost")
            .build()
    val serverCertificates =
        HandshakeCertificates.Builder()
            .heldCertificate(certificate)
            .build()
    val clientCertificates =
        HandshakeCertificates.Builder()
            .addTrustedCertificate(certificate.certificate)
            .build()

    val server = MockWebServer()
    server.useHttps(serverCertificates.sslSocketFactory())
    return TlsServer(server, clientCertificates)
}

/** An embedded HTTPS [MockWebServer] paired with the client trust material that accepts it. */
public class TlsServer internal constructor(
    public val server: MockWebServer,
    private val clientCertificates: HandshakeCertificates,
) {
    /**
     * Builds an [OkHttpTransport] over a BYO [OkHttpClient] that trusts this server's self-signed
     * certificate.
     */
    public fun createTrustedTransport(): OkHttpTransport {
        val client =
            OkHttpClient.Builder()
                // Demo only: trusts a single self-signed certificate so the sample needs no
                // network. Production callers should rely on the default system trust store.
                .sslSocketFactory(
                    clientCertificates.sslSocketFactory(),
                    clientCertificates.trustManager,
                )
                .build()
        return OkHttpTransport.create(client)
    }
}

/**
 * Builds an [HttpPipeline] over [transport].
 *
 * [HttpPipeline.builder] installs [org.dexpace.sdk.core.http.pipeline.plugins.Redirect] and
 * [Retry] by default; this function adds [Auth] (API key), [Idempotency], [UserAgent], [Logging],
 * an optional [Monitor], default timeouts, and a `CALL` hook reading [REQUEST_TAG].
 */
@JvmOverloads
public fun buildPipeline(
    transport: HttpTransport,
    monitor: Monitor? = null,
): HttpPipeline {
    val auth =
        Auth.builder()
            .addAuthenticator(ApiKeyAuthenticator.header("apiKey", API_KEY_HEADER, "example-api-key"))
            .defaultSecurity(SecurityRequirement.of("apiKey"))
            .build()
    val defaults =
        RequestOptions.builder()
            .timeout(DEFAULT_CALL_TIMEOUT)
            .attemptTimeout(DEFAULT_ATTEMPT_TIMEOUT)
            .build()
    val builder =
        HttpPipeline.builder(transport)
            .defaults(defaults)
            .install(auth)
            .install(Idempotency.builder().build())
            .install(UserAgent.builder().addToken("dexpace-example/1.0").build())
            .install(Logging.builder().level(HttpLogLevel.HEADERS).build())
            .onRequest(Position.CALL) { request, call ->
                val tag = call.options.attribute(REQUEST_TAG)
                if (tag != null) {
                    request.newBuilder().setHeader(REQUEST_TAG_HEADER, tag).build()
                } else {
                    request
                }
            }
    if (monitor != null) {
        builder.install(monitor)
    }
    return builder.build()
}

/**
 * Derives a quieter pipeline from [base] using [HttpPipeline.newBuilder]: removes [Retry] and
 * overrides defaults to suppress logging and label calls as `"healthCheck"`.
 *
 * The derived pipeline shares [base]'s transport and plugin instances (including any [Monitor])
 * without mutating [base].
 */
public fun deriveHealthCheckPipeline(base: HttpPipeline): HttpPipeline =
    base.newBuilder()
        .remove(Retry.ID)
        .defaults(
            RequestOptions.builder()
                .operationName("healthCheck")
                .attribute(Logging.LEVEL, HttpLogLevel.NONE)
                .build(),
        )
        .build()

/**
 * Serializes [request] to JSON, POSTs it through [pipeline] to [endpoint] with per-call [options],
 * and deserializes the JSON response into a typed [User].
 */
@JvmOverloads
public fun createUser(
    pipeline: HttpPipeline,
    serde: JacksonSerde,
    endpoint: URL,
    request: CreateUserRequest,
    options: RequestOptions =
        RequestOptions.builder()
            .timeout(CREATE_USER_CALL_TIMEOUT)
            .attemptTimeout(CREATE_USER_ATTEMPT_TIMEOUT)
            .operationName("createUser")
            .attribute(Logging.LEVEL, HttpLogLevel.BODY_AND_HEADERS)
            .attribute(REQUEST_TAG, "onboarding")
            .build(),
): User =
    pipeline
        .send(
            Request.builder()
                .url(endpoint)
                .post(RequestBody.create(request, serde))
                .addHeader(HttpHeaderName.ACCEPT, CommonMediaTypes.APPLICATION_JSON)
                .build(),
            options,
        )
        .use { response ->
            response.throwOnError()
            response.parseWith(jsonHandler(serde, User::class.java)).value()
        }

/** Issues a GET health probe through [pipeline] and returns its HTTP [Status]. */
public fun checkHealth(
    pipeline: HttpPipeline,
    endpoint: URL,
): Status =
    pipeline
        .send(Request.get(endpoint.toExternalForm()))
        .use { response ->
            response.throwOnError()
            response.status
        }

private fun enqueueSampleResponses(server: MockWebServer) {
    server.enqueue(
        MockResponse.Builder()
            .code(Status.CREATED.code)
            .addHeader(
                HttpHeaderName.CONTENT_TYPE.toString(),
                CommonMediaTypes.APPLICATION_JSON.toString(),
            )
            .body("""{"id":1,"name":"Ada Lovelace","email":"ada@example.org"}""")
            .build(),
    )
    server.enqueue(
        MockResponse.Builder()
            .code(Status.OK.code)
            .body("ok")
            .build(),
    )
}

/**
 * Runs the sample against an embedded HTTPS [MockWebServer] and prints both round-trips plus the
 * events observed via [Monitor].
 */
public fun main() {
    installIoProvider()
    val serde = JacksonSerde.withDefaults()
    val monitor = Monitor.create()
    val observed = mutableListOf<String>()
    val subscription =
        monitor.subscribe(CoreEvents.CALL_FINISHED) { event, _ ->
            observed.add("${event.operationName ?: "unnamed"} -> ${event.status}")
        }

    val tls = newTlsServer()
    subscription.use {
        tls.server.use { server ->
            enqueueSampleResponses(server)
            server.start()

            tls.createTrustedTransport().use { transport ->
                val pipeline = buildPipeline(transport, monitor)
                val quietPipeline = deriveHealthCheckPipeline(pipeline)
                val usersEndpoint = server.url("/v1/users").toUrl()
                val healthEndpoint = server.url("/health").toUrl()
                val payload = CreateUserRequest(name = "Ada Lovelace", email = "ada@example.org")

                val user = createUser(pipeline, serde, usersEndpoint, payload)
                println("POST $usersEndpoint -> Created user #${user.id} (${user.name}).")

                val health = checkHealth(quietPipeline, healthEndpoint)
                println("GET $healthEndpoint -> ${health.code} ${health.name.orEmpty()}.")
                println("Observed calls: ${observed.joinToString(", ")}")
            }
        }
    }
}
