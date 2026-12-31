/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.errors.CallTimeoutException
import org.dexpace.sdk.core.errors.SdkException
import org.dexpace.sdk.core.errors.TransportException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.IdentityHashMap

/**
 * Converts an SPI-side [IOException] into the caller-side [SdkException] subclass (`XCUT-4`).
 *
 * A fast path that has no [Call] passes `null` (never [Call.NONE], whose `mayHaveReachedServer`
 * would falsely read `false`).
 */
@JvmSynthetic
internal fun IOException.toSdkException(
    call: Call? = null,
    defaultReached: Boolean = true,
): SdkException {
    val reached = call?.mayHaveReachedServer ?: (this as? NetworkException)?.mayHaveReachedServer ?: defaultReached
    return when {
        this is DeadlineExceededException && call?.isCallDeadlineExceededNow() != false ->
            CallTimeoutException(message, this, reached)
        reportsCancellation(call) -> CallCancelledException(message, this, reached)
        else -> TransportException(message, this, reached)
    }
}

/**
 * Returns `true` when this [IOException] reports a cancellation or blocking interrupt (`RETRY-24`).
 *
 * The exception type alone never decides: a hook or nested send may throw a plain
 * [InterruptedIOException] without this call being aborted or the caller thread interrupted.
 */
@JvmSynthetic
internal fun IOException.reportsCancellation(call: Call?): Boolean =
    this is InterruptedIOException &&
        this !is SocketTimeoutException &&
        (call?.isSelfOrAncestorAborted() == true || (call?.isAsync != true && Thread.currentThread().isInterrupted))

/**
 * Unwraps a caller-side wire [SdkException] back into the SPI-side [IOException] it carries when
 * user SPI code invokes a caller-side SDK method.
 *
 * If the wrapper says [SdkException.mayHaveReachedServer] is `true` while its [NetworkException]
 * cause still says `false`, raises the cause's flag in place so unwrapping never downgrades the
 * server-reach verdict.
 */
@JvmSynthetic
internal fun Throwable.wireFailure(): IOException? =
    when (this) {
        is IOException -> this
        is TransportException, is CallTimeoutException, is CallCancelledException -> {
            val io = cause as? IOException
            if (io is NetworkException && mayHaveReachedServer) {
                io.markMayHaveReachedServer()
            }
            io
        }
        else -> null
    }

/**
 * Invokes user SPI code so that any caller-side wire [SdkException] thrown out of a nested SDK
 * call turns back into its underlying [IOException] at the engine boundary (`XCUT-6`, `PLUG-16`).
 *
 * Inline so it allocates nothing on the call path.
 */
@JvmSynthetic
internal inline fun <R> callUserCode(block: () -> R): R =
    try {
        block()
    } catch (e: SdkException) {
        throw e.wireFailure() ?: e
    }

/**
 * Updates [error] in place so [NetworkException.mayHaveReachedServer] or
 * [SdkException.mayHaveReachedServer] reflects [call]'s call-wide server-reach state whenever
 * [call] may already have reached a server. Never copies [error], preserving its concrete type,
 * retryability, and suppressed trail.
 */
@JvmSynthetic
internal fun applyReachedServer(
    call: Call,
    error: Throwable,
) {
    if (!call.mayHaveReachedServer) {
        return
    }
    when (error) {
        is NetworkException -> error.markMayHaveReachedServer()
        is SdkException -> error.markMayHaveReachedServer()
    }
}

/**
 * Returns `true` iff [error] and every throwable suppressed on it explicitly prove that nothing
 * reached a server (`mayHaveReachedServer == false`).
 */
@JvmSynthetic
internal fun isProvenNotReached(error: Throwable): Boolean {
    if (!saysNotReached(error)) {
        return false
    }
    val topSuppressed = error.suppressed
    if (topSuppressed.isEmpty()) {
        return true
    }
    val seen = IdentityHashMap<Throwable, Boolean>()
    seen[error] = java.lang.Boolean.TRUE
    val stack = ArrayDeque<Throwable>(topSuppressed.size)
    for (i in topSuppressed.indices) {
        stack.addLast(topSuppressed[i])
    }
    while (stack.isNotEmpty()) {
        val cur = stack.removeLast()
        if (seen.put(cur, java.lang.Boolean.TRUE) != null) {
            continue
        }
        if (!saysNotReached(cur)) {
            return false
        }
        val nested = cur.suppressed
        for (i in nested.indices) {
            stack.addLast(nested[i])
        }
    }
    return true
}

private fun saysNotReached(error: Throwable): Boolean =
    when (error) {
        is NetworkException -> !error.mayHaveReachedServer
        is SdkException -> !error.mayHaveReachedServer
        else -> false
    }
