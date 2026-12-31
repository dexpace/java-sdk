/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

@file:JvmName("Serdes")

package org.dexpace.sdk.core.serde

import org.dexpace.sdk.core.http.pipeline.asNullable
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Encodes [value] with its declared [type] into a newly allocated [ByteArray].
 *
 * @throws SerializationException if encoding fails.
 */
public fun <T : Any> Serde.encodeToBytes(
    value: T,
    type: TypeRef<T>,
): ByteArray {
    val out = ByteArrayOutputStream()
    try {
        encode(value, type, out)
    } catch (e: IOException) {
        // ByteArrayOutputStream never fails on write; any IOException came from the codec itself.
        throw SerializationException(e.message, e)
    }
    return out.toByteArray()
}

/**
 * Decodes [bytes] into a value of [type]; never returns `null`.
 *
 * @throws DeserializationException if decoding fails or the codec returns `null`.
 */
public fun <T : Any> Serde.decode(
    bytes: ByteArray,
    type: TypeRef<T>,
): T =
    try {
        asNullable(decode(ByteArrayInputStream(bytes), type))
            ?: throw DeserializationException("Serde returned null for ${type.type.typeName}")
    } catch (e: IOException) {
        // ByteArrayInputStream never fails on read; any IOException came from the codec itself.
        throw DeserializationException(e.message, e)
    }
