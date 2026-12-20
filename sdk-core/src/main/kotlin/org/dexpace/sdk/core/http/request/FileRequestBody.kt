/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.request

import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.io.BufferedSink
import java.io.IOException
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption

/**
 * A [RequestBody] backed by a file on disk. Inherently replayable — the file is the source
 * of truth — and supports byte-range slicing via [position] and [count].
 *
 * ## Validation
 *
 * The constructor validates fail-fast: the file must exist, must be a regular file (not a
 * directory or special file), and `position + count` must not exceed the file size at
 * construction time. The file's size is captured once and used for the body's lifetime;
 * callers must not modify the file while it is being uploaded.
 *
 * ## Transport handling
 *
 * [FileRequestBody] is a distinct public type so transports can stream directly from disk
 * without buffering the full payload in memory. Neither built-in transport issues a kernel
 * `sendfile(2)` syscall: OkHttp's adapter reads the file slice in an Okio loop, and the JDK
 * transport pipes [writeTo] through a writer thread.
 *
 * The default [writeTo] uses `FileChannel.transferTo` against a
 * `Channels.newChannel(sink.outputStream())` target and raises an [IOException] on a short
 * write.
 *
 * ## Thread-safety
 *
 * Immutable after construction. The file handle is opened fresh on each [writeTo], so
 * concurrent sends are safe at the body level (the file itself must not be mutated during).
 *
 * @param file Path to the file. Must exist and be a regular file at construction time.
 * @param mediaType Optional Content-Type for the body.
 * @param position Starting byte offset within the file.
 * @param explicitCount Number of bytes to send starting at [position], or `-1` to send the
 *   rest of the file. Stored after resolution in [count].
 */
public class FileRequestBody
    @JvmOverloads
    constructor(
        public val file: Path,
        private val mediaType: MediaType? = null,
        public val position: Long = 0,
        explicitCount: Long = -1,
    ) : RequestBody() {
        /** The exact number of bytes this body will upload, captured at construction time. */
        public val count: Long

        init {
            require(position >= 0) { "position must be non-negative (got $position)" }
            require(explicitCount == -1L || explicitCount >= 0) {
                "count must be non-negative or -1 to mean 'rest of file' (got $explicitCount)"
            }
            if (!Files.exists(file)) {
                throw NoSuchFileException(file.toString()).apply {
                    initCause(IllegalArgumentException("File does not exist: $file"))
                }
            }
            require(Files.isRegularFile(file)) {
                "File must be a regular file (not a directory or special file): $file"
            }
            val fileSize = Files.size(file)
            require(position <= fileSize) {
                "position $position exceeds file size $fileSize for $file"
            }
            count = if (explicitCount >= 0) explicitCount else fileSize - position
            require(position + count <= fileSize) {
                "position + count (${position + count}) exceeds file size $fileSize for $file"
            }
        }

        override fun mediaType(): MediaType? = mediaType

        override fun contentLength(): Long = count

        override fun isReplayable(): Boolean = true

        @Throws(IOException::class)
        override fun writeTo(sink: BufferedSink) {
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                // `Channels.newChannel(OutputStream)` returns a WritableByteChannel whose
                // `close()` ALSO closes the underlying OutputStream (per JDK docs). We do NOT
                // close `target` explicitly here because doing so would close `sink.outputStream()`,
                // which is owned by the caller. The wrapper is not AutoCloseable-managed; it will
                // be reclaimed by GC normally.
                val target = Channels.newChannel(sink.outputStream())
                var transferred = 0L
                while (transferred < count) {
                    val n = channel.transferTo(position + transferred, count - transferred, target)
                    if (n <= 0) break
                    transferred += n
                }
                if (transferred < count) {
                    throw IOException(
                        "FileRequestBody short-write for $file: transferred $transferred of $count bytes",
                    )
                }
            }
        }
    }
