/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.serde

import org.dexpace.sdk.core.http.common.MediaType
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Wire-format codec SPI for encoding values and decoding streams with full generic [TypeRef]
 * fidelity.
 *
 * Acts as a single injection point for a wire format (JSON, XML, etc.). Concrete implementations
 * live outside `sdk-core` so core stays dependency-free.
 *
 * Codec-specific failures (unserializable graphs, malformed payloads, shape mismatches) are
 * reported as [SerdeException] subtypes ([SerializationException] / [DeserializationException]),
 * while stream read/write failures stay [IOException]. Neither method closes the caller-supplied
 * stream.
 */
public interface Serde {
    /** The media type [encode] produces, and the default `Content-Type` of a body built with it. */
    public val mediaType: MediaType

    /**
     * Writes [value] fully to [output] using its declared [type] and does not close [output].
     *
     * @throws SerializationException if [value] cannot be represented in this wire format.
     * @throws IOException if writing to [output] fails.
     */
    @Throws(IOException::class)
    public fun <T : Any> encode(
        value: T,
        type: TypeRef<T>,
        output: OutputStream,
    )

    /**
     * Reads one value of [type] from [input] and does not close [input]; never returns `null`.
     * Bytes following the value may stay unread.
     *
     * @throws DeserializationException if the payload is malformed, does not match [type], or
     *   decodes to `null`.
     * @throws IOException if reading from [input] fails.
     */
    @Throws(IOException::class)
    public fun <T : Any> decode(
        input: InputStream,
        type: TypeRef<T>,
    ): T
}
