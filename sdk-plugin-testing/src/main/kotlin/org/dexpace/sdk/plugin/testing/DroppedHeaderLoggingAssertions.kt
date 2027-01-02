/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.instrumentation.DroppedHeaderLogging
import org.dexpace.sdk.core.testing.injectTransportLogger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.slf4j.event.Level

// 0x20 (space): model-valid printable ASCII, not an RFC 7230 token character, so native HTTP
// clients reject the header name and drop it through OutboundHeaderPolicy (TRANSPORT-12, OBS-19).
private const val REJECTED_HEADER_NAME: String = "X-Uni code"
private const val PASS_THROUGH_HEADER_NAME: String = "X-Pass-Through"
private const val PASS_THROUGH_HEADER_VALUE: String = "kept"
private const val HTTP_OK: Int = 200
private const val DROPPED_HEADER_SENDS: Int = 2

/**
 * Verifies every [DroppedHeaderLogging] mode across every transport construction path in
 * [factories] against [server]: attaches a recording SLF4J logger named [loggerName], sends two
 * requests carrying a model-valid non-token header that native clients reject and drop, confirms
 * the dropped header is absent on the wire while a valid pass-through header is preserved, and
 * asserts the recorded SLF4J levels for [eventName] match each mode's contract (`WARN_ALWAYS`
 * -> WARN/WARN, `WARN_ONCE_PER_HEADER` -> WARN/DEBUG, `DEBUG_ONLY` -> DEBUG/DEBUG).
 */
@InternalDexpaceApi
public fun assertDroppedHeaderLoggingModes(
    server: MockWebServer,
    loggerName: String,
    eventName: String,
    factories: Map<String, (DroppedHeaderLogging) -> HttpTransport>,
) {
    val expectedLevelsByPolicy =
        mapOf(
            DroppedHeaderLogging.WARN_ALWAYS to listOf(Level.WARN, Level.WARN),
            DroppedHeaderLogging.WARN_ONCE_PER_HEADER to listOf(Level.WARN, Level.DEBUG),
            DroppedHeaderLogging.DEBUG_ONLY to listOf(Level.DEBUG, Level.DEBUG),
        )
    for ((policy, expectedLevels) in expectedLevelsByPolicy) {
        for ((source, createTransport) in factories) {
            createTransport(policy).use { candidate ->
                val fake = injectTransportLogger(candidate, loggerName)
                repeat(DROPPED_HEADER_SENDS) {
                    server.enqueue(MockResponse.Builder().code(HTTP_OK).body("ok").build())
                    val request =
                        Request.builder()
                            .method(Method.GET)
                            .url(server.url("/policy-$source-$policy").toUrl())
                            .addHeader(REJECTED_HEADER_NAME, "plain")
                            .addHeader(PASS_THROUGH_HEADER_NAME, PASS_THROUGH_HEADER_VALUE)
                            .build()
                    candidate.execute(request).use { response ->
                        assertEquals(HTTP_OK, response.status.code)
                    }
                    val wire = server.takeRequest()
                    assertNull(wire.headers[REJECTED_HEADER_NAME]) {
                        "non-token name must be dropped under $policy"
                    }
                    assertEquals(PASS_THROUGH_HEADER_VALUE, wire.headers[PASS_THROUGH_HEADER_NAME])
                }
                val actualLevels = fake.eventLevels(eventName)
                assertEquals(expectedLevels, actualLevels) {
                    "droppedHeaderLogging=$policy via $source: expected $expectedLevels, was $actualLevels"
                }
            }
        }
    }
}
