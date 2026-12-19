/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

import org.dexpace.sdk.core.client.Call
import org.dexpace.sdk.core.http.response.Response
import java.io.IOException
import java.time.Duration
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext

/**
 * Engine driver stored in the coroutine context of every call execution so suspension leaves can
 * hand off resumptions without knowing whether the caller is sync or async (SD-25, SD-26).
 */
internal interface EngineDriver : Continuation<Response>, CoroutineContext.Element {
    override val key: CoroutineContext.Key<*>
        get() = Key

    /** `true` for the async driver, `false` for [SyncDriver]. */
    val isAsync: Boolean

    /** Schedules [task] to execute on the driver's owning thread or executor. */
    fun dispatch(task: Runnable)

    companion object Key : CoroutineContext.Key<EngineDriver>
}

/**
 * The sole home of engine leaf suspension operations (SD-25).
 *
 * Commit 8 wires the synchronous clock-backed [delay]; Commit 9 adds non-blocking `awaitStage`
 * and scheduler-backed async `delay`.
 */
internal object Suspensions {
    /**
     * Delays for [duration] bounded by [call]'s active deadlines. In synchronous mode or when no
     * scheduler is configured, sleeps through [Call.sleep] inside a blocking region using the
     * pipeline clock so tests with `FixedClock` run deterministically (SD-25 (8)).
     */
    @Throws(IOException::class)
    internal suspend fun delay(
        call: Call,
        duration: Duration,
    ) {
        if (duration.isZero || duration.isNegative) {
            return
        }
        call.sleep(duration)
    }
}
