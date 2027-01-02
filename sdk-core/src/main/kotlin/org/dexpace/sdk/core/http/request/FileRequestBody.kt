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
 * of truth — and supports byte-range slicing via [offset] and [length].
 *
 * ## Validation
 *
 * The constructor validates fail-fast: the file must exist, must be a regular file (not a
 * directory or special file), and `offset + length` must not exceed the file size at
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
 * whole, and throws an [IOException] when the file ends before [length] bytes.
 *
 * ## Thread-safety
 *
 * Immutable after construction. The file handle is opened fresh on each [writeTo], so
 * concurrent sends are safe at the body level (the file itself must not be mutated during).
 *
 * @param file Path to the file. Must exist and be a regular file at construction time.
 * @param mediaType Optional Content-Type for the body.
 * @param offset Starting byte offset within the file.
 * @param length Number of bytes to send starting at [offset], or `-1` to send the
 *   rest of the file. The [length] property holds the resolved count, never `-1`.
 */
public class FileRequestBody
    @JvmOverloads
    @Throws(IOException::class)
    constructor(
        public val file: Path,
        private val mediaType: MediaType? = null,
        public val offset: Long = 0,
        length: Long = -1,
    ) : RequestBody() {
        /** The exact number of bytes this body will upload, captured at construction time. */
        public val length: Long

        init {
            require(offset >= 0) { "offset must be non-negative (got $offset)" }
            require(length == -1L || length >= 0) {
                "length must be non-negative or -1 to mean 'rest of file' (got $length)"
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
            require(offset <= fileSize) {
                "offset $offset exceeds file size $fileSize for $file"
            }
            this.length = if (length >= 0) length else fileSize - offset
            require(this.length <= fileSize - offset) {
                "offset $offset + length ${this.length} exceeds file size $fileSize for $file"
            }
        }

        override fun mediaType(): MediaType? = mediaType

        override fun contentLength(): Long = length

        override fun isReplayable(): Boolean = true

        @Throws(IOException::class)
        override fun writeTo(sink: BufferedSink) {
            // Not `transferTo` into `Channels.newChannel(sink.outputStream())`: that channel is interruptible, so
            // interrupting this thread would close the transport's sink, still in use, from the interrupting thread.
            FileChannel.open(file, StandardOpenOption.READ).use { channel ->
                copyExactly(Channels.newInputStream(channel.position(offset)), sink, length, FILE_CHUNK_BYTES)
            }
        }
    }

// Every chunk is a system call here, and 8 KiB ones measurably slow a large upload.
private const val FILE_CHUNK_BYTES = 64 * 1024
