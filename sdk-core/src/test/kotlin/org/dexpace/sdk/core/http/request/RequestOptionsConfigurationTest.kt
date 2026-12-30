/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.config.Configuration
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.ManualClock
import java.net.URL
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class RequestOptionsConfigurationTest {
    private fun hermeticConfig(
        env: Map<String, String> = emptyMap(),
        props: Map<String, String> = emptyMap(),
    ): Configuration =
        Configuration.builder()
            .environmentSource { env[it] }
            .propertySource { props[it] }
            .build()

    @Test
    fun `timeoutFrom, attemptTimeoutFrom, and maxRetriesFrom resolve caller-named keys`() {
        val cfg =
            hermeticConfig(
                env =
                    mapOf(
                        "ACME_TIMEOUT" to "15s",
                        "ACME_ATTEMPT_TIMEOUT" to "PT2S",
                        "ACME_MAX_RETRIES" to "4",
                    ),
            )

        val options =
            RequestOptions.builder()
                .timeoutFrom(cfg, "ACME_TIMEOUT")
                .attemptTimeoutFrom(cfg, "ACME_ATTEMPT_TIMEOUT")
                .maxRetriesFrom(cfg, "ACME_MAX_RETRIES")
                .build()

        assertEquals(Duration.ofSeconds(15), options.timeout)
        assertEquals(Duration.ofSeconds(2), options.attemptTimeout)
        assertEquals(4, options.maxRetries)
    }

    @Test
    fun `configuration lookup respects override, env, and normalized system-property layering`() {
        val cfg =
            Configuration.builder()
                .put("ACME_TIMEOUT", "3s")
                .environmentSource { name -> if (name == "ACME_ATTEMPT_TIMEOUT") "500ms" else null }
                .propertySource { name -> if (name == "acme.max.retries") "2" else null }
                .build()

        val options =
            RequestOptions.builder()
                .timeoutFrom(cfg, "ACME_TIMEOUT")
                .attemptTimeoutFrom(cfg, "ACME_ATTEMPT_TIMEOUT")
                .maxRetriesFrom(cfg, "ACME_MAX_RETRIES")
                .build()

        assertEquals(Duration.ofSeconds(3), options.timeout)
        assertEquals(Duration.ofMillis(500), options.attemptTimeout)
        assertEquals(2, options.maxRetries)
    }

    @Test
    fun `unusable timeout values leave the field unchanged and never throw`() {
        val badValues =
            listOf<String?>(null, "", "abc", "-5s", "0", "0s", "PT0S", "PT-1S", "200000d", "200000000000000d")
        for (raw in badValues) {
            val env = if (raw == null) emptyMap() else mapOf("K" to raw)
            val cfg = hermeticConfig(env = env)

            val unset =
                RequestOptions.builder()
                    .timeoutFrom(cfg, "K")
                    .attemptTimeoutFrom(cfg, "K")
                    .build()
            assertNull(unset.timeout, "bad timeout '$raw' should remain unset")
            assertNull(unset.attemptTimeout, "bad attemptTimeout '$raw' should remain unset")

            val preset =
                RequestOptions.builder()
                    .timeout(Duration.ofSeconds(9))
                    .attemptTimeout(Duration.ofSeconds(4))
                    .timeoutFrom(cfg, "K")
                    .attemptTimeoutFrom(cfg, "K")
                    .build()
            assertEquals(Duration.ofSeconds(9), preset.timeout, "bad timeout '$raw' should keep preset")
            assertEquals(Duration.ofSeconds(4), preset.attemptTimeout, "bad attemptTimeout '$raw' should keep preset")
        }
    }

    @Test
    fun `duration toNanos boundary accepts Long MAX_VALUE nanos and ignores one nanosecond longer`() {
        val maxFitting = Duration.ofNanos(Long.MAX_VALUE) // PT2562047H47M16.854775807S
        val oneNanosOver = maxFitting.plusNanos(1) // fails toNanos() with ArithmeticException

        val cfgFit = hermeticConfig(env = mapOf("T" to maxFitting.toString()))
        val fit =
            RequestOptions.builder()
                .timeoutFrom(cfgFit, "T")
                .attemptTimeoutFrom(cfgFit, "T")
                .build()
        assertEquals(maxFitting, fit.timeout)
        assertEquals(maxFitting, fit.attemptTimeout)

        val cfgOver = hermeticConfig(env = mapOf("T" to oneNanosOver.toString()))
        val over =
            RequestOptions.builder()
                .timeoutFrom(cfgOver, "T")
                .attemptTimeoutFrom(cfgOver, "T")
                .build()
        assertNull(over.timeout)
        assertNull(over.attemptTimeout)
    }

    @Test
    fun `maxRetriesFrom accepts 0 and Int MAX_VALUE and ignores unusable values without throwing`() {
        val cfgZero = hermeticConfig(env = mapOf("R" to "0"))
        assertEquals(0, RequestOptions.builder().maxRetriesFrom(cfgZero, "R").build().maxRetries)

        val cfgMax = hermeticConfig(env = mapOf("R" to "2147483647"))
        assertEquals(Int.MAX_VALUE, RequestOptions.builder().maxRetriesFrom(cfgMax, "R").build().maxRetries)

        for (raw in listOf<String?>(null, "", "abc", "-1", "2147483648")) {
            val env = if (raw == null) emptyMap() else mapOf("R" to raw)
            val cfg = hermeticConfig(env = env)
            assertNull(
                RequestOptions.builder().maxRetriesFrom(cfg, "R").build().maxRetries,
                "bad maxRetries '$raw' should remain unset",
            )
            assertEquals(
                3,
                RequestOptions.builder().maxRetries(3).maxRetriesFrom(cfg, "R").build().maxRetries,
                "bad maxRetries '$raw' should keep preset",
            )
        }
    }

    @Test
    fun `pipeline holding resolved defaults applies per-call timeout override to call remaining`() {
        val cfg = hermeticConfig(env = mapOf("SDK_TIMEOUT" to "10s", "SDK_MAX_RETRIES" to "5"))
        val defaults =
            RequestOptions.builder()
                .timeoutFrom(cfg, "SDK_TIMEOUT")
                .maxRetriesFrom(cfg, "SDK_MAX_RETRIES")
                .build()
        val clock = ManualClock()
        var observedRemaining: Duration? = null
        var observedMaxRetries: Int? = null
        val transport =
            HttpTransport { req, call ->
                observedRemaining = call.remainingTime()
                observedMaxRetries = call.options.maxRetries
                Response.builder().request(req).status(Status.OK).protocol(Protocol.HTTP_1_1).build()
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .clock(clock)
                .defaults(defaults)
                .build()
        val req = Request.builder().method(Method.GET).url(URL("https://api.example/cfg")).build()

        // Default call uses configured 10s timeout
        pipeline.send(req).close()
        assertEquals(Duration.ofSeconds(10), observedRemaining)
        assertEquals(5, observedMaxRetries)

        // Per-call timeout overrides 10s while preserving default maxRetries=5
        val perCall = RequestOptions.builder().timeout(Duration.ofSeconds(3)).build()
        pipeline.send(req, perCall).close()
        assertEquals(Duration.ofSeconds(3), observedRemaining)
        assertEquals(5, observedMaxRetries)
    }
}
