/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.io

import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.nio.charset.Charset

/**
 * A [BufferedSink] that mirrors written bytes into a [Tap] (or a [Buffer] via the convenience
 * constructor) while forwarding the full payload to a primary sink (`IO-25`..`IO-29`).
 *
 * Used by `ObservedRequestBody` to capture bounded request previews for body logging without
 * breaking the streaming write to the transport sink.
 *
 * ## Thread-safety
 *
 * Not thread-safe. A single in-flight request writes through one [TeeSink] from one thread.
 *
 * ## Cancellation
 *
 * Forwards to [primary] without adding its own interrupt handling; the wrapped primary sink
 * is responsible for honoring `Thread.interrupt()` per the SDK's blocking-call contract.
 *
 * ## Performance
 *
 * Byte-array and `OutputStream` writes mirror directly into [tap] and forward directly to
 * [primary] without staging. String writes (`writeUtf8`, `writeString`) encode **once** into a
 * lazily allocated, reused staging buffer, then mirror up to the remaining [tapLimit] budget
 * before draining ownership into [primary]. Once [tapLimit] is reached (or when `tapLimit <= 0`),
 * mirroring stops entirely and only [Tap.onOverflow] is notified with the byte count while the
 * **full** payload continues to [primary].
 */
internal class TeeSink internal constructor(
    private val primary: BufferedSink,
    private val tap: Tap,
    private val provider: IoProvider,
    tapLimit: Long = Long.MAX_VALUE,
) : BufferedSink {
    /**
     * Convenience constructor mirroring up to [tapLimit] bytes into [tap] via [BufferTap]
     * (`IO-25`..`IO-29`).
     */
    internal constructor(
        primary: BufferedSink,
        tap: Buffer,
        provider: IoProvider,
        tapLimit: Long = Long.MAX_VALUE,
    ) : this(primary, BufferTap(tap), provider, tapLimit)

    /**
     * Consumer receiving mirrored slices and skipped byte counts from a [TeeSink].
     *
     * Every callback fires **before** the corresponding write reaches the primary sink (`IO-27`)
     * and carries the full write's `totalByteCount` alongside any mirrored prefix so concurrent
     * snapshot readers can observe preview bytes and total byte counts atomically.
     */
    internal interface Tap {
        /**
         * Mirrors [copyCount] leading bytes (`> 0`) from [source] without consuming [source],
         * recording [totalByteCount] (`>= copyCount`) total bytes written.
         */
        @Throws(IOException::class)
        fun onBuffer(
            source: Buffer,
            copyCount: Long,
            totalByteCount: Long,
        )

        /**
         * Mirrors [copyCount] bytes (`> 0`) from `source[offset until offset + copyCount]`,
         * recording [totalByteCount] (`>= copyCount`) total bytes written.
         */
        fun onBytes(
            source: ByteArray,
            offset: Int,
            copyCount: Int,
            totalByteCount: Long,
        )

        /** Mirrors a single byte written through `outputStream().write(Int)`. */
        fun onByte(byte: Byte)

        /** Records [byteCount] bytes forwarded to the primary sink after the tap cap was reached. */
        fun onOverflow(byteCount: Long)
    }

    private val effectiveTapLimit: Long = tapLimit.coerceAtLeast(0L)

    /** Lazily allocated staging area for string writes and [writeAll]. */
    private var scratch: Buffer? = null

    /** Bytes mirrored into [tap] so far; mirroring stops once this reaches [effectiveTapLimit]. */
    private var mirrored: Long = 0L

    /** Total bytes written through this tee into [primary], regardless of [effectiveTapLimit]. */
    internal var totalBytesWritten: Long = 0L
        private set

    /**
     * Direct buffer access is unsupported on a `TeeSink`: writes into the buffer would bypass
     * mirroring or the primary sink, silently corrupting the wire body (`IO-28`).
     */
    override val buffer: Buffer
        get() =
            throw UnsupportedOperationException(
                "TeeSink does not expose a backing buffer; use the typed write methods so " +
                    "bytes reach both the primary sink and the tap.",
            )

    @Throws(IOException::class)
    override fun write(
        source: Buffer,
        byteCount: Long,
    ) {
        require(byteCount >= 0L) { "byteCount < 0: $byteCount" }
        if (byteCount > source.size) {
            throw EOFException("byteCount=$byteCount exceeds source.size=${source.size}")
        }
        if (byteCount > 0L) {
            mirrorBuffer(source, byteCount)
        }
        primary.write(source, byteCount)
    }

    @Throws(IOException::class)
    override fun flush() {
        primary.flush()
    }

    @Throws(IOException::class)
    override fun close() {
        primary.close()
    }

    @Throws(IOException::class)
    override fun write(source: ByteArray): BufferedSink = write(source, 0, source.size)

    @Throws(IOException::class)
    override fun write(
        source: ByteArray,
        offset: Int,
        byteCount: Int,
    ): BufferedSink {
        checkByteArrayRange(source.size, offset, byteCount)
        if (byteCount > 0) {
            mirrorBytes(source, offset, byteCount)
        }
        primary.write(source, offset, byteCount)
        return this
    }

    @Throws(IOException::class)
    override fun writeAll(source: Source): Long {
        val stage = ensureScratch()
        var total = 0L
        try {
            while (true) {
                val read = source.readStrict(stage, SCRATCH_BYTES)
                if (read == -1L) {
                    break
                }
                drainScratch(stage)
                total += read
            }
        } finally {
            if (stage.size > 0L) {
                stage.clear()
            }
        }
        return total
    }

    @Throws(IOException::class)
    override fun writeUtf8(string: String): BufferedSink = staged { it.writeUtf8(string) }

    @Throws(IOException::class)
    override fun writeUtf8(
        string: String,
        beginIndex: Int,
        endIndex: Int,
    ): BufferedSink = staged { it.writeUtf8(string, beginIndex, endIndex) }

    @Throws(IOException::class)
    override fun writeString(
        string: String,
        charset: Charset,
    ): BufferedSink = staged { it.writeString(string, charset) }

    @Throws(IOException::class)
    override fun outputStream(): OutputStream {
        val primaryStream = primary.outputStream()
        return object : OutputStream() {
            override fun write(b: Int) {
                if (mirrored < effectiveTapLimit) {
                    tap.onByte(b.toByte())
                    mirrored += 1L
                } else {
                    tap.onOverflow(1L)
                }
                totalBytesWritten += 1L
                primaryStream.write(b)
            }

            override fun write(
                b: ByteArray,
                off: Int,
                len: Int,
            ) {
                checkByteArrayRange(b.size, off, len)
                if (len > 0) {
                    mirrorBytes(b, off, len)
                }
                primaryStream.write(b, off, len)
            }

            override fun flush() {
                primaryStream.flush()
            }

            override fun close() {
                primaryStream.close()
            }
        }
    }

    @Throws(IOException::class)
    override fun emit(): BufferedSink {
        primary.emit()
        return this
    }

    private fun ensureScratch(): Buffer = scratch ?: provider.buffer().also { scratch = it }

    private inline fun staged(encode: (Buffer) -> Unit): BufferedSink {
        val stage = ensureScratch()
        try {
            encode(stage)
            drainScratch(stage)
        } finally {
            if (stage.size > 0L) {
                stage.clear()
            }
        }
        return this
    }

    @Throws(IOException::class)
    private fun drainScratch(stage: Buffer) {
        val staged = stage.size
        if (staged == 0L) {
            return
        }
        try {
            mirrorBuffer(stage, staged)
            primary.write(stage, staged)
        } finally {
            if (stage.size > 0L) {
                stage.clear()
            }
        }
    }

    @Throws(IOException::class)
    private fun mirrorBuffer(
        source: Buffer,
        byteCount: Long,
    ) {
        val copy = tapAllowance(byteCount)
        if (copy > 0L) {
            tap.onBuffer(source, copy, byteCount)
            mirrored += copy
        } else {
            tap.onOverflow(byteCount)
        }
        totalBytesWritten += byteCount
    }

    private fun mirrorBytes(
        source: ByteArray,
        offset: Int,
        byteCount: Int,
    ) {
        val total = byteCount.toLong()
        val copy = tapAllowance(total).toInt()
        if (copy > 0) {
            tap.onBytes(source, offset, copy, total)
            mirrored += copy.toLong()
        } else {
            tap.onOverflow(total)
        }
        totalBytesWritten += total
    }

    private fun tapAllowance(requested: Long): Long = minOf(requested, (effectiveTapLimit - mirrored).coerceAtLeast(0L))

    /** Default [Tap] copying mirrored prefixes into a caller-supplied [Buffer]. */
    private class BufferTap(
        private val target: Buffer,
    ) : Tap {
        private var singleByte: ByteArray? = null

        @Throws(IOException::class)
        override fun onBuffer(
            source: Buffer,
            copyCount: Long,
            totalByteCount: Long,
        ) {
            source.copyTo(target, 0L, copyCount)
        }

        override fun onBytes(
            source: ByteArray,
            offset: Int,
            copyCount: Int,
            totalByteCount: Long,
        ) {
            target.write(source, offset, copyCount)
        }

        override fun onByte(byte: Byte) {
            val single = singleByte ?: ByteArray(1).also { singleByte = it }
            single[0] = byte
            target.write(single, 0, 1)
        }

        override fun onOverflow(byteCount: Long) {
            // Buffer taps track only mirrored bytes; totalBytesWritten lives on TeeSink.
        }
    }

    private companion object {
        /** Per-chunk pump size for [writeAll] — matches Okio's segment size to favor the fast path. */
        const val SCRATCH_BYTES: Long = 8 * 1024
    }
}

private fun checkByteArrayRange(
    arraySize: Int,
    offset: Int,
    byteCount: Int,
) {
    if (offset < 0 || byteCount < 0 || offset > arraySize - byteCount) {
        throw IndexOutOfBoundsException("offset=$offset, byteCount=$byteCount, size=$arraySize")
    }
}
