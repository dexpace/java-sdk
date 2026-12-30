/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.consumer.asyncnetty

import io.netty.util.concurrent.EventExecutor
import io.netty.util.concurrent.Future
import org.dexpace.sdk.async.netty.sendNettyFuture
import org.dexpace.sdk.core.client.Sender
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response

/** Consumer compile probe for `:sdk-async-netty` (`api(sdk-core)`, `api(netty-common)`). */
public object AsyncNettyConsumerProbe {
    public fun sendCheck(
        sender: Sender,
        request: Request,
        executor: EventExecutor,
    ): Future<Response> = sender.sendNettyFuture(request, executor)
}
