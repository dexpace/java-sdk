/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Conformance contract for [HttpPlugin] implementations (SD-76, SD-78, §6.15, §10.2).
 *
 * Plugin authors subclass this abstract JUnit 5 test class, implement [plugin], and optionally
 * customize [request], [configureHarness], [callDrivers], and secret declarations. Multi-route cases execute
 * across the built-in `blocking`, `pool`, `direct`, and `virtual-thread` (JDK 21+) routes plus any
 * additional routes supplied by [callDrivers] (such as coroutine, Reactor, or Netty adapter routes).
 */
public abstract class HttpPluginContract {
    /** Returns the [HttpPlugin] instance under test. */
    protected abstract fun plugin(): HttpPlugin

    /** Returns the request sent to the scripted trust root (defaults to `GET https://trusted.example/resource`). */
    protected open fun request(): Request = ContractDefaults.defaultRequest()

    /**
     * Returns the per-call options every case sends with [request] (defaults to
     * [RequestOptions.EMPTY]). Override it so the cases also reach behaviour a plugin keys on its
     * own options or attributes, such as a level, a budget or a security requirement (HTTP-34).
     */
    protected open fun options(): RequestOptions = RequestOptions.EMPTY

    /** Configures [harness] for one or more calls (defaults to a 200 OK close-counting response per request). */
    protected open fun configureHarness(harness: PluginHarness) {
        harness.transport.respond { req, _ -> ContractDefaults.okResponse(req) }
    }

    /** Returns additional execution drivers appended to the kit's built-in drivers. */
    protected open fun callDrivers(): Map<String, CallDriver> = emptyMap()

    /**
     * Header names holding secrets added by the plugin that must never reach an untrusted origin
     * (beyond the built-in `Authorization`, `Proxy-Authorization`, and `Cookie` headers).
     */
    protected open fun secretHeaders(): Set<HttpHeaderName> = emptySet()

    /** Query parameter names holding secrets added by the plugin that must never reach an untrusted origin. */
    protected open fun secretQueryParameters(): Set<String> = emptySet()

    /** Planted secret values carried by the plugin that must be redacted in `toString()` and stripped cross-origin. */
    protected open fun secretValues(): Set<String> = emptySet()

    /** Verifies the plugin installs and builds both alone and alongside every built-in plugin. */
    @Test
    public fun installsAndBuildsAloneAndWithEveryBuiltIn() {
        val subject = plugin()
        assertTrue(subject.id.isNotBlank(), "Plugin id must not be blank")
        PluginHarness().use { harness ->
            val alone = harness.pipelineBuilder(subject).build()
            assertTrue(
                alone.describe().contains(subject.id),
                "describe() must list plugin id '${subject.id}' when installed alone",
            )
            val all = ContractDefaults.allBuiltInPlugins() + subject
            val combined = harness.pipelineBuilder(*all.toTypedArray()).build()
            assertTrue(
                combined.describe().contains(subject.id),
                "describe() must list plugin id '${subject.id}' when installed with all built-ins",
            )
        }
    }

    /** Verifies replacing the plugin by id preserves its entry position and resolved handler ordering. */
    @Test
    public fun replacingByIdKeepsPosition() {
        val before = MarkerPlugin("org.dexpace.contract.before")
        val after = MarkerPlugin("org.dexpace.contract.after")
        PluginHarness().use { harness ->
            val original = ContractHelpers.buildOrAssume(harness.pipelineBuilder(before, plugin(), after))
            val replaced =
                harness.pipelineBuilder(before, plugin(), after)
                    .install(plugin())
                    .build()
            assertEquals(
                ContractHelpers.extractOrderDescription(original.describe()),
                ContractHelpers.extractOrderDescription(replaced.describe()),
                "Replacing plugin '${plugin().id}' by id must keep its position and handler ordering",
            )
        }
    }

    /** Verifies a derived pipeline via `newBuilder()` shares plugin instances and re-runs `install()`. */
    @Test
    public fun derivedPipelineSharesStateAndReRunsInstall() {
        PluginHarness().use { harness ->
            configureHarness(harness)
            val spy = CountingPlugin()
            val subject = plugin()
            val p1 = ContractHelpers.buildOrAssume(harness.pipelineBuilder(subject, spy))
            assertEquals(1, spy.installCount.get(), "install() must run once on initial build()")
            val p2 = p1.newBuilder().build()
            assertEquals(2, spy.installCount.get(), "install() must re-run on derived newBuilder().build()")
            assertEquals(p1.describe(), p2.describe(), "Derived pipeline without edits must preserve describe()")
            p1.send(request(), options()).close()
            p2.send(request(), options()).close()
            assertEquals(2, spy.callCount.get(), "Shared plugin instance must observe calls from both pipelines")
        }
    }

    /** Verifies 64 concurrent barrier-released calls leave no cross-call state on any route. */
    @TestFactory
    public fun concurrentCallsLeaveNoCrossCallState(): List<DynamicTest> =
        routeDynamicTests(includeBlocking = true) { _, route ->
            ContractScenarios.runConcurrentCalls(plugin(), request(), options(), ::configureHarness, route)
        }

    /** Verifies cancellation mid-wait, mid-hook, and mid-interceptor aborts the call and closes all responses. */
    @TestFactory
    public fun cancellationMidHookMidInterceptorMidWait(): List<DynamicTest> =
        routeDynamicTests(includeBlocking = true) { routeName, route ->
            ContractScenarios.runCancellationAllPhases(plugin(), request(), options(), routeName, route)
        }

    /** Verifies calling `Chain.proceed` twice dispatches twice and closes the first response. */
    @TestFactory
    public fun reSendThroughProceedTwice(): List<DynamicTest> =
        routeDynamicTests(includeBlocking = true) { _, route ->
            ContractScenarios.runProceedTwice(plugin(), request(), options(), ::configureHarness, route)
        }

    /** Verifies registered `ContextPropagator` state is visible in every handler on executor routes. */
    @TestFactory
    public fun contextVisibleInEveryHandlerOnAnExecutorThread(): List<DynamicTest> =
        routeDynamicTests(includeBlocking = false) { routeName, route ->
            ContractScenarios.runContextPropagation(
                plugin(),
                request(),
                options(),
                ::configureHarness,
                routeName,
                route,
            )
        }

    /** Verifies building and running the plugin on the blocking path leaves no extra live thread behind. */
    @Test
    public fun noThreadLeftRunningByPlugin() {
        val group = ThreadGroup("plugin-contract-thread-check-${System.nanoTime()}")
        val failureRef = AtomicReference<Throwable?>()
        val runner =
            Thread(
                group,
                {
                    try {
                        runThreadLeakCheckInGroup(group)
                    } catch (t: Throwable) {
                        failureRef.set(t)
                    }
                },
                "plugin-contract-thread-runner",
            )
        runner.isDaemon = true
        runner.start()
        runner.join(TimeUnit.SECONDS.toMillis(ContractDefaults.FAILSAFE_SECONDS))
        if (runner.isAlive) {
            runner.interrupt()
            fail<Unit>("Thread-leak check runner did not finish within ${ContractDefaults.FAILSAFE_SECONDS}s")
        }
        failureRef.get()?.let { throw it }
    }

    /** Verifies every transport response body is closed exactly once on normal and error paths across all routes. */
    @TestFactory
    public fun everyResponseClosed(): List<DynamicTest> =
        routeDynamicTests(includeBlocking = true) { _, route ->
            ContractScenarios.runEveryResponseClosed(plugin(), request(), options(), ::configureHarness, route)
        }

    /**
     * Verifies neither built-in nor plugin-declared secrets reach an untrusted origin or `toString()`.
     *
     * Reaches that origin twice, by a hook that re-aims the request and by a redirect, and fails when the
     * plugin keeps either request from it: a check over no request would show nothing.
     */
    @TestFactory
    public fun noSecretReachesAnUntrustedOrigin(): List<DynamicTest> =
        routeDynamicTests(includeBlocking = true) { _, route ->
            ContractScenarios.runNoSecretReachesUntrustedOrigin(
                plugin = plugin(),
                baseRequest = request(),
                options = options(),
                secretHeaders = secretHeaders(),
                secretQueryParams = secretQueryParameters(),
                plantedSecrets = secretValues(),
                route = route,
            )
        }

    /** Verifies no virtual-thread monitor pinning occurs across a park on JDK 21 (`testOnJdk21`). */
    @Test
    public fun noMonitorHeldAcrossAParkOnAVirtualThread() {
        assumeTrue(PinnedThreadCapture.isTracingEnabled(), "Pinning check requires -Djdk.tracePinnedThreads=full")
        assertTrue(
            PinnedThreadCapture.isInstalled(),
            "PinnedThreadListener must be registered via META-INF/services when -Djdk.tracePinnedThreads is set",
        )
        val vtExecutor = BuiltInCallDrivers.newVirtualThreadExecutorOrNull()
        assumeTrue(vtExecutor != null, "Virtual threads require JDK 21+")
        val executor = requireNotNull(vtExecutor)
        val subject = plugin()
        val beforeUnexpected = PinnedThreadCapture.unexpectedTraceCount()
        try {
            PluginHarness().use { harness ->
                configureHarness(harness)
                val pipeline = ContractHelpers.buildOrAssume(harness.pipelineBuilder(subject))
                val route = BuiltInCallDrivers.executorRoute(executor)
                val futures =
                    List(ContractDefaults.VIRTUAL_THREAD_CALLS) {
                        route.start(pipeline, request(), options())
                    }
                for (future in futures) {
                    ContractHelpers.awaitResponse(future, harness).close()
                }
            }
        } finally {
            executor.shutdownNow()
        }
        val pluginTraces = PinnedThreadCapture.tracesContaining(subject.javaClass.name)
        val newUnexpected = PinnedThreadCapture.unexpectedTracesSince(beforeUnexpected)
        val combined = (pluginTraces + newUnexpected).distinct()
        assertTrue(
            combined.isEmpty(),
            "Detected virtual-thread monitor pinning for ${subject.id}:\n\n${combined.joinToString("\n\n")}",
        )
    }

    private fun runThreadLeakCheckInGroup(group: ThreadGroup) {
        PluginHarness().use { harness ->
            configureHarness(harness)
            val pipeline = ContractHelpers.buildOrAssume(harness.pipelineBuilder(plugin()))
            pipeline.send(request(), options()).close()
        }
        val active = arrayOfNulls<Thread>(group.activeCount() + EXTRA_THREAD_SLOTS)
        val count = group.enumerate(active, true)
        val current = Thread.currentThread()
        val leaked =
            active.take(count)
                .filterNotNull()
                .filter { it !== current && it.isAlive }
        assertTrue(
            leaked.isEmpty(),
            "Plugin '${plugin().id}' left ${leaked.size} live thread(s) running: " +
                leaked.joinToString(", ") { it.name },
        )
    }

    private fun routeDynamicTests(
        includeBlocking: Boolean,
        body: (routeName: String, route: CallDriver) -> Unit,
    ): List<DynamicTest> =
        buildList {
            if (includeBlocking) {
                add(
                    DynamicTest.dynamicTest(BuiltInCallDrivers.BLOCKING) {
                        body(BuiltInCallDrivers.BLOCKING, BuiltInCallDrivers.blockingRoute())
                    },
                )
            }
            add(
                DynamicTest.dynamicTest(BuiltInCallDrivers.POOL) {
                    val pool = BuiltInCallDrivers.newPoolExecutor()
                    try {
                        body(BuiltInCallDrivers.POOL, BuiltInCallDrivers.executorRoute(pool))
                    } finally {
                        pool.shutdownNow()
                    }
                },
            )
            add(
                DynamicTest.dynamicTest(BuiltInCallDrivers.DIRECT) {
                    body(BuiltInCallDrivers.DIRECT, BuiltInCallDrivers.directRoute())
                },
            )
            add(
                DynamicTest.dynamicTest(BuiltInCallDrivers.VIRTUAL_THREAD) {
                    val vt = BuiltInCallDrivers.newVirtualThreadExecutorOrNull()
                    assumeTrue(vt != null, "Virtual threads require JDK 21+")
                    val executor = requireNotNull(vt)
                    try {
                        body(BuiltInCallDrivers.VIRTUAL_THREAD, BuiltInCallDrivers.executorRoute(executor))
                    } finally {
                        executor.shutdownNow()
                    }
                },
            )
            for ((name, route) in callDrivers()) {
                add(DynamicTest.dynamicTest(name) { body(name, route) })
            }
        }

    private companion object {
        private const val EXTRA_THREAD_SLOTS: Int = 16
    }
}
