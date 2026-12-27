/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * Self-test confirming [HttpTransportContract] compiles, starts/stops its server cleanly, and is
 * wired into `:sdk-plugin-testing:test` and the root Kover aggregate.
 */
class HttpTransportContractSelfTest {
    @BeforeEach
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun contractServerLifecycleStartsAndStopsCleanly() {
        val contract =
            object : HttpTransportContract() {
                override fun managedTransport(readTimeout: Duration?): HttpTransport = FakeHttpTransport()

                override fun unmanagedClientTransport(): HttpTransport = FakeHttpTransport()

                override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport = FakeHttpTransport()

                override fun expectedRequestsOnDroppedConnection(method: Method): Int = 1

                override fun expectedRejectedProbeUrls(port: Int): Set<String> = emptySet()

                fun serverPort(): Int = server.port

                fun droppedGetDeliveries(): Int = expectedRequestsOnDroppedConnection(Method.GET)
            }
        contract.startContractServer()
        try {
            assertTrue(contract.serverPort() > 0)
            assertEquals(1, contract.droppedGetDeliveries())
        } finally {
            contract.stopContractServer()
        }
    }
}
