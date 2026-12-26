/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.internal

import org.dexpace.sdk.core.io.Buffer

/**
 * Bounded in-memory byte accumulator for HTTP body logging previews (SD-63, BODY-17, BODY-38).
 *
 * Starts empty (zero heap allocation until the first byte arrives) and doubles its backing
 * [ByteArray] up to [maxBytes], avoiding over-allocation for small bodies while capping retention
 * for large streams. Overflow-safe even when [maxBytes] equals [Buffer.MAX_BYTE_ARRAY_SIZE].
 *
 * Not thread-safe; callers sharing an instance across threads must synchronize access externally.
 */
internal class BoundedPreviewBuffer(
    val maxBytes: Int,
) {
    init {
        require(maxBytes in 0..Buffer.MAX_BYTE_ARRAY_SIZE) {
            "maxBytes must be in 0..${Buffer.MAX_BYTE_ARRAY_SIZE}, was $maxBytes"
        }
    }

    private var bytes: ByteArray = EMPTY_BYTES
    private var length: Int = 0

    /** Number of bytes currently retained in the preview buffer (`0..maxBytes`). */
    val capturedSize: Int
        get() = length

    /** Remaining capacity in bytes before the preview buffer is full. */
    val remaining: Int
        get() = maxBytes - length

    /** `true` once [capturedSize] has reached [maxBytes]. */
    val isFull: Boolean
        get() = length >= maxBytes

    /**
     * Appends a single [byte] if space remains. Returns `true` if the byte was stored, `false`
     * when the buffer is already full.
     */
    fun append(byte: Byte): Boolean {
        if (length >= maxBytes) {
            return false
        }
        ensureCapacity(length + 1)
        bytes[length++] = byte
        return true
    }

    /**
     * Appends up to [byteCount] bytes from [source] starting at [offset], stopping at [maxBytes].
     * Returns the number of bytes actually stored (`0` when full or [byteCount] is non-positive).
     */
    fun append(
        source: ByteArray,
        offset: Int = 0,
        byteCount: Int = source.size - offset,
    ): Int {
        if (byteCount <= 0 || length >= maxBytes) {
            return 0
        }
        val toCopy = minOf(byteCount, maxBytes - length)
        ensureCapacity(length + toCopy)
        System.arraycopy(source, offset, bytes, length, toCopy)
        length += toCopy
        return toCopy
    }

    /** Resets [capturedSize] to `0`, keeping any allocated backing array for reuse. */
    fun clear() {
        length = 0
    }

    /** Returns an independent copy of all captured bytes (`0..capturedSize`). */
    fun snapshotBytes(): ByteArray = if (length == 0) EMPTY_BYTES else bytes.copyOf(length)

    /** Returns an independent copy of at most [maxLength] captured bytes. */
    fun snapshotBytes(maxLength: Int): ByteArray {
        val count = minOf(maxLength, length)
        return if (count <= 0) EMPTY_BYTES else bytes.copyOf(count)
    }

    private fun ensureCapacity(needed: Int) {
        if (needed <= bytes.size) {
            return
        }
        val doubled = bytes.size.toLong() * 2L
        val grown = maxOf(INITIAL_CAPACITY.toLong(), doubled)
        val nextSize = minOf(maxBytes.toLong(), maxOf(needed.toLong(), grown)).toInt()
        bytes = bytes.copyOf(nextSize)
    }

    private companion object {
        const val INITIAL_CAPACITY: Int = 256
        val EMPTY_BYTES: ByteArray = ByteArray(0)
    }
}
