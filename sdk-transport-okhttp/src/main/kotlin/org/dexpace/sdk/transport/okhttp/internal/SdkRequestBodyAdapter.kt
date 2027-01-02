/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okio.BufferedSink
import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.client.RetryClassifiable
import org.dexpace.sdk.core.client.TransportFailures
import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.errors.CallTimeoutException
import org.dexpace.sdk.core.errors.SdkException
import org.dexpace.sdk.core.errors.TransportException
import org.dexpace.sdk.core.internal.OutboundHeaderPolicy
import org.dexpace.sdk.core.io.Io
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.SocketTimeoutException
import org.dexpace.sdk.core.http.request.RequestBody as SdkRequestBody

/**
 * Bridges an SDK [SdkRequestBody] onto OkHttp's streaming [RequestBody].
 *
 * OkHttp drives the write by calling [writeTo] with an `okio.BufferedSink`. To keep the
 * adapter clear of okio types beyond OkHttp's own SPI, the implementation wraps that sink
 * as a [java.io.OutputStream] (`sink.outputStream()`) and feeds it back through
 * [org.dexpace.sdk.core.io.IoProvider.sink] so the SDK body writes through the active I/O
 * provider's [org.dexpace.sdk.core.io.BufferedSink] surface. Bytes never leave the
 * streaming path — the OutputStream wrapper is a thin shim around the okio sink.
 *
 * [contentLength] is taken straight from the SDK body (`-1` if unknown). [contentType] is the
 * caller's explicit request `Content-Type` header ([explicitContentType]) when one was set,
 * otherwise the SDK body's [org.dexpace.sdk.core.http.common.MediaType]; either way it is parsed
 * via `toString()` → `okhttp3.MediaType`, and an unparseable string returns `null`. Reporting the
 * explicit header here is what keeps it authoritative: OkHttp's `BridgeInterceptor` overwrites the
 * request's `Content-Type` with `body.contentType()` when the latter is non-null, so without this
 * the auto-stamped body media type would silently replace a caller-set vendor `Content-Type`. A
 * `null` return (no explicit header AND no body media type, or an unparseable explicit header)
 * leaves the caller's own header untouched.
 *
 * [isOneShot] mirrors the SDK body's replayability: it returns `true` for a non-replayable
 * body so OkHttp will not re-write it on a connection-failure or auth (401/407) follow-up.
 * A second [writeTo] on a single-use SDK body trips its consume-guard and throws
 * `IllegalStateException`; reporting the body as one-shot lets OkHttp fail the call cleanly
 * instead, leaving retry/replay decisions to the SDK pipeline. Replayable bodies report
 * `false`, so OkHttp may safely retransmit them.
 *
 * Because bytes may already be on the wire when a streamed [writeTo] fails, any [IOException]
 * (or wire-failure [SdkException] from a nested send) thrown during [writeTo] — other than a
 * non-timeout [InterruptedIOException], which passes through as-is — is wrapped in a
 * [NetworkException] with `mayHaveReachedServer = true` and `isRetryable` determined by
 * [TransportFailures]'s classification table and cause chain. Non-I/O failures (such as a
 * serializer's `IllegalStateException`) propagate unchanged (TRANSPORT-18). OkHttp rejects writes
 * past a declared [contentLength] as a non-retryable [NetworkException], but does not remember an
 * over-length rejection that the body's [writeTo] catches and swallows (`#480`).
 */
internal class SdkRequestBodyAdapter(
    private val sdkBody: SdkRequestBody,
    private val explicitContentType: String? = null,
) : RequestBody() {
    override fun contentType(): okhttp3.MediaType? =
        OutboundHeaderPolicy.resolveContentType(explicitContentType, sdkBody.mediaType())?.toMediaTypeOrNull()

    override fun contentLength(): Long = sdkBody.contentLength()

    override fun isOneShot(): Boolean = !sdkBody.isReplayable()

    override fun writeTo(sink: BufferedSink) {
        // OkHttp closes its sink itself once this returns. Closing it earlier ends an HTTP/2 request normally, so a
        // server would take what it received of a failed body of unknown length for the whole one (TRANSPORT-17).
        val sdkSink = Io.provider.sink(CloseShieldOutputStream(sink.outputStream()))
        try {
            sdkBody.writeTo(sdkSink)
            sdkSink.close()
        } catch (io: IOException) {
            throw wrapStreamedBodyIo(io)
        } catch (e: SdkException) {
            val wireIo = extractWireFailure(e) ?: throw e
            throw wrapStreamedBodyIo(wireIo)
        }
    }

    private fun extractWireFailure(error: SdkException): IOException? =
        when (error) {
            is TransportException, is CallTimeoutException, is CallCancelledException -> error.cause as? IOException
            else -> null
        }

    private fun wrapStreamedBodyIo(io: IOException): IOException {
        if (io is InterruptedIOException && io !is SocketTimeoutException) {
            return io
        }
        if (io is NetworkException && io.mayHaveReachedServer) {
            return io
        }
        val classified = TransportFailures.classifyAsync(io, Call.NONE)
        val isRetryable = (classified as? RetryClassifiable)?.isRetryable ?: false
        return NetworkException(
            message = io.message ?: "Request body write failed",
            cause = io,
            isRetryable = isRetryable,
            mayHaveReachedServer = true,
        )
    }

    /**
     * Ignores [close]: a body often closes the stream it writes to, also when its write fails. It does not flush
     * either: that would send the end of the body in a packet of its own, which waits until the server has
     * acknowledged the one before it (some 40 ms with a server that delays its acknowledgements).
     */
    private class CloseShieldOutputStream(target: OutputStream) : FilterOutputStream(target) {
        override fun write(
            b: ByteArray,
            off: Int,
            len: Int,
        ) = out.write(b, off, len)

        override fun close() = Unit
    }
}
