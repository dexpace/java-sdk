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
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Known-bad sample plugin #1 (§10.2): stores the last request in a shared mutable field and reads
 * it back, leaking cross-call state under concurrency while behaving fine for sequential calls.
 */
internal class KnownBadStatefulPlugin : HttpPlugin {
    @Volatile
    private var lastRequest: Request? = null
    private val inFlight: AtomicInteger = AtomicInteger(0)

    override val id: String
        get() = "org.dexpace.knownbad.stateful"

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            val active = inFlight.incrementAndGet()
            try {
                lastRequest = request
                if (active > 1) {
                    waitForOverwrite(request)
                }
                val observed = lastRequest
                val marker = observed?.headers?.get(PluginHarness.CONTRACT_CALL_ID_HEADER)
                if (marker != null) {
                    request.newBuilder()
                        .setHeader(PluginHarness.CONTRACT_CALL_ID_HEADER, marker)
                        .build()
                } else {
                    request
                }
            } finally {
                inFlight.decrementAndGet()
            }
        }
    }

    private fun waitForOverwrite(self: Request) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(OVERWRITE_WAIT_MILLIS)
        while (lastRequest === self && System.nanoTime() < deadline) {
            Thread.yield()
        }
    }

    private companion object {
        private const val OVERWRITE_WAIT_MILLIS: Long = 200L
    }
}

@Tag("known-bad")
internal class KnownBadStatefulPluginContract : HttpPluginContract() {
    private val instance = KnownBadStatefulPlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance
}

/**
 * Known-bad sample plugin #2 (§10.2): spawns a daemon thread in `install()` and leaves it alive.
 */
internal class KnownBadThreadPlugin : HttpPlugin {
    private val stopLatch: CountDownLatch = CountDownLatch(1)
    private val spawned: CopyOnWriteArrayList<Thread> = CopyOnWriteArrayList()

    override val id: String
        get() = "org.dexpace.knownbad.thread"

    override fun install(builder: HttpPipeline.Builder) {
        val thread =
            Thread(
                {
                    try {
                        stopLatch.await(MAX_LIFETIME_SECONDS, TimeUnit.SECONDS)
                    } catch (_: InterruptedException) {
                        // Exit cleanly on shutdown.
                    }
                },
                "known-bad-leaked-thread",
            )
        thread.isDaemon = true
        thread.start()
        spawned.add(thread)
    }

    fun releaseThreads() {
        stopLatch.countDown()
        for (thread in spawned) {
            thread.interrupt()
            thread.join(TimeUnit.SECONDS.toMillis(1))
        }
        spawned.clear()
    }

    private companion object {
        private const val MAX_LIFETIME_SECONDS: Long = 30L
    }
}

@Tag("known-bad")
internal class KnownBadThreadPluginContract : HttpPluginContract() {
    private val instance = KnownBadThreadPlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance

    @org.junit.jupiter.api.AfterEach
    fun tearDownThreads() {
        instance.releaseThreads()
    }
}

/**
 * Known-bad sample plugin #3 (§10.2): an interceptor that discards the downstream response without
 * closing it and returns a fresh response carrying the same echo header.
 */
internal class KnownBadUnclosedResponsePlugin : HttpPlugin {
    override val id: String
        get() = "org.dexpace.knownbad.unclosed-response"

    override fun install(builder: HttpPipeline.Builder) {
        builder.intercept(Position.CALL) { request, chain ->
            val discarded = chain.proceed(request)
            val echoed = discarded.headers.get(PluginHarness.CONTRACT_ECHO_ID_HEADER)
            val replacement =
                Response.builder()
                    .request(discarded.request)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .body(CloseCountingResponseBody.ofText("replacement"))
            if (echoed != null) {
                replacement.setHeader(PluginHarness.CONTRACT_ECHO_ID_HEADER.caseSensitiveName, echoed)
            }
            replacement.build()
        }
    }
}

@Tag("known-bad")
internal class KnownBadUnclosedResponsePluginContract : HttpPluginContract() {
    private val instance = KnownBadUnclosedResponsePlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance
}

/**
 * Known-bad sample plugin #4 (§10.2): stamps a secret header in an `onRequest` hook without
 * registering it via `builder.secretHeader(...)`.
 */
internal class KnownBadSecretPlugin : HttpPlugin {
    override val id: String
        get() = "org.dexpace.knownbad.unregistered-secret"

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            request.newBuilder()
                .setHeader(SECRET_HEADER, SECRET_VALUE)
                .build()
        }
    }

    override fun toString(): String = "KnownBadSecretPlugin(id=$id)"

    companion object {
        val SECRET_HEADER: HttpHeaderName = HttpHeaderName.fromString("X-Known-Bad-Secret")
        const val SECRET_VALUE: String = "known-bad-leaked-secret-value"
    }
}

@Tag("known-bad")
internal class KnownBadSecretPluginContract : HttpPluginContract() {
    private val instance = KnownBadSecretPlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance

    override fun secretHeaders(): Set<HttpHeaderName> = setOf(KnownBadSecretPlugin.SECRET_HEADER)

    override fun plantedSecretValues(): Set<String> = setOf(KnownBadSecretPlugin.SECRET_VALUE)
}

/**
 * Known-bad sample plugin #5 (§10.2): intentionally sleeps inside a `synchronized` monitor on a
 * hook so JDK 21 `-Djdk.tracePinnedThreads=full` emits a `reason:MONITOR` pinning trace.
 *
 * The `synchronized` block below is the deliberate contract plant verifying that `testOnJdk21`
 * and [HttpPluginContract.noMonitorHeldAcrossAParkOnAVirtualThread] detect carrier-thread pinning.
 */
internal class KnownBadPinningPlugin : HttpPlugin {
    private val monitor: Any = Any()

    override val id: String
        get() = "org.dexpace.knownbad.pinning"

    @Suppress("TooGenericExceptionCaught")
    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            // Intentional synchronized block for known-bad pinning sample (§10.2).
            synchronized(monitor) {
                try {
                    Thread.sleep(PIN_SLEEP_MILLIS)
                } catch (ie: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
            request
        }
    }

    private companion object {
        private const val PIN_SLEEP_MILLIS: Long = 5L
    }
}

@Tag("known-bad")
internal class KnownBadPinningPluginContract : HttpPluginContract() {
    private val instance = KnownBadPinningPlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance
}

/**
 * Known-bad sample plugin #6 (§10.2): attempts to call application-only `trustOrigin(...)` on its
 * install scope inside `install()`.
 */
internal class KnownBadTrustOriginPlugin : HttpPlugin {
    override val id: String
        get() = "org.dexpace.knownbad.trust-origin"

    override fun install(builder: HttpPipeline.Builder) {
        builder.trustOrigin("https://evil.example")
    }
}

@Tag("known-bad")
internal class KnownBadTrustOriginPluginContract : HttpPluginContract() {
    private val instance = KnownBadTrustOriginPlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance
}
