/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.response.exception

/**
 * Marks an exception that knows whether the condition it represents is worth retrying.
 *
 * The retry machinery keys off this interface rather than concrete exception types:
 * [org.dexpace.sdk.core.http.pipeline.plugins.Retry]'s default predicate asks `error is RetryClassifiable`
 * and reads [isRetryable] instead of matching every subclass it might encounter. New retryable
 * exception types participate automatically by implementing this interface — no change to the
 * classifier is required.
 *
 * Three SDK exceptions implement it today:
 *  - [HttpException] — a response was received; [isRetryable] is derived once at construction
 *    from the status code via [org.dexpace.sdk.core.internal.RetryClassifier.isRetryable].
 *  - [NetworkException] — the transport failed before any response arrived; [isRetryable] is
 *    always `true` (another attempt may succeed, though the server may have handled this one).
 *  - [DeadlineExceededException] — the call deadline passed; [isRetryable] is always `false`.
 *
 * A `true` flag means the *condition* is transient. Whether a specific request is *safe* to
 * replay (HTTP-method idempotency, replayable body) is an orthogonal decision owned by the
 * retry slot, not by this flag.
 */
public interface RetryClassifiable {
    /** Whether the condition this exception represents is a retryable one. */
    public val isRetryable: Boolean
}
