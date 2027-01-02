/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.testing.FakeHttpTransport
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Verifies the fixed execution order and `describe()` order of all seven runtime-owned pipeline
 * slots (`PIPE-46`): `CALL` → Redirect → Retry → RateLimit → `ATTEMPT` → Auth → OutboundSecretFilter
 * → Tracing → Logging → Decompression → transport.
 */
class PipelineOrderTest {
    @Test
    fun `all seven built-in slots execute and describe in fixed pipeline order on one call`() {
        val trace = CopyOnWriteArrayList<String>()

        fun recordingSlot(kind: SlotKind): SlotStage =
            object : SlotStage {
                override val description: String = "rec-${kind.name}"

                override suspend fun execute(
                    call: Call,
                    request: Request,
                    chainAttributes: ChainAttributes?,
                    nextStage: Int,
                ): Response {
                    trace.add(kind.name)
                    return call.descend(nextStage, request, chainAttributes)
                }
            }

        val transport =
            FakeHttpTransport().respond { req, _ ->
                trace.add("TRANSPORT")
                TestExecutors.okResponse(req)
            }
        val pipeline =
            HttpPipeline.builder(transport)
                .onRequest(Position.CALL) { req, _ ->
                    trace.add("CALL")
                    req
                }
                .onRequest(Position.ATTEMPT) { req, _ ->
                    trace.add("ATTEMPT")
                    req
                }
                .withSlot(SlotKind.REDIRECT, recordingSlot(SlotKind.REDIRECT))
                .withSlot(SlotKind.RETRY, recordingSlot(SlotKind.RETRY))
                .withSlot(SlotKind.RATE_LIMIT, recordingSlot(SlotKind.RATE_LIMIT))
                .withSlot(SlotKind.AUTH, recordingSlot(SlotKind.AUTH))
                .withSlot(SlotKind.TRACING, recordingSlot(SlotKind.TRACING))
                .withSlot(SlotKind.LOGGING, recordingSlot(SlotKind.LOGGING))
                .withSlot(SlotKind.DECOMPRESSION, recordingSlot(SlotKind.DECOMPRESSION))
                .build()

        pipeline.send(Request.get("https://api.example.com/order")).close()

        assertEquals(
            listOf(
                "CALL",
                "REDIRECT",
                "RETRY",
                "RATE_LIMIT",
                "ATTEMPT",
                "AUTH",
                "TRACING",
                "LOGGING",
                "DECOMPRESSION",
                "TRANSPORT",
            ),
            trace,
        )

        val expectedSlotsLine =
            "  slots: Redirect: rec-REDIRECT, Retry: rec-RETRY, RateLimit: rec-RATE_LIMIT, " +
                "Auth: rec-AUTH, Tracing: rec-TRACING, Logging: rec-LOGGING, Decompression: rec-DECOMPRESSION"
        assertTrue(
            pipeline.describe().lines().any { it == expectedSlotsLine },
            "describe() must list all 7 slots in fixed SlotKind order:\n${pipeline.describe()}",
        )
    }
}
