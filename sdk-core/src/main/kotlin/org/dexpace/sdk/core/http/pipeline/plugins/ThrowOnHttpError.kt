/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.http.response.throwOnError

/**
 * Built-in [HttpPlugin] that maps a final 4xx/5xx HTTP response to the matching typed
 * [org.dexpace.sdk.core.http.response.exception.HttpException] at [Position.CALL] `onResponse`
 * (SD-68, PIPE-37, BODY-30, BODY-31).
 *
 * Because the hook runs at [Position.CALL], outside Redirect and Retry, it evaluates only the
 * single final response: intermediate 3xx hops and retryable 5xx responses are never preempted.
 * Non-error responses (1xx, 2xx, and unfollowed 3xx such as 304) are returned untouched with
 * their body intact. Error responses are delegated to [throwOnError], which buffers up to 1 MiB
 * into a replayable body, closes the original transport body, and throws the mapped exception.
 *
 * Instances are immutable and stateless, safe to share across concurrent calls (XCUT-11).
 */
public class ThrowOnHttpError private constructor() : HttpPlugin {
    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.onResponse(Position.CALL) { response, _ ->
            response.throwOnError()
        }
    }

    override fun toString(): String = "ThrowOnHttpError()"

    public companion object {
        /** Reserved built-in plugin id for [ThrowOnHttpError]. */
        public const val ID: String = "dexpace.throw-on-http-error"

        private val instance: ThrowOnHttpError = ThrowOnHttpError()

        /** Returns the shared [ThrowOnHttpError] plugin instance. */
        @JvmStatic
        public fun create(): ThrowOnHttpError = instance
    }
}
