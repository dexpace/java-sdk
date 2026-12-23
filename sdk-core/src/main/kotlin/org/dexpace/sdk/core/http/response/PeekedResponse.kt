/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

/**
 * Result of [Response.peek]: pairs a copy of the peeked prefix ([preview]) with a [response]
 * whose single-use body replays that prefix before continuing seamlessly from the live tail.
 *
 * Callers own [response] and MUST close it as usual; closing it releases the underlying original
 * response body exactly once.
 *
 * @property response response carrying the prefix-replaying single-use body.
 */
public class PeekedResponse private constructor(
    public val response: Response,
    private val prefix: ByteArray,
) {
    /** Returns a defensive copy of the bytes read ahead during [Response.peek]. */
    public fun preview(): ByteArray = prefix.copyOf()

    internal companion object {
        private val EMPTY_PREFIX: ByteArray = ByteArray(0)

        @JvmSynthetic
        internal operator fun invoke(
            response: Response,
            prefix: ByteArray,
        ): PeekedResponse = PeekedResponse(response, if (prefix.isEmpty()) EMPTY_PREFIX else prefix.copyOf())
    }
}
