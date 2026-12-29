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
import org.dexpace.sdk.io.okio.OkioIoProvider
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
        val messages = failuresOf(KnownBadAsyncTransportContract::class.java, cases)
        assertEquals(cases.toSet(), messages.keys, "Each case must fail")
        for ((case, message) in messages) {
            assertTrue(message.contains(KnownBadAsyncTransport.FAILURE), "$case failed without executeAsync: $message")
        }
    }

    @Test
    fun aCaseOverExecuteAsyncFailsWhereExecuteRunsInstead() {
        val case = "hostHeaderIsDroppedInFavourOfUrlAuthority"
        val message = failuresOf(KnownBadNullStageTransportContract::class.java, listOf(case))[case].orEmpty()
        assertTrue(message.contains("execute ran where the case exercises executeAsync"), message)
    }

    /** Runs [cases] of [contract] and returns each that failed, with its failure and causes. */
    private fun failuresOf(
        contract: Class<out HttpTransportContract>,
        cases: List<String>,
    ): Map<String, String> =
        cases
            .fold(EngineTestKit.engine("junit-jupiter")) { kit, case -> kit.selectors(selectMethod(contract, case)) }
            .execute()
            .testEvents()
            .failed()
            .list()
            .associate { event ->
                val thrown = event.getRequiredPayload(TestExecutionResult::class.java).throwable.get()
                val causes = generateSequence(thrown) { it.cause }.joinToString()
                event.testDescriptor.displayName.removeSuffix("()") to causes
            }
}

/**
 * Known-bad transport: [execute] works, while [executeAsync] returns [stage], by default a failure no transport
 * may give.
 */
internal class KnownBadAsyncTransport(
    private val delegate: HttpTransport,
    private val stage: CompletionStage<Response>? = Futures.failed(IllegalStateException(FAILURE)),
) : HttpTransport {
    override fun execute(
        request: Request,
        call: Call,
    ): Response = delegate.execute(request, call)

    override fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response>? = stage

    override fun canSend(url: URL): Boolean = delegate.canSend(url)

    override fun close() = delegate.close()

    companion object {
        const val FAILURE: String = "known-bad executeAsync"
    }
}

@Tag("known-bad")
internal open class KnownBadAsyncTransportContract : HttpTransportContract() {
    override val isNonBlockingTransport: Boolean = true

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun managedTransport(readTimeout: Duration?): HttpTransport =
        KnownBadAsyncTransport(OkHttpTransport.builder().build())

    override fun unmanagedClientTransport(): HttpTransport = managedTransport(null)

    override fun managedTransportWithProxy(proxy: ProxyOptions): HttpTransport = managedTransport(null)

    override fun expectedRequestsOnDroppedConnection(method: Method): Int = 1

    override fun expectedRejectedProbeUrls(port: Int): Set<String> = emptySet()
}

/** Declares a non-blocking path its transport never offers, so the engine runs `execute` in its place. */
@Tag("known-bad")
internal class KnownBadNullStageTransportContract : KnownBadAsyncTransportContract() {
    override fun managedTransport(readTimeout: Duration?): HttpTransport =
        KnownBadAsyncTransport(OkHttpTransport.builder().build(), stage = null)
}
