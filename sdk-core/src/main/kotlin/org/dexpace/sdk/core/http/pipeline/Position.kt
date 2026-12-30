/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.pipeline

/**
 * Pipeline position at which a hook or interceptor runs during a call (SD-12, PLUG-2).
 */
public enum class Position {
    /** Runs once per call, outside Redirect and Retry loops. */
    CALL,

    /** Runs once per transport attempt, inside Redirect and Retry and outside Auth, Tracing and Logging. */
    ATTEMPT,
}
