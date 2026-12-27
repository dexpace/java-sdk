/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.io.Io
import org.dexpace.sdk.io.okio.OkioIoProvider

/** Convenience: build a 200 OK response from this request + body string + optional headers. */
internal fun textResponse(
    request: Request,
    body: String,
    extraHeaders: Map<String, String> = emptyMap(),
): Response {
    val headersBuilder = Headers.Builder()
    extraHeaders.forEach { (k, v) -> headersBuilder.add(k, v) }
    val builder =
        Response.builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .status(Status.OK)
            .headers(headersBuilder.build())
    builder.body(stringResponseBody(body))
    return builder.build()
}

private fun stringResponseBody(content: String): ResponseBody {
    val bytes = content.toByteArray(Charsets.UTF_8)
    return object : ResponseBody() {
        private var cachedSource: org.dexpace.sdk.core.io.BufferedSource? = null

        override fun mediaType(): org.dexpace.sdk.core.http.common.MediaType? = null

        override fun contentLength(): Long = bytes.size.toLong()

        override fun source(): org.dexpace.sdk.core.io.BufferedSource =
            cachedSource ?: Io.provider.source(bytes).also { cachedSource = it }

        override fun close() {
            cachedSource?.close()
        }
    }
}

/**
 * Convenience: build a 200 OK response whose body may be drained exactly once. A second
 * `source()` call throws, so any double-read of the body is a hard failure rather than a
 * silently-served cache — used to prove a single-pass extractor really reads once.
 */
internal fun singleUseResponse(
    request: Request,
    body: String,
): Response =
    Response.builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .status(Status.OK)
        .headers(Headers.Builder().build())
        .body(singleUseResponseBody(body))
        .build()

private fun singleUseResponseBody(content: String): ResponseBody {
    val bytes = content.toByteArray(Charsets.UTF_8)
    return object : ResponseBody() {
        private var consumed = false

        override fun mediaType(): org.dexpace.sdk.core.http.common.MediaType? = null

        override fun contentLength(): Long = bytes.size.toLong()

        override fun source(): org.dexpace.sdk.core.io.BufferedSource {
            check(!consumed) { "Response body already consumed: source() called twice." }
            consumed = true
            return Io.provider.source(bytes)
        }

        override fun close() {
            consumed = true
        }
    }
}

/**
 * Convenience: build a 200 OK response whose [body] is readable AND whose `close()` increments
 * [closeCount], then runs [onClose]. Used to assert page-level closing precisely (each [Page.close]
 * forwards to its response's `close()`), and to act at the moment a page is closed.
 */
internal fun closeRecordingResponse(
    request: Request,
    closeCount: java.util.concurrent.atomic.AtomicInteger,
    body: String = "",
    status: Status = Status.OK,
    extraHeaders: Map<String, String> = emptyMap(),
    onClose: () -> Unit = {},
): Response {
    val headersBuilder = Headers.Builder()
    extraHeaders.forEach { (k, v) -> headersBuilder.add(k, v) }
    return Response.builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .status(status)
        .headers(headersBuilder.build())
        .body(closeRecordingBody(body, closeCount, onClose))
        .build()
}

private fun closeRecordingBody(
    content: String,
    closeCount: java.util.concurrent.atomic.AtomicInteger,
    onClose: () -> Unit,
): ResponseBody {
    val bytes = content.toByteArray(Charsets.UTF_8)
    return object : ResponseBody() {
        private var cachedSource: org.dexpace.sdk.core.io.BufferedSource? = null

        override fun mediaType(): org.dexpace.sdk.core.http.common.MediaType? = null

        override fun contentLength(): Long = bytes.size.toLong()

        override fun source(): org.dexpace.sdk.core.io.BufferedSource =
            cachedSource ?: Io.provider.source(bytes).also { cachedSource = it }

        override fun close() {
            cachedSource?.close()
            closeCount.incrementAndGet()
            onClose()
        }
    }
}

/**
 * Convenience: a 200 OK response whose body reads normally but whose `close()` always throws an
 * [java.io.IOException] with [closeMessage]. Lets tests exercise the close-failure paths — the
 * parse-failure suppression in [parseAndPrepareOrClose] and the stream close handler's `UncheckedIOException`
 * wrapping in [CloseablePages.stream].
 */
internal fun closeFailingResponse(
    request: Request,
    body: String = "",
    closeMessage: String = "close exploded",
): Response =
    Response.builder()
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .status(Status.OK)
        .headers(Headers.Builder().build())
        .body(closeFailingBody(body, closeMessage))
        .build()

private fun closeFailingBody(
    content: String,
    closeMessage: String,
): ResponseBody {
    val bytes = content.toByteArray(Charsets.UTF_8)
    return object : ResponseBody() {
        private var cachedSource: org.dexpace.sdk.core.io.BufferedSource? = null

        override fun mediaType(): org.dexpace.sdk.core.http.common.MediaType? = null

        override fun contentLength(): Long = bytes.size.toLong()

        override fun source(): org.dexpace.sdk.core.io.BufferedSource =
            cachedSource ?: Io.provider.source(bytes).also { cachedSource = it }

        override fun close() {
            throw java.io.IOException(closeMessage)
        }
    }
}

/** Install the Okio IoProvider so test response bodies are readable. */
internal fun installIoProvider() {
    Io.installProvider(OkioIoProvider)
}
