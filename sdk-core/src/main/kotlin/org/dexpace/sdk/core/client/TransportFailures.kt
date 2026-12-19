/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.http.response.exception.DeadlineExceededException
import org.dexpace.sdk.core.http.response.exception.NetworkException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/**
 * Shared pre-send checks and failure classification for [HttpTransport] implementations.
 *
 * Every transport checks [checkBeforeSend] before writing bytes to the wire and routes native
 * failures through [classify] or [interrupted], reading [Call]'s flags before exception types so
 * cancellations and deadlines are classified identically across transports.
 */
public object TransportFailures {
    private const val JDK_HTTP_TIMEOUT_CLASS = "java.net.http.HttpTimeoutException"

    /**
     * Checks [call]'s cancellation flag, deadlines, and the current thread's interrupt status
     * before a transport dispatches a request.
     *
     * @throws InterruptedIOException if [call] is cancelled or the current thread is interrupted.
     * @throws DeadlineExceededException if [call]'s call deadline has passed.
     * @throws NetworkException if an attempt deadline has passed while call time remains.
     */
    @JvmStatic
    @Throws(IOException::class)
    public fun checkBeforeSend(call: Call) {
        if (call === Call.NONE) {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("Call interrupted")
            }
            return
        }
        call.checkFlagsAndDeadlines()
    }

    /**
     * Classifies a transport [IOException] against [call]'s state in strict priority order:
     * 1. [call] cancelled → [InterruptedIOException] (preserving [error] as cause).
     * 2. Call deadline passed → [DeadlineExceededException].
     * 3. Current thread interrupted → [InterruptedIOException] (flag kept).
     * 4. Timeout ([SocketTimeoutException], `HttpTimeoutException`, or attempt deadline passed) →
     *    retryable [NetworkException].
     * 5. Any other [IOException] → retryable [NetworkException].
     */
    @JvmStatic
    public fun classify(
        error: IOException,
        call: Call,
    ): IOException =
        when {
            call.isCancelled -> asCancellationException(error, "Call cancelled")
            call.isCallDeadlineExceededNow() ->
                if (error is DeadlineExceededException) {
                    error
                } else {
                    DeadlineExceededException("Call deadline exceeded", error)
                }
            Thread.currentThread().isInterrupted ->
                asCancellationException(error, error.message ?: "Call interrupted")
            isTimeoutFailure(error) || call.isAttemptDeadlineExceededNow() ->
                if (error is NetworkException) {
                    error
                } else {
                    NetworkException(error.message ?: "Attempt deadline exceeded", error)
                }
            error is NetworkException -> error
            else -> NetworkException(error.message, error)
        }

    /**
     * Converts an [InterruptedException] caught during a blocking transport call into an
     * [InterruptedIOException], restoring the current thread's interrupt status first.
     */
    @JvmStatic
    public fun interrupted(
        error: InterruptedException,
        call: Call,
    ): InterruptedIOException {
        Thread.currentThread().interrupt()
        val message = if (call.isCancelled) "Call cancelled" else (error.message ?: "Call interrupted")
        return InterruptedIOException(message).apply { initCause(error) }
    }

    /**
     * Shared re-sendability predicate (SD-55): `true` when [request] has no body or a replayable
     * body. Shared by Retry, Redirect (REDIR-6), and Auth challenge replay.
     */
    internal fun isBodyResendable(request: Request): Boolean {
        val body = request.body
        return body == null || body.isReplayable()
    }

    /**
     * Shared rules 1 and 2 of the default retry predicate and transport failure classification:
     * `true` when [call] is cancelled or the current thread is interrupted, meaning no retry may
     * proceed regardless of exception type or status code.
     */
    internal fun isCancelledOrInterrupted(call: Call): Boolean =
        call.isCancelled || Thread.currentThread().isInterrupted

    private fun asCancellationException(
        error: IOException,
        fallbackMessage: String,
    ): InterruptedIOException =
        if (error is InterruptedIOException && error !is SocketTimeoutException) {
            error
        } else {
            InterruptedIOException(fallbackMessage).apply { initCause(error) }
        }

    private fun isTimeoutFailure(error: IOException): Boolean =
        error is SocketTimeoutException || error.javaClass.name == JDK_HTTP_TIMEOUT_CLASS
}
