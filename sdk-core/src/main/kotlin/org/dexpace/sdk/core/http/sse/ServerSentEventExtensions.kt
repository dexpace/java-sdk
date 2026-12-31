/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("ServerSentEvents")

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.serde.DeserializationException
import java.io.IOException

/**
 * Opens an [EventStream] of raw [ServerSentEvent]s over this [Response], binding the stream's
 * lifecycle to the response so closing the stream (or exhausting it) closes the response (`SSE-32`).
 *
 * Validation:
 * - A status outside 2xx closes the response and throws [HttpException] (from [HttpException.from]).
 * - A 2xx response declaring a `Content-Type` header other than `text/event-stream` (or an
 *   unparseable `Content-Type` header) closes the response and throws [DeserializationException]
 *   naming the header value. A 2xx response with no `Content-Type` header is read. To read events
 *   from a mislabelled server, override the header first:
 *   `response.newBuilder().setHeader("Content-Type", "text/event-stream").build().events()`.
 * - A `204 No Content` response (or one with [ResponseBody.EMPTY]) returns an empty [EventStream].
 *   Note that WHATWG EventSource interprets `204` as a signal to stop reconnecting; callers can
 *   inspect [EventStream.status] to apply that rule.
 *
 * Unmapped streams deliver every parsed event, including keep-alive comments and bare `id:` lines
 * whose [ServerSentEvent.data] is empty; skip events where `event.data.isEmpty()` before decoding
 * [ServerSentEvent.joinedData].
 *
 * Events carry no size limit (`SSE-19`), as streaming payloads such as images or audio can be large
 * by design.
 *
 * @param incomplete How to handle a pending event without a trailing blank line at end of input;
 *   defaults to [IncompleteEvent.DISPATCH].
 * @throws HttpException if [Response.status] is outside 2xx.
 * @throws DeserializationException if the response declares an invalid or non-`text/event-stream`
 *   `Content-Type` header.
 * @throws org.dexpace.sdk.core.errors.SdkException if opening the response body fails with an I/O
 *   error.
 */
@JvmOverloads
public fun Response.events(incomplete: IncompleteEvent = IncompleteEvent.DISPATCH): EventStream<ServerSentEvent> =
    openEventStream(this, incomplete, mapper = null)

/**
 * Opens an [EventStream] over this [Response] that lazily maps each event to a typed model `T` via
 * [mapper], binding the stream's lifecycle to the response (`SSE-32`, `SSE-33`).
 *
 * Events with neither [ServerSentEvent.type] nor [ServerSentEvent.data] (such as keep-alive
 * comments or bare `id:` lines) are skipped automatically without invoking [mapper], while still
 * updating [EventStream.lastEventId] and [EventStream.retryDelay].
 *
 * Validation, `204 No Content` handling, the mislabelled-server `newBuilder().setHeader(...)`
 * workaround, and the unbounded event-size policy (`SSE-19`) match the unmapped [events] overload.
 *
 * @param T The model type events decode into.
 * @param incomplete How to handle a pending event without a trailing blank line at end of input;
 *   defaults to [IncompleteEvent.DISPATCH].
 * @param mapper Maps each event with a type or data to a [SseMapper.Result].
 * @throws HttpException if [Response.status] is outside 2xx.
 * @throws DeserializationException if the response declares an invalid or non-`text/event-stream`
 *   `Content-Type` header.
 * @throws org.dexpace.sdk.core.errors.SdkException if opening the response body fails with an I/O
 *   error.
 */
@JvmOverloads
public fun <T> Response.events(
    incomplete: IncompleteEvent = IncompleteEvent.DISPATCH,
    mapper: SseMapper<T>,
): EventStream<T> = openEventStream(this, incomplete, mapper = mapper)

private fun <T> openEventStream(
    response: Response,
    incomplete: IncompleteEvent,
    mapper: SseMapper<T>?,
): EventStream<T> {
    if (!response.status.isSuccessful) {
        throw HttpException.from(response)
    }
    validateEventStreamContentType(response)
    if (response.status.code == Status.NO_CONTENT.code || response.body === ResponseBody.EMPTY) {
        return EventStream(response, reader = null, mapper = mapper)
    }
    val source =
        try {
            response.body.source()
        } catch (t: Throwable) {
            val closed = closeSuppressing(response, t)
            throw if (closed is IOException) closed.toSdkException(call = null) else closed
        }
    return EventStream(response, ServerSentEventReader(source, incomplete), mapper)
}

private fun validateEventStreamContentType(response: Response) {
    val rawContentType = response.headers.get(HttpHeaderName.CONTENT_TYPE) ?: return
    val mediaType =
        try {
            MediaType.parse(rawContentType)
        } catch (_: IllegalArgumentException) {
            null
        }
    if (mediaType != null && mediaType.type == "text" && mediaType.subtype == "event-stream") {
        return
    }
    val failure =
        DeserializationException(
            "Expected Content-Type 'text/event-stream' for Server-Sent Events, got '$rawContentType'",
        )
    throw closeSuppressing(response, failure)
}
