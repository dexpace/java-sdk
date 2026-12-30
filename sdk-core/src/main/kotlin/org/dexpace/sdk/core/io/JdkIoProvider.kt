/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import java.io.InputStream
import java.io.OutputStream

/**
 * Built-in standard-library [IoProvider] returned by [Io.provider] whenever no external provider
 * has been explicitly installed via [Io.installProvider] (CD-3, `SEAM-5`).
 */
internal object JdkIoProvider : IoProvider {
    override fun buffer(): Buffer = SegmentBuffer()

    override fun source(input: InputStream): BufferedSource = JdkBufferedSource(InputStreamSource(input))

    override fun source(bytes: ByteArray): BufferedSource = SegmentBuffer().apply { write(bytes) }

    override fun sink(output: OutputStream): BufferedSink = JdkBufferedSink(OutputStreamSink(output))

    override fun bufferedSource(source: Source): BufferedSource = JdkBufferedSource(source)

    override fun bufferedSink(sink: Sink): BufferedSink = JdkBufferedSink(sink)
}
