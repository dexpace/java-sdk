/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.errors.HttpException
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position

/**
 * Built-in [HttpPlugin] that maps a final 4xx/5xx HTTP response to the matching typed
 * [HttpException] at [Position.CALL] `onResponse` (SD-68, PIPE-37, BODY-30, BODY-31).
 *
 * Because the hook runs at [Position.CALL], outside Redirect and Retry, it evaluates only the
 * single final response: intermediate 3xx hops and retryable 5xx responses are never preempted.
 * Non-error responses (1xx, 2xx, and unfollowed 3xx such as 304) are returned untouched with
 * their body intact. Error responses are delegated to [HttpException.from], which reads up to
 * 1 MiB into an [org.dexpace.sdk.core.errors.ErrorResponse], closes the original transport body,
 * and throws the mapped exception — propagating cancellation or call-deadline aborts rather than
 * hiding them behind an HTTP error.
 *
 * Instances are immutable and stateless, safe to share across concurrent calls (XCUT-11).
 */
public class HttpErrorMapping private constructor() : HttpPlugin {
    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.onResponse(Position.CALL) { response, call ->
            if (response.status.isError) {
                throw HttpException.from(response, call)
            }
            response
        }
    }

    override fun toString(): String = "HttpErrorMapping()"

    public companion object {
        /** Reserved built-in plugin id for [HttpErrorMapping]. */
        public const val ID: String = "dexpace.http-error-mapping"

        /** Shared stateless [HttpErrorMapping] plugin instance. */
        @JvmField
        public val INSTANCE: HttpErrorMapping = HttpErrorMapping()
    }
}
