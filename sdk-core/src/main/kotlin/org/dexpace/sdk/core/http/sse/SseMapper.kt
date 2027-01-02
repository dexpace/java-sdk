/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

import java.io.IOException

/**
 * Maps a raw [ServerSentEvent] to a typed model, or signals that the event should be skipped
 * or that the stream is finished.
 *
 * This is the per-endpoint seam between core's format-agnostic SSE plumbing and an API's
 * own conventions. A mapper receives the whole [ServerSentEvent] (use [ServerSentEvent.type],
 * [ServerSentEvent.joinedData], [ServerSentEvent.id], etc.) and returns:
 *
 * - [Result.Value] (or [value]) — a decoded model `T` yielded to the caller;
 * - [Result.Skip] (or [skip]) — the event carries no model (for example an ignored event type);
 *   iteration silently moves on;
 * - [Result.Done] (or [done]) — a sentinel event marking end of stream (for example OpenAI's
 *   `data: [DONE]`); iteration terminates cleanly and the underlying [EventStream] closes.
 *
 * Events with neither [ServerSentEvent.type] nor [ServerSentEvent.data] (such as keep-alive
 * comments or bare `id:` lines) are skipped automatically by [EventStream] without calling
 * [map].
 *
 * The mapper is the place to call the [org.dexpace.sdk.core.serde.Serde] SPI — for example
 * `serde.decode(event.joinedData.toByteArray(), TypeRef.of(MyDto::class.java))` — and the place
 * to translate an error-envelope event into a thrown exception. Core deliberately holds **no**
 * sentinel or error conventions; those are per-API and live entirely in the caller-supplied
 * mapper.
 *
 * Mapping is applied **lazily, one element at a time**, as the iterator is pulled, so a
 * partially consumed stream only decodes the events actually taken.
 *
 * Kotlin callers may pass a trailing lambda to [events]; Java callers may use a lambda or
 * implement this interface.
 *
 * @param T The model type events decode into.
 */
public fun interface SseMapper<out T> {
    /**
     * Maps one [event] to a [Result].
     *
     * @param event The parsed event to map (never a comment-only or bare-`id` event with neither
     *   `event:` nor `data:` fields).
     * @return [value] to yield a decoded model, [skip] to drop the event, or [done] to end
     *   the stream.
     * @throws IOException if decoding performs I/O that fails; [EventStream] releases the
     *   response and converts the failure to an [org.dexpace.sdk.core.errors.SdkException].
     * @throws RuntimeException the mapper may throw (for example a decode failure or a mapped
     *   error-envelope); [EventStream] releases the response and propagates the exception.
     */
    @Throws(IOException::class)
    public fun map(event: ServerSentEvent): Result<T>

    /**
     * The outcome of mapping a single SSE event: a decoded [Value], [Skip], or [Done].
     *
     * @param T The model type.
     */
    public sealed class Result<out T> {
        /**
         * A successfully decoded model to yield to the consumer.
         *
         * @property value The decoded value.
         */
        public class Value<out T>(public val value: T) : Result<T>()

        /**
         * The event carries no model and should be silently skipped. Iteration continues with
         * the next event.
         */
        public object Skip : Result<Nothing>()

        /**
         * The event is a done-sentinel: iteration terminates cleanly and the backing
         * [EventStream] closes. No model is yielded for the sentinel event itself.
         */
        public object Done : Result<Nothing>()
    }

    public companion object {
        /** Wraps [value] in a [Result.Value]. */
        @JvmStatic
        public fun <T> value(value: T): Result<T> = Result.Value(value)

        /** The shared [Result.Skip] singleton, generically typed for Java callers. */
        @JvmStatic
        public fun <T> skip(): Result<T> = Result.Skip

        /** The shared [Result.Done] singleton, generically typed for Java callers. */
        @JvmStatic
        public fun <T> done(): Result<T> = Result.Done
    }
}
