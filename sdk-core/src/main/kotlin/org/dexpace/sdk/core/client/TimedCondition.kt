/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.client

import java.time.Duration

/**
 * Blocking wait condition driven by [Call.awaitCondition].
 *
 * Receives the remaining wait budget and returns `true` once the condition is satisfied, or `false`
 * when [timeout] elapsed without the condition becoming true.
 */
public fun interface TimedCondition {
    /**
     * Waits up to [timeout] for the condition to become true, returning `true` if it did and
     * `false` if [timeout] elapsed first.
     */
    @Throws(InterruptedException::class)
    public fun await(timeout: Duration): Boolean
}
