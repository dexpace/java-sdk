/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset

/**
 * Stub [BufferedSource] that always returns `0L` from [read], violating `IO-1`, so body-read and
 * stream-copy loops can be verified to fail fast instead of spinning forever.
 */
public class StubZeroReadBufferedSource : BufferedSource {
    override val buffer: Buffer = Io.provider.buffer()

    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        if (Thread.interrupted()) {
            throw AssertionError("Read loop spun on 0-byte reads until interrupted by timeout")
        }
        return 0L
    }

    override fun isExhausted(): Boolean = false

    override fun readByte(): Byte = throw IOException("zero read")

    override fun readByteArray(): ByteArray = throw IOException("zero read")

    override fun readByteArray(byteCount: Long): ByteArray = throw IOException("zero read")

    override fun readUtf8(): String = throw IOException("zero read")

    override fun readUtf8(byteCount: Long): String = throw IOException("zero read")

    override fun readString(charset: Charset): String = throw IOException("zero read")

    override fun readUtf8Line(): String? = throw IOException("zero read")

    override fun skip(byteCount: Long) {
        throw IOException("zero read")
    }

    override fun peek(): BufferedSource = this

    override fun slice(
        offset: Long,
        byteCount: Long,
    ): BufferedSource = this

    override fun inputStream(): InputStream = throw IOException("zero read")

    override fun close() {}
}
