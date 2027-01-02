/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response

import org.dexpace.sdk.core.client.Call

/**
 * The abort handle of a response [call] delivered but did not send for: an interceptor got it from
 * `call.sendSubrequest`, another sender or a cache, and [exchange] is what aborts the exchange behind it.
 * [exchange] is never one of these, so a response delivered again and again links no calls together. A
 * response that passed through several senders keeps the last one's hooks and its own exchange; those a
 * sender between the two registered are let go.
 */
internal class CompositeAbortHandle(
    val call: Call,
    val exchange: Any,
)

/**
 * Returns the abort handle a response carrying [carried] gets as [call] delivers it: [call] itself,
 * whose hooks live until the caller closes the response (CALL-7), with the exchange the response came
 * from when that is another's and can still be aborted.
 */
@JvmSynthetic
internal fun bindAbortHandle(
    call: Call,
    carried: Any?,
): Any {
    val exchange = if (carried is CompositeAbortHandle) carried.exchange else carried
    val isAbortable = if (exchange is Call) exchange.abortHooks != null else exchange != null
    return if (exchange != null && isAbortable) CompositeAbortHandle(call, exchange) else call
}

/**
 * Aborts the exchange behind a delivered response through [handle], what the response carries for it:
 * the [Call] that delivered it, a [CompositeAbortHandle], a transport's own [Runnable] on `Call.NONE`, or
 * `null` for a response with no exchange to abort (SD-27).
 */
@JvmSynthetic
internal fun fireAbortHandle(handle: Any?) {
    when (handle) {
        is Call -> handle.fireAbortHooks(finalAbort = true)
        is CompositeAbortHandle -> {
            handle.call.fireAbortHooks(finalAbort = true)
            fireAbortHandle(handle.exchange)
        }
        is Runnable -> handle.run()
    }
}

/** Drops the hooks [handle] reaches, once the caller closed the response that carried it (CALL-7). */
@JvmSynthetic
internal fun releaseAbortHandle(handle: Any?) {
    when (handle) {
        is Call -> handle.resetAttemptAbortHooks()
        is CompositeAbortHandle -> {
            handle.call.resetAttemptAbortHooks()
            releaseAbortHandle(handle.exchange)
        }
    }
}
