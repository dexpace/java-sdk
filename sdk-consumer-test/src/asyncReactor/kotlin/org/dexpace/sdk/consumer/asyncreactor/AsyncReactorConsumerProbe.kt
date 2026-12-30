/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.asyncreactor

import org.dexpace.sdk.async.reactor.sendMono
import org.dexpace.sdk.async.reactor.serverSentEvents
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.sse.ServerSentEvent
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono

/** Consumer compile probe for `:sdk-async-reactor` (`api(sdk-core)`, `api(reactor-core)`). */
public object AsyncReactorConsumerProbe {
    public fun sendCheck(
        sender: Sender,
        request: Request,
    ): Mono<Response> = sender.sendMono(request)

    public fun sseCheck(
        sender: Sender,
        request: Request,
    ): Flux<ServerSentEvent> = sender.serverSentEvents(request)
}
