/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.testkit.engine.EngineExecutionResults
import org.junit.platform.testkit.engine.EngineTestKit
import java.util.concurrent.Executors

/**
 * Self-tests for [HttpPluginContract], [PluginHarness], [Route], and [PinnedThreadListener]
 * (SD-76, SD-78, §10.2, §10.6 plant "The plugin contract can fail").
 *
 * Drives each of the six known-bad sample plugins through JUnit Platform's [EngineTestKit] and
 * asserts that each sample fails **exactly** its intended contract method and zero others.
 */
class HttpPluginContractSelfTest {
    @BeforeEach
    fun setUp() {
        Io.installProvider(OkioIoProvider)
    }

    @Test
    fun knownBadStatefulPluginFailsOnlyConcurrentCallsCase() {
        assertFailsExactly(
            KnownBadStatefulPluginContract::class.java,
            "concurrentCallsLeaveNoCrossCallState",
        )
    }

    @Test
    fun knownBadThreadPluginFailsOnlyThreadLeakCase() {
        val results = executeContract(KnownBadThreadPluginContract::class.java)
        assertEquals(
            setOf("noThreadLeftRunningByPlugin"),
            failedMethodNames(results),
            "KnownBadThreadPlugin must fail only noThreadLeftRunningByPlugin",
        )
    }

    @Test
    fun knownBadUnclosedResponsePluginFailsOnlyEveryResponseClosedCase() {
        assertFailsExactly(
            KnownBadUnclosedResponsePluginContract::class.java,
            "everyResponseClosed",
        )
    }

    @Test
    fun optionsReachEveryCaseSoAnOptionGatedLeakFails() {
        // The leak happens only under the contract's options(); before the hook existed, every
        // case sent RequestOptions.EMPTY and this sample passed them all.
        assertFailsExactly(
            KnownBadOptionGatedLeakPluginContract::class.java,
            "everyResponseClosed",
        )
    }

    @Test
    fun knownBadSecretPluginFailsOnlyNoSecretReachesUntrustedOriginCase() {
        assertFailsExactly(
            KnownBadSecretPluginContract::class.java,
            "noSecretReachesAnUntrustedOrigin",
        )
    }

    @Test
    fun knownBadPinningPluginFailsOnlyPinningCaseOnJdk21() {
        assumeTrue(BuiltInRoutes.isVirtualThreadSupported(), "Virtual threads require JDK 21+")
        assumeTrue(PinnedThreadCapture.isTracingEnabled(), "Pinning check requires -Djdk.tracePinnedThreads=full")
        assertFailsExactly(
            KnownBadPinningPluginContract::class.java,
            "noMonitorHeldAcrossAParkOnAVirtualThread",
        )
        val traces = PinnedThreadCapture.tracesContaining(KnownBadPinningPlugin::class.java.name)
        assertTrue(traces.isNotEmpty(), "PinnedThreadCapture must record the known-bad pinning trace")
        assertTrue(
            traces.any { it.contains("reason:MONITOR") },
            "Captured trace must contain reason:MONITOR: $traces",
        )
    }

    @Test
    fun knownBadTrustOriginPluginFailsOnlyInstallCase() {
        assertFailsExactly(
            KnownBadTrustOriginPluginContract::class.java,
            "installsAndBuildsAloneAndWithEveryBuiltIn",
        )
    }

    @Test
    fun wellBehavedPluginWithCustomRoutePassesEveryContractCase() {
        val results = executeContract(WellBehavedSamplePluginContract::class.java)
        assertEquals(
            emptySet<String>(),
            failedMethodNames(results),
            "Well-behaved sample plugin must have zero contract failures",
        )
        assertTrue(
            results.testEvents().succeeded().count() > 0L,
            "Well-behaved sample plugin must execute and pass contract cases",
        )
    }

    @Test
    fun pluginHarnessAssertsUnclosedResponseFails() {
        PluginHarness().use { harness ->
            harness.transport.respond { req, _ -> ContractDefaults.okResponse(req) }
            val pipeline = harness.pipeline().build()
            val response = pipeline.send(ContractDefaults.defaultRequest())
            assertThrows(AssertionError::class.java) {
                harness.assertEveryResponseClosedOnce()
            }
            response.close()
            harness.assertEveryResponseClosedOnce()
        }
    }

    @Test
    fun pinnedThreadCaptureDistinguishesUnexpectedFromKnownBadTraces() {
        val buffer = PinnedThreadTraceBuffer(PinnedThreadCapture.KNOWN_BAD_PINNING_CLASS)
        buffer.recordLine("VirtualThread[#99]/runnable@ForkJoinPool-1-worker-1 reason:MONITOR")
        buffer.recordLine("    ${PinnedThreadCapture.KNOWN_BAD_PINNING_CLASS}.install(Sample.kt:1)")
        buffer.recordLine("non-indented terminator")
        assertEquals(1, buffer.tracesContaining(PinnedThreadCapture.KNOWN_BAD_PINNING_CLASS).size)
        assertEquals(0, buffer.unexpectedTraceCount(), "Known-bad pinning trace must not count as unexpected")

        buffer.recordLine("VirtualThread[#100]/runnable@ForkJoinPool-1-worker-1 reason:MONITOR")
        buffer.recordLine("    org.dexpace.sdk.core.SomeOtherClass.run(SomeOtherClass.kt:42)")
        buffer.recordLine("non-indented terminator")
        assertEquals(1, buffer.unexpectedTraceCount(), "Unexpected pinning trace must be recorded")
        assertEquals(1, buffer.unexpectedTracesSince(0).size)
        assertTrue(buffer.unexpectedTracesSince(0).single().contains("SomeOtherClass"))
        assertTrue(PinnedThreadCapture.isTraceHeader("VirtualThread[#22]/runnable@FJP-1 reason:MONITOR"))
        assertTrue(PinnedThreadCapture.isTraceHeader("Thread[#22,ForkJoinPool-1-worker-1] reason:MONITOR"))
        assertFalse(PinnedThreadCapture.isTraceHeader("normal log line"))
    }

    private fun assertFailsExactly(
        contractClass: Class<out HttpPluginContract>,
        expectedMethod: String,
    ) {
        val results = executeContract(contractClass)
        val failed = failedMethodNames(results)
        assertEquals(
            setOf(expectedMethod),
            failed,
            "${contractClass.simpleName} must fail exactly [$expectedMethod], but failed $failed",
        )
    }

    private fun executeContract(contractClass: Class<out HttpPluginContract>): EngineExecutionResults =
        EngineTestKit.engine("junit-jupiter")
            .selectors(selectClass(contractClass))
            .execute()

    private fun failedMethodNames(results: EngineExecutionResults): Set<String> {
        val names = LinkedHashSet<String>()
        results.testEvents().failed().stream().forEach { event ->
            names.add(methodNameOf(event.testDescriptor))
        }
        return names
    }

    private fun methodNameOf(descriptor: TestDescriptor): String {
        var current: TestDescriptor? = descriptor
        while (current != null) {
            val source = current.source.orElse(null)
            if (source is MethodSource) {
                return source.methodName
            }
            current = current.parent.orElse(null)
        }
        return descriptor.displayName
    }
}

@Tag("known-bad")
internal class WellBehavedSamplePluginContract : HttpPluginContract() {
    private val headerName = HttpHeaderName.fromString("X-Sample-Registered-Secret")
    private val secretVal = "sample-secret-token"
    private val samplePlugin =
        object : HttpPlugin {
            override val id: String = "org.dexpace.sample.well-behaved"

            override fun install(builder: HttpPipeline.Builder) {
                builder.secretHeader(headerName)
                builder.onRequest(Position.CALL) { request, _ ->
                    request.newBuilder().setHeader(headerName, secretVal).build()
                }
            }

            override fun toString(): String = "WellBehavedSamplePlugin(id=$id)"
        }

    private val customExecutor =
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "sample-custom-route").apply { isDaemon = true }
        }

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    @AfterEach
    fun tearDownExecutor() {
        customExecutor.shutdownNow()
    }

    override fun plugin(): HttpPlugin = samplePlugin

    override fun secretHeaders(): Set<HttpHeaderName> = setOf(headerName)

    override fun plantedSecretValues(): Set<String> = setOf(secretVal)

    override fun routes(): Map<String, Route> =
        mapOf(
            "custom-single-thread" to
                Route { pipeline, request, options ->
                    pipeline.sendAsync(request, options, customExecutor)
                },
        )
}
