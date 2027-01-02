/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.jdkhttp.internal

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.ResponseAssembly
import org.dexpace.sdk.core.io.Io
import java.io.InputStream
import java.net.http.HttpClient
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.util.concurrent.ScheduledExecutorService
import org.dexpace.sdk.core.http.request.Request as SdkRequest
import org.dexpace.sdk.core.http.response.Response as SdkResponse
import org.dexpace.sdk.core.http.response.ResponseBody as SdkResponseBody

/**
 * Adapts a JDK [HttpResponse]&lt;[InputStream]&gt; into the SDK's [SdkResponse], dropping HTTP/2
 * pseudo-headers (names starting with `:`), decoding obs-text header values as UTF-8 when valid
 * and ISO-8859-1 otherwise (TRANSPORT-40), delegating lenient inbound-header copying,
 * `Content-Type` / `Content-Length` parsing, and close-on-failure cleanup to [ResponseAssembly],
 * and optionally wrapping the body stream in [IdleTimeoutInputStream] when an idle read timeout is
 * configured (SD-104, SD-105).
 */
internal class ResponseAdapter(
    private val logger: ClientLogger,
    private val readTimeoutNanos: Long = 0L,
    private val readTimeoutScheduler: ScheduledExecutorService? = null,
) {
    fun adapt(
        sdkRequest: SdkRequest,
        jdkResponse: HttpResponse<InputStream>,
    ): SdkResponse {
        // java.net.http returns a null body on an unanswered CONNECT 407 (#563, M18).
        val rawBody: InputStream? = jdkResponse.body()
        return ResponseAssembly.adaptOrClose(rawBody) { trackBody ->
            val headersBuilder = Headers.Builder()
            jdkResponse.headers().map().forEach { (name, values) ->
                if (name.startsWith(':')) {
                    return@forEach
                }
                for (value in values) {
                    ResponseAssembly.addInboundHeader(
                        headersBuilder = headersBuilder,
                        name = name,
                        value = decodeFieldValue(value),
                        logger = logger,
                        droppedEvent = "transport.jdkhttp.response.header.dropped",
                    )
                }
            }
            val headers = headersBuilder.build()
            val mediaType = ResponseAssembly.parseContentType(headers.get("Content-Type"))
            val contentLength =
                if (rawBody == null) {
                    0L
                } else {
                    ResponseAssembly.parseContentLength(headers.get("Content-Length"))
                }
            val bodyStream: InputStream =
                when {
                    rawBody == null -> InputStream.nullInputStream()
                    readTimeoutNanos > 0L && readTimeoutScheduler != null ->
                        IdleTimeoutInputStream(
                            InterruptibleInputStream(rawBody),
                            readTimeoutNanos,
                            readTimeoutScheduler,
                        )
                    else -> InterruptibleInputStream(rawBody)
                }
            val bufferedSource = Io.provider.source(bodyStream)
            val created = SdkResponseBody.create(bufferedSource, mediaType, contentLength)
            trackBody(created)
            SdkResponse.builder()
                .request(sdkRequest)
                .protocol(toSdkProtocol(jdkResponse.version()))
                .status(Status.fromCode(jdkResponse.statusCode()))
                .headers(headers)
                .body(created)
                .build()
        }
    }

    private fun toSdkProtocol(v: HttpClient.Version): Protocol =
        when (v) {
            HttpClient.Version.HTTP_1_1 -> Protocol.HTTP_1_1
            HttpClient.Version.HTTP_2 -> Protocol.HTTP_2
        }

    internal companion object {
        private const val ASCII_LIMIT: Int = 0x80

        /**
         * Decodes raw inbound header octets exposed by `java.net.http` as UTF-8 when valid, falling
         * back to ISO-8859-1 otherwise (TRANSPORT-40). Takes the low byte of each character to undo
         * JDK 11's byte-to-char sign extension (`0xE9` -> `U+FFE9`).
         */
        @JvmSynthetic
        internal fun decodeFieldValue(value: String): String {
            if (value.all { it.code < ASCII_LIMIT }) {
                return value
            }
            val octets = ByteArray(value.length) { value[it].code.toByte() }
            return try {
                Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(octets)).toString()
            } catch (_: CharacterCodingException) {
                String(octets, Charsets.ISO_8859_1)
            }
        }
    }
}
