/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.plugintesting

import mockwebserver3.MockWebServer
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.plugins.DateHeader
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.serde.Serde
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.RecordingSlf4jLogger
import org.dexpace.sdk.plugin.testing.HttpPluginContract
import org.dexpace.sdk.plugin.testing.HttpTransportContract
import org.dexpace.sdk.plugin.testing.IoProviderContract
import org.dexpace.sdk.plugin.testing.PinnedThreadListener
import org.dexpace.sdk.plugin.testing.PluginHarness
import org.dexpace.sdk.plugin.testing.SerdeContract
import org.junit.jupiter.api.Test
import java.time.Duration

/**
 * Consumer compile probe for `:sdk-plugin-testing` (`api(sdk-core)`, `api(junit-jupiter)`,
 * `api(junit-platform-launcher)`, `api(okhttp-mockwebserver)`).
 */
public object PluginTestingConsumerProbe {
    public fun compileCheck(): List<Any> {
        val harness = PluginHarness()
        val transport = FakeHttpTransport()
        val logger = RecordingSlf4jLogger("consumer-plugin-testing")
        val listener = PinnedThreadListener()
        val server = MockWebServer()
        return listOf(harness, transport, logger, listener, server)
    }

    public class TransportContractSample : HttpTransportContract() {
        override fun managedTransport(readTimeout: Duration?): HttpTransport = FakeHttpTransport()

        override fun unmanagedClientTransport(): HttpTransport = FakeHttpTransport()

        override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport = FakeHttpTransport()

        override fun expectedRequestsOnDroppedConnection(method: Method): Int = 1

        override fun expectedRejectedProbeUrls(port: Int): Set<String> = emptySet()

        @Test
        public fun compilesWithJUnitJupiter() {
            checkNotNull(server)
        }
    }

    public class PluginContractSample : HttpPluginContract() {
        override fun plugin(): HttpPlugin = DateHeader.INSTANCE
    }

    public class IoContractSample : IoProviderContract() {
        override fun provider(): IoProvider = Io.provider
    }

    public abstract class SerdeContractSample : SerdeContract() {
        abstract override fun serde(): Serde
    }
}
