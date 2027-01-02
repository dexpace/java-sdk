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
 * Single seam between `sdk-core` and a concrete I/O implementation — the built-in JDK
 * provider used by default, Okio 3.x (`sdk-io-okio3`), or any custom streams library.
 *
 * No setup is required: [Io.provider] returns the built-in JDK provider out of the box.
 * A consumer that wants a different implementation can install one once at startup:
 *
 * ```
 * Io.installProvider(OkioIoProvider)
 * ```
 *
 * Every part of the SDK that needs a buffer or stream calls [Io.provider] and uses the
 * factory methods here — without ever importing a concrete implementation.
 *
 * ## Thread-safety
 *
 * Factory methods are invoked concurrently from request-processing threads and must be safe
 * to call from any thread. Individual [Buffer] / [BufferedSource] / [BufferedSink] instances
 * returned from them are not required to be thread-safe.
 */
public interface IoProvider {
    /**
     * Returns a new, empty in-memory [Buffer]. Used as the canonical storage for request/response
     * body logging snapshots and as an intermediate when bridging between source and sink.
     */
    public fun buffer(): Buffer

    /**
     * Returns a [BufferedSource] that reads from [input]. The returned source takes ownership
     * of [input] — closing the source closes the stream.
     */
    public fun source(input: InputStream): BufferedSource

    /**
     * Returns a [BufferedSource] that reads from the given [bytes].
     */
    public fun source(bytes: ByteArray): BufferedSource

    /**
     * Returns a [BufferedSink] that writes to [output]. The returned sink takes ownership of
     * [output] — closing the sink closes the stream.
     */
    public fun sink(output: OutputStream): BufferedSink

    /**
     * Wraps an existing primitive [Source] with the typed read surface of [BufferedSource].
     */
    public fun bufferedSource(source: Source): BufferedSource

    /**
     * Wraps an existing primitive [Sink] with the typed write surface of [BufferedSink].
     */
    public fun bufferedSink(sink: Sink): BufferedSink
}
