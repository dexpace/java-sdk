/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("SseResponses")

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.InternalDexpaceApi
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.throwOnError
import org.dexpace.sdk.core.http.sse.SseStream
import java.io.IOException

/**
 * Fails a server-sent event stream whose response is not a 2xx, for a helper that sends the request
 * and never hands the response to its caller, who therefore cannot check the status: without this
 * a 401's JSON body read as an empty stream and a 500's body as events. A 4xx or 5xx throws its
 * `HttpException`, its body buffered, and any other non-2xx an [IOException] naming the status;
 * [response] is closed either way.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
@Throws(IOException::class)
public fun requireSseSuccess(response: Response) {
    val status = response.status
    if (status.isSuccessful) {
        return
    }
    if (status.isError) {
        response.throwOnError()
    }
    throw closeSuppressing(
        response,
        IOException("A server-sent event stream needs a 2xx response, got HTTP ${status.code}"),
    )
}

/**
 * Aborts the exchange behind [response] for a helper whose caller stopped waiting while another thread
 * reads the body: that read fails, and the thread it ran on closes [response], whose buffer no other
 * thread may touch meanwhile (IO-37). Does nothing once [response] is closed.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun abortExchange(response: Response): Unit = response.fireAbortHandle()

/**
 * Whether [stream]'s next event is already parsed, so that pulling it reads nothing and may run on any
 * thread, once the pull before it has returned.
 *
 * Internal SDK API (`org.dexpace.sdk.core.internal`): subject to change or removal without notice
 * for both Kotlin and Java callers.
 */
@InternalDexpaceApi
public fun hasBufferedEvent(stream: SseStream): Boolean = stream.hasBufferedEvent
