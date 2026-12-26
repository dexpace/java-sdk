/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline.plugins

/**
 * Generates idempotency key values for [Idempotency] (SD-65, RECOV-32, PLUG-14).
 *
 * Implementations MUST be safe for concurrent invocation across calls sharing a pipeline (XCUT-11).
 * The default generator in [Idempotency] produces a random UUID string per invocation.
 */
public fun interface IdempotencyKeyGenerator {
    /** Returns a key value to write to the configured idempotency header. */
    public fun newKey(): String
}
