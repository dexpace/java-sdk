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
 * [FileRequestBody] is a distinct public type so a transport can recognize a file and send it its
 * own way. Neither built-in transport does: OkHttp calls [writeTo] on the thread that sends, and
 * the JDK transport pipes a file over 64 KiB through a writer thread.
 *
 * [writeTo] copies the slice in chunks of at most 64 KiB, so a large file is never held in memory
 * whole, and throws an [IOException] when the file ends before [count] bytes.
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
            // Not `transferTo` into `Channels.newChannel(sink.outputStream())`: that channel is interruptible, so
            // interrupting this thread would close the transport's sink, still in use, from the interrupting thread.
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                copyExactly(Channels.newInputStream(channel.position(position)), sink, count, FILE_CHUNK_BYTES)
            }
        }
    }

// Every chunk is a system call here, and 8 KiB ones measurably slow a large upload.
private const val FILE_CHUNK_BYTES = 64 * 1024
