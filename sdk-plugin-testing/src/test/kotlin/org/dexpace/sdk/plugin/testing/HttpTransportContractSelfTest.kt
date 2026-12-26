/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.client.ProxyOptions
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.Futures
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.io.OkioIoProvider
import org.dexpace.sdk.transport.okhttp.OkHttpTransport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.discovery.DiscoverySelectors.selectMethod
import org.junit.platform.testkit.engine.EngineTestKit
import java.net.URL
import java.time.Duration
import java.util.concurrent.CompletionStage

/**
 * Self-tests for [HttpTransportContract]: it compiles, starts and stops its server cleanly, is wired into
 * `:sdk-plugin-testing:test` and the root Kover aggregate, and fails a transport whose `executeAsync` alone
 * is broken.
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

                override fun byoTransport(): HttpTransport = FakeHttpTransport()

                override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport = FakeHttpTransport()

                override fun deliveriesOnDroppedConnection(method: Method): Int = 1

                override fun expectedRejectedProbeUrls(port: Int): Set<String> = emptySet()

                fun serverPort(): Int = server.port

                fun droppedGetDeliveries(): Int = deliveriesOnDroppedConnection(Method.GET)
            }
        contract.startContractServer()
        try {
            assertTrue(contract.serverPort() > 0)
            assertEquals(1, contract.droppedGetDeliveries())
        } finally {
            contract.stopContractServer()
        }
    }

    @Test
    fun everyCaseOverBothMembersFailsATransportWithABrokenExecuteAsync() {
        val cases =
            listOf(
                "headersHeldPastTheCallTimeoutEndInDeadlineExceeded",
                "callTimeoutEndsAtHeadersAndDoesNotCutBodyRead",
                "attemptTimeoutWithCallTimeLeftSurfacesAsRetryableNetworkException",
                "remainingZeroAtWatchdogArmingStillBoundsHeaders",
                "hostHeaderIsDroppedInFavourOfUrlAuthority",
                "defaultPipelineResolvesRelativeRedirectLocationsPerRfc3986",
            )
        val results =
            cases
                .fold(EngineTestKit.engine("junit-jupiter")) { kit, case ->
                    kit.selectors(selectMethod(KnownBadAsyncTransportContract::class.java, case))
                }
                .execute()

        val messages =
            results.testEvents().failed().list().associate { event ->
                val thrown = event.getRequiredPayload(TestExecutionResult::class.java).throwable.get()
                val causes = generateSequence(thrown) { it.cause }.joinToString()
                event.testDescriptor.displayName.removeSuffix("()") to causes
            }
        assertEquals(cases.toSet(), messages.keys, "Each case must fail")
        for ((case, message) in messages) {
            assertTrue(message.contains(KnownBadAsyncTransport.FAILURE), "$case failed without executeAsync: $message")
        }
    }
}

/** Known-bad transport: [execute] works, while [executeAsync] fails each request as no transport may. */
internal class KnownBadAsyncTransport(
    private val delegate: HttpTransport,
) : HttpTransport {
    override fun execute(
        request: Request,
        call: Call,
    ): Response = delegate.execute(request, call)

    override fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response> = Futures.failed(IllegalStateException(FAILURE))

    override fun canSend(url: URL): Boolean = delegate.canSend(url)

    override fun close() = delegate.close()

    companion object {
        const val FAILURE: String = "known-bad executeAsync"
    }
}

@Tag("known-bad")
internal class KnownBadAsyncTransportContract : HttpTransportContract() {
    override val supportsNonBlockingAsync: Boolean = true

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun managedTransport(readTimeout: Duration?): HttpTransport =
        KnownBadAsyncTransport(OkHttpTransport.builder().build())

    override fun byoTransport(): HttpTransport = managedTransport(null)

    override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport = managedTransport(null)

    override fun deliveriesOnDroppedConnection(method: Method): Int = 1

    override fun expectedRejectedProbeUrls(port: Int): Set<String> = emptySet()
}
