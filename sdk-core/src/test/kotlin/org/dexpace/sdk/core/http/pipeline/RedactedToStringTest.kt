/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.auth.SecurityRequirement
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.AttributeKey
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.PeekedResponse
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.http.response.peek
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import java.io.File
import java.lang.reflect.Modifier
import java.net.InetSocketAddress
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Verifies SD-75: SDK-implemented types are final, never `data class`es, and their `toString()`
 * prints no header value, no query value, and no unredacted URL (including two-`@` userinfo).
 *
 * Also checks the `sdk-core/src/main` source tree under `client`, `http.pipeline` (excluding
 * `legacy`), and `auth` so every new public class added by the redesign is listed and tested here.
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
         * Pre-redesign classes in `client` and `auth` that predate the pipeline-plugins PR
         * (retired in S9 or already outside the redesign's new-class set).
         */
        private val LEGACY_EXCLUDED_CLASSES: Set<String> =
            setOf(
                "org.dexpace.sdk.core.auth.AuthChallengeParser",
                "org.dexpace.sdk.core.auth.AuthDescriptor",
                "org.dexpace.sdk.core.auth.AuthDescriptorResolver",
                "org.dexpace.sdk.core.auth.AuthRequirement",
                "org.dexpace.sdk.core.auth.AuthResolution",
                "org.dexpace.sdk.core.auth.AuthResolutionException",
                "org.dexpace.sdk.core.auth.AuthenticateChallenge",
                "org.dexpace.sdk.core.auth.AuthorizationHeader",
                "org.dexpace.sdk.core.auth.BasicChallengeHandler",
                "org.dexpace.sdk.core.auth.BearerToken",
                "org.dexpace.sdk.core.auth.BearerTokenProvider",
                "org.dexpace.sdk.core.auth.CompositeChallengeHandler",
                "org.dexpace.sdk.core.auth.DigestChallengeHandler",
                "org.dexpace.sdk.core.auth.KeyCredential",
                "org.dexpace.sdk.core.auth.NamedKeyCredential",
                "org.dexpace.sdk.core.client.ProxyOptions",
            )

        /**
         * Public non-exception classes added by the redesign under `client`, `http.pipeline*`,
         * and `auth` (one line per class for clean parallel-branch merges — SD-75 / plan §3).
         */
        private val COVERED_TREE_CLASSES: Set<String> =
            setOf(
                "org.dexpace.sdk.core.auth.SecurityRequirement",
                "org.dexpace.sdk.core.client.Call",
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
                "org.dexpace.sdk.core.http.pipeline.events.DeadlineExceeded",
                "org.dexpace.sdk.core.http.pipeline.events.EventDefinition",
                "org.dexpace.sdk.core.http.pipeline.events.RedirectFollowed",
                "org.dexpace.sdk.core.http.pipeline.events.RetryScheduled",
                "org.dexpace.sdk.core.http.pipeline.events.SecretStripped",
            )
    }

    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private fun okResponse(
        req: Request,
        bodyText: String = "ok",
    ): Response =
        Response.builder()
            .request(req)
            .status(Status.OK)
            .protocol(Protocol.HTTP_1_1)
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
                .tag("rawReq", req)
                .trustAnchor(req.url)
                .build()

        val capturedEvents = mutableListOf<Any>()
        val allEventsSink =
            object : org.dexpace.sdk.core.http.pipeline.events.EventSink {
                override fun observes(
                    definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<*>,
                ): Boolean = true

                override fun <T : Any> accept(
                    definition: org.dexpace.sdk.core.http.pipeline.events.EventDefinition<T>,
                    payload: T,
                    callId: Long,
                ) {
                    capturedEvents.add(payload)
                }
            }
        val transport = FakeHttpTransport().respond { r, _ -> okResponse(r, "body-bytes") }
        val builder =
            HttpPipeline.builder(transport)
                .trustOrigin("https://u:$PLANTED_USERINFO_PASS@partner.example/v1?api_key=$PLANTED_QUERY")
                .secretHeader(HttpHeaderName.fromString("X-Api-Key"))
                .secretQueryParameter("api_key")
                .eventSink(allEventsSink)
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
        val chain = Chain(call, ChainInvocation(Thread.currentThread()), null) { r, _ -> okResponse(r) }
        val order = Order.before("com.example.a").andAfter("com.example.b")
        val security = SecurityRequirement.of("apiKey", "items:read")
        val proxy =
            ProxyOptions.builder()
                .type(ProxyOptions.Type.HTTP)
                .address(InetSocketAddress.createUnresolved("proxy.example", 8080))
                .username(PLANTED_USERINFO_USER)
                .password(PLANTED_USERINFO_PASS)
                .build()
        val response: Response = okResponse(req, "hello-world")
        val peeked: PeekedResponse = response.peek(16)

        try {
            val samples =
                mutableListOf(
                    "Call" to call.toString(),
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
            for (event in capturedEvents) {
                samples.add(event.javaClass.simpleName to event.toString())
            }
            for ((label, rendered) in samples) {
                for (secret in PLANTED_SECRETS) {
                    assertFalse(
                        rendered.contains(secret),
                        "$label leaked planted secret '$secret' in: $rendered",
                    )
                }
            }
        } finally {
            peeked.response.close()
        }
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
                .filter { !it.path.contains("${File.separator}legacy${File.separator}") }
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
            assertTrue(
                Modifier.isFinal(clazz.modifiers),
                "SD-75 requires $fqcn to be final",
            )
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
