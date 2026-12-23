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
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.internal.SdkInfo
import org.dexpace.sdk.core.Builder as SdkBuilder

/**
 * Built-in [HttpPlugin] that composes space-separated client-identity tokens onto an outgoing
 * request header at [Position.CALL] `onRequest` (SD-66, RECOV-33).
 *
 * By default the plugin writes `dexpace-sdk/<sdkver> jvm/<javaver>` (from [SdkInfo.defaultTokens])
 * to `User-Agent` in [Mode.APPEND] mode:
 *
 * - In [Mode.APPEND] mode, the token line is appended after a single space to the first existing
 *   header value while preserving all other pre-existing values. If the first existing value is
 *   empty, it is treated as absent so no leading space is emitted. If the header is absent, the
 *   token line is set as the sole value.
 * - In [Mode.REPLACE] mode, all existing header values are overwritten with the token line.
 *
 * If the configured tokens are empty or join to a blank line, the plugin leaves the request
 * unchanged and never emits a blank or whitespace-only header.
 *
 * Instances are immutable and safe to share across concurrent calls (XCUT-11).
 */
public class UserAgent private constructor(
    private val tokens: List<String>,
    private val headerName: HttpHeaderName,
    private val mode: Mode,
) : HttpPlugin {
    private val tokenLine: String = tokens.joinToString(" ")

    /** Reconciliation mode when the target header already carries one or more values. */
    public enum class Mode {
        /** Append the token line after the first existing value, preserving remaining values. */
        APPEND,

        /** Replace every existing header value with the token line. */
        REPLACE,
    }

    override val id: String
        get() = ID

    override fun install(builder: HttpPipeline.Builder) {
        builder.onRequest(Position.CALL) { request, _ ->
            applyTokens(request)
        }
    }

    /**
     * Returns a [Builder] pre-filled with this plugin's tokens, header name, and mode.
     *
     * Copied tokens are treated as caller-owned, so a subsequent [Builder.addToken] appends to
     * them rather than discarding them.
     */
    public fun newBuilder(): Builder = Builder(this)

    override fun toString(): String =
        "UserAgent(headerName=${headerName.caseSensitiveName}, mode=$mode, tokenCount=${tokens.size})"

    private fun applyTokens(request: Request): Request {
        if (tokenLine.isBlank()) {
            return request
        }
        val existingValues = request.headers.values(headerName)
        val newValues =
            when {
                existingValues.isEmpty() || mode == Mode.REPLACE -> listOf(tokenLine)
                else -> {
                    val head = existingValues[0]
                    val appendedHead = if (head.isEmpty()) tokenLine else "$head $tokenLine"
                    if (existingValues.size == 1) {
                        listOf(appendedHead)
                    } else {
                        ArrayList<String>(existingValues.size).apply {
                            add(appendedHead)
                            for (i in 1 until existingValues.size) {
                                add(existingValues[i])
                            }
                        }
                    }
                }
            }
        return request.newBuilder()
            .setHeader(headerName, newValues)
            .build()
    }

    /** Mutable builder for [UserAgent]. */
    public class Builder private constructor() : SdkBuilder<UserAgent> {
        private val tokens: MutableList<String> = SdkInfo.defaultTokens().toMutableList()
        private var seeded: Boolean = false
        private var headerName: HttpHeaderName = DEFAULT_HEADER_NAME
        private var mode: Mode = Mode.APPEND

        private constructor(plugin: UserAgent) : this() {
            tokens.clear()
            tokens.addAll(plugin.tokens)
            seeded = true
            headerName = plugin.headerName
            mode = plugin.mode
        }

        /**
         * Appends [token] to the token list.
         *
         * On a freshly created builder, the first call discards the default [SdkInfo.defaultTokens]
         * seed so explicit tokens replace rather than duplicate the defaults. On a builder returned
         * by [newBuilder], the copied tokens are caller-owned and [token] is appended directly.
         */
        public fun addToken(token: String): Builder =
            apply {
                if (!seeded) {
                    tokens.clear()
                    seeded = true
                }
                tokens.add(token)
            }

        /** Sets the header name to write. Defaults to [HttpHeaderName.USER_AGENT]. */
        public fun headerName(value: HttpHeaderName): Builder =
            apply {
                headerName = value
            }

        /** Sets the reconciliation [Mode]. Defaults to [Mode.APPEND]. */
        public fun mode(value: Mode): Builder =
            apply {
                mode = value
            }

        /** Builds an immutable [UserAgent] plugin. */
        override fun build(): UserAgent =
            UserAgent(
                tokens = tokens.toList(),
                headerName = headerName,
                mode = mode,
            )

        override fun toString(): String =
            "UserAgent.Builder(headerName=${headerName.caseSensitiveName}, mode=$mode, tokenCount=${tokens.size})"

        internal companion object {
            @JvmSynthetic
            internal operator fun invoke(): Builder = Builder()

            @JvmSynthetic
            internal operator fun invoke(plugin: UserAgent): Builder = Builder(plugin)
        }
    }

    public companion object {
        /** Reserved built-in plugin id for [UserAgent]. */
        public const val ID: String = "dexpace.user-agent"

        /** Default header name (`User-Agent`). */
        @JvmField
        public val DEFAULT_HEADER_NAME: HttpHeaderName = HttpHeaderName.USER_AGENT

        /** Returns a fresh [Builder] seeded with [SdkInfo.defaultTokens], `User-Agent`, and [Mode.APPEND]. */
        @JvmStatic
        public fun builder(): Builder = Builder()
    }
}
