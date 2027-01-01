/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import org.dexpace.sdk.core.client.NetworkException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.ResponseAssembly
import org.dexpace.sdk.core.io.Io
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import okhttp3.Protocol as OkProtocol
import okhttp3.Response as OkResponse
import org.dexpace.sdk.core.http.request.Request as SdkRequest
import org.dexpace.sdk.core.http.response.Response as SdkResponse
import org.dexpace.sdk.core.http.response.ResponseBody as SdkResponseBody

/**
 * Adapts an OkHttp [OkResponse] into the SDK's [SdkResponse], unfolding HTTP/1.1 obs-fold
 * continuation entries OkHttp splits into separate header rows, delegating lenient inbound-header
 * copying, `Content-Type` parsing from the unfolded headers, and close-on-failure cleanup to
 * [ResponseAssembly], and wrapping socket read timeouts on body reads into retryable
 * [NetworkException] carrying the [SocketTimeoutException] cause (TRANSPORT-37).
 */
internal class ResponseAdapter(
    private val logger: ClientLogger,
) {
    fun adapt(
        sdkRequest: SdkRequest,
        okhttpResponse: OkResponse,
    ): SdkResponse =
        ResponseAssembly.adaptOrClose(okhttpResponse) { trackBody ->
            val fields = ArrayList<Field>()
            for ((name, value) in okhttpResponse.headers) {
                val previous = fields.lastOrNull()
                if (previous != null && isFoldedLine(name)) {
                    // OkHttp splits a folded line at its first colon when it contains one. Drop
                    // leading whitespace on the name and add nothing after the colon so folded
                    // URLs such as `http://h/x: two` survive intact.
                    previous.appendFold(name, value)
                } else {
                    fields.add(Field(name, value))
                }
            }
            val headersBuilder = Headers.Builder()
            for (field in fields) {
                ResponseAssembly.addInboundHeader(
                    headersBuilder = headersBuilder,
                    name = field.name,
                    value = field.value().trim(' ', '\t'),
                    logger = logger,
                    droppedEvent = "transport.okhttp.response.header.dropped",
                )
            }
            val headers = headersBuilder.build()
            val okhttpBody = okhttpResponse.body
            val mediaType = ResponseAssembly.parseContentType(headers.get("Content-Type"))
            val length = okhttpBody.contentLength()
            val bufferedSource = Io.provider.source(ReadTimeoutTranslatingInputStream(okhttpBody.byteStream()))
            val created = SdkResponseBody.create(bufferedSource, mediaType, length)
            trackBody(created)
            SdkResponse.builder()
                .request(sdkRequest)
                .protocol(toSdkProtocol(okhttpResponse.protocol))
                .status(Status.fromCode(okhttpResponse.code))
                .reasonPhrase(okhttpResponse.message)
                .headers(headers)
                .body(created)
                .build()
        }

    private fun isFoldedLine(name: String): Boolean = name.isEmpty() || name[0] == ' ' || name[0] == '\t'

    private class Field(
        val name: String,
        private val firstValue: String,
    ) {
        private var folded: StringBuilder? = null

        fun appendFold(
            continuationName: String,
            continuationValue: String,
        ) {
            val sb = folded ?: StringBuilder(firstValue).also { folded = it }
            sb.append(' ')
            if (continuationName.isEmpty()) {
                sb.append(continuationValue)
            } else {
                sb.append(continuationName.trimStart(' ', '\t')).append(':').append(continuationValue)
            }
        }

        fun value(): String = folded?.toString() ?: firstValue
    }

    private fun toSdkProtocol(p: OkProtocol): Protocol =
        when (p) {
            OkProtocol.HTTP_1_0 -> Protocol.HTTP_1_0
            OkProtocol.HTTP_1_1 -> Protocol.HTTP_1_1
            OkProtocol.HTTP_2 -> Protocol.HTTP_2
            OkProtocol.H2_PRIOR_KNOWLEDGE -> Protocol.H2_PRIOR_KNOWLEDGE
            OkProtocol.QUIC -> Protocol.QUIC
            else -> Protocol.HTTP_1_1
        }

    /**
     * Translates OkHttp's raw [SocketTimeoutException] during body reads into a retryable
     * [NetworkException] whose cause is that [SocketTimeoutException], leaving the thread
     * interrupt flag untouched (TRANSPORT-37, §10.3).
     */
    private class ReadTimeoutTranslatingInputStream(
        private val delegate: InputStream,
    ) : InputStream() {
        @Throws(IOException::class)
        override fun read(): Int = translatingReadTimeout { delegate.read() }

        @Throws(IOException::class)
        override fun read(
            b: ByteArray,
            off: Int,
            len: Int,
        ): Int = translatingReadTimeout { delegate.read(b, off, len) }

        @Throws(IOException::class)
        override fun available(): Int = delegate.available()

        @Throws(IOException::class)
        override fun close() {
            delegate.close()
        }

        private inline fun translatingReadTimeout(read: () -> Int): Int =
            try {
                read()
            } catch (e: SocketTimeoutException) {
                throw NetworkException(e.message ?: "Response body read timed out", e)
            }
    }
}
