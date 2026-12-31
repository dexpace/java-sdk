/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.client.toSdkException
import org.dexpace.sdk.core.http.common.Headers
import org.dexpace.sdk.core.http.common.Protocol
import org.dexpace.sdk.core.http.request.Request
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Pairs a raw [Response] with a [ResponseHandler] so the typed value can be parsed **lazily and
 * exactly once**, while the raw status / headers / metadata stay readable without forcing
 * deserialization.
 *
 * This is the raw-vs-parsed seam: header and status access (e.g. reading `ETag`, branching on a
 * `404`) goes straight to the underlying response and never touches the body, whereas the typed
 * value is produced on demand by the handler. Because the body is single-use, [value] memoizes
 * the handler's outcome — the first call runs the handler and every subsequent call returns the
 * same result (or re-throws the same failure) without re-invoking the handler or re-reading the
 * body.
 *
 * ## Body consumption
 *
 * The handler owns the body. Calling [value] runs the handler, which typically consumes and
 * closes the body (the built-in [ResponseHandler.string] / [ResponseHandler.discarding] and adapter
 * JSON handlers do). **Read any raw headers / status before the first [value] call**, since the
 * body is gone afterwards. [close] is available for the path where the typed value is never
 * needed and the body must still be released.
 *
 * ## Thread-safety
 *
 * Raw accessors are immutable and safe to share. [value] is guarded by a [ReentrantLock]
 * (`synchronized` would pin a carrier thread under virtual threads): concurrent first calls block
 * until the single parse completes and then all observe the same memoized result. A `null` result
 * and a thrown failure are both memoized, so neither triggers a re-parse.
 *
 * @param T The typed value the handler produces.
 * @param raw The underlying raw response. Header / status / metadata access reads from here.
 * @param handler Strategy that maps [raw] to the typed value on first [value] access.
 */
public class ParsedResponse<out T> internal constructor(
    public val raw: Response,
    private val handler: ResponseHandler<T>,
) : Closeable {
    private val lock = ReentrantLock()

    // Holds the memoized outcome once the handler has run. A non-null Result means "parsed"
    // (success or failure); the wrapped value distinguishes the two. A boxed Result (rather than a
    // bare value) lets a legitimately-null success memoize without being mistaken for "unparsed".
    @Volatile
    private var outcome: Result<T>? = null

    /** The request that produced [raw]. Does not parse. */
    public val request: Request get() = raw.request

    /** The negotiated wire protocol. Does not parse. */
    public val protocol: Protocol get() = raw.protocol

    /** The HTTP status. Does not parse. */
    public val status: Status get() = raw.status

    /** The status-line reason phrase, or `null` if absent. Does not parse. */
    public val reasonPhrase: String? get() = raw.reasonPhrase

    /** The response headers. Does not parse. */
    public val headers: Headers get() = raw.headers

    /**
     * Returns the typed value, parsing it on the first call and memoizing the outcome.
     *
     * The handler runs at most once: the first call invokes [ResponseHandler.handle] (which
     * typically consumes and closes the body); subsequent calls return the same value, or
     * re-throw the same failure, without re-running the handler.
     *
     * Any [IOException] thrown by the handler is converted via the SDK error boundary into an
     * [org.dexpace.sdk.core.errors.SdkException] before memoization, and every failure (including
     * unchecked exceptions such as `SerdeException`) is memoized and re-thrown verbatim on later
     * calls.
     *
     * @return The parsed value (which may be `null` if the handler is typed `ResponseHandler<T?>`
     *   and produces `null`).
     * @throws org.dexpace.sdk.core.errors.SdkException If the handler failed with an I/O, HTTP,
     *   or serialization error — cached and re-thrown.
     */
    public fun value(): T {
        outcome?.let { return it.getOrThrow() }
        return lock.withLock {
            outcome?.let { return it.getOrThrow() }
            // Memoize the outcome (success or failure) so a later call neither re-runs the handler
            // nor re-reads the now-consumed body. Even an `Error` (e.g. OOM mid-parse) is memoized
            // and re-thrown, while any IOException is converted to SdkException before caching.
            val computed =
                try {
                    Result.success(handler.handle(raw))
                } catch (io: IOException) {
                    Result.failure(io.toSdkException())
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            outcome = computed
            computed.getOrThrow()
        }
    }

    /**
     * Releases the raw response body. Idempotent (forwards to [Response.close], which is itself
     * idempotent). Safe to call whether or not [value] has run.
     *
     * @throws org.dexpace.sdk.core.errors.SdkException If the underlying close fails with an I/O
     *   error.
     */
    override fun close() {
        raw.close()
    }

    public companion object {
        /**
         * Creates a [ParsedResponse] that parses [response] with [handler] on first access.
         * Java-friendly factory mirroring the Kotlin [Response.parseWith] extension.
         */
        @JvmStatic
        public fun <T> of(
            response: Response,
            handler: ResponseHandler<T>,
        ): ParsedResponse<T> = ParsedResponse(response, handler)
    }
}

/**
 * Wraps this response in a [ParsedResponse] bound to [handler], so the typed value parses lazily
 * and exactly once while raw status / headers stay accessible. Kotlin-ergonomic mirror of
 * [ParsedResponse.of].
 */
public fun <T> Response.parseWith(handler: ResponseHandler<T>): ParsedResponse<T> = ParsedResponse(this, handler)
