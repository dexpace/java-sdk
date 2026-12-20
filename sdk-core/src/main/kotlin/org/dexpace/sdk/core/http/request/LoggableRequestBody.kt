/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSink
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.core.io.IoProvider
import org.dexpace.sdk.core.io.TeeSink
import java.io.IOException

/**
 * Internal wrapper around a non-replayable [RequestBody] that mirrors the exact bytes written
 * during [writeTo] into a bounded tap buffer while forwarding the full payload to the transport
 * sink (SD-63, BODY-17, BODY-41, #254, #341).
 *
 * ## Stream-consumption safety
 * The wrapped body's `writeTo` is invoked once per call to this wrapper's `writeTo`; the tee
 * splits each write so the transport receives the full stream and the tap retains a bounded
 * preview. If `writeTo` throws partway, [snapshot] returns the bytes mirrored up to the failure.
 *
 * ## Multi-attempt and replayable-rewrite capture sharing (#254)
 * Each call to [writeTo] clears the tap first so retries against a replayable delegate do not
 * accumulate earlier attempts. Calling [toReplayable] on a single-use delegate returns a new
 * `LoggableRequestBody` sharing the **same** underlying capture state, so a transport that calls
 * `toReplayable()` before writing still populates the original wrapper's [snapshot] and
 * [totalBytesWritten].
 *
 * ## Thread-safety
 * Not thread-safe; one writer at a time.
 */
internal class LoggableRequestBody private constructor(
    private val delegate: RequestBody,
    private val capture: CaptureState,
) : RequestBody() {
    internal constructor(
        delegate: RequestBody,
        provider: IoProvider = Io.provider,
        tapLimit: Long = Long.MAX_VALUE,
    ) : this(delegate, CaptureState(provider, tapLimit))

    private class CaptureState(
        val provider: IoProvider,
        val tapLimit: Long,
    ) {
        // Deferred so an unwritten wrapper allocates no Buffer; NONE mode matches the single-writer
        // contract without taking a monitor (Loom rule).
        val tap: Buffer by lazy(LazyThreadSafetyMode.NONE) { provider.buffer() }
        var totalBytesWritten: Long = 0L
    }

    /** Total bytes written to the transport sink on the most recent [writeTo] call. */
    internal val totalBytesWritten: Long
        get() = capture.totalBytesWritten

    override fun mediaType(): MediaType? = delegate.mediaType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun isReplayable(): Boolean = delegate.isReplayable()

    override fun toReplayable(provider: IoProvider): RequestBody =
        if (delegate.isReplayable()) {
            this
        } else {
            // Share the same CaptureState so writing through the replayable rewrite still
            // updates the original wrapper's snapshot and total byte count (SD-63, #254).
            LoggableRequestBody(delegate.toReplayable(provider), capture)
        }

    @Throws(IOException::class)
    override fun writeTo(sink: BufferedSink) {
        capture.tap.clear()
        capture.totalBytesWritten = 0L
        val tee = TeeSink(sink, capture.tap, capture.provider, capture.tapLimit)
        try {
            delegate.writeTo(tee)
        } finally {
            capture.totalBytesWritten = tee.totalBytesWritten
        }
    }

    /**
     * Returns the bytes captured so far. Empty array before [writeTo] has been called.
     *
     * @throws IllegalStateException if the captured size exceeds [Buffer.MAX_BYTE_ARRAY_SIZE].
     */
    internal fun snapshot(): ByteArray = capture.tap.snapshot()

    /**
     * Returns up to [maxBytes] bytes captured so far without disturbing the internal tap buffer.
     * Clamps [maxBytes] to [Buffer.MAX_BYTE_ARRAY_SIZE].
     */
    internal fun snapshot(maxBytes: Int): ByteArray {
        require(maxBytes >= 0) { "maxBytes must be non-negative" }
        val cap = minOf(maxBytes, Buffer.MAX_BYTE_ARRAY_SIZE)
        if (capture.tap.size <= cap) {
            return capture.tap.snapshot()
        }
        return capture.tap.peek().readByteArray(cap.toLong())
    }

    internal companion object {
        @JvmSynthetic
        internal fun bounded(
            delegate: RequestBody,
            provider: IoProvider,
            tapLimit: Long,
        ): LoggableRequestBody = LoggableRequestBody(delegate, provider, tapLimit)
    }
}
