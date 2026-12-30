/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException

/**
 * Stands in Retry's place in a pipeline without that plugin, bounding the one attempt it runs by
 * `attemptTimeout` (CALL-4). It sits where Retry does, inside the `CALL` handlers and Redirect, so
 * neither a `CALL` handler nor a redirect decision counts against an attempt and each hop's attempt
 * has a deadline of its own.
 */
internal object AttemptDeadlineStage : SlotStage {
    override val description: String = "one attempt"

    override fun isActiveFor(
        call: Call,
        chainAttributes: ChainAttributes?,
    ): Boolean = call.options.attemptTimeout != null

    @Throws(IOException::class)
    override suspend fun execute(
        call: Call,
        request: Request,
        chainAttributes: ChainAttributes?,
        nextStage: Int,
    ): Response {
        call.startAttemptDeadline()
        try {
            return call.descend(nextStage, request, chainAttributes)
        } finally {
            call.stopAttemptDeadline()
            call.clearExpiredAttemptAbortMarker()
        }
    }
}
