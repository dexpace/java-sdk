/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.TestExecutors
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.FakeSlf4jLogger
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import org.slf4j.event.Level
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/**
 * Logging at body level does nothing to a call whose logger can emit none of its events: neither
 * body is wrapped for a preview no event would carry (OBS-1).
 */
class LoggingDisabledBackendTest {
    @BeforeTest
    fun installIo() {
        Io.installProvider(OkioIoProvider)
    }

    private class Exchange(
        val sentBody: RequestBody?,
        val requestBody: RequestBody,
        val deliveredBody: Any?,
        val responseBody: CloseCountingResponseBody,
    )

    private fun exchange(threshold: Level): Exchange {
        val responseBody = CloseCountingResponseBody.ofText("ok")
        val sent = AtomicReference<RequestBody?>()
        val transport =
            FakeHttpTransport().respond { req, _ ->
                sent.set(req.body)
                TestExecutors.okResponse(req, responseBody)
            }
        val logging =
            Logging.builder()
                .level(HttpLogLevel.BODY_AND_HEADERS)
                .readAheadPreview(true)
                .logger(ClientLogger.forTesting(FakeSlf4jLogger(threshold = threshold)))
                .build()
        val requestBody = oneShotBody("payload")
        val request =
            Request.builder().method(Method.POST).url("https://api.example/items").body(requestBody).build()
        val delivered = HttpPipeline.builder(transport).install(logging).build().send(request)
        return delivered.use { Exchange(sent.get(), requestBody, it.body, responseBody) }
    }

    @Test
    fun `a backend with INFO and WARN off leaves both bodies as they were`() {
        val exchange = exchange(Level.ERROR)
        assertSame(exchange.requestBody, exchange.sentBody)
        assertSame(exchange.responseBody, exchange.deliveredBody)
    }

    @Test
    fun `a backend with INFO on wraps both bodies for their previews`() {
        val exchange = exchange(Level.INFO)
        assertNotSame(exchange.requestBody, exchange.sentBody)
        assertNotSame(exchange.responseBody, exchange.deliveredBody)
    }

    private fun oneShotBody(text: String): RequestBody =
        object : RequestBody() {
            override fun mediaType(): MediaType? = MediaType.parse("text/plain")

            override fun isReplayable(): Boolean = false

            override fun writeTo(sink: BufferedSink) {
                sink.writeUtf8(text)
            }
        }
}
