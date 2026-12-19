/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import java.time.Duration

/**
 * Blocking condition polled by [Call.awaitUntil] up to the call's active deadlines.
 *
 * Implementations MUST block up to [remaining] (never negative) waiting for their condition to
 * become true before returning `false`. Returning `false` immediately without waiting causes
 * [Call.awaitUntil] to spin until a deadline expires (or indefinitely if no deadline is active).
 */
public fun interface TimedWait {
    /**
     * Waits at most [remaining] for the condition to hold, returning `true` once satisfied or
     * `false` if [remaining] elapsed first.
     *
     * @throws InterruptedException if the waiting thread is interrupted.
     */
    @Throws(InterruptedException::class)
    public fun tryWait(remaining: Duration): Boolean
}
