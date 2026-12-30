/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

/**
 * Shared test [ResponseBody] that counts [close] invocations in an [AtomicInteger] so failure-path
 * and ownership tests can assert exact close counts across every exit.
 */
public class CloseCountingResponseBody
    @JvmOverloads
    public constructor(
        private val bytes: ByteArray = ByteArray(0),
        private val type: MediaType? = MediaType.TEXT_PLAIN,
        private val declaredLength: Long = bytes.size.toLong(),
        private val onClose: (() -> Unit)? = null,
    ) : ResponseBody() {
        private val closes = AtomicInteger(0)

        /** Number of times [close] has been invoked on this body. */
        public val closeCount: Int
            get() = closes.get()

        override fun mediaType(): MediaType? = type

        override fun contentLength(): Long = declaredLength

        override fun source(): BufferedSource = Io.provider.source(bytes)

        override fun close() {
            closes.incrementAndGet()
            onClose?.invoke()
        }

        public companion object {
            /** Creates a [CloseCountingResponseBody] carrying the UTF-8 encoding of [text]. */
            @JvmStatic
            @JvmOverloads
            public fun ofText(
                text: String,
                type: MediaType? = MediaType.TEXT_PLAIN,
                declaredLength: Long? = null,
                onClose: (() -> Unit)? = null,
            ): CloseCountingResponseBody {
                val encoded = text.toByteArray(StandardCharsets.UTF_8)
                return CloseCountingResponseBody(
                    bytes = encoded,
                    type = type,
                    declaredLength = declaredLength ?: encoded.size.toLong(),
                    onClose = onClose,
                )
            }
        }
    }
