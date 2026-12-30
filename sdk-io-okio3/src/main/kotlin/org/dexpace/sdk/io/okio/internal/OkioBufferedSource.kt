/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.io.okio.internal

import org.dexpace.sdk.core.io.Buffer
import org.dexpace.sdk.core.io.BufferedSource
import java.io.IOException
import java.io.InputStream
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Okio-backed implementation of [BufferedSource]. Wraps an [okio.BufferedSource] and forwards
 * every method.
 *
 * ## Thread-safety
 *
 * Not safe for concurrent use. The atomic flags are only used to make close state visible
 * across threads (e.g. when a slice on one thread detects parent closure on another); the
 * source itself is not intended for concurrent reads.
 *
 * ## Close semantics
 *
 * Two separate flags govern closure:
 * - [closed] — per-instance; guards THIS source's own [delegate.close] call (single-shot).
 * - [rootClosed] — shared with every slice/peek spawned from the ROOT; signals "parent is gone"
 *   to derived views WITHOUT blocking the root from closing its own delegate.
 *
 * The root source flips [rootClosed] on close so that all outstanding slices start throwing.
 * A peek view (constructed via [peek]) shares [rootClosed] but has its own [closed];
 * closing the peek does NOT win the parent's flag and therefore does NOT prevent the root's
 * later [close] from reaching [delegate.close].
 */
internal class OkioBufferedSource private constructor(
    internal val delegate: okio.BufferedSource,
    /**
     * Shared closed-state passed DOWN to slices so they can detect parent closure.
     * Only the ROOT source sets this flag on close; peek views share it read-only.
     */
    private val rootClosed: AtomicBoolean,
    /** Whether THIS specific instance owns the [rootClosed] flag (i.e. it is the root). */
    private val isRoot: Boolean,
) : BufferedSource {
    /** Guards [delegate.close] for THIS instance — never shared. */
    private val closed = AtomicBoolean(false)

    /**
     * Primary constructor: creates a ROOT source with its own fresh [rootClosed] flag.
     * Only the root sets [rootClosed] on close.
     */
    constructor(delegate: okio.BufferedSource) : this(delegate, AtomicBoolean(false), isRoot = true)

    /**
     * Internal constructor for peek views: shares the root's [rootClosed] flag but is NOT
     * the root — it will not flip [rootClosed] on close.
     */
    private constructor(delegate: okio.BufferedSource, rootClosed: AtomicBoolean) :
        this(delegate, rootClosed, isRoot = false)

    override val buffer: Buffer by lazy(LazyThreadSafetyMode.NONE) { OkioBuffer(delegate.buffer) }

    private fun checkOpen() {
        if (closed.get() || rootClosed.get()) throw IOException("source closed")
    }

    @Throws(IOException::class)
    override fun read(
        sink: Buffer,
        byteCount: Long,
    ): Long {
        checkOpen()
        require(byteCount >= 0) { "byteCount must be non-negative (got $byteCount)" }
        // Hoisted ABOVE the OkioBuffer fast path: Okio's BufferedSource.read returns -1 on an
        // exhausted source even when byteCount == 0, which violates the Source contract (a
        // zero-byte read must return 0, never EOF). Checking here keeps the fast path and slow
        // path in agreement.
        if (byteCount == 0L) return 0L
        if (sink is OkioBuffer) return delegate.read(sink.delegate, byteCount)
        if (delegate.exhausted()) return -1L
        // Force Okio to pull at least one segment from the transport so we can move bytes
        // in bulk; without this the staging buffer can sit at 0 and we'd degrade to a
        // one-byte-per-call loop.
        delegate.require(1L)
        val available = minOf(byteCount, delegate.buffer.size)
        val bytes = delegate.readByteArray(available)
        sink.write(bytes)
        return bytes.size.toLong()
    }

    @Throws(IOException::class)
    override fun close() {
        // Single-shot: each instance closes its own delegate exactly once.
        if (closed.compareAndSet(false, true)) {
            delegate.close()
        }
        // The root also signals all outstanding slices that the parent is gone.
        if (isRoot) {
            rootClosed.set(true)
        }
    }

    @Throws(IOException::class)
    override fun isExhausted(): Boolean {
        checkOpen()
        return delegate.exhausted()
    }

    @Throws(IOException::class)
    override fun readByte(): Byte {
        checkOpen()
        return delegate.readByte()
    }

    @Throws(IOException::class)
    override fun readByteArray(): ByteArray {
        checkOpen()
        return delegate.readByteArray()
    }

    @Throws(IOException::class)
    override fun readByteArray(byteCount: Long): ByteArray {
        checkOpen()
        return delegate.readByteArray(byteCount)
    }

    @Throws(IOException::class)
    override fun readUtf8(): String {
        checkOpen()
        return delegate.readUtf8()
    }

    @Throws(IOException::class)
    override fun readUtf8(byteCount: Long): String {
        checkOpen()
        return delegate.readUtf8(byteCount)
    }

    @Throws(IOException::class)
    override fun readUtf8Line(): String? {
        checkOpen()
        return delegate.readUtf8Line()
    }

    @Throws(IOException::class)
    override fun readString(charset: Charset): String {
        checkOpen()
        return delegate.readString(charset)
    }

    // Share `rootClosed` with the peek view so closing the ROOT invalidates outstanding
    // peeks. The peek view is not the root — it will not flip rootClosed on its own close.
    // Reading from the peek itself does not advance the parent (Okio's `peek()` contract);
    // close-state propagation is the only thing this wrapper adds.
    override fun peek(): BufferedSource = OkioBufferedSource(delegate.peek(), rootClosed)

    override fun inputStream(): InputStream {
        val raw = delegate.inputStream()
        return object : InputStream() {
            override fun read(): Int {
                checkOpen()
                return raw.read()
            }

            override fun read(
                b: ByteArray,
                off: Int,
                len: Int,
            ): Int {
                checkOpen()
                return raw.read(b, off, len)
            }

            override fun available(): Int {
                checkOpen()
                return raw.available()
            }

            override fun close() {
                this@OkioBufferedSource.close()
            }
        }
    }

    @Throws(IOException::class)
    override fun skip(byteCount: Long) {
        checkOpen()
        delegate.skip(byteCount)
    }

    override fun slice(
        offset: Long,
        byteCount: Long,
    ): BufferedSource {
        require(offset >= 0) { "offset must be non-negative (got $offset)" }
        require(byteCount >= 0) { "byteCount must be non-negative (got $byteCount)" }
        // peek() shares segments with the parent — no copy. The offset skip is deferred
        // until first read so that `offset > source.size` surfaces as EOF on read, not at
        // construction (per the BufferedSource.slice contract).
        return SlicedOkioBufferedSource(
            peeked = delegate.peek(),
            maxBytes = byteCount,
            pendingSkip = offset,
            rootClosed = rootClosed,
        )
    }
}
