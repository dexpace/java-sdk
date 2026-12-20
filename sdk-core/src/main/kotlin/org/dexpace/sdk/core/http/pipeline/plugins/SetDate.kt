/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

import org.dexpace.sdk.core.http.common.HttpHeaderName
import org.dexpace.sdk.core.http.pipeline.HttpPipeline
import org.dexpace.sdk.core.http.pipeline.HttpPlugin
import org.dexpace.sdk.core.http.pipeline.Position
import org.dexpace.sdk.core.internal.DateTimeRfc1123

/**
 * Built-in [HttpPlugin] that stamps the outgoing request's `Date` header from the pipeline's
 * clock formatted with [DateTimeRfc1123.format] at [Position.ATTEMPT] `onRequest` (SD-67).
 *
 * Running at [Position.ATTEMPT] gives each attempt a fresh timestamp, which prevents stale dates
 * across retries and redirects on APIs that bind `Date` into request signing. No fallback
 * formatter is used (#379).
 *
 * Instances are immutable and stateless, safe to share across concurrent calls (XCUT-11).
 */
public class SetDate private constructor() : HttpPlugin {
    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.ATTEMPT) { request, call ->
            request.newBuilder()
                .setHeader(HttpHeaderName.DATE, DateTimeRfc1123.format(call.clock.now()))
                .build()
        }
    }

    override fun toString(): String = "SetDate()"

    public companion object {
        /** Reserved built-in plugin id for [SetDate]. */
        public const val ID: String = "dexpace.set-date"

        private val instance: SetDate = SetDate()

        /** Returns the shared [SetDate] plugin instance. */
        @JvmStatic
        public fun create(): SetDate = instance
    }
}
