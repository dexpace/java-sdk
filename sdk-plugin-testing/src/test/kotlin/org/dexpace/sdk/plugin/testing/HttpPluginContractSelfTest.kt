/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Interceptor
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.threadLocalPropagator
import org.dexpace.sdk.io.okio.OkioIoProvider
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import org.junit.platform.engine.TestDescriptor
import org.junit.platform.engine.TestExecutionResult
import org.junit.platform.engine.discovery.DiscoverySelectors.selectClass
import org.junit.platform.engine.support.descriptor.MethodSource
import org.junit.platform.testkit.engine.EngineExecutionResults
import org.junit.platform.testkit.engine.EngineTestKit
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors

/**
 * Self-tests for [HttpPluginContract], [PluginHarness], [CallDriver], and [PinnedThreadListener]
 * (SD-76, SD-78, §10.2, §10.6 plant "The plugin contract can fail").
 *
 * Drives each known-bad sample plugin through JUnit Platform's [EngineTestKit] and asserts that
 * each sample fails **exactly** its intended contract method and zero others.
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
    fun knownBadOptionGatedLeakPluginFailsOnlyEveryResponseClosedCase() {
        // The leak happens only under the contract's options(); before the hook existed, every
        // case sent RequestOptions.EMPTY and this sample passed them all.
        assertFailsExactly(
            KnownBadOptionGatedLeakPluginContract::class.java,
            "everyResponseClosed",
        )
    }

    @Test
    fun optionsReachEveryCallOfEachCaseThatTakesThem() {
        // HTTP-34: a plugin keyed on its own options is exercised only by a call carrying them, so
        // each of these cases must send options() on every call it makes, in every scenario.
        val casesTakingOptions =
            listOf(
                "derivedPipelineSharesStateAndReRunsInstall",
                "noThreadLeftRunningByPlugin",
                "concurrentCallsLeaveNoCrossCallState",
                "cancellationMidHookMidInterceptorMidWait",
                "reSendThroughProceedTwice",
                "contextVisibleInEveryHandlerOnAnExecutorThread",
                "everyResponseClosed",
                "noSecretReachesAnUntrustedOrigin",
            ) +
                listOfNotNull(
                    "noMonitorHeldAcrossAParkOnAVirtualThread".takeIf {
                        BuiltInCallDrivers.isVirtualThreadSupported() && PinnedThreadCapture.isTracingEnabled()
                    },
                )
        OptionsRecordingPluginContract.operationsByCase.clear()

        val results = executeContract(OptionsRecordingPluginContract::class.java)

        assertEquals(emptySet<String>(), failedMethodNames(results), "The recording sample must pass every case")
        for (case in casesTakingOptions) {
            val operations = OptionsRecordingPluginContract.operationsByCase[case].orEmpty().toSet()
            assertEquals(
                setOf(OptionsRecordingPluginContract.OPERATION),
                operations,
                "$case must send options() on every call; its calls carried $operations",
            )
        }
    }

    @Test
    fun knownBadSecretPluginFailsOnlyNoSecretReachesUntrustedOriginCase() {
        assertFailsExactly(
            KnownBadSecretPluginContract::class.java,
            "noSecretReachesAnUntrustedOrigin",
        )
    }

    @Test
    fun knownBadRedirectSecretPluginFailsOnlyNoSecretReachesUntrustedOriginCase() {
        // By the secret it leaks, as an unfollowed redirect of the POST would fail the case too.
        assertSecretCaseFailsWith(
            KnownBadRedirectSecretPluginContract::class.java,
            KnownBadRedirectSecretPlugin.SECRET_VALUE,
        )
    }

    @Test
    fun redirectSecretCheckFollowsTheRedirectOfAOneShotBody() {
        assertSecretCaseFailsWith(
            KnownBadRedirectSecretOneShotPluginContract::class.java,
            KnownBadRedirectSecretPlugin.SECRET_VALUE,
        )
    }

    @Test
    fun redirectSecretCheckKeepsTheMethodOfAReplayableBody() {
        assertSecretCaseFailsWith(
            KnownBadRedirectSecretReplayablePluginContract::class.java,
            KnownBadRedirectSecretPlugin.SECRET_VALUE,
        )
    }

    @Test
    fun redirectSecretCheckKeepsTheMethodWhenThePluginWrapsAReplayableBody() {
        assertSecretCaseFailsWith(
            KnownBadRedirectSecretWrappedBodyPluginContract::class.java,
            KnownBadRedirectSecretPlugin.SECRET_VALUE,
        )
    }

    @Test
    fun redirectSecretCheckPassesAPluginThatReplacesAOneShotBody() {
        // Redirect re-sends the one-shot body it passed down, not the replayable one that reached the transport.
        runSecretCase(oneShotPost()) { request, chain ->
            val replaced = request.newBuilder().body(request.body?.let { RequestBody.create("replaced") }).build()
            chain.proceed(replaced)
        }
    }

    @Test
    fun redirectSecretCheckFollowsTheRedirectOfAOneShotSideRequest() {
        // The side request's own body decides its redirect, not that of the GET whose handler sends it: on a
        // side request Redirect returns a 302 that would re-send a body to another origin.
        runSecretCase(ContractDefaults.defaultRequest()) { request, chain ->
            chain.call.sendSubrequest(oneShotPost()).use { assertEquals(Status.OK, it.status) }
            chain.proceed(request)
        }
    }

    @Test
    fun redirectSecretCheckFailsWhenNoRedirectIsFollowed() {
        assertSecretCaseFailsWith(RedirectThatFollowsNoPostContract::class.java, "to be followed")
    }

    private fun oneShotPost(): Request =
        ContractDefaults.defaultRequest().newBuilder()
            .method(Method.POST)
            .body(RequestBody.create(Io.provider.source("one-shot".toByteArray())))
            .build()

    /** Runs the secret case for a plugin of one `ATTEMPT` [interceptor], and throws when the case fails. */
    private fun runSecretCase(
        request: Request,
        interceptor: Interceptor,
    ) {
        val plugin =
            object : HttpPlugin {
                override val id: String = "org.dexpace.sample.attempt-interceptor"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.intercept(Position.ATTEMPT, interceptor = interceptor)
                }
            }
        ContractScenarios.runNoSecretReachesUntrustedOrigin(
            plugin = plugin,
            baseRequest = request,
            options = RequestOptions.EMPTY,
            secretHeaders = emptySet(),
            secretQueryParams = emptySet(),
            plantedSecrets = emptySet(),
            route = BuiltInCallDrivers.blockingRoute(),
        )
    }

    private fun assertSecretCaseFailsWith(
        contractClass: Class<out HttpPluginContract>,
        text: String,
    ) {
        val results = assertFailsExactly(contractClass, "noSecretReachesAnUntrustedOrigin")
        for (event in results.testEvents().failed().list()) {
            val failure = event.getRequiredPayload(TestExecutionResult::class.java).throwable.get()
            assertTrue(failure.message.orEmpty().contains(text), failure.message)
        }
    }

    @Test
    fun knownBadPinningPluginFailsOnlyPinningCaseOnJdk21() {
        assumeTrue(BuiltInCallDrivers.isVirtualThreadSupported(), "Virtual threads require JDK 21+")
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
        // Each per-route case runs the contract's own callDrivers() beside the built-in ones.
        val succeeded = results.testEvents().succeeded().list().map { it.testDescriptor.displayName }
        val directRuns = succeeded.count { it == BuiltInCallDrivers.DIRECT }
        assertTrue(directRuns > 0, "The built-in direct route must run")
        assertEquals(
            directRuns,
            succeeded.count { it == "custom-single-thread" },
            "The custom route must run in every case the built-in direct route runs in",
        )
    }

    @Test
    fun knownBadEncodedQuerySecretPluginFailsOnlyNoSecretReachesUntrustedOriginCase() {
        // The secret parameter reaches the untrusted origin only under its percent-encoded name.
        assertFailsExactly(
            KnownBadEncodedQuerySecretPluginContract::class.java,
            "noSecretReachesAnUntrustedOrigin",
        )
    }

    @Test
    fun pluginHarnessAssertsUnclosedResponseFails() {
        PluginHarness().use { harness ->
            harness.transport.respond { req, _ -> ContractDefaults.okResponse(req) }
            val pipeline = harness.pipelineBuilder().build()
            val response = pipeline.send(ContractDefaults.defaultRequest())
            assertThrows(AssertionError::class.java) {
                harness.assertEveryResponseClosedOnce()
            }
            response.close()
            harness.assertEveryResponseClosedOnce()
        }
    }

    @Test
    fun pluginHarnessTracksAResponseBodyItDidNotCreate() {
        // A scripted response may carry any ResponseBody; the harness counts its closes too.
        PluginHarness().use { harness ->
            harness.transport.respond { req, _ ->
                Response.builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .body(ResponseBody.create(Io.provider.source("plain".toByteArray())))
                    .build()
            }
            val response = harness.pipelineBuilder().build().send(ContractDefaults.defaultRequest())
            assertThrows(AssertionError::class.java) {
                harness.assertEveryResponseClosedOnce()
            }
            response.close()
            harness.assertEveryResponseClosedOnce()
        }
    }

    @Test
    fun pluginHarnessKeepsAnEchoIdTheTransportResponseCarries() {
        // The harness stamps the request's call id as the echo id only on a response without one,
        // so a response the transport served for another call still shows that call's id.
        PluginHarness().use { harness ->
            harness.transport.respond { req, _ ->
                ContractDefaults.okResponse(req)
                    .newBuilder()
                    .setHeader(PluginHarness.CONTRACT_ECHO_ID_HEADER.rawName, "call-0")
                    .build()
            }
            val request =
                ContractDefaults.defaultRequest()
                    .newBuilder()
                    .setHeader(PluginHarness.CONTRACT_CALL_ID_HEADER, "call-1")
                    .build()
            harness.pipelineBuilder().build().send(request).use { response ->
                assertEquals("call-0", response.headers.get(PluginHarness.CONTRACT_ECHO_ID_HEADER))
            }
        }
    }

    @Test
    fun pluginRequiringANewerSdkFailsBuild() {
        // PLUG-8 against sdk-core's jar, whose manifest names the running version. sdk-core's own tests
        // load its classes from disk, where the version is unknown and the check is skipped.
        val plugin =
            object : HttpPlugin {
                override val id: String = "acme.needsNewerSdk"
                override val minSdkVersion: String = "9999.0.0"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        PluginHarness().use { harness ->
            val failure = assertThrows(IllegalStateException::class.java) { harness.pipelineBuilder(plugin).build() }
            assertTrue(failure.message.orEmpty().contains("requires SDK >= 9999.0.0"), failure.message)
        }
    }

    @Test
    fun contractContextPropagatorRestoresTheThreadsOwnValue() {
        // ASYNC-9: reinstating a captured context saves the thread's own value and puts it back.
        val local = ThreadLocal<String?>()
        val restorer =
            try {
                local.set("captured")
                threadLocalPropagator(local).capture()
            } finally {
                local.set("thread-own")
            }
        try {
            restorer.restore().use { assertEquals("captured", local.get()) }
            assertEquals("thread-own", local.get(), "Closing the scope must restore the thread's own value")
        } finally {
            local.remove()
        }
    }

    @Test
    fun pinnedThreadCaptureDistinguishesUnexpectedFromKnownBadTraces() {
        val buffer = PinnedThreadTraceBuffer(PinnedThreadCapture.EXCLUDED_PINNING_CLASS)
        buffer.recordLine("VirtualThread[#99]/runnable@ForkJoinPool-1-worker-1 reason:MONITOR")
        buffer.recordLine("    ${PinnedThreadCapture.EXCLUDED_PINNING_CLASS}.install(Sample.kt:1)")
        buffer.recordLine("non-indented terminator")
        assertEquals(1, buffer.tracesContaining(PinnedThreadCapture.EXCLUDED_PINNING_CLASS).size)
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

    @Test
    fun mainResourcesContainNoMetaInfServices() {
        val mainResourcesDir =
            System.getProperty("sdk.plugin.testing.mainResourcesDir")
                ?.let { java.io.File(it) }
                ?: java.io.File("build/resources/main")
        val sourceResourcesDir = java.io.File("src/main/resources")
        val found =
            listOf(mainResourcesDir, sourceResourcesDir)
                .map { java.io.File(it, "META-INF/services") }
                .filter { it.exists() }
                .flatMap { dir -> dir.walkTopDown().filter { it.isFile }.toList() }
        assertTrue(
            found.isEmpty(),
            "sdk-plugin-testing main resources must not register any META-INF/services entries, found: $found",
        )
    }

    @Test
    fun pinnedThreadListenerIsActiveWhenTracingEnabled() {
        assumeTrue(PinnedThreadCapture.isTracingEnabled(), "Pinning check requires -Djdk.tracePinnedThreads=full")
        assertTrue(
            PinnedThreadListener.isActive(),
            "PinnedThreadListener must be active via test META-INF/services when -Djdk.tracePinnedThreads is set",
        )
    }

    private fun assertFailsExactly(
        contractClass: Class<out HttpPluginContract>,
        expectedMethod: String,
    ): EngineExecutionResults {
        val results = executeContract(contractClass)
        val failed = failedMethodNames(results)
        assertEquals(
            setOf(expectedMethod),
            failed,
            "${contractClass.simpleName} must fail exactly [$expectedMethod], but failed $failed: " +
                failedSummaries(results),
        )
        return results
    }

    private fun failedSummaries(results: EngineExecutionResults): String {
        val parts = ArrayList<String>()
        results.testEvents().failed().stream().forEach { event ->
            parts.add("${methodNameOf(event.testDescriptor)}=>${event.payload.orElse(null)}")
        }
        return parts.joinToString("; ")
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
    private val headerName = HttpHeaderName.of("X-Sample-Registered-Secret")
    private val secretVal = "sample-secret-token"
    private val samplePlugin =
        object : HttpPlugin {
            override val id: String = "org.dexpace.sample.well-behaved"

            override fun install(builder: HttpPipeline.Builder) {
                builder.addSecretHeader(headerName)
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

    override fun secretValues(): Set<String> = setOf(secretVal)

    override fun callDrivers(): Map<String, CallDriver> =
        mapOf(
            "custom-single-thread" to
                CallDriver { pipeline, request, options ->
                    pipeline.sendAsync(request, options, customExecutor)
                },
        )
}

/**
 * Runs the contract with a plugin that records, per contract case, the operation name each call
 * carried, so a self-test can tell which calls were sent with [HttpPluginContract.options].
 */
@Tag("known-bad")
internal class OptionsRecordingPluginContract : HttpPluginContract() {
    private lateinit var operations: MutableCollection<String>

    private val samplePlugin =
        object : HttpPlugin {
            override val id: String = "org.dexpace.sample.options-recording"

            override fun install(builder: HttpPipeline.Builder) {
                builder.onRequest(Position.CALL) { request, call ->
                    operations += call.options.operationName ?: NO_OPERATION
                    request
                }
            }
        }

    @BeforeEach
    fun setUp(testInfo: TestInfo) {
        Io.installProvider(OkioIoProvider)
        operations = operationsByCase.getOrPut(testInfo.testMethod.get().name) { ConcurrentLinkedQueue() }
    }

    override fun plugin(): HttpPlugin = samplePlugin

    override fun options(): RequestOptions = RequestOptions.builder().operationName(OPERATION).build()

    companion object {
        const val OPERATION: String = "contract-options"
        private const val NO_OPERATION: String = "<no operation name>"

        /** The operation name of every call the plugin saw, keyed by the contract method that sent it. */
        val operationsByCase: ConcurrentHashMap<String, MutableCollection<String>> = ConcurrentHashMap()
    }
}
