/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.http.request.Request
import org.dexpace.sdk.core.internal.Futures
import java.io.IOException
import java.io.InterruptedIOException
import java.io.UncheckedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertificateException
import java.util.IdentityHashMap
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException
import javax.net.ssl.SSLPeerUnverifiedException

/**
 * Shared pre-send checks and failure classification for [HttpTransport] implementations.
 *
 * Every transport checks [checkBeforeSend] before writing bytes to the wire and routes native
 * failures through [classify] or [classifyInterrupted], reading [Call]'s flags before exception types so
 * cancellations and deadlines are classified identically across transports. A non-blocking
 * [HttpTransport.executeAsync] calls [checkBeforeSendAsync] and [classifyAsync] instead, which
 * ignore the submitting thread's interrupt flag: that thread is not the call's (TRANSPORT-32).
 */
public object TransportFailures {
    private const val JDK_HTTP_TIMEOUT_CLASS = "java.net.http.HttpTimeoutException"
    private const val JDK_HTTP_CONNECT_TIMEOUT_CLASS = "java.net.http.HttpConnectTimeoutException"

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
                throw InterruptedIOException(CALL_INTERRUPTED)
            }
            return
        }
        call.checkFlagsAndDeadlines()
    }

    /**
     * Non-blocking pre-send check for [HttpTransport.executeAsync]: enforces [call]'s cancellation
     * flag and call/attempt deadlines without inspecting the submitting thread's interrupt flag,
     * which belongs to whichever thread submitted the call, not to the call.
     *
     * @throws InterruptedIOException if [call] is cancelled.
     * @throws DeadlineExceededException if [call]'s call deadline has passed.
     * @throws NetworkException if an attempt deadline has passed while call time remains.
     */
    @JvmStatic
    @Throws(IOException::class)
    public fun checkBeforeSendAsync(call: Call) {
        if (call === Call.NONE) {
            return
        }
        call.checkFlagsAndDeadlinesAsync()
    }

    /**
     * Classifies a transport [IOException] against [call]'s state in strict priority order:
     * 1. [call] cancelled → [InterruptedIOException] (preserving [error] as cause).
     * 2. Call deadline passed → [DeadlineExceededException].
     * 3. Current thread interrupted (blocking calls only) → [InterruptedIOException] (flag kept).
     * 4. Pre-request connect failures ([UnknownHostException], [ConnectException],
     *    [NoRouteToHostException], `java.net.http.HttpConnectTimeoutException`) → retryable
     *    [NetworkException] with `mayHaveReachedServer = false`.
     * 5. Certificate / peer verification failures ([SSLPeerUnverifiedException], or an
     *    [SSLException] carrying a [CertificateException] anywhere in its cause chain) →
     *    non-retryable [NetworkException] with `mayHaveReachedServer = false`.
     * 6. [ProtocolException] → non-retryable [NetworkException] with `mayHaveReachedServer = true`.
     * 7. Timeout ([SocketTimeoutException], `HttpTimeoutException`, or attempt deadline passed) →
     *    retryable [NetworkException] with `mayHaveReachedServer = true`.
     * 8. An [IOException] already implementing [RetryClassifiable] or carrying a non-retryable
     *    [RetryClassifiable] cause → preserved unchanged; any other [IOException] → retryable
     *    [NetworkException] with `mayHaveReachedServer = true`.
     */
    @JvmStatic
    public fun classify(
        error: IOException,
        call: Call,
    ): IOException =
        classifyInternal(
            error = error,
            call = call,
            isInterrupted = !call.isAsync && Thread.currentThread().isInterrupted,
            allowProvenNotReached = true,
        )

    /**
     * Engine-side classification for a raw [IOException] that a transport let escape without
     * classifying itself. Never proves `mayHaveReachedServer = false` for raw connect or
     * certificate exceptions (since a raw exception may originate from a nested hook or backup
     * client after the server was already reached), while preserving a [NetworkException] that a
     * transport already classified as `mayHaveReachedServer = false`.
     */
    @JvmSynthetic
    internal fun classifyFromEngine(
        error: IOException,
        call: Call,
    ): IOException =
        classifyInternal(
            error = error,
            call = call,
            isInterrupted = !call.isAsync && Thread.currentThread().isInterrupted,
            allowProvenNotReached = false,
        )

    /**
     * Classifies an asynchronously delivered transport failure (potentially wrapped in
     * `CompletionException` / `ExecutionException`, or arriving as [UncheckedIOException] or
     * [CancellationException]) against [call]'s flags, returning non-I/O failures untouched. Use it
     * for the failure an [HttpTransport.executeAsync] stage completes with.
     *
     * Unlike [classify], it leaves out the current thread's interrupt flag: the failure arrives on
     * whichever thread completed the stage or submitted the call, and that thread's interrupt says
     * nothing about the call.
     */
    @JvmStatic
    public fun classifyAsync(
        error: Throwable,
        call: Call,
    ): Throwable = classifyAsyncInternal(error, call, allowProvenNotReached = true)

    /**
     * Engine-side async classification counterpart to [classifyFromEngine]: never proves
     * `mayHaveReachedServer = false` for raw exceptions while preserving a [NetworkException] a
     * transport already constructed with `mayHaveReachedServer = false`.
     */
    @JvmSynthetic
    internal fun classifyAsyncFromEngine(
        error: Throwable,
        call: Call,
    ): Throwable = classifyAsyncInternal(error, call, allowProvenNotReached = false)

    private fun classifyAsyncInternal(
        error: Throwable,
        call: Call,
        allowProvenNotReached: Boolean,
    ): Throwable =
        when (val cause = Futures.unwrap(error)) {
            is IOException ->
                classifyInternal(
                    error = cause,
                    call = call,
                    isInterrupted = false,
                    allowProvenNotReached = allowProvenNotReached,
                )
            is UncheckedIOException -> classifyUncheckedIo(cause, call)
            is CancellationException ->
                when {
                    call.isCancelled -> InterruptedIOException(CALL_CANCELLED).apply { initCause(cause) }
                    call.isCallDeadlineExceededNow() -> DeadlineExceededException(CALL_DEADLINE_EXCEEDED, cause)
                    else -> error
                }
            else -> error
        }

    private fun classifyInternal(
        error: IOException,
        call: Call,
        isInterrupted: Boolean,
        allowProvenNotReached: Boolean,
    ): IOException =
        when {
            call.isCancelled -> asCancellationException(error, CALL_CANCELLED)
            call.isCallDeadlineExceededNow() ->
                if (error is DeadlineExceededException) {
                    error
                } else {
                    DeadlineExceededException(CALL_DEADLINE_EXCEEDED, error)
                }
            isInterrupted -> asCancellationException(error, error.message ?: CALL_INTERRUPTED)
            isConnectFailure(error) ->
                NetworkException(
                    message = messageOf(error),
                    cause = error,
                    isRetryable = true,
                    mayHaveReachedServer = !allowProvenNotReached,
                )
            isCertificateFailure(error) ->
                NetworkException(
                    message = messageOf(error),
                    cause = error,
                    isRetryable = false,
                    mayHaveReachedServer = !allowProvenNotReached,
                )
            error is ProtocolException ->
                NetworkException(
                    message = messageOf(error),
                    cause = error,
                    isRetryable = false,
                    mayHaveReachedServer = true,
                )
            isTimeoutFailure(error) || call.isAttemptDeadlineExceededNow() ->
                if (error is NetworkException) {
                    error
                } else {
                    NetworkException(messageOf(error) ?: ATTEMPT_DEADLINE_EXCEEDED, error)
                }
            error is RetryClassifiable || hasNonRetryableCause(error) -> error
            else -> NetworkException(messageOf(error), error)
        }

    /**
     * Converts an [InterruptedException] caught during a blocking transport call into an
     * [InterruptedIOException], restoring the current thread's interrupt status first.
     */
    @JvmStatic
    public fun classifyInterrupted(
        error: InterruptedException,
        call: Call,
    ): InterruptedIOException {
        Thread.currentThread().interrupt()
        val message = if (call.isCancelled) CALL_CANCELLED else (error.message ?: CALL_INTERRUPTED)
        return InterruptedIOException(message).apply { initCause(error) }
    }

    /**
     * Shared re-sendability predicate (SD-55): `true` when [request] has no body or a replayable
     * body. Shared by Retry, Redirect (REDIR-6), and Auth challenge replay.
     */
    @JvmSynthetic
    internal fun isBodyResendable(request: Request): Boolean {
        val body = request.body
        return body == null || body.isReplayable()
    }

    /**
     * Shared rules 1 and 2 of the default retry predicate and transport failure classification:
     * `true` when [call] is cancelled or, for a synchronous call, the current thread is
     * interrupted, meaning no retry may proceed regardless of exception type or status code.
     * Asynchronous calls ignore the executing thread's interrupt flag because that thread is not
     * the caller's (TRANSPORT-32, RETRY-47).
     */
    @JvmSynthetic
    internal fun isCancelledOrInterrupted(call: Call): Boolean =
        call.isCancelled || (!call.isAsync && Thread.currentThread().isInterrupted)

    private fun classifyUncheckedIo(
        cause: UncheckedIOException,
        call: Call,
    ): IOException =
        when {
            call.isCancelled -> InterruptedIOException(CALL_CANCELLED).apply { initCause(cause) }
            call.isCallDeadlineExceededNow() -> DeadlineExceededException(CALL_DEADLINE_EXCEEDED, cause)
            else ->
                NetworkException(
                    message = cause.message,
                    cause = cause,
                    isRetryable = !hasNonRetryableCause(cause),
                    mayHaveReachedServer = true,
                )
        }

    /**
     * Newer JDKs (e.g. 27) deliver an unchecked body failure on the async path wrapped in an
     * `IOException(cause)`, whose message is the cause's `toString()`. Taking the
     * [UncheckedIOException]'s own message keeps the `java.io.UncheckedIOException: ` prefix out,
     * so the surfaced message reads the same on every JDK and on both paths.
     */
    private fun messageOf(failure: IOException): String? {
        val wrapped = failure.cause
        return if (wrapped is UncheckedIOException && failure.message == wrapped.toString()) {
            wrapped.message
        } else {
            failure.message
        }
    }

    private fun asCancellationException(
        error: IOException,
        fallbackMessage: String,
    ): InterruptedIOException =
        // A SocketTimeoutException extends InterruptedIOException but is a timeout, not a
        // cancellation, so it is wrapped rather than surfaced as the cancellation itself.
        if (error is InterruptedIOException && error !is SocketTimeoutException) {
            error
        } else {
            InterruptedIOException(fallbackMessage).apply { initCause(error) }
        }

    private fun isConnectFailure(error: IOException): Boolean =
        error is UnknownHostException ||
            error is ConnectException ||
            error is NoRouteToHostException ||
            isInstanceByName(error.javaClass, JDK_HTTP_CONNECT_TIMEOUT_CLASS)

    private fun isCertificateFailure(error: IOException): Boolean =
        error is SSLPeerUnverifiedException ||
            (error is SSLException && hasCertificateExceptionCause(error))

    private fun isTimeoutFailure(error: IOException): Boolean =
        error is SocketTimeoutException || error.javaClass.name == JDK_HTTP_TIMEOUT_CLASS

    private fun isInstanceByName(
        cls: Class<*>,
        targetName: String,
    ): Boolean {
        var cur: Class<*>? = cls
        while (cur != null) {
            if (cur.name == targetName) {
                return true
            }
            cur = cur.superclass
        }
        return false
    }

    private fun hasCertificateExceptionCause(root: Throwable): Boolean {
        val first = root.cause ?: return false
        return when {
            first === root -> false
            first is CertificateException -> true
            else -> hasCertificateExceptionDeepCause(root, first)
        }
    }

    private fun hasCertificateExceptionDeepCause(
        root: Throwable,
        first: Throwable,
    ): Boolean {
        val second = first.cause
        return when {
            second == null || second === root || second === first -> false
            second is CertificateException -> true
            else -> scanDeepCertificateCause(root, first, second)
        }
    }

    private fun scanDeepCertificateCause(
        root: Throwable,
        first: Throwable,
        second: Throwable,
    ): Boolean {
        var cur: Throwable? = second.cause ?: return false
        val seen = IdentityHashMap<Throwable, Boolean>()
        seen[root] = java.lang.Boolean.TRUE
        seen[first] = java.lang.Boolean.TRUE
        seen[second] = java.lang.Boolean.TRUE
        while (cur != null && seen.put(cur, java.lang.Boolean.TRUE) == null) {
            if (cur is CertificateException) {
                return true
            }
            cur = cur.cause
        }
        return false
    }

    private fun hasNonRetryableCause(error: Throwable): Boolean {
        val first = error.cause
        return when {
            first == null || first === error -> false
            first is RetryClassifiable -> !first.isRetryable
            else -> hasNonRetryableDeepCause(error, first)
        }
    }

    private fun hasNonRetryableDeepCause(
        root: Throwable,
        first: Throwable,
    ): Boolean {
        var cur: Throwable? = first.cause ?: return false
        val seen = IdentityHashMap<Throwable, Boolean>()
        seen[root] = true
        seen[first] = true
        while (cur != null && seen.put(cur, true) == null) {
            if (cur is RetryClassifiable) {
                return !cur.isRetryable
            }
            cur = cur.cause
        }
        return false
    }
}
