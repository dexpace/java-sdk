/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.asynccoroutines

import kotlinx.coroutines.flow.Flow
import org.dexpace.sdk.async.coroutines.sendAwait
import org.dexpace.sdk.async.coroutines.serverSentEvents
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.ServerSentEvent

/** Consumer compile probe for `:sdk-async-coroutines` (`api(sdk-core)`, `api(kotlinx-coroutines-core)`). */
public object AsyncCoroutinesConsumerProbe {
    public suspend fun sendCheck(
        sender: Sender,
        request: Request,
    ): Response = sender.sendAwait(request)

    public fun sseCheck(
        sender: Sender,
        request: Request,
    ): Flow<ServerSentEvent> = sender.serverSentEvents(request)
}
