/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.TestExecutors
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.instrumentation.NoopTracer
import org.dexpace.sdk.core.instrumentation.UrlRedactor
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingTracer
import java.net.URL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Verifies [TracingStage] `server.address`/`server.port` host-safety guards (`#618`) and
 * [Tracing] zero-overhead skip when configured with [NoopTracer] (`#619`).
 *
 * Kept out of `testOnJdk21` because JDK 21's `java.net.URL(protocol, host, port, file)`
 * rejects userinfo embedded in the `host` argument outright.
 */
class TracingServerAddressTest {
    @Test
    fun `host carrying userinfo set via rewrittenUrl omits server address and server port from attempt span`() {
        val tracer = RecordingTracer()
        val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
        val userinfoHostUrl = URL("http", "SECRET@h", 80, "/x")
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(Tracing.create(tracer))
                .build()

        // Pass as the initial request via rewrittenUrl so the URL reaches TracingStage unchanged.
        val req = Request.builder().get().rewrittenUrl(userinfoHostUrl).build()
        pipeline.send(req).close()

        val attemptSpan = tracer.spans.last()
        assertNull(attemptSpan.attributes["server.address"], "userinfo-tainted host must not leak to server.address")
        assertNull(attemptSpan.attributes["server.port"], "userinfo-tainted host must omit server.port")
        assertFalse(
            attemptSpan.attributes.values.any { it.toString().contains("SECRET") },
            "SECRET must not appear in any span attribute: ${attemptSpan.attributes}",
        )
    }

    @Test
    fun `bracket-led host with trailing port omits server address and empty IPv6 brackets redact as malformed`() {
        val emptyIpv6 = URL("http", "[]", 80, "/x")
        assertEquals(UrlRedactor.MALFORMED, UrlRedactor.redact(emptyIpv6))

        // URL("http", "[::1]:80", -1, "/x") passes UrlRedactor.redact with host="[::1]:80" and
        // reaches isSafeServerHost, pinning the host.endsWith(']') check.
        val bracketHostWithPort = URL("http", "[::1]:80", -1, "/x")
        assertFalse(UrlRedactor.redact(bracketHostWithPort) == UrlRedactor.MALFORMED)
        val tracer = RecordingTracer()
        val transport = FakeHttpTransport().respond { req, _ -> TestExecutors.okResponse(req) }
        val pipeline =
            HttpPipeline.builder(transport)
                .remove(Retry.ID)
                .install(Tracing.create(tracer))
                .build()

        pipeline.send(Request.builder().get().rewrittenUrl(bracketHostWithPort).build()).close()

        val attemptSpan = tracer.spans.last()
        assertNull(attemptSpan.attributes["server.address"], "bracket-led host with trailing port must be omitted")
        assertNull(attemptSpan.attributes["server.port"], "bracket-led host with trailing port must omit port")
    }

    @Test
    fun `Tracing with NoopTracer installs neither Tracing slot nor call span`() {
        val pipeline =
            HttpPipeline.builder(FakeHttpTransport())
                .remove(Redirect.ID)
                .remove(Retry.ID)
                .install(Tracing.create(NoopTracer))
                .build()

        assertTrue(pipeline.plan.canUseFastPath, "NoopTracer must leave fast path enabled")
        assertNull(pipeline.plan.callSpanLifecycle, "NoopTracer must not configure a call span lifecycle")
        assertFalse(pipeline.describe().contains("Tracing:"), "NoopTracer must not occupy the Tracing slot")
    }
}
