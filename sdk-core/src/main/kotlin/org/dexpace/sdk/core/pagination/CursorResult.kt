/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.pagination

import org.dexpace.sdk.core.http.response.Response
import org.dexpace.sdk.core.internal.immutableList
import java.util.Objects

/**
 * Result of a single-pass cursor extraction: the items on a page together with the cursor
 * for the next page, pulled from one read of the [Response].
 *
 * Cursor APIs return both the items and the next cursor in the same payload, so reading
 * them with two separate `(Response) -> …` lambdas means draining the body twice. A response
 * body is single-use, so the second drain either fails or — at best — is worked around with
 * a per-response cache. `CursorResult` lets a [CursorPaginationStrategy] extractor parse the
 * response once and hand back both pieces, keeping the public API honest about the
 * single-read constraint.
 *
 * ## Thread-safety
 *
 * [items] is stored as an unmodifiable defensive copy, so mutating the caller's list after
 * construction or downcasting [items] cannot alter this result.
 *
 * @param T Element type carried in [items].
 * @property items Unmodifiable items on the page, in server-defined order. Never `null`; may be empty.
 * @property nextCursor Opaque cursor to send on the next request, or `null` (or blank) when
 *   the response signals end-of-stream.
 */
public class CursorResult<out T>(
    items: List<T>,
    public val nextCursor: String?,
) {
    public val items: List<T> = immutableList(items)

    /** Value equality on [items] and [nextCursor]. */
    override fun equals(other: Any?): Boolean =
        this === other || (other is CursorResult<*> && items == other.items && nextCursor == other.nextCursor)

    /** Hash consistent with [equals]. */
    override fun hashCode(): Int = Objects.hash(items, nextCursor)

    /** Diagnostic representation showing [items] and [nextCursor]. */
    override fun toString(): String = "CursorResult(items=$items, nextCursor=$nextCursor)"
}
