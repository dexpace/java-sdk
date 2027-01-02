/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.plugin.testing

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.HttpTransport
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.plugins.Redirect
import org.dexpace.sdk.core.http.pipeline.plugins.Retry
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.testing.CloseCountingResponseBody
import org.dexpace.sdk.core.testing.FakeHttpTransport
import org.dexpace.sdk.core.testing.ManualClock
import org.dexpace.sdk.core.testing.ManualScheduler
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.util.concurrent.CompletionStage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Deterministic test harness for driving an [HttpPlugin] through an [HttpPipeline] over a scripted
 * [FakeHttpTransport], [ManualClock], and coupled [ManualScheduler], while tracking every produced
 * response body so tests can assert exact close-once ownership (SD-76, §6.15).
 */
public class PluginHarness
    @JvmOverloads
    constructor(
        nonBlockingTransport: Boolean = false,
    ) : AutoCloseable {
        /** Scripted transport receiving every pipeline dispatch. */
        public val transport: FakeHttpTransport = FakeHttpTransport(nonBlocking = nonBlockingTransport)

        /** Deterministic clock installed on every pipeline created by [pipelineBuilder]. */
        public val clock: ManualClock = ManualClock(DEFAULT_START_INSTANT)

        /** Manual scheduler coupled to [clock] and installed on every pipeline created by [pipelineBuilder]. */
        public val scheduler: ManualScheduler = ManualScheduler(clock)

        private val trackedBodies: CopyOnWriteArrayList<TrackedCloseCount> = CopyOnWriteArrayList()

        private val trackingTransport: HttpTransport =
            if (nonBlockingTransport) {
                AsyncTrackingHttpTransport(transport, trackedBodies)
            } else {
                TrackingHttpTransport(transport, trackedBodies)
            }

        /**
         * Returns an [HttpPipeline.Builder] wired to [transport], [clock], and [scheduler], with the
         * default `Redirect` and `Retry` plugins cleared and [plugins] installed in order.
         */
        public fun pipelineBuilder(vararg plugins: HttpPlugin): HttpPipeline.Builder =
            HttpPipeline.builder(trackingTransport)
                .remove(Redirect.ID)
                .remove(Retry.ID)
                .clock(clock)
                .scheduler(scheduler)
                .apply { plugins.forEach { install(it) } }

        /**
         * Asserts that every response body produced through [pipelineBuilder] in this harness has been
         * closed exactly once (`closeCount == 1`).
         */
        public fun assertEveryResponseClosedOnce() {
            for ((index, tracked) in trackedBodies.withIndex()) {
                assertEquals(
                    1,
                    tracked.closeCount,
                    "Expected response #$index (${tracked.label}) to be closed exactly once, " +
                        "but closeCount was ${tracked.closeCount}",
                )
            }
        }

        /** Releases the harness's [scheduler] and [transport]. Idempotent. */
        override fun close() {
            scheduler.close()
            transport.close()
        }

        internal companion object {
            val CONTRACT_CALL_ID_HEADER: HttpHeaderName = HttpHeaderName.of("X-Contract-Call-Id")
            val CONTRACT_ECHO_ID_HEADER: HttpHeaderName = HttpHeaderName.of("X-Contract-Echo-Id")
            private val DEFAULT_START_INSTANT: Instant = Instant.parse("2026-01-01T00:00:00Z")
        }
    }

internal interface TrackedCloseCount {
    val label: String
    val closeCount: Int
}

internal class CloseCountingResponseBodyWrapper(
    private val delegate: ResponseBody,
) : ResponseBody(), TrackedCloseCount {
    private val closes = AtomicInteger(0)

    override val label: String
        get() = delegate.javaClass.simpleName.ifEmpty { "ResponseBody" }

    override val closeCount: Int
        get() = closes.get()

    override fun mediaType(): MediaType? = delegate.mediaType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun source(): BufferedSource = delegate.source()

    @Throws(IOException::class)
    override fun close() {
        closes.incrementAndGet()
        delegate.close()
    }
}

private class DirectTrackedBody(
    private val body: CloseCountingResponseBody,
) : TrackedCloseCount {
    override val label: String
        get() = "CloseCountingResponseBody"

    override val closeCount: Int
        get() = body.closeCount
}

/**
 * Blocking wrapper over [FakeHttpTransport] that deliberately inherits [HttpTransport.executeAsync]
 * without overriding it and delegates [HttpTransport.isNonBlocking] to [delegate], so blocking
 * harnesses are classified as blocking.
 */
private open class TrackingHttpTransport(
    protected val delegate: FakeHttpTransport,
    private val trackedBodies: CopyOnWriteArrayList<TrackedCloseCount>,
) : HttpTransport {
    @Throws(IOException::class)
    override fun execute(
        request: Request,
        call: Call,
    ): Response = wrapResponse(request, delegate.execute(request, call))

    override fun isNonBlocking(): Boolean = delegate.isNonBlocking()

    override fun canSend(url: URL): Boolean = delegate.canSend(url)

    override fun close() {
        delegate.close()
    }

    protected fun wrapResponse(
        request: Request,
        response: Response,
    ): Response {
        val marker = request.headers.get(PluginHarness.CONTRACT_CALL_ID_HEADER)
        val existingBody = response.body
        val updatedBody =
            when (existingBody) {
                org.dexpace.sdk.core.http.response.ResponseBody.EMPTY -> existingBody
                is CloseCountingResponseBody -> existingBody.also { trackedBodies.add(DirectTrackedBody(it)) }
                is CloseCountingResponseBodyWrapper -> existingBody.also { trackedBodies.add(it) }
                else -> CloseCountingResponseBodyWrapper(existingBody).also { trackedBodies.add(it) }
            }
        val echoMarker = marker?.takeIf { response.headers.get(PluginHarness.CONTRACT_ECHO_ID_HEADER) == null }
        val needsBodyReplace = updatedBody !== existingBody
        if (echoMarker == null && !needsBodyReplace) {
            return response
        }
        val builder = response.newBuilder()
        if (needsBodyReplace) {
            builder.body(updatedBody)
        }
        if (echoMarker != null) {
            builder.setHeader(PluginHarness.CONTRACT_ECHO_ID_HEADER.rawName, echoMarker)
        }
        return builder.build()
    }
}

/** Non-blocking [TrackingHttpTransport] variant used only when [PluginHarness] enables async mode. */
private class AsyncTrackingHttpTransport(
    delegate: FakeHttpTransport,
    trackedBodies: CopyOnWriteArrayList<TrackedCloseCount>,
) : TrackingHttpTransport(delegate, trackedBodies) {
    override fun executeAsync(
        request: Request,
        call: Call,
    ): CompletionStage<Response>? =
        delegate.executeAsync(request, call)?.thenApply { response ->
            wrapResponse(request, response)
        }
}
