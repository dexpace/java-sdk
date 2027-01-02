/*
 * Copyright (c) 2026 dexpace and Omar Aljarrah
 *
 * Licensed under the MIT License. See LICENSE in the project root.
 * SPDX-License-Identifier: MIT
 */

package org.dexpace.sdk.core.http.sse

/**
 * Policy for handling a pending Server-Sent Event that has no trailing blank line when the input
 * stream reaches end of input (`SSE-14`).
 *
 * Most HTTP transports fail a length-framed, chunked, or HTTP/2 body that truncates mid-transfer,
 * so a clean end of input usually means the server omitted the final blank line; [DISPATCH] is
 * therefore the default. Use [DISCARD] for close-delimited streams where a truncated final event
 * must follow the WHATWG specification and be dropped.
 */
public enum class IncompleteEvent {
    /** Deliver the pending event fields at end of input (default). */
    DISPATCH,

    /** Discard any pending event fields at end of input without delivering them. */
    DISCARD,
}
