/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.Interceptor
import java.util.UUID

/**
 * Suppresses OkHttp's built-in follow-up on a `503 Service Unavailable` response carrying
 * `Retry-After: 0` without hiding the header from caller interceptors or the SDK response
 * (TRANSPORT-2, TRANSPORT-35).
 *
 * [maskInterceptor] is installed at index 0 of the client's network interceptors, so on the
 * response return path it runs *after* any caller network interceptors (which observe the real
 * `Retry-After`) and *before* OkHttp's `RetryAndFollowUpInterceptor` (which sees no `Retry-After`
 * and does not re-send). [restoreInterceptor] is appended last to the application interceptors, so
 * on the response return path it runs *after* `RetryAndFollowUpInterceptor` and *before* caller
 * application interceptors and [ResponseAdapter] (both observe the real `Retry-After`).
 */
internal object RetryAfterMask {
    private const val HTTP_SERVICE_UNAVAILABLE: Int = 503
    private const val RETRY_AFTER: String = "Retry-After"
    private val maskHeader: String = "X-Dexpace-Mask-${UUID.randomUUID()}-Retry-After"

    val maskInterceptor: Interceptor =
        Interceptor { chain ->
            val response = chain.proceed(chain.request())
            if (response.code != HTTP_SERVICE_UNAVAILABLE) {
                return@Interceptor response
            }
            val values = response.headers.values(RETRY_AFTER)
            if (values.isEmpty()) {
                return@Interceptor response
            }
            val builder = response.newBuilder().removeHeader(RETRY_AFTER)
            for (value in values) {
                builder.addHeader(maskHeader, value)
            }
            builder.build()
        }

    val restoreInterceptor: Interceptor =
        Interceptor { chain ->
            val response = chain.proceed(chain.request())
            val masked = response.headers.values(maskHeader)
            if (masked.isEmpty()) {
                return@Interceptor response
            }
            val builder = response.newBuilder().removeHeader(maskHeader)
            for (value in masked) {
                builder.addHeader(RETRY_AFTER, value)
            }
            builder.build()
        }
}
