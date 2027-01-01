/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import java.io.IOException

/**
 * Standard 8 KiB chunk size used for streaming body reads, copies, drains, and segment sizing
 * across `sdk-core`, so buffers grow with what arrives rather than a declared length (#348).
 */
internal const val IO_CHUNK_BYTES: Long = 8192L

/** Int form of [IO_CHUNK_BYTES] for byte-array and segment allocations. */
internal const val IO_CHUNK_BYTES_INT: Int = 8192

/**
 * Reads up to [byteCount] bytes from this [Source] into [sink], treating a `0` return for a
 * positive [byteCount] as an immediate IO-1 contract violation so callers never spin.
 *
 * Returns `-1` on end of stream, or a positive byte count.
 *
 * @throws IOException if the underlying read fails or returns `0` for a positive [byteCount].
 */
@Throws(IOException::class)
@JvmSynthetic
internal fun Source.readStrict(
    sink: Buffer,
    byteCount: Long,
): Long {
    val n = read(sink, byteCount)
    if (n == 0L && byteCount > 0L) {
        throw IOException("Source returned 0 for byteCount=$byteCount which violates the Source.read contract")
    }
    return n
}
