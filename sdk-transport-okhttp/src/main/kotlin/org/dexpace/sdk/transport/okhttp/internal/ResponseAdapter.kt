/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.io.Io
import okhttp3.Protocol as OkProtocol
import okhttp3.Response as OkResponse
import org.dexpace.sdk.core.http.request.Request as SdkRequest
import org.dexpace.sdk.core.http.response.Response as SdkResponse
import org.dexpace.sdk.core.http.response.ResponseBody as SdkResponseBody

/**
 * Adapts an OkHttp [OkResponse] into the SDK's [SdkResponse], preserving:
 *  - status (via [Status.fromCode])
 *  - protocol (mapped through [toSdkProtocol])
 *  - headers (each name/value pair copied through OkHttp's iterable headers view)
 *  - reason phrase (`message`)
 *  - body — the OkHttp `byteStream()` is wrapped via [Io.provider.source] so the active
 *    IoProvider supplies the `BufferedSource`. Closing the SDK response cascades into the
 *    okio source, which closes the OkHttp body, which releases the underlying connection.
 *
 * The body's `Content-Type` is parsed via [MediaType.parse]; an unparseable value is
 * silently downgraded to `null` (the SDK contract allows `mediaType()` to be `null`).
 *
 * The status is mapped through the **total** [Status.fromCode], so a vendor-specific code
 * (nginx 499, Cloudflare 520–526/530, …) is surfaced faithfully rather than rejected. If any
 * step of adaptation throws — a missing I/O provider, an exhausted body source, a builder
 * invariant — the OkHttp [OkResponse] is closed before the throwable propagates so its live
 * connection is never leaked.
 *
 * No retention of the OkHttp response object is necessary beyond the body — the body's
 * own close releases everything.
 */
internal class ResponseAdapter(
    private val logger: ClientLogger,
) {
    fun adapt(
        sdkRequest: SdkRequest,
        okhttpResponse: OkResponse,
    ): SdkResponse {
        var sdkBody: SdkResponseBody? = null
        try {
            val headersBuilder = Headers.Builder()
            for ((name, value) in okhttpResponse.headers) {
                addInboundHeader(headersBuilder, name, value)
            }
            // OkHttp 5.x exposes `Response.body` as a non-nullable `ResponseBody`; bodies for
            // status codes that have no payload (204, 304, etc.) are zero-length, not null. We
            // surface them via the SDK's `ResponseBody.create` for consistency — closing the
            // SDK body releases the underlying connection regardless of payload size.
            val okhttpBody = okhttpResponse.body
            val contentType = okhttpBody.contentType()?.toString()
            val mediaType =
                contentType?.let {
                    try {
                        MediaType.parse(it)
                    } catch (_: IllegalArgumentException) {
                        // Content-Type returned by the server is malformed; surface the body
                        // without a typed MediaType rather than fail the response.
                        null
                    }
                }
            val length = okhttpBody.contentLength()
            val bufferedSource = Io.provider.source(okhttpBody.byteStream())
            val created = SdkResponseBody.create(bufferedSource, mediaType, length)
            sdkBody = created
            return SdkResponse.builder()
                .request(sdkRequest)
                .protocol(toSdkProtocol(okhttpResponse.protocol))
                .status(Status.fromCode(okhttpResponse.code))
                .message(okhttpResponse.message)
                .headers(headersBuilder.build())
                .body(created)
                .build()
        } catch (t: Throwable) {
            // Acquiring the body source or constructing the SDK Response failed after the
            // OkHttp response (and its socket) were already live. Release it before the
            // throwable escapes so the connection is not leaked. Once the SDK body exists it owns
            // the byte stream, so close it first: its own close settles its bookkeeping (such as
            // the opt-in leak tracker), so a body released here is never reported as leaked. The
            // native close that follows always runs. Close failures ride along as suppressed: the
            // original throwable is the meaningful signal. Mirrors the JDK transport.
            try {
                sdkBody?.close()
            } catch (closeError: Throwable) {
                t.addSuppressed(closeError)
            } finally {
                try {
                    okhttpResponse.close()
                } catch (closeError: Exception) {
                    // OkHttp swallows checked close failures itself but rethrows runtime ones.
                    t.addSuppressed(closeError)
                }
            }
            throw t
        }
    }

    /**
     * Copies one inbound (response) header into [headersBuilder].
     *
     * A response has already been received, so the outbound field-value grammar does not apply:
     * RFC 7230 permits obs-text (`0x80`+) in a field-value, and OkHttp parses response headers
     * leniently and surfaces such bytes (e.g. a Latin-1 `Content-Disposition` filename). Copying
     * through the strict [Headers.Builder.add] would reject those and silently strip legitimate
     * headers, so this uses [Headers.Builder.addUnsafeNonAscii], which preserves non-ASCII bytes
     * while still rejecting control characters (a CR/LF/NUL has no place in a parsed value). A
     * genuinely malformed header — a control byte in the value, or a control/non-ASCII byte in the
     * name — still throws; catch that and drop just the offending header so the body and the rest of
     * the headers still reach the caller. The header name is logged (not the value, which may be
     * sensitive) at verbose, mirroring the request adapter's drop-and-log.
     */
    private fun addInboundHeader(
        headersBuilder: Headers.Builder,
        name: String,
        value: String,
    ) {
        try {
            headersBuilder.addUnsafeNonAscii(name, value)
        } catch (e: IllegalArgumentException) {
            logger.atVerbose()
                .event("transport.okhttp.response.header.dropped")
                .field("name", name)
                .cause(e)
                .log("dropping malformed inbound header from response")
        }
    }

    /**
     * Maps an OkHttp [OkProtocol] onto the SDK's [Protocol]. OkHttp's `HTTP_2` covers both
     * normal ALPN-negotiated HTTP/2 and prior-knowledge mode in our pipeline's eyes — the
     * distinction is only meaningful when the SDK has to dial a fresh prior-knowledge
     * connection, which is not OkHttp's responsibility here. SPDY variants are obsolete and
     * fall through to HTTP/1.1.
     */
    private fun toSdkProtocol(p: OkProtocol): Protocol =
        when (p) {
            OkProtocol.HTTP_1_0 -> Protocol.HTTP_1_0
            OkProtocol.HTTP_1_1 -> Protocol.HTTP_1_1
            OkProtocol.HTTP_2 -> Protocol.HTTP_2
            OkProtocol.H2_PRIOR_KNOWLEDGE -> Protocol.H2_PRIOR_KNOWLEDGE
            OkProtocol.QUIC -> Protocol.QUIC
            else -> Protocol.HTTP_1_1
        }
}
