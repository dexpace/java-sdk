/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.transport.okhttp.internal

import okhttp3.Headers
import okhttp3.Interceptor
import java.util.UUID

/**
 * Suppresses OkHttp's built-in follow-up on a `503 Service Unavailable` response carrying
 * `Retry-After: 0` without hiding the header from caller interceptors, altering wire header
 * ordering (including obs-fold continuations), or re-validating raw inbound values (TRANSPORT-2,
 * TRANSPORT-14, TRANSPORT-35, TRANSPORT-40).
 *
 * [restoreInterceptor] is appended last to the application interceptors and attaches a per-call
 * [OriginalHeadersHolder] tag to the request before handing off to OkHttp's
 * `RetryAndFollowUpInterceptor`. [maskInterceptor] is installed at index 0 of the network
 * interceptors so caller network interceptors run *inside* it and observe the real `Retry-After`
 * header. Before `chain.proceed`, [maskInterceptor] clears the holder (so an earlier hop never
 * leaks into a later one); on a `503` carrying `Retry-After`, it saves `response.headers` in the
 * holder and returns the response with `Retry-After` removed so `RetryAndFollowUpInterceptor` sees
 * none and does not re-send. On the return path, [restoreInterceptor] restores the saved headers
 * (respecting any header removals performed in between, such as `BridgeInterceptor` stripping
 * `Content-Encoding` on a BYO client's transparent decompression). If a follow-up between
 * [restoreInterceptor] and [maskInterceptor] rebuilds the request without copying tags (for
 * example a caller-supplied `proxyAuthenticator` handling `407` inside
 * `RetryAndFollowUpInterceptor`), a private mask header written with `addUnsafeNonAscii` acts as a
 * fallback.
 */
internal object RetryAfterMask {
    private const val HTTP_SERVICE_UNAVAILABLE: Int = 503
    private const val RETRY_AFTER: String = "Retry-After"
    private val fallbackMaskHeader: String = "X-Dexpace-Mask-${UUID.randomUUID()}-Retry-After"

    private class OriginalHeadersHolder {
        @Volatile
        var original: Headers? = null

        @Volatile
        var masked: Headers? = null

        fun clear() {
            original = null
            masked = null
        }
    }

    val maskInterceptor: Interceptor =
        Interceptor { chain ->
            val request = chain.request()
            val holder = request.tag(OriginalHeadersHolder::class.java)
            holder?.clear()
            val response = chain.proceed(request)
            if (response.code != HTTP_SERVICE_UNAVAILABLE) {
                return@Interceptor response
            }
            val values = response.headers.values(RETRY_AFTER)
            if (values.isEmpty()) {
                return@Interceptor response
            }
            val maskedHeaders = response.headers.newBuilder().removeAll(RETRY_AFTER).build()
            if (holder != null) {
                holder.original = response.headers
                holder.masked = maskedHeaders
                return@Interceptor response.newBuilder().headers(maskedHeaders).build()
            }
            val fallback = maskedHeaders.newBuilder()
            for (value in values) {
                fallback.addUnsafeNonAscii(fallbackMaskHeader, value)
            }
            response.newBuilder().headers(fallback.build()).build()
        }

    val restoreInterceptor: Interceptor =
        Interceptor { chain ->
            val holder = OriginalHeadersHolder()
            val taggedRequest = chain.request().newBuilder().tag(OriginalHeadersHolder::class.java, holder).build()
            val response = chain.proceed(taggedRequest)
            val original = holder.original
            val masked = holder.masked
            if (original != null && masked != null) {
                return@Interceptor response.newBuilder()
                    .headers(reconcileHeaders(original, masked, response.headers))
                    .build()
            }
            val fallbackValues = response.headers.values(fallbackMaskHeader)
            if (fallbackValues.isEmpty()) {
                return@Interceptor response
            }
            val restored = response.headers.newBuilder().removeAll(fallbackMaskHeader)
            for (value in fallbackValues) {
                restored.addUnsafeNonAscii(RETRY_AFTER, value)
            }
            response.newBuilder().headers(restored.build()).build()
        }

    /**
     * Restores [original] wire headers while preserving any removals (e.g. `BridgeInterceptor`
     * stripping `Content-Encoding` / `Content-Length` after BYO gzip inflation) or additions made
     * between [maskInterceptor] and [restoreInterceptor].
     */
    private fun reconcileHeaders(
        original: Headers,
        masked: Headers,
        current: Headers,
    ): Headers {
        if (current == masked) {
            return original
        }
        val rebuilt = original.newBuilder()
        for (name in masked.names()) {
            if (current.values(name).isEmpty()) {
                rebuilt.removeAll(name)
            }
        }
        for (i in 0 until current.size) {
            val name = current.name(i)
            if (masked.values(name).isEmpty()) {
                rebuilt.addUnsafeNonAscii(name, current.value(i))
            }
        }
        return rebuilt.build()
    }
}
