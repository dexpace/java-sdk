/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.request.Method
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.request.RequestBody
import org.dexpace.sdk.core.http.request.RequestOptions
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.io.OkioIoProvider
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import java.net.URL
import java.util.EnumSet
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Known-bad sample plugin #1 (§10.2): stores the last request in a shared mutable field and reads
 * it back, leaking cross-call state under concurrency while behaving fine for sequential calls.
 */
internal class KnownBadStatefulPlugin : HttpPlugin {
    private val lastMarker: AtomicReference<String?> = AtomicReference(null)

    override val id: String
        get() = "org.dexpace.knownbad.stateful"

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            val current = request.headers.get(PluginHarness.CONTRACT_CALL_ID_HEADER)
            if (current == null) {
                request
            } else {
                val previous = lastMarker.getAndSet(current)
                if (previous != null && previous != current) {
                    request.newBuilder()
                        .setHeader(PluginHarness.CONTRACT_CALL_ID_HEADER, previous)
                        .build()
                } else {
                    request
                }
            }
        }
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

    @AfterEach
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
 * Known-bad sample: leaks the downstream response as [KnownBadUnclosedResponsePlugin] does, but
 * only on a call whose options carry its operation name, so only a contract that sends
 * [HttpPluginContract.options] reaches the leak.
 */
internal class KnownBadOptionGatedLeakPlugin : HttpPlugin {
    override val id: String
        get() = "org.dexpace.knownbad.option-gated-leak"

    override fun install(builder: HttpPipeline.Builder) {
        builder.intercept(Position.CALL) { request, chain ->
            if (chain.call.options.operationName != LEAK_OPERATION) {
                return@intercept chain.proceed(request)
            }
            val discarded = chain.proceed(request)
            val replacement =
                Response.builder()
                    .request(discarded.request)
                    .protocol(Protocol.HTTP_1_1)
                    .status(Status.OK)
                    .body(CloseCountingResponseBody.ofText("replacement"))
            discarded.headers.get(PluginHarness.CONTRACT_ECHO_ID_HEADER)?.let {
                replacement.setHeader(PluginHarness.CONTRACT_ECHO_ID_HEADER.caseSensitiveName, it)
            }
            replacement.build()
        }
    }

    companion object {
        const val LEAK_OPERATION: String = "knownbad-leak"
    }
}

@Tag("known-bad")
internal class KnownBadOptionGatedLeakPluginContract : HttpPluginContract() {
    private val instance = KnownBadOptionGatedLeakPlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance

    override fun options(): RequestOptions =
        RequestOptions.builder().operationName(KnownBadOptionGatedLeakPlugin.LEAK_OPERATION).build()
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
 * Known-bad sample plugin: stamps a secret it does not register on each request to an origin other than
 * its own, so it leaks only when the request it sees goes there, as one a redirect made does. The check
 * that re-aims a request does so after this plugin's hook ran, and passes. It sends [attemptBody] of the
 * request's body, the same one by default.
 */
internal class KnownBadRedirectSecretPlugin(
    private val signedMethods: Set<Method> = EnumSet.allOf(Method::class.java),
    private val attemptBody: (RequestBody) -> RequestBody = { it },
) : HttpPlugin {
    override val id: String
        get() = "org.dexpace.knownbad.redirect-secret"

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.ATTEMPT) { request, _ ->
            val attempt = request.newBuilder().body(request.body?.let(attemptBody))
            if (request.url.host != ContractDefaults.defaultRequest().url.host && request.method in signedMethods) {
                attempt.setHeader("X-Known-Bad-Signature", SECRET_VALUE)
            }
            attempt.build()
        }
    }

    override fun toString(): String = "KnownBadRedirectSecretPlugin(id=$id)"

    companion object {
        const val SECRET_VALUE: String = "known-bad-redirect-secret-value"
    }
}

/** Sends a `POST`, which [Redirect] does not follow on a 302 unless told to. */
@Tag("known-bad")
internal open class KnownBadRedirectSecretPluginContract : HttpPluginContract() {
    protected open val instance: HttpPlugin = KnownBadRedirectSecretPlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance

    override fun request(): Request =
        ContractDefaults.defaultRequest().newBuilder()
            .method(Method.POST)
            .body(requestBody())
            .build()

    override fun plantedSecretValues(): Set<String> = setOf(KnownBadRedirectSecretPlugin.SECRET_VALUE)

    protected open fun requestBody(): RequestBody? = null
}

/** Sends its `POST` with a one-shot body, which no redirect that keeps the body can re-send. */
@Tag("known-bad")
internal class KnownBadRedirectSecretOneShotPluginContract : KnownBadRedirectSecretPluginContract() {
    override fun requestBody(): RequestBody = RequestBody.create(Io.provider.source("one-shot".toByteArray()))
}

/** Leaks on a `POST` alone, so a redirect that turned its replayable `POST` into a `GET` would hide the leak. */
@Tag("known-bad")
internal class KnownBadRedirectSecretReplayablePluginContract : KnownBadRedirectSecretPluginContract() {
    override val instance: HttpPlugin = KnownBadRedirectSecretPlugin(setOf(Method.POST))

    override fun requestBody(): RequestBody = RequestBody.create("replayable")
}

/**
 * Leaks on a `POST` alone, and sends its replayable body in a one-shot wrapper, so a redirect chosen by the
 * body that reached the transport, not by the one [Redirect] re-sends, would be a `GET` and hide the leak.
 */
@Tag("known-bad")
internal class KnownBadRedirectSecretWrappedBodyPluginContract : KnownBadRedirectSecretPluginContract() {
    override val instance: HttpPlugin = KnownBadRedirectSecretPlugin(setOf(Method.POST), ::OneShotWrapper)

    override fun requestBody(): RequestBody = RequestBody.create("replayable")
}

/** Forwards to [delegate] without saying it is replayable, as a wrapper that does not override that is not. */
private class OneShotWrapper(
    private val delegate: RequestBody,
) : RequestBody() {
    override fun mediaType(): MediaType? = delegate.mediaType()

    override fun writeTo(sink: BufferedSink) {
        delegate.writeTo(sink)
    }
}

/** Tests the default [Redirect], which does not follow the redirect of a `POST`. */
@Tag("known-bad")
internal class RedirectThatFollowsNoPostContract : KnownBadRedirectSecretPluginContract() {
    override val instance: HttpPlugin = Redirect.builder().build()
}

/**
 * Known-bad sample plugin: appends its secret query parameter under a percent-encoded name
 * (`x%2Dsig` for `x-sig`) without registering it via `builder.secretQueryParameter(...)`, so
 * only a check that decodes query parameter names sees it leak.
 */
internal class KnownBadEncodedQuerySecretPlugin : HttpPlugin {
    override val id: String
        get() = "org.dexpace.knownbad.encoded-query-secret"

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            val separator = if (request.url.query == null) '?' else '&'
            request.newBuilder()
                .url(URL("${request.url.toExternalForm()}$separator$ENCODED_NAME=opaque"))
                .build()
        }
    }

    override fun toString(): String = "KnownBadEncodedQuerySecretPlugin(id=$id)"

    companion object {
        const val SECRET_PARAMETER: String = "x-sig"
        const val ENCODED_NAME: String = "x%2Dsig"
    }
}

@Tag("known-bad")
internal class KnownBadEncodedQuerySecretPluginContract : HttpPluginContract() {
    private val instance = KnownBadEncodedQuerySecretPlugin()

    @BeforeEach
    fun setUpIo() {
        Io.installProvider(OkioIoProvider)
    }

    override fun plugin(): HttpPlugin = instance

    override fun secretQueryParameters(): Set<String> = setOf(KnownBadEncodedQuerySecretPlugin.SECRET_PARAMETER)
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

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            // Intentional synchronized block for known-bad pinning sample (§10.2).
            synchronized(monitor) {
                try {
                    Thread.sleep(PIN_SLEEP_MILLIS)
                } catch (_: InterruptedException) {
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
