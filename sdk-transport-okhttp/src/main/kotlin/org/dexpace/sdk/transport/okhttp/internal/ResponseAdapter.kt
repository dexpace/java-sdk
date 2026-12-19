/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.internal.ResponseAssembly
import org.dexpace.sdk.core.io.Io
import okhttp3.Protocol as OkProtocol
import okhttp3.Response as OkResponse
import org.dexpace.sdk.core.http.request.Request as SdkRequest
import org.dexpace.sdk.core.http.response.Response as SdkResponse
import org.dexpace.sdk.core.http.response.ResponseBody as SdkResponseBody

/**
 * Adapts an OkHttp [OkResponse] into the SDK's [SdkResponse], delegating lenient inbound-header
 * copying, `Content-Type` parsing, and close-on-failure cleanup to [ResponseAssembly].
 */
internal class ResponseAdapter(
    private val logger: ClientLogger,
) {
    fun adapt(
        sdkRequest: SdkRequest,
        okhttpResponse: OkResponse,
    ): SdkResponse =
        ResponseAssembly.adaptOrClose(okhttpResponse) { trackBody ->
            val headersBuilder = Headers.Builder()
            for ((name, value) in okhttpResponse.headers) {
                ResponseAssembly.addInboundHeader(
                    headersBuilder = headersBuilder,
                    name = name,
                    value = value,
                    logger = logger,
                    droppedEvent = "transport.okhttp.response.header.dropped",
                )
            }
            val okhttpBody = okhttpResponse.body
            val mediaType = ResponseAssembly.parseContentType(okhttpBody.contentType()?.toString())
            val length = okhttpBody.contentLength()
            val bufferedSource = Io.provider.source(okhttpBody.byteStream())
            val created = SdkResponseBody.create(bufferedSource, mediaType, length)
            trackBody(created)
            SdkResponse.builder()
                .request(sdkRequest)
                .protocol(toSdkProtocol(okhttpResponse.protocol))
                .status(Status.fromCode(okhttpResponse.code))
                .message(okhttpResponse.message)
                .headers(headersBuilder.build())
                .body(created)
                .build()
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
}
