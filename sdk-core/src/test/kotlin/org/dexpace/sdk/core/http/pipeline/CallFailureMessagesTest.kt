/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.DeadlineExceededException
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals

/** A deadline error names the option that set the deadline, so the caller knows what to raise. */
class CallFailureMessagesTest {
    private val request: Request = Request.builder().get().url("https://api.example/slow").build()

    private fun stallingTransport(): FakeHttpTransport =
        FakeHttpTransport().respond { req, call ->
            call.sleep(Duration.ofSeconds(10))
            TestExecutors.okResponse(req)
        }

    @Test
    fun `a call deadline error names RequestOptions timeout`() {
        val pipeline = HttpPipeline.builder(stallingTransport()).build()
        val options = RequestOptions.builder().timeout(Duration.ofMillis(200)).build()
        val failure =
            org.dexpace.sdk.core.testing.assertFailsOnWire<DeadlineExceededException> {
                pipeline.send(request, options)
            }
        assertEquals("Call deadline exceeded (RequestOptions.timeout)", failure.message)
    }

    @Test
    fun `an attempt deadline error names RequestOptions attemptTimeout`() {
        val pipeline = HttpPipeline.builder(stallingTransport()).install(Retry.builder().maxRetries(0).build()).build()
        val options = RequestOptions.builder().attemptTimeout(Duration.ofMillis(200)).build()
        val failure =
            org.dexpace.sdk.core.testing.assertFailsOnWire<NetworkException> {
                pipeline.send(
                    request,
                    options,
                )
            }
        assertEquals("Attempt deadline exceeded (RequestOptions.attemptTimeout)", failure.message)
    }
}
