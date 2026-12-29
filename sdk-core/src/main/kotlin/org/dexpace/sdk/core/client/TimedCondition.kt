/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import java.time.Duration

/**
 * Blocking wait condition polled by [Call.awaitCondition] up to the call's active deadlines.
 *
 * Implementations MUST block up to [timeout] (never negative) waiting for their condition to
 * become true before returning `false`. Returning `false` immediately without waiting causes
 * [Call.awaitCondition] to spin until a deadline expires (or indefinitely if no deadline is
 * active).
 */
public fun interface TimedCondition {
    /**
     * Waits at most [timeout] for the condition to hold, returning `true` once satisfied or
     * `false` if [timeout] elapsed first.
     *
     * @throws InterruptedException if the waiting thread is interrupted.
     */
    @Throws(InterruptedException::class)
    public fun await(timeout: Duration): Boolean
}
