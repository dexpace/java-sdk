/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.ResponseBody
import org.dexpace.sdk.core.http.response.fireAbortHandle
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.LeakDetector
import org.dexpace.sdk.core.internal.closeSuppressing
import org.dexpace.sdk.core.io.BufferedSource
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * An [AutoCloseable] [Iterable] of [ServerSentEvent] whose lifecycle is bound to the
 * underlying HTTP response.
 *
 * `SseStream` closes the [resource] it was opened over — typically the
 * [org.dexpace.sdk.core.http.response.Response] (or its body) — whenever the stream is
 * [closed][close], whether that close is explicit, via a `use {}` / try-with-resources block,
 * implicit when iteration runs to completion, or implicit when the backing reader fails
 * mid-stream. This mirrors the close-on-partial-consume invariant
 * [org.dexpace.sdk.core.pagination.PagedIterable] enforces: a consumer that pulls only the
 * first few events and walks away never strands the response body or its pooled connection.
 *
 * Unlike the bare [Sequence] returned by [BufferedSource.readServerSentEvents], an `SseStream`
 * **owns** the response. The [ServerSentEventReader] it drives is single-pass and stateful, so
 * the stream is single-pass too:
 *
 * - [iterator] may be called **once**. A second call throws [IllegalStateException]; this
 *   surfaces the previously documented "do not iterate twice" warning as an enforced guard.
 * - Once [close] has run, [iterator] (and any further pulls from an in-flight iterator) throw
 *   [IllegalStateException] — the is-closed guard.
 * - When the backing reader reports end-of-stream the iterator terminates cleanly **and**
 *   closes the stream, releasing the response without a separate [close] call.
 * - When the backing reader **fails** mid-stream the error propagates to the caller, but the
 *   response is released first, so even a consumer iterating without `use {}` does not strand
 *   the connection. A failure to release is attached to the reader error as a suppressed
 *   throwable.
 *
 * `close()` is idempotent and propagates to [resource] exactly once. The underlying response
 * `close()` is itself expected to be idempotent, so a redundant [close] here is harmless. A
 * release failure during **automatic** cleanup (clean end-of-stream) is logged at `WARN` and
 * otherwise swallowed — the events were already delivered, so it must not turn a successful read
 * into a thrown result; a release failure during an **explicit** [close] is propagated to the
 * caller.
 *
 * When the opt-in leak detector is enabled ([org.dexpace.sdk.core.config.Configuration.DEXPACE_LEAK_DETECTION]),
 * a stream that is garbage-collected without being closed is logged once at `WARN`. The unclosed
 * response body it owns is reported too, when that body is tracked. Nothing is closed for you.
 *
 * **Threading**: not thread-safe for iteration — drive a single iterator from one thread, as
 * with the backing reader. [close] is safe to call from another thread (e.g. to cancel a
 * long-lived stream); one atomic state coordinates ownership of [resource] (#260, SD-83, SSE-31):
 *
 * - A [close] observed **between** pulls closes [resource] at once on the calling thread and
 *   ends iteration cleanly on the next pull.
 * - A [close] arriving **during** an in-flight read leaves [resource]'s single-threaded buffer
 *   (IO-37) to the reading thread and fires the abort handle of the response, or of the response
 *   whose body [resource] is, to unblock the read; the reading thread releases [resource] once when
 *   its read returns. A response whose handle does not reach the exchange being read, such as a copy
 *   given a body that wraps another response's, or a [resource] of any other type, ends its blocked
 *   read only when that read returns.
 *
 * @property reader The WHATWG parser driving the byte stream. Owned by this stream.
 * @property resource The response (or body) whose lifecycle this stream governs; closed once
 *   when the stream closes.
 * @property logger Structured logger used to report a close failure during automatic
 *   end-of-stream cleanup (where the failure cannot otherwise surface to the caller).
 */
public class SseStream private constructor(
    private val reader: ServerSentEventReader,
    private val resource: Closeable,
    private val logger: ClientLogger,
) : AutoCloseable, Iterable<ServerSentEvent> {
    private val state = AtomicInteger(STATE_OPEN)
    private val iteratorTaken = AtomicBoolean(false)

    // Opt-in leak detection: null (one static read, no allocation) unless enabled.
    private val leakTracker: LeakDetector.Tracker? = LeakDetector.track(this, LEAK_DESCRIPTION)

    /**
     * Returns the single-pass iterator over the stream's events.
     *
     * Each pull advances the backing [ServerSentEventReader]. When the reader signals
     * end-of-stream the iterator terminates and the stream is [closed][close] eagerly, so a
     * fully consumed stream needs no explicit `close()`.
     *
     * @throws IllegalStateException if the stream is already closed, or if [iterator] was
     *   already called on this instance (the stream is single-pass).
     */
    override fun iterator(): Iterator<ServerSentEvent> {
        check(state.get() < STATE_CLOSING_IN_READ) { "SseStream is closed" }
        check(iteratorTaken.compareAndSet(false, true)) {
            "SseStream is single-pass; iterator() may only be called once"
        }
        return SseIterator()
    }

    /** Whether the iterator's next event is already parsed, so that pulling it reads nothing. */
    @get:JvmSynthetic
    internal val hasParsedEvent: Boolean get() = reader.hasParsedEvent

    /**
     * Closes the stream and the underlying [resource]. Idempotent: only the first call
     * transitions state and either closes [resource] directly (when no read is in progress) or
     * fires the [Response] abort handle so the reading thread releases [resource] when its read
     * returns (#260, SD-83, SSE-31). A failure to release [resource] on an immediate close is
     * propagated to the caller.
     */
    override fun close() {
        while (true) {
            when (state.get()) {
                STATE_OPEN -> {
                    if (state.compareAndSet(STATE_OPEN, STATE_CLOSED)) {
                        leakTracker?.closed()
                        resource.close()
                        return
                    }
                }
                STATE_READING -> {
                    if (state.compareAndSet(STATE_READING, STATE_CLOSING_IN_READ)) {
                        fireAbortHandle()
                        return
                    }
                }
                else -> return
            }
        }
    }

    /**
     * Releases [resource] exactly once on an iterator-driven terminal path (clean end-of-stream,
     * a [SseEventMapper.Result.Done] sentinel from a wrapping [TypedSseStream], or a mid-stream
     * reader/mapper failure), where the caller is not the one invoking [close] and a failure to
     * release must not become the iteration's outcome. A close failure is attached to [primary] as
     * a suppressed throwable when an error is in flight; when there is no [primary] to carry it
     * (a clean terminal path) the failure is logged at `WARN` and swallowed, since the events were
     * already delivered.
     */
    @JvmSynthetic
    internal fun releaseQuietly(primary: Throwable?) {
        while (true) {
            when (state.get()) {
                STATE_OPEN -> {
                    if (state.compareAndSet(STATE_OPEN, STATE_CLOSED)) {
                        closeResourceQuietly(primary)
                        return
                    }
                }
                STATE_READING -> {
                    if (state.compareAndSet(STATE_READING, STATE_CLOSING_IN_READ)) {
                        fireAbortHandle()
                        return
                    }
                }
                else -> return
            }
        }
    }

    private fun releaseAfterRead(primary: Throwable?) {
        val prev = state.getAndSet(STATE_CLOSED)
        if (prev == STATE_READING || prev == STATE_CLOSING_IN_READ) {
            closeResourceQuietly(primary)
        }
    }

    private fun closeResourceQuietly(primary: Throwable?) {
        leakTracker?.closed()
        if (primary != null) {
            val result = closeSuppressing(resource, primary)
            if (result !== primary) {
                throw result
            }
            return
        }
        try {
            resource.close()
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (closeError: Throwable) {
            logger.atWarning()
                .event("sse.close.failed")
                .cause(closeError)
                .log("Failed to release the SSE response during end-of-stream cleanup")
        }
    }

    private fun fireAbortHandle() {
        when (resource) {
            is Response -> resource.fireAbortHandle()
            is ResponseBody -> fireAbortHandle(resource.abortHandle)
        }
    }

    private inner class SseIterator : AbstractIterator<ServerSentEvent>() {
        override fun computeNext() {
            // An out-of-band close() observed between pulls ends iteration cleanly rather than
            // reading from a resource that is being torn down.
            if (!state.compareAndSet(STATE_OPEN, STATE_READING)) {
                done()
                return
            }
            val event =
                try {
                    reader.next()
                } catch (readerError: Throwable) {
                    // A mid-stream reader failure (including cancellation of an in-flight read)
                    // releases the response on the reading thread before propagating; any release
                    // failure is attached as suppressed.
                    releaseAfterRead(readerError)
                    throw readerError
                }
            if (!state.compareAndSet(STATE_READING, STATE_OPEN)) {
                // close() raced this read: leave no event delivered after close and release now
                // that the reader no longer touches the buffer.
                done()
                releaseAfterRead(primary = null)
                return
            }
            if (event == null) {
                done()
                releaseQuietly(primary = null)
                return
            }
            setNext(event)
        }
    }

    public companion object {
        /**
         * Opens an [SseStream] that parses [source] and, when closed, closes [resource].
         *
         * Typical use binds [resource] to the originating
         * [org.dexpace.sdk.core.http.response.Response] so closing the stream releases the
         * response body and its connection:
         *
         * ```
         * SseStream.from(response.body!!.source(), response).use { stream ->
         *     for (event in stream) { /* handle event */ }
         * }
         * ```
         *
         * [source] and [resource] may be the same object when the source itself owns the
         * transport handle.
         *
         * @param source The byte stream to parse as Server-Sent Events.
         * @param resource The handle to close when the stream closes: the response, or its body. With
         *   any other handle, a [close] from another thread does not end a read already blocked.
         */
        @JvmStatic
        public fun from(
            source: BufferedSource,
            resource: Closeable,
        ): SseStream = fromReader(ServerSentEventReader(source), resource)

        /**
         * Opens an [SseStream] over a pre-built [reader], closing [resource] when the stream
         * closes. Use when the caller already holds a configured [ServerSentEventReader].
         *
         * @param reader The parser to drive. Owned by the returned stream.
         * @param resource The handle to close when the stream closes.
         */
        @JvmStatic
        public fun fromReader(
            reader: ServerSentEventReader,
            resource: Closeable,
        ): SseStream = SseStream(reader, resource, ClientLogger(SseStream::class.java))

        /**
         * Test-only seam: opens a stream over [reader]/[resource] with an injected [logger], so a
         * test can assert on the `WARN` emitted when end-of-stream cleanup fails to release.
         */
        @JvmSynthetic
        internal fun fromReader(
            reader: ServerSentEventReader,
            resource: Closeable,
            logger: ClientLogger,
        ): SseStream = SseStream(reader, resource, logger)

        /** Resource label used in leak reports for SSE streams. */
        private const val LEAK_DESCRIPTION: String = "SseStream"

        private const val STATE_OPEN: Int = 0
        private const val STATE_READING: Int = 1
        private const val STATE_CLOSING_IN_READ: Int = 2
        private const val STATE_CLOSED: Int = 3
    }
}
