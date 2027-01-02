/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.config.Clock
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualScheduler
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class InstallScopeTest {
    @Test
    fun `SD-35 deciding input installs P1(requires P2), P3, P2 in Kahn order P3, P2, P1`() {
        val installed = ArrayList<String>()
        val p1 =
            object : HttpPlugin {
                override val id: String = "acme.p1"
                override val requiredPlugins: Set<String> = setOf("acme.p2")

                override fun install(builder: HttpPipeline.Builder) {
                    installed.add(id)
                }
            }
        val p3 =
            object : HttpPlugin {
                override val id: String = "acme.p3"

                override fun install(builder: HttpPipeline.Builder) {
                    installed.add(id)
                }
            }
        val p2 =
            object : HttpPlugin {
                override val id: String = "acme.p2"

                override fun install(builder: HttpPipeline.Builder) {
                    installed.add(id)
                }
            }

        HttpPipeline.builder(FakeHttpTransport())
            .install(p1)
            .install(p3)
            .install(p2)
            .build()

        assertEquals(listOf("acme.p3", "acme.p2", "acme.p1"), installed)
    }

    @Test
    fun `every application-only method throws IllegalStateException inside install naming plugin and method`() {
        val dummyPlugin =
            object : HttpPlugin {
                override val id: String = "acme.other"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val directExecutor = Executor { it.run() }
        val scheduler = ManualScheduler()
        val appOnlyCalls: List<Pair<String, (HttpPipeline.Builder) -> Unit>> =
            listOf(
                "defaults" to { b -> b.defaults(RequestOptions.EMPTY) },
                "executor" to { b -> b.executor(directExecutor) },
                "scheduler" to { b -> b.scheduler(scheduler) },
                "clock" to { b -> b.clock(Clock.SYSTEM) },
                "install" to { b -> b.install(dummyPlugin) },
                "remove" to { b -> b.remove("acme.other") },
                "build" to { b -> b.build() },
            )

        val appBuilder = HttpPipeline.builder(FakeHttpTransport())
        for ((methodName, invocation) in appOnlyCalls) {
            val pluginId = "acme.bad.$methodName"
            val scopeRef = AtomicReference<HttpPipeline.Builder>()
            val plugin =
                object : HttpPlugin {
                    override val id: String = pluginId

                    override fun install(builder: HttpPipeline.Builder) {
                        scopeRef.set(builder)
                        assertNotSame(appBuilder, builder, "install() must receive a dedicated scope builder")
                        val ex = assertFailsWith<IllegalStateException> { invocation(builder) }
                        assertTrue(
                            ex.message!!.contains(pluginId),
                            "Error for $methodName must name plugin id '$pluginId': ${ex.message}",
                        )
                        assertTrue(
                            ex.message!!.contains(methodName),
                            "Error for $methodName must name method '$methodName': ${ex.message}",
                        )
                    }
                }
            appBuilder.install(plugin).build()
            appBuilder.remove(pluginId)
            assertNotSame(appBuilder, scopeRef.get())
        }
    }

    @Test
    fun `addSecretQueryParameter rejects a blank name inside install as on the application builder`() {
        // PLUG-17: the install scope's addSecretQueryParameter works as the application builder's,
        // so the blank name it rejects there fails the build when a plugin registers it.
        val appFailure =
            assertFailsWith<IllegalArgumentException> {
                HttpPipeline.builder(FakeHttpTransport()).addSecretQueryParameter(" ")
            }
        assertEquals("addSecretQueryParameter name must not be blank", appFailure.message)

        val plugin =
            object : HttpPlugin {
                override val id: String = "acme.blank.secret"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.addSecretQueryParameter(" ")
                }
            }
        val scopeFailure =
            assertFailsWith<IllegalArgumentException> {
                HttpPipeline.builder(FakeHttpTransport()).install(plugin).build()
            }
        assertEquals("addSecretQueryParameter name must not be blank", scopeFailure.message)
    }

    @Test
    fun `retained install scope rejects every method after install returns even from another thread`() {
        val leakedScope = AtomicReference<HttpPipeline.Builder>()
        val pluginId = "acme.leaker"
        val leaker =
            object : HttpPlugin {
                override val id: String = pluginId

                override fun install(builder: HttpPipeline.Builder) {
                    leakedScope.set(builder)
                    builder.onRequest(Position.CALL) { req, _ ->
                        req.newBuilder().addHeader("X-Leaker", "valid").build()
                    }
                }
            }

        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .addHeader("X-Seen", req.headers.get("X-Leaker") ?: "none")
                    .addHeader("X-Late", req.headers.get("X-Late") ?: "none")
                    .build()
            }
        val appBuilder = HttpPipeline.builder(transport).install(leaker)
        appBuilder.build()

        val scope = leakedScope.get()
        assertNotSame(appBuilder, scope)

        val dummyPlugin =
            object : HttpPlugin {
                override val id: String = "acme.injected"

                override fun install(builder: HttpPipeline.Builder) {
                    // no-op
                }
            }
        val directExecutor = Executor { it.run() }
        val scheduler = ManualScheduler()
        val allCalls: List<Pair<String, (HttpPipeline.Builder) -> Unit>> =
            listOf(
                "onRequest" to { b ->
                    b.onRequest(Position.CALL) { req, _ -> req.newBuilder().addHeader("X-Late", "bad").build() }
                },
                "onResponse" to { b -> b.onResponse(Position.CALL) { resp, _ -> resp } },
                "onFailure" to { b -> b.onFailure(Position.CALL) { err, _ -> err } },
                "intercept" to { b -> b.intercept(Position.CALL) { req, chain -> chain.proceed(req) } },
                "configureSlot" to { b -> b.configureSlot(SlotKind.REDIRECT, null) },
                "configureCallSpan" to { b -> b.configureCallSpan(null) },
                "configureEventRedaction" to { b -> b.configureEventRedaction(emptySet(), emptySet()) },
                "defaults" to { b -> b.defaults(RequestOptions.EMPTY) },
                "executor" to { b -> b.executor(directExecutor) },
                "scheduler" to { b -> b.scheduler(scheduler) },
                "clock" to { b -> b.clock(Clock.SYSTEM) },
                "install" to { b -> b.install(dummyPlugin) },
                "remove" to { b -> b.remove(pluginId) },
                "build" to { b -> b.build() },
            )

        val failures = ArrayList<String>()
        val thread =
            Thread {
                for ((name, call) in allCalls) {
                    try {
                        call(scope)
                        failures.add("$name did not throw")
                    } catch (e: IllegalStateException) {
                        if (!e.message.orEmpty().contains(pluginId) || !e.message.orEmpty().contains(name)) {
                            failures.add("$name threw wrong message: ${e.message}")
                        }
                    } catch (t: Throwable) {
                        failures.add("$name threw unexpected ${t.javaClass.name}: ${t.message}")
                    }
                }
            }
        thread.start()
        thread.join(5_000)
        assertTrue(!thread.isAlive, "Background thread must finish")
        assertTrue(failures.isEmpty(), "Kept scope failures:\n${failures.joinToString("\n")}")

        // Subsequent build on the application builder is unaffected
        val nextPipeline = appBuilder.build()
        val req = Request.builder().method(Method.GET).url(URL("https://api.example/check")).build()
        nextPipeline.send(req).use { resp ->
            assertEquals("valid", resp.headers.get("X-Seen"))
            assertEquals("none", resp.headers.get("X-Late"))
        }
    }

    @Test
    fun `reserved dexpace id fails build without running install`() {
        val ran = AtomicInteger(0)
        val spoofed =
            object : HttpPlugin {
                override val id: String = "dexpace.custom"

                override fun install(builder: HttpPipeline.Builder) {
                    ran.incrementAndGet()
                }
            }
        val ex =
            assertFailsWith<IllegalStateException> {
                HttpPipeline.builder(FakeHttpTransport()).install(spoofed).build()
            }
        assertTrue(ex.message!!.contains("dexpace.custom"))
        assertEquals(0, ran.get(), "Reserved-id plugin must not execute install()")
    }

    @Test
    fun `remove deletes installed plugin and ignores absent id, same instance installed twice leaves one entry`() {
        val count = AtomicInteger(0)
        val p1 =
            object : HttpPlugin {
                override val id: String = "acme.once"

                override fun install(builder: HttpPipeline.Builder) {
                    count.incrementAndGet()
                    builder.onRequest(Position.CALL) { req, _ ->
                        req.newBuilder().addHeader("X-Once", "1").build()
                    }
                }
            }
        val p2 =
            object : HttpPlugin {
                override val id: String = "acme.removable"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ ->
                        req.newBuilder().addHeader("X-Removable", "yes").build()
                    }
                }
            }

        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .addHeader("X-Once-Count", req.headers.values("X-Once").size.toString())
                    .addHeader("X-Removable", req.headers.get("X-Removable") ?: "absent")
                    .build()
            }

        val pipeline =
            HttpPipeline.builder(transport)
                .install(p1)
                .install(p2)
                .install(p1) // idempotent repeat
                .remove("acme.neverInstalled") // no-op
                .remove("acme.removable")
                .build()

        assertEquals(1, count.get(), "Same instance installed twice must invoke install() once per build")
        val req = Request.builder().method(Method.GET).url(URL("https://api.example/idem")).build()
        pipeline.send(req).use { resp ->
            assertEquals("1", resp.headers.get("X-Once-Count"))
            assertEquals("absent", resp.headers.get("X-Removable"))
        }
    }

    @Test
    fun `newBuilder shares plugin instances, re-runs install with fresh scope, and leaves original unchanged`() {
        val installCount = AtomicInteger(0)
        val seenScopes = ArrayList<HttpPipeline.Builder>()
        val basePlugin =
            object : HttpPlugin {
                override val id: String = "acme.base"

                override fun install(builder: HttpPipeline.Builder) {
                    installCount.incrementAndGet()
                    seenScopes.add(builder)
                    builder.onRequest(Position.CALL) { req, _ ->
                        req.newBuilder().addHeader("X-Base", "yes").build()
                    }
                }
            }
        val extraPlugin =
            object : HttpPlugin {
                override val id: String = "acme.extra"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ ->
                        req.newBuilder().addHeader("X-Extra", "yes").build()
                    }
                }
            }

        val transport = FakeHttpTransport()
        val p1 = HttpPipeline.builder(transport).install(basePlugin).build()
        val p1DescribeBefore = p1.describe()
        assertEquals(1, installCount.get())

        val p2 = p1.newBuilder().install(extraPlugin).build()
        assertEquals(2, installCount.get(), "Derived build() must re-run shared plugin's install() once")
        assertNotSame(seenScopes[0], seenScopes[1], "Derived build() must hand a fresh scope")
        assertEquals(p1DescribeBefore, p1.describe(), "Original pipeline's describe() must remain unchanged")
        assertTrue(p2.describe().contains("acme.extra"))
        assertTrue(!p1.describe().contains("acme.extra"))
    }

    @Test
    fun `XCUT-11 shared plugin instance runs concurrently across many threads without cross-talk`() {
        val echoPlugin =
            object : HttpPlugin {
                override val id: String = "acme.echo"

                override fun install(builder: HttpPipeline.Builder) {
                    builder.onRequest(Position.CALL) { req, _ ->
                        val token = req.headers.get("X-Token") ?: ""
                        req.newBuilder().addHeader("X-Echo", "echo:$token").build()
                    }
                }
            }
        val transport =
            FakeHttpTransport().respond { req, _ ->
                Response.builder()
                    .request(req)
                    .status(Status.OK)
                    .protocol(Protocol.HTTP_1_1)
                    .addHeader("X-Echo", req.headers.get("X-Echo") ?: "")
                    .build()
            }
        val pipeline = HttpPipeline.builder(transport).install(echoPlugin).build()

        val threads = 16
        val perThread = 50
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val done = CountDownLatch(threads)
        val firstFailure = AtomicReference<Throwable>()
        try {
            for (t in 0 until threads) {
                pool.execute {
                    try {
                        start.await()
                        for (i in 0 until perThread) {
                            val token = "t$t-r$i"
                            val req =
                                Request.builder()
                                    .method(Method.GET)
                                    .url(URL("https://api.example/c/$token"))
                                    .addHeader("X-Token", token)
                                    .build()
                            pipeline.send(req).use { resp ->
                                assertEquals("echo:$token", resp.headers.get("X-Echo"))
                            }
                        }
                    } catch (e: Throwable) {
                        firstFailure.compareAndSet(null, e)
                    } finally {
                        done.countDown()
                    }
                }
            }
            start.countDown()
            assertTrue(done.await(15, TimeUnit.SECONDS), "Concurrent test timed out")
            firstFailure.get()?.let { throw it }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `application builder rejects internal slot, call-span, and event-redaction configuration`() {
        val builder = HttpPipeline.builder(FakeHttpTransport())
        assertFailsWith<IllegalStateException> { builder.configureSlot(SlotKind.REDIRECT, null) }
        assertFailsWith<IllegalStateException> { builder.configureCallSpan(null) }
        assertFailsWith<IllegalStateException> { builder.configureEventRedaction(emptySet(), emptySet()) }
    }
}
