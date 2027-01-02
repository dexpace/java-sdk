/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.pipeline.asNullable
import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.http.response.Status
import org.dexpace.sdk.core.instrumentation.ClientLogger
import org.dexpace.sdk.core.instrumentation.LeakDetector
import org.dexpace.sdk.core.internal.closeSuppressing
import java.io.IOException
import java.time.Duration
import java.util.NoSuchElementException
import java.util.Spliterator
import java.util.Spliterators
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.stream.Stream
import java.util.stream.StreamSupport

/**
 * An [AutoCloseable] [Iterable] of Server-Sent Events (raw [ServerSentEvent]s or values decoded by
 * an [SseMapper]) whose lifecycle is bound to the originating HTTP [Response].
 *
 * Open an `EventStream` through [events] on a [Response]. Closing the stream — explicitly, via
 * Kotlin `use {}` / Java try-with-resources, by closing [stream], or automatically when iteration
 * reaches end-of-stream, a [SseMapper.Result.Done] sentinel, or a read/mapper failure — closes the
 * underlying [Response] exactly once so pooled connections are never stranded.
 *
 * ## Single-pass iteration and lifecycle
 *
 * - [iterator] (and [stream], which acquires it) may be called **once**. A second call, or any call
 *   after [close], throws [IllegalStateException].
 * - A release failure during automatic clean end-of-stream or [SseMapper.Result.Done] cleanup is
 *   logged at `WARN` and swallowed so already-delivered events are not discarded (`SSE-30`).
 * - A release failure during an explicit [close] propagates as an
 *   [org.dexpace.sdk.core.errors.SdkException].
 * - A mid-stream read or mapper failure releases the response before propagating; any close error
 *   is attached as a suppressed throwable (`SSE-29`, `SSE-36`), and any [IOException] is converted
 *   to an [org.dexpace.sdk.core.errors.SdkException] ([CallCancelledException] for an interrupt or
 *   cross-thread close during a blocked read; [org.dexpace.sdk.core.errors.TransportException]
 *   otherwise).
 *
 * ## Resuming with [lastEventId] and [retryDelay]
 *
 * [lastEventId] starts as the `Last-Event-ID` header of [request] (or `null` when absent or empty)
 * so a stream that drops before receiving any `id:` field keeps the prior resume position (`SSE-38`).
 * Both [lastEventId] and [retryDelay] update only when an event is **handled** — when `next()`
 * returns it, when the mapper skips it or ends the stream with it, or when an event with neither
 * `event:` nor `data:` is skipped without invoking the mapper. They never move on `hasNext()`
 * lookahead, parser buffering, or an event cut off by end of input (even when
 * [IncompleteEvent.DISPATCH] delivers it). An event without an `id:` field leaves [lastEventId]
 * unchanged; an empty `id:` field clears it to `null`.
 *
 * **Resume caveats:**
 * - An event `id` from the wire may contain characters that an outbound request header refuses;
 *   validate or guard header construction before reconnecting.
 * - Save [lastEventId] at the end of the loop body after your own work on the event has succeeded,
 *   **not** in a `finally` block: an event counts as handled as soon as `next()` returns it.
 *
 * ## Leak detection
 *
 * When leak detection is enabled
 * ([org.dexpace.sdk.core.config.Configuration.DEXPACE_LEAK_DETECTION]), an `EventStream` dropped
 * without being closed is reported once at `WARN` (`resource.leak`), independently of the
 * [org.dexpace.sdk.core.http.response.ResponseBody] it owns. Always close the `EventStream` rather
 * than closing only the response or its source.
 *
 * ## Threading
 *
 * Not thread-safe for iteration — drive a single iterator or [Stream] from one thread. [close] is
 * safe to call from another thread (for example to cancel a long-lived stream); an atomic state
 * machine coordinates ownership of the response (`SSE-31`):
 * - A [close] between pulls closes the response immediately and ends iteration cleanly.
 * - A [close] arriving during an in-flight read leaves the single-threaded buffer to the reading
 *   thread and fires the response's abort handle; the reading thread releases the response once its
 *   read returns and surfaces [CallCancelledException].
 *
 * [lastEventId] and [retryDelay] are `@Volatile` so a reconnecting thread can read them safely.
 *
 * @param T The element type yielded by this stream.
 * @property status HTTP status of the originating response.
 * @property headers Immutable headers of the originating response.
 * @property request Request that produced the originating response.
 */
public class EventStream<T> private constructor(
    private val response: Response,
    private val reader: ServerSentEventReader?,
    private val mapper: SseMapper<T>?,
    private val logger: ClientLogger,
) : AutoCloseable, Iterable<T> {
    public val status: Status = response.status
    public val headers: Headers = response.headers
    public val request: Request = response.request

    /**
     * Last `id:` value carried by a handled event, initialized from the `Last-Event-ID` header
     * of [request], or `null` when none was set or an empty `id:` cleared it (`SSE-38`).
     *
     * Save this at the end of the loop body after application work succeeds, not in `finally`.
     * Note that a server-supplied `id` may contain characters an outbound request header refuses.
     */
    @Volatile
    public var lastEventId: String? = initialLastEventId(response.request)
        private set

    /**
     * Most recent `retry:` delay carried by a handled event, or `null` if no handled event
     * carried one (`SSE-38`). Follows the same handled-event rule as [lastEventId].
     */
    @Volatile
    public var retryDelay: Duration? = null
        private set

    private val state = AtomicInteger(STATE_OPEN)
    private val iteratorTaken = AtomicBoolean(false)

    // Opt-in leak detection: null (one static read, no allocation) unless enabled.
    private val leakTracker: LeakDetector.Tracker? = LeakDetector.track(this, LEAK_DESCRIPTION)

    /** Whether the iterator's next event is already parsed, so that pulling it reads nothing. */
    @get:JvmSynthetic
    internal val hasBufferedEvent: Boolean get() = reader?.hasBufferedEvent ?: false

    /**
     * Returns the single-pass iterator over this stream's elements.
     *
     * Reaching end-of-stream or [SseMapper.Result.Done] closes this stream automatically.
     *
     * @throws IllegalStateException if the stream is already closed or [iterator] / [stream]
     *   was already called on this instance.
     */
    override fun iterator(): Iterator<T> {
        check(state.get() < STATE_CLOSING_IN_READ) { "EventStream is closed" }
        check(iteratorTaken.compareAndSet(false, true)) {
            "EventStream is single-pass; iterator() may only be called once"
        }
        return EventIterator()
    }

    /**
     * Returns a sequential Java [Stream] over this stream's elements whose [Stream.close]
     * closes this [EventStream] and its underlying [Response].
     *
     * Consumes the single-pass iterator, so calling [stream] or [iterator] more than once (or
     * after [close]) throws [IllegalStateException].
     */
    public fun stream(): Stream<T> {
        val iter = iterator()
        return StreamSupport.stream(
            Spliterators.spliteratorUnknownSize(iter, Spliterator.ORDERED),
            false,
        ).onClose { close() }
    }

    /**
     * Closes this stream and the underlying [Response]. Idempotent: only the first call
     * transitions state and either closes the response immediately (when no read is in
     * progress) or fires the response's abort handle so the reading thread releases the
     * response once its blocked read returns (`SSE-31`).
     *
     * A release failure during an immediate explicit close propagates as an
     * [org.dexpace.sdk.core.errors.SdkException].
     */
    override fun close() {
        while (true) {
            when (state.get()) {
                STATE_OPEN -> {
                    if (state.compareAndSet(STATE_OPEN, STATE_CLOSED)) {
                        leakTracker?.markClosed()
                        response.close()
                        return
                    }
                }
                STATE_READING -> {
                    if (state.compareAndSet(STATE_READING, STATE_CLOSING_IN_READ)) {
                        response.fireAbortHandle()
                        return
                    }
                }
                else -> return
            }
        }
    }

    private fun releaseQuietly(primary: Throwable?) {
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
                        response.fireAbortHandle()
                        return
                    }
                }
                else -> return
            }
        }
    }

    private fun releaseAfterRead(primary: Throwable?): Int {
        val prev = state.getAndSet(STATE_CLOSED)
        if (prev == STATE_READING || prev == STATE_CLOSING_IN_READ) {
            closeResourceQuietly(primary)
        }
        return prev
    }

    private fun closeResourceQuietly(primary: Throwable?) {
        leakTracker?.markClosed()
        if (primary != null) {
            val result = closeSuppressing(response, primary)
            if (result !== primary) {
                throw result
            }
            return
        }
        try {
            response.closeBody()
        } catch (vm: VirtualMachineError) {
            throw vm
        } catch (closeError: Throwable) {
            logger.atWarn()
                .event("sse.close.failed")
                .cause(closeError)
                .log("Failed to release the SSE response during end-of-stream cleanup")
        }
    }

    private fun recordHandled(event: ServerSentEvent) {
        event.id?.let { id ->
            lastEventId = id.ifEmpty { null }
        }
        event.retry?.let { retry ->
            retryDelay = retry
        }
    }

    private fun toStreamReadException(
        error: Throwable,
        closedDuringRead: Boolean,
    ): Throwable {
        if (error !is IOException) {
            return error
        }
        if (closedDuringRead) {
            return CallCancelledException(error.message, error, mayHaveReachedServer = true)
        }
        return error.toSdkException(call = null)
    }

    private inner class EventIterator : Iterator<T> {
        private var nextState: Int = ITER_UNKNOWN
        private var nextValue: Any? = null
        private var pendingEvent: ServerSentEvent? = null

        override fun hasNext(): Boolean {
            if (nextState == ITER_UNKNOWN) {
                advance()
            }
            return nextState == ITER_READY
        }

        @Suppress("UNCHECKED_CAST")
        override fun next(): T {
            if (!hasNext()) {
                throw NoSuchElementException()
            }
            val value = nextValue as T
            val handled = pendingEvent
            nextValue = null
            pendingEvent = null
            nextState = ITER_UNKNOWN
            if (handled != null) {
                recordHandled(handled)
            }
            return value
        }

        private fun advance() {
            while (true) {
                val rawEvent = readNextRaw()
                if (rawEvent == null) {
                    nextState = ITER_DONE
                    releaseQuietly(primary = null)
                    return
                }
                val wasIncomplete = reader?.lastWasIncomplete == true
                val activeMapper = mapper
                if (activeMapper == null) {
                    stage(rawEvent, rawEvent, wasIncomplete)
                    return
                }
                if (rawEvent.type == null && rawEvent.data.isEmpty()) {
                    if (!wasIncomplete) {
                        recordHandled(rawEvent)
                    }
                    continue
                }
                if (applyMappedResult(mapEvent(activeMapper, rawEvent), rawEvent, wasIncomplete)) {
                    return
                }
            }
        }

        private fun readNextRaw(): ServerSentEvent? {
            val activeReader = reader ?: return null
            // An out-of-band close() observed between pulls ends iteration cleanly rather than
            // reading from a resource that is being torn down.
            if (!state.compareAndSet(STATE_OPEN, STATE_READING)) {
                return null
            }
            val event =
                try {
                    activeReader.next()
                } catch (readerError: Throwable) {
                    nextState = ITER_DONE
                    val prev = releaseAfterRead(readerError)
                    throw toStreamReadException(readerError, prev == STATE_CLOSING_IN_READ)
                }
            if (!state.compareAndSet(STATE_READING, STATE_OPEN)) {
                // close() raced this read: leave no event delivered after close and release now
                // that the reader no longer touches the buffer.
                releaseAfterRead(primary = null)
                return null
            }
            return event
        }

        private fun mapEvent(
            activeMapper: SseMapper<T>,
            rawEvent: ServerSentEvent,
        ): SseMapper.Result<T> =
            try {
                asNullable(activeMapper.map(rawEvent))
                    ?: throw NullPointerException("SseMapper ${activeMapper.javaClass.name} returned null")
            } catch (mapperIo: IOException) {
                nextState = ITER_DONE
                releaseQuietly(mapperIo)
                throw mapperIo.toSdkException(call = null)
            } catch (mapperError: Throwable) {
                nextState = ITER_DONE
                releaseQuietly(mapperError)
                throw mapperError
            }

        private fun applyMappedResult(
            result: SseMapper.Result<T>,
            rawEvent: ServerSentEvent,
            wasIncomplete: Boolean,
        ): Boolean =
            when (result) {
                is SseMapper.Result.Value -> {
                    stage(result.value, rawEvent, wasIncomplete)
                    true
                }
                SseMapper.Result.Skip -> {
                    if (!wasIncomplete) {
                        recordHandled(rawEvent)
                    }
                    false
                }
                SseMapper.Result.Done -> {
                    if (!wasIncomplete) {
                        recordHandled(rawEvent)
                    }
                    nextState = ITER_DONE
                    releaseQuietly(primary = null)
                    true
                }
            }

        private fun stage(
            value: Any?,
            rawEvent: ServerSentEvent,
            wasIncomplete: Boolean,
        ) {
            nextValue = value
            pendingEvent = if (wasIncomplete) null else rawEvent
            nextState = ITER_READY
        }
    }

    internal companion object {
        /** Shared logger across all streams (avoids per-stream logger allocation, #423). */
        private val SHARED_LOGGER: ClientLogger = ClientLogger(EventStream::class.java)

        private const val LAST_EVENT_ID_HEADER: String = "Last-Event-ID"
        private const val LEAK_DESCRIPTION: String = "EventStream"

        private const val STATE_OPEN: Int = 0
        private const val STATE_READING: Int = 1
        private const val STATE_CLOSING_IN_READ: Int = 2
        private const val STATE_CLOSED: Int = 3

        private const val ITER_UNKNOWN: Int = 0
        private const val ITER_READY: Int = 1
        private const val ITER_DONE: Int = 2

        @JvmSynthetic
        internal fun <T> create(
            response: Response,
            reader: ServerSentEventReader?,
            mapper: SseMapper<T>?,
            logger: ClientLogger = SHARED_LOGGER,
        ): EventStream<T> = EventStream(response, reader, mapper, logger)

        private fun initialLastEventId(request: Request): String? =
            request.headers.get(LAST_EVENT_ID_HEADER)?.takeIf { it.isNotEmpty() }
    }
}
