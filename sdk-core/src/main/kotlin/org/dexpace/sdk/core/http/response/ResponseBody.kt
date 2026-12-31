/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.http.common.MediaType
import org.dexpace.sdk.core.instrumentation.LeakDetector
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.io.BufferedSource
import org.dexpace.sdk.core.io.Io
import java.io.Closeable
import java.io.IOException
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Represents the body of an HTTP response.
 *
 * A `ResponseBody` exposes the raw bytes of an HTTP response through a single [source] accessor
 * returning a [BufferedSource]. The body **must be closed** after use to release the underlying
 * connection — prefer Kotlin's `use {}` or Java's try-with-resources, and close it explicitly even
 * when the body is skipped without reading.
 *
 * This class depends only on the SDK's [BufferedSource] I/O seam with no external dependencies,
 * making it compatible with JDK 8+ and safe to use from platform threads, virtual threads, Kotlin
 * coroutines, and reactive schedulers. Reading from [source] performs blocking I/O; callers in
 * non-blocking contexts should dispatch to an appropriate scheduler (e.g., `Dispatchers.IO`,
 * `Schedulers.boundedElastic()`).
 *
 * ## Thread safety
 *
 * Instances are **not** thread-safe. The [BufferedSource] returned by [source] should be read
 * from a single thread only. For repeatable in-memory access, materialize the response with
 * [Response.buffer].
 *
 * ## Replayability contract
 *
 * A body where [isReplayable] returns `true` (such as [EMPTY] or a copy returned by
 * [Response.buffer]) returns a fresh [BufferedSource] positioned at byte 0 on every [source] call.
 * Any other body is single-use: every call to [source] returns the same [BufferedSource] (`HTTP-41`),
 * and once that source is consumed, the bytes are gone. Use [Response.buffer] for repeatable
 * access, or [Response.peek] for a bounded lookahead preview.
 */
public abstract class ResponseBody : Closeable {
    /**
     * Returns the media type of the response body, or `null` if unknown.
     */
    public abstract fun mediaType(): MediaType?

    /**
     * Returns the content length, or `-1` if unknown.
     */
    public abstract fun contentLength(): Long

    /**
     * Returns `true` when this body can be read repeatedly: every [source] call returns a fresh
     * [BufferedSource] starting from byte 0. Returns `false` for single-use streamed bodies, where
     * every [source] call returns the same [BufferedSource].
     */
    public open fun isReplayable(): Boolean = false

    /**
     * Returns a [BufferedSource] to read the response body. When [isReplayable] is `true`, each
     * call returns a fresh source from byte 0; otherwise every call returns the same source.
     */
    public abstract fun source(): BufferedSource

    /**
     * Reads the entire body and returns it decoded as a [String]. The body is closed whether or
     * not the read succeeds.
     *
     * @param charset The character set to use for decoding. Defaults to the charset declared in
     *   the body's Content-Type media type, falling back to UTF-8 when none is declared or it is
     *   unrecognized.
     * @throws org.dexpace.sdk.core.errors.SdkException If an I/O error occurs while reading or
     *   closing.
     */
    @JvmOverloads
    public fun string(charset: Charset = mediaType()?.charset ?: Charsets.UTF_8): String {
        val text =
            try {
                source().readString(charset)
            } catch (t: Throwable) {
                val closed = closeSuppressing(this, t)
                throw if (closed is IOException) closed.toSdkException() else closed
            }
        try {
            close()
        } catch (io: IOException) {
            throw io.toSdkException()
        }
        return text
    }

    /**
     * Reads the entire body and returns it as a [ByteArray]. The body is closed whether or not the
     * read succeeds.
     *
     * @throws org.dexpace.sdk.core.errors.SdkException If an I/O error occurs while reading or
     *   closing.
     */
    public fun bytes(): ByteArray {
        val data =
            try {
                source().readByteArray()
            } catch (t: Throwable) {
                val closed = closeSuppressing(this, t)
                throw if (closed is IOException) closed.toSdkException() else closed
            }
        try {
            close()
        } catch (io: IOException) {
            throw io.toSdkException()
        }
        return data
    }

    /**
     * Closes the response body and releases any transport resources.
     *
     * Implementations must release the underlying source (or whatever transport handle the
     * body owns) and must be idempotent — `close()` may be called more than once and any
     * call after the first should be a no-op. Implementations must not assume [source] has
     * been invoked: a caller that decides to skip the body still needs `close()` to release
     * the connection.
     *
     * @throws IOException If an I/O error occurs while releasing resources.
     */
    @Throws(IOException::class)
    abstract override fun close()

    /**
     * Stateless empty body kept strictly private to [ResponseBody] so no external thread can
     * initialize this subclass independently of [ResponseBody] (preventing class-init deadlock).
     */
    private class EmptyResponseBody : ResponseBody() {
        override fun mediaType(): MediaType? = null

        override fun contentLength(): Long = 0L

        override fun isReplayable(): Boolean = true

        override fun source(): BufferedSource = Io.provider.source(EMPTY_BYTES)

        override fun close() {
            // Stateless shared empty body; nothing to release.
        }
    }

    /**
     * Factory entry point for adapter / test code that already holds a [BufferedSource].
     */
    public companion object {
        private val EMPTY_BYTES: ByteArray = ByteArray(0)

        /**
         * Shared empty [ResponseBody] used as the default for bodyless responses (such as `204` or
         * `HEAD`). Reports `contentLength() == 0`, `mediaType() == null`, `isReplayable() == true`,
         * returns a fresh empty source from [source], and makes [close] a no-op.
         */
        @JvmField
        public val EMPTY: ResponseBody = EmptyResponseBody()

        /**
         * Creates a new response body wrapping [source]. The returned body is single-use
         * (single underlying [BufferedSource]); use [Response.buffer] for repeatable reads.
         *
         * When the opt-in leak detector is enabled
         * ([org.dexpace.sdk.core.config.Configuration.DEXPACE_LEAK_DETECTION]), a body from this factory
         * that is garbage-collected without being closed is logged once at `WARN`. It is never closed
         * for you.
         *
         * @param contentLength The length of the content, or `-1` if unknown.
         * @param mediaType The media type, or `null` if unknown.
         */
        @JvmStatic
        @JvmOverloads
        public fun create(
            source: BufferedSource,
            mediaType: MediaType? = null,
            contentLength: Long = -1L,
        ): ResponseBody =
            object : ResponseBody() {
                private val closed = AtomicBoolean(false)

                // Opt-in leak detection: null (one static read, no allocation) unless enabled.
                private val leakTracker: LeakDetector.Tracker? = LeakDetector.track(this, LEAK_DESCRIPTION)

                override fun mediaType(): MediaType? = mediaType

                override fun contentLength(): Long = contentLength

                override fun source(): BufferedSource = source

                override fun close() {
                    // Honor the idempotent-close contract even if the wrapped source throws on a
                    // second close: only the first call reaches through to the source.
                    if (closed.compareAndSet(false, true)) {
                        leakTracker?.markClosed()
                        source.close()
                    }
                }
            }

        /** Resource label used in leak reports for bodies built by [create]. */
        private const val LEAK_DESCRIPTION: String = "ResponseBody"
    }
}
