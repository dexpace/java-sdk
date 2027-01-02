/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.testing

import org.dexpace.sdk.core.errors.CallCancelledException
import org.dexpace.sdk.core.errors.CallTimeoutException
import org.dexpace.sdk.core.errors.TransportException
import java.io.IOException

/**
 * Executes [block] and asserts that it throws one of the three caller-side wire exceptions
 * ([TransportException], [CallTimeoutException], or [CallCancelledException]) whose `cause` is an
 * [IOException] of type [T], returning that unwrapped [T].
 */
public inline fun <reified T : IOException> assertFailsOnWire(
    message: String? = null,
    block: () -> Unit,
): T {
    val thrown =
        try {
            block()
            null
        } catch (t: Throwable) {
            t
        }
    val prefix = if (message != null) "$message: " else ""
    if (thrown == null) {
        throw AssertionError(
            "${prefix}Expected wire SdkException with cause ${T::class.java.name}, but nothing was thrown",
        )
    }
    return unwrapWireCause(thrown, message)
}

/**
 * Asserts that [error] is one of the three caller-side wire exceptions ([TransportException],
 * [CallTimeoutException], or [CallCancelledException]) whose `cause` is an [IOException] of type
 * [T], and returns that unwrapped [T].
 */
public inline fun <reified T : IOException> unwrapWireCause(
    error: Throwable,
    message: String? = null,
): T {
    val prefix = if (message != null) "$message: " else ""
    if (error !is TransportException && error !is CallTimeoutException && error !is CallCancelledException) {
        throw AssertionError(
            "${prefix}Expected wire SdkException, but got ${error.javaClass.name}: ${error.message}",
            error,
        )
    }
    val cause = error.cause
    if (cause is T) {
        return cause
    }
    throw AssertionError(
        "${prefix}Expected wire cause ${T::class.java.name} on ${error.javaClass.simpleName}, " +
            "but got ${cause?.javaClass?.name}",
        error,
    )
}
