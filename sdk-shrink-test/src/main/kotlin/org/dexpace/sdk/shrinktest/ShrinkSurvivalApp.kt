/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.shrinktest

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.dexpace.sdk.core.auth.Authenticator
import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.CommonMediaTypes
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.events.CoreEvents
import org.dexpace.sdk.core.http.pipeline.plugins.Auth
import org.dexpace.sdk.core.http.pipeline.plugins.Monitor
import org.dexpace.sdk.core.http.request.AttributeKey
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.serde.JsonField
import org.dexpace.sdk.core.serde.JsonValue
import org.dexpace.sdk.core.serde.OpenEnum
import org.dexpace.sdk.core.serde.Tristate
import org.dexpace.sdk.core.serde.TypeRef
import org.dexpace.sdk.core.serde.decode
import org.dexpace.sdk.core.serde.encodeToBytes
import org.dexpace.sdk.core.serde.typeRef
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.dexpace.sdk.serde.jackson.JacksonSerde
import org.dexpace.sdk.transport.jdkhttp.JdkHttpTransport
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.net.http.HttpClient as JdkHttpClient

/**
 * Representative SDK consumer shrunk by R8 using only the shipped `META-INF/proguard` rules.
 * Drives both [OkHttpTransport] and [JdkHttpTransport] through [HttpPipeline] with a third-party
 * [HttpPlugin] (hook + interceptor), a custom [Authenticator], [Monitor], `send`, `sendAsync`,
 * `describe()`, default [HttpTransport.isNonBlocking], and [JacksonSerde] round-trips, printing
 * [SUCCESS_SENTINEL] on a clean run.
 */
public object ShrinkSurvivalApp {
    /** Printed verbatim to stdout once every exercise below has passed. */
    public const val SUCCESS_SENTINEL: String = "SHRINK-SURVIVAL-OK"

    private const val TOTAL_EXCHANGES: Int = 4
    private const val ASYNC_TIMEOUT_SECONDS: Long = 10L
    private const val CALL_TIMEOUT_SECONDS: Long = 10L
    private const val ATTEMPT_TIMEOUT_SECONDS: Long = 5L
    private const val SECRET_TOKEN: String = "shrink-secret-token"
    private val TOKEN_HEADER: HttpHeaderName = HttpHeaderName.of("X-Shrink-Token")

    private data class TransportCase(
        val label: String,
        val expectedMode: String,
    )

    @JvmStatic
    public fun main(args: Array<String>) {
        // Explicit install: exercise the opt-in OkioIoProvider under shrinking in place of the built-in provider.
        Io.installProvider(OkioIoProvider)

        exerciseTransportRoundTrips()
        exerciseDefaultIsNonBlocking()
        exerciseSerdeRoundTrip()
        exerciseOpenEnumRoundTrip()
        exerciseJsonFieldRoundTrip()

        println(SUCCESS_SENTINEL)
    }

    private fun exerciseDefaultIsNonBlocking() {
        val blockingCustom = HttpTransport { _, _ -> throw UnsupportedOperationException("not executed") }
        val asyncCustom =
            object : HttpTransport {
                override fun execute(
                    request: Request,
                    call: Call,
                ): Response = throw UnsupportedOperationException("not executed")

                override fun executeAsync(
                    request: Request,
                    call: Call,
                ): CompletionStage<Response> =
                    CompletableFuture.failedFuture(UnsupportedOperationException("not executed"))
            }

        check(!blockingCustom.isNonBlocking()) {
            "default HttpTransport.isNonBlocking() must return false for a blocking SAM lambda"
        }
        check(asyncCustom.isNonBlocking()) {
            "default HttpTransport.isNonBlocking() must return true when executeAsync is overridden"
        }
        val blockingDesc = HttpPipeline.builder(blockingCustom).build().describe()
        check(blockingDesc.contains("(blocking)")) {
            "describe() must report custom blocking transport as blocking: $blockingDesc"
        }
        val asyncDesc = HttpPipeline.builder(asyncCustom).build().describe()
        check(asyncDesc.contains("(non-blocking)")) {
            "describe() must report custom async transport as non-blocking: $asyncDesc"
        }
    }

    private fun exerciseTransportRoundTrips() {
        val (serverCerts, clientCerts) = localhostCerts()
        val executor = Executors.newSingleThreadExecutor()
        val okClient =
            OkHttpClient.Builder()
                .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                .build()
        val jdkClient =
            JdkHttpClient.newBuilder()
                .followRedirects(JdkHttpClient.Redirect.NEVER)
                .sslContext(clientCerts.sslContext())
                .build()

        try {
            MockWebServer().use { server ->
                server.useHttps(serverCerts.sslSocketFactory())
                repeat(TOTAL_EXCHANGES) {
                    server.enqueue(
                        MockResponse.Builder()
                            .code(Status.OK.code)
                            .addHeader("Content-Type", "application/json")
                            .body("""{"echo":"pong"}""")
                            .build(),
                    )
                }
                server.start()
                val baseUrl = server.url("/echo").toString()

                OkHttpTransport.create(okClient).use {
                    exercisePipeline(TransportCase("okhttp", "blocking"), it, server, baseUrl, executor)
                }
                JdkHttpTransport.create(jdkClient).use {
                    exercisePipeline(TransportCase("jdkhttp", "non-blocking"), it, server, baseUrl, executor)
                }
            }
        } finally {
            okClient.dispatcher.executorService.shutdown()
            okClient.connectionPool.evictAll()
            executor.shutdownNow()
        }
    }

    private fun exercisePipeline(
        case: TransportCase,
        transport: HttpTransport,
        server: MockWebServer,
        baseUrl: String,
        executor: ExecutorService,
    ) {
        val monitor = Monitor.create()
        val observed = CopyOnWriteArrayList<String>()
        val subscription =
            monitor.subscribe(CoreEvents.CALL_FINISHED) { event, _ ->
                observed.add("${event.operationName}:${event.status}")
            }
        val auth =
            Auth.builder()
                .addAuthenticator(SampleAuthenticator("sampleToken", TOKEN_HEADER, SECRET_TOKEN))
                .defaultSecurity(SecurityRequirement.of("sampleToken"))
                .build()
        val pipeline =
            HttpPipeline.builder(transport)
                .install(SampleThirdPartyPlugin())
                .install(auth)
                .install(monitor)
                .build()

        verifyDescription(pipeline.describe(), transport, case.expectedMode)

        subscription.use {
            val syncOp = "${case.label}-sync"
            pipeline.send(buildEchoRequest(baseUrl), buildCallOptions(syncOp)).use { response ->
                val body = response.body.source().readUtf8()
                verifyResponse(syncOp, response.status.code, response.headers, body)
            }
            verifyRecordedRequest(syncOp, server)

            val asyncOp = "${case.label}-async"
            val asyncResponse =
                pipeline.sendAsync(buildEchoRequest(baseUrl), buildCallOptions(asyncOp), executor)
                    .get(ASYNC_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            asyncResponse.use { response ->
                val body = response.body.source().readUtf8()
                verifyResponse(asyncOp, response.status.code, response.headers, body)
            }
            verifyRecordedRequest(asyncOp, server)
        }

        val expectedEvents = listOf("${case.label}-sync:200", "${case.label}-async:200")
        check(observed == expectedEvents) { "unexpected Monitor events for ${case.label}: $observed" }
    }

    private fun verifyDescription(
        description: String,
        transport: HttpTransport,
        expectedMode: String,
    ) {
        val expectedTransport = "${transport.javaClass.simpleName} ($expectedMode)"
        check(description.contains(SampleThirdPartyPlugin.ID)) { "describe() missing plugin id: $description" }
        check(description.contains(Auth.ID)) { "describe() missing Auth id: $description" }
        check(description.contains(Monitor.ID)) { "describe() missing Monitor id: $description" }
        check(description.contains(expectedTransport)) {
            "describe() missing '$expectedTransport': $description"
        }
    }

    private fun buildEchoRequest(baseUrl: String): Request =
        Request.builder()
            .method(Method.POST)
            .url(baseUrl)
            .addHeader("Accept", "application/json")
            .body(RequestBody.create("""{"ping":"ping"}""", CommonMediaTypes.APPLICATION_JSON))
            .build()

    private fun buildCallOptions(operation: String): RequestOptions =
        RequestOptions.builder()
            .timeout(Duration.ofSeconds(CALL_TIMEOUT_SECONDS))
            .attemptTimeout(Duration.ofSeconds(ATTEMPT_TIMEOUT_SECONDS))
            .operationName(operation)
            .attribute(SampleThirdPartyPlugin.REQUEST_TAG, operation)
            .build()

    private fun verifyResponse(
        label: String,
        status: Int,
        headers: org.dexpace.sdk.core.http.common.Headers,
        payload: String?,
    ) {
        check(status == Status.OK.code) { "unexpected status for $label: $status" }
        check(payload.orEmpty().contains("pong")) { "unexpected body for $label: $payload" }
        val responseMarker = headers.get(SampleThirdPartyPlugin.RESPONSE_HEADER)
        check(responseMarker == "seen") { "missing plugin response header for $label: $responseMarker" }
    }

    private fun verifyRecordedRequest(
        label: String,
        server: MockWebServer,
    ) {
        val recorded = server.takeRequest()
        check(recorded.headers[SampleThirdPartyPlugin.PLUGIN_HEADER.toString()] == "active") {
            "missing plugin request header for $label"
        }
        check(recorded.headers[SampleThirdPartyPlugin.INTERCEPT_HEADER.toString()] == "wrapped") {
            "missing interceptor chain marker header for $label"
        }
        check(recorded.headers[SampleThirdPartyPlugin.TAG_HEADER.toString()] == label) {
            "missing tag header for $label"
        }
        check(recorded.headers[TOKEN_HEADER.toString()] == SECRET_TOKEN) {
            "missing authenticator token header for $label"
        }
    }

    private fun localhostCerts(): Pair<HandshakeCertificates, HandshakeCertificates> {
        val held =
            HeldCertificate.Builder()
                .addSubjectAlternativeName("localhost")
                .addSubjectAlternativeName("127.0.0.1")
                .build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(held).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(held.certificate).build()
        return serverCerts to clientCerts
    }

    private fun exerciseSerdeRoundTrip() {
        val serde = JacksonSerde.withDefaults()
        val original =
            ConsumerModel(
                name = "widget",
                replacement = Tristate.present("gadget"),
                cleared = Tristate.nullValue(),
                untouched = Tristate.absent(),
            )
        val modelType = TypeRef.of(ConsumerModel::class.java)
        val json = serde.encodeToBytes(original, modelType)
        val restored = serde.decode(json, modelType)

        check(restored.name == "widget") { "name did not survive serde round-trip: ${restored.name}" }
        val replacement = restored.replacement
        check(replacement is Tristate.Present && replacement.value == "gadget") {
            "present Tristate did not survive serde round-trip: $replacement"
        }
        check(restored.cleared is Tristate.Null) {
            "null Tristate did not survive serde round-trip: ${restored.cleared}"
        }
        check(restored.untouched is Tristate.Absent) {
            "absent Tristate did not survive serde round-trip: ${restored.untouched}"
        }

        // Captured anonymous TypeRef subclass exercises the shipped TypeRef + Signature keep rules under R8.
        val capturedListType = typeRef<List<ConsumerAccount>>()
        val accounts =
            listOf(ConsumerAccount(tier = ConsumerTier.GOLD), ConsumerAccount(tier = ConsumerTier.of("platinum")))
        val listBytes = serde.encodeToBytes(accounts, capturedListType)
        val restoredAccounts = serde.decode(listBytes, capturedListType)
        check(restoredAccounts == accounts) {
            "captured TypeRef<List<ConsumerAccount>> did not survive R8 shrinking: $restoredAccounts"
        }
    }

    private fun exerciseOpenEnumRoundTrip() {
        val serde = JacksonSerde.withDefaults()
        val accountType = TypeRef.of(ConsumerAccount::class.java)
        val jsonBytes = serde.encodeToBytes(ConsumerAccount(tier = ConsumerTier.GOLD), accountType)
        val json = jsonBytes.decodeToString()
        check(json == """{"tier":"gold"}""") { "open enum did not encode as its raw string: $json" }

        val known = serde.decode(jsonBytes, accountType).tier
        check(known == ConsumerTier.GOLD && known.known() == ConsumerTier.Known.GOLD) {
            "known open-enum value did not survive serde round-trip: $known"
        }

        val unknownJson = """{"tier":"platinum"}"""
        val unknown = serde.decode(unknownJson.toByteArray(), accountType)
        check(unknown.tier.isUnknown && unknown.tier.value() == ConsumerTier.Value.UNKNOWN) {
            "unknown open-enum value was not classified as unknown: ${unknown.tier}"
        }
        val reencoded = serde.encodeToBytes(unknown, accountType).decodeToString()
        check(reencoded == unknownJson) { "unknown open-enum value did not re-encode verbatim: $reencoded" }
    }

    private fun exerciseJsonFieldRoundTrip() {
        val serde = JacksonSerde.withDefaults()
        val modelType = TypeRef.of(ForwardCompatibleModel::class.java)
        val json = """{"id":9007199254740993,"label":{"unexpected":1.000000000000000001},"extra":{"price":1e400}}"""
        val restored = serde.decode(json.toByteArray(), modelType)

        check(restored.id == JsonField.known(9007199254740993L)) { "Known JsonField did not survive: ${restored.id}" }
        check(restored.label.isRaw) { "Raw JsonField did not survive: ${restored.label}" }
        check(restored.note.isAbsent) { "Absent JsonField did not survive: ${restored.note}" }
        check(restored.extra["price"] == JsonValue.JsonNumber.of("1e400")) {
            "JsonValue member did not survive: ${restored.extra}"
        }
        val reEmitted = serde.encodeToBytes(restored, modelType).decodeToString()
        check(reEmitted == json) { "JsonField model did not re-emit verbatim: $reEmitted" }
    }
}

/** Sample third-party [HttpPlugin] exercising hooks, an interceptor, metadata, and attributes under R8. */
public class SampleThirdPartyPlugin : HttpPlugin {
    override val id: String = ID
    override val version: String = "1.0.0"
    override val requiredPlugins: Set<String> = emptySet()
    override val minSdkVersion: String = "0.0.1-alpha.0"

    override fun install(builder: HttpPipeline.Builder) {
        builder.intercept(Position.CALL) { request, chain ->
            chain.with(CHAIN_MARKER, "wrapped").proceed(request)
        }
        builder.intercept(Position.ATTEMPT) { request, chain ->
            val marker = chain.attribute(CHAIN_MARKER)
            val outgoing =
                if (marker != null) {
                    request.newBuilder().setHeader(INTERCEPT_HEADER, marker).build()
                } else {
                    request
                }
            chain.proceed(outgoing)
        }
        builder.onRequest(Position.ATTEMPT) { request, call ->
            val reqBuilder = request.newBuilder().setHeader(PLUGIN_HEADER, "active")
            val tag = call.options.attribute(REQUEST_TAG)
            if (tag != null) {
                reqBuilder.setHeader(TAG_HEADER, tag)
            }
            reqBuilder.build()
        }
        builder.onResponse(Position.ATTEMPT) { response, _ ->
            response.newBuilder().setHeader(RESPONSE_HEADER.toString(), "seen").build()
        }
    }

    public companion object {
        /** Plugin id for [SampleThirdPartyPlugin]. */
        public const val ID: String = "com.example.shrinktest.sample"

        /** Header written by the plugin's `ATTEMPT` request hook. */
        @JvmField
        public val PLUGIN_HEADER: HttpHeaderName = HttpHeaderName.of("X-Shrink-Plugin")

        /** Header written by the plugin's `ATTEMPT` interceptor from the derived `CALL` chain attribute. */
        @JvmField
        public val INTERCEPT_HEADER: HttpHeaderName = HttpHeaderName.of("X-Shrink-Intercept")

        /** Header written from [REQUEST_TAG] when present on call options. */
        @JvmField
        public val TAG_HEADER: HttpHeaderName = HttpHeaderName.of("X-Shrink-Tag")

        /** Header written by the plugin's `ATTEMPT` response hook. */
        @JvmField
        public val RESPONSE_HEADER: HttpHeaderName = HttpHeaderName.of("X-Shrink-Response")

        /** Typed call-options attribute stamped onto [TAG_HEADER]. */
        @JvmField
        public val REQUEST_TAG: AttributeKey<String> =
            AttributeKey.of("com.example.shrinktest.requestTag", String::class.java)

        private val CHAIN_MARKER: AttributeKey<String> =
            AttributeKey.of("com.example.shrinktest.chainMarker", String::class.java)
    }
}

/** Sample custom [Authenticator] declaring a secret header and never printing its token in [toString]. */
public class SampleAuthenticator(
    override val scheme: String,
    private val headerName: HttpHeaderName,
    private val token: String,
) : Authenticator {
    override val secretHeaders: Set<HttpHeaderName> = setOf(headerName)

    override fun authenticate(
        request: Request,
        call: Call,
        scopes: List<String>,
    ): Request = request.newBuilder().setHeader(headerName, token).build()

    override fun toString(): String = "SampleAuthenticator(scheme=$scheme, header=$headerName)"
}

/** Stand-in for an application model carrying [Tristate] fields. */
public data class ConsumerModel(
    val name: String,
    val replacement: Tristate<String> = Tristate.absent(),
    val cleared: Tristate<String> = Tristate.absent(),
    val untouched: Tristate<String> = Tristate.absent(),
)

/** Stand-in for an application model carrying a forward-compatible enum. */
public data class ConsumerAccount(
    val tier: ConsumerTier,
)

/** A consumer-declared [OpenEnum], shaped the way generated code declares one. */
public class ConsumerTier private constructor(
    rawValue: String,
) : OpenEnum<ConsumerTier.Known, ConsumerTier.Value>(rawValue, DESCRIPTOR) {
    /** The tiers this build understands, with their wire spellings. */
    public enum class Known(public val wireValue: String) {
        GOLD("gold"),
        SILVER("silver"),
    }

    /** [Known] plus the unknown sentinel. */
    public enum class Value {
        GOLD,
        SILVER,
        UNKNOWN,
    }

    public companion object {
        private val DESCRIPTOR = Descriptor(Known.entries, Value.entries, Value.UNKNOWN) { it.wireValue }

        /** The `gold` tier. */
        @JvmField
        public val GOLD: ConsumerTier = ConsumerTier("gold")

        /** Decode factory the SDK's open-enum module invokes reflectively. */
        @JvmStatic
        public fun of(value: String): ConsumerTier = ConsumerTier(value)
    }
}

/** Stand-in for a forward-compatible generated model carrying [JsonField] and [JsonValue]. */
public data class ForwardCompatibleModel(
    val id: JsonField<Long> = JsonField.absent(),
    val label: JsonField<String> = JsonField.absent(),
    val note: JsonField<String> = JsonField.absent(),
    val extra: Map<String, JsonValue> = emptyMap(),
)
